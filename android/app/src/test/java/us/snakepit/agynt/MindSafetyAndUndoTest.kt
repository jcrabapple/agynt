package us.snakepit.agynt

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.ZipImportPreview
import us.snakepit.agynt.memory.ZipPreviewEntry
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.DiscardChangesDialog
import us.snakepit.agynt.ui.MemoryEditorState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.RoutineEditorSheet
import us.snakepit.agynt.ui.SignOutConfirmDialog
import us.snakepit.agynt.ui.ZipImportPreviewState
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class MindSafetyAndUndoTest {

    private var app: AgyntApp? = null
    private lateinit var mainThread: Thread

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
        mainThread = Looper.getMainLooper().thread
    }

    @After
    fun tearDown() {
        AgyntWidgets.onRefreshAll = null
        app?.let { agyntApp ->
            agyntApp.workspaceManager.onFileRead = null
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.mcpServer.stop()
        }
    }

    private fun newViewModel(): Pair<AgyntViewModel, ViewModelStore> {
        val agyntApp = requireNotNull(app)
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(agyntApp, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(15)
        }
    }

    @Test
    fun openMemoryEditorRunsOffMainThreadHandlesMissingAndOversizedFilesAndRetries() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val agyntApp = requireNotNull(app)
        val readThreads = CopyOnWriteArrayList<Thread>()
        agyntApp.workspaceManager.onFileRead = { readThreads.add(it) }

        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            // 1. Missing file -> Error state
            val missingEntry = MemoryFileEntry(
                relativePath = "notes/does-not-exist.md",
                displayName = "does-not-exist.md",
                category = "notes",
                sizeBytes = 0L,
                lastModifiedMs = 0L,
                isCore = false,
            )
            vm.openMemoryEditor(missingEntry)
            awaitCondition { vm.memoryEditorState.value is MemoryEditorState.Error }
            assertTrue(
                "Expected Error state for missing file, got ${vm.memoryEditorState.value}",
                vm.memoryEditorState.value is MemoryEditorState.Error,
            )

            // 2. Create the file and retry -> Ready state
            agyntApp.workspaceManager.writeFile("notes/does-not-exist.md", "Recovered content!")
            vm.retryMemoryEditor()
            awaitCondition { vm.memoryEditorState.value is MemoryEditorState.Ready }
            val ready = vm.memoryEditorState.value as MemoryEditorState.Ready
            assertEquals("Recovered content!", ready.originalContent)
            assertTrue("Expected memory reads off main thread", readThreads.isNotEmpty())
            assertTrue("Expected zero memory reads on main thread", readThreads.none { it == mainThread })

            // 3. Oversized (>2 MiB) file -> Error state
            val hugeFile = File(agyntApp.workspaceManager.workspaceDir, "notes/oversized.md")
            hugeFile.parentFile?.mkdirs()
            hugeFile.writeBytes(ByteArray(AssistantWorkspaceManager.MAX_FILE_BYTES + 256) { 'x'.code.toByte() })
            val hugeEntry = MemoryFileEntry(
                relativePath = "notes/oversized.md",
                displayName = "oversized.md",
                category = "notes",
                sizeBytes = hugeFile.length(),
                lastModifiedMs = hugeFile.lastModified(),
                isCore = false,
            )
            vm.openMemoryEditor(hugeEntry)
            awaitCondition { vm.memoryEditorState.value is MemoryEditorState.Error }
            val oversizedError = vm.memoryEditorState.value as MemoryEditorState.Error
            assertTrue(
                "Expected size limit message, got: ${oversizedError.message}",
                oversizedError.message.contains("2 MiB", ignoreCase = true) ||
                    oversizedError.message.contains("too large", ignoreCase = true),
            )

            // 4. Close resets to Closed
            vm.closeMemoryEditor()
            assertEquals(MemoryEditorState.Closed, vm.memoryEditorState.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun deleteAndUndoRestoresMemoryFileRoutineAndInboxItem() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val agyntApp = requireNotNull(app)
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            // 1. Memory file delete + undo
            val noteEntry = agyntApp.workspaceManager.createNote("Undo Test", "Keep this note safe.")
            vm.deleteMemoryFile(noteEntry.relativePath)
            awaitCondition { vm.pendingUndoAction.value is PendingUndoAction.MemoryFile }
            assertFalse(File(agyntApp.workspaceManager.workspaceDir, noteEntry.relativePath).exists())
            val pendingFile = vm.pendingUndoAction.value as PendingUndoAction.MemoryFile
            assertEquals(noteEntry.relativePath, pendingFile.relativePath)

            vm.undoPendingDeletion()
            awaitCondition { vm.pendingUndoAction.value == null && File(agyntApp.workspaceManager.workspaceDir, noteEntry.relativePath).exists() }
            assertEquals("Keep this note safe.", agyntApp.workspaceManager.readFile(noteEntry.relativePath))

            // 2. Routine delete + undo
            val routine = RoutineRecord(
                routineId = "routine-undo-1",
                title = "Morning Standup",
                prompt = "Summarize open tasks",
                cronOrSchedule = "daily 08:30",
                enabled = false,
                createdAt = "2026-04-06T08:00:00Z",
            )
            agyntApp.routineStore.upsertRoutine(routine)
            vm.deleteRoutine(routine.routineId)
            awaitCondition { vm.pendingUndoAction.value is PendingUndoAction.Routine }
            assertNull(agyntApp.routineStore.getRoutine(routine.routineId))

            vm.undoPendingDeletion()
            awaitCondition { vm.pendingUndoAction.value == null && agyntApp.routineStore.getRoutine(routine.routineId) != null }
            val restoredRoutine = agyntApp.routineStore.getRoutine(routine.routineId)
            assertNotNull(restoredRoutine)
            assertEquals("Morning Standup", restoredRoutine!!.title)
            assertEquals("Summarize open tasks", restoredRoutine.prompt)

            // 3. Inbox alert delete + undo
            val inboxRecord = InboxItemRecord(
                itemId = "inbox-undo-1",
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Build Digest",
                summaryMarkdown = "All checks green.",
                conversationId = null,
                isRead = false,
                createdAt = "2026-04-06T09:00:00Z",
            )
            agyntApp.routineStore.addInboxItem(inboxRecord)
            vm.deleteInboxItem(inboxRecord.itemId)
            awaitCondition { vm.pendingUndoAction.value is PendingUndoAction.InboxItem }
            assertNull(agyntApp.routineStore.getInboxItem(inboxRecord.itemId))

            vm.undoPendingDeletion()
            awaitCondition { vm.pendingUndoAction.value == null && agyntApp.routineStore.listInboxItems().any { it.title == "Build Digest" } }
            val restoredInbox = agyntApp.routineStore.listInboxItems().firstOrNull { it.title == "Build Digest" }
            assertNotNull(restoredInbox)
            assertEquals("All checks green.", restoredInbox!!.summaryMarkdown)
        } finally {
            store.clear()
        }
    }

    @Test
    fun inspectMemoryZipPreviewsWithoutOverwritingAndConfirmAppliesImport() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val agyntApp = requireNotNull(app)
        val (vm, store) = newViewModel()
        val tempZip = File(agyntApp.cacheDir, "preview-test.zip")
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))
            agyntApp.workspaceManager.writeFile("notes/keep.md", "before import")

            val zipBytes = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("SOUL.md"))
                    zos.write("# Imported Soul\n".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("notes/keep.md"))
                    zos.write("after import".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("notes/fresh.md"))
                    zos.write("brand new".toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()
            FileOutputStream(tempZip).use { it.write(zipBytes) }
            val zipUri = Uri.fromFile(tempZip)

            // Inspect -> Ready preview, workspace untouched
            vm.inspectMemoryZip(zipUri)
            awaitCondition { vm.zipImportPreviewState.value is ZipImportPreviewState.Ready }
            val ready = vm.zipImportPreviewState.value as ZipImportPreviewState.Ready
            assertEquals(1, ready.preview.toAdd.size)
            assertEquals(2, ready.preview.toOverwrite.size)
            assertEquals(1, ready.preview.coreOverwrites.size)
            assertEquals("before import", agyntApp.workspaceManager.readFile("notes/keep.md"))
            assertFalse(File(agyntApp.workspaceManager.workspaceDir, "notes/fresh.md").exists())

            // Cancel/dismiss -> aborts without writing
            vm.dismissMemoryZipPreview()
            assertEquals(ZipImportPreviewState.Closed, vm.zipImportPreviewState.value)
            assertEquals("before import", agyntApp.workspaceManager.readFile("notes/keep.md"))

            // Inspect again and confirm -> writes files
            vm.inspectMemoryZip(zipUri)
            awaitCondition { vm.zipImportPreviewState.value is ZipImportPreviewState.Ready }
            vm.confirmMemoryZipImport()
            awaitCondition {
                vm.zipImportPreviewState.value is ZipImportPreviewState.Closed &&
                    !vm.memoryZipImporting.value &&
                    File(agyntApp.workspaceManager.workspaceDir, "notes/fresh.md").exists()
            }
            assertEquals("after import", agyntApp.workspaceManager.readFile("notes/keep.md"))
            assertEquals("brand new", agyntApp.workspaceManager.readFile("notes/fresh.md"))
        } finally {
            tempZip.delete()
            store.clear()
        }
    }

    @Test
    @Config(application = Application::class)
    fun mindScreenAndSafetyDialogsComposeCleanlyInAllStates() {
        val readyBootstrap = BootstrapState.Ready(
            agyVersion = "0.1.0-test",
            storage = StorageMetrics(1024L, 1024L, 1024L, 0L, 0L),
            bootstrapElapsedMs = 12L,
        )
        val sampleEntry = MemoryFileEntry(
            relativePath = "notes/ideas.md",
            displayName = "ideas.md",
            category = "notes",
            sizeBytes = 64L,
            lastModifiedMs = 0L,
            isCore = false,
        )
        val samplePreview = ZipImportPreview(
            entries = listOf(
                ZipPreviewEntry("SOUL.md", 120L, willOverwrite = true, isCore = true),
                ZipPreviewEntry("notes/new.md", 42L, willOverwrite = false, isCore = false),
            ),
            totalBytes = 162L,
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                MindScreen(
                    bootstrapState = readyBootstrap,
                    selectedSection = MindSection.MEMORY,
                    onSelectSection = {},
                    updatingAgyCli = false,
                    pruningBackups = false,
                    compactingConversations = false,
                    runtimeAwake = true,
                    memoryFiles = listOf(sampleEntry),
                    memorySearchResults = emptyList(),
                    skills = emptyList(),
                    skillImporting = false,
                    statusMessage = null,
                    bootstrapLogs = emptyList(),
                    stderrTail = emptyList(),
                    doctorReport = null,
                    doctorRunning = false,
                    themePreset = AgyntThemePreset.OBSIDIAN,
                    keepaliveEnabled = false,
                    idleTimeoutMinutes = 10,
                    mcpPort = 18791,
                    enabledToolGroups = emptySet(),
                    permissionRules = emptyList(),
                    mcpServers = emptyList(),
                    mcpConfigDirty = false,
                    mcpTestInProgress = false,
                    mcpTestResult = null,
                    routines = emptyList(),
                    routineRunCounts = emptyMap(),
                    activeRoutineRuns = emptyList(),
                    runningRoutineIds = emptySet(),
                    pinnedProjects = emptyList(),
                    inboxItems = emptyList(),
                    unreadInboxCount = 0,
                    quotaSnapshot = null,
                    quotaRefreshing = false,
                    ntfyEnabled = false,
                    ntfyServerUrl = "https://ntfy.sh",
                    ntfyTopic = "",
                    ntfyConnected = false,
                    hasNtfyToken = false,
                    upEndpoint = null,
                    upRegistrationError = null,
                    detectedPushDistributor = null,
                    backupUiState = BackupUiState(),
                    memoryEditorState = MemoryEditorState.Error(sampleEntry, "File exceeds 2 MiB limit."),
                    zipImportPreviewState = ZipImportPreviewState.Ready(Uri.parse("file:///tmp/test.zip"), samplePreview),
                    pendingUndoAction = PendingUndoAction.MemoryFile(
                        relativePath = "notes/ideas.md",
                        content = "hello",
                    ),
                    onSearchMemory = {},
                    onReadMemoryFile = { "" },
                    onSaveMemoryFile = { _, _ -> },
                    onCreateNote = { _, _ -> },
                    onDeleteMemoryFile = {},
                    onReadSkill = { "" },
                    onCreateSkill = { _, _, _ -> },
                    onSaveSkill = { _, _ -> },
                    onToggleSkillEnabled = { _, _ -> },
                    onDeleteSkill = {},
                    onImportSkillMarkdown = {},
                    onImportSkillFile = {},
                    onImportSkillFromGitHub = {},
                    onSaveWebDavConfig = { _, _, _, _, _, _, _ -> },
                    onTestWebDavConnection = { _, _, _, _ -> },
                    onBackupNow = {},
                    onRefreshRemoteBackups = {},
                    onRestoreFromWebDav = { _, _, _ -> },
                    onExportEncryptedBackup = { _, _ -> },
                    onRestoreFromLocalUri = { _, _, _ -> },
                    onRollbackSnapshot = {},
                    onDismissRestoredSshNotice = {},
                    onSelectTheme = {},
                    onToggleKeepalive = {},
                    onSelectIdleTimeout = {},
                    onToggleToolGroup = { _, _ -> },
                    onRevokePermissionRule = {},
                    onSaveRoutine = {},
                    onLoadRoutineRuns = {},
                    onLoadMcpServerSecret = { StoredMcpSecret(null, emptyMap()) },
                    onSaveMcpServer = {},
                    onToggleMcpServerEnabled = { _, _ -> },
                    onDeleteMcpServer = {},
                    onTestMcpServerConnection = {},
                    onClearMcpTestResult = {},
                    onImportMcpServers = {},
                    onReloadRuntimeForMcp = {},
                    onToggleRoutineEnabled = { _, _ -> },
                    onDeleteRoutine = {},
                    onRunRoutineNow = {},
                    onOpenConversation = {},
                    onOpenInboxItem = {},
                    onMarkInboxRead = {},
                    onMarkAllInboxRead = {},
                    onDeleteInboxItem = {},
                    onSaveNtfyConfig = { _, _, _, _ -> },
                    onSendTestNtfyAlert = {},
                    onRefreshPushDistributor = {},
                    onAutoConfigureNtfy = {},
                    onDisconnectUnifiedPush = {},
                    onRefreshQuota = {},
                    onSleepRuntimeNow = {},
                    onUpdateAgy = {},
                    onPruneBackups = {},
                    onRunSystemDoctor = {},
                    onBuildRedactedBundle = { "" },
                    onCompactConversations = {},
                    onClearStatusMessage = {},
                    onSignOut = {},
                )
                DiscardChangesDialog(onKeepEditing = {}, onDiscard = {})
                SignOutConfirmDialog(onDismiss = {}, onConfirmSignOut = {})
                RoutineEditorSheet(
                    editingRoutine = null,
                    pinnedProjects = emptyList(),
                    runCount = 0,
                    onOpenHistory = {},
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
    }
}
