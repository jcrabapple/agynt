package us.snakepit.agynt.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import us.snakepit.agynt.R
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.service.AgyntNotificationListenerService
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel

enum class MindSection(
    val label: String,
    val subtitle: String,
) {
    MEMORY("Memory", "Personal notes, skills, and personas"),
    INBOX("Inbox", "Briefings, staged actions, and routines"),
    TOOLS("Tools", "Phone tools, web search, and MCP servers"),
    SETTINGS("Settings", "Appearance, backup, alerts, and runtime"),
}

internal enum class PendingMindSave {
    MEMORY_EDIT,
    NEW_NOTE,
    SKILL_EDIT,
    NEW_SKILL,
    SKILL_IMPORT,
    ROUTINE,
    PERSONA_CREATE,
    PERSONA_EDIT,
}

internal fun isMindSaveSuccess(kind: PendingMindSave, statusMessage: String): Boolean = when (kind) {
    PendingMindSave.MEMORY_EDIT -> statusMessage.startsWith("Saved ")
    PendingMindSave.NEW_NOTE -> statusMessage.startsWith("Created ")
    PendingMindSave.SKILL_EDIT -> statusMessage.startsWith("Saved skill ")
    PendingMindSave.NEW_SKILL -> statusMessage.startsWith("Created skill ")
    PendingMindSave.SKILL_IMPORT -> statusMessage.startsWith("Imported ")
    PendingMindSave.ROUTINE -> statusMessage.startsWith("Updated \"") ||
        statusMessage.startsWith("Scheduled \"") ||
        statusMessage.startsWith("Saved \"")
    PendingMindSave.PERSONA_CREATE, PendingMindSave.PERSONA_EDIT ->
        statusMessage.startsWith("Created persona ") || statusMessage.startsWith("Updated persona ")
}

data class WebSearchTestResult(
    val success: Boolean,
    val message: String,
)

