package us.snakepit.agynt

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.CloudStreamEvent
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshExecResult
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.HandoffStatusTone
import us.snakepit.agynt.ui.RemoteSessionHandle
import us.snakepit.agynt.ui.RemoteSessionPool
import us.snakepit.agynt.ui.controllers.DetachedSshTurnCoordinator
import us.snakepit.agynt.ui.resolveHandoffCardStatus
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class HandoffLifecycleAndDetachedCoordinatorTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { app.mcpInitJob.join() }
    }

    @After
    fun tearDown() {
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

    private fun waitUntil(
        timeoutMs: Long = 5_000L,
        debugInfo: () -> String = { "" },
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms: ${debugInfo()}", predicate())
    }

    private fun createControllerWithStatus(
        status: String,
        sessionId: String? = "sid_saved_1",
        pendingPermission: PendingPermission? = null,
    ): AcpSessionController {
        val fakeTransport = object : AcpTransport {
            override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.Connected)
            override val incomingFrames: SharedFlow<JsonObject> = MutableSharedFlow()
            override val stderrTail: StateFlow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun connect() = Unit
            override suspend fun send(frame: JsonObject) = Unit
            override suspend fun disconnect(graceful: Boolean) = Unit
        }
        val ctrl = AcpSessionController(
            transport = fakeTransport,
            target = ExecutionTarget.RemoteSsh("h1", "/srv/app"),
        )
        val stateField = ctrl.javaClass.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(ctrl) as MutableStateFlow<SessionUiState>
        flow.value = flow.value.copy(
            sessionId = sessionId,
            status = status,
            pendingPermission = pendingPermission,
        )
        return ctrl
    }

    private fun seedParentAndChild(
        parentId: String,
        childId: String,
        childStatus: String = "awaiting_approval",
        cardStatus: String = "needs approval",
        pendingApprovalId: String? = "req_42",
        pendingApprovalTitle: String? = "Run deploy script",
    ) {
        val now = ConversationStore.nowIso()
        app.remoteHostStore.upsertHost(
            RemoteHostRecord(
                hostId = "host_1",
                label = "prod-build",
                hostname = "127.0.0.1",
                port = 22,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                createdAt = now,
            ),
        )
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = parentId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/agynt",
                title = "Parent Chat",
                updatedAt = now,
                createdAt = now,
            ),
        )
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = childId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = "host_1",
                acpSessionId = "sid_child_1",
                workspacePath = "/srv/repos/payments",
                title = "payments",
                status = childStatus,
                parentConversationId = parentId,
                updatedAt = now,
                createdAt = now,
            ),
        )
        assertNotNull("Seeded child conversation must exist in DB", app.conversationStore.getConversation(childId))
        app.conversationStore.replaceMessages(
            parentId,
            listOf(
                TimelineItem.HandoffCard(
                    id = "ho_$childId",
                    targetConversationId = childId,
                    hostLabel = "prod-build",
                    workspacePath = "/srv/repos/payments",
                    promptPreview = "Run migration dry-run",
                    status = cardStatus,
                    pendingApprovalId = pendingApprovalId,
                    pendingApprovalTitle = pendingApprovalTitle,
                ),
            ),
        )
    }

    private fun loadCard(parentId: String, childId: String): TimelineItem.HandoffCard {
        return app.conversationStore.loadMessages(parentId)
            .filterIsInstance<TimelineItem.HandoffCard>()
            .single { it.targetConversationId == childId }
    }

    @Test
    fun teardownRemoteHandlesEvictedUpdatesChildDbAndParentHandoffCard() {
        val (vm, store) = newViewModel()
        val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val parentId = "parent_evict_1"
            val childId = "pconv_evict_1"
            seedParentAndChild(parentId, childId)

            val ctrl = createControllerWithStatus(
                status = "awaiting_approval",
                sessionId = "sid_evicted_99",
                pendingPermission = PendingPermission(
                    requestId = "req_42",
                    toolCallId = "tc_42",
                    title = "Run deploy script",
                    kind = "bash",
                    summary = "Run deploy script",
                    rawInputJson = null,
                    options = emptyList(),
                ),
            )
            val handle = RemoteSessionHandle(
                conversationId = childId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = "host_1",
                targetLabel = "prod-build",
                workspacePath = "/srv/repos/payments",
                controller = ctrl,
                executionJob = CompletableDeferred<Unit>(),
            )

            vm.teardownRemoteHandles(
                handles = listOf(handle),
                cancelExecutionJob = true,
                teardownScope = teardownScope,
                reason = "evicted",
            )

            waitUntil(
                debugInfo = {
                    "child=${app.conversationStore.getConversation(childId)}, card=${loadCard(parentId, childId)}"
                },
            ) {
                app.conversationStore.getConversation(childId)?.status == "evicted" &&
                    loadCard(parentId, childId).status == "evicted"
            }

            val updatedChild = app.conversationStore.getConversation(childId)!!
            assertEquals("evicted", updatedChild.status)
            assertEquals("sid_evicted_99", updatedChild.acpSessionId)

            val updatedCard = loadCard(parentId, childId)
            assertEquals("evicted", updatedCard.status)
            assertNull(updatedCard.pendingApprovalId)
            assertNull(updatedCard.pendingApprovalTitle)
            assertTrue(updatedCard.errorMessage?.contains("evicted", ignoreCase = true) == true)
            assertTrue(updatedCard.errorMessage?.contains("approval", ignoreCase = true) == true)
        } finally {
            teardownScope.cancel()
            store.clear()
        }
    }

    @Test
    fun detachAllRemoteSessionsUpdatesActiveChildRecordsAndParentCardsToDisconnected() {
        val (vm, store) = newViewModel()
        val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val parentId = "parent_detach_1"
            val childId = "pconv_detach_1"
            seedParentAndChild(
                parentId = parentId,
                childId = childId,
                childStatus = "streaming",
                cardStatus = "running",
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )

            val poolField = vm.javaClass.getDeclaredField("remoteSessionPool")
            poolField.isAccessible = true
            val pool = poolField.get(vm) as RemoteSessionPool

            val handle = RemoteSessionHandle(
                conversationId = childId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = "host_1",
                targetLabel = "prod-build",
                workspacePath = "/srv/repos/payments",
                controller = createControllerWithStatus(status = "streaming"),
                executionJob = CompletableDeferred<Unit>(),
            )
            pool.put(handle)

            vm.detachAllRemoteSessions(teardownScope = teardownScope)

            waitUntil(
                debugInfo = {
                    "child=${app.conversationStore.getConversation(childId)}, card=${loadCard(parentId, childId)}"
                },
            ) {
                app.conversationStore.getConversation(childId)?.status == "disconnected" &&
                    loadCard(parentId, childId).status == "disconnected"
            }

            val updatedCard = loadCard(parentId, childId)
            assertEquals("disconnected", updatedCard.status)
            assertNull(updatedCard.pendingApprovalId)
            assertNull(updatedCard.pendingApprovalTitle)
            assertTrue(updatedCard.errorMessage?.contains("disconnected", ignoreCase = true) == true)
        } finally {
            teardownScope.cancel()
            store.clear()
        }
    }

    @Test
    fun resolveHandoffPermissionWithoutLiveControllerTransitionsCardToDisconnectedAndEmitsNotice() {
        val (vm, store) = newViewModel()
        try {
            val parentId = "parent_stale_approval"
            val childId = "pconv_stale_approval"
            seedParentAndChild(parentId, childId)

            vm.resolveHandoffPermission(
                targetConversationId = childId,
                requestId = "req_42",
                decision = PermissionDecision.ALLOW_ONCE,
            )

            waitUntil(
                debugInfo = {
                    "child=${app.conversationStore.getConversation(childId)}, card=${loadCard(parentId, childId)}, notice=${vm.chatNotice.value}"
                },
            ) {
                loadCard(parentId, childId).status == "disconnected" &&
                    vm.chatNotice.value != null
            }

            val card = loadCard(parentId, childId)
            assertEquals("disconnected", card.status)
            assertNull(card.pendingApprovalId)
            assertNull(card.pendingApprovalTitle)
            assertTrue(card.errorMessage?.contains("disconnected", ignoreCase = true) == true)

            val notice = vm.chatNotice.value
            assertNotNull(notice)
            assertTrue(notice!!.message.contains("Reconnect", ignoreCase = true))
        } finally {
            store.clear()
        }
    }

    @Test
    fun resolveHandoffCardStatusMapsDetachedEvictedAndDisconnectedCorrectly() {
        val detached = resolveHandoffCardStatus("running (detached)")
        assertEquals("Running · Detached", detached.label)
        assertEquals(HandoffStatusTone.RUNNING, detached.tone)
        assertFalse(detached.needsReconnect)

        val running = resolveHandoffCardStatus("running")
        assertEquals("Running", running.label)
        assertEquals(HandoffStatusTone.RUNNING, running.tone)
        assertFalse(running.needsReconnect)

        val evicted = resolveHandoffCardStatus("evicted")
        assertEquals("Evicted", evicted.label)
        assertEquals(HandoffStatusTone.EVICTED, evicted.tone)
        assertTrue(evicted.needsReconnect)
        assertTrue(evicted.defaultRecoveryMessage!!.contains("evicted", ignoreCase = true))

        val disconnected = resolveHandoffCardStatus("disconnected")
        assertEquals("Disconnected", disconnected.label)
        assertEquals(HandoffStatusTone.DISCONNECTED, disconnected.tone)
        assertTrue(disconnected.needsReconnect)
        assertTrue(disconnected.defaultRecoveryMessage!!.contains("disconnected", ignoreCase = true))

        val starting = resolveHandoffCardStatus("starting")
        assertEquals("Starting", starting.label)
        assertEquals(HandoffStatusTone.STARTING, starting.tone)
        assertFalse(starting.needsReconnect)
    }

    @Test
    fun detachedCoordinatorSupportsConcurrentJobsFollowUpsTimedOutPartialOutputAndRedactsStderr() = runBlocking {
        val now = ConversationStore.nowIso()
        val host = RemoteHostRecord(
            hostId = "h_det_unit",
            label = "prod-build",
            hostname = "127.0.0.1",
            port = 22,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            createdAt = now,
        )
        val convA = "pconv_det_timeout"
        val convB = "pconv_det_followup"
        listOf(convA, convB).forEach { id ->
            app.conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = id,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = host.hostId,
                    workspacePath = "/srv/repos/payments",
                    title = "payments",
                    updatedAt = now,
                    createdAt = now,
                ),
            )
        }

        val coordScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scheduler = ConversationPersistenceScheduler(
            scope = coordScope,
            conversationStore = app.conversationStore,
            ioDispatcher = Dispatchers.IO,
        )
        val convBGate = CompletableDeferred<Unit>()
        val convBStarted = CompletableDeferred<Unit>()
        val capturedSids = CopyOnWriteArrayList<Pair<String, String?>>()
        val completedCallbacks = CopyOnWriteArrayList<Triple<String, String, SessionUiState>>()
        val convADone = CompletableDeferred<SessionUiState>()
        val convBDone = CompletableDeferred<SessionUiState>()

        val coordinator = DetachedSshTurnCoordinator(
            scope = coordScope,
            ioDispatcher = Dispatchers.IO,
            sshClient = SshClientManager(),
            conversationStore = app.conversationStore,
            persistenceScheduler = scheduler,
            loadAuthForHost = { SshAuthConfig.TailscaleSsh },
            isActiveConversation = { false },
            readSessionState = { SessionUiState() },
            writeSessionState = {},
            writeChatRecoveryState = {},
            onClearDraftAfterDispatch = { _, _ -> },
            onPreserveDraftOnFailure = { _, _ -> },
            onUpdateHandoffCardStatus = { _, _ -> },
            onShouldDistill = { false },
            onDistillSession = {},
            onRefreshAfterHandoff = {},
            flushDelayMs = 5L,
            onBackgroundHandoffCompleted = { convId, _, status, state ->
                completedCallbacks.add(Triple(convId, status, state))
                if (convId == convA) convADone.complete(state)
                if (convId == convB) convBDone.complete(state)
            },
            detachedTurnExecutor = { _, _, _, acpSessionId, prompt, onSessionId, onToolEvent, onTextDelta ->
                capturedSids.add(prompt to acpSessionId)
                if (prompt == "timeout-turn") {
                    onSessionId("sid_timeout_1")
                    onToolEvent(
                        CloudStreamEvent(
                            toolCallId = "tc_1",
                            toolTitle = "run_migration",
                            toolStatus = "completed",
                            toolDetail = "step 1 ok",
                        ),
                    )
                    onTextDelta("Partial migration output...")
                    SshExecResult(
                        exitCode = -1,
                        stdout = "",
                        stderr = "Read timed out while using Authorization: Bearer sk-super-secret-token-9876543210",
                        timedOut = true,
                    )
                } else {
                    convBStarted.complete(Unit)
                    convBGate.await()
                    onSessionId(acpSessionId ?: "sid_followup_2")
                    onTextDelta("Follow-up completed cleanly.")
                    SshExecResult(exitCode = 0, stdout = "", stderr = "", timedOut = false)
                }
            },
        )

        try {
            val priorItems = listOf(
                TimelineItem.UserMessage("u_prior", "Initial task"),
                TimelineItem.AssistantMessage("a_prior", "Initial reply"),
            )
            // Start convB first (held open by convBGate), then start convA concurrently.
            coordinator.runBackgroundHandoffTurn(
                conversationId = convB,
                host = host,
                workspace = "/srv/repos/payments",
                prompt = "followup-turn",
                wirePrompt = "followup-turn",
                userMessage = TimelineItem.UserMessage("u_b", "followup-turn"),
                existingSid = "sid_existing_77",
                priorItems = priorItems,
            )
            withTimeout(3_000L) { convBStarted.await() }
            assertTrue(coordinator.isDetachedTurnActive(convB))

            coordinator.runBackgroundHandoffTurn(
                conversationId = convA,
                host = host,
                workspace = "/srv/repos/payments",
                prompt = "timeout-turn",
                wirePrompt = "timeout-turn",
                userMessage = TimelineItem.UserMessage("u_a", "timeout-turn"),
            )

            // Launching convA must NOT cancel convB!
            assertTrue(coordinator.isDetachedTurnActive(convB))

            val stateA = withTimeout(5_000L) { convADone.await() }
            assertEquals("error", stateA.status)
            // Partial output and tool events are preserved on timeout.
            assertEquals(
                "Partial migration output...",
                stateA.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
            )
            assertEquals(
                "run_migration",
                stateA.items.filterIsInstance<TimelineItem.ToolCallBlock>().single().title,
            )
            val errNotice = stateA.items.filterIsInstance<TimelineItem.SystemNotice>().single { it.isError }
            assertFalse(
                "Raw secret must never appear in error notice message",
                errNotice.message.contains("sk-super-secret-token-9876543210"),
            )
            assertFalse(
                "Raw secret must never appear in technicalDetail",
                errNotice.technicalDetail.orEmpty().contains("sk-super-secret-token-9876543210"),
            )
            assertFalse(
                "Raw secret must never appear in state.errorMessage",
                stateA.errorMessage.orEmpty().contains("sk-super-secret-token-9876543210"),
            )
            assertEquals("error", completedCallbacks.first { it.first == convA }.second)

            // Now release convB and verify follow-up preserved priorItems & existingSid.
            convBGate.complete(Unit)
            val stateB = withTimeout(5_000L) { convBDone.await() }
            assertEquals("idle", stateB.status)
            assertEquals("completed", completedCallbacks.first { it.first == convB }.second)
            assertEquals("sid_existing_77", capturedSids.first { it.first == "followup-turn" }.second)
            assertTrue(stateB.items.any { it is TimelineItem.AssistantMessage && it.text == "Initial reply" })
            assertTrue(stateB.items.any { it is TimelineItem.AssistantMessage && it.text == "Follow-up completed cleanly." })
        } finally {
            coordScope.cancel()
        }
    }
}
