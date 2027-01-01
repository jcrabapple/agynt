package us.snakepit.agynt.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.backup.CloudBackupProviderType
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.backup.SnapshotMetadata
import us.snakepit.agynt.backup.WebDavClient
import us.snakepit.agynt.backup.WorkspaceBackupSummary
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class RestoreSecurityReview(
    val sourceLabel: String,
    val mode: RestoreMode,
    val addedAllowRules: List<String>,
    val addedToolGroups: List<PhoneToolGroup>,
    val addedMcpServers: List<String> = emptyList(),
    val changedEndpoints: List<String> = emptyList(),
    val onConfirmKeepLocal: () -> Unit,
    val onConfirmApplySecurity: () -> Unit,
    val onCancel: () -> Unit,
)

enum class WebDavConnectionStatus {
    UNCONFIGURED,
    CONFIGURED_UNTESTED,
    CHECKING,
    VERIFIED,
    FAILED,
}

internal enum class WebDavStatusTone {
    POSITIVE,
    WARNING,
    ERROR,
    INFO,
    NEUTRAL,
}

internal data class WebDavStatusDisplay(
    val text: String,
    val tone: WebDavStatusTone,
)

internal val DEFAULT_RESTORE_MODE: RestoreMode = RestoreMode.MERGE

data class BackupUiState(
    val summary: WorkspaceBackupSummary = WorkspaceBackupSummary(),
    val backupProvider: CloudBackupProviderType = CloudBackupProviderType.WEBDAV,
    val webdavServerUrl: String = "",
    val webdavRemotePath: String = PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH,
    val webdavUsername: String = "",
    val hasWebdavPassword: Boolean = false,
    val s3EndpointUrl: String = "",
    val s3Bucket: String = "",
    val s3Region: String = PortablePreferences.DEFAULT_S3_REGION,
    val s3Prefix: String = PortablePreferences.DEFAULT_S3_PREFIX,
    val hasS3Credentials: Boolean = false,
    val hasSavedPassphrase: Boolean = false,
    val webdavAutoSyncEnabled: Boolean = false,
    val webdavSyncIntervalHours: Int = PortablePreferences.DEFAULT_SYNC_INTERVAL_HOURS,
    val lastSyncedAtMs: Long = 0L,
    val snapshots: List<SnapshotMetadata> = emptyList(),
    val remoteBackups: List<RemoteBackupEntry> = emptyList(),
    val remoteBackupsLoading: Boolean = false,
    val remoteBackupsError: String? = null,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val hostsNeedingSshKeys: List<String> = emptyList(),
    val pendingSecurityReview: RestoreSecurityReview? = null,
    val lastSkippedSecurityNotice: String? = null,
    val webdavConnectionStatus: WebDavConnectionStatus = WebDavConnectionStatus.UNCONFIGURED,
    val webdavConnectionMessage: String? = null,
    val webdavLastVerifiedAtMs: Long = 0L,
    val configSaveSequence: Long = 0L,
    val configSaveError: String? = null,
    val restoreSequence: Long = 0L,
    val restoreError: String? = null,
) {
    val isWebDavConfigured: Boolean
        get() = webdavServerUrl.isNotBlank() && webdavUsername.isNotBlank() && hasWebdavPassword

    val isS3Configured: Boolean
        get() = s3EndpointUrl.isNotBlank() && s3Bucket.isNotBlank() && hasS3Credentials

    val isCloudBackupConfigured: Boolean
        get() = when (backupProvider) {
            CloudBackupProviderType.WEBDAV -> isWebDavConfigured
            CloudBackupProviderType.S3 -> isS3Configured
        }
}

internal fun resolveWebDavStatusDisplay(
    state: BackupUiState,
    nowMs: Long = System.currentTimeMillis(),
): WebDavStatusDisplay {
    val providerLabel = state.backupProvider.label
    return when {
        state.busy && !state.busyLabel.isNullOrBlank() ->
            WebDavStatusDisplay(state.busyLabel, WebDavStatusTone.INFO)
        !state.isCloudBackupConfigured ->
            WebDavStatusDisplay("Local backups ready · $providerLabel not configured", WebDavStatusTone.NEUTRAL)
        state.webdavConnectionStatus == WebDavConnectionStatus.CHECKING ->
            WebDavStatusDisplay("Testing $providerLabel connection...", WebDavStatusTone.INFO)
        state.webdavConnectionStatus == WebDavConnectionStatus.FAILED ->
            WebDavStatusDisplay(
                "$providerLabel check failed · ${state.webdavConnectionMessage ?: "Check settings"}",
                WebDavStatusTone.ERROR,
            )
        state.lastSyncedAtMs > 0L ->
            WebDavStatusDisplay(
                "$providerLabel synced · Last synced ${formatRelativeSyncAge(state.lastSyncedAtMs, nowMs)}",
                WebDavStatusTone.POSITIVE,
            )
        state.webdavConnectionStatus == WebDavConnectionStatus.VERIFIED && state.webdavLastVerifiedAtMs > 0L ->
            WebDavStatusDisplay(
                "$providerLabel verified · ${formatRelativeSyncAge(state.webdavLastVerifiedAtMs, nowMs)}",
                WebDavStatusTone.POSITIVE,
            )
        else ->
            WebDavStatusDisplay("$providerLabel configured · Not yet tested", WebDavStatusTone.WARNING)
    }
}

internal fun buildRemoteRestoreConfirmationCopy(
    entry: RemoteBackupEntry,
    mode: RestoreMode,
): String {
    val sizeAndDate = "${formatArchiveSize(entry.sizeBytes)} · ${formatSnapshotTimestamp(entry.lastModifiedMs)}"
    return when (mode) {
        RestoreMode.MERGE ->
            "Merge backup \"${entry.name}\" ($sizeAndDate)?\n\n" +
                "Adds missing chats, routines, hosts, and memory files while keeping newer local entries.\n\n" +
                "A local pre-restore snapshot is automatically saved first so you can roll back."
        RestoreMode.OVERWRITE ->
            "Overwrite workspace with \"${entry.name}\" ($sizeAndDate)?\n\n" +
                "Replaces your current local database, memory files, and preferences with this backup.\n\n" +
                "A local pre-restore snapshot is automatically saved first so you can roll back."
    }
}

