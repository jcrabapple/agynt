package us.snakepit.agynt.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationSearchHit
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.data.ConversationSearchHit
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState

enum class AgyntTab(val label: String) {
    CHAT("Chat"),
    PROJECTS("Projects"),
    MIND("Mind"),
}

@Composable
fun ShareIntakeRoute(
    share: us.snakepit.agynt.service.PendingSharePayload,
    vm: AgyntViewModel,
) {
    val activeConversationId by vm.activeConversationId.collectAsState()
    val activeConversationMode by vm.activeConversationMode.collectAsState()
    val hasActiveLocalChat = activeConversationId != null &&
        activeConversationMode == ConversationRecord.MODE_ASSISTANT_LOCAL
    ShareIntakeSheet(
        payload = share,
        workspaceDir = vm.workspaceDir,
        hasActiveLocalChat = hasActiveLocalChat,
        onAskAgynt = vm::askAgyntAboutShare,
        onSaveToNotes = vm::saveShareToNotes,
        onDismiss = vm::dismissPendingShare,
    )
}

@Composable
fun OnboardingRoute(
    bootstrapState: BootstrapState,
    vm: AgyntViewModel,
) {
    val authState by vm.authState.collectAsState()
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val disableSeccomp by vm.disableSeccomp.collectAsState()

    OnboardingScreen(
        bootstrapState = bootstrapState,
        authState = authState,
        bootstrapLogs = bootstrapLogs,
        disableSeccomp = disableSeccomp,
        onToggleDisableSeccomp = vm::setDisableSeccomp,
        onBeginSetup = vm::startBootstrap,
        onRetryBootstrap = vm::startBootstrap,
        onStartSignIn = vm::startSignIn,
        onSubmitAuthCode = vm::submitAuthCode,
        onCancelSignIn = vm::cancelSignIn,
    )
}

@Composable
fun ExportChatRoute(
    vm: AgyntViewModel,
    onSaveToDevice: (conversationId: String, title: String, options: ExportOptions) -> Unit,
    onShareFile: (conversationId: String, title: String, options: ExportOptions) -> Unit,
) {
    val exportTarget by vm.exportTargetConversation.collectAsState()
    exportTarget?.let { convo ->
        ExportChatBottomSheet(
            conversationTitle = convo.title,
            onDismiss = vm::dismissExportSheet,
            onSaveToDevice = { options ->
                vm.dismissExportSheet()
                onSaveToDevice(convo.conversationId, convo.title, options)
            },
            onShareFile = { options ->
                onShareFile(convo.conversationId, convo.title, options)
            },
        )
    }
}

@Composable
fun AgyntShellRoute(
    bootstrapState: BootstrapState.Ready,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
) {
    val activeConversationId by vm.activeConversationId.collectAsState()

    if (activeConversationId != null) {
        ChatConsoleRoute(
            bootstrapState = bootstrapState,
            activeConversationId = activeConversationId!!,
            vm = vm,
            onStartVoiceMode = onStartVoiceMode,
            onVoiceRecoveryAction = onVoiceRecoveryAction,
        )
        return
    }

    AgyntTabsRoute(
        bootstrapState = bootstrapState,
        vm = vm,
        onStartVoiceMode = onStartVoiceMode,
    )
}

@Composable
private fun AgyntTabsRoute(
    bootstrapState: BootstrapState.Ready,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val currentTab by vm.currentTab.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid),
    ) {
        when (currentTab) {
            AgyntTab.CHAT -> ChatsHubRoute(
                agyVersion = bootstrapState.agyVersion,
                vm = vm,
                onStartVoiceMode = onStartVoiceMode,
            )
            AgyntTab.PROJECTS -> ProjectsRoute(vm = vm)
            AgyntTab.MIND -> MindRoute(
                bootstrapState = bootstrapState,
                vm = vm,
            )
        }

        // Detached 3-tab floating pill bottom navigation bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
                .clip(AgyntShapes.dock)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.dock)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingNavPillItem(
                icon = Icons.Rounded.ChatBubbleOutline,
                label = AgyntTab.CHAT.label,
                selected = currentTab == AgyntTab.CHAT,
                onClick = { vm.selectTab(AgyntTab.CHAT) },
            )
            FloatingNavPillItem(
                icon = Icons.Rounded.Terminal,
                label = AgyntTab.PROJECTS.label,
                selected = currentTab == AgyntTab.PROJECTS,
                onClick = { vm.selectTab(AgyntTab.PROJECTS) },
            )
            FloatingNavPillItem(
                icon = Icons.Rounded.AutoAwesome,
                label = AgyntTab.MIND.label,
                selected = currentTab == AgyntTab.MIND,
                onClick = { vm.selectTab(AgyntTab.MIND) },
            )
        }
    }
}

