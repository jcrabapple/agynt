package us.snakepit.agynt.backup

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.goAsyncOn
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

class BackupSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_SCHEDULED_BACKUP) return
        val app = context.applicationContext as? AgyntApp ?: return
        if (!app.preferences.webdavAutoSyncEnabled.value || !app.preferences.hasConfiguredCloudBackupEndpoint()) {
            BackupSyncScheduler.cancel(context)
            return
        }

        // Reschedule the next backup BEFORE attempting FGS start so one blocked alarm
        // or process kill never permanently breaks future scheduled backups.
        val armed = BackupSyncScheduler.syncSchedule(app, app.preferences)
        if (!armed) {
            runCatching {
                Log.w(TAG, "Failed to arm next scheduled WebDAV backup alarm before starting service.")
            }
        }

        val startError = BackupSyncService.start(context)
        if (startError != null) {
            val isFgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                startError is ForegroundServiceStartNotAllowedException
            val redactedDetail = SecretRedactor.redact(
                startError.message ?: startError::class.java.simpleName,
            ).take(200)
            runCatching {
                Log.e(
                    TAG,
                    "Scheduled WebDAV backup could not start foreground service " +
                        "(fgsBlocked=$isFgsBlocked): $redactedDetail",
                    startError,
                )
            }
            val title = if (isFgsBlocked) {
                "Scheduled backup blocked in background"
            } else {
                "Scheduled backup failed to start"
            }
            val body = if (isFgsBlocked) {
                "Android blocked the background backup service. Grant \"Alarms & reminders\" exact-alarm access or run a manual backup in Mind."
            } else {
                "Could not start scheduled WebDAV backup ($redactedDetail). The next backup remains scheduled."
            }
            goAsyncOn(app.appScope) {
                val itemId = "backup_err_${UUID.randomUUID().toString().take(8)}"
                app.routineStore.addInboxItem(
                    InboxItemRecord(
                        itemId = itemId,
                        source = SOURCE_BACKUP_SYNC,
                        title = title,
                        summaryMarkdown = body,
                        conversationId = null,
                        isRead = false,
                        createdAt = ConversationStore.nowIso(),
                    ),
                )
                AgyntNotifications.safeNotify(
                    context = app,
                    id = AgyntNotifications.NOTIF_ID_BACKUP_STATUS,
                    notification = AgyntNotifications.buildInboxNotification(
                        context = app,
                        title = title,
                        body = body,
                        conversationId = null,
                        itemId = itemId,
                        notificationId = AgyntNotifications.NOTIF_ID_BACKUP_STATUS,
                    ),
                )
                AgyntWidgets.refreshAll(app)
                app.onInboxChanged?.invoke()
            }
        }
    }

    companion object {
        private const val TAG = "BackupSyncReceiver"
        const val ACTION_SCHEDULED_BACKUP = "us.snakepit.agynt.action.SCHEDULED_WEBDAV_BACKUP"
        const val SOURCE_BACKUP_SYNC = "backup_sync"
    }
}
