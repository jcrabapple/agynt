package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.snakepit.agynt.memory.SandboxFileEntry
import us.snakepit.agynt.memory.SandboxFilePreview
import us.snakepit.agynt.memory.SandboxFileType
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

/**
 * Mind -> Memory entry card exposing Sandbox Files browsing and Quick Shell runner.
 */
@Composable
internal fun SandboxFilesEntryCard(
    sandboxState: SandboxBrowserUiState,
    onOpenBrowser: () -> Unit,
    onOpenQuickShell: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val fileCountLabel = when (sandboxState.rootFileCount) {
        0 -> "/root/agynt"
        1 -> "1 file · /root/agynt"
        else -> "${sandboxState.rootFileCount} files · /root/agynt"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(AgyntShapes.iconBox)
                    .background(colors.signalSkyDim)
                    .border(1.dp, colors.signalSky.copy(alpha = 0.35f), AgyntShapes.iconBox),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Sandbox Files",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = fileCountLabel,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Text(
            text = "Browse artifacts, preview CSVs, code, and images, upload or export files, or run quick shell commands in Debian proot.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenBrowser,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Browse", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }

            OutlinedButton(
                onClick = onOpenQuickShell,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = AgyntShapes.pill,
                border = BorderStroke(1.dp, colors.controlOutline),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Quick Shell", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SandboxFileBrowserModalSheet(
    state: SandboxBrowserUiState,
    onDismiss: () -> Unit,
    onNavigateDir: (String) -> Unit,
    onSelectEntry: (SandboxFileEntry) -> Unit,
    onUploadClick: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onExportFile: (SandboxFileEntry) -> Unit,
    onShareFile: (SandboxFileEntry) -> Unit,
    onRenameEntry: (String, String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onOpenQuickShell: () -> Unit,
    onRunQuickShell: (String, Int) -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var filterQuery by rememberSaveable { mutableStateOf("") }
    var dockedCommand by rememberSaveable { mutableStateOf("") }
    var showNewFolderDialog by rememberSaveable { mutableStateOf(false) }
    var newFolderName by rememberSaveable { mutableStateOf("") }
    var renameTargetPath by rememberSaveable { mutableStateOf<String?>(null) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var deleteTargetPath by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTargetName by rememberSaveable { mutableStateOf("") }
    var deleteTargetIsDir by rememberSaveable { mutableStateOf(false) }

    val activeGuestPath = remember(state.currentDir) {
        if (state.currentDir.isBlank()) {
            AgyCliContract.GUEST_WORKSPACE
        } else {
            "${AgyCliContract.GUEST_WORKSPACE}/${state.currentDir}"
        }
    }

    val filteredEntries = remember(state.entries, filterQuery) {
        val q = filterQuery.trim()
        if (q.isEmpty()) {
            state.entries
        } else {
            state.entries.filter { entry ->
                entry.name.contains(q, ignoreCase = true) ||
                    entry.typeLabel.contains(q, ignoreCase = true)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Header: Title + Path + Action chips (Upload, New Folder, Quick Shell)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sandbox Files",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = activeGuestPath,
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                SandboxHeaderButton(
                    icon = Icons.Rounded.Upload,
                    label = "Upload",
                    tint = colors.inkPrimary,
                    onClick = onUploadClick,
                )

                SandboxHeaderButton(
                    icon = Icons.Rounded.Terminal,
                    label = "Quick Shell",
                    tint = colors.signalSky,
                    onClick = onOpenQuickShell,
                )
            }

            // Breadcrumb bar + New Folder + Filter search field
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SandboxBreadcrumbBar(
                        currentDir = state.currentDir,
                        onNavigateDir = {
                            filterQuery = ""
                            onNavigateDir(it)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            newFolderName = ""
                            showNewFolderDialog = true
                        },
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.stratumRaised),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CreateNewFolder,
                            contentDescription = "New folder",
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                AgyntPillSearchField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = "Filter workspace files...",
                    containerColor = colors.stratumWell,
                    clearContentDescription = "Clear workspace filter",
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider(color = colors.hairline)

            // Error banner if directory listing failed (e.g. symlink traversal)
            if (!state.errorMessage.isNullOrBlank()) {
                SandboxErrorBanner(
                    message = state.errorMessage,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            // Main scrollable workspace entries list
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when {
                    state.isLoading && state.entries.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = colors.signalSky)
                        }
                    }
                    filteredEntries.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = colors.inkMuted,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = if (filterQuery.isNotBlank()) {
                                    "No files match \"$filterQuery\"."
                                } else {
                                    "This folder is empty."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(
                                items = filteredEntries,
                                key = { it.relativePath },
                            ) { entry ->
                                val isSelected = !entry.isDirectory && state.selectedFilePath == entry.relativePath
                                SandboxEntryRow(
                                    entry = entry,
                                    isSelected = isSelected,
                                    preview = if (isSelected) state.filePreview else null,
                                    previewLoading = isSelected && state.previewLoading,
                                    previewError = if (isSelected) state.previewError else null,
                                    onClick = { onSelectEntry(entry) },
                                    onExport = { onExportFile(entry) },
                                    onShare = { onShareFile(entry) },
                                    onCopyText = { text -> copyTextToClipboard(context, entry.name, text) },
                                    onRename = {
                                        renameTargetPath = entry.relativePath
                                        renameDraft = entry.name
                                    },
                                    onDelete = {
                                        deleteTargetPath = entry.relativePath
                                        deleteTargetName = entry.name
                                        deleteTargetIsDir = entry.isDirectory
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Docked Quick Shell bar (matches approved Obsidian mockup)
            DockedQuickShellBar(
                command = dockedCommand,
                onCommandChange = { dockedCommand = it },
                shellRunning = state.shellRunning,
                lastResult = state.lastShellResult,
                onRun = {
                    val cmd = dockedCommand.trim()
                    if (cmd.isNotEmpty()) {
                        onRunQuickShell(cmd, state.shellTimeoutSeconds)
                    }
                },
                onExpandShell = onOpenQuickShell,
            )
        }
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            containerColor = colors.stratumRaised,
            title = { Text("New Folder", color = colors.inkPrimary) },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newFolderName.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreateFolder(trimmed)
                            showNewFolderDialog = false
                        }
                    },
                    enabled = newFolderName.trim().isNotEmpty(),
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    renameTargetPath?.let { targetPath ->
        AlertDialog(
            onDismissRequest = { renameTargetPath = null },
            containerColor = colors.stratumRaised,
            title = { Text("Rename Entry", color = colors.inkPrimary) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = renameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameEntry(targetPath, trimmed)
                            renameTargetPath = null
                        }
                    },
                    enabled = renameDraft.trim().isNotEmpty(),
                ) {
                    Text("Rename")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetPath = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    deleteTargetPath?.let { targetPath ->
        AlertDialog(
            onDismissRequest = { deleteTargetPath = null },
            containerColor = colors.stratumRaised,
            title = { Text("Delete $deleteTargetName?", color = colors.inkPrimary) },
            text = {
                Text(
                    text = if (deleteTargetIsDir) {
                        "This removes the folder \"$deleteTargetName\" and all files inside it from /root/agynt."
                    } else {
                        "Delete \"$deleteTargetName\" from /root/agynt? You can undo file deletions from the snackbar."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteEntry(targetPath)
                        deleteTargetPath = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalCrimson,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetPath = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickShellBottomSheet(
    state: SandboxBrowserUiState,
    onDismiss: () -> Unit,
    onRunCommand: (String, Int) -> Unit,
    onSelectTimeout: (Int) -> Unit,
    onClearOutput: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var commandDraft by rememberSaveable { mutableStateOf(state.lastShellResult?.command.orEmpty()) }
    var copiedFeedback by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1500)
            copiedFeedback = false
        }
    }

    val activeGuestPath = remember(state.currentDir) {
        if (state.currentDir.isBlank()) {
            AgyCliContract.GUEST_WORKSPACE
        } else {
            "${AgyCliContract.GUEST_WORKSPACE}/${state.currentDir}"
        }
    }

    val historyChips = remember(state.shellHistory) {
        if (state.shellHistory.isNotEmpty()) {
            state.shellHistory
        } else {
            listOf("ls -la", "pwd", "df -h", "python3 --version")
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Quick Shell",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "cwd: $activeGuestPath",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Configurable timeout selector chips
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(10, 30, 60).forEach { secs ->
                        FilterChip(
                            selected = state.shellTimeoutSeconds == secs,
                            onClick = { onSelectTimeout(secs) },
                            label = {
                                Text(
                                    text = "${secs}s",
                                    style = AgyntTextStyles.monoMicro,
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            // Command input + Run button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = commandDraft,
                    onValueChange = { commandDraft = it },
                    placeholder = {
                        Text(
                            text = "ls -la",
                            style = AgyntTextStyles.monoCode,
                            color = colors.inkMuted,
                        )
                    },
                    prefix = {
                        Text(
                            text = "$ ",
                            style = AgyntTextStyles.monoCode,
                            color = colors.signalSky,
                        )
                    },
                    textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (!state.shellRunning && commandDraft.isNotBlank()) {
                                onRunCommand(commandDraft, state.shellTimeoutSeconds)
                            }
                        },
                    ),
                    modifier = Modifier.weight(1f),
                )

                Button(
                    onClick = {
                        if (commandDraft.isNotBlank()) {
                            onRunCommand(commandDraft, state.shellTimeoutSeconds)
                        }
                    },
                    enabled = !state.shellRunning && commandDraft.isNotBlank(),
                    modifier = Modifier.heightIn(min = 52.dp),
                    shape = AgyntShapes.compactRow,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    if (state.shellRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.inkInverse,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Run", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Recent command history chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                historyChips.forEach { cmd ->
                    FilterChip(
                        selected = commandDraft == cmd,
                        onClick = { commandDraft = cmd },
                        label = {
                            Text(
                                text = cmd,
                                style = AgyntTextStyles.monoMicro,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            HorizontalDivider(color = colors.hairline)

            // Output console area
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val result = state.lastShellResult
                if (state.shellRunning) {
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
                            text = "Running in $activeGuestPath (timeout ${state.shellTimeoutSeconds}s)...",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkSecondary,
                        )
                    }
                } else if (result == null) {
                    Text(
                        text = "Run a non-interactive shell command inside /root/agynt. Output is bounded and secret-redacted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                } else {
                    val statusTint = when {
                        result.timedOut -> colors.signalAmber
                        result.exitCode == 0 -> colors.signalEmerald
                        else -> colors.signalCrimson
                    }
                    val statusLabel = when {
                        result.timedOut -> "timed out"
                        else -> "exit ${result.exitCode}"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$statusLabel · ${result.durationMs}ms",
                            style = AgyntTextStyles.monoMicro,
                            color = statusTint,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    val combined = buildString {
                                        if (result.stdout.isNotBlank()) append(result.stdout)
                                        if (result.stderr.isNotBlank()) {
                                            if (isNotEmpty()) append("\n")
                                            append(result.stderr)
                                        }
                                    }
                                    copyTextToClipboard(context, "shell output", combined)
                                    copiedFeedback = true
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedFeedback) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (copiedFeedback) "Copied" else "Copy")
                            }
                            TextButton(
                                onClick = onClearOutput,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Clear")
                            }
                        }
                    }

                    HorizontalDivider(color = colors.hairline)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (result.stdout.isNotBlank()) {
                            Text(
                                text = result.stdout.trimEnd(),
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkPrimary,
                            )
                        }
                        if (result.stderr.isNotBlank()) {
                            Text(
                                text = "stderr",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.signalCrimson,
                            )
                            Text(
                                text = result.stderr.trimEnd(),
                                style = AgyntTextStyles.monoCode,
                                color = colors.signalCrimson,
                            )
                        }
                        if (result.stdout.isBlank() && result.stderr.isBlank()) {
                            Text(
                                text = "(no output)",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkMuted,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SandboxHeaderButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.iconBox)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.iconBox)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
private fun SandboxBreadcrumbBar(
    currentDir: String,
    onNavigateDir: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val subSegments = remember(currentDir) {
        currentDir.split('/').filter { it.isNotBlank() }
    }

    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BreadcrumbChip(
            label = "root",
            isActive = false,
            onClick = { onNavigateDir("") },
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = colors.inkMuted,
            modifier = Modifier.size(14.dp),
        )
        BreadcrumbChip(
            label = "agynt",
            isActive = subSegments.isEmpty(),
            onClick = { onNavigateDir("") },
        )
        subSegments.forEachIndexed { idx, segment ->
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.inkMuted,
                modifier = Modifier.size(14.dp),
            )
            val targetPath = subSegments.take(idx + 1).joinToString("/")
            BreadcrumbChip(
                label = segment,
                isActive = idx == subSegments.lastIndex,
                onClick = { onNavigateDir(targetPath) },
            )
        }
    }
}

@Composable
private fun BreadcrumbChip(
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val bg = if (isActive) colors.signalSkyDim else colors.stratumRaised
    val border = if (isActive) colors.signalSky.copy(alpha = 0.6f) else colors.hairline
    val textColor = if (isActive) colors.signalSky else colors.inkSecondary

    Box(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = AgyntTextStyles.monoMicro,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun SandboxEntryRow(
    entry: SandboxFileEntry,
    isSelected: Boolean,
    preview: SandboxFilePreview?,
    previewLoading: Boolean,
    previewError: String?,
    onClick: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onCopyText: (String) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }
    val borderColor = if (isSelected) colors.signalSky else colors.hairline
    val headerBg = if (isSelected) colors.signalSkyDim.copy(alpha = 0.35f) else Color.Transparent

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, borderColor, AgyntShapes.compactRow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val (icon, iconTint) = sandboxIconAndTint(entry, colors)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(AgyntShapes.iconBox)
                    .background(if (isSelected) colors.signalSkyDim else colors.stratumElevated)
                    .border(
                        1.dp,
                        if (isSelected) colors.signalSky.copy(alpha = 0.5f) else colors.hairline,
                        AgyntShapes.iconBox,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (entry.isDirectory) "${entry.name}/" else entry.name,
                    style = AgyntTextStyles.monoCode.copy(fontWeight = FontWeight.Medium),
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = if (entry.isDirectory) {
                    val countWord = if (entry.itemCount == 1) "1 item" else "${entry.itemCount} items"
                    "$countWord · ${formatRelativeAge(entry.lastModifiedMs)}"
                } else if (entry.isSymlink) {
                    "Symlink · Blocked outside sandbox"
                } else {
                    "${formatMindBytes(entry.sizeBytes)} · ${entry.typeLabel}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) colors.signalSky else colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            when {
                entry.isProtected -> {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = "Protected core file" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = colors.inkMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                isSelected -> {
                    Icon(
                        imageVector = Icons.Rounded.ExpandLess,
                        contentDescription = "Collapse preview",
                        tint = colors.signalSky,
                        modifier = Modifier.size(22.dp),
                    )
                }
                entry.isDirectory -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "More options for ${entry.name}",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                                    onClick = {
                                        menuExpanded = false
                                        onRename()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete", color = colors.signalCrimson) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onDelete()
                                    },
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                else -> {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "More options for ${entry.name}",
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Export") },
                                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onExport()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onShare()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onRename()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", color = colors.signalCrimson) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.signalCrimson)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
        }

        // Inline expanded preview card
        if (isSelected) {
            HorizontalDivider(color = colors.hairline)
            InlineSandboxFilePreviewPanel(
                entry = entry,
                preview = preview,
                loading = previewLoading,
                error = previewError,
                onExport = onExport,
                onShare = onShare,
                onCopyText = onCopyText,
            )
        }
    }
}

@Composable
private fun InlineSandboxFilePreviewPanel(
    entry: SandboxFileEntry,
    preview: SandboxFilePreview?,
    loading: Boolean,
    error: String?,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onCopyText: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var copied by remember(entry.relativePath) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.stratumWell)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.signalSky,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Loading preview...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            }
            !error.isNullOrBlank() -> {
                SandboxErrorBanner(message = error)
            }
            preview is SandboxFilePreview.Csv -> {
                SandboxCsvTablePreview(preview = preview)
            }
            preview is SandboxFilePreview.Text -> {
                if (preview.fileType == SandboxFileType.MARKDOWN) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.stratumBase)
                            .border(1.dp, colors.hairline, AgyntShapes.iconBox)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        MarkdownContent(markdown = preview.content)
                    }
                } else {
                    val highlighted = remember(preview.content, preview.languageHint, colors) {
                        if (preview.fileType == SandboxFileType.CODE || preview.fileType == SandboxFileType.JSON) {
                            SyntaxHighlighter.highlight(preview.content, preview.languageHint, colors)
                        } else {
                            null
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.stratumBase)
                            .border(1.dp, colors.hairline, AgyntShapes.iconBox)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        if (highlighted != null) {
                            Text(
                                text = highlighted,
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkPrimary,
                            )
                        } else {
                            Text(
                                text = preview.content,
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkPrimary,
                            )
                        }
                    }
                }
            }
            preview is SandboxFilePreview.Image -> {
                val bitmap = remember(preview.bytes) {
                    runCatching {
                        BitmapFactory.decodeByteArray(preview.bytes, 0, preview.bytes.size)?.asImageBitmap()
                    }.getOrNull()
                }
                if (bitmap != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.stratumBase)
                            .border(1.dp, colors.hairline, AgyntShapes.iconBox),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Preview of ${entry.name}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 250.dp)
                                .padding(8.dp),
                        )
                    }
                } else {
                    Text(
                        text = "Unable to decode image preview. Use Export or Share to open externally.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            }
            preview is SandboxFilePreview.TooLarge -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.iconBox)
                        .background(colors.signalAmberDim)
                        .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), AgyntShapes.iconBox)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "File is ${formatMindBytes(preview.sizeBytes)}, which exceeds the ${formatMindBytes(preview.maxPreviewBytes)} inline preview limit. Export or share it directly.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
            preview is SandboxFilePreview.Binary -> {
                Text(
                    text = "Binary file (${formatMindBytes(preview.sizeBytes)} · ${preview.mimeType}). Inline preview is unavailable; export or share it to open in another app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }

        // Action Pill Buttons (Export + Copy/Share)
        val copyableText = when (preview) {
            is SandboxFilePreview.Text -> preview.content
            is SandboxFilePreview.Csv -> preview.rawContent
            else -> null
        }

        if (error.isNullOrBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onExport,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = AgyntShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Export", style = MaterialTheme.typography.labelLarge)
                }

                if (copyableText != null) {
                    OutlinedButton(
                        onClick = {
                            onCopyText(copyableText)
                            copied = true
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = AgyntShapes.pill,
                        border = BorderStroke(1.dp, colors.controlOutline),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (copied) "Copied" else "Copy", style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = AgyntShapes.pill,
                        border = BorderStroke(1.dp, colors.controlOutline),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Share", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun SandboxCsvTablePreview(
    preview: SandboxFilePreview.Csv,
) {
    val colors = AgyntTheme.colors
    if (preview.headers.isEmpty()) {
        Text(
            text = "(empty CSV file)",
            style = AgyntTextStyles.monoMicro,
            color = colors.inkMuted,
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .clip(AgyntShapes.iconBox)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.iconBox)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()),
        ) {
            Column {
                // Header row
                Row(
                    modifier = Modifier
                        .background(colors.stratumRaised)
                        .border(0.5.dp, colors.hairline),
                ) {
                    preview.headers.forEach { header ->
                        Text(
                            text = header,
                            style = AgyntTextStyles.monoMicro.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(116.dp)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
                // Data rows
                preview.rows.forEachIndexed { rowIdx, row ->
                    HorizontalDivider(color = colors.hairline.copy(alpha = 0.7f))
                    Row {
                        row.forEach { cell ->
                            val cellColor = when {
                                cell.startsWith("+") && cell.endsWith("%") -> colors.signalSky
                                cell.startsWith("-") && cell.endsWith("%") -> colors.signalCrimson
                                else -> colors.inkPrimary
                            }
                            Text(
                                text = cell,
                                style = AgyntTextStyles.monoMicro,
                                color = cellColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .width(116.dp)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }
        if (preview.truncatedRows) {
            Text(
                text = "Showing first ${preview.rows.size} of ${preview.totalRows} rows.",
                style = AgyntTextStyles.monoMicro,
                color = colors.inkMuted,
            )
        }
    }
}

@Composable
private fun DockedQuickShellBar(
    command: String,
    onCommandChange: (String) -> Unit,
    shellRunning: Boolean,
    lastResult: QuickShellResult?,
    onRun: () -> Unit,
    onExpandShell: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.stratumRaised)
            .border(width = 1.dp, color = colors.hairline)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = command,
                onValueChange = onCommandChange,
                placeholder = {
                    Text(
                        text = "ls -la",
                        style = AgyntTextStyles.monoCode,
                        color = colors.inkMuted,
                    )
                },
                prefix = {
                    Text(
                        text = "$ ",
                        style = AgyntTextStyles.monoCode,
                        color = colors.signalSky,
                    )
                },
                textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (!shellRunning && command.isNotBlank()) onRun()
                    },
                ),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onRun,
                enabled = !shellRunning && command.isNotBlank(),
                modifier = Modifier.heightIn(min = 52.dp),
                shape = AgyntShapes.iconBox,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                if (shellRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.inkInverse,
                    )
                } else {
                    Text("Run", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        if (lastResult != null) {
            val statusColor = when {
                lastResult.timedOut -> colors.signalAmber
                lastResult.exitCode == 0 -> colors.signalEmerald
                else -> colors.signalCrimson
            }
            val firstLine = lastResult.stdout.lineSequence().firstOrNull { it.isNotBlank() }
                ?: lastResult.stderr.lineSequence().firstOrNull { it.isNotBlank() }
                ?: "(no output)"

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onExpandShell)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (lastResult.timedOut) {
                        "timed out · ${lastResult.durationMs}ms · Tap to inspect"
                    } else {
                        "exit ${lastResult.exitCode} · ${lastResult.durationMs}ms · Tap to expand"
                    },
                    style = AgyntTextStyles.monoMicro,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = firstLine,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SandboxErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.iconBox)
            .background(colors.signalCrimsonDim)
            .border(1.dp, colors.signalCrimson.copy(alpha = 0.5f), AgyntShapes.iconBox)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = colors.signalCrimson,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkPrimary,
        )
    }
}

private fun sandboxIconAndTint(
    entry: SandboxFileEntry,
    colors: AgyntColors,
): Pair<ImageVector, Color> = when {
    entry.isProtected -> Icons.Rounded.Shield to colors.signalAmber
    entry.isDirectory -> Icons.Rounded.Folder to colors.signalSky
    entry.fileType == SandboxFileType.CSV -> Icons.Rounded.TableChart to colors.signalSky
    entry.fileType == SandboxFileType.CODE -> Icons.Rounded.Code to colors.signalViolet
    entry.fileType == SandboxFileType.JSON -> Icons.Rounded.DataObject to colors.signalAmber
    entry.fileType == SandboxFileType.IMAGE -> Icons.Rounded.Image to colors.signalEmerald
    entry.fileType == SandboxFileType.MARKDOWN || entry.fileType == SandboxFileType.TEXT ->
        Icons.Rounded.Description to colors.inkSecondary
    else -> Icons.AutoMirrored.Rounded.InsertDriveFile to colors.inkMuted
}

private fun formatRelativeAge(lastModifiedMs: Long): String {
    if (lastModifiedMs <= 0L) return "Updated"
    val diffSec = ((System.currentTimeMillis() - lastModifiedMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60 -> "Updated just now"
        diffSec < 3600 -> "Updated ${diffSec / 60}m ago"
        diffSec < 86_400 -> "Updated ${diffSec / 3600}h ago"
        else -> "Updated ${diffSec / 86_400}d ago"
    }
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
