package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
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
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AccessibleGateAnnouncement
import us.snakepit.agynt.ui.AccessibleStatusBanner
import us.snakepit.agynt.ui.ChatConsoleScreenContent
import us.snakepit.agynt.ui.DebouncedStatusTracker
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.ShareIntakeSheetContent
import us.snakepit.agynt.ui.SuggestedMemoryReviewCard
import us.snakepit.agynt.ui.WebSearchConfigCard
import us.snakepit.agynt.ui.WebSearchTestResult
import us.snakepit.agynt.ui.controllers.NoticeScope
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedUiNotice
import us.snakepit.agynt.ui.copyFeedbackLiveRegion
import us.snakepit.agynt.ui.toLiveRegionMode
import us.snakepit.agynt.voice.VoiceModeUiState
import java.io.File

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LiveRegionPrimitivesTest {

    private fun collectSemanticsNodes(
        activity: ComponentActivity,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        val composeView = findComposeView(contentRoot)
            ?: error("Expected ComposeView inside activity content")
        val rootForTest = (0 until composeView.childCount)
            .map { composeView.getChildAt(it) }
            .filterIsInstance<RootForTest>()
            .firstOrNull()
            ?: error("Expected RootForTest child inside ComposeView")
        return rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled)
    }

    private fun findComposeView(group: ViewGroup): ComposeView? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ComposeView) return child
            if (child is ViewGroup) {
                val found = findComposeView(child)
                if (found != null) return found
            }
        }
        return null
    }

    private fun SemanticsNode.allTextAndDescriptions(): List<String> {
        val out = mutableListOf<String>()
        config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
        config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out.add(it) }
        return out
    }

    private fun List<SemanticsNode>.findLiveRegionForText(substring: String): LiveRegionMode? =
        firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) != null &&
                node.allTextAndDescriptions().any { it.contains(substring) }
        }?.config?.getOrNull(SemanticsProperties.LiveRegion)

    // --- Pure unit tests: severity mapping & debounced status tracker ---

    @Test
    fun noticeSeverityAndScopedNoticeMapToExpectedLiveRegionModes() {
        assertEquals(LiveRegionMode.Polite, NoticeSeverity.INFO.toLiveRegionMode())
        assertEquals(LiveRegionMode.Polite, NoticeSeverity.SUCCESS.toLiveRegionMode())
        assertEquals(LiveRegionMode.Assertive, NoticeSeverity.WARNING.toLiveRegionMode())
        assertEquals(LiveRegionMode.Assertive, NoticeSeverity.ERROR.toLiveRegionMode())

        val politeNotice = ScopedUiNotice(
            id = 1L,
            scope = NoticeScope.CHAT,
            message = "Saved to MEMORY.md",
            severity = NoticeSeverity.SUCCESS,
        )
        val assertiveNotice = ScopedUiNotice(
            id = 2L,
            scope = NoticeScope.PROJECTS,
            message = "SSH handshake failed",
            severity = NoticeSeverity.ERROR,
        )
        assertEquals(LiveRegionMode.Polite, politeNotice.toLiveRegionMode())
        assertEquals(LiveRegionMode.Assertive, assertiveNotice.toLiveRegionMode())
    }

    @Test
    fun debouncedStatusTrackerEmitsFirstImmediatelyThrottlesRapidUpdatesAndHonorsMilestones() {
        val tracker = DebouncedStatusTracker(
            debounceMs = 500L,
            immediatePredicate = { it.contains("failed", ignoreCase = true) },
        )

        // First non-blank value emits immediately
        assertEquals("Connecting…", tracker.submit("Connecting…", nowMs = 1_000L))
        assertEquals("Connecting…", tracker.lastEmitted)

        // Duplicate consecutive value is suppressed
        assertNull(tracker.submit("Connecting…", nowMs = 1_050L))

        // Rapid sequential updates within debounce window are held
        assertNull(tracker.submit("Handshake 1/3", nowMs = 1_100L))
        assertNull(tracker.submit("Handshake 2/3", nowMs = 1_300L))
        assertNull(tracker.flushIfDue(nowMs = 1_799L))

        // Flushes only the latest candidate once debounceMs elapses
        assertEquals("Handshake 2/3", tracker.flushIfDue(nowMs = 1_800L))
        assertNull(tracker.flushIfDue(nowMs = 2_500L))

        // Milestone / error matching immediatePredicate bypasses debounce
        assertEquals("Connection failed", tracker.submit("Connection failed", nowMs = 2_550L))

        // Blank resets tracker so next non-blank value emits immediately
        assertNull(tracker.submit("   ", nowMs = 2_600L))
        assertEquals("", tracker.lastEmitted)
        assertEquals("Connected", tracker.submit("Connected", nowMs = 2_610L))
    }

    // --- Compose semantics tests: core primitives ---

    @Test
    fun accessibleStatusBannerMapsSeverityAndExcludesTrailingActionButtonsFromLiveRegion() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                val colors = AgyntTheme.colors
                Column {
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.INFO,
                        containerColor = colors.stratumRaised,
                        trailing = { TextButton(onClick = {}) { Text("Dismiss info") } },
                    ) {
                        Text("Info banner message")
                    }
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.SUCCESS,
                        containerColor = colors.signalEmeraldDim,
                    ) {
                        Text("Success banner message")
                    }
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.WARNING,
                        containerColor = colors.signalAmberDim,
                    ) {
                        Text("Warning banner message")
                    }
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.ERROR,
                        containerColor = colors.signalCrimsonDim,
                        trailing = { TextButton(onClick = {}) { Text("Retry error") } },
                    ) {
                        Text("Error banner message")
                    }
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val mergedNodes = collectSemanticsNodes(activity, mergingEnabled = true)
        assertEquals(LiveRegionMode.Polite, mergedNodes.findLiveRegionForText("Info banner message"))
        assertEquals(LiveRegionMode.Polite, mergedNodes.findLiveRegionForText("Success banner message"))
        assertEquals(LiveRegionMode.Assertive, mergedNodes.findLiveRegionForText("Warning banner message"))
        assertEquals(LiveRegionMode.Assertive, mergedNodes.findLiveRegionForText("Error banner message"))

        // Trailing action buttons must NOT carry LiveRegion semantics
        val dismissButton = mergedNodes.firstOrNull { node ->
            node.allTextAndDescriptions().any { it == "Dismiss info" }
        }
        assertNotNull("Expected Dismiss info button node", dismissButton)
        assertNull(
            "Trailing Dismiss button must stay outside live region",
            dismissButton!!.config.getOrNull(SemanticsProperties.LiveRegion),
        )

        val retryButton = mergedNodes.firstOrNull { node ->
            node.allTextAndDescriptions().any { it == "Retry error" }
        }
        assertNotNull("Expected Retry error button node", retryButton)
        assertNull(
            "Trailing Retry button must stay outside live region",
            retryButton!!.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun accessibleGateAnnouncementAndCopyFeedbackLiveRegionSemantics() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    AccessibleGateAnnouncement {
                        Text("Approval required")
                        Text("Run shell command")
                    }
                    Text(
                        text = "Copy key",
                        modifier = Modifier.copyFeedbackLiveRegion(copied = false),
                    )
                    Text(
                        text = "Copied key",
                        modifier = Modifier.copyFeedbackLiveRegion(copied = true),
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val mergedNodes = collectSemanticsNodes(activity, mergingEnabled = true)
        assertEquals(LiveRegionMode.Assertive, mergedNodes.findLiveRegionForText("Approval required"))

        val idleCopyNode = mergedNodes.firstOrNull { node ->
            node.allTextAndDescriptions().any { it == "Copy key" }
        }
        assertNotNull(idleCopyNode)
        assertNull(
            "Idle copy control must not set LiveRegion",
            idleCopyNode!!.config.getOrNull(SemanticsProperties.LiveRegion),
        )

        assertEquals(LiveRegionMode.Polite, mergedNodes.findLiveRegionForText("Copied key"))
    }

    // --- Compose semantics tests: ChatConsoleScreenContent surfaces ---

    @Test
    fun chatConsoleStatusBannersApprovalGateOfflineTrayAndRemoteConnectivityExposeExpectedLiveRegions() {
        fun withRenderedChat(
            statusMessage: String?,
            isProjectMode: Boolean = false,
            transportState: TransportState = TransportState.Connected,
            isOffline: Boolean = false,
            editingQueuedPromptId: String? = null,
            pendingActionGuard: PendingActionGuard? = null,
            block: (List<SemanticsNode>) -> Unit,
        ) {
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                val activity = controller.get()
                activity.setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        ChatConsoleScreenContent(
                            bootstrapState = BootstrapState.Ready(
                                agyVersion = "1.0.0",
                                bootstrapElapsedMs = 100L,
                            ),
                            sessionState = SessionUiState(
                                transportState = transportState,
                                items = listOf(TimelineItem.UserMessage(id = "u1", text = "hi")),
                            ),
                            isProjectMode = isProjectMode,
                            isCloudMode = false,
                            projectHostLabel = if (isProjectMode) "devbox" else null,
                            projectWorkspacePath = if (isProjectMode) "/srv/repo" else null,
                            projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                            isReconnecting = false,
                            runtimeAwake = true,
                            bootstrapLogs = emptyList(),
                            pendingActionGuard = pendingActionGuard,
                            remoteDiffState = DiffUiState(),
                            remoteFiles = emptyList(),
                            remoteFilesLoading = false,
                            voiceState = VoiceModeUiState(),
                            voiceRecoveryBanner = null,
                            conversationId = "c1",
                            statusMessage = statusMessage,
                            isOffline = isOffline,
                            editingOfflineQueuedPromptId = editingQueuedPromptId,
                            onClearStatusMessage = {},
                            onBack = {},
                            onAppendFileMention = {},
                            onNewChat = {},
                            onOpenConversation = {},
                            onReconnectRemote = {},
                            onToggleAttachMode = {},
                            onFetchRemoteDiff = {},
                            onFetchRemoteFiles = {},
                            onSelectConfigOption = { _, _ -> },
                            onResolvePermission = { _, _, _ -> },
                            onResolveQuestion = { _, _, _ -> },
                            onResolveActionGuard = { _, _ -> },
                            onStopVoiceMode = {},
                            onToggleVoiceMicMuted = {},
                            onToggleVoiceAgentMuted = {},
                            onCycleVoiceSpeed = {},
                            onSetVoiceMinimized = {},
                            onSetShowVoicePicker = {},
                            onSelectVoice = {},
                            onInterruptVoiceSpeaking = {},
                            onVoiceRecoveryAction = {},
                            onDismissVoiceRecoveryBanner = {},
                            onPruneBackups = {},
                            onRunSystemDoctor = {},
                            onBuildRedactedBundle = { "" },
                            onSignOut = {},
                            onOpenMind = {},
                            composer = { _, _, _, _, _ -> },
                        )
                    }
                }
                // Drain initial composition + LaunchedEffect status latching + recomposition.
                ShadowLooper.idleMainLooper()
                ShadowLooper.idleMainLooper()
                block(collectSemanticsNodes(activity, mergingEnabled = true))
            } finally {
                controller.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        }

        // 1. Error status banner + docked ActionGuard gate + offline tray + editing queued prompt
        withRenderedChat(
            statusMessage = "Export failed.",
            isOffline = true,
            editingQueuedPromptId = "q1",
            pendingActionGuard = PendingActionGuard(
                requestId = "g1",
                toolName = "screen_tap",
                headline = "Tap button",
                summary = "Tap Confirm",
                rawArgsJson = "{}",
                isSensitive = false,
            ),
        ) { merged1 ->
            assertEquals(LiveRegionMode.Assertive, merged1.findLiveRegionForText("Export failed."))
            assertEquals(LiveRegionMode.Assertive, merged1.findLiveRegionForText("Tap button"))
            assertEquals(LiveRegionMode.Polite, merged1.findLiveRegionForText("Offline"))
            assertEquals(LiveRegionMode.Polite, merged1.findLiveRegionForText("Editing queued prompt"))
        }

        // 2. Non-error info status banner + remote connected header (Polite)
        withRenderedChat(
            statusMessage = "Saved to MEMORY.md",
            isProjectMode = true,
            transportState = TransportState.Connected,
        ) { merged2 ->
            assertEquals(LiveRegionMode.Polite, merged2.findLiveRegionForText("Saved to MEMORY.md"))
            assertEquals(LiveRegionMode.Polite, merged2.findLiveRegionForText("Connected"))
        }

        // 3. Remote connection error header (Assertive)
        withRenderedChat(
            statusMessage = null,
            isProjectMode = true,
            transportState = TransportState.Error("timeout"),
        ) { merged3 ->
            assertEquals(LiveRegionMode.Assertive, merged3.findLiveRegionForText("Connection failed"))
        }
    }

    // --- Compose semantics tests: WebSearchConfigCard ---

    @Test
    fun webSearchConfigCardTestingAndResultsExposePoliteAndAssertiveLiveRegions() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        fun renderCard(testInProgress: Boolean, testResult: WebSearchTestResult?) {
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    WebSearchConfigCard(
                        activeProvider = WebSearchProvider.DEFAULT_KEYLESS,
                        savedSearxngUrl = "",
                        savedKeyProviders = emptySet(),
                        testInProgress = testInProgress,
                        testResult = testResult,
                        onSave = { _, _, _, _ -> },
                        onTestSearch = { _, _, _ -> },
                        onClearTestResult = {},
                    )
                }
            }
            if (testInProgress) {
                // CircularProgressIndicator runs an InfiniteTransition; advance one frame instead of draining indefinitely.
                ShadowLooper.idleMainLooper(16L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else {
                ShadowLooper.idleMainLooper()
            }
        }

        // Success result -> Polite
        renderCard(
            testInProgress = false,
            testResult = WebSearchTestResult(success = true, message = "Search returned 5 results"),
        )
        val successNodes = collectSemanticsNodes(activity, mergingEnabled = true)
        assertEquals(LiveRegionMode.Polite, successNodes.findLiveRegionForText("Search returned 5 results"))

        // Error result -> Assertive
        renderCard(
            testInProgress = false,
            testResult = WebSearchTestResult(success = false, message = "Invalid API key"),
        )
        val errorNodes = collectSemanticsNodes(activity, mergingEnabled = true)
        assertEquals(LiveRegionMode.Assertive, errorNodes.findLiveRegionForText("Invalid API key"))

        // Testing in progress -> Polite (CircularProgressIndicator uses InfiniteTransition;
        // destroy its ActivityController immediately after inspecting semantics so it does not
        // continue posting Choreographer frames to the shared main looper).
        val testingController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val testingActivity = testingController.get()
            testingActivity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    WebSearchConfigCard(
                        activeProvider = WebSearchProvider.DEFAULT_KEYLESS,
                        savedSearxngUrl = "",
                        savedKeyProviders = emptySet(),
                        testInProgress = true,
                        testResult = null,
                        onSave = { _, _, _, _ -> },
                        onTestSearch = { _, _, _ -> },
                        onClearTestResult = {},
                    )
                }
            }
            val testingNodes = collectSemanticsNodes(testingActivity, mergingEnabled = true)
            assertEquals(LiveRegionMode.Polite, testingNodes.findLiveRegionForText("Testing…"))
        } finally {
            testingController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    // --- Compose semantics tests: ShareIntakeSheetContent & SuggestedMemoryReviewCard ---

    @Test
    fun shareWarningBannerAndSuggestedMemoryReviewCardExposeAssertiveLiveRegions() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val tempWorkspace = File(System.getProperty("java.io.tmpdir"), "agynt_test_ws").apply { mkdirs() }
        val payload = PendingSharePayload(
            text = "Check this stack trace",
            subject = "Crash report",
            mimeType = "text/plain",
            ingestionWarnings = listOf("Skipped oversized attachment (25 MB limit)"),
        )
        val fact = PendingMemoryFact(
            id = "f1",
            text = "Production deploys run on Fridays at 14:00 UTC",
            sourceTitle = "Deploy notes",
        )

        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ShareIntakeSheetContent(
                        payload = payload,
                        workspaceDir = tempWorkspace,
                        pinnedProjects = emptyList(),
                        hasActiveLocalChat = false,
                        onSend = { _, _, _, _ -> },
                        onQueueForLater = {},
                        onSaveToNotes = {},
                    )
                    SuggestedMemoryReviewCard(
                        facts = listOf(fact),
                        onApprove = { _, _ -> },
                        onDismiss = {},
                        onDismissAll = {},
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val mergedNodes = collectSemanticsNodes(activity, mergingEnabled = true)
        assertEquals(
            LiveRegionMode.Assertive,
            mergedNodes.findLiveRegionForText("Skipped oversized attachment"),
        )
        assertEquals(
            LiveRegionMode.Assertive,
            mergedNodes.findLiveRegionForText("Suggested for MEMORY.md"),
        )
        assertFalse(
            "Approve button must not carry assertive live region",
            mergedNodes.any { node ->
                node.config.getOrNull(SemanticsProperties.LiveRegion) != null &&
                    node.allTextAndDescriptions().any { it == "Approve" }
            },
        )
    }
}
