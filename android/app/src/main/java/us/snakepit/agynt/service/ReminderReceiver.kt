package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.AgyntApp

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FIRE) return
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.ifBlank { null } ?: return
        val app = context.applicationContext as? AgyntApp ?: return
        val reminder = app.reminderStore.getReminder(reminderId) ?: return
        app.reminderStore.markFired(reminderId)
        AgyntNotifications.safeNotify(
            context = context,
            id = ReminderScheduler.requestCodeForReminder(reminderId),
            notification = AgyntNotifications.buildReminderNotification(
                context = context,
                title = reminder.title,
                notes = reminder.notes,
            ),
        )
    }

    companion object {
        const val ACTION_FIRE = "us.snakepit.agynt.action.FIRE_REMINDER"
        const val EXTRA_REMINDER_ID = "reminder_id"
    }
}
