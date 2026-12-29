package us.snakepit.agynt.backup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.data.AgyntPreferences

object BackupSyncScheduler {
    private const val REQUEST_CODE = 1_950_001

    fun syncSchedule(
        context: Context,
        preferences: AgyntPreferences,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val enabled = preferences.webdavAutoSyncEnabled.value &&
            preferences.webdavServerUrl.value.isNotBlank()
        if (!enabled) {
            cancel(context)
            return false
        }
        val intervalHours = preferences.webdavSyncIntervalHours.value.coerceAtLeast(1)
        val triggerAtMs = nowMs + intervalHours * 3_600_000L
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val pi = pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return runCatching {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            true
        }.getOrDefault(false)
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
