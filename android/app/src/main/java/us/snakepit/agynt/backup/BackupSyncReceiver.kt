package us.snakepit.agynt.backup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.AgyntApp

class BackupSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_SCHEDULED_BACKUP) return
        val app = context.applicationContext as? AgyntApp ?: return
        if (!app.preferences.webdavAutoSyncEnabled.value || app.preferences.webdavServerUrl.value.isBlank()) {
            BackupSyncScheduler.cancel(context)
            return
        }
        BackupSyncService.start(context)
    }

    companion object {
        const val ACTION_SCHEDULED_BACKUP = "us.snakepit.agynt.action.SCHEDULED_WEBDAV_BACKUP"
    }
}
