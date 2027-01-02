package us.snakepit.agynt.orchestration

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchStore
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.InlineAcpPermissionPrompt
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteGitCheckpointManager
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshExecAcpTransport
import us.snakepit.agynt.ui.RemoteOutcomeExtractor
import us.snakepit.agynt.ui.RemoteSessionHandle
import us.snakepit.agynt.ui.RemoteSessionPool
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Optional UI bridge attached by [us.snakepit.agynt.ui.AgyntViewModel] while active.
 * All core orchestration, remote MCP callbacks, pool ownership, and headless synthesis
 * work with or without an attached UI bridge.
 */
internal interface RemoteOrchestrationUiBridge {
    val activeConversationId: String?
    val activeConversationMode: String
    val activeAttachMode: RemoteAttachMode
    val activeAgyVersion: String
    val projectMemorySelectedFiles: Set<String>
    val isReconnecting: Boolean

    fun isParentConversationStreaming(parentConversationId: String): Boolean
    fun onChildSessionStateChanged(conversationId: String, mode: String, state: SessionUiState)
    fun onChildWorkspaceResolved(conversationId: String, resolvedWorkspace: String)
    fun onParentTimelineAppend(parentConversationId: String, item: TimelineItem)
    fun onParentHandoffCardUpdated(
        parentConversationId: String,
        targetConversationId: String,
        transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
    )
    fun onScheduleRemoteReconnect(conversationId: String)
    fun onRefreshConversationsAndInbox()
    fun onRunningCloudConversationChanged(conversationId: String?)
    fun onChatWarningNotice(message: String) = Unit
    fun onCancelDetachedTurn(conversationId: String) = Unit

    /**
     * Attempts to execute the synthesis turn interactively on the parent conversation.
     * Returns the synthesized assistant message ID if handled interactively, or `null`
     * to fall back to headless synthesis (e.g. when the parent conversation is not open).
     */
    suspend fun tryRunInteractiveSynthesis(
        parentConversationId: String,
        batch: OrchestrationBatchRecord,
        synthesisPrompt: String,
    ): String?
}

/**
 * App-scoped owner of [RemoteSessionPool], all four remote MCP callbacks, detached SSH and
 * Cloud Agent execution, SQLite orchestration batches, and automatic parent synthesis.
 */
