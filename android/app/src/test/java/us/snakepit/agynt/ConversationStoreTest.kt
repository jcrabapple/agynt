package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.ComposerAttachment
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
    fun persistsComposerDraftAttachmentsAndUserMessageAttachmentBadges() {
        val (helper, store) = newStore()
        try {
            val conv = ConversationRecord(
                conversationId = "c_att",
                workspacePath = "/root/agynt",
                title = "Attachments",
                updatedAt = "2026-12-29T03:00:00Z",
                createdAt = "2026-12-29T03:00:00Z",
            )
            store.upsertConversation(conv)

            val draftPhoto = ComposerAttachment(
                id = "att_1",
                displayName = "receipt.jpg",
                storedName = "11111111_receipt.jpg",
                guestPath = "/root/agynt/incoming/11111111_receipt.jpg",
                localPath = "/data/user/0/us.snakepit.agynt/files/workspace/incoming/11111111_receipt.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 4096L,
                isImage = true,
            )
            val sentPdf = ComposerAttachment(
                id = "att_2",
                displayName = "invoice.pdf",
                storedName = "22222222_invoice.pdf",
                guestPath = "/root/agynt/incoming/22222222_invoice.pdf",
                localPath = "/data/user/0/us.snakepit.agynt/files/workspace/incoming/22222222_invoice.pdf",
                mimeType = "application/pdf",
                sizeBytes = 8192L,
                isImage = false,
            )

            // Attachment-only draft (blank text) must still persist
            store.saveDraft("c_att", "", listOf(draftPhoto))
            val loadedDraft = store.loadComposerDraft("c_att")
            assertEquals("", loadedDraft.text)
            assertEquals(listOf(draftPhoto), loadedDraft.attachments)

            // UserMessage with attachments must round-trip through metadata_json
            store.replaceMessages(
                "c_att",
                listOf(
                    TimelineItem.UserMessage("u1", "Review this invoice", listOf(sentPdf)),
                    TimelineItem.AssistantMessage("a1", "Reviewed."),
                ),
            )
            val loadedMessages = store.loadMessages("c_att")
            val userMsg = loadedMessages[0] as TimelineItem.UserMessage
            assertEquals("Review this invoice", userMsg.text)
            assertEquals(listOf(sentPdf), userMsg.attachments)

            // Referenced attachment paths include both draft and sent message attachments
            val referenced = store.listReferencedAttachmentPaths()
            assertTrue(draftPhoto.localPath in referenced)
            assertTrue(sentPdf.localPath in referenced)

            // Deleting the conversation cascades and clears referenced paths
            store.deleteConversation("c_att")
            assertTrue(store.listReferencedAttachmentPaths().isEmpty())
            assertTrue(store.loadComposerDraft("c_att").attachments.isEmpty())
        } finally {
            helper.close()
        }
    }
}
