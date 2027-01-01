package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationSearchHit
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState

internal fun mergeHubConversations(
    conversations: List<ConversationRecord>,
    projectConversations: List<ConversationRecord>,
    modeFilter: ChatModeFilter,
): List<ConversationRecord> {
    val byId = LinkedHashMap<String, ConversationRecord>(conversations.size + projectConversations.size)
    conversations.forEach { byId[it.conversationId] = it }
    projectConversations.forEach { byId.putIfAbsent(it.conversationId, it) }
    return byId.values
        .filter { modeFilter.matchesMode(it.mode) }
        .sortedWith(
            compareByDescending<ConversationRecord> { it.isPinned }
                .thenByDescending { it.updatedAt },
        )
}

internal fun formatProjectModeTag(conversation: ConversationRecord): String? = when (conversation.mode) {
    ConversationRecord.MODE_PROJECT_SSH -> {
        val folder = conversation.workspacePath
            .trimEnd('/')
            .substringAfterLast('/')
            .trim()
            .takeIf { it.isNotEmpty() && it != "~" }
        if (folder != null) "SSH · $folder" else "SSH"
    }
    ConversationRecord.MODE_PROJECT_CLOUD -> {
        val workspace = conversation.workspacePath
            .trim()
            .takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
        if (workspace != null) "Cloud · $workspace" else "Cloud"
    }
    else -> null
}

