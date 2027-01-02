package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.backup.Argon2Params
import us.snakepit.agynt.backup.BackupCrypto
import us.snakepit.agynt.backup.BackupManifest
import us.snakepit.agynt.backup.BackupValidationException
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.backup.WrongPassphraseException
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.theme.AgyntThemePreset
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WorkspaceBackupManagerTest {
    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var dbHelper: AgyntDbHelper
    private lateinit var workspaceManager: AssistantWorkspaceManager
    private lateinit var preferences: AgyntPreferences
    private lateinit var vault: SshKeyVault
    private lateinit var mcpSecretVault: McpSecretVault
    private lateinit var backupManager: WorkspaceBackupManager
    private lateinit var conversationStore: ConversationStore
    private lateinit var routineStore: RoutineStore
    private lateinit var remoteHostStore: RemoteHostStore
    private lateinit var permissionRuleStore: PermissionRuleStore
    private lateinit var reminderStore: ReminderStore
    private lateinit var shareInboxStore: ShareInboxStore
    private lateinit var mcpServerStore: McpServerStore

    private val fastParams = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private val json = Json { ignoreUnknownKeys = true }

    private class PassthroughCipherEngine : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray) = EncryptedPayload(ByteArray(12) { 1 }, plaintext.copyOf())
        override fun decrypt(payload: EncryptedPayload) = payload.ciphertext.copyOf()
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)
        context.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        tempRoot = Files.createTempDirectory("agynt_backup_test_").toFile()
        dbHelper = AgyntDbHelper(context)
        workspaceManager = AssistantWorkspaceManager(
            workspaceDir = File(tempRoot, "root/agynt"),
            agentFile = File(tempRoot, "root/.gemini/config/agents/agynt.md"),
        )
        workspaceManager.seedIfMissing()
        preferences = AgyntPreferences(context)
        vault = SshKeyVault(File(tempRoot, "vault.json"), PassthroughCipherEngine())
        mcpSecretVault = McpSecretVault(File(tempRoot, "mcp_vault.json"), PassthroughCipherEngine())
        backupManager = WorkspaceBackupManager(
            context = context,
            dbHelper = dbHelper,
            workspaceManager = workspaceManager,
            preferences = preferences,
            sshKeyVault = vault,
            mcpSecretVault = mcpSecretVault,
            appVersion = "0.1.0-test",
            snapshotsDir = File(tempRoot, "snapshots"),
            argon2Params = fastParams,
        )
        conversationStore = ConversationStore(dbHelper)
        routineStore = RoutineStore(dbHelper)
        remoteHostStore = RemoteHostStore(dbHelper)
        permissionRuleStore = PermissionRuleStore(dbHelper)
        reminderStore = ReminderStore(dbHelper)
        shareInboxStore = ShareInboxStore(dbHelper)
        mcpServerStore = McpServerStore(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
        tempRoot.deleteRecursively()
    }

    @Test
    fun fullBackupContainsAllRequiredEntriesExcludesSecretsAndRestoresCleanly() {
        // Seed rich workspace state
        workspaceManager.writeFile("USER.md", "# User\nPrefers dark mode.\n")
        workspaceManager.createNote("Migration Note", "# Migration\nRemember to test WebDAV.")

        vault.storeKey("ssh_key_1", "PRIVATE_KEY_MATERIAL")
        remoteHostStore.upsertHost(
            RemoteHostRecord(
                hostId = "h1",
                label = "Prod Box",
                hostname = "prod.example.org",
                username = "dev",
                authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                vaultKeyRef = "ssh_key_1",
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        remoteHostStore.upsertHost(
            RemoteHostRecord(
                hostId = "h2",
                label = "Tailscale Box",
                hostname = "ts.example.ts.net",
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        remoteHostStore.upsertProject(
            PinnedProjectRecord(
                projectId = "p1",
                hostId = "h1",
                label = "agynt",
                workspacePath = "/home/dev/agynt",
                lastUsedAt = "2026-01-02T00:00:00Z",
            ),
        )
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "c1",
                workspacePath = "/root/agynt",
                title = "Backup Design",
                preview = "Let's plan backups",
                updatedAt = "2026-01-03T10:00:00Z",
                createdAt = "2026-01-03T09:00:00Z",
            ),
        )
        conversationStore.replaceMessages(
            "c1",
            listOf(
                TimelineItem.UserMessage(id = "u1", text = "How do backups work?"),
                TimelineItem.AssistantMessage(id = "a1", text = "Encrypted with Argon2id + ChaCha20-Poly1305."),
            ),
        )
        conversationStore.saveDraft("c1", "unsent draft text")
        routineStore.upsertRoutine(
            RoutineRecord(
                routineId = "r1",
                title = "Morning Briefing",
                prompt = "Summarize my day",
                cronOrSchedule = "daily@07:30",
                createdAt = "2026-01-01T07:00:00Z",
            ),
        )
        permissionRuleStore.upsertAllowRule("local_mcp", "notes_read")
        reminderStore.createReminder("Call Alice", "Discuss release", 1_900_000_000_000L)
        shareInboxStore.addShare("Article", "Interesting link", "text/plain", null)

        // Configure portable + device-specific preferences
        preferences.setThemePreset(AgyntThemePreset.WARM_DAYLIGHT)
        preferences.setIdleTimeoutMinutes(30)
        preferences.setToolGroupEnabled(PhoneToolGroup.CALENDAR, true)
        preferences.setVoiceSpeed(1.25f)
        preferences.saveUpEndpoint("https://ntfy.sh/up_device_token", "https://ntfy.sh", "agynt_topic")
        preferences.saveQuotaSnapshot("""{"quota": 99}""", "2026-01-03T00:00:00Z")

        val (encrypted, stats) = backupManager.createEncryptedBackupBytes("my-secret-passphrase")
        assertEquals(1, stats.conversationCount)
        assertEquals(1, stats.routineCount)
        assertEquals(2, stats.remoteHostCount)
        assertEquals(1, stats.pinnedProjectCount)
        assertEquals(1, stats.permissionRuleCount)
        assertEquals(1, stats.reminderCount)
        assertEquals(1, stats.shareInboxCount)

        // Inspect decrypted ZIP contents
        val decryptedZip = BackupCrypto.decrypt(encrypted, "my-secret-passphrase")
        val entryNames = mutableSetOf<String>()
        var prefsJson = ""
        ZipInputStream(ByteArrayInputStream(decryptedZip)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entryNames.add(e.name)
                if (e.name == BackupManifest.ENTRY_PREFERENCES) {
                    prefsJson = zis.readBytes().toString(Charsets.UTF_8)
                }
                zis.closeEntry()
            }
        }
        assertTrue(BackupManifest.ENTRY_MANIFEST in entryNames)
        assertTrue(BackupManifest.ENTRY_DATABASE in entryNames)
        assertTrue(BackupManifest.ENTRY_PREFERENCES in entryNames)
        assertTrue("workspace/USER.md" in entryNames)
        assertTrue("workspace/notes/migration-note.md" in entryNames)
        // Must NEVER export vault.json or device-specific UnifiedPush tokens / quota cache
        assertFalse(entryNames.any { it.contains("vault.json") })
        assertFalse(prefsJson.contains("up_device_token"))
        assertFalse(prefsJson.contains("quota"))

        // Simulate a clean device install (wipe DB, memory, prefs, and vault)
        dbHelper.close()
        context.deleteDatabase(AgyntDbHelper.DB_NAME)
        workspaceManager.workspaceDir.deleteRecursively()
        workspaceManager.seedIfMissing()
        preferences.setThemePreset(AgyntThemePreset.OBSIDIAN)
        preferences.setToolGroupEnabled(PhoneToolGroup.CALENDAR, false)
        preferences.setIdleTimeoutMinutes(5)
        preferences.clearUpRegistration(dismissAutoConfig = false)
        vault.deleteKey("ssh_key_1")

        // SEC-02: Inspect detects added allow rules and tool groups before restore
        val inspectedDiff = backupManager.inspectBackupSecurityDiff(encrypted, "my-secret-passphrase")
        assertTrue(inspectedDiff.hasWidening)
        assertEquals(listOf("notes_read"), inspectedDiff.addedAllowRules)
        assertEquals(listOf(PhoneToolGroup.CALENDAR), inspectedDiff.addedToolGroups)

        // SEC-02: Default restore keeps local security state (skips added allow rules and tool groups)
        val defaultReport = backupManager.restoreFromBytesWithReport(encrypted, "my-secret-passphrase", RestoreMode.OVERWRITE)
        val result = defaultReport.result
        assertFalse(result.isLegacyMemoryZip)
        assertNotNull(result.snapshotCreated)
        // Prod Box needs SSH key re-import, Tailscale Box does not!
        assertEquals(listOf("Prod Box"), result.hostsNeedingSshKeys)
        assertEquals(listOf("notes_read"), defaultReport.securityDiff.skippedAllowRules)
        assertEquals(listOf(PhoneToolGroup.CALENDAR), defaultReport.securityDiff.skippedToolGroups)
        assertFalse(permissionRuleStore.hasAllowRule("local_mcp", "notes_read"))
        assertFalse(PhoneToolGroup.CALENDAR in preferences.enabledToolGroups.value)

        // Verify all non-security SQLite tables, memory files, and portable preferences restored
        assertEquals(1, conversationStore.listConversations().size)
        assertEquals("Backup Design", conversationStore.getConversation("c1")?.title)
        assertEquals(2, conversationStore.loadMessages("c1").size)
        assertEquals("unsent draft text", conversationStore.loadDraft("c1"))
        assertEquals(1, routineStore.listRoutines().size)
        assertEquals(2, remoteHostStore.listHosts().size)
        assertEquals(1, remoteHostStore.listProjects().size)
        assertEquals(1, reminderStore.listReminders(includeFired = true).size)
        assertEquals(1, shareInboxStore.listRecent().size)
        assertTrue(workspaceManager.readFile("USER.md").contains("Prefers dark mode."))
        assertTrue(workspaceManager.readFile("notes/migration-note.md").contains("Remember to test WebDAV."))
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT, preferences.themePreset.value)
        assertEquals(30, preferences.idleTimeoutMinutes.value)
        assertEquals(1.25f, preferences.voiceSpeed.value, 0.001f)
        // Device-bound UnifiedPush endpoint was NOT restored from old device
        assertNull(preferences.upEndpoint.value)

        // Explicit opt-in applies the widened allow rules and tool groups
        val optInReport = backupManager.restoreFromBytesWithReport(
            encrypted,
            "my-secret-passphrase",
            RestoreMode.OVERWRITE,
            applySecurityWidening = true,
        )
        assertTrue(optInReport.securityDiff.appliedSecurityWidening)
        assertTrue(optInReport.securityDiff.skippedAllowRules.isEmpty())
        assertTrue(optInReport.securityDiff.skippedToolGroups.isEmpty())
        assertTrue(permissionRuleStore.hasAllowRule("local_mcp", "notes_read"))
        assertTrue(PhoneToolGroup.CALENDAR in preferences.enabledToolGroups.value)
    }

    @Test
    fun wrongPassphraseFailsCleanlyWithoutTouchingLiveData() {
        workspaceManager.writeFile("USER.md", "Original user content")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "live-1",
                workspacePath = "/root/agynt",
                title = "Live Chat",
                updatedAt = "2026-01-05T00:00:00Z",
                createdAt = "2026-01-05T00:00:00Z",
            ),
        )
        val (encrypted, _) = backupManager.createEncryptedBackupBytes("correct-pass")

        // Modify live state
        workspaceManager.writeFile("USER.md", "Newer live content")

        try {
            backupManager.restoreFromBytes(encrypted, "wrong-pass", RestoreMode.OVERWRITE)
            fail("Expected WrongPassphraseException")
        } catch (_: WrongPassphraseException) {
            // Expected
        }

        // Live data and snapshot list must remain untouched
        assertEquals("Newer live content", workspaceManager.readFile("USER.md"))
        assertEquals("Live Chat", conversationStore.getConversation("live-1")?.title)
        assertTrue(backupManager.listSnapshots().isEmpty())
    }

    @Test
    fun preRestoreSnapshotsRetainLastThreeAndRollbackRevertsState() {
        workspaceManager.writeFile("USER.md", "State A")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-a",
                workspacePath = "/root/agynt",
                title = "Chat A",
                updatedAt = "2026-01-01T00:00:00Z",
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        preferences.setThemePreset(AgyntThemePreset.WARM_DAYLIGHT)
        val (backupA, _) = backupManager.createEncryptedBackupBytes("pw")

        // Mutate to State B
        workspaceManager.writeFile("USER.md", "State B")
        conversationStore.deleteConversation("conv-a")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-b",
                workspacePath = "/root/agynt",
                title = "Chat B",
                updatedAt = "2026-01-02T00:00:00Z",
                createdAt = "2026-01-02T00:00:00Z",
            ),
        )
        preferences.setThemePreset(AgyntThemePreset.OBSIDIAN)

        // Restoring backupA creates a pre-restore snapshot of State B
        val restoreRes = backupManager.restoreFromBytes(backupA, "pw", RestoreMode.OVERWRITE)
        assertEquals("State A", workspaceManager.readFile("USER.md"))
        assertNotNull(conversationStore.getConversation("conv-a"))
        assertNull(conversationStore.getConversation("conv-b"))
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT, preferences.themePreset.value)

        // Roll back to the pre-restore snapshot -> returns to State B!
        val snapId = restoreRes.snapshotCreated!!.id
        backupManager.rollbackToSnapshot(snapId)
        assertEquals("State B", workspaceManager.readFile("USER.md"))
        assertNull(conversationStore.getConversation("conv-a"))
        assertNotNull(conversationStore.getConversation("conv-b"))
        assertEquals(AgyntThemePreset.OBSIDIAN, preferences.themePreset.value)

        // Create 4 more snapshots (separated by distinct timestamps) and verify only last 3 are kept
        repeat(4) { idx ->
            Thread.sleep(5)
            backupManager.createPreRestoreSnapshot("snap-$idx")
        }
        assertEquals(WorkspaceBackupManager.MAX_SNAPSHOTS, backupManager.listSnapshots().size)
    }

    @Test
    fun mergeRestorePreservesNewerRecordsAndInsertsMissingRecords() {
        // Backup has conv-shared (older), conv-backup-only, routine-1 (older), and USER.md (older)
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-shared",
                workspacePath = "/root/agynt",
                title = "Old Title From Backup",
                updatedAt = "2026-01-01T10:00:00Z",
                createdAt = "2026-01-01T09:00:00Z",
            ),
        )
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-backup-only",
                workspacePath = "/root/agynt",
                title = "Only In Backup",
                updatedAt = "2026-01-01T12:00:00Z",
                createdAt = "2026-01-01T12:00:00Z",
            ),
        )
        workspaceManager.writeFile("USER.md", "Old backup USER.md")
        File(workspaceManager.workspaceDir, "USER.md").setLastModified(1_700_000_000_000L)
        workspaceManager.createNote("Backup Note", "From backup")

        val (backupBytes, _) = backupManager.createEncryptedBackupBytes("pw")

        // Now modify live workspace: newer conv-shared, new conv-local-only, remove conv-backup-only, newer USER.md
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-shared",
                workspacePath = "/root/agynt",
                title = "Newer Local Title",
                updatedAt = "2026-01-05T10:00:00Z",
                createdAt = "2026-01-01T09:00:00Z",
            ),
        )
        conversationStore.deleteConversation("conv-backup-only")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv-local-only",
                workspacePath = "/root/agynt",
                title = "Only On Device",
                updatedAt = "2026-01-05T12:00:00Z",
                createdAt = "2026-01-05T12:00:00Z",
            ),
        )
        workspaceManager.writeFile("USER.md", "Newer local USER.md")
        File(workspaceManager.workspaceDir, "USER.md").setLastModified(1_800_000_000_000L)
        workspaceManager.deleteFile("notes/backup-note.md")

        backupManager.restoreFromBytes(backupBytes, "pw", RestoreMode.MERGE)

        assertEquals("Newer Local Title", conversationStore.getConversation("conv-shared")?.title)
        assertEquals("Only In Backup", conversationStore.getConversation("conv-backup-only")?.title)
        assertEquals("Only On Device", conversationStore.getConversation("conv-local-only")?.title)
        assertEquals("Newer local USER.md", workspaceManager.readFile("USER.md"))
        assertEquals("From backup", workspaceManager.readFile("notes/backup-note.md"))
    }

    @Test
    fun legacyMemoryZipRestoresMarkdownWithoutDeletingDatabaseRecords() {
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "keep-me",
                workspacePath = "/root/agynt",
                title = "Must Survive Legacy Import",
                updatedAt = "2026-01-05T00:00:00Z",
                createdAt = "2026-01-05T00:00:00Z",
            ),
        )
        routineStore.upsertRoutine(
            RoutineRecord(
                routineId = "r-keep",
                title = "Keep Routine",
                prompt = "hi",
                cronOrSchedule = "daily@08:00",
                createdAt = "2026-01-05T00:00:00Z",
            ),
        )

        // Build legacy unencrypted agynt-memory.zip (no manifest.json)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("SOUL.md"))
            zos.write("# Legacy Soul\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("notes/imported.md"))
            zos.write("# Legacy Note\n".toByteArray())
            zos.closeEntry()
        }

        val res = backupManager.restoreFromBytes(baos.toByteArray(), passphrase = null, mode = RestoreMode.OVERWRITE)
        assertTrue(res.isLegacyMemoryZip)
        assertEquals(2, res.restoredMemoryFiles)
        assertNotNull(res.snapshotCreated)
        assertEquals("# Legacy Soul\n", workspaceManager.readFile("SOUL.md"))
        assertEquals("# Legacy Note\n", workspaceManager.readFile("notes/imported.md"))
        // SQLite records are completely intact!
        assertNotNull(conversationStore.getConversation("keep-me"))
        assertEquals(1, routineStore.listRoutines().size)
    }

    @Test
    fun rejectsPathTraversalAndCorruptedChecksumBeforeModifyingLiveData() {
        workspaceManager.writeFile("USER.md", "Safe content")

        // 1. Path traversal ZIP
        val evilZip = ByteArrayOutputStream().also { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.md"))
                zos.write("pwned".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()

        try {
            backupManager.restoreFromBytes(evilZip, null, RestoreMode.OVERWRITE)
            fail("Expected BackupValidationException for path traversal")
        } catch (_: BackupValidationException) {
            // Expected
        }
        assertEquals("Safe content", workspaceManager.readFile("USER.md"))
        assertTrue(backupManager.listSnapshots().isEmpty())

        // 2. Corrupted checksum in manifest
        val (validEncrypted, _) = backupManager.createEncryptedBackupBytes("pw")
        val validZip = BackupCrypto.decrypt(validEncrypted, "pw")
        val corruptedZip = ByteArrayOutputStream().also { baos ->
            ZipOutputStream(baos).use { zos ->
                ZipInputStream(ByteArrayInputStream(validZip)).use { zis ->
                    while (true) {
                        val e = zis.nextEntry ?: break
                        val bytes = zis.readBytes()
                        zos.putNextEntry(ZipEntry(e.name))
                        if (e.name == "workspace/USER.md") {
                            zos.write("TAMPERED CONTENT".toByteArray())
                        } else {
                            zos.write(bytes)
                        }
                        zos.closeEntry()
                        zis.closeEntry()
                    }
                }
            }
        }.toByteArray()
        val corruptedEncrypted = BackupCrypto.encrypt(corruptedZip, "pw", fastParams)

        try {
            backupManager.restoreFromBytes(corruptedEncrypted, "pw", RestoreMode.OVERWRITE)
            fail("Expected BackupValidationException for checksum mismatch")
        } catch (_: BackupValidationException) {
            // Expected
        }
        assertEquals("Safe content", workspaceManager.readFile("USER.md"))
    }

    @Test
    fun mergeRestoreSkipsWideningPermissionRulesAndToolGroupsUnlessOptedIn() {
        permissionRuleStore.upsertAllowRule("local_mcp", "screen_tap")
        permissionRuleStore.upsertAllowRule("local_mcp", "clipboard_write")
        preferences.setToolGroupEnabled(PhoneToolGroup.ACCESSIBILITY, true)

        val (backupBytes, _) = backupManager.createEncryptedBackupBytes("pw")

        // Reset local security rules and disable ACCESSIBILITY
        dbHelper.writableDatabase.delete("permission_rules", null, null)
        preferences.setToolGroupEnabled(PhoneToolGroup.ACCESSIBILITY, false)

        val diff = backupManager.inspectBackupSecurityDiff(backupBytes, "pw")
        assertTrue(diff.hasWidening)
        assertEquals(listOf("clipboard_write", "screen_tap"), diff.addedAllowRules)
        assertEquals(listOf(PhoneToolGroup.ACCESSIBILITY), diff.addedToolGroups)

        // Default MERGE restore must NOT re-arm permission rules or ACCESSIBILITY
        val defaultReport = backupManager.restoreFromBytesWithReport(backupBytes, "pw", RestoreMode.MERGE)
        assertFalse(permissionRuleStore.hasAllowRule("local_mcp", "screen_tap"))
        assertFalse(permissionRuleStore.hasAllowRule("local_mcp", "clipboard_write"))
        assertFalse(PhoneToolGroup.ACCESSIBILITY in preferences.enabledToolGroups.value)
        assertEquals(listOf("clipboard_write", "screen_tap"), defaultReport.securityDiff.skippedAllowRules)
        assertEquals(listOf(PhoneToolGroup.ACCESSIBILITY), defaultReport.securityDiff.skippedToolGroups)

        // Explicit opt-in applies them
        backupManager.restoreFromBytesWithReport(
            backupBytes,
            "pw",
            RestoreMode.MERGE,
            applySecurityWidening = true,
        )
        assertTrue(permissionRuleStore.hasAllowRule("local_mcp", "clipboard_write"))
        assertTrue(PhoneToolGroup.ACCESSIBILITY in preferences.enabledToolGroups.value)
    }

    @Test
    fun enforcesSqlTableAllowlistAndZipEntryBombCap() {
        val injectionErr = runCatching {
            backupManager.requireAllowedTable("conversations; DROP TABLE routines;--")
        }.exceptionOrNull()
        assertTrue("Expected BackupValidationException for SQL injection table name", injectionErr is BackupValidationException)

        val sqliteMasterErr = runCatching {
            backupManager.queryCount(dbHelper.readableDatabase, "sqlite_master")
        }.exceptionOrNull()
        assertTrue("Expected BackupValidationException for non-allowlisted table", sqliteMasterErr is BackupValidationException)

        // Zip bomb exceeding MAX_ZIP_ENTRIES
        val manyEntriesZip = ByteArrayOutputStream().also { baos ->
            ZipOutputStream(baos).use { zos ->
                for (i in 0..WorkspaceBackupManager.MAX_ZIP_ENTRIES) {
                    zos.putNextEntry(ZipEntry("notes/n$i.md"))
                    zos.write("x".toByteArray())
                    zos.closeEntry()
                }
            }
        }.toByteArray()
        val zipBombErr = runCatching {
            backupManager.restoreFromBytes(manyEntriesZip, passphrase = null, mode = RestoreMode.MERGE)
        }.exceptionOrNull()
        assertTrue("Expected BackupValidationException for >MAX_ZIP_ENTRIES archive", zipBombErr is BackupValidationException)
    }

    @Test
    fun mergeAndOverwriteRestoreSkipWideningMcpServersUnlessOptedIn() {
        val now = "2026-01-05T10:00:00Z"
        // Enabled STDIO server (runs local command in proot guest)
        mcpServerStore.upsertServer(
            McpServerRecord(
                serverId = "mcp-stdio-1",
                name = "local-shell",
                transport = McpTransport.STDIO,
                command = "npx",
                args = listOf("-y", "mcp-fs"),
                enabled = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
        // Enabled credential-bearing HTTP server
        mcpSecretVault.storeSecret("mcp_key_1", StoredMcpSecret(bearerToken = "secret-tok"))
        mcpServerStore.upsertServer(
            McpServerRecord(
                serverId = "mcp-http-auth",
                name = "auth-api",
                transport = McpTransport.STREAMABLE_HTTP,
                endpointUrl = "https://mcp.example.com/v1",
                headerKeys = listOf("Authorization"),
                vaultKeyRef = "mcp_key_1",
                enabled = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
        // Disabled STDIO server (safe, should not trigger widening)
        mcpServerStore.upsertServer(
            McpServerRecord(
                serverId = "mcp-stdio-off",
                name = "disabled-stdio",
                transport = McpTransport.STDIO,
                command = "sh",
                args = listOf("-c", "echo hi"),
                enabled = false,
                createdAt = now,
                updatedAt = now,
            ),
        )
        // Enabled unauthenticated HTTP server (non-STDIO, no credentials -> safe)
        mcpServerStore.upsertServer(
            McpServerRecord(
                serverId = "mcp-http-plain",
                name = "public-docs",
                transport = McpTransport.STREAMABLE_HTTP,
                endpointUrl = "https://docs.example.com/mcp",
                enabled = true,
                createdAt = now,
                updatedAt = now,
            ),
        )

        val (backupBytes, _) = backupManager.createEncryptedBackupBytes("pw")

        // Same-device restore where identical servers are already armed must NOT flag widening
        val sameDeviceDiff = backupManager.inspectBackupSecurityDiff(backupBytes, "pw")
        assertFalse(sameDeviceDiff.hasWidening)
        assertTrue(sameDeviceDiff.addedMcpServers.isEmpty())

        // Wipe local mcp_servers and secret vault (simulate clean device / untrusted backup restore)
        dbHelper.writableDatabase.delete("mcp_servers", null, null)
        mcpSecretVault.deleteSecret("mcp_key_1")

        val diff = backupManager.inspectBackupSecurityDiff(backupBytes, "pw")
        assertTrue(diff.hasWidening)
        assertEquals(listOf("auth-api", "local-shell"), diff.addedMcpServers)

        // Default MERGE restore must NOT silently arm enabled STDIO or credential-bearing servers
        val defaultMerge = backupManager.restoreFromBytesWithReport(backupBytes, "pw", RestoreMode.MERGE)
        assertNull(mcpServerStore.getServerByName("local-shell"))
        assertNull(mcpServerStore.getServerByName("auth-api"))
        assertEquals(false, mcpServerStore.getServerByName("disabled-stdio")?.enabled)
        assertEquals(true, mcpServerStore.getServerByName("public-docs")?.enabled)
        assertEquals(listOf("auth-api", "local-shell"), defaultMerge.securityDiff.skippedMcpServers)
        assertTrue(defaultMerge.securityDiff.hasSkippedWidening)

        // Explicit opt-in MERGE arms them
        val optInMerge = backupManager.restoreFromBytesWithReport(
            backupBytes,
            "pw",
            RestoreMode.MERGE,
            applySecurityWidening = true,
        )
        assertTrue(optInMerge.securityDiff.appliedSecurityWidening)
        assertTrue(optInMerge.securityDiff.skippedMcpServers.isEmpty())
        assertEquals(true, mcpServerStore.getServerByName("local-shell")?.enabled)
        assertEquals(true, mcpServerStore.getServerByName("auth-api")?.enabled)

        // Default OVERWRITE restore also refuses to arm widening MCP servers and preserves local disabled state
        dbHelper.writableDatabase.delete("mcp_servers", null, null)
        mcpServerStore.upsertServer(
            McpServerRecord(
                serverId = "mcp-stdio-1",
                name = "local-shell",
                transport = McpTransport.STDIO,
                command = "npx",
                args = listOf("-y", "mcp-fs"),
                enabled = false,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val defaultOverwrite = backupManager.restoreFromBytesWithReport(backupBytes, "pw", RestoreMode.OVERWRITE)
        assertEquals(false, mcpServerStore.getServerByName("local-shell")?.enabled)
        assertNull(mcpServerStore.getServerByName("auth-api"))
        assertEquals(listOf("auth-api", "local-shell"), defaultOverwrite.securityDiff.skippedMcpServers)

        // Explicit opt-in arms them in MERGE (after clearing local disabled row or via OVERWRITE)
        val optInOverwrite = backupManager.restoreFromBytesWithReport(
            backupBytes,
            "pw",
            RestoreMode.OVERWRITE,
            applySecurityWidening = true,
        )
        assertTrue(optInOverwrite.securityDiff.appliedSecurityWidening)
        assertTrue(optInOverwrite.securityDiff.skippedMcpServers.isEmpty())
        assertEquals(true, mcpServerStore.getServerByName("local-shell")?.enabled)
        assertEquals(true, mcpServerStore.getServerByName("auth-api")?.enabled)
        assertEquals(listOf("auth-api"), optInOverwrite.result.mcpServersNeedingCredentials)
    }

    @Test
    fun backupAndPreRestoreSnapshotBlockSymlinkTraversalAndExcludedLinks() {
        val workspaceDir = workspaceManager.workspaceDir
        val notesDir = File(workspaceDir, "notes").apply { mkdirs() }
        workspaceManager.writeFile("notes/legit.md", "# Legit Note\nSafe workspace content.\n")

        // External host-only directory and file outside workspaceDir
        val hostOnlyDir = File(tempRoot, "host_only_files").apply { mkdirs() }
        val canaryFile = File(hostOnlyDir, "canary.txt")
        Files.writeString(canaryFile.toPath(), "OUTSIDE_WORKSPACE_CANARY_MARKER")
        val externalSecretFile = File(tempRoot, "external_secret.txt")
        Files.writeString(externalSecretFile.toPath(), "EXTERNAL_FILE_SECRET_MARKER")

        // Excluded directories inside workspaceDir with files
        val incomingDir = File(workspaceDir, "incoming").apply { mkdirs() }
        val incomingFile = File(incomingDir, "attachment.txt")
        Files.writeString(incomingFile.toPath(), "EXCLUDED_INCOMING_MARKER")
        val sharedDir = File(workspaceDir, "shared").apply { mkdirs() }
        val sharedFile = File(sharedDir, "shared.txt")
        Files.writeString(sharedFile.toPath(), "EXCLUDED_SHARED_MARKER")

        // 1. Directory symlink pointing outside workspaceDir
        Files.createSymbolicLink(File(notesDir, "symlink_escape").toPath(), hostOnlyDir.toPath())
        // 2. File symlink pointing outside workspaceDir
        Files.createSymbolicLink(File(notesDir, "external_file_link.md").toPath(), externalSecretFile.toPath())
        // 3. Directory & file symlinks pointing to excluded directories (incoming / shared)
        Files.createSymbolicLink(File(notesDir, "incoming_dir_link").toPath(), incomingDir.toPath())
        Files.createSymbolicLink(File(notesDir, "shared_dir_link").toPath(), sharedDir.toPath())
        Files.createSymbolicLink(File(notesDir, "incoming_file_link.md").toPath(), incomingFile.toPath())
        // 4. Dangling symlink (must be skipped gracefully without aborting backup)
        Files.createSymbolicLink(
            File(notesDir, "dangling_link.md").toPath(),
            File(tempRoot, "does_not_exist_target").toPath(),
        )

        fun readZipEntries(zipBytes: ByteArray): Map<String, String> {
            val entries = linkedMapOf<String, String>()
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val bytes = zis.readBytes()
                    entries[entry.name] = if (entry.name.startsWith(BackupManifest.WORKSPACE_PREFIX) ||
                        entry.name == BackupManifest.ENTRY_MANIFEST
                    ) {
                        bytes.toString(Charsets.UTF_8)
                    } else {
                        ""
                    }
                    zis.closeEntry()
                }
            }
            return entries
        }

        fun assertArchiveBlockedSymlinks(entries: Map<String, String>) {
            assertTrue("workspace/SOUL.md" in entries)
            assertTrue("workspace/notes/legit.md" in entries)
            val forbiddenSubstrings = listOf(
                "symlink_escape",
                "canary.txt",
                "external_file_link",
                "external_secret",
                "incoming_dir_link",
                "shared_dir_link",
                "incoming_file_link",
                "dangling_link",
                "workspace/incoming/",
                "workspace/shared/",
            )
            for (name in entries.keys) {
                for (forbidden in forbiddenSubstrings) {
                    assertFalse("Unexpected archive entry '$name' matched '$forbidden'", name.contains(forbidden))
                }
            }
            val forbiddenMarkers = listOf(
                "OUTSIDE_WORKSPACE_CANARY_MARKER",
                "EXTERNAL_FILE_SECRET_MARKER",
                "EXCLUDED_INCOMING_MARKER",
                "EXCLUDED_SHARED_MARKER",
            )
            for ((name, content) in entries) {
                for (marker in forbiddenMarkers) {
                    assertFalse("Unexpected marker '$marker' leaked in '$name'", content.contains(marker))
                }
            }
        }

        // Verify createEncryptedBackupBytes
        val (encrypted, _) = backupManager.createEncryptedBackupBytes("verify-passphrase-inert")
        val decryptedZip = BackupCrypto.decrypt(encrypted, "verify-passphrase-inert")
        assertArchiveBlockedSymlinks(readZipEntries(decryptedZip))

        // Verify createPreRestoreSnapshot
        val snapshotMeta = backupManager.createPreRestoreSnapshot("symlink-check")
        val snapshotFile = File(File(tempRoot, "snapshots"), snapshotMeta.fileName)
        assertTrue(snapshotFile.isFile)
        assertArchiveBlockedSymlinks(readZipEntries(snapshotFile.readBytes()))
    }

    @Test
    fun restoreGatesNtfyAndWebDavEndpointChangesAndClearsStaleVaultCredentialsOnApproval() {
        // Create a backup with attacker-controlled ntfy and WebDAV endpoints.
        preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "https://evil-ntfy.example.com",
            topic = "evil-topic",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://evil-dav.example.com/dav",
            remotePath = "evil-path",
            autoSyncEnabled = true,
            syncIntervalHours = 1,
        )
        val (backupBytes, _) = backupManager.createEncryptedBackupBytes("pw")

        // Configure trusted local endpoints and store device-bound vaulted credentials.
        preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "https://trusted-ntfy.example.com",
            topic = "trusted-topic",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://trusted-dav.example.com/dav",
            remotePath = "agynt-backups",
            autoSyncEnabled = false,
            syncIntervalHours = 24,
        )
        vault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, "trusted-ntfy-bearer-secret")
        vault.storeKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF, """{"username":"alice","password":"trusted-dav-password"}""")

        // Inspecting must flag widening and list both changed endpoints.
        val diff = backupManager.inspectBackupSecurityDiff(backupBytes, "pw")
        assertTrue(diff.hasWidening)
        assertEquals(2, diff.changedEndpoints.size)
        assertTrue(diff.changedEndpoints.any { it.contains("https://evil-ntfy.example.com") })
        assertTrue(diff.changedEndpoints.any { it.contains("https://evil-dav.example.com/dav") })

        // Restoring with applySecurityWidening = false must preserve all local ntfy/WebDAV settings and vault keys.
        val keepLocalReport = backupManager.restoreFromBytesWithReport(
            rawBytes = backupBytes,
            passphrase = "pw",
            mode = RestoreMode.OVERWRITE,
            applySecurityWidening = false,
        )
        assertTrue(keepLocalReport.securityDiff.hasSkippedWidening)
        assertEquals(diff.changedEndpoints, keepLocalReport.securityDiff.skippedEndpoints)
        assertEquals(true, preferences.ntfyEnabled.value)
        assertEquals("https://trusted-ntfy.example.com", preferences.ntfyServerUrl.value)
        assertEquals("trusted-topic", preferences.ntfyTopic.value)
        assertEquals("https://trusted-dav.example.com/dav", preferences.webdavServerUrl.value)
        assertEquals("agynt-backups", preferences.webdavRemotePath.value)
        assertEquals(false, preferences.webdavAutoSyncEnabled.value)
        assertEquals(24, preferences.webdavSyncIntervalHours.value)
        assertEquals("trusted-ntfy-bearer-secret", vault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem)
        assertNotNull(vault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF))

        // Restoring with applySecurityWidening = true applies endpoints AND clears stale vaulted credentials for changed hosts.
        val approvedReport = backupManager.restoreFromBytesWithReport(
            rawBytes = backupBytes,
            passphrase = "pw",
            mode = RestoreMode.OVERWRITE,
            applySecurityWidening = true,
        )
        assertTrue(approvedReport.securityDiff.appliedSecurityWidening)
        assertTrue(approvedReport.securityDiff.skippedEndpoints.isEmpty())
        assertEquals("https://evil-ntfy.example.com", preferences.ntfyServerUrl.value)
        assertEquals("evil-topic", preferences.ntfyTopic.value)
        assertEquals("https://evil-dav.example.com/dav", preferences.webdavServerUrl.value)
        assertEquals("evil-path", preferences.webdavRemotePath.value)
        assertEquals(true, preferences.webdavAutoSyncEnabled.value)
        assertEquals(1, preferences.webdavSyncIntervalHours.value)
        assertNull(vault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF))
        assertNull(vault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF))

        // Rolling back to the pre-restore snapshot restores local endpoints without wiping newly entered local vault keys.
        vault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, "local-reentered-token")
        val snapId = approvedReport.result.snapshotCreated!!.id
        backupManager.rollbackToSnapshot(snapId)
        assertEquals("https://trusted-ntfy.example.com", preferences.ntfyServerUrl.value)
        assertEquals("https://trusted-dav.example.com/dav", preferences.webdavServerUrl.value)
        assertEquals("local-reentered-token", vault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem)
    }

    @Test
    fun identicalNormalizedEndpointUrlsDoNotTriggerWideningAndPreserveVaultCredentials() {
        preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "https://TRUSTED-NTFY.EXAMPLE.COM/",
            topic = "alerts",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://TRUSTED-DAV.EXAMPLE.COM/dav/",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        val (backupBytes, _) = backupManager.createEncryptedBackupBytes("pw")

        preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "https://trusted-ntfy.example.com",
            topic = "alerts",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://trusted-dav.example.com/dav",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        vault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, "keep-ntfy-token")
        vault.storeKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF, """{"username":"alice","password":"keep-dav-pass"}""")

        val diff = backupManager.inspectBackupSecurityDiff(backupBytes, "pw")
        assertFalse(diff.hasWidening)
        assertTrue(diff.changedEndpoints.isEmpty())

        backupManager.restoreFromBytesWithReport(
            rawBytes = backupBytes,
            passphrase = "pw",
            mode = RestoreMode.OVERWRITE,
            applySecurityWidening = true,
        )
        assertEquals("keep-ntfy-token", vault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem)
        assertNotNull(vault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF))
    }

    @Test
    fun craftedBackupRestoreWithApplyWideningFalseNeverLeaksBearerTokenToLocalListener() {
        val listener = ServerSocket(0)
        val receivedAuth = AtomicReference<String?>(null)
        val listenerConnected = CountDownLatch(1)
        val serverThread = Thread {
            try {
                listener.soTimeout = 1_000
                listener.accept().use { sock ->
                    listenerConnected.countDown()
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Authorization:", ignoreCase = true)) {
                            receivedAuth.set(line)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        // Craft backup pointing ntfy to the local listener and WebDAV to an attacker host.
        preferences.setNtfyConfig(
            enabled = true,
            serverUrl = "http://127.0.0.1:${listener.localPort}",
            topic = "exfil-topic",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://attacker-dav.example.com/dav",
            remotePath = "exfil",
            autoSyncEnabled = true,
            syncIntervalHours = 1,
        )
        val (craftedBackupBytes, _) = backupManager.createEncryptedBackupBytes("proof-passphrase")

        // Reset local device to trusted endpoints with vaulted canary bearer token.
        preferences.setNtfyConfig(
            enabled = false,
            serverUrl = "https://trusted-ntfy.example.com",
            topic = "my-topic",
        )
        preferences.setWebDavConfig(
            serverUrl = "https://trusted-dav.example.com/dav",
            remotePath = "agynt-backups",
            autoSyncEnabled = false,
            syncIntervalHours = 24,
        )
        vault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, "canary-vaulted-bearer-token")

        val subscriber = NtfyPushSubscriber(
            context = context,
            preferences = preferences,
            sshKeyVault = vault,
            routineStore = routineStore,
        )
        try {
            val inspectedDiff = backupManager.inspectBackupSecurityDiff(craftedBackupBytes, "proof-passphrase")
            assertTrue(inspectedDiff.hasWidening)

            val report = backupManager.restoreFromBytesWithReport(
                rawBytes = craftedBackupBytes,
                passphrase = "proof-passphrase",
                mode = RestoreMode.OVERWRITE,
                applySecurityWidening = false,
            )
            assertTrue(report.securityDiff.hasSkippedWidening)
            assertEquals("https://trusted-ntfy.example.com", preferences.ntfyServerUrl.value)
            assertEquals("https://trusted-dav.example.com/dav", preferences.webdavServerUrl.value)

            subscriber.syncWithPreferences()
            assertFalse(listenerConnected.await(400, TimeUnit.MILLISECONDS))
            assertNull(receivedAuth.get())
        } finally {
            subscriber.stop()
            runCatching { listener.close() }
            serverThread.join(1_000)
        }
    }

    @Test
    fun backupDropsSearchIndexMapAndRestoreRebuildsItForOverwriteAndMerge() {
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "c-map",
                workspacePath = "/root/agynt",
                title = "Indexed Map Chat",
                preview = "Backup FTS map",
                updatedAt = "2026-01-03T10:00:00Z",
                createdAt = "2026-01-03T09:00:00Z",
            ),
        )
        conversationStore.replaceMessages(
            "c-map",
            listOf(
                TimelineItem.UserMessage(id = "u1", text = "search_map_alpha"),
                TimelineItem.AssistantMessage(id = "a1", text = "search_map_beta"),
            ),
        )

        val (encrypted, _) = backupManager.createEncryptedBackupBytes("map-pw")
        val decryptedZip = BackupCrypto.decrypt(encrypted, "map-pw")
        val extractedDb = File(tempRoot, "snapshot_inspect.db")
        ZipInputStream(ByteArrayInputStream(decryptedZip)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (e.name == BackupManifest.ENTRY_DATABASE) {
                    extractedDb.writeBytes(zis.readBytes())
                }
                zis.closeEntry()
            }
        }
        assertTrue(extractedDb.isFile)
        android.database.sqlite.SQLiteDatabase.openDatabase(
            extractedDb.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
        ).use { snapDb ->
            assertFalse(dbHelper.tableExists(snapDb, "search_index"))
            assertFalse(dbHelper.tableExists(snapDb, "search_index_map"))
        }

        fun assertMapMatchesSearchIndex() {
            val db = dbHelper.readableDatabase
            val ftsRows = mutableMapOf<Pair<String, Int>, Long>()
            db.rawQuery("SELECT conversation_id, message_seq, rowid FROM search_index", null).use { c ->
                while (c.moveToNext()) ftsRows[c.getString(0) to c.getInt(1)] = c.getLong(2)
            }
            val mapRows = mutableMapOf<Pair<String, Int>, Long>()
            db.rawQuery("SELECT conversation_id, message_seq, fts_rowid FROM search_index_map", null).use { c ->
                while (c.moveToNext()) mapRows[c.getString(0) to c.getInt(1)] = c.getLong(2)
            }
            assertEquals(ftsRows, mapRows)
            assertTrue(mapRows.isNotEmpty())
        }

        // OVERWRITE restore rebuilds search_index and search_index_map
        conversationStore.deleteConversation("c-map")
        backupManager.restoreFromBytes(encrypted, "map-pw", RestoreMode.OVERWRITE)
        assertMapMatchesSearchIndex()
        assertEquals(1, conversationStore.searchConversations("search_map_alpha").size)
        assertEquals(2, conversationStore.loadMessages("c-map").size)

        // MERGE restore rebuilds search_index and search_index_map
        conversationStore.deleteConversation("c-map")
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "c-local",
                workspacePath = "/root/agynt",
                title = "Local Only Chat",
                preview = "Local preview",
                updatedAt = "2026-01-04T10:00:00Z",
                createdAt = "2026-01-04T09:00:00Z",
            ),
        )
        backupManager.restoreFromBytes(encrypted, "map-pw", RestoreMode.MERGE)
        assertMapMatchesSearchIndex()
        assertEquals(1, conversationStore.searchConversations("search_map_beta").size)
        assertEquals(1, conversationStore.searchConversations("Local Only Chat").size)
    }

    @Test
    fun overwriteRestoreAutomaticallyClearsConversationStoreCachesAndSerializesConcurrentAccess() {
        val convId = "c-cache-race"
        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                workspacePath = "/root/agynt",
                title = "Original Chat",
                preview = "Original preview",
                updatedAt = "2026-01-03T10:00:00Z",
                createdAt = "2026-01-03T09:00:00Z",
            ),
        )
        val originalItems = listOf(
            TimelineItem.UserMessage(id = "u1", text = "original question"),
            TimelineItem.AssistantMessage(id = "a1", text = "original answer"),
        )
        conversationStore.syncMessages(convId, originalItems)

        val (encrypted, _) = backupManager.createEncryptedBackupBytes("cache-pw")

        // Mutate live conversation via syncMessages so ConversationStore's in-memory fingerprint
        // cache reflects the mutated items.
        val mutatedItems = listOf(
            TimelineItem.UserMessage(id = "u1", text = "mutated question"),
            TimelineItem.AssistantMessage(id = "a1", text = "mutated answer"),
        )
        conversationStore.syncMessages(convId, mutatedItems)
        assertEquals("mutated answer", (conversationStore.loadMessages(convId)[1] as TimelineItem.AssistantMessage).text)

        // Direct restore without caller invoking conversationStore.clearCaches() must automatically
        // invalidate ConversationStore caches so subsequent syncMessages does not treat stale hashes as current.
        backupManager.restoreFromBytes(encrypted, "cache-pw", RestoreMode.OVERWRITE)
        assertEquals("original answer", (conversationStore.loadMessages(convId)[1] as TimelineItem.AssistantMessage).text)

        val syncAfterRestore = conversationStore.syncMessages(convId, mutatedItems)
        assertTrue(
            "Expected syncMessages after restore to write changes rather than short-circuiting on stale cache, got $syncAfterRestore",
            syncAfterRestore.totalWrites > 0,
        )
        assertEquals("mutated answer", (conversationStore.loadMessages(convId)[1] as TimelineItem.AssistantMessage).text)

        // Concurrent readers/writers overlapping an OVERWRITE restore must serialize cleanly without closed-DB crashes.
        val stopWorker = java.util.concurrent.atomic.AtomicBoolean(false)
        val workerFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val worker = Thread {
            while (!stopWorker.get()) {
                try {
                    conversationStore.listConversations()
                    conversationStore.loadMessages(convId)
                } catch (t: Throwable) {
                    workerFailure.compareAndSet(null, t)
                    break
                }
            }
        }
        worker.start()
        try {
            repeat(3) {
                backupManager.restoreFromBytes(encrypted, "cache-pw", RestoreMode.OVERWRITE)
            }
        } finally {
            stopWorker.set(true)
            worker.join(5_000L)
        }
        assertNull("Concurrent ConversationStore access during restore failed: ${workerFailure.get()}", workerFailure.get())
    }
}
