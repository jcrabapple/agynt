package us.snakepit.agynt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import us.snakepit.agynt.mcp.McpConfigRegistrar
import java.io.File
import java.nio.file.Files

class McpConfigRegistrarTest {

    @Test
    fun createsAndUpdatesConfigWhilePreservingExistingServers() {
        val dir = Files.createTempDirectory("agynt-mcp-cfg").toFile()
        try {
            val cfg = File(dir, "config/mcp_config.json")
            // First write when missing
            McpConfigRegistrar.registerLoopbackServer(cfg, "http://127.0.0.1:41234/mcp", "tok1")
            val first = Json.parseToJsonElement(cfg.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertEquals(
                "http://127.0.0.1:41234/mcp",
                first["agynt-android"]!!.jsonObject["serverUrl"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "Bearer tok1",
                first["agynt-android"]!!.jsonObject["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content,
            )

            // Add another server and re-register agynt-android with new port/token
            cfg.writeText(
                """
                {
                  "mcpServers": {
                    "other": { "command": "npx", "args": ["-y", "foo"] },
                    "agynt-android": { "serverUrl": "http://127.0.0.1:1/mcp" }
                  }
                }
                """.trimIndent(),
            )
            McpConfigRegistrar.registerLoopbackServer(cfg, "http://127.0.0.1:51234/mcp", "tok2")
            val second = Json.parseToJsonElement(cfg.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertEquals("npx", second["other"]!!.jsonObject["command"]!!.jsonPrimitive.content)
            assertEquals(
                "http://127.0.0.1:51234/mcp",
                second["agynt-android"]!!.jsonObject["serverUrl"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "Bearer tok2",
                second["agynt-android"]!!.jsonObject["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content,
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
