package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationStoreTest {

    private fun newStore(): Pair<AgyntDbHelper, ConversationStore> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        return helper to ConversationStore(helper)
    }

    @Test
    fun ordersPinnedFirstThenUpdatedDescAndCascadesDelete() {
        val (helper, store) = newStore()
        try {
            val older = ConversationRecord(
                conversationId = "c1",
                workspacePath = "/root/agynt",
                title = "Older",
                updatedAt = "2026-12-29T01:00:00Z",
                createdAt = "2026-12-29T01:00:00Z",
            )
            val newer = ConversationRecord(
                conversationId = "c2",
                workspacePath = "/root/agynt",
                title = "Newer",
                updatedAt = "2026-12-29T02:00:00Z",
                createdAt = "2026-12-29T02:00:00Z",
            )
            val pinned = ConversationRecord(
                conversationId = "c3",
                workspacePath = "/root/agynt",
                title = "Pinned",
                isPinned = true,
                updatedAt = "2026-12-28T12:00:00Z",
                createdAt = "2026-12-28T12:00:00Z",
            )
            store.upsertConversation(older)
            store.upsertConversation(newer)
            store.upsertConversation(pinned)

            assertEquals(listOf("c3", "c2", "c1"), store.listConversations().map { it.conversationId })

            store.updateTitle("c2", "Renamed")
            assertEquals("Renamed", store.getConversation("c2")?.title)

            store.saveDraft("c2", "half typed")
            assertEquals("half typed", store.loadDraft("c2"))

            store.replaceMessages(
                "c2",
                listOf(
                    TimelineItem.UserMessage("u1", "Hi"),
                    TimelineItem.ThoughtBlock("th1", "Thinking"),
                    TimelineItem.ToolCallBlock("t1", "call_1", "Read SOUL.md", "read", "completed", "ok"),
                    TimelineItem.AssistantMessage("a1", "Hello!"),
                    TimelineItem.SystemNotice("s1", "Done", isError = false),
                ),
            )
            val loaded = store.loadMessages("c2")
            assertEquals(5, loaded.size)
            assertTrue(loaded[0] is TimelineItem.UserMessage)
            assertTrue(loaded[1] is TimelineItem.ThoughtBlock)
            assertEquals("call_1", (loaded[2] as TimelineItem.ToolCallBlock).toolCallId)
            assertEquals("Hello!", (loaded[3] as TimelineItem.AssistantMessage).text)
            assertTrue(loaded[4] is TimelineItem.SystemNotice)

            store.deleteConversation("c2")
            assertNull(store.getConversation("c2"))
            assertTrue(store.loadMessages("c2").isEmpty())
            assertEquals("", store.loadDraft("c2"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun roundTripsSystemNoticeRecoveryMetadataWithoutSchemaMigration() {
        val (helper, store) = newStore()
        try {
            val conv = ConversationRecord(
                conversationId = "c_recovery",
                workspacePath = "/repo",
                title = "Fix auth",
                updatedAt = "2026-12-29T03:00:00Z",
                createdAt = "2026-12-29T03:00:00Z",
            )
            store.upsertConversation(conv)
            store.replaceMessages(
                "c_recovery",
                listOf(
                    TimelineItem.UserMessage("u1", "Patch refreshToken"),
                    TimelineItem.SystemNotice(
                        id = "err_1",
                        message = "Connection lost mid-reply.",
                        isError = true,
                        recoveryAction = "reconnect",
                        failedPrompt = "Patch refreshToken",
                        technicalDetail = "Remote agy acp disconnected (exit 255)",
                    ),
                ),
            )
            val loaded = store.loadMessages("c_recovery")
            assertEquals(2, loaded.size)
            val notice = loaded[1] as TimelineItem.SystemNotice
            assertTrue(notice.isError)
            assertEquals("Connection lost mid-reply.", notice.message)
            assertEquals("reconnect", notice.recoveryAction)
            assertEquals("Patch refreshToken", notice.failedPrompt)
            assertEquals("Remote agy acp disconnected (exit 255)", notice.technicalDetail)
        } finally {
            helper.close()
        }
    }
}
