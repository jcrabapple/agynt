package us.snakepit.agynt.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineStore
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object RoutineScheduler {
    private const val TAG = "RoutineScheduler"
    private const val EARLY_FIRE_GUARD_MS = 60_000L

    fun requestCodeForRoutine(routineId: String): Int {
        val rawHash = "agynt_routine|$routineId".hashCode()
        return 1_100_000 + ((rawHash and 0x7fffffff) % 800_000)
    }

    fun resolveZoneId(timezoneId: String?): ZoneId {
        val raw = timezoneId?.trim()
        if (raw.isNullOrEmpty()) return ZoneId.systemDefault()
        return runCatching { ZoneId.of(raw) }.getOrElse { ZoneId.systemDefault() }
    }

    /**
     * Computes the next trigger epoch millis for [schedule] strictly after [nowMs] in [zoneId],
     * preserving target wall-clock time across DST spring-forward gaps and using the earlier
     * offset on DST fall-back overlaps so wall-clock routines fire once per day without drifting.
     */
    fun computeNextTriggerMsOrNull(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val spec = RoutineSchedule.parseOrNull(schedule) ?: return null
        return when (spec) {
            is RoutineScheduleSpec.EveryHours -> nowMs + spec.hours * 3_600_000L
            is RoutineScheduleSpec.OneShot ->
                if (spec.triggerAtEpochMs > nowMs) spec.triggerAtEpochMs else null
            is RoutineScheduleSpec.Cron ->
                RoutineSchedule.computeNextCronTriggerMsOrNull(spec, nowMs, zoneId)
            is RoutineScheduleSpec.Daily -> computeNextWallClockTriggerMs(
                hour = spec.hour,
                minute = spec.minute,
                nowMs = nowMs,
                zoneId = zoneId,
                dayAllowed = { true },
            )
            is RoutineScheduleSpec.Weekdays -> computeNextWallClockTriggerMs(
                hour = spec.hour,
                minute = spec.minute,
                nowMs = nowMs,
                zoneId = zoneId,
                dayAllowed = { day -> day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY },
            )
            is RoutineScheduleSpec.CustomDays -> computeNextWallClockTriggerMs(
                hour = spec.hour,
                minute = spec.minute,
                nowMs = nowMs,
                zoneId = zoneId,
                dayAllowed = { day -> day in spec.days },
            )
        }
    }

    fun computeNextTriggerMs(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long = computeNextTriggerMsOrNull(schedule, nowMs, zoneId)
        ?: throw IllegalArgumentException(RoutineSchedule.validate(schedule) ?: "Invalid routine schedule: $schedule")

    fun isExhausted(routine: RoutineRecord): Boolean =
        routine.maxRuns != null && routine.completedRuns >= routine.maxRuns

    fun disableIfExhausted(
        context: Context,
        store: RoutineStore,
        routine: RoutineRecord,
    ): Boolean {
        val spec = RoutineSchedule.parseOrNull(routine.cronOrSchedule)
        val shouldDisable = spec is RoutineScheduleSpec.OneShot || isExhausted(routine)
        if (!shouldDisable) return false
        store.setRoutineEnabled(routine.routineId, false)
        cancelRoutine(context, routine.routineId)
        return true
    }

    private fun computeNextWallClockTriggerMs(
        hour: Int,
        minute: Int,
        nowMs: Long,
        zoneId: ZoneId,
        dayAllowed: (DayOfWeek) -> Boolean,
    ): Long {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val targetTime = LocalTime.of(hour, minute)
        var date = nowZdt.toLocalDate()
        for (step in 0..14) {
            if (dayAllowed(date.dayOfWeek)) {
                val candidate = ZonedDateTime.of(date, targetTime, zoneId).withEarlierOffsetAtOverlap()
                if (candidate.isAfter(nowZdt)) {
                    return candidate.toInstant().toEpochMilli()
                }
            }
            date = date.plusDays(1)
        }
        return ZonedDateTime.of(date, targetTime, zoneId).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
    }

    fun scheduleRoutine(
        context: Context,
        routine: RoutineRecord,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!routine.enabled || isExhausted(routine)) {
            cancelRoutine(context, routine.routineId)
            return false
        }
        if (routine.triggerKind != RoutineRecord.TRIGGER_KIND_SCHEDULE) {
            cancelAlarmOnly(context, routine.routineId)
            return if (routine.triggerKind == RoutineRecord.TRIGGER_KIND_DEVICE_STATE) {
                RoutineConstraintQueue.syncDeviceStateRoutine(context, routine)
            } else {
                RoutineConstraintQueue.cancelRoutineWork(context, routine.routineId)
                false
            }
        }
        RoutineConstraintQueue.syncDeviceStateRoutine(context, routine)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val zoneId = resolveZoneId(routine.timezoneId)
        val triggerAtMs = computeNextTriggerMsOrNull(routine.cronOrSchedule, nowMs, zoneId)
        if (triggerAtMs == null) {
            cancelRoutine(context, routine.routineId)
            return false
        }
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
        return try {
            if (ReminderScheduler.canScheduleExactAlarms(context)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
            true
        } catch (se: SecurityException) {
            runCatching {
                Log.w(TAG, "Exact alarm denied for routine ${routine.routineId}; using inexact alarm: ${se.message}")
            }
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                true
            }.getOrDefault(false)
        } catch (t: Throwable) {
            runCatching {
                Log.e(TAG, "Failed to schedule routine ${routine.routineId} (${t::class.java.simpleName})", t)
            }
            false
        }
    }

    /**
     * Reschedules the next occurrence when a routine alarm fires, guarding against
     * slightly early alarm delivery (< 60s before target minute) so the same occurrence
     * cannot re-arm immediately. One-shot routines and routines that have reached
     * [RoutineRecord.maxRuns] are not re-armed (and are disabled in [store] when provided).
     */
    fun scheduleNextAfterFire(
        context: Context,
        routine: RoutineRecord,
        nowMs: Long = System.currentTimeMillis(),
        store: RoutineStore? = null,
    ): Boolean {
        if (!routine.enabled) {
            cancelRoutine(context, routine.routineId)
            return false
        }
        if (routine.triggerKind != RoutineRecord.TRIGGER_KIND_SCHEDULE) {
            return false
        }
        val spec = RoutineSchedule.parseOrNull(routine.cronOrSchedule)
        if (spec is RoutineScheduleSpec.OneShot || isExhausted(routine)) {
            cancelRoutine(context, routine.routineId)
            store?.setRoutineEnabled(routine.routineId, false)
            return false
        }
        val zoneId = resolveZoneId(routine.timezoneId)
        val firstNext = computeNextTriggerMsOrNull(routine.cronOrSchedule, nowMs, zoneId)
        if (firstNext == null) {
            cancelRoutine(context, routine.routineId)
            return false
        }
        val effectiveNowMs = if (firstNext - nowMs < EARLY_FIRE_GUARD_MS) {
            firstNext + 1_000L
        } else {
            nowMs
        }
        return scheduleRoutine(context, routine, effectiveNowMs)
    }

    fun cancelRoutine(context: Context, routineId: String) {
        cancelAlarmOnly(context, routineId)
        RoutineConstraintQueue.cancelRoutineWork(context, routineId)
    }

    private fun cancelAlarmOnly(context: Context, routineId: String) {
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
