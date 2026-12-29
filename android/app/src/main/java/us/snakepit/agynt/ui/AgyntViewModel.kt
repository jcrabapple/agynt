package us.snakepit.agynt.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.IdleProcessReaper
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshExecAcpTransport
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceCommandParser
import us.snakepit.agynt.voice.VoiceIntent
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

class AgyntViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AgyntApp
    private val runtimeManager = app.runtimeManager
    private val authFlow = app.authFlow
    private val conversationStore = app.conversationStore
    private val permissionRuleStore = app.permissionRuleStore
    private val personaStore = app.personaStore
    private val remoteHostStore = app.remoteHostStore
    private val routineStore = app.routineStore
    private val shareInboxStore = app.shareInboxStore
    private val sshKeyVault = app.sshKeyVault
    private val sshClient = app.sshClientManager
    private val ntfySubscriber = app.ntfyPushSubscriber
    private val workspaceManager = app.workspaceManager
    private val preferences = app.preferences
    private val foregroundTracker = app.foregroundTracker
    private val actionGuardBroker = app.actionGuardBroker

    private var localAgentSlug: String = BuiltinPersonas.SLUG_AGYNT
    private var localTransport: LocalProotAcpTransport = createLocalTransport(localAgentSlug)
    private var localController: AcpSessionController = createLocalController(localTransport)
    private var localStateObserverJob: Job? = null

    private var remoteController: AcpSessionController? = null
    private var remoteTransport: SshExecAcpTransport? = null
    private var remoteControllerConvId: String? = null
    private var remoteHandoffJob: Job? = null
    private var remoteStateObserverJob: Job? = null
    private var remoteReconnectJob: Job? = null
    private var cloudController: AcpSessionController? = null
    private var cloudControllerConvId: String? = null
    private var cloudStateObserverJob: Job? = null
    private var detachedJob: Job? = null
    private var detachedConvId: String? = null
    private var lastBackgroundPersistSig: String = ""
    private var lastSpokenMessageId: String? = null
    private var wasStreamingForVoice: Boolean = false

    private val idleReaper = IdleProcessReaper(
        scope = viewModelScope,
        timeoutMsProvider = { preferences.idleTimeoutMinutes.value * 60_000L },
        onTimeout = { sleepRuntimeNow() },
    )

    val bootstrapState: StateFlow<BootstrapState> = runtimeManager.state
    val authState: StateFlow<AuthUiState> = authFlow.state
    val bootstrapLogs: StateFlow<List<String>> = runtimeManager.logLines
    val themePreset: StateFlow<AgyntThemePreset> = preferences.themePreset
    val keepaliveEnabled: StateFlow<Boolean> = preferences.keepaliveEnabled
    val idleTimeoutMinutes: StateFlow<Int> = preferences.idleTimeoutMinutes
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = preferences.enabledToolGroups
    val ntfyEnabled: StateFlow<Boolean> = preferences.ntfyEnabled
    val ntfyServerUrl: StateFlow<String> = preferences.ntfyServerUrl
    val ntfyTopic: StateFlow<String> = preferences.ntfyTopic
    val ntfyConnected: StateFlow<Boolean> = ntfySubscriber.isConnected
    val upEndpoint: StateFlow<String?> = preferences.upEndpoint
    val upRegistrationError: StateFlow<String?> = preferences.upRegistrationError
    private val _detectedPushDistributor = MutableStateFlow<UnifiedPushDistributor?>(null)
    val detectedPushDistributor: StateFlow<UnifiedPushDistributor?> = _detectedPushDistributor.asStateFlow()
    val pendingActionGuard: StateFlow<PendingActionGuard?> = actionGuardBroker.pendingGuard

    private val voiceEngine = AndroidVoiceEngine(
        context = app,
        initialSpeed = preferences.voiceSpeed.value,
        initialVoiceId = preferences.voiceId.value,
        onVoiceModeUtterance = { utterance -> handleVoiceUtterance(utterance) },
        onVoiceError = { msg -> _statusMessage.value = msg },
        onVoiceRecoveryError = { banner -> _voiceRecoveryBanner.value = banner },
        onSpeedChanged = { speed -> preferences.setVoiceSpeed(speed) },
        onVoiceSelected = { id -> preferences.setVoiceId(id) },
    )
    val voiceState: StateFlow<VoiceModeUiState> = voiceEngine.state

    private val _voiceRecoveryBanner = MutableStateFlow<VoiceRecoveryBannerState?>(null)
    val voiceRecoveryBanner: StateFlow<VoiceRecoveryBannerState?> = _voiceRecoveryBanner.asStateFlow()

    private val _routines = MutableStateFlow<List<RoutineRecord>>(emptyList())
    val routines: StateFlow<List<RoutineRecord>> = _routines.asStateFlow()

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

    private val _hasNtfyToken = MutableStateFlow(false)
    val hasNtfyToken: StateFlow<Boolean> = _hasNtfyToken.asStateFlow()

    private val _sessionState = MutableStateFlow(localController.state.value)
    val sessionState: StateFlow<SessionUiState> = _sessionState.asStateFlow()

    val mcpPort: Int
        get() = app.mcpServer.port

    private val _disableSeccomp = MutableStateFlow(runtimeManager.disableSeccomp)
    val disableSeccomp: StateFlow<Boolean> = _disableSeccomp.asStateFlow()

    private val _currentTab = MutableStateFlow(AgyntTab.CHAT)
    val currentTab: StateFlow<AgyntTab> = _currentTab.asStateFlow()

    private val _conversations = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val conversations: StateFlow<List<ConversationRecord>> = _conversations.asStateFlow()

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

    private val _activeAttachMode = MutableStateFlow(RemoteAttachMode.ACP_DIRECT)
    val activeAttachMode: StateFlow<RemoteAttachMode> = _activeAttachMode.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()

    private val _activeDraft = MutableStateFlow("")
    val activeDraft: StateFlow<String> = _activeDraft.asStateFlow()

    private val _runtimeAwake = MutableStateFlow(false)
    val runtimeAwake: StateFlow<Boolean> = _runtimeAwake.asStateFlow()

    private val _memoryFiles = MutableStateFlow<List<MemoryFileEntry>>(emptyList())
    val memoryFiles: StateFlow<List<MemoryFileEntry>> = _memoryFiles.asStateFlow()

    private val _memorySearchResults = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    val memorySearchResults: StateFlow<List<MemorySearchHit>> = _memorySearchResults.asStateFlow()

    private val _permissionRules = MutableStateFlow<List<PermissionRuleRecord>>(emptyList())
    val permissionRules: StateFlow<List<PermissionRuleRecord>> = _permissionRules.asStateFlow()

    private val _personas = MutableStateFlow<List<PersonaRecord>>(emptyList())
    val personas: StateFlow<List<PersonaRecord>> = _personas.asStateFlow()

    private val _activePersonaSlug = MutableStateFlow(BuiltinPersonas.SLUG_AGYNT)
    val activePersonaSlug: StateFlow<String> = _activePersonaSlug.asStateFlow()

    private val _pendingShare = MutableStateFlow<PendingSharePayload?>(null)
    val pendingShare: StateFlow<PendingSharePayload?> = _pendingShare.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    // Host onboarding / TOFU state
    private val _probeInProgress = MutableStateFlow(false)
    val probeInProgress: StateFlow<Boolean> = _probeInProgress.asStateFlow()
    private val _lastProbeResult = MutableStateFlow<SshProbeResult?>(null)
    val lastProbeResult: StateFlow<SshProbeResult?> = _lastProbeResult.asStateFlow()
    private val _pendingTofuFingerprint = MutableStateFlow<Pair<String, String>?>(null)
    val pendingTofuFingerprint: StateFlow<Pair<String, String>?> = _pendingTofuFingerprint.asStateFlow()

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
    private val _remoteDiffText = MutableStateFlow("")
    val remoteDiffText: StateFlow<String> = _remoteDiffText.asStateFlow()
    private val _remoteDiffLoading = MutableStateFlow(false)
    val remoteDiffLoading: StateFlow<Boolean> = _remoteDiffLoading.asStateFlow()
    private val _remoteDiffError = MutableStateFlow<String?>(null)
    val remoteDiffError: StateFlow<String?> = _remoteDiffError.asStateFlow()

    private val _remoteFiles = MutableStateFlow<List<String>>(emptyList())
    val remoteFiles: StateFlow<List<String>> = _remoteFiles.asStateFlow()
    private val _remoteFilesLoading = MutableStateFlow(false)
    val remoteFilesLoading: StateFlow<Boolean> = _remoteFilesLoading.asStateFlow()

    private var lastPersistedSignature: String = ""

    private fun currentController(): AcpSessionController = when {
        _activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH && remoteController != null ->
            remoteController!!
        _activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD && cloudController != null ->
            cloudController!!
        else -> localController
    }

    init {
        app.remoteTaskDispatcher = { hostId, workspacePath, prompt, background ->
            handleMcpRemoteDispatch(hostId, workspacePath, prompt, background)
        }
        app.onInboxChanged = {
            viewModelScope.launch(Dispatchers.IO) { refreshRoutineData() }
        }
        app.onPushStateChanged = {
            refreshPushDistributor()
        }
        app.onRoutineFinished = { routineId, title, status, summary ->
            _runningRoutineIds.value = _runningRoutineIds.value - routineId
            viewModelScope.launch(Dispatchers.IO) {
                refreshRoutineData()
                _conversations.value = conversationStore.listConversations(ConversationRecord.MODE_ASSISTANT_LOCAL)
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
            bootstrapState.collect { state ->
                if (state is BootstrapState.Ready) refreshAllData()
            }
        }
        observeLocalController(localController)
        viewModelScope.launch {
            combine(_sessionState, pendingActionGuard) { st, guard -> st to guard }
                .collect { (st, guard) ->
                    val activeId = _activeConversationId.value
                    val needsApproval = guard != null || st.status == "awaiting_approval"
                    val busy = needsApproval || st.status == "streaming" || st.status == "connecting"

                    // Auto-speak completed assistant reply in Voice Mode
                    if (voiceEngine.state.value.isActive) {
                        if (st.status == "streaming" || st.status == "connecting") {
                            wasStreamingForVoice = true
                            voiceEngine.setWorkingHint("Thinking...")
                        } else if (wasStreamingForVoice && st.status == "idle") {
                            wasStreamingForVoice = false
                            val lastAssistant = st.items.lastOrNull { it is TimelineItem.AssistantMessage } as? TimelineItem.AssistantMessage
                            if (lastAssistant != null && lastAssistant.id != lastSpokenMessageId) {
                                lastSpokenMessageId = lastAssistant.id
                                voiceEngine.speak(lastAssistant.text)
                            }
                        } else if (needsApproval) {
                            voiceEngine.setWorkingHint("Waiting for your approval...")
                        }
                    } else {
                        wasStreamingForVoice = false
                    }

                    if (busy && preferences.keepaliveEnabled.value) {
                        idleReaper.markBusy()
                        AgyntSessionService.startOrUpdate(
                            context = app,
                            title = st.title.ifBlank { "Agynt" },
                            subtitle = if (needsApproval) "Waiting for your approval" else "Working...",
                            needsAttention = needsApproval,
                        )
                    } else {
                        AgyntSessionService.stop(app)
                        val localAwake = localController.state.value.transportState is TransportState.Connected
                        if (localAwake && !foregroundTracker.isInForeground.value) {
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
            foregroundTracker.isInForeground.collect { inForeground ->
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

    fun selectTab(tab: AgyntTab) {
        if (_currentTab.value != tab) {
            _statusMessage.value = null
        }
        _currentTab.value = tab
        if (tab == AgyntTab.MIND) {
            refreshMemoryFiles()
            refreshPermissionRules()
            refreshPersonas()
            refreshPushDistributor()
            viewModelScope.launch(Dispatchers.IO) { refreshRoutineData() }
            viewModelScope.launch { runtimeManager.refreshReadyState() }
        } else if (tab == AgyntTab.PROJECTS) {
            viewModelScope.launch(Dispatchers.IO) { refreshRemoteData() }
        }
    }

    // ── Share Sheet ──────────────────────────────────────────────────────────

    fun handleIncomingShare(payload: PendingSharePayload) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = shareInboxStore.addShare(
                subject = payload.subject,
                textContent = payload.text,
                mimeType = payload.mimeType,
                sourceUri = payload.uris.firstOrNull()?.toString(),
            )
            _pendingShare.value = payload.copy(shareId = saved.shareId)
        }
    }

    fun dismissPendingShare() { _pendingShare.value = null }

    fun askAgyntAboutShare(payload: PendingSharePayload, instruction: String) {
        _pendingShare.value = null
        val content = payload.formattedText().ifBlank { payload.uris.joinToString("\n") { it.toString() } }
        val prompt = buildString {
            if (instruction.isNotBlank()) { appendLine(instruction.trim()); appendLine() }
            append(content)
        }
        payload.shareId?.let { id -> viewModelScope.launch(Dispatchers.IO) { shareInboxStore.markConsumed(id) } }
        _currentTab.value = AgyntTab.CHAT
        startNewConversation(prompt)
    }

    fun saveShareToNotes(payload: PendingSharePayload) {
        _pendingShare.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val title = payload.subject?.ifBlank { null } ?: "Shared Clipping"
            val body = buildString {
                appendLine("# $title"); appendLine()
                val text = payload.formattedText()
                if (text.isNotBlank()) appendLine(text)
                if (payload.uris.isNotEmpty()) { appendLine(); payload.uris.forEach { appendLine("- $it") } }
            }
            val created = workspaceManager.createNote(title, body)
            payload.shareId?.let { shareInboxStore.markSavedToNote(it, created.relativePath) }
            _memoryFiles.value = workspaceManager.listFiles()
            _statusMessage.value = "Saved to ${created.relativePath}"
            _currentTab.value = AgyntTab.MIND
        }
    }

    // ── Remote Host Onboarding & SFTP Browser ────────────────────────────────

    fun generateEd25519Keypair(): GeneratedSshKeypair = sshKeyVault.generateEd25519Keypair()

    fun clearProbeState() {
        _lastProbeResult.value = null
        _pendingTofuFingerprint.value = null
        _probeInProgress.value = false
    }

    fun dismissTofu() {
        _pendingTofuFingerprint.value = null
        _probeInProgress.value = false
    }

    fun confirmTofuAndSave(draft: HostDraftRequest, fingerprint: String) {
        _pendingTofuFingerprint.value = null
        verifyAndSaveHost(draft.copy(acceptFingerprint = fingerprint))
    }

    fun verifyAndSaveHost(draft: HostDraftRequest) {
        viewModelScope.launch {
            _probeInProgress.value = true
            _lastProbeResult.value = null
            val auth = resolveDraftAuth(draft)
            if (auth == null) {
                _probeInProgress.value = false
                _lastProbeResult.value = SshProbeResult(false, errorLeg = 1, errorMessage = "Missing SSH key credentials.")
                return@launch
            }
            val tempHost = RemoteHostRecord(
                hostId = draft.hostId ?: "host_${UUID.randomUUID().toString().take(8)}",
                label = draft.label,
                hostname = draft.hostname,
                port = draft.port,
                username = draft.username,
                authType = draft.authType,
                defaultWorkspace = draft.defaultWorkspace,
                createdAt = ConversationStore.nowIso(),
            )
            val result = sshClient.verifyHost(tempHost, auth, draft.acceptFingerprint)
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
                            keyRef = "ssh_${tempHost.hostId}"
                            sshKeyVault.storeKey(
                                keyRef = keyRef,
                                privateKeyPem = auth.privateKeyPem,
                                passphrase = auth.passphrase,
                                publicKeyOpenSsh = draft.generatedKeypair?.publicKeyOpenSsh,
                            )
                        }
                        SshAuthConfig.TailscaleSsh -> Unit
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
                    refreshRemoteData()
                }
                _statusMessage.value = "Verified & saved ${tempHost.label} (agy ${result.agyVersion})."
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
                    refreshRemoteData()
                }
                _statusMessage.value = "${host.label} ready (agy ${res.agyVersion})."
            } else {
                _statusMessage.value = res.errorMessage ?: "Verification failed on leg ${res.errorLeg}."
            }
        }
    }

    fun deleteHost(host: RemoteHostRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            host.vaultKeyRef?.let { sshKeyVault.deleteKey(it) }
            remoteHostStore.deleteHost(host.hostId)
            refreshRemoteData()
            _statusMessage.value = "Removed ${host.label}."
        }
    }

    fun openFolderBrowser(host: RemoteHostRecord, initialPath: String) {
        _browsingHost.value = host
        navigateFolder(initialPath)
    }

    fun navigateFolder(path: String) {
        val host = _browsingHost.value ?: return
        _browsingPath.value = path
        _browsingLoading.value = true
        _browsingError.value = null
        viewModelScope.launch {
            val auth = loadAuthForHost(host) ?: run {
                _browsingLoading.value = false
                _browsingError.value = "Missing SSH key in vault."
                return@launch
            }
            runCatching { sshClient.listDirectory(host, auth, path) }
                .onSuccess { entries ->
                    _browsingEntries.value = entries
                    _browsingLoading.value = false
                }
                .onFailure { t ->
                    _browsingError.value = t.message ?: "Failed to list directory."
                    _browsingLoading.value = false
                }
        }
    }

    fun closeFolderBrowser() {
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
        val cleanLabel = label.trim().ifEmpty { cleanName.ifEmpty { "Default Cloud Project" } }
        viewModelScope.launch(Dispatchers.IO) {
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
        }
    }

    fun startCloudProjectChat(
        projectName: String? = null,
        projectId: String? = null,
        initialPrompt: String? = null,
    ) {
        detachRemoteController(force = true)
        detachCloudController()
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
        _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
        _activeDraft.value = ""
        lastPersistedSignature = ""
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
        detachRemoteController(force = false)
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
        _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
        _activeDraft.value = ""
        lastPersistedSignature = ""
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

    private fun isLocalSessionBusy(): Boolean {
        val st = localController.state.value.status
        return pendingActionGuard.value != null ||
            st == "streaming" ||
            st == "connecting" ||
            st == "awaiting_approval"
    }

    private fun createLocalTransport(agentSlug: String): LocalProotAcpTransport =
        LocalProotAcpTransport(
            runtimeManager = runtimeManager,
            agentName = agentSlug,
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            onBeforeConnect = {
                app.syncPersonasToWorkspace()
                app.syncMcpConfig()
            },
        )

    private fun createLocalController(transport: LocalProotAcpTransport): AcpSessionController =
        AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant(AgyCliContract.GUEST_WORKSPACE),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = viewModelScope,
        )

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
            ?: runCatching { personaStore.getPersonaBySlug(slug) }.getOrNull()
        app.activePersonaToolGroups = persona?.enabledToolGroups
    }

    private fun ensureLocalControllerForPersona(agentSlug: String): AcpSessionController {
        val resolved = resolveAvailablePersonaSlug(agentSlug)
        applyActivePersonaScope(resolved)
        if (localAgentSlug == resolved) {
            return localController
        }
        val oldController = localController
        localAgentSlug = resolved
        val nextTransport = createLocalTransport(resolved)
        val nextController = createLocalController(nextTransport)
        localTransport = nextTransport
        localController = nextController
        observeLocalController(nextController)
        _runtimeAwake.value = false
        viewModelScope.launch {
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
        detachRemoteController(force = true)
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
        _activeAttachMode.value = attachMode
        _activeDraft.value = ""
        lastPersistedSignature = ""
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

    private fun handleMcpRemoteDispatch(
        hostId: String,
        workspacePath: String,
        prompt: String,
        background: Boolean,
    ): String {
        val host = remoteHostStore.getHost(hostId)
            ?: throw IllegalArgumentException("Unknown remote host: $hostId")
        val parentConvId = _activeConversationId.value
        val newConvId = "pconv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val folderName = workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { host.label }

        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = newConvId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                workspacePath = workspacePath,
                title = folderName,
                preview = prompt.take(120),
                status = "connecting",
                parentConversationId = parentConvId,
                updatedAt = now,
                createdAt = now,
            ),
        )
        val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
        if (background) {
            conversationStore.replaceMessages(newConvId, listOf(userMsg))
        }

        // Insert linked Project Mode card inside the active Assistant chat
        if (parentConvId != null && _activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) {
            localController.appendExternalItem(
                TimelineItem.HandoffCard(
                    id = "ho_${UUID.randomUUID().toString().take(8)}",
                    targetConversationId = newConvId,
                    hostLabel = host.label,
                    workspacePath = workspacePath,
                    promptPreview = prompt.take(160),
                    status = if (background) "running (detached)" else "starting",
                ),
            )
        }

        if (background) {
            detachedJob?.cancel()
            detachedConvId = newConvId
            detachedJob = viewModelScope.launch(Dispatchers.IO) {
                refreshAllData()
                val auth = loadAuthForHost(host)
                if (auth == null) {
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                    conversationStore.replaceMessages(newConvId, listOf(userMsg, errItem))
                    conversationStore.getConversation(newConvId)?.let { existing ->
                        conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                    }
                    if (_activeConversationId.value == newConvId) {
                        _sessionState.value = _sessionState.value.copy(items = listOf(userMsg, errItem), status = "error", errorMessage = errItem.message)
                    }
                    localController.updateHandoffCardStatus(newConvId, "error")
                    refreshAllData()
                    return@launch
                }

                var outText = ""
                var convSid: String? = null
                val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
                val outcome = runCatching {
                    sshClient.runDetachedServerTurn(
                        host = host,
                        auth = auth,
                        workspacePath = workspacePath,
                        acpSessionId = null,
                        prompt = prompt,
                        onTextDelta = { chunk ->
                            outText += chunk
                            if (_activeConversationId.value == newConvId) {
                                _sessionState.value = _sessionState.value.copy(
                                    sessionId = convSid,
                                    items = listOf(userMsg, TimelineItem.AssistantMessage(assistantId, outText)),
                                    status = "streaming",
                                )
                            }
                        },
                        onSessionId = { convSid = it },
                    )
                }
                val finalItems = mutableListOf<TimelineItem>(userMsg)
                if (outText.isNotBlank()) finalItems.add(TimelineItem.AssistantMessage(assistantId, outText))
                var finalStatus = "idle"
                outcome.onSuccess { res ->
                    if (res.exitCode != 0 && outText.isBlank()) {
                        finalStatus = "error"
                        finalItems.add(
                            TimelineItem.SystemNotice(
                                "err_${UUID.randomUUID().toString().take(6)}",
                                res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" },
                                isError = true,
                            ),
                        )
                    }
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    finalStatus = "error"
                    finalItems.add(
                        TimelineItem.SystemNotice(
                            "err_${UUID.randomUUID().toString().take(6)}",
                            t.message ?: "Detached SSH error",
                            isError = true,
                        ),
                    )
                }
                conversationStore.replaceMessages(newConvId, finalItems)
                conversationStore.getConversation(newConvId)?.let { existing ->
                    conversationStore.upsertConversation(
                        existing.copy(
                            acpSessionId = convSid ?: existing.acpSessionId,
                            preview = outText.take(120).ifBlank { existing.preview },
                            status = finalStatus,
                            updatedAt = ConversationStore.nowIso(),
                        ),
                    )
                }
                if (_activeConversationId.value == newConvId) {
                    _sessionState.value = _sessionState.value.copy(
                        sessionId = convSid,
                        items = finalItems,
                        status = finalStatus,
                    )
                }
                localController.updateHandoffCardStatus(newConvId, if (finalStatus == "error") "error" else "completed")
                refreshAllData()
            }
        } else {
            remoteHandoffJob?.cancel()
            remoteHandoffJob = viewModelScope.launch {
                withContext(Dispatchers.IO) { refreshAllData() }
                val auth = loadAuthForHost(host)
                if (auth == null) {
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                    withContext(Dispatchers.IO) {
                        conversationStore.replaceMessages(newConvId, listOf(userMsg, errItem))
                        conversationStore.getConversation(newConvId)?.let { existing ->
                            conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                        }
                        refreshAllData()
                    }
                    if (_activeConversationId.value == newConvId) {
                        _sessionState.value = _sessionState.value.copy(items = listOf(userMsg, errItem), status = "error", errorMessage = errItem.message)
                    }
                    localController.updateHandoffCardStatus(newConvId, "error")
                    return@launch
                }

                var ctrl: AcpSessionController? = null
                try {
                    ctrl = ensureRemoteController(
                        conversationId = newConvId,
                        host = host,
                        auth = auth,
                        workspace = workspacePath,
                        cachedSid = null,
                        cancelHandoffJob = false,
                    )
                    ctrl.initialize()
                    val resolvedCwd = remoteTransport?.resolvedWorkspacePath ?: workspacePath
                    val sid = ctrl.attachOrResume(null, resolvedCwd)
                    withContext(Dispatchers.IO) {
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
                    ctrl.sendPrompt(prompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Remote dispatch failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    if (ctrl != null) {
                        if (ctrl.state.value.items.none { it is TimelineItem.UserMessage }) {
                            ctrl.appendExternalItem(userMsg)
                        }
                        ctrl.appendExternalItem(errItem)
                        persistRemoteBackgroundSnapshot(newConvId, host.hostId, workspacePath, ctrl.state.value.copy(status = "error", errorMessage = errMsg))
                    } else {
                        withContext(Dispatchers.IO) {
                            conversationStore.replaceMessages(newConvId, listOf(userMsg, errItem))
                            conversationStore.getConversation(newConvId)?.let { existing ->
                                conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                            }
                            refreshAllData()
                        }
                        if (_activeConversationId.value == newConvId) {
                            _sessionState.value = _sessionState.value.copy(items = listOf(userMsg, errItem), status = "error", errorMessage = errMsg)
                        }
                    }
                    localController.updateHandoffCardStatus(newConvId, "error")
                }
            }
        }
        return "Dispatched task to ${host.label} ($workspacePath) as conversation $newConvId. A linked Project card has been added to chat."
    }

    fun openConversation(conversationId: String) {
        viewModelScope.launch {
            val (record, messages, draft) = withContext(Dispatchers.IO) {
                Triple(
                    conversationStore.getConversation(conversationId),
                    conversationStore.loadMessages(conversationId),
                    conversationStore.loadDraft(conversationId),
                )
            }
            if (record == null) return@launch

            if (record.mode == ConversationRecord.MODE_PROJECT_SSH && record.hostId != null) {
                detachCloudController()
                val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(record.hostId) }
                if (remoteControllerConvId == record.conversationId && remoteController != null) {
                    _activeConversationId.value = record.conversationId
                    _activeConversationMode.value = record.mode
                    _activeHostId.value = host?.hostId ?: record.hostId
                    _activeHostLabel.value = host?.label ?: "Remote"
                    _activeWorkspacePath.value = remoteTransport?.resolvedWorkspacePath ?: record.workspacePath
                    _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
                    _activeDraft.value = draft
                    lastPersistedSignature = ""
                    _sessionState.value = remoteController!!.state.value
                } else {
                    detachRemoteController(force = true)
                    _activeConversationId.value = record.conversationId
                    _activeConversationMode.value = record.mode
                    _activeHostId.value = host?.hostId ?: record.hostId
                    _activeHostLabel.value = host?.label ?: "Remote"
                    _activeWorkspacePath.value = record.workspacePath
                    _activeAttachMode.value = if (detachedJob?.isActive == true && detachedConvId == record.conversationId) {
                        RemoteAttachMode.SERVER_DETACHED
                    } else {
                        RemoteAttachMode.ACP_DIRECT
                    }
                    _activeDraft.value = draft
                    lastPersistedSignature = ""
                    _sessionState.value = SessionUiState(
                        sessionId = record.acpSessionId,
                        target = ExecutionTarget.RemoteSsh(record.hostId, record.workspacePath, _activeAttachMode.value),
                        title = record.title,
                        items = messages,
                    )
                }
            } else if (record.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                detachRemoteController(force = false)
                if (cloudControllerConvId != record.conversationId) {
                    detachCloudController()
                }
                _activeConversationId.value = record.conversationId
                _activeConversationMode.value = record.mode
                _activeHostId.value = null
                _activeHostLabel.value = record.workspacePath
                _activeWorkspacePath.value = record.workspacePath
                _activeAttachMode.value = RemoteAttachMode.ACP_DIRECT
                _activeDraft.value = draft
                lastPersistedSignature = ""
                _sessionState.value = cloudController?.state?.value ?: SessionUiState(
                    sessionId = record.acpSessionId,
                    target = ExecutionTarget.CloudRemoteAgent(record.workspacePath.takeUnless { it == "default" }),
                    title = record.title,
                    items = messages,
                )
            } else {
                detachRemoteController(force = false)
                detachCloudController()
                val resolvedSlug = resolveAvailablePersonaSlug(record.agentId)
                val ctrl = ensureLocalControllerForPersona(resolvedSlug)
                _activeConversationId.value = record.conversationId
                _activeConversationMode.value = record.mode
                _activeWorkspacePath.value = record.workspacePath
                _activeDraft.value = draft
                lastPersistedSignature = ""
                _activeHostId.value = null
                _activeHostLabel.value = null
                ctrl.restoreCachedView(record.acpSessionId, record.title, messages)
                _sessionState.value = ctrl.state.value
            }
        }
    }

    fun backToHub() {
        val activeId = _activeConversationId.value
        if (activeId != null) {
            val currentDraft = _activeDraft.value
            viewModelScope.launch(Dispatchers.IO) {
                conversationStore.saveDraft(activeId, currentDraft)
                refreshAllData()
            }
        }
        detachRemoteController(force = false)
        _activeConversationId.value = null
    }

    fun onDraftChange(text: String) {
        _activeDraft.value = text
        val activeId = _activeConversationId.value ?: return
        viewModelScope.launch(Dispatchers.IO) { conversationStore.saveDraft(activeId, text) }
    }

    fun sendPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val activeId = _activeConversationId.value ?: run {
            startNewConversation(trimmed)
            return
        }
        _activeDraft.value = ""

        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH) {
            sendRemotePrompt(activeId, trimmed)
            return
        }
        if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD) {
            sendCloudPrompt(activeId, trimmed)
            return
        }

        viewModelScope.launch {
            withContext(Dispatchers.IO) { conversationStore.clearDraft(activeId) }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(activeId) }
            val resolvedSlug = resolveAvailablePersonaSlug(record?.agentId ?: _activePersonaSlug.value)
            val ctrl = ensureLocalControllerForPersona(resolvedSlug)
            val existingSessionId = record?.acpSessionId
            try {
                val sid = ctrl.attachOrResume(
                    acpSessionId = existingSessionId ?: ctrl.state.value.sessionId,
                    cwd = AgyCliContract.GUEST_WORKSPACE,
                )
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
                ctrl.sendPrompt(trimmed)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Failed to start local agy session."
            }
        }
    }

    private fun sendRemotePrompt(conversationId: String, prompt: String) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: "~"
        viewModelScope.launch {
            withContext(Dispatchers.IO) { conversationStore.clearDraft(conversationId) }
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) } ?: run {
                _statusMessage.value = "Remote host no longer exists."
                return@launch
            }
            val auth = loadAuthForHost(host) ?: run {
                _statusMessage.value = "SSH key not found in vault."
                return@launch
            }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(conversationId) }

            if (_activeAttachMode.value == RemoteAttachMode.SERVER_DETACHED) {
                runDetachedPrompt(conversationId, host, auth, workspace, record?.acpSessionId, prompt)
                return@launch
            }

            try {
                val ctrl = ensureRemoteController(conversationId, host, auth, workspace, record?.acpSessionId)
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    ctrl.initialize()
                }
                val resolvedCwd = remoteTransport?.resolvedWorkspacePath ?: workspace
                val sid = ctrl.attachOrResume(record?.acpSessionId ?: ctrl.state.value.sessionId, resolvedCwd)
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
                ctrl.sendPrompt(prompt)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "SSH connection failed."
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
    ) {
        detachedJob?.cancel()
        detachedConvId = conversationId
        val userItem = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(8)}", prompt)
        val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
        _sessionState.value = _sessionState.value.copy(
            items = _sessionState.value.items + userItem,
            status = "streaming",
            errorMessage = null,
        )
        detachedJob = viewModelScope.launch {
            var accum = ""
            var sid = existingSid
            runCatching {
                sshClient.runDetachedServerTurn(
                    host = host,
                    auth = auth,
                    workspacePath = workspace,
                    acpSessionId = existingSid,
                    prompt = prompt,
                    onSessionId = { sid = it },
                    onTextDelta = { chunk ->
                        accum += chunk
                        val cur = _sessionState.value.items.filterNot { it.id == assistantId }
                        _sessionState.value = _sessionState.value.copy(
                            sessionId = sid,
                            items = cur + TimelineItem.AssistantMessage(assistantId, accum),
                        )
                    },
                )
            }.onSuccess { res ->
                val notice = if (res.exitCode != 0 && accum.isBlank()) {
                    listOf(TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" }, isError = true))
                } else emptyList()
                _sessionState.value = _sessionState.value.copy(
                    sessionId = sid,
                    items = _sessionState.value.items + notice,
                    status = "idle",
                )
            }.onFailure { t ->
                _sessionState.value = _sessionState.value.copy(
                    items = _sessionState.value.items + TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", t.message ?: "Detached SSH error", isError = true),
                    status = "error",
                )
            }
        }
    }

    private fun isRemoteSessionBusy(): Boolean {
        val st = remoteController?.state?.value?.status
        return st == "connecting" || st == "streaming" || st == "awaiting_approval" || detachedJob?.isActive == true
    }

    private fun ensureRemoteController(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        cachedSid: String?,
        cancelHandoffJob: Boolean = true,
    ): AcpSessionController {
        val existing = remoteController
        if (existing != null && remoteControllerConvId == conversationId) return existing
        if (existing != null) detachRemoteController(force = true, cancelHandoffJob = cancelHandoffJob)
        val transport = SshExecAcpTransport(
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
            scope = viewModelScope,
        )
        if (_activeConversationId.value == conversationId) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid ?: _sessionState.value.sessionId,
                title = _sessionState.value.title,
                items = _sessionState.value.items,
            )
        }
        remoteTransport = transport
        remoteController = ctrl
        remoteControllerConvId = conversationId
        remoteStateObserverJob?.cancel()
        remoteStateObserverJob = viewModelScope.launch {
            ctrl.state.collect { st ->
                val isViewingThis = _activeConversationMode.value == ConversationRecord.MODE_PROJECT_SSH &&
                    _activeConversationId.value == conversationId
                if (isViewingThis) {
                    _sessionState.value = st
                }
                if (st.items.isNotEmpty() || st.sessionId != null) {
                    persistRemoteBackgroundSnapshot(conversationId, host.hostId, transport.resolvedWorkspacePath, st)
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
                    localController.updateHandoffCardStatus(conversationId, cardStatus)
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
        return ctrl
    }

    private fun persistRemoteBackgroundSnapshot(
        conversationId: String,
        hostId: String,
        workspacePath: String,
        st: SessionUiState,
    ) {
        val lastItemText = st.items.lastOrNull()?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                is TimelineItem.SystemNotice -> it.message
                is TimelineItem.HandoffCard -> it.promptPreview
                else -> ""
            }
        }.orEmpty()
        val sig = "$conversationId|${st.sessionId}|${st.title}|${st.status}|${st.items.size}|${lastItemText.length}"
        if (sig == lastBackgroundPersistSig) return
        lastBackgroundPersistSig = sig

        val preview = st.items.lastOrNull {
            it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
        }?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                else -> ""
            }
        }.orEmpty().let { AgyntMarkdownParser.toPlainPreview(it, 140) }

        viewModelScope.launch(Dispatchers.IO) {
            val existing = conversationStore.getConversation(conversationId)
            val now = ConversationStore.nowIso()
            val derivedTitle = when {
                st.title.isNotBlank() && st.title != "New Chat" -> st.title
                existing != null && existing.title != "New Chat" -> existing.title
                else -> workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { "Remote Project" }
            }
            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = conversationId,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = existing?.hostId ?: hostId,
                    projectId = existing?.projectId,
                    acpSessionId = st.sessionId ?: existing?.acpSessionId,
                    workspacePath = workspacePath,
                    title = derivedTitle,
                    preview = preview.ifBlank { existing?.preview.orEmpty() },
                    status = st.status,
                    modelId = st.configOptions.firstOrNull { it.id == "model" }?.currentValue ?: existing?.modelId,
                    thoughtLevel = st.configOptions.firstOrNull { it.id == "thought_level" }?.currentValue ?: existing?.thoughtLevel,
                    agentId = existing?.agentId,
                    parentConversationId = existing?.parentConversationId,
                    isPinned = existing?.isPinned ?: false,
                    updatedAt = now,
                    createdAt = existing?.createdAt ?: now,
                ),
            )
            if (st.items.isNotEmpty()) conversationStore.replaceMessages(conversationId, st.items)
            _projectConversations.value = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
        }
    }

    private fun scheduleRemoteReconnect() {
        remoteReconnectJob?.cancel()
        remoteReconnectJob = viewModelScope.launch {
            _isReconnecting.value = true
            val delays = listOf(1_500L, 3_000L, 6_000L)
            for (waitMs in delays) {
                delay(waitMs)
                if (_activeConversationMode.value != ConversationRecord.MODE_PROJECT_SSH) break
                val workspace = _activeWorkspacePath.value ?: break
                val ctrl = remoteController ?: break
                val ok = runCatching {
                    if (ctrl.state.value.transportState !is TransportState.Connected) {
                        ctrl.initialize()
                    }
                    val resolvedCwd = remoteTransport?.resolvedWorkspacePath ?: workspace
                    ctrl.attachOrResume(ctrl.state.value.sessionId, resolvedCwd)
                }.isSuccess
                if (ok) break
            }
            _isReconnecting.value = false
        }
    }

    fun reconnectRemote() {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        val convId = _activeConversationId.value ?: return
        viewModelScope.launch {
            _isReconnecting.value = true
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(convId) }
            if (host != null && auth != null) {
                runCatching {
                    val ctrl = ensureRemoteController(convId, host, auth, workspace, record?.acpSessionId)
                    if (ctrl.state.value.transportState !is TransportState.Connected) {
                        ctrl.initialize()
                    }
                    val resolvedCwd = remoteTransport?.resolvedWorkspacePath ?: workspace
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
                }.onFailure { t ->
                    _statusMessage.value = t.message ?: "SSH reconnect failed."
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
        _remoteDiffLoading.value = true
        _remoteDiffError.value = null
        viewModelScope.launch {
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            if (host == null || auth == null) {
                _remoteDiffError.value = "Host or SSH key unavailable."
                _remoteDiffLoading.value = false
                return@launch
            }
            runCatching { sshClient.fetchGitDiff(host, auth, workspace) }
                .onSuccess { diff -> _remoteDiffText.value = diff; _remoteDiffLoading.value = false }
                .onFailure { t -> _remoteDiffError.value = t.message; _remoteDiffLoading.value = false }
        }
    }

    fun fetchRemoteFiles(query: String) {
        val hostId = _activeHostId.value ?: return
        val workspace = _activeWorkspacePath.value ?: return
        _remoteFilesLoading.value = true
        viewModelScope.launch {
            val host = withContext(Dispatchers.IO) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            if (host == null || auth == null) {
                _remoteFilesLoading.value = false
                return@launch
            }
            _remoteFiles.value = runCatching { sshClient.listWorkspaceFiles(host, auth, workspace, query) }
                .getOrDefault(emptyList())
            _remoteFilesLoading.value = false
        }
    }

    private fun detachRemoteController(force: Boolean = true, cancelHandoffJob: Boolean = true) {
        if (!force && isRemoteSessionBusy()) return
        remoteReconnectJob?.cancel()
        remoteReconnectJob = null
        if (cancelHandoffJob) {
            remoteHandoffJob?.cancel()
            remoteHandoffJob = null
        }
        remoteStateObserverJob?.cancel()
        remoteStateObserverJob = null
        val old = remoteController
        remoteController = null
        remoteTransport = null
        remoteControllerConvId = null
        _isReconnecting.value = false
        if (old != null) {
            viewModelScope.launch { runCatching { old.disconnectPreservingView() } }
        }
    }

    fun cancelTurn() {
        actionGuardBroker.cancelAll()
        detachedJob?.cancel()
        viewModelScope.launch { currentController().cancelTurn() }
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
                _statusMessage.value = t.message ?: "Failed to update model setting."
            }
        }
    }

    fun renameConversation(conversationId: String, title: String) {
        val clean = title.trim().ifEmpty { return }
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.updateTitle(conversationId, clean)
            if (_activeConversationId.value == conversationId) {
                currentController().restoreCachedView(
                    acpSessionId = _sessionState.value.sessionId,
                    title = clean,
                    items = _sessionState.value.items,
                )
            }
            refreshAllData()
        }
    }

    fun togglePinConversation(conversationId: String, pinned: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.setPinned(conversationId, pinned)
            refreshAllData()
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.deleteConversation(conversationId)
            if (_activeConversationId.value == conversationId) _activeConversationId.value = null
            refreshAllData()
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

    fun readPersonaInstructions(slug: String): String =
        runCatching { workspaceManager.readPersonaInstructions(slug) }.getOrDefault("")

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
        viewModelScope.launch(Dispatchers.IO) { refreshPersonasSync() }
    }

    private fun refreshPersonasSync() {
        val list = runCatching { personaStore.seedBuiltinsIfMissing() }.getOrDefault(emptyList())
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
        }
    }

    fun readMemoryFile(relativePath: String): String =
        runCatching { workspaceManager.readFile(relativePath) }.getOrDefault("")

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
        viewModelScope.launch(Dispatchers.IO) {
            _memorySearchResults.value = runCatching { workspaceManager.search(query) }.getOrDefault(emptyList())
        }
    }

    fun exportMemoryZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.contentResolver.openOutputStream(uri)?.use { workspaceManager.exportZip(it) }
                    ?: throw IllegalStateException("Could not open export destination.")
                _statusMessage.value = "Exported $count memory file(s)."
            }.onFailure { _statusMessage.value = it.message ?: "Export failed." }
        }
    }

    fun importMemoryZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.contentResolver.openInputStream(uri)?.use { workspaceManager.importZip(it) }
                    ?: throw IllegalStateException("Could not open selected zip file.")
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Imported $count memory file(s)."
            }.onFailure { _statusMessage.value = it.message ?: "Import failed." }
        }
    }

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
            _statusMessage.value = "Local runtime put to sleep."
        }
    }

    fun updateAgyCli() {
        viewModelScope.launch {
            _statusMessage.value = "Updating Antigravity CLI..."
            localController.disconnectPreservingView()
            val res = runtimeManager.updateAgyCli()
            _statusMessage.value = if (res.exitCode == 0) "Antigravity CLI updated." else "Update exited ${res.exitCode}."
        }
    }

    fun pruneOldBackups() {
        viewModelScope.launch {
            val removed = runtimeManager.pruneOldBackups()
            _statusMessage.value = "Pruned $removed old backup file(s)."
        }
    }

    fun compactConversations() {
        viewModelScope.launch {
            val res = runtimeManager.compactConversations()
            _statusMessage.value = if (res.exitCode == 0) "Conversations compacted." else "Compaction exited ${res.exitCode}."
        }
    }

    fun signOut() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            detachRemoteController(force = true)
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

    private suspend fun resolveDraftAuth(draft: HostDraftRequest): SshAuthConfig? = withContext(Dispatchers.IO) {
        when (draft.authType) {
            RemoteHostRecord.AUTH_TAILSCALE_SSH -> SshAuthConfig.TailscaleSsh
            RemoteHostRecord.AUTH_ED25519_GENERATED -> draft.generatedKeypair?.let { SshAuthConfig.KeyAuth(it.privateKeyPem) }
            RemoteHostRecord.AUTH_IMPORTED_KEY -> draft.importedPrivateKeyPem?.let { SshAuthConfig.KeyAuth(it, draft.importedPassphrase) }
            else -> null
        }
    }

    private suspend fun loadAuthForHost(host: RemoteHostRecord): SshAuthConfig? = withContext(Dispatchers.IO) {
        if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) return@withContext SshAuthConfig.TailscaleSsh
        val ref = host.vaultKeyRef ?: return@withContext null
        val cred = sshKeyVault.loadKey(ref) ?: return@withContext null
        SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
    }

    private fun sendCloudPrompt(conversationId: String, prompt: String) {
        val projectName = _activeWorkspacePath.value?.takeUnless { it == "default" || it.isBlank() }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { conversationStore.clearDraft(conversationId) }
            val record = withContext(Dispatchers.IO) { conversationStore.getConversation(conversationId) }
            val agyVer = (bootstrapState.value as? BootstrapState.Ready)?.agyVersion ?: "1.6.5"
            try {
                val ctrl = ensureCloudController(conversationId, projectName, agyVer, record?.acpSessionId)
                val sid = ctrl.attachOrResume(record?.acpSessionId ?: ctrl.state.value.sessionId, projectName ?: "default")
                withContext(Dispatchers.IO) {
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid) {
                            conversationStore.upsertConversation(existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()))
                        }
                    }
                }
                ctrl.sendPrompt(prompt)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Cloud agent request failed."
            }
        }
    }

    private fun ensureCloudController(
        conversationId: String,
        projectName: String?,
        agyVersion: String,
        cachedSid: String?,
    ): AcpSessionController {
        val existing = cloudController
        if (existing != null && cloudControllerConvId == conversationId) return existing
        detachCloudController()
        val transport = CloudRemoteAgentTransport(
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
            scope = viewModelScope,
        )
        if (_activeConversationId.value == conversationId) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid ?: _sessionState.value.sessionId,
                title = _sessionState.value.title,
                items = _sessionState.value.items,
            )
        }
        cloudController = ctrl
        cloudControllerConvId = conversationId
        cloudStateObserverJob?.cancel()
        cloudStateObserverJob = viewModelScope.launch {
            ctrl.state.collect { st ->
                if (_activeConversationMode.value == ConversationRecord.MODE_PROJECT_CLOUD &&
                    _activeConversationId.value == conversationId
                ) {
                    _sessionState.value = st
                }
            }
        }
        return ctrl
    }

    private fun detachCloudController() {
        cloudStateObserverJob?.cancel()
        cloudStateObserverJob = null
        val old = cloudController
        cloudController = null
        cloudControllerConvId = null
        if (old != null) {
            viewModelScope.launch { runCatching { old.disconnectPreservingView() } }
        }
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

    fun toggleVoiceMicMuted() = voiceEngine.toggleMicMuted()
    fun toggleVoiceAgentMuted() = voiceEngine.toggleAgentMuted()
    fun cycleVoiceSpeed() = voiceEngine.cycleSpeed()
    fun setVoiceMinimized(minimized: Boolean) = voiceEngine.setMinimized(minimized)
    fun setShowVoicePicker(show: Boolean) = voiceEngine.setShowVoicePicker(show)
    fun selectVoice(voiceId: String) = voiceEngine.selectVoice(voiceId)
    fun interruptVoiceSpeaking() = voiceEngine.interruptSpeakingAndListen()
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

    fun saveRoutine(
        title: String,
        prompt: String,
        schedule: String,
        requireWifi: Boolean,
        requireCharging: Boolean,
    ) {
        val cleanTitle = title.trim().ifEmpty { return }
        val cleanPrompt = prompt.trim().ifEmpty { return }
        viewModelScope.launch(Dispatchers.IO) {
            val rec = RoutineRecord(
                routineId = "rt_${UUID.randomUUID().toString().take(8)}",
                title = cleanTitle,
                prompt = cleanPrompt,
                cronOrSchedule = schedule.trim().ifEmpty { "daily@07:30" },
                enabled = true,
                requireWifi = requireWifi,
                requireCharging = requireCharging,
                createdAt = ConversationStore.nowIso(),
            )
            routineStore.upsertRoutine(rec)
            RoutineScheduler.scheduleRoutine(app, rec)
            refreshRoutineData()
            _statusMessage.value = "Scheduled \"$cleanTitle\"."
        }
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
            _statusMessage.value = if (enabled) "ntfy push alerts updated." else "ntfy push alerts disabled."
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

    private fun refreshAllData() {
        _conversations.value = conversationStore.listConversations(ConversationRecord.MODE_ASSISTANT_LOCAL)
        refreshPersonasSync()
        refreshRemoteData()
        refreshRoutineData()
        refreshMemoryFiles()
        refreshPermissionRules()
        refreshPushDistributor()
        _hasNtfyToken.value = runCatching {
            !sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem.isNullOrBlank()
        }.getOrDefault(false)
        AgyntWidgets.refreshAll(app)
    }

    private fun refreshRemoteData() {
        _remoteHosts.value = remoteHostStore.listHosts()
        _pinnedProjects.value = remoteHostStore.listProjects()
        val sshConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
        val cloudConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_CLOUD)
        _projectConversations.value = (sshConvos + cloudConvos)
            .sortedWith(compareByDescending<ConversationRecord> { it.isPinned }.thenByDescending { it.updatedAt })
    }

    private fun refreshRoutineData() {
        _routines.value = routineStore.listRoutines()
        _inboxItems.value = routineStore.listInboxItems(limit = 50)
        _unreadInboxCount.value = routineStore.unreadCount()
        AgyntWidgets.refreshAll(app)
    }

    private fun refreshPermissionRules() {
        _permissionRules.value = permissionRuleStore.listRules(AgyntApp.MCP_RULE_SCOPE)
    }

    private fun persistActiveConversation(conversationId: String, st: SessionUiState) {
        val lastItemText = st.items.lastOrNull()?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                is TimelineItem.SystemNotice -> it.message
                is TimelineItem.HandoffCard -> it.promptPreview
                else -> ""
            }
        }.orEmpty()
        val sig = "$conversationId|${st.sessionId}|${st.title}|${st.status}|${st.items.size}|${lastItemText.length}"
        if (sig == lastPersistedSignature) return
        lastPersistedSignature = sig

        val preview = st.items.lastOrNull {
            it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
        }?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                else -> ""
            }
        }.orEmpty().let { AgyntMarkdownParser.toPlainPreview(it, 140) }

        viewModelScope.launch(Dispatchers.IO) {
            val existing = conversationStore.getConversation(conversationId)
            val now = ConversationStore.nowIso()
            val derivedTitle = when {
                st.title.isNotBlank() && st.title != "New Chat" -> st.title
                existing != null && existing.title != "New Chat" -> existing.title
                else -> st.items.firstOrNull { it is TimelineItem.UserMessage }
                    ?.let { (it as TimelineItem.UserMessage).text.replace('\n', ' ').trim().take(48) }
                    ?.ifBlank { "New Chat" }
                    ?: "New Chat"
            }
            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = conversationId,
                    mode = existing?.mode ?: _activeConversationMode.value,
                    hostId = existing?.hostId ?: _activeHostId.value,
                    projectId = existing?.projectId,
                    acpSessionId = st.sessionId ?: existing?.acpSessionId,
                    workspacePath = existing?.workspacePath ?: _activeWorkspacePath.value ?: AgyCliContract.GUEST_WORKSPACE,
                    title = derivedTitle,
                    preview = preview,
                    status = st.status,
                    modelId = st.configOptions.firstOrNull { it.id == "model" }?.currentValue ?: existing?.modelId,
                    thoughtLevel = st.configOptions.firstOrNull { it.id == "thought_level" }?.currentValue ?: existing?.thoughtLevel,
                    agentId = existing?.agentId ?: if (_activeConversationMode.value == ConversationRecord.MODE_ASSISTANT_LOCAL) _activePersonaSlug.value else null,
                    parentConversationId = existing?.parentConversationId,
                    isPinned = existing?.isPinned ?: false,
                    updatedAt = now,
                    createdAt = existing?.createdAt ?: now,
                ),
            )
            if (st.items.isNotEmpty()) conversationStore.replaceMessages(conversationId, st.items)
            _conversations.value = conversationStore.listConversations(ConversationRecord.MODE_ASSISTANT_LOCAL)
            val sshConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_SSH)
            val cloudConvos = conversationStore.listConversations(ConversationRecord.MODE_PROJECT_CLOUD)
            _projectConversations.value = (sshConvos + cloudConvos)
                .sortedWith(compareByDescending<ConversationRecord> { it.isPinned }.thenByDescending { it.updatedAt })
            AgyntWidgets.refreshAll(app)
        }
    }

    override fun onCleared() {
        app.remoteTaskDispatcher = null
        app.onInboxChanged = null
        app.onPushStateChanged = null
        app.onRoutineFinished = null
        app.isInteractiveChatActive = false
        voiceEngine.release()
        idleReaper.cancel()
        actionGuardBroker.cancelAll()
        detachRemoteController(force = true)
        detachCloudController()
        AgyntSessionService.stop(app)
        authFlow.cancel()
        super.onCleared()
    }
}
