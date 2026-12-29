package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AssistantWorkspaceManagerTest {

    @Test
    fun seedsListsReadsWritesSearchesAndCreatesNotes() {
        val dir = Files.createTempDirectory("agynt-mem").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            assertTrue(File(dir, "agents/agynt.md").isFile)

            val files = mgr.listFiles()
            assertEquals(listOf("SOUL.md", "USER.md", "MEMORY.md"), files.take(3).map { it.relativePath })

            mgr.writeFile("MEMORY.md", "# Memory\n\nLikes pour-over coffee.\n")
            assertTrue(mgr.readFile("MEMORY.md").contains("pour-over"))

            val note = mgr.createNote("Afternoon Plan", "Finish Wave 2 tests.")
            assertTrue(note.relativePath.startsWith("notes/afternoon-plan"))
            val hits = mgr.search("pour-over")
            assertEquals(1, hits.size)
            assertEquals("MEMORY.md", hits[0].relativePath)

            assertTrue(mgr.deleteFile(note.relativePath))
            assertFalse(File(dir, "agynt/${note.relativePath}").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsPathTraversalRead() {
        val dir = Files.createTempDirectory("agynt-mem-trav").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.readFile("../agents/agynt.md")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun forbidsDeletingCoreMemoryFiles() {
        val dir = Files.createTempDirectory("agynt-mem-core").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.deleteFile("SOUL.md")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportsAndImportsZipRoundTrip() {
        val src = Files.createTempDirectory("agynt-zip-src").toFile()
        val dst = Files.createTempDirectory("agynt-zip-dst").toFile()
        try {
            val srcMgr = AssistantWorkspaceManager(File(src, "agynt"), File(src, "agents/agynt.md"))
            srcMgr.seedIfMissing()
            srcMgr.createNote("Trip", "Pack jacket.")

            val bytes = ByteArrayOutputStream().also { srcMgr.exportZip(it) }.toByteArray()
            val dstMgr = AssistantWorkspaceManager(File(dst, "agynt"), File(dst, "agents/agynt.md"))
            val imported = dstMgr.importZip(ByteArrayInputStream(bytes))
            assertTrue(imported >= 4)
            assertEquals("Pack jacket.", dstMgr.readFile("notes/trip.md"))
        } finally {
            src.deleteRecursively()
            dst.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsZipSlipEntryOnImport() {
        val dir = Files.createTempDirectory("agynt-zip-slip").toFile()
        try {
            val maliciousZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("../../evil.md"))
                    zos.write("nope".toByteArray())
                    zos.closeEntry()
                }
            }.toByteArray()
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.importZip(ByteArrayInputStream(maliciousZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun seedsAgentThroughDanglingGuestRootSymlinkWithoutEnoent() {
        val home = Files.createTempDirectory("agynt-home-sym").toFile()
        try {
            val cliDir = File(home, ".gemini/antigravity-cli").apply { mkdirs() }
            val agentsLink = File(cliDir, "agents").toPath()
            Files.createSymbolicLink(agentsLink, agentsLink.fileSystem.getPath("/root/.gemini/config/agents"))

            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(home, "agynt"),
                agentFile = File(cliDir, "agents/agynt.md"),
            )
            mgr.seedIfMissing()

            val mappedAgent = File(home, ".gemini/config/agents/agynt.md")
            assertTrue(mappedAgent.isFile)
            assertTrue(mappedAgent.readText().contains("name: agynt"))
        } finally {
            home.deleteRecursively()
        }
    }
}
