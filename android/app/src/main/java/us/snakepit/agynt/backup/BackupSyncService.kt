package us.snakepit.agynt.backup

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.service.AgyntNotifications
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Short-lived dataSync foreground service that encrypts and uploads scheduled
 * WebDAV backups off the BroadcastReceiver timeout budget.
 */
class BackupSyncService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = "Agynt Backup",
            subtitle = "Uploading encrypted workspace backup...",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AgyntNotifications.NOTIF_ID_ROUTINE + 1,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(AgyntNotifications.NOTIF_ID_ROUTINE + 1, notif)
        }

        serviceScope.launch {
            val app = applicationContext as? AgyntApp
            try {
                if (app == null) return@launch
                val prefs = app.preferences
                if (!prefs.webdavAutoSyncEnabled.value || prefs.webdavServerUrl.value.isBlank()) {
                    BackupSyncScheduler.cancel(app)
                    return@launch
                }
                val json = Json { ignoreUnknownKeys = true }
                val credRaw = app.sshKeyVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem
                val creds = credRaw?.let { runCatching { json.decodeFromString<WebDavCredentials>(it) }.getOrNull() }
                val passphrase = app.sshKeyVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem
                if (creds != null && !passphrase.isNullOrBlank()) {
                    val (encrypted, _) = app.workspaceBackupManager.createEncryptedBackupBytes(passphrase)
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val nonce = UUID.randomUUID().toString().take(6)
                    val fileName = "agynt-backup-$stamp-$nonce${WebDavClient.BACKUP_EXTENSION}"
                    app.webDavClient.uploadBackup(
                        serverUrl = prefs.webdavServerUrl.value,
                        remotePath = prefs.webdavRemotePath.value,
                        fileName = fileName,
                        data = encrypted,
                        username = creds.username,
                        password = creds.password,
                    )
                    prefs.markBackupSynced(System.currentTimeMillis())
                    app.onBackupSyncFinished?.invoke()
                }
            } catch (_: Throwable) {
                // Silent failure for background alarm; user can trigger manual sync in Mind screen.
            } finally {
                if (app != null) {
                    BackupSyncScheduler.syncSchedule(app, app.preferences)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, BackupSyncService::class.java),
                )
            }
        }
    }
}
