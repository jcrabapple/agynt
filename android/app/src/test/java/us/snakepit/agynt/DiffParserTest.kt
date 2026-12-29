package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ssh.SshGitCommandBuilder
import us.snakepit.agynt.ssh.SshShellEscaper
import us.snakepit.agynt.ui.CloudDiffExtractor
import us.snakepit.agynt.ui.DiffLineType
import us.snakepit.agynt.ui.DiffParser
import us.snakepit.agynt.ui.DiffReviewComment
import us.snakepit.agynt.ui.DiffReviewFormatter
import us.snakepit.agynt.ui.DiffSection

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

        // Verify accurate old and new line numbers
        assertNull(foo.lines[0].oldLineNumber)
        assertNull(foo.lines[0].newLineNumber)
        assertEquals(1, foo.lines[0].hunkOldStart)
        assertEquals(3, foo.lines[0].hunkOldCount)
        assertEquals(1, foo.lines[0].hunkNewStart)
        assertEquals(4, foo.lines[0].hunkNewCount)

        assertEquals(1, foo.lines[1].oldLineNumber)
        assertEquals(1, foo.lines[1].newLineNumber)
        assertEquals(2, foo.lines[2].oldLineNumber)
        assertNull(foo.lines[2].newLineNumber)
        assertNull(foo.lines[3].oldLineNumber)
        assertEquals(2, foo.lines[3].newLineNumber)
        assertNull(foo.lines[4].oldLineNumber)
        assertEquals(3, foo.lines[4].newLineNumber)
        assertEquals(3, foo.lines[5].oldLineNumber)
        assertEquals(4, foo.lines[5].newLineNumber)

        val readme = blocks[1]
        assertEquals("README.md", readme.filePath)
        assertEquals(0, readme.added)
        assertEquals(1, readme.removed)
        assertEquals(3, readme.lines.size)
        assertEquals(DiffLineType.HUNK, readme.lines[0].type)
        assertEquals(DiffLineType.REMOVED, readme.lines[1].type)
        assertEquals(DiffLineType.CONTEXT, readme.lines[2].type)
        assertEquals(10, readme.lines[1].oldLineNumber)
        assertNull(readme.lines[1].newLineNumber)
        assertEquals(11, readme.lines[2].oldLineNumber)
        assertEquals(10, readme.lines[2].newLineNumber)
    }

    @Test
    fun preservesLeadingGitStatusShortEntriesBeforeFirstDiffHeader() {
        val sample = buildString {
            appendLine("M  staged/OnlyStaged.kt")
            appendLine(" M ui/DiffViewer.kt")
            appendLine("R  old/OldName.kt -> new/Renamed.kt")
            appendLine("?? notes/todo.md")
            appendLine()
            appendLine("diff --git a/ui/DiffViewer.kt b/ui/DiffViewer.kt")
            appendLine("--- a/ui/DiffViewer.kt")
            appendLine("+++ b/ui/DiffViewer.kt")
            appendLine("@@ -77,3 +82,4 @@ fun parse()")
            appendLine(" val lines = raw.lines()")
            appendLine("-return emptyList()")
            appendLine("+val status = parseStatus(lines)")
            appendLine("+return status")
        }

        val workspace = DiffParser.parseWorkspace(sample)
        assertEquals(1, workspace.unstaged.size)
        assertEquals("ui/DiffViewer.kt", workspace.unstaged[0].filePath)
        assertEquals(" M", workspace.unstaged[0].statusCode)
        assertEquals(2, workspace.unstaged[0].added)
        assertEquals(1, workspace.unstaged[0].removed)
        assertEquals(77, workspace.unstaged[0].lines[1].oldLineNumber)
        assertEquals(82, workspace.unstaged[0].lines[1].newLineNumber)
        assertEquals(78, workspace.unstaged[0].lines[2].oldLineNumber)
        assertEquals(83, workspace.unstaged[0].lines[3].newLineNumber)
        assertEquals(84, workspace.unstaged[0].lines[4].newLineNumber)

        assertEquals(2, workspace.staged.size)
        assertEquals("staged/OnlyStaged.kt", workspace.staged[0].filePath)
        assertEquals(DiffSection.STAGED, workspace.staged[0].section)
        assertEquals("new/Renamed.kt", workspace.staged[1].filePath)

        assertEquals(1, workspace.untracked.size)
        assertEquals("notes/todo.md", workspace.untracked[0].filePath)
        assertEquals(DiffSection.UNTRACKED, workspace.untracked[0].section)

        // DiffParser.parse returns all blocks without dropping leading status files
        val flat = DiffParser.parse(sample)
        assertEquals(4, flat.size)
    }

    @Test
    fun parsesStructuredUnstagedStagedAndUntrackedSections() {
        val sample = buildString {
            appendLine(SshGitCommandBuilder.STATUS_MARKER)
            appendLine("MM app/Shared.kt")
            appendLine("?? new_script.sh")
            appendLine("?? assets/icon.bin")
            appendLine(SshGitCommandBuilder.UNSTAGED_MARKER)
            appendLine("diff --git a/app/Shared.kt b/app/Shared.kt")
            appendLine("@@ -10,2 +10,3 @@")
            appendLine(" line10")
            appendLine("+unstagedLine")
            appendLine(" line11")
            appendLine(SshGitCommandBuilder.STAGED_MARKER)
            appendLine("diff --git a/app/Shared.kt b/app/Shared.kt")
            appendLine("@@ -1,2 +1,3 @@")
            appendLine(" header")
            appendLine("+stagedLine")
            appendLine(" body")
            appendLine(SshGitCommandBuilder.UNTRACKED_MARKER)
            appendLine("${SshGitCommandBuilder.UNTRACKED_FILE_PREFIX}new_script.sh${SshGitCommandBuilder.MARKER_SUFFIX}")
            appendLine("#!/bin/sh")
            appendLine("echo hello")
            appendLine("")
            appendLine(SshGitCommandBuilder.UNTRACKED_TRUNCATED_MARKER)
            appendLine(SshGitCommandBuilder.UNTRACKED_END_MARKER)
            appendLine("${SshGitCommandBuilder.UNTRACKED_BINARY_PREFIX}assets/icon.bin${SshGitCommandBuilder.MARKER_SUFFIX}")
        }

        val workspace = DiffParser.parseWorkspace(sample)

        assertEquals(1, workspace.unstaged.size)
        assertEquals("app/Shared.kt", workspace.unstaged[0].filePath)
        assertEquals(DiffSection.UNSTAGED, workspace.unstaged[0].section)
        assertEquals(1, workspace.unstaged[0].added)
        assertEquals(11, workspace.unstaged[0].lines[2].newLineNumber)

        assertEquals(1, workspace.staged.size)
        assertEquals("app/Shared.kt", workspace.staged[0].filePath)
        assertEquals(DiffSection.STAGED, workspace.staged[0].section)
        assertEquals(1, workspace.staged[0].added)
        assertEquals(2, workspace.staged[0].lines[2].newLineNumber)

        assertEquals(2, workspace.untracked.size)
        val script = workspace.untracked[0]
        assertEquals("new_script.sh", script.filePath)
        assertFalse(script.isBinary)
        assertTrue(script.isTruncated)
        assertEquals(2, script.added)
        assertEquals(1, script.lines[0].newLineNumber)
        assertEquals("+#!/bin/sh", script.lines[0].text)
        assertEquals(2, script.lines[1].newLineNumber)
        assertEquals("+echo hello", script.lines[1].text)

        val bin = workspace.untracked[1]
        assertEquals("assets/icon.bin", bin.filePath)
        assertTrue(bin.isBinary)
        assertTrue(bin.lines.isEmpty())
    }

    @Test
    fun formatsReviewCommentsWithLineAnchorsAndMergesDraft() {
        val comments = listOf(
            DiffReviewComment(
                id = "1",
                filePath = "ui/DiffViewer.kt",
                startLine = 88,
                endLine = 92,
                note = "Preserve git status lines before the first diff header",
            ),
            DiffReviewComment(
                id = "2",
                filePath = "ssh/SshClientManager.kt",
                startLine = 410,
                endLine = 410,
                note = "Add git diff --cached",
            ),
        )

        val formatted = DiffReviewFormatter.formatComments(comments)
        assertTrue(formatted.contains("- @ui/DiffViewer.kt:L88-L92: Preserve git status lines before the first diff header"))
        assertTrue(formatted.contains("- @ssh/SshClientManager.kt:L410-L410: Add git diff --cached"))

        assertEquals(formatted, DiffReviewFormatter.mergeIntoDraft("", formatted))
        assertEquals("Please fix these:\n\n$formatted", DiffReviewFormatter.mergeIntoDraft("Please fix these:  ", formatted))
    }

    @Test
    fun cloudDiffExtractorExtractsFromToolOutputAndFencedAssistantBlocks() {
        val items = listOf(
            TimelineItem.UserMessage(id = "u1", text = "Fix parser"),
            TimelineItem.ToolCallBlock(
                id = "tc1",
                toolCallId = "call_1",
                title = "edit_file",
                kind = "edit",
                status = "completed",
                detail = "diff --git a/ui/DiffViewer.kt b/ui/DiffViewer.kt\n@@ -1,1 +1,2 @@\n line1\n+line2",
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = "Here is another patch:\n```diff\ndiff --git a/README.md b/README.md\n@@ -5,1 +5,2 @@\n intro\n+more\n```",
            ),
        )

        val extracted = CloudDiffExtractor.extractFromTimeline(items)
        val workspace = DiffParser.parseWorkspace(extracted)
        assertEquals(2, workspace.unstaged.size)
        assertEquals("ui/DiffViewer.kt", workspace.unstaged[0].filePath)
        assertEquals("README.md", workspace.unstaged[1].filePath)

        val emptyItems = listOf(
            TimelineItem.AssistantMessage(id = "a2", text = "No changes made yet."),
        )
        assertEquals("", CloudDiffExtractor.extractFromTimeline(emptyItems))
    }

    @Test
    fun sshGitCommandBuilderEscapesPathsAndRejectsParentTraversal() {
        val stageCmd = SshGitCommandBuilder.buildStageFileCommand("~/my repo", "src/it's file.kt")
        assertTrue(stageCmd.contains("cd \"\$HOME/\"'my repo'"))
        assertTrue(stageCmd.contains("git add -- 'src/it'\"'\"'s file.kt'"))

        val unstageCmd = SshGitCommandBuilder.buildUnstageFileCommand("/srv/app", "ui/DiffViewer.kt")
        assertTrue(unstageCmd.contains("git restore --staged -- 'ui/DiffViewer.kt'"))

        val revertCmd = SshGitCommandBuilder.buildRevertFileCommand("/srv/app", "ui/DiffViewer.kt")
        assertTrue(revertCmd.contains("git restore --worktree -- 'ui/DiffViewer.kt'"))
        assertTrue(revertCmd.contains("git checkout -- 'ui/DiffViewer.kt'"))

        val invalidPaths = listOf(
            "",
            "   ",
            "../secret.txt",
            "a/../../secret.txt",
            "/etc/passwd",
            "~/foo.kt",
            "a\nb.kt",
            "a\u0000b.kt",
        )
        for (bad in invalidPaths) {
            var threw = false
            try {
                SshShellEscaper.validateRelativeRepoPath(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected validateRelativeRepoPath to reject '$bad'", threw)
        }
    }
}
