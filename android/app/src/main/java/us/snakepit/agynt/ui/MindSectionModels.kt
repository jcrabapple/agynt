package us.snakepit.agynt.ui

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaModelCatalogState
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.PromptSnippetKind
import us.snakepit.agynt.data.PromptSnippetRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.memory.MemoryConsolidationState
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.memory.SandboxFileEntry
import us.snakepit.agynt.memory.SandboxFilePreview
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import java.io.File
import us.snakepit.agynt.microapp.MicroAppRecord
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.controllers.NoticeSeverity

@Immutable
data class QuickShellResult(
    val command: String,
    val guestCwd: String,
    val exitCode: Int,
    val durationMs: Long,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
)

@Immutable
data class SandboxBrowserUiState(
    val currentDir: String = "",
    val entries: List<SandboxFileEntry> = emptyList(),
    val rootFileCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val selectedFilePath: String? = null,
    val filePreview: SandboxFilePreview? = null,
    val previewLoading: Boolean = false,
    val previewError: String? = null,
    val shellRunning: Boolean = false,
    val shellTimeoutSeconds: Int = 30,
    val lastShellResult: QuickShellResult? = null,
    val shellHistory: List<String> = emptyList(),
)

@Immutable
data class MindMemoryUiState(
    val memoryFiles: List<MemoryFileEntry> = emptyList(),
    val memorySearchResults: List<MemorySearchHit> = emptyList(),
    val memoryEditorState: MemoryEditorState = MemoryEditorState.Closed,
    val zipImportPreviewState: ZipImportPreviewState = ZipImportPreviewState.Closed,
    val consolidationState: MemoryConsolidationState = MemoryConsolidationState.Idle,
    val memoryZipExporting: Boolean = false,
    val memoryZipImporting: Boolean = false,
    val skills: List<SkillEntry> = emptyList(),
    val skillImporting: Boolean = false,
    val personas: List<PersonaRecord> = emptyList(),
    val activePersonaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    val modelCatalog: PersonaModelCatalogState = PersonaModelCatalogState(),
    val promptSnippets: List<PromptSnippetRecord> = emptyList(),
    val sandboxState: SandboxBrowserUiState = SandboxBrowserUiState(),
)

