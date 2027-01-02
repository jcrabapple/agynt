package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.UUID

data class ReminderRecord(
    val reminderId: String,
    val title: String,
    val notes: String,
    val triggerAtMs: Long,
    val fired: Boolean,
    val createdAt: String,
)

class ReminderStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun createReminder(title: String, notes: String = "", triggerAtMs: Long): ReminderRecord =
        withDbLock {
            val db = dbHelper.writableDatabase
            val record = ReminderRecord(
                reminderId = "rem_${UUID.randomUUID().toString().take(8)}",
                title = title.trim(),
                notes = notes.trim(),
                triggerAtMs = triggerAtMs,
                fired = false,
                createdAt = ConversationStore.nowIso(),
            )
            val values = ContentValues().apply {
                put("reminder_id", record.reminderId)
                put("title", record.title)
                put("notes", record.notes)
                put("trigger_at_ms", record.triggerAtMs)
                put("fired", 0)
                put("created_at", record.createdAt)
            }
            db.insertWithOnConflict("reminders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            record
        }

    fun listReminders(includeFired: Boolean = false): List<ReminderRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val sql = if (includeFired) {
            "SELECT reminder_id, title, notes, trigger_at_ms, fired, created_at FROM reminders ORDER BY trigger_at_ms ASC"
        } else {
            "SELECT reminder_id, title, notes, trigger_at_ms, fired, created_at FROM reminders WHERE fired = 0 ORDER BY trigger_at_ms ASC"
        }
        val out = mutableListOf<ReminderRecord>()
        db.rawQuery(sql, emptyArray()).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ReminderRecord(
                        reminderId = c.getString(0),
                        title = c.getString(1),
                        notes = c.getString(2),
                        triggerAtMs = c.getLong(3),
                        fired = c.getInt(4) != 0,
                        createdAt = c.getString(5),
                    ),
                )
            }
        }
        out
    }

    fun getReminder(reminderId: String): ReminderRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT reminder_id, title, notes, trigger_at_ms, fired, created_at FROM reminders WHERE reminder_id = ? LIMIT 1",
            arrayOf(reminderId),
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            ReminderRecord(
                reminderId = c.getString(0),
                title = c.getString(1),
                notes = c.getString(2),
                triggerAtMs = c.getLong(3),
                fired = c.getInt(4) != 0,
                createdAt = c.getString(5),
            )
        }
    }

    fun markFired(reminderId: String) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("fired", 1) }
        db.update("reminders", values, "reminder_id = ?", arrayOf(reminderId))
    }

    fun rescheduleReminder(reminderId: String, newTriggerAtMs: Long): ReminderRecord? = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("trigger_at_ms", newTriggerAtMs)
            put("fired", 0)
        }
        val updated = db.update("reminders", values, "reminder_id = ?", arrayOf(reminderId))
        if (updated <= 0) return@withDbLock null
        getReminder(reminderId)
    }

    fun deleteReminder(reminderId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("reminders", "reminder_id = ?", arrayOf(reminderId)) > 0
    }
}