@Composable
private fun ChatConsoleRoute(
    bootstrapState: BootstrapState.Ready,
    activeConversationId: String,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
) {
    val sessionState by vm.sessionState.collectAsState()
    val activeConversationMode by vm.activeConversationMode.collectAsState()
    val activeHostLabel by vm.activeHostLabel.collectAsState()
    val activeWorkspacePath by vm.activeWorkspacePath.collectAsState()
    val activeAttachMode by vm.activeAttachMode.collectAsState()
    val isReconnecting by vm.isReconnecting.collectAsState()
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val pendingActionGuard by vm.pendingActionGuard.collectAsState()
    val remoteDiffText by vm.remoteDiffText.collectAsState()
    val remoteDiffLoading by vm.remoteDiffLoading.collectAsState()
    val remoteDiffError by vm.remoteDiffError.collectAsState()
    val remoteFiles by vm.remoteFiles.collectAsState()
    val remoteFilesLoading by vm.remoteFilesLoading.collectAsState()
    val voiceState by vm.voiceState.collectAsState()
    val voiceRecoveryBanner by vm.voiceRecoveryBanner.collectAsState()
    val pendingScrollToMessageSeq by vm.pendingScrollToMessageSeq.collectAsState()
    val pendingInitialFindQuery by vm.pendingInitialFindQuery.collectAsState()

    val onNewChat = remember(vm) { { vm.startNewConversation() } }
    val onOpenMind = remember(vm) {
        {
            vm.backToHub()
            vm.selectTab(AgyntTab.MIND)
        }
    }
    val onOpenConversation: (String) -> Unit = remember(vm) { { id -> vm.openConversation(id) } }
    val onExportChat: () -> Unit = remember(vm, activeConversationId) {
        { vm.requestExportConversation(activeConversationId) }
    }
    val onAppendFileMention: (String) -> Unit = remember(vm) {
        { filePath ->
            val current = vm.activeDraft.value
            val prefix = if (current.isEmpty() || current.endsWith(" ")) "" else " "
            vm.onDraftChange("$current$prefix@$filePath ")
        }
    }

    ChatConsoleScreenContent(
        bootstrapState = bootstrapState,
        sessionState = sessionState,
        isProjectMode = activeConversationMode == ConversationRecord.MODE_PROJECT_SSH,
        isCloudMode = activeConversationMode == ConversationRecord.MODE_PROJECT_CLOUD,
        projectHostLabel = activeHostLabel,
        projectWorkspacePath = activeWorkspacePath,
        projectAttachMode = activeAttachMode,
        isReconnecting = isReconnecting,
        runtimeAwake = runtimeAwake,
        bootstrapLogs = bootstrapLogs,
        pendingActionGuard = pendingActionGuard,
        remoteDiffText = remoteDiffText,
        remoteDiffLoading = remoteDiffLoading,
        remoteDiffError = remoteDiffError,
        remoteFiles = remoteFiles,
        remoteFilesLoading = remoteFilesLoading,
        voiceState = voiceState,
        voiceRecoveryBanner = voiceRecoveryBanner,
        pendingScrollToMessageSeq = pendingScrollToMessageSeq,
        pendingInitialFindQuery = pendingInitialFindQuery,
        onConsumePendingScrollTarget = vm::consumePendingScrollTarget,
        onExportChat = onExportChat,
        onBack = vm::backToHub,
        onAppendFileMention = onAppendFileMention,
        onNewChat = onNewChat,
        onOpenConversation = onOpenConversation,
        onReconnectRemote = vm::reconnectRemote,
        onToggleAttachMode = vm::toggleAttachMode,
        onFetchRemoteDiff = vm::fetchRemoteDiff,
        onFetchRemoteFiles = vm::fetchRemoteFiles,
        onSelectConfigOption = vm::selectConfigOption,
        onResolvePermission = vm::resolvePermission,
        onResolveQuestion = vm::resolveQuestion,
        onResolveActionGuard = vm::resolveActionGuard,
        onStopVoiceMode = vm::stopVoiceMode,
        onToggleVoiceMicMuted = vm::toggleVoiceMicMuted,
        onToggleVoiceAgentMuted = vm::toggleVoiceAgentMuted,
        onCycleVoiceSpeed = vm::cycleVoiceSpeed,
        onSetVoiceMinimized = vm::setVoiceMinimized,
        onSetShowVoicePicker = vm::setShowVoicePicker,
        onSelectVoice = vm::selectVoice,
        onInterruptVoiceSpeaking = vm::interruptVoiceSpeaking,
        onVoiceRecoveryAction = onVoiceRecoveryAction,
        onDismissVoiceRecoveryBanner = vm::dismissVoiceRecoveryBanner,
        onPruneBackups = vm::pruneOldBackups,
        onSignOut = vm::signOut,
        onOpenMind = onOpenMind,
        composer = { isStreaming, voiceActive ->
            ChatComposerRoute(
                vm = vm,
                isStreaming = isStreaming,
                voiceActive = voiceActive,
                onStartVoiceMode = onStartVoiceMode,
            )
        },
    )
}