@Composable
fun ChatsHubScreen(
    runtimeAwake: Boolean,
    conversations: List<ConversationRecord>,
    projectConversations: List<ConversationRecord> = emptyList(),
    personas: List<PersonaRecord> = emptyList(),
    selectedConversationId: String? = null,
    isTwoPane: Boolean = false,
    modeFilter: ChatModeFilter,
    searchQuery: String,
    searchResults: List<ConversationSearchHit>,
    unreadInboxCount: Int,
    statusMessage: String?,
    noticeSeverity: NoticeSeverity? = null,
    voiceRecoveryBanner: VoiceRecoveryBannerState? = null,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit = {},
    onDismissVoiceRecoveryBanner: () -> Unit = {},
    onNewChat: () -> Unit,
    onStartVoiceMode: () -> Unit,
    onOpenInbox: () -> Unit,
    onMarkAllInboxRead: () -> Unit,
    onStartWithPrompt: (String) -> Unit,
    onSelectModeFilter: (ChatModeFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenSearchResult: (ConversationSearchHit) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onExportConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onClearStatusMessage: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var renameTarget by remember { mutableStateOf<ConversationRecord?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ConversationRecord?>(null) }

    val isSearching = searchQuery.isNotBlank()
    val filteredConversations = remember(conversations, projectConversations, modeFilter) {
        mergeHubConversations(
            conversations = conversations,
            projectConversations = projectConversations,
            modeFilter = modeFilter,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Agynt",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (runtimeAwake) colors.signalEmerald else colors.signalAmber),
                    )
                    Text(
                        text = if (runtimeAwake) {
                            "On Device · Active"
                        } else {
                            "On Device · Ready"
                        },
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onStartVoiceMode,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.signalVioletDim),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = "Start Voice Mode",
                        tint = colors.signalViolet,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Button(
                    onClick = onNewChat,
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "New Chat",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Full-width pill search bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(AgyntShapes.pill)
                .background(colors.stratumBase)
                .border(
                    width = 1.dp,
                    color = if (isSearching) colors.signalSky else colors.hairline,
                    shape = AgyntShapes.pill,
                )
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = if (isSearching) colors.signalSky else colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Search chats...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.inkMuted,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.inkPrimary),
                    cursorBrush = SolidColor(colors.signalSky),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isSearching) {
                IconButton(
                    onClick = { onSearchQueryChange("") },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Mode filter chips (All / Assistant / Projects)
        AgyntSelectableTabBar(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChatModeFilter.entries.forEach { filter ->
                val selected = modeFilter == filter
                AgyntSelectableTab(
                    selected = selected,
                    onClick = { onSelectModeFilter(filter) },
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(AgyntShapes.pill)
                            .background(if (selected) colors.signalSkyDim else colors.stratumBase)
                            .border(
                                width = 1.dp,
                                color = if (selected) colors.signalSky else colors.hairline,
                                shape = AgyntShapes.pill,
                            )
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.signalSky else colors.inkSecondary,
                        )
                    }
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            val resolvedSeverity = noticeSeverity ?: ScopedNoticeChannel.inferSeverity(statusMessage)
            AccessibleStatusBanner(
                severity = resolvedSeverity,
                containerColor = colors.signalSkyDim,
                borderColor = colors.signalSky.copy(alpha = 0.35f),
                contentPadding = PaddingValues(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                modifier = Modifier.padding(bottom = 12.dp),
                trailing = {
                    TextButton(
                        onClick = onClearStatusMessage,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Dismiss", color = colors.signalSky)
                    }
                },
            ) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                )
            }
        }

        voiceRecoveryBanner?.let { banner ->
            VoiceRecoveryBanner(
                banner = banner,
                onAction = { onVoiceRecoveryAction(banner.action) },
                onDismiss = onDismissVoiceRecoveryBanner,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        if (unreadInboxCount > 0 && !isSearching) {
            AgyntActionRow(
                onClick = onOpenInbox,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalAmberDim),
                contentPadding = PaddingValues(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Inbox,
                    contentDescription = null,
                    tint = colors.signalAmber,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (unreadInboxCount == 1) "1 unread alert in Inbox" else "$unreadInboxCount unread alerts in Inbox",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.signalAmber,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onMarkAllInboxRead,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Mark read", color = colors.signalAmber)
                }
            }
        }

        if (isSearching) {
            if (searchResults.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 8.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "No matching chats",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Try another keyword or switch the mode filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                    Spacer(Modifier.height(16.dp))
                    TextButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Clear search", color = colors.signalSky)
                    }
                    Spacer(Modifier.height(80.dp))
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 108.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(searchResults, key = { it.conversation.conversationId }) { hit ->
                        ConversationRowCard(
                            conversation = hit.conversation,
                            searchHit = hit,
                            isSelected = selectedConversationId != null &&
                                hit.conversation.conversationId == selectedConversationId,
                            onClick = { onOpenSearchResult(hit) },
                            onTogglePin = { onTogglePin(hit.conversation.conversationId, !hit.conversation.isPinned) },
                            onRename = {
                                renameTarget = hit.conversation
                                renameText = hit.conversation.title
                            },
                            onExport = { onExportConversation(hit.conversation.conversationId) },
                            onDelete = { deleteTarget = hit.conversation },
                        )
                    }
                }
            }
        } else if (filteredConversations.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (modeFilter == ChatModeFilter.PROJECTS) {
                    Text(
                        text = "No project chats yet",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Start a remote SSH or Cloud session from the Projects tab.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else if (isTwoPane) {
                    Text(
                        text = "No chats yet",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Start a new chat or pick a prompt from the canvas.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else {
                    Text(
                        text = "How can I help?",
                        style = MaterialTheme.typography.displaySmall,
                        color = colors.inkPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Private on-device chats backed by your Markdown memory.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                    Spacer(Modifier.height(24.dp))
                    StarterPromptChips(onSelectPrompt = onStartWithPrompt)
                }
                Spacer(Modifier.height(80.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 108.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(filteredConversations, key = { it.conversationId }) { convo ->
                    val badgePersona = if (convo.mode == ConversationRecord.MODE_ASSISTANT_LOCAL) {
                        val resolvedSlug = convo.agentId?.takeIf { it.isNotBlank() } ?: BuiltinPersonas.SLUG_AGYNT
                        personas.firstOrNull { it.slug == resolvedSlug }
                            ?: personas.firstOrNull { it.isDefaultAgynt }
                    } else {
                        null
                    }
                    ConversationRowCard(
                        conversation = convo,
                        searchHit = null,
                        persona = badgePersona,
                        isSelected = selectedConversationId != null &&
                            convo.conversationId == selectedConversationId,
                        onClick = { onOpenConversation(convo.conversationId) },
                        onTogglePin = { onTogglePin(convo.conversationId, !convo.isPinned) },
                        onRename = {
                            renameTarget = convo
                            renameText = convo.title
                        },
                        onExport = { onExportConversation(convo.conversationId) },
                        onDelete = { deleteTarget = convo },
                    )
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = colors.stratumRaised,
            title = { Text("Rename chat", color = colors.inkPrimary) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameConversation(target.conversationId, renameText)
                        renameTarget = null
                    },
                    enabled = renameText.isNotBlank(),
                ) {
                    Text("Save", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = colors.stratumRaised,
            title = { Text("Delete chat?", color = colors.inkPrimary) },
            text = {
                Text(
                    "\"${target.title}\" and its local message cache will be removed from this device.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteConversation(target.conversationId)
                        deleteTarget = null
                    },
                ) {
                    Text("Delete", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationRecord,
    searchHit: ConversationSearchHit?,
    persona: PersonaRecord? = null,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }

    val isProject = conversation.mode == ConversationRecord.MODE_PROJECT_SSH ||
        conversation.mode == ConversationRecord.MODE_PROJECT_CLOUD
    val isCloud = conversation.mode == ConversationRecord.MODE_PROJECT_CLOUD
    val projectModeTag = remember(conversation.mode, conversation.workspacePath) {
        formatProjectModeTag(conversation)
    }

    AgyntActionRow(
        onClick = onClick,
        stateDescription = if (isSelected) "Selected" else null,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("conversation_card_${conversation.conversationId}")
            .semantics {
                if (isSelected) {
                    selected = true
                }
            }
            .clip(AgyntShapes.cardRow)
            .background(if (isSelected) colors.signalSkyDim else colors.stratumBase)
            .border(1.dp, if (isSelected) colors.signalSky else colors.hairline, AgyntShapes.cardRow),
        contentPadding = PaddingValues(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (conversation.isPinned) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = "Pinned",
                        tint = colors.signalAmber,
                        modifier = Modifier.size(15.dp),
                    )
                } else if (isProject) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (conversation.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                                    colors.signalViolet
                                } else {
                                    colors.signalEmerald
                                },
                            ),
                    )
                }
                Text(
                    text = if (searchHit != null) {
                        ChatFindEngine.buildHighlightedText(
                            text = conversation.title,
                            terms = searchHit.matchedTerms,
                            highlightInk = colors.signalSky,
                            highlightBg = colors.signalSkyDim,
                        )
                    } else {
                        androidx.compose.ui.text.AnnotatedString(conversation.title)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (persona != null) {
                    PersonaBadgePill(persona = persona)
                }
            }
            if (projectModeTag != null || searchHit != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (projectModeTag != null) {
                        Box(
                            modifier = Modifier
                                .clip(AgyntShapes.pill)
                                .background(if (isCloud) colors.signalVioletDim else colors.signalEmeraldDim)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = projectModeTag,
                                style = AgyntTextStyles.monoMicro,
                                color = if (isCloud) colors.signalViolet else colors.signalEmerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (searchHit != null) {
                        Text(
                            text = if (searchHit.matchCount == 1) "1 match" else "${searchHit.matchCount} matches",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                        )
                    }
                }
            }

            if (searchHit != null && searchHit.snippet.isNotBlank()) {
                Text(
                    text = ChatFindEngine.buildHighlightedText(
                        text = searchHit.snippet,
                        terms = searchHit.matchedTerms,
                        highlightInk = colors.signalSky,
                        highlightBg = colors.signalSkyDim,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (conversation.preview.isNotBlank()) {
                val previewText = remember(conversation.preview, 160) {
                    AgyntMarkdownParser.toPlainPreview(conversation.preview, 160)
                }
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Chat options",
                    tint = colors.inkMuted,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.stratumRaised,
            ) {
                DropdownMenuItem(
                    text = { Text(if (conversation.isPinned) "Unpin" else "Pin") },
                    leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
                    onClick = {
                        menuExpanded = false
                        onTogglePin()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Rename") },
                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Export") },
                    leadingIcon = { Icon(Icons.Rounded.IosShare, contentDescription = null) },
                    onClick = {
                        menuExpanded = false
                        onExport()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = colors.signalCrimson) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson)
                    },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}
