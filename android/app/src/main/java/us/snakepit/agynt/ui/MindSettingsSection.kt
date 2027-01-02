package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import us.snakepit.agynt.R
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.NtfyHookSnippetGenerator
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.voice.SttProvider
import us.snakepit.agynt.voice.TtsProvider
import java.time.Instant
import java.time.ZoneId

internal enum class NtfyStatusTone {
    POSITIVE,
    WARNING,
    ERROR,
    NEUTRAL,
}

internal data class NtfyStatusDisplay(
    val text: String,
    val tone: NtfyStatusTone,
)

internal fun resolveNtfyStatusDisplay(
    activeUpEndpoint: String?,
    distributorLabel: String,
    upRegistrationError: String?,
    ntfyConnected: Boolean,
    ntfyEnabled: Boolean,
    ntfyTopic: String,
): NtfyStatusDisplay = when {
    activeUpEndpoint != null -> NtfyStatusDisplay(
        text = "UnifiedPush registered · $distributorLabel",
        tone = NtfyStatusTone.POSITIVE,
    )
    !upRegistrationError.isNullOrBlank() -> NtfyStatusDisplay(
        text = "UnifiedPush error · Check settings",
        tone = NtfyStatusTone.ERROR,
    )
    ntfyConnected -> NtfyStatusDisplay(
        text = "Connected (live updates)",
        tone = NtfyStatusTone.POSITIVE,
    )
    ntfyEnabled && ntfyTopic.isBlank() -> NtfyStatusDisplay(
        text = "Configured without topic · Not connected",
        tone = NtfyStatusTone.WARNING,
    )
    ntfyEnabled -> NtfyStatusDisplay(
        text = "Connecting...",
        tone = NtfyStatusTone.WARNING,
    )
    else -> NtfyStatusDisplay(
        text = "Disabled (optional)",
        tone = NtfyStatusTone.NEUTRAL,
    )
}

