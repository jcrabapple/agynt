package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.AgyntApp

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? AgyntApp ?: return
        ReminderScheduler.rescheduleAllPending(context, app.reminderStore)
        RoutineScheduler.rescheduleAllEnabled(context, app.routineStore)
    }
}
