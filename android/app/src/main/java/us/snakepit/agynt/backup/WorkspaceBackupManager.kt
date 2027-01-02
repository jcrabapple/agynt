package us.snakepit.agynt.backup

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.core.database.sqlite.transaction
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.ShareAttachmentIngestor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Security diff detected between a backup archive and current local security settings
 * (`permission_rules` allow entries, `enabledToolGroups`, widening `mcp_servers` entries,
 * and changed/newly-enabled ntfy or WebDAV credential endpoints).
 */
data class BackupSecurityDiff(
    val isLegacyMemoryZip: Boolean = false,
    val addedAllowRules: List<String> = emptyList(),
    val addedToolGroups: List<PhoneToolGroup> = emptyList(),
    val addedMcpServers: List<String> = emptyList(),
    val changedEndpoints: List<String> = emptyList(),
    val skippedAllowRules: List<String> = emptyList(),
    val skippedToolGroups: List<PhoneToolGroup> = emptyList(),
    val skippedMcpServers: List<String> = emptyList(),
    val skippedEndpoints: List<String> = emptyList(),
    val appliedSecurityWidening: Boolean = false,
) {
    val hasWidening: Boolean
        get() = addedAllowRules.isNotEmpty() ||
            addedToolGroups.isNotEmpty() ||
            addedMcpServers.isNotEmpty() ||
            changedEndpoints.isNotEmpty()

    val hasSkippedWidening: Boolean
        get() = skippedAllowRules.isNotEmpty() ||
            skippedToolGroups.isNotEmpty() ||
            skippedMcpServers.isNotEmpty() ||
            skippedEndpoints.isNotEmpty()
}

data class RestoreWithSecurityReport(
    val result: RestoreResult,
    val securityDiff: BackupSecurityDiff,
)

/**
 * Packages, validates, encrypts, restores, and snapshots the full Agynt workspace:
 * - Consistent SQLite snapshot of `agynt.db` via `VACUUM INTO`
 * - All `/root/agynt/` Markdown memory files
 * - Portable `AgyntPreferences` (excluding device-bound UnifiedPush tokens and quota caches)
 * - Versioned `manifest.json` with schema version and SHA-256 checksums
 *
 * Never exports `filesDir/vault.json` or raw AndroidKeyStore hardware-backed keys.
 */