@Composable
private fun ChatComposerRoute(
    vm: AgyntViewModel,
    isStreaming: Boolean,
    voiceActive: Boolean,
    onStartVoiceMode: () -> Unit,
) {
    val activeDraft by vm.activeDraft.collectAsState()
    ChatComposerBar(
        draftText = activeDraft,
        isStreaming = isStreaming,
        voiceActive = voiceActive,
        onDraftChange = vm::onDraftChange,
        onSendPrompt = vm::sendPrompt,
        onCancelTurn = vm::cancelTurn,
        onStartVoiceMode = onStartVoiceMode,
        onStopVoiceMode = vm::stopVoiceMode,
    )
}

@Composable
private fun ChatsHubRoute(
    agyVersion: String,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
) {
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val chatModeFilter by vm.chatModeFilter.collectAsState()
    val chatSearchQuery by vm.chatSearchQuery.collectAsState()
    val chatSearchResults by vm.chatSearchResults.collectAsState()
    val unreadInboxCount by vm.unreadInboxCount.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()

    val onNewChat = remember(vm) { { vm.startNewConversation() } }
    val onStartWithPrompt: (String) -> Unit = remember(vm) { { prompt -> vm.startNewConversation(prompt) } }
    val onOpenInbox = remember(vm) { { vm.selectTab(AgyntTab.MIND) } }
    val onOpenConversation: (String) -> Unit = remember(vm) { { id -> vm.openConversation(id) } }
    val onOpenSearchResult: (ConversationSearchHit) -> Unit = remember(vm) {
        { hit ->
            vm.openConversation(
                conversationId = hit.conversation.conversationId,
                targetMessageSeq = hit.matchedMessageSeq,
                initialFindQuery = vm.chatSearchQuery.value,
            )
        }
    }

    ChatsHubScreen(
        agyVersion = agyVersion,
        runtimeAwake = runtimeAwake,
        conversations = conversations,
        modeFilter = chatModeFilter,
        searchQuery = chatSearchQuery,
        searchResults = chatSearchResults,
        unreadInboxCount = unreadInboxCount,
        statusMessage = statusMessage,
        onNewChat = onNewChat,
        onStartVoiceMode = onStartVoiceMode,
        onOpenInbox = onOpenInbox,
        onMarkAllInboxRead = vm::markAllInboxRead,
        onStartWithPrompt = onStartWithPrompt,
        onSelectModeFilter = vm::setChatModeFilter,
        onSearchQueryChange = vm::setChatSearchQuery,
        onOpenConversation = onOpenConversation,
        onOpenSearchResult = onOpenSearchResult,
        onTogglePin = vm::togglePinConversation,
        onRenameConversation = vm::renameConversation,
        onExportConversation = vm::requestExportConversation,
        onDeleteConversation = vm::deleteConversation,
        onClearStatusMessage = vm::clearStatusMessage,
    )
}

