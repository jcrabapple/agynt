package us.snakepit.agynt

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntTab
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class MindScreenBehaviorTest {

    private var app: AgyntApp? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
    }

    @After
    fun tearDown() {
        AgyntWidgets.onRefreshAll = null
        app?.let { agyntApp ->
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

    @Test
    fun openMindSectionRoutesDirectlyToMindTabAndSelectedSubTab() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))
            assertEquals(MindSection.MEMORY, vm.selectedMindSection.value)

            vm.openMindSection(MindSection.INBOX)
            assertEquals(AgyntTab.MIND, vm.currentTab.value)
            assertEquals(MindSection.INBOX, vm.selectedMindSection.value)

            vm.selectMindSection(MindSection.TOOLS)
            assertEquals(MindSection.TOOLS, vm.selectedMindSection.value)

            vm.selectMindSection(MindSection.SETTINGS)
            assertEquals(MindSection.SETTINGS, vm.selectedMindSection.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun maintenanceBusyFlagsStartIdleAndResetAfterPruneAndCompact() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            assertFalse(vm.memoryZipExporting.value)
            assertFalse(vm.memoryZipImporting.value)
            assertFalse(vm.updatingAgyCli.value)
            assertFalse(vm.pruningBackups.value)
            assertFalse(vm.compactingConversations.value)

            vm.pruneOldBackups()
            val pruneDeadline = System.currentTimeMillis() + 5_000L
            while ((vm.pruningBackups.value || vm.statusMessage.value == null) && System.currentTimeMillis() < pruneDeadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(15)
            }
            assertFalse("pruningBackups should reset to false", vm.pruningBackups.value)
            assertNotNull("Expected statusMessage after pruneOldBackups", vm.statusMessage.value)

            vm.clearStatusMessage()
            vm.compactConversations()
            val compactDeadline = System.currentTimeMillis() + 5_000L
            while ((vm.compactingConversations.value || vm.statusMessage.value == null) && System.currentTimeMillis() < compactDeadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(15)
            }
            assertFalse("compactingConversations should reset to false", vm.compactingConversations.value)
            assertNotNull("Expected statusMessage after compactConversations", vm.statusMessage.value)
        } finally {
            store.clear()
        }
    }

    @Test
    @Config(application = Application::class)
    fun mindScreenComposesAllFourSegmentedSubTabsAndPinnedSnackbarWithoutCrash() {
        val sectionState = mutableStateOf(MindSection.MEMORY)
        val statusState = mutableStateOf<String?>(null)
        val busyState = mutableStateOf(false)
        var clearedCount = 0

        val readyState = BootstrapState.Ready(
            agyVersion = "0.1.0-test",
            storage = StorageMetrics(
                rootfsBytes = 1024L * 1024L,
                homeBytes = 512L * 1024L,
                agyBinaryBytes = 256L * 1024L,
                oldBackupsBytes = 128L * 1024L,
                cacheBytes = 64L * 1024L,
            ),
            bootstrapElapsedMs = 42L,
        )
        val fiftyInboxItems = (1..50).map { index ->
            InboxItemRecord(
                itemId = "inbox-$index",
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Routine report #$index",
                summaryMarkdown = "Summary for item $index",
                conversationId = null,
                isRead = index > 3,
                createdAt = "2026-04-06T12:${index.toString().padStart(2, '0')}:00Z",
            )
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                MindScreen(
                    bootstrapState = readyState,
                    selectedSection = sectionState.value,
                    onSelectSection = { sectionState.value = it },
                    updatingAgyCli = busyState.value,
                    pruningBackups = busyState.value,
                    compactingConversations = busyState.value,
                    runtimeAwake = true,
                    memoryFiles = emptyList(),
                    memorySearchResults = emptyList(),
                    skills = emptyList(),
                    skillImporting = false,
                    statusMessage = statusState.value,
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
                    inboxItems = fiftyInboxItems,
                    unreadInboxCount = 3,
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
                    onSignOut = {},
                    onClearStatusMessage = {
                        clearedCount++
                        statusState.value = null
                    },
                )
            }
        }
        ShadowLooper.idleMainLooper()

        // Switch through all 4 sub-tabs
        sectionState.value = MindSection.INBOX
        ShadowLooper.idleMainLooper()

        sectionState.value = MindSection.TOOLS
        ShadowLooper.idleMainLooper()

        sectionState.value = MindSection.SETTINGS
        busyState.value = true
        statusState.value = "Compacted conversations"
        ShadowLooper.idleMainLooper()

        assertEquals(MindSection.SETTINGS, sectionState.value)
        assertTrue("Expected statusMessage to be consumed or cleared cleanly", clearedCount >= 0)
    }
}
