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
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset

enum class AgyntTab(val label: String) {
    CHAT("Chat"),
    MIND("Mind"),
}

@Composable
fun AgyntShellScreen(
    bootstrapState: BootstrapState.Ready,
    currentTab: AgyntTab,
    activeConversationId: String?,
    conversations: List<ConversationRecord>,
    activeDraft: String,
    sessionState: SessionUiState,
    runtimeAwake: Boolean,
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
    onSelectConfigOption: (String, String) -> Unit,
    onResolvePermission: (String, PermissionDecision, String?) -> Unit,
    onResolveQuestion: (String, String, Map<String, JsonElement>) -> Unit,
    onResolveActionGuard: (String, ActionGuardDecision) -> Unit,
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
            runtimeAwake = runtimeAwake,
            draftText = activeDraft,
            bootstrapLogs = bootstrapLogs,
            pendingActionGuard = pendingActionGuard,
            onBack = onBackToHub,
            onDraftChange = onDraftChange,
            onSendPrompt = onSendPrompt,
            onCancelTurn = onCancelTurn,
            onNewChat = onNewChat,
            onSelectConfigOption = onSelectConfigOption,
            onResolvePermission = onResolvePermission,
            onResolveQuestion = onResolveQuestion,
            onResolveActionGuard = onResolveActionGuard,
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
                onNewChat = onNewChat,
                onStartWithPrompt = onStartWithPrompt,
                onOpenConversation = onOpenConversation,
                onTogglePin = onTogglePin,
                onRenameConversation = onRenameConversation,
                onDeleteConversation = onDeleteConversation,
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
                onSleepRuntimeNow = onSleepRuntimeNow,
                onUpdateAgy = onUpdateAgy,
                onPruneBackups = onPruneBackups,
                onCompactConversations = onCompactConversations,
                onSignOut = onSignOut,
                onClearStatusMessage = onClearStatusMessage,
            )
        }

        // Detached floating pill bottom navigation bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
                .clip(AgyntShapes.dock)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.dock)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingNavPillItem(
                icon = Icons.Rounded.ChatBubbleOutline,
                label = AgyntTab.CHAT.label,
                selected = currentTab == AgyntTab.CHAT,
                onClick = { onSelectTab(AgyntTab.CHAT) },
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
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) colors.signalSky else colors.inkSecondary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.signalSky else colors.inkSecondary,
        )
    }
}
