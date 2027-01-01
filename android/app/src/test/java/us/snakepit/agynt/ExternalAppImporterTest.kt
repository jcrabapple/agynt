package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.backup.Argon2Params
import us.snakepit.agynt.backup.ExternalAppImporter
import us.snakepit.agynt.backup.ExternalAppSource
import us.snakepit.agynt.backup.ExternalImportSelection
import us.snakepit.agynt.backup.ExternalImportValidationException
import us.snakepit.agynt.backup.ImportCategory
import us.snakepit.agynt.backup.ImportConflictPolicy
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExternalAppImporterTest {
    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var dbHelper: AgyntDbHelper
    private lateinit var workspaceManager: AssistantWorkspaceManager
    private lateinit var preferences: AgyntPreferences
    private lateinit var sshKeyVault: SshKeyVault
    private lateinit var mcpSecretVault: McpSecretVault
    private lateinit var backupManager: WorkspaceBackupManager
    private lateinit var conversationStore: ConversationStore
    private lateinit var personaStore: PersonaStore
    private lateinit var mcpServerStore: McpServerStore
    private lateinit var importer: ExternalAppImporter

    private val fastParams = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)

    private class PassthroughCipherEngine : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray) = EncryptedPayload(ByteArray(12) { 1 }, plaintext.copyOf())
        override fun decrypt(payload: EncryptedPayload) = payload.ciphertext.copyOf()
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)
        context.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        tempRoot = Files.createTempDirectory("agynt_ext_imp_test_").toFile()
        dbHelper = AgyntDbHelper(context)
        workspaceManager = AssistantWorkspaceManager(
            workspaceDir = File(tempRoot, "root/agynt"),
            agentFile = File(tempRoot, "root/.gemini/config/agents/agynt.md"),
        )
        workspaceManager.seedIfMissing()
        preferences = AgyntPreferences(context)
        val cipher = PassthroughCipherEngine()
        sshKeyVault = SshKeyVault(File(tempRoot, "vault.json"), cipher)
        mcpSecretVault = McpSecretVault(File(tempRoot, "mcp_vault.json"), cipher)
        backupManager = WorkspaceBackupManager(
            context = context,
            dbHelper = dbHelper,
            workspaceManager = workspaceManager,
            preferences = preferences,
            sshKeyVault = sshKeyVault,
            mcpSecretVault = mcpSecretVault,
            snapshotsDir = File(tempRoot, "snapshots"),
            argon2Params = fastParams,
        )
        conversationStore = ConversationStore(dbHelper)
        personaStore = PersonaStore(dbHelper)
        mcpServerStore = McpServerStore(dbHelper)
        importer = ExternalAppImporter(
            conversationStore = conversationStore,
            workspaceManager = workspaceManager,
            personaStore = personaStore,
            mcpServerStore = mcpServerStore,
            mcpSecretVault = mcpSecretVault,
            backupManager = backupManager,
        )
    }

    @After
    fun tearDown() {
        dbHelper.close()
        tempRoot.deleteRecursively()
    }

    @Test
    fun chatGptExportImportsPreservingOrderTimestampsAndFtsSearch() {
        val chatGptJson = """
            [
              {
                "id": "gpt-1",
                "title": "Rust Async Architecture",
                "create_time": 1735689600.0,
                "update_time": 1735693200.0,
                "current_node": "n3",
                "mapping": {
                  "n1": { "id": "n1", "parent": null, "children": ["n2"], "message": null },
                  "n2": {
                    "id": "n2",
                    "parent": "n1",
                    "children": ["n3"],
                    "message": {
                      "author": { "role": "user" },
                      "create_time": 1735689605.0,
                      "content": { "content_type": "text", "parts": ["Explain Tokio work-stealing scheduler"] }
                    }
                  },
                  "n3": {
                    "id": "n3",
                    "parent": "n2",
                    "children": [],
                    "message": {
                      "author": { "role": "assistant" },
                      "create_time": 1735689620.0,
                      "content": { "content_type": "text", "parts": ["Tokio uses a multi-threaded work-stealing runtime with per-worker queues."] }
                    }
                  }
                }
              }
            ]
        """.trimIndent()
        val zipBytes = buildZip(mapOf("conversations.json" to chatGptJson.toByteArray()))

        val plan = importer.inspect(zipBytes, "chatgpt-export.zip")
        assertEquals(listOf(ExternalAppSource.CHATGPT), plan.detectedSources)
        assertEquals(1, plan.conversations.size)
        assertEquals(2, plan.totalMessageCount)
        assertEquals(0, conversationStore.listConversations().size) // Dry-run makes zero writes

        val result = importer.commit(plan, plan.defaultSelection())
        assertEquals(1, result.importedConversations)
        assertEquals(2, result.importedMessages)
        assertNotNull(result.snapshot)

        val stored = conversationStore.listConversations()
        assertEquals(1, stored.size)
        assertEquals("Rust Async Architecture", stored.first().title)
        assertEquals("2025-01-01T00:00:00Z", stored.first().createdAt)
        assertEquals("2025-01-01T01:00:00Z", stored.first().updatedAt)

        val messages = conversationStore.loadMessages(stored.first().conversationId)
        assertEquals(2, messages.size)
        assertTrue(messages[0] is TimelineItem.UserMessage)
        assertTrue(messages[1] is TimelineItem.AssistantMessage)
        assertEquals("Explain Tokio work-stealing scheduler", (messages[0] as TimelineItem.UserMessage).text)

        // Full-text search verification
        val ftsHits = conversationStore.searchConversations("work-stealing")
        assertEquals(1, ftsHits.size)
        assertEquals("Rust Async Architecture", ftsHits.first().conversation.title)
    }

    @Test
    fun claudeExportDetectsConversationsProjectsAndMemories() {
        val conversationsJson = """
            [
              {
                "uuid": "cl-1",
                "name": "Design System Critique",
                "created_at": "2026-02-10T12:00:00Z",
                "updated_at": "2026-02-10T12:15:00Z",
                "chat_messages": [
                  { "uuid": "m1", "sender": "human", "text": "Review our Obsidian palette contrast." },
                  { "uuid": "m2", "sender": "assistant", "text": "All primary text tokens exceed WCAG AA 4.5:1." }
                ]
              }
            ]
        """.trimIndent()
        val memoriesJson = """{"conversations_memory": "Prefers concise technical reviews and Kotlin."}"""
        val zipBytes = buildZip(
            mapOf(
                "conversations.json" to conversationsJson.toByteArray(),
                "memories.json" to memoriesJson.toByteArray(),
            ),
        )

        val plan = importer.inspect(zipBytes, "claude-data.zip")
        assertEquals(listOf(ExternalAppSource.CLAUDE), plan.detectedSources)
        assertEquals(1, plan.conversations.size)
        assertEquals(2, plan.totalMessageCount)
        assertTrue(plan.workspaceFiles.any { it.relativePath == "MEMORY.md" })

        val result = importer.commit(plan, plan.defaultSelection())
        assertEquals(1, result.importedConversations)
        assertEquals(1, result.importedWorkspaceFiles)
        assertTrue(workspaceManager.readFile("MEMORY.md").contains("concise technical reviews"))
    }

    @Test
    fun chatboxJsonExportImportsSessionsCopilotsAndMcpServers() {
        val chatboxJson = """
            {
              "chat-sessions": [
                {
                  "id": "cb-1",
                  "name": "SQLite Indexing Notes",
                  "messages": [
                    { "id": "1", "role": "user", "content": "How does FTS5 work?", "timestamp": 1736000000000 },
                    { "id": "2", "role": "assistant", "content": "FTS5 builds an inverted index.", "timestamp": 1736000060000 }
                  ]
                }
              ],
              "myCopilots": [
                { "name": "Code Reviewer", "prompt": "Focus on security and correctness." }
              ],
              "settings": {
                "mcp": {
                  "servers": [
                    {
                      "name": "github",
                      "type": "http",
                      "url": "https://mcp.github.example/v1",
                      "headers": { "Authorization": "Bearer ghp_secret123" }
                    },
                    {
                      "name": "agynt-android",
                      "type": "http",
                      "url": "http://127.0.0.1:9999/mcp"
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val plan = importer.inspect(chatboxJson.toByteArray(), "chatbox-backup.json")
        assertEquals(listOf(ExternalAppSource.CHATBOX), plan.detectedSources)
        assertEquals(1, plan.conversations.size)
        assertEquals(1, plan.workspaceFiles.size)
        assertEquals(1, plan.mcpServers.size)
        assertEquals("github", plan.mcpServers.first().name)
        assertEquals(1, plan.mcpSecretCount)
        assertTrue(plan.skippedNotices.any { it.contains("agynt-android") })

        val result = importer.commit(plan, plan.defaultSelection())
        assertEquals(1, result.importedConversations)
        assertEquals(1, result.importedMcpServers)
        assertEquals(1, result.storedMcpSecretsCount)

        val storedServer = mcpServerStore.getServerByName("github")
        assertNotNull(storedServer)
        assertNotNull(storedServer!!.vaultKeyRef)
        val secret = mcpSecretVault.loadSecret(storedServer.vaultKeyRef!!)
        assertEquals("ghp_secret123", secret?.bearerToken)
    }

    @Test
    fun combinedCherryStudioAndOpenClawBundleSupportsCategoryTogglingConflictWarningAndRollback() {
        // Pre-existing user state to test conflict warning + rollback
        workspaceManager.writeFile("SOUL.md", "# Existing Custom Soul\n\nI am the user's original assistant.\n")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "orig_1",
                workspacePath = workspaceManager.workspaceDir.absolutePath,
                title = "Existing Chat",
                preview = "Original message",
                createdAt = "2026-01-01T00:00:00Z",
                updatedAt = "2026-01-01T00:00:00Z",
            ),
        )

        val cherryDataJson = """
            {
              "indexedDB": {
                "message_blocks": [
                  { "id": "b1", "content": "Draft release notes for v2." },
                  { "id": "b2", "content": "Here are the v2 release notes." }
                ],
                "topics": [
                  {
                    "id": "t1",
                    "name": "Existing Chat",
                    "messages": [
                      { "role": "user", "blocks": ["b1"], "createdAt": "2026-01-01T00:00:00Z" }
                    ]
                  },
                  {
                    "id": "t2",
                    "name": "Release Planning",
                    "messages": [
                      { "role": "user", "blocks": ["b1"], "createdAt": "2026-03-01T10:00:00Z" },
                      { "role": "assistant", "blocks": ["b2"], "createdAt": "2026-03-01T10:01:00Z" }
                    ]
                  }
                ]
              },
              "localStorage": {
                "persist:cherry-studio": "{\"mcp\":\"{\\\"servers\\\":[{\\\"name\\\":\\\"linear\\\",\\\"type\\\":\\\"http\\\",\\\"baseUrl\\\":\\\"https://mcp.linear.app/mcp\\\",\\\"headers\\\":{\\\"Authorization\\\":\\\"Bearer lin_tok_999\\\"}}]}\"}"
              }
            }
        """.trimIndent()

        val openClawSkill = """
            ---
            name: PR Reviewer
            description: Audits pull requests for regressions
            ---
            Check tests and edge cases first.
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "data.json" to cherryDataJson.toByteArray(),
                "SOUL.md" to "# OpenClaw Soul\n\nDirect and crisp.".toByteArray(),
                "USER.md" to "# User\n\nAndroid engineer.".toByteArray(),
                "MEMORY.md" to "# Memory\n\n- Uses Kotlin & Compose.".toByteArray(),
                "openclaw.json" to """{"mcpServers":{"filesystem":{"command":"npx","args":["-y","@modelcontextprotocol/server-filesystem"]}}}""".toByteArray(),
                "skills/pr-reviewer/SKILL.md" to openClawSkill.toByteArray(),
            ),
        )

        val plan = importer.inspect(zipBytes, "workspace-export-2026.zip")
        assertEquals(
            listOf(ExternalAppSource.CHERRY_STUDIO, ExternalAppSource.OPENCLAW),
            plan.detectedSources,
        )
        assertEquals("Cherry Studio & OpenClaw Bundle", plan.sourceBadgeLabel)
        assertEquals(2, plan.conversations.size)
        assertEquals(1, plan.duplicateConversationCount)
        assertTrue(plan.conflictingCoreFiles.contains("SOUL.md"))
        assertEquals(1, plan.skills.size)
        assertEquals(2, plan.mcpServers.size)
        assertEquals(
            setOf(
                ImportCategory.CONVERSATIONS,
                ImportCategory.PERSONAS_AND_MEMORY,
                ImportCategory.SKILLS,
                ImportCategory.MCP_SERVERS,
            ),
            plan.availableCategories,
        )

        // Toggle OFF MCP servers while keeping Conversations, Personas & Memory, and Skills checked
        val selection = ExternalImportSelection(
            importConversations = true,
            importPersonasAndMemory = true,
            importSkills = true,
            importMcpServers = false,
            conflictPolicy = ImportConflictPolicy.SKIP_DUPLICATES,
        )
        val result = importer.commit(plan, selection)
        assertEquals(1, result.importedConversations) // 1 duplicate skipped
        assertEquals(1, result.skippedDuplicateConversations)
        assertEquals(3, result.importedWorkspaceFiles)
        assertTrue(result.mergedCoreFiles.contains("SOUL.md"))
        assertEquals(1, result.importedSkills)
        assertEquals(0, result.importedMcpServers) // Excluded by toggle!
        assertEquals(0, mcpServerStore.listServers().size)
        assertNotNull(result.snapshot)

        // Verify SOUL.md was merged non-destructively (not silently overwritten)
        val mergedSoul = workspaceManager.readFile("SOUL.md")
        assertTrue(mergedSoul.contains("original assistant"))
        assertTrue(mergedSoul.contains("Direct and crisp"))

        // Verify rollback restores exact prior state!
        backupManager.rollbackToSnapshot(result.snapshot!!.id)
        conversationStore.clearCaches()
        val rolledBackChats = conversationStore.listConversations()
        assertEquals(1, rolledBackChats.size)
        assertEquals("Existing Chat", rolledBackChats.first().title)
        val rolledBackSoul = workspaceManager.readFile("SOUL.md")
        assertTrue(rolledBackSoul.contains("original assistant"))
        assertFalse(rolledBackSoul.contains("Direct and crisp"))
    }

    @Test
    fun claudeCodeBundleImportsInstructionsCommandsAndMcpServers() {
        val zipBytes = buildZip(
            mapOf(
                "CLAUDE.md" to "# Project Conventions\n\nAlways run unit tests.".toByteArray(),
                ".claude/commands/release-check.md" to "# Release Check\n\nVerify changelog and signed APK.".toByteArray(),
                ".mcp.json" to """{"mcpServers":{"sentry":{"url":"https://mcp.sentry.dev/mcp","headers":{"Authorization":"Bearer sntrys_abc"}}}}""".toByteArray(),
            ),
        )

        val plan = importer.inspect(zipBytes, "claude-code-bundle.zip")
        assertEquals(listOf(ExternalAppSource.CLAUDE_CODE), plan.detectedSources)
        assertEquals(1, plan.workspaceFiles.size)
        assertEquals(1, plan.skills.size)
        assertEquals(1, plan.mcpServers.size)

        val result = importer.commit(plan, plan.defaultSelection())
        assertEquals(1, result.importedWorkspaceFiles)
        assertEquals(1, result.importedSkills)
        assertEquals(1, result.importedMcpServers)
        assertTrue(workspaceManager.listSkills().any { it.slug == "release-check" })
        assertNotNull(mcpServerStore.getServerByName("sentry"))
    }

    @Test
    fun nativeEncryptedBackupAndMalformedOrTraversalFilesAreHandledSafely() {
        val (encryptedBytes, _) = backupManager.createEncryptedBackupBytes("test-passphrase-123")
        val nativePlan = importer.inspect(encryptedBytes, "backup.agyntbak")
        assertEquals(listOf(ExternalAppSource.AGYNT_ENCRYPTED), nativePlan.detectedSources)
        assertTrue(nativePlan.requiresNativeEncryptedRestore)

        // Malformed JSON leaves DB and workspace untouched
        val beforeChats = conversationStore.listConversations().size
        val beforeSoul = workspaceManager.readFile("SOUL.md")
        try {
            importer.inspect("{not valid json".toByteArray(), "broken.json")
            fail("Expected ExternalImportValidationException for malformed JSON")
        } catch (e: ExternalImportValidationException) {
            assertTrue(e.message!!.contains("Supported formats"))
        }

        // Path traversal ZIP rejected before any mutation
        val traversalZip = buildZip(mapOf("../evil.md" to "pwned".toByteArray()))
        try {
            importer.inspect(traversalZip, "evil.zip")
            fail("Expected ExternalImportValidationException for path traversal")
        } catch (e: ExternalImportValidationException) {
            assertTrue(e.message!!.contains("Path traversal"))
        }

        assertEquals(beforeChats, conversationStore.listConversations().size)
        assertEquals(beforeSoul, workspaceManager.readFile("SOUL.md"))
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
