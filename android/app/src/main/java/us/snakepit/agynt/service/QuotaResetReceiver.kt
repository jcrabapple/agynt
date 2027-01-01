package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.AgyntApp

/**
 * Non-exported BroadcastReceiver triggered by AlarmManager at the earliest quota bucket
 * resetTimeIso. Refreshes quota usage, updates home-screen widgets, and drains eligible
 * queued prompts and deferred routines via RoutineRunnerService.
 */
class QuotaResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_QUOTA_RESET_WAKEUP) return
        val app = context.applicationContext as? AgyntApp ?: return
        val startError = RoutineRunnerService.startQuotaResetDrain(app)
        if (startError != null) {
            // Fall back to a lightweight async quota refresh + widget update if FGS is blocked.
            goAsyncOn(app.appScope) {
                val outcome = QuotaSyncCoordinator.refreshIfEligible(app, force = true)
                if (outcome.snapshot == null) {
                    QuotaResetScheduler.scheduleRetryBackoffAlarm(app, QuotaSyncCoordinator.clockMs())
                }
            }
        }
    }

    companion object {
        const val ACTION_QUOTA_RESET_WAKEUP = "us.snakepit.agynt.action.QUOTA_RESET_WAKEUP"
    }
}
