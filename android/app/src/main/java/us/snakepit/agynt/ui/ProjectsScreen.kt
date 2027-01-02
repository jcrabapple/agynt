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
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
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
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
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
import androidx.compose.material3.OutlinedSecureTextField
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
import java.time.Instant
import kotlinx.coroutines.delay
import us.snakepit.agynt.R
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
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel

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

internal data class HostDraftValidation(
    val hostnameError: String? = null,
    val portError: String? = null,
    val usernameError: String? = null,
    val authError: String? = null,
    val parsedPort: Int? = null,
) {
    val isValid: Boolean
        get() = hostnameError == null &&
            portError == null &&
            usernameError == null &&
            authError == null &&
            parsedPort != null

    val firstError: String?
        get() = hostnameError ?: portError ?: usernameError ?: authError
}

internal fun validateHostDraft(
    hostname: String,
    portStr: String,
    username: String,
    authType: String,
    hasGeneratedKey: Boolean,
    hasImportedPem: Boolean,
    hasReusableVaultKey: Boolean,
): HostDraftValidation {
    val cleanHost = hostname.trim()
    val hostnameError = when {
        cleanHost.isEmpty() -> "Hostname or IP address is required."
        cleanHost.any { it.isWhitespace() } -> "Hostname cannot contain spaces."
        else -> null
    }
    val cleanPort = portStr.trim()
    val parsedPortNum = cleanPort.toIntOrNull()
    val portError = when {
        cleanPort.isEmpty() -> "Port is required (1–65535)."
        parsedPortNum == null || parsedPortNum !in 1..65535 -> "Enter a port between 1 and 65535."
        else -> null
    }
    val cleanUser = username.trim()
    val usernameError = when {
        cleanUser.isEmpty() -> "SSH username is required."
        cleanUser.any { it.isWhitespace() } -> "Username cannot contain spaces."
        else -> null
    }
    val authError = when (authType) {
        RemoteHostRecord.AUTH_ED25519_GENERATED ->
            if (!hasGeneratedKey && !hasReusableVaultKey) "Generate an Ed25519 keypair first." else null
        RemoteHostRecord.AUTH_IMPORTED_KEY ->
            if (!hasImportedPem && !hasReusableVaultKey) "Paste a private key PEM first." else null
        else -> null
    }
    return HostDraftValidation(
        hostnameError = hostnameError,
        portError = portError,
        usernameError = usernameError,
        authError = authError,
        parsedPort = if (portError == null) parsedPortNum else null,
    )
}

internal fun validateCloudProjectDraft(label: String, projectName: String): String? =
    if (label.trim().isEmpty() && projectName.trim().isEmpty()) {
        "Enter a display label or remote project ID."
    } else {
        null
    }

