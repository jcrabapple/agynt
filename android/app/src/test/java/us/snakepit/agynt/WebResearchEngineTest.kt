package us.snakepit.agynt

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.mcp.WebResearchEngine
import us.snakepit.agynt.mcp.WebSearchConfig
import us.snakepit.agynt.ui.WebCitationExtractor
import java.net.InetAddress

class WebResearchEngineTest {

    private fun mockClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    handler(chain.request())
                },
            )
            .build()

    private fun responseOf(
        request: Request,
        code: Int = 200,
        body: String = "",
        contentType: String = "text/html; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody(contentType.toMediaType()))
            .header("Content-Type", contentType)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private val publicDns: (String) -> List<InetAddress> = { _ ->
        listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
    }

    private class StubBackend(
        private val engine: WebResearchEngine,
    ) : PhoneToolBackend {
        override fun deviceStatus(): String = ""
        override fun notesSearch(query: String): String = ""
        override fun notesAppend(relativePath: String, content: String): String = ""
        override fun remindersList(includeFired: Boolean): String = ""
        override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String = ""
        override fun shareInboxList(limit: Int): String = ""
        override fun clipboardRead(): String = ""
        override fun clipboardWrite(text: String): String = ""
        override fun calendarListEvents(daysAhead: Int): String = ""
        override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String = ""
        override fun openUrl(url: String): String = ""
        override fun composeEmail(to: String, subject: String, body: String): String = ""
        override fun composeSms(to: String, body: String): String = ""
        override fun postNotification(title: String, body: String): String = ""
        override fun remoteHostsList(): String = ""
        override fun screenReadTree(maxNodes: Int): String = ""
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
        override fun screenTap(nodeId: String): String = ""
        override fun screenType(nodeId: String, text: String): String = ""
        override fun screenScroll(direction: ScrollDirection): String = ""
        override fun appLaunch(packageName: String): String = ""
        override fun webSearch(query: String, maxResults: Int): String = engine.webSearch(query, maxResults)
        override fun webFetch(url: String, maxChars: Int): String = engine.webFetch(url, maxChars)
    }

    @Test
    fun defaultToolGroupsIncludeWebResearchAndToolsRunWithoutActionGuard() = runBlocking {
        assertTrue(PhoneToolGroup.WEB_RESEARCH in AgyntPreferences.DEFAULT_TOOL_GROUPS)

        val ddgHtml = """
            <html><body>
            <a class="result__a" href="https://kotlinlang.org/docs/whatsnew22.html">What&#39;s new in Kotlin 2.2</a>
            <a class="result__snippet">Gradle and Compose compiler improvements.</a>
            </body></html>
        """.trimIndent()
        val engine = WebResearchEngine(
            httpClient = mockClient { req -> responseOf(req, 200, ddgHtml) },
            dnsResolver = publicDns,
        )
        var enabledGroups = AgyntPreferences.DEFAULT_TOOL_GROUPS
        val broker = ActionGuardBroker(
            hasAllowRule = { false },
            saveAllowRule = {},
            isInteractiveUiAvailable = { false }, // Would fail any Tier-2 tool
        )
        val registry = PhoneToolRegistry(
            backend = StubBackend(engine),
            enabledGroupsProvider = { enabledGroups },
            actionGuardBroker = broker,
        )

        val toolNames = registry.listEnabledToolsJson()
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertTrue("web_search" in toolNames)
        assertTrue("web_fetch" in toolNames)

        val searchResult = registry.callTool("web_search", buildJsonObject { put("query", "kotlin 2.2") })
        assertFalse(searchResult.isError)
        assertTrue(searchResult.text.contains("https://kotlinlang.org/docs/whatsnew22.html"))
        assertEquals(null, broker.pendingGuard.value)

        // Disabling WEB_RESEARCH removes both tools and rejects invocation
        enabledGroups = enabledGroups - PhoneToolGroup.WEB_RESEARCH
        val disabledNames = registry.listEnabledToolsJson()
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertFalse("web_search" in disabledNames)
        assertFalse("web_fetch" in disabledNames)
        val rejected = registry.callTool("web_search", buildJsonObject { put("query", "kotlin") })
        assertTrue(rejected.isError)
        assertEquals("Web Search", PhoneToolRegistry.displayNameForTool("web_search"))
        assertEquals("Web Fetch", PhoneToolRegistry.displayNameForTool("web_fetch"))
    }

    @Test
    fun urlSchemeValidationRejectsNonHttpSchemes() {
        WebResearchEngine.validateHttpScheme("http://example.com")
        WebResearchEngine.validateHttpScheme("https://kotlinlang.org/docs")

        val invalid = listOf(
            "file:///etc/passwd",
            "ftp://example.com/file.txt",
            "javascript:alert(1)",
            "content://com.android.contacts/data",
            "data:text/html,<h1>hi</h1>",
            "",
        )
        for (url in invalid) {
            try {
                WebResearchEngine.validateHttpScheme(url)
                fail("Expected SecurityException for $url")
            } catch (_: SecurityException) {
                // expected
            }
        }
    }

    @Test
    fun ssrfBlocksLoopbackLinkLocalPrivateIpv6AndRedirectTargets() {
        val engine = WebResearchEngine(
            httpClient = mockClient { req ->
                if (req.url.host == "redirect.example.com") {
                    responseOf(
                        req,
                        code = 302,
                        body = "",
                        headers = mapOf("Location" to "http://169.254.169.254/latest/meta-data/"),
                    )
                } else {
                    responseOf(req, 200, "<html><body>ok</body></html>")
                }
            },
            dnsResolver = { host ->
                when (host) {
                    "redirect.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
                    "rebind.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    else -> InetAddress.getAllByName(host).toList()
                }
            },
        )

        val blockedTargets = listOf(
            "http://127.0.0.1/",
            "http://127.0.0.1:8080/mcp",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/internal",
            "http://172.16.5.4/secret",
            "http://192.168.1.1/router",
            "http://100.64.0.1/cgnat",
            "http://0.0.0.0/",
            "http://[::1]/",
            "http://[fc00::1]/",
            "http://localhost/admin",
            "http://metadata.google.internal/computeMetadata/v1/",
            "https://rebind.example.com/secret",
            "https://redirect.example.com/hop",
        )

        for (target in blockedTargets) {
            try {
                engine.webFetch(target)
                fail("Expected SecurityException for SSRF target: $target")
            } catch (_: SecurityException) {
                // expected
            }
        }
    }

    @Test
    fun webFetchExtractsCleanReadableHtmlAndTruncatesAt16000Chars() {
        val longParagraph = "Kotlin 2.2 improves Android build performance. ".repeat(600)
        val html = """
            <!doctype html>
            <html>
            <head>
              <title>Kotlin 2.2 &amp; Android &mdash; Release Notes</title>
              <style>body { color: red; } .nav { display: none; }</style>
              <script>window.__SECRET__ = "do-not-extract";</script>
            </head>
            <body>
              <nav><a href="/">Home</a> <a href="/docs">Docs</a></nav>
              <main>
                <h1>What&#39;s New in Kotlin 2.2</h1>
                <p>Faster incremental builds and bundled Compose compiler.</p>
                <p>$longParagraph</p>
              </main>
              <footer>Copyright 2026 Example Corp</footer>
            </body>
            </html>
        """.trimIndent()

        val engine = WebResearchEngine(
            httpClient = mockClient { req -> responseOf(req, 200, html) },
            dnsResolver = publicDns,
        )

        val outcome = engine.executeFetch("https://kotlinlang.org/docs/whatsnew22.html", maxChars = 16_000)
        assertEquals("Kotlin 2.2 & Android — Release Notes", outcome.title)
        assertTrue(outcome.truncated)
        assertTrue(outcome.text.length <= 16_000)
        assertTrue(outcome.text.contains("What's New in Kotlin 2.2"))
        assertTrue(outcome.text.contains("Faster incremental builds"))
        assertFalse(outcome.text.contains("do-not-extract"))
        assertFalse(outcome.text.contains("color: red"))
        assertFalse(outcome.text.contains("Copyright 2026"))

        val formatted = engine.webFetch("https://kotlinlang.org/docs/whatsnew22.html", maxChars = 16_000)
        assertTrue(formatted.contains("[Truncated at 16000 characters]"))
    }

    @Test
    fun webFetchRejectsBinaryContentTypesAndOversizedContentLength() {
        val engine = WebResearchEngine(
            httpClient = mockClient { req ->
                when (req.url.encodedPath) {
                    "/doc.pdf" -> responseOf(req, 200, "%PDF-1.7", contentType = "application/pdf")
                    "/pic.png" -> responseOf(req, 200, "PNG", contentType = "image/png")
                    "/huge.html" -> responseOf(
                        req,
                        200,
                        "<html>ok</html>",
                        contentType = "text/html",
                        headers = mapOf("Content-Length" to (3 * 1024 * 1024).toString()),
                    )
                    else -> responseOf(req, 200, "ok", contentType = "text/plain")
                }
            },
            dnsResolver = publicDns,
        )

        for (path in listOf("/doc.pdf", "/pic.png", "/huge.html")) {
            try {
                engine.webFetch("https://example.com$path")
                fail("Expected IllegalArgumentException for $path")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun webSearchConfiguredProvidersTakePriorityAndFallBackOn429And5xx() {
        val seenHosts = mutableListOf<String>()
        val ddgHtml = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fwhatsnew22.html">Kotlin 2.2 Docs</a>
            <a class="result__snippet">Official Kotlin 2.2 release notes.</a>
        """.trimIndent()
        val braveJson = """
            {"web":{"results":[{"title":"Brave Result","url":"https://developer.android.com/agp","description":"AGP 8.9 updates"}]}}
        """.trimIndent()
        val tavilyJson = """
            {"results":[{"title":"Tavily Result","url":"https://tavily.example.com/a","content":"Tavily snippet"}]}
        """.trimIndent()
        val exaJson = """
            {"results":[{"title":"Exa Result","url":"https://exa.example.com/b","highlights":["Exa highlight"]}]}
        """.trimIndent()
        val searxJson = """
            {"results":[{"title":"SearXNG Result","url":"https://searx.example.com/c","content":"SearXNG snippet"}]}
        """.trimIndent()

        var braveStatus = 200
        var tavilyStatus = 200

        val client = mockClient { req ->
            seenHosts.add(req.url.host)
            when (req.url.host) {
                "api.search.brave.com" -> {
                    assertEquals("brave-secret", req.header("X-Subscription-Token"))
                    responseOf(req, braveStatus, braveJson, "application/json")
                }
                "api.tavily.com" -> responseOf(req, tavilyStatus, tavilyJson, "application/json")
                "api.exa.ai" -> {
                    assertEquals("exa-secret", req.header("x-api-key"))
                    responseOf(req, 200, exaJson, "application/json")
                }
                "search.myhome.lan" -> responseOf(req, 200, searxJson, "application/json")
                "html.duckduckgo.com" -> responseOf(req, 200, ddgHtml, "text/html")
                else -> responseOf(req, 404, "", "text/plain")
            }
        }

        // 1. Brave primary succeeds
        val braveEngine = WebResearchEngine(
            httpClient = client,
            configProvider = { WebSearchConfig(provider = WebSearchProvider.BRAVE, apiKey = "brave-secret") },
        )
        val braveOut = braveEngine.webSearch("kotlin 2.2")
        assertTrue(braveOut.contains("Provider: Brave"))
        assertTrue(braveOut.contains("https://developer.android.com/agp"))
        assertFalse(braveOut.contains("fell back"))

        // 2. Brave HTTP 429 -> falls back to keyless provider and notes fallback
        braveStatus = 429
        val braveFallback = braveEngine.webSearch("kotlin 2.2")
        assertTrue(braveFallback.contains("Provider: Default (Keyless)"))
        assertTrue(braveFallback.contains("HTTP 429"))
        assertTrue(braveFallback.contains("fell back"))
        assertTrue(braveFallback.contains("https://kotlinlang.org/docs/whatsnew22.html"))

        // 3. Tavily HTTP 503 -> falls back to keyless provider
        tavilyStatus = 503
        val tavilyEngine = WebResearchEngine(
            httpClient = client,
            configProvider = { WebSearchConfig(provider = WebSearchProvider.TAVILY, apiKey = "tavily-secret") },
        )
        val tavilyFallback = tavilyEngine.webSearch("kotlin 2.2")
        assertTrue(tavilyFallback.contains("HTTP 503"))
        assertTrue(tavilyFallback.contains("fell back"))
        assertTrue(tavilyFallback.contains("https://kotlinlang.org/docs/whatsnew22.html"))

        // 4. Exa primary succeeds
        val exaEngine = WebResearchEngine(
            httpClient = client,
            configProvider = { WebSearchConfig(provider = WebSearchProvider.EXA, apiKey = "exa-secret") },
        )
        val exaOut = exaEngine.webSearch("kotlin 2.2")
        assertTrue(exaOut.contains("Provider: Exa"))
        assertTrue(exaOut.contains("Exa highlight"))

        // 5. SearXNG primary succeeds
        val searxEngine = WebResearchEngine(
            httpClient = client,
            configProvider = {
                WebSearchConfig(provider = WebSearchProvider.SEARXNG, searxngUrl = "https://search.myhome.lan")
            },
        )
        val searxOut = searxEngine.webSearch("kotlin 2.2")
        assertTrue(searxOut.contains("Provider: SearXNG"))
        assertTrue(searxOut.contains("SearXNG snippet"))
    }

    @Test
    fun citationExtractorBuildsDedupedChipsOnlyForWebResearchTurns() {
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Check my notes"),
            TimelineItem.ToolCallBlock(
                id = "tc1",
                toolCallId = "c1",
                title = "notes_search",
                kind = "mcp",
                status = "completed",
                detail = "MEMORY.md:1: https://example.com/ignored",
            ),
            TimelineItem.AssistantMessage(id = "a1", text = "Found [note](https://example.com/ignored)."),
            TimelineItem.UserMessage(id = "u2", text = "What changed in Kotlin 2.2?"),
            TimelineItem.ToolCallBlock(
                id = "tc2",
                toolCallId = "c2",
                title = "agynt-android:web_search",
                kind = "mcp",
                status = "completed",
                detail = """
                    1. What's new in Kotlin 2.2
                       URL: https://www.kotlinlang.org/docs/whatsnew22.html
                    2. AGP 8.9 Release Notes
                       URL: https://developer.android.com/build/releases/gradle-plugin
                """.trimIndent(),
            ),
            TimelineItem.ToolCallBlock(
                id = "tc3",
                toolCallId = "c3",
                title = "web_fetch",
                kind = "mcp",
                status = "completed",
                detail = """{"url":"https://www.kotlinlang.org/docs/whatsnew22.html"}""",
            ),
            TimelineItem.AssistantMessage(
                id = "a2",
                text = "See [What's new](https://www.kotlinlang.org/docs/whatsnew22.html) and [JetBrains/kotlin](https://github.com/JetBrains/kotlin).",
            ),
        )

        // Turn 1 had no web_search/web_fetch -> no citations
        assertTrue(WebCitationExtractor.extractTurnCitations(timeline, "a1").isEmpty())

        // Turn 2 had web_search + web_fetch -> 3 deduplicated citations
        val citations = WebCitationExtractor.extractTurnCitations(timeline, "a2")
        assertEquals(3, citations.size)
        assertEquals("kotlinlang.org · What's new", citations[0].displayLabel())
        assertEquals("github.com · JetBrains/kotlin", citations[1].displayLabel())
        assertEquals("developer.android.com", citations[2].domain)
        assertNotNull(citations.firstOrNull { it.url == "https://developer.android.com/build/releases/gradle-plugin" })

        assertEquals("Web Search", WebCitationExtractor.formatWebToolTitle("agynt-android:web_search"))
        assertEquals("Web Fetch", WebCitationExtractor.formatWebToolTitle("web_fetch"))
        assertEquals("Read file", WebCitationExtractor.formatWebToolTitle("Read file"))
    }

    @Test
    fun extractReadableHtmlHandles120CharThresholdAndFallbackBoundary() {
        // 1. Preferred content >= 120 chars (exact 120-char boundary) returns preferred and excludes chrome blocks
        val mainBody120 = "A".repeat(120)
        val exact120Html = """
            <html>
            <body>
              <header>${"Header chrome ".repeat(40)}</header>
              <nav>Nav links here</nav>
              <main><p>$mainBody120</p></main>
              <footer>Footer chrome</footer>
            </body>
            </html>
        """.trimIndent()
        val (_, exact120Text) = WebResearchEngine.extractReadableHtml(exact120Html)
        assertEquals(mainBody120, exact120Text)
        assertFalse(exact120Text.contains("Header chrome"))

        // 1b. Title whitespace normalization and entity decoding
        val titledHtml = """
            <html>
            <head><title>  Threshold   &amp;  Test  </title></head>
            <body><main><p>$mainBody120</p></main></body>
            </html>
        """.trimIndent()
        val (aboveTitle, aboveText) = WebResearchEngine.extractReadableHtml(titledHtml)
        assertEquals("Threshold & Test", aboveTitle)
        assertTrue(aboveText.contains(mainBody120))

        // 2. Content living inside chrome (<header>, <nav>, <footer>, <aside>, <form>) triggers fallback
        val chromeOnlyHtml = """
            <html>
            <body>
              <header>Primary Header Announcement</header>
              <nav>Navigation Menu Content</nav>
              <aside>Sidebar Details</aside>
              <form>Form Instructions</form>
              <footer>Footer Legal Notice</footer>
            </body>
            </html>
        """.trimIndent()
        val (_, chromeOnlyText) = WebResearchEngine.extractReadableHtml(chromeOnlyHtml)
        assertTrue(chromeOnlyText.contains("Primary Header Announcement"))
        assertTrue(chromeOnlyText.contains("Navigation Menu Content"))
        assertTrue(chromeOnlyText.contains("Sidebar Details"))
        assertTrue(chromeOnlyText.contains("Form Instructions"))
        assertTrue(chromeOnlyText.contains("Footer Legal Notice"))

        // 3. Below 120 chars, cleanedPreferred.length * 4 >= cleanedFallback.length keeps preferred
        // preferred = 20 chars ("P".repeat(20)), fallback = 20 + 1 (\n) + 59 = 80 chars -> 20 * 4 == 80 -> preferred wins
        val preferredExact = "P".repeat(20)
        val chromeExact = "C".repeat(59)
        val boundaryKeepPreferredHtml = """
            <html><body><header>$chromeExact</header><main>$preferredExact</main></body></html>
        """.trimIndent()
        val (_, boundaryPreferredText) = WebResearchEngine.extractReadableHtml(boundaryKeepPreferredHtml)
        assertEquals(preferredExact, boundaryPreferredText)

        // 4. Below 120 chars, cleanedPreferred.length * 4 < cleanedFallback.length uses fallback
        // preferred = 20 chars, fallback = 20 + 1 (\n) + 60 = 81 chars -> 20 * 4 (80) < 81 -> fallback wins
        val chromeExceed = "C".repeat(60)
        val boundaryUseFallbackHtml = """
            <html><body><header>$chromeExceed</header><main>$preferredExact</main></body></html>
        """.trimIndent()
        val (_, boundaryFallbackText) = WebResearchEngine.extractReadableHtml(boundaryUseFallbackHtml)
        assertTrue(boundaryFallbackText.contains(chromeExceed))
        assertTrue(boundaryFallbackText.contains(preferredExact))
    }

    @Test
    fun normalizeWhitespaceCollapsesHorizontalSpaceAndExcessNewlines() {
        val raw = "  hello\t\t\u00A0world  \r\n\r\n\r\n  second   line\rthird\tline  \n\n\n\nfourth  "
        val expected = "hello world\n\nsecond line\nthird line\n\nfourth"
        assertEquals(expected, WebResearchEngine.normalizeWhitespace(raw))
        assertEquals("", WebResearchEngine.normalizeWhitespace("   \t\u00A0\r\n  "))
    }

    @Test
    fun decodeHtmlEntitiesHandlesNamedNumericInvalidAndSinglePassCases() {
        // Fast path without '&'
        assertEquals("plain text without entities", WebResearchEngine.decodeHtmlEntities("plain text without entities"))

        // All 14 named / common entities
        val namedInput =
            "a&nbsp;b &amp; &lt;tag&gt; &quot;hi&quot; &#39;s&apos; &mdash; &ndash; &hellip; &lsquo;a&rsquo; &ldquo;b&rdquo;"
        val namedExpected =
            "a b & <tag> \"hi\" 's' — – … ‘a’ “b”"
        assertEquals(namedExpected, WebResearchEngine.decodeHtmlEntities(namedInput))

        // Decimal, hex (lowercase and uppercase X), leading zeros, and supplementary code point
        assertEquals("A B C 😀", WebResearchEngine.decodeHtmlEntities("&#65; &#x42; &#X0043; &#x1F600;"))

        // Double-encoded entities decode once (single-pass standard HTML behavior)
        assertEquals("&lt;script&gt;", WebResearchEngine.decodeHtmlEntities("&amp;lt;script&amp;gt;"))

        // Unknown entities, invalid numeric code points, overflow, empty, and stray ampersands remain verbatim
        val edgeInput = "&unknown; &#; &#x; &#12a; &#x12g; &#x110000; &#99999999999999999999; a & b &&amp; &unterminated"
        val edgeExpected = "&unknown; &#; &#x; &#12a; &#x12g; &#x110000; &#99999999999999999999; a & b && &unterminated"
        assertEquals(edgeExpected, WebResearchEngine.decodeHtmlEntities(edgeInput))
    }
}
