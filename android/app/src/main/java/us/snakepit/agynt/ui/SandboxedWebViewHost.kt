package us.snakepit.agynt.ui

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import us.snakepit.agynt.theme.AgyntColors
import java.io.ByteArrayInputStream
import java.io.File
import java.util.ArrayDeque

internal const val SANDBOX_ASSET_ORIGIN = "https://agynt-assets.local"
internal const val SANDBOX_ASSET_HOST = "agynt-assets.local"

/**
 * Applies strict offline sandboxing settings to an Android [WebView].
 * Disables network loads, file access, content access, storage, and JS bridges.
 */
internal object SandboxedWebViewConfig {
    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun apply(webView: WebView, allowJavaScript: Boolean) {
        webView.setBackgroundColor(AndroidColor.TRANSPARENT)
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = true
        webView.overScrollMode = WebView.OVER_SCROLL_NEVER
        val s = webView.settings
        s.javaScriptEnabled = allowJavaScript
        s.blockNetworkLoads = true
        s.blockNetworkImage = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.allowFileAccessFromFileURLs = false
        s.allowUniversalAccessFromFileURLs = false
        s.domStorageEnabled = false
        s.databaseEnabled = false
        s.setGeolocationEnabled(false)
        s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.loadsImagesAutomatically = true
    }
}

/**
 * Intercepts every WebView subresource request and serves ONLY bundled local
 * KaTeX and Mermaid assets under `assets/markdown/`. All external, file://,
 * content://, and path-traversal requests are rejected with HTTP 403.
 */
internal class SandboxedAssetInterceptor(
    private val context: Context,
    private val allowBundledAssets: Boolean,
) {
    fun resolveAssetPath(uri: Uri?): String? {
        if (!allowBundledAssets || uri == null) return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals(SANDBOX_ASSET_HOST, ignoreCase = true)) return null
        val rawPath = uri.path ?: return null
        if (!rawPath.startsWith("/markdown/")) return null
        if (rawPath.contains("..") || rawPath.contains('\\') || rawPath.contains('\u0000')) return null
        val relative = rawPath.removePrefix("/")
        val allowed = relative.startsWith("markdown/katex/") || relative.startsWith("markdown/mermaid/")
        return if (allowed) relative else null
    }

    fun intercept(uri: Uri?): WebResourceResponse {
        val assetPath = resolveAssetPath(uri) ?: return blockedResponse()
        return runCatching {
            val stream = context.assets.open(assetPath)
            WebResourceResponse(
                mimeTypeFor(assetPath),
                if (assetPath.endsWith(".woff2")) null else "UTF-8",
                200,
                "OK",
                mapOf("Cache-Control" to "no-store"),
                stream,
            )
        }.getOrElse {
            blockedResponse()
        }
    }

    private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

    private fun mimeTypeFor(path: String): String = when {
        path.endsWith(".js") -> "application/javascript"
        path.endsWith(".css") -> "text/css"
        path.endsWith(".woff2") -> "font/woff2"
        path.endsWith(".svg") -> "image/svg+xml"
        else -> "application/octet-stream"
    }
}

/**
 * Bounded pool of reusable sandboxed [WebView] instances to avoid repeated Chromium
 * initialization overhead while scrolling rich Markdown replies in a [LazyColumn].
 */
internal object SandboxedWebViewPool {
    private const val MAX_POOL_SIZE = 4
    private val pool = ArrayDeque<WebView>()

    @Synchronized
    fun acquire(context: Context, allowJavaScript: Boolean): WebView {
        val webView = if (pool.isNotEmpty()) {
            pool.removeFirst().also { wv ->
                (wv.context as? MutableContextWrapper)?.baseContext = context
                (wv.parent as? ViewGroup)?.removeView(wv)
            }
        } else {
            WebView(MutableContextWrapper(context.applicationContext)).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
        }
        SandboxedWebViewConfig.apply(webView, allowJavaScript = allowJavaScript)
        return webView
    }

    @Synchronized
    fun release(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.webViewClient = WebViewClient()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        (webView.context as? MutableContextWrapper)?.baseContext = webView.context.applicationContext
        if (pool.size < MAX_POOL_SIZE) {
            pool.addLast(webView)
        } else {
            webView.destroy()
        }
    }

    @Synchronized
    fun poolSize(): Int = pool.size

    @Synchronized
    fun clear() {
        while (pool.isNotEmpty()) {
            pool.removeFirst().destroy()
        }
    }
}

