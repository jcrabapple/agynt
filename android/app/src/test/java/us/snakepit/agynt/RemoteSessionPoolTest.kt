package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.ui.RemoteOutcomeExtractor
import us.snakepit.agynt.ui.RemoteSessionHandle
import us.snakepit.agynt.ui.RemoteSessionPool

class RemoteSessionPoolTest {

    @Test
    fun poolAllowsMultipleConcurrentHandlesWithoutEvictingActiveOnes() {
        var now = 1_000L
        val pool = RemoteSessionPool(maxHandles = 4, clockMs = { now.also { now += 100L } })

        val h1 = RemoteSessionHandle(
            conversationId = "rconv_1",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_1",
            targetLabel = "workstation",
            workspacePath = "~/src/agynt",
            executionJob = Job(),
        )
        val h2 = RemoteSessionHandle(
            conversationId = "cconv_2",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "proj_cloud_1",
            targetLabel = "agynt",
            workspacePath = "agynt",
            executionJob = Job(),
        )
        val h3 = RemoteSessionHandle(
            conversationId = "rconv_3",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_2",
            targetLabel = "buildbox",
            workspacePath = "~/repo",
            executionJob = Job(),
        )
        val h4 = RemoteSessionHandle(
            conversationId = "cconv_4",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "proj_cloud_2",
            targetLabel = "docs",
            workspacePath = "docs",
            executionJob = Job(),
        )

        assertTrue(pool.put(h1).isEmpty())
        assertTrue(pool.put(h2).isEmpty())
        assertTrue(pool.put(h3).isEmpty())
        assertTrue(pool.put(h4).isEmpty())

        assertEquals(4, pool.size())
        assertTrue(pool.hasAnyBusy())
        assertNotNull(pool.get("rconv_1"))
        assertNotNull(pool.get("cconv_2"))
        assertNotNull(pool.get("rconv_3"))
        assertNotNull(pool.get("cconv_4"))
    }

    @Test
    fun poolEvictsIdleCompletedHandleBeforeBusyHandles() {
        var now = 1_000L
        val pool = RemoteSessionPool(maxHandles = 4, clockMs = { now.also { now += 100L } })

        val busy1 = RemoteSessionHandle(
            conversationId = "rconv_busy_1",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_1",
            targetLabel = "box1",
            workspacePath = "~/a",
            executionJob = CompletableDeferred<Unit>(),
        )
        val idle2 = RemoteSessionHandle(
            conversationId = "rconv_idle_2",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_1",
            targetLabel = "box2",
            workspacePath = "~/b",
            executionJob = null,
        )
        val busy3 = RemoteSessionHandle(
            conversationId = "cconv_busy_3",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "p3",
            targetLabel = "cloud3",
            workspacePath = "cloud3",
            executionJob = CompletableDeferred<Unit>(),
        )
        val busy4 = RemoteSessionHandle(
            conversationId = "rconv_busy_4",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "host_2",
            targetLabel = "box4",
            workspacePath = "~/d",
            executionJob = CompletableDeferred<Unit>(),
        )
        val incoming5 = RemoteSessionHandle(
            conversationId = "cconv_new_5",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "p5",
            targetLabel = "cloud5",
            workspacePath = "cloud5",
            executionJob = CompletableDeferred<Unit>(),
        )

        pool.put(busy1)
        pool.put(idle2)
        pool.put(busy3)
        pool.put(busy4)

        val evicted = pool.put(incoming5)
        assertEquals(1, evicted.size)
        assertEquals("rconv_idle_2", evicted.first().conversationId)
        assertNull(pool.get("rconv_idle_2"))
        assertNotNull(pool.get("rconv_busy_1"))
        assertNotNull(pool.get("cconv_busy_3"))
        assertNotNull(pool.get("rconv_busy_4"))
        assertNotNull(pool.get("cconv_new_5"))
        assertEquals(4, pool.size())
    }

    @Test
    fun poolProtectsActiveConversationIdDuringEviction() {
        var now = 1_000L
        val pool = RemoteSessionPool(maxHandles = 2, clockMs = { now.also { now += 100L } })

        val oldest = RemoteSessionHandle(
            conversationId = "rconv_oldest_viewed",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box1",
            workspacePath = "~/a",
        )
        val second = RemoteSessionHandle(
            conversationId = "rconv_second",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box2",
            workspacePath = "~/b",
        )
        val third = RemoteSessionHandle(
            conversationId = "cconv_third",
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = "p3",
            targetLabel = "cloud3",
            workspacePath = "cloud3",
        )

        pool.put(oldest)
        pool.put(second)

        val evicted = pool.put(third, protectedConversationId = "rconv_oldest_viewed")
        assertEquals(1, evicted.size)
        assertEquals("rconv_second", evicted.first().conversationId)
        assertNotNull(pool.get("rconv_oldest_viewed"))
        assertNotNull(pool.get("cconv_third"))
        assertFalse(pool.hasAnyBusy())
    }

