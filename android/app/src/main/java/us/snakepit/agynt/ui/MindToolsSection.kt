package us.snakepit.agynt.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.core.content.ContextCompat
import us.snakepit.agynt.R
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.service.AgyntNotificationListenerService
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

internal data class AccessibilityStatusBannerState(
    val visible: Boolean,
    val isReady: Boolean,
    val message: String,
    val actionLabel: String = "Open Settings",
)

internal fun resolveAccessibilityStatusBanner(
    appToggleEnabled: Boolean,
    accessibilityConnected: Boolean,
    accessibilityEnabledInSettings: Boolean,
): AccessibilityStatusBannerState {
    val osEnabled = accessibilityConnected || accessibilityEnabledInSettings
    return when {
        appToggleEnabled && accessibilityConnected -> AccessibilityStatusBannerState(
            visible = true,
            isReady = true,
            message = "Android Accessibility Service connected",
        )
        appToggleEnabled && accessibilityEnabledInSettings -> AccessibilityStatusBannerState(
            visible = true,
            isReady = true,
            message = "Android Accessibility Service enabled — waiting for system bind",
        )
        appToggleEnabled -> AccessibilityStatusBannerState(
            visible = true,
            isReady = false,
            message = "Enable Agynt in Android Accessibility Settings",
        )
        osEnabled -> AccessibilityStatusBannerState(
            visible = true,
            isReady = false,
            message = "Screen Automation is off in Agynt, but Android Accessibility Service is still enabled in Android Settings. Open Settings to revoke.",
        )
        else -> AccessibilityStatusBannerState(
            visible = false,
            isReady = false,
            message = "",
        )
    }
}

internal data class NotificationAccessStatusBannerState(
    val visible: Boolean,
    val isReady: Boolean,
    val message: String,
    val actionLabel: String = "Open Settings",
)

internal fun resolveNotificationAccessStatusBanner(
    appToggleEnabled: Boolean,
    listenerConnected: Boolean,
    listenerEnabledInSettings: Boolean,
): NotificationAccessStatusBannerState {
    val osEnabled = listenerConnected || listenerEnabledInSettings
    return when {
        appToggleEnabled && listenerConnected -> NotificationAccessStatusBannerState(
            visible = true,
            isReady = true,
            message = "Notification access active · In-memory only, sensitive apps excluded",
        )
        appToggleEnabled && listenerEnabledInSettings -> NotificationAccessStatusBannerState(
            visible = true,
            isReady = true,
            message = "Notification access enabled — waiting for system bind",
        )
        appToggleEnabled -> NotificationAccessStatusBannerState(
            visible = true,
            isReady = false,
            message = "Grant Agynt notification access in Android Settings",
        )
        osEnabled -> NotificationAccessStatusBannerState(
            visible = true,
            isReady = false,
            message = "Notification access is off in Agynt, but still enabled in Android Settings. Open Settings to revoke.",
        )
        else -> NotificationAccessStatusBannerState(
            visible = false,
            isReady = false,
            message = "",
        )
    }
}

