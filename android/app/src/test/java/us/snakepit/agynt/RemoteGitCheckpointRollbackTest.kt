package us.snakepit.agynt

import android.app.Application
import android.content.ContentValues
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchStore
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.RemoteGitCheckpoint
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RollbackCalendarAdapter
import us.snakepit.agynt.data.RollbackClipboardAdapter
import us.snakepit.agynt.data.RollbackItemStatus
import us.snakepit.agynt.data.RollbackReminderAdapter
import us.snakepit.agynt.data.RollbackRemoteGitAdapter
import us.snakepit.agynt.data.RollbackWorkspaceAdapter
import us.snakepit.agynt.data.SideEffectStatus
import us.snakepit.agynt.data.TurnActionLedgerStore
import us.snakepit.agynt.data.TurnRollbackExecutor
import us.snakepit.agynt.ssh.RemoteGitChangeType
import us.snakepit.agynt.ssh.RemoteGitCheckpointManager
import us.snakepit.agynt.ssh.RemoteGitFileEntry
import us.snakepit.agynt.ssh.RemoteGitRollbackResult
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.MessageActionsHelper
import us.snakepit.agynt.ui.OrchestrationBatchCard
import java.io.File

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RemoteGitCheckpointRollbackTest {

    private fun newDbHelper(name: String): Pair<AgyntDbHelper, File> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dbName = "${name}_${System.nanoTime()}.db"
        val tempRoot = File(context.cacheDir, "rgc_test_${System.nanoTime()}").apply { mkdirs() }
        return AgyntDbHelper(context, dbName) to tempRoot
    }

    @Test
    fun schemaUpgradeFromV9ToV10PreservesExistingRowsAndAddsRemoteGitCheckpoints() {
        val (dbHelper, tempRoot) = newDbHelper("v9_to_v10")
        try {
            val db = dbHelper.writableDatabase
            // Seed a batch + task row
            val batchStore = OrchestrationBatchStore(dbHelper)
            val batch = batchStore.getOrCreateBatchForTurn(
                parentConversationId = "conv_parent",
                parentTurnKey = "turn_1",
            )
            batchStore.addTaskToBatch(
                batchId = batch.batchId,
                task = OrchestrationBatchTaskRecord(
                    batchId = batch.batchId,
                    childConversationId = "conv_child_1",
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    hostId = "h1",
                ),
            )
            // Re-run upgradeToV10 idempotently (simulating v9 -> v10 migration path)
            dbHelper.onUpgrade(db, 9, 10)

            assertTrue(dbHelper.tableExists(db, "remote_git_checkpoints"))
            val reloaded = batchStore.getBatch(batch.batchId)
            assertNotNull(reloaded)
            assertEquals(1, reloaded!!.tasks.size)
            assertEquals("prod-api-01", reloaded.tasks.first().hostLabel)
            assertEquals("h1", reloaded.tasks.first().hostId)

            batchStore.updateTaskGitCheckpoints(
                childConversationId = "conv_child_1",
                preTreeOid = "aaa111",
                postTreeOid = "bbb222",
            )
            batchStore.updateTaskRollbackStatus(
                childConversationId = "conv_child_1",
                rollbackStatus = OrchestrationBatchTaskRecord.ROLLBACK_REVERTED,
                rollbackDetail = "Reverted 2 files",
            )
            val updatedTask = batchStore.getBatch(batch.batchId)!!.tasks.first()
            assertEquals("aaa111", updatedTask.preTreeOid)
            assertEquals("bbb222", updatedTask.postTreeOid)
            assertEquals(OrchestrationBatchTaskRecord.ROLLBACK_REVERTED, updatedTask.rollbackStatus)
            assertEquals("Reverted 2 files", updatedTask.rollbackDetail)
        } finally {
            dbHelper.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun ledgerStorePrunesRemoteCheckpointsBeyondTurnLimit() {
        val (dbHelper, tempRoot) = newDbHelper("prune_turns")
        var fakeTime = 1_000L
        try {
            val store = TurnActionLedgerStore(
                dbHelper = dbHelper,
                checkpointsDir = File(tempRoot, "cp"),
                maxTurnsPerConversation = 2,
                clockMs = { fakeTime.also { fakeTime += 100L } },
            )
            for (i in 1..4) {
                store.recordRemoteGitPreCheckpoint(
                    conversationId = "conv_ssh",
                    turnMessageId = "turn_$i",
                    hostId = "h1",
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    isGitRepo = true,
                    preTreeOid = "pre_$i",
                    preRefName = "refs/agynt/checkpoints/conv_ssh/turn_${i}_pre",
                )
            }
            val pruned = store.pruneRemoteGitCheckpointsForConversation("conv_ssh")
            assertEquals(2, pruned.size)
            assertEquals(setOf("turn_1", "turn_2"), pruned.map { it.turnMessageId }.toSet())

            val remaining = store.listRemoteGitCheckpointsForConversation("conv_ssh")
            assertEquals(2, remaining.size)
            assertEquals(listOf("turn_4", "turn_3"), remaining.map { it.turnMessageId })
        } finally {
            dbHelper.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun turnRollbackExecutorRevertsRemoteCheckpointsInReverseOrderAndEmitsConflictWarning() = runBlocking {
        val (dbHelper, tempRoot) = newDbHelper("rollback_remote")
        var fakeTime = 1_000L
        try {
            val store = TurnActionLedgerStore(
                dbHelper = dbHelper,
                checkpointsDir = File(tempRoot, "cp"),
                clockMs = { fakeTime.also { fakeTime += 100L } },
            )
            val cp1 = store.recordRemoteGitPreCheckpoint(
                conversationId = "conv_ssh",
                turnMessageId = "turn_1",
                hostId = "h1",
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                isGitRepo = true,
                preTreeOid = "pre_1",
                preRefName = "refs/agynt/checkpoints/conv_ssh/turn_1_pre",
            )
            store.recordRemoteGitPostCheckpoint(
                conversationId = "conv_ssh",
                turnMessageId = "turn_1",
                postTreeOid = "post_1",
                postRefName = "refs/agynt/checkpoints/conv_ssh/turn_1_post",
                changedFiles = listOf(RemoteGitFileEntry("src/a.kt", RemoteGitChangeType.MODIFIED)),
            )

            val cp2 = store.recordRemoteGitPreCheckpoint(
                conversationId = "conv_ssh",
                turnMessageId = "turn_2",
                hostId = "h1",
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                isGitRepo = true,
                preTreeOid = "pre_2",
                preRefName = "refs/agynt/checkpoints/conv_ssh/turn_2_pre",
            )
            store.recordRemoteGitPostCheckpoint(
                conversationId = "conv_ssh",
                turnMessageId = "turn_2",
                postTreeOid = "post_2",
                postRefName = "refs/agynt/checkpoints/conv_ssh/turn_2_post",
                changedFiles = listOf(
                    RemoteGitFileEntry("src/b.kt", RemoteGitChangeType.ADDED),
                    RemoteGitFileEntry("src/config.kt", RemoteGitChangeType.MODIFIED),
                ),
            )

            val callOrder = mutableListOf<String>()
            val adapter = object : RollbackRemoteGitAdapter {
                override fun restoreCheckpoint(
                    checkpoint: RemoteGitCheckpoint,
                    changedFiles: List<RemoteGitFileEntry>,
                ): RemoteGitRollbackResult {
                    val preOid = checkpoint.preTreeOid.orEmpty()
                    callOrder.add(preOid)
                    return if (preOid == "pre_2") {
                        RemoteGitRollbackResult(
                            isGitRepo = true,
                            deletedPaths = listOf("src/b.kt"),
                            skippedConflicts = listOf("src/config.kt"),
                        )
                    } else {
                        RemoteGitRollbackResult(
                            isGitRepo = true,
                            restoredPaths = listOf("src/a.kt"),
                        )
                    }
                }
            }

            val noopReminder = object : RollbackReminderAdapter {
                override fun exists(reminderId: String): Boolean = false
                override fun cancelAndDelete(reminderId: String): Boolean = false
            }
            val noopCalendar = object : RollbackCalendarAdapter {
                override fun getEvent(eventId: Long): RollbackCalendarAdapter.EventSnapshot? = null
                override fun deleteEvent(eventId: Long): Boolean = false
            }
            val noopClipboard = object : RollbackClipboardAdapter {
                override fun readCurrentText(): String? = null
                override fun writeText(text: String) = Unit
                override fun clear() = Unit
            }
            val noopWorkspace = object : RollbackWorkspaceAdapter {
                override fun resolveFile(relativePath: String): File = File(tempRoot, relativePath)
                override fun restoreBytes(relativePath: String, bytes: ByteArray) = Unit
                override fun deleteFile(relativePath: String): Boolean = false
            }

            val executor = TurnRollbackExecutor(
                ledgerStore = store,
                reminderAdapter = noopReminder,
                calendarAdapter = noopCalendar,
                clipboardAdapter = noopClipboard,
                workspaceAdapter = noopWorkspace,
                remoteGitAdapter = adapter,
            )

            val report = executor.rollbackTurns(
                conversationId = "conv_ssh",
                discardedTurnMessageIds = listOf("turn_1", "turn_2"),
            )

            // Reverse chronological order: turn_2 (pre_2) before turn_1 (pre_1)
            assertEquals(listOf("pre_2", "pre_1"), callOrder)
            assertEquals(2, report.revertedCount)
            assertEquals(1, report.skippedCount)
            assertTrue(report.hasIssues)
            assertTrue(report.outcomes.any { it.status == RollbackItemStatus.SKIPPED && it.title == "src/config.kt" })
            val summary = report.formatUserNotice() ?: ""
            assertTrue("Expected conflict warning naming src/config.kt, got: $summary", summary.contains("src/config.kt"))

            val updatedCp1 = store.getRemoteGitCheckpoint(cp1.checkpointId)!!
            val updatedCp2 = store.getRemoteGitCheckpoint(cp2.checkpointId)!!
            assertEquals(SideEffectStatus.REVERTED, updatedCp1.status)
            assertEquals(SideEffectStatus.REVERTED, updatedCp2.status)
            assertTrue(
                "Expected conflict detail naming src/config.kt, got: ${updatedCp2.statusDetail}",
                updatedCp2.statusDetail?.contains("src/config.kt") == true,
            )
        } finally {
            dbHelper.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun populateRewindChangesBuildsRemoteGitItemsConflictsNonGitAndCloudFlags() {
        val items = listOf(
            TimelineItem.UserMessage(id = "u1", text = "first"),
            TimelineItem.AssistantMessage(id = "a1", text = "reply 1"),
            TimelineItem.UserMessage(id = "u2", text = "second"),
            TimelineItem.AssistantMessage(id = "a2", text = "reply 2"),
        )
        val basePlan = MessageActionsHelper.computeEditRewind(items, "u1", "edited")!!

        val gitCp = RemoteGitCheckpoint(
            checkpointId = "rgc_1",
            conversationId = "conv_1",
            turnMessageId = "u1",
            hostId = "h1",
            hostLabel = "prod-api-01",
            workspacePath = "/srv/api",
            isGitRepo = true,
            preTreeOid = "pre1",
            postTreeOid = "post1",
            preRefName = "refs/agynt/checkpoints/conv_1/u1_pre",
            postRefName = "refs/agynt/checkpoints/conv_1/u1_post",
            changedFiles = listOf(
                RemoteGitFileEntry("src/auth/jwt.ts", RemoteGitChangeType.MODIFIED),
                RemoteGitFileEntry("src/auth/token_helper.ts", RemoteGitChangeType.ADDED),
                RemoteGitFileEntry("src/config.ts", RemoteGitChangeType.MODIFIED),
            ),
            status = SideEffectStatus.PENDING,
            createdAtMs = 1000L,
        )

        val sshPlan = MessageActionsHelper.populateRewindChanges(
            plan = basePlan,
            receipts = emptyList(),
            checkpoints = emptyList(),
            remoteGitCheckpoints = listOf(gitCp),
            conflictedRemotePaths = setOf("src/config.ts"),
            conversationMode = ConversationRecord.MODE_PROJECT_SSH,
        )
        assertTrue(sshPlan.hasRemoteGitChanges)
        assertFalse(sshPlan.hasNonGitRemoteWorkspace)
        assertFalse(sshPlan.isCloudNonReversible)
        assertEquals(3, sshPlan.reversibleChanges.size)
        val jwt = sshPlan.reversibleChanges.first { it.title == "src/auth/jwt.ts" }
        assertEquals("Remote Git · prod-api-01", jwt.categoryLabel)
        assertEquals("Restore", jwt.actionLabel)
        assertFalse(jwt.isConflict)
        val added = sshPlan.reversibleChanges.first { it.title == "src/auth/token_helper.ts" }
        assertEquals("Delete new", added.actionLabel)
        val conflict = sshPlan.reversibleChanges.first { it.title == "src/config.ts" }
        assertEquals("Conflict detected", conflict.categoryLabel)
        assertEquals("Skip", conflict.actionLabel)
        assertTrue(conflict.isConflict)

        val nonGitCp = gitCp.copy(isGitRepo = false, changedFiles = emptyList())
        val nonGitPlan = MessageActionsHelper.populateRewindChanges(
            plan = basePlan,
            receipts = emptyList(),
            checkpoints = emptyList(),
            remoteGitCheckpoints = listOf(nonGitCp),
            conversationMode = ConversationRecord.MODE_PROJECT_SSH,
        )
        assertTrue(nonGitPlan.hasNonGitRemoteWorkspace)
        assertTrue(nonGitPlan.reversibleChanges.isEmpty())

        val cloudPlan = MessageActionsHelper.populateRewindChanges(
            plan = basePlan,
            receipts = emptyList(),
            checkpoints = emptyList(),
            conversationMode = ConversationRecord.MODE_PROJECT_CLOUD,
        )
        assertTrue(cloudPlan.isCloudNonReversible)
    }

    @Test
    fun orchestrationBatchCardShowsUndoBatchConfirmationAndRollbackStatus() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var undoneBatchId: String? = null

        val batchRecord = OrchestrationBatchRecord(
            batchId = "batch_42",
            parentConversationId = "conv_parent",
            parentTurnKey = "turn_1",
            status = OrchestrationBatchRecord.STATUS_COMPLETED,
            tasks = listOf(
                OrchestrationBatchTaskRecord(
                    batchId = "batch_42",
                    childConversationId = "child_1",
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    hostLabel = "prod-api-01",
                    workspacePath = "/srv/api",
                    status = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                    hostId = "h1",
                    preTreeOid = "pre_1",
                    postTreeOid = "post_1",
                    rollbackStatus = OrchestrationBatchTaskRecord.ROLLBACK_PARTIAL,
                    rollbackDetail = "1 reverted, 1 skipped (conflict)",
                ),
            ),
        )
        val cards = listOf(
            TimelineItem.HandoffCard(
                id = "hc_1",
                targetConversationId = "child_1",
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                hostLabel = "prod-api-01",
                workspacePath = "/srv/api",
                promptPreview = "Update config",
                status = "completed",
                batchId = "batch_42",
            ),
        )

        try {
            activity.setContent {
                AgyntTheme {
                    OrchestrationBatchCard(
                        batchId = "batch_42",
                        cards = cards,
                        batchRecord = batchRecord,
                        onOpenHost = {},
                        onFollowUp = {},
                        onResolveApproval = { _, _, _ -> },
                        onToggleAutoSynthesize = { _, _ -> },
                        onSynthesizeNow = {},
                        onUndoBatch = { undoneBatchId = it },
                    )
                }
            }
            ShadowLooper.idleMainLooper()

            val rootNodes = collectAllSemanticsNodes(activity, mergingEnabled = true)
            val allTexts = rootNodes.flatMap { nodeTexts(it) }
            assertTrue("Expected Partially reverted status text, got: $allTexts", allTexts.any { it.contains("Partially reverted") })
            assertTrue("Expected Undo batch button, got: $allTexts", allTexts.any { it == "Undo batch" })

            // Click "Undo batch" to open confirmation dialog
            val undoBtn = rootNodes.first { node ->
                nodeTexts(node).any { it == "Undo batch" } &&
                    node.config.getOrNull(SemanticsActions.OnClick) != null
            }
            undoBtn.config[SemanticsActions.OnClick].action?.invoke()
            ShadowLooper.idleMainLooper()

            // Verify dialog appeared via WindowManager views and click confirm button inside dialog
            val dialogNodes = collectAllDialogSemanticsNodes(activity, mergingEnabled = true)
            val dialogTexts = dialogNodes.flatMap { nodeTexts(it) }
            assertTrue("Expected confirmation title, got: $dialogTexts", dialogTexts.any { it.contains("Undo orchestration batch?") })
            assertTrue("Expected host name in confirmation, got: $dialogTexts", dialogTexts.any { it.contains("prod-api-01") })

            val confirmBtn = dialogNodes.last { node ->
                nodeTexts(node).any { it == "Undo batch" } &&
                    node.config.getOrNull(SemanticsActions.OnClick) != null
            }
            confirmBtn.config[SemanticsActions.OnClick].action?.invoke()
            ShadowLooper.idleMainLooper()

            assertEquals("batch_42", undoneBatchId)
        } finally {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun collectAllSemanticsNodes(
        activity: ComponentActivity,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val rootView = activity.window.decorView as ViewGroup
        return collectFromViewGroup(rootView, mergingEnabled)
    }

    private fun collectAllDialogSemanticsNodes(
        activity: ComponentActivity,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val shadowWm = Shadow.extract<ShadowWindowManagerImpl>(activity.windowManager)
        val fromWm = shadowWm.views
            .filter { it !== activity.window.decorView }
            .flatMap { view ->
                if (view is ViewGroup) collectFromViewGroup(view, mergingEnabled) else emptyList()
            }
        val fromDialogs = ShadowDialog.getShownDialogs()
            .filter { it.isShowing }
            .flatMap { dialog ->
                val decor = dialog.window?.decorView as? ViewGroup ?: return@flatMap emptyList()
                collectFromViewGroup(decor, mergingEnabled)
            }
        return fromWm + fromDialogs
    }

    private fun collectFromViewGroup(
        group: ViewGroup,
        mergingEnabled: Boolean,
    ): List<SemanticsNode> {
        val out = mutableListOf<SemanticsNode>()
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) {
                out.addAll(child.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled))
            }
            if (child is ViewGroup) {
                out.addAll(collectFromViewGroup(child, mergingEnabled))
            }
        }
        return out
    }

    private fun nodeTexts(node: SemanticsNode): List<String> {
        val texts = mutableListOf<String>()
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { texts.add(it.text) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { texts.add(it) }
        return texts
    }
}
