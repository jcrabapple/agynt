package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

data class QueuedPromptRecord(
    val promptId: String,
    val conversationId: String,
    val conversationTitle: String,
    val mode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
    val hostId: String? = null,
    val projectId: String? = null,
    val workspacePath: String,
    val agentId: String? = null,
    val modelId: String? = null,
    val targetBucket: String,
    val promptText: String,
    val scheduledForIso: String? = null,
    val scheduledForMs: Long,
    val status: String = STATUS_PENDING,
    val lastError: String? = null,
    val createdAt: String,
    val updatedAt: String,
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_RUNNING = "running"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
        const val STATUS_CANCELLED = "cancelled"
    }
}

/**
 * Thread-safe SQLite repository for prompts queued to execute after a 5-hour quota reset window.
 */
class QueuedPromptStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    fun enqueue(record: QueuedPromptRecord) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("prompt_id", record.promptId)
            put("conversation_id", record.conversationId)
            put("conversation_title", record.conversationTitle.trim())
            put("mode", record.mode)
            put("host_id", record.hostId)
            put("project_id", record.projectId)
            put("workspace_path", record.workspacePath)
            put("agent_id", record.agentId)
            put("model_id", record.modelId)
            put("target_bucket", record.targetBucket)
            put("prompt_text", record.promptText.trim())
            put("scheduled_for_iso", record.scheduledForIso)
            put("scheduled_for_ms", record.scheduledForMs)
            put("status", record.status)
            put("last_error", record.lastError)
            put("created_at", record.createdAt)
            put("updated_at", record.updatedAt)
        }
        db.insertWithOnConflict("queued_prompts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPrompt(promptId: String): QueuedPromptRecord? = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM queued_prompts WHERE prompt_id = ? LIMIT 1", arrayOf(promptId)).use { c ->
            if (c.moveToFirst()) c.toRecord() else null
        }
    }

    fun listPending(): List<QueuedPromptRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<QueuedPromptRecord>()
        db.rawQuery(
            "SELECT * FROM queued_prompts WHERE status IN (?, ?) ORDER BY scheduled_for_ms ASC, created_at ASC",
            arrayOf(QueuedPromptRecord.STATUS_PENDING, QueuedPromptRecord.STATUS_RUNNING),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRecord())
        }
        out
    }

    fun listDuePending(nowMs: Long): List<QueuedPromptRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<QueuedPromptRecord>()
        db.rawQuery(
            "SELECT * FROM queued_prompts WHERE status = ? AND scheduled_for_ms <= ? ORDER BY scheduled_for_ms ASC, created_at ASC",
            arrayOf(QueuedPromptRecord.STATUS_PENDING, nowMs.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRecord())
        }
        out
    }

    fun markRunning(promptId: String, updatedAt: String = ConversationStore.nowIso()): Boolean = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", QueuedPromptRecord.STATUS_RUNNING)
            put("last_error", null as String?)
            put("updated_at", updatedAt)
        }
        db.update(
            "queued_prompts",
            values,
            "prompt_id = ? AND status = ?",
            arrayOf(promptId, QueuedPromptRecord.STATUS_PENDING),
        ) > 0
    }

    fun markCompleted(promptId: String, updatedAt: String = ConversationStore.nowIso()) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", QueuedPromptRecord.STATUS_COMPLETED)
            put("last_error", null as String?)
            put("updated_at", updatedAt)
        }
        db.update("queued_prompts", values, "prompt_id = ?", arrayOf(promptId))
    }

    fun markFailed(
        promptId: String,
        error: String,
        updatedAt: String = ConversationStore.nowIso(),
    ) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", QueuedPromptRecord.STATUS_FAILED)
            put("last_error", error.take(300))
            put("updated_at", updatedAt)
        }
        db.update("queued_prompts", values, "prompt_id = ?", arrayOf(promptId))
    }

    fun reschedulePending(
        promptId: String,
        scheduledForIso: String?,
        scheduledForMs: Long,
        updatedAt: String = ConversationStore.nowIso(),
    ) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", QueuedPromptRecord.STATUS_PENDING)
            put("scheduled_for_iso", scheduledForIso)
            put("scheduled_for_ms", scheduledForMs)
            put("updated_at", updatedAt)
        }
        db.update("queued_prompts", values, "prompt_id = ?", arrayOf(promptId))
    }

    fun deletePrompt(promptId: String): Boolean = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("queued_prompts", "prompt_id = ?", arrayOf(promptId)) > 0
    }

    fun earliestPendingScheduledMs(): Long? = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT MIN(scheduled_for_ms) FROM queued_prompts WHERE status = ?",
            arrayOf(QueuedPromptRecord.STATUS_PENDING),
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    private fun Cursor.toRecord(): QueuedPromptRecord = QueuedPromptRecord(
        promptId = getString(getColumnIndexOrThrow("prompt_id")),
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        conversationTitle = getString(getColumnIndexOrThrow("conversation_title")),
        mode = getString(getColumnIndexOrThrow("mode")),
        hostId = getNullableString("host_id"),
        projectId = getNullableString("project_id"),
        workspacePath = getString(getColumnIndexOrThrow("workspace_path")),
        agentId = getNullableString("agent_id"),
        modelId = getNullableString("model_id"),
        targetBucket = getString(getColumnIndexOrThrow("target_bucket")),
        promptText = getString(getColumnIndexOrThrow("prompt_text")),
        scheduledForIso = getNullableString("scheduled_for_iso"),
        scheduledForMs = getLong(getColumnIndexOrThrow("scheduled_for_ms")),
        status = getString(getColumnIndexOrThrow("status")),
        lastError = getNullableString("last_error"),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
        updatedAt = getString(getColumnIndexOrThrow("updated_at")),
    )

    private fun Cursor.getNullableString(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }
}
