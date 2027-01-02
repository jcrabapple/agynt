package us.snakepit.agynt.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.ForkRight
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.R
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.acp.ChatRecoveryAction
import us.snakepit.agynt.acp.ChatRecoveryState
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.MemoryBriefFileSummary
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.acp.ConfigOption
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.PendingQuestion
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaModelWarning
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.PreFlightQuotaGuardState
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import java.io.File
import java.util.Locale

sealed interface ChatDisplayEntry {
    val key: String

    data class Single(val item: TimelineItem) : ChatDisplayEntry {
        override val key: String = item.id
    }

    data class ToolGroup(
        override val key: String,
        val tools: List<TimelineItem.ToolCallBlock>,
    ) : ChatDisplayEntry

    data class OrchestrationBatchGroup(
        override val key: String,
        val batchId: String,
        val cards: List<TimelineItem.HandoffCard>,
    ) : ChatDisplayEntry
}

private fun isCompletedReadTool(item: TimelineItem): Boolean =
    item is TimelineItem.ToolCallBlock &&
        item.status == "completed" &&
        (item.kind.equals("read", ignoreCase = true) || item.title.startsWith("File "))

fun groupChatTimeline(items: List<TimelineItem>): List<ChatDisplayEntry> {
    val batchCardsById = linkedMapOf<String, MutableList<TimelineItem.HandoffCard>>()
    for (item in items) {
        if (item is TimelineItem.HandoffCard && !item.batchId.isNullOrBlank()) {
            batchCardsById.getOrPut(item.batchId) { mutableListOf() }.add(item)
        }
    }
    val emittedBatchIds = mutableSetOf<String>()

    val out = mutableListOf<ChatDisplayEntry>()
    var i = 0
    while (i < items.size) {
        val item = items[i]
        if (item is TimelineItem.HandoffCard && !item.batchId.isNullOrBlank()) {
            val bId = item.batchId
            if (emittedBatchIds.add(bId)) {
                val groupedCards = batchCardsById[bId].orEmpty()
                out.add(
                    ChatDisplayEntry.OrchestrationBatchGroup(
                        key = "batch_$bId",
                        batchId = bId,
                        cards = groupedCards,
                    ),
                )
            }
            i++
        } else if (isCompletedReadTool(item)) {
            val run = mutableListOf<TimelineItem.ToolCallBlock>()
            while (i < items.size && isCompletedReadTool(items[i])) {
                run.add(items[i] as TimelineItem.ToolCallBlock)
                i++
            }
            if (run.size >= 2) {
                out.add(ChatDisplayEntry.ToolGroup(key = "grp_${run.first().id}", tools = run))
            } else {
                out.add(ChatDisplayEntry.Single(run.first()))
            }
        } else {
            out.add(ChatDisplayEntry.Single(item))
            i++
        }
    }
    return out
}

fun filterSlashCommands(
    draftText: String,
    availableCommands: List<AvailableCommand>,
): List<AvailableCommand> {
    if (!draftText.startsWith("/") || draftText.contains('\n') || draftText.contains(' ')) {
        return emptyList()
    }
    val query = draftText.removePrefix("/").trim().lowercase(Locale.US)
    if (query.isEmpty()) return availableCommands
    val prefixMatches = availableCommands.filter {
        it.name.removePrefix("/").lowercase(Locale.US).startsWith(query)
    }
    val otherMatches = availableCommands.filter { cmd ->
        cmd !in prefixMatches && (
            cmd.name.lowercase(Locale.US).contains(query) ||
                cmd.description.lowercase(Locale.US).contains(query)
            )
    }
    return prefixMatches + otherMatches
}

fun applySlashCommand(command: AvailableCommand): String =
    "/${command.name.removePrefix("/")} "

internal fun isLazyListPinnedToBottom(
    totalItemsCount: Int,
    lastVisibleIndex: Int?,
    lastVisibleItemEndOffset: Int?,
    viewportEndOffset: Int,
    thresholdPx: Int = 120,
): Boolean {
    if (totalItemsCount <= 0 || lastVisibleIndex == null || lastVisibleItemEndOffset == null) {
        return true
    }
    if (lastVisibleIndex < totalItemsCount - 1) {
        return false
    }
    return lastVisibleItemEndOffset <= viewportEndOffset + thresholdPx
}

internal enum class ChatDockPanel {
    ACTION_GUARD,
    PERMISSION_GATE,
    QUESTION_GATE,
    CHAT_RECOVERY,
    ERROR_STATUS,
    VOICE_RECOVERY,
    VOICE_CALL_PANEL,
    EDIT_BANNER,
    QUOTE_BAR,
    HANDOFF_FOLLOW_UP_BAR,
    QUEUED_PROMPTS_BAR,
    INFO_STATUS,
    SUGGESTED_MEMORY,
    PROJECT_MEMORY_BAR,
}

internal data class ChatDockLayoutPlan(
    val dockMaxHeightDp: Float,
    val visiblePanels: List<ChatDockPanel>,
    val suppressedPanels: Set<ChatDockPanel>,
)

internal fun computeChatDockMaxHeightDp(availableBodyHeightDp: Float): Float {
    if (availableBodyHeightDp <= 0f) return 0f
    val maxByRatio = availableBodyHeightDp * 0.58f
    val minTranscriptReserve = (availableBodyHeightDp * 0.38f).coerceIn(72f, 160f)
    val maxAfterTranscript = (availableBodyHeightDp - minTranscriptReserve).coerceAtLeast(0f)
    return minOf(maxByRatio, maxAfterTranscript, 420f).coerceAtLeast(minOf(availableBodyHeightDp, 72f))
}

internal fun computeChatDockLayoutPlan(
    availableBodyHeightDp: Float,
    hasActionGuard: Boolean,
    hasPermissionGate: Boolean,
    hasQuestionGate: Boolean,
    hasChatRecovery: Boolean,
    hasErrorStatus: Boolean,
    hasInfoStatus: Boolean,
    hasVoiceRecovery: Boolean,
    hasVoiceCallActive: Boolean,
    hasEditBanner: Boolean,
    hasQuoteBar: Boolean,
    hasSuggestedMemory: Boolean,
    hasProjectMemoryBar: Boolean,
    hasQueuedPromptsBar: Boolean = false,
    hasHandoffFollowUpBar: Boolean = false,
): ChatDockLayoutPlan {
    val dockMaxHeightDp = computeChatDockMaxHeightDp(availableBodyHeightDp)
    val hasBlockingGate = hasActionGuard || hasPermissionGate || hasQuestionGate
    val isCompactHeight = availableBodyHeightDp in 1f..439.9f

    val visible = mutableListOf<ChatDockPanel>()
    val suppressed = linkedSetOf<ChatDockPanel>()

    // Tier 1: Active blocking approval/question card (strictly one at a time, prioritized)
    when {
        hasActionGuard -> {
            visible += ChatDockPanel.ACTION_GUARD
            if (hasPermissionGate) suppressed += ChatDockPanel.PERMISSION_GATE
            if (hasQuestionGate) suppressed += ChatDockPanel.QUESTION_GATE
        }
        hasPermissionGate -> {
            visible += ChatDockPanel.PERMISSION_GATE
            if (hasQuestionGate) suppressed += ChatDockPanel.QUESTION_GATE
        }
        hasQuestionGate -> {
            visible += ChatDockPanel.QUESTION_GATE
        }
    }

    // Tier 2: Actionable errors & recovery
    if (hasChatRecovery) visible += ChatDockPanel.CHAT_RECOVERY
    if (hasErrorStatus) visible += ChatDockPanel.ERROR_STATUS
    if (hasVoiceRecovery && !hasVoiceCallActive) {
        if (hasBlockingGate && isCompactHeight) {
            suppressed += ChatDockPanel.VOICE_RECOVERY
        } else {
            visible += ChatDockPanel.VOICE_RECOVERY
        }
    }

    // Tier 3: Active voice call & compose context
    if (hasVoiceCallActive) visible += ChatDockPanel.VOICE_CALL_PANEL
    if (hasEditBanner) visible += ChatDockPanel.EDIT_BANNER
    if (hasQuoteBar) {
        if (hasBlockingGate && isCompactHeight) {
            suppressed += ChatDockPanel.QUOTE_BAR
        } else {
            visible += ChatDockPanel.QUOTE_BAR
        }
    }
    if (hasHandoffFollowUpBar) {
        if (hasBlockingGate && isCompactHeight) {
            suppressed += ChatDockPanel.HANDOFF_FOLLOW_UP_BAR
        } else {
            visible += ChatDockPanel.HANDOFF_FOLLOW_UP_BAR
        }
    }
    if (hasQueuedPromptsBar) {
        if (hasBlockingGate && isCompactHeight) {
            suppressed += ChatDockPanel.QUEUED_PROMPTS_BAR
        } else {
            visible += ChatDockPanel.QUEUED_PROMPTS_BAR
        }
    }
    if (hasInfoStatus) {
        if (hasBlockingGate || hasChatRecovery) {
            suppressed += ChatDockPanel.INFO_STATUS
        } else {
            visible += ChatDockPanel.INFO_STATUS
        }
    }

    // Tier 4: Deferrable secondary banners
    if (hasSuggestedMemory) {
        if (hasBlockingGate || hasChatRecovery) {
            suppressed += ChatDockPanel.SUGGESTED_MEMORY
        } else {
            visible += ChatDockPanel.SUGGESTED_MEMORY
        }
    }
    if (hasProjectMemoryBar) {
        if (hasBlockingGate || hasChatRecovery) {
            suppressed += ChatDockPanel.PROJECT_MEMORY_BAR
        } else {
            visible += ChatDockPanel.PROJECT_MEMORY_BAR
        }
    }

    return ChatDockLayoutPlan(
        dockMaxHeightDp = dockMaxHeightDp,
        visiblePanels = visible,
        suppressedPanels = suppressed,
    )
}

internal enum class ComposerLayoutMode {
    SINGLE_ROW,
    TWO_ROW,
}

internal const val COMPOSER_SINGLE_ROW_MIN_WIDTH_DP = 352f

internal fun resolveComposerLayoutMode(availableWidthDp: Float): ComposerLayoutMode =
    if (availableWidthDp < COMPOSER_SINGLE_ROW_MIN_WIDTH_DP) {
        ComposerLayoutMode.TWO_ROW
    } else {
        ComposerLayoutMode.SINGLE_ROW
    }

internal fun computeComposerInputWidthDp(
    availableWidthDp: Float,
    layoutMode: ComposerLayoutMode,
    actionButtonCount: Int,
): Float {
    val capsuleInnerWidth = (availableWidthDp - 12f).coerceAtLeast(0f)
    return when (layoutMode) {
        ComposerLayoutMode.TWO_ROW -> (capsuleInnerWidth - 16f).coerceAtLeast(0f)
        ComposerLayoutMode.SINGLE_ROW -> {
            val buttonsAndGaps = actionButtonCount * 48f + (actionButtonCount.coerceAtLeast(1)) * 2f + 12f
            (capsuleInnerWidth - buttonsAndGaps).coerceAtLeast(0f)
        }
    }
}

internal fun isNearTimelineBottom(
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemBottomOffset: Int?,
    viewportEndOffset: Int,
    canScrollForward: Boolean,
    thresholdPx: Int = 160,
): Boolean {
    if (totalItemsCount <= 0) return true
    if (!canScrollForward) return true
    val lastVisible = lastVisibleItemIndex ?: return true
    if (lastVisible < totalItemsCount - 2) return false
    if (lastVisible == totalItemsCount - 1 && lastVisibleItemBottomOffset != null) {
        return (lastVisibleItemBottomOffset - viewportEndOffset) <= thresholdPx
    }
    return true
}

internal fun shouldAutoScrollOnTimelineUpdate(
    hasEntries: Boolean,
    showFindBar: Boolean,
    hasPendingScrollTarget: Boolean,
    hasJumpedEntry: Boolean,
    wasNearBottom: Boolean,
): Boolean {
    if (!hasEntries) return false
    if (showFindBar || hasPendingScrollTarget || hasJumpedEntry) return false
    return wasNearBottom
}

internal fun shouldShowJumpToLatestPill(
    hasEntries: Boolean,
    showFindBar: Boolean,
    userScrolledAway: Boolean,
    isStreaming: Boolean,
    unseenEntriesCount: Int,
): Boolean {
    if (!hasEntries || showFindBar || !userScrolledAway) return false
    return isStreaming || unseenEntriesCount > 0
}

internal enum class ChatStatusSeverity {
    TRANSIENT_INFO,
    PINNED_ERROR,
}

internal fun classifyChatStatusSeverity(message: String): ChatStatusSeverity {
    val trimmed = message.trim()
    if (trimmed.isEmpty()) return ChatStatusSeverity.TRANSIENT_INFO
    val lower = trimmed.lowercase(Locale.US)
    val looksTransient = lower.startsWith("saved ") ||
        lower.startsWith("added ") ||
        lower.startsWith("created ") ||
        lower.startsWith("copied") ||
        lower.startsWith("switched to ") ||
        lower.startsWith("verified ") ||
        lower.startsWith("removed ") ||
        lower.startsWith("pinned ") ||
        lower.startsWith("duplicated ") ||
        lower.startsWith("deleted ") ||
        lower.startsWith("running ") ||
        lower.startsWith("verifying ") ||
        lower == "message deleted." ||
        lower == "forked to new chat." ||
        lower == "permission rule revoked." ||
        lower.endsWith(" ready.")
    val hasExplicitErrorTerm = lower.contains("failed") ||
        lower.contains("error") ||
        lower.contains("could not") ||
        lower.contains("unable") ||
        lower.contains("missing") ||
        lower.contains("not found") ||
        lower.contains("denied")
    return if (looksTransient && !hasExplicitErrorTerm) {
        ChatStatusSeverity.TRANSIENT_INFO
    } else {
        ChatStatusSeverity.PINNED_ERROR
    }
}

internal fun resolveChatConnectionStatusLabel(
    isCloudMode: Boolean,
    isProjectMode: Boolean,
    isReconnecting: Boolean,
    projectAttachMode: RemoteAttachMode,
    transportState: TransportState,
    isOffline: Boolean = false,
    isWaitingForNetwork: Boolean = false,
): String = when {
    isCloudMode && isOffline -> "Waiting for network"
    isCloudMode -> when (transportState) {
        TransportState.Connected -> "Connected"
        TransportState.Connecting -> "Connecting"
        TransportState.Closing -> "Closing"
        is TransportState.Error -> "Connection failed"
        TransportState.Disconnected -> "Standby"
    }
    isProjectMode && (isWaitingForNetwork || isOffline) -> "Waiting for network"
    isProjectMode && isReconnecting -> "Reconnecting"
    isProjectMode && transportState is TransportState.Error -> "Connection failed"
    isProjectMode && projectAttachMode == RemoteAttachMode.SERVER_DETACHED -> "Detached"
    isProjectMode -> when (transportState) {
        TransportState.Connected -> "Connected"
        TransportState.Connecting -> "Connecting"
        TransportState.Closing -> "Closing"
        is TransportState.Error -> "Connection failed"
        TransportState.Disconnected -> "Disconnected"
    }
    isOffline -> "Offline"
    else -> "Ready"
}

internal fun formatRemoteHeaderSubtitle(
    isCloudMode: Boolean,
    isProjectMode: Boolean,
    projectHostLabel: String?,
    projectWorkspacePath: String?,
    isReconnecting: Boolean,
    projectAttachMode: RemoteAttachMode,
    transportState: TransportState,
    sessionId: String? = null,
    isOffline: Boolean = false,
    isWaitingForNetwork: Boolean = false,
): String {
    val statusLabel = resolveChatConnectionStatusLabel(
        isCloudMode = isCloudMode,
        isProjectMode = isProjectMode,
        isReconnecting = isReconnecting,
        projectAttachMode = projectAttachMode,
        transportState = transportState,
        isOffline = isOffline,
        isWaitingForNetwork = isWaitingForNetwork,
    )
    return if (isCloudMode) {
        val repo = projectWorkspacePath?.ifBlank { "default" } ?: "default"
        val isSynced = !sessionId.isNullOrBlank() && !sessionId.startsWith("cloud_")
        when {
            isOffline -> "Cloud · $repo · $statusLabel"
            transportState is TransportState.Error -> "Cloud · $repo · $statusLabel"
            isSynced -> "Cloud · $repo · Synced"
            else -> "Cloud · $repo"
        }
    } else {
        val folder = projectWorkspacePath?.trimEnd('/')?.substringAfterLast('/').orEmpty().ifEmpty { "~" }
        "${projectHostLabel ?: "Remote"} · $folder · $statusLabel"
    }
}

internal fun formatOfflineConnectivityStripLabel(
    isOffline: Boolean,
    isWaitingForNetwork: Boolean,
    isProjectMode: Boolean,
    queuedCount: Int,
): String = when {
    isOffline && (isProjectMode || isWaitingForNetwork) && queuedCount > 0 ->
        "Offline · Auto-reconnect armed · $queuedCount queued"
    isOffline && (isProjectMode || isWaitingForNetwork) ->
        "Offline · Auto-reconnect armed"
    isOffline && queuedCount > 0 ->
        "Offline · $queuedCount queued"
    isOffline ->
        "Offline · Prompts will queue"
    isWaitingForNetwork && queuedCount > 0 ->
        "Waiting for network · $queuedCount queued"
    isWaitingForNetwork ->
        "Waiting for network · Auto-reconnect armed"
    queuedCount > 0 ->
        "Back online · $queuedCount queued"
    else -> ""
}

internal fun formatLocalPersonaLabel(personaName: String, runtimeAwake: Boolean): String {
    val status = if (runtimeAwake) "Active" else "Standby"
    return "$personaName · $status"
}

