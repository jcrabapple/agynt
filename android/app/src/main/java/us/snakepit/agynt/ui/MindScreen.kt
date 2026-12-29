package us.snakepit.agynt.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import android.net.Uri
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset

private val idleOptions = listOf(5 to "5m", 10 to "10m", 30 to "30m", 0 to "Never")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MindScreen(
    bootstrapState: BootstrapState.Ready,
    runtimeAwake: Boolean,
    memoryFiles: List<MemoryFileEntry>,
    memorySearchResults: List<MemorySearchHit>,
    statusMessage: String?,
    bootstrapLogs: List<String>,
    stderrTail: List<String>,
    themePreset: AgyntThemePreset,
    keepaliveEnabled: Boolean,
    idleTimeoutMinutes: Int,
    onSearchMemory: (String) -> Unit,
    onReadMemoryFile: (String) -> String,
    onSaveMemoryFile: (String, String) -> Unit,
    onCreateNote: (String, String) -> Unit,
    onDeleteMemoryFile: (String) -> Unit,
    onExportMemoryZip: (Uri) -> Unit,
    onImportMemoryZip: (Uri) -> Unit,
    onSelectTheme: (AgyntThemePreset) -> Unit,
    onToggleKeepalive: (Boolean) -> Unit,
    onSelectIdleTimeout: (Int) -> Unit,
    onSleepRuntimeNow: () -> Unit,
    onUpdateAgy: () -> Unit,
    onPruneBackups: () -> Unit,
    onCompactConversations: () -> Unit,
    onSignOut: () -> Unit,
    onClearStatusMessage: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var searchQuery by remember { mutableStateOf("") }
    var editingEntry by remember { mutableStateOf<MemoryFileEntry?>(null) }
    var editorText by remember { mutableStateOf("") }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var newNoteTitle by remember { mutableStateOf("") }
    var newNoteBody by remember { mutableStateOf("") }
    var showUpdateConfirm by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) onExportMemoryZip(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportMemoryZip(uri)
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
        }

        if (!statusMessage.isNullOrBlank()) {
            item(key = "status_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.signalSkyDim)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalSky,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearStatusMessage) {
                        Text("OK", color = colors.signalSky)
                    }
                }
            }
        }

        // Memory section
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
                                                editorText = onReadMemoryFile(entry.relativePath)
                                                editingEntry = entry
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
                                        editorText = onReadMemoryFile(entry.relativePath)
                                        editingEntry = entry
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { exportLauncher.launch("agynt-memory.zip") },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export zip")
                    }
                    OutlinedButton(
                        onClick = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import zip")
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
                            text = "Shows an ongoing notification while a turn runs to protect proot from being killed.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                    Switch(
                        checked = keepaliveEnabled,
                        onCheckedChange = onToggleKeepalive,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Idle runtime auto-sleep",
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
                        Text("Sleep Runtime Now")
                    }
                }
            }
        }

        // Runtime & Storage
        item(key = "runtime_storage") {
            val storage = bootstrapState.storage
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Runtime & Storage",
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
                    StorageRow("agy version", bootstrapState.agyVersion)
                    StorageRow("Debian rootfs", formatMb(storage.rootfsBytes))
                    StorageRow("agy binary", formatMb(storage.agyBinaryBytes))
                    StorageRow("Old agy backups", formatMb(storage.oldBackupsBytes))
                    StorageRow("Home & memory", formatMb(storage.homeBytes))
                    StorageRow("Cache", formatMb(storage.cacheBytes))
                    StorageRow("Total", formatMb(storage.totalBytes))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showUpdateConfirm = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Update agy")
                    }
                    OutlinedButton(
                        onClick = onPruneBackups,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Prune")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCompactConversations,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Compact")
                    }
                    OutlinedButton(
                        onClick = onSignOut,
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
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(12.dp),
                        ) {
                            Text(
                                text = (stderrTail + bootstrapLogs.takeLast(15))
                                    .joinToString("\n")
                                    .ifBlank { "No diagnostic logs." },
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }
            }
        }
    }

    editingEntry?.let { entry ->
        ModalBottomSheet(
            onDismissRequest = { editingEntry = null },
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
                        text = entry.relativePath,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (!entry.isCore) {
                        TextButton(
                            onClick = {
                                onDeleteMemoryFile(entry.relativePath)
                                editingEntry = null
                            },
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", color = colors.signalCrimson)
                        }
                    }
                }
                OutlinedTextField(
                    value = editorText,
                    onValueChange = { editorText = it },
                    textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                    minLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onSaveMemoryFile(entry.relativePath, editorText)
                        editingEntry = null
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
                    Text("Save")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showNewNoteDialog) {
        AlertDialog(
            onDismissRequest = { showNewNoteDialog = false },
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
                        showNewNoteDialog = false
                    },
                    enabled = newNoteTitle.isNotBlank(),
                ) {
                    Text("Create", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewNoteDialog = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showUpdateConfirm) {
        AlertDialog(
            onDismissRequest = { showUpdateConfirm = false },
            containerColor = colors.stratumRaised,
            title = { Text("Update Antigravity CLI?", color = colors.inkPrimary) },
            text = {
                Text(
                    "Runs `agy update` inside the on-device Debian runtime, verifies the new binary, and prunes old backup files.",
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUpdateConfirm = false
                        onUpdateAgy()
                    },
                ) {
                    Text("Update", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateConfirm = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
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
