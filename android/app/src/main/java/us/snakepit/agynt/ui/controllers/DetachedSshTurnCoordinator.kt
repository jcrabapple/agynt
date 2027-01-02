package us.snakepit.agynt.ui.controllers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.ChatErrorMapper
import us.snakepit.agynt.acp.AssistantVersionMeta
import us.snakepit.agynt.acp.ChatRecoveryState
import us.snakepit.agynt.acp.CloudStreamEvent
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationPersistSnapshot
import us.snakepit.agynt.data.ConversationPersistenceScheduler
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteGitCheckpointManager
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshExecResult
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal data class DetachedTurnMappedFailure(
    val notice: TimelineItem.SystemNotice,
    val recoveryState: ChatRecoveryState,
)

/**
 * Coordinates all `SERVER_DETACHED` SSH turns (both interactive detached mode and
 * background MCP handoffs) using `StringBuilder` chunk coalescing (no O(L^2) string
 * concatenation), tool-card correlation, and shared [ChatErrorMapper] recovery mapping.
 */
class DetachedSshTurnCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sshClient: SshClientManager,
    private val conversationStore: ConversationStore,
    private val persistenceScheduler: ConversationPersistenceScheduler,
    private val loadAuthForHost: suspend (RemoteHostRecord) -> SshAuthConfig?,
    private val isActiveConversation: (String) -> Boolean,
    private val readSessionState: () -> SessionUiState,
    private val writeSessionState: (SessionUiState) -> Unit,
    private val writeChatRecoveryState: (ChatRecoveryState?) -> Unit,
    private val onClearDraftAfterDispatch: (conversationId: String, prompt: String) -> Unit,
    private val onPreserveDraftOnFailure: suspend (conversationId: String, prompt: String) -> Unit,
    private val onUpdateHandoffCardStatus: (conversationId: String, status: String) -> Unit,
    private val onShouldDistill: (conversationId: String) -> Boolean,
    private val onDistillSession: () -> Unit,
    private val onRefreshAfterHandoff: suspend () -> Unit,
    private val flushDelayMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val onBackgroundHandoffCompleted: (
        conversationId: String,
        targetLabel: String,
        status: String,
        state: SessionUiState,
    ) -> Unit = { convId, _, status, _ -> onUpdateHandoffCardStatus(convId, status) },
    private val detachedTurnExecutor: suspend (
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        acpSessionId: String?,
        prompt: String,
        onSessionId: (String) -> Unit,
        onToolEvent: (CloudStreamEvent) -> Unit,
        onTextDelta: (String) -> Unit,
    ) -> SshExecResult = { host, auth, workspacePath, acpSessionId, prompt, onSessionId, onToolEvent, onTextDelta ->
        sshClient.runDetachedServerTurn(
            host = host,
            auth = auth,
            workspacePath = workspacePath,
            acpSessionId = acpSessionId,
            prompt = prompt,
            onSessionId = onSessionId,
            onToolEvent = onToolEvent,
            onTextDelta = onTextDelta,
        )
    },
    private val remoteGitCheckpointManagerProvider: (() -> RemoteGitCheckpointManager)? = null,
) {
    private val jobsByConversation = ConcurrentHashMap<String, Job>()

    fun isDetachedTurnActive(conversationId: String? = null): Boolean {
        return if (conversationId == null) {
            jobsByConversation.values.any { it.isActive }
        } else {
            jobsByConversation[conversationId]?.isActive == true
        }
    }

    fun cancelTurn(conversationId: String) {
        jobsByConversation.remove(conversationId)?.cancel()
    }

    fun cancelActiveTurn(conversationId: String? = null) {
        if (conversationId != null) {
            cancelTurn(conversationId)
            return
        }
        val snapshot = jobsByConversation.entries.toList()
        snapshot.forEach { (convId, job) ->
            jobsByConversation.remove(convId, job)
            job.cancel()
        }
    }

    private fun trackJob(conversationId: String, job: Job): Job {
        jobsByConversation[conversationId] = job
        job.invokeOnCompletion {
            jobsByConversation.remove(conversationId, job)
        }
        return job
    }

    fun runInteractiveDetachedTurn(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        existingSid: String?,
        prompt: String,
        wirePrompt: String = prompt,
        assistantVersionMeta: AssistantVersionMeta? = null,
        clearDraft: Boolean = true,
    ): Job {
        cancelTurn(conversationId)
        if (clearDraft) {
            onClearDraftAfterDispatch(conversationId, prompt)
        }
        val userItem = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(8)}", prompt)
        val baseItems = readSessionState().items + userItem
        if (isActiveConversation(conversationId)) {
            writeSessionState(
                readSessionState().copy(
                    items = baseItems,
                    status = "streaming",
                    errorMessage = null,
                ),
            )
        }
        val job = scope.launch {
            executeDetachedTurn(
                conversationId = conversationId,
                host = host,
                auth = auth,
                workspace = workspace,
                existingSid = existingSid,
                prompt = prompt,
                wirePrompt = wirePrompt,
                initialItems = baseItems,
                isHandoffBackground = false,
                assistantVersionMeta = assistantVersionMeta,
            )
        }
        return trackJob(conversationId, job)
    }

    fun runBackgroundHandoffTurn(
        conversationId: String,
        host: RemoteHostRecord,
        workspace: String,
        prompt: String,
        wirePrompt: String,
        userMessage: TimelineItem.UserMessage,
        existingSid: String? = null,
        priorItems: List<TimelineItem> = emptyList(),
    ): Job {
        cancelTurn(conversationId)
        val initialItems = priorItems + userMessage
        val job = scope.launch {
            withContext(ioDispatcher) {
                if (priorItems.isNotEmpty()) {
                    conversationStore.replaceMessages(conversationId, initialItems)
                }
                onRefreshAfterHandoff()
            }
            val auth = loadAuthForHost(host)
            if (auth == null) {
                val target = ExecutionTarget.RemoteSsh(host.hostId, workspace, RemoteAttachMode.SERVER_DETACHED)
                val failure = mapFailure(
                    throwable = null,
                    rawError = "SSH key not found in vault.",
                    hadPartialOutput = false,
                    hasDraft = false,
                    target = target,
                )
                val finalItems = initialItems + failure.notice
                val errState = SessionUiState(
                    sessionId = existingSid,
                    target = target,
                    title = workspace.trimEnd('/').substringAfterLast('/').ifEmpty { host.label },
                    items = finalItems,
                    status = "error",
                    errorMessage = failure.notice.message,
                )
                withContext(ioDispatcher + NonCancellable) {
                    conversationStore.replaceMessages(conversationId, finalItems)
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(status = "error", updatedAt = ConversationStore.nowIso()),
                        )
                    }
                    onRefreshAfterHandoff()
                }
                if (isActiveConversation(conversationId)) {
                    writeSessionState(
                        readSessionState().copy(
                            items = finalItems,
                            status = "error",
                            errorMessage = failure.notice.message,
                        ),
                    )
                    writeChatRecoveryState(failure.recoveryState)
                }
                onBackgroundHandoffCompleted(conversationId, host.label, "error", errState)
                return@launch
            }
            executeDetachedTurn(
                conversationId = conversationId,
                host = host,
                auth = auth,
                workspace = workspace,
                existingSid = existingSid,
                prompt = prompt,
                wirePrompt = wirePrompt,
                initialItems = initialItems,
                isHandoffBackground = true,
            )
        }
        return trackJob(conversationId, job)
    }

    private suspend fun executeDetachedTurn(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        existingSid: String?,
        prompt: String,
        wirePrompt: String,
        initialItems: List<TimelineItem>,
        isHandoffBackground: Boolean,
        assistantVersionMeta: AssistantVersionMeta? = null,
    ) {
        val textCoalescer = SshClientManager.DetachedTextCoalescer()
        val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
        val toolItemsLock = Any()
        val toolItems = ArrayList<TimelineItem.ToolCallBlock>()
        val toolIndexById = HashMap<String, Int>()
        val activeToolIdByTitle = HashMap<String, String>()
        var toolSeq = 0
        val sidRef = AtomicReference(existingSid)
        var flushJob: Job? = null

        fun buildCurrentItems(includeAssistant: Boolean = true): List<TimelineItem> {
            val toolsSnapshot = synchronized(toolItemsLock) { toolItems.toList() }
            val text = textCoalescer.snapshot()
            val out = ArrayList<TimelineItem>(initialItems.size + toolsSnapshot.size + 1)
            out.addAll(initialItems)
            out.addAll(toolsSnapshot)
            if (includeAssistant && text.isNotEmpty()) {
                out.add(
                    TimelineItem.AssistantMessage(
                        id = assistantId,
                        text = text,
                        versionGroupId = assistantVersionMeta?.groupId,
                        versionIndex = assistantVersionMeta?.versionIndex ?: 1,
                        versionCount = assistantVersionMeta?.versionCount ?: 1,
                    ),
                )
            }
            return out
        }

        fun publishStreamingState() {
            if (!isActiveConversation(conversationId)) return
            val snapshotItems = buildCurrentItems(includeAssistant = true)
            writeSessionState(
                readSessionState().copy(
                    sessionId = sidRef.get(),
                    items = snapshotItems,
                    status = "streaming",
                    errorMessage = null,
                ),
            )
        }

        fun scheduleFlush() {
            if (flushJob?.isActive == true) return
            flushJob = scope.launch {
                delay(flushDelayMs)
                if (textCoalescer.flushIfDirty() != null) {
                    publishStreamingState()
                }
            }
        }

        fun applyToolEvent(ev: CloudStreamEvent) {
            val title = ev.toolTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val status = ev.toolStatus ?: "completed"
            val isTerminal = status.lowercase() in TERMINAL_TOOL_STATUSES
            val explicitId = ev.toolCallId?.trim()?.takeIf { it.isNotEmpty() }
            synchronized(toolItemsLock) {
                val callId = if (explicitId != null) {
                    val stableId = "detached_tc_$explicitId"
                    if (isTerminal) {
                        activeToolIdByTitle.remove(title)
                    } else {
                        activeToolIdByTitle[title] = stableId
                    }
                    stableId
                } else {
                    val active = activeToolIdByTitle[title]
                    if (active != null) {
                        if (isTerminal) activeToolIdByTitle.remove(title)
                        active
                    } else {
                        val fresh = "detached_tc_${++toolSeq}"
                        if (!isTerminal) activeToolIdByTitle[title] = fresh
                        fresh
                    }
                }
                val idx = toolIndexById[callId]
                if (idx != null) {
                    val prev = toolItems[idx]
                    toolItems[idx] = prev.copy(
                        title = title,
                        status = status,
                        detail = ev.toolDetail ?: prev.detail,
                    )
                } else {
                    toolIndexById[callId] = toolItems.size
                    toolItems.add(
                        TimelineItem.ToolCallBlock(
                            id = "tc_${UUID.randomUUID().toString().take(8)}",
                            toolCallId = callId,
                            title = title,
                            kind = "tool",
                            status = status,
                            detail = ev.toolDetail.orEmpty(),
                        ),
                    )
                }
            }
            publishStreamingState()
        }

        val turnMessageId = initialItems.lastOrNull { it is TimelineItem.UserMessage }?.id
            ?: "u_${UUID.randomUUID().toString().take(8)}"
        val checkpointMgr = remoteGitCheckpointManagerProvider?.invoke()
        val preSnapshot = checkpointMgr?.capturePreTurnSnapshot(
            host = host,
            auth = auth,
            workspacePath = workspace,
            conversationId = conversationId,
            turnKey = turnMessageId,
        )
        if (checkpointMgr != null && preSnapshot != null) {
            checkpointMgr.persistPreTurnCheckpoint(
                conversationId = conversationId,
                turnMessageId = turnMessageId,
                host = host,
                auth = auth,
                workspacePath = workspace,
                snapshot = preSnapshot,
            )
        }

        val outcome = try {
            runCatching {
                detachedTurnExecutor(
                    host,
                    auth,
                    workspace,
                    existingSid,
                    wirePrompt,
                    { sidRef.set(it) },
                    { ev -> applyToolEvent(ev) },
                    { chunk ->
                        if (textCoalescer.append(chunk)) {
                            scheduleFlush()
                        }
                    },
                )
            }
        } finally {
            if (checkpointMgr != null && preSnapshot?.isGitRepo == true && !preSnapshot.treeOid.isNullOrBlank()) {
                withContext(NonCancellable) {
                    checkpointMgr.captureAndPersistPostTurnCheckpoint(
                        conversationId = conversationId,
                        turnMessageId = turnMessageId,
                        host = host,
                        auth = auth,
                        workspacePath = workspace,
                        preTreeOid = preSnapshot.treeOid,
                        turnKey = turnMessageId,
                    )
                }
            }
        }

        flushJob?.cancel()
        textCoalescer.flushIfDirty()

        val target = ExecutionTarget.RemoteSsh(host.hostId, workspace, RemoteAttachMode.SERVER_DETACHED)
        val hasOutput = !textCoalescer.isBlank()
        val finalItems = buildCurrentItems(includeAssistant = hasOutput).toMutableList()
        var finalStatus = "idle"
        var errorMessage: String? = null

        outcome.onSuccess { res ->
            if (res.timedOut || res.exitCode != 0) {
                val rawErr = resolveExecFailureRaw(res)
                if (!hasOutput || res.timedOut) {
                    if (!hasOutput && !isHandoffBackground) {
                        onPreserveDraftOnFailure(conversationId, prompt)
                    }
                    val mapped = mapFailure(
                        throwable = if (res.timedOut) IOException(rawErr) else null,
                        rawError = rawErr,
                        hadPartialOutput = hasOutput,
                        hasDraft = !hasOutput && !isHandoffBackground,
                        target = target,
                        failedPrompt = prompt.takeUnless { isHandoffBackground },
                    )
                    finalStatus = "error"
                    errorMessage = mapped.notice.message
                    finalItems.add(mapped.notice)
                    if (isActiveConversation(conversationId)) {
                        writeChatRecoveryState(mapped.recoveryState)
                    }
                }
            }
        }.onFailure { t ->
            if (t is CancellationException) throw t
            if (!hasOutput && !isHandoffBackground) {
                onPreserveDraftOnFailure(conversationId, prompt)
            }
            val mapped = mapFailure(
                throwable = t,
                rawError = t.message,
                hadPartialOutput = hasOutput,
                hasDraft = !hasOutput && !isHandoffBackground,
                target = target,
                failedPrompt = prompt.takeUnless { isHandoffBackground },
            )
            finalStatus = "error"
            errorMessage = mapped.notice.message
            finalItems.add(mapped.notice)
            if (isActiveConversation(conversationId)) {
                writeChatRecoveryState(mapped.recoveryState)
            }
        }

        val sid = sidRef.get()
        val finalState = SessionUiState(
            sessionId = sid,
            target = target,
            title = readSessionState().title.takeIf { isActiveConversation(conversationId) && it.isNotBlank() }
                ?: workspace.trimEnd('/').substringAfterLast('/').ifEmpty { host.label },
            items = finalItems,
            status = finalStatus,
            errorMessage = errorMessage,
        )

        if (isActiveConversation(conversationId)) {
            writeSessionState(finalState)
        }

        val fallbackTitle = workspace.trimEnd('/').substringAfterLast('/').ifEmpty { host.label }
        persistenceScheduler.schedule(
            ConversationPersistSnapshot(
                conversationId = conversationId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                workspacePath = workspace,
                agentId = null,
                state = finalState,
                fallbackTitle = fallbackTitle,
                deriveTitleFromFirstUserMessage = false,
            ),
        )
        withContext(ioDispatcher + NonCancellable) {
            if (isHandoffBackground) {
                conversationStore.replaceMessages(conversationId, finalItems)
                conversationStore.getConversation(conversationId)?.let { existing ->
                    val latestPreview = textCoalescer.snapshot().take(120).ifBlank { existing.preview }
                    conversationStore.upsertConversation(
                        existing.copy(
                            acpSessionId = sid ?: existing.acpSessionId,
                            preview = latestPreview,
                            status = finalStatus,
                            updatedAt = ConversationStore.nowIso(),
                        ),
                    )
                }
                onBackgroundHandoffCompleted(
                    conversationId,
                    host.label,
                    if (finalStatus == "error") "error" else "completed",
                    finalState,
                )
                onRefreshAfterHandoff()
            } else if (!sid.isNullOrBlank()) {
                conversationStore.getConversation(conversationId)?.let { existing ->
                    if (existing.acpSessionId != sid) {
                        conversationStore.upsertConversation(
                            existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()),
                        )
                    }
                }
            }
        }
        if (hasOutput && finalStatus != "error" && onShouldDistill(conversationId)) {
            onDistillSession()
        }
    }

    internal companion object {
        const val DEFAULT_FLUSH_INTERVAL_MS = 32L
        private val TERMINAL_TOOL_STATUSES = setOf("completed", "done", "failed", "error", "cancelled")

        fun resolveExecFailureRaw(res: SshExecResult): String = when {
            res.timedOut -> res.stderr.ifBlank { "Detached SSH read timed out." }
            res.stderr.isNotBlank() -> res.stderr
            else -> "Detached run failed (exit ${res.exitCode})"
        }

        fun mapFailure(
            throwable: Throwable?,
            rawError: String?,
            hadPartialOutput: Boolean,
            hasDraft: Boolean,
            target: ExecutionTarget,
            failedPrompt: String? = null,
        ): DetachedTurnMappedFailure {
            val recoveryState = ChatErrorMapper.mapRecoveryError(
                throwable = throwable,
                rawMessage = rawError,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hasDraft = hasDraft,
                canSwitchToBackground = false,
            )
            val noticeMessage: String
            val technicalDetail: String?
            val recoveryAction: String?
            if (hadPartialOutput && throwable != null) {
                val midTurn = ChatErrorMapper.mapMidTurnError(throwable, target)
                noticeMessage = midTurn.summary
                technicalDetail = midTurn.technicalDetail
                recoveryAction = midTurn.recoveryAction
            } else {
                noticeMessage = recoveryState.summary
                technicalDetail = recoveryState.technicalDetail
                    ?: rawError?.let { SecretRedactor.redact(it) }?.takeIf { it.isNotBlank() }
                recoveryAction = if (failedPrompt != null) "resend" else null
            }
            val notice = TimelineItem.SystemNotice(
                id = "err_${UUID.randomUUID().toString().take(6)}",
                message = noticeMessage,
                isError = true,
                recoveryAction = recoveryAction,
                failedPrompt = failedPrompt,
                technicalDetail = technicalDetail,
            )
            return DetachedTurnMappedFailure(
                notice = notice,
                recoveryState = recoveryState,
            )
        }
    }
}
