package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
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

    @Test
    fun exportZipExcludesSharedBinaryAttachmentsFolder() {
        val src = Files.createTempDirectory("agynt-zip-shared-src").toFile()
        val dst = Files.createTempDirectory("agynt-zip-shared-dst").toFile()
        try {
            val srcMgr = AssistantWorkspaceManager(File(src, "agynt"), File(src, "agents/agynt.md"))
            srcMgr.seedIfMissing()
            srcMgr.createNote("Receipt", "See [receipt.pdf](../shared/shr_abc/receipt.pdf)")

            // Write a file inside shared/ larger than MAX_FILE_BYTES (2 MiB).
            val sharedDir = File(src, "agynt/shared/shr_abc").apply { mkdirs() }
            File(sharedDir, "big-photo.jpg").writeBytes(ByteArray(AssistantWorkspaceManager.MAX_FILE_BYTES + 1024))

            val zipBytes = ByteArrayOutputStream().also { srcMgr.exportZip(it) }.toByteArray()
            val dstMgr = AssistantWorkspaceManager(File(dst, "agynt"), File(dst, "agents/agynt.md"))
            val imported = dstMgr.importZip(ByteArrayInputStream(zipBytes))
            assertTrue(imported >= 4)
            assertTrue(dstMgr.readFile("notes/receipt.md").contains("../shared/shr_abc/receipt.pdf"))
            assertFalse(File(dst, "agynt/shared/shr_abc/big-photo.jpg").exists())
        } finally {
            src.deleteRecursively()
            dst.deleteRecursively()
        }
    }

    @Test
    fun buildsSoulMarkdownForNameAndToneAndDetectsModification() {
        val dir = Files.createTempDirectory("agynt-soul-gen").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            assertFalse(mgr.hasModifiedSoul())

            val customSoul = AssistantWorkspaceManager.buildSoulMarkdown("Nova", AssistantTone.DIRECT_TECHNICAL)
            assertTrue(customSoul.contains("# Nova Persona"))
            assertTrue(customSoul.contains("**Nova**"))
            assertTrue(customSoul.contains(AssistantTone.DIRECT_TECHNICAL.summary))
            assertTrue(customSoul.contains(AssistantTone.DIRECT_TECHNICAL.guidance))

            mgr.writeFile("SOUL.md", customSoul)
            assertTrue(mgr.hasModifiedSoul())

            val fallbackSoul = AssistantWorkspaceManager.buildSoulMarkdown("   ", AssistantTone.WARM_FRIENDLY)
            assertTrue(fallbackSoul.contains("# Agynt Persona"))
            assertTrue(fallbackSoul.contains(AssistantTone.WARM_FRIENDLY.summary))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun importZipDetailedReportsSoulPresenceAndPreservesImportedSoul() {
        val dir = Files.createTempDirectory("agynt-zip-soul").toFile()
        try {
            val importedSoulText = "# Custom Backup Persona\n\nImported from another phone.\n"
            val zipWithSoul = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("SOUL.md"))
                    zos.write(importedSoulText.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("notes/migrated.md"))
                    zos.write("hello".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()

            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            val result = mgr.importZipDetailed(ByteArrayInputStream(zipWithSoul))
            assertEquals(2, result.fileCount)
            assertTrue(result.includesSoul)
            assertEquals(importedSoulText, mgr.readFile("SOUL.md"))
            assertTrue(mgr.hasModifiedSoul())

            val zipWithoutSoul = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("notes/only-note.md"))
                    zos.write("note".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()
            val noteOnlyResult = mgr.importZipDetailed(ByteArrayInputStream(zipWithoutSoul))
            assertEquals(1, noteOnlyResult.fileCount)
            assertFalse(noteOnlyResult.includesSoul)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportZipSkipsExternalDirectoryAndFileSymlinks() {
        val base = Files.createTempDirectory("agynt-zip-symlink").toFile()
        try {
            val outsideDir = Files.createDirectories(base.toPath().resolve("outside"))
            Files.write(outsideDir.resolve("canary.txt"), "AGYNT_SYMLINK_CANARY".toByteArray(Charsets.UTF_8))
            val outsideFile = outsideDir.resolve("secret.txt")
            Files.write(outsideFile, "AGYNT_FILE_SYMLINK_CANARY".toByteArray(Charsets.UTF_8))

            val workspaceDir = base.toPath().resolve("agynt")
            val mgr = AssistantWorkspaceManager(workspaceDir.toFile(), File(base, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.createNote("Legit", "Safe note content.")

            val linkDir = workspaceDir.resolve("notes").resolve("linkdir")
            Files.createSymbolicLink(linkDir, linkDir.parent.relativize(outsideDir))
            val linkFile = workspaceDir.resolve("notes").resolve("secret-link.md")
            Files.createSymbolicLink(linkFile, linkFile.parent.relativize(outsideFile))

            val zipBytes = ByteArrayOutputStream().also { mgr.exportZip(it) }.toByteArray()
            val entries = readZipEntries(zipBytes)

            assertTrue(entries.containsKey("SOUL.md"))
            assertTrue(entries.containsKey("notes/legit.md"))
            assertEquals("Safe note content.", entries["notes/legit.md"])
            assertFalse(entries.keys.any { it.contains("linkdir") || it.contains("canary.txt") })
            assertFalse(entries.keys.any { it.contains("secret-link.md") || it.contains("secret.txt") })
            assertFalse(entries.values.any { it.contains("AGYNT_SYMLINK_CANARY") })
            assertFalse(entries.values.any { it.contains("AGYNT_FILE_SYMLINK_CANARY") })
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun exportZipHandlesDanglingAndCyclicSymlinksSafely() {
        val base = Files.createTempDirectory("agynt-zip-cyclic").toFile()
        try {
            val workspaceDir = base.toPath().resolve("agynt")
            val mgr = AssistantWorkspaceManager(workspaceDir.toFile(), File(base, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.createNote("Normal", "Normal body.")

            val notesDir = workspaceDir.resolve("notes")
            Files.createSymbolicLink(notesDir.resolve("dangling.md"), base.toPath().resolve("does-not-exist.md"))
            Files.createSymbolicLink(notesDir.resolve("loop-parent"), notesDir.fileSystem.getPath(".."))
            Files.createSymbolicLink(notesDir.resolve("loop-root"), workspaceDir)

            val zipBytes = ByteArrayOutputStream().also { mgr.exportZip(it) }.toByteArray()
            val entries = readZipEntries(zipBytes)

            assertTrue(entries.containsKey("SOUL.md"))
            assertTrue(entries.containsKey("notes/normal.md"))
            assertFalse(entries.keys.any { it.contains("dangling.md") })
            assertFalse(entries.keys.any { it.contains("loop-parent") || it.contains("loop-root") })
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun exportZipSucceedsWhenWorkspaceAccessedThroughSymlinkedParent() {
        val base = Files.createTempDirectory("agynt-zip-sym-parent").toFile()
        try {
            val realParent = Files.createDirectories(base.toPath().resolve("user0"))
            val symlinkParent = base.toPath().resolve("data")
            Files.createSymbolicLink(symlinkParent, realParent)

            val mgr = AssistantWorkspaceManager(
                workspaceDir = symlinkParent.resolve("agynt").toFile(),
                agentFile = symlinkParent.resolve("agents/agynt.md").toFile(),
            )
            mgr.seedIfMissing()
            mgr.createNote("Android Path", "Works through symlinked parent.")

            val zipBytes = ByteArrayOutputStream().also { mgr.exportZip(it) }.toByteArray()
            val entries = readZipEntries(zipBytes)

            assertTrue(entries.containsKey("SOUL.md"))
            assertTrue(entries.containsKey("notes/android-path.md"))
            assertEquals("Works through symlinked parent.", entries["notes/android-path.md"])
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun inspectZipListsNewAndOverwrittenEntriesWithoutMutatingWorkspace() {
        val dir = Files.createTempDirectory("agynt-zip-inspect").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile("notes/existing.md", "original note content")
            val originalSoul = mgr.readFile("SOUL.md")

            val zipBytes = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("SOUL.md"))
                    zos.write("# Replacement Soul\n".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("notes/existing.md"))
                    zos.write("overwritten note content".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("notes/brand-new.md"))
                    zos.write("new note content".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()

            val preview = mgr.inspectZip(ByteArrayInputStream(zipBytes))
            assertEquals(3, preview.entries.size)
            assertEquals(listOf("notes/brand-new.md"), preview.toAdd.map { it.relativePath })
            assertEquals(listOf("SOUL.md", "notes/existing.md"), preview.toOverwrite.map { it.relativePath })
            assertEquals(listOf("SOUL.md"), preview.coreOverwrites.map { it.relativePath })
            assertTrue(preview.totalBytes > 0L)

            // Verify inspectZip did not write or overwrite any workspace files.
            assertEquals(originalSoul, mgr.readFile("SOUL.md"))
            assertEquals("original note content", mgr.readFile("notes/existing.md"))
            assertFalse(File(dir, "agynt/notes/brand-new.md").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun inspectZipRejectsZipSlipEntry() {
        val dir = Files.createTempDirectory("agynt-zip-inspect-slip").toFile()
        try {
            val maliciousZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("../../evil.md"))
                    zos.write("nope".toByteArray())
                    zos.closeEntry()
                }
            }.toByteArray()
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.inspectZip(ByteArrayInputStream(maliciousZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = IOException::class)
    fun inspectZipRejectsOversizedEntry() {
        val dir = Files.createTempDirectory("agynt-zip-inspect-big").toFile()
        try {
            val oversizedZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("notes/huge.md"))
                    zos.write(ByteArray(AssistantWorkspaceManager.MAX_FILE_BYTES + 128) { 'a'.code.toByte() })
                    zos.closeEntry()
                }
            }.toByteArray()
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.inspectZip(ByteArrayInputStream(oversizedZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun inspectZipRejectsSymlinkTarget() {
        val base = Files.createTempDirectory("agynt-zip-inspect-sym").toFile()
        try {
            val outsideDir = Files.createDirectories(base.toPath().resolve("outside"))
            val workspaceDir = base.toPath().resolve("agynt")
            val mgr = AssistantWorkspaceManager(workspaceDir.toFile(), File(base, "agents/agynt.md"))
            mgr.seedIfMissing()

            val linkDir = workspaceDir.resolve("notes").resolve("linked")
            Files.createSymbolicLink(linkDir, linkDir.parent.relativize(outsideDir))

            val zipBytes = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("notes/linked/pwn.md"))
                    zos.write("escape".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()
            mgr.inspectZip(ByteArrayInputStream(zipBytes))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun importZipDetailedEnforcesMaxZipEntriesBombCap() {
        val dir = Files.createTempDirectory("agynt-zip-bomb").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            val manyEmptyEntriesZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    for (i in 0..AssistantWorkspaceManager.MAX_ZIP_ENTRIES) {
                        zos.putNextEntry(ZipEntry("notes/empty-$i.md"))
                        zos.closeEntry()
                    }
                }
            }.toByteArray()

            val err = runCatching {
                mgr.importZipDetailed(ByteArrayInputStream(manyEmptyEntriesZip))
            }.exceptionOrNull()
            assertTrue("Expected IOException for >MAX_ZIP_ENTRIES archive", err is IOException)
            assertFalse(File(dir, "agynt/notes/empty-${AssistantWorkspaceManager.MAX_ZIP_ENTRIES}.md").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsGuestRootTraversalSymlinkAcrossAgentOperations() {
        val sandbox = Files.createTempDirectory("agynt-root-trav").toFile()
        try {
            val hostHome = File(sandbox, "home").apply { mkdirs() }
            val outsideCanary = File(sandbox, "outside_root_canary").apply { mkdirs() }
            val outsideCustom = File(outsideCanary, "custom.md").apply { writeText("DO_NOT_DELETE") }

            val configDir = File(hostHome, ".gemini/config").apply { mkdirs() }
            Files.createSymbolicLink(
                File(configDir, "agents").toPath(),
                Paths.get("/root/../outside_root_canary"),
            )

            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(hostHome, "agynt"),
                agentFile = File(hostHome, ".gemini/config/agents/agynt.md"),
            )
            mgr.seedIfMissing()
            mgr.syncAllPersonas(BuiltinPersonas.defaults("2026-12-30T00:00:00Z"))
            mgr.writeFile("SOUL.md", "# Updated Soul\n\nShould not escape.\n")
            mgr.deletePersonaFiles("custom")

            assertFalse(File(outsideCanary, "agynt.md").exists())
            assertFalse(File(outsideCanary, "coder.md").exists())
            assertTrue(outsideCustom.isFile)
            assertEquals("DO_NOT_DELETE", outsideCustom.readText())
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun rejectsExistingHostDirectorySymlinkAcrossAgentOperations() {
        val sandbox = Files.createTempDirectory("agynt-host-dir-sym").toFile()
        try {
            val hostHome = File(sandbox, "home").apply { mkdirs() }
            val outsideHostDir = File(sandbox, "outside_host_dir").apply { mkdirs() }
            val outsideCustom = File(outsideHostDir, "custom.md").apply { writeText("KEEP_CUSTOM") }

            val configDir = File(hostHome, ".gemini/config").apply { mkdirs() }
            Files.createSymbolicLink(
                File(configDir, "agents").toPath(),
                outsideHostDir.toPath(),
            )

            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(hostHome, "agynt"),
                agentFile = File(hostHome, ".gemini/config/agents/agynt.md"),
            )
            mgr.seedIfMissing()
            mgr.syncAllPersonas(BuiltinPersonas.defaults("2026-12-30T00:00:00Z"))
            mgr.writeFile("SOUL.md", "# Updated Soul\n\nShould not escape host dir symlink.\n")
            mgr.deletePersonaFiles("custom")

            assertFalse(File(outsideHostDir, "agynt.md").exists())
            assertFalse(File(outsideHostDir, "coder.md").exists())
            assertTrue(outsideCustom.isFile)
            assertEquals("KEEP_CUSTOM", outsideCustom.readText())
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun rejectsIntermediateAncestorSymlinkAcrossAgentOperations() {
        val sandbox = Files.createTempDirectory("agynt-ancestor-sym").toFile()
        try {
            val hostHome = File(sandbox, "home").apply { mkdirs() }
            val outsideAncestorDir = File(sandbox, "outside_ancestor").apply { mkdirs() }
            val outsideAgentsDir = File(outsideAncestorDir, "agents").apply { mkdirs() }
            val outsideCustom = File(outsideAgentsDir, "custom.md").apply { writeText("KEEP_ANCESTOR_CUSTOM") }

            val geminiDir = File(hostHome, ".gemini").apply { mkdirs() }
            Files.createSymbolicLink(
                File(geminiDir, "config").toPath(),
                outsideAncestorDir.toPath(),
            )

            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(hostHome, "agynt"),
                agentFile = File(hostHome, ".gemini/config/agents/agynt.md"),
            )
            mgr.seedIfMissing()
            mgr.syncAllPersonas(BuiltinPersonas.defaults("2026-12-30T00:00:00Z"))
            mgr.writeFile("SOUL.md", "# Updated Soul\n\nShould not escape ancestor symlink.\n")
            mgr.deletePersonaFiles("custom")

            assertFalse(File(outsideAgentsDir, "agynt.md").exists())
            assertFalse(File(outsideAgentsDir, "coder.md").exists())
            assertTrue(outsideCustom.isFile)
            assertEquals("KEEP_ANCESTOR_CUSTOM", outsideCustom.readText())
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun rejectsTargetFileSymlinkAcrossAgentOperations() {
        val sandbox = Files.createTempDirectory("agynt-target-file-sym").toFile()
        try {
            val hostHome = File(sandbox, "home").apply { mkdirs() }
            val outsideDir = File(sandbox, "outside_files").apply { mkdirs() }
            val outsideAgynt = File(outsideDir, "secret_agynt.md").apply { writeText("OUTSIDE_AGYNT_SECRET") }
            val outsideCustom = File(outsideDir, "secret_custom.md").apply { writeText("OUTSIDE_CUSTOM_SECRET") }

            val agentsDir = File(hostHome, ".gemini/config/agents").apply { mkdirs() }
            val agyntLink = File(agentsDir, "agynt.md").toPath()
            val customLink = File(agentsDir, "custom.md").toPath()
            Files.createSymbolicLink(agyntLink, outsideAgynt.toPath())
            Files.createSymbolicLink(customLink, outsideCustom.toPath())

            val mgr = AssistantWorkspaceManager(
                workspaceDir = File(hostHome, "agynt"),
                agentFile = File(agentsDir, "agynt.md"),
            )
            mgr.seedIfMissing()
            mgr.syncAllPersonas(BuiltinPersonas.defaults("2026-12-30T00:00:00Z"))
            mgr.writeFile("SOUL.md", "# Updated Soul\n\nMust not overwrite symlink target.\n")
            mgr.deletePersonaFiles("custom")

            assertEquals("OUTSIDE_AGYNT_SECRET", outsideAgynt.readText())
            assertTrue(outsideCustom.isFile)
            assertEquals("OUTSIDE_CUSTOM_SECRET", outsideCustom.readText())
            assertTrue(Files.isSymbolicLink(agyntLink))
            assertTrue(Files.isSymbolicLink(customLink))
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun handlesExactGuestRootSymlinkAndRejectsChainedSymlinksInsideHostHome() {
        val sandbox = Files.createTempDirectory("agynt-root-edge").toFile()
        try {
            // Case A: Exact /root symlink without subpath stays strictly inside hostHome.
            val exactHome = File(sandbox, "exact_home").apply { mkdirs() }
            val exactCliDir = File(exactHome, ".gemini/antigravity-cli").apply { mkdirs() }
            Files.createSymbolicLink(File(exactCliDir, "agents").toPath(), Paths.get("/root"))

            val exactMgr = AssistantWorkspaceManager(
                workspaceDir = File(exactHome, "agynt"),
                agentFile = File(exactCliDir, "agents/agynt.md"),
            )
            exactMgr.seedIfMissing()
            val mappedAtHome = File(exactHome, "agynt.md")
            assertTrue(mappedAtHome.isFile)
            assertTrue(mappedAtHome.readText().contains("name: agynt"))

            // Case B: Chained symlink inside hostHome is rejected.
            val chainedHome = File(sandbox, "chained_home").apply { mkdirs() }
            val outsideTarget = File(sandbox, "chained_outside").apply { mkdirs() }
            val chainedCliDir = File(chainedHome, ".gemini/antigravity-cli").apply { mkdirs() }
            val chainedConfigDir = File(chainedHome, ".gemini/config").apply { mkdirs() }
            Files.createSymbolicLink(
                File(chainedCliDir, "agents").toPath(),
                Paths.get("/root/.gemini/config/agents"),
            )
            Files.createSymbolicLink(
                File(chainedConfigDir, "agents").toPath(),
                outsideTarget.toPath(),
            )

            val chainedMgr = AssistantWorkspaceManager(
                workspaceDir = File(chainedHome, "agynt"),
                agentFile = File(chainedCliDir, "agents/agynt.md"),
            )
            chainedMgr.seedIfMissing()
            chainedMgr.syncAllPersonas(BuiltinPersonas.defaults("2026-12-30T00:00:00Z"))

            assertFalse(File(outsideTarget, "agynt.md").exists())
            assertFalse(File(outsideTarget, "coder.md").exists())
        } finally {
            sandbox.deleteRecursively()
        }
    }

    private fun readZipEntries(zipBytes: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return entries
    }
}
