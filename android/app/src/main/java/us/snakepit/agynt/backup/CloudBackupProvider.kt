package us.snakepit.agynt.backup

/**
 * Supported cloud backup storage providers.
 * One active provider is configured at a time.
 */
enum class CloudBackupProviderType(
    val storageKey: String,
    val label: String,
) {
    WEBDAV("webdav", "WebDAV"),
    S3("s3", "S3-Compatible"),
    ;

    companion object {
        fun fromStorage(raw: String?): CloudBackupProviderType =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: WEBDAV
    }
}

sealed interface CloudBackupConfig {
    val providerType: CloudBackupProviderType

    data class WebDav(
        val serverUrl: String,
        val remotePath: String,
        val username: String,
        val password: String,
    ) : CloudBackupConfig {
        override val providerType: CloudBackupProviderType = CloudBackupProviderType.WEBDAV
    }

    data class S3(
        val endpointUrl: String,
        val bucket: String,
        val region: String,
        val prefix: String,
        val accessKeyId: String,
        val secretAccessKey: String,
    ) : CloudBackupConfig {
        override val providerType: CloudBackupProviderType = CloudBackupProviderType.S3
    }
}

/**
 * Shared cloud backup transport abstraction implemented by WebDAV and S3-compatible providers.
 */
interface CloudBackupProvider {
    val providerType: CloudBackupProviderType

    fun testConnection(): Result<Unit>

    fun listBackups(): List<RemoteBackupEntry>

    fun uploadBackup(fileName: String, data: ByteArray): RemoteBackupEntry

    fun downloadBackup(
        fileName: String,
        maxBytes: Long = WebDavClient.MAX_DOWNLOAD_BYTES,
    ): ByteArray
}

class WebDavBackupProvider(
    private val client: WebDavClient,
    private val config: CloudBackupConfig.WebDav,
) : CloudBackupProvider {
    override val providerType: CloudBackupProviderType = CloudBackupProviderType.WEBDAV

    override fun testConnection(): Result<Unit> = client.testConnection(
        serverUrl = config.serverUrl,
        remotePath = config.remotePath,
        username = config.username,
        password = config.password,
    )

    override fun listBackups(): List<RemoteBackupEntry> = client.listBackups(
        serverUrl = config.serverUrl,
        remotePath = config.remotePath,
        username = config.username,
        password = config.password,
    )

    override fun uploadBackup(fileName: String, data: ByteArray): RemoteBackupEntry = client.uploadBackup(
        serverUrl = config.serverUrl,
        remotePath = config.remotePath,
        fileName = fileName,
        data = data,
        username = config.username,
        password = config.password,
    )

    override fun downloadBackup(fileName: String, maxBytes: Long): ByteArray = client.downloadBackup(
        serverUrl = config.serverUrl,
        remotePath = config.remotePath,
        fileName = fileName,
        username = config.username,
        password = config.password,
        maxBytes = maxBytes,
    )
}

class S3BackupProvider(
    private val client: S3BackupClient,
    private val config: CloudBackupConfig.S3,
) : CloudBackupProvider {
    override val providerType: CloudBackupProviderType = CloudBackupProviderType.S3

    override fun testConnection(): Result<Unit> = client.testConnection(
        endpointUrl = config.endpointUrl,
        bucket = config.bucket,
        region = config.region,
        prefix = config.prefix,
        accessKeyId = config.accessKeyId,
        secretAccessKey = config.secretAccessKey,
    )

    override fun listBackups(): List<RemoteBackupEntry> = client.listBackups(
        endpointUrl = config.endpointUrl,
        bucket = config.bucket,
        region = config.region,
        prefix = config.prefix,
        accessKeyId = config.accessKeyId,
        secretAccessKey = config.secretAccessKey,
    )

    override fun uploadBackup(fileName: String, data: ByteArray): RemoteBackupEntry = client.uploadBackup(
        endpointUrl = config.endpointUrl,
        bucket = config.bucket,
        region = config.region,
        prefix = config.prefix,
        fileName = fileName,
        data = data,
        accessKeyId = config.accessKeyId,
        secretAccessKey = config.secretAccessKey,
    )

    override fun downloadBackup(fileName: String, maxBytes: Long): ByteArray = client.downloadBackup(
        endpointUrl = config.endpointUrl,
        bucket = config.bucket,
        region = config.region,
        prefix = config.prefix,
        fileName = fileName,
        accessKeyId = config.accessKeyId,
        secretAccessKey = config.secretAccessKey,
        maxBytes = maxBytes,
    )
}
