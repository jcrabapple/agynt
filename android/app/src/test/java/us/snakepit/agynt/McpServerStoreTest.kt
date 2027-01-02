package us.snakepit.agynt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpTransport

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class McpServerStoreTest {

    @Test
    fun managesExternalMcpServersAndStoresZeroSecretsInSqlite() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = McpServerStore(helper)
        try {
            val record = McpServerRecord(
                serverId = "mcp_github",
                name = "GitHub MCP",
                transport = McpTransport.STREAMABLE_HTTP,
                endpointUrl = "https://api.githubcopilot.com/mcp",
                headerKeys = listOf("X-Workspace-Id"),
                vaultKeyRef = "mcp_vault_mcp_github",
                enabled = true,
                createdAt = "2026-12-29T01:00:00Z",
                updatedAt = "2026-12-29T01:00:00Z",
            )
            store.upsertServer(record)

            val loaded = store.getServer("mcp_github")!!
            assertEquals("GitHub MCP", loaded.name)
            assertEquals(McpTransport.STREAMABLE_HTTP, loaded.transport)
            assertEquals(listOf("X-Workspace-Id"), loaded.headerKeys)
            assertEquals("mcp_vault_mcp_github", loaded.vaultKeyRef)
            assertTrue(loaded.enabled)

            // Toggle disabled
            assertTrue(store.setEnabled("mcp_github", false))
            assertFalse(store.getServer("mcp_github")!!.enabled)

            // Update test result
            assertTrue(
                store.updateTestResult(
                    serverId = "mcp_github",
                    status = McpServerRecord.TEST_STATUS_OK,
                    message = "Connected · 18 tools",
                    toolCount = 18,
                ),
            )
            val tested = store.getServer("mcp_github")!!
            assertEquals(McpServerRecord.TEST_STATUS_OK, tested.lastTestStatus)
            assertEquals(18, tested.toolCount)

            // Inspect raw SQLite columns to verify tool catalog columns exist and no secret columns exist
            val db = helper.readableDatabase
            db.rawQuery("PRAGMA table_info(mcp_servers)", emptyArray()).use { c ->
                val columns = mutableSetOf<String>()
                while (c.moveToNext()) {
                    columns.add(c.getString(c.getColumnIndexOrThrow("name")))
                }
                assertTrue(columns.contains("vault_key_ref"))
                assertTrue(columns.contains("discovered_tools_json"))
                assertTrue(columns.contains("disabled_tools_json"))
                assertFalse(columns.contains("bearer_token"))
                assertFalse(columns.contains("headers_json"))
                assertFalse(columns.contains("env_json"))
            }

            assertTrue(store.deleteServer("mcp_github"))
            assertNull(store.getServer("mcp_github"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun persistsDiscoveredAndDisabledToolsAndPreservesChoicesAcrossTogglesAndFallbacks() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = McpServerStore(helper)
        try {
            val longDesc = "x".repeat(250)
            val tools = listOf(
                us.snakepit.agynt.data.McpToolInfo("list_issues", "Search and list issues"),
                us.snakepit.agynt.data.McpToolInfo("delete_branch", longDesc),
            )
            store.upsertServer(
                McpServerRecord(
                    serverId = "mcp_gh_tools",
                    name = "GitHub MCP",
                    transport = McpTransport.STREAMABLE_HTTP,
                    endpointUrl = "https://api.githubcopilot.com/mcp",
                    enabled = true,
                    lastTestStatus = McpServerRecord.TEST_STATUS_OK,
                    lastTestMessage = "Connected · 2 tools",
                    toolCount = 2,
                    discoveredTools = tools,
                    disabledTools = listOf("delete_branch"),
                    createdAt = "2026-12-29T01:00:00Z",
                    updatedAt = "2026-12-29T01:00:00Z",
                ),
            )

            val loaded = store.getServer("mcp_gh_tools")!!
            assertEquals(2, loaded.discoveredTools.size)
            assertEquals(200, loaded.discoveredTools[1].description.length)
            assertEquals(listOf("delete_branch"), loaded.disabledTools)
            assertEquals(1, loaded.enabledToolCount)

            // Updating disabled tools persists cleanly
            assertTrue(store.updateDisabledTools("mcp_gh_tools", listOf("list_issues", "delete_branch")))
            val allOff = store.getServer("mcp_gh_tools")!!
            assertEquals(0, allOff.enabledToolCount)

            // Disabling and re-enabling the server preserves disabled tool choices
            assertTrue(store.setEnabled("mcp_gh_tools", false))
            assertTrue(store.setEnabled("mcp_gh_tools", true))
            assertEquals(listOf("list_issues", "delete_branch"), store.getServer("mcp_gh_tools")!!.disabledTools)

            // Fallback test result (discoveredTools = null) preserves previously saved catalog & disabled tools
            assertTrue(
                store.updateTestResult(
                    serverId = "mcp_gh_tools",
                    status = McpServerRecord.TEST_STATUS_OK,
                    message = "Ready · /usr/bin/npx",
                    toolCount = null,
                    discoveredTools = null,
                ),
            )
            val afterFallback = store.getServer("mcp_gh_tools")!!
            assertEquals(2, afterFallback.discoveredTools.size)
            assertEquals(listOf("list_issues", "delete_branch"), afterFallback.disabledTools)
        } finally {
            helper.close()
        }
    }

    @Test
    fun upgradesV9McpServersTableToV10Idempotently() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            // Simulate a v9 database without the v10 columns
            db.execSQL("DROP TABLE IF EXISTS mcp_servers")
            helper.createV3McpServersTable(db)
            db.execSQL(
                """
                INSERT INTO mcp_servers (server_id, name, transport, endpoint_url, enabled, created_at, updated_at)
                VALUES ('legacy_1', 'Legacy MCP', 'streamable_http', 'https://legacy.example/mcp', 1, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')
                """.trimIndent(),
            )

            helper.onUpgrade(db, 9, AgyntDbHelper.SCHEMA_VERSION)
            // Idempotent re-run
            helper.onUpgrade(db, 9, AgyntDbHelper.SCHEMA_VERSION)

            val store = McpServerStore(helper)
            val migrated = store.getServer("legacy_1")!!
            assertEquals("Legacy MCP", migrated.name)
            assertTrue(migrated.discoveredTools.isEmpty())
            assertTrue(migrated.disabledTools.isEmpty())
        } finally {
            helper.close()
        }
    }
}
