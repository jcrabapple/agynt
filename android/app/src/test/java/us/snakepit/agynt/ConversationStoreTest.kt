package us.snakepit.agynt

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationPersistSnapshot
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationStoreTest {

    private data class MessageWriteAudit(
        val inserts: Int,
        val updates: Int,
        val deletes: Int,
        val updatedSeqs: List<Int>,
    ) {
        val totalWrites: Int get() = inserts + updates + deletes
    }

    private fun newStore(): Pair<AgyntDbHelper, ConversationStore> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        return helper to ConversationStore(helper)
    }

    private fun installMessageAuditTriggers(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS _test_msg_audit (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                op TEXT NOT NULL,
                seq INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS _trg_msg_ins AFTER INSERT ON messages
            BEGIN
                INSERT INTO _test_msg_audit(op, seq) VALUES ('I', NEW.seq);
            END;
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS _trg_msg_upd AFTER UPDATE ON messages
            BEGIN
                INSERT INTO _test_msg_audit(op, seq) VALUES ('U', NEW.seq);
            END;
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS _trg_msg_del AFTER DELETE ON messages
            BEGIN
                INSERT INTO _test_msg_audit(op, seq) VALUES ('D', OLD.seq);
            END;
            """.trimIndent(),
        )
    }

    private fun clearMessageAudit(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM _test_msg_audit")
    }

    private fun readMessageAudit(db: SQLiteDatabase): MessageWriteAudit {
        var inserts = 0
        var updates = 0
        var deletes = 0
        val updatedSeqs = mutableListOf<Int>()
        db.rawQuery("SELECT op, seq FROM _test_msg_audit ORDER BY id ASC", null).use { c ->
            while (c.moveToNext()) {
                when (c.getString(0)) {
                    "I" -> inserts++
                    "U" -> {
                        updates++
                        updatedSeqs.add(c.getInt(1))
                    }
                    "D" -> deletes++
                }
            }
        }
        return MessageWriteAudit(inserts, updates, deletes, updatedSeqs)
    }

    private fun readMessageRowIds(db: SQLiteDatabase, conversationId: String): List<Long> {
        val ids = mutableListOf<Long>()
        db.rawQuery(
            "SELECT id FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                ids.add(c.getLong(0))
            }
        }
        return ids
    }

    private fun seedConversation(store: ConversationStore, id: String, status: String = "idle"): ConversationRecord {
        val rec = ConversationRecord(
            conversationId = id,
            workspacePath = "/root/agynt",
            title = "Test Chat",
            status = status,
            updatedAt = "2026-12-29T01:00:00Z",
            createdAt = "2026-12-29T01:00:00Z",
        )
        store.upsertConversation(rec)
        return rec
    }

    private fun buildSeedMessages(count: Int): List<TimelineItem> = (1..count).map { i ->
        if (i % 2 == 1) {
            TimelineItem.UserMessage("u_$i", "User prompt #$i")
        } else {
            TimelineItem.AssistantMessage("a_$i", "Assistant response #$i")
        }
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
    fun upsertConversationPreservesMessagesWithZeroCascadeDeletes() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            installMessageAuditTriggers(db)
            val base = seedConversation(store, "c_upsert")
            val initialItems = buildSeedMessages(5)
            store.syncMessages("c_upsert", initialItems)
            val initialRowIds = readMessageRowIds(db, "c_upsert")

            clearMessageAudit(db)
            repeat(10) { idx ->
                store.upsertConversation(
                    base.copy(
                        title = "Updated Title $idx",
                        preview = "Preview $idx",
                        status = if (idx < 9) "streaming" else "idle",
                        updatedAt = "2026-12-29T01:00:0${idx}Z",
                    ),
                )
            }

            val audit = readMessageAudit(db)
            assertEquals("upsertConversation must never cascade-delete messages", 0, audit.deletes)
            assertEquals(0, audit.inserts)
            assertEquals(0, audit.updates)
            assertEquals(initialRowIds, readMessageRowIds(db, "c_upsert"))
            assertEquals(initialItems, store.loadMessages("c_upsert"))
            assertEquals("Updated Title 9", store.getConversation("c_upsert")?.title)
        } finally {
            helper.close()
        }
    }

    @Test
    fun syncMessagesAppending300ChunksUpdatesOnlyFinalSeqAndNeverDeletesEarlierMessages() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            installMessageAuditTriggers(db)
            seedConversation(store, "c_stream", status = "streaming")
            val baseItems = buildSeedMessages(50)
            store.syncMessages("c_stream", baseItems)
            val initialRowIds = readMessageRowIds(db, "c_stream")

            clearMessageAudit(db)
            val prefix = baseItems.dropLast(1)
            val lastBase = baseItems.last() as TimelineItem.AssistantMessage
            val sb = StringBuilder(lastBase.text)
            var currentItems = baseItems

            for (chunk in 1..300) {
                sb.append(" chunk$chunk")
                currentItems = prefix + lastBase.copy(text = sb.toString())
                val res = store.syncMessages("c_stream", currentItems)
                assertEquals(0, res.inserted)
                assertEquals(1, res.updated)
                assertEquals(0, res.deleted)
            }

            val audit = readMessageAudit(db)
            assertEquals(0, audit.inserts)
            assertEquals(300, audit.updates)
            assertEquals(0, audit.deletes)
            assertTrue("Every update must target only seq 50", audit.updatedSeqs.all { it == 50 })
            assertEquals(initialRowIds, readMessageRowIds(db, "c_stream"))

            val reloaded = store.loadMessages("c_stream")
            assertEquals(50, reloaded.size)
            assertEquals(currentItems, reloaded)
        } finally {
            helper.close()
        }
    }

    @Test
    fun syncMessagesUpdatesMidListToolCallAndHandoffCardInPlace() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            installMessageAuditTriggers(db)
            seedConversation(store, "c_midlist", status = "streaming")

            val initial = listOf(
                TimelineItem.UserMessage("u1", "Run diagnostics and hand off"),
                TimelineItem.ThoughtBlock("th1", "Checking tools"),
                TimelineItem.ToolCallBlock("tc1", "call_42", "Run lint", "execute", "running", "in progress"),
                TimelineItem.HandoffCard("ho1", "pconv_99", "devbox", "/srv/app", "Fix CI", "starting"),
                TimelineItem.AssistantMessage("a1", "Working on it..."),
            )
            store.syncMessages("c_midlist", initial)
            val initialRowIds = readMessageRowIds(db, "c_midlist")

            clearMessageAudit(db)
            val afterToolUpdate = initial.toMutableList().apply {
                set(2, (this[2] as TimelineItem.ToolCallBlock).copy(status = "completed", detail = "0 warnings"))
            }
            val toolRes = store.syncMessages("c_midlist", afterToolUpdate)
            assertEquals(0, toolRes.inserted)
            assertEquals(1, toolRes.updated)
            assertEquals(0, toolRes.deleted)
            val toolAudit = readMessageAudit(db)
            assertEquals(listOf(3), toolAudit.updatedSeqs)
            assertEquals(0, toolAudit.inserts)
            assertEquals(0, toolAudit.deletes)

            clearMessageAudit(db)
            val afterHandoffUpdate = afterToolUpdate.toMutableList().apply {
                set(3, (this[3] as TimelineItem.HandoffCard).copy(status = "completed"))
            }
            val handoffRes = store.syncMessages("c_midlist", afterHandoffUpdate)
            assertEquals(0, handoffRes.inserted)
            assertEquals(1, handoffRes.updated)
            assertEquals(0, handoffRes.deleted)
            val handoffAudit = readMessageAudit(db)
            assertEquals(listOf(4), handoffAudit.updatedSeqs)
            assertEquals(0, handoffAudit.inserts)
            assertEquals(0, handoffAudit.deletes)

            assertEquals(initialRowIds, readMessageRowIds(db, "c_midlist"))
            assertEquals(afterHandoffUpdate, store.loadMessages("c_midlist"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun syncMessagesHandlesColdCacheMissShrinkAndReplaceInvalidation() {
        val (helper, store1) = newStore()
        try {
            val db = helper.writableDatabase
            installMessageAuditTriggers(db)
            seedConversation(store1, "c_cold")
            val initial = buildSeedMessages(6)
            store1.replaceMessages("c_cold", initial)

            // Cold ConversationStore instance with empty in-memory hash cache
            val store2 = ConversationStore(helper)
            clearMessageAudit(db)
            val updated = initial.dropLast(1) + (initial.last() as TimelineItem.AssistantMessage).copy(text = "Updated tail")
            val res = store2.syncMessages("c_cold", updated)
            assertEquals(0, res.inserted)
            assertEquals(1, res.updated)
            assertEquals(0, res.deleted)
            assertEquals(updated, store2.loadMessages("c_cold"))

            // Shrink list from 6 to 3: only trailing rows deleted
            clearMessageAudit(db)
            val shrunk = updated.take(3)
            val shrinkRes = store2.syncMessages("c_cold", shrunk)
            assertEquals(0, shrinkRes.inserted)
            assertEquals(0, shrinkRes.updated)
            assertEquals(3, shrinkRes.deleted)
            assertEquals(shrunk, store2.loadMessages("c_cold"))

            // replaceMessages clears cache and remains backward-compatible
            store2.replaceMessages("c_cold", initial.take(2))
            clearMessageAudit(db)
            val noOpRes = store2.syncMessages("c_cold", initial.take(2))
            assertEquals(0, noOpRes.totalWrites)
            assertEquals(initial.take(2), store2.loadMessages("c_cold"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun benchmark50Messages300StreamingChunksReplaceVsCoalescedSync() {
        val (helper, store) = newStore()
        try {
            val db = helper.writableDatabase
            installMessageAuditTriggers(db)

            val seed50 = buildSeedMessages(50)
            val prefix49 = seed50.dropLast(1)
            val lastBase = seed50.last() as TimelineItem.AssistantMessage

            // 1. Baseline ("before"): 300 chunks calling replaceMessages on all 50 rows every chunk
            seedConversation(store, "c_before", status = "streaming")
            store.replaceMessages("c_before", seed50)
            clearMessageAudit(db)

            val beforeSb = StringBuilder(lastBase.text)
            val beforeStartNs = System.nanoTime()
            for (chunk in 1..300) {
                beforeSb.append(" tok$chunk")
                val items = prefix49 + lastBase.copy(text = beforeSb.toString())
                store.replaceMessages("c_before", items)
            }
            val beforeElapsedNs = System.nanoTime() - beforeStartNs
            val beforeAudit = readMessageAudit(db)

            assertEquals("Baseline replaceMessages should insert 50 * 300 = 15,000 rows", 15_000, beforeAudit.inserts)
            assertEquals("Baseline replaceMessages should delete 50 * 300 = 15,000 rows", 15_000, beforeAudit.deletes)

            // 2. Optimized ("after"): 300 chunks over a 5-second stream via ConversationPersistenceScheduler + syncMessages
            seedConversation(store, "c_after", status = "streaming")
            store.syncMessages("c_after", seed50)
            clearMessageAudit(db)

            val dispatcher = StandardTestDispatcher()
            val testScope = TestScope(dispatcher)
            var widgetRefreshes = 0
            var listRefreshes = 0
            val scheduler = ConversationPersistenceScheduler(
                scope = testScope,
                conversationStore = store,
                ioDispatcher = dispatcher,
                coalesceIntervalMs = 1_000L,
                clockMs = { testScope.testScheduler.currentTime },
                onConversationsListInvalidated = { listRefreshes++ },
                onWidgetsInvalidated = { widgetRefreshes++ },
            )

            val afterSb = StringBuilder(lastBase.text)
            var finalItems = seed50
            val afterStartNs = System.nanoTime()
            for (chunk in 1..300) {
                afterSb.append(" tok$chunk")
                finalItems = prefix49 + lastBase.copy(text = afterSb.toString())
                scheduler.schedule(
                    ConversationPersistSnapshot(
                        conversationId = "c_after",
                        mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                        hostId = null,
                        workspacePath = "/root/agynt",
                        agentId = "agy",
                        state = SessionUiState(
                            sessionId = "sid_1",
                            title = "Test Chat",
                            status = "streaming",
                            items = finalItems,
                        ),
                    ),
                )
                testScope.advanceTimeBy(17L)
                testScope.runCurrent()
            }
            // End turn
            scheduler.schedule(
                ConversationPersistSnapshot(
                    conversationId = "c_after",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    hostId = null,
                    workspacePath = "/root/agynt",
                    agentId = "agy",
                    state = SessionUiState(
                        sessionId = "sid_1",
                        title = "Test Chat",
                        status = "idle",
                        items = finalItems,
                    ),
                ),
            )
            testScope.runCurrent()
            val afterElapsedNs = System.nanoTime() - afterStartNs
            val afterAudit = readMessageAudit(db)

            assertEquals("Coalesced syncMessages must perform 0 deletes during streaming", 0, afterAudit.deletes)
            assertEquals("Coalesced syncMessages must perform 0 inserts when updating tail", 0, afterAudit.inserts)
            assertTrue(
                "Expected <= 10 SQLite row writes, got ${afterAudit.totalWrites}",
                afterAudit.totalWrites in 1..10,
            )
            assertTrue(
                "Expected >95% write reduction (before=${beforeAudit.totalWrites}, after=${afterAudit.totalWrites})",
                afterAudit.totalWrites * 20 < beforeAudit.totalWrites,
            )
            assertTrue(
                "Expected measurable runtime reduction (before=${beforeElapsedNs / 1_000_000}ms, after=${afterElapsedNs / 1_000_000}ms)",
                afterElapsedNs < beforeElapsedNs,
            )
            assertEquals("Only turn completion should trigger widget refresh (0 mid-stream)", 1, widgetRefreshes)
            assertEquals("Only turn completion should trigger sidebar list refresh (0 mid-stream)", 1, listRefreshes)
            assertEquals(finalItems, store.loadMessages("c_after"))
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
