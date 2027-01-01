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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarData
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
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
import androidx.lifecycle.repeatOnLifecycle
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.MemoryConsolidationState
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.SkillBundleFile
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.NtfyHookSnippetGenerator
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.RoutineTriggerDispatcher
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.runtime.StorageMetrics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel

enum class MindSection(val label: String) {
    MEMORY("Memory"),
    INBOX("Inbox"),
    TOOLS("Tools"),
    SETTINGS("Settings"),
}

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

data class WebSearchTestResult(
    val success: Boolean,
    val message: String,
)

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
    consolidationState: MemoryConsolidationState = MemoryConsolidationState.Idle,
    memoryZipExporting: Boolean = false,
    memoryZipImporting: Boolean = false,
    pendingUndoAction: PendingUndoAction? = null,
    skills: List<SkillEntry>,
    skillImporting: Boolean,
    personas: List<PersonaRecord> = emptyList(),
    activePersonaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
    promptSnippets: List<PromptSnippetRecord> = emptyList(),
    statusMessage: String?,
    noticeSeverity: NoticeSeverity? = null,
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
    ambientScreenCaptureEnabled: Boolean = true,
    ambientExcludedPackages: Set<String> = emptySet(),
    uiRecipes: List<UiRecipe> = emptyList(),
    isRecordingUiRecipe: Boolean = false,
    recordedUiRecipeStepCount: Int = 0,
    editingUiRecipe: UiRecipe? = null,
    webSearchProvider: WebSearchProvider = WebSearchProvider.DEFAULT_KEYLESS,
    webSearchSearxngUrl: String = "",
    webSearchSavedKeyProviders: Set<WebSearchProvider> = emptySet(),
    webSearchTestInProgress: Boolean = false,
    webSearchTestResult: WebSearchTestResult? = null,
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
    conversations: List<ConversationRecord> = emptyList(),
    inboxItems: List<InboxItemRecord>,
    stagedActionsByInboxItem: Map<String, List<StagedActionRecord>> = emptyMap(),
    executingStagedActionIds: Set<String> = emptySet(),
    unreadInboxCount: Int,
    quotaSnapshot: AgyQuotaSnapshot?,
    quotaRefreshing: Boolean,
    quotaAutoSyncEnabled: Boolean = true,
    nextQuotaResetWakeupMs: Long? = null,
    queuedPrompts: List<QueuedPromptRecord> = emptyList(),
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
    onStartMemoryConsolidation: () -> Unit = {},
    onDismissMemoryConsolidation: () -> Unit = {},
    onApplyMemoryConsolidation: (Set<String>, Set<String>, Set<String>) -> Unit = { _, _, _ -> },
    onUndoPendingDeletion: (String) -> Unit = {},
    onClearPendingUndo: (String) -> Unit = {},
    onReadPersonaInstructions: suspend (String) -> String = { "" },
    onSavePersona: (String?, String, String, String, String, String?, String?, Set<PhoneToolGroup>, String, Boolean, Set<String>) -> Unit = { _, _, _, _, _, _, _, _, _, _, _ -> },
    onDuplicatePersona: (String) -> Unit = {},
    onDeletePersona: (String) -> Unit = {},
    onStartChatWithPersona: (String) -> Unit = {},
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
    onReadSkill: suspend (String) -> String,
    onReadSkillBundleFile: suspend (String, String) -> SkillBundleFileContent = { _, relPath ->
        SkillBundleFileContent.Text(
            relativePath = relPath,
            sizeBytes = 0L,
            content = "Preview unavailable.",
        )
    },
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
    onToggleAmbientScreenCapture: (Boolean) -> Unit = {},
    onAddAmbientExcludedPackage: (String) -> Boolean = { false },
    onRemoveAmbientExcludedPackage: (String) -> Unit = {},
    onStartUiRecipeRecording: () -> Unit = {},
    onStopUiRecipeRecording: () -> Unit = {},
    onEditUiRecipe: (UiRecipe) -> Unit = {},
    onDismissUiRecipeEditor: () -> Unit = {},
    onSaveUiRecipe: (UiRecipe) -> Unit = {},
    onDeleteUiRecipe: (String) -> Unit = {},
    onSaveWebSearchConfig: (WebSearchProvider, String?, String, Boolean) -> Unit = { _, _, _, _ -> },
    onTestWebSearchConnection: (WebSearchProvider, String?, String) -> Unit = { _, _, _ -> },
    onClearWebSearchTestResult: () -> Unit = {},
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
    onStopRoutine: (String) -> Unit = {},
    onOpenConversation: (String) -> Unit,
    onOpenInboxItem: (InboxItemRecord) -> Unit,
    onPlayBriefings: () -> Unit = {},
    onPlayBriefingItem: (InboxItemRecord) -> Unit = {},
    onMarkInboxRead: (String) -> Unit,
    onApproveStagedAction: (String) -> Unit = {},
    onAlwaysAllowStagedAction: (String) -> Unit = {},
    onDismissStagedAction: (String) -> Unit = {},
    onMarkAllInboxRead: () -> Unit,
    onDeleteInboxItem: (String) -> Unit,
    onSaveNtfyConfig: (Boolean, String, String, String?) -> Unit,
    onSendTestNtfyAlert: () -> Unit,
    onRefreshPushDistributor: () -> Unit,
    onAutoConfigureNtfy: () -> Unit,
    onDisconnectUnifiedPush: () -> Unit,
    onRefreshQuota: () -> Unit,
    onToggleQuotaAutoSync: (Boolean) -> Unit = {},
    onRunQueuedPromptNow: (String) -> Unit = {},
    onCancelQueuedPrompt: (String) -> Unit = {},
    onSleepRuntimeNow: () -> Unit,
    onUpdateAgy: () -> Unit,
    onPruneBackups: () -> Unit,
    onRunSystemDoctor: () -> Unit,
    onBuildRedactedBundle: () -> String,
    onCompactConversations: () -> Unit,
    onSignOut: () -> Unit,
    onClearStatusMessage: () -> Unit,
    clockMs: () -> Long = { System.currentTimeMillis() },
    tickerDelay: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationsGranted by remember { mutableStateOf(AgyntNotifications.hasNotificationPermission(context)) }
    var notificationsPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var exactAlarmsGranted by remember { mutableStateOf(ReminderScheduler.canScheduleExactAlarms(context)) }
    val accessibilityConnected by AgyntAccessibilityService.isConnected.collectAsState()
    var accessibilityEnabledInSettings by remember {
        mutableStateOf(AgyntAccessibilityService.isEnabledInSettings(context))
    }
    var calendarLevel by remember { mutableStateOf(checkCalendarPermissionLevel(context)) }
    var calendarDeniedNotice by rememberSaveable { mutableStateOf(false) }
    var showAccessibilityExplainer by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowNotif = AgyntNotifications.hasNotificationPermission(context)
                notificationsGranted = nowNotif
                if (nowNotif) notificationsPermanentlyDenied = false
                exactAlarmsGranted = ReminderScheduler.canScheduleExactAlarms(context)
                accessibilityEnabledInSettings = AgyntAccessibilityService.isEnabledInSettings(context)
                calendarLevel = checkCalendarPermissionLevel(context)
                onRefreshPushDistributor()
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
    val scope = rememberCoroutineScope()
    var openSkillJob by remember { mutableStateOf<Job?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var skillSearchQuery by rememberSaveable { mutableStateOf("") }
    var editorText by rememberSaveable { mutableStateOf("") }
    var pendingMindSaveName by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingMindSave = pendingMindSaveName?.let { name -> PendingMindSave.entries.firstOrNull { it.name == name } }
    var sheetInlineError by rememberSaveable { mutableStateOf<String?>(null) }
    var showDiscardMemoryDialog by rememberSaveable { mutableStateOf(false) }
    var showDiscardNewNoteDialog by rememberSaveable { mutableStateOf(false) }
    var showSignOutConfirm by rememberSaveable { mutableStateOf(false) }
    var showCreateSnippetDialog by rememberSaveable { mutableStateOf(false) }
    var editingSnippetId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingSnippet = editingSnippetId?.let { id -> promptSnippets.firstOrNull { it.snippetId == id } }
    val openMemoryEntry: (MemoryFileEntry) -> Unit = { entry ->
        showDiscardMemoryDialog = false
        sheetInlineError = null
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
                sheetInlineError = null
            }
        }
    }
    var editingSkillSlug by rememberSaveable { mutableStateOf<String?>(null) }
    val editingSkill = editingSkillSlug?.let { slug -> skills.firstOrNull { it.slug == slug } }
    var skillEditorText by rememberSaveable { mutableStateOf("") }
    var showNewSkillDialog by rememberSaveable { mutableStateOf(false) }
    var newSkillName by rememberSaveable { mutableStateOf("") }
    var newSkillDescription by rememberSaveable { mutableStateOf("") }
    var newSkillInstructions by rememberSaveable { mutableStateOf("") }
    var showImportSkillSheet by rememberSaveable { mutableStateOf(false) }
    var importSkillSource by rememberSaveable { mutableStateOf("markdown") } // markdown | file | github
    var importSkillMarkdownDraft by rememberSaveable { mutableStateOf("") }
    var importSkillGitHubUrl by rememberSaveable { mutableStateOf("") }
    var showNewNoteDialog by rememberSaveable { mutableStateOf(false) }
    var newNoteTitle by rememberSaveable { mutableStateOf("") }
    var newNoteBody by rememberSaveable { mutableStateOf("") }
    var showRoutineEditorSheet by rememberSaveable { mutableStateOf(false) }
    var editingRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingRoutine = editingRoutineId?.let { id -> routines.firstOrNull { it.routineId == id } }
    var historyRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val historyRoutine = historyRoutineId?.let { id -> routines.firstOrNull { it.routineId == id } }
    var ntfyExpanded by rememberSaveable { mutableStateOf(ntfyEnabled || !upEndpoint.isNullOrBlank()) }
    var ntfyServerDraft by rememberSaveable(ntfyServerUrl) { mutableStateOf(ntfyServerUrl) }
    var ntfyTopicDraft by rememberSaveable(ntfyTopic) { mutableStateOf(ntfyTopic) }
    val ntfyTokenState = remember { TextFieldState() }
    var ntfyTokenRevealed by rememberSaveable { mutableStateOf(false) }
    var showForgetNtfyTokenConfirm by rememberSaveable { mutableStateOf(false) }

    var showUpdateConfirm by rememberSaveable { mutableStateOf(false) }
    var showPruneConfirm by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showDoctorSheet by rememberSaveable { mutableStateOf(false) }
    var showCreatePersonaDialog by rememberSaveable { mutableStateOf(false) }
    var editingPersonaId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingPersona = editingPersonaId?.let { id -> personas.firstOrNull { it.personaId == id } }
    var editingPersonaInstructions by rememberSaveable { mutableStateOf("") }
    var openPersonaJob by remember { mutableStateOf<Job?>(null) }
    var pendingDeletePersonaId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeletePersona = pendingDeletePersonaId?.let { id -> personas.firstOrNull { it.personaId == id } }
    var pendingDeleteMemoryPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteSkillSlug by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteRoutine = pendingDeleteRoutineId?.let { id -> routines.firstOrNull { it.routineId == id } }
    var pendingDeleteInboxItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteInboxItem = pendingDeleteInboxItemId?.let { id -> inboxItems.firstOrNull { it.itemId == id } }

    val snackbarHostState = remember { SnackbarHostState() }
    val undoActionLabel = stringResource(R.string.action_undo)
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
            onUndoPendingDeletion(action.id)
        } else {
            onClearPendingUndo(action.id)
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
                when (pendingKind) {
                    PendingMindSave.MEMORY_EDIT -> onCloseMemoryEditor()
                    PendingMindSave.NEW_NOTE -> {
                        newNoteTitle = ""
                        newNoteBody = ""
                        showNewNoteDialog = false
                    }
                    PendingMindSave.SKILL_EDIT -> editingSkillSlug = null
                    PendingMindSave.NEW_SKILL -> showNewSkillDialog = false
                    PendingMindSave.SKILL_IMPORT -> showImportSkillSheet = false
                    PendingMindSave.ROUTINE -> showRoutineEditorSheet = false
                    PendingMindSave.PERSONA_CREATE -> showCreatePersonaDialog = false
                    PendingMindSave.PERSONA_EDIT -> editingPersonaId = null
                }
            } else {
                pendingMindSaveName = null
                sheetInlineError = message
                onClearStatusMessage()
                return@LaunchedEffect
            }
        }
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            message = message,
            actionLabel = "OK",
            duration = SnackbarDuration.Short,
        )
        onClearStatusMessage()
    }

    val skillFileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            sheetInlineError = null
            pendingMindSaveName = PendingMindSave.SKILL_IMPORT.name
            onImportSkillFile(uri)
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
        val canRead = grants[Manifest.permission.READ_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val canWrite = grants[Manifest.permission.WRITE_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val level = resolveCalendarPermissionLevel(canRead, canWrite)
        calendarLevel = level
        calendarDeniedNotice = level == CalendarPermissionLevel.NONE
        onToggleToolGroup(PhoneToolGroup.CALENDAR, level != CalendarPermissionLevel.NONE)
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
                        modifier = Modifier.semantics { heading() },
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
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        val isConsolidating = consolidationState is MemoryConsolidationState.Loading
                                        TextButton(
                                            onClick = onStartMemoryConsolidation,
                                            enabled = !isConsolidating,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            if (isConsolidating) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                Icon(
                                                    Icons.Rounded.AutoAwesome,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            Text("Consolidate", maxLines = 1)
                                        }
                                        TextButton(
                                            onClick = {
                                                newNoteTitle = ""
                                                newNoteBody = ""
                                                sheetInlineError = null
                                                showNewNoteDialog = true
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("New Note", maxLines = 1)
                                        }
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
                                                AgyntActionRow(
                                                    onClick = {
                                                        val entry = memoryFiles.firstOrNull { it.relativePath == hit.relativePath }
                                                        if (entry != null) {
                                                            openMemoryEntry(entry)
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(AgyntShapes.compactRow)
                                                        .background(colors.stratumRaised),
                                                    contentPadding = PaddingValues(12.dp),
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
                                            AgyntActionRow(
                                                onClick = {
                                                    openMemoryEntry(entry)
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
                                                modifier = Modifier.semantics { heading() },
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
                                                sheetInlineError = null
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
                                                sheetInlineError = null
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
                                            AgyntSplitToggleRow(
                                                checked = skill.enabled,
                                                onCheckedChange = { onToggleSkillEnabled(skill.slug, it) },
                                                switchContentDescription = "Enable skill /${skill.slug}",
                                                onRowClick = {
                                                    openSkillJob?.cancel()
                                                    openSkillJob = scope.launch {
                                                        skillEditorText = onReadSkill(skill.slug)
                                                        sheetInlineError = null
                                                        editingSkillSlug = skill.slug
                                                    }
                                                },
                                                onClickLabel = "Edit skill /${skill.slug}",
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(AgyntShapes.compactRow)
                                                    .background(colors.stratumRaised),
                                                minHeight = 56.dp,
                                                bodyPadding = PaddingValues(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 10.dp),
                                                trailingPadding = PaddingValues(end = 12.dp),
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
                                                        if (skill.totalFileCount > 1) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .clip(AgyntShapes.pill)
                                                                    .background(colors.signalSkyDim)
                                                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                                            ) {
                                                                Text(
                                                                    text = "${skill.totalFileCount} files",
                                                                    style = AgyntTextStyles.monoMicro,
                                                                    color = colors.signalSky,
                                                                    maxLines = 1,
                                                                )
                                                            }
                                                        }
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
                                            modifier = Modifier.semantics { heading() },
                                        )
                                        Text(
                                            text = "Specialized agent profiles synced to agy --agent",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.inkSecondary,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            sheetInlineError = null
                                            showCreatePersonaDialog = true
                                        },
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
                                        AgyntActionRow(
                                            onClick = {
                                                openPersonaJob?.cancel()
                                                openPersonaJob = scope.launch {
                                                    editingPersonaInstructions = onReadPersonaInstructions(persona.slug)
                                                    sheetInlineError = null
                                                    editingPersonaId = persona.personaId
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(AgyntShapes.compactRow)
                                                .background(colors.stratumRaised)
                                                .border(
                                                    width = if (isActive) 1.dp else 0.dp,
                                                    color = if (isActive) colors.signalSky.copy(alpha = 0.6f) else colors.hairline.copy(alpha = 0f),
                                                    shape = AgyntShapes.compactRow,
                                                ),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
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
                                                    text = formatPersonaSummary(persona, enabledToolGroups, modelCatalog),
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
                                                                sheetInlineError = null
                                                                editingPersonaId = persona.personaId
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
                                                                pendingDeletePersonaId = persona.personaId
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

                        // Quick Phrases & Instruction Cards
                        item(key = "prompt_snippets_card") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.cardExpressive)
                                    .background(colors.stratumBase)
                                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PersonaSnippetsSection(
                                    snippets = promptSnippets,
                                    personaSlug = null,
                                    onAddClick = {
                                        editingSnippetId = null
                                        showCreateSnippetDialog = true
                                    },
                                    onEditSnippet = { snippet ->
                                        showCreateSnippetDialog = false
                                        editingSnippetId = snippet.snippetId
                                    },
                                    onToggleEnabled = onTogglePromptSnippetEnabled,
                                    onDeleteSnippet = onDeletePromptSnippet,
                                )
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
                                                modifier = Modifier.semantics { heading() },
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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            TextButton(
                                                onClick = onPlayBriefings,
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
                                                onClick = onMarkAllInboxRead,
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text("Mark all read", color = colors.signalSky)
                                            }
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
                                        AgyntActionRow(
                                            onClick = { onOpenInboxItem(item) },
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
                                                        onClick = { onPlayBriefingItem(item) },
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
                                                            onClick = { onMarkInboxRead(item.itemId) },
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
                                            val itemStagedActions = stagedActionsByInboxItem[item.itemId].orEmpty()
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
                                                            isExecuting = action.actionId in executingStagedActionIds ||
                                                                action.status == StagedActionRecord.STATUS_EXECUTING,
                                                            isInsideReadCard = item.isRead,
                                                            onApprove = { onApproveStagedAction(action.actionId) },
                                                            onAlwaysAllow = { onAlwaysAllowStagedAction(action.actionId) },
                                                            onDismiss = { onDismissStagedAction(action.actionId) },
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
                                            sheetInlineError = null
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
                                            AgyntToggleRow(
                                                checked = rt.enabled,
                                                onCheckedChange = { onToggleRoutineEnabled(rt.routineId, it) },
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
                                                        onClick = { onStopRoutine(rt.routineId) },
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
                                                        onClick = { onRunRoutineNow(rt.routineId) },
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
                                                        sheetInlineError = null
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

                        // Remote Push Alerts (ntfy.sh / UnifiedPush) — collapsed when disabled, immediate switch persistence
                        item(key = "ntfy_card") {
                            val activeUpEndpoint = upEndpoint?.takeIf { it.isNotBlank() }
                            val distributorLabel = detectedPushDistributor?.label ?: "ntfy"
                            val ntfyToken = ntfyTokenState.text.toString()
                            val hookSnippet = if (activeUpEndpoint != null) {
                                NtfyHookSnippetGenerator.generateUnifiedPushCurlSnippet(activeUpEndpoint)
                            } else {
                                NtfyHookSnippetGenerator.generateCurlSnippet(
                                    serverUrl = ntfyServerDraft,
                                    topic = ntfyTopicDraft,
                                    hasAuthToken = hasNtfyToken || ntfyToken.isNotBlank(),
                                )
                            }
                            val ntfyStatusDisplay = resolveNtfyStatusDisplay(
                                activeUpEndpoint = activeUpEndpoint,
                                distributorLabel = distributorLabel,
                                upRegistrationError = upRegistrationError,
                                ntfyConnected = ntfyConnected,
                                ntfyEnabled = ntfyEnabled,
                                ntfyTopic = ntfyTopic,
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
                                                    text = "Remote Push Alerts (ntfy.sh)",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = colors.inkPrimary,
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
                                            onClick = onDisconnectUnifiedPush,
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text("Disconnect", color = colors.signalCrimson)
                                        }
                                    } else {
                                        AgyntSplitToggleRow(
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
                                                        ntfyToken.takeIf { it.isNotBlank() },
                                                    )
                                                    ntfyTokenState.clearText()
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
                                            switchContentDescription = "Enable remote push alerts",
                                            onRowClick = { ntfyExpanded = !ntfyExpanded },
                                            stateDescription = agyntExpandedStateDescription(ntfyExpanded),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Remote Push Alerts (ntfy.sh)",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = colors.inkPrimary,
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
                                            OutlinedSecureTextField(
                                                state = ntfyTokenState,
                                                label = { Text(if (hasNtfyToken) "Bearer token (saved securely — blank keeps)" else "Bearer token (optional)") },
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
                                            if (hasNtfyToken) {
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
                                                        if (enableOnSave) requestNotificationsIfNeeded()
                                                        onSaveNtfyConfig(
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
                                            modifier = Modifier.semantics { heading() },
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
                                                group == PhoneToolGroup.ACCESSIBILITY && wantEnable -> {
                                                    showAccessibilityExplainer = true
                                                }
                                                else -> {
                                                    if (group == PhoneToolGroup.CALENDAR) calendarDeniedNotice = false
                                                    onToggleToolGroup(group, wantEnable)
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
                                val sortedExcludedPackages = remember(ambientExcludedPackages) {
                                    ambientExcludedPackages.sorted()
                                }

                                AgyntToggleRow(
                                    checked = ambientScreenCaptureEnabled,
                                    onCheckedChange = onToggleAmbientScreenCapture,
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
                                        text = "System UI, launchers, password managers, and banking apps are always excluded.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkMuted,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OutlinedTextField(
                                            value = excludedPkgInput,
                                            onValueChange = {
                                                excludedPkgInput = it
                                                excludedPkgError = null
                                            },
                                            placeholder = { Text("com.example.app") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = {
                                                val ok = onAddAmbientExcludedPackage(excludedPkgInput)
                                                if (ok) {
                                                    excludedPkgInput = ""
                                                    excludedPkgError = null
                                                } else {
                                                    excludedPkgError = "Enter a valid Android package name (e.g. com.example.app)."
                                                }
                                            },
                                            enabled = excludedPkgInput.isNotBlank(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text("Add", color = colors.signalSky)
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
                                                onClick = { onRemoveAmbientExcludedPackage(pkg) },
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

                                if (permissionRules.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "Saved Allow Rules",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.inkSecondary,
                                        )
                                        permissionRules.forEach { rule ->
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

                        // UI Recipes (teach-by-demonstration recorder & batch replay)
                        item(key = "ui_recipes") {
                            UiRecipesCard(
                                recipes = uiRecipes,
                                accessibilityReady = PhoneToolGroup.ACCESSIBILITY in enabledToolGroups &&
                                    accessibilityConnected,
                                isRecording = isRecordingUiRecipe,
                                recordedStepCount = recordedUiRecipeStepCount,
                                onStartRecording = onStartUiRecipeRecording,
                                onStopRecording = onStopUiRecipeRecording,
                                onEditRecipe = onEditUiRecipe,
                                onDeleteRecipe = onDeleteUiRecipe,
                            )
                        }

                        // Web Search configuration (keyless default + optional API providers)
                        item(key = "web_search_config") {
                            WebSearchConfigCard(
                                activeProvider = webSearchProvider,
                                savedSearxngUrl = webSearchSearxngUrl,
                                savedKeyProviders = webSearchSavedKeyProviders,
                                testInProgress = webSearchTestInProgress,
                                testResult = webSearchTestResult,
                                onSave = onSaveWebSearchConfig,
                                onTestSearch = onTestWebSearchConnection,
                                onClearTestResult = onClearWebSearchTestResult,
                            )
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
                                statusMessage = statusMessage,
                                onConsumeStatusMessage = onClearStatusMessage,
                            )
                        }
                    }

                    MindSection.SETTINGS -> {
                        // Account Quota
                        item(key = "quota_card") {
                            var quotaNowMs by remember { mutableLongStateOf(clockMs()) }
                            val currentClockMs by rememberUpdatedState(clockMs)
                            val currentTickerDelay by rememberUpdatedState(tickerDelay)
                            val currentQuotaSnapshot by rememberUpdatedState(quotaSnapshot)
                            val currentNextWakeupMs by rememberUpdatedState(nextQuotaResetWakeupMs)
                            val currentQueuedPrompts by rememberUpdatedState(queuedPrompts)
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
                                        val age = AgyQuotaParser.formatRelativeAge(quotaSnapshot?.fetchedAtIso, quotaNowMs)
                                        val quotaSyncLabel = if (quotaRefreshing) "Checking usage..." else age?.let { "Synced $it" } ?: "Tap refresh to check usage"
                                        val debouncedQuotaSync = rememberDebouncedStatusAnnouncement(
                                            rawStatus = if (quotaRefreshing || age != null) quotaSyncLabel else "",
                                        )
                                        Text(
                                            text = quotaSyncLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.inkMuted,
                                            modifier = if (quotaRefreshing || age != null) {
                                                Modifier.statusLiveRegion(announcement = debouncedQuotaSync)
                                            } else {
                                                Modifier
                                            },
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
                                    quotaSnapshot.geminiFiveHour?.let { QuotaRow("Gemini · 5h", it, quotaNowMs) }
                                    quotaSnapshot.geminiWeekly?.let { QuotaRow("Gemini · Weekly", it, quotaNowMs) }
                                    quotaSnapshot.thirdPartyFiveHour?.let { QuotaRow("Claude & GPT · 5h", it, quotaNowMs) }
                                    quotaSnapshot.thirdPartyWeekly?.let { QuotaRow("Claude & GPT · Weekly", it, quotaNowMs) }
                                }
                                HorizontalDivider(color = colors.hairline)
                                AgyntToggleRow(
                                    checked = quotaAutoSyncEnabled,
                                    onCheckedChange = onToggleQuotaAutoSync,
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
                                        val wakeupText = nextQuotaResetWakeupMs?.takeIf { it > quotaNowMs }?.let { ms ->
                                            val iso = Instant.ofEpochMilli(ms).toString()
                                            val countdown = AgyQuotaParser.formatShortCountdown(iso, quotaNowMs)
                                            val clock = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(inboxTimeFormatter)
                                            if (countdown != null) "Next wakeup in $countdown ($clock)" else "Next wakeup at $clock"
                                        }
                                        val autoSyncStatusText = when {
                                            !quotaAutoSyncEnabled -> "Paused — refresh manually"
                                            wakeupText != null -> "Active · $wakeupText"
                                            else -> "Active · Auto-syncs after turns (5m throttle)"
                                        }
                                        val debouncedAutoSyncStatus = rememberDebouncedStatusAnnouncement(
                                            rawStatus = autoSyncStatusText,
                                        )
                                        Text(
                                            text = autoSyncStatusText,
                                            style = AgyntTextStyles.monoMicro,
                                            color = if (quotaAutoSyncEnabled) colors.signalEmerald else colors.inkMuted,
                                            modifier = Modifier.statusLiveRegion(announcement = debouncedAutoSyncStatus),
                                        )
                                    }
                                }
                                val deferredRoutines = remember(routines) {
                                    routines.filter { it.deferredUntilIso != null || it.lastStatus == "deferred_quota" }
                                }
                                if (queuedPrompts.isNotEmpty() || deferredRoutines.isNotEmpty()) {
                                    HorizontalDivider(color = colors.hairline)
                                    val quotaQueueSummary = "Queued for quota reset (${queuedPrompts.size + deferredRoutines.size})"
                                    val debouncedQuotaQueueSummary = rememberDebouncedStatusAnnouncement(
                                        rawStatus = quotaQueueSummary,
                                    )
                                    Text(
                                        text = quotaQueueSummary,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.inkSecondary,
                                        modifier = Modifier.statusLiveRegion(announcement = debouncedQuotaQueueSummary),
                                    )
                                    queuedPrompts.forEach { qp ->
                                        AccountQuotaQueuedPromptCard(
                                            prompt = qp,
                                            nowMs = quotaNowMs,
                                            onRunNow = onRunQueuedPromptNow,
                                            onCancel = onCancelQueuedPrompt,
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
                                    modifier = Modifier.semantics { heading() },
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

                                AgyntToggleRow(
                                    checked = keepaliveEnabled,
                                    onCheckedChange = onToggleKeepalive,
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
                                                    onClick = {
                                                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                    },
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
                                        onClick = { showPruneConfirm = true },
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

    editingSkill?.let { skill ->
        val skillSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        val isSavingSkill = pendingMindSave == PendingMindSave.SKILL_EDIT
        ModalBottomSheet(
            onDismissRequest = {
                if (!isSavingSkill) {
                    editingSkillSlug = null
                    sheetInlineError = null
                }
            },
            sheetState = skillSheetState,
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            SkillEditorSheetContent(
                skill = skill,
                skillEditorText = skillEditorText,
                onSkillEditorTextChange = {
                    skillEditorText = it
                    sheetInlineError = null
                },
                sheetInlineError = sheetInlineError,
                isSavingSkill = isSavingSkill,
                onDeleteClick = { pendingDeleteSkillSlug = skill.slug },
                onSaveClick = {
                    sheetInlineError = null
                    pendingMindSaveName = PendingMindSave.SKILL_EDIT.name
                    onSaveSkill(skill.slug, skillEditorText)
                },
                onReadBundleFile = { relPath -> onReadSkillBundleFile(skill.slug, relPath) },
            )
        }
    }

    if (showNewSkillDialog) {
        val isSavingNewSkill = pendingMindSave == PendingMindSave.NEW_SKILL
        AlertDialog(
            onDismissRequest = {
                if (!isSavingNewSkill) {
                    showNewSkillDialog = false
                    sheetInlineError = null
                }
            },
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
                        onValueChange = {
                            newSkillName = it
                            sheetInlineError = null
                        },
                        label = { Text("Skill name (e.g. meeting-notes)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newSkillDescription,
                        onValueChange = {
                            newSkillDescription = it
                            sheetInlineError = null
                        },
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
                    sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sheetInlineError = null
                        pendingMindSaveName = PendingMindSave.NEW_SKILL.name
                        onCreateSkill(newSkillName, newSkillDescription, newSkillInstructions)
                    },
                    enabled = !isSavingNewSkill && newSkillName.isNotBlank() && newSkillDescription.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (isSavingNewSkill) R.string.action_creating else R.string.action_create), color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNewSkillDialog = false
                        sheetInlineError = null
                    },
                    enabled = !isSavingNewSkill,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showImportSkillSheet) {
        val importSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        val isImportingSkill = skillImporting || pendingMindSave == PendingMindSave.SKILL_IMPORT
        ModalBottomSheet(
            onDismissRequest = {
                if (!isImportingSkill) {
                    showImportSkillSheet = false
                    sheetInlineError = null
                }
            },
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
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Add a portable SKILL.md bundle from Markdown, a local file, or an HTTPS GitHub URL.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = importSkillSource == "markdown",
                        onClick = { importSkillSource = "markdown"; sheetInlineError = null },
                        label = { Text("Paste MD") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "file",
                        onClick = { importSkillSource = "file"; sheetInlineError = null },
                        label = { Text("Local File") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "github",
                        onClick = { importSkillSource = "github"; sheetInlineError = null },
                        label = { Text("GitHub URL") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }

                when (importSkillSource) {
                    "markdown" -> {
                        OutlinedTextField(
                            value = importSkillMarkdownDraft,
                            onValueChange = {
                                importSkillMarkdownDraft = it
                                sheetInlineError = null
                            },
                            label = { Text("SKILL.md Markdown") },
                            placeholder = { Text("---\nname: meeting-notes\ndescription: Structured agenda and action items\n---\n") },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                sheetInlineError = null
                                pendingMindSaveName = PendingMindSave.SKILL_IMPORT.name
                                onImportSkillMarkdown(importSkillMarkdownDraft)
                            },
                            enabled = !isImportingSkill && importSkillMarkdownDraft.isNotBlank(),
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text(stringResource(if (isImportingSkill) R.string.action_importing else R.string.mind_import_markdown))
                        }
                    }
                    "file" -> {
                        Text(
                            text = "Choose a local SKILL.md file or a .zip bundle. Path traversal, symlinks, and oversized files (>2 MiB/file or >20 MiB archive) are rejected.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                sheetInlineError = null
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
                            enabled = !isImportingSkill,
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
                            Text(stringResource(if (isImportingSkill) R.string.action_importing else R.string.mind_choose_skill_file))
                        }
                    }
                    "github" -> {
                        OutlinedTextField(
                            value = importSkillGitHubUrl,
                            onValueChange = {
                                importSkillGitHubUrl = it
                                sheetInlineError = null
                            },
                            label = { Text("HTTPS GitHub URL") },
                            placeholder = { Text("https://github.com/owner/repo/tree/main/skills/my-skill") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Supports HTTPS github.com folder/file links, .zip bundles, and raw.githubusercontent.com URLs.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                        sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                sheetInlineError = null
                                pendingMindSaveName = PendingMindSave.SKILL_IMPORT.name
                                onImportSkillFromGitHub(importSkillGitHubUrl)
                            },
                            enabled = !isImportingSkill && importSkillGitHubUrl.isNotBlank(),
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Text(stringResource(if (isImportingSkill) R.string.action_importing else R.string.mind_import_github))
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
        val isSavingMemory = pendingMindSave == PendingMindSave.MEMORY_EDIT
        val latestSavingMemory by rememberUpdatedState(isSavingMemory)
        val requestCloseMemoryEditor: () -> Unit = {
            if (!latestSavingMemory) {
                if (latestMemoryDirty) {
                    showDiscardMemoryDialog = true
                } else {
                    sheetInlineError = null
                    onCloseMemoryEditor()
                }
            }
        }
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            confirmValueChange = { target ->
                if (target == SheetValue.Hidden) {
                    when {
                        latestSavingMemory -> false
                        latestMemoryDirty -> {
                            showDiscardMemoryDialog = true
                            false
                        }
                        else -> true
                    }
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
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    if (!activeMemoryEntry.isCore) {
                        TextButton(
                            onClick = {
                                onDeleteMemoryFile(activeMemoryEntry.relativePath)
                                onCloseMemoryEditor()
                            },
                            enabled = !isSavingMemory,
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
                        AccessibleStatusBanner(
                            severity = NoticeSeverity.ERROR,
                            containerColor = colors.signalCrimsonDim,
                            borderColor = colors.signalCrimson.copy(alpha = 0.4f),
                            contentPadding = PaddingValues(14.dp),
                            bottomSpacing = 10.dp,
                            bottomContent = {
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
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Retry", color = colors.signalCrimson)
                                }
                            },
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            }
                        }
                    }
                    is MemoryEditorState.Ready -> {
                        OutlinedTextField(
                            value = editorText,
                            onValueChange = {
                                editorText = it
                                sheetInlineError = null
                            },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 10,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    MemoryEditorState.Closed -> Unit
                }
                sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                    Text(
                        text = errText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalCrimson,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = requestCloseMemoryEditor,
                        enabled = !isSavingMemory,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Button(
                        onClick = {
                            sheetInlineError = null
                            pendingMindSaveName = PendingMindSave.MEMORY_EDIT.name
                            onSaveMemoryFile(activeMemoryEntry.relativePath, editorText)
                        },
                        enabled = !isSavingMemory && memoryEditorState is MemoryEditorState.Ready,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text(stringResource(if (isSavingMemory) R.string.action_saving else R.string.action_save))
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

    if (consolidationState is MemoryConsolidationState.Ready) {
        MemoryConsolidationReviewSheet(
            proposal = consolidationState.proposal,
            onDismiss = onDismissMemoryConsolidation,
            onApproveSelected = onApplyMemoryConsolidation,
        )
    }

    editingUiRecipe?.let { recipe ->
        UiRecipeEditorDialog(
            recipe = recipe,
            onSave = onSaveUiRecipe,
            onDismiss = onDismissUiRecipeEditor,
            onRecordAgain = {
                onDismissUiRecipeEditor()
                onStartUiRecipeRecording()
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
        val isSavingNote = pendingMindSave == PendingMindSave.NEW_NOTE
        val requestDismissNewNote: () -> Unit = {
            if (!isSavingNote) {
                if (isNewNoteDirty) {
                    showDiscardNewNoteDialog = true
                } else {
                    showNewNoteDialog = false
                    sheetInlineError = null
                }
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
                        onValueChange = {
                            newNoteTitle = it
                            sheetInlineError = null
                        },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newNoteBody,
                        onValueChange = {
                            newNoteBody = it
                            sheetInlineError = null
                        },
                        label = { Text("Content") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sheetInlineError = null
                        pendingMindSaveName = PendingMindSave.NEW_NOTE.name
                        onCreateNote(newNoteTitle, newNoteBody)
                    },
                    enabled = !isSavingNote && newNoteTitle.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (isSavingNote) R.string.action_creating else R.string.action_create), color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = requestDismissNewNote,
                    enabled = !isSavingNote,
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
        val isSavingRoutine = pendingMindSave == PendingMindSave.ROUTINE
        RoutineEditorSheet(
            editingRoutine = editingRoutine,
            runCount = editingRoutine?.let { routineRunCounts[it.routineId] ?: 0 } ?: 0,
            pinnedProjects = pinnedProjects,
            conversations = conversations,
            availableSkills = skills,
            isSaving = isSavingRoutine,
            externalError = sheetInlineError,
            personas = personas,
            externalMcpServers = mcpServers,
            onEditPersona = { persona ->
                openPersonaJob?.cancel()
                openPersonaJob = scope.launch {
                    editingPersonaInstructions = onReadPersonaInstructions(persona.slug)
                    sheetInlineError = null
                    editingPersonaId = persona.personaId
                }
            },
            onDismiss = {
                if (!isSavingRoutine) {
                    showRoutineEditorSheet = false
                    editingRoutineId = null
                    sheetInlineError = null
                }
            },
            onOpenHistory = { rt ->
                showRoutineEditorSheet = false
                editingRoutineId = null
                sheetInlineError = null
                onLoadRoutineRuns(rt.routineId)
                historyRoutineId = rt.routineId
            },
            onSave = { draft ->
                requestNotificationsIfNeeded()
                sheetInlineError = null
                pendingMindSaveName = PendingMindSave.ROUTINE.name
                onSaveRoutine(draft)
            },
        )
    }

    historyRoutine?.let { rt ->
        RoutineHistorySheet(
            routine = rt,
            runs = activeRoutineRuns.filter { it.routineId == rt.routineId },
            onDismiss = {
                historyRoutineId = null
                onClearRoutineRunsHistory()
            },
            onOpenConversation = { convId ->
                historyRoutineId = null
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
            externalMcpServers = mcpServers,
            modelCatalog = modelCatalog,
            snippets = promptSnippets,
            onSaveSnippet = onSavePromptSnippet,
            onToggleSnippetEnabled = onTogglePromptSnippetEnabled,
            onDeleteSnippet = onDeletePromptSnippet,
            onDismiss = {
                showCreatePersonaDialog = false
                sheetInlineError = null
            },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions, allowedMcpIds ->
                sheetInlineError = null
                pendingMindSaveName = PendingMindSave.PERSONA_CREATE.name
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
                    allowedMcpIds,
                )
            },
        )
    }

    editingPersona?.let { target ->
        PersonaEditorDialog(
            editingPersona = target,
            initialInstructions = editingPersonaInstructions,
            globalEnabledGroups = enabledToolGroups,
            externalMcpServers = mcpServers,
            modelCatalog = modelCatalog,
            snippets = promptSnippets,
            onSaveSnippet = onSavePromptSnippet,
            onToggleSnippetEnabled = onTogglePromptSnippetEnabled,
            onDeleteSnippet = onDeletePromptSnippet,
            onDismiss = {
                editingPersonaId = null
                sheetInlineError = null
            },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions, allowedMcpIds ->
                sheetInlineError = null
                pendingMindSaveName = PendingMindSave.PERSONA_EDIT.name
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
                    allowedMcpIds,
                )
            },
        )
    }

    if (showCreateSnippetDialog || editingSnippet != null) {
        val currentEditing = editingSnippet
        PromptSnippetEditorDialog(
            editingSnippet = currentEditing,
            defaultPersonaSlug = currentEditing?.personaSlug,
            onDismiss = {
                showCreateSnippetDialog = false
                editingSnippetId = null
            },
            onSave = { kind, title, triggerSlug, content, scopeSlug, enabled ->
                onSavePromptSnippet(
                    currentEditing?.snippetId,
                    kind,
                    title,
                    triggerSlug,
                    content,
                    scopeSlug,
                    enabled,
                )
                showCreateSnippetDialog = false
                editingSnippetId = null
            },
            onDelete = currentEditing?.let { target ->
                {
                    onDeletePromptSnippet(target.snippetId)
                    editingSnippetId = null
                }
            },
        )
    }

    pendingDeletePersona?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletePersonaId = null },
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
                        pendingDeletePersonaId = null
                        onDeletePersona(target.personaId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeletePersonaId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    pendingDeleteMemoryPath?.let { path ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMemoryPath = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_delete_memory_title, path), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_delete_memory_body),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteMemoryPath = null
                        onCloseMemoryEditor()
                        onDeleteMemoryFile(path)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteMemoryPath = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    pendingDeleteSkillSlug?.let { slug ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSkillSlug = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.mind_delete_skill_title, slug), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.mind_delete_skill_body, slug),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteSkillSlug = null
                        editingSkillSlug = null
                        onDeleteSkill(slug)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_delete), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteSkillSlug = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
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
                        onDeleteRoutine(rt.routineId)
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
                        onDeleteInboxItem(item.itemId)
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
                        onSaveNtfyConfig(ntfyEnabled, ntfyServerDraft, ntfyTopicDraft, "")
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
        val storage = storageMetrics ?: bootstrapState.storage
        val oldBackupsLabel = storage?.let { formatMb(it.oldBackupsBytes) } ?: "old backups"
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
                        onPruneBackups()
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
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.ERROR,
                        containerColor = colors.signalCrimsonDim,
                        borderColor = colors.signalCrimson.copy(alpha = 0.4f),
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                androidx.compose.ui.graphics.Color.Transparent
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

internal enum class SkillEditorTab {
    SKILL_MD,
    BUNDLE_FILES,
}

@Composable
internal fun SkillEditorSheetContent(
    skill: SkillEntry,
    skillEditorText: String,
    onSkillEditorTextChange: (String) -> Unit,
    sheetInlineError: String?,
    isSavingSkill: Boolean,
    onDeleteClick: () -> Unit,
    onSaveClick: () -> Unit,
    onReadBundleFile: suspend (String) -> SkillBundleFileContent,
    initialTab: SkillEditorTab = SkillEditorTab.SKILL_MD,
) {
    val colors = AgyntTheme.colors
    val hasBundleFiles = skill.bundledFiles.isNotEmpty()
    var activeTab by remember(skill.slug) {
        mutableStateOf(if (hasBundleFiles) initialTab else SkillEditorTab.SKILL_MD)
    }
    var selectedBundlePath by remember(skill.slug, skill.bundledFiles) {
        mutableStateOf(skill.bundledFiles.firstOrNull()?.relativePath)
    }
    var previewLoading by remember(skill.slug) { mutableStateOf(false) }
    var previewContent by remember(skill.slug) { mutableStateOf<SkillBundleFileContent?>(null) }

    LaunchedEffect(skill.slug, activeTab, selectedBundlePath) {
        if (activeTab == SkillEditorTab.BUNDLE_FILES) {
            val targetPath = selectedBundlePath ?: skill.bundledFiles.firstOrNull()?.relativePath
            if (targetPath != null) {
                selectedBundlePath = targetPath
                previewLoading = true
                previewContent = onReadBundleFile(targetPath)
                previewLoading = false
            } else {
                previewContent = null
                previewLoading = false
            }
        }
    }

    val groupedFiles = remember(skill.bundledFiles) {
        skill.bundledFiles.groupBy { it.folderGroup }
    }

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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val subtitle = if (hasBundleFiles) {
                    val countLabel = if (skill.bundledFileCount == 1) "1 bundled file" else "${skill.bundledFileCount} bundled files"
                    "SKILL.md · ${formatBytes(skill.sizeBytes)} · $countLabel"
                } else {
                    "SKILL.md · ${formatBytes(skill.sizeBytes)}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onDeleteClick,
                enabled = !isSavingSkill,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = colors.signalCrimson,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Delete", color = colors.signalCrimson)
            }
        }

        if (hasBundleFiles) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.pill)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.pill)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val tabs = listOf(
                    SkillEditorTab.SKILL_MD to "SKILL.md",
                    SkillEditorTab.BUNDLE_FILES to "Bundle Files (${skill.bundledFileCount})",
                )
                tabs.forEach { (tab, label) ->
                    val isSelected = activeTab == tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(AgyntShapes.pill)
                            .background(
                                if (isSelected) colors.signalSkyDim else androidx.compose.ui.graphics.Color.Transparent,
                            )
                            .then(
                                if (isSelected) {
                                    Modifier.border(
                                        1.dp,
                                        colors.signalSky.copy(alpha = 0.4f),
                                        AgyntShapes.pill,
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(role = Role.Tab) { activeTab = tab }
                            .semantics { selected = isSelected },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) colors.signalSky else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (activeTab == SkillEditorTab.SKILL_MD || !hasBundleFiles) {
            OutlinedTextField(
                value = skillEditorText,
                onValueChange = onSkillEditorTextChange,
                textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                minLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val fileTreeShape = RoundedCornerShape(16.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fileTreeShape)
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, fileTreeShape)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                groupedFiles.forEach { (folderGroup, filesInGroup) ->
                    if (groupedFiles.size > 1 || folderGroup.isNotEmpty()) {
                        Text(
                            text = folderGroup.ifEmpty { "root/" },
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        )
                    }
                    filesInGroup.forEach { file ->
                        val isSelected = file.relativePath == selectedBundlePath
                        val rowShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(rowShape)
                                .background(
                                    if (isSelected) colors.signalSkyDim else androidx.compose.ui.graphics.Color.Transparent,
                                )
                                .then(
                                    if (isSelected) {
                                        Modifier.border(
                                            1.dp,
                                            colors.signalSky.copy(alpha = 0.4f),
                                            rowShape,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { selectedBundlePath = file.relativePath }
                                .semantics { selected = isSelected }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = skillBundleFileIcon(file),
                                contentDescription = null,
                                tint = if (isSelected) colors.signalSky else colors.inkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = file.relativePath,
                                style = AgyntTextStyles.monoCode,
                                color = if (isSelected) colors.signalSky else colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatBytes(file.sizeBytes),
                                style = AgyntTextStyles.monoMicro,
                                color = if (isSelected) colors.signalSky else colors.inkMuted,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            selectedBundlePath?.let { activePath ->
                val previewShape = RoundedCornerShape(16.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(previewShape)
                        .background(colors.stratumWell)
                        .border(1.dp, colors.hairline, previewShape),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$activePath · Read-only",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "Read-only",
                            tint = colors.inkMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    HorizontalDivider(color = colors.hairline)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (val content = previewContent) {
                            null -> {
                                if (previewLoading) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.signalSky,
                                        )
                                        Text(
                                            text = "Loading preview...",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.inkMuted,
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "Select a bundled file to preview.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.inkMuted,
                                    )
                                }
                            }
                            is SkillBundleFileContent.Text -> {
                                Text(
                                    text = content.content.ifEmpty { "(Empty file)" },
                                    style = AgyntTextStyles.monoCode,
                                    color = colors.inkPrimary,
                                )
                                if (content.truncated) {
                                    Text(
                                        text = "Preview truncated to first 256 KB.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkMuted,
                                    )
                                }
                            }
                            is SkillBundleFileContent.Binary -> {
                                Text(
                                    text = content.mimeHint,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.inkPrimary,
                                )
                                Text(
                                    text = "${content.relativePath} · ${formatBytes(content.sizeBytes)}",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkSecondary,
                                )
                                Text(
                                    text = "Binary asset — read-only text preview is not available.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.inkMuted,
                                )
                            }
                        }
                    }
                }
            }
        }

        sheetInlineError?.takeIf { it.isNotBlank() }?.let { errText ->
            Text(
                text = errText,
                style = MaterialTheme.typography.labelSmall,
                color = colors.signalCrimson,
            )
        }
        Button(
            onClick = onSaveClick,
            enabled = !isSavingSkill,
            shape = AgyntShapes.pill,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.signalSky,
                contentColor = colors.inkInverse,
            ),
        ) {
            Text(stringResource(if (isSavingSkill) R.string.action_saving else R.string.mind_save_skill))
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun skillBundleFileIcon(file: SkillBundleFile) = when {
    file.folderGroup.equals("scripts/", ignoreCase = true) -> Icons.Rounded.Terminal
    file.folderGroup.equals("references/", ignoreCase = true) -> Icons.Rounded.Description
    file.folderGroup.equals("templates/", ignoreCase = true) -> Icons.Rounded.Article
    !file.isTextPreviewable -> Icons.Rounded.Image
    file.folderGroup.equals("assets/", ignoreCase = true) ||
        file.relativePath.endsWith(".json", ignoreCase = true) ||
        file.relativePath.endsWith(".yaml", ignoreCase = true) ||
        file.relativePath.endsWith(".yml", ignoreCase = true) -> Icons.Rounded.DataObject
    else -> Icons.Rounded.InsertDriveFile
}


