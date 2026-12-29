package us.snakepit.agynt.backup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.AgyntPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BackupSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_SCHEDULED_BACKUP) return
        val app = context.applicationContext as? AgyntApp ?: return
        val prefs = app.preferences
        if (!prefs.webdavAutoSyncEnabled.value || prefs.webdavServerUrl.value.isBlank()) {
            BackupSyncScheduler.cancel(context)
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val json = Json { ignoreUnknownKeys = true }
                val credRaw = app.sshKeyVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem
                val creds = credRaw?.let { runCatching { json.decodeFromString<WebDavCredentials>(it) }.getOrNull() }
                val passphrase = app.sshKeyVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem

                if (creds != null && !passphrase.isNullOrBlank()) {
                    val (encrypted, _) = app.workspaceBackupManager.createEncryptedBackupBytes(passphrase)
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val fileName = "agynt-backup-$stamp${WebDavClient.BACKUP_EXTENSION}"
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
                BackupSyncScheduler.syncSchedule(context, prefs)
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SCHEDULED_BACKUP = "us.snakepit.agynt.action.SCHEDULED_WEBDAV_BACKUP"
    }
}
