package us.snakepit.agynt.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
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
    val onConfirmKeepLocal: () -> Unit,
    val onConfirmApplySecurity: () -> Unit,
    val onCancel: () -> Unit,
)

data class BackupUiState(
    val summary: WorkspaceBackupSummary = WorkspaceBackupSummary(),
    val webdavServerUrl: String = "",
    val webdavRemotePath: String = PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH,
    val webdavUsername: String = "",
    val hasWebdavPassword: Boolean = false,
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
) {
    val isWebDavConfigured: Boolean
        get() = webdavServerUrl.isNotBlank() && webdavUsername.isNotBlank() && hasWebdavPassword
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
) {
    val colors = AgyntTheme.colors

    var showConfigSheet by remember { mutableStateOf(false) }
    var showRestoreSheet by remember { mutableStateOf(false) }
    var showBackupPassphraseDialog by remember { mutableStateOf(false) }
    var showExportPassphraseDialog by remember { mutableStateOf(false) }
    var pendingExportPassphrase by remember { mutableStateOf("") }
    var pendingLocalRestoreMode by remember { mutableStateOf(RestoreMode.OVERWRITE) }
    var pendingLocalRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showLocalRestorePassphraseDialog by remember { mutableStateOf(false) }
    var showRollbackDialog by remember { mutableStateOf(false) }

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
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.isWebDavConfigured) colors.signalEmerald else colors.inkMuted,
                        ),
                )
                val statusText = when {
                    state.busy && !state.busyLabel.isNullOrBlank() -> state.busyLabel
                    state.isWebDavConfigured && state.lastSyncedAtMs > 0L ->
                        "WebDAV connected · Last synced ${formatRelativeSyncAge(state.lastSyncedAtMs)}"
                    state.isWebDavConfigured -> "WebDAV connected · Ready to sync"
                    else -> "Local backups ready · WebDAV not configured"
                }
                Text(
                    text = statusText,
                    style = AgyntTextStyles.monoMicro,
                    color = if (state.isWebDavConfigured) colors.signalEmerald else colors.inkSecondary,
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
                    modifier = Modifier.weight(1f),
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

        // 2. Compact Raised Row: WebDAV Server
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
                    text = "WebDAV Server",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
                val displayUrl = if (state.webdavServerUrl.isNotBlank()) {
                    "${state.webdavServerUrl.trimEnd('/')}/${state.webdavRemotePath.trim('/')}/"
                } else {
                    "Not configured"
                }
                Text(
                    text = displayUrl,
                    style = AgyntTextStyles.monoMicro,
                    color = if (state.webdavServerUrl.isNotBlank()) colors.inkPrimary else colors.inkMuted,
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
                if (!state.isWebDavConfigured) {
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
                    if (state.isWebDavConfigured) {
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

        if (!state.lastSkippedSecurityNotice.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalAmberDim)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = colors.signalAmber,
                    modifier = Modifier.size(18.dp),
                )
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

    // ── WebDAV & Passphrase Configuration Sheet ─────────────────────────────
    if (showConfigSheet) {
        WebDavConfigSheet(
            state = state,
            onTestConnection = onTestWebDavConnection,
            onSave = { url, path, user, pass, backupPass, autoSync, intervalHours ->
                onSaveWebDavConfig(url, path, user, pass, backupPass, autoSync, intervalHours)
                showConfigSheet = false
            },
            onDismiss = { showConfigSheet = false },
        )
    }

    // ── Restore Sheet (WebDAV remote backups + Local file) ──────────────────
    if (showRestoreSheet) {
        RestoreBackupSheet(
            state = state,
            onRefreshRemote = onRefreshRemoteBackups,
            onRestoreRemote = { entry, passphrase, mode ->
                showRestoreSheet = false
                onRestoreFromWebDav(entry, passphrase, mode)
            },
            onPickLocalFile = { mode ->
                pendingLocalRestoreMode = mode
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebDavConfigSheet(
    state: BackupUiState,
    onTestConnection: (String, String, String, String?) -> Unit,
    onSave: (String, String, String, String?, String?, Boolean, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var serverUrl by remember(state.webdavServerUrl) { mutableStateOf(state.webdavServerUrl) }
    var remotePath by remember(state.webdavRemotePath) { mutableStateOf(state.webdavRemotePath) }
    var username by remember(state.webdavUsername) { mutableStateOf(state.webdavUsername) }
    val passwordState = rememberTextFieldState()
    val backupPassphraseState = rememberTextFieldState()
    val password = passwordState.text.toString()
    val backupPassphrase = backupPassphraseState.text.toString()
    var autoSyncEnabled by remember(state.webdavAutoSyncEnabled) { mutableStateOf(state.webdavAutoSyncEnabled) }
    var intervalHours by remember(state.webdavSyncIntervalHours) { mutableIntStateOf(state.webdavSyncIntervalHours) }
    var showSecrets by remember { mutableStateOf(false) }
    var configError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(backupPassphrase) {
        if (backupPassphrase.isNotEmpty()) configError = null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                text = "WebDAV & Encryption Setup",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )
            Text(
                text = "Credentials and saved backup passphrase are encrypted in Android KeyStore and never exported.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )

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
                    Text(if (state.hasWebdavPassword) "Password / App Token (leave blank to keep)" else "Password / App Token")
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
            OutlinedSecureTextField(
                state = backupPassphraseState,
                label = {
                    Text(
                        if (state.hasSavedPassphrase) {
                            "Backup Passphrase (leave blank to keep)"
                        } else {
                            "Backup Passphrase (for 1-tap & scheduled backup)"
                        },
                    )
                },
                textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Scheduled Background Sync", style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                    Text(
                        text = "Automatically upload an encrypted backup periodically",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkMuted,
                    )
                }
                Switch(
                    checked = autoSyncEnabled,
                    onCheckedChange = {
                        autoSyncEnabled = it
                        if (!it) configError = null
                    },
                )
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

            if (!configError.isNullOrBlank()) {
                Text(
                    text = configError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onTestConnection(
                            serverUrl.trim(),
                            remotePath.trim(),
                            username.trim(),
                            password.ifBlank { null },
                        )
                    },
                    enabled = serverUrl.isNotBlank() && username.isNotBlank() && (password.isNotBlank() || state.hasWebdavPassword),
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Test")
                }
                Button(
                    onClick = {
                        val hasPassphrase = backupPassphrase.isNotBlank() || state.hasSavedPassphrase
                        if (autoSyncEnabled && !hasPassphrase) {
                            configError = "Enter a backup passphrase to enable scheduled sync."
                            return@Button
                        }
                        onSave(
                            serverUrl.trim(),
                            remotePath.trim(),
                            username.trim(),
                            password.ifBlank { null },
                            backupPassphrase.ifBlank { null },
                            autoSyncEnabled,
                            intervalHours,
                        )
                    },
                    enabled = serverUrl.isNotBlank(),
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Save")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RestoreBackupSheet(
    state: BackupUiState,
    onRefreshRemote: () -> Unit,
    onRestoreRemote: (RemoteBackupEntry, String, RestoreMode) -> Unit,
    onPickLocalFile: (RestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var mode by remember { mutableStateOf(RestoreMode.OVERWRITE) }
    val passphraseState = rememberTextFieldState()
    val passphrase = passphraseState.text.toString()
    var showPass by remember { mutableStateOf(false) }
    var passphraseError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(passphrase) {
        if (passphrase.isNotEmpty()) passphraseError = null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            )
            Text(
                text = "A local pre-restore snapshot is automatically saved before any data is modified.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )

            // Mode selector: Overwrite vs Merge
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == RestoreMode.OVERWRITE,
                    onClick = { mode = RestoreMode.OVERWRITE },
                    label = { Text("Overwrite") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = mode == RestoreMode.MERGE,
                    onClick = { mode = RestoreMode.MERGE },
                    label = { Text("Merge (keep newer)") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }

            // Local file import button
            OutlinedButton(
                onClick = { onPickLocalFile(mode) },
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Choose local .agyntbak or legacy .zip")
            }

            // Remote WebDAV section
            if (state.isWebDavConfigured) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "WebDAV Backups",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                    )
                    TextButton(
                        onClick = onRefreshRemote,
                        enabled = !state.remoteBackupsLoading,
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

                if (state.remoteBackupsLoading) {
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
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised)
                                    .clickable {
                                        if (passphrase.isBlank() && !state.hasSavedPassphrase) {
                                            passphraseError = "Enter your backup passphrase to restore."
                                            return@clickable
                                        }
                                        onRestoreRemote(entry, passphrase, mode)
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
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
}

@Composable
private fun PassphrasePromptDialog(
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
                snapshots.forEach { snap ->
                    val isSelected = snap.id == selectedId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(AgyntShapes.compactRow)
                            .background(if (isSelected) colors.signalSkyDim else colors.stratumRaised)
                            .clickable { selectedId = snap.id }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
private fun RestoreSecurityReviewDialog(review: RestoreSecurityReview) {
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
