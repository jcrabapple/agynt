package us.snakepit.agynt.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Atomically registers Agynt's loopback Streamable-HTTP MCP server inside
 * `filesDir/home/.gemini/config/mcp_config.json` using `agy 1.6.5`'s exact
 * `serverUrl` + `headers` schema while preserving any unrelated user entries.
 */
object McpConfigRegistrar {
    const val SERVER_NAME = "agynt-android"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun registerLoopbackServer(
        configFile: File,
        serverUrl: String,
        bearerToken: String,
    ) {
        val parent = configFile.parentFile ?: throw IllegalArgumentException("Invalid mcp_config path")
        parent.mkdirs()

        val rootMap = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
        val existingServers = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()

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

        existingServers[SERVER_NAME] = buildJsonObject {
            put("serverUrl", serverUrl)
            put(
                "headers",
                buildJsonObject {
                    put("Authorization", "Bearer $bearerToken")
                },
            )
        }
        rootMap["mcpServers"] = JsonObject(existingServers)

        val encoded = json.encodeToString(JsonObject.serializer(), JsonObject(rootMap)) + "\n"
        val temp = File.createTempFile(".mcp_config_", ".tmp", parent)
        try {
            temp.writeText(encoded, Charsets.UTF_8)
            if (!temp.renameTo(configFile)) {
                temp.copyTo(configFile, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }
}