private fun formatHostVerificationAge(iso: String?, nowMs: Long = System.currentTimeMillis()): String {
    if (iso.isNullOrBlank()) return ""
    val ms = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull() ?: return ""
    return formatRelativeSyncAge(ms, nowMs)
}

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
    pendingHostDraft: HostDraftRequest? = null,
    generatedHostKeypair: GeneratedSshKeypair? = null,
    browsingHost: RemoteHostRecord?,
    browsingPath: String,
    browsingEntries: List<RemoteDirEntry>,
    browsingLoading: Boolean,
    browsingError: String?,
    statusMessage: String?,
    noticeSeverity: NoticeSeverity? = null,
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
    runningCloudConversationId: String? = null,
    hostLatenciesMs: Map<String, Long> = emptyMap(),
) {
    val colors = AgyntTheme.colors
    var showAddHostSheet by rememberSaveable { mutableStateOf(false) }
    var editingHostId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingHost = editingHostId?.let { id -> hosts.firstOrNull { it.hostId == id } }
    var showPinCloudSheet by rememberSaveable { mutableStateOf(false) }
    var cloudLabelDraft by rememberSaveable { mutableStateOf("") }
    var cloudProjectDraft by rememberSaveable { mutableStateOf("") }
    var cloudPinError by rememberSaveable { mutableStateOf<String?>(null) }
    var awaitingCloudPin by remember { mutableStateOf(false) }
    var deleteHostTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    val deleteHostTarget = deleteHostTargetId?.let { id -> hosts.firstOrNull { it.hostId == id } }
    var pendingUnpinProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingUnpinProject = pendingUnpinProjectId?.let { id -> pinnedProjects.firstOrNull { it.projectId == id } }

    LaunchedEffect(statusMessage, awaitingCloudPin) {
        val msg = statusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (!awaitingCloudPin) return@LaunchedEffect
        awaitingCloudPin = false
        if (msg.startsWith("Pinned cloud project ")) {
            cloudPinError = null
            showPinCloudSheet = false
        } else {
            cloudPinError = msg
            onClearStatusMessage()
        }
    }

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
                        editingHostId = null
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
                val resolvedSeverity = noticeSeverity ?: ScopedNoticeChannel.inferSeverity(statusMessage)
                AccessibleStatusBanner(
                    severity = resolvedSeverity,
                    containerColor = colors.signalSkyDim,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    trailing = {
                        TextButton(onClick = onClearStatusMessage) { Text("OK", color = colors.signalSky) }
                    },
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalSky,
                    )
                }
            }
        }

        // Remote Hosts
        item(key = "hosts_header") {
            Text(
                text = "Remote Hosts",
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .semantics { heading() },
            )
        }
        if (hosts.isEmpty()) {
            item(key = "hosts_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardExpressive)
                        .background(colors.stratumBase)
                        .padding(16.dp),
                ) {
                    Text(
                        text = "Connect any Linux or macOS machine over SSH (OpenSSH or Tailscale SSH). No extra server setup needed.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                }
            }
        } else {
            items(hosts, key = { "host_${it.hostId}" }) { host ->
                RemoteHostCard(
                    host = host,
                    latencyMs = hostLatenciesMs[host.hostId],
                    onBrowse = { onOpenFolderBrowser(host, host.defaultWorkspace) },
                    onNewChat = { onStartHostChat(host, host.defaultWorkspace, RemoteAttachMode.ACP_DIRECT) },
                    onEdit = {
                        onClearProbeState()
                        editingHostId = host.hostId
                        showAddHostSheet = true
                    },
                    onReverify = { onReverifyHost(host) },
                    onDelete = { deleteHostTargetId = host.hostId },
                    onToggleShareMemory = { enabled ->
                        onSetHostShareMemoryDefault(host.hostId, enabled)
                    },
                )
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.signalVioletDim),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.CloudQueue,
                            contentDescription = null,
                            tint = colors.signalViolet,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Cloud Agents",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            "Run Google-hosted cloud repositories without setting up an SSH host.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }
                AgyntToggleRow(
                    checked = cloudShareMemoryByDefault,
                    onCheckedChange = onSetCloudShareMemoryDefault,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    switchColors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalViolet,
                    ),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Share memory brief",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = if (cloudShareMemoryByDefault) "Attached on first turn (redacted)" else "Off by default for cloud chats",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            cloudLabelDraft = ""
                            cloudProjectDraft = ""
                            cloudPinError = null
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
                        AgyntActionRow(
                            onClick = { onOpenPinnedProject(proj) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised),
                            contentPadding = PaddingValues(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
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
                                onClick = { pendingUnpinProjectId = proj.projectId },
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
        if (projectConversations.isNotEmpty() || hosts.isNotEmpty()) {
            item(key = "recent_header") {
                Column(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Recent Project Chats",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.projects_remote_history_honest_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                }
            }
        }
        if (projectConversations.isNotEmpty()) {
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
                        if (convo.mode == ConversationRecord.MODE_PROJECT_CLOUD &&
                            convo.conversationId == runningCloudConversationId
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(AgyntShapes.pill)
                                    .background(colors.signalVioletDim)
                                    .border(1.dp, colors.signalViolet.copy(alpha = 0.5f), AgyntShapes.pill)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.signalViolet),
                                )
                                Text(
                                    text = "Running",
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.signalViolet,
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
            onDismissRequest = { if (!awaitingCloudPin) showPinCloudSheet = false },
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
                    onValueChange = {
                        cloudLabelDraft = it
                        cloudPinError = null
                    },
                    label = { Text("Display label") },
                    isError = cloudPinError != null && cloudLabelDraft.isBlank() && cloudProjectDraft.isBlank(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cloudProjectDraft,
                    onValueChange = {
                        cloudProjectDraft = it
                        cloudPinError = null
                    },
                    label = { Text("Remote project ID or name (optional)") },
                    isError = cloudPinError != null,
                    supportingText = cloudPinError?.let { err ->
                        { Text(err, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val err = validateCloudProjectDraft(cloudLabelDraft, cloudProjectDraft)
                        if (err != null) {
                            cloudPinError = err
                            return@Button
                        }
                        cloudPinError = null
                        awaitingCloudPin = true
                        onPinCloudProject(cloudLabelDraft, cloudProjectDraft)
                    },
                    enabled = !awaitingCloudPin,
                    shape = AgyntShapes.pill,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalViolet,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text(
                        stringResource(
                            if (awaitingCloudPin) R.string.action_saving else R.string.projects_save_cloud_action,
                        ),
                    )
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
            probeLatencyMs = editingHost?.hostId?.let { hostLatenciesMs[it] },
            generatedKeypair = generatedHostKeypair,
            onGenerateEd25519Key = onGenerateEd25519Key,
            onVerifyAndSave = { draft ->
                onVerifyAndSaveHost(draft)
            },
            onDismiss = {
                showAddHostSheet = false
                editingHostId = null
                onClearProbeState()
            },
        )
    }

    // Close sheet automatically once all 3 verification steps succeed
    LaunchedEffect(showAddHostSheet, lastProbeResult?.allOk, probeInProgress) {
        if (showAddHostSheet && lastProbeResult?.allOk == true && !probeInProgress) {
            showAddHostSheet = false
            editingHostId = null
            onClearProbeState()
        }
    }

    if (pendingTofuFingerprint != null && pendingHostDraft != null) {
        val (fp, keyType) = pendingTofuFingerprint
        val draft = pendingHostDraft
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
            onDismissRequest = { deleteHostTargetId = null },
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
                        deleteHostTargetId = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Remove", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteHostTargetId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    pendingUnpinProject?.let { proj ->
        AlertDialog(
            onDismissRequest = { pendingUnpinProjectId = null },
            containerColor = colors.stratumRaised,
            title = { Text(stringResource(R.string.projects_unpin_title, proj.label), color = colors.inkPrimary) },
            text = {
                Text(
                    stringResource(R.string.projects_unpin_body),
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeletePinnedProject(proj.projectId)
                        pendingUnpinProjectId = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.projects_unpin_action), color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingUnpinProjectId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun RemoteHostCard(
    host: RemoteHostRecord,
    latencyMs: Long? = null,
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
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val isVerified = !host.lastVerifiedAt.isNullOrBlank()
        val verifiedAge = formatHostVerificationAge(host.lastVerifiedAt)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(AgyntShapes.iconBox)
                    .background(if (isVerified) colors.signalEmeraldDim else colors.signalAmberDim),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Computer,
                    contentDescription = null,
                    tint = if (isVerified) colors.signalEmerald else colors.signalAmber,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = host.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (latencyMs != null) {
                        val lowLatency = latencyMs <= 120L
                        Box(
                            modifier = Modifier
                                .clip(AgyntShapes.pill)
                                .background(if (lowLatency) colors.signalEmeraldDim else colors.signalAmberDim)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.projects_latency_ms, latencyMs),
                                style = AgyntTextStyles.monoMicro,
                                color = if (lowLatency) colors.signalEmerald else colors.signalAmber,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Text(
                    "${host.username}@${host.hostname}:${host.port} · $authLabel",
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isVerified) {
                    val verLabel = host.agyVersion?.let {
                        stringResource(R.string.projects_assistant_version, it)
                    } ?: stringResource(R.string.projects_ssh_verified)
                    val verifiedText = if (verifiedAge.isNotBlank()) {
                        stringResource(R.string.projects_ssh_verified_with_age, verLabel, verifiedAge)
                    } else {
                        stringResource(R.string.projects_ssh_verified_no_age, verLabel)
                    }
                    Text(verifiedText, style = AgyntTextStyles.monoMicro, color = colors.signalEmerald)
                } else {
                    Text(stringResource(R.string.projects_ssh_not_verified), style = AgyntTextStyles.monoMicro, color = colors.signalAmber)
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
        AgyntToggleRow(
            checked = host.shareMemoryByDefault,
            onCheckedChange = onToggleShareMemory,
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            switchColors = SwitchDefaults.colors(
                checkedThumbColor = colors.inkInverse,
                checkedTrackColor = colors.signalSky,
            ),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Share memory brief",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = if (host.shareMemoryByDefault) "Attached on first turn (redacted)" else "Off by default for this host",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }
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
    probeLatencyMs: Long? = null,
    generatedKeypair: GeneratedSshKeypair? = null,
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSave: (HostDraftRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val draftKey = editingHost?.hostId ?: "__new__"
    var label by rememberSaveable(draftKey) { mutableStateOf(editingHost?.label ?: "") }
    var hostname by rememberSaveable(draftKey) { mutableStateOf(editingHost?.hostname ?: "") }
    var portStr by rememberSaveable(draftKey) { mutableStateOf((editingHost?.port ?: 22).toString()) }
    var username by rememberSaveable(draftKey) { mutableStateOf(editingHost?.username ?: "") }
    var defaultWorkspace by rememberSaveable(draftKey) { mutableStateOf(editingHost?.defaultWorkspace ?: "~") }
    var authType by rememberSaveable(draftKey) {
        mutableStateOf(editingHost?.authType ?: RemoteHostRecord.AUTH_ED25519_GENERATED)
    }
    var shareMemoryByDefault by rememberSaveable(draftKey) {
        mutableStateOf(editingHost?.shareMemoryByDefault ?: true)
    }
    var localGeneratedKp by remember(draftKey) { mutableStateOf<GeneratedSshKeypair?>(null) }
    val generatedKp = generatedKeypair ?: localGeneratedKp
    val importedPemState = remember(draftKey) { TextFieldState() }
    val importedPem = importedPemState.text.toString()
    var showImportedPem by rememberSaveable(draftKey) { mutableStateOf(false) }
    val importedPassState = remember(draftKey) { TextFieldState() }
    val importedPass = importedPassState.text.toString()
    var showImportedPass by rememberSaveable(draftKey) { mutableStateOf(false) }
    var copiedKey by remember { mutableStateOf(false) }
    var copiedCmd by remember { mutableStateOf(false) }
    var showProbeDetails by remember(lastProbeResult) { mutableStateOf(false) }
    var attemptedSubmit by rememberSaveable(draftKey) { mutableStateOf(false) }
    var hostnameTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var portTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var usernameTouched by rememberSaveable(draftKey) { mutableStateOf(false) }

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
    val validation = remember(
        hostname,
        portStr,
        username,
        authType,
        generatedKp,
        importedPem,
        hasReusableVaultKey,
    ) {
        validateHostDraft(
            hostname = hostname,
            portStr = portStr,
            username = username,
            authType = authType,
            hasGeneratedKey = generatedKp != null,
            hasImportedPem = importedPem.isNotBlank(),
            hasReusableVaultKey = hasReusableVaultKey,
        )
    }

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
            val showHostError = (hostnameTouched || attemptedSubmit) && validation.hostnameError != null
            val showPortError = (portTouched || attemptedSubmit) && validation.portError != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = hostname,
                    onValueChange = {
                        hostname = it
                        hostnameTouched = true
                    },
                    label = { Text(stringResource(R.string.projects_field_hostname)) },
                    isError = showHostError,
                    supportingText = validation.hostnameError?.takeIf { showHostError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = portStr,
                    onValueChange = {
                        portStr = it.filter(Char::isDigit)
                        portTouched = true
                    },
                    label = { Text(stringResource(R.string.projects_field_port)) },
                    isError = showPortError,
                    supportingText = if (showPortError) {
                        { Text(stringResource(R.string.projects_port_range_hint), color = colors.signalCrimson) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.width(96.dp),
                )
            }
            validation.portError?.takeIf { showPortError }?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                )
            }
            val showUserError = (usernameTouched || attemptedSubmit) && validation.usernameError != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        usernameTouched = true
                    },
                    label = { Text(stringResource(R.string.projects_field_username)) },
                    isError = showUserError,
                    supportingText = validation.usernameError?.takeIf { showUserError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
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
                            onClick = { localGeneratedKp = onGenerateEd25519Key() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (hasReusableVaultKey) "Replace Ed25519 Keypair" else "Generate Ed25519 Keypair")
                        }
                    } else {
                        val kp = generatedKp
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
                                        modifier = Modifier.copyFeedbackLiveRegion(
                                            copied = copiedKey,
                                            copiedAnnouncement = "Copied SSH public key",
                                        ),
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
                                        modifier = Modifier.copyFeedbackLiveRegion(
                                            copied = copiedCmd,
                                            copiedAnnouncement = "Copied setup command",
                                        ),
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
                        state = importedPemState,
                        label = { Text("Private key PEM / OpenSSH") },
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 8),
                        outputTransformation = if (showImportedPem) {
                            null
                        } else {
                            OutputTransformation {
                                for (i in 0 until length) {
                                    if (charAt(i) != '\n') replace(i, i + 1, "\u2022")
                                }
                            }
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = { showImportedPem = !showImportedPem },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (showImportedPem) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showImportedPem) "Hide private key" else "Reveal private key",
                                )
                            }
                        },
                        isError = attemptedSubmit && validation.authError != null,
                        supportingText = validation.authError?.takeIf { attemptedSubmit }?.let { msg ->
                            { Text(msg, color = colors.signalCrimson) }
                        },
                        textStyle = AgyntTextStyles.monoMicro.copy(color = colors.inkPrimary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedSecureTextField(
                        state = importedPassState,
                        label = { Text("Passphrase (optional)") },
                        textObfuscationMode = if (showImportedPass) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                        trailingIcon = {
                            IconButton(
                                onClick = { showImportedPass = !showImportedPass },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (showImportedPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showImportedPass) "Hide passphrase" else "Reveal passphrase",
                                )
                            }
                        },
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
                    if (probeLatencyMs != null && lastProbeResult?.leg1Ok == true) {
                        val rttLabel = stringResource(R.string.projects_probe_rtt_label, probeLatencyMs)
                        val debouncedRtt = rememberDebouncedStatusAnnouncement(rawStatus = rttLabel)
                        Text(
                            text = rttLabel,
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalEmerald,
                            modifier = Modifier.statusLiveRegion(announcement = debouncedRtt),
                        )
                    }
                    if (!lastProbeResult?.errorMessage.isNullOrBlank()) {
                        Text(
                            text = lastProbeResult.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                            modifier = Modifier.alertLiveRegion(),
                        )
                    }
                    if (!lastProbeResult?.technicalDetails.isNullOrBlank()) {
                        AgyntActionRow(
                            onClick = { showProbeDetails = !showProbeDetails },
                            stateDescription = agyntExpandedStateDescription(showProbeDetails),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow),
                            contentPadding = PaddingValues(vertical = 4.dp),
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

            if (attemptedSubmit && !validation.isValid) {
                Text(
                    text = validation.firstError.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                )
            }

            AgyntToggleRow(
                checked = shareMemoryByDefault,
                onCheckedChange = { shareMemoryByDefault = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                switchColors = SwitchDefaults.colors(
                    checkedThumbColor = colors.inkInverse,
                    checkedTrackColor = colors.signalSky,
                ),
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
            }

            Button(
                onClick = {
                    attemptedSubmit = true
                    if (!validation.isValid) return@Button
                    val parsedPort = validation.parsedPort ?: return@Button
                    val effectiveLabel = label.trim().ifEmpty { hostname.trim() }
                    onVerifyAndSave(
                        HostDraftRequest(
                            hostId = editingHost?.hostId,
                            label = effectiveLabel,
                            hostname = hostname.trim(),
                            port = parsedPort,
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
                enabled = !probeInProgress,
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
                isLoading -> {
                    val sftpLoadingAnnouncement = rememberDebouncedStatusAnnouncement(
                        rawStatus = "Loading via SFTP...",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(20.dp), color = colors.signalSky)
                        Text(
                            text = "Loading via SFTP...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.statusLiveRegion(announcement = sftpLoadingAnnouncement),
                        )
                    }
                }
                !errorMessage.isNullOrBlank() -> AccessibleStatusBanner(
                    severity = NoticeSeverity.ERROR,
                    containerColor = colors.signalCrimsonDim,
                    borderColor = colors.signalCrimson.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(14.dp),
                    bottomSpacing = 10.dp,
                    leading = {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = colors.signalCrimson,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    bottomContent = {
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
                    },
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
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
                        if (entry.isDirectory) {
                            AgyntActionRow(
                                onClick = { onNavigate(entry.fullPath) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = colors.signalSky,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                                    contentDescription = null,
                                    tint = colors.inkMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = entry.name,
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
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