@Immutable
data class MindMemoryActions(
    val onSearchMemory: (String) -> Unit = {},
    val onReadMemoryFile: suspend (String) -> String = { "" },
    val onOpenMemoryEditor: (MemoryFileEntry) -> Unit = {},
    val onRetryMemoryEditor: () -> Unit = {},
    val onCloseMemoryEditor: () -> Unit = {},
    val onSaveMemoryFile: (String, String) -> Unit = { _, _ -> },
    val onCreateNote: (String, String) -> Unit = { _, _ -> },
    val onDeleteMemoryFile: (String) -> Unit = {},
    val onExportMemoryZip: (Uri) -> Unit = {},
    val onInspectMemoryZip: (Uri) -> Unit = {},
    val onConfirmMemoryZipImport: () -> Unit = {},
    val onDismissMemoryZipPreview: () -> Unit = {},
    val onStartMemoryConsolidation: () -> Unit = {},
    val onDismissMemoryConsolidation: () -> Unit = {},
    val onApplyMemoryConsolidation: (Set<String>, Set<String>, Set<String>) -> Unit = { _, _, _ -> },
    val onReadPersonaInstructions: suspend (String) -> String = { "" },
    val onSavePersona: (String?, String, String, String, String, String?, String?, Set<PhoneToolGroup>, String, Boolean, Set<String>) -> Unit = { _, _, _, _, _, _, _, _, _, _, _ -> },
    val onDuplicatePersona: (String) -> Unit = {},
    val onDeletePersona: (String) -> Unit = {},
    val onStartChatWithPersona: (String) -> Unit = {},
    val onSavePromptSnippet: (
        existingSnippetId: String?,
        kind: PromptSnippetKind,
        title: String,
        triggerSlug: String,
        content: String,
        personaSlug: String?,
        enabled: Boolean,
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    val onTogglePromptSnippetEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onDeletePromptSnippet: (String) -> Unit = {},
    val onReadSkill: suspend (String) -> String = { "" },
    val onReadSkillBundleFile: suspend (String, String) -> SkillBundleFileContent = { _, relPath ->
        SkillBundleFileContent.Text(
            relativePath = relPath,
            sizeBytes = 0L,
            content = "Preview unavailable.",
        )
    },
    val onCreateSkill: (String, String, String) -> Unit = { _, _, _ -> },
    val onSaveSkill: (String, String) -> Unit = { _, _ -> },
    val onToggleSkillEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onDeleteSkill: (String) -> Unit = {},
    val onImportSkillMarkdown: (String) -> Unit = {},
    val onImportSkillFile: (Uri) -> Unit = {},
    val onImportSkillFromGitHub: (String) -> Unit = {},
    val onRefreshSandboxDir: (String) -> Unit = {},
    val onNavigateSandboxDir: (String) -> Unit = {},
    val onOpenSandboxFilePreview: (SandboxFileEntry) -> Unit = {},
    val onCloseSandboxFilePreview: () -> Unit = {},
    val onCreateSandboxFolder: (String) -> Unit = {},
    val onUploadSandboxFiles: (List<Uri>) -> Unit = {},
    val onExportSandboxFile: (String, Uri) -> Unit = { _, _ -> },
    val onShareSandboxFile: (String, (File, String) -> Unit) -> Unit = { _, _ -> },
    val onRenameSandboxEntry: (String, String) -> Unit = { _, _ -> },
    val onDeleteSandboxEntry: (String) -> Unit = {},
    val onRunQuickShell: (String, Int) -> Unit = { _, _ -> },
    val onSetQuickShellTimeout: (Int) -> Unit = {},
    val onClearQuickShellOutput: () -> Unit = {},
)

@Immutable
data class MindInboxUiState(
    val inboxItems: List<InboxItemRecord> = emptyList(),
    val stagedActionsByInboxItem: Map<String, List<StagedActionRecord>> = emptyMap(),
    val executingStagedActionIds: Set<String> = emptySet(),
    val unreadInboxCount: Int = 0,
    val routines: List<RoutineRecord> = emptyList(),
    val routineRunCounts: Map<String, Int> = emptyMap(),
    val activeRoutineRuns: List<RoutineRunRecord> = emptyList(),
    val runningRoutineIds: Set<String> = emptySet(),
    val pinnedProjects: List<PinnedProjectRecord> = emptyList(),
    val conversations: List<ConversationRecord> = emptyList(),
)

@Immutable
data class MindInboxActions(
    val onOpenConversation: (String) -> Unit = {},
    val onOpenInboxItem: (InboxItemRecord) -> Unit = {},
    val onPlayBriefings: () -> Unit = {},
    val onPlayBriefingItem: (InboxItemRecord) -> Unit = {},
    val onMarkInboxRead: (String) -> Unit = {},
    val onApproveStagedAction: (String) -> Unit = {},
    val onAlwaysAllowStagedAction: (String) -> Unit = {},
    val onDismissStagedAction: (String) -> Unit = {},
    val onMarkAllInboxRead: () -> Unit = {},
    val onDeleteInboxItem: (String) -> Unit = {},
    val onSaveRoutine: (RoutineDraft) -> Unit = {},
    val onLoadRoutineRuns: (String) -> Unit = {},
    val onClearRoutineRunsHistory: () -> Unit = {},
    val onToggleRoutineEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onDeleteRoutine: (String) -> Unit = {},
    val onRunRoutineNow: (String) -> Unit = {},
    val onStopRoutine: (String) -> Unit = {},
)

@Immutable
data class MindToolsUiState(
    val runtimeAwake: Boolean = false,
    val mcpPort: Int = 0,
    val enabledToolGroups: Set<PhoneToolGroup> = emptySet(),
    val ambientScreenCaptureEnabled: Boolean = true,
    val ambientExcludedPackages: Set<String> = emptySet(),
    val uiRecipes: List<UiRecipe> = emptyList(),
    val isRecordingUiRecipe: Boolean = false,
    val recordedUiRecipeStepCount: Int = 0,
    val editingUiRecipe: UiRecipe? = null,
    val webSearchProvider: WebSearchProvider = WebSearchProvider.DEFAULT_KEYLESS,
    val webSearchSearxngUrl: String = "",
    val webSearchSavedKeyProviders: Set<WebSearchProvider> = emptySet(),
    val webSearchTestInProgress: Boolean = false,
    val webSearchTestResult: WebSearchTestResult? = null,
    val permissionRules: List<PermissionRuleRecord> = emptyList(),
    val pinnedMicroApps: List<MicroAppRecord> = emptyList(),
    val mcpServers: List<McpServerRecord> = emptyList(),
    val mcpConfigDirty: Boolean = false,
    val mcpTestInProgress: Boolean = false,
    val mcpTestResult: McpTestResult? = null,
)

@Immutable
data class MindToolsActions(
    val onToggleToolGroup: (PhoneToolGroup, Boolean) -> Unit = { _, _ -> },
    val onToggleAmbientScreenCapture: (Boolean) -> Unit = {},
    val onAddAmbientExcludedPackage: (String) -> Boolean = { false },
    val onRemoveAmbientExcludedPackage: (String) -> Unit = {},
    val onStartUiRecipeRecording: () -> Unit = {},
    val onStopUiRecipeRecording: () -> Unit = {},
    val onEditUiRecipe: (UiRecipe) -> Unit = {},
    val onDismissUiRecipeEditor: () -> Unit = {},
    val onSaveUiRecipe: (UiRecipe) -> Unit = {},
    val onDeleteUiRecipe: (String) -> Unit = {},
    val onSaveWebSearchConfig: (WebSearchProvider, String?, String, Boolean) -> Unit = { _, _, _, _ -> },
    val onTestWebSearchConnection: (WebSearchProvider, String?, String) -> Unit = { _, _, _ -> },
    val onClearWebSearchTestResult: () -> Unit = {},
    val onRevokePermissionRule: (String) -> Unit = {},
    val onOpenMicroApp: (String) -> Unit = {},
    val onRenameMicroApp: (String, String) -> Unit = { _, _ -> },
    val onDeleteMicroApp: (String) -> Unit = {},
    val onPinMicroAppToHomeScreen: (MicroAppRecord) -> Unit = {},
    val onLoadMcpServerSecret: suspend (String) -> StoredMcpSecret = { StoredMcpSecret(null, emptyMap()) },
    val onSaveMcpServer: (McpServerDraft) -> Unit = {},
    val onToggleMcpServerEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onDeleteMcpServer: (String) -> Unit = {},
    val onTestMcpServerConnection: (McpServerDraft) -> Unit = {},
    val onClearMcpTestResult: () -> Unit = {},
    val onImportMcpServers: (List<ParsedMcpServer>) -> Unit = {},
    val onReloadRuntimeForMcp: () -> Unit = {},
)

@Immutable
data class MindSettingsUiState(
    val bootstrapState: BootstrapState.Ready = BootstrapState.Ready(agyVersion = "", bootstrapElapsedMs = 0L),
    val runtimeAwake: Boolean = false,
    val themePreset: AgyntThemePreset = AgyntThemePreset.OBSIDIAN,
    val keepaliveEnabled: Boolean = false,
    val idleTimeoutMinutes: Int = 10,
    val backupUiState: BackupUiState = BackupUiState(),
    val externalImportState: ExternalImportUiState = ExternalImportUiState(),
    val ntfyEnabled: Boolean = false,
    val ntfyServerUrl: String = "https://ntfy.sh",
    val ntfyTopic: String = "",
    val ntfyConnected: Boolean = false,
    val hasNtfyToken: Boolean = false,
    val upEndpoint: String? = null,
    val upRegistrationError: String? = null,
    val detectedPushDistributor: UnifiedPushDistributor? = null,
    val updatingAgyCli: Boolean = false,
    val pruningBackups: Boolean = false,
    val compactingConversations: Boolean = false,
    val storageMetrics: StorageMetrics? = null,
    val bootstrapLogs: List<String> = emptyList(),
    val stderrTail: List<String> = emptyList(),
    val doctorReport: DoctorReport? = null,
    val doctorRunning: Boolean = false,
    val quotaSnapshot: AgyQuotaSnapshot? = null,
    val quotaRefreshing: Boolean = false,
    val quotaAutoSyncEnabled: Boolean = true,
    val nextQuotaResetWakeupMs: Long? = null,
    val queuedPrompts: List<QueuedPromptRecord> = emptyList(),
)

@Immutable
data class MindSettingsActions(
    val onSelectTheme: (AgyntThemePreset) -> Unit = {},
    val onToggleKeepalive: (Boolean) -> Unit = {},
    val onSelectIdleTimeout: (Int) -> Unit = {},
    val onSleepRuntimeNow: () -> Unit = {},
    val onSaveWebDavConfig: (String, String, String, String?, String?, Boolean, Int) -> Unit = { _, _, _, _, _, _, _ -> },
    val onTestWebDavConnection: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
    val onSaveS3Config: (String, String, String, String, String?, String?, String?, Boolean, Int) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    val onTestS3Connection: (String, String, String, String, String?, String?) -> Unit = { _, _, _, _, _, _ -> },
    val onBackupNow: (String?) -> Unit = {},
    val onRefreshRemoteBackups: () -> Unit = {},
    val onRestoreFromWebDav: (RemoteBackupEntry, String, RestoreMode) -> Unit = { _, _, _ -> },
    val onExportEncryptedBackup: (Uri, String) -> Unit = { _, _ -> },
    val onRestoreFromLocalUri: (Uri, String?, RestoreMode) -> Unit = { _, _, _ -> },
    val onRollbackSnapshot: (String) -> Unit = {},
    val onDismissRestoredSshNotice: () -> Unit = {},
    val onOpenExternalImportWizard: () -> Unit = {},
    val onInspectExternalImportUri: (Uri) -> Unit = {},
    val onCommitExternalImport: (us.snakepit.agynt.backup.ExternalImportSelection) -> Unit = {},
    val onBackToExternalImportPicker: () -> Unit = {},
    val onDismissExternalImport: () -> Unit = {},
    val onSaveNtfyConfig: (Boolean, String, String, String?) -> Unit = { _, _, _, _ -> },
    val onSendTestNtfyAlert: () -> Unit = {},
    val onRefreshPushDistributor: () -> Unit = {},
    val onAutoConfigureNtfy: () -> Unit = {},
    val onDisconnectUnifiedPush: () -> Unit = {},
    val onUpdateAgy: () -> Unit = {},
    val onPruneBackups: () -> Unit = {},
    val onRunSystemDoctor: () -> Unit = {},
    val onBuildRedactedBundle: () -> String = { "" },
    val onCompactConversations: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onRefreshQuota: () -> Unit = {},
    val onToggleQuotaAutoSync: (Boolean) -> Unit = {},
    val onRunQueuedPromptNow: (String) -> Unit = {},
    val onCancelQueuedPrompt: (String) -> Unit = {},
)

@Immutable
data class MindFeedbackUiState(
    val statusMessage: String? = null,
    val noticeSeverity: NoticeSeverity? = null,
    val pendingUndoAction: PendingUndoAction? = null,
)

@Immutable
data class MindFeedbackActions(
    val onClearStatusMessage: () -> Unit = {},
    val onUndoPendingDeletion: (String) -> Unit = {},
    val onClearPendingUndo: (String) -> Unit = {},
)

internal data class CompletedMindSave(
    val kind: PendingMindSave,
    val token: Int,
)

@Stable
internal class MindSaveCoordinator(
    val pendingSave: PendingMindSave?,
    val inlineError: String?,
    val lastCompletedSave: CompletedMindSave?,
    val onBeginSave: (PendingMindSave) -> Unit,
    val onClearInlineError: () -> Unit,
    val onShowSnackbar: (String) -> Unit,
    val onRequestNotificationsIfNeeded: () -> Unit,
)
