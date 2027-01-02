package us.snakepit.agynt.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import us.snakepit.agynt.backup.ExternalImportPlan
import us.snakepit.agynt.backup.ExternalImportResult
import us.snakepit.agynt.backup.ExternalImportSelection
import us.snakepit.agynt.backup.ImportConflictPolicy
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.text.NumberFormat
import java.util.Locale

data class ExternalImportUiState(
    val visible: Boolean = false,
    val analyzing: Boolean = false,
    val importing: Boolean = false,
    val selectedUri: Uri? = null,
    val plan: ExternalImportPlan? = null,
    val result: ExternalImportResult? = null,
    val error: String? = null,
)

private val SUPPORTED_EXTERNAL_APPS = listOf(
    "Chatbox",
    "Cherry Studio",
    "ChatGPT",
    "Claude",
    "OpenClaw",
    "Claude Code",
    "Agynt Backups",
)

@Composable
fun ImportFromOtherAppsWizardDialog(
    state: ExternalImportUiState,
    onSelectFileUri: (Uri) -> Unit,
    onCommitImport: (ExternalImportSelection) -> Unit,
    onOpenNativeBackupRestore: ((Uri) -> Unit)? = null,
    onBackToPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.visible) return

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onSelectFileUri(uri)
        }
    }

    Dialog(
        onDismissRequest = {
            if (!state.analyzing && !state.importing) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !state.analyzing && !state.importing,
            dismissOnClickOutside = false,
        ),
    ) {
        ImportFromOtherAppsWizardContent(
            state = state,
            onPickFile = {
                filePickerLauncher.launch(
                    arrayOf(
                        "application/zip",
                        "application/json",
                        "application/octet-stream",
                        "text/plain",
                        "*/*",
                    ),
                )
            },
            onCommitImport = onCommitImport,
            onOpenNativeBackupRestore = onOpenNativeBackupRestore,
            onBackToPicker = onBackToPicker,
            onDismiss = onDismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportFromOtherAppsWizardContent(
    state: ExternalImportUiState,
    onPickFile: () -> Unit,
    onCommitImport: (ExternalImportSelection) -> Unit,
    onOpenNativeBackupRestore: ((Uri) -> Unit)? = null,
    onBackToPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val plan = state.plan
    val result = state.result

    var selection by remember(plan) {
        mutableStateOf(plan?.defaultSelection() ?: ExternalImportSelection())
    }

    LaunchedEffect(plan) {
        if (plan != null) {
            selection = plan.defaultSelection()
        }
    }

    val subtitleText = when {
        result != null -> "Import Complete"
        plan != null -> "Step 2 of 2 · Review & Import"
        else -> "Step 1 of 2 · Choose Export File"
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.chassisVoid,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // ── Header ──────────────────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumWell)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconButton(
                    onClick = {
                        when {
                            state.analyzing || state.importing -> Unit
                            plan != null && result == null -> onBackToPicker()
                            else -> onDismiss()
                        }
                    },
                    enabled = !state.analyzing && !state.importing,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.stratumBase)
                        .border(1.dp, colors.controlOutline, CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.inkPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Import from Other Apps",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }

            // ── Body ────────────────────────────────────────────────────────
            when {
                state.analyzing -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CircularProgressIndicator(color = colors.signalSky)
                            Text(
                                text = "Inspecting export on-device…",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "Running a read-only dry-run preview. No chats or workspace files are modified yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }

                result != null -> {
                    ImportSummaryStep(
                        result = result,
                        modifier = Modifier.weight(1f),
                        onDone = onDismiss,
                    )
                }

                plan != null -> {
                    ImportReviewStep(
                        plan = plan,
                        selection = selection,
                        importing = state.importing,
                        selectedUri = state.selectedUri,
                        onSelectionChange = { selection = it },
                        onCommitImport = { onCommitImport(selection) },
                        onOpenNativeBackupRestore = onOpenNativeBackupRestore,
                        onCancel = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                }

                else -> {
                    ImportChooseFileStep(
                        error = state.error,
                        onPickFile = onPickFile,
                        onCancel = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportChooseFileStep(
    error: String?,
    onPickFile: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!error.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardExpressive)
                        .background(colors.signalCrimsonDim)
                        .border(1.dp, colors.signalCrimson.copy(alpha = 0.4f), AgyntShapes.cardExpressive)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = colors.signalCrimson,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Could not import file",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.signalCrimson,
                        )
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkPrimary,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Bring your AI workspace into Agynt",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Select a .zip or .json export file. Agynt auto-detects the format and shows a read-only preview before making any changes. Everything stays strictly on-device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SUPPORTED_EXTERNAL_APPS.forEach { appLabel ->
                        Box(
                            modifier = Modifier
                                .clip(AgyntShapes.pill)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.hairline, AgyntShapes.pill)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = appLabel,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chassisVoid)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HorizontalDivider(color = colors.hairline)
            Spacer(Modifier.height(2.dp))
            Button(
                onClick = onPickFile,
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.FileUpload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (error != null) "Choose Another File" else "Select .zip or .json File",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel", color = colors.inkSecondary)
            }
        }
    }
}

@Composable
private fun ImportReviewStep(
    plan: ExternalImportPlan,
    selection: ExternalImportSelection,
    importing: Boolean,
    selectedUri: Uri?,
    onSelectionChange: (ExternalImportSelection) -> Unit,
    onCommitImport: () -> Unit,
    onOpenNativeBackupRestore: ((Uri) -> Unit)?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val availableCategories = plan.availableCategories
    val selectedCount = selection.selectedCount(availableCategories)

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // ── Detection Summary Card ──────────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(AgyntShapes.pill)
                        .background(colors.signalEmeraldDim)
                        .border(1.dp, colors.signalEmerald.copy(alpha = 0.25f), AgyntShapes.pill)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Verified,
                        contentDescription = null,
                        tint = colors.signalEmerald,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Detected · ${plan.sourceBadgeLabel}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalEmerald,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = plan.fileName,
                        style = AgyntTextStyles.monoMicro.copy(fontWeight = FontWeight.Medium),
                        color = colors.inkPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${formatArchiveSize(plan.fileSizeBytes)} · On-device preview",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                    )
                }
            }

            // Native encrypted / full workspace backup handoff
            if (plan.requiresNativeEncryptedRestore || plan.requiresNativeWorkspaceRestore) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardExpressive)
                        .background(colors.stratumBase)
                        .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Native Agynt Backup Detected",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = if (plan.requiresNativeEncryptedRestore) {
                            "This is an encrypted .agyntbak workspace archive. Continue in the native Restore flow to enter your backup passphrase."
                        } else {
                            "This is a native Agynt workspace backup archive. Continue in the native Restore flow to merge or restore the full workspace."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    if (selectedUri != null && onOpenNativeBackupRestore != null) {
                        OutlinedButton(
                            onClick = { onOpenNativeBackupRestore(selectedUri) },
                            shape = AgyntShapes.pill,
                            border = BorderStroke(1.dp, colors.signalSky),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text("Open Native Restore Flow", color = colors.signalSky)
                        }
                    }
                }
            } else {
                // ── What to import section ──────────────────────────────────
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "What to import",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .semantics { heading() },
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.cardExpressive)
                            .background(colors.stratumBase)
                            .border(1.dp, colors.hairline, AgyntShapes.cardExpressive),
                    ) {
                        var renderedAny = false

                        if (plan.conversations.isNotEmpty()) {
                            val threadWord = if (plan.conversations.size == 1) "thread" else "threads"
                            val msgWord = if (plan.totalMessageCount == 1) "message" else "messages"
                            val dupSuffix = if (selection.conflictPolicy == ImportConflictPolicy.SKIP_DUPLICATES &&
                                plan.duplicateConversationCount > 0
                            ) {
                                val dupWord = if (plan.duplicateConversationCount == 1) "duplicate" else "duplicates"
                                " (${plan.duplicateConversationCount} $dupWord skipped)"
                            } else {
                                ""
                            }
                            ImportCategoryRow(
                                icon = Icons.Rounded.Forum,
                                title = "Conversations",
                                subtitle = "${formatImportNumber(plan.conversations.size)} $threadWord · ${formatImportNumber(plan.totalMessageCount)} $msgWord$dupSuffix",
                                checked = selection.importConversations,
                                enabled = !importing,
                                onToggle = { checked ->
                                    onSelectionChange(selection.copy(importConversations = checked))
                                },
                            )
                            renderedAny = true
                        }

                        if (plan.workspaceFiles.isNotEmpty()) {
                            if (renderedAny) HorizontalDivider(color = colors.hairline)
                            val fileLabels = plan.workspaceFiles.map { it.displayName }
                            val subtitle = if (fileLabels.size <= 3) {
                                fileLabels.joinToString(", ")
                            } else {
                                "${fileLabels.take(3).joinToString(", ")} +${fileLabels.size - 3} more"
                            }
                            val warningLabel = if (plan.conflictingCoreFiles.isNotEmpty()) {
                                val filesStr = plan.conflictingCoreFiles.joinToString(", ")
                                if (selection.conflictPolicy == ImportConflictPolicy.SKIP_DUPLICATES) {
                                    "Will merge with existing $filesStr"
                                } else {
                                    "Will save copies alongside existing $filesStr"
                                }
                            } else {
                                null
                            }
                            ImportCategoryRow(
                                icon = Icons.Rounded.AutoAwesome,
                                title = "Personas & Memory",
                                subtitle = subtitle,
                                warningBadge = warningLabel,
                                checked = selection.importPersonasAndMemory,
                                enabled = !importing,
                                onToggle = { checked ->
                                    onSelectionChange(selection.copy(importPersonasAndMemory = checked))
                                },
                            )
                            renderedAny = true
                        }

                        if (plan.skills.isNotEmpty()) {
                            if (renderedAny) HorizontalDivider(color = colors.hairline)
                            val skillWord = if (plan.skills.size == 1) "skill" else "skills"
                            ImportCategoryRow(
                                icon = Icons.Rounded.Extension,
                                title = "Skills",
                                subtitle = "${plan.skills.size} markdown $skillWord ready",
                                checked = selection.importSkills,
                                enabled = !importing,
                                onToggle = { checked ->
                                    onSelectionChange(selection.copy(importSkills = checked))
                                },
                            )
                            renderedAny = true
                        }

                        if (plan.mcpServers.isNotEmpty()) {
                            if (renderedAny) HorizontalDivider(color = colors.hairline)
                            val serverWord = if (plan.mcpServers.size == 1) "server" else "servers"
                            val secretNote = if (plan.mcpSecretCount > 0) {
                                " (secrets stored in Keystore)"
                            } else {
                                " ready"
                            }
                            ImportCategoryRow(
                                icon = Icons.Rounded.Hub,
                                title = "MCP Servers",
                                subtitle = "${plan.mcpServers.size} $serverWord$secretNote",
                                checked = selection.importMcpServers,
                                enabled = !importing,
                                onToggle = { checked ->
                                    onSelectionChange(selection.copy(importMcpServers = checked))
                                },
                            )
                        }
                    }
                }

                // ── Duplicates Segmented Toggle ─────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Duplicates",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                    )
                    Row(
                        modifier = Modifier
                            .clip(AgyntShapes.pill)
                            .background(colors.stratumBase)
                            .border(1.dp, colors.controlOutline, AgyntShapes.pill)
                            .padding(4.dp)
                            .selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ImportConflictPolicy.entries.forEach { policy ->
                            val selected = selection.conflictPolicy == policy
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(AgyntShapes.pill)
                                    .background(if (selected) colors.signalSky else colors.stratumBase)
                                    .selectable(
                                        selected = selected,
                                        enabled = !importing,
                                        role = Role.RadioButton,
                                        onClick = {
                                            onSelectionChange(selection.copy(conflictPolicy = policy))
                                        },
                                    )
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = policy.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) colors.inkInverse else colors.inkSecondary,
                                )
                            }
                        }
                    }
                }

                if (plan.skippedNotices.isNotEmpty() || plan.unsupportedEntries.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Dry-run notes",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkPrimary,
                        )
                        (plan.skippedNotices + plan.unsupportedEntries).take(4).forEach { note ->
                            Text(
                                text = "• $note",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }
            }
        }

        // ── Sticky Footer ───────────────────────────────────────────────────
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chassisVoid),
        ) {
            HorizontalDivider(color = colors.hairline)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!plan.requiresNativeEncryptedRestore && !plan.requiresNativeWorkspaceRestore) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Pre-import rollback snapshot will be saved automatically",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }

                    val catLabel = if (selectedCount == 1) "1 category" else "$selectedCount categories"
                    Button(
                        onClick = onCommitImport,
                        enabled = selectedCount > 0 && !importing,
                        shape = AgyntShapes.pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        if (importing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.inkInverse,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Importing…", style = MaterialTheme.typography.labelLarge)
                        } else {
                            Text(
                                text = "Import Selected ($catLabel)",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                TextButton(
                    onClick = onCancel,
                    enabled = !importing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            }
        }
    }
}

