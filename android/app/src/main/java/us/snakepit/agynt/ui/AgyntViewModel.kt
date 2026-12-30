package us.snakepit.agynt.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.backup.BackupSecurityDiff
import us.snakepit.agynt.backup.BackupSyncScheduler
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.backup.RestoreResult
import us.snakepit.agynt.backup.RestoreWithSecurityReport
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WebDavCredentials
import us.snakepit.agynt.backup.WrongPassphraseException
import us.snakepit.agynt.service.ReminderScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ChatErrorMapper
import us.snakepit.agynt.acp.ChatRecoveryAction
import us.snakepit.agynt.acp.ChatRecoveryState
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationExporter
import us.snakepit.agynt.data.ConversationPersistSnapshot
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationSearchHit
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.ExportFormat
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.PendingActionGuard
import android.provider.OpenableColumns
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.MemoryBriefFileSummary
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.memory.PersonalizationRules
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import us.snakepit.agynt.memory.SessionDistillationEngine
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.memory.SkillGitHubImporter
import java.io.IOException
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.AndroidSystemDoctorProbe
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.IdleProcessReaper
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.ShareAttachmentIngestor
import us.snakepit.agynt.service.SharePromptFormatter
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.ssh.MissingSshCredentialsException
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.RemoteWorkspaceFileCache
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshExecAcpTransport
import us.snakepit.agynt.ssh.ProbeLegState
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.VoiceSpeechFormatter
import us.snakepit.agynt.voice.VoiceTurnAction
import us.snakepit.agynt.voice.VoiceTurnCoordinator
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.File
import java.util.UUID

private data class GuardNotificationState(
    val session: SessionUiState,
    val guard: PendingActionGuard?,
    val inForeground: Boolean,
    val overlayShowing: Boolean,
)

