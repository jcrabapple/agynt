package us.snakepit.agynt

import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.ui.AgyntMdBlock
import us.snakepit.agynt.ui.IncrementalMarkdownParser
import us.snakepit.agynt.ui.TableAlignment
import us.snakepit.agynt.ui.buildInlineAnnotatedString
import us.snakepit.agynt.ui.headingTextStyleForLevel
import us.snakepit.agynt.ui.isLazyListPinnedToBottom

class AgyntMarkdownParserTest {

    @Test
    fun parsesHeadingsListsQuotesRulesAndClosedAndUnclosedCodeFences() {
        val md = """
            # Heading 1

            Hello **world**

            - One
            - Two

            1. First
            2. Second

            > A quote

            ---

            ```kotlin
            println("hi")
            ```

            ```bash
            echo streaming
        """.trimIndent()

        val blocks = AgyntMarkdownParser.parseBlocks(md)
        assertEquals(8, blocks.size)
        assertEquals(AgyntMdBlock.Heading(1, "Heading 1"), blocks[0])
        assertEquals(AgyntMdBlock.Paragraph("Hello **world**"), blocks[1])
        assertEquals(AgyntMdBlock.ListBlock(false, listOf("One", "Two")), blocks[2])
        assertEquals(AgyntMdBlock.ListBlock(true, listOf("First", "Second"), 1), blocks[3])
        assertEquals(AgyntMdBlock.BlockQuote("A quote"), blocks[4])
        assertEquals(AgyntMdBlock.Rule, blocks[5])
        assertTrue((blocks[6] as AgyntMdBlock.CodeFence).isClosed)
        assertEquals("kotlin", (blocks[6] as AgyntMdBlock.CodeFence).language)
        assertFalse((blocks[7] as AgyntMdBlock.CodeFence).isClosed)
        assertEquals("bash", (blocks[7] as AgyntMdBlock.CodeFence).language)
    }

    @Test
    fun stripsMarkdownForPlainPreviews() {
        val md = """
            ### Morning Briefing
            Here's **today** with *italic* and `code`!
            - [SOUL.md](file:///root/agynt/SOUL.md) — persona
            - [Antigravity](https://antigravity.google)
            ```bash
            echo ok
            ```
        """.trimIndent()
        val preview = AgyntMarkdownParser.toPlainPreview(md, 200)
        assertFalse(preview.contains("**"))
        assertFalse(preview.contains("`"))
        assertFalse(preview.contains("file://"))
        assertFalse(preview.contains("###"))
        assertTrue(preview.contains("Morning Briefing"))
        assertTrue(preview.contains("today"))
        assertTrue(preview.contains("italic"))
        assertTrue(preview.contains("code"))
        assertTrue(preview.contains("SOUL.md"))
        assertTrue(preview.contains("Antigravity"))
    }

    @Test
    fun parsesRecursiveInlineCodeAndHandlesFileVsWebLinks() {
        val colors = AgyntThemePreset.OBSIDIAN.colors()

        val boldWithCode = buildInlineAnnotatedString("**Notes in `/root/agynt/`**", colors)
        assertEquals("Notes in /root/agynt/", boldWithCode.text)
        assertFalse(boldWithCode.text.contains("*"))
        assertFalse(boldWithCode.text.contains("`"))

        val fileLink = buildInlineAnnotatedString("[SOUL.md](file:///root/agynt/SOUL.md)", colors)
        assertEquals("SOUL.md", fileLink.text)
        assertEquals(0, fileLink.getLinkAnnotations(0, fileLink.length).size)

        val webLink = buildInlineAnnotatedString("[Antigravity](https://antigravity.google)", colors)
        assertEquals("Antigravity", webLink.text)
        assertEquals(1, webLink.getLinkAnnotations(0, webLink.length).size)
    }

