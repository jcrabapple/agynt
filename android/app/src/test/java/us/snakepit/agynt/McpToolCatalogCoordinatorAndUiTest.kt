package us.snakepit.agynt

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpToolInfo
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.ExternalMcpServersCard
import us.snakepit.agynt.ui.controllers.McpAndDiagnosticsCoordinator
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class McpToolCatalogCoordinatorAndUiTest {

    @Test
    fun coordinatorToolTogglesUpdateSqliteRewrite0600ConfigAndMarkDirtyWhenAwake() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbHelper = AgyntDbHelper(context)
        val store = McpServerStore(dbHelper)
        val permissionStore = PermissionRuleStore(dbHelper)
        val tempDir = Files.createTempDirectory("agynt-mcp-coord").toFile()
        val configFile = File(tempDir, "mcp_config.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var runtimeAwake = true
        try {
            val now = "2027-01-01T00:00:00Z"
            store.upsertServer(
                McpServerRecord(
                    serverId = "srv_gh",
                    name = "GitHub MCP",
                    transport = McpTransport.STREAMABLE_HTTP,
                    endpointUrl = "https://api.githubcopilot.com/mcp",
                    enabled = true,
                    lastTestStatus = McpServerRecord.TEST_STATUS_OK,
                    lastTestMessage = "Connected · 3 tools",
                    toolCount = 3,
                    discoveredTools = listOf(
                        McpToolInfo("list_issues", "Search and list issues"),
                        McpToolInfo("merge_pull_request", "Merge an open pull request"),
                        McpToolInfo("delete_branch", "Permanently delete a remote branch"),
                    ),
                    disabledTools = emptyList(),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val coordinator = McpAndDiagnosticsCoordinator(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                mcpServerStore = store,
                permissionRuleStore = permissionStore,
                mcpConnectionTester = McpConnectionTester(
                    prootExecutableChecker = { ProcessResult(0, "/usr/bin/npx\n", "") },
                ),
                runtimeManager = ProotRuntimeManager(context),
                awaitMcpInit = {},
                syncMcpConfig = { removedNames ->
                    val all = store.listServers()
                    McpConfigRegistrar.syncManagedServers(
                        configFile = configFile,
                        loopbackServerUrl = null,
                        loopbackBearerToken = null,
                        managedServers = all.map { rec ->
                            ManagedMcpServerConfig(
                                name = rec.name,
                                transport = rec.transport,
                                enabled = rec.enabled,
                                endpointUrl = rec.endpointUrl,
                                command = rec.command,
                                args = rec.args,
                                disabledTools = rec.disabledTools,
                            )
                        },
                        knownManagedNames = all.map { it.name }.toSet() + removedNames,
                    )
                },
                isRuntimeAwake = { runtimeAwake },
                disconnectLocalRuntime = {},
                sessionStateProvider = { SessionUiState() },
                bootstrapStateProvider = { BootstrapState.Ready(agyVersion = "1.0", bootstrapElapsedMs = 0L) },
                bootstrapLogsProvider = { emptyList() },
                emitNotice = { _, _, _ -> },
            )
            coordinator.refreshMcpServersSync()
            assertFalse(coordinator.mcpConfigDirty.value)

            // Disable a single tool
            coordinator.toggleMcpServerTool("srv_gh", "delete_branch", enabled = false)
            assertTrue(coordinator.mcpConfigDirty.value)
            assertEquals(listOf("delete_branch"), store.getServer("srv_gh")!!.disabledTools)
            assertEquals(listOf("delete_branch"), coordinator.mcpServers.value.single().disabledTools)

            val parsedAfterSingle = Json.parseToJsonElement(configFile.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertEquals(
                listOf("delete_branch"),
                parsedAfterSingle["GitHub MCP"]!!.jsonObject["excludeTools"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(configFile.toPath()),
            )

            // Disable all tools
            coordinator.setMcpConfigDirty(false)
            coordinator.setAllMcpServerToolsEnabled("srv_gh", enabled = false)
            assertTrue(coordinator.mcpConfigDirty.value)
            assertEquals(
                listOf("list_issues", "merge_pull_request", "delete_branch"),
                store.getServer("srv_gh")!!.disabledTools,
            )

            // Enable all tools
            runtimeAwake = false
            coordinator.setMcpConfigDirty(false)
            coordinator.setAllMcpServerToolsEnabled("srv_gh", enabled = true)
            assertFalse(coordinator.mcpConfigDirty.value)
            assertTrue(store.getServer("srv_gh")!!.disabledTools.isEmpty())
            val parsedAfterEnableAll = Json.parseToJsonElement(configFile.readText()).jsonObject["mcpServers"]!!.jsonObject
            assertFalse(parsedAfterEnableAll["GitHub MCP"]!!.jsonObject.containsKey("excludeTools"))
        } finally {
            scope.cancel()
            dbHelper.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun externalMcpServersCardExpandsInlineToolChecklistAndInvokesCallbacks() {
        val server = McpServerRecord(
            serverId = "mcp_gh",
            name = "GitHub MCP",
            transport = McpTransport.STREAMABLE_HTTP,
            endpointUrl = "https://api.githubcopilot.com/mcp",
            enabled = true,
            lastTestStatus = McpServerRecord.TEST_STATUS_OK,
            lastTestMessage = "Connected · 5 tools",
            toolCount = 5,
            discoveredTools = listOf(
                McpToolInfo("list_issues", "Search and list repository issues"),
                McpToolInfo("get_file_contents", "Read file or directory contents"),
                McpToolInfo("create_pull_request", "Open a new pull request"),
                McpToolInfo("merge_pull_request", "Merge an open pull request"),
                McpToolInfo("delete_branch", "Permanently delete a remote branch"),
            ),
            disabledTools = listOf("merge_pull_request", "delete_branch"),
            createdAt = "2027-01-01T00:00:00Z",
            updatedAt = "2027-01-01T00:00:00Z",
        )

        var toggledTool: Triple<String, String, Boolean>? = null
        var setAllCall: Pair<String, Boolean>? = null

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme {
                ExternalMcpServersCard(
                    servers = listOf(server),
                    runtimeAwake = true,
                    configDirty = true,
                    testInProgress = false,
                    testResult = null,
                    onLoadSecret = { StoredMcpSecret() },
                    onSaveServer = {},
                    onToggleEnabled = { _, _ -> },
                    onToggleTool = { id, tool, enabled -> toggledTool = Triple(id, tool, enabled) },
                    onSetAllToolsEnabled = { id, enabled -> setAllCall = id to enabled },
                    onDeleteServer = {},
                    onTestConnection = {},
                    onClearTestResult = {},
                    onImportServers = {},
                    onReloadRuntime = {},
                )
            }
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val root = findRootForTest(activity.window.decorView)!!
        val initialNodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

        // Collapsed state shows "Connected · 3 of 5 tools enabled"
        val expandRow = initialNodes.firstOrNull { node ->
            node.allTexts().any { it.contains("Connected · 3 of 5 tools enabled") }
        }
        assertNotNull("Expected expandable tool count status row", expandRow)
        assertEquals(Role.Button, expandRow!!.config.getOrNull(SemanticsProperties.Role))

        // Expand inline tool checklist
        expandRow.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val expandedNodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        assertTrue(
            "Expected Tools (3/5) header when expanded",
            expandedNodes.any { n -> n.allTexts().any { it == "Tools (3/5)" } },
        )
        assertTrue(
            "Expected tool name and description when expanded",
            expandedNodes.any { n ->
                val texts = n.allTexts()
                texts.any { it == "list_issues" } && texts.any { it == "Search and list repository issues" }
            },
        )

        // Toggle delete_branch (currently disabled -> should invoke enabled = true)
        val deleteBranchNode = expandedNodes.firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Role) == Role.Switch &&
                n.allTexts().any { it == "delete_branch" }
        }
        assertNotNull("Expected Switch row for delete_branch", deleteBranchNode)
        deleteBranchNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals(Triple("mcp_gh", "delete_branch", true), toggledTool)

        // Tap Enable all
        val enableAllNode = expandedNodes.firstOrNull { n ->
            n.allTexts().any { it == "Enable all" }
        }
        assertNotNull("Expected Enable all button", enableAllNode)
        enableAllNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals("mcp_gh" to true, setAllCall)

        // Tap Disable all
        val disableAllNode = expandedNodes.firstOrNull { n ->
            n.allTexts().any { it == "Disable all" }
        }
        assertNotNull("Expected Disable all button", disableAllNode)
        disableAllNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals("mcp_gh" to false, setAllCall)
    }

    private fun findRootForTest(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRootForTest(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun SemanticsNode.allTexts(): List<String> = buildList {
        config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
    }
}