@Composable
private fun ImportCategoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    warningBadge: String? = null,
    checked: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onToggle,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(AgyntShapes.iconBox)
                .background(colors.stratumRaised)
                .border(1.dp, colors.hairline, AgyntShapes.iconBox),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) colors.signalSky else colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = subtitle,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                )
            }
            if (!warningBadge.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(AgyntShapes.iconBox)
                        .background(colors.signalAmberDim)
                        .border(1.dp, colors.signalAmber.copy(alpha = 0.35f), AgyntShapes.iconBox)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.CallMerge,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = warningBadge,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.signalAmber,
                    )
                }
            }
        }

        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.signalSky,
                checkmarkColor = colors.inkInverse,
                uncheckedColor = colors.controlOutline,
            ),
        )
    }
}

@Composable
private fun ImportSummaryStep(
    result: ExternalImportResult,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = colors.signalEmerald,
                        modifier = Modifier.size(24.dp),
                    )
                    Column {
                        Text(
                            text = "Import complete",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = result.detectedSourceLabel,
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalEmerald,
                        )
                    }
                }

                HorizontalDivider(color = colors.hairline)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (result.importedConversations > 0 || result.skippedDuplicateConversations > 0) {
                        Text(
                            text = "• Conversations: ${result.importedConversations} imported (${result.importedMessages} messages)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                    if (result.importedWorkspaceFiles > 0) {
                        val mergedSuffix = if (result.mergedCoreFiles.isNotEmpty()) {
                            " · merged ${result.mergedCoreFiles.joinToString(", ")}"
                        } else {
                            ""
                        }
                        Text(
                            text = "• Personas & Memory: ${result.importedWorkspaceFiles} file(s)$mergedSuffix",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                    if (result.importedSkills > 0) {
                        Text(
                            text = "• Skills: ${result.importedSkills} skill(s) added to Mind",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                    if (result.importedMcpServers > 0) {
                        val secretNote = if (result.storedMcpSecretsCount > 0) {
                            " (${result.storedMcpSecretsCount} secret(s) stored in Keystore)"
                        } else {
                            ""
                        }
                        Text(
                            text = "• MCP Servers: ${result.importedMcpServers} configured$secretNote",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                    if (result.totalImportedCount == 0) {
                        Text(
                            text = "No new items were imported (all matching items were skipped).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }

            if (result.skippedItems.isNotEmpty() || result.unsupportedEntries.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardExpressive)
                        .background(colors.signalAmberDim)
                        .border(1.dp, colors.signalAmber.copy(alpha = 0.35f), AgyntShapes.cardExpressive)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Skipped & Unsupported Items",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.signalAmber,
                    )
                    (result.skippedItems + result.unsupportedEntries).take(8).forEach { line ->
                        Text(
                            text = "• $line",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkPrimary,
                        )
                    }
                }
            }

            if (result.snapshot != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = colors.signalSky,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Pre-import rollback snapshot saved. You can roll back anytime from Backup & Sync.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chassisVoid)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Button(
                onClick = onDone,
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Done", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private fun formatImportNumber(count: Int): String =
    NumberFormat.getIntegerInstance(Locale.US).format(count)
