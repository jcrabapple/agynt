package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

private val starterPrompts = listOf(
    "Summarize what's in my memory files",
    "Help me plan a focused afternoon",
    "Draft a quick note about today's priorities",
)

@Composable
fun ChatsHubScreen(
    agyVersion: String,
    runtimeAwake: Boolean,
    conversations: List<ConversationRecord>,
    unreadInboxCount: Int,
    statusMessage: String? = null,
    onClearStatusMessage: () -> Unit = {},
    onNewChat: () -> Unit,
    onStartVoiceMode: () -> Unit,
    onOpenInbox: () -> Unit,
    onMarkAllInboxRead: () -> Unit,
    onStartWithPrompt: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var renameTarget by remember { mutableStateOf<ConversationRecord?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ConversationRecord?>(null) }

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
                .padding(top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Agynt",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.inkPrimary,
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
                            "On Device · agy $agyVersion · Running"
                        } else {
                            "On Device · agy $agyVersion · Sleeping"
                        },
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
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
                    Text("New Chat", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalSkyDim)
                    .border(1.dp, colors.signalSky.copy(alpha = 0.35f), AgyntShapes.compactRow)
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onClearStatusMessage,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Dismiss", color = colors.signalSky)
                }
            }
        }

        if (unreadInboxCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalAmberDim)
                    .clickable(onClick = onOpenInbox)
                    .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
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

        if (conversations.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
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
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    starterPrompts.forEach { prompt ->
                        Surface(
                            onClick = { onStartWithPrompt(prompt) },
                            shape = AgyntShapes.cardRow,
                            color = colors.stratumBase,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .border(1.dp, colors.hairline, AgyntShapes.cardRow),
                        ) {
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.inkPrimary,
                                )
                            }
                        }
                    }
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
                items(conversations, key = { it.conversationId }) { convo ->
                    ConversationRowCard(
                        conversation = convo,
                        onClick = { onOpenConversation(convo.conversationId) },
                        onTogglePin = { onTogglePin(convo.conversationId, !convo.isPinned) },
                        onRename = {
                            renameTarget = convo
                            renameText = convo.title
                        },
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
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumBase)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (conversation.preview.isNotBlank()) {
                Text(
                    text = AgyntMarkdownParser.toPlainPreview(conversation.preview, 160),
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
