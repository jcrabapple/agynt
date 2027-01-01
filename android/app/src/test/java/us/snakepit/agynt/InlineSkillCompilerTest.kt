package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.memory.SkillFrontmatterParser
import us.snakepit.agynt.ui.SlashPickerItem
import us.snakepit.agynt.ui.SlashPromptBuilder
import java.io.File
import java.nio.file.Files

class InlineSkillCompilerTest {

    @Test
    fun stripsYamlFrontmatterAndRedactsSecretsInCompiledBlock() {
        val secretApiKey = "AIzaSyD1234567890abcdefghijklmnopqrstuv"
        val secretBearer = "Bearer super-secret-token-value-12345"
        val skillMd = """
            ---
            name: code-review
            description: Audit diffs for regressions
            enabled: true
            ---

            # Code Review Checklist
            - Check race conditions and test gaps.
            - Never echo $secretApiKey or $secretBearer.
        """.trimIndent()

        assertEquals(
            "# Code Review Checklist\n- Check race conditions and test gaps.\n- Never echo $secretApiKey or $secretBearer.",
            SkillFrontmatterParser.stripFrontmatter(skillMd),
        )

        val compiled = InlineSkillCompiler.compileFromContents(
            requestedSlugs = listOf("code-review"),
            loadSkill = { slug -> if (slug == "code-review") skillMd else null },
        )

        assertEquals(listOf("code-review"), compiled.includedSlugs)
        assertTrue(compiled.skippedSlugs.isEmpty())
        assertNull(compiled.warningMessage)
        assertFalse(compiled.wasTruncated)
        assertTrue(compiled.block.startsWith("<active_skills>"))
        assertTrue(compiled.block.endsWith("</active_skills>"))
        assertTrue(compiled.block.contains("### /code-review"))
        assertTrue(compiled.block.contains("Check race conditions and test gaps."))
        // Frontmatter must be stripped
        assertFalse(compiled.block.contains("description: Audit diffs"))
        // Secrets must be redacted
        assertFalse(compiled.block.contains(secretApiKey))
        assertFalse(compiled.block.contains("super-secret-token-value-12345"))
        // Zero local container paths
        assertFalse(compiled.block.contains("/root/agynt/skills/"))
    }

    @Test
    fun enforcesBudgetTruncationWithExplicitMarkerAcrossStackedSkills() {
        val largeBody = "Check invariant line.\n".repeat(400) // ~8,800 chars
        val skill1 = "---\nname: review\ndescription: Review\nenabled: true\n---\n$largeBody"
        val skill2 = "---\nname: release\ndescription: Release\nenabled: true\n---\nVerify changelog."

        val compiled = InlineSkillCompiler.compileFromContents(
            requestedSlugs = listOf("review", "release"),
            loadSkill = { slug ->
                when (slug) {
                    "review" -> skill1
                    "release" -> skill2
                    else -> null
                }
            },
            maxChars = 1_024,
        )

        assertTrue(compiled.wasTruncated)
        assertTrue(compiled.charCount <= 1_024)
        assertTrue(compiled.block.contains(InlineSkillCompiler.TRUNCATION_MARKER.trim()))
        assertEquals(listOf("review"), compiled.includedSlugs)
        assertFalse(compiled.block.contains("/root/agynt/skills/"))
    }