@Composable
fun MindScreen(
    selectedSection: MindSection = MindSection.MEMORY,
    onSelectSection: (MindSection) -> Unit = {},
    memoryState: MindMemoryUiState = MindMemoryUiState(),
    memoryActions: MindMemoryActions = MindMemoryActions(),
    inboxState: MindInboxUiState = MindInboxUiState(),
    inboxActions: MindInboxActions = MindInboxActions(),
    toolsState: MindToolsUiState = MindToolsUiState(),
    toolsActions: MindToolsActions = MindToolsActions(),
    settingsState: MindSettingsUiState = MindSettingsUiState(),
    settingsActions: MindSettingsActions = MindSettingsActions(),
    feedbackState: MindFeedbackUiState = MindFeedbackUiState(),
    feedbackActions: MindFeedbackActions = MindFeedbackActions(),
    clockMs: () -> Long = { System.currentTimeMillis() },
    tickerDelay: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var notificationsGranted by remember { mutableStateOf(AgyntNotifications.hasNotificationPermission(context)) }
    var notificationsPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var exactAlarmsGranted by remember { mutableStateOf(ReminderScheduler.canScheduleExactAlarms(context)) }
    val accessibilityConnected by AgyntAccessibilityService.isConnected.collectAsState()
    var accessibilityEnabledInSettings by remember {
        mutableStateOf(AgyntAccessibilityService.isEnabledInSettings(context))
    }
    val notificationListenerConnected by AgyntNotificationListenerService.isConnected.collectAsState()
    var notificationListenerEnabledInSettings by remember {
        mutableStateOf(AgyntNotificationListenerService.isEnabledInSettings(context))
    }
    var calendarLevel by remember { mutableStateOf(checkCalendarPermissionLevel(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowNotif = AgyntNotifications.hasNotificationPermission(context)
                notificationsGranted = nowNotif
                if (nowNotif) notificationsPermanentlyDenied = false
                exactAlarmsGranted = ReminderScheduler.canScheduleExactAlarms(context)
                accessibilityEnabledInSettings = AgyntAccessibilityService.isEnabledInSettings(context)
                notificationListenerEnabledInSettings = AgyntNotificationListenerService.isEnabledInSettings(context)
                calendarLevel = checkCalendarPermissionLevel(context)
                settingsActions.onRefreshPushDistributor()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val nowGranted = AgyntNotifications.hasNotificationPermission(context)
        notificationsGranted = nowGranted
        if (nowGranted) {
            notificationsPermanentlyDenied = false
        } else if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context.findActivity()
            val showRationale = activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS)
            } ?: false
            if (!showRationale) {
                notificationsPermanentlyDenied = true
            }
        }
    }

    fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !AgyntNotifications.hasNotificationPermission(context) &&
            !notificationsPermanentlyDenied
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var pendingMindSaveName by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingMindSave = pendingMindSaveName?.let { name -> PendingMindSave.entries.firstOrNull { it.name == name } }
    var sheetInlineError by rememberSaveable { mutableStateOf<String?>(null) }
    var completedSaveToken by remember { mutableIntStateOf(0) }
    var lastCompletedSave by remember { mutableStateOf<CompletedMindSave?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val undoActionLabel = stringResource(R.string.action_undo)
    val pendingUndoAction = feedbackState.pendingUndoAction
    val statusMessage = feedbackState.statusMessage
    val noticeSeverity = feedbackState.noticeSeverity

    var undoAutoDismissPaused by rememberSaveable(pendingUndoAction?.id) { mutableStateOf(false) }
    val undoBaseTimeoutMs = rememberAccessibleTimeoutMillis(
        baseDurationMillis = UNDO_SNACKBAR_BASE_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
        isPaused = false,
    )
    val undoEffectiveTimeoutMs = rememberAccessibleTimeoutMillis(
        baseDurationMillis = UNDO_SNACKBAR_BASE_TIMEOUT_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
        isPaused = undoAutoDismissPaused,
    )

    LaunchedEffect(pendingUndoAction?.id) {
        val action = pendingUndoAction ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val result = snackbarHostState.showSnackbar(
            message = action.message,
            actionLabel = undoActionLabel,
            duration = SnackbarDuration.Indefinite,
        )
        if (result == SnackbarResult.ActionPerformed) {
            feedbackActions.onUndoPendingDeletion(action.id)
        } else {
            feedbackActions.onClearPendingUndo(action.id)
        }
    }

    val undoAutoDismissDelay = LocalAccessibleAutoDismissDelay.current
    LaunchedEffect(pendingUndoAction?.id, undoEffectiveTimeoutMs) {
        if (pendingUndoAction == null) return@LaunchedEffect
        awaitAccessibleAutoDismiss(undoEffectiveTimeoutMs, delayFn = undoAutoDismissDelay) {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    LaunchedEffect(statusMessage) {
        val message = statusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val pendingKind = pendingMindSave
        if (pendingKind != null) {
            if (isMindSaveSuccess(pendingKind, message)) {
                pendingMindSaveName = null
                sheetInlineError = null
                completedSaveToken += 1
                lastCompletedSave = CompletedMindSave(kind = pendingKind, token = completedSaveToken)
            } else {
                pendingMindSaveName = null
                sheetInlineError = message
                feedbackActions.onClearStatusMessage()
                return@LaunchedEffect
            }
        }
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            message = message,
            actionLabel = "OK",
            duration = SnackbarDuration.Short,
        )
        feedbackActions.onClearStatusMessage()
    }

    val saveCoordinator = MindSaveCoordinator(
        pendingSave = pendingMindSave,
        inlineError = sheetInlineError,
        lastCompletedSave = lastCompletedSave,
        onBeginSave = { kind ->
            sheetInlineError = null
            pendingMindSaveName = kind.name
        },
        onClearInlineError = { sheetInlineError = null },
        onShowSnackbar = { msg ->
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = msg,
                    actionLabel = "OK",
                    duration = SnackbarDuration.Short,
                )
            }
        },
        onRequestNotificationsIfNeeded = ::requestNotificationsIfNeeded,
    )

    val sectionListState = remember(selectedSection) { LazyListState() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // Sticky Mind header + 4-option segmented pill bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.chassisVoid)
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Mind",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = selectedSection.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }

                MindSegmentedPillBar(
                    selectedSection = selectedSection,
                    unreadInboxCount = inboxState.unreadInboxCount,
                    onSelectSection = onSelectSection,
                )
            }

            val sectionModifier = Modifier
                .fillMaxWidth()
                .weight(1f)

            when (selectedSection) {
                MindSection.MEMORY -> MindMemorySection(
                    state = memoryState,
                    actions = memoryActions,
                    enabledToolGroups = toolsState.enabledToolGroups,
                    mcpServers = toolsState.mcpServers,
                    saveCoordinator = saveCoordinator,
                    listState = sectionListState,
                    modifier = sectionModifier,
                )
                MindSection.INBOX -> MindInboxSection(
                    state = inboxState,
                    actions = inboxActions,
                    memoryState = memoryState,
                    memoryActions = memoryActions,
                    enabledToolGroups = toolsState.enabledToolGroups,
                    mcpServers = toolsState.mcpServers,
                    notificationListenerConnected = notificationListenerConnected,
                    notificationListenerEnabledInSettings = notificationListenerEnabledInSettings,
                    saveCoordinator = saveCoordinator,
                    listState = sectionListState,
                    modifier = sectionModifier,
                )
                MindSection.TOOLS -> MindToolsSection(
                    state = toolsState,
                    actions = toolsActions,
                    accessibilityConnected = accessibilityConnected,
                    accessibilityEnabledInSettings = accessibilityEnabledInSettings,
                    notificationListenerConnected = notificationListenerConnected,
                    notificationListenerEnabledInSettings = notificationListenerEnabledInSettings,
                    calendarLevel = calendarLevel,
                    onCalendarLevelChanged = { calendarLevel = it },
                    statusMessage = statusMessage,
                    onClearStatusMessage = feedbackActions.onClearStatusMessage,
                    listState = sectionListState,
                    modifier = sectionModifier,
                )
                MindSection.SETTINGS -> MindSettingsSection(
                    state = settingsState,
                    actions = settingsActions,
                    routines = inboxState.routines,
                    onRunRoutineNow = inboxActions.onRunRoutineNow,
                    notificationsGranted = notificationsGranted,
                    notificationsPermanentlyDenied = notificationsPermanentlyDenied,
                    exactAlarmsGranted = exactAlarmsGranted,
                    onRequestNotificationPermission = ::requestNotificationsIfNeeded,
                    saveCoordinator = saveCoordinator,
                    listState = sectionListState,
                    clockMs = clockMs,
                    tickerDelay = tickerDelay,
                    modifier = sectionModifier,
                )
            }
        }

        // Pinned snackbar anchored above the detached 3-tab bottom navigation pill
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 84.dp),
        ) { data ->
            val isUndoSnackbar = data.visuals.actionLabel == undoActionLabel
            val snackbarSeverity = when {
                isUndoSnackbar -> NoticeSeverity.INFO
                data.visuals.message == statusMessage && noticeSeverity != null -> noticeSeverity
                else -> ScopedNoticeChannel.inferSeverity(data.visuals.message)
            }
            MindSnackbarRow(
                data = data,
                isUndoSnackbar = isUndoSnackbar,
                severity = snackbarSeverity,
                isAutoDismissPaused = undoAutoDismissPaused,
                onToggleAutoDismissPaused = if (isUndoSnackbar && (undoBaseTimeoutMs != null || undoAutoDismissPaused)) {
                    { undoAutoDismissPaused = !undoAutoDismissPaused }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun MindSegmentedPillBar(
    selectedSection: MindSection,
    unreadInboxCount: Int,
    onSelectSection: (MindSection) -> Unit,
) {
    val colors = AgyntTheme.colors
    AgyntSelectableTabBar(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.pill)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MindSection.entries.forEach { section ->
            val isSelected = section == selectedSection
            AgyntSelectableTab(
                selected = isSelected,
                onClick = { onSelectSection(section) },
                modifier = Modifier
                    .weight(1f)
                    .clip(AgyntShapes.pill)
                    .background(if (isSelected) colors.signalSkyDim else colors.stratumBase)
                    .border(
                        width = if (isSelected) 1.dp else 0.dp,
                        color = if (isSelected) colors.signalSky.copy(alpha = 0.35f) else colors.hairline.copy(alpha = 0f),
                        shape = AgyntShapes.pill,
                    ),
                contentPadding = PaddingValues(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                Text(
                    text = section.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) colors.signalSky else colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (section == MindSection.INBOX && unreadInboxCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(AgyntShapes.pill)
                            .background(colors.signalAmberDim)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (unreadInboxCount > 99) "99+" else unreadInboxCount.toString(),
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalAmber,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MindSnackbarRow(
    data: SnackbarData,
    isUndoSnackbar: Boolean,
    severity: NoticeSeverity = NoticeSeverity.INFO,
    isAutoDismissPaused: Boolean = false,
    onToggleAutoDismissPaused: (() -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    val pausedStateDesc = stringResource(R.string.action_auto_dismiss_paused)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(if (isUndoSnackbar) colors.stratumElevated else colors.signalSky)
            .then(
                if (isUndoSnackbar) {
                    Modifier.border(1.dp, colors.hairline, AgyntShapes.compactRow)
                } else {
                    Modifier
                },
            )
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = data.visuals.message,
            style = if (isUndoSnackbar) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
            color = if (isUndoSnackbar) colors.inkPrimary else colors.inkInverse,
            maxLines = if (isUndoSnackbar) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .noticeLiveRegion(severity = severity),
        )
        data.visuals.actionLabel?.let { label ->
            TextButton(
                onClick = { data.performAction() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (isUndoSnackbar) colors.signalSky else colors.inkInverse,
                )
            }
        }
        if (isUndoSnackbar && onToggleAutoDismissPaused != null) {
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
                            if (isAutoDismissPaused) {
                                colors.signalSky.copy(alpha = 0.18f)
                            } else {
                                Color.Transparent
                            },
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
                        tint = if (isAutoDismissPaused) colors.signalSky else colors.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (isUndoSnackbar) {
            IconButton(
                onClick = { data.dismiss() },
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
    }
}
