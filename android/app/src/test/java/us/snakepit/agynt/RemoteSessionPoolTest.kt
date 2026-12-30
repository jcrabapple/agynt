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
}
