package us.snakepit.agynt.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Upload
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import us.snakepit.agynt.R
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.memory.MemoryConsolidationState
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.SkillBundleFile
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MindMemorySection(
    state: MindMemoryUiState,
    actions: MindMemoryActions,
    enabledToolGroups: Set<PhoneToolGroup>,
    mcpServers: List<McpServerRecord>,
    saveCoordinator: MindSaveCoordinator,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val scope = rememberCoroutineScope()

    var openSkillJob by remember { mutableStateOf<Job?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var skillSearchQuery by rememberSaveable { mutableStateOf("") }
    var editorText by rememberSaveable { mutableStateOf("") }
    var showDiscardMemoryDialog by rememberSaveable { mutableStateOf(false) }
    var showDiscardNewNoteDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateSnippetDialog by rememberSaveable { mutableStateOf(false) }
    var editingSnippetId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingSnippet = editingSnippetId?.let { id -> state.promptSnippets.firstOrNull { it.snippetId == id } }

    var editingSkillSlug by rememberSaveable { mutableStateOf<String?>(null) }
    val editingSkill = editingSkillSlug?.let { slug -> state.skills.firstOrNull { it.slug == slug } }
    var skillEditorText by rememberSaveable { mutableStateOf("") }
    var showNewSkillDialog by rememberSaveable { mutableStateOf(false) }
    var newSkillName by rememberSaveable { mutableStateOf("") }
    var newSkillDescription by rememberSaveable { mutableStateOf("") }
    var newSkillInstructions by rememberSaveable { mutableStateOf("") }
    var showImportSkillSheet by rememberSaveable { mutableStateOf(false) }
    var importSkillSource by rememberSaveable { mutableStateOf("markdown") }
    var importSkillMarkdownDraft by rememberSaveable { mutableStateOf("") }
    var importSkillGitHubUrl by rememberSaveable { mutableStateOf("") }

    var showNewNoteDialog by rememberSaveable { mutableStateOf(false) }
    var newNoteTitle by rememberSaveable { mutableStateOf("") }
    var newNoteBody by rememberSaveable { mutableStateOf("") }

    var showCreatePersonaDialog by rememberSaveable { mutableStateOf(false) }
    var editingPersonaId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingPersona = editingPersonaId?.let { id -> state.personas.firstOrNull { it.personaId == id } }
    var editingPersonaInstructions by rememberSaveable { mutableStateOf("") }
    var openPersonaJob by remember { mutableStateOf<Job?>(null) }

    var pendingDeletePersonaId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeletePersona = pendingDeletePersonaId?.let { id -> state.personas.firstOrNull { it.personaId == id } }
    var pendingDeleteMemoryPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteSkillSlug by rememberSaveable { mutableStateOf<String?>(null) }

    var showSandboxBrowserSheet by rememberSaveable { mutableStateOf(false) }
    var showQuickShellSheet by rememberSaveable { mutableStateOf(false) }
    var pendingExportSandboxPath by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val openMemoryEntry: (MemoryFileEntry) -> Unit = { entry ->
        showDiscardMemoryDialog = false
        saveCoordinator.onClearInlineError()
        actions.onOpenMemoryEditor(entry)
    }

    LaunchedEffect(state.memoryEditorState) {
        when (val editorState = state.memoryEditorState) {
            is MemoryEditorState.Ready -> {
                editorText = editorState.originalContent
            }
            is MemoryEditorState.Loading, is MemoryEditorState.Error -> {
                editorText = ""
            }
            MemoryEditorState.Closed -> {
                editorText = ""
                showDiscardMemoryDialog = false
                saveCoordinator.onClearInlineError()
            }
        }
    }

    LaunchedEffect(saveCoordinator.lastCompletedSave) {
        val completed = saveCoordinator.lastCompletedSave ?: return@LaunchedEffect
        when (completed.kind) {
            PendingMindSave.MEMORY_EDIT -> actions.onCloseMemoryEditor()
            PendingMindSave.NEW_NOTE -> {
                newNoteTitle = ""
                newNoteBody = ""
                showNewNoteDialog = false
            }
            PendingMindSave.SKILL_EDIT -> editingSkillSlug = null
            PendingMindSave.NEW_SKILL -> showNewSkillDialog = false
            PendingMindSave.SKILL_IMPORT -> showImportSkillSheet = false
            PendingMindSave.PERSONA_CREATE -> showCreatePersonaDialog = false
            PendingMindSave.PERSONA_EDIT -> editingPersonaId = null
            PendingMindSave.ROUTINE -> Unit
        }
    }

    val skillFileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            saveCoordinator.onClearInlineError()
            saveCoordinator.onBeginSave(PendingMindSave.SKILL_IMPORT)
            actions.onImportSkillFile(uri)
        }
    }
    val exportMemoryZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            actions.onExportMemoryZip(uri)
        }
    }
    val importMemoryZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            actions.onInspectMemoryZip(uri)
        }
    }
    val sandboxUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            actions.onUploadSandboxFiles(uris)
        }
    }
    val sandboxExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val relPath = pendingExportSandboxPath
        pendingExportSandboxPath = null
        if (uri != null && !relPath.isNullOrBlank()) {
            actions.onExportSandboxFile(relPath, uri)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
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
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    TextButton(
                        onClick = {
                            newNoteTitle = ""
                            newNoteBody = ""
                            saveCoordinator.onClearInlineError()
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

                AgyntPillSearchField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        actions.onSearchMemory(it)
                    },
                    placeholder = "Search memory & notes...",
                    containerColor = colors.stratumWell,
                    clearContentDescription = "Clear memory search",
                    modifier = Modifier.fillMaxWidth(),
                )

                if (searchQuery.isNotBlank()) {
                    if (state.memorySearchResults.isEmpty()) {
                        Text(
                            text = "No matches found.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.memorySearchResults.take(15).forEach { hit ->
                                AgyntActionRow(
                                    onClick = {
                                        val entry = state.memoryFiles.firstOrNull { it.relativePath == hit.relativePath }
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
                        state.memoryFiles.forEach { entry ->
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
                                        text = if (entry.isCore) "Core memory · ${formatMindBytes(entry.sizeBytes)}" else "${entry.category} · ${formatMindBytes(entry.sizeBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkMuted,
                                    )
                                }
                            }
                        }
                    }
                }

                val isConsolidating = state.consolidationState is MemoryConsolidationState.Loading
                OutlinedButton(
                    onClick = actions.onStartMemoryConsolidation,
                    enabled = !isConsolidating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = AgyntShapes.pill,
                ) {
                    if (isConsolidating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = colors.signalSky,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Consolidate", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { exportMemoryZipLauncher.launch("agynt-memory.zip") },
                        enabled = !state.memoryZipExporting && !state.memoryZipImporting,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = AgyntShapes.pill,
                    ) {
                        if (state.memoryZipExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Export ZIP", style = MaterialTheme.typography.labelLarge)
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
                        enabled = !state.memoryZipExporting && !state.memoryZipImporting,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = AgyntShapes.pill,
                    ) {
                        if (state.memoryZipImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Import ZIP", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // Sandbox Files section
        item(key = "sandbox_files_card") {
            SandboxFilesEntryCard(
                sandboxState = state.sandboxState,
                onOpenBrowser = {
                    actions.onRefreshSandboxDir(state.sandboxState.currentDir)
                    showSandboxBrowserSheet = true
                },
                onOpenQuickShell = {
                    actions.onRefreshSandboxDir(state.sandboxState.currentDir)
                    showQuickShellSheet = true
                },
            )
        }

        // Skills section
        item(key = "skills_card") {
            val filteredSkills = remember(state.skills, skillSearchQuery) {
                val q = skillSearchQuery.trim()
                if (q.isEmpty()) {
                    state.skills
                } else {
                    state.skills.filter { s ->
                        s.slug.contains(q, ignoreCase = true) ||
                            s.name.contains(q, ignoreCase = true) ||
                            s.description.contains(q, ignoreCase = true)
                    }
                }
            }
            val enabledCount = state.skills.count { it.enabled }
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
                            text = "Skills",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "$enabledCount/${state.skills.size} enabled · type / in chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(
                            onClick = {
                                importSkillMarkdownDraft = ""
                                importSkillGitHubUrl = ""
                                saveCoordinator.onClearInlineError()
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
                                saveCoordinator.onClearInlineError()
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

                AgyntPillSearchField(
                    value = skillSearchQuery,
                    onValueChange = { skillSearchQuery = it },
                    placeholder = "Search skills...",
                    containerColor = colors.stratumWell,
                    clearContentDescription = "Clear skill search",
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
                                onCheckedChange = { actions.onToggleSkillEnabled(skill.slug, it) },
                                switchContentDescription = "Enable skill /${skill.slug}",
                                onRowClick = {
                                    openSkillJob?.cancel()
                                    openSkillJob = scope.launch {
                                        skillEditorText = actions.onReadSkill(skill.slug)
                                        saveCoordinator.onClearInlineError()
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
                            text = "Specialized agent profiles for different tasks",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                    TextButton(
                        onClick = {
                            saveCoordinator.onClearInlineError()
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
                    state.personas.forEach { persona ->
                        val visual = personaVisualStyle(persona.iconKey, colors)
                        val isActive = persona.slug == state.activePersonaSlug
                        var menuExpanded by remember(persona.personaId) { mutableStateOf(false) }
                        AgyntActionRow(
                            onClick = {
                                openPersonaJob?.cancel()
                                openPersonaJob = scope.launch {
                                    editingPersonaInstructions = actions.onReadPersonaInstructions(persona.slug)
                                    saveCoordinator.onClearInlineError()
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
                                    text = formatPersonaSummary(persona, enabledToolGroups, state.modelCatalog),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkSecondary,
                                    maxLines = 2,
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
                                            actions.onStartChatWithPersona(persona.slug)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Edit") },
                                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                        onClick = {
                                            menuExpanded = false
                                            openPersonaJob?.cancel()
                                            openPersonaJob = scope.launch {
                                                editingPersonaInstructions = actions.onReadPersonaInstructions(persona.slug)
                                                saveCoordinator.onClearInlineError()
                                                editingPersonaId = persona.personaId
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Duplicate") },
                                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                        onClick = {
                                            menuExpanded = false
                                            actions.onDuplicatePersona(persona.personaId)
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
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PersonaSnippetsSection(
                    snippets = state.promptSnippets,
                    personaSlug = null,
                    onAddClick = {
                        editingSnippetId = null
                        showCreateSnippetDialog = true
                    },
                    onEditSnippet = { snippet ->
                        showCreateSnippetDialog = false
                        editingSnippetId = snippet.snippetId
                    },
                    onToggleEnabled = actions.onTogglePromptSnippetEnabled,
                    onDeleteSnippet = actions.onDeletePromptSnippet,
                    isTopLevelCard = true,
                )
            }
        }
    }

    editingSkill?.let { skill ->
        val skillSheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        val isSavingSkill = saveCoordinator.pendingSave == PendingMindSave.SKILL_EDIT
        ModalBottomSheet(
            onDismissRequest = {
                if (!isSavingSkill) {
                    editingSkillSlug = null
                    saveCoordinator.onClearInlineError()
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
                    saveCoordinator.onClearInlineError()
                },
                sheetInlineError = saveCoordinator.inlineError,
                isSavingSkill = isSavingSkill,
                onDeleteClick = { pendingDeleteSkillSlug = skill.slug },
                onSaveClick = {
                    saveCoordinator.onClearInlineError()
                    saveCoordinator.onBeginSave(PendingMindSave.SKILL_EDIT)
                    actions.onSaveSkill(skill.slug, skillEditorText)
                },
                onReadBundleFile = { relPath -> actions.onReadSkillBundleFile(skill.slug, relPath) },
            )
        }
    }

    if (showNewSkillDialog) {
        val isSavingNewSkill = saveCoordinator.pendingSave == PendingMindSave.NEW_SKILL
        AlertDialog(
            onDismissRequest = {
                if (!isSavingNewSkill) {
                    showNewSkillDialog = false
                    saveCoordinator.onClearInlineError()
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
                            saveCoordinator.onClearInlineError()
                        },
                        label = { Text("Skill name (e.g. meeting-notes)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newSkillDescription,
                        onValueChange = {
                            newSkillDescription = it
                            saveCoordinator.onClearInlineError()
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
                    saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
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
                        saveCoordinator.onClearInlineError()
                        saveCoordinator.onBeginSave(PendingMindSave.NEW_SKILL)
                        actions.onCreateSkill(newSkillName, newSkillDescription, newSkillInstructions)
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
                        saveCoordinator.onClearInlineError()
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
        val isImportingSkill = state.skillImporting || saveCoordinator.pendingSave == PendingMindSave.SKILL_IMPORT
        ModalBottomSheet(
            onDismissRequest = {
                if (!isImportingSkill) {
                    showImportSkillSheet = false
                    saveCoordinator.onClearInlineError()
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
                        onClick = { importSkillSource = "markdown"; saveCoordinator.onClearInlineError() },
                        label = { Text("Paste MD") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "file",
                        onClick = { importSkillSource = "file"; saveCoordinator.onClearInlineError() },
                        label = { Text("Local File") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = importSkillSource == "github",
                        onClick = { importSkillSource = "github"; saveCoordinator.onClearInlineError() },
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
                                saveCoordinator.onClearInlineError()
                            },
                            label = { Text("SKILL.md Markdown") },
                            placeholder = { Text("---\nname: meeting-notes\ndescription: Structured agenda and action items\n---\n") },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                saveCoordinator.onClearInlineError()
                                saveCoordinator.onBeginSave(PendingMindSave.SKILL_IMPORT)
                                actions.onImportSkillMarkdown(importSkillMarkdownDraft)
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
                        saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                saveCoordinator.onClearInlineError()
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
                                saveCoordinator.onClearInlineError()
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
                        saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
                            Text(errText, style = MaterialTheme.typography.labelSmall, color = colors.signalCrimson)
                        }
                        Button(
                            onClick = {
                                saveCoordinator.onClearInlineError()
                                saveCoordinator.onBeginSave(PendingMindSave.SKILL_IMPORT)
                                actions.onImportSkillFromGitHub(importSkillGitHubUrl)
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

    val activeMemoryEntry = when (val editorState = state.memoryEditorState) {
        is MemoryEditorState.Loading -> editorState.entry
        is MemoryEditorState.Ready -> editorState.entry
        is MemoryEditorState.Error -> editorState.entry
        MemoryEditorState.Closed -> null
    }
    if (activeMemoryEntry != null) {
        val currentEditorState = state.memoryEditorState
        val isMemoryEditorDirty = currentEditorState is MemoryEditorState.Ready &&
            editorText != currentEditorState.originalContent
        val latestMemoryDirty by rememberUpdatedState(isMemoryEditorDirty)
        val isSavingMemory = saveCoordinator.pendingSave == PendingMindSave.MEMORY_EDIT
        val latestSavingMemory by rememberUpdatedState(isSavingMemory)
        val requestCloseMemoryEditor: () -> Unit = {
            if (!latestSavingMemory) {
                if (latestMemoryDirty) {
                    showDiscardMemoryDialog = true
                } else {
                    saveCoordinator.onClearInlineError()
                    actions.onCloseMemoryEditor()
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
                                actions.onDeleteMemoryFile(activeMemoryEntry.relativePath)
                                actions.onCloseMemoryEditor()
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
                when (currentEditorState) {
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
                                    onClick = actions.onRetryMemoryEditor,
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
                                    text = currentEditorState.message,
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
                                saveCoordinator.onClearInlineError()
                            },
                            textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                            minLines = 10,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    MemoryEditorState.Closed -> Unit
                }
                saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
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
                            saveCoordinator.onClearInlineError()
                            saveCoordinator.onBeginSave(PendingMindSave.MEMORY_EDIT)
                            actions.onSaveMemoryFile(activeMemoryEntry.relativePath, editorText)
                        },
                        enabled = !isSavingMemory && currentEditorState is MemoryEditorState.Ready,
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
                actions.onCloseMemoryEditor()
            },
        )
    }

    if (state.zipImportPreviewState !is ZipImportPreviewState.Closed) {
        ZipImportPreviewSheet(
            state = state.zipImportPreviewState,
            importing = state.memoryZipImporting,
            onDismiss = actions.onDismissMemoryZipPreview,
            onConfirmImport = actions.onConfirmMemoryZipImport,
        )
    }

    val consolidationState = state.consolidationState
    if (consolidationState is MemoryConsolidationState.Ready) {
        MemoryConsolidationReviewSheet(
            proposal = consolidationState.proposal,
            onDismiss = actions.onDismissMemoryConsolidation,
            onApproveSelected = actions.onApplyMemoryConsolidation,
        )
    }

    if (showNewNoteDialog) {
        val isNewNoteDirty = newNoteTitle.isNotBlank() || newNoteBody.isNotBlank()
        val isSavingNote = saveCoordinator.pendingSave == PendingMindSave.NEW_NOTE
        val requestDismissNewNote: () -> Unit = {
            if (!isSavingNote) {
                if (isNewNoteDirty) {
                    showDiscardNewNoteDialog = true
                } else {
                    showNewNoteDialog = false
                    saveCoordinator.onClearInlineError()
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
                            saveCoordinator.onClearInlineError()
                        },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newNoteBody,
                        onValueChange = {
                            newNoteBody = it
                            saveCoordinator.onClearInlineError()
                        },
                        label = { Text("Content") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    saveCoordinator.inlineError?.takeIf { it.isNotBlank() }?.let { errText ->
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
                        saveCoordinator.onClearInlineError()
                        saveCoordinator.onBeginSave(PendingMindSave.NEW_NOTE)
                        actions.onCreateNote(newNoteTitle, newNoteBody)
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

    if (showCreatePersonaDialog) {
        PersonaEditorDialog(
            editingPersona = null,
            initialInstructions = "",
            globalEnabledGroups = enabledToolGroups,
            externalMcpServers = mcpServers,
            modelCatalog = state.modelCatalog,
            snippets = state.promptSnippets,
            onSaveSnippet = actions.onSavePromptSnippet,
            onToggleSnippetEnabled = actions.onTogglePromptSnippetEnabled,
            onDeleteSnippet = actions.onDeletePromptSnippet,
            onDismiss = {
                showCreatePersonaDialog = false
                saveCoordinator.onClearInlineError()
            },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions, allowedMcpIds ->
                saveCoordinator.onClearInlineError()
                saveCoordinator.onBeginSave(PendingMindSave.PERSONA_CREATE)
                actions.onSavePersona(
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
            modelCatalog = state.modelCatalog,
            snippets = state.promptSnippets,
            onSaveSnippet = actions.onSavePromptSnippet,
            onToggleSnippetEnabled = actions.onTogglePromptSnippetEnabled,
            onDeleteSnippet = actions.onDeletePromptSnippet,
            onDismiss = {
                editingPersonaId = null
                saveCoordinator.onClearInlineError()
            },
            onSave = { displayName, slugInput, description, iconKey, modelId, thoughtLevel, toolGroups, instructions, allowedMcpIds ->
                saveCoordinator.onClearInlineError()
                saveCoordinator.onBeginSave(PendingMindSave.PERSONA_EDIT)
                actions.onSavePersona(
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
                actions.onSavePromptSnippet(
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
                    actions.onDeletePromptSnippet(target.snippetId)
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
                        actions.onDeletePersona(target.personaId)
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
                        actions.onCloseMemoryEditor()
                        actions.onDeleteMemoryFile(path)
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
                        actions.onDeleteSkill(slug)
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

    if (showSandboxBrowserSheet) {
        SandboxFileBrowserModalSheet(
            state = state.sandboxState,
            onDismiss = { showSandboxBrowserSheet = false },
            onNavigateDir = actions.onNavigateSandboxDir,
            onSelectEntry = actions.onOpenSandboxFilePreview,
            onUploadClick = { sandboxUploadLauncher.launch(arrayOf("*/*")) },
            onCreateFolder = actions.onCreateSandboxFolder,
            onExportFile = { entry ->
                pendingExportSandboxPath = entry.relativePath
                sandboxExportLauncher.launch(entry.name)
            },
            onShareFile = { entry ->
                actions.onShareSandboxFile(entry.relativePath) { file, mimeType ->
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = mimeType
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, entry.name)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share ${entry.name}"))
                    }.onFailure { err ->
                        saveCoordinator.onShowSnackbar(err.message ?: "Could not share file.")
                    }
                }
            },
            onRenameEntry = actions.onRenameSandboxEntry,
            onDeleteEntry = actions.onDeleteSandboxEntry,
            onOpenQuickShell = { showQuickShellSheet = true },
            onRunQuickShell = actions.onRunQuickShell,
        )
    }

    if (showQuickShellSheet) {
        QuickShellBottomSheet(
            state = state.sandboxState,
            onDismiss = { showQuickShellSheet = false },
            onRunCommand = actions.onRunQuickShell,
            onSelectTimeout = actions.onSetQuickShellTimeout,
            onClearOutput = actions.onClearQuickShellOutput,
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
                        text = "${preview.entries.size} file(s) · ${formatMindBytes(preview.totalBytes)}",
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
                                            text = if (entry.isCore) "Core · ${formatMindBytes(entry.sizeBytes)}" else formatMindBytes(entry.sizeBytes),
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
                                            text = formatMindBytes(entry.sizeBytes),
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

internal fun formatMindBytes(bytes: Long): String =
    if (bytes < 1024) "$bytes B" else "%.1f KB".format(bytes / 1024.0)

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
                    "SKILL.md · ${formatMindBytes(skill.sizeBytes)} · $countLabel"
                } else {
                    "SKILL.md · ${formatMindBytes(skill.sizeBytes)}"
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
                                .clickable(role = Role.Button) { selectedBundlePath = file.relativePath }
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
                                text = formatMindBytes(file.sizeBytes),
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
                                    text = "${content.relativePath} · ${formatMindBytes(content.sizeBytes)}",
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
    file.folderGroup.equals("templates/", ignoreCase = true) -> Icons.AutoMirrored.Rounded.Article
    !file.isTextPreviewable -> Icons.Rounded.Image
    file.folderGroup.equals("assets/", ignoreCase = true) ||
        file.relativePath.endsWith(".json", ignoreCase = true) ||
        file.relativePath.endsWith(".yaml", ignoreCase = true) ||
        file.relativePath.endsWith(".yml", ignoreCase = true) -> Icons.Rounded.DataObject
    else -> Icons.AutoMirrored.Rounded.InsertDriveFile
}