@Composable
private fun ProjectsRoute(
    vm: AgyntViewModel,
) {
    val remoteHosts by vm.remoteHosts.collectAsState()
    val pinnedProjects by vm.pinnedProjects.collectAsState()
    val projectConversations by vm.projectConversations.collectAsState()
    val probeInProgress by vm.probeInProgress.collectAsState()
    val lastProbeResult by vm.lastProbeResult.collectAsState()
    val pendingTofuFingerprint by vm.pendingTofuFingerprint.collectAsState()
    val browsingHost by vm.browsingHost.collectAsState()
    val browsingPath by vm.browsingPath.collectAsState()
    val browsingEntries by vm.browsingEntries.collectAsState()
    val browsingLoading by vm.browsingLoading.collectAsState()
    val browsingError by vm.browsingError.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()

    val onStartHostChat: (RemoteHostRecord, String, RemoteAttachMode) -> Unit = remember(vm) {
        { h, p, m -> vm.startHostChat(h, p, m) }
    }
    val onStartCloudChat: (String?) -> Unit = remember(vm) {
        { project -> vm.startCloudProjectChat(project) }
    }

    ProjectsScreen(
        hosts = remoteHosts,
        pinnedProjects = pinnedProjects,
        projectConversations = projectConversations,
        probeInProgress = probeInProgress,
        lastProbeResult = lastProbeResult,
        pendingTofuFingerprint = pendingTofuFingerprint,
        browsingHost = browsingHost,
        browsingPath = browsingPath,
        browsingEntries = browsingEntries,
        browsingLoading = browsingLoading,
        browsingError = browsingError,
        statusMessage = statusMessage,
        onGenerateEd25519Key = vm::generateEd25519Keypair,
        onVerifyAndSaveHost = vm::verifyAndSaveHost,
        onConfirmTofuAndSave = vm::confirmTofuAndSave,
        onDismissTofu = vm::dismissTofu,
        onClearProbeState = vm::clearProbeState,
        onReverifyHost = vm::reverifyHost,
        onDeleteHost = vm::deleteHost,
        onStartHostChat = onStartHostChat,
        onStartCloudChat = onStartCloudChat,
        onPinCloudProject = vm::pinCloudProject,
        onOpenPinnedProject = vm::openPinnedProject,
        onDeletePinnedProject = vm::deletePinnedProject,
        onOpenConversation = remember(vm) { { id: String -> vm.openConversation(id) } },
        onOpenFolderBrowser = vm::openFolderBrowser,
        onNavigateFolder = vm::navigateFolder,
        onCloseFolderBrowser = vm::closeFolderBrowser,
        onPinAndOpenFolder = vm::pinAndOpenFolder,
        onClearStatusMessage = vm::clearStatusMessage,
    )
}

@Composable
private fun MindRoute(
    bootstrapState: BootstrapState.Ready,
    vm: AgyntViewModel,
) {
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val memoryFiles by vm.memoryFiles.collectAsState()
    val memorySearchResults by vm.memorySearchResults.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val stderrTailFlow = remember(vm) { vm.sessionState.map { it.stderrTail }.distinctUntilChanged() }
    val stderrTail by stderrTailFlow.collectAsState(initial = vm.sessionState.value.stderrTail)
    val themePreset by vm.themePreset.collectAsState()
    val keepaliveEnabled by vm.keepaliveEnabled.collectAsState()
    val idleTimeoutMinutes by vm.idleTimeoutMinutes.collectAsState()
    val enabledToolGroups by vm.enabledToolGroups.collectAsState()
    val permissionRules by vm.permissionRules.collectAsState()
    val routines by vm.routines.collectAsState()
    val runningRoutineIds by vm.runningRoutineIds.collectAsState()
    val inboxItems by vm.inboxItems.collectAsState()
    val unreadInboxCount by vm.unreadInboxCount.collectAsState()
    val quotaSnapshot by vm.quotaSnapshot.collectAsState()
    val quotaRefreshing by vm.quotaRefreshing.collectAsState()
    val ntfyEnabled by vm.ntfyEnabled.collectAsState()
    val ntfyServerUrl by vm.ntfyServerUrl.collectAsState()
    val ntfyTopic by vm.ntfyTopic.collectAsState()
    val ntfyConnected by vm.ntfyConnected.collectAsState()
    val hasNtfyToken by vm.hasNtfyToken.collectAsState()
    val upEndpoint by vm.upEndpoint.collectAsState()
    val upRegistrationError by vm.upRegistrationError.collectAsState()
    val detectedPushDistributor by vm.detectedPushDistributor.collectAsState()

    MindScreen(
        bootstrapState = bootstrapState,
        runtimeAwake = runtimeAwake,
        memoryFiles = memoryFiles,
        memorySearchResults = memorySearchResults,
        statusMessage = statusMessage,
        bootstrapLogs = bootstrapLogs,
        stderrTail = stderrTail,
        themePreset = themePreset,
        keepaliveEnabled = keepaliveEnabled,
        idleTimeoutMinutes = idleTimeoutMinutes,
        mcpPort = vm.mcpPort,
        enabledToolGroups = enabledToolGroups,
        permissionRules = permissionRules,
        routines = routines,
        runningRoutineIds = runningRoutineIds,
        inboxItems = inboxItems,
        unreadInboxCount = unreadInboxCount,
        quotaSnapshot = quotaSnapshot,
        quotaRefreshing = quotaRefreshing,
        ntfyEnabled = ntfyEnabled,
        ntfyServerUrl = ntfyServerUrl,
        ntfyTopic = ntfyTopic,
        ntfyConnected = ntfyConnected,
        hasNtfyToken = hasNtfyToken,
        upEndpoint = upEndpoint,
        upRegistrationError = upRegistrationError,
        detectedPushDistributor = detectedPushDistributor,
        onSearchMemory = vm::searchMemory,
        onReadMemoryFile = vm::readMemoryFile,
        onSaveMemoryFile = vm::saveMemoryFile,
        onCreateNote = vm::createNote,
        onDeleteMemoryFile = vm::deleteMemoryFile,
        onExportMemoryZip = vm::exportMemoryZip,
        onImportMemoryZip = vm::importMemoryZip,
        onSelectTheme = vm::setThemePreset,
        onToggleKeepalive = vm::setKeepaliveEnabled,
        onSelectIdleTimeout = vm::setIdleTimeoutMinutes,
        onToggleToolGroup = vm::setToolGroupEnabled,
        onRevokePermissionRule = vm::revokePermissionRule,
        onSaveRoutine = vm::saveRoutine,
        onToggleRoutineEnabled = vm::toggleRoutineEnabled,
        onDeleteRoutine = vm::deleteRoutine,
        onRunRoutineNow = vm::runRoutineNow,
        onOpenInboxItem = vm::openInboxItem,
        onMarkInboxRead = vm::markInboxRead,
        onMarkAllInboxRead = vm::markAllInboxRead,
        onDeleteInboxItem = vm::deleteInboxItem,
        onSaveNtfyConfig = vm::saveNtfyConfig,
        onSendTestNtfyAlert = vm::sendTestNtfyAlert,
        onRefreshPushDistributor = vm::refreshPushDistributor,
        onAutoConfigureNtfy = vm::autoConfigureWithNtfy,
        onDisconnectUnifiedPush = vm::disconnectUnifiedPush,
        onRefreshQuota = vm::refreshQuotaUsage,
        onSleepRuntimeNow = vm::sleepRuntimeNow,
        onUpdateAgy = vm::updateAgyCli,
        onPruneBackups = vm::pruneOldBackups,
        onCompactConversations = vm::compactConversations,
        onSignOut = vm::signOut,
        onClearStatusMessage = vm::clearStatusMessage,
    )
}

