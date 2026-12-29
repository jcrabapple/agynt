package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import java.io.File
import java.nio.file.Files

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class PersonaRegistryTest {

    @Test
    fun migratesV2DatabaseToV3AndPreservesLegacyConversations() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) {
            dbFile.delete()
        }

        // Create a realistic v2 SQLite database with a legacy conversation (agent_id = NULL)
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE conversations (
                    conversation_id TEXT PRIMARY KEY,
                    mode TEXT NOT NULL,
                    host_id TEXT,
                    project_id TEXT,
                    acp_session_id TEXT,
                    workspace_path TEXT NOT NULL,
                    title TEXT NOT NULL,
                    preview TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT 'idle',
                    model_id TEXT,
                    thought_level TEXT,
                    agent_id TEXT,
                    parent_conversation_id TEXT,
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO conversations (
                    conversation_id, mode, host_id, project_id, acp_session_id,
                    workspace_path, title, preview, status, model_id, thought_level,
                    agent_id, parent_conversation_id, is_pinned, updated_at, created_at
                ) VALUES (
                    'legacy-1', 'assistant', NULL, NULL, NULL,
                    '/root/agynt', 'Legacy Chat', '', 'idle', NULL, NULL,
                    NULL, NULL, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z'
                )
                """.trimIndent(),
            )
            rawDb.version = 2
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        try {
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, helper.readableDatabase.version)

            val convStore = ConversationStore(helper)
            val legacy = convStore.getConversation("legacy-1")
            assertNotNull(legacy)
            assertEquals("Legacy Chat", legacy!!.title)
            assertNull(legacy.agentId)

            val personaStore = PersonaStore(helper)
            personaStore.seedBuiltinsIfMissing()
            val personas = personaStore.listPersonas()
            assertEquals(4, personas.size)
            assertEquals(
                listOf("agynt", "coder", "writer", "researcher"),
                personas.map { it.slug },
            )
        } finally {
            helper.close()
        }
    }

    @Test
    fun seedsBuiltinsSupportsCrudDuplicateAndProtectsAgynt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context)
        try {
            val store = PersonaStore(helper)
            store.seedBuiltinsIfMissing()
            // Calling twice is idempotent
            store.seedBuiltinsIfMissing()

            val initial = store.listPersonas()
            assertEquals(4, initial.size)
            val agynt = store.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
            assertNotNull(agynt)
            assertTrue(agynt!!.isBuiltin)
            assertTrue(agynt.isDefaultAgynt)

            val custom = PersonaRecord(
                personaId = "custom-1",
                slug = "sql-coach",
                displayName = "SQL Coach",
                description = "Query tuning and schema review",
                iconKey = PersonaRecord.ICON_CODE,
                defaultModelId = "gemini-2.5-pro",
                defaultThoughtLevel = "high",
                enabledToolGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES),
                promptFilePath = "personas/sql-coach.md",
                isBuiltin = false,
            )
            store.upsertPersona(custom)
            val loaded = store.getPersonaBySlug("sql-coach")
            assertNotNull(loaded)
            assertEquals("SQL Coach", loaded!!.displayName)
            assertEquals("gemini-2.5-pro", loaded.defaultModelId)
            assertEquals("high", loaded.defaultThoughtLevel)
            assertEquals(setOf(PhoneToolGroup.DEVICE_AND_NOTES), loaded.enabledToolGroups)

            val copy = store.duplicatePersona(custom.personaId)
            assertNotNull(copy)
            assertEquals("sql-coach-copy", copy!!.slug)
            assertEquals("SQL Coach Copy", copy.displayName)
            assertFalse(copy.isBuiltin)

            // Built-in default agynt cannot be deleted
            var threwOnDefaultDelete = false
            try {
                store.deletePersona(agynt.personaId)
            } catch (_: IllegalStateException) {
                threwOnDefaultDelete = true
            }
            assertTrue("Expected deleting built-in agynt to throw IllegalStateException", threwOnDefaultDelete)
            assertNotNull(store.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT))

            // Custom persona can be deleted
            assertTrue(store.deletePersona(copy.personaId))
            assertNull(store.getPersonaById(copy.personaId))
        } finally {
            helper.close()
        }
    }

    @Test
    fun validatesAndSlugifiesPersonaSlugs() {
        assertTrue(PersonaSlugValidator.isValid("agynt"))
        assertTrue(PersonaSlugValidator.isValid("code-reviewer-2"))
        assertFalse(PersonaSlugValidator.isValid(""))
        assertFalse(PersonaSlugValidator.isValid("../evil"))
        assertFalse(PersonaSlugValidator.isValid("UpperCase"))
        assertFalse(PersonaSlugValidator.isValid("-leading-dash"))
        assertFalse(PersonaSlugValidator.isValid("has spaces"))

        assertEquals("code-reviewer", PersonaSlugValidator.slugify("Code Reviewer!"))
        assertEquals(
            "coder-2",
            PersonaSlugValidator.uniqueSlug("coder", setOf("agynt", "coder")),
        )
        assertEquals(
            "coder-3",
            PersonaSlugValidator.uniqueSlug("coder", setOf("agynt", "coder", "coder-2")),
        )
    }

    @Test
    fun syncsPersonasToAgentsAndPreservesExistingSoulEdits() {
        val dir = Files.createTempDirectory("agynt-persona-sync").toFile()
        try {
            val workspaceDir = File(dir, "agynt")
            val agentsDir = File(dir, "agents")
            val mgr = AssistantWorkspaceManager(workspaceDir, File(agentsDir, "agynt.md"))
            mgr.seedIfMissing()

            // Simulate user customizing SOUL.md before multi-persona upgrade
            val customSoul = "# Soul\n\nAlways reply like a concise telemetry engineer.\n"
            mgr.writeFile("SOUL.md", customSoul)

            // Simulate a dangling proot symlink in agents/coder.md
            agentsDir.mkdirs()
            val danglingLink = File(agentsDir, "coder.md").toPath()
            Files.createSymbolicLink(danglingLink, java.nio.file.Paths.get("/root/agynt/personas/coder.md"))

            val builtins = BuiltinPersonas.defaults()
            mgr.syncAllPersonas(builtins)

            // Existing SOUL.md content must be preserved in personas/agynt.md and wrapped in agents/agynt.md
            assertEquals(customSoul, File(workspaceDir, "SOUL.md").readText())
            assertEquals(customSoul, File(workspaceDir, "personas/agynt.md").readText())
            val agyntAgentText = File(agentsDir, "agynt.md").readText()
            assertTrue(agyntAgentText.startsWith("---\nname: agynt\n"))
            assertTrue(agyntAgentText.contains(customSoul.trim()))

            // Other built-in personas are synced to both personas/<slug>.md and agents/<slug>.md
            for (slug in listOf("coder", "writer", "researcher")) {
                val personaFile = File(workspaceDir, "personas/$slug.md")
                val agentFile = File(agentsDir, "$slug.md")
                assertTrue("Expected $personaFile to exist", personaFile.isFile)
                assertTrue("Expected $agentFile to exist", agentFile.isFile)
                assertFalse("Expected symlink replaced by regular file", Files.isSymbolicLink(agentFile.toPath()))
                val agentText = agentFile.readText()
                assertTrue("Expected YAML frontmatter for $slug", agentText.startsWith("---\nname: $slug\n"))
                assertTrue("Expected persona instructions inside $agentFile", agentText.contains(personaFile.readText().trim()))
            }

            // Writing a custom persona syncs both files and deleting removes both
            val custom = PersonaRecord(
                personaId = "p-custom",
                slug = "db-auditor",
                displayName = "DB Auditor",
                description = "Audits SQL migrations",
                iconKey = PersonaRecord.ICON_CODE,
                defaultModelId = null,
                defaultThoughtLevel = null,
                enabledToolGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES),
                promptFilePath = "personas/db-auditor.md",
                isBuiltin = false,
            )
            mgr.writePersonaAndSyncAgent(custom, "# DB Auditor\n\nCheck indexes.\n")
            assertEquals("# DB Auditor\n\nCheck indexes.\n", mgr.readPersonaInstructions("db-auditor"))
            val customAgentText = File(agentsDir, "db-auditor.md").readText()
            assertTrue(customAgentText.startsWith("---\nname: db-auditor\n"))
            assertTrue(customAgentText.contains("Check indexes."))

            mgr.deletePersonaFiles("db-auditor")
            assertFalse(File(workspaceDir, "personas/db-auditor.md").exists())
            assertFalse(File(agentsDir, "db-auditor.md").exists())

            // Default agynt cannot be deleted via workspace manager
            var threwOnAgyntDelete = false
            try {
                mgr.deletePersonaFiles(BuiltinPersonas.SLUG_AGYNT)
            } catch (_: SecurityException) {
                threwOnAgyntDelete = true
            }
            assertTrue("Expected deleting built-in agynt files to throw SecurityException", threwOnAgyntDelete)
            assertTrue(File(workspaceDir, "personas/agynt.md").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun intersectsGlobalAndPersonaToolGroupsInMcpRegistry() = runBlocking {
        // Global Mind toggles have DEVICE_AND_NOTES + CLIPBOARD enabled, but CALENDAR disabled.
        var globalGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES, PhoneToolGroup.CLIPBOARD)
        // Active persona only allows DEVICE_AND_NOTES + CALENDAR.
        var personaGroups: Set<PhoneToolGroup>? = setOf(PhoneToolGroup.DEVICE_AND_NOTES, PhoneToolGroup.CALENDAR)

        // Effective intersection must only be DEVICE_AND_NOTES.
        assertEquals(
            setOf(PhoneToolGroup.DEVICE_AND_NOTES),
            PersonaToolScope.effectiveToolGroups(globalGroups, personaGroups),
        )

        val registry = PhoneToolRegistry(
            backend = FakePhoneToolBackend(),
            enabledGroupsProvider = { PersonaToolScope.effectiveToolGroups(globalGroups, personaGroups) },
            actionGuardBroker = ActionGuardBroker(
                hasAllowRule = { true },
                saveAllowRule = {},
            ),
        )

        val exposedNames = registry.listEnabledToolsJson()
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.content }
            .toSet()

        assertTrue("device_status should be exposed", "device_status" in exposedNames)
        assertFalse("clipboard_read should be hidden by persona scope", "clipboard_read" in exposedNames)
        assertFalse("calendar_list_events should be hidden by global Mind toggle", "calendar_list_events" in exposedNames)

        // Direct call to a tool blocked by persona scope returns an error
        val blockedResult = registry.callTool("clipboard_read", JsonObject(emptyMap()))
        assertTrue(blockedResult.isError)
        assertTrue(blockedResult.text.contains("disabled", ignoreCase = true))

        // Direct call to an allowed tool succeeds
        val allowedResult = registry.callTool("device_status", JsonObject(emptyMap()))
        assertFalse(allowedResult.isError)
        assertEquals("battery=90%", allowedResult.text)

        // Switching to a persona with zero tools disables all MCP tools even when global toggles are on
        personaGroups = emptySet()
        assertTrue(registry.listEnabledToolsJson().isEmpty())
    }

    private class FakePhoneToolBackend : PhoneToolBackend {
        override fun deviceStatus(): String = "battery=90%"
        override fun notesSearch(query: String): String = ""
        override fun notesAppend(relativePath: String, content: String): String = "ok"
        override fun remindersList(includeFired: Boolean): String = "[]"
        override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String = "ok"
        override fun shareInboxList(limit: Int): String = "[]"
        override fun clipboardRead(): String = "secret"
        override fun clipboardWrite(text: String): String = "ok"
        override fun calendarListEvents(daysAhead: Int): String = "[]"
        override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String = "ok"
        override fun openUrl(url: String): String = "ok"
        override fun composeEmail(to: String, subject: String, body: String): String = "ok"
        override fun composeSms(to: String, body: String): String = "ok"
        override fun postNotification(title: String, body: String): String = "ok"
        override fun remoteHostsList(): String = "[]"
        override fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean): String = "ok"
        override fun screenReadTree(maxNodes: Int): String = "{}"
        override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
        override fun screenTap(nodeId: String): String = "ok"
        override fun screenType(nodeId: String, text: String): String = "ok"
        override fun screenScroll(direction: ScrollDirection): String = "ok"
        override fun appLaunch(packageName: String): String = "ok"
    }
}
