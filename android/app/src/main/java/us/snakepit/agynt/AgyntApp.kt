package us.snakepit.agynt

import android.app.Application
import android.os.StrictMode
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.backup.BackupSyncService
import us.snakepit.agynt.backup.S3BackupClient
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WorkspaceBackupManager
import us.snakepit.agynt.network.NetworkConnectivityMonitor
import us.snakepit.agynt.data.ActiveTurnContext
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AndroidRollbackCalendarAdapter
import us.snakepit.agynt.data.AndroidRollbackClipboardAdapter
import us.snakepit.agynt.data.AndroidRollbackReminderAdapter
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.data.TurnActionLedgerStore
import us.snakepit.agynt.data.TurnRollbackExecutor
import us.snakepit.agynt.data.WorkspaceManagerRollbackAdapter
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.OrchestrationBatchStore
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.TrustLeaseEngine
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PromptSnippetStore
import us.snakepit.agynt.data.QueuedPromptStore
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.data.UiRecipeStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.mcp.StagedActionProposal
import us.snakepit.agynt.mcp.WebResearchEngine
import us.snakepit.agynt.mcp.WebSearchConfig
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.WorkspaceCheckpointRecorder
import us.snakepit.agynt.microapp.MicroAppStore
import us.snakepit.agynt.orchestration.RemoteOrchestrationCoordinator
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.AppForegroundTracker
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.service.ReminderBootReceiver
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.ssh.SshClientManager
import java.io.File
import java.util.UUID

