package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor

data class RemoteHostRecord(
    val hostId: String,
    val label: String,
    val hostname: String,
    val port: Int = 22,
    val username: String,
    val authType: String, // ed25519_generated | imported_key | tailscale_ssh
    val vaultKeyRef: String? = null,
    val hostKeySha256: String? = null,
    val agyBinPath: String = "~/.local/bin/agy",
    val defaultWorkspace: String = "~",
    val agyVersion: String? = null,
    val lastVerifiedAt: String? = null,
    val shareMemoryByDefault: Boolean = true,
    val createdAt: String,
) {
    companion object {
        const val AUTH_ED25519_GENERATED = "ed25519_generated"
        const val AUTH_IMPORTED_KEY = "imported_key"
        const val AUTH_TAILSCALE_SSH = "tailscale_ssh"
    }
}

data class PinnedProjectRecord(
    val projectId: String,
    val targetType: String = TARGET_REMOTE_SSH,
    val hostId: String? = null,
    val label: String,
    val workspacePath: String,
    val defaultAgent: String? = null,
    val defaultModel: String? = null,
    val defaultAttachMode: String = ATTACH_ACP_DIRECT,
    val lastUsedAt: String,
) {
    companion object {
        const val TARGET_REMOTE_SSH = "remote_ssh"
        const val TARGET_CLOUD_REMOTE_AGENT = "cloud_remote_agent"
        const val ATTACH_ACP_DIRECT = "acp_direct"
        const val ATTACH_SERVER_DETACHED = "server_detached"
    }
}

/**
 * SQLite store for remote SSH host metadata and pinned workspaces.
 * Zero private keys or passphrases are ever stored here (those live in SshKeyVault).
 */
class RemoteHostStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun upsertHost(record: RemoteHostRecord) = withDbLock {
        val db = dbHelper.writableDatabase
        val updateValues = ContentValues().apply {
            put("label", record.label.trim())
            put("hostname", record.hostname.trim())
            put("port", record.port)
            put("username", record.username.trim())
            put("auth_type", record.authType)
            put("vault_key_ref", record.vaultKeyRef)
            put("host_key_sha256", record.hostKeySha256)
            put("agy_bin_path", record.agyBinPath)
            put("default_workspace", record.defaultWorkspace)
            put("agy_version", record.agyVersion)
            put("last_verified_at", record.lastVerifiedAt)
            put("share_memory_by_default", if (record.shareMemoryByDefault) 1 else 0)
            put("created_at", record.createdAt)
        }
        // Update in place first so SQLite CONFLICT_REPLACE does not fire ON DELETE CASCADE / SET NULL.
        db.beginTransaction()
        try {
            val updated = db.update("remote_hosts", updateValues, "host_id = ?", arrayOf(record.hostId))
            if (updated == 0) {
                val insertValues = ContentValues(updateValues).apply {
                    put("host_id", record.hostId)
                }
                db.insert("remote_hosts", null, insertValues)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getHost(hostId: String): RemoteHostRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM remote_hosts WHERE host_id = ? LIMIT 1", arrayOf(hostId)).use { c ->
            if (c.moveToFirst()) c.toRemoteHostRecord() else null
        }
    }

