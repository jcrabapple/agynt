package us.snakepit.agynt

import android.app.Application
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.theme.wcagContrastRatio
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.CODE_FENCE_COPY_RESET_DELAY_MS
import us.snakepit.agynt.ui.ChatComposerBar
import us.snakepit.agynt.ui.ChatConsoleScreenContent
import us.snakepit.agynt.ui.ChatDockPanel
import us.snakepit.agynt.ui.ChatStatusSeverity
import us.snakepit.agynt.ui.CodeFenceCard
import us.snakepit.agynt.ui.ComposerLayoutMode
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.ExternalMcpServersCard
import us.snakepit.agynt.ui.MarkdownContent
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.MindSettingsUiState
import us.snakepit.agynt.ui.MindToolsUiState
import us.snakepit.agynt.ui.ROUTINE_WEEKDAY_MIN_TARGET_DP
import us.snakepit.agynt.ui.RoutineWeekdaySelectorRow
import us.snakepit.agynt.ui.VoiceModeCallPanel
import us.snakepit.agynt.ui.classifyChatStatusSeverity
import us.snakepit.agynt.ui.onVoiceEqualizerBarHeightsForTest
import us.snakepit.agynt.ui.computeChatDockLayoutPlan
import us.snakepit.agynt.ui.computeChatDockMaxHeightDp
import us.snakepit.agynt.ui.computeComposerInputWidthDp
import us.snakepit.agynt.ui.formatLocalPersonaLabel
import us.snakepit.agynt.ui.formatRemoteHeaderSubtitle
import us.snakepit.agynt.ui.isNearTimelineBottom
import us.snakepit.agynt.ui.launchCodeFenceCopyReset
import us.snakepit.agynt.ui.resolveChatConnectionStatusLabel
import us.snakepit.agynt.ui.resolveComposerLayoutMode
import us.snakepit.agynt.ui.resolveVoiceStatusLabel
import us.snakepit.agynt.ui.shouldAutoScrollOnTimelineUpdate
import us.snakepit.agynt.ui.shouldShowJumpToLatestPill
import us.snakepit.agynt.voice.VoiceBriefingItem
import us.snakepit.agynt.voice.VoiceBriefingQueueState
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import java.time.DayOfWeek
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class Wave4BComposeA11yTest {

    private var app: AgyntApp? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
    }

    @After
    fun tearDown() {
        app?.let { agyntApp ->
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.ntfyPushSubscriber.stop()
            agyntApp.mcpServer.stop()
            runCatching { agyntApp.dbHelper.close() }
        }
    }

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
                findComposeView(child)?.let { return it }
            }
        }
        return null
    }

    private fun SemanticsNode.allTextAndContentDescriptions(): List<String> {
        val out = mutableListOf<String>()
        config.getOrNullCompat(SemanticsProperties.Text)?.forEach { out += it.text }
        config.getOrNullCompat(SemanticsProperties.ContentDescription)?.let { out += it }
        return out
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNullCompat(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>,
    ): T? = if (contains(key)) get(key) else null

    // --- UX-14: WCAG AA >= 3:1 non-text UI contrast on controlOutline / outline ---

    @Test
    fun controlOutlineAndMaterialOutlineMeetWcag3To1AcrossAllSurfaces() {
        for (preset in AgyntThemePreset.entries) {
            val colors = preset.colors()
            val scheme = preset.materialColorScheme()
            val surfaces = listOf(
                "chassisVoid" to colors.chassisVoid,
                "stratumWell" to colors.stratumWell,
                "stratumBase" to colors.stratumBase,
                "stratumRaised" to colors.stratumRaised,
                "stratumElevated" to colors.stratumElevated,
            )
            for ((surfaceName, surfaceColor) in surfaces) {
                val controlRatio = wcagContrastRatio(colors.controlOutline, surfaceColor)
                val outlineRatio = wcagContrastRatio(scheme.outline, surfaceColor)
                val hairlineStrongRatio = wcagContrastRatio(colors.hairlineStrong, surfaceColor)
                println(
                    "CONTRAST preset=${preset.storageValue} surface=$surfaceName " +
                        "controlOutline=${"%.2f".format(Locale.US, controlRatio)}:1 " +
                        "schemeOutline=${"%.2f".format(Locale.US, outlineRatio)}:1",
                )
                assertTrue(
                    "${preset.storageValue} controlOutline vs $surfaceName was ${"%.2f".format(controlRatio)}:1 (< 3.0:1)",
                    controlRatio >= 3.0,
                )
                assertTrue(
                    "${preset.storageValue} scheme.outline vs $surfaceName was ${"%.2f".format(outlineRatio)}:1 (< 3.0:1)",
                    outlineRatio >= 3.0,
                )
                assertTrue(
                    "${preset.storageValue} hairlineStrong vs $surfaceName was ${"%.2f".format(hairlineStrongRatio)}:1 (< 3.0:1)",
                    hairlineStrongRatio >= 3.0,
                )
            }
        }
    }

    @Test
    fun textInksMeetWcag4Point5To1AcrossAllFiveSurfaceStrata() {
        for (preset in AgyntThemePreset.entries) {
            val colors = preset.colors()
            val inks = listOf(
                "inkPrimary" to colors.inkPrimary,
                "inkSecondary" to colors.inkSecondary,
                "inkMuted" to colors.inkMuted,
            )
            val surfaces = listOf(
                "chassisVoid" to colors.chassisVoid,
                "stratumWell" to colors.stratumWell,
                "stratumBase" to colors.stratumBase,
                "stratumRaised" to colors.stratumRaised,
                "stratumElevated" to colors.stratumElevated,
            )
            for ((inkName, inkColor) in inks) {
                for ((surfaceName, surfaceColor) in surfaces) {
                    val ratio = wcagContrastRatio(inkColor, surfaceColor)
                    assertTrue(
                        "${preset.storageValue} $inkName vs $surfaceName was ${"%.2f".format(Locale.US, ratio)}:1 (< 4.5:1)",
                        ratio >= 4.5,
                    )
                }
            }
        }
    }

    @Test
    fun materialColorSchemesProvideDistinctSurfaceContainersInverseAndFixedRoles() {
        for (preset in AgyntThemePreset.entries) {
            val colors = preset.colors()
            val scheme = preset.materialColorScheme()

            // Surface container ladder must map to all five distinct strata (never collapsing low == base).
            assertEquals(colors.chassisVoid, scheme.surfaceContainerLowest)
            assertEquals(colors.stratumWell, scheme.surfaceContainerLow)
            assertEquals(colors.stratumBase, scheme.surfaceContainer)
            assertEquals(colors.stratumRaised, scheme.surfaceContainerHigh)
            assertEquals(colors.stratumElevated, scheme.surfaceContainerHighest)
            assertTrue(
                "${preset.storageValue} surfaceContainerLow must differ from surfaceContainer",
                scheme.surfaceContainerLow != scheme.surfaceContainer,
            )
            val surfaceTiers = listOf(
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
            )
            assertEquals(
                "${preset.storageValue} must define 5 distinct surfaceContainer tiers",
                5,
                surfaceTiers.toSet().size,
            )
            assertTrue(
                "${preset.storageValue} surfaceDim must differ from surfaceBright",
                scheme.surfaceDim != scheme.surfaceBright,
            )

            // Inverse surface contrast must meet WCAG AA >= 4.5:1.
            val inverseOnSurfaceRatio = wcagContrastRatio(scheme.inverseOnSurface, scheme.inverseSurface)
            val inversePrimaryRatio = wcagContrastRatio(scheme.inversePrimary, scheme.inverseSurface)
            assertTrue(
                "${preset.storageValue} inverseOnSurface vs inverseSurface was ${"%.2f".format(Locale.US, inverseOnSurfaceRatio)}:1 (< 4.5:1)",
                inverseOnSurfaceRatio >= 4.5,
            )
            assertTrue(
                "${preset.storageValue} inversePrimary vs inverseSurface was ${"%.2f".format(Locale.US, inversePrimaryRatio)}:1 (< 4.5:1)",
                inversePrimaryRatio >= 4.5,
            )

            // Fixed accent roles must be explicit and readable (>= 4.5:1) on both Fixed and FixedDim containers.
            val fixedPairs = listOf(
                "onPrimaryFixed/primaryFixed" to (scheme.onPrimaryFixed to scheme.primaryFixed),
                "onPrimaryFixed/primaryFixedDim" to (scheme.onPrimaryFixed to scheme.primaryFixedDim),
                "onPrimaryFixedVariant/primaryFixed" to (scheme.onPrimaryFixedVariant to scheme.primaryFixed),
                "onPrimaryFixedVariant/primaryFixedDim" to (scheme.onPrimaryFixedVariant to scheme.primaryFixedDim),
                "onSecondaryFixed/secondaryFixed" to (scheme.onSecondaryFixed to scheme.secondaryFixed),
                "onSecondaryFixed/secondaryFixedDim" to (scheme.onSecondaryFixed to scheme.secondaryFixedDim),
                "onSecondaryFixedVariant/secondaryFixed" to (scheme.onSecondaryFixedVariant to scheme.secondaryFixed),
                "onSecondaryFixedVariant/secondaryFixedDim" to (scheme.onSecondaryFixedVariant to scheme.secondaryFixedDim),
                "onTertiaryFixed/tertiaryFixed" to (scheme.onTertiaryFixed to scheme.tertiaryFixed),
                "onTertiaryFixed/tertiaryFixedDim" to (scheme.onTertiaryFixed to scheme.tertiaryFixedDim),
                "onTertiaryFixedVariant/tertiaryFixed" to (scheme.onTertiaryFixedVariant to scheme.tertiaryFixed),
                "onTertiaryFixedVariant/tertiaryFixedDim" to (scheme.onTertiaryFixedVariant to scheme.tertiaryFixedDim),
            )
            for ((label, pair) in fixedPairs) {
                val ratio = wcagContrastRatio(pair.first, pair.second)
                assertTrue(
                    "${preset.storageValue} $label was ${"%.2f".format(Locale.US, ratio)}:1 (< 4.5:1)",
                    ratio >= 4.5,
                )
            }
        }
    }

    // --- HIGH-24: Dock height cap & panel prioritization ---

    @Test
    fun dockLayoutPlanCapsHeightAndPrioritizesBlockingApprovalsAndErrors() {
        // Compact IME-open height (300dp): dock cap leaves >= 38% for transcript.
        val compactCap = computeChatDockMaxHeightDp(300f)
        assertTrue("Dock cap $compactCap must stay <= 186dp on 300dp body", compactCap <= 186f)
        assertTrue("Transcript remaining ${300f - compactCap}dp must be >= 114dp", (300f - compactCap) >= 114f)

        // Very tight height (240dp): transcript still gets >= 91dp.
        val tightCap = computeChatDockMaxHeightDp(240f)
        assertTrue("Transcript remaining ${240f - tightCap}dp must be >= 90dp", (240f - tightCap) >= 90f)

        // Normal phone body (700dp): capped at <= 420dp.
        val normalCap = computeChatDockMaxHeightDp(700f)
        assertTrue("Normal dock cap $normalCap must be <= 420dp", normalCap <= 420f)

        // Priority: ActionGuard > Permission > Question, plus Error & Recovery; secondary panels suppressed.
        val plan = computeChatDockLayoutPlan(
            availableBodyHeightDp = 320f,
            hasActionGuard = true,
            hasPermissionGate = true,
            hasQuestionGate = true,
            hasChatRecovery = true,
            hasErrorStatus = true,
            hasInfoStatus = true,
            hasVoiceRecovery = true,
            hasVoiceCallActive = false,
            hasEditBanner = false,
            hasQuoteBar = true,
            hasSuggestedMemory = true,
            hasProjectMemoryBar = true,
        )
        assertEquals(ChatDockPanel.ACTION_GUARD, plan.visiblePanels.first())
        assertTrue(ChatDockPanel.CHAT_RECOVERY in plan.visiblePanels)
        assertTrue(ChatDockPanel.ERROR_STATUS in plan.visiblePanels)
        assertTrue(ChatDockPanel.PERMISSION_GATE in plan.suppressedPanels)
        assertTrue(ChatDockPanel.QUESTION_GATE in plan.suppressedPanels)
        assertTrue(ChatDockPanel.INFO_STATUS in plan.suppressedPanels)
        assertTrue(ChatDockPanel.SUGGESTED_MEMORY in plan.suppressedPanels)
        assertTrue(ChatDockPanel.PROJECT_MEMORY_BAR in plan.suppressedPanels)
        assertTrue(ChatDockPanel.VOICE_RECOVERY in plan.suppressedPanels)
        assertTrue(ChatDockPanel.QUOTE_BAR in plan.suppressedPanels)
    }

    // --- UX-10: 320dp composer ergonomics & stable action slots ---

    @Test
    fun composerUsesTwoRowLayoutAt320dpAndKeepsVoiceSlotStableWhileTyping() {
        // 320dp screen minus 24dp dock padding = 296dp container width.
        val mode320 = resolveComposerLayoutMode(296f)
        assertEquals(ComposerLayoutMode.TWO_ROW, mode320)
        val inputWidth320 = computeComposerInputWidthDp(296f, mode320, actionButtonCount = 4)
        assertTrue("Expected uncrushed >= 260dp input at 320dp screen, got $inputWidth320", inputWidth320 >= 260f)

        // 390dp screen minus 24dp dock padding = 366dp container width.
        val mode390 = resolveComposerLayoutMode(366f)
        assertEquals(ComposerLayoutMode.SINGLE_ROW, mode390)
        val inputWidth390 = computeComposerInputWidthDp(366f, mode390, actionButtonCount = 4)
        assertTrue("Expected >= 130dp input at 390dp screen, got $inputWidth390", inputWidth390 >= 130f)

        // Render ChatComposerBar at 320dp width with non-blank draft -> Voice Mode slot stays present!
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Box(modifier = Modifier.width(296.dp)) {
                    ChatComposerBar(
                        draftText = "Typing a message on a 320dp phone",
                        isStreaming = false,
                        voiceActive = false,
                        onDraftChange = {},
                        onSendPrompt = {},
                        onCancelTurn = {},
                        onStartVoiceMode = {},
                        onStopVoiceMode = {},
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val nodes = collectSemanticsNodes(activity)
        val descriptions = nodes.flatMap { it.allTextAndContentDescriptions() }
        assertTrue(descriptions.contains("Attachments and actions"))
        assertTrue(descriptions.contains("Dictate"))
        assertTrue("Voice Mode button must stay present while typing", descriptions.contains("Start Voice Mode"))
        assertTrue(descriptions.contains("Send"))
    }

    // --- UX-18: Near-bottom auto-scroll predicate & Jump to latest pill ---

    @Test
    fun nearBottomPredicateAndJumpToLatestPillFollowScrollPosition() {
        assertTrue(
            isNearTimelineBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 19,
                lastVisibleItemBottomOffset = 820,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )
        assertFalse(
            isNearTimelineBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 14,
                lastVisibleItemBottomOffset = 800,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )
        assertFalse(
            isNearTimelineBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 19,
                lastVisibleItemBottomOffset = 1100,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )

        assertFalse(
            shouldAutoScrollOnTimelineUpdate(
                hasEntries = true,
                showFindBar = false,
                hasPendingScrollTarget = false,
                hasJumpedEntry = false,
                wasNearBottom = false,
            ),
        )
        assertTrue(
            shouldAutoScrollOnTimelineUpdate(
                hasEntries = true,
                showFindBar = false,
                hasPendingScrollTarget = false,
                hasJumpedEntry = false,
                wasNearBottom = true,
            ),
        )

        assertTrue(
            shouldShowJumpToLatestPill(
                hasEntries = true,
                showFindBar = false,
                userScrolledAway = true,
                isStreaming = true,
                unseenEntriesCount = 0,
            ),
        )
        assertFalse(
            shouldShowJumpToLatestPill(
                hasEntries = true,
                showFindBar = false,
                userScrolledAway = false,
                isStreaming = true,
                unseenEntriesCount = 3,
            ),
        )
    }

    // --- UX-19: Pinned error banners vs transient info updates ---

    @Test
    fun errorStatusBannersStayPinnedAndResistTransientClobbering() {
        assertEquals(ChatStatusSeverity.PINNED_ERROR, classifyChatStatusSeverity("Export failed."))
        assertEquals(ChatStatusSeverity.PINNED_ERROR, classifyChatStatusSeverity("SSH key not found in vault."))
        assertEquals(ChatStatusSeverity.PINNED_ERROR, classifyChatStatusSeverity("Connection reset by peer"))
        assertEquals(ChatStatusSeverity.PINNED_ERROR, classifyChatStatusSeverity("Saved note failed"))
        assertEquals(ChatStatusSeverity.TRANSIENT_INFO, classifyChatStatusSeverity("Saved to MEMORY.md"))
        assertEquals(ChatStatusSeverity.TRANSIENT_INFO, classifyChatStatusSeverity("Message deleted."))

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var currentStatus: String? = "Export failed."
        var clearedCount = 0

        fun renderScreen() {
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ChatConsoleScreenContent(
                        bootstrapState = BootstrapState.Ready(
                            agyVersion = "1.0.0",
                            bootstrapElapsedMs = 100L,
                        ),
                        sessionState = SessionUiState(
                            items = listOf(TimelineItem.UserMessage(id = "u1", text = "hi")),
                        ),
                        isProjectMode = false,
                        isCloudMode = false,
                        projectHostLabel = null,
                        projectWorkspacePath = null,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        isReconnecting = false,
                        runtimeAwake = true,
                        bootstrapLogs = emptyList(),
                        pendingActionGuard = PendingActionGuard(
                            requestId = "g1",
                            toolName = "screen_tap",
                            headline = "Tap button",
                            summary = "Tap Confirm",
                            rawArgsJson = "{}",
                            isSensitive = false,
                        ),
                        remoteDiffState = DiffUiState(),
                        remoteFiles = emptyList(),
                        remoteFilesLoading = false,
                        voiceState = VoiceModeUiState(),
                        voiceRecoveryBanner = null,
                        conversationId = "c1",
                        statusMessage = currentStatus,
                        onClearStatusMessage = {
                            clearedCount++
                            currentStatus = null
                        },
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
            ShadowLooper.idleMainLooper()
        }

        renderScreen()
        assertTrue("Expected error status to be latched and consumed", clearedCount >= 1)
        val textsAfterError = collectSemanticsNodes(activity).flatMap { it.allTextAndContentDescriptions() }
        assertTrue("Pinned error banner must remain visible", textsAfterError.contains("Export failed."))
        assertTrue("Error severity label must be visible", textsAfterError.contains("Error"))

        // Now deliver a transient status update -> pinned error must NOT be clobbered!
        currentStatus = "Message deleted."
        renderScreen()
        val textsAfterTransient = collectSemanticsNodes(activity).flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "Transient status update must not clobber pinned error banner",
            textsAfterTransient.contains("Export failed."),
        )
    }

    // --- UX-26: CodeFence Copy reset timing & scope guard ---

    @Test
    fun codeFenceCopyFeedbackResetsAfter2sAndGuardsCancelledJobs() = runTest {
        var copied = true
        var job: Job? = null

        job = launchCodeFenceCopyReset(scope = this, previousJob = job) {
            copied = false
        }
        advanceTimeBy(CODE_FENCE_COPY_RESET_DELAY_MS - 1L)
        runCurrent()
        assertTrue("Must remain Copied prior to 2000ms", copied)

        // Rapid second copy cancels previous timer and restarts 2000ms window.
        job = launchCodeFenceCopyReset(scope = this, previousJob = job) {
            copied = false
        }
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue("Second tap must not be prematurely reset by first timer", copied)

        advanceTimeBy(1_000L)
        runCurrent()
        assertFalse("Must reset to Copy after 2000ms from last copy", copied)

        // Cancelled job must not invoke callback.
        var resetCalledAfterCancel = false
        val cancelledJob = launchCodeFenceCopyReset(scope = this, previousJob = null) {
            resetCalledAfterCancel = true
        }
        cancelledJob.cancel()
        advanceTimeBy(CODE_FENCE_COPY_RESET_DELAY_MS + 500L)
        runCurrent()
        assertFalse("Cancelled timer must never fire reset", resetCalledAfterCancel)
    }

    // --- UX-27, UX-15, UX-16, UX-17, UX-25 ---

    @Test
    fun weekdayTargets48dpAt320dpAndHeadingsAndMcpCopyAndConnectionLabelsVerified() {
        // UX-17 textual labels
        assertEquals(
            "Connected",
            resolveChatConnectionStatusLabel(false, true, false, RemoteAttachMode.ACP_DIRECT, TransportState.Connected),
        )
        assertEquals(
            "Connection failed",
            resolveChatConnectionStatusLabel(false, true, false, RemoteAttachMode.ACP_DIRECT, TransportState.Error("timeout")),
        )
        assertEquals(
            "Reconnecting",
            resolveChatConnectionStatusLabel(false, true, true, RemoteAttachMode.ACP_DIRECT, TransportState.Disconnected),
        )
        assertEquals(
            "Detached",
            resolveChatConnectionStatusLabel(false, true, false, RemoteAttachMode.SERVER_DETACHED, TransportState.Disconnected),
        )
        assertTrue(
            formatRemoteHeaderSubtitle(
                isCloudMode = false,
                isProjectMode = true,
                projectHostLabel = "devbox",
                projectWorkspacePath = "/srv/repo",
                isReconnecting = false,
                projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                transportState = TransportState.Error("refused"),
            ).contains("Connection failed"),
        )
        assertEquals("Agynt · Active", formatLocalPersonaLabel("Agynt", runtimeAwake = true))
        assertEquals("Agynt · Standby", formatLocalPersonaLabel("Agynt", runtimeAwake = false))
        assertEquals("Muted", resolveVoiceStatusLabel(VoiceModeUiState(isActive = true, micMuted = true)))
        assertEquals("Error", resolveVoiceStatusLabel(VoiceModeUiState(isActive = true, errorMessage = "Mic busy")))
        assertEquals("Speaking", resolveVoiceStatusLabel(VoiceModeUiState(isActive = true, phase = VoiceModePhase.SPEAKING)))

        // UX-25 strings.xml presence
        val ctx = requireNotNull(app)
        assertEquals("Jump to latest", ctx.getString(R.string.chat_jump_to_latest))
        assertEquals("Error", ctx.getString(R.string.error_banner_prefix))
        assertTrue(ctx.getString(R.string.mcp_servers_subtitle).contains("0600"))

        // Render RoutineWeekdaySelectorRow (at 280dp sheet content width for 320dp screen),
        // MarkdownContent headings, CodeFenceCard, and ExternalMcpServersCard.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density
        val minPx = ROUTINE_WEEKDAY_MIN_TARGET_DP * density - 0.5f

        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.WARM_DAYLIGHT) {
                Box(modifier = Modifier.width(280.dp)) {
                    RoutineWeekdaySelectorRow(
                        selectedDays = setOf(DayOfWeek.MONDAY),
                        onToggleDay = { _, _ -> },
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val weekdayNodes = collectSemanticsNodes(activity)
        val dayNames = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        dayNames.forEach { dayName ->
            val node = weekdayNodes.firstOrNull { node ->
                node.config.getOrNullCompat(SemanticsProperties.ContentDescription)?.contains(dayName) == true
            } ?: error("Missing weekday semantics node for $dayName")
            assertTrue(
                "$dayName touch width ${node.boundsInRoot.width / density}dp < 48dp",
                node.boundsInRoot.width >= minPx,
            )
            assertTrue(
                "$dayName touch height ${node.boundsInRoot.height / density}dp < 48dp",
                node.boundsInRoot.height >= minPx,
            )
        }

        // Verify Markdown headings have Heading semantics + ExternalMcpServersCard copy & heading
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    MarkdownContent("# Section Heading\n\nSome paragraph.")
                    CodeFenceCard(language = "kotlin", code = "val x = 1")
                    ExternalMcpServersCard(
                        servers = listOf(
                            McpServerRecord(
                                serverId = "s1",
                                name = "GitHub",
                                transport = McpTransport.STREAMABLE_HTTP,
                                endpointUrl = "https://api.githubcopilot.com/mcp",
                                enabled = true,
                                createdAt = "2026-12-29T00:00:00Z",
                                updatedAt = "2026-12-29T00:00:00Z",
                            ),
                        ),
                        runtimeAwake = false,
                        configDirty = false,
                        testInProgress = false,
                        testResult = null,
                        onLoadSecret = { us.snakepit.agynt.security.StoredMcpSecret() },
                        onSaveServer = {},
                        onToggleEnabled = { _, _ -> },
                        onDeleteServer = {},
                        onTestConnection = {},
                        onClearTestResult = {},
                        onImportServers = {},
                        onReloadRuntime = {},
                    )
                    VoiceModeCallPanel(
                        voiceState = VoiceModeUiState(
                            isActive = true,
                            minimized = true,
                            micMuted = true,
                            elapsedSeconds = 12L,
                        ),
                        onToggleMicMuted = {},
                        onToggleAgentMuted = {},
                        onCycleSpeed = {},
                        onOpenVoicePicker = {},
                        onToggleMinimized = {},
                        onInterruptSpeaking = {},
                        onEndCall = {},
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val combinedNodes = collectSemanticsNodes(activity)
        val headings = combinedNodes.filter { it.config.contains(SemanticsProperties.Heading) }
            .flatMap { it.allTextAndContentDescriptions() }
        assertTrue("Markdown heading must have heading() semantics", headings.contains("Section Heading"))
        assertTrue("External MCP Servers title must have heading() semantics", headings.contains("External MCP Servers"))

        val allTexts = combinedNodes.flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "VoiceModeCallPanel must show explicit textual 'Muted' status alongside color",
            allTexts.any { it.contains("00:12 · Muted") },
        )
        assertTrue(
            "MCP subtitle must describe 0600 runtime mirroring while enabled",
            allTexts.any { it.contains("0600") && it.contains("while enabled") },
        )
        assertFalse(
            "Stale 'Tap to test' copy must not appear",
            allTexts.any { it.contains("Tap to test", ignoreCase = true) },
        )

        // UX-25: Verify Wave 4 strings.xml resources exist and resolve cleanly.
        assertEquals("Quick Note", ctx.getString(R.string.quick_note_title))
        assertEquals("Forget saved backup passphrase", ctx.getString(R.string.backup_forget_passphrase_action))
        assertEquals("Forget ntfy bearer token?", ctx.getString(R.string.mind_ntfy_forget_token_title))
        assertEquals("Hostname or IP", ctx.getString(R.string.projects_field_hostname))
    }

    @Test
    @Config(application = Application::class, sdk = [34], qualifiers = "w412dp-h3200dp")
    fun mindScreenExposesHeadingSemanticsOnScreenAndSectionTitles() {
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
        val sectionState = mutableStateOf(MindSection.MEMORY)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Box(modifier = Modifier.width(400.dp).height(3200.dp)) {
                    key(sectionState.value) {
                        MindScreen(
                            selectedSection = sectionState.value,
                            onSelectSection = { sectionState.value = it },
                            toolsState = MindToolsUiState(
                                runtimeAwake = true,
                                mcpPort = 18791,
                            ),
                            settingsState = MindSettingsUiState(
                                bootstrapState = readyState,
                                runtimeAwake = true,
                                themePreset = AgyntThemePreset.OBSIDIAN,
                                keepaliveEnabled = false,
                                idleTimeoutMinutes = 10,
                                backupUiState = BackupUiState(),
                            ),
                        )
                    }
                }
            }
        }
        ShadowLooper.idleMainLooper()

        val memoryNodes = collectSemanticsNodes(activity)
        val memoryTexts = memoryNodes.flatMap { it.allTextAndContentDescriptions() }
        val memoryHeadings = memoryNodes
            .filter { it.config.contains(SemanticsProperties.Heading) }
            .flatMap { it.allTextAndContentDescriptions() }
        assertTrue("Mind screen title must have heading() semantics", memoryHeadings.contains("Mind"))
        assertTrue(
            "Memory tab must render its dynamic subtitle",
            memoryTexts.contains(MindSection.MEMORY.subtitle),
        )
        assertTrue("Personal Memory must have heading() semantics", memoryHeadings.contains("Personal Memory"))
        assertTrue("Skills must have heading() semantics", memoryHeadings.contains("Skills"))
        assertTrue("Personas must have heading() semantics", memoryHeadings.contains("Personas"))
        assertFalse("Backup & Sync must be relocated out of Memory tab", memoryHeadings.contains("Backup & Sync"))

        sectionState.value = MindSection.INBOX
        repeat(3) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val inboxNodes = collectSemanticsNodes(activity)
        val inboxTexts = inboxNodes.flatMap { it.allTextAndContentDescriptions() }
        val inboxHeadings = inboxNodes
            .filter { it.config.contains(SemanticsProperties.Heading) }
            .flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "Inbox tab must render its dynamic subtitle",
            inboxTexts.contains(MindSection.INBOX.subtitle),
        )
        assertTrue("Scheduled Routines must have heading() semantics", inboxHeadings.contains("Scheduled Routines"))
        assertFalse(
            "Push Alerts must be relocated out of Inbox tab",
            inboxHeadings.contains("Push Alerts (ntfy)"),
        )

        sectionState.value = MindSection.TOOLS
        repeat(3) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val toolsNodes = collectSemanticsNodes(activity)
        val toolsTexts = toolsNodes.flatMap { it.allTextAndContentDescriptions() }
        val toolsHeadings = toolsNodes
            .filter { it.config.contains(SemanticsProperties.Heading) }
            .flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "Tools tab must render its dynamic subtitle",
            toolsTexts.contains(MindSection.TOOLS.subtitle),
        )
        assertTrue("Phone Tools must have heading() semantics", toolsHeadings.contains("Phone Tools"))

        sectionState.value = MindSection.SETTINGS
        repeat(3) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val settingsNodes = collectSemanticsNodes(activity)
        val settingsTexts = settingsNodes.flatMap { it.allTextAndContentDescriptions() }
        val settingsHeadingNodes = settingsNodes.filter { it.config.contains(SemanticsProperties.Heading) }
        val settingsHeadings = settingsHeadingNodes.flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "Settings tab must render its dynamic subtitle",
            settingsTexts.contains(MindSection.SETTINGS.subtitle),
        )
        val expectedSettingsOrder = listOf(
            "Appearance & Behavior",
            "Backup & Sync",
            "Push Alerts (ntfy)",
            "Assistant & Storage",
            "Account Quota",
        )
        expectedSettingsOrder.forEach { title ->
            assertTrue("$title must have heading() semantics in Settings", settingsHeadings.contains(title))
        }
        val headingTopByTitle = expectedSettingsOrder.associateWith { title ->
            settingsHeadingNodes.first { it.allTextAndContentDescriptions().contains(title) }.boundsInRoot.top
        }
        for (i in 0 until expectedSettingsOrder.lastIndex) {
            val currentTitle = expectedSettingsOrder[i]
            val nextTitle = expectedSettingsOrder[i + 1]
            assertTrue(
                "Expected '$currentTitle' (${headingTopByTitle[currentTitle]}) above '$nextTitle' (${headingTopByTitle[nextTitle]})",
                headingTopByTitle.getValue(currentTitle) < headingTopByTitle.getValue(nextTitle),
            )
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun assistantVersionSwitcherPillHiddenForSingleVersionAndMeets48dpTargetsForMultiVersion() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val switchedCalls = mutableListOf<Pair<String, Int>>()
        val itemsState = mutableStateOf<List<TimelineItem>>(
            listOf(
                TimelineItem.UserMessage(id = "u1", text = "Summarize SQLite WAL migration."),
                TimelineItem.AssistantMessage(id = "a1", text = "Single version reply."),
            ),
        )

        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatConsoleScreenContent(
                    bootstrapState = BootstrapState.Ready(
                        agyVersion = "1.0.0",
                        bootstrapElapsedMs = 100L,
                    ),
                    sessionState = SessionUiState(
                        title = "SQLite WAL migration",
                        items = itemsState.value,
                    ),
                    isProjectMode = false,
                    isCloudMode = false,
                    projectHostLabel = null,
                    projectWorkspacePath = null,
                    projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                    isReconnecting = false,
                    runtimeAwake = true,
                    bootstrapLogs = emptyList(),
                    pendingActionGuard = null,
                    remoteDiffState = DiffUiState(),
                    remoteFiles = emptyList(),
                    remoteFilesLoading = false,
                    voiceState = VoiceModeUiState(),
                    voiceRecoveryBanner = null,
                    conversationId = "c_ver_ui",
                    onSwitchAssistantVersion = { msgId, targetIdx ->
                        switchedCalls.add(msgId to targetIdx)
                    },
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
        repeat(3) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS) }

        // Single-version reply must NOT display the version switcher pill.
        val singleVersionLabels = collectSemanticsNodes(activity).flatMap { it.allTextAndContentDescriptions() }
        assertTrue("Expected single-version assistant text to render (labels=$singleVersionLabels)", singleVersionLabels.contains("Single version reply."))
        assertFalse("Single-version message must not show Previous version", singleVersionLabels.contains("Previous version"))
        assertFalse("Single-version message must not show Next version", singleVersionLabels.contains("Next version"))

        // Switch to a 2-version assistant message -> pill should appear with >= 48dp targets.
        val multiActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        multiActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatConsoleScreenContent(
                    bootstrapState = BootstrapState.Ready(
                        agyVersion = "1.0.0",
                        bootstrapElapsedMs = 100L,
                    ),
                    sessionState = SessionUiState(
                        title = "SQLite WAL migration",
                        items = listOf(
                            TimelineItem.UserMessage(id = "u1", text = "Summarize SQLite WAL migration."),
                            TimelineItem.AssistantMessage(
                                id = "a2",
                                text = "Second version reply.",
                                versionGroupId = "vg_a1",
                                versionIndex = 2,
                                versionCount = 2,
                            ),
                        ),
                    ),
                    isProjectMode = false,
                    isCloudMode = false,
                    projectHostLabel = null,
                    projectWorkspacePath = null,
                    projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                    isReconnecting = false,
                    runtimeAwake = true,
                    bootstrapLogs = emptyList(),
                    pendingActionGuard = null,
                    remoteDiffState = DiffUiState(),
                    remoteFiles = emptyList(),
                    remoteFilesLoading = false,
                    voiceState = VoiceModeUiState(),
                    voiceRecoveryBanner = null,
                    conversationId = "c_ver_ui",
                    onSwitchAssistantVersion = { msgId, targetIdx ->
                        switchedCalls.add(msgId to targetIdx)
                    },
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
        repeat(3) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS) }

        val density = multiActivity.resources.displayMetrics.density
        val minTargetPx = 48f * density - 0.5f
        val multiNodes = collectSemanticsNodes(multiActivity, mergingEnabled = true)
        val multiLabels = multiNodes.flatMap { it.allTextAndContentDescriptions() }
        assertTrue(
            "Expected version counter '2 / 2' to be visible (labels=$multiLabels)",
            multiLabels.contains("2 / 2"),
        )

        val prevNode = multiNodes.firstOrNull { node ->
            node.allTextAndContentDescriptions().contains("Previous version") &&
                node.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        val nextNode = multiNodes.firstOrNull { node ->
            node.allTextAndContentDescriptions().contains("Next version") &&
                node.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        assertTrue("Previous version button must exist", prevNode != null)
        assertTrue("Next version button must exist", nextNode != null)
        assertTrue(
            "Previous version button width must be >= 48dp (was ${prevNode!!.boundsInRoot.width / density}dp)",
            prevNode.boundsInRoot.width >= minTargetPx && prevNode.boundsInRoot.height >= minTargetPx,
        )
        assertTrue(
            "Next version button width must be >= 48dp (was ${nextNode!!.boundsInRoot.width / density}dp)",
            nextNode.boundsInRoot.width >= minTargetPx && nextNode.boundsInRoot.height >= minTargetPx,
        )

        // Clicking Previous version invokes onSwitchAssistantVersion("a2", 1).
        prevNode.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action?.invoke()
        assertEquals(listOf("a2" to 1), switchedCalls)
    }

    @Test
    @Config(application = Application::class, sdk = [34], qualifiers = "w412dp-h900dp")
    fun voiceModePanelRespectsReducedMotionAndPauseAnimationToggle() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val originalScale = Settings.Global.getFloat(
            ctx.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        try {
            // Part A: System reduced motion (ANIMATOR_DURATION_SCALE == 0f) freezes equalizer bars and hides pause toggle.
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            val reducedBarSnapshots = mutableListOf<List<Float>>()
            onVoiceEqualizerBarHeightsForTest = { reducedBarSnapshots.add(it) }

            val reducedController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                reducedController.get().setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        VoiceModeCallPanel(
                            voiceState = VoiceModeUiState(
                                isActive = true,
                                minimized = false,
                                phase = VoiceModePhase.SPEAKING,
                                lastSpokenReply = "Reading status update.",
                            ),
                            onToggleMicMuted = {},
                            onToggleAgentMuted = {},
                            onCycleSpeed = {},
                            onOpenVoicePicker = {},
                            onToggleMinimized = {},
                            onInterruptSpeaking = {},
                            onEndCall = {},
                        )
                    }
                }
                repeat(5) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS) }

                assertTrue("Expected static equalizer bars under reduced motion", reducedBarSnapshots.isNotEmpty())
                assertEquals(
                    "Equalizer bars must remain static under ANIMATOR_DURATION_SCALE = 0f",
                    1,
                    reducedBarSnapshots.distinct().size,
                )
                val maxReducedBar = reducedBarSnapshots.last().maxOrNull() ?: 0f
                assertEquals(6f + 22f * 0.5f, maxReducedBar, 0.05f)

                val reducedLabels = collectSemanticsNodes(reducedController.get(), mergingEnabled = true)
                    .flatMap { it.allTextAndContentDescriptions() }
                assertFalse(
                    "Pause animation button should be hidden when system reduced motion is active",
                    reducedLabels.contains("Pause animation"),
                )
                assertFalse(
                    "Resume animation button should be hidden when system reduced motion is active",
                    reducedLabels.contains("Resume animation"),
                )
            } finally {
                reducedController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }

            // Part B: Normal motion exposes 48dp Pause/Resume animation toggle that freezes and resumes equalizer bars.
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            val rmsFlow = MutableStateFlow(0f)
            val barSnapshots = mutableListOf<List<Float>>()
            onVoiceEqualizerBarHeightsForTest = { barSnapshots.add(it) }

            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                val activity = controller.get()
                val density = activity.resources.displayMetrics.density
                val minTargetPx = 48f * density - 0.5f

                activity.setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        VoiceModeCallPanel(
                            voiceState = VoiceModeUiState(
                                isActive = true,
                                minimized = false,
                                micMuted = false,
                                phase = VoiceModePhase.LISTENING,
                            ),
                            voiceRmsLevelFlow = rmsFlow,
                            onToggleMicMuted = {},
                            onToggleAgentMuted = {},
                            onCycleSpeed = {},
                            onOpenVoicePicker = {},
                            onToggleMinimized = {},
                            onInterruptSpeaking = {},
                            onEndCall = {},
                        )
                    }
                }
                repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }

                val pauseNode = collectSemanticsNodes(activity, mergingEnabled = true).firstOrNull { node ->
                    node.allTextAndContentDescriptions().contains("Pause animation")
                } ?: error("Expected 'Pause animation' VoiceControlCircle button")
                assertEquals(Role.Button, pauseNode.config.getOrNullCompat(SemanticsProperties.Role))
                assertTrue(pauseNode.config.contains(SemanticsActions.OnClick))
                assertTrue(
                    "Pause animation target must be >= 48dp (was ${pauseNode.boundsInRoot.width / density}x${pauseNode.boundsInRoot.height / density}dp)",
                    pauseNode.boundsInRoot.width >= minTargetPx && pauseNode.boundsInRoot.height >= minTargetPx,
                )

                // Pause animation and raise RMS -> bars must stay calm and static.
                pauseNode.config[SemanticsActions.OnClick].action?.invoke()
                repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }
                barSnapshots.clear()
                rmsFlow.value = 1.0f
                repeat(10) { ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS) }

                val resumeNode = collectSemanticsNodes(activity, mergingEnabled = true).firstOrNull { node ->
                    node.allTextAndContentDescriptions().contains("Resume animation")
                } ?: error("Expected 'Resume animation' button after pausing")
                assertEquals(Role.Button, resumeNode.config.getOrNullCompat(SemanticsProperties.Role))
                assertTrue(
                    "Resume animation target must be >= 48dp",
                    resumeNode.boundsInRoot.width >= minTargetPx && resumeNode.boundsInRoot.height >= minTargetPx,
                )
                assertTrue(
                    "Equalizer bars must not animate on RMS changes while paused (snapshots=$barSnapshots)",
                    barSnapshots.isEmpty(),
                )

                // Resume animation -> bars respond to RMS level again.
                resumeNode.config[SemanticsActions.OnClick].action?.invoke()
                repeat(15) { ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS) }
                val resumedMaxBar = barSnapshots.lastOrNull()?.maxOrNull() ?: 0f
                assertTrue(
                    "Expected equalizer bars to resume animating with RMS=1.0 (resumedMaxBar=$resumedMaxBar)",
                    resumedMaxBar > 20f,
                )
            } finally {
                controller.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            onVoiceEqualizerBarHeightsForTest = null
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }

    @Test
    @Config(application = Application::class, sdk = [34], qualifiers = "w412dp-h900dp")
    fun voiceModePanelSpeakerHeaderClickableOnlyDuringSpeaking() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val originalScale = Settings.Global.getFloat(
            ctx.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            // Non-speaking phases (LISTENING and PROCESSING) must NOT expose click/button/disabled semantics on speaker header.
            listOf(
                VoiceModePhase.LISTENING to "Listening · 00:05",
                VoiceModePhase.PROCESSING to "Thinking · 00:05",
            ).forEach { (phase, expectedHeaderText) ->
                val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
                try {
                    controller.get().setContent {
                        AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                            VoiceModeCallPanel(
                                voiceState = VoiceModeUiState(
                                    isActive = true,
                                    minimized = false,
                                    phase = phase,
                                    elapsedSeconds = 5L,
                                ),
                                onToggleMicMuted = {},
                                onToggleAgentMuted = {},
                                onCycleSpeed = {},
                                onOpenVoicePicker = {},
                                onToggleMinimized = {},
                                onInterruptSpeaking = {},
                                onEndCall = {},
                            )
                        }
                    }
                    repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }

                    val headerNode = collectSemanticsNodes(controller.get(), mergingEnabled = true).firstOrNull { node ->
                        node.allTextAndContentDescriptions().any { it.contains(expectedHeaderText) }
                    } ?: error("Expected speaker header node containing '$expectedHeaderText'")

                    assertFalse(
                        "Speaker header in $phase must not expose OnClick action",
                        headerNode.config.contains(SemanticsActions.OnClick),
                    )
                    assertEquals(
                        "Speaker header in $phase must not expose Role.Button",
                        null,
                        headerNode.config.getOrNullCompat(SemanticsProperties.Role),
                    )
                    assertFalse(
                        "Speaker header in $phase must not expose Disabled semantics",
                        headerNode.config.contains(SemanticsProperties.Disabled),
                    )
                } finally {
                    controller.pause().stop().destroy()
                    ShadowLooper.idleMainLooper()
                }
            }

            // SPEAKING phase exposes active Role.Button + OnClick("Tap to interrupt") >= 48dp.
            var interruptCount = 0
            val speakingController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                val activity = speakingController.get()
                val density = activity.resources.displayMetrics.density
                val minTargetPx = 48f * density - 0.5f

                activity.setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        VoiceModeCallPanel(
                            voiceState = VoiceModeUiState(
                                isActive = true,
                                minimized = false,
                                phase = VoiceModePhase.SPEAKING,
                                elapsedSeconds = 5L,
                                lastSpokenReply = "Speaking reply.",
                            ),
                            onToggleMicMuted = {},
                            onToggleAgentMuted = {},
                            onCycleSpeed = {},
                            onOpenVoicePicker = {},
                            onToggleMinimized = {},
                            onInterruptSpeaking = { interruptCount++ },
                            onEndCall = {},
                        )
                    }
                }
                repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }

                val headerNode = collectSemanticsNodes(activity, mergingEnabled = true).firstOrNull { node ->
                    node.allTextAndContentDescriptions().any { it.contains("Speaking · 00:05") }
                } ?: error("Expected speaker header node containing 'Speaking · 00:05'")

                assertEquals(Role.Button, headerNode.config.getOrNullCompat(SemanticsProperties.Role))
                assertFalse(headerNode.config.contains(SemanticsProperties.Disabled))
                val clickAction = headerNode.config.getOrNullCompat(SemanticsActions.OnClick)
                    ?: error("Expected OnClick action on speaker header during SPEAKING")
                assertEquals("Tap to interrupt", clickAction.label)
                assertTrue(
                    "Speaker header touch height must be >= 48dp (was ${headerNode.boundsInRoot.height / density}dp)",
                    headerNode.boundsInRoot.height >= minTargetPx,
                )

                clickAction.action?.invoke()
                assertEquals(1, interruptCount)
            } finally {
                speakingController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }

    @Test
    @Config(application = Application::class, sdk = [34], qualifiers = "w412dp-h900dp")
    fun voiceModePanelBriefingQueueUses48dpInterruptButtonAndNonClickableSummary() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val originalScale = Settings.Global.getFloat(
            ctx.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val briefing = VoiceBriefingQueueState(
            items = listOf(
                VoiceBriefingItem(
                    itemId = "b1",
                    title = "Morning Brief",
                    summaryMarkdown = "CI is green and 2 PRs are ready.",
                    spokenSummary = "CI is green and 2 PRs are ready.",
                ),
            ),
        )
        try {
            var interruptCount = 0
            val speakingController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                val activity = speakingController.get()
                val density = activity.resources.displayMetrics.density
                val minTargetPx = 48f * density - 0.5f

                activity.setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        VoiceModeCallPanel(
                            voiceState = VoiceModeUiState(
                                isActive = true,
                                minimized = false,
                                phase = VoiceModePhase.SPEAKING,
                                briefingQueue = briefing,
                            ),
                            onToggleMicMuted = {},
                            onToggleAgentMuted = {},
                            onCycleSpeed = {},
                            onOpenVoicePicker = {},
                            onToggleMinimized = {},
                            onInterruptSpeaking = { interruptCount++ },
                            onEndCall = {},
                        )
                    }
                }
                repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }

                val nodes = collectSemanticsNodes(activity, mergingEnabled = true)
                val summaryNode = nodes.firstOrNull { node ->
                    node.allTextAndContentDescriptions().any { it.contains("CI is green and 2 PRs are ready.") }
                } ?: error("Expected briefing summary text node")
                assertFalse(
                    "Briefing summary row must not be clickable",
                    summaryNode.config.contains(SemanticsActions.OnClick),
                )
                assertEquals(
                    "Briefing summary row must not expose Role.Button",
                    null,
                    summaryNode.config.getOrNullCompat(SemanticsProperties.Role),
                )

                val interruptBtn = nodes.firstOrNull { node ->
                    node.allTextAndContentDescriptions().contains("Tap to interrupt") &&
                        node.config.contains(SemanticsActions.OnClick)
                } ?: error("Expected VoiceInterruptButton in briefing queue SPEAKING state")
                assertEquals(Role.Button, interruptBtn.config.getOrNullCompat(SemanticsProperties.Role))
                assertTrue(
                    "Briefing VoiceInterruptButton must meet 48dp touch target (was ${interruptBtn.boundsInRoot.width / density}x${interruptBtn.boundsInRoot.height / density}dp)",
                    interruptBtn.boundsInRoot.width >= minTargetPx && interruptBtn.boundsInRoot.height >= minTargetPx,
                )

                interruptBtn.config[SemanticsActions.OnClick].action?.invoke()
                assertEquals(1, interruptCount)
            } finally {
                speakingController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }

            // Outside SPEAKING (LISTENING), briefing summary stays non-clickable and VoiceInterruptButton is absent.
            val listeningController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                listeningController.get().setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        VoiceModeCallPanel(
                            voiceState = VoiceModeUiState(
                                isActive = true,
                                minimized = false,
                                phase = VoiceModePhase.LISTENING,
                                briefingQueue = briefing,
                            ),
                            onToggleMicMuted = {},
                            onToggleAgentMuted = {},
                            onCycleSpeed = {},
                            onOpenVoicePicker = {},
                            onToggleMinimized = {},
                            onInterruptSpeaking = {},
                            onEndCall = {},
                        )
                    }
                }
                repeat(3) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }

                val listeningNodes = collectSemanticsNodes(listeningController.get(), mergingEnabled = true)
                val interruptBtns = listeningNodes.filter { node ->
                    node.allTextAndContentDescriptions().contains("Tap to interrupt")
                }
                assertTrue("VoiceInterruptButton must not render in briefing LISTENING state", interruptBtns.isEmpty())
            } finally {
                listeningController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }
}
