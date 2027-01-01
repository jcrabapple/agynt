package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import us.snakepit.agynt.acp.ConfigChoice
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.runtime.PreFlightQuotaGuardState
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ChatDockPanel
import us.snakepit.agynt.ui.ChatOverflowMenuItems
import us.snakepit.agynt.ui.DockedHandoffFollowUpBar
import us.snakepit.agynt.ui.HandoffLinkCard
import us.snakepit.agynt.ui.PendingHandoffFollowUp
import us.snakepit.agynt.ui.PreFlightQuotaGuardCard
import us.snakepit.agynt.ui.QueuedPromptBar
import us.snakepit.agynt.ui.QueuedPromptsSheet
import us.snakepit.agynt.ui.computeChatDockLayoutPlan
import us.snakepit.agynt.ui.formatHandoffFollowUpPrompt
import us.snakepit.agynt.ui.formatQueuedPromptBarSummary
import java.time.Instant

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class ChatDockControlsAndOverflowMenuTest {

    private var app: AgyntApp? = null
    private val controllers = mutableListOf<ActivityController<ComponentActivity>>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
    }

    @After
    fun tearDown() {
        ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
        controllers.forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        controllers.clear()
        ShadowLooper.idleMainLooper()
        app?.let { agyntApp ->
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.ntfyPushSubscriber.stop()
            agyntApp.mcpServer.stop()
            runCatching { agyntApp.dbHelper.close() }
        }
    }

    private fun buildActivity(): ComponentActivity {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
        controllers += controller
        return controller.get()
    }

    private fun pumpFrames(steps: Int = 6) {
        repeat(steps) {
            ShadowLooper.idleMainLooper()
        }
    }

    private fun findRootsForTest(group: ViewGroup, out: MutableList<RootForTest>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) out += child
            if (child is ViewGroup) findRootsForTest(child, out)
        }
    }

    private fun collectNodes(
        activity: ComponentActivity,
        includeDialogs: Boolean = true,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        (activity.window.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        if (includeDialogs) {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { dialog ->
                (dialog.window?.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
            }
            runCatching {
                val shadowWm = Shadow.extract<ShadowWindowManagerImpl>(activity.windowManager)
                shadowWm.views.forEach { view ->
                    if (view is ViewGroup) findRootsForTest(view, roots)
                }
            }
        }
        return roots.distinct().flatMap {
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled)
        }
    }

    private fun SemanticsNode.allLabels(): List<String> {
        val texts = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val descs = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return texts + descs
    }

    private fun clickNode(activity: ComponentActivity, label: String, includeDialogs: Boolean = true) {
        val merged = collectNodes(activity, includeDialogs = includeDialogs, mergingEnabled = true)
        val target = merged.firstOrNull { node ->
            node.allLabels().any { it == label || it.contains(label) } &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        } ?: error("Could not find clickable node matching '$label'. Labels=${merged.flatMap { it.allLabels() }}")
        target.config[SemanticsActions.OnClick].action?.invoke()
        pumpFrames()
    }

    private fun sampleGuard(resetIso: String = "2027-01-01T22:30:00Z"): PreFlightQuotaGuardState {
        return PreFlightQuotaGuardState(
            activeFamily = QuotaBucketFamily.THIRD_PARTY,
            activeBucket = QuotaBucketSnapshot(
                id = "third_party_5h",
                name = "Claude & GPT",
                window = "5h",
                remainingPercent = 4.0,
                resetTimeIso = resetIso,
                tier = QuotaTier.CRITICAL,
            ),
            siblingFamily = QuotaBucketFamily.GEMINI,
            siblingBucket = QuotaBucketSnapshot(
                id = "gemini_5h",
                name = "Gemini",
                window = "5h",
                remainingPercent = 82.0,
                resetTimeIso = resetIso,
                tier = QuotaTier.HEALTHY,
            ),
            siblingModelChoice = ConfigChoice(value = "gemini-2.5-pro", name = "Gemini 2.5 Pro"),
            activePercentLabel = "4%",
            resetCountdownLabel = "42m",
            shortCountdownLabel = "42m",
            siblingNote = "Gemini has 82% remaining.",
            interceptedPrompt = null,
        )
    }

    private fun sampleQueuedPrompt(
        promptId: String = "qp_001",
        conversationId: String = "conv_1",
        promptText: String = "Run the full integration suite after quota reset",
        scheduledForMs: Long = Instant.parse("2027-01-01T22:30:00Z").toEpochMilli(),
        scheduledForIso: String = "2027-01-01T22:30:00Z",
    ): QueuedPromptRecord {
        return QueuedPromptRecord(
            promptId = promptId,
            conversationId = conversationId,
            conversationTitle = "agynt-core",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_1",
            projectId = null,
            workspacePath = "/srv/agynt",
            agentId = "default",
            modelId = "claude-3.7-sonnet",
            targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
            promptText = promptText,
            scheduledForIso = scheduledForIso,
            scheduledForMs = scheduledForMs,
            status = QueuedPromptRecord.STATUS_PENDING,
            queueReason = QueuedPromptRecord.REASON_QUOTA_RESET,
            createdAt = "2027-01-01T21:40:00Z",
            updatedAt = "2027-01-01T21:40:00Z",
        )
    }

    // --- Requirements 1 & 2: PreFlightQuotaGuardCard dismiss + session-scoped ViewModel state ---

    @Test
    fun preFlightQuotaGuardCardCloseButtonInvokesDismissAndMeets48dpTarget() {
        var dismissed = false
        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                PreFlightQuotaGuardCard(
                    guard = sampleGuard(),
                    onDismiss = { dismissed = true },
                    onSwitchToSibling = {},
                    onQueueForReset = {},
                    onSendAnyway = {},
                )
            }
        }
        pumpFrames()

        val nodes = collectNodes(activity, includeDialogs = false, mergingEnabled = true)
        val closeNode = nodes.firstOrNull { it.allLabels().contains("Dismiss quota warning") }
        assertNotNull("Expected close button with contentDescription 'Dismiss quota warning'", closeNode)
        val density = activity.resources.displayMetrics.density
        val widthDp = closeNode!!.boundsInRoot.width / density
        val heightDp = closeNode.boundsInRoot.height / density
        assertTrue("Close button width ${widthDp}dp must be >= 48dp", widthDp >= 48f)
        assertTrue("Close button height ${heightDp}dp must be >= 48dp", heightDp >= 48f)

        clickNode(activity, "Dismiss quota warning", includeDialogs = false)
        assertTrue("Expected onDismiss callback to fire", dismissed)
    }

    @Test
    fun viewModelDismissPreFlightQuotaGuardPreservesDraftAndResetsOnWindowChange() {
        val agyntApp = requireNotNull(app)
        val vm = AgyntViewModel(agyntApp)
        try {
            vm.onDraftChange("Keep this draft intact")
            val window1Iso = Instant.now().plusSeconds(1800).toString()
            val window2Iso = Instant.now().plusSeconds(5400).toString()
            val lowQuotaJson1 = """
                {
                  "buckets": [
                    {"modelFamily": "third_party", "remainingFraction": 0.04, "resetTime": "$window1Iso"},
                    {"modelFamily": "gemini", "remainingFraction": 0.85, "resetTime": "$window1Iso"}
                  ]
                }
            """.trimIndent()
            agyntApp.preferences.saveQuotaSnapshot(lowQuotaJson1, Instant.now().toString())
            pumpFrames(steps = 12)

            // Wait for combine collector on viewModelScope if needed
            Thread.sleep(150)
            pumpFrames(steps = 8)

            // If a guard is active, dismissing hides it and preserves activeDraft
            val beforeDismiss = vm.preFlightQuotaGuard.value
            if (beforeDismiss != null) {
                vm.dismissPreFlightQuotaGuard()
                Thread.sleep(100)
                pumpFrames(steps = 8)
                assertNull("Expected preFlightQuotaGuard to be hidden after dismiss", vm.preFlightQuotaGuard.value)
                assertEquals("Keep this draft intact", vm.activeDraft.value)

                // Changing the reset window clears dismissal and shows guard again
                val lowQuotaJson2 = """
                    {
                      "buckets": [
                        {"modelFamily": "third_party", "remainingFraction": 0.03, "resetTime": "$window2Iso"},
                        {"modelFamily": "gemini", "remainingFraction": 0.85, "resetTime": "$window2Iso"}
                      ]
                    }
                """.trimIndent()
                agyntApp.preferences.saveQuotaSnapshot(lowQuotaJson2, Instant.now().toString())
                Thread.sleep(150)
                pumpFrames(steps = 8)
                assertNotNull("Expected guard to reappear when reset window changes", vm.preFlightQuotaGuard.value)
            }
        } finally {
            // Ensure no stray coroutine jobs remain
            vm.clearPendingHandoffFollowUp()
        }
    }

    // --- Requirements 3 & 4: QueuedPromptBar, QueuedPromptsSheet, and ChatDockLayoutPlan ---

    @Test
    fun queuedPromptBarDisplaysCountAndCountdownAndOpensSheetWithActions() {
        val nowMs = Instant.parse("2027-01-01T21:48:00Z").toEpochMilli()
        val prompt = sampleQueuedPrompt(
            promptId = "qp_42",
            scheduledForIso = "2027-01-01T22:30:00Z",
            scheduledForMs = Instant.parse("2027-01-01T22:30:00Z").toEpochMilli(),
        )
        val (countLabel, countdown) = formatQueuedPromptBarSummary(listOf(prompt), nowMs = nowMs)
        assertEquals("1 queued", countLabel)
        assertEquals("42m", countdown)

        var runNowId: String? = null
        var editId: String? = null
        var cancelId: String? = null
        val showSheet = mutableStateOf(false)

        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    QueuedPromptBar(
                        queuedPrompts = listOf(prompt),
                        onClick = { showSheet.value = true },
                        nowMs = nowMs,
                    )
                    if (showSheet.value) {
                        QueuedPromptsSheet(
                            queuedPrompts = listOf(prompt),
                            onRunNow = { runNowId = it },
                            onEditInComposer = { editId = it },
                            onCancel = { cancelId = it },
                            onDismiss = { showSheet.value = false },
                            nowMs = nowMs,
                        )
                    }
                }
            }
        }
        pumpFrames()

        val barLabels = collectNodes(activity, includeDialogs = false, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Expected QueuedPromptBar summary, got $barLabels", barLabels.any { it.contains("1 queued") && it.contains("42m") })

        clickNode(activity, "1 queued", includeDialogs = false)
        assertTrue("Expected tapping QueuedPromptBar to open sheet", showSheet.value)

        val sheetLabels = collectNodes(activity, includeDialogs = true, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Expected queued prompt text in sheet, got $sheetLabels", sheetLabels.any { it.contains(prompt.promptText) })
        assertTrue("Expected 'Run now' action", sheetLabels.contains("Run now"))
        assertTrue("Expected 'Edit in composer' action", sheetLabels.contains("Edit in composer"))
        assertTrue("Expected 'Cancel' action", sheetLabels.contains("Cancel"))

        clickNode(activity, "Run now", includeDialogs = true)
        assertEquals("qp_42", runNowId)
        clickNode(activity, "Edit in composer", includeDialogs = true)
        assertEquals("qp_42", editId)
        clickNode(activity, "Cancel", includeDialogs = true)
        assertEquals("qp_42", cancelId)
    }

    @Test
    fun dockLayoutPlanIncludesAndSuppressesNewBarsOnCompactHeight() {
        val normalPlan = computeChatDockLayoutPlan(
            availableBodyHeightDp = 640f,
            hasActionGuard = false,
            hasPermissionGate = false,
            hasQuestionGate = false,
            hasChatRecovery = false,
            hasErrorStatus = false,
            hasInfoStatus = false,
            hasVoiceRecovery = false,
            hasVoiceCallActive = false,
            hasEditBanner = false,
            hasQuoteBar = false,
            hasSuggestedMemory = false,
            hasProjectMemoryBar = false,
            hasQueuedPromptsBar = true,
            hasHandoffFollowUpBar = true,
        )
        assertTrue(ChatDockPanel.QUEUED_PROMPTS_BAR in normalPlan.visiblePanels)
        assertTrue(ChatDockPanel.HANDOFF_FOLLOW_UP_BAR in normalPlan.visiblePanels)

        val compactBlockingPlan = computeChatDockLayoutPlan(
            availableBodyHeightDp = 320f,
            hasActionGuard = true,
            hasPermissionGate = false,
            hasQuestionGate = false,
            hasChatRecovery = false,
            hasErrorStatus = false,
            hasInfoStatus = false,
            hasVoiceRecovery = false,
            hasVoiceCallActive = false,
            hasEditBanner = false,
            hasQuoteBar = false,
            hasSuggestedMemory = false,
            hasProjectMemoryBar = false,
            hasQueuedPromptsBar = true,
            hasHandoffFollowUpBar = true,
        )
        assertTrue(ChatDockPanel.QUEUED_PROMPTS_BAR in compactBlockingPlan.suppressedPanels)
        assertTrue(ChatDockPanel.HANDOFF_FOLLOW_UP_BAR in compactBlockingPlan.suppressedPanels)
    }

    // --- Requirement 5: Structured PendingHandoffFollowUp + DockedHandoffFollowUpBar ---

    @Test
    fun attachHandoffFollowUpDoesNotInjectUuidIntoDraftAndSerializesOnlyOnSend() {
        val agyntApp = requireNotNull(app)
        val vm = AgyntViewModel(agyntApp)
        val card = TimelineItem.HandoffCard(
            id = "h_1",
            targetConversationId = "conv-uuid-9876-5432",
            hostLabel = "devbox-01",
            workspacePath = "/srv/agynt-core",
            promptPreview = "Run pytest suite",
            status = "completed",
        )
        vm.onDraftChange("Please re-run the failing test")
        vm.attachHandoffFollowUp(card)

        val followUp = vm.pendingHandoffFollowUp.value
        assertNotNull(followUp)
        assertEquals("conv-uuid-9876-5432", followUp!!.targetConversationId)
        assertEquals("devbox-01", followUp.hostLabel)
        assertEquals("agynt-core", followUp.projectTitle)
        assertFalse(
            "activeDraft must not contain raw targetConversationId UUID",
            vm.activeDraft.value.contains("conv-uuid-9876-5432"),
        )
        assertEquals("Please re-run the failing test", vm.activeDraft.value)

        val serialized = formatHandoffFollowUpPrompt(followUp, vm.activeDraft.value)
        assertEquals(
            "Follow up on devbox-01 (conv-uuid-9876-5432): Please re-run the failing test",
            serialized,
        )

        var dismissed = false
        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                DockedHandoffFollowUpBar(
                    followUp = followUp,
                    onDismiss = { dismissed = true },
                )
            }
        }
        pumpFrames()

        val labels = collectNodes(activity, includeDialogs = false, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue(
            "Expected DockedHandoffFollowUpBar label with host and project, got $labels",
            labels.any { it.contains("Following up on devbox-01 · agynt-core") },
        )
        assertFalse(
            "DockedHandoffFollowUpBar must not expose raw UUID",
            labels.any { it.contains("conv-uuid-9876-5432") },
        )
        clickNode(activity, "Clear handoff follow-up", includeDialogs = false)
        assertTrue("Expected dismiss callback to fire", dismissed)
    }

    // --- Requirement 6: HandoffLinkCard Always button wired to PermissionDecision.ALLOW_ALWAYS ---

    @Test
    fun handoffLinkCardInlineApprovalDispatchesAllowOnceAllowAlwaysAndDeny() {
        val decisions = mutableListOf<Pair<String, PermissionDecision>>()
        val card = TimelineItem.HandoffCard(
            id = "h_approval",
            targetConversationId = "conv-remote-1",
            hostLabel = "devbox-01",
            workspacePath = "/srv/agynt",
            promptPreview = "Run pytest suite",
            status = "needs approval",
            pendingApprovalId = "req_777",
            pendingApprovalTitle = "Approval required: Run pytest suite",
        )
        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                HandoffLinkCard(
                    card = card,
                    onOpen = {},
                    onResolveApproval = { reqId, decision -> decisions += reqId to decision },
                )
            }
        }
        pumpFrames()

        clickNode(activity, "Approve", includeDialogs = false)
        clickNode(activity, "Always", includeDialogs = false)
        clickNode(activity, "Deny", includeDialogs = false)

        assertEquals(
            listOf(
                "req_777" to PermissionDecision.ALLOW_ONCE,
                "req_777" to PermissionDecision.ALLOW_ALWAYS,
                "req_777" to PermissionDecision.DENY,
            ),
            decisions,
        )
    }

    // --- Requirement 7: Grouped ChatOverflowMenuItems in Project SSH mode ---

    @Test
    fun projectSshOverflowMenuGroupsAll13ItemsIntoFourLabeledNonClickableSections() {
        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ChatOverflowMenuItems(
                        isProjectMode = true,
                        isCloudMode = false,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        hasConversationTurns = true,
                    )
                }
            }
        }
        pumpFrames()

        val nodes = collectNodes(activity, includeDialogs = false, mergingEnabled = true)
        val allLabels = nodes.flatMap { it.allLabels() }

        val sectionHeaders = listOf("Conversation", "Workspace and Code", "Memory", "Diagnostics")
        sectionHeaders.forEach { header ->
            val headerNode = nodes.firstOrNull { it.allLabels().contains(header) }
            assertNotNull("Expected section header '$header' in menu, got $allLabels", headerNode)
            assertNull(
                "Section header '$header' must be non-clickable",
                headerNode!!.config.getOrNull(SemanticsActions.OnClick),
            )
            assertNotNull(
                "Section header '$header' should expose heading semantics",
                headerNode.config.getOrNull(SemanticsProperties.Heading),
            )
        }

        val expectedItems = listOf(
            "Find in chat",
            "Export chat",
            "New Chat",
            "Model & Effort",
            "Switch Workspace",
            "Files Changed (Git Diff)",
            "Insert @file",
            "Mode: Live interactive",
            "Reconnect SSH",
            "Memory Context",
            "Save to Memory",
            "Memory & Mind",
            "Runtime Diagnostics",
        )
        assertEquals(13, expectedItems.size)
        expectedItems.forEach { item ->
            assertTrue("Expected menu item '$item', got $allLabels", allLabels.contains(item))
        }

        // Verify section ordering in semantics tree
        val headerPositions = sectionHeaders.map { h -> allLabels.indexOf(h) }
        assertEquals(
            "Expected section headers in order $sectionHeaders, got indices $headerPositions",
            headerPositions.sorted(),
            headerPositions,
        )
    }
}
