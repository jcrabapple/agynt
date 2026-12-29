package us.snakepit.agynt

import org.apache.commons.compress.archivers.zip.UnixStat
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.memory.AssistantWorkspaceManager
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
            val slugs = mgr.listSkills().map { it.slug }.toSet()
            assertTrue("meeting-notes" in slugs)
            assertTrue("daily-briefing" in slugs)
            assertTrue(File(dir, "agynt/skills/meeting-notes/references/template.md").isFile)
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
        assertEquals("meeting-notes", blob.suggestedName)

        val tree = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://github.com/alice/skills/tree/main/daily-briefing",
        )
        assertEquals(
            "https://raw.githubusercontent.com/alice/skills/main/daily-briefing/SKILL.md",
            tree.fetchUrl,
        )
        assertFalse(tree.isZip)

        val raw = SkillGitHubImporter.resolveGitHubSkillUrl(
            "https://raw.githubusercontent.com/alice/skills/main/bundle.zip",
        )
        assertTrue(raw.isZip)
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

    private fun addZipFile(zos: ZipArchiveOutputStream, name: String, data: ByteArray) {
        val entry = ZipArchiveEntry(name)
        entry.size = data.size.toLong()
        zos.putArchiveEntry(entry)
        zos.write(data)
        zos.closeArchiveEntry()
    }
}
