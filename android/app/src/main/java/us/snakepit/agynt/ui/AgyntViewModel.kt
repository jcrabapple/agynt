package us.snakepit.agynt.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeSanitizer
import us.snakepit.agynt.network.NetworkStatus
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.AssistantVersionMeta
import us.snakepit.agynt.acp.ChatErrorMapper
import us.snakepit.agynt.acp.ChatRecoveryAction
import us.snakepit.agynt.acp.ChatRecoveryState
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.ConfigOption
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.backup.BackupSecurityDiff
import us.snakepit.agynt.backup.CloudBackupConfig
import us.snakepit.agynt.backup.BackupSyncScheduler
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.ActiveTurnContext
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
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.orchestration.StageHandoffPromptBuilder
import us.snakepit.agynt.orchestration.StageHandoffSourceContext
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaModelWarning
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.RollbackItemStatus
import us.snakepit.agynt.data.SideEffectReceipt
import us.snakepit.agynt.data.WorkspaceCheckpoint
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.WebResearchEngine
import us.snakepit.agynt.mcp.WebSearchConfig
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.memory.MemoryBriefFileSummary
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.memory.PersonalizationRules
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import us.snakepit.agynt.memory.PromptVariableContext
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.microapp.MicroAppBridgeController
import us.snakepit.agynt.microapp.MicroAppRecord
import us.snakepit.agynt.microapp.MicroAppShortcutHelper
import us.snakepit.agynt.microapp.MicroAppStore
import us.snakepit.agynt.orchestration.RemoteOrchestrationCoordinator
import us.snakepit.agynt.orchestration.RemoteOrchestrationUiBridge
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.AndroidSystemDoctorProbe
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.IdleProcessReaper
import us.snakepit.agynt.runtime.PreFlightQuotaGuardState
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.QuotaResetScheduler
import us.snakepit.agynt.service.QuotaSyncCoordinator
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.ShareAttachmentIngestor
import us.snakepit.agynt.service.SharePromptFormatter
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshExecAcpTransport
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.controllers.BackupSyncCoordinator
import us.snakepit.agynt.ui.controllers.DetachedSshTurnCoordinator
import us.snakepit.agynt.ui.controllers.HostProjectsCoordinator
import us.snakepit.agynt.ui.controllers.McpAndDiagnosticsCoordinator
import us.snakepit.agynt.ui.controllers.MindMemoryCoordinator
import us.snakepit.agynt.ui.controllers.NoticeScope
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.RoutineAndPushCoordinator
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel
import us.snakepit.agynt.ui.controllers.ScopedUiNotice
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceActiveSessionItem
import us.snakepit.agynt.voice.VoiceApprovalQueueItem
import us.snakepit.agynt.voice.VoiceApprovalSource
import us.snakepit.agynt.voice.VoiceBriefingItem
import us.snakepit.agynt.voice.VoiceBriefingQueue
import us.snakepit.agynt.voice.VoiceCockpitMediaAction
import us.snakepit.agynt.voice.VoiceCockpitResolvedMediaAction
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceMediaButtonMapper
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.VoiceSessionScope
import us.snakepit.agynt.voice.VoiceSpeechFormatter
import us.snakepit.agynt.voice.VoiceSupervisionQueue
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
    val runningCloudConversationId: String?,
)

private data class SessionNotificationSnapshot(
    val status: String,
    val title: String,
    val pendingPermission: PendingPermission?,
)

private data class VoiceNotificationSnapshot(
    val voiceCockpitActive: Boolean,
    val voiceMicMuted: Boolean,
    val voiceAudioRouteLabel: String,
    val voiceScopeLabel: String,
    val activeQueuedApprovalKey: String?,
    val activeQueuedApprovalLabel: String?,
)

private data class SessionAndUiNotificationInputs(
    val session: SessionNotificationSnapshot,
    val guard: PendingActionGuard?,
    val inForeground: Boolean,
    val runningCloudConversationId: String?,
)