@Composable
fun AgyntShellScreen(
    bootstrapState: BootstrapState.Ready,
    currentTab: AgyntTab,
    activeConversationId: String?,
    activeConversationMode: String,
    activeHostLabel: String?,
    activeWorkspacePath: String?,
    activeAttachMode: RemoteAttachMode,
    conversations: List<ConversationRecord>,
    chatModeFilter: ChatModeFilter,
    chatSearchQuery: String,
    chatSearchResults: List<ConversationSearchHit>,
    pendingScrollToMessageSeq: Int?,
    pendingInitialFindQuery: String?,
    projectConversations: List<ConversationRecord>,
    remoteHosts: List<RemoteHostRecord>,
    pinnedProjects: List<PinnedProjectRecord>,
    activeDraft: String,
    sessionState: SessionUiState,
    runtimeAwake: Boolean,
    isReconnecting: Boolean,
    memoryFiles: List<MemoryFileEntry>,
    memorySearchResults: List<MemorySearchHit>,
    statusMessage: String?,
    bootstrapLogs: List<String>,
    themePreset: AgyntThemePreset,
    keepaliveEnabled: Boolean,
    idleTimeoutMinutes: Int,
    mcpPort: Int,
    enabledToolGroups: Set<PhoneToolGroup>,
    permissionRules: List<PermissionRuleRecord>,
    pendingActionGuard: PendingActionGuard?,
    probeInProgress: Boolean,
    lastProbeResult: SshProbeResult?,
    pendingTofuFingerprint: Pair<String, String>?,
    browsingHost: RemoteHostRecord?,
    browsingPath: String,
    browsingEntries: List<RemoteDirEntry>,
    browsingLoading: Boolean,
    browsingError: String?,
    remoteDiffText: String,
    remoteDiffLoading: Boolean,
    remoteDiffError: String?,
    remoteFiles: List<String>,
    remoteFilesLoading: Boolean,
    voiceState: VoiceModeUiState,
    voiceRecoveryBanner: VoiceRecoveryBannerState?,
    routines: List<RoutineRecord>,
    runningRoutineIds: Set<String>,
    inboxItems: List<InboxItemRecord>,
    unreadInboxCount: Int,
    quotaSnapshot: AgyQuotaSnapshot?,
    quotaRefreshing: Boolean,
    ntfyEnabled: Boolean,
    ntfyServerUrl: String,
    ntfyTopic: String,
    ntfyConnected: Boolean,
    hasNtfyToken: Boolean,
    upEndpoint: String?,
    upRegistrationError: String?,
    detectedPushDistributor: UnifiedPushDistributor?,
    onSelectTab: (AgyntTab) -> Unit,
    onNewChat: () -> Unit,
    onStartWithPrompt: (String) -> Unit,
    onSelectChatModeFilter: (ChatModeFilter) -> Unit,
    onChatSearchQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenSearchResult: (ConversationSearchHit) -> Unit,
    onConsumePendingScrollTarget: () -> Unit,
    onRequestExportConversation: (String) -> Unit,
    onBackToHub: () -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onDraftChange: (String) -> Unit,
    onSendPrompt: (String) -> Unit,
    onCancelTurn: () -> Unit,
    onReconnectRemote: () -> Unit,
    onToggleAttachMode: () -> Unit,
    onFetchRemoteDiff: () -> Unit,
    onFetchRemoteFiles: (String) -> Unit,
    onSelectConfigOption: (String, String) -> Unit,
    onResolvePermission: (String, PermissionDecision, String?) -> Unit,
    onResolveQuestion: (String, String, Map<String, JsonElement>) -> Unit,
    onResolveActionGuard: (String, ActionGuardDecision) -> Unit,
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSaveHost: (HostDraftRequest) -> Unit,
    onConfirmTofuAndSave: (HostDraftRequest, String) -> Unit,
    onDismissTofu: () -> Unit,
    onClearProbeState: () -> Unit,
    onReverifyHost: (RemoteHostRecord) -> Unit,
    onDeleteHost: (RemoteHostRecord) -> Unit,
    onStartHostChat: (RemoteHostRecord, String, RemoteAttachMode) -> Unit,
    onStartCloudChat: (String?) -> Unit,
    onPinCloudProject: (String, String) -> Unit,
    onOpenPinnedProject: (PinnedProjectRecord) -> Unit,
    onStartVoiceMode: () -> Unit,
    onStopVoiceMode: () -> Unit,
    onToggleVoiceMicMuted: () -> Unit,
    onToggleVoiceAgentMuted: () -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSetVoiceMinimized: (Boolean) -> Unit,
    onSetShowVoicePicker: (Boolean) -> Unit,
    onSelectVoice: (String) -> Unit,
    onInterruptVoiceSpeaking: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
    onDismissVoiceRecoveryBanner: () -> Unit,
    onSaveRoutine: (String, String, String, Boolean, Boolean) -> Unit,
    onToggleRoutineEnabled: (String, Boolean) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    onRunRoutineNow: (String) -> Unit,
    onOpenInboxItem: (InboxItemRecord) -> Unit,
    onMarkInboxRead: (String) -> Unit,
    onMarkAllInboxRead: () -> Unit,
    onDeleteInboxItem: (String) -> Unit,
    onSaveNtfyConfig: (Boolean, String, String, String?) -> Unit,
    onSendTestNtfyAlert: () -> Unit,
    onRefreshPushDistributor: () -> Unit,
    onAutoConfigureNtfy: () -> Unit,
    onDisconnectUnifiedPush: () -> Unit,
    onRefreshQuota: () -> Unit,
    onDeletePinnedProject: (String) -> Unit,
    onOpenFolderBrowser: (RemoteHostRecord, String) -> Unit,
    onNavigateFolder: (String) -> Unit,
    onCloseFolderBrowser: () -> Unit,
    onPinAndOpenFolder: (RemoteHostRecord, String, String) -> Unit,
    onSearchMemory: (String) -> Unit,
    onReadMemoryFile: suspend (String) -> String,
    onSaveMemoryFile: (String, String) -> Unit,
    onCreateNote: (String, String) -> Unit,
    onDeleteMemoryFile: (String) -> Unit,
    onExportMemoryZip: (Uri) -> Unit,
    onImportMemoryZip: (Uri) -> Unit,
    onSelectTheme: (AgyntThemePreset) -> Unit,
    onToggleKeepalive: (Boolean) -> Unit,
    onSelectIdleTimeout: (Int) -> Unit,
    onToggleToolGroup: (PhoneToolGroup, Boolean) -> Unit,
    onRevokePermissionRule: (String) -> Unit,
    onSleepRuntimeNow: () -> Unit,
    onUpdateAgy: () -> Unit,
    onPruneBackups: () -> Unit,
    onCompactConversations: () -> Unit,
    onSignOut: () -> Unit,
    onClearStatusMessage: () -> Unit,
) {
    val colors = AgyntTheme.colors

    if (activeConversationId != null) {
        ChatConsoleScreen(
            bootstrapState = bootstrapState,
            sessionState = sessionState,
            isProjectMode = activeConversationMode == ConversationRecord.MODE_PROJECT_SSH,
            isCloudMode = activeConversationMode == ConversationRecord.MODE_PROJECT_CLOUD,
            projectHostLabel = activeHostLabel,
            projectWorkspacePath = activeWorkspacePath,
            projectAttachMode = activeAttachMode,
            isReconnecting = isReconnecting,
            runtimeAwake = runtimeAwake,
            draftText = activeDraft,
            bootstrapLogs = bootstrapLogs,
            pendingActionGuard = pendingActionGuard,
            remoteDiffText = remoteDiffText,
            remoteDiffLoading = remoteDiffLoading,
            remoteDiffError = remoteDiffError,
            remoteFiles = remoteFiles,
            remoteFilesLoading = remoteFilesLoading,
            voiceState = voiceState,
            voiceRecoveryBanner = voiceRecoveryBanner,
            pendingScrollToMessageSeq = pendingScrollToMessageSeq,
            pendingInitialFindQuery = pendingInitialFindQuery,
            onConsumePendingScrollTarget = onConsumePendingScrollTarget,
            onExportChat = { onRequestExportConversation(activeConversationId) },
            onBack = onBackToHub,
            onDraftChange = onDraftChange,
            onSendPrompt = onSendPrompt,
            onCancelTurn = onCancelTurn,
            onNewChat = onNewChat,
            onOpenConversation = onOpenConversation,
            onReconnectRemote = onReconnectRemote,
            onToggleAttachMode = onToggleAttachMode,
            onFetchRemoteDiff = onFetchRemoteDiff,
            onFetchRemoteFiles = onFetchRemoteFiles,
            onSelectConfigOption = onSelectConfigOption,
            onResolvePermission = onResolvePermission,
            onResolveQuestion = onResolveQuestion,
            onResolveActionGuard = onResolveActionGuard,
            onStartVoiceMode = onStartVoiceMode,
            onStopVoiceMode = onStopVoiceMode,
            onToggleVoiceMicMuted = onToggleVoiceMicMuted,
            onToggleVoiceAgentMuted = onToggleVoiceAgentMuted,
            onCycleVoiceSpeed = onCycleVoiceSpeed,
            onSetVoiceMinimized = onSetVoiceMinimized,
            onSetShowVoicePicker = onSetShowVoicePicker,
            onSelectVoice = onSelectVoice,
            onInterruptVoiceSpeaking = onInterruptVoiceSpeaking,
            onVoiceRecoveryAction = onVoiceRecoveryAction,
            onDismissVoiceRecoveryBanner = onDismissVoiceRecoveryBanner,
            onPruneBackups = onPruneBackups,
            onSignOut = onSignOut,
            onOpenMind = {
                onBackToHub()
                onSelectTab(AgyntTab.MIND)
            },
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid),
    ) {
        when (currentTab) {
            AgyntTab.CHAT -> ChatsHubScreen(
                agyVersion = bootstrapState.agyVersion,
                runtimeAwake = runtimeAwake,
                conversations = conversations,
                modeFilter = chatModeFilter,
                searchQuery = chatSearchQuery,
                searchResults = chatSearchResults,
                unreadInboxCount = unreadInboxCount,
                statusMessage = statusMessage,
                onNewChat = onNewChat,
                onStartVoiceMode = onStartVoiceMode,
                onOpenInbox = { onSelectTab(AgyntTab.MIND) },
                onMarkAllInboxRead = onMarkAllInboxRead,
                onStartWithPrompt = onStartWithPrompt,
                onSelectModeFilter = onSelectChatModeFilter,
                onSearchQueryChange = onChatSearchQueryChange,
                onOpenConversation = onOpenConversation,
                onOpenSearchResult = onOpenSearchResult,
                onTogglePin = onTogglePin,
                onRenameConversation = onRenameConversation,
                onExportConversation = onRequestExportConversation,
                onDeleteConversation = onDeleteConversation,
                onClearStatusMessage = onClearStatusMessage,
            )
            AgyntTab.PROJECTS -> ProjectsScreen(
                hosts = remoteHosts,
                pinnedProjects = pinnedProjects,
                projectConversations = projectConversations,
                probeInProgress = probeInProgress,
                lastProbeResult = lastProbeResult,
                pendingTofuFingerprint = pendingTofuFingerprint,
                browsingHost = browsingHost,
                browsingPath = browsingPath,
                browsingEntries = browsingEntries,
                browsingLoading = browsingLoading,
                browsingError = browsingError,
                statusMessage = statusMessage,
                onGenerateEd25519Key = onGenerateEd25519Key,
                onVerifyAndSaveHost = onVerifyAndSaveHost,
                onConfirmTofuAndSave = onConfirmTofuAndSave,
                onDismissTofu = onDismissTofu,
                onClearProbeState = onClearProbeState,
                onReverifyHost = onReverifyHost,
                onDeleteHost = onDeleteHost,
                onStartHostChat = onStartHostChat,
                onStartCloudChat = onStartCloudChat,
                onPinCloudProject = onPinCloudProject,
                onOpenPinnedProject = onOpenPinnedProject,
                onDeletePinnedProject = onDeletePinnedProject,
                onOpenConversation = onOpenConversation,
                onOpenFolderBrowser = onOpenFolderBrowser,
                onNavigateFolder = onNavigateFolder,
                onCloseFolderBrowser = onCloseFolderBrowser,
                onPinAndOpenFolder = onPinAndOpenFolder,
                onClearStatusMessage = onClearStatusMessage,
            )
            AgyntTab.MIND -> MindScreen(
                bootstrapState = bootstrapState,
                runtimeAwake = runtimeAwake,
                memoryFiles = memoryFiles,
                memorySearchResults = memorySearchResults,
                statusMessage = statusMessage,
                bootstrapLogs = bootstrapLogs,
                stderrTail = sessionState.stderrTail,
                themePreset = themePreset,
                keepaliveEnabled = keepaliveEnabled,
                idleTimeoutMinutes = idleTimeoutMinutes,
                mcpPort = mcpPort,
                enabledToolGroups = enabledToolGroups,
                permissionRules = permissionRules,
                routines = routines,
                runningRoutineIds = runningRoutineIds,
                inboxItems = inboxItems,
                unreadInboxCount = unreadInboxCount,
                quotaSnapshot = quotaSnapshot,
                quotaRefreshing = quotaRefreshing,
                ntfyEnabled = ntfyEnabled,
                ntfyServerUrl = ntfyServerUrl,
                ntfyTopic = ntfyTopic,
                ntfyConnected = ntfyConnected,
                hasNtfyToken = hasNtfyToken,
                upEndpoint = upEndpoint,
                upRegistrationError = upRegistrationError,
                detectedPushDistributor = detectedPushDistributor,
                onSearchMemory = onSearchMemory,
                onReadMemoryFile = onReadMemoryFile,
                onSaveMemoryFile = onSaveMemoryFile,
                onCreateNote = onCreateNote,
                onDeleteMemoryFile = onDeleteMemoryFile,
                onExportMemoryZip = onExportMemoryZip,
                onImportMemoryZip = onImportMemoryZip,
                onSelectTheme = onSelectTheme,
                onToggleKeepalive = onToggleKeepalive,
                onSelectIdleTimeout = onSelectIdleTimeout,
                onToggleToolGroup = onToggleToolGroup,
                onRevokePermissionRule = onRevokePermissionRule,
                onSaveRoutine = onSaveRoutine,
                onToggleRoutineEnabled = onToggleRoutineEnabled,
                onDeleteRoutine = onDeleteRoutine,
                onRunRoutineNow = onRunRoutineNow,
                onOpenInboxItem = onOpenInboxItem,
                onMarkInboxRead = onMarkInboxRead,
                onMarkAllInboxRead = onMarkAllInboxRead,
                onDeleteInboxItem = onDeleteInboxItem,
                onSaveNtfyConfig = onSaveNtfyConfig,
                onSendTestNtfyAlert = onSendTestNtfyAlert,
                onRefreshPushDistributor = onRefreshPushDistributor,
                onAutoConfigureNtfy = onAutoConfigureNtfy,
                onDisconnectUnifiedPush = onDisconnectUnifiedPush,
                onRefreshQuota = onRefreshQuota,
                onSleepRuntimeNow = onSleepRuntimeNow,
                onUpdateAgy = onUpdateAgy,
                onPruneBackups = onPruneBackups,
                onCompactConversations = onCompactConversations,
                onSignOut = onSignOut,
                onClearStatusMessage = onClearStatusMessage,
            )
        }

        // Detached 3-tab floating pill bottom navigation bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
                .clip(AgyntShapes.dock)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.dock)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingNavPillItem(
                icon = Icons.Rounded.ChatBubbleOutline,
                label = AgyntTab.CHAT.label,
                selected = currentTab == AgyntTab.CHAT,
                onClick = { onSelectTab(AgyntTab.CHAT) },
            )
            FloatingNavPillItem(
                icon = Icons.Rounded.Terminal,
                label = AgyntTab.PROJECTS.label,
                selected = currentTab == AgyntTab.PROJECTS,
                onClick = { onSelectTab(AgyntTab.PROJECTS) },
            )
            FloatingNavPillItem(
                icon = Icons.Rounded.AutoAwesome,
                label = AgyntTab.MIND.label,
                selected = currentTab == AgyntTab.MIND,
                onClick = { onSelectTab(AgyntTab.MIND) },
            )
        }
    }
}

@Composable
private fun FloatingNavPillItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(if (selected) colors.signalSkyDim else colors.stratumBase)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) colors.signalSky else colors.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.signalSky else colors.inkSecondary,
        )
    }
}
