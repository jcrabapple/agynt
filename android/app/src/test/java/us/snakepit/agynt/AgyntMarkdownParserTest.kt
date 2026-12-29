package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.ui.AgyntMdBlock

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
}