private val idleOptions = listOf(5 to "5m", 10 to "10m", 30 to "30m", 0 to "Never")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MindSettingsSection(
    state: MindSettingsUiState,
    actions: MindSettingsActions,
    routines: List<RoutineRecord>,
    onRunRoutineNow: (String) -> Unit,
    notificationsGranted: Boolean,
    notificationsPermanentlyDenied: Boolean,
    exactAlarmsGranted: Boolean,
    onRequestNotificationPermission: () -> Unit,
    saveCoordinator: MindSaveCoordinator,
    listState: LazyListState,
    clockMs: () -> Long,
    tickerDelay: suspend (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var ntfyExpanded by rememberSaveable { mutableStateOf(state.ntfyEnabled || !state.upEndpoint.isNullOrBlank()) }
    var ntfyServerDraft by rememberSaveable(state.ntfyServerUrl) { mutableStateOf(state.ntfyServerUrl) }
    var ntfyTopicDraft by rememberSaveable(state.ntfyTopic) { mutableStateOf(state.ntfyTopic) }
    val ntfyTokenState = remember { TextFieldState() }
    var ntfyTokenRevealed by rememberSaveable { mutableStateOf(false) }
    var showForgetNtfyTokenConfirm by rememberSaveable { mutableStateOf(false) }

    var showUpdateConfirm by rememberSaveable { mutableStateOf(false) }
    var showPruneConfirm by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showDoctorSheet by rememberSaveable { mutableStateOf(false) }
    var showSignOutConfirm by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        actions.onRefreshVoiceVaultStatus()
    }

    var quotaNowMs by remember { mutableLongStateOf(clockMs()) }
    val currentClockMs by rememberUpdatedState(clockMs)
    val currentTickerDelay by rememberUpdatedState(tickerDelay)
    val currentQuotaSnapshot by rememberUpdatedState(state.quotaSnapshot)
    val currentNextWakeupMs by rememberUpdatedState(state.nextQuotaResetWakeupMs)
    val currentQueuedPrompts by rememberUpdatedState(state.queuedPrompts)
    val currentRoutines by rememberUpdatedState(routines)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = currentClockMs()
                quotaNowMs = now
                val intervalMs = computeQuotaTickerIntervalMs(
                    nowMs = now,
                    quotaSnapshot = currentQuotaSnapshot,
                    nextQuotaResetWakeupMs = currentNextWakeupMs,
                    queuedPrompts = currentQueuedPrompts,
                    routines = currentRoutines,
                )
                currentTickerDelay(intervalMs)
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Appearance & Behavior
        item(key = "behavior") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Appearance & Behavior",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgyntThemePreset.entries.forEach { preset ->
                        AgyntPillFilterChip(
                            selected = state.themePreset == preset,
                            onClick = { actions.onSelectTheme(preset) },
                            label = preset.label,
                        )
                    }
                }

                AgyntToggleRow(
                    checked = state.keepaliveEnabled,
                    onCheckedChange = actions.onToggleKeepalive,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background keepalive",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Shows an ongoing notification while a task runs so Android keeps it active.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }

                if (!notificationsGranted) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalAmberDim)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = colors.signalAmber,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (notificationsPermanentlyDenied || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    "Notifications are blocked in Settings"
                                } else {
                                    "Notifications are disabled"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.signalAmber,
                            )
                        }
                        Text(
                            text = if (notificationsPermanentlyDenied || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                "Notification permission was denied. Open Android Notification Settings to enable reminders, routines, and keepalive alerts."
                            } else {
                                "Enable notifications so reminders, routines, and active-turn keepalive alerts appear."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkPrimary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!notificationsPermanentlyDenied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                Button(
                                    onClick = onRequestNotificationPermission,
                                    shape = AgyntShapes.pill,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.signalAmber,
                                        contentColor = colors.inkInverse,
                                    ),
                                ) {
                                    Text(stringResource(R.string.mind_notifications_enable))
                                }
                                TextButton(
                                    onClick = { openAppNotificationSettings(context) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.action_open_settings), color = colors.signalAmber)
                                }
                            } else {
                                Button(
                                    onClick = { openAppNotificationSettings(context) },
                                    shape = AgyntShapes.pill,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.signalAmber,
                                        contentColor = colors.inkInverse,
                                    ),
                                ) {
                                    Text(stringResource(R.string.mind_notifications_open_settings))
                                }
                            }
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarmsGranted) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Exact reminder timing",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "Without this, Android may delay reminders by ~1 minute.",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                        }
                        TextButton(
                            onClick = {
                                runCatching {
                                    val intent = Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                    context.startActivity(intent)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Allow", color = colors.signalSky)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Idle assistant auto-sleep",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        idleOptions.forEach { (mins, label) ->
                            AgyntPillFilterChip(
                                selected = state.idleTimeoutMinutes == mins,
                                onClick = { actions.onSelectIdleTimeout(mins) },
                                label = label,
                            )
                        }
                    }
                }

                if (state.runtimeAwake) {
                    OutlinedButton(
                        onClick = actions.onSleepRuntimeNow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Put Assistant to Sleep")
                    }
                }
            }
        }

        // 1b. Voice Engines (Cloud TTS & STT with System Fallback)
        item(key = "voice_engines_card") {
            VoiceEnginesSettingsCard(
                state = state,
                actions = actions,
            )
        }

        // 2. Backup & Sync
        item(key = "backup_sync_card") {
            BackupSyncCard(
                state = state.backupUiState,
                onSaveWebDavConfig = actions.onSaveWebDavConfig,
                onTestWebDavConnection = actions.onTestWebDavConnection,
                onSaveS3Config = actions.onSaveS3Config,
                onTestS3Connection = actions.onTestS3Connection,
                onBackupNow = actions.onBackupNow,
                onRefreshRemoteBackups = actions.onRefreshRemoteBackups,
                onRestoreFromWebDav = actions.onRestoreFromWebDav,
                onExportEncryptedBackup = actions.onExportEncryptedBackup,
                onRestoreFromLocalUri = actions.onRestoreFromLocalUri,
                onRollbackSnapshot = actions.onRollbackSnapshot,
                onDismissSshNotice = actions.onDismissRestoredSshNotice,
                externalImportState = state.externalImportState,
                onOpenExternalImportWizard = actions.onOpenExternalImportWizard,
                onInspectExternalImportUri = actions.onInspectExternalImportUri,
                onCommitExternalImport = actions.onCommitExternalImport,
                onBackToExternalImportPicker = actions.onBackToExternalImportPicker,
                onDismissExternalImport = actions.onDismissExternalImport,
            )
        }

        // 3. Remote Push Alerts (ntfy.sh / UnifiedPush)
        item(key = "ntfy_card") {
            val activeUpEndpoint = state.upEndpoint?.takeIf { it.isNotBlank() }
            val distributorLabel = state.detectedPushDistributor?.label ?: "ntfy"
            val ntfyToken = ntfyTokenState.text.toString()
            val hookSnippet = if (activeUpEndpoint != null) {
                NtfyHookSnippetGenerator.generateUnifiedPushCurlSnippet(activeUpEndpoint)
            } else {
                NtfyHookSnippetGenerator.generateCurlSnippet(
                    serverUrl = ntfyServerDraft,
                    topic = ntfyTopicDraft,
                    hasAuthToken = state.hasNtfyToken || ntfyToken.isNotBlank(),
                )
            }
            val ntfyStatusDisplay = resolveNtfyStatusDisplay(
                activeUpEndpoint = activeUpEndpoint,
                distributorLabel = distributorLabel,
                upRegistrationError = state.upRegistrationError,
                ntfyConnected = state.ntfyConnected,
                ntfyEnabled = state.ntfyEnabled,
                ntfyTopic = state.ntfyTopic,
            )
            val ntfyDotColor = when (ntfyStatusDisplay.tone) {
                NtfyStatusTone.POSITIVE -> colors.signalEmerald
                NtfyStatusTone.WARNING -> colors.signalAmber
                NtfyStatusTone.ERROR -> colors.signalCrimson
                NtfyStatusTone.NEUTRAL -> colors.inkMuted
            }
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
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (activeUpEndpoint != null) {
                        AgyntActionRow(
                            onClick = { ntfyExpanded = !ntfyExpanded },
                            stateDescription = agyntExpandedStateDescription(ntfyExpanded),
                            modifier = Modifier.weight(1f),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Push Alerts (ntfy)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(ntfyDotColor),
                                    )
                                    Text(
                                        text = ntfyStatusDisplay.text,
                                        style = AgyntTextStyles.monoMicro,
                                        color = if (ntfyStatusDisplay.tone == NtfyStatusTone.NEUTRAL) colors.inkSecondary else ntfyDotColor,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = actions.onDisconnectUnifiedPush,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Disconnect", color = colors.signalCrimson)
                        }
                    } else {
                        AgyntSplitToggleRow(
                            checked = state.ntfyEnabled,
                            onCheckedChange = { wantEnable ->
                                if (!wantEnable) {
                                    actions.onSaveNtfyConfig(false, ntfyServerDraft, ntfyTopicDraft, null)
                                } else if (ntfyServerDraft.isNotBlank() && ntfyTopicDraft.isNotBlank()) {
                                    saveCoordinator.onRequestNotificationsIfNeeded()
                                    actions.onSaveNtfyConfig(
                                        true,
                                        ntfyServerDraft,
                                        ntfyTopicDraft,
                                        ntfyToken.takeIf { it.isNotBlank() },
                                    )
                                    ntfyTokenState.clearText()
                                } else {
                                    ntfyExpanded = true
                                    saveCoordinator.onShowSnackbar("Enter server URL and topic, then tap Save.")
                                }
                            },
                            switchContentDescription = "Enable remote push alerts",
                            onRowClick = { ntfyExpanded = !ntfyExpanded },
                            stateDescription = agyntExpandedStateDescription(ntfyExpanded),
                            modifier = Modifier.weight(1f),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Push Alerts (ntfy)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(ntfyDotColor),
                                    )
                                    Text(
                                        text = ntfyStatusDisplay.text,
                                        style = AgyntTextStyles.monoMicro,
                                        color = if (ntfyStatusDisplay.tone == NtfyStatusTone.NEUTRAL) colors.inkSecondary else ntfyDotColor,
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = { ntfyExpanded = !ntfyExpanded },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (ntfyExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (ntfyExpanded) "Collapse Remote Push Alerts" else "Expand Remote Push Alerts",
                            tint = colors.inkSecondary,
                        )
                    }
                }

                AnimatedVisibility(visible = ntfyExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (activeUpEndpoint != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumWell)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("Server: ${state.ntfyServerUrl}", style = AgyntTextStyles.monoMicro, color = colors.inkSecondary)
                                Text("Topic: ${state.ntfyTopic}", style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
                                Text("Endpoint: $activeUpEndpoint", style = AgyntTextStyles.monoMicro, color = colors.inkMuted)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = actions.onSendTestNtfyAlert,
                                    shape = AgyntShapes.pill,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Test Alert")
                                }
                                OutlinedButton(
                                    onClick = actions.onAutoConfigureNtfy,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Re-sync")
                                }
                            }
                        } else {
                            if (state.detectedPushDistributor != null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(AgyntShapes.compactRow)
                                        .background(colors.signalSkyDim)
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Detected ${state.detectedPushDistributor.label} on this device. Auto-configure to receive push alerts via UnifiedPush without keeping a background stream open.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.signalSky,
                                    )
                                    if (!state.upRegistrationError.isNullOrBlank()) {
                                        Text(
                                            text = state.upRegistrationError,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.signalCrimson,
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            saveCoordinator.onRequestNotificationsIfNeeded()
                                            actions.onAutoConfigureNtfy()
                                        },
                                        shape = AgyntShapes.pill,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) {
                                        Text("Auto-configure with ${state.detectedPushDistributor.label}")
                                    }
                                }
                            } else if (!state.upRegistrationError.isNullOrBlank()) {
                                Text(
                                    text = state.upRegistrationError,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalCrimson,
                                )
                            }
                            OutlinedTextField(
                                value = ntfyServerDraft,
                                onValueChange = { ntfyServerDraft = it },
                                label = { Text("Server URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = ntfyTopicDraft,
                                onValueChange = { ntfyTopicDraft = it },
                                label = { Text("Topic") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedSecureTextField(
                                state = ntfyTokenState,
                                label = { Text(if (state.hasNtfyToken) "Bearer token (saved securely — blank keeps)" else "Bearer token (optional)") },
                                textObfuscationMode = if (ntfyTokenRevealed) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                                trailingIcon = {
                                    IconButton(
                                        onClick = { ntfyTokenRevealed = !ntfyTokenRevealed },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (ntfyTokenRevealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = if (ntfyTokenRevealed) "Hide bearer token" else "Reveal bearer token",
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (state.hasNtfyToken) {
                                TextButton(
                                    onClick = { showForgetNtfyTokenConfirm = true },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = null,
                                        tint = colors.signalAmber,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.mind_ntfy_forget_saved_token), color = colors.signalAmber)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = {
                                        val enableOnSave = ntfyServerDraft.isNotBlank() && ntfyTopicDraft.isNotBlank()
                                        if (enableOnSave) saveCoordinator.onRequestNotificationsIfNeeded()
                                        actions.onSaveNtfyConfig(
                                            enableOnSave,
                                            ntfyServerDraft,
                                            ntfyTopicDraft,
                                            ntfyToken.takeIf { it.isNotBlank() },
                                        )
                                        ntfyTokenState.clearText()
                                    },
                                    shape = AgyntShapes.pill,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Save")
                                }
                                OutlinedButton(
                                    onClick = actions.onSendTestNtfyAlert,
                                    enabled = ntfyTopicDraft.isNotBlank(),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Test Alert")
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (activeUpEndpoint != null) "Remote host UnifiedPush hook:" else "Remote host completion hook:",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                            )
                            Text(hookSnippet, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
                            TextButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("ntfy hook", hookSnippet))
                                    saveCoordinator.onShowSnackbar("Copied hook snippet")
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy hook snippet")
                            }
                        }
                    }
                }
            }
        }

        // 4. Assistant & Storage
        item(key = "runtime_storage") {
            val storage = state.storageMetrics ?: state.bootstrapState.storage
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Assistant & Storage",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StorageRow("Assistant version", state.bootstrapState.agyVersion)
                    StorageRow("System files", storage?.let { formatMindMb(it.rootfsBytes) } ?: "Calculating...")
                    StorageRow("Assistant engine", storage?.let { formatMindMb(it.agyBinaryBytes) } ?: "Calculating...")
                    StorageRow("Old backups", storage?.let { formatMindMb(it.oldBackupsBytes) } ?: "Calculating...")
                    StorageRow("Home & memory", storage?.let { formatMindMb(it.homeBytes) } ?: "Calculating...")
                    StorageRow("Cache", storage?.let { formatMindMb(it.cacheBytes) } ?: "Calculating...")
                    StorageRow("Total", storage?.let { formatMindMb(it.totalBytes) } ?: "Calculating...")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showPruneConfirm = true },
                        enabled = !state.pruningBackups,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (state.pruningBackups) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.signalSky,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Pruning...")
                        } else {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Prune")
                        }
                    }
                    OutlinedButton(
                        onClick = actions.onCompactConversations,
                        enabled = !state.compactingConversations,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (state.compactingConversations) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.signalSky,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Compacting...")
                        } else {
                            Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Compact")
                        }
                    }
                }

                OutlinedButton(
                    onClick = { showUpdateConfirm = true },
                    enabled = !state.updatingAgyCli,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    if (state.updatingAgyCli) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Updating...")
                    } else {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Check for Updates")
                    }
                }

                OutlinedButton(
                    onClick = {
                        showDoctorSheet = true
                        actions.onRunSystemDoctor()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("System Doctor")
                }

                // Expandable redacted logs
                AgyntActionRow(
                    onClick = { showDiagnostics = !showDiagnostics },
                    stateDescription = agyntExpandedStateDescription(showDiagnostics),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Diagnostics logs (redacted)",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                    )
                    Icon(
                        imageVector = if (showDiagnostics) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.inkMuted,
                    )
                }
                AnimatedVisibility(visible = showDiagnostics) {
                    RedactedLogBox(
                        title = "ACP stderr & bootstrap logs",
                        logLines = state.stderrTail + state.bootstrapLogs.takeLast(15),
                    )
                }

                HorizontalDivider(color = colors.hairline)

                OutlinedButton(
                    onClick = { showSignOutConfirm = true },
                    border = BorderStroke(1.dp, colors.signalCrimson.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Logout,
                        contentDescription = null,
                        tint = colors.signalCrimson,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Sign out", color = colors.signalCrimson)
                }
            }
        }

        // 5. Account Quota
        item(key = "quota_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.mind_account_quota_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        val age = AgyQuotaParser.formatRelativeAge(state.quotaSnapshot?.fetchedAtIso, quotaNowMs)
                        val quotaSyncLabel = if (state.quotaRefreshing) "Checking usage..." else age?.let { "Synced $it" } ?: "Tap refresh to check usage"
                        val debouncedQuotaSync = rememberDebouncedStatusAnnouncement(
                            rawStatus = if (state.quotaRefreshing || age != null) quotaSyncLabel else "",
                        )
                        Text(
                            text = quotaSyncLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                            modifier = if (state.quotaRefreshing || age != null) {
                                Modifier.statusLiveRegion(announcement = debouncedQuotaSync)
                            } else {
                                Modifier
                            },
                        )
                    }
                    TextButton(
                        onClick = actions.onRefreshQuota,
                        enabled = !state.quotaRefreshing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Refresh")
                    }
                }
                state.quotaSnapshot?.let { snapshot ->
                    snapshot.geminiFiveHour?.let { QuotaRow("Gemini · 5h", it, quotaNowMs) }
                    snapshot.geminiWeekly?.let { QuotaRow("Gemini · Weekly", it, quotaNowMs) }
                    snapshot.thirdPartyFiveHour?.let { QuotaRow("Claude & GPT · 5h", it, quotaNowMs) }
                    snapshot.thirdPartyWeekly?.let { QuotaRow("Claude & GPT · Weekly", it, quotaNowMs) }
                }
                HorizontalDivider(color = colors.hairline)
                AgyntToggleRow(
                    checked = state.quotaAutoSyncEnabled,
                    onCheckedChange = actions.onToggleQuotaAutoSync,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Auto-sync & reset wakeup",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        val wakeupText = state.nextQuotaResetWakeupMs?.takeIf { it > quotaNowMs }?.let { ms ->
                            val iso = Instant.ofEpochMilli(ms).toString()
                            val countdown = AgyQuotaParser.formatShortCountdown(iso, quotaNowMs)
                            val clock = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(mindClockTimeFormatter)
                            if (countdown != null) "Next wakeup in $countdown ($clock)" else "Next wakeup at $clock"
                        }
                        val autoSyncStatusText = when {
                            !state.quotaAutoSyncEnabled -> "Paused — refresh manually"
                            wakeupText != null -> "Active · $wakeupText"
                            else -> "Active · Auto-syncs after turns (5m throttle)"
                        }
                        val debouncedAutoSyncStatus = rememberDebouncedStatusAnnouncement(
                            rawStatus = autoSyncStatusText,
                        )
                        Text(
                            text = autoSyncStatusText,
                            style = AgyntTextStyles.monoMicro,
                            color = if (state.quotaAutoSyncEnabled) colors.signalEmerald else colors.inkMuted,
                            modifier = Modifier.statusLiveRegion(announcement = debouncedAutoSyncStatus),
                        )
                    }
                }
                val deferredRoutines = remember(routines) {
                    routines.filter { it.deferredUntilIso != null || it.lastStatus == "deferred_quota" }
                }
                if (state.queuedPrompts.isNotEmpty() || deferredRoutines.isNotEmpty()) {
                    HorizontalDivider(color = colors.hairline)
                    val quotaQueueSummary = "Queued for quota reset (${state.queuedPrompts.size + deferredRoutines.size})"
                    val debouncedQuotaQueueSummary = rememberDebouncedStatusAnnouncement(
                        rawStatus = quotaQueueSummary,
                    )
                    Text(
                        text = quotaQueueSummary,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                        modifier = Modifier.statusLiveRegion(announcement = debouncedQuotaQueueSummary),
                    )
                    state.queuedPrompts.forEach { qp ->
                        AccountQuotaQueuedPromptCard(
                            prompt = qp,
                            nowMs = quotaNowMs,
                            onRunNow = actions.onRunQueuedPromptNow,
                            onCancel = actions.onCancelQueuedPrompt,
                        )
                    }
                    deferredRoutines.forEach { rt ->
                        val countdown = AgyQuotaParser.formatFriendlyReset(rt.deferredUntilIso, quotaNowMs)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Routine · ${rt.title}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Deferred · $countdown",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.signalAmber,
                                )
                            }
                            TextButton(
                                onClick = { onRunRoutineNow(rt.routineId) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Run now", color = colors.signalSky)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDoctorSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDoctorSheet = false },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            SystemDoctorSheet(
                report = state.doctorReport,
                isRunning = state.doctorRunning,
                logLines = state.stderrTail.takeLast(12) + state.bootstrapLogs.takeLast(12),
                onRunDoctor = actions.onRunSystemDoctor,
                onBuildRedactedBundle = actions.onBuildRedactedBundle,
                onPruneBackups = {
                    showDoctorSheet = false
                    showPruneConfirm = true
                },
                onSignOut = {
                    showDoctorSheet = false
                    showSignOutConfirm = true
                },
            )
        }
    }

    if (showForgetNtfyTokenConfirm) {
        AlertDialog(
            onDismissRequest = { showForgetNtfyTokenConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_ntfy_forget_token_title), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_ntfy_forget_token_body),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetNtfyTokenConfirm = false
                        ntfyTokenState.clearText()
                        actions.onSaveNtfyConfig(state.ntfyEnabled, ntfyServerDraft, ntfyTopicDraft, "")
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.mind_ntfy_forget_token_confirm), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showForgetNtfyTokenConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showPruneConfirm) {
        val storage = state.storageMetrics ?: state.bootstrapState.storage
        val oldBackupsLabel = storage?.let { formatMindMb(it.oldBackupsBytes) } ?: "old backups"
        AlertDialog(
            onDismissRequest = { showPruneConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_prune_backups_title), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_prune_backups_body, oldBackupsLabel),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPruneConfirm = false
                        actions.onPruneBackups()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.mind_prune_backups_confirm), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPruneConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showUpdateConfirm) {
        AlertDialog(
            onDismissRequest = { showUpdateConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text("Update Assistant?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Downloads and installs the latest on-device assistant update, verifies it, and clears old backups.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUpdateConfirm = false
                        actions.onUpdateAgy()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Update", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showUpdateConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showSignOutConfirm) {
        SignOutConfirmDialog(
            onDismiss = { showSignOutConfirm = false },
            onConfirmSignOut = {
                showSignOutConfirm = false
                actions.onSignOut()
            },
        )
    }
}

internal const val QUOTA_TICKER_NORMAL_INTERVAL_MS: Long = 30_000L
internal const val QUOTA_TICKER_FAST_INTERVAL_MS: Long = 1_000L

internal fun computeQuotaTickerIntervalMs(
    nowMs: Long,
    quotaSnapshot: AgyQuotaSnapshot?,
    nextQuotaResetWakeupMs: Long?,
    queuedPrompts: List<QueuedPromptRecord>,
    routines: List<RoutineRecord>,
): Long {
    val targets = buildList {
        quotaSnapshot?.geminiFiveHour?.resetTimeIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it)?.let(::add) }
        quotaSnapshot?.geminiWeekly?.resetTimeIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it)?.let(::add) }
        quotaSnapshot?.thirdPartyFiveHour?.resetTimeIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it)?.let(::add) }
        quotaSnapshot?.thirdPartyWeekly?.resetTimeIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it)?.let(::add) }
        nextQuotaResetWakeupMs?.let(::add)
        queuedPrompts.forEach { qp ->
            if (qp.status == QueuedPromptRecord.STATUS_PENDING) {
                val isoMs = qp.scheduledForIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it) }
                add(isoMs ?: qp.scheduledForMs)
            }
        }
        routines.forEach { rt ->
            rt.deferredUntilIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it)?.let(::add) }
        }
    }
    val hasSubMinuteCountdown = targets.any { targetMs ->
        val remainingMs = targetMs - nowMs
        remainingMs in 1L..60_000L
    }
    return if (hasSubMinuteCountdown) QUOTA_TICKER_FAST_INTERVAL_MS else QUOTA_TICKER_NORMAL_INTERVAL_MS
}

