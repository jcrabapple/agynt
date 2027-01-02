package us.snakepit.agynt.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.data.McpTransport
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * Resolved runtime representation of a managed external MCP server ready to be
 * serialized into `mcp_config.json`.
 */
data class ManagedMcpServerConfig(
    val name: String,
    val transport: McpTransport,
    val enabled: Boolean,
    val endpointUrl: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
    val disabledTools: List<String> = emptyList(),
)

/**
 * Atomically registers Agynt's loopback Streamable-HTTP MCP server and any enabled
 * managed external MCP servers inside `filesDir/home/.gemini/config/mcp_config.json`
 * while preserving any unrelated unmanaged user entries.
 *
 * Security model (`SEC-03`):
 * - `agy` CLI runs inside the proot guest (`HOME=/root`) and does not support `${ENV}`
 *   substitution in `mcp_config.json`, so enabled server credentials must be mirrored
 *   in `mcp_config.json` while the server is enabled.
 * - Disabled or deleted servers and their secrets are omitted/removed from `mcp_config.json`.
 * - File permissions are hardened to owner-only (`0600` on `mcp_config.json` before writing
 *   and after atomic move, `0700` on `.gemini/config`).
 * - Because all proot guest processes share the app's Linux UID and `/root` bind mount,
 *   any enabled STDIO MCP server runs in the same guest trust boundary.
 */
object McpConfigRegistrar {
    const val SERVER_NAME = "agynt-android"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun isReservedServerName(name: String): Boolean =
        name.trim().equals(SERVER_NAME, ignoreCase = true)

    fun registerLoopbackServer(
        configFile: File,
        serverUrl: String,
        bearerToken: String,
    ) {
        syncManagedServers(
            configFile = configFile,
            loopbackServerUrl = serverUrl,
            loopbackBearerToken = bearerToken,
            managedServers = emptyList(),
            knownManagedNames = emptySet(),
        )
    }

