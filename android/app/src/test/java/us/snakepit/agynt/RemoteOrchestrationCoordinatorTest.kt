package us.snakepit.agynt

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.orchestration.RemoteOrchestrationUiBridge
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ChatDisplayEntry
import us.snakepit.agynt.ui.ChatFindEngine
import us.snakepit.agynt.ui.groupChatTimeline
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class RemoteOrchestrationCoordinatorTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.remoteOrchestrationCoordinator.remoteTransportFactory = null
        app.remoteOrchestrationCoordinator.cloudTransportFactory = null
        app.remoteOrchestrationCoordinator.headlessSynthesizer = null
    }

    @After
    fun tearDown() {
        app.remoteOrchestrationCoordinator.remoteTransportFactory = null
        app.remoteOrchestrationCoordinator.cloudTransportFactory = null
        app.remoteOrchestrationCoordinator.headlessSynthesizer = null
        app.remoteOrchestrationCoordinator.teardownRemoteHandles(
            app.remoteOrchestrationCoordinator.pool.removeAll(),
        )
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private fun newViewModel(): Pair<AgyntViewModel, ViewModelStore> {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(app, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
    }

    private fun seedSshHost(hostId: String = "host_ssh_1", label: String = "studio-mac"): RemoteHostRecord {
        val host = RemoteHostRecord(
            hostId = hostId,
            label = label,
            hostname = "10.0.0.10",
            port = 22,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            defaultWorkspace = "/workspace/backend",
            createdAt = "2026-01-01T00:00:00Z",
        )
        app.remoteHostStore.upsertHost(host)
        return host
    }

    private fun seedCloudProject(
        projectId: String = "proj_cloud_1",
        label: String = "Agynt Cloud",
        workspacePath: String = "agynt/main",
    ): PinnedProjectRecord {
        val project = PinnedProjectRecord(
            projectId = projectId,
            hostId = null,
            label = label,
            workspacePath = workspacePath,
            targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
            lastUsedAt = "2026-01-01T00:00:00Z",
        )
        app.remoteHostStore.upsertProject(project)
        return project
    }

    private fun seedParentConversation(convId: String): ConversationRecord {
        val rec = ConversationRecord(
            conversationId = convId,
            title = "Parent Chat",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = "/root/agynt",
            createdAt = ConversationStore.nowIso(),
            updatedAt = ConversationStore.nowIso(),
        )
        app.conversationStore.upsertConversation(rec)
        return rec
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition after ${timeoutMs}ms", predicate())
    }

    // ── Acceptance Criterion 1: ViewModel lifecycle independence ───────────────

    @Test
    fun closingViewModelPreservesAllFourRemoteMcpCallbacksAndActiveDetachedSessions() = runBlocking {
        seedCloudProject("proj_cloud_survive", "Cloud Survive", "agynt/survive")
        val parentId = "parent_survive_vm"
        seedParentConversation(parentId)

        val promptGate = CompletableDeferred<Unit>()
        val cloudTransport = ControlledAcpTransport(
            assistantResponse = "Cloud build succeeded and tests passed.",
            changedFile = "src/cloud/Runner.kt",
            promptGate = promptGate,
        )
        app.remoteOrchestrationCoordinator.cloudTransportFactory = { _, _ -> cloudTransport }
        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, _ -> "Headless synthesis complete." }

        val (_, store) = newViewModel()
        // Dispatch a detached cloud task while ViewModel is alive
        app.remoteOrchestrationCoordinator.beginHeadlessParentTurn(parentId)
        val dispatchOutput = app.remoteTaskDispatcher!!.invoke(
            null,
            null,
            "proj_cloud_survive",
            "Run cloud tests",
            true,
        )
        app.remoteOrchestrationCoordinator.endHeadlessParentTurn(parentId)
        assertTrue("Expected dispatch output to succeed: $dispatchOutput", dispatchOutput.contains("Dispatched"))

        // Wait until the cloud transport is actively running the prompt
        waitUntil { cloudTransport.promptStarted.get() }

        // Destroy the ViewModel (simulating Activity destroy / backgrounding)
        store.clear()

        // All 4 app-scoped remote MCP callbacks must remain non-null and functional
        assertNotNull("remoteTaskDispatcher must survive ViewModel.onCleared()", app.remoteTaskDispatcher)
        assertNotNull("remoteTasksLister must survive ViewModel.onCleared()", app.remoteTasksLister)
        assertNotNull("remoteTaskStatusProvider must survive ViewModel.onCleared()", app.remoteTaskStatusProvider)
        assertNotNull("remoteTaskFollowupDispatcher must survive ViewModel.onCleared()", app.remoteTaskFollowupDispatcher)
        assertFalse("Active detached cloud transport must NOT be disconnected on ViewModel.onCleared()", cloudTransport.disconnected.get())

        // Release the cloud task so it completes after ViewModel is gone
        promptGate.complete(Unit)

        waitUntil {
            val batches = app.orchestrationBatchStore.listBatchesForParent(parentId)
            batches.isNotEmpty() && batches.first().tasks.all { it.status == OrchestrationBatchTaskRecord.STATUS_COMPLETED }
        }

        // Verify remoteTasksLister still works without a ViewModel
        val listOutput = app.remoteTasksLister!!.invoke(10, null)
        assertTrue("Expected remoteTasksLister to include completed cloud task: $listOutput", listOutput.contains("Cloud Survive"))
    }

    // ── Acceptance Criterion 2: Headless Routine Remote Orchestration ────────

    @Test
    fun headlessRoutineMcpServerDispatchesRemoteTaskAndProducesHeadlessSynthesisWithoutViewModel() = runBlocking {
        seedSshHost("host_headless", "build-box")
        val parentId = "routine_parent_conv"
        seedParentConversation(parentId)

        val sshTransport = ControlledAcpTransport(
            assistantResponse = "Nightly lint and unit tests passed on build-box.",
            changedFile = "app/build.gradle.kts",
        )
        app.remoteOrchestrationCoordinator.remoteTransportFactory = { _, _, _ -> sshTransport }
        val synthesisPromptReceived = CopyOnWriteArrayList<String>()
        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, prompt ->
            synthesisPromptReceived.add(prompt)
            "Synthesized nightly report: build-box succeeded with 1 file changed."
        }

        // Pre-authorize dispatch_remote_task in PermissionRuleStore (headless routine rule)
        app.permissionRuleStore.upsertAllowRule(AgyntApp.MCP_RULE_SCOPE, "dispatch_remote_task")

        // Create a backend backed by AgyntApp's app-scoped callbacks with NO ViewModel
        val backend = AndroidPhoneToolBackend(
            context = app,
            workspaceManager = app.workspaceManager,
            reminderStore = app.reminderStore,
            shareInboxStore = app.shareInboxStore,
            remoteHostStore = app.remoteHostStore,
            onDispatchRemoteTask = { hostId, workspace, projectId, prompt, bg ->
                app.remoteTaskDispatcher!!.invoke(hostId, workspace, projectId, prompt, bg)
            },
            onRemoteTasksList = { limit, parentConvId ->
                app.remoteTasksLister!!.invoke(limit, parentConvId)
            },
            onRemoteTaskStatus = { convId ->
                app.remoteTaskStatusProvider!!.invoke(convId)
            },
            onRemoteTaskFollowup = { convId, prompt, bg ->
                app.remoteTaskFollowupDispatcher!!.invoke(convId, prompt, bg)
            },
        )
        val broker = ActionGuardBroker(
            hasAllowRule = { tool -> app.permissionRuleStore.hasAllowRule(AgyntApp.MCP_RULE_SCOPE, tool) },
            saveAllowRule = { tool -> app.permissionRuleStore.upsertAllowRule(AgyntApp.MCP_RULE_SCOPE, tool) },
            isInteractiveUiAvailable = { false },
        )
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
            actionGuardBroker = broker,
        )

        app.remoteOrchestrationCoordinator.beginHeadlessParentTurn(parentId)
        val dispatchResult = registry.callTool(
            "dispatch_remote_task",
            buildJsonObject {
                put("host_id", JsonPrimitive("host_headless"))
                put("workspace_path", JsonPrimitive("/workspace/backend"))
                put("prompt", JsonPrimitive("Run nightly tests"))
                put("background", JsonPrimitive(false))
            },
        )
        app.remoteOrchestrationCoordinator.endHeadlessParentTurn(parentId)

        assertFalse("Headless dispatch must not fail: ${dispatchResult.text}", dispatchResult.isError)
        assertTrue("Expected dispatch confirmation: ${dispatchResult.text}", dispatchResult.text.contains("Dispatched"))

        // Wait for background task AND automatic headless synthesis to complete
        waitUntil {
            val batches = app.orchestrationBatchStore.listBatchesForParent(parentId)
            batches.isNotEmpty() && batches.first().status == OrchestrationBatchRecord.STATUS_SYNTHESIZED
        }

        assertEquals("Expected exactly 1 headless synthesis prompt", 1, synthesisPromptReceived.size)
        assertTrue(
            "Synthesis prompt must include RemoteOutcomeExtractor outcome",
            synthesisPromptReceived.first().contains("Nightly lint and unit tests passed"),
        )
        assertTrue(
            "Synthesis prompt must include changed file path",
            synthesisPromptReceived.first().contains("app/build.gradle.kts"),
        )

        // Verify synthesized AssistantMessage persisted in ConversationStore with host count metadata
        val parentMessages = app.conversationStore.loadMessages(parentId)
        val synthMsg = parentMessages.filterIsInstance<TimelineItem.AssistantMessage>()
            .firstOrNull { it.synthesizedFromHostsCount != null }
        assertNotNull("Expected synthesized AssistantMessage persisted to ConversationStore", synthMsg)
        assertEquals(1, synthMsg!!.synthesizedFromHostsCount)
        assertTrue(synthMsg.text.contains("Synthesized nightly report"))

        // Verify synthesis summary posted to RoutineStore Inbox
        val inbox = app.routineStore.listInboxItems(limit = 20)
        assertTrue(
            "Expected orchestration synthesis inbox item",
            inbox.any {
                it.source == InboxItemRecord.SOURCE_REMOTE_HANDOFF &&
                    it.title.contains("Orchestration synthesis") &&
                    it.conversationId == parentId
            },
        )
    }

    // ── Acceptance Criterion 3: Cloud Agent Background Forwarding ────────────

    @Test
    fun androidPhoneToolBackendForwardsBackgroundFlagForCloudRemoteAgent() {
        seedCloudProject("proj_bg_cloud", "Cloud BG", "agynt/bg")
        var capturedBackground: Boolean? = null
        val backend = AndroidPhoneToolBackend(
            context = app,
            workspaceManager = app.workspaceManager,
            reminderStore = app.reminderStore,
            shareInboxStore = app.shareInboxStore,
            remoteHostStore = app.remoteHostStore,
            onDispatchRemoteTask = { _, _, _, _, bg ->
                capturedBackground = bg
                "Dispatched"
            },
        )

        backend.dispatchRemoteTask(
            hostId = null,
            workspacePath = null,
            projectId = "proj_bg_cloud",
            prompt = "Run cloud migration",
            background = true,
        )
        assertEquals(
            "dispatchRemoteTask must forward background=true for TARGET_CLOUD_REMOTE_AGENT",
            true,
            capturedBackground,
        )
    }

    // ── Acceptance Criterion 4: Parallel 2-Host Batch, Auto-Synthesize, Depth 1, Streaming Queue ──

    @Test
    fun parallelTwoHostBatchQueuesSynthesisWhileParentStreamingThenSynthesizesOnceWithDepthOne() = runBlocking {
        seedSshHost("host_par_1", "mac-studio")
        seedCloudProject("proj_par_2", "Cloud CI", "agynt/ci")
        val parentId = "parent_parallel_batch"
        seedParentConversation(parentId)

        val sshGate = CompletableDeferred<Unit>()
        val cloudGate = CompletableDeferred<Unit>()
        app.remoteOrchestrationCoordinator.remoteTransportFactory = { _, _, _ ->
            ControlledAcpTransport(
                assistantResponse = "SSH backend tests green.",
                changedFile = "server/Auth.kt",
                promptGate = sshGate,
            )
        }
        app.remoteOrchestrationCoordinator.cloudTransportFactory = { _, _ ->
            ControlledAcpTransport(
                assistantResponse = "Cloud Android APK built cleanly.",
                changedFile = "android/Main.kt",
                promptGate = cloudGate,
            )
        }

        val parentStreaming = AtomicBoolean(true)
        val interactiveSynthesisCalls = AtomicInteger(0)
        val capturedSynthesisPrompts = CopyOnWriteArrayList<String>()

        val bridge = FakeUiBridge(
            activeConversationId = parentId,
            streamingFlag = parentStreaming,
            onInteractiveSynthesis = { _, _, prompt ->
                interactiveSynthesisCalls.incrementAndGet()
                capturedSynthesisPrompts.add(prompt)
                "synth_msg_1"
            },
        )
        app.remoteOrchestrationCoordinator.attachUiBridge(bridge)

        try {
            app.remoteOrchestrationCoordinator.beginParentTurn(parentId, "turn_parallel_1")

            // Dispatch 2 tasks in the same parent turn -> must share one batch
            val res1 = app.remoteOrchestrationCoordinator.dispatchRemoteTask(
                hostId = "host_par_1",
                workspacePath = "/workspace/backend",
                projectId = null,
                prompt = "Test backend",
                background = false,
            )
            val res2 = app.remoteOrchestrationCoordinator.dispatchRemoteTask(
                hostId = null,
                workspacePath = null,
                projectId = "proj_par_2",
                prompt = "Build APK",
                background = true,
            )
            assertTrue(res1.contains("Dispatched"))
            assertTrue(res2.contains("Dispatched"))

            val batches = app.orchestrationBatchStore.listBatchesForParent(parentId)
            assertEquals("Both tasks from same turn must share 1 batch", 1, batches.size)
            val batchId = batches.first().batchId
            assertEquals("Batch must contain 2 tasks", 2, batches.first().tasks.size)

            // Complete host 1 only -> must NOT trigger synthesis yet
            sshGate.complete(Unit)
            waitUntil {
                app.orchestrationBatchStore.getBatch(batchId)!!.tasks
                    .count { it.status == OrchestrationBatchTaskRecord.STATUS_COMPLETED } == 1
            }
            delay(100)
            assertEquals("Synthesis must NOT run while 2nd host is still running", 0, interactiveSynthesisCalls.get())

            // Complete host 2 while parent is STILL streaming -> synthesis must be queued, not fired
            cloudGate.complete(Unit)
            waitUntil {
                app.orchestrationBatchStore.getBatch(batchId)!!.allTasksTerminal
            }
            delay(150)
            assertEquals("Synthesis must be queued while parent is streaming", 0, interactiveSynthesisCalls.get())

            // End parent turn -> queued synthesis must drain and run exactly once
            parentStreaming.set(false)
            app.remoteOrchestrationCoordinator.onParentTurnEnded(parentId)

            waitUntil { interactiveSynthesisCalls.get() == 1 }
            val updatedBatch = app.orchestrationBatchStore.getBatch(batchId)!!
            assertEquals(OrchestrationBatchRecord.STATUS_SYNTHESIZED, updatedBatch.status)
            assertEquals(1, updatedBatch.synthesisDepth)
            assertTrue(updatedBatch.synthesisTriggered)

            val prompt = capturedSynthesisPrompts.first()
            assertTrue("Prompt should contain SSH outcome", prompt.contains("SSH backend tests green."))
            assertTrue("Prompt should contain Cloud outcome", prompt.contains("Cloud Android APK built cleanly."))
            assertTrue("Prompt should contain SSH changed file", prompt.contains("server/Auth.kt"))
            assertTrue("Prompt should contain Cloud changed file", prompt.contains("android/Main.kt"))

            // Attempting to claim synthesis again must be rejected (max synthesis depth = 1)
            assertNull(
                "Max synthesis depth=1 must prevent second automatic wake",
                app.orchestrationBatchStore.tryClaimSynthesis(batchId, manual = false),
            )
            assertEquals(1, interactiveSynthesisCalls.get())
        } finally {
            app.remoteOrchestrationCoordinator.detachUiBridge(bridge)
        }
    }

    // ── Acceptance Criterion 5: Auto-synthesize OFF + Manual Synthesize Now ──

    @Test
    fun disablingAutoSynthesizeSuppressesAutoWakeAndAllowsManualSynthesizeNow() = runBlocking {
        seedSshHost("host_optout", "optout-box")
        val parentId = "parent_optout"
        seedParentConversation(parentId)

        val sshGate = CompletableDeferred<Unit>()
        app.remoteOrchestrationCoordinator.remoteTransportFactory = { _, _, _ ->
            ControlledAcpTransport(
                assistantResponse = "Audit finished on optout-box.",
                promptGate = sshGate,
            )
        }
        val synthesisCalls = AtomicInteger(0)
        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, _ ->
            synthesisCalls.incrementAndGet()
            "Manual synthesis result."
        }

        app.remoteOrchestrationCoordinator.beginHeadlessParentTurn(parentId)
        app.remoteOrchestrationCoordinator.dispatchRemoteTask(
            hostId = "host_optout",
            workspacePath = "/workspace/backend",
            projectId = null,
            prompt = "Run audit",
            background = false,
        )
        app.remoteOrchestrationCoordinator.endHeadlessParentTurn(parentId)

        val batchId = app.orchestrationBatchStore.listBatchesForParent(parentId).first().batchId
        // Toggle Auto-synthesize OFF before task completes
        app.remoteOrchestrationCoordinator.setBatchAutoSynthesize(batchId, false)

        // Complete the task
        sshGate.complete(Unit)
        waitUntil {
            app.orchestrationBatchStore.getBatch(batchId)!!.allTasksTerminal
        }
        delay(200)

        // Automatic wake must be suppressed
        assertEquals("Auto-synthesize OFF must suppress automatic synthesis", 0, synthesisCalls.get())
        assertFalse(app.orchestrationBatchStore.getBatch(batchId)!!.synthesisTriggered)

        // Trigger manual "Synthesize now"
        app.remoteOrchestrationCoordinator.synthesizeBatchNow(batchId)
        waitUntil { synthesisCalls.get() == 1 }
        assertEquals(
            OrchestrationBatchRecord.STATUS_SYNTHESIZED,
            app.orchestrationBatchStore.getBatch(batchId)!!.status,
        )
    }

    // ── Guardrail: Service Timeout Persists Partial Snapshots ────────────────

    @Test
    fun onSessionServiceTimeoutPersistsPartialSnapshotsAndCleansUp() = runBlocking {
        seedCloudProject("proj_timeout", "Cloud Timeout", "agynt/timeout")
        val parentId = "parent_timeout"
        seedParentConversation(parentId)

        val neverFinishingGate = CompletableDeferred<Unit>()
        val cloudTransport = ControlledAcpTransport(
            assistantResponse = "Partial progress before timeout...",
            promptGate = neverFinishingGate,
        )
        app.remoteOrchestrationCoordinator.cloudTransportFactory = { _, _ -> cloudTransport }

        app.remoteOrchestrationCoordinator.beginHeadlessParentTurn(parentId)
        app.remoteOrchestrationCoordinator.dispatchRemoteTask(
            hostId = null,
            workspacePath = null,
            projectId = "proj_timeout",
            prompt = "Long running job",
            background = true,
        )
        app.remoteOrchestrationCoordinator.endHeadlessParentTurn(parentId)

        waitUntil { cloudTransport.promptStarted.get() }
        val batch = app.orchestrationBatchStore.listBatchesForParent(parentId).first()
        val childId = batch.tasks.first().childConversationId

        // Simulate Android dataSync foreground service timeout
        app.remoteOrchestrationCoordinator.onSessionServiceTimeout()

        waitUntil {
            val updated = app.orchestrationBatchStore.getBatch(batch.batchId)
            updated != null && updated.tasks.first().status == OrchestrationBatchTaskRecord.STATUS_ERROR
        }

        val childMessages = app.conversationStore.loadMessages(childId)
        assertTrue(
            "Expected partial snapshot persisted to child conversation on timeout",
            childMessages.isNotEmpty(),
        )
        waitUntil { cloudTransport.disconnected.get() }
        assertTrue("Expected transport disconnected on timeout", cloudTransport.disconnected.get())
    }

    // ── UI Grouping & Search Tests ───────────────────────────────────────────

    @Test
    fun groupChatTimelineGroupsBatchedHandoffCardsAndChatFindEngineSearchesThem() {
        val card1 = TimelineItem.HandoffCard(
            id = "h1",
            targetConversationId = "child_1",
            hostLabel = "mac-studio",
            workspacePath = "/src/api",
            promptPreview = "Run API tests",
            status = "completed",
            batchId = "batch_1",
        )
        val tool = TimelineItem.ToolCallBlock(
            id = "t1",
            toolCallId = "tc1",
            title = "dispatch_remote_task",
            kind = "execute",
            status = "completed",
            detail = "ok",
        )
        val card2 = TimelineItem.HandoffCard(
            id = "h2",
            targetConversationId = "child_2",
            hostLabel = "Cloud CI",
            workspacePath = "agynt/main",
            promptPreview = "Build APK",
            status = "running",
            targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
            batchId = "batch_1",
        )
        val legacyCard = TimelineItem.HandoffCard(
            id = "h_legacy",
            targetConversationId = "child_legacy",
            hostLabel = "legacy-host",
            workspacePath = "/old",
            promptPreview = "Legacy task",
            status = "completed",
            batchId = null,
        )
        val synthMsg = TimelineItem.AssistantMessage(
            id = "a1",
            text = "All hosts checked.",
            synthesizedFromHostsCount = 2,
            synthesisBatchId = "batch_1",
        )

        val items = listOf(card1, tool, card2, legacyCard, synthMsg)
        val entries = groupChatTimeline(items)

        // batch_1 cards (h1, h2) grouped at first card's position; tool, legacyCard, synthMsg remain Single
        assertEquals(4, entries.size)
        val batchEntry = entries[0] as ChatDisplayEntry.OrchestrationBatchGroup
        assertEquals("batch_1", batchEntry.batchId)
        assertEquals(listOf("h1", "h2"), batchEntry.cards.map { it.id })
        assertTrue(entries[1] is ChatDisplayEntry.Single)
        assertTrue(entries[2] is ChatDisplayEntry.Single)
        assertTrue(entries[3] is ChatDisplayEntry.Single)

        // ChatFindEngine matches both hosts inside the batch group
        val cloudMatches = ChatFindEngine.findMatchingEntryIndices(entries, "Cloud CI")
        assertEquals(listOf(0), cloudMatches)
        val sshMatches = ChatFindEngine.findMatchingEntryIndices(entries, "mac-studio")
        assertEquals(listOf(0), sshMatches)
        assertEquals(0, ChatFindEngine.findEntryIndexForMessageSeq(items, entries, messageSeq = 3))
    }

    // ── SQLite Schema v9 Verification ────────────────────────────────────────

    @Test
    fun sqliteSchemaVersion9CreatesOrchestrationBatchTables() {
        assertEquals(10, AgyntDbHelper.SCHEMA_VERSION)
        val db: SQLiteDatabase = app.dbHelper.readableDatabase
        val tables = mutableSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
            while (cursor.moveToNext()) {
                tables.add(cursor.getString(0))
            }
        }
        assertTrue("Expected orchestration_batches table", tables.contains("orchestration_batches"))
        assertTrue("Expected orchestration_batch_tasks table", tables.contains("orchestration_batch_tasks"))
    }

    // ── Test Doubles ─────────────────────────────────────────────────────────

    private class ControlledAcpTransport(
        private val assistantResponse: String,
        private val changedFile: String? = null,
        private val promptGate: CompletableDeferred<Unit>? = null,
    ) : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Connecting)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incomingFrames = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames.asSharedFlow()

        private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderrTail.asStateFlow()

        val promptStarted = AtomicBoolean(false)
        val disconnected = AtomicBoolean(false)

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            val id = frame["id"]
            val method = frame["method"]?.jsonPrimitive?.content ?: return
            when (method) {
                "initialize" -> emitResult(
                    id,
                    buildJsonObject {
                        put("protocolVersion", 1)
                        put("agentCapabilities", buildJsonObject {})
                    },
                )
                "session/new", "session/load" -> emitResult(
                    id,
                    buildJsonObject {
                        put("sessionId", "sess_test_${System.nanoTime()}")
                    },
                )
                "session/prompt" -> {
                    promptStarted.set(true)
                    promptGate?.await()
                    if (changedFile != null) {
                        emitFrame(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("method", "session/update")
                                put(
                                    "params",
                                    buildJsonObject {
                                        put(
                                            "update",
                                            buildJsonObject {
                                                put("sessionUpdate", "tool_call")
                                                put("toolCallId", "tc_edit_1")
                                                put("title", "Edit $changedFile")
                                                put("kind", "edit")
                                                put("status", "completed")
                                                put(
                                                    "locations",
                                                    buildJsonArray {
                                                        add(buildJsonObject { put("path", changedFile) })
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    }
                    emitFrame(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_message_chunk")
                                            put(
                                                "content",
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", assistantResponse)
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                    emitResult(id, buildJsonObject { put("stopReason", "end_turn") })
                }
                else -> emitResult(id, buildJsonObject {})
            }
        }

        private suspend fun emitFrame(frame: JsonObject) {
            while (_incomingFrames.subscriptionCount.value == 0) {
                delay(5)
            }
            _incomingFrames.emit(frame)
        }

        private suspend fun emitResult(id: kotlinx.serialization.json.JsonElement?, result: JsonObject) {
            if (id == null) return
            emitFrame(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", result)
                },
            )
        }

        override suspend fun disconnect(graceful: Boolean) {
            disconnected.set(true)
            _state.value = TransportState.Disconnected
        }
    }

    private class FakeUiBridge(
        override val activeConversationId: String?,
        private val streamingFlag: AtomicBoolean,
        private val onInteractiveSynthesis: suspend (String, OrchestrationBatchRecord, String) -> String?,
    ) : RemoteOrchestrationUiBridge {
        override val activeConversationMode: String = ConversationRecord.MODE_ASSISTANT_LOCAL
        override val activeAttachMode: RemoteAttachMode = RemoteAttachMode.entries.first()
        override val activeAgyVersion: String = "1.6.5"
        override val projectMemorySelectedFiles: Set<String> = emptySet()
        override val isReconnecting: Boolean = false

        override fun isParentConversationStreaming(parentConversationId: String): Boolean =
            streamingFlag.get()

        override fun onChildSessionStateChanged(conversationId: String, mode: String, state: SessionUiState) = Unit
        override fun onChildWorkspaceResolved(conversationId: String, resolvedWorkspace: String) = Unit
        override fun onParentTimelineAppend(parentConversationId: String, item: TimelineItem) = Unit
        override fun onParentHandoffCardUpdated(
            parentConversationId: String,
            targetConversationId: String,
            transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
        ) = Unit
        override fun onScheduleRemoteReconnect(conversationId: String) = Unit
        override fun onRefreshConversationsAndInbox() = Unit
        override fun onRunningCloudConversationChanged(conversationId: String?) = Unit

        override suspend fun tryRunInteractiveSynthesis(
            parentConversationId: String,
            batch: OrchestrationBatchRecord,
            synthesisPrompt: String,
        ): String? = onInteractiveSynthesis(parentConversationId, batch, synthesisPrompt)
    }

    @Test
    fun cancelledSynthesisReleasesClaimSoBatchCanBeRetried() = runBlocking {
        val parentId = "parent_cancel_synth"
        seedParentConversation(parentId)
        val host = seedSshHost("host_cancel_1", "cancel-host")

        val batch = app.orchestrationBatchStore.getOrCreateBatchForTurn(
            parentConversationId = parentId,
            parentTurnKey = "turn_cancel_1",
            autoSynthesize = true,
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batchId = batch.batchId,
            task = OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = "child_cancel_1",
                targetType = PinnedProjectRecord.TARGET_REMOTE_SSH,
                hostLabel = host.label,
                workspacePath = host.defaultWorkspace,
            ),
        )
        app.orchestrationBatchStore.updateTaskStatus(
            childConversationId = "child_cancel_1",
            status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
            outcomeSummary = "Completed cleanly",
            changedFiles = emptyList(),
            errorMessage = null,
        )

        val synthesisStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<String>()
        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, _ ->
            synthesisStarted.complete(Unit)
            neverCompletes.await()
        }

        val synthJob = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            app.remoteOrchestrationCoordinator.executeSynthesisIfEligible(batch.batchId, manual = false)
        }
        synthesisStarted.await()
        assertEquals(
            OrchestrationBatchRecord.STATUS_SYNTHESIZING,
            app.orchestrationBatchStore.getBatch(batch.batchId)?.status,
        )

        synthJob.cancel()
        synthJob.join()

        val afterCancel = app.orchestrationBatchStore.getBatch(batch.batchId)
        assertNotNull(afterCancel)
        assertFalse(
            "Cancelled synthesis must release STATUS_SYNTHESIZING claim",
            afterCancel!!.status == OrchestrationBatchRecord.STATUS_SYNTHESIZING,
        )

        // Manual retry must be able to claim and succeed cleanly.
        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, _ -> "Recovered synthesis output" }
        app.remoteOrchestrationCoordinator.executeSynthesisIfEligible(batch.batchId, manual = true)
        val afterRetry = app.orchestrationBatchStore.getBatch(batch.batchId)
        assertEquals(OrchestrationBatchRecord.STATUS_SYNTHESIZED, afterRetry?.status)
    }

    @Test
    fun overlappingSynthesesUseRefCountBeforeClearingInSynthesisState() = runBlocking {
        val parentId = "parent_overlap_synth"
        seedParentConversation(parentId)
        val host = seedSshHost("host_overlap_1", "overlap-host")
        val cloudProj = seedCloudProject("proj_overlap_cloud", "Overlap Cloud")

        fun createCompletedBatch(turnKey: String, childId: String): OrchestrationBatchRecord {
            val b = app.orchestrationBatchStore.getOrCreateBatchForTurn(
                parentConversationId = parentId,
                parentTurnKey = turnKey,
                autoSynthesize = true,
            )
            app.orchestrationBatchStore.addTaskToBatch(
                batchId = b.batchId,
                task = OrchestrationBatchTaskRecord(
                    batchId = b.batchId,
                    childConversationId = childId,
                    targetType = PinnedProjectRecord.TARGET_REMOTE_SSH,
                    hostLabel = host.label,
                    workspacePath = host.defaultWorkspace,
                ),
            )
            app.orchestrationBatchStore.updateTaskStatus(
                childConversationId = childId,
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                outcomeSummary = "Done $turnKey",
                changedFiles = emptyList(),
                errorMessage = null,
            )
            return b
        }

        val batch1 = createCompletedBatch("turn_overlap_1", "child_overlap_1")
        val batch2 = createCompletedBatch("turn_overlap_2", "child_overlap_2")

        val gate1Started = CompletableDeferred<Unit>()
        val gate2Started = CompletableDeferred<Unit>()
        val release1 = CompletableDeferred<String>()
        val release2 = CompletableDeferred<String>()
        val synthCalls = AtomicInteger(0)

        app.remoteOrchestrationCoordinator.headlessSynthesizer = { _, _ ->
            if (synthCalls.incrementAndGet() == 1) {
                gate1Started.complete(Unit)
                release1.await()
            } else {
                gate2Started.complete(Unit)
                release2.await()
            }
        }
        app.remoteOrchestrationCoordinator.cloudTransportFactory = { _, _ -> ControlledAcpTransport("ok") }

        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
        val job1 = scope.launch { app.remoteOrchestrationCoordinator.executeSynthesisIfEligible(batch1.batchId, manual = false) }
        gate1Started.await()
        val job2 = scope.launch { app.remoteOrchestrationCoordinator.executeSynthesisIfEligible(batch2.batchId, manual = false) }
        gate2Started.await()

        // Complete batch 1 while batch 2 is still actively synthesizing under the same parent
        release1.complete("Synthesis 1")
        job1.join()

        // Dispatching a new turn while batch 2 is still synthesizing must still see inSynthesis == true
        app.remoteOrchestrationCoordinator.beginParentTurn(parentId, "turn_nested_while_2_active")
        app.remoteOrchestrationCoordinator.dispatchRemoteTask(
            hostId = null,
            workspacePath = null,
            projectId = cloudProj.projectId,
            prompt = "Nested task",
            background = true,
            parentConversationIdOverride = parentId,
        )
        val nestedBatch = app.orchestrationBatchStore.listBatchesForParent(parentId)
            .first { it.parentTurnKey == "turn_nested_while_2_active" }
        assertFalse(
            "Second synthesis is still running; nested dispatch must keep autoSynthesize=false",
            nestedBatch.autoSynthesize,
        )

        // Now finish batch 2 — ref count reaches 0, so a subsequent dispatch gets autoSynthesize=true
        release2.complete("Synthesis 2")
        job2.join()

        app.remoteOrchestrationCoordinator.beginParentTurn(parentId, "turn_after_all_synth_done")
        app.remoteOrchestrationCoordinator.dispatchRemoteTask(
            hostId = null,
            workspacePath = null,
            projectId = cloudProj.projectId,
            prompt = "Post-synthesis task",
            background = true,
            parentConversationIdOverride = parentId,
        )
        val postBatch = app.orchestrationBatchStore.listBatchesForParent(parentId)
            .first { it.parentTurnKey == "turn_after_all_synth_done" }
        assertTrue(
            "After all syntheses finish, new dispatch must have autoSynthesize=true",
            postBatch.autoSynthesize,
        )
    }
}
