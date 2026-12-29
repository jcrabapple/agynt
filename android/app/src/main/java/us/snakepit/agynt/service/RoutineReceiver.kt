package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class RoutineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FIRE_ROUTINE) return
        val routineId = intent.getStringExtra(EXTRA_ROUTINE_ID) ?: return
        val serviceIntent = Intent(context, RoutineRunnerService::class.java).apply {
            putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routineId)
            putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, false)
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }

    companion object {
        const val ACTION_FIRE_ROUTINE = "us.snakepit.agynt.action.FIRE_ROUTINE"
        const val EXTRA_ROUTINE_ID = "routine_id"
    }
}
