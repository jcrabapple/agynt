package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.ssh.ProbeLegState
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

data class HostDraftRequest(
    val hostId: String?,
    val label: String,
    val hostname: String,
    val port: Int,
    val username: String,
    val authType: String,
    val defaultWorkspace: String,
    val generatedKeypair: GeneratedSshKeypair?,
    val importedPrivateKeyPem: String?,
    val importedPassphrase: String?,
    val shareMemoryByDefault: Boolean = true,
    val acceptFingerprint: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProjectsScreen(
    hosts: List<RemoteHostRecord>,
    pinnedProjects: List<PinnedProjectRecord>,
    projectConversations: List<ConversationRecord>,
    probeInProgress: Boolean,
    probeProgress: SshProbeProgress,
    lastProbeResult: SshProbeResult?,
    pendingTofuFingerprint: Pair<String, String>?, // (sha256, keyType)
    browsingHost: RemoteHostRecord?,
    browsingPath: String,
    browsingEntries: List<RemoteDirEntry>,
    browsingLoading: Boolean,
    browsingError: String?,
    statusMessage: String?,
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSaveHost: (HostDraftRequest) -> Unit,
    onConfirmTofuAndSave: (HostDraftRequest, String) -> Unit,
    onDismissTofu: () -> Unit,
    onClearProbeState: () -> Unit,
    onReverifyHost: (RemoteHostRecord) -> Unit,
    onDeleteHost: (RemoteHostRecord) -> Unit,
    onStartHostChat: (RemoteHostRecord, String, RemoteAttachMode) -> Unit,
    onStartCloudChat: (String?) -> Unit,
    onPinCloudProject: (String, String) -> Unit,
    onOpenPinnedProject: (PinnedProjectRecord) -> Unit,
    onDeletePinnedProject: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenFolderBrowser: (RemoteHostRecord, String) -> Unit,
    onNavigateFolder: (String) -> Unit,
    onCloseFolderBrowser: () -> Unit,
    onPinAndOpenFolder: (RemoteHostRecord, String, String) -> Unit,
    onClearStatusMessage: () -> Unit,
    cloudShareMemoryByDefault: Boolean = true,
    onSetHostShareMemoryDefault: (String, Boolean) -> Unit = { _, _ -> },
    onSetCloudShareMemoryDefault: (Boolean) -> Unit = {},
) {
    val colors = AgyntTheme.colors
    var showAddHostSheet by remember { mutableStateOf(false) }
    var editingHost by remember { mutableStateOf<RemoteHostRecord?>(null) }
    var showPinCloudSheet by remember { mutableStateOf(false) }
    var cloudLabelDraft by remember { mutableStateOf("") }
    var cloudProjectDraft by remember { mutableStateOf("") }
    var pendingDraft by remember { mutableStateOf<HostDraftRequest?>(null) }
    var deleteHostTarget by remember { mutableStateOf<RemoteHostRecord?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Projects",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Remote SSH and cloud coding workspaces",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
                Button(
                    onClick = {
                        onClearProbeState()
                        editingHost = null
                        showAddHostSheet = true
                    },
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Host", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            item(key = "status") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.signalSkyDim)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalSky,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearStatusMessage) { Text("OK", color = colors.signalSky) }
                }
            }
        }

        // Remote Hosts
        item(key = "hosts_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Remote Hosts",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
                if (hosts.isEmpty()) {
                    Text(
                        text = "Connect any Linux or macOS machine over SSH (OpenSSH or Tailscale SSH). No extra server setup needed.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else {
                    hosts.forEach { host ->
                        RemoteHostCard(
                            host = host,
                            onBrowse = { onOpenFolderBrowser(host, host.defaultWorkspace) },
                            onNewChat = { onStartHostChat(host, host.defaultWorkspace, RemoteAttachMode.ACP_DIRECT) },
                            onEdit = {
                                onClearProbeState()
                                editingHost = host
                                showAddHostSheet = true
                            },
                            onReverify = { onReverifyHost(host) },
                            onDelete = { deleteHostTarget = host },
                            onToggleShareMemory = { enabled ->
                                onSetHostShareMemoryDefault(host.hostId, enabled)
                            },
                        )
                    }
                }
            }
        }

        // Cloud Agents
        item(key = "cloud_card") {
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Rounded.CloudQueue, contentDescription = null, tint = colors.signalViolet, modifier = Modifier.size(20.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Cloud Agents", style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                        Text(
                            "Run Google-hosted cloud repositories without setting up an SSH host.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Share memory brief by default",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Attach redacted USER.md & MEMORY.md on first turn",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = cloudShareMemoryByDefault,
                        onCheckedChange = onSetCloudShareMemoryDefault,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.inkInverse,
                            checkedTrackColor = colors.signalViolet,
                        ),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            cloudLabelDraft = ""
                            cloudProjectDraft = ""
                            showPinCloudSheet = true
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text("Pin Project")
                    }
                    Button(
                        onClick = { onStartCloudChat(null) },
                        shape = AgyntShapes.pill,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalViolet,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text("New Cloud Chat")
                    }
                }
            }
        }

        // Pinned Workspaces
        if (pinnedProjects.isNotEmpty()) {
            item(key = "pinned_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardExpressive)
                        .background(colors.stratumBase)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Pinned Workspaces",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                    )
                    pinnedProjects.forEach { proj ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .clickable { onOpenPinnedProject(proj) }
                                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (proj.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
                                    Icons.Rounded.CloudQueue
                                } else {
                                    Icons.Rounded.PushPin
                                },
                                contentDescription = null,
                                tint = if (proj.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
                                    colors.signalViolet
                                } else {
                                    colors.signalEmerald
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(proj.label, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary)
                                Text(
                                    text = if (proj.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT) {
                                        "Cloud · ${proj.workspacePath.ifBlank { "default" }}"
                                    } else {
                                        proj.workspacePath
                                    },
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onDeletePinnedProject(proj.projectId) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Unpin", tint = colors.inkMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // Recent Project Chats
        if (projectConversations.isNotEmpty()) {
            item(key = "recent_header") {
                Text(
                    text = "Recent Project Chats",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            items(projectConversations, key = { it.conversationId }) { convo ->
                Surface(
                    onClick = { onOpenConversation(convo.conversationId) },
                    shape = AgyntShapes.cardRow,
                    color = colors.stratumBase,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (convo.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                                Icons.Rounded.CloudQueue
                            } else {
                                Icons.Rounded.Terminal
                            },
                            contentDescription = null,
                            tint = if (convo.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                                colors.signalViolet
                            } else {
                                colors.signalEmerald
                            },
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(convo.title, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(convo.workspacePath, style = AgyntTextStyles.monoMicro, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (convo.preview.isNotBlank()) {
                                val previewText = remember(convo.preview, 140) {
                                    AgyntMarkdownParser.toPlainPreview(convo.preview, 140)
                                }
                                Text(
                                    text = previewText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPinCloudSheet) {
        val cloudSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        ModalBottomSheet(
            onDismissRequest = { showPinCloudSheet = false },
            sheetState = cloudSheetState,
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Pin Cloud Project", style = MaterialTheme.typography.titleLarge, color = colors.inkPrimary)
                OutlinedTextField(
                    value = cloudLabelDraft,
                    onValueChange = { cloudLabelDraft = it },
                    label = { Text("Display label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cloudProjectDraft,
                    onValueChange = { cloudProjectDraft = it },
                    label = { Text("Remote project ID or name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onPinCloudProject(cloudLabelDraft, cloudProjectDraft)
                        showPinCloudSheet = false
                    },
                    shape = AgyntShapes.pill,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalViolet,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Save Cloud Project")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showAddHostSheet) {
        AddRemoteHostSheet(
            editingHost = editingHost,
            probeInProgress = probeInProgress,
            probeProgress = probeProgress,
            lastProbeResult = lastProbeResult,
            onGenerateEd25519Key = onGenerateEd25519Key,
            onVerifyAndSave = { draft ->
                pendingDraft = draft
                onVerifyAndSaveHost(draft)
            },
            onDismiss = {
                showAddHostSheet = false
                editingHost = null
                onClearProbeState()
            },
        )
    }

    // Close sheet automatically once all 3 verification steps succeed
    LaunchedEffect(showAddHostSheet, lastProbeResult?.allOk, probeInProgress) {
        if (showAddHostSheet && lastProbeResult?.allOk == true && !probeInProgress) {
            showAddHostSheet = false
            editingHost = null
            pendingDraft = null
            onClearProbeState()
        }
    }

    if (pendingTofuFingerprint != null && pendingDraft != null) {
        val (fp, keyType) = pendingTofuFingerprint
        val draft = pendingDraft!!
        AlertDialog(
            onDismissRequest = onDismissTofu,
            containerColor = colors.stratumRaised,
            title = { Text("Trust SSH host key?", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "First time connecting to ${draft.username}@${draft.hostname}:${draft.port}. Verify this SHA-256 fingerprint before pinning it:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .padding(10.dp),
                    ) {
                        Text("$keyType\n$fp", style = AgyntTextStyles.monoMicro, color = colors.signalAmber)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onConfirmTofuAndSave(draft, fp) }) {
                    Text("Trust & Verify", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTofu) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (browsingHost != null) {
        RemoteFolderPickerSheet(
            host = browsingHost,
            currentPath = browsingPath,
            entries = browsingEntries,
            isLoading = browsingLoading,
            errorMessage = browsingError,
            onNavigate = onNavigateFolder,
            onPinAndOpen = { path ->
                val label = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
                onPinAndOpenFolder(browsingHost, label, path)
            },
            onDismiss = onCloseFolderBrowser,
        )
    }

    deleteHostTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteHostTarget = null },
            containerColor = colors.stratumRaised,
            title = { Text("Remove ${target.label}?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Deletes host metadata, pinned workspaces, and any stored SSH key from Agynt's encrypted vault.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteHost(target)
                        deleteHostTarget = null
                    },
                ) {
                    Text("Remove", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteHostTarget = null }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun RemoteHostCard(
    host: RemoteHostRecord,
    onBrowse: () -> Unit,
    onNewChat: () -> Unit,
    onEdit: () -> Unit,
    onReverify: () -> Unit,
    onDelete: () -> Unit,
    onToggleShareMemory: (Boolean) -> Unit = {},
) {
    val colors = AgyntTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    val authLabel = when (host.authType) {
        RemoteHostRecord.AUTH_TAILSCALE_SSH -> "Tailscale SSH"
        RemoteHostRecord.AUTH_ED25519_GENERATED -> "Ed25519"
        else -> "Imported Key"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(AgyntShapes.iconBox)
                    .background(colors.signalEmeraldDim),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Computer, contentDescription = null, tint = colors.signalEmerald, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(host.label, style = MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                Text(
                    "${host.username}@${host.hostname}:${host.port} · $authLabel",
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                host.agyVersion?.let {
                    Text("Assistant $it", style = AgyntTextStyles.monoMicro, color = colors.signalEmerald)
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Host options", tint = colors.inkMuted)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = colors.stratumElevated) {
                    DropdownMenuItem(
                        text = { Text("Edit") },
                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        onClick = { menuOpen = false; onEdit() },
                    )
                    DropdownMenuItem(
                        text = { Text("Re-verify") },
                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                        onClick = { menuOpen = false; onReverify() },
                    )
                    DropdownMenuItem(
                        text = { Text("Remove", color = colors.signalCrimson) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumBase)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Share memory brief",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = if (host.shareMemoryByDefault) "Attached on first turn" else "Off by default for this host",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }
            Switch(
                checked = host.shareMemoryByDefault,
                onCheckedChange = onToggleShareMemory,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.inkInverse,
                    checkedTrackColor = colors.signalSky,
                ),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onBrowse,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Browse")
            }
            Button(
                onClick = onNewChat,
                shape = AgyntShapes.pill,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.signalEmerald, contentColor = colors.inkInverse),
            ) {
                Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Code")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AddRemoteHostSheet(
    editingHost: RemoteHostRecord? = null,
    probeInProgress: Boolean,
    probeProgress: SshProbeProgress = SshProbeProgress(),
    lastProbeResult: SshProbeResult?,
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSave: (HostDraftRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var label by remember(editingHost?.hostId) { mutableStateOf(editingHost?.label ?: "") }
    var hostname by remember(editingHost?.hostId) { mutableStateOf(editingHost?.hostname ?: "") }
    var portStr by remember(editingHost?.hostId) { mutableStateOf((editingHost?.port ?: 22).toString()) }
    var username by remember(editingHost?.hostId) { mutableStateOf(editingHost?.username ?: "") }
    var defaultWorkspace by remember(editingHost?.hostId) { mutableStateOf(editingHost?.defaultWorkspace ?: "~") }
    var authType by remember(editingHost?.hostId) {
        mutableStateOf(editingHost?.authType ?: RemoteHostRecord.AUTH_ED25519_GENERATED)
    }
    var shareMemoryByDefault by remember(editingHost?.hostId) {
        mutableStateOf(editingHost?.shareMemoryByDefault ?: true)
    }
    var generatedKp by remember(editingHost?.hostId) { mutableStateOf<GeneratedSshKeypair?>(null) }
    var importedPem by remember(editingHost?.hostId) { mutableStateOf("") }
    var importedPass by remember(editingHost?.hostId) { mutableStateOf("") }
    var copiedKey by remember { mutableStateOf(false) }
    var copiedCmd by remember { mutableStateOf(false) }
    var showProbeDetails by remember(lastProbeResult) { mutableStateOf(false) }

    LaunchedEffect(copiedKey) {
        if (copiedKey) {
            delay(2000L)
            copiedKey = false
        }
    }
    LaunchedEffect(copiedCmd) {
        if (copiedCmd) {
            delay(2000L)
            copiedCmd = false
        }
    }

    val hasReusableVaultKey = editingHost?.vaultKeyRef != null && authType == editingHost.authType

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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (editingHost != null) "Edit Remote Host" else "Add Remote Host",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )
            OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Label (e.g. Workstation)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(value = hostname, onValueChange = { hostname = it }, label = { Text("Hostname or IP") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = portStr, onValueChange = { portStr = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(88.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = defaultWorkspace, onValueChange = { defaultWorkspace = it }, label = { Text("Default dir") }, singleLine = true, modifier = Modifier.weight(1f))
            }

            Text("Authentication", style = MaterialTheme.typography.labelLarge, color = colors.inkSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = authType == RemoteHostRecord.AUTH_ED25519_GENERATED,
                    onClick = { authType = RemoteHostRecord.AUTH_ED25519_GENERATED },
                    label = { Text("Ed25519", maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = authType == RemoteHostRecord.AUTH_IMPORTED_KEY,
                    onClick = { authType = RemoteHostRecord.AUTH_IMPORTED_KEY },
                    label = { Text("Import Key", maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = authType == RemoteHostRecord.AUTH_TAILSCALE_SSH,
                    onClick = { authType = RemoteHostRecord.AUTH_TAILSCALE_SSH },
                    label = { Text("Tailscale", maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }

            when (authType) {
                RemoteHostRecord.AUTH_ED25519_GENERATED -> {
                    if (hasReusableVaultKey && generatedKp == null) {
                        Text(
                            text = "Using saved SSH key. Generate a new keypair only if you want to replace it.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkSecondary,
                        )
                    }
                    if (generatedKp == null) {
                        OutlinedButton(
                            onClick = { generatedKp = onGenerateEd25519Key() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (hasReusableVaultKey) "Replace Ed25519 Keypair" else "Generate Ed25519 Keypair")
                        }
                    } else {
                        val kp = generatedKp!!
                        val oneLiner = "mkdir -p ~/.ssh && echo '${kp.publicKeyOpenSsh}' >> ~/.ssh/authorized_keys"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Add this public key to ~/.ssh/authorized_keys on the host:", style = MaterialTheme.typography.labelSmall, color = colors.inkSecondary)
                            Text(kp.publicKeyOpenSsh, style = AgyntTextStyles.monoMicro, color = colors.inkPrimary)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        copyToClipboard(context, "SSH public key", kp.publicKeyOpenSsh)
                                        copiedKey = true
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = if (copiedKey) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                        contentDescription = null,
                                        tint = if (copiedKey) colors.signalEmerald else colors.signalSky,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (copiedKey) "Copied!" else "Copy key",
                                        color = if (copiedKey) colors.signalEmerald else colors.signalSky,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        copyToClipboard(context, "authorized_keys command", oneLiner)
                                        copiedCmd = true
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    if (copiedCmd) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = colors.signalEmerald,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(
                                        text = if (copiedCmd) "Copied!" else "Copy setup cmd",
                                        color = if (copiedCmd) colors.signalEmerald else colors.signalSky,
                                    )
                                }
                            }
                        }
                    }
                }
                RemoteHostRecord.AUTH_IMPORTED_KEY -> {
                    if (hasReusableVaultKey && importedPem.isBlank()) {
                        Text(
                            text = "Using saved SSH key. Leave blank to keep it, or paste a new key to replace it.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkSecondary,
                        )
                    }
                    OutlinedTextField(
                        value = importedPem,
                        onValueChange = { importedPem = it },
                        label = { Text("Private key PEM / OpenSSH") },
                        minLines = 4,
                        textStyle = AgyntTextStyles.monoMicro.copy(color = colors.inkPrimary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = importedPass,
                        onValueChange = { importedPass = it },
                        label = { Text("Passphrase (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                RemoteHostRecord.AUTH_TAILSCALE_SSH -> {
                    Text(
                        "Uses Tailscale SSH (passwordless auth over your active Tailscale VPN on Android).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            }

            if (lastProbeResult != null || probeInProgress) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProbeLegRow("1. SSH connection & host verification", probeProgress.leg1)
                    ProbeLegRow("2. Check remote assistant & sign-in", probeProgress.leg2)
                    ProbeLegRow("3. Start session handshake", probeProgress.leg3)
                    if (!lastProbeResult?.errorMessage.isNullOrBlank()) {
                        Text(lastProbeResult.errorMessage, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                    }
                    if (!lastProbeResult?.technicalDetails.isNullOrBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(AgyntShapes.compactRow)
                                .clickable { showProbeDetails = !showProbeDetails }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Technical details",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                            Icon(
                                imageVector = if (showProbeDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = colors.inkMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        AnimatedVisibility(visible = showProbeDetails) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumWell)
                                    .padding(10.dp),
                            ) {
                                Text(
                                    text = lastProbeResult.technicalDetails,
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }

            val canVerify = !probeInProgress &&
                hostname.isNotBlank() &&
                username.isNotBlank() &&
                when (authType) {
                    RemoteHostRecord.AUTH_ED25519_GENERATED -> generatedKp != null || hasReusableVaultKey
                    RemoteHostRecord.AUTH_IMPORTED_KEY -> importedPem.isNotBlank() || hasReusableVaultKey
                    else -> true
                }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Share memory brief by default",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Attach redacted USER.md & MEMORY.md on first turn",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = shareMemoryByDefault,
                    onCheckedChange = { shareMemoryByDefault = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalSky,
                    ),
                )
            }

            Button(
                onClick = {
                    val effectiveLabel = label.trim().ifEmpty { hostname.trim() }
                    onVerifyAndSave(
                        HostDraftRequest(
                            hostId = editingHost?.hostId,
                            label = effectiveLabel,
                            hostname = hostname.trim(),
                            port = portStr.toIntOrNull()?.coerceIn(1, 65535) ?: 22,
                            username = username.trim(),
                            authType = authType,
                            defaultWorkspace = defaultWorkspace.trim().ifEmpty { "~" },
                            generatedKeypair = generatedKp,
                            importedPrivateKeyPem = importedPem.takeIf { it.isNotBlank() },
                            importedPassphrase = importedPass.takeIf { it.isNotBlank() },
                            shareMemoryByDefault = shareMemoryByDefault,
                        ),
                    )
                },
                enabled = canVerify,
                shape = AgyntShapes.pill,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.signalSky, contentColor = colors.inkInverse),
            ) {
                if (probeInProgress) {
                    LoadingIndicator(modifier = Modifier.size(20.dp), color = colors.inkInverse)
                    Spacer(Modifier.width(8.dp))
                    Text("Verifying...")
                } else {
                    Text(if (editingHost != null) "Verify & Update" else "Verify & Save")
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProbeLegRow(label: String, state: ProbeLegState) {
    val colors = AgyntTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state) {
            ProbeLegState.RUNNING -> {
                LoadingIndicator(modifier = Modifier.size(16.dp), color = colors.signalSky)
            }
            ProbeLegState.PASSED -> {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Passed",
                    tint = colors.signalEmerald,
                    modifier = Modifier.size(16.dp),
                )
            }
            ProbeLegState.FAILED -> {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = "Failed",
                    tint = colors.signalCrimson,
                    modifier = Modifier.size(16.dp),
                )
            }
            ProbeLegState.PENDING -> {
                Icon(
                    imageVector = Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = "Pending",
                    tint = colors.inkMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = when (state) {
                ProbeLegState.PASSED -> colors.inkPrimary
                ProbeLegState.RUNNING -> colors.signalSky
                ProbeLegState.FAILED -> colors.signalCrimson
                ProbeLegState.PENDING -> colors.inkSecondary
            },
        )
    }
}

internal fun computeRemoteParentPath(currentPath: String): String {
    val norm = currentPath.trim().trimEnd('/')
    if (norm.isEmpty() || norm == "/" || norm == "~") return "/"
    return norm.substringBeforeLast('/').ifEmpty { "/" }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RemoteFolderPickerSheet(
    host: RemoteHostRecord,
    currentPath: String,
    entries: List<RemoteDirEntry>,
    isLoading: Boolean,
    errorMessage: String?,
    onNavigate: (String) -> Unit,
    onPinAndOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val parentPath = remember(currentPath) { computeRemoteParentPath(currentPath) }
    val canNavigateUp = !isLoading && currentPath.trim().trimEnd('/').let { it.isNotEmpty() && it != "/" }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("${host.label} · Browse", style = MaterialTheme.typography.titleLarge, color = colors.inkPrimary)
            Text(currentPath, style = AgyntTextStyles.monoMicro, color = colors.signalSky)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onNavigate(parentPath) },
                    enabled = canNavigateUp,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Up")
                }
                Button(
                    onClick = { onPinAndOpen(currentPath) },
                    enabled = !isLoading,
                    shape = AgyntShapes.pill,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.signalEmerald, contentColor = colors.inkInverse),
                ) {
                    Text("Pin & Open Chat")
                }
            }
            when {
                isLoading -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LoadingIndicator(modifier = Modifier.size(20.dp), color = colors.signalSky)
                    Text("Loading via SFTP...", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                }
                !errorMessage.isNullOrBlank() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.signalCrimsonDim)
                        .border(1.dp, colors.signalCrimson.copy(alpha = 0.45f), AgyntShapes.compactRow)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = colors.signalCrimson,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = { onNavigate(currentPath) },
                        shape = AgyntShapes.pill,
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalCrimson,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Text("Retry")
                    }
                }
                entries.isEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "This folder is empty.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
                else -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    entries.forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(AgyntShapes.compactRow)
                                .clickable(enabled = entry.isDirectory) { onNavigate(entry.fullPath) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = if (entry.isDirectory) colors.signalSky else colors.inkMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (entry.isDirectory) colors.inkPrimary else colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
