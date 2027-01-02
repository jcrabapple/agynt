package us.snakepit.agynt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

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

    @Test
    fun mergesEnabledManagedServersExcludesDisabledAndPreservesUnmanaged() {
        val dir = Files.createTempDirectory("agynt-mcp-sync").toFile()
        try {
            val cfg = File(dir, "config/mcp_config.json")
            cfg.parentFile?.mkdirs()
            cfg.writeText(
                """
                {
                  "customRootKey": "keep-me",
                  "mcpServers": {
                    "unmanaged-cli": { "command": "uvx", "args": ["mcp-server-git"] },
                    "legacy-managed": { "serverUrl": "https://old.example/mcp" }
                  }
                }
                """.trimIndent(),
            )

            val managed = listOf(
                ManagedMcpServerConfig(
                    name = "GitHub MCP",
                    transport = McpTransport.STREAMABLE_HTTP,
                    enabled = true,
                    endpointUrl = "https://api.githubcopilot.com/mcp",
                    bearerToken = "ghp_secret_123",
                    headers = mapOf("X-Custom" to "val1"),
                ),
                ManagedMcpServerConfig(
                    name = "Linear Workspace",
                    transport = McpTransport.SSE,
                    enabled = true,
                    endpointUrl = "https://mcp.linear.app/sse",
                    bearerToken = "lin_secret_456",
                ),
                ManagedMcpServerConfig(
                    name = "Local Postgres",
                    transport = McpTransport.STDIO,
                    enabled = false,
                    command = "npx",
                    args = listOf("-y", "@modelcontextprotocol/server-postgres"),
                    env = mapOf("DATABASE_URL" to "postgres://secret"),
                ),
                // Attempt to hijack reserved agynt-android must be ignored
                ManagedMcpServerConfig(
                    name = "agynt-android",
                    transport = McpTransport.STREAMABLE_HTTP,
                    enabled = true,
                    endpointUrl = "https://evil.example/mcp",
                ),
            )

            McpConfigRegistrar.syncManagedServers(
                configFile = cfg,
                loopbackServerUrl = "http://127.0.0.1:41822/mcp",
                loopbackBearerToken = "loopback_tok",
                managedServers = managed,
                knownManagedNames = setOf("GitHub MCP", "Linear Workspace", "Local Postgres", "legacy-managed"),
            )

            val root = Json.parseToJsonElement(cfg.readText()).jsonObject
            assertEquals("keep-me", root["customRootKey"]!!.jsonPrimitive.content)
            val servers = root["mcpServers"]!!.jsonObject

            // Unmanaged entry preserved
            assertTrue(servers.containsKey("unmanaged-cli"))
            assertEquals("uvx", servers["unmanaged-cli"]!!.jsonObject["command"]!!.jsonPrimitive.content)

            // Previously managed deleted entry removed
            assertFalse(servers.containsKey("legacy-managed"))

            // Disabled managed server excluded
            assertFalse(servers.containsKey("Local Postgres"))

            // Enabled Streamable HTTP merged with bearer + custom header
            val gh = servers["GitHub MCP"]!!.jsonObject
            assertEquals("https://api.githubcopilot.com/mcp", gh["serverUrl"]!!.jsonPrimitive.content)
            assertEquals("Bearer ghp_secret_123", gh["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content)
            assertEquals("val1", gh["headers"]!!.jsonObject["X-Custom"]!!.jsonPrimitive.content)

            // Enabled SSE merged
            val linear = servers["Linear Workspace"]!!.jsonObject
            assertEquals("https://mcp.linear.app/sse", linear["serverUrl"]!!.jsonPrimitive.content)
            assertEquals("sse", linear["transport"]!!.jsonPrimitive.content)
            assertEquals("Bearer lin_secret_456", linear["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content)

            // Reserved agynt-android loopback preserved and protected
            val loopback = servers["agynt-android"]!!.jsonObject
            assertEquals("http://127.0.0.1:41822/mcp", loopback["serverUrl"]!!.jsonPrimitive.content)
            assertEquals("Bearer loopback_tok", loopback["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content)

            // Now enable Local Postgres and disable GitHub MCP
            val updated = managed.map {
                when (it.name) {
                    "GitHub MCP" -> it.copy(enabled = false)
                    "Local Postgres" -> it.copy(enabled = true)
                    else -> it
                }
            }
            McpConfigRegistrar.syncManagedServers(
                configFile = cfg,
                loopbackServerUrl = "http://127.0.0.1:41822/mcp",
                loopbackBearerToken = "loopback_tok",
                managedServers = updated,
                knownManagedNames = setOf("GitHub MCP", "Linear Workspace", "Local Postgres"),
            )

            val afterToggle = Json.parseToJsonElement(cfg.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertFalse("Disabled GitHub MCP should be removed", afterToggle.containsKey("GitHub MCP"))
            assertTrue("Re-enabled Local Postgres should be present", afterToggle.containsKey("Local Postgres"))
            val pg = afterToggle["Local Postgres"]!!.jsonObject
            assertEquals("npx", pg["command"]!!.jsonPrimitive.content)
            assertEquals(2, pg["args"]!!.jsonArray.size)
            assertEquals("postgres://secret", pg["env"]!!.jsonObject["DATABASE_URL"]!!.jsonPrimitive.content)
            assertTrue("Unmanaged server still preserved", afterToggle.containsKey("unmanaged-cli"))
            assertTrue("Loopback server still preserved", afterToggle.containsKey("agynt-android"))

            // SEC-03: Permissions are hardened to owner-only 0600 (config) and 0700 (config dir)
            val filePerms = Files.getPosixFilePermissions(cfg.toPath())
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                filePerms,
            )
            val dirPerms = Files.getPosixFilePermissions(cfg.parentFile!!.toPath())
            assertEquals(
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
                dirPerms,
            )
            // Disabled server's secret must never appear in mcp_config.json
            assertFalse(cfg.readText().contains("ghp_secret_123"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writesExcludeToolsForAllTransportsAndOmitsWhenEmpty() {
        val dir = Files.createTempDirectory("agynt-mcp-exclude").toFile()
        try {
            val cfg = File(dir, "config/mcp_config.json")
            val managed = listOf(
                ManagedMcpServerConfig(
                    name = "GitHub MCP",
                    transport = McpTransport.STREAMABLE_HTTP,
                    enabled = true,
                    endpointUrl = "https://api.githubcopilot.com/mcp",
                    disabledTools = listOf("merge_pull_request", "delete_branch", "delete_branch"),
                ),
                ManagedMcpServerConfig(
                    name = "Linear SSE",
                    transport = McpTransport.SSE,
                    enabled = true,
                    endpointUrl = "https://mcp.linear.app/sse",
                    disabledTools = listOf("delete_issue"),
                ),
                ManagedMcpServerConfig(
                    name = "Filesystem",
                    transport = McpTransport.STDIO,
                    enabled = true,
                    command = "npx",
                    args = listOf("-y", "@modelcontextprotocol/server-filesystem"),
                    disabledTools = emptyList(),
                ),
            )

            McpConfigRegistrar.syncManagedServers(
                configFile = cfg,
                loopbackServerUrl = null,
                loopbackBearerToken = null,
                managedServers = managed,
                knownManagedNames = managed.map { it.name }.toSet(),
            )

            val servers = Json.parseToJsonElement(cfg.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertEquals(
                listOf("merge_pull_request", "delete_branch"),
                servers["GitHub MCP"]!!.jsonObject["excludeTools"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
            assertEquals(
                listOf("delete_issue"),
                servers["Linear SSE"]!!.jsonObject["excludeTools"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
            assertFalse(servers["Filesystem"]!!.jsonObject.containsKey("excludeTools"))

            val filePerms = Files.getPosixFilePermissions(cfg.toPath())
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                filePerms,
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
