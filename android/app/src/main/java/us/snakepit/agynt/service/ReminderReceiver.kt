package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import us.snakepit.agynt.AgyntApp

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FIRE) return
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.ifBlank { null } ?: return
        val app = context.applicationContext as? AgyntApp ?: return
        goAsyncOn(app.appScope) {
            val reminder = app.reminderStore.getReminder(reminderId) ?: return@goAsyncOn
            if (reminder.fired) return@goAsyncOn
            val dispatch = RoutineTriggerDispatcher.dispatchReminderDue(
                context = app,
                routineStore = app.routineStore,
                reminder = reminder,
            )
            if (dispatch.triggeredCount > 0) {
                app.reminderStore.markFired(reminderId)
                return@goAsyncOn
            }
            val notifId = AgyntNotifications.reminderNotificationId(reminderId)
            val notified = AgyntNotifications.safeNotify(
                context = app,
                id = notifId,
                notification = AgyntNotifications.buildReminderNotification(
                    context = app,
                    title = reminder.title,
                    notes = reminder.notes,
                    reminderId = reminderId,
                    notificationId = notifId,
                ),
            )
            if (notified) {
                app.reminderStore.markFired(reminderId)
            } else {
                runCatching {
                    Log.w(TAG, "Reminder $reminderId notification was not delivered; keeping reminder pending.")
                }
            }
        }
    }

    companion object {
        private const val TAG = "ReminderReceiver"
        const val ACTION_FIRE = "us.snakepit.agynt.action.FIRE_REMINDER"
        const val EXTRA_REMINDER_ID = "reminder_id"
    }
}