class AgyntApp : Application() {
    val runtimeManager: ProotRuntimeManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProotRuntimeManager(this).apply {
            onWorkspaceSeeded = {
                syncPersonasToWorkspace()
                syncMcpConfig()
            }
        }
    }
    private val authFlowDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgyAuthFlow(runtimeManager)
    }
    val authFlow: AgyAuthFlow by authFlowDelegate
    lateinit var dbHelper: AgyntDbHelper
        private set
    lateinit var conversationStore: ConversationStore
        private set
    lateinit var permissionRuleStore: PermissionRuleStore
        private set
    lateinit var trustLeaseEngine: TrustLeaseEngine
        private set
    lateinit var personaStore: PersonaStore
        private set
    lateinit var promptSnippetStore: PromptSnippetStore
        private set
    lateinit var reminderStore: ReminderStore
        private set
    lateinit var remoteHostStore: RemoteHostStore
        private set
    lateinit var routineStore: RoutineStore
        private set
    lateinit var queuedPromptStore: QueuedPromptStore
        private set
    lateinit var shareInboxStore: ShareInboxStore
        private set
    lateinit var mcpServerStore: McpServerStore
        private set
    lateinit var orchestrationBatchStore: OrchestrationBatchStore
        private set
    internal lateinit var remoteOrchestrationCoordinator: RemoteOrchestrationCoordinator
        private set
    lateinit var turnActionLedgerStore: TurnActionLedgerStore
        private set
    val turnRollbackExecutor: TurnRollbackExecutor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TurnRollbackExecutor(
            ledgerStore = turnActionLedgerStore,
            reminderAdapter = AndroidRollbackReminderAdapter(this, reminderStore),
            calendarAdapter = AndroidRollbackCalendarAdapter(this),
            clipboardAdapter = AndroidRollbackClipboardAdapter(this),
            workspaceAdapter = WorkspaceManagerRollbackAdapter(workspaceManager),
        )
    }
    @Volatile
    var activeTurnContext: ActiveTurnContext? = null
    @Volatile
    var onSideEffectRecorded: ((String) -> Unit)? = null
    lateinit var uiRecipeStore: UiRecipeStore
        private set
    private val sshKeyVaultDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SshKeyVault(File(filesDir, "vault.json"))
    }
    val sshKeyVault: SshKeyVault by sshKeyVaultDelegate
    private val mcpSecretVaultDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        McpSecretVault(File(filesDir, McpSecretVault.DEFAULT_VAULT_FILENAME))
    }
    val mcpSecretVault: McpSecretVault by mcpSecretVaultDelegate
    lateinit var sshClientManager: SshClientManager
        private set
    val workspaceManager: AssistantWorkspaceManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runtimeManager.workspaceManager.apply {
            checkpointRecorder = object : WorkspaceCheckpointRecorder {
                override fun capturePreMutation(relativePath: String, targetFile: File) {
                    val turn = activeTurnContext ?: return
                    runCatching {
                        turnActionLedgerStore.capturePreMutation(
                            conversationId = turn.conversationId,
                            turnMessageId = turn.turnMessageId,
                            relativePath = relativePath,
                            targetFile = targetFile,
                        )
                    }
                }

                override fun recordPostMutation(relativePath: String, targetFile: File) {
                    val turn = activeTurnContext ?: return
                    runCatching {
                        turnActionLedgerStore.recordPostMutation(
                            conversationId = turn.conversationId,
                            turnMessageId = turn.turnMessageId,
                            relativePath = relativePath,
                            targetFile = targetFile,
                        )
                        onSideEffectRecorded?.invoke(turn.conversationId)
                    }
                }
            }
        }
    }
    val microAppStore: MicroAppStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MicroAppStore(workspaceManager.microAppsDir)
    }
    val preferences: AgyntPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgyntPreferences(
            context = this,
            onDiskOpen = { thread ->
                onPreferencesInit?.invoke(thread)
                testOnPreferencesInitHook?.invoke(thread)
            },
        )
    }
    lateinit var foregroundTracker: AppForegroundTracker
        private set
    private val networkMonitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var networkMonitor: NetworkConnectivityMonitor
        private set
    private val actionGuardBrokerDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ActionGuardBroker(
            hasAllowRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpAllowRule(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveAllowRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpScopedLease24h(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            isInteractiveUiAvailable = { isInteractiveChatActive },
            hasDenyRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpDenyRule(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveDenyRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpDenyGuardrail(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            hasSessionAllowForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpSessionAllow(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveSessionAllowForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpSessionAllow(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            getApprovalStreakForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.getMcpApprovalStreak(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            recordAllowOnceForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.recordMcpAllowOnce(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
        )
    }
    val actionGuardBroker: ActionGuardBroker by actionGuardBrokerDelegate
    val webResearchEngine: WebResearchEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WebResearchEngine(
            httpClient = SharedClients.okHttp,
            configProvider = {
                val provider = preferences.webSearchProvider.value
                val apiKey = if (provider.requiresApiKey) {
                    runCatching {
                        mcpSecretVault.loadSecret(AgyntPreferences.webSearchVaultKeyRef(provider))?.bearerToken
                    }.getOrNull()
                } else {
                    null
                }
                WebSearchConfig(
                    provider = provider,
                    apiKey = apiKey,
                    searxngUrl = preferences.webSearchSearxngUrl.value,
                )
            },
        )
    }

    private fun createPhoneToolBackend(): AndroidPhoneToolBackend = AndroidPhoneToolBackend(
        context = this,
        workspaceManager = workspaceManager,
        reminderStore = reminderStore,
        shareInboxStore = shareInboxStore,
        remoteHostStore = remoteHostStore,
        onDispatchRemoteTask = { hostId, workspacePath, projectId, prompt, background ->
            val handler = remoteTaskDispatcher
            if (handler != null) {
                handler(hostId, workspacePath, projectId, prompt, background)
            } else {
                remoteOrchestrationCoordinator.dispatchRemoteTask(hostId, workspacePath, projectId, prompt, background)
            }
        },
        onRemoteTasksList = { limit, parentConversationId ->
            val handler = remoteTasksLister
            if (handler != null) {
                handler(limit, parentConversationId)
            } else {
                remoteOrchestrationCoordinator.listRemoteTasks(limit, parentConversationId)
            }
        },
        onRemoteTaskStatus = { conversationId ->
            val handler = remoteTaskStatusProvider
            if (handler != null) {
                handler(conversationId)
            } else {
                remoteOrchestrationCoordinator.getRemoteTaskStatus(conversationId)
            }
        },
        onRemoteTaskFollowup = { conversationId, prompt, background ->
            val handler = remoteTaskFollowupDispatcher
            if (handler != null) {
                handler(conversationId, prompt, background)
            } else {
                remoteOrchestrationCoordinator.sendRemoteTaskFollowup(conversationId, prompt, background)
            }
        },
        conversationStore = conversationStore,
        webResearchEngine = webResearchEngine,
        uiRecipeStore = uiRecipeStore,
    )

    val phoneToolRegistry: PhoneToolRegistry by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PhoneToolRegistry(
            backend = createPhoneToolBackend(),
            enabledGroupsProvider = {
                PersonaToolScope.effectiveToolGroups(
                    globalEnabled = preferences.enabledToolGroups.value,
                    personaEnabled = activePersonaToolGroups,
                )
            },
            actionGuardBroker = actionGuardBroker,
            activeTurnContextProvider = { activeTurnContext },
            ledgerRecorder = { input ->
                turnActionLedgerStore.recordSideEffect(
                    conversationId = input.conversationId,
                    turnMessageId = input.turnMessageId,
                    toolName = input.toolName,
                    actionKind = input.actionKind,
                    reversible = input.reversible,
                    title = input.title,
                    summary = input.summary,
                    inversePayloadJson = input.inversePayloadJson,
                    toolCallId = input.toolCallId,
                )
                onSideEffectRecorded?.invoke(input.conversationId)
            },
        )
    }

    fun effectiveToolGroupsForPersona(personaSlug: String): Set<PhoneToolGroup> {
        val persona = runCatching { personaStore.getPersonaBySlug(personaSlug) }.getOrNull()
            ?: BuiltinPersonas.defaults().firstOrNull { it.slug == personaSlug }
        return PersonaToolScope.effectiveToolGroups(
            globalEnabled = preferences.enabledToolGroups.value,
            personaEnabled = persona?.enabledToolGroups,
        )
    }

    fun effectiveMcpServersForPersona(personaSlug: String): List<McpServerRecord> {
        val persona = runCatching { personaStore.getPersonaBySlug(personaSlug) }.getOrNull()
            ?: BuiltinPersonas.defaults().firstOrNull { it.slug == personaSlug }
        val allowedIds = persona?.allowedMcpServerIds ?: emptySet()
        return PersonaToolScope.effectiveMcpServers(
            globalServers = mcpServerStore.listServers(),
            allowedServerIds = allowedIds,
        )
    }

    fun createPersonaScopedMcpServer(
        personaSlug: String,
        allowInteractiveUi: Boolean = false,
        onStageAction: ((StagedActionProposal) -> Boolean)? = null,
    ): AgyntAndroidMcpServer {
        val scopedBroker = ActionGuardBroker(
            hasAllowRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpAllowRule(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveAllowRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpScopedLease24h(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            isInteractiveUiAvailable = { allowInteractiveUi && isInteractiveChatActive },
            onStageAction = onStageAction,
            hasDenyRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpDenyRule(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveDenyRuleForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpDenyGuardrail(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            hasSessionAllowForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.hasMcpSessionAllow(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            saveSessionAllowForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.saveMcpSessionAllow(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            getApprovalStreakForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.getMcpApprovalStreak(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
            recordAllowOnceForCall = { toolName, rawArgsJson ->
                trustLeaseEngine.recordMcpAllowOnce(MCP_RULE_SCOPE, toolName, rawArgsJson)
            },
        )
        val scopedRegistry = PhoneToolRegistry(
            backend = createPhoneToolBackend(),
            enabledGroupsProvider = { effectiveToolGroupsForPersona(personaSlug) },
            actionGuardBroker = scopedBroker,
            activeTurnContextProvider = { activeTurnContext },
            ledgerRecorder = { input ->
                turnActionLedgerStore.recordSideEffect(
                    conversationId = input.conversationId,
                    turnMessageId = input.turnMessageId,
                    toolName = input.toolName,
                    actionKind = input.actionKind,
                    reversible = input.reversible,
                    title = input.title,
                    summary = input.summary,
                    inversePayloadJson = input.inversePayloadJson,
                    toolCallId = input.toolCallId,
                )
                onSideEffectRecorded?.invoke(input.conversationId)
            },
        )
        return AgyntAndroidMcpServer(
            toolRegistry = scopedRegistry,
            serverVersion = BuildConfig.VERSION_NAME,
            scope = appScope,
        )
    }
    private val mcpServerDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgyntAndroidMcpServer(
            toolRegistry = phoneToolRegistry,
            serverVersion = BuildConfig.VERSION_NAME,
        )
    }
    val mcpServer: AgyntAndroidMcpServer by mcpServerDelegate
    private val workspaceBackupManagerDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WorkspaceBackupManager(
            context = this,
            dbHelper = dbHelper,
            workspaceManager = workspaceManager,
            preferences = preferences,
            sshKeyVault = sshKeyVault,
            mcpSecretVault = mcpSecretVault,
        )
    }
    val workspaceBackupManager: WorkspaceBackupManager by workspaceBackupManagerDelegate
    lateinit var webDavClient: WebDavClient
        private set
    lateinit var s3BackupClient: S3BackupClient
        private set
    private val ntfyPushSubscriberDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NtfyPushSubscriber(
            context = this,
            preferences = preferences,
            sshKeyVault = sshKeyVault,
            routineStore = routineStore,
            onInboxUpdated = { onInboxChanged?.invoke() },
        )
    }
    val ntfyPushSubscriber: NtfyPushSubscriber by ntfyPushSubscriberDelegate

    @Volatile
    var onBackupSyncFinished: (() -> Unit)? = null

    internal val isMcpServerInitialized: Boolean
        get() = mcpServerDelegate.isInitialized()

    internal val isWorkspaceBackupManagerInitialized: Boolean
        get() = workspaceBackupManagerDelegate.isInitialized()

    internal val isSshKeyVaultInitialized: Boolean
        get() = sshKeyVaultDelegate.isInitialized()

    internal val isMcpSecretVaultInitialized: Boolean
        get() = mcpSecretVaultDelegate.isInitialized()

    internal val isNtfyPushSubscriberInitialized: Boolean
        get() = ntfyPushSubscriberDelegate.isInitialized()

    internal val isActionGuardBrokerInitialized: Boolean
        get() = actionGuardBrokerDelegate.isInitialized()

    internal val isAuthFlowInitialized: Boolean
        get() = authFlowDelegate.isInitialized()

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var startupInitJob: Job
        private set

    lateinit var mcpInitJob: Job
        private set

    private val mcpConfigLock = Any()

    @Volatile
    internal var onMcpConfigSync: ((Thread) -> Unit)? = null

    @Volatile
    internal var onPreferencesInit: ((Thread) -> Unit)? = null

    @Volatile
    internal var onStartupBackgroundStep: ((step: String, thread: Thread) -> Unit)? = null

    @Volatile
    var remoteTaskDispatcher: ((hostId: String?, workspacePath: String?, projectId: String?, prompt: String, background: Boolean) -> String)? = null

    @Volatile
    var remoteTasksLister: ((limit: Int, parentConversationId: String?) -> String)? = null

    @Volatile
    var remoteTaskStatusProvider: ((conversationId: String) -> String)? = null

    @Volatile
    var remoteTaskFollowupDispatcher: ((conversationId: String, prompt: String, background: Boolean) -> String)? = null

    @Volatile
    var onInboxChanged: (() -> Unit)? = null

    @Volatile
    var onPushStateChanged: (() -> Unit)? = null

    @Volatile
    var onRoutineFinished: ((routineId: String, title: String, status: String, summary: String) -> Unit)? = null

    @Volatile
    var onQuotaQueueChanged: ((conversationId: String?) -> Unit)? = null

    @Volatile
    var onStopActiveSession: (() -> Unit)? = null

    @Volatile
    var onVoiceCockpitMediaAction: ((us.snakepit.agynt.voice.VoiceCockpitMediaAction) -> Unit)? = null

    @Volatile
    var onVoiceCockpitTimeout: (() -> Unit)? = null

    @Volatile
    var onResolveAcpPermission: ((conversationId: String, requestId: String, decision: PermissionDecision, isRemoteHandoff: Boolean) -> Boolean)? = null

    @Volatile
    var onDispatchInlineReply: ((conversationId: String?, itemId: String?, replyText: String) -> Boolean)? = null

    @Volatile
    var isSessionActive: Boolean = false

    @Volatile
    var isInteractiveChatActive: Boolean = false

    @Volatile
    var activePersonaToolGroups: Set<PhoneToolGroup>? = null

    @Volatile
    var activePersonaSlug: String = BuiltinPersonas.SLUG_AGYNT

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

        dbHelper = AgyntDbHelper(this)
        testOnDbAccessHook?.let { hook -> dbHelper.onDbAccess = hook }
        conversationStore = ConversationStore(dbHelper)
        permissionRuleStore = PermissionRuleStore(dbHelper)
        trustLeaseEngine = TrustLeaseEngine(permissionRuleStore)
        personaStore = PersonaStore(dbHelper)
        promptSnippetStore = PromptSnippetStore(dbHelper)
        reminderStore = ReminderStore(dbHelper)
        remoteHostStore = RemoteHostStore(dbHelper)
        routineStore = RoutineStore(dbHelper)
        queuedPromptStore = QueuedPromptStore(dbHelper)
        shareInboxStore = ShareInboxStore(dbHelper)
        mcpServerStore = McpServerStore(dbHelper)
        orchestrationBatchStore = OrchestrationBatchStore(dbHelper)
        turnActionLedgerStore = TurnActionLedgerStore(
            dbHelper = dbHelper,
            checkpointsDir = File(filesDir, "workspace_checkpoints"),
        )
        uiRecipeStore = UiRecipeStore(dbHelper)
        sshClientManager = SshClientManager()
        webDavClient = WebDavClient()
        s3BackupClient = S3BackupClient()
        remoteOrchestrationCoordinator = RemoteOrchestrationCoordinator(
            context = this,
            appScope = appScope,
            conversationStore = conversationStore,
            remoteHostStore = remoteHostStore,
            routineStore = routineStore,
            batchStore = orchestrationBatchStore,
            sshClient = sshClientManager,
            sshKeyVaultProvider = { sshKeyVault },
            runtimeManagerProvider = { runtimeManager },
            workspaceManagerProvider = { workspaceManager },
            preferencesProvider = { preferences },
            onSyncMcpConfig = { syncMcpConfig() },
            onInboxChanged = { onInboxChanged?.invoke() },
            onSessionActiveChanged = { active -> isSessionActive = active },
            trustLeaseEngine = trustLeaseEngine,
        )
        remoteTaskDispatcher = { hostId, workspacePath, projectId, prompt, background ->
            remoteOrchestrationCoordinator.dispatchRemoteTask(hostId, workspacePath, projectId, prompt, background)
        }
        remoteTasksLister = { limit, parentConversationId ->
            remoteOrchestrationCoordinator.listRemoteTasks(limit, parentConversationId)
        }
        remoteTaskStatusProvider = { conversationId ->
            remoteOrchestrationCoordinator.getRemoteTaskStatus(conversationId)
        }
        remoteTaskFollowupDispatcher = { conversationId, prompt, background ->
            remoteOrchestrationCoordinator.sendRemoteTaskFollowup(conversationId, prompt, background)
        }
        networkMonitor = NetworkConnectivityMonitor(this, networkMonitorScope)
        networkMonitor.start()

        networkMonitorScope.launch(Dispatchers.IO) {
            networkMonitor.dnsChanges.collect { dnsServers ->
                val rootfsDir = File(filesDir, "rootfs")
                if (rootfsDir.isDirectory) {
                    runCatching { runtimeManager.syncResolvConf(dnsServers) }
                }
            }
        }
        networkMonitorScope.launch(Dispatchers.IO) {
            networkMonitor.validatedOnlineEvents.collect { status ->
                if (!status.isOnline) return@collect
                runCatching {
                    val prefs = preferences
                    if (prefs.pendingDeferredBackup.value &&
                        prefs.webdavAutoSyncEnabled.value &&
                        prefs.hasConfiguredCloudBackupEndpoint()
                    ) {
                        BackupSyncService.start(this@AgyntApp)
                    }
                }
            }
        }

        val startupDispatcher = testStartupDispatcher ?: Dispatchers.IO
        startupInitJob = appScope.launch(startupDispatcher) {
            val prefs = preferences
            prefs.hydrate()
            val prefsThread = Thread.currentThread()
            onStartupBackgroundStep?.invoke(STEP_PREFERENCES, prefsThread)
            testOnStartupStepHook?.invoke(STEP_PREFERENCES, prefsThread)
            runCatching {
                UnifiedPushManager.autoConfigureIfEligible(this@AgyntApp, prefs)
                val upThread = Thread.currentThread()
                onStartupBackgroundStep?.invoke(STEP_UNIFIED_PUSH, upThread)
                testOnStartupStepHook?.invoke(STEP_UNIFIED_PUSH, upThread)
            }.onFailure { t -> logStartupWarning(STEP_UNIFIED_PUSH, t) }
            runCatching {
                ntfyPushSubscriber.syncWithPreferences()
                val ntfyThread = Thread.currentThread()
                onStartupBackgroundStep?.invoke(STEP_NTFY_SYNC, ntfyThread)
                testOnStartupStepHook?.invoke(STEP_NTFY_SYNC, ntfyThread)
            }.onFailure { t -> logStartupWarning(STEP_NTFY_SYNC, t) }
            runCatching {
                ReminderBootReceiver.rescheduleAll(this@AgyntApp)
                val reschedThread = Thread.currentThread()
                onStartupBackgroundStep?.invoke(STEP_RESCHEDULE_ALL, reschedThread)
                testOnStartupStepHook?.invoke(STEP_RESCHEDULE_ALL, reschedThread)
            }.onFailure { t -> logStartupWarning(STEP_RESCHEDULE_ALL, t) }
        }
        mcpInitJob = appScope.launch(startupDispatcher) {
            val seeded = syncPersonasToWorkspaceInternal()
            if (activePersonaToolGroups == null) {
                activePersonaToolGroups = seeded.firstOrNull { it.isDefaultAgynt }?.enabledToolGroups
            }
            val personaThread = Thread.currentThread()
            onStartupBackgroundStep?.invoke(STEP_PERSONAS, personaThread)
            testOnStartupStepHook?.invoke(STEP_PERSONAS, personaThread)
            runCatching { mcpServer.start() }
                .onFailure { t -> logStartupWarning("mcp_server_start", t) }
            syncMcpConfig()
            startupInitJob.join()
        }
    }

    fun syncPersonasToWorkspace() {
        syncPersonasToWorkspaceInternal()
    }

    private fun syncPersonasToWorkspaceInternal(): List<PersonaRecord> {
        synchronized(mcpConfigLock) {
            return runCatching {
                val all = personaStore.seedBuiltinsIfMissing()
                workspaceManager.syncAllPersonas(all)
                all
            }.onFailure { t ->
                logStartupWarning(STEP_PERSONAS, t)
            }.getOrDefault(emptyList())
        }
    }

    private fun logStartupWarning(step: String, error: Throwable) {
        val redacted = SecretRedactor.redact(error.message ?: error::class.java.simpleName).take(200)
        runCatching {
            Log.w(TAG, "Startup step '$step' failed (${error::class.java.simpleName}): $redacted")
        }
    }

    fun createIsolatedMcpConfigFile(
        personaSlug: String,
        loopbackServer: AgyntAndroidMcpServer?,
        prefix: String = "mcp_config",
    ): File {
        runtimeManager.paths.tmpDir.mkdirs()
        val isolatedFile = File(
            runtimeManager.paths.tmpDir,
            "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(12)}.json",
        )
        syncMcpConfig(
            loopbackServerOverride = loopbackServer,
            personaSlug = personaSlug,
            targetConfigFile = isolatedFile,
            includeLoopback = loopbackServer != null,
        )
        return isolatedFile
    }

    fun syncMcpConfig(
        removedNames: Set<String> = emptySet(),
        loopbackServerOverride: AgyntAndroidMcpServer? = null,
        personaSlug: String? = null,
        targetConfigFile: File? = null,
        includeLoopback: Boolean = true,
    ) {
        synchronized(mcpConfigLock) {
            onMcpConfigSync?.invoke(Thread.currentThread())
            val activeLoopback = if (!includeLoopback) {
                null
            } else {
                loopbackServerOverride ?: run {
                    if (!mcpServer.isRunning) {
                        runCatching { mcpServer.start() }
                    }
                    mcpServer
                }
            }
            val cfgFile = targetConfigFile
                ?: File(runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json")
            val effectiveSlug = personaSlug?.trim()?.takeIf { it.isNotEmpty() } ?: activePersonaSlug
            runCatching {
                val allServers = mcpServerStore.listServers()
                val effectiveIds = effectiveMcpServersForPersona(effectiveSlug).map { it.serverId }.toSet()
                val managedConfigs = allServers.map { record ->
                    val isEffective = record.enabled && record.serverId in effectiveIds
                    val secret = if (isEffective && !record.vaultKeyRef.isNullOrBlank()) {
                        runCatching { mcpSecretVault.loadSecret(record.vaultKeyRef) }.getOrNull()
                    } else {
                        null
                    }
                    ManagedMcpServerConfig(
                        name = record.name,
                        transport = record.transport,
                        enabled = isEffective,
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
                    loopbackServerUrl = activeLoopback?.takeIf { it.isRunning }?.serverUrl,
                    loopbackBearerToken = activeLoopback?.takeIf { it.isRunning }?.bearerToken,
                    managedServers = managedConfigs,
                    knownManagedNames = knownNames,
                )
            }
        }
    }

    override fun onTerminate() {
        if (::networkMonitor.isInitialized) {
            networkMonitor.stop()
        }
        networkMonitorScope.cancel()
        appScope.cancel()
        runBlocking {
            withTimeoutOrNull(3_000L) {
                if (::startupInitJob.isInitialized) startupInitJob.join()
                if (::mcpInitJob.isInitialized) mcpInitJob.join()
            }
        }
        if (ntfyPushSubscriberDelegate.isInitialized()) {
            ntfyPushSubscriber.stop()
        }
        if (mcpServerDelegate.isInitialized()) {
            mcpServer.stop()
        }
        if (::dbHelper.isInitialized) {
            runCatching { dbHelper.close() }
        }
        super.onTerminate()
    }

    companion object {
        private const val TAG = "AgyntApp"
        const val MCP_RULE_SCOPE = "local_mcp"
        internal const val STEP_PREFERENCES = "preferences"
        internal const val STEP_PERSONAS = "personas"
        internal const val STEP_UNIFIED_PUSH = "unified_push"
        internal const val STEP_NTFY_SYNC = "ntfy_sync"
        internal const val STEP_RESCHEDULE_ALL = "reschedule_all"

        @Volatile
        internal var testOnDbAccessHook: ((Thread) -> Unit)? = null

        @Volatile
        internal var testOnPreferencesInitHook: ((Thread) -> Unit)? = null

        @Volatile
        internal var testOnStartupStepHook: ((step: String, thread: Thread) -> Unit)? = null

        @Volatile
        internal var testStartupDispatcher: CoroutineDispatcher? = null
    }
}