internal var onChatConsoleScreenContentComposedForTest: (() -> Unit)? = null
internal var onAssistantMessageRowComposedForTest: ((String) -> Unit)? = null

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalFoundationApi::class,
)
@Composable
internal fun ChatConsoleScreenContent(
    bootstrapState: BootstrapState.Ready,
    sessionState: SessionUiState,
    isProjectMode: Boolean,
    isCloudMode: Boolean,
    projectHostLabel: String?,
    projectWorkspacePath: String?,
    projectAttachMode: RemoteAttachMode,
    parentConversationId: String? = null,
    parentConversationTitle: String? = null,
    isReconnecting: Boolean,
    isOffline: Boolean = false,
    isWaitingForNetwork: Boolean = false,
    offlineQueuedPrompts: List<QueuedPromptRecord> = emptyList(),
    editingOfflineQueuedPromptId: String? = null,
    onEditOfflineQueuedPrompt: (String) -> Unit = {},
    onSaveEditedOfflineQueuedPrompt: (String, String) -> Unit = { _, _ -> },
    onCancelEditOfflineQueuedPrompt: () -> Unit = {},
    onSendOfflineQueuedPromptNow: (String) -> Unit = {},
    onCancelOfflineQueuedPrompt: (String) -> Unit = {},
    runtimeAwake: Boolean,
    bootstrapLogs: List<String>,
    doctorReport: DoctorReport? = null,
    doctorRunning: Boolean = false,
    storageMetrics: StorageMetrics? = null,
    personas: List<PersonaRecord> = emptyList(),
    activePersonaSlug: String = "agynt",
    enabledToolGroups: Set<PhoneToolGroup> = emptySet(),
    externalMcpServers: List<us.snakepit.agynt.data.McpServerRecord> = emptyList(),
    modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
    personaModelWarning: PersonaModelWarning? = null,
    onDismissPersonaModelWarning: () -> Unit = {},
    promptSnippets: List<PromptSnippetRecord> = emptyList(),
    onSavePromptSnippet: (
        existingSnippetId: String?,
        kind: PromptSnippetKind,
        title: String,
        triggerSlug: String,
        content: String,
        personaSlug: String?,
        enabled: Boolean,
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onTogglePromptSnippetEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDeletePromptSnippet: (String) -> Unit = {},
    pendingActionGuard: PendingActionGuard?,
    remoteDiffState: DiffUiState,
    remoteDiffActionBusyPath: String? = null,
    remoteFiles: List<String>,
    remoteFilesLoading: Boolean,
    remoteFilesError: String? = null,
    chatRecoveryState: ChatRecoveryState? = null,
    onChatRecoveryAction: (ChatRecoveryAction) -> Unit = {},
    onDismissChatRecovery: () -> Unit = {},
    voiceState: VoiceModeUiState,
    voiceRmsLevelFlow: StateFlow<Float> = MutableStateFlow(0f),
    voiceRecoveryBanner: VoiceRecoveryBannerState?,
    conversationId: String = "",
    statusMessage: String? = null,
    noticeSeverity: NoticeSeverity? = null,
    pendingScrollToMessageSeq: Int? = null,
    pendingInitialFindQuery: String? = null,
    onConsumePendingScrollTarget: () -> Unit = {},
    onExportChat: () -> Unit = {},
    showBackButton: Boolean = true,
    onBack: () -> Unit,
    onGetCurrentDraft: () -> String = { "" },
    onDraftChange: (String) -> Unit = {},
    onSendPrompt: (String) -> Unit = {},
    onEditAndResend: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onRegenerateMessage: (String, Boolean) -> Unit = { _, _ -> },
    onSwitchAssistantVersion: (String, Int) -> Unit = { _, _ -> },
    conversationReceipts: List<us.snakepit.agynt.data.SideEffectReceipt> = emptyList(),
    conversationCheckpoints: List<us.snakepit.agynt.data.WorkspaceCheckpoint> = emptyList(),
    conversationRemoteGitCheckpoints: List<us.snakepit.agynt.data.RemoteGitCheckpoint> = emptyList(),
    pendingRewindConflicts: Set<String> = emptySet(),
    onInspectRemoteRewindConflicts: (List<String>) -> Unit = {},
    onClearPendingRewindConflicts: () -> Unit = {},
    onUndoToolReceipt: (String) -> Unit = {},
    onForkAtMessage: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onSaveToMemory: (String) -> Unit = {},
    onSaveAsNote: (String, String) -> Unit = { _, _ -> },
    onReadAloudMessage: (String, String) -> Unit = { _, _ -> },
    onStopReadAloud: () -> Unit = {},
    onClearStatusMessage: () -> Unit = {},
    onAppendFileMention: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onReconnectRemote: () -> Unit,
    onToggleAttachMode: () -> Unit,
    onFetchRemoteDiff: () -> Unit,
    onStageRemoteFile: (String) -> Unit = {},
    onUnstageRemoteFile: (String) -> Unit = {},
    onRevertRemoteFile: (String) -> Unit = {},
    onFetchRemoteFiles: (String) -> Unit,
    onRefreshRemoteFiles: (String) -> Unit = { onFetchRemoteFiles(it) },
    onSelectConfigOption: (String, String) -> Unit,
    onResolvePermission: (String, PermissionDecision, String?) -> Unit,
    onResolveHandoffPermission: (String, String, PermissionDecision) -> Unit = { _, _, _ -> },
    onReconnectHandoff: (String) -> Unit = onOpenConversation,
    onFollowUpHandoff: (TimelineItem.HandoffCard) -> Unit = {},
    orchestrationBatches: Map<String, OrchestrationBatchRecord> = emptyMap(),
    onToggleBatchAutoSynthesize: (String, Boolean) -> Unit = { _, _ -> },
    onSynthesizeBatchNow: (String) -> Unit = {},
    onUndoBatch: (String) -> Unit = {},
    onResolveQuestion: (String, String, Map<String, JsonElement>) -> Unit,
    onResolveActionGuard: (String, ActionGuardDecision) -> Unit,
    onStopVoiceMode: () -> Unit,
    onToggleVoiceMicMuted: () -> Unit,
    onToggleVoiceAgentMuted: () -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSetVoiceMinimized: (Boolean) -> Unit,
    onSetShowVoicePicker: (Boolean) -> Unit,
    onSelectVoice: (String) -> Unit,
    onInterruptVoiceSpeaking: () -> Unit,
    onRetryVoiceListening: () -> Unit = {},
    onMarkBriefingRead: () -> Unit = {},
    onSkipBriefing: () -> Unit = {},
    onFollowUpBriefing: () -> Unit = {},
    onDismissPriorScreenContext: () -> Unit = {},
    onToggleVoiceScreenOffCockpit: (Boolean) -> Unit = {},
    onResolveVoiceQueuedApproval: (us.snakepit.agynt.voice.VoiceApprovalQueueItem, Boolean) -> Unit = { _, _ -> },
    onSkipVoiceQueuedApproval: () -> Unit = {},
    onSwitchVoiceSessionFocus: (String) -> Unit = {},
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
    onDismissVoiceRecoveryBanner: () -> Unit,
    onPruneBackups: () -> Unit,
    onRunSystemDoctor: () -> Unit,
    onRefreshStorage: () -> Unit = {},
    onBuildRedactedBundle: () -> String,
    onSignOut: () -> Unit,
    onOpenMind: () -> Unit,
    onSwitchPersona: (String) -> Unit = {},
    onSavePersona: (String?, String, String, String, String, String?, String?, Set<PhoneToolGroup>, String, Boolean, Set<String>) -> Unit = { _, _, _, _, _, _, _, _, _, _, _ -> },
    projectMemoryEnabled: Boolean = true,
    projectMemoryAvailableFiles: List<MemoryBriefFileSummary> = emptyList(),
    projectMemorySelectedFiles: Set<String> = emptySet(),
    projectMemoryBrief: CompiledMemoryBrief = CompiledMemoryBrief("", emptyList(), 0, AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS, false),
    autoDistillProjectSessions: Boolean = false,
    isDistillingSession: Boolean = false,
    pendingMemoryFacts: List<PendingMemoryFact> = emptyList(),
    onSetProjectMemoryEnabled: (Boolean) -> Unit = {},
    onToggleProjectMemoryFile: (String) -> Unit = {},
    onRefreshProjectMemoryBrief: () -> Unit = {},
    onReadRedactedMemoryPreview: suspend (String) -> String = { "" },
    onDistillSessionToDailyLog: () -> Unit = {},
    onSetAutoDistillProjectSessions: (Boolean) -> Unit = {},
    onApprovePendingMemoryFact: (String, String) -> Unit = { _, _ -> },
    onDismissPendingMemoryFact: (String) -> Unit = {},
    onDismissAllPendingMemoryFacts: () -> Unit = {},
    preFlightQuotaGuard: PreFlightQuotaGuardState? = null,
    onDismissPreFlightQuotaGuard: () -> Unit = {},
    onSwitchQuotaBucket: (String) -> Unit = {},
    onQueuePromptForReset: (String) -> Unit = {},
    onSendPromptAnyway: (String) -> Unit = {},
    queuedPrompts: List<QueuedPromptRecord> = emptyList(),
    onRunQueuedPromptNow: (String) -> Unit = {},
    onEditQueuedPromptInComposer: (String) -> Unit = {},
    onCancelQueuedPrompt: (String) -> Unit = {},
    pendingHandoffFollowUp: PendingHandoffFollowUp? = null,
    onClearHandoffFollowUp: () -> Unit = {},
    remoteHosts: List<RemoteHostRecord> = emptyList(),
    pinnedProjects: List<PinnedProjectRecord> = emptyList(),
    onHandOffToProject: (RemoteHostRecord, String, String, Boolean, String?) -> Unit = { _, _, _, _, _ -> },
    onHandOffToCloud: (String?, String, String?) -> Unit = { _, _, _ -> },
    onSwitchWorkspace: (PinnedProjectRecord) -> Unit = {},
    onSwitchToHostWorkspace: (RemoteHostRecord, String) -> Unit = { _, _ -> },
    onOpenProjects: () -> Unit = {},
    composer: @Composable (
        isStreaming: Boolean,
        voiceActive: Boolean,
        isEditing: Boolean,
        onOpenRemoteFilePicker: () -> Unit,
        onSubmitDraft: (String) -> Unit,
    ) -> Unit,
) {
    onChatConsoleScreenContentComposedForTest?.invoke()
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var showMenu by remember { mutableStateOf(false) }
    var showModelSheet by rememberSaveable { mutableStateOf(false) }
    var showPersonaSheet by rememberSaveable { mutableStateOf(false) }
    var showCreatePersonaDialog by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showSignOutConfirm by rememberSaveable { mutableStateOf(false) }
    var showDiffSheet by rememberSaveable { mutableStateOf(false) }
    var showFilePickerSheet by rememberSaveable { mutableStateOf(false) }
    var showMemoryContextSheet by rememberSaveable { mutableStateOf(false) }
    var showHandOffSheet by rememberSaveable { mutableStateOf(false) }
    var showSwitchWorkspaceSheet by rememberSaveable { mutableStateOf(false) }
    var showQueuedPromptsSheet by rememberSaveable(conversationId) { mutableStateOf(false) }
    var fileFilter by rememberSaveable { mutableStateOf("") }
    var showFindBar by rememberSaveable(conversationId) { mutableStateOf(false) }
    var findQuery by rememberSaveable(conversationId) { mutableStateOf("") }
    var activeMatchOrdinal by rememberSaveable(conversationId) { mutableIntStateOf(0) }
    var jumpedEntryIndex by remember(conversationId) { mutableStateOf<Int?>(null) }
    var actionSheetItemId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    val actionSheetItem = actionSheetItemId?.let { id -> sessionState.items.firstOrNull { it.id == id } }
    var quotedMessageId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    val quotedMessage = quotedMessageId?.let { id -> sessionState.items.firstOrNull { it.id == id } }
    var editingMessageId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    val editingMessage = editingMessageId?.let { id ->
        sessionState.items.firstOrNull { it.id == id } as? TimelineItem.UserMessage
    }
    var draftBeforeEdit by rememberSaveable(conversationId) { mutableStateOf("") }
    var saveToMemoryText by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    var pendingTruncateAction by remember(conversationId) { mutableStateOf<PendingTruncateAction?>(null) }
    var pendingDeleteMessageId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    val pendingDeleteMessage = pendingDeleteMessageId?.let { id -> sessionState.items.firstOrNull { it.id == id } }
    val findFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var userScrolledAway by remember(conversationId) { mutableStateOf(false) }
    var unseenEntriesCount by remember(conversationId) { mutableIntStateOf(0) }
    var lastObservedEntryCount by remember(conversationId) { mutableIntStateOf(0) }
    var programmaticScrollActive by remember { mutableStateOf(false) }
    var pinnedErrorBanner by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    var transientInfoBanner by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    var transientInfoBannerPaused by rememberSaveable(conversationId) { mutableStateOf(false) }
    var transientInfoBannerToken by rememberSaveable(conversationId) { mutableIntStateOf(0) }
    val transientInfoBaseTimeoutMs = rememberAccessibleTimeoutMillis(
        baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
        isPaused = false,
    )
    val transientInfoEffectiveTimeoutMs = rememberAccessibleTimeoutMillis(
        baseDurationMillis = CHAT_INFO_BANNER_BASE_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
        isPaused = transientInfoBannerPaused,
    )

    val isNearBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()
            isNearTimelineBottom(
                totalItemsCount = layout.totalItemsCount,
                lastVisibleItemIndex = lastVisible?.index,
                lastVisibleItemBottomOffset = lastVisible?.let { it.offset + it.size },
                viewportEndOffset = layout.viewportEndOffset,
                canScrollForward = listState.canScrollForward,
            )
        }
    }

    BackHandler(enabled = voiceState.isActive && !voiceState.minimized) {
        onSetVoiceMinimized(true)
    }

    val displayEntries = remember(sessionState.items) { groupChatTimeline(sessionState.items) }
    val turnWebToolsByAssistantId = remember(sessionState.items) {
        WebCitationExtractor.collectTurnWebToolsByAssistantId(sessionState.items)
    }
    val lastAssistantId = remember(sessionState.items) {
        sessionState.items.lastOrNull { it is TimelineItem.AssistantMessage }?.id
    }
    val lastUserPrompt = remember(sessionState.items) {
        (sessionState.items.lastOrNull { it is TimelineItem.UserMessage } as? TimelineItem.UserMessage)?.text
    }
    val matchingEntryIndices = remember(displayEntries, findQuery, showFindBar) {
        if (!showFindBar || findQuery.isBlank()) {
            emptyList()
        } else {
            ChatFindEngine.findMatchingEntryIndices(displayEntries, findQuery)
        }
    }
    val matchingEntrySet = remember(matchingEntryIndices) { matchingEntryIndices.toSet() }
    val activeMatchEntryIndex = remember(matchingEntryIndices, activeMatchOrdinal, jumpedEntryIndex, showFindBar) {
        when {
            showFindBar && matchingEntryIndices.isNotEmpty() -> {
                matchingEntryIndices[activeMatchOrdinal.coerceIn(0, matchingEntryIndices.lastIndex)]
            }
            jumpedEntryIndex != null -> jumpedEntryIndex
            else -> null
        }
    }
    val activeHighlightTerms = remember(findQuery, showFindBar) {
        if (showFindBar && findQuery.isNotBlank()) listOf(findQuery.trim()) else emptyList()
    }

    LaunchedEffect(findQuery, matchingEntryIndices.size) {
        if (matchingEntryIndices.isEmpty()) {
            activeMatchOrdinal = 0
        } else if (activeMatchOrdinal !in matchingEntryIndices.indices) {
            activeMatchOrdinal = 0
        }
    }

    LaunchedEffect(showFindBar) {
        if (showFindBar) {
            runCatching { findFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(pendingScrollToMessageSeq, pendingInitialFindQuery, displayEntries.size) {
        val targetSeq = pendingScrollToMessageSeq
        val initialQuery = pendingInitialFindQuery
        if (targetSeq != null && displayEntries.isNotEmpty()) {
            val targetIdx = ChatFindEngine.findEntryIndexForMessageSeq(
                items = sessionState.items,
                entries = displayEntries,
                messageSeq = targetSeq,
            )
            if (!initialQuery.isNullOrBlank()) {
                findQuery = initialQuery
                showFindBar = true
                val matches = ChatFindEngine.findMatchingEntryIndices(displayEntries, initialQuery)
                val ordinal = targetIdx?.let { matches.indexOf(it) }?.takeIf { it >= 0 } ?: 0
                activeMatchOrdinal = ordinal
            }
            if (targetIdx != null) {
                jumpedEntryIndex = targetIdx
                listState.animateScrollToItem(targetIdx)
                if (initialQuery.isNullOrBlank()) {
                    jumpedEntryIndex = null
                }
            }
            onConsumePendingScrollTarget()
        } else if (targetSeq == null && !initialQuery.isNullOrBlank() && displayEntries.isNotEmpty()) {
            findQuery = initialQuery
            showFindBar = true
            activeMatchOrdinal = 0
            onConsumePendingScrollTarget()
        }
    }

    LaunchedEffect(activeMatchEntryIndex) {
        val idx = activeMatchEntryIndex
        if (idx != null && idx in displayEntries.indices) {
            programmaticScrollActive = true
            try {
                listState.animateScrollToItem(idx)
            } finally {
                programmaticScrollActive = false
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { Triple(listState.isScrollInProgress, isNearBottom, programmaticScrollActive) }
            .collect { (scrolling, nearBottom, programmatic) ->
                if (!programmatic) {
                    if (nearBottom) {
                        userScrolledAway = false
                        unseenEntriesCount = 0
                    } else if (scrolling) {
                        userScrolledAway = true
                    }
                }
            }
    }

    val isStreaming = sessionState.status == "streaming" || sessionState.status == "connecting"
    val lastEntryStreamLength = remember(displayEntries) {
        when (val last = displayEntries.lastOrNull()) {
            is ChatDisplayEntry.Single -> when (val item = last.item) {
                is TimelineItem.AssistantMessage -> item.text.length
                is TimelineItem.ThoughtBlock -> item.text.length
                is TimelineItem.ToolCallBlock -> item.detail.length
                else -> 0
            }
            is ChatDisplayEntry.ToolGroup -> last.tools.size
            is ChatDisplayEntry.OrchestrationBatchGroup -> last.cards.size
            null -> 0
        }
    }

    LaunchedEffect(displayEntries.size) {
        val previousCount = lastObservedEntryCount
        lastObservedEntryCount = displayEntries.size
        if (displayEntries.size > previousCount && userScrolledAway) {
            unseenEntriesCount += (displayEntries.size - previousCount)
        }
    }

    LaunchedEffect(displayEntries.size, lastEntryStreamLength, isStreaming) {
        if (
            shouldAutoScrollOnTimelineUpdate(
                hasEntries = displayEntries.isNotEmpty(),
                showFindBar = showFindBar,
                hasPendingScrollTarget = pendingScrollToMessageSeq != null,
                hasJumpedEntry = jumpedEntryIndex != null,
                wasNearBottom = !userScrolledAway,
            )
        ) {
            programmaticScrollActive = true
            try {
                val layout = listState.layoutInfo
                val lastIndex = (layout.totalItemsCount - 1).coerceAtLeast(displayEntries.lastIndex)
                if (isStreaming) {
                    val lastVisible = layout.visibleItemsInfo.lastOrNull()
                    val scrollOffset = if (lastVisible != null && lastVisible.index == lastIndex) {
                        (lastVisible.size - (layout.viewportEndOffset - layout.viewportStartOffset)).coerceAtLeast(0)
                    } else {
                        0
                    }
                    listState.scrollToItem(lastIndex, scrollOffset)
                } else {
                    listState.animateScrollToItem(lastIndex)
                }
            } finally {
                programmaticScrollActive = false
            }
        }
    }

    LaunchedEffect(statusMessage) {
        val msg = statusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        when (classifyChatStatusSeverity(msg)) {
            ChatStatusSeverity.PINNED_ERROR -> {
                pinnedErrorBanner = msg
                onClearStatusMessage()
            }
            ChatStatusSeverity.TRANSIENT_INFO -> {
                transientInfoBanner = msg
                transientInfoBannerPaused = false
                transientInfoBannerToken++
                onClearStatusMessage()
            }
        }
    }

    val infoBannerAutoDismissDelay = LocalAccessibleAutoDismissDelay.current
    LaunchedEffect(transientInfoBanner, transientInfoBannerToken, transientInfoEffectiveTimeoutMs) {
        if (!transientInfoBanner.isNullOrBlank()) {
            awaitAccessibleAutoDismiss(transientInfoEffectiveTimeoutMs, delayFn = infoBannerAutoDismissDelay) {
                transientInfoBanner = null
                transientInfoBannerPaused = false
            }
        }
    }
    val copyToClipboard: (String) -> Unit = { text ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("message", text))
    }

    val currentConversationMode = when {
        isCloudMode -> ConversationRecord.MODE_PROJECT_CLOUD
        isProjectMode -> ConversationRecord.MODE_PROJECT_SSH
        else -> ConversationRecord.MODE_ASSISTANT_LOCAL
    }

    val triggerRegenerate: (TimelineItem.AssistantMessage) -> Unit = { assistantMsg ->
        val rawPlan = MessageActionsHelper.computeRegenerateRewind(sessionState.items, assistantMsg.id)
        val plan = rawPlan?.let {
            MessageActionsHelper.populateRewindChanges(
                plan = it,
                receipts = conversationReceipts,
                checkpoints = conversationCheckpoints,
                remoteGitCheckpoints = conversationRemoteGitCheckpoints,
                conflictedRemotePaths = pendingRewindConflicts,
                conversationMode = currentConversationMode,
            )
        }
        if (plan != null && plan.requiresConfirmation) {
            if (currentConversationMode == ConversationRecord.MODE_PROJECT_SSH && plan.discardedTurnMessageIds.isNotEmpty()) {
                onInspectRemoteRewindConflicts(plan.discardedTurnMessageIds)
            }
            pendingTruncateAction = PendingTruncateAction.Regenerate(
                messageId = assistantMsg.id,
                truncatedCount = plan.truncatedMessageCount,
                discardedTurnMessageIds = plan.discardedTurnMessageIds,
                reversibleChanges = plan.reversibleChanges,
                irreversibleChanges = plan.irreversibleChanges,
                hasNonGitRemoteWorkspace = plan.hasNonGitRemoteWorkspace,
                isCloudNonReversible = plan.isCloudNonReversible,
            )
        } else {
            onRegenerateMessage(assistantMsg.id, true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Calm Assistant Mode header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showBackButton) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.stratumRaised),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }

            val activePersona = remember(personas, activePersonaSlug) {
                personas.firstOrNull { it.slug == activePersonaSlug }
                    ?: personas.firstOrNull { it.isDefaultAgynt }
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = sessionState.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (!isProjectMode && !isCloudMode) {
                    if (voiceState.isActive && voiceState.sessionScope == us.snakepit.agynt.voice.VoiceSessionScope.LOCAL_ISOLATED) {
                        VoiceSessionScopeBadge(
                            scope = voiceState.sessionScope,
                            label = voiceState.sessionScopeLabel,
                        )
                    } else {
                        val pillAlpha = if (isStreaming) 0.55f else 1f
                        val personaName = activePersona?.displayName ?: "Agynt"
                        val personaStatusText = formatLocalPersonaLabel(personaName, runtimeAwake)
                        Row(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(AgyntShapes.pill)
                                .background(colors.signalSkyDim.copy(alpha = 0.7f))
                                .border(
                                    width = 1.dp,
                                    color = colors.signalSky.copy(alpha = if (isStreaming) 0.2f else 0.4f),
                                    shape = AgyntShapes.pill,
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "$personaStatusText. Switch persona"
                                }
                                .clickable(enabled = !isStreaming, role = Role.Button) { showPersonaSheet = true }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (runtimeAwake) colors.signalEmerald else colors.signalAmber),
                            )
                            Text(
                                text = personaStatusText,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.signalSky.copy(alpha = pillAlpha),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = colors.signalSky.copy(alpha = pillAlpha),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val isWaitingState = (isProjectMode && (isWaitingForNetwork || isOffline)) || (isCloudMode && isOffline)
                        val isErrorState = sessionState.transportState is TransportState.Error && !isReconnecting && !isWaitingState
                        val dotColor = when {
                            isWaitingState -> colors.signalAmber
                            isCloudMode && isErrorState -> colors.signalCrimson
                            isCloudMode -> colors.signalViolet
                            isProjectMode && isReconnecting -> colors.signalAmber
                            isProjectMode && sessionState.transportState is TransportState.Connected -> colors.signalEmerald
                            isProjectMode && isErrorState -> colors.signalCrimson
                            isProjectMode && projectAttachMode == RemoteAttachMode.SERVER_DETACHED -> colors.signalSky
                            else -> colors.inkMuted
                        }
                        val subtitleText = formatRemoteHeaderSubtitle(
                            isCloudMode = isCloudMode,
                            isProjectMode = isProjectMode,
                            projectHostLabel = projectHostLabel,
                            projectWorkspacePath = projectWorkspacePath,
                            isReconnecting = isReconnecting,
                            projectAttachMode = projectAttachMode,
                            transportState = sessionState.transportState,
                            sessionId = sessionState.sessionId,
                            isOffline = isOffline,
                            isWaitingForNetwork = isWaitingForNetwork,
                        )
                        val debouncedSubtitle = rememberDebouncedStatusAnnouncement(
                            rawStatus = subtitleText,
                            immediatePredicate = { isErrorState || isOffline || isWaitingState },
                        )
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = subtitleText,
                            style = AgyntTextStyles.monoMicro,
                            color = if (isErrorState) colors.signalCrimson else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.noticeLiveRegion(
                                severity = if (isErrorState) NoticeSeverity.ERROR else NoticeSeverity.INFO,
                                announcement = debouncedSubtitle,
                            ),
                        )
                    }
                    val remotePersonaName = activePersona?.displayName ?: "Agynt"
                    val remotePillAlpha = if (isStreaming) 0.55f else 1f
                    Row(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(AgyntShapes.pill)
                            .background(colors.signalSkyDim.copy(alpha = 0.65f))
                            .border(
                                width = 1.dp,
                                color = colors.signalSky.copy(alpha = if (isStreaming) 0.2f else 0.4f),
                                shape = AgyntShapes.pill,
                            )
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "$remotePersonaName. Switch persona"
                            }
                            .clickable(enabled = !isStreaming, role = Role.Button) { showPersonaSheet = true }
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = remotePersonaName,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalSky.copy(alpha = remotePillAlpha),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = colors.signalSky.copy(alpha = remotePillAlpha),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (!parentConversationId.isNullOrBlank()) {
                        ParentThreadBackPill(
                            parentTitle = parentConversationTitle,
                            onClick = { onOpenConversation(parentConversationId) },
                        )
                    }
                }
            }

            Box {
                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.stratumRaised),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.action_menu),
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = colors.stratumRaised,
                ) {
                    ChatOverflowMenuItems(
                        isProjectMode = isProjectMode,
                        isCloudMode = isCloudMode,
                        projectAttachMode = projectAttachMode,
                        isDistillingSession = isDistillingSession,
                        hasConversationTurns = sessionState.items.any {
                            it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage
                        },
                        onDismiss = { showMenu = false },
                        onFind = { showFindBar = true },
                        onExportChat = onExportChat,
                        onShowModelSheet = { showModelSheet = true },
                        onShowHandOffSheet = { showHandOffSheet = true },
                        onShowSwitchWorkspaceSheet = { showSwitchWorkspaceSheet = true },
                        onShowDiffSheet = {
                            showDiffSheet = true
                            if (isProjectMode) {
                                onFetchRemoteDiff()
                            }
                        },
                        onShowFilePickerSheet = {
                            fileFilter = ""
                            showFilePickerSheet = true
                            onFetchRemoteFiles("")
                        },
                        onToggleAttachMode = onToggleAttachMode,
                        onReconnectRemote = onReconnectRemote,
                        onShowMemoryContextSheet = {
                            onRefreshProjectMemoryBrief()
                            showMemoryContextSheet = true
                        },
                        onDistillSessionToDailyLog = onDistillSessionToDailyLog,
                        onOpenMind = onOpenMind,
                        onShowDiagnostics = { showDiagnostics = true },
                        onNewChat = onNewChat,
                    )
                }
            }
        }

        // Collapsible inline Find in chat bar (hidden until requested from overflow menu)
        AnimatedVisibility(visible = showFindBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp)
                    .heightIn(min = 52.dp)
                    .clip(AgyntShapes.pill)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.signalSky, AgyntShapes.pill)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(18.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (findQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.chat_find_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                        )
                    }
                    BasicTextField(
                        value = findQuery,
                        onValueChange = {
                            findQuery = it
                            jumpedEntryIndex = null
                            activeMatchOrdinal = 0
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                        cursorBrush = SolidColor(colors.signalSky),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(findFocusRequester),
                    )
                }
                if (findQuery.isNotBlank()) {
                    val countLabel = if (matchingEntryIndices.isEmpty()) {
                        "0 / 0"
                    } else {
                        "${activeMatchOrdinal.coerceIn(0, matchingEntryIndices.lastIndex) + 1} / ${matchingEntryIndices.size}"
                    }
                    Text(
                        text = countLabel,
                        style = AgyntTextStyles.monoMicro,
                        color = if (matchingEntryIndices.isEmpty()) colors.inkMuted else colors.signalSky,
                    )
                }
                IconButton(
                    onClick = {
                        activeMatchOrdinal = ChatFindEngine.stepMatchIndex(
                            currentIndex = activeMatchOrdinal,
                            totalMatches = matchingEntryIndices.size,
                            forward = false,
                        )
                    },
                    enabled = matchingEntryIndices.isNotEmpty(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.chat_find_prev),
                        tint = if (matchingEntryIndices.isNotEmpty()) colors.inkPrimary else colors.inkMuted,
                    )
                }
                IconButton(
                    onClick = {
                        activeMatchOrdinal = ChatFindEngine.stepMatchIndex(
                            currentIndex = activeMatchOrdinal,
                            totalMatches = matchingEntryIndices.size,
                            forward = true,
                        )
                    },
                    enabled = matchingEntryIndices.isNotEmpty(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.chat_find_next),
                        tint = if (matchingEntryIndices.isNotEmpty()) colors.inkPrimary else colors.inkMuted,
                    )
                }
                IconButton(
                    onClick = {
                        showFindBar = false
                        findQuery = ""
                        jumpedEntryIndex = null
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.chat_find_close),
                        tint = colors.inkSecondary,
                    )
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val dockPlan = computeChatDockLayoutPlan(
                availableBodyHeightDp = maxHeight.value,
                hasActionGuard = pendingActionGuard != null,
                hasPermissionGate = sessionState.pendingPermission != null,
                hasQuestionGate = sessionState.pendingQuestion != null,
                hasChatRecovery = chatRecoveryState != null,
                hasErrorStatus = !pinnedErrorBanner.isNullOrBlank(),
                hasInfoStatus = !transientInfoBanner.isNullOrBlank(),
                hasVoiceRecovery = voiceRecoveryBanner != null,
                hasVoiceCallActive = voiceState.isActive,
                hasEditBanner = editingMessage != null,
                hasQuoteBar = quotedMessage != null,
                hasSuggestedMemory = pendingMemoryFacts.isNotEmpty(),
                hasProjectMemoryBar = isProjectMode || isCloudMode,
                hasQueuedPromptsBar = queuedPrompts.isNotEmpty(),
                hasHandoffFollowUpBar = pendingHandoffFollowUp != null,
            )

            Column(modifier = Modifier.fillMaxSize()) {
                // Chat timeline
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (sessionState.items.isEmpty()) {
                            item(key = "welcome") {
                                val priorScreen = voiceState.attachedPriorScreen
                                if (voiceState.isActive && priorScreen != null) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 32.dp, vertical = 96.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Ready with context from ${priorScreen.appLabel}. Ask what you want to do.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.inkSecondary,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 72.dp, bottom = 24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.chat_welcome_title),
                                            style = MaterialTheme.typography.displaySmall,
                                            color = colors.inkPrimary,
                                            modifier = Modifier.semantics { heading() },
                                        )
                                        Text(
                                            text = stringResource(R.string.chat_welcome_subtitle),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.inkMuted,
                                        )
                                        if (!isProjectMode && !isCloudMode) {
                                            Spacer(Modifier.height(16.dp))
                                            StarterPromptChips(onSelectPrompt = onSendPrompt)
                                        }
                                    }
                                }
                            }
                        }

                        itemsIndexed(displayEntries, key = { _, entry -> entry.key }) { entryIndex, entry ->
                            val isActiveMatch = activeMatchEntryIndex == entryIndex
                            val isSecondaryMatch = !isActiveMatch && matchingEntrySet.contains(entryIndex)
                            val highlightModifier = when {
                                isActiveMatch -> Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalSkyDim.copy(alpha = 0.45f))
                                    .border(1.dp, colors.signalSky, AgyntShapes.compactRow)
                                    .padding(6.dp)
                                isSecondaryMatch -> Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .border(1.dp, colors.controlOutline, AgyntShapes.compactRow)
                                    .padding(4.dp)
                                else -> Modifier.fillMaxWidth()
                            }
                            Box(modifier = highlightModifier) {
                                when (entry) {
                                    is ChatDisplayEntry.ToolGroup -> ChatExpandableChip(
                                        icon = {
                                            Icon(
                                                Icons.Rounded.Build,
                                                contentDescription = null,
                                                tint = colors.signalSky,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        label = "Checked ${entry.tools.size} files",
                                        body = entry.tools.joinToString("\n\n") { tool ->
                                            val detail = tool.detail.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                                            "• ${tool.title}$detail"
                                        },
                                        mono = true,
                                        highlightTerms = activeHighlightTerms,
                                        forceExpanded = isActiveMatch,
                                    )
                                    is ChatDisplayEntry.OrchestrationBatchGroup -> OrchestrationBatchCard(
                                        batchId = entry.batchId,
                                        cards = entry.cards,
                                        batchRecord = orchestrationBatches[entry.batchId],
                                        onOpenHost = onOpenConversation,
                                        onFollowUp = onFollowUpHandoff,
                                        onResolveApproval = onResolveHandoffPermission,
                                        onToggleAutoSynthesize = onToggleBatchAutoSynthesize,
                                        onSynthesizeNow = onSynthesizeBatchNow,
                                        onUndoBatch = onUndoBatch,
                                    )
                                    is ChatDisplayEntry.Single -> when (val item = entry.item) {
                                        is TimelineItem.UserMessage -> ChatUserBubble(
                                            messageId = item.id,
                                            text = item.text,
                                            attachments = item.attachments,
                                            highlightTerms = activeHighlightTerms,
                                            onCopy = { copyToClipboard(item.text) },
                                            onLongPress = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                actionSheetItemId = item.id
                                            },
                                        )
                                        is TimelineItem.AssistantMessage -> {
                                            onAssistantMessageRowComposedForTest?.invoke(item.id)
                                            val isItemStreaming = isStreaming && item.id == lastAssistantId
                                            val isItemSpeaking = voiceState.speakingMessageId == item.id
                                            val synthHostsCount = item.synthesizedFromHostsCount
                                            val turnWebTools = turnWebToolsByAssistantId[item.id].orEmpty()
                                            val toolCitations = remember(turnWebTools) {
                                                WebCitationExtractor.extractToolCitations(turnWebTools)
                                            }
                                            val hasTurnWebTools = turnWebTools.isNotEmpty()
                                            val citations = remember(item.text, hasTurnWebTools, toolCitations) {
                                                if (!hasTurnWebTools) {
                                                    emptyList()
                                                } else {
                                                    WebCitationExtractor.mergeTurnCitations(
                                                        assistantText = item.text,
                                                        toolCitations = toolCitations,
                                                    )
                                                }
                                            }
                                            Column(modifier = Modifier.fillMaxWidth()) {
                                                if (synthHostsCount != null && synthHostsCount > 0) {
                                                    val hostWord = if (synthHostsCount == 1) "host" else "hosts"
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier.padding(bottom = 6.dp),
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(7.dp)
                                                                .clip(CircleShape)
                                                                .background(colors.signalEmerald),
                                                        )
                                                        Text(
                                                            text = "Synthesized from $synthHostsCount $hostWord",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.signalEmerald,
                                                        )
                                                    }
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .combinedClickable(
                                                            onClick = {},
                                                            onLongClickLabel = "Message actions",
                                                            onLongClick = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                actionSheetItemId = item.id
                                                            },
                                                        ),
                                                ) {
                                                    MarkdownContent(item.text)
                                                }
                                                if (citations.isNotEmpty()) {
                                                    WebCitationSourcesRow(
                                                        citations = citations,
                                                        onOpenUrl = { url -> openCitationInCustomTab(context, url) },
                                                    )
                                                }
                                                if (!isItemStreaming) {
                                                    AssistantMessageActionRow(
                                                        messageId = item.id,
                                                        isSpeaking = isItemSpeaking,
                                                        isStreaming = isStreaming,
                                                        versionIndex = item.versionIndex,
                                                        versionCount = item.versionCount,
                                                        onCopy = { copyToClipboard(item.text) },
                                                        onToggleReadAloud = {
                                                            if (isItemSpeaking) {
                                                                onStopReadAloud()
                                                            } else {
                                                                onReadAloudMessage(item.id, item.text)
                                                            }
                                                        },
                                                        onRegenerate = { triggerRegenerate(item) },
                                                        onMore = { actionSheetItemId = item.id },
                                                        onPreviousVersion = {
                                                            if (item.versionIndex > 1) {
                                                                onSwitchAssistantVersion(item.id, item.versionIndex - 1)
                                                            }
                                                        },
                                                        onNextVersion = {
                                                            if (item.versionIndex < item.versionCount) {
                                                                onSwitchAssistantVersion(item.id, item.versionIndex + 1)
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        is TimelineItem.ThoughtBlock -> ChatExpandableChip(
                                            icon = {
                                                Icon(
                                                    Icons.Rounded.AutoAwesome,
                                                    contentDescription = null,
                                                    tint = colors.signalViolet,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            label = "Thought",
                                            body = item.text,
                                            highlightTerms = activeHighlightTerms,
                                            forceExpanded = isActiveMatch,
                                        )
                                        is TimelineItem.ToolCallBlock -> {
                                            val normalizedStatus = item.status.lowercase(Locale.US)
                                            val isToolRunning = normalizedStatus in setOf("running", "active", "pending", "in_progress")
                                            val isToolDone = normalizedStatus in setOf("completed", "done")
                                            val isToolFailed = normalizedStatus in setOf("failed", "error", "cancelled")
                                            val matchedReceipt = remember(sessionState.items, item.id, conversationReceipts) {
                                                MessageActionsHelper.matchReceiptForToolBlock(
                                                    items = sessionState.items,
                                                    toolBlock = item,
                                                    receipts = conversationReceipts,
                                                )
                                            }
                                            val isReverted = matchedReceipt?.status == us.snakepit.agynt.data.SideEffectStatus.REVERTED
                                            val isSkipped = matchedReceipt?.status == us.snakepit.agynt.data.SideEffectStatus.SKIPPED
                                            val canUndo = isToolDone &&
                                                matchedReceipt != null &&
                                                matchedReceipt.reversible &&
                                                matchedReceipt.status == us.snakepit.agynt.data.SideEffectStatus.PENDING &&
                                                !isStreaming
                                            val statusDisplay = when {
                                                isReverted -> "Reverted"
                                                isToolRunning -> "Running"
                                                isToolDone -> "Completed"
                                                normalizedStatus == "cancelled" -> "Cancelled"
                                                isToolFailed -> "Failed"
                                                else -> item.status.replaceFirstChar { it.titlecase(Locale.US) }
                                            }
                                            val detailBody = buildString {
                                                append(item.detail.ifBlank { "kind: ${item.kind}" })
                                                if (matchedReceipt != null) {
                                                    if (!matchedReceipt.reversible) {
                                                        append("\n\nNot reversible: this device action cannot be undone.")
                                                    } else if (!matchedReceipt.statusDetail.isNullOrBlank()) {
                                                        append("\n\nStatus: ${matchedReceipt.statusDetail}")
                                                    }
                                                }
                                            }
                                            ChatExpandableChip(
                                                icon = {
                                                    when {
                                                        isReverted -> Icon(
                                                            Icons.Rounded.History,
                                                            contentDescription = "Reverted",
                                                            tint = colors.signalAmber,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                        isToolRunning -> CircularProgressIndicator(
                                                            modifier = Modifier.size(16.dp),
                                                            strokeWidth = 2.dp,
                                                            color = colors.signalViolet,
                                                            trackColor = colors.signalVioletDim,
                                                        )
                                                        isToolDone -> Icon(
                                                            Icons.Rounded.CheckCircle,
                                                            contentDescription = "Completed",
                                                            tint = colors.signalEmerald,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                        isToolFailed -> Icon(
                                                            Icons.Rounded.ErrorOutline,
                                                            contentDescription = statusDisplay,
                                                            tint = colors.signalCrimson,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                        else -> Icon(
                                                            Icons.Rounded.Build,
                                                            contentDescription = null,
                                                            tint = if (isCloudMode) colors.signalViolet else colors.signalSky,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                    }
                                                },
                                                label = "${WebCitationExtractor.formatWebToolTitle(item.title)} · $statusDisplay",
                                                body = detailBody,
                                                mono = true,
                                                highlightTerms = activeHighlightTerms,
                                                forceExpanded = isActiveMatch,
                                                trailingAction = when {
                                                    canUndo -> {
                                                        {
                                                            TextButton(
                                                                onClick = { onUndoToolReceipt(matchedReceipt.receiptId) },
                                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp),
                                                            ) {
                                                                Text(
                                                                    text = "Undo",
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    color = colors.inkSecondary,
                                                                )
                                                            }
                                                        }
                                                    }
                                                    isReverted -> {
                                                        {
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = colors.signalAmber.copy(alpha = 0.16f),
                                                            ) {
                                                                Text(
                                                                    text = "Reverted",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = colors.signalAmber,
                                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    isSkipped -> {
                                                        {
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = colors.stratumRaised,
                                                            ) {
                                                                Text(
                                                                    text = "Skipped",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = colors.inkMuted,
                                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    else -> null
                                                },
                                            )
                                        }
                                        is TimelineItem.SystemNotice -> ChatNoticeBanner(
                                            notice = item,
                                            isProjectMode = isProjectMode,
                                            fallbackPrompt = lastUserPrompt,
                                            actionsEnabled = !isStreaming && !isReconnecting,
                                            highlightTerms = activeHighlightTerms,
                                            onReconnect = onReconnectRemote,
                                            onResend = onSendPrompt,
                                        )
                                        is TimelineItem.HandoffCard -> HandoffLinkCard(
                                            card = item,
                                            onOpen = { onOpenConversation(item.targetConversationId) },
                                            onReconnect = { onReconnectHandoff(item.targetConversationId) },
                                            onFollowUp = { onFollowUpHandoff(item) },
                                            onResolveApproval = { requestId, decision ->
                                                onResolveHandoffPermission(item.targetConversationId, requestId, decision)
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (isStreaming && sessionState.pendingPermission == null && sessionState.pendingQuestion == null) {
                            item(key = "streaming_indicator") {
                                val streamingLabel = if (isCloudMode) {
                                    if (sessionState.status == "connecting") {
                                        "Connecting to Cloud..."
                                    } else {
                                        "Working in Cloud · safe to switch tabs"
                                    }
                                } else {
                                    if (sessionState.status == "connecting") {
                                        stringResource(R.string.chat_starting_assistant)
                                    } else {
                                        stringResource(R.string.chat_thinking)
                                    }
                                }
                                val debouncedStreamingLabel = rememberDebouncedStatusAnnouncement(
                                    rawStatus = streamingLabel,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(vertical = 4.dp),
                                ) {
                                    if (isCloudMode) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(colors.signalViolet),
                                        )
                                        Text(
                                            text = streamingLabel,
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkSecondary,
                                            modifier = Modifier.statusLiveRegion(announcement = debouncedStreamingLabel),
                                        )
                                    } else {
                                        LoadingIndicator(modifier = Modifier.size(22.dp), color = colors.signalSky)
                                        Text(
                                            text = streamingLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.inkMuted,
                                            modifier = Modifier.statusLiveRegion(announcement = debouncedStreamingLabel),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val showJumpPill = shouldShowJumpToLatestPill(
                        hasEntries = displayEntries.isNotEmpty(),
                        showFindBar = showFindBar,
                        userScrolledAway = userScrolledAway,
                        isStreaming = isStreaming,
                        unseenEntriesCount = unseenEntriesCount,
                    )
                    if (showJumpPill) {
                        val jumpLabel = stringResource(R.string.chat_jump_to_latest)
                        val pillText = if (unseenEntriesCount > 0) "$jumpLabel ($unseenEntriesCount)" else jumpLabel
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = pillText
                                }
                                .clickable(role = Role.Button) {
                                    userScrolledAway = false
                                    unseenEntriesCount = 0
                                    if (displayEntries.isNotEmpty()) {
                                        coroutineScope.launch {
                                            programmaticScrollActive = true
                                            try {
                                                listState.animateScrollToItem(displayEntries.lastIndex)
                                            } finally {
                                                programmaticScrollActive = false
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(AgyntShapes.pill)
                                    .background(colors.stratumElevated)
                                    .border(1.dp, colors.signalSky, AgyntShapes.pill)
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardDoubleArrowDown,
                                    contentDescription = null,
                                    tint = colors.signalSky,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = pillText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.signalSky,
                                )
                            }
                        }
                    }
                }

                // Docked prioritized approval / question / recovery / error gates + bounded composer dock
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = dockPlan.dockMaxHeightDp.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    dockPlan.visiblePanels.forEach { panel ->
                        when (panel) {
                            ChatDockPanel.ACTION_GUARD -> pendingActionGuard?.let { guard ->
                                ActionGuardGateCard(
                                    guard = guard,
                                    onResolve = { decision -> onResolveActionGuard(guard.requestId, decision) },
                                )
                            }
                            ChatDockPanel.PERMISSION_GATE -> sessionState.pendingPermission?.let { perm ->
                                ChatPermissionGateCard(
                                    permission = perm,
                                    onResolve = { decision, optionId ->
                                        onResolvePermission(perm.requestId, decision, optionId)
                                    },
                                )
                            }
                            ChatDockPanel.QUESTION_GATE -> sessionState.pendingQuestion?.let { question ->
                                ChatQuestionGateCard(
                                    question = question,
                                    onSubmit = { content ->
                                        onResolveQuestion(question.requestId, "accept", content)
                                    },
                                    onCancel = {
                                        onResolveQuestion(question.requestId, "cancel", emptyMap())
                                    },
                                )
                            }
                            ChatDockPanel.CHAT_RECOVERY -> chatRecoveryState?.let { recovery ->
                                ChatRecoveryCard(
                                    state = recovery,
                                    onAction = onChatRecoveryAction,
                                    onDismiss = onDismissChatRecovery,
                                )
                            }
                            ChatDockPanel.ERROR_STATUS -> pinnedErrorBanner?.let { errorMsg ->
                                ChatStatusBanner(
                                    message = errorMsg,
                                    isError = true,
                                    severity = noticeSeverity?.takeIf { it == NoticeSeverity.WARNING || it == NoticeSeverity.ERROR }
                                        ?: NoticeSeverity.ERROR,
                                    onDismiss = { pinnedErrorBanner = null },
                                )
                            }
                            ChatDockPanel.VOICE_RECOVERY -> voiceRecoveryBanner?.let { banner ->
                                VoiceRecoveryBanner(
                                    banner = banner,
                                    onAction = { onVoiceRecoveryAction(banner.action) },
                                    onDismiss = onDismissVoiceRecoveryBanner,
                                )
                            }
                            ChatDockPanel.VOICE_CALL_PANEL -> VoiceModeCallPanel(
                                voiceState = voiceState,
                                voiceRmsLevelFlow = voiceRmsLevelFlow,
                                onToggleMicMuted = onToggleVoiceMicMuted,
                                onToggleAgentMuted = onToggleVoiceAgentMuted,
                                onCycleSpeed = onCycleVoiceSpeed,
                                onOpenVoicePicker = { onSetShowVoicePicker(true) },
                                onToggleMinimized = { onSetVoiceMinimized(!voiceState.minimized) },
                                onInterruptSpeaking = onInterruptVoiceSpeaking,
                                onRetryListening = onRetryVoiceListening,
                                onMarkBriefingRead = onMarkBriefingRead,
                                onSkipBriefing = onSkipBriefing,
                                onFollowUpBriefing = onFollowUpBriefing,
                                onDismissPriorScreenContext = onDismissPriorScreenContext,
                                onToggleScreenOffCockpit = onToggleVoiceScreenOffCockpit,
                                onResolveQueuedApproval = onResolveVoiceQueuedApproval,
                                onSkipQueuedApproval = onSkipVoiceQueuedApproval,
                                onSwitchSessionFocus = onSwitchVoiceSessionFocus,
                                onEndCall = onStopVoiceMode,
                            )
                            ChatDockPanel.EDIT_BANNER -> editingMessage?.let { editing ->
                                val hasLaterTurns = remember(sessionState.items, editing.id) {
                                    MessageActionsHelper.computeEditRewind(sessionState.items, editing.id, editing.text)
                                        ?.truncatesLaterTurns == true
                                }
                                InlineEditBanner(
                                    truncatesLaterTurns = hasLaterTurns,
                                    onCancel = {
                                        editingMessageId = null
                                        onDraftChange(draftBeforeEdit)
                                        draftBeforeEdit = ""
                                    },
                                )
                            }
                            ChatDockPanel.QUOTE_BAR -> quotedMessage?.let { quoted ->
                                val quoteLabel = if (quoted is TimelineItem.UserMessage) "Replying to You" else "Replying to Agynt"
                                val quoteBody = when (quoted) {
                                    is TimelineItem.UserMessage -> quoted.text
                                    is TimelineItem.AssistantMessage -> quoted.text
                                    else -> ""
                                }
                                DockedQuotePreviewBar(
                                    label = quoteLabel,
                                    previewText = quoteBody,
                                    onDismiss = { quotedMessageId = null },
                                )
                            }
                            ChatDockPanel.INFO_STATUS -> transientInfoBanner?.let { infoMsg ->
                                ChatStatusBanner(
                                    message = infoMsg,
                                    isError = false,
                                    severity = noticeSeverity ?: ScopedNoticeChannel.inferSeverity(infoMsg),
                                    isAutoDismissPaused = transientInfoBannerPaused,
                                    onToggleAutoDismissPaused = if (transientInfoBaseTimeoutMs != null || transientInfoBannerPaused) {
                                        { transientInfoBannerPaused = !transientInfoBannerPaused }
                                    } else {
                                        null
                                    },
                                    onDismiss = {
                                        transientInfoBanner = null
                                        transientInfoBannerPaused = false
                                    },
                                )
                            }
                            ChatDockPanel.SUGGESTED_MEMORY -> SuggestedMemoryReviewCard(
                                facts = pendingMemoryFacts,
                                onApprove = onApprovePendingMemoryFact,
                                onDismiss = onDismissPendingMemoryFact,
                                onDismissAll = onDismissAllPendingMemoryFacts,
                            )
                            ChatDockPanel.PROJECT_MEMORY_BAR -> ProjectMemoryContextChipBar(
                                enabled = projectMemoryEnabled,
                                selectedFiles = projectMemorySelectedFiles,
                                brief = projectMemoryBrief,
                                isDistilling = isDistillingSession,
                                onOpenSheet = {
                                    onRefreshProjectMemoryBrief()
                                    showMemoryContextSheet = true
                                },
                                onToggleEnabled = onSetProjectMemoryEnabled,
                            )
                            ChatDockPanel.QUEUED_PROMPTS_BAR,
                            ChatDockPanel.HANDOFF_FOLLOW_UP_BAR,
                            -> Unit
                        }
                    }
                    preFlightQuotaGuard?.let { guard ->
                        PreFlightQuotaGuardCard(
                            guard = guard,
                            onDismiss = onDismissPreFlightQuotaGuard,
                            onSwitchToSibling = { targetModel ->
                                onSwitchQuotaBucket(targetModel)
                            },
                            onQueueForReset = {
                                onQueuePromptForReset(guard.interceptedPrompt ?: onGetCurrentDraft())
                            },
                            onSendAnyway = {
                                onSendPromptAnyway(guard.interceptedPrompt ?: onGetCurrentDraft())
                            },
                        )
                    }
                    if (ChatDockPanel.QUEUED_PROMPTS_BAR in dockPlan.visiblePanels && queuedPrompts.isNotEmpty()) {
                        QueuedPromptBar(
                            queuedPrompts = queuedPrompts,
                            onClick = { showQueuedPromptsSheet = true },
                        )
                    }
                    if (isOffline || isWaitingForNetwork || offlineQueuedPrompts.isNotEmpty()) {
                        OfflineOutboxDockTray(
                            isOffline = isOffline,
                            isWaitingForNetwork = isWaitingForNetwork,
                            isProjectMode = isProjectMode,
                            queuedPrompts = offlineQueuedPrompts,
                            editingPromptId = editingOfflineQueuedPromptId,
                            onEdit = onEditOfflineQueuedPrompt,
                            onSendNow = onSendOfflineQueuedPromptNow,
                            onCancel = onCancelOfflineQueuedPrompt,
                        )
                    }
                    if (ChatDockPanel.HANDOFF_FOLLOW_UP_BAR in dockPlan.visiblePanels) {
                        pendingHandoffFollowUp?.let { followUp ->
                            DockedHandoffFollowUpBar(
                                followUp = followUp,
                                onDismiss = onClearHandoffFollowUp,
                            )
                        }
                    }
                    if (personaModelWarning != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.signalAmberDim)
                                .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), AgyntShapes.compactRow)
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = "Model warning",
                                tint = colors.signalAmber,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = personaModelWarning.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    onDismissPersonaModelWarning()
                                    showModelSheet = true
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = "Switch model",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.signalAmber,
                                )
                            }
                            IconButton(
                                onClick = onDismissPersonaModelWarning,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss model warning",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    if (editingOfflineQueuedPromptId != null) {
                        EditQueuedPromptBanner(
                            onCancel = onCancelEditOfflineQueuedPrompt,
                        )
                    }
                    composer(
                        isStreaming,
                        voiceState.isActive,
                        editingMessage != null || editingOfflineQueuedPromptId != null,
                        {
                            fileFilter = ""
                            showFilePickerSheet = true
                            onFetchRemoteFiles("")
                        },
                    ) { rawText ->
                        userScrolledAway = false
                        unseenEntriesCount = 0
                        val text = rawText.trim()
                        val editingQueuedId = editingOfflineQueuedPromptId
                        if (editingQueuedId != null) {
                            if (text.isEmpty()) return@composer
                            onSaveEditedOfflineQueuedPrompt(editingQueuedId, text)
                            return@composer
                        }
                        val editing = editingMessage
                        if (editing != null) {
                            if (text.isEmpty()) return@composer
                            val rawPlan = MessageActionsHelper.computeEditRewind(
                                sessionState.items,
                                editing.id,
                                text,
                            )
                            val plan = rawPlan?.let {
                                MessageActionsHelper.populateRewindChanges(
                                    plan = it,
                                    receipts = conversationReceipts,
                                    checkpoints = conversationCheckpoints,
                                    remoteGitCheckpoints = conversationRemoteGitCheckpoints,
                                    conflictedRemotePaths = pendingRewindConflicts,
                                    conversationMode = currentConversationMode,
                                )
                            }
                            if (plan != null && plan.requiresConfirmation) {
                                if (currentConversationMode == ConversationRecord.MODE_PROJECT_SSH && plan.discardedTurnMessageIds.isNotEmpty()) {
                                    onInspectRemoteRewindConflicts(plan.discardedTurnMessageIds)
                                }
                                pendingTruncateAction = PendingTruncateAction.EditAndResend(
                                    messageId = editing.id,
                                    editedText = text,
                                    truncatedCount = plan.truncatedMessageCount,
                                    discardedTurnMessageIds = plan.discardedTurnMessageIds,
                                    reversibleChanges = plan.reversibleChanges,
                                    irreversibleChanges = plan.irreversibleChanges,
                                    hasNonGitRemoteWorkspace = plan.hasNonGitRemoteWorkspace,
                                    isCloudNonReversible = plan.isCloudNonReversible,
                                )
                            } else {
                                editingMessageId = null
                                draftBeforeEdit = ""
                                onDraftChange("")
                                onEditAndResend(editing.id, text, true)
                            }
                            return@composer
                        }
                        val quoted = quotedMessage
                        if (quoted != null) {
                            val quoteText = when (quoted) {
                                is TimelineItem.UserMessage -> quoted.text
                                is TimelineItem.AssistantMessage -> quoted.text
                                else -> ""
                            }
                            quotedMessageId = null
                            onSendPrompt(MessageActionsHelper.formatQuotedPrompt(quoteText, text))
                        } else {
                            onSendPrompt(text)
                        }
                    }
                }
            }
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            ModelOptionsSheet(
                options = sessionState.configOptions,
                onSelect = onSelectConfigOption,
            )
        }
    }

    if (showDiagnostics) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnostics = false },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            ChatDiagnosticsSheet(
                bootstrapState = bootstrapState,
                storageMetrics = storageMetrics,
                sessionState = sessionState,
                bootstrapLogs = bootstrapLogs,
                doctorReport = doctorReport,
                doctorRunning = doctorRunning,
                onRunSystemDoctor = onRunSystemDoctor,
                onRefreshStorage = onRefreshStorage,
                onBuildRedactedBundle = onBuildRedactedBundle,
                onPruneBackups = onPruneBackups,
                onSignOut = {
                    showDiagnostics = false
                    showSignOutConfirm = true
                },
            )
        }
    }

    if (showSignOutConfirm) {
        SignOutConfirmDialog(
            onDismiss = { showSignOutConfirm = false },
            onConfirmSignOut = {
                showSignOutConfirm = false
                onSignOut()
            },
        )
    }

    if (showDiffSheet) {
        val cloudDiffState by produceState(
            initialValue = DiffUiState(isLoading = isCloudMode),
            sessionState.items,
            isCloudMode,
        ) {
            value = if (isCloudMode) {
                val parsed = withContext(Dispatchers.Default) {
                    val extracted = CloudDiffExtractor.extractFromTimeline(sessionState.items)
                    DiffParser.parseToState(extracted)
                }
                DiffUiState(parsed = parsed, isLoading = false, errorMessage = null)
            } else {
                DiffUiState()
            }
        }
        DiffViewerSheet(
            title = if (isCloudMode) {
                "Files Changed · Cloud"
            } else {
                "Files Changed · ${projectHostLabel ?: "Remote"}"
            },
            diffState = if (isCloudMode) cloudDiffState else remoteDiffState,
            onDismiss = { showDiffSheet = false },
            isCloudMode = isCloudMode,
            enableGitActions = isProjectMode,
            busyFilePath = if (isProjectMode) remoteDiffActionBusyPath else null,
            onRefresh = if (isProjectMode) onFetchRemoteDiff else null,
            onRequestCloudDiff = if (isCloudMode) {
                {
                    showDiffSheet = false
                    onSendPrompt(CloudDiffExtractor.REQUEST_LATEST_DIFF_PROMPT)
                }
            } else {
                null
            },
            onStageFile = if (isProjectMode) onStageRemoteFile else null,
            onUnstageFile = if (isProjectMode) onUnstageRemoteFile else null,
            onRevertFile = if (isProjectMode) onRevertRemoteFile else null,
            onInsertIntoDraft = { formatted ->
                onDraftChange(DiffReviewFormatter.mergeIntoDraft(onGetCurrentDraft(), formatted))
                showDiffSheet = false
            },
            onSendReview = { formatted ->
                showDiffSheet = false
                onSendPrompt(formatted)
            },
        )
    }

    if (voiceState.showVoicePicker) {
        VoicePickerSheet(
            voices = voiceState.availableVoices,
            selectedVoiceId = voiceState.selectedVoiceId,
            onSelectVoice = onSelectVoice,
            onDismiss = { onSetShowVoicePicker(false) },
        )
    }

    if (showFilePickerSheet) {
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        ModalBottomSheet(
            onDismissRequest = { showFilePickerSheet = false },
            sheetState = sheetState,
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.chat_insert_at_file),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    IconButton(
                        onClick = { onRefreshRemoteFiles(fileFilter) },
                        enabled = !remoteFilesLoading,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh remote files",
                            tint = if (remoteFilesLoading) colors.inkMuted else colors.signalSky,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = fileFilter,
                    onValueChange = {
                        fileFilter = it
                        onFetchRemoteFiles(it)
                    },
                    placeholder = { Text("Filter remote files...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (remoteFilesLoading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(20.dp), color = colors.signalSky)
                        Text("Searching via SSH...", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                    }
                } else if (!remoteFilesError.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalCrimsonDim)
                            .border(1.dp, colors.signalCrimson.copy(alpha = 0.45f), AgyntShapes.compactRow)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = colors.signalCrimson,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = remoteFilesError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Button(
                            onClick = { onRefreshRemoteFiles(fileFilter) },
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalCrimson,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                } else if (remoteFiles.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (fileFilter.isBlank()) {
                                "No files found in this workspace."
                            } else {
                                "No files match \"$fileFilter\"."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        if (fileFilter.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    fileFilter = ""
                                    onFetchRemoteFiles("")
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Clear filter", color = colors.signalSky)
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        remoteFiles.forEach { filePath ->
                            AgyntActionRow(
                                onClick = {
                                    onAppendFileMention(filePath)
                                    showFilePickerSheet = false
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null, tint = colors.signalSky, modifier = Modifier.size(16.dp))
                                Text(filePath, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    if (showMemoryContextSheet && (isProjectMode || isCloudMode)) {
        ProjectMemoryContextSheet(
            memoryEnabled = projectMemoryEnabled,
            availableFiles = projectMemoryAvailableFiles,
            selectedFiles = projectMemorySelectedFiles,
            brief = projectMemoryBrief,
            autoDistillEnabled = autoDistillProjectSessions,
            isDistilling = isDistillingSession,
            hasMessagesToDistill = sessionState.items.any {
                it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage
            },
            onSetMemoryEnabled = onSetProjectMemoryEnabled,
            onToggleFile = onToggleProjectMemoryFile,
            onReadPreview = onReadRedactedMemoryPreview,
            onDistillNow = {
                onDistillSessionToDailyLog()
                showMemoryContextSheet = false
            },
            onSetAutoDistill = onSetAutoDistillProjectSessions,
            onDismiss = { showMemoryContextSheet = false },
        )
    }

    if (showHandOffSheet && !isProjectMode && !isCloudMode) {
        HandOffToProjectSheet(
            remoteHosts = remoteHosts,
            pinnedProjects = pinnedProjects,
            initialPrompt = onGetCurrentDraft().ifBlank { lastUserPrompt.orEmpty() },
            onHandOffToSsh = { host, path, taskPrompt, background, projId ->
                showHandOffSheet = false
                onHandOffToProject(host, path, taskPrompt, background, projId)
            },
            onHandOffToCloud = { projectName, taskPrompt, projId ->
                showHandOffSheet = false
                onHandOffToCloud(projectName, taskPrompt, projId)
            },
            onOpenProjects = {
                showHandOffSheet = false
                onOpenProjects()
            },
            onDismiss = { showHandOffSheet = false },
        )
    }

    if (showSwitchWorkspaceSheet && (isProjectMode || isCloudMode)) {
        SwitchWorkspaceSheet(
            currentWorkspacePath = projectWorkspacePath,
            remoteHosts = remoteHosts,
            pinnedProjects = pinnedProjects,
            onSelectPinnedProject = { proj ->
                showSwitchWorkspaceSheet = false
                onSwitchWorkspace(proj)
            },
            onSelectHostDefault = { host ->
                showSwitchWorkspaceSheet = false
                onSwitchToHostWorkspace(host, host.defaultWorkspace)
            },
            onOpenProjects = {
                showSwitchWorkspaceSheet = false
                onOpenProjects()
            },
            onDismiss = { showSwitchWorkspaceSheet = false },
        )
    }

    if (showQueuedPromptsSheet && queuedPrompts.isNotEmpty()) {
        QueuedPromptsSheet(
            queuedPrompts = queuedPrompts,
            onRunNow = { promptId ->
                showQueuedPromptsSheet = false
                onRunQueuedPromptNow(promptId)
            },
            onEditInComposer = { promptId ->
                showQueuedPromptsSheet = false
                onEditQueuedPromptInComposer(promptId)
            },
            onCancel = { promptId ->
                onCancelQueuedPrompt(promptId)
            },
            onDismiss = { showQueuedPromptsSheet = false },
        )
    }

    actionSheetItem?.let { targetItem ->
        val itemText = when (targetItem) {
            is TimelineItem.UserMessage -> targetItem.text
            is TimelineItem.AssistantMessage -> targetItem.text
            else -> ""
        }
        val isSpeakingThis = voiceState.speakingMessageId == targetItem.id
        ModalBottomSheet(
            onDismissRequest = { actionSheetItemId = null },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            MessageActionsBottomSheetContent(
                item = targetItem,
                isStreaming = isStreaming,
                isSpeaking = isSpeakingThis,
                onCopy = {
                    copyToClipboard(itemText)
                    actionSheetItemId = null
                },
                onQuote = {
                    if (editingMessage != null) {
                        editingMessageId = null
                        onDraftChange(draftBeforeEdit)
                        draftBeforeEdit = ""
                    }
                    quotedMessageId = targetItem.id
                    actionSheetItemId = null
                },
                onEditAndResend = {
                    if (targetItem is TimelineItem.UserMessage && !isStreaming) {
                        quotedMessageId = null
                        if (editingMessage == null) {
                            draftBeforeEdit = onGetCurrentDraft()
                        }
                        editingMessageId = targetItem.id
                        onDraftChange(targetItem.text)
                        actionSheetItemId = null
                    }
                },
                onRegenerate = {
                    if (targetItem is TimelineItem.AssistantMessage && !isStreaming) {
                        actionSheetItemId = null
                        triggerRegenerate(targetItem)
                    }
                },
                onFork = {
                    actionSheetItemId = null
                    onForkAtMessage(targetItem.id)
                },
                onSaveToMemory = {
                    actionSheetItemId = null
                    saveToMemoryText = itemText
                },
                onToggleReadAloud = {
                    actionSheetItemId = null
                    if (isSpeakingThis) {
                        onStopReadAloud()
                    } else {
                        onReadAloudMessage(targetItem.id, itemText)
                    }
                },
                onDelete = {
                    if (!isStreaming) {
                        actionSheetItemId = null
                        pendingDeleteMessageId = targetItem.id
                    }
                },
            )
        }
    }

    pendingDeleteMessage?.let { targetItem ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMessageId = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.delete_message_title), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.delete_message_body),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (editingMessage?.id == targetItem.id) {
                            editingMessageId = null
                            onDraftChange(draftBeforeEdit)
                            draftBeforeEdit = ""
                        }
                        if (quotedMessage?.id == targetItem.id) {
                            quotedMessageId = null
                        }
                        pendingDeleteMessageId = null
                        onDeleteMessage(targetItem.id)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteMessageId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    pendingTruncateAction?.let { pending ->
        val isEdit = pending is PendingTruncateAction.EditAndResend
        val count = pending.truncatedCount
        val effectiveReversibleChanges = remember(pending.reversibleChanges, pendingRewindConflicts) {
            pending.reversibleChanges.map { change ->
                if (change.remoteCheckpointId != null && change.title in pendingRewindConflicts) {
                    change.copy(
                        categoryLabel = "Conflict detected",
                        actionLabel = "Skip",
                        isConflict = true,
                    )
                } else {
                    change
                }
            }
        }
        val hasRemoteGitChanges = effectiveReversibleChanges.any { it.remoteCheckpointId != null }
        val allRemoteGitChanges = effectiveReversibleChanges.isNotEmpty() &&
            effectiveReversibleChanges.all { it.remoteCheckpointId != null }
        val irreversibleChanges = pending.irreversibleChanges
        var undoChangesChecked by remember(pending) { mutableStateOf(true) }
        var listExpanded by remember(pending) { mutableStateOf(effectiveReversibleChanges.size <= 5) }

        AlertDialog(
            onDismissRequest = {
                onClearPendingRewindConflicts()
                pendingTruncateAction = null
            },
            containerColor = colors.stratumRaised,
            title = {
                Text(
                    text = if (isEdit) "Edit & resend?" else "Regenerate reply?",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (count > 0) {
                            "This will replace $count later message${if (count == 1) "" else "s"} in this conversation and start a fresh response from this turn."
                        } else {
                            "This will replace this turn and start a fresh response."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    OutlinedButton(
                        onClick = {
                            onClearPendingRewindConflicts()
                            onForkAtMessage(pending.messageId)
                            pendingTruncateAction = null
                        },
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        border = BorderStroke(
                            1.dp,
                            if (pending.isCloudNonReversible) {
                                colors.signalSky.copy(alpha = 0.7f)
                            } else {
                                colors.controlOutline.copy(alpha = 0.5f)
                            },
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (pending.isCloudNonReversible) {
                                colors.signalSkyDim.copy(alpha = 0.4f)
                            } else {
                                Color.Transparent
                            },
                            contentColor = colors.signalSky,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ForkRight,
                            contentDescription = null,
                            tint = colors.signalSky,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Fork to new chat", color = colors.signalSky)
                    }
                    if (pending.isCloudNonReversible) {
                        val warningShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(warningShape)
                                .background(colors.signalAmberDim.copy(alpha = 0.45f))
                                .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), warningShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = colors.signalAmber,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(18.dp),
                            )
                            Text(
                                text = "Cloud remote-agent edits cannot be automatically reverted. Use Fork to new chat to preserve this conversation.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkPrimary,
                            )
                        }
                    }
                    if (effectiveReversibleChanges.isNotEmpty()) {
                        val containerShape = RoundedCornerShape(12.dp)
                        val toggleLabel = if (allRemoteGitChanges) {
                            "Revert ${effectiveReversibleChanges.size} remote file${if (effectiveReversibleChanges.size == 1) "" else "s"} from discarded turns"
                        } else {
                            "Undo ${effectiveReversibleChanges.size} change${if (effectiveReversibleChanges.size == 1) "" else "s"} from discarded turns"
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(containerShape)
                                .background(colors.stratumBase)
                                .border(1.dp, colors.controlOutline.copy(alpha = 0.5f), containerShape),
                        ) {
                            AgyntCheckboxRow(
                                checked = undoChangesChecked,
                                onCheckedChange = { undoChangesChecked = it },
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 48.dp,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.Start,
                            ) {
                                Checkbox(
                                    checked = undoChangesChecked,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = if (isEdit) colors.signalAmber else colors.signalSky,
                                        checkmarkColor = colors.inkInverse,
                                        uncheckedColor = colors.inkSecondary,
                                    ),
                                )
                                Text(
                                    text = toggleLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.inkPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (effectiveReversibleChanges.size > 3 || hasRemoteGitChanges) {
                                    IconButton(
                                        onClick = { listExpanded = !listExpanded },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (listExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = if (listExpanded) "Hide changes" else "Show changes",
                                            tint = colors.inkSecondary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                            AnimatedVisibility(visible = listExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .alpha(if (undoChangesChecked) 1f else 0.4f)
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    effectiveReversibleChanges.forEach { change ->
                                        HorizontalDivider(
                                            color = colors.controlOutline.copy(alpha = 0.35f),
                                            thickness = 0.5.dp,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = change.categoryLabel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = if (change.isConflict) FontWeight.Medium else FontWeight.Normal,
                                                    color = if (change.isConflict) colors.signalAmber else colors.inkSecondary,
                                                )
                                                Text(
                                                    text = change.title,
                                                    style = if (change.isMonospaceTitle) {
                                                        AgyntTextStyles.monoCode
                                                    } else {
                                                        MaterialTheme.typography.bodyMedium
                                                    },
                                                    color = colors.inkPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = change.actionLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (change.isConflict) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (change.isConflict) colors.signalAmber else colors.inkSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Text(
                            text = if (hasRemoteGitChanges) {
                                "Uncheck to rewind chat only. Externally edited files are skipped."
                            } else {
                                "Uncheck to rewind chat only."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    } else if (pending.hasNonGitRemoteWorkspace && !pending.isCloudNonReversible) {
                        val noticeShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(noticeShape)
                                .background(colors.stratumBase)
                                .border(1.dp, colors.controlOutline.copy(alpha = 0.45f), noticeShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(18.dp),
                            )
                            Text(
                                text = "Remote workspace is not a Git repository — remote file edits cannot be auto-reverted.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                    if (irreversibleChanges.isNotEmpty()) {
                        Text(
                            text = "${irreversibleChanges.size} action${if (irreversibleChanges.size == 1) "" else "s"} cannot be undone (${irreversibleChanges.first().title}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val shouldRevert = effectiveReversibleChanges.isNotEmpty() && undoChangesChecked
                        onClearPendingRewindConflicts()
                        when (pending) {
                            is PendingTruncateAction.EditAndResend -> {
                                editingMessageId = null
                                draftBeforeEdit = ""
                                onDraftChange("")
                                onEditAndResend(pending.messageId, pending.editedText, shouldRevert)
                            }
                            is PendingTruncateAction.Regenerate -> {
                                onRegenerateMessage(pending.messageId, shouldRevert)
                            }
                        }
                        pendingTruncateAction = null
                    },
                    shape = AgyntShapes.pill,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isEdit) colors.signalAmber else colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text(if (isEdit) "Edit & resend" else "Regenerate")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onClearPendingRewindConflicts()
                        pendingTruncateAction = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    saveToMemoryText?.let { memoryText ->
        var noteTitle by rememberSaveable(memoryText) {
            mutableStateOf(MessageActionsHelper.deriveNoteTitle(memoryText))
        }
        AlertDialog(
            onDismissRequest = { saveToMemoryText = null },
            containerColor = colors.stratumRaised,
            title = {
                Text(
                    text = "Save to memory",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Append this message to MEMORY.md or create a standalone note in notes/.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    OutlinedTextField(
                        value = noteTitle,
                        onValueChange = { noteTitle = it },
                        label = { Text("Note title (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            onSaveToMemory(memoryText)
                            saveToMemoryText = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text("Append to MEMORY.md")
                    }
                    OutlinedButton(
                        onClick = {
                            onSaveAsNote(noteTitle, memoryText)
                            saveToMemoryText = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Create note in notes/", color = colors.inkPrimary)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { saveToMemoryText = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showPersonaSheet) {
        SwitchPersonaBottomSheet(
            personas = personas,
            activePersonaSlug = activePersonaSlug,
            globalEnabledGroups = enabledToolGroups,
            modelCatalog = modelCatalog,
            onDismiss = { showPersonaSheet = false },
            onSelectPersona = { selected ->
                if (selected.slug != activePersonaSlug) {
                    onSwitchPersona(selected.slug)
                }
            },
            onManageInMind = onOpenMind,
            onCreateCustomPersona = { showCreatePersonaDialog = true },
            isRemoteMode = isProjectMode || isCloudMode,
        )
    }

    if (showCreatePersonaDialog) {
        PersonaEditorDialog(
            editingPersona = null,
            initialInstructions = "",
            globalEnabledGroups = enabledToolGroups,
            externalMcpServers = externalMcpServers,
            modelCatalog = modelCatalog,
            snippets = promptSnippets,
            onSaveSnippet = onSavePromptSnippet,
            onToggleSnippetEnabled = onTogglePromptSnippetEnabled,
            onDeleteSnippet = onDeletePromptSnippet,
            onDismiss = { showCreatePersonaDialog = false },
            onSave = { displayName, slugInput, description, iconKey, defaultModelId, defaultThoughtLevel, groups, instructions, allowedMcpIds ->
                onSavePersona(
                    null,
                    displayName,
                    slugInput,
                    description,
                    iconKey,
                    defaultModelId,
                    defaultThoughtLevel,
                    groups,
                    instructions,
                    true,
                    allowedMcpIds,
                )
                showCreatePersonaDialog = false
            },
        )
    }
}

private sealed interface PendingTruncateAction {
    val messageId: String
    val truncatedCount: Int
    val discardedTurnMessageIds: List<String>
    val reversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem>
    val irreversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem>
    val hasNonGitRemoteWorkspace: Boolean
    val isCloudNonReversible: Boolean

    data class EditAndResend(
        override val messageId: String,
        val editedText: String,
        override val truncatedCount: Int,
        override val discardedTurnMessageIds: List<String> = emptyList(),
        override val reversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem> = emptyList(),
        override val irreversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem> = emptyList(),
        override val hasNonGitRemoteWorkspace: Boolean = false,
        override val isCloudNonReversible: Boolean = false,
    ) : PendingTruncateAction

    data class Regenerate(
        override val messageId: String,
        override val truncatedCount: Int,
        override val discardedTurnMessageIds: List<String> = emptyList(),
        override val reversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem> = emptyList(),
        override val irreversibleChanges: List<us.snakepit.agynt.data.ReversibleChangeItem> = emptyList(),
        override val hasNonGitRemoteWorkspace: Boolean = false,
        override val isCloudNonReversible: Boolean = false,
    ) : PendingTruncateAction
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WebCitationSourcesRow(
    citations: List<WebCitation>,
    onOpenUrl: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Sources",
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkSecondary,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(citations, key = { it.url }) { citation ->
                AccessiblePillTarget(
                    onClick = { onOpenUrl(citation.url) },
                    shape = AgyntShapes.pill,
                    containerColor = colors.stratumRaised,
                    border = BorderStroke(1.dp, colors.controlOutline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = colors.signalSky,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = citation.displayLabel(),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun openCitationInCustomTab(context: Context, url: String) {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
    val launched = runCatching {
        CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
            .launchUrl(context, uri)
        true
    }.getOrDefault(false)
    if (!launched) {
        runCatching {
            val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }
}

@Composable
private fun AssistantMessageActionRow(
    messageId: String,
    isSpeaking: Boolean,
    isStreaming: Boolean,
    versionIndex: Int = 1,
    versionCount: Int = 1,
    onCopy: () -> Unit,
    onToggleReadAloud: () -> Unit,
    onRegenerate: () -> Unit,
    onMore: () -> Unit,
    onPreviousVersion: () -> Unit = {},
    onNextVersion: () -> Unit = {},
) {
    val colors = AgyntTheme.colors
    var copied by remember(messageId) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AgyntActionChip(
                onClick = {
                    onCopy()
                    copied = true
                },
                modifier = Modifier.clip(AgyntShapes.pill),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = if (copied) "Copied message" else "Copy message",
                    tint = if (copied) colors.signalEmerald else colors.inkSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (copied) "Copied" else "Copy",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (copied) colors.signalEmerald else colors.inkSecondary,
                )
            }
            IconButton(
                onClick = onToggleReadAloud,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isSpeaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = if (isSpeaking) "Stop reading" else "Read aloud",
                    tint = if (isSpeaking) colors.signalSky else colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onRegenerate,
                enabled = !isStreaming,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Regenerate",
                    tint = if (isStreaming) colors.inkMuted else colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onMore,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "More actions",
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (versionCount > 1) {
            val canGoPrev = !isStreaming && versionIndex > 1
            val canGoNext = !isStreaming && versionIndex < versionCount
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(AgyntShapes.pill)
                    .background(colors.stratumRaised)
                    .border(
                        width = 1.dp,
                        color = colors.controlOutline.copy(alpha = 0.4f),
                        shape = AgyntShapes.pill,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onPreviousVersion,
                    enabled = canGoPrev,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = "Previous version",
                        tint = if (canGoPrev) colors.signalSky else colors.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = "$versionIndex / $versionCount",
                    style = AgyntTextStyles.monoMicro,
                    color = colors.signalSky,
                    maxLines = 1,
                    modifier = Modifier.semantics {
                        contentDescription = "Response version $versionIndex of $versionCount"
                    },
                )
                IconButton(
                    onClick = onNextVersion,
                    enabled = canGoNext,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Next version",
                        tint = if (canGoNext) colors.signalSky else colors.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageActionsBottomSheetContent(
    item: TimelineItem,
    isStreaming: Boolean,
    isSpeaking: Boolean,
    onCopy: () -> Unit,
    onQuote: () -> Unit,
    onEditAndResend: () -> Unit,
    onRegenerate: () -> Unit,
    onFork: () -> Unit,
    onSaveToMemory: () -> Unit,
    onToggleReadAloud: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "Message actions",
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .semantics { heading() },
        )
        MessageActionSheetRow(
            icon = Icons.Rounded.ContentCopy,
            label = "Copy message",
            onClick = onCopy,
        )
        MessageActionSheetRow(
            icon = Icons.Rounded.FormatQuote,
            label = "Quote to reply",
            onClick = onQuote,
        )
        if (item is TimelineItem.UserMessage) {
            MessageActionSheetRow(
                icon = Icons.Rounded.Edit,
                label = "Edit & resend",
                enabled = !isStreaming,
                onClick = onEditAndResend,
            )
        }
        if (item is TimelineItem.AssistantMessage) {
            MessageActionSheetRow(
                icon = Icons.Rounded.Refresh,
                label = "Regenerate",
                enabled = !isStreaming,
                onClick = onRegenerate,
            )
        }
        MessageActionSheetRow(
            icon = Icons.Rounded.ForkRight,
            label = "Fork to new chat",
            onClick = onFork,
        )
        MessageActionSheetRow(
            icon = Icons.Rounded.AutoAwesome,
            label = "Save to memory",
            iconTint = colors.signalSky,
            onClick = onSaveToMemory,
        )
        MessageActionSheetRow(
            icon = if (isSpeaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
            label = if (isSpeaking) "Stop reading" else "Read aloud",
            iconTint = if (isSpeaking) colors.signalSky else colors.inkSecondary,
            onClick = onToggleReadAloud,
        )
        Spacer(Modifier.height(4.dp))
        MessageActionSheetRow(
            icon = Icons.Rounded.Delete,
            label = "Delete message",
            iconTint = colors.signalCrimson,
            labelColor = colors.signalCrimson,
            enabled = !isStreaming,
            onClick = onDelete,
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MessageActionSheetRow(
    icon: ImageVector,
    label: String,
    iconTint: Color = AgyntTheme.colors.inkSecondary,
    labelColor: Color = AgyntTheme.colors.inkPrimary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    AgyntActionRow(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .alpha(if (enabled) 1f else 0.45f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DockedQuotePreviewBar(
    label: String,
    previewText: String,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(34.dp)
                .clip(AgyntShapes.pill)
                .background(colors.signalSky),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.signalSky,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = AgyntMarkdownParser.toPlainPreview(previewText, 120),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Clear quote",
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun DockedHandoffFollowUpBar(
    followUp: PendingHandoffFollowUp,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val targetLabel = if (followUp.projectTitle.isNotBlank() && followUp.projectTitle != followUp.hostLabel) {
        "${followUp.hostLabel} · ${followUp.projectTitle}"
    } else {
        followUp.hostLabel
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(30.dp)
                .clip(AgyntShapes.pill)
                .background(colors.signalSky),
        )
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.inkSecondary)) {
                    append("Following up on ")
                }
                withStyle(SpanStyle(color = colors.inkPrimary, fontWeight = FontWeight.Medium)) {
                    append(targetLabel)
                }
            },
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Clear handoff follow-up",
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

internal fun formatQueuedPromptBarSummary(
    queuedPrompts: List<QueuedPromptRecord>,
    nowMs: Long = System.currentTimeMillis(),
): Pair<String, String?> {
    val count = queuedPrompts.size
    val earliest = queuedPrompts.minByOrNull { it.scheduledForMs }
    val countdown = earliest?.scheduledForIso?.let { AgyQuotaParser.formatShortCountdown(it, nowMs) }
        ?: earliest?.scheduledForMs?.let { ms ->
            val remainingMs = (ms - nowMs).coerceAtLeast(0L)
            val totalMinutes = (remainingMs / 60_000L).coerceAtLeast(1L)
            val hours = totalMinutes / 60L
            val mins = totalMinutes % 60L
            when {
                hours > 0L && mins > 0L -> "${hours}h ${mins}m"
                hours > 0L -> "${hours}h"
                else -> "${mins}m"
            }
        }
    return "$count queued" to countdown
}

@Composable
internal fun QueuedPromptBar(
    queuedPrompts: List<QueuedPromptRecord>,
    onClick: () -> Unit,
    nowMs: Long = System.currentTimeMillis(),
) {
    val colors = AgyntTheme.colors
    val (countLabel, countdown) = remember(queuedPrompts, nowMs) {
        formatQueuedPromptBarSummary(queuedPrompts, nowMs)
    }
    AgyntActionRow(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        minHeight = 48.dp,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Schedule,
            contentDescription = null,
            tint = colors.signalAmber,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.inkPrimary)) {
                    append(countLabel)
                }
                if (countdown != null) {
                    withStyle(SpanStyle(color = colors.inkSecondary)) {
                        append(" · Resets in ")
                    }
                    withStyle(SpanStyle(color = colors.signalAmber, fontWeight = FontWeight.Medium)) {
                        append(countdown)
                    }
                } else {
                    withStyle(SpanStyle(color = colors.inkSecondary)) {
                        append(" · Waiting for reset")
                    }
                }
            },
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueuedPromptsSheet(
    queuedPrompts: List<QueuedPromptRecord>,
    onRunNow: (String) -> Unit,
    onEditInComposer: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDismiss: () -> Unit,
    nowMs: Long = System.currentTimeMillis(),
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        contentColor = colors.inkPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Queued prompts (${queuedPrompts.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close queued prompts",
                        tint = colors.inkSecondary,
                    )
                }
            }

            queuedPrompts.forEach { prompt ->
                val bucketName = QuotaBucketFamily.fromStorage(prompt.targetBucket)?.displayName ?: prompt.targetBucket
                val countdown = AgyQuotaParser.formatFriendlyReset(prompt.scheduledForIso, nowMs)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardRow)
                        .background(colors.stratumRaised)
                        .border(1.dp, colors.hairline, AgyntShapes.cardRow)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "$bucketName · $countdown",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalAmber,
                    )
                    Text(
                        text = prompt.promptText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onRunNow(prompt.promptId) },
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text("Run now", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onEditInComposer(prompt.promptId) },
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.hairline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = colors.stratumElevated,
                                contentColor = colors.inkPrimary,
                            ),
                        ) {
                            Text("Edit in composer", maxLines = 1)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = { onCancel(prompt.promptId) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Cancel", color = colors.signalCrimson)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineEditBanner(
    truncatesLaterTurns: Boolean,
    onCancel: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.signalAmberDim)
            .border(1.dp, colors.signalAmber, AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = null,
            tint = colors.signalAmber,
            modifier = Modifier.size(18.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = "Editing message",
                style = MaterialTheme.typography.labelLarge,
                color = colors.signalAmber,
            )
            if (truncatesLaterTurns) {
                Text(
                    text = "Resending will replace later turns",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }
        IconButton(
            onClick = onCancel,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Cancel edit",
                tint = colors.inkPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ChatComposerBar(
    draftText: String,
    stagedAttachments: List<ComposerAttachment> = emptyList(),
    composerNotice: String? = null,
    skills: List<SkillEntry> = emptyList(),
    stackedSkills: List<SkillEntry> = emptyList(),
    availableCommands: List<AvailableCommand> = emptyList(),
    promptSnippets: List<PromptSnippetRecord> = emptyList(),
    activePersonaSlug: String = "agynt",
    isProjectMode: Boolean = false,
    isCloudMode: Boolean = false,
    isStreaming: Boolean,
    voiceActive: Boolean,
    isDictating: Boolean = false,
    isEditing: Boolean = false,
    isOffline: Boolean = false,
    hasQueuedPrompts: Boolean = false,
    onDraftChange: (String) -> Unit,
    onSendPrompt: (String) -> Unit,
    onCancelTurn: () -> Unit,
    onStartVoiceMode: () -> Unit,
    onStopVoiceMode: () -> Unit,
    onStartDictation: () -> Unit = {},
    onStopDictation: () -> Unit = {},
    onStageAttachmentUris: (List<Uri>) -> Unit = {},
    onRemoveStagedAttachment: (String) -> Unit = {},
    onClearComposerNotice: () -> Unit = {},
    onCreateQuickNote: (String, String, (Boolean, String?) -> Unit) -> Unit = { _, _, onResult -> onResult(true, null) },
    onOpenRemoteFilePicker: () -> Unit = {},
    onAddStackedSkill: (SkillEntry) -> Unit = {},
    onRemoveStackedSkill: (String) -> Unit = {},
    onTogglePromptSnippetEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onOpenMind: () -> Unit = {},
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var showComposerSheet by rememberSaveable { mutableStateOf(false) }
    var showQuickNoteDialog by rememberSaveable { mutableStateOf(false) }
    var manualSlashPickerOpen by rememberSaveable { mutableStateOf(false) }
    var quickNoteTitle by rememberSaveable { mutableStateOf("") }
    var quickNoteBody by rememberSaveable { mutableStateOf("") }
    var quickNoteError by rememberSaveable { mutableStateOf<String?>(null) }
    var quickNoteSaving by remember { mutableStateOf(false) }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var localComposerNotice by remember { mutableStateOf<String?>(null) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) onStageAttachmentUris(uris)
    }
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onStageAttachmentUris(uris)
    }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val capturedPath = pendingCameraPath
        pendingCameraPath = null
        if (capturedPath != null) {
            val file = File(capturedPath)
            if (success && file.isFile) {
                runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file,
                    )
                }.onSuccess { uri ->
                    onStageAttachmentUris(listOf(uri))
                }.onFailure { err ->
                    runCatching { file.delete() }
                    localComposerNotice = err.message ?: "Could not access captured photo."
                }
            } else {
                runCatching { file.delete() }
            }
        }
    }

    val launchCameraCapture: () -> Unit = {
        try {
            val cameraDir = File(context.cacheDir, "camera").apply { mkdirs() }
            val photoFile = File(cameraDir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile,
            )
            pendingCameraPath = photoFile.absolutePath
            cameraLauncher.launch(uri)
        } catch (_: ActivityNotFoundException) {
            pendingCameraPath?.let { runCatching { File(it).delete() } }
            pendingCameraPath = null
            localComposerNotice = "No camera app is available on this device."
        } catch (err: Throwable) {
            pendingCameraPath?.let { runCatching { File(it).delete() } }
            pendingCameraPath = null
            localComposerNotice = err.message ?: "Could not launch camera."
        }
    }

    val isRemoteSkillMode = isProjectMode || isCloudMode
    val slashQuery = remember(draftText, isEditing) {
        if (isEditing) null else SlashPromptBuilder.extractSlashQuery(draftText)
    }
    val showSlashPicker = !isEditing && (slashQuery != null || manualSlashPickerOpen)
    val scopedSnippets = remember(promptSnippets, activePersonaSlug) {
        promptSnippets.filter { it.personaSlug == null || it.personaSlug == activePersonaSlug }
    }
    val quickPhraseSnippets = remember(scopedSnippets) {
        scopedSnippets.filter { it.kind == PromptSnippetKind.QUICK_PHRASE }
    }
    val instructionCardSnippets = remember(scopedSnippets) {
        scopedSnippets.filter { it.kind == PromptSnippetKind.INSTRUCTION_CARD }
    }
    val slashPickerItems = remember(
        skills,
        availableCommands,
        quickPhraseSnippets,
        instructionCardSnippets,
        slashQuery,
        showSlashPicker,
    ) {
        if (!showSlashPicker) {
            emptyList()
        } else {
            SlashPromptBuilder.filterItems(
                skills = skills,
                commands = availableCommands,
                query = slashQuery.orEmpty(),
                includeLocalSkills = true,
                quickPhrases = quickPhraseSnippets,
                instructionCards = instructionCardSnippets,
            )
        }
    }
    val activeStackedSkills = if (!isEditing) stackedSkills else emptyList()
    val visibleAttachments = if (isEditing) emptyList() else stagedAttachments
    val canSend = if (isEditing) {
        draftText.isNotBlank()
    } else {
        draftText.isNotBlank() || visibleAttachments.isNotEmpty() || activeStackedSkills.isNotEmpty()
    }
    val displayedNotice = composerNotice ?: localComposerNotice

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        displayedNotice?.let { notice ->
            ComposerNoticeBanner(
                message = notice,
                onDismiss = {
                    localComposerNotice = null
                    onClearComposerNotice()
                },
            )
        }

        AnimatedVisibility(visible = showSlashPicker) {
            DockedSlashPickerPanel(
                items = slashPickerItems,
                stackedCount = activeStackedSkills.size,
                maxStacked = SlashPromptBuilder.MAX_STACKED_SKILLS,
                showManage = true,
                onManageClick = {
                    manualSlashPickerOpen = false
                    onOpenMind()
                },
                onSelectItem = { item ->
                    when (item) {
                        is SlashPickerItem.Skill -> {
                            onAddStackedSkill(item.entry)
                            if (slashQuery != null) {
                                onDraftChange("")
                            }
                            manualSlashPickerOpen = false
                        }
                        is SlashPickerItem.Command -> {
                            onDraftChange("${item.slashLabel} ")
                            manualSlashPickerOpen = false
                        }
                        is SlashPickerItem.QuickPhrase -> {
                            val expanded = SlashPromptBuilder.expandQuickPhrase(
                                currentDraft = draftText,
                                phraseContent = item.snippet.content,
                                hadSlashQuery = slashQuery != null,
                            )
                            onDraftChange(expanded)
                            manualSlashPickerOpen = false
                        }
                        is SlashPickerItem.InstructionCard -> {
                            onTogglePromptSnippetEnabled(item.snippet.snippetId, !item.isActive)
                            if (slashQuery != null) {
                                onDraftChange("")
                            }
                        }
                    }
                },
            )
        }

        if (activeStackedSkills.isNotEmpty()) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                activeStackedSkills.forEach { skill ->
                    AgyntActionChip(
                        onClick = { onRemoveStackedSkill(skill.slug) },
                        contentDescription = "Remove skill /${skill.slug}",
                        modifier = Modifier
                            .clip(AgyntShapes.pill)
                            .background(colors.signalSkyDim)
                            .border(1.dp, colors.signalSky.copy(alpha = 0.35f), AgyntShapes.pill),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "/${skill.slug}",
                            style = AgyntTextStyles.monoCode,
                            color = colors.signalSky,
                        )
                        Text(
                            text = "×",
                            style = AgyntTextStyles.monoCode,
                            color = colors.signalSky,
                        )
                    }
                }
            }
            if (isRemoteSkillMode) {
                Text(
                    text = InlineSkillCompiler.formatBudgetCaption(activeStackedSkills),
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.dock)
                .background(colors.stratumBase)
                .border(
                    1.dp,
                    if (isEditing) colors.signalAmber else colors.hairline,
                    AgyntShapes.dock,
                )
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (visibleAttachments.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleAttachments, key = { it.id }) { attachment ->
                        StagedAttachmentChip(
                            attachment = attachment,
                            onRemove = { onRemoveStagedAttachment(attachment.id) },
                        )
                    }
                }
            }

            if (isDictating) {
                InlineDictationIndicator()
            }

            val placeholderText = when {
                isEditing -> stringResource(R.string.composer_placeholder_edit)
                isDictating -> stringResource(R.string.composer_placeholder_dictating)
                isOffline && hasQueuedPrompts -> stringResource(R.string.composer_placeholder_offline_another)
                isOffline -> stringResource(R.string.composer_placeholder_offline)
                else -> stringResource(R.string.composer_placeholder_default)
            }
            val addContentDesc = stringResource(R.string.composer_attachments_actions)
            val dictateContentDesc = stringResource(
                if (isDictating) R.string.composer_stop_dictation else R.string.composer_dictate,
            )
            val voiceContentDesc = stringResource(
                if (voiceActive) R.string.composer_stop_voice else R.string.composer_start_voice,
            )
            val stopContentDesc = stringResource(R.string.composer_stop)
            val sendContentDesc = stringResource(
                if (isEditing) R.string.composer_save_and_resend else R.string.composer_send,
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val layoutMode = resolveComposerLayoutMode(maxWidth.value)

                @Composable
                fun ComposerInputField(modifier: Modifier) {
                    Box(
                        modifier = modifier
                            .heightIn(min = 48.dp, max = 140.dp)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draftText.isEmpty()) {
                            Text(
                                text = placeholderText,
                                style = AgyntTextStyles.bodyProse,
                                color = colors.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = draftText,
                            onValueChange = onDraftChange,
                            textStyle = AgyntTextStyles.bodyProse.copy(color = colors.inkPrimary),
                            cursorBrush = SolidColor(colors.signalSky),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                @Composable
                fun AddActionButton() {
                    ComposerCircleButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = addContentDesc,
                        tint = if (!isEditing && !isCloudMode) colors.signalSky else colors.inkMuted,
                        containerColor = if (!isEditing && !isCloudMode) colors.signalSkyDim else colors.stratumRaised,
                        borderColor = if (!isEditing && !isCloudMode) colors.signalSky.copy(alpha = 0.45f) else null,
                        enabled = !isEditing,
                        onClick = { showComposerSheet = true },
                    )
                }

                @Composable
                fun TrailingActionButtons() {
                    ComposerCircleButton(
                        icon = Icons.Rounded.Mic,
                        contentDescription = dictateContentDesc,
                        tint = if (isDictating) colors.signalCrimson else colors.inkSecondary,
                        containerColor = if (isDictating) colors.signalCrimsonDim else Color.Transparent,
                        onClick = {
                            if (isDictating) onStopDictation() else onStartDictation()
                        },
                    )
                    if (!isEditing) {
                        ComposerCircleButton(
                            icon = Icons.Rounded.GraphicEq,
                            contentDescription = voiceContentDesc,
                            tint = colors.signalViolet,
                            containerColor = if (voiceActive) colors.signalVioletDim else Color.Transparent,
                            onClick = {
                                if (voiceActive) onStopVoiceMode() else onStartVoiceMode()
                            },
                        )
                    }
                    if (isStreaming) {
                        ComposerCircleButton(
                            icon = Icons.Rounded.Stop,
                            contentDescription = stopContentDesc,
                            tint = colors.signalCrimson,
                            containerColor = colors.signalCrimsonDim,
                            onClick = onCancelTurn,
                        )
                    } else if (isOffline && !isEditing) {
                        OfflineQueueActionPill(
                            enabled = canSend,
                            onClick = {
                                if (canSend) {
                                    manualSlashPickerOpen = false
                                    onSendPrompt(draftText.trim())
                                }
                            },
                        )
                    } else {
                        ComposerCircleButton(
                            icon = if (isEditing) Icons.Rounded.Check else Icons.Rounded.ArrowUpward,
                            contentDescription = sendContentDesc,
                            tint = if (canSend) colors.inkInverse else colors.inkMuted,
                            containerColor = when {
                                !canSend -> colors.stratumRaised
                                isEditing -> colors.signalAmber
                                else -> colors.signalSky
                            },
                            enabled = canSend,
                            onClick = {
                                if (canSend) {
                                    manualSlashPickerOpen = false
                                    onSendPrompt(draftText.trim())
                                }
                            },
                        )
                    }
                }

                if (layoutMode == ComposerLayoutMode.TWO_ROW) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ComposerInputField(modifier = Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            AddActionButton()
                            Spacer(Modifier.weight(1f))
                            TrailingActionButtons()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AddActionButton()
                        ComposerInputField(modifier = Modifier.weight(1f))
                        TrailingActionButtons()
                    }
                }
            }
        }
    }

    if (showComposerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showComposerSheet = false },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            ComposerActionsSheet(
                isProjectMode = isProjectMode,
                availableCommands = availableCommands,
                onCamera = {
                    showComposerSheet = false
                    launchCameraCapture()
                },
                onPhotos = {
                    showComposerSheet = false
                    try {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    } catch (_: ActivityNotFoundException) {
                        localComposerNotice = "No photo picker is available on this device."
                    }
                },
                onFiles = {
                    showComposerSheet = false
                    try {
                        filePickerLauncher.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        localComposerNotice = "No file picker is available on this device."
                    }
                },
                onQuickNote = {
                    showComposerSheet = false
                    quickNoteError = null
                    showQuickNoteDialog = true
                },
                onSlashCommands = {
                    showComposerSheet = false
                    manualSlashPickerOpen = true
                },
                onProjectAtFile = {
                    showComposerSheet = false
                    onOpenRemoteFilePicker()
                },
            )
        }
    }

    if (showQuickNoteDialog) {
        val quickNoteSaveFailedText = stringResource(R.string.quick_note_save_failed)
        AlertDialog(
            onDismissRequest = { if (!quickNoteSaving) showQuickNoteDialog = false },
            containerColor = colors.stratumBase,
            title = { Text(stringResource(R.string.quick_note_title), color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = quickNoteTitle,
                        onValueChange = {
                            quickNoteTitle = it
                            quickNoteError = null
                        },
                        label = { Text(stringResource(R.string.quick_note_field_title)) },
                        placeholder = { Text(stringResource(R.string.quick_note_placeholder_title)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = quickNoteBody,
                        onValueChange = {
                            quickNoteBody = it
                            quickNoteError = null
                        },
                        label = { Text(stringResource(R.string.quick_note_field_body)) },
                        placeholder = { Text(stringResource(R.string.quick_note_placeholder_body)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    quickNoteError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        quickNoteSaving = true
                        quickNoteError = null
                        onCreateQuickNote(quickNoteTitle, quickNoteBody) { ok, err ->
                            quickNoteSaving = false
                            if (ok) {
                                quickNoteTitle = ""
                                quickNoteBody = ""
                                quickNoteError = null
                                showQuickNoteDialog = false
                            } else {
                                quickNoteError = err ?: quickNoteSaveFailedText
                            }
                        }
                    },
                    enabled = !quickNoteSaving && quickNoteBody.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (quickNoteSaving) R.string.action_saving else R.string.quick_note_save_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showQuickNoteDialog = false },
                    enabled = !quickNoteSaving,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

}

internal enum class HandoffStatusTone {
    COMPLETED,
    NEEDS_APPROVAL,
    ERROR,
    RUNNING,
    EVICTED,
    DISCONNECTED,
    STARTING,
}

internal data class HandoffCardStatusPresentation(
    val label: String,
    val tone: HandoffStatusTone,
    val needsReconnect: Boolean,
    val defaultRecoveryMessage: String? = null,
)

internal fun resolveHandoffCardStatus(status: String): HandoffCardStatusPresentation {
    val statusLower = status.trim().lowercase()
    return when {
        statusLower == "completed" -> HandoffCardStatusPresentation(
            label = "Completed",
            tone = HandoffStatusTone.COMPLETED,
            needsReconnect = false,
        )
        statusLower == "needs approval" -> HandoffCardStatusPresentation(
            label = "Needs approval",
            tone = HandoffStatusTone.NEEDS_APPROVAL,
            needsReconnect = false,
        )
        statusLower == "error" -> HandoffCardStatusPresentation(
            label = "Error",
            tone = HandoffStatusTone.ERROR,
            needsReconnect = false,
        )
        statusLower == "running (detached)" || (statusLower.startsWith("running") && "detached" in statusLower) ->
            HandoffCardStatusPresentation(
                label = "Running · Detached",
                tone = HandoffStatusTone.RUNNING,
                needsReconnect = false,
            )
        statusLower.startsWith("running") -> HandoffCardStatusPresentation(
            label = "Running",
            tone = HandoffStatusTone.RUNNING,
            needsReconnect = false,
        )
        statusLower == "evicted" -> HandoffCardStatusPresentation(
            label = "Evicted",
            tone = HandoffStatusTone.EVICTED,
            needsReconnect = true,
            defaultRecoveryMessage = "Session evicted to free pool capacity. Reconnect to check status or resume.",
        )
        statusLower == "disconnected" -> HandoffCardStatusPresentation(
            label = "Disconnected",
            tone = HandoffStatusTone.DISCONNECTED,
            needsReconnect = true,
            defaultRecoveryMessage = "Remote session disconnected. Reconnect to check status or resume.",
        )
        else -> HandoffCardStatusPresentation(
            label = "Starting",
            tone = HandoffStatusTone.STARTING,
            needsReconnect = false,
        )
    }
}

@Composable
internal fun HandoffLinkCard(
    card: TimelineItem.HandoffCard,
    onOpen: () -> Unit,
    onReconnect: () -> Unit = onOpen,
    onFollowUp: () -> Unit = {},
    onResolveApproval: (String, PermissionDecision) -> Unit = { _, _ -> },
) {
    val colors = AgyntTheme.colors
    val isCloud = card.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
    val accentColor = if (isCloud) colors.signalViolet else colors.signalEmerald
    val headerPrefix = if (isCloud) "Cloud Agent" else "Project handoff"
    val pathDisplay = if (isCloud && !card.workspacePath.startsWith("cloud://")) {
        "cloud://${card.workspacePath}"
    } else {
        card.workspacePath
    }

    val statusPresentation = resolveHandoffCardStatus(card.status)
    val statusLabel = statusPresentation.label
    val statusTextColor = when (statusPresentation.tone) {
        HandoffStatusTone.COMPLETED -> colors.signalEmerald
        HandoffStatusTone.NEEDS_APPROVAL, HandoffStatusTone.EVICTED -> colors.signalAmber
        HandoffStatusTone.ERROR -> colors.signalCrimson
        HandoffStatusTone.RUNNING -> colors.signalSky
        HandoffStatusTone.DISCONNECTED, HandoffStatusTone.STARTING -> colors.inkSecondary
    }
    val statusBgColor = when (statusPresentation.tone) {
        HandoffStatusTone.COMPLETED -> colors.signalEmeraldDim.copy(alpha = 0.7f)
        HandoffStatusTone.NEEDS_APPROVAL, HandoffStatusTone.EVICTED -> colors.signalAmberDim.copy(alpha = 0.7f)
        HandoffStatusTone.ERROR -> colors.signalCrimsonDim.copy(alpha = 0.7f)
        HandoffStatusTone.RUNNING -> colors.signalSkyDim.copy(alpha = 0.7f)
        HandoffStatusTone.DISCONNECTED, HandoffStatusTone.STARTING -> colors.stratumElevated
    }
    val statusBorderColor = when (statusPresentation.tone) {
        HandoffStatusTone.COMPLETED -> colors.signalEmerald.copy(alpha = 0.45f)
        HandoffStatusTone.NEEDS_APPROVAL, HandoffStatusTone.EVICTED -> colors.signalAmber.copy(alpha = 0.45f)
        HandoffStatusTone.ERROR -> colors.signalCrimson.copy(alpha = 0.45f)
        HandoffStatusTone.RUNNING -> colors.signalSky.copy(alpha = 0.45f)
        HandoffStatusTone.DISCONNECTED, HandoffStatusTone.STARTING -> colors.hairline
    }

    val showInlineApproval = statusPresentation.tone == HandoffStatusTone.NEEDS_APPROVAL && !card.pendingApprovalId.isNullOrBlank()
    val bodyText = when {
        statusPresentation.needsReconnect ->
            card.errorMessage?.takeIf { it.isNotBlank() } ?: statusPresentation.defaultRecoveryMessage.orEmpty()
        statusPresentation.tone == HandoffStatusTone.ERROR && !card.errorMessage.isNullOrBlank() -> card.errorMessage
        !card.outcomeSummary.isNullOrBlank() -> {
            if (card.changedFilesCount > 0) {
                val fileWord = if (card.changedFilesCount == 1) "file" else "files"
                "${card.outcomeSummary} · ${card.changedFilesCount} $fileWord changed"
            } else {
                card.outcomeSummary
            }
        }
        else -> card.promptPreview
    }
    val bodyTextColor = when (statusPresentation.tone) {
        HandoffStatusTone.ERROR -> colors.signalCrimson
        HandoffStatusTone.EVICTED -> colors.signalAmber
        HandoffStatusTone.DISCONNECTED -> colors.inkSecondary
        else -> colors.inkPrimary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, accentColor.copy(alpha = 0.35f), AgyntShapes.cardRow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Text(
                text = "$headerPrefix · ${card.hostLabel}",
                style = MaterialTheme.typography.titleSmall,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(AgyntShapes.pill)
                    .background(statusBgColor)
                    .border(1.dp, statusBorderColor, AgyntShapes.pill)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusTextColor,
                    maxLines = 1,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.Terminal,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = pathDisplay,
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (bodyText.isNotBlank()) {
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = bodyTextColor,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val pendingReqId = card.pendingApprovalId
        if (showInlineApproval && !pendingReqId.isNullOrBlank()) {
            val reqId = pendingReqId
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardRow)
                    .background(colors.signalAmberDim.copy(alpha = 0.45f))
                    .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), AgyntShapes.cardRow)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = card.pendingApprovalTitle?.takeIf { it.isNotBlank() } ?: "Approval required",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalAmber,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onResolveApproval(reqId, PermissionDecision.ALLOW_ONCE) },
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalAmber,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text("Approve", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onResolveApproval(reqId, PermissionDecision.ALLOW_ALWAYS) },
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, colors.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.stratumElevated,
                            contentColor = colors.inkPrimary,
                        ),
                    ) {
                        Text("Always", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onResolveApproval(reqId, PermissionDecision.DENY) },
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, colors.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.stratumElevated,
                            contentColor = colors.inkPrimary,
                        ),
                    ) {
                        Text("Deny", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onOpen,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Open", color = accentColor)
                    }
                }
            }
        } else if (statusPresentation.needsReconnect) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onReconnect,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalAmber,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Reconnect")
                }
                OutlinedButton(
                    onClick = onOpen,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    border = BorderStroke(1.dp, colors.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumElevated,
                        contentColor = colors.inkPrimary,
                    ),
                ) {
                    Text("Open Project")
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onOpen,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Open Project")
                }
                OutlinedButton(
                    onClick = onFollowUp,
                    shape = AgyntShapes.pill,
                    modifier = Modifier.heightIn(min = 48.dp),
                    border = BorderStroke(1.dp, colors.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumElevated,
                        contentColor = colors.inkPrimary,
                    ),
                ) {
                    Text("Follow up")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrchestrationBatchCard(
    batchId: String,
    cards: List<TimelineItem.HandoffCard>,
    batchRecord: OrchestrationBatchRecord?,
    onOpenHost: (String) -> Unit,
    onFollowUp: (TimelineItem.HandoffCard) -> Unit,
    onResolveApproval: (String, String, PermissionDecision) -> Unit,
    onToggleAutoSynthesize: (String, Boolean) -> Unit,
    onSynthesizeNow: (String) -> Unit,
    onUndoBatch: (String) -> Unit = {},
) {
    val colors = AgyntTheme.colors
    val hostWord = if (cards.size == 1) "host" else "hosts"
    val autoSynthesize = batchRecord?.autoSynthesize ?: true
    val batchStatus = batchRecord?.status ?: OrchestrationBatchRecord.STATUS_RUNNING
    val isSynthesizing = batchStatus == OrchestrationBatchRecord.STATUS_SYNTHESIZING
    val isSynthesized = batchStatus == OrchestrationBatchRecord.STATUS_SYNTHESIZED ||
        batchRecord?.synthesisTriggered == true && !isSynthesizing && !batchRecord.synthesizedMessageId.isNullOrBlank()
    val hasCompletedAny = cards.any { it.status.lowercase(Locale.US) in setOf("completed", "error") }
    val allTerminal = cards.isNotEmpty() && cards.all { it.status.lowercase(Locale.US) in setOf("completed", "error") }
    val tasksByConversationId = remember(batchRecord) {
        batchRecord?.tasks?.associateBy { it.childConversationId }.orEmpty()
    }
    val undoableSshTasks = remember(batchRecord) {
        batchRecord?.tasks.orEmpty().filter { task ->
            task.targetType == TimelineItem.HandoffCard.TARGET_REMOTE_SSH &&
                !task.preTreeOid.isNullOrBlank() &&
                task.status in setOf(
                    OrchestrationBatchTaskRecord.STATUS_COMPLETED,
                    OrchestrationBatchTaskRecord.STATUS_ERROR,
                ) &&
                task.rollbackStatus != OrchestrationBatchTaskRecord.ROLLBACK_REVERTED &&
                task.rollbackStatus != OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED
        }
    }
    val isBatchReverting = remember(batchRecord) {
        batchRecord?.tasks.orEmpty().any {
            it.rollbackStatus == OrchestrationBatchTaskRecord.ROLLBACK_REVERTING
        }
    }
    var showUndoBatchConfirm by remember(batchId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow),
    ) {
        // Header row: "Orchestration Batch · N hosts" + inline "Auto-synthesize" toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Orchestration Batch · ${cards.size} $hostWord",
                style = MaterialTheme.typography.titleSmall,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = autoSynthesize,
                        role = Role.Switch,
                        onValueChange = { enabled -> onToggleAutoSynthesize(batchId, enabled) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Auto-synthesize",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                    maxLines = 1,
                )
                Switch(
                    checked = autoSynthesize,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalEmerald,
                        uncheckedThumbColor = colors.inkSecondary,
                        uncheckedTrackColor = colors.stratumElevated,
                        uncheckedBorderColor = colors.hairline,
                    ),
                )
            }
        }

        // Per-host rows
        cards.forEach { card ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.hairline),
            )
            val isCloud = card.targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
            val accentColor = if (isCloud) colors.signalViolet else colors.signalEmerald
            val accentDim = if (isCloud) colors.signalVioletDim else colors.signalEmeraldDim
            val pathDisplay = if (isCloud && !card.workspacePath.startsWith("cloud://")) {
                "cloud://${card.workspacePath}"
            } else {
                card.workspacePath
            }
            val statusLower = card.status.lowercase(Locale.US)
            val statusLabel = when (statusLower) {
                "completed" -> "Completed"
                "needs approval" -> "Needs approval"
                "error" -> "Error"
                "running" -> "Running"
                else -> "Starting"
            }
            val statusTextColor = when (statusLower) {
                "completed" -> colors.signalEmerald
                "needs approval" -> colors.signalAmber
                "error" -> colors.signalCrimson
                "running" -> colors.signalSky
                else -> colors.inkSecondary
            }
            val statusBgColor = when (statusLower) {
                "completed" -> colors.signalEmeraldDim.copy(alpha = 0.7f)
                "needs approval" -> colors.signalAmberDim.copy(alpha = 0.7f)
                "error" -> colors.signalCrimsonDim.copy(alpha = 0.7f)
                "running" -> colors.signalSkyDim.copy(alpha = 0.7f)
                else -> colors.stratumElevated
            }
            val statusBorderColor = when (statusLower) {
                "completed" -> colors.signalEmerald.copy(alpha = 0.45f)
                "needs approval" -> colors.signalAmber.copy(alpha = 0.45f)
                "error" -> colors.signalCrimson.copy(alpha = 0.45f)
                "running" -> colors.signalSky.copy(alpha = 0.45f)
                else -> colors.hairline
            }
            val detailText = when {
                statusLower == "error" && !card.errorMessage.isNullOrBlank() -> card.errorMessage
                !card.outcomeSummary.isNullOrBlank() -> {
                    if (card.changedFilesCount > 0) {
                        val fileWord = if (card.changedFilesCount == 1) "file" else "files"
                        "${card.outcomeSummary} · ${card.changedFilesCount} $fileWord changed"
                    } else {
                        card.outcomeSummary
                    }
                }
                else -> card.promptPreview
            }
            val showInlineApproval = statusLower == "needs approval" && !card.pendingApprovalId.isNullOrBlank()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onOpenHost(card.targetConversationId) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(AgyntShapes.compactRow)
                            .background(accentDim.copy(alpha = 0.65f))
                            .border(1.dp, accentColor.copy(alpha = 0.35f), AgyntShapes.compactRow),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.Terminal,
                            contentDescription = if (isCloud) "Cloud Agent" else "SSH Host",
                            tint = accentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = card.hostLabel,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(AgyntShapes.pill)
                                    .background(statusBgColor)
                                    .border(1.dp, statusBorderColor, AgyntShapes.pill)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusTextColor,
                                    maxLines = 1,
                                )
                            }
                        }
                        if (pathDisplay.isNotBlank()) {
                            Text(
                                text = pathDisplay,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (detailText.isNotBlank()) {
                            Text(
                                text = detailText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (statusLower == "error") colors.signalCrimson else colors.inkSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val taskRecord = tasksByConversationId[card.targetConversationId]
                        val rollbackStatus = taskRecord?.rollbackStatus
                        if (!rollbackStatus.isNullOrBlank()) {
                            val (rbLabel, rbColor) = when (rollbackStatus) {
                                OrchestrationBatchTaskRecord.ROLLBACK_REVERTING -> "Reverting…" to colors.signalSky
                                OrchestrationBatchTaskRecord.ROLLBACK_REVERTED -> "Reverted" to colors.signalEmerald
                                OrchestrationBatchTaskRecord.ROLLBACK_PARTIAL -> "Partially reverted" to colors.signalAmber
                                OrchestrationBatchTaskRecord.ROLLBACK_SKIPPED -> "Rollback skipped" to colors.signalAmber
                                OrchestrationBatchTaskRecord.ROLLBACK_FAILED -> "Rollback failed" to colors.signalCrimson
                                else -> rollbackStatus to colors.inkSecondary
                            }
                            val rbSummary = taskRecord.rollbackDetail?.takeIf { it.isNotBlank() }?.let {
                                "$rbLabel · $it"
                            } ?: rbLabel
                            Text(
                                text = rbSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = rbColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                val pendingReqId = card.pendingApprovalId
                if (showInlineApproval && !pendingReqId.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onResolveApproval(card.targetConversationId, pendingReqId, PermissionDecision.ALLOW_ONCE) },
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 40.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalAmber,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text("Approve", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onResolveApproval(card.targetConversationId, pendingReqId, PermissionDecision.DENY) },
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 40.dp),
                            border = BorderStroke(1.dp, colors.hairline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = colors.stratumElevated,
                                contentColor = colors.inkPrimary,
                            ),
                        ) {
                            Text("Deny", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // Footer actions
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.hairline),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (cards.isNotEmpty()) {
                TextButton(
                    onClick = { onOpenHost(cards.first().targetConversationId) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Inspect hosts",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
            if (isSynthesizing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.signalEmerald,
                        trackColor = colors.signalEmeraldDim,
                    )
                    Text(
                        text = "Synthesizing…",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalEmerald,
                    )
                }
            } else if (!isSynthesized) {
                TextButton(
                    onClick = { onSynthesizeNow(batchId) },
                    enabled = hasCompletedAny || !allTerminal,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Synthesize now",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalEmerald,
                    )
                }
            }
            if (isBatchReverting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.signalAmber,
                        trackColor = colors.signalAmberDim,
                    )
                    Text(
                        text = "Reverting batch…",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
            } else if (undoableSshTasks.isNotEmpty()) {
                TextButton(
                    onClick = { showUndoBatchConfirm = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Undo batch",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
            }
            if (cards.isNotEmpty()) {
                TextButton(
                    onClick = { onFollowUp(cards.last()) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Run follow-up",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
    }

    if (showUndoBatchConfirm) {
        val hostNames = undoableSshTasks.joinToString(", ") { it.hostLabel }
        AlertDialog(
            onDismissRequest = { showUndoBatchConfirm = false },
            containerColor = colors.stratumRaised,
            title = {
                Text(
                    text = "Undo orchestration batch?",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
            },
            text = {
                Text(
                    text = "This will revert SSH workspace changes on $hostNames in reverse order. Any files edited externally after the batch finished will be skipped.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUndoBatchConfirm = false
                        onUndoBatch(batchId)
                    },
                    shape = AgyntShapes.pill,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalAmber,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Undo batch")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showUndoBatchConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun ModelOptionsSheet(
    options: List<ConfigOption>,
    onSelect: (String, String) -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.chat_menu_model),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPrimary,
            modifier = Modifier.semantics { heading() },
        )
        if (options.isEmpty()) {
            Text(
                text = "Send a message first to start the assistant and load available options.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
        } else {
            options.forEach { opt ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = opt.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        opt.options.chunked(2).forEach { rowChoices ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowChoices.forEach { choice ->
                                    FilterChip(
                                        selected = opt.currentValue == choice.value,
                                        onClick = { onSelect(opt.id, choice.value) },
                                        label = { Text(choice.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                    )
                                }
                                if (rowChoices.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatUserBubble(
    messageId: String = "",
    text: String,
    attachments: List<ComposerAttachment> = emptyList(),
    highlightTerms: List<String> = emptyList(),
    onCopy: (() -> Unit)? = null,
    onLongPress: () -> Unit = {},
) {
    val colors = AgyntTheme.colors
    var copied by remember(messageId, text) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(AgyntShapes.userBubble)
                .background(colors.stratumUser)
                .combinedClickable(
                    onClick = {},
                    onLongClickLabel = "Message actions",
                    onLongClick = onLongPress,
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (attachments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    attachments.forEach { att ->
                        UserBubbleAttachmentBadge(att)
                    }
                }
            }
            if (text.isNotBlank()) {
                Text(
                    text = ChatFindEngine.buildHighlightedText(
                        text = text,
                        terms = highlightTerms,
                        highlightInk = colors.signalSky,
                        highlightBg = colors.signalSkyDim,
                    ),
                    style = AgyntTextStyles.bodyProse,
                    color = colors.inkPrimary,
                )
            }
        }
        if (text.isNotBlank() && onCopy != null) {
            AgyntActionChip(
                onClick = {
                    onCopy()
                    copied = true
                },
                modifier = Modifier.clip(AgyntShapes.pill),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) colors.signalEmerald else colors.inkMuted,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = if (copied) "Copied" else "Copy",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (copied) colors.signalEmerald else colors.inkMuted,
                )
            }
        }
    }
}

@Composable
private fun UserBubbleAttachmentBadge(attachment: ComposerAttachment) {
    val colors = AgyntTheme.colors
    val thumb by produceState<ImageBitmap?>(initialValue = null, attachment.localPath, attachment.isImage) {
        value = if (attachment.isImage) {
            withContext(Dispatchers.IO) { decodeSmallThumbnail(attachment.localPath, 96) }
        } else {
            null
        }
    }
    Row(
        modifier = Modifier
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val thumbBitmap = thumb
        if (thumbBitmap != null) {
            Image(
                bitmap = thumbBitmap,
                contentDescription = attachment.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(28.dp)
                    .clip(AgyntShapes.iconBox),
            )
        } else {
            Icon(
                imageVector = if (attachment.isImage) Icons.Rounded.Image else Icons.Rounded.Description,
                contentDescription = null,
                tint = colors.signalSky,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = attachment.displayName,
                style = AgyntTextStyles.monoMicro,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = AttachmentStagingManager.formatFileSize(attachment.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ComposerCircleButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    containerColor: Color,
    borderColor: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val innerMod = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(containerColor)
            .let { mod ->
                if (borderColor != null) mod.border(1.dp, borderColor, CircleShape) else mod
            }
        Box(
            modifier = innerMod,
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun StagedAttachmentChip(
    attachment: ComposerAttachment,
    onRemove: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val thumb by produceState<ImageBitmap?>(initialValue = null, attachment.localPath, attachment.isImage) {
        value = if (attachment.isImage) {
            withContext(Dispatchers.IO) { decodeSmallThumbnail(attachment.localPath, 72) }
        } else {
            null
        }
    }
    Row(
        modifier = Modifier
            .clip(AgyntShapes.pill)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val thumbBitmap = thumb
        if (thumbBitmap != null) {
            Image(
                bitmap = thumbBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape),
            )
        } else {
            Icon(
                imageVector = if (attachment.isImage) Icons.Rounded.Image else Icons.Rounded.Description,
                contentDescription = null,
                tint = colors.signalSky,
                modifier = Modifier.size(15.dp),
            )
        }
        val label = if (attachment.isImage) {
            attachment.displayName
        } else {
            "${attachment.displayName} · ${AttachmentStagingManager.formatFileSize(attachment.sizeBytes)}"
        }
        Text(
            text = label,
            style = AgyntTextStyles.monoMicro,
            color = colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 160.dp),
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Remove ${attachment.displayName}"
                }
                .clickable(role = Role.Button, onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun InlineDictationIndicator() {
    val colors = AgyntTheme.colors
    val pulse = rememberInfiniteTransition(label = "dictation_pulse")
    val alpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "dictation_alpha",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .alpha(alpha)
                .clip(CircleShape)
                .background(colors.signalCrimson),
        )
        Text(
            text = stringResource(R.string.composer_dictating_indicator),
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkSecondary,
        )
    }
}

@Composable
private fun ComposerNoticeBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val isInfo = message.startsWith("Saved note")
    val accent = if (isInfo) colors.signalEmerald else colors.signalCrimson
    val bg = if (isInfo) colors.signalEmeraldDim else colors.signalCrimsonDim
    AccessibleStatusBanner(
        severity = if (isInfo) NoticeSeverity.SUCCESS else NoticeSeverity.ERROR,
        containerColor = bg,
        borderColor = accent.copy(alpha = 0.45f),
        contentPadding = PaddingValues(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        leading = {
            Icon(
                imageVector = if (isInfo) Icons.Rounded.EditNote else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
        },
        trailing = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss notice",
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        },
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ComposerActionsSheet(
    isProjectMode: Boolean,
    availableCommands: List<AvailableCommand>,
    onCamera: () -> Unit,
    onPhotos: () -> Unit,
    onFiles: () -> Unit,
    onQuickNote: () -> Unit,
    onSlashCommands: () -> Unit,
    onProjectAtFile: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val slashPreview = remember(availableCommands) {
        if (availableCommands.isEmpty()) {
            "Type / to browse"
        } else {
            availableCommands.take(2).joinToString(", ") { "/${it.name.removePrefix("/")}" }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ComposerActionTile(
                icon = Icons.Rounded.PhotoCamera,
                label = "Camera",
                tint = colors.signalSky,
                onClick = onCamera,
                modifier = Modifier.weight(1f),
            )
            ComposerActionTile(
                icon = Icons.Rounded.Image,
                label = "Photos",
                tint = colors.signalSky,
                onClick = onPhotos,
                modifier = Modifier.weight(1f),
            )
            ComposerActionTile(
                icon = Icons.Rounded.FolderOpen,
                label = "Files",
                tint = colors.signalSky,
                onClick = onFiles,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ComposerActionTile(
                icon = Icons.Rounded.EditNote,
                label = "Quick Note",
                tint = colors.signalEmerald,
                onClick = onQuickNote,
                modifier = Modifier.weight(1f),
            )
            ComposerActionTile(
                icon = Icons.Rounded.Terminal,
                label = "Skills & Commands",
                subtitle = slashPreview,
                tint = colors.signalViolet,
                onClick = onSlashCommands,
                modifier = Modifier.weight(if (isProjectMode) 1f else 2f),
            )
            if (isProjectMode) {
                ComposerActionTile(
                    icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                    label = "@file",
                    tint = colors.signalSky,
                    onClick = onProjectAtFile,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ComposerActionTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val colors = AgyntTheme.colors
    AgyntActionRow(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minHeight = 84.dp)
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow),
        minHeight = 84.dp,
        contentPadding = PaddingValues(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun decodeSmallThumbnail(localPath: String, maxPx: Int) = runCatching {
    val file = File(localPath)
    if (!file.isFile) return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
        sample *= 2
    }
    BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )?.asImageBitmap()
}.getOrNull()

@Composable
private fun ChatExpandableChip(
    icon: @Composable () -> Unit,
    label: String,
    body: String,
    mono: Boolean = false,
    highlightTerms: List<String> = emptyList(),
    forceExpanded: Boolean = false,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(forceExpanded) {
        if (forceExpanded) expanded = true
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumBase),
    ) {
        AgyntActionRow(
            onClick = { expanded = !expanded },
            stateDescription = agyntExpandedStateDescription(expanded),
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon()
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailingAction?.invoke()
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkMuted,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumWell)
                    .padding(12.dp),
            ) {
                Text(
                    text = ChatFindEngine.buildHighlightedText(
                        text = body,
                        terms = highlightTerms,
                        highlightInk = colors.signalSky,
                        highlightBg = colors.signalSkyDim,
                    ),
                    style = if (mono) AgyntTextStyles.monoCode else MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatNoticeBanner(
    notice: TimelineItem.SystemNotice,
    isProjectMode: Boolean,
    fallbackPrompt: String?,
    actionsEnabled: Boolean = true,
    highlightTerms: List<String> = emptyList(),
    onReconnect: () -> Unit,
    onResend: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val isError = notice.isError
    val resendPrompt = notice.failedPrompt?.takeIf { it.isNotBlank() } ?: fallbackPrompt?.takeIf { it.isNotBlank() }
    val showReconnect = isError && isProjectMode && notice.recoveryAction == "reconnect"
    val showResend = isError && resendPrompt != null

    AccessibleStatusBanner(
        severity = if (isError) NoticeSeverity.ERROR else NoticeSeverity.INFO,
        containerColor = if (isError) colors.signalCrimsonDim else colors.stratumRaised,
        borderColor = if (isError) colors.signalCrimson.copy(alpha = 0.35f) else null,
        contentPadding = PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = 10.dp,
            bottom = if (showReconnect || showResend) 4.dp else 10.dp,
        ),
        leading = if (isError) {
            {
                Icon(
                    imageVector = if (notice.recoveryAction == "reconnect") Icons.Rounded.WifiOff else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = colors.signalCrimson,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            null
        },
        bottomContent = if (showReconnect || showResend) {
            {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showReconnect) {
                        TextButton(
                            onClick = onReconnect,
                            enabled = actionsEnabled,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.action_reconnect),
                                color = if (actionsEnabled) colors.signalCrimson else colors.inkMuted,
                            )
                        }
                    }
                    if (showResend) {
                        TextButton(
                            onClick = { onResend(resendPrompt) },
                            enabled = actionsEnabled,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.action_resend),
                                color = if (actionsEnabled) colors.signalCrimson else colors.inkMuted,
                            )
                        }
                    }
                }
            }
        } else {
            null
        },
    ) {
        Text(
            text = ChatFindEngine.buildHighlightedText(
                text = notice.message,
                terms = highlightTerms,
                highlightInk = colors.signalSky,
                highlightBg = colors.signalSkyDim,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) colors.signalCrimson else colors.inkSecondary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatRecoveryCard(
    state: ChatRecoveryState,
    onAction: (ChatRecoveryAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var showDetails by remember(state) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.signalCrimsonDim)
            .border(1.dp, colors.signalCrimson.copy(alpha = 0.45f), AgyntShapes.cardRow)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.signalCrimson,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.inkPrimary,
                modifier = Modifier
                    .weight(1f)
                    .alertLiveRegion(announcement = "${state.title}. ${state.summary}"),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_dismiss),
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Text(
            text = state.summary,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
            modifier = Modifier.padding(end = 8.dp),
        )

        AnimatedVisibility(visible = showDetails && !state.technicalDetail.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .padding(10.dp),
            ) {
                Text(
                    text = state.technicalDetail.orEmpty(),
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkSecondary,
                )
            }
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp, top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onAction(state.primaryAction) },
                shape = AgyntShapes.pill,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalCrimson,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(state.primaryLabel, style = MaterialTheme.typography.labelLarge)
            }

            if (state.secondaryAction != null && !state.secondaryLabel.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onAction(state.secondaryAction) },
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.controlOutline),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(state.secondaryLabel, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                }
            }

            if (state.tertiaryAction != null && !state.tertiaryLabel.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onAction(state.tertiaryAction) },
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.controlOutline),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(state.tertiaryLabel, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                }
            }

            if (!state.technicalDetail.isNullOrBlank()) {
                TextButton(
                    onClick = { showDetails = !showDetails },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (showDetails) R.string.action_hide_details else R.string.action_details,
                        ),
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (showDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChatStatusBanner(
    message: String,
    isError: Boolean = false,
    severity: NoticeSeverity = if (isError) NoticeSeverity.ERROR else NoticeSeverity.INFO,
    isAutoDismissPaused: Boolean = false,
    onToggleAutoDismissPaused: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val containerColor = if (isError) colors.signalCrimsonDim else colors.signalSkyDim
    val borderColor = if (isError) colors.signalCrimson.copy(alpha = 0.5f) else colors.signalSky.copy(alpha = 0.35f)
    val accentColor = if (isError) colors.signalCrimson else colors.signalSky
    val errorPrefix = stringResource(R.string.error_banner_prefix)
    val pausedStateDesc = stringResource(R.string.action_auto_dismiss_paused)
    AccessibleStatusBanner(
        severity = severity,
        containerColor = containerColor,
        borderColor = borderColor,
        contentPadding = PaddingValues(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        leading = if (isError) {
            {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            null
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onToggleAutoDismissPaused != null) {
                    IconButton(
                        onClick = onToggleAutoDismissPaused,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                if (isAutoDismissPaused) {
                                    stateDescription = pausedStateDesc
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isAutoDismissPaused) accentColor.copy(alpha = 0.18f) else Color.Transparent,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isAutoDismissPaused) Icons.Rounded.PushPin else Icons.Rounded.Pause,
                                contentDescription = if (isAutoDismissPaused) {
                                    stringResource(R.string.action_resume_auto_dismiss)
                                } else {
                                    stringResource(R.string.action_keep_open)
                                },
                                tint = if (isAutoDismissPaused) accentColor else colors.inkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_dismiss),
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
    ) {
        Column {
            if (isError) {
                Text(
                    text = errorPrefix,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPrimary,
            )
        }
    }
}

@Composable
private fun ActionGuardGateCard(
    guard: PendingActionGuard,
    onResolve: (ActionGuardDecision) -> Unit,
) {
    val colors = AgyntTheme.colors
    var showRaw by remember(guard.requestId) { mutableStateOf(false) }
    val accent = if (guard.isSensitive) colors.signalCrimson else colors.signalAmber

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, accent, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val guardHeader = when {
            guard.isSensitive -> stringResource(R.string.permission_sensitive_header)
            guard.isBatchApproval -> "Batch approval · one-time only"
            else -> stringResource(R.string.permission_phone_action_header)
        }
        AccessibleGateAnnouncement(
            announcement = "$guardHeader. ${guard.headline}",
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = guardHeader,
                style = MaterialTheme.typography.labelLarge,
                color = accent,
            )
            Text(
                text = guard.headline,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = if (guard.isBatchApproval) 200.dp else 120.dp)
                .verticalScroll(rememberScrollState())
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .padding(10.dp),
        ) {
            if (showRaw) {
                Text(
                    text = guard.rawArgsJson,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkSecondary,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = guard.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    if (guard.isBatchApproval && guard.batchSteps.isNotEmpty()) {
                        guard.batchSteps.forEach { step ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (step.isSensitive) colors.signalCrimsonDim else colors.stratumBase)
                                    .border(
                                        1.dp,
                                        if (step.isSensitive) colors.signalCrimson else colors.hairline,
                                        AgyntShapes.compactRow,
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = step.stepNumber.toString().padStart(2, '0'),
                                    style = AgyntTextStyles.monoCode,
                                    color = if (step.isSensitive) colors.signalCrimson else colors.inkMuted,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = step.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.inkPrimary,
                                    )
                                    if (step.isSensitive) {
                                        Text(
                                            text = "Auto-pause: ${step.sensitivityReason ?: "sensitive control"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.signalCrimson,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        TextButton(
            onClick = { showRaw = !showRaw },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                stringResource(if (showRaw) R.string.action_hide_details else R.string.action_details),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onResolve(ActionGuardDecision.DENY) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.permission_deny), color = colors.signalCrimson)
            }
            if (guard.allowAlways && !guard.isSensitive) {
                OutlinedButton(
                    onClick = { onResolve(ActionGuardDecision.ALLOW_ALWAYS) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.permission_always))
                }
            }
            Button(
                onClick = { onResolve(ActionGuardDecision.ALLOW_ONCE) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(
                    if (guard.isBatchApproval) {
                        "Approve batch"
                    } else {
                        stringResource(R.string.permission_allow_once)
                    },
                )
            }
        }
    }
}

@Composable
private fun ChatPermissionGateCard(
    permission: PendingPermission,
    onResolve: (PermissionDecision, String?) -> Unit,
) {
    val colors = AgyntTheme.colors
    var showRaw by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.signalAmber, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val permissionHeader = stringResource(R.string.permission_acp_header)
        AccessibleGateAnnouncement(
            announcement = "$permissionHeader. ${permission.title}",
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = permissionHeader,
                style = MaterialTheme.typography.labelLarge,
                color = colors.signalAmber,
            )
            Text(
                text = permission.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 120.dp)
                .verticalScroll(rememberScrollState())
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .padding(10.dp),
        ) {
            Text(
                text = if (showRaw && !permission.rawInputJson.isNullOrBlank()) {
                    permission.rawInputJson
                } else {
                    permission.summary
                },
                style = AgyntTextStyles.monoCode,
                color = colors.inkSecondary,
            )
        }
        if (!permission.rawInputJson.isNullOrBlank()) {
            TextButton(
                onClick = { showRaw = !showRaw },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(if (showRaw) R.string.action_hide_details else R.string.action_details),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onResolve(PermissionDecision.DENY, null) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.permission_deny), color = colors.signalCrimson)
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { onResolve(PermissionDecision.ALLOW_ONCE, null) },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalAmber,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(stringResource(R.string.permission_allow_once))
            }
        }
    }
}

@Composable
private fun ChatQuestionGateCard(
    question: PendingQuestion,
    onSubmit: (Map<String, JsonElement>) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val answers = remember(question.requestId) { mutableStateMapOf<String, String>() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.signalSky, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccessibleGateAnnouncement(
            announcement = question.message,
        ) {
            Text(
                text = question.message,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            question.fields.forEach { field ->
                if (field.choices.isNotEmpty()) {
                    Column(
                        modifier = Modifier.selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(field.title, style = MaterialTheme.typography.labelLarge, color = colors.inkSecondary)
                        field.choices.forEach { (value, label) ->
                            val selected = answers[field.key] == value
                            AgyntRadioRow(
                                selected = selected,
                                onClick = { answers[field.key] = value },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (selected) colors.signalSkyDim else colors.stratumRaised),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) colors.signalSky else colors.inkPrimary,
                                )
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = answers[field.key].orEmpty(),
                        onValueChange = { answers[field.key] = it },
                        label = { Text(field.title) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_cancel))
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    val payload = answers.mapValues { JsonPrimitive(it.value) }
                    onSubmit(payload)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(stringResource(R.string.question_submit))
            }
        }
    }
}

@Composable
private fun ChatDiagnosticsSheet(
    bootstrapState: BootstrapState.Ready,
    storageMetrics: StorageMetrics? = null,
    sessionState: SessionUiState,
    bootstrapLogs: List<String>,
    doctorReport: DoctorReport?,
    doctorRunning: Boolean,
    onRunSystemDoctor: () -> Unit,
    onRefreshStorage: () -> Unit = {},
    onBuildRedactedBundle: () -> String,
    onPruneBackups: () -> Unit,
    onSignOut: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val storage = storageMetrics ?: bootstrapState.storage
    var showStorageDetails by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onRefreshStorage()
        if (doctorReport == null && !doctorRunning) {
            onRunSystemDoctor()
        }
    }

    val combinedLogs = remember(sessionState.stderrTail, bootstrapLogs) {
        (sessionState.stderrTail.takeLast(12) + bootstrapLogs.takeLast(12))
            .filter { it.isNotBlank() }
    }

    SystemDoctorSheet(
        report = doctorReport,
        isRunning = doctorRunning,
        logLines = combinedLogs,
        onRunDoctor = onRunSystemDoctor,
        onBuildRedactedBundle = onBuildRedactedBundle,
        onPruneBackups = onPruneBackups,
        onSignOut = onSignOut,
        extraContent = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow),
            ) {
                AgyntActionRow(
                    onClick = { showStorageDetails = !showStorageDetails },
                    stateDescription = agyntExpandedStateDescription(showStorageDetails),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Runtime & storage metrics",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                    )
                    Icon(
                        imageVector = if (showStorageDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.inkMuted,
                    )
                }
                AnimatedVisibility(visible = showStorageDetails) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DiagMetricRow("agy version", bootstrapState.agyVersion)
                        DiagMetricRow("ACP server", sessionState.agyServerVersion ?: "sleeping")
                        DiagMetricRow("Bootstrap time", bootstrapState.bootstrapElapsedMs?.let { "${it} ms" } ?: "—")
                        DiagMetricRow("Debian rootfs", storage?.let { formatMbDiag(it.rootfsBytes) } ?: "Calculating...")
                        DiagMetricRow("agy binary", storage?.let { formatMbDiag(it.agyBinaryBytes) } ?: "Calculating...")
                        DiagMetricRow("Old agy backups", storage?.let { formatMbDiag(it.oldBackupsBytes) } ?: "Calculating...")
                        DiagMetricRow("Home & memory", storage?.let { formatMbDiag(it.homeBytes) } ?: "Calculating...")
                        DiagMetricRow("Cache", storage?.let { formatMbDiag(it.cacheBytes) } ?: "Calculating...")
                        DiagMetricRow("Total", storage?.let { formatMbDiag(it.totalBytes) } ?: "Calculating...")
                        DiagMetricRow("Context usage", "${sessionState.usage.used} / ${sessionState.usage.size}")
                        Text(
                            text = stringResource(R.string.chat_remote_quota_honest_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun DockedSlashPickerPanel(
    items: List<SlashPickerItem>,
    stackedCount: Int,
    maxStacked: Int,
    showManage: Boolean,
    onManageClick: () -> Unit,
    onSelectItem: (SlashPickerItem) -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Skills, Snippets & Commands",
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showManage) {
                    Text(
                        text = "$stackedCount / $maxStacked stacked",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                    )
                    TextButton(
                        onClick = onManageClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "Manage",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.signalSky,
                        )
                    }
                }
            }
        }

        if (items.isEmpty()) {
            Text(
                text = "No matching skills, snippets, or commands.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkMuted,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items.forEach { item ->
                    val isActiveCard = item is SlashPickerItem.InstructionCard && item.isActive
                    val titleColor = when (item) {
                        is SlashPickerItem.Skill -> colors.signalSky
                        is SlashPickerItem.QuickPhrase -> colors.signalAmber
                        is SlashPickerItem.InstructionCard -> if (item.isActive) colors.signalEmerald else colors.signalViolet
                        is SlashPickerItem.Command -> colors.inkSecondary
                    }
                    val badgeBg = when (item) {
                        is SlashPickerItem.InstructionCard -> if (item.isActive) colors.signalEmeraldDim else colors.stratumElevated
                        is SlashPickerItem.QuickPhrase -> colors.signalAmberDim
                        else -> colors.stratumElevated
                    }
                    val badgeText = when (item) {
                        is SlashPickerItem.InstructionCard -> if (item.isActive) colors.signalEmerald else colors.inkSecondary
                        is SlashPickerItem.QuickPhrase -> colors.signalAmber
                        else -> colors.inkSecondary
                    }
                    AgyntActionRow(
                        onClick = { onSelectItem(item) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(if (isActiveCard) colors.signalEmeraldDim else colors.stratumRaised)
                            .border(
                                1.dp,
                                if (isActiveCard) colors.signalEmerald.copy(alpha = 0.4f) else colors.hairline,
                                AgyntShapes.compactRow,
                            ),
                        minHeight = 52.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.slashLabel,
                                style = AgyntTextStyles.monoCode,
                                color = titleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(AgyntShapes.pill)
                                .background(badgeBg)
                                .border(1.dp, colors.hairline, AgyntShapes.pill)
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = item.badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeText,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagMetricRow(label: String, value: String) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
        Text(text = value, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
    }
}

private fun formatMbDiag(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))

@Composable
internal fun PreFlightQuotaGuardCard(
    guard: PreFlightQuotaGuardState,
    onDismiss: () -> Unit = {},
    onSwitchToSibling: (String) -> Unit,
    onQueueForReset: () -> Unit,
    onSendAnyway: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.signalCrimson.copy(alpha = 0.55f), AgyntShapes.cardExpressive)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AccessibleGateAnnouncement(
                announcement = "${guard.activeFamily.displayName} 5h quota low. ${guard.activePercentLabel}, ${guard.resetCountdownLabel}",
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = colors.signalCrimson,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "${guard.activeFamily.displayName} 5h quota low",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${guard.activePercentLabel} · ${guard.resetCountdownLabel}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalCrimson,
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss quota warning",
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        LinearProgressIndicator(
            progress = { (guard.activeBucket.remainingPercent / 100.0).toFloat().coerceIn(0f, 1f) },
            color = colors.signalCrimson,
            trackColor = colors.stratumRaised,
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(AgyntShapes.pill),
        )

        Text(
            text = guard.siblingNote,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        val siblingChoice = guard.siblingModelChoice
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (guard.canSwitchToSibling && siblingChoice != null) {
                Button(
                    onClick = { onSwitchToSibling(siblingChoice.value) },
                    shape = AgyntShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = guard.switchButtonLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            OutlinedButton(
                onClick = onQueueForReset,
                shape = AgyntShapes.pill,
                border = BorderStroke(1.dp, colors.hairline),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.stratumRaised,
                    contentColor = colors.inkPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = guard.queueButtonLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            TextButton(
                onClick = onSendAnyway,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Send anyway",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun ChatOverflowMenuSectionHeader(title: String) {
    val colors = AgyntTheme.colors
    Text(
        text = title,
        style = AgyntTextStyles.monoMicro,
        color = colors.inkMuted,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics { heading() },
    )
}

@Composable
internal fun ChatOverflowMenuItems(
    isProjectMode: Boolean,
    isCloudMode: Boolean,
    projectAttachMode: RemoteAttachMode,
    isDistillingSession: Boolean = false,
    hasConversationTurns: Boolean = false,
    onDismiss: () -> Unit = {},
    onFind: () -> Unit = {},
    onExportChat: () -> Unit = {},
    onShowModelSheet: () -> Unit = {},
    onShowHandOffSheet: () -> Unit = {},
    onShowSwitchWorkspaceSheet: () -> Unit = {},
    onShowDiffSheet: () -> Unit = {},
    onShowFilePickerSheet: () -> Unit = {},
    onToggleAttachMode: () -> Unit = {},
    onReconnectRemote: () -> Unit = {},
    onShowMemoryContextSheet: () -> Unit = {},
    onDistillSessionToDailyLog: () -> Unit = {},
    onOpenMind: () -> Unit = {},
    onShowDiagnostics: () -> Unit = {},
    onNewChat: () -> Unit = {},
) {
    val colors = AgyntTheme.colors

    // Section 1: Conversation
    ChatOverflowMenuSectionHeader("Conversation")
    DropdownMenuItem(
        text = { Text(stringResource(R.string.chat_menu_find)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        onClick = {
            onDismiss()
            onFind()
        },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.chat_menu_export)) },
        leadingIcon = { Icon(Icons.Rounded.IosShare, contentDescription = null) },
        onClick = {
            onDismiss()
            onExportChat()
        },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.chat_menu_new_chat)) },
        leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
        onClick = {
            onDismiss()
            onNewChat()
        },
    )

    HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 4.dp))

    // Section 2: Workspace and Code
    ChatOverflowMenuSectionHeader("Workspace and Code")
    DropdownMenuItem(
        text = { Text(stringResource(R.string.chat_menu_model)) },
        leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
        onClick = {
            onDismiss()
            onShowModelSheet()
        },
    )
    if (!isProjectMode && !isCloudMode) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.chat_menu_hand_off_to_project)) },
            leadingIcon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
            onClick = {
                onDismiss()
                onShowHandOffSheet()
            },
        )
    }
    if (isProjectMode || isCloudMode) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.chat_menu_switch_workspace)) },
            leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
            onClick = {
                onDismiss()
                onShowSwitchWorkspaceSheet()
            },
        )
    }
    if (isProjectMode || isCloudMode) {
        DropdownMenuItem(
            text = { Text(if (isProjectMode) "Files Changed (Git Diff)" else "Files Changed") },
            leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) },
            onClick = {
                onDismiss()
                onShowDiffSheet()
            },
        )
    }
    if (isProjectMode) {
        DropdownMenuItem(
            text = { Text("Insert @file") },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null) },
            onClick = {
                onDismiss()
                onShowFilePickerSheet()
            },
        )
        DropdownMenuItem(
            text = {
                Text(
                    if (projectAttachMode == RemoteAttachMode.SERVER_DETACHED) {
                        "Mode: Background run"
                    } else {
                        "Mode: Live interactive"
                    },
                )
            },
            leadingIcon = { Icon(Icons.Rounded.CloudQueue, contentDescription = null) },
            onClick = {
                onDismiss()
                onToggleAttachMode()
            },
        )
        DropdownMenuItem(
            text = { Text("Reconnect SSH") },
            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
            onClick = {
                onDismiss()
                onReconnectRemote()
            },
        )
    }

    HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 4.dp))

    // Section 3: Memory
    ChatOverflowMenuSectionHeader("Memory")
    if (isProjectMode || isCloudMode) {
        DropdownMenuItem(
            text = { Text("Memory Context") },
            leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
            onClick = {
                onDismiss()
                onShowMemoryContextSheet()
            },
        )
    }
    DropdownMenuItem(
        text = { Text(if (isDistillingSession) "Saving to Memory…" else "Save to Memory") },
        leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, contentDescription = null) },
        enabled = !isDistillingSession && hasConversationTurns,
        onClick = {
            onDismiss()
            onDistillSessionToDailyLog()
        },
    )
    DropdownMenuItem(
        text = { Text("Memory & Mind") },
        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
        onClick = {
            onDismiss()
            onOpenMind()
        },
    )

    HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 4.dp))

    // Section 4: Diagnostics
    ChatOverflowMenuSectionHeader("Diagnostics")
    DropdownMenuItem(
        text = { Text("Runtime Diagnostics") },
        leadingIcon = { Icon(Icons.Rounded.Build, contentDescription = null) },
        onClick = {
            onDismiss()
            onShowDiagnostics()
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HandOffToProjectSheet(
    remoteHosts: List<RemoteHostRecord>,
    pinnedProjects: List<PinnedProjectRecord>,
    initialPrompt: String,
    onHandOffToSsh: (RemoteHostRecord, String, String, Boolean, String?) -> Unit,
    onHandOffToCloud: (String?, String, String?) -> Unit,
    onOpenProjects: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var promptText by rememberSaveable { mutableStateOf(initialPrompt) }
    var runInBackground by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_handoff_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.chat_handoff_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                label = { Text(stringResource(R.string.chat_handoff_prompt_label)) },
                placeholder = { Text(stringResource(R.string.chat_handoff_prompt_placeholder)) },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            AgyntToggleRow(
                checked = runInBackground,
                onCheckedChange = { runInBackground = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                switchColors = SwitchDefaults.colors(
                    checkedThumbColor = colors.inkInverse,
                    checkedTrackColor = colors.signalSky,
                ),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.chat_handoff_background_toggle),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.chat_handoff_background_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                }
                Spacer(Modifier.width(8.dp))
            }

            val hostsById = remember(remoteHosts) { remoteHosts.associateBy { it.hostId } }
            if (pinnedProjects.isEmpty() && remoteHosts.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_handoff_no_workspaces),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                )
                OutlinedButton(
                    onClick = onOpenProjects,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.chat_handoff_open_projects))
                }
            } else {
                pinnedProjects.forEach { proj ->
                    val isCloud = proj.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
                    val host = proj.hostId?.let { hostsById[it] }
                    if (isCloud || host != null) {
                        AgyntActionRow(
                            onClick = {
                                if (isCloud) {
                                    onHandOffToCloud(proj.workspacePath.takeIf { it.isNotBlank() }, promptText, proj.projectId)
                                } else if (host != null) {
                                    onHandOffToSsh(host, proj.workspacePath, promptText, runInBackground, proj.projectId)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised),
                            minHeight = 52.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = if (isCloud) colors.signalViolet else colors.signalEmerald,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(proj.label, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                                Text(
                                    text = if (isCloud) "Cloud · ${proj.workspacePath.ifBlank { "default" }}" else "${host?.label ?: "SSH"} · ${proj.workspacePath}",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = stringResource(R.string.chat_handoff_start_action),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.signalSky,
                            )
                        }
                    }
                }
                remoteHosts.forEach { host ->
                    AgyntActionRow(
                        onClick = {
                            onHandOffToSsh(host, host.defaultWorkspace, promptText, runInBackground, null)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised),
                        minHeight = 52.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Computer,
                            contentDescription = null,
                            tint = colors.signalSky,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(host.label, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                            Text(
                                text = "${host.username}@${host.hostname} · ${host.defaultWorkspace}",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = stringResource(R.string.chat_handoff_start_action),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.signalSky,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwitchWorkspaceSheet(
    currentWorkspacePath: String?,
    remoteHosts: List<RemoteHostRecord>,
    pinnedProjects: List<PinnedProjectRecord>,
    onSelectPinnedProject: (PinnedProjectRecord) -> Unit,
    onSelectHostDefault: (RemoteHostRecord) -> Unit,
    onOpenProjects: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val hostsById = remember(remoteHosts) { remoteHosts.associateBy { it.hostId } }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_switch_workspace_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.chat_switch_workspace_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
            Text(
                text = stringResource(R.string.chat_remote_quota_honest_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
            )
            pinnedProjects.forEach { proj ->
                val isCloud = proj.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
                val hostLabel = proj.hostId?.let { hostsById[it]?.label } ?: "SSH"
                val isCurrent = currentWorkspacePath == proj.workspacePath
                AgyntActionRow(
                    onClick = { onSelectPinnedProject(proj) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(if (isCurrent) colors.signalSkyDim else colors.stratumRaised),
                    minHeight = 52.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.PushPin,
                        contentDescription = null,
                        tint = if (isCloud) colors.signalViolet else colors.signalEmerald,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(proj.label, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                        Text(
                            text = if (isCloud) "Cloud · ${proj.workspacePath.ifBlank { "default" }}" else "$hostLabel · ${proj.workspacePath}",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            remoteHosts.forEach { host ->
                AgyntActionRow(
                    onClick = { onSelectHostDefault(host) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised),
                    minHeight = 52.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Computer,
                        contentDescription = null,
                        tint = colors.signalSky,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(host.label, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                        Text(
                            text = "${host.username}@${host.hostname} · ${host.defaultWorkspace}",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onOpenProjects,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chat_handoff_open_projects))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
internal fun ParentThreadBackPill(
    parentTitle: String?,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    AccessiblePillTarget(
        onClick = onClick,
        shape = AgyntShapes.pill,
        containerColor = colors.stratumRaised,
        border = BorderStroke(1.dp, colors.hairline),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = null,
            tint = colors.signalSky,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = "From ${parentTitle?.takeIf { it.isNotBlank() } ?: "Assistant"}",
            style = MaterialTheme.typography.labelSmall,
            color = colors.signalSky,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun EditQueuedPromptBanner(
    onCancel: () -> Unit,
) {
    val colors = AgyntTheme.colors
    AccessibleStatusBanner(
        severity = NoticeSeverity.INFO,
        containerColor = colors.signalAmber.copy(alpha = 0.12f),
        borderColor = colors.signalAmber.copy(alpha = 0.3f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        trailing = {
            AccessiblePillTarget(
                onClick = onCancel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Cancel",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
            }
        },
    ) {
        Text(
            text = "Editing queued prompt",
            style = AgyntTextStyles.monoMicro,
            color = colors.signalAmber,
        )
    }
}

@Composable
internal fun OfflineQueueActionPill(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val queueBg = if (enabled) colors.signalAmber else colors.stratumRaised
    val queueFg = if (enabled) colors.inkInverse else colors.inkMuted
    AccessiblePillTarget(
        onClick = onClick,
        enabled = enabled,
        shape = AgyntShapes.pill,
        containerColor = queueBg,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.composer_queue_action),
            style = MaterialTheme.typography.labelLarge,
            color = queueFg,
        )
    }
}

@Composable
internal fun OfflineOutboxDockTray(
    isOffline: Boolean,
    isWaitingForNetwork: Boolean,
    isProjectMode: Boolean,
    queuedPrompts: List<QueuedPromptRecord>,
    editingPromptId: String?,
    onEdit: (String) -> Unit,
    onSendNow: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var expanded by remember(queuedPrompts.isNotEmpty()) { mutableStateOf(queuedPrompts.isNotEmpty()) }
    val stripLabel = formatOfflineConnectivityStripLabel(
        isOffline = isOffline,
        isWaitingForNetwork = isWaitingForNetwork,
        queuedCount = queuedPrompts.size,
        isProjectMode = isProjectMode,
    )
    val debouncedStripLabel = rememberDebouncedStatusAnnouncement(
        rawStatus = stripLabel,
        immediatePredicate = { it.startsWith("Offline") || it.startsWith("Back online") },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.signalAmber.copy(alpha = 0.08f))
            .border(1.dp, colors.signalAmber.copy(alpha = 0.28f), AgyntShapes.compactRow)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (queuedPrompts.isNotEmpty()) {
            AccessibleRowTarget(
                onClick = { expanded = !expanded },
                stateDescription = agyntExpandedStateDescription(expanded),
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.signalAmber),
                )
                Text(
                    text = stripLabel,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.signalAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .statusLiveRegion(announcement = debouncedStripLabel),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = colors.signalAmber,
                    modifier = Modifier.size(16.dp),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.signalAmber),
                )
                Text(
                    text = stripLabel,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.signalAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .statusLiveRegion(announcement = debouncedStripLabel),
                )
            }
        }

        if (expanded && queuedPrompts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                queuedPrompts.forEach { record ->
                    val isEditingThis = record.promptId == editingPromptId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(
                                width = 1.dp,
                                color = if (isEditingThis) colors.signalAmber else colors.hairline,
                                shape = AgyntShapes.compactRow,
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = record.promptText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isEditingThis) {
                                Text(
                                    text = "EDITING",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.signalAmber,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccessiblePillTarget(
                                onClick = { onEdit(record.promptId) },
                                shape = AgyntShapes.pill,
                                containerColor = colors.stratumElevated,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "Edit",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkSecondary,
                                )
                            }
                            AccessiblePillTarget(
                                onClick = { onSendNow(record.promptId) },
                                shape = AgyntShapes.pill,
                                containerColor = colors.signalAmber.copy(alpha = 0.16f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = null,
                                    tint = colors.signalAmber,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "Send now",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.signalAmber,
                                )
                            }
                            AccessiblePillTarget(
                                onClick = { onCancel(record.promptId) },
                                shape = AgyntShapes.pill,
                                containerColor = colors.stratumElevated,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = colors.inkMuted,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "Cancel",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkMuted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