/**
 * Backup & Sync card for MindScreen matching the approved Obsidian design mockup.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSyncCard(
    state: BackupUiState,
    onSaveWebDavConfig: (
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) -> Unit,
    onTestWebDavConnection: (serverUrl: String, remotePath: String, username: String, password: String?) -> Unit,
    onBackupNow: (passphraseOverride: String?) -> Unit,
    onRefreshRemoteBackups: () -> Unit,
    onRestoreFromWebDav: (entry: RemoteBackupEntry, passphrase: String, mode: RestoreMode) -> Unit,
    onExportEncryptedBackup: (uri: Uri, passphrase: String) -> Unit,
    onRestoreFromLocalUri: (uri: Uri, passphrase: String?, mode: RestoreMode) -> Unit,
    onRollbackSnapshot: (snapshotId: String) -> Unit,
    onDismissSshNotice: () -> Unit,
    onSaveS3Config: (
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
        backupPassphrase: String?,
        autoSyncEnabled: Boolean,
        syncIntervalHours: Int,
    ) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    onTestS3Connection: (
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String?,
        secretAccessKey: String?,
    ) -> Unit = { _, _, _, _, _, _ -> },
    externalImportState: ExternalImportUiState = ExternalImportUiState(),
    onOpenExternalImportWizard: () -> Unit = {},
    onInspectExternalImportUri: (Uri) -> Unit = {},
    onCommitExternalImport: (us.snakepit.agynt.backup.ExternalImportSelection) -> Unit = {},
    onBackToExternalImportPicker: () -> Unit = {},
    onDismissExternalImport: () -> Unit = {},
) {
    val colors = AgyntTheme.colors

    var showConfigSheet by rememberSaveable { mutableStateOf(false) }
    var showRestoreSheet by rememberSaveable { mutableStateOf(false) }
    var showBackupPassphraseDialog by rememberSaveable { mutableStateOf(false) }
    var showExportPassphraseDialog by rememberSaveable { mutableStateOf(false) }
    var pendingExportPassphrase by remember { mutableStateOf("") }
    var pendingLocalRestoreModeName by rememberSaveable { mutableStateOf(DEFAULT_RESTORE_MODE.name) }
    val pendingLocalRestoreMode = RestoreMode.entries.firstOrNull { it.name == pendingLocalRestoreModeName }
        ?: DEFAULT_RESTORE_MODE
    var pendingLocalRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showLocalRestorePassphraseDialog by rememberSaveable { mutableStateOf(false) }
    var showRollbackDialog by rememberSaveable { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pass = pendingExportPassphrase
        pendingExportPassphrase = ""
        if (uri != null && pass.isNotBlank()) {
            onExportEncryptedBackup(uri, pass)
        }
    }

    val openLocalRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingLocalRestoreUri = uri
            showLocalRestorePassphraseDialog = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header + WebDAV connection status
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Backup & Sync",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            val statusDisplay = resolveWebDavStatusDisplay(state)
            val statusColor = when (statusDisplay.tone) {
                WebDavStatusTone.POSITIVE -> colors.signalEmerald
                WebDavStatusTone.WARNING -> colors.signalAmber
                WebDavStatusTone.ERROR -> colors.signalCrimson
                WebDavStatusTone.INFO -> colors.signalSky
                WebDavStatusTone.NEUTRAL -> colors.inkMuted
            }
            val statusSeverity = when (statusDisplay.tone) {
                WebDavStatusTone.POSITIVE -> NoticeSeverity.SUCCESS
                WebDavStatusTone.WARNING -> NoticeSeverity.WARNING
                WebDavStatusTone.ERROR -> NoticeSeverity.ERROR
                WebDavStatusTone.INFO,
                WebDavStatusTone.NEUTRAL,
                -> NoticeSeverity.INFO
            }
            val rawStatusAnnouncement = if (state.busy) "${statusDisplay.text}. Syncing backup…" else statusDisplay.text
            val debouncedStatusAnnouncement = rememberDebouncedStatusAnnouncement(
                rawStatus = rawStatusAnnouncement,
                immediatePredicate = { statusSeverity == NoticeSeverity.ERROR || statusSeverity == NoticeSeverity.WARNING },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusDisplay.text,
                    style = AgyntTextStyles.monoMicro,
                    color = if (statusDisplay.tone == WebDavStatusTone.NEUTRAL) colors.inkSecondary else statusColor,
                    modifier = Modifier.noticeLiveRegion(
                        severity = statusSeverity,
                        announcement = debouncedStatusAnnouncement,
                    ),
                )
            }
        }

        if (state.busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.pill),
                color = colors.signalSky,
                trackColor = colors.stratumRaised,
            )
        }

        // 1. Raised Summary Row: Full Workspace Archive
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Full Workspace Archive",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Encrypted",
                        tint = colors.signalEmerald,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Encrypted",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalEmerald,
                    )
                }
            }
            val s = state.summary
            val chatWord = if (s.conversationCount == 1) "chat" else "chats"
            val routineWord = if (s.routineCount == 1) "routine" else "routines"
            val hostWord = if (s.remoteHostCount == 1) "host" else "hosts"
            Text(
                text = "Memory, ${s.conversationCount} $chatWord, ${s.routineCount} $routineWord, ${s.remoteHostCount} $hostWord, settings · ${formatArchiveSize(s.estimatedSizeBytes)}",
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
        }

        // 2. Compact Raised Row: Active Cloud Backup Provider
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised)
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val providerTitle = when (state.backupProvider) {
                    CloudBackupProviderType.WEBDAV -> "WebDAV Server"
                    CloudBackupProviderType.S3 -> "S3-Compatible Storage"
                }
                val displayTarget = when (state.backupProvider) {
                    CloudBackupProviderType.WEBDAV -> if (state.webdavServerUrl.isNotBlank()) {
                        "${state.webdavServerUrl.trimEnd('/')}/${state.webdavRemotePath.trim('/')}/"
                    } else {
                        "Not configured"
                    }
                    CloudBackupProviderType.S3 -> if (state.s3EndpointUrl.isNotBlank() && state.s3Bucket.isNotBlank()) {
                        val prefixSuffix = state.s3Prefix.trim('/').takeIf { it.isNotEmpty() }?.let { "/$it/" } ?: ""
                        "${state.s3Bucket}$prefixSuffix · ${state.s3EndpointUrl.trimEnd('/')}"
                    } else {
                        "Not configured"
                    }
                }
                val hasTarget = when (state.backupProvider) {
                    CloudBackupProviderType.WEBDAV -> state.webdavServerUrl.isNotBlank()
                    CloudBackupProviderType.S3 -> state.s3EndpointUrl.isNotBlank() && state.s3Bucket.isNotBlank()
                }
                Text(
                    text = providerTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
                Text(
                    text = displayTarget,
                    style = AgyntTextStyles.monoMicro,
                    color = if (hasTarget) colors.inkPrimary else colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = { showConfigSheet = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Configure", color = colors.signalSky)
            }
        }

        // 3. Primary Full-Width Sky-Blue Pill Button: Back up now
        Button(
            onClick = {
                if (!state.isCloudBackupConfigured) {
                    showConfigSheet = true
                } else if (state.hasSavedPassphrase) {
                    onBackupNow(null)
                } else {
                    showBackupPassphraseDialog = true
                }
            },
            enabled = !state.busy,
            shape = AgyntShapes.pill,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.signalSky,
                contentColor = colors.inkInverse,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            if (state.busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.inkInverse,
                )
                Spacer(Modifier.width(8.dp))
                Text(state.busyLabel ?: "Working...")
            } else {
                Text("Back up now")
            }
        }

        // 4. Two Equal-Width Outlined Pill Buttons: Restore & Export file
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    if (state.isCloudBackupConfigured) {
                        onRefreshRemoteBackups()
                    }
                    showRestoreSheet = true
                },
                enabled = !state.busy,
                shape = AgyntShapes.pill,
                border = BorderStroke(1.dp, colors.hairlineStrong),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text("Restore", color = colors.inkPrimary)
            }
            OutlinedButton(
                onClick = { showExportPassphraseDialog = true },
                enabled = !state.busy,
                shape = AgyntShapes.pill,
                border = BorderStroke(1.dp, colors.hairlineStrong),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text("Export file", color = colors.inkPrimary)
            }
        }

        // 4b. Import from Other Apps (Chatbox, Cherry Studio, ChatGPT, Claude, OpenClaw, Claude Code)
        OutlinedButton(
            onClick = onOpenExternalImportWizard,
            enabled = !state.busy,
            shape = AgyntShapes.pill,
            border = BorderStroke(1.dp, colors.hairlineStrong),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = colors.signalSky,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("Import from Other Apps", color = colors.inkPrimary)
        }

        if (!state.lastSkippedSecurityNotice.isNullOrBlank()) {
            AccessibleStatusBanner(
                severity = NoticeSeverity.WARNING,
                containerColor = colors.signalAmberDim,
                contentPadding = PaddingValues(12.dp),
                verticalAlignment = Alignment.Top,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier.size(18.dp),
                    )
                },
            ) {
                Text(
                    text = state.lastSkippedSecurityNotice,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalAmber,
                )
            }
        }

        // 5. Subtle Raised Pre-restore Snapshot Row
        val latestSnapshot = state.snapshots.firstOrNull()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised)
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Pre-restore Snapshot",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = if (latestSnapshot != null) {
                        "Auto-saved before last restore · ${formatSnapshotTimestamp(latestSnapshot.createdAtMs)}"
                    } else {
                        "Auto-saved locally before every restore"
                    },
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                )
            }
            if (latestSnapshot != null) {
                TextButton(
                    onClick = { showRollbackDialog = true },
                    enabled = !state.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Rollback", color = colors.signalSky)
                }
            }
        }
    }

    // ── Cloud Backup & Encryption Configuration Sheet ───────────────────────
    if (showConfigSheet) {
        CloudBackupConfigSheet(
            state = state,
            onTestWebDavConnection = onTestWebDavConnection,
            onSaveWebDav = onSaveWebDavConfig,
            onTestS3Connection = onTestS3Connection,
            onSaveS3 = onSaveS3Config,
            onSavedAndDismiss = { showConfigSheet = false },
            onDismiss = { showConfigSheet = false },
        )
    }

    // ── Restore Sheet (WebDAV remote backups + Local file) ──────────────────
    if (showRestoreSheet) {
        RestoreBackupSheet(
            state = state,
            onRefreshRemote = onRefreshRemoteBackups,
            onRestoreRemote = onRestoreFromWebDav,
            onRestoreCompleted = { showRestoreSheet = false },
            onPickLocalFile = { mode ->
                pendingLocalRestoreModeName = mode.name
                showRestoreSheet = false
                openLocalRestoreLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
            },
            onDismiss = { showRestoreSheet = false },
        )
    }

    // ── Passphrase Prompt for WebDAV Backup Now ─────────────────────────────
    if (showBackupPassphraseDialog) {
        PassphrasePromptDialog(
            title = "Encrypt & Back Up",
            description = "Enter a passphrase to encrypt this workspace archive with Argon2id + ChaCha20-Poly1305.",
            confirmLabel = "Back up now",
            requireConfirmation = true,
            onConfirm = { pass ->
                showBackupPassphraseDialog = false
                onBackupNow(pass)
            },
            onDismiss = { showBackupPassphraseDialog = false },
        )
    }

    // ── Passphrase Prompt for Local Export (.agyntbak) ──────────────────────
    if (showExportPassphraseDialog) {
        PassphrasePromptDialog(
            title = "Export Encrypted Archive",
            description = "Choose a passphrase to encrypt your `.agyntbak` archive. You will need this passphrase to restore on another device.",
            confirmLabel = "Choose location",
            requireConfirmation = true,
            onConfirm = { pass ->
                showExportPassphraseDialog = false
                pendingExportPassphrase = pass
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                exportBackupLauncher.launch("agynt-backup-$stamp${WebDavClient.BACKUP_EXTENSION}")
            },
            onDismiss = { showExportPassphraseDialog = false },
        )
    }

    // ── Passphrase Prompt for Local File Restore (.agyntbak or legacy .zip) ─
    if (showLocalRestorePassphraseDialog && pendingLocalRestoreUri != null) {
        PassphrasePromptDialog(
            title = "Restore from File",
            description = "Enter the backup passphrase for `.agyntbak` archives. Leave blank if importing a legacy unencrypted `agynt-memory.zip`.",
            confirmLabel = "Restore",
            allowBlank = true,
            requireConfirmation = false,
            onConfirm = { pass ->
                val uri = pendingLocalRestoreUri
                showLocalRestorePassphraseDialog = false
                pendingLocalRestoreUri = null
                if (uri != null) {
                    onRestoreFromLocalUri(uri, pass.ifBlank { null }, pendingLocalRestoreMode)
                }
            },
            onDismiss = {
                showLocalRestorePassphraseDialog = false
                pendingLocalRestoreUri = null
            },
        )
    }

    // ── Pre-restore Snapshot Rollback Dialog ────────────────────────────────
    if (showRollbackDialog && state.snapshots.isNotEmpty()) {
        RollbackSnapshotDialog(
            snapshots = state.snapshots,
            onRollback = { snapshotId ->
                showRollbackDialog = false
                onRollbackSnapshot(snapshotId)
            },
            onDismiss = { showRollbackDialog = false },
        )
    }

    // ── Unified Import from Other Apps Wizard ───────────────────────────────
    ImportFromOtherAppsWizardDialog(
        state = externalImportState,
        onSelectFileUri = onInspectExternalImportUri,
        onCommitImport = onCommitExternalImport,
        onOpenNativeBackupRestore = { uri ->
            onDismissExternalImport()
            pendingLocalRestoreUri = uri
            showLocalRestorePassphraseDialog = true
        },
        onBackToPicker = onBackToExternalImportPicker,
        onDismiss = onDismissExternalImport,
    )

    // ── Backup Security Diff Review Dialog (SEC-02) ─────────────────────────
    state.pendingSecurityReview?.let { review ->
        RestoreSecurityReviewDialog(review = review)
    }

    // ── Post-Restore SSH Keys Notice ────────────────────────────────────────
    if (state.hostsNeedingSshKeys.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissSshNotice,
            title = { Text("SSH Keys Need Re-import") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Hardware-backed SSH private keys are device-bound and are never included in backups. Re-import or regenerate keys in the Projects tab for these restored hosts:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    state.hostsNeedingSshKeys.forEach { hostLabel ->
                        Text(
                            text = "• $hostLabel",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalAmber,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onDismissSshNotice,
                    shape = AgyntShapes.pill,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Got it")
                }
            },
        )
    }
}

private enum class ForgetCredentialAction {
    WEBDAV_PASSWORD,
    S3_KEYS,
    BACKUP_PASSPHRASE,
    DISCONNECT_WEBDAV,
    DISCONNECT_S3,
}

@Composable
internal fun CloudProviderSegmentedToggle(
    selected: CloudBackupProviderType,
    onSelect: (CloudBackupProviderType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairlineStrong, CircleShape)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CloudBackupProviderType.entries.forEach { provider ->
            val isSelected = selected == provider
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) colors.signalSky else Color.Transparent)
                    .selectable(
                        selected = isSelected,
                        role = Role.Tab,
                        onClick = { onSelect(provider) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = provider.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) colors.inkInverse else colors.inkSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudBackupConfigSheet(
    state: BackupUiState,
    onTestWebDavConnection: (String, String, String, String?) -> Unit,
    onSaveWebDav: (String, String, String, String?, String?, Boolean, Int) -> Unit,
    onTestS3Connection: (String, String, String, String, String?, String?) -> Unit,
    onSaveS3: (String, String, String, String, String?, String?, String?, Boolean, Int) -> Unit,
    onSavedAndDismiss: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var selectedProviderName by rememberSaveable(state.backupProvider) { mutableStateOf(state.backupProvider.name) }
    val selectedProvider = CloudBackupProviderType.entries.firstOrNull { it.name == selectedProviderName }
        ?: CloudBackupProviderType.WEBDAV

    // WebDAV fields
    var serverUrl by rememberSaveable(state.webdavServerUrl) { mutableStateOf(state.webdavServerUrl) }
    var remotePath by rememberSaveable(state.webdavRemotePath) { mutableStateOf(state.webdavRemotePath) }
    var username by rememberSaveable(state.webdavUsername) { mutableStateOf(state.webdavUsername) }
    val passwordState = remember { TextFieldState() }
    val password = passwordState.text.toString()

    // S3 fields
    var s3EndpointUrl by rememberSaveable(state.s3EndpointUrl) { mutableStateOf(state.s3EndpointUrl) }
    var s3Bucket by rememberSaveable(state.s3Bucket) { mutableStateOf(state.s3Bucket) }
    var s3Region by rememberSaveable(state.s3Region) { mutableStateOf(state.s3Region) }
    var s3Prefix by rememberSaveable(state.s3Prefix) { mutableStateOf(state.s3Prefix) }
    val s3AccessKeyState = remember { TextFieldState() }
    val s3SecretKeyState = remember { TextFieldState() }
    val s3AccessKey = s3AccessKeyState.text.toString()
    val s3SecretKey = s3SecretKeyState.text.toString()

    // Shared fields
    val backupPassphraseState = remember { TextFieldState() }
    val backupPassphrase = backupPassphraseState.text.toString()
    var autoSyncEnabled by rememberSaveable(state.webdavAutoSyncEnabled) { mutableStateOf(state.webdavAutoSyncEnabled) }
    var intervalHours by rememberSaveable(state.webdavSyncIntervalHours) { mutableIntStateOf(state.webdavSyncIntervalHours) }
    var showSecrets by rememberSaveable { mutableStateOf(false) }
    var showPassphrase by rememberSaveable { mutableStateOf(false) }
    var configError by rememberSaveable { mutableStateOf<String?>(null) }
    var savingPending by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(true) }
    var targetSaveSeq by remember { mutableLongStateOf(state.configSaveSequence) }
    var pendingForgetAction by rememberSaveable { mutableStateOf<ForgetCredentialAction?>(null) }

    LaunchedEffect(backupPassphrase, serverUrl, username, s3EndpointUrl, s3Bucket, selectedProvider) {
        if (configError != null) configError = null
    }

    LaunchedEffect(state.configSaveSequence) {
        if (savingPending && state.configSaveSequence > targetSaveSeq) {
            savingPending = false
            val err = state.configSaveError
            if (err == null) {
                passwordState.clearText()
                s3AccessKeyState.clearText()
                s3SecretKeyState.clearText()
                backupPassphraseState.clearText()
                if (closeAfterSave) {
                    onSavedAndDismiss()
                }
            } else {
                configError = err
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!savingPending) onDismiss() },
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Cloud Backup & Encryption",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Credentials and backup passphrase are encrypted in Android KeyStore and never exported.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )

            CloudProviderSegmentedToggle(
                selected = selectedProvider,
                onSelect = { selectedProviderName = it.name },
            )

            if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("WebDAV Server URL") },
                    placeholder = { Text("https://cloud.example.org/remote.php/dav/files/user") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = remotePath,
                    onValueChange = { remotePath = it },
                    label = { Text("Remote Folder") },
                    placeholder = { Text("agynt-backups") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = passwordState,
                    label = {
                        Text(
                            stringResource(
                                if (state.hasWebdavPassword) R.string.backup_password_label_saved else R.string.backup_password_label,
                            ),
                        )
                    },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showSecrets = !showSecrets },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showSecrets) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedTextField(
                    value = s3EndpointUrl,
                    onValueChange = { s3EndpointUrl = it },
                    label = { Text("Endpoint URL") },
                    placeholder = { Text("https://account.r2.cloudflarestorage.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = s3Bucket,
                        onValueChange = { s3Bucket = it },
                        label = { Text("Bucket") },
                        placeholder = { Text("agynt-backups") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = s3Region,
                        onValueChange = { s3Region = it },
                        label = { Text("Region") },
                        placeholder = { Text("auto") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = s3Prefix,
                    onValueChange = { s3Prefix = it },
                    label = { Text("Key Prefix") },
                    placeholder = { Text("phone-backups/") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = s3AccessKeyState,
                    label = {
                        Text(
                            if (state.hasS3Credentials) {
                                "Access Key ID (blank keeps saved)"
                            } else {
                                "Access Key ID"
                            },
                        )
                    },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = s3SecretKeyState,
                    label = {
                        Text(
                            if (state.hasS3Credentials) {
                                "Secret Access Key (blank keeps saved)"
                            } else {
                                "Secret Access Key"
                            },
                        )
                    },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showSecrets = !showSecrets },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showSecrets) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle Secret Access Key visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedSecureTextField(
                    state = backupPassphraseState,
                    label = {
                        Text(
                            if (state.hasSavedPassphrase) {
                                "Backup Passphrase (blank keeps saved)"
                            } else {
                                "Backup Passphrase"
                            },
                        )
                    },
                    textObfuscationMode = if (showPassphrase) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showPassphrase = !showPassphrase },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showPassphrase) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle passphrase visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.hasSavedPassphrase) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = colors.signalEmerald,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Saved in KeyStore",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.signalEmerald,
                        )
                    }
                }
            }

            AgyntToggleRow(
                checked = autoSyncEnabled,
                onCheckedChange = {
                    autoSyncEnabled = it
                    if (!it) configError = null
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Scheduled Auto-Sync", style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                    Text(
                        text = when (intervalHours) {
                            12 -> "Every 12 hours"
                            168 -> "Every 7 days"
                            else -> "Every 24 hours"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                }
            }

            if (autoSyncEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(12 to "12h", 24 to "Daily", 168 to "Weekly").forEach { (hours, label) ->
                        FilterChip(
                            selected = intervalHours == hours,
                            onClick = { intervalHours = hours },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            if (state.webdavConnectionStatus == WebDavConnectionStatus.VERIFIED && !state.webdavConnectionMessage.isNullOrBlank()) {
                Text(
                    text = state.webdavConnectionMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalEmerald,
                    modifier = Modifier.statusLiveRegion(),
                )
            } else if (state.webdavConnectionStatus == WebDavConnectionStatus.FAILED && !state.webdavConnectionMessage.isNullOrBlank()) {
                Text(
                    text = state.webdavConnectionMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                    modifier = Modifier.alertLiveRegion(),
                )
            }

            configError?.takeIf { it.isNotBlank() }?.let { errText ->
                Text(
                    text = errText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                    modifier = Modifier.alertLiveRegion(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                            if (serverUrl.isBlank()) {
                                configError = "Enter a WebDAV server URL to test."
                                return@OutlinedButton
                            }
                            if (username.isBlank()) {
                                configError = "Enter a WebDAV username to test."
                                return@OutlinedButton
                            }
                            if (password.isBlank() && !state.hasWebdavPassword) {
                                configError = "Enter a WebDAV password to test connection."
                                return@OutlinedButton
                            }
                            configError = null
                            onTestWebDavConnection(
                                serverUrl.trim(),
                                remotePath.trim(),
                                username.trim(),
                                password.ifBlank { null },
                            )
                        } else {
                            if (s3EndpointUrl.isBlank()) {
                                configError = "Enter an S3 endpoint URL to test."
                                return@OutlinedButton
                            }
                            if (s3Bucket.isBlank()) {
                                configError = "Enter an S3 bucket name to test."
                                return@OutlinedButton
                            }
                            if ((s3AccessKey.isBlank() || s3SecretKey.isBlank()) && !state.hasS3Credentials) {
                                configError = "Enter your S3 Access Key ID and Secret Access Key to test."
                                return@OutlinedButton
                            }
                            configError = null
                            onTestS3Connection(
                                s3EndpointUrl.trim(),
                                s3Bucket.trim(),
                                s3Region.trim(),
                                s3Prefix.trim(),
                                s3AccessKey.ifBlank { null },
                                s3SecretKey.ifBlank { null },
                            )
                        }
                    },
                    enabled = !savingPending && !state.busy,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.webdavConnectionStatus == WebDavConnectionStatus.CHECKING) {
                                R.string.action_testing
                            } else {
                                R.string.action_test
                            },
                        ),
                    )
                }
                Button(
                    onClick = {
                        val hasPassphrase = backupPassphrase.isNotBlank() || state.hasSavedPassphrase
                        if (autoSyncEnabled && !hasPassphrase) {
                            configError = "Enter a backup passphrase to enable scheduled sync."
                            return@Button
                        }
                        if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                            if (serverUrl.isBlank()) {
                                configError = "Enter a WebDAV server URL."
                                return@Button
                            }
                            configError = null
                            closeAfterSave = true
                            targetSaveSeq = state.configSaveSequence
                            savingPending = true
                            onSaveWebDav(
                                serverUrl.trim(),
                                remotePath.trim(),
                                username.trim(),
                                password.ifBlank { null },
                                backupPassphrase.ifBlank { null },
                                autoSyncEnabled,
                                intervalHours,
                            )
                        } else {
                            if (s3EndpointUrl.isBlank()) {
                                configError = "Enter an S3 endpoint URL."
                                return@Button
                            }
                            if (s3Bucket.isBlank()) {
                                configError = "Enter an S3 bucket name."
                                return@Button
                            }
                            configError = null
                            closeAfterSave = true
                            targetSaveSeq = state.configSaveSequence
                            savingPending = true
                            onSaveS3(
                                s3EndpointUrl.trim(),
                                s3Bucket.trim(),
                                s3Region.trim(),
                                s3Prefix.trim(),
                                s3AccessKey.ifBlank { null },
                                s3SecretKey.ifBlank { null },
                                backupPassphrase.ifBlank { null },
                                autoSyncEnabled,
                                intervalHours,
                            )
                        }
                    },
                    enabled = !savingPending && !state.busy,
                    shape = AgyntShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (savingPending) R.string.action_saving else R.string.action_save))
                }
            }

            val hasSavedAnything = state.hasSavedPassphrase ||
                (selectedProvider == CloudBackupProviderType.WEBDAV && (state.hasWebdavPassword || state.webdavServerUrl.isNotBlank())) ||
                (selectedProvider == CloudBackupProviderType.S3 && (state.hasS3Credentials || state.s3EndpointUrl.isNotBlank()))
            if (hasSavedAnything) {
                HorizontalDivider(color = colors.hairline)
                Text(
                    text = stringResource(R.string.backup_saved_credentials_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
                if (state.hasSavedPassphrase) {
                    OutlinedButton(
                        onClick = { pendingForgetAction = ForgetCredentialAction.BACKUP_PASSPHRASE },
                        enabled = !savingPending && !state.busy,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalAmber, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backup_forget_passphrase_action), color = colors.signalAmber)
                    }
                }
                if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                    if (state.hasWebdavPassword) {
                        OutlinedButton(
                            onClick = { pendingForgetAction = ForgetCredentialAction.WEBDAV_PASSWORD },
                            enabled = !savingPending && !state.busy,
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalAmber, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_forget_webdav_password_action), color = colors.signalAmber)
                        }
                    }
                    if (state.webdavServerUrl.isNotBlank() || state.hasWebdavPassword) {
                        TextButton(
                            onClick = { pendingForgetAction = ForgetCredentialAction.DISCONNECT_WEBDAV },
                            enabled = !savingPending && !state.busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.LinkOff, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_disconnect_webdav_action), color = colors.signalCrimson)
                        }
                    }
                } else {
                    if (state.hasS3Credentials) {
                        OutlinedButton(
                            onClick = { pendingForgetAction = ForgetCredentialAction.S3_KEYS },
                            enabled = !savingPending && !state.busy,
                            shape = AgyntShapes.pill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalAmber, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_forget_s3_keys_action), color = colors.signalAmber)
                        }
                    }
                    if (state.s3EndpointUrl.isNotBlank() || state.hasS3Credentials) {
                        TextButton(
                            onClick = { pendingForgetAction = ForgetCredentialAction.DISCONNECT_S3 },
                            enabled = !savingPending && !state.busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.LinkOff, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_disconnect_s3_action), color = colors.signalCrimson)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    pendingForgetAction?.let { action ->
        val (titleRes, bodyRes, confirmRes) = when (action) {
            ForgetCredentialAction.BACKUP_PASSPHRASE -> Triple(
                R.string.backup_forget_passphrase_title,
                R.string.backup_forget_passphrase_body,
                R.string.backup_forget_passphrase_confirm,
            )
            ForgetCredentialAction.WEBDAV_PASSWORD -> Triple(
                R.string.backup_forget_webdav_password_title,
                R.string.backup_forget_webdav_password_body,
                R.string.backup_forget_webdav_password_confirm,
            )
            ForgetCredentialAction.S3_KEYS -> Triple(
                R.string.backup_forget_s3_keys_title,
                R.string.backup_forget_s3_keys_body,
                R.string.backup_forget_s3_keys_confirm,
            )
            ForgetCredentialAction.DISCONNECT_WEBDAV -> Triple(
                R.string.backup_disconnect_webdav_title,
                R.string.backup_disconnect_webdav_body,
                R.string.backup_disconnect_webdav_confirm,
            )
            ForgetCredentialAction.DISCONNECT_S3 -> Triple(
                R.string.backup_disconnect_s3_title,
                R.string.backup_disconnect_s3_body,
                R.string.backup_disconnect_s3_confirm,
            )
        }
        AlertDialog(
            onDismissRequest = { pendingForgetAction = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(titleRes), color = colors.inkPrimary) },
            text = { Text(stringResource(bodyRes), color = colors.inkSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingForgetAction = null
                        configError = null
                        targetSaveSeq = state.configSaveSequence
                        savingPending = true
                        when (action) {
                            ForgetCredentialAction.BACKUP_PASSPHRASE -> {
                                autoSyncEnabled = false
                                closeAfterSave = false
                                if (selectedProvider == CloudBackupProviderType.S3) {
                                    onSaveS3(
                                        s3EndpointUrl.trim().ifBlank { state.s3EndpointUrl },
                                        s3Bucket.trim().ifBlank { state.s3Bucket },
                                        s3Region.trim().ifBlank { state.s3Region },
                                        s3Prefix.trim(),
                                        null,
                                        null,
                                        "",
                                        false,
                                        intervalHours,
                                    )
                                } else {
                                    onSaveWebDav(
                                        serverUrl.trim().ifBlank { state.webdavServerUrl },
                                        remotePath.trim().ifBlank { state.webdavRemotePath },
                                        username.trim().ifBlank { state.webdavUsername },
                                        null,
                                        "",
                                        false,
                                        intervalHours,
                                    )
                                }
                            }
                            ForgetCredentialAction.WEBDAV_PASSWORD -> {
                                autoSyncEnabled = false
                                closeAfterSave = false
                                onSaveWebDav(
                                    serverUrl.trim().ifBlank { state.webdavServerUrl },
                                    remotePath.trim().ifBlank { state.webdavRemotePath },
                                    username.trim().ifBlank { state.webdavUsername },
                                    "",
                                    null,
                                    false,
                                    intervalHours,
                                )
                            }
                            ForgetCredentialAction.S3_KEYS -> {
                                autoSyncEnabled = false
                                closeAfterSave = false
                                onSaveS3(
                                    s3EndpointUrl.trim().ifBlank { state.s3EndpointUrl },
                                    s3Bucket.trim().ifBlank { state.s3Bucket },
                                    s3Region.trim().ifBlank { state.s3Region },
                                    s3Prefix.trim(),
                                    "",
                                    "",
                                    null,
                                    false,
                                    intervalHours,
                                )
                            }
                            ForgetCredentialAction.DISCONNECT_WEBDAV -> {
                                serverUrl = ""
                                remotePath = PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH
                                username = ""
                                autoSyncEnabled = false
                                closeAfterSave = true
                                onSaveWebDav(
                                    "",
                                    PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH,
                                    "",
                                    "",
                                    null,
                                    false,
                                    intervalHours,
                                )
                            }
                            ForgetCredentialAction.DISCONNECT_S3 -> {
                                s3EndpointUrl = ""
                                s3Bucket = ""
                                s3Region = PortablePreferences.DEFAULT_S3_REGION
                                s3Prefix = PortablePreferences.DEFAULT_S3_PREFIX
                                autoSyncEnabled = false
                                closeAfterSave = true
                                onSaveS3(
                                    "",
                                    "",
                                    PortablePreferences.DEFAULT_S3_REGION,
                                    PortablePreferences.DEFAULT_S3_PREFIX,
                                    "",
                                    "",
                                    null,
                                    false,
                                    intervalHours,
                                )
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(confirmRes), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingForgetAction = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RestoreBackupSheet(
    state: BackupUiState,
    onRefreshRemote: () -> Unit,
    onRestoreRemote: (RemoteBackupEntry, String, RestoreMode) -> Unit,
    onRestoreCompleted: () -> Unit,
    onPickLocalFile: (RestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var modeName by rememberSaveable { mutableStateOf(DEFAULT_RESTORE_MODE.name) }
    val mode = RestoreMode.entries.firstOrNull { it.name == modeName } ?: DEFAULT_RESTORE_MODE
    val passphraseState = remember { TextFieldState() }
    val passphrase = passphraseState.text.toString()
    var showPass by rememberSaveable { mutableStateOf(false) }
    var passphraseError by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingConfirmEntry by remember { mutableStateOf<RemoteBackupEntry?>(null) }
    var awaitingRestore by remember { mutableStateOf(false) }
    var targetRestoreSeq by remember { mutableLongStateOf(state.restoreSequence) }

    LaunchedEffect(passphrase) {
        if (passphrase.isNotEmpty()) passphraseError = null
    }

    LaunchedEffect(state.restoreSequence, state.pendingSecurityReview) {
        if (awaitingRestore && state.pendingSecurityReview != null) {
            awaitingRestore = false
            onRestoreCompleted()
        } else if (awaitingRestore && state.restoreSequence > targetRestoreSeq) {
            awaitingRestore = false
            val err = state.restoreError
            if (err == null) {
                onRestoreCompleted()
            } else {
                passphraseError = err
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!state.busy) onDismiss() },
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Restore Workspace",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "A local pre-restore snapshot is automatically saved before any data is modified.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )

            // Mode selector: Merge (safe default) vs Overwrite
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == RestoreMode.MERGE,
                    onClick = { modeName = RestoreMode.MERGE.name },
                    label = { Text(stringResource(R.string.backup_restore_mode_merge)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = mode == RestoreMode.OVERWRITE,
                    onClick = { modeName = RestoreMode.OVERWRITE.name },
                    label = { Text(stringResource(R.string.backup_restore_mode_overwrite)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }

            // Local file import button
            OutlinedButton(
                onClick = { onPickLocalFile(mode) },
                enabled = !state.busy,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Choose local .agyntbak or legacy .zip")
            }

            // Remote Cloud section (WebDAV or S3-Compatible)
            if (state.isCloudBackupConfigured) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (state.backupProvider == CloudBackupProviderType.S3) "S3 Backups" else "WebDAV Backups",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    TextButton(
                        onClick = onRefreshRemote,
                        enabled = !state.remoteBackupsLoading && !state.busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Refresh")
                    }
                }

                OutlinedSecureTextField(
                    state = passphraseState,
                    label = {
                        Text(
                            if (state.hasSavedPassphrase) {
                                "Backup Passphrase (optional if saved)"
                            } else {
                                "Backup Passphrase"
                            },
                        )
                    },
                    isError = !passphraseError.isNullOrBlank(),
                    supportingText = passphraseError?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    textObfuscationMode = if (showPass) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showPass = !showPass },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle passphrase visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.remoteBackupsLoading || (state.busy && awaitingRestore)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else if (!state.remoteBackupsError.isNullOrBlank()) {
                    Text(
                        text = state.remoteBackupsError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalCrimson,
                    )
                } else if (state.remoteBackups.isEmpty()) {
                    Text(
                        text = "No `.agyntbak` files found in remote folder.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.remoteBackups.forEach { entry ->
                            AgyntActionRow(
                                onClick = {
                                    if (passphrase.isBlank() && !state.hasSavedPassphrase) {
                                        passphraseError = "Enter your backup passphrase to restore."
                                        return@AgyntActionRow
                                    }
                                    passphraseError = null
                                    pendingConfirmEntry = entry
                                },
                                enabled = !state.busy,
                                onClickLabel = "Restore ${entry.name}",
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDownload,
                                    contentDescription = null,
                                    tint = colors.signalSky,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${formatArchiveSize(entry.sizeBytes)} · ${formatSnapshotTimestamp(entry.lastModifiedMs)}",
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.inkSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    pendingConfirmEntry?.let { entry ->
        val isOverwrite = mode == RestoreMode.OVERWRITE
        AlertDialog(
            onDismissRequest = { pendingConfirmEntry = null },
            containerColor = colors.stratumRaised,
            title = {
                Text(
                    text = stringResource(
                        if (isOverwrite) R.string.backup_confirm_overwrite_title else R.string.backup_confirm_merge_title,
                    ),
                    color = colors.inkPrimary,
                )
            },
            text = {
                Text(
                    text = buildRemoteRestoreConfirmationCopy(entry, mode),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingConfirmEntry = null
                        targetRestoreSeq = state.restoreSequence
                        awaitingRestore = true
                        onRestoreRemote(entry, passphrase, mode)
                    },
                    shape = AgyntShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isOverwrite) colors.signalCrimson else colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (isOverwrite) R.string.backup_confirm_overwrite_action else R.string.backup_confirm_merge_action,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConfirmEntry = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
internal fun PassphrasePromptDialog(
    title: String,
    description: String,
    confirmLabel: String,
    requireConfirmation: Boolean,
    allowBlank: Boolean = false,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val passphraseState = rememberTextFieldState()
    val confirmPassState = rememberTextFieldState()
    val passphrase = passphraseState.text.toString()
    val confirmPass = confirmPassState.text.toString()
    var showPass by remember { mutableStateOf(false) }

    val mismatch = requireConfirmation && confirmPass.isNotEmpty() && passphrase != confirmPass
    val canConfirm = when {
        allowBlank -> true
        requireConfirmation -> passphrase.isNotBlank() && passphrase == confirmPass
        else -> passphrase.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                OutlinedSecureTextField(
                    state = passphraseState,
                    label = { Text("Passphrase") },
                    textObfuscationMode = if (showPass) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showPass = !showPass },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (requireConfirmation) {
                    OutlinedSecureTextField(
                        state = confirmPassState,
                        label = { Text("Confirm Passphrase") },
                        isError = mismatch,
                        textObfuscationMode = if (showPass) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (mismatch) {
                        Text(
                            text = "Passphrases do not match.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(passphrase) },
                enabled = canConfirm,
                shape = AgyntShapes.pill,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun RollbackSnapshotDialog(
    snapshots: List<SnapshotMetadata>,
    onRollback: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var selectedId by remember(snapshots) { mutableStateOf(snapshots.first().id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rollback to Pre-restore Snapshot") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Select a local safety snapshot to revert your database, memory files, and preferences:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                snapshots.forEach { snap ->
                    val isSelected = snap.id == selectedId
                    AgyntRadioRow(
                        selected = isSelected,
                        onClick = { selectedId = snap.id },
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(if (isSelected) colors.signalSkyDim else colors.stratumRaised),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Restore,
                            contentDescription = null,
                            tint = if (isSelected) colors.signalSky else colors.inkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formatSnapshotTimestamp(snap.createdAtMs),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isSelected) colors.signalSky else colors.inkPrimary,
                            )
                            Text(
                                text = "${snap.reason} · ${formatArchiveSize(snap.sizeBytes)}",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRollback(selectedId) },
                shape = AgyntShapes.pill,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Restore snapshot")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun RestoreSecurityReviewDialog(review: RestoreSecurityReview) {
    val colors = AgyntTheme.colors
    val modeLabel = if (review.mode == RestoreMode.OVERWRITE) "Overwrite" else "Merge"
    AlertDialog(
        onDismissRequest = review.onCancel,
        title = { Text("Review Security Changes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Backup \"${review.sourceLabel}\" ($modeLabel) includes permission changes that widen tool access:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                if (review.addedToolGroups.isNotEmpty()) {
                    Text(
                        text = "• Tool groups to enable (${review.addedToolGroups.size}): ${review.addedToolGroups.joinToString(", ") { it.label }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
                if (review.addedAllowRules.isNotEmpty()) {
                    val ruleLabels = review.addedAllowRules.joinToString(", ") {
                        PhoneToolRegistry.displayNameForTool(it)
                    }
                    Text(
                        text = "• Auto-allow rules to add (${review.addedAllowRules.size}): $ruleLabels",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
                if (review.addedMcpServers.isNotEmpty()) {
                    Text(
                        text = "• External MCP servers to enable (${review.addedMcpServers.size}): ${review.addedMcpServers.joinToString(", ")}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
                if (review.changedEndpoints.isNotEmpty()) {
                    Text(
                        text = "• Sync/push endpoints to change (${review.changedEndpoints.size}): ${review.changedEndpoints.joinToString(", ")}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.signalAmber,
                    )
                }
                Text(
                    text = "Keep your current local security settings unless you trust the source of this backup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = review.onConfirmKeepLocal,
                shape = AgyntShapes.pill,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Keep Local Rules")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = review.onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
                TextButton(
                    onClick = review.onConfirmApplySecurity,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Apply Rules", color = colors.signalAmber)
                }
            }
        },
    )
}

internal fun formatRelativeSyncAge(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return "never"
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}

internal fun formatSnapshotTimestamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return "Unknown time"
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
    val sameDay = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) {
        "Today ${SimpleDateFormat("HH:mm", Locale.US).format(Date(timestampMs))}"
    } else {
        SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(timestampMs))
    }
}

internal fun formatArchiveSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
