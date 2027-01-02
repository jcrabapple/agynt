package us.snakepit.agynt.ui.controllers

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import us.snakepit.agynt.backup.BackupSecurityDiff
import us.snakepit.agynt.backup.CloudBackupConfig
import us.snakepit.agynt.backup.CloudBackupProvider
import us.snakepit.agynt.backup.CloudBackupProviderType
import us.snakepit.agynt.backup.ExternalAppImporter
import us.snakepit.agynt.backup.ExternalImportSelection
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.backup.RestoreWithSecurityReport
import us.snakepit.agynt.backup.S3BackupClient
import us.snakepit.agynt.backup.S3BackupProvider
import us.snakepit.agynt.backup.S3Credentials
import us.snakepit.agynt.backup.WebDavBackupProvider
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WebDavCredentials
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.backup.WrongPassphraseException
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.BackupPreferences
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.ExternalImportUiState
import us.snakepit.agynt.ui.RestoreSecurityReview
import us.snakepit.agynt.ui.WebDavConnectionStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Coordinates encrypted workspace backups, WebDAV sync/config/testing,
 * local rollback snapshots, and exclusive restore locking.
 */
class BackupSyncCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val preferences: BackupPreferences,
    sshKeyVault: SshKeyVault? = null,
    backupManager: WorkspaceBackupManager? = null,
    private val webDavClient: WebDavClient,
    private val s3BackupClient: S3BackupClient = S3BackupClient(),
    private val workspaceManager: AssistantWorkspaceManager,
    private val conversationStore: ConversationStore,
    private val personaStore: PersonaStore,
    private val attachmentStagingManager: AttachmentStagingManager,
    private val queryUriDisplayName: (Uri) -> String?,
    private val syncBackupSchedule: () -> Unit,
    private val prepareForWorkspaceRestore: suspend () -> Unit,
    private val onWorkspaceRestored: suspend () -> Int,
    private val emitNotice: (NoticeScope, String, NoticeSeverity?) -> Unit,
    private val sshKeyVaultProvider: () -> SshKeyVault = {
        requireNotNull(sshKeyVault) { "sshKeyVault or sshKeyVaultProvider must be provided" }
    },
    private val backupManagerProvider: () -> WorkspaceBackupManager = {
        requireNotNull(backupManager) { "backupManager or backupManagerProvider must be provided" }
    },
    private val mcpServerStore: McpServerStore? = null,
    private val mcpSecretVaultProvider: () -> McpSecretVault? = { null },
) {
    private val sshKeyVault: SshKeyVault
        get() = sshKeyVaultProvider()

    private val backupManager: WorkspaceBackupManager
        get() = backupManagerProvider()
    private val backupJson = SharedClients.json

    @Volatile
    var isRestoringWorkspace: Boolean = false
        private set

    private val _backupUiState = MutableStateFlow(BackupUiState())
    val backupUiState: StateFlow<BackupUiState> = _backupUiState.asStateFlow()

    private val _externalImportState = MutableStateFlow(ExternalImportUiState())
    val externalImportState: StateFlow<ExternalImportUiState> = _externalImportState.asStateFlow()

    private val _backupSoulRestoreCount = MutableStateFlow(0)
    val backupSoulRestoreCount: StateFlow<Int> = _backupSoulRestoreCount.asStateFlow()

    fun incrementSoulRestoreCount() {
        _backupSoulRestoreCount.value += 1
    }

    fun resetSoulRestoreCount() {
        _backupSoulRestoreCount.value = 0
    }

    fun sameWebDavOrigin(a: String, b: String): Boolean {
        val urlA = a.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
        val urlB = b.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
        return urlA.scheme.equals(urlB.scheme, ignoreCase = true) &&
            urlA.host.equals(urlB.host, ignoreCase = true) &&
            urlA.port == urlB.port
    }

    fun saveWebDavConfig(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) {
        scope.launch(ioDispatcher) {
            runCatching {
                if (serverUrl.isBlank()) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                    preferences.clearWebDavConfig()
                    if (backupPassphrase != null) {
                        if (backupPassphrase.isBlank()) {
                            sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                        } else {
                            sshKeyVault.storeKey(
                                keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                                privateKeyPem = backupPassphrase,
                            )
                        }
                    }
                    syncBackupSchedule()
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.UNCONFIGURED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                    refreshBackupState()
                    _backupUiState.update {
                        it.copy(
                            configSaveSequence = it.configSaveSequence + 1L,
                            configSaveError = null,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, "Disconnected WebDAV and forgot saved credentials.", NoticeSeverity.SUCCESS)
                    return@runCatching
                }

                val cleanUrl = WebDavClient.normalizeBaseUrl(serverUrl)
                val existingPassphrase = loadSavedBackupPassphrase()
                val forgetPassphrase = backupPassphrase != null && backupPassphrase.isBlank()
                val effectivePassphrase = when {
                    backupPassphrase == null -> existingPassphrase
                    backupPassphrase.isBlank() -> null
                    else -> backupPassphrase
                }
                if (autoSyncEnabled && effectivePassphrase.isNullOrBlank()) {
                    throw IllegalArgumentException("Enter a backup passphrase to enable scheduled sync.")
                }

                val sameOrigin = sameWebDavOrigin(cleanUrl, preferences.webdavServerUrl.value)
                val existingCreds = if (sameOrigin) loadWebDavCredentials() else null
                val forgetPassword = password != null && password.isBlank()
                val effectivePassword = when {
                    password == null -> existingCreds?.password.orEmpty()
                    password.isBlank() -> ""
                    else -> password
                }
                val effectiveAutoSync = if (forgetPassword || forgetPassphrase || effectivePassword.isBlank()) {
                    false
                } else {
                    autoSyncEnabled
                }

                preferences.setWebDavConfig(
                    serverUrl = cleanUrl,
                    remotePath = remotePath,
                    autoSyncEnabled = effectiveAutoSync,
                    syncIntervalHours = syncIntervalHours,
                )

                if (forgetPassword) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                } else if (username.isNotBlank() && effectivePassword.isNotBlank()) {
                    val encoded = backupJson.encodeToString(
                        WebDavCredentials(username = username.trim(), password = effectivePassword),
                    )
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.WEBDAV_VAULT_KEY_REF,
                        privateKeyPem = encoded,
                    )
                } else if (!sameOrigin) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                }

                if (forgetPassphrase) {
                    sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                } else if (!backupPassphrase.isNullOrBlank()) {
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                        privateKeyPem = backupPassphrase,
                    )
                }

                syncBackupSchedule()
                if (!sameOrigin || forgetPassword || password != null) {
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.CONFIGURED_UNTESTED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                }
                refreshBackupState()
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = null,
                    )
                }
                val msg = when {
                    forgetPassphrase -> "Forgot saved backup passphrase."
                    forgetPassword -> "Forgot saved WebDAV password."
                    else -> "WebDAV backup settings saved."
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                val msg = SecretRedactor.redact(err.message ?: "Could not save WebDAV settings.")
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun testWebDavConnection(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
    ) {
        scope.launch(ioDispatcher) {
            _backupUiState.update {
                it.copy(
                    busy = true,
                    busyLabel = "Testing WebDAV...",
                    webdavConnectionStatus = WebDavConnectionStatus.CHECKING,
                    webdavConnectionMessage = null,
                )
            }
            try {
                val sameOrigin = sameWebDavOrigin(serverUrl, preferences.webdavServerUrl.value)
                val effectivePassword = password?.takeIf { it.isNotBlank() }
                    ?: (if (sameOrigin) loadWebDavCredentials()?.password else null)
                    ?: throw IllegalStateException("Enter your WebDAV password to test connection.")
                val res = webDavClient.testConnection(
                    serverUrl = serverUrl,
                    remotePath = remotePath,
                    username = username,
                    password = effectivePassword,
                )
                res.onSuccess {
                    val now = System.currentTimeMillis()
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.VERIFIED,
                            webdavConnectionMessage = "WebDAV connection succeeded.",
                            webdavLastVerifiedAtMs = now,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, "WebDAV connection succeeded.", NoticeSeverity.SUCCESS)
                }.onFailure { err ->
                    val msg = SecretRedactor.redact(err.message ?: "WebDAV connection failed.")
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                            webdavConnectionMessage = msg,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
                }
            } catch (t: Throwable) {
                val msg = SecretRedactor.redact(t.message ?: "WebDAV connection failed.")
                _backupUiState.update {
                    it.copy(
                        webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                        webdavConnectionMessage = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            } finally {
                _backupUiState.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    fun saveS3Config(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) {
        scope.launch(ioDispatcher) {
            runCatching {
                if (endpointUrl.isBlank()) {
                    sshKeyVault.deleteKey(AgyntPreferences.S3_VAULT_KEY_REF)
                    preferences.clearS3Config()
                    if (backupPassphrase != null) {
                        if (backupPassphrase.isBlank()) {
                            sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                        } else {
                            sshKeyVault.storeKey(
                                keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                                privateKeyPem = backupPassphrase,
                            )
                        }
                    }
                    syncBackupSchedule()
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.UNCONFIGURED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                    refreshBackupState()
                    _backupUiState.update {
                        it.copy(
                            configSaveSequence = it.configSaveSequence + 1L,
                            configSaveError = null,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, "Disconnected S3 storage and forgot saved credentials.", NoticeSeverity.SUCCESS)
                    return@runCatching
                }

                val cleanUrl = S3BackupClient.normalizeEndpointUrl(endpointUrl)
                val cleanBucket = S3BackupClient.validateBucketName(bucket)
                val cleanRegion = S3BackupClient.normalizeRegion(region)
                val existingPassphrase = loadSavedBackupPassphrase()
                val forgetPassphrase = backupPassphrase != null && backupPassphrase.isBlank()
                val effectivePassphrase = when {
                    backupPassphrase == null -> existingPassphrase
                    backupPassphrase.isBlank() -> null
                    else -> backupPassphrase
                }
                if (autoSyncEnabled && effectivePassphrase.isNullOrBlank()) {
                    throw IllegalArgumentException("Enter a backup passphrase to enable scheduled sync.")
                }

                val sameTarget = sameWebDavOrigin(cleanUrl, preferences.s3EndpointUrl.value) &&
                    cleanBucket == preferences.s3Bucket.value.trim()
                val existingCreds = if (sameTarget) loadS3Credentials() else null
                val forgetKeys = secretAccessKey != null && secretAccessKey.isBlank()
                val effectiveAccessKey = when {
                    forgetKeys -> ""
                    accessKeyId == null -> existingCreds?.accessKeyId.orEmpty()
                    accessKeyId.isBlank() -> existingCreds?.accessKeyId.orEmpty()
                    else -> accessKeyId.trim()
                }
                val effectiveSecretKey = when {
                    forgetKeys -> ""
                    secretAccessKey == null -> existingCreds?.secretAccessKey.orEmpty()
                    else -> secretAccessKey.trim()
                }
                val effectiveAutoSync = if (forgetKeys || forgetPassphrase || effectiveAccessKey.isBlank() || effectiveSecretKey.isBlank()) {
                    false
                } else {
                    autoSyncEnabled
                }

                preferences.setS3Config(
                    endpointUrl = cleanUrl,
                    bucket = cleanBucket,
                    region = cleanRegion,
                    prefix = prefix,
                    autoSyncEnabled = effectiveAutoSync,
                    syncIntervalHours = syncIntervalHours,
                )

                if (forgetKeys) {
                    sshKeyVault.deleteKey(AgyntPreferences.S3_VAULT_KEY_REF)
                } else if (effectiveAccessKey.isNotBlank() && effectiveSecretKey.isNotBlank()) {
                    val encoded = backupJson.encodeToString(
                        S3Credentials(accessKeyId = effectiveAccessKey, secretAccessKey = effectiveSecretKey),
                    )
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.S3_VAULT_KEY_REF,
                        privateKeyPem = encoded,
                    )
                } else if (!sameTarget) {
                    sshKeyVault.deleteKey(AgyntPreferences.S3_VAULT_KEY_REF)
                }

                if (forgetPassphrase) {
                    sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                } else if (!backupPassphrase.isNullOrBlank()) {
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                        privateKeyPem = backupPassphrase,
                    )
                }

                syncBackupSchedule()
                if (!sameTarget || forgetKeys || secretAccessKey != null || accessKeyId != null) {
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.CONFIGURED_UNTESTED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                }
                refreshBackupState()
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = null,
                    )
                }
                val msg = when {
                    forgetPassphrase -> "Forgot saved backup passphrase."
                    forgetKeys -> "Forgot saved S3 credentials."
                    else -> "S3 backup settings saved."
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                val msg = SecretRedactor.redact(err.message ?: "Could not save S3 settings.")
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun testS3Connection(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
    ) {
        scope.launch(ioDispatcher) {
            _backupUiState.update {
                it.copy(
                    busy = true,
                    busyLabel = "Testing S3...",
                    webdavConnectionStatus = WebDavConnectionStatus.CHECKING,
                    webdavConnectionMessage = null,
                )
            }
            try {
                val sameTarget = sameWebDavOrigin(endpointUrl, preferences.s3EndpointUrl.value) &&
                    bucket.trim() == preferences.s3Bucket.value.trim()
                val saved = if (sameTarget) loadS3Credentials() else null
                val effectiveAccessKey = accessKeyId?.trim()?.takeIf { it.isNotBlank() }
                    ?: saved?.accessKeyId
                    ?: throw IllegalStateException("Enter your S3 Access Key ID to test connection.")
                val effectiveSecretKey = secretAccessKey?.trim()?.takeIf { it.isNotBlank() }
                    ?: saved?.secretAccessKey
                    ?: throw IllegalStateException("Enter your S3 Secret Access Key to test connection.")
                val res = s3BackupClient.testConnection(
                    endpointUrl = endpointUrl,
                    bucket = bucket,
                    region = region,
                    prefix = prefix,
                    accessKeyId = effectiveAccessKey,
                    secretAccessKey = effectiveSecretKey,
                )
                res.onSuccess {
                    val now = System.currentTimeMillis()
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.VERIFIED,
                            webdavConnectionMessage = "S3 connection succeeded.",
                            webdavLastVerifiedAtMs = now,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, "S3 connection succeeded.", NoticeSeverity.SUCCESS)
                }.onFailure { err ->
                    val msg = SecretRedactor.redact(err.message ?: "S3 connection failed.")
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                            webdavConnectionMessage = msg,
                        )
                    }
                    emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
                }
            } catch (t: Throwable) {
                val msg = SecretRedactor.redact(t.message ?: "S3 connection failed.")
                _backupUiState.update {
                    it.copy(
                        webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                        webdavConnectionMessage = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            } finally {
                _backupUiState.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    private fun buildProviderForConfig(config: CloudBackupConfig): CloudBackupProvider = when (config) {
        is CloudBackupConfig.WebDav -> WebDavBackupProvider(webDavClient, config)
        is CloudBackupConfig.S3 -> S3BackupProvider(s3BackupClient, config)
    }

    private fun buildActiveProvider(): CloudBackupProvider = when (preferences.backupProvider.value) {
        CloudBackupProviderType.WEBDAV -> {
            val serverUrl = preferences.webdavServerUrl.value
            val remotePath = preferences.webdavRemotePath.value
            val creds = loadWebDavCredentials()
                ?: throw IllegalStateException("Configure WebDAV server credentials first.")
            WebDavBackupProvider(
                client = webDavClient,
                config = CloudBackupConfig.WebDav(
                    serverUrl = serverUrl,
                    remotePath = remotePath,
                    username = creds.username,
                    password = creds.password,
                ),
            )
        }
        CloudBackupProviderType.S3 -> {
            val endpointUrl = preferences.s3EndpointUrl.value
            val bucket = preferences.s3Bucket.value
            val creds = loadS3Credentials()
                ?: throw IllegalStateException("Configure S3 storage credentials first.")
            S3BackupProvider(
                client = s3BackupClient,
                config = CloudBackupConfig.S3(
                    endpointUrl = endpointUrl,
                    bucket = bucket,
                    region = preferences.s3Region.value,
                    prefix = preferences.s3Prefix.value,
                    accessKeyId = creds.accessKeyId,
                    secretAccessKey = creds.secretAccessKey,
                ),
            )
        }
    }

    fun backupNowToWebDav(passphraseOverride: String? = null) {
        if (_backupUiState.value.busy) return
        scope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(busy = true, busyLabel = "Encrypting & uploading...")
            try {
                val provider = buildActiveProvider()
                val passphrase = passphraseOverride?.takeIf { it.isNotBlank() }
                    ?: loadSavedBackupPassphrase()
                    ?: throw IllegalStateException("Enter a backup passphrase.")

                val (encrypted, stats) = backupManager.createEncryptedBackupBytes(passphrase)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val nonce = UUID.randomUUID().toString().replace("-", "").take(6)
                val fileName = "agynt-backup-$stamp-$nonce${WebDavClient.BACKUP_EXTENSION}"
                provider.uploadBackup(fileName = fileName, data = encrypted)
                preferences.markBackupSynced(System.currentTimeMillis())
                refreshBackupState()
                emitNotice(
                    NoticeScope.BACKUP,
                    "Encrypted backup uploaded ($fileName · ${stats.conversationCount} chats, ${stats.memoryFileCount} memory files).",
                    NoticeSeverity.SUCCESS,
                )
            } catch (t: Throwable) {
                emitNotice(
                    NoticeScope.BACKUP,
                    SecretRedactor.redact(t.message ?: "Cloud backup failed."),
                    NoticeSeverity.ERROR,
                )
            } finally {
                _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
            }
        }
    }

    fun refreshRemoteBackups() {
        scope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(
                remoteBackupsLoading = true,
                remoteBackupsError = null,
            )
            runCatching {
                buildActiveProvider().listBackups()
            }.onSuccess { list ->
                _backupUiState.value = _backupUiState.value.copy(
                    remoteBackups = list,
                    remoteBackupsLoading = false,
                    remoteBackupsError = null,
                )
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    remoteBackupsLoading = false,
                    remoteBackupsError = SecretRedactor.redact(err.message ?: "Could not list remote backups."),
                )
            }
        }
    }

    fun listRemoteBackupsForConfig(config: CloudBackupConfig) {
        scope.launch(ioDispatcher) {
            _backupUiState.update {
                it.copy(
                    remoteBackupsLoading = true,
                    remoteBackupsError = null,
                )
            }
            runCatching {
                buildProviderForConfig(config).listBackups()
            }.onSuccess { list ->
                _backupUiState.update {
                    it.copy(
                        remoteBackups = list,
                        remoteBackupsLoading = false,
                        remoteBackupsError = null,
                    )
                }
            }.onFailure { err ->
                _backupUiState.update {
                    it.copy(
                        remoteBackups = emptyList(),
                        remoteBackupsLoading = false,
                        remoteBackupsError = SecretRedactor.redact(err.message ?: "Could not list remote backups."),
                    )
                }
            }
        }
    }

    fun restoreFromWebDav(
        entry: RemoteBackupEntry,
        passphrase: String,
        mode: RestoreMode,
    ) {
        if (_backupUiState.value.busy) return
        scope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                busy = true,
                busyLabel = "Checking ${entry.name}...",
                pendingSecurityReview = null,
                lastSkippedSecurityNotice = null,
            )
            try {
                val (bytes, effectivePass, diff) = withContext(ioDispatcher) {
                    val provider = buildActiveProvider()
                    val pass = passphrase.ifBlank { loadSavedBackupPassphrase().orEmpty() }
                    val downloaded = provider.downloadBackup(fileName = entry.name)
                    val inspected = backupManager.inspectBackupSecurityDiff(downloaded, pass)
                    Triple(downloaded, pass, inspected)
                }
                handleInspectedRestore(
                    bytes = bytes,
                    passphrase = effectivePass,
                    mode = mode,
                    sourceLabel = entry.name,
                    diff = diff,
                )
            } catch (e: WrongPassphraseException) {
                val msg = e.message ?: "Incorrect backup passphrase."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            } catch (t: Throwable) {
                val msg = SecretRedactor.redact(t.message ?: "Restore failed.")
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun restoreFromRemoteConfig(
        config: CloudBackupConfig,
        entry: RemoteBackupEntry,
        passphrase: String,
        mode: RestoreMode,
    ) {
        if (_backupUiState.value.busy) return
        scope.launch {
            _backupUiState.update {
                it.copy(
                    busy = true,
                    busyLabel = "Checking ${entry.name}...",
                    pendingSecurityReview = null,
                    lastSkippedSecurityNotice = null,
                )
            }
            try {
                val (bytes, diff) = withContext(ioDispatcher) {
                    val provider = buildProviderForConfig(config)
                    val downloaded = provider.downloadBackup(fileName = entry.name)
                    val inspected = backupManager.inspectBackupSecurityDiff(downloaded, passphrase)
                    downloaded to inspected
                }
                handleInspectedRestore(
                    bytes = bytes,
                    passphrase = passphrase,
                    mode = mode,
                    sourceLabel = entry.name,
                    diff = diff,
                )
            } catch (e: WrongPassphraseException) {
                val msg = e.message ?: "Incorrect backup passphrase."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            } catch (t: Throwable) {
                val msg = SecretRedactor.redact(t.message ?: "Restore failed.")
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun exportEncryptedBackup(uri: Uri, passphrase: String) {
        if (_backupUiState.value.busy) return
        scope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(busy = true, busyLabel = "Encrypting archive...")
            try {
                val stats = app.contentResolver.openOutputStream(uri)?.use { out ->
                    backupManager.exportEncryptedBackup(out, passphrase)
                } ?: throw IllegalStateException("Could not open export destination.")
                emitNotice(
                    NoticeScope.BACKUP,
                    "Exported encrypted backup (${stats.conversationCount} chats, ${stats.memoryFileCount} memory files).",
                    NoticeSeverity.SUCCESS,
                )
            } catch (t: Throwable) {
                emitNotice(NoticeScope.BACKUP, t.message ?: "Encrypted export failed.", NoticeSeverity.ERROR)
            } finally {
                _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
            }
        }
    }

    fun restoreFromLocalUri(
        uri: Uri,
        passphrase: String?,
        mode: RestoreMode,
    ) {
        if (_backupUiState.value.busy) return
        scope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                busy = true,
                busyLabel = "Checking backup...",
                pendingSecurityReview = null,
                lastSkippedSecurityNotice = null,
            )
            try {
                val sourceName = queryUriDisplayName(uri) ?: "selected backup"
                val (bytes, diff) = withContext(ioDispatcher) {
                    val raw = app.contentResolver.openInputStream(uri)?.use { input ->
                        backupManager.readBoundedBackupBytes(input)
                    } ?: throw IllegalStateException("Could not open selected backup file.")
                    val inspected = backupManager.inspectBackupSecurityDiff(raw, passphrase)
                    raw to inspected
                }
                handleInspectedRestore(
                    bytes = bytes,
                    passphrase = passphrase,
                    mode = mode,
                    sourceLabel = sourceName,
                    diff = diff,
                )
            } catch (e: WrongPassphraseException) {
                val msg = e.message ?: "Incorrect backup passphrase."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            } catch (t: Throwable) {
                val msg = t.message ?: "Restore failed."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    suspend fun handleInspectedRestore(
        bytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
        sourceLabel: String,
        diff: BackupSecurityDiff,
    ) {
        if (diff.hasWidening) {
            _backupUiState.value = _backupUiState.value.copy(
                busy = false,
                busyLabel = null,
                pendingSecurityReview = RestoreSecurityReview(
                    sourceLabel = sourceLabel,
                    mode = mode,
                    addedAllowRules = diff.addedAllowRules,
                    addedToolGroups = diff.addedToolGroups,
                    addedMcpServers = diff.addedMcpServers,
                    changedEndpoints = diff.changedEndpoints,
                    onConfirmKeepLocal = {
                        if (!_backupUiState.value.busy) {
                            val label = "Restoring $sourceLabel..."
                            _backupUiState.update {
                                it.copy(
                                    busy = true,
                                    busyLabel = label,
                                    pendingSecurityReview = null,
                                )
                            }
                            scope.launch {
                                runWorkspaceRestoreLocked(label) {
                                    backupManager.restoreFromBytesWithReport(
                                        rawBytes = bytes,
                                        passphrase = passphrase,
                                        mode = mode,
                                        applySecurityWidening = false,
                                    )
                                }
                            }
                        }
                    },
                    onConfirmApplySecurity = {
                        if (!_backupUiState.value.busy) {
                            val label = "Restoring $sourceLabel..."
                            _backupUiState.update {
                                it.copy(
                                    busy = true,
                                    busyLabel = label,
                                    pendingSecurityReview = null,
                                )
                            }
                            scope.launch {
                                runWorkspaceRestoreLocked(label) {
                                    backupManager.restoreFromBytesWithReport(
                                        rawBytes = bytes,
                                        passphrase = passphrase,
                                        mode = mode,
                                        applySecurityWidening = true,
                                    )
                                }
                            }
                        }
                    },
                    onCancel = {
                        _backupUiState.value = _backupUiState.value.copy(pendingSecurityReview = null)
                        emitNotice(NoticeScope.BACKUP, "Backup restore cancelled.", NoticeSeverity.WARNING)
                    },
                ),
            )
            return
        }
        runWorkspaceRestoreLocked("Restoring $sourceLabel...") {
            backupManager.restoreFromBytesWithReport(
                rawBytes = bytes,
                passphrase = passphrase,
                mode = mode,
                applySecurityWidening = false,
            )
        }
    }

    fun rollbackToSnapshot(snapshotId: String) {
        if (_backupUiState.value.busy) return
        scope.launch {
            runWorkspaceRestoreLocked("Rolling back snapshot...") {
                RestoreWithSecurityReport(
                    result = backupManager.rollbackToSnapshot(snapshotId),
                    securityDiff = BackupSecurityDiff(),
                )
            }
        }
    }

    fun dismissRestoredSshNotice() {
        _backupUiState.value = _backupUiState.value.copy(hostsNeedingSshKeys = emptyList())
    }

    // ── Unified Import from Other Apps Wizard ───────────────────────────────

    fun openExternalImportWizard() {
        if (_externalImportState.value.analyzing || _externalImportState.value.importing) return
        _externalImportState.value = ExternalImportUiState(visible = true)
    }

    fun resetExternalImportToPicker() {
        if (_externalImportState.value.analyzing || _externalImportState.value.importing) return
        _externalImportState.value = ExternalImportUiState(visible = true)
    }

    fun dismissExternalImport() {
        if (_externalImportState.value.analyzing || _externalImportState.value.importing) return
        _externalImportState.value = ExternalImportUiState(visible = false)
    }

    fun inspectExternalImportUri(uri: Uri) {
        if (_externalImportState.value.analyzing || _externalImportState.value.importing) return
        _externalImportState.value = ExternalImportUiState(
            visible = true,
            analyzing = true,
            selectedUri = uri,
        )
        scope.launch {
            try {
                val fileName = queryUriDisplayName(uri) ?: "selected-export"
                val plan = withContext(ioDispatcher) {
                    val importer = createExternalAppImporter()
                    val rawBytes = app.contentResolver.openInputStream(uri)?.use { input ->
                        importer.readBoundedImportBytes(input)
                    } ?: throw IllegalStateException("Could not open selected file.")
                    importer.inspect(rawBytes, fileName)
                }
                _externalImportState.value = ExternalImportUiState(
                    visible = true,
                    analyzing = false,
                    selectedUri = uri,
                    plan = plan,
                )
            } catch (t: Throwable) {
                val msg = t.message ?: ExternalAppImporter.UNSUPPORTED_FORMAT_MESSAGE
                _externalImportState.value = ExternalImportUiState(
                    visible = true,
                    analyzing = false,
                    selectedUri = uri,
                    error = msg,
                )
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun commitExternalImport(selection: ExternalImportSelection) {
        val current = _externalImportState.value
        val plan = current.plan ?: return
        if (current.importing || current.analyzing) return
        _externalImportState.value = current.copy(importing = true, error = null)
        scope.launch {
            try {
                val result = withContext(ioDispatcher) {
                    val importer = createExternalAppImporter()
                    val commitResult = importer.commit(plan, selection)
                    if (commitResult.importedSoul) {
                        _backupSoulRestoreCount.value += 1
                    }
                    onWorkspaceRestored()
                    refreshBackupState()
                    commitResult
                }
                _externalImportState.value = ExternalImportUiState(
                    visible = true,
                    importing = false,
                    selectedUri = current.selectedUri,
                    plan = plan,
                    result = result,
                )
                val summaryMsg = buildString {
                    append("Imported from ${result.detectedSourceLabel}: ")
                    val parts = mutableListOf<String>()
                    if (result.importedConversations > 0) parts.add("${result.importedConversations} chats")
                    if (result.importedWorkspaceFiles > 0) parts.add("${result.importedWorkspaceFiles} memory files")
                    if (result.importedSkills > 0) parts.add("${result.importedSkills} skills")
                    if (result.importedMcpServers > 0) parts.add("${result.importedMcpServers} MCP servers")
                    append(if (parts.isEmpty()) "0 new items" else parts.joinToString(", "))
                    append(".")
                }
                emitNotice(NoticeScope.BACKUP, summaryMsg, NoticeSeverity.SUCCESS)
            } catch (t: Throwable) {
                val msg = t.message ?: "Import failed."
                _externalImportState.value = current.copy(
                    importing = false,
                    error = msg,
                )
                emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
            }
        }
    }

    private fun createExternalAppImporter(): ExternalAppImporter = ExternalAppImporter(
        conversationStore = conversationStore,
        workspaceManager = workspaceManager,
        personaStore = personaStore,
        mcpServerStore = mcpServerStore,
        mcpSecretVault = runCatching { mcpSecretVaultProvider() }.getOrNull(),
        backupManager = runCatching { backupManager }.getOrNull(),
    )

    suspend fun runWorkspaceRestoreLocked(
        busyLabel: String,
        action: () -> RestoreWithSecurityReport,
    ) {
        isRestoringWorkspace = true
        _backupUiState.value = _backupUiState.value.copy(
            busy = true,
            busyLabel = busyLabel,
            pendingSecurityReview = null,
        )
        try {
            prepareForWorkspaceRestore()

            val report = withContext(ioDispatcher) {
                val restoreReport = action()
                conversationStore.clearCaches()
                personaStore.invalidateSeedCache()
                restoreReport
            }
            val result = report.result
            val securityDiff = report.securityDiff

            val refreshedChatCount = withContext(ioDispatcher) {
                if (result.restoredSoul) {
                    if (result.isLegacyMemoryZip) {
                        val soulContent = runCatching { workspaceManager.readFile("SOUL.md") }.getOrNull()
                        if (soulContent != null) {
                            val agyntPersona = personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                                ?: BuiltinPersonas.defaults().first()
                            runCatching { workspaceManager.writePersonaAndSyncAgent(agyntPersona, soulContent) }
                        }
                    }
                    _backupSoulRestoreCount.value += 1
                }
                val count = onWorkspaceRestored()
                attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
                syncBackupSchedule()
                refreshBackupState()
                count
            }

            val skippedNotice = if (securityDiff.hasSkippedWidening) {
                buildString {
                    append("Kept local security settings (skipped ")
                    val parts = mutableListOf<String>()
                    if (securityDiff.skippedAllowRules.isNotEmpty()) {
                        parts.add("${securityDiff.skippedAllowRules.size} auto-allow rule(s)")
                    }
                    if (securityDiff.skippedToolGroups.isNotEmpty()) {
                        parts.add("${securityDiff.skippedToolGroups.size} tool group(s)")
                    }
                    if (securityDiff.skippedMcpServers.isNotEmpty()) {
                        parts.add("${securityDiff.skippedMcpServers.size} external MCP server(s)")
                    }
                    if (securityDiff.skippedEndpoints.isNotEmpty()) {
                        parts.add("${securityDiff.skippedEndpoints.size} sync/push endpoint change(s)")
                    }
                    append(parts.joinToString(", "))
                    append(").")
                }
            } else {
                null
            }

            _backupUiState.update {
                it.copy(
                    hostsNeedingSshKeys = result.hostsNeedingSshKeys,
                    lastSkippedSecurityNotice = skippedNotice,
                    restoreSequence = it.restoreSequence + 1L,
                    restoreError = null,
                )
            }
            val mcpNote = if (result.mcpServersNeedingCredentials.isNotEmpty()) {
                " Re-enter secrets for MCP server(s): ${result.mcpServersNeedingCredentials.joinToString(", ")}."
            } else {
                ""
            }
            val securityNote = skippedNotice?.let { " $it" }.orEmpty()
            val msg = when {
                result.isLegacyMemoryZip ->
                    "Imported ${result.restoredMemoryFiles} memory file(s) from legacy archive (pre-restore snapshot saved)."
                result.snapshotCreated == null ->
                    "Rolled back workspace to pre-restore snapshot.$mcpNote"
                else -> {
                    val modeLabel = if (result.mode == RestoreMode.MERGE) "Merged" else "Restored"
                    val chatCount = result.stats?.conversationCount ?: refreshedChatCount
                    "$modeLabel workspace ($chatCount chats, ${result.restoredMemoryFiles} memory files).$securityNote$mcpNote"
                }
            }
            emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.SUCCESS)
        } catch (e: WrongPassphraseException) {
            val msg = e.message ?: "Incorrect backup passphrase."
            _backupUiState.update { it.copy(restoreSequence = it.restoreSequence + 1L, restoreError = msg) }
            emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
        } catch (t: Throwable) {
            val msg = t.message ?: "Restore failed."
            _backupUiState.update { it.copy(restoreSequence = it.restoreSequence + 1L, restoreError = msg) }
            emitNotice(NoticeScope.BACKUP, msg, NoticeSeverity.ERROR)
        } finally {
            isRestoringWorkspace = false
            _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
        }
    }

    fun refreshBackupState() {
        val summary = runCatching { backupManager.computeSummary() }.getOrDefault(_backupUiState.value.summary)
        val snapshots = runCatching { backupManager.listSnapshots() }.getOrDefault(emptyList())
        val provider = preferences.backupProvider.value
        val webdavCreds = loadWebDavCredentials()
        val s3Creds = loadS3Credentials()
        val hasPassphrase = !loadSavedBackupPassphrase().isNullOrBlank()
        val webdavUrl = preferences.webdavServerUrl.value
        val username = webdavCreds?.username.orEmpty()
        val hasPassword = !webdavCreds?.password.isNullOrBlank()
        val s3Endpoint = preferences.s3EndpointUrl.value
        val s3Bucket = preferences.s3Bucket.value
        val s3Region = preferences.s3Region.value
        val s3Prefix = preferences.s3Prefix.value
        val hasS3Creds = s3Creds != null && s3Creds.accessKeyId.isNotBlank() && s3Creds.secretAccessKey.isNotBlank()
        val configured = when (provider) {
            CloudBackupProviderType.WEBDAV -> webdavUrl.isNotBlank() && username.isNotBlank() && hasPassword
            CloudBackupProviderType.S3 -> s3Endpoint.isNotBlank() && s3Bucket.isNotBlank() && hasS3Creds
        }
        val prevStatus = _backupUiState.value.webdavConnectionStatus
        val nextStatus = when {
            !configured -> WebDavConnectionStatus.UNCONFIGURED
            prevStatus == WebDavConnectionStatus.VERIFIED ||
                prevStatus == WebDavConnectionStatus.FAILED ||
                prevStatus == WebDavConnectionStatus.CHECKING -> prevStatus
            else -> WebDavConnectionStatus.CONFIGURED_UNTESTED
        }
        _backupUiState.value = _backupUiState.value.copy(
            summary = summary,
            backupProvider = provider,
            webdavServerUrl = webdavUrl,
            webdavRemotePath = preferences.webdavRemotePath.value,
            webdavUsername = username,
            hasWebdavPassword = hasPassword,
            s3EndpointUrl = s3Endpoint,
            s3Bucket = s3Bucket,
            s3Region = s3Region,
            s3Prefix = s3Prefix,
            hasS3Credentials = hasS3Creds,
            hasSavedPassphrase = hasPassphrase,
            webdavAutoSyncEnabled = preferences.webdavAutoSyncEnabled.value,
            webdavSyncIntervalHours = preferences.webdavSyncIntervalHours.value,
            lastSyncedAtMs = preferences.lastBackupSyncedAtMs.value,
            snapshots = snapshots,
            webdavConnectionStatus = nextStatus,
        )
    }

    fun loadWebDavCredentials(): WebDavCredentials? = runCatching {
        val raw = sshKeyVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem ?: return null
        backupJson.decodeFromString<WebDavCredentials>(raw)
    }.getOrNull()

    fun loadS3Credentials(): S3Credentials? = runCatching {
        val raw = sshKeyVault.loadKey(AgyntPreferences.S3_VAULT_KEY_REF)?.privateKeyPem ?: return null
        backupJson.decodeFromString<S3Credentials>(raw)
    }.getOrNull()

    fun loadSavedBackupPassphrase(): String? = runCatching {
        sshKeyVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
