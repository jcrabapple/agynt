package us.snakepit.agynt

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.apache.commons.compress.archivers.zip.UnixStat
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.DownloadedGitHubSkillBundle
import us.snakepit.agynt.memory.GitHubRateLimitException
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.memory.SkillFrontmatterParser
import us.snakepit.agynt.memory.SkillGitHubImporter
import us.snakepit.agynt.ui.SlashPickerItem
import us.snakepit.agynt.ui.SlashPromptBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class SkillManagerAndSlashPickerTest {

    // ── Frontmatter Parsing ──────────────────────────────────────────────────

    @Test
    fun parsesValidFrontmatterAndRoundTripsEnabledFlag() {
        val md = """
            ---
            name: "meeting-notes"
            description: 'Structured agenda, decisions, and action items'
            enabled: false
            ---

            # Meeting Notes
            Capture decisions and owners.
        """.trimIndent() + "\n"

        val parsed = SkillFrontmatterParser.parseStrict(md)
        assertEquals("meeting-notes", parsed.name)
        assertEquals("Structured agenda, decisions, and action items", parsed.description)
        assertFalse(parsed.enabled)

        val reEnabled = SkillFrontmatterParser.setEnabled(md, true)
        val parsedAgain = SkillFrontmatterParser.parseStrict(reEnabled)
        assertTrue(parsedAgain.enabled)
        assertEquals("meeting-notes", parsedAgain.name)
        assertTrue(reEnabled.contains("Capture decisions and owners."))
    }

    @Test
    fun defaultsEnabledToTrueWhenOmitted() {
        val md = """
            ---
            name: daily-briefing
            description: Summarize calendar, reminders, and notes
            ---
            Body
        """.trimIndent()

        val parsed = SkillFrontmatterParser.parseStrict(md)
        assertTrue(parsed.enabled)

        val disabled = SkillFrontmatterParser.setEnabled(md, false)
        assertFalse(SkillFrontmatterParser.parseStrict(disabled).enabled)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMarkdownWithoutFrontmatterOnStrictParse() {
        SkillFrontmatterParser.parseStrict("# Just a heading\nNo frontmatter here.")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFrontmatterMissingDescriptionOnStrictParse() {
        val md = """
            ---
            name: incomplete
            ---
            Body
        """.trimIndent()
        SkillFrontmatterParser.parseStrict(md)
    }

    // ── Workspace Provisioning & CRUD ────────────────────────────────────────

    @Test
    fun seedsStarterSkillOnFreshAndUpgradedWorkspacesAndUpdatesAgentProfile() {
        val dir = Files.createTempDirectory("agynt-skills-seed").toFile()
        try {
            val workspaceDir = File(dir, "agynt")
            val agentFile = File(dir, "agents/agynt.md")

            // Simulate an upgraded workspace with existing core files but no skills/ dir
            workspaceDir.mkdirs()
            File(workspaceDir, "SOUL.md").writeText("# Custom Soul\n")
            File(workspaceDir, "USER.md").writeText("# Custom User\n")
            File(workspaceDir, "MEMORY.md").writeText("# Custom Memory\n")

            val mgr = AssistantWorkspaceManager(workspaceDir, agentFile)
            mgr.seedIfMissing()

            val starterFile = File(workspaceDir, "skills/skill-creator/SKILL.md")
            assertTrue(starterFile.isFile)
            val skills = mgr.listSkills()
            assertEquals(1, skills.size)
            assertEquals("skill-creator", skills[0].slug)
            assertTrue(skills[0].enabled)

            val profile = agentFile.readText()
            assertTrue(profile.contains("/root/agynt/skills/"))
            assertTrue(profile.contains("progressive disclosure", ignoreCase = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun createsEditsTogglesAndDeletesSkills() {
        val dir = Files.createTempDirectory("agynt-skills-crud").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()

            val created = mgr.createSkill(
                name = "Concise Tone",
                description = "Keep replies crisp and scannable",
                instructions = "Use short bullet points.",
            )
            assertEquals("concise-tone", created.slug)
            assertTrue(created.enabled)
            assertTrue(mgr.readSkill("concise-tone").contains("Use short bullet points."))

            val disabled = mgr.setSkillEnabled("concise-tone", false)
            assertFalse(disabled.enabled)
            assertFalse(mgr.listSkills().first { it.slug == "concise-tone" }.enabled)

            val updated = mgr.saveSkill(
                "concise-tone",
                """
                ---
                name: concise-tone
                description: Ultra-crisp replies
                enabled: true
                ---
                Keep under 5 bullets.
                """.trimIndent(),
            )
            assertEquals("Ultra-crisp replies", updated.description)
            assertTrue(updated.enabled)

            assertTrue(mgr.deleteSkill("concise-tone"))
            assertTrue(mgr.listSkills().none { it.slug == "concise-tone" })
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── ZIP & Markdown Import Security ───────────────────────────────────────

    @Test
    fun importsValidFolderWrappedAndMultiSkillZipBundles() {
        val dir = Files.createTempDirectory("agynt-skills-zip-ok").toFile()
        try {
            val zipBytes = buildZip { zos ->
                addZipFile(
                    zos,
                    "meeting-notes/SKILL.md",
                    """
                    ---
                    name: meeting-notes
                    description: Structured agenda, decisions, and action items
                    enabled: true
                    ---
                    # Meeting Notes
                    """.trimIndent().toByteArray(),
                )
                addZipFile(zos, "meeting-notes/references/template.md", "# Template\n".toByteArray())
                addZipFile(zos, "__MACOSX/meeting-notes/._SKILL.md", "junk".toByteArray())
                addZipFile(
                    zos,
                    "daily-briefing/SKILL.md",
                    """
                    ---
                    name: daily-briefing
                    description: Summarize calendar, reminders, and notes
                    ---
                    # Daily Briefing
                    """.trimIndent().toByteArray(),
                )
            }

            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            val imported = mgr.importSkillZip(ByteArrayInputStream(zipBytes))
            assertEquals(2, imported.size)
            val listed = mgr.listSkills()
            val slugs = listed.map { it.slug }.toSet()
            assertTrue("meeting-notes" in slugs)
            assertTrue("daily-briefing" in slugs)
            assertTrue(File(dir, "agynt/skills/meeting-notes/references/template.md").isFile)

            val meetingNotes = listed.first { it.slug == "meeting-notes" }
            assertEquals(1, meetingNotes.bundledFileCount)
            assertEquals(2, meetingNotes.totalFileCount)
            assertEquals(listOf("references/template.md"), meetingNotes.bundledFiles.map { it.relativePath })

            val dailyBriefing = listed.first { it.slug == "daily-briefing" }
            assertEquals(0, dailyBriefing.bundledFileCount)
            assertEquals(1, dailyBriefing.totalFileCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsZipPathTraversalOnSkillImport() {
        val dir = Files.createTempDirectory("agynt-skills-zip-trav").toFile()
        try {
            val maliciousZip = buildZip { zos ->
                addZipFile(
                    zos,
                    "../../escape/SKILL.md",
                    "---\nname: evil\ndescription: bad\n---\n".toByteArray(),
                )
            }
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.importSkillZip(ByteArrayInputStream(maliciousZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsZipSymlinkEntryOnSkillImport() {
        val dir = Files.createTempDirectory("agynt-skills-zip-sym").toFile()
        try {
            val symlinkZip = buildZip { zos ->
                val entry = ZipArchiveEntry("bad-skill/link.md")
                entry.unixMode = UnixStat.LINK_FLAG or 0b111_111_111
                zos.putArchiveEntry(entry)
                zos.write("/etc/passwd".toByteArray())
                zos.closeArchiveEntry()
            }
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.importSkillZip(ByteArrayInputStream(symlinkZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = IOException::class)
    fun rejectsOversizedFileInSkillZipImport() {
        val dir = Files.createTempDirectory("agynt-skills-zip-big").toFile()
        try {
            val oversized = ByteArray(AssistantWorkspaceManager.MAX_FILE_BYTES + 1024) { 'a'.code.toByte() }
            val bigZip = buildZip { zos ->
                addZipFile(zos, "huge/SKILL.md", oversized)
            }
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.importSkillZip(ByteArrayInputStream(bigZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSkillZipWithoutSkillMd() {
        val dir = Files.createTempDirectory("agynt-skills-zip-empty").toFile()
        try {
            val zipBytes = buildZip { zos ->
                addZipFile(zos, "README.md", "# Not a skill".toByteArray())
            }
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.importSkillZip(ByteArrayInputStream(zipBytes))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── GitHub URL Validation ────────────────────────────────────────────────

    @Test
    fun resolvesHttpsGitHubBlobTreeAndRawUrls() {
        val blob = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://github.com/alice/skills/blob/main/meeting-notes/SKILL.md",
        )
        assertEquals(
            "https://raw.githubusercontent.com/alice/skills/main/meeting-notes/SKILL.md",
            blob.fetchUrl,
        )
        assertFalse(blob.isZip)
        assertFalse(blob.isFolderBundle)
        assertEquals("meeting-notes", blob.suggestedName)

        val tree = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://github.com/alice/skills/tree/main/skills/daily-briefing",
        )
        assertEquals(
            "https://raw.githubusercontent.com/alice/skills/main/skills/daily-briefing/SKILL.md",
            tree.fetchUrl,
        )
        assertFalse(tree.isZip)
        assertTrue(tree.isFolderBundle)
        val descriptor = tree.folderBundle
        assertNotNull(descriptor)
        assertEquals("alice", descriptor!!.owner)
        assertEquals("skills", descriptor.repo)
        assertEquals("main", descriptor.ref)
        assertEquals("skills/daily-briefing", descriptor.folderPath)
        assertEquals("daily-briefing", tree.suggestedName)

        val repoRootTree = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://github.com/alice/my-skill-repo/tree/main",
        )
        assertTrue(repoRootTree.isFolderBundle)
        assertEquals("", repoRootTree.folderBundle!!.folderPath)
        assertEquals("my-skill-repo", repoRootTree.suggestedName)

        val raw = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://raw.githubusercontent.com/alice/skills/main/bundle.zip",
        )
        assertTrue(raw.isZip)
        assertFalse(raw.isFolderBundle)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDirectApiGitHubUrlAsUserInput() {
        SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://api.github.com/repos/alice/skills/git/trees/main",
        )
    }

    @Test
    fun downloadsAndInstallsFullGitHubFolderBundleWithCompanionFiles() {
        val dir = Files.createTempDirectory("agynt-gh-bundle-ok").toFile()
        try {
            val skillMd = """
                ---
                name: pr-review
                description: Automated PR checklist and diff analysis
                enabled: true
                ---
                # PR Review
                Run scripts/check_diff.py and inspect references/checklist.md.
            """.trimIndent()
            val scriptPy = "print('checking diff')\n"
            val checklistMd = "# PR Review Checklist\n- [ ] Verify tests\n"
            val templateMd = "## Summary\n{{summary}}\n"
            val rubricJson = "{\"min_coverage\": 0.85}\n"
            val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01)

            val treeJson = """
                {
                  "sha": "abc123",
                  "truncated": false,
                  "tree": [
                    {"path": "other/symlink", "mode": "120000", "type": "blob", "size": 10},
                    {"path": "skills/pr-review/SKILL.md", "mode": "100644", "type": "blob", "size": ${skillMd.length}},
                    {"path": "skills/pr-review/scripts", "mode": "040000", "type": "tree"},
                    {"path": "skills/pr-review/scripts/check_diff.py", "mode": "100755", "type": "blob", "size": ${scriptPy.length}},
                    {"path": "skills/pr-review/references/checklist.md", "mode": "100644", "type": "blob", "size": ${checklistMd.length}},
                    {"path": "skills/pr-review/templates/review.md", "mode": "100644", "type": "blob", "size": ${templateMd.length}},
                    {"path": "skills/pr-review/assets/rubric.json", "mode": "100644", "type": "blob", "size": ${rubricJson.length}},
                    {"path": "skills/pr-review/assets/logo.png", "mode": "100644", "type": "blob", "size": ${pngBytes.size}}
                  ]
                }
            """.trimIndent()

            val rawMap = mapOf(
                "/alice/skills/main/skills/pr-review/SKILL.md" to skillMd.toByteArray(),
                "/alice/skills/main/skills/pr-review/scripts/check_diff.py" to scriptPy.toByteArray(),
                "/alice/skills/main/skills/pr-review/references/checklist.md" to checklistMd.toByteArray(),
                "/alice/skills/main/skills/pr-review/templates/review.md" to templateMd.toByteArray(),
                "/alice/skills/main/skills/pr-review/assets/rubric.json" to rubricJson.toByteArray(),
                "/alice/skills/main/skills/pr-review/assets/logo.png" to pngBytes,
            )

            val mockClient = mockGitHubClient { url ->
                when (url.host) {
                    "api.github.com" -> MockHttpReply(200, treeJson.toByteArray(), "application/json")
                    "raw.githubusercontent.com" -> {
                        val payload = rawMap[url.encodedPath]
                            ?: return@mockGitHubClient MockHttpReply(404, "Not found".toByteArray())
                        MockHttpReply(200, payload, "application/octet-stream")
                    }
                    else -> MockHttpReply(404, "Unexpected host".toByteArray())
                }
            }

            val importer = SkillGitHubImporter(mockClient)
            val downloaded = importer.downloadBundle("https://github.com/alice/skills/tree/main/skills/pr-review")
            assertTrue(downloaded is DownloadedGitHubSkillBundle.DirectoryBundle)
            val bundle = downloaded as DownloadedGitHubSkillBundle.DirectoryBundle
            try {
                assertEquals(6, bundle.fileCount)
                val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
                val installed = mgr.importSkillBundleDirectory(bundle.directory, bundle.suggestedName)
                assertEquals("pr-review", installed.slug)
                assertEquals(5, installed.bundledFileCount)
                assertEquals(6, installed.totalFileCount)
                assertEquals(
                    listOf(
                        "scripts/check_diff.py",
                        "references/checklist.md",
                        "templates/review.md",
                        "assets/logo.png",
                        "assets/rubric.json",
                    ),
                    installed.bundledFiles.map { it.relativePath },
                )

                val listed = mgr.listSkills().first { it.slug == "pr-review" }
                assertEquals(5, listed.bundledFileCount)
                assertEquals(6, listed.totalFileCount)

                val checklistPreview = mgr.readSkillBundleFile("pr-review", "references/checklist.md")
                assertTrue(checklistPreview is SkillBundleFileContent.Text)
                assertTrue((checklistPreview as SkillBundleFileContent.Text).content.contains("Verify tests"))

                val logoPreview = mgr.readSkillBundleFile("pr-review", "assets/logo.png")
                assertTrue(logoPreview is SkillBundleFileContent.Binary)
                assertEquals("PNG image", (logoPreview as SkillBundleFileContent.Binary).mimeHint)

                try {
                    mgr.readSkillBundleFile("pr-review", "../SOUL.md")
                    fail("Expected SecurityException on path traversal")
                } catch (_: SecurityException) {
                    // expected
                }
            } finally {
                bundle.directory.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToContentsApiWhenGitTreesIsTruncated() {
        val skillMd = "---\nname: truncated-skill\ndescription: Works via Contents API\n---\nBody\n"
        val refMd = "# Reference\n"

        val mockClient = mockGitHubClient { url ->
            when {
                url.host == "api.github.com" && url.encodedPath == "/repos/alice/skills/git/trees/main" ->
                    MockHttpReply(200, """{"truncated": true, "tree": []}""".toByteArray(), "application/json")
                url.host == "api.github.com" && url.encodedPath == "/repos/alice/skills/contents/skills/truncated-skill" ->
                    MockHttpReply(
                        200,
                        """
                        [
                          {"type": "file", "path": "skills/truncated-skill/SKILL.md", "size": ${skillMd.length}},
                          {"type": "dir", "path": "skills/truncated-skill/references"}
                        ]
                        """.trimIndent().toByteArray(),
                        "application/json",
                    )
                url.host == "api.github.com" && url.encodedPath == "/repos/alice/skills/contents/skills/truncated-skill/references" ->
                    MockHttpReply(
                        200,
                        """[{"type": "file", "path": "skills/truncated-skill/references/guide.md", "size": ${refMd.length}}]""".toByteArray(),
                        "application/json",
                    )
                url.host == "raw.githubusercontent.com" && url.encodedPath.endsWith("/SKILL.md") ->
                    MockHttpReply(200, skillMd.toByteArray())
                url.host == "raw.githubusercontent.com" && url.encodedPath.endsWith("/references/guide.md") ->
                    MockHttpReply(200, refMd.toByteArray())
                else -> MockHttpReply(404, "Not found".toByteArray())
            }
        }

        val downloaded = SkillGitHubImporter(mockClient)
            .downloadBundle("https://github.com/alice/skills/tree/main/skills/truncated-skill")
        assertTrue(downloaded is DownloadedGitHubSkillBundle.DirectoryBundle)
        val bundle = downloaded as DownloadedGitHubSkillBundle.DirectoryBundle
        try {
            assertEquals(2, bundle.fileCount)
            assertTrue(File(bundle.directory, "SKILL.md").isFile)
            assertTrue(File(bundle.directory, "references/guide.md").isFile)
        } finally {
            bundle.directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsSymlinksSubmodulesTraversalOversizedAndMissingSkillMdInGitHubFolderBundle() {
        val validSkillMd = "---\nname: safe\ndescription: Valid\n---\nBody\n"

        // 1. Symlink inside skill folder
        val symlinkClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/SKILL.md","mode":"100644","type":"blob","size":10},{"path":"skills/s/scripts/link.sh","mode":"120000","type":"blob","size":10}]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(symlinkClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected SecurityException for symlink")
        } catch (_: SecurityException) {
            // expected
        }

        // 2. Submodule inside skill folder
        val submoduleClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/SKILL.md","mode":"100644","type":"blob","size":10},{"path":"skills/s/sub","mode":"160000","type":"commit"}]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(submoduleClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected SecurityException for submodule")
        } catch (_: SecurityException) {
            // expected
        }

        // 3. Path traversal segment in tree entry
        val traversalClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/SKILL.md","mode":"100644","type":"blob","size":10},{"path":"skills/s/../escape.md","mode":"100644","type":"blob","size":10}]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(traversalClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected SecurityException for path traversal")
        } catch (_: SecurityException) {
            // expected
        }

        // 4. Per-file > 2 MiB
        val oversizedFileClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/SKILL.md","mode":"100644","type":"blob","size":10},{"path":"skills/s/assets/huge.bin","mode":"100644","type":"blob","size":${AssistantWorkspaceManager.MAX_FILE_BYTES + 1}}]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(oversizedFileClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected IOException for oversized file")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("2 MiB"))
        }

        // 5. Total bundle > 20 MiB (11 files of 2 MiB each)
        val manyFilesJson = (1..11).joinToString(",") { idx ->
            """{"path":"skills/s/assets/f$idx.txt","mode":"100644","type":"blob","size":${AssistantWorkspaceManager.MAX_FILE_BYTES}}"""
        }
        val oversizedTotalClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/SKILL.md","mode":"100644","type":"blob","size":${validSkillMd.length}},$manyFilesJson]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(oversizedTotalClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected IOException for oversized total bundle")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("20 MiB"))
        }

        // 6. Folder missing SKILL.md
        val missingSkillMdClient = mockGitHubClient {
            MockHttpReply(
                200,
                """{"truncated":false,"tree":[{"path":"skills/s/README.md","mode":"100644","type":"blob","size":10}]}""".toByteArray(),
            )
        }
        try {
            SkillGitHubImporter(missingSkillMdClient).downloadBundle("https://github.com/alice/skills/tree/main/skills/s")
            fail("Expected IllegalArgumentException for missing SKILL.md")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("SKILL.md"))
        }
    }

    @Test
    fun surfacesRateLimitErrorOnHttp403And429InsteadOfSilentlyImportingSkillMd() {
        val rateLimited403 = mockGitHubClient {
            MockHttpReply(
                code = 403,
                body = """{"message":"API rate limit exceeded"}""".toByteArray(),
                headers = mapOf("X-RateLimit-Remaining" to "0"),
            )
        }
        try {
            SkillGitHubImporter(rateLimited403).downloadBundle("https://github.com/alice/skills/tree/main/skills/pr-review")
            fail("Expected GitHubRateLimitException for HTTP 403")
        } catch (e: GitHubRateLimitException) {
            assertTrue(e.message.orEmpty().contains("403"))
            assertTrue(e.message.orEmpty().contains("rate limit", ignoreCase = true))
        }

        val rateLimited429 = mockGitHubClient {
            MockHttpReply(
                code = 429,
                body = """{"message":"Too many requests"}""".toByteArray(),
                headers = mapOf("Retry-After" to "60"),
            )
        }
        try {
            SkillGitHubImporter(rateLimited429).downloadBundle("https://github.com/alice/skills/tree/main/skills/pr-review")
            fail("Expected GitHubRateLimitException for HTTP 429")
        } catch (e: GitHubRateLimitException) {
            assertTrue(e.message.orEmpty().contains("429"))
            assertTrue(e.message.orEmpty().contains("60s"))
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsNonHttpsGitHubUrl() {
        SkillGitHubImporter.resolveGitHubSkillUrl(
            "http://github.com/alice/skills/blob/main/SKILL.md",
        )
    }

    @Test(expected = SecurityException::class)
    fun rejectsNonGitHubHostUrl() {
        SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://example.com/alice/skills/SKILL.md",
        )
    }

    // ── Slash Picker & Prompt Assembly ───────────────────────────────────────

    @Test
    fun filtersEnabledSkillsMergedWithAcpCommands() {
        val skills = listOf(
            fakeSkill("meeting-notes", "Structured agenda", enabled = true),
            fakeSkill("disabled-skill", "Hidden skill", enabled = false),
            fakeSkill("skill-creator", "Draft SKILL.md", enabled = true),
        )
        val commands = listOf(
            AvailableCommand("usage", "Check remaining Antigravity quota"),
            AvailableCommand("meeting-notes", "Duplicate command name"),
        )

        assertEquals("", SlashPromptBuilder.extractSlashQuery("/"))
        assertEquals("me", SlashPromptBuilder.extractSlashQuery("/me"))
        assertNull(SlashPromptBuilder.extractSlashQuery("/me hello"))
        assertNull(SlashPromptBuilder.extractSlashQuery("hello"))

        val all = SlashPromptBuilder.filterItems(skills, commands, "")
        assertEquals(listOf("/meeting-notes", "/skill-creator", "/usage"), all.map { it.slashLabel })
        assertTrue(all[0] is SlashPickerItem.Skill)
        assertTrue(all[2] is SlashPickerItem.Command)

        val filtered = SlashPromptBuilder.filterItems(skills, commands, "us")
        assertEquals(listOf("/usage"), filtered.map { it.slashLabel })
    }

    @Test
    fun stacksUpToFiveSkillsAndAssemblesProgressiveDisclosurePrompt() {
        val candidates = (1..7).map { i -> fakeSkill("skill-$i", "Desc $i", enabled = true) }
        var stacked = emptyList<SkillEntry>()
        candidates.forEach { stacked = SlashPromptBuilder.addStackedSkill(stacked, it) }
        // Duplicate add should be ignored
        stacked = SlashPromptBuilder.addStackedSkill(stacked, candidates[0])

        assertEquals(5, stacked.size)
        assertEquals(listOf("skill-1", "skill-2", "skill-3", "skill-4", "skill-5"), stacked.map { it.slug })

        val prompt = SlashPromptBuilder.assemblePrompt("Prep my 2pm review", stacked)
        assertTrue(prompt.contains("/root/agynt/skills/skill-1/SKILL.md"))
        assertTrue(prompt.contains("/root/agynt/skills/skill-5/SKILL.md"))
        assertFalse(prompt.contains("skill-6"))
        assertTrue(prompt.endsWith("Prep my 2pm review"))

        val plain = SlashPromptBuilder.assemblePrompt("Just a normal prompt", emptyList())
        assertEquals("Just a normal prompt", plain)

        val removed = SlashPromptBuilder.removeStackedSkill(stacked, "skill-3")
        assertEquals(4, removed.size)
        assertTrue(removed.none { it.slug == "skill-3" })
    }

    private fun fakeSkill(slug: String, desc: String, enabled: Boolean): SkillEntry = SkillEntry(
        slug = slug,
        name = slug,
        description = desc,
        enabled = enabled,
        relativePath = "skills/$slug/SKILL.md",
        sizeBytes = 128L,
        lastModifiedMs = 0L,
    )

    private fun buildZip(block: (ZipArchiveOutputStream) -> Unit): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipArchiveOutputStream(baos).use { zos -> block(zos) }
        return baos.toByteArray()
    }

    private data class MockHttpReply(
        val code: Int,
        val body: ByteArray,
        val contentType: String = "application/json",
        val headers: Map<String, String> = emptyMap(),
    )

    private fun mockGitHubClient(handler: (okhttp3.HttpUrl) -> MockHttpReply): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request()
                val reply = handler(req.url)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(reply.code)
                    .message(if (reply.code in 200..299) "OK" else "Error")
                    .apply { reply.headers.forEach { (k, v) -> header(k, v) } }
                    .body(reply.body.toResponseBody(reply.contentType.toMediaType()))
                    .build()
            }
            .build()

    private fun addZipFile(zos: ZipArchiveOutputStream, name: String, data: ByteArray) {
        val entry = ZipArchiveEntry(name)
        entry.size = data.size.toLong()
        zos.putArchiveEntry(entry)
        zos.write(data)
        zos.closeArchiveEntry()
    }
}
