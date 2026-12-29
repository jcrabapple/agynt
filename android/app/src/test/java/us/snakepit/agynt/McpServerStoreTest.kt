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

            // Inspect raw SQLite columns to verify no secret value columns exist
            val db = helper.readableDatabase
            db.rawQuery("PRAGMA table_info(mcp_servers)", emptyArray()).use { c ->
                val columns = mutableSetOf<String>()
                while (c.moveToNext()) {
                    columns.add(c.getString(c.getColumnIndexOrThrow("name")))
                }
                assertTrue(columns.contains("vault_key_ref"))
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
}
