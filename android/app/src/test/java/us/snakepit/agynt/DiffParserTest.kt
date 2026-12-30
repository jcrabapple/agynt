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

    @Test
    fun crlfAndLfInputsProduceIdenticalDiffFileBlocks() {
        val lfSample = """
            diff --git a/src/Main.kt b/src/Main.kt
            index 1234567..89abcdef 100644
            --- a/src/Main.kt
            +++ b/src/Main.kt
            @@ -1,4 +1,5 @@
             package demo
            -val x = 1
            +val x = 2
            +val y = 3
             fun main() = println(x)
            diff --git a/docs/Note.md b/docs/Note.md
            --- a/docs/Note.md
            +++ b/docs/Note.md
            @@ -2,2 +2,2 @@
            -before
            +after
        """.trimIndent() + "\n"
        val crlfSample = lfSample.replace("\n", "\r\n")

        val lfBlocks = DiffParser.parse(lfSample)
        val crlfBlocks = DiffParser.parse(crlfSample)

        assertEquals(lfBlocks, crlfBlocks)
        assertEquals(2, lfBlocks.size)
        assertTrue(lfBlocks.flatMap { it.lines }.none { it.text.endsWith("\r") })
    }

    @Test
    fun flattenProducesOrderedRowsWithStableUniqueKeysAndBoundaryFlags() {
        val sample = """
            diff --git a/Single.kt b/Single.kt
            --- a/Single.kt
            +++ b/Single.kt
            @@ -1 +1 @@
            diff --git a/Multi.kt b/Multi.kt
            --- a/Multi.kt
            +++ b/Multi.kt
            @@ -1,2 +1,2 @@
            -old
            +new
            diff --git a/EmptyMode.sh b/EmptyMode.sh
            old mode 100644
            new mode 100755
        """.trimIndent()

        val blocks = DiffParser.parse(sample)
        val rows = DiffParser.flatten(blocks)
        val rowsAgain = DiffParser.flatten(blocks)

        // Deterministic stable IDs across repeated flatten calls
        assertEquals(rows.map { it.id }, rowsAgain.map { it.id })
        assertEquals(rows.size, rows.map { it.id }.toSet().size)

        // File 0: Single.kt (1 line -> both first and last)
        val header0 = rows[0] as us.snakepit.agynt.ui.DiffRow.FileHeader
        assertEquals("Single.kt", header0.filePath)
        assertEquals(0, header0.fileIndex)
        assertTrue(header0.hasLines)
        val line0 = rows[1] as us.snakepit.agynt.ui.DiffRow.DiffLine
        assertTrue(line0.isFirstLineInFile)
        assertTrue(line0.isLastLineInFile)
        assertEquals(0, line0.fileIndex)
        assertEquals(0, line0.lineIndex)
        val footer0 = rows[2] as us.snakepit.agynt.ui.DiffRow.FileFooterSpacer
        assertEquals(0, footer0.fileIndex)

        // File 1: Multi.kt (3 lines -> boundary flags on first & last only)
        val header1 = rows[3] as us.snakepit.agynt.ui.DiffRow.FileHeader
        assertEquals("Multi.kt", header1.filePath)
        assertEquals(1, header1.added)
        assertEquals(1, header1.removed)
        val m0 = rows[4] as us.snakepit.agynt.ui.DiffRow.DiffLine
        val m1 = rows[5] as us.snakepit.agynt.ui.DiffRow.DiffLine
        val m2 = rows[6] as us.snakepit.agynt.ui.DiffRow.DiffLine
        assertTrue(m0.isFirstLineInFile && !m0.isLastLineInFile)
        assertTrue(!m1.isFirstLineInFile && !m1.isLastLineInFile)
        assertTrue(!m2.isFirstLineInFile && m2.isLastLineInFile)
        assertTrue(rows[7] is us.snakepit.agynt.ui.DiffRow.FileFooterSpacer)

        // File 2: EmptyMode.sh (0 lines -> hasLines = false, immediately followed by footer spacer)
        val header2 = rows[8] as us.snakepit.agynt.ui.DiffRow.FileHeader
        assertEquals("EmptyMode.sh", header2.filePath)
        assertTrue(!header2.hasLines)
        assertTrue(rows[9] is us.snakepit.agynt.ui.DiffRow.FileFooterSpacer)
        assertEquals(10, rows.size)
    }

    @Test
    fun parseToStateHandlesCleanTreeRawFallbackAndUnifiedDiff() {
        val clean = DiffParser.parseToState("   \r\n\t ")
        assertTrue(clean.isEmpty)
        assertTrue(clean.rows.isEmpty())
        assertEquals(null, clean.rawFallbackText)

        val untrackedOnly = DiffParser.parseToState("?? untracked_a.txt\n?? untracked_b.txt\n")
        assertTrue(!untrackedOnly.isEmpty)
        assertTrue(untrackedOnly.rows.isEmpty())
        assertEquals("?? untracked_a.txt\n?? untracked_b.txt", untrackedOnly.rawFallbackText)

        val unified = DiffParser.parseToState(
            "diff --git a/a.kt b/a.kt\n@@ -1 +1 @@\n-old\n+new\n",
        )
        assertTrue(!unified.isEmpty)
        assertEquals(null, unified.rawFallbackText)
        assertEquals(5, unified.rows.size)
    }
}
