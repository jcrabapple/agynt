package us.snakepit.agynt.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineStore

object RoutineScheduler {

    fun requestCodeForRoutine(routineId: String): Int {
        val rawHash = "agynt_routine|$routineId".hashCode()
        return 1_100_000 + ((rawHash and 0x7fffffff) % 800_000)
    }

    fun scheduleRoutine(
        context: Context,
        routine: RoutineRecord,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!routine.enabled) {
            cancelRoutine(context, routine.routineId)
            return false
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val intent = Intent(context, RoutineReceiver::class.java).apply {
            action = RoutineReceiver.ACTION_FIRE_ROUTINE
            putExtra(RoutineReceiver.EXTRA_ROUTINE_ID, routine.routineId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCodeForRoutine(routine.routineId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val triggerAtMs = RoutineSchedule.computeNextTriggerMsOrNull(routine.cronOrSchedule, nowMs)
            ?: return false
        return try {
            if (ReminderScheduler.canScheduleExactAlarms(context)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
            true
        } catch (_: SecurityException) {
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                true
            }.getOrDefault(false)
        }
    }

    fun cancelRoutine(context: Context, routineId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val existing = PendingIntent.getBroadcast(
            context,
            requestCodeForRoutine(routineId),
            Intent(context, RoutineReceiver::class.java).apply {
                action = RoutineReceiver.ACTION_FIRE_ROUTINE
                putExtra(RoutineReceiver.EXTRA_ROUTINE_ID, routineId)
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existing != null) {
            alarmManager.cancel(existing)
            existing.cancel()
        }
    }

    fun rescheduleAllEnabled(
        context: Context,
        store: RoutineStore,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        var count = 0
        for (routine in store.listRoutines(enabledOnly = true)) {
            if (scheduleRoutine(context, routine, nowMs)) count++
        }
        return count
    }
}