@Composable
internal fun MindToolsSection(
    state: MindToolsUiState,
    actions: MindToolsActions,
    accessibilityConnected: Boolean,
    accessibilityEnabledInSettings: Boolean,
    notificationListenerConnected: Boolean = false,
    notificationListenerEnabledInSettings: Boolean = false,
    calendarLevel: CalendarPermissionLevel,
    onCalendarLevelChanged: (CalendarPermissionLevel) -> Unit,
    statusMessage: String?,
    onClearStatusMessage: () -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var calendarDeniedNotice by rememberSaveable { mutableStateOf(false) }
    var showAccessibilityExplainer by rememberSaveable { mutableStateOf(false) }
    var showNotificationAccessExplainer by rememberSaveable { mutableStateOf(false) }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val canRead = grants[Manifest.permission.READ_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val canWrite = grants[Manifest.permission.WRITE_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val level = resolveCalendarPermissionLevel(canRead, canWrite)
        onCalendarLevelChanged(level)
        calendarDeniedNotice = level == CalendarPermissionLevel.NONE
        actions.onToggleToolGroup(PhoneToolGroup.CALENDAR, level != CalendarPermissionLevel.NONE)
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Pinned offline micro-apps shelf
        item(key = "pinned_micro_apps") {
            PinnedMicroAppsShelf(
                pinnedApps = state.pinnedMicroApps,
                permissionRules = state.permissionRules,
                onOpenApp = actions.onOpenMicroApp,
                onRenameApp = actions.onRenameMicroApp,
                onDeleteApp = actions.onDeleteMicroApp,
                onPinToHomeScreen = actions.onPinMicroAppToHomeScreen,
                onRevokePermissionRule = actions.onRevokePermissionRule,
            )
        }

        // Phone Tools (agynt-android-mcp)
        item(key = "phone_tools") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Phone Tools",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = if (state.mcpPort > 0) "On-device tools ready" else "On-device tools paused",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.mcpPort > 0) colors.signalEmerald else colors.inkMuted,
                        )
                    }
                }

                PhoneToolGroup.entries.forEach { group ->
                    val checked = group in state.enabledToolGroups
                    AgyntToggleRow(
                        checked = checked,
                        onCheckedChange = { wantEnable ->
                            when {
                                group == PhoneToolGroup.CALENDAR && wantEnable -> {
                                    calendarDeniedNotice = false
                                    calendarPermLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.READ_CALENDAR,
                                            Manifest.permission.WRITE_CALENDAR,
                                        ),
                                    )
                                }
                                group == PhoneToolGroup.NOTIFICATIONS && wantEnable -> {
                                    showNotificationAccessExplainer = true
                                }
                                group == PhoneToolGroup.ACCESSIBILITY && wantEnable -> {
                                    showAccessibilityExplainer = true
                                }
                                else -> {
                                    if (group == PhoneToolGroup.CALENDAR) calendarDeniedNotice = false
                                    actions.onToggleToolGroup(group, wantEnable)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = group.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = group.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                        }
                    }
                    if (group == PhoneToolGroup.CALENDAR &&
                        ((checked && calendarLevel != CalendarPermissionLevel.FULL) || calendarDeniedNotice)
                    ) {
                        val partialMsg = calendarPartialAccessMessage(calendarLevel)
                        if (partialMsg != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = partialMsg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                                )
                                if (calendarLevel == CalendarPermissionLevel.READ_ONLY ||
                                    calendarLevel == CalendarPermissionLevel.WRITE_ONLY
                                ) {
                                    TextButton(
                                        onClick = {
                                            calendarPermLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.READ_CALENDAR,
                                                    Manifest.permission.WRITE_CALENDAR,
                                                ),
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.mind_calendar_grant_full), color = colors.signalAmber)
                                    }
                                }
                                TextButton(
                                    onClick = { openAppDetailsSettings(context) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.action_open_settings), color = colors.signalAmber)
                                }
                            }
                        }
                    }
                    if (group == PhoneToolGroup.NOTIFICATIONS) {
                        val notifBanner = resolveNotificationAccessStatusBanner(
                            appToggleEnabled = checked,
                            listenerConnected = notificationListenerConnected,
                            listenerEnabledInSettings = notificationListenerEnabledInSettings,
                        )
                        if (notifBanner.visible) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (notifBanner.isReady) colors.signalEmeraldDim else colors.signalAmberDim)
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = notifBanner.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (notifBanner.isReady) colors.signalEmerald else colors.signalAmber,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        notifBanner.actionLabel,
                                        color = if (notifBanner.isReady) colors.signalEmerald else colors.signalAmber,
                                    )
                                }
                            }
                        }
                    }
                    if (group == PhoneToolGroup.ACCESSIBILITY) {
                        val a11yBanner = resolveAccessibilityStatusBanner(
                            appToggleEnabled = checked,
                            accessibilityConnected = accessibilityConnected,
                            accessibilityEnabledInSettings = accessibilityEnabledInSettings,
                        )
                        if (a11yBanner.visible) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (a11yBanner.isReady) colors.signalEmeraldDim else colors.signalAmberDim)
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = a11yBanner.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (a11yBanner.isReady) colors.signalEmerald else colors.signalAmber,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        a11yBanner.actionLabel,
                                        color = if (a11yBanner.isReady) colors.signalEmerald else colors.signalAmber,
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = colors.hairline)

                var excludedPkgInput by rememberSaveable { mutableStateOf("") }
                var excludedPkgError by rememberSaveable { mutableStateOf<String?>(null) }
                val sortedExcludedPackages = remember(state.ambientExcludedPackages) {
                    state.ambientExcludedPackages.sorted()
                }

                AgyntToggleRow(
                    checked = state.ambientScreenCaptureEnabled,
                    onCheckedChange = actions.onToggleAmbientScreenCapture,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Ambient screen context",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Attach a 30-second redacted snapshot of your prior app when launching Ask Agynt from Quick Settings or widgets",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Excluded apps",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                    )
                    Text(
                        text = "Applies to Ambient screen context and Notification access. System UI, launchers, password managers, OTP authenticators, and banking apps are always excluded.",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AgyntPillSearchField(
                            value = excludedPkgInput,
                            onValueChange = {
                                excludedPkgInput = it
                                excludedPkgError = null
                            },
                            placeholder = "com.example.app",
                            showSearchIcon = false,
                            containerColor = colors.stratumWell,
                            clearContentDescription = "Clear package name",
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                val ok = actions.onAddAmbientExcludedPackage(excludedPkgInput)
                                if (ok) {
                                    excludedPkgInput = ""
                                    excludedPkgError = null
                                } else {
                                    excludedPkgError = "Enter a valid Android package name (e.g. com.example.app)."
                                }
                            },
                            enabled = excludedPkgInput.isNotBlank(),
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Add")
                        }
                    }
                    excludedPkgError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                    sortedExcludedPackages.forEach { pkg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = pkg,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { actions.onRemoveAmbientExcludedPackage(pkg) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove $pkg from excluded apps",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                if (state.permissionRules.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Saved Allow Rules",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkSecondary,
                        )
                        state.permissionRules.forEach { rule ->
                            val matcherSummary = remember(rule.matcherJson) {
                                PermissionRuleMatcher.formatMatcherSummary(rule.matcherJson)
                            }
                            val scopeDetail = remember(rule.scope, matcherSummary) {
                                if (rule.scope.isBlank() || rule.scope == "*") {
                                    matcherSummary
                                } else {
                                    "$matcherSummary · ${rule.scope}"
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised)
                                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = rule.toolName,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = scopeDetail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(
                                    onClick = { actions.onRevokePermissionRule(rule.ruleId) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Revoke", color = colors.signalCrimson)
                                }
                            }
                        }
                    }
                }
            }
        }

        // UI Recipes (teach-by-demonstration recorder & batch replay)
        item(key = "ui_recipes") {
            UiRecipesCard(
                recipes = state.uiRecipes,
                accessibilityReady = PhoneToolGroup.ACCESSIBILITY in state.enabledToolGroups &&
                    accessibilityConnected,
                isRecording = state.isRecordingUiRecipe,
                recordedStepCount = state.recordedUiRecipeStepCount,
                onStartRecording = actions.onStartUiRecipeRecording,
                onStopRecording = actions.onStopUiRecipeRecording,
                onEditRecipe = actions.onEditUiRecipe,
                onDeleteRecipe = actions.onDeleteUiRecipe,
            )
        }

        // Web Search configuration (keyless default + optional API providers)
        item(key = "web_search_config") {
            WebSearchConfigCard(
                activeProvider = state.webSearchProvider,
                savedSearxngUrl = state.webSearchSearxngUrl,
                savedKeyProviders = state.webSearchSavedKeyProviders,
                testInProgress = state.webSearchTestInProgress,
                testResult = state.webSearchTestResult,
                onSave = actions.onSaveWebSearchConfig,
                onTestSearch = actions.onTestWebSearchConnection,
                onClearTestResult = actions.onClearWebSearchTestResult,
            )
        }

        // External MCP Servers
        item(key = "external_mcp_servers") {
            ExternalMcpServersCard(
                servers = state.mcpServers,
                runtimeAwake = state.runtimeAwake,
                configDirty = state.mcpConfigDirty,
                testInProgress = state.mcpTestInProgress,
                testResult = state.mcpTestResult,
                onLoadSecret = actions.onLoadMcpServerSecret,
                onSaveServer = actions.onSaveMcpServer,
                onToggleEnabled = actions.onToggleMcpServerEnabled,
                onDeleteServer = actions.onDeleteMcpServer,
                onTestConnection = actions.onTestMcpServerConnection,
                onClearTestResult = actions.onClearMcpTestResult,
                onImportServers = actions.onImportMcpServers,
                onReloadRuntime = actions.onReloadRuntimeForMcp,
                statusMessage = statusMessage,
                onConsumeStatusMessage = onClearStatusMessage,
            )
        }
    }

    state.editingUiRecipe?.let { recipe ->
        UiRecipeEditorDialog(
            recipe = recipe,
            onSave = actions.onSaveUiRecipe,
            onDismiss = actions.onDismissUiRecipeEditor,
            onRecordAgain = {
                actions.onDismissUiRecipeEditor()
                actions.onStartUiRecipeRecording()
            },
        )
    }

    if (showNotificationAccessExplainer) {
        AlertDialog(
            onDismissRequest = { showNotificationAccessExplainer = false },
            containerColor = colors.stratumRaised,
            title = { Text("Enable Notification access?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Optional notification access lets Agynt read recent incoming alerts in Assistant/Voice Mode and trigger proactive routines on matching notifications.\n\n" +
                        "Privacy guarantees:\n" +
                        "• Strictly in-memory only (max 100 items, 24-hour expiration, never written to disk or SQLite)\n" +
                        "• Password managers, OTP authenticators, banking apps, ongoing alerts, and Excluded apps are always ignored\n" +
                        "• Tokens and credentials are automatically redacted before buffering\n" +
                        "• Turning this off immediately clears the in-memory buffer",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showNotificationAccessExplainer = false
                        actions.onToggleToolGroup(PhoneToolGroup.NOTIFICATIONS, true)
                        if (!AgyntNotificationListenerService.isEnabledInSettings(context)) {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        }
                    },
                ) {
                    Text("Enable", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNotificationAccessExplainer = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showAccessibilityExplainer) {
        AlertDialog(
            onDismissRequest = { showAccessibilityExplainer = false },
            containerColor = colors.stratumRaised,
            title = { Text("Enable Screen Automation?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Optional screen tools let Agynt read what's on your screen and tap, type, scroll, or open apps.\n\n" +
                        "Privacy guarantees:\n" +
                        "• Read strictly on demand when you ask (no background scraping)\n" +
                        "• Password and PIN fields are automatically redacted\n" +
                        "• Messaging, payment, delete, and system settings actions always require explicit one-time approval\n" +
                        "• Off by default; disable tool access here and revoke the Accessibility permission in Android Settings anytime",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAccessibilityExplainer = false
                        actions.onToggleToolGroup(PhoneToolGroup.ACCESSIBILITY, true)
                        if (!AgyntAccessibilityService.isEnabledInSettings(context)) {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        }
                    },
                ) {
                    Text("Enable", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAccessibilityExplainer = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}
