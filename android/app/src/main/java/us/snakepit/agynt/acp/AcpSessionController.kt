package us.snakepit.agynt.acp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.data.AttachmentStagingManager
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AcpRpcException(
    val code: Int,
    override val message: String,
    val data: JsonElement? = null,
) : IOException("ACP RPC error $code: $message")

/**
 * Unified JSON-RPC 2.0 session controller and timeline reducer over any
 * [AcpTransport]. Handles streaming deltas, tool call updates, dynamic
 * permission resolution, and elicitation questions.
 */
class AcpSessionController(
    private val transport: AcpTransport,
    private val target: ExecutionTarget,
    private val clientName: String = "agynt-android",
    private val clientVersion: String = BuildConfig.VERSION_NAME,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val onTurnUsageRecorded: ((TurnUsageDelta) -> Unit)? = null,
) {
    private enum class TailKind {
        ASSISTANT,
        USER,
        THOUGHT,
    }

    private data class QueuedPermission(
        val ui: PendingPermission,
        val options: List<PermissionOption>,
        val deferred: CompletableDeferred<JsonObject>,
    )

    private data class QueuedQuestion(
        val ui: PendingQuestion,
        val deferred: CompletableDeferred<JsonObject>,
    )

    private val nextRequestId = AtomicInteger(1)
    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JsonElement?>>()
    private val gateLock = Any()
    private val permissionQueue = ArrayDeque<QueuedPermission>()
    private val questionQueue = ArrayDeque<QueuedQuestion>()
    private val promptMutex = Mutex()
    private val promptGeneration = AtomicInteger(0)

    private val _state = MutableStateFlow(SessionUiState(target = target))
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val timelineLock = Any()
    private val usageLock = Any()
    private var lastRecordedUsage: TokenUsage = TokenUsage()
    private val backingItems = ArrayList<TimelineItem>()
    private val toolCallIndex = HashMap<String, Int>()
    private var tailKind: TailKind? = null
    private var tailId: String? = null
    private var tailAttachments: List<ComposerAttachment> = emptyList()
    private var tailVersionMeta: AssistantVersionMeta? = null
    private var pendingAssistantVersionMeta: AssistantVersionMeta? = null
    private val tailBuffer = StringBuilder()
    private var timelineDirty = false
    private var flushJob: Job? = null

    private var frameJob: Job? = null
    private var transportStateJob: Job? = null
    private var stderrJob: Job? = null
    private val itemCounter = AtomicInteger(0)

    private fun startCollectors() {
        if (frameJob != null) return
        frameJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incomingFrames.collect { frame ->
                handleIncomingFrame(frame)
            }
        }
        transportStateJob = scope.launch {
            transport.state.collect { tState ->
                _state.update { s ->
                    val nextStatus = when (tState) {
                        is TransportState.Connecting -> "connecting"
                        is TransportState.Error -> "error"
                        is TransportState.Disconnected -> if (s.status == "streaming") "idle" else s.status
                        else -> s.status
                    }
                    s.copy(
                        transportState = tState,
                        status = nextStatus,
                        errorMessage = (tState as? TransportState.Error)?.message ?: s.errorMessage,
                    )
                }
                if (tState is TransportState.Error || tState is TransportState.Disconnected) {
                    failAllPending(
                        IOException(
                            (tState as? TransportState.Error)?.message ?: "ACP transport disconnected.",
                        ),
                    )
                }
            }
        }
        stderrJob = scope.launch {
            transport.stderrTail.collect { lines ->
                _state.update { it.copy(stderrTail = lines) }
            }
        }
    }

    suspend fun initialize(timeoutMs: Long = 30_000L): JsonObject {
        startCollectors()
        transport.connect()
        val result = sendRequest(
            method = "initialize",
            params = buildJsonObject {
                put("protocolVersion", 1)
                put(
                    "clientCapabilities",
                    buildJsonObject {
                        put(
                            "fs",
                            buildJsonObject {
                                put("readTextFile", false)
                                put("writeTextFile", false)
                            },
                        )
                        put("terminal", false)
                        put(
                            "elicitation",
                            buildJsonObject {
                                put("form", buildJsonObject {})
                            },
                        )
                    },
                )
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", clientName)
                        put("version", clientVersion)
                    },
                )
            },
            timeoutMs = timeoutMs,
        )
        val obj = result as? JsonObject ?: buildJsonObject {}
        val serverVersion = obj["agentInfo"]
            ?.let { it as? JsonObject }
            ?.get("version")
            ?.jsonPrimitive?.contentOrNull
        _state.update {
            it.copy(
                agyServerVersion = serverVersion,
                status = "idle",
                errorMessage = null,
            )
        }
        return obj
    }

    suspend fun newSession(cwd: String, timeoutMs: Long = 30_000L): String {
        emitUsageDelta(emitIfZero = false)
        val result = sendRequest(
            method = "session/new",
            params = buildJsonObject {
                put("cwd", cwd)
                put("mcpServers", buildJsonArray {})
            },
            timeoutMs = timeoutMs,
        ) as? JsonObject ?: throw IOException("session/new returned non-object result.")

        val sessionId = result["sessionId"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("session/new did not return a sessionId.")
        val configOptions = parseConfigOptions(result["configOptions"])
        promptGeneration.incrementAndGet()
        cancelPendingGates()
        synchronized(usageLock) {
            lastRecordedUsage = TokenUsage()
        }
        synchronized(timelineLock) {
            resetTimelineLocked(emptyList())
            _state.update {
                it.copy(
                    sessionId = sessionId,
                    configOptions = configOptions.ifEmpty { it.configOptions },
                    items = emptyList(),
                    usage = TokenUsage(),
                    title = "New Chat",
                    status = "idle",
                    errorMessage = null,
                    pendingPermission = null,
                    pendingQuestion = null,
                )
            }
        }
        return sessionId
    }

    fun restoreCachedView(
        acpSessionId: String?,
        title: String,
        items: List<TimelineItem>,
    ) {
        cancelPendingGates()
        synchronized(timelineLock) {
            resetTimelineLocked(items)
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    sessionId = acpSessionId,
                    title = title.ifBlank { "New Chat" },
                    items = snapshot,
                    status = "idle",
                    errorMessage = null,
                    pendingPermission = null,
                    pendingQuestion = null,
                )
            }
        }
    }

    suspend fun attachOrResume(acpSessionId: String?, cwd: String, timeoutMs: Long = 30_000L): String {
        if (_state.value.transportState !is TransportState.Connected) {
            initialize(timeoutMs)
        }
        flushTimeline()
        val cachedItems = _state.value.items
        val cachedTitle = _state.value.title
        if (!acpSessionId.isNullOrBlank()) {
            try {
                loadSession(acpSessionId, cwd, timeoutMs)
                synchronized(timelineLock) {
                    flushPendingLocked()
                    if (backingItems.isEmpty() && tailKind == null && cachedItems.isNotEmpty()) {
                        resetTimelineLocked(cachedItems)
                        val snapshot = snapshotLocked()
                        _state.update { it.copy(items = snapshot, title = cachedTitle) }
                    }
                }
                return acpSessionId
            } catch (rpc: AcpRpcException) {
                if (rpc.code != -32002) throw rpc
                // Underlying CLI no longer has that session on disk; start a fresh
                // ACP session while preserving the cached transcript in the UI.
                val freshId = newSession(cwd, timeoutMs)
                if (cachedItems.isNotEmpty()) {
                    synchronized(timelineLock) {
                        resetTimelineLocked(cachedItems)
                        val snapshot = snapshotLocked()
                        _state.update { it.copy(items = snapshot, title = cachedTitle) }
                    }
                }
                return freshId
            }
        }
        val freshId = newSession(cwd, timeoutMs)
        if (cachedItems.isNotEmpty()) {
            synchronized(timelineLock) {
                resetTimelineLocked(cachedItems)
                val snapshot = snapshotLocked()
                _state.update { it.copy(items = snapshot, title = cachedTitle) }
            }
        }
        return freshId
    }

    suspend fun disconnectPreservingView() {
        emitUsageDelta(emitIfZero = false)
        val sid = _state.value.sessionId
        promptGeneration.incrementAndGet()
        flushTimeline()
        cancelPendingGates()
        if (sid != null && _state.value.transportState is TransportState.Connected) {
            runCatching {
                sendRequest(
                    method = "session/close",
                    params = buildJsonObject { put("sessionId", sid) },
                    timeoutMs = 1_500L,
                )
            }
        }
        transport.disconnect(graceful = true)
        frameJob?.cancel()
        transportStateJob?.cancel()
        stderrJob?.cancel()
        frameJob = null
        transportStateJob = null
        stderrJob = null
        synchronized(timelineLock) {
            flushJob?.cancel()
            flushJob = null
            timelineDirty = false
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    items = snapshot,
                    status = "idle",
                    pendingPermission = null,
                    pendingQuestion = null,
                )
            }
        }
    }

    suspend fun loadSession(sessionId: String, cwd: String, timeoutMs: Long = 30_000L) {
        emitUsageDelta(emitIfZero = false)
        synchronized(usageLock) {
            lastRecordedUsage = TokenUsage()
        }
        synchronized(timelineLock) {
            resetTimelineLocked(emptyList())
            _state.update {
                it.copy(
                    sessionId = sessionId,
                    items = emptyList(),
                    usage = TokenUsage(),
                    status = "connecting",
                    errorMessage = null,
                )
            }
        }
        val result = sendRequest(
            method = "session/load",
            params = buildJsonObject {
                put("sessionId", sessionId)
                put("cwd", cwd)
                put("mcpServers", buildJsonArray {})
            },
            timeoutMs = timeoutMs,
        ) as? JsonObject
        val configOptions = parseConfigOptions(result?.get("configOptions"))
        synchronized(timelineLock) {
            flushJob?.cancel()
            flushJob = null
            timelineDirty = false
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    items = snapshot,
                    configOptions = configOptions.ifEmpty { it.configOptions },
                    status = "idle",
                )
            }
        }
    }

    fun replaceTimelineItems(
        items: List<TimelineItem>,
        clearSessionId: Boolean = false,
    ) {
        synchronized(timelineLock) {
            resetTimelineLocked(items)
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    sessionId = if (clearSessionId) null else it.sessionId,
                    items = snapshot,
                )
            }
        }
    }

    suspend fun startFreshSessionWithItems(
        cwd: String,
        title: String,
        retainedItems: List<TimelineItem>,
        timeoutMs: Long = 30_000L,
    ): String {
        if (_state.value.transportState !is TransportState.Connected) {
            initialize(timeoutMs)
        }
        val freshId = newSession(cwd, timeoutMs)
        synchronized(timelineLock) {
            resetTimelineLocked(retainedItems)
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    items = snapshot,
                    title = title.ifBlank { "New Chat" },
                )
            }
        }
        return freshId
    }

    suspend fun sendPrompt(
        text: String,
        wirePromptText: String = text,
        attachments: List<ComposerAttachment> = emptyList(),
        assistantVersionMeta: AssistantVersionMeta? = null,
        imageEncoder: (ComposerAttachment) -> Pair<String, String>? = { att ->
            AttachmentStagingManager.encodeImageToBase64(att.localPath)
        },
        appendUserMessage: Boolean = true,
        onUserMessageCreated: ((String) -> Unit)? = null,
        onDispatched: (() -> Unit)? = null,
    ) {
        val trimmed = text.trim()
        val wireTrimmed = wirePromptText.trim().ifEmpty { trimmed }
        if (trimmed.isEmpty() && wireTrimmed.isEmpty() && attachments.isEmpty()) return

        val expectedGen = promptGeneration.get()
        promptMutex.withLock {
            if (promptGeneration.get() != expectedGen) {
                throw CancellationException("Prompt cancelled while queued.")
            }
            val sid = _state.value.sessionId ?: throw IllegalStateException("No active ACP session.")

            synchronized(timelineLock) {
                pendingAssistantVersionMeta = assistantVersionMeta
            }
            val userItemId = if (appendUserMessage) {
                nextItemId("u").also { id ->
                    appendItem(TimelineItem.UserMessage(id, trimmed, attachments))
                    onUserMessageCreated?.invoke(id)
                }
            } else {
                null
            }
            _state.update { it.copy(status = "streaming", errorMessage = null) }

            val structuredBlocks = if (attachments.isEmpty()) {
                buildPromptBlocks(wireTrimmed, attachments, imageEncoder)
            } else {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    buildPromptBlocks(wireTrimmed, attachments, imageEncoder)
                }
            }

            var dispatched = false
            val markDispatched: () -> Unit = {
                if (!dispatched) {
                    dispatched = true
                    onDispatched?.invoke()
                }
            }
            try {
                val result = try {
                    sendRequest(
                        method = "session/prompt",
                        params = buildJsonObject {
                            put("sessionId", sid)
                            put("prompt", structuredBlocks)
                        },
                        timeoutMs = null,
                        onSent = markDispatched,
                    ) as? JsonObject
                } catch (rpc: AcpRpcException) {
                    if (attachments.isEmpty() || !isMultimodalRejection(rpc)) throw rpc
                    // Older agents that reject multimodal content blocks fall back to a
                    // plain text prompt referencing the staged `/root/agynt/incoming/` files.
                    val fallbackPrompt = buildFallbackPromptBlocks(wireTrimmed, attachments)
                    sendRequest(
                        method = "session/prompt",
                        params = buildJsonObject {
                            put("sessionId", sid)
                            put("prompt", fallbackPrompt)
                        },
                        timeoutMs = null,
                        onSent = markDispatched,
                    ) as? JsonObject
                }
                val stopReason = result?.get("stopReason")?.jsonPrimitive?.contentOrNull
                if (stopReason == "cancelled") {
                    appendItem(TimelineItem.SystemNotice(nextItemId("sys"), "Turn cancelled."))
                }
                cancelPendingGates()
                synchronized(timelineLock) {
                    flushJob?.cancel()
                    flushJob = null
                    timelineDirty = false
                    val snapshot = snapshotLocked()
                    _state.update {
                        it.copy(
                            items = snapshot,
                            status = "idle",
                            pendingPermission = null,
                            pendingQuestion = null,
                        )
                    }
                }
                emitUsageDelta(emitIfZero = true)
            } catch (t: Throwable) {
                cancelPendingGates()
                if (t is CancellationException) {
                    flushTimeline()
                    throw t
                }
                if (!dispatched) {
                    synchronized(timelineLock) {
                        flushJob?.cancel()
                        flushJob = null
                        finalizeTailLocked()
                        if (userItemId != null && backingItems.removeAll { it.id == userItemId }) {
                            rebuildToolCallIndexLocked()
                        }
                        timelineDirty = false
                        val snapshot = snapshotLocked()
                        _state.update { current ->
                            current.copy(
                                items = snapshot,
                                status = "error",
                                errorMessage = t.message ?: "Prompt failed.",
                            )
                        }
                    }
                    throw t
                }
                val mapped = ChatErrorMapper.mapMidTurnError(t, target)
                synchronized(timelineLock) {
                    flushPendingLocked()
                    _state.update {
                        it.copy(
                            status = "error",
                            errorMessage = mapped.summary,
                        )
                    }
                }
                appendItem(
                    TimelineItem.SystemNotice(
                        id = nextItemId("err"),
                        message = mapped.summary,
                        isError = true,
                        recoveryAction = mapped.recoveryAction,
                        failedPrompt = trimmed,
                        technicalDetail = mapped.technicalDetail,
                    ),
                )
            } finally {
                synchronized(timelineLock) {
                    finalizeTailLocked()
                    pendingAssistantVersionMeta = null
                }
            }
        }
    }

    private fun buildPromptBlocks(
        trimmedText: String,
        attachments: List<ComposerAttachment>,
        imageEncoder: (ComposerAttachment) -> Pair<String, String>?,
    ): JsonArray = buildJsonArray {
        if (trimmedText.isNotEmpty()) {
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", trimmedText)
                },
            )
        }
        attachments.forEach { att ->
            if (att.isImage) {
                val encoded = runCatching { imageEncoder(att) }.getOrNull()
                if (encoded != null) {
                    val (b64, encodedMime) = encoded
                    add(
                        buildJsonObject {
                            put("type", "image")
                            put("data", b64)
                            put("mimeType", encodedMime)
                        },
                    )
                } else {
                    add(buildResourceLinkBlock(att))
                }
            } else {
                add(buildResourceLinkBlock(att))
            }
        }
    }

    private fun buildResourceLinkBlock(att: ComposerAttachment): JsonObject = buildJsonObject {
        put("type", "resource_link")
        put("uri", "file://${att.guestPath}")
        put("name", att.displayName)
        put("mimeType", att.mimeType)
    }

    private fun buildFallbackPromptBlocks(
        trimmedText: String,
        attachments: List<ComposerAttachment>,
    ): JsonArray = buildJsonArray {
        val combined = buildString {
            if (trimmedText.isNotEmpty()) {
                appendLine(trimmedText)
                appendLine()
            }
            appendLine("Attached files staged in workspace:")
            attachments.forEach { att ->
                appendLine("- ${att.displayName} (${att.mimeType}): ${att.guestPath}")
            }
        }.trim()
        add(
            buildJsonObject {
                put("type", "text")
                put("text", combined)
            },
        )
    }

    private fun isMultimodalRejection(rpc: AcpRpcException): Boolean {
        if (rpc.code == -32602) return true
        val lower = rpc.message.lowercase()
        return lower.contains("image") ||
            lower.contains("resource_link") ||
            lower.contains("content block") ||
            lower.contains("unsupported content") ||
            lower.contains("multimodal")
    }

    fun appendExternalItem(item: TimelineItem) {
        appendItem(item)
    }

    fun tagLatestAssistantMessageAsSynthesis(batchId: String, hostsCount: Int): String? {
        var taggedId: String? = null
        _state.update { cur ->
            val lastIdx = cur.items.indexOfLast { it is TimelineItem.AssistantMessage }
            if (lastIdx < 0) return@update cur
            val updated = cur.items.toMutableList()
            val target = updated[lastIdx] as TimelineItem.AssistantMessage
            taggedId = target.id
            updated[lastIdx] = target.copy(
                synthesizedFromHostsCount = hostsCount,
                synthesisBatchId = batchId,
            )
            cur.copy(items = updated)
        }
        return taggedId
    }

    fun updateHandoffCardStatus(targetConversationId: String, status: String) {
        updateHandoffCard(targetConversationId) { it.copy(status = status) }
    }

    fun updateHandoffCard(
        targetConversationId: String,
        transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
    ): Boolean {
        synchronized(timelineLock) {
            flushJob?.cancel()
            flushJob = null
            finalizeTailLocked()
            var changed = false
            for (i in backingItems.indices) {
                val item = backingItems[i]
                if (item is TimelineItem.HandoffCard && item.targetConversationId == targetConversationId) {
                    val updated = transform(item)
                    if (updated != item) {
                        backingItems[i] = updated
                        changed = true
                    }
                }
            }
            if (changed || timelineDirty) {
                timelineDirty = false
                val snapshot = snapshotLocked()
                _state.update { it.copy(items = snapshot) }
            }
            return changed
        }
    }

    suspend fun cancelTurn() {
        val sid = _state.value.sessionId ?: return
        promptGeneration.incrementAndGet()
        cancelPendingGates()
        runCatching {
            transport.send(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "session/cancel")
                    put("params", buildJsonObject { put("sessionId", sid) })
                },
            )
        }
    }

    suspend fun setConfigOption(configId: String, value: String): List<ConfigOption> {
        val sid = _state.value.sessionId ?: throw IllegalStateException("No active ACP session.")
        val result = sendRequest(
            method = "session/set_config_option",
            params = buildJsonObject {
                put("sessionId", sid)
                put("configId", configId)
                put("value", value)
            },
            timeoutMs = 15_000L,
        ) as? JsonObject
        val updated = parseConfigOptions(result?.get("configOptions"))
        if (updated.isNotEmpty()) {
            _state.update { it.copy(configOptions = updated) }
        } else {
            _state.update { current ->
                current.copy(
                    configOptions = current.configOptions.map { opt ->
                        if (opt.id == configId) opt.copy(currentValue = value) else opt
                    },
                )
            }
        }
        return _state.value.configOptions
    }

    fun resolvePermission(
        requestId: String,
        decision: PermissionDecision,
        explicitOptionId: String? = null,
    ): Boolean {
        val entry: QueuedPermission
        synchronized(gateLock) {
            val idx = permissionQueue.indexOfFirst { it.ui.requestId == requestId }
            if (idx < 0) return false
            entry = permissionQueue.removeAt(idx)
            publishGateStateLocked()
        }
        val payload = buildPermissionOutcome(decision, entry.options, explicitOptionId)
        return entry.deferred.complete(payload)
    }

    fun resolveQuestion(
        requestId: String,
        action: String,
        content: Map<String, JsonElement> = emptyMap(),
    ): Boolean {
        val entry: QueuedQuestion
        synchronized(gateLock) {
            val idx = questionQueue.indexOfFirst { it.ui.requestId == requestId }
            if (idx < 0) return false
            entry = questionQueue.removeAt(idx)
            publishGateStateLocked()
        }
        val payload = buildJsonObject {
            put("action", action)
            if (action == "accept") {
                put("content", JsonObject(content))
            }
        }
        return entry.deferred.complete(payload)
    }

    suspend fun closeSession() {
        emitUsageDelta(emitIfZero = false)
        synchronized(usageLock) {
            lastRecordedUsage = TokenUsage()
        }
        val sid = _state.value.sessionId
        promptGeneration.incrementAndGet()
        flushTimeline()
        cancelPendingGates()
        if (sid != null) {
            runCatching {
                sendRequest(
                    method = "session/close",
                    params = buildJsonObject { put("sessionId", sid) },
                    timeoutMs = 1_500L,
                )
            }
        }
        transport.disconnect(graceful = true)
        frameJob?.cancel()
        transportStateJob?.cancel()
        stderrJob?.cancel()
        frameJob = null
        transportStateJob = null
        stderrJob = null
        synchronized(timelineLock) {
            flushJob?.cancel()
            flushJob = null
            timelineDirty = false
            val snapshot = snapshotLocked()
            _state.update {
                it.copy(
                    items = snapshot,
                    sessionId = null,
                    status = "idle",
                    pendingPermission = null,
                    pendingQuestion = null,
                )
            }
        }
    }

    private suspend fun sendRequest(
        method: String,
        params: JsonObject,
        timeoutMs: Long?,
        onSent: (() -> Unit)? = null,
    ): JsonElement? {
        val id = nextRequestId.getAndIncrement()
        val key = id.toString()
        val deferred = CompletableDeferred<JsonElement?>()
        pendingRequests[key] = deferred
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        return try {
            transport.send(frame)
            onSent?.invoke()
            if (timeoutMs != null) {
                withTimeout(timeoutMs) { deferred.await() }
            } else {
                deferred.await()
            }
        } catch (t: Throwable) {
            pendingRequests.remove(key)
            throw t
        }
    }

    private suspend fun handleIncomingFrame(frame: JsonObject) {
        val scalarId = frame["id"]?.takeIf { it !is JsonNull && it !is JsonObject && it !is JsonArray }
        val method = frame["method"]?.jsonPrimitive?.contentOrNull

        if (scalarId != null && method == null) {
            val key = scalarId.jsonPrimitive.content
            val deferred = pendingRequests.remove(key) ?: return
            val errorObj = frame["error"] as? JsonObject
            if (errorObj != null) {
                val code = errorObj["code"]?.jsonPrimitive?.intOrNull ?: -32603
                val msg = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: "ACP error"
                deferred.completeExceptionally(AcpRpcException(code, msg, errorObj["data"]))
            } else {
                deferred.complete(frame["result"])
            }
            return
        }

        val params = frame["params"] as? JsonObject ?: buildJsonObject {}
        if (method != null && scalarId == null) {
            if (method == "session/update") {
                val incomingSid = params["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val activeSid = _state.value.sessionId?.takeIf { it.isNotBlank() }
                if (incomingSid != null && (activeSid == null || incomingSid != activeSid)) {
                    return
                }
                val update = params["update"] as? JsonObject ?: return
                applySessionUpdate(update)
            }
            return
        }

        if (method != null && scalarId != null) {
            scope.launch {
                handleServerRequest(scalarId, method, params)
            }
        }
    }

    private suspend fun handleServerRequest(
        rpcId: JsonElement,
        method: String,
        params: JsonObject,
    ) {
        try {
            val result = when (method) {
                "session/request_permission" -> awaitPermission(params)
                "elicitation/create" -> {
                    val mode = params["mode"]?.jsonPrimitive?.contentOrNull
                    if (mode == "url") {
                        throw AcpRpcException(-32601, "Unsupported elicitation mode: url")
                    }
                    awaitQuestion(params)
                }
                else -> throw AcpRpcException(-32601, "Unsupported client method: $method")
            }
            transport.send(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", rpcId)
                    put("result", result)
                },
            )
        } catch (rpc: AcpRpcException) {
            runCatching {
                transport.send(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", rpcId)
                        put(
                            "error",
                            buildJsonObject {
                                put("code", rpc.code)
                                put("message", rpc.message)
                            },
                        )
                    },
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            runCatching {
                transport.send(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", rpcId)
                        put(
                            "result",
                            buildJsonObject {
                                put("outcome", buildJsonObject { put("outcome", "cancelled") })
                            },
                        )
                    },
                )
            }
        }
    }

    private fun publishGateStateLocked() {
        val nextPerm = permissionQueue.firstOrNull()?.ui
        val nextQuestion = questionQueue.firstOrNull()?.ui
        _state.update { current ->
            val nextStatus = when {
                nextPerm != null || nextQuestion != null -> "awaiting_approval"
                current.status == "awaiting_approval" -> "streaming"
                else -> current.status
            }
            current.copy(
                status = nextStatus,
                pendingPermission = nextPerm,
                pendingQuestion = nextQuestion,
            )
        }
    }

    private suspend fun awaitPermission(params: JsonObject): JsonObject {
        val requestId = "perm_${UUID.randomUUID().toString().take(8)}"
        val toolCall = params["toolCall"] as? JsonObject ?: buildJsonObject {}
        val toolCallId = toolCall["toolCallId"]?.jsonPrimitive?.contentOrNull
        val title = toolCall["title"]?.jsonPrimitive?.contentOrNull ?: "Tool permission requested"
        val kind = toolCall["kind"]?.jsonPrimitive?.contentOrNull ?: "other"
        val rawInput = toolCall["rawInput"] as? JsonObject
        val summary = rawInput?.get("CommandLine")?.jsonPrimitive?.contentOrNull
            ?: rawInput?.get("path")?.jsonPrimitive?.contentOrNull
            ?: rawInput?.get("AbsolutePath")?.jsonPrimitive?.contentOrNull
            ?: title

        val options = parsePermissionOptions(params["options"])
        val ui = PendingPermission(
            requestId = requestId,
            toolCallId = toolCallId,
            title = title,
            kind = kind,
            summary = summary,
            rawInputJson = rawInput?.toString(),
            options = options,
        )
        val deferred = CompletableDeferred<JsonObject>()
        val entry = QueuedPermission(ui = ui, options = options, deferred = deferred)

        flushTimeline()
        synchronized(gateLock) {
            permissionQueue.addLast(entry)
            publishGateStateLocked()
        }
        return try {
            deferred.await()
        } finally {
            synchronized(gateLock) {
                if (permissionQueue.remove(entry)) {
                    publishGateStateLocked()
                }
            }
        }
    }

    private suspend fun awaitQuestion(params: JsonObject): JsonObject {
        val requestId = "q_${UUID.randomUUID().toString().take(8)}"
        val message = params["message"]?.jsonPrimitive?.contentOrNull ?: "Question from Agynt"
        val schema = params["requestedSchema"] as? JsonObject ?: buildJsonObject {}
        val fields = parseQuestionFields(schema)
        val ui = PendingQuestion(
            requestId = requestId,
            message = message,
            fields = fields,
            requestedSchema = schema,
        )
        val deferred = CompletableDeferred<JsonObject>()
        val entry = QueuedQuestion(ui = ui, deferred = deferred)

        flushTimeline()
        synchronized(gateLock) {
            questionQueue.addLast(entry)
            publishGateStateLocked()
        }
        return try {
            deferred.await()
        } finally {
            synchronized(gateLock) {
                if (questionQueue.remove(entry)) {
                    publishGateStateLocked()
                }
            }
        }
    }

    internal fun applySessionUpdate(update: JsonObject) {
        val updateType = update["sessionUpdate"]?.jsonPrimitive?.contentOrNull ?: return
        when (updateType) {
            "agent_message_chunk" -> {
                val text = extractContentText(update["content"]) ?: return
                appendOrMergeText(isAssistant = true, chunk = text)
            }
            "agent_thought_chunk" -> {
                val text = extractContentText(update["content"]) ?: return
                appendOrMergeThought(text)
            }
            "user_message_chunk" -> {
                val text = extractContentText(update["content"]) ?: return
                appendOrMergeText(isAssistant = false, chunk = text)
            }
            "tool_call", "tool_call_update" -> {
                val callId = update["toolCallId"]?.jsonPrimitive?.contentOrNull ?: return
                val title = update["title"]?.jsonPrimitive?.contentOrNull
                val kind = update["kind"]?.jsonPrimitive?.contentOrNull
                val status = update["status"]?.jsonPrimitive?.contentOrNull
                val detail = extractToolDetail(update)
                upsertToolCall(callId, title, kind, status, detail)
            }
            "usage_update" -> {
                val parsedUsage = parseTokenUsage(update)
                _state.update { it.copy(usage = parsedUsage) }
            }
            "session_info_update" -> {
                val title = update["title"]?.jsonPrimitive?.contentOrNull
                val updatedSessionId = update["sessionId"]?.jsonPrimitive?.contentOrNull
                _state.update { current ->
                    current.copy(
                        title = if (!title.isNullOrBlank()) title else current.title,
                        sessionId = if (!updatedSessionId.isNullOrBlank()) updatedSessionId else current.sessionId,
                    )
                }
            }
            "config_option_update" -> {
                val parsed = parseConfigOptions(update["configOptions"])
                if (parsed.isNotEmpty()) {
                    _state.update { it.copy(configOptions = parsed) }
                } else {
                    val configId = update["configId"]?.jsonPrimitive?.contentOrNull
                        ?: update["id"]?.jsonPrimitive?.contentOrNull
                    val value = update["value"]?.jsonPrimitive?.contentOrNull
                        ?: update["currentValue"]?.jsonPrimitive?.contentOrNull
                    if (!configId.isNullOrBlank() && value != null) {
                        _state.update { current ->
                            current.copy(
                                configOptions = current.configOptions.map { opt ->
                                    if (opt.id == configId) opt.copy(currentValue = value) else opt
                                },
                            )
                        }
                    }
                }
            }
            "current_mode_update" -> {
                val modeId = update["currentModeId"]?.jsonPrimitive?.contentOrNull ?: return
                _state.update { current ->
                    current.copy(
                        configOptions = current.configOptions.map { opt ->
                            if (opt.id == "mode" || opt.category == "mode") {
                                opt.copy(currentValue = modeId)
                            } else {
                                opt
                            }
                        },
                    )
                }
            }
            "available_commands_update" -> {
                val cmds = (update["availableCommands"] as? JsonArray)?.mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    AvailableCommand(name, o["description"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }.orEmpty()
                _state.update { it.copy(availableCommands = cmds) }
            }
        }
    }

    private fun appendItem(item: TimelineItem) {
        synchronized(timelineLock) {
            flushJob?.cancel()
            flushJob = null
            finalizeTailLocked()
            backingItems.add(item)
            if (item is TimelineItem.ToolCallBlock) {
                toolCallIndex[item.toolCallId] = backingItems.lastIndex
            }
            timelineDirty = false
            val snapshot = snapshotLocked()
            _state.update { it.copy(items = snapshot) }
        }
    }

    private fun appendOrMergeText(isAssistant: Boolean, chunk: String) {
        if (chunk.isEmpty()) return
        val targetKind = if (isAssistant) TailKind.ASSISTANT else TailKind.USER
        val prefix = if (isAssistant) "a" else "u"
        appendToTail(targetKind, prefix, chunk)
    }

    private fun appendOrMergeThought(chunk: String) {
        if (chunk.isEmpty()) return
        appendToTail(TailKind.THOUGHT, "th", chunk)
    }

    private fun appendToTail(targetKind: TailKind, prefix: String, chunk: String) {
        synchronized(timelineLock) {
            if (tailKind == targetKind) {
                tailBuffer.append(chunk)
                timelineDirty = true
                scheduleFlushLocked()
                return
            }

            if (tailKind == null && tryPromoteBackingTailLocked(targetKind)) {
                tailBuffer.append(chunk)
                timelineDirty = true
                scheduleFlushLocked()
                return
            }

            finalizeTailLocked()
            tailKind = targetKind
            tailId = nextItemId(prefix)
            tailAttachments = emptyList()
            tailVersionMeta = if (targetKind == TailKind.ASSISTANT) {
                val meta = pendingAssistantVersionMeta
                if (meta != null) {
                    for (i in backingItems.indices) {
                        val existing = backingItems[i]
                        if (existing is TimelineItem.AssistantMessage && existing.versionGroupId == meta.groupId) {
                            backingItems[i] = existing.copy(versionGroupId = null, versionIndex = 1, versionCount = 1)
                        }
                    }
                }
                meta
            } else {
                null
            }
            tailBuffer.setLength(0)
            tailBuffer.append(chunk)
            timelineDirty = true
            flushPendingLocked()
        }
    }

    private fun upsertToolCall(
        callId: String,
        title: String?,
        kind: String?,
        status: String?,
        detail: String?,
    ) {
        synchronized(timelineLock) {
            finalizeTailLocked()
            val idx = toolCallIndex[callId]
            val existing = if (idx != null && idx in backingItems.indices) {
                backingItems[idx] as? TimelineItem.ToolCallBlock
            } else {
                null
            }
            if (existing != null && existing.toolCallId == callId && idx != null) {
                backingItems[idx] = existing.copy(
                    title = title?.takeIf { it.isNotBlank() } ?: existing.title,
                    kind = kind?.takeIf { it.isNotBlank() } ?: existing.kind,
                    status = status?.takeIf { it.isNotBlank() } ?: existing.status,
                    detail = detail?.takeIf { it.isNotBlank() } ?: existing.detail,
                )
            } else {
                val item = TimelineItem.ToolCallBlock(
                    id = nextItemId("tc"),
                    toolCallId = callId,
                    title = title ?: "Tool call",
                    kind = kind ?: "other",
                    status = status ?: "pending",
                    detail = detail.orEmpty(),
                )
                backingItems.add(item)
                toolCallIndex[callId] = backingItems.lastIndex
            }
            timelineDirty = true
            flushPendingLocked()
        }
    }

    private fun tryPromoteBackingTailLocked(targetKind: TailKind): Boolean {
        val last = backingItems.lastOrNull() ?: return false
        when (targetKind) {
            TailKind.ASSISTANT -> {
                if (last !is TimelineItem.AssistantMessage) return false
                backingItems.removeAt(backingItems.lastIndex)
                tailKind = TailKind.ASSISTANT
                tailId = last.id
                tailAttachments = emptyList()
                tailVersionMeta = last.versionGroupId?.let { gid ->
                    AssistantVersionMeta(gid, last.versionIndex, last.versionCount)
                } ?: pendingAssistantVersionMeta
                tailBuffer.setLength(0)
                tailBuffer.append(last.text)
                return true
            }
            TailKind.USER -> {
                if (last !is TimelineItem.UserMessage) return false
                backingItems.removeAt(backingItems.lastIndex)
                tailKind = TailKind.USER
                tailId = last.id
                tailAttachments = last.attachments
                tailVersionMeta = null
                tailBuffer.setLength(0)
                tailBuffer.append(last.text)
                return true
            }
            TailKind.THOUGHT -> {
                if (last !is TimelineItem.ThoughtBlock) return false
                backingItems.removeAt(backingItems.lastIndex)
                tailKind = TailKind.THOUGHT
                tailId = last.id
                tailAttachments = emptyList()
                tailVersionMeta = null
                tailBuffer.setLength(0)
                tailBuffer.append(last.text)
                return true
            }
        }
    }

    private fun buildTailItemLocked(): TimelineItem? {
        val kind = tailKind ?: return null
        val id = tailId ?: return null
        val text = tailBuffer.toString()
        return when (kind) {
            TailKind.ASSISTANT -> TimelineItem.AssistantMessage(
                id = id,
                text = text,
                versionGroupId = tailVersionMeta?.groupId,
                versionIndex = tailVersionMeta?.versionIndex ?: 1,
                versionCount = tailVersionMeta?.versionCount ?: 1,
            )
            TailKind.USER -> TimelineItem.UserMessage(id, text, tailAttachments)
            TailKind.THOUGHT -> TimelineItem.ThoughtBlock(id, text)
        }
    }

    private fun finalizeTailLocked() {
        val item = buildTailItemLocked() ?: return
        backingItems.add(item)
        tailKind = null
        tailId = null
        tailAttachments = emptyList()
        tailVersionMeta = null
        tailBuffer.setLength(0)
    }

    private fun resetTimelineLocked(items: List<TimelineItem>) {
        flushJob?.cancel()
        flushJob = null
        tailKind = null
        tailId = null
        tailAttachments = emptyList()
        tailVersionMeta = null
        tailBuffer.setLength(0)
        timelineDirty = false
        backingItems.clear()
        backingItems.addAll(items)
        rebuildToolCallIndexLocked()
    }

    private fun rebuildToolCallIndexLocked() {
        toolCallIndex.clear()
        for (i in backingItems.indices) {
            val item = backingItems[i]
            if (item is TimelineItem.ToolCallBlock) {
                toolCallIndex[item.toolCallId] = i
            }
        }
    }

    private fun snapshotLocked(): List<TimelineItem> {
        val tailItem = buildTailItemLocked()
        if (tailItem == null) {
            return if (backingItems.isEmpty()) emptyList() else ArrayList(backingItems)
        }
        val result = ArrayList<TimelineItem>(backingItems.size + 1)
        result.addAll(backingItems)
        result.add(tailItem)
        return result
    }

    private fun scheduleFlushLocked() {
        if (flushIntervalMs <= 0L) {
            flushPendingLocked()
            return
        }
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            delay(flushIntervalMs)
            val self = coroutineContext[Job]
            synchronized(timelineLock) {
                if (flushJob !== self) return@synchronized
                flushJob = null
                if (!timelineDirty) return@synchronized
                val snapshot = snapshotLocked()
                timelineDirty = false
                _state.update { it.copy(items = snapshot) }
            }
        }
    }

    private fun flushPendingLocked() {
        flushJob?.cancel()
        flushJob = null
        if (!timelineDirty) return
        val snapshot = snapshotLocked()
        timelineDirty = false
        _state.update { it.copy(items = snapshot) }
    }

    private fun flushTimeline() {
        synchronized(timelineLock) {
            flushPendingLocked()
        }
    }

    private fun cancelPendingGates() {
        val cancelledOutcome = buildJsonObject {
            put("outcome", buildJsonObject { put("outcome", "cancelled") })
        }
        val cancelledQuestion = buildJsonObject { put("action", "cancel") }
        val permsToCancel: List<QueuedPermission>
        val questionsToCancel: List<QueuedQuestion>
        synchronized(gateLock) {
            permsToCancel = permissionQueue.toList()
            permissionQueue.clear()
            questionsToCancel = questionQueue.toList()
            questionQueue.clear()
            _state.update { it.copy(pendingPermission = null, pendingQuestion = null) }
        }
        permsToCancel.forEach { it.deferred.complete(cancelledOutcome) }
        questionsToCancel.forEach { it.deferred.complete(cancelledQuestion) }
    }

    private fun failAllPending(error: Throwable) {
        pendingRequests.keys.toList().forEach { key ->
            pendingRequests.remove(key)?.completeExceptionally(error)
        }
        cancelPendingGates()
    }

    private fun nextItemId(prefix: String): String = "${prefix}_${itemCounter.incrementAndGet()}"

    companion object {
        const val DEFAULT_FLUSH_INTERVAL_MS = 33L
        internal fun buildPermissionOutcome(
            decision: PermissionDecision,
            options: List<PermissionOption>,
            explicitOptionId: String? = null,
        ): JsonObject {
            if (explicitOptionId != null && (options.isEmpty() || options.any { it.optionId == explicitOptionId })) {
                return buildJsonObject {
                    put(
                        "outcome",
                        buildJsonObject {
                            put("outcome", "selected")
                            put("optionId", explicitOptionId)
                        },
                    )
                }
            }
            val chosenId = when (decision) {
                PermissionDecision.ALLOW_ONCE ->
                    selectOptionId(options, listOf("allow_once")) ?: "allow-once"
                PermissionDecision.ALLOW_ALWAYS ->
                    selectOptionId(options, listOf("allow_always", "allow_once")) ?: "allow-once"
                PermissionDecision.DENY ->
                    selectOptionId(options, listOf("reject_once", "reject_always"))
            }
            return if (chosenId != null) {
                buildJsonObject {
                    put(
                        "outcome",
                        buildJsonObject {
                            put("outcome", "selected")
                            put("optionId", chosenId)
                        },
                    )
                }
            } else {
                buildJsonObject {
                    put("outcome", buildJsonObject { put("outcome", "cancelled") })
                }
            }
        }

        private fun selectOptionId(options: List<PermissionOption>, preferredKinds: List<String>): String? {
            for (kind in preferredKinds) {
                options.firstOrNull { it.kind == kind }?.let { return it.optionId }
            }
            return null
        }

        private fun parseConfigOptions(elem: JsonElement?): List<ConfigOption> {
            val arr = elem as? JsonArray ?: return emptyList()
            return arr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
                val category = obj["category"]?.jsonPrimitive?.contentOrNull ?: id
                val current = obj["currentValue"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val choices = (obj["options"] as? JsonArray)?.mapNotNull { c ->
                    val co = c as? JsonObject ?: return@mapNotNull null
                    val v = co["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    ConfigChoice(v, co["name"]?.jsonPrimitive?.contentOrNull ?: v)
                }.orEmpty()
                ConfigOption(id, name, category, current, choices)
            }
        }

        private fun parsePermissionOptions(elem: JsonElement?): List<PermissionOption> {
            val arr = elem as? JsonArray ?: return emptyList()
            return arr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val optionId = obj["optionId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                PermissionOption(
                    optionId = optionId,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull ?: optionId,
                    kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: "other",
                )
            }
        }

        private fun parseQuestionFields(schema: JsonObject): List<QuestionField> {
            val props = schema["properties"] as? JsonObject ?: return emptyList()
            val requiredSet = (schema["required"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.toSet()
                .orEmpty()

            return props.entries.map { (key, value) ->
                val obj = value as? JsonObject ?: buildJsonObject {}
                val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: key
                val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "string"
                val isArray = type == "array"
                val choices = mutableListOf<Pair<String, String>>()

                val enumArr = obj["enum"] as? JsonArray
                val enumNames = obj["enumNames"] as? JsonArray
                if (enumArr != null) {
                    enumArr.forEachIndexed { idx, v ->
                        val constVal = v.jsonPrimitive.contentOrNull ?: return@forEachIndexed
                        val label = enumNames?.getOrNull(idx)?.jsonPrimitive?.contentOrNull ?: constVal
                        choices.add(constVal to label)
                    }
                }
                (obj["oneOf"] as? JsonArray)?.forEach { entry ->
                    val eo = entry as? JsonObject ?: return@forEach
                    val constVal = eo["const"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    choices.add(constVal to (eo["title"]?.jsonPrimitive?.contentOrNull ?: constVal))
                }
                val itemsAnyOf = (obj["items"] as? JsonObject)?.get("anyOf") as? JsonArray
                itemsAnyOf?.forEach { entry ->
                    val eo = entry as? JsonObject ?: return@forEach
                    val constVal = eo["const"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    choices.add(constVal to (eo["title"]?.jsonPrimitive?.contentOrNull ?: constVal))
                }

                QuestionField(
                    key = key,
                    title = title,
                    isArray = isArray,
                    choices = choices,
                    required = key in requiredSet,
                )
            }
        }

        private fun extractContentText(content: JsonElement?): String? {
            if (content is JsonPrimitive) return content.contentOrNull
            if (content is JsonObject) {
                return content["text"]?.jsonPrimitive?.contentOrNull
            }
            return null
        }

        private fun extractToolDetail(update: JsonObject): String? {
            val diff = update["diff"]?.jsonPrimitive?.contentOrNull
            if (!diff.isNullOrBlank()) return diff.take(32_000)
            val rawInput = update["rawInput"] as? JsonObject
            if (rawInput != null && rawInput.isNotEmpty()) return rawInput.toString().take(800)
            val rawOutput = update["rawOutput"]?.toString()
            if (!rawOutput.isNullOrBlank()) return rawOutput.take(8_000)
            return null
        }

        internal fun parseTokenUsage(update: JsonObject): TokenUsage {
            val nested = (update["tokens"] as? JsonObject) ?: (update["usage"] as? JsonObject)
            val used = firstLong(update, nested, "used", "total", "totalTokens", "total_tokens")
                ?.coerceAtLeast(0L)
            val size = firstLong(update, nested, "size", "contextSize", "context_size")
                ?.coerceAtLeast(0L)
                ?: 0L
            val input = firstLong(update, nested, "input", "inputTokens", "input_tokens", "promptTokens", "prompt_tokens")
                ?.coerceAtLeast(0L)
            val output = firstLong(update, nested, "output", "outputTokens", "output_tokens", "completionTokens", "completion_tokens")
                ?.coerceAtLeast(0L)
            val cached = firstLong(update, nested, "cached", "cachedTokens", "cached_tokens", "cacheReadTokens", "cache_read_tokens")
                ?.coerceAtLeast(0L)
            val effectiveUsed = used ?: if (input != null || output != null || cached != null) {
                (input ?: 0L) + (output ?: 0L) + (cached ?: 0L)
            } else {
                0L
            }
            return TokenUsage(
                used = effectiveUsed,
                size = size,
                input = input,
                output = output,
                cached = cached,
            )
        }

        private fun firstLong(primary: JsonObject, fallback: JsonObject?, vararg keys: String): Long? {
            for (key in keys) {
                primary[key]?.jsonPrimitive?.longOrNull?.let { return it }
            }
            if (fallback != null) {
                for (key in keys) {
                    fallback[key]?.jsonPrimitive?.longOrNull?.let { return it }
                }
            }
            return null
        }
    }

    internal fun consumeUsageDelta(emitIfZero: Boolean): TurnUsageDelta? {
        val currentState = _state.value
        val current = currentState.usage
        val delta = synchronized(usageLock) {
            val prev = lastRecordedUsage
            val usedDelta = (current.used - prev.used).coerceAtLeast(0L)
            val inputDelta = current.input?.let { cur -> (cur - (prev.input ?: 0L)).coerceAtLeast(0L) }
            val outputDelta = current.output?.let { cur -> (cur - (prev.output ?: 0L)).coerceAtLeast(0L) }
            val cachedDelta = current.cached?.let { cur -> (cur - (prev.cached ?: 0L)).coerceAtLeast(0L) }
            val splitSum = (inputDelta ?: 0L) + (outputDelta ?: 0L) + (cachedDelta ?: 0L)
            val totalDelta = if (usedDelta > 0L) usedDelta else splitSum.coerceAtLeast(0L)
            lastRecordedUsage = current

            val hasPositiveDelta = totalDelta > 0L ||
                (inputDelta ?: 0L) > 0L ||
                (outputDelta ?: 0L) > 0L ||
                (cachedDelta ?: 0L) > 0L
            if (!emitIfZero && !hasPositiveDelta) {
                null
            } else {
                val modelId = currentState.configOptions
                    .firstOrNull { it.id == "model" || it.category == "model" }
                    ?.currentValue
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                TurnUsageDelta(
                    sessionId = currentState.sessionId,
                    modelId = modelId,
                    inputTokens = inputDelta,
                    outputTokens = outputDelta,
                    cachedTokens = cachedDelta,
                    totalTokens = totalDelta,
                    contextSize = current.size.coerceAtLeast(0L),
                )
            }
        }
        return delta
    }

    private fun emitUsageDelta(emitIfZero: Boolean) {
        val callback = onTurnUsageRecorded ?: return
        val delta = consumeUsageDelta(emitIfZero = emitIfZero) ?: return
        runCatching { callback(delta) }
    }
}