internal fun formatQueuedPromptTargetMetadata(prompt: QueuedPromptRecord): String {
    val modeLabel = when (prompt.mode) {
        ConversationRecord.MODE_PROJECT_CLOUD -> "Cloud"
        ConversationRecord.MODE_PROJECT_SSH -> "SSH"
        else -> "Local"
    }
    val model = prompt.modelId?.trim()?.takeIf { it.isNotEmpty() }
    return if (model != null) "$modeLabel · $model" else modeLabel
}

@Composable
private fun AccountQuotaQueuedPromptCard(
    prompt: QueuedPromptRecord,
    nowMs: Long,
    onRunNow: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val isRunning = prompt.status == QueuedPromptRecord.STATUS_RUNNING
    val isFailed = prompt.status == QueuedPromptRecord.STATUS_FAILED
    val containerColor = if (isFailed) colors.signalCrimsonDim else colors.stratumRaised
    val borderColor = if (isFailed) colors.signalCrimson.copy(alpha = 0.45f) else colors.hairline
    val targetMetadata = remember(prompt.mode, prompt.modelId) {
        formatQueuedPromptTargetMetadata(prompt)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(containerColor)
            .border(1.dp, borderColor, AgyntShapes.compactRow)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = prompt.conversationTitle.ifBlank { "Queued prompt" },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = targetMetadata,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isRunning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.signalSky,
                    )
                    Text(
                        text = "Running...",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalSky,
                    )
                }
            }
        }

        if (isFailed) {
            val safeError = remember(prompt.lastError) {
                SecretRedactor.redact(prompt.lastError.orEmpty())
                    .trim()
                    .ifBlank { "Queued prompt failed." }
            }
            Text(
                text = safeError,
                style = AgyntTextStyles.monoMicro,
                color = colors.signalCrimson,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (!isRunning) {
            val bucketName = QuotaBucketFamily.fromStorage(prompt.targetBucket)?.displayName ?: prompt.targetBucket
            val countdown = AgyQuotaParser.formatFriendlyReset(prompt.scheduledForIso, nowMs)
            Text(
                text = "$bucketName · $countdown",
                style = AgyntTextStyles.monoMicro,
                color = colors.signalAmber,
            )
        }

        Text(
            text = prompt.promptText,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isFailed) {
                TextButton(
                    onClick = { onRunNow(prompt.promptId) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Retry now", color = colors.signalSky)
                }
                TextButton(
                    onClick = { onCancel(prompt.promptId) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Dismiss", color = colors.inkMuted)
                }
            } else {
                TextButton(
                    onClick = { onRunNow(prompt.promptId) },
                    enabled = !isRunning,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Run now",
                        color = if (isRunning) colors.inkMuted.copy(alpha = 0.5f) else colors.signalSky,
                    )
                }
                TextButton(
                    onClick = { onCancel(prompt.promptId) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkMuted)
                }
            }
        }
    }
}

