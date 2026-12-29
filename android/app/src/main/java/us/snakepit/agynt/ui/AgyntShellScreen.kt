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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.security.StoredMcpSecret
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
fun AgyntShellScreen(
    bootstrapState: BootstrapState.Ready,
    currentTab: AgyntTab,
    activeConversationId: String?,
    activeConversationMode: String,
    activeHostLabel: String?,
    activeWorkspacePath: String?,
    activeAttachMode: RemoteAttachMode,
    conversations: List<ConversationRecord>,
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
    mcpServers: List<McpServerRecord>,
    mcpConfigDirty: Boolean,
    mcpTestInProgress: Boolean,
    mcpTestResult: McpTestResult?,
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
    onOpenConversation: (String) -> Unit,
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
    onReadMemoryFile: (String) -> String,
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
    onLoadMcpServerSecret: (String) -> StoredMcpSecret,
    onSaveMcpServer: (McpServerDraft) -> Unit,
    onToggleMcpServerEnabled: (String, Boolean) -> Unit,
    onDeleteMcpServer: (String) -> Unit,
    onTestMcpServerConnection: (McpServerDraft) -> Unit,
    onClearMcpTestResult: () -> Unit,
    onImportMcpServers: (List<ParsedMcpServer>) -> Unit,
    onReloadRuntimeForMcp: () -> Unit,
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
                unreadInboxCount = unreadInboxCount,
                onNewChat = onNewChat,
                onStartVoiceMode = onStartVoiceMode,
                onOpenInbox = { onSelectTab(AgyntTab.MIND) },
                onMarkAllInboxRead = onMarkAllInboxRead,
                onStartWithPrompt = onStartWithPrompt,
                onOpenConversation = onOpenConversation,
                onTogglePin = onTogglePin,
                onRenameConversation = onRenameConversation,
                onDeleteConversation = onDeleteConversation,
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
                mcpServers = mcpServers,
                mcpConfigDirty = mcpConfigDirty,
                mcpTestInProgress = mcpTestInProgress,
                mcpTestResult = mcpTestResult,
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
                onLoadMcpServerSecret = onLoadMcpServerSecret,
                onSaveMcpServer = onSaveMcpServer,
                onToggleMcpServerEnabled = onToggleMcpServerEnabled,
                onDeleteMcpServer = onDeleteMcpServer,
                onTestMcpServerConnection = onTestMcpServerConnection,
                onClearMcpTestResult = onClearMcpTestResult,
                onImportMcpServers = onImportMcpServers,
                onReloadRuntimeForMcp = onReloadRuntimeForMcp,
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
