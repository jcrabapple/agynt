package us.snakepit.agynt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.SandboxFilePreview
import us.snakepit.agynt.memory.SandboxFileType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class SandboxFileBrowserAndShellTest {

    private fun withWorkspace(block: (File, AssistantWorkspaceManager) -> Unit) {
        val home = Files.createTempDirectory("agynt-sandbox-test").toFile()
        try {
            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(home, "agynt"),
                agentFile = File(home, ".gemini/config/agents/agynt.md"),
            )
            mgr.seedIfMissing()
            block(home, mgr)
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun listsArbitraryDirectoriesAndFilesWithMetadata() = withWorkspace { home, mgr ->
        val reportsDir = File(home, "agynt/reports").apply { mkdirs() }
        File(reportsDir, "charts").apply { mkdirs() }
        File(reportsDir, "charts/bar.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        File(reportsDir, "sales_q4.csv").writeText("Region,Revenue,Growth\nNA-East,$412.8K,+18.4%\n")
        File(reportsDir, "analyze.py").writeText("print('hello')\n")
        File(reportsDir, "summary.md").writeText("# Q4 Summary\n")

        val rootEntries = mgr.listSandboxDirectory("")
        assertTrue(rootEntries.any { it.name == "reports" && it.isDirectory && it.itemCount == 4 })
        val soul = rootEntries.first { it.name == "SOUL.md" }
        assertTrue(soul.isProtected)
        assertEquals("Core", soul.typeLabel)
        assertTrue(soul.sizeBytes > 0L)
        assertTrue(soul.lastModifiedMs > 0L)

        // Directories sorted before files
        val firstFileIdx = rootEntries.indexOfFirst { !it.isDirectory }
        val lastDirIdx = rootEntries.indexOfLast { it.isDirectory }
        assertTrue(lastDirIdx < firstFileIdx)

        val reportEntries = mgr.listSandboxDirectory("reports")
        assertEquals(listOf("charts", "analyze.py", "sales_q4.csv", "summary.md"), reportEntries.map { it.name })
        assertEquals("reports/sales_q4.csv", reportEntries.first { it.name == "sales_q4.csv" }.relativePath)
        assertEquals("CSV", reportEntries.first { it.name == "sales_q4.csv" }.typeLabel)
        assertEquals("Python", reportEntries.first { it.name == "analyze.py" }.typeLabel)
        assertEquals("Markdown", reportEntries.first { it.name == "summary.md" }.typeLabel)
        assertEquals("/root/agynt/reports", mgr.guestPathForRelativeDir("reports"))
        assertEquals("/root/agynt", mgr.guestPathForRelativeDir(""))
        assertTrue(mgr.countSandboxEntries() >= 7)
    }

    @Test
    fun previewsTextCodeMarkdownCsvJsonImageBinaryAndTooLarge() = withWorkspace { home, mgr ->
        val ws = File(home, "agynt")
        File(ws, "report.csv").writeText("Region,Revenue,Growth\n\"NA, East\",$412.8K,+18.4%\nEU-West,$289.1K,+12.1%\n")
        File(ws, "script.py").writeText("def run():\n    return 42\n")
        File(ws, "config.json").writeText("""{"ok": true, "count": 3}""")
        File(ws, "doc.md").writeText("# Title\n\nBody text.")
        File(ws, "notes.txt").writeText("plain text content")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        File(ws, "chart.png").writeBytes(pngBytes)
        File(ws, "archive.bin").writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
        File(ws, "huge.txt").writeText("a".repeat(256))

        val csv = mgr.readSandboxFilePreview("report.csv") as SandboxFilePreview.Csv
        assertEquals(listOf("Region", "Revenue", "Growth"), csv.headers)
        assertEquals(2, csv.rows.size)
        assertEquals("NA, East", csv.rows[0][0])

        val py = mgr.readSandboxFilePreview("script.py") as SandboxFilePreview.Text
        assertEquals(SandboxFileType.CODE, py.fileType)
        assertEquals("python", py.languageHint)
        assertTrue(py.content.contains("return 42"))

        val json = mgr.readSandboxFilePreview("config.json") as SandboxFilePreview.Text
        assertEquals(SandboxFileType.JSON, json.fileType)
        assertEquals("json", json.languageHint)

        val md = mgr.readSandboxFilePreview("doc.md") as SandboxFilePreview.Text
        assertEquals(SandboxFileType.MARKDOWN, md.fileType)

        val txt = mgr.readSandboxFilePreview("notes.txt") as SandboxFilePreview.Text
        assertEquals(SandboxFileType.TEXT, txt.fileType)

        val img = mgr.readSandboxFilePreview("chart.png") as SandboxFilePreview.Image
        assertEquals("image/png", img.mimeType)
        assertArrayEquals(pngBytes, img.bytes)

        val bin = mgr.readSandboxFilePreview("archive.bin") as SandboxFilePreview.Binary
        assertEquals(4L, bin.sizeBytes)

        val tooLarge = mgr.readSandboxFilePreview("huge.txt", maxTextBytes = 64) as SandboxFilePreview.TooLarge
        assertEquals(256L, tooLarge.sizeBytes)
        assertEquals(64L, tooLarge.maxPreviewBytes)
    }

    @Test
    fun rejectsPathTraversalAndExternalSymlinksAcrossAllOperations() = withWorkspace { home, mgr ->
        val outsideDir = File(home, "outside").apply { mkdirs() }
        val outsideSecret = File(outsideDir, "secret.txt").apply { writeText("top-secret") }
        val ws = File(home, "agynt")

        Files.createSymbolicLink(File(ws, "escape-file.txt").toPath(), outsideSecret.toPath())
        Files.createSymbolicLink(File(ws, "escape-dir").toPath(), outsideDir.toPath())

        val operations: List<Pair<String, () -> Unit>> = listOf(
            "list traversal" to { mgr.listSandboxDirectory("../outside") },
            "list symlink dir" to { mgr.listSandboxDirectory("escape-dir") },
            "preview symlink file" to { mgr.readSandboxFilePreview("escape-file.txt") },
            "preview through symlink dir" to { mgr.readSandboxFilePreview("escape-dir/secret.txt") },
            "export symlink file" to { mgr.exportSandboxFile("escape-file.txt", ByteArrayOutputStream()) },
            "upload into symlink dir" to {
                mgr.uploadSandboxFile("escape-dir", "pwn.txt", ByteArrayInputStream("x".toByteArray()))
            },
            "create folder in symlink dir" to { mgr.createSandboxDirectory("escape-dir", "sub") },
            "rename symlink file" to { mgr.renameSandboxEntry("escape-file.txt", "renamed.txt") },
            "delete symlink file" to { mgr.deleteSandboxEntry("escape-file.txt") },
        )

        for ((label, op) in operations) {
            try {
                op()
                fail("Expected SecurityException for: $label")
            } catch (_: SecurityException) {
                // expected
            }
        }
        assertEquals("top-secret", outsideSecret.readText())
    }

    @Test
    fun protectsCoreFilesFromRenameAndDelete() = withWorkspace { _, mgr ->
        for (core in AssistantWorkspaceManager.CORE_FILES) {
            try {
                mgr.renameSandboxEntry(core, "renamed-$core")
                fail("Expected SecurityException when renaming $core")
            } catch (_: SecurityException) {
                // expected
            }
            try {
                mgr.deleteSandboxEntry(core)
                fail("Expected SecurityException when deleting $core")
            } catch (_: SecurityException) {
                // expected
            }
        }
    }

    @Test
    fun uploadsExportsCreatesFolderRenamesDeletesAndRestoresRoundTrip() = withWorkspace { _, mgr ->
        val folder = mgr.createSandboxDirectory("", "datasets")
        assertTrue(folder.isDirectory)
        assertEquals("datasets", folder.relativePath)

        val payload = "id,value\n1,hello\n2,world\n".toByteArray(Charsets.UTF_8)
        val uploaded = mgr.uploadSandboxFile("datasets", "input.csv", ByteArrayInputStream(payload))
        assertEquals("datasets/input.csv", uploaded.relativePath)
        assertEquals(payload.size.toLong(), uploaded.sizeBytes)

        // Duplicate filename deduplicates safely
        val uploadedDup = mgr.uploadSandboxFile("datasets", "input.csv", ByteArrayInputStream(payload))
        assertEquals("datasets/input-2.csv", uploadedDup.relativePath)

        // Export matches uploaded bytes
        val exportedOut = ByteArrayOutputStream()
        val exportedBytes = mgr.exportSandboxFile("datasets/input.csv", exportedOut)
        assertEquals(payload.size.toLong(), exportedBytes)
        assertArrayEquals(payload, exportedOut.toByteArray())

        // Rename non-core file
        val renamed = mgr.renameSandboxEntry("datasets/input.csv", "renamed.csv")
        assertEquals("datasets/renamed.csv", renamed.relativePath)

        // Delete returns backup and restore brings it back
        val backup = mgr.deleteSandboxEntry("datasets/renamed.csv")
        assertNotNull(backup)
        assertFalse(mgr.listSandboxDirectory("datasets").any { it.name == "renamed.csv" })

        mgr.restoreDeletedSandboxFile(backup!!.relativePath, backup.bytes)
        assertTrue(mgr.listSandboxDirectory("datasets").any { it.name == "renamed.csv" })
    }
}
