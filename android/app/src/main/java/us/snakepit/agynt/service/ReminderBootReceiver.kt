package us.snakepit.agynt.service

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.backup.BackupSyncScheduler
import us.snakepit.agynt.data.QueuedPromptRecord

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (!isSupportedAction(action)) return
        val app = context.applicationContext as? AgyntApp ?: return
        goAsyncOn(app.appScope) {
            rescheduleAll(app)
        }
    }

    data class RescheduleSummary(
        val remindersScheduled: Int,
        val routinesScheduled: Int,
        val backupScheduled: Boolean,
    )

    companion object {
        private val rescheduleLock = Any()

        internal fun isSupportedAction(action: String?): Boolean = when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED -> true
            else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        }

        /**
         * Idempotently reschedules all pending/overdue reminders, enabled routines,
         * and WebDAV auto-backup alarms. Safe to call from app startup off-main
         * as well as system reschedule broadcasts.
         */
        fun rescheduleAll(
            app: AgyntApp,
            nowMs: Long = System.currentTimeMillis(),
        ): RescheduleSummary = synchronized(rescheduleLock) {
            val reminders = ReminderScheduler.rescheduleAllPending(app, app.reminderStore, nowMs)
            val routines = RoutineScheduler.rescheduleAllEnabled(app, app.routineStore, nowMs)
            val backup = BackupSyncScheduler.syncSchedule(app, app.preferences, nowMs)
            runCatching {
                app.queuedPromptStore.resetAllRunningToPending(
                    queueReason = QueuedPromptRecord.REASON_QUOTA_RESET,
                )
            }
            runCatching { QuotaResetScheduler.syncFromStoredState(app, nowMs) }
            RescheduleSummary(
                remindersScheduled = reminders,
                routinesScheduled = routines,
                backupScheduled = backup,
            )
        }
    }
}