    @Test
    fun remoteOutcomeExtractorExtractsChangedFilesLatestReplyAndErrors() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "Fix the backoff timer"),
            TimelineItem.ToolCallBlock(
                id = "t1",
                toolCallId = "tc1",
                title = "Edit file android/app/src/main/java/SshClient.kt",
                kind = "edit",
                status = "completed",
                detail = "Updated backoff logic in SshClient.kt and SshClientTest.kt",
            ),
            TimelineItem.ToolCallBlock(
                id = "t2",
                toolCallId = "tc2",
                title = "Run gradle test",
                kind = "bash",
                status = "completed",
                detail = "62/62 tests passed",
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = "## Summary\n- Fixed backoff timer in SshClient and passed 62/62 tests.",
            ),
        )

        val files = RemoteOutcomeExtractor.extractChangedFiles(items)
        assertEquals(
            listOf("android/app/src/main/java/SshClient.kt", "SshClient.kt", "SshClientTest.kt"),
            files,
        )

        val reply = RemoteOutcomeExtractor.extractLatestReply(items)
        assertTrue(reply!!.contains("Fixed backoff timer"))

        val concise = RemoteOutcomeExtractor.extractConciseOutcome(items)
        assertEquals("Summary Fixed backoff timer in SshClient and passed 62/62 tests.", concise)

        val errState = SessionUiState(
            items = listOf(TimelineItem.SystemNotice("e1", "SSH auth failed", isError = true)),
            status = "error",
            errorMessage = null,
        )
        assertEquals("SSH auth failed", RemoteOutcomeExtractor.extractLatestError(errState))
    }

    @Test
    fun poolEvictsNonApprovalBusyHandleBeforeAwaitingApprovalHandle() {
        var now = 1_000L
        val pool = RemoteSessionPool(maxHandles = 2, clockMs = { now.also { now += 100L } })

        val approvalCtrl = createControllerWithStatus(
            status = "awaiting_approval",
            pendingPermission = us.snakepit.agynt.acp.PendingPermission(
                requestId = "req_1",
                toolCallId = "tc_1",
                title = "Run rm -rf build",
                kind = "bash",
                summary = "Run rm -rf build",
                rawInputJson = null,
                options = emptyList(),
            ),
        )
        val streamingCtrl = createControllerWithStatus(status = "streaming")

        val oldestApproval = RemoteSessionHandle(
            conversationId = "rconv_approval_oldest",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box1",
            workspacePath = "~/a",
            controller = approvalCtrl,
            executionJob = CompletableDeferred<Unit>(),
        )
        val newerBusy = RemoteSessionHandle(
            conversationId = "rconv_busy_newer",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box2",
            workspacePath = "~/b",
            controller = streamingCtrl,
            executionJob = CompletableDeferred<Unit>(),
        )
        val incoming = RemoteSessionHandle(
            conversationId = "rconv_incoming",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h2",
            targetLabel = "box3",
            workspacePath = "~/c",
            executionJob = CompletableDeferred<Unit>(),
        )

        pool.put(oldestApproval)
        pool.put(newerBusy)
        assertTrue(oldestApproval.isAwaitingApproval)
        assertFalse(newerBusy.isAwaitingApproval)

        val evicted = pool.put(incoming)
        assertEquals(1, evicted.size)
        assertEquals("rconv_busy_newer", evicted.first().conversationId)
        assertNotNull(pool.get("rconv_approval_oldest"))
        assertNotNull(pool.get("rconv_incoming"))
        assertNull(pool.get("rconv_busy_newer"))
    }

    @Test
    fun poolEvictsOldestAwaitingApprovalWhenAllEligibleHandlesAwaitApproval() {
        var now = 1_000L
        val pool = RemoteSessionPool(maxHandles = 2, clockMs = { now.also { now += 100L } })

        val approval1 = RemoteSessionHandle(
            conversationId = "rconv_approval_1",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box1",
            workspacePath = "~/a",
            controller = createControllerWithStatus(status = "awaiting_approval"),
        )
        val approval2 = RemoteSessionHandle(
            conversationId = "rconv_approval_2",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h1",
            targetLabel = "box2",
            workspacePath = "~/b",
            controller = createControllerWithStatus(status = "awaiting_approval"),
        )
        val incoming = RemoteSessionHandle(
            conversationId = "rconv_incoming",
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = "h2",
            targetLabel = "box3",
            workspacePath = "~/c",
        )

        pool.put(approval1)
        pool.put(approval2)

        val evicted = pool.put(incoming)
        assertEquals(1, evicted.size)
        assertEquals("rconv_approval_1", evicted.first().conversationId)
        assertNull(pool.get("rconv_approval_1"))
        assertNotNull(pool.get("rconv_approval_2"))
        assertNotNull(pool.get("rconv_incoming"))
    }

    private fun createControllerWithStatus(
        status: String,
        pendingPermission: us.snakepit.agynt.acp.PendingPermission? = null,
    ): us.snakepit.agynt.acp.AcpSessionController {
        val fakeTransport = object : us.snakepit.agynt.acp.AcpTransport {
            override val state: kotlinx.coroutines.flow.StateFlow<us.snakepit.agynt.acp.TransportState> =
                kotlinx.coroutines.flow.MutableStateFlow(us.snakepit.agynt.acp.TransportState.Connected)
            override val incomingFrames: kotlinx.coroutines.flow.SharedFlow<kotlinx.serialization.json.JsonObject> =
                kotlinx.coroutines.flow.MutableSharedFlow()
            override val stderrTail: kotlinx.coroutines.flow.StateFlow<List<String>> =
                kotlinx.coroutines.flow.MutableStateFlow(emptyList())
            override suspend fun connect() = Unit
            override suspend fun send(frame: kotlinx.serialization.json.JsonObject) = Unit
            override suspend fun disconnect(graceful: Boolean) = Unit
        }
        val ctrl = us.snakepit.agynt.acp.AcpSessionController(
            transport = fakeTransport,
            target = us.snakepit.agynt.acp.ExecutionTarget.RemoteSsh("h1", "~/a"),
        )
        val stateField = ctrl.javaClass.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(ctrl) as kotlinx.coroutines.flow.MutableStateFlow<SessionUiState>
        flow.value = flow.value.copy(status = status, pendingPermission = pendingPermission)
        return ctrl
    }
}