internal class RemoteOrchestrationCoordinator(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val conversationStore: ConversationStore,
    private val remoteHostStore: RemoteHostStore,
    private val routineStore: RoutineStore,
    private val batchStore: OrchestrationBatchStore,
    private val sshClient: SshClientManager,
    private val sshKeyVaultProvider: () -> SshKeyVault,
    private val runtimeManagerProvider: () -> ProotRuntimeManager,
    private val workspaceManagerProvider: () -> AssistantWorkspaceManager,
    private val preferencesProvider: () -> AgyntPreferences,
    private val onSyncMcpConfig: () -> Unit,
    private val onInboxChanged: () -> Unit,
    private val onSessionActiveChanged: (Boolean) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxHandles: Int = RemoteSessionPool.DEFAULT_MAX_HANDLES,
    private val remoteGitCheckpointManagerProvider: (() -> RemoteGitCheckpointManager)? = null,
) {
    val pool: RemoteSessionPool = RemoteSessionPool(maxHandles = maxHandles)

    @Volatile
    var uiBridge: RemoteOrchestrationUiBridge? = null

    @Volatile
    var remoteTransportFactory: ((RemoteHostRecord, SshAuthConfig, String) -> AcpTransport)? = null

    @Volatile
    var cloudTransportFactory: ((String?, String) -> AcpTransport)? = null

    @Volatile
    var headlessSynthesizer: (suspend (parentRecord: ConversationRecord?, synthesisPrompt: String) -> String)? = null

    private val _batchesById = MutableStateFlow<Map<String, OrchestrationBatchRecord>>(emptyMap())
    val batchesById: StateFlow<Map<String, OrchestrationBatchRecord>> = _batchesById.asStateFlow()

    private val _runningCloudConversationId = MutableStateFlow<String?>(null)
    val runningCloudConversationId: StateFlow<String?> = _runningCloudConversationId.asStateFlow()

    private val activeTurnKeyByParent = ConcurrentHashMap<String, String>()
    private val activeSynthesisCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val pendingSynthesisLock = Any()
    private val pendingSynthesisBatchIds = mutableMapOf<String, LinkedHashSet<String>>()
    private val headlessParentTurnLock = Any()

    @Volatile
    private var activeHeadlessParent: Pair<String, String>? = null

    init {
        appScope.launch(ioDispatcher) {
            refreshBatchesCache()
        }
    }

    fun attachUiBridge(bridge: RemoteOrchestrationUiBridge) {
        uiBridge = bridge
        refreshRunningCloudConversationId()
        appScope.launch(ioDispatcher) {
            refreshBatchesCache()
        }
    }

    fun publishBatchUpdate(batch: OrchestrationBatchRecord) {
        publishBatch(batch)
    }

    fun detachUiBridge(bridge: RemoteOrchestrationUiBridge) {
        if (uiBridge === bridge) {
            uiBridge = null
        }
    }

    fun beginParentTurn(parentConversationId: String, turnKey: String = "turn_${UUID.randomUUID().toString().take(8)}") {
        activeTurnKeyByParent[parentConversationId] = turnKey
    }

    fun onParentTurnEnded(parentConversationId: String) {
        val queued = synchronized(pendingSynthesisLock) {
            pendingSynthesisBatchIds.remove(parentConversationId)?.toList().orEmpty()
        }
        if (queued.isEmpty()) return
        queued.forEach { batchId ->
            appScope.launch(ioDispatcher) {
                executeSynthesisIfEligible(batchId, manual = false)
            }
        }
    }

    private fun isParentInSynthesis(parentConvId: String): Boolean =
        (activeSynthesisCounts[parentConvId]?.get() ?: 0) > 0

    private fun acquireActiveSynthesis(parentConvId: String) {
        activeSynthesisCounts.compute(parentConvId) { _, existing ->
            if (existing == null) AtomicInteger(1) else existing.apply { incrementAndGet() }
        }
    }

    private fun releaseActiveSynthesis(parentConvId: String) {
        activeSynthesisCounts.compute(parentConvId) { _, existing ->
            if (existing == null || existing.decrementAndGet() <= 0) null else existing
        }
    }

    fun beginHeadlessParentTurn(
        parentConversationId: String,
        turnKey: String = "routine_${UUID.randomUUID().toString().take(8)}",
    ) {
        synchronized(headlessParentTurnLock) {
            activeHeadlessParent = parentConversationId to turnKey
        }
        activeTurnKeyByParent[parentConversationId] = turnKey
    }

    fun endHeadlessParentTurn(parentConversationId: String) {
        synchronized(headlessParentTurnLock) {
            if (activeHeadlessParent?.first == parentConversationId) {
                activeHeadlessParent = null
            }
        }
        onParentTurnEnded(parentConversationId)
    }

    fun hasActiveBackgroundSessions(): Boolean = pool.snapshot().any { handle ->
        handle.isBusy && (handle.isDetached || handle.mode == ConversationRecord.MODE_PROJECT_CLOUD)
    }

    fun isRemoteSessionBusy(): Boolean = pool.hasAnyBusy()

    fun isCloudSessionBusy(): Boolean = pool.snapshot().any {
        it.mode == ConversationRecord.MODE_PROJECT_CLOUD && it.isBusy
    }

    fun loadAuthForHost(host: RemoteHostRecord): SshAuthConfig? {
        if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) {
            return SshAuthConfig.TailscaleSsh
        }
        val ref = host.vaultKeyRef ?: return null
        val cred = sshKeyVaultProvider().loadKey(ref) ?: return null
        return SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
    }

    // ── Remote MCP Callbacks (app-scoped, never tied to UI lifecycle) ───────

    fun dispatchRemoteTask(
        hostId: String?,
        workspacePath: String?,
        projectId: String?,
        prompt: String,
        background: Boolean,
        parentConversationIdOverride: String? = null,
    ): String {
        val cleanProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
        val pinnedProject = cleanProjectId?.let {
            remoteHostStore.getProject(it) ?: throw IllegalArgumentException("Unknown project_id: $it")
        }
        val isCloudTarget = pinnedProject?.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
        val (parentConvId, turnKey) = resolveParentTurnContext(parentConversationIdOverride)
        val now = ConversationStore.nowIso()

        val batch = if (parentConvId != null) {
            val inSynthesis = isParentInSynthesis(parentConvId)
            batchStore.getOrCreateBatchForTurn(
                parentConversationId = parentConvId,
                parentTurnKey = turnKey,
                autoSynthesize = !inSynthesis,
                initialSynthesisDepth = if (inSynthesis) OrchestrationBatchRecord.MAX_SYNTHESIS_DEPTH else 0,
            )
        } else {
            null
        }

        if (isCloudTarget) {
            val newConvId = "cconv_${UUID.randomUUID().toString().take(12)}"
            val cleanProjectName = pinnedProject.workspacePath.trim().takeIf { it.isNotEmpty() && it != "default" }
            val displayPath = "cloud://${cleanProjectName ?: "default"}"
            val title = pinnedProject.label.ifBlank { cleanProjectName ?: "Cloud Agent" }

            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = newConvId,
                    mode = ConversationRecord.MODE_PROJECT_CLOUD,
                    hostId = null,
                    projectId = pinnedProject.projectId,
                    workspacePath = cleanProjectName ?: "default",
                    title = title,
                    preview = prompt.take(120),
                    status = "connecting",
                    parentConversationId = parentConvId,
                    updatedAt = now,
                    createdAt = now,
                ),
            )
            val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
            val handoffWirePrompt = buildWirePrompt(
                rawPrompt = prompt,
                shareMemory = runCatching { preferencesProvider().cloudShareMemoryByDefault.value }.getOrDefault(false),
            )
            val initialCardStatus = if (background) "running (detached)" else "starting"

            if (batch != null) {
                batchStore.addTaskToBatch(
                    batch.batchId,
                    OrchestrationBatchTaskRecord(
                        batchId = batch.batchId,
                        childConversationId = newConvId,
                        targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                        hostLabel = title,
                        workspacePath = displayPath,
                        status = OrchestrationBatchTaskRecord.STATUS_STARTING,
                        updatedAt = now,
                    ),
                )?.let { publishBatch(it) }
            }

            if (parentConvId != null) {
                val card = TimelineItem.HandoffCard(
                    id = "ho_${UUID.randomUUID().toString().take(8)}",
                    targetConversationId = newConvId,
                    hostLabel = title,
                    workspacePath = displayPath,
                    promptPreview = prompt.take(160),
                    status = initialCardStatus,
                    targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                    batchId = batch?.batchId,
                )
                uiBridge?.onParentTimelineAppend(parentConvId, card)
                conversationStore.appendMessage(parentConvId, card)
            }

            val agyVer = uiBridge?.activeAgyVersion ?: "1.6.5"
            val ctrl = ensureCloudController(
                conversationId = newConvId,
                projectName = cleanProjectName,
                agyVersion = agyVer,
                cachedSid = null,
                projectId = pinnedProject.projectId,
                targetLabel = title,
                isDetached = background,
            )
            val execJob = appScope.launch(ioDispatcher) {
                updateForegroundKeepalive(title = title, subtitle = "Working in Cloud...", conversationId = newConvId)
                uiBridge?.onRefreshConversationsAndInbox()
                try {
                    val sid = ctrl.attachOrResume(null, cleanProjectName ?: "default")
                    conversationStore.getConversation(newConvId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(
                                acpSessionId = sid,
                                updatedAt = ConversationStore.nowIso(),
                            ),
                        )
                    }
                    ctrl.sendPrompt(text = prompt, wirePromptText = handoffWirePrompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Cloud Agent dispatch failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    if (ctrl.state.value.items.none { it is TimelineItem.UserMessage }) {
                        ctrl.appendExternalItem(userMsg)
                    }
                    ctrl.appendExternalItem(errItem)
                    val errState = ctrl.state.value.copy(status = "error", errorMessage = errMsg)
                    persistSnapshotNow(newConvId, ConversationRecord.MODE_PROJECT_CLOUD, null, cleanProjectName ?: "default", errState)
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = title,
                        targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                        status = "error",
                        state = errState,
                    )
                } finally {
                    syncKeepaliveAfterSessionChange()
                }
            }
            pool.get(newConvId)?.apply {
                executionJob = execJob
                if (background) isDetached = true
            }
            refreshRunningCloudConversationId()
            return "Dispatched task to Cloud Agent $title ($displayPath) as conversation $newConvId."
        }

        val resolvedHostId = pinnedProject?.hostId
            ?: hostId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Provide either project_id or host_id with workspace_path.")
        val host = remoteHostStore.getHost(resolvedHostId)
            ?: throw IllegalArgumentException("Unknown remote host: $resolvedHostId")
        val resolvedWorkspace = workspacePath?.trim()?.takeIf { it.isNotEmpty() }
            ?: pinnedProject?.workspacePath?.takeIf { it.isNotBlank() }
            ?: host.defaultWorkspace
        val newConvId = "pconv_${UUID.randomUUID().toString().take(12)}"
        val folderName = resolvedWorkspace.trimEnd('/').substringAfterLast('/').ifEmpty { host.label }

        conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = newConvId,
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                projectId = pinnedProject?.projectId,
                workspacePath = resolvedWorkspace,
                title = folderName,
                preview = prompt.take(120),
                status = "connecting",
                parentConversationId = parentConvId,
                updatedAt = now,
                createdAt = now,
            ),
        )
        val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
        val handoffWirePrompt = buildWirePrompt(rawPrompt = prompt, shareMemory = host.shareMemoryByDefault)
        if (background) {
            conversationStore.replaceMessages(newConvId, listOf(userMsg))
        }

        if (batch != null) {
            batchStore.addTaskToBatch(
                batch.batchId,
                OrchestrationBatchTaskRecord(
                    batchId = batch.batchId,
                    childConversationId = newConvId,
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    hostLabel = host.label,
                    workspacePath = resolvedWorkspace,
                    status = OrchestrationBatchTaskRecord.STATUS_STARTING,
                    updatedAt = now,
                    hostId = host.hostId,
                ),
            )?.let { publishBatch(it) }
        }

        if (parentConvId != null) {
            val card = TimelineItem.HandoffCard(
                id = "ho_${UUID.randomUUID().toString().take(8)}",
                targetConversationId = newConvId,
                hostLabel = host.label,
                workspacePath = resolvedWorkspace,
                promptPreview = prompt.take(160),
                status = if (background) "running (detached)" else "starting",
                targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                batchId = batch?.batchId,
            )
            uiBridge?.onParentTimelineAppend(parentConvId, card)
            conversationStore.appendMessage(parentConvId, card)
        }

        if (background) {
            launchDetachedRemoteTurn(
                conversationId = newConvId,
                host = host,
                workspacePath = resolvedWorkspace,
                existingSid = null,
                priorItems = emptyList(),
                prompt = prompt,
                wirePrompt = handoffWirePrompt,
                isFollowup = false,
            )
        } else {
            val execJob = appScope.launch(ioDispatcher) {
                updateForegroundKeepalive(title = host.label, subtitle = "Working on ${host.label}...", conversationId = newConvId)
                uiBridge?.onRefreshConversationsAndInbox()
                val auth = loadAuthForHost(host)
                if (auth == null) {
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                    val errItems = listOf(userMsg, errItem)
                    conversationStore.replaceMessages(newConvId, errItems)
                    conversationStore.getConversation(newConvId)?.let { existing ->
                        conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                    }
                    val errState = SessionUiState(items = errItems, status = "error", errorMessage = errItem.message)
                    uiBridge?.onChildSessionStateChanged(newConvId, ConversationRecord.MODE_PROJECT_SSH, errState)
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = "error",
                        state = errState,
                    )
                    uiBridge?.onRefreshConversationsAndInbox()
                    syncKeepaliveAfterSessionChange()
                    return@launch
                }

                var ctrl: AcpSessionController? = null
                try {
                    ctrl = ensureRemoteController(
                        conversationId = newConvId,
                        host = host,
                        auth = auth,
                        workspace = resolvedWorkspace,
                        cachedSid = null,
                        cancelHandoffJob = false,
                    )
                    ctrl.initialize()
                    val transport = pool.get(newConvId)?.transport
                    val resolvedCwd = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: resolvedWorkspace
                    pool.get(newConvId)?.workspacePath = resolvedCwd
                    val sid = ctrl.attachOrResume(null, resolvedCwd)
                    conversationStore.getConversation(newConvId)?.let { existing ->
                        conversationStore.upsertConversation(
                            existing.copy(
                                acpSessionId = sid,
                                workspacePath = resolvedCwd,
                                updatedAt = ConversationStore.nowIso(),
                            ),
                        )
                    }
                    uiBridge?.onChildWorkspaceResolved(newConvId, resolvedCwd)
                    val checkpointMgr = if (remoteTransportFactory == null) {
                        remoteGitCheckpointManagerProvider?.invoke()
                    } else {
                        null
                    }
                    val turnKey = "orch_${UUID.randomUUID().toString().take(8)}"
                    val preSnapshot = checkpointMgr?.capturePreTurnSnapshot(
                        host = host,
                        auth = auth,
                        workspacePath = resolvedCwd,
                        conversationId = newConvId,
                        turnKey = turnKey,
                    )
                    if (preSnapshot?.isGitRepo == true && !preSnapshot.treeOid.isNullOrBlank()) {
                        batchStore.updateTaskGitCheckpoints(
                            childConversationId = newConvId,
                            hostId = host.hostId,
                            preTreeOid = preSnapshot.treeOid,
                        )?.let { publishBatch(it) }
                    }
                    var createdTurnId: String? = null
                    try {
                        ctrl.sendPrompt(
                            text = prompt,
                            wirePromptText = handoffWirePrompt,
                            onUserMessageCreated = { userItemId ->
                                createdTurnId = userItemId
                                if (checkpointMgr != null && preSnapshot != null) {
                                    appScope.launch(ioDispatcher) {
                                        checkpointMgr.persistPreTurnCheckpoint(
                                            conversationId = newConvId,
                                            turnMessageId = userItemId,
                                            host = host,
                                            auth = auth,
                                            workspacePath = resolvedCwd,
                                            snapshot = preSnapshot,
                                        )
                                    }
                                }
                            },
                        )
                    } finally {
                        val turnId = createdTurnId ?: userMsg.id
                        if (checkpointMgr != null && preSnapshot != null) {
                            withContext(NonCancellable) {
                                checkpointMgr.persistPreTurnCheckpoint(
                                    conversationId = newConvId,
                                    turnMessageId = turnId,
                                    host = host,
                                    auth = auth,
                                    workspacePath = resolvedCwd,
                                    snapshot = preSnapshot,
                                )
                                if (preSnapshot.isGitRepo && !preSnapshot.treeOid.isNullOrBlank()) {
                                    val postCp = checkpointMgr.captureAndPersistPostTurnCheckpoint(
                                        conversationId = newConvId,
                                        turnMessageId = turnId,
                                        host = host,
                                        auth = auth,
                                        workspacePath = resolvedCwd,
                                        preTreeOid = preSnapshot.treeOid,
                                        turnKey = turnKey,
                                    )
                                    val postOid = postCp?.postTreeOid
                                    if (!postOid.isNullOrBlank()) {
                                        batchStore.updateTaskGitCheckpoints(
                                            childConversationId = newConvId,
                                            postTreeOid = postOid,
                                        )?.let { publishBatch(it) }
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Remote dispatch failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    val errState = if (ctrl != null) {
                        if (ctrl.state.value.items.none { it is TimelineItem.UserMessage }) {
                            ctrl.appendExternalItem(userMsg)
                        }
                        ctrl.appendExternalItem(errItem)
                        ctrl.state.value.copy(status = "error", errorMessage = errMsg).also {
                            persistSnapshotNow(newConvId, ConversationRecord.MODE_PROJECT_SSH, host.hostId, resolvedWorkspace, it)
                        }
                    } else {
                        val errItems = listOf(userMsg, errItem)
                        conversationStore.replaceMessages(newConvId, errItems)
                        conversationStore.getConversation(newConvId)?.let { existing ->
                            conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                        }
                        SessionUiState(items = errItems, status = "error", errorMessage = errMsg).also {
                            uiBridge?.onChildSessionStateChanged(newConvId, ConversationRecord.MODE_PROJECT_SSH, it)
                        }
                    }
                    notifyParentOfChildTransition(
                        childConversationId = newConvId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = "error",
                        state = errState,
                    )
                    uiBridge?.onRefreshConversationsAndInbox()
                } finally {
                    syncKeepaliveAfterSessionChange()
                }
            }
            val handle = pool.get(newConvId)
            if (handle != null) {
                handle.executionJob = execJob
            } else {
                val placeholder = RemoteSessionHandle(
                    conversationId = newConvId,
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = host.hostId,
                    projectId = pinnedProject?.projectId,
                    targetLabel = host.label,
                    workspacePath = resolvedWorkspace,
                    executionJob = execJob,
                )
                val evicted = pool.put(placeholder, protectedConversationId = uiBridge?.activeConversationId)
                teardownRemoteHandles(evicted, reason = "evicted")
            }
        }
        return "Dispatched task to ${host.label} ($resolvedWorkspace) as conversation $newConvId."
    }

    fun listRemoteTasks(limit: Int, parentConversationId: String?): String {
        val all = conversationStore.listConversations(null)
            .filter {
                it.mode == ConversationRecord.MODE_PROJECT_SSH || it.mode == ConversationRecord.MODE_PROJECT_CLOUD
            }
            .filter { parentConversationId == null || it.parentConversationId == parentConversationId }
            .take(limit.coerceIn(1, 50))
        if (all.isEmpty()) {
            return if (parentConversationId != null) {
                "No remote tasks found for parent conversation $parentConversationId."
            } else {
                "No remote tasks found."
            }
        }
        return all.joinToString("\n\n") { rec ->
            val liveHandle = pool.get(rec.conversationId)
            val liveState = liveHandle?.controller?.state?.value
            val status = liveState?.status ?: if (liveHandle?.executionJob?.isActive == true) "streaming" else rec.status
            val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
                PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
            } else {
                PinnedProjectRecord.TARGET_REMOTE_SSH
            }
            buildString {
                appendLine("conversation_id: ${rec.conversationId}")
                appendLine("target_type: $targetType")
                appendLine("title: ${rec.title}")
                rec.hostId?.let { appendLine("host_id: $it") }
                rec.projectId?.let { appendLine("project_id: $it") }
                appendLine("workspace_path: ${rec.workspacePath}")
                appendLine("status: $status")
                rec.parentConversationId?.let { appendLine("parent_conversation_id: $it") }
                liveState?.pendingPermission?.let { perm ->
                    appendLine("pending_approval: ${perm.title} (request_id=${perm.requestId})")
                }
                if (rec.preview.isNotBlank()) appendLine("preview: ${rec.preview}")
                appendLine("updated_at: ${rec.updatedAt}")
            }.trimEnd()
        }
    }

    fun getRemoteTaskStatus(conversationId: String): String {
        val rec = conversationStore.getConversation(conversationId)
            ?: throw IllegalArgumentException("Unknown remote conversation_id: $conversationId")
        val liveHandle = pool.get(conversationId)
        val liveState = liveHandle?.controller?.state?.value
        val items = liveState?.items?.takeIf { it.isNotEmpty() } ?: conversationStore.loadMessages(conversationId)
        val status = when {
            liveState != null -> liveState.status
            liveHandle?.executionJob?.isActive == true -> "streaming"
            else -> rec.status
        }
        val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
        } else {
            PinnedProjectRecord.TARGET_REMOTE_SSH
        }
        val changedFiles = RemoteOutcomeExtractor.extractChangedFiles(items)
        val latestReply = RemoteOutcomeExtractor.extractLatestReply(items, maxChars = 1800)
        val errorText = liveState?.let { RemoteOutcomeExtractor.extractLatestError(it) }
            ?: (items.lastOrNull { it is TimelineItem.SystemNotice && it.isError } as? TimelineItem.SystemNotice)?.message
        return buildString {
            appendLine("conversation_id: ${rec.conversationId}")
            appendLine("target_type: $targetType")
            appendLine("title: ${rec.title}")
            rec.hostId?.let { appendLine("host_id: $it") }
            rec.projectId?.let { appendLine("project_id: $it") }
            appendLine("workspace_path: ${rec.workspacePath}")
            appendLine("status: $status")
            rec.parentConversationId?.let { appendLine("parent_conversation_id: $it") }
            liveState?.pendingPermission?.let { perm ->
                appendLine("pending_approval_id: ${perm.requestId}")
                appendLine("pending_approval_title: ${perm.title}")
                appendLine("pending_approval_kind: ${perm.kind}")
            }
            liveState?.pendingQuestion?.let { q ->
                appendLine("pending_question: ${q.message}")
            }
            appendLine("changed_files_count: ${changedFiles.size}")
            if (changedFiles.isNotEmpty()) {
                appendLine("changed_files: ${changedFiles.take(15).joinToString(", ")}")
            }
            if (!errorText.isNullOrBlank()) {
                appendLine("error: $errorText")
            }
            if (!latestReply.isNullOrBlank()) {
                appendLine("latest_reply:")
                appendLine(latestReply)
            }
        }.trimEnd()
    }

    fun sendRemoteTaskFollowup(
        conversationId: String,
        prompt: String,
        background: Boolean = false,
    ): String {
        val rec = conversationStore.getConversation(conversationId)
            ?: throw IllegalArgumentException("Unknown remote conversation_id: $conversationId")
        if (rec.mode != ConversationRecord.MODE_PROJECT_SSH && rec.mode != ConversationRecord.MODE_PROJECT_CLOUD) {
            throw IllegalArgumentException("Conversation $conversationId is not a remote Project Mode conversation.")
        }
        val cleanPrompt = prompt.trim().ifEmpty {
            throw IllegalArgumentException("Follow-up prompt cannot be empty.")
        }

        val targetType = if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT
        } else {
            TimelineItem.HandoffCard.TARGET_REMOTE_SSH
        }
        val nextCardStatus = if (background) "running (detached)" else "running"
        updateParentHandoffCard(rec.parentConversationId, conversationId) { card ->
            card.copy(
                status = nextCardStatus,
                errorMessage = null,
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )
        }
        batchStore.updateTaskStatus(
            childConversationId = conversationId,
            status = OrchestrationBatchTaskRecord.STATUS_RUNNING,
            clearPendingApproval = true,
        )?.let { publishBatch(it) }
        pool.get(conversationId)?.apply {
            lastTerminalNotificationKey = null
            lastApprovalNotificationId = null
            if (background) isDetached = true
        }

        if (rec.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val cleanProjectName = rec.workspacePath.takeUnless { it == "default" || it.isBlank() }
            val agyVer = uiBridge?.activeAgyVersion ?: "1.6.5"
            val ctrl = ensureCloudController(
                conversationId = conversationId,
                projectName = cleanProjectName,
                agyVersion = agyVer,
                cachedSid = rec.acpSessionId,
                projectId = rec.projectId,
                targetLabel = rec.title,
                isDetached = background,
            )
            val execJob = appScope.launch(ioDispatcher) {
                updateForegroundKeepalive(title = rec.title, subtitle = "Working in Cloud...", conversationId = conversationId)
                try {
                    val currentSid = ctrl.state.value.sessionId
                    val targetSid = rec.acpSessionId ?: currentSid
                    val sid = if (
                        ctrl.state.value.transportState is TransportState.Connected &&
                        !currentSid.isNullOrBlank() &&
                        (targetSid == null || targetSid == currentSid)
                    ) {
                        currentSid
                    } else {
                        ctrl.attachOrResume(targetSid, cleanProjectName ?: "default")
                    }
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        if (existing.acpSessionId != sid) {
                            conversationStore.upsertConversation(existing.copy(acpSessionId = sid, updatedAt = ConversationStore.nowIso()))
                        }
                    }
                    ctrl.sendPrompt(text = cleanPrompt, wirePromptText = cleanPrompt)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val errMsg = t.message ?: "Cloud Agent follow-up failed."
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                    ctrl.appendExternalItem(errItem)
                    val errState = ctrl.state.value.copy(status = "error", errorMessage = errMsg)
                    persistSnapshotNow(conversationId, ConversationRecord.MODE_PROJECT_CLOUD, null, rec.workspacePath, errState)
                    notifyParentOfChildTransition(
                        childConversationId = conversationId,
                        targetLabel = rec.title,
                        targetType = targetType,
                        status = "error",
                        state = errState,
                    )
                } finally {
                    syncKeepaliveAfterSessionChange()
                }
            }
            pool.get(conversationId)?.executionJob = execJob
            refreshRunningCloudConversationId()
            return "Sent follow-up to Cloud Agent conversation $conversationId."
        }

        val hostId = rec.hostId ?: throw IllegalArgumentException("SSH conversation $conversationId is missing host_id.")
        val host = remoteHostStore.getHost(hostId)
            ?: throw IllegalArgumentException("Unknown remote host: $hostId")
        val priorItems = pool.get(conversationId)?.controller?.state?.value?.items
            ?.takeIf { it.isNotEmpty() }
            ?: conversationStore.loadMessages(conversationId)

        if (background) {
            launchDetachedRemoteTurn(
                conversationId = conversationId,
                host = host,
                workspacePath = rec.workspacePath,
                existingSid = rec.acpSessionId,
                priorItems = priorItems,
                prompt = cleanPrompt,
                wirePrompt = cleanPrompt,
                isFollowup = true,
            )
            return "Sent detached follow-up to ${host.label} conversation $conversationId."
        }

        val execJob = appScope.launch(ioDispatcher) {
            updateForegroundKeepalive(title = host.label, subtitle = "Working on ${host.label}...", conversationId = conversationId)
            val auth = loadAuthForHost(host)
            if (auth == null) {
                val errMsg = "SSH key not found in vault."
                val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                val updatedItems = priorItems + errItem
                conversationStore.replaceMessages(conversationId, updatedItems)
                conversationStore.getConversation(conversationId)?.let { existing ->
                    conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                }
                val errState = SessionUiState(items = updatedItems, status = "error", errorMessage = errMsg)
                uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_SSH, errState)
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = targetType,
                    status = "error",
                    state = errState,
                )
                uiBridge?.onRefreshConversationsAndInbox()
                syncKeepaliveAfterSessionChange()
                return@launch
            }
            var ctrl: AcpSessionController? = null
            try {
                ctrl = ensureRemoteController(
                    conversationId = conversationId,
                    host = host,
                    auth = auth,
                    workspace = rec.workspacePath,
                    cachedSid = rec.acpSessionId,
                    cancelHandoffJob = false,
                )
                if (ctrl.state.value.items.isEmpty() && priorItems.isNotEmpty()) {
                    ctrl.restoreCachedView(rec.acpSessionId, rec.title, priorItems)
                }
                if (ctrl.state.value.transportState !is TransportState.Connected) {
                    ctrl.initialize()
                }
                val transport = pool.get(conversationId)?.transport
                val resolvedCwd = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: rec.workspacePath
                val targetSid = rec.acpSessionId ?: ctrl.state.value.sessionId
                val currentSid = ctrl.state.value.sessionId
                val sid = if (
                    ctrl.state.value.transportState is TransportState.Connected &&
                    !currentSid.isNullOrBlank() &&
                    (targetSid == null || targetSid == currentSid)
                ) {
                    currentSid
                } else {
                    ctrl.attachOrResume(targetSid, resolvedCwd)
                }
                conversationStore.getConversation(conversationId)?.let { existing ->
                    if (existing.acpSessionId != sid || existing.workspacePath != resolvedCwd) {
                        conversationStore.upsertConversation(
                            existing.copy(acpSessionId = sid, workspacePath = resolvedCwd, updatedAt = ConversationStore.nowIso()),
                        )
                    }
                }
                ctrl.sendPrompt(text = cleanPrompt, wirePromptText = cleanPrompt)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val errMsg = t.message ?: "Remote follow-up failed."
                val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", errMsg, isError = true)
                val errState = if (ctrl != null) {
                    ctrl.appendExternalItem(errItem)
                    ctrl.state.value.copy(status = "error", errorMessage = errMsg).also {
                        persistSnapshotNow(conversationId, ConversationRecord.MODE_PROJECT_SSH, host.hostId, rec.workspacePath, it)
                    }
                } else {
                    SessionUiState(items = priorItems + errItem, status = "error", errorMessage = errMsg)
                }
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = targetType,
                    status = "error",
                    state = errState,
                )
            } finally {
                syncKeepaliveAfterSessionChange()
            }
        }
        pool.get(conversationId)?.executionJob = execJob
        return "Sent follow-up to ${host.label} conversation $conversationId."
    }

    // ── Controller Lifecycle & Pool Ownership ───────────────────────────────

    fun ensureRemoteController(
        conversationId: String,
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspace: String,
        cachedSid: String?,
        cancelHandoffJob: Boolean = true,
        cachedTitle: String? = null,
        cachedItems: List<TimelineItem>? = null,
        personaInstructions: String? = null,
        thoughtLevel: String? = null,
    ): AcpSessionController {
        val existingHandle = pool.get(conversationId)
        if (existingHandle?.controller != null && existingHandle.mode == ConversationRecord.MODE_PROJECT_SSH) {
            pool.touch(conversationId)
            return existingHandle.controller
        }
        val transport = remoteTransportFactory?.invoke(host, auth, workspace) ?: SshExecAcpTransport(
            sshClient = sshClient,
            host = host,
            auth = auth,
            workspacePath = workspace,
            personaInstructions = personaInstructions,
            thoughtLevel = thoughtLevel,
        )
        val attachMode = uiBridge?.activeAttachMode ?: RemoteAttachMode.ACP_DIRECT
        val ctrl = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.RemoteSsh(host.hostId, workspace, attachMode),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = appScope,
        )
        if (cachedItems != null || cachedTitle != null) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid,
                title = cachedTitle ?: host.label,
                items = cachedItems.orEmpty(),
            )
        }
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            targetLabel = host.label,
            workspacePath = workspace,
            controller = ctrl,
            transport = transport,
        )
        handle.observerJob = appScope.launch(ioDispatcher) {
            ctrl.state.collect { st ->
                pool.touch(conversationId)
                val resolvedPath = (transport as? SshExecAcpTransport)?.resolvedWorkspacePath ?: workspace
                handle.workspacePath = resolvedPath
                uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_SSH, st)
                val isViewingThis = uiBridge?.activeConversationMode == ConversationRecord.MODE_PROJECT_SSH &&
                    uiBridge?.activeConversationId == conversationId
                if (!isViewingThis && (st.items.isNotEmpty() || st.sessionId != null)) {
                    persistSnapshotNow(conversationId, ConversationRecord.MODE_PROJECT_SSH, host.hostId, resolvedPath, st)
                }
                val cardStatus = mapSessionStatusToCardStatus(st)
                if (cardStatus != null) {
                    handleChildTransitionSync(
                        childConversationId = conversationId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = cardStatus,
                        state = st,
                    )
                }
                val bridge = uiBridge
                if (st.transportState is TransportState.Error &&
                    bridge != null &&
                    bridge.activeConversationId == conversationId &&
                    !bridge.isReconnecting &&
                    bridge.activeAttachMode == RemoteAttachMode.ACP_DIRECT
                ) {
                    bridge.onScheduleRemoteReconnect(conversationId)
                }
            }
        }
        val evicted = pool.put(handle, protectedConversationId = uiBridge?.activeConversationId)
        teardownRemoteHandles(evicted, cancelExecutionJob = cancelHandoffJob, reason = "evicted")
        return ctrl
    }

    fun ensureCloudController(
        conversationId: String,
        projectName: String?,
        agyVersion: String,
        cachedSid: String?,
        projectId: String? = null,
        targetLabel: String? = null,
        isDetached: Boolean = false,
        cachedTitle: String? = null,
        cachedItems: List<TimelineItem>? = null,
        onBeforeRun: (() -> Unit)? = null,
        personaInstructionsProvider: (() -> String?)? = null,
        thoughtLevelProvider: (() -> String?)? = null,
    ): AcpSessionController {
        val existingHandle = pool.get(conversationId)
        if (existingHandle?.controller != null && existingHandle.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            if (isDetached) existingHandle.isDetached = true
            pool.touch(conversationId)
            return existingHandle.controller
        }
        val transport = cloudTransportFactory?.invoke(projectName, agyVersion) ?: CloudRemoteAgentTransport(
            runtimeManager = runtimeManagerProvider(),
            projectName = projectName,
            agyVersion = agyVersion,
            onBeforeRun = onBeforeRun ?: onSyncMcpConfig,
            personaInstructionsProvider = personaInstructionsProvider ?: { null },
            thoughtLevelProvider = thoughtLevelProvider ?: { null },
        )
        val ctrl = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.CloudRemoteAgent(projectName),
            clientName = "agynt-android",
            clientVersion = BuildConfig.VERSION_NAME,
            scope = appScope,
        )
        if (cachedItems != null || cachedTitle != null) {
            ctrl.restoreCachedView(
                acpSessionId = cachedSid,
                title = cachedTitle ?: targetLabel ?: projectName ?: "Cloud Agent",
                items = cachedItems.orEmpty(),
            )
        }
        val label = targetLabel?.takeIf { it.isNotBlank() }
            ?: projectName?.takeIf { it.isNotBlank() }
            ?: "Cloud Agent"
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_CLOUD,
            projectId = projectId,
            targetLabel = label,
            workspacePath = projectName ?: "default",
            controller = ctrl,
            transport = transport,
            isDetached = isDetached,
        )
        handle.observerJob = appScope.launch(ioDispatcher) {
            ctrl.state.collect { st ->
                pool.touch(conversationId)
                uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_CLOUD, st)
                val isViewingThis = uiBridge?.activeConversationMode == ConversationRecord.MODE_PROJECT_CLOUD &&
                    uiBridge?.activeConversationId == conversationId
                if (!isViewingThis && (st.items.isNotEmpty() || st.sessionId != null)) {
                    persistSnapshotNow(conversationId, ConversationRecord.MODE_PROJECT_CLOUD, null, projectName ?: "default", st)
                }
                val isRunning = st.status == "connecting" || st.status == "streaming" || st.status == "awaiting_approval"
                if (isRunning) {
                    _runningCloudConversationId.value = conversationId
                    uiBridge?.onRunningCloudConversationChanged(conversationId)
                } else if (_runningCloudConversationId.value == conversationId) {
                    refreshRunningCloudConversationId()
                }
                val cardStatus = mapSessionStatusToCardStatus(st)
                if (cardStatus != null) {
                    handleChildTransitionSync(
                        childConversationId = conversationId,
                        targetLabel = label,
                        targetType = TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT,
                        status = cardStatus,
                        state = st,
                    )
                }
            }
        }
        val evicted = pool.put(handle, protectedConversationId = uiBridge?.activeConversationId)
        teardownRemoteHandles(evicted, reason = "evicted")
        return ctrl
    }

    fun resolveHandoffPermission(
        targetConversationId: String,
        requestId: String,
        decision: PermissionDecision,
    ) {
        val handle = pool.get(targetConversationId)
        val ctrl = handle?.controller
        if (ctrl == null) {
            AgyntNotifications.cancel(
                context,
                AgyntNotifications.acpApprovalNotificationId(targetConversationId, requestId),
            )
            val staleMessage = "Remote session disconnected before this approval was sent. Reconnect to check status or resume."
            uiBridge?.onChatWarningNotice("Remote session disconnected before approval was sent. Tap Reconnect to re-attach.")
            appScope.launch(ioDispatcher + NonCancellable) {
                val existing = conversationStore.getConversation(targetConversationId)
                if (existing != null &&
                    existing.status in setOf("awaiting_approval", "streaming", "connecting", "needs approval", "running")
                ) {
                    conversationStore.upsertConversation(
                        existing.copy(status = "disconnected", updatedAt = ConversationStore.nowIso()),
                    )
                }
                val parentId = existing?.parentConversationId ?: uiBridge?.activeConversationId
                updateParentHandoffCard(
                    parentConversationId = parentId,
                    targetConversationId = targetConversationId,
                    persistScope = appScope,
                ) { card ->
                    card.copy(
                        status = "disconnected",
                        pendingApprovalId = null,
                        pendingApprovalTitle = null,
                        errorMessage = staleMessage,
                    )
                }
                batchStore.updateTaskStatus(
                    childConversationId = targetConversationId,
                    status = OrchestrationBatchTaskRecord.STATUS_ERROR,
                    errorMessage = staleMessage,
                    clearPendingApproval = true,
                )?.let { publishBatch(it) }
            }
            return
        }
        ctrl.resolvePermission(requestId, decision)
        AgyntNotifications.cancel(
            context,
            AgyntNotifications.acpApprovalNotificationId(targetConversationId, requestId),
        )
        val parentId = conversationStore.getConversation(targetConversationId)?.parentConversationId
            ?: uiBridge?.activeConversationId
        updateParentHandoffCard(parentId, targetConversationId) { card ->
            card.copy(
                status = "running",
                pendingApprovalId = null,
                pendingApprovalTitle = null,
            )
        }
        appScope.launch(ioDispatcher) {
            batchStore.updateTaskStatus(
                childConversationId = targetConversationId,
                status = OrchestrationBatchTaskRecord.STATUS_RUNNING,
                clearPendingApproval = true,
            )?.let { publishBatch(it) }
        }
    }

    fun setBatchAutoSynthesize(batchId: String, enabled: Boolean) {
        appScope.launch(ioDispatcher) {
            val updated = batchStore.setAutoSynthesize(batchId, enabled) ?: return@launch
            publishBatch(updated)
        }
    }

    fun synthesizeBatchNow(batchId: String) {
        appScope.launch(ioDispatcher) {
            executeSynthesisIfEligible(batchId, manual = true)
        }
    }

    fun removeHandle(conversationId: String) {
        pool.remove(conversationId)?.let { teardownRemoteHandles(listOf(it)) }
    }

    fun teardownRemoteHandles(
        handles: List<RemoteSessionHandle>,
        cancelExecutionJob: Boolean = true,
        teardownScope: CoroutineScope = appScope,
        reason: String? = null,
    ) {
        var clearedRunningCloud = false
        handles.forEach { handle ->
            if (handle.conversationId == _runningCloudConversationId.value) {
                clearedRunningCloud = true
            }
            val controllerState = handle.controller?.state?.value
            val wasAwaitingApproval = handle.isAwaitingApproval
            val wasBusy = handle.isBusy || handle.isDetached || handle.executionJob?.isActive == true || wasAwaitingApproval
            val isReplacedSameConversation = pool.get(handle.conversationId) != null

            handle.reconnectJob?.cancel()
            handle.reconnectJob = null
            if (cancelExecutionJob || !isReplacedSameConversation) {
                handle.executionJob?.cancel()
                handle.executionJob = null
                if (handle.isDetached) {
                    uiBridge?.onCancelDetachedTurn(handle.conversationId)
                }
            }
            handle.observerJob?.cancel()
            handle.observerJob = null
            val ctrl = handle.controller
            val shouldUpdateStatus = reason != null && wasBusy && !isReplacedSameConversation
            val recoveryMessage = if (shouldUpdateStatus) {
                when {
                    reason == "evicted" && wasAwaitingApproval ->
                        "Session evicted to free pool capacity. Previous approval expired; reconnect to check status or resume."
                    reason == "evicted" ->
                        "Session evicted to free pool capacity. Reconnect to check status or resume."
                    wasAwaitingApproval ->
                        "Remote session disconnected before approval was completed. Reconnect to check status or resume."
                    else ->
                        "Remote session disconnected. Reconnect to check status or resume."
                }
            } else {
                null
            }
            if (ctrl != null || shouldUpdateStatus) {
                teardownScope.launch(ioDispatcher + NonCancellable) {
                    if (shouldUpdateStatus) {
                        val teardownReason = reason
                        val existing = conversationStore.getConversation(handle.conversationId)
                        if (existing != null) {
                            conversationStore.upsertConversation(
                                existing.copy(
                                    acpSessionId = controllerState?.sessionId ?: existing.acpSessionId,
                                    status = teardownReason,
                                    updatedAt = ConversationStore.nowIso(),
                                ),
                            )
                            updateParentHandoffCard(
                                parentConversationId = existing.parentConversationId,
                                targetConversationId = handle.conversationId,
                                persistScope = teardownScope,
                            ) { card ->
                                card.copy(
                                    status = teardownReason,
                                    pendingApprovalId = null,
                                    pendingApprovalTitle = null,
                                    errorMessage = recoveryMessage,
                                )
                            }
                        }
                    }
                    if (ctrl != null) {
                        runCatching { ctrl.disconnectPreservingView() }
                    }
                }
            }
        }
        if (clearedRunningCloud) {
            refreshRunningCloudConversationId()
        }
    }

    fun detachAllRemoteSessions(teardownScope: CoroutineScope = appScope) {
        val all = pool.removeAll()
        _runningCloudConversationId.value = null
        teardownRemoteHandles(
            handles = all,
            cancelExecutionJob = true,
            teardownScope = teardownScope,
            reason = "disconnected",
        )
    }

    /**
     * Called when [us.snakepit.agynt.ui.AgyntViewModel.onCleared] runs.
     * Preserves all four app-scoped MCP callbacks and any active detached / background
     * remote or Cloud Agent sessions, while disconnecting idle interactive handles cleanly.
     */
    fun onUiCleared(teardownScope: CoroutineScope = appScope) {
        uiBridge = null
        val idleInteractive = pool.snapshot().filter { handle ->
            !handle.isDetached && !handle.isBusy
        }
        val removed = idleInteractive.mapNotNull { pool.remove(it.conversationId) }
        teardownRemoteHandles(removed, cancelExecutionJob = true, teardownScope = teardownScope)
        refreshRunningCloudConversationId()
    }

    /**
     * Called when [AgyntSessionService] hits Android's `dataSync` timeout or receives `ACTION_STOP`.
     * Persists partial snapshots for all active remote handles before stopping them.
     */
    fun onSessionServiceTimeout() {
        val removed = pool.removeAll()
        removed.forEach { handle ->
            handle.reconnectJob?.cancel()
            handle.reconnectJob = null
            handle.executionJob?.cancel()
            handle.executionJob = null
            handle.observerJob?.cancel()
            handle.observerJob = null
        }
        removed.forEach { handle ->
            val st = handle.controller?.state?.value
            if (st != null && (st.items.isNotEmpty() || st.sessionId != null)) {
                val partialState = if (st.status == "streaming" || st.status == "connecting") {
                    st.copy(status = "idle")
                } else {
                    st
                }
                runCatching {
                    persistSnapshotNow(
                        conversationId = handle.conversationId,
                        mode = handle.mode,
                        hostId = handle.hostId,
                        workspacePath = handle.workspacePath,
                        st = partialState,
                    )
                }
                runCatching {
                    val outcome = RemoteOutcomeExtractor.extractConciseOutcome(partialState.items)
                    val files = RemoteOutcomeExtractor.extractChangedFiles(partialState.items)
                    batchStore.updateTaskStatus(
                        childConversationId = handle.conversationId,
                        status = OrchestrationBatchTaskRecord.STATUS_ERROR,
                        outcomeSummary = outcome,
                        errorMessage = "Background session paused due to Android dataSync time limit.",
                        changedFiles = files,
                        clearPendingApproval = true,
                    )?.let { publishBatch(it) }
                }
            }
        }
        teardownRemoteHandles(removed, cancelExecutionJob = true, teardownScope = appScope)
        onSessionActiveChanged(false)
    }

    // ── Child Transition & Automatic Parent Synthesis ───────────────────────

    internal fun notifyParentOfChildTransition(
        childConversationId: String,
        targetLabel: String,
        targetType: String,
        status: String,
        state: SessionUiState,
    ) {
        appScope.launch(ioDispatcher) {
            handleChildTransitionSync(
                childConversationId = childConversationId,
                targetLabel = targetLabel,
                targetType = targetType,
                status = status,
                state = state,
            )
        }
    }

    internal suspend fun handleChildTransitionSync(
        childConversationId: String,
        targetLabel: String,
        targetType: String,
        status: String,
        state: SessionUiState,
    ) {
        val childRecord = conversationStore.getConversation(childConversationId)
        val parentConvId = childRecord?.parentConversationId ?: return
        val changedFiles = RemoteOutcomeExtractor.extractChangedFiles(state.items)
        val conciseOutcome = RemoteOutcomeExtractor.extractConciseOutcome(state.items)
        val errorText = if (status == "error") RemoteOutcomeExtractor.extractLatestError(state) else null
        val pendingPerm = if (status == "needs approval") state.pendingPermission else null

        val cardTransform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard = { card ->
            card.copy(
                status = status,
                targetType = targetType,
                outcomeSummary = conciseOutcome ?: card.outcomeSummary,
                errorMessage = if (status == "error") (errorText ?: "Remote task failed.") else null,
                changedFilesCount = changedFiles.size.takeIf { it > 0 } ?: card.changedFilesCount,
                pendingApprovalId = pendingPerm?.requestId,
                pendingApprovalTitle = pendingPerm?.title,
            )
        }
        uiBridge?.onParentHandoffCardUpdated(parentConvId, childConversationId, cardTransform)
        conversationStore.updateHandoffCard(parentConvId, childConversationId, cardTransform)

        val updatedBatch = batchStore.updateTaskStatus(
            childConversationId = childConversationId,
            status = status,
            outcomeSummary = conciseOutcome,
            errorMessage = errorText,
            changedFiles = changedFiles,
            pendingApprovalId = pendingPerm?.requestId,
            pendingApprovalTitle = pendingPerm?.title,
            clearPendingApproval = status != "needs approval",
        )
        if (updatedBatch != null) {
            publishBatch(updatedBatch)
        }

        val handle = pool.get(childConversationId)
        val isTerminal = status == "completed" || status == "error"
        val isApproval = status == "needs approval" && pendingPerm != null
        if (!isTerminal && !isApproval) return

        if (isApproval) {
            val approvalId = pendingPerm.requestId
            if (handle?.lastApprovalNotificationId == approvalId) return
            handle?.lastApprovalNotificationId = approvalId
        } else {
            val terminalKey = "$status:${state.items.size}:${conciseOutcome.orEmpty()}:${errorText.orEmpty()}"
            if (handle?.lastTerminalNotificationKey == terminalKey) return
            handle?.lastTerminalNotificationKey = terminalKey
        }

        val prefix = if (targetType == TimelineItem.HandoffCard.TARGET_CLOUD_REMOTE_AGENT) {
            "Cloud Agent · $targetLabel"
        } else {
            "Remote · $targetLabel"
        }
        val filesSuffix = if (changedFiles.isNotEmpty()) {
            " (${changedFiles.size} file${if (changedFiles.size == 1) "" else "s"} changed)"
        } else {
            ""
        }
        val noticeText = when (status) {
            "completed" -> "$prefix completed$filesSuffix: ${conciseOutcome ?: "Task finished."}"
            "error" -> "$prefix failed: ${errorText ?: "Remote execution error."}"
            else -> "$prefix needs approval: ${pendingPerm?.title ?: "Permission requested."}"
        }
        val noticeItem = TimelineItem.SystemNotice(
            id = "ho_notice_${UUID.randomUUID().toString().take(8)}",
            message = noticeText,
            isError = status == "error",
        )
        // Only append static SystemNotice when NOT part of an auto-synthesizing batch (or on approval/error),
        // keeping the timeline clean while preserving visibility when Auto-synthesize is disabled.
        val suppressStaticCompletionNotice = isTerminal && updatedBatch != null && updatedBatch.autoSynthesize
        if (!suppressStaticCompletionNotice) {
            uiBridge?.onParentTimelineAppend(parentConvId, noticeItem)
            conversationStore.appendMessage(parentConvId, noticeItem)
        }

        val inboxTitle = when (status) {
            "completed" -> "$prefix completed"
            "error" -> "$prefix failed"
            else -> "$prefix needs approval"
        }
        val inboxSummary = buildString {
            when (status) {
                "completed" -> append(conciseOutcome ?: "Task finished.")
                "error" -> append(errorText ?: "Remote execution error.")
                else -> append(pendingPerm?.title ?: "Approval required.")
            }
            if (changedFiles.isNotEmpty()) {
                append("\n\nChanged files (${changedFiles.size}): ${changedFiles.take(8).joinToString(", ")}")
            }
        }
        routineStore.addInboxItem(
            InboxItemRecord(
                itemId = "ho_inbox_${UUID.randomUUID().toString().take(10)}",
                source = InboxItemRecord.SOURCE_REMOTE_HANDOFF,
                title = inboxTitle,
                summaryMarkdown = inboxSummary,
                conversationId = childConversationId,
                isRead = false,
                createdAt = ConversationStore.nowIso(),
            ),
        )
        if (isApproval) {
            val isInForeground = (context as? AgyntApp)?.foregroundTracker?.isInForeground?.value == true
            if (!isInForeground || uiBridge?.activeConversationId != childConversationId) {
                val notifId = AgyntNotifications.acpApprovalNotificationId(
                    conversationId = childConversationId,
                    requestId = pendingPerm.requestId,
                )
                val prompt = InlineAcpPermissionPrompt(
                    conversationId = childConversationId,
                    requestId = pendingPerm.requestId,
                    sessionLabel = prefix,
                    toolTitle = SecretRedactor.redact(pendingPerm.title),
                    commandPreview = SecretRedactor.redact(pendingPerm.summary),
                    isRemoteHandoff = true,
                    isRedacted = true,
                )
                AgyntNotifications.safeNotify(
                    context = context,
                    id = notifId,
                    notification = AgyntNotifications.buildAcpApprovalNotification(
                        context = context,
                        prompt = prompt,
                        notificationId = notifId,
                    ),
                )
            }
        }
        onInboxChanged()
        uiBridge?.onRefreshConversationsAndInbox()

        if (isTerminal && updatedBatch != null && updatedBatch.canAutoSynthesize) {
            var launchImmediately = false
            synchronized(pendingSynthesisLock) {
                if (uiBridge?.isParentConversationStreaming(parentConvId) == true) {
                    pendingSynthesisBatchIds.getOrPut(parentConvId) { LinkedHashSet() }.add(updatedBatch.batchId)
                } else {
                    launchImmediately = true
                }
            }
            if (launchImmediately) {
                appScope.launch(ioDispatcher) {
                    executeSynthesisIfEligible(updatedBatch.batchId, manual = false)
                }
            } else if (uiBridge?.isParentConversationStreaming(parentConvId) != true) {
                // Parent turn ended concurrently with queueing; drain immediately to prevent a lost wakeup.
                onParentTurnEnded(parentConvId)
            }
        }
    }

    internal suspend fun executeSynthesisIfEligible(batchId: String, manual: Boolean) {
        val claimed = batchStore.tryClaimSynthesis(batchId, manual = manual) ?: return
        publishBatch(claimed)
        val parentConvId = claimed.parentConversationId
        acquireActiveSynthesis(parentConvId)
        try {
            val taskContexts = claimed.tasks.map { task ->
                val liveState = pool.get(task.childConversationId)?.controller?.state?.value
                val items = liveState?.items?.takeIf { it.isNotEmpty() }
                    ?: conversationStore.loadMessages(task.childConversationId)
                val files = RemoteOutcomeExtractor.extractChangedFiles(items).ifEmpty { task.changedFiles }
                val reply = RemoteOutcomeExtractor.extractLatestReply(items, maxChars = 1600)
                val err = liveState?.let { RemoteOutcomeExtractor.extractLatestError(it) } ?: task.errorMessage
                SynthesisTaskContext(
                    task = task,
                    latestReply = reply,
                    changedFiles = files,
                    errorText = err,
                )
            }
            val prompt = OrchestrationSynthesisPromptBuilder.buildPrompt(
                batch = claimed,
                taskContexts = taskContexts,
                isEarlySynthesis = manual && !claimed.allTasksTerminal,
            )

            val interactiveMessageId = uiBridge?.tryRunInteractiveSynthesis(
                parentConversationId = parentConvId,
                batch = claimed,
                synthesisPrompt = prompt,
            )
            if (interactiveMessageId != null) {
                batchStore.markSynthesisFinished(claimed.batchId, interactiveMessageId, succeeded = true)
                    ?.let { publishBatch(it) }
                uiBridge?.onRefreshConversationsAndInbox()
                return
            }

            // Headless synthesis path (AgyntViewModel absent or parent conversation not currently open)
            val parentRecord = conversationStore.getConversation(parentConvId)
            val synthesizedText = runCatching {
                runHeadlessSynthesis(parentRecord, prompt)
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: OrchestrationSynthesisPromptBuilder.buildFallbackSummary(claimed, taskContexts)

            val msgId = "synth_${UUID.randomUUID().toString().take(8)}"
            val synthMsg = TimelineItem.AssistantMessage(
                id = msgId,
                text = synthesizedText,
                synthesizedFromHostsCount = claimed.tasks.size,
                synthesisBatchId = claimed.batchId,
            )
            conversationStore.appendMessage(parentConvId, synthMsg)
            uiBridge?.onParentTimelineAppend(parentConvId, synthMsg)
            val now = ConversationStore.nowIso()
            if (parentRecord != null) {
                conversationStore.upsertConversation(
                    parentRecord.copy(
                        preview = synthesizedText.take(120),
                        status = "idle",
                        updatedAt = now,
                    ),
                )
            }
            routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = "synth_inbox_${UUID.randomUUID().toString().take(10)}",
                    source = InboxItemRecord.SOURCE_REMOTE_HANDOFF,
                    title = "Orchestration synthesis (${claimed.tasks.size} host${if (claimed.tasks.size == 1) "" else "s"})",
                    summaryMarkdown = synthesizedText,
                    conversationId = parentConvId,
                    isRead = false,
                    createdAt = now,
                ),
            )
            batchStore.markSynthesisFinished(claimed.batchId, msgId, succeeded = true)
                ?.let { publishBatch(it) }
            onInboxChanged()
            uiBridge?.onRefreshConversationsAndInbox()
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                runCatching {
                    batchStore.markSynthesisFinished(claimed.batchId, null, succeeded = false)
                        ?.let { publishBatch(it) }
                }
            }
            throw ce
        } catch (t: Throwable) {
            batchStore.markSynthesisFinished(claimed.batchId, null, succeeded = false)
                ?.let { publishBatch(it) }
        } finally {
            releaseActiveSynthesis(parentConvId)
        }
    }

    private suspend fun runHeadlessSynthesis(
        parentRecord: ConversationRecord?,
        synthesisPrompt: String,
    ): String {
        headlessSynthesizer?.let { custom ->
            return custom(parentRecord, synthesisPrompt)
        }
        val agentSlug = parentRecord?.agentId?.takeIf { it.isNotBlank() } ?: AgyCliContract.GUEST_AGENT_NAME
        val res = runtimeManagerProvider().runProotOneShot(
            command = RoutineCommandBuilder.buildCommand(
                prompt = synthesisPrompt,
                agentName = agentSlug,
            ),
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            timeoutMs = 120_000L,
        )
        return res.stdout.trim().ifBlank {
            throw IllegalStateException(res.stderr.ifBlank { "Headless synthesis returned empty output (exit ${res.exitCode})" })
        }
    }

    // ── Detached SSH Execution ──────────────────────────────────────────────

    private fun launchDetachedRemoteTurn(
        conversationId: String,
        host: RemoteHostRecord,
        workspacePath: String,
        existingSid: String?,
        priorItems: List<TimelineItem>,
        prompt: String,
        wirePrompt: String,
        isFollowup: Boolean,
    ) {
        val userMsg = TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", prompt)
        val baseItems = if (isFollowup) priorItems + userMsg else listOf(userMsg)
        val execJob = appScope.launch(ioDispatcher) {
            updateForegroundKeepalive(title = host.label, subtitle = "Detached task on ${host.label}...", conversationId = conversationId)
            try {
                if (isFollowup) {
                    conversationStore.replaceMessages(conversationId, baseItems)
                }
                uiBridge?.onRefreshConversationsAndInbox()
                val auth = loadAuthForHost(host)
                if (auth == null) {
                    val errItem = TimelineItem.SystemNotice("err_${UUID.randomUUID().toString().take(6)}", "SSH key not found in vault.", isError = true)
                    val errItems = baseItems + errItem
                    conversationStore.replaceMessages(conversationId, errItems)
                    conversationStore.getConversation(conversationId)?.let { existing ->
                        conversationStore.upsertConversation(existing.copy(status = "error", updatedAt = ConversationStore.nowIso()))
                    }
                    val errState = SessionUiState(items = errItems, status = "error", errorMessage = errItem.message)
                    uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_SSH, errState)
                    notifyParentOfChildTransition(
                        childConversationId = conversationId,
                        targetLabel = host.label,
                        targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                        status = "error",
                        state = errState,
                    )
                    uiBridge?.onRefreshConversationsAndInbox()
                    return@launch
                }

                val checkpointMgr = remoteGitCheckpointManagerProvider?.invoke()
                val preSnapshot = checkpointMgr?.capturePreTurnSnapshot(
                    host = host,
                    auth = auth,
                    workspacePath = workspacePath,
                    conversationId = conversationId,
                    turnKey = userMsg.id,
                )
                if (checkpointMgr != null && preSnapshot != null) {
                    checkpointMgr.persistPreTurnCheckpoint(
                        conversationId = conversationId,
                        turnMessageId = userMsg.id,
                        host = host,
                        auth = auth,
                        workspacePath = workspacePath,
                        snapshot = preSnapshot,
                    )
                    if (preSnapshot.isGitRepo && !preSnapshot.treeOid.isNullOrBlank()) {
                        batchStore.updateTaskGitCheckpoints(
                            childConversationId = conversationId,
                            hostId = host.hostId,
                            preTreeOid = preSnapshot.treeOid,
                        )?.let { publishBatch(it) }
                    }
                }

                var outText = ""
                var convSid: String? = existingSid
                val assistantId = "a_${UUID.randomUUID().toString().take(8)}"
                val outcome = try {
                    runCatching {
                        sshClient.runDetachedServerTurn(
                            host = host,
                            auth = auth,
                            workspacePath = workspacePath,
                            acpSessionId = existingSid,
                            prompt = wirePrompt,
                            onTextDelta = { chunk ->
                                outText += chunk
                                val streamState = SessionUiState(
                                    sessionId = convSid,
                                    items = baseItems + TimelineItem.AssistantMessage(assistantId, outText),
                                    status = "streaming",
                                )
                                uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_SSH, streamState)
                            },
                            onSessionId = { convSid = it },
                        )
                    }
                } finally {
                    if (checkpointMgr != null && preSnapshot?.isGitRepo == true && !preSnapshot.treeOid.isNullOrBlank()) {
                        withContext(NonCancellable) {
                            val postCp = checkpointMgr.captureAndPersistPostTurnCheckpoint(
                                conversationId = conversationId,
                                turnMessageId = userMsg.id,
                                host = host,
                                auth = auth,
                                workspacePath = workspacePath,
                                preTreeOid = preSnapshot.treeOid,
                                turnKey = userMsg.id,
                            )
                            if (!postCp?.postTreeOid.isNullOrBlank()) {
                                batchStore.updateTaskGitCheckpoints(
                                    childConversationId = conversationId,
                                    postTreeOid = postCp?.postTreeOid,
                                )?.let { publishBatch(it) }
                            }
                        }
                    }
                }
                val finalItems = baseItems.toMutableList()
                if (outText.isNotBlank()) finalItems.add(TimelineItem.AssistantMessage(assistantId, outText))
                var finalStatus = "idle"
                var errMsg: String? = null
                outcome.onSuccess { res ->
                    if (res.exitCode != 0 && outText.isBlank()) {
                        finalStatus = "error"
                        val detachedError = res.stderr.ifBlank { "Detached run failed (exit ${res.exitCode})" }
                        errMsg = detachedError
                        finalItems.add(
                            TimelineItem.SystemNotice(
                                "err_${UUID.randomUUID().toString().take(6)}",
                                detachedError,
                                isError = true,
                            ),
                        )
                    }
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    finalStatus = "error"
                    val failureMsg = t.message ?: "Detached SSH error"
                    errMsg = failureMsg
                    finalItems.add(
                        TimelineItem.SystemNotice(
                            "err_${UUID.randomUUID().toString().take(6)}",
                            failureMsg,
                            isError = true,
                        ),
                    )
                }
                conversationStore.replaceMessages(conversationId, finalItems)
                conversationStore.getConversation(conversationId)?.let { existing ->
                    conversationStore.upsertConversation(
                        existing.copy(
                            acpSessionId = convSid ?: existing.acpSessionId,
                            preview = outText.take(120).ifBlank { existing.preview },
                            status = finalStatus,
                            updatedAt = ConversationStore.nowIso(),
                        ),
                    )
                }
                val finalState = SessionUiState(
                    sessionId = convSid,
                    items = finalItems,
                    status = finalStatus,
                    errorMessage = errMsg,
                )
                uiBridge?.onChildSessionStateChanged(conversationId, ConversationRecord.MODE_PROJECT_SSH, finalState)
                notifyParentOfChildTransition(
                    childConversationId = conversationId,
                    targetLabel = host.label,
                    targetType = TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                    status = if (finalStatus == "error") "error" else "completed",
                    state = finalState,
                )
                uiBridge?.onRefreshConversationsAndInbox()
            } finally {
                syncKeepaliveAfterSessionChange()
            }
        }
        val handle = RemoteSessionHandle(
            conversationId = conversationId,
            mode = ConversationRecord.MODE_PROJECT_SSH,
            hostId = host.hostId,
            targetLabel = host.label,
            workspacePath = workspacePath,
            executionJob = execJob,
            isDetached = true,
        )
        val evicted = pool.put(handle, protectedConversationId = uiBridge?.activeConversationId)
        teardownRemoteHandles(evicted, reason = "evicted")
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun resolveParentTurnContext(parentOverride: String?): Pair<String?, String> {
        if (!parentOverride.isNullOrBlank()) {
            val turnKey = activeTurnKeyByParent[parentOverride]
                ?: "turn_${parentOverride.take(8)}"
            return parentOverride to turnKey
        }
        val bridgeParent = uiBridge?.takeIf {
            it.activeConversationMode == ConversationRecord.MODE_ASSISTANT_LOCAL
        }?.activeConversationId
        if (!bridgeParent.isNullOrBlank()) {
            val turnKey = activeTurnKeyByParent.computeIfAbsent(bridgeParent) {
                "turn_${UUID.randomUUID().toString().take(8)}"
            }
            return bridgeParent to turnKey
        }
        val headless = synchronized(headlessParentTurnLock) { activeHeadlessParent }
        if (headless != null) {
            return headless
        }
        return null to "turn_orphan"
    }

    private fun buildWirePrompt(rawPrompt: String, shareMemory: Boolean): String {
        if (!shareMemory) return rawPrompt
        val selected = uiBridge?.projectMemorySelectedFiles.orEmpty()
        val brief = runCatching {
            workspaceManagerProvider().compileMemoryBrief(selected)
        }.getOrNull()
        return ProjectMemoryPromptAssembler.prependBriefIfNeeded(
            rawPrompt = rawPrompt,
            brief = brief,
            isFirstTurn = true,
            sharingEnabled = true,
        )
    }

    private fun mapSessionStatusToCardStatus(st: SessionUiState): String? = when (st.status) {
        "connecting" -> "starting"
        "streaming" -> "running"
        "awaiting_approval" -> "needs approval"
        "error" -> "error"
        "idle" -> if (st.items.any { it is TimelineItem.AssistantMessage || it is TimelineItem.ToolCallBlock }) "completed" else null
        else -> null
    }

    private fun updateParentHandoffCard(
        parentConversationId: String?,
        targetConversationId: String,
        persistScope: CoroutineScope = appScope,
        transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
    ) {
        if (parentConversationId == null) return
        uiBridge?.onParentHandoffCardUpdated(parentConversationId, targetConversationId, transform)
        persistScope.launch(ioDispatcher + NonCancellable) {
            conversationStore.updateHandoffCard(parentConversationId, targetConversationId, transform)
        }
    }

    private fun persistSnapshotNow(
        conversationId: String,
        mode: String,
        hostId: String?,
        workspacePath: String,
        st: SessionUiState,
    ) {
        val now = ConversationStore.nowIso()
        val existing = conversationStore.getConversation(conversationId)
        val fallbackTitle = if (mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            workspacePath.takeIf { it.isNotBlank() && it != "default" } ?: "Cloud Agent"
        } else {
            workspacePath.trimEnd('/').substringAfterLast('/').ifEmpty { "Remote Project" }
        }
        val preview = RemoteOutcomeExtractor.extractConciseOutcome(st.items, maxChars = 120)
            ?: existing?.preview
            ?: ""
        conversationStore.upsertConversation(
            (existing ?: ConversationRecord(
                conversationId = conversationId,
                mode = mode,
                hostId = hostId,
                workspacePath = workspacePath,
                title = fallbackTitle,
                updatedAt = now,
                createdAt = now,
            )).copy(
                acpSessionId = st.sessionId ?: existing?.acpSessionId,
                workspacePath = workspacePath,
                preview = preview,
                status = st.status,
                updatedAt = now,
            ),
        )
        if (st.items.isNotEmpty()) {
            conversationStore.syncMessages(conversationId, st.items)
        }
    }

    private fun refreshRunningCloudConversationId() {
        val runningId = pool.snapshot()
            .firstOrNull { it.mode == ConversationRecord.MODE_PROJECT_CLOUD && it.isBusy }
            ?.conversationId
        _runningCloudConversationId.value = runningId
        uiBridge?.onRunningCloudConversationChanged(runningId)
    }

    private fun updateForegroundKeepalive(
        title: String,
        subtitle: String,
        conversationId: String?,
    ) {
        val keepaliveOn = runCatching { preferencesProvider().keepaliveEnabled.value }.getOrDefault(true)
        if (!keepaliveOn) return
        onSessionActiveChanged(true)
        AgyntSessionService.startOrUpdate(
            context = context,
            title = title,
            subtitle = subtitle,
            conversationId = conversationId,
        )
    }

    private fun syncKeepaliveAfterSessionChange() {
        refreshRunningCloudConversationId()
        if (uiBridge == null && !pool.hasAnyBusy()) {
            onSessionActiveChanged(false)
            AgyntSessionService.stop(context)
        }
    }

    private fun publishBatch(batch: OrchestrationBatchRecord) {
        _batchesById.update { cur -> cur + (batch.batchId to batch) }
    }

    private fun refreshBatchesCache() {
        val all = runCatching { batchStore.listAllBatches() }.getOrDefault(emptyList())
        _batchesById.value = all.associateBy { it.batchId }
    }
}
