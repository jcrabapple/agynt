package us.snakepit.agynt.backup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.service.ReminderScheduler

object BackupSyncScheduler {
    private const val TAG = "BackupSyncScheduler"
    private const val REQUEST_CODE = 1_950_001
    const val DEFAULT_RETRY_BACKOFF_MS = 15 * 60_000L

    fun syncSchedule(
        context: Context,
        preferences: AgyntPreferences,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val enabled = preferences.webdavAutoSyncEnabled.value &&
            preferences.hasConfiguredCloudBackupEndpoint()
        if (!enabled) {
            cancel(context)
            return false
        }
        val intervalHours = preferences.webdavSyncIntervalHours.value.coerceAtLeast(1)
        val triggerAtMs = nowMs + intervalHours * 3_600_000L
        return scheduleAt(context, triggerAtMs)
    }

    fun scheduleRetry(
        context: Context,
        preferences: AgyntPreferences,
        delayMs: Long = DEFAULT_RETRY_BACKOFF_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val enabled = preferences.webdavAutoSyncEnabled.value &&
            preferences.hasConfiguredCloudBackupEndpoint()
        if (!enabled) {
            cancel(context)
            return false
        }
        val triggerAtMs = nowMs + delayMs.coerceAtLeast(60_000L)
        return scheduleAt(context, triggerAtMs)
    }

    private fun scheduleAt(context: Context, triggerAtMs: Long): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val pi = pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return try {
            if (ReminderScheduler.canScheduleExactAlarms(context)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
            true
        } catch (se: SecurityException) {
            runCatching {
                Log.w(TAG, "Exact alarm denied for backup sync; falling back to inexact alarm: ${se.message}")
            }
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                true
            }.getOrDefault(false)
        } catch (t: Throwable) {
            runCatching {
                Log.e(TAG, "Failed to schedule WebDAV backup alarm (${t::class.java.simpleName})", t)
            }
            false
        }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val existing = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, BackupSyncReceiver::class.java).apply {
                action = BackupSyncReceiver.ACTION_SCHEDULED_BACKUP
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existing != null) {
            alarmManager.cancel(existing)
            existing.cancel()
        }
    }

    private fun pendingIntent(context: Context, flags: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, BackupSyncReceiver::class.java).apply {
                action = BackupSyncReceiver.ACTION_SCHEDULED_BACKUP
            },
            flags,
        )
}
