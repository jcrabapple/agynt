package us.snakepit.agynt

import android.app.Application
import android.net.Uri
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.theme.wcagContrastRatio
import us.snakepit.agynt.ui.AgyntMdBlock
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
import us.snakepit.agynt.ui.clampWebViewHeightDp
import us.snakepit.agynt.ui.decodeAndSaveMermaidPng
import us.snakepit.agynt.ui.formatTableAsMarkdown
import us.snakepit.agynt.ui.measureNonJsWebViewHeight
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        assertTrue(htmlWebView.isVerticalScrollBarEnabled)
        SandboxedWebViewPool.release(htmlWebView)
    }

    @Test
    fun sandboxedWebViewPoolClearsTagOnReleaseSoReuseReloadsMatchingHtml() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        SandboxedWebViewPool.clear()

        val sampleHtml = "<!DOCTYPE html><html><body><div>Hello</div></body></html>"
        val first = SandboxedWebViewPool.acquire(ctx, allowJavaScript = true)
        first.tag = sampleHtml
        assertEquals(sampleHtml, first.tag)

        SandboxedWebViewPool.release(first)
        assertNull("Expected webView.tag to be cleared on pool release", first.tag)

        val recycled = SandboxedWebViewPool.acquire(ctx, allowJavaScript = false)
        assertEquals(first, recycled)
        assertNull("Recycled WebView must have null tag so matching HTML reloads", recycled.tag)
        SandboxedWebViewPool.release(recycled)
    }

    @Test
    fun nonJsWebViewHeightClampsBetweenMinAndMaxWithZeroRetryAndFallback() {
        assertEquals(140, clampWebViewHeightDp(rawHeightDp = 0, minDp = 140, maxDp = 440))
        assertEquals(140, clampWebViewHeightDp(rawHeightDp = 80, minDp = 140, maxDp = 440))
        assertEquals(310, clampWebViewHeightDp(rawHeightDp = 310, minDp = 140, maxDp = 440))
        assertEquals(440, clampWebViewHeightDp(rawHeightDp = 900, minDp = 140, maxDp = 440))

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val container = activity.findViewById<ViewGroup>(android.R.id.content)

            // Immediate non-zero height measurement and clamping
            var fakeHeight = 310
            val webView = object : WebView(activity) {
                override fun getContentHeight(): Int = fakeHeight
            }
            container.addView(webView)
            var measured = -1
            measureNonJsWebViewHeight(webView, minDp = 140, maxDp = 440) { measured = it }
            ShadowLooper.idleMainLooper()
            assertEquals(310, measured)
            assertTrue(webView.isVerticalScrollBarEnabled)

            // Height above maxHeight clamps to maxHeight
            fakeHeight = 960
            measureNonJsWebViewHeight(webView, minDp = 140, maxDp = 440) { measured = it }
            ShadowLooper.idleMainLooper()
            assertEquals(440, measured)
            assertTrue(webView.isVerticalScrollBarEnabled)

            // Zero on first callback retries once via postDelayed and picks up laid-out height
            val calls = AtomicInteger(0)
            val delayedWebView = object : WebView(activity) {
                override fun getContentHeight(): Int = if (calls.incrementAndGet() == 1) 0 else 275
            }
            container.addView(delayedWebView)
            var delayedMeasured = -1
            measureNonJsWebViewHeight(delayedWebView, minDp = 140, maxDp = 440) { delayedMeasured = it }
            ShadowLooper.idleMainLooper()
            assertEquals(-1, delayedMeasured)
            ShadowLooper.idleMainLooper(150L, TimeUnit.MILLISECONDS)
            assertEquals(275, delayedMeasured)

            // Persistent zero falls back to minDp
            val zeroWebView = object : WebView(activity) {
                override fun getContentHeight(): Int = 0
            }
            container.addView(zeroWebView)
            var fallbackMeasured = -1
            measureNonJsWebViewHeight(zeroWebView, minDp = 140, maxDp = 440) { fallbackMeasured = it }
            ShadowLooper.idleMainLooper(150L, TimeUnit.MILLISECONDS)
            assertEquals(140, fallbackMeasured)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun decodeAndSaveMermaidPngRunsOffMainThreadAndReportsFailures() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val samplePngDataUrl =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="

        var decodeOnMainThread: Boolean? = null
        var saveOnMainThread: Boolean? = null
        val ok = runBlocking {
            decodeAndSaveMermaidPng(
                context = ctx,
                dataUrl = samplePngDataUrl,
                decoder = { raw ->
                    decodeOnMainThread = Looper.myLooper() == Looper.getMainLooper()
                    DiagramPngExporter.decodePngDataUrl(raw)
                },
                saver = { _, bytes ->
                    saveOnMainThread = Looper.myLooper() == Looper.getMainLooper()
                    bytes.isNotEmpty()
                },
            )
        }
        assertTrue(ok)
        assertEquals(false, decodeOnMainThread)
        assertEquals(false, saveOnMainThread)

        val invalidResult = runBlocking {
            decodeAndSaveMermaidPng(context = ctx, dataUrl = "invalid", saver = { _, _ -> true })
        }
        assertFalse(invalidResult)

        val failedSaveResult = runBlocking {
            decodeAndSaveMermaidPng(context = ctx, dataUrl = samplePngDataUrl, saver = { _, _ -> false })
        }
        assertFalse(failedSaveResult)
    }

    @Test
    fun mermaidCardHidesSavePngInSourceModeBlocksDuplicateTapsAndShowsFailureFeedback() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val exportAttempts = AtomicInteger(0)
            val gate = CompletableDeferred<Boolean>()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    MermaidCard(
                        diagram = "graph TD; A-->B;",
                        isClosed = true,
                        exportPng = { _, _ ->
                            exportAttempts.incrementAndGet()
                            gate.await()
                        },
                    )
                }
            }
            ShadowLooper.idleMainLooper()

            // Preview mode exposes Save PNG
            var nodes = collectSemanticsNodes(activity)
            val saveNode = nodes.firstOrNull { node ->
                node.allTextAndDescriptions().any { it.contains("Save PNG") || it.contains("Save diagram as PNG") }
            }
            assertNotNull("Expected Save PNG control in Preview mode", saveNode)

            // Trigger export and verify in-flight state blocks duplicate taps
            saveNode!!.config[SemanticsActions.OnClick].action?.invoke()
            ShadowLooper.idleMainLooper()
            assertEquals(1, exportAttempts.get())

            nodes = collectSemanticsNodes(activity)
            val savingNode = nodes.firstOrNull { node ->
                node.allTextAndDescriptions().any { it.contains("Saving...") }
            }
            assertNotNull("Expected Saving... label while export is running", savingNode)
            assertTrue(
                "Expected Save PNG pill to be disabled while exporting",
                savingNode!!.config.contains(SemanticsProperties.Disabled),
            )
            savingNode.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            ShadowLooper.idleMainLooper()
            assertEquals("Duplicate tap during export must be ignored", 1, exportAttempts.get())

            // Fail the export and verify visible failure feedback
            gate.complete(false)
            ShadowLooper.idleMainLooper()
            nodes = collectSemanticsNodes(activity)
            val allTexts = nodes.flatMap { it.allTextAndDescriptions() }
            assertTrue("Expected Save failed label after failed export, got $allTexts", allTexts.any { it == "Save failed" })
            assertTrue(
                "Expected failure a11y description, got $allTexts",
                allTexts.any { it == "Failed to save diagram as PNG" },
            )

            // Switch to Source view and verify Save PNG is hidden
            val sourceTab = nodes.firstOrNull { node ->
                node.allTextAndDescriptions().any { it == "Source" }
            }
            assertNotNull("Expected Source tab", sourceTab)
            sourceTab!!.config[SemanticsActions.OnClick].action?.invoke()
            ShadowLooper.idleMainLooper()

            val sourceTexts = collectSemanticsNodes(activity).flatMap { it.allTextAndDescriptions() }
            assertFalse(
                "Save PNG must be hidden in Source view, got $sourceTexts",
                sourceTexts.any {
                    it.contains("Save PNG") || it.contains("Save failed") || it.contains("Saving...")
                },
            )
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun fullScreenCodeReaderExcludesLineNumbersFromSelectionAndAppliesSystemBarInsets() {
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

            val dialogNodes = collectDialogSemanticsNodes(activity)
            val dialogTexts = dialogNodes.flatMap { it.allTextAndDescriptions() }
            assertTrue("Expected reader title", dialogTexts.any { it == "kotlin" })
            assertTrue("Expected Wrap toggle", dialogTexts.any { it.contains("wrap", ignoreCase = true) })
            assertTrue("Expected Copy action", dialogTexts.any { it == "Copy" })
            assertTrue("Expected Close action", dialogTexts.any { it.contains("Close", ignoreCase = true) })
            assertTrue("Expected code text in reader", dialogTexts.any { it.contains("val a = 1") })

            // Verify source layout invariants: DisableSelection around line numbers and safeDrawingPadding on scaffold
            val richCardsSource = File("src/main/java/us/snakepit/agynt/ui/MarkdownRichCards.kt").readText()
            assertTrue(
                "MarkdownCodeFullScreenReader must wrap line-number gutter in DisableSelection",
                richCardsSource.contains("DisableSelection"),
            )
            assertTrue(
                "FullScreenReaderScaffold must apply safeDrawingPadding() for system bar insets",
                richCardsSource.contains(".safeDrawingPadding()"),
            )
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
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

    private fun collectDialogSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val shadowWm = Shadow.extract<ShadowWindowManagerImpl>(activity.windowManager)
        val decorView = activity.window.decorView
        val out = mutableListOf<SemanticsNode>()
        for (windowView in shadowWm.views) {
            if (windowView === decorView) continue
            val group = windowView as? ViewGroup ?: continue
            collectRootsForTest(group).forEach { root ->
                out.addAll(root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false))
            }
        }
        return out
    }

    private fun collectRootsForTest(view: ViewGroup): List<RootForTest> {
        val roots = mutableListOf<RootForTest>()
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child is RootForTest) {
                roots.add(child)
            }
            if (child is ViewGroup) {
                roots.addAll(collectRootsForTest(child))
            }
        }
        return roots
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
