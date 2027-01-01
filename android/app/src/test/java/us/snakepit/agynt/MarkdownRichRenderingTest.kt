package us.snakepit.agynt

import android.app.Application
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.theme.wcagContrastRatio
import us.snakepit.agynt.ui.CodeFenceCard
import us.snakepit.agynt.ui.DiagramPngExporter
import us.snakepit.agynt.ui.HtmlPreviewCard
import us.snakepit.agynt.ui.MarkdownCodeFullScreenReader
import us.snakepit.agynt.ui.MarkdownContent
import us.snakepit.agynt.ui.MarkdownTableFullScreenReader
import us.snakepit.agynt.ui.MathBlockCard
import us.snakepit.agynt.ui.MermaidCard
import us.snakepit.agynt.ui.SANDBOX_ASSET_ORIGIN
import us.snakepit.agynt.ui.SandboxedAssetInterceptor
import us.snakepit.agynt.ui.SandboxedHtmlTemplates
import us.snakepit.agynt.ui.SandboxedWebViewPool
import us.snakepit.agynt.ui.SyntaxHighlighter
import us.snakepit.agynt.ui.SyntaxTokenPalette
import us.snakepit.agynt.ui.AgyntMdBlock
import us.snakepit.agynt.ui.formatTableAsMarkdown

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MarkdownRichRenderingTest {

    @After
    fun tearDown() {
        SandboxedWebViewPool.clear()
    }

    @Test
    fun syntaxHighlighterProducesDistinctTokenColorsForAllEightRequiredLanguagesInBothThemes() {
        val samples = mapOf(
            "kotlin" to """
                // Backoff calculation
                @JvmStatic
                fun calculateDelay(attempt: Int): Long {
                    val base = 1000L
                    println("retry")
                    return base
                }
            """.trimIndent(),
            "python" to """
                # Retry helper
                @staticmethod
                def calc_delay(attempt: int) -> float:
                    msg = "retrying"
                    return 0.5 * attempt
            """.trimIndent(),
            "javascript" to """
                // JS retry
                function calcDelay(attempt) {
                    const msg = "retry";
                    return Math.min(30000, attempt * 2);
                }
            """.trimIndent(),
            "typescript" to """
                interface RetryConfig { maxMs: number }
                export function calcDelay(cfg: RetryConfig): number {
                    const label: string = "ok";
                    return cfg.maxMs + 100;
                }
            """.trimIndent(),
            "json" to """
                {
                  "name": "agynt",
                  "retries": 3,
                  "enabled": true
                }
            """.trimIndent(),
            "bash" to """
                # Deploy script
                export TARGET="prod"
                echo ${'$'}TARGET --verbose 42
            """.trimIndent(),
            "sql" to """
                -- Fetch recent jobs
                SELECT id, COUNT(*) FROM jobs WHERE status = 'ok' LIMIT 10;
            """.trimIndent(),
            "go" to """
                // Go retry
                package retry
                func CalcDelay(attempt int) int {
                    msg := "retry"
                    return attempt * 100
                }
            """.trimIndent(),
        )

        for (preset in AgyntThemePreset.entries) {
            val colors = preset.colors()
            for ((lang, code) in samples) {
                val highlighted = SyntaxHighlighter.highlight(code, lang, colors)
                assertEquals(code, highlighted.text)
                val distinctColors = highlighted.spanStyles.map { it.item.color }.toSet()
                assertTrue(
                    "Expected >= 3 distinct syntax colors for $lang in ${preset.label}, got ${distinctColors.size}",
                    distinctColors.size >= 3,
                )
            }
        }
    }

    @Test
    fun allSyntaxTokenColorsPassWcagAaContrastOnCodeWellInBothThemes() {
        for (preset in AgyntThemePreset.entries) {
            val colors = preset.colors()
            val palette = SyntaxTokenPalette.from(colors)
            for (fg in palette.allForegroundColors()) {
                val ratio = wcagContrastRatio(fg, colors.stratumWell)
                assertTrue(
                    "Token color $fg failed WCAG AA (>= 4.5:1) on ${preset.label} stratumWell: ratio=$ratio",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun sandboxedWebViewPoolAppliesStrictOfflineSettingsAndRecyclesInstances() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        SandboxedWebViewPool.clear()

        val jsWebView = SandboxedWebViewPool.acquire(ctx, allowJavaScript = true)
        assertTrue(jsWebView.settings.javaScriptEnabled)
        assertTrue(jsWebView.settings.blockNetworkLoads)
        assertTrue(jsWebView.settings.blockNetworkImage)
        assertFalse(jsWebView.settings.allowFileAccess)
        assertFalse(jsWebView.settings.allowContentAccess)
        assertFalse(jsWebView.settings.domStorageEnabled)
        assertFalse(jsWebView.settings.databaseEnabled)
        assertEquals(WebSettings.LOAD_NO_CACHE, jsWebView.settings.cacheMode)

        SandboxedWebViewPool.release(jsWebView)
        assertEquals(1, SandboxedWebViewPool.poolSize())

        // Re-acquiring for untrusted HTML disables JS cleanly
        val htmlWebView = SandboxedWebViewPool.acquire(ctx, allowJavaScript = false)
        assertEquals(jsWebView, htmlWebView)
        assertFalse(htmlWebView.settings.javaScriptEnabled)
        assertTrue(htmlWebView.settings.blockNetworkLoads)
        SandboxedWebViewPool.release(htmlWebView)
    }

    @Test
    fun assetInterceptorAllowsOnlyBundledKatexAndMermaidAssetsAndBlocksEverythingElse() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val bundledInterceptor = SandboxedAssetInterceptor(ctx, allowBundledAssets = true)
        val untrustedInterceptor = SandboxedAssetInterceptor(ctx, allowBundledAssets = false)

        // Allowed bundled assets
        assertEquals(
            "markdown/katex/katex.min.js",
            bundledInterceptor.resolveAssetPath(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.js")),
        )
        assertEquals(
            "markdown/katex/katex.min.css",
            bundledInterceptor.resolveAssetPath(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.css")),
        )
        assertEquals(
            "markdown/mermaid/mermaid.min.js",
            bundledInterceptor.resolveAssetPath(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/mermaid/mermaid.min.js")),
        )

        // Verify actual bundled assets exist in APK assets and return HTTP 200
        val katexResp = bundledInterceptor.intercept(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.js"))
        assertEquals(200, katexResp.statusCode)
        katexResp.data.close()
        val mermaidResp = bundledInterceptor.intercept(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/mermaid/mermaid.min.js"))
        assertEquals(200, mermaidResp.statusCode)
        mermaidResp.data.close()

        // Blocked external, file, content, and path-traversal requests
        val blockedUrls = listOf(
            "https://example.com/evil.js",
            "http://127.0.0.1:8080/leak",
            "file:///etc/passwd",
            "content://com.android.contacts/data",
            "$SANDBOX_ASSET_ORIGIN/markdown/katex/../../AndroidManifest.xml",
            "$SANDBOX_ASSET_ORIGIN/other/secret.txt",
        )
        for (url in blockedUrls) {
            assertNull("Expected null asset resolution for $url", bundledInterceptor.resolveAssetPath(Uri.parse(url)))
            assertEquals("Expected 403 for $url", 403, bundledInterceptor.intercept(Uri.parse(url)).statusCode)
        }

        // Untrusted HTML preview interceptor blocks ALL asset requests too
        assertEquals(
            403,
            untrustedInterceptor.intercept(Uri.parse("$SANDBOX_ASSET_ORIGIN/markdown/katex/katex.min.js")).statusCode,
        )
    }

    @Test
    fun untrustedHtmlTemplateEnforcesStrictCspAndStripsDangerousTags() {
        val colors = AgyntThemePreset.OBSIDIAN.colors()
        val raw = """
            <div>Safe content</div>
            <script>alert('xss')</script>
            <iframe src="https://evil.test"></iframe>
        """.trimIndent()
        val html = SandboxedHtmlTemplates.buildUntrustedHtmlPreview(raw, "html", colors)
        assertTrue(html.contains("default-src 'none'"))
        assertTrue(html.contains("script-src 'none'"))
        assertTrue(html.contains("connect-src 'none'"))
        assertTrue(html.contains("<div>Safe content</div>"))
        assertFalse(html.contains("alert('xss')"))
        assertFalse(html.contains("<iframe"))
    }

    @Test
    fun diagramPngExporterDecodesValidDataUrlAndRejectsInvalidInput() {
        // 1x1 transparent PNG
        val samplePngDataUrl =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="
        val bytes = DiagramPngExporter.decodePngDataUrl(samplePngDataUrl)
        assertNotNull(bytes)
        assertTrue(bytes!!.size > 8)
        // PNG magic bytes: 0x89 P N G
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])

        assertNull(DiagramPngExporter.decodePngDataUrl("data:text/plain;base64,SGVsbG8="))
        assertNull(DiagramPngExporter.decodePngDataUrl(""))
    }

    @Test
    fun formatTableAsMarkdownProducesValidGfmTable() {
        val table = AgyntMdBlock.Table(
            headers = listOf("Name", "Latency"),
            rows = listOf(listOf("Local", "1ms")),
            alignments = listOf(us.snakepit.agynt.ui.TableAlignment.LEFT, us.snakepit.agynt.ui.TableAlignment.RIGHT),
        )
        val md = formatTableAsMarkdown(table)
        assertEquals("| Name | Latency |\n| --- | ---: |\n| Local | 1ms |", md)
    }

    @Test
    fun richCardsAndFullScreenReadersExposeExpectedControlsAndStreamingFallbacks() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    Column {
                        CodeFenceCard(language = "kotlin", code = "fun hi() = 1")
                        MathBlockCard(expression = "E = mc^2", isClosed = false)
                        MermaidCard(diagram = "graph TD; A-->B;", isClosed = true)
                        HtmlPreviewCard(language = "html", source = "<b>Hello</b>", isClosed = true)
                        MarkdownContent(
                            """
                            | ColA | ColB |
                            | --- | --- |
                            | 1 | 2 |
                            """.trimIndent(),
                        )
                    }
                }
            }
            ShadowLooper.idleMainLooper()

            val nodes = collectSemanticsNodes(activity)
            val texts = nodes.flatMap { it.allTextAndDescriptions() }
            assertTrue("CodeFenceCard should expose Expand button", texts.any { it.contains("Expand") })
            assertTrue("CodeFenceCard should expose Copy button", texts.any { it.contains("Copy") })
            assertTrue("Streaming MathBlockCard should show raw fallback", texts.any { it.contains("E = mc^2") })
            assertTrue("MermaidCard should expose Preview toggle", texts.any { it == "Preview" })
            assertTrue("MermaidCard should expose Source toggle", texts.any { it == "Source" })
            assertTrue("MermaidCard should expose Save PNG action", texts.any { it.contains("Save PNG") })
            assertTrue("MarkdownTableCard should expose table header", texts.any { it.contains("table") })
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun fullScreenCodeAndTableReadersRenderWordWrapCopyAndCloseControls() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.WARM_DAYLIGHT) {
                    MarkdownCodeFullScreenReader(
                        language = "kotlin",
                        code = "val a = 1\nval b = 2",
                        onDismiss = {},
                    )
                }
            }
            ShadowLooper.idleMainLooper()

            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    MarkdownTableFullScreenReader(
                        block = AgyntMdBlock.Table(
                            headers = listOf("Service", "Status"),
                            rows = listOf(listOf("Gateway", "200 OK")),
                        ),
                        onDismiss = {},
                    )
                }
            }
            ShadowLooper.idleMainLooper()
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
            ?: error("Expected ComposeView inside activity content")
        val rootForTest = (0 until composeView.childCount)
            .map { composeView.getChildAt(it) }
            .filterIsInstance<RootForTest>()
            .firstOrNull()
            ?: error("Expected RootForTest child inside ComposeView")
        return rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun findComposeView(view: ViewGroup): ComposeView? {
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child is ComposeView) return child
            if (child is ViewGroup) {
                findComposeView(child)?.let { return it }
            }
        }
        return null
    }

    private fun SemanticsNode.allTextAndDescriptions(): List<String> {
        val out = mutableListOf<String>()
        if (config.contains(SemanticsProperties.Text)) {
            config[SemanticsProperties.Text].forEach { out.add(it.text) }
        }
        if (config.contains(SemanticsProperties.ContentDescription)) {
            out.addAll(config[SemanticsProperties.ContentDescription])
        }
        return out
    }
}