    @Test
    fun skipsDisabledAndDeletedSkillsWithNonBlockingWarning() {
        val dir = Files.createTempDirectory("agynt-inline-skills").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.createSkill("Code Review", "Audit diffs", "Inspect concurrency and error handling.")
            mgr.createSkill("Disabled Playbook", "Should be skipped", "Secret steps.")
            mgr.setSkillEnabled("disabled-playbook", false)

            val compiled = InlineSkillCompiler.compileFromWorkspace(
                workspaceManager = mgr,
                slugs = listOf("code-review", "disabled-playbook", "deleted-skill"),
            )

            assertEquals(listOf("code-review"), compiled.includedSlugs)
            assertEquals(listOf("disabled-playbook", "deleted-skill"), compiled.skippedSlugs)
            assertNotNull(compiled.warningMessage)
            assertTrue(compiled.warningMessage!!.contains("/disabled-playbook"))
            assertTrue(compiled.warningMessage!!.contains("/deleted-skill"))
            assertTrue(compiled.block.contains("Inspect concurrency and error handling."))
            assertFalse(compiled.block.contains("Secret steps."))
            assertFalse(compiled.block.contains("/root/agynt/skills/"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun preservesCleanDisplayTextWhileInliningWirePromptForSshAndCloud() {
        val skills = listOf(
            fakeSkill("code-review", "Audit diffs", sizeBytes = 900L),
            fakeSkill("release-check", "Verify release", sizeBytes = 534L),
        )
        val compiled = InlineSkillCompiler.compileFromContents(
            requestedSlugs = skills.map { it.slug },
            loadSkill = { slug ->
                "---\nname: $slug\ndescription: Desc\nenabled: true\n---\nInstructions for $slug."
            },
        )

        val display = SlashPromptBuilder.formatDisplayPrompt("Check rate limiter", skills)
        assertEquals("/code-review /release-check Check rate limiter", display)
        assertFalse(display.contains("<active_skills>"))
        assertFalse(display.contains("/root/agynt/skills/"))

        val wire = SlashPromptBuilder.assembleInlinePrompt("Check rate limiter", compiled)
        assertTrue(wire.startsWith("<active_skills>"))
        assertTrue(wire.contains("### /code-review"))
        assertTrue(wire.contains("### /release-check"))
        assertTrue(wire.endsWith("Check rate limiter"))
        assertFalse(wire.contains("/root/agynt/skills/"))

        // Local Assistant Mode continues using /root/agynt/skills/<slug>/SKILL.md
        val localWire = SlashPromptBuilder.assemblePrompt("Check rate limiter", skills)
        assertTrue(localWire.contains("/root/agynt/skills/code-review/SKILL.md"))
        assertTrue(localWire.contains("/root/agynt/skills/release-check/SKILL.md"))

        // Budget caption formatting matches design
        val caption = InlineSkillCompiler.formatBudgetCaption(skills)
        assertEquals("Inline redacted · 1.4 KB / 8 KB budget · 2/5 skills", caption)
    }

    @Test
    fun deduplicatesCollidingAcpCommandsWhenPersonalSkillsEnabled() {
        val skills = listOf(
            fakeSkill("code-review", "Personal code review"),
            fakeSkill("compact", "Personal compact skill"),
        )
        val commands = listOf(
            AvailableCommand("compact", "Built-in compact command"),
            AvailableCommand("usage", "Check quota usage"),
        )

        val items = SlashPromptBuilder.filterItems(
            skills = skills,
            commands = commands,
            query = "",
            includeLocalSkills = true,
        )

        assertEquals(listOf("/code-review", "/compact", "/usage"), items.map { it.slashLabel })
        assertTrue(items[0] is SlashPickerItem.Skill)
        assertTrue(items[1] is SlashPickerItem.Skill)
        assertTrue(items[2] is SlashPickerItem.Command)
    }

    @Test
    fun capsCompiledSkillsAtFiveAndHandlesEmptyUserPrompt() {
        val slugs = (1..7).map { "skill-$it" }
        val compiled = InlineSkillCompiler.compileFromContents(
            requestedSlugs = slugs,
            loadSkill = { slug -> "---\nname: $slug\ndescription: Desc\nenabled: true\n---\nBody $slug" },
        )

        assertEquals(5, compiled.includedSlugs.size)
        assertFalse(compiled.block.contains("skill-6"))
        val wire = SlashPromptBuilder.assembleInlinePrompt("", compiled)
        assertTrue(wire.startsWith("<active_skills>"))
        assertTrue(wire.endsWith("Apply the selected skill(s)."))
    }

    private fun fakeSkill(slug: String, desc: String, sizeBytes: Long = 256L): SkillEntry = SkillEntry(
        slug = slug,
        name = slug,
        description = desc,
        enabled = true,
        relativePath = "skills/$slug/SKILL.md",
        sizeBytes = sizeBytes,
        lastModifiedMs = 0L,
    )
}