/**
 * Offline HTML templates for KaTeX display math, Mermaid diagrams, and
 * strictly sandboxed untrusted HTML/SVG previews.
 */
internal object SandboxedHtmlTemplates {

    const val UNTRUSTED_HTML_CSP =
        "default-src 'none'; style-src 'unsafe-inline'; img-src data:; font-src 'none'; " +
            "script-src 'none'; connect-src 'none'; frame-src 'none'; object-src 'none'; " +
            "base-uri 'none'; form-action 'none';"

    const val BUNDLED_ASSET_CSP =
        "default-src 'none'; script-src $SANDBOX_ASSET_ORIGIN 'unsafe-inline'; " +
            "style-src $SANDBOX_ASSET_ORIGIN 'unsafe-inline'; font-src $SANDBOX_ASSET_ORIGIN; " +
            "img-src data:; connect-src 'none'; frame-src 'none'; object-src 'none'; " +
            "base-uri 'none'; form-action 'none';"

    fun colorToCssHex(color: Color): String {
        val rgb = color.toArgb() and 0x00FFFFFF
        return String.format("#%06X", rgb)
    }

    fun buildKatexHtml(expression: String, colors: AgyntColors): String {
        val encodedExpr = Json.encodeToString(expression)
        val bg = colorToCssHex(colors.stratumWell)
        val fg = colorToCssHex(colors.inkPrimary)
        val err = colorToCssHex(colors.signalCrimson)
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <meta http-equiv="Content-Security-Policy" content="$BUNDLED_ASSET_CSP" />
              <link rel="stylesheet" href="$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.css" />
              <style>
                html, body {
                  margin: 0;
                  padding: 0;
                  background: $bg;
                  color: $fg;
                  overflow-x: auto;
                  overflow-y: hidden;
                  -webkit-font-smoothing: antialiased;
                }
                #math-root {
                  padding: 16px 14px;
                  display: flex;
                  justify-content: center;
                  align-items: center;
                  min-height: 44px;
                  box-sizing: border-box;
                  font-size: 16px;
                }
                .katex-display { margin: 0 !important; }
                .katex-error-fallback {
                  font-family: monospace;
                  font-size: 13px;
                  color: $err;
                  white-space: pre-wrap;
                }
              </style>
              <script src="$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.js"></script>
            </head>
            <body>
              <div id="math-root"></div>
              <script>
                (function() {
                  var root = document.getElementById('math-root');
                  var expr = $encodedExpr;
                  try {
                    if (window.katex) {
                      window.katex.render(expr, root, {
                        displayMode: true,
                        throwOnError: false,
                        strict: false,
                        trust: false
                      });
                    } else {
                      root.textContent = expr;
                    }
                  } catch (e) {
                    root.className = 'katex-error-fallback';
                    root.textContent = expr;
                  }
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun buildMermaidHtml(diagram: String, colors: AgyntColors): String {
        val encodedDiagram = Json.encodeToString(diagram)
        val bg = colorToCssHex(colors.stratumWell)
        val surface = colorToCssHex(colors.stratumRaised)
        val border = colorToCssHex(colors.hairlineStrong)
        val fg = colorToCssHex(colors.inkPrimary)
        val secondary = colorToCssHex(colors.inkSecondary)
        val sky = colorToCssHex(colors.signalSky)
        val violet = colorToCssHex(colors.signalViolet)
        val emerald = colorToCssHex(colors.signalEmerald)
        val crimson = colorToCssHex(colors.signalCrimson)
        val theme = if (colors.isLight) "default" else "dark"

        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <meta http-equiv="Content-Security-Policy" content="$BUNDLED_ASSET_CSP" />
              <style>
                html, body {
                  margin: 0;
                  padding: 0;
                  background: $bg;
                  color: $fg;
                  overflow-x: auto;
                  overflow-y: hidden;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                }
                #diagram-root {
                  padding: 14px;
                  display: flex;
                  justify-content: center;
                  align-items: center;
                  min-height: 120px;
                  box-sizing: border-box;
                }
                #diagram-root svg {
                  max-width: 100%;
                  height: auto;
                }
                .mermaid-error {
                  font-family: monospace;
                  font-size: 12.5px;
                  color: $crimson;
                  white-space: pre-wrap;
                }
              </style>
              <script src="$SANDBOX_ASSET_ORIGIN/markdown/mermaid/mermaid.min.js"></script>
            </head>
            <body>
              <div id="diagram-root"></div>
              <script>
                window.__agyntRenderDone = false;
                window.__agyntExportPng = function() {
                  try {
                    var svg = document.querySelector('#diagram-root svg');
                    if (!svg) return '';
                    var rect = svg.getBoundingClientRect();
                    var w = Math.max(Math.ceil(rect.width), 320);
                    var h = Math.max(Math.ceil(rect.height), 180);
                    var clone = svg.cloneNode(true);
                    clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg');
                    clone.setAttribute('width', w);
                    clone.setAttribute('height', h);
                    var xml = new XMLSerializer().serializeToString(clone);
                    var svgData = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(xml);
                    window.__agyntPngResult = null;
                    var img = new Image();
                    img.onload = function() {
                      var scale = 2;
                      var canvas = document.createElement('canvas');
                      canvas.width = w * scale;
                      canvas.height = h * scale;
                      var ctx = canvas.getContext('2d');
                      ctx.fillStyle = '$bg';
                      ctx.fillRect(0, 0, canvas.width, canvas.height);
                      ctx.scale(scale, scale);
                      ctx.drawImage(img, 0, 0, w, h);
                      window.__agyntPngResult = canvas.toDataURL('image/png');
                    };
                    img.onerror = function() {
                      window.__agyntPngResult = 'ERROR';
                    };
                    img.src = svgData;
                    return 'STARTED';
                  } catch (e) {
                    return 'ERROR';
                  }
                };
                (async function() {
                  var root = document.getElementById('diagram-root');
                  var src = $encodedDiagram;
                  try {
                    if (!window.mermaid) {
                      root.textContent = src;
                      window.__agyntRenderDone = true;
                      return;
                    }
                    window.mermaid.initialize({
                      startOnLoad: false,
                      securityLevel: 'strict',
                      theme: '$theme',
                      themeVariables: {
                        darkMode: ${!colors.isLight},
                        background: '$bg',
                        primaryColor: '$surface',
                        primaryTextColor: '$fg',
                        primaryBorderColor: '$border',
                        lineColor: '$sky',
                        secondaryColor: '$surface',
                        tertiaryColor: '$bg',
                        actorBkg: '$surface',
                        actorBorder: '$border',
                        actorTextColor: '$fg',
                        actorLineColor: '$border',
                        signalColor: '$sky',
                        signalTextColor: '$fg',
                        noteBkgColor: '$surface',
                        noteTextColor: '$violet',
                        noteBorderColor: '$border',
                        labelTextColor: '$secondary',
                        errorBkgColor: '$surface',
                        errorTextColor: '$crimson',
                        activationBorderColor: '$emerald'
                      }
                    });
                    var rendered = await window.mermaid.render('agynt_mmd_' + Date.now(), src);
                    root.innerHTML = rendered.svg;
                  } catch (e) {
                    root.className = 'mermaid-error';
                    root.textContent = src;
                  } finally {
                    window.__agyntRenderDone = true;
                  }
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun buildUntrustedHtmlPreview(source: String, language: String, colors: AgyntColors): String {
        val bg = colorToCssHex(colors.stratumWell)
        val fg = colorToCssHex(colors.inkPrimary)
        val border = colorToCssHex(colors.hairline)
        val sanitizedSource = stripDangerousTags(source)
        val bodyContent = if (language.equals("svg", ignoreCase = true)) {
            "<div class=\"svg-wrap\">$sanitizedSource</div>"
        } else {
            sanitizedSource
        }
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <meta http-equiv="Content-Security-Policy" content="$UNTRUSTED_HTML_CSP" />
              <style>
                html, body {
                  margin: 0;
                  padding: 12px;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  font-size: 14px;
                  line-height: 1.5;
                  box-sizing: border-box;
                  overflow-x: auto;
                }
                .svg-wrap {
                  display: flex;
                  justify-content: center;
                  align-items: center;
                }
                svg { max-width: 100%; height: auto; }
                table { border-collapse: collapse; width: 100%; }
                th, td { border: 1px solid $border; padding: 6px 8px; }
              </style>
            </head>
            <body>
              $bodyContent
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * Defense-in-depth tag stripping in addition to `javaScriptEnabled = false` and
     * strict `script-src 'none'` CSP for untrusted HTML/SVG previews.
     */
    internal fun stripDangerousTags(raw: String): String {
        return raw
            .replace(Regex("""(?is)<script\b[^>]*>.*?</script>"""), "")
            .replace(Regex("""(?is)<iframe\b[^>]*>.*?</iframe>"""), "")
            .replace(Regex("""(?is)<object\b[^>]*>.*?</object>"""), "")
            .replace(Regex("""(?is)<embed\b[^>]*>"""), "")
            .replace(Regex("""(?is)<meta\b[^>]*http-equiv\s*=\s*["']?refresh["']?[^>]*>"""), "")
    }
}

/**
 * Exports a base64 PNG data URL (`data:image/png;base64,...`) from Mermaid canvas
 * rendering to device storage (MediaStore Pictures/Agynt on API 29+, external pictures dir on API 26-28).
 */
internal object DiagramPngExporter {
    fun decodePngDataUrl(dataUrl: String): ByteArray? {
        val cleaned = dataUrl.trim().removeSurrounding("\"")
        val prefix = "data:image/png;base64,"
        if (!cleaned.startsWith(prefix)) return null
        val base64Part = cleaned.substring(prefix.length)
        if (base64Part.isEmpty()) return null
        return runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull()
    }

    fun savePngBytes(
        context: Context,
        pngBytes: ByteArray,
        fileName: String = "agynt_diagram_${System.currentTimeMillis()}.png",
    ): Boolean {
        if (pngBytes.isEmpty()) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Agynt")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(pngBytes)
                } ?: return false
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                    "Agynt",
                )
                dir.mkdirs()
                File(dir, fileName).writeBytes(pngBytes)
                true
            }
        }.getOrDefault(false)
    }
}

