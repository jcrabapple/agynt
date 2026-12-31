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
    val triggerKind: String = TRIGGER_KIND_SCHEDULE,
    val triggerFilter: String = "",
    val constraintPolicy: String = CONSTRAINT_POLICY_WAIT_UNTIL_MET,
    val expiryMinutes: Int = DEFAULT_EXPIRY_MINUTES,
    val cooldownMinutes: Int = DEFAULT_COOLDOWN_MINUTES,
    val queuedConstraintsUntilIso: String? = null,
    val lastEventTriggeredAtMs: Long? = null,
) {
    val protectsQuota: Boolean
        get() = quotaPolicy != QUOTA_POLICY_ALWAYS_RUN

    val isEventTriggered: Boolean
        get() = triggerKind != TRIGGER_KIND_SCHEDULE

    val waitsForConstraints: Boolean
        get() = constraintPolicy != CONSTRAINT_POLICY_SKIP_IF_UNMET

    companion object {
        const val QUOTA_POLICY_DEFER_CRITICAL = "defer_critical"
        const val QUOTA_POLICY_ALWAYS_RUN = "always_run"

        const val TRIGGER_KIND_SCHEDULE = "schedule"
        const val TRIGGER_KIND_PUSH_ALERT = "push_alert"
        const val TRIGGER_KIND_REMINDER_DUE = "reminder_due"
        const val TRIGGER_KIND_DEVICE_STATE = "device_state"

        const val DEVICE_STATE_WIFI_CONNECTED = "wifi_connected"
        const val DEVICE_STATE_CHARGING_CONNECTED = "charging_connected"
        const val DEVICE_STATE_WIFI_AND_CHARGING = "wifi_and_charging"

        const val CONSTRAINT_POLICY_WAIT_UNTIL_MET = "wait_until_met"
        const val CONSTRAINT_POLICY_SKIP_IF_UNMET = "skip_if_unmet"

        const val DEFAULT_EXPIRY_MINUTES = 360
        const val DEFAULT_COOLDOWN_MINUTES = 15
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
            put("trigger_kind", record.triggerKind)
            put("trigger_filter", record.triggerFilter.trim())
            put("constraint_policy", record.constraintPolicy)
            put("expiry_minutes", record.expiryMinutes.coerceIn(5, 1440))
            put("cooldown_minutes", record.cooldownMinutes.coerceIn(1, 1440))
            put("queued_constraints_until_iso", record.queuedConstraintsUntilIso)
            if (record.lastEventTriggeredAtMs != null) {
                put("last_event_triggered_at_ms", record.lastEventTriggeredAtMs)
            } else {
                putNull("last_event_triggered_at_ms")
            }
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
                put("queued_constraints_until_iso", null as String?)
            }
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun listEnabledByTriggerKind(triggerKind: String): List<RoutineRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<RoutineRecord>()
        db.rawQuery(
            "SELECT * FROM routines WHERE enabled = 1 AND trigger_kind = ? ORDER BY created_at DESC",
            arrayOf(triggerKind),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toRoutineRecord())
        }
        out
    }

    fun setRoutineQueuedConstraintsUntil(routineId: String, queuedUntilIso: String?) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("queued_constraints_until_iso", queuedUntilIso)
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun recordEventTriggeredAt(routineId: String, triggeredAtMs: Long) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("last_event_triggered_at_ms", triggeredAtMs)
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
        triggerKind = getNullableString("trigger_kind") ?: RoutineRecord.TRIGGER_KIND_SCHEDULE,
        triggerFilter = getNullableString("trigger_filter").orEmpty(),
        constraintPolicy = getNullableString("constraint_policy")
            ?: RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET,
        expiryMinutes = getNullableInt("expiry_minutes") ?: RoutineRecord.DEFAULT_EXPIRY_MINUTES,
        cooldownMinutes = getNullableInt("cooldown_minutes") ?: RoutineRecord.DEFAULT_COOLDOWN_MINUTES,
        queuedConstraintsUntilIso = getNullableString("queued_constraints_until_iso"),
        lastEventTriggeredAtMs = getNullableLong("last_event_triggered_at_ms"),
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
        val idx = getColumnIndex(col)
        if (idx < 0) return null
        return if (isNull(idx)) null else getString(idx)
    }

    private fun Cursor.getNullableInt(col: String): Int? {
        val idx = getColumnIndex(col)
        if (idx < 0) return null
        return if (isNull(idx)) null else getInt(idx)
    }

    private fun Cursor.getNullableLong(col: String): Long? {
        val idx = getColumnIndex(col)
        if (idx < 0) return null
        return if (isNull(idx)) null else getLong(idx)
    }

    companion object {
        const val MAX_RUN_HISTORY_PER_ROUTINE = 50
    }
}
