package us.snakepit.agynt.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.NtfyHookSnippetGenerator
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.runtime.StorageMetrics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset

enum class MindSection(val label: String) {
    MEMORY("Memory"),
    INBOX("Inbox"),
    TOOLS("Tools"),
    SETTINGS("Settings"),
}

private val idleOptions = listOf(5 to "5m", 10 to "10m", 30 to "30m", 0 to "Never")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MindScreen(
    bootstrapState: BootstrapState.Ready,
    selectedSection: MindSection = MindSection.MEMORY,
    onSelectSection: (MindSection) -> Unit = {},
    updatingAgyCli: Boolean = false,
    pruningBackups: Boolean = false,
    compactingConversations: Boolean = false,
    runtimeAwake: Boolean,
    memoryFiles: List<MemoryFileEntry>,
    memorySearchResults: List<MemorySearchHit>,
    memoryEditorState: MemoryEditorState = MemoryEditorState.Closed,
    zipImportPreviewState: ZipImportPreviewState = ZipImportPreviewState.Closed,
    memoryZipExporting: Boolean = false,
    memoryZipImporting: Boolean = false,
    pendingUndoAction: PendingUndoAction? = null,
    skills: List<SkillEntry>,
    skillImporting: Boolean,
    personas: List<PersonaRecord> = emptyList(),
    activePersonaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    statusMessage: String?,
    bootstrapLogs: List<String>,
    stderrTail: List<String>,
    doctorReport: DoctorReport?,
    doctorRunning: Boolean,
    storageMetrics: StorageMetrics? = null,
    themePreset: AgyntThemePreset,
    keepaliveEnabled: Boolean,
    idleTimeoutMinutes: Int,
    mcpPort: Int,
    enabledToolGroups: Set<PhoneToolGroup>,
    permissionRules: List<PermissionRuleRecord>,
    mcpServers: List<McpServerRecord>,
    mcpConfigDirty: Boolean,
    mcpTestInProgress: Boolean,
    mcpTestResult: McpTestResult?,
    routines: List<RoutineRecord>,
    routineRunCounts: Map<String, Int>,
    activeRoutineRuns: List<RoutineRunRecord>,
    runningRoutineIds: Set<String>,
    pinnedProjects: List<PinnedProjectRecord>,
    inboxItems: List<InboxItemRecord>,
    unreadInboxCount: Int,
    quotaSnapshot: AgyQuotaSnapshot?,
    quotaRefreshing: Boolean,
    ntfyEnabled: Boolean,
    ntfyServerUrl: String,
    ntfyTopic: String,
    ntfyConnected: Boolean,
    hasNtfyToken: Boolean,
    upEndpoint: String?,
    upRegistrationError: String?,
    detectedPushDistributor: UnifiedPushDistributor?,
    backupUiState: BackupUiState,
    onSearchMemory: (String) -> Unit,
    onReadMemoryFile: suspend (String) -> String = { "" },
    onOpenMemoryEditor: (MemoryFileEntry) -> Unit = {},
    onRetryMemoryEditor: () -> Unit = {},
    onCloseMemoryEditor: () -> Unit = {},
    onSaveMemoryFile: (String, String) -> Unit,
    onCreateNote: (String, String) -> Unit,
    onDeleteMemoryFile: (String) -> Unit,
    onExportMemoryZip: (Uri) -> Unit = {},
    onInspectMemoryZip: (Uri) -> Unit = {},
    onConfirmMemoryZipImport: () -> Unit = {},
    onDismissMemoryZipPreview: () -> Unit = {},
    onUndoPendingDeletion: (String) -> Unit = {},
    onClearPendingUndo: (String) -> Unit = {},
    onReadPersonaInstructions: suspend (String) -> String = { "" },
    onSavePersona: (String?, String, String, String, String, String?, String?, Set<PhoneToolGroup>, String, Boolean) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
    onDuplicatePersona: (String) -> Unit = {},
    onDeletePersona: (String) -> Unit = {},
    onStartChatWithPersona: (String) -> Unit = {},
    onReadSkill: suspend (String) -> String,
    onCreateSkill: (String, String, String) -> Unit,
    onSaveSkill: (String, String) -> Unit,
    onToggleSkillEnabled: (String, Boolean) -> Unit,
    onDeleteSkill: (String) -> Unit,
    onImportSkillMarkdown: (String) -> Unit,
    onImportSkillFile: (Uri) -> Unit,
    onImportSkillFromGitHub: (String) -> Unit,
    onSaveWebDavConfig: (String, String, String, String?, String?, Boolean, Int) -> Unit,
    onTestWebDavConnection: (String, String, String, String?) -> Unit,
    onBackupNow: (String?) -> Unit,
    onRefreshRemoteBackups: () -> Unit,
    onRestoreFromWebDav: (RemoteBackupEntry, String, RestoreMode) -> Unit,
    onExportEncryptedBackup: (Uri, String) -> Unit,
    onRestoreFromLocalUri: (Uri, String?, RestoreMode) -> Unit,
    onRollbackSnapshot: (String) -> Unit,
    onDismissRestoredSshNotice: () -> Unit,
    onSelectTheme: (AgyntThemePreset) -> Unit,
    onToggleKeepalive: (Boolean) -> Unit,
    onSelectIdleTimeout: (Int) -> Unit,
    onToggleToolGroup: (PhoneToolGroup, Boolean) -> Unit,
    onRevokePermissionRule: (String) -> Unit,
    onSaveRoutine: (RoutineDraft) -> Unit,
    onLoadRoutineRuns: (String) -> Unit,
    onClearRoutineRunsHistory: () -> Unit = {},
    onLoadMcpServerSecret: suspend (String) -> StoredMcpSecret,
    onSaveMcpServer: (McpServerDraft) -> Unit,
    onToggleMcpServerEnabled: (String, Boolean) -> Unit,
    onDeleteMcpServer: (String) -> Unit,
    onTestMcpServerConnection: (McpServerDraft) -> Unit,
    onClearMcpTestResult: () -> Unit,
    onImportMcpServers: (List<ParsedMcpServer>) -> Unit,
    onReloadRuntimeForMcp: () -> Unit,
    onToggleRoutineEnabled: (String, Boolean) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    onRunRoutineNow: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenInboxItem: (InboxItemRecord) -> Unit,
    onMarkInboxRead: (String) -> Unit,
    onMarkAllInboxRead: () -> Unit,
    onDeleteInboxItem: (String) -> Unit,
    onSaveNtfyConfig: (Boolean, String, String, String?) -> Unit,
    onSendTestNtfyAlert: () -> Unit,
    onRefreshPushDistributor: () -> Unit,
    onAutoConfigureNtfy: () -> Unit,
    onDisconnectUnifiedPush: () -> Unit,
    onRefreshQuota: () -> Unit,
    onSleepRuntimeNow: () -> Unit,
    onUpdateAgy: () -> Unit,
    onPruneBackups: () -> Unit,
    onRunSystemDoctor: () -> Unit,
    onBuildRedactedBundle: () -> String,
    onCompactConversations: () -> Unit,
    onSignOut: () -> Unit,
    onClearStatusMessage: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationsGranted by remember { mutableStateOf(AgyntNotifications.hasNotificationPermission(context)) }
    var exactAlarmsGranted by remember { mutableStateOf(ReminderScheduler.canScheduleExactAlarms(context)) }
    val accessibilityConnected by AgyntAccessibilityService.isConnected.collectAsState()
    var accessibilityEnabledInSettings by remember {
        mutableStateOf(AgyntAccessibilityService.isEnabledInSettings(context))
    }
    var showAccessibilityExplainer by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = AgyntNotifications.hasNotificationPermission(context)
                exactAlarmsGranted = ReminderScheduler.canScheduleExactAlarms(context)
                accessibilityEnabledInSettings = AgyntAccessibilityService.isEnabledInSettings(context)
                onRefreshPushDistributor()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        notificationsGranted = AgyntNotifications.hasNotificationPermission(context)
    }
    fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !AgyntNotifications.hasNotificationPermission(context)
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val scope = rememberCoroutineScope()
    var openSkillJob by remember { mutableStateOf<Job?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var skillSearchQuery by remember { mutableStateOf("") }
    var editorText by remember { mutableStateOf("") }
    var showDiscardMemoryDialog by remember { mutableStateOf(false) }
    var showDiscardNewNoteDialog by remember { mutableStateOf(false) }
    var showSignOutConfirm by remember { mutableStateOf(false) }
    val openMemoryEntry: (MemoryFileEntry) -> Unit = { entry ->
        showDiscardMemoryDialog = false
        onOpenMemoryEditor(entry)
    }
    LaunchedEffect(memoryEditorState) {
        when (memoryEditorState) {
            is MemoryEditorState.Ready -> {
                editorText = memoryEditorState.originalContent
            }
            is MemoryEditorState.Loading, is MemoryEditorState.Error -> {
                editorText = ""
            }
            MemoryEditorState.Closed -> {
                editorText = ""
                showDiscardMemoryDialog = false
            }
        }
    }
    var editingSkill by remember { mutableStateOf<SkillEntry?>(null) }
    var skillEditorText by remember { mutableStateOf("") }
    var showNewSkillDialog by remember { mutableStateOf(false) }
    var newSkillName by remember { mutableStateOf("") }
    var newSkillDescription by remember { mutableStateOf("") }
    var newSkillInstructions by remember { mutableStateOf("") }
    var showImportSkillSheet by remember { mutableStateOf(false) }
    var importSkillSource by remember { mutableStateOf("markdown") } // markdown | file | github
    var importSkillMarkdownDraft by remember { mutableStateOf("") }
    var importSkillGitHubUrl by remember { mutableStateOf("") }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var newNoteTitle by remember { mutableStateOf("") }
    var newNoteBody by remember { mutableStateOf("") }
    var showRoutineEditorSheet by remember { mutableStateOf(false) }
    var editingRoutine by remember { mutableStateOf<RoutineRecord?>(null) }
    var historyRoutine by remember { mutableStateOf<RoutineRecord?>(null) }
    var ntfyExpanded by remember { mutableStateOf(ntfyEnabled || !upEndpoint.isNullOrBlank()) }
    var ntfyServerDraft by remember(ntfyServerUrl) { mutableStateOf(ntfyServerUrl) }
    var ntfyTopicDraft by remember(ntfyTopic) { mutableStateOf(ntfyTopic) }
    var ntfyTokenDraft by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(pendingUndoAction?.id) {
        val action = pendingUndoAction ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val timeoutJob = launch {
            delay(5_000L)
            snackbarHostState.currentSnackbarData?.dismiss()
        }
        val result = try {
            snackbarHostState.showSnackbar(
                message = action.message,
                actionLabel = "Undo",
                duration = SnackbarDuration.Indefinite,
            )
        } finally {
            timeoutJob.cancel()
        }
        if (result == SnackbarResult.ActionPerformed) {
            onUndoPendingDeletion(action.id)
        } else {
            onClearPendingUndo(action.id)
        }
    }
    LaunchedEffect(statusMessage) {
        val message = statusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            message = message,
            actionLabel = "OK",
            duration = SnackbarDuration.Short,
        )
        onClearStatusMessage()
    }
    var showUpdateConfirm by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showDoctorSheet by remember { mutableStateOf(false) }
    var showCreatePersonaDialog by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf<PersonaRecord?>(null) }
    var editingPersonaInstructions by remember { mutableStateOf("") }
    var openPersonaJob by remember { mutableStateOf<Job?>(null) }
    var pendingDeletePersona by remember { mutableStateOf<PersonaRecord?>(null) }

    val skillFileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onImportSkillFile(uri)
            showImportSkillSheet = false
        }
    }
    val exportMemoryZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            onExportMemoryZip(uri)
        }
    }
    val importMemoryZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onInspectMemoryZip(uri)
        }
    }
    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.READ_CALENDAR] == true ||
            grants[Manifest.permission.WRITE_CALENDAR] == true
        onToggleToolGroup(PhoneToolGroup.CALENDAR, granted)
    }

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
                    )
                    Text(
                        text = "Memory, preferences, and on-device runtime",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }

                MindSegmentedPillBar(
                    selectedSection = selectedSection,
                    unreadInboxCount = unreadInboxCount,
                    onSelectSection = onSelectSection,
                )
            }

            LazyColumn(
                state = sectionListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (selectedSection) {
                    MindSection.MEMORY -> {
                        // Personal Memory section
                        item(key = "memory_header") {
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
                                    Text(
                                        text = "Personal Memory",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.inkPrimary,
                                    )
                                    TextButton(
                                        onClick = {
                                            newNoteTitle = ""
                                            newNoteBody = ""
                                            showNewNoteDialog = true
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("New Note")
                                    }
                                }

                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = {
                                        searchQuery = it
                                        onSearchMemory(it)
                                    },
                                    placeholder = { Text("Search memory & notes...") },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                if (searchQuery.isNotBlank()) {
                                    if (memorySearchResults.isEmpty()) {
                                        Text(
                                            text = "No matches found.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.inkMuted,
                                        )
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            memorySearchResults.take(15).forEach { hit ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(AgyntShapes.compactRow)
                                                        .background(colors.stratumRaised)
                                                        .clickable {
                                                            val entry = memoryFiles.firstOrNull { it.relativePath == hit.relativePath }
                                                            if (entry != null) {
                                                                openMemoryEntry(entry)
                                                            }
                                                        }
                                                        .padding(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = "${hit.displayName}:${hit.lineNumber}",
                                                            style = AgyntTextStyles.monoMicro,
                                                            color = colors.signalSky,
                                                        )
                                                        Text(
                                                            text = hit.snippet,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color = colors.inkSecondary,
                                                            maxLines = 2,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        memoryFiles.forEach { entry ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 52.dp)
                                                    .clip(AgyntShapes.compactRow)
                                                    .background(colors.stratumRaised)
                                                    .clickable {
                                                        openMemoryEntry(entry)
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Description,
                                                    contentDescription = null,
                                                    tint = if (entry.isCore) colors.signalAmber else colors.inkSecondary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = entry.relativePath,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = colors.inkPrimary,
                                                    )
                                                    Text(
                                                        text = if (entry.isCore) "Core memory · ${formatBytes(entry.sizeBytes)}" else "${entry.category} · ${formatBytes(entry.sizeBytes)}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.inkMuted,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { exportMemoryZipLauncher.launch("agynt-memory.zip") },
                                        enabled = !memoryZipExporting && !memoryZipImporting,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = AgyntShapes.pill,
                                    ) {
                                        if (memoryZipExporting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text("Export zip", style = MaterialTheme.typography.labelLarge)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            importMemoryZipLauncher.launch(
                                                arrayOf(
                                                    "application/zip",
                                                    "application/x-zip-compressed",
                                                    "application/octet-stream",
                                                ),
                                            )
                                        },
                                        enabled = !memoryZipExporting && !memoryZipImporting,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = AgyntShapes.pill,
                                    ) {
                                        if (memoryZipImporting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text("Import zip", style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }

                        // Skills section
                        item(key = "skills_card") {
                            val filteredSkills = remember(skills, skillSearchQuery) {
                                val q = skillSearchQuery.trim()
                                if (q.isEmpty()) {
                                    skills
                                } else {
                                    skills.filter { s ->
                                        s.slug.contains(q, ignoreCase = true) ||
                                            s.name.contains(q, ignoreCase = true) ||
                                            s.description.contains(q, ignoreCase = true)
                                    }
                                }
                            }
                            val enabledCount = skills.count { it.enabled }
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
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoAwesome,
                                            contentDescription = null,
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Column {
                                            Text(
                                                text = "Skills",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = colors.inkPrimary,
                                            )
                                            Text(
                                                text = "$enabledCount enabled · ${skills.size} total · type / in chat",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.inkMuted,
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        TextButton(
                                            onClick = {
                                                importSkillMarkdownDraft = ""
                                                importSkillGitHubUrl = ""
                                                showImportSkillSheet = true
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Import")
                                        }
                                        TextButton(
                                            onClick = {
                                                newSkillName = ""
                                                newSkillDescription = ""
                                                newSkillInstructions = ""
                                                showNewSkillDialog = true
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("New")
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = skillSearchQuery,
                                    onValueChange = { skillSearchQuery = it },
                                    placeholder = { Text("Search skills...") },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                if (filteredSkills.isEmpty()) {
                                    Text(
                                        text = if (skillSearchQuery.isBlank()) {
                                            "No skills yet. Tap New or Import to add a portable SKILL.md bundle."
                                        } else {
                                            "No skills match \"$skillSearchQuery\"."
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.inkMuted,
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        filteredSkills.forEach { skill ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 56.dp)
                                                    .clip(AgyntShapes.compactRow)
                                                    .background(colors.stratumRaised)
                                                    .clickable {
                                                        openSkillJob?.cancel()
                                                        openSkillJob = scope.launch {
                                                            skillEditorText = onReadSkill(skill.slug)
                                                            editingSkill = skill
                                                        }
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            text = "/${skill.slug}",
                                                            style = AgyntTextStyles.monoCode,
                                                            color = if (skill.enabled) colors.signalSky else colors.inkMuted,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        if (!skill.name.equals(skill.slug, ignoreCase = true)) {
                                                            Text(
                                                                text = skill.name,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = colors.inkSecondary,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        text = skill.description,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = if (skill.enabled) colors.inkSecondary else colors.inkMuted,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                Switch(
                                                    checked = skill.enabled,
                                                    onCheckedChange = { onToggleSkillEnabled(skill.slug, it) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Personas section
                        item(key = "personas_section") {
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
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "Personas",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.inkPrimary,
                                        )
                                        Text(
                                            text = "Specialized agent profiles synced to agy --agent",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.inkSecondary,
                                        )
                                    }
                                    TextButton(
                                        onClick = { showCreatePersonaDialog = true },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("New Persona")
                                    }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    personas.forEach { persona ->
                                        val visual = personaVisualStyle(persona.iconKey, colors)
                                        val isActive = persona.slug == activePersonaSlug
                                        var menuExpanded by remember(persona.personaId) { mutableStateOf(false) }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(AgyntShapes.compactRow)
                                                .background(colors.stratumRaised)
                                                .border(
                                                    width = if (isActive) 1.dp else 0.dp,
                                                    color = if (isActive) colors.signalSky.copy(alpha = 0.6f) else colors.hairline.copy(alpha = 0f),
                                                    shape = AgyntShapes.compactRow,
                                                )
                                                .clickable {
                                                    openPersonaJob?.cancel()
                                                    openPersonaJob = scope.launch {
                                                        editingPersonaInstructions = onReadPersonaInstructions(persona.slug)
                                                        editingPersona = persona
                                                    }
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(CircleShape)
                                                    .background(visual.badgeBg),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = visual.icon,
                                                    contentDescription = null,
                                                    tint = visual.iconTint,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = persona.displayName,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = colors.inkPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "@${persona.slug}",
                                                        style = AgyntTextStyles.monoMicro,
                                                        color = colors.inkMuted,
                                                        maxLines = 1,
                                                    )
                                                    if (persona.isBuiltin) {
                                                        Text(
                                                            text = "built-in",
                                                            style = AgyntTextStyles.monoMicro,
                                                            color = colors.signalSky,
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = formatPersonaSummary(persona, enabledToolGroups),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.inkSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Box {
                                                IconButton(
                                                    onClick = { menuExpanded = true },
                                                    modifier = Modifier.size(48.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.MoreVert,
                                                        contentDescription = "Persona options",
                                                        tint = colors.inkSecondary,
                                                    )
                                                }
                                                DropdownMenu(
                                                    expanded = menuExpanded,
                                                    onDismissRequest = { menuExpanded = false },
                                                    containerColor = colors.stratumElevated,
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text("Start chat") },
                                                        leadingIcon = { Icon(Icons.Rounded.ChatBubbleOutline, contentDescription = null) },
                                                        onClick = {
                                                            menuExpanded = false
                                                            onStartChatWithPersona(persona.slug)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Edit") },
                                                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                                        onClick = {
                                                            menuExpanded = false
                                                            openPersonaJob?.cancel()
                                                            openPersonaJob = scope.launch {
                                                                editingPersonaInstructions = onReadPersonaInstructions(persona.slug)
                                                                editingPersona = persona
                                                            }
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Duplicate") },
                                                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                                        onClick = {
                                                            menuExpanded = false
                                                            onDuplicatePersona(persona.personaId)
                                                        },
                                                    )
                                                    if (!persona.isBuiltin) {
                                                        DropdownMenuItem(
                                                            text = { Text("Delete", color = colors.signalCrimson) },
                                                            leadingIcon = {
                                                                Icon(
                                                                    Icons.Rounded.Delete,
                                                                    contentDescription = null,
                                                                    tint = colors.signalCrimson,
                                                                )
                                                            },
                                                            onClick = {
                                                                menuExpanded = false
                                                                pendingDeletePersona = persona
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Backup & Sync
                        item(key = "backup_sync_card") {
                            BackupSyncCard(
                                state = backupUiState,
                                onSaveWebDavConfig = onSaveWebDavConfig,
                                onTestWebDavConnection = onTestWebDavConnection,
                                onBackupNow = onBackupNow,
                                onRefreshRemoteBackups = onRefreshRemoteBackups,
                                onRestoreFromWebDav = onRestoreFromWebDav,
                                onExportEncryptedBackup = onExportEncryptedBackup,
                                onRestoreFromLocalUri = onRestoreFromLocalUri,
                                onRollbackSnapshot = onRollbackSnapshot,
                                onDismissSshNotice = onDismissRestoredSshNotice,
                            )
                        }
                    }

                    MindSection.INBOX -> {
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
                                                text = if (unreadInboxCount > 0) "Inbox ($unreadInboxCount unread)" else "Inbox",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = colors.inkPrimary,
                                            )
                                        }
                                        if (inboxItems.isNotEmpty()) {
                                            Text(
                                                text = if (inboxItems.size == 1) "Showing 1 item" else "Showing ${inboxItems.size} items",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.inkMuted,
                                            )
                                        }
                                    }
                                    if (unreadInboxCount > 0) {
                                        TextButton(onClick = onMarkAllInboxRead, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text("Mark all read", color = colors.signalSky)
                                        }
                                    }
                                }
                                if (inboxItems.isEmpty()) {
                                    Text(
                                        text = "Routine briefings and remote push alerts will appear here.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.inkMuted,
                                    )
                                } else {
                                    inboxItems.forEach { item ->
                                        val timestampLabel = remember(item.createdAt) {
                                            formatInboxTimestamp(item.createdAt)
                                        }
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(AgyntShapes.compactRow)
                                                .background(if (item.isRead) colors.stratumRaised else colors.signalAmberDim)
                                                .border(
                                                    width = if (item.isRead) 0.dp else 1.dp,
                                                    color = if (item.isRead) colors.hairline.copy(alpha = 0f) else colors.signalAmber.copy(alpha = 0.28f),
                                                    shape = AgyntShapes.compactRow,
                                                )
                                                .clickable { onOpenInboxItem(item) }
                                                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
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
                                                if (!item.isRead) {
                                                    TextButton(
                                                        onClick = { onMarkInboxRead(item.itemId) },
                                                        modifier = Modifier.heightIn(min = 48.dp),
                                                    ) {
                                                        Text("Read", color = colors.signalSky)
                                                    }
                                                }
                                                IconButton(
                                                    onClick = { onDeleteInboxItem(item.itemId) },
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
                                        Text("Scheduled Routines", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                                    }
                                    TextButton(
                                        onClick = {
                                            editingRoutine = null
                                            showRoutineEditorSheet = true
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Add")
                                    }
                                }
                                if (routines.isEmpty()) {
                                    Text(
                                        text = "Schedule recurring check-ins like a Morning Briefing. Quiet runs skip notifications when nothing needs attention.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.inkMuted,
                                    )
                                } else {
                                    val projectsById = remember(pinnedProjects) { pinnedProjects.associateBy { it.projectId } }
                                    routines.forEach { rt ->
                                        val isRunning = rt.routineId in runningRoutineIds
                                        val runCount = routineRunCounts[rt.routineId] ?: 0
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
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(rt.title, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                                                    Text(
                                                        text = RoutineSchedule.formatScheduleLabel(rt.cronOrSchedule) +
                                                            targetLabel +
                                                            (if (rt.requireWifi) " · Wi-Fi" else "") +
                                                            (if (rt.requireCharging) " · Charging" else "") +
                                                            (if (rt.silentUnlessNotable) " · News only" else ""),
                                                        style = AgyntTextStyles.monoMicro,
                                                        color = colors.signalEmerald,
                                                    )
                                                }
                                                Switch(
                                                    checked = rt.enabled,
                                                    onCheckedChange = { onToggleRoutineEnabled(rt.routineId, it) },
                                                )
                                            }
                                            if (isRunning) {
                                                Text(
                                                    text = "Running now...",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.signalSky,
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
                                                OutlinedButton(
                                                    onClick = { onRunRoutineNow(rt.routineId) },
                                                    enabled = !isRunning,
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) {
                                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(if (isRunning) "Running..." else "Run now")
                                                }
                                                TextButton(
                                                    onClick = {
                                                        editingRoutine = rt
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
                                                        onLoadRoutineRuns(rt.routineId)
                                                        historyRoutine = rt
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
                                                    onClick = { onDeleteRoutine(rt.routineId) },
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

                        // Remote Push Alerts (ntfy.sh / UnifiedPush) — collapsed when disabled, immediate switch persistence
                        item(key = "ntfy_card") {
                            val activeUpEndpoint = upEndpoint?.takeIf { it.isNotBlank() }
                            val distributorLabel = detectedPushDistributor?.label ?: "ntfy"
                            val hookSnippet = if (activeUpEndpoint != null) {
                                NtfyHookSnippetGenerator.generateUnifiedPushCurlSnippet(activeUpEndpoint)
                            } else {
                                NtfyHookSnippetGenerator.generateCurlSnippet(
                                    serverUrl = ntfyServerDraft,
                                    topic = ntfyTopicDraft,
                                    hasAuthToken = hasNtfyToken || ntfyTokenDraft.isNotBlank(),
                                )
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
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { ntfyExpanded = !ntfyExpanded },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Remote Push Alerts (ntfy.sh)",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.inkPrimary,
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (activeUpEndpoint != null || ntfyConnected) colors.signalEmerald else colors.inkMuted,
                                                    ),
                                            )
                                            Text(
                                                text = when {
                                                    activeUpEndpoint != null -> "UnifiedPush active · $distributorLabel"
                                                    ntfyConnected -> "Connected (live updates)"
                                                    ntfyEnabled -> "Connecting..."
                                                    else -> "Disabled (optional)"
                                                },
                                                style = AgyntTextStyles.monoMicro,
                                                color = if (activeUpEndpoint != null || ntfyConnected) colors.signalEmerald else colors.inkSecondary,
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (activeUpEndpoint != null) {
                                            TextButton(
                                                onClick = onDisconnectUnifiedPush,
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text("Disconnect", color = colors.signalCrimson)
                                            }
                                        } else {
                                            Switch(
                                                checked = ntfyEnabled,
                                                onCheckedChange = { wantEnable ->
                                                    if (!wantEnable) {
                                                        onSaveNtfyConfig(false, ntfyServerDraft, ntfyTopicDraft, null)
                                                    } else if (ntfyServerDraft.isNotBlank() && ntfyTopicDraft.isNotBlank()) {
                                                        requestNotificationsIfNeeded()
                                                        onSaveNtfyConfig(
                                                            true,
                                                            ntfyServerDraft,
                                                            ntfyTopicDraft,
                                                            ntfyTokenDraft.takeIf { it.isNotBlank() },
                                                        )
                                                        ntfyTokenDraft = ""
                                                    } else {
                                                        ntfyExpanded = true
                                                        scope.launch {
                                                            snackbarHostState.currentSnackbarData?.dismiss()
                                                            snackbarHostState.showSnackbar(
                                                                message = "Enter server URL and topic, then tap Save.",
                                                                actionLabel = "OK",
                                                                duration = SnackbarDuration.Short,
                                                            )
                                                        }
                                                    }
                                                },
                                            )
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
                                                Text("Server: $ntfyServerUrl", style = AgyntTextStyles.monoMicro, color = colors.inkSecondary)
                                                Text("Topic: $ntfyTopic", style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
                                                Text("Endpoint: $activeUpEndpoint", style = AgyntTextStyles.monoMicro, color = colors.inkMuted)
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Button(
                                                    onClick = onSendTestNtfyAlert,
                                                    shape = AgyntShapes.pill,
                                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                                ) {
                                                    Text("Test Alert")
                                                }
                                                OutlinedButton(
                                                    onClick = onAutoConfigureNtfy,
                                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                                ) {
                                                    Text("Re-sync")
                                                }
                                            }
                                        } else {
                                            if (detectedPushDistributor != null) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(AgyntShapes.compactRow)
                                                        .background(colors.signalSkyDim)
                                                        .padding(12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Text(
                                                        text = "Detected ${detectedPushDistributor.label} on this device. Auto-configure to receive push alerts via UnifiedPush without keeping a background stream open.",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = colors.signalSky,
                                                    )
                                                    if (!upRegistrationError.isNullOrBlank()) {
                                                        Text(
                                                            text = upRegistrationError,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.signalCrimson,
                                                        )
                                                    }
                                                    Button(
                                                        onClick = {
                                                            requestNotificationsIfNeeded()
                                                            onAutoConfigureNtfy()
                                                        },
                                                        shape = AgyntShapes.pill,
                                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                                    ) {
                                                        Text("Auto-configure with ${detectedPushDistributor.label}")
                                                    }
                                                }
                                            } else if (!upRegistrationError.isNullOrBlank()) {
                                                Text(
                                                    text = upRegistrationError,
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
                                            OutlinedTextField(
                                                value = ntfyTokenDraft,
                                                onValueChange = { ntfyTokenDraft = it },
                                                label = { Text(if (hasNtfyToken) "Bearer token (saved securely — blank keeps)" else "Bearer token (optional)") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Button(
                                                    onClick = {
                                                        val enableOnSave = ntfyServerDraft.isNotBlank() && ntfyTopicDraft.isNotBlank()
                                                        if (enableOnSave) requestNotificationsIfNeeded()
                                                        onSaveNtfyConfig(
                                                            enableOnSave,
                                                            ntfyServerDraft,
                                                            ntfyTopicDraft,
                                                            ntfyTokenDraft.takeIf { it.isNotBlank() },
                                                        )
                                                        ntfyTokenDraft = ""
                                                    },
                                                    shape = AgyntShapes.pill,
                                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                                ) {
                                                    Text("Save")
                                                }
                                                OutlinedButton(
                                                    onClick = onSendTestNtfyAlert,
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
                                                    scope.launch {
                                                        snackbarHostState.currentSnackbarData?.dismiss()
                                                        snackbarHostState.showSnackbar(
                                                            message = "Copied hook snippet",
                                                            actionLabel = "OK",
                                                            duration = SnackbarDuration.Short,
                                                        )
                                                    }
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
                    }

                    MindSection.TOOLS -> {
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
                                        )
                                        Text(
                                            text = if (mcpPort > 0) "On-device tools ready" else "On-device tools paused",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (mcpPort > 0) colors.signalEmerald else colors.inkMuted,
                                        )
                                    }
                                }

                                PhoneToolGroup.entries.forEach { group ->
                                    val checked = group in enabledToolGroups
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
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
                                        Switch(
                                            checked = checked,
                                            onCheckedChange = { wantEnable ->
                                                when {
                                                    group == PhoneToolGroup.CALENDAR && wantEnable -> {
                                                        calendarPermLauncher.launch(
                                                            arrayOf(
                                                                Manifest.permission.READ_CALENDAR,
                                                                Manifest.permission.WRITE_CALENDAR,
                                                            ),
                                                        )
                                                    }
                                                    group == PhoneToolGroup.ACCESSIBILITY && wantEnable -> {
                                                        showAccessibilityExplainer = true
                                                    }
                                                    else -> {
                                                        onToggleToolGroup(group, wantEnable)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (group == PhoneToolGroup.ACCESSIBILITY && checked) {
                                        val a11yReady = accessibilityConnected || accessibilityEnabledInSettings
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(AgyntShapes.compactRow)
                                                .background(if (a11yReady) colors.signalEmeraldDim else colors.signalAmberDim)
                                                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = if (accessibilityConnected) {
                                                    "Accessibility Service connected"
                                                } else if (accessibilityEnabledInSettings) {
                                                    "Accessibility Service enabled — waiting for system bind"
                                                } else {
                                                    "Enable Agynt in Android Accessibility Settings"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (a11yReady) colors.signalEmerald else colors.signalAmber,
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
                                                Text("Open Settings", color = if (a11yReady) colors.signalEmerald else colors.signalAmber)
                                            }
                                        }
                                    }
                                }

                                if (permissionRules.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "Saved Allow Rules",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.inkSecondary,
                                        )
                                        permissionRules.forEach { rule ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(AgyntShapes.compactRow)
                                                    .background(colors.stratumRaised)
                                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = PhoneToolRegistry.displayNameForTool(rule.toolName),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = colors.inkPrimary,
                                                    )
                                                    val scopeLabel = if (rule.scope.isBlank() || rule.scope == "*") {
                                                        "Always allowed"
                                                    } else {
                                                        "Always allowed · ${rule.scope}"
                                                    }
                                                    Text(
                                                        text = scopeLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.inkMuted,
                                                    )
                                                }
                                                TextButton(
                                                    onClick = { onRevokePermissionRule(rule.ruleId) },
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

                        // External MCP Servers
                        item(key = "external_mcp_servers") {
                            ExternalMcpServersCard(
                                servers = mcpServers,
                                runtimeAwake = runtimeAwake,
                                configDirty = mcpConfigDirty,
                                testInProgress = mcpTestInProgress,
                                testResult = mcpTestResult,
                                onLoadSecret = onLoadMcpServerSecret,
                                onSaveServer = onSaveMcpServer,
                                onToggleEnabled = onToggleMcpServerEnabled,
                                onDeleteServer = onDeleteMcpServer,
                                onTestConnection = onTestMcpServerConnection,
                                onClearTestResult = onClearMcpTestResult,
                                onImportServers = onImportMcpServers,
                                onReloadRuntime = onReloadRuntimeForMcp,
                            )
                        }
                    }

                    MindSection.SETTINGS -> {
                        // Account Quota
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
                                        Text("Account Quota", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                                        val age = AgyQuotaParser.formatRelativeAge(quotaSnapshot?.fetchedAtIso, System.currentTimeMillis())
                                        Text(
                                            text = if (quotaRefreshing) "Checking usage..." else age?.let { "Synced $it" } ?: "Tap refresh to check usage",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.inkMuted,
                                        )
                                    }
                                    TextButton(
                                        onClick = onRefreshQuota,
                                        enabled = !quotaRefreshing,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Refresh")
                                    }
                                }
                                if (quotaSnapshot != null) {
                                    val nowMs = System.currentTimeMillis()
                                    quotaSnapshot.geminiFiveHour?.let { QuotaRow("Gemini · 5h", it, nowMs) }
                                    quotaSnapshot.geminiWeekly?.let { QuotaRow("Gemini · Weekly", it, nowMs) }
                                    quotaSnapshot.thirdPartyFiveHour?.let { QuotaRow("Claude & GPT · 5h", it, nowMs) }
                                    quotaSnapshot.thirdPartyWeekly?.let { QuotaRow("Claude & GPT · Weekly", it, nowMs) }
                                }
                            }
                        }

                        // Appearance & Behavior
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
                                )

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AgyntThemePreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = themePreset == preset,
                                            onClick = { onSelectTheme(preset) },
                                            label = { Text(preset.label) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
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
                                    Switch(
                                        checked = keepaliveEnabled,
                                        onCheckedChange = onToggleKeepalive,
                                    )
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
                                                text = "Notifications are disabled",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = colors.signalAmber,
                                            )
                                        }
                                        Text(
                                            text = "Enable notifications so reminders and active-turn keepalive alerts appear.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.inkPrimary,
                                        )
                                        Button(
                                            onClick = {
                                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                } else {
                                                    runCatching {
                                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                                        context.startActivity(intent)
                                                    }
                                                }
                                            },
                                            shape = AgyntShapes.pill,
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = colors.signalAmber,
                                                contentColor = colors.inkInverse,
                                            ),
                                        ) {
                                            Text("Enable Notifications")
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
                                            FilterChip(
                                                selected = idleTimeoutMinutes == mins,
                                                onClick = { onSelectIdleTimeout(mins) },
                                                label = { Text(label) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                }

                                if (runtimeAwake) {
                                    OutlinedButton(
                                        onClick = onSleepRuntimeNow,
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

                        // Runtime & Storage
                        item(key = "runtime_storage") {
                            val storage = storageMetrics ?: bootstrapState.storage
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
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(AgyntShapes.compactRow)
                                        .background(colors.stratumRaised)
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    StorageRow("Assistant version", bootstrapState.agyVersion)
                                    StorageRow("System files", storage?.let { formatMb(it.rootfsBytes) } ?: "Calculating...")
                                    StorageRow("Assistant engine", storage?.let { formatMb(it.agyBinaryBytes) } ?: "Calculating...")
                                    StorageRow("Old backups", storage?.let { formatMb(it.oldBackupsBytes) } ?: "Calculating...")
                                    StorageRow("Home & memory", storage?.let { formatMb(it.homeBytes) } ?: "Calculating...")
                                    StorageRow("Cache", storage?.let { formatMb(it.cacheBytes) } ?: "Calculating...")
                                    StorageRow("Total", storage?.let { formatMb(it.totalBytes) } ?: "Calculating...")
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { showUpdateConfirm = true },
                                        enabled = !updatingAgyCli,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        if (updatingAgyCli) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                                color = colors.signalSky,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text("Updating...")
                                        } else {
                                            Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Check for Updates")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onPruneBackups,
                                        enabled = !pruningBackups,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        if (pruningBackups) {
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
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onCompactConversations,
                                        enabled = !compactingConversations,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        if (compactingConversations) {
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
                                    OutlinedButton(
                                        onClick = { showSignOutConfirm = true },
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

                                OutlinedButton(
                                    onClick = {
                                        showDoctorSheet = true
                                        onRunSystemDoctor()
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
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clip(AgyntShapes.compactRow)
                                        .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                        .clickable { showDiagnostics = !showDiagnostics }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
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
                                        logLines = stderrTail + bootstrapLogs.takeLast(15),
                                        emptyMessage = "No diagnostic logs.",
                                        shareBundleProvider = onBuildRedactedBundle,
                                    )
                                }
                            }
                        }
                    }
                }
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
            val isUndoSnackbar = data.visuals.actionLabel == "Undo"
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
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = data.visuals.message,
                    style = if (isUndoSnackbar) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
                    color = if (isUndoSnackbar) colors.inkPrimary else colors.inkInverse,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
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
            }
        }
    }

    editingSkill?.let { skill ->
        val skillSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        ModalBottomSheet(
            onDismissRequest = { editingSkill = null },
            sheetState = skillSheetState,
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "/${skill.slug}",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "SKILL.md · ${formatBytes(skill.sizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                    TextButton(
                        onClick = {
                            onDeleteSkill(skill.slug)
                            editingSkill = null
                        },
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete", color = colors.signalCrimson)
                    }
                }
                OutlinedTextField(
                    value = skillEditorText,
                    onValueChange = { skillEditorText = it },
                    textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                    minLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onSaveSkill(skill.slug, skillEditorText)
                        editingSkill = null
                    },
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Save Skill")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showNewSkillDialog) {
        AlertDialog(
            onDismissRequest = { showNewSkillDialog = false },
            containerColor = colors.stratumRaised,
            title = { Text("New Skill", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Creates a portable SKILL.md bundle with guided YAML frontmatter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    OutlinedTextField(
                        value = newSkillName,
                        onValueChange = { newSkillName = it },
                        label = { Text("Skill name (e.g. meeting-notes)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newSkillDescription,
                        onValueChange = { newSkillDescription = it },
                        label = { Text("Short description") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newSkillInstructions,
                        onValueChange = { newSkillInstructions = it },
                        label = { Text("Instructions (optional)") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onCreateSkill(newSkillName, newSkillDescription, newSkillInstructions)
                        showNewSkillDialog = false
                    },
                    enabled = newSkillName.isNotBlank() && newSkillDescription.isNotBlank(),
                ) {
                    Text("Create", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewSkillDialog = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showImportSkillSheet) {
        val importSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        ModalBottomSheet(
            onDismissRequest = { showImportSkillSheet = false },
            sheetState = importSheetState,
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
                    text = "Import Skill",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "Add a portable SKILL.md bundle from Markdown, a local file, or an HTTPS GitHub URL.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = importSkillSource == "markdown",
                        onClick = { importSkillSource = "markdown" },
                        label = { Text("Paste MD") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "file",
                        onClick = { importSkillSource = "file" },
                        label = { Text("Local File") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "github",
                        onClick = { importSkillSource = "github" },
                        label = { Text("GitHub URL") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }

                when (importSkillSource) {
                    "markdown" -> {
                        OutlinedTextField(
                            value = importSkillMarkdownDraft,
                            onValueChange = { importSkillMarkdownDraft = it },
                            label = { Text("SKILL.md Markdown") },
                            placeholder = { Text("---\nname: meeting-notes\ndescription: Structured agenda and action items\n---\n") },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                onImportSkillMarkdown(importSkillMarkdownDraft)
                                showImportSkillSheet = false
                            },
                            enabled = !skillImporting && importSkillMarkdownDraft.isNotBlank(),
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text(if (skillImporting) "Importing..." else "Import Markdown")
                        }
                    }
                    "file" -> {
                        Text(
                            text = "Choose a local SKILL.md file or a .zip bundle. Path traversal, symlinks, and oversized files (>2 MiB/file or >20 MiB archive) are rejected.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        Button(
                            onClick = {
                                skillFileImportLauncher.launch(
                                    arrayOf(
                                        "text/markdown",
                                        "text/plain",
                                        "application/zip",
                                        "application/octet-stream",
                                        "*/*",
                                    ),
                                )
                            },
                            enabled = !skillImporting,
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (skillImporting) "Importing..." else "Choose .md or .zip file")
                        }
                    }
                    "github" -> {
                        OutlinedTextField(
                            value = importSkillGitHubUrl,
                            onValueChange = { importSkillGitHubUrl = it },
                            label = { Text("HTTPS GitHub URL") },
                            placeholder = { Text("https://github.com/owner/repo/blob/main/skills/my-skill/SKILL.md") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Supports HTTPS github.com file/folder links and raw.githubusercontent.com URLs.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                        Button(
                            onClick = {
                                onImportSkillFromGitHub(importSkillGitHubUrl)
                                showImportSkillSheet = false
                            },
                            enabled = !skillImporting && importSkillGitHubUrl.isNotBlank(),
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text(if (skillImporting) "Importing..." else "Import from GitHub")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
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
                report = doctorReport,
                isRunning = doctorRunning,
                logLines = stderrTail.takeLast(12) + bootstrapLogs.takeLast(12),
                onRunDoctor = onRunSystemDoctor,
                onBuildRedactedBundle = onBuildRedactedBundle,
                onPruneBackups = onPruneBackups,
                onSignOut = {
                    showDoctorSheet = false
                    showSignOutConfirm = true
                },
            )
        }
    }

    val activeMemoryEntry = when (memoryEditorState) {
        is MemoryEditorState.Loading -> memoryEditorState.entry
        is MemoryEditorState.Ready -> memoryEditorState.entry
        is MemoryEditorState.Error -> memoryEditorState.entry
        MemoryEditorState.Closed -> null
    }
    if (activeMemoryEntry != null) {
        val isMemoryEditorDirty = memoryEditorState is MemoryEditorState.Ready &&
            editorText != memoryEditorState.originalContent
        val latestMemoryDirty by rememberUpdatedState(isMemoryEditorDirty)
        val requestCloseMemoryEditor: () -> Unit = {
            if (latestMemoryDirty) {
                showDiscardMemoryDialog = true
            } else {
                onCloseMemoryEditor()
            }
        }
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            confirmValueChange = { target ->
                if (target == SheetValue.Hidden && latestMemoryDirty) {
                    showDiscardMemoryDialog = true
                    false
                } else {
                    true
                }
            },
        )
        ModalBottomSheet(
            onDismissRequest = requestCloseMemoryEditor,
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
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = activeMemoryEntry.relativePath,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (!activeMemoryEntry.isCore) {
                        TextButton(
                            onClick = {
                                onDeleteMemoryFile(activeMemoryEntry.relativePath)
                                onCloseMemoryEditor()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", color = colors.signalCrimson)
                        }
                    }
                }
                when (memoryEditorState) {
                    is MemoryEditorState.Loading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .padding(horizontal = 16.dp, vertical = 24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = colors.signalSky,
                            )
                            Text(
                                text = "Loading ${activeMemoryEntry.relativePath}...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                    is MemoryEditorState.Error -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.signalCrimsonDim)
                                .border(1.dp, colors.signalCrimson.copy(alpha = 0.4f), AgyntShapes.compactRow)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Unable to load file",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.signalCrimson,
                            )
                            Text(
                                text = memoryEditorState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                            )
                            OutlinedButton(
                                onClick = onRetryMemoryEditor,
                                shape = AgyntShapes.pill,
                                border = BorderStroke(1.dp, colors.signalCrimson.copy(alpha = 0.5f)),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = colors.signalCrimson,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Retry", color = colors.signalCrimson)
                            }
                        }
                    }
                    is MemoryEditorState.Ready -> {
                        OutlinedTextField(
                            value = editorText,
                            onValueChange = { editorText = it },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 10,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    MemoryEditorState.Closed -> Unit
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = requestCloseMemoryEditor,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            onSaveMemoryFile(activeMemoryEntry.relativePath, editorText)
                            onCloseMemoryEditor()
                        },
                        enabled = memoryEditorState is MemoryEditorState.Ready,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text("Save")
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showDiscardMemoryDialog) {
        DiscardChangesDialog(
            onKeepEditing = { showDiscardMemoryDialog = false },
            onDiscard = {
                showDiscardMemoryDialog = false
                onCloseMemoryEditor()
            },
        )
    }

    if (zipImportPreviewState !is ZipImportPreviewState.Closed) {
        ZipImportPreviewSheet(
            state = zipImportPreviewState,
            importing = memoryZipImporting,
            onDismiss = onDismissMemoryZipPreview,
            onConfirmImport = onConfirmMemoryZipImport,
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
                        "• Off by default and revocable here or in Android Settings anytime",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAccessibilityExplainer = false
                        onToggleToolGroup(PhoneToolGroup.ACCESSIBILITY, true)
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

    if (showNewNoteDialog) {
        val isNewNoteDirty = newNoteTitle.isNotBlank() || newNoteBody.isNotBlank()
        val requestDismissNewNote: () -> Unit = {
            if (isNewNoteDirty) {
                showDiscardNewNoteDialog = true
            } else {
                showNewNoteDialog = false
            }
        }
        AlertDialog(
            onDismissRequest = requestDismissNewNote,
            containerColor = colors.stratumRaised,
            title = { Text("New Note", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newNoteTitle,
                        onValueChange = { newNoteTitle = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newNoteBody,
                        onValueChange = { newNoteBody = it },
                        label = { Text("Content") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onCreateNote(newNoteTitle, newNoteBody)
                        newNoteTitle = ""
                        newNoteBody = ""
                        showNewNoteDialog = false
                    },
                    enabled = newNoteTitle.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Create", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = requestDismissNewNote,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showDiscardNewNoteDialog) {
        DiscardChangesDialog(
            onKeepEditing = { showDiscardNewNoteDialog = false },
            onDiscard = {
                showDiscardNewNoteDialog = false
                showNewNoteDialog = false
                newNoteTitle = ""
                newNoteBody = ""
            },
        )
    }

    if (showRoutineEditorSheet) {
        RoutineEditorSheet(
            editingRoutine = editingRoutine,
            runCount = editingRoutine?.let { routineRunCounts[it.routineId] ?: 0 } ?: 0,
            pinnedProjects = pinnedProjects,
            onDismiss = { showRoutineEditorSheet = false },
            onOpenHistory = { rt ->
                showRoutineEditorSheet = false
                onLoadRoutineRuns(rt.routineId)
                historyRoutine = rt
            },
            onSave = { draft ->
                requestNotificationsIfNeeded()
                onSaveRoutine(draft)
                showRoutineEditorSheet = false
            },
        )
    }

    historyRoutine?.let { rt ->
        RoutineHistorySheet(
            routine = rt,
            runs = activeRoutineRuns.filter { it.routineId == rt.routineId },
            onDismiss = {
                historyRoutine = null
                onClearRoutineRunsHistory()
            },
            onOpenConversation = { convId ->
                historyRoutine = null
                onClearRoutineRunsHistory()
                onOpenConversation(convId)
            },
        )
    }

    if (showCreatePersonaDialog) {
        PersonaEditorDialog(
            editingPersona = null,
            initialInstructions = "",
            globalEnabledGroups = enabledToolGroups,
            onDismiss = { showCreatePersonaDialog = false },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions ->
                showCreatePersonaDialog = false
                onSavePersona(
                    null,
                    displayName,
                    slugInput,
                    description,
                    iconKey,
                    modelId,
                    thoughtLevel,
                    toolGroups,
                    instructions,
                    false,
                )
            },
        )
    }

    editingPersona?.let { target ->
        PersonaEditorDialog(
            editingPersona = target,
            initialInstructions = editingPersonaInstructions,
            globalEnabledGroups = enabledToolGroups,
            onDismiss = { editingPersona = null },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions ->
                editingPersona = null
                onSavePersona(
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
                )
            },
        )
    }

    pendingDeletePersona?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletePersona = null },
            containerColor = colors.stratumRaised,
            title = { Text("Delete ${target.displayName}?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Removes @${target.slug} and its persona prompt file. Existing conversations stay in history and fall back to Agynt.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletePersona = null
                        onDeletePersona(target.personaId)
                    },
                ) {
                    Text("Delete", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePersona = null }) {
                    Text("Cancel", color = colors.inkSecondary)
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
                        onUpdateAgy()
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
                onSignOut()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ZipImportPreviewSheet(
    state: ZipImportPreviewState,
    importing: Boolean,
    onDismiss: () -> Unit,
    onConfirmImport: () -> Unit,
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
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Import Memory Archive",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )
            when (state) {
                is ZipImportPreviewState.Inspecting -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                        Text(
                            text = "Inspecting archive contents...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                }
                is ZipImportPreviewState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalCrimsonDim)
                            .border(1.dp, colors.signalCrimson.copy(alpha = 0.4f), AgyntShapes.compactRow)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Archive could not be inspected",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.signalCrimson,
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Close")
                    }
                }
                is ZipImportPreviewState.Ready -> {
                    val preview = state.preview
                    Text(
                        text = "${preview.entries.size} file(s) · ${formatBytes(preview.totalBytes)}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                    )
                    if (preview.entries.isEmpty()) {
                        Text(
                            text = "This archive contains no importable files.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                        )
                    } else {
                        if (preview.toOverwrite.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .border(1.dp, colors.signalAmber.copy(alpha = 0.35f), AgyntShapes.compactRow)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Will overwrite (${preview.toOverwrite.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.signalAmber,
                                )
                                preview.toOverwrite.forEach { entry ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = entry.relativePath,
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = if (entry.isCore) "Core · ${formatBytes(entry.sizeBytes)}" else formatBytes(entry.sizeBytes),
                                            style = AgyntTextStyles.monoMicro,
                                            color = if (entry.isCore) colors.signalAmber else colors.inkSecondary,
                                        )
                                    }
                                }
                            }
                        }
                        if (preview.toAdd.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Files to add (${preview.toAdd.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.signalEmerald,
                                )
                                preview.toAdd.forEach { entry ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = entry.relativePath,
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = formatBytes(entry.sizeBytes),
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = onConfirmImport,
                            enabled = preview.entries.isNotEmpty() && !importing,
                            shape = AgyntShapes.pill,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                            modifier = Modifier
                                .weight(1.4f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(if (importing) "Importing..." else "Import")
                        }
                    }
                }
                ZipImportPreviewState.Closed -> Unit
            }
            Spacer(Modifier.height(12.dp))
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
    Row(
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
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(AgyntShapes.pill)
                    .background(if (isSelected) colors.signalSkyDim else colors.stratumBase)
                    .border(
                        width = if (isSelected) 1.dp else 0.dp,
                        color = if (isSelected) colors.signalSky.copy(alpha = 0.35f) else colors.hairline.copy(alpha = 0f),
                        shape = AgyntShapes.pill,
                    )
                    .semantics { selected = isSelected }
                    .clickable(role = Role.Tab) { onSelectSection(section) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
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

private val inboxTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val inboxDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

private fun formatInboxTimestamp(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val zone = ZoneId.systemDefault()
        val zoned = Instant.parse(iso).atZone(zone)
        val today = LocalDate.now(zone)
        when (zoned.toLocalDate()) {
            today -> zoned.format(inboxTimeFormatter)
            today.minusDays(1) -> "Yesterday"
            else -> zoned.format(inboxDateFormatter)
        }
    }.getOrDefault("")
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
            modifier = Modifier.fillMaxWidth().height(6.dp),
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

private fun formatMb(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))

private fun formatBytes(bytes: Long): String =
    if (bytes < 1024) "$bytes B" else "%.1f KB".format(bytes / 1024.0)