class AgyntViewModel internal constructor(
    application: Application,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val remoteDiffFetcher: suspend (RemoteHostRecord, SshAuthConfig, String) -> String = { host, auth, workspace ->
        (application as AgyntApp).sshClientManager.fetchGitDiff(host, auth, workspace)
    },
    private val localTransportFactory: ((agentSlug: String, onBeforeConnect: () -> Unit) -> AcpTransport)? = null,
    private val remoteTransportFactory: ((RemoteHostRecord, SshAuthConfig, String) -> AcpTransport)? = null,
    private val cloudTransportFactory: ((String?, String) -> AcpTransport)? = null,
    private val sshKeyVaultOverride: us.snakepit.agynt.security.SshKeyVault? = null,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, Dispatchers.IO)

    private val app = application as AgyntApp
    private val runtimeManager = app.runtimeManager
    private val authFlow = app.authFlow
    private val conversationStore = app.conversationStore
    private val permissionRuleStore = app.permissionRuleStore
    private val personaStore = app.personaStore
    private val remoteHostStore = app.remoteHostStore
    private val routineStore = app.routineStore
    private val reminderStore = app.reminderStore
    private val shareInboxStore = app.shareInboxStore
    private val mcpServerStore = app.mcpServerStore
    private val sshKeyVault = sshKeyVaultOverride ?: app.sshKeyVault
    private val mcpSecretVault = app.mcpSecretVault
    private val mcpConnectionTester = McpConnectionTester(
        clientVersion = BuildConfig.VERSION_NAME,
        prootExecutableChecker = { executable ->
            runtimeManager.runProotOneShot(
                command = listOf("/bin/sh", "-c", "command -v -- \"\$1\"", "--", executable),
                guestCwd = AgyCliContract.GUEST_HOME,
                timeoutMs = 10_000L,
            )
        },
    )
    private val sshClient = app.sshClientManager
    private val ntfySubscriber = app.ntfyPushSubscriber
    private val workspaceManager = app.workspaceManager
    private val attachmentStagingManager = AttachmentStagingManager(workspaceManager.workspaceDir)
    private val skillGitHubImporter = SkillGitHubImporter()
    private val backupManager = app.workspaceBackupManager
    private val webDavClient = app.webDavClient
    private val preferences = app.preferences
    private val foregroundTracker = app.foregroundTracker
    private val actionGuardBroker = app.actionGuardBroker
    private val backupJson = Json { ignoreUnknownKeys = true }

    @Volatile
    private var isRestoringWorkspace: Boolean = false

    private var localAgentSlug: String = BuiltinPersonas.SLUG_AGYNT
    private var localTransport: AcpTransport = createLocalTransport(localAgentSlug)
    private var localController: AcpSessionController = createLocalController(localTransport)
    private var localStateObserverJob: Job? = null

    private val remoteSessionPool = RemoteSessionPool(maxHandles = RemoteSessionPool.DEFAULT_MAX_HANDLES)
    private var navigateFolderJob: Job? = null
    private val remoteFilesCacheController = RemoteWorkspaceFileCache(
        scope = viewModelScope,
        fetchAllFiles = { hostId, workspace ->
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) }
                ?: throw MissingSshCredentialsException("Host or SSH key unavailable.")
            sshClient.listWorkspaceFiles(
                host = host,
                authProvider = { loadAuthForHost(host) },
                workspacePath = workspace,
                query = "",
                maxResults = 400,
            )
        },
        onState = { files, loading, error ->
            if (loading) {
                _remoteFilesLoading.value = true
                _remoteFilesError.value = null
            } else if (error != null) {
                _remoteFiles.value = emptyList()
                _remoteFilesError.value = if (error is MissingSshCredentialsException) {
                    ChatErrorMapper.mapRemoteFilesError(rawMessage = "Host or SSH key unavailable.")
                } else {
                    ChatErrorMapper.mapRemoteFilesError(error)
                }
                _remoteFilesLoading.value = false
            } else {
                _remoteFiles.value = files
                _remoteFilesError.value = null
                _remoteFilesLoading.value = false
            }
        },
        isActiveTarget = { hostId, workspace ->
            _activeHostId.value == hostId && _activeWorkspacePath.value == workspace
        },
    )
    private var lastSpokenMessageId: String? = null
    private var wasStreamingForVoice: Boolean = false
    private var dictationBaseDraft: String = ""

    private val idleReaper = IdleProcessReaper(
        scope = viewModelScope,
        timeoutMsProvider = { preferences.idleTimeoutMinutes.value * 60_000L },
        onTimeout = { sleepRuntimeNow() },
    )

    val bootstrapState: StateFlow<BootstrapState> = runtimeManager.state
    val storageMetrics: StateFlow<StorageMetrics?> = runtimeManager.storageMetrics
    val authState: StateFlow<AuthUiState> = authFlow.state
    val bootstrapLogs: StateFlow<List<String>> = runtimeManager.logLines
    val themePreset: StateFlow<AgyntThemePreset> = preferences.themePreset
    val keepaliveEnabled: StateFlow<Boolean> = preferences.keepaliveEnabled
    val idleTimeoutMinutes: StateFlow<Int> = preferences.idleTimeoutMinutes
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = preferences.enabledToolGroups
    val hasCompletedPersonalization: StateFlow<Boolean> = preferences.hasCompletedPersonalization
    private val _backupSoulRestoreCount = MutableStateFlow(0)
    val backupSoulRestoreCount: StateFlow<Int> = _backupSoulRestoreCount.asStateFlow()
    val ntfyEnabled: StateFlow<Boolean> = preferences.ntfyEnabled
    val ntfyServerUrl: StateFlow<String> = preferences.ntfyServerUrl
    val ntfyTopic: StateFlow<String> = preferences.ntfyTopic
    val ntfyConnected: StateFlow<Boolean> = ntfySubscriber.isConnected
    val upEndpoint: StateFlow<String?> = preferences.upEndpoint
    val upRegistrationError: StateFlow<String?> = preferences.upRegistrationError
    private val _detectedPushDistributor = MutableStateFlow<UnifiedPushDistributor?>(null)
    val detectedPushDistributor: StateFlow<UnifiedPushDistributor?> = _detectedPushDistributor.asStateFlow()
    val pendingActionGuard: StateFlow<PendingActionGuard?> = actionGuardBroker.pendingGuard

    private val voiceEngine: AndroidVoiceEngine = AndroidVoiceEngine(
        context = app,
        initialSpeed = preferences.voiceSpeed.value,
        initialVoiceId = preferences.voiceId.value,
        onDictationPartial = { partial -> handleDictationPartial(partial) },
        onDictationFinal = { finalText -> handleDictationFinal(finalText) },
        onVoiceModeUtterance = { utterance -> handleVoiceUtterance(utterance) },
        onVoiceRecoveryError = { banner ->
            if (!voiceEngine.state.value.isActive) {
                _voiceRecoveryBanner.value = banner
            }
        },
        onSpeedChanged = { speed -> preferences.setVoiceSpeed(speed) },
        onVoiceSelected = { id -> preferences.setVoiceId(id) },
    )
    val voiceState: StateFlow<VoiceModeUiState> = voiceEngine.state

    private val _voiceRecoveryBanner = MutableStateFlow<VoiceRecoveryBannerState?>(null)
    val voiceRecoveryBanner: StateFlow<VoiceRecoveryBannerState?> = _voiceRecoveryBanner.asStateFlow()

    private val _routines = MutableStateFlow<List<RoutineRecord>>(emptyList())
    val routines: StateFlow<List<RoutineRecord>> = _routines.asStateFlow()

    private val _routineRunCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val routineRunCounts: StateFlow<Map<String, Int>> = _routineRunCounts.asStateFlow()

    private val _activeRoutineRuns = MutableStateFlow<List<RoutineRunRecord>>(emptyList())
    val activeRoutineRuns: StateFlow<List<RoutineRunRecord>> = _activeRoutineRuns.asStateFlow()

    @Volatile
    private var activeHistoryRoutineId: String? = null

    private val _runningRoutineIds = MutableStateFlow<Set<String>>(emptySet())
    val runningRoutineIds: StateFlow<Set<String>> = _runningRoutineIds.asStateFlow()

    private val _inboxItems = MutableStateFlow<List<InboxItemRecord>>(emptyList())
    val inboxItems: StateFlow<List<InboxItemRecord>> = _inboxItems.asStateFlow()

    private val _unreadInboxCount = MutableStateFlow(0)
    val unreadInboxCount: StateFlow<Int> = _unreadInboxCount.asStateFlow()

    private val _quotaSnapshot = MutableStateFlow<AgyQuotaSnapshot?>(
        preferences.cachedQuotaJson.value?.let { AgyQuotaParser.parse(it, preferences.cachedQuotaFetchedAt.value) },
    )
    val quotaSnapshot: StateFlow<AgyQuotaSnapshot?> = _quotaSnapshot.asStateFlow()

    private val _quotaRefreshing = MutableStateFlow(false)
    val quotaRefreshing: StateFlow<Boolean> = _quotaRefreshing.asStateFlow()

    private val _memoryZipExporting = MutableStateFlow(false)
    val memoryZipExporting: StateFlow<Boolean> = _memoryZipExporting.asStateFlow()

    private val _memoryZipImporting = MutableStateFlow(false)
    val memoryZipImporting: StateFlow<Boolean> = _memoryZipImporting.asStateFlow()

    private val _updatingAgyCli = MutableStateFlow(false)
    val updatingAgyCli: StateFlow<Boolean> = _updatingAgyCli.asStateFlow()

    private val _pruningBackups = MutableStateFlow(false)
    val pruningBackups: StateFlow<Boolean> = _pruningBackups.asStateFlow()

    private val _compactingConversations = MutableStateFlow(false)
    val compactingConversations: StateFlow<Boolean> = _compactingConversations.asStateFlow()

    private val _hasNtfyToken = MutableStateFlow(false)
    val hasNtfyToken: StateFlow<Boolean> = _hasNtfyToken.asStateFlow()

    private val _sessionState = MutableStateFlow(localController.state.value)
    val sessionState: StateFlow<SessionUiState> = _sessionState.asStateFlow()

    private val systemDoctor = SystemDoctor(
        AndroidSystemDoctorProbe(
            runtimeManager = runtimeManager,
            mcpServer = app.mcpServer,
            workspaceManager = workspaceManager,
        ),
    )
    private val _doctorReport = MutableStateFlow<DoctorReport?>(null)
    val doctorReport: StateFlow<DoctorReport?> = _doctorReport.asStateFlow()

    private val _doctorRunning = MutableStateFlow(false)
    val doctorRunning: StateFlow<Boolean> = _doctorRunning.asStateFlow()

    private var doctorJob: Job? = null
    private var storageRefreshJob: Job? = null

    val mcpPort: Int
        get() = app.mcpServer.port

    val workspaceDir: File
        get() = workspaceManager.workspaceDir

    private val _disableSeccomp = MutableStateFlow(runtimeManager.disableSeccomp)
    val disableSeccomp: StateFlow<Boolean> = _disableSeccomp.asStateFlow()

    private val _currentTab = MutableStateFlow(AgyntTab.CHAT)
    val currentTab: StateFlow<AgyntTab> = _currentTab.asStateFlow()

    private val _selectedMindSection = MutableStateFlow(MindSection.MEMORY)
    val selectedMindSection: StateFlow<MindSection> = _selectedMindSection.asStateFlow()

    private val _conversations = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val conversations: StateFlow<List<ConversationRecord>> = _conversations.asStateFlow()

    private val _chatModeFilter = MutableStateFlow(ChatModeFilter.ALL)
    val chatModeFilter: StateFlow<ChatModeFilter> = _chatModeFilter.asStateFlow()

    private val _chatSearchQuery = MutableStateFlow("")
    val chatSearchQuery: StateFlow<String> = _chatSearchQuery.asStateFlow()

    private val _chatSearchResults = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
    val chatSearchResults: StateFlow<List<ConversationSearchHit>> = _chatSearchResults.asStateFlow()

    private val _pendingScrollToMessageSeq = MutableStateFlow<Int?>(null)
    val pendingScrollToMessageSeq: StateFlow<Int?> = _pendingScrollToMessageSeq.asStateFlow()

    private val _pendingInitialFindQuery = MutableStateFlow<String?>(null)
    val pendingInitialFindQuery: StateFlow<String?> = _pendingInitialFindQuery.asStateFlow()

    private val _exportTargetConversation = MutableStateFlow<ConversationRecord?>(null)
    val exportTargetConversation: StateFlow<ConversationRecord?> = _exportTargetConversation.asStateFlow()

    private var chatSearchJob: Job? = null

    private val _projectConversations = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val projectConversations: StateFlow<List<ConversationRecord>> = _projectConversations.asStateFlow()

    private val _remoteHosts = MutableStateFlow<List<RemoteHostRecord>>(emptyList())
    val remoteHosts: StateFlow<List<RemoteHostRecord>> = _remoteHosts.asStateFlow()

    private val _pinnedProjects = MutableStateFlow<List<PinnedProjectRecord>>(emptyList())
    val pinnedProjects: StateFlow<List<PinnedProjectRecord>> = _pinnedProjects.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _activeConversationMode = MutableStateFlow(ConversationRecord.MODE_ASSISTANT_LOCAL)
    val activeConversationMode: StateFlow<String> = _activeConversationMode.asStateFlow()

    private val _activeHostId = MutableStateFlow<String?>(null)
    private val _activeHostLabel = MutableStateFlow<String?>(null)
    val activeHostLabel: StateFlow<String?> = _activeHostLabel.asStateFlow()

    private val _activeWorkspacePath = MutableStateFlow<String?>(null)
    val activeWorkspacePath: StateFlow<String?> = _activeWorkspacePath.asStateFlow()

    private val _activeParentConversationId = MutableStateFlow<String?>(null)
    val activeParentConversationId: StateFlow<String?> = _activeParentConversationId.asStateFlow()

    private val _activeParentConversationTitle = MutableStateFlow<String?>(null)
    val activeParentConversationTitle: StateFlow<String?> = _activeParentConversationTitle.asStateFlow()

    private val _activeAttachMode = MutableStateFlow(RemoteAttachMode.ACP_DIRECT)
    val activeAttachMode: StateFlow<RemoteAttachMode> = _activeAttachMode.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()

    private val _activeDraft = MutableStateFlow("")
    val activeDraft: StateFlow<String> = _activeDraft.asStateFlow()

    private val _activeAttachments = MutableStateFlow<List<ComposerAttachment>>(emptyList())
    val activeAttachments: StateFlow<List<ComposerAttachment>> = _activeAttachments.asStateFlow()

    private val _composerNotice = MutableStateFlow<String?>(null)
    val composerNotice: StateFlow<String?> = _composerNotice.asStateFlow()

    private val _runtimeAwake = MutableStateFlow(false)
    val runtimeAwake: StateFlow<Boolean> = _runtimeAwake.asStateFlow()

    private val _memoryFiles = MutableStateFlow<List<MemoryFileEntry>>(emptyList())
    val memoryFiles: StateFlow<List<MemoryFileEntry>> = _memoryFiles.asStateFlow()

    private val _memorySearchResults = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    val memorySearchResults: StateFlow<List<MemorySearchHit>> = _memorySearchResults.asStateFlow()

    private val _projectMemoryEnabled = MutableStateFlow(true)
    val projectMemoryEnabled: StateFlow<Boolean> = _projectMemoryEnabled.asStateFlow()

    private val _projectMemorySelectedFiles = MutableStateFlow<Set<String>>(
        AssistantWorkspaceManager.DEFAULT_BRIEF_FILES.toSet(),
    )
    val projectMemorySelectedFiles: StateFlow<Set<String>> = _projectMemorySelectedFiles.asStateFlow()

    private val _projectMemoryAvailableFiles = MutableStateFlow<List<MemoryBriefFileSummary>>(emptyList())
    val projectMemoryAvailableFiles: StateFlow<List<MemoryBriefFileSummary>> = _projectMemoryAvailableFiles.asStateFlow()

    private val _projectMemoryBrief = MutableStateFlow(
        CompiledMemoryBrief(
            markdown = "",
            includedFiles = emptyList(),
            charCount = 0,
            maxChars = AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS,
            wasTruncated = false,
        ),
    )
    val projectMemoryBrief: StateFlow<CompiledMemoryBrief> = _projectMemoryBrief.asStateFlow()

    val cloudShareMemoryByDefault: StateFlow<Boolean> = preferences.cloudShareMemoryByDefault
    val autoDistillProjectSessions: StateFlow<Boolean> = preferences.autoDistillProjectSessions

    private val _isDistillingSession = MutableStateFlow(false)
    val isDistillingSession: StateFlow<Boolean> = _isDistillingSession.asStateFlow()

    private val _pendingMemoryFacts = MutableStateFlow<List<PendingMemoryFact>>(emptyList())
    val pendingMemoryFacts: StateFlow<List<PendingMemoryFact>> = _pendingMemoryFacts.asStateFlow()

    private val _skills = MutableStateFlow<List<SkillEntry>>(emptyList())
    val skills: StateFlow<List<SkillEntry>> = _skills.asStateFlow()

    private val _stackedSkills = MutableStateFlow<List<SkillEntry>>(emptyList())
    val stackedSkills: StateFlow<List<SkillEntry>> = _stackedSkills.asStateFlow()

    private val _skillImporting = MutableStateFlow(false)
    val skillImporting: StateFlow<Boolean> = _skillImporting.asStateFlow()

    private val _permissionRules = MutableStateFlow<List<PermissionRuleRecord>>(emptyList())
    val permissionRules: StateFlow<List<PermissionRuleRecord>> = _permissionRules.asStateFlow()

    private val _mcpServers = MutableStateFlow<List<McpServerRecord>>(emptyList())
    val mcpServers: StateFlow<List<McpServerRecord>> = _mcpServers.asStateFlow()

    private val _mcpConfigDirty = MutableStateFlow(false)
    val mcpConfigDirty: StateFlow<Boolean> = _mcpConfigDirty.asStateFlow()

    private val _mcpTestInProgress = MutableStateFlow(false)
    val mcpTestInProgress: StateFlow<Boolean> = _mcpTestInProgress.asStateFlow()

    private val _mcpTestResult = MutableStateFlow<McpTestResult?>(null)
    val mcpTestResult: StateFlow<McpTestResult?> = _mcpTestResult.asStateFlow()

    private val _personas = MutableStateFlow<List<PersonaRecord>>(emptyList())
    val personas: StateFlow<List<PersonaRecord>> = _personas.asStateFlow()

    private val _activePersonaSlug = MutableStateFlow(BuiltinPersonas.SLUG_AGYNT)
    val activePersonaSlug: StateFlow<String> = _activePersonaSlug.asStateFlow()

    private val _pendingShare = MutableStateFlow<PendingSharePayload?>(null)
    val pendingShare: StateFlow<PendingSharePayload?> = _pendingShare.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _backupUiState = MutableStateFlow(BackupUiState())
    val backupUiState: StateFlow<BackupUiState> = _backupUiState.asStateFlow()

    // Host onboarding / TOFU state
    private val _probeInProgress = MutableStateFlow(false)
    val probeInProgress: StateFlow<Boolean> = _probeInProgress.asStateFlow()
    private val _probeProgress = MutableStateFlow(SshProbeProgress())
    val probeProgress: StateFlow<SshProbeProgress> = _probeProgress.asStateFlow()
    private val _lastProbeResult = MutableStateFlow<SshProbeResult?>(null)
    val lastProbeResult: StateFlow<SshProbeResult?> = _lastProbeResult.asStateFlow()
    private val _pendingTofuFingerprint = MutableStateFlow<Pair<String, String>?>(null)
    val pendingTofuFingerprint: StateFlow<Pair<String, String>?> = _pendingTofuFingerprint.asStateFlow()
    private val _pendingHostDraft = MutableStateFlow<HostDraftRequest?>(null)
    val pendingHostDraft: StateFlow<HostDraftRequest?> = _pendingHostDraft.asStateFlow()
    private val _generatedHostKeypair = MutableStateFlow<GeneratedSshKeypair?>(null)
    val generatedHostKeypair: StateFlow<GeneratedSshKeypair?> = _generatedHostKeypair.asStateFlow()

    // Remote SFTP folder browser state
    private val _browsingHost = MutableStateFlow<RemoteHostRecord?>(null)
    val browsingHost: StateFlow<RemoteHostRecord?> = _browsingHost.asStateFlow()
    private val _browsingPath = MutableStateFlow("~")
    val browsingPath: StateFlow<String> = _browsingPath.asStateFlow()
    private val _browsingEntries = MutableStateFlow<List<RemoteDirEntry>>(emptyList())
    val browsingEntries: StateFlow<List<RemoteDirEntry>> = _browsingEntries.asStateFlow()
    private val _browsingLoading = MutableStateFlow(false)
    val browsingLoading: StateFlow<Boolean> = _browsingLoading.asStateFlow()
    private val _browsingError = MutableStateFlow<String?>(null)
    val browsingError: StateFlow<String?> = _browsingError.asStateFlow()

    // Remote git diff & @file picker state
    private val _remoteDiffState = MutableStateFlow(DiffUiState())
    val remoteDiffState: StateFlow<DiffUiState> = _remoteDiffState.asStateFlow()
    private var remoteDiffJob: Job? = null
    private val _remoteDiffActionBusyPath = MutableStateFlow<String?>(null)
    val remoteDiffActionBusyPath: StateFlow<String?> = _remoteDiffActionBusyPath.asStateFlow()

    private val _remoteFiles = MutableStateFlow<List<String>>(emptyList())
    val remoteFiles: StateFlow<List<String>> = _remoteFiles.asStateFlow()
    private val _remoteFilesLoading = MutableStateFlow(false)
    val remoteFilesLoading: StateFlow<Boolean> = _remoteFilesLoading.asStateFlow()
    private val _remoteFilesError = MutableStateFlow<String?>(null)
    val remoteFilesError: StateFlow<String?> = _remoteFilesError.asStateFlow()

    private val _chatRecoveryState = MutableStateFlow<ChatRecoveryState?>(null)
    val chatRecoveryState: StateFlow<ChatRecoveryState?> = _chatRecoveryState.asStateFlow()

    private var lastFailedPrompt: String? = null

    private val persistenceScheduler = ConversationPersistenceScheduler(
        scope = viewModelScope,
        conversationStore = conversationStore,
        ioDispatcher = Dispatchers.IO,
        onConversationsListInvalidated = { mode ->
            refreshConversationListsForMode(mode)
        },
        onWidgetsInvalidated = {
            AgyntWidgets.refreshAll(app)
        },
        shutdownScopeFactory = { app.appScope },
    )

    private val keystrokeCoordinator = KeystrokeIoCoordinator(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        searchMemory = { query -> workspaceManager.search(query) },
        onMemorySearchResults = { results -> _memorySearchResults.value = results },
        fetchRemoteFiles = { req ->
            val host = remoteHostStore.getHost(req.hostId)
            val auth = host?.let { loadAuthForHost(it) }
            if (host == null || auth == null) {
                RemoteFilesFetchOutcome.Error(
                    ChatErrorMapper.mapRemoteFilesError(rawMessage = "Host or SSH key unavailable."),
                )
            } else {
                try {
                    RemoteFilesFetchOutcome.Success(
                        sshClient.listWorkspaceFiles(host, auth, req.workspace, req.query),
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    RemoteFilesFetchOutcome.Error(ChatErrorMapper.mapRemoteFilesError(t))
                }
            }
        },
        onRemoteFilesLoading = { loading -> _remoteFilesLoading.value = loading },
        onRemoteFilesResult = { files -> _remoteFiles.value = files },
        onRemoteFilesError = { error -> _remoteFilesError.value = error },
        persistDraft = { conversationId, text, attachments ->
            conversationStore.saveDraft(conversationId, text, attachments)
        },
        deleteDraft = { conversationId ->
            conversationStore.clearDraft(conversationId)
        },
        shutdownScopeFactory = { app.appScope },
    )

    private fun currentController(): AcpSessionController {
        val activeId = _activeConversationId.value
        val mode = _activeConversationMode.value
        if (activeId != null && (mode == ConversationRecord.MODE_PROJECT_SSH || mode == ConversationRecord.MODE_PROJECT_CLOUD)) {
            remoteSessionPool.get(activeId)?.controller?.let { return it }
        }
        return localController
    }

    internal fun remoteSessionPoolForTesting(): RemoteSessionPool = remoteSessionPool

    init {
        app.remoteTaskDispatcher = { hostId, workspacePath, projectId, prompt, background ->
            handleMcpRemoteDispatch(hostId, workspacePath, projectId, prompt, background)
        }
        app.remoteTasksLister = { limit, parentConversationId ->
            handleMcpRemoteTasksList(limit, parentConversationId)
        }
        app.remoteTaskStatusProvider = { conversationId ->
            handleMcpRemoteTaskStatus(conversationId)
        }
        app.remoteTaskFollowupDispatcher = { conversationId, prompt, background ->
            handleMcpRemoteTaskFollowup(conversationId, prompt, background)
        }
        app.onInboxChanged = {
            viewModelScope.launch(Dispatchers.IO) { refreshRoutineData() }
        }
        app.onPushStateChanged = {
            refreshPushDistributor()
        }
        app.onBackupSyncFinished = {
            viewModelScope.launch(Dispatchers.IO) { refreshBackupState() }
        }
        app.onStopActiveSession = {
            cancelTurn()
        }
        app.onRoutineFinished = { routineId, title, status, summary ->
            _runningRoutineIds.value = _runningRoutineIds.value - routineId
            viewModelScope.launch(Dispatchers.IO) {
                refreshRoutineData()
                _conversations.value = conversationStore.listConversations(null)
                rerunActiveChatSearch()
                refreshRemoteData()
            }
            if (_currentTab.value == AgyntTab.MIND) {
                _statusMessage.value = when (status) {
                    "ok" -> "$title finished — saved to Inbox."
                    "silent" -> "$title ran: nothing urgent ([SILENT])."
                    "skipped_constraints" -> "$title skipped (Wi-Fi/charging required)."
                    else -> "$title failed: ${summary.take(120)}"
                }
            } else if (_statusMessage.value?.startsWith("Running ") == true) {
                _statusMessage.value = null
            }
        }

        viewModelScope.launch {
            activeConversationId.collect { convId ->
                app.isInteractiveChatActive = convId != null
            }
        }
        viewModelScope.launch {
            refreshAllData()
        }
        viewModelScope.launch {
            var previousWasReady = bootstrapState.value is BootstrapState.Ready
            bootstrapState.collect { state ->
                val isReady = state is BootstrapState.Ready
                if (isReady && !previousWasReady) {
                    refreshAllData()
                }
                previousWasReady = isReady
            }
        }
        observeLocalController(localController)
        viewModelScope.launch {
            combine(
                _sessionState,
                pendingActionGuard,
                foregroundTracker.isInForeground,
                us.snakepit.agynt.accessibility.AgyntAccessibilityService.isOverlayShowing,
            ) { st, guard, inForeground, overlayShowing ->
                GuardNotificationState(
                    session = st,
                    guard = guard,
                    inForeground = inForeground,
                    overlayShowing = overlayShowing,
                )
            }
                .collect { (st, guard, inForeground, overlayShowing) ->
                    val activeId = _activeConversationId.value
                    val needsApproval = guard != null || st.status == "awaiting_approval"
                    val busy = needsApproval || st.status == "streaming" || st.status == "connecting"
                    val inlineFallback = if (guard != null && !inForeground && !overlayShowing) {
                        us.snakepit.agynt.service.InlineActionGuardPrompt(
                            requestId = guard.requestId,
                            headline = guard.headline,
                            summary = guard.summary,
                            isSensitive = guard.isSensitive,
                        )
                    } else {
                        null
                    }

                    // Auto-speak completed assistant reply in Voice Mode and recover from stalls
                    val voiceSt = voiceEngine.state.value
                    if (voiceSt.isActive) {
                        val lastAssistant = st.items.lastOrNull { it is TimelineItem.AssistantMessage } as? TimelineItem.AssistantMessage
                        when (
                            val action = VoiceTurnCoordinator.resolve(
                                status = st.status,
                                needsApproval = needsApproval,
                                wasStreamingForVoice = wasStreamingForVoice,
                                isEngineProcessing = voiceSt.phase == VoiceModePhase.PROCESSING,
                                lastAssistantId = lastAssistant?.id,
                                lastAssistantText = lastAssistant?.text,
                                lastSpokenMessageId = lastSpokenMessageId,
                            )
                        ) {
                            is VoiceTurnAction.KeepWorking -> {
                                wasStreamingForVoice = true
                                voiceEngine.setWorkingHint(action.hint)
                            }
                            is VoiceTurnAction.Speak -> {
                                wasStreamingForVoice = false
                                lastSpokenMessageId = action.messageId
                                voiceEngine.speak(action.text)
                            }
                            VoiceTurnAction.ResumeListening -> {
                                wasStreamingForVoice = false
                                voiceEngine.resumeListening()
                            }
                            VoiceTurnAction.None -> Unit
                        }
                    } else {
                        wasStreamingForVoice = false
                    }

                    app.isSessionActive = busy
                    if (busy && preferences.keepaliveEnabled.value) {
                        idleReaper.markBusy()
                        AgyntSessionService.startOrUpdate(
                            context = app,
                            title = st.title.ifBlank { "Agynt" },
                            subtitle = if (needsApproval) "Waiting for your approval" else "Working...",
                            needsAttention = needsApproval,
                            inlineGuard = inlineFallback,
                            conversationId = activeId,
                        )
                    } else if (inlineFallback != null) {
                        idleReaper.markBusy()
                        val fallbackNotif = us.snakepit.agynt.service.AgyntNotifications.buildOngoingNotification(
                            context = app,
                            title = st.title.ifBlank { "Agynt" },
                            subtitle = "Waiting for your approval",
                            needsAttention = true,
                            inlineGuard = inlineFallback,
                            conversationId = activeId,
                        )
                        us.snakepit.agynt.service.AgyntNotifications.safeNotify(
                            app,
                            us.snakepit.agynt.service.AgyntNotifications.NOTIF_ID_ONGOING,
                            fallbackNotif,
                        )
                    } else {
                        AgyntSessionService.stop(app)
                        val localAwake = localController.state.value.transportState is TransportState.Connected
                        if (localAwake && !inForeground) {
                            idleReaper.markIdle()
                        } else {
                            idleReaper.markBusy()
                        }
                    }

                    if (activeId != null && (st.items.isNotEmpty() || st.sessionId != null)) {
                        persistActiveConversation(activeId, st)
                    }
                }
        }
        viewModelScope.launch {
            var wasInForeground = false
            foregroundTracker.isInForeground.collect { inForeground ->
                if (wasInForeground && !inForeground) {
                    onAppBackgrounded()
                }
                wasInForeground = inForeground
                if (!inForeground) {
                    persistenceScheduler.flushAllNow()
                }
                val st = _sessionState.value
                val busy = pendingActionGuard.value != null ||
                    st.status == "streaming" ||
                    st.status == "connecting" ||
                    st.status == "awaiting_approval"
                if (inForeground || busy) {
                    idleReaper.markBusy()
                } else if (localController.state.value.transportState is TransportState.Connected) {
                    idleReaper.markIdle()
                }
            }
        }
        initializeOnLaunch()
    }

    fun initializeOnLaunch() {
        viewModelScope.launch { runtimeManager.initializeOnLaunch() }
    }

    fun startBootstrap() {
        viewModelScope.launch { runtimeManager.bootstrap() }
    }

    fun setDisableSeccomp(enabled: Boolean) {
        runtimeManager.disableSeccomp = enabled
        _disableSeccomp.value = enabled
    }

    fun startSignIn() = authFlow.startLogin()
    fun submitAuthCode(code: String) { viewModelScope.launch { authFlow.submitCode(code) } }
    fun cancelSignIn() = authFlow.cancel()

    fun selectMindSection(section: MindSection) {
        _selectedMindSection.value = section
    }

    fun openMindSection(section: MindSection) {
        _selectedMindSection.value = section
        selectTab(AgyntTab.MIND)
    }

    fun selectTab(tab: AgyntTab) {
        if (_currentTab.value != tab) {
            _statusMessage.value = null
        }
        _currentTab.value = tab
        if (tab == AgyntTab.MIND) {
            refreshMemoryFiles()
            refreshSkills()
            refreshPersonas()
            viewModelScope.launch(ioDispatcher) { refreshPermissionRules() }
            refreshPushDistributor()
            viewModelScope.launch(ioDispatcher) {
                refreshRoutineData()
                refreshBackupState()
            }
            viewModelScope.launch { runtimeManager.refreshReadyState() }
            refreshStorageUsageIfNeeded(force = false)
        } else if (tab == AgyntTab.PROJECTS) {
            viewModelScope.launch(ioDispatcher) { refreshRemoteData() }
        }
    }

    // ── Share Sheet ──────────────────────────────────────────────────────────

    fun handleIncomingShare(payload: PendingSharePayload) {
        viewModelScope.launch(Dispatchers.IO) {
            workspaceManager.seedIfMissing()
            val shareId = ShareInboxStore.newShareId()
            val ingestor = ShareAttachmentIngestor(
                workspaceDir = workspaceManager.workspaceDir,
                ownAuthority = "${app.packageName}.fileprovider",
            )
            val result = ingestor.ingest(
                contentResolver = app.contentResolver,
                shareId = shareId,
                uris = payload.uris,
                fallbackMimeType = payload.mimeType,
            )
            val saved = shareInboxStore.addShare(
                shareId = shareId,
                subject = payload.subject,
                textContent = payload.text,
                mimeType = payload.mimeType,
                sourceUri = null,
                attachments = result.attachments,
            )
            _pendingShare.value = payload.copy(
                shareId = saved.shareId,
                attachments = result.attachments,
                ingestionWarnings = result.warnings,
            )
        }
    }

    fun dismissPendingShare() { _pendingShare.value = null }

    fun askAgyntAboutShare(
        payload: PendingSharePayload,
        instruction: String,
        useCurrentChat: Boolean = false,
    ) {
        _pendingShare.value = null
        val prompt = SharePromptFormatter.buildAskPrompt(payload, instruction)
        if (prompt.isBlank()) return
        payload.shareId?.let { id -> viewModelScope.launch(Dispatchers.IO) { shareInboxStore.markConsumed(id) } }
        _currentTab.value = AgyntTab.CHAT
        val canUseCurrentLocal = useCurrentChat &&
            _activeConversationId.value != null &&
            _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
        if (canUseCurrentLocal) {
            sendPrompt(prompt)
        } else {
            startNewConversation(prompt)
        }
    }

    fun saveShareToNotes(payload: PendingSharePayload) {
        _pendingShare.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val title = SharePromptFormatter.noteTitleFor(payload)
            val body = SharePromptFormatter.buildNoteMarkdown(payload)
            val created = workspaceManager.createNote(title, body)
            payload.shareId?.let { shareInboxStore.markSavedToNote(it, created.relativePath) }
            _memoryFiles.value = workspaceManager.listFiles()
            _statusMessage.value = "Saved to ${created.relativePath}"
            _selectedMindSection.value = MindSection.MEMORY
            _currentTab.value = AgyntTab.MIND
        }
    }

    // ── Remote Host Onboarding & SFTP Browser ────────────────────────────────

    fun generateEd25519Keypair(): GeneratedSshKeypair =
        sshKeyVault.generateEd25519Keypair().also { kp ->
            _generatedHostKeypair.value = kp
        }

    fun clearProbeState() {
        _lastProbeResult.value = null
        _probeProgress.value = SshProbeProgress()
        _pendingTofuFingerprint.value = null
        _pendingHostDraft.value = null
        _generatedHostKeypair.value = null
        _probeInProgress.value = false
    }

    fun dismissTofu() {
        _pendingTofuFingerprint.value = null
        _pendingHostDraft.value = null
        _probeProgress.value = SshProbeProgress()
        _probeInProgress.value = false
    }

    fun confirmTofuAndSave(draft: HostDraftRequest, fingerprint: String) {
        _pendingTofuFingerprint.value = null
        verifyAndSaveHost(draft.copy(acceptFingerprint = fingerprint))
    }

    fun verifyAndSaveHost(draft: HostDraftRequest) {
        _pendingHostDraft.value = draft
        viewModelScope.launch {
            _probeInProgress.value = true
            _probeProgress.value = SshProbeProgress()
            _lastProbeResult.value = null
            val existingHost = draft.hostId?.let { id ->
                withContext(Dispatchers.IO) { remoteHostStore.getHost(id) }
            }
            val auth = resolveDraftAuth(draft, existingHost)
            if (auth == null) {
                _probeInProgress.value = false
                _probeProgress.value = SshProbeProgress(leg1 = ProbeLegState.FAILED)
                _lastProbeResult.value = SshProbeResult(false, errorLeg = 1, errorMessage = "Missing SSH key credentials.")
                return@launch
            }
            val endpointUnchanged = existingHost != null &&
                existingHost.hostname == draft.hostname &&
                existingHost.port == draft.port
            val tempHost = RemoteHostRecord(
                hostId = existingHost?.hostId ?: draft.hostId ?: "host_${UUID.randomUUID().toString().take(8)}",
                label = draft.label,
                hostname = draft.hostname,
                port = draft.port,
                username = draft.username,
                authType = draft.authType,
                vaultKeyRef = existingHost?.vaultKeyRef,
                hostKeySha256 = if (endpointUnchanged) existingHost.hostKeySha256 else null,
                defaultWorkspace = draft.defaultWorkspace,
                shareMemoryByDefault = draft.shareMemoryByDefault,
                createdAt = existingHost?.createdAt ?: ConversationStore.nowIso(),
            )
            val result = sshClient.verifyHost(tempHost, auth, draft.acceptFingerprint) { progress ->
                _probeProgress.value = progress
            }
            _lastProbeResult.value = result
            _probeInProgress.value = false

            if (!result.leg1Ok && result.hostKeySha256 != null && result.errorMessage?.startsWith("Unverified") == true) {
                _pendingTofuFingerprint.value = result.hostKeySha256 to (result.hostKeyType ?: "ssh-host")
                return@launch
            }

            if (result.allOk) {
                withContext(Dispatchers.IO) {
                    var keyRef: String? = null
                    when (auth) {
                        is SshAuthConfig.KeyAuth -> {
                            val providedNewKey = draft.generatedKeypair != null || !draft.importedPrivateKeyPem.isNullOrBlank()
                            if (providedNewKey || existingHost?.vaultKeyRef == null) {
                                keyRef = "ssh_${tempHost.hostId}"
                                sshKeyVault.storeKey(
                                    keyRef = keyRef,
                                    privateKeyPem = auth.privateKeyPem,
                                    passphrase = auth.passphrase,
                                    publicKeyOpenSsh = draft.generatedKeypair?.publicKeyOpenSsh,
                                )
                            } else {
                                keyRef = existingHost.vaultKeyRef
                            }
                        }
                        SshAuthConfig.TailscaleSsh -> {
                            existingHost?.vaultKeyRef?.let { sshKeyVault.deleteKey(it) }
                        }
                    }
                    remoteHostStore.upsertHost(
                        tempHost.copy(
                            vaultKeyRef = keyRef,
                            hostKeySha256 = result.hostKeySha256,
                            agyBinPath = result.detectedAgyBin ?: tempHost.agyBinPath,
                            agyVersion = result.agyVersion,
                            lastVerifiedAt = ConversationStore.nowIso(),
                        ),
                    )
                    sshClient.invalidateHost(tempHost.hostId)
                    clearRemoteFilesCacheForHost(tempHost.hostId)
                    refreshRemoteData()
                }
                _pendingHostDraft.value = null
                _generatedHostKeypair.value = null
                _statusMessage.value = "Verified & saved ${tempHost.label}."
            }
        }
    }

    fun reverifyHost(host: RemoteHostRecord) {
        viewModelScope.launch {
            val auth = loadAuthForHost(host) ?: run {
                _statusMessage.value = "Missing stored key for ${host.label}."
                return@launch
            }
            _statusMessage.value = "Verifying ${host.label}..."
            val res = sshClient.verifyHost(host, auth)
            if (res.allOk) {
                withContext(Dispatchers.IO) {
                    remoteHostStore.updateHostVerification(
                        hostId = host.hostId,
                        hostKeySha256 = res.hostKeySha256,
                        agyBinPath = res.detectedAgyBin,
                        agyVersion = res.agyVersion,
                    )
                    sshClient.invalidateHost(host.hostId)
                    refreshRemoteData()
                }
                _statusMessage.value = "${host.label} ready."
            } else {
                _statusMessage.value = res.errorMessage ?: "Verification failed on step ${res.errorLeg}."
            }
        }
    }

    fun deleteHost(host: RemoteHostRecord) {
        sshClient.invalidateHost(host.hostId)
        clearRemoteFilesCacheForHost(host.hostId)
        viewModelScope.launch(Dispatchers.IO) {
            host.vaultKeyRef?.let { sshKeyVault.deleteKey(it) }
            remoteHostStore.deleteHost(host.hostId)
            refreshRemoteData()
            _statusMessage.value = "Removed ${host.label}."
        }
    }

    fun setHostShareMemoryDefault(hostId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            remoteHostStore.updateHostMemorySharing(hostId, enabled)
            refreshRemoteData()
            if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH && _activeHostId.value == hostId) {
                _projectMemoryEnabled.value = enabled
            }
        }
    }

    fun setCloudShareMemoryDefault(enabled: Boolean) {
        preferences.setCloudShareMemoryByDefault(enabled)
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            _projectMemoryEnabled.value = enabled
        }
    }

    fun setAutoDistillProjectSessions(enabled: Boolean) {
        preferences.setAutoDistillProjectSessions(enabled)
    }

    fun setProjectMemoryEnabled(enabled: Boolean) {
        _projectMemoryEnabled.value = enabled
    }

    fun toggleProjectMemoryFile(relativePath: String) {
        val current = _projectMemorySelectedFiles.value.toMutableSet()
        if (!current.add(relativePath)) {
            current.remove(relativePath)
        }
        _projectMemorySelectedFiles.value = current
        refreshProjectMemoryBrief()
    }

    fun refreshProjectMemoryBrief() {
        val selected = _projectMemorySelectedFiles.value
        viewModelScope.launch(Dispatchers.IO) {
            val available = runCatching { workspaceManager.listSelectableBriefFiles() }.getOrDefault(emptyList())
            val validSelected = selected.filter { path -> available.any { it.relativePath == path } }.toSet()
            val brief = runCatching { workspaceManager.compileMemoryBrief(validSelected) }.getOrElse {
                CompiledMemoryBrief("", emptyList(), 0, AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS, false)
            }
            _projectMemoryAvailableFiles.value = available
            _projectMemoryBrief.value = brief
        }
    }

    suspend fun readRedactedMemoryPreview(relativePath: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readRedactedPreview(relativePath) }.getOrDefault("")
    }

    fun openFolderBrowser(host: RemoteHostRecord, initialPath: String) {
        _browsingHost.value = host
        navigateFolder(initialPath)
    }

    fun navigateFolder(path: String) {
        val host = _browsingHost.value ?: return
        navigateFolderJob?.cancel()
        _browsingPath.value = path
        _browsingLoading.value = true
        _browsingError.value = null
        navigateFolderJob = viewModelScope.launch {
            try {
                val entries = sshClient.listDirectory(
                    host = host,
                    authProvider = { loadAuthForHost(host) },
                    path = path,
                )
                _browsingEntries.value = entries
                _browsingLoading.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: MissingSshCredentialsException) {
                _browsingError.value = "Missing SSH key in vault."
                _browsingLoading.value = false
            } catch (t: Throwable) {
                _browsingError.value = t.message ?: "Failed to list directory."
                _browsingLoading.value = false
            }
        }
    }

    fun closeFolderBrowser() {
        navigateFolderJob?.cancel()
        navigateFolderJob = null
        _browsingHost.value = null
        _browsingEntries.value = emptyList()
        _browsingError.value = null
    }

    fun pinAndOpenFolder(host: RemoteHostRecord, label: String, path: String) {
        closeFolderBrowser()
        viewModelScope.launch(Dispatchers.IO) {
            val proj = PinnedProjectRecord(
                projectId = "proj_${UUID.randomUUID().toString().take(8)}",
                hostId = host.hostId,
                label = label,
                workspacePath = path,
                defaultAttachMode = PinnedProjectRecord.ATTACH_ACP_DIRECT,
                lastUsedAt = ConversationStore.nowIso(),
            )
            remoteHostStore.upsertProject(proj)
            refreshRemoteData()
            startHostChat(host, path, RemoteAttachMode.ACP_DIRECT, proj.projectId)
        }
    }

    fun deletePinnedProject(projectId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            remoteHostStore.deleteProject(projectId)
            refreshRemoteData()
        }
    }

    fun openPinnedProject(project: PinnedProjectRecord) {
        if (project.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
            viewModelScope.launch(Dispatchers.IO) {
                remoteHostStore.touchProject(project.projectId)
                refreshRemoteData()
                startCloudProjectChat(project.workspacePath, project.projectId)
            }
            return
        }
        val hostId = project.hostId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val host = remoteHostStore.getHost(hostId) ?: return@launch
            remoteHostStore.touchProject(project.projectId)
            refreshRemoteData()
            startHostChat(
                host = host,
                workspacePath = project.workspacePath,
                attachMode = RemoteAttachMode.fromStorage(project.defaultAttachMode),
                projectId = project.projectId,
            )
        }
    }

    fun pinCloudProject(label: String, projectName: String) {
        val cleanName = projectName.trim()
        val cleanLabel = label.trim().ifEmpty { cleanName }
        if (cleanLabel.isEmpty()) {
            _statusMessage.value = "Enter a display label or remote project ID."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val proj = PinnedProjectRecord(
                    projectId = "cproj_${UUID.randomUUID().toString().take(8)}",
                    targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
                    hostId = null,
                    label = cleanLabel,
                    workspacePath = cleanName,
                    defaultAttachMode = PinnedProjectRecord.ATTACH_ACP_DIRECT,
                    lastUsedAt = ConversationStore.nowIso(),
                )
                remoteHostStore.upsertProject(proj)
                refreshRemoteData()
                _statusMessage.value = "Pinned cloud project $cleanLabel."
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Could not pin cloud project."
            }
        }
    }

    fun startCloudProjectChat(
        projectName: String? = null,
        projectId: String? = null,
        initialPrompt: String? = null,
    ) {
        persistenceScheduler.flushNow(_activeConversationId.value)
        keystrokeCoordinator.flushDraft(_activeConversationId.value)
        val cleanProject = projectName?.trim()?.takeIf { it.isNotEmpty() }
        val convId = "cconv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val title = cleanProject ?: "Cloud Agent"
        val record = ConversationRecord(
            conversationId = convId,
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            hostId = null,
            projectId = projectId,
            workspacePath = cleanProject ?: "default",
            title = title,
            updatedAt = now,
            createdAt = now,
        )
        _activeConversationId.value = convId
        _activeConversationMode.value = ConversationRecord.MODE_PROJECT_CLOUD
        _activeHostId.value = null
        _activeHostLabel.value = cleanProject ?: "default"
        _activeWorkspacePath.value = cleanProject ?: "default"
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
        _projectMemoryEnabled.value = preferences.cloudShareMemoryByDefault.value
        _pendingMemoryFacts.value = emptyList()
        refreshProjectMemoryBrief()
        _activeDraft.value = ""
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        _remoteFilesError.value = null
        lastFailedPrompt = null
        _sessionState.value = SessionUiState(
            target = ExecutionTarget.CloudRemoteAgent(cleanProject),
            title = title,
        )
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    // ── Conversations & Project Mode ─────────────────────────────────────────

    fun startNewConversation(initialPrompt: String? = null, personaSlug: String? = null) {
        persistenceScheduler.flushNow(_activeConversationId.value)
        keystrokeCoordinator.flushDraft(_activeConversationId.value)
        val resolvedSlug = resolveAvailablePersonaSlug(personaSlug ?: _activePersonaSlug.value)
        val ctrl = ensureLocalControllerForPersona(resolvedSlug)
        val convId = "conv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val record = ConversationRecord(
            conversationId = convId,
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            title = "New Chat",
            agentId = resolvedSlug,
            updatedAt = now,
            createdAt = now,
        )
        _activeConversationId.value = convId
        _activeConversationMode.value = ConversationRecord.MODE_ASSISTANT_LOCAL
        _activeHostId.value = null
        _activeHostLabel.value = null
        _activeWorkspacePath.value = AgyCliContract.GUEST_WORKSPACE
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
        _activeDraft.value = ""
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (initialPrompt.isNullOrBlank()) {
            _stackedSkills.value = emptyList()
        }
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        _remoteFilesError.value = null
        lastFailedPrompt = null
        ctrl.restoreCachedView(null, "New Chat", emptyList())
        _sessionState.value = ctrl.state.value

        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    fun switchPersona(targetSlug: String) {
        if (isLocalSessionBusy()) {
            _statusMessage.value = "Finish or stop the current response before switching personas."
            return
        }
        val resolvedSlug = resolveAvailablePersonaSlug(targetSlug)
        startNewConversation(initialPrompt = null, personaSlug = resolvedSlug)
    }

    internal fun isLocalSessionBusy(): Boolean {
        val st = localController.state.value
        return pendingActionGuard.value != null ||
            st.pendingPermission != null ||
            st.pendingQuestion != null ||
            st.status == "streaming" ||
            st.status == "connecting" ||
            st.status == "awaiting_approval"
    }

    private fun createLocalTransport(agentSlug: String): AcpTransport {
        val beforeConnect: () -> Unit = {
            app.syncPersonasToWorkspace()
            app.syncMcpConfig()
            _mcpConfigDirty.value = false
        }
        return localTransportFactory?.invoke(agentSlug, beforeConnect) ?: LocalProotAcpTransport(
            runtimeManager = runtimeManager,
            agentName = agentSlug,
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            onBeforeConnect = beforeConnect,
        )
    }

    private fun createLocalController(transport: AcpTransport): AcpSessionController =
        AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant(AgyCliContract.GUEST_WORKSPACE),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = app.appScope,
        )

    internal fun localControllerForTesting(): AcpSessionController = localController

    private fun observeLocalController(ctrl: AcpSessionController) {
        localStateObserverJob?.cancel()
        localStateObserverJob = viewModelScope.launch {
            ctrl.state.collect { st ->
                if (_activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
                    _sessionState.value = st
                }
                _runtimeAwake.value = st.transportState is TransportState.Connected
            }
        }
    }

    private fun resolveAvailablePersonaSlug(requestedSlug: String?): String {
        val clean = requestedSlug?.trim()?.takeIf { it.isNotEmpty() } ?: BuiltinPersonas.SLUG_AGYNT
        val known = _personas.value
        if (known.isEmpty()) return clean
        return known.firstOrNull { it.slug == clean }?.slug ?: BuiltinPersonas.SLUG_AGYNT
    }

    private fun applyActivePersonaScope(slug: String) {
        _activePersonaSlug.value = slug
        val persona = _personas.value.firstOrNull { it.slug == slug }
        app.activePersonaToolGroups = persona?.enabledToolGroups
    }

    private fun ensureLocalControllerForPersona(agentSlug: String): AcpSessionController {
        val resolved = resolveAvailablePersonaSlug(agentSlug)
        applyActivePersonaScope(resolved)
        if (localAgentSlug == resolved) {
            return localController
        }
        persistenceScheduler.flushNow(_activeConversationId.value)
        val oldController = localController
        localAgentSlug = resolved
        val nextTransport = createLocalTransport(resolved)
        val nextController = createLocalController(nextTransport)
        localTransport = nextTransport
        localController = nextController
        observeLocalController(nextController)
        _runtimeAwake.value = false
        _mcpConfigDirty.value = false
        app.appScope.launch(ioDispatcher + NonCancellable) {
            runCatching { oldController.disconnectPreservingView() }
        }
        return nextController
    }

    private suspend fun applyPersonaDefaults(ctrl: AcpSessionController, agentSlug: String) {
        val persona = _personas.value.firstOrNull { it.slug == agentSlug }
            ?: withContext(Dispatchers.IO) { personaStore.getPersonaBySlug(agentSlug) }
            ?: return
        persona.defaultModelId?.takeIf { it.isNotBlank() }?.let { modelId ->
            runCatching { ctrl.setConfigOption("model", modelId) }
        }
        persona.defaultThoughtLevel?.takeIf { it.isNotBlank() }?.let { effort ->
            runCatching { ctrl.setConfigOption("thought_level", effort) }
        }
    }

    fun startHostChat(
        host: RemoteHostRecord,
        workspacePath: String,
        attachMode: RemoteAttachMode,
        projectId: String? = null,
        initialPrompt: String? = null,
    ) {
        persistenceScheduler.flushNow(_activeConversationId.value)
        keystrokeCoordinator.flushDraft(_activeConversationId.value)
        val convId = "pconv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val folderName = workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { host.label }
        val record = ConversationRecord(
            conversationId = convId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            projectId = projectId,
            workspacePath = workspacePath,
            title = folderName,
            updatedAt = now,
            createdAt = now,
        )
        _activeConversationId.value = convId
        _activeConversationMode.value = ConversationRecord.MODE_PROJECT_SSH
        _activeHostId.value = host.hostId
        _activeHostLabel.value = host.label
        _activeWorkspacePath.value = workspacePath
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        _activeAttachMode.value = attachMode
        _projectMemoryEnabled.value = host.shareMemoryByDefault
        _pendingMemoryFacts.value = emptyList()
        refreshProjectMemoryBrief()
        _activeDraft.value = ""
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        _remoteFilesError.value = null
        lastFailedPrompt = null
        _sessionState.value = SessionUiState(
            target = ExecutionTarget.RemoteSsh(host.hostId, workspacePath, attachMode),
            title = folderName,
        )

        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    internal fun handleMcpRemoteDispatch(
        hostId: String?,
        workspacePath: String?,
        projectId: String?,
        prompt: String,
        background: Boolean,
    ): String {
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        val pinnedProject = cleanProjectId?.let {
            remoteHostStore.getProject(it) ?: throw IllegalArgumentException("Unknown project_id: $it")
        }
        val isCloudTarget = pinnedProject?.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
        val parentConvId = _activeConversationId.value
        val now = ConversationStore.nowIso()

        if (isCloudTarget) {
            val newConvId = "cconv_${UUID.randomUUID().toString().take(12)}"
            val cleanProjectName = pinnedProject.workspacePath.trim().takeIf { it.isNotEmpty() && it != "default" }
            val displayPath = "cloud://${cleanProjectName ?: "default"}"
            val title = pinnedProject.label.ifBlank { cleanProjectName ?: "Cloud Agent" }

            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = newConvId,
                    mode = ConversationRecord.MODE_PROJECT_CLOUD,
                    hostId = null,
                    projectId = pinnedProject.projectId,
                    workspacePath = cleanProjectName ?: "default",
                    title = title,
                    preview = prompt.take(120),
                    status = "connecting",
                    parentConversationId = parentConvId,
                    updatedAt = now,
                    createdAt = now,
                ),
            )
            val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
            val handoffWirePrompt = if (preferences.cloudShareMemoryByDefault.value) {
                val brief = runCatching {
                    workspaceManager.compileMemoryBrief(_projectMemorySelectedFiles.value)
                }.getOrNull()
                ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                    rawPrompt = prompt,
                    brief = brief,
                    isFirstTurn = true,
                    sharingEnabled = true,
                )
            } else {
                prompt
            }

            if (parentConvId != null && _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
                val card = TimelineItem.HandoffCard(
                    id = "ho_${UUID.randomUUID().toString().take(8)}",
                    targetConversationId = newConvId,
                    hostLabel = title,
                    workspacePath = displayPath,
                    promptPreview = prompt.take(160),
                    status = "starting",
                    targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                )
                localController.appendExternalItem(card)
                conversationStore.appendMessage(parentConvId, card)
            }

            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            val ctrl = ensureCloudController(
                conversationId = newConvId,
                projectName = cleanProjectName,
                agyVersion = agyVer,
                cachedSid = null,
                projectId = pinnedProject.projectId,
                targetLabel = title,
            )
            val execJob = viewModelScope.launch {
                withContext(ioDispatcher) { refreshAllData() }
                try {
                    val sid = ctrl.attachOrResume(null, cleanProjectName ?: "default")
                    withContext(ioDispatcher) {
                        conversationStore.getConversation(newConvId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                    ctrl.sendPrompt(text = prompt, wirePromptText = handoffWirePrompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Cloud Agent dispatch failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    if (ctrl.state.value.items.none { it is TimelineItem.UserMessage }) {
                        ctrl.appendExternalItem(userMsg)
                    }
                    ctrl.appendExternalItem(errItem)
                    val errState = ctrl.state.value.copy(status = "error", errorMessage = errMsg)
                    persistCloudBackgroundSnapshot(newConvId, cleanProjectName, errState)
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = title,
                        targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                        status = "error",
                        state = errState,
                    )
                }
            }
            remoteSessionPool.get(newConvId)?.executionJob = execJob
            return "Dispatched task to Cloud Agent $title ($displayPath) as conversation $newConvId. A live handoff card has been added to chat."
        }

        val resolvedHostId = pinnedProject?.hostId
            ?: hostId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Provide either project_id or host_id with workspace_path.")
        val host = remoteHostStore.getHost(resolvedHostId)
            ?: throw IllegalArgumentException("Unknown remote host: $resolvedHostId")
        val resolvedWorkspace = workspacePath?.trim()?.takeIf { it.isNotEmpty() }
            ?: pinnedProject?.workspacePath?.takeIf { it.isNotBlank() }
            ?: host.defaultWorkspace
        val newConvId = "pconv_${UUID.randomUUID().toString().take(12)}"
        val folderName = resolvedWorkspace.trimEnd('/').substringAfterLast('/').ifEmpty { host.label }

        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = newConvId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                projectId = pinnedProject?.projectId,
                workspacePath = resolvedWorkspace,
                title = folderName,
                preview = prompt.take(120),
                status = "connecting",
                parentConversationId = parentConvId,
                updatedAt = now,
                createdAt = now,
            ),
        )
        val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
        val handoffWirePrompt = if (host.shareMemoryByDefault) {
            val brief = runCatching {
                workspaceManager.compileMemoryBrief(_projectMemorySelectedFiles.value)
            }.getOrNull()
            ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = prompt,
                brief = brief,
                isFirstTurn = true,
                sharingEnabled = true,
            )
        } else {
            prompt
        }
        if (background) {
            conversationStore.replaceMessages(newConvId, listOf(userMsg))
        }

        // Insert linked Project Mode card inside the active Assistant chat
        if (parentConvId != null && _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
            val card = TimelineItem.HandoffCard(
                id = "ho_${UUID.randomUUID().toString().take(8)}",
                targetConversationId = newConvId,
                hostLabel = host.label,
                workspacePath = resolvedWorkspace,
                promptPreview = prompt.take(160),
                status = if (background) "running (detached)" else "starting",
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
            )
            localController.appendExternalItem(card)
            conversationStore.appendMessage(parentConvId, card)
        }

        if (background) {
            launchDetachedRemoteTurn(
                conversationId = newConvId,
                host = host,
                workspacePath = resolvedWorkspace,
                existingSid = null,
                priorItems = emptyList(),
                prompt = prompt,
                wirePrompt = handoffWirePrompt,
                isFollowup = false,
            )
        } else {
            val execJob = viewModelScope.launch {
                withContext(ioDispatcher) { refreshAllData() }
                val auth = loadAuthForHost(host)
                if (auth == null) {
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                    val errItems = listOf(userMsg, errItem)
                    withContext(ioDispatcher) {
                        conversationStore.replaceMessages(newConvId, errItems)
                        conversationStore.getConversation(newConvId)?.let { existing ->
                            conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                        }
                        refreshAllData()
                    }
                    if (_activeConversationId.value == newConvId) {
                        _sessionState.value = _sessionState.value.copy(items = errItems, status = "error", errorMessage = errItem.message)
                    }
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = "error",
                        state = SessionUiState(items = errItems, status = "error", errorMessage = errItem.message),
                    )
                    return@launch
                }

                var ctrl: AcpSessionController? = null
                try {
                    ctrl = ensureRemoteController(
                        conversationId = newConvId,
                        host = host,
                        auth = auth,
                        workspace = resolvedWorkspace,
                        cachedSid = null,
                        cancelHandoffJob = false,
                    )
                    ctrl.initialize()
                    val transport = remoteSessionPool.get(newConvId)?.transport
                    val resolvedCwd = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: resolvedWorkspace
                    remoteSessionPool.get(newConvId)?.workspacePath = resolvedCwd
                    val sid = ctrl.attachOrResume(null, resolvedCwd)
                    withContext(ioDispatcher) {
                        conversationStore.getConversation(newConvId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    workspacePath = resolvedCwd,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                    if (_activeConversationId.value == newConvId) {
                        _activeWorkspacePath.value = resolvedCwd
                    }
                    ctrl.sendPrompt(text = prompt, wirePromptText = handoffWirePrompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Remote dispatch failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    val errState = if (ctrl != null) {
                        if (ctrl.state.value.items.none { it is TimelineItem.UserMessage }) {
                            ctrl.appendExternalItem(userMsg)
                        }
                        ctrl.appendExternalItem(errItem)
                        ctrl.state.value.copy(status = "error", errorMessage = errMsg).also {
                            persistRemoteBackgroundSnapshot(newConvId, host.hostId, resolvedWorkspace, it)
                        }
                    } else {
                        val errItems = listOf(userMsg, errItem)
                        withContext(ioDispatcher) {
                            conversationStore.replaceMessages(newConvId, errItems)
                            conversationStore.getConversation(newConvId)?.let { existing ->
                                conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                            }
                            refreshAllData()
                        }
                        if (_activeConversationId.value == newConvId) {
                            _sessionState.value = _sessionState.value.copy(items = errItems, status = "error", errorMessage = errMsg)
                        }
                        SessionUiState(items = errItems, status = "error", errorMessage = errMsg)
                    }
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = "error",
                        state = errState,
                    )
                }
            }
            val handle = remoteSessionPool.get(newConvId)
            if (handle != null) {
                handle.executionJob = execJob
            } else {
                val placeholder = RemoteSessionHandle(
                    conversationId = newConvId,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = host.hostId,
                    projectId = pinnedProject?.projectId,
                    targetLabel = host.label,
                    workspacePath = resolvedWorkspace,
                    executionJob = execJob,
                )
                val evicted = remoteSessionPool.put(placeholder, protectedConversationId = _activeConversationId.value)
                teardownRemoteHandles(evicted)
            }
        }
        return "Dispatched task to ${host.label} ($resolvedWorkspace) as conversation $newConvId. A live handoff card has been added to chat."
    }

    internal fun handleMcpRemoteTasksList(limit: Int, parentConversationId: String?): String {
        val all = conversationStore.listConversations(null)
            .filter {
                it.mode == ConversationRecord.MODE_PROJECT_SSH || it.mode == ConversationRecord.MODE_PROJECT_CLOUD
            }
            .filter { parentConversationId == null || it.parentConversationId == parentConversationId }
            .take(limit.coerceIn(1, 50))
        if (all.isEmpty()) {
            return if (parentConversationId != null) {
                "No remote tasks found for parent conversation $parentConversationId."
            } else {
                "No remote tasks found."
            }
        }
        return all.joinToString("\n\n") { rec ->
            val liveHandle = remoteSessionPool.get(rec.conversationId)
            val liveState = liveHandle?.controller?.state?.value
            val status = liveState?.status ?: if (liveHandle?.executionJob?.isActive == true) "streaming" else rec.status
            val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
            } else {
                PinnedProjectRecord.TARGET_REMOTE_SSH
            }
            buildString {
                appendLine("conversation_id: ${rec.conversationId}")
                appendLine("target_type: $targetType")
                appendLine("title: ${rec.title}")
                rec.hostId?.let { appendLine("host_id: $it") }
                rec.projectId?.let { appendLine("project_id: $it") }
                appendLine("workspace_path: ${rec.workspacePath}")
                appendLine("status: $status")
                rec.parentConversationId?.let { appendLine("parent_conversation_id: $it") }
                liveState?.pendingPermission?.let { perm ->
                    appendLine("pending_approval: ${perm.title} (request_id=${perm.requestId})")
                }
                if (rec.preview.isNotBlank()) appendLine("preview: ${rec.preview}")
                appendLine("updated_at: ${rec.updatedAt}")
            }.trimEnd()
        }
    }

    internal fun handleMcpRemoteTaskStatus(conversationId: String): String {
        val rec = conversationStore.getConversation(conversationId)
            ?: throw IllegalArgumentException("Unknown remote conversation_id: $conversationId")
        val liveHandle = remoteSessionPool.get(conversationId)
        val liveState = liveHandle?.controller?.state?.value
        val items = liveState?.items?.takeIf { it.isNotEmpty() } ?: conversationStore.loadMessages(conversationId)
        val status = when {
            liveState != null -> liveState.status
            liveHandle?.executionJob?.isActive == true -> "streaming"
            else -> rec.status
        }
        val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
        } else {
            PinnedProjectRecord.TARGET_REMOTE_SSH
        }
        val changedFiles = RemoteOutcomeExtractor.extractChangedFiles(items)
        val latestReply = RemoteOutcomeExtractor.extractLatestReply(items, maxChars = 1800)
        val errorText = liveState?.let { RemoteOutcomeExtractor.extractLatestError(it) }
            ?: (items.lastOrNull { it is TimelineItem.SystemNotice && it.isError } as? TimelineItem.SystemNotice)?.message
        return buildString {
            appendLine("conversation_id: ${rec.conversationId}")
            appendLine("target_type: $targetType")
            appendLine("title: ${rec.title}")
            rec.hostId?.let { appendLine("host_id: $it") }
            rec.projectId?.let { appendLine("project_id: $it") }
            appendLine("workspace_path: ${rec.workspacePath}")
            appendLine("status: $status")
            rec.parentConversationId?.let { appendLine("parent_conversation_id: $it") }
            liveState?.pendingPermission?.let { perm ->
                appendLine("pending_approval_id: ${perm.requestId}")
                appendLine("pending_approval_title: ${perm.title}")
                appendLine("pending_approval_kind: ${perm.kind}")
            }
            liveState?.pendingQuestion?.let { q ->
                appendLine("pending_question: ${q.message}")
            }
            appendLine("changed_files_count: ${changedFiles.size}")
            if (changedFiles.isNotEmpty()) {
                appendLine("changed_files: ${changedFiles.take(15).joinToString(", ")}")
            }
            if (!errorText.isNullOrBlank()) {
                appendLine("error: $errorText")
            }
            if (!latestReply.isNullOrBlank()) {
                appendLine("latest_reply:")
                appendLine(latestReply)
            }
        }.trimEnd()
    }

    internal fun handleMcpRemoteTaskFollowup(
        conversationId: String,
        prompt: String,
        background: Boolean = false,
    ): String {
        val rec = conversationStore.getConversation(conversationId)
            ?: throw IllegalArgumentException("Unknown remote conversation_id: $conversationId")
        if (rec.mode != ConversationRecord.MODE_PROJECT_SSH && rec.mode != ConversationRecord.MODE_PROJECT_CLOUD) {
            throw IllegalArgumentException("Conversation $conversationId is not a remote Project Mode conversation.")
        }
        val cleanPrompt = prompt.trim().ifEmpty {
            throw IllegalArgumentException("Follow-up prompt cannot be empty.")
        }

        val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
        } else {
            TimelineItem.HandoffCard.TARGET_REMOTE_SSH
        }
        val nextCardStatus = if (background && rec.mode == ConversationRecord.MODE_PROJECT_SSH) "running (detached)" else "running"
        updateParentHandoffCard(rec.parentConversationId, conversationId) { card ->
            card.copy(
                status = nextCardStatus,
                errorMessage = null,
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )
        }
        remoteSessionPool.get(conversationId)?.apply {
            lastTerminalNotificationKey = null
            lastApprovalNotificationId = null
        }

        if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val cleanProjectName = rec.workspacePath.takeUnless { it == "default" || it.isBlank() }
            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            val ctrl = ensureCloudController(
                conversationId = conversationId,
                projectName = cleanProjectName,
                agyVersion = agyVer,
                cachedSid = rec.acpSessionId,
                projectId = rec.projectId,
                targetLabel = rec.title,
            )
            val execJob = viewModelScope.launch {
                try {
                    val currentSid = ctrl.state.value.sessionId
                    val targetSid = rec.acpSessionId ?: currentSid
                    val sid = if (
                        ctrl.state.value.transportState is TransportState.Connected &&
                        !currentSid.isNullOrBlank() &&
                        (targetSid == null || targetSid == currentSid)
                    ) {
                        currentSid
                    } else {
                        ctrl.attachOrResume(targetSid, cleanProjectName ?: "default")
                    }
                    withContext(ioDispatcher) {
                        conversationStore.getConversation(conversationId)?.let { existing ->
                            if (existing.acpSessionId != sid) {
                                conversationStore.upsertConversation(existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()))
                            }
                        }
                    }
                    ctrl.sendPrompt(text = cleanPrompt, wirePromptText = cleanPrompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Cloud Agent follow-up failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    ctrl.appendExternalItem(errItem)
                    val errState = ctrl.state.value.copy(status = "error", errorMessage = errMsg)
                    persistCloudBackgroundSnapshot(conversationId, rec.workspacePath, errState)
                    notifyParentOfChildTransition(
                        childConversationId = conversationId,
                        targetLabel = rec.title,
                        targetType = targetType,
                        status = "error",
                        state = errState,
                    )
                }
            }
            remoteSessionPool.get(conversationId)?.executionJob = execJob
            return "Sent follow-up to Cloud Agent conversation $conversationId."
        }

        val hostId = rec.hostId ?: throw IllegalArgumentException("SSH conversation $conversationId is missing host_id.")
        val host = remoteHostStore.getHost(hostId)
            ?: throw IllegalArgumentException("Unknown remote host: $hostId")
        val priorItems = remoteSessionPool.get(conversationId)?.controller?.state?.value?.items
            ?.takeIf { it.isNotEmpty() }
            ?: conversationStore.loadMessages(conversationId)

        if (background) {
            launchDetachedRemoteTurn(
                conversationId = conversationId,
                host = host,
                workspacePath = rec.workspacePath,
                existingSid = rec.acpSessionId,
                priorItems = priorItems,
                prompt = cleanPrompt,
                wirePrompt = cleanPrompt,
                isFollowup = true,
            )
            return "Sent detached follow-up to ${host.label} conversation $conversationId."
        }

        val execJob = viewModelScope.launch {
            val auth = loadAuthForHost(host)
            if (auth == null) {
                val errMsg = "SSH key not found in vault."
                val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                val updatedItems = priorItems + errItem
                withContext(ioDispatcher) {
                    conversationStore.replaceMessages(conversationId, updatedItems)
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                    }
                    refreshAllData()
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = targetType,
                    status = "error",
                    state = SessionUiState(items = updatedItems, status = "error", errorMessage = errMsg),
                )
                return@launch
            }
            var ctrl: AcpSessionController? = null
            try {
                ctrl = ensureRemoteController(
                    conversationId = conversationId,
                    host = host,
                    auth = auth,
                    workspace = rec.workspacePath,
                    cachedSid = rec.acpSessionId,
                    cancelHandoffJob = false,
                )
                if (ctrl.state.value.items.isEmpty() && priorItems.isNotEmpty()) {
                    ctrl.restoreCachedView(rec.acpSessionId, rec.title, priorItems)
                }
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    ctrl.initialize()
                }
                val transport = remoteSessionPool.get(conversationId)?.transport
                val resolvedCwd = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: rec.workspacePath
                val targetSid = rec.acpSessionId ?: ctrl.state.value.sessionId
                val currentSid = ctrl.state.value.sessionId
                val sid = if (
                    ctrl.state.value.transportState is TransportState.Connected &&
                    !currentSid.isNullOrBlank() &&
                    (targetSid == null || targetSid == currentSid)
                ) {
                    currentSid
                } else {
                    ctrl.attachOrResume(targetSid, resolvedCwd)
                }
                withContext(ioDispatcher) {
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid || existing.workspacePath != resolvedCwd) {
                            conversationStore.upsertConversation(
                                existing.copy(acpSessionId = sid, workspacePath = resolvedCwd, updatedAt = ConversationStore.nowIso()),
                            )
                        }
                    }
                }
                ctrl.sendPrompt(text = cleanPrompt, wirePromptText = cleanPrompt)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val errMsg = t.message ?: "Remote follow-up failed."
                val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                val errState = if (ctrl != null) {
                    ctrl.appendExternalItem(errItem)
                    ctrl.state.value.copy(status = "error", errorMessage = errMsg).also {
                        persistRemoteBackgroundSnapshot(conversationId, host.hostId, rec.workspacePath, it)
                    }
                } else {
                    SessionUiState(items = priorItems + errItem, status = "error", errorMessage = errMsg)
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = targetType,
                    status = "error",
                    state = errState,
                )
            }
        }
        remoteSessionPool.get(conversationId)?.executionJob = execJob
        return "Sent follow-up to ${host.label} conversation $conversationId."
    }

    fun resolveHandoffPermission(
        targetConversationId: String,
        requestId: String,
        decision: PermissionDecision,
    ) {
        val handle = remoteSessionPool.get(targetConversationId)
        val ctrl = handle?.controller ?: return
        ctrl.resolvePermission(requestId, decision)
        val parentId = _activeConversationId.value
        val nextStatus = if (decision == PermissionDecision.DENY) "running" else "running"
        updateParentHandoffCard(parentId, targetConversationId) { card ->
            card.copy(
                status = nextStatus,
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )
        }
    }

    private fun launchDetachedRemoteTurn(
        conversationId: String,
        host: RemoteHostRecord,
        workspacePath: String,
        existingSid: String?,
        priorItems: List<TimelineItem>,
        prompt: String,
        wirePrompt: String,
        isFollowup: Boolean,
    ) {
        val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
        val baseItems = if (isFollowup) priorItems + userMsg else listOf(userMsg)
        val execJob = viewModelScope.launch(ioDispatcher) {
            if (isFollowup) {
                conversationStore.replaceMessages(conversationId, baseItems)
            }
            refreshAllData()
            val auth = loadAuthForHost(host)
            if (auth == null) {
                val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                val errItems = baseItems + errItem
                conversationStore.replaceMessages(conversationId, errItems)
                conversationStore.getConversation(conversationId)?.let { existing ->
                    conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                }
                if (_activeConversationId.value == conversationId) {
                    _sessionState.value = _sessionState.value.copy(items = errItems, status = "error", errorMessage = errItem.message)
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    status = "error",
                    state = SessionUiState(items = errItems, status = "error", errorMessage = errItem.message),
                )
                refreshAllData()
                return@launch
            }

            var outText = ""
            var convSid: String? = existingSid
            val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
            val outcome = runCatching {
                sshClient.runDetachedServerTurn(
                    host = host,
                    auth = auth,
                    workspacePath = workspacePath,
                    acpSessionId = existingSid,
                    prompt = wirePrompt,
                    onTextDelta = { chunk ->
                        outText += chunk
                        if (_activeConversationId.value == conversationId) {
                            _sessionState.value = _sessionState.value.copy(
                                sessionId = convSid,
                                items = baseItems + TimelineItem.AssistantMessage(assistantId, outText),
                                status = "streaming",
                            )
                        }
                    },
                    onSessionId = { convSid = it },
                )
            }
            val finalItems = baseItems.toMutableList()
            if (outText.isNotBlank()) finalItems.add(TimelineItem.AssistantMessage(assistantId, outText))
            var finalStatus = "idle"
            var errMsg: String? = null
            outcome.onSuccess { res ->
                if (res.exitCode != 0 && outText.isBlank()) {
                    finalStatus = "error"
                    errMsg = res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" }
                    finalItems.add(
                        TimelineItem.SystemNotice(
                            "err_${UUID.randomUUID().toString().take(6)}",
                            errMsg!!,
                            isError = true,
                        ),
                    )
                }
            }.onFailure { t ->
                if (t is CancellationException) throw t
                finalStatus = "error"
                val failureMsg = t.message ?: "Detached SSH error"
                errMsg = failureMsg
                finalItems.add(
                    TimelineItem.SystemNotice(
                        "err_${UUID.randomUUID().toString().take(6)}",
                        failureMsg,
                        isError = true,
                    ),
                )
            }
            conversationStore.replaceMessages(conversationId, finalItems)
            conversationStore.getConversation(conversationId)?.let { existing ->
                conversationStore.upsertConversation(
                    existing.copy(
                        acpSessionId = convSid ?: existing.acpSessionId,
                        preview = outText.take(120).ifBlank { existing.preview },
                        status = finalStatus,
                        updatedAt = ConversationStore.nowIso(),
                    ),
                )
            }
            if (_activeConversationId.value == conversationId) {
                _sessionState.value = _sessionState.value.copy(
                    sessionId = convSid,
                    items = finalItems,
                    status = finalStatus,
                    errorMessage = errMsg,
                )
            }
            notifyParentOfChildTransition(
                childConversationId = conversationId,
                targetLabel = host.label,
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                status = if (finalStatus == "error") "error" else "completed",
                state = SessionUiState(
                    sessionId = convSid,
                    items = finalItems,
                    status = finalStatus,
                    errorMessage = errMsg,
                ),
            )
            refreshAllData()
        }
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            targetLabel = host.label,
            workspacePath = workspacePath,
            executionJob = execJob,
            isDetached = true,
        )
        val evicted = remoteSessionPool.put(handle, protectedConversationId = _activeConversationId.value)
        teardownRemoteHandles(evicted)
    }

    private fun updateParentHandoffCard(
        parentConversationId: String?,
        targetConversationId: String,
        transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
    ) {
        if (parentConversationId == null) {
            localController.updateHandoffCard(targetConversationId, transform)
            return
        }
        if (_activeConversationId.value == parentConversationId &&
            _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
        ) {
            localController.updateHandoffCard(targetConversationId, transform)
        }
        viewModelScope.launch(ioDispatcher) {
            conversationStore.updateHandoffCard(parentConversationId, targetConversationId, transform)
        }
    }

    private fun notifyParentOfChildTransition(
        childConversationId: String,
        targetLabel: String,
        targetType: String,
        status: String,
        state: SessionUiState,
    ) {
        viewModelScope.launch(ioDispatcher) {
            val childRecord = conversationStore.getConversation(childConversationId)
            val parentConvId = childRecord?.parentConversationId ?: return@launch
            val changedFiles = RemoteOutcomeExtractor.extractChangedFiles(state.items)
            val conciseOutcome = RemoteOutcomeExtractor.extractConciseOutcome(state.items)
            val errorText = if (status == "error") RemoteOutcomeExtractor.extractLatestError(state) else null
            val pendingPerm = if (status == "needs approval") state.pendingPermission else null

            val cardTransform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard = { card ->
                card.copy(
                    status = status,
                    targetType = targetType,
                    outcomeSummary = conciseOutcome ?: card.outcomeSummary,
                    errorMessage = if (status == "error") (errorText ?: "Remote task failed.") else null,
                    changedFilesCount = changedFiles.size.takeIf { it > 0 } ?: card.changedFilesCount,
                    pendingApprovalId = pendingPerm?.requestId,
                    pendingApprovalTitle = pendingPerm?.title,
                )
            }
            if (_activeConversationId.value == parentConvId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                localController.updateHandoffCard(childConversationId, cardTransform)
            }
            conversationStore.updateHandoffCard(parentConvId, childConversationId, cardTransform)

            val handle = remoteSessionPool.get(childConversationId)
            val isTerminal = status == "completed" || status == "error"
            val isApproval = status == "needs approval" && pendingPerm != null
            if (!isTerminal && !isApproval) return@launch

            if (isApproval) {
                val approvalId = pendingPerm.requestId
                if (handle?.lastApprovalNotificationId == approvalId) return@launch
                handle?.lastApprovalNotificationId = approvalId
            } else {
                val terminalKey = "$status:${state.items.size}:${conciseOutcome.orEmpty()}:${errorText.orEmpty()}"
                if (handle?.lastTerminalNotificationKey == terminalKey) return@launch
                handle?.lastTerminalNotificationKey = terminalKey
            }

            val prefix = if (targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT) {
                "Cloud Agent · $targetLabel"
            } else {
                "Remote · $targetLabel"
            }
            val filesSuffix = if (changedFiles.isNotEmpty()) {
                " (${changedFiles.size} file${if (changedFiles.size == 1) "" else "s"} changed)"
            } else {
                ""
            }
            val noticeText = when (status) {
                "completed" -> "$prefix completed$filesSuffix: ${conciseOutcome ?: "Task finished."}"
                "error" -> "$prefix failed: ${errorText ?: "Remote execution error."}"
                else -> "$prefix needs approval: ${pendingPerm?.title ?: "Permission requested."}"
            }
            val noticeItem = TimelineItem.SystemNotice(
                id = "ho_notice_${UUID.randomUUID().toString().take(8)}",
                message = noticeText,
                isError = status == "error",
            )
            if (_activeConversationId.value == parentConvId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                localController.appendExternalItem(noticeItem)
            }
            conversationStore.appendMessage(parentConvId, noticeItem)

            val inboxTitle = when (status) {
                "completed" -> "$prefix completed"
                "error" -> "$prefix failed"
                else -> "$prefix needs approval"
            }
            val inboxSummary = buildString {
                when (status) {
                    "completed" -> append(conciseOutcome ?: "Task finished.")
                    "error" -> append(errorText ?: "Remote execution error.")
                    else -> append(pendingPerm?.title ?: "Approval required.")
                }
                if (changedFiles.isNotEmpty()) {
                    append("\n\nChanged files (${changedFiles.size}): ${changedFiles.take(8).joinToString(", ")}")
                }
            }
            routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = "ho_inbox_${UUID.randomUUID().toString().take(10)}",
                    source = InboxItemRecord.SOURCE_REMOTE_HANDOFF,
                    title = inboxTitle,
                    summaryMarkdown = inboxSummary,
                    conversationId = childConversationId,
                    isRead = false,
                    createdAt = ConversationStore.nowIso(),
                ),
            )
            refreshRoutineData()
        }
    }

    fun setChatModeFilter(filter: ChatModeFilter) {
        if (_chatModeFilter.value == filter) return
        _chatModeFilter.value = filter
        if (_chatSearchQuery.value.isNotBlank()) {
            runChatSearch(_chatSearchQuery.value, filter)
        }
    }

    fun setChatSearchQuery(query: String) {
        _chatSearchQuery.value = query
        if (query.isBlank()) {
            chatSearchJob?.cancel()
            _chatSearchResults.value = emptyList()
        } else {
            runChatSearch(query, _chatModeFilter.value)
        }
    }

    private fun runChatSearch(query: String, filter: ChatModeFilter) {
        chatSearchJob?.cancel()
        chatSearchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(80)
            _chatSearchResults.value = conversationStore.searchConversations(query, filter)
        }
    }

    private fun rerunActiveChatSearch() {
        val query = _chatSearchQuery.value
        if (query.isNotBlank()) {
            _chatSearchResults.value = conversationStore.searchConversations(query, _chatModeFilter.value)
        }
    }

    fun consumePendingScrollTarget() {
        _pendingScrollToMessageSeq.value = null
        _pendingInitialFindQuery.value = null
    }

    fun requestExportConversation(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val record = conversationStore.getConversation(conversationId)
            if (record != null) {
                _exportTargetConversation.value = record
            }
        }
    }

    fun dismissExportSheet() {
        _exportTargetConversation.value = null
    }

    fun exportConversationToUri(
        conversationId: String,
        options: ExportOptions,
        uri: Uri,
    ) {
        _exportTargetConversation.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val (record, items) = loadConversationForExport(conversationId)
                    ?: throw IllegalStateException("Conversation not found.")
                val payload = ConversationExporter.export(record, items, options)
                app.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Could not open export destination.")
                _statusMessage.value = "Saved ${ConversationExporter.suggestFilename(record.title, options.format)}"
            }.onFailure { err ->
                _statusMessage.value = err.message ?: "Export failed."
            }
        }
    }

    fun prepareConversationShareFile(
        conversationId: String,
        options: ExportOptions,
        onReady: (File, ExportFormat) -> Unit,
    ) {
        _exportTargetConversation.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val (record, items) = loadConversationForExport(conversationId)
                    ?: throw IllegalStateException("Conversation not found.")
                val payload = ConversationExporter.export(record, items, options)
                val exportDir = File(app.cacheDir, "exports").apply { mkdirs() }
                // Clean up stale cached exports older than 1 hour
                val cutoff = System.currentTimeMillis() - 3_600_000L
                exportDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
                val fileName = ConversationExporter.suggestFilename(record.title, options.format)
                val outFile = File(exportDir, fileName)
                outFile.writeText(payload, Charsets.UTF_8)
                withContext(Dispatchers.Main) {
                    onReady(outFile, options.format)
                }
            }.onFailure { err ->
                _statusMessage.value = err.message ?: "Could not prepare share file."
            }
        }
    }

    private fun loadConversationForExport(conversationId: String): Pair<ConversationRecord, List<TimelineItem>>? {
        val record = conversationStore.getConversation(conversationId) ?: return null
        val liveItems = if (_activeConversationId.value == conversationId && _sessionState.value.items.isNotEmpty()) {
            _sessionState.value.items
        } else {
            conversationStore.loadMessages(conversationId)
        }
        return record to liveItems
    }

    fun openConversation(
        conversationId: String,
        targetMessageSeq: Int? = null,
        initialFindQuery: String? = null,
    ) {
        val cleanFindQuery = initialFindQuery?.takeIf { it.isNotBlank() }
        if (isLocalSessionBusy()) {
            if (_activeConversationId.value == conversationId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                _pendingScrollToMessageSeq.value = targetMessageSeq
                _pendingInitialFindQuery.value = cleanFindQuery
            } else {
                _statusMessage.value = "Finish or stop the current response before switching conversations."
            }
            return
        }
        voiceEngine.stopStandaloneSpeech()
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _composerNotice.value = null
        _chatRecoveryState.value = null
        _remoteFilesError.value = null
        lastFailedPrompt = null
        val previousActiveId = _activeConversationId.value
        val draftFlushJob = previousActiveId?.let { keystrokeCoordinator.flushDraft(it) }
        if (previousActiveId != null && previousActiveId != conversationId) {
            persistenceScheduler.flushNow(previousActiveId)
        }
        viewModelScope.launch {
            draftFlushJob?.join()
            val (record, messages, draft, parentTitle) = withContext(ioDispatcher) {
                val loadedRecord = conversationStore.getConversation(conversationId)
                val loadedParentTitle = loadedRecord?.parentConversationId?.let { parentId ->
                    conversationStore.getConversation(parentId)?.title
                }
                Quad(
                    loadedRecord,
                    conversationStore.loadMessages(conversationId),
                    conversationStore.loadComposerDraft(conversationId),
                    loadedParentTitle,
                )
            }
            if (record == null) return@launch
            _activeParentConversationId.value = record.parentConversationId
            _activeParentConversationTitle.value = parentTitle

            if (record.mode == ConversationRecord.MODE_PROJECT_SSH && record.hostId != null) {
                val host = withContext(ioDispatcher) { remoteHostStore.getHost(record.hostId) }
                _projectMemoryEnabled.value = host?.shareMemoryByDefault ?: true
                _pendingMemoryFacts.value = emptyList()
                refreshProjectMemoryBrief()
                val existingHandle = remoteSessionPool.get(record.conversationId)
                if (existingHandle?.controller != null) {
                    remoteSessionPool.touch(record.conversationId)
                    _activeConversationId.value = record.conversationId
                    _activeConversationMode.value = record.mode
                    _activeHostId.value = host?.hostId ?: record.hostId
                    _activeHostLabel.value = host?.label ?: "Remote"
                    _activeWorkspacePath.value = (existingHandle.transport as? SshExecAcpTransport)?.resolvedWorkspacePath
                        ?: existingHandle.workspacePath
                    _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
                    _activeDraft.value = draft.text
                    _activeAttachments.value = draft.attachments
                    _sessionState.value = existingHandle.controller.state.value
                } else {
                    _activeConversationId.value = record.conversationId
                    _activeConversationMode.value = record.mode
                    _activeHostId.value = host?.hostId ?: record.hostId
                    _activeHostLabel.value = host?.label ?: "Remote"
                    _activeWorkspacePath.value = record.workspacePath
                    _activeAttachMode.value = if (existingHandle?.isDetached == true && existingHandle.executionJob?.isActive == true) {
                        RemoteAttachMode.SERVER_DETACHED
                    } else {
                        RemoteAttachMode.ACP_DIRECT
                    }
                    _activeDraft.value = draft.text
                    _activeAttachments.value = draft.attachments
                    _sessionState.value = SessionUiState(
                        sessionId = record.acpSessionId,
                        target = ExecutionTarget.RemoteSsh(record.hostId, record.workspacePath, _activeAttachMode.value),
                        title = record.title,
                        items = messages,
                    )
                }
            } else if (record.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                val existingHandle = remoteSessionPool.get(record.conversationId)
                if (existingHandle != null) remoteSessionPool.touch(record.conversationId)
                _projectMemoryEnabled.value = preferences.cloudShareMemoryByDefault.value
                _pendingMemoryFacts.value = emptyList()
                refreshProjectMemoryBrief()
                _activeConversationId.value = record.conversationId
                _activeConversationMode.value = record.mode
                _activeHostId.value = null
                _activeHostLabel.value = record.workspacePath
                _activeWorkspacePath.value = record.workspacePath
                _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
                _activeDraft.value = draft.text
                _activeAttachments.value = draft.attachments
                _sessionState.value = existingHandle?.controller?.state?.value ?: SessionUiState(
                    sessionId = record.acpSessionId,
                    target = ExecutionTarget.CloudRemoteAgent(record.workspacePath.takeUnless { it == "default" }),
                    title = record.title,
                    items = messages,
                )
            } else {
                val resolvedSlug = resolveAvailablePersonaSlug(record.agentId)
                val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                _activeConversationId.value = record.conversationId
                _activeConversationMode.value = record.mode
                _activeWorkspacePath.value = record.workspacePath
                _activeDraft.value = draft.text
                _activeAttachments.value = draft.attachments
                _stackedSkills.value = emptyList()
                _activeHostId.value = null
                _activeHostLabel.value = null
                ctrl.restoreCachedView(record.acpSessionId, record.title, messages)
                _sessionState.value = ctrl.state.value
                refreshSkills()
            }
            _pendingScrollToMessageSeq.value = targetMessageSeq
            _pendingInitialFindQuery.value = cleanFindQuery
        }
    }

    fun backToHub() {
        voiceEngine.stopStandaloneSpeech()
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        val activeId = _activeConversationId.value
        if (activeId != null) {
            persistenceScheduler.flushNow(activeId)
            val draftFlushJob = keystrokeCoordinator.flushDraft(activeId)
            viewModelScope.launch(ioDispatcher) {
                draftFlushJob?.join()
                refreshAllData()
            }
        }
        _composerNotice.value = null
        _chatRecoveryState.value = null
        _remoteFilesError.value = null
        lastFailedPrompt = null
        _activeConversationId.value = null
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        _pendingScrollToMessageSeq.value = null
        _pendingInitialFindQuery.value = null
    }

    fun dismissChatRecovery() {
        _chatRecoveryState.value = null
    }

    fun handleChatRecoveryAction(action: ChatRecoveryAction) {
        when (action) {
            ChatRecoveryAction.RECONNECT -> reconnectRemote()
            ChatRecoveryAction.RETRY_SEND -> {
                val prompt = _activeDraft.value.trim().ifEmpty { lastFailedPrompt.orEmpty() }
                if (prompt.isNotEmpty() || _activeAttachments.value.isNotEmpty() || _stackedSkills.value.isNotEmpty()) {
                    sendPrompt(prompt)
                } else {
                    _chatRecoveryState.value = null
                }
            }
            ChatRecoveryAction.SWITCH_TO_BACKGROUND -> {
                _activeAttachMode.value = RemoteAttachMode.SERVER_DETACHED
                _chatRecoveryState.value = null
                _statusMessage.value = "Switched to Background (agy server) mode."
            }
            ChatRecoveryAction.OPEN_PROJECTS -> {
                backToHub()
                selectTab(AgyntTab.PROJECTS)
            }
            ChatRecoveryAction.OPEN_MIND -> {
                backToHub()
                selectTab(AgyntTab.MIND)
            }
            ChatRecoveryAction.DISMISS -> _chatRecoveryState.value = null
        }
    }

    private fun clearDraftAfterDispatch(
        conversationId: String,
        sentPrompt: String,
        sentAttachments: List<ComposerAttachment> = emptyList(),
        sentSkills: List<SkillEntry> = emptyList(),
    ) {
        if (_activeConversationId.value == conversationId) {
            if (_activeDraft.value.trim() == sentPrompt.trim()) {
                _activeDraft.value = ""
            }
            if (sentAttachments.isNotEmpty()) {
                val sentIds = sentAttachments.map { it.id }.toSet()
                _activeAttachments.update { cur -> cur.filterNot { it.id in sentIds } }
            }
            if (sentSkills.isNotEmpty()) {
                val sentSlugs = sentSkills.map { it.slug }.toSet()
                _stackedSkills.update { cur -> cur.filterNot { it.slug in sentSlugs } }
            }
        }
        _chatRecoveryState.value = null
        lastFailedPrompt = null
        val remainingText = if (_activeConversationId.value == conversationId) _activeDraft.value else ""
        val remainingAtts = if (_activeConversationId.value == conversationId) _activeAttachments.value else emptyList()
        if (remainingText.isEmpty() && remainingAtts.isEmpty()) {
            keystrokeCoordinator.clearDraft(conversationId)
        } else {
            keystrokeCoordinator.saveDraftNow(conversationId, remainingText, remainingAtts)
        }
    }

    private suspend fun preserveDraftOnFailure(
        conversationId: String,
        prompt: String,
        attachments: List<ComposerAttachment> = if (_activeConversationId.value == conversationId) _activeAttachments.value else emptyList(),
        skills: List<SkillEntry> = if (_activeConversationId.value == conversationId) _stackedSkills.value else emptyList(),
    ) {
        lastFailedPrompt = prompt
        if (_activeConversationId.value == conversationId) {
            if (_activeDraft.value.isBlank()) _activeDraft.value = prompt
            if (_activeAttachments.value.isEmpty() && attachments.isNotEmpty()) {
                _activeAttachments.value = attachments
            }
            if (_stackedSkills.value.isEmpty() && skills.isNotEmpty()) {
                _stackedSkills.value = skills
            }
        }
        val toPersist = if (_activeConversationId.value == conversationId) {
            _activeDraft.value.ifBlank { prompt }
        } else {
            prompt
        }
        keystrokeCoordinator.saveDraftNow(conversationId, toPersist, attachments).join()
    }

    fun onDraftChange(text: String) {
        if (voiceEngine.state.value.isDictating) {
            dictationBaseDraft = text
        }
        _activeDraft.value = text
        val activeId = _activeConversationId.value ?: return
        keystrokeCoordinator.scheduleDraftSave(activeId, text, _activeAttachments.value)
    }

    fun clearComposerNotice() {
        _composerNotice.value = null
    }

    fun stageAttachmentUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            _composerNotice.value = "File attachments are not yet supported in Cloud mode."
            viewModelScope.launch(Dispatchers.IO) { cleanupTemporaryCameraFiles(uris) }
            return
        }
        val activeId = _activeConversationId.value
        viewModelScope.launch(Dispatchers.IO) {
            val added = mutableListOf<ComposerAttachment>()
            val errors = mutableListOf<String>()
            uris.forEach { uri ->
                try {
                    attachmentStagingManager.stageUri(app.contentResolver, uri)
                        .onSuccess { added.add(it) }
                        .onFailure { err -> errors.add(err.message ?: "Failed to attach file.") }
                } finally {
                    cleanupTemporaryCameraFiles(listOf(uri))
                }
            }
            if (added.isNotEmpty() && _activeConversationId.value == activeId) {
                var snapshot: List<ComposerAttachment> = emptyList()
                _activeAttachments.update { cur ->
                    snapshot = cur + added
                    snapshot
                }
                if (activeId != null) {
                    keystrokeCoordinator.saveDraftNow(activeId, _activeDraft.value, snapshot).join()
                }
            }
            if (errors.isNotEmpty()) {
                _composerNotice.value = errors.first()
            } else {
                _composerNotice.value = null
            }
        }
    }

    private fun cleanupTemporaryCameraFiles(uris: List<Uri>) {
        val ownAuthority = "${app.packageName}.fileprovider"
        val cameraDir = runCatching { File(app.cacheDir, "camera").canonicalFile }.getOrNull() ?: return
        uris.forEach { uri ->
            if (uri.scheme != "content" || uri.authority != ownAuthority) return@forEach
            val fileName = uri.lastPathSegment?.substringAfterLast('/') ?: return@forEach
            if (!fileName.startsWith("capture_")) return@forEach
            runCatching {
                val target = File(cameraDir, fileName).canonicalFile
                if (target.parentFile == cameraDir && target.isFile) {
                    target.delete()
                }
            }
        }
    }

    fun removeStagedAttachment(attachmentId: String) {
        val current = _activeAttachments.value
        val updated = current.filterNot { it.id == attachmentId }
        if (updated.size == current.size) return
        _activeAttachments.value = updated
        val activeId = _activeConversationId.value
        val saveJob = activeId?.let { keystrokeCoordinator.saveDraftNow(it, _activeDraft.value, updated) }
        viewModelScope.launch(Dispatchers.IO) {
            saveJob?.join()
            attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
        }
    }

    fun createQuickNote(
        title: String,
        content: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> },
    ) {
        val cleanTitle = title.trim().ifEmpty { "Quick Note" }
        val cleanBody = content.trim()
        if (cleanBody.isEmpty()) {
            onResult(false, "Note text cannot be empty.")
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val outcome = runCatching {
                val created = workspaceManager.createNote(cleanTitle, "# $cleanTitle\n\n$cleanBody\n")
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Saved note to ${created.relativePath}"
                created
            }
            withContext(Dispatchers.Main.immediate) {
                outcome.onSuccess {
                    _composerNotice.value = null
                    onResult(true, null)
                }.onFailure { err ->
                    val message = err.message ?: "Could not save quick note."
                    _composerNotice.value = message
                    onResult(false, message)
                }
            }
        }
    }

    fun addStackedSkill(skill: SkillEntry) {
        if (!skill.enabled) return
        val current = _stackedSkills.value
        if (current.any { it.slug == skill.slug }) return
        if (current.size >= SlashPromptBuilder.MAX_STACKED_SKILLS) {
            _statusMessage.value = "You can stack up to ${SlashPromptBuilder.MAX_STACKED_SKILLS} skills per message."
            return
        }
        _stackedSkills.value = SlashPromptBuilder.addStackedSkill(current, skill)
    }

    fun removeStackedSkill(slug: String) {
        _stackedSkills.value = SlashPromptBuilder.removeStackedSkill(_stackedSkills.value, slug)
    }

    fun sendPrompt(text: String) {
        if (voiceEngine.state.value.isDictating) {
            voiceEngine.stopDictation()
        }
        val trimmed = text.trim()
        val attachments = _activeAttachments.value
        val isLocalMode = _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
        val selectedSkills = if (isLocalMode) _stackedSkills.value else emptyList()
        if (trimmed.isEmpty() && attachments.isEmpty() && selectedSkills.isEmpty()) return
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD && attachments.isNotEmpty()) {
            _composerNotice.value = "File attachments are not yet supported in Cloud mode. Remove attachments to send."
            return
        }
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH && attachments.isNotEmpty()) {
            if (_activeAttachMode.value == RemoteAttachMode.SERVER_DETACHED) {
                _composerNotice.value = "Attachments are not supported in detached SSH background mode. Remove attachments or switch to interactive SSH."
                return
            }
            if (attachments.any { !it.isImage }) {
                _composerNotice.value = "Only image attachments are supported over remote SSH right now. Remove non-image files to send."
                return
            }
        }
        val activeId = _activeConversationId.value ?: run {
            startNewConversation(trimmed)
            return
        }
        _composerNotice.value = null
        _chatRecoveryState.value = null

        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
            sendRemotePrompt(activeId, trimmed, attachments)
            return
        }
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            sendCloudPrompt(activeId, trimmed)
            return
        }

        val displayPrompt = SlashPromptBuilder.formatDisplayPrompt(trimmed, selectedSkills)
        val assembledPrompt = SlashPromptBuilder.assemblePrompt(trimmed, selectedSkills)
        viewModelScope.launch {
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(activeId) }
            val resolvedSlug = resolveAvailablePersonaSlug(record?.agentId ?: _activePersonaSlug.value)
            val ctrl = ensureLocalControllerForPersona(resolvedSlug)
            val existingSessionId = record?.acpSessionId
            val existingItems = _sessionState.value.items
            val needsSeed = existingSessionId.isNullOrBlank() &&
                ctrl.state.value.sessionId.isNullOrBlank() &&
                existingItems.isNotEmpty()
            val wirePrompt = if (needsSeed) {
                MessageActionsHelper.buildSeededPrompt(existingItems, assembledPrompt)
            } else {
                assembledPrompt
            }
            try {
                val targetSid = existingSessionId ?: ctrl.state.value.sessionId
                val currentSid = ctrl.state.value.sessionId
                val sid = if (
                    ctrl.state.value.transportState is TransportState.Connected &&
                    !currentSid.isNullOrBlank() &&
                    (targetSid == null || targetSid == currentSid)
                ) {
                    currentSid
                } else {
                    ctrl.attachOrResume(
                        acpSessionId = targetSid,
                        cwd = AgyCliContract.GUEST_WORKSPACE,
                    )
                }
                val isFreshSession = existingSessionId.isNullOrBlank() || existingSessionId != sid
                if (isFreshSession) {
                    applyPersonaDefaults(ctrl, resolvedSlug)
                }
                withContext(Dispatchers.IO) {
                    conversationStore.getConversation(activeId)?.let { existing ->
                        if (existing.acpSessionId != sid || existing.agentId != resolvedSlug) {
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    agentId = resolvedSlug,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                }
                ctrl.sendPrompt(
                    text = displayPrompt,
                    wirePromptText = wirePrompt,
                    attachments = attachments,
                    onDispatched = { clearDraftAfterDispatch(activeId, trimmed, attachments, selectedSkills) },
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                preserveDraftOnFailure(activeId, trimmed, attachments, selectedSkills)
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    throwable = t,
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    hasDraft = true,
                )
                if (voiceEngine.state.value.isActive) {
                    wasStreamingForVoice = false
                    voiceEngine.resumeListening()
                }
            }
        }
    }

    private fun isTurnBusy(): Boolean {
        val st = _sessionState.value.status
        return st == "streaming" || st == "connecting"
    }

    fun readAloudMessage(messageId: String, text: String) {
        voiceEngine.speakStandalone(messageId, text)
    }

    fun stopReadAloud() {
        voiceEngine.stopStandaloneSpeech()
    }

    fun deleteMessage(messageId: String) {
        if (isTurnBusy()) return
        val activeId = _activeConversationId.value ?: return
        val currentItems = _sessionState.value.items
        val updated = currentItems.filterNot { it.id == messageId }
        if (updated.size == currentItems.size) return

        if (voiceState.value.speakingMessageId == messageId) {
            voiceEngine.stopStandaloneSpeech()
        }

        when (_activeConversationMode.value) {
            ConversationRecord.MODE_PROJECT_SSH,
            ConversationRecord.MODE_PROJECT_CLOUD,
            -> remoteSessionPool.get(activeId)?.controller?.replaceTimelineItems(updated)
            else -> localController.replaceTimelineItems(updated)
        }
        _sessionState.value = _sessionState.value.copy(items = updated)

        val preview = updated.lastOrNull {
            it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
        }?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text.ifBlank {
                    it.attachments.firstOrNull()?.let { att -> "Attachment: ${att.displayName}" }.orEmpty()
                }
                else -> ""
            }
        }.orEmpty().let { AgyntMarkdownParser.toPlainPreview(it, 140) }

        persistenceScheduler.cancel(activeId)
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.replaceMessages(activeId, updated)
            attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
            conversationStore.getConversation(activeId)?.let { existing ->
                conversationStore.upsertConversation(
                    existing.copy(
                        preview = preview,
                        updatedAt = ConversationStore.nowIso(),
                    ),
                )
            }
            refreshAllData()
        }
        _statusMessage.value = "Message deleted."
    }

    fun editAndResendMessage(messageId: String, newText: String) {
        if (isTurnBusy()) return
        val plan = MessageActionsHelper.computeEditRewind(_sessionState.value.items, messageId, newText)
            ?: return
        if (plan.promptToSend.isBlank()) return
        executeRewindAndSend(plan)
    }

    fun regenerateAssistantMessage(messageId: String) {
        if (isTurnBusy()) return
        val plan = MessageActionsHelper.computeRegenerateRewind(_sessionState.value.items, messageId)
            ?: run {
                _statusMessage.value = "No preceding prompt found to regenerate."
                return
            }
        executeRewindAndSend(plan)
    }

    private fun executeRewindAndSend(plan: RewindPlan) {
        val activeId = _activeConversationId.value ?: return
        voiceEngine.stopStandaloneSpeech()
        persistenceScheduler.cancel(activeId)
        val currentTitle = _sessionState.value.title
        val wirePrompt = MessageActionsHelper.buildSeededPrompt(plan.retainedItems, plan.promptToSend)
        val mode = _activeConversationMode.value

        if (mode == ConversationRecord.MODE_PROJECT_SSH) {
            val hostId = _activeHostId.value ?: return
            val workspace = _activeWorkspacePath.value ?: "~"
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    conversationStore.replaceMessages(activeId, plan.retainedItems)
                    conversationStore.getConversation(activeId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(acpSessionId = null, updatedAt = ConversationStore.nowIso()),
                        )
                    }
                }
                val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) } ?: run {
                    _statusMessage.value = "Remote host no longer exists."
                    return@launch
                }
                val auth = loadAuthForHost(host) ?: run {
                    _statusMessage.value = "SSH key not found in vault."
                    return@launch
                }
                if (_activeAttachMode.value == RemoteAttachMode.SERVER_DETACHED) {
                    _sessionState.value = _sessionState.value.copy(
                        sessionId = null,
                        items = plan.retainedItems,
                    )
                    runDetachedPrompt(
                        conversationId = activeId,
                        host = host,
                        auth = auth,
                        workspace = workspace,
                        existingSid = null,
                        prompt = plan.promptToSend,
                        wirePrompt = wirePrompt,
                    )
                    return@launch
                }
                try {
                    val ctrl = ensureRemoteController(activeId, host, auth, workspace, null)
                    if (ctrl.state.value.transportState !is TransportState.Connected) {
                        ctrl.initialize()
                    }
                    val resolvedCwd = (remoteSessionPool.get(activeId)?.transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                    val sid = ctrl.startFreshSessionWithItems(resolvedCwd, currentTitle, plan.retainedItems)
                    withContext(Dispatchers.IO) {
                        conversationStore.getConversation(activeId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    workspacePath = resolvedCwd,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                    ctrl.sendPrompt(plan.promptToSend, wirePrompt, plan.attachments)
                } catch (t: Throwable) {
                    _statusMessage.value = t.message ?: "SSH session reset failed."
                }
            }
            return
        }

        if (mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val projectName = _activeWorkspacePath.value?.takeUnless { it == "default" || it.isBlank() }
            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    conversationStore.replaceMessages(activeId, plan.retainedItems)
                    conversationStore.getConversation(activeId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(acpSessionId = null, updatedAt = ConversationStore.nowIso()),
                        )
                    }
                }
                try {
                    val ctrl = ensureCloudController(activeId, projectName, agyVer, null)
                    val sid = ctrl.startFreshSessionWithItems(projectName ?: "default", currentTitle, plan.retainedItems)
                    withContext(Dispatchers.IO) {
                        conversationStore.getConversation(activeId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()),
                            )
                        }
                    }
                    try {
                        ctrl.sendPrompt(plan.promptToSend, wirePrompt, plan.attachments)
                    } finally {
                        val updatedSid = ctrl.state.value.sessionId
                        if (!updatedSid.isNullOrBlank() && updatedSid != sid) {
                            withContext(Dispatchers.IO + NonCancellable) {
                                conversationStore.getConversation(activeId)?.let { existing ->
                                    if (existing.acpSessionId != updatedSid) {
                                        conversationStore.upsertConversation(
                                            existing.copy(acpSessionId = updatedSid, updatedAt = ConversationStore.nowIso()),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    _statusMessage.value = t.message ?: "Cloud session reset failed."
                }
            }
            return
        }

        viewModelScope.launch {
            localController.replaceTimelineItems(plan.retainedItems)
            withContext(Dispatchers.IO) {
                conversationStore.replaceMessages(activeId, plan.retainedItems)
                conversationStore.getConversation(activeId)?.let { existing ->
                    conversationStore.upsertConversation(
                        existing.copy(acpSessionId = null, updatedAt = ConversationStore.nowIso()),
                    )
                }
            }
            try {
                val resolvedSlug = resolveAvailablePersonaSlug(_activePersonaSlug.value)
                val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                val sid = ctrl.startFreshSessionWithItems(
                    cwd = AgyCliContract.GUEST_WORKSPACE,
                    title = currentTitle,
                    retainedItems = plan.retainedItems,
                )
                applyPersonaDefaults(ctrl, resolvedSlug)
                withContext(Dispatchers.IO) {
                    conversationStore.getConversation(activeId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(
                                acpSessionId = sid,
                                agentId = resolvedSlug,
                                updatedAt = ConversationStore.nowIso(),
                            ),
                        )
                    }
                }
                ctrl.sendPrompt(plan.promptToSend, wirePrompt, plan.attachments)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Failed to re-seed local agy session."
            }
        }
    }

    fun forkConversationAtMessage(messageId: String) {
        val activeId = _activeConversationId.value ?: return
        val prefix = MessageActionsHelper.computeForkPrefix(_sessionState.value.items, messageId)
            ?: return
        val currentTitle = _sessionState.value.title
        val currentMode = _activeConversationMode.value
        val currentHostId = _activeHostId.value
        val currentWorkspace = _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE

        viewModelScope.launch {
            val newConvId = withContext(Dispatchers.IO) {
                val existing = conversationStore.getConversation(activeId)
                val idPrefix = when (existing?.mode ?: currentMode) {
                    ConversationRecord.MODE_PROJECT_SSH -> "pconv"
                    ConversationRecord.MODE_PROJECT_CLOUD -> "cconv"
                    else -> "conv"
                }
                val forkedId = "${idPrefix}_${UUID.randomUUID().toString().take(12)}"
                val now = ConversationStore.nowIso()
                val preview = prefix.lastOrNull {
                    it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
                }?.let {
                    when (it) {
                        is TimelineItem.AssistantMessage -> it.text
                        is TimelineItem.UserMessage -> it.text
                        else -> ""
                    }
                }.orEmpty().let { AgyntMarkdownParser.toPlainPreview(it, 140) }

                val forkedRecord = ConversationRecord(
                    conversationId = forkedId,
                    mode = existing?.mode ?: currentMode,
                    hostId = existing?.hostId ?: currentHostId,
                    projectId = existing?.projectId,
                    acpSessionId = null,
                    workspacePath = existing?.workspacePath ?: currentWorkspace,
                    title = MessageActionsHelper.deriveForkTitle(existing?.title ?: currentTitle),
                    preview = preview,
                    status = "idle",
                    modelId = existing?.modelId,
                    thoughtLevel = existing?.thoughtLevel,
                    agentId = existing?.agentId,
                    parentConversationId = activeId,
                    isPinned = false,
                    updatedAt = now,
                    createdAt = now,
                )
                conversationStore.upsertConversation(forkedRecord)
                conversationStore.replaceMessages(forkedId, prefix)
                refreshAllData()
                forkedId
            }
            openConversation(newConvId)
            _statusMessage.value = "Forked to new chat."
        }
    }

    fun saveMessageToMemory(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.seedIfMissing()
                val existing = runCatching { workspaceManager.readFile("MEMORY.md") }.getOrDefault("")
                val updated = MessageActionsHelper.formatMemoryAppend(
                    existingContent = existing,
                    messageText = clean,
                    timestampIso = ConversationStore.nowIso(),
                )
                workspaceManager.writeFile("MEMORY.md", updated)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Saved to MEMORY.md"
            }.onFailure {
                _statusMessage.value = it.message ?: "Could not save to MEMORY.md."
            }
        }
    }

    fun saveMessageAsNote(title: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val resolvedTitle = title.trim().ifEmpty { MessageActionsHelper.deriveNoteTitle(clean) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val created = workspaceManager.createNote(resolvedTitle, clean)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Saved to ${created.relativePath}"
            }.onFailure {
                _statusMessage.value = it.message ?: "Could not save note."
            }
        }
    }

    private fun sendRemotePrompt(
        conversationId: String,
        prompt: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: "~"
        viewModelScope.launch {
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) } ?: run {
                preserveDraftOnFailure(conversationId, prompt, attachments)
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    rawMessage = "Remote host no longer exists.",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = true,
                )
                if (voiceEngine.state.value.isActive) {
                    wasStreamingForVoice = false
                    voiceEngine.resumeListening()
                }
                return@launch
            }
            val auth = loadAuthForHost(host) ?: run {
                preserveDraftOnFailure(conversationId, prompt, attachments)
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    rawMessage = "SSH key not found in vault.",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = true,
                )
                if (voiceEngine.state.value.isActive) {
                    wasStreamingForVoice = false
                    voiceEngine.resumeListening()
                }
                return@launch
            }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(conversationId) }
            val existingItems = _sessionState.value.items
            val isFirstTurn = record?.acpSessionId.isNullOrBlank() &&
                existingItems.none { it is TimelineItem.UserMessage }
            val needsSeed = record?.acpSessionId.isNullOrBlank() && existingItems.isNotEmpty()
            val memoryEnabled = _projectMemoryEnabled.value
            val compiledBrief = if (isFirstTurn && memoryEnabled) {
                withContext(Dispatchers.IO) {
                    runCatching { workspaceManager.compileMemoryBrief(_projectMemorySelectedFiles.value) }.getOrNull()
                }
            } else {
                null
            }
            val baseWirePrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = prompt,
                brief = compiledBrief,
                isFirstTurn = isFirstTurn,
                sharingEnabled = memoryEnabled,
            )
            val wirePrompt = if (needsSeed) {
                MessageActionsHelper.buildSeededPrompt(existingItems, baseWirePrompt)
            } else {
                baseWirePrompt
            }

            if (_activeAttachMode.value == RemoteAttachMode.SERVER_DETACHED) {
                runDetachedPrompt(conversationId, host, auth, workspace, record?.acpSessionId, prompt, wirePrompt)
                return@launch
            }

            try {
                val ctrl = ensureRemoteController(conversationId, host, auth, workspace, record?.acpSessionId)
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    ctrl.initialize()
                }
                val resolvedCwd = (remoteSessionPool.get(conversationId)?.transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                val targetSid = record?.acpSessionId ?: ctrl.state.value.sessionId
                val currentSid = ctrl.state.value.sessionId
                val sid = if (
                    ctrl.state.value.transportState is TransportState.Connected &&
                    !currentSid.isNullOrBlank() &&
                    (targetSid == null || targetSid == currentSid)
                ) {
                    currentSid
                } else {
                    ctrl.attachOrResume(targetSid, resolvedCwd)
                }
                withContext(Dispatchers.IO) {
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid || existing.workspacePath != resolvedCwd) {
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    workspacePath = resolvedCwd,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                }
                if (_activeConversationId.value == conversationId) {
                    _activeWorkspacePath.value = resolvedCwd
                }
                ctrl.sendPrompt(
                    text = prompt,
                    wirePromptText = wirePrompt,
                    attachments = attachments,
                    onDispatched = { clearDraftAfterDispatch(conversationId, prompt, attachments) },
                )
                if (preferences.autoDistillProjectSessions.value && _activeConversationId.value == conversationId) {
                    distillActiveSessionToDailyLog(silent = true)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                preserveDraftOnFailure(conversationId, prompt, attachments)
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    throwable = t,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = true,
                    canSwitchToBackground = _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT,
                )
                if (voiceEngine.state.value.isActive) {
                    wasStreamingForVoice = false
                    voiceEngine.resumeListening()
                }
            }
        }
    }

    private fun runDetachedPrompt(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        existingSid: String?,
        prompt: String,
        wirePrompt: String = prompt,
    ) {
        remoteSessionPool.get(conversationId)?.executionJob?.cancel()
        clearDraftAfterDispatch(conversationId, prompt)
        val userItem = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(8)}", prompt)
        val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
        val initialItems = if (_activeConversationId.value == conversationId) {
            _sessionState.value.items + userItem
        } else {
            listOf(userItem)
        }
        if (_activeConversationId.value == conversationId) {
            _sessionState.value = _sessionState.value.copy(
                items = initialItems,
                status = "streaming",
                errorMessage = null,
            )
        }
        val execJob = viewModelScope.launch {
            var accum = ""
            var sid = existingSid
            var currentItems = initialItems
            runCatching {
                sshClient.runDetachedServerTurn(
                    host = host,
                    auth = auth,
                    workspacePath = workspace,
                    acpSessionId = existingSid,
                    prompt = wirePrompt,
                    onSessionId = { sid = it },
                    onTextDelta = { chunk ->
                        accum += chunk
                        val cur = currentItems.filterNot { it.id == assistantId }
                        currentItems = cur + TimelineItem.AssistantMessage(assistantId, accum)
                        if (_activeConversationId.value == conversationId) {
                            _sessionState.value = _sessionState.value.copy(
                                sessionId = sid,
                                items = currentItems,
                            )
                        }
                    },
                )
            }.onSuccess { res ->
                val isErr = res.exitCode != 0 && accum.isBlank()
                val notice = if (isErr) {
                    preserveDraftOnFailure(conversationId, prompt)
                    val mapped = ChatErrorMapper.mapRecoveryError(
                        rawMessage = res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" },
                        mode = ConversationRecord.MODE_PROJECT_SSH,
                        hasDraft = true,
                    )
                    if (_activeConversationId.value == conversationId) {
                        _chatRecoveryState.value = mapped
                    }
                    listOf(
                        TimelineItem.SystemNotice(
                            id = "err_${UUID.randomUUID().toString().take(6)}",
                            message = mapped.summary,
                            isError = true,
                            recoveryAction = "resend",
                            failedPrompt = prompt,
                            technicalDetail = mapped.technicalDetail,
                        ),
                    )
                } else emptyList()
                val finalItems = currentItems + notice
                val finalState = SessionUiState(
                    sessionId = sid,
                    target = ExecutionTarget.RemoteSsh(host.hostId, workspace, RemoteAttachMode.SERVER_DETACHED),
                    title = _sessionState.value.title,
                    items = finalItems,
                    status = if (isErr) "error" else "idle",
                    errorMessage = if (isErr) res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" } else null,
                )
                if (_activeConversationId.value == conversationId) {
                    _sessionState.value = _sessionState.value.copy(
                        sessionId = sid,
                        items = finalItems,
                        status = if (isErr) "error" else "idle",
                    )
                } else {
                    persistRemoteBackgroundSnapshot(conversationId, host.hostId, workspace, finalState)
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    status = if (isErr) "error" else "completed",
                    state = finalState,
                )
                if (preferences.autoDistillProjectSessions.value && accum.isNotBlank() && _activeConversationId.value == conversationId) {
                    distillActiveSessionToDailyLog(silent = true)
                }
            }.onFailure { t ->
                if (t is CancellationException) throw t
                if (accum.isBlank()) {
                    preserveDraftOnFailure(conversationId, prompt)
                }
                val mapped = ChatErrorMapper.mapRecoveryError(
                    throwable = t,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = accum.isBlank(),
                )
                val errNotice = TimelineItem.SystemNotice(
                    id = "err_${UUID.randomUUID().toString().take(6)}",
                    message = mapped.summary,
                    isError = true,
                    recoveryAction = "resend",
                    failedPrompt = prompt,
                    technicalDetail = mapped.technicalDetail,
                )
                val finalItems = currentItems + errNotice
                val finalState = SessionUiState(
                    sessionId = sid,
                    target = ExecutionTarget.RemoteSsh(host.hostId, workspace, RemoteAttachMode.SERVER_DETACHED),
                    title = _sessionState.value.title,
                    items = finalItems,
                    status = "error",
                    errorMessage = t.message ?: mapped.summary,
                )
                if (_activeConversationId.value == conversationId) {
                    _chatRecoveryState.value = mapped
                    _sessionState.value = _sessionState.value.copy(
                        items = finalItems,
                        status = "error",
                    )
                } else {
                    persistRemoteBackgroundSnapshot(conversationId, host.hostId, workspace, finalState)
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    status = "error",
                    state = finalState,
                )
            }
        }
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            targetLabel = host.label,
            workspacePath = workspace,
            executionJob = execJob,
            isDetached = true,
        )
        val evicted = remoteSessionPool.put(handle, protectedConversationId = _activeConversationId.value)
        teardownRemoteHandles(evicted)
    }

    private fun isRemoteSessionBusy(): Boolean = remoteSessionPool.hasAnyBusy()

    internal fun ensureRemoteController(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        cachedSid: String?,
        cancelHandoffJob: Boolean = true,
    ): AcpSessionController {
        val existingHandle = remoteSessionPool.get(conversationId)
        if (existingHandle?.controller != null && existingHandle.mode == ConversationRecord.MODE_PROJECT_SSH) {
            remoteSessionPool.touch(conversationId)
            return existingHandle.controller
        }
        val transport = remoteTransportFactory?.invoke(host, auth, workspace) ?: SshExecAcpTransport(
            sshClient = sshClient,
            host = host,
            auth = auth,
            workspacePath = workspace,
        )
        val ctrl = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.RemoteSsh(host.hostId, workspace, _activeAttachMode.value),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = app.appScope,
        )
        if (_activeConversationId.value == conversationId) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid ?: _sessionState.value.sessionId,
                title = _sessionState.value.title,
                items = _sessionState.value.items,
            )
        }
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            targetLabel = host.label,
            workspacePath = workspace,
            controller = ctrl,
            transport = transport,
        )
        handle.observerJob = viewModelScope.launch {
            ctrl.state.collect { st ->
                remoteSessionPool.touch(conversationId)
                val resolvedPath = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                handle.workspacePath = resolvedPath
                val isViewingThis = _activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                    _activeConversationId.value == conversationId
                if (isViewingThis) {
                    _sessionState.value = st
                }
                if (ConversationPersistenceScheduler.shouldPersistRemoteInBackground(isViewingThis, st)) {
                    persistRemoteBackgroundSnapshot(conversationId, host.hostId, resolvedPath, st)
                }
                val cardStatus = when (st.status) {
                    "connecting" -> "starting"
                    "streaming" -> "running"
                    "awaiting_approval" -> "needs approval"
                    "error" -> "error"
                    "idle" -> if (st.items.any { it is TimelineItem.AssistantMessage || it is TimelineItem.ToolCallBlock }) "completed" else null
                    else -> null
                }
                if (cardStatus != null) {
                    notifyParentOfChildTransition(
                        childConversationId = conversationId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = cardStatus,
                        state = st,
                    )
                }
                if (st.transportState is TransportState.Error &&
                    _activeConversationId.value == conversationId &&
                    !_isReconnecting.value &&
                    _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT
                ) {
                    scheduleRemoteReconnect()
                }
            }
        }
        val evicted = remoteSessionPool.put(handle, protectedConversationId = _activeConversationId.value)
        teardownRemoteHandles(evicted, cancelExecutionJob = cancelHandoffJob)
        return ctrl
    }

    private fun persistRemoteBackgroundSnapshot(
        conversationId: String,
        hostId: String,
        workspacePath: String,
        st: SessionUiState,
    ) {
        val fallbackTitle = workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { "Remote Project" }
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = hostId,
                workspacePath = workspacePath,
                agentId = null,
                state = st,
                fallbackTitle = fallbackTitle,
                deriveTitleFromFirstUserMessage = false,
            ),
        )
    }

    private fun persistCloudBackgroundSnapshot(
        conversationId: String,
        projectName: String?,
        st: SessionUiState,
    ) {
        val workspacePath = projectName?.takeIf { it.isNotBlank() } ?: "default"
        val fallbackTitle = projectName?.takeIf { it.isNotBlank() } ?: "Cloud Agent"
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                hostId = null,
                workspacePath = workspacePath,
                agentId = null,
                state = st,
                fallbackTitle = fallbackTitle,
                deriveTitleFromFirstUserMessage = false,
            ),
        )
    }

    private fun scheduleRemoteReconnect() {
        val convId = _activeConversationId.value ?: return
        val handle = remoteSessionPool.get(convId) ?: return
        handle.reconnectJob?.cancel()
        handle.reconnectJob = viewModelScope.launch {
            _isReconnecting.value = true
            try {
                val outcome = SshExecAcpTransport.runReconnectWithBackoff(
                    delaysMs = SshExecAcpTransport.RECONNECT_BACKOFF_DELAYS_MS,
                    shouldContinue = {
                        _activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                            _activeConversationId.value == convId &&
                            _activeWorkspacePath.value != null &&
                            remoteSessionPool.get(convId)?.controller != null
                    },
                    onCleanupFailedAttempt = {
                        remoteSessionPool.get(convId)?.transport?.disconnect(graceful = false)
                    },
                ) {
                    val workspace = _activeWorkspacePath.value ?: return@runReconnectWithBackoff
                    val activeHandle = remoteSessionPool.get(convId) ?: return@runReconnectWithBackoff
                    val ctrl = activeHandle.controller ?: return@runReconnectWithBackoff
                    if (ctrl.state.value.transportState !is TransportState.Connected) {
                        ctrl.initialize()
                    }
                    val resolvedCwd = (activeHandle.transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                    ctrl.attachOrResume(ctrl.state.value.sessionId, resolvedCwd)
                }
                when (outcome) {
                    SshExecAcpTransport.ReconnectOutcome.Reconnected -> {
                        _chatRecoveryState.value = null
                    }
                    SshExecAcpTransport.ReconnectOutcome.Aborted -> Unit
                    is SshExecAcpTransport.ReconnectOutcome.Exhausted -> {
                        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                            _activeConversationId.value == convId
                        ) {
                            val transportErr = (remoteSessionPool.get(convId)?.controller?.state?.value?.transportState as? TransportState.Error)?.message
                            _chatRecoveryState.value = ChatErrorMapper.forSshReconnectExhausted(
                                lastError = outcome.lastError,
                                rawMessage = transportErr,
                                hasDraft = _activeDraft.value.isNotBlank() || !lastFailedPrompt.isNullOrBlank(),
                                canSwitchToBackground = _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT,
                            )
                        }
                    }
                }
            } finally {
                _isReconnecting.value = false
            }
        }
    }

    fun reconnectRemote() {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        val convId = _activeConversationId.value ?: return
        remoteSessionPool.get(convId)?.reconnectJob?.cancel()
        viewModelScope.launch {
            _isReconnecting.value = true
            _chatRecoveryState.value = null
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(convId) }
            if (host == null) {
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    rawMessage = "Remote host no longer exists.",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = _activeDraft.value.isNotBlank(),
                )
            } else if (auth == null) {
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    rawMessage = "SSH key not found in vault.",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hasDraft = _activeDraft.value.isNotBlank(),
                )
            } else {
                runCatching {
                    val ctrl = ensureRemoteController(convId, host, auth, workspace, record?.acpSessionId)
                    if (ctrl.state.value.transportState !is TransportState.Connected) {
                        ctrl.initialize()
                    }
                    val resolvedCwd = (remoteSessionPool.get(convId)?.transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                    val sid = ctrl.attachOrResume(record?.acpSessionId, resolvedCwd)
                    if (_activeConversationId.value == convId) {
                        _activeWorkspacePath.value = resolvedCwd
                    }
                    withContext(Dispatchers.IO) {
                        conversationStore.getConversation(convId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(acpSessionId = sid, workspacePath = resolvedCwd, updatedAt = ConversationStore.nowIso()),
                            )
                        }
                    }
                }.onSuccess {
                    _chatRecoveryState.value = null
                }.onFailure { t ->
                    _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                        throwable = t,
                        mode = ConversationRecord.MODE_PROJECT_SSH,
                        hasDraft = _activeDraft.value.isNotBlank() || !lastFailedPrompt.isNullOrBlank(),
                        canSwitchToBackground = _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT,
                    )
                }
            }
            _isReconnecting.value = false
        }
    }

    fun toggleAttachMode() {
        _activeAttachMode.value = if (_activeAttachMode.value == RemoteAttachMode.ACP_DIRECT) {
            RemoteAttachMode.SERVER_DETACHED
        } else {
            RemoteAttachMode.ACP_DIRECT
        }
    }

    fun fetchRemoteDiff() {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        remoteDiffJob?.cancel()
        _remoteDiffState.value = _remoteDiffState.value.copy(
            isLoading = true,
            errorMessage = null,
        )
        remoteDiffJob = viewModelScope.launch {
            val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            if (host == null || auth == null) {
                _remoteDiffState.value = _remoteDiffState.value.copy(
                    isLoading = false,
                    errorMessage = "Host or SSH key unavailable.",
                )
                return@launch
            }
            runCatching { remoteDiffFetcher(host, auth, workspace) }
                .onSuccess { rawDiff ->
                    val parsed = withContext(defaultDispatcher) {
                        DiffParser.parseToState(rawDiff)
                    }
                    _remoteDiffState.value = DiffUiState(
                        parsed = parsed,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        isLoading = false,
                        errorMessage = if (t is MissingSshCredentialsException) {
                            "Host or SSH key unavailable."
                        } else {
                            t.message
                        },
                    )
                }
        }
    }

    fun stageRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.stageFile(host, auth, workspace, relativePath)
        }
    }

    fun unstageRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.unstageFile(host, auth, workspace, relativePath)
        }
    }

    fun revertRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.revertFile(host, auth, workspace, relativePath)
        }
    }

    private fun runRemoteGitFileAction(
        relativePath: String,
        action: suspend (RemoteHostRecord, SshAuthConfig, String) -> Unit,
    ) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        if (_remoteDiffActionBusyPath.value != null) return
        _remoteDiffActionBusyPath.value = relativePath
        _remoteDiffState.value = _remoteDiffState.value.copy(errorMessage = null)
        viewModelScope.launch {
            try {
                val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
                val auth = host?.let { loadAuthForHost(it) }
                if (host == null || auth == null) {
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        errorMessage = "Host or SSH key unavailable.",
                    )
                    return@launch
                }
                runCatching {
                    action(host, auth, workspace)
                    remoteDiffFetcher(host, auth, workspace)
                }.onSuccess { refreshedDiff ->
                    val parsed = withContext(defaultDispatcher) {
                        DiffParser.parseToState(refreshedDiff)
                    }
                    _remoteDiffState.value = DiffUiState(
                        parsed = parsed,
                        isLoading = false,
                        errorMessage = null,
                    )
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        errorMessage = t.message ?: "Git action failed.",
                    )
                }
            } finally {
                _remoteDiffActionBusyPath.value = null
            }
        }
    }

    fun fetchRemoteFiles(query: String) {
        fetchRemoteFiles(query = query, forceRefresh = false)
    }

    fun fetchRemoteFiles(query: String, forceRefresh: Boolean) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        remoteFilesCacheController.query(
            hostId = hostId,
            workspacePath = workspace,
            query = query,
            forceRefresh = forceRefresh,
        )
    }

    private fun clearRemoteFilesCacheForHost(hostId: String) {
        remoteFilesCacheController.invalidateHost(hostId)
    }

    private fun teardownRemoteHandles(
        handles: List<RemoteSessionHandle>,
        cancelExecutionJob: Boolean = true,
        teardownScope: CoroutineScope = app.appScope,
    ) {
        handles.forEach { handle ->
            handle.reconnectJob?.cancel()
            handle.reconnectJob = null
            if (cancelExecutionJob) {
                handle.executionJob?.cancel()
                handle.executionJob = null
            }
            handle.observerJob?.cancel()
            handle.observerJob = null
            val ctrl = handle.controller
            if (ctrl != null) {
                teardownScope.launch(ioDispatcher + NonCancellable) {
                    runCatching { ctrl.disconnectPreservingView() }
                }
            }
        }
    }

    private fun detachAllRemoteSessions(teardownScope: CoroutineScope = app.appScope) {
        val all = remoteSessionPool.removeAll()
        _isReconnecting.value = false
        teardownRemoteHandles(all, cancelExecutionJob = true, teardownScope = teardownScope)
    }

    fun cancelTurn() {
        actionGuardBroker.cancelAll()
        val activeId = _activeConversationId.value
        if (activeId != null) {
            remoteSessionPool.get(activeId)?.executionJob?.cancel()
        }
        viewModelScope.launch { currentController().cancelTurn() }
        if (voiceEngine.state.value.isActive && voiceEngine.state.value.phase == VoiceModePhase.PROCESSING) {
            wasStreamingForVoice = false
            voiceEngine.resumeListening()
        }
    }

    fun selectConfigOption(configId: String, value: String) {
        viewModelScope.launch {
            try {
                val ctrl = currentController()
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    val activeId = _activeConversationId.value
                    val record = if (activeId != null) withContext(Dispatchers.IO) { conversationStore.getConversation(activeId) } else null
                    val cwd = if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
                        _activeWorkspacePath.value ?: "~"
                    } else AgyCliContract.GUEST_WORKSPACE
                    ctrl.attachOrResume(record?.acpSessionId, cwd)
                }
                ctrl.setConfigOption(configId, value)
            } catch (t: Throwable) {
                _statusMessage.value = ChatErrorMapper.mapConfigError(t)
            }
        }
    }

    fun renameConversation(conversationId: String, title: String) {
        val clean = title.trim().ifEmpty { return }
        viewModelScope.launch(ioDispatcher) {
            conversationStore.updateTitle(conversationId, clean)
            if (_activeConversationId.value == conversationId) {
                currentController().restoreCachedView(
                    acpSessionId = _sessionState.value.sessionId,
                    title = clean,
                    items = _sessionState.value.items,
                )
            }
            refreshConversationLists()
            AgyntWidgets.refreshAll(app)
        }
    }

    fun togglePinConversation(conversationId: String, pinned: Boolean) {
        viewModelScope.launch(ioDispatcher) {
            conversationStore.setPinned(conversationId, pinned)
            refreshConversationLists()
            AgyntWidgets.refreshAll(app)
        }
    }

    fun deleteConversation(conversationId: String) {
        persistenceScheduler.cancel(conversationId)
        keystrokeCoordinator.cancelDraft(conversationId)
        viewModelScope.launch(ioDispatcher) {
            conversationStore.deleteConversation(conversationId)
            attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
            if (_activeConversationId.value == conversationId) {
                _activeConversationId.value = null
                _activeAttachments.value = emptyList()
            }
            refreshConversationLists()
            AgyntWidgets.refreshAll(app)
        }
    }

    fun resolvePermission(requestId: String, decision: PermissionDecision, optionId: String? = null) {
        currentController().resolvePermission(requestId, decision, optionId)
    }

    fun resolveQuestion(requestId: String, action: String, content: Map<String, JsonElement>) {
        currentController().resolveQuestion(requestId, action, content)
    }

    fun resolveActionGuard(requestId: String, decision: ActionGuardDecision) {
        actionGuardBroker.resolve(requestId, decision)
        if (decision == ActionGuardDecision.ALLOW_ALWAYS) {
            viewModelScope.launch(Dispatchers.IO) { refreshPermissionRules() }
        }
    }

    fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) = preferences.setToolGroupEnabled(group, enabled)

    // ── Persona Management ───────────────────────────────────────────────────

    suspend fun readPersonaInstructions(slug: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readPersonaInstructions(slug) }.getOrDefault("")
    }

    fun savePersona(
        existingPersonaId: String?,
        displayName: String,
        slugInput: String,
        description: String,
        iconKey: String,
        defaultModelId: String?,
        defaultThoughtLevel: String?,
        enabledToolGroups: Set<PhoneToolGroup>,
        instructions: String,
        switchAfterCreate: Boolean = false,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val existing = existingPersonaId?.let { personaStore.getPersonaById(it) }
                val existingSlugs = personaStore.listPersonas().map { it.slug }.toSet()
                val resolvedSlug = if (existing != null) {
                    existing.slug
                } else {
                    val requested = slugInput.trim()
                    if (requested.isNotEmpty()) {
                        val valid = PersonaSlugValidator.requireValid(requested)
                        if (valid in existingSlugs) {
                            throw IllegalArgumentException("A persona with slug '$valid' already exists.")
                        }
                        valid
                    } else {
                        PersonaSlugValidator.uniqueSlug(displayName, existingSlugs)
                    }
                }
                val now = ConversationStore.nowIso()
                val record = PersonaRecord(
                    personaId = existing?.personaId ?: "persona_${UUID.randomUUID().toString().take(8)}",
                    slug = resolvedSlug,
                    displayName = displayName.trim().ifEmpty { resolvedSlug },
                    description = description.trim(),
                    iconKey = iconKey.ifBlank { PersonaRecord.ICON_AUTO_AWESOME },
                    defaultModelId = defaultModelId?.trim()?.takeIf { it.isNotEmpty() },
                    defaultThoughtLevel = defaultThoughtLevel?.trim()?.takeIf { it.isNotEmpty() },
                    enabledToolGroups = enabledToolGroups,
                    promptFilePath = "personas/$resolvedSlug.md",
                    isBuiltin = existing?.isBuiltin ?: false,
                    updatedAt = now,
                    createdAt = existing?.createdAt ?: now,
                )
                val saved = personaStore.upsertPersona(record)
                workspaceManager.writePersonaAndSyncAgent(saved, instructions)
                refreshPersonasSync()
                if (saved.slug == _activePersonaSlug.value) {
                    app.activePersonaToolGroups = saved.enabledToolGroups
                }
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = if (existing == null) {
                    "Created persona \"${saved.displayName}\"."
                } else {
                    "Updated persona \"${saved.displayName}\"."
                }
                if (existing == null && switchAfterCreate) {
                    withContext(Dispatchers.Main) {
                        switchPersona(saved.slug)
                    }
                }
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Failed to save persona."
            }
        }
    }

    fun duplicatePersona(personaId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val source = personaStore.getPersonaById(personaId)
                    ?: throw IllegalArgumentException("Persona not found.")
                val sourceInstructions = workspaceManager.readPersonaInstructions(source.slug)
                val duplicated = personaStore.duplicatePersona(personaId)
                    ?: throw IllegalStateException("Could not duplicate persona.")
                workspaceManager.writePersonaAndSyncAgent(duplicated, sourceInstructions)
                refreshPersonasSync()
                _statusMessage.value = "Duplicated as \"${duplicated.displayName}\"."
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Could not duplicate persona."
            }
        }
    }

    fun deletePersona(personaId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val target = personaStore.getPersonaById(personaId) ?: return@runCatching
                personaStore.deletePersona(personaId)
                workspaceManager.deletePersonaFiles(target.slug)
                refreshPersonasSync()
                if (_activePersonaSlug.value == target.slug) {
                    withContext(Dispatchers.Main) {
                        ensureLocalControllerForPersona(BuiltinPersonas.SLUG_AGYNT)
                    }
                }
                _statusMessage.value = "Deleted persona \"${target.displayName}\"."
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Could not delete persona."
            }
        }
    }

    fun refreshPersonas() {
        viewModelScope.launch(ioDispatcher) { refreshPersonasSync() }
    }

    private fun refreshPersonasSync() {
        val list = runCatching { personaStore.listPersonas() }.getOrDefault(emptyList())
        _personas.value = list
        val currentSlug = _activePersonaSlug.value
        val active = list.firstOrNull { it.slug == currentSlug }
            ?: list.firstOrNull { it.isDefaultAgynt }
        if (active != null) {
            app.activePersonaToolGroups = active.enabledToolGroups
        }
    }

    fun revokePermissionRule(ruleId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            permissionRuleStore.deleteRule(ruleId)
            refreshPermissionRules()
            _statusMessage.value = "Permission rule revoked."
        }
    }

    fun refreshMemoryFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            _memoryFiles.value = runCatching { workspaceManager.listFiles() }.getOrDefault(emptyList())
            val available = runCatching { workspaceManager.listSelectableBriefFiles() }.getOrDefault(emptyList())
            _projectMemoryAvailableFiles.value = available
            val selected = _projectMemorySelectedFiles.value.filter { path ->
                available.any { it.relativePath == path }
            }.toSet()
            _projectMemoryBrief.value = runCatching {
                workspaceManager.compileMemoryBrief(selected)
            }.getOrElse {
                CompiledMemoryBrief("", emptyList(), 0, AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS, false)
            }
        }
    }

    /**
     * Distills the active Project Mode conversation on-device using the local `proot`
     * runtime and appends a timestamped entry to `/root/agynt/daily/YYYY-MM-DD.md`.
     * Any durable facts suggested for `MEMORY.md` are surfaced in `pendingMemoryFacts`
     * for explicit user approval and are NEVER written silently.
     */
    fun distillActiveSessionToDailyLog(silent: Boolean = false) {
        if (_isDistillingSession.value) return
        val items = _sessionState.value.items
        if (items.none { it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage }) {
            if (!silent) {
                _statusMessage.value = "Send at least one message before saving to daily memory."
            }
            return
        }
        val title = _sessionState.value.title
        val mode = _activeConversationMode.value
        val targetLabel = when (mode) {
            ConversationRecord.MODE_PROJECT_CLOUD -> "Cloud · ${_activeWorkspacePath.value ?: "default"}"
            ConversationRecord.MODE_PROJECT_SSH -> {
                val folder = _activeWorkspacePath.value?.trimEnd('/')?.substringAfterLast('/').orEmpty().ifEmpty { "~" }
                "${_activeHostLabel.value ?: "Remote"} · $folder"
            }
            else -> "On Device"
        }

        _isDistillingSession.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val prompt = SessionDistillationEngine.buildDistillationPrompt(
                    title = title,
                    targetLabel = targetLabel,
                    items = items,
                )
                val execResult = runCatching {
                    runtimeManager.runProotOneShot(
                        command = SessionDistillationEngine.buildCommand(prompt),
                        guestCwd = AgyCliContract.GUEST_WORKSPACE,
                        timeoutMs = 120_000L,
                    )
                }.getOrNull()

                val parsed = execResult
                    ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
                    ?.let { SessionDistillationEngine.parseDistillationOutput(it.stdout) }
                    ?: SessionDistillationEngine.buildFallbackDistillation(title, items)

                val dateStr = SessionDistillationEngine.todayDateStr()
                val heading = SessionDistillationEngine.currentTimeHeading(title, targetLabel)
                val entry = workspaceManager.appendDailyLog(
                    dateStr = dateStr,
                    heading = heading,
                    bodyMarkdown = parsed.dailySummaryMarkdown,
                )
                _memoryFiles.value = workspaceManager.listFiles()

                if (parsed.suggestedMemoryFacts.isNotEmpty()) {
                    val existingPending = _pendingMemoryFacts.value
                    val newFacts = parsed.suggestedMemoryFacts.map { factText ->
                        PendingMemoryFact(
                            id = "fact_${UUID.randomUUID().toString().take(8)}",
                            text = factText,
                            sourceTitle = title,
                        )
                    }
                    _pendingMemoryFacts.value = existingPending + newFacts
                }
                if (!silent) {
                    val factHint = if (parsed.suggestedMemoryFacts.isNotEmpty()) {
                        " · ${parsed.suggestedMemoryFacts.size} suggested fact(s) to review"
                    } else {
                        ""
                    }
                    _statusMessage.value = "Saved session summary to ${entry.relativePath}$factHint"
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!silent) {
                    _statusMessage.value = t.message ?: "Could not distill session to daily log."
                }
            } finally {
                _isDistillingSession.value = false
            }
        }
    }

    fun approvePendingMemoryFact(factId: String, editedText: String) {
        val clean = editedText.trim()
        _pendingMemoryFacts.value = _pendingMemoryFacts.value.filterNot { it.id == factId }
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.appendFactToMemory(clean)
                _memoryFiles.value = workspaceManager.listFiles()
                refreshProjectMemoryBrief()
                _statusMessage.value = "Added to MEMORY.md"
            }.onFailure {
                _statusMessage.value = it.message ?: "Could not append to MEMORY.md."
            }
        }
    }

    fun dismissPendingMemoryFact(factId: String) {
        _pendingMemoryFacts.value = _pendingMemoryFacts.value.filterNot { it.id == factId }
    }

    fun dismissAllPendingMemoryFacts() {
        _pendingMemoryFacts.value = emptyList()
    }

    suspend fun readMemoryFile(relativePath: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readFile(relativePath) }.getOrDefault("")
    }

    fun saveMemoryFile(relativePath: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.writeFile(relativePath, content)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Saved $relativePath"
            }.onFailure { _statusMessage.value = it.message ?: "Save failed." }
        }
    }

    fun createNote(title: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val created = workspaceManager.createNote(title, content)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Created ${created.relativePath}"
            }.onFailure { _statusMessage.value = it.message ?: "Could not create note." }
        }
    }

    fun deleteMemoryFile(relativePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.deleteFile(relativePath)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Deleted $relativePath"
            }.onFailure { _statusMessage.value = it.message ?: "Could not delete file." }
        }
    }

    fun searchMemory(query: String) {
        keystrokeCoordinator.submitMemorySearch(query)
    }

    fun exportMemoryZip(uri: Uri) {
        if (_memoryZipExporting.value) return
        _memoryZipExporting.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    val count = app.contentResolver.openOutputStream(uri)?.use { workspaceManager.exportZip(it) }
                        ?: throw IllegalStateException("Could not open export destination.")
                    _statusMessage.value = "Exported $count memory file(s)."
                }.onFailure { _statusMessage.value = it.message ?: "Export failed." }
            } finally {
                _memoryZipExporting.value = false
            }
        }
    }

    fun importMemoryZip(uri: Uri) {
        if (_memoryZipImporting.value) return
        _memoryZipImporting.value = true
        viewModelScope.launch(ioDispatcher) {
            try {
                runCatching {
                    val result = app.contentResolver.openInputStream(uri)?.use { workspaceManager.importZipDetailed(it) }
                        ?: throw IllegalStateException("Could not open selected zip file.")
                    _memoryFiles.value = workspaceManager.listFiles()
                    syncSkillsList()
                    if (result.includesSoul) {
                        val soulContent = runCatching { workspaceManager.readFile("SOUL.md") }.getOrNull()
                        if (soulContent != null) {
                            val agyntPersona = personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                                ?: BuiltinPersonas.defaults().first()
                            runCatching { workspaceManager.writePersonaAndSyncAgent(agyntPersona, soulContent) }
                        }
                        app.syncPersonasToWorkspace()
                        refreshPersonasSync()
                        _backupSoulRestoreCount.value += 1
                    }
                    _statusMessage.value = "Imported ${result.fileCount} memory file(s)."
                }.onFailure { _statusMessage.value = it.message ?: "Import failed." }
            } finally {
                _memoryZipImporting.value = false
            }
        }
    }

    fun completePersonalization() {
        preferences.setPersonalizationCompleted(true)
        _backupSoulRestoreCount.value = 0
        _statusMessage.value = null
    }

    private var checkedReturningUserPersonalization = false

    fun applyPersonalization(
        assistantName: String,
        tone: AssistantTone,
        preserveRestoredSoul: Boolean = false,
    ) {
        viewModelScope.launch(ioDispatcher) {
            val saved = if (preserveRestoredSoul) {
                true
            } else {
                runCatching {
                    val soulMarkdown = AssistantWorkspaceManager.buildSoulMarkdown(assistantName, tone)
                    val cleanName = assistantName.trim().ifEmpty { "Agynt" }
                    val existingAgynt = personaStore.getPersonaById("builtin_agynt")
                        ?: personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                    if (existingAgynt != null) {
                        val updatedAgynt = existingAgynt.copy(displayName = cleanName)
                        personaStore.upsertPersona(updatedAgynt)
                        workspaceManager.writePersonaAndSyncAgent(updatedAgynt, soulMarkdown)
                        refreshPersonasSync()
                    } else {
                        workspaceManager.writeFile("SOUL.md", soulMarkdown)
                    }
                    _memoryFiles.value = workspaceManager.listFiles()
                }.onFailure {
                    _statusMessage.value = it.message ?: "Could not save SOUL.md."
                }.isSuccess
            }
            if (saved) {
                preferences.setPersonalizationCompleted(true)
                _backupSoulRestoreCount.value = 0
                _statusMessage.value = null
            }
        }
    }

    // ── Portable SKILL.md Manager ────────────────────────────────────────────

    fun refreshSkills() {
        viewModelScope.launch(ioDispatcher) {
            syncSkillsList()
        }
    }

    private fun syncSkillsList() {
        val list = runCatching { workspaceManager.listSkills() }.getOrDefault(emptyList())
        _skills.value = list
        val enabledBySlug = list.filter { it.enabled }.associateBy { it.slug }
        _stackedSkills.value = _stackedSkills.value.mapNotNull { enabledBySlug[it.slug] }
    }

    suspend fun readSkill(slug: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readSkill(slug) }.getOrDefault("")
    }

    fun createSkill(name: String, description: String, instructions: String = "") {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val created = workspaceManager.createSkill(name, description, instructions)
                syncSkillsList()
                _statusMessage.value = "Created skill /${created.slug}"
            }.onFailure { _statusMessage.value = it.message ?: "Could not create skill." }
        }
    }

    fun saveSkill(slug: String, markdown: String) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val saved = workspaceManager.saveSkill(slug, markdown)
                syncSkillsList()
                _statusMessage.value = "Saved skill /${saved.slug}"
            }.onFailure { _statusMessage.value = it.message ?: "Could not save skill." }
        }
    }

    fun setSkillEnabled(slug: String, enabled: Boolean) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.setSkillEnabled(slug, enabled)
                syncSkillsList()
            }.onFailure { _statusMessage.value = it.message ?: "Could not update skill." }
        }
    }

    fun deleteSkill(slug: String) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.deleteSkill(slug)
                syncSkillsList()
                _statusMessage.value = "Deleted skill /$slug"
            }.onFailure { _statusMessage.value = it.message ?: "Could not delete skill." }
        }
    }

    fun importSkillMarkdown(markdown: String) {
        viewModelScope.launch(ioDispatcher) {
            _skillImporting.value = true
            try {
                val imported = workspaceManager.importSkillMarkdown(markdown)
                syncSkillsList()
                _statusMessage.value = "Imported skill /${imported.slug}"
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Skill import failed."
            } finally {
                _skillImporting.value = false
            }
        }
    }

    fun importSkillFile(uri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            _skillImporting.value = true
            val tempFile = java.io.File.createTempFile("agynt_skill_saf_", ".tmp", app.cacheDir)
            try {
                val displayName = queryUriDisplayName(uri)
                val magic = ByteArray(4)
                var magicLen = 0
                var total = 0L
                app.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES) {
                                throw IOException("Selected file exceeds safety size limit (${AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES / (1024 * 1024)} MiB).")
                            }
                            if (magicLen < 4) {
                                val copyLen = minOf(4 - magicLen, n)
                                System.arraycopy(buf, 0, magic, magicLen, copyLen)
                                magicLen += copyLen
                            }
                            out.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("Could not open selected skill file.")

                val isZip = displayName?.endsWith(".zip", ignoreCase = true) == true ||
                    (magicLen == 4 && SkillGitHubImporter.isZipMagic(magic))
                if (isZip) {
                    val imported = workspaceManager.importSkillZipFile(tempFile)
                    syncSkillsList()
                    _statusMessage.value = if (imported.size == 1) {
                        "Imported skill /${imported.first().slug}"
                    } else {
                        "Imported ${imported.size} skills"
                    }
                } else {
                    if (total > AssistantWorkspaceManager.MAX_FILE_BYTES) {
                        throw IOException("SKILL.md exceeds 2 MiB size limit.")
                    }
                    val fallbackName = displayName?.removeSuffix(".md")?.removeSuffix(".markdown")
                    val imported = workspaceManager.importSkillMarkdown(
                        markdown = tempFile.readText(Charsets.UTF_8),
                        fallbackName = fallbackName,
                    )
                    syncSkillsList()
                    _statusMessage.value = "Imported skill /${imported.slug}"
                }
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Skill file import failed."
            } finally {
                tempFile.delete()
                _skillImporting.value = false
            }
        }
    }

    fun importSkillFromGitHub(url: String) {
        viewModelScope.launch(ioDispatcher) {
            _skillImporting.value = true
            var downloadedFile: java.io.File? = null
            try {
                val downloaded = skillGitHubImporter.downloadToTempFile(url)
                downloadedFile = downloaded.file
                if (downloaded.isZip) {
                    val imported = workspaceManager.importSkillZipFile(downloaded.file)
                    syncSkillsList()
                    _statusMessage.value = if (imported.size == 1) {
                        "Imported skill /${imported.first().slug} from GitHub"
                    } else {
                        "Imported ${imported.size} skills from GitHub"
                    }
                } else {
                    val imported = workspaceManager.importSkillMarkdown(
                        markdown = downloaded.file.readText(Charsets.UTF_8),
                        fallbackName = downloaded.suggestedName,
                    )
                    syncSkillsList()
                    _statusMessage.value = "Imported skill /${imported.slug} from GitHub"
                }
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "GitHub skill import failed."
            } finally {
                downloadedFile?.delete()
                _skillImporting.value = false
            }
        }
    }

    private fun queryUriDisplayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    // ── Encrypted Full-Workspace Backup, WebDAV Sync & Snapshots ────────────

    private fun sameWebDavOrigin(a: String, b: String): Boolean {
        val urlA = a.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
        val urlB = b.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
        return urlA.scheme.equals(urlB.scheme, ignoreCase = true) &&
            urlA.host.equals(urlB.host, ignoreCase = true) &&
            urlA.port == urlB.port
    }

    fun saveWebDavConfig(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                // Explicit disconnect / forget when serverUrl is blank
                if (serverUrl.isBlank()) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                    preferences.clearWebDavConfig()
                    if (backupPassphrase != null) {
                        if (backupPassphrase.isBlank()) {
                            sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                        } else {
                            sshKeyVault.storeKey(
                                keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                                privateKeyPem = backupPassphrase,
                            )
                        }
                    }
                    BackupSyncScheduler.syncSchedule(app, preferences)
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.UNCONFIGURED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                    refreshBackupState()
                    _backupUiState.update {
                        it.copy(
                            configSaveSequence = it.configSaveSequence + 1L,
                            configSaveError = null,
                        )
                    }
                    _statusMessage.value = "Disconnected WebDAV and forgot saved credentials."
                    return@runCatching
                }

                val cleanUrl = WebDavClient.normalizeBaseUrl(serverUrl)
                val existingPassphrase = loadSavedBackupPassphrase()
                val forgetPassphrase = backupPassphrase != null && backupPassphrase.isBlank()
                val effectivePassphrase = when {
                    backupPassphrase == null -> existingPassphrase
                    backupPassphrase.isBlank() -> null
                    else -> backupPassphrase
                }
                if (autoSyncEnabled && effectivePassphrase.isNullOrBlank()) {
                    throw IllegalArgumentException("Enter a backup passphrase to enable scheduled sync.")
                }

                val sameOrigin = sameWebDavOrigin(cleanUrl, preferences.webdavServerUrl.value)
                val existingCreds = if (sameOrigin) loadWebDavCredentials() else null
                val forgetPassword = password != null && password.isBlank()
                val effectivePassword = when {
                    password == null -> existingCreds?.password.orEmpty()
                    password.isBlank() -> ""
                    else -> password
                }
                val effectiveAutoSync = if (forgetPassword || forgetPassphrase || effectivePassword.isBlank()) {
                    false
                } else {
                    autoSyncEnabled
                }

                preferences.setWebDavConfig(
                    serverUrl = cleanUrl,
                    remotePath = remotePath,
                    autoSyncEnabled = effectiveAutoSync,
                    syncIntervalHours = syncIntervalHours,
                )

                if (forgetPassword) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                } else if (username.isNotBlank() && effectivePassword.isNotBlank()) {
                    val encoded = backupJson.encodeToString(
                        WebDavCredentials(username = username.trim(), password = effectivePassword),
                    )
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.WEBDAV_VAULT_KEY_REF,
                        privateKeyPem = encoded,
                    )
                } else if (!sameOrigin) {
                    sshKeyVault.deleteKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)
                }

                if (forgetPassphrase) {
                    sshKeyVault.deleteKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)
                } else if (!backupPassphrase.isNullOrBlank()) {
                    sshKeyVault.storeKey(
                        keyRef = AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF,
                        privateKeyPem = backupPassphrase,
                    )
                }

                BackupSyncScheduler.syncSchedule(app, preferences)
                if (!sameOrigin || forgetPassword || password != null) {
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.CONFIGURED_UNTESTED,
                            webdavConnectionMessage = null,
                            webdavLastVerifiedAtMs = 0L,
                        )
                    }
                }
                refreshBackupState()
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = null,
                    )
                }
                _statusMessage.value = when {
                    forgetPassphrase -> "Forgot saved backup passphrase."
                    forgetPassword -> "Forgot saved WebDAV password."
                    else -> "WebDAV backup settings saved."
                }
            }.onFailure { err ->
                val msg = err.message ?: "Could not save WebDAV settings."
                _backupUiState.update {
                    it.copy(
                        configSaveSequence = it.configSaveSequence + 1L,
                        configSaveError = msg,
                    )
                }
                _statusMessage.value = msg
            }
        }
    }

    fun testWebDavConnection(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
    ) {
        viewModelScope.launch(ioDispatcher) {
            _backupUiState.update {
                it.copy(
                    busy = true,
                    busyLabel = "Testing WebDAV...",
                    webdavConnectionStatus = WebDavConnectionStatus.CHECKING,
                    webdavConnectionMessage = null,
                )
            }
            try {
                val sameOrigin = sameWebDavOrigin(serverUrl, preferences.webdavServerUrl.value)
                val effectivePassword = password?.takeIf { it.isNotBlank() }
                    ?: (if (sameOrigin) loadWebDavCredentials()?.password else null)
                    ?: throw IllegalStateException("Enter your WebDAV password to test connection.")
                val res = webDavClient.testConnection(
                    serverUrl = serverUrl,
                    remotePath = remotePath,
                    username = username,
                    password = effectivePassword,
                )
                res.onSuccess {
                    val now = System.currentTimeMillis()
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.VERIFIED,
                            webdavConnectionMessage = "WebDAV connection succeeded.",
                            webdavLastVerifiedAtMs = now,
                        )
                    }
                    _statusMessage.value = "WebDAV connection succeeded."
                }.onFailure { err ->
                    val msg = err.message ?: "WebDAV connection failed."
                    _backupUiState.update {
                        it.copy(
                            webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                            webdavConnectionMessage = msg,
                        )
                    }
                    _statusMessage.value = msg
                }
            } catch (t: Throwable) {
                val msg = t.message ?: "WebDAV connection failed."
                _backupUiState.update {
                    it.copy(
                        webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                        webdavConnectionMessage = msg,
                    )
                }
                _statusMessage.value = msg
            } finally {
                _backupUiState.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    fun backupNowToWebDav(passphraseOverride: String? = null) {
        if (_backupUiState.value.busy) return
        viewModelScope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(busy = true, busyLabel = "Encrypting & uploading...")
            try {
                val serverUrl = preferences.webdavServerUrl.value
                val remotePath = preferences.webdavRemotePath.value
                val creds = loadWebDavCredentials()
                    ?: throw IllegalStateException("Configure WebDAV server credentials first.")
                val passphrase = passphraseOverride?.takeIf { it.isNotBlank() }
                    ?: loadSavedBackupPassphrase()
                    ?: throw IllegalStateException("Enter a backup passphrase.")

                val (encrypted, stats) = backupManager.createEncryptedBackupBytes(passphrase)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val nonce = UUID.randomUUID().toString().replace("-", "").take(6)
                val fileName = "agynt-backup-$stamp-$nonce${WebDavClient.BACKUP_EXTENSION}"
                webDavClient.uploadBackup(
                    serverUrl = serverUrl,
                    remotePath = remotePath,
                    fileName = fileName,
                    data = encrypted,
                    username = creds.username,
                    password = creds.password,
                )
                preferences.markBackupSynced(System.currentTimeMillis())
                refreshBackupState()
                _statusMessage.value = "Encrypted backup uploaded ($fileName · ${stats.conversationCount} chats, ${stats.memoryFileCount} memory files)."
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "WebDAV backup failed."
            } finally {
                _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
            }
        }
    }

    fun refreshRemoteBackups() {
        viewModelScope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(
                remoteBackupsLoading = true,
                remoteBackupsError = null,
            )
            runCatching {
                val serverUrl = preferences.webdavServerUrl.value
                val remotePath = preferences.webdavRemotePath.value
                val creds = loadWebDavCredentials()
                    ?: throw IllegalStateException("WebDAV credentials not configured.")
                webDavClient.listBackups(
                    serverUrl = serverUrl,
                    remotePath = remotePath,
                    username = creds.username,
                    password = creds.password,
                )
            }.onSuccess { list ->
                _backupUiState.value = _backupUiState.value.copy(
                    remoteBackups = list,
                    remoteBackupsLoading = false,
                    remoteBackupsError = null,
                )
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    remoteBackupsLoading = false,
                    remoteBackupsError = err.message ?: "Could not list WebDAV backups.",
                )
            }
        }
    }

    fun restoreFromWebDav(
        entry: RemoteBackupEntry,
        passphrase: String,
        mode: RestoreMode,
    ) {
        if (_backupUiState.value.busy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                busy = true,
                busyLabel = "Checking ${entry.name}...",
                pendingSecurityReview = null,
                lastSkippedSecurityNotice = null,
            )
            try {
                val (bytes, effectivePass, diff) = withContext(ioDispatcher) {
                    val serverUrl = preferences.webdavServerUrl.value
                    val remotePath = preferences.webdavRemotePath.value
                    val creds = loadWebDavCredentials()
                        ?: throw IllegalStateException("WebDAV credentials not configured.")
                    val pass = passphrase.ifBlank { loadSavedBackupPassphrase().orEmpty() }
                    val downloaded = webDavClient.downloadBackup(
                        serverUrl = serverUrl,
                        remotePath = remotePath,
                        fileName = entry.name,
                        username = creds.username,
                        password = creds.password,
                    )
                    val inspected = backupManager.inspectBackupSecurityDiff(downloaded, pass)
                    Triple(downloaded, pass, inspected)
                }
                handleInspectedRestore(
                    bytes = bytes,
                    passphrase = effectivePass,
                    mode = mode,
                    sourceLabel = entry.name,
                    diff = diff,
                )
            } catch (e: WrongPassphraseException) {
                val msg = e.message ?: "Incorrect backup passphrase."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                _statusMessage.value = msg
            } catch (t: Throwable) {
                val msg = t.message ?: "Restore failed."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                _statusMessage.value = msg
            }
        }
    }

    fun exportEncryptedBackup(uri: Uri, passphrase: String) {
        if (_backupUiState.value.busy) return
        viewModelScope.launch(ioDispatcher) {
            _backupUiState.value = _backupUiState.value.copy(busy = true, busyLabel = "Encrypting archive...")
            try {
                val stats = app.contentResolver.openOutputStream(uri)?.use { out ->
                    backupManager.exportEncryptedBackup(out, passphrase)
                } ?: throw IllegalStateException("Could not open export destination.")
                _statusMessage.value = "Exported encrypted backup (${stats.conversationCount} chats, ${stats.memoryFileCount} memory files)."
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Encrypted export failed."
            } finally {
                _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
            }
        }
    }

    fun restoreFromLocalUri(
        uri: Uri,
        passphrase: String?,
        mode: RestoreMode,
    ) {
        if (_backupUiState.value.busy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                busy = true,
                busyLabel = "Checking backup...",
                pendingSecurityReview = null,
                lastSkippedSecurityNotice = null,
            )
            try {
                val sourceName = queryUriDisplayName(uri) ?: "selected backup"
                val (bytes, diff) = withContext(ioDispatcher) {
                    val raw = app.contentResolver.openInputStream(uri)?.use { input ->
                        backupManager.readBoundedBackupBytes(input)
                    } ?: throw IllegalStateException("Could not open selected backup file.")
                    val inspected = backupManager.inspectBackupSecurityDiff(raw, passphrase)
                    raw to inspected
                }
                handleInspectedRestore(
                    bytes = bytes,
                    passphrase = passphrase,
                    mode = mode,
                    sourceLabel = sourceName,
                    diff = diff,
                )
            } catch (e: WrongPassphraseException) {
                val msg = e.message ?: "Incorrect backup passphrase."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                _statusMessage.value = msg
            } catch (t: Throwable) {
                val msg = t.message ?: "Restore failed."
                _backupUiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        restoreSequence = it.restoreSequence + 1L,
                        restoreError = msg,
                    )
                }
                _statusMessage.value = msg
            }
        }
    }

    internal suspend fun handleInspectedRestore(
        bytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
        sourceLabel: String,
        diff: BackupSecurityDiff,
    ) {
        if (diff.hasWidening) {
            _backupUiState.value = _backupUiState.value.copy(
                busy = false,
                busyLabel = null,
                pendingSecurityReview = RestoreSecurityReview(
                    sourceLabel = sourceLabel,
                    mode = mode,
                    addedAllowRules = diff.addedAllowRules,
                    addedToolGroups = diff.addedToolGroups,
                    addedMcpServers = diff.addedMcpServers,
                    onConfirmKeepLocal = {
                        _backupUiState.value = _backupUiState.value.copy(pendingSecurityReview = null)
                        viewModelScope.launch {
                            runWorkspaceRestoreLocked("Restoring $sourceLabel...") {
                                backupManager.restoreFromBytesWithReport(
                                    rawBytes = bytes,
                                    passphrase = passphrase,
                                    mode = mode,
                                    applySecurityWidening = false,
                                )
                            }
                        }
                    },
                    onConfirmApplySecurity = {
                        _backupUiState.value = _backupUiState.value.copy(pendingSecurityReview = null)
                        viewModelScope.launch {
                            runWorkspaceRestoreLocked("Restoring $sourceLabel...") {
                                backupManager.restoreFromBytesWithReport(
                                    rawBytes = bytes,
                                    passphrase = passphrase,
                                    mode = mode,
                                    applySecurityWidening = true,
                                )
                            }
                        }
                    },
                    onCancel = {
                        _backupUiState.value = _backupUiState.value.copy(pendingSecurityReview = null)
                        _statusMessage.value = "Backup restore cancelled."
                    },
                ),
            )
            return
        }
        runWorkspaceRestoreLocked("Restoring $sourceLabel...") {
            backupManager.restoreFromBytesWithReport(
                rawBytes = bytes,
                passphrase = passphrase,
                mode = mode,
                applySecurityWidening = false,
            )
        }
    }

    fun rollbackToSnapshot(snapshotId: String) {
        if (_backupUiState.value.busy) return
        viewModelScope.launch {
            runWorkspaceRestoreLocked("Rolling back snapshot...") {
                RestoreWithSecurityReport(
                    result = backupManager.rollbackToSnapshot(snapshotId),
                    securityDiff = BackupSecurityDiff(),
                )
            }
        }
    }

    fun dismissRestoredSshNotice() {
        _backupUiState.value = _backupUiState.value.copy(hostsNeedingSshKeys = emptyList())
    }

    private suspend fun runWorkspaceRestoreLocked(
        busyLabel: String,
        action: () -> RestoreWithSecurityReport,
    ) {
        isRestoringWorkspace = true
        _backupUiState.value = _backupUiState.value.copy(
            busy = true,
            busyLabel = busyLabel,
            pendingSecurityReview = null,
        )
        try {
            // Pause active sessions and flush/cancel queued DB writers before modifying live DB and workspace files.
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            persistenceScheduler.cancelAllAndJoin()
            detachAllRemoteSessions()
            localController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            _activeConversationId.value = null
            _activeAttachments.value = emptyList()
            _composerNotice.value = null
            _stackedSkills.value = emptyList()
            _activeDraft.value = ""
            _runtimeAwake.value = false

            val report = withContext(ioDispatcher) {
                val restoreReport = action()
                conversationStore.clearCaches()
                restoreReport
            }
            val result = report.result
            val securityDiff = report.securityDiff

            // Reload all stores, sync personas/MCP/skills, prune orphaned staging files, and reschedule alarms.
            withContext(ioDispatcher) {
                if (result.restoredSoul) {
                    if (result.isLegacyMemoryZip) {
                        val soulContent = runCatching { workspaceManager.readFile("SOUL.md") }.getOrNull()
                        if (soulContent != null) {
                            val agyntPersona = personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                                ?: BuiltinPersonas.defaults().first()
                            runCatching { workspaceManager.writePersonaAndSyncAgent(agyntPersona, soulContent) }
                        }
                    }
                    _backupSoulRestoreCount.value += 1
                }
                app.syncPersonasToWorkspace()
                app.syncMcpConfig()
                refreshAllData()
                refreshPersonasSync()
                syncSkillsList()
                refreshMcpServers()
                attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
                ReminderScheduler.rescheduleAllPending(app, reminderStore)
                RoutineScheduler.rescheduleAllEnabled(app, routineStore)
                BackupSyncScheduler.syncSchedule(app, preferences)
                ntfySubscriber.syncWithPreferences()
                refreshBackupState()
            }

            val skippedNotice = if (securityDiff.hasSkippedWidening) {
                buildString {
                    append("Kept local security settings (skipped ")
                    val parts = mutableListOf<String>()
                    if (securityDiff.skippedAllowRules.isNotEmpty()) {
                        parts.add("${securityDiff.skippedAllowRules.size} auto-allow rule(s)")
                    }
                    if (securityDiff.skippedToolGroups.isNotEmpty()) {
                        parts.add("${securityDiff.skippedToolGroups.size} tool group(s)")
                    }
                    if (securityDiff.skippedMcpServers.isNotEmpty()) {
                        parts.add("${securityDiff.skippedMcpServers.size} external MCP server(s)")
                    }
                    append(parts.joinToString(", "))
                    append(").")
                }
            } else {
                null
            }

            _backupUiState.update {
                it.copy(
                    hostsNeedingSshKeys = result.hostsNeedingSshKeys,
                    lastSkippedSecurityNotice = skippedNotice,
                    restoreSequence = it.restoreSequence + 1L,
                    restoreError = null,
                )
            }
            val mcpNote = if (result.mcpServersNeedingCredentials.isNotEmpty()) {
                " Re-enter secrets for MCP server(s): ${result.mcpServersNeedingCredentials.joinToString(", ")}."
            } else {
                ""
            }
            val securityNote = skippedNotice?.let { " $it" }.orEmpty()
            _statusMessage.value = when {
                result.isLegacyMemoryZip ->
                    "Imported ${result.restoredMemoryFiles} memory file(s) from legacy archive (pre-restore snapshot saved)."
                result.snapshotCreated == null ->
                    "Rolled back workspace to pre-restore snapshot.$mcpNote"
                else -> {
                    val modeLabel = if (result.mode == RestoreMode.MERGE) "Merged" else "Restored"
                    val chatCount = result.stats?.conversationCount ?: _conversations.value.size
                    "$modeLabel workspace ($chatCount chats, ${result.restoredMemoryFiles} memory files).$securityNote$mcpNote"
                }
            }
        } catch (e: WrongPassphraseException) {
            val msg = e.message ?: "Incorrect backup passphrase."
            _backupUiState.update { it.copy(restoreSequence = it.restoreSequence + 1L, restoreError = msg) }
            _statusMessage.value = msg
        } catch (t: Throwable) {
            val msg = t.message ?: "Restore failed."
            _backupUiState.update { it.copy(restoreSequence = it.restoreSequence + 1L, restoreError = msg) }
            _statusMessage.value = msg
        } finally {
            isRestoringWorkspace = false
            _backupUiState.value = _backupUiState.value.copy(busy = false, busyLabel = null)
        }
    }

    private fun refreshBackupState() {
        val summary = runCatching { backupManager.computeSummary() }.getOrDefault(_backupUiState.value.summary)
        val snapshots = runCatching { backupManager.listSnapshots() }.getOrDefault(emptyList())
        val creds = loadWebDavCredentials()
        val hasPassphrase = !loadSavedBackupPassphrase().isNullOrBlank()
        val url = preferences.webdavServerUrl.value
        val username = creds?.username.orEmpty()
        val hasPassword = !creds?.password.isNullOrBlank()
        val configured = url.isNotBlank() && username.isNotBlank() && hasPassword
        val prevStatus = _backupUiState.value.webdavConnectionStatus
        val nextStatus = when {
            !configured -> WebDavConnectionStatus.UNCONFIGURED
            prevStatus == WebDavConnectionStatus.VERIFIED ||
                prevStatus == WebDavConnectionStatus.FAILED ||
                prevStatus == WebDavConnectionStatus.CHECKING -> prevStatus
            else -> WebDavConnectionStatus.CONFIGURED_UNTESTED
        }
        _backupUiState.value = _backupUiState.value.copy(
            summary = summary,
            webdavServerUrl = url,
            webdavRemotePath = preferences.webdavRemotePath.value,
            webdavUsername = username,
            hasWebdavPassword = hasPassword,
            hasSavedPassphrase = hasPassphrase,
            webdavAutoSyncEnabled = preferences.webdavAutoSyncEnabled.value,
            webdavSyncIntervalHours = preferences.webdavSyncIntervalHours.value,
            lastSyncedAtMs = preferences.lastBackupSyncedAtMs.value,
            snapshots = snapshots,
            webdavConnectionStatus = nextStatus,
        )
    }

    private fun loadWebDavCredentials(): WebDavCredentials? = runCatching {
        val raw = sshKeyVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem ?: return null
        backupJson.decodeFromString<WebDavCredentials>(raw)
    }.getOrNull()

    private fun loadSavedBackupPassphrase(): String? = runCatching {
        sshKeyVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun setThemePreset(preset: AgyntThemePreset) = preferences.setThemePreset(preset)

    fun setKeepaliveEnabled(enabled: Boolean) {
        preferences.setKeepaliveEnabled(enabled)
        if (!enabled) AgyntSessionService.stop(app)
    }

    fun setIdleTimeoutMinutes(minutes: Int) {
        preferences.setIdleTimeoutMinutes(minutes)
        if (minutes == 0) idleReaper.cancel()
        else if (!foregroundTracker.isInForeground.value && localController.state.value.transportState is TransportState.Connected) {
            idleReaper.markIdle()
        }
    }

    fun sleepRuntimeNow() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            localController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            _runtimeAwake.value = false
            _mcpConfigDirty.value = false
            _statusMessage.value = "Local runtime put to sleep."
        }
    }

    fun reloadRuntimeForMcp() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            localController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            _runtimeAwake.value = false
            _mcpConfigDirty.value = false
            _statusMessage.value = "Runtime reloaded. Next turn will apply updated MCP servers."
        }
    }

    suspend fun loadMcpServerSecret(serverId: String): StoredMcpSecret = withContext(ioDispatcher) {
        val record = mcpServerStore.getServer(serverId) ?: return@withContext StoredMcpSecret()
        val keyRef = record.vaultKeyRef ?: return@withContext StoredMcpSecret()
        runCatching { mcpSecretVault.loadSecret(keyRef) }.getOrNull() ?: StoredMcpSecret()
    }

    fun saveMcpServer(draft: McpServerDraft) {
        val cleanName = draft.name.trim()
        if (cleanName.isEmpty()) {
            _statusMessage.value = "Server name is required."
            return
        }
        if (McpConfigRegistrar.isReservedServerName(cleanName)) {
            _statusMessage.value = "'${McpConfigRegistrar.SERVER_NAME}' is reserved for built-in Phone Tools."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val existing = draft.serverId?.let { mcpServerStore.getServer(it) }
                val conflicting = mcpServerStore.getServerByName(cleanName)
                if (conflicting != null && conflicting.serverId != existing?.serverId) {
                    _statusMessage.value = "An MCP server named '$cleanName' already exists."
                    return@runCatching
                }

                val now = ConversationStore.nowIso()
                val serverId = existing?.serverId ?: "mcp_${UUID.randomUUID().toString().take(8)}"
                val vaultKeyRef = existing?.vaultKeyRef ?: "mcp_vault_$serverId"

                val cleanedHeaders = draft.headers
                    .mapKeys { it.key.trim() }
                    .filterKeys { it.isNotEmpty() }
                val cleanedEnv = draft.env
                    .mapKeys { it.key.trim() }
                    .filterKeys { it.isNotEmpty() }
                val cleanBearer = draft.bearerToken.trim().ifEmpty { null }

                val secret = StoredMcpSecret(
                    bearerToken = if (draft.transport == McpTransport.STDIO) null else cleanBearer,
                    headers = if (draft.transport == McpTransport.STDIO) emptyMap() else cleanedHeaders,
                    env = if (draft.transport == McpTransport.STDIO) cleanedEnv else emptyMap(),
                )
                val storedVaultRef = if (secret.isEmpty()) {
                    mcpSecretVault.deleteSecret(vaultKeyRef)
                    null
                } else {
                    mcpSecretVault.storeSecret(vaultKeyRef, secret)
                    vaultKeyRef
                }

                val testResult = draft.lastTestResult
                val record = McpServerRecord(
                    serverId = serverId,
                    name = cleanName,
                    transport = draft.transport,
                    endpointUrl = if (draft.transport == McpTransport.STDIO) null else draft.endpointUrl.trim(),
                    command = if (draft.transport == McpTransport.STDIO) draft.command.trim() else null,
                    args = if (draft.transport == McpTransport.STDIO) draft.args else emptyList(),
                    headerKeys = if (draft.transport == McpTransport.STDIO) emptyList() else cleanedHeaders.keys.toList(),
                    envKeys = if (draft.transport == McpTransport.STDIO) cleanedEnv.keys.toList() else emptyList(),
                    vaultKeyRef = storedVaultRef,
                    enabled = draft.enabled,
                    lastTestStatus = when {
                        testResult != null -> if (testResult.success) McpServerRecord.TEST_STATUS_OK else McpServerRecord.TEST_STATUS_ERROR
                        else -> existing?.lastTestStatus
                    },
                    lastTestMessage = testResult?.message ?: existing?.lastTestMessage,
                    toolCount = if (testResult != null) testResult.toolCount else existing?.toolCount,
                    lastTestedAt = if (testResult != null) now else existing?.lastTestedAt,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )

                val removedNames = if (existing != null && !existing.name.equals(cleanName, ignoreCase = true)) {
                    setOf(existing.name)
                } else {
                    emptySet()
                }
                mcpServerStore.upsertServer(record)
                app.syncMcpConfig(removedNames = removedNames)
                refreshMcpServers()
                if (_runtimeAwake.value) {
                    _mcpConfigDirty.value = true
                }
                _statusMessage.value = if (existing == null) "Added MCP server '$cleanName'." else "Updated MCP server '$cleanName'."
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Could not save MCP server."
            }
        }
    }

    fun toggleMcpServerEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            mcpServerStore.setEnabled(serverId, enabled)
            app.syncMcpConfig()
            refreshMcpServers()
            if (_runtimeAwake.value) {
                _mcpConfigDirty.value = true
            }
            _statusMessage.value = if (enabled) {
                "Enabled '${existing.name}'."
            } else {
                "Disabled '${existing.name}'."
            }
        }
    }

    fun deleteMcpServer(serverId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            existing.vaultKeyRef?.let { mcpSecretVault.deleteSecret(it) }
            mcpServerStore.deleteServer(serverId)
            app.syncMcpConfig(removedNames = setOf(existing.name))
            refreshMcpServers()
            if (_runtimeAwake.value) {
                _mcpConfigDirty.value = true
            }
            _statusMessage.value = "Removed MCP server '${existing.name}'."
        }
    }

    fun testMcpServerConnection(draft: McpServerDraft) {
        viewModelScope.launch(Dispatchers.IO) {
            _mcpTestInProgress.value = true
            _mcpTestResult.value = null
            val config = ManagedMcpServerConfig(
                name = draft.name.trim().ifEmpty { "test" },
                transport = draft.transport,
                enabled = true,
                endpointUrl = draft.endpointUrl.trim().ifEmpty { null },
                command = draft.command.trim().ifEmpty { null },
                args = draft.args,
                bearerToken = draft.bearerToken.trim().ifEmpty { null },
                headers = draft.headers,
                env = draft.env,
            )
            val result = mcpConnectionTester.test(config)
            _mcpTestResult.value = result
            _mcpTestInProgress.value = false

            val existingId = draft.serverId
            if (existingId != null && mcpServerStore.getServer(existingId) != null) {
                mcpServerStore.updateTestResult(
                    serverId = existingId,
                    status = if (result.success) McpServerRecord.TEST_STATUS_OK else McpServerRecord.TEST_STATUS_ERROR,
                    message = result.message,
                    toolCount = result.toolCount,
                )
                refreshMcpServers()
            }
        }
    }

    fun clearMcpTestResult() {
        _mcpTestResult.value = null
    }

    fun importMcpServers(parsedServers: List<ParsedMcpServer>) {
        if (parsedServers.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var importedCount = 0
            val now = ConversationStore.nowIso()
            for (parsed in parsedServers) {
                val cleanName = parsed.name.trim()
                if (cleanName.isEmpty() || McpConfigRegistrar.isReservedServerName(cleanName)) continue
                val existing = mcpServerStore.getServerByName(cleanName)
                val serverId = existing?.serverId ?: "mcp_${UUID.randomUUID().toString().take(8)}"
                val vaultKeyRef = existing?.vaultKeyRef ?: "mcp_vault_$serverId"

                val secret = StoredMcpSecret(
                    bearerToken = if (parsed.transport == McpTransport.STDIO) null else parsed.bearerToken,
                    headers = if (parsed.transport == McpTransport.STDIO) emptyMap() else parsed.headers,
                    env = if (parsed.transport == McpTransport.STDIO) parsed.env else emptyMap(),
                )
                val storedVaultRef = if (secret.isEmpty()) {
                    mcpSecretVault.deleteSecret(vaultKeyRef)
                    null
                } else {
                    mcpSecretVault.storeSecret(vaultKeyRef, secret)
                    vaultKeyRef
                }

                val record = McpServerRecord(
                    serverId = serverId,
                    name = cleanName,
                    transport = parsed.transport,
                    endpointUrl = parsed.endpointUrl,
                    command = parsed.command,
                    args = parsed.args,
                    headerKeys = parsed.headers.keys.toList(),
                    envKeys = parsed.env.keys.toList(),
                    vaultKeyRef = storedVaultRef,
                    enabled = existing?.enabled ?: true,
                    lastTestStatus = existing?.lastTestStatus,
                    lastTestMessage = existing?.lastTestMessage,
                    toolCount = existing?.toolCount,
                    lastTestedAt = existing?.lastTestedAt,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )
                mcpServerStore.upsertServer(record)
                importedCount++
            }
            app.syncMcpConfig()
            refreshMcpServers()
            if (importedCount > 0 && _runtimeAwake.value) {
                _mcpConfigDirty.value = true
            }
            _statusMessage.value = "Imported $importedCount MCP server(s) with Keystore-encrypted credentials."
        }
    }

    fun refreshStorageUsageIfNeeded(force: Boolean = false) {
        if (!force && storageRefreshJob?.isActive == true) return
        if (force) {
            storageRefreshJob?.cancel()
        }
        storageRefreshJob = viewModelScope.launch(ioDispatcher) {
            runtimeManager.refreshStorageUsage(force = force)
        }
    }

    fun updateAgyCli() {
        if (_updatingAgyCli.value) return
        _updatingAgyCli.value = true
        viewModelScope.launch {
            try {
                _statusMessage.value = "Updating Antigravity CLI..."
                localController.disconnectPreservingView()
                val res = runtimeManager.updateAgyCli()
                refreshStorageUsageIfNeeded(force = true)
                _statusMessage.value = if (res.exitCode == 0) "Antigravity CLI updated." else "Update exited ${res.exitCode}."
            } finally {
                _updatingAgyCli.value = false
            }
        }
    }

    fun pruneOldBackups() {
        if (_pruningBackups.value) return
        _pruningBackups.value = true
        viewModelScope.launch {
            try {
                val removed = runtimeManager.pruneOldBackups()
                refreshStorageUsageIfNeeded(force = true)
                _statusMessage.value = "Pruned $removed old backup file(s)."
            } finally {
                _pruningBackups.value = false
            }
        }
    }

    fun runSystemDoctor() {
        if (_doctorRunning.value) return
        doctorJob?.cancel()
        doctorJob = viewModelScope.launch {
            _doctorRunning.value = true
            try {
                app.mcpInitJob.join()
                _doctorReport.value = systemDoctor.runChecks()
            } finally {
                _doctorRunning.value = false
            }
        }
    }

    fun buildRedactedDiagnosticsBundle(): String {
        val bState = bootstrapState.value
        val sState = sessionState.value
        val agyVer = (bState as? BootstrapState.Ready)?.agyVersion ?: _doctorReport.value?.agyVersion
        val stateSummary = when (bState) {
            is BootstrapState.Ready -> "Ready (agy ${bState.agyVersion})"
            is BootstrapState.Failed -> "Failed at ${bState.step}: ${bState.message}"
            is BootstrapState.AwaitingConsent -> if (bState.isPartialInstall) "AwaitingConsent (partial)" else "AwaitingConsent (fresh)"
            else -> bState::class.java.simpleName
        }
        return SystemDoctor.buildRedactedBundle(
            report = _doctorReport.value,
            bootstrapStateSummary = stateSummary,
            agyVersion = agyVer,
            acpServerVersion = sState.agyServerVersion,
            stderrTail = sState.stderrTail,
            bootstrapLogs = bootstrapLogs.value,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            deviceSummary = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}, ABIs: ${Build.SUPPORTED_ABIS.joinToString()})",
        )
    }

    fun compactConversations() {
        if (_compactingConversations.value) return
        _compactingConversations.value = true
        viewModelScope.launch {
            try {
                val res = runCatching { runtimeManager.compactConversations() }
                res.onSuccess {
                    refreshStorageUsageIfNeeded(force = true)
                    _statusMessage.value = if (it.exitCode == 0) "Conversations compacted." else "Compaction exited ${it.exitCode}."
                }.onFailure { err ->
                    _statusMessage.value = "Compaction failed: ${err.message ?: "unknown error"}"
                }
            } finally {
                _compactingConversations.value = false
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            detachAllRemoteSessions()
            AgyntSessionService.stop(app)
            localController.closeSession()
            _activeConversationId.value = null
            authFlow.cancel()
            runtimeManager.signOut()
        }
    }

    fun clearStatusMessage() { _statusMessage.value = null }

    val hasPromptedNotifications: Boolean
        get() = preferences.hasPromptedNotifications

    fun markNotificationsPrompted() = preferences.markNotificationsPrompted()

    private suspend fun resolveDraftAuth(
        draft: HostDraftRequest,
        existingHost: RemoteHostRecord? = null,
    ): SshAuthConfig? = withContext(Dispatchers.IO) {
        val matchingHost = existingHost?.takeIf { it.authType == draft.authType }
        when (draft.authType) {
            RemoteHostRecord.AUTH_TAILSCALE_SSH -> SshAuthConfig.TailscaleSsh
            RemoteHostRecord.AUTH_ED25519_GENERATED ->
                draft.generatedKeypair?.let { SshAuthConfig.KeyAuth(it.privateKeyPem) }
                    ?: matchingHost?.let { loadAuthForHost(it) }
            RemoteHostRecord.AUTH_IMPORTED_KEY ->
                draft.importedPrivateKeyPem?.let { SshAuthConfig.KeyAuth(it, draft.importedPassphrase) }
                    ?: matchingHost?.let { loadAuthForHost(it) }
            else -> null
        }
    }

    private suspend fun loadAuthForHost(host: RemoteHostRecord): SshAuthConfig? = withContext(ioDispatcher) {
        if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) return@withContext SshAuthConfig.TailscaleSsh
        val ref = host.vaultKeyRef ?: return@withContext null
        val cred = sshKeyVault.loadKey(ref) ?: return@withContext null
        SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
    }

    private fun sendCloudPrompt(conversationId: String, prompt: String) {
        val projectName = _activeWorkspacePath.value?.takeUnless { it == "default" || it.isBlank() }
        viewModelScope.launch {
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(conversationId) }
            val existingItems = _sessionState.value.items
            val isFirstTurn = record?.acpSessionId.isNullOrBlank() &&
                existingItems.none { it is TimelineItem.UserMessage }
            val needsSeed = record?.acpSessionId.isNullOrBlank() && existingItems.isNotEmpty()
            val memoryEnabled = _projectMemoryEnabled.value
            val compiledBrief = if (isFirstTurn && memoryEnabled) {
                withContext(Dispatchers.IO) {
                    runCatching { workspaceManager.compileMemoryBrief(_projectMemorySelectedFiles.value) }.getOrNull()
                }
            } else {
                null
            }
            val baseWirePrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = prompt,
                brief = compiledBrief,
                isFirstTurn = isFirstTurn,
                sharingEnabled = memoryEnabled,
            )
            val wirePrompt = if (needsSeed) {
                MessageActionsHelper.buildSeededPrompt(existingItems, baseWirePrompt)
            } else {
                baseWirePrompt
            }
            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            try {
                val ctrl = ensureCloudController(conversationId, projectName, agyVer, record?.acpSessionId)
                val targetSid = record?.acpSessionId ?: ctrl.state.value.sessionId
                val currentSid = ctrl.state.value.sessionId
                val sid = if (
                    ctrl.state.value.transportState is TransportState.Connected &&
                    !currentSid.isNullOrBlank() &&
                    (targetSid == null || targetSid == currentSid)
                ) {
                    currentSid
                } else {
                    ctrl.attachOrResume(targetSid, projectName ?: "default")
                }
                withContext(Dispatchers.IO) {
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid) {
                            conversationStore.upsertConversation(existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()))
                        }
                    }
                }
                try {
                    ctrl.sendPrompt(prompt, wirePrompt) {
                        clearDraftAfterDispatch(conversationId, prompt)
                    }
                } finally {
                    val updatedSid = ctrl.state.value.sessionId
                    if (!updatedSid.isNullOrBlank() && updatedSid != sid) {
                        withContext(Dispatchers.IO + NonCancellable) {
                            conversationStore.getConversation(conversationId)?.let { existing ->
                                if (existing.acpSessionId != updatedSid) {
                                    conversationStore.upsertConversation(
                                        existing.copy(acpSessionId = updatedSid, updatedAt = ConversationStore.nowIso()),
                                    )
                                }
                            }
                        }
                    }
                }
                if (preferences.autoDistillProjectSessions.value && _activeConversationId.value == conversationId) {
                    distillActiveSessionToDailyLog(silent = true)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                preserveDraftOnFailure(conversationId, prompt)
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    throwable = t,
                    mode = ConversationRecord.MODE_PROJECT_CLOUD,
                    hasDraft = true,
                )
                if (voiceEngine.state.value.isActive) {
                    wasStreamingForVoice = false
                    voiceEngine.resumeListening()
                }
            }
        }
    }

    internal fun ensureCloudController(
        conversationId: String,
        projectName: String?,
        agyVersion: String,
        cachedSid: String?,
        projectId: String? = null,
        targetLabel: String? = null,
    ): AcpSessionController {
        val existingHandle = remoteSessionPool.get(conversationId)
        if (existingHandle?.controller != null && existingHandle.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            remoteSessionPool.touch(conversationId)
            return existingHandle.controller
        }
        val transport = cloudTransportFactory?.invoke(projectName, agyVersion) ?: CloudRemoteAgentTransport(
            runtimeManager = runtimeManager,
            projectName = projectName,
            agyVersion = agyVersion,
            onBeforeRun = { app.syncMcpConfig() },
        )
        val ctrl = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.CloudRemoteAgent(projectName),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = app.appScope,
        )
        if (_activeConversationId.value == conversationId) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid ?: _sessionState.value.sessionId,
                title = _sessionState.value.title,
                items = _sessionState.value.items,
            )
        }
        val label = targetLabel?.takeIf { it.isNotBlank() }
            ?: projectName?.takeIf { it.isNotBlank() }
            ?: "Cloud Agent"
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = projectId,
            targetLabel = label,
            workspacePath = projectName ?: "default",
            controller = ctrl,
            transport = transport,
        )
        handle.observerJob = viewModelScope.launch {
            ctrl.state.collect { st ->
                remoteSessionPool.touch(conversationId)
                val isViewingThis = _activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD &&
                    _activeConversationId.value == conversationId
                if (isViewingThis) {
                    _sessionState.value = st
                }
                if (ConversationPersistenceScheduler.shouldPersistRemoteInBackground(isViewingThis, st)) {
                    persistCloudBackgroundSnapshot(conversationId, projectName, st)
                }
                val cardStatus = when (st.status) {
                    "connecting" -> "starting"
                    "streaming" -> "running"
                    "awaiting_approval" -> "needs approval"
                    "error" -> "error"
                    "idle" -> if (st.items.any { it is TimelineItem.AssistantMessage || it is TimelineItem.ToolCallBlock }) "completed" else null
                    else -> null
                }
                if (cardStatus != null) {
                    notifyParentOfChildTransition(
                        childConversationId = conversationId,
                        targetLabel = label,
                        targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                        status = cardStatus,
                        state = st,
                    )
                }
            }
        }
        val evicted = remoteSessionPool.put(handle, protectedConversationId = _activeConversationId.value)
        teardownRemoteHandles(evicted)
        return ctrl
    }

    private fun detachLocalControllerForCleared(teardownScope: CoroutineScope = app.appScope) {
        localStateObserverJob?.cancel()
        localStateObserverJob = null
        val old = localController
        teardownScope.launch(ioDispatcher + NonCancellable) { runCatching { old.disconnectPreservingView() } }
    }

    // ── Voice Mode, Routines, Inbox, ntfy Push & Quota ──────────────────────

    fun startVoiceMode() {
        _voiceRecoveryBanner.value = null
        if (_activeConversationId.value == null) {
            _currentTab.value = AgyntTab.CHAT
            startNewConversation()
        }
        voiceEngine.startVoiceMode()
    }

    fun stopVoiceMode() {
        wasStreamingForVoice = false
        voiceEngine.stopVoiceMode()
    }

    fun startDictation() {
        _voiceRecoveryBanner.value = null
        wasStreamingForVoice = false
        dictationBaseDraft = _activeDraft.value
        voiceEngine.startDictation()
    }

    fun stopDictation() {
        voiceEngine.stopDictation()
        val activeId = _activeConversationId.value ?: return
        keystrokeCoordinator.saveDraftNow(activeId, _activeDraft.value, _activeAttachments.value)
    }

    fun onAppBackgrounded() {
        wasStreamingForVoice = false
        val wasDictating = voiceEngine.state.value.isDictating
        voiceEngine.onAppBackgrounded()
        if (wasDictating) {
            val activeId = _activeConversationId.value ?: return
            keystrokeCoordinator.saveDraftNow(activeId, _activeDraft.value, _activeAttachments.value)
        }
    }

    internal fun voiceEngineForTesting(): AndroidVoiceEngine = voiceEngine

    private fun handleDictationPartial(partial: String) {
        _activeDraft.value = VoiceSpeechFormatter.mergeDictationText(dictationBaseDraft, partial)
    }

    private fun handleDictationFinal(finalText: String) {
        val merged = VoiceSpeechFormatter.mergeDictationText(dictationBaseDraft, finalText)
        _activeDraft.value = merged
        dictationBaseDraft = merged
        val activeId = _activeConversationId.value ?: return
        keystrokeCoordinator.saveDraftNow(activeId, merged, _activeAttachments.value)
    }

    fun toggleVoiceMicMuted() = voiceEngine.toggleMicMuted()
    fun toggleVoiceAgentMuted() = voiceEngine.toggleAgentMuted()
    fun cycleVoiceSpeed() = voiceEngine.cycleSpeed()
    fun setVoiceMinimized(minimized: Boolean) = voiceEngine.setMinimized(minimized)
    fun setShowVoicePicker(show: Boolean) = voiceEngine.setShowVoicePicker(show)
    fun selectVoice(voiceId: String) = voiceEngine.selectVoice(voiceId)
    fun interruptVoiceSpeaking() = voiceEngine.interruptSpeakingAndListen()
    fun retryVoiceListening() = voiceEngine.retryListening()
    fun onAudioPermissionDenied(
        permanentlyDenied: Boolean,
        mode: VoiceRecoveryMode = VoiceRecoveryMode.VOICE,
    ) {
        _voiceRecoveryBanner.value = VoiceErrorMapper.toPermissionDeniedBanner(
            permanentlyDenied = permanentlyDenied,
            mode = mode,
        )
    }
    fun dismissVoiceRecoveryBanner() { _voiceRecoveryBanner.value = null }

    private fun handleVoiceUtterance(utterance: String) {
        val st = _sessionState.value
        val guard = pendingActionGuard.value
        val hasPerm = guard != null || st.pendingPermission != null
        val isTurnActive = st.status == "streaming" || st.status == "connecting"
        when (val intent = VoiceCommandParser.parseUtterance(utterance, hasPerm, isTurnActive)) {
            VoiceIntent.EndCall -> stopVoiceMode()
            VoiceIntent.StopTurn -> cancelTurn()
            is VoiceIntent.PermissionDecision -> {
                if (guard != null) {
                    val decision = when (intent.decision) {
                        "deny" -> ActionGuardDecision.DENY
                        "allow_rule" -> ActionGuardDecision.ALLOW_ALWAYS
                        else -> ActionGuardDecision.ALLOW_ONCE
                    }
                    if (decision != ActionGuardDecision.DENY && VoiceCommandParser.isDestructiveCommand(guard.summary)) {
                        voiceEngine.speak("That looks destructive. Please tap Approve on screen.")
                    } else {
                        resolveActionGuard(guard.requestId, decision)
                    }
                } else {
                    val perm = st.pendingPermission
                    if (perm != null) {
                        val decision = when (intent.decision) {
                            "deny" -> PermissionDecision.DENY
                            "allow_rule" -> PermissionDecision.ALLOW_ALWAYS
                            else -> PermissionDecision.ALLOW_ONCE
                        }
                        if (decision != PermissionDecision.DENY && VoiceCommandParser.isDestructiveCommand(perm.summary)) {
                            voiceEngine.speak("That command looks destructive. Please tap Allow on screen.")
                        } else {
                            resolvePermission(perm.requestId, decision)
                        }
                    }
                }
            }
            is VoiceIntent.PromptText -> sendPrompt(intent.text)
        }
    }

    fun saveRoutine(draft: RoutineDraft) {
        val cleanTitle = draft.title.trim().ifEmpty {
            _statusMessage.value = "Enter a routine title."
            return
        }
        val cleanPrompt = draft.prompt.trim().ifEmpty {
            _statusMessage.value = "Enter instructions for this routine."
            return
        }
        val cleanSchedule = draft.schedule.trim()
        val validationError = RoutineSchedule.validate(cleanSchedule)
        if (validationError != null) {
            _statusMessage.value = validationError
            return
        }
        val cleanProjectId = if (draft.targetMode == ConversationRecord.MODE_PROJECT_SSH) {
            draft.projectId?.trim()?.takeIf { it.isNotEmpty() } ?: run {
                _statusMessage.value = "Select a pinned SSH project for remote routines."
                return
            }
        } else {
            null
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val existing = draft.routineId?.let { routineStore.getRoutine(it) }
                val rec = RoutineRecord(
                    routineId = existing?.routineId ?: "rt_${UUID.randomUUID().toString().take(8)}",
                    title = cleanTitle,
                    prompt = cleanPrompt,
                    targetMode = draft.targetMode,
                    projectId = cleanProjectId,
                    cronOrSchedule = cleanSchedule,
                    enabled = existing?.enabled ?: true,
                    requireWifi = draft.requireWifi,
                    requireCharging = draft.requireCharging,
                    silentUnlessNotable = draft.silentUnlessNotable,
                    lastRunAt = existing?.lastRunAt,
                    lastStatus = existing?.lastStatus,
                    lastSummary = existing?.lastSummary,
                    lastConversationId = existing?.lastConversationId,
                    createdAt = existing?.createdAt ?: ConversationStore.nowIso(),
                )
                routineStore.upsertRoutine(rec)
                if (rec.enabled) {
                    RoutineScheduler.scheduleRoutine(app, rec)
                } else {
                    RoutineScheduler.cancelRoutine(app, rec.routineId)
                }
                refreshRoutineData()
                _statusMessage.value = if (existing != null) "Updated \"$cleanTitle\"." else "Scheduled \"$cleanTitle\"."
            }.onFailure { t ->
                _statusMessage.value = t.message ?: "Could not save routine."
            }
        }
    }

    fun loadRoutineRuns(routineId: String) {
        if (activeHistoryRoutineId != routineId) {
            _activeRoutineRuns.value = emptyList()
        }
        activeHistoryRoutineId = routineId
        viewModelScope.launch(Dispatchers.IO) {
            val runs = routineStore.listRoutineRuns(routineId)
            if (activeHistoryRoutineId == routineId) {
                _activeRoutineRuns.value = runs
            }
        }
    }

    fun clearRoutineRunsHistory() {
        activeHistoryRoutineId = null
        _activeRoutineRuns.value = emptyList()
    }

    fun toggleRoutineEnabled(routineId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            routineStore.setRoutineEnabled(routineId, enabled)
            val rec = routineStore.getRoutine(routineId)
            if (rec != null) {
                if (enabled) RoutineScheduler.scheduleRoutine(app, rec)
                else RoutineScheduler.cancelRoutine(app, routineId)
            }
            refreshRoutineData()
        }
    }

    fun deleteRoutine(routineId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            RoutineScheduler.cancelRoutine(app, routineId)
            routineStore.deleteRoutine(routineId)
            refreshRoutineData()
        }
    }

    fun runRoutineNow(routineId: String) {
        _runningRoutineIds.value = _runningRoutineIds.value + routineId
        val title = _routines.value.firstOrNull { it.routineId == routineId }?.title ?: "Routine"
        RoutineRunnerService.triggerNow(app, routineId)
        _statusMessage.value = "Running \"$title\" in background..."
    }

    fun markInboxRead(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            routineStore.markInboxRead(itemId)
            refreshRoutineData()
        }
    }

    fun markAllInboxRead() {
        viewModelScope.launch(Dispatchers.IO) {
            routineStore.markAllInboxRead()
            refreshRoutineData()
        }
    }

    fun deleteInboxItem(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            routineStore.deleteInboxItem(itemId)
            refreshRoutineData()
        }
    }

    fun openInboxItem(item: InboxItemRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            routineStore.markInboxRead(item.itemId)
            refreshRoutineData()
        }
        if (!item.conversationId.isNullOrBlank()) {
            _currentTab.value = AgyntTab.CHAT
            openConversation(item.conversationId)
        } else {
            _currentTab.value = AgyntTab.CHAT
            startNewConversation("Follow up on this alert:\n\n**${item.title}**\n${item.summaryMarkdown}")
        }
    }

    fun saveNtfyConfig(enabled: Boolean, serverUrl: String, topic: String, bearerToken: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setNtfyConfig(enabled, serverUrl, topic)
            val forgotToken = bearerToken != null && bearerToken.trim().isEmpty()
            if (bearerToken != null) {
                val trimmed = bearerToken.trim()
                if (trimmed.isNotEmpty()) {
                    sshKeyVault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, trimmed)
                } else {
                    sshKeyVault.deleteKey(AgyntPreferences.NTFY_VAULT_KEY_REF)
                }
            }
            _hasNtfyToken.value = runCatching {
                !sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem.isNullOrBlank()
            }.getOrDefault(false)
            ntfySubscriber.syncWithPreferences()
            _statusMessage.value = when {
                forgotToken -> "Forgot saved ntfy token."
                enabled -> "ntfy push alerts updated."
                else -> "ntfy push alerts disabled."
            }
        }
    }

    fun sendTestNtfyAlert() {
        viewModelScope.launch {
            val res = ntfySubscriber.sendTestAlert()
            _statusMessage.value = res.getOrElse { it.message ?: "Test alert failed." }
        }
    }

    fun refreshPushDistributor() {
        viewModelScope.launch(Dispatchers.IO) {
            _detectedPushDistributor.value = runCatching {
                UnifiedPushManager.detectDistributors(app).firstOrNull()
            }.getOrNull()
        }
    }

    fun autoConfigureWithNtfy() {
        viewModelScope.launch(Dispatchers.IO) {
            val distributor = runCatching {
                UnifiedPushManager.detectDistributors(app).firstOrNull()
            }.getOrNull()
            _detectedPushDistributor.value = distributor
            if (distributor == null) {
                _statusMessage.value = "No ntfy or UnifiedPush app detected on this device."
                return@launch
            }
            UnifiedPushManager.register(app, distributor.packageName, preferences)
            _statusMessage.value = "Requesting push topic from ${distributor.label}..."
        }
    }

    fun disconnectUnifiedPush() {
        viewModelScope.launch(Dispatchers.IO) {
            UnifiedPushManager.unregister(app, preferences, dismissAutoConfig = true)
            ntfySubscriber.syncWithPreferences()
            _statusMessage.value = "Disconnected from UnifiedPush."
        }
    }

    fun refreshQuotaUsage() {
        if (_quotaRefreshing.value) return
        _quotaRefreshing.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = runtimeManager.runProotOneShot(
                    command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 25_000L,
                )
                val nowIso = ConversationStore.nowIso()
                val parsed = if (res.exitCode == 0) AgyQuotaParser.parse(res.stdout, nowIso) else null
                if (parsed != null) {
                    preferences.saveQuotaSnapshot(res.stdout, nowIso)
                    _quotaSnapshot.value = parsed
                    AgyntWidgets.refreshAll(app)
                    _statusMessage.value = "Quota refreshed."
                } else {
                    _statusMessage.value = res.stderr.trim().take(160).ifBlank { "Could not read quota usage." }
                }
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Quota refresh failed."
            } finally {
                _quotaRefreshing.value = false
            }
        }
    }

    private suspend fun refreshAllData() = withContext(ioDispatcher) {
        runCatching {
            val camDir = File(app.cacheDir, "camera")
            val cutoff = System.currentTimeMillis() - 3_600_000L
            camDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        }
        val allConvos = conversationStore.listConversations(null)
        _conversations.value = allConvos
        rerunActiveChatSearch()
        app.mcpInitJob.join()
        refreshPersonasSync()
        if (!checkedReturningUserPersonalization) {
            checkedReturningUserPersonalization = true
            if (!preferences.hasCompletedPersonalization.value && _backupSoulRestoreCount.value == 0) {
                val hasModifiedSoul = runCatching { workspaceManager.hasModifiedSoul() }.getOrDefault(false)
                if (
                    PersonalizationRules.shouldAutoCompleteForReturningUser(
                        alreadyCompleted = false,
                        hasSavedConversations = allConvos.isNotEmpty(),
                        hasModifiedSoul = hasModifiedSoul,
                    )
                ) {
                    preferences.setPersonalizationCompleted(true)
                }
            }
        }
        refreshRemoteData()
        refreshRoutineData(refreshWidgets = false)
        refreshMemoryFiles()
        refreshSkills()
        refreshPermissionRules()
        refreshMcpServers()
        refreshPushDistributor()
        _hasNtfyToken.value = runCatching {
            !sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem.isNullOrBlank()
        }.getOrDefault(false)
        refreshBackupState()
        AgyntWidgets.refreshAll(app)
    }

    private suspend fun refreshRemoteData() = withContext(ioDispatcher) {
        _remoteHosts.value = remoteHostStore.listHosts()
        _pinnedProjects.value = remoteHostStore.listProjects()
        val sshConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
        val cloudConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_CLOUD)
        _projectConversations.value = (sshConvos + cloudConvos)
            .sortedWith(compareByDescending<ConversationRecord> { it.isPinned }.thenByDescending { it.updatedAt })
    }

    private suspend fun refreshRoutineData(refreshWidgets: Boolean = true) = withContext(ioDispatcher) {
        _routines.value = routineStore.listRoutines()
        _routineRunCounts.value = routineStore.listRoutineRunCounts()
        activeHistoryRoutineId?.let { id ->
            _activeRoutineRuns.value = routineStore.listRoutineRuns(id)
        }
        _inboxItems.value = routineStore.listInboxItems(limit = 50)
        _unreadInboxCount.value = routineStore.unreadCount()
        if (refreshWidgets) {
            AgyntWidgets.refreshAll(app)
        }
    }

    private suspend fun refreshMcpServers() = withContext(ioDispatcher) {
        _mcpServers.value = mcpServerStore.listServers()
    }

    private suspend fun refreshPermissionRules() = withContext(ioDispatcher) {
        _permissionRules.value = permissionRuleStore.listRules(AgyntApp.MCP_RULE_SCOPE)
    }

    private suspend fun refreshConversationLists() = withContext(ioDispatcher) {
        val allConvos = conversationStore.listConversations(null)
        _conversations.value = allConvos
        _projectConversations.value = allConvos.filter {
            it.mode == ConversationRecord.MODE_PROJECT_SSH || it.mode == ConversationRecord.MODE_PROJECT_CLOUD
        }
        rerunActiveChatSearch()
    }

    private fun refreshConversationListsForMode(mode: String) {
        _conversations.value = conversationStore.listConversations(null)
        if (mode != ConversationRecord.MODE_ASSISTANT_LOCAL) {
            val sshConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
            val cloudConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_CLOUD)
            _projectConversations.value = (sshConvos + cloudConvos)
                .sortedWith(compareByDescending<ConversationRecord> { it.isPinned }.thenByDescending { it.updatedAt })
        }
        rerunActiveChatSearch()
    }

    private fun persistActiveConversation(conversationId: String, st: SessionUiState) {
        if (isRestoringWorkspace) return
        val activeMode = _activeConversationMode.value
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = activeMode,
                hostId = _activeHostId.value,
                workspacePath = _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE,
                agentId = if (activeMode == ConversationRecord.MODE_ASSISTANT_LOCAL) _activePersonaSlug.value else null,
                state = st,
                fallbackTitle = "New Chat",
                deriveTitleFromFirstUserMessage = true,
            ),
        )
    }

    override fun onCleared() {
        keystrokeCoordinator.flushAllDraftsForShutdown()
        persistenceScheduler.flushAllForShutdown()
        app.remoteTaskDispatcher = null
        app.remoteTasksLister = null
        app.remoteTaskStatusProvider = null
        app.remoteTaskFollowupDispatcher = null
        app.onInboxChanged = null
        app.onPushStateChanged = null
        app.onBackupSyncFinished = null
        app.onRoutineFinished = null
        app.onStopActiveSession = null
        app.isSessionActive = false
        app.isInteractiveChatActive = false
        voiceEngine.release()
        idleReaper.cancel()
        actionGuardBroker.cancelAll()
        navigateFolderJob?.cancel()
        remoteDiffJob?.cancel()
        remoteFilesCacheController.cancel()
        detachLocalControllerForCleared(teardownScope = app.appScope)
        detachAllRemoteSessions(teardownScope = app.appScope)
        sshClient.closeAll()
        AgyntSessionService.stop(app)
        authFlow.cancel()
        super.onCleared()
    }
}

data class McpServerDraft(
    val serverId: String? = null,
    val name: String,
    val transport: McpTransport,
    val endpointUrl: String = "",
    val command: String = "",
    val args: List<String> = emptyList(),
    val bearerToken: String = "",
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val lastTestResult: McpTestResult? = null,
)

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)
