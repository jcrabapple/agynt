package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.util.UUID

data class RoutineRecord(
    val routineId: String,
    val title: String,
    val prompt: String,
    val targetMode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
    val projectId: String? = null,
    val cronOrSchedule: String,
    val enabled: Boolean = true,
    val requireWifi: Boolean = false,
    val requireCharging: Boolean = false,
    val silentUnlessNotable: Boolean = false,
    val quotaPolicy: String = QUOTA_POLICY_DEFER_CRITICAL,
    val deferredUntilIso: String? = null,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val lastSummary: String? = null,
    val lastConversationId: String? = null,
    val createdAt: String,
    val timezoneId: String? = null,
    val maxRuns: Int? = null,
    val completedRuns: Int = 0,
    val deliveryTarget: String = DELIVERY_INBOX_NOTIFY,
    val deliveryConversationId: String? = null,
) {
    val protectsQuota: Boolean
        get() = quotaPolicy != QUOTA_POLICY_ALWAYS_RUN

    companion object {
        const val QUOTA_POLICY_DEFER_CRITICAL = "defer_critical"
        const val QUOTA_POLICY_ALWAYS_RUN = "always_run"

        const val DELIVERY_INBOX_NOTIFY = "inbox_notify"
        const val DELIVERY_INBOX_SILENT = "inbox_silent"
        const val DELIVERY_CONVERSATION = "conversation"
        const val DELIVERY_HISTORY_ONLY = "history_only"
    }
}

data class RoutineRunRecord(
    val runId: String,
    val routineId: String,
    val runAt: String,
    val status: String,
    val summary: String,
    val conversationId: String? = null,
)

data class InboxItemRecord(
    val itemId: String,
    val source: String,
    val title: String,
    val summaryMarkdown: String,
    val conversationId: String? = null,
    val isRead: Boolean = false,
    val createdAt: String,
) {
    companion object {
        const val SOURCE_ROUTINE = "routine"
        const val SOURCE_REMOTE_HANDOFF = "remote_handoff"
        const val SOURCE_PUSH_HOOK = "push_hook"
        const val SOURCE_QUOTA_QUEUE = "quota_queue"
    }
}

/**
 * Thread-safe SQLite repository for local scheduled routines and the assistant inbox.
 */
class RoutineStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    fun upsertRoutine(record: RoutineRecord) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("title", record.title.trim())
            put("prompt", record.prompt.trim())
            put("target_mode", record.targetMode)
            put("project_id", record.projectId)
            put("cron_or_schedule", record.cronOrSchedule.trim())
            put("enabled", if (record.enabled) 1 else 0)
            put("require_wifi", if (record.requireWifi) 1 else 0)
            put("require_charging", if (record.requireCharging) 1 else 0)
            put("silent_unless_notable", if (record.silentUnlessNotable) 1 else 0)
            put("quota_policy", record.quotaPolicy)
            put("deferred_until_iso", record.deferredUntilIso)
            put("last_run_at", record.lastRunAt)
            put("last_status", record.lastStatus)
            put("last_summary", record.lastSummary)
            put("last_conversation_id", record.lastConversationId)
            put("created_at", record.createdAt)
            put("timezone_id", record.timezoneId?.trim()?.takeIf { it.isNotEmpty() })
            if (record.maxRuns != null) {
                put("max_runs", record.maxRuns)
            } else {
                putNull("max_runs")
            }
            put("completed_runs", record.completedRuns.coerceAtLeast(0))
            put("delivery_target", record.deliveryTarget)
            put("delivery_conversation_id", record.deliveryConversationId?.trim()?.takeIf { it.isNotEmpty() })
        }
        // Update in place first so SQLite CONFLICT_REPLACE does not fire ON DELETE CASCADE on routine_runs.
        db.beginTransaction()
        try {
            val updated = db.update("routines", values, "routine_id = ?", arrayOf(record.routineId))
            if (updated == 0) {
                values.put("routine_id", record.routineId)
                db.insert("routines", null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getRoutine(routineId: String): RoutineRecord? = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM routines WHERE routine_id = ? LIMIT 1", arrayOf(routineId)).use { c ->
            if (c.moveToFirst()) c.toRoutineRecord() else null
        }
    }

    fun listRoutines(enabledOnly: Boolean = false): List<RoutineRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val sql = if (enabledOnly) {
            "SELECT * FROM routines WHERE enabled = 1 ORDER BY created_at DESC"
        } else {
            "SELECT * FROM routines ORDER BY created_at DESC"
        }
        val out = mutableListOf<RoutineRecord>()
        db.rawQuery(sql, emptyArray()).use { c ->
            while (c.moveToNext()) out.add(c.toRoutineRecord())
        }
        out
    }

    fun setRoutineEnabled(routineId: String, enabled: Boolean) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            if (!enabled) {
                put("deferred_until_iso", null as String?)
            }
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun setRoutineDeferredUntil(routineId: String, deferredUntilIso: String?) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("deferred_until_iso", deferredUntilIso)
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun listDeferredRoutines(): List<RoutineRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<RoutineRecord>()
        db.rawQuery(
            "SELECT * FROM routines WHERE enabled = 1 AND deferred_until_iso IS NOT NULL ORDER BY created_at ASC",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRoutineRecord())
        }
        out
    }

    fun recordRunResult(
        routineId: String,
        runAtIso: String,
        status: String,
        summary: String,
        conversationId: String?,
    ) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("last_run_at", runAtIso)
            put("last_status", status)
            put("last_summary", summary)
            put("last_conversation_id", conversationId)
        }
        db.beginTransaction()
        try {
            val updated = db.update("routines", values, "routine_id = ?", arrayOf(routineId))
            if (updated > 0) {
                val runValues = ContentValues().apply {
                    put("run_id", "rrun_${UUID.randomUUID().toString().replace("-", "").take(12)}")
                    put("routine_id", routineId)
                    put("run_at", runAtIso)
                    put("status", status)
                    put("summary", summary)
                    put("conversation_id", conversationId)
                }
                db.insert("routine_runs", null, runValues)
                db.execSQL(
                    """
                    DELETE FROM routine_runs
                    WHERE routine_id = ?
                      AND run_id NOT IN (
                          SELECT run_id FROM routine_runs
                          WHERE routine_id = ?
                          ORDER BY run_at DESC, rowid DESC
                          LIMIT ?
                      )
                    """.trimIndent(),
                    arrayOf<Any>(routineId, routineId, MAX_RUN_HISTORY_PER_ROUTINE),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun listRoutineRuns(
        routineId: String,
        limit: Int = MAX_RUN_HISTORY_PER_ROUTINE,
    ): List<RoutineRunRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val safeLimit = limit.coerceIn(1, MAX_RUN_HISTORY_PER_ROUTINE)
        val out = mutableListOf<RoutineRunRecord>()
        db.rawQuery(
            "SELECT * FROM routine_runs WHERE routine_id = ? ORDER BY run_at DESC, rowid DESC LIMIT $safeLimit",
            arrayOf(routineId),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRoutineRunRecord())
        }
        out
    }

    fun listRoutineRunCounts(): Map<String, Int> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableMapOf<String, Int>()
        db.rawQuery(
            "SELECT routine_id, COUNT(*) FROM routine_runs GROUP BY routine_id",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = c.getInt(1)
            }
        }
        out
    }

    fun incrementCompletedRuns(routineId: String): Int = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE routines SET completed_runs = COALESCE(completed_runs, 0) + 1 WHERE routine_id = ?",
                arrayOf<Any>(routineId),
            )
            val count = db.rawQuery(
                "SELECT COALESCE(completed_runs, 0) FROM routines WHERE routine_id = ? LIMIT 1",
                arrayOf(routineId),
            ).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            db.setTransactionSuccessful()
            count
        } finally {
            db.endTransaction()
        }
    }

    fun deleteRoutine(routineId: String): Boolean = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("routines", "routine_id = ?", arrayOf(routineId)) > 0
    }

    fun addInboxItem(record: InboxItemRecord) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("item_id", record.itemId)
            put("source", record.source)
            put("title", record.title.trim())
            put("summary_markdown", record.summaryMarkdown)
            put("conversation_id", record.conversationId)
            put("is_read", if (record.isRead) 1 else 0)
            put("created_at", record.createdAt)
        }
        db.insertWithOnConflict("inbox_items", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listInboxItems(unreadOnly: Boolean = false, limit: Int = 50): List<InboxItemRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val safeLimit = limit.coerceIn(1, 200)
        val sql = if (unreadOnly) {
            "SELECT * FROM inbox_items WHERE is_read = 0 ORDER BY created_at DESC LIMIT $safeLimit"
        } else {
            "SELECT * FROM inbox_items ORDER BY created_at DESC LIMIT $safeLimit"
        }
        val out = mutableListOf<InboxItemRecord>()
        db.rawQuery(sql, emptyArray()).use { c ->
            while (c.moveToNext()) out.add(c.toInboxItemRecord())
        }
        out
    }

    fun unreadCount(): Int = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM inbox_items WHERE is_read = 0", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun markInboxRead(itemId: String) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("is_read", 1) }
        db.update("inbox_items", values, "item_id = ?", arrayOf(itemId))
    }

    fun markAllInboxRead() = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("is_read", 1) }
        db.update("inbox_items", values, "is_read = 0", emptyArray())
    }

    fun getInboxItem(itemId: String): InboxItemRecord? = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM inbox_items WHERE item_id = ? LIMIT 1",
            arrayOf(itemId),
        ).use { c ->
            if (c.moveToFirst()) c.toInboxItemRecord() else null
        }
    }

    fun deleteInboxItem(itemId: String): Boolean = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("inbox_items", "item_id = ?", arrayOf(itemId)) > 0
    }

    private fun Cursor.toRoutineRecord(): RoutineRecord = RoutineRecord(
        routineId = getString(getColumnIndexOrThrow("routine_id")),
        title = getString(getColumnIndexOrThrow("title")),
        prompt = getString(getColumnIndexOrThrow("prompt")),
        targetMode = getString(getColumnIndexOrThrow("target_mode")),
        projectId = getNullableString("project_id"),
        cronOrSchedule = getString(getColumnIndexOrThrow("cron_or_schedule")),
        enabled = getInt(getColumnIndexOrThrow("enabled")) != 0,
        requireWifi = getInt(getColumnIndexOrThrow("require_wifi")) != 0,
        requireCharging = getInt(getColumnIndexOrThrow("require_charging")) != 0,
        silentUnlessNotable = getInt(getColumnIndexOrThrow("silent_unless_notable")) != 0,
        quotaPolicy = getNullableString("quota_policy") ?: RoutineRecord.QUOTA_POLICY_DEFER_CRITICAL,
        deferredUntilIso = getNullableString("deferred_until_iso"),
        lastRunAt = getNullableString("last_run_at"),
        lastStatus = getNullableString("last_status"),
        lastSummary = getNullableString("last_summary"),
        lastConversationId = getNullableString("last_conversation_id"),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
        timezoneId = getNullableString("timezone_id"),
        maxRuns = getNullableInt("max_runs"),
        completedRuns = getNullableInt("completed_runs") ?: 0,
        deliveryTarget = getNullableString("delivery_target") ?: RoutineRecord.DELIVERY_INBOX_NOTIFY,
        deliveryConversationId = getNullableString("delivery_conversation_id"),
    )

    private fun Cursor.toRoutineRunRecord(): RoutineRunRecord = RoutineRunRecord(
        runId = getString(getColumnIndexOrThrow("run_id")),
        routineId = getString(getColumnIndexOrThrow("routine_id")),
        runAt = getString(getColumnIndexOrThrow("run_at")),
        status = getString(getColumnIndexOrThrow("status")),
        summary = getString(getColumnIndexOrThrow("summary")),
        conversationId = getNullableString("conversation_id"),
    )

    private fun Cursor.toInboxItemRecord(): InboxItemRecord = InboxItemRecord(
        itemId = getString(getColumnIndexOrThrow("item_id")),
        source = getString(getColumnIndexOrThrow("source")),
        title = getString(getColumnIndexOrThrow("title")),
        summaryMarkdown = getString(getColumnIndexOrThrow("summary_markdown")),
        conversationId = getNullableString("conversation_id"),
        isRead = getInt(getColumnIndexOrThrow("is_read")) != 0,
        createdAt = getString(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.getNullableString(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun Cursor.getNullableInt(col: String): Int? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getInt(idx)
    }

    companion object {
        const val MAX_RUN_HISTORY_PER_ROUTINE = 50
    }
}
