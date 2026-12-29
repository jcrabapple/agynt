package us.snakepit.agynt.backup

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.security.SshKeyVault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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
        val fileName = "${SNAPSHOT_PREFIX}${nowMs}_${safeReason}.zip"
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
        val bytes = file.readBytes()
        restoreFullWorkspaceZipLocked(
            zipBytes = bytes,
            mode = RestoreMode.OVERWRITE,
            createSnapshot = false,
            snapshotReason = "rollback",
        )
    }

    fun restoreFromStream(
        inputStream: InputStream,
        passphrase: String?,
        mode: RestoreMode,
    ): RestoreResult {
        val raw = readBoundedBytes(inputStream, MAX_ARCHIVE_COMPRESSED_BYTES)
        return restoreFromBytes(raw, passphrase, mode)
    }

    fun restoreFromBytes(
        rawBytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
    ): RestoreResult = synchronized(lock) {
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
                )
            }
            BackupCrypto.isZipArchive(rawBytes) -> {
                if (zipContainsEntry(rawBytes, BackupManifest.ENTRY_MANIFEST)) {
                    restoreFullWorkspaceZipLocked(
                        zipBytes = rawBytes,
                        mode = mode,
                        createSnapshot = true,
                        snapshotReason = "restore",
                    )
                } else {
                    restoreLegacyMemoryZipLocked(rawBytes, mode)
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
            val workspaceFiles = mutableListOf<Pair<String, File>>()
            workspaceRoot.walkTopDown().forEach { file ->
                if (file == workspaceRoot || Files.isSymbolicLink(file.toPath())) return@forEach
                if (file.isFile) {
                    val rel = workspaceRoot.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                    if (!rel.startsWith(".")) {
                        workspaceFiles.add(rel to file)
                    }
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
                checksums[entryName] = sha256Hex(file)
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
                    putZipFile(zos, "${BackupManifest.WORKSPACE_PREFIX}$rel", file, file.lastModified())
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
        try {
            db.execSQL("VACUUM INTO '$escapedPath'")
            if (targetFile.isFile && targetFile.length() > 0L) return
        } catch (_: SQLiteException) {
            // Fallback for older SQLite builds (< 3.27.0) where VACUUM INTO is unavailable.
            if (targetFile.exists()) targetFile.delete()
        }
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { }
        val liveDbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        if (!liveDbFile.isFile) {
            throw IOException("Live database file not found.")
        }
        liveDbFile.copyTo(targetFile, overwrite = true)
    }

    private fun restoreFullWorkspaceZipLocked(
        zipBytes: ByteArray,
        mode: RestoreMode,
        createSnapshot: Boolean,
        snapshotReason: String,
    ): RestoreResult {
        val stagingDir = Files.createTempDirectory("agynt_bak_stage_").toFile()
        try {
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

            // 5. All validation passed — now take a pre-restore safety snapshot before modifying live state!
            val snapshot = if (createSnapshot) createPreRestoreSnapshot(snapshotReason) else null

            // 6. Apply database restore
            when (mode) {
                RestoreMode.OVERWRITE -> replaceLiveDatabaseLocked(stagedDbFile)
                RestoreMode.MERGE -> mergeDatabaseLocked(stagedDbFile)
            }

            // 7. Apply workspace files restore
            val stagedWorkspaceDir = File(stagingDir, BackupManifest.WORKSPACE_PREFIX.trimEnd('/'))
            val restoredMemCount = applyWorkspaceFilesLocked(
                stagedWorkspaceDir = stagedWorkspaceDir,
                extractedEntryTimes = extractedEntries,
                mode = mode,
            )

            // 8. Apply portable preferences (never touches UnifiedPush tokens or quota cache)
            preferences.applyPortablePreferences(portablePrefs)

            // 9. Inspect restored remote_hosts for missing device-bound SSH keys
            val hostsNeedingKeys = findHostsMissingVaultKeysLocked()

            return RestoreResult(
                mode = mode,
                isLegacyMemoryZip = false,
                restoredMemoryFiles = restoredMemCount,
                stats = manifest.stats,
                hostsNeedingSshKeys = hostsNeedingKeys,
                snapshotCreated = snapshot,
            )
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

            for ((relPath, entryTimeMs) in extractedTimes) {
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
                restoredCount++
            }

            return RestoreResult(
                mode = mode,
                isLegacyMemoryZip = true,
                restoredMemoryFiles = restoredCount,
                stats = null,
                hostsNeedingSshKeys = emptyList(),
                snapshotCreated = snapshot,
            )
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun replaceLiveDatabaseLocked(stagedDbFile: File) {
        val liveDbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        liveDbFile.parentFile?.mkdirs()
        dbHelper.close()

        val walFile = File("${liveDbFile.absolutePath}-wal")
        val shmFile = File("${liveDbFile.absolutePath}-shm")
        if (walFile.exists()) walFile.delete()
        if (shmFile.exists()) shmFile.delete()

        val tempTarget = File.createTempFile(".agynt_db_restore_", ".db", liveDbFile.parentFile)
        try {
            stagedDbFile.copyTo(tempTarget, overwrite = true)
            if (!tempTarget.renameTo(liveDbFile)) {
                tempTarget.copyTo(liveDbFile, overwrite = true)
                tempTarget.delete()
            }
        } catch (t: Throwable) {
            tempTarget.delete()
            throw t
        }
        // Reopen via dbHelper so onConfigure / onUpgrade run cleanly
        dbHelper.writableDatabase.rawQuery("SELECT 1", null).use { }
    }

    private fun mergeDatabaseLocked(stagedDbFile: File) {
        val liveDb = dbHelper.writableDatabase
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
                // 3. conversations + messages (keep newer conversation and its messages)
                mergeConversationsAndMessages(liveDb, backupDb)
                // 4. composer_drafts
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "composer_drafts",
                    pkColumn = "conversation_id",
                    timestampColumns = listOf("updated_at"),
                )
                // 5. permission_rules
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "permission_rules",
                    pkColumn = "rule_id",
                    timestampColumns = listOf("created_at"),
                )
                // 6. routines
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "routines",
                    pkColumn = "routine_id",
                    timestampColumns = listOf("last_run_at", "created_at"),
                )
                // 7. inbox_items
                mergeTableByTimestamp(
                    liveDb = liveDb,
                    backupDb = backupDb,
                    table = "inbox_items",
                    pkColumn = "item_id",
                    timestampColumns = listOf("created_at"),
                )
                // 8. reminders (v2)
                if (tableExists(backupDb, "reminders")) {
                    mergeTableByTimestamp(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        table = "reminders",
                        pkColumn = "reminder_id",
                        timestampColumns = listOf("created_at"),
                    )
                }
                // 9. share_inbox (v2)
                if (tableExists(backupDb, "share_inbox")) {
                    mergeTableByTimestamp(
                        liveDb = liveDb,
                        backupDb = backupDb,
                        table = "share_inbox",
                        pkColumn = "share_id",
                        timestampColumns = listOf("created_at"),
                    )
                }
                liveDb.setTransactionSuccessful()
            } finally {
                liveDb.endTransaction()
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
                if (localUpdated == null || backupUpdated > localUpdated) {
                    val values = cursorRowToContentValues(c)
                    liveDb.insertWithOnConflict("conversations", null, values, SQLiteDatabase.CONFLICT_REPLACE)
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

    private fun mergeTableByTimestamp(
        liveDb: SQLiteDatabase,
        backupDb: SQLiteDatabase,
        table: String,
        pkColumn: String,
        timestampColumns: List<String>,
        preserveLocalColumnIfPresent: String? = null,
    ) {
        if (!tableExists(backupDb, table)) return
        val localInfo = mutableMapOf<String, Pair<String, String?>>()
        val selectCols = buildString {
            append(pkColumn)
            for (col in timestampColumns) append(", ").append(col)
            if (preserveLocalColumnIfPresent != null) append(", ").append(preserveLocalColumnIfPresent)
        }
        liveDb.rawQuery("SELECT $selectCols FROM $table", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val pk = c.getString(0)
                val ts = bestTimestamp(c, timestampColumns)
                val preserved = preserveLocalColumnIfPresent?.let { col ->
                    val idx = c.getColumnIndex(col)
                    if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null
                }
                localInfo[pk] = ts to preserved
            }
        }

        backupDb.rawQuery("SELECT * FROM $table", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val pk = c.getString(c.getColumnIndexOrThrow(pkColumn))
                val backupTs = bestTimestamp(c, timestampColumns)
                val existing = localInfo[pk]
                if (existing == null || backupTs > existing.first) {
                    val values = cursorRowToContentValues(c)
                    val localKeyRef = existing?.second
                    if (preserveLocalColumnIfPresent != null && !localKeyRef.isNullOrBlank()) {
                        // Keep working local vault key ref if this device already has a key for this host
                        if (runCatching { sshKeyVault.loadKey(localKeyRef) != null }.getOrDefault(false)) {
                            values.put(preserveLocalColumnIfPresent, localKeyRef)
                        }
                    }
                    liveDb.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
        }
    }

    private fun applyWorkspaceFilesLocked(
        stagedWorkspaceDir: File,
        extractedEntryTimes: Map<String, Long>,
        mode: RestoreMode,
    ): Int {
        val liveRoot = workspaceManager.workspaceDir.canonicalFile
        liveRoot.mkdirs()

        if (mode == RestoreMode.OVERWRITE) {
            // Remove existing files in workspace before writing backup files
            liveRoot.listFiles()?.forEach { child ->
                if (!Files.isSymbolicLink(child.toPath())) {
                    child.deleteRecursively()
                }
            }
        }

        var count = 0
        if (stagedWorkspaceDir.isDirectory) {
            stagedWorkspaceDir.walkTopDown().forEach { file ->
                if (file == stagedWorkspaceDir || !file.isFile) return@forEach
                val rel = stagedWorkspaceDir.toPath().relativize(file.toPath()).toString().replace('\\', '/')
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
                count++
            }
        }
        workspaceManager.seedIfMissing()
        return count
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
        val reason = if (sep > 0 && sep + 1 < stripped.length) stripped.substring(sep + 1) else "pre-restore"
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
            ZipInputStream(ByteArrayInputStream(zipBytes).buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: return false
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

    private fun putZipFile(zos: ZipOutputStream, name: String, file: File, timeMs: Long) {
        val entry = ZipEntry(name).apply { time = timeMs }
        zos.putNextEntry(entry)
        file.inputStream().buffered().use { it.copyTo(zos) }
        zos.closeEntry()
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

    private fun queryCount(db: SQLiteDatabase, table: String): Int {
        if (!tableExists(db, table)) return 0
        return db.rawQuery("SELECT COUNT(*) FROM $table", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean {
        return db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            arrayOf(table),
        ).use { c -> c.moveToFirst() }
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

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().buffered().use { input ->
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
    }
}
