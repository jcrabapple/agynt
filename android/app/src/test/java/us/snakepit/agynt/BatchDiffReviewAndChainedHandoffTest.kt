package us.snakepit.agynt

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.orchestration.StageHandoffPromptBuilder
import us.snakepit.agynt.orchestration.StageHandoffSourceContext
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ChatDisplayEntry
import us.snakepit.agynt.ui.DiffParser
import us.snakepit.agynt.ui.DiffReviewComment
import us.snakepit.agynt.ui.DiffReviewFormatter
import us.snakepit.agynt.ui.DiffRow
import us.snakepit.agynt.ui.controllers.HostProjectsCoordinator
import us.snakepit.agynt.ui.groupChatTimeline
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class BatchDiffReviewAndChainedHandoffTest {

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

    private fun newViewModel(
        remoteDiffFetcher: suspend (RemoteHostRecord, SshAuthConfig, String) -> String = { _, _, _ -> "" },
    ): Pair<AgyntViewModel, ViewModelStore> {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(
                    application = app,
                    ioDispatcher = Dispatchers.IO,
                    defaultDispatcher = Dispatchers.Default,
                    remoteDiffFetcher = remoteDiffFetcher,
                ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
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

    private fun seedSshHost(
        hostId: String,
        label: String,
        workspace: String = "/workspace/$hostId",
    ): RemoteHostRecord {
        val host = RemoteHostRecord(
            hostId = hostId,
            label = label,
            hostname = "10.0.0.10",
            port = 22,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            defaultWorkspace = workspace,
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

    private fun seedConversation(
        convId: String,
        title: String,
        mode: String,
        hostId: String? = null,
        workspacePath: String = "/root/agynt",
    ): ConversationRecord {
        val rec = ConversationRecord(
            conversationId = convId,
            title = title,
            mode = mode,
            hostId = hostId,
            workspacePath = workspacePath,
            createdAt = ConversationStore.nowIso(),
            updatedAt = ConversationStore.nowIso(),
        )
        app.conversationStore.upsertConversation(rec)
        return rec
    }

    private class RecordingAcpTransport(
        private val onPromptSent: (String) -> Unit,
    ) : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Connecting)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incomingFrames = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames.asSharedFlow()

        private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderrTail.asStateFlow()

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
                    val promptParts = frame["params"]?.jsonObject?.get("prompt") as? JsonArray
                    val promptText = promptParts
                        ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
                        ?.joinToString("\n")
                        .orEmpty()
                    onPromptSent(promptText)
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
                                                    put("text", "Applied follow-up cleanly.")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                    emitResult(
                        id,
                        buildJsonObject { put("stopReason", "end_turn") },
                    )
                }
            }
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }

        private suspend fun emitResult(id: JsonElement?, result: JsonObject) {
            if (id == null) return
            emitFrame(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", result)
                },
            )
        }

        private suspend fun emitFrame(frame: JsonObject) {
            _incomingFrames.emit(frame)
        }
    }

    @Test
    fun diffMetadataAndFormatterGroupByConversation() {
        val rawDiff = """
            ===AGYNT_DIFF_UNSTAGED===
            diff --git a/src/Auth.kt b/src/Auth.kt
            index 1111111..2222222 100644
            --- a/src/Auth.kt
            +++ b/src/Auth.kt
            @@ -10,2 +10,3 @@ class Auth {
             fun verify() {
            +    validateToken()
             }
        """.trimIndent()

        val parsed = DiffParser.parseToState(
            rawDiff = rawDiff,
            hostId = "host_a",
            hostLabel = "prod-api-01",
            workspacePath = "/srv/api",
            childConversationId = "conv_child_a",
        )

        val block = parsed.workspace.unstaged.single()
        assertEquals("host_a", block.hostId)
        assertEquals("prod-api-01", block.hostLabel)
        assertEquals("/srv/api", block.workspacePath)
        assertEquals("conv_child_a", block.childConversationId)

        val header = parsed.rows.filterIsInstance<DiffRow.FileHeader>().single()
        assertEquals("host_a", header.hostId)
        assertEquals("conv_child_a", header.childConversationId)

        val comments = listOf(
            DiffReviewComment(
                id = "c1",
                filePath = "src/Auth.kt",
                startLine = 11,
                endLine = 11,
                note = "Guard against null token",
                hostId = "host_a",
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                childConversationId = "conv_child_a",
            ),
            DiffReviewComment(
                id = "c2",
                filePath = "src/Pool.kt",
                startLine = 42,
                endLine = 42,
                note = "Lower connection timeout",
                hostId = "host_b",
                hostLabel = "worker-02",
                workspacePath = "/srv/worker",
                childConversationId = "conv_child_b",
            ),
            DiffReviewComment(
                id = "c3",
                filePath = "src/Auth.kt",
                startLine = 12,
                endLine = 12,
                note = "Add unit test for expired token",
                hostId = "host_a",
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                childConversationId = "conv_child_a",
            ),
            DiffReviewComment(
                id = "c4",
                filePath = "src/Ignored.kt",
                startLine = 1,
                endLine = 1,
                note = "   ",
                childConversationId = "conv_child_c",
            ),
        )

        val grouped = DiffReviewFormatter.groupByConversation(comments)
        assertEquals(setOf("conv_child_a", "conv_child_b"), grouped.keys)
        assertTrue(grouped.getValue("conv_child_a").contains("Guard against null token"))
        assertTrue(grouped.getValue("conv_child_a").contains("Add unit test for expired token"))
        assertFalse(grouped.getValue("conv_child_a").contains("Lower connection timeout"))
        assertTrue(grouped.getValue("conv_child_b").contains("Lower connection timeout"))
    }

    @Test
    fun hostProjectsCoordinatorRoutesStageUnstageRevertToExplicitHostNotActiveHost() = runBlocking {
        seedSshHost(hostId = "host_active", label = "active-box", workspace = "/srv/active")
        seedSshHost(hostId = "host_target", label = "target-box", workspace = "/srv/target")

        val recordedActions = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val coordinator = HostProjectsCoordinator(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                defaultDispatcher = Dispatchers.Default,
                sshClient = app.sshClientManager,
                remoteHostStore = app.remoteHostStore,
                remoteDiffFetcher = { host, _, workspace ->
                    recordedActions += "diff:${host.hostId}:$workspace"
                    "===AGYNT_DIFF_STAGED===\ndiff --git a/a.kt b/a.kt\n--- a/a.kt\n+++ b/a.kt\n@@ -1 +1 @@\n-old\n+new\n"
                },
                remoteStageFile = { host, _, workspace, path ->
                    recordedActions += "stage:${host.hostId}:$workspace:$path"
                },
                remoteUnstageFile = { host, _, workspace, path ->
                    recordedActions += "unstage:${host.hostId}:$workspace:$path"
                },
                remoteRevertFile = { host, _, workspace, path ->
                    recordedActions += "revert:${host.hostId}:$workspace:$path"
                },
                activeHostIdProvider = { "host_active" },
                activeWorkspaceProvider = { "/srv/active" },
                onStartHostChat = { _, _, _, _ -> },
                onHostMemoryDefaultChanged = { _, _ -> },
                emitNotice = { _, _, _ -> },
            )

            assertTrue(coordinator.stageFileForHost("host_target", "/srv/target", "src/A.kt").isSuccess)
            assertTrue(coordinator.unstageFileForHost("host_target", "/srv/target", "src/A.kt").isSuccess)
            assertTrue(coordinator.revertFileForHost("host_target", "/srv/target", "src/A.kt").isSuccess)

            assertEquals(
                listOf(
                    "stage:host_target:/srv/target:src/A.kt",
                    "diff:host_target:/srv/target",
                    "unstage:host_target:/srv/target:src/A.kt",
                    "diff:host_target:/srv/target",
                    "revert:host_target:/srv/target:src/A.kt",
                    "diff:host_target:/srv/target",
                ),
                recordedActions,
            )
            assertTrue(recordedActions.none { it.contains("host_active") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun openBatchDiffReviewConcurrentlyFetchesSshAndCloudAndIsolatesHostFailure() = runBlocking {
        seedSshHost(hostId = "host_a", label = "prod-api-01", workspace = "/srv/api")
        seedSshHost(hostId = "host_b", label = "worker-02", workspace = "/srv/worker")
        seedCloudProject(projectId = "proj_cloud_1", label = "cloud-worker", workspacePath = "agynt/main")

        val parentConv = seedConversation(
            convId = "parent_diff_iso",
            title = "Parent Batch",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
        )
        val childA = seedConversation(
            convId = "child_diff_a",
            title = "SSH A",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_a",
            workspacePath = "/srv/api",
        )
        val childB = seedConversation(
            convId = "child_diff_b",
            title = "SSH B",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_b",
            workspacePath = "/srv/worker",
        )
        val childCloud = seedConversation(
            convId = "child_diff_cloud",
            title = "Cloud Worker",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            workspacePath = "agynt/main",
        )
        app.conversationStore.syncMessages(
            childCloud.conversationId,
            listOf(
                TimelineItem.ToolCallBlock(
                    id = "tool_cloud_1",
                    toolCallId = "tc_1",
                    title = "edit_file src/CloudWorker.kt",
                    kind = "edit",
                    status = "completed",
                    detail = """
                        ```diff
                        --- a/src/CloudWorker.kt
                        +++ b/src/CloudWorker.kt
                        @@ -1,2 +1,2 @@
                        -val retries = 1
                        +val retries = 3
                        ```
                    """.trimIndent(),
                ),
            ),
        )

        val batch = app.orchestrationBatchStore.getOrCreateBatchForTurn(
            parentConversationId = parentConv.conversationId,
            parentTurnKey = "turn_diff_iso",
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = childA.conversationId,
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
            ),
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = childB.conversationId,
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "worker-02",
                workspacePath = "/srv/worker",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
            ),
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = childCloud.conversationId,
                targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                hostLabel = "cloud-worker",
                workspacePath = "agynt/main",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
            ),
        )

        val sshADiff = """
            ===AGYNT_DIFF_UNSTAGED===
            diff --git a/src/Auth.kt b/src/Auth.kt
            --- a/src/Auth.kt
            +++ b/src/Auth.kt
            @@ -1,2 +1,3 @@
             class Auth {
            +    fun check() = true
             }
        """.trimIndent()

        val (vm, store) = newViewModel(
            remoteDiffFetcher = { host, _, _ ->
                if (host.hostId == "host_b") {
                    throw IOException("Connection timed out to worker-02")
                }
                sshADiff
            },
        )
        try {
            vm.openBatchDiffReview(batch.batchId)
            waitUntil {
                val s = vm.batchDiffReviewState.value
                s != null && !s.isLoading && s.hosts.size == 3 && s.hosts.none { it.diffState.isLoading }
            }

            val state = vm.batchDiffReviewState.value!!
            assertEquals(3, state.hosts.size)

            val hostAState = state.hosts.first { it.childConversationId == childA.conversationId }
            assertNull(hostAState.diffState.errorMessage)
            assertEquals(1, hostAState.diffState.parsed.workspace.unstaged.size)
            assertEquals("host_a", hostAState.diffState.parsed.workspace.unstaged.single().hostId)
            assertEquals(
                childA.conversationId,
                hostAState.diffState.parsed.workspace.unstaged.single().childConversationId,
            )

            val hostBState = state.hosts.first { it.childConversationId == childB.conversationId }
            assertNotNull(hostBState.diffState.errorMessage)
            assertTrue(hostBState.diffState.errorMessage!!.contains("timed out", ignoreCase = true))

            val cloudState = state.hosts.first { it.childConversationId == childCloud.conversationId }
            assertTrue(cloudState.isCloud)
            assertNull(cloudState.diffState.errorMessage)
            assertEquals(1, cloudState.diffState.parsed.workspace.totalFiles)
            assertEquals("src/CloudWorker.kt", cloudState.diffState.parsed.workspace.allBlocks.single().filePath)
            assertEquals(
                childCloud.conversationId,
                cloudState.diffState.parsed.workspace.allBlocks.single().childConversationId,
            )
        } finally {
            store.clear()
        }
    }

    @Test
    fun submitBatchDiffReviewRoutesFollowupsPerChildConversationWithoutTouchingUnrelatedHosts() = runBlocking {
        seedSshHost(hostId = "host_a", label = "prod-api-01", workspace = "/srv/api")
        seedSshHost(hostId = "host_b", label = "worker-02", workspace = "/srv/worker")
        seedSshHost(hostId = "host_c", label = "cache-03", workspace = "/srv/cache")

        val sentByHost = CopyOnWriteArrayList<Pair<String, String>>()
        app.remoteOrchestrationCoordinator.remoteTransportFactory = { host, _, _ ->
            RecordingAcpTransport { prompt ->
                sentByHost += host.hostId to prompt
            }
        }

        val childA = seedConversation(
            convId = "child_rev_a",
            title = "A",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_a",
            workspacePath = "/srv/api",
        )
        val childB = seedConversation(
            convId = "child_rev_b",
            title = "B",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_b",
            workspacePath = "/srv/worker",
        )
        val childC = seedConversation(
            convId = "child_rev_c",
            title = "C",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_c",
            workspacePath = "/srv/cache",
        )

        val (vm, store) = newViewModel()
        try {
            val comments = listOf(
                DiffReviewComment(
                    id = "c1",
                    filePath = "src/Auth.kt",
                    startLine = 10,
                    endLine = 10,
                    note = "Use constant-time comparison",
                    hostId = "host_a",
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    childConversationId = childA.conversationId,
                ),
                DiffReviewComment(
                    id = "c2",
                    filePath = "src/Queue.kt",
                    startLine = 25,
                    endLine = 25,
                    note = "Increase batch flush size",
                    hostId = "host_b",
                    hostLabel = "worker-02",
                    workspacePath = "/srv/worker",
                    childConversationId = childB.conversationId,
                ),
            )

            vm.submitBatchDiffReview(comments)
            waitUntil { sentByHost.size >= 2 }

            assertEquals(2, sentByHost.size)
            val hostAPrompt = sentByHost.first { it.first == "host_a" }.second
            val hostBPrompt = sentByHost.first { it.first == "host_b" }.second
            assertTrue(hostAPrompt.contains("Use constant-time comparison"))
            assertFalse(hostAPrompt.contains("Increase batch flush size"))
            assertTrue(hostBPrompt.contains("Increase batch flush size"))
            assertFalse(hostBPrompt.contains("Use constant-time comparison"))
            assertTrue(sentByHost.none { it.first == "host_c" })
            assertTrue(app.conversationStore.loadMessages(childC.conversationId).isEmpty())
        } finally {
            store.clear()
        }
    }

    @Test
    fun stageHandoffPromptBuilderBoundsEachHostDiffExcerptTo4000Chars() {
        val hugeDiffA = buildString {
            repeat(300) { idx ->
                appendLine("+val lineA$idx = \"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"")
            }
        }
        val hugeDiffB = buildString {
            repeat(200) { idx ->
                appendLine("+val lineB$idx = \"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"")
            }
        }
        assertTrue(hugeDiffA.length > StageHandoffPromptBuilder.MAX_DIFF_EXCERPT_CHARS_PER_HOST)
        assertTrue(hugeDiffB.length > StageHandoffPromptBuilder.MAX_DIFF_EXCERPT_CHARS_PER_HOST)

        val boundedA = StageHandoffPromptBuilder.boundDiffExcerpt(hugeDiffA)
        val boundedB = StageHandoffPromptBuilder.boundDiffExcerpt(hugeDiffB)
        assertTrue(boundedA.length <= StageHandoffPromptBuilder.MAX_DIFF_EXCERPT_CHARS_PER_HOST)
        assertTrue(boundedB.length <= StageHandoffPromptBuilder.MAX_DIFF_EXCERPT_CHARS_PER_HOST)
        assertTrue(boundedA.contains("[diff truncated to 4000 chars]"))
        assertTrue(boundedB.contains("[diff truncated to 4000 chars]"))

        val prompt = StageHandoffPromptBuilder.buildStage2Prompt(
            instruction = "Run integration verification against the updated contract",
            selectedSources = listOf(
                StageHandoffSourceContext(
                    childConversationId = "c_a",
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    outcomeSummary = "Added token validation middleware",
                    changedFiles = listOf("src/Auth.kt"),
                    rawDiffExcerpt = hugeDiffA,
                ),
                StageHandoffSourceContext(
                    childConversationId = "c_b",
                    hostLabel = "worker-02",
                    workspacePath = "/srv/worker",
                    outcomeSummary = "Updated retry backoff",
                    changedFiles = listOf("src/Queue.kt"),
                    rawDiffExcerpt = hugeDiffB,
                ),
            ),
        )

        assertTrue(prompt.contains("[Stage 2 Handoff]"))
        assertTrue(prompt.contains("Run integration verification against the updated contract"))
        assertTrue(prompt.contains("Added token validation middleware"))
        assertTrue(prompt.contains("Updated retry backoff"))
        assertTrue(prompt.length < hugeDiffA.length + hugeDiffB.length)
    }

    @Test
    fun orchestrationBatchStorePersistsStageIndexMigratesExistingV9TableAndSupportsDepth2() {
        // 1. Verify idempotent migration on an existing v9 table lacking stage_index
        val helper = AgyntDbHelper(app, "stage_migration_test_${System.nanoTime()}.db")
        val memDb = SQLiteDatabase.create(null)
        try {
            memDb.execSQL(
                """
                CREATE TABLE orchestration_batch_tasks (
                    batch_id TEXT NOT NULL,
                    child_conversation_id TEXT NOT NULL,
                    target_type TEXT NOT NULL,
                    host_label TEXT NOT NULL,
                    workspace_path TEXT NOT NULL,
                    status TEXT NOT NULL,
                    outcome_summary TEXT,
                    error_message TEXT,
                    changed_files_json TEXT NOT NULL DEFAULT '[]',
                    pending_approval_id TEXT,
                    pending_approval_title TEXT,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (batch_id, child_conversation_id)
                )
                """.trimIndent(),
            )
            memDb.execSQL(
                """
                INSERT INTO orchestration_batch_tasks
                    (batch_id, child_conversation_id, target_type, host_label, workspace_path, status, updated_at)
                VALUES ('b_legacy', 'c_legacy', 'remote_ssh', 'legacy-host', '/srv/legacy', 'completed', '2026-01-01T00:00:00Z')
                """.trimIndent(),
            )

            // Calling twice must be safe and idempotent
            helper.ensureOrchestrationBatchStageColumn(memDb)
            helper.ensureOrchestrationBatchStageColumn(memDb)

            memDb.rawQuery(
                "SELECT stage_index FROM orchestration_batch_tasks WHERE batch_id = 'b_legacy'",
                null,
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        } finally {
            memDb.close()
            helper.close()
        }

        // 2. Verify MAX_SYNTHESIS_DEPTH == 2 and Stage-2 task resets synthesis_triggered
        assertEquals(2, OrchestrationBatchRecord.MAX_SYNTHESIS_DEPTH)
        val batch = app.orchestrationBatchStore.getOrCreateBatchForTurn(
            parentConversationId = "parent_stage2_depth",
            parentTurnKey = "turn_stage2_depth",
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = "child_s1",
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "host-1",
                workspacePath = "/srv/1",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                stageIndex = 1,
            ),
        )

        // Stage-1 auto-synthesis succeeds once, then duplicate Stage-1 auto-synthesis is blocked
        val claim1 = app.orchestrationBatchStore.tryClaimSynthesis(batch.batchId, manual = false)
        assertNotNull(claim1)
        app.orchestrationBatchStore.markSynthesisFinished(batch.batchId, "msg_s1", succeeded = true)
        assertNull(app.orchestrationBatchStore.tryClaimSynthesis(batch.batchId, manual = false))

        // Adding a Stage-2 task resets synthesis_triggered and allows Stage-2 synthesis at depth 2
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = "child_s2",
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "host-2",
                workspacePath = "/srv/2",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                stageIndex = 2,
            ),
        )

        val reloaded = app.orchestrationBatchStore.getBatch(batch.batchId)!!
        assertEquals(listOf(1, 2), reloaded.tasks.map { it.stageIndex })

        val claim2 = app.orchestrationBatchStore.tryClaimSynthesis(batch.batchId, manual = false)
        assertNotNull(claim2)
        app.orchestrationBatchStore.markSynthesisFinished(batch.batchId, "msg_s2", succeeded = true)
        // Depth 2 reached: no further auto-synthesis allowed
        assertNull(app.orchestrationBatchStore.tryClaimSynthesis(batch.batchId, manual = false))
    }

    @Test
    fun dispatchChainedStage2TaskRequiresActionGuardApprovalAndGroupsIntoSameBatch() = runBlocking {
        seedSshHost(hostId = "host_s1", label = "prod-api-01", workspace = "/srv/api")
        seedSshHost(hostId = "host_s2", label = "staging-qa-02", workspace = "/srv/qa")

        val dispatchedPrompts = CopyOnWriteArrayList<String>()
        app.remoteOrchestrationCoordinator.remoteTransportFactory = { _, _, _ ->
            RecordingAcpTransport { prompt ->
                dispatchedPrompts += prompt
            }
        }

        val parentConv = seedConversation(
            convId = "parent_chain_guard",
            title = "Chained Parent",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
        )
        val childS1 = seedConversation(
            convId = "child_chain_s1",
            title = "Stage 1",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_s1",
            workspacePath = "/srv/api",
        )
        val batch = app.orchestrationBatchStore.getOrCreateBatchForTurn(
            parentConversationId = parentConv.conversationId,
            parentTurnKey = "turn_chain_guard",
        )
        app.orchestrationBatchStore.addTaskToBatch(
            batch.batchId,
            OrchestrationBatchTaskRecord(
                batchId = batch.batchId,
                childConversationId = childS1.conversationId,
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                outcomeSummary = "Endpoint implemented and unit tested.",
                stageIndex = 1,
            ),
        )
        app.conversationStore.syncMessages(
            parentConv.conversationId,
            listOf(
                TimelineItem.HandoffCard(
                    id = "hc_s1",
                    targetConversationId = childS1.conversationId,
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    promptPreview = "Implement API endpoint",
                    status = "completed",
                    batchId = batch.batchId,
                    stageIndex = 1,
                ),
            ),
        )

        val (vm, store) = newViewModel()
        try {
            vm.openConversation(parentConv.conversationId)
            waitUntil { vm.activeConversationId.value == parentConv.conversationId }

            // 1. DENY via Action Guard: Stage-2 task must NOT be dispatched
            val denyJob = launch {
                waitUntil { app.actionGuardBroker.pendingGuard.value != null }
                val req = app.actionGuardBroker.pendingGuard.value!!
                assertEquals("dispatch_remote_task", req.toolName)
                app.actionGuardBroker.resolve(req.requestId, ActionGuardDecision.DENY)
            }

            vm.dispatchChainedStage2Task(
                batchId = batch.batchId,
                selectedSourceConversationIds = setOf(childS1.conversationId),
                targetHostId = "host_s2",
                targetProjectId = null,
                targetWorkspacePath = "/srv/qa",
                instruction = "Run QA smoke suite",
            )
            denyJob.join()
            delay(150L)

            assertEquals(1, app.orchestrationBatchStore.getBatch(batch.batchId)!!.tasks.size)
            assertTrue(dispatchedPrompts.isEmpty())

            // 2. ALLOW_ONCE via Action Guard: Stage-2 task dispatches into the same batch with stageIndex = 2
            val allowJob = launch {
                waitUntil { app.actionGuardBroker.pendingGuard.value != null }
                val req = app.actionGuardBroker.pendingGuard.value!!
                assertEquals("dispatch_remote_task", req.toolName)
                app.actionGuardBroker.resolve(req.requestId, ActionGuardDecision.ALLOW_ONCE)
            }

            vm.dispatchChainedStage2Task(
                batchId = batch.batchId,
                selectedSourceConversationIds = setOf(childS1.conversationId),
                targetHostId = "host_s2",
                targetProjectId = null,
                targetWorkspacePath = "/srv/qa",
                instruction = "Run QA smoke suite",
            )
            allowJob.join()

            waitUntil {
                (app.orchestrationBatchStore.getBatch(batch.batchId)?.tasks?.size ?: 0) >= 2
            }

            val updatedBatch = app.orchestrationBatchStore.getBatch(batch.batchId)!!
            assertEquals(2, updatedBatch.tasks.size)
            assertEquals(listOf(1, 2), updatedBatch.tasks.map { it.stageIndex })
            assertEquals("staging-qa-02", updatedBatch.tasks[1].hostLabel)

            val persistedParentItems = app.conversationStore.loadMessages(parentConv.conversationId)
            val grouped = groupChatTimeline(persistedParentItems)
            val batchGroups = grouped.filterIsInstance<ChatDisplayEntry.OrchestrationBatchGroup>()
            assertEquals(1, batchGroups.size)
            assertEquals(batch.batchId, batchGroups.single().batchId)
            assertEquals(listOf(1, 2), batchGroups.single().cards.map { it.stageIndex })
        } finally {
            store.clear()
        }
    }
}
