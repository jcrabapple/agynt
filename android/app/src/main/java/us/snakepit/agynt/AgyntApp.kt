package us.snakepit.agynt

import android.app.Application
import android.os.StrictMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import us.snakepit.agynt.backup.BackupSyncScheduler
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.AppForegroundTracker
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.ssh.SshClientManager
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
    lateinit var personaStore: PersonaStore
        private set
    lateinit var reminderStore: ReminderStore
        private set
    lateinit var remoteHostStore: RemoteHostStore
        private set
    lateinit var routineStore: RoutineStore
        private set
    lateinit var shareInboxStore: ShareInboxStore
        private set
    lateinit var mcpServerStore: McpServerStore
        private set
    lateinit var sshKeyVault: SshKeyVault
        private set
    lateinit var mcpSecretVault: McpSecretVault
        private set
    lateinit var sshClientManager: SshClientManager
        private set
    lateinit var ntfyPushSubscriber: NtfyPushSubscriber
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
    lateinit var workspaceBackupManager: WorkspaceBackupManager
        private set
    lateinit var webDavClient: WebDavClient
        private set

    @Volatile
    var onBackupSyncFinished: (() -> Unit)? = null

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var mcpInitJob: Job
        private set

    private val mcpConfigLock = Any()

    @Volatile
    internal var onMcpConfigSync: ((Thread) -> Unit)? = null

    @Volatile
    var remoteTaskDispatcher: ((hostId: String, workspacePath: String, prompt: String, background: Boolean) -> String)? = null

    @Volatile
    var onInboxChanged: (() -> Unit)? = null

    @Volatile
    var onPushStateChanged: (() -> Unit)? = null

    @Volatile
    var onRoutineFinished: ((routineId: String, title: String, status: String, summary: String) -> Unit)? = null

    @Volatile
    var onStopActiveSession: (() -> Unit)? = null

    @Volatile
    var isSessionActive: Boolean = false

    @Volatile
    var isInteractiveChatActive: Boolean = false

    @Volatile
    var activePersonaToolGroups: Set<PhoneToolGroup>? = null

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )
        }
        foregroundTracker = AppForegroundTracker()
        registerActivityLifecycleCallbacks(foregroundTracker)

        runtimeManager = ProotRuntimeManager(this)
        authFlow = AgyAuthFlow(runtimeManager)
        dbHelper = AgyntDbHelper(this)
        conversationStore = ConversationStore(dbHelper)
        permissionRuleStore = PermissionRuleStore(dbHelper)
        personaStore = PersonaStore(dbHelper)
        val seededPersonas = runCatching { personaStore.seedBuiltinsIfMissing() }.getOrDefault(emptyList())
        activePersonaToolGroups = seededPersonas.firstOrNull { it.isDefaultAgynt }?.enabledToolGroups
        reminderStore = ReminderStore(dbHelper)
        remoteHostStore = RemoteHostStore(dbHelper)
        routineStore = RoutineStore(dbHelper)
        shareInboxStore = ShareInboxStore(dbHelper)
        mcpServerStore = McpServerStore(dbHelper)
        sshKeyVault = SshKeyVault(File(filesDir, "vault.json"))
        mcpSecretVault = McpSecretVault(File(filesDir, McpSecretVault.DEFAULT_VAULT_FILENAME))
        sshClientManager = SshClientManager()
        workspaceManager = runtimeManager.workspaceManager
        preferences = AgyntPreferences(this)
        workspaceBackupManager = WorkspaceBackupManager(
            context = this,
            dbHelper = dbHelper,
            workspaceManager = workspaceManager,
            preferences = preferences,
            sshKeyVault = sshKeyVault,
            mcpSecretVault = mcpSecretVault,
        )
        webDavClient = WebDavClient()
        appScope.launch(Dispatchers.IO) {
            BackupSyncScheduler.syncSchedule(this@AgyntApp, preferences)
        }
        ntfyPushSubscriber = NtfyPushSubscriber(
            context = this,
            preferences = preferences,
            sshKeyVault = sshKeyVault,
            routineStore = routineStore,
            onInboxUpdated = { onInboxChanged?.invoke() },
        )
        UnifiedPushManager.autoConfigureIfEligible(this, preferences)
        ntfyPushSubscriber.syncWithPreferences()

        actionGuardBroker = ActionGuardBroker(
            hasAllowRule = { toolName ->
                permissionRuleStore.hasAllowRule(MCP_RULE_SCOPE, toolName)
            },
            saveAllowRule = { toolName ->
                permissionRuleStore.upsertAllowRule(MCP_RULE_SCOPE, toolName)
            },
            isInteractiveUiAvailable = { isInteractiveChatActive },
        )
        val backend = AndroidPhoneToolBackend(
            context = this,
            workspaceManager = workspaceManager,
            reminderStore = reminderStore,
            shareInboxStore = shareInboxStore,
            remoteHostStore = remoteHostStore,
            onDispatchRemoteTask = { hostId, workspacePath, prompt, background ->
                val handler = remoteTaskDispatcher
                    ?: throw IllegalStateException("Agynt UI is not ready to start remote tasks.")
                handler(hostId, workspacePath, prompt, background)
            },
        )
        phoneToolRegistry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = {
                PersonaToolScope.effectiveToolGroups(
                    globalEnabled = preferences.enabledToolGroups.value,
                    personaEnabled = activePersonaToolGroups,
                )
            },
            actionGuardBroker = actionGuardBroker,
        )
        mcpServer = AgyntAndroidMcpServer(
            toolRegistry = phoneToolRegistry,
            serverVersion = BuildConfig.VERSION_NAME,
        )

        runtimeManager.onWorkspaceSeeded = {
            syncPersonasToWorkspace()
            syncMcpConfig()
        }
        mcpInitJob = appScope.launch {
            syncPersonasToWorkspace()
            runCatching { mcpServer.start() }
            syncMcpConfig()
        }
    }

    fun syncPersonasToWorkspace() {
        synchronized(mcpConfigLock) {
            runCatching {
                val all = personaStore.seedBuiltinsIfMissing()
                workspaceManager.syncAllPersonas(all)
            }
        }
    }

    fun syncMcpConfig(removedNames: Set<String> = emptySet()) {
        synchronized(mcpConfigLock) {
            onMcpConfigSync?.invoke(Thread.currentThread())
            if (!mcpServer.isRunning) {
                runCatching { mcpServer.start() }
            }
            val cfgFile = File(runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json")
            runCatching {
                val allServers = mcpServerStore.listServers()
                val managedConfigs = allServers.map { record ->
                    val secret = if (record.enabled && !record.vaultKeyRef.isNullOrBlank()) {
                        runCatching { mcpSecretVault.loadSecret(record.vaultKeyRef) }.getOrNull()
                    } else {
                        null
                    }
                    ManagedMcpServerConfig(
                        name = record.name,
                        transport = record.transport,
                        enabled = record.enabled,
                        endpointUrl = record.endpointUrl,
                        command = record.command,
                        args = record.args,
                        bearerToken = secret?.bearerToken,
                        headers = secret?.headers.orEmpty(),
                        env = secret?.env.orEmpty(),
                    )
                }
                val knownNames = allServers.map { it.name }.toSet() + removedNames
                McpConfigRegistrar.syncManagedServers(
                    configFile = cfgFile,
                    loopbackServerUrl = if (mcpServer.isRunning) mcpServer.serverUrl else null,
                    loopbackBearerToken = if (mcpServer.isRunning) mcpServer.bearerToken else null,
                    managedServers = managedConfigs,
                    knownManagedNames = knownNames,
                )
            }
        }
    }

    override fun onTerminate() {
        appScope.cancel()
        ntfyPushSubscriber.stop()
        mcpServer.stop()
        super.onTerminate()
    }

    companion object {
        const val MCP_RULE_SCOPE = "local_mcp"
    }
}
