package us.snakepit.agynt.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.PendingQuestion
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpikeChatScreen(
    bootstrapState: BootstrapState.Ready,
    sessionState: SessionUiState,
    bootstrapLogs: List<String>,
    onSendPrompt: (String) -> Unit,
    onCancelTurn: () -> Unit,
    onNewChat: () -> Unit,
    onResolvePermission: (String, PermissionDecision, String?) -> Unit,
    onResolveQuestion: (String, String, Map<String, JsonElement>) -> Unit,
    onPruneBackups: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshStorage: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var draft by rememberSaveable { mutableStateOf("") }
    var showDiagnostics by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(sessionState.items.size) {
        if (sessionState.items.isNotEmpty()) {
            listState.animateScrollToItem(sessionState.items.lastIndex)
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
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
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
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(colors.signalAmber),
                    )
                    Text(
                        text = "On Device · agy ${bootstrapState.agyVersion}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                        maxLines = 1,
                    )
                }
            }
            IconButton(
                onClick = {
                    onRefreshStorage()
                    showDiagnostics = true
                },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.stratumRaised),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "Diagnostics",
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = onNewChat,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.stratumRaised),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "New Chat",
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(22.dp),
                )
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
                            .padding(top = 64.dp, bottom = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Agynt is ready",
                            style = MaterialTheme.typography.displaySmall,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Running locally via Debian proot + agy acp --stdio",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                        )
                    }
                }
            }

            items(sessionState.items, key = { it.id }) { item ->
                when (item) {
                    is TimelineItem.UserMessage -> UserBubble(item.text)
                    is TimelineItem.AssistantMessage -> AssistantProse(item.text)
                    is TimelineItem.ThoughtBlock -> ExpandableChipCard(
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
                    is TimelineItem.ToolCallBlock -> ExpandableChipCard(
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
                    is TimelineItem.SystemNotice -> NoticeBanner(item.message, item.isError)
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
                            text = if (sessionState.status == "connecting") "Starting local agy..." else "Thinking...",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }
            }
        }

        // Docked non-blocking approval / question gates + 28.dp composer capsule
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            sessionState.pendingPermission?.let { perm ->
                PermissionGateCard(
                    permission = perm,
                    onResolve = { decision, optionId ->
                        onResolvePermission(perm.requestId, decision, optionId)
                    },
                )
            }
            sessionState.pendingQuestion?.let { question ->
                QuestionGateCard(
                    question = question,
                    onSubmit = { content ->
                        onResolveQuestion(question.requestId, "accept", content)
                    },
                    onCancel = {
                        onResolveQuestion(question.requestId, "cancel", emptyMap())
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.dock)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.dock)
                    .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp, max = 140.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Message Agynt...",
                            style = AgyntTextStyles.bodyProse,
                            color = colors.inkMuted,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = AgyntTextStyles.bodyProse.copy(color = colors.inkPrimary),
                        cursorBrush = SolidColor(colors.signalSky),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (isStreaming) {
                    IconButton(
                        onClick = onCancelTurn,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(colors.signalCrimsonDim),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop",
                            tint = colors.signalCrimson,
                        )
                    }
                } else {
                    IconButton(
                        onClick = {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                draft = ""
                                onSendPrompt(text)
                            }
                        },
                        enabled = draft.isNotBlank(),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (draft.isNotBlank()) colors.signalSky else colors.stratumRaised),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowUpward,
                            contentDescription = "Send",
                            tint = if (draft.isNotBlank()) colors.inkInverse else colors.inkMuted,
                        )
                    }
                }
            }
        }
    }

    if (showDiagnostics) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnostics = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            DiagnosticsSheetContent(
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
}

@Composable
private fun UserBubble(text: String) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(AgyntShapes.userBubble)
                .background(colors.stratumUser)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = text,
                style = AgyntTextStyles.bodyProse,
                color = colors.inkPrimary,
            )
        }
    }
}

@Composable
private fun AssistantProse(text: String) {
    val colors = AgyntTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = AgyntTextStyles.bodyProse,
            color = colors.inkPrimary,
        )
    }
}

@Composable
private fun ExpandableChipCard(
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
private fun NoticeBanner(message: String, isError: Boolean) {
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
private fun PermissionGateCard(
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
private fun QuestionGateCard(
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
private fun DiagnosticsSheetContent(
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
            MetricRow("agy version", bootstrapState.agyVersion)
            MetricRow("ACP server", sessionState.agyServerVersion ?: "connecting")
            MetricRow("Bootstrap time", bootstrapState.bootstrapElapsedMs?.let { "${it} ms" } ?: "—")
            MetricRow("Debian rootfs", formatMb(storage.rootfsBytes))
            MetricRow("agy binary", formatMb(storage.agyBinaryBytes))
            MetricRow("Old agy backups", formatMb(storage.oldBackupsBytes))
            MetricRow("Home & memory", formatMb(storage.homeBytes))
            MetricRow("Cache", formatMb(storage.cacheBytes))
            MetricRow("Context usage", "${sessionState.usage.used} / ${sessionState.usage.size}")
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
                Icon(Icons.Rounded.Logout, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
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
private fun MetricRow(label: String, value: String) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
        Text(text = value, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
    }
}

private fun formatMb(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))
