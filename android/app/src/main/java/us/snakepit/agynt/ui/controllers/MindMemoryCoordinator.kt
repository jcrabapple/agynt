package us.snakepit.agynt.ui.controllers

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaSlugValidator
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.RuntimePreferences
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.MemoryBriefFileSummary
import us.snakepit.agynt.memory.MemoryConsolidationEngine
import us.snakepit.agynt.memory.MemoryConsolidationState
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.memory.SandboxFileEntry
import us.snakepit.agynt.memory.SandboxFilePreview
import us.snakepit.agynt.memory.SandboxFileType
import us.snakepit.agynt.memory.SessionDistillationEngine
import us.snakepit.agynt.memory.DownloadedGitHubSkillBundle
import us.snakepit.agynt.memory.GitHubRateLimitException
import us.snakepit.agynt.memory.SkillBundleFileContent
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.memory.SkillGitHubImporter
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ui.KeystrokeIoCoordinator
import us.snakepit.agynt.ui.MemoryEditorState
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.QuickShellResult
import us.snakepit.agynt.ui.SandboxBrowserUiState
import us.snakepit.agynt.ui.SlashPromptBuilder
import us.snakepit.agynt.ui.ZipImportPreviewState
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Coordinates personal memory files/briefs, daily session distillation,
 * portable SKILL.md management, persona CRUD, and onboarding personalization.
 */
class MindMemoryCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val workspaceManager: AssistantWorkspaceManager,
    private val personaStore: PersonaStore,
    private val runtimeManager: ProotRuntimeManager,
    private val preferences: RuntimePreferences,
    private val keystrokeCoordinator: KeystrokeIoCoordinator,
    private val skillGitHubImporter: SkillGitHubImporter = SkillGitHubImporter(),
    private val queryUriDisplayName: (Uri) -> String?,
    private val initialPersonaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    private val onActivePersonaToolGroupsChanged: (Set<PhoneToolGroup>?) -> Unit,
    private val onActivePersonaSlugChanged: (String) -> Unit,
    private val onPersonaMcpAllowlistChanged: () -> Unit = {},
    private val onSyncPersonasToWorkspace: () -> Unit,
    private val onSwitchPersonaRequested: (String) -> Unit,
    private val onEnsureLocalPersonaController: (String) -> Unit,
    private val onSoulRestoredFromImport: () -> Unit,
    private val onPersonalizationCompleted: () -> Unit,
    private val activeSessionSnapshot: () -> Triple<String, String, List<TimelineItem>>,
    private val activeConversationIdProvider: () -> String?,
    private val activeHostLabelProvider: () -> String?,
    private val activeWorkspacePathProvider: () -> String?,
    private val onPendingUndoAction: (PendingUndoAction) -> Unit = {},
    private val emitNotice: (NoticeScope, String, NoticeSeverity?) -> Unit,
) {
    private val _memoryFiles = MutableStateFlow<List<MemoryFileEntry>>(emptyList())
    val memoryFiles: StateFlow<List<MemoryFileEntry>> = _memoryFiles.asStateFlow()

    private val _memorySearchResults = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    val memorySearchResults: StateFlow<List<MemorySearchHit>> = _memorySearchResults.asStateFlow()

    private val _projectMemoryEnabled = MutableStateFlow(true)
    val projectMemoryEnabled: StateFlow<Boolean> = _projectMemoryEnabled.asStateFlow()

    private val _projectMemorySelectedFiles = MutableStateFlow<Set<String>>(
        AssistantWorkspaceManager.DEFAULT_BRIEF_FILES.toSet(),
    )
    val projectMemorySelectedFiles: StateFlow<Set<String>> = _projectMemorySelectedFiles.asStateFlow()

    private val _projectMemoryAvailableFiles = MutableStateFlow<List<MemoryBriefFileSummary>>(emptyList())
    val projectMemoryAvailableFiles: StateFlow<List<MemoryBriefFileSummary>> = _projectMemoryAvailableFiles.asStateFlow()

    private val _projectMemoryBrief = MutableStateFlow(
        CompiledMemoryBrief(
            markdown = "",
            includedFiles = emptyList(),
            charCount = 0,
            maxChars = AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS,
            wasTruncated = false,
        ),
    )
    val projectMemoryBrief: StateFlow<CompiledMemoryBrief> = _projectMemoryBrief.asStateFlow()

    private val _isDistillingSession = MutableStateFlow(false)
    val isDistillingSession: StateFlow<Boolean> = _isDistillingSession.asStateFlow()

    private val _pendingMemoryFacts = MutableStateFlow<List<PendingMemoryFact>>(emptyList())
    val pendingMemoryFacts: StateFlow<List<PendingMemoryFact>> = _pendingMemoryFacts.asStateFlow()

    private val _consolidationState = MutableStateFlow<MemoryConsolidationState>(MemoryConsolidationState.Idle)
    val consolidationState: StateFlow<MemoryConsolidationState> = _consolidationState.asStateFlow()

    private val _memoryZipExporting = MutableStateFlow(false)
    val memoryZipExporting: StateFlow<Boolean> = _memoryZipExporting.asStateFlow()

    private val _memoryZipImporting = MutableStateFlow(false)
    val memoryZipImporting: StateFlow<Boolean> = _memoryZipImporting.asStateFlow()

    private val _memoryEditorState = MutableStateFlow<MemoryEditorState>(MemoryEditorState.Closed)
    val memoryEditorState: StateFlow<MemoryEditorState> = _memoryEditorState.asStateFlow()
    private var memoryEditorLoadJob: Job? = null
    private var memoryEditorLoadSeq: Long = 0L

    private val _zipImportPreviewState = MutableStateFlow<ZipImportPreviewState>(ZipImportPreviewState.Closed)
    val zipImportPreviewState: StateFlow<ZipImportPreviewState> = _zipImportPreviewState.asStateFlow()
    private var zipInspectJob: Job? = null
    private var zipInspectSeq: Long = 0L

    private val _skills = MutableStateFlow<List<SkillEntry>>(emptyList())
    val skills: StateFlow<List<SkillEntry>> = _skills.asStateFlow()

    private val _stackedSkills = MutableStateFlow<List<SkillEntry>>(emptyList())
    val stackedSkills: StateFlow<List<SkillEntry>> = _stackedSkills.asStateFlow()

    private val _skillImporting = MutableStateFlow(false)
    val skillImporting: StateFlow<Boolean> = _skillImporting.asStateFlow()

    private val _personas = MutableStateFlow<List<PersonaRecord>>(emptyList())
    val personas: StateFlow<List<PersonaRecord>> = _personas.asStateFlow()

    private val _activePersonaSlug = MutableStateFlow(initialPersonaSlug)
    val activePersonaSlug: StateFlow<String> = _activePersonaSlug.asStateFlow()

    private val _sandboxState = MutableStateFlow(SandboxBrowserUiState())
    val sandboxState: StateFlow<SandboxBrowserUiState> = _sandboxState.asStateFlow()
    private var sandboxPreviewJob: Job? = null
    private var sandboxPreviewSeq: Long = 0L
    private var quickShellJob: Job? = null

    fun setMemorySearchResults(results: List<MemorySearchHit>) {
        _memorySearchResults.value = results
    }

    fun setMemoryFiles(files: List<MemoryFileEntry>) {
        _memoryFiles.value = files
    }

    fun clearPendingMemoryFacts() {
        _pendingMemoryFacts.value = emptyList()
    }

    fun startMemoryConsolidation() {
        if (_consolidationState.value is MemoryConsolidationState.Loading) return
        _consolidationState.value = MemoryConsolidationState.Loading
        scope.launch(ioDispatcher) {
            try {
                val memoryMarkdown = runCatching { workspaceManager.readFile("MEMORY.md") }.getOrDefault("")
                val dailyLogs = runCatching { workspaceManager.listRecentDailyLogContents(limit = 7) }.getOrDefault(emptyList())
                val existingSlugs = runCatching { workspaceManager.listSkills().map { it.slug }.toSet() }.getOrDefault(emptySet())
                val prompt = MemoryConsolidationEngine.buildConsolidationPrompt(
                    memoryMarkdown = memoryMarkdown,
                    dailyLogs = dailyLogs,
                    existingSkillSlugs = existingSlugs,
                )
                val execResult = runCatching {
                    runtimeManager.runProotOneShot(
                        command = MemoryConsolidationEngine.buildCommand(prompt),
                        guestCwd = AgyCliContract.GUEST_WORKSPACE,
                        timeoutMs = 120_000L,
                    )
                }.getOrNull()
                val proposal = execResult
                    ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
                    ?.let {
                        MemoryConsolidationEngine.parseConsolidationOutput(
                            rawStdout = it.stdout,
                            sourceDailyFiles = dailyLogs.map { (path, _) -> path },
                            existingSkillSlugs = existingSlugs,
                        )
                    }
                    ?: MemoryConsolidationEngine.buildFallbackProposal(memoryMarkdown, dailyLogs)
                _consolidationState.value = MemoryConsolidationState.Ready(proposal)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val msg = t.message ?: "Memory consolidation failed."
                _consolidationState.value = MemoryConsolidationState.Error(msg)
                emitNotice(NoticeScope.MIND, msg, NoticeSeverity.ERROR)
            }
        }
    }

    fun dismissMemoryConsolidation() {
        _consolidationState.value = MemoryConsolidationState.Idle
    }

    fun applyMemoryConsolidation(
        approvedMergeIds: Set<String>,
        approvedPruneIds: Set<String>,
        approvedSkillIds: Set<String>,
    ) {
        val current = _consolidationState.value as? MemoryConsolidationState.Ready ?: return
        val proposal = current.proposal
        val merges = proposal.merges.filter { it.id in approvedMergeIds }
        val prunes = proposal.prunes.filter { it.id in approvedPruneIds }
        val skillsToCreate = proposal.skillDrafts.filter { it.id in approvedSkillIds }
        if (merges.isEmpty() && prunes.isEmpty() && skillsToCreate.isEmpty()) {
            _consolidationState.value = MemoryConsolidationState.Idle
            return
        }
        scope.launch(ioDispatcher) {
            try {
                if (merges.isNotEmpty() || prunes.isNotEmpty()) {
                    val existingMemory = runCatching { workspaceManager.readFile("MEMORY.md") }.getOrDefault("")
                    val updatedMemory = MemoryConsolidationEngine.applyApprovedEditsToMemory(
                        existingMemoryMarkdown = existingMemory,
                        approvedMerges = merges,
                        approvedPrunes = prunes,
                    )
                    workspaceManager.writeFile("MEMORY.md", updatedMemory)
                }
                var createdSkillCount = 0
                for (draft in skillsToCreate) {
                    val created = runCatching {
                        workspaceManager.createSkill(
                            name = draft.name,
                            description = draft.description,
                            instructions = draft.fullInstructions,
                        )
                    }.getOrNull()
                    if (created != null) {
                        createdSkillCount++
                    }
                }
                refreshMemoryFilesSync()
                if (createdSkillCount > 0) {
                    syncSkillsList()
                }
                _consolidationState.value = MemoryConsolidationState.Idle
                val parts = buildList {
                    if (merges.isNotEmpty()) add("${merges.size} merge${if (merges.size == 1) "" else "s"}")
                    if (prunes.isNotEmpty()) add("${prunes.size} prune${if (prunes.size == 1) "" else "s"}")
                    if (createdSkillCount > 0) add("$createdSkillCount skill${if (createdSkillCount == 1) "" else "s"}")
                }
                if (parts.isNotEmpty()) {
                    emitNotice(NoticeScope.MIND, "Applied ${parts.joinToString(", ")}", NoticeSeverity.SUCCESS)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                emitNotice(NoticeScope.MIND, t.message ?: "Could not apply memory consolidation.", NoticeSeverity.ERROR)
            }
        }
    }

    fun clearStackedSkills() {
        _stackedSkills.value = emptyList()
    }

    fun setStackedSkills(skills: List<SkillEntry>) {
        _stackedSkills.value = skills
    }

    fun setProjectMemoryEnabled(enabled: Boolean) {
        _projectMemoryEnabled.value = enabled
    }

    fun toggleProjectMemoryFile(relativePath: String) {
        val current = _projectMemorySelectedFiles.value.toMutableSet()
        if (!current.add(relativePath)) {
            current.remove(relativePath)
        }
        _projectMemorySelectedFiles.value = current
        refreshProjectMemoryBrief()
    }

    fun refreshProjectMemoryBrief() {
        val selected = _projectMemorySelectedFiles.value
        scope.launch(ioDispatcher) {
            val available = runCatching { workspaceManager.listSelectableBriefFiles() }.getOrDefault(emptyList())
            val validSelected = selected.filter { path -> available.any { it.relativePath == path } }.toSet()
            val brief = runCatching { workspaceManager.compileMemoryBrief(validSelected) }.getOrElse {
                CompiledMemoryBrief("", emptyList(), 0, AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS, false)
            }
            _projectMemoryAvailableFiles.value = available
            _projectMemoryBrief.value = brief
        }
    }

    suspend fun readRedactedMemoryPreview(relativePath: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readRedactedPreview(relativePath) }.getOrDefault("")
    }

    fun refreshMemoryFiles() {
        scope.launch(ioDispatcher) {
            refreshMemoryFilesSync()
        }
    }

    fun refreshMemoryFilesSync() {
        _memoryFiles.value = runCatching { workspaceManager.listFiles() }.getOrDefault(emptyList())
        val available = runCatching { workspaceManager.listSelectableBriefFiles() }.getOrDefault(emptyList())
        _projectMemoryAvailableFiles.value = available
        val selected = _projectMemorySelectedFiles.value.filter { path ->
            available.any { it.relativePath == path }
        }.toSet()
        _projectMemoryBrief.value = runCatching {
            workspaceManager.compileMemoryBrief(selected)
        }.getOrElse {
            CompiledMemoryBrief("", emptyList(), 0, AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS, false)
        }
        val sandboxCount = runCatching { workspaceManager.countSandboxEntries() }.getOrDefault(0)
        _sandboxState.value = _sandboxState.value.copy(rootFileCount = sandboxCount)
    }

    fun distillActiveSessionToDailyLog(silent: Boolean = false) {
        if (_isDistillingSession.value) return
        val (title, mode, items) = activeSessionSnapshot()
        if (items.none { it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage }) {
            if (!silent) {
                emitNotice(NoticeScope.CHAT, "Send at least one message before saving to daily memory.", NoticeSeverity.WARNING)
            }
            return
        }
        val targetLabel = when (mode) {
            ConversationRecord.MODE_PROJECT_CLOUD -> "Cloud · ${activeWorkspacePathProvider() ?: "default"}"
            ConversationRecord.MODE_PROJECT_SSH -> {
                val folder = activeWorkspacePathProvider()?.trimEnd('/')?.substringAfterLast('/').orEmpty().ifEmpty { "~" }
                "${activeHostLabelProvider() ?: "Remote"} · $folder"
            }
            else -> "On Device"
        }

        _isDistillingSession.value = true
        scope.launch(ioDispatcher) {
            try {
                val prompt = SessionDistillationEngine.buildDistillationPrompt(
                    title = title,
                    targetLabel = targetLabel,
                    items = items,
                )
                val execResult = runCatching {
                    runtimeManager.runProotOneShot(
                        command = SessionDistillationEngine.buildCommand(prompt),
                        guestCwd = AgyCliContract.GUEST_WORKSPACE,
                        timeoutMs = 120_000L,
                    )
                }.getOrNull()

                val parsed = execResult
                    ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
                    ?.let { SessionDistillationEngine.parseDistillationOutput(it.stdout) }
                    ?: SessionDistillationEngine.buildFallbackDistillation(title, items)

                val dateStr = SessionDistillationEngine.todayDateStr()
                val heading = SessionDistillationEngine.currentTimeHeading(title, targetLabel)
                val entry = workspaceManager.appendDailyLog(
                    dateStr = dateStr,
                    heading = heading,
                    bodyMarkdown = parsed.dailySummaryMarkdown,
                )
                refreshMemoryFilesSync()

                if (parsed.suggestedMemoryFacts.isNotEmpty()) {
                    val existingPending = _pendingMemoryFacts.value
                    val newFacts = parsed.suggestedMemoryFacts.map { factText ->
                        PendingMemoryFact(
                            id = "fact_${UUID.randomUUID().toString().take(8)}",
                            text = factText,
                            sourceTitle = title,
                        )
                    }
                    _pendingMemoryFacts.value = existingPending + newFacts
                }
                if (!silent) {
                    val factHint = if (parsed.suggestedMemoryFacts.isNotEmpty()) {
                        " · ${parsed.suggestedMemoryFacts.size} suggested fact(s) to review"
                    } else {
                        ""
                    }
                    emitNotice(NoticeScope.CHAT, "Saved session summary to ${entry.relativePath}$factHint", NoticeSeverity.SUCCESS)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!silent) {
                    emitNotice(NoticeScope.CHAT, t.message ?: "Could not distill session to daily log.", NoticeSeverity.ERROR)
                }
            } finally {
                _isDistillingSession.value = false
            }
        }
    }

    fun approvePendingMemoryFact(factId: String, editedText: String) {
        val clean = editedText.trim()
        _pendingMemoryFacts.value = _pendingMemoryFacts.value.filterNot { it.id == factId }
        if (clean.isEmpty()) return
        scope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.appendFactToMemory(clean)
                _memoryFiles.value = workspaceManager.listFiles()
                refreshProjectMemoryBrief()
                emitNotice(NoticeScope.CHAT, "Added to MEMORY.md", NoticeSeverity.SUCCESS)
            }.onFailure {
                emitNotice(NoticeScope.CHAT, it.message ?: "Could not append to MEMORY.md.", NoticeSeverity.ERROR)
            }
        }
    }

    fun dismissPendingMemoryFact(factId: String) {
        _pendingMemoryFacts.value = _pendingMemoryFacts.value.filterNot { it.id == factId }
    }

    fun dismissAllPendingMemoryFacts() {
        _pendingMemoryFacts.value = emptyList()
    }

    suspend fun readMemoryFile(relativePath: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readFile(relativePath) }.getOrDefault("")
    }

    fun openMemoryEditor(entry: MemoryFileEntry) {
        memoryEditorLoadJob?.cancel()
        val seq = ++memoryEditorLoadSeq
        _memoryEditorState.value = MemoryEditorState.Loading(entry)
        memoryEditorLoadJob = scope.launch(ioDispatcher) {
            try {
                val content = workspaceManager.readFile(entry.relativePath)
                if (memoryEditorLoadSeq == seq) {
                    _memoryEditorState.value = MemoryEditorState.Ready(
                        entry = entry,
                        originalContent = content,
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (memoryEditorLoadSeq == seq) {
                    _memoryEditorState.value = MemoryEditorState.Error(
                        entry = entry,
                        message = t.message?.takeIf { it.isNotBlank() }
                            ?: "Could not load ${entry.relativePath}.",
                    )
                }
            }
        }
    }

    fun retryMemoryEditor() {
        val entry = when (val current = _memoryEditorState.value) {
            is MemoryEditorState.Loading -> current.entry
            is MemoryEditorState.Ready -> current.entry
            is MemoryEditorState.Error -> current.entry
            MemoryEditorState.Closed -> return
        }
        openMemoryEditor(entry)
    }

    fun closeMemoryEditor() {
        memoryEditorLoadJob?.cancel()
        memoryEditorLoadJob = null
        memoryEditorLoadSeq++
        _memoryEditorState.value = MemoryEditorState.Closed
    }

    fun saveMemoryFile(relativePath: String, content: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.writeFile(relativePath, content)
                _memoryFiles.value = workspaceManager.listFiles()
                emitNotice(NoticeScope.MIND, "Saved $relativePath", NoticeSeverity.SUCCESS)
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Save failed.", NoticeSeverity.ERROR) }
        }
    }

    fun createNote(title: String, content: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                val created = workspaceManager.createNote(title, content)
                _memoryFiles.value = workspaceManager.listFiles()
                emitNotice(NoticeScope.MIND, "Created ${created.relativePath}", NoticeSeverity.SUCCESS)
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not create note.", NoticeSeverity.ERROR) }
        }
    }

    fun deleteMemoryFile(relativePath: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                val previousContent = runCatching { workspaceManager.readFile(relativePath) }.getOrNull()
                workspaceManager.deleteFile(relativePath)
                _memoryFiles.value = workspaceManager.listFiles()
                if (previousContent != null) {
                    onPendingUndoAction(
                        PendingUndoAction.MemoryFile(
                            relativePath = relativePath,
                            content = previousContent,
                        ),
                    )
                } else {
                    emitNotice(NoticeScope.MIND, "Deleted $relativePath", NoticeSeverity.SUCCESS)
                }
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not delete file.", NoticeSeverity.ERROR) }
        }
    }

    fun restoreDeletedMemoryFile(relativePath: String, content: String) {
        workspaceManager.writeFile(relativePath, content)
        _memoryFiles.value = workspaceManager.listFiles()
        emitNotice(NoticeScope.MIND, "Restored $relativePath", NoticeSeverity.SUCCESS)
    }

    fun inspectMemoryZip(uri: Uri) {
        zipInspectJob?.cancel()
        val seq = ++zipInspectSeq
        _zipImportPreviewState.value = ZipImportPreviewState.Inspecting(uri)
        zipInspectJob = scope.launch(ioDispatcher) {
            try {
                val preview = app.contentResolver.openInputStream(uri)?.use { workspaceManager.inspectZip(it) }
                    ?: throw IllegalStateException("Could not open selected zip file.")
                if (zipInspectSeq == seq) {
                    _zipImportPreviewState.value = ZipImportPreviewState.Ready(
                        uri = uri,
                        preview = preview,
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (zipInspectSeq == seq) {
                    _zipImportPreviewState.value = ZipImportPreviewState.Error(
                        uri = uri,
                        message = t.message?.takeIf { it.isNotBlank() } ?: "Could not inspect zip archive.",
                    )
                }
            }
        }
    }

    fun confirmMemoryZipImport() {
        val ready = _zipImportPreviewState.value as? ZipImportPreviewState.Ready ?: return
        _zipImportPreviewState.value = ZipImportPreviewState.Closed
        importMemoryZip(ready.uri)
    }

    fun dismissMemoryZipPreview() {
        zipInspectJob?.cancel()
        zipInspectJob = null
        zipInspectSeq++
        _zipImportPreviewState.value = ZipImportPreviewState.Closed
    }

    fun searchMemory(query: String) {
        keystrokeCoordinator.submitMemorySearch(query)
    }

    fun exportMemoryZip(uri: Uri) {
        if (_memoryZipExporting.value) return
        _memoryZipExporting.value = true
        scope.launch(ioDispatcher) {
            try {
                runCatching {
                    val count = app.contentResolver.openOutputStream(uri)?.use { workspaceManager.exportZip(it) }
                        ?: throw IllegalStateException("Could not open export destination.")
                    emitNotice(NoticeScope.MIND, "Exported $count memory file(s).", NoticeSeverity.SUCCESS)
                }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Export failed.", NoticeSeverity.ERROR) }
            } finally {
                _memoryZipExporting.value = false
            }
        }
    }

    fun importMemoryZip(uri: Uri) {
        if (_memoryZipImporting.value) return
        _memoryZipImporting.value = true
        scope.launch(ioDispatcher) {
            try {
                runCatching {
                    val result = app.contentResolver.openInputStream(uri)?.use { workspaceManager.importZipDetailed(it) }
                        ?: throw IllegalStateException("Could not open selected zip file.")
                    _memoryFiles.value = workspaceManager.listFiles()
                    syncSkillsList()
                    if (result.includesSoul) {
                        val soulContent = runCatching { workspaceManager.readFile("SOUL.md") }.getOrNull()
                        if (soulContent != null) {
                            val agyntPersona = personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                                ?: BuiltinPersonas.defaults().first()
                            runCatching { workspaceManager.writePersonaAndSyncAgent(agyntPersona, soulContent) }
                        }
                        onSyncPersonasToWorkspace()
                        refreshPersonasSync()
                        onSoulRestoredFromImport()
                    }
                    emitNotice(NoticeScope.MIND, "Imported ${result.fileCount} memory file(s).", NoticeSeverity.SUCCESS)
                }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Import failed.", NoticeSeverity.ERROR) }
            } finally {
                _memoryZipImporting.value = false
            }
        }
    }

    fun completePersonalization() {
        preferences.setPersonalizationCompleted(true)
        onPersonalizationCompleted()
    }

    fun applyPersonalization(
        assistantName: String,
        tone: AssistantTone,
        preserveRestoredSoul: Boolean = false,
    ) {
        scope.launch(ioDispatcher) {
            val saved = if (preserveRestoredSoul) {
                true
            } else {
                runCatching {
                    val soulMarkdown = AssistantWorkspaceManager.buildSoulMarkdown(assistantName, tone)
                    val cleanName = assistantName.trim().ifEmpty { "Agynt" }
                    val existingAgynt = personaStore.getPersonaById("builtin_agynt")
                        ?: personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT)
                    if (existingAgynt != null) {
                        val updatedAgynt = existingAgynt.copy(displayName = cleanName)
                        personaStore.upsertPersona(updatedAgynt)
                        workspaceManager.writePersonaAndSyncAgent(updatedAgynt, soulMarkdown)
                        refreshPersonasSync()
                    } else {
                        workspaceManager.writeFile("SOUL.md", soulMarkdown)
                    }
                    _memoryFiles.value = workspaceManager.listFiles()
                }.onFailure {
                    emitNotice(NoticeScope.GLOBAL, it.message ?: "Could not save SOUL.md.", NoticeSeverity.ERROR)
                }.isSuccess
            }
            if (saved) {
                preferences.setPersonalizationCompleted(true)
                onPersonalizationCompleted()
            }
        }
    }

    // ── Portable SKILL.md Manager ────────────────────────────────────────────

    fun refreshSkills() {
        scope.launch(ioDispatcher) {
            syncSkillsList()
        }
    }

    fun syncSkillsList() {
        val list = runCatching { workspaceManager.listSkills() }.getOrDefault(emptyList())
        _skills.value = list
        val enabledBySlug = list.filter { it.enabled }.associateBy { it.slug }
        _stackedSkills.value = _stackedSkills.value.mapNotNull { enabledBySlug[it.slug] }
    }

    fun addStackedSkill(skill: SkillEntry) {
        if (!skill.enabled) return
        val current = _stackedSkills.value
        if (current.any { it.slug == skill.slug }) return
        if (current.size >= SlashPromptBuilder.MAX_STACKED_SKILLS) {
            emitNotice(
                NoticeScope.CHAT,
                "You can stack up to ${SlashPromptBuilder.MAX_STACKED_SKILLS} skills per message.",
                NoticeSeverity.WARNING,
            )
            return
        }
        _stackedSkills.value = SlashPromptBuilder.addStackedSkill(current, skill)
    }

    fun removeStackedSkill(slug: String) {
        _stackedSkills.value = SlashPromptBuilder.removeStackedSkill(_stackedSkills.value, slug)
    }

    suspend fun readSkill(slug: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readSkill(slug) }.getOrDefault("")
    }

    suspend fun readSkillBundleFile(slug: String, relativePath: String): SkillBundleFileContent = withContext(ioDispatcher) {
        runCatching { workspaceManager.readSkillBundleFile(slug, relativePath) }
            .getOrElse { err ->
                SkillBundleFileContent.Text(
                    relativePath = relativePath,
                    sizeBytes = 0L,
                    content = "Unable to preview file: ${err.message ?: "unknown error"}",
                )
            }
    }

    fun createSkill(name: String, description: String, instructions: String = "") {
        scope.launch(ioDispatcher) {
            runCatching {
                val created = workspaceManager.createSkill(name, description, instructions)
                syncSkillsList()
                emitNotice(NoticeScope.MIND, "Created skill /${created.slug}", NoticeSeverity.SUCCESS)
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not create skill.", NoticeSeverity.ERROR) }
        }
    }

    fun saveSkill(slug: String, markdown: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                val saved = workspaceManager.saveSkill(slug, markdown)
                syncSkillsList()
                emitNotice(NoticeScope.MIND, "Saved skill /${saved.slug}", NoticeSeverity.SUCCESS)
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not save skill.", NoticeSeverity.ERROR) }
        }
    }

    fun setSkillEnabled(slug: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.setSkillEnabled(slug, enabled)
                syncSkillsList()
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not update skill.", NoticeSeverity.ERROR) }
        }
    }

    fun deleteSkill(slug: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                workspaceManager.deleteSkill(slug)
                syncSkillsList()
                emitNotice(NoticeScope.MIND, "Deleted skill /$slug", NoticeSeverity.SUCCESS)
            }.onFailure { emitNotice(NoticeScope.MIND, it.message ?: "Could not delete skill.", NoticeSeverity.ERROR) }
        }
    }

    fun importSkillMarkdown(markdown: String) {
        scope.launch(ioDispatcher) {
            _skillImporting.value = true
            try {
                val imported = workspaceManager.importSkillMarkdown(markdown)
                syncSkillsList()
                emitNotice(NoticeScope.MIND, "Imported skill /${imported.slug}", NoticeSeverity.SUCCESS)
            } catch (t: Throwable) {
                emitNotice(NoticeScope.MIND, t.message ?: "Skill import failed.", NoticeSeverity.ERROR)
            } finally {
                _skillImporting.value = false
            }
        }
    }

    fun importSkillFile(uri: Uri) {
        scope.launch(ioDispatcher) {
            _skillImporting.value = true
            val tempFile = File.createTempFile("agynt_skill_saf_", ".tmp", app.cacheDir)
            try {
                val displayName = queryUriDisplayName(uri)
                val magic = ByteArray(4)
                var magicLen = 0
                var total = 0L
                app.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES) {
                                throw IOException("Selected file exceeds safety size limit (${AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES / (1024 * 1024)} MiB).")
                            }
                            if (magicLen < 4) {
                                val copyLen = minOf(4 - magicLen, n)
                                System.arraycopy(buf, 0, magic, magicLen, copyLen)
                                magicLen += copyLen
                            }
                            out.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("Could not open selected skill file.")

                val isZip = displayName?.endsWith(".zip", ignoreCase = true) == true ||
                    (magicLen == 4 && SkillGitHubImporter.isZipMagic(magic))
                if (isZip) {
                    val imported = workspaceManager.importSkillZipFile(tempFile)
                    syncSkillsList()
                    val msg = formatImportedSkillsNotice(imported, sourceSuffix = "")
                    emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
                } else {
                    if (total > AssistantWorkspaceManager.MAX_FILE_BYTES) {
                        throw IOException("SKILL.md exceeds 2 MiB size limit.")
                    }
                    val fallbackName = displayName?.removeSuffix(".md")?.removeSuffix(".markdown")
                    val imported = workspaceManager.importSkillMarkdown(
                        markdown = tempFile.readText(Charsets.UTF_8),
                        fallbackName = fallbackName,
                    )
                    syncSkillsList()
                    emitNotice(NoticeScope.MIND, "Imported skill /${imported.slug}", NoticeSeverity.SUCCESS)
                }
            } catch (t: Throwable) {
                emitNotice(NoticeScope.MIND, t.message ?: "Skill file import failed.", NoticeSeverity.ERROR)
            } finally {
                tempFile.delete()
                _skillImporting.value = false
            }
        }
    }

    fun importSkillFromGitHub(url: String) {
        scope.launch(ioDispatcher) {
            _skillImporting.value = true
            var downloadedFile: File? = null
            var downloadedDir: File? = null
            try {
                when (val downloaded = skillGitHubImporter.downloadBundle(url)) {
                    is DownloadedGitHubSkillBundle.DirectoryBundle -> {
                        downloadedDir = downloaded.directory
                        val imported = workspaceManager.importSkillBundleDirectory(
                            sourceDir = downloaded.directory,
                            fallbackName = downloaded.suggestedName,
                        )
                        syncSkillsList()
                        val msg = formatImportedSkillsNotice(listOf(imported), sourceSuffix = " from GitHub")
                        emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
                    }
                    is DownloadedGitHubSkillBundle.SingleFile -> {
                        downloadedFile = downloaded.file
                        if (downloaded.isZip) {
                            val imported = workspaceManager.importSkillZipFile(downloaded.file)
                            syncSkillsList()
                            val msg = formatImportedSkillsNotice(imported, sourceSuffix = " from GitHub")
                            emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
                        } else {
                            val imported = workspaceManager.importSkillMarkdown(
                                markdown = downloaded.file.readText(Charsets.UTF_8),
                                fallbackName = downloaded.suggestedName,
                            )
                            syncSkillsList()
                            emitNotice(NoticeScope.MIND, "Imported skill /${imported.slug} from GitHub", NoticeSeverity.SUCCESS)
                        }
                    }
                }
            } catch (rateLimit: GitHubRateLimitException) {
                emitNotice(
                    NoticeScope.MIND,
                    rateLimit.message ?: "GitHub API rate limit reached. Try again later or import a .zip archive.",
                    NoticeSeverity.ERROR,
                )
            } catch (t: Throwable) {
                emitNotice(NoticeScope.MIND, t.message ?: "GitHub skill import failed.", NoticeSeverity.ERROR)
            } finally {
                downloadedFile?.delete()
                downloadedDir?.deleteRecursively()
                _skillImporting.value = false
            }
        }
    }

    private fun formatImportedSkillsNotice(imported: List<SkillEntry>, sourceSuffix: String): String {
        if (imported.size == 1) {
            val skill = imported.first()
            val fileCountPart = if (skill.totalFileCount > 1) {
                " (${skill.totalFileCount} files)"
            } else {
                ""
            }
            return "Imported skill /${skill.slug}$fileCountPart$sourceSuffix"
        }
        val totalFiles = imported.sumOf { it.totalFileCount }
        return if (totalFiles > imported.size) {
            "Imported ${imported.size} skills ($totalFiles files)$sourceSuffix"
        } else {
            "Imported ${imported.size} skills$sourceSuffix"
        }
    }

    // ── Persona Management ───────────────────────────────────────────────────

    fun resolveAvailablePersonaSlug(requestedSlug: String?): String {
        val clean = requestedSlug?.trim()?.takeIf { it.isNotEmpty() } ?: BuiltinPersonas.SLUG_AGYNT
        val known = _personas.value
        if (known.isEmpty()) return clean
        return known.firstOrNull { it.slug == clean }?.slug ?: BuiltinPersonas.SLUG_AGYNT
    }

    fun applyActivePersonaScope(slug: String) {
        _activePersonaSlug.value = slug
        onActivePersonaSlugChanged(slug)
        val persona = _personas.value.firstOrNull { it.slug == slug }
        onActivePersonaToolGroupsChanged(persona?.enabledToolGroups)
    }

    suspend fun readPersonaInstructions(slug: String): String = withContext(ioDispatcher) {
        runCatching { workspaceManager.readPersonaInstructions(slug) }.getOrDefault("")
    }

    fun savePersona(
        existingPersonaId: String?,
        displayName: String,
        slugInput: String,
        description: String,
        iconKey: String,
        defaultModelId: String?,
        defaultThoughtLevel: String?,
        enabledToolGroups: Set<PhoneToolGroup>,
        instructions: String,
        switchAfterCreate: Boolean = false,
        allowedMcpServerIds: Set<String> = emptySet(),
    ) {
        scope.launch(ioDispatcher) {
            runCatching {
                val existing = existingPersonaId?.let { personaStore.getPersonaById(it) }
                val existingSlugs = personaStore.listPersonas().map { it.slug }.toSet()
                val resolvedSlug = if (existing != null) {
                    existing.slug
                } else {
                    val requested = slugInput.trim()
                    if (requested.isNotEmpty()) {
                        val valid = PersonaSlugValidator.requireValid(requested)
                        if (valid in existingSlugs) {
                            throw IllegalArgumentException("A persona with slug '$valid' already exists.")
                        }
                        valid
                    } else {
                        PersonaSlugValidator.uniqueSlug(displayName, existingSlugs)
                    }
                }
                val now = ConversationStore.nowIso()
                val record = PersonaRecord(
                    personaId = existing?.personaId ?: "persona_${UUID.randomUUID().toString().take(8)}",
                    slug = resolvedSlug,
                    displayName = displayName.trim().ifEmpty { resolvedSlug },
                    description = description.trim(),
                    iconKey = iconKey.ifBlank { PersonaRecord.ICON_AUTO_AWESOME },
                    defaultModelId = defaultModelId?.trim()?.takeIf { it.isNotEmpty() },
                    defaultThoughtLevel = defaultThoughtLevel?.trim()?.takeIf { it.isNotEmpty() },
                    enabledToolGroups = enabledToolGroups,
                    allowedMcpServerIds = allowedMcpServerIds,
                    promptFilePath = "personas/$resolvedSlug.md",
                    isBuiltin = existing?.isBuiltin ?: false,
                    updatedAt = now,
                    createdAt = existing?.createdAt ?: now,
                )
                val saved = personaStore.upsertPersona(record)
                workspaceManager.writePersonaAndSyncAgent(saved, instructions)
                refreshPersonasSync()
                if (saved.slug == _activePersonaSlug.value) {
                    onActivePersonaToolGroupsChanged(saved.enabledToolGroups)
                }
                onPersonaMcpAllowlistChanged()
                _memoryFiles.value = workspaceManager.listFiles()
                val msg = if (existing == null) {
                    "Created persona \"${saved.displayName}\"."
                } else {
                    "Updated persona \"${saved.displayName}\"."
                }
                emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
                if (existing == null && switchAfterCreate) {
                    withContext(Dispatchers.Main) {
                        onSwitchPersonaRequested(saved.slug)
                    }
                }
            }.onFailure { t ->
                emitNotice(NoticeScope.MIND, t.message ?: "Failed to save persona.", NoticeSeverity.ERROR)
            }
        }
    }

    fun duplicatePersona(personaId: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                val source = personaStore.getPersonaById(personaId)
                    ?: throw IllegalArgumentException("Persona not found.")
                val sourceInstructions = workspaceManager.readPersonaInstructions(source.slug)
                val duplicated = personaStore.duplicatePersona(personaId)
                    ?: throw IllegalStateException("Could not duplicate persona.")
                workspaceManager.writePersonaAndSyncAgent(duplicated, sourceInstructions)
                refreshPersonasSync()
                emitNotice(NoticeScope.MIND, "Duplicated as \"${duplicated.displayName}\".", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                emitNotice(NoticeScope.MIND, t.message ?: "Could not duplicate persona.", NoticeSeverity.ERROR)
            }
        }
    }

    fun deletePersona(personaId: String) {
        scope.launch(ioDispatcher) {
            runCatching {
                val target = personaStore.getPersonaById(personaId) ?: return@runCatching
                personaStore.deletePersona(personaId)
                workspaceManager.deletePersonaFiles(target.slug)
                refreshPersonasSync()
                if (_activePersonaSlug.value == target.slug) {
                    withContext(Dispatchers.Main) {
                        onEnsureLocalPersonaController(BuiltinPersonas.SLUG_AGYNT)
                    }
                }
                emitNotice(NoticeScope.MIND, "Deleted persona \"${target.displayName}\".", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                emitNotice(NoticeScope.MIND, t.message ?: "Could not delete persona.", NoticeSeverity.ERROR)
            }
        }
    }

    fun refreshPersonas() {
        scope.launch(ioDispatcher) { refreshPersonasSync() }
    }

    fun refreshPersonasSync() {
        val list = runCatching { personaStore.listPersonas() }.getOrDefault(emptyList())
        _personas.value = list
        val currentSlug = _activePersonaSlug.value
        val active = list.firstOrNull { it.slug == currentSlug }
            ?: list.firstOrNull { it.isDefaultAgynt }
        if (active != null) {
            onActivePersonaToolGroupsChanged(active.enabledToolGroups)
        }
    }

    // ── Sandbox File Browser & Quick Shell ───────────────────────────────────

    fun refreshSandboxDirectory(relativeDir: String = _sandboxState.value.currentDir) {
        scope.launch(ioDispatcher) {
            refreshSandboxDirectorySync(relativeDir, clearPreview = false)
        }
    }

    fun navigateSandboxDirectory(relativeDir: String) {
        sandboxPreviewJob?.cancel()
        sandboxPreviewJob = null
        sandboxPreviewSeq++
        scope.launch(ioDispatcher) {
            refreshSandboxDirectorySync(relativeDir, clearPreview = true)
        }
    }

    private fun refreshSandboxDirectorySync(relativeDir: String, clearPreview: Boolean) {
        _sandboxState.value = _sandboxState.value.copy(
            isLoading = true,
            errorMessage = null,
            selectedFilePath = if (clearPreview) null else _sandboxState.value.selectedFilePath,
            filePreview = if (clearPreview) null else _sandboxState.value.filePreview,
            previewError = if (clearPreview) null else _sandboxState.value.previewError,
        )
        runCatching {
            val entries = workspaceManager.listSandboxDirectory(relativeDir)
            val totalCount = workspaceManager.countSandboxEntries()
            entries to totalCount
        }.onSuccess { (entries, totalCount) ->
            val current = _sandboxState.value
            val keepPreview = !clearPreview && current.selectedFilePath != null &&
                entries.any { it.relativePath == current.selectedFilePath }
            _sandboxState.value = current.copy(
                currentDir = relativeDir.trim(),
                entries = entries,
                rootFileCount = totalCount,
                isLoading = false,
                errorMessage = null,
                selectedFilePath = if (keepPreview) current.selectedFilePath else null,
                filePreview = if (keepPreview) current.filePreview else null,
                previewError = if (keepPreview) current.previewError else null,
            )
        }.onFailure { err ->
            _sandboxState.value = _sandboxState.value.copy(
                isLoading = false,
                errorMessage = err.message?.takeIf { it.isNotBlank() }
                    ?: "Could not open workspace folder.",
            )
        }
    }

    fun openSandboxFilePreview(entry: SandboxFileEntry) {
        if (entry.isDirectory) {
            navigateSandboxDirectory(entry.relativePath)
            return
        }
        val current = _sandboxState.value
        if (current.selectedFilePath == entry.relativePath && (current.filePreview != null || current.previewError != null)) {
            closeSandboxFilePreview()
            return
        }
        sandboxPreviewJob?.cancel()
        val seq = ++sandboxPreviewSeq
        _sandboxState.value = current.copy(
            selectedFilePath = entry.relativePath,
            filePreview = null,
            previewLoading = true,
            previewError = null,
        )
        sandboxPreviewJob = scope.launch(ioDispatcher) {
            try {
                val preview = workspaceManager.readSandboxFilePreview(entry.relativePath)
                if (sandboxPreviewSeq == seq) {
                    _sandboxState.value = _sandboxState.value.copy(
                        filePreview = preview,
                        previewLoading = false,
                        previewError = null,
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (sandboxPreviewSeq == seq) {
                    _sandboxState.value = _sandboxState.value.copy(
                        filePreview = null,
                        previewLoading = false,
                        previewError = t.message?.takeIf { it.isNotBlank() }
                            ?: "Could not preview ${entry.name}.",
                    )
                }
            }
        }
    }

    fun closeSandboxFilePreview() {
        sandboxPreviewJob?.cancel()
        sandboxPreviewJob = null
        sandboxPreviewSeq++
        _sandboxState.value = _sandboxState.value.copy(
            selectedFilePath = null,
            filePreview = null,
            previewLoading = false,
            previewError = null,
        )
    }

    fun createSandboxFolder(folderName: String) {
        val currentDir = _sandboxState.value.currentDir
        scope.launch(ioDispatcher) {
            runCatching {
                val created = workspaceManager.createSandboxDirectory(currentDir, folderName)
                refreshSandboxDirectorySync(currentDir, clearPreview = false)
                emitNotice(NoticeScope.MIND, "Created folder ${created.name}", NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Could not create folder.", NoticeSeverity.ERROR)
            }
        }
    }

    fun uploadSandboxFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val currentDir = _sandboxState.value.currentDir
        scope.launch(ioDispatcher) {
            var uploadedCount = 0
            var lastUploadedName = ""
            var firstError: String? = null
            for (uri in uris) {
                runCatching {
                    val displayName = queryUriDisplayName(uri)?.takeIf { it.isNotBlank() }
                        ?: uri.lastPathSegment?.substringAfterLast('/')
                        ?: "uploaded-file"
                    val entry = app.contentResolver.openInputStream(uri)?.use { input ->
                        workspaceManager.uploadSandboxFile(currentDir, displayName, input)
                    } ?: throw IOException("Could not read selected file.")
                    uploadedCount++
                    lastUploadedName = entry.name
                }.onFailure { err ->
                    if (firstError == null) {
                        firstError = err.message ?: "Upload failed."
                    }
                }
            }
            refreshSandboxDirectorySync(currentDir, clearPreview = false)
            refreshMemoryFilesSync()
            if (uploadedCount > 0) {
                val msg = if (uploadedCount == 1) {
                    "Uploaded $lastUploadedName"
                } else {
                    "Uploaded $uploadedCount files"
                }
                emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
            } else if (firstError != null) {
                emitNotice(NoticeScope.MIND, firstError, NoticeSeverity.ERROR)
            }
        }
    }

    fun exportSandboxFile(relativePath: String, uri: Uri) {
        scope.launch(ioDispatcher) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    workspaceManager.exportSandboxFile(relativePath, out)
                } ?: throw IOException("Could not open export destination.")
                emitNotice(NoticeScope.MIND, "Exported ${relativePath.substringAfterLast('/')}", NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Export failed.", NoticeSeverity.ERROR)
            }
        }
    }

    fun prepareSandboxShareFile(
        relativePath: String,
        onReady: (File, String) -> Unit,
    ) {
        scope.launch(ioDispatcher) {
            runCatching {
                val exportsDir = File(app.cacheDir, "exports")
                val cached = workspaceManager.copySandboxFileToCache(relativePath, exportsDir)
                val mimeType = SandboxFileType.mimeTypeFor(cached.name)
                cached to mimeType
            }.onSuccess { (file, mimeType) ->
                withContext(Dispatchers.Main) {
                    onReady(file, mimeType)
                }
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Could not prepare file for sharing.", NoticeSeverity.ERROR)
            }
        }
    }

    fun renameSandboxEntry(relativePath: String, newName: String) {
        val currentDir = _sandboxState.value.currentDir
        scope.launch(ioDispatcher) {
            runCatching {
                val renamed = workspaceManager.renameSandboxEntry(relativePath, newName)
                val wasSelected = _sandboxState.value.selectedFilePath == relativePath
                refreshSandboxDirectorySync(currentDir, clearPreview = wasSelected)
                refreshMemoryFilesSync()
                emitNotice(NoticeScope.MIND, "Renamed to ${renamed.name}", NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Could not rename entry.", NoticeSeverity.ERROR)
            }
        }
    }

    fun deleteSandboxEntry(relativePath: String) {
        val currentDir = _sandboxState.value.currentDir
        scope.launch(ioDispatcher) {
            runCatching {
                val backup = workspaceManager.deleteSandboxEntry(relativePath)
                val wasSelected = _sandboxState.value.selectedFilePath == relativePath
                refreshSandboxDirectorySync(currentDir, clearPreview = wasSelected)
                refreshMemoryFilesSync()
                if (backup != null) {
                    onPendingUndoAction(
                        PendingUndoAction.SandboxFile(
                            relativePath = backup.relativePath,
                            bytes = backup.bytes,
                        ),
                    )
                } else {
                    emitNotice(NoticeScope.MIND, "Deleted $relativePath", NoticeSeverity.SUCCESS)
                }
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Could not delete entry.", NoticeSeverity.ERROR)
            }
        }
    }

    fun restoreDeletedSandboxFile(relativePath: String, bytes: ByteArray) {
        workspaceManager.restoreDeletedSandboxFile(relativePath, bytes)
        refreshSandboxDirectorySync(_sandboxState.value.currentDir, clearPreview = false)
        refreshMemoryFilesSync()
        emitNotice(NoticeScope.MIND, "Restored $relativePath", NoticeSeverity.SUCCESS)
    }

    fun setQuickShellTimeout(timeoutSeconds: Int) {
        val clamped = timeoutSeconds.coerceIn(5, 120)
        _sandboxState.value = _sandboxState.value.copy(shellTimeoutSeconds = clamped)
    }

    fun clearQuickShellOutput() {
        _sandboxState.value = _sandboxState.value.copy(lastShellResult = null)
    }

    fun runQuickShellCommand(
        command: String,
        timeoutSeconds: Int = _sandboxState.value.shellTimeoutSeconds,
    ) {
        val cleanCommand = command.trim()
        if (cleanCommand.isEmpty()) return
        val clampedTimeout = timeoutSeconds.coerceIn(5, 120)
        val currentDir = _sandboxState.value.currentDir
        val guestCwd = runCatching { workspaceManager.guestPathForRelativeDir(currentDir) }
            .getOrDefault(AgyCliContract.GUEST_WORKSPACE)
        val updatedHistory = (listOf(cleanCommand) + _sandboxState.value.shellHistory.filterNot { it == cleanCommand })
            .take(MAX_SHELL_HISTORY)

        quickShellJob?.cancel()
        _sandboxState.value = _sandboxState.value.copy(
            shellRunning = true,
            shellTimeoutSeconds = clampedTimeout,
            shellHistory = updatedHistory,
        )

        quickShellJob = scope.launch(ioDispatcher) {
            val startedNs = System.nanoTime()
            val result = try {
                val procResult = runtimeManager.runProotOneShot(
                    command = listOf("/bin/sh", "-c", cleanCommand),
                    guestCwd = guestCwd,
                    timeoutMs = clampedTimeout * 1000L,
                )
                val durationMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                QuickShellResult(
                    command = cleanCommand,
                    guestCwd = guestCwd,
                    exitCode = procResult.exitCode,
                    durationMs = durationMs,
                    stdout = SecretRedactor.redact(procResult.stdout).take(MAX_SHELL_DISPLAY_CHARS),
                    stderr = SecretRedactor.redact(procResult.stderr).take(MAX_SHELL_DISPLAY_CHARS),
                    timedOut = procResult.timedOut,
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                val durationMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                QuickShellResult(
                    command = cleanCommand,
                    guestCwd = guestCwd,
                    exitCode = -1,
                    durationMs = durationMs,
                    stdout = "",
                    stderr = SecretRedactor.redact(t.message ?: "Command failed to start."),
                    timedOut = false,
                )
            }
            _sandboxState.value = _sandboxState.value.copy(
                shellRunning = false,
                lastShellResult = result,
            )
            refreshSandboxDirectorySync(currentDir, clearPreview = false)
            refreshMemoryFilesSync()
        }
    }

    companion object {
        private const val MAX_SHELL_HISTORY = 10
        private const val MAX_SHELL_DISPLAY_CHARS = 64 * 1024
    }
}