@Composable
private fun QuotaRow(label: String, bucket: QuotaBucketSnapshot, nowMs: Long) {
    val colors = AgyntTheme.colors
    val tint = when (bucket.tier) {
        QuotaTier.CRITICAL -> colors.signalCrimson
        QuotaTier.WARNING -> colors.signalAmber
        QuotaTier.HEALTHY -> if (label.startsWith("Claude")) colors.signalViolet else colors.signalSky
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary)
            Text(
                text = "${AgyQuotaParser.formatPercent(bucket.remainingPercent)} · ${AgyQuotaParser.formatFriendlyReset(bucket.resetTimeIso, nowMs)}",
                style = AgyntTextStyles.monoMicro,
                color = tint,
            )
        }
        LinearProgressIndicator(
            progress = { (bucket.remainingPercent / 100.0).toFloat().coerceIn(0f, 1f) },
            color = tint,
            trackColor = colors.stratumRaised,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape),
        )
    }
}

@Composable
private fun StorageRow(label: String, value: String) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
        Text(text = value, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
    }
}

internal fun formatMindMb(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))

@Composable
internal fun VoiceEnginesSettingsCard(
    state: MindSettingsUiState,
    actions: MindSettingsActions,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors

    val ttsProvider = state.ttsProvider
    val sttProvider = state.sttProvider
    val hasTtsKey = ttsProvider.vaultKey in state.configuredVoiceKeyProviders
    val hasSttKey = sttProvider.vaultKey in state.configuredVoiceKeyProviders

    val ttsApiKeyState = remember(ttsProvider.vaultKey) { TextFieldState() }
    var ttsKeyRevealed by rememberSaveable(ttsProvider.vaultKey) { mutableStateOf(false) }
    var ttsCustomUrlDraft by rememberSaveable(state.ttsCustomBaseUrl) { mutableStateOf(state.ttsCustomBaseUrl) }
    var ttsCustomModelDraft by rememberSaveable(ttsProvider, state.ttsModel) {
        mutableStateOf(state.ttsModel.ifBlank { ttsProvider.defaultModel })
    }

    val sttApiKeyState = remember(sttProvider.vaultKey) { TextFieldState() }
    var sttKeyRevealed by rememberSaveable(sttProvider.vaultKey) { mutableStateOf(false) }
    var sttCustomUrlDraft by rememberSaveable(state.sttCustomBaseUrl) { mutableStateOf(state.sttCustomBaseUrl) }
    var sttCustomModelDraft by rememberSaveable(sttProvider, state.sttModel) {
        mutableStateOf(state.sttModel.ifBlank { sttProvider.defaultModel })
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Voice Engines",
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Choose neural voices and reliable cloud dictation.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
            )
        }

        // Section 1: Text-to-Speech (TTS)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Text-to-Speech (TTS)",
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TtsProvider.displayOrder.forEach { provider ->
                    AgyntPillFilterChip(
                        selected = ttsProvider == provider,
                        onClick = { actions.onSelectTtsProvider(provider) },
                        label = provider.label,
                    )
                }
            }

            if (ttsProvider != TtsProvider.SYSTEM) {
                if (ttsProvider == TtsProvider.CUSTOM) {
                    OutlinedTextField(
                        value = ttsCustomUrlDraft,
                        onValueChange = { ttsCustomUrlDraft = it },
                        label = { Text("Custom TTS Base URL") },
                        placeholder = { Text("https://api.example.com/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ttsCustomModelDraft,
                        onValueChange = { ttsCustomModelDraft = it },
                        label = { Text("TTS Model") },
                        placeholder = { Text("tts-1") },
                        singleLine = true,
                        textStyle = AgyntTextStyles.monoCode,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        OutlinedButton(
                            onClick = {
                                actions.onSaveTtsCustomBaseUrl(ttsCustomUrlDraft.trim())
                                actions.onSelectTtsModel(ttsCustomModelDraft.trim())
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Save custom endpoint")
                        }
                    }
                } else {
                    VoiceModelSelectorRow(
                        label = "Model",
                        selectedModel = state.ttsModel.ifBlank { ttsProvider.defaultModel },
                        presetModels = ttsProvider.availableModels,
                        onSelectModel = actions.onSelectTtsModel,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Voice",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                    Text(
                        text = state.selectedVoiceDisplayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = actions.onTestVoicePlayback,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = colors.signalSky,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Preview", color = colors.signalSky)
                }
            }

            if (ttsProvider.requiresApiKey || ttsProvider == TtsProvider.CUSTOM) {
                VoiceApiKeyEditor(
                    providerLabel = if (ttsProvider == TtsProvider.CUSTOM) "Custom (optional)" else ttsProvider.label,
                    vaultKey = ttsProvider.vaultKey,
                    hasSavedKey = hasTtsKey,
                    textFieldState = ttsApiKeyState,
                    revealed = ttsKeyRevealed,
                    onToggleRevealed = { ttsKeyRevealed = !ttsKeyRevealed },
                    onSaveKey = { key ->
                        actions.onSaveVoiceProviderApiKey(ttsProvider.vaultKey, key)
                        ttsApiKeyState.clearText()
                    },
                    onDeleteKey = {
                        actions.onDeleteVoiceProviderApiKey(ttsProvider.vaultKey)
                        ttsApiKeyState.clearText()
                    },
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // Section 2: Speech-to-Text (STT)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Speech-to-Text (STT)",
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SttProvider.displayOrder.forEach { provider ->
                    AgyntPillFilterChip(
                        selected = sttProvider == provider,
                        onClick = { actions.onSelectSttProvider(provider) },
                        label = provider.chipLabel,
                    )
                }
            }

            if (sttProvider != SttProvider.SYSTEM) {
                if (sttProvider == SttProvider.CUSTOM) {
                    OutlinedTextField(
                        value = sttCustomUrlDraft,
                        onValueChange = { sttCustomUrlDraft = it },
                        label = { Text("Custom STT Base URL") },
                        placeholder = { Text("https://api.example.com/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sttCustomModelDraft,
                        onValueChange = { sttCustomModelDraft = it },
                        label = { Text("STT Model") },
                        placeholder = { Text("whisper-1") },
                        singleLine = true,
                        textStyle = AgyntTextStyles.monoCode,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        OutlinedButton(
                            onClick = {
                                actions.onSaveSttCustomBaseUrl(sttCustomUrlDraft.trim())
                                actions.onSelectSttModel(sttCustomModelDraft.trim())
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Save custom endpoint")
                        }
                    }
                } else {
                    VoiceModelSelectorRow(
                        label = "Model",
                        selectedModel = state.sttModel.ifBlank { sttProvider.defaultModel },
                        presetModels = sttProvider.availableModels,
                        onSelectModel = actions.onSelectSttModel,
                    )
                }

                if (sttProvider.requiresApiKey || sttProvider == SttProvider.CUSTOM) {
                    val sharesVaultKeyWithTts = ttsProvider.requiresApiKey && sttProvider.vaultKey == ttsProvider.vaultKey
                    if (sharesVaultKeyWithTts) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = if (hasSttKey) colors.signalEmerald else colors.inkMuted,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (hasSttKey) {
                                    "Shares saved ${sttProvider.label} API key with TTS."
                                } else {
                                    "Uses the ${sttProvider.label} API key configured above."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                        }
                    } else {
                        VoiceApiKeyEditor(
                            providerLabel = if (sttProvider == SttProvider.CUSTOM) "Custom STT (optional)" else sttProvider.label,
                            vaultKey = sttProvider.vaultKey,
                            hasSavedKey = hasSttKey,
                            textFieldState = sttApiKeyState,
                            revealed = sttKeyRevealed,
                            onToggleRevealed = { sttKeyRevealed = !sttKeyRevealed },
                            onSaveKey = { key ->
                                actions.onSaveVoiceProviderApiKey(sttProvider.vaultKey, key)
                                sttApiKeyState.clearText()
                            },
                            onDeleteKey = {
                                actions.onDeleteVoiceProviderApiKey(sttProvider.vaultKey)
                                sttApiKeyState.clearText()
                            },
                        )
                    }
                }
            }

            AgyntToggleRow(
                checked = state.voiceSystemFallbackEnabled,
                onCheckedChange = actions.onToggleVoiceSystemFallback,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automatic system fallback",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Use Android system speech when offline or rate-limited.",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = actions.onTestVoicePlayback,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Test voice")
            }

            TextButton(
                onClick = actions.onOpenVoicePicker,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Open voice picker", color = colors.signalSky)
            }
        }
    }
}

@Composable
private fun VoiceModelSelectorRow(
    label: String,
    selectedModel: String,
    presetModels: List<String>,
    onSelectModel: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        AgyntActionRow(
            onClick = { expanded = true },
            stateDescription = agyntExpandedStateDescription(expanded),
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised)
                .border(1.dp, colors.hairline, AgyntShapes.compactRow),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
                Text(
                    text = selectedModel,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colors.stratumRaised,
        ) {
            presetModels.forEach { modelId ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = modelId,
                            style = AgyntTextStyles.monoCode,
                            color = if (modelId == selectedModel) colors.signalSky else colors.inkPrimary,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelectModel(modelId)
                    },
                )
            }
        }
    }
}

@Composable
private fun VoiceApiKeyEditor(
    providerLabel: String,
    vaultKey: String,
    hasSavedKey: Boolean,
    textFieldState: TextFieldState,
    revealed: Boolean,
    onToggleRevealed: () -> Unit,
    onSaveKey: (String) -> Unit,
    onDeleteKey: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val draftText = textFieldState.text.toString().trim()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedSecureTextField(
            state = textFieldState,
            label = {
                Text(
                    if (hasSavedKey) {
                        "$providerLabel API Key (saved securely)"
                    } else {
                        "$providerLabel API Key"
                    },
                )
            },
            textObfuscationMode = if (revealed) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailingIcon = {
                IconButton(
                    onClick = onToggleRevealed,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (revealed) "Hide $providerLabel API key" else "Reveal $providerLabel API key",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = if (hasSavedKey) colors.signalEmerald else colors.inkMuted,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "Encrypted in Android KeyStore",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    if (draftText.isNotEmpty()) {
                        onSaveKey(draftText)
                    }
                },
                enabled = draftText.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (hasSavedKey) "Update key" else "Save key")
            }
            if (hasSavedKey) {
                TextButton(
                    onClick = onDeleteKey,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = colors.signalCrimson,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Forget", color = colors.signalCrimson)
                }
            }
        }
    }
}