/**
 * Composable wrapper around [SandboxedWebViewPool] that renders offline HTML
 * with automatic height measurement and optional handle callback (e.g. for PNG export).
 */
@Composable
internal fun SandboxedWebViewHost(
    html: String,
    allowJavaScript: Boolean,
    allowBundledAssets: Boolean,
    minHeight: Dp,
    maxHeight: Dp = 520.dp,
    modifier: Modifier = Modifier,
    onWebViewReady: ((WebView?) -> Unit)? = null,
) {
    val context = LocalContext.current
    var measuredHeightDp by remember(html) { mutableIntStateOf(minHeight.value.toInt()) }
    val interceptor = remember(context, allowBundledAssets) {
        SandboxedAssetInterceptor(context.applicationContext, allowBundledAssets)
    }
    val webView = remember(allowJavaScript) {
        SandboxedWebViewPool.acquire(context, allowJavaScript = allowJavaScript)
    }

    DisposableEffect(webView) {
        onWebViewReady?.invoke(webView)
        onDispose {
            onWebViewReady?.invoke(null)
            SandboxedWebViewPool.release(webView)
        }
    }

    AndroidView(
        factory = {
            webView.apply {
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse = interceptor.intercept(request?.url)

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean = true

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (allowJavaScript && view != null) {
                            measureWebViewHeight(view, minHeight.value.toInt(), maxHeight.value.toInt()) { h ->
                                measuredHeightDp = h
                            }
                        }
                    }
                }
            }
        },
        update = { view ->
            val currentTag = view.tag as? String
            if (currentTag != html) {
                view.tag = html
                view.loadDataWithBaseURL(
                    "$SANDBOX_ASSET_ORIGIN/",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .height(measuredHeightDp.coerceIn(minHeight.value.toInt(), maxHeight.value.toInt()).dp),
    )
}

private fun measureWebViewHeight(
    webView: WebView,
    minDp: Int,
    maxDp: Int,
    attempt: Int = 0,
    onMeasured: (Int) -> Unit,
) {
    webView.evaluateJavascript(
        "(function(){ return Math.ceil(Math.max(document.body.scrollHeight, document.documentElement.scrollHeight)); })();",
    ) { raw ->
        val px = raw?.trim()?.removeSurrounding("\"")?.toFloatOrNull()
        if (px != null && px > 0f) {
            val h = px.toInt().coerceIn(minDp, maxDp)
            onMeasured(h)
        }
        // Re-measure briefly after async Mermaid/KaTeX layout completes
        if (attempt < 2) {
            webView.postDelayed(
                { measureWebViewHeight(webView, minDp, maxDp, attempt + 1, onMeasured) },
                if (attempt == 0) 180L else 420L,
            )
        }
    }
}