    @Test
    fun incrementalParserMatchesFullParseAcross300StreamingPrefixes() {
        val doc = buildBenchmarkDocument(targetBytes = 10_240)
        val prefixes = buildStreamingPrefixes(doc, count = 300)
        val incremental = IncrementalMarkdownParser()

        prefixes.forEachIndexed { idx, prefix ->
            val expected = AgyntMarkdownParser.parseBlocks(prefix)
            val actual = incremental.update(prefix)
            assertEquals("Mismatch at prefix #$idx (len=${prefix.length})", expected, actual)
        }
    }

    @Test
    fun incrementalParserHandlesMidFenceMidListMidBlockquoteRuleMergeCrlfAndNonAppend() {
        val incremental = IncrementalMarkdownParser()

        // Mid-fence -> closing fence -> trailing newline -> next paragraph
        val fenceSteps = listOf(
            "```kotlin\nval a = 1",
            "```kotlin\nval a = 1\nval b = 2\n",
            "```kotlin\nval a = 1\nval b = 2\n```",
            "```kotlin\nval a = 1\nval b = 2\n```\n",
            "```kotlin\nval a = 1\nval b = 2\n```\nAfter fence",
        )
        for (step in fenceSteps) {
            assertEquals(AgyntMarkdownParser.parseBlocks(step), incremental.update(step))
        }

        // Mid-list: single '-' / digit becoming list items
        val listSteps = listOf(
            "- One\n-",
            "- One\n- Two\n- Three",
            "- One\n- Two\n- Three\n\n1. First\n2",
            "- One\n- Two\n- Three\n\n1. First\n2. Second\n",
        )
        val listParser = IncrementalMarkdownParser()
        for (step in listSteps) {
            assertEquals(AgyntMarkdownParser.parseBlocks(step), listParser.update(step))
        }

        // Mid-blockquote with trailing whitespace line turning into another quote line
        val quoteSteps = listOf(
            "> Line 1\n  ",
            "> Line 1\n  > Line 2",
            "> Line 1\n  > Line 2\n\nNext",
        )
        val quoteParser = IncrementalMarkdownParser()
        for (step in quoteSteps) {
            assertEquals(AgyntMarkdownParser.parseBlocks(step), quoteParser.update(step))
        }

        // Paragraph followed by '---' (Rule) then 'a' turning it into '---a' (merges into Paragraph)
        val ruleMergeParser = IncrementalMarkdownParser()
        val ruleSteps = listOf(
            "Hello\n---",
            "Hello\n---a",
            "Hello\n---a\n---",
            "Hello\n---a\n---\nAfter rule",
        )
        for (step in ruleSteps) {
            assertEquals(AgyntMarkdownParser.parseBlocks(step), ruleMergeParser.update(step))
        }

        // CRLF split across chunks
        val crlfParser = IncrementalMarkdownParser()
        val crlfSteps = listOf(
            "# Title\r",
            "# Title\r\nFirst line\r",
            "# Title\r\nFirst line\r\n\r",
            "# Title\r\nFirst line\r\n\r\nSecond paragraph",
        )
        for (step in crlfSteps) {
            assertEquals(AgyntMarkdownParser.parseBlocks(step), crlfParser.update(step))
        }

        // Non-append replacement, truncation, and empty reset
        assertEquals(
            AgyntMarkdownParser.parseBlocks("# Completely replaced\n\nNew body"),
            incremental.update("# Completely replaced\n\nNew body"),
        )
        assertEquals(
            AgyntMarkdownParser.parseBlocks("# Completely"),
            incremental.update("# Completely"),
        )
        assertEquals(emptyList<AgyntMdBlock>(), incremental.update(""))
    }

