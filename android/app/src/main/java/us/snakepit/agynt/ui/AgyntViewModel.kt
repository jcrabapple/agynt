package us.snakepit.agynt.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.IdleProcessReaper
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.theme.AgyntThemePreset
import java.util.UUID

class AgyntViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AgyntApp
    private val runtimeManager = app.runtimeManager
    private val authFlow = app.authFlow
    private val conversationStore = app.conversationStore
    private val permissionRuleStore = app.permissionRuleStore
    private val shareInboxStore = app.shareInboxStore
    private val workspaceManager = app.workspaceManager
    private val preferences = app.preferences
    private val foregroundTracker = app.foregroundTracker
    private val actionGuardBroker = app.actionGuardBroker

    private val transport = LocalProotAcpTransport(
        runtimeManager = runtimeManager,
        agentName = AgyCliContract.GUEST_AGENT_NAME,
        guestCwd = AgyCliContract.GUEST_WORKSPACE,
        onBeforeConnect = { app.syncMcpConfig() },
    )
    private val sessionController = AcpSessionController(
        transport = transport,
        target = ExecutionTarget.LocalAssistant(AgyCliContract.GUEST_WORKSPACE),
        clientName = "agynt-android",
        clientVersion = BuildConfig.VERSION_NAME,
        scope = viewModelScope,
    )

    private val idleReaper = IdleProcessReaper(
        scope = viewModelScope,
        timeoutMsProvider = { preferences.idleTimeoutMinutes.value * 60_000L },
        onTimeout = { sleepRuntimeNow() },
    )

    val bootstrapState: StateFlow<BootstrapState> = runtimeManager.state
    val authState: StateFlow<AuthUiState> = authFlow.state
    val bootstrapLogs: StateFlow<List<String>> = runtimeManager.logLines
    val sessionState: StateFlow<SessionUiState> = sessionController.state
    val themePreset: StateFlow<AgyntThemePreset> = preferences.themePreset
    val keepaliveEnabled: StateFlow<Boolean> = preferences.keepaliveEnabled
    val idleTimeoutMinutes: StateFlow<Int> = preferences.idleTimeoutMinutes
    val enabledToolGroups: StateFlow<Set<PhoneToolGroup>> = preferences.enabledToolGroups
    val pendingActionGuard: StateFlow<PendingActionGuard?> = actionGuardBroker.pendingGuard

    val mcpPort: Int
        get() = app.mcpServer.port

    private val _disableSeccomp = MutableStateFlow(runtimeManager.disableSeccomp)
    val disableSeccomp: StateFlow<Boolean> = _disableSeccomp.asStateFlow()

    private val _currentTab = MutableStateFlow(AgyntTab.CHAT)
    val currentTab: StateFlow<AgyntTab> = _currentTab.asStateFlow()

    private val _conversations = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val conversations: StateFlow<List<ConversationRecord>> = _conversations.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _activeDraft = MutableStateFlow("")
    val activeDraft: StateFlow<String> = _activeDraft.asStateFlow()

    private val _runtimeAwake = MutableStateFlow(false)
    val runtimeAwake: StateFlow<Boolean> = _runtimeAwake.asStateFlow()

    private val _memoryFiles = MutableStateFlow<List<MemoryFileEntry>>(emptyList())
    val memoryFiles: StateFlow<List<MemoryFileEntry>> = _memoryFiles.asStateFlow()

    private val _memorySearchResults = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    val memorySearchResults: StateFlow<List<MemorySearchHit>> = _memorySearchResults.asStateFlow()

    private val _permissionRules = MutableStateFlow<List<PermissionRuleRecord>>(emptyList())
    val permissionRules: StateFlow<List<PermissionRuleRecord>> = _permissionRules.asStateFlow()

    private val _pendingShare = MutableStateFlow<PendingSharePayload?>(null)
    val pendingShare: StateFlow<PendingSharePayload?> = _pendingShare.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var lastPersistedSignature: String = ""

    init {
        viewModelScope.launch {
            refreshConversations()
            refreshMemoryFiles()
            refreshPermissionRules()
        }
        viewModelScope.launch {
            bootstrapState.collect { state ->
                if (state is BootstrapState.Ready) {
                    refreshMemoryFiles()
                    refreshConversations()
                    refreshPermissionRules()
                }
            }
        }
        viewModelScope.launch {
            combine(sessionState, pendingActionGuard) { st, guard -> st to guard }
                .collect { (st, guard) ->
                    val connected = st.transportState is TransportState.Connected
                    _runtimeAwake.value = connected

                    val activeId = _activeConversationId.value
                    val needsApproval = guard != null || st.status == "awaiting_approval"
                    val busy = needsApproval || st.status == "streaming" || st.status == "connecting"

                    if (busy && preferences.keepaliveEnabled.value) {
                        idleReaper.markBusy()
                        AgyntSessionService.startOrUpdate(
                            context = app,
                            title = st.title.ifBlank { "Agynt" },
                            subtitle = if (needsApproval) "Waiting for your approval" else "Thinking on-device...",
                            needsAttention = needsApproval,
                        )
                    } else {
                        AgyntSessionService.stop(app)
                        if (connected && !foregroundTracker.isInForeground.value) {
                            idleReaper.markIdle()
                        } else {
                            idleReaper.markBusy()
                        }
                    }

                    if (activeId != null && (st.items.isNotEmpty() || st.sessionId != null)) {
                        persistActiveConversation(activeId, st)
                    }
                }
        }
        viewModelScope.launch {
            foregroundTracker.isInForeground.collect { inForeground ->
                val st = sessionState.value
                val busy = pendingActionGuard.value != null ||
                    st.status == "streaming" ||
                    st.status == "connecting" ||
                    st.status == "awaiting_approval"
                if (inForeground || busy) {
                    idleReaper.markBusy()
                } else if (st.transportState is TransportState.Connected) {
                    idleReaper.markIdle()
                }
            }
        }
        initializeOnLaunch()
    }

    fun initializeOnLaunch() {
        viewModelScope.launch {
            runtimeManager.initializeOnLaunch()
        }
    }

    fun startBootstrap() {
        viewModelScope.launch {
            runtimeManager.bootstrap()
        }
    }

    fun setDisableSeccomp(enabled: Boolean) {
        runtimeManager.disableSeccomp = enabled
        _disableSeccomp.value = enabled
    }

    fun startSignIn() {
        authFlow.startLogin()
    }

    fun submitAuthCode(code: String) {
        viewModelScope.launch {
            authFlow.submitCode(code)
        }
    }

    fun cancelSignIn() {
        authFlow.cancel()
    }

    fun selectTab(tab: AgyntTab) {
        _currentTab.value = tab
        if (tab == AgyntTab.MIND) {
            refreshMemoryFiles()
            refreshPermissionRules()
            viewModelScope.launch { runtimeManager.refreshReadyState() }
        }
    }

    fun handleIncomingShare(payload: PendingSharePayload) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = shareInboxStore.addShare(
                subject = payload.subject,
                textContent = payload.text,
                mimeType = payload.mimeType,
                sourceUri = payload.uris.firstOrNull()?.toString(),
            )
            _pendingShare.value = payload.copy(shareId = saved.shareId)
        }
    }

    fun dismissPendingShare() {
        _pendingShare.value = null
    }

    fun askAgyntAboutShare(payload: PendingSharePayload, instruction: String) {
        _pendingShare.value = null
        val content = payload.formattedText().ifBlank { payload.uris.joinToString("\n") { it.toString() } }
        val prompt = buildString {
            if (instruction.isNotBlank()) {
                appendLine(instruction.trim())
                appendLine()
            }
            append(content)
        }
        payload.shareId?.let { id ->
            viewModelScope.launch(Dispatchers.IO) { shareInboxStore.markConsumed(id) }
        }
        _currentTab.value = AgyntTab.CHAT
        startNewConversation(prompt)
    }

    fun saveShareToNotes(payload: PendingSharePayload) {
        _pendingShare.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val title = payload.subject?.ifBlank { null } ?: "Shared Clipping"
            val body = buildString {
                appendLine("# $title")
                appendLine()
                val text = payload.formattedText()
                if (text.isNotBlank()) appendLine(text)
                if (payload.uris.isNotEmpty()) {
                    appendLine()
                    payload.uris.forEach { appendLine("- $it") }
                }
            }
            val created = workspaceManager.createNote(title, body)
            payload.shareId?.let { shareInboxStore.markSavedToNote(it, created.relativePath) }
            _memoryFiles.value = workspaceManager.listFiles()
            _statusMessage.value = "Saved to ${created.relativePath}"
            _currentTab.value = AgyntTab.MIND
        }
    }

    fun startNewConversation(initialPrompt: String? = null) {
        val convId = "conv_${UUID.randomUUID().toString().take(12)}"
        val now = ConversationStore.nowIso()
        val record = ConversationRecord(
            conversationId = convId,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            title = "New Chat",
            preview = "",
            status = "idle",
            updatedAt = now,
            createdAt = now,
        )
        _activeConversationId.value = convId
        _activeDraft.value = ""
        lastPersistedSignature = ""
        sessionController.restoreCachedView(
            acpSessionId = null,
            title = "New Chat",
            items = emptyList(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.upsertConversation(record)
            refreshConversations()
            if (!initialPrompt.isNullOrBlank()) {
                sendPrompt(initialPrompt)
            }
        }
    }

    fun openConversation(conversationId: String) {
        viewModelScope.launch {
            val (record, messages, draft) = withContext(Dispatchers.IO) {
                Triple(
                    conversationStore.getConversation(conversationId),
                    conversationStore.loadMessages(conversationId),
                    conversationStore.loadDraft(conversationId),
                )
            }
            if (record == null) return@launch
            _activeConversationId.value = record.conversationId
            _activeDraft.value = draft
            lastPersistedSignature = ""
            sessionController.restoreCachedView(
                acpSessionId = record.acpSessionId,
                title = record.title,
                items = messages,
            )
        }
    }

    fun backToHub() {
        val activeId = _activeConversationId.value
        if (activeId != null) {
            val currentDraft = _activeDraft.value
            viewModelScope.launch(Dispatchers.IO) {
                conversationStore.saveDraft(activeId, currentDraft)
                refreshConversations()
            }
        }
        _activeConversationId.value = null
    }

    fun onDraftChange(text: String) {
        _activeDraft.value = text
        val activeId = _activeConversationId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.saveDraft(activeId, text)
        }
    }

    fun sendPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val activeId = _activeConversationId.value ?: run {
            startNewConversation(trimmed)
            return
        }
        _activeDraft.value = ""
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                conversationStore.clearDraft(activeId)
            }
            val record = withContext(Dispatchers.IO) {
                conversationStore.getConversation(activeId)
            }
            try {
                val sid = sessionController.attachOrResume(
                    acpSessionId = record?.acpSessionId ?: sessionState.value.sessionId,
                    cwd = AgyCliContract.GUEST_WORKSPACE,
                )
                withContext(Dispatchers.IO) {
                    val existing = conversationStore.getConversation(activeId)
                    if (existing != null && existing.acpSessionId != sid) {
                        conversationStore.upsertConversation(
                            existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()),
                        )
                    }
                }
                sessionController.sendPrompt(trimmed)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Failed to start local agy session."
            }
        }
    }

    fun cancelTurn() {
        actionGuardBroker.cancelAll()
        viewModelScope.launch {
            sessionController.cancelTurn()
        }
    }

    fun selectConfigOption(configId: String, value: String) {
        viewModelScope.launch {
            try {
                if (sessionState.value.transportState !is TransportState.Connected) {
                    val activeId = _activeConversationId.value
                    val record = if (activeId != null) {
                        withContext(Dispatchers.IO) { conversationStore.getConversation(activeId) }
                    } else null
                    sessionController.attachOrResume(record?.acpSessionId, AgyCliContract.GUEST_WORKSPACE)
                }
                sessionController.setConfigOption(configId, value)
            } catch (t: Throwable) {
                _statusMessage.value = t.message ?: "Failed to update model setting."
            }
        }
    }

    fun renameConversation(conversationId: String, title: String) {
        val clean = title.trim().ifEmpty { return }
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.updateTitle(conversationId, clean)
            if (_activeConversationId.value == conversationId) {
                sessionController.restoreCachedView(
                    acpSessionId = sessionState.value.sessionId,
                    title = clean,
                    items = sessionState.value.items,
                )
            }
            refreshConversations()
        }
    }

    fun togglePinConversation(conversationId: String, pinned: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.setPinned(conversationId, pinned)
            refreshConversations()
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            conversationStore.deleteConversation(conversationId)
            if (_activeConversationId.value == conversationId) {
                _activeConversationId.value = null
            }
            refreshConversations()
        }
    }

    fun resolvePermission(requestId: String, decision: PermissionDecision, optionId: String? = null) {
        sessionController.resolvePermission(requestId, decision, optionId)
    }

    fun resolveQuestion(requestId: String, action: String, content: Map<String, JsonElement>) {
        sessionController.resolveQuestion(requestId, action, content)
    }

    fun resolveActionGuard(requestId: String, decision: ActionGuardDecision) {
        actionGuardBroker.resolve(requestId, decision)
        if (decision == ActionGuardDecision.ALLOW_ALWAYS) {
            viewModelScope.launch(Dispatchers.IO) { refreshPermissionRules() }
        }
    }

    fun setToolGroupEnabled(group: PhoneToolGroup, enabled: Boolean) {
        preferences.setToolGroupEnabled(group, enabled)
    }

    fun revokePermissionRule(ruleId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            permissionRuleStore.deleteRule(ruleId)
            refreshPermissionRules()
            _statusMessage.value = "Permission rule revoked."
        }
    }

    fun refreshMemoryFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            _memoryFiles.value = runCatching { workspaceManager.listFiles() }.getOrDefault(emptyList())
        }
    }

    fun readMemoryFile(relativePath: String): String =
        runCatching { workspaceManager.readFile(relativePath) }.getOrDefault("")

    fun saveMemoryFile(relativePath: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.writeFile(relativePath, content)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Saved $relativePath"
            }.onFailure {
                _statusMessage.value = it.message ?: "Save failed."
            }
        }
    }

    fun createNote(title: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val created = workspaceManager.createNote(title, content)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Created ${created.relativePath}"
            }.onFailure {
                _statusMessage.value = it.message ?: "Could not create note."
            }
        }
    }

    fun deleteMemoryFile(relativePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                workspaceManager.deleteFile(relativePath)
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Deleted $relativePath"
            }.onFailure {
                _statusMessage.value = it.message ?: "Could not delete file."
            }
        }
    }

    fun searchMemory(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _memorySearchResults.value = runCatching { workspaceManager.search(query) }.getOrDefault(emptyList())
        }
    }

    fun exportMemoryZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.contentResolver.openOutputStream(uri)?.use { out ->
                    workspaceManager.exportZip(out)
                } ?: throw IllegalStateException("Could not open export destination.")
                _statusMessage.value = "Exported $count memory file(s)."
            }.onFailure {
                _statusMessage.value = it.message ?: "Export failed."
            }
        }
    }

    fun importMemoryZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.contentResolver.openInputStream(uri)?.use { input ->
                    workspaceManager.importZip(input)
                } ?: throw IllegalStateException("Could not open selected zip file.")
                _memoryFiles.value = workspaceManager.listFiles()
                _statusMessage.value = "Imported $count memory file(s)."
            }.onFailure {
                _statusMessage.value = it.message ?: "Import failed."
            }
        }
    }

    fun setThemePreset(preset: AgyntThemePreset) {
        preferences.setThemePreset(preset)
    }

    fun setKeepaliveEnabled(enabled: Boolean) {
        preferences.setKeepaliveEnabled(enabled)
        if (!enabled) {
            AgyntSessionService.stop(app)
        }
    }

    fun setIdleTimeoutMinutes(minutes: Int) {
        preferences.setIdleTimeoutMinutes(minutes)
        if (minutes == 0) {
            idleReaper.cancel()
        } else if (!foregroundTracker.isInForeground.value && sessionState.value.transportState is TransportState.Connected) {
            idleReaper.markIdle()
        }
    }

    fun sleepRuntimeNow() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            sessionController.disconnectPreservingView()
            AgyntSessionService.stop(app)
            _runtimeAwake.value = false
            _statusMessage.value = "Local runtime put to sleep."
        }
    }

    fun updateAgyCli() {
        viewModelScope.launch {
            _statusMessage.value = "Updating Antigravity CLI..."
            sessionController.disconnectPreservingView()
            val res = runtimeManager.updateAgyCli()
            _statusMessage.value = if (res.exitCode == 0) {
                "Antigravity CLI updated."
            } else {
                "Update exited ${res.exitCode}."
            }
        }
    }

    fun pruneOldBackups() {
        viewModelScope.launch {
            val removed = runtimeManager.pruneOldBackups()
            _statusMessage.value = "Pruned $removed old backup file(s)."
        }
    }

    fun compactConversations() {
        viewModelScope.launch {
            val res = runtimeManager.compactConversations()
            _statusMessage.value = if (res.exitCode == 0) {
                "Conversations compacted."
            } else {
                "Compaction exited ${res.exitCode}."
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            idleReaper.cancel()
            actionGuardBroker.cancelAll()
            AgyntSessionService.stop(app)
            sessionController.closeSession()
            _activeConversationId.value = null
            authFlow.cancel()
            runtimeManager.signOut()
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    val hasPromptedNotifications: Boolean
        get() = preferences.hasPromptedNotifications

    fun markNotificationsPrompted() {
        preferences.markNotificationsPrompted()
    }

    private fun refreshConversations() {
        _conversations.value = conversationStore.listConversations(ConversationRecord.MODE_ASSISTANT_LOCAL)
    }

    private fun refreshPermissionRules() {
        _permissionRules.value = permissionRuleStore.listRules(AgyntApp.MCP_RULE_SCOPE)
    }

    private fun persistActiveConversation(conversationId: String, st: SessionUiState) {
        val lastItemText = st.items.lastOrNull()?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                is TimelineItem.SystemNotice -> it.message
                else -> ""
            }
        }.orEmpty()
        val sig = "$conversationId|${st.sessionId}|${st.title}|${st.status}|${st.items.size}|${lastItemText.length}"
        if (sig == lastPersistedSignature) return
        lastPersistedSignature = sig

        val preview = st.items.lastOrNull {
            it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
        }?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text
                else -> ""
            }
        }.orEmpty().replace('\n', ' ').trim().take(140)

        viewModelScope.launch(Dispatchers.IO) {
            val existing = conversationStore.getConversation(conversationId)
            val now = ConversationStore.nowIso()
            val derivedTitle = when {
                st.title.isNotBlank() && st.title != "New Chat" -> st.title
                existing != null && existing.title != "New Chat" -> existing.title
                else -> st.items.firstOrNull { it is TimelineItem.UserMessage }
                    ?.let { (it as TimelineItem.UserMessage).text.replace('\n', ' ').trim().take(48) }
                    ?.ifBlank { "New Chat" }
                    ?: "New Chat"
            }
            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = conversationId,
                    mode = existing?.mode ?: ConversationRecord.MODE_ASSISTANT_LOCAL,
                    hostId = existing?.hostId,
                    projectId = existing?.projectId,
                    acpSessionId = st.sessionId ?: existing?.acpSessionId,
                    workspacePath = existing?.workspacePath ?: AgyCliContract.GUEST_WORKSPACE,
                    title = derivedTitle,
                    preview = preview,
                    status = st.status,
                    modelId = st.configOptions.firstOrNull { it.id == "model" }?.currentValue ?: existing?.modelId,
                    thoughtLevel = st.configOptions.firstOrNull { it.id == "thought_level" }?.currentValue ?: existing?.thoughtLevel,
                    agentId = existing?.agentId ?: AgyCliContract.GUEST_AGENT_NAME,
                    parentConversationId = existing?.parentConversationId,
                    isPinned = existing?.isPinned ?: false,
                    updatedAt = now,
                    createdAt = existing?.createdAt ?: now,
                ),
            )
            if (st.items.isNotEmpty()) {
                conversationStore.replaceMessages(conversationId, st.items)
            }
            refreshConversations()
        }
    }

    override fun onCleared() {
        idleReaper.cancel()
        actionGuardBroker.cancelAll()
        AgyntSessionService.stop(app)
        authFlow.cancel()
        super.onCleared()
    }
}
