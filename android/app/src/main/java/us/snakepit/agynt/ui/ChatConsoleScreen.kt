package us.snakepit.agynt.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.ConfigOption
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.PendingQuestion
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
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
}

private fun isCompletedReadTool(item: TimelineItem): Boolean =
    item is TimelineItem.ToolCallBlock &&
        item.status == "completed" &&
        (item.kind.equals("read", ignoreCase = true) || item.title.startsWith("File "))

fun groupChatTimeline(items: List<TimelineItem>): List<ChatDisplayEntry> {
    val out = mutableListOf<ChatDisplayEntry>()
    var i = 0
    while (i < items.size) {
        val item = items[i]
        if (isCompletedReadTool(item)) {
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChatConsoleScreen(
    bootstrapState: BootstrapState.Ready,
    sessionState: SessionUiState,
    isProjectMode: Boolean,
    isCloudMode: Boolean,
    projectHostLabel: String?,
    projectWorkspacePath: String?,
    projectAttachMode: RemoteAttachMode,
    isReconnecting: Boolean,
    runtimeAwake: Boolean,
    draftText: String,
    stagedAttachments: List<ComposerAttachment> = emptyList(),
    composerNotice: String? = null,
    bootstrapLogs: List<String>,
    pendingActionGuard: PendingActionGuard?,
    remoteDiffText: String,
    remoteDiffLoading: Boolean,
    remoteDiffError: String?,
    remoteFiles: List<String>,
    remoteFilesLoading: Boolean,
    voiceState: VoiceModeUiState,
    voiceRecoveryBanner: VoiceRecoveryBannerState?,
    onBack: () -> Unit,
    onDraftChange: (String) -> Unit,
    onStageAttachmentUris: (List<Uri>) -> Unit = {},
    onRemoveStagedAttachment: (String) -> Unit = {},
    onClearComposerNotice: () -> Unit = {},
    onCreateQuickNote: (String, String) -> Unit = { _, _ -> },
    onSendPrompt: (String) -> Unit,
    onCancelTurn: () -> Unit,
    onNewChat: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onReconnectRemote: () -> Unit,
    onToggleAttachMode: () -> Unit,
    onFetchRemoteDiff: () -> Unit,
    onFetchRemoteFiles: (String) -> Unit,
    onSelectConfigOption: (String, String) -> Unit,
    onResolvePermission: (String, PermissionDecision, String?) -> Unit,
    onResolveQuestion: (String, String, Map<String, JsonElement>) -> Unit,
    onResolveActionGuard: (String, ActionGuardDecision) -> Unit,
    onStartVoiceMode: () -> Unit,
    onStopVoiceMode: () -> Unit,
    onStartDictation: () -> Unit = {},
    onStopDictation: () -> Unit = {},
    onToggleVoiceMicMuted: () -> Unit,
    onToggleVoiceAgentMuted: () -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSetVoiceMinimized: (Boolean) -> Unit,
    onSetShowVoicePicker: (Boolean) -> Unit,
    onSelectVoice: (String) -> Unit,
    onInterruptVoiceSpeaking: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
    onDismissVoiceRecoveryBanner: () -> Unit,
    onPruneBackups: () -> Unit,
    onSignOut: () -> Unit,
    onOpenMind: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showDiffSheet by remember { mutableStateOf(false) }
    var showFilePickerSheet by remember { mutableStateOf(false) }
    var showComposerSheet by remember { mutableStateOf(false) }
    var showQuickNoteDialog by remember { mutableStateOf(false) }
    var quickNoteTitle by remember { mutableStateOf("") }
    var quickNoteBody by remember { mutableStateOf("") }
    var fileFilter by remember { mutableStateOf("") }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val listState = rememberLazyListState()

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
        val captured = pendingCameraUri
        pendingCameraUri = null
        if (success && captured != null) {
            onStageAttachmentUris(listOf(captured))
        }
    }

    val launchCameraCapture: () -> Unit = {
        runCatching {
            val cameraDir = File(context.cacheDir, "camera").apply { mkdirs() }
            val photoFile = File(cameraDir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile,
            )
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }
    }

    val slashSuggestions = remember(draftText, sessionState.availableCommands) {
        filterSlashCommands(draftText, sessionState.availableCommands)
    }
    val canSend = draftText.isNotBlank() || stagedAttachments.isNotEmpty()

    val displayEntries = remember(sessionState.items) { groupChatTimeline(sessionState.items) }

    LaunchedEffect(displayEntries.size) {
        if (displayEntries.isNotEmpty()) {
            listState.animateScrollToItem(displayEntries.lastIndex)
        }
    }

    val isStreaming = sessionState.status == "streaming" || sessionState.status == "connecting"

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
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.stratumRaised),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = sessionState.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val dotColor = when {
                        isCloudMode && sessionState.transportState is TransportState.Connected -> colors.signalViolet
                        isCloudMode -> colors.signalSky
                        isProjectMode && isReconnecting -> colors.signalAmber
                        isProjectMode && sessionState.transportState is TransportState.Connected -> colors.signalEmerald
                        isProjectMode && projectAttachMode == RemoteAttachMode.SERVER_DETACHED -> colors.signalSky
                        isProjectMode && sessionState.transportState is TransportState.Error -> colors.signalCrimson
                        isProjectMode -> colors.inkMuted
                        runtimeAwake -> colors.signalEmerald
                        else -> colors.signalAmber
                    }
                    val subtitleText = when {
                        isCloudMode -> "Cloud · ${projectWorkspacePath?.ifBlank { "default" } ?: "default"}"
                        isProjectMode -> {
                            val folder = projectWorkspacePath?.trimEnd('/')?.substringAfterLast('/').orEmpty().ifEmpty { "~" }
                            val modeTag = if (projectAttachMode == RemoteAttachMode.SERVER_DETACHED) " · detached" else ""
                            val statusTag = if (isReconnecting) " · reconnecting" else ""
                            "${projectHostLabel ?: "Remote"} · $folder$modeTag$statusTag"
                        }
                        runtimeAwake -> "On Device · agy ${bootstrapState.agyVersion}"
                        else -> "Sleeping · sends wake"
                    }
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = subtitleText,
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                        contentDescription = "Menu",
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = colors.stratumRaised,
                ) {
                    DropdownMenuItem(
                        text = { Text("Model & Effort") },
                        leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            showModelSheet = true
                        },
                    )
                    if (isProjectMode) {
                        DropdownMenuItem(
                            text = { Text("Files Changed (Git Diff)") },
                            leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                showDiffSheet = true
                                onFetchRemoteDiff()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Insert @file") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                fileFilter = ""
                                showFilePickerSheet = true
                                onFetchRemoteFiles("")
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (projectAttachMode == RemoteAttachMode.SERVER_DETACHED) {
                                        "Mode: Background (agy server)"
                                    } else {
                                        "Mode: Interactive SSH ACP"
                                    },
                                )
                            },
                            leadingIcon = { Icon(Icons.Rounded.CloudQueue, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onToggleAttachMode()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Reconnect SSH") },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onReconnectRemote()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Memory & Mind") },
                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onOpenMind()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Runtime Diagnostics") },
                        leadingIcon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            showDiagnostics = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("New Chat") },
                        leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onNewChat()
                        },
                    )
                }
            }
        }

        // Chat timeline
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (sessionState.items.isEmpty()) {
                item(key = "welcome") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 72.dp, bottom = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "How can I help?",
                            style = MaterialTheme.typography.displaySmall,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Ask anything — runs privately on your phone.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                        )
                    }
                }
            }

            items(displayEntries, key = { it.key }) { entry ->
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
                    )
                    is ChatDisplayEntry.Single -> when (val item = entry.item) {
                        is TimelineItem.UserMessage -> ChatUserBubble(item.text, item.attachments)
                        is TimelineItem.AssistantMessage -> MarkdownContent(item.text)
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
                        )
                        is TimelineItem.ToolCallBlock -> ChatExpandableChip(
                            icon = {
                                Icon(
                                    Icons.Rounded.Build,
                                    contentDescription = null,
                                    tint = colors.signalSky,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = "${item.title} · ${item.status}",
                            body = item.detail.ifBlank { "kind: ${item.kind}" },
                            mono = true,
                        )
                        is TimelineItem.SystemNotice -> ChatNoticeBanner(item.message, item.isError)
                        is TimelineItem.HandoffCard -> HandoffLinkCard(
                            card = item,
                            onOpen = { onOpenConversation(item.targetConversationId) },
                        )
                    }
                }
            }

            if (isStreaming && sessionState.pendingPermission == null && sessionState.pendingQuestion == null) {
                item(key = "streaming_indicator") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 4.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(22.dp), color = colors.signalSky)
                        Text(
                            text = if (sessionState.status == "connecting") "Waking local agy..." else "Thinking...",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }
            }
        }

        // Docked non-blocking approval / question gates + unified 28.dp composer capsule
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            pendingActionGuard?.let { guard ->
                ActionGuardGateCard(
                    guard = guard,
                    onResolve = { decision -> onResolveActionGuard(guard.requestId, decision) },
                )
            }
            sessionState.pendingPermission?.let { perm ->
                ChatPermissionGateCard(
                    permission = perm,
                    onResolve = { decision, optionId ->
                        onResolvePermission(perm.requestId, decision, optionId)
                    },
                )
            }
            sessionState.pendingQuestion?.let { question ->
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

            voiceRecoveryBanner?.let { banner ->
                VoiceRecoveryBanner(
                    banner = banner,
                    onAction = { onVoiceRecoveryAction(banner.action) },
                    onDismiss = onDismissVoiceRecoveryBanner,
                )
            }
            if (voiceState.isActive) {
                VoiceModeCallPanel(
                    voiceState = voiceState,
                    onToggleMicMuted = onToggleVoiceMicMuted,
                    onToggleAgentMuted = onToggleVoiceAgentMuted,
                    onCycleSpeed = onCycleVoiceSpeed,
                    onOpenVoicePicker = { onSetShowVoicePicker(true) },
                    onToggleMinimized = { onSetVoiceMinimized(!voiceState.minimized) },
                    onInterruptSpeaking = onInterruptVoiceSpeaking,
                    onEndCall = onStopVoiceMode,
                )
            }
            composerNotice?.let { notice ->
                ComposerNoticeBanner(
                    message = notice,
                    onDismiss = onClearComposerNotice,
                )
            }

            if (slashSuggestions.isNotEmpty()) {
                SlashCommandAutocompleteCard(
                    commands = slashSuggestions,
                    onSelect = { cmd -> onDraftChange(applySlashCommand(cmd)) },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.dock)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.dock)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (stagedAttachments.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(stagedAttachments, key = { it.id }) { attachment ->
                            StagedAttachmentChip(
                                attachment = attachment,
                                onRemove = { onRemoveStagedAttachment(attachment.id) },
                            )
                        }
                    }
                }

                if (voiceState.isDictating) {
                    InlineDictationIndicator()
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ComposerCircleButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "Attachments and actions",
                        tint = colors.signalSky,
                        containerColor = colors.signalSkyDim,
                        borderColor = colors.signalSky.copy(alpha = 0.45f),
                        onClick = { showComposerSheet = true },
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp, max = 140.dp)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draftText.isEmpty()) {
                            Text(
                                text = if (voiceState.isDictating) "Listening..." else "Message Agynt...",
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

                    ComposerCircleButton(
                        icon = Icons.Rounded.Mic,
                        contentDescription = if (voiceState.isDictating) "Stop dictation" else "Dictate",
                        tint = if (voiceState.isDictating) colors.signalCrimson else colors.inkSecondary,
                        containerColor = if (voiceState.isDictating) colors.signalCrimsonDim else Color.Transparent,
                        onClick = {
                            if (voiceState.isDictating) onStopDictation() else onStartDictation()
                        },
                    )

                    ComposerCircleButton(
                        icon = Icons.Rounded.GraphicEq,
                        contentDescription = if (voiceState.isActive) "Stop Voice Mode" else "Start Voice Mode",
                        tint = colors.signalViolet,
                        containerColor = if (voiceState.isActive) colors.signalVioletDim else Color.Transparent,
                        onClick = {
                            if (voiceState.isActive) onStopVoiceMode() else onStartVoiceMode()
                        },
                    )

                    if (isStreaming) {
                        ComposerCircleButton(
                            icon = Icons.Rounded.Stop,
                            contentDescription = "Stop",
                            tint = colors.signalCrimson,
                            containerColor = colors.signalCrimsonDim,
                            onClick = onCancelTurn,
                        )
                    } else {
                        ComposerCircleButton(
                            icon = Icons.Rounded.ArrowUpward,
                            contentDescription = "Send",
                            tint = if (canSend) colors.inkInverse else colors.inkMuted,
                            containerColor = if (canSend) colors.signalSky else colors.stratumRaised,
                            enabled = canSend,
                            onClick = {
                                if (canSend) {
                                    onSendPrompt(draftText.trim())
                                }
                            },
                        )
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
                availableCommands = sessionState.availableCommands,
                onCamera = {
                    showComposerSheet = false
                    launchCameraCapture()
                },
                onPhotos = {
                    showComposerSheet = false
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onFiles = {
                    showComposerSheet = false
                    filePickerLauncher.launch(arrayOf("*/*"))
                },
                onQuickNote = {
                    showComposerSheet = false
                    quickNoteTitle = ""
                    quickNoteBody = ""
                    showQuickNoteDialog = true
                },
                onSlashCommands = {
                    showComposerSheet = false
                    if (!draftText.startsWith("/")) {
                        onDraftChange("/")
                    }
                },
                onProjectAtFile = {
                    showComposerSheet = false
                    fileFilter = ""
                    showFilePickerSheet = true
                    onFetchRemoteFiles("")
                },
            )
        }
    }

    if (showQuickNoteDialog) {
        AlertDialog(
            onDismissRequest = { showQuickNoteDialog = false },
            containerColor = colors.stratumBase,
            title = { Text("Quick Note", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = quickNoteTitle,
                        onValueChange = { quickNoteTitle = it },
                        label = { Text("Title") },
                        placeholder = { Text("Meeting notes, idea...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = quickNoteBody,
                        onValueChange = { quickNoteBody = it },
                        label = { Text("Note") },
                        placeholder = { Text("Write a note saved to /root/agynt/notes/...") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCreateQuickNote(quickNoteTitle, quickNoteBody)
                        showQuickNoteDialog = false
                    },
                    enabled = quickNoteBody.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Save note")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showQuickNoteDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
            },
        )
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
                sessionState = sessionState,
                bootstrapLogs = bootstrapLogs,
                onPruneBackups = onPruneBackups,
                onSignOut = {
                    showDiagnostics = false
                    onSignOut()
                },
            )
        }
    }

    if (showDiffSheet) {
        DiffViewerSheet(
            title = "Files Changed · ${projectHostLabel ?: "Remote"}",
            rawDiff = remoteDiffText,
            isLoading = remoteDiffLoading,
            errorMessage = remoteDiffError,
            onDismiss = { showDiffSheet = false },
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
                Text("Insert @file", style = MaterialTheme.typography.titleLarge, color = colors.inkPrimary)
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
                    Text("Searching via SSH...", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        remoteFiles.forEach { filePath ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .clickable {
                                        val prefix = if (draftText.isEmpty() || draftText.endsWith(" ")) "" else " "
                                        onDraftChange("$draftText$prefix@$filePath ")
                                        showFilePickerSheet = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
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
}

@Composable
private fun HandoffLinkCard(
    card: TimelineItem.HandoffCard,
    onOpen: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.signalEmeraldDim)
            .border(1.dp, colors.signalEmerald, AgyntShapes.cardRow)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = colors.signalEmerald, modifier = Modifier.size(18.dp))
            Text(
                text = "Project handoff · ${card.hostLabel}",
                style = MaterialTheme.typography.labelLarge,
                color = colors.signalEmerald,
            )
        }
        Text(card.workspacePath, style = AgyntTextStyles.monoMicro, color = colors.inkSecondary)
        Text(card.promptPreview, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Button(
            onClick = onOpen,
            shape = AgyntShapes.pill,
            modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.signalEmerald, contentColor = colors.inkInverse),
        ) {
            Text("Open Project →")
        }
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
            text = "Model & Effort",
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPrimary,
        )
        if (options.isEmpty()) {
            Text(
                text = "Send a message first to wake the local runtime and load available options.",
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

@Composable
private fun ChatUserBubble(
    text: String,
    attachments: List<ComposerAttachment> = emptyList(),
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(AgyntShapes.userBubble)
                .background(colors.stratumUser)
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
                    text = text,
                    style = AgyntTextStyles.bodyProse,
                    color = colors.inkPrimary,
                )
            }
        }
    }
}

@Composable
private fun UserBubbleAttachmentBadge(attachment: ComposerAttachment) {
    val colors = AgyntTheme.colors
    val thumb = remember(attachment.localPath, attachment.isImage) {
        if (attachment.isImage) decodeSmallThumbnail(attachment.localPath, 96) else null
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
        if (thumb != null) {
            Image(
                bitmap = thumb,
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
            .clickable(enabled = enabled, onClick = onClick),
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
                contentDescription = contentDescription,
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
    val thumb = remember(attachment.localPath, attachment.isImage) {
        if (attachment.isImage) decodeSmallThumbnail(attachment.localPath, 72) else null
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
        if (thumb != null) {
            Image(
                bitmap = thumb,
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
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove ${attachment.displayName}",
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
            text = "Dictating into draft · tap mic to stop",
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(bg)
            .border(1.dp, accent.copy(alpha = 0.45f), AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isInfo) Icons.Rounded.EditNote else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
    }
}

@Composable
private fun SlashCommandAutocompleteCard(
    commands: List<AvailableCommand>,
    onSelect: (AvailableCommand) -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow)
            .padding(vertical = 4.dp)
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        commands.forEach { cmd ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable { onSelect(cmd) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = colors.signalViolet,
                    modifier = Modifier.size(16.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "/${cmd.name.removePrefix("/")}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalSky,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (cmd.description.isNotBlank()) {
                        Text(
                            text = cmd.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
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
                label = "Slash commands",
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
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 84.dp)
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow)
            .clickable(onClick = onClick)
            .padding(14.dp),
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
) {
    val colors = AgyntTheme.colors
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumBase),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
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
                    text = body,
                    style = if (mono) AgyntTextStyles.monoCode else MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun ChatNoticeBanner(message: String, isError: Boolean) {
    val colors = AgyntTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(if (isError) colors.signalCrimsonDim else colors.stratumRaised)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) colors.signalCrimson else colors.inkSecondary,
        )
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
        Text(
            text = if (guard.isSensitive) "Sensitive action · one-time approval only" else "Phone action approval",
            style = MaterialTheme.typography.labelLarge,
            color = accent,
        )
        Text(
            text = guard.headline,
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .padding(10.dp),
        ) {
            Text(
                text = if (showRaw) guard.rawArgsJson else guard.summary,
                style = if (showRaw) AgyntTextStyles.monoCode else MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
        }
        TextButton(
            onClick = { showRaw = !showRaw },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(if (showRaw) "Hide details" else "Details")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onResolve(ActionGuardDecision.DENY) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Deny", color = colors.signalCrimson)
            }
            if (!guard.isSensitive) {
                OutlinedButton(
                    onClick = { onResolve(ActionGuardDecision.ALLOW_ALWAYS) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Always")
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
                Text("Allow once")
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
        Text(
            text = "Action approval required",
            style = MaterialTheme.typography.labelLarge,
            color = colors.signalAmber,
        )
        Text(
            text = permission.title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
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
            TextButton(onClick = { showRaw = !showRaw }) {
                Text(if (showRaw) "Hide details" else "Details")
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
                Text("Deny", color = colors.signalCrimson)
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
                Text("Allow once")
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
        Text(
            text = question.message,
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
        )
        question.fields.forEach { field ->
            if (field.choices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(field.title, style = MaterialTheme.typography.labelLarge, color = colors.inkSecondary)
                    field.choices.forEach { (value, label) ->
                        val selected = answers[field.key] == value
                        Surface(
                            onClick = { answers[field.key] = value },
                            shape = AgyntShapes.compactRow,
                            color = if (selected) colors.signalSkyDim else colors.stratumRaised,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) colors.signalSky else colors.inkPrimary,
                                )
                            }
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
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
                Text("Submit")
            }
        }
    }
}

@Composable
private fun ChatDiagnosticsSheet(
    bootstrapState: BootstrapState.Ready,
    sessionState: SessionUiState,
    bootstrapLogs: List<String>,
    onPruneBackups: () -> Unit,
    onSignOut: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val storage = bootstrapState.storage

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Runtime Diagnostics",
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPrimary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.cardRow)
                .background(colors.stratumRaised)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DiagMetricRow("agy version", bootstrapState.agyVersion)
            DiagMetricRow("ACP server", sessionState.agyServerVersion ?: "sleeping")
            DiagMetricRow("Bootstrap time", bootstrapState.bootstrapElapsedMs?.let { "${it} ms" } ?: "—")
            DiagMetricRow("Debian rootfs", formatMbDiag(storage.rootfsBytes))
            DiagMetricRow("agy binary", formatMbDiag(storage.agyBinaryBytes))
            DiagMetricRow("Old agy backups", formatMbDiag(storage.oldBackupsBytes))
            DiagMetricRow("Home & memory", formatMbDiag(storage.homeBytes))
            DiagMetricRow("Cache", formatMbDiag(storage.cacheBytes))
            DiagMetricRow("Total", formatMbDiag(storage.totalBytes))
            DiagMetricRow("Context usage", "${sessionState.usage.used} / ${sessionState.usage.size}")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onPruneBackups,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Prune backups")
            }
            OutlinedButton(
                onClick = onSignOut,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Logout,
                    contentDescription = null,
                    tint = colors.signalCrimson,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Sign out", color = colors.signalCrimson)
            }
        }

        Text(
            text = "ACP stderr tail (redacted)",
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .padding(12.dp),
        ) {
            Text(
                text = sessionState.stderrTail.joinToString("\n").ifBlank { "No stderr output." },
                style = AgyntTextStyles.monoCode,
                color = colors.inkSecondary,
            )
        }

        Text(
            text = "Bootstrap log (redacted)",
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .padding(12.dp),
        ) {
            Text(
                text = bootstrapLogs.takeLast(20).joinToString("\n").ifBlank { "No bootstrap logs." },
                style = AgyntTextStyles.monoCode,
                color = colors.inkSecondary,
            )
        }
        Spacer(Modifier.height(16.dp))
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
