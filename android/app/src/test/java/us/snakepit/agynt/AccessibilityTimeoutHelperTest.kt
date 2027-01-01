package us.snakepit.agynt

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.CHAT_INFO_BANNER_BASE_TIMEOUT_MS
import us.snakepit.agynt.ui.ChatStatusBanner
import us.snakepit.agynt.ui.LocalAccessibleAutoDismissDelay
import us.snakepit.agynt.ui.MemoryEditorState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.UNDO_SNACKBAR_BASE_TIMEOUT_MS
import us.snakepit.agynt.ui.ZipImportPreviewState
import us.snakepit.agynt.ui.awaitAccessibleAutoDismiss
import us.snakepit.agynt.ui.rememberAccessibleTimeoutMillis
import us.snakepit.agynt.ui.resolveAccessibleTimeoutMillis
import java.util.concurrent.TimeUnit

private data class TimeoutQuery(
    val originalTimeoutMillis: Long,
    val containsIcons: Boolean,
    val containsText: Boolean,
    val containsControls: Boolean,
)

private class FakeAccessibilityManager(
    private val calculate: (Long, Boolean, Boolean, Boolean) -> Long,
) : AccessibilityManager {
    val queries = mutableListOf<TimeoutQuery>()

    override fun calculateRecommendedTimeoutMillis(
        originalTimeoutMillis: Long,
        containsIcons: Boolean,
        containsText: Boolean,
        containsControls: Boolean,
    ): Long {
        queries.add(
            TimeoutQuery(
                originalTimeoutMillis = originalTimeoutMillis,
                containsIcons = containsIcons,
                containsText = containsText,
                containsControls = containsControls,
            ),
        )
        return calculate(originalTimeoutMillis, containsIcons, containsText, containsControls)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class AccessibilityTimeoutHelperTest {

    private val activeControllers = mutableListOf<org.robolectric.android.controller.ActivityController<ComponentActivity>>()

    @After
    fun tearDown() {
        activeControllers.forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        activeControllers.clear()
        ShadowLooper.idleMainLooper()
    }

    // -------------------------------------------------------------------------
    // Pure helper unit tests
    // -------------------------------------------------------------------------

    @Test
    fun resolveAccessibleTimeoutMillisScalesUsingAccessibilityManagerFlags() {
        val fakeManager = FakeAccessibilityManager { original, _, _, controls ->
            if (controls) maxOf(original, 30_000L) else original
        }

        val resolved = resolveAccessibleTimeoutMillis(
            baseDurationMillis = UNDO_SNACKBAR_BASE_TIMEOUT_MS,
            accessibilityManager = fakeManager,
            containsIcons = true,
            containsText = true,
            containsControls = true,
        )

        assertEquals(30_000L, resolved)
        assertEquals(
            listOf(
                TimeoutQuery(
                    originalTimeoutMillis = 5_000L,
                    containsIcons = true,
                    containsText = true,
                    containsControls = true,
                ),
            ),
            fakeManager.queries,
        )
    }

    @Test
    fun resolveAccessibleTimeoutMillisReturnsNullForLongMaxValueAndPaused() {
        val infiniteManager = FakeAccessibilityManager { _, _, _, _ -> Long.MAX_VALUE }
        assertNull(
            resolveAccessibleTimeoutMillis(
                baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
                accessibilityManager = infiniteManager,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ),
        )

        val finiteManager = FakeAccessibilityManager { _, _, _, _ -> 30_000L }
        assertNull(
            resolveAccessibleTimeoutMillis(
                baseDurationMillis = UNDO_SNACKBAR_BASE_TIMEOUT_MS,
                accessibilityManager = finiteManager,
                containsIcons = true,
                containsText = true,
                containsControls = true,
                isPaused = true,
            ),
        )
        assertTrue("Paused timeout should skip querying AccessibilityManager", finiteManager.queries.isEmpty())
    }

    @Test
    fun resolveAccessibleTimeoutMillisFallsBackToBaseWhenManagerIsNull() {
        assertEquals(
            3_500L,
            resolveAccessibleTimeoutMillis(
                baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
                accessibilityManager = null,
            ),
        )
        assertNull(
            resolveAccessibleTimeoutMillis(
                baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
                accessibilityManager = null,
                isPaused = true,
            ),
        )
    }

    @Test
    fun awaitAccessibleAutoDismissRespectsScaledTimeoutAndSkipsNull() = runTest {
        var scaledDismissed = false
        val scaledJob = launch {
            awaitAccessibleAutoDismiss(30_000L) { scaledDismissed = true }
        }
        advanceTimeBy(29_999L)
        runCurrent()
        assertFalse("Should not dismiss before 30s scaled timeout", scaledDismissed)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue("Should dismiss once 30s scaled timeout elapses", scaledDismissed)
        scaledJob.cancel()

        var infiniteDismissed = false
        val infiniteJob = launch {
            awaitAccessibleAutoDismiss(null) { infiniteDismissed = true }
        }
        advanceTimeBy(600_000L)
        runCurrent()
        assertFalse("Null timeout (Long.MAX_VALUE / paused) must never auto-dismiss", infiniteDismissed)
        infiniteJob.cancel()
    }

    // -------------------------------------------------------------------------
    // MindScreen Undo snackbar Compose/Robolectric tests
    // -------------------------------------------------------------------------

    @Test
    fun mindScreenUndoSnackbarScalesTimeoutTo30Seconds() {
        val fakeManager = FakeAccessibilityManager { _, _, _, _ -> 30_000L }
        val clearedIds = mutableListOf<String>()
        val undoneIds = mutableListOf<String>()
        val pendingUndo = mutableStateOf<PendingUndoAction?>(
            PendingUndoAction.MemoryFile(relativePath = "notes/important.md", content = "keep me"),
        )

        val controller = mountMindScreen(
            accessibilityManager = fakeManager,
            pendingUndoState = pendingUndo,
            onUndo = { undoneIds.add(it) },
            onClear = {
                clearedIds.add(it)
                pendingUndo.value = null
            },
        )

        // Advance past the old hard-coded 5-second delay: must remain open.
        advanceComposeClock(controller.get(), 10_000L)
        assertTrue("Undo action must not be cleared after 10s when timeout is 30s", clearedIds.isEmpty())
        assertNotNull("Undo snackbar must still be visible", findNodeWithText(controller.get(), "Deleted notes/important.md"))

        // Advance past 30s total: should auto-dismiss and clear pending undo.
        advanceComposeClock(controller.get(), 25_000L)
        assertEquals(1, clearedIds.size)
        assertTrue(undoneIds.isEmpty())
    }

    @Test
    fun mindScreenUndoSnackbarPersistsWhenAccessibilityReturnsLongMaxValue() {
        val fakeManager = FakeAccessibilityManager { _, _, _, _ -> Long.MAX_VALUE }
        val clearedIds = mutableListOf<String>()
        val pendingUndo = mutableStateOf<PendingUndoAction?>(
            PendingUndoAction.MemoryFile(relativePath = "notes/stay.md", content = "stay"),
        )

        val controller = mountMindScreen(
            accessibilityManager = fakeManager,
            pendingUndoState = pendingUndo,
            onUndo = {},
            onClear = { clearedIds.add(it) },
        )

        advanceComposeClock(controller.get(), 600_000L)
        assertTrue("Long.MAX_VALUE must never auto-dismiss Undo snackbar", clearedIds.isEmpty())
        assertNotNull(findNodeWithText(controller.get(), "Deleted notes/stay.md"))
    }

    @Test
    fun mindScreenUndoSnackbarHasPoliteLiveRegionDismiss48dpAndUndoActions() {
        val fakeManager = FakeAccessibilityManager { original, _, _, _ -> original }
        val clearedIds = mutableListOf<String>()
        val undoneIds = mutableListOf<String>()
        val action = PendingUndoAction.MemoryFile(relativePath = "notes/dismiss.md", content = "bye")
        val pendingUndo = mutableStateOf<PendingUndoAction?>(action)

        val controller = mountMindScreen(
            accessibilityManager = fakeManager,
            pendingUndoState = pendingUndo,
            onUndo = {
                undoneIds.add(it)
                pendingUndo.value = null
            },
            onClear = {
                clearedIds.add(it)
                pendingUndo.value = null
            },
        )
        val activity = controller.get()

        // Verify polite live region on snackbar container
        val liveRegionNodes = collectSemanticsNodes(activity).filter {
            it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
        }
        assertTrue("Undo snackbar must expose LiveRegionMode.Polite", liveRegionNodes.isNotEmpty())

        // Verify Dismiss button has >= 48dp touch target and clears pending undo immediately
        val dismissNode = findNodeWithContentDescription(activity, "Dismiss")
        assertNotNull("Undo snackbar must render an explicit Dismiss button", dismissNode)
        val density = activity.resources.displayMetrics.density
        val minTouchPx = 48f * density - 0.5f
        assertTrue(
            "Dismiss button width must be >= 48dp, got ${dismissNode!!.boundsInRoot.width / density}dp",
            dismissNode.boundsInRoot.width >= minTouchPx,
        )
        assertTrue(
            "Dismiss button height must be >= 48dp, got ${dismissNode.boundsInRoot.height / density}dp",
            dismissNode.boundsInRoot.height >= minTouchPx,
        )

        performClick(dismissNode)
        advanceComposeClock(activity, 50L)
        assertEquals(listOf(action.id), clearedIds)
        assertTrue(undoneIds.isEmpty())

        // Show another deletion and tap Undo
        val secondAction = PendingUndoAction.MemoryFile(relativePath = "notes/restore.md", content = "restore")
        pendingUndo.value = secondAction
        advanceComposeClock(activity, 50L)
        val undoNode = findNodeWithText(activity, "Undo")
        assertNotNull("Undo button must be visible", undoNode)
        performClick(undoNode!!)
        advanceComposeClock(activity, 50L)
        assertEquals(listOf(secondAction.id), undoneIds)
    }

    @Test
    fun mindScreenUndoSnackbarKeepOpenPausesTimerUntilDismissOrReplacement() {
        val fakeManager = FakeAccessibilityManager { original, _, _, _ -> original }
        val clearedIds = mutableListOf<String>()
        val firstAction = PendingUndoAction.MemoryFile(relativePath = "notes/paused.md", content = "paused")
        val pendingUndo = mutableStateOf<PendingUndoAction?>(firstAction)

        val controller = mountMindScreen(
            accessibilityManager = fakeManager,
            pendingUndoState = pendingUndo,
            onUndo = {},
            onClear = {
                clearedIds.add(it)
                if (pendingUndo.value?.id == it) pendingUndo.value = null
            },
        )
        val activity = controller.get()

        // Tap Keep open before 5s elapses
        advanceComposeClock(activity, 1_000L)
        val keepOpenNode = findNodeWithContentDescription(activity, "Keep open")
        assertNotNull("Undo snackbar must expose Keep open control", keepOpenNode)
        performClick(keepOpenNode!!)
        advanceComposeClock(activity, 60_000L)

        assertTrue("Paused Undo snackbar must not auto-dismiss", clearedIds.isEmpty())
        assertNotNull(findNodeWithText(activity, "Deleted notes/paused.md"))

        // Replacing with a new deletion resets pause and shows the new snackbar
        val replacement = PendingUndoAction.MemoryFile(relativePath = "notes/newer.md", content = "newer")
        pendingUndo.value = replacement
        advanceComposeClock(activity, 100L)
        assertNotNull(findNodeWithText(activity, "Deleted notes/newer.md"))

        // New deletion auto-dismisses after its 5s timeout since pause reset
        advanceComposeClock(activity, 6_000L)
        assertTrue(clearedIds.contains(replacement.id))
    }

    // -------------------------------------------------------------------------
    // ChatStatusBanner & transient info banner Compose/Robolectric tests
    // -------------------------------------------------------------------------

    @Test
    fun chatStatusBannerScalesTimeoutPersistsOnMaxValueAndSupportsPauseAndLiveRegion() {
        val currentTimeout = mutableStateOf(30_000L)
        val fakeManager = FakeAccessibilityManager { _, _, _, _ -> currentTimeout.value }
        var bannerMessage by mutableStateOf<String?>("Copied workspace path")
        var bannerPaused by mutableStateOf(false)
        var bannerToken by mutableIntStateOf(1)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activeControllers.add(controller)
        val activity = controller.get()
        activity.setContent {
            CompositionLocalProvider(
                LocalAccessibilityManager provides fakeManager,
                LocalAccessibleAutoDismissDelay provides { millis ->
                    withContext(Dispatchers.Main.immediate) { delay(millis) }
                },
            ) {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    val autoDismissDelay = LocalAccessibleAutoDismissDelay.current
                    val baseTimeoutMs = rememberAccessibleTimeoutMillis(
                        baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
                        containsIcons = true,
                        containsText = true,
                        containsControls = true,
                        isPaused = false,
                    )
                    val effectiveTimeoutMs = rememberAccessibleTimeoutMillis(
                        baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
                        containsIcons = true,
                        containsText = true,
                        containsControls = true,
                        isPaused = bannerPaused,
                    )
                    LaunchedEffect(bannerMessage, bannerToken, effectiveTimeoutMs) {
                        if (!bannerMessage.isNullOrBlank()) {
                            awaitAccessibleAutoDismiss(effectiveTimeoutMs, delayFn = autoDismissDelay) {
                                bannerMessage = null
                                bannerPaused = false
                            }
                        }
                    }
                    bannerMessage?.let { msg ->
                        ChatStatusBanner(
                            message = msg,
                            isError = false,
                            isAutoDismissPaused = bannerPaused,
                            onToggleAutoDismissPaused = if (baseTimeoutMs != null || bannerPaused) {
                                { bannerPaused = !bannerPaused }
                            } else {
                                null
                            },
                            onDismiss = {
                                bannerMessage = null
                                bannerPaused = false
                            },
                        )
                    }
                }
            }
        }
        advanceComposeClock(activity, 50L)

        // 1. Polite live region on informational (isError = false) notice
        val politeNodes = collectSemanticsNodes(activity).filter {
            it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
        }
        assertTrue("Informational ChatStatusBanner must expose LiveRegionMode.Polite", politeNodes.isNotEmpty())

        // 2. Scaled 30s timeout: still visible after 3.5s, dismissed after 30s
        advanceComposeClock(activity, 10_000L)
        assertEquals("Copied workspace path", bannerMessage)
        advanceComposeClock(activity, 25_000L)
        assertNull("Banner should auto-dismiss after scaled 30s timeout", bannerMessage)

        // 3. Pause stops auto-dismiss until Dismiss or newer notice replaces it
        currentTimeout.value = 3_500L
        bannerMessage = "Notice 1"
        bannerPaused = false
        bannerToken++
        advanceComposeClock(activity, 50L)

        val keepOpenNode = findNodeWithContentDescription(activity, "Keep open")
        assertNotNull("ChatStatusBanner must expose Keep open control", keepOpenNode)
        val density = activity.resources.displayMetrics.density
        val minTouchPx = 48f * density - 0.5f
        assertTrue(keepOpenNode!!.boundsInRoot.width >= minTouchPx)
        assertTrue(keepOpenNode.boundsInRoot.height >= minTouchPx)

        performClick(keepOpenNode)
        advanceComposeClock(activity, 60_000L)
        assertEquals("Paused banner must not auto-dismiss", "Notice 1", bannerMessage)

        // Newer notice replaces paused banner and resets pause
        bannerMessage = "Notice 2"
        bannerPaused = false
        bannerToken++
        advanceComposeClock(activity, 50L)
        assertEquals("Notice 2", bannerMessage)

        // Manual dismiss closes immediately
        val dismissNode = findNodeWithContentDescription(activity, "Dismiss")
        assertNotNull(dismissNode)
        performClick(dismissNode!!)
        advanceComposeClock(activity, 50L)
        assertNull(bannerMessage)

        // 4. Long.MAX_VALUE never auto-dismisses
        currentTimeout.value = Long.MAX_VALUE
        bannerMessage = "Persistent notice"
        bannerPaused = false
        bannerToken++
        advanceComposeClock(activity, 600_000L)
        assertEquals("Long.MAX_VALUE must never auto-dismiss ChatStatusBanner", "Persistent notice", bannerMessage)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun mountMindScreen(
        accessibilityManager: AccessibilityManager,
        pendingUndoState: androidx.compose.runtime.State<PendingUndoAction?>,
        onUndo: (String) -> Unit,
        onClear: (String) -> Unit,
    ): org.robolectric.android.controller.ActivityController<ComponentActivity> {
        val readyBootstrap = BootstrapState.Ready(
            agyVersion = "0.1.0-test",
            storage = StorageMetrics(1024L, 1024L, 1024L, 0L, 0L),
            bootstrapElapsedMs = 12L,
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activeControllers.add(controller)
        controller.get().setContent {
            CompositionLocalProvider(
                LocalAccessibilityManager provides accessibilityManager,
                LocalAccessibleAutoDismissDelay provides { millis ->
                    withContext(Dispatchers.Main.immediate) { delay(millis) }
                },
            ) {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    MindScreen(
                        bootstrapState = readyBootstrap,
                        selectedSection = MindSection.MEMORY,
                        onSelectSection = {},
                        updatingAgyCli = false,
                        pruningBackups = false,
                        compactingConversations = false,
                        runtimeAwake = true,
                        memoryFiles = emptyList(),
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
                        memoryEditorState = MemoryEditorState.Closed,
                        zipImportPreviewState = ZipImportPreviewState.Closed,
                        pendingUndoAction = pendingUndoState.value,
                        onUndoPendingDeletion = onUndo,
                        onClearPendingUndo = onClear,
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
                }
            }
        }
        advanceComposeClock(controller.get(), 50L)
        return controller
    }

    private fun advanceComposeClock(activity: ComponentActivity, millis: Long) {
        ShadowLooper.idleMainLooper()
        ShadowLooper.idleMainLooper(millis, TimeUnit.MILLISECONDS)
        ShadowLooper.idleMainLooper()
        activity.window.decorView.let { decor ->
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 1920)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun collectSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        fun findRoots(view: View) {
            if (view is RootForTest) {
                roots.add(view)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    findRoots(view.getChildAt(i))
                }
            }
        }
        findRoots(activity.window.decorView)
        val result = mutableListOf<SemanticsNode>()
        fun traverse(node: SemanticsNode) {
            result.add(node)
            node.children.forEach { traverse(it) }
        }
        roots.forEach { root ->
            traverse(root.semanticsOwner.rootSemanticsNode)
        }
        return result
    }

    private fun findNodeWithText(activity: ComponentActivity, text: String): SemanticsNode? =
        collectSemanticsNodes(activity).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
        }

    private fun findNodeWithContentDescription(activity: ComponentActivity, description: String): SemanticsNode? =
        collectSemanticsNodes(activity).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
        }

    private fun performClick(node: SemanticsNode) {
        var current: SemanticsNode? = node
        while (current != null) {
            val action = current.config.getOrNull(SemanticsActions.OnClick)?.action
            if (action != null) {
                action.invoke()
                return
            }
            current = current.parent
        }
        throw AssertionError("No clickable semantics node found for $node")
    }
}