    @Test
    fun toPlainPreviewMatchesLegacyBehaviorAndStaysFastOn100KbInput() {
        val cases = listOf(
            "",
            "   \n\t\r\n  ",
            "# Heading 1\n## Heading 2\n###### Heading 6",
            "```kotlin\nfun main() = println(\"hi\")\n```\nAfter fence",
            "~~~bash\necho ok\n~~~\nDone",
            "- [SOUL.md](file:///root/agynt/SOUL.md) — persona\n* [Web](https://example.com/a/b?x=1)\n+ Plain bullet",
            "> Quoted **bold** and __alt bold__ and *italic* and ~~strike~~ and `inline`",
            "> - Nested quote bullet with **unclosed and __dangling and ~~tilde and `tick",
            "Line 1\r\n\r\n   Line 2   with\t\tmultiple   spaces\nLine 3",
            "## > - **Combo** [Link](https://a.test) *end*",
        )

        for (md in cases) {
            for (maxChars in listOf(0, 10, 50, 140, 160, 200)) {
                assertEquals(
                    "Mismatch for maxChars=$maxChars on: $md",
                    legacyToPlainPreview(md, maxChars),
                    AgyntMarkdownParser.toPlainPreview(md, maxChars),
                )
            }
        }

        // 100 KB multi-line Markdown input
        val largeMultiLine = buildBenchmarkDocument(targetBytes = 102_400)
        assertEquals(
            legacyToPlainPreview(largeMultiLine, 160),
            AgyntMarkdownParser.toPlainPreview(largeMultiLine, 160),
        )

        // 100 KB single-line input
        val largeSingleLine = "Hello **world** with [link](https://example.com) and `code` ".repeat(1_800)
        assertEquals(
            legacyToPlainPreview(largeSingleLine, 160),
            AgyntMarkdownParser.toPlainPreview(largeSingleLine, 160),
        )

        // Timing check on 100 KB input (should be sub-millisecond)
        repeat(3) { AgyntMarkdownParser.toPlainPreview(largeMultiLine, 160) }
        val startNs = System.nanoTime()
        repeat(20) { AgyntMarkdownParser.toPlainPreview(largeMultiLine, 160) }
        val avgMs = (System.nanoTime() - startNs) / 20.0 / 1_000_000.0
        assertTrue("Expected 100 KB toPlainPreview to average < 10 ms, was ${"%.3f".format(avgMs)} ms", avgMs < 10.0)
    }

    @Test
    fun streamingMarkdownParseAndPreviewBenchmarkMeetsUnder35MsMedian() {
        val doc = buildBenchmarkDocument(targetBytes = 10_240)
        val prefixes = buildStreamingPrefixes(doc, count = 300)
        val colors = AgyntThemePreset.OBSIDIAN.colors()

        fun runPass(): Long {
            val start = System.nanoTime()
            val parser = IncrementalMarkdownParser()
            val inlineCache = HashMap<String, androidx.compose.ui.text.AnnotatedString>()
            for (prefix in prefixes) {
                val blocks = parser.update(prefix)
                for (block in blocks) {
                    when (block) {
                        is AgyntMdBlock.Heading -> inlineCache.getOrPut(block.text) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        is AgyntMdBlock.Paragraph -> inlineCache.getOrPut(block.text) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        is AgyntMdBlock.ListBlock -> {
                            for (item in block.items) {
                                inlineCache.getOrPut(item) {
                                    buildInlineAnnotatedString(item, colors)
                                }
                            }
                        }
                        is AgyntMdBlock.BlockQuote -> inlineCache.getOrPut(block.text) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        is AgyntMdBlock.Table -> {
                            for (h in block.headers) {
                                inlineCache.getOrPut(h) { buildInlineAnnotatedString(h, colors) }
                            }
                            for (row in block.rows) {
                                for (cell in row) {
                                    inlineCache.getOrPut(cell) { buildInlineAnnotatedString(cell, colors) }
                                }
                            }
                        }
                        is AgyntMdBlock.CodeFence,
                        is AgyntMdBlock.MathBlock,
                        is AgyntMdBlock.MermaidBlock,
                        is AgyntMdBlock.HtmlPreviewBlock,
                        AgyntMdBlock.Rule,
                        -> Unit
                    }
                }
                AgyntMarkdownParser.toPlainPreview(prefix, 160)
            }
            return System.nanoTime() - start
        }

        // 2 warmup runs + 5 measured runs (matches Phase 1 Metric 2 benchmark protocol)
        repeat(2) { runPass() }
        val measuredMs = List(5) { runPass() / 1_000_000.0 }.sorted()
        val medianMs = measuredMs[measuredMs.size / 2]
        println(
            "Metric 2 (Streaming Markdown Parse & Preview Cost): " +
                "median=${"%.2f".format(medianMs)} ms, min=${"%.2f".format(measuredMs.first())} ms, " +
                "max=${"%.2f".format(measuredMs.last())} ms",
        )
        assertTrue(
            "Expected Metric 2 median < 35 ms (baseline 272.02 ms), got ${"%.2f".format(medianMs)} ms",
            medianMs < 35.0,
        )
    }

