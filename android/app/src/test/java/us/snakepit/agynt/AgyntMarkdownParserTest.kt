package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.ui.AgyntMdBlock
import us.snakepit.agynt.ui.buildInlineAnnotatedString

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
}
