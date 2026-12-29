package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.McpJsonImporter

class McpJsonImporterTest {

    @Test
    fun parsesMcpServersWrapperExtractsBearerAndSkipsReservedLoopback() {
        val raw = """
            {
              "mcpServers": {
                "agynt-android": {
                  "serverUrl": "http://127.0.0.1:41822/mcp"
                },
                "GitHub MCP": {
                  "serverUrl": "https://api.githubcopilot.com/mcp",
                  "headers": {
                    "Authorization": "Bearer ghp_tok_abc",
                    "X-Org": "snakepit"
                  }
                },
                "Linear": {
                  "url": "https://mcp.linear.app/sse",
                  "headers": {
                    "Authorization": "Bearer lin_tok_xyz"
                  }
                },
                "Postgres": {
                  "command": "npx",
                  "args": ["-y", "@modelcontextprotocol/server-postgres"],
                  "env": {
                    "DATABASE_URL": "postgres://localhost/app"
                  }
                }
              }
            }
        """.trimIndent()

        val result = McpJsonImporter.parse(raw)
        assertNull(result.error)
        assertEquals(3, result.servers.size)
        assertEquals(1, result.skippedReasons.size)
        assertTrue(result.skippedReasons.first().contains("agynt-android"))

        val gh = result.servers.first { it.name == "GitHub MCP" }
        assertEquals(McpTransport.STREAMABLE_HTTP, gh.transport)
        assertEquals("ghp_tok_abc", gh.bearerToken)
        assertEquals(mapOf("X-Org" to "snakepit"), gh.headers)

        val linear = result.servers.first { it.name == "Linear" }
        assertEquals(McpTransport.SSE, linear.transport)
        assertEquals("lin_tok_xyz", linear.bearerToken)

        val pg = result.servers.first { it.name == "Postgres" }
        assertEquals(McpTransport.STDIO, pg.transport)
        assertEquals("npx", pg.command)
        assertEquals(listOf("-y", "@modelcontextprotocol/server-postgres"), pg.args)
        assertEquals(mapOf("DATABASE_URL" to "postgres://localhost/app"), pg.env)
    }
}