    private fun buildBenchmarkDocument(targetBytes: Int): String {
        val section = """
            ## Architecture Notes

            Here is a **streaming** update with *italic*, ~~deprecated~~, `inlineCode()`, [Docs](https://example.com/docs), and [SOUL.md](file:///root/agynt/SOUL.md).

            - First bullet with **nested `code`** and clarity
            - Second bullet referencing [Agynt](https://github.com/jcrabapple/agynt)

            1. Measure baseline performance
            2. Apply incremental block parsing

            > Blockquote reminding us to keep **visual parity** intact.

            ---

            ```kotlin
            fun streamChunk(prefix: String): Int {
                return prefix.length
            }
            ```

        """.trimIndent() + "\n\n"

        val sb = StringBuilder(targetBytes + section.length)
        var idx = 1
        while (sb.length < targetBytes - 64) {
            sb.append("# Section ").append(idx++).append("\n\n")
            sb.append(section)
        }
        sb.append("```bash\necho still streaming...")
        return sb.toString().take(targetBytes)
    }

    private fun buildStreamingPrefixes(doc: String, count: Int): List<String> {
        return List(count) { i ->
            val end = ((i + 1).toLong() * doc.length / count).toInt().coerceIn(1, doc.length)
            doc.substring(0, end)
        }
    }

