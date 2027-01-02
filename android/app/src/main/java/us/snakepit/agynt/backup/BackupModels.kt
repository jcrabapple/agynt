package us.snakepit.agynt.backup

import kotlinx.serialization.Serializable

@Serializable
data class BackupManifest(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val dbSchemaVersion: Int,
    val appVersion: String,
    val createdAtIso: String,
    val createdAtMs: Long,
    val checksums: Map<String, String>,
    val stats: BackupStats,
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
        const val ENTRY_MANIFEST = "manifest.json"
        const val ENTRY_DATABASE = "agynt.db"
        const val ENTRY_PREFERENCES = "preferences.json"
        const val WORKSPACE_PREFIX = "workspace/"
    }
}

@Serializable
data class BackupStats(
    val memoryFileCount: Int = 0,
    val conversationCount: Int = 0,
    val routineCount: Int = 0,
    val remoteHostCount: Int = 0,
    val pinnedProjectCount: Int = 0,
    val permissionRuleCount: Int = 0,
    val reminderCount: Int = 0,
    val shareInboxCount: Int = 0,
    val totalBytes: Long = 0L,
)

/**
 * Portable user preferences included in workspace backups.
 * Explicitly excludes device-bound UnifiedPush registration state/tokens,
 * transient quota caches, and one-time permission prompt flags.
 */
@Serializable
data class PortablePreferences(
    val themePreset: String,
    val themeMode: String? = null,
    val amoledDarkEnabled: Boolean = false,
    val dynamicColorEnabled: Boolean = false,
    val chatFontScale: Float = 1.0f,
    val codeFontScale: Float = 1.0f,
    val keepaliveEnabled: Boolean,
    val idleTimeoutMinutes: Int,
    val enabledToolGroups: List<String>,
    val ntfyEnabled: Boolean,
    val ntfyServerUrl: String,
    val ntfyTopic: String,
    val voiceSpeed: Float = 1.0f,
    val voiceId: String? = null,
    val webdavServerUrl: String = "",
    val webdavRemotePath: String = DEFAULT_WEBDAV_REMOTE_PATH,
    val webdavAutoSyncEnabled: Boolean = false,
    val webdavSyncIntervalHours: Int = DEFAULT_SYNC_INTERVAL_HOURS,
    val backupProvider: String = CloudBackupProviderType.WEBDAV.storageKey,
    val s3EndpointUrl: String = "",
    val s3Bucket: String = "",
    val s3Region: String = DEFAULT_S3_REGION,
    val s3Prefix: String = DEFAULT_S3_PREFIX,
) {
    companion object {
        const val DEFAULT_WEBDAV_REMOTE_PATH = "agynt-backups"
        const val DEFAULT_S3_REGION = "auto"
        const val DEFAULT_S3_PREFIX = "agynt-backups"
        const val DEFAULT_SYNC_INTERVAL_HOURS = 24
    }
}

@Serializable
data class WebDavCredentials(
    val username: String,
    val password: String,
)

@Serializable
data class S3Credentials(
    val accessKeyId: String,
    val secretAccessKey: String,
)

enum class RestoreMode {
    OVERWRITE,
    MERGE,
}

data class SnapshotMetadata(
    val id: String,
    val fileName: String,
    val createdAtMs: Long,
    val sizeBytes: Long,
    val reason: String,
)

data class RemoteBackupEntry(
    val name: String,
    val href: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class WorkspaceBackupSummary(
    val memoryFileCount: Int = 0,
    val conversationCount: Int = 0,
    val routineCount: Int = 0,
    val remoteHostCount: Int = 0,
    val estimatedSizeBytes: Long = 0L,
)

data class RestoreResult(
    val mode: RestoreMode,
    val isLegacyMemoryZip: Boolean,
    val restoredMemoryFiles: Int,
    val stats: BackupStats?,
    val hostsNeedingSshKeys: List<String>,
    val snapshotCreated: SnapshotMetadata?,
    val restoredSoul: Boolean = false,
    val mcpServersNeedingCredentials: List<String> = emptyList(),
)

class WrongPassphraseException(
    message: String = "Incorrect backup passphrase or corrupted archive.",
    cause: Throwable? = null,
) : Exception(message, cause)

class BackupValidationException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
