package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.acp.ConfigChoice
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ModelIdValidator
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.PromptSnippetSlugValidator
import us.snakepit.agynt.data.PromptSnippetStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.PromptVariableContext
import us.snakepit.agynt.memory.PromptVariableEngine
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.ui.SlashPickerItem
import us.snakepit.agynt.ui.SlashPromptBuilder
import us.snakepit.agynt.ui.insertPromptVariableAtCursor
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class PersonaEnhancementsTest {

    // ── PromptVariableEngine ──────────────────────────────────────────────────

    @Test
    fun resolvesAllTenBuiltInVariablesAndPreservesUnknownTokens() {
        val zone = ZoneId.of("America/Los_Angeles")
        val fixedNow = ZonedDateTime.of(2026, 5, 14, 9, 30, 0, 0, zone).toInstant()
        val ctx = PromptVariableContext(
            now = fixedNow,
            zoneId = zone,
            locale = Locale.US,
            modelId = "gemini-2.5-pro",
            modelName = "Gemini 2.5 Pro",
            personaName = "Code Reviewer",
            deviceInfo = "Google Pixel 9",
            systemVersion = "Android 15 (API 35)",
        )

        val template = """
            Date={{cur_date}}
            Time={{cur_time}}
            Datetime={{cur_datetime}}
            TZ={{timezone}}
            Locale={{locale}}
            ModelId={{model_id}}
            ModelName={{model_name}}
            Persona={{persona_name}}
            Device={{device_info}}
            OS={{system_version}}
            Unknown={{custom_user_var}}
            Code=`{{not_a_builtin}}`
        """.trimIndent()

        val resolved = PromptVariableEngine.interpolate(template, ctx)

        assertTrue(resolved.contains("Date=2026-05-14"))
        assertTrue(resolved.contains("Time=09:30"))
        assertTrue(resolved.contains("Datetime=2026-05-14 09:30"))
        assertTrue(resolved.contains("TZ=America/Los_Angeles"))
        assertTrue(resolved.contains("Locale=en-US"))
        assertTrue(resolved.contains("ModelId=gemini-2.5-pro"))
        assertTrue(resolved.contains("ModelName=Gemini 2.5 Pro"))
        assertTrue(resolved.contains("Persona=Code Reviewer"))
        assertTrue(resolved.contains("Device=Google Pixel 9"))
        assertTrue(resolved.contains("OS=Android 15 (API 35)"))
        // Unknown tokens must remain untouched
        assertTrue(resolved.contains("Unknown={{custom_user_var}}"))
        assertTrue(resolved.contains("Code=`{{not_a_builtin}}`"))
    }

    @Test
    fun findKnownTokenRangesMatchesOnlyBuiltInVariables() {
        val text = "Hello {{persona_name}} on {{cur_date}} with {{unknown_var}} and {{model_id}}."
        val ranges = PromptVariableEngine.findKnownTokenRanges(text)
        val matchedTokens = ranges.map { text.substring(it) }
        assertEquals(listOf("{{persona_name}}", "{{cur_date}}", "{{model_id}}"), matchedTokens)
    }

    @Test
    fun insertPromptVariableAtCursorInsertsAtSelectionAndAdvancesCursor() {
        val initial = TextFieldValue(
            text = "Today is  in PST.",
            selection = TextRange(9, 9),
        )
        val updated = insertPromptVariableAtCursor(initial, "{{cur_date}}")
        assertEquals("Today is {{cur_date}} in PST.", updated.text)
        assertEquals(TextRange(9 + "{{cur_date}}".length), updated.selection)

        val replacingSelection = TextFieldValue(
            text = "Use MODEL here.",
            selection = TextRange(4, 9),
        )
        val replaced = insertPromptVariableAtCursor(replacingSelection, "{{model_name}}")
        assertEquals("Use {{model_name}} here.", replaced.text)
        assertEquals(TextRange(4 + "{{model_name}}".length), replaced.selection)
    }

    // ── AssistantWorkspaceManager Variable Interpolation ─────────────────────

    @Test
    fun personaSourceKeepsRawTokensWhileAgentProfileInterpolatesVariables() {
        val tempRoot = Files.createTempDirectory("agynt_persona_vars_").toFile()
        try {
            val workspaceDir = File(tempRoot, "workspace")
            val agentsDir = File(tempRoot, "agents")
            val manager = AssistantWorkspaceManager(workspaceDir, File(agentsDir, "agynt.md"))
            manager.seedIfMissing()

            val persona = PersonaRecord(
                personaId = "persona_reviewer",
                slug = "reviewer",
                displayName = "Code Reviewer",
                description = "Reviews PRs",
                iconKey = PersonaRecord.ICON_CODE,
                isBuiltin = false,
                defaultModelId = "gemini-2.5-pro",
                defaultThoughtLevel = "high",
                enabledToolGroups = emptySet(),
                createdAt = "2026-05-14T00:00:00Z",
                updatedAt = "2026-05-14T00:00:00Z",
            )
            val rawInstructions = "You are {{persona_name}} running on {{model_name}} ({{cur_date}}). Keep {{custom_token}}."
            val utc = ZoneId.of("UTC")
            val ctx = PromptVariableContext(
                now = ZonedDateTime.of(2026, 5, 14, 10, 15, 0, 0, utc).toInstant(),
                zoneId = utc,
                locale = Locale.US,
                modelId = "gemini-2.5-pro",
                modelName = "Gemini 2.5 Pro",
                personaName = "Code Reviewer",
                deviceInfo = "TestDevice",
                systemVersion = "Android 15 (API 35)",
            )

            manager.writePersonaAndSyncAgent(persona, rawInstructions, ctx)

            val savedSource = manager.readPersonaInstructions(persona.slug)
            assertTrue("Source persona markdown must retain raw tokens", savedSource.contains("{{persona_name}}"))
            assertTrue("Source persona markdown must retain raw tokens", savedSource.contains("{{cur_date}}"))
            assertTrue("Source persona markdown must retain unknown tokens", savedSource.contains("{{custom_token}}"))

            val agentProfile = File(agentsDir, "reviewer.md").readText()
            assertTrue("Synced agent profile must interpolate persona_name", agentProfile.contains("You are Code Reviewer"))
            assertTrue("Synced agent profile must interpolate model_name", agentProfile.contains("Gemini 2.5 Pro"))
            assertTrue("Synced agent profile must interpolate cur_date", agentProfile.contains("2026-05-14"))
            assertTrue("Synced agent profile must leave unknown tokens untouched", agentProfile.contains("{{custom_token}}"))
            assertFalse("Synced agent profile should not contain raw {{persona_name}}", agentProfile.contains("{{persona_name}}"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    // ── ModelIdValidator & PersonaModelCatalogState ──────────────────────────

    @Test
    fun validatesCustomModelIdsAndRoundTripsCachedChoices() {
        assertNull(ModelIdValidator.validationError("gemini-2.5-pro"))
        assertNull(ModelIdValidator.validationError("anthropic/claude-sonnet-4"))
        assertNull(ModelIdValidator.validationError("models/gemini-2.5-flash:latest"))
        assertTrue(ModelIdValidator.isValid("gemini-2.5-pro"))
        assertNotNull(ModelIdValidator.validationError(""))
        assertNotNull(ModelIdValidator.validationError("   "))
        assertNotNull(ModelIdValidator.validationError("gemini 2.5 pro"))
        assertNotNull(ModelIdValidator.validationError("a".repeat(129)))
        assertFalse(ModelIdValidator.isValid("gemini 2.5 pro"))

        val choices = listOf(
            ConfigChoice(value = "gemini-2.5-pro", name = "Gemini 2.5 Pro"),
            ConfigChoice(value = "gemini-2.5-flash", name = "Gemini 2.5 Flash"),
        )
        val encoded = PersonaModelCatalogState.encodeChoices(choices)
        val decoded = PersonaModelCatalogState.decodeChoices(encoded)
        assertEquals(choices, decoded)

        val catalog = PersonaModelCatalogState(cachedChoices = decoded)
        assertFalse(catalog.isLive)
        assertEquals("Gemini 2.5 Pro", catalog.resolveDisplayName("gemini-2.5-pro"))
        assertEquals("custom/model-v1", catalog.resolveDisplayName("custom/model-v1"))
        assertEquals("CLI default", catalog.resolveDisplayName(null))
        assertTrue(catalog.isKnownModelId("gemini-2.5-flash"))
        assertFalse(catalog.isKnownModelId("custom/model-v1"))
    }

    // ── PromptSnippetStore & SQLite v8 -> v9 Migration ───────────────────────

    @Test
    fun migratesV8DatabaseToV9AndSupportsSnippetCrudAndScoping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) {
            dbFile.delete()
        }

        // Seed a minimal v8 database without prompt_snippets
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.version = 8
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)

            val store = PromptSnippetStore(helper)
            assertEquals("pr-review", PromptSnippetSlugValidator.normalize("", "PR Review!"))

            val globalPhrase = store.upsertSnippet(
                PromptSnippetRecord(
                    snippetId = "",
                    kind = PromptSnippetKind.QUICK_PHRASE,
                    title = "PR Review",
                    triggerSlug = "pr-review",
                    content = "Review this diff for regressions and edge cases.",
                    personaSlug = null,
                    enabled = true,
                ),
            )
            val globalCard = store.upsertSnippet(
                PromptSnippetRecord(
                    snippetId = "",
                    kind = PromptSnippetKind.INSTRUCTION_CARD,
                    title = "Concise Replies",
                    triggerSlug = "concise",
                    content = "Keep responses under 5 bullet points.",
                    personaSlug = null,
                    enabled = true,
                ),
            )
            val coderCard = store.upsertSnippet(
                PromptSnippetRecord(
                    snippetId = "",
                    kind = PromptSnippetKind.INSTRUCTION_CARD,
                    title = "Kotlin Style",
                    triggerSlug = "kotlin-style",
                    content = "Prefer immutable data classes and explicit return types.",
                    personaSlug = "coder",
                    enabled = true,
                ),
            )
            val otherPersonaCard = store.upsertSnippet(
                PromptSnippetRecord(
                    snippetId = "",
                    kind = PromptSnippetKind.INSTRUCTION_CARD,
                    title = "Writer Tone",
                    triggerSlug = "writer-tone",
                    content = "Use warm editorial prose.",
                    personaSlug = "writer",
                    enabled = true,
                ),
            )

            assertEquals(4, store.listSnippets().size)

            val coderScoped = store.listSnippetsForPersona("coder")
            assertEquals(
                setOf(globalPhrase.snippetId, globalCard.snippetId, coderCard.snippetId),
                coderScoped.map { it.snippetId }.toSet(),
            )
            assertFalse(coderScoped.any { it.snippetId == otherPersonaCard.snippetId })

            val activeCoderCards = store.listSnippetsForPersona("coder")
                .filter { it.kind == PromptSnippetKind.INSTRUCTION_CARD && it.enabled }
            assertEquals(
                setOf(globalCard.snippetId, coderCard.snippetId),
                activeCoderCards.map { it.snippetId }.toSet(),
            )

            // Toggle off and verify
            assertTrue(store.setSnippetEnabled(coderCard.snippetId, false))
            val activeAfterToggle = store.listSnippetsForPersona("coder")
                .filter { it.kind == PromptSnippetKind.INSTRUCTION_CARD && it.enabled }
            assertEquals(listOf(globalCard.snippetId), activeAfterToggle.map { it.snippetId })

            // Update and delete
            val updated = store.upsertSnippet(
                globalPhrase.copy(
                    title = "Deep PR Review",
                    triggerSlug = "deep-review",
                    content = "Perform a thorough security and regression review.",
                ),
            )
            assertEquals("deep-review", updated.triggerSlug)
            assertEquals("deep-review", store.getSnippetById(globalPhrase.snippetId)?.triggerSlug)

            assertTrue(store.deleteSnippet(globalPhrase.snippetId))
            assertEquals(3, store.listSnippets().size)
        } finally {
            helper.close()
        }
    }

    // ── SlashPromptBuilder with Quick Phrases & Instruction Cards ────────────

    @Test
    fun slashPickerFiltersSnippetsExpandsQuickPhrasesAndPrependsActiveCards() {
        val skill = SkillEntry(
            slug = "code-audit",
            name = "Code Audit",
            description = "Audit repository security",
            enabled = true,
            relativePath = ".agents/skills/code-audit/SKILL.md",
            sizeBytes = 128L,
            lastModifiedMs = 1_700_000_000_000L,
        )
        val phrase = PromptSnippetRecord(
            snippetId = "s1",
            kind = PromptSnippetKind.QUICK_PHRASE,
            title = "Standup Summary",
            triggerSlug = "standup",
            content = "Summarize yesterday's commits and today's blockers.",
            personaSlug = null,
            enabled = true,
            createdAt = "2026-05-14T00:00:00Z",
            updatedAt = "2026-05-14T00:00:00Z",
        )
        val card = PromptSnippetRecord(
            snippetId = "s2",
            kind = PromptSnippetKind.INSTRUCTION_CARD,
            title = "Cite Files",
            triggerSlug = "cite-files",
            content = "Always cite exact file paths and line numbers.",
            personaSlug = null,
            enabled = true,
            createdAt = "2026-05-14T00:00:00Z",
            updatedAt = "2026-05-14T00:00:00Z",
        )
        val cmd = AvailableCommand(name = "help", description = "Show help")

        val allItems = SlashPromptBuilder.filterItems(
            skills = listOf(skill),
            commands = listOf(cmd),
            query = "",
            includeLocalSkills = true,
            quickPhrases = listOf(phrase),
            instructionCards = listOf(card),
        )
        assertTrue(allItems.any { it is SlashPickerItem.Skill && it.entry.slug == "code-audit" })
        assertTrue(allItems.any { it is SlashPickerItem.QuickPhrase && it.snippet.triggerSlug == "standup" })
        assertTrue(allItems.any { it is SlashPickerItem.InstructionCard && it.snippet.triggerSlug == "cite-files" && it.isActive })
        assertTrue(allItems.any { it is SlashPickerItem.Command && it.command.name == "help" })

        val filtered = SlashPromptBuilder.filterItems(
            skills = listOf(skill),
            commands = listOf(cmd),
            query = "stand",
            includeLocalSkills = true,
            quickPhrases = listOf(phrase),
            instructionCards = listOf(card),
        )
        assertEquals(1, filtered.size)
        assertTrue(filtered.first() is SlashPickerItem.QuickPhrase)

        // Expand quick phrase via slash query replaces /stand
        assertEquals(
            "Summarize yesterday's commits and today's blockers.",
            SlashPromptBuilder.expandQuickPhrase("/stand", phrase.content, hadSlashQuery = true),
        )
        // Expand quick phrase via + menu appends to existing draft
        assertEquals(
            "Please help: Summarize yesterday's commits and today's blockers.",
            SlashPromptBuilder.expandQuickPhrase("Please help:", phrase.content, hadSlashQuery = false),
        )

        // Assemble prompt prepends active instruction cards
        val assembled = SlashPromptBuilder.assemblePrompt(
            stackedSkills = emptyList(),
            userPrompt = "Explain the auth flow",
            activeInstructionCards = listOf(card),
        )
        assertTrue(assembled.contains("Active Instruction Cards"))
        assertTrue(assembled.contains("Always cite exact file paths and line numbers."))
        assertTrue(assembled.endsWith("Explain the auth flow"))

        // Display prompt remains clean without instruction card boilerplate
        val display = SlashPromptBuilder.formatDisplayPrompt(
            stackedSkills = emptyList(),
            userPrompt = "Explain the auth flow",
        )
        assertEquals("Explain the auth flow", display)
    }
}
