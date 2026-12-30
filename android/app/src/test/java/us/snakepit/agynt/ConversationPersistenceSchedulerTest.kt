package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationPersistSnapshot
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationPersistenceSchedulerTest {

    private fun newEnv(): Triple<AgyntDbHelper, ConversationStore, TestScope> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = ConversationStore(helper)
        val dispatcher = StandardTestDispatcher()
        return Triple(helper, store, TestScope(dispatcher))
    }

    private fun snapshot(
        conversationId: String,
        status: String,
        items: List<TimelineItem>,
        title: String = "Test Chat",
        mode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
    ): ConversationPersistSnapshot = ConversationPersistSnapshot(
        conversationId = conversationId,
        mode = mode,
        hostId = if (mode == ConversationRecord.MODE_PROJECT_SSH) "host_1" else null,
        workspacePath = "/root/agynt",
        agentId = if (mode == ConversationRecord.MODE_ASSISTANT_LOCAL) "agy" else null,
        state = SessionUiState(
            sessionId = "sid_1",
            title = title,
            status = status,
            items = items,
        ),
    )

    @Test
    fun midStreamChunksTriggerZeroWidgetAndSidebarRefreshesAndFlushAtMostOncePerSecond() {
        val (helper, store, testScope) = newEnv()
        try {
            val dispatcher = testScope.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            var widgetRefreshes = 0
            val invalidatedModes = mutableListOf<String>()
            val scheduler = ConversationPersistenceScheduler(
                scope = testScope,
                conversationStore = store,
                ioDispatcher = dispatcher,
                coalesceIntervalMs = 1_000L,
                clockMs = { testScope.testScheduler.currentTime },
                onConversationsListInvalidated = { invalidatedModes.add(it) },
                onWidgetsInvalidated = { widgetRefreshes++ },
            )

            // Initial turn start: status -> "streaming", 2 items
            val userMsg = TimelineItem.UserMessage("u1", "Explain SQLite WAL")
            scheduler.schedule(snapshot("c1", "streaming", listOf(userMsg, TimelineItem.AssistantMessage("a1", "WAL"))))
            testScope.runCurrent()

            assertEquals(1, widgetRefreshes)
            assertEquals(listOf(ConversationRecord.MODE_ASSISTANT_LOCAL), invalidatedModes)

            // 50 rapid streaming chunks over 900ms: should NOT flush yet, 0 widget/list refreshes
            var text = "WAL"
            for (i in 1..50) {
                text += " w$i"
                scheduler.schedule(snapshot("c1", "streaming", listOf(userMsg, TimelineItem.AssistantMessage("a1", text))))
                testScope.advanceTimeBy(18L)
                testScope.runCurrent()
            }
            assertEquals("Mid-stream chunks must not refresh widgets", 1, widgetRefreshes)
            assertEquals("Mid-stream chunks must not refresh sidebar lists", 1, invalidatedModes.size)
            assertEquals("WAL", (store.loadMessages("c1")[1] as TimelineItem.AssistantMessage).text)

            // Crossing the 1,000ms coalesce boundary flushes latest text with 0 widget/list refreshes
            testScope.advanceTimeBy(200L)
            testScope.runCurrent()
            assertEquals(text, (store.loadMessages("c1")[1] as TimelineItem.AssistantMessage).text)
            assertEquals("Coalesced mid-stream flush must not refresh widgets", 1, widgetRefreshes)
            assertEquals("Coalesced mid-stream flush must not refresh sidebar lists", 1, invalidatedModes.size)

            // Title change triggers immediate flush + widget/list refresh
            scheduler.schedule(
                snapshot(
                    conversationId = "c1",
                    status = "streaming",
                    items = listOf(userMsg, TimelineItem.AssistantMessage("a1", "$text more")),
                    title = "SQLite WAL Guide",
                ),
            )
            testScope.runCurrent()
            assertEquals(2, widgetRefreshes)
            assertEquals(2, invalidatedModes.size)
            assertEquals("SQLite WAL Guide", store.getConversation("c1")?.title)

            // Turn completion (streaming -> idle) triggers immediate flush + widget/list refresh
            val finalText = "$text more done."
            scheduler.schedule(
                snapshot(
                    conversationId = "c1",
                    status = "idle",
                    items = listOf(userMsg, TimelineItem.AssistantMessage("a1", finalText)),
                    title = "SQLite WAL Guide",
                ),
            )
            testScope.runCurrent()
            assertEquals(3, widgetRefreshes)
            assertEquals(3, invalidatedModes.size)
            assertEquals(finalText, (store.loadMessages("c1")[1] as TimelineItem.AssistantMessage).text)
            assertEquals("idle", store.getConversation("c1")?.status)
        } finally {
            helper.close()
        }
    }

    @Test
    fun flushesImmediatelyOnItemCountChangeConversationSwitchBackgroundAndShutdown() {
        val (helper, store, testScope) = newEnv()
        try {
            val dispatcher = testScope.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            val scheduler = ConversationPersistenceScheduler(
                scope = testScope,
                conversationStore = store,
                ioDispatcher = dispatcher,
                coalesceIntervalMs = 1_000L,
                clockMs = { testScope.testScheduler.currentTime },
                shutdownScopeFactory = { testScope },
            )

            val u1 = TimelineItem.UserMessage("u1", "Hi")
            scheduler.schedule(snapshot("c1", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1"))))
            testScope.runCurrent()

            // Coalesced text update (pending, not yet flushed at t=100ms)
            testScope.advanceTimeBy(100L)
            scheduler.schedule(snapshot("c1", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1 + 2"))))
            testScope.runCurrent()
            assertEquals("Part 1", (store.loadMessages("c1")[1] as TimelineItem.AssistantMessage).text)

            // Conversation switch calls flushNow -> persists immediately without waiting 1,000ms
            scheduler.flushNow("c1")
            testScope.runCurrent()
            assertEquals("Part 1 + 2", (store.loadMessages("c1")[1] as TimelineItem.AssistantMessage).text)

            // New item added (item count 2 -> 3) flushes immediately
            testScope.advanceTimeBy(50L)
            val tool = TimelineItem.ToolCallBlock("tc1", "call_1", "Read", "read", "running", "")
            scheduler.schedule(snapshot("c1", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1 + 2"), tool)))
            testScope.runCurrent()
            assertEquals(3, store.loadMessages("c1").size)

            // Pending text update + app backgrounding (flushAllNow) flushes immediately
            testScope.advanceTimeBy(50L)
            val toolDone = tool.copy(status = "completed", detail = "ok")
            scheduler.schedule(snapshot("c1", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1 + 2"), toolDone)))
            testScope.runCurrent()
            assertEquals("running", (store.loadMessages("c1")[2] as TimelineItem.ToolCallBlock).status)

            scheduler.flushAllNow()
            testScope.runCurrent()
            assertEquals("completed", (store.loadMessages("c1")[2] as TimelineItem.ToolCallBlock).status)

            // Pending update + onCleared (flushAllForShutdown) flushes immediately
            testScope.advanceTimeBy(50L)
            val toolFinal = toolDone.copy(detail = "final output")
            scheduler.schedule(snapshot("c1", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1 + 2"), toolFinal)))
            testScope.runCurrent()
            scheduler.flushAllForShutdown()
            testScope.runCurrent()
            assertEquals("final output", (store.loadMessages("c1")[2] as TimelineItem.ToolCallBlock).detail)
        } finally {
            helper.close()
        }
    }

    @Test
    fun activeSshViewingSkipsBackgroundPersistenceWhileBackgroundSshPersists() {
        val activeState = SessionUiState(
            sessionId = "ssh_sid_1",
            status = "streaming",
            items = listOf(TimelineItem.AssistantMessage("a1", "Streaming remote output")),
        )
        assertFalse(
            "Active SSH conversation being viewed must skip persistRemoteBackgroundSnapshot",
            ConversationPersistenceScheduler.shouldPersistRemoteInBackground(isViewingThis = true, state = activeState),
        )
        assertTrue(
            "Background SSH conversation not being viewed must persist via persistRemoteBackgroundSnapshot",
            ConversationPersistenceScheduler.shouldPersistRemoteInBackground(isViewingThis = false, state = activeState),
        )
        assertFalse(
            "Empty background SSH state with no sessionId should not persist",
            ConversationPersistenceScheduler.shouldPersistRemoteInBackground(isViewingThis = false, state = SessionUiState()),
        )
    }

    @Test
    fun cancelPreventsDeletedConversationFromBeingResurrectedByPendingFlush() {
        val (helper, store, testScope) = newEnv()
        try {
            val dispatcher = testScope.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            val scheduler = ConversationPersistenceScheduler(
                scope = testScope,
                conversationStore = store,
                ioDispatcher = dispatcher,
                coalesceIntervalMs = 1_000L,
                clockMs = { testScope.testScheduler.currentTime },
            )

            val u1 = TimelineItem.UserMessage("u1", "Delete me")
            scheduler.schedule(snapshot("c_del", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "v1"))))
            testScope.runCurrent()

            testScope.advanceTimeBy(100L)
            scheduler.schedule(snapshot("c_del", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "v2"))))
            testScope.runCurrent()

            scheduler.cancel("c_del")
            store.deleteConversation("c_del")

            testScope.advanceTimeBy(2_000L)
            testScope.runCurrent()

            assertNull(store.getConversation("c_del"))
            assertTrue(store.loadMessages("c_del").isEmpty())
        } finally {
            helper.close()
        }
    }

    @Test
    fun flushAllForShutdownAndJoinFlushesPendingSnapshotsAndCancelsEphemeralScope() = runBlocking {
        val (helper, store, testScope) = newEnv()
        try {
            val scheduler = ConversationPersistenceScheduler(
                scope = testScope,
                conversationStore = store,
                ioDispatcher = Dispatchers.IO,
                coalesceIntervalMs = 5_000L,
                clockMs = { testScope.testScheduler.currentTime },
            )

            // Nothing pending -> returns null and joins immediately.
            assertNull(scheduler.flushAllForShutdown())
            assertTrue(scheduler.flushAllForShutdownAndJoin(timeoutMs = 1_000L))

            val u1 = TimelineItem.UserMessage("u1", "Save me on shutdown")
            scheduler.schedule(snapshot("c_shut", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1"))))
            // Let initial immediate flush settle on IO dispatcher.
            val initDeadline = System.currentTimeMillis() + 2_000L
            while (store.getConversation("c_shut") == null && System.currentTimeMillis() < initDeadline) {
                kotlinx.coroutines.delay(10)
            }

            // Queue a coalesced update that has not yet flushed.
            scheduler.schedule(snapshot("c_shut", "streaming", listOf(u1, TimelineItem.AssistantMessage("a1", "Part 1 + shutdown"))))

            val flushed = scheduler.flushAllForShutdownAndJoin(timeoutMs = 3_000L)
            assertTrue("Expected flushAllForShutdownAndJoin to complete before timeout", flushed)
            assertEquals("Part 1 + shutdown", (store.loadMessages("c_shut")[1] as TimelineItem.AssistantMessage).text)
        } finally {
            helper.close()
        }
    }
}
