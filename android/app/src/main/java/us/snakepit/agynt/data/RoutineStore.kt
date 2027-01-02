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
    val personaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    val cronOrSchedule: String,
    val enabled: Boolean = true,
    val requireWifi: Boolean = false,
    val requireCharging: Boolean = false,
    val silentUnlessNotable: Boolean = false,
    val skillSlugs: List<String> = emptyList(),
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
    val timezoneId: String? = null,
    val maxRuns: Int? = null,
    val completedRuns: Int = 0,
    val deliveryTarget: String = DELIVERY_INBOX_NOTIFY,
    val deliveryConversationId: String? = null,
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
        const val TRIGGER_KIND_REMOTE_TASK_FINISHED = "remote_task_finished"

        const val REMOTE_TASK_OUTCOME_ANY = "any"
        const val REMOTE_TASK_OUTCOME_COMPLETED = "completed"
        const val REMOTE_TASK_OUTCOME_ERROR = "error"

        const val DEVICE_STATE_WIFI_CONNECTED = "wifi_connected"
        const val DEVICE_STATE_CHARGING_CONNECTED = "charging_connected"
        const val DEVICE_STATE_WIFI_AND_CHARGING = "wifi_and_charging"

        const val CONSTRAINT_POLICY_WAIT_UNTIL_MET = "wait_until_met"
        const val CONSTRAINT_POLICY_SKIP_IF_UNMET = "skip_if_unmet"

        const val DEFAULT_EXPIRY_MINUTES = 360
        const val DEFAULT_COOLDOWN_MINUTES = 15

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

data class StagedActionRecord(
    val actionId: String,
    val inboxItemId: String? = null,
    val routineId: String? = null,
    val toolName: String,
    val headline: String,
    val summary: String,
    val rawArgsJson: String,
    val matcherJson: String? = null,
    val allowSavedRule: Boolean = true,
    val status: String = STATUS_PENDING,
    val resultMessage: String? = null,
    val createdAt: String,
    val expiresAtMs: Long,
    val resolvedAt: String? = null,
) {
    fun isExpiredAt(nowMs: Long = System.currentTimeMillis()): Boolean =
        status == STATUS_EXPIRED || (status == STATUS_PENDING && nowMs >= expiresAtMs)

    val canSaveScopedRule: Boolean
        get() = allowSavedRule && !matcherJson.isNullOrBlank() && PermissionRuleMatcher.isScopedMatcher(matcherJson)

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_EXECUTING = "executing"
        const val STATUS_EXECUTED = "executed"
        const val STATUS_DISMISSED = "dismissed"
        const val STATUS_EXPIRED = "expired"
        const val STATUS_FAILED = "failed"

        const val DEFAULT_EXPIRATION_MS = 24L * 60L * 60L * 1000L
    }
}

sealed class StagedActionClaimResult {
    data class Claimed(val record: StagedActionRecord) : StagedActionClaimResult()
    data class AlreadyResolved(val record: StagedActionRecord) : StagedActionClaimResult()
    data class Expired(val record: StagedActionRecord) : StagedActionClaimResult()
    data object NotFound : StagedActionClaimResult()
}

/**
 * Thread-safe SQLite repository for local scheduled routines and the assistant inbox.
 */
class RoutineStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun upsertRoutine(record: RoutineRecord) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("title", record.title.trim())
            put("prompt", record.prompt.trim())
            put("target_mode", record.targetMode)
            put("project_id", record.projectId)
            put("persona_slug", record.personaSlug.trim().ifEmpty { BuiltinPersonas.SLUG_AGYNT })
            put("cron_or_schedule", record.cronOrSchedule.trim())
            put("enabled", if (record.enabled) 1 else 0)
            put("require_wifi", if (record.requireWifi) 1 else 0)
            put("require_charging", if (record.requireCharging) 1 else 0)
            put("silent_unless_notable", if (record.silentUnlessNotable) 1 else 0)
            put("skill_slugs", serializeSkillSlugs(record.skillSlugs))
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

    fun getRoutine(routineId: String): RoutineRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM routines WHERE routine_id = ? LIMIT 1", arrayOf(routineId)).use { c ->
            if (c.moveToFirst()) c.toRoutineRecord() else null
        }
    }

    fun listRoutines(enabledOnly: Boolean = false): List<RoutineRecord> = withDbLock {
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

    fun setRoutineEnabled(routineId: String, enabled: Boolean) = withDbLock {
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

    fun listEnabledByTriggerKind(triggerKind: String): List<RoutineRecord> = withDbLock {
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

    fun setRoutineQueuedConstraintsUntil(routineId: String, queuedUntilIso: String?) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("queued_constraints_until_iso", queuedUntilIso)
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun recordEventTriggeredAt(routineId: String, triggeredAtMs: Long) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("last_event_triggered_at_ms", triggeredAtMs)
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun setRoutineDeferredUntil(routineId: String, deferredUntilIso: String?) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("deferred_until_iso", deferredUntilIso)
        }
        db.update("routines", values, "routine_id = ?", arrayOf(routineId))
    }

    fun listDeferredRoutines(): List<RoutineRecord> = withDbLock {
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
    ) = withDbLock {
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
    ): List<RoutineRunRecord> = withDbLock {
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

    fun listRoutineRunCounts(): Map<String, Int> = withDbLock {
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

    fun incrementCompletedRuns(routineId: String): Int = withDbLock {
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

    fun deleteRoutine(routineId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("routines", "routine_id = ?", arrayOf(routineId)) > 0
    }

    fun addInboxItem(record: InboxItemRecord) = withDbLock {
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

    fun listInboxItems(unreadOnly: Boolean = false, limit: Int = 50): List<InboxItemRecord> = withDbLock {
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

    fun unreadCount(): Int = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM inbox_items WHERE is_read = 0", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun markInboxRead(itemId: String) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("is_read", 1) }
        db.update("inbox_items", values, "item_id = ?", arrayOf(itemId))
    }

    fun markAllInboxRead() = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("is_read", 1) }
        db.update("inbox_items", values, "is_read = 0", emptyArray())
    }

    fun getInboxItem(itemId: String): InboxItemRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM inbox_items WHERE item_id = ? LIMIT 1",
            arrayOf(itemId),
        ).use { c ->
            if (c.moveToFirst()) c.toInboxItemRecord() else null
        }
    }

    fun deleteInboxItem(itemId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("inbox_items", "item_id = ?", arrayOf(itemId)) > 0
    }

    fun insertStagedAction(record: StagedActionRecord) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("action_id", record.actionId)
            put("inbox_item_id", record.inboxItemId)
            put("routine_id", record.routineId)
            put("tool_name", record.toolName)
            put("headline", record.headline)
            put("summary", record.summary)
            put("raw_args_json", record.rawArgsJson)
            put("matcher_json", record.matcherJson)
            put("allow_saved_rule", if (record.allowSavedRule) 1 else 0)
            put("status", record.status)
            put("result_message", record.resultMessage)
            put("created_at", record.createdAt)
            put("expires_at_ms", record.expiresAtMs)
            put("resolved_at", record.resolvedAt)
        }
        db.insertWithOnConflict("staged_actions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun linkStagedActionsToInboxItem(actionIds: List<String>, inboxItemId: String) = withDbLock {
        if (actionIds.isEmpty()) return@withDbLock
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply { put("inbox_item_id", inboxItemId) }
            for (actionId in actionIds) {
                db.update("staged_actions", values, "action_id = ?", arrayOf(actionId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteUnlinkedStagedActions(actionIds: List<String>) = withDbLock {
        if (actionIds.isEmpty()) return@withDbLock
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (actionId in actionIds) {
                db.delete("staged_actions", "action_id = ? AND inbox_item_id IS NULL", arrayOf(actionId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getStagedAction(actionId: String): StagedActionRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM staged_actions WHERE action_id = ? LIMIT 1",
            arrayOf(actionId),
        ).use { c ->
            if (c.moveToFirst()) c.toStagedActionRecord() else null
        }
    }

    fun listStagedActionsForInboxItem(inboxItemId: String): List<StagedActionRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<StagedActionRecord>()
        db.rawQuery(
            "SELECT * FROM staged_actions WHERE inbox_item_id = ? ORDER BY created_at ASC, rowid ASC",
            arrayOf(inboxItemId),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toStagedActionRecord())
        }
        out
    }

    fun listStagedActionsForInboxItems(inboxItemIds: Collection<String>): Map<String, List<StagedActionRecord>> =
        withDbLock {
            if (inboxItemIds.isEmpty()) return@withDbLock emptyMap()
            val ids = inboxItemIds.distinct()
            val placeholders = ids.joinToString(",") { "?" }
            val db = dbHelper.readableDatabase
            val grouped = LinkedHashMap<String, MutableList<StagedActionRecord>>()
            db.rawQuery(
                "SELECT * FROM staged_actions WHERE inbox_item_id IN ($placeholders) ORDER BY created_at ASC, rowid ASC",
                ids.toTypedArray(),
            ).use { c ->
                while (c.moveToNext()) {
                    val rec = c.toStagedActionRecord()
                    val key = rec.inboxItemId ?: continue
                    grouped.getOrPut(key) { mutableListOf() }.add(rec)
                }
            }
            grouped
        }

    fun expireStaleStagedActions(
        nowMs: Long = System.currentTimeMillis(),
        resolvedAtIso: String = ConversationStore.nowIso(),
    ): Int = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", StagedActionRecord.STATUS_EXPIRED)
            put("resolved_at", resolvedAtIso)
        }
        db.update(
            "staged_actions",
            values,
            "status = ? AND expires_at_ms <= ?",
            arrayOf(StagedActionRecord.STATUS_PENDING, nowMs.toString()),
        )
    }

    /**
     * Atomically transitions a pending, unexpired staged action to `executing` so concurrent
     * taps or replays can never execute the same proposal more than once.
     */
    fun claimStagedActionForExecution(
        actionId: String,
        nowMs: Long = System.currentTimeMillis(),
        nowIso: String = ConversationStore.nowIso(),
    ): StagedActionClaimResult = withDbLock {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT * FROM staged_actions WHERE action_id = ? LIMIT 1",
                arrayOf(actionId),
            ).use { c ->
                if (c.moveToFirst()) c.toStagedActionRecord() else null
            } ?: return@withDbLock StagedActionClaimResult.NotFound

            if (current.status != StagedActionRecord.STATUS_PENDING) {
                db.setTransactionSuccessful()
                return@withDbLock StagedActionClaimResult.AlreadyResolved(current)
            }

            if (nowMs >= current.expiresAtMs) {
                val expiredValues = ContentValues().apply {
                    put("status", StagedActionRecord.STATUS_EXPIRED)
                    put("resolved_at", nowIso)
                }
                db.update(
                    "staged_actions",
                    expiredValues,
                    "action_id = ? AND status = ?",
                    arrayOf(actionId, StagedActionRecord.STATUS_PENDING),
                )
                db.setTransactionSuccessful()
                return@withDbLock StagedActionClaimResult.Expired(
                    current.copy(status = StagedActionRecord.STATUS_EXPIRED, resolvedAt = nowIso),
                )
            }

            val claimValues = ContentValues().apply {
                put("status", StagedActionRecord.STATUS_EXECUTING)
            }
            val updated = db.update(
                "staged_actions",
                claimValues,
                "action_id = ? AND status = ?",
                arrayOf(actionId, StagedActionRecord.STATUS_PENDING),
            )
            db.setTransactionSuccessful()
            if (updated == 1) {
                StagedActionClaimResult.Claimed(current.copy(status = StagedActionRecord.STATUS_EXECUTING))
            } else {
                StagedActionClaimResult.AlreadyResolved(current)
            }
        } finally {
            db.endTransaction()
        }
    }

    fun completeStagedActionExecution(
        actionId: String,
        success: Boolean,
        resultMessage: String,
        resolvedAtIso: String = ConversationStore.nowIso(),
    ) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(
                "status",
                if (success) StagedActionRecord.STATUS_EXECUTED else StagedActionRecord.STATUS_FAILED,
            )
            put("result_message", resultMessage)
            put("resolved_at", resolvedAtIso)
        }
        db.update(
            "staged_actions",
            values,
            "action_id = ? AND status = ?",
            arrayOf(actionId, StagedActionRecord.STATUS_EXECUTING),
        )
    }

    fun dismissStagedAction(
        actionId: String,
        resolvedAtIso: String = ConversationStore.nowIso(),
    ): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", StagedActionRecord.STATUS_DISMISSED)
            put("resolved_at", resolvedAtIso)
        }
        db.update(
            "staged_actions",
            values,
            "action_id = ? AND status = ?",
            arrayOf(actionId, StagedActionRecord.STATUS_PENDING),
        ) > 0
    }

    private fun Cursor.toRoutineRecord(): RoutineRecord = RoutineRecord(
        routineId = getString(getColumnIndexOrThrow("routine_id")),
        title = getString(getColumnIndexOrThrow("title")),
        prompt = getString(getColumnIndexOrThrow("prompt")),
        targetMode = getString(getColumnIndexOrThrow("target_mode")),
        projectId = getNullableString("project_id"),
        personaSlug = getColumnIndex("persona_slug").takeIf { it >= 0 }?.let { idx ->
            if (isNull(idx)) null else getString(idx)
        }?.trim()?.takeIf { it.isNotEmpty() } ?: BuiltinPersonas.SLUG_AGYNT,
        cronOrSchedule = getString(getColumnIndexOrThrow("cron_or_schedule")),
        enabled = getInt(getColumnIndexOrThrow("enabled")) != 0,
        requireWifi = getInt(getColumnIndexOrThrow("require_wifi")) != 0,
        requireCharging = getInt(getColumnIndexOrThrow("require_charging")) != 0,
        silentUnlessNotable = getInt(getColumnIndexOrThrow("silent_unless_notable")) != 0,
        skillSlugs = parseSkillSlugs(getNullableString("skill_slugs")),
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

    private fun Cursor.toStagedActionRecord(): StagedActionRecord = StagedActionRecord(
        actionId = getString(getColumnIndexOrThrow("action_id")),
        inboxItemId = getNullableString("inbox_item_id"),
        routineId = getNullableString("routine_id"),
        toolName = getString(getColumnIndexOrThrow("tool_name")),
        headline = getString(getColumnIndexOrThrow("headline")),
        summary = getString(getColumnIndexOrThrow("summary")),
        rawArgsJson = getString(getColumnIndexOrThrow("raw_args_json")),
        matcherJson = getNullableString("matcher_json"),
        allowSavedRule = getInt(getColumnIndexOrThrow("allow_saved_rule")) != 0,
        status = getString(getColumnIndexOrThrow("status")),
        resultMessage = getNullableString("result_message"),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
        expiresAtMs = getLong(getColumnIndexOrThrow("expires_at_ms")),
        resolvedAt = getNullableString("resolved_at"),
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
        const val MAX_ROUTINE_SKILLS = 5

        internal fun serializeSkillSlugs(slugs: List<String>): String = slugs
            .map { it.trim().removePrefix("/") }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_ROUTINE_SKILLS)
            .joinToString(",")

        internal fun parseSkillSlugs(raw: String?): List<String> = raw
            .orEmpty()
            .split(",")
            .map { it.trim().removePrefix("/") }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_ROUTINE_SKILLS)
    }
}
