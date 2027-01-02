package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

data class OrchestrationBatchTaskRecord(
    val batchId: String,
    val childConversationId: String,
    val targetType: String,
    val hostLabel: String,
    val workspacePath: String,
    val status: String = STATUS_STARTING,
    val outcomeSummary: String? = null,
    val errorMessage: String? = null,
    val changedFiles: List<String> = emptyList(),
    val pendingApprovalId: String? = null,
    val pendingApprovalTitle: String? = null,
    val updatedAt: String = ConversationStore.nowIso(),
    val hostId: String? = null,
    val preTreeOid: String? = null,
    val postTreeOid: String? = null,
    val rollbackStatus: String? = null,
    val rollbackDetail: String? = null,
) {
    val isTerminal: Boolean
        get() = status == STATUS_COMPLETED || status == STATUS_ERROR

    companion object {
        const val STATUS_STARTING = "starting"
        const val STATUS_RUNNING = "running"
        const val STATUS_NEEDS_APPROVAL = "needs approval"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_ERROR = "error"

        const val ROLLBACK_REVERTING = "reverting"
        const val ROLLBACK_REVERTED = "reverted"
        const val ROLLBACK_PARTIAL = "partial"
        const val ROLLBACK_SKIPPED = "skipped"
        const val ROLLBACK_FAILED = "failed"
    }
}

data class OrchestrationBatchRecord(
    val batchId: String,
    val parentConversationId: String,
    val parentTurnKey: String,
    val autoSynthesize: Boolean = true,
    val status: String = STATUS_RUNNING,
    val synthesisDepth: Int = 0,
    val synthesisTriggered: Boolean = false,
    val synthesizedMessageId: String? = null,
    val tasks: List<OrchestrationBatchTaskRecord> = emptyList(),
    val createdAt: String = ConversationStore.nowIso(),
    val updatedAt: String = ConversationStore.nowIso(),
) {
    val allTasksTerminal: Boolean
        get() = tasks.isNotEmpty() && tasks.all { it.isTerminal }

    val hasPendingApproval: Boolean
        get() = tasks.any { it.status == OrchestrationBatchTaskRecord.STATUS_NEEDS_APPROVAL }

    val canAutoSynthesize: Boolean
        get() = autoSynthesize &&
            allTasksTerminal &&
            !synthesisTriggered &&
            synthesisDepth < MAX_SYNTHESIS_DEPTH

    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_AWAITING_APPROVAL = "awaiting_approval"
        const val STATUS_SYNTHESIZING = "synthesizing"
        const val STATUS_SYNTHESIZED = "synthesized"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_ERROR = "error"
        const val MAX_SYNTHESIS_DEPTH = 1
    }
}

/**
 * Thread-safe SQLite repository for multi-host orchestration batches and child task states.
 */