    /**
     * Atomically merges:
     * 1. Any existing unmanaged `mcpServers` entries in [configFile]
     * 2. All enabled [managedServers] (with decrypted headers/tokens/env), excluding any disabled
     *    or removed names in [knownManagedNames]
     * 3. The reserved `agynt-android` loopback entry when [loopbackServerUrl] and
     *    [loopbackBearerToken] are provided (never overwritten by user entries).
     */
    fun syncManagedServers(
        configFile: File,
        loopbackServerUrl: String?,
        loopbackBearerToken: String?,
        managedServers: List<ManagedMcpServerConfig>,
        knownManagedNames: Set<String> = emptySet(),
    ) {
        val parent = configFile.parentFile ?: throw IllegalArgumentException("Invalid mcp_config path")
        parent.mkdirs()
        hardenOwnerOnlyPermissions(parent, isDir = true)

        val rootMap = mutableMapOf<String, JsonElement>()
        val existingServers = mutableMapOf<String, JsonElement>()

        if (configFile.isFile) {
            val raw = runCatching { configFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            if (raw.isNotBlank()) {
                val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (parsed != null) {
                    rootMap.putAll(parsed)
                    val serversObj = parsed["mcpServers"] as? JsonObject
                    if (serversObj != null) {
                        existingServers.putAll(serversObj)
                    }
                }
            }
        }

        // Remove previously managed entries (including disabled, renamed, or deleted ones)
        // without touching unmanaged entries or the reserved loopback entry.
        val managedNamesLower = buildSet {
            knownManagedNames.forEach { n ->
                val trimmed = n.trim()
                if (trimmed.isNotEmpty() && !isReservedServerName(trimmed)) add(trimmed.lowercase())
            }
            managedServers.forEach { srv ->
                val trimmed = srv.name.trim()
                if (trimmed.isNotEmpty() && !isReservedServerName(trimmed)) add(trimmed.lowercase())
            }
        }
        if (managedNamesLower.isNotEmpty()) {
            val keysToRemove = existingServers.keys.filter { key ->
                !isReservedServerName(key) && key.trim().lowercase() in managedNamesLower
            }
            keysToRemove.forEach { existingServers.remove(it) }
        }

        // Insert enabled managed servers
        for (server in managedServers) {
            val cleanName = server.name.trim()
            if (!server.enabled || cleanName.isEmpty() || isReservedServerName(cleanName)) continue
            val entry = buildManagedEntry(server) ?: continue
            existingServers[cleanName] = entry
        }

        // Always write authoritative loopback entry when running
        if (!loopbackServerUrl.isNullOrBlank() && !loopbackBearerToken.isNullOrBlank()) {
            existingServers[SERVER_NAME] = buildJsonObject {
                put("serverUrl", loopbackServerUrl)
                put(
                    "headers",
                    buildJsonObject {
                        put("Authorization", "Bearer $loopbackBearerToken")
                    },
                )
            }
        }

        rootMap["mcpServers"] = JsonObject(existingServers)

        val encoded = json.encodeToString(JsonObject.serializer(), JsonObject(rootMap)) + "\n"
        val temp = File.createTempFile(".mcp_config_", ".tmp", parent)
        try {
            hardenOwnerOnlyPermissions(temp, isDir = false)
            temp.writeText(encoded, Charsets.UTF_8)
            if (!temp.renameTo(configFile)) {
                temp.copyTo(configFile, overwrite = true)
                temp.delete()
            }
            hardenOwnerOnlyPermissions(configFile, isDir = false)
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    internal fun hardenOwnerOnlyPermissions(file: File, isDir: Boolean) {
        val posixPerms = if (isDir) {
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            )
        } else {
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
            )
        }
        val appliedPosix = runCatching {
            Files.setPosixFilePermissions(file.toPath(), posixPerms)
            true
        }.getOrDefault(false)
        if (!appliedPosix) {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
            if (isDir) {
                file.setExecutable(true, true)
            }
        }
    }

    private fun buildManagedEntry(server: ManagedMcpServerConfig): JsonObject? {
        val excludedTools = server.disabledTools
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return when (server.transport) {
            McpTransport.STREAMABLE_HTTP -> {
                val url = server.endpointUrl?.trim().orEmpty()
                if (url.isEmpty()) return null
                val mergedHeaders = resolveHttpHeaders(server.bearerToken, server.headers)
                buildJsonObject {
                    put("serverUrl", url)
                    if (mergedHeaders.isNotEmpty()) {
                        put(
                            "headers",
                            buildJsonObject {
                                mergedHeaders.forEach { (k, v) -> put(k, v) }
                            },
                        )
                    }
                    if (excludedTools.isNotEmpty()) {
                        put(
                            "excludeTools",
                            buildJsonArray {
                                excludedTools.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                            },
                        )
                    }
                }
            }
            McpTransport.SSE -> {
                val url = server.endpointUrl?.trim().orEmpty()
                if (url.isEmpty()) return null
                val mergedHeaders = resolveHttpHeaders(server.bearerToken, server.headers)
                buildJsonObject {
                    put("serverUrl", url)
                    put("url", url)
                    put("transport", "sse")
                    if (mergedHeaders.isNotEmpty()) {
                        put(
                            "headers",
                            buildJsonObject {
                                mergedHeaders.forEach { (k, v) -> put(k, v) }
                            },
                        )
                    }
                    if (excludedTools.isNotEmpty()) {
                        put(
                            "excludeTools",
                            buildJsonArray {
                                excludedTools.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                            },
                        )
                    }
                }
            }
            McpTransport.STDIO -> {
                val cmd = server.command?.trim().orEmpty()
                if (cmd.isEmpty()) return null
                buildJsonObject {
                    put("command", cmd)
                    put(
                        "args",
                        buildJsonArray {
                            server.args.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                        },
                    )
                    if (server.env.isNotEmpty()) {
                        put(
                            "env",
                            buildJsonObject {
                                server.env.forEach { (k, v) ->
                                    val key = k.trim()
                                    if (key.isNotEmpty()) put(key, v)
                                }
                            },
                        )
                    }
                    if (excludedTools.isNotEmpty()) {
                        put(
                            "excludeTools",
                            buildJsonArray {
                                excludedTools.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                            },
                        )
                    }
                }
            }
        }
    }

    internal fun resolveHttpHeaders(
        bearerToken: String?,
        customHeaders: Map<String, String>,
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        customHeaders.forEach { (k, v) ->
            val key = k.trim()
            if (key.isNotEmpty()) out[key] = v
        }
        val token = bearerToken?.trim().orEmpty()
        if (token.isNotEmpty() && out.keys.none { it.equals("Authorization", ignoreCase = true) }) {
            out["Authorization"] = if (token.startsWith("Bearer ", ignoreCase = true)) {
                token
            } else {
                "Bearer $token"
            }
        }
        return out
    }
}