class WorkspaceBackupManager(
    private val context: Context,
    private val dbHelper: AgyntDbHelper,
    private val workspaceManager: AssistantWorkspaceManager,
    private val preferences: AgyntPreferences,
    private val sshKeyVault: SshKeyVault,
    private val mcpSecretVault: McpSecretVault? = null,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val snapshotsDir: File = File(context.filesDir, SNAPSHOTS_DIR_NAME),
    private val argon2Params: Argon2Params = Argon2Params(),
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun computeSummary(): WorkspaceBackupSummary = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val conversations = queryCount(db, "conversations")
        val routines = queryCount(db, "routines")
        val remoteHosts = queryCount(db, "remote_hosts")
        val memoryFiles = runCatching { workspaceManager.listFiles() }.getOrDefault(emptyList())
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        val dbBytes = if (dbFile.isFile) dbFile.length() else 0L
        val memBytes = memoryFiles.sumOf { it.sizeBytes }
        WorkspaceBackupSummary(
            memoryFileCount = memoryFiles.size,
            conversationCount = conversations,
            routineCount = routines,
            remoteHostCount = remoteHosts,
            estimatedSizeBytes = dbBytes + memBytes + 2048L,
        )
    }

    fun createEncryptedBackupBytes(passphrase: String): Pair<ByteArray, BackupStats> = synchronized(lock) {
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty." }
        val (zipBytes, stats) = packageFullWorkspaceZipLocked()
        val encrypted = BackupCrypto.encrypt(zipBytes, passphrase, argon2Params)
        encrypted to stats
    }

    fun exportEncryptedBackup(outputStream: OutputStream, passphrase: String): BackupStats = synchronized(lock) {
        val (encrypted, stats) = createEncryptedBackupBytes(passphrase)
        outputStream.buffered().use { out ->
            out.write(encrypted)
            out.flush()
        }
        stats
    }

    fun createPreRestoreSnapshot(reason: String = "pre-restore"): SnapshotMetadata = synchronized(lock) {
        snapshotsDir.mkdirs()
        val (zipBytes, _) = packageFullWorkspaceZipLocked()
        val nowMs = System.currentTimeMillis()
        val safeReason = reason.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').ifEmpty { "snapshot" }
        val nonce = UUID.randomUUID().toString().replace("-", "").take(6)
        val fileName = "${SNAPSHOT_PREFIX}${nowMs}_${nonce}_${safeReason}.zip"
        val target = File(snapshotsDir, fileName)
        val temp = File.createTempFile(".snap_", ".tmp", snapshotsDir)
        try {
            temp.writeBytes(zipBytes)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
        pruneSnapshotsLocked()
        SnapshotMetadata(
            id = fileName,
            fileName = fileName,
            createdAtMs = nowMs,
            sizeBytes = target.length(),
            reason = safeReason,
        )
    }

    fun listSnapshots(): List<SnapshotMetadata> = synchronized(lock) {
        if (!snapshotsDir.isDirectory) return@synchronized emptyList()
        snapshotsDir.listFiles { f -> f.isFile && f.name.startsWith(SNAPSHOT_PREFIX) && f.name.endsWith(".zip") }
            ?.mapNotNull { file -> parseSnapshotMetadata(file) }
            ?.sortedByDescending { it.createdAtMs }
            .orEmpty()
    }

    fun rollbackToSnapshot(snapshotId: String): RestoreResult = synchronized(lock) {
        require(!snapshotId.contains('/') && !snapshotId.contains('\\') && !snapshotId.contains("..")) {
            "Invalid snapshot identifier."
        }
        val file = File(snapshotsDir, snapshotId)
        if (!file.isFile) {
            throw IOException("Pre-restore snapshot not found.")
        }
        if (file.length() > MAX_ARCHIVE_COMPRESSED_BYTES) {
            throw BackupValidationException("Pre-restore snapshot exceeds maximum size limit.")
        }
        val bytes = file.readBytes()
        restoreFullWorkspaceZipLocked(
            zipBytes = bytes,
            mode = RestoreMode.OVERWRITE,
            createSnapshot = false,
            snapshotReason = "rollback",
            applySecurityWidening = true,
            clearChangedEndpointCredentials = false,
        ).result
    }

    fun inspectBackupSecurityDiff(
        rawBytes: ByteArray,
        passphrase: String?,
    ): BackupSecurityDiff = synchronized(lock) {
        if (rawBytes.size.toLong() > MAX_ARCHIVE_COMPRESSED_BYTES) {
            throw BackupValidationException(
                "Backup archive exceeds maximum size limit (${MAX_ARCHIVE_COMPRESSED_BYTES / (1024 * 1024)} MiB).",
            )
        }
        val zipBytes = when {
            BackupCrypto.isEncryptedBackup(rawBytes) ->
                BackupCrypto.decrypt(rawBytes, passphrase.orEmpty())
            BackupCrypto.isZipArchive(rawBytes) -> {
                if (!zipContainsEntry(rawBytes, BackupManifest.ENTRY_MANIFEST)) {
                    return@synchronized BackupSecurityDiff(isLegacyMemoryZip = true)
                }
                rawBytes
            }
            else -> throw BackupValidationException(
                "Unrecognized backup file. Select an encrypted .agyntbak archive or a legacy agynt-memory.zip file.",
            )
        }

        val stagingDir = Files.createTempDirectory("agynt_bak_inspect_").toFile()
        try {
            val validated = extractAndValidateStagingLocked(zipBytes, stagingDir)
            val localAllowRules = readAllLocalPermissionRuleRowsLocked()
            val localMcpServers = readAllLocalMcpServerRowsLocked()
            val localGroups = preferences.enabledToolGroups.value
            computeSecurityDiffLocked(
                stagedDbFile = validated.stagedDbFile,
                portablePrefs = validated.portablePrefs,
                localAllowRuleRows = localAllowRules,
                localMcpServers = localMcpServers,
                localToolGroups = localGroups,
            ).diff
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    internal fun readBoundedBackupBytes(input: InputStream): ByteArray =
        readBoundedBytes(input, MAX_ARCHIVE_COMPRESSED_BYTES)

    fun restoreFromStream(
        inputStream: InputStream,
        passphrase: String?,
        mode: RestoreMode,
        applySecurityWidening: Boolean = false,
    ): RestoreResult = restoreFromStreamWithReport(
        inputStream = inputStream,
        passphrase = passphrase,
        mode = mode,
        applySecurityWidening = applySecurityWidening,
    ).result

    fun restoreFromStreamWithReport(
        inputStream: InputStream,
        passphrase: String?,
        mode: RestoreMode,
        applySecurityWidening: Boolean = false,
    ): RestoreWithSecurityReport {
        val raw = readBoundedBytes(inputStream, MAX_ARCHIVE_COMPRESSED_BYTES)
        return restoreFromBytesWithReport(raw, passphrase, mode, applySecurityWidening)
    }

    fun restoreFromBytes(
        rawBytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
        applySecurityWidening: Boolean = false,
    ): RestoreResult = restoreFromBytesWithReport(
        rawBytes = rawBytes,
        passphrase = passphrase,
        mode = mode,
        applySecurityWidening = applySecurityWidening,
    ).result

    fun restoreFromBytesWithReport(
        rawBytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
        applySecurityWidening: Boolean = false,
    ): RestoreWithSecurityReport = synchronized(lock) {
        if (rawBytes.size.toLong() > MAX_ARCHIVE_COMPRESSED_BYTES) {
            throw BackupValidationException(
                "Backup archive exceeds maximum size limit (${MAX_ARCHIVE_COMPRESSED_BYTES / (1024 * 1024)} MiB).",
            )
        }
        when {
            BackupCrypto.isEncryptedBackup(rawBytes) -> {
                val decryptedZip = BackupCrypto.decrypt(rawBytes, passphrase.orEmpty())
                restoreFullWorkspaceZipLocked(
                    zipBytes = decryptedZip,
                    mode = mode,
                    createSnapshot = true,
                    snapshotReason = "restore",
                    applySecurityWidening = applySecurityWidening,
                )
            }
            BackupCrypto.isZipArchive(rawBytes) -> {
                if (zipContainsEntry(rawBytes, BackupManifest.ENTRY_MANIFEST)) {
                    restoreFullWorkspaceZipLocked(
                        zipBytes = rawBytes,
                        mode = mode,
                        createSnapshot = true,
                        snapshotReason = "restore",
                        applySecurityWidening = applySecurityWidening,
                    )
                } else {
                    val res = restoreLegacyMemoryZipLocked(rawBytes, mode)
                    RestoreWithSecurityReport(
                        result = res,
                        securityDiff = BackupSecurityDiff(isLegacyMemoryZip = true),
                    )
                }
            }
            else -> throw BackupValidationException(
                "Unrecognized backup file. Select an encrypted .agyntbak archive or a legacy agynt-memory.zip file.",
            )
        }
    }

    private fun packageFullWorkspaceZipLocked(): Pair<ByteArray, BackupStats> {
        workspaceManager.seedIfMissing()
        val tempDir = Files.createTempDirectory("agynt_bak_pkg_").toFile()
        try {
            val dbSnapshotFile = File(tempDir, BackupManifest.ENTRY_DATABASE)
            snapshotDatabaseLocked(dbSnapshotFile)

            val dbStats = SQLiteDatabase.openDatabase(
                dbSnapshotFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                BackupStats(
                    conversationCount = queryCount(db, "conversations"),
                    routineCount = queryCount(db, "routines"),
                    remoteHostCount = queryCount(db, "remote_hosts"),
                    pinnedProjectCount = queryCount(db, "pinned_projects"),
                    permissionRuleCount = queryCount(db, "permission_rules"),
                    reminderCount = queryCount(db, "reminders"),
                    shareInboxCount = queryCount(db, "share_inbox"),
                )
            }

            val prefsJsonBytes = json.encodeToString(preferences.exportPortablePreferences())
                .toByteArray(Charsets.UTF_8)

            val workspaceRoot = workspaceManager.workspaceDir.canonicalFile
            val workspaceRootPath = workspaceRoot.toPath().normalize()
            val workspaceFiles = mutableListOf<Pair<String, File>>()
            workspaceRoot.walkTopDown()
                .onEnter { dir ->
                    if (dir == workspaceRoot) return@onEnter true
                    if (Files.isSymbolicLink(dir.toPath())) return@onEnter false
                    if (dir.parentFile == workspaceRoot &&
                        (dir.name.startsWith(".") || dir.name in EXCLUDED_WORKSPACE_DIRS)
                    ) {
                        return@onEnter false
                    }
                    runCatching { dir.canonicalFile.toPath().normalize().startsWith(workspaceRootPath) }
                        .getOrDefault(false)
                }
                .forEach { file ->
                    if (file == workspaceRoot) return@forEach
                    val filePath = file.toPath()
                    if (Files.isSymbolicLink(filePath) || !Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
                        return@forEach
                    }
                    val canonicalFilePath = runCatching { file.canonicalFile.toPath().normalize() }
                        .getOrNull() ?: return@forEach
                    if (!canonicalFilePath.startsWith(workspaceRootPath)) return@forEach
                    val rel = workspaceRootPath.relativize(canonicalFilePath).toString().replace('\\', '/')
                    if (rel.isNotEmpty() && !rel.startsWith(".") && rel.substringBefore('/') !in EXCLUDED_WORKSPACE_DIRS) {
                        workspaceFiles.add(rel to canonicalFilePath.toFile())
                    }
                }
            workspaceFiles.sortBy { it.first }

            val checksums = linkedMapOf<String, String>()
            var totalBytes = 0L

            checksums[BackupManifest.ENTRY_DATABASE] = sha256Hex(dbSnapshotFile)
            totalBytes += dbSnapshotFile.length()

            checksums[BackupManifest.ENTRY_PREFERENCES] = sha256Hex(prefsJsonBytes)
            totalBytes += prefsJsonBytes.size.toLong()

            for ((rel, file) in workspaceFiles) {
                val entryName = "${BackupManifest.WORKSPACE_PREFIX}$rel"
                checksums[entryName] = sha256Hex(file, workspaceRootPath)
                totalBytes += file.length()
            }

            val stats = dbStats.copy(
                memoryFileCount = workspaceFiles.size,
                totalBytes = totalBytes,
            )
            val nowMs = System.currentTimeMillis()
            val manifest = BackupManifest(
                formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                dbSchemaVersion = AgyntDbHelper.SCHEMA_VERSION,
                appVersion = appVersion,
                createdAtIso = ConversationStore.nowIso(),
                createdAtMs = nowMs,
                checksums = checksums,
                stats = stats,
            )
            val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos.buffered()).use { zos ->
                putZipBytes(zos, BackupManifest.ENTRY_MANIFEST, manifestBytes, nowMs)
                putZipFile(zos, BackupManifest.ENTRY_DATABASE, dbSnapshotFile, nowMs)
                putZipBytes(zos, BackupManifest.ENTRY_PREFERENCES, prefsJsonBytes, nowMs)
                for ((rel, file) in workspaceFiles) {
                    putZipFile(
                        zos,
                        "${BackupManifest.WORKSPACE_PREFIX}$rel",
                        file,
                        file.lastModified(),
                        workspaceRootPath,
                    )
                }
            }
            return baos.toByteArray() to stats
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun snapshotDatabaseLocked(targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        val db = dbHelper.writableDatabase
        // Checkpoint WAL and produce a clean standalone snapshot via VACUUM INTO.
        val escapedPath = targetFile.absolutePath.replace("'", "''")
        var snapshotReady = false
        try {
            db.execSQL("VACUUM INTO '$escapedPath'")
            snapshotReady = targetFile.isFile && targetFile.length() > 0L
        } catch (_: SQLiteException) {
            // Fallback for older SQLite builds (< 3.27.0) where VACUUM INTO is unavailable.
            if (targetFile.exists()) targetFile.delete()
        }
        if (!snapshotReady) {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { }
            val liveDbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
            if (!liveDbFile.isFile) {
                throw IOException("Live database file not found.")
            }
            liveDbFile.copyTo(targetFile, overwrite = true)
        }
        // Drop FTS virtual table and its rowid map from the snapshot copy so archives stay portable across FTS5/FTS4 builds.
        SQLiteDatabase.openDatabase(
            targetFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        ).use { snapDb ->
            snapDb.execSQL("DROP TABLE IF EXISTS search_index")
            snapDb.execSQL("DROP TABLE IF EXISTS search_index_map")
            snapDb.execSQL("VACUUM")
        }
    }

    private data class ValidatedStagedBackup(
        val extractedEntries: Map<String, Long>,
        val manifest: BackupManifest,
        val stagedDbFile: File,
        val portablePrefs: PortablePreferences,
    )

    private fun extractAndValidateStagingLocked(
        zipBytes: ByteArray,
        stagingDir: File,
    ): ValidatedStagedBackup {
        // 1. Extract and enforce strict path traversal and size limits BEFORE touching live data.
        val extractedEntries = extractZipSafely(
            zipBytes = zipBytes,
            targetDir = stagingDir,
            maxTotalBytes = MAX_ARCHIVE_UNCOMPRESSED_BYTES,
            perFileLimitProvider = { entryName ->
                when {
                    entryName == BackupManifest.ENTRY_DATABASE -> MAX_DB_BYTES
                    entryName.startsWith(BackupManifest.WORKSPACE_PREFIX) -> AssistantWorkspaceManager.MAX_FILE_BYTES.toLong()
                    else -> MAX_METADATA_BYTES
                }
            },
        )

        // 2. Validate manifest.json
        val manifestFile = File(stagingDir, BackupManifest.ENTRY_MANIFEST)
        if (!manifestFile.isFile) {
            throw BackupValidationException("Backup archive is missing manifest.json.")
        }
        val manifest = runCatching {
            json.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrElse { e ->
            throw BackupValidationException("Invalid manifest.json in backup archive.", e)
        }
        if (manifest.formatVersion < 1 || manifest.formatVersion > BackupManifest.CURRENT_FORMAT_VERSION) {
            throw BackupValidationException(
                "Unsupported backup format version ${manifest.formatVersion} (max supported: ${BackupManifest.CURRENT_FORMAT_VERSION}).",
            )
        }
        if (manifest.dbSchemaVersion < 1 || manifest.dbSchemaVersion > AgyntDbHelper.SCHEMA_VERSION) {
            throw BackupValidationException(
                "Backup database schema v${manifest.dbSchemaVersion} is newer than this app (v${AgyntDbHelper.SCHEMA_VERSION}). Update Agynt first.",
            )
        }

        // 3. Verify SHA-256 checksums for every file in manifest and reject unexpected files
        val expectedEntries = manifest.checksums.keys
        if (BackupManifest.ENTRY_DATABASE !in expectedEntries || BackupManifest.ENTRY_PREFERENCES !in expectedEntries) {
            throw BackupValidationException("Backup manifest is missing required database or preferences entries.")
        }
        for (entryName in extractedEntries.keys) {
            if (entryName != BackupManifest.ENTRY_MANIFEST && entryName !in expectedEntries) {
                throw BackupValidationException("Unexpected unverified file in backup archive: $entryName")
            }
        }
        for ((entryName, expectedSha) in manifest.checksums) {
            val stagedFile = resolveSafeChild(stagingDir, entryName)
            if (!stagedFile.isFile) {
                throw BackupValidationException("Backup archive is missing expected file: $entryName")
            }
            val actualSha = sha256Hex(stagedFile)
            if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                throw BackupValidationException("Checksum mismatch for $entryName. Archive may be corrupted.")
            }
        }

        // 4. Verify staged SQLite database integrity & parse portable preferences
        val stagedDbFile = File(stagingDir, BackupManifest.ENTRY_DATABASE)
        verifySqliteIntegrity(stagedDbFile)

        val stagedPrefsFile = File(stagingDir, BackupManifest.ENTRY_PREFERENCES)
        val portablePrefs = runCatching {
            json.decodeFromString<PortablePreferences>(stagedPrefsFile.readText(Charsets.UTF_8))
        }.getOrElse { e ->
            throw BackupValidationException("Invalid preferences.json in backup archive.", e)
        }

        return ValidatedStagedBackup(
            extractedEntries = extractedEntries,
            manifest = manifest,
            stagedDbFile = stagedDbFile,
            portablePrefs = portablePrefs,
        )
    }

    private fun restoreFullWorkspaceZipLocked(
        zipBytes: ByteArray,
        mode: RestoreMode,
        createSnapshot: Boolean,
        snapshotReason: String,
        applySecurityWidening: Boolean,
        clearChangedEndpointCredentials: Boolean = true,
    ): RestoreWithSecurityReport {
        val stagingDir = Files.createTempDirectory("agynt_bak_stage_").toFile()
        try {
            val validated = extractAndValidateStagingLocked(zipBytes, stagingDir)
            val extractedEntries = validated.extractedEntries
            val manifest = validated.manifest
            val stagedDbFile = validated.stagedDbFile
            val portablePrefs = validated.portablePrefs

            val localAllowRuleRows = readAllLocalPermissionRuleRowsLocked()
            val localMcpServers = readAllLocalMcpServerRowsLocked()
            val localToolGroups = preferences.enabledToolGroups.value
            val computedDiff = computeSecurityDiffLocked(
                stagedDbFile = stagedDbFile,
                portablePrefs = portablePrefs,
                localAllowRuleRows = localAllowRuleRows,
                localMcpServers = localMcpServers,
                localToolGroups = localToolGroups,
            )
            val securityDiff = computedDiff.diff

            // 5. All validation passed — now take a pre-restore safety snapshot before modifying live state!
            val snapshot = if (createSnapshot) createPreRestoreSnapshot(snapshotReason) else null

            // 6. Apply database restore (never silently arm backup-only allow rules or widening MCP servers unless opted in)
            when (mode) {
                RestoreMode.OVERWRITE -> {
                    dbHelper.withExclusiveLock {
                        replaceLiveDatabaseLocked(stagedDbFile)
                        if (!applySecurityWidening) {
                            replacePermissionRulesLocked(dbHelper.writableDatabase, localAllowRuleRows)
                            skipWideningMcpServersAfterOverwriteLocked(
                                liveDb = dbHelper.writableDatabase,
                                flaggedServerIds = computedDiff.flaggedMcpServerIds,
                                flaggedLowerNames = computedDiff.flaggedMcpServerLowerNames,
                                localServers = localMcpServers,
                            )
                        }
                        dbHelper.notifyDatabaseRestored()
                    }
                }
                RestoreMode.MERGE -> {
                    dbHelper.withExclusiveLock {
                        val committed = mergeDatabaseLocked(
                            stagedDbFile = stagedDbFile,
                            skipWideningPermissionRules = !applySecurityWidening,
                            skipWideningMcpServerIds = if (applySecurityWidening) emptySet() else computedDiff.flaggedMcpServerIds,
                            skipWideningMcpLowerNames = if (applySecurityWidening) emptySet() else computedDiff.flaggedMcpServerLowerNames,
                        )
                        if (committed) {
                            dbHelper.notifyDatabaseRestored()
                        }
                    }
                }
            }

            // 7. Apply workspace files restore
            val stagedWorkspaceDir = File(stagingDir, BackupManifest.WORKSPACE_PREFIX.trimEnd('/'))
            val (restoredMemCount, restoredSoul) = applyWorkspaceFilesLocked(
                stagedWorkspaceDir = stagedWorkspaceDir,
                extractedEntryTimes = extractedEntries,
                mode = mode,
            )

            // 8. Apply portable preferences (keep local tool groups and ntfy/WebDAV endpoints unless security widening is explicitly approved)
            val effectivePrefs = if (applySecurityWidening) {
                portablePrefs
            } else {
                portablePrefs.copy(
                    enabledToolGroups = localToolGroups.map { it.storageKey }.sorted(),
                    ntfyEnabled = preferences.ntfyEnabled.value,
                    ntfyServerUrl = preferences.ntfyServerUrl.value,
                    ntfyTopic = preferences.ntfyTopic.value,
                    webdavServerUrl = preferences.webdavServerUrl.value,
                    webdavRemotePath = preferences.webdavRemotePath.value,
                    webdavAutoSyncEnabled = preferences.webdavAutoSyncEnabled.value,
                    webdavSyncIntervalHours = preferences.webdavSyncIntervalHours.value,
                    backupProvider = preferences.backupProvider.value.storageKey,
                    s3EndpointUrl = preferences.s3EndpointUrl.value,
                    s3Bucket = preferences.s3Bucket.value,
                    s3Region = preferences.s3Region.value,
                    s3Prefix = preferences.s3Prefix.value,
                )
            }
            preferences.applyPortablePreferences(effectivePrefs)

            // If the user explicitly approved endpoint changes and a server URL changed from the local URL,
            // clear the corresponding local vaulted credentials so old device secrets are never sent to a different host.
            if (applySecurityWidening && clearChangedEndpointCredentials) {
                if (computedDiff.ntfyServerUrlChanged) {
                    runCatching { sshKeyVault.deleteKey(AgyntPreferences.NTFY_VAULT_KEY_REF) }
                }
                if (computedDiff.webdavServerUrlChanged) {
                    runCatching { sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF) }
                }
                if (computedDiff.s3EndpointChanged) {
                    runCatching { sshKeyVault.deleteKey(AgyntPreferences.S3_VAULT_KEY_REF) }
                }
            }

            // 9. Inspect restored remote_hosts & mcp_servers for missing device-bound credentials
            val hostsNeedingKeys = findHostsMissingVaultKeysLocked()
            val mcpNeedingCreds = findMcpServersMissingCredentialsLocked()

            val finalDiff = if (applySecurityWidening) {
                securityDiff.copy(
                    skippedAllowRules = emptyList(),
                    skippedToolGroups = emptyList(),
                    skippedMcpServers = emptyList(),
                    skippedEndpoints = emptyList(),
                    appliedSecurityWidening = securityDiff.hasWidening,
                )
            } else {
                securityDiff.copy(
                    skippedAllowRules = securityDiff.addedAllowRules,
                    skippedToolGroups = securityDiff.addedToolGroups,
                    skippedMcpServers = securityDiff.addedMcpServers,
                    skippedEndpoints = securityDiff.changedEndpoints,
                    appliedSecurityWidening = false,
                )
            }

            val result = RestoreResult(
                mode = mode,
                isLegacyMemoryZip = false,
                restoredMemoryFiles = restoredMemCount,
                stats = manifest.stats,
                hostsNeedingSshKeys = hostsNeedingKeys,
                snapshotCreated = snapshot,
                restoredSoul = restoredSoul,
                mcpServersNeedingCredentials = mcpNeedingCreds,
            )
            return RestoreWithSecurityReport(result = result, securityDiff = finalDiff)
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun restoreLegacyMemoryZipLocked(
        zipBytes: ByteArray,
        mode: RestoreMode,
    ): RestoreResult {
        val stagingDir = Files.createTempDirectory("agynt_legacy_stage_").toFile()
        try {
            val extractedTimes = extractZipSafely(
                zipBytes = zipBytes,
                targetDir = stagingDir,
                maxTotalBytes = AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES,
                perFileLimitProvider = { AssistantWorkspaceManager.MAX_FILE_BYTES.toLong() },
            )

            // Always create a pre-restore snapshot before modifying live memory files
            val snapshot = createPreRestoreSnapshot("legacy-memory-import")

            workspaceManager.seedIfMissing()
            val liveRoot = workspaceManager.workspaceDir.canonicalFile
            var restoredCount = 0
            var restoredSoul = false

            for ((relPath, entryTimeMs) in extractedTimes) {
                if (relPath.substringBefore('/') in EXCLUDED_WORKSPACE_DIRS) continue
                val stagedFile = resolveSafeChild(stagingDir, relPath)
                if (!stagedFile.isFile) continue
                val liveTarget = resolveSafeChild(liveRoot, relPath)
                if (mode == RestoreMode.MERGE && liveTarget.isFile && liveTarget.lastModified() >= entryTimeMs && entryTimeMs > 0L) {
                    continue
                }
                liveTarget.parentFile?.mkdirs()
                stagedFile.copyTo(liveTarget, overwrite = true)
                if (entryTimeMs > 0L) {
                    liveTarget.setLastModified(entryTimeMs)
                }
                if (relPath.equals("SOUL.md", ignoreCase = true)) {
                    restoredSoul = true
                }
                restoredCount++
            }

            return RestoreResult(
                mode = mode,
                isLegacyMemoryZip = true,
                restoredMemoryFiles = restoredCount,
                stats = null,
                hostsNeedingSshKeys = emptyList(),
                snapshotCreated = snapshot,
                restoredSoul = restoredSoul,
                mcpServersNeedingCredentials = emptyList(),
            )
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun replaceLiveDatabaseLocked(stagedDbFile: File) {
        val liveDbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        liveDbFile.parentFile?.mkdirs()

        // Stage the replacement file in the target directory BEFORE closing the live DB or touching
        // its WAL/SHM files, so an I/O or disk-full failure leaves the live database completely intact.
        val tempTarget = File.createTempFile(".agynt_db_restore_", ".db", liveDbFile.parentFile)
        try {
            stagedDbFile.copyTo(tempTarget, overwrite = true)

            // Best-effort WAL checkpoint so the original live file is self-contained before close.
            runCatching {
                dbHelper.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { }
            }
            dbHelper.close()

            // Atomically replace the live DB file rather than overwriting in-place.
            try {
                Files.move(
                    tempTarget.toPath(),
                    liveDbFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempTarget.toPath(),
                    liveDbFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (t: Throwable) {
            tempTarget.delete()
            throw t
        }

        val walFile = File("${liveDbFile.absolutePath}-wal")
        val shmFile = File("${liveDbFile.absolutePath}-shm")
        if (walFile.exists()) walFile.delete()
        if (shmFile.exists()) shmFile.delete()

        // Reopen via dbHelper so onConfigure / onUpgrade run cleanly, then rebuild search index for this device.
        val reopened = dbHelper.writableDatabase
        reopened.execSQL("DROP TABLE IF EXISTS search_index")
        reopened.execSQL("DROP TABLE IF EXISTS search_index_map")
        dbHelper.createV3SearchIndex(reopened)
        dbHelper.createSearchIndexMapTable(reopened)
        dbHelper.backfillSearchIndex(reopened)
    }

    private fun mergeDatabaseLocked(
        stagedDbFile: File,
        skipWideningPermissionRules: Boolean = true,
        skipWideningMcpServerIds: Set<String> = emptySet(),
        skipWideningMcpLowerNames: Set<String> = emptySet(),
    ): Boolean {
        val liveDb = dbHelper.writableDatabase
        var committed = false
        SQLiteDatabase.openDatabase(
            stagedDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { backupDb ->
            liveDb.beginTransaction()
            try {
                // 1. remote_hosts (must precede pinned_projects & conversations for FK constraints)
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "remote_hosts",
                    pkColumn = "host_id",
                    timestampColumns = listOf("last_verified_at", "created_at"),
                    preserveLocalColumnIfPresent = "vault_key_ref",
                )
                // 2. pinned_projects
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "pinned_projects",
                    pkColumn = "project_id",
                    timestampColumns = listOf("last_used_at"),
                )
                // 3. personas (v3, UNIQUE slug)
                if (tableExists(backupDb, "personas")) {
                    mergePersonas(liveDb, backupDb)
                }
                // 4. conversations + messages (keep newer conversation and its messages)
                mergeConversationsAndMessages(liveDb, backupDb)
                // 5. composer_drafts
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "composer_drafts",
                    pkColumn = "conversation_id",
                    timestampColumns = listOf("updated_at"),
                )
                // 6. permission_rules (never re-arm backup allow rules unless explicitly approved)
                if (!skipWideningPermissionRules) {
                    mergeTableByTimestamp(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        table = "permission_rules",
                        pkColumn = "rule_id",
                        timestampColumns = listOf("created_at"),
                    )
                }
                // 7. routines (must precede routine_runs for FK constraints)
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "routines",
                    pkColumn = "routine_id",
                    timestampColumns = listOf("last_run_at", "created_at"),
                )
                // 8. routine_runs (v3)
                if (tableExists(backupDb, "routine_runs")) {
                    mergeRoutineRuns(liveDb, backupDb)
                }
                // 9. inbox_items
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "inbox_items",
                    pkColumn = "item_id",
                    timestampColumns = listOf("created_at"),
                )
                // 10. reminders (v2)
                if (tableExists(backupDb, "reminders")) {
                    mergeTableByTimestamp(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        table = "reminders",
                        pkColumn = "reminder_id",
                        timestampColumns = listOf("created_at"),
                    )
                }
                // 11. share_inbox (v2)
                if (tableExists(backupDb, "share_inbox")) {
                    mergeTableByTimestamp(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        table = "share_inbox",
                        pkColumn = "share_id",
                        timestampColumns = listOf("created_at"),
                    )
                }
                // 12. mcp_servers (v3, UNIQUE name COLLATE NOCASE)
                if (tableExists(backupDb, "mcp_servers")) {
                    mergeMcpServers(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        skipServerIds = skipWideningMcpServerIds,
                        skipLowerNames = skipWideningMcpLowerNames,
                    )
                }
                liveDb.setTransactionSuccessful()
                committed = true
            } finally {
                liveDb.endTransaction()
            }
        }
        if (committed) {
            dbHelper.createV3SearchIndex(liveDb)
            dbHelper.createSearchIndexMapTable(liveDb)
            dbHelper.backfillSearchIndex(liveDb)
        }
        return committed
    }

    private fun mergePersonas(liveDb: SQLiteDatabase, backupDb: SQLiteDatabase) {
        data class LocalPersona(val id: String, val slug: String, val ts: String)
        val byId = mutableMapOf<String, LocalPersona>()
        val bySlug = mutableMapOf<String, LocalPersona>()
        liveDb.rawQuery("SELECT persona_id, slug, updated_at, created_at FROM personas", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val entry = LocalPersona(
                    id = c.getString(0),
                    slug = c.getString(1),
                    ts = bestTimestamp(c, listOf("updated_at", "created_at")),
                )
                byId[entry.id] = entry
                bySlug[entry.slug] = entry
            }
        }
        backupDb.rawQuery("SELECT * FROM personas", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(c.getColumnIndexOrThrow("persona_id"))
                val slug = c.getString(c.getColumnIndexOrThrow("slug"))
                val backupTs = bestTimestamp(c, listOf("updated_at", "created_at"))
                val existing = byId[id] ?: bySlug[slug]
                if (existing == null) {
                    val values = cursorRowToContentValues(c)
                    liveDb.insert("personas", null, values)
                    val inserted = LocalPersona(id, slug, backupTs)
                    byId[id] = inserted
                    bySlug[slug] = inserted
                } else if (backupTs > existing.ts) {
                    val slugOwner = bySlug[slug]
                    if (slugOwner != null && slugOwner.id != existing.id) continue
                    val values = cursorRowToContentValues(c)
                    values.remove("persona_id")
                    liveDb.update("personas", values, "persona_id = ?", arrayOf(existing.id))
                    val updated = LocalPersona(existing.id, slug, backupTs)
                    byId[existing.id] = updated
                    bySlug.remove(existing.slug)
                    bySlug[slug] = updated
                }
            }
        }
    }

    private fun mergeRoutineRuns(liveDb: SQLiteDatabase, backupDb: SQLiteDatabase) {
        val validRoutineIds = mutableSetOf<String>()
        liveDb.rawQuery("SELECT routine_id FROM routines", emptyArray()).use { c ->
            while (c.moveToNext()) validRoutineIds.add(c.getString(0))
        }
        val localTimestamps = mutableMapOf<String, String>()
        liveDb.rawQuery("SELECT run_id, run_at FROM routine_runs", emptyArray()).use { c ->
            while (c.moveToNext()) {
                localTimestamps[c.getString(0)] = c.getString(1).orEmpty()
            }
        }
        backupDb.rawQuery("SELECT * FROM routine_runs", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val routineId = c.getString(c.getColumnIndexOrThrow("routine_id"))
                if (routineId !in validRoutineIds) continue
                val runId = c.getString(c.getColumnIndexOrThrow("run_id"))
                val runAt = c.getString(c.getColumnIndexOrThrow("run_at")).orEmpty()
                val existingTs = localTimestamps[runId]
                val values = cursorRowToContentValues(c)
                if (existingTs == null) {
                    liveDb.insert("routine_runs", null, values)
                    localTimestamps[runId] = runAt
                } else if (runAt > existingTs) {
                    values.remove("run_id")
                    liveDb.update("routine_runs", values, "run_id = ?", arrayOf(runId))
                    localTimestamps[runId] = runAt
                }
            }
        }
    }

    private fun mergeMcpServers(
        liveDb: SQLiteDatabase,
        backupDb: SQLiteDatabase,
        skipServerIds: Set<String> = emptySet(),
        skipLowerNames: Set<String> = emptySet(),
    ) {
        data class LocalServer(val id: String, val lowerName: String, val ts: String, val vaultKeyRef: String?)
        val byId = mutableMapOf<String, LocalServer>()
        val byName = mutableMapOf<String, LocalServer>()
        liveDb.rawQuery("SELECT server_id, name, updated_at, created_at, vault_key_ref FROM mcp_servers", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val keyIdx = c.getColumnIndex("vault_key_ref")
                val entry = LocalServer(
                    id = c.getString(0),
                    lowerName = c.getString(1).trim().lowercase(),
                    ts = bestTimestamp(c, listOf("updated_at", "created_at")),
                    vaultKeyRef = if (keyIdx >= 0 && !c.isNull(keyIdx)) c.getString(keyIdx) else null,
                )
                byId[entry.id] = entry
                byName[entry.lowerName] = entry
            }
        }
        backupDb.rawQuery("SELECT * FROM mcp_servers", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(c.getColumnIndexOrThrow("server_id"))
                val name = c.getString(c.getColumnIndexOrThrow("name"))
                val lowerName = name.trim().lowercase()
                if (id in skipServerIds || lowerName in skipLowerNames) continue
                val backupTs = bestTimestamp(c, listOf("updated_at", "created_at"))
                val existing = byId[id] ?: byName[lowerName]
                if (existing == null) {
                    val values = cursorRowToContentValues(c)
                    liveDb.insert("mcp_servers", null, values)
                    val inserted = LocalServer(id, lowerName, backupTs, values.getAsString("vault_key_ref"))
                    byId[id] = inserted
                    byName[lowerName] = inserted
                } else if (backupTs > existing.ts) {
                    val nameOwner = byName[lowerName]
                    if (nameOwner != null && nameOwner.id != existing.id) continue
                    val values = cursorRowToContentValues(c)
                    values.remove("server_id")
                    val localKeyRef = existing.vaultKeyRef
                    if (!localKeyRef.isNullOrBlank() &&
                        mcpSecretVault != null &&
                        runCatching { mcpSecretVault?.loadSecret(localKeyRef) != null }.getOrDefault(false)
                    ) {
                        values.put("vault_key_ref", localKeyRef)
                    }
                    liveDb.update("mcp_servers", values, "server_id = ?", arrayOf(existing.id))
                    val updated = LocalServer(existing.id, lowerName, backupTs, values.getAsString("vault_key_ref"))
                    byId[existing.id] = updated
                    byName.remove(existing.lowerName)
                    byName[lowerName] = updated
                }
            }
        }
    }

    private fun mergeConversationsAndMessages(liveDb: SQLiteDatabase, backupDb: SQLiteDatabase) {
        if (!tableExists(backupDb, "conversations")) return
        val localTimestamps = mutableMapOf<String, String>()
        liveDb.rawQuery("SELECT conversation_id, updated_at FROM conversations", emptyArray()).use { c ->
            while (c.moveToNext()) {
                localTimestamps[c.getString(0)] = c.getString(1).orEmpty()
            }
        }

        val conversationsToCopyMessages = mutableListOf<String>()
        backupDb.rawQuery("SELECT * FROM conversations", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val convId = c.getString(c.getColumnIndexOrThrow("conversation_id"))
                val backupUpdated = c.getString(c.getColumnIndexOrThrow("updated_at")).orEmpty()
                val localUpdated = localTimestamps[convId]
                if (localUpdated == null) {
                    val values = cursorRowToContentValues(c)
                    liveDb.insert("conversations", null, values)
                    conversationsToCopyMessages.add(convId)
                } else if (backupUpdated > localUpdated) {
                    val values = cursorRowToContentValues(c)
                    values.remove("conversation_id")
                    liveDb.update("conversations", values, "conversation_id = ?", arrayOf(convId))
                    conversationsToCopyMessages.add(convId)
                }
            }
        }

        if (tableExists(backupDb, "messages")) {
            for (convId in conversationsToCopyMessages) {
                liveDb.delete("messages", "conversation_id = ?", arrayOf(convId))
                backupDb.rawQuery(
                    "SELECT conversation_id, seq, role, content_markdown, metadata_json, created_at FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
                    arrayOf(convId),
                ).use { mc ->
                    while (mc.moveToNext()) {
                        val values = ContentValues().apply {
                            put("conversation_id", mc.getString(0))
                            put("seq", mc.getInt(1))
                            put("role", mc.getString(2))
                            put("content_markdown", mc.getString(3))
                            put("metadata_json", mc.getString(4))
                            put("created_at", mc.getString(5))
                        }
                        liveDb.insert("messages", null, values)
                    }
                }
            }
        }
    }

    private fun readAllLocalPermissionRuleRowsLocked(): List<ContentValues> {
        val db = dbHelper.readableDatabase
        if (!tableExists(db, "permission_rules")) return emptyList()
        val rows = mutableListOf<ContentValues>()
        db.rawQuery("SELECT * FROM permission_rules", emptyArray()).use { c ->
            while (c.moveToNext()) {
                rows.add(cursorRowToContentValues(c))
            }
        }
        return rows
    }

    private fun replacePermissionRulesLocked(liveDb: SQLiteDatabase, rows: List<ContentValues>) {
        if (!tableExists(liveDb, "permission_rules")) return
        liveDb.transaction {
            delete("permission_rules", null, null)
            for (row in rows) {
                insert("permission_rules", null, row)
            }
        }
    }

    private data class LocalMcpServerSnapshot(
        val serverId: String,
        val lowerName: String,
        val transport: String,
        val endpointUrl: String?,
        val command: String?,
        val argsJson: String,
        val enabled: Boolean,
        val row: ContentValues,
    )

    private data class ComputedSecurityDiff(
        val diff: BackupSecurityDiff,
        val flaggedMcpServerIds: Set<String>,
        val flaggedMcpServerLowerNames: Set<String>,
        val ntfyServerUrlChanged: Boolean = false,
        val webdavServerUrlChanged: Boolean = false,
        val s3EndpointChanged: Boolean = false,
    )

    private fun readAllLocalMcpServerRowsLocked(): List<LocalMcpServerSnapshot> {
        val db = dbHelper.readableDatabase
        if (!tableExists(db, "mcp_servers")) return emptyList()
        val rows = mutableListOf<LocalMcpServerSnapshot>()
        db.rawQuery("SELECT * FROM mcp_servers", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val values = cursorRowToContentValues(c)
                val serverId = values.getAsString("server_id").orEmpty()
                val name = values.getAsString("name").orEmpty()
                val transport = values.getAsString("transport").orEmpty()
                val endpointUrl = values.getAsString("endpoint_url")
                val command = values.getAsString("command")
                val argsJson = values.getAsString("args_json") ?: "[]"
                val enabled = (values.getAsLong("enabled") ?: 0L) != 0L
                rows.add(
                    LocalMcpServerSnapshot(
                        serverId = serverId,
                        lowerName = name.trim().lowercase(),
                        transport = transport.trim().lowercase(),
                        endpointUrl = endpointUrl?.trim()?.ifEmpty { null },
                        command = command?.trim()?.ifEmpty { null },
                        argsJson = argsJson.trim().ifEmpty { "[]" },
                        enabled = enabled,
                        row = values,
                    ),
                )
            }
        }
        return rows
    }

    private fun skipWideningMcpServersAfterOverwriteLocked(
        liveDb: SQLiteDatabase,
        flaggedServerIds: Set<String>,
        flaggedLowerNames: Set<String>,
        localServers: List<LocalMcpServerSnapshot>,
    ) {
        if ((flaggedServerIds.isEmpty() && flaggedLowerNames.isEmpty()) || !tableExists(liveDb, "mcp_servers")) {
            return
        }
        val localById = localServers.associateBy { it.serverId }
        val localByLowerName = localServers.associateBy { it.lowerName }
        liveDb.transaction {
            for (id in flaggedServerIds) {
                delete("mcp_servers", "server_id = ?", arrayOf(id))
            }
            for (lowerName in flaggedLowerNames) {
                delete("mcp_servers", "LOWER(name) = ?", arrayOf(lowerName))
            }
            val restoredIds = mutableSetOf<String>()
            val candidates = buildList {
                flaggedServerIds.forEach { id -> localById[id]?.let { add(it) } }
                flaggedLowerNames.forEach { ln -> localByLowerName[ln]?.let { add(it) } }
            }
            for (local in candidates) {
                if (!restoredIds.add(local.serverId)) continue
                val conflict = rawQuery(
                    "SELECT 1 FROM mcp_servers WHERE server_id = ? OR LOWER(name) = ? LIMIT 1",
                    arrayOf(local.serverId, local.lowerName),
                ).use { it.moveToFirst() }
                if (!conflict) {
                    insert("mcp_servers", null, local.row)
                }
            }
        }
    }

    private fun hasNonEmptyJsonStringList(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "[]") return false
        return runCatching { json.decodeFromString<List<String>>(trimmed).isNotEmpty() }
            .getOrDefault(true)
    }

    private fun computeSecurityDiffLocked(
        stagedDbFile: File,
        portablePrefs: PortablePreferences,
        localAllowRuleRows: List<ContentValues>,
        localMcpServers: List<LocalMcpServerSnapshot>,
        localToolGroups: Set<PhoneToolGroup>,
    ): ComputedSecurityDiff {
        val localAllowSet = localAllowRuleRows
            .filter { it.getAsString("decision") == "allow" }
            .mapNotNull { row ->
                val scope = row.getAsString("scope")?.trim().orEmpty()
                val tool = row.getAsString("tool_name")?.trim().orEmpty()
                if (scope.isNotEmpty() && tool.isNotEmpty()) scope to tool else null
            }
            .toSet()

        val localMcpById = localMcpServers.associateBy { it.serverId }
        val localMcpByLowerName = localMcpServers.associateBy { it.lowerName }

        val addedAllowRules = linkedSetOf<String>()
        val addedMcpServers = linkedSetOf<String>()
        val flaggedMcpServerIds = linkedSetOf<String>()
        val flaggedMcpServerLowerNames = linkedSetOf<String>()

        SQLiteDatabase.openDatabase(
            stagedDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { backupDb ->
            if (tableExists(backupDb, "permission_rules")) {
                backupDb.rawQuery(
                    "SELECT scope, tool_name, decision FROM permission_rules WHERE decision = 'allow'",
                    emptyArray(),
                ).use { c ->
                    while (c.moveToNext()) {
                        val scope = c.getString(0)?.trim().orEmpty()
                        val tool = c.getString(1)?.trim().orEmpty()
                        if (scope.isNotEmpty() && tool.isNotEmpty() && (scope to tool) !in localAllowSet) {
                            addedAllowRules.add(tool)
                        }
                    }
                }
            }
            if (tableExists(backupDb, "mcp_servers")) {
                backupDb.rawQuery(
                    """
                    SELECT server_id, name, transport, endpoint_url, command, args_json,
                           header_keys_json, env_keys_json, vault_key_ref, enabled
                    FROM mcp_servers
                    ORDER BY name COLLATE NOCASE ASC
                    """.trimIndent(),
                    emptyArray(),
                ).use { c ->
                    while (c.moveToNext()) {
                        val serverId = c.getString(0).orEmpty()
                        val name = c.getString(1)?.trim().orEmpty()
                        val lowerName = name.lowercase()
                        val transport = c.getString(2)?.trim()?.lowercase().orEmpty()
                        val endpointUrl = if (c.isNull(3)) null else c.getString(3)?.trim()?.ifEmpty { null }
                        val command = if (c.isNull(4)) null else c.getString(4)?.trim()?.ifEmpty { null }
                        val argsJson = if (c.isNull(5)) "[]" else c.getString(5)?.trim()?.ifEmpty { "[]" } ?: "[]"
                        val headerKeysJson = if (c.isNull(6)) null else c.getString(6)
                        val envKeysJson = if (c.isNull(7)) null else c.getString(7)
                        val vaultKeyRef = if (c.isNull(8)) null else c.getString(8)
                        val enabled = c.getInt(9) != 0

                        if (!enabled) continue
                        val isStdio = transport == "stdio"
                        val isCredentialBearing = !vaultKeyRef.isNullOrBlank() ||
                            hasNonEmptyJsonStringList(headerKeysJson) ||
                            hasNonEmptyJsonStringList(envKeysJson)
                        if (!isStdio && !isCredentialBearing) continue

                        val localMatch = localMcpById[serverId] ?: localMcpByLowerName[lowerName]
                        val alreadyArmedIdentically = localMatch != null &&
                            localMatch.enabled &&
                            localMatch.transport == transport &&
                            localMatch.command == command &&
                            localMatch.argsJson == argsJson &&
                            localMatch.endpointUrl == endpointUrl
                        if (!alreadyArmedIdentically) {
                            addedMcpServers.add(name.ifEmpty { serverId })
                            if (serverId.isNotEmpty()) flaggedMcpServerIds.add(serverId)
                            if (lowerName.isNotEmpty()) flaggedMcpServerLowerNames.add(lowerName)
                        }
                    }
                }
            }
        }

        val backupGroups = portablePrefs.enabledToolGroups
            .mapNotNull { key -> PhoneToolGroup.entries.firstOrNull { it.storageKey == key } }
            .toSet()
        val addedToolGroups = (backupGroups - localToolGroups).sortedBy { it.ordinal }

        val changedEndpoints = mutableListOf<String>()
        val defaultNtfyUrl = normalizeEndpointUrl(AgyntPreferences.DEFAULT_NTFY_SERVER_URL)
        val localNtfyUrl = normalizeEndpointUrl(
            preferences.ntfyServerUrl.value.ifBlank { AgyntPreferences.DEFAULT_NTFY_SERVER_URL },
        )
        val backupNtfyUrl = normalizeEndpointUrl(
            portablePrefs.ntfyServerUrl.ifBlank { AgyntPreferences.DEFAULT_NTFY_SERVER_URL },
        )
        val rawNtfyUrlChanged = backupNtfyUrl != localNtfyUrl
        val ntfyUrlWidening = rawNtfyUrlChanged && (portablePrefs.ntfyEnabled || backupNtfyUrl != defaultNtfyUrl)
        val ntfyEnableWidening = portablePrefs.ntfyEnabled && !preferences.ntfyEnabled.value
        if (ntfyUrlWidening || ntfyEnableWidening) {
            val displayUrl = portablePrefs.ntfyServerUrl.trim().trimEnd('/').ifEmpty {
                AgyntPreferences.DEFAULT_NTFY_SERVER_URL
            }
            val label = when {
                ntfyUrlWidening && ntfyEnableWidening -> "ntfy server: $displayUrl (push enabled)"
                ntfyUrlWidening -> "ntfy server: $displayUrl"
                else -> "ntfy push enabled ($displayUrl)"
            }
            changedEndpoints.add(label)
        }

        val localWebdavUrl = normalizeEndpointUrl(preferences.webdavServerUrl.value)
        val backupWebdavUrl = normalizeEndpointUrl(portablePrefs.webdavServerUrl)
        val rawWebdavUrlChanged = backupWebdavUrl != localWebdavUrl
        val webdavUrlWidening = backupWebdavUrl.isNotEmpty() && rawWebdavUrlChanged
        val backupProviderType = CloudBackupProviderType.fromStorage(portablePrefs.backupProvider)
        val webdavAutoSyncWidening = backupProviderType == CloudBackupProviderType.WEBDAV &&
            portablePrefs.webdavAutoSyncEnabled && !preferences.webdavAutoSyncEnabled.value
        if (webdavUrlWidening || webdavAutoSyncWidening) {
            val displayUrl = portablePrefs.webdavServerUrl.trim().trimEnd('/')
                .ifEmpty { preferences.webdavServerUrl.value.trim().trimEnd('/') }
            val label = when {
                webdavUrlWidening && webdavAutoSyncWidening -> "WebDAV server: $displayUrl (auto-sync enabled)"
                webdavUrlWidening -> "WebDAV server: $displayUrl"
                displayUrl.isNotEmpty() -> "WebDAV auto-sync enabled ($displayUrl)"
                else -> "WebDAV auto-sync enabled"
            }
            changedEndpoints.add(label)
        }

        val localS3Endpoint = normalizeEndpointUrl(preferences.s3EndpointUrl.value)
        val backupS3Endpoint = normalizeEndpointUrl(portablePrefs.s3EndpointUrl)
        val localS3Bucket = preferences.s3Bucket.value.trim()
        val backupS3Bucket = portablePrefs.s3Bucket.trim()
        val rawS3EndpointChanged = backupS3Endpoint != localS3Endpoint || backupS3Bucket != localS3Bucket
        val s3UrlWidening = backupS3Endpoint.isNotEmpty() && rawS3EndpointChanged
        val s3AutoSyncWidening = backupProviderType == CloudBackupProviderType.S3 &&
            portablePrefs.webdavAutoSyncEnabled && !preferences.webdavAutoSyncEnabled.value
        if (s3UrlWidening || s3AutoSyncWidening) {
            val displayEndpoint = portablePrefs.s3EndpointUrl.trim().trimEnd('/')
                .ifEmpty { preferences.s3EndpointUrl.value.trim().trimEnd('/') }
            val displayBucket = backupS3Bucket.ifEmpty { localS3Bucket }
            val targetDesc = if (displayBucket.isNotEmpty()) "$displayEndpoint/$displayBucket" else displayEndpoint
            val label = when {
                s3UrlWidening && s3AutoSyncWidening -> "S3 endpoint: $targetDesc (auto-sync enabled)"
                s3UrlWidening -> "S3 endpoint: $targetDesc"
                targetDesc.isNotEmpty() -> "S3 auto-sync enabled ($targetDesc)"
                else -> "S3 auto-sync enabled"
            }
            changedEndpoints.add(label)
        }

        return ComputedSecurityDiff(
            diff = BackupSecurityDiff(
                isLegacyMemoryZip = false,
                addedAllowRules = addedAllowRules.toList().sorted(),
                addedToolGroups = addedToolGroups,
                addedMcpServers = addedMcpServers.toList(),
                changedEndpoints = changedEndpoints,
            ),
            flaggedMcpServerIds = flaggedMcpServerIds,
            flaggedMcpServerLowerNames = flaggedMcpServerLowerNames,
            ntfyServerUrlChanged = rawNtfyUrlChanged,
            webdavServerUrlChanged = rawWebdavUrlChanged,
            s3EndpointChanged = rawS3EndpointChanged,
        )
    }

    private fun normalizeEndpointUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        return parsed.toString().trimEnd('/')
    }

    private fun mergeTableByTimestamp(
        liveDb: SQLiteDatabase,
        backupDb: SQLiteDatabase,
        table: String,
        pkColumn: String,
        timestampColumns: List<String>,
        preserveLocalColumnIfPresent: String? = null,
    ) {
        val safeTable = requireAllowedTable(table)
        val safePk = requireSafeColumn(pkColumn)
        val safeTimestamps = timestampColumns.map { requireSafeColumn(it) }
        val safePreserve = preserveLocalColumnIfPresent?.let { requireSafeColumn(it) }
        if (!tableExists(backupDb, safeTable)) return
        val localInfo = mutableMapOf<String, Pair<String, String?>>()
        val selectCols = buildString {
            append(safePk)
            for (col in safeTimestamps) append(", ").append(col)
            if (safePreserve != null) append(", ").append(safePreserve)
        }
        liveDb.rawQuery("SELECT $selectCols FROM $safeTable", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val pk = c.getString(0)
                val ts = bestTimestamp(c, safeTimestamps)
                val preserved = safePreserve?.let { col ->
                    val idx = c.getColumnIndex(col)
                    if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null
                }
                localInfo[pk] = ts to preserved
            }
        }

        backupDb.rawQuery("SELECT * FROM $safeTable", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val pk = c.getString(c.getColumnIndexOrThrow(safePk))
                val backupTs = bestTimestamp(c, safeTimestamps)
                val existing = localInfo[pk]
                if (existing == null) {
                    val values = cursorRowToContentValues(c)
                    liveDb.insert(safeTable, null, values)
                } else if (backupTs > existing.first) {
                    val values = cursorRowToContentValues(c)
                    val localKeyRef = existing.second
                    if (safePreserve != null && !localKeyRef.isNullOrBlank()) {
                        // Keep working local vault key ref if this device already has a key for this host
                        if (runCatching { sshKeyVault.loadKey(localKeyRef) != null }.getOrDefault(false)) {
                            values.put(safePreserve, localKeyRef)
                        }
                    }
                    values.remove(safePk)
                    liveDb.update(safeTable, values, "$safePk = ?", arrayOf(pk))
                }
            }
        }
    }

    private fun applyWorkspaceFilesLocked(
        stagedWorkspaceDir: File,
        extractedEntryTimes: Map<String, Long>,
        mode: RestoreMode,
    ): Pair<Int, Boolean> {
        val liveRoot = workspaceManager.workspaceDir.canonicalFile
        liveRoot.mkdirs()

        if (mode == RestoreMode.OVERWRITE) {
            // Remove existing workspace files except excluded attachment staging folders.
            liveRoot.listFiles()?.forEach { child ->
                if (!Files.isSymbolicLink(child.toPath()) && child.name !in EXCLUDED_WORKSPACE_DIRS) {
                    child.deleteRecursively()
                }
            }
        }

        var count = 0
        var restoredSoul = false
        if (stagedWorkspaceDir.isDirectory) {
            val stagedRootPath = stagedWorkspaceDir.canonicalFile.toPath().normalize()
            stagedWorkspaceDir.walkTopDown()
                .onEnter { dir ->
                    if (dir == stagedWorkspaceDir) return@onEnter true
                    !Files.isSymbolicLink(dir.toPath()) &&
                        runCatching { dir.canonicalFile.toPath().normalize().startsWith(stagedRootPath) }.getOrDefault(false)
                }
                .forEach { file ->
                    if (file == stagedWorkspaceDir || Files.isSymbolicLink(file.toPath()) || !file.isFile) return@forEach
                    val canonicalFilePath = runCatching { file.canonicalFile.toPath().normalize() }.getOrNull() ?: return@forEach
                    if (!canonicalFilePath.startsWith(stagedRootPath)) return@forEach
                    val rel = stagedRootPath.relativize(canonicalFilePath).toString().replace('\\', '/')
                    if (rel.substringBefore('/') in EXCLUDED_WORKSPACE_DIRS) return@forEach
                    val entryName = "${BackupManifest.WORKSPACE_PREFIX}$rel"
                    val entryTimeMs = extractedEntryTimes[entryName] ?: file.lastModified()
                    val liveTarget = resolveSafeChild(liveRoot, rel)

                    if (mode == RestoreMode.MERGE && liveTarget.isFile && entryTimeMs > 0L && liveTarget.lastModified() >= entryTimeMs) {
                        return@forEach
                    }
                    liveTarget.parentFile?.mkdirs()
                    file.copyTo(liveTarget, overwrite = true)
                    if (entryTimeMs > 0L) {
                        liveTarget.setLastModified(entryTimeMs)
                    }
                    if (rel.equals("SOUL.md", ignoreCase = true)) {
                        restoredSoul = true
                    }
                    count++
                }
        }
        workspaceManager.seedIfMissing()
        return count to restoredSoul
    }

    private fun findMcpServersMissingCredentialsLocked(): List<String> {
        val vault = mcpSecretVault ?: return emptyList()
        val db = dbHelper.readableDatabase
        if (!tableExists(db, "mcp_servers")) return emptyList()
        val missing = mutableListOf<String>()
        db.rawQuery(
            "SELECT name, enabled, vault_key_ref, header_keys_json, env_keys_json FROM mcp_servers ORDER BY name COLLATE NOCASE ASC",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)
                val enabled = c.getInt(1) != 0
                if (!enabled) continue
                val keyRef = if (c.isNull(2)) null else c.getString(2)
                val headerKeys = c.getString(3).orEmpty().trim()
                val envKeys = c.getString(4).orEmpty().trim()
                val expectsSecret = !keyRef.isNullOrBlank() ||
                    (headerKeys.isNotEmpty() && headerKeys != "[]") ||
                    (envKeys.isNotEmpty() && envKeys != "[]")
                if (expectsSecret) {
                    val hasSecret = !keyRef.isNullOrBlank() &&
                        runCatching { vault.loadSecret(keyRef) != null }.getOrDefault(false)
                    if (!hasSecret) {
                        missing.add(name)
                    }
                }
            }
        }
        return missing
    }

    private fun findHostsMissingVaultKeysLocked(): List<String> {
        val db = dbHelper.readableDatabase
        val missing = mutableListOf<String>()
        db.rawQuery(
            "SELECT label, hostname, auth_type, vault_key_ref FROM remote_hosts ORDER BY label COLLATE NOCASE ASC",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val label = c.getString(0).ifBlank { c.getString(1) }
                val authType = c.getString(2)
                val keyRef = if (c.isNull(3)) null else c.getString(3)
                if (authType != RemoteHostRecord.AUTH_TAILSCALE_SSH) {
                    val hasKey = !keyRef.isNullOrBlank() &&
                        runCatching { sshKeyVault.loadKey(keyRef) != null }.getOrDefault(false)
                    if (!hasKey) {
                        missing.add(label)
                    }
                }
            }
        }
        return missing
    }

    private fun pruneSnapshotsLocked() {
        val existing = listSnapshots()
        if (existing.size <= MAX_SNAPSHOTS) return
        for (old in existing.drop(MAX_SNAPSHOTS)) {
            File(snapshotsDir, old.fileName).delete()
        }
    }

    private fun parseSnapshotMetadata(file: File): SnapshotMetadata? {
        val stripped = file.name.removePrefix(SNAPSHOT_PREFIX).removeSuffix(".zip")
        val sep = stripped.indexOf('_')
        val ts = if (sep > 0) stripped.substring(0, sep).toLongOrNull() else stripped.toLongOrNull()
        val tail = if (sep > 0 && sep + 1 < stripped.length) stripped.substring(sep + 1) else "pre-restore"
        val tailParts = tail.split('_', limit = 2)
        val reason = if (tailParts.size == 2 && tailParts[0].length == 6 && tailParts[0].all { it in '0'..'9' || it in 'a'..'f' }) {
            tailParts[1]
        } else {
            tail
        }
        return SnapshotMetadata(
            id = file.name,
            fileName = file.name,
            createdAtMs = ts ?: file.lastModified(),
            sizeBytes = file.length(),
            reason = reason,
        )
    }

    private fun verifySqliteIntegrity(dbFile: File) {
        if (!dbFile.isFile || dbFile.length() < 100L) {
            throw BackupValidationException("Backup database file is empty or invalid.")
        }
        try {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery("PRAGMA integrity_check", null).use { c ->
                    if (!c.moveToFirst() || !c.getString(0).equals("ok", ignoreCase = true)) {
                        throw BackupValidationException("Backup database failed SQLite integrity check.")
                    }
                }
                if (!tableExists(db, "conversations") || !tableExists(db, "remote_hosts")) {
                    throw BackupValidationException("Backup database is missing required Agynt tables.")
                }
            }
        } catch (e: BackupValidationException) {
            throw e
        } catch (e: Throwable) {
            throw BackupValidationException("Backup database could not be opened: ${e.message}", e)
        }
    }

    private fun extractZipSafely(
        zipBytes: ByteArray,
        targetDir: File,
        maxTotalBytes: Long,
        perFileLimitProvider: (String) -> Long,
    ): Map<String, Long> {
        val extractedTimes = linkedMapOf<String, Long>()
        var totalBytes = 0L
        var entryCount = 0
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(ByteArrayInputStream(zipBytes).buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw BackupValidationException("Backup archive exceeds maximum file count ($MAX_ZIP_ENTRIES).")
                }
                val normalized = normalizeArchiveEntryPath(entry.name)
                if (entry.isDirectory) {
                    val dir = resolveSafeChild(targetDir, normalized)
                    dir.mkdirs()
                    zis.closeEntry()
                    continue
                }
                val targetFile = resolveSafeChild(targetDir, normalized)
                targetFile.parentFile?.mkdirs()

                val fileLimit = perFileLimitProvider(normalized)
                if (entry.size > fileLimit) {
                    throw BackupValidationException("Backup archive entry exceeds safety size limit: $normalized")
                }
                var fileBytes = 0L
                targetFile.outputStream().buffered().use { out ->
                    while (true) {
                        val n = zis.read(buffer)
                        if (n <= 0) break
                        totalBytes += n
                        fileBytes += n
                        if (totalBytes > maxTotalBytes || fileBytes > fileLimit) {
                            throw BackupValidationException("Backup archive exceeds safety size limits.")
                        }
                        out.write(buffer, 0, n)
                    }
                }
                val entryTime = entry.time.takeIf { it > 0L } ?: 0L
                if (entryTime > 0L) {
                    targetFile.setLastModified(entryTime)
                }
                extractedTimes[normalized] = entryTime
                zis.closeEntry()
            }
        }
        return extractedTimes
    }

    private fun zipContainsEntry(zipBytes: ByteArray, targetEntry: String): Boolean {
        return runCatching {
            var count = 0
            ZipInputStream(ByteArrayInputStream(zipBytes).buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: return false
                    count++
                    if (count > MAX_ZIP_ENTRIES) return false
                    if (entry.name.trim('/') == targetEntry) return true
                    zis.closeEntry()
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun normalizeArchiveEntryPath(raw: String): String {
        val cleaned = raw.replace('\\', '/').trim()
        if (cleaned.isEmpty() || cleaned.startsWith("/")) {
            throw BackupValidationException("Invalid archive path rejected: $raw")
        }
        val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) {
            throw BackupValidationException("Path traversal rejected in archive: $raw")
        }
        return parts.joinToString("/")
    }

    private fun resolveSafeChild(root: File, relativePath: String): File {
        val normalized = normalizeArchiveEntryPath(relativePath)
        val rootPath = root.canonicalFile.toPath().normalize()
        val targetPath = rootPath.resolve(normalized).normalize()
        if (!targetPath.startsWith(rootPath)) {
            throw BackupValidationException("Archive path escapes root directory: $relativePath")
        }
        var cursor = rootPath
        for (part in rootPath.relativize(targetPath)) {
            cursor = cursor.resolve(part)
            if (Files.isSymbolicLink(cursor)) {
                throw BackupValidationException("Refusing to traverse symlink: $cursor")
            }
        }
        return targetPath.toFile()
    }

    private fun putZipBytes(zos: ZipOutputStream, name: String, bytes: ByteArray, timeMs: Long) {
        val entry = ZipEntry(name).apply { time = timeMs }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun putZipFile(
        zos: ZipOutputStream,
        name: String,
        file: File,
        timeMs: Long,
        expectedRootPath: Path? = null,
    ) {
        val entry = ZipEntry(name).apply { time = timeMs }
        zos.putNextEntry(entry)
        val input = if (expectedRootPath != null) {
            openRegularFileNoFollow(file, expectedRootPath)
        } else {
            file.inputStream()
        }
        input.buffered().use { it.copyTo(zos) }
        zos.closeEntry()
    }

    private fun openRegularFileNoFollow(file: File, expectedRootPath: Path): InputStream {
        val path = file.toPath()
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Refusing to read non-regular or symlinked workspace file: $file")
        }
        val canonicalPath = file.canonicalFile.toPath().normalize()
        if (!canonicalPath.startsWith(expectedRootPath)) {
            throw IOException("Refusing to read workspace file outside root: $file")
        }
        return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw BackupValidationException("Backup file exceeds safety size limit (${maxBytes / (1024 * 1024)} MiB).")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal fun queryCount(db: SQLiteDatabase, table: String): Int {
        val safeTable = requireAllowedTable(table)
        if (!tableExists(db, safeTable)) return 0
        return db.rawQuery("SELECT COUNT(*) FROM $safeTable", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean {
        val safeTable = requireAllowedTable(table)
        return db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            arrayOf(safeTable),
        ).use { c -> c.moveToFirst() }
    }

    internal fun requireAllowedTable(table: String): String {
        if (table !in ALLOWED_BACKUP_TABLES) {
            throw BackupValidationException("Disallowed SQL table name in backup operation: $table")
        }
        return table
    }

    private fun requireSafeColumn(col: String): String {
        if (!SAFE_SQL_IDENTIFIER.matches(col)) {
            throw BackupValidationException("Disallowed SQL column name in backup operation: $col")
        }
        return col
    }

    private fun bestTimestamp(cursor: Cursor, columns: List<String>): String {
        for (col in columns) {
            val idx = cursor.getColumnIndex(col)
            if (idx >= 0 && !cursor.isNull(idx)) {
                val value = cursor.getString(idx)
                if (!value.isNullOrBlank()) return value
            }
        }
        return ""
    }

    private fun cursorRowToContentValues(cursor: Cursor): ContentValues {
        val values = ContentValues()
        for (i in 0 until cursor.columnCount) {
            val name = cursor.getColumnName(i)
            when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> values.putNull(name)
                Cursor.FIELD_TYPE_INTEGER -> values.put(name, cursor.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> values.put(name, cursor.getDouble(i))
                Cursor.FIELD_TYPE_STRING -> values.put(name, cursor.getString(i))
                Cursor.FIELD_TYPE_BLOB -> values.put(name, cursor.getBlob(i))
            }
        }
        return values
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(file: File, expectedRootPath: Path? = null): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        val inputStream = if (expectedRootPath != null) {
            openRegularFileNoFollow(file, expectedRootPath)
        } else {
            file.inputStream()
        }
        inputStream.buffered().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_SNAPSHOTS = 3
        const val SNAPSHOTS_DIR_NAME = "backup_snapshots"
        private const val SNAPSHOT_PREFIX = "snapshot_"
        const val MAX_ARCHIVE_COMPRESSED_BYTES = 100L * 1024 * 1024
        const val MAX_ARCHIVE_UNCOMPRESSED_BYTES = 100L * 1024 * 1024
        const val MAX_DB_BYTES = 64L * 1024 * 1024
        const val MAX_METADATA_BYTES = 4L * 1024 * 1024
        const val MAX_ZIP_ENTRIES = 2_000
        private val EXCLUDED_WORKSPACE_DIRS = setOf(
            AttachmentStagingManager.INCOMING_DIR_NAME,
            ShareAttachmentIngestor.SHARED_DIR_NAME,
        )
        internal val ALLOWED_BACKUP_TABLES = setOf(
            "remote_hosts",
            "pinned_projects",
            "personas",
            "conversations",
            "messages",
            "composer_drafts",
            "permission_rules",
            "routines",
            "routine_runs",
            "inbox_items",
            "reminders",
            "share_inbox",
            "mcp_servers",
        )
        private val SAFE_SQL_IDENTIFIER = Regex("^[a-z_][a-z0-9_]{0,63}$")
    }
}
