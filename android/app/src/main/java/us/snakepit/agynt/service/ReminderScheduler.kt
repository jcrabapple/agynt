package us.snakepit.agynt.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import us.snakepit.agynt.data.ReminderRecord
import us.snakepit.agynt.data.ReminderStore

object ReminderScheduler {
    private const val TAG = "ReminderScheduler"

    fun requestCodeForReminder(reminderId: String): Int =
        AgyntNotifications.reminderNotificationId(reminderId)

    data class ScheduleOutcome(
        val scheduled: Boolean,
        val exact: Boolean,
    )

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

    fun scheduleReminder(context: Context, reminder: ReminderRecord): Boolean =
        scheduleReminderWithOutcome(context, reminder).scheduled

    fun scheduleReminderWithOutcome(context: Context, reminder: ReminderRecord): ScheduleOutcome {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
            ?: return ScheduleOutcome(scheduled = false, exact = false)
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ReminderReceiver.ACTION_FIRE
            putExtra(ReminderReceiver.EXTRA_REMINDER_ID, reminder.reminderId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCodeForReminder(reminder.reminderId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val triggerAt = reminder.triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 1_000L)
        return try {
            val canExact = canScheduleExactAlarms(context)
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                ScheduleOutcome(scheduled = true, exact = true)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                ScheduleOutcome(scheduled = true, exact = false)
            }
        } catch (_: SecurityException) {
            val fallbackOk = runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                true
            }.getOrDefault(false)
            ScheduleOutcome(scheduled = fallbackOk, exact = false)
        }
    }

    fun cancelReminder(context: Context, reminderId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val existing = PendingIntent.getBroadcast(
            context,
            requestCodeForReminder(reminderId),
            Intent(context, ReminderReceiver::class.java).apply {
                action = ReminderReceiver.ACTION_FIRE
                putExtra(ReminderReceiver.EXTRA_REMINDER_ID, reminderId)
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existing != null) {
            alarmManager.cancel(existing)
            existing.cancel()
        }
    }

    fun rescheduleAllPending(
        context: Context,
        store: ReminderStore,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        var count = 0
        for (reminder in store.listReminders(includeFired = false)) {
            if (reminder.triggerAtMs <= nowMs) {
                val notifId = AgyntNotifications.reminderNotificationId(reminder.reminderId)
                val notified = AgyntNotifications.safeNotify(
                    context = context,
                    id = notifId,
                    notification = AgyntNotifications.buildReminderNotification(
                        context = context,
                        title = reminder.title,
                        notes = reminder.notes,
                        reminderId = reminder.reminderId,
                        notificationId = notifId,
                    ),
                )
                if (notified) {
                    store.markFired(reminder.reminderId)
                } else {
                    runCatching {
                        Log.w(
                            TAG,
                            "Overdue reminder ${reminder.reminderId} notification not posted; keeping pending.",
                        )
                    }
                }
            } else if (scheduleReminder(context, reminder)) {
                count++
            }
        }
        return count
    }
}
