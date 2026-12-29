package us.snakepit.agynt

import android.app.Application
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.service.AppForegroundTracker
import java.io.File

class AgyntApp : Application() {
    lateinit var runtimeManager: ProotRuntimeManager
        private set
    lateinit var authFlow: AgyAuthFlow
        private set
    lateinit var dbHelper: AgyntDbHelper
        private set
    lateinit var conversationStore: ConversationStore
        private set
    lateinit var permissionRuleStore: PermissionRuleStore
        private set
    lateinit var reminderStore: ReminderStore
        private set
    lateinit var shareInboxStore: ShareInboxStore
        private set
    lateinit var workspaceManager: AssistantWorkspaceManager
        private set
    lateinit var preferences: AgyntPreferences
        private set
    lateinit var foregroundTracker: AppForegroundTracker
        private set
    lateinit var actionGuardBroker: ActionGuardBroker
        private set
    lateinit var phoneToolRegistry: PhoneToolRegistry
        private set
    lateinit var mcpServer: AgyntAndroidMcpServer
        private set

    override fun onCreate() {
        super.onCreate()
        foregroundTracker = AppForegroundTracker()
        registerActivityLifecycleCallbacks(foregroundTracker)

        runtimeManager = ProotRuntimeManager(this)
        authFlow = AgyAuthFlow(runtimeManager)
        dbHelper = AgyntDbHelper(this)
        conversationStore = ConversationStore(dbHelper)
        permissionRuleStore = PermissionRuleStore(dbHelper)
        reminderStore = ReminderStore(dbHelper)
        shareInboxStore = ShareInboxStore(dbHelper)
        workspaceManager = runtimeManager.workspaceManager
        preferences = AgyntPreferences(this)

        actionGuardBroker = ActionGuardBroker(
            hasAllowRule = { toolName ->
                permissionRuleStore.hasAllowRule(MCP_RULE_SCOPE, toolName)
            },
            saveAllowRule = { toolName ->
                permissionRuleStore.upsertAllowRule(MCP_RULE_SCOPE, toolName)
            },
        )
        val backend = AndroidPhoneToolBackend(
            context = this,
            workspaceManager = workspaceManager,
            reminderStore = reminderStore,
            shareInboxStore = shareInboxStore,
        )
        phoneToolRegistry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { preferences.enabledToolGroups.value },
            actionGuardBroker = actionGuardBroker,
        )
        mcpServer = AgyntAndroidMcpServer(
            toolRegistry = phoneToolRegistry,
            serverVersion = BuildConfig.VERSION_NAME,
        )
        runCatching { mcpServer.start() }

        runtimeManager.onWorkspaceSeeded = { syncMcpConfig() }
        syncMcpConfig()
    }

    fun syncMcpConfig() {
        if (!mcpServer.isRunning) return
        val cfgFile = File(runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json")
        runCatching {
            McpConfigRegistrar.registerLoopbackServer(
                configFile = cfgFile,
                serverUrl = mcpServer.serverUrl,
                bearerToken = mcpServer.bearerToken,
            )
        }
    }

    override fun onTerminate() {
        mcpServer.stop()
        super.onTerminate()
    }

    companion object {
        const val MCP_RULE_SCOPE = "local_mcp"
    }
}