    fun listHosts(): List<RemoteHostRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<RemoteHostRecord>()
        db.rawQuery("SELECT * FROM remote_hosts ORDER BY label COLLATE NOCASE ASC", emptyArray()).use { c ->
            while (c.moveToNext()) out.add(c.toRemoteHostRecord())
        }
        out
    }

    fun updateHostFingerprint(hostId: String, sha256: String) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("host_key_sha256", sha256) }
        db.update("remote_hosts", values, "host_id = ?", arrayOf(hostId))
    }

    fun updateHostMemorySharing(hostId: String, enabled: Boolean) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("share_memory_by_default", if (enabled) 1 else 0) }
        db.update("remote_hosts", values, "host_id = ?", arrayOf(hostId))
    }

    fun updateHostVerification(
        hostId: String,
        hostKeySha256: String?,
        agyBinPath: String?,
        agyVersion: String?,
        verifiedAt: String = ConversationStore.nowIso(),
    ) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            if (!hostKeySha256.isNullOrBlank()) put("host_key_sha256", hostKeySha256)
            if (!agyBinPath.isNullOrBlank()) put("agy_bin_path", agyBinPath)
            if (!agyVersion.isNullOrBlank()) put("agy_version", agyVersion)
            put("last_verified_at", verifiedAt)
        }
        db.update("remote_hosts", values, "host_id = ?", arrayOf(hostId))
    }

    fun deleteHost(hostId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("remote_hosts", "host_id = ?", arrayOf(hostId)) > 0
    }

    fun upsertProject(record: PinnedProjectRecord) = withDbLock {
        val db = dbHelper.writableDatabase
        val updateValues = ContentValues().apply {
            put("target_type", record.targetType)
            put("host_id", record.hostId)
            put("label", record.label.trim())
            put("workspace_path", record.workspacePath.trim())
            put("default_agent", record.defaultAgent)
            put("default_model", record.defaultModel)
            put("default_attach_mode", record.defaultAttachMode)
            put("last_used_at", record.lastUsedAt)
        }
        db.beginTransaction()
        try {
            val updated = db.update("pinned_projects", updateValues, "project_id = ?", arrayOf(record.projectId))
            if (updated == 0) {
                val insertValues = ContentValues(updateValues).apply {
                    put("project_id", record.projectId)
                }
                db.insert("pinned_projects", null, insertValues)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getProject(projectId: String): PinnedProjectRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM pinned_projects WHERE project_id = ? LIMIT 1", arrayOf(projectId)).use { c ->
            if (c.moveToFirst()) c.toPinnedProjectRecord() else null
        }
    }

    fun listProjects(hostId: String? = null): List<PinnedProjectRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val sql = if (hostId != null) {
            "SELECT * FROM pinned_projects WHERE host_id = ? ORDER BY last_used_at DESC"
        } else {
            "SELECT * FROM pinned_projects ORDER BY last_used_at DESC"
        }
        val args = if (hostId != null) arrayOf(hostId) else emptyArray()
        val out = mutableListOf<PinnedProjectRecord>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out.add(c.toPinnedProjectRecord())
        }
        out
    }

    fun listProjectsGroupedByHost(): Map<String, List<PinnedProjectRecord>> = withDbLock {
        val db = dbHelper.readableDatabase
        val grouped = linkedMapOf<String, MutableList<PinnedProjectRecord>>()
        db.rawQuery(
            "SELECT * FROM pinned_projects WHERE host_id IS NOT NULL ORDER BY last_used_at DESC",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val record = c.toPinnedProjectRecord()
                val hostId = record.hostId ?: continue
                grouped.getOrPut(hostId) { mutableListOf() }.add(record)
            }
        }
        grouped
    }

    fun touchProject(projectId: String, nowIso: String = ConversationStore.nowIso()) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("last_used_at", nowIso) }
        db.update("pinned_projects", values, "project_id = ?", arrayOf(projectId))
    }

    fun deleteProject(projectId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("pinned_projects", "project_id = ?", arrayOf(projectId)) > 0
    }

    private fun Cursor.toRemoteHostRecord(): RemoteHostRecord = RemoteHostRecord(
        hostId = getString(getColumnIndexOrThrow("host_id")),
        label = getString(getColumnIndexOrThrow("label")),
        hostname = getString(getColumnIndexOrThrow("hostname")),
        port = getInt(getColumnIndexOrThrow("port")),
        username = getString(getColumnIndexOrThrow("username")),
        authType = getString(getColumnIndexOrThrow("auth_type")),
        vaultKeyRef = getNullableString("vault_key_ref"),
        hostKeySha256 = getNullableString("host_key_sha256"),
        agyBinPath = getString(getColumnIndexOrThrow("agy_bin_path")),
        defaultWorkspace = getString(getColumnIndexOrThrow("default_workspace")),
        agyVersion = getNullableString("agy_version"),
        lastVerifiedAt = getNullableString("last_verified_at"),
        shareMemoryByDefault = getColumnIndex("share_memory_by_default").let { idx ->
            if (idx < 0 || isNull(idx)) true else getInt(idx) != 0
        },
        createdAt = getString(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.toPinnedProjectRecord(): PinnedProjectRecord = PinnedProjectRecord(
        projectId = getString(getColumnIndexOrThrow("project_id")),
        targetType = getString(getColumnIndexOrThrow("target_type")),
        hostId = getNullableString("host_id"),
        label = getString(getColumnIndexOrThrow("label")),
        workspacePath = getString(getColumnIndexOrThrow("workspace_path")),
        defaultAgent = getNullableString("default_agent"),
        defaultModel = getNullableString("default_model"),
        defaultAttachMode = getString(getColumnIndexOrThrow("default_attach_mode")),
        lastUsedAt = getString(getColumnIndexOrThrow("last_used_at")),
    )

    private fun Cursor.getNullableString(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }
}
