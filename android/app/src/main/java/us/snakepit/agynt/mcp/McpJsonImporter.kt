package us.snakepit.agynt.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.data.McpTransport

data class ParsedMcpServer(
    val name: String,
    val transport: McpTransport,
    val endpointUrl: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
) {
    val secretCount: Int
        get() = (if (!bearerToken.isNullOrBlank()) 1 else 0) + headers.size + env.size
}

data class McpJsonImportResult(
    val servers: List<ParsedMcpServer>,
    val skippedReasons: List<String> = emptyList(),
    val error: String? = null,
)

/**
 * Parses standard `mcpServers` JSON snippets (e.g., from Kelivo, Hermes Agent,
 * Claude Desktop, or Windsurf) into structured [ParsedMcpServer] entries,
 * extracting Authorization Bearer tokens and separating headers/env for Keystore storage.
 */
object McpJsonImporter {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(rawJson: String): McpJsonImportResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return McpJsonImportResult(emptyList(), error = "Paste a JSON object containing mcpServers.")
        }

        val root = try {
            json.parseToJsonElement(trimmed).jsonObject
        } catch (_: Throwable) {
            return McpJsonImportResult(emptyList(), error = "Invalid JSON syntax.")
        }

        val serversObj = when {
            root["mcpServers"] is JsonObject -> root["mcpServers"]!!.jsonObject
            root["servers"] is JsonObject -> root["servers"]!!.jsonObject
            else -> root
        }

        val servers = mutableListOf<ParsedMcpServer>()
        val skipped = mutableListOf<String>()

        for ((rawName, elem) in serversObj) {
            val name = rawName.trim()
            if (name.isEmpty()) continue
            if (McpConfigRegistrar.isReservedServerName(name)) {
                skipped.add("Skipped reserved loopback server '$name'.")
                continue
            }
            val obj = elem as? JsonObject
            if (obj == null) {
                skipped.add("Skipped '$name': expected a JSON object.")
                continue
            }

            val command = obj["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = (
                obj["serverUrl"]?.jsonPrimitive?.contentOrNull
                    ?: obj["url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["endpoint"]?.jsonPrimitive?.contentOrNull
                )?.trim().orEmpty()
            val explicitTransport = (
                obj["transport"]?.jsonPrimitive?.contentOrNull
                    ?: obj["type"]?.jsonPrimitive?.contentOrNull
                )?.trim()?.lowercase()

            if (command.isNotEmpty()) {
                val args = (obj["args"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty()
                val env = (obj["env"] as? JsonObject)
                    ?.entries
                    ?.mapNotNull { (k, v) ->
                        val key = k.trim()
                        val value = v.jsonPrimitive.contentOrNull
                        if (key.isNotEmpty() && value != null) key to value else null
                    }
                    ?.toMap(linkedMapOf())
                    .orEmpty()
                servers.add(
                    ParsedMcpServer(
                        name = name,
                        transport = McpTransport.STDIO,
                        command = command,
                        args = args,
                        env = env,
                    ),
                )
            } else if (url.isNotEmpty()) {
                val transport = when {
                    explicitTransport == "sse" -> McpTransport.SSE
                    explicitTransport == "http" || explicitTransport == "streamable_http" || explicitTransport == "streamable-http" ->
                        McpTransport.STREAMABLE_HTTP
                    url.endsWith("/sse", ignoreCase = true) || url.contains("/sse?", ignoreCase = true) ->
                        McpTransport.SSE
                    else -> McpTransport.STREAMABLE_HTTP
                }

                val rawHeaders = (obj["headers"] as? JsonObject)
                    ?.entries
                    ?.mapNotNull { (k, v) ->
                        val key = k.trim()
                        val value = v.jsonPrimitive.contentOrNull
                        if (key.isNotEmpty() && value != null) key to value else null
                    }
                    ?.toMap(linkedMapOf())
                    .orEmpty()

                var bearerToken: String? = null
                val remainingHeaders = linkedMapOf<String, String>()
                for ((k, v) in rawHeaders) {
                    if (k.equals("Authorization", ignoreCase = true) && v.startsWith("Bearer ", ignoreCase = true)) {
                        bearerToken = v.substring(7).trim().ifEmpty { null }
                    } else {
                        remainingHeaders[k] = v
                    }
                }

                servers.add(
                    ParsedMcpServer(
                        name = name,
                        transport = transport,
                        endpointUrl = url,
                        bearerToken = bearerToken,
                        headers = remainingHeaders,
                    ),
                )
            } else {
                skipped.add("Skipped '$name': missing 'serverUrl'/'url' or 'command'.")
            }
        }

        if (servers.isEmpty() && skipped.isEmpty()) {
            return McpJsonImportResult(emptyList(), error = "No MCP server entries found in JSON.")
        }

        return McpJsonImportResult(servers = servers, skippedReasons = skipped)
    }
}
