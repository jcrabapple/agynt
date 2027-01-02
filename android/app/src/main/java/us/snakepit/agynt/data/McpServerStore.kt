package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Non-secret metadata for a single tool exposed by an external MCP server.
 * Descriptions are capped at [MAX_DESCRIPTION_CHARS] and catalogs at [MAX_DISCOVERED_TOOLS].
 */
@Serializable
data class McpToolInfo(
    val name: String,
    val description: String = "",
) {
    companion object {
        const val MAX_DESCRIPTION_CHARS = 200
        const val MAX_DISCOVERED_TOOLS = 256

        fun sanitizeCatalog(tools: List<McpToolInfo>): List<McpToolInfo> {
            val seen = HashSet<String>()
            val out = ArrayList<McpToolInfo>(minOf(tools.size, MAX_DISCOVERED_TOOLS))
            for (tool in tools) {
                if (out.size >= MAX_DISCOVERED_TOOLS) break
                val cleanName = tool.name.trim()
                if (cleanName.isEmpty() || !seen.add(cleanName)) continue
                val cleanDesc = tool.description.trim().take(MAX_DESCRIPTION_CHARS)
                out.add(McpToolInfo(name = cleanName, description = cleanDesc))
            }
            return out
        }

        fun sanitizeDisabledTools(disabledTools: List<String>): List<String> {
            val seen = HashSet<String>()
            val out = ArrayList<String>(minOf(disabledTools.size, MAX_DISCOVERED_TOOLS))
            for (raw in disabledTools) {
                if (out.size >= MAX_DISCOVERED_TOOLS) break
                val clean = raw.trim()
                if (clean.isEmpty() || !seen.add(clean)) continue
                out.add(clean)
            }
            return out
        }
    }
}

enum class McpTransport(
    val storageValue: String,
    val displayLabel: String,
) {
    STREAMABLE_HTTP("streamable_http", "Streamable HTTP"),
    SSE("sse", "SSE"),
    STDIO("stdio", "STDIO"),
    ;

    companion object {
        fun fromStorage(value: String?): McpTransport = when (value?.lowercase()) {
            "sse" -> SSE
            "stdio" -> STDIO
            else -> STREAMABLE_HTTP
        }
    }
}

/**
 * Non-secret metadata for a user-managed external MCP server.
 * Bearer tokens, header values, and environment variable values live exclusively
 * in `McpSecretVault` referenced by [vaultKeyRef].
 */
data class McpServerRecord(
    val serverId: String,
    val name: String,
    val transport: McpTransport,
    val endpointUrl: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val headerKeys: List<String> = emptyList(),
    val envKeys: List<String> = emptyList(),
    val vaultKeyRef: String? = null,
    val enabled: Boolean = true,
    val lastTestStatus: String? = null, // "ok" | "error" | null
    val lastTestMessage: String? = null,
    val toolCount: Int? = null,
    val discoveredTools: List<McpToolInfo> = emptyList(),
    val disabledTools: List<String> = emptyList(),
    val lastTestedAt: String? = null,
    val createdAt: String,
    val updatedAt: String,
) {
    val disabledToolSet: Set<String>
        get() = disabledTools.toSet()

    val enabledToolCount: Int
        get() {
            val disabled = disabledToolSet
            return discoveredTools.count { it.name !in disabled }
        }

    val summaryTarget: String
        get() = when (transport) {
            McpTransport.STDIO -> buildList {
                command?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                addAll(args)
            }.joinToString(" ")
            McpTransport.STREAMABLE_HTTP, McpTransport.SSE -> endpointUrl.orEmpty()
        }

    companion object {
        const val TEST_STATUS_OK = "ok"
        const val TEST_STATUS_ERROR = "error"
    }
}

/**
 * SQLite store for external MCP server metadata.
 * Zero bearer tokens, header values, or environment secrets are ever stored here.
 */
class McpServerStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }
    private val json = Json { ignoreUnknownKeys = true }

    fun upsertServer(record: McpServerRecord) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("server_id", record.serverId)
            put("name", record.name.trim())
            put("transport", record.transport.storageValue)
            put("endpoint_url", record.endpointUrl?.trim()?.ifEmpty { null })
            put("command", record.command?.trim()?.ifEmpty { null })
            put("args_json", json.encodeToString(record.args))
            put("header_keys_json", json.encodeToString(record.headerKeys))
            put("env_keys_json", json.encodeToString(record.envKeys))
            put("vault_key_ref", record.vaultKeyRef)
            put("enabled", if (record.enabled) 1 else 0)
            val sanitizedTools = McpToolInfo.sanitizeCatalog(record.discoveredTools)
            val sanitizedDisabled = McpToolInfo.sanitizeDisabledTools(record.disabledTools)
            put("last_test_status", record.lastTestStatus)
            put("last_test_message", record.lastTestMessage)
            val effectiveToolCount = if (sanitizedTools.isNotEmpty()) sanitizedTools.size else record.toolCount
            if (effectiveToolCount != null) put("tool_count", effectiveToolCount) else putNull("tool_count")
            put("discovered_tools_json", json.encodeToString(sanitizedTools))
            put("disabled_tools_json", json.encodeToString(sanitizedDisabled))
            put("last_tested_at", record.lastTestedAt)
            put("created_at", record.createdAt)
            put("updated_at", record.updatedAt)
        }
        val updated = db.update("mcp_servers", values, "server_id = ?", arrayOf(record.serverId))
        if (updated == 0) {
            db.insertOrThrow("mcp_servers", null, values)
        }
    }

    fun getServer(serverId: String): McpServerRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM mcp_servers WHERE server_id = ? LIMIT 1", arrayOf(serverId)).use { c ->
            if (c.moveToFirst()) c.toMcpServerRecord() else null
        }
    }

    fun getServerByName(name: String): McpServerRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM mcp_servers WHERE LOWER(name) = LOWER(?) LIMIT 1",
            arrayOf(name.trim()),
        ).use { c ->
            if (c.moveToFirst()) c.toMcpServerRecord() else null
        }
    }

    fun listServers(): List<McpServerRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<McpServerRecord>()
        db.rawQuery("SELECT * FROM mcp_servers ORDER BY name COLLATE NOCASE ASC", emptyArray()).use { c ->
            while (c.moveToNext()) out.add(c.toMcpServerRecord())
        }
        out
    }

    fun setEnabled(
        serverId: String,
        enabled: Boolean,
        updatedAt: String = ConversationStore.nowIso(),
    ): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            put("updated_at", updatedAt)
        }
        db.update("mcp_servers", values, "server_id = ?", arrayOf(serverId)) > 0
    }

    fun updateTestResult(
        serverId: String,
        status: String,
        message: String?,
        toolCount: Int?,
        discoveredTools: List<McpToolInfo>? = null,
        testedAt: String = ConversationStore.nowIso(),
    ): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("last_test_status", status)
            put("last_test_message", message)
            if (discoveredTools != null) {
                val sanitized = McpToolInfo.sanitizeCatalog(discoveredTools)
                put("discovered_tools_json", json.encodeToString(sanitized))
                put("tool_count", sanitized.size)
            } else if (toolCount != null) {
                put("tool_count", toolCount)
            } else {
                putNull("tool_count")
            }
            put("last_tested_at", testedAt)
            put("updated_at", testedAt)
        }
        db.update("mcp_servers", values, "server_id = ?", arrayOf(serverId)) > 0
    }

    fun updateDisabledTools(
        serverId: String,
        disabledTools: List<String>,
        updatedAt: String = ConversationStore.nowIso(),
    ): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        val sanitized = McpToolInfo.sanitizeDisabledTools(disabledTools)
        val values = ContentValues().apply {
            put("disabled_tools_json", json.encodeToString(sanitized))
            put("updated_at", updatedAt)
        }
        db.update("mcp_servers", values, "server_id = ?", arrayOf(serverId)) > 0
    }

    fun deleteServer(serverId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("mcp_servers", "server_id = ?", arrayOf(serverId)) > 0
    }

    private fun Cursor.toMcpServerRecord(): McpServerRecord = McpServerRecord(
        serverId = getString(getColumnIndexOrThrow("server_id")),
        name = getString(getColumnIndexOrThrow("name")),
        transport = McpTransport.fromStorage(getString(getColumnIndexOrThrow("transport"))),
        endpointUrl = getNullableString("endpoint_url"),
        command = getNullableString("command"),
        args = decodeStringList(getString(getColumnIndexOrThrow("args_json"))),
        headerKeys = decodeStringList(getString(getColumnIndexOrThrow("header_keys_json"))),
        envKeys = decodeStringList(getString(getColumnIndexOrThrow("env_keys_json"))),
        vaultKeyRef = getNullableString("vault_key_ref"),
        enabled = getInt(getColumnIndexOrThrow("enabled")) != 0,
        lastTestStatus = getNullableString("last_test_status"),
        lastTestMessage = getNullableString("last_test_message"),
        toolCount = getNullableInt("tool_count"),
        discoveredTools = decodeToolList(getOptionalString("discovered_tools_json")),
        disabledTools = decodeStringList(getOptionalString("disabled_tools_json")),
        lastTestedAt = getNullableString("last_tested_at"),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
        updatedAt = getString(getColumnIndexOrThrow("updated_at")),
    )

    private fun decodeToolList(raw: String?): List<McpToolInfo> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            McpToolInfo.sanitizeCatalog(json.decodeFromString<List<McpToolInfo>>(raw))
        }.getOrDefault(emptyList())
    }

    private fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }

    private fun Cursor.getOptionalString(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx < 0 || isNull(idx)) null else getString(idx)
    }

    private fun Cursor.getNullableString(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun Cursor.getNullableInt(col: String): Int? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getInt(idx)
    }
}