    private fun legacyToPlainPreview(markdown: String, maxChars: Int): String {
        if (markdown.isBlank()) return ""
        val cleaned = markdown
            .replace("\r\n", "\n")
            .replace(Regex("""(?m)^\s*(?:```|~~~).*$"""), " ")
            .replace(Regex("""\[([^\]\n]+)\]\(([^\s)]+)\)"""), "$1")
            .replace(Regex("""(?m)^\s*#{1,6}\s+"""), "")
            .replace(Regex("""(?m)^\s*>\s?"""), "")
            .replace(Regex("""(?m)^\s*[-*+]\s+"""), "• ")
            .replace(Regex("""\*\*([^*\n]+)\*\*|__([^_\n]+)__""")) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
            .replace(Regex("""~~([^~\n]+)~~"""), "$1")
            .replace(Regex("""\*([^*\n]+)\*"""), "$1")
            .replace("`", "")
            .replace("**", "")
            .replace("__", "")
            .replace("~~", "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return cleaned.take(maxChars)
    }

    @Test
    fun parsesGfmPipeTablesWithAlignmentsEscapedPipesAndStreamingPrefixes() {
        val md = """
            Intro paragraph before table
            | Option | SSH calls | Latency |
            | :--- | :---: | ---: |
            | Local cache | 1 per open | Instant |
            | Pooled \| SFTP | Reused | Low |

            After table
        """.trimIndent()

        val blocks = AgyntMarkdownParser.parseBlocks(md)
        assertEquals(3, blocks.size)
        assertEquals(AgyntMdBlock.Paragraph("Intro paragraph before table"), blocks[0])
        assertEquals(
            AgyntMdBlock.Table(
                headers = listOf("Option", "SSH calls", "Latency"),
                rows = listOf(
                    listOf("Local cache", "1 per open", "Instant"),
                    listOf("Pooled | SFTP", "Reused", "Low"),
                ),
                alignments = listOf(TableAlignment.LEFT, TableAlignment.CENTER, TableAlignment.RIGHT),
            ),
            blocks[1],
        )
        assertEquals(AgyntMdBlock.Paragraph("After table"), blocks[2])

        // Incremental parser must match full parse on every streaming character prefix of the table
        val incremental = IncrementalMarkdownParser()
        for (end in 1..md.length) {
            val prefix = md.substring(0, end)
            assertEquals(
                "Incremental mismatch at len=$end",
                AgyntMarkdownParser.parseBlocks(prefix),
                incremental.update(prefix),
            )
        }
    }

    @Test
    fun parsesH1ThroughH6HeadingsAndMaintainsMinimumBodyProseSize() {
        val md = """
            # H1 Title
            ## H2 Section
            ### H3 Subsection
            #### H4 Topic
            ##### H5 Subtopic
            ###### H6 Detail
        """.trimIndent()

        val blocks = AgyntMarkdownParser.parseBlocks(md)
        assertEquals(6, blocks.size)
        for (level in 1..6) {
            val heading = blocks[level - 1] as AgyntMdBlock.Heading
            assertEquals(level, heading.level)
            val style = headingTextStyleForLevel(level)
            assertTrue(
                "Heading H$level fontSize (${style.fontSize}) must be >= 16.sp",
                style.fontSize >= 16.sp,
            )
        }
        assertTrue(headingTextStyleForLevel(1).fontSize >= headingTextStyleForLevel(2).fontSize)
        assertTrue(headingTextStyleForLevel(2).fontSize >= headingTextStyleForLevel(3).fontSize)
        assertTrue(headingTextStyleForLevel(3).fontSize >= headingTextStyleForLevel(4).fontSize)
        assertTrue(headingTextStyleForLevel(4).fontSize >= headingTextStyleForLevel(5).fontSize)
        assertTrue(headingTextStyleForLevel(5).fontSize >= headingTextStyleForLevel(6).fontSize)
    }

    @Test
    fun parsesNestedUnorderedOrderedAndMixedLists() {
        val md = """
            - Local cache
              - Ideal for rapid file switching
              - Requires explicit invalidation
                - Deeper child
            - Pooled SFTP

            1. First step
              - Nested bullet under ordered
            2. Second step
        """.trimIndent()

        val blocks = AgyntMarkdownParser.parseBlocks(md)
        assertEquals(2, blocks.size)

        val unordered = blocks[0] as AgyntMdBlock.ListBlock
        assertFalse(unordered.ordered)
        assertEquals(
            listOf(
                "Local cache",
                "Ideal for rapid file switching",
                "Requires explicit invalidation",
                "Deeper child",
                "Pooled SFTP",
            ),
            unordered.items,
        )
        assertEquals(listOf(0, 1, 1, 2, 0), unordered.itemDepths)

        val ordered = blocks[1] as AgyntMdBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(listOf("First step", "Nested bullet under ordered", "Second step"), ordered.items)
        assertEquals(listOf(0, 1, 0), ordered.itemDepths)
        assertEquals(listOf(true, false, true), ordered.itemOrdered)
    }

    @Test
    fun stripsGfmTablePipesAndSeparatorsInPlainPreviews() {
        val md = """
            | Option | SSH calls | Latency |
            | --- | :---: | ---: |
            | **Local cache** | 1 per open | `Instant` |
        """.trimIndent()

        val preview = AgyntMarkdownParser.toPlainPreview(md, 160)
        assertFalse("Preview should not contain raw pipe characters: $preview", preview.contains("|"))
        assertFalse("Preview should not contain table separator dashes: $preview", preview.contains("---"))
        assertTrue(preview.contains("Option"))
        assertTrue(preview.contains("Local cache"))
        assertTrue(preview.contains("Instant"))
    }

    @Test
    fun isLazyListPinnedToBottomTracksViewportAndTallStreamingItems() {
        // Empty list is pinned
        assertTrue(isLazyListPinnedToBottom(0, null, null, 800))
        // Last item visible and within threshold
        assertTrue(isLazyListPinnedToBottom(5, 4, 820, 800, thresholdPx = 120))
        // User scrolled up to earlier items
        assertFalse(isLazyListPinnedToBottom(5, 2, 750, 800, thresholdPx = 120))
        // Last item is tall and extends far below viewport (user scrolled up inside long reply)
        assertFalse(isLazyListPinnedToBottom(5, 4, 1200, 800, thresholdPx = 120))
    }

    @Test
    fun parsesMathMermaidAndHtmlSvgBlocksIncludingStreamingPrefixes() {
        val md = """
            Intro with inline ${'$'}t_{delay} = \min(t_{max}, t_{base} \cdot 2^n)${'$'} formula.

            $$
            t_{delay} = \min(t_{max}, t_{base} \cdot 2^n) + \frac{jitter \cdot t_{base}}{2}
            $$

            ```mermaid
            sequenceDiagram
                Client->>Gateway: POST /jobs
                Gateway-->>Client: 200 OK
            ```

            ```html
            <div class="card">Hello</div>
            ```

            ```svg
            <svg viewBox="0 0 10 10"><circle cx="5" cy="5" r="4"/></svg>
            ```

            $$ E = mc^2 $$
        """.trimIndent()

        val blocks = AgyntMarkdownParser.parseBlocks(md)
        assertEquals(6, blocks.size)
        assertTrue(blocks[0] is AgyntMdBlock.Paragraph)
        val math1 = blocks[1] as AgyntMdBlock.MathBlock
        assertTrue(math1.isClosed)
        assertTrue(math1.expression.contains("\\frac{jitter"))

        val mermaid = blocks[2] as AgyntMdBlock.MermaidBlock
        assertTrue(mermaid.isClosed)
        assertTrue(mermaid.diagram.contains("sequenceDiagram"))

        val html = blocks[3] as AgyntMdBlock.HtmlPreviewBlock
        assertTrue(html.isClosed)
        assertEquals("html", html.language)
        assertTrue(html.source.contains("<div"))

        val svg = blocks[4] as AgyntMdBlock.HtmlPreviewBlock
        assertTrue(svg.isClosed)
        assertEquals("svg", svg.language)
        assertTrue(svg.source.contains("<circle"))

        val singleLineMath = blocks[5] as AgyntMdBlock.MathBlock
        assertTrue(singleLineMath.isClosed)
        assertEquals("E = mc^2", singleLineMath.expression)

        // Incremental parser must match full parse on every streaming character prefix
        val incremental = IncrementalMarkdownParser()
        for (end in 1..md.length) {
            val prefix = md.substring(0, end)
            assertEquals(
                "Incremental mismatch at len=$end",
                AgyntMarkdownParser.parseBlocks(prefix),
                incremental.update(prefix),
            )
        }
    }

    @Test
    fun parsesInlineMathAndIgnoresCurrencyValues() {
        val colors = AgyntThemePreset.OBSIDIAN.colors()

        val math = buildInlineAnnotatedString("Compute \$\\alpha + \\beta \\le \\infty\$ and \$x^2\$ now.", colors)
        assertTrue("Expected Greek alpha in formatted output: ${math.text}", math.text.contains("α"))
        assertTrue("Expected Greek beta in formatted output: ${math.text}", math.text.contains("β"))
        assertTrue("Expected <= symbol in formatted output: ${math.text}", math.text.contains("≤"))
        assertTrue("Expected infinity symbol in formatted output: ${math.text}", math.text.contains("∞"))
        assertFalse("Raw dollar delimiters should be stripped for closed inline math", math.text.contains("$"))

        // Currency must stay untouched
        val currency = buildInlineAnnotatedString("Costs $5 and $10 or $10-$20 total.", colors)
        assertEquals("Costs $5 and $10 or $10-$20 total.", currency.text)

        // Unclosed streaming inline math falls back cleanly to raw text
        val unclosed = buildInlineAnnotatedString("Streaming formula \$x^2 + y", colors)
        assertEquals("Streaming formula \$x^2 + y", unclosed.text)
    }
}