class OrchestrationBatchStore(
    private val dbHelper: AgyntDbHelper,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun getOrCreateBatchForTurn(
        parentConversationId: String,
        parentTurnKey: String,
        autoSynthesize: Boolean = true,
        initialSynthesisDepth: Int = 0,
    ): OrchestrationBatchRecord = withDbLock {
        val db = dbHelper.writableDatabase
        val existingId = db.rawQuery(
            """
            SELECT batch_id
            FROM orchestration_batches
            WHERE parent_conversation_id = ? AND parent_turn_key = ?
            ORDER BY created_at DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(parentConversationId, parentTurnKey),
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
        if (existingId != null) {
            return@withDbLock getBatchLocked(existingId)!!
        }

        val batchId = "batch_${UUID.randomUUID().toString().take(10)}"
        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            put("batch_id", batchId)
            put("parent_conversation_id", parentConversationId)
            put("parent_turn_key", parentTurnKey)
            put("auto_synthesize", if (autoSynthesize) 1 else 0)
            put("status", OrchestrationBatchRecord.STATUS_RUNNING)
            put("synthesis_depth", initialSynthesisDepth)
            put("synthesis_triggered", 0)
            putNull("synthesized_message_id")
            put("created_at", now)
            put("updated_at", now)
        }
        db.insert("orchestration_batches", null, values)
        getBatchLocked(batchId)!!
    }

    fun addTaskToBatch(
        batchId: String,
        task: OrchestrationBatchTaskRecord,
    ): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            put("batch_id", batchId)
            put("child_conversation_id", task.childConversationId)
            put("target_type", task.targetType)
            put("host_label", task.hostLabel)
            put("workspace_path", task.workspacePath)
            put("status", task.status)
            put("outcome_summary", task.outcomeSummary)
            put("error_message", task.errorMessage)
            put("changed_files_json", encodeFiles(task.changedFiles))
            put("pending_approval_id", task.pendingApprovalId)
            put("pending_approval_title", task.pendingApprovalTitle)
            put("updated_at", now)
            put("host_id", task.hostId)
            put("pre_tree_oid", task.preTreeOid)
            put("post_tree_oid", task.postTreeOid)
            put("rollback_status", task.rollbackStatus)
            put("rollback_detail", task.rollbackDetail)
        }
        db.insertWithOnConflict(
            "orchestration_batch_tasks",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
        recomputeBatchStatusLocked(batchId, now)
        getBatchLocked(batchId)
    }

    fun updateTaskStatus(
        childConversationId: String,
        status: String,
        outcomeSummary: String? = null,
        errorMessage: String? = null,
        changedFiles: List<String>? = null,
        pendingApprovalId: String? = null,
        pendingApprovalTitle: String? = null,
        clearPendingApproval: Boolean = false,
    ): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val batchId = db.rawQuery(
            "SELECT batch_id FROM orchestration_batch_tasks WHERE child_conversation_id = ? LIMIT 1",
            arrayOf(childConversationId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return@withDbLock null

        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            put("status", status)
            if (outcomeSummary != null) put("outcome_summary", outcomeSummary)
            if (status == OrchestrationBatchTaskRecord.STATUS_ERROR) {
                put("error_message", errorMessage ?: "Remote task failed.")
            } else if (status == OrchestrationBatchTaskRecord.STATUS_COMPLETED || status == OrchestrationBatchTaskRecord.STATUS_RUNNING) {
                putNull("error_message")
            }
            if (changedFiles != null) {
                put("changed_files_json", encodeFiles(changedFiles))
            }
            if (clearPendingApproval || status != OrchestrationBatchTaskRecord.STATUS_NEEDS_APPROVAL) {
                putNull("pending_approval_id")
                putNull("pending_approval_title")
            } else {
                if (pendingApprovalId != null) put("pending_approval_id", pendingApprovalId)
                if (pendingApprovalTitle != null) put("pending_approval_title", pendingApprovalTitle)
            }
            put("updated_at", now)
        }
        db.update(
            "orchestration_batch_tasks",
            values,
            "batch_id = ? AND child_conversation_id = ?",
            arrayOf(batchId, childConversationId),
        )
        recomputeBatchStatusLocked(batchId, now)
        getBatchLocked(batchId)
    }

    fun updateTaskGitCheckpoints(
        childConversationId: String,
        hostId: String? = null,
        preTreeOid: String? = null,
        postTreeOid: String? = null,
    ): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val batchId = db.rawQuery(
            "SELECT batch_id FROM orchestration_batch_tasks WHERE child_conversation_id = ? LIMIT 1",
            arrayOf(childConversationId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return@withDbLock null

        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            if (hostId != null) put("host_id", hostId)
            if (preTreeOid != null) put("pre_tree_oid", preTreeOid)
            if (postTreeOid != null) put("post_tree_oid", postTreeOid)
            put("updated_at", now)
        }
        db.update(
            "orchestration_batch_tasks",
            values,
            "batch_id = ? AND child_conversation_id = ?",
            arrayOf(batchId, childConversationId),
        )
        getBatchLocked(batchId)
    }

    fun updateTaskRollbackStatus(
        childConversationId: String,
        rollbackStatus: String?,
        rollbackDetail: String? = null,
    ): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val batchId = db.rawQuery(
            "SELECT batch_id FROM orchestration_batch_tasks WHERE child_conversation_id = ? LIMIT 1",
            arrayOf(childConversationId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return@withDbLock null

        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            if (rollbackStatus != null) put("rollback_status", rollbackStatus) else putNull("rollback_status")
            if (rollbackDetail != null) put("rollback_detail", rollbackDetail) else putNull("rollback_detail")
            put("updated_at", now)
        }
        db.update(
            "orchestration_batch_tasks",
            values,
            "batch_id = ? AND child_conversation_id = ?",
            arrayOf(batchId, childConversationId),
        )
        getBatchLocked(batchId)
    }

    fun setAutoSynthesize(batchId: String, enabled: Boolean): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            put("auto_synthesize", if (enabled) 1 else 0)
            put("updated_at", now)
        }
        val updated = db.update("orchestration_batches", values, "batch_id = ?", arrayOf(batchId))
        if (updated == 0) return@withDbLock null
        getBatchLocked(batchId)
    }

    /**
     * Atomically claims synthesis for [batchId] so concurrent sibling completions never wake
     * the parent twice. When [manual] is false, enforces [OrchestrationBatchRecord.MAX_SYNTHESIS_DEPTH]
     * and requires `autoSynthesize == true` and all tasks terminal.
     */
    fun tryClaimSynthesis(batchId: String, manual: Boolean = false): OrchestrationBatchRecord? = withDbLock {
        val batch = getBatchLocked(batchId) ?: return@withDbLock null
        if (batch.status == OrchestrationBatchRecord.STATUS_SYNTHESIZING) return@withDbLock null
        if (!manual) {
            if (!batch.canAutoSynthesize) return@withDbLock null
        } else {
            if (batch.tasks.isEmpty()) return@withDbLock null
        }
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        val nextDepth = batch.synthesisDepth + 1
        val values = ContentValues().apply {
            put("status", OrchestrationBatchRecord.STATUS_SYNTHESIZING)
            put("synthesis_depth", nextDepth)
            put("synthesis_triggered", 1)
            put("updated_at", now)
        }
        db.update("orchestration_batches", values, "batch_id = ?", arrayOf(batchId))
        getBatchLocked(batchId)
    }

    fun markSynthesisFinished(
        batchId: String,
        synthesizedMessageId: String?,
        succeeded: Boolean,
    ): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        val values = ContentValues().apply {
            put(
                "status",
                if (succeeded) OrchestrationBatchRecord.STATUS_SYNTHESIZED else OrchestrationBatchRecord.STATUS_ERROR,
            )
            if (synthesizedMessageId != null) {
                put("synthesized_message_id", synthesizedMessageId)
            }
            put("updated_at", now)
        }
        db.update("orchestration_batches", values, "batch_id = ?", arrayOf(batchId))
        getBatchLocked(batchId)
    }

    fun getBatch(batchId: String): OrchestrationBatchRecord? = withDbLock {
        getBatchLocked(batchId)
    }

    fun getBatchByChildConversationId(childConversationId: String): OrchestrationBatchRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        val batchId = db.rawQuery(
            "SELECT batch_id FROM orchestration_batch_tasks WHERE child_conversation_id = ? LIMIT 1",
            arrayOf(childConversationId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return@withDbLock null
        getBatchLocked(batchId)
    }

    fun listBatchesForParent(parentConversationId: String): List<OrchestrationBatchRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val ids = mutableListOf<String>()
        db.rawQuery(
            "SELECT batch_id FROM orchestration_batches WHERE parent_conversation_id = ? ORDER BY created_at DESC",
            arrayOf(parentConversationId),
        ).use { c ->
            while (c.moveToNext()) ids.add(c.getString(0))
        }
        ids.mapNotNull { getBatchLocked(it) }
    }

    fun listAllBatches(limit: Int = 50): List<OrchestrationBatchRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val ids = mutableListOf<String>()
        db.rawQuery(
            "SELECT batch_id FROM orchestration_batches ORDER BY updated_at DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 200).toString()),
        ).use { c ->
            while (c.moveToNext()) ids.add(c.getString(0))
        }
        ids.mapNotNull { getBatchLocked(it) }
    }

    private fun recomputeBatchStatusLocked(batchId: String, now: String) {
        val batch = getBatchLocked(batchId) ?: return
        if (batch.status == OrchestrationBatchRecord.STATUS_SYNTHESIZING ||
            batch.status == OrchestrationBatchRecord.STATUS_SYNTHESIZED
        ) {
            return
        }
        val nextStatus = when {
            batch.hasPendingApproval -> OrchestrationBatchRecord.STATUS_AWAITING_APPROVAL
            batch.allTasksTerminal -> {
                if (batch.tasks.all { it.status == OrchestrationBatchTaskRecord.STATUS_ERROR }) {
                    OrchestrationBatchRecord.STATUS_ERROR
                } else {
                    OrchestrationBatchRecord.STATUS_COMPLETED
                }
            }
            else -> OrchestrationBatchRecord.STATUS_RUNNING
        }
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", nextStatus)
            put("updated_at", now)
        }
        db.update("orchestration_batches", values, "batch_id = ?", arrayOf(batchId))
    }

    private fun getBatchLocked(batchId: String): OrchestrationBatchRecord? {
        val db = dbHelper.readableDatabase
        val tasks = mutableListOf<OrchestrationBatchTaskRecord>()
        db.rawQuery(
            """
            SELECT batch_id, child_conversation_id, target_type, host_label, workspace_path,
                   status, outcome_summary, error_message, changed_files_json,
                   pending_approval_id, pending_approval_title, updated_at,
                   host_id, pre_tree_oid, post_tree_oid, rollback_status, rollback_detail
            FROM orchestration_batch_tasks
            WHERE batch_id = ?
            ORDER BY rowid ASC
            """.trimIndent(),
            arrayOf(batchId),
        ).use { tc ->
            while (tc.moveToNext()) {
                tasks.add(tc.toTaskRecord())
            }
        }
        return db.rawQuery(
            """
            SELECT batch_id, parent_conversation_id, parent_turn_key, auto_synthesize,
                   status, synthesis_depth, synthesis_triggered, synthesized_message_id,
                   created_at, updated_at
            FROM orchestration_batches
            WHERE batch_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(batchId),
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            OrchestrationBatchRecord(
                batchId = c.getString(0),
                parentConversationId = c.getString(1),
                parentTurnKey = c.getString(2),
                autoSynthesize = c.getInt(3) != 0,
                status = c.getString(4),
                synthesisDepth = c.getInt(5),
                synthesisTriggered = c.getInt(6) != 0,
                synthesizedMessageId = if (c.isNull(7)) null else c.getString(7),
                tasks = tasks,
                createdAt = c.getString(8),
                updatedAt = c.getString(9),
            )
        }
    }

    private fun Cursor.toTaskRecord(): OrchestrationBatchTaskRecord = OrchestrationBatchTaskRecord(
        batchId = getString(0),
        childConversationId = getString(1),
        targetType = getString(2),
        hostLabel = getString(3),
        workspacePath = getString(4),
        status = getString(5),
        outcomeSummary = if (isNull(6)) null else getString(6),
        errorMessage = if (isNull(7)) null else getString(7),
        changedFiles = decodeFiles(getString(8).orEmpty()),
        pendingApprovalId = if (isNull(9)) null else getString(9),
        pendingApprovalTitle = if (isNull(10)) null else getString(10),
        updatedAt = getString(11),
        hostId = if (isNull(12)) null else getString(12),
        preTreeOid = if (isNull(13)) null else getString(13),
        postTreeOid = if (isNull(14)) null else getString(14),
        rollbackStatus = if (isNull(15)) null else getString(15),
        rollbackDetail = if (isNull(16)) null else getString(16),
    )

    private fun encodeFiles(files: List<String>): String =
        if (files.isEmpty()) "[]" else json.encodeToString(ListSerializer(String.serializer()), files)

    private fun decodeFiles(raw: String): List<String> =
        if (raw.isBlank() || raw == "[]") {
            emptyList()
        } else {
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrDefault(emptyList())
        }
}
