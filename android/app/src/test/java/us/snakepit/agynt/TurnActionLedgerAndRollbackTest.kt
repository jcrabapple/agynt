package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ActiveTurnContext
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RollbackCalendarAdapter
import us.snakepit.agynt.data.RollbackClipboardAdapter
import us.snakepit.agynt.data.RollbackItemStatus
import us.snakepit.agynt.data.RollbackReminderAdapter
import us.snakepit.agynt.data.SideEffectActionKind
import us.snakepit.agynt.data.SideEffectStatus
import us.snakepit.agynt.data.TurnActionLedgerStore
import us.snakepit.agynt.data.TurnRollbackExecutor
import us.snakepit.agynt.data.WorkspaceManagerRollbackAdapter
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolExecutionResult
import us.snakepit.agynt.mcp.PhoneToolReceiptData
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.WorkspaceCheckpointRecorder
import us.snakepit.agynt.ui.MessageActionsHelper
import java.io.File
import java.nio.file.Files
import java.util.UUID

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class TurnActionLedgerAndRollbackTest {

    private class FakeReminderAdapter : RollbackReminderAdapter {
        val reminders = mutableSetOf<String>()
        val cancelledOrder = mutableListOf<String>()

        override fun exists(reminderId: String): Boolean = reminderId in reminders

        override fun cancelAndDelete(reminderId: String): Boolean {
            cancelledOrder.add(reminderId)
            return reminders.remove(reminderId)
        }
    }

    private class FakeCalendarAdapter : RollbackCalendarAdapter {
        val events = mutableMapOf<Long, RollbackCalendarAdapter.EventSnapshot>()
        val deletedOrder = mutableListOf<Long>()

        override fun getEvent(eventId: Long): RollbackCalendarAdapter.EventSnapshot? = events[eventId]

        override fun deleteEvent(eventId: Long): Boolean {
            deletedOrder.add(eventId)
            return events.remove(eventId) != null
        }
    }

    private class FakeClipboardAdapter(var currentText: String? = null) : RollbackClipboardAdapter {
        override fun readCurrentText(): String? = currentText

        override fun writeText(text: String) {
            currentText = text
        }

        override fun clear() {
            currentText = ""
        }
    }

    private fun newTestHarness(
        maxTurnsPerConversation: Int = TurnActionLedgerStore.MAX_TURNS_PER_CONVERSATION,
        maxTotalSnapshotBytes: Long = TurnActionLedgerStore.MAX_TOTAL_SNAPSHOT_BYTES,
        clockMs: () -> Long = { System.currentTimeMillis() },
    ): TestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "agynt_ledger_test_${UUID.randomUUID().toString().take(8)}.db"
        val dbHelper = AgyntDbHelper(context, dbName)
        val tempRoot = Files.createTempDirectory("agynt_ledger_test").toFile()
        val workspace = AssistantWorkspaceManager(
            workspaceDir = File(tempRoot, "agynt"),
            agentFile = File(tempRoot, "agents/agynt.md"),
        )
        workspace.seedIfMissing()
        val checkpointsDir = File(tempRoot, "workspace_checkpoints")
        val ledgerStore = TurnActionLedgerStore(
            dbHelper = dbHelper,
            checkpointsDir = checkpointsDir,
            maxTurnsPerConversation = maxTurnsPerConversation,
            maxTotalSnapshotBytes = maxTotalSnapshotBytes,
            clockMs = clockMs,
        )
        val reminderAdapter = FakeReminderAdapter()
        val calendarAdapter = FakeCalendarAdapter()
        val clipboardAdapter = FakeClipboardAdapter()
        val executor = TurnRollbackExecutor(
            ledgerStore = ledgerStore,
            reminderAdapter = reminderAdapter,
            calendarAdapter = calendarAdapter,
            clipboardAdapter = clipboardAdapter,
            workspaceAdapter = WorkspaceManagerRollbackAdapter(workspace),
        )
        return TestHarness(
            dbHelper = dbHelper,
            tempRoot = tempRoot,
            workspace = workspace,
            checkpointsDir = checkpointsDir,
            ledgerStore = ledgerStore,
            reminderAdapter = reminderAdapter,
            calendarAdapter = calendarAdapter,
            clipboardAdapter = clipboardAdapter,
            executor = executor,
        )
    }

    private data class TestHarness(
        val dbHelper: AgyntDbHelper,
        val tempRoot: File,
        val workspace: AssistantWorkspaceManager,
        val checkpointsDir: File,
        val ledgerStore: TurnActionLedgerStore,
        val reminderAdapter: FakeReminderAdapter,
        val calendarAdapter: FakeCalendarAdapter,
        val clipboardAdapter: FakeClipboardAdapter,
        val executor: TurnRollbackExecutor,
    ) {
        fun attachWorkspaceRecorder(activeTurnProvider: () -> ActiveTurnContext?) {
            workspace.checkpointRecorder = object : WorkspaceCheckpointRecorder {
                override fun capturePreMutation(relativePath: String, targetFile: File) {
                    val turn = activeTurnProvider() ?: return
                    ledgerStore.capturePreMutation(
                        conversationId = turn.conversationId,
                        turnMessageId = turn.turnMessageId,
                        relativePath = relativePath,
                        targetFile = targetFile,
                    )
                }

                override fun recordPostMutation(relativePath: String, targetFile: File) {
                    val turn = activeTurnProvider() ?: return
                    ledgerStore.recordPostMutation(
                        conversationId = turn.conversationId,
                        turnMessageId = turn.turnMessageId,
                        relativePath = relativePath,
                        targetFile = targetFile,
                    )
                }
            }
        }

        fun close() {
            dbHelper.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun schemaV9CreatesLedgerAndCheckpointTablesAndPreservesDowngradeSafety() {
        val h = newTestHarness()
        try {
            assertEquals(10, AgyntDbHelper.SCHEMA_VERSION)
            val db = h.dbHelper.writableDatabase
            assertTrue(h.dbHelper.tableExists(db, "side_effect_ledger"))
            assertTrue(h.dbHelper.tableExists(db, "workspace_checkpoints"))
            assertTrue(h.dbHelper.tableExists(db, "remote_git_checkpoints"))
            // Verify additive downgrade contract does not crash or drop tables
            h.dbHelper.onDowngrade(db, 10, 9)
            assertTrue(h.dbHelper.tableExists(db, "side_effect_ledger"))
            assertTrue(h.dbHelper.tableExists(db, "workspace_checkpoints"))
            assertTrue(h.dbHelper.tableExists(db, "remote_git_checkpoints"))
        } finally {
            h.close()
        }
    }

    @Test
    fun workspaceCheckpointCapturesFirstMutationOnlyAndRestoresOrDeletesFiles() {
        val h = newTestHarness()
        try {
            var activeTurn: ActiveTurnContext? = ActiveTurnContext("conv_1", "u1")
            h.attachWorkspaceRecorder { activeTurn }

            // Pre-existing note edited twice in the same turn
            h.workspace.restoreFileFromCheckpoint("notes/errands.md", "Original errands\n".toByteArray())
            h.workspace.writeFile("notes/errands.md", "First edit\n")
            h.workspace.writeFile("notes/errands.md", "Second edit\n")

            // Brand new file created in the same turn
            h.workspace.writeFile("notes/new-draft.md", "Brand new note\n")

            // Pre-existing file deleted in the same turn
            h.workspace.restoreFileFromCheckpoint("notes/to-delete.md", "Delete me\n".toByteArray())
            assertTrue(h.workspace.deleteFile("notes/to-delete.md"))

            val checkpoints = h.ledgerStore.listCheckpointsForTurns("conv_1", listOf("u1"), pendingOnly = true)
            assertEquals(3, checkpoints.size)

            val errandsCp = checkpoints.first { it.relativePath == "notes/errands.md" }
            assertTrue(errandsCp.existedBefore)
            assertEquals(
                TurnActionLedgerStore.sha256Hex("Original errands\n"),
                errandsCp.preSha256,
            )
            assertEquals(
                TurnActionLedgerStore.sha256Hex("Second edit\n"),
                errandsCp.postSha256,
            )

            val newDraftCp = checkpoints.first { it.relativePath == "notes/new-draft.md" }
            assertFalse(newDraftCp.existedBefore)
            assertNull(newDraftCp.snapshotFilePath)

            val deletedCp = checkpoints.first { it.relativePath == "notes/to-delete.md" }
            assertTrue(deletedCp.existedBefore)
            assertNull(deletedCp.postSha256)

            // Execute rollback for turn u1
            activeTurn = null
            val report = h.executor.rollbackTurns("conv_1", listOf("u1"))
            assertEquals(3, report.revertedCount)
            assertFalse(report.hasIssues)

            assertEquals("Original errands\n", h.workspace.readFile("notes/errands.md"))
            assertFalse(File(h.workspace.workspaceDir, "notes/new-draft.md").exists())
            assertEquals("Delete me\n", h.workspace.readFile("notes/to-delete.md"))
        } finally {
            h.close()
        }
    }

    @Test
    fun workspaceCheckpointStorageCapsTo20TurnsAndTotalByteBudget() {
        var now = 1_000L
        val h = newTestHarness(
            maxTurnsPerConversation = 20,
            maxTotalSnapshotBytes = 2_048L,
            clockMs = { now += 10L; now },
        )
        try {
            // Create 25 turns for conv_1 with small snapshots -> should prune oldest 5 turns
            for (i in 1..25) {
                val target = File(h.workspace.workspaceDir, "notes/t$i.md")
                target.parentFile?.mkdirs()
                target.writeText("Turn $i content")
                h.ledgerStore.capturePreMutation("conv_1", "u_$i", "notes/t$i.md", target)
            }
            val remaining = h.ledgerStore.listCheckpointsForConversation("conv_1")
            assertEquals(20, remaining.size)
            assertFalse(remaining.any { it.turnMessageId == "u_1" })
            assertTrue(remaining.any { it.turnMessageId == "u_25" })

            // Now exceed the 2048-byte total budget using incompressible pseudo-random bytes
            val rng = java.util.Random(42)
            for (j in 1..6) {
                val payload = ByteArray(1024).also { rng.nextBytes(it) }
                val target = File(h.workspace.workspaceDir, "notes/big_$j.md")
                target.writeBytes(payload)
                h.ledgerStore.capturePreMutation("conv_2", "big_$j", "notes/big_$j.md", target)
            }
            assertTrue(
                "Total snapshot bytes ${h.ledgerStore.totalSnapshotBytes()} should stay <= 2048",
                h.ledgerStore.totalSnapshotBytes() <= 2_048L,
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun rewindPlanCollectsDiscardedTurnsDeduplicatesNotesAppendAndOrdersReverseChronologically() {
        var now = 10_000L
        val h = newTestHarness(clockMs = { now += 100L; now })
        try {
            val items = listOf(
                TimelineItem.UserMessage("u1", "First prompt"),
                TimelineItem.AssistantMessage("a1", "First reply"),
                TimelineItem.UserMessage("u2", "Book dentist and update errands"),
                TimelineItem.ToolCallBlock("t1", "tc_1", "calendar_create_event", "mcp", "completed", ""),
                TimelineItem.ToolCallBlock("t2", "tc_2", "notes_append", "mcp", "completed", ""),
                TimelineItem.AssistantMessage("a2", "Done"),
                TimelineItem.UserMessage("u3", "Remind me to call Mom"),
                TimelineItem.ToolCallBlock("t3", "tc_3", "reminders_create", "mcp", "completed", ""),
                TimelineItem.AssistantMessage("a3", "Reminder set"),
            )

            val editPlan = MessageActionsHelper.computeEditRewind(items, "u2", "Updated prompt")
            assertNotNull(editPlan)
            assertEquals(listOf("u2", "u3"), editPlan!!.discardedTurnMessageIds)

            val regenPlan = MessageActionsHelper.computeRegenerateRewind(items, "a2")
            assertNotNull(regenPlan)
            assertEquals(listOf("u2", "u3"), regenPlan!!.discardedTurnMessageIds)

            // Record calendar event + workspace checkpoint + matching notes_append receipt in u2,
            // plus reminder + irreversible URL open in u3
            val rCal = h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u2",
                toolName = "calendar_create_event",
                actionKind = SideEffectActionKind.CALENDAR_CREATE_EVENT,
                reversible = true,
                title = "Dentist · Tue 2:00 PM",
                summary = "Delete event",
                inversePayloadJson = """{"eventId":"42"}""",
                createdAtMs = 1_000L,
            )
            val noteFile = File(h.workspace.workspaceDir, "notes/errands.md").apply {
                parentFile?.mkdirs()
                writeText("Old errands\n")
            }
            h.ledgerStore.capturePreMutation("conv_1", "u2", "notes/errands.md", noteFile, createdAtMs = 2_000L)
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u2",
                toolName = "notes_append",
                actionKind = SideEffectActionKind.NOTES_APPEND,
                reversible = true,
                title = "notes/errands.md",
                summary = "Restore prior version",
                inversePayloadJson = """{"relativePath":"notes/errands.md"}""",
                createdAtMs = 2_001L,
            )
            val rRem = h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u3",
                toolName = "reminders_create",
                actionKind = SideEffectActionKind.REMINDER_CREATE,
                reversible = true,
                title = "Call Mom · 5:00 PM",
                summary = "Cancel reminder",
                inversePayloadJson = """{"reminderId":"rem_1"}""",
                createdAtMs = 3_000L,
            )
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u3",
                toolName = "intent_open_url",
                actionKind = SideEffectActionKind.IRREVERSIBLE,
                reversible = false,
                title = "Opened URL · https://example.com",
                summary = "Cannot be undone",
                createdAtMs = 3_500L,
            )

            val receipts = h.ledgerStore.listReceiptsForConversation("conv_1")
            val checkpoints = h.ledgerStore.listCheckpointsForConversation("conv_1")
            val populated = MessageActionsHelper.populateRewindChanges(editPlan, receipts, checkpoints)

            // notes_append is deduplicated against workspace checkpoint -> 3 reversible items total!
            assertEquals(3, populated.reversibleChanges.size)
            assertEquals(listOf("Reminder", "Workspace file", "Calendar event"), populated.reversibleChanges.map { it.categoryLabel })
            assertEquals(1, populated.irreversibleChanges.size)
            assertEquals("Opened URL · https://example.com", populated.irreversibleChanges.first().title)

            // Verify tool block matching for one-tap Undo
            val matchedCal = MessageActionsHelper.matchReceiptForToolBlock(items, items[3] as TimelineItem.ToolCallBlock, receipts)
            assertEquals(rCal.receiptId, matchedCal?.receiptId)
            val matchedRem = MessageActionsHelper.matchReceiptForToolBlock(items, items[7] as TimelineItem.ToolCallBlock, receipts)
            assertEquals(rRem.receiptId, matchedRem?.receiptId)
        } finally {
            h.close()
        }
    }

    @Test
    fun reverseOrderRollbackRevertsMultiTurnFileEditsReminderCalendarAndClipboard() {
        var now = 1_000L
        val h = newTestHarness(clockMs = { now += 100L; now })
        try {
            var activeTurn: ActiveTurnContext? = null
            h.attachWorkspaceRecorder { activeTurn }

            // Initial state
            h.workspace.restoreFileFromCheckpoint("notes/errands.md", "v0\n".toByteArray())
            h.clipboardAdapter.currentText = "user copied link"

            // Turn 1: edit errands.md v0 -> v1, create calendar event 101
            activeTurn = ActiveTurnContext("conv_1", "u1")
            h.workspace.writeFile("notes/errands.md", "v1\n")
            val eventSnap = RollbackCalendarAdapter.EventSnapshot("Dentist", 1000L, 4600L, "Checkup", deleted = false)
            h.calendarAdapter.events[101L] = eventSnap
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u1",
                toolName = "calendar_create_event",
                actionKind = SideEffectActionKind.CALENDAR_CREATE_EVENT,
                reversible = true,
                title = "Dentist · Tue 2:00 PM",
                summary = "Delete event",
                inversePayloadJson = buildJsonObject {
                    put("eventId", "101")
                    put("fingerprint", eventSnap.fingerprint())
                }.toString(),
            )

            // Turn 2: edit errands.md v1 -> v2, create reminder rem_1, overwrite clipboard
            activeTurn = ActiveTurnContext("conv_1", "u2")
            h.workspace.writeFile("notes/errands.md", "v2\n")
            h.reminderAdapter.reminders.add("rem_1")
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u2",
                toolName = "reminders_create",
                actionKind = SideEffectActionKind.REMINDER_CREATE,
                reversible = true,
                title = "Call Mom · 5:00 PM",
                summary = "Cancel reminder",
                inversePayloadJson = """{"reminderId":"rem_1"}""",
            )
            h.clipboardAdapter.writeText("agent summary")
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u2",
                toolName = "clipboard_write",
                actionKind = SideEffectActionKind.CLIPBOARD_WRITE,
                reversible = true,
                title = "Clipboard · agent summary",
                summary = "Restore prior clipboard",
                inversePayloadJson = buildJsonObject {
                    put("writtenText", "agent summary")
                    put("hadPriorClip", true)
                    put("priorText", "user copied link")
                }.toString(),
            )

            activeTurn = null
            val report = h.executor.rollbackTurns("conv_1", listOf("u1", "u2"))
            assertEquals(5, report.revertedCount)
            assertFalse(report.hasIssues)
            assertEquals("v0\n", h.workspace.readFile("notes/errands.md"))
            assertFalse("rem_1" in h.reminderAdapter.reminders)
            assertFalse(101L in h.calendarAdapter.events)
            assertEquals("user copied link", h.clipboardAdapter.currentText)
        } finally {
            h.close()
        }
    }

    @Test
    fun conflictHandlingSkipsExternallyModifiedItemsAndEmitsPartialRollbackNotice() {
        var now = 1_000L
        val h = newTestHarness(clockMs = { now += 100L; now })
        try {
            var activeTurn: ActiveTurnContext? = ActiveTurnContext("conv_1", "u1")
            h.attachWorkspaceRecorder { activeTurn }

            // 1. Workspace file edited by agent, then modified externally by user
            h.workspace.restoreFileFromCheckpoint("notes/errands.md", "v0\n".toByteArray())
            h.workspace.writeFile("notes/errands.md", "agent edit\n")
            activeTurn = null
            h.workspace.restoreFileFromCheckpoint("notes/errands.md", "user manual edit\n".toByteArray())

            // 2. Clipboard written by agent, then overwritten by user
            h.clipboardAdapter.writeText("user new copy")
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u1",
                toolName = "clipboard_write",
                actionKind = SideEffectActionKind.CLIPBOARD_WRITE,
                reversible = true,
                title = "Clipboard",
                summary = "Restore prior clipboard",
                inversePayloadJson = buildJsonObject {
                    put("writtenText", "agent text")
                    put("hadPriorClip", true)
                    put("priorText", "old text")
                }.toString(),
            )

            // 3. Calendar event modified externally
            val originalEvent = RollbackCalendarAdapter.EventSnapshot("Dentist", 1000L, 4600L, "", deleted = false)
            val modifiedEvent = originalEvent.copy(title = "Dentist (rescheduled)")
            h.calendarAdapter.events[202L] = modifiedEvent
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u1",
                toolName = "calendar_create_event",
                actionKind = SideEffectActionKind.CALENDAR_CREATE_EVENT,
                reversible = true,
                title = "Dentist",
                summary = "Delete event",
                inversePayloadJson = buildJsonObject {
                    put("eventId", "202")
                    put("fingerprint", originalEvent.fingerprint())
                }.toString(),
            )

            // 4. Valid reminder that SHOULD still be rolled back
            h.reminderAdapter.reminders.add("rem_ok")
            h.ledgerStore.recordSideEffect(
                conversationId = "conv_1",
                turnMessageId = "u1",
                toolName = "reminders_create",
                actionKind = SideEffectActionKind.REMINDER_CREATE,
                reversible = true,
                title = "Call Mom",
                summary = "Cancel reminder",
                inversePayloadJson = """{"reminderId":"rem_ok"}""",
            )

            val report = h.executor.rollbackTurns("conv_1", listOf("u1"))
            assertEquals(1, report.revertedCount)
            assertEquals(3, report.skippedCount)
            assertTrue(report.hasIssues)

            // Verify user's external edits & clipboard were NOT overwritten, while valid reminder was cancelled
            assertEquals("user manual edit\n", h.workspace.readFile("notes/errands.md"))
            assertEquals("user new copy", h.clipboardAdapter.currentText)
            assertTrue(202L in h.calendarAdapter.events)
            assertFalse("rem_ok" in h.reminderAdapter.reminders)

            val notice = report.formatUserNotice()
            assertNotNull(notice)
            assertTrue(notice!!.contains("Reverted 1 of 4"))
            assertTrue(notice.contains("Skipped:"))
        } finally {
            h.close()
        }
    }

    @Test
    fun singleReceiptUndoAndIrreversibleActionsRecordedByPhoneToolRegistry() = runBlocking {
        val h = newTestHarness()
        try {
            val activeTurn = ActiveTurnContext("conv_1", "u1")
            val broker = ActionGuardBroker(
                hasAllowRule = { true },
                saveAllowRule = {},
                isInteractiveUiAvailable = { false },
            )
            val backend = object : PhoneToolBackend {
                override fun deviceStatus() = "ok"
                override fun notesSearch(query: String) = "none"
                override fun notesAppend(relativePath: String, content: String) = "appended"
                override fun remindersList(includeFired: Boolean) = "none"
                override fun remindersCreate(title: String, notes: String, triggerAtMs: Long) = "created"
                override fun remindersCreateWithReceipt(
                    title: String,
                    notes: String,
                    triggerAtMs: Long,
                ): PhoneToolExecutionResult {
                    h.reminderAdapter.reminders.add("rem_single")
                    return PhoneToolExecutionResult(
                        text = "Created reminder '$title' (rem_single).",
                        receipt = PhoneToolReceiptData(
                            actionKind = SideEffectActionKind.REMINDER_CREATE,
                            title = title,
                            summary = "Cancel reminder",
                            inversePayloadJson = """{"reminderId":"rem_single"}""",
                        ),
                    )
                }
                override fun shareInboxList(limit: Int) = "none"
                override fun clipboardRead() = ""
                override fun clipboardWrite(text: String) = "copied"
                override fun calendarListEvents(daysAhead: Int) = "none"
                override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String) = "created"
                override fun openUrl(url: String) = "opened $url"
                override fun composeEmail(to: String, subject: String, body: String) = "drafted"
                override fun composeSms(to: String, body: String) = "drafted"
                override fun postNotification(title: String, body: String) = "posted"
                override fun remoteHostsList() = "none"
                override fun screenReadTree(maxNodes: Int) = "tree"
                override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
                override fun screenTap(nodeId: String) = "tapped"
                override fun screenType(nodeId: String, text: String) = "typed"
                override fun screenScroll(direction: ScrollDirection) = "scrolled"
                override fun appLaunch(packageName: String) = "launched"
            }

            val registry = PhoneToolRegistry(
                backend = backend,
                enabledGroupsProvider = { PhoneToolGroup.entries.toSet() },
                actionGuardBroker = broker,
                activeTurnContextProvider = { activeTurn },
                ledgerRecorder = { input ->
                    h.ledgerStore.recordSideEffect(
                        conversationId = input.conversationId,
                        turnMessageId = input.turnMessageId,
                        toolName = input.toolName,
                        actionKind = input.actionKind,
                        reversible = input.reversible,
                        title = input.title,
                        summary = input.summary,
                        inversePayloadJson = input.inversePayloadJson,
                    )
                },
            )

            // Reversible reminder creation
            val remRes = registry.callTool(
                "reminders_create",
                buildJsonObject {
                    put("title", "Call Mom")
                    put("in_minutes", 30)
                },
            )
            assertFalse(remRes.isError)

            // Irreversible URL open
            val urlRes = registry.callTool(
                "intent_open_url",
                buildJsonObject { put("url", "https://example.com") },
            )
            assertFalse(urlRes.isError)

            val receipts = h.ledgerStore.listReceiptsForConversation("conv_1")
            assertEquals(2, receipts.size)

            val remReceipt = receipts.first { it.toolName == "reminders_create" }
            assertTrue(remReceipt.reversible)
            assertEquals(SideEffectStatus.PENDING, remReceipt.status)

            val urlReceipt = receipts.first { it.toolName == "intent_open_url" }
            assertFalse(urlReceipt.reversible)
            assertEquals(SideEffectStatus.IRREVERSIBLE, urlReceipt.status)

            // One-tap undo of reminder receipt
            val outcome = h.executor.undoReceipt(remReceipt.receiptId)
            assertEquals(RollbackItemStatus.REVERTED, outcome.status)
            assertFalse("rem_single" in h.reminderAdapter.reminders)
            assertEquals(SideEffectStatus.REVERTED, h.ledgerStore.getReceipt(remReceipt.receiptId)?.status)

            // Attempting to undo an irreversible receipt is safely skipped
            val urlOutcome = h.executor.undoReceipt(urlReceipt.receiptId)
            assertEquals(RollbackItemStatus.SKIPPED, urlOutcome.status)
        } finally {
            h.close()
        }
    }
}
