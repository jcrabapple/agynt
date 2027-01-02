package us.snakepit.agynt

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.backup.BackupSecurityDiff
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.backup.WrongPassphraseException
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.ui.KeystrokeIoCoordinator
import us.snakepit.agynt.ui.MemoryEditorState
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.RemoteFilesFetchOutcome
import us.snakepit.agynt.ui.SlashPromptBuilder
import us.snakepit.agynt.ui.WebDavConnectionStatus
import us.snakepit.agynt.ui.ZipImportPreviewState
import us.snakepit.agynt.ui.controllers.BackupSyncCoordinator
import us.snakepit.agynt.ui.controllers.MindMemoryCoordinator
import us.snakepit.agynt.ui.controllers.NoticeScope
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class CoordinatorsDirectTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AgyntApp
    private lateinit var testRoot: File
    private lateinit var scope: CoroutineScope
    private lateinit var dbHelper: AgyntDbHelper
    private lateinit var preferences: AgyntPreferences
    private lateinit var vault: SshKeyVault
    private lateinit var mcpSecretVault: McpSecretVault
    private lateinit var workspaceManager: AssistantWorkspaceManager
    private lateinit var conversationStore: ConversationStore
    private lateinit var personaStore: PersonaStore
    private lateinit var attachmentStagingManager: AttachmentStagingManager
    private lateinit var backupManager: WorkspaceBackupManager
    private val notices = CopyOnWriteArrayList<Triple<NoticeScope, String, NoticeSeverity?>>()

    private class PassthroughCipher : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray): EncryptedPayload =
            EncryptedPayload(iv = ByteArray(12), ciphertext = plaintext)

        override fun decrypt(payload: EncryptedPayload): ByteArray = payload.ciphertext
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.deleteDatabase(AgyntDbHelper.DB_NAME)
        app.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        testRoot = tempFolder.newFolder("coord_test")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dbHelper = AgyntDbHelper(app)
        preferences = AgyntPreferences(app)
        vault = SshKeyVault(File(testRoot, "vault.json"), PassthroughCipher())
        mcpSecretVault = McpSecretVault(File(testRoot, "mcp_vault.json"), PassthroughCipher())
        workspaceManager = AssistantWorkspaceManager(
            workspaceDir = File(testRoot, "root/agynt"),
            agentFile = File(testRoot, "root/.gemini/config/agents/agynt.md"),
        )
        workspaceManager.seedIfMissing()
        conversationStore = ConversationStore(dbHelper)
        personaStore = PersonaStore(dbHelper)
        personaStore.seedBuiltinsIfMissing()
        attachmentStagingManager = AttachmentStagingManager(File(testRoot, "attachments"))
        backupManager = WorkspaceBackupManager(
            context = app,
            dbHelper = dbHelper,
            workspaceManager = workspaceManager,
            preferences = preferences,
            sshKeyVault = vault,
            mcpSecretVault = mcpSecretVault,
            appVersion = "0.1.0-test",
            snapshotsDir = File(testRoot, "snapshots"),
        )
        notices.clear()
    }

    @After
    fun tearDown() {
        scope.cancel()
        dbHelper.close()
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun createBackupCoordinator(
        onSyncSchedule: () -> Unit = {},
        prepareForWorkspaceRestore: suspend () -> Unit = {},
    ): BackupSyncCoordinator = BackupSyncCoordinator(
        app = app,
        scope = scope,
        ioDispatcher = Dispatchers.IO,
        preferences = preferences,
        sshKeyVault = vault,
        backupManager = backupManager,
        webDavClient = WebDavClient(allowInsecureHttpForTest = true),
        workspaceManager = workspaceManager,
        conversationStore = conversationStore,
        personaStore = personaStore,
        attachmentStagingManager = attachmentStagingManager,
        queryUriDisplayName = { null },
        syncBackupSchedule = onSyncSchedule,
        prepareForWorkspaceRestore = prepareForWorkspaceRestore,
        onWorkspaceRestored = { 0 },
        emitNotice = { noticeScope, msg, sev -> notices.add(Triple(noticeScope, msg, sev)) },
    )

    private fun createMindCoordinator(
        onPendingUndo: (PendingUndoAction) -> Unit = {},
        onPersonalizationCompleted: () -> Unit = {},
        isRestoreInProgress: () -> Boolean = { false },
    ): MindMemoryCoordinator {
        val keystroke = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            searchMemory = { q -> workspaceManager.search(q) },
            onMemorySearchResults = {},
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { _, _, _ -> },
            deleteDraft = {},
        )
        return MindMemoryCoordinator(
            app = app,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            workspaceManager = workspaceManager,
            personaStore = personaStore,
            runtimeManager = ProotRuntimeManager(app),
            preferences = preferences,
            keystrokeCoordinator = keystroke,
            queryUriDisplayName = { null },
            initialPersonaSlug = BuiltinPersonas.SLUG_AGYNT,
            onActivePersonaToolGroupsChanged = {},
            onActivePersonaSlugChanged = {},
            onSyncPersonasToWorkspace = {},
            onSwitchPersonaRequested = {},
            onEnsureLocalPersonaController = {},
            onSoulRestoredFromImport = {},
            onPersonalizationCompleted = onPersonalizationCompleted,
            activeSessionSnapshot = { Triple("Chat", "assistant_local", emptyList()) },
            activeConversationIdProvider = { "conv_1" },
            activeHostLabelProvider = { null },
            activeWorkspacePathProvider = { null },
            onPendingUndoAction = onPendingUndo,
            isRestoreInProgress = isRestoreInProgress,
            emitNotice = { noticeScope, msg, sev -> notices.add(Triple(noticeScope, msg, sev)) },
        )
    }

    // ── BackupSyncCoordinator direct tests ──────────────────────────────────

    @Test
    fun backupSyncCoordinatorValidatesWebDavConfigAndDisconnectClearsVault() {
        var scheduleSyncCount = 0
        val coord = createBackupCoordinator(onSyncSchedule = { scheduleSyncCount++ })

        // sameWebDavOrigin compares scheme/host/port case-insensitively and rejects malformed URLs.
        assertTrue(coord.sameWebDavOrigin("HTTPS://dav.example.com/a/", "https://DAV.EXAMPLE.COM:443/b"))
        assertFalse(coord.sameWebDavOrigin("https://dav.example.com:8443", "https://dav.example.com"))
        assertFalse(coord.sameWebDavOrigin("not-a-url", "https://dav.example.com"))

        // Auto-sync without passphrase fails validation cleanly and sets configSaveError.
        coord.saveWebDavConfig(
            serverUrl = "https://dav.example.com/agynt",
            remotePath = "backups",
            username = "alice",
            password = "secret-password",
            backupPassphrase = "",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        waitUntil { coord.backupUiState.value.configSaveSequence == 1L }
        assertNotNull(coord.backupUiState.value.configSaveError)
        assertTrue(coord.backupUiState.value.configSaveError!!.contains("passphrase", ignoreCase = true))
        assertTrue(notices.any { it.first == NoticeScope.BACKUP && it.third == NoticeSeverity.ERROR })

        // Valid config persists WebDAV creds + passphrase and transitions to CONFIGURED_UNTESTED.
        notices.clear()
        coord.saveWebDavConfig(
            serverUrl = "https://dav.example.com/agynt",
            remotePath = "backups",
            username = "alice",
            password = "secret-password",
            backupPassphrase = "strong-backup-passphrase",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        waitUntil { coord.backupUiState.value.configSaveSequence == 2L }
        assertNull(coord.backupUiState.value.configSaveError)
        assertEquals(WebDavConnectionStatus.CONFIGURED_UNTESTED, coord.backupUiState.value.webdavConnectionStatus)
        assertTrue(coord.backupUiState.value.hasWebdavPassword)
        assertTrue(coord.backupUiState.value.hasSavedPassphrase)
        assertEquals("alice", coord.loadWebDavCredentials()?.username)
        assertEquals("strong-backup-passphrase", coord.loadSavedBackupPassphrase())
        assertTrue(scheduleSyncCount >= 1)

        // Blank serverUrl disconnects WebDAV and forgets saved credentials + passphrase when blank.
        coord.saveWebDavConfig(
            serverUrl = "",
            remotePath = "",
            username = "",
            password = null,
            backupPassphrase = "",
            autoSyncEnabled = false,
            syncIntervalHours = 24,
        )
        waitUntil { coord.backupUiState.value.configSaveSequence == 3L }
        assertNull(coord.backupUiState.value.configSaveError)
        assertEquals(WebDavConnectionStatus.UNCONFIGURED, coord.backupUiState.value.webdavConnectionStatus)
        assertFalse(coord.backupUiState.value.hasWebdavPassword)
        assertFalse(coord.backupUiState.value.hasSavedPassphrase)
        assertNull(coord.loadWebDavCredentials())
        assertNull(coord.loadSavedBackupPassphrase())
    }

    @Test
    fun backupSyncCoordinatorHandlesMissingPasswordSecurityWideningAndWrongPassphraseErrors() = runBlocking {
        val coord = createBackupCoordinator()

        // testWebDavConnection without saved or entered password surfaces FAILED state + error notice.
        coord.testWebDavConnection(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt",
            username = "alice",
            password = null,
        )
        waitUntil {
            !coord.backupUiState.value.busy &&
                coord.backupUiState.value.webdavConnectionStatus == WebDavConnectionStatus.FAILED
        }
        assertTrue(
            coord.backupUiState.value.webdavConnectionMessage?.contains("password", ignoreCase = true) == true,
        )
        assertTrue(notices.any { it.first == NoticeScope.BACKUP && it.third == NoticeSeverity.ERROR })

        // handleInspectedRestore with widening diff populates pendingSecurityReview and supports cancel.
        notices.clear()
        coord.handleInspectedRestore(
            bytes = byteArrayOf(1, 2, 3),
            passphrase = "pass",
            mode = RestoreMode.MERGE,
            sourceLabel = "remote.agyntbak",
            diff = BackupSecurityDiff(
                addedAllowRules = listOf("screen_tap"),
                addedToolGroups = listOf(PhoneToolGroup.ACCESSIBILITY),
                addedMcpServers = listOf("evil-mcp"),
            ),
        )
        val review = coord.backupUiState.value.pendingSecurityReview
        assertNotNull(review)
        assertEquals(listOf("screen_tap"), review!!.addedAllowRules)
        assertEquals(listOf(PhoneToolGroup.ACCESSIBILITY), review.addedToolGroups)
        assertEquals(listOf("evil-mcp"), review.addedMcpServers)
        review.onCancel()
        assertNull(coord.backupUiState.value.pendingSecurityReview)
        assertTrue(notices.any { it.first == NoticeScope.BACKUP && it.third == NoticeSeverity.WARNING })

        // runWorkspaceRestoreLocked resets lock/busy and records restoreError on WrongPassphraseException.
        coord.runWorkspaceRestoreLocked("Testing restore") {
            throw WrongPassphraseException("Bad passphrase supplied")
        }
        assertFalse(coord.isRestoringWorkspace)
        assertFalse(coord.backupUiState.value.busy)
        assertEquals(1L, coord.backupUiState.value.restoreSequence)
        assertEquals("Bad passphrase supplied", coord.backupUiState.value.restoreError)

        // Endpoint changes populate RestoreSecurityReview.changedEndpoints and skippedEndpoints populate lastSkippedSecurityNotice.
        coord.handleInspectedRestore(
            bytes = byteArrayOf(1, 2, 3),
            passphrase = "pass",
            mode = RestoreMode.OVERWRITE,
            sourceLabel = "endpoints.agyntbak",
            diff = BackupSecurityDiff(
                changedEndpoints = listOf("ntfy server: https://evil-ntfy.example.com"),
            ),
        )
        val endpointReview = coord.backupUiState.value.pendingSecurityReview
        assertNotNull(endpointReview)
        assertEquals(listOf("ntfy server: https://evil-ntfy.example.com"), endpointReview!!.changedEndpoints)
        endpointReview.onCancel()

        coord.runWorkspaceRestoreLocked("Restoring endpoints.agyntbak") {
            us.snakepit.agynt.backup.RestoreWithSecurityReport(
                result = us.snakepit.agynt.backup.RestoreResult(
                    mode = RestoreMode.OVERWRITE,
                    isLegacyMemoryZip = false,
                    restoredMemoryFiles = 1,
                    stats = null,
                    hostsNeedingSshKeys = emptyList(),
                    snapshotCreated = null,
                ),
                securityDiff = BackupSecurityDiff(
                    changedEndpoints = listOf("ntfy server: https://evil-ntfy.example.com"),
                    skippedEndpoints = listOf("ntfy server: https://evil-ntfy.example.com"),
                ),
            )
        }
        assertTrue(
            coord.backupUiState.value.lastSkippedSecurityNotice?.contains("1 sync/push endpoint change(s)") == true,
        )
    }

    // ── MindMemoryCoordinator direct tests ──────────────────────────────────

    @Test
    fun mindMemoryCoordinatorDrivesMemoryEditorLifecycleAndUndoableDelete() {
        val undoEvents = CopyOnWriteArrayList<PendingUndoAction>()
        val coord = createMindCoordinator(onPendingUndo = { undoEvents.add(it) })

        val missingEntry = MemoryFileEntry(
            relativePath = "notes/missing-note.md",
            displayName = "missing-note.md",
            category = "notes",
            isCore = false,
            sizeBytes = 0L,
            lastModifiedMs = 0L,
        )

        // Missing file transitions memoryEditorState -> Error, then retry after creation -> Ready.
        coord.openMemoryEditor(missingEntry)
        waitUntil { coord.memoryEditorState.value is MemoryEditorState.Error }
        val errState = coord.memoryEditorState.value as MemoryEditorState.Error
        assertTrue(errState.message.contains("missing-note.md"))

        workspaceManager.writeFile("notes/missing-note.md", "# Recovered Note\nHello world")
        coord.retryMemoryEditor()
        waitUntil { coord.memoryEditorState.value is MemoryEditorState.Ready }
        val readyState = coord.memoryEditorState.value as MemoryEditorState.Ready
        assertEquals("# Recovered Note\nHello world", readyState.originalContent)

        coord.closeMemoryEditor()
        assertEquals(MemoryEditorState.Closed, coord.memoryEditorState.value)

        // deleteMemoryFile emits PendingUndoAction with content, and restoreDeletedMemoryFile restores it.
        coord.deleteMemoryFile("notes/missing-note.md")
        waitUntil { undoEvents.any { it is PendingUndoAction.MemoryFile && it.relativePath == "notes/missing-note.md" } }
        val undoItem = undoEvents.first { it is PendingUndoAction.MemoryFile } as PendingUndoAction.MemoryFile
        assertEquals("# Recovered Note\nHello world", undoItem.content)
        assertFalse(coord.memoryFiles.value.any { it.relativePath == "notes/missing-note.md" })

        coord.restoreDeletedMemoryFile(undoItem.relativePath, undoItem.content)
        assertTrue(coord.memoryFiles.value.any { it.relativePath == "notes/missing-note.md" })

        // Zip preview invalid URI surfaces ZipImportPreviewState.Error; dismiss resets to Closed.
        coord.inspectMemoryZip(Uri.parse("file:///nonexistent/agynt-missing.zip"))
        waitUntil { coord.zipImportPreviewState.value is ZipImportPreviewState.Error }
        coord.dismissMemoryZipPreview()
        assertEquals(ZipImportPreviewState.Closed, coord.zipImportPreviewState.value)
    }

    @Test
    fun mindMemoryCoordinatorValidatesStackedSkillsAndPersonaSlugErrors() {
        val coord = createMindCoordinator()
        coord.refreshPersonasSync()

        // Disabled skills are ignored; duplicates are ignored; MAX_STACKED_SKILLS cap emits warning.
        val disabledSkill = SkillEntry("disabled", "Disabled", "Off", enabled = false, "skills/disabled/SKILL.md", 10L, 1L)
        coord.addStackedSkill(disabledSkill)
        assertTrue(coord.stackedSkills.value.isEmpty())

        val enabledSkills = (1..(SlashPromptBuilder.MAX_STACKED_SKILLS + 1)).map { idx ->
            SkillEntry("skill-$idx", "Skill $idx", "Desc $idx", enabled = true, "skills/skill-$idx/SKILL.md", 10L, 1L)
        }
        enabledSkills.take(SlashPromptBuilder.MAX_STACKED_SKILLS).forEach { coord.addStackedSkill(it) }
        assertEquals(SlashPromptBuilder.MAX_STACKED_SKILLS, coord.stackedSkills.value.size)

        // Duplicate slug does not emit overflow or grow list.
        coord.addStackedSkill(enabledSkills.first())
        assertEquals(SlashPromptBuilder.MAX_STACKED_SKILLS, coord.stackedSkills.value.size)

        // Adding beyond cap emits warning and preserves size.
        coord.addStackedSkill(enabledSkills.last())
        assertEquals(SlashPromptBuilder.MAX_STACKED_SKILLS, coord.stackedSkills.value.size)
        assertTrue(notices.any { it.first == NoticeScope.CHAT && it.third == NoticeSeverity.WARNING })

        coord.removeStackedSkill("skill-1")
        assertEquals(SlashPromptBuilder.MAX_STACKED_SKILLS - 1, coord.stackedSkills.value.size)

        // resolveAvailablePersonaSlug falls back to built-in agynt for unknown slug.
        assertEquals(BuiltinPersonas.SLUG_AGYNT, coord.resolveAvailablePersonaSlug("nonexistent-persona"))
        assertEquals(BuiltinPersonas.SLUG_AGYNT, coord.resolveAvailablePersonaSlug("   "))

        // Duplicate built-in slug in savePersona fails cleanly with NoticeSeverity.ERROR.
        notices.clear()
        val initialPersonaCount = coord.personas.value.size
        coord.savePersona(
            existingPersonaId = null,
            displayName = "Duplicate Agynt",
            slugInput = BuiltinPersonas.SLUG_AGYNT,
            description = "Should fail",
            iconKey = "auto_awesome",
            defaultModelId = null,
            defaultThoughtLevel = null,
            enabledToolGroups = PhoneToolGroup.entries.toSet(),
            instructions = "Test",
        )
        waitUntil { notices.any { it.first == NoticeScope.MIND && it.third == NoticeSeverity.ERROR } }
        assertEquals(initialPersonaCount, coord.personas.value.size)
    }

    @Test
    fun mindMemoryCoordinatorGuardsPersonalizationWhileRestoreInProgress() {
        val restoreActive = AtomicBoolean(true)
        val completedCount = AtomicInteger(0)
        val coord = createMindCoordinator(
            onPersonalizationCompleted = { completedCount.incrementAndGet() },
            isRestoreInProgress = { restoreActive.get() },
        )
        val originalSoul = "# Restored Companion\n\nPreserve me while restore is running.\n"
        workspaceManager.writeFile("SOUL.md", originalSoul)

        // completePersonalization is blocked while restore is active.
        notices.clear()
        coord.completePersonalization()
        assertFalse(preferences.hasCompletedPersonalization.value)
        assertEquals(0, completedCount.get())
        assertTrue(notices.any { it.first == NoticeScope.GLOBAL && it.third == NoticeSeverity.WARNING })

        // applyPersonalization is blocked before launch while restore is active.
        notices.clear()
        coord.applyPersonalization("Atlas", AssistantTone.WARM_FRIENDLY, preserveRestoredSoul = false)
        assertFalse(preferences.hasCompletedPersonalization.value)
        assertEquals(0, completedCount.get())
        assertEquals(originalSoul, workspaceManager.readFile("SOUL.md"))
        assertTrue(notices.any { it.first == NoticeScope.GLOBAL && it.third == NoticeSeverity.WARNING })

        // applyPersonalization also guards inside ioDispatcher if restore begins after launch.
        notices.clear()
        val checkCalls = AtomicInteger(0)
        val raceCoord = createMindCoordinator(
            onPersonalizationCompleted = { completedCount.incrementAndGet() },
            isRestoreInProgress = { checkCalls.incrementAndGet() >= 2 },
        )
        raceCoord.applyPersonalization("Atlas", AssistantTone.WARM_FRIENDLY, preserveRestoredSoul = false)
        waitUntil { notices.any { it.first == NoticeScope.GLOBAL && it.third == NoticeSeverity.WARNING } }
        assertFalse(preferences.hasCompletedPersonalization.value)
        assertEquals(0, completedCount.get())
        assertEquals(originalSoul, workspaceManager.readFile("SOUL.md"))

        // Once restore finishes, applyPersonalization writes SOUL.md and completes onboarding.
        notices.clear()
        restoreActive.set(false)
        coord.applyPersonalization("Atlas", AssistantTone.WARM_FRIENDLY, preserveRestoredSoul = false)
        waitUntil { preferences.hasCompletedPersonalization.value && completedCount.get() == 1 }
        assertTrue(workspaceManager.readFile("SOUL.md").contains("Atlas"))

        // completePersonalization also succeeds once restore is inactive.
        preferences.setPersonalizationCompleted(false)
        coord.completePersonalization()
        assertTrue(preferences.hasCompletedPersonalization.value)
        assertEquals(2, completedCount.get())
    }

    @Test
    fun backupSyncCoordinatorSecurityReviewConfirmKeepsBusyTrueWithoutGap() = runBlocking {
        var restoreGate = CountDownLatch(1)
        val coord = createBackupCoordinator(
            prepareForWorkspaceRestore = {
                restoreGate.await(5, TimeUnit.SECONDS)
            },
        )

        // Confirming "Keep Local" atomically sets busy=true + busyLabel while clearing pendingSecurityReview.
        coord.handleInspectedRestore(
            bytes = byteArrayOf(1, 2, 3),
            passphrase = "pass",
            mode = RestoreMode.MERGE,
            sourceLabel = "remote.agyntbak",
            diff = BackupSecurityDiff(addedAllowRules = listOf("screen_tap")),
        )
        val keepLocalReview = coord.backupUiState.value.pendingSecurityReview
        assertNotNull(keepLocalReview)
        assertFalse(coord.backupUiState.value.busy)

        keepLocalReview!!.onConfirmKeepLocal()
        assertNull(coord.backupUiState.value.pendingSecurityReview)
        assertTrue(coord.backupUiState.value.busy)
        assertEquals("Restoring remote.agyntbak...", coord.backupUiState.value.busyLabel)

        restoreGate.countDown()
        waitUntil { !coord.backupUiState.value.busy }
        assertNull(coord.backupUiState.value.busyLabel)

        // Confirming "Apply Security" also atomically sets busy=true + busyLabel without a false gap.
        restoreGate = CountDownLatch(1)
        coord.handleInspectedRestore(
            bytes = byteArrayOf(1, 2, 3),
            passphrase = "pass",
            mode = RestoreMode.OVERWRITE,
            sourceLabel = "remote-apply.agyntbak",
            diff = BackupSecurityDiff(addedMcpServers = listOf("extra-mcp")),
        )
        val applyReview = coord.backupUiState.value.pendingSecurityReview
        assertNotNull(applyReview)
        assertFalse(coord.backupUiState.value.busy)

        applyReview!!.onConfirmApplySecurity()
        assertNull(coord.backupUiState.value.pendingSecurityReview)
        assertTrue(coord.backupUiState.value.busy)
        assertEquals("Restoring remote-apply.agyntbak...", coord.backupUiState.value.busyLabel)

        restoreGate.countDown()
        waitUntil { !coord.backupUiState.value.busy }
        assertNull(coord.backupUiState.value.busyLabel)
    }
}
