package us.snakepit.agynt.backup

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.widget.AgyntWidgets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Short-lived dataSync foreground service that encrypts and uploads scheduled
 * WebDAV backups off the BroadcastReceiver timeout budget.
 */
class BackupSyncService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val activeStartIds = LinkedHashSet<Int>()
    private val activeJobs = LinkedHashMap<Int, Job>()
    private var latestStartId: Int = 0
    private val timedOut = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        timedOut.set(false)
        synchronized(stateLock) {
            latestStartId = startId
            activeStartIds.add(startId)
        }

        val notif = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = "Agynt Backup",
            subtitle = "Uploading encrypted workspace backup...",
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                AgyntNotifications.NOTIF_ID_BACKUP,
                notif,
                fgsType,
            )
        } catch (t: Throwable) {
            runCatching {
                Log.e(TAG, "BackupSyncService startForeground failed (${t::class.java.simpleName})", t)
            }
            (applicationContext as? AgyntApp)?.let { app ->
                BackupSyncScheduler.syncSchedule(app, app.preferences)
            }
            finishRun(startId)
            return START_NOT_STICKY
        }

        val job = serviceScope.launch {
            val app = applicationContext as? AgyntApp
            try {
                if (app == null) return@launch
                val prefs = app.preferences
                if (!prefs.webdavAutoSyncEnabled.value || !prefs.hasConfiguredCloudBackupEndpoint()) {
                    BackupSyncScheduler.cancel(app)
                    return@launch
                }
                // Ensure the next backup alarm is armed BEFORE starting upload work.
                BackupSyncScheduler.syncSchedule(app, prefs)

                val isOnline = isNetworkOnlineOverride?.invoke() ?: app.networkMonitor.isOnlineNow()
                if (!isOnline) {
                    prefs.setPendingDeferredBackup(true)
                    runCatching {
                        Log.i(TAG, "No validated network available; deferring scheduled cloud backup until online.")
                    }
                    return@launch
                }

                val json = SharedClients.json
                val vault = vaultOverride ?: app.sshKeyVault
                val provider: CloudBackupProvider? = when (prefs.backupProvider.value) {
                    CloudBackupProviderType.WEBDAV -> {
                        val credRaw = vault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem
                        val creds = credRaw?.let { runCatching { json.decodeFromString<WebDavCredentials>(it) }.getOrNull() }
                        creds?.let {
                            WebDavBackupProvider(
                                client = app.webDavClient,
                                config = CloudBackupConfig.WebDav(
                                    serverUrl = prefs.webdavServerUrl.value,
                                    remotePath = prefs.webdavRemotePath.value,
                                    username = it.username,
                                    password = it.password,
                                ),
                            )
                        }
                    }
                    CloudBackupProviderType.S3 -> {
                        val credRaw = vault.loadKey(AgyntPreferences.S3_VAULT_KEY_REF)?.privateKeyPem
                        val creds = credRaw?.let { runCatching { json.decodeFromString<S3Credentials>(it) }.getOrNull() }
                        creds?.let {
                            S3BackupProvider(
                                client = app.s3BackupClient,
                                config = CloudBackupConfig.S3(
                                    endpointUrl = prefs.s3EndpointUrl.value,
                                    bucket = prefs.s3Bucket.value,
                                    region = prefs.s3Region.value,
                                    prefix = prefs.s3Prefix.value,
                                    accessKeyId = it.accessKeyId,
                                    secretAccessKey = it.secretAccessKey,
                                ),
                            )
                        }
                    }
                }
                val passphrase = vault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem
                if (provider != null && !passphrase.isNullOrBlank()) {
                    val (encrypted, _) = app.workspaceBackupManager.createEncryptedBackupBytes(passphrase)
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val nonce = UUID.randomUUID().toString().take(6)
                    val fileName = "agynt-backup-$stamp-$nonce${WebDavClient.BACKUP_EXTENSION}"
                    provider.uploadBackup(fileName = fileName, data = encrypted)
                    prefs.markBackupSynced(System.currentTimeMillis())
                    app.onBackupSyncFinished?.invoke()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val redacted = SecretRedactor.redact(t.message ?: t::class.java.simpleName).take(240)
                val providerLabel = app?.preferences?.backupProvider?.value?.label ?: "Cloud"
                runCatching {
                    Log.w(TAG, "Scheduled $providerLabel backup failed (${t::class.java.simpleName}): $redacted")
                }
                if (app != null) {
                    val title = "Scheduled backup failed"
                    val body = "$providerLabel backup error: $redacted"
                    runCatching {
                        val itemId = "backup_fail_${UUID.randomUUID().toString().take(8)}"
                        app.routineStore.addInboxItem(
                            InboxItemRecord(
                                itemId = itemId,
                                source = BackupSyncReceiver.SOURCE_BACKUP_SYNC,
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
            } finally {
                finishRun(startId)
            }
        }
        synchronized(stateLock) {
            if (activeStartIds.contains(startId)) {
                activeJobs[startId] = job
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId, fgsType = null)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId, fgsType = fgsType)
    }

    private fun handleTimeout(startId: Int, fgsType: Int?) {
        if (!timedOut.compareAndSet(false, true)) {
            stopSelf(startId)
            return
        }
        runCatching {
            Log.w(TAG, "BackupSyncService onTimeout startId=$startId fgsType=$fgsType")
        }
        val jobsToCancel: List<Job>
        val lastId: Int
        synchronized(stateLock) {
            jobsToCancel = activeJobs.values.toList()
            activeJobs.clear()
            activeStartIds.clear()
            lastId = latestStartId
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        jobsToCancel.forEach { it.cancel(CancellationException("FGS dataSync timeout")) }

        (applicationContext as? AgyntApp)?.let { app ->
            if (app.preferences.webdavAutoSyncEnabled.value && app.preferences.hasConfiguredCloudBackupEndpoint()) {
                BackupSyncScheduler.syncSchedule(app, app.preferences)
            }
        }
        AgyntNotifications.safeNotify(
            context = this,
            id = AgyntNotifications.NOTIF_ID_BACKUP_STATUS,
            notification = AgyntNotifications.buildInboxNotification(
                context = this,
                title = "Scheduled backup timed out",
                body = "Background backup hit the system time limit. Next backup remains scheduled.",
                conversationId = null,
            ),
        )
        stopSelf(startId)
        if (lastId > startId) {
            stopSelf()
        }
    }

    private fun finishRun(startId: Int) {
        synchronized(stateLock) {
            activeStartIds.remove(startId)
            activeJobs.remove(startId)
            if (activeStartIds.isEmpty() && !timedOut.get()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            }
        }
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            activeJobs.clear()
            activeStartIds.clear()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BackupSyncService"

        @Volatile
        internal var vaultOverride: SshKeyVault? = null

        @Volatile
        internal var isNetworkOnlineOverride: (() -> Boolean)? = null

        internal var serviceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun start(context: Context): Throwable? {
            return try {
                serviceStarter(context, Intent(context, BackupSyncService::class.java))
                null
            } catch (t: Throwable) {
                runCatching {
                    Log.w(TAG, "Failed to start BackupSyncService (${t::class.java.simpleName})", t)
                }
                t
            }
        }
    }
}
