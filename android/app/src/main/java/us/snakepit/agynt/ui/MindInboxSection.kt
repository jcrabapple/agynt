package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import us.snakepit.agynt.R
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.RoutineTriggerDispatcher
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MindInboxSection(
    state: MindInboxUiState,
    actions: MindInboxActions,
    memoryState: MindMemoryUiState,
    memoryActions: MindMemoryActions,
    enabledToolGroups: Set<PhoneToolGroup>,
    mcpServers: List<McpServerRecord>,
    notificationListenerConnected: Boolean = false,
    notificationListenerEnabledInSettings: Boolean = false,
    saveCoordinator: MindSaveCoordinator,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val scope = rememberCoroutineScope()

    var showRoutineEditorSheet by rememberSaveable { mutableStateOf(false) }
    var editingRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingRoutine = editingRoutineId?.let { id -> state.routines.firstOrNull { it.routineId == id } }
    var historyRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val historyRoutine = historyRoutineId?.let { id -> state.routines.firstOrNull { it.routineId == id } }
    var editingPersonaId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingPersona = editingPersonaId?.let { id -> memoryState.personas.firstOrNull { it.personaId == id } }
    var editingPersonaInstructions by rememberSaveable { mutableStateOf("") }
    var openPersonaJob by remember { mutableStateOf<Job?>(null) }
    var pendingDeleteRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteRoutine = pendingDeleteRoutineId?.let { id -> state.routines.firstOrNull { it.routineId == id } }
    var pendingDeleteInboxItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteInboxItem = pendingDeleteInboxItemId?.let { id -> state.inboxItems.firstOrNull { it.itemId == id } }

    LaunchedEffect(saveCoordinator.lastCompletedSave) {
        val completed = saveCoordinator.lastCompletedSave ?: return@LaunchedEffect
        when (completed.kind) {
            PendingMindSave.ROUTINE -> showRoutineEditorSheet = false
            PendingMindSave.PERSONA_EDIT -> editingPersonaId = null
            else -> Unit
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Inbox (all loaded items, no 8-item truncation)
        item(key = "inbox_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Inbox,
                                contentDescription = null,
                                tint = colors.signalAmber,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (state.unreadInboxCount > 0) "Inbox (${state.unreadInboxCount} unread)" else "Inbox",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.inkPrimary,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        if (state.inboxItems.isNotEmpty()) {
                            Text(
                                text = if (state.inboxItems.size == 1) "Showing 1 item" else "Showing ${state.inboxItems.size} items",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                        }
                    }
                    if (state.unreadInboxCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            TextButton(
                                onClick = actions.onPlayBriefings,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = colors.signalEmerald,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Play briefings", color = colors.signalEmerald)
                            }
                            TextButton(
                                onClick = actions.onMarkAllInboxRead,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Mark all read", color = colors.signalSky)
                            }
                        }
                    }
                }
                if (state.inboxItems.isEmpty()) {
                    Text(
                        text = "Routine briefings and remote push alerts will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else {
                    state.inboxItems.forEach { item ->
                        val timestampLabel = remember(item.createdAt) {
                            formatShortRelativeTimestamp(item.createdAt)
                        }
                        AgyntActionRow(
                            onClick = { actions.onOpenInboxItem(item) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(if (item.isRead) colors.stratumRaised else colors.signalAmberDim)
                                .border(
                                    width = if (item.isRead) 0.dp else 1.dp,
                                    color = if (item.isRead) colors.hairline.copy(alpha = 0f) else colors.signalAmber.copy(alpha = 0.28f),
                                    shape = AgyntShapes.compactRow,
                                ),
                            contentPadding = PaddingValues(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (!item.isRead) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(colors.signalAmber),
                                            )
                                        }
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (item.isRead) colors.inkPrimary else colors.signalAmber,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (timestampLabel.isNotBlank()) {
                                        Text(
                                            text = timestampLabel,
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkMuted,
                                            modifier = Modifier.padding(start = 8.dp, end = 6.dp),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    val summaryPreview = remember(item.summaryMarkdown, 180) {
                                        AgyntMarkdownParser.toPlainPreview(item.summaryMarkdown, 180)
                                    }
                                    Text(
                                        text = summaryPreview,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { actions.onPlayBriefingItem(item) },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.PlayArrow,
                                            contentDescription = "Play briefing",
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (!item.isRead) {
                                        TextButton(
                                            onClick = { actions.onMarkInboxRead(item.itemId) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text("Read", color = colors.signalSky)
                                        }
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteInboxItemId = item.itemId },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Delete alert",
                                            tint = colors.inkMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            val itemStagedActions = state.stagedActionsByInboxItem[item.itemId].orEmpty()
                            if (itemStagedActions.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp, end = 6.dp, bottom = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    itemStagedActions.forEach { action ->
                                        StagedActionProposalCard(
                                            action = action,
                                            isExecuting = action.actionId in state.executingStagedActionIds ||
                                                action.status == StagedActionRecord.STATUS_EXECUTING,
                                            isInsideReadCard = item.isRead,
                                            onApprove = { actions.onApproveStagedAction(action.actionId) },
                                            onAlwaysAllow = { actions.onAlwaysAllowStagedAction(action.actionId) },
                                            onDismiss = { actions.onDismissStagedAction(action.actionId) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Scheduled Routines
        item(key = "routines_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Schedule, contentDescription = null, tint = colors.signalEmerald, modifier = Modifier.size(18.dp))
                        Text(
                            stringResource(R.string.mind_scheduled_routines_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    TextButton(
                        onClick = {
                            editingRoutineId = null
                            saveCoordinator.onClearInlineError()
                            showRoutineEditorSheet = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
                if (state.routines.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "Schedule recurring check-ins like a Morning Briefing. Quiet runs skip notifications when nothing needs attention.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                } else {
                    val projectsById = remember(state.pinnedProjects) { state.pinnedProjects.associateBy { it.projectId } }
                    state.routines.forEach { rt ->
                        val isRunning = rt.routineId in state.runningRoutineIds
                        val runCount = state.routineRunCounts[rt.routineId] ?: 0
                        val targetLabel = if (rt.targetMode == ConversationRecord.MODE_PROJECT_SSH) {
                            val proj = rt.projectId?.let { projectsById[it] }
                            if (proj != null) " · SSH: ${proj.label}" else " · SSH (missing)"
                        } else {
                            ""
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AgyntToggleRow(
                                checked = rt.enabled,
                                onCheckedChange = { actions.onToggleRoutineEnabled(rt.routineId, it) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val routineZone = RoutineScheduler.resolveZoneId(rt.timezoneId)
                                    val tzSuffix = rt.timezoneId?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                    val limitSuffix = rt.maxRuns?.let { " · ${rt.completedRuns}/$it runs" }.orEmpty()
                                    Text(rt.title, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                                    val constraintPolicyLabel = if (rt.requireWifi || rt.requireCharging) {
                                        if (rt.waitsForConstraints) {
                                            val hours = (rt.expiryMinutes / 60).coerceAtLeast(1)
                                            " · Wait ${hours}h"
                                        } else {
                                            " · Skip if unmet"
                                        }
                                    } else {
                                        ""
                                    }
                                    Text(
                                        text = (if (rt.triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                                            RoutineSchedule.formatScheduleLabel(rt.cronOrSchedule, routineZone) +
                                                tzSuffix +
                                                limitSuffix
                                        } else {
                                            RoutineTriggerDispatcher.formatTriggerLabel(rt)
                                        }) +
                                            targetLabel +
                                            (if (rt.requireWifi) " · Wi-Fi" else "") +
                                            (if (rt.requireCharging) " · Charging" else "") +
                                            constraintPolicyLabel +
                                            (if (rt.silentUnlessNotable) " · News only" else "") +
                                            (if (rt.protectsQuota) " · Quota guard" else ""),
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.signalEmerald,
                                    )
                                }
                            }
                            if (isRunning) {
                                Text(
                                    text = "Running now...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalSky,
                                )
                            } else if (rt.queuedConstraintsUntilIso != null || rt.lastStatus == "queued_constraints") {
                                val expiryCountdown = rt.queuedConstraintsUntilIso?.let {
                                    AgyQuotaParser.formatFriendlyReset(it, System.currentTimeMillis())
                                }
                                val waitingFor = buildList {
                                    if (rt.requireWifi) add("Wi-Fi")
                                    if (rt.requireCharging) add("charging")
                                }.joinToString(" + ").ifEmpty { "constraints" }
                                Text(
                                    text = if (expiryCountdown != null) {
                                        "Queued for $waitingFor · expires $expiryCountdown"
                                    } else {
                                        rt.lastSummary ?: "Queued until $waitingFor is met"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    maxLines = 2,
                                )
                            } else if (rt.deferredUntilIso != null || rt.lastStatus == "deferred_quota") {
                                val deferReset = rt.deferredUntilIso?.let {
                                    AgyQuotaParser.formatFriendlyReset(it, System.currentTimeMillis())
                                }
                                Text(
                                    text = if (deferReset != null) {
                                        "Deferred for quota · Next wakeup: $deferReset"
                                    } else {
                                        rt.lastSummary ?: "Deferred until quota resets"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    maxLines = 2,
                                )
                            } else if (!rt.lastSummary.isNullOrBlank()) {
                                val displayedSummary = if (rt.lastStatus == "error") {
                                    rt.lastSummary
                                } else {
                                    remember(rt.lastSummary, 180) {
                                        AgyntMarkdownParser.toPlainPreview(rt.lastSummary, 180)
                                    }
                                }
                                val statusPrefix = when (rt.lastStatus) {
                                    "error" -> "Failed"
                                    "silent" -> "Quiet run"
                                    "cancelled" -> "Stopped"
                                    "expired_constraints" -> "Expired"
                                    "skipped_constraints" -> "Skipped"
                                    else -> "Last run"
                                }
                                Text(
                                    text = "$statusPrefix: $displayedSummary",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (rt.lastStatus == "error") colors.signalCrimson else colors.inkSecondary,
                                    maxLines = 3,
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (isRunning) {
                                    OutlinedButton(
                                        onClick = { actions.onStopRoutine(rt.routineId) },
                                        border = BorderStroke(1.dp, colors.signalCrimson.copy(alpha = 0.6f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = colors.signalCrimson,
                                        ),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Stop,
                                            contentDescription = null,
                                            tint = colors.signalCrimson,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Stop", color = colors.signalCrimson)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { actions.onRunRoutineNow(rt.routineId) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Run now")
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        editingRoutineId = rt.routineId
                                        saveCoordinator.onClearInlineError()
                                        showRoutineEditorSheet = true
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = colors.signalSky, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit", color = colors.signalSky)
                                }
                                TextButton(
                                    onClick = {
                                        actions.onLoadRoutineRuns(rt.routineId)
                                        historyRoutineId = rt.routineId
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(Icons.Rounded.History, contentDescription = null, tint = colors.inkPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (runCount > 0) "History ($runCount)" else "History",
                                        color = colors.inkPrimary,
                                    )
                                }
                                TextButton(
                                    onClick = { pendingDeleteRoutineId = rt.routineId },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Delete", color = colors.signalCrimson)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRoutineEditorSheet) {
        val isSavingRoutine = saveCoordinator.pendingSave == PendingMindSave.ROUTINE
        RoutineEditorSheet(
            editingRoutine = editingRoutine,
            runCount = editingRoutine?.let { state.routineRunCounts[it.routineId] ?: 0 } ?: 0,
            pinnedProjects = state.pinnedProjects,
            conversations = state.conversations,
            availableSkills = memoryState.skills,
            isSaving = isSavingRoutine,
            externalError = saveCoordinator.inlineError,
            personas = memoryState.personas,
            externalMcpServers = mcpServers,
            notificationAccessAppEnabled = PhoneToolGroup.NOTIFICATIONS in enabledToolGroups,
            notificationListenerReady = notificationListenerConnected || notificationListenerEnabledInSettings,
            onEditPersona = { persona ->
                openPersonaJob?.cancel()
                openPersonaJob = scope.launch {
                    editingPersonaInstructions = memoryActions.onReadPersonaInstructions(persona.slug)
                    saveCoordinator.onClearInlineError()
                    editingPersonaId = persona.personaId
                }
            },
            onDismiss = {
                if (!isSavingRoutine) {
                    showRoutineEditorSheet = false
                    editingRoutineId = null
                    saveCoordinator.onClearInlineError()
                }
            },
            onOpenHistory = { rt ->
                showRoutineEditorSheet = false
                editingRoutineId = null
                saveCoordinator.onClearInlineError()
                actions.onLoadRoutineRuns(rt.routineId)
                historyRoutineId = rt.routineId
            },
            onSave = { draft ->
                saveCoordinator.onRequestNotificationsIfNeeded()
                saveCoordinator.onClearInlineError()
                saveCoordinator.onBeginSave(PendingMindSave.ROUTINE)
                actions.onSaveRoutine(draft)
            },
        )
    }

    historyRoutine?.let { rt ->
        RoutineHistorySheet(
            routine = rt,
            runs = state.activeRoutineRuns.filter { it.routineId == rt.routineId },
            onDismiss = {
                historyRoutineId = null
                actions.onClearRoutineRunsHistory()
            },
            onOpenConversation = { convId ->
                historyRoutineId = null
                actions.onClearRoutineRunsHistory()
                actions.onOpenConversation(convId)
            },
        )
    }

    editingPersona?.let { target ->
        PersonaEditorDialog(
            editingPersona = target,
            initialInstructions = editingPersonaInstructions,
            globalEnabledGroups = enabledToolGroups,
            externalMcpServers = mcpServers,
            modelCatalog = memoryState.modelCatalog,
            snippets = memoryState.promptSnippets,
            onSaveSnippet = memoryActions.onSavePromptSnippet,
            onToggleSnippetEnabled = memoryActions.onTogglePromptSnippetEnabled,
            onDeleteSnippet = memoryActions.onDeletePromptSnippet,
            onDismiss = {
                editingPersonaId = null
                saveCoordinator.onClearInlineError()
            },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions, allowedMcpIds ->
                saveCoordinator.onClearInlineError()
                saveCoordinator.onBeginSave(PendingMindSave.PERSONA_EDIT)
                memoryActions.onSavePersona(
                    target.personaId,
                    displayName,
                    slugInput,
                    description,
                    iconKey,
                    modelId,
                    thoughtLevel,
                    toolGroups,
                    instructions,
                    false,
                    allowedMcpIds,
                )
            },
        )
    }

    pendingDeleteRoutine?.let { rt ->
        AlertDialog(
            onDismissRequest = { pendingDeleteRoutineId = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_delete_routine_title, rt.title), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_delete_routine_body),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteRoutineId = null
                        actions.onDeleteRoutine(rt.routineId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteRoutineId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    pendingDeleteInboxItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDeleteInboxItemId = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_delete_inbox_title), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_delete_inbox_body, item.title),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteInboxItemId = null
                        actions.onDeleteInboxItem(item.itemId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteInboxItemId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

internal val mindClockTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StagedActionProposalCard(
    action: StagedActionRecord,
    isExecuting: Boolean,
    isInsideReadCard: Boolean,
    onApprove: () -> Unit,
    onAlwaysAllow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val nowMs = System.currentTimeMillis()
    val effectiveStatus = when {
        isExecuting -> StagedActionRecord.STATUS_EXECUTING
        action.isExpiredAt(nowMs) -> StagedActionRecord.STATUS_EXPIRED
        else -> action.status
    }
    val containerBg = if (isInsideReadCard) colors.stratumElevated else colors.stratumRaised

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(containerBg)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = action.headline,
                style = MaterialTheme.typography.titleSmall,
                color = colors.inkPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            when (effectiveStatus) {
                StagedActionRecord.STATUS_PENDING -> {
                    Text(
                        text = formatStagedActionExpiry(action.expiresAtMs, nowMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                }
                StagedActionRecord.STATUS_EXECUTING -> {
                    StagedActionStatusBadge(
                        label = "Running",
                        bgColor = colors.signalAmberDim,
                        textColor = colors.signalAmber,
                    )
                }
                StagedActionRecord.STATUS_EXECUTED -> {
                    StagedActionStatusBadge(
                        label = "Executed",
                        bgColor = colors.signalEmeraldDim,
                        textColor = colors.signalEmerald,
                    )
                }
                StagedActionRecord.STATUS_DISMISSED -> {
                    StagedActionStatusBadge(
                        label = "Dismissed",
                        bgColor = colors.signalCrimsonDim,
                        textColor = colors.signalCrimson,
                    )
                }
                StagedActionRecord.STATUS_EXPIRED -> {
                    StagedActionStatusBadge(
                        label = "Expired",
                        bgColor = colors.stratumBase,
                        textColor = colors.inkMuted,
                    )
                }
                StagedActionRecord.STATUS_FAILED -> {
                    StagedActionStatusBadge(
                        label = "Failed",
                        bgColor = colors.signalCrimsonDim,
                        textColor = colors.signalCrimson,
                    )
                }
            }
        }

        if (action.summary.isNotBlank()) {
            Text(
                text = action.summary,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        Box(
            modifier = Modifier
                .clip(AgyntShapes.pill)
                .background(colors.inlineCodeBg)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                text = action.toolName,
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
        }

        if (effectiveStatus == StagedActionRecord.STATUS_PENDING) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onApprove,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalEmerald,
                        contentColor = colors.inkInverse,
                    ),
                    shape = AgyntShapes.compactRow,
                ) {
                    Text("Approve")
                }
                if (action.canSaveScopedRule) {
                    OutlinedButton(
                        onClick = onAlwaysAllow,
                        modifier = Modifier.heightIn(min = 48.dp),
                        border = BorderStroke(1.dp, colors.signalSky),
                        shape = AgyntShapes.compactRow,
                    ) {
                        Text("Always allow for target", color = colors.signalSky)
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Dismiss", color = colors.inkSecondary)
                }
            }
        } else if (!action.resultMessage.isNullOrBlank()) {
            Text(
                text = action.resultMessage,
                style = MaterialTheme.typography.labelSmall,
                color = if (effectiveStatus == StagedActionRecord.STATUS_FAILED) {
                    colors.signalCrimson
                } else {
                    colors.inkMuted
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StagedActionStatusBadge(
    label: String,
    bgColor: androidx.compose.ui.graphics.Color,
    textColor: androidx.compose.ui.graphics.Color,
) {
    Box(
        modifier = Modifier
            .clip(AgyntShapes.pill)
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
        )
    }
}

internal fun formatStagedActionExpiry(expiresAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val remainingMs = expiresAtMs - nowMs
    if (remainingMs <= 0L) return "Expired"
    val totalMinutes = remainingMs / 60_000L
    val hours = totalMinutes / 60L
    return when {
        hours >= 1L -> "Expires in ${hours}h"
        totalMinutes >= 1L -> "Expires in ${totalMinutes}m"
        else -> "Expires soon"
    }
}
