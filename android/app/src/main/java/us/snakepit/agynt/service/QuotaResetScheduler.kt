package us.snakepit.agynt.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaPolicyEngine

/**
 * Schedules a single AlarmManager wakeup at the earliest bucket resetTimeIso (or earliest
 * pending queued-prompt wakeup) to refresh quota snapshots, update home-screen widgets,
 * and drain deferred prompts/routines.
 *
 * Falls back gracefully to inexact alarms when Android exact-alarm permission is unavailable,
 * matching RoutineScheduler.
 */
object QuotaResetScheduler {
    private const val TAG = "QuotaResetScheduler"
    private const val REQUEST_CODE = 1_910_001
    internal val BACKOFF_DELAYS_MS: LongArray = longArrayOf(
        2L * 60_000L,
        5L * 60_000L,
        15L * 60_000L,
        30L * 60_000L,
    )

    internal fun backoffDelayMsForAttempt(attemptIndex: Int): Long {
        val idx = attemptIndex.coerceIn(0, BACKOFF_DELAYS_MS.lastIndex)
        return BACKOFF_DELAYS_MS[idx]
    }

    /**
     * Schedules a retry wakeup alarm using exponential backoff (2m -> 5m -> 15m -> 30m cap)
     * when a quota reset wakeup fails to refresh quota.
     */
    fun scheduleRetryBackoffAlarm(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val app = context.applicationContext as? AgyntApp
        val currentAttempts = app?.preferences?.quotaRefreshBackoffAttempts ?: 0
        val delayMs = backoffDelayMsForAttempt(currentAttempts)
        val triggerAtMs = nowMs + delayMs
        val scheduled = scheduleAlarmAt(context, triggerAtMs)
        if (scheduled) {
            app?.preferences?.setQuotaRefreshBackoffAttempts(currentAttempts + 1)
            app?.preferences?.setNextQuotaResetWakeupMs(triggerAtMs)
            return triggerAtMs
        }
        return null
    }

    fun syncFromStoredState(
        app: AgyntApp,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val raw = app.preferences.cachedQuotaJson.value
        val fetchedAt = app.preferences.cachedQuotaFetchedAt.value
        val snapshot = raw?.let { AgyQuotaParser.parse(it, fetchedAt) }
        return syncResetAlarm(app, snapshot, nowMs)
    }

    fun syncResetAlarm(
        context: Context,
        snapshot: AgyQuotaSnapshot?,
        nowMs: Long = System.currentTimeMillis(),
        explicitEarliestMs: Long? = null,
    ): Long? {
        val app = context.applicationContext as? AgyntApp
        val autoSyncEnabled = app?.preferences?.quotaAutoSyncEnabled?.value ?: true
        val earliestPendingPromptMs = app?.let {
            runCatching { it.queuedPromptStore.earliestPendingScheduledMs() }.getOrNull()
        }
        val earliestDeferredRoutineMs = app?.let {
            runCatching {
                it.routineStore.listDeferredRoutines()
                    .mapNotNull { rt -> rt.deferredUntilIso?.let { iso -> AgyQuotaParser.parseIsoMillisOrNull(iso) } }
                    .filter { ms -> ms > nowMs }
                    .minOrNull()
                    ?.plus(QuotaPolicyEngine.RESET_ALARM_BUFFER_MS)
            }.getOrNull()
        }

        val hasPendingWork = earliestPendingPromptMs != null || earliestDeferredRoutineMs != null
        if (!autoSyncEnabled && !hasPendingWork && explicitEarliestMs == null) {
            cancelResetAlarm(context)
            return null
        }

        val snapshotResetMs = QuotaPolicyEngine.earliestFutureResetEpochMs(snapshot, nowMs)
        val candidates = listOfNotNull(
            snapshotResetMs,
            explicitEarliestMs?.takeIf { it > nowMs },
            earliestPendingPromptMs?.let { maxOf(it, nowMs + 1_000L) },
            earliestDeferredRoutineMs,
        )
        val triggerAtMs = candidates.minOrNull()
        if (triggerAtMs == null) {
            cancelResetAlarm(context)
            return null
        }

        val scheduled = scheduleAlarmAt(context, triggerAtMs)
        if (scheduled) {
            app?.preferences?.setNextQuotaResetWakeupMs(triggerAtMs)
            return triggerAtMs
        }
        return null
    }

    internal fun scheduleAlarmAt(context: Context, triggerAtMs: Long): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val intent = Intent(context, QuotaResetReceiver::class.java).apply {
            action = QuotaResetReceiver.ACTION_QUOTA_RESET_WAKEUP
        }
        val pi = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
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
                Log.w(TAG, "Exact alarm denied for quota reset wakeup; using inexact alarm: ${se.message}")
            }
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                true
            }.getOrDefault(false)
        } catch (t: Throwable) {
            runCatching {
                Log.e(TAG, "Failed to schedule quota reset wakeup (${t::class.java.simpleName})", t)
            }
            false
        }
    }

    fun cancelResetAlarm(context: Context) {
        val app = context.applicationContext as? AgyntApp
        app?.preferences?.setNextQuotaResetWakeupMs(null)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val existing = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, QuotaResetReceiver::class.java).apply {
                action = QuotaResetReceiver.ACTION_QUOTA_RESET_WAKEUP
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existing != null) {
            alarmManager.cancel(existing)
            existing.cancel()
        }
    }
}
