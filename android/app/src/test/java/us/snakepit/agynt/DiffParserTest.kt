package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.ui.DiffLineType
import us.snakepit.agynt.ui.DiffParser

class DiffParserTest {

    @Test
    fun returnsEmptyListForBlankDiff() {
        assertTrue(DiffParser.parse("").isEmpty())
        assertTrue(DiffParser.parse("   \n\t  ").isEmpty())
    }

    @Test
    fun parsesMultiFileUnifiedDiffWithHunksAndCounts() {
        val sample = (
            "diff --git a/app/Foo.kt b/app/Foo.kt\r\n" +
                "index 1111111..2222222 100644\r\n" +
                "--- a/app/Foo.kt\r\n" +
                "+++ b/app/Foo.kt\r\n" +
                "@@ -1,3 +1,4 @@\r\n" +
                " fun foo() {\r\n" +
                "-    println(\"old\")\r\n" +
                "+    println(\"new\")\r\n" +
                "+    println(\"extra\")\r\n" +
                " }\r\n" +
                "diff --git a/README.md b/README.md\r\n" +
                "--- a/README.md\r\n" +
                "+++ b/README.md\r\n" +
                "@@ -10,2 +10,1 @@\r\n" +
                "-old line\r\n" +
                " kept line\r\n"
            )

        val blocks = DiffParser.parse(sample)
        assertEquals(2, blocks.size)

        val foo = blocks[0]
        assertEquals("app/Foo.kt", foo.filePath)
        assertEquals(2, foo.added)
        assertEquals(1, foo.removed)
        assertEquals(DiffLineType.HUNK, foo.lines[0].type)
        assertEquals(DiffLineType.CONTEXT, foo.lines[1].type)
        assertEquals(DiffLineType.REMOVED, foo.lines[2].type)
        assertEquals(DiffLineType.ADDED, foo.lines[3].type)
        assertEquals(DiffLineType.ADDED, foo.lines[4].type)
        assertEquals(DiffLineType.CONTEXT, foo.lines[5].type)

        val readme = blocks[1]
        assertEquals("README.md", readme.filePath)
        assertEquals(0, readme.added)
        assertEquals(1, readme.removed)
        assertEquals(3, readme.lines.size)
        assertEquals(DiffLineType.HUNK, readme.lines[0].type)
        assertEquals(DiffLineType.REMOVED, readme.lines[1].type)
        assertEquals(DiffLineType.CONTEXT, readme.lines[2].type)
    }
}