private data class OngoingNotificationKey(
    val sessionStatus: String,
    val sessionTitle: String,
    val pendingPermission: PendingPermission?,
    val guard: PendingActionGuard?,
    val inForeground: Boolean,
    val runningCloudConversationId: String?,
    val activeConversationId: String?,
    val cloudSessionTitle: String?,
    val keepaliveEnabled: Boolean,
    val voiceCockpitActive: Boolean,
    val voiceMicMuted: Boolean,
    val voiceAudioRouteLabel: String,
    val voiceScopeLabel: String,
    val activeQueuedApprovalKey: String?,
    val activeQueuedApprovalLabel: String?,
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
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(emptyMap()),
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, SavedStateHandle(emptyMap()))

    constructor(
        application: Application,
        savedStateHandle: SavedStateHandle,
    ) : this(
        application = application,
        ioDispatcher = Dispatchers.IO,
        savedStateHandle = savedStateHandle,
    )

    private val app = application as AgyntApp
    private val runtimeManager = app.runtimeManager
    private val authFlowDelegate = lazy { app.authFlow }
    private val authFlow by authFlowDelegate
    private val conversationStore = app.conversationStore
    private val permissionRuleStore = app.permissionRuleStore
    private val personaStore = app.personaStore
    private val promptSnippetStore = app.promptSnippetStore
    private val remoteHostStore = app.remoteHostStore
    private val routineStore = app.routineStore
    private val queuedPromptStore = app.queuedPromptStore
    private val reminderStore = app.reminderStore
    private val shareInboxStore = app.shareInboxStore
    private val mcpServerStore = app.mcpServerStore
    private val turnActionLedgerStore = app.turnActionLedgerStore
    private val _activeConversationReceipts = MutableStateFlow<List<SideEffectReceipt>>(emptyList())
    val activeConversationReceipts: StateFlow<List<SideEffectReceipt>> = _activeConversationReceipts.asStateFlow()
    private val _activeConversationCheckpoints = MutableStateFlow<List<WorkspaceCheckpoint>>(emptyList())
    val activeConversationCheckpoints: StateFlow<List<WorkspaceCheckpoint>> = _activeConversationCheckpoints.asStateFlow()
    private val uiRecipeStore = app.uiRecipeStore
    private val sshKeyVaultProvider: () -> us.snakepit.agynt.security.SshKeyVault = {
        sshKeyVaultOverride ?: app.sshKeyVault
    }
    private val mcpSecretVault by lazy { app.mcpSecretVault }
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
    private val ntfySubscriber by lazy { app.ntfyPushSubscriber }
    private val workspaceManager = app.workspaceManager
    private val attachmentStagingManager = AttachmentStagingManager(workspaceManager.workspaceDir)
    private val backupManagerProvider = { app.workspaceBackupManager }
    private val webDavClient = app.webDavClient
    private val s3BackupClient = app.s3BackupClient
    private val preferences = app.preferences
    private val foregroundTracker = app.foregroundTracker
    private val actionGuardBrokerDelegate = lazy { app.actionGuardBroker }
    private val actionGuardBroker by actionGuardBrokerDelegate

    private val noticeChannel = ScopedNoticeChannel()
    val chatNotice: StateFlow<ScopedUiNotice?> = noticeChannel.chatNotice
    val projectsNotice: StateFlow<ScopedUiNotice?> = noticeChannel.projectsNotice
    val mindNotice: StateFlow<ScopedUiNotice?> = noticeChannel.mindNotice
    val backupNotice: StateFlow<ScopedUiNotice?> = noticeChannel.backupNotice
    val uiEvents: SharedFlow<ScopedUiNotice> = noticeChannel.events
    val statusMessage: StateFlow<String?> = noticeChannel.legacyStatusMessage

    private val restoredTab: AgyntTab = savedStateHandle.get<String>(STATE_SELECTED_TAB)
        ?.let { raw -> AgyntTab.entries.firstOrNull { it.name == raw } }
        ?: AgyntTab.CHAT

    private val restoredMindSection: MindSection = savedStateHandle.get<String>(STATE_SELECTED_MIND_SECTION)
        ?.let { raw -> MindSection.entries.firstOrNull { it.name == raw } }
        ?: MindSection.MEMORY

    private val restoredConversationId: String? = savedStateHandle.get<String>(STATE_ACTIVE_CONVERSATION_ID)
        ?.takeIf { it.isNotBlank() }

    private val restoredConversationMode: String = savedStateHandle.get<String>(STATE_ACTIVE_CONVERSATION_MODE)
        ?.takeIf { it.isNotBlank() }
        ?: ConversationRecord.MODE_ASSISTANT_LOCAL

    private val restoredHostId: String? = savedStateHandle.get<String>(STATE_ACTIVE_HOST_ID)
        ?.takeIf { it.isNotBlank() }

    private val restoredHostLabel: String? = savedStateHandle.get<String>(STATE_ACTIVE_HOST_LABEL)
        ?.takeIf { it.isNotBlank() }

    private val restoredWorkspacePath: String? = savedStateHandle.get<String>(STATE_ACTIVE_WORKSPACE_PATH)
        ?.takeIf { it.isNotBlank() }

    private val restoredAttachMode: RemoteAttachMode = savedStateHandle.get<String>(STATE_ACTIVE_ATTACH_MODE)
        ?.let { RemoteAttachMode.fromStorage(it) }
        ?: RemoteAttachMode.ACP_DIRECT

    private val restoredPersonaSlug: String = savedStateHandle.get<String>(STATE_ACTIVE_PERSONA_SLUG)
        ?.takeIf { it.isNotBlank() }
        ?: BuiltinPersonas.SLUG_AGYNT

    private val restoredDraft: String = savedStateHandle.get<String>(STATE_ACTIVE_DRAFT).orEmpty()

    private val restoredChatModeFilter: ChatModeFilter = savedStateHandle.get<String>(STATE_CHAT_MODE_FILTER)
        ?.let { raw -> ChatModeFilter.entries.firstOrNull { it.name == raw } }
        ?: ChatModeFilter.ALL

    private val restoredChatSearchQuery: String = savedStateHandle.get<String>(STATE_CHAT_SEARCH_QUERY).orEmpty()

    private val restoredPendingShareId: String? = savedStateHandle.get<String>(STATE_PENDING_SHARE_ID)
        ?.takeIf { it.isNotBlank() }

    private var localAgentSlug: String = restoredPersonaSlug
    private var localTransport: AcpTransport = createLocalTransport(localAgentSlug)
    private var localController: AcpSessionController = createLocalController(localTransport)
    private var localStateObserverJob: Job? = null

    private val voiceSupervisionQueue = VoiceSupervisionQueue()
    private val _voiceSupervisionRevision = MutableStateFlow(0L)
    private val orchestrationCoordinator: RemoteOrchestrationCoordinator = app.remoteOrchestrationCoordinator
    private val remoteSessionPool: RemoteSessionPool = orchestrationCoordinator.pool
    val orchestrationBatches: StateFlow<Map<String, OrchestrationBatchRecord>> = orchestrationCoordinator.batchesById

    private val orchestrationUiBridge = object : RemoteOrchestrationUiBridge {
        override val activeConversationId: String?
            get() = _activeConversationId.value
        override val activeConversationMode: String
            get() = _activeConversationMode.value
        override val activeAttachMode: RemoteAttachMode
            get() = _activeAttachMode.value
        override val activeAgyVersion: String
            get() = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
        override val projectMemorySelectedFiles: Set<String>
            get() = this@AgyntViewModel.projectMemorySelectedFiles.value
        override val isReconnecting: Boolean
            get() = _isReconnecting.value

        override fun isParentConversationStreaming(parentConversationId: String): Boolean {
            if (_activeConversationId.value != parentConversationId ||
                _activeConversationMode.value != ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                return false
            }
            val st = localController.state.value.status
            return st == "streaming" || st == "connecting" || st == "awaiting_approval"
        }

        override fun onChildSessionStateChanged(conversationId: String, mode: String, state: SessionUiState) {
            if (_activeConversationMode.value == mode && _activeConversationId.value == conversationId) {
                _sessionState.value = state
                if (state.transportState is TransportState.Connected) {
                    _isWaitingForNetwork.value = false
                    if (state.status == "idle") {
                        triggerOfflineQueueDrainIfReady()
                    }
                }
            }
        }

        override fun onChildWorkspaceResolved(conversationId: String, resolvedWorkspace: String) {
            if (_activeConversationId.value == conversationId) {
                _activeWorkspacePath.value = resolvedWorkspace
                savedStateHandle[STATE_ACTIVE_WORKSPACE_PATH] = resolvedWorkspace
            }
        }

        override fun onParentTimelineAppend(parentConversationId: String, item: TimelineItem) {
            if (_activeConversationId.value == parentConversationId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                localController.appendExternalItem(item)
            }
        }

        override fun onParentHandoffCardUpdated(
            parentConversationId: String,
            targetConversationId: String,
            transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
        ) {
            if (_activeConversationId.value == parentConversationId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                localController.updateHandoffCard(targetConversationId, transform)
            }
        }

        override fun onScheduleRemoteReconnect(conversationId: String) {
            scheduleRemoteReconnect()
        }

        override fun onRefreshConversationsAndInbox() {
            viewModelScope.launch(ioDispatcher) {
                refreshAllData()
                routinePushCoordinator.refreshRoutineDataSync()
            }
        }

        override fun onRunningCloudConversationChanged(conversationId: String?) {
            _runningCloudConversationId.value = conversationId
        }

        override fun onChatWarningNotice(message: String) {
            noticeChannel.emit(NoticeScope.CHAT, message, NoticeSeverity.WARNING)
        }

        override fun onCancelDetachedTurn(conversationId: String) {
            detachedTurnCoordinator.cancelTurn(conversationId)
        }

        override suspend fun tryRunInteractiveSynthesis(
            parentConversationId: String,
            batch: OrchestrationBatchRecord,
            synthesisPrompt: String,
        ): String? {
            if (_activeConversationId.value != parentConversationId ||
                _activeConversationMode.value != ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                return null
            }
            if (isLocalSessionBusy()) return null
            val record = withContext(ioDispatcher) { conversationStore.getConversation(parentConversationId) }
            val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record?.agentId ?: activePersonaSlug.value)
            val ctrl = ensureLocalControllerForPersona(resolvedSlug)
            val existingSessionId = record?.acpSessionId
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
            withContext(ioDispatcher) {
                conversationStore.getConversation(parentConversationId)?.let { existing ->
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
                text = "",
                wirePromptText = synthesisPrompt,
                appendUserMessage = false,
            )
            val taggedId = ctrl.tagLatestAssistantMessageAsSynthesis(batch.batchId, batch.tasks.size)
            persistActiveConversation(parentConversationId, ctrl.state.value)
            return taggedId
        }
    }
    private var lastSpokenMessageId: String? = null
    private var lastSpokenApprovalKey: String? = null
    private var wasStreamingForVoice: Boolean = false
    private var wasTurnActiveForQuota: Boolean = false
    private var dictationBaseDraft: String = ""
    private var checkedReturningUserPersonalization = false

    private val idleReaper = IdleProcessReaper(
        scope = viewModelScope,
        timeoutMsProvider = { preferences.idleTimeoutMinutes.value * 60_000L },
        onTimeout = { sleepRuntimeNow() },
    )

    val bootstrapState: StateFlow<BootstrapState> = runtimeManager.state
    val storageMetrics: StateFlow<StorageMetrics?> = runtimeManager.storageMetrics
    val authState: StateFlow<AuthUiState> by lazy { authFlow.state }
    val bootstrapLogs: StateFlow<List<String>> = runtimeManager.logLines
    val isPreferencesLoaded: StateFlow<Boolean> = preferences.isLoaded
    val themePreset: StateFlow<AgyntThemePreset> = preferences.themePreset
    val keepaliveEnabled: StateFlow<Boolean> = preferences.keepaliveEnabled
    val idleTimeoutMinutes: StateFlow<Int> = preferences.idleTimeoutMinutes
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = preferences.enabledToolGroups
    val ambientScreenCaptureEnabled: StateFlow<Boolean> = preferences.ambientScreenCaptureEnabled
    val ambientExcludedPackages: StateFlow<Set<String>> = preferences.ambientExcludedPackages
    val webSearchProvider: StateFlow<WebSearchProvider> = preferences.webSearchProvider
    val webSearchSearxngUrl: StateFlow<String> = preferences.webSearchSearxngUrl
    private val _webSearchSavedKeyProviders = MutableStateFlow<Set<WebSearchProvider>>(emptySet())
    val webSearchSavedKeyProviders: StateFlow<Set<WebSearchProvider>> = _webSearchSavedKeyProviders.asStateFlow()
    private val _webSearchTestInProgress = MutableStateFlow(false)
    val webSearchTestInProgress: StateFlow<Boolean> = _webSearchTestInProgress.asStateFlow()
    private val _webSearchTestResult = MutableStateFlow<WebSearchTestResult?>(null)
    val webSearchTestResult: StateFlow<WebSearchTestResult?> = _webSearchTestResult.asStateFlow()
    val hasCompletedPersonalization: StateFlow<Boolean> = preferences.hasCompletedPersonalization
    private val _returningUserCheckComplete = MutableStateFlow(false)
    private val _hasExitedInitialSplash = MutableStateFlow(false)
    private val _splashTimedOut = MutableStateFlow(false)
    val splashTimedOut: StateFlow<Boolean> = _splashTimedOut.asStateFlow()
    private val initialLaunchScreen: LaunchScreen = LaunchGate.resolveScreen(
        bootstrapState = bootstrapState.value,
        hasCompletedPersonalization = hasCompletedPersonalization.value,
        returningUserCheckComplete = false,
        hasExitedInitialSplash = false,
        preferencesLoaded = isPreferencesLoaded.value,
    ).also { screen ->
        if (screen != LaunchScreen.SPLASH) {
            _hasExitedInitialSplash.value = true
        }
    }
    private val _launchScreen = MutableStateFlow(initialLaunchScreen)
    val launchScreen: StateFlow<LaunchScreen> = _launchScreen.asStateFlow()
    private val _keepSplashOnScreen = MutableStateFlow(
        LaunchGate.shouldKeepSystemSplashOnScreen(initialLaunchScreen, splashTimedOut = false),
    )
    val keepSplashOnScreen: StateFlow<Boolean> = _keepSplashOnScreen.asStateFlow()
    private var splashTimeoutJob: Job? = null
    val ntfyEnabled: StateFlow<Boolean> = preferences.ntfyEnabled
    val ntfyServerUrl: StateFlow<String> = preferences.ntfyServerUrl
    val ntfyTopic: StateFlow<String> = preferences.ntfyTopic
    val ntfyConnected: StateFlow<Boolean> by lazy { ntfySubscriber.isConnected }
    val upEndpoint: StateFlow<String?> = preferences.upEndpoint
    val upRegistrationError: StateFlow<String?> = preferences.upRegistrationError
    val cloudShareMemoryByDefault: StateFlow<Boolean> = preferences.cloudShareMemoryByDefault
    val autoDistillProjectSessions: StateFlow<Boolean> = preferences.autoDistillProjectSessions
    private val _pendingActionGuard = MutableStateFlow<PendingActionGuard?>(null)
    val pendingActionGuard: StateFlow<PendingActionGuard?> = _pendingActionGuard.asStateFlow()

    private val microAppStore: MicroAppStore get() = app.microAppStore
    private val _pinnedMicroApps = MutableStateFlow<List<MicroAppRecord>>(emptyList())
    val pinnedMicroApps: StateFlow<List<MicroAppRecord>> = _pinnedMicroApps.asStateFlow()

    private val _activeMicroApp = MutableStateFlow<ActiveMicroAppSession?>(null)
    val activeMicroApp: StateFlow<ActiveMicroAppSession?> = _activeMicroApp.asStateFlow()

    @Volatile
    private var activeMicroAppBroker: ActionGuardBroker? = null

    @Volatile
    private var activeMicroAppBridge: MicroAppBridgeController? = null

    private var activeMicroAppGuardJob: Job? = null

    private val voiceEngine: AndroidVoiceEngine = AndroidVoiceEngine(
        context = app,
        initialSpeed = preferences.voiceSpeed.value,
        initialVoiceId = preferences.voiceId.value,
        initialScreenOffCockpitEnabled = preferences.voiceScreenOffCockpitEnabled.value,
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
        onScreenOffCockpitChanged = { enabled ->
            preferences.setVoiceScreenOffCockpitEnabled(enabled)
            _voiceSupervisionRevision.update { it + 1L }
        },
    )
    val voiceState: StateFlow<VoiceModeUiState> = voiceEngine.state
    val voiceRmsLevel: StateFlow<Float> = voiceEngine.rmsLevel

    private val _voiceRecoveryBanner = MutableStateFlow<VoiceRecoveryBannerState?>(null)
    val voiceRecoveryBanner: StateFlow<VoiceRecoveryBannerState?> = _voiceRecoveryBanner.asStateFlow()

    @Volatile
    private var isolatedVoiceConversationId: String? = null

    val quotaAutoSyncEnabled: StateFlow<Boolean> = preferences.quotaAutoSyncEnabled
    val nextQuotaResetWakeupMs: StateFlow<Long?> = preferences.nextQuotaResetWakeupMs

    private val _queuedPrompts = MutableStateFlow<List<QueuedPromptRecord>>(emptyList())
    val queuedPrompts: StateFlow<List<QueuedPromptRecord>> = _queuedPrompts.asStateFlow()

    val networkStatus: StateFlow<NetworkStatus> = app.networkMonitor.status

    private val _offlineQueuedPrompts = MutableStateFlow<List<QueuedPromptRecord>>(emptyList())
    val offlineQueuedPrompts: StateFlow<List<QueuedPromptRecord>> = _offlineQueuedPrompts.asStateFlow()

    private val _editingOfflineQueuedPromptId = MutableStateFlow<String?>(null)
    val editingOfflineQueuedPromptId: StateFlow<String?> = _editingOfflineQueuedPromptId.asStateFlow()

    private val offlineDrainMutex = Mutex()

    @Volatile
    internal var offlinePromptDispatcherOverride: (suspend (QueuedPromptRecord) -> Boolean)? = null

    @Volatile
    internal var reconnectRemoteOverride: (() -> Unit)? = null

    private val _interceptedQuotaPrompt = MutableStateFlow<String?>(null)

    private val _dismissedQuotaGuardKey = MutableStateFlow<QuotaGuardDismissalKey?>(null)

    private val _preFlightQuotaGuard = MutableStateFlow<PreFlightQuotaGuardState?>(null)
    val preFlightQuotaGuard: StateFlow<PreFlightQuotaGuardState?> = _preFlightQuotaGuard.asStateFlow()

    private val _pendingHandoffFollowUp = MutableStateFlow<PendingHandoffFollowUp?>(null)
    val pendingHandoffFollowUp: StateFlow<PendingHandoffFollowUp?> = _pendingHandoffFollowUp.asStateFlow()

    private val _pendingUndoAction = MutableStateFlow<PendingUndoAction?>(null)
    val pendingUndoAction: StateFlow<PendingUndoAction?> = _pendingUndoAction.asStateFlow()

    private val _sessionState = MutableStateFlow(localController.state.value)
    val sessionState: StateFlow<SessionUiState> = _sessionState.asStateFlow()

    private val systemDoctor: SystemDoctor by lazy {
        SystemDoctor(
            AndroidSystemDoctorProbe(
                runtimeManager = runtimeManager,
                workspaceManager = workspaceManager,
                mcpServerProvider = { app.mcpServer },
            ),
        )
    }

    val mcpPort: Int
        get() = app.mcpServer.port

    val workspaceDir: File
        get() = workspaceManager.workspaceDir

    private val _disableSeccomp = MutableStateFlow(runtimeManager.disableSeccomp)
    val disableSeccomp: StateFlow<Boolean> = _disableSeccomp.asStateFlow()

    private val _currentTab = MutableStateFlow(restoredTab)
    val currentTab: StateFlow<AgyntTab> = _currentTab.asStateFlow()

    private val _selectedMindSection = MutableStateFlow(restoredMindSection)
    val selectedMindSection: StateFlow<MindSection> = _selectedMindSection.asStateFlow()

    private val _conversations = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val conversations: StateFlow<List<ConversationRecord>> = _conversations.asStateFlow()

    private val _chatModeFilter = MutableStateFlow(restoredChatModeFilter)
    val chatModeFilter: StateFlow<ChatModeFilter> = _chatModeFilter.asStateFlow()

    private val _chatSearchQuery = MutableStateFlow(restoredChatSearchQuery)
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

    private val _activeConversationId = MutableStateFlow(restoredConversationId)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _activeConversationMode = MutableStateFlow(restoredConversationMode)
    val activeConversationMode: StateFlow<String> = _activeConversationMode.asStateFlow()

    private val _activeHostId = MutableStateFlow(restoredHostId)
    private val _activeHostLabel = MutableStateFlow(restoredHostLabel)
    val activeHostLabel: StateFlow<String?> = _activeHostLabel.asStateFlow()

    private val _activeWorkspacePath = MutableStateFlow(restoredWorkspacePath)
    val activeWorkspacePath: StateFlow<String?> = _activeWorkspacePath.asStateFlow()

    private val _activeParentConversationId = MutableStateFlow<String?>(null)
    val activeParentConversationId: StateFlow<String?> = _activeParentConversationId.asStateFlow()

    private val _activeParentConversationTitle = MutableStateFlow<String?>(null)
    val activeParentConversationTitle: StateFlow<String?> = _activeParentConversationTitle.asStateFlow()

    private val _activeAttachMode = MutableStateFlow(restoredAttachMode)
    val activeAttachMode: StateFlow<RemoteAttachMode> = _activeAttachMode.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()

    private val _isWaitingForNetwork = MutableStateFlow(false)
    val isWaitingForNetwork: StateFlow<Boolean> = _isWaitingForNetwork.asStateFlow()

    val activeOfflineQueuedPrompts: StateFlow<List<QueuedPromptRecord>> = combine(
        _offlineQueuedPrompts,
        _activeConversationId,
        _activeConversationMode,
    ) { allOffline, convId, mode ->
        if (convId == null) {
            emptyList()
        } else {
            allOffline.filter { it.conversationId == convId && it.mode == mode }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeQuotaQueuedPrompts: StateFlow<List<QueuedPromptRecord>> = combine(
        _queuedPrompts,
        _activeConversationId,
    ) { allQueued, convId ->
        if (convId == null) {
            emptyList()
        } else {
            allQueued.filter {
                it.conversationId == convId && it.status == QueuedPromptRecord.STATUS_PENDING
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _activeDraft = MutableStateFlow(restoredDraft)
    val activeDraft: StateFlow<String> = _activeDraft.asStateFlow()

    private val _activeAttachments = MutableStateFlow<List<ComposerAttachment>>(emptyList())
    val activeAttachments: StateFlow<List<ComposerAttachment>> = _activeAttachments.asStateFlow()

    private val _composerNotice = MutableStateFlow<String?>(null)
    val composerNotice: StateFlow<String?> = _composerNotice.asStateFlow()

    private val _runtimeAwake = MutableStateFlow(false)
    val runtimeAwake: StateFlow<Boolean> = _runtimeAwake.asStateFlow()

    private val _runningCloudConversationId = MutableStateFlow<String?>(null)
    val runningCloudConversationId: StateFlow<String?> = _runningCloudConversationId.asStateFlow()

    private val _pendingShare = MutableStateFlow<PendingSharePayload?>(null)
    val pendingShare: StateFlow<PendingSharePayload?> = _pendingShare.asStateFlow()

    private val _chatRecoveryState = MutableStateFlow<ChatRecoveryState?>(null)
    val chatRecoveryState: StateFlow<ChatRecoveryState?> = _chatRecoveryState.asStateFlow()

    private val _uiRecipes = MutableStateFlow<List<UiRecipe>>(emptyList())
    val uiRecipes: StateFlow<List<UiRecipe>> = _uiRecipes.asStateFlow()

    val isRecordingUiRecipe: StateFlow<Boolean> = AgyntAccessibilityService.isRecording
    val recordedUiRecipeStepCount: StateFlow<Int> = AgyntAccessibilityService.recordedStepCount

    private val _editingUiRecipe = MutableStateFlow<UiRecipe?>(null)
    val editingUiRecipe: StateFlow<UiRecipe?> = _editingUiRecipe.asStateFlow()

    private var lastFailedPrompt: String? = null

    private val persistenceScheduler = ConversationPersistenceScheduler(
        scope = viewModelScope,
        conversationStore = conversationStore,
        ioDispatcher = ioDispatcher,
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
        onMemorySearchResults = { results -> mindMemoryCoordinator.setMemorySearchResults(results) },
        fetchRemoteFiles = { req ->
            val host = remoteHostStore.getHost(req.hostId)
            val auth = host?.let { hostProjectsCoordinator.loadAuthForHost(it) }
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
        onRemoteFilesLoading = {},
        onRemoteFilesResult = {},
        onRemoteFilesError = {},
        persistDraft = { conversationId, text, attachments ->
            conversationStore.saveDraft(conversationId, text, attachments)
        },
        deleteDraft = { conversationId ->
            conversationStore.clearDraft(conversationId)
        },
        shutdownScopeFactory = { app.appScope },
    )

    private val hostProjectsCoordinator: HostProjectsCoordinator = HostProjectsCoordinator(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        sshClient = sshClient,
        remoteHostStore = remoteHostStore,
        remoteDiffFetcher = remoteDiffFetcher,
        activeHostIdProvider = { _activeHostId.value },
        activeWorkspaceProvider = { _activeWorkspacePath.value },
        onStartHostChat = { host, path, mode, projectId ->
            startHostChat(host, path, mode, projectId)
        },
        onHostMemoryDefaultChanged = { hostId, enabled ->
            if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH && _activeHostId.value == hostId) {
                mindMemoryCoordinator.setProjectMemoryEnabled(enabled)
            }
        },
        emitNotice = { scope, msg, sev -> noticeChannel.emit(scope, msg, sev) },
        sshKeyVaultProvider = sshKeyVaultProvider,
    )

    private val mindMemoryCoordinator: MindMemoryCoordinator = MindMemoryCoordinator(
        app = app,
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        workspaceManager = workspaceManager,
        personaStore = personaStore,
        runtimeManager = runtimeManager,
        preferences = preferences,
        keystrokeCoordinator = keystrokeCoordinator,
        queryUriDisplayName = { uri -> queryUriDisplayName(uri) },
        initialPersonaSlug = restoredPersonaSlug,
        onActivePersonaToolGroupsChanged = { groups -> app.activePersonaToolGroups = groups },
        onActivePersonaSlugChanged = { slug ->
            savedStateHandle[STATE_ACTIVE_PERSONA_SLUG] = slug
            app.activePersonaSlug = slug
            viewModelScope.launch(ioDispatcher) {
                runCatching { app.syncMcpConfig(personaSlug = slug) }
            }
        },
        onPersonaMcpAllowlistChanged = {
            viewModelScope.launch(ioDispatcher) {
                runCatching { app.syncMcpConfig(personaSlug = activePersonaSlug.value) }
            }
        },
        onSyncPersonasToWorkspace = { app.syncPersonasToWorkspace() },
        onSwitchPersonaRequested = { slug -> switchPersona(slug) },
        onEnsureLocalPersonaController = { slug -> ensureLocalControllerForPersona(slug) },
        onSoulRestoredFromImport = { backupCoordinator.incrementSoulRestoreCount() },
        onPersonalizationCompleted = {
            backupCoordinator.resetSoulRestoreCount()
            noticeChannel.clear(NoticeScope.GLOBAL)
        },
        activeSessionSnapshot = {
            Triple(_sessionState.value.title, _activeConversationMode.value, _sessionState.value.items)
        },
        activeConversationIdProvider = { _activeConversationId.value },
        activeHostLabelProvider = { _activeHostLabel.value },
        activeWorkspacePathProvider = { _activeWorkspacePath.value },
        onPendingUndoAction = { action -> _pendingUndoAction.value = action },
        emitNotice = { scope, msg, sev -> noticeChannel.emit(scope, msg, sev) },
    )

    private val backupCoordinator: BackupSyncCoordinator = BackupSyncCoordinator(
        app = app,
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        preferences = preferences,
        webDavClient = webDavClient,
        s3BackupClient = s3BackupClient,
        workspaceManager = workspaceManager,
        conversationStore = conversationStore,
        personaStore = personaStore,
        attachmentStagingManager = attachmentStagingManager,
        queryUriDisplayName = { uri -> queryUriDisplayName(uri) },
        syncBackupSchedule = { BackupSyncScheduler.syncSchedule(app, preferences) },
        prepareForWorkspaceRestore = {
            idleReaper.cancel()
            cancelActionGuardsIfInitialized()
            persistenceScheduler.cancelAllAndJoin()
            detachAllRemoteSessions()
            localController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            setActiveConversationState(conversationId = null)
            _activeParentConversationId.value = null
            _activeParentConversationTitle.value = null
            _activeAttachments.value = emptyList()
            _composerNotice.value = null
            _pendingHandoffFollowUp.value = null
            _dismissedQuotaGuardKey.value = null
            mindMemoryCoordinator.clearStackedSkills()
            setActiveDraftState("")
            _runtimeAwake.value = false
        },
        onWorkspaceRestored = {
            app.syncPersonasToWorkspace()
            app.syncMcpConfig()
            refreshAllData()
            mindMemoryCoordinator.refreshPersonasSync()
            mindMemoryCoordinator.syncSkillsList()
            mcpDiagnosticsCoordinator.refreshMcpServersSync()
            ReminderScheduler.rescheduleAllPending(app, reminderStore)
            RoutineScheduler.rescheduleAllEnabled(app, routineStore)
            ntfySubscriber.syncWithPreferences()
            _conversations.value.size
        },
        emitNotice = { scope, msg, sev -> noticeChannel.emit(scope, msg, sev) },
        sshKeyVaultProvider = sshKeyVaultProvider,
        backupManagerProvider = backupManagerProvider,
        mcpServerStore = mcpServerStore,
        mcpSecretVaultProvider = { mcpSecretVault },
    )

    private val routinePushCoordinator: RoutineAndPushCoordinator = RoutineAndPushCoordinator(
        app = app,
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        routineStore = routineStore,
        preferences = preferences,
        runtimeManager = runtimeManager,
        onNavigateToChatConversation = { convId ->
            setCurrentTabState(AgyntTab.CHAT)
            openConversation(convId)
        },
        onStartNewChatWithPrompt = { prompt ->
            setCurrentTabState(AgyntTab.CHAT)
            startNewConversation(prompt)
        },
        onPendingUndoAction = { action -> _pendingUndoAction.value = action },
        permissionRuleStore = permissionRuleStore,
        phoneToolRegistryProvider = { app.phoneToolRegistry },
        onPermissionRulesChanged = { mcpDiagnosticsCoordinator.refreshPermissionRulesSync() },
        emitNotice = { scope, msg, sev -> noticeChannel.emit(scope, msg, sev) },
        sshKeyVaultProvider = sshKeyVaultProvider,
        ntfySubscriberProvider = { ntfySubscriber },
    )

    private val mcpDiagnosticsCoordinator: McpAndDiagnosticsCoordinator = McpAndDiagnosticsCoordinator(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        mcpServerStore = mcpServerStore,
        permissionRuleStore = permissionRuleStore,
        mcpConnectionTester = mcpConnectionTester,
        runtimeManager = runtimeManager,
        awaitMcpInit = { app.mcpInitJob.join() },
        syncMcpConfig = { removed -> app.syncMcpConfig(removedNames = removed) },
        isRuntimeAwake = { _runtimeAwake.value },
        disconnectLocalRuntime = {
            idleReaper.cancel()
            cancelActionGuardsIfInitialized()
            localController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            _runtimeAwake.value = false
        },
        sessionStateProvider = { sessionState.value },
        bootstrapStateProvider = { bootstrapState.value },
        bootstrapLogsProvider = { bootstrapLogs.value },
        emitNotice = { scope, msg, sev -> noticeChannel.emit(scope, msg, sev) },
        mcpSecretVaultProvider = { mcpSecretVault },
        systemDoctorProvider = { systemDoctor },
    )

    private val detachedTurnCoordinator: DetachedSshTurnCoordinator = DetachedSshTurnCoordinator(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        sshClient = sshClient,
        conversationStore = conversationStore,
        persistenceScheduler = persistenceScheduler,
        loadAuthForHost = { host -> hostProjectsCoordinator.loadAuthForHost(host) },
        isActiveConversation = { convId -> _activeConversationId.value == convId },
        readSessionState = { _sessionState.value },
        writeSessionState = { next -> _sessionState.value = next },
        writeChatRecoveryState = { rec -> _chatRecoveryState.value = rec },
        onClearDraftAfterDispatch = { convId, prompt -> clearDraftAfterDispatch(convId, prompt) },
        onPreserveDraftOnFailure = { convId, prompt -> preserveDraftOnFailure(convId, prompt) },
        onUpdateHandoffCardStatus = { convId, status -> localController.updateHandoffCardStatus(convId, status) },
        onShouldDistill = { convId -> preferences.autoDistillProjectSessions.value && _activeConversationId.value == convId },
        onDistillSession = { distillActiveSessionToDailyLog(silent = true) },
        onRefreshAfterHandoff = { refreshAllData() },
        onBackgroundHandoffCompleted = { convId, targetLabel, status, state ->
            orchestrationCoordinator.notifyParentOfChildTransition(
                childConversationId = convId,
                targetLabel = targetLabel,
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                status = status,
                state = state,
            )
        },
    )

    // Exposed coordinator StateFlows
    val remoteHosts: StateFlow<List<RemoteHostRecord>> = hostProjectsCoordinator.remoteHosts
    val pinnedProjects: StateFlow<List<PinnedProjectRecord>> = hostProjectsCoordinator.pinnedProjects
    val hostLatenciesMs: StateFlow<Map<String, Long>> = hostProjectsCoordinator.hostLatenciesMs
    val probeInProgress: StateFlow<Boolean> = hostProjectsCoordinator.probeInProgress
    val probeProgress: StateFlow<SshProbeProgress> = hostProjectsCoordinator.probeProgress
    val lastProbeResult: StateFlow<SshProbeResult?> = hostProjectsCoordinator.lastProbeResult
    val pendingTofuFingerprint: StateFlow<Pair<String, String>?> = hostProjectsCoordinator.pendingTofuFingerprint
    val pendingHostDraft: StateFlow<HostDraftRequest?> = hostProjectsCoordinator.pendingHostDraft
    val generatedHostKeypair: StateFlow<GeneratedSshKeypair?> = hostProjectsCoordinator.generatedHostKeypair
    val browsingHost: StateFlow<RemoteHostRecord?> = hostProjectsCoordinator.browsingHost
    val browsingPath: StateFlow<String> = hostProjectsCoordinator.browsingPath
    val browsingEntries: StateFlow<List<RemoteDirEntry>> = hostProjectsCoordinator.browsingEntries
    val browsingLoading: StateFlow<Boolean> = hostProjectsCoordinator.browsingLoading
    val browsingError: StateFlow<String?> = hostProjectsCoordinator.browsingError
    val remoteDiffState: StateFlow<DiffUiState> = hostProjectsCoordinator.remoteDiffState
    val remoteDiffActionBusyPath: StateFlow<String?> = hostProjectsCoordinator.remoteDiffActionBusyPath

    private val _batchDiffReviewState = MutableStateFlow<BatchDiffReviewUiState?>(null)
    val batchDiffReviewState: StateFlow<BatchDiffReviewUiState?> = _batchDiffReviewState.asStateFlow()
    private var batchDiffFetchJob: Job? = null
    val remoteFiles: StateFlow<List<String>> = hostProjectsCoordinator.remoteFiles
    val remoteFilesLoading: StateFlow<Boolean> = hostProjectsCoordinator.remoteFilesLoading
    val remoteFilesError: StateFlow<String?> = hostProjectsCoordinator.remoteFilesError

    val memoryFiles: StateFlow<List<MemoryFileEntry>> = mindMemoryCoordinator.memoryFiles
    val memorySearchResults: StateFlow<List<MemorySearchHit>> = mindMemoryCoordinator.memorySearchResults
    val projectMemoryEnabled: StateFlow<Boolean> = mindMemoryCoordinator.projectMemoryEnabled
    val projectMemorySelectedFiles: StateFlow<Set<String>> = mindMemoryCoordinator.projectMemorySelectedFiles
    val projectMemoryAvailableFiles: StateFlow<List<MemoryBriefFileSummary>> = mindMemoryCoordinator.projectMemoryAvailableFiles
    val projectMemoryBrief: StateFlow<CompiledMemoryBrief> = mindMemoryCoordinator.projectMemoryBrief
    val isDistillingSession: StateFlow<Boolean> = mindMemoryCoordinator.isDistillingSession
    val pendingMemoryFacts: StateFlow<List<PendingMemoryFact>> = mindMemoryCoordinator.pendingMemoryFacts
    val consolidationState: StateFlow<us.snakepit.agynt.memory.MemoryConsolidationState> = mindMemoryCoordinator.consolidationState
    val memoryZipExporting: StateFlow<Boolean> = mindMemoryCoordinator.memoryZipExporting
    val memoryZipImporting: StateFlow<Boolean> = mindMemoryCoordinator.memoryZipImporting
    val memoryEditorState: StateFlow<MemoryEditorState> = mindMemoryCoordinator.memoryEditorState
    val zipImportPreviewState: StateFlow<ZipImportPreviewState> = mindMemoryCoordinator.zipImportPreviewState
    val skills: StateFlow<List<SkillEntry>> = mindMemoryCoordinator.skills
    val stackedSkills: StateFlow<List<SkillEntry>> = mindMemoryCoordinator.stackedSkills
    val skillImporting: StateFlow<Boolean> = mindMemoryCoordinator.skillImporting
    val personas: StateFlow<List<PersonaRecord>> = mindMemoryCoordinator.personas
    val activePersonaSlug: StateFlow<String> = mindMemoryCoordinator.activePersonaSlug

    private val _promptSnippets = MutableStateFlow<List<PromptSnippetRecord>>(emptyList())
    val promptSnippets: StateFlow<List<PromptSnippetRecord>> = _promptSnippets.asStateFlow()

    private val _personaModelWarning = MutableStateFlow<PersonaModelWarning?>(null)
    val personaModelWarning: StateFlow<PersonaModelWarning?> = _personaModelWarning.asStateFlow()

    private val _modelCatalog = MutableStateFlow(PersonaModelCatalogState())
    val modelCatalog: StateFlow<PersonaModelCatalogState> = _modelCatalog.asStateFlow()

    private fun refreshCachedModelCatalogFromPrefs() {
        val cached = PersonaModelCatalogState.decodeChoices(preferences.cachedModelOptionsJson.value)
        _modelCatalog.update { it.copy(cachedChoices = cached) }
    }

    private fun updateModelCatalogFromConfigOptions(configOptions: List<ConfigOption>) {
        val liveChoices = PersonaModelCatalogState.extractModelChoices(configOptions)
        if (liveChoices.isNotEmpty()) {
            val encoded = PersonaModelCatalogState.encodeChoices(liveChoices)
            if (encoded != preferences.cachedModelOptionsJson.value) {
                preferences.saveCachedModelOptions(encoded)
            }
            _modelCatalog.value = PersonaModelCatalogState(
                liveChoices = liveChoices,
                cachedChoices = liveChoices,
            )
        }
    }

    private fun buildPromptVariableContext(
        persona: PersonaRecord,
        overrideModelId: String? = null,
    ): PromptVariableContext {
        val catalog = _modelCatalog.value
        val activeModelOpt = _sessionState.value.configOptions.firstOrNull {
            it.id.equals("model", ignoreCase = true) || it.category.equals("model", ignoreCase = true)
        }
        val resolvedModelId = overrideModelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: persona.defaultModelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeModelOpt?.currentValue?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedModelName = resolvedModelId?.let { id ->
            activeModelOpt?.options?.firstOrNull { it.value == id }?.name
                ?: catalog.resolveDisplayName(id)
        }
        return PromptVariableContext.forPersona(
            persona = persona,
            activeModelId = resolvedModelId,
            activeModelName = resolvedModelName,
        )
    }

    fun dismissPersonaModelWarning() {
        _personaModelWarning.value = null
    }

    val backupUiState: StateFlow<BackupUiState> = backupCoordinator.backupUiState
    val externalImportState: StateFlow<ExternalImportUiState> = backupCoordinator.externalImportState
    val backupSoulRestoreCount: StateFlow<Int> = backupCoordinator.backupSoulRestoreCount

    val routines: StateFlow<List<RoutineRecord>> = routinePushCoordinator.routines
    val routineRunCounts: StateFlow<Map<String, Int>> = routinePushCoordinator.routineRunCounts
    val activeRoutineRuns: StateFlow<List<RoutineRunRecord>> = routinePushCoordinator.activeRoutineRuns
    val runningRoutineIds: StateFlow<Set<String>> = routinePushCoordinator.runningRoutineIds
    val inboxItems: StateFlow<List<InboxItemRecord>> = routinePushCoordinator.inboxItems
    val stagedActionsByInboxItem: StateFlow<Map<String, List<StagedActionRecord>>> =
        routinePushCoordinator.stagedActionsByInboxItem
    val executingStagedActionIds: StateFlow<Set<String>> = routinePushCoordinator.executingStagedActionIds
    val unreadInboxCount: StateFlow<Int> = routinePushCoordinator.unreadInboxCount
    val quotaSnapshot: StateFlow<AgyQuotaSnapshot?> = routinePushCoordinator.quotaSnapshot
    val quotaRefreshing: StateFlow<Boolean> = routinePushCoordinator.quotaRefreshing
    val hasNtfyToken: StateFlow<Boolean> = routinePushCoordinator.hasNtfyToken
    val detectedPushDistributor: StateFlow<UnifiedPushDistributor?> = routinePushCoordinator.detectedPushDistributor

    val permissionRules: StateFlow<List<PermissionRuleRecord>> = mcpDiagnosticsCoordinator.permissionRules
    val mcpServers: StateFlow<List<McpServerRecord>> = mcpDiagnosticsCoordinator.mcpServers
    val mcpConfigDirty: StateFlow<Boolean> = mcpDiagnosticsCoordinator.mcpConfigDirty
    val mcpTestInProgress: StateFlow<Boolean> = mcpDiagnosticsCoordinator.mcpTestInProgress
    val mcpTestResult: StateFlow<McpTestResult?> = mcpDiagnosticsCoordinator.mcpTestResult
    val doctorReport: StateFlow<DoctorReport?> = mcpDiagnosticsCoordinator.doctorReport
    val doctorRunning: StateFlow<Boolean> = mcpDiagnosticsCoordinator.doctorRunning
    val updatingAgyCli: StateFlow<Boolean> = mcpDiagnosticsCoordinator.updatingAgyCli
    val pruningBackups: StateFlow<Boolean> = mcpDiagnosticsCoordinator.pruningBackups
    val compactingConversations: StateFlow<Boolean> = mcpDiagnosticsCoordinator.compactingConversations

    // ── SavedStateHandle Synchronization Helpers ─────────────────────────────

    private fun setCurrentTabState(tab: AgyntTab) {
        _currentTab.value = tab
        savedStateHandle[STATE_SELECTED_TAB] = tab.name
    }

    private fun setMindSectionState(section: MindSection) {
        _selectedMindSection.value = section
        savedStateHandle[STATE_SELECTED_MIND_SECTION] = section.name
    }

    private fun setActiveConversationState(
        conversationId: String?,
        mode: String = _activeConversationMode.value,
        hostId: String? = _activeHostId.value,
        hostLabel: String? = _activeHostLabel.value,
        workspacePath: String? = _activeWorkspacePath.value,
        attachMode: RemoteAttachMode = _activeAttachMode.value,
    ) {
        if (conversationId != _activeConversationId.value) {
            _personaModelWarning.value = null
        }
        _activeConversationId.value = conversationId
        _activeConversationMode.value = mode
        _activeHostId.value = hostId
        _activeHostLabel.value = hostLabel
        _activeWorkspacePath.value = workspacePath
        _activeAttachMode.value = attachMode

        savedStateHandle[STATE_ACTIVE_CONVERSATION_ID] = conversationId
        savedStateHandle[STATE_ACTIVE_CONVERSATION_MODE] = mode
        savedStateHandle[STATE_ACTIVE_HOST_ID] = hostId
        savedStateHandle[STATE_ACTIVE_HOST_LABEL] = hostLabel
        savedStateHandle[STATE_ACTIVE_WORKSPACE_PATH] = workspacePath
        savedStateHandle[STATE_ACTIVE_ATTACH_MODE] = attachMode.storageValue
        refreshActiveTurnLedger(conversationId)
    }

    private fun refreshActiveTurnLedger(conversationId: String? = _activeConversationId.value) {
        if (conversationId.isNullOrBlank()) {
            _activeConversationReceipts.value = emptyList()
            _activeConversationCheckpoints.value = emptyList()
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val receipts = runCatching {
                turnActionLedgerStore.listReceiptsForConversation(conversationId)
            }.getOrDefault(emptyList())
            val checkpoints = runCatching {
                turnActionLedgerStore.listCheckpointsForConversation(conversationId)
            }.getOrDefault(emptyList())
            if (_activeConversationId.value == conversationId) {
                _activeConversationReceipts.value = receipts
                _activeConversationCheckpoints.value = checkpoints
            }
        }
    }

    private fun setActiveDraftState(text: String) {
        _activeDraft.value = text
        savedStateHandle[STATE_ACTIVE_DRAFT] = text
    }

    private fun setPendingShareState(payload: PendingSharePayload?) {
        _pendingShare.value = payload
        savedStateHandle[STATE_PENDING_SHARE_ID] = payload?.shareId
    }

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
        if (remoteTransportFactory != null) {
            orchestrationCoordinator.remoteTransportFactory = remoteTransportFactory
        }
        if (cloudTransportFactory != null) {
            orchestrationCoordinator.cloudTransportFactory = cloudTransportFactory
        }
        orchestrationCoordinator.attachUiBridge(orchestrationUiBridge)
        app.onInboxChanged = {
            viewModelScope.launch(ioDispatcher) {
                routinePushCoordinator.refreshRoutineDataSync()
            }
        }
        app.onPushStateChanged = {
            routinePushCoordinator.refreshPushDistributor()
        }
        app.onBackupSyncFinished = {
            viewModelScope.launch(ioDispatcher) { backupCoordinator.refreshBackupState() }
        }
        app.onSideEffectRecorded = { convId ->
            if (convId == _activeConversationId.value) {
                refreshActiveTurnLedger(convId)
            }
        }
        app.onStopActiveSession = {
            cancelTurn()
            if (voiceEngine.state.value.isActive) {
                stopVoiceMode()
            }
        }
        app.onVoiceCockpitMediaAction = { action ->
            handleVoiceCockpitMediaAction(action)
        }
        app.onVoiceCockpitTimeout = {
            stopVoiceMode()
        }
        app.onResolveAcpPermission = { conversationId, requestId, decision, isRemoteHandoff ->
            resolveAcpPermissionFromNotification(
                conversationId = conversationId,
                requestId = requestId,
                decision = decision,
                isRemoteHandoff = isRemoteHandoff,
            )
        }
        app.onDispatchInlineReply = { conversationId, _, replyText ->
            dispatchInlineReplyFromNotification(
                conversationId = conversationId,
                replyText = replyText,
            )
        }
        app.onRoutineFinished = { routineId, title, status, summary ->
            routinePushCoordinator.markRoutineFinished(routineId)
            viewModelScope.launch(ioDispatcher) {
                routinePushCoordinator.refreshRoutineDataSync()
                _conversations.value = conversationStore.listConversations(null)
                rerunActiveChatSearch()
                refreshRemoteData()
            }
            val msg = when (status) {
                "ok" -> "$title finished."
                "silent" -> "$title ran: nothing urgent ([SILENT])."
                "cancelled" -> "$title stopped."
                "skipped_constraints" -> "$title skipped (Wi-Fi/charging required)."
                "deferred_quota" -> "$title deferred until quota resets."
                else -> "$title failed: ${summary.take(120)}"
            }
            val sev = when (status) {
                "ok", "silent" -> NoticeSeverity.SUCCESS
                "cancelled", "deferred_quota", "skipped_constraints" -> NoticeSeverity.INFO
                else -> NoticeSeverity.ERROR
            }
            if (_currentTab.value == AgyntTab.MIND) {
                noticeChannel.emit(NoticeScope.MIND, msg, sev)
            } else if (status != "ok" && status != "silent" && status != "cancelled") {
                noticeChannel.emit(NoticeScope.MIND, msg, sev)
            }
        }
        app.onQuotaQueueChanged = { convId ->
            viewModelScope.launch(Dispatchers.IO) {
                refreshQueuedPromptListsSync()
                routinePushCoordinator.refreshRoutineDataSync(refreshWidgets = false)
                refreshConversationLists()
                if (convId != null && convId == _activeConversationId.value) {
                    val st = _sessionState.value
                    val isBusy = st.status == "streaming" || st.status == "connecting" || st.status == "awaiting_approval"
                    if (!isBusy) {
                        val rec = conversationStore.getConversation(convId)
                        val msgs = conversationStore.loadMessages(convId)
                        if (rec != null) {
                            withContext(Dispatchers.Main.immediate) {
                                currentController().restoreCachedView(rec.acpSessionId, rec.title, msgs)
                                _sessionState.value = currentController().state.value
                            }
                        }
                    }
                }
            }
        }

        viewModelScope.launch(ioDispatcher) {
            actionGuardBroker.pendingGuard.collect { guard ->
                _pendingActionGuard.value = guard
            }
        }
        viewModelScope.launch(ioDispatcher) {
            _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
        }
        viewModelScope.launch {
            var syncedVoicePrefs = false
            isPreferencesLoaded.collect { loaded ->
                if (loaded && !syncedVoicePrefs) {
                    syncedVoicePrefs = true
                    voiceEngine.syncPersistedPreferences(
                        speed = preferences.voiceSpeed.value,
                        voiceId = preferences.voiceId.value,
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(
                preferences.cachedQuotaJson,
                preferences.cachedQuotaFetchedAt,
            ) { raw, fetchedAt ->
                raw?.let { AgyQuotaParser.parse(it, fetchedAt) }
            }
                .flowOn(defaultDispatcher)
                .collect { parsed ->
                    routinePushCoordinator.updateQuotaSnapshot(parsed)
                }
        }
        viewModelScope.launch {
            combine(
                combine(
                    quotaSnapshot,
                    _sessionState,
                    _activeConversationId,
                    activePersonaSlug,
                    _interceptedQuotaPrompt,
                ) { snapshot, st, activeId, personaSlug, intercepted ->
                    val convModel = activeId?.let { id -> _conversations.value.firstOrNull { it.conversationId == id }?.modelId }
                    val personaModel = personas.value.firstOrNull { it.slug == personaSlug }?.defaultModelId
                    activeId to QuotaPolicyEngine.evaluatePreFlightGuard(
                        snapshot = snapshot,
                        configOptions = st.configOptions,
                        fallbackModelId = convModel ?: personaModel,
                        nowMs = System.currentTimeMillis(),
                        interceptedPrompt = intercepted,
                    )
                },
                _dismissedQuotaGuardKey,
            ) { (activeId, guardState), dismissedKey ->
                if (guardState == null) {
                    null
                } else {
                    val currentKey = QuotaGuardDismissalKey(
                        conversationId = activeId,
                        bucketFamily = guardState.activeFamily,
                        resetTimeIso = guardState.activeBucket.resetTimeIso,
                    )
                    if (dismissedKey == currentKey && guardState.interceptedPrompt == null) {
                        null
                    } else {
                        guardState
                    }
                }
            }.collect { guardState ->
                _preFlightQuotaGuard.value = guardState
            }
        }

        viewModelScope.launch {
            activeConversationId.collect { convId ->
                app.isInteractiveChatActive = convId != null
                _isWaitingForNetwork.value = false
                _editingOfflineQueuedPromptId.value = null
                _pendingHandoffFollowUp.value = null
                if (convId != null) {
                    triggerOfflineQueueDrainIfReady()
                }
            }
        }
        viewModelScope.launch {
            app.networkMonitor.validatedOnlineEvents.collect { status ->
                if (!status.isOnline) return@collect
                val activeId = _activeConversationId.value
                if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                    _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT &&
                    activeId != null
                ) {
                    val transportState = remoteSessionPool.get(activeId)?.controller?.state?.value?.transportState
                    val needsReconnect = _isWaitingForNetwork.value ||
                        transportState is TransportState.Error ||
                        transportState is TransportState.Disconnected
                    if (needsReconnect && !_isReconnecting.value) {
                        _isWaitingForNetwork.value = false
                        reconnectRemoteOverride?.invoke() ?: reconnectRemote()
                    }
                }
                triggerOfflineQueueDrainIfReady()
            }
        }
        viewModelScope.launch {
            refreshAllData()
            hydrateRestoredProcessDeathState()
        }
        viewModelScope.launch(ioDispatcher) {
            _uiRecipes.value = runCatching { uiRecipeStore.listRecipes() }.getOrDefault(emptyList())
        }
        viewModelScope.launch {
            AgyntAccessibilityService.completedRecordingDraft.collect { draft ->
                if (draft != null) {
                    val consumed = AgyntAccessibilityService.consumeCompletedRecordingDraft() ?: draft
                    _editingUiRecipe.value = consumed
                    selectTab(AgyntTab.MIND)
                    selectMindSection(MindSection.TOOLS)
                }
            }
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
            val baseFlow = combine(
                _sessionState,
                pendingActionGuard,
                foregroundTracker.isInForeground,
                us.snakepit.agynt.accessibility.AgyntAccessibilityService.isOverlayShowing,
                _runningCloudConversationId,
            ) { st, guard, inForeground, overlayShowing, runningCloudId ->
                GuardNotificationState(
                    session = st,
                    guard = guard,
                    inForeground = inForeground,
                    overlayShowing = overlayShowing,
                    runningCloudConversationId = runningCloudId,
                )
            }
            combine(
                baseFlow,
                _voiceSupervisionRevision,
                voiceEngine.state,
            ) { guardState, _, voiceSt ->
                guardState to voiceSt
            }
                .collect { (guardState, voiceSt) ->
                    val (st, guard, inForeground, _, runningCloudId) = guardState
                    val activeId = _activeConversationId.value
                    val queueItems = syncVoiceSupervisionQueue(
                        activeId = activeId,
                        sessionState = st,
                        guard = guard,
                    )
                    val activeQueuedApproval = queueItems.firstOrNull()
                    val needsApproval = guard != null || st.status == "awaiting_approval" || activeQueuedApproval != null
                    val foregroundBusy = guard != null || st.status == "awaiting_approval" || st.status == "streaming" || st.status == "connecting"
                    val cloudBackgroundBusy = runningCloudId != null
                    val busy = foregroundBusy || cloudBackgroundBusy
                    val hasInlineFallback = (guard != null && !inForeground) ||
                        (guard == null && st.pendingPermission != null && !inForeground)

                    if (voiceSt.isActive) {
                        val lastAssistant = st.items.lastOrNull { it is TimelineItem.AssistantMessage } as? TimelineItem.AssistantMessage
                        val activeApprovalPrompt = activeQueuedApproval?.let {
                            VoiceSupervisionQueue.formatSpokenApprovalPrompt(it)
                        }
                        when (
                            val action = VoiceTurnCoordinator.resolve(
                                status = st.status,
                                needsApproval = needsApproval,
                                wasStreamingForVoice = wasStreamingForVoice,
                                isEngineProcessing = voiceSt.phase == VoiceModePhase.PROCESSING,
                                lastAssistantId = lastAssistant?.id,
                                lastAssistantText = lastAssistant?.text,
                                lastSpokenMessageId = lastSpokenMessageId,
                                activeApprovalKey = activeQueuedApproval?.key,
                                activeApprovalPrompt = activeApprovalPrompt,
                                lastSpokenApprovalKey = lastSpokenApprovalKey,
                            )
                        ) {
                            is VoiceTurnAction.SpeakApproval -> {
                                lastSpokenApprovalKey = action.approvalKey
                                voiceEngine.setWorkingHint(action.hint)
                                voiceEngine.speak(action.spokenPrompt)
                                if (activeQueuedApproval != null && activeQueuedApproval.requiresOnScreenConfirmation) {
                                    postOnScreenConfirmationNotification(activeQueuedApproval)
                                }
                            }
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
                        lastSpokenApprovalKey = null
                    }

                    val voiceCockpitActive = voiceSt.isActive && voiceSt.screenOffCockpitEnabled
                    if (voiceCockpitActive || (busy && preferences.keepaliveEnabled.value) || hasInlineFallback) {
                        idleReaper.markBusy()
                    } else {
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

                    val isTurnActive = st.status == "streaming" || st.status == "connecting" || st.status == "awaiting_approval"
                    if (wasTurnActiveForQuota && st.status == "idle") {
                        wasTurnActiveForQuota = false
                        viewModelScope.launch(ioDispatcher) {
                            QuotaSyncCoordinator.refreshIfEligible(app, force = false)
                        }
                    } else if (isTurnActive) {
                        wasTurnActiveForQuota = true
                    } else if (st.status == "error") {
                        wasTurnActiveForQuota = false
                    }
                }
        }
        viewModelScope.launch {
            val sessionNotificationFlow = _sessionState
                .map { st ->
                    SessionNotificationSnapshot(
                        status = st.status,
                        title = st.title,
                        pendingPermission = st.pendingPermission,
                    )
                }
                .distinctUntilChanged()
            val voiceNotificationFlow = voiceEngine.state
                .map { voiceSt ->
                    val topApproval = voiceSt.approvalQueue.firstOrNull()
                    VoiceNotificationSnapshot(
                        voiceCockpitActive = voiceSt.isActive && voiceSt.screenOffCockpitEnabled,
                        voiceMicMuted = voiceSt.micMuted,
                        voiceAudioRouteLabel = voiceSt.audioRouteLabel,
                        voiceScopeLabel = voiceSt.sessionScopeLabel,
                        activeQueuedApprovalKey = topApproval?.key,
                        activeQueuedApprovalLabel = topApproval?.sessionLabel,
                    )
                }
                .distinctUntilChanged()
            val sessionAndUiFlow = combine(
                sessionNotificationFlow,
                pendingActionGuard,
                foregroundTracker.isInForeground,
                _runningCloudConversationId,
            ) { session, guard, inForeground, runningCloudId ->
                SessionAndUiNotificationInputs(
                    session = session,
                    guard = guard,
                    inForeground = inForeground,
                    runningCloudConversationId = runningCloudId,
                )
            }
            combine(
                sessionAndUiFlow,
                _activeConversationId,
                preferences.keepaliveEnabled,
                voiceNotificationFlow,
            ) { inputs, activeId, keepaliveEnabled, voice ->
                val cloudSessionTitle = inputs.runningCloudConversationId?.let { cloudId ->
                    remoteSessionPool.get(cloudId)?.controller?.state?.value?.title
                        ?.takeIf { it.isNotBlank() }
                }
                OngoingNotificationKey(
                    sessionStatus = inputs.session.status,
                    sessionTitle = inputs.session.title,
                    pendingPermission = inputs.session.pendingPermission,
                    guard = inputs.guard,
                    inForeground = inputs.inForeground,
                    runningCloudConversationId = inputs.runningCloudConversationId,
                    activeConversationId = activeId,
                    cloudSessionTitle = cloudSessionTitle,
                    keepaliveEnabled = keepaliveEnabled,
                    voiceCockpitActive = voice.voiceCockpitActive,
                    voiceMicMuted = voice.voiceMicMuted,
                    voiceAudioRouteLabel = voice.voiceAudioRouteLabel,
                    voiceScopeLabel = voice.voiceScopeLabel,
                    activeQueuedApprovalKey = voice.activeQueuedApprovalKey,
                    activeQueuedApprovalLabel = voice.activeQueuedApprovalLabel,
                )
            }
                .distinctUntilChanged()
                .collect { key ->
                    val needsApproval = key.guard != null ||
                        key.sessionStatus == "awaiting_approval" ||
                        key.activeQueuedApprovalKey != null
                    val foregroundBusy = key.guard != null ||
                        key.sessionStatus == "awaiting_approval" ||
                        key.sessionStatus == "streaming" ||
                        key.sessionStatus == "connecting"
                    val cloudBackgroundBusy = key.runningCloudConversationId != null
                    val busy = foregroundBusy || cloudBackgroundBusy
                    val inlineFallback = if (key.guard != null && !key.inForeground) {
                        us.snakepit.agynt.service.InlineActionGuardPrompt(
                            requestId = key.guard.requestId,
                            headline = key.guard.headline,
                            summary = key.guard.summary,
                            isSensitive = key.guard.isSensitive,
                        )
                    } else {
                        null
                    }
                    val inlineAcpFallback = if (key.guard == null && key.pendingPermission != null && !key.inForeground) {
                        val perm = key.pendingPermission
                        us.snakepit.agynt.service.InlineAcpPermissionPrompt(
                            conversationId = key.activeConversationId.orEmpty(),
                            requestId = perm.requestId,
                            sessionLabel = key.sessionTitle.ifBlank { "Agynt" },
                            toolTitle = SecretRedactor.redact(perm.title),
                            commandPreview = SecretRedactor.redact(perm.summary),
                            isRemoteHandoff = false,
                            isRedacted = true,
                        )
                    } else {
                        null
                    }

                    app.isSessionActive = busy || key.voiceCockpitActive
                    if (key.voiceCockpitActive || (busy && key.keepaliveEnabled)) {
                        val notifTitle = when {
                            key.voiceCockpitActive -> key.voiceScopeLabel.ifBlank { "Agynt Voice Cockpit" }
                            !foregroundBusy && cloudBackgroundBusy -> key.cloudSessionTitle ?: "Cloud Agent"
                            else -> key.sessionTitle.ifBlank { "Agynt" }
                        }
                        val notifSubtitle = when {
                            key.activeQueuedApprovalLabel != null -> "Waiting for approval · ${key.activeQueuedApprovalLabel}"
                            needsApproval -> "Waiting for your approval"
                            key.voiceCockpitActive && key.voiceMicMuted -> "Voice Cockpit · Microphone muted"
                            key.voiceCockpitActive -> "Voice Cockpit · Listening (${key.voiceAudioRouteLabel})"
                            !foregroundBusy && cloudBackgroundBusy -> "Working in Cloud..."
                            else -> "Working..."
                        }
                        val notifConvId = if (!foregroundBusy && cloudBackgroundBusy) {
                            key.runningCloudConversationId
                        } else {
                            key.activeConversationId
                        }
                        AgyntSessionService.startOrUpdate(
                            context = app,
                            title = notifTitle,
                            subtitle = notifSubtitle,
                            needsAttention = needsApproval,
                            inlineGuard = inlineFallback,
                            inlineAcpPermission = inlineAcpFallback,
                            conversationId = notifConvId,
                            voiceCockpitActive = key.voiceCockpitActive,
                            voiceMicMuted = key.voiceMicMuted,
                            voiceScopeLabel = key.voiceScopeLabel,
                        )
                    } else if (inlineFallback != null || inlineAcpFallback != null) {
                        val fallbackNotif = us.snakepit.agynt.service.AgyntNotifications.buildOngoingNotification(
                            context = app,
                            title = key.sessionTitle.ifBlank { "Agynt" },
                            subtitle = "Waiting for your approval",
                            needsAttention = true,
                            inlineGuard = inlineFallback,
                            inlineAcpPermission = inlineAcpFallback,
                            conversationId = key.activeConversationId,
                        )
                        us.snakepit.agynt.service.AgyntNotifications.safeNotify(
                            app,
                            us.snakepit.agynt.service.AgyntNotifications.NOTIF_ID_ONGOING,
                            fallbackNotif,
                        )
                    } else {
                        AgyntSessionService.stop(app)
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
        viewModelScope.launch {
            combine(
                bootstrapState,
                hasCompletedPersonalization,
                _returningUserCheckComplete,
                _splashTimedOut,
                isPreferencesLoaded,
            ) { bs, personalized, returningDone, timedOut, prefsLoaded ->
                LaunchGateInputs(bs, personalized, returningDone, timedOut, prefsLoaded)
            }.collect { (bs, personalized, returningDone, timedOut, prefsLoaded) ->
                val next = LaunchGate.resolveScreen(
                    bootstrapState = bs,
                    hasCompletedPersonalization = personalized,
                    returningUserCheckComplete = returningDone,
                    hasExitedInitialSplash = _hasExitedInitialSplash.value,
                    preferencesLoaded = prefsLoaded,
                )
                if (next != LaunchScreen.SPLASH) {
                    _hasExitedInitialSplash.value = true
                    splashTimeoutJob?.cancel()
                    splashTimeoutJob = null
                }
                _launchScreen.value = next
                _keepSplashOnScreen.value = LaunchGate.shouldKeepSystemSplashOnScreen(next, timedOut)
            }
        }
        if (_launchScreen.value == LaunchScreen.SPLASH) {
            splashTimeoutJob = viewModelScope.launch {
                delay(LaunchGate.SPLASH_KEEP_ON_SCREEN_TIMEOUT_MS)
                if (_launchScreen.value == LaunchScreen.SPLASH) {
                    _splashTimedOut.value = true
                }
            }
        }
        initializeOnLaunch()
    }

    private suspend fun hydrateRestoredProcessDeathState() {
        val convId = restoredConversationId
        if (convId != null && _activeConversationId.value == convId && _sessionState.value.items.isEmpty()) {
            val (record, messages, draft) = withContext(ioDispatcher) {
                Triple(
                    conversationStore.getConversation(convId),
                    conversationStore.loadMessages(convId),
                    conversationStore.loadComposerDraft(convId),
                )
            }
            if (_activeConversationId.value == convId) {
                if (record == null) {
                    setActiveConversationState(conversationId = null)
                } else {
                    if (_activeDraft.value.isEmpty() && draft.text.isNotEmpty()) {
                        setActiveDraftState(draft.text)
                    }
                    if (_activeAttachments.value.isEmpty() && draft.attachments.isNotEmpty()) {
                        _activeAttachments.value = draft.attachments
                    }
                    when (record.mode) {
                        ConversationRecord.MODE_PROJECT_SSH -> {
                            val host = record.hostId?.let { id -> withContext(ioDispatcher) { remoteHostStore.getHost(id) } }
                            mindMemoryCoordinator.setProjectMemoryEnabled(host?.shareMemoryByDefault ?: true)
                            mindMemoryCoordinator.refreshProjectMemoryBrief()
                            setActiveConversationState(
                                conversationId = record.conversationId,
                                mode = record.mode,
                                hostId = host?.hostId ?: record.hostId,
                                hostLabel = host?.label ?: restoredHostLabel ?: "Remote",
                                workspacePath = record.workspacePath,
                                attachMode = restoredAttachMode,
                            )
                            _sessionState.value = SessionUiState(
                                sessionId = record.acpSessionId,
                                target = ExecutionTarget.RemoteSsh(
                                    hostId = host?.hostId ?: record.hostId.orEmpty(),
                                    workspacePath = record.workspacePath,
                                    attachMode = restoredAttachMode,
                                ),
                                title = record.title,
                                items = messages,
                            )
                        }
                        ConversationRecord.MODE_PROJECT_CLOUD -> {
                            mindMemoryCoordinator.setProjectMemoryEnabled(preferences.cloudShareMemoryByDefault.value)
                            mindMemoryCoordinator.refreshProjectMemoryBrief()
                            setActiveConversationState(
                                conversationId = record.conversationId,
                                mode = record.mode,
                                hostId = null,
                                hostLabel = record.workspacePath,
                                workspacePath = record.workspacePath,
                                attachMode = RemoteAttachMode.ACP_DIRECT,
                            )
                            _sessionState.value = SessionUiState(
                                sessionId = record.acpSessionId,
                                target = ExecutionTarget.CloudRemoteAgent(record.workspacePath.takeUnless { it == "default" }),
                                title = record.title,
                                items = messages,
                            )
                        }
                        else -> {
                            val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record.agentId ?: restoredPersonaSlug)
                            val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                            setActiveConversationState(
                                conversationId = record.conversationId,
                                mode = record.mode,
                                hostId = null,
                                hostLabel = null,
                                workspacePath = record.workspacePath,
                                attachMode = RemoteAttachMode.ACP_DIRECT,
                            )
                            ctrl.restoreCachedView(record.acpSessionId, record.title, messages)
                            _sessionState.value = ctrl.state.value
                        }
                    }
                }
            }
        }

        val shareId = restoredPendingShareId
        if (shareId != null && _pendingShare.value == null) {
            val savedShare = withContext(ioDispatcher) {
                shareInboxStore.listRecent(20).firstOrNull { it.shareId == shareId && !it.consumed && it.savedNotePath == null }
            }
            if (savedShare != null && _pendingShare.value == null) {
                _pendingShare.value = PendingSharePayload(
                    shareId = savedShare.shareId,
                    text = savedShare.textContent,
                    subject = savedShare.subject,
                    mimeType = savedShare.mimeType,
                    attachments = savedShare.attachments,
                )
            } else if (savedShare == null) {
                savedStateHandle[STATE_PENDING_SHARE_ID] = null
            }
        }

        if (restoredChatSearchQuery.isNotBlank()) {
            runChatSearch(restoredChatSearchQuery, _chatModeFilter.value)
        }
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
        setMindSectionState(section)
    }

    fun openMindSection(section: MindSection) {
        setMindSectionState(section)
        selectTab(AgyntTab.MIND)
    }

    fun selectTab(tab: AgyntTab) {
        setCurrentTabState(tab)
        if (tab == AgyntTab.MIND) {
            mindMemoryCoordinator.refreshMemoryFiles()
            mindMemoryCoordinator.refreshSkills()
            mindMemoryCoordinator.refreshPersonas()
            viewModelScope.launch(ioDispatcher) { mcpDiagnosticsCoordinator.refreshPermissionRulesSync() }
            routinePushCoordinator.refreshPushDistributor()
            viewModelScope.launch(ioDispatcher) {
                routinePushCoordinator.refreshRoutineDataSync()
                routinePushCoordinator.refreshNtfyTokenStatusSync()
                backupCoordinator.refreshBackupState()
            }
            viewModelScope.launch { runtimeManager.refreshReadyState() }
            mcpDiagnosticsCoordinator.refreshStorageUsageIfNeeded(force = false)
        } else if (tab == AgyntTab.PROJECTS) {
            viewModelScope.launch(ioDispatcher) { refreshRemoteData() }
        }
    }

    fun clearChatNotice() = noticeChannel.clear(NoticeScope.CHAT)
    fun clearProjectsNotice() = noticeChannel.clear(NoticeScope.PROJECTS)
    fun clearMindNotice() = noticeChannel.clear(NoticeScope.MIND)
    fun clearBackupNotice() = noticeChannel.clear(NoticeScope.BACKUP)

    // ── Share Sheet ──────────────────────────────────────────────────────────

    fun handleIncomingShare(payload: PendingSharePayload) {
        viewModelScope.launch(ioDispatcher) {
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
            setPendingShareState(
                payload.copy(
                    shareId = saved.shareId,
                    attachments = result.attachments,
                    ingestionWarnings = result.warnings,
                ),
            )
        }
    }

    fun dismissPendingShare() = setPendingShareState(null)

    fun queuePendingShare(payload: PendingSharePayload) {
        setPendingShareState(null)
        if (payload.shareId != null) {
            noticeChannel.emit(NoticeScope.CHAT, "Queued for later", NoticeSeverity.INFO)
        }
    }

    fun askAgyntAboutShare(
        payload: PendingSharePayload,
        instruction: String,
        useCurrentChat: Boolean = false,
        projectId: String? = null,
    ) {
        setPendingShareState(null)
        val prompt = SharePromptFormatter.buildAskPrompt(payload, instruction)
        if (prompt.isBlank()) return
        dispatchRoutedShare(
            shareId = payload.shareId,
            prompt = prompt,
            projectId = projectId,
            useCurrentChat = useCurrentChat,
        )
    }

    fun dispatchRoutedShare(
        shareId: String?,
        prompt: String,
        projectId: String? = null,
        useCurrentChat: Boolean = false,
    ) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isBlank()) return
        shareId?.takeIf { it.isNotBlank() }?.let { id ->
            viewModelScope.launch(ioDispatcher) { shareInboxStore.markConsumed(id) }
        }
        setCurrentTabState(AgyntTab.CHAT)
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanProjectId != null) {
            viewModelScope.launch(ioDispatcher) {
                val project = remoteHostStore.getProject(cleanProjectId)
                if (project != null) {
                    remoteHostStore.touchProject(project.projectId)
                    refreshRemoteData()
                    if (project.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
                        startCloudProjectChat(
                            projectName = project.workspacePath,
                            projectId = project.projectId,
                            initialPrompt = cleanPrompt,
                        )
                        return@launch
                    }
                    val hostId = project.hostId
                    val host = hostId?.let { remoteHostStore.getHost(it) }
                    if (host != null) {
                        startHostChat(
                            host = host,
                            workspacePath = project.workspacePath,
                            attachMode = RemoteAttachMode.fromStorage(project.defaultAttachMode),
                            projectId = project.projectId,
                            initialPrompt = cleanPrompt,
                        )
                        return@launch
                    }
                }
                startNewConversation(cleanPrompt)
            }
            return
        }
        val canUseCurrentLocal = useCurrentChat &&
            _activeConversationId.value != null &&
            _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
        if (canUseCurrentLocal) {
            sendPrompt(cleanPrompt)
        } else {
            startNewConversation(cleanPrompt)
        }
    }

    fun saveShareToNotes(payload: PendingSharePayload) {
        setPendingShareState(null)
        viewModelScope.launch(ioDispatcher) {
            val title = SharePromptFormatter.noteTitleFor(payload)
            val body = SharePromptFormatter.buildNoteMarkdown(payload)
            val created = workspaceManager.createNote(title, body)
            payload.shareId?.let { shareInboxStore.markSavedToNote(it, created.relativePath) }
            mindMemoryCoordinator.setMemoryFiles(workspaceManager.listFiles())
            noticeChannel.emit(NoticeScope.MIND, "Saved to ${created.relativePath}", NoticeSeverity.SUCCESS)
            setMindSectionState(MindSection.MEMORY)
            setCurrentTabState(AgyntTab.MIND)
        }
    }

    // ── Remote Host Onboarding & SFTP Browser (Delegated) ────────────────────

    fun generateEd25519Keypair(): GeneratedSshKeypair = hostProjectsCoordinator.generateEd25519Keypair()
    fun clearProbeState() = hostProjectsCoordinator.clearProbeState()
    fun dismissTofu() = hostProjectsCoordinator.dismissTofu()
    fun confirmTofuAndSave(draft: HostDraftRequest, fingerprint: String) = hostProjectsCoordinator.confirmTofuAndSave(draft, fingerprint)
    fun verifyAndSaveHost(draft: HostDraftRequest) = hostProjectsCoordinator.verifyAndSaveHost(draft)
    fun reverifyHost(host: RemoteHostRecord) = hostProjectsCoordinator.reverifyHost(host)
    fun deleteHost(host: RemoteHostRecord) = hostProjectsCoordinator.deleteHost(host)
    fun setHostShareMemoryDefault(hostId: String, enabled: Boolean) = hostProjectsCoordinator.setHostShareMemoryDefault(hostId, enabled)

    fun setCloudShareMemoryDefault(enabled: Boolean) {
        preferences.setCloudShareMemoryByDefault(enabled)
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            mindMemoryCoordinator.setProjectMemoryEnabled(enabled)
        }
    }

    fun setAutoDistillProjectSessions(enabled: Boolean) = preferences.setAutoDistillProjectSessions(enabled)
    fun setProjectMemoryEnabled(enabled: Boolean) = mindMemoryCoordinator.setProjectMemoryEnabled(enabled)
    fun toggleProjectMemoryFile(relativePath: String) = mindMemoryCoordinator.toggleProjectMemoryFile(relativePath)
    fun refreshProjectMemoryBrief() = mindMemoryCoordinator.refreshProjectMemoryBrief()
    suspend fun readRedactedMemoryPreview(relativePath: String): String = mindMemoryCoordinator.readRedactedMemoryPreview(relativePath)

    fun openFolderBrowser(host: RemoteHostRecord, initialPath: String) = hostProjectsCoordinator.openFolderBrowser(host, initialPath)
    fun navigateFolder(path: String) = hostProjectsCoordinator.navigateFolder(path)
    fun closeFolderBrowser() = hostProjectsCoordinator.closeFolderBrowser()
    fun pinAndOpenFolder(host: RemoteHostRecord, label: String, path: String) = hostProjectsCoordinator.pinAndOpenFolder(host, label, path)
    fun deletePinnedProject(projectId: String) = hostProjectsCoordinator.deletePinnedProject(projectId)
    fun pinCloudProject(label: String, projectName: String) = hostProjectsCoordinator.pinCloudProject(label, projectName)

    fun openPinnedProject(project: PinnedProjectRecord) {
        if (project.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
            viewModelScope.launch(ioDispatcher) {
                remoteHostStore.touchProject(project.projectId)
                refreshRemoteData()
                startCloudProjectChat(project.workspacePath, project.projectId)
            }
            return
        }
        val hostId = project.hostId ?: return
        viewModelScope.launch(ioDispatcher) {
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
            agentId = activePersonaSlug.value,
            updatedAt = now,
            createdAt = now,
        )
        setActiveConversationState(
            conversationId = convId,
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            hostId = null,
            hostLabel = cleanProject ?: "default",
            workspacePath = cleanProject ?: "default",
            attachMode = RemoteAttachMode.ACP_DIRECT,
        )
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        mindMemoryCoordinator.setProjectMemoryEnabled(preferences.cloudShareMemoryByDefault.value)
        mindMemoryCoordinator.clearPendingMemoryFacts()
        mindMemoryCoordinator.refreshProjectMemoryBrief()
        setActiveDraftState("")
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        hostProjectsCoordinator.clearRemoteFilesError()
        lastFailedPrompt = null
        _sessionState.value = SessionUiState(
            target = ExecutionTarget.CloudRemoteAgent(cleanProject),
            title = title,
        )
        viewModelScope.launch(ioDispatcher) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    // ── Conversations & Project Mode ─────────────────────────────────────────

    fun startNewConversation(
        initialPrompt: String? = null,
        personaSlug: String? = null,
        initialTitle: String = "New Chat",
    ) {
        persistenceScheduler.flushNow(_activeConversationId.value)
        keystrokeCoordinator.flushDraft(_activeConversationId.value)
        val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(personaSlug ?: activePersonaSlug.value)
        val ctrl = ensureLocalControllerForPersona(resolvedSlug)
        val convId = "conv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val record = ConversationRecord(
            conversationId = convId,
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            title = initialTitle,
            agentId = resolvedSlug,
            updatedAt = now,
            createdAt = now,
        )
        setActiveConversationState(
            conversationId = convId,
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            hostId = null,
            hostLabel = null,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            attachMode = RemoteAttachMode.ACP_DIRECT,
        )
        _activeParentConversationId.value = null
        _activeParentConversationTitle.value = null
        setActiveDraftState("")
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (initialPrompt.isNullOrBlank()) {
            mindMemoryCoordinator.clearStackedSkills()
        }
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        hostProjectsCoordinator.clearRemoteFilesError()
        lastFailedPrompt = null
        ctrl.restoreCachedView(null, initialTitle, emptyList())
        _sessionState.value = ctrl.state.value

        viewModelScope.launch(ioDispatcher) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    fun switchPersona(targetSlug: String) {
        val activeMode = _activeConversationMode.value
        val busy = when (activeMode) {
            ConversationRecord.MODE_PROJECT_SSH -> isRemoteSessionBusy()
            ConversationRecord.MODE_PROJECT_CLOUD -> isCloudSessionBusy()
            else -> isLocalSessionBusy()
        }
        if (busy) {
            noticeChannel.emit(NoticeScope.CHAT, "Finish or stop the current response before switching personas.", NoticeSeverity.ERROR)
            return
        }
        val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(targetSlug)
        if (activeMode == ConversationRecord.MODE_ASSISTANT_LOCAL) {
            startNewConversation(initialPrompt = null, personaSlug = resolvedSlug)
            return
        }
        mindMemoryCoordinator.applyActivePersonaScope(resolvedSlug)
        val convId = _activeConversationId.value
        if (convId != null) {
            remoteSessionPool.remove(convId)?.let { removed ->
                teardownRemoteHandles(listOf(removed), cancelExecutionJob = false)
            }
            viewModelScope.launch(ioDispatcher) {
                conversationStore.getConversation(convId)?.let { existing ->
                    if (existing.agentId != resolvedSlug) {
                        conversationStore.upsertConversation(
                            existing.copy(
                                agentId = resolvedSlug,
                                updatedAt = ConversationStore.nowIso(),
                            ),
                        )
                        refreshAllData()
                    }
                }
            }
        }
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
            app.syncMcpConfig(personaSlug = agentSlug)
            mcpDiagnosticsCoordinator.setMcpConfigDirty(false)
        }
        return localTransportFactory?.invoke(agentSlug, beforeConnect) ?: LocalProotAcpTransport(
            runtimeManager = runtimeManager,
            agentName = agentSlug,
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            onBeforeConnect = beforeConnect,
            mcpConfigFileProvider = {
                app.createIsolatedMcpConfigFile(
                    personaSlug = agentSlug,
                    loopbackServer = app.mcpServer,
                    prefix = "local_chat_mcp",
                )
            },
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
            var wasStreaming = false
            ctrl.state.collect { st ->
                if (st.configOptions.isNotEmpty()) {
                    updateModelCatalogFromConfigOptions(st.configOptions)
                }
                if (_activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
                    _sessionState.value = st
                }
                _runtimeAwake.value = st.transportState is TransportState.Connected
                val nowStreaming = st.status == "streaming" || st.status == "connecting" || st.status == "awaiting_approval"
                if (wasStreaming && !nowStreaming) {
                    if (_activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
                        _activeConversationId.value?.let { parentId ->
                            orchestrationCoordinator.onParentTurnEnded(parentId)
                        }
                    }
                }
                wasStreaming = nowStreaming
                if (_activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL &&
                    st.transportState is TransportState.Connected &&
                    st.status == "idle"
                ) {
                    triggerOfflineQueueDrainIfReady()
                }
            }
        }
    }

    private fun ensureLocalControllerForPersona(agentSlug: String): AcpSessionController {
        val resolved = mindMemoryCoordinator.resolveAvailablePersonaSlug(agentSlug)
        mindMemoryCoordinator.applyActivePersonaScope(resolved)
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
        mcpDiagnosticsCoordinator.setMcpConfigDirty(false)
        app.appScope.launch(ioDispatcher + NonCancellable) {
            runCatching { oldController.disconnectPreservingView() }
        }
        return nextController
    }

    private suspend fun applyPersonaDefaults(ctrl: AcpSessionController, agentSlug: String) {
        val persona = personas.value.firstOrNull { it.slug == agentSlug }
            ?: withContext(ioDispatcher) { personaStore.getPersonaBySlug(agentSlug) }
            ?: return
        val requestedModelId = persona.defaultModelId?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedModelId != null) {
            val result = runCatching { ctrl.setConfigOption("model", requestedModelId) }
            val updatedOptions = result.getOrNull()
            if (updatedOptions != null) {
                updateModelCatalogFromConfigOptions(updatedOptions)
            }
            val modelOpt = updatedOptions?.firstOrNull {
                it.id.equals("model", ignoreCase = true) || it.category.equals("model", ignoreCase = true)
            } ?: ctrl.state.value.configOptions.firstOrNull {
                it.id.equals("model", ignoreCase = true) || it.category.equals("model", ignoreCase = true)
            }
            val isRejectedByCatalog = modelOpt != null &&
                modelOpt.options.isNotEmpty() &&
                modelOpt.options.none { it.value == requestedModelId } &&
                modelOpt.currentValue != requestedModelId

            if (result.isFailure || isRejectedByCatalog) {
                val reason = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "Model is not offered by the active runtime."
                _personaModelWarning.value = PersonaModelWarning(
                    personaName = persona.displayName,
                    modelId = requestedModelId,
                    detail = reason,
                )
            } else {
                _personaModelWarning.value = null
            }
        } else {
            _personaModelWarning.value = null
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
        parentConversationId: String? = null,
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
            agentId = activePersonaSlug.value,
            parentConversationId = parentConversationId,
            updatedAt = now,
            createdAt = now,
        )
        setActiveConversationState(
            conversationId = convId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            hostLabel = host.label,
            workspacePath = workspacePath,
            attachMode = attachMode,
        )
        _activeParentConversationId.value = parentConversationId
        _activeParentConversationTitle.value = if (parentConversationId != null) {
            _conversations.value.firstOrNull { it.conversationId == parentConversationId }?.title
        } else {
            null
        }
        mindMemoryCoordinator.setProjectMemoryEnabled(host.shareMemoryByDefault)
        mindMemoryCoordinator.clearPendingMemoryFacts()
        mindMemoryCoordinator.refreshProjectMemoryBrief()
        setActiveDraftState("")
        _activeAttachments.value = emptyList()
        _composerNotice.value = null
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _chatRecoveryState.value = null
        hostProjectsCoordinator.clearRemoteFilesError()
        lastFailedPrompt = null
        _sessionState.value = SessionUiState(
            target = ExecutionTarget.RemoteSsh(host.hostId, workspacePath, attachMode),
            title = folderName,
        )

        viewModelScope.launch(ioDispatcher) {
            conversationStore.upsertConversation(record)
            refreshAllData()
            if (!initialPrompt.isNullOrBlank()) sendPrompt(initialPrompt)
        }
    }

    /**
     * Manual "Hand off to Project" action from an Assistant chat (`ARCH-14`).
     * Supports either running detached in the background (with an inline HandoffCard)
     * or opening an interactive Project Mode session linked back to the current chat.
     */
    fun handOffActiveChatToProject(
        host: RemoteHostRecord,
        workspacePath: String,
        prompt: String,
        background: Boolean,
        projectId: String? = null,
    ) {
        val cleanPrompt = prompt.trim()
        if (background) {
            val taskPrompt = cleanPrompt.ifEmpty {
                "Inspect the workspace at $workspacePath and summarize the current state."
            }
            viewModelScope.launch(ioDispatcher) {
                val msg = handleMcpRemoteDispatch(
                    hostId = host.hostId,
                    workspacePath = workspacePath,
                    projectId = projectId,
                    prompt = taskPrompt,
                    background = true,
                )
                noticeChannel.emit(NoticeScope.CHAT, msg, NoticeSeverity.INFO)
            }
            return
        }
        val parentConvId = _activeConversationId.value
        val attachMode = RemoteAttachMode.ACP_DIRECT
        startHostChat(
            host = host,
            workspacePath = workspacePath,
            attachMode = attachMode,
            projectId = projectId,
            initialPrompt = cleanPrompt.takeIf { it.isNotEmpty() },
            parentConversationId = parentConvId,
        )
    }

    fun handOffActiveChatToCloud(
        projectName: String?,
        prompt: String,
        projectId: String? = null,
    ) {
        val cleanPrompt = prompt.trim().takeIf { it.isNotEmpty() }
        startCloudProjectChat(
            projectName = projectName,
            projectId = projectId,
            initialPrompt = cleanPrompt,
        )
    }

    internal fun handleMcpRemoteDispatch(
        hostId: String?,
        workspacePath: String?,
        projectId: String?,
        prompt: String,
        background: Boolean,
    ): String = orchestrationCoordinator.dispatchRemoteTask(
        hostId = hostId,
        workspacePath = workspacePath,
        projectId = projectId,
        prompt = prompt,
        background = background,
    )

    internal fun handleMcpRemoteTasksList(limit: Int, parentConversationId: String?): String =
        orchestrationCoordinator.listRemoteTasks(limit, parentConversationId)

    internal fun handleMcpRemoteTaskStatus(conversationId: String): String =
        orchestrationCoordinator.getRemoteTaskStatus(conversationId)

    internal fun handleMcpRemoteTaskFollowup(
        conversationId: String,
        prompt: String,
        background: Boolean = false,
    ): String = orchestrationCoordinator.sendRemoteTaskFollowup(
        conversationId = conversationId,
        prompt = prompt,
        background = background,
    )

    fun resolveHandoffPermission(
        targetConversationId: String,
        requestId: String,
        decision: PermissionDecision,
    ) {
        orchestrationCoordinator.resolveHandoffPermission(targetConversationId, requestId, decision)
        _voiceSupervisionRevision.update { it + 1L }
    }

    private fun resolveAcpPermissionFromNotification(
        conversationId: String,
        requestId: String,
        decision: PermissionDecision,
        isRemoteHandoff: Boolean,
    ): Boolean {
        if (isRemoteHandoff || (conversationId.isNotBlank() && remoteSessionPool.get(conversationId) != null)) {
            if (remoteSessionPool.get(conversationId) == null) return false
            resolveHandoffPermission(conversationId, requestId, decision)
            return true
        }
        val activeCtrl = currentController()
        if (activeCtrl.resolvePermission(requestId, decision)) {
            return true
        }
        if (activeCtrl !== localController && localController.resolvePermission(requestId, decision)) {
            return true
        }
        if (conversationId.isNotBlank()) {
            val remoteCtrl = remoteSessionPool.get(conversationId)?.controller
            if (remoteCtrl != null && remoteCtrl.resolvePermission(requestId, decision)) {
                resolveHandoffPermission(conversationId, requestId, decision)
                return true
            }
        }
        return false
    }

    private fun dispatchInlineReplyFromNotification(
        conversationId: String?,
        replyText: String,
    ): Boolean {
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty() || conversationId.isNullOrBlank()) return false
        if (_activeConversationId.value == conversationId) {
            val ctrl = currentController()
            if (ctrl.state.value.transportState is TransportState.Connected) {
                viewModelScope.launch {
                    sendPromptInternal(cleanReply, bypassQuotaGuard = true)
                }
                return true
            }
        }
        val remoteCtrl = remoteSessionPool.get(conversationId)?.controller
        if (remoteCtrl != null && remoteCtrl.state.value.transportState is TransportState.Connected) {
            viewModelScope.launch {
                runCatching {
                    remoteCtrl.sendPrompt(text = cleanReply, wirePromptText = cleanReply)
                }
            }
            return true
        }
        return false
    }

    fun setBatchAutoSynthesize(batchId: String, enabled: Boolean) {
        orchestrationCoordinator.setBatchAutoSynthesize(batchId, enabled)
    }

    fun synthesizeBatchNow(batchId: String) {
        orchestrationCoordinator.synthesizeBatchNow(batchId)
    }

    fun setChatModeFilter(filter: ChatModeFilter) {
        if (_chatModeFilter.value == filter) return
        _chatModeFilter.value = filter
        savedStateHandle[STATE_CHAT_MODE_FILTER] = filter.name
        if (_chatSearchQuery.value.isNotBlank()) {
            runChatSearch(_chatSearchQuery.value, filter)
        }
    }

    fun setChatSearchQuery(query: String) {
        _chatSearchQuery.value = query
        savedStateHandle[STATE_CHAT_SEARCH_QUERY] = query
        if (query.isBlank()) {
            chatSearchJob?.cancel()
            _chatSearchResults.value = emptyList()
        } else {
            runChatSearch(query, _chatModeFilter.value)
        }
    }

    private fun runChatSearch(query: String, filter: ChatModeFilter) {
        chatSearchJob?.cancel()
        chatSearchJob = viewModelScope.launch(ioDispatcher) {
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
        viewModelScope.launch(ioDispatcher) {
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
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val (record, items) = loadConversationForExport(conversationId)
                    ?: throw IllegalStateException("Conversation not found.")
                val payload = ConversationExporter.export(record, items, options)
                app.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Could not open export destination.")
                noticeChannel.emit(
                    NoticeScope.CHAT,
                    "Saved ${ConversationExporter.suggestFilename(record.title, options.format)}",
                    NoticeSeverity.SUCCESS,
                )
            }.onFailure { err ->
                noticeChannel.emit(NoticeScope.CHAT, err.message ?: "Export failed.", NoticeSeverity.ERROR)
            }
        }
    }

    fun prepareConversationShareFile(
        conversationId: String,
        options: ExportOptions,
        onReady: (File, ExportFormat) -> Unit,
    ) {
        _exportTargetConversation.value = null
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val (record, items) = loadConversationForExport(conversationId)
                    ?: throw IllegalStateException("Conversation not found.")
                val payload = ConversationExporter.export(record, items, options)
                val exportDir = File(app.cacheDir, "exports").apply { mkdirs() }
                val cutoff = System.currentTimeMillis() - 3_600_000L
                exportDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
                val fileName = ConversationExporter.suggestFilename(record.title, options.format)
                val outFile = File(exportDir, fileName)
                outFile.writeText(payload, Charsets.UTF_8)
                withContext(Dispatchers.Main) {
                    onReady(outFile, options.format)
                }
            }.onFailure { err ->
                noticeChannel.emit(NoticeScope.CHAT, err.message ?: "Could not prepare share file.", NoticeSeverity.ERROR)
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

    fun reconnectHandoffConversation(conversationId: String) {
        openConversation(conversationId = conversationId, autoReconnect = true)
    }

    fun openConversation(
        conversationId: String,
        targetMessageSeq: Int? = null,
        initialFindQuery: String? = null,
    ) {
        openConversation(
            conversationId = conversationId,
            targetMessageSeq = targetMessageSeq,
            initialFindQuery = initialFindQuery,
            autoReconnect = false,
        )
    }

    private fun openConversation(
        conversationId: String,
        targetMessageSeq: Int? = null,
        initialFindQuery: String? = null,
        autoReconnect: Boolean,
    ) {
        val cleanFindQuery = initialFindQuery?.takeIf { it.isNotBlank() }
        if (isLocalSessionBusy()) {
            if (_activeConversationId.value == conversationId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            ) {
                _pendingScrollToMessageSeq.value = targetMessageSeq
                _pendingInitialFindQuery.value = cleanFindQuery
            } else {
                noticeChannel.emit(
                    NoticeScope.CHAT,
                    "Finish or stop the current response before switching conversations.",
                    NoticeSeverity.ERROR,
                )
            }
            return
        }
        voiceEngine.stopStandaloneSpeech()
        if (voiceEngine.state.value.isDictating) voiceEngine.stopDictation()
        _composerNotice.value = null
        _chatRecoveryState.value = null
        hostProjectsCoordinator.clearRemoteFilesError()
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
                val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record.agentId)
                mindMemoryCoordinator.applyActivePersonaScope(resolvedSlug)
                val host = withContext(ioDispatcher) { remoteHostStore.getHost(record.hostId) }
                mindMemoryCoordinator.setProjectMemoryEnabled(host?.shareMemoryByDefault ?: true)
                mindMemoryCoordinator.clearPendingMemoryFacts()
                mindMemoryCoordinator.refreshProjectMemoryBrief()
                val existingHandle = remoteSessionPool.get(record.conversationId)
                if (existingHandle?.controller != null) {
                    remoteSessionPool.touch(record.conversationId)
                    val resolvedWs = (existingHandle.transport as? SshExecAcpTransport)?.resolvedWorkspacePath
                        ?: existingHandle.workspacePath
                    setActiveConversationState(
                        conversationId = record.conversationId,
                        mode = record.mode,
                        hostId = host?.hostId ?: record.hostId,
                        hostLabel = host?.label ?: "Remote",
                        workspacePath = resolvedWs,
                        attachMode = RemoteAttachMode.ACP_DIRECT,
                    )
                    setActiveDraftState(draft.text)
                    _activeAttachments.value = draft.attachments
                    _sessionState.value = existingHandle.controller.state.value
                } else {
                    val pinnedDefault = record.projectId?.let { pid ->
                        pinnedProjects.value.firstOrNull { it.projectId == pid }?.defaultAttachMode
                    }
                    val attachMode = when {
                        existingHandle?.isDetached == true && existingHandle.executionJob?.isActive == true -> RemoteAttachMode.SERVER_DETACHED
                        detachedTurnCoordinator.isDetachedTurnActive(record.conversationId) -> RemoteAttachMode.SERVER_DETACHED
                        pinnedDefault != null -> RemoteAttachMode.fromStorage(pinnedDefault)
                        else -> RemoteAttachMode.ACP_DIRECT
                    }
                    setActiveConversationState(
                        conversationId = record.conversationId,
                        mode = record.mode,
                        hostId = host?.hostId ?: record.hostId,
                        hostLabel = host?.label ?: "Remote",
                        workspacePath = record.workspacePath,
                        attachMode = attachMode,
                    )
                    setActiveDraftState(draft.text)
                    _activeAttachments.value = draft.attachments
                    _sessionState.value = SessionUiState(
                        sessionId = record.acpSessionId,
                        target = ExecutionTarget.RemoteSsh(record.hostId, record.workspacePath, attachMode),
                        title = record.title,
                        items = messages,
                    )
                    if (autoReconnect) {
                        reconnectRemote()
                    }
                }
            } else if (record.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record.agentId)
                mindMemoryCoordinator.applyActivePersonaScope(resolvedSlug)
                val existingHandle = remoteSessionPool.get(record.conversationId)
                if (existingHandle != null) remoteSessionPool.touch(record.conversationId)
                mindMemoryCoordinator.setProjectMemoryEnabled(preferences.cloudShareMemoryByDefault.value)
                mindMemoryCoordinator.clearPendingMemoryFacts()
                mindMemoryCoordinator.refreshProjectMemoryBrief()
                setActiveConversationState(
                    conversationId = record.conversationId,
                    mode = record.mode,
                    hostId = null,
                    hostLabel = record.workspacePath,
                    workspacePath = record.workspacePath,
                    attachMode = RemoteAttachMode.ACP_DIRECT,
                )
                setActiveDraftState(draft.text)
                _activeAttachments.value = draft.attachments
                _sessionState.value = existingHandle?.controller?.state?.value ?: SessionUiState(
                    sessionId = record.acpSessionId,
                    target = ExecutionTarget.CloudRemoteAgent(record.workspacePath.takeUnless { it == "default" }),
                    title = record.title,
                    items = messages,
                )
                if (autoReconnect && existingHandle?.controller == null) {
                    reconnectCloudConversation(record, messages)
                }
            } else {
                val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record.agentId)
                val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                setActiveConversationState(
                    conversationId = record.conversationId,
                    mode = record.mode,
                    hostId = null,
                    hostLabel = null,
                    workspacePath = record.workspacePath,
                    attachMode = RemoteAttachMode.ACP_DIRECT,
                )
                setActiveDraftState(draft.text)
                _activeAttachments.value = draft.attachments
                mindMemoryCoordinator.clearStackedSkills()
                ctrl.restoreCachedView(record.acpSessionId, record.title, messages)
                _sessionState.value = ctrl.state.value
                mindMemoryCoordinator.refreshSkills()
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
        hostProjectsCoordinator.clearRemoteFilesError()
        lastFailedPrompt = null
        setActiveConversationState(conversationId = null)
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
                if (prompt.isNotEmpty() || _activeAttachments.value.isNotEmpty() || stackedSkills.value.isNotEmpty()) {
                    sendPrompt(prompt)
                } else {
                    _chatRecoveryState.value = null
                }
            }
            ChatRecoveryAction.SWITCH_TO_BACKGROUND -> {
                _activeAttachMode.value = RemoteAttachMode.SERVER_DETACHED
                savedStateHandle[STATE_ACTIVE_ATTACH_MODE] = RemoteAttachMode.SERVER_DETACHED.storageValue
                _chatRecoveryState.value = null
                noticeChannel.emit(NoticeScope.CHAT, "Switched to Background (agy server) mode.", NoticeSeverity.SUCCESS)
            }
            ChatRecoveryAction.OPEN_PROJECTS -> {
                selectTab(AgyntTab.PROJECTS)
            }
            ChatRecoveryAction.OPEN_MIND -> {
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
                setActiveDraftState("")
            }
            if (sentAttachments.isNotEmpty()) {
                val sentIds = sentAttachments.map { it.id }.toSet()
                _activeAttachments.update { cur -> cur.filterNot { it.id in sentIds } }
            }
            if (sentSkills.isNotEmpty()) {
                val sentSlugs = sentSkills.map { it.slug }.toSet()
                mindMemoryCoordinator.setStackedSkills(stackedSkills.value.filterNot { it.slug in sentSlugs })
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
        skills: List<SkillEntry> = if (_activeConversationId.value == conversationId) stackedSkills.value else emptyList(),
    ) {
        lastFailedPrompt = prompt
        if (_activeConversationId.value == conversationId) {
            if (_activeDraft.value.isBlank()) setActiveDraftState(prompt)
            if (_activeAttachments.value.isEmpty() && attachments.isNotEmpty()) {
                _activeAttachments.value = attachments
            }
            if (stackedSkills.value.isEmpty() && skills.isNotEmpty()) {
                mindMemoryCoordinator.setStackedSkills(skills)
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
        setActiveDraftState(text)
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
            viewModelScope.launch(ioDispatcher) { cleanupTemporaryCameraFiles(uris) }
            return
        }
        val activeId = _activeConversationId.value
        viewModelScope.launch(ioDispatcher) {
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
        viewModelScope.launch(ioDispatcher) {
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
                mindMemoryCoordinator.setMemoryFiles(workspaceManager.listFiles())
                noticeChannel.emit(NoticeScope.CHAT, "Saved note to ${created.relativePath}", NoticeSeverity.SUCCESS)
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

    fun addStackedSkill(skill: SkillEntry) = mindMemoryCoordinator.addStackedSkill(skill)
    fun removeStackedSkill(slug: String) = mindMemoryCoordinator.removeStackedSkill(slug)

    fun attachHandoffFollowUp(card: TimelineItem.HandoffCard) {
        val projectTitle = card.workspacePath
            .trimEnd('/')
            .substringAfterLast('/')
            .ifBlank { card.workspacePath.ifBlank { card.hostLabel } }
        _pendingHandoffFollowUp.value = PendingHandoffFollowUp(
            targetConversationId = card.targetConversationId,
            hostLabel = card.hostLabel,
            workspacePath = card.workspacePath,
            projectTitle = projectTitle,
        )
    }

    fun clearPendingHandoffFollowUp() {
        _pendingHandoffFollowUp.value = null
    }

    fun dismissPreFlightQuotaGuard() {
        val current = _preFlightQuotaGuard.value ?: evaluateCurrentPreFlightGuard(interceptedPrompt = null)
        _interceptedQuotaPrompt.value = null
        if (current != null) {
            _dismissedQuotaGuardKey.value = QuotaGuardDismissalKey(
                conversationId = _activeConversationId.value,
                bucketFamily = current.activeFamily,
                resetTimeIso = current.activeBucket.resetTimeIso,
            )
        }
    }

    fun sendPrompt(text: String) {
        sendPromptInternal(text, bypassQuotaGuard = false)
    }

    fun sendPromptBypassingQuotaGuard(promptText: String) {
        val effective = promptText.trim().ifEmpty { _interceptedQuotaPrompt.value?.trim().orEmpty() }
        _interceptedQuotaPrompt.value = null
        if (effective.isNotEmpty()) {
            sendPromptInternal(effective, bypassQuotaGuard = true)
        }
    }

    fun switchToSiblingQuotaBucket(targetModelValue: String) {
        val intercepted = _interceptedQuotaPrompt.value
        _interceptedQuotaPrompt.value = null
        viewModelScope.launch {
            try {
                val ctrl = currentController()
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    val activeId = _activeConversationId.value
                    val record = if (activeId != null) withContext(Dispatchers.IO) { conversationStore.getConversation(activeId) } else null
                    val cwd = if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
                        _activeWorkspacePath.value ?: "~"
                    } else {
                        AgyCliContract.GUEST_WORKSPACE
                    }
                    ctrl.attachOrResume(record?.acpSessionId, cwd)
                }
                ctrl.setConfigOption("model", targetModelValue)
                if (!intercepted.isNullOrBlank()) {
                    sendPromptInternal(intercepted, bypassQuotaGuard = true)
                } else {
                    noticeChannel.emit(NoticeScope.CHAT, "Switched model to $targetModelValue.", NoticeSeverity.SUCCESS)
                }
            } catch (t: Throwable) {
                noticeChannel.emit(NoticeScope.CHAT, ChatErrorMapper.mapConfigError(t), NoticeSeverity.ERROR)
            }
        }
    }

    fun queuePromptForQuotaReset(promptText: String) {
        val rawEffective = promptText.trim().ifEmpty { _interceptedQuotaPrompt.value?.trim().orEmpty() }
        if (rawEffective.isEmpty()) {
            noticeChannel.emit(NoticeScope.CHAT, "Type a prompt before queueing it for quota reset.", NoticeSeverity.WARNING)
            return
        }
        val activeId = _activeConversationId.value ?: return
        val pendingFollowUp = _pendingHandoffFollowUp.value
        val effective = if (pendingFollowUp != null) {
            formatHandoffFollowUpPrompt(pendingFollowUp, rawEffective)
        } else {
            rawEffective
        }
        val guard = evaluateCurrentPreFlightGuard(effective)
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val targetFamily = guard?.activeFamily ?: QuotaBucketFamily.THIRD_PARTY
        val resetIso = guard?.activeBucket?.resetTimeIso
        val parsedResetMs = resetIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it) }
        val scheduledForMs = if (parsedResetMs != null && parsedResetMs > nowMs) {
            parsedResetMs + QuotaPolicyEngine.RESET_ALARM_BUFFER_MS
        } else {
            nowMs + QuotaPolicyEngine.FALLBACK_DEFER_WINDOW_MS
        }

        _interceptedQuotaPrompt.value = null
        _pendingHandoffFollowUp.value = null
        onDraftChange("")

        viewModelScope.launch(ioDispatcher) {
            val conv = conversationStore.getConversation(activeId)
            val activeModelId = QuotaPolicyEngine.resolveActiveModelId(
                configOptions = _sessionState.value.configOptions,
                fallbackModelId = conv?.modelId ?: personas.value.firstOrNull { it.slug == activePersonaSlug.value }?.defaultModelId,
            )
            val record = QueuedPromptRecord(
                promptId = "qp_${UUID.randomUUID().toString().take(8)}",
                conversationId = activeId,
                conversationTitle = conv?.title?.ifBlank { _sessionState.value.title } ?: _sessionState.value.title.ifBlank { "Chat" },
                mode = conv?.mode ?: _activeConversationMode.value,
                hostId = conv?.hostId ?: _activeHostId.value,
                projectId = conv?.projectId,
                workspacePath = conv?.workspacePath ?: _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE,
                agentId = conv?.agentId ?: activePersonaSlug.value,
                modelId = activeModelId,
                targetBucket = targetFamily.storageKey,
                promptText = effective,
                scheduledForIso = resetIso,
                scheduledForMs = scheduledForMs,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = nowIso,
                updatedAt = nowIso,
            )
            queuedPromptStore.enqueue(record)
            refreshQueuedPromptListsSync()
            QuotaResetScheduler.syncResetAlarm(
                context = app,
                snapshot = quotaSnapshot.value,
                nowMs = nowMs,
                explicitEarliestMs = scheduledForMs,
            )
            val countdown = AgyQuotaParser.formatShortCountdown(resetIso, nowMs)
            val queueMsg = if (countdown != null) {
                "Prompt queued — will run automatically in $countdown."
            } else {
                "Prompt queued for next quota reset."
            }
            noticeChannel.emit(NoticeScope.CHAT, queueMsg, NoticeSeverity.SUCCESS)
        }
    }

    fun runQueuedPromptNow(promptId: String) {
        val scope = if (currentTab.value == AgyntTab.CHAT) NoticeScope.CHAT else NoticeScope.MIND
        val error = RoutineRunnerService.runQueuedPromptNow(app, promptId)
        if (error != null) {
            val detail = SecretRedactor.redact(error.message ?: error::class.java.simpleName)
                .ifBlank { "Unable to start background runner." }
                .take(180)
            noticeChannel.emit(
                scope,
                "Could not run queued prompt: $detail",
                NoticeSeverity.ERROR,
            )
        } else {
            noticeChannel.emit(scope, "Running queued prompt now...", NoticeSeverity.INFO)
        }
    }

    fun editQueuedPromptInComposer(promptId: String) {
        val target = _queuedPrompts.value.firstOrNull { it.promptId == promptId } ?: return
        onDraftChange(target.promptText)
        viewModelScope.launch(ioDispatcher) {
            queuedPromptStore.deletePrompt(promptId)
            refreshQueuedPromptListsSync()
            QuotaResetScheduler.syncFromStoredState(app)
        }
    }

    fun cancelQueuedPrompt(promptId: String) {
        val scope = if (currentTab.value == AgyntTab.CHAT) NoticeScope.CHAT else NoticeScope.MIND
        viewModelScope.launch(ioDispatcher) {
            queuedPromptStore.deletePrompt(promptId)
            refreshQueuedPromptListsSync()
            QuotaResetScheduler.syncFromStoredState(app)
            noticeChannel.emit(scope, "Removed queued prompt.", NoticeSeverity.INFO)
        }
    }

    private fun refreshQueuedPromptListsSync() {
        _queuedPrompts.value = queuedPromptStore.listVisible(QueuedPromptRecord.REASON_QUOTA_RESET)
        _offlineQueuedPrompts.value = queuedPromptStore.listPending(QueuedPromptRecord.REASON_OFFLINE)
    }

    fun startEditingOfflineQueuedPrompt(promptId: String) {
        val target = _offlineQueuedPrompts.value.firstOrNull { it.promptId == promptId } ?: return
        _editingOfflineQueuedPromptId.value = promptId
        onDraftChange(target.promptText)
    }

    fun cancelEditingOfflineQueuedPrompt() {
        if (_editingOfflineQueuedPromptId.value != null) {
            _editingOfflineQueuedPromptId.value = null
            onDraftChange("")
            triggerOfflineQueueDrainIfReady()
        }
    }

    fun saveEditedOfflineQueuedPrompt(promptId: String, newText: String) {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return
        _editingOfflineQueuedPromptId.value = null
        onDraftChange("")
        viewModelScope.launch(ioDispatcher) {
            queuedPromptStore.updatePromptText(promptId, trimmed)
            refreshQueuedPromptListsSync()
            withContext(Dispatchers.Main.immediate) {
                triggerOfflineQueueDrainIfReady()
            }
        }
    }

    fun cancelOfflineQueuedPrompt(promptId: String) {
        if (_editingOfflineQueuedPromptId.value == promptId) {
            _editingOfflineQueuedPromptId.value = null
            onDraftChange("")
        }
        viewModelScope.launch(ioDispatcher) {
            queuedPromptStore.deletePrompt(promptId)
            refreshQueuedPromptListsSync()
        }
    }

    fun sendOfflineQueuedPromptNow(promptId: String) {
        if (!app.networkMonitor.isOnlineNow()) {
            noticeChannel.emit(NoticeScope.CHAT, "Offline — prompt will send automatically when signal returns.", NoticeSeverity.INFO)
            return
        }
        if (_editingOfflineQueuedPromptId.value == promptId) {
            _editingOfflineQueuedPromptId.value = null
        }
        viewModelScope.launch {
            offlineDrainMutex.withLock {
                val record = withContext(ioDispatcher) { queuedPromptStore.getPrompt(promptId) } ?: return@withLock
                if (record.queueReason != QueuedPromptRecord.REASON_OFFLINE || record.status != QueuedPromptRecord.STATUS_PENDING) {
                    return@withLock
                }
                val activeId = _activeConversationId.value
                val activeMode = _activeConversationMode.value
                if (record.conversationId != activeId || record.mode != activeMode) {
                    return@withLock
                }
                val marked = withContext(ioDispatcher) { queuedPromptStore.markRunning(record.promptId) }
                if (!marked) return@withLock
                withContext(ioDispatcher) { refreshQueuedPromptListsSync() }
                val dispatched = dispatchOfflineQueuedRecord(record)
                withContext(ioDispatcher) {
                    if (dispatched) {
                        queuedPromptStore.markCompleted(record.promptId)
                    } else {
                        queuedPromptStore.resetRunningToPending(record.promptId)
                    }
                    refreshQueuedPromptListsSync()
                }
            }
        }
    }

    private fun enqueueOfflinePrompt(
        conversationId: String,
        promptText: String,
        attachments: List<ComposerAttachment> = emptyList(),
        selectedSkills: List<SkillEntry> = emptyList(),
    ) {
        val nowIso = ConversationStore.nowIso()
        val mode = _activeConversationMode.value
        val hostId = _activeHostId.value
        val workspacePath = _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE
        val title = _sessionState.value.title.ifBlank { "Chat" }
        clearDraftAfterDispatch(conversationId, promptText, attachments, selectedSkills)
        viewModelScope.launch(ioDispatcher) {
            val conv = conversationStore.getConversation(conversationId)
            val record = QueuedPromptRecord(
                promptId = "off_${UUID.randomUUID().toString().take(8)}",
                conversationId = conversationId,
                conversationTitle = conv?.title?.ifBlank { title } ?: title,
                mode = conv?.mode ?: mode,
                hostId = conv?.hostId ?: hostId,
                projectId = conv?.projectId,
                workspacePath = conv?.workspacePath ?: workspacePath,
                agentId = conv?.agentId ?: activePersonaSlug.value,
                modelId = conv?.modelId,
                targetBucket = "",
                promptText = promptText,
                scheduledForIso = null,
                scheduledForMs = 0L,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = nowIso,
                updatedAt = nowIso,
                queueReason = QueuedPromptRecord.REASON_OFFLINE,
            )
            queuedPromptStore.enqueue(record)
            refreshQueuedPromptListsSync()
        }
    }

    internal fun triggerOfflineQueueDrainIfReady() {
        viewModelScope.launch {
            drainOfflineQueueIfReady()
        }
    }

    internal suspend fun drainOfflineQueueIfReady() {
        offlineDrainMutex.withLock {
            if (!app.networkMonitor.isOnlineNow()) return
            val activeId = _activeConversationId.value ?: return
            val activeMode = _activeConversationMode.value
            if (isTurnBusy()) return
            if (!isActiveTransportConnectedForDrain(activeId, activeMode)) return

            val pending = withContext(ioDispatcher) {
                queuedPromptStore.listPendingForConversation(activeId, QueuedPromptRecord.REASON_OFFLINE)
            }
            val next = pending.firstOrNull { record ->
                record.status == QueuedPromptRecord.STATUS_PENDING &&
                    record.mode == activeMode &&
                    record.promptId != _editingOfflineQueuedPromptId.value
            } ?: return

            val marked = withContext(ioDispatcher) { queuedPromptStore.markRunning(next.promptId) }
            if (!marked) return
            withContext(ioDispatcher) { refreshQueuedPromptListsSync() }

            val dispatched = dispatchOfflineQueuedRecord(next)
            withContext(ioDispatcher) {
                if (dispatched) {
                    queuedPromptStore.markCompleted(next.promptId)
                } else {
                    queuedPromptStore.resetRunningToPending(next.promptId)
                }
                refreshQueuedPromptListsSync()
            }
        }
    }

    private fun isActiveTransportConnectedForDrain(conversationId: String, mode: String): Boolean {
        if (offlinePromptDispatcherOverride != null) {
            val st = _sessionState.value.transportState
            return st is TransportState.Connected
        }
        return when (mode) {
            ConversationRecord.MODE_PROJECT_SSH -> {
                remoteSessionPool.get(conversationId)?.controller?.state?.value?.transportState is TransportState.Connected
            }
            ConversationRecord.MODE_PROJECT_CLOUD -> {
                val ctrlState = remoteSessionPool.get(conversationId)?.controller?.state?.value?.transportState
                ctrlState is TransportState.Connected || ctrlState == null
            }
            else -> {
                localController.state.value.transportState is TransportState.Connected
            }
        }
    }

    private suspend fun dispatchOfflineQueuedRecord(record: QueuedPromptRecord): Boolean {
        offlinePromptDispatcherOverride?.let { override ->
            return runCatching { override(record) }.getOrDefault(false)
        }
        if (!app.networkMonitor.isOnlineNow()) return false
        sendPromptInternal(
            text = record.promptText,
            bypassQuotaGuard = false,
            bypassOfflineQueue = true,
        )
        return true
    }

    fun setQuotaAutoSyncEnabled(enabled: Boolean) {
        preferences.setQuotaAutoSyncEnabled(enabled)
        viewModelScope.launch(ioDispatcher) {
            QuotaResetScheduler.syncFromStoredState(app)
        }
    }

    private fun evaluateCurrentPreFlightGuard(interceptedPrompt: String?): PreFlightQuotaGuardState? {
        val activeId = _activeConversationId.value
        val convModel = activeId?.let { id -> _conversations.value.firstOrNull { it.conversationId == id }?.modelId }
        val personaModel = personas.value.firstOrNull { it.slug == activePersonaSlug.value }?.defaultModelId
        return QuotaPolicyEngine.evaluatePreFlightGuard(
            snapshot = quotaSnapshot.value,
            configOptions = _sessionState.value.configOptions,
            fallbackModelId = convModel ?: personaModel,
            nowMs = System.currentTimeMillis(),
            interceptedPrompt = interceptedPrompt,
        )
    }

    private fun sendPromptInternal(
        text: String,
        bypassQuotaGuard: Boolean,
        bypassOfflineQueue: Boolean = false,
    ) {
        if (voiceEngine.state.value.isDictating) {
            voiceEngine.stopDictation()
        }
        val trimmed = text.trim()
        val attachments = _activeAttachments.value
        val selectedSkills = stackedSkills.value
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
        if (!bypassOfflineQueue && !app.networkMonitor.isOnlineNow() && trimmed.isNotEmpty()) {
            val pendingFollowUp = _pendingHandoffFollowUp.value
            val offlinePrompt = if (pendingFollowUp != null) {
                formatHandoffFollowUpPrompt(pendingFollowUp, trimmed)
            } else {
                trimmed
            }
            _pendingHandoffFollowUp.value = null
            _interceptedQuotaPrompt.value = null
            _composerNotice.value = null
            enqueueOfflinePrompt(activeId, offlinePrompt, attachments, selectedSkills)
            return
        }
        if (!bypassQuotaGuard && trimmed.isNotEmpty()) {
            _dismissedQuotaGuardKey.value = null
            val guard = evaluateCurrentPreFlightGuard(trimmed)
            if (guard != null) {
                _interceptedQuotaPrompt.value = trimmed
                if (_activeDraft.value.isBlank()) {
                    onDraftChange(trimmed)
                }
                return
            }
        }
        val pendingFollowUp = _pendingHandoffFollowUp.value
        val outboundPrompt = if (pendingFollowUp != null && trimmed.isNotEmpty()) {
            formatHandoffFollowUpPrompt(pendingFollowUp, trimmed)
        } else {
            trimmed
        }
        _pendingHandoffFollowUp.value = null
        _interceptedQuotaPrompt.value = null
        _composerNotice.value = null
        _chatRecoveryState.value = null

        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
            sendRemotePrompt(activeId, outboundPrompt, attachments, selectedSkills)
            return
        }
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            sendCloudPrompt(activeId, outboundPrompt, selectedSkills)
            return
        }

        val displayPrompt = SlashPromptBuilder.formatDisplayPrompt(outboundPrompt, selectedSkills)
        val baseAssembledPrompt = SlashPromptBuilder.assemblePrompt(outboundPrompt, selectedSkills)
        val attachedPriorScreen = voiceEngine.consumeAttachedPriorScreenIfFresh()
        if (attachedPriorScreen != null) {
            us.snakepit.agynt.accessibility.AgyntAccessibilityService.clearPriorScreenSnapshot()
        }
        val assembledPrompt = if (attachedPriorScreen != null) {
            us.snakepit.agynt.accessibility.AmbientScreenContextFormatter.prependToPrompt(
                prompt = baseAssembledPrompt,
                snapshot = attachedPriorScreen,
            )
        } else {
            baseAssembledPrompt
        }
        orchestrationCoordinator.beginParentTurn(activeId)
        viewModelScope.launch {
            val record = withContext(ioDispatcher) { conversationStore.getConversation(activeId) }
            val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(record?.agentId ?: activePersonaSlug.value)
            val activeInstructionCards = _promptSnippets.value.filter { snippet ->
                snippet.kind == PromptSnippetKind.INSTRUCTION_CARD &&
                    snippet.enabled &&
                    (snippet.personaSlug == null || snippet.personaSlug == resolvedSlug)
            }
            val assembledPrompt = SlashPromptBuilder.assemblePrompt(trimmed, selectedSkills, activeInstructionCards)
            withContext(ioDispatcher) {
                val persona = personas.value.firstOrNull { it.slug == resolvedSlug }
                    ?: personaStore.getPersonaBySlug(resolvedSlug)
                if (persona != null) {
                    runCatching {
                        workspaceManager.syncPersonaAgentProfile(
                            persona = persona,
                            variableContext = buildPromptVariableContext(persona),
                        )
                    }
                }
            }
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
                withContext(ioDispatcher) {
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
                var turnMessageId: String? = null
                try {
                    ctrl.sendPrompt(
                        text = displayPrompt,
                        wirePromptText = wirePrompt,
                        attachments = attachments,
                        onDispatched = { clearDraftAfterDispatch(activeId, trimmed, attachments, selectedSkills) },
                        onUserMessageCreated = { userItemId ->
                            turnMessageId = userItemId
                            app.activeTurnContext = ActiveTurnContext(activeId, userItemId)
                        },
                    )
                } finally {
                    val createdId = turnMessageId
                    if (createdId != null && app.activeTurnContext?.turnMessageId == createdId) {
                        app.activeTurnContext = null
                    }
                    refreshActiveTurnLedger(activeId)
                }
                if (preferences.autoDistillProjectSessions.value && _activeConversationId.value == activeId) {
                    distillActiveSessionToDailyLog(silent = true)
                }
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
        viewModelScope.launch(ioDispatcher) {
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
        noticeChannel.emit(NoticeScope.CHAT, "Message deleted.", NoticeSeverity.SUCCESS)
    }

    fun editAndResendMessage(
        messageId: String,
        newText: String,
        revertSideEffects: Boolean = true,
    ) {
        if (isTurnBusy()) return
        val plan = MessageActionsHelper.computeEditRewind(_sessionState.value.items, messageId, newText)
            ?: return
        if (plan.promptToSend.isBlank()) return
        executeRewindAndSend(plan, revertSideEffects = revertSideEffects)
    }

    fun regenerateAssistantMessage(
        messageId: String,
        revertSideEffects: Boolean = true,
    ) {
        if (isTurnBusy()) return
        val plan = MessageActionsHelper.computeRegenerateRewind(_sessionState.value.items, messageId)
            ?: run {
                noticeChannel.emit(NoticeScope.CHAT, "No preceding prompt found to regenerate.", NoticeSeverity.WARNING)
                return
            }
        executeRewindAndSend(plan, revertSideEffects = revertSideEffects)
    }

    fun switchAssistantVersion(messageId: String, targetVersionIndex: Int) {
        if (isTurnBusy()) return
        val activeId = _activeConversationId.value ?: return
        val currentItems = _sessionState.value.items
        val target = currentItems.firstOrNull {
            it.id == messageId && it is TimelineItem.AssistantMessage
        } as? TimelineItem.AssistantMessage ?: return
        val groupId = target.versionGroupId?.takeIf { it.isNotBlank() } ?: return
        if (target.versionCount <= 1 || targetVersionIndex !in 1..target.versionCount || targetVersionIndex == target.versionIndex) {
            return
        }

        if (voiceState.value.speakingMessageId == messageId) {
            voiceEngine.stopStandaloneSpeech()
        }
        persistenceScheduler.cancel(activeId)
        val activeMode = _activeConversationMode.value

        viewModelScope.launch {
            val switched = withContext(ioDispatcher) {
                conversationStore.switchActiveAssistantVersion(activeId, groupId, targetVersionIndex)
            } ?: return@launch

            val updatedItems = MessageActionsHelper.applySwitchedAssistantVersion(
                items = _sessionState.value.items,
                targetMessageId = messageId,
                switchedMessageId = switched.messageId,
                switchedText = switched.contentMarkdown,
                versionGroupId = groupId,
                versionIndex = switched.versionIndex,
                versionCount = switched.versionCount,
            ) ?: return@launch

            val preview = updatedItems.lastOrNull {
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

            withContext(ioDispatcher) {
                conversationStore.syncMessages(activeId, updatedItems)
                conversationStore.getConversation(activeId)?.let { existing ->
                    conversationStore.upsertConversation(
                        existing.copy(
                            acpSessionId = null,
                            preview = preview.ifBlank { existing.preview },
                            updatedAt = ConversationStore.nowIso(),
                        ),
                    )
                }
                refreshConversationListsForMode(activeMode)
            }

            when (activeMode) {
                ConversationRecord.MODE_PROJECT_SSH,
                ConversationRecord.MODE_PROJECT_CLOUD,
                -> remoteSessionPool.get(activeId)?.controller?.replaceTimelineItems(updatedItems, clearSessionId = true)
                else -> localController.replaceTimelineItems(updatedItems, clearSessionId = true)
            }
            if (_activeConversationId.value == activeId) {
                _sessionState.value = _sessionState.value.copy(
                    sessionId = null,
                    items = updatedItems,
                )
            }
        }
    }

    fun undoToolReceipt(receiptId: String) {
        val activeId = _activeConversationId.value
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                app.turnRollbackExecutor.undoReceipt(receiptId)
            }
            refreshActiveTurnLedger(activeId)
            val severity = when (outcome.status) {
                RollbackItemStatus.REVERTED -> NoticeSeverity.SUCCESS
                RollbackItemStatus.SKIPPED -> NoticeSeverity.WARNING
                RollbackItemStatus.FAILED -> NoticeSeverity.ERROR
            }
            noticeChannel.emit(NoticeScope.CHAT, outcome.detail, severity)
        }
    }

    private fun executeRewindAndSend(
        plan: RewindPlan,
        revertSideEffects: Boolean = true,
    ) {
        val activeId = _activeConversationId.value ?: return
        voiceEngine.stopStandaloneSpeech()
        persistenceScheduler.cancel(activeId)
        val currentTitle = _sessionState.value.title
        val wirePrompt = MessageActionsHelper.buildSeededPrompt(plan.retainedItems, plan.promptToSend)
        val mode = _activeConversationMode.value

        suspend fun prepareRewindStorage(): AssistantVersionMeta? = withContext(ioDispatcher) {
            val archived = plan.archivedAssistantMessage
            val groupId = plan.versionGroupId
            val versionMeta = if (archived != null && !groupId.isNullOrBlank()) {
                val reservation = conversationStore.archiveAssistantVersion(activeId, groupId, archived)
                AssistantVersionMeta(
                    groupId = reservation.groupId,
                    versionIndex = reservation.nextVersionIndex,
                    versionCount = reservation.totalVersionCount,
                )
            } else {
                null
            }
            val preserveGroups = versionMeta?.let { setOf(it.groupId) } ?: emptySet()
            conversationStore.replaceMessages(activeId, plan.retainedItems, preserveVersionGroups = preserveGroups)
            conversationStore.getConversation(activeId)?.let { existing ->
                conversationStore.upsertConversation(
                    existing.copy(acpSessionId = null, updatedAt = ConversationStore.nowIso()),
                )
            }
            versionMeta
        }

        if (mode == ConversationRecord.MODE_PROJECT_SSH) {
            val hostId = _activeHostId.value ?: return
            val workspace = _activeWorkspacePath.value ?: "~"
            viewModelScope.launch {
                val versionMeta = prepareRewindStorage()
                val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) } ?: run {
                    noticeChannel.emit(NoticeScope.CHAT, "Remote host no longer exists.", NoticeSeverity.ERROR)
                    return@launch
                }
                val auth = hostProjectsCoordinator.loadAuthForHost(host) ?: run {
                    noticeChannel.emit(NoticeScope.CHAT, "SSH key not found in vault.", NoticeSeverity.ERROR)
                    return@launch
                }
                if (_activeAttachMode.value == RemoteAttachMode.SERVER_DETACHED) {
                    _sessionState.value = _sessionState.value.copy(
                        sessionId = null,
                        items = plan.retainedItems,
                    )
                    detachedTurnCoordinator.runInteractiveDetachedTurn(
                        conversationId = activeId,
                        host = host,
                        auth = auth,
                        workspace = workspace,
                        existingSid = null,
                        prompt = plan.promptToSend,
                        wirePrompt = wirePrompt,
                        assistantVersionMeta = versionMeta,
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
                    withContext(ioDispatcher) {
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
                    ctrl.sendPrompt(
                        text = plan.promptToSend,
                        wirePromptText = wirePrompt,
                        attachments = plan.attachments,
                        assistantVersionMeta = versionMeta,
                    )
                } catch (t: Throwable) {
                    noticeChannel.emit(NoticeScope.CHAT, t.message ?: "SSH session reset failed.", NoticeSeverity.ERROR)
                }
            }
            return
        }

        if (mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val projectName = _activeWorkspacePath.value?.takeUnless { it == "default" || it.isBlank() }
            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            viewModelScope.launch {
                val versionMeta = prepareRewindStorage()
                try {
                    val ctrl = ensureCloudController(activeId, projectName, agyVer, null)
                    val sid = ctrl.startFreshSessionWithItems(projectName ?: "default", currentTitle, plan.retainedItems)
                    withContext(ioDispatcher) {
                        conversationStore.getConversation(activeId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()),
                            )
                        }
                    }
                    try {
                        ctrl.sendPrompt(
                            text = plan.promptToSend,
                            wirePromptText = wirePrompt,
                            attachments = plan.attachments,
                            assistantVersionMeta = versionMeta,
                        )
                    } finally {
                        val updatedSid = ctrl.state.value.sessionId
                        if (!updatedSid.isNullOrBlank() && updatedSid != sid) {
                            withContext(ioDispatcher + NonCancellable) {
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
                    noticeChannel.emit(NoticeScope.CHAT, t.message ?: "Cloud session reset failed.", NoticeSeverity.ERROR)
                }
            }
            return
        }

        viewModelScope.launch {
            if (revertSideEffects && plan.discardedTurnMessageIds.isNotEmpty()) {
                val report = withContext(ioDispatcher) {
                    app.turnRollbackExecutor.rollbackTurns(
                        conversationId = activeId,
                        discardedTurnMessageIds = plan.discardedTurnMessageIds,
                    )
                }
                report.formatUserNotice()?.let { notice ->
                    noticeChannel.emit(
                        NoticeScope.CHAT,
                        notice,
                        if (report.hasIssues) NoticeSeverity.WARNING else NoticeSeverity.SUCCESS,
                    )
                }
                refreshActiveTurnLedger(activeId)
            }
            localController.replaceTimelineItems(plan.retainedItems)
            val versionMeta = prepareRewindStorage()
            try {
                val resolvedSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(activePersonaSlug.value)
                val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                val sid = ctrl.startFreshSessionWithItems(
                    cwd = AgyCliContract.GUEST_WORKSPACE,
                    title = currentTitle,
                    retainedItems = plan.retainedItems,
                )
                applyPersonaDefaults(ctrl, resolvedSlug)
                withContext(ioDispatcher) {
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
                var turnMessageId: String? = null
                try {
                    ctrl.sendPrompt(
                        text = plan.promptToSend,
                        wirePromptText = wirePrompt,
                        attachments = plan.attachments,
                        assistantVersionMeta = versionMeta,
                        onUserMessageCreated = { userItemId ->
                            turnMessageId = userItemId
                            app.activeTurnContext = ActiveTurnContext(activeId, userItemId)
                        },
                    )
                } finally {
                    val createdId = turnMessageId
                    if (createdId != null && app.activeTurnContext?.turnMessageId == createdId) {
                        app.activeTurnContext = null
                    }
                    refreshActiveTurnLedger(activeId)
                }
            } catch (t: Throwable) {
                noticeChannel.emit(NoticeScope.CHAT, t.message ?: "Failed to re-seed local agy session.", NoticeSeverity.ERROR)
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
            val newConvId = withContext(ioDispatcher) {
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
            noticeChannel.emit(NoticeScope.CHAT, "Forked to new chat.", NoticeSeverity.SUCCESS)
        }
    }

    fun saveMessageToMemory(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.seedIfMissing()
                val existing = runCatching { workspaceManager.readFile("MEMORY.md") }.getOrDefault("")
                val updated = MessageActionsHelper.formatMemoryAppend(
                    existingContent = existing,
                    messageText = clean,
                    timestampIso = ConversationStore.nowIso(),
                )
                workspaceManager.writeFile("MEMORY.md", updated)
                mindMemoryCoordinator.setMemoryFiles(workspaceManager.listFiles())
                noticeChannel.emit(NoticeScope.CHAT, "Saved to MEMORY.md", NoticeSeverity.SUCCESS)
            }.onFailure {
                noticeChannel.emit(NoticeScope.CHAT, it.message ?: "Could not save to MEMORY.md.", NoticeSeverity.ERROR)
            }
        }
    }

    fun saveMessageAsNote(title: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val resolvedTitle = title.trim().ifEmpty { MessageActionsHelper.deriveNoteTitle(clean) }
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val created = workspaceManager.createNote(resolvedTitle, clean)
                mindMemoryCoordinator.setMemoryFiles(workspaceManager.listFiles())
                noticeChannel.emit(NoticeScope.CHAT, "Saved to ${created.relativePath}", NoticeSeverity.SUCCESS)
            }.onFailure {
                noticeChannel.emit(NoticeScope.CHAT, it.message ?: "Could not save note.", NoticeSeverity.ERROR)
            }
        }
    }

    private fun sendRemotePrompt(
        conversationId: String,
        prompt: String,
        attachments: List<ComposerAttachment> = emptyList(),
        selectedSkills: List<SkillEntry> = emptyList(),
    ) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: "~"
        viewModelScope.launch {
            val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) } ?: run {
                preserveDraftOnFailure(conversationId, prompt, attachments, selectedSkills)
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
            val auth = hostProjectsCoordinator.loadAuthForHost(host) ?: run {
                preserveDraftOnFailure(conversationId, prompt, attachments, selectedSkills)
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
            val record = withContext(ioDispatcher) { conversationStore.getConversation(conversationId) }
            val existingItems = _sessionState.value.items
            val isFirstTurn = record?.acpSessionId.isNullOrBlank() &&
                existingItems.none { it is TimelineItem.UserMessage }
            val needsSeed = record?.acpSessionId.isNullOrBlank() && existingItems.isNotEmpty()
            val memoryEnabled = projectMemoryEnabled.value
            val compiledBrief = if (isFirstTurn && memoryEnabled) {
                withContext(ioDispatcher) {
                    runCatching { workspaceManager.compileMemoryBrief(projectMemorySelectedFiles.value) }.getOrNull()
                }
            } else {
                null
            }
            val compiledSkills = if (selectedSkills.isNotEmpty()) {
                withContext(ioDispatcher) {
                    InlineSkillCompiler.compileFromWorkspace(
                        workspaceManager = workspaceManager,
                        slugs = selectedSkills.map { it.slug },
                    )
                }
            } else {
                null
            }
            compiledSkills?.warningMessage?.let { warning ->
                _composerNotice.value = warning
            }
            val promptWithSkills = SlashPromptBuilder.assembleInlinePrompt(prompt, compiledSkills)
            if (promptWithSkills.isBlank() && attachments.isEmpty()) {
                return@launch
            }
            val displayPrompt = SlashPromptBuilder.formatDisplayPrompt(prompt, selectedSkills)
            val baseWirePrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = promptWithSkills,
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
                clearDraftAfterDispatch(conversationId, prompt, attachments, selectedSkills)
                detachedTurnCoordinator.runInteractiveDetachedTurn(
                    conversationId = conversationId,
                    host = host,
                    auth = auth,
                    workspace = workspace,
                    existingSid = record?.acpSessionId,
                    prompt = displayPrompt,
                    wirePrompt = wirePrompt,
                    clearDraft = false,
                )
                return@launch
            }

            try {
                val resolvedPersonaSlug = mindMemoryCoordinator.resolveAvailablePersonaSlug(
                    record?.agentId ?: activePersonaSlug.value,
                )
                val activePersona = personas.value.firstOrNull { it.slug == resolvedPersonaSlug }
                    ?: withContext(ioDispatcher) { personaStore.getPersonaBySlug(resolvedPersonaSlug) }
                val personaInstructions = withContext(ioDispatcher) {
                    runCatching { workspaceManager.readPersonaInstructions(resolvedPersonaSlug) }
                        .getOrDefault("")
                        .trim()
                        .takeIf { it.isNotEmpty() }
                }
                val ctrl = ensureRemoteController(
                    conversationId = conversationId,
                    host = host,
                    auth = auth,
                    workspace = workspace,
                    cachedSid = record?.acpSessionId,
                    personaSlug = resolvedPersonaSlug,
                    personaInstructions = personaInstructions,
                    thoughtLevel = activePersona?.defaultThoughtLevel,
                )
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
                    val attachedSid = ctrl.attachOrResume(targetSid, resolvedCwd)
                    applyPersonaDefaults(ctrl, resolvedPersonaSlug)
                    attachedSid
                }
                withContext(ioDispatcher) {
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
                    savedStateHandle[STATE_ACTIVE_WORKSPACE_PATH] = resolvedCwd
                }
                ctrl.sendPrompt(
                    text = displayPrompt,
                    wirePromptText = wirePrompt,
                    attachments = attachments,
                    onDispatched = { clearDraftAfterDispatch(conversationId, prompt, attachments, selectedSkills) },
                )
                if (preferences.autoDistillProjectSessions.value && _activeConversationId.value == conversationId) {
                    distillActiveSessionToDailyLog(silent = true)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                preserveDraftOnFailure(conversationId, prompt, attachments, selectedSkills)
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

    private fun isRemoteSessionBusy(): Boolean =
        remoteSessionPool.hasAnyBusy() || detachedTurnCoordinator.isDetachedTurnActive()

    internal fun ensureRemoteController(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        cachedSid: String?,
        cancelHandoffJob: Boolean = true,
        personaSlug: String = activePersonaSlug.value,
        personaInstructions: String? = null,
        thoughtLevel: String? = null,
    ): AcpSessionController = orchestrationCoordinator.ensureRemoteController(
        conversationId = conversationId,
        host = host,
        auth = auth,
        workspace = workspace,
        cachedSid = cachedSid,
        cancelHandoffJob = cancelHandoffJob,
        cachedTitle = if (_activeConversationId.value == conversationId) _sessionState.value.title else null,
        cachedItems = if (_activeConversationId.value == conversationId) _sessionState.value.items else null,
        personaInstructions = personaInstructions,
        thoughtLevel = thoughtLevel,
    )

    private fun persistRemoteBackgroundSnapshot(
        conversationId: String,
        hostId: String,
        workspacePath: String,
        st: SessionUiState,
        agentId: String? = null,
    ) {
        val fallbackTitle = workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { "Remote Project" }
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = hostId,
                workspacePath = workspacePath,
                agentId = agentId,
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
        agentId: String? = null,
    ) {
        val workspacePath = projectName?.takeIf { it.isNotBlank() } ?: "default"
        val fallbackTitle = projectName?.takeIf { it.isNotBlank() } ?: "Cloud Agent"
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                hostId = null,
                workspacePath = workspacePath,
                agentId = agentId,
                state = st,
                fallbackTitle = fallbackTitle,
                deriveTitleFromFirstUserMessage = false,
            ),
        )
    }

    internal fun scheduleRemoteReconnect() {
        val convId = _activeConversationId.value ?: return
        val handle = remoteSessionPool.get(convId)
        handle?.reconnectJob?.cancel()
        if (!app.networkMonitor.isOnlineNow()) {
            _isReconnecting.value = false
            _isWaitingForNetwork.value = true
            _chatRecoveryState.value = null
            return
        }
        if (handle == null) return
        handle.reconnectJob = viewModelScope.launch {
            _isReconnecting.value = true
            _isWaitingForNetwork.value = false
            try {
                val outcome = SshExecAcpTransport.runReconnectWithBackoff(
                    delaysMs = SshExecAcpTransport.RECONNECT_BACKOFF_DELAYS_MS,
                    shouldContinue = {
                        app.networkMonitor.isOnlineNow() &&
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
                        _isWaitingForNetwork.value = false
                        _chatRecoveryState.value = null
                        triggerOfflineQueueDrainIfReady()
                    }
                    SshExecAcpTransport.ReconnectOutcome.Aborted -> {
                        if (!app.networkMonitor.isOnlineNow() &&
                            _activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                            _activeConversationId.value == convId
                        ) {
                            _isWaitingForNetwork.value = true
                            _chatRecoveryState.value = null
                        }
                    }
                    is SshExecAcpTransport.ReconnectOutcome.Exhausted -> {
                        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                            _activeConversationId.value == convId
                        ) {
                            _isWaitingForNetwork.value = true
                            if (app.networkMonitor.isOnlineNow()) {
                                val transportErr = (remoteSessionPool.get(convId)?.controller?.state?.value?.transportState as? TransportState.Error)?.message
                                _chatRecoveryState.value = ChatErrorMapper.forSshReconnectExhausted(
                                    lastError = outcome.lastError,
                                    rawMessage = transportErr,
                                    hasDraft = _activeDraft.value.isNotBlank() || !lastFailedPrompt.isNullOrBlank(),
                                    canSwitchToBackground = _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT,
                                )
                            } else {
                                _chatRecoveryState.value = null
                            }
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
            val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { hostProjectsCoordinator.loadAuthForHost(it) }
            val record = withContext(ioDispatcher) { conversationStore.getConversation(convId) }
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
                        savedStateHandle[STATE_ACTIVE_WORKSPACE_PATH] = resolvedCwd
                    }
                    withContext(ioDispatcher) {
                        conversationStore.getConversation(convId)?.let { existing ->
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    workspacePath = resolvedCwd,
                                    status = if (existing.status in setOf("evicted", "disconnected")) "idle" else existing.status,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                }.onSuccess {
                    _isWaitingForNetwork.value = false
                    _chatRecoveryState.value = null
                    triggerOfflineQueueDrainIfReady()
                }.onFailure { t ->
                    if (!app.networkMonitor.isOnlineNow()) {
                        _isWaitingForNetwork.value = true
                        _chatRecoveryState.value = null
                    } else {
                        _isWaitingForNetwork.value = true
                        _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                            throwable = t,
                            mode = ConversationRecord.MODE_PROJECT_SSH,
                            hasDraft = _activeDraft.value.isNotBlank() || !lastFailedPrompt.isNullOrBlank(),
                            canSwitchToBackground = _activeAttachMode.value == RemoteAttachMode.ACP_DIRECT,
                        )
                    }
                }
            }
            _isReconnecting.value = false
        }
    }

    fun toggleAttachMode() {
        val next = if (_activeAttachMode.value == RemoteAttachMode.ACP_DIRECT) {
            RemoteAttachMode.SERVER_DETACHED
        } else {
            RemoteAttachMode.ACP_DIRECT
        }
        _activeAttachMode.value = next
        savedStateHandle[STATE_ACTIVE_ATTACH_MODE] = next.storageValue
    }

    fun fetchRemoteDiff() = hostProjectsCoordinator.fetchRemoteDiff()
    fun stageRemoteFile(relativePath: String) = hostProjectsCoordinator.stageRemoteFile(relativePath)
    fun unstageRemoteFile(relativePath: String) = hostProjectsCoordinator.unstageRemoteFile(relativePath)
    fun revertRemoteFile(relativePath: String) = hostProjectsCoordinator.revertRemoteFile(relativePath)
    fun fetchRemoteFiles(query: String) = hostProjectsCoordinator.fetchRemoteFiles(query, forceRefresh = false)
    fun fetchRemoteFiles(query: String, forceRefresh: Boolean) = hostProjectsCoordinator.fetchRemoteFiles(query, forceRefresh)

    fun openBatchDiffReview(batchId: String) {
        refreshBatchDiffReview(batchId)
    }

    fun closeBatchDiffReview() {
        batchDiffFetchJob?.cancel()
        _batchDiffReviewState.value = null
    }

    fun refreshBatchDiffReview(batchId: String) {
        batchDiffFetchJob?.cancel()
        val cachedBatch = orchestrationBatches.value[batchId]
        val initialHosts = cachedBatch?.tasks?.map { task ->
            val isCloud = task.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
            BatchHostDiffState(
                childConversationId = task.childConversationId,
                hostId = null,
                hostLabel = task.hostLabel,
                workspacePath = task.workspacePath,
                isCloud = isCloud,
                stageIndex = task.stageIndex,
                status = task.status,
                outcomeSummary = task.outcomeSummary,
                changedFiles = task.changedFiles,
                diffState = DiffUiState(isLoading = true),
            )
        }.orEmpty()
        _batchDiffReviewState.value = BatchDiffReviewUiState(
            batchId = batchId,
            isLoading = true,
            hosts = initialHosts,
        )
        batchDiffFetchJob = viewModelScope.launch {
            val batch = withContext(ioDispatcher) {
                orchestrationBatches.value[batchId] ?: app.orchestrationBatchStore.getBatch(batchId)
            }
            if (batch == null) {
                _batchDiffReviewState.value = BatchDiffReviewUiState(
                    batchId = batchId,
                    isLoading = false,
                    hosts = emptyList(),
                )
                return@launch
            }
            val resolvedTasks = withContext(ioDispatcher) {
                batch.tasks.map { task ->
                    task to conversationStore.getConversation(task.childConversationId)
                }
            }
            _batchDiffReviewState.value = BatchDiffReviewUiState(
                batchId = batchId,
                isLoading = true,
                hosts = resolvedTasks.map { (task, conv) ->
                    val isCloud = task.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT ||
                        conv?.mode == ConversationRecord.MODE_PROJECT_CLOUD
                    BatchHostDiffState(
                        childConversationId = task.childConversationId,
                        hostId = conv?.hostId,
                        hostLabel = task.hostLabel,
                        workspacePath = conv?.workspacePath?.takeIf { it.isNotBlank() } ?: task.workspacePath,
                        isCloud = isCloud,
                        stageIndex = task.stageIndex,
                        status = task.status,
                        outcomeSummary = task.outcomeSummary,
                        changedFiles = task.changedFiles,
                        diffState = DiffUiState(isLoading = true),
                    )
                },
            )
            val fetchedHosts = coroutineScope {
                resolvedTasks.map { (task, conv) ->
                    async(ioDispatcher) {
                        fetchSingleBatchHostDiff(task, conv)
                    }
                }.awaitAll()
            }
            _batchDiffReviewState.value = BatchDiffReviewUiState(
                batchId = batchId,
                isLoading = false,
                hosts = fetchedHosts,
            )
        }
    }

    private suspend fun fetchSingleBatchHostDiff(
        task: OrchestrationBatchTaskRecord,
        conv: ConversationRecord?,
    ): BatchHostDiffState {
        val isCloud = task.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT ||
            conv?.mode == ConversationRecord.MODE_PROJECT_CLOUD
        val workspacePath = conv?.workspacePath?.takeIf { it.isNotBlank() } ?: task.workspacePath
        val hostId = conv?.hostId

        if (isCloud) {
            return runCatching {
                val timeline = orchestrationCoordinator.loadChildTimelineItems(task.childConversationId)
                val extracted = CloudDiffExtractor.extractFromTimeline(timeline)
                val parsed = withContext(defaultDispatcher) {
                    DiffParser.parseToState(
                        rawDiff = extracted,
                        hostId = null,
                        hostLabel = task.hostLabel,
                        workspacePath = workspacePath,
                        childConversationId = task.childConversationId,
                    )
                }
                BatchHostDiffState(
                    childConversationId = task.childConversationId,
                    hostId = null,
                    hostLabel = task.hostLabel,
                    workspacePath = workspacePath,
                    isCloud = true,
                    stageIndex = task.stageIndex,
                    status = task.status,
                    outcomeSummary = task.outcomeSummary,
                    changedFiles = task.changedFiles,
                    diffState = DiffUiState(parsed = parsed, isLoading = false, errorMessage = null),
                    rawDiff = extracted,
                )
            }.getOrElse { t ->
                if (t is CancellationException) throw t
                BatchHostDiffState(
                    childConversationId = task.childConversationId,
                    hostId = null,
                    hostLabel = task.hostLabel,
                    workspacePath = workspacePath,
                    isCloud = true,
                    stageIndex = task.stageIndex,
                    status = task.status,
                    outcomeSummary = task.outcomeSummary,
                    changedFiles = task.changedFiles,
                    diffState = DiffUiState(
                        isLoading = false,
                        errorMessage = t.message ?: "Could not extract Cloud diff.",
                    ),
                )
            }
        }

        if (hostId.isNullOrBlank()) {
            return BatchHostDiffState(
                childConversationId = task.childConversationId,
                hostId = null,
                hostLabel = task.hostLabel,
                workspacePath = workspacePath,
                isCloud = false,
                stageIndex = task.stageIndex,
                status = task.status,
                outcomeSummary = task.outcomeSummary,
                changedFiles = task.changedFiles,
                diffState = DiffUiState(
                    isLoading = false,
                    errorMessage = "Host or SSH key unavailable.",
                ),
            )
        }

        val result = hostProjectsCoordinator.fetchDiffForHost(hostId, workspacePath)
        return result.fold(
            onSuccess = { rawDiff ->
                val parsed = withContext(defaultDispatcher) {
                    DiffParser.parseToState(
                        rawDiff = rawDiff,
                        hostId = hostId,
                        hostLabel = task.hostLabel,
                        workspacePath = workspacePath,
                        childConversationId = task.childConversationId,
                    )
                }
                BatchHostDiffState(
                    childConversationId = task.childConversationId,
                    hostId = hostId,
                    hostLabel = task.hostLabel,
                    workspacePath = workspacePath,
                    isCloud = false,
                    stageIndex = task.stageIndex,
                    status = task.status,
                    outcomeSummary = task.outcomeSummary,
                    changedFiles = task.changedFiles,
                    diffState = DiffUiState(parsed = parsed, isLoading = false, errorMessage = null),
                    rawDiff = rawDiff,
                )
            },
            onFailure = { t ->
                BatchHostDiffState(
                    childConversationId = task.childConversationId,
                    hostId = hostId,
                    hostLabel = task.hostLabel,
                    workspacePath = workspacePath,
                    isCloud = false,
                    stageIndex = task.stageIndex,
                    status = task.status,
                    outcomeSummary = task.outcomeSummary,
                    changedFiles = task.changedFiles,
                    diffState = DiffUiState(
                        isLoading = false,
                        errorMessage = t.message ?: "Failed to fetch diff over SSH.",
                    ),
                )
            },
        )
    }

    fun stageBatchDiffFile(
        childConversationId: String,
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ) = runBatchDiffGitAction(childConversationId, hostId, workspacePath, relativePath) {
        hostProjectsCoordinator.stageFileForHost(hostId, workspacePath, relativePath)
    }

    fun unstageBatchDiffFile(
        childConversationId: String,
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ) = runBatchDiffGitAction(childConversationId, hostId, workspacePath, relativePath) {
        hostProjectsCoordinator.unstageFileForHost(hostId, workspacePath, relativePath)
    }

    fun revertBatchDiffFile(
        childConversationId: String,
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ) = runBatchDiffGitAction(childConversationId, hostId, workspacePath, relativePath) {
        hostProjectsCoordinator.revertFileForHost(hostId, workspacePath, relativePath)
    }

    private fun runBatchDiffGitAction(
        childConversationId: String,
        hostId: String,
        workspacePath: String,
        relativePath: String,
        action: suspend () -> Result<String>,
    ) {
        val current = _batchDiffReviewState.value ?: return
        val targetHost = current.hosts.firstOrNull { it.childConversationId == childConversationId } ?: return
        if (targetHost.busyFilePath != null) return

        updateBatchHostState(childConversationId) { host ->
            host.copy(
                busyFilePath = relativePath,
                diffState = host.diffState.copy(errorMessage = null),
            )
        }
        viewModelScope.launch {
            val outcome = action()
            outcome.fold(
                onSuccess = { refreshedDiff ->
                    val parsed = withContext(defaultDispatcher) {
                        DiffParser.parseToState(
                            rawDiff = refreshedDiff,
                            hostId = hostId,
                            hostLabel = targetHost.hostLabel,
                            workspacePath = workspacePath,
                            childConversationId = childConversationId,
                        )
                    }
                    updateBatchHostState(childConversationId) { host ->
                        host.copy(
                            busyFilePath = null,
                            rawDiff = refreshedDiff,
                            diffState = DiffUiState(parsed = parsed, isLoading = false, errorMessage = null),
                        )
                    }
                },
                onFailure = { t ->
                    updateBatchHostState(childConversationId) { host ->
                        host.copy(
                            busyFilePath = null,
                            diffState = host.diffState.copy(
                                errorMessage = t.message ?: "Git action failed.",
                            ),
                        )
                    }
                },
            )
        }
    }

    private fun updateBatchHostState(
        childConversationId: String,
        transform: (BatchHostDiffState) -> BatchHostDiffState,
    ) {
        _batchDiffReviewState.update { state ->
            state?.copy(
                hosts = state.hosts.map { host ->
                    if (host.childConversationId == childConversationId) transform(host) else host
                },
            )
        }
    }

    fun submitBatchDiffReview(comments: List<DiffReviewComment>) {
        val grouped = DiffReviewFormatter.groupByConversation(comments)
        if (grouped.isEmpty()) return
        _batchDiffReviewState.update { it?.copy(isSendingReview = true) }
        viewModelScope.launch(ioDispatcher) {
            var dispatched = 0
            val errors = mutableListOf<String>()
            grouped.forEach { (childConvId, formattedPrompt) ->
                runCatching {
                    orchestrationCoordinator.sendRemoteTaskFollowup(
                        conversationId = childConvId,
                        prompt = formattedPrompt,
                        background = false,
                    )
                }.onSuccess {
                    dispatched++
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    errors.add(t.message ?: "Failed to send review to $childConvId")
                }
            }
            _batchDiffReviewState.update { it?.copy(isSendingReview = false) }
            if (errors.isEmpty()) {
                val hostWord = if (dispatched == 1) "host" else "hosts"
                noticeChannel.emit(NoticeScope.CHAT, "Sent review to $dispatched $hostWord.", NoticeSeverity.SUCCESS)
                _batchDiffReviewState.value = null
            } else {
                noticeChannel.emit(NoticeScope.CHAT, errors.first(), NoticeSeverity.ERROR)
            }
        }
    }

    fun dispatchChainedStage2Task(
        batchId: String,
        selectedSourceConversationIds: Set<String>,
        targetHostId: String?,
        targetProjectId: String?,
        targetWorkspacePath: String?,
        instruction: String,
    ) {
        val cleanInstruction = instruction.trim()
        if (cleanInstruction.isEmpty()) {
            noticeChannel.emit(NoticeScope.CHAT, "Enter a Stage 2 instruction first.", NoticeSeverity.ERROR)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val batch = orchestrationBatches.value[batchId] ?: app.orchestrationBatchStore.getBatch(batchId)
            if (batch == null) {
                noticeChannel.emit(NoticeScope.CHAT, "Orchestration batch not found.", NoticeSeverity.ERROR)
                return@launch
            }
            val selectedTasks = batch.tasks.filter { it.childConversationId in selectedSourceConversationIds }
            val cachedHostsById = _batchDiffReviewState.value
                ?.takeIf { it.batchId == batchId }
                ?.hosts
                ?.associateBy { it.childConversationId }
                .orEmpty()

            val sourceContexts = coroutineScope {
                selectedTasks.map { task ->
                    async(ioDispatcher) {
                        val cached = cachedHostsById[task.childConversationId]
                        val rawDiff = cached?.rawDiff?.takeIf { it.isNotBlank() } ?: run {
                            val conv = conversationStore.getConversation(task.childConversationId)
                            fetchSingleBatchHostDiff(task, conv).rawDiff
                        }
                        StageHandoffSourceContext(
                            childConversationId = task.childConversationId,
                            hostLabel = task.hostLabel,
                            workspacePath = task.workspacePath,
                            outcomeSummary = task.outcomeSummary,
                            changedFiles = task.changedFiles,
                            rawDiffExcerpt = rawDiff,
                        )
                    }
                }.awaitAll()
            }

            val stage2Prompt = StageHandoffPromptBuilder.buildStage2Prompt(
                instruction = cleanInstruction,
                selectedSources = sourceContexts,
            )

            val targetLabel = targetProjectId?.let { pid ->
                remoteHostStore.getProject(pid)?.label
            } ?: targetHostId?.let { hid ->
                remoteHostStore.getHost(hid)?.label
            } ?: "remote host"

            val rawArgsJson = buildJsonObject {
                targetHostId?.let { put("host_id", it) }
                targetProjectId?.let { put("project_id", it) }
                targetWorkspacePath?.let { put("workspace_path", it) }
                put("batch_id", batchId)
                put("stage_index", 2)
                put("prompt", stage2Prompt.take(500))
            }.toString()

            val decision = actionGuardBroker.requestApproval(
                toolName = "dispatch_remote_task",
                headline = "Launch Stage 2 on $targetLabel",
                summary = "Carry ${sourceContexts.size} Stage 1 host(s) into $targetLabel: ${cleanInstruction.take(140)}",
                rawArgsJson = rawArgsJson,
                allowSavedRule = false,
            )
            if (decision != ActionGuardDecision.ALLOW_ONCE && decision != ActionGuardDecision.ALLOW_ALWAYS) {
                noticeChannel.emit(NoticeScope.CHAT, "Stage 2 handoff cancelled.", NoticeSeverity.INFO)
                return@launch
            }

            runCatching {
                orchestrationCoordinator.dispatchRemoteTask(
                    hostId = targetHostId,
                    workspacePath = targetWorkspacePath,
                    projectId = targetProjectId,
                    prompt = stage2Prompt,
                    background = false,
                    parentConversationIdOverride = batch.parentConversationId,
                    existingBatchId = batchId,
                    stageIndex = 2,
                )
            }.onSuccess {
                noticeChannel.emit(NoticeScope.CHAT, "Launched Stage 2 on $targetLabel.", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                if (t is CancellationException) throw t
                noticeChannel.emit(NoticeScope.CHAT, t.message ?: "Could not launch Stage 2.", NoticeSeverity.ERROR)
            }
        }
    }

    private fun refreshRunningCloudConversationId() {
        _runningCloudConversationId.value = remoteSessionPool.snapshot()
            .firstOrNull { it.mode == ConversationRecord.MODE_PROJECT_CLOUD && it.isBusy }
            ?.conversationId
    }

    private fun reconnectCloudConversation(
        record: ConversationRecord,
        cachedMessages: List<TimelineItem>,
    ) {
        val cleanProjectName = record.workspacePath.takeUnless { it == "default" || it.isBlank() }
        val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
        viewModelScope.launch {
            _isReconnecting.value = true
            _chatRecoveryState.value = null
            runCatching {
                val ctrl = ensureCloudController(
                    conversationId = record.conversationId,
                    projectName = cleanProjectName,
                    agyVersion = agyVer,
                    cachedSid = record.acpSessionId,
                    projectId = record.projectId,
                    targetLabel = record.title,
                )
                if (ctrl.state.value.items.isEmpty() && cachedMessages.isNotEmpty()) {
                    ctrl.restoreCachedView(record.acpSessionId, record.title, cachedMessages)
                }
                val sid = ctrl.attachOrResume(record.acpSessionId, cleanProjectName ?: "default")
                withContext(ioDispatcher + NonCancellable) {
                    conversationStore.getConversation(record.conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid || existing.status in setOf("evicted", "disconnected")) {
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = sid,
                                    status = "idle",
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                        }
                    }
                }
            }.onFailure { t ->
                if (t is CancellationException) throw t
                _chatRecoveryState.value = ChatErrorMapper.mapRecoveryError(
                    throwable = t,
                    mode = ConversationRecord.MODE_PROJECT_CLOUD,
                    hasDraft = _activeDraft.value.isNotBlank(),
                )
            }
            _isReconnecting.value = false
        }
    }

    internal fun teardownRemoteHandles(
        handles: List<RemoteSessionHandle>,
        cancelExecutionJob: Boolean = true,
        teardownScope: CoroutineScope = app.appScope,
        reason: String? = null,
    ) {
        orchestrationCoordinator.teardownRemoteHandles(
            handles = handles,
            cancelExecutionJob = cancelExecutionJob,
            teardownScope = teardownScope,
            reason = reason,
        )
    }

    internal fun detachAllRemoteSessions(teardownScope: CoroutineScope = app.appScope) {
        _isReconnecting.value = false
        _isWaitingForNetwork.value = false
        _runningCloudConversationId.value = null
        orchestrationCoordinator.detachAllRemoteSessions(teardownScope = teardownScope)
    }

    fun cancelTurn() {
        actionGuardBroker.cancelAll()
        val activeId = _activeConversationId.value
        if (activeId != null) {
            remoteSessionPool.get(activeId)?.executionJob?.cancel()
            detachedTurnCoordinator.cancelTurn(activeId)
        } else {
            detachedTurnCoordinator.cancelActiveTurn()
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
                    val record = if (activeId != null) withContext(ioDispatcher) { conversationStore.getConversation(activeId) } else null
                    val cwd = if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
                        _activeWorkspacePath.value ?: "~"
                    } else AgyCliContract.GUEST_WORKSPACE
                    ctrl.attachOrResume(record?.acpSessionId, cwd)
                }
                val updated = ctrl.setConfigOption(configId, value)
                updateModelCatalogFromConfigOptions(updated)
                if (configId.equals("model", ignoreCase = true)) {
                    _personaModelWarning.value = null
                }
            } catch (t: Throwable) {
                noticeChannel.emit(NoticeScope.CHAT, ChatErrorMapper.mapConfigError(t), NoticeSeverity.ERROR)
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
        remoteSessionPool.remove(conversationId)?.let { teardownRemoteHandles(listOf(it)) }
        persistenceScheduler.cancel(conversationId)
        keystrokeCoordinator.cancelDraft(conversationId)
        viewModelScope.launch(ioDispatcher) {
            conversationStore.deleteConversation(conversationId)
            attachmentStagingManager.cleanupUnreferencedFiles(conversationStore.listReferencedAttachmentPaths())
            if (_activeConversationId.value == conversationId) {
                setActiveConversationState(conversationId = null)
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
            viewModelScope.launch(ioDispatcher) { mcpDiagnosticsCoordinator.refreshPermissionRulesSync() }
        }
    }

    fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) = preferences.setToolGroupEnabled(group, enabled)

    fun setAmbientScreenCaptureEnabled(enabled: Boolean) {
        preferences.setAmbientScreenCaptureEnabled(enabled)
        if (!enabled) {
            us.snakepit.agynt.accessibility.AgyntAccessibilityService.clearPriorScreenSnapshot()
            voiceEngine.setAttachedPriorScreen(null)
        }
    }

    fun addAmbientExcludedPackage(packageName: String): Boolean {
        val added = preferences.addAmbientExcludedPackage(packageName)
        if (added) {
            val clean = packageName.trim()
            us.snakepit.agynt.accessibility.AgyntAccessibilityService.clearPriorScreenSnapshotIfPackageMatches(clean)
            if (voiceEngine.state.value.attachedPriorScreen?.packageName.equals(clean, ignoreCase = true)) {
                voiceEngine.setAttachedPriorScreen(null)
            }
        }
        return added
    }

    fun removeAmbientExcludedPackage(packageName: String) {
        preferences.removeAmbientExcludedPackage(packageName)
    }

    fun dismissAttachedPriorScreen() {
        voiceEngine.setAttachedPriorScreen(null)
        us.snakepit.agynt.accessibility.AgyntAccessibilityService.clearPriorScreenSnapshot()
    }
    fun refreshUiRecipes() {
        viewModelScope.launch(ioDispatcher) {
            _uiRecipes.value = runCatching { uiRecipeStore.listRecipes() }.getOrDefault(emptyList())
        }
    }

    fun startUiRecipeRecording() {
        if (PhoneToolGroup.ACCESSIBILITY !in enabledToolGroups.value) {
            noticeChannel.emit(
                NoticeScope.MIND,
                "Enable Screen Automation in Phone Tools before recording a UI recipe.",
                NoticeSeverity.ERROR,
            )
            return
        }
        val service = AgyntAccessibilityService.instance
        if (service == null) {
            noticeChannel.emit(
                NoticeScope.MIND,
                "Agynt Accessibility Service is not connected. Enable it in Android Accessibility Settings.",
                NoticeSeverity.ERROR,
            )
            return
        }
        service.startRecording()
        noticeChannel.emit(
            NoticeScope.MIND,
            "Recording UI workflow. Switch to the target app and tap Stop on the floating pill when done.",
            NoticeSeverity.INFO,
        )
    }

    fun stopUiRecipeRecording() {
        val service = AgyntAccessibilityService.instance
        if (service == null) {
            noticeChannel.emit(NoticeScope.MIND, "No active recording session.", NoticeSeverity.INFO)
            return
        }
        val draft = service.stopRecording(openEditorInApp = false)
        AgyntAccessibilityService.consumeCompletedRecordingDraft()
        if (draft != null) {
            _editingUiRecipe.value = draft
            selectTab(AgyntTab.MIND)
            selectMindSection(MindSection.TOOLS)
        }
    }

    fun openUiRecipeEditor(recipe: UiRecipe) {
        _editingUiRecipe.value = recipe
    }

    fun dismissUiRecipeEditor() {
        _editingUiRecipe.value = null
    }

    fun saveUiRecipe(recipe: UiRecipe) {
        val sanitized = UiRecipeSanitizer.sanitize(recipe)
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                uiRecipeStore.upsertRecipe(sanitized)
                _uiRecipes.value = uiRecipeStore.listRecipes()
            }.onSuccess {
                _editingUiRecipe.value = null
                noticeChannel.emit(
                    NoticeScope.MIND,
                    "Saved UI recipe \"${sanitized.name}\".",
                    NoticeSeverity.SUCCESS,
                )
            }.onFailure { err ->
                noticeChannel.emit(
                    NoticeScope.MIND,
                    "Failed to save UI recipe: ${err.message ?: "unknown error"}",
                    NoticeSeverity.ERROR,
                )
            }
        }
    }

    fun deleteUiRecipe(recipeId: String) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                uiRecipeStore.deleteRecipe(recipeId)
                _uiRecipes.value = uiRecipeStore.listRecipes()
            }.onSuccess {
                if (_editingUiRecipe.value?.recipeId == recipeId) {
                    _editingUiRecipe.value = null
                }
                noticeChannel.emit(NoticeScope.MIND, "Deleted UI recipe.", NoticeSeverity.INFO)
            }.onFailure { err ->
                noticeChannel.emit(
                    NoticeScope.MIND,
                    "Failed to delete UI recipe: ${err.message ?: "unknown error"}",
                    NoticeSeverity.ERROR,
                )
            }
        }
    }

    fun refreshWebSearchSavedKeys() {
        viewModelScope.launch(ioDispatcher) {
            val saved = WebSearchProvider.entries
                .filter { it.requiresApiKey }
                .filter { provider ->
                    runCatching {
                        !mcpSecretVault.loadSecret(AgyntPreferences.webSearchVaultKeyRef(provider))?.bearerToken.isNullOrBlank()
                    }.getOrDefault(false)
                }
                .toSet()
            _webSearchSavedKeyProviders.value = saved
        }
    }

    fun saveWebSearchConfig(
        provider: WebSearchProvider,
        apiKeyInput: String?,
        searxngUrl: String,
        clearApiKey: Boolean = false,
    ) {
        val cleanUrl = searxngUrl.trim().trimEnd('/')
        if (provider == WebSearchProvider.SEARXNG && cleanUrl.isNotEmpty()) {
            val validScheme = runCatching { WebResearchEngine.validateHttpScheme(cleanUrl) }.isSuccess
            if (!validScheme) {
                noticeChannel.emit(NoticeScope.MIND, "SearXNG URL must start with http:// or https://.", NoticeSeverity.ERROR)
                return
            }
        }
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                preferences.setWebSearchConfig(provider, cleanUrl)
                if (provider.requiresApiKey) {
                    val keyRef = AgyntPreferences.webSearchVaultKeyRef(provider)
                    val trimmedKey = apiKeyInput?.trim().orEmpty()
                    when {
                        clearApiKey -> mcpSecretVault.deleteSecret(keyRef)
                        trimmedKey.isNotEmpty() -> mcpSecretVault.storeSecret(
                            keyRef,
                            StoredMcpSecret(bearerToken = trimmedKey),
                        )
                    }
                }
                val saved = WebSearchProvider.entries
                    .filter { it.requiresApiKey }
                    .filter { p ->
                        runCatching {
                            !mcpSecretVault.loadSecret(AgyntPreferences.webSearchVaultKeyRef(p))?.bearerToken.isNullOrBlank()
                        }.getOrDefault(false)
                    }
                    .toSet()
                _webSearchSavedKeyProviders.value = saved
                _webSearchTestResult.value = null
                noticeChannel.emit(
                    NoticeScope.MIND,
                    "Saved web search settings (${provider.label}).",
                    NoticeSeverity.SUCCESS,
                )
            }.onFailure { err ->
                noticeChannel.emit(
                    NoticeScope.MIND,
                    "Failed to save web search settings: ${err.message ?: err::class.java.simpleName}",
                    NoticeSeverity.ERROR,
                )
            }
        }
    }

    fun testWebSearchConnection(
        provider: WebSearchProvider,
        apiKeyOverride: String?,
        searxngUrl: String,
    ) {
        if (_webSearchTestInProgress.value) return
        _webSearchTestInProgress.value = true
        _webSearchTestResult.value = null
        viewModelScope.launch(ioDispatcher) {
            try {
                val resolvedKey = when {
                    !provider.requiresApiKey -> null
                    !apiKeyOverride.isNullOrBlank() -> apiKeyOverride.trim()
                    else -> runCatching {
                        mcpSecretVault.loadSecret(AgyntPreferences.webSearchVaultKeyRef(provider))?.bearerToken
                    }.getOrNull()
                }
                val draftConfig = WebSearchConfig(
                    provider = provider,
                    apiKey = resolvedKey,
                    searxngUrl = searxngUrl.trim().trimEnd('/'),
                )
                val outcome = app.webResearchEngine.executeSearch(
                    query = "Android Kotlin",
                    maxResults = 2,
                    config = draftConfig,
                    allowFallback = false,
                )
                val msg = if (outcome.results.isEmpty()) {
                    "${provider.label} responded with 0 results."
                } else {
                    "${provider.label} connected (${outcome.results.size} result${if (outcome.results.size == 1) "" else "s"})."
                }
                _webSearchTestResult.value = WebSearchTestResult(success = true, message = msg)
            } catch (t: Throwable) {
                _webSearchTestResult.value = WebSearchTestResult(
                    success = false,
                    message = "${provider.label} test failed: ${t.message ?: t::class.java.simpleName}",
                )
            } finally {
                _webSearchTestInProgress.value = false
            }
        }
    }

    fun clearWebSearchTestResult() {
        _webSearchTestResult.value = null
    }

    // ── Persona, Memory & Skills (Delegated) ─────────────────────────────────

    suspend fun readPersonaInstructions(slug: String): String = mindMemoryCoordinator.readPersonaInstructions(slug)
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
        allowedMcpServerIds: Set<String> = emptySet(),
    ) = mindMemoryCoordinator.savePersona(
        existingPersonaId = existingPersonaId,
        displayName = displayName,
        slugInput = slugInput,
        description = description,
        iconKey = iconKey,
        defaultModelId = defaultModelId,
        defaultThoughtLevel = defaultThoughtLevel,
        enabledToolGroups = enabledToolGroups,
        instructions = instructions,
        switchAfterCreate = switchAfterCreate,
        allowedMcpServerIds = allowedMcpServerIds,
    )
    fun duplicatePersona(personaId: String) = mindMemoryCoordinator.duplicatePersona(personaId)
    fun deletePersona(personaId: String) = mindMemoryCoordinator.deletePersona(personaId)
    fun refreshPersonas() = mindMemoryCoordinator.refreshPersonas()

    fun savePromptSnippet(
        existingSnippetId: String?,
        kind: PromptSnippetKind,
        title: String,
        triggerSlug: String,
        content: String,
        personaSlug: String?,
        enabled: Boolean = true,
    ) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                val existing = existingSnippetId?.let { promptSnippetStore.getSnippetById(it) }
                val record = PromptSnippetRecord(
                    snippetId = existing?.snippetId ?: "",
                    kind = kind,
                    title = title,
                    triggerSlug = triggerSlug,
                    content = content,
                    personaSlug = personaSlug,
                    enabled = enabled,
                    createdAt = existing?.createdAt.orEmpty(),
                )
                promptSnippetStore.upsertSnippet(record)
                refreshPromptSnippetsSync()
                val label = if (kind == PromptSnippetKind.QUICK_PHRASE) "quick phrase" else "instruction card"
                val verb = if (existing == null) "Saved" else "Updated"
                noticeChannel.emit(NoticeScope.MIND, "$verb $label \"${record.title.trim()}\".", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                noticeChannel.emit(NoticeScope.MIND, t.message ?: "Failed to save snippet.", NoticeSeverity.ERROR)
            }
        }
    }

    fun togglePromptSnippetEnabled(snippetId: String, enabled: Boolean) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                promptSnippetStore.setSnippetEnabled(snippetId, enabled)
                refreshPromptSnippetsSync()
            }.onFailure { t ->
                noticeChannel.emit(NoticeScope.CHAT, t.message ?: "Could not update instruction card.", NoticeSeverity.ERROR)
            }
        }
    }

    fun deletePromptSnippet(snippetId: String) {
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                promptSnippetStore.deleteSnippet(snippetId)
                refreshPromptSnippetsSync()
                noticeChannel.emit(NoticeScope.MIND, "Deleted snippet.", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                noticeChannel.emit(NoticeScope.MIND, t.message ?: "Could not delete snippet.", NoticeSeverity.ERROR)
            }
        }
    }

    private fun refreshPromptSnippetsSync() {
        _promptSnippets.value = runCatching { promptSnippetStore.listSnippets() }.getOrDefault(emptyList())
    }
    fun revokePermissionRule(ruleId: String) = mcpDiagnosticsCoordinator.revokePermissionRule(ruleId)
    fun refreshMemoryFiles() = mindMemoryCoordinator.refreshMemoryFiles()
    fun distillActiveSessionToDailyLog(silent: Boolean = false) = mindMemoryCoordinator.distillActiveSessionToDailyLog(silent)
    fun startMemoryConsolidation() = mindMemoryCoordinator.startMemoryConsolidation()
    fun dismissMemoryConsolidation() = mindMemoryCoordinator.dismissMemoryConsolidation()
    fun applyMemoryConsolidation(
        approvedMergeIds: Set<String>,
        approvedPruneIds: Set<String>,
        approvedSkillIds: Set<String>,
    ) = mindMemoryCoordinator.applyMemoryConsolidation(approvedMergeIds, approvedPruneIds, approvedSkillIds)
    fun approvePendingMemoryFact(factId: String, editedText: String) = mindMemoryCoordinator.approvePendingMemoryFact(factId, editedText)
    fun dismissPendingMemoryFact(factId: String) = mindMemoryCoordinator.dismissPendingMemoryFact(factId)
    fun dismissAllPendingMemoryFacts() = mindMemoryCoordinator.dismissAllPendingMemoryFacts()
    suspend fun readMemoryFile(relativePath: String): String = mindMemoryCoordinator.readMemoryFile(relativePath)
    fun openMemoryEditor(entry: MemoryFileEntry) = mindMemoryCoordinator.openMemoryEditor(entry)
    fun retryMemoryEditor() = mindMemoryCoordinator.retryMemoryEditor()
    fun closeMemoryEditor() = mindMemoryCoordinator.closeMemoryEditor()
    fun saveMemoryFile(relativePath: String, content: String) = mindMemoryCoordinator.saveMemoryFile(relativePath, content)
    fun createNote(title: String, content: String) = mindMemoryCoordinator.createNote(title, content)
    fun deleteMemoryFile(relativePath: String) = mindMemoryCoordinator.deleteMemoryFile(relativePath)
    fun inspectMemoryZip(uri: Uri) = mindMemoryCoordinator.inspectMemoryZip(uri)
    fun confirmMemoryZipImport() = mindMemoryCoordinator.confirmMemoryZipImport()
    fun dismissMemoryZipPreview() = mindMemoryCoordinator.dismissMemoryZipPreview()
    fun undoPendingDeletion(actionId: String? = null) {
        val current = _pendingUndoAction.value ?: return
        if (actionId != null && current.id != actionId) return
        _pendingUndoAction.value = null
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                when (current) {
                    is PendingUndoAction.MemoryFile -> {
                        mindMemoryCoordinator.restoreDeletedMemoryFile(current.relativePath, current.content)
                    }
                    is PendingUndoAction.Routine -> {
                        routinePushCoordinator.restoreDeletedRoutine(current.record)
                    }
                    is PendingUndoAction.InboxItem -> {
                        routinePushCoordinator.restoreDeletedInboxItem(current.record)
                    }
                }
            }.onFailure { err ->
                noticeChannel.emit(
                    NoticeScope.MIND,
                    err.message ?: "Could not restore deleted item.",
                    NoticeSeverity.ERROR,
                )
            }
        }
    }
    fun clearPendingUndo(actionId: String? = null) {
        val current = _pendingUndoAction.value ?: return
        if (actionId == null || current.id == actionId) {
            _pendingUndoAction.value = null
        }
    }
    fun searchMemory(query: String) = mindMemoryCoordinator.searchMemory(query)
    fun exportMemoryZip(uri: Uri) = mindMemoryCoordinator.exportMemoryZip(uri)
    fun importMemoryZip(uri: Uri) = mindMemoryCoordinator.importMemoryZip(uri)
    fun completePersonalization() = mindMemoryCoordinator.completePersonalization()
    fun applyPersonalization(assistantName: String, tone: AssistantTone, preserveRestoredSoul: Boolean = false) =
        mindMemoryCoordinator.applyPersonalization(assistantName, tone, preserveRestoredSoul)
    fun refreshSkills() = mindMemoryCoordinator.refreshSkills()
    suspend fun readSkill(slug: String): String = mindMemoryCoordinator.readSkill(slug)
    suspend fun readSkillBundleFile(slug: String, relativePath: String): SkillBundleFileContent =
        mindMemoryCoordinator.readSkillBundleFile(slug, relativePath)
    fun createSkill(name: String, description: String, instructions: String = "") = mindMemoryCoordinator.createSkill(name, description, instructions)
    fun saveSkill(slug: String, markdown: String) = mindMemoryCoordinator.saveSkill(slug, markdown)
    fun setSkillEnabled(slug: String, enabled: Boolean) = mindMemoryCoordinator.setSkillEnabled(slug, enabled)
    fun deleteSkill(slug: String) = mindMemoryCoordinator.deleteSkill(slug)
    fun importSkillMarkdown(markdown: String) = mindMemoryCoordinator.importSkillMarkdown(markdown)
    fun importSkillFile(uri: Uri) = mindMemoryCoordinator.importSkillFile(uri)
    fun importSkillFromGitHub(url: String) = mindMemoryCoordinator.importSkillFromGitHub(url)

    private fun queryUriDisplayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    // ── Encrypted Full-Workspace Backup, WebDAV Sync & Snapshots (Delegated) ─

    fun saveWebDavConfig(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) = backupCoordinator.saveWebDavConfig(
        serverUrl,
        remotePath,
        username,
        password,
        backupPassphrase,
        autoSyncEnabled,
        syncIntervalHours,
    )
    fun testWebDavConnection(serverUrl: String, remotePath: String, username: String, password: String?) =
        backupCoordinator.testWebDavConnection(serverUrl, remotePath, username, password)
    fun saveS3Config(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) = backupCoordinator.saveS3Config(
        endpointUrl,
        bucket,
        region,
        prefix,
        accessKeyId,
        secretAccessKey,
        backupPassphrase,
        autoSyncEnabled,
        syncIntervalHours,
    )
    fun testS3Connection(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
    ) = backupCoordinator.testS3Connection(endpointUrl, bucket, region, prefix, accessKeyId, secretAccessKey)
    fun backupNowToWebDav(passphraseOverride: String? = null) = backupCoordinator.backupNowToWebDav(passphraseOverride)
    fun refreshRemoteBackups() = backupCoordinator.refreshRemoteBackups()
    fun listRemoteBackupsForConfig(config: CloudBackupConfig) = backupCoordinator.listRemoteBackupsForConfig(config)
    fun restoreFromWebDav(entry: RemoteBackupEntry, passphrase: String, mode: RestoreMode) =
        backupCoordinator.restoreFromWebDav(entry, passphrase, mode)
    fun restoreFromRemoteConfig(
        config: CloudBackupConfig,
        entry: RemoteBackupEntry,
        passphrase: String,
        mode: RestoreMode,
    ) = backupCoordinator.restoreFromRemoteConfig(config, entry, passphrase, mode)
    fun exportEncryptedBackup(uri: Uri, passphrase: String) = backupCoordinator.exportEncryptedBackup(uri, passphrase)
    fun restoreFromLocalUri(uri: Uri, passphrase: String?, mode: RestoreMode) =
        backupCoordinator.restoreFromLocalUri(uri, passphrase, mode)
    internal suspend fun handleInspectedRestore(
        bytes: ByteArray,
        passphrase: String?,
        mode: RestoreMode,
        sourceLabel: String,
        diff: BackupSecurityDiff,
    ) = backupCoordinator.handleInspectedRestore(bytes, passphrase, mode, sourceLabel, diff)
    fun rollbackToSnapshot(snapshotId: String) = backupCoordinator.rollbackToSnapshot(snapshotId)
    fun dismissRestoredSshNotice() = backupCoordinator.dismissRestoredSshNotice()
    fun openExternalImportWizard() = backupCoordinator.openExternalImportWizard()
    fun inspectExternalImportUri(uri: Uri) = backupCoordinator.inspectExternalImportUri(uri)
    fun commitExternalImport(selection: us.snakepit.agynt.backup.ExternalImportSelection) =
        backupCoordinator.commitExternalImport(selection)
    fun resetExternalImportToPicker() = backupCoordinator.resetExternalImportToPicker()
    fun dismissExternalImport() = backupCoordinator.dismissExternalImport()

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

    // ── MCP Servers, Diagnostics & Maintenance (Delegated) ───────────────────

    fun sleepRuntimeNow() = mcpDiagnosticsCoordinator.sleepRuntimeNow()
    fun reloadRuntimeForMcp() = mcpDiagnosticsCoordinator.reloadRuntimeForMcp()
    suspend fun loadMcpServerSecret(serverId: String): StoredMcpSecret = mcpDiagnosticsCoordinator.loadMcpServerSecret(serverId)
    fun saveMcpServer(draft: McpServerDraft) = mcpDiagnosticsCoordinator.saveMcpServer(draft)
    fun toggleMcpServerEnabled(serverId: String, enabled: Boolean) = mcpDiagnosticsCoordinator.toggleMcpServerEnabled(serverId, enabled)
    fun deleteMcpServer(serverId: String) = mcpDiagnosticsCoordinator.deleteMcpServer(serverId)
    fun testMcpServerConnection(draft: McpServerDraft) = mcpDiagnosticsCoordinator.testMcpServerConnection(draft)
    fun clearMcpTestResult() = mcpDiagnosticsCoordinator.clearMcpTestResult()
    fun importMcpServers(parsedServers: List<ParsedMcpServer>) = mcpDiagnosticsCoordinator.importMcpServers(parsedServers)
    fun refreshStorageUsageIfNeeded(force: Boolean = false) = mcpDiagnosticsCoordinator.refreshStorageUsageIfNeeded(force)
    fun updateAgyCli() = mcpDiagnosticsCoordinator.updateAgyCli()
    fun pruneOldBackups() = mcpDiagnosticsCoordinator.pruneOldBackups()
    fun runSystemDoctor() = mcpDiagnosticsCoordinator.runSystemDoctor()
    fun buildRedactedDiagnosticsBundle(): String = mcpDiagnosticsCoordinator.buildRedactedDiagnosticsBundle()
    fun compactConversations() = mcpDiagnosticsCoordinator.compactConversations()

    fun signOut() {
        viewModelScope.launch {
            idleReaper.cancel()
            cancelActionGuardsIfInitialized()
            detachAllRemoteSessions()
            AgyntSessionService.stop(app)
            localController.closeSession()
            setActiveConversationState(conversationId = null)
            cancelAuthFlowIfInitialized()
            runtimeManager.signOut()
        }
    }

    private fun cancelActionGuardsIfInitialized() {
        if (actionGuardBrokerDelegate.isInitialized()) {
            actionGuardBroker.cancelAll()
        }
    }

    private fun cancelAuthFlowIfInitialized() {
        if (authFlowDelegate.isInitialized()) {
            authFlow.cancel()
        }
    }

    fun clearStatusMessage() = noticeChannel.clearLegacyStatus()

    val hasPromptedNotifications: Boolean
        get() = preferences.hasPromptedNotifications

    fun markNotificationsPrompted() = preferences.markNotificationsPrompted()

    private fun sendCloudPrompt(
        conversationId: String,
        prompt: String,
        selectedSkills: List<SkillEntry> = emptyList(),
    ) {
        val projectName = _activeWorkspacePath.value?.takeUnless { it == "default" || it.isBlank() }
        viewModelScope.launch {
            val record = withContext(ioDispatcher) { conversationStore.getConversation(conversationId) }
            val existingItems = _sessionState.value.items
            val isFirstTurn = record?.acpSessionId.isNullOrBlank() &&
                existingItems.none { it is TimelineItem.UserMessage }
            val needsSeed = record?.acpSessionId.isNullOrBlank() && existingItems.isNotEmpty()
            val memoryEnabled = projectMemoryEnabled.value
            val compiledBrief = if (isFirstTurn && memoryEnabled) {
                withContext(ioDispatcher) {
                    runCatching { workspaceManager.compileMemoryBrief(projectMemorySelectedFiles.value) }.getOrNull()
                }
            } else {
                null
            }
            val compiledSkills = if (selectedSkills.isNotEmpty()) {
                withContext(ioDispatcher) {
                    InlineSkillCompiler.compileFromWorkspace(
                        workspaceManager = workspaceManager,
                        slugs = selectedSkills.map { it.slug },
                    )
                }
            } else {
                null
            }
            compiledSkills?.warningMessage?.let { warning ->
                _composerNotice.value = warning
            }
            val promptWithSkills = SlashPromptBuilder.assembleInlinePrompt(prompt, compiledSkills)
            if (promptWithSkills.isBlank()) {
                return@launch
            }
            val displayPrompt = SlashPromptBuilder.formatDisplayPrompt(prompt, selectedSkills)
            val baseWirePrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = promptWithSkills,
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
                withContext(ioDispatcher) {
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid) {
                            conversationStore.upsertConversation(existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()))
                        }
                    }
                }
                try {
                    ctrl.sendPrompt(displayPrompt, wirePrompt) {
                        clearDraftAfterDispatch(conversationId, prompt, sentSkills = selectedSkills)
                    }
                } finally {
                    val updatedSid = ctrl.state.value.sessionId
                    if (!updatedSid.isNullOrBlank() && updatedSid != sid) {
                        withContext(ioDispatcher + NonCancellable) {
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
                preserveDraftOnFailure(conversationId, prompt, skills = selectedSkills)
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

    internal fun isCloudSessionBusy(): Boolean = remoteSessionPool.snapshot().any {
        it.mode == ConversationRecord.MODE_PROJECT_CLOUD && it.isBusy
    }

    internal fun ensureCloudController(
        conversationId: String,
        projectName: String?,
        agyVersion: String,
        cachedSid: String?,
        projectId: String? = null,
        targetLabel: String? = null,
    ): AcpSessionController = orchestrationCoordinator.ensureCloudController(
        conversationId = conversationId,
        projectName = projectName,
        agyVersion = agyVersion,
        cachedSid = cachedSid,
        projectId = projectId,
        targetLabel = targetLabel,
        cachedTitle = if (_activeConversationId.value == conversationId) _sessionState.value.title else null,
        cachedItems = if (_activeConversationId.value == conversationId) _sessionState.value.items else null,
        onBeforeRun = { app.syncMcpConfig(personaSlug = activePersonaSlug.value) },
        personaInstructionsProvider = {
            val slug = runCatching { conversationStore.getConversation(conversationId)?.agentId }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: activePersonaSlug.value
            runCatching { workspaceManager.readPersonaInstructions(slug) }
                .getOrDefault("")
                .trim()
                .takeIf { it.isNotEmpty() }
        },
        thoughtLevelProvider = {
            val slug = runCatching { conversationStore.getConversation(conversationId)?.agentId }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: activePersonaSlug.value
            val persona = personas.value.firstOrNull { it.slug == slug }
                ?: runCatching { personaStore.getPersonaBySlug(slug) }.getOrNull()
            persona?.defaultThoughtLevel?.takeIf { it.isNotBlank() }
        },
    )

    private fun detachLocalControllerForCleared(teardownScope: CoroutineScope = app.appScope) {
        localStateObserverJob?.cancel()
        localStateObserverJob = null
        val old = localController
        teardownScope.launch(ioDispatcher + NonCancellable) { runCatching { old.disconnectPreservingView() } }
    }

    // ── Voice Mode, Routines, Inbox, ntfy Push & Quota ──────────────────────

    internal var priorScreenSnapshotConsumer: () -> us.snakepit.agynt.accessibility.PriorScreenSnapshot? = {
        us.snakepit.agynt.accessibility.AgyntAccessibilityService.consumeFreshPriorScreenSnapshot()
    }

    fun startVoiceMode(
        isolateLocalSession: Boolean = false,
        allowPlaybackOnly: Boolean = false,
        forcePlaybackOnly: Boolean = false,
        attachPriorScreenContext: Boolean = false,
    ) {
        _voiceRecoveryBanner.value = null
        val snapshotToAttach = if (attachPriorScreenContext && preferences.ambientScreenCaptureEnabled.value) {
            priorScreenSnapshotConsumer()
        } else {
            null
        }
        if (isolateLocalSession) {
            setCurrentTabState(AgyntTab.CHAT)
            val alreadyInIsolatedLocal = _activeConversationId.value != null &&
                _activeConversationId.value == isolatedVoiceConversationId &&
                _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL
            if (!alreadyInIsolatedLocal) {
                startNewConversation(initialTitle = "Local Voice")
                isolatedVoiceConversationId = _activeConversationId.value
            }
            voiceEngine.setSessionScope(VoiceSessionScope.LOCAL_ISOLATED, "Local Voice · Isolated")
        } else {
            if (_activeConversationId.value == null) {
                setCurrentTabState(AgyntTab.CHAT)
                startNewConversation()
            }
            val (scope, label) = resolveVoiceSessionScope()
            voiceEngine.setSessionScope(scope, label)
        }
        voiceEngine.setAttachedPriorScreen(snapshotToAttach)
        voiceEngine.startVoiceMode(
            allowPlaybackOnly = allowPlaybackOnly,
            forcePlaybackOnly = forcePlaybackOnly,
        )
    }

    private fun resolveVoiceSessionScope(): Pair<VoiceSessionScope, String> = when (_activeConversationMode.value) {
        ConversationRecord.MODE_PROJECT_SSH -> {
            val host = _activeHostLabel.value?.takeIf { it.isNotBlank() } ?: "Remote"
            VoiceSessionScope.REMOTE_SSH to "SSH · $host"
        }
        ConversationRecord.MODE_PROJECT_CLOUD -> VoiceSessionScope.CLOUD to "Cloud Voice"
        else -> {
            if (_activeConversationId.value != null && _activeConversationId.value == isolatedVoiceConversationId) {
                VoiceSessionScope.LOCAL_ISOLATED to "Local Voice · Isolated"
            } else {
                VoiceSessionScope.LOCAL to "Local Voice"
            }
        }
    }

    fun playUnreadBriefings(
        startItemId: String? = null,
        fallbackItem: InboxItemRecord? = null,
        isolateLocalSession: Boolean = false,
        forcePlaybackOnly: Boolean = false,
    ) {
        val shouldIsolate = isolateLocalSession ||
            _activeConversationMode.value != ConversationRecord.MODE_ASSISTANT_LOCAL
        if (!voiceEngine.state.value.isActive || shouldIsolate) {
            startVoiceMode(
                isolateLocalSession = shouldIsolate,
                allowPlaybackOnly = true,
                forcePlaybackOnly = forcePlaybackOnly,
            )
        }
        viewModelScope.launch {
            val briefingItems = withContext(ioDispatcher) {
                val unread = routineStore.listInboxItems(unreadOnly = true)
                val sourceItems = when {
                    unread.isNotEmpty() && (startItemId == null || unread.any { it.itemId == startItemId }) -> unread
                    fallbackItem != null -> listOf(fallbackItem) + unread.filterNot { it.itemId == fallbackItem.itemId }
                    else -> unread
                }
                sourceItems.map { rec ->
                    VoiceBriefingItem(
                        itemId = rec.itemId,
                        title = rec.title,
                        summaryMarkdown = rec.summaryMarkdown,
                        spokenSummary = VoiceSpeechFormatter.toSpokenText(rec.summaryMarkdown),
                        conversationId = rec.conversationId,
                    )
                }
            }
            val queue = VoiceBriefingQueue.start(briefingItems, startItemId = startItemId)
            if (queue == null) {
                voiceEngine.setBriefingQueue(null)
                voiceEngine.speak("You have no unread inbox briefings.")
            } else {
                voiceEngine.setBriefingQueue(queue)
                speakCurrentBriefing(queue)
            }
        }
    }

    fun nextBriefing() {
        val next = VoiceBriefingQueue.advanceNext(voiceEngine.state.value.briefingQueue)
        voiceEngine.setBriefingQueue(next)
        if (next != null) {
            speakCurrentBriefing(next)
        } else {
            voiceEngine.speak("That's all your unread briefings.")
        }
    }

    fun skipBriefing() {
        val next = VoiceBriefingQueue.skipCurrent(voiceEngine.state.value.briefingQueue)
        voiceEngine.setBriefingQueue(next)
        if (next != null) {
            speakCurrentBriefing(next)
        } else {
            voiceEngine.speak("That's all your unread briefings.")
        }
    }

    fun markCurrentBriefingRead() {
        val (markedId, next) = VoiceBriefingQueue.markCurrentReadAndAdvance(voiceEngine.state.value.briefingQueue)
        if (markedId != null) {
            markInboxRead(markedId)
        }
        voiceEngine.setBriefingQueue(next)
        if (next != null) {
            speakCurrentBriefing(next)
        } else {
            voiceEngine.speak("Marked read. You're all caught up.")
        }
    }

    fun followUpCurrentBriefing() {
        val (item, _) = VoiceBriefingQueue.followUpCurrent(voiceEngine.state.value.briefingQueue)
        if (item == null) return
        voiceEngine.setBriefingQueue(null)
        voiceEngine.interruptSpeakingAndListen()
        val record = InboxItemRecord(
            itemId = item.itemId,
            source = InboxItemRecord.SOURCE_ROUTINE,
            title = item.title,
            summaryMarkdown = item.summaryMarkdown,
            conversationId = item.conversationId,
            isRead = false,
            createdAt = ConversationStore.nowIso(),
        )
        openInboxItem(record)
    }

    private fun speakCurrentBriefing(queue: us.snakepit.agynt.voice.VoiceBriefingQueueState) {
        val current = queue.currentItem ?: return
        val spoken = VoiceBriefingQueue.formatSpokenBriefing(
            item = current,
            position = queue.displayPosition,
            total = queue.totalCount,
        )
        voiceEngine.speak(spoken)
    }

    fun stopVoiceMode() {
        wasStreamingForVoice = false
        lastSpokenApprovalKey = null
        voiceEngine.stopVoiceMode()
        _voiceSupervisionRevision.update { it + 1L }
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

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun onAppBackgrounded() {
        val voiceSt = voiceEngine.state.value
        val wasDictating = voiceSt.isDictating
        val preserveVoiceCockpit = voiceSt.isActive &&
            voiceSt.screenOffCockpitEnabled &&
            hasRecordAudioPermission() &&
            AgyntSessionService.isVoiceCockpitRunning
        if (!preserveVoiceCockpit) {
            wasStreamingForVoice = false
        }
        voiceEngine.onAppBackgrounded(preserveVoiceCockpit = preserveVoiceCockpit)
        if (wasDictating) {
            val activeId = _activeConversationId.value ?: return
            keystrokeCoordinator.saveDraftNow(activeId, _activeDraft.value, _activeAttachments.value)
        }
    }

    internal fun voiceEngineForTesting(): AndroidVoiceEngine = voiceEngine

    internal fun setRemoteHostForTesting(
        hostId: String,
        hostLabel: String,
        workspacePath: String,
        conversationId: String = "conv_ssh_test",
    ) {
        _activeConversationId.value = conversationId
        _activeConversationMode.value = ConversationRecord.MODE_PROJECT_SSH
        _activeHostId.value = hostId
        _activeHostLabel.value = hostLabel
        _activeWorkspacePath.value = workspacePath
    }

    internal fun setTransportStateForTesting(state: TransportState) {
        _sessionState.value = _sessionState.value.copy(transportState = state)
    }

    internal fun triggerScheduleRemoteReconnectForTesting() {
        scheduleRemoteReconnect()
    }

    private fun handleDictationPartial(partial: String) {
        setActiveDraftState(VoiceSpeechFormatter.mergeDictationText(dictationBaseDraft, partial))
    }

    private fun handleDictationFinal(finalText: String) {
        val merged = VoiceSpeechFormatter.mergeDictationText(dictationBaseDraft, finalText)
        setActiveDraftState(merged)
        dictationBaseDraft = merged
        val activeId = _activeConversationId.value ?: return
        keystrokeCoordinator.saveDraftNow(activeId, merged, _activeAttachments.value)
    }

    fun toggleVoiceMicMuted() = voiceEngine.toggleMicMuted()
    fun toggleVoiceAgentMuted() = voiceEngine.toggleAgentMuted()
    fun setVoiceScreenOffCockpitEnabled(enabled: Boolean) = voiceEngine.setScreenOffCockpitEnabled(enabled)
    fun cycleVoiceSpeed() = voiceEngine.cycleSpeed()
    fun setVoiceMinimized(minimized: Boolean) = voiceEngine.setMinimized(minimized)
    fun setShowVoicePicker(show: Boolean) = voiceEngine.setShowVoicePicker(show)
    fun selectVoice(voiceId: String) = voiceEngine.selectVoice(voiceId)
    fun interruptVoiceSpeaking() = voiceEngine.interruptSpeakingAndListen()
    fun retryVoiceListening() = voiceEngine.retryListening()
    fun skipToNextVoiceApproval() {
        val next = voiceSupervisionQueue.skipToNext()
        voiceEngine.setApprovalQueue(voiceSupervisionQueue.snapshot())
        if (next != null) {
            lastSpokenApprovalKey = next.key
            voiceEngine.speak(VoiceSupervisionQueue.formatSpokenApprovalPrompt(next))
        } else {
            voiceEngine.speak("No pending approvals.")
        }
    }

    fun resolveVoiceApprovalOnScreen(item: VoiceApprovalQueueItem, allowOnce: Boolean) {
        when (item.source) {
            VoiceApprovalSource.FOREGROUND_ACTION_GUARD -> {
                resolveActionGuard(
                    item.requestId,
                    if (allowOnce) ActionGuardDecision.ALLOW_ONCE else ActionGuardDecision.DENY,
                )
            }
            VoiceApprovalSource.FOREGROUND_ACP -> {
                resolvePermission(
                    item.requestId,
                    if (allowOnce) PermissionDecision.ALLOW_ONCE else PermissionDecision.DENY,
                )
            }
            VoiceApprovalSource.REMOTE_HANDOFF -> {
                resolveHandoffPermission(
                    item.conversationId,
                    item.requestId,
                    if (allowOnce) PermissionDecision.ALLOW_ONCE else PermissionDecision.DENY,
                )
            }
        }
        _voiceSupervisionRevision.update { it + 1L }
    }

    fun switchVoiceSessionFocus(conversationId: String) {
        val handle = remoteSessionPool.get(conversationId)
        openConversation(conversationId)
        if (handle != null) {
            val scope = if (handle.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                VoiceSessionScope.CLOUD
            } else {
                VoiceSessionScope.REMOTE_SSH
            }
            val label = formatRemoteSessionLabel(handle)
            voiceEngine.setSessionScope(scope, label)
            if (voiceEngine.state.value.isActive) {
                voiceEngine.speak("Switched focus to $label.")
            }
        }
        _voiceSupervisionRevision.update { it + 1L }
    }

    internal fun handleVoiceCockpitMediaAction(action: VoiceCockpitMediaAction) {
        val st = voiceEngine.state.value
        if (!st.isActive) return
        val resolved = VoiceMediaButtonMapper.resolve(
            action = action,
            isSpeaking = st.phase == VoiceModePhase.SPEAKING,
            hasPendingApproval = voiceSupervisionQueue.activeItem() != null || pendingActionGuard.value != null || _sessionState.value.pendingPermission != null,
            hasQueuedBriefing = st.briefingQueue?.isActive == true,
        )
        when (resolved) {
            VoiceCockpitResolvedMediaAction.INTERRUPT_TTS -> interruptVoiceSpeaking()
            VoiceCockpitResolvedMediaAction.TOGGLE_MIC_MUTE -> toggleVoiceMicMuted()
            VoiceCockpitResolvedMediaAction.APPROVE_ACTIVE -> resolveActiveQueuedApprovalByVoice("allow_once")
            VoiceCockpitResolvedMediaAction.DENY_ACTIVE -> resolveActiveQueuedApprovalByVoice("deny")
            VoiceCockpitResolvedMediaAction.NEXT_QUEUED_EVENT -> {
                if (st.briefingQueue?.isActive == true) {
                    nextBriefing()
                } else {
                    skipToNextVoiceApproval()
                }
            }
            VoiceCockpitResolvedMediaAction.END_VOICE_MODE -> stopVoiceMode()
        }
    }

    private fun formatRemoteSessionLabel(handle: RemoteSessionHandle): String {
        val clean = handle.targetLabel.trim().ifBlank { "Remote" }
        return if (handle.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            "Cloud Agent · $clean"
        } else {
            "Remote · $clean"
        }
    }

    private fun syncVoiceSupervisionQueue(
        activeId: String?,
        sessionState: SessionUiState,
        guard: PendingActionGuard?,
    ): List<VoiceApprovalQueueItem> {
        val candidates = mutableListOf<VoiceApprovalQueueItem>()
        val foregroundLabel = voiceEngine.state.value.sessionScopeLabel.ifBlank {
            sessionState.title.ifBlank { "Local Voice" }
        }
        if (guard != null) {
            candidates += VoiceSupervisionQueue.createActionGuardItem(
                conversationId = activeId.orEmpty(),
                requestId = guard.requestId,
                sessionLabel = foregroundLabel,
                toolName = guard.toolName,
                headline = guard.headline,
                summary = guard.summary,
                isSensitive = guard.isSensitive,
            )
        }
        val fgPerm = sessionState.pendingPermission
        if (fgPerm != null) {
            candidates += VoiceSupervisionQueue.createAcpPermissionItem(
                conversationId = activeId.orEmpty(),
                requestId = fgPerm.requestId,
                sessionLabel = foregroundLabel,
                toolTitle = fgPerm.title,
                commandPreview = fgPerm.summary,
                isRemoteHandoff = false,
            )
        }
        val remoteHandles = remoteSessionPool.snapshot()
        val activeSessions = mutableListOf<VoiceActiveSessionItem>()
        for (handle in remoteHandles) {
            val handleState = handle.controller?.state?.value
            val label = formatRemoteSessionLabel(handle)
            val remotePerm = handleState?.pendingPermission
            if (remotePerm != null && handle.conversationId != activeId) {
                candidates += VoiceSupervisionQueue.createAcpPermissionItem(
                    conversationId = handle.conversationId,
                    requestId = remotePerm.requestId,
                    sessionLabel = label,
                    toolTitle = remotePerm.title,
                    commandPreview = remotePerm.summary,
                    isRemoteHandoff = true,
                )
            }
            val changedCount = handleState?.items?.let { RemoteOutcomeExtractor.extractChangedFiles(it).size } ?: 0
            val conciseOutcome = handleState?.items?.let { RemoteOutcomeExtractor.extractConciseOutcome(it, maxChars = 60) }
            val statusSummary = when {
                remotePerm != null -> "Needs approval · ${SecretRedactor.redact(remotePerm.title).take(40)}"
                handle.isBusy -> {
                    val base = conciseOutcome ?: "Running task"
                    if (changedCount > 0) "$base · $changedCount file${if (changedCount == 1) "" else "s"}" else base
                }
                else -> conciseOutcome ?: "Idle"
            }
            activeSessions += VoiceActiveSessionItem(
                conversationId = handle.conversationId,
                label = label,
                statusSummary = statusSummary,
                scope = if (handle.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                    VoiceSessionScope.CLOUD
                } else {
                    VoiceSessionScope.REMOTE_SSH
                },
                isFocused = handle.conversationId == activeId,
                isBusy = handle.isBusy || remotePerm != null,
            )
        }
        val synced = voiceSupervisionQueue.sync(candidates)
        voiceEngine.setApprovalQueue(synced)
        voiceEngine.setActiveSessions(activeSessions)
        return synced
    }

    private fun postOnScreenConfirmationNotification(item: VoiceApprovalQueueItem) {
        if (item.source == VoiceApprovalSource.FOREGROUND_ACTION_GUARD) {
            val notif = us.snakepit.agynt.service.AgyntNotifications.buildOngoingNotification(
                context = app,
                title = item.sessionLabel,
                subtitle = "On-screen confirmation required",
                needsAttention = true,
                inlineGuard = us.snakepit.agynt.service.InlineActionGuardPrompt(
                    requestId = item.requestId,
                    headline = item.toolTitle,
                    summary = item.commandPreview,
                    isSensitive = true,
                ),
                conversationId = item.conversationId.takeIf { it.isNotBlank() },
            )
            us.snakepit.agynt.service.AgyntNotifications.safeNotify(
                app,
                us.snakepit.agynt.service.AgyntNotifications.actionGuardNotificationId(item.requestId),
                notif,
            )
            return
        }
        val notifId = us.snakepit.agynt.service.AgyntNotifications.acpApprovalNotificationId(
            conversationId = item.conversationId,
            requestId = item.requestId,
        )
        val prompt = us.snakepit.agynt.service.InlineAcpPermissionPrompt(
            conversationId = item.conversationId,
            requestId = item.requestId,
            sessionLabel = item.sessionLabel,
            toolTitle = item.toolTitle,
            commandPreview = item.commandPreview,
            isRemoteHandoff = item.isRemoteHandoff,
        )
        us.snakepit.agynt.service.AgyntNotifications.safeNotify(
            context = app,
            id = notifId,
            notification = us.snakepit.agynt.service.AgyntNotifications.buildAcpApprovalNotification(
                context = app,
                prompt = prompt,
                notificationId = notifId,
            ),
        )
    }

    private fun resolveActiveQueuedApprovalByVoice(decisionKey: String) {
        val activeItem = voiceSupervisionQueue.activeItem()
        if (activeItem != null) {
            val isDeny = decisionKey == "deny"
            if (!isDeny && activeItem.isDestructive) {
                postOnScreenConfirmationNotification(activeItem)
                voiceEngine.speak("That command looks destructive. Please tap Allow on screen.")
                return
            }
            if (!isDeny && activeItem.isMandatoryOneTime) {
                postOnScreenConfirmationNotification(activeItem)
                voiceEngine.speak("That sensitive action requires on-screen confirmation.")
                return
            }
            when (activeItem.source) {
                VoiceApprovalSource.FOREGROUND_ACTION_GUARD -> {
                    val decision = when (decisionKey) {
                        "deny" -> ActionGuardDecision.DENY
                        "allow_rule" -> ActionGuardDecision.ALLOW_ALWAYS
                        else -> ActionGuardDecision.ALLOW_ONCE
                    }
                    resolveActionGuard(activeItem.requestId, decision)
                }
                VoiceApprovalSource.FOREGROUND_ACP -> {
                    val decision = when (decisionKey) {
                        "deny" -> PermissionDecision.DENY
                        "allow_rule" -> PermissionDecision.ALLOW_ALWAYS
                        else -> PermissionDecision.ALLOW_ONCE
                    }
                    resolvePermission(activeItem.requestId, decision)
                }
                VoiceApprovalSource.REMOTE_HANDOFF -> {
                    val decision = when (decisionKey) {
                        "deny" -> PermissionDecision.DENY
                        "allow_rule" -> PermissionDecision.ALLOW_ALWAYS
                        else -> PermissionDecision.ALLOW_ONCE
                    }
                    resolveHandoffPermission(activeItem.conversationId, activeItem.requestId, decision)
                }
            }
            val verb = when (decisionKey) {
                "deny" -> "Denied"
                "allow_rule" -> "Always allowed"
                else -> "Allowed once"
            }
            voiceEngine.speak("$verb for ${activeItem.sessionLabel}.")
            _voiceSupervisionRevision.update { it + 1L }
            return
        }
        val guard = pendingActionGuard.value
        if (guard != null) {
            val decision = when (decisionKey) {
                "deny" -> ActionGuardDecision.DENY
                "allow_rule" -> ActionGuardDecision.ALLOW_ALWAYS
                else -> ActionGuardDecision.ALLOW_ONCE
            }
            if (decision != ActionGuardDecision.DENY &&
                (VoiceCommandParser.isDestructiveCommand(guard.summary) ||
                    guard.isSensitive ||
                    us.snakepit.agynt.mcp.ActionGuardBroker.isMandatoryOneTimeTool(guard.toolName))
            ) {
                voiceEngine.speak("That looks destructive or sensitive. Please tap Approve on screen.")
            } else {
                resolveActionGuard(guard.requestId, decision)
            }
            return
        }
        val perm = _sessionState.value.pendingPermission
        if (perm != null) {
            val decision = when (decisionKey) {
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

    private fun speakActiveSessionsSummary() {
        val handles = remoteSessionPool.snapshot()
        val activeSt = _sessionState.value
        val parts = mutableListOf<String>()
        val fgStatus = when {
            activeSt.pendingPermission != null || pendingActionGuard.value != null -> "waiting for approval"
            activeSt.status == "streaming" || activeSt.status == "connecting" -> "working"
            else -> "idle"
        }
        parts += "${voiceEngine.state.value.sessionScopeLabel} is $fgStatus"
        for (handle in handles) {
            if (handle.conversationId == _activeConversationId.value) continue
            val label = formatRemoteSessionLabel(handle)
            val st = handle.controller?.state?.value
            val statusWord = when {
                st?.pendingPermission != null -> "waiting for approval"
                handle.isBusy -> "running"
                else -> "idle"
            }
            parts += "$label is $statusWord"
        }
        voiceEngine.speak(parts.joinToString(". ") + ".")
    }

    private fun handleSwitchVoiceSessionFocusByQuery(query: String) {
        val norm = query.trim().lowercase(java.util.Locale.US)
        if (norm.contains("local") || norm.contains("assistant")) {
            val localConv = _conversations.value.firstOrNull {
                it.mode == ConversationRecord.MODE_ASSISTANT_LOCAL
            }
            if (localConv != null) {
                openConversation(localConv.conversationId)
                voiceEngine.setSessionScope(VoiceSessionScope.LOCAL, "Local Voice")
                voiceEngine.speak("Switched focus to Local Voice.")
                return
            }
        }
        val handles = remoteSessionPool.snapshot()
        val match = handles.firstOrNull { handle ->
            val label = formatRemoteSessionLabel(handle).lowercase(java.util.Locale.US)
            label.contains(norm) ||
                handle.targetLabel.lowercase(java.util.Locale.US).contains(norm) ||
                (norm.contains("cloud") && handle.mode == ConversationRecord.MODE_PROJECT_CLOUD) ||
                (norm.contains("ssh") && handle.mode == ConversationRecord.MODE_PROJECT_SSH)
        }
        if (match != null) {
            switchVoiceSessionFocus(match.conversationId)
        } else {
            voiceEngine.speak("I couldn't find an active session matching $query.")
        }
    }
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
        val hasPerm = voiceSupervisionQueue.activeItem() != null || guard != null || st.pendingPermission != null
        val isTurnActive = st.status == "streaming" || st.status == "connecting"
        val isBriefingActive = voiceEngine.state.value.briefingQueue?.isActive == true
        when (val intent = VoiceCommandParser.parseUtterance(utterance, hasPerm, isTurnActive, isBriefingActive)) {
            VoiceIntent.EndCall -> stopVoiceMode()
            VoiceIntent.StopTurn -> cancelTurn()
            VoiceIntent.ListActiveSessions -> speakActiveSessionsSummary()
            VoiceIntent.NextQueuedApproval -> skipToNextVoiceApproval()
            is VoiceIntent.SwitchSessionFocus -> handleSwitchVoiceSessionFocusByQuery(intent.targetQuery)
            VoiceIntent.ReadBriefings -> playUnreadBriefings(isolateLocalSession = false)
            VoiceIntent.NextBriefing -> nextBriefing()
            VoiceIntent.SkipBriefing -> skipBriefing()
            VoiceIntent.MarkBriefingRead -> markCurrentBriefingRead()
            VoiceIntent.FollowUpBriefing -> followUpCurrentBriefing()
            is VoiceIntent.PermissionDecision -> resolveActiveQueuedApprovalByVoice(intent.decision)
            is VoiceIntent.PromptText -> sendPrompt(intent.text)
        }
    }

    // Routines, Inbox, Push & Quota (Delegated)
    fun saveRoutine(draft: RoutineDraft) = routinePushCoordinator.saveRoutine(draft)
    fun loadRoutineRuns(routineId: String) = routinePushCoordinator.loadRoutineRuns(routineId)
    fun clearRoutineRunsHistory() = routinePushCoordinator.clearRoutineRunsHistory()
    fun toggleRoutineEnabled(routineId: String, enabled: Boolean) = routinePushCoordinator.toggleRoutineEnabled(routineId, enabled)
    fun deleteRoutine(routineId: String) = routinePushCoordinator.deleteRoutine(routineId)
    fun runRoutineNow(routineId: String) = routinePushCoordinator.runRoutineNow(routineId)
    fun stopRoutine(routineId: String) = routinePushCoordinator.stopRoutine(routineId)
    fun markInboxRead(itemId: String) = routinePushCoordinator.markInboxRead(itemId)
    fun approveStagedAction(actionId: String) = routinePushCoordinator.approveStagedAction(actionId, saveScopedRule = false)
    fun alwaysAllowStagedAction(actionId: String) = routinePushCoordinator.approveStagedAction(actionId, saveScopedRule = true)
    fun dismissStagedAction(actionId: String) = routinePushCoordinator.dismissStagedAction(actionId)
    fun markAllInboxRead() = routinePushCoordinator.markAllInboxRead()
    fun deleteInboxItem(itemId: String) = routinePushCoordinator.deleteInboxItem(itemId)
    fun openInboxItem(item: InboxItemRecord) = routinePushCoordinator.openInboxItem(item)
    fun saveNtfyConfig(enabled: Boolean, serverUrl: String, topic: String, bearerToken: String?) =
        routinePushCoordinator.saveNtfyConfig(enabled, serverUrl, topic, bearerToken)
    fun sendTestNtfyAlert() = routinePushCoordinator.sendTestNtfyAlert()
    fun refreshPushDistributor() = routinePushCoordinator.refreshPushDistributor()
    fun autoConfigureWithNtfy() = routinePushCoordinator.autoConfigureWithNtfy()
    fun disconnectUnifiedPush() = routinePushCoordinator.disconnectUnifiedPush()
    fun refreshQuotaUsage() = routinePushCoordinator.refreshQuotaUsage()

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
        mindMemoryCoordinator.refreshPersonasSync()
        refreshPromptSnippetsSync()
        refreshCachedModelCatalogFromPrefs()
        try {
            if (!checkedReturningUserPersonalization) {
                checkedReturningUserPersonalization = true
                if (!preferences.hasCompletedPersonalization.value && backupSoulRestoreCount.value == 0) {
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
        } finally {
            _returningUserCheckComplete.value = true
        }
        refreshRemoteData()
        routinePushCoordinator.refreshRoutineDataSync(refreshWidgets = false)
        refreshQueuedPromptListsSync()
        mindMemoryCoordinator.refreshMemoryFilesSync()
        mindMemoryCoordinator.syncSkillsList()
        mcpDiagnosticsCoordinator.refreshPermissionRulesSync()
        mcpDiagnosticsCoordinator.refreshMcpServersSync()
        routinePushCoordinator.refreshPushDistributorSync()
        routinePushCoordinator.refreshNtfyTokenStatusSync()
        backupCoordinator.refreshBackupState()
        AgyntWidgets.refreshAll(app)
    }

    private suspend fun refreshRemoteData() = withContext(ioDispatcher) {
        hostProjectsCoordinator.refreshHostAndProjectListsSync()
        val sshConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
        val cloudConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_CLOUD)
        _projectConversations.value = (sshConvos + cloudConvos)
            .sortedWith(compareByDescending<ConversationRecord> { it.isPinned }.thenByDescending { it.updatedAt })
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
        if (backupCoordinator.isRestoringWorkspace) return
        val activeMode = _activeConversationMode.value
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = activeMode,
                hostId = _activeHostId.value,
                workspacePath = _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE,
                agentId = activePersonaSlug.value,
                state = st,
                fallbackTitle = "New Chat",
                deriveTitleFromFirstUserMessage = true,
            ),
        )
    }

    fun refreshPinnedMicroApps() {
        viewModelScope.launch(ioDispatcher) {
            _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
        }
    }

    fun isMicroAppPinned(language: String, source: String): Boolean {
        val id = MicroAppStore.computeArtifactId(source, language)
        return _pinnedMicroApps.value.any { it.id == id }
    }

    fun openMicroAppFromChat(language: String, source: String) {
        viewModelScope.launch(ioDispatcher) {
            val appId = MicroAppStore.computeArtifactId(source, language)
            val existing = runCatching { microAppStore.getApp(appId) }.getOrNull()
            val title = existing?.title ?: MicroAppStore.deriveTitleFromSource(source, language)
            val isPinned = existing?.pinned == true
            val saved = runCatching {
                microAppStore.saveOrPinApp(
                    appId = appId,
                    title = title,
                    language = language,
                    sourceHtml = source,
                    pinned = isPinned,
                )
            }.getOrNull()
            val initialStorage = runCatching { microAppStore.getAllStorage(appId) }.getOrDefault(emptyMap())
            val storageBytes = saved?.storageBytes ?: runCatching { microAppStore.getStorageBytes(appId) }.getOrDefault(0L)
            startMicroAppSession(
                appId = appId,
                title = saved?.title ?: title,
                language = saved?.language ?: MicroAppStore.normalizeLanguage(language),
                sourceHtml = source,
                isPinned = isPinned,
                initialStorage = initialStorage,
                storageBytes = storageBytes,
            )
            if (isPinned) {
                _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
            }
        }
    }

    fun openPinnedMicroApp(appId: String) {
        viewModelScope.launch(ioDispatcher) {
            val record = runCatching { microAppStore.markOpened(appId) ?: microAppStore.getApp(appId) }.getOrNull()
            if (record == null) {
                noticeChannel.emit(NoticeScope.MIND, "Pinned micro-app not found.", NoticeSeverity.WARNING)
                return@launch
            }
            val initialStorage = runCatching { microAppStore.getAllStorage(record.id) }.getOrDefault(emptyMap())
            startMicroAppSession(
                appId = record.id,
                title = record.title,
                language = record.language,
                sourceHtml = record.sourceHtml,
                isPinned = record.pinned,
                initialStorage = initialStorage,
                storageBytes = record.storageBytes,
            )
            _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
        }
    }

    private fun startMicroAppSession(
        appId: String,
        title: String,
        language: String,
        sourceHtml: String,
        isPinned: Boolean,
        initialStorage: Map<String, String>,
        storageBytes: Long,
    ) {
        activeMicroAppGuardJob?.cancel()
        activeMicroAppBroker?.cancelAll()

        val permScope = MicroAppStore.permissionScopeFor(appId)
        val broker = ActionGuardBroker(
            hasAllowRuleForCall = { toolName, rawArgsJson ->
                permissionRuleStore.hasAllowRule(permScope, toolName, rawArgsJson)
            },
            saveAllowRuleForCall = { toolName, _ ->
                permissionRuleStore.upsertAllowRule(permScope, toolName)
                viewModelScope.launch(ioDispatcher) {
                    mcpDiagnosticsCoordinator.refreshPermissionRulesSync()
                }
            },
            isInteractiveUiAvailable = { true },
        )
        val bridge = MicroAppBridgeController(
            appId = appId,
            appTitle = title,
            microAppStore = microAppStore,
            actionGuardBroker = broker,
            phoneToolRegistry = app.phoneToolRegistry,
            onStorageChanged = { bytes ->
                _activeMicroApp.update { current ->
                    if (current?.appId == appId) current.copy(storageBytes = bytes) else current
                }
            },
        )
        activeMicroAppBroker = broker
        activeMicroAppBridge = bridge
        activeMicroAppGuardJob = viewModelScope.launch(ioDispatcher) {
            broker.pendingGuard.collect { guard ->
                _activeMicroApp.update { current ->
                    if (current?.appId == appId) current.copy(pendingGuard = guard) else current
                }
            }
        }
        _activeMicroApp.value = ActiveMicroAppSession(
            appId = appId,
            title = title,
            language = language,
            sourceHtml = sourceHtml,
            isPinned = isPinned,
            initialStorage = initialStorage,
            storageBytes = storageBytes,
        )
    }

    fun closeMicroAppRunner() {
        activeMicroAppGuardJob?.cancel()
        activeMicroAppGuardJob = null
        activeMicroAppBroker?.cancelAll()
        activeMicroAppBroker = null
        activeMicroAppBridge = null
        _activeMicroApp.value = null
        refreshPinnedMicroApps()
    }

    suspend fun handleMicroAppBridgeMessage(rawJson: String): String? {
        val bridge = activeMicroAppBridge ?: return null
        return bridge.handleMessage(rawJson)
    }

    fun resolveMicroAppActionGuard(requestId: String, decision: ActionGuardDecision) {
        activeMicroAppBroker?.resolve(requestId, decision)
    }

    fun pinMicroAppFromChat(language: String, source: String) {
        viewModelScope.launch(ioDispatcher) {
            val appId = MicroAppStore.computeArtifactId(source, language)
            val existing = runCatching { microAppStore.getApp(appId) }.getOrNull()
            val title = existing?.title ?: MicroAppStore.deriveTitleFromSource(source, language)
            val saved = runCatching {
                microAppStore.saveOrPinApp(
                    appId = appId,
                    title = title,
                    language = language,
                    sourceHtml = source,
                    pinned = true,
                )
            }.getOrNull()
            if (saved != null) {
                _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
                _activeMicroApp.update { current ->
                    if (current?.appId == appId) current.copy(isPinned = true) else current
                }
                noticeChannel.emit(NoticeScope.CHAT, "Pinned \"${saved.title}\" to Mind → Tools.", NoticeSeverity.SUCCESS)
            }
        }
    }

    fun togglePinActiveMicroApp() {
        val current = _activeMicroApp.value ?: return
        viewModelScope.launch(ioDispatcher) {
            val nextPinned = !current.isPinned
            val saved = runCatching {
                microAppStore.saveOrPinApp(
                    appId = current.appId,
                    title = current.title,
                    language = current.language,
                    sourceHtml = current.sourceHtml,
                    pinned = nextPinned,
                )
            }.getOrNull()
            if (saved != null) {
                _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
                _activeMicroApp.update { s ->
                    if (s?.appId == current.appId) {
                        s.copy(
                            isPinned = nextPinned,
                            statusNotice = if (nextPinned) {
                                "Pinned to Mind → Tools. Tap the home icon to add a launcher shortcut."
                            } else {
                                "Unpinned from Tools shelf."
                            },
                        )
                    } else {
                        s
                    }
                }
            }
        }
    }

    fun pinMicroAppToHomeScreen(record: MicroAppRecord) {
        val requested = MicroAppShortcutHelper.requestPinShortcut(app, record)
        val msg = if (requested) {
            "Requested home-screen shortcut for \"${record.title}\"."
        } else {
            "Launcher does not support pinned shortcuts on this device."
        }
        val sev = if (requested) NoticeSeverity.SUCCESS else NoticeSeverity.WARNING
        noticeChannel.emit(NoticeScope.MIND, msg, sev)
    }

    fun pinActiveMicroAppToHomeScreen() {
        val current = _activeMicroApp.value ?: return
        viewModelScope.launch(ioDispatcher) {
            val record = runCatching {
                microAppStore.saveOrPinApp(
                    appId = current.appId,
                    title = current.title,
                    language = current.language,
                    sourceHtml = current.sourceHtml,
                    pinned = true,
                )
            }.getOrNull() ?: return@launch
            _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
            val requested = withContext(Dispatchers.Main) {
                MicroAppShortcutHelper.requestPinShortcut(app, record)
            }
            _activeMicroApp.update { s ->
                if (s?.appId == current.appId) {
                    s.copy(
                        isPinned = true,
                        statusNotice = if (requested) {
                            "Home-screen shortcut requested for \"${record.title}\"."
                        } else {
                            "Pinned to Mind → Tools (launcher shortcuts unsupported)."
                        },
                    )
                } else {
                    s
                }
            }
        }
    }

    fun renameMicroApp(appId: String, newTitle: String) {
        viewModelScope.launch(ioDispatcher) {
            val updated = runCatching { microAppStore.renameApp(appId, newTitle) }.getOrNull()
            if (updated != null) {
                _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
                _activeMicroApp.update { current ->
                    if (current?.appId == appId) current.copy(title = updated.title) else current
                }
                noticeChannel.emit(NoticeScope.MIND, "Renamed micro-app to \"${updated.title}\".", NoticeSeverity.SUCCESS)
            }
        }
    }

    fun deleteMicroApp(appId: String) {
        viewModelScope.launch(ioDispatcher) {
            val deleted = runCatching { microAppStore.deleteApp(appId) }.getOrDefault(false)
            runCatching { permissionRuleStore.deleteRulesForScope(MicroAppStore.permissionScopeFor(appId)) }
            mcpDiagnosticsCoordinator.refreshPermissionRulesSync()
            _pinnedMicroApps.value = runCatching { microAppStore.listPinnedApps() }.getOrDefault(emptyList())
            if (_activeMicroApp.value?.appId == appId) {
                closeMicroAppRunner()
            }
            if (deleted) {
                noticeChannel.emit(NoticeScope.MIND, "Deleted micro-app and its local data.", NoticeSeverity.SUCCESS)
            }
        }
    }

    override fun onCleared() {
        activeMicroAppGuardJob?.cancel()
        activeMicroAppBroker?.cancelAll()
        keystrokeCoordinator.flushAllDraftsForShutdown()
        persistenceScheduler.flushAllForShutdown()
        app.onInboxChanged = null
        app.onPushStateChanged = null
        app.onBackupSyncFinished = null
        app.onRoutineFinished = null
        app.onQuotaQueueChanged = null
        app.onStopActiveSession = null
        app.onVoiceCockpitMediaAction = null
        app.onVoiceCockpitTimeout = null
        app.onResolveAcpPermission = null
        app.onDispatchInlineReply = null
        app.isInteractiveChatActive = false
        voiceEngine.release()
        idleReaper.cancel()
        cancelActionGuardsIfInitialized()
        hostProjectsCoordinator.cancelOngoingWork()
        detachLocalControllerForCleared(teardownScope = app.appScope)
        orchestrationCoordinator.detachUiBridge(orchestrationUiBridge)
        orchestrationCoordinator.onUiCleared(teardownScope = app.appScope)
        val hasBackgroundRemote = orchestrationCoordinator.hasActiveBackgroundSessions()
        if (!hasBackgroundRemote) {
            if (remoteTransportFactory != null && orchestrationCoordinator.remoteTransportFactory === remoteTransportFactory) {
                orchestrationCoordinator.remoteTransportFactory = null
            }
            if (cloudTransportFactory != null && orchestrationCoordinator.cloudTransportFactory === cloudTransportFactory) {
                orchestrationCoordinator.cloudTransportFactory = null
            }
            app.isSessionActive = false
            sshClient.closeAll()
            AgyntSessionService.stop(app)
        }
        cancelAuthFlowIfInitialized()
        super.onCleared()
    }

    internal companion object {
        const val STATE_SELECTED_TAB = "agynt_selected_tab"
        const val STATE_SELECTED_MIND_SECTION = "agynt_selected_mind_section"
        const val STATE_ACTIVE_CONVERSATION_ID = "agynt_active_conversation_id"
        const val STATE_ACTIVE_CONVERSATION_MODE = "agynt_active_conversation_mode"
        const val STATE_ACTIVE_HOST_ID = "agynt_active_host_id"
        const val STATE_ACTIVE_HOST_LABEL = "agynt_active_host_label"
        const val STATE_ACTIVE_WORKSPACE_PATH = "agynt_active_workspace_path"
        const val STATE_ACTIVE_ATTACH_MODE = "agynt_active_attach_mode"
        const val STATE_ACTIVE_PERSONA_SLUG = "agynt_active_persona_slug"
        const val STATE_ACTIVE_DRAFT = "agynt_active_draft"
        const val STATE_CHAT_MODE_FILTER = "agynt_chat_mode_filter"
        const val STATE_CHAT_SEARCH_QUERY = "agynt_chat_search_query"
        const val STATE_PENDING_SHARE_ID = "agynt_pending_share_id"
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

private data class LaunchGateInputs(
    val bootstrapState: BootstrapState,
    val hasCompletedPersonalization: Boolean,
    val returningUserCheckComplete: Boolean,
    val splashTimedOut: Boolean,
    val preferencesLoaded: Boolean,
)

data class PendingHandoffFollowUp(
    val targetConversationId: String,
    val hostLabel: String,
    val workspacePath: String,
    val projectTitle: String,
)

internal data class QuotaGuardDismissalKey(
    val conversationId: String?,
    val bucketFamily: QuotaBucketFamily,
    val resetTimeIso: String?,
)

internal fun formatHandoffFollowUpPrompt(
    followUp: PendingHandoffFollowUp,
    userText: String,
): String {
    val trimmed = userText.trim()
    val prefix = "Follow up on ${followUp.hostLabel} (${followUp.targetConversationId}): "
    return when {
        trimmed.isEmpty() -> prefix.trimEnd()
        trimmed.contains(followUp.targetConversationId) -> trimmed
        else -> "$prefix$trimmed"
    }
}
