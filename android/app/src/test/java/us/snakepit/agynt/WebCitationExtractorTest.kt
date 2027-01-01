package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ui.WebCitation
import us.snakepit.agynt.ui.WebCitationExtractor

class WebCitationExtractorTest {

    private fun extractViaSplit(
        items: List<TimelineItem>,
        assistantMessageId: String,
        maxCitations: Int = 8,
    ): List<WebCitation> {
        val assistantMsg = items.firstOrNull {
            it is TimelineItem.AssistantMessage && it.id == assistantMessageId
        } as? TimelineItem.AssistantMessage ?: return emptyList()
        val byAssistant = WebCitationExtractor.collectTurnWebToolsByAssistantId(items)
        val turnWebTools = byAssistant[assistantMessageId].orEmpty()
        if (turnWebTools.isEmpty()) return emptyList()
        val toolCitations = WebCitationExtractor.extractToolCitations(turnWebTools)
        return WebCitationExtractor.mergeTurnCitations(
            assistantText = assistantMsg.text,
            toolCitations = toolCitations,
            maxCitations = maxCitations,
        )
    }

    @Test
    fun splitExtractionMatchesExtractTurnCitationsAcrossAllFormatsAndOrder() {
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Research Kotlin and Android"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "agynt-android:web_search",
                kind = "mcp",
                status = "completed",
                detail = """
                    1. Kotlin   2.2   Release Notes
                       URL: https://www.kotlinlang.org/docs/whatsnew22.html/
                    2. Android Gradle Plugin 8.9
                       URL: https://developer.android.com/build/releases/gradle-plugin.
                """.trimIndent(),
            ),
            TimelineItem.ToolCallBlock(
                id = "t2",
                toolCallId = "c2",
                title = "web_fetch",
                kind = "mcp",
                status = "completed",
                detail = """
                    Title: Jetpack   Compose   Performance
                    URL: https://developer.android.com/develop/ui/compose/performance
                    {"url":"https:\/\/blog.jetbrains.com\/kotlin\/2025\/whats-new\/"}
                    Also referenced https://github.com/JetBrains/kotlin, and https://example.org/bare-tool.
                """.trimIndent(),
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = """
                    Check [Kotlin Docs](https://www.kotlinlang.org/docs/whatsnew22.html)
                    and [   ](https://developer.android.com/develop/ui/compose/performance)
                    plus bare fallback https://android-developers.googleblog.com/2025/compose.html.
                """.trimIndent(),
            ),
        )

        // With maxCitations = 6, markdown + tool citations fill the cap and bare-URL fallback is skipped.
        val directCapped = WebCitationExtractor.extractTurnCitations(timeline, "a1", maxCitations = 6)
        val splitCapped = extractViaSplit(timeline, "a1", maxCitations = 6)

        assertEquals(directCapped, splitCapped)
        assertEquals(6, splitCapped.size)
        // Markdown links come first; blank title gets upgraded from fetch header tool output.
        assertEquals("https://www.kotlinlang.org/docs/whatsnew22.html", splitCapped[0].url)
        assertEquals("Kotlin Docs", splitCapped[0].title)
        assertEquals("https://developer.android.com/develop/ui/compose/performance", splitCapped[1].url)
        assertEquals("Jetpack Compose Performance", splitCapped[1].title)
        // Remaining tool citations in order (numbered, escaped JSON, bare tool URL).
        assertEquals("https://developer.android.com/build/releases/gradle-plugin", splitCapped[2].url)
        assertEquals("Android Gradle Plugin 8.9", splitCapped[2].title)
        assertEquals("https://blog.jetbrains.com/kotlin/2025/whats-new/", splitCapped[3].url)
        assertEquals("https://github.com/JetBrains/kotlin", splitCapped[4].url)
        assertEquals("https://example.org/bare-tool", splitCapped[5].url)

        // With default maxCitations = 8, bare URL fallback from assistant text is also included.
        val directMore = WebCitationExtractor.extractTurnCitations(timeline, "a1")
        val splitMore = extractViaSplit(timeline, "a1")
        assertEquals(directMore, splitMore)
        assertEquals(7, splitMore.size)
        assertEquals("https://android-developers.googleblog.com/2025/compose.html", splitMore[6].url)
    }

    @Test
    fun uncappedToolExtractionUpgradesBlankMarkdownTitleBeyondMaxCitations() {
        val numberedResults = (1..10).joinToString("\n") { idx ->
            "$idx. Result Title $idx\n   URL: https://example$idx.com/page"
        }
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Search"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = numberedResults,
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = "See [   ](https://example10.com/page) for details.",
            ),
        )

        val direct = WebCitationExtractor.extractTurnCitations(timeline, "a1", maxCitations = 4)
        val split = extractViaSplit(timeline, "a1", maxCitations = 4)

        assertEquals(direct, split)
        assertEquals(4, split.size)
        assertEquals("https://example10.com/page", split[0].url)
        assertEquals("Result Title 10", split[0].title)
    }

    @Test
    fun assistantTextWithoutHttpUsesFastPathAndMatchesDirectExtraction() {
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Search"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = """
                    1. First Result
                       URL: https://first.example.com/a
                    2. Second Result
                       URL: https://second.example.com/b
                    3. Third Result
                       URL: https://third.example.com/c
                """.trimIndent(),
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = "Here is a plain summary with no links at all.",
            ),
        )

        val direct = WebCitationExtractor.extractTurnCitations(timeline, "a1", maxCitations = 2)
        val split = extractViaSplit(timeline, "a1", maxCitations = 2)

        assertEquals(direct, split)
        assertEquals(2, split.size)
        assertEquals("First Result", split[0].title)
        assertEquals("Second Result", split[1].title)
    }

    @Test
    fun emptyWebToolOutputStillExtractsCitationsFromAssistantText() {
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Search"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = "",
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = "Read [Kotlin](https://kotlinlang.org) or https://developer.android.com/docs.",
            ),
        )

        val byAssistant = WebCitationExtractor.collectTurnWebToolsByAssistantId(timeline)
        assertEquals(1, byAssistant["a1"]?.size)
        val toolCitations = WebCitationExtractor.extractToolCitations(byAssistant["a1"].orEmpty())
        assertTrue(toolCitations.isEmpty())

        val direct = WebCitationExtractor.extractTurnCitations(timeline, "a1")
        val split = extractViaSplit(timeline, "a1")

        assertEquals(direct, split)
        assertEquals(2, split.size)
        assertEquals("Kotlin", split[0].title)
        assertEquals("developer.android.com", split[1].domain)
    }

    @Test
    fun duplicateAssistantIdsMatchIndexOfFirstSemantics() {
        // Case 1: First duplicate has NO web tools, second duplicate has web tools.
        val timelineFirstEmpty = listOf(
            TimelineItem.UserMessage(id = "u1", text = "No web"),
            TimelineItem.AssistantMessage(id = "dup", text = "See https://first.example.com"),
            TimelineItem.UserMessage(id = "u2", text = "With web"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = "1. Later\n   URL: https://later.example.com",
            ),
            TimelineItem.AssistantMessage(id = "dup", text = "See https://second.example.com"),
        )
        assertEquals(
            WebCitationExtractor.extractTurnCitations(timelineFirstEmpty, "dup"),
            extractViaSplit(timelineFirstEmpty, "dup"),
        )
        assertTrue(extractViaSplit(timelineFirstEmpty, "dup").isEmpty())

        // Case 2: First duplicate has tool1, second duplicate has tool2.
        val timelineFirstWithTool = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Turn 1"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = "1. First\n   URL: https://first.example.com",
            ),
            TimelineItem.AssistantMessage(id = "dup", text = "First reply"),
            TimelineItem.UserMessage(id = "u2", text = "Turn 2"),
            TimelineItem.ToolCallBlock(
                id = "t2",
                toolCallId = "c2",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = "1. Second\n   URL: https://second.example.com",
            ),
            TimelineItem.AssistantMessage(id = "dup", text = "Second reply"),
        )
        val direct = WebCitationExtractor.extractTurnCitations(timelineFirstWithTool, "dup")
        val split = extractViaSplit(timelineFirstWithTool, "dup")
        assertEquals(direct, split)
        assertEquals(listOf("https://first.example.com"), split.map { it.url })
    }

    @Test
    fun multipleAssistantMessagesInSameTurnReceiveIncrementalToolSnapshots() {
        val timeline = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Multi-step research"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "c1",
                title = "web_search",
                kind = "mcp",
                status = "completed",
                detail = "1. Step One\n   URL: https://one.example.com",
            ),
            TimelineItem.AssistantMessage(id = "a1", text = "Initial findings"),
            TimelineItem.ToolCallBlock(
                id = "t2",
                toolCallId = "c2",
                title = "web_fetch",
                kind = "mcp",
                status = "completed",
                detail = "Title: Step Two\nURL: https://two.example.com",
            ),
            TimelineItem.AssistantMessage(id = "a2", text = "Final findings"),
        )

        assertEquals(
            WebCitationExtractor.extractTurnCitations(timeline, "a1"),
            extractViaSplit(timeline, "a1"),
        )
        assertEquals(
            WebCitationExtractor.extractTurnCitations(timeline, "a2"),
            extractViaSplit(timeline, "a2"),
        )
        assertEquals(listOf("https://one.example.com"), extractViaSplit(timeline, "a1").map { it.url })
        assertEquals(
            listOf("https://one.example.com", "https://two.example.com"),
            extractViaSplit(timeline, "a2").map { it.url },
        )
    }

    @Test
    fun internalHelpersAndContractsRemainIntact() {
        assertEquals("https://example.com/path", WebCitationExtractor.sanitizeUrl("  https://example.com/path.,;) "))
        assertNull(WebCitationExtractor.sanitizeUrl("ftp://example.com/file"))
        assertNull(WebCitationExtractor.sanitizeUrl("not a url"))

        assertEquals("kotlinlang.org", WebCitationExtractor.extractDomain("https://www.kotlinlang.org/docs"))
        assertEquals("example.com", WebCitationExtractor.extractDomain("http://EXAMPLE.COM/test"))
        assertNull(WebCitationExtractor.extractDomain("not a url"))

        val webTool = TimelineItem.ToolCallBlock(
            id = "t1",
            toolCallId = "c1",
            title = "web_search",
            kind = "mcp",
            status = "completed",
        )
        val nonWebTool = TimelineItem.ToolCallBlock(
            id = "t2",
            toolCallId = "c2",
            title = "read_file",
            kind = "mcp",
            status = "completed",
        )
        assertTrue(WebCitationExtractor.isWebResearchToolCall(webTool))
        assertFalse(WebCitationExtractor.isWebResearchToolCall(nonWebTool))
        assertEquals("Web Search", WebCitationExtractor.formatWebToolTitle("agynt-android:web_search"))
        assertEquals("Web Fetch", WebCitationExtractor.formatWebToolTitle("mcp__web_fetch"))
    }
}
