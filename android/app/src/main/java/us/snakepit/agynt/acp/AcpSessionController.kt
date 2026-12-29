package us.snakepit.agynt.acp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    private val clientVersion: String = "0.1.0",
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val nextRequestId = AtomicInteger(1)
    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JsonElement?>>()
    private val pendingPermissionDeferreds = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val pendingPermissionOptions = ConcurrentHashMap<String, List<PermissionOption>>()
    private val pendingQuestionDeferreds = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()

    private val _state = MutableStateFlow(SessionUiState(target = target))
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private var frameJob: Job? = null
    private var transportStateJob: Job? = null
    private var stderrJob: Job? = null
    private var itemCounter = 0

    private fun startCollectors() {
        if (frameJob != null) return
        frameJob = scope.launch {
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
                                put("readTextFile", true)
                                put("writeTextFile", true)
                            },
                        )
                        put("terminal", true)
                        put(
                            "elicitation",
                            buildJsonObject {
                                put("form", buildJsonObject {})
                                put("url", buildJsonObject {})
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
        _state.update {
            it.copy(
                sessionId = sessionId,
                configOptions = configOptions.ifEmpty { it.configOptions },
                items = emptyList(),
                title = "New Chat",
                status = "idle",
                errorMessage = null,
                pendingPermission = null,
                pendingQuestion = null,
            )
        }
        return sessionId
    }

    fun restoreCachedView(
        acpSessionId: String?,
        title: String,
        items: List<TimelineItem>,
    ) {
        _state.update {
            it.copy(
                sessionId = acpSessionId,
                title = title.ifBlank { "New Chat" },
                items = items,
                status = "idle",
                errorMessage = null,
                pendingPermission = null,
                pendingQuestion = null,
            )
        }
    }

    suspend fun attachOrResume(acpSessionId: String?, cwd: String, timeoutMs: Long = 30_000L): String {
        if (_state.value.transportState !is TransportState.Connected) {
            initialize(timeoutMs)
        }
        val cachedItems = _state.value.items
        val cachedTitle = _state.value.title
        if (!acpSessionId.isNullOrBlank()) {
            try {
                loadSession(acpSessionId, cwd, timeoutMs)
                if (_state.value.items.isEmpty() && cachedItems.isNotEmpty()) {
                    _state.update { it.copy(items = cachedItems, title = cachedTitle) }
                }
                return acpSessionId
            } catch (rpc: AcpRpcException) {
                if (rpc.code != -32002) throw rpc
                // Underlying CLI no longer has that session on disk; start a fresh
                // ACP session while preserving the cached transcript in the UI.
                val freshId = newSession(cwd, timeoutMs)
                if (cachedItems.isNotEmpty()) {
                    _state.update { it.copy(items = cachedItems, title = cachedTitle) }
                }
                return freshId
            }
        }
        val freshId = newSession(cwd, timeoutMs)
        if (cachedItems.isNotEmpty()) {
            _state.update { it.copy(items = cachedItems, title = cachedTitle) }
        }
        return freshId
    }

    suspend fun disconnectPreservingView() {
        val sid = _state.value.sessionId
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
        _state.update {
            it.copy(
                status = "idle",
                pendingPermission = null,
                pendingQuestion = null,
            )
        }
    }

    suspend fun loadSession(sessionId: String, cwd: String, timeoutMs: Long = 30_000L) {
        _state.update {
            it.copy(
                sessionId = sessionId,
                items = emptyList(),
                status = "connecting",
                errorMessage = null,
            )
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
        _state.update {
            it.copy(
                configOptions = configOptions.ifEmpty { it.configOptions },
                status = "idle",
            )
        }
    }

    fun replaceTimelineItems(items: List<TimelineItem>) {
        _state.update { it.copy(items = items) }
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
        _state.update {
            it.copy(
                items = retainedItems,
                title = title.ifBlank { "New Chat" },
            )
        }
        return freshId
    }

    suspend fun sendPrompt(
        text: String,
        wirePromptText: String = text,
        attachments: List<ComposerAttachment> = emptyList(),
        imageEncoder: (ComposerAttachment) -> Pair<String, String>? = { att ->
            AttachmentStagingManager.encodeImageToBase64(att.localPath)
        },
        onDispatched: (() -> Unit)? = null,
    ) {
        val sid = _state.value.sessionId ?: throw IllegalStateException("No active ACP session.")
        val trimmed = text.trim()
        val wireTrimmed = wirePromptText.trim().ifEmpty { trimmed }
        if (trimmed.isEmpty() && attachments.isEmpty()) return

        val userItemId = nextItemId("u")
        appendItem(TimelineItem.UserMessage(userItemId, trimmed, attachments))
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
            _state.update {
                it.copy(
                    status = "idle",
                    pendingPermission = null,
                    pendingQuestion = null,
                )
            }
        } catch (t: Throwable) {
            cancelPendingGates()
            if (t is CancellationException) throw t
            if (!dispatched) {
                _state.update { current ->
                    current.copy(
                        items = current.items.filterNot { it.id == userItemId },
                        status = "error",
                        errorMessage = t.message ?: "Prompt failed.",
                    )
                }
                throw t
            }
            val mapped = ChatErrorMapper.mapMidTurnError(t, target)
            _state.update {
                it.copy(
                    status = "error",
                    errorMessage = mapped.summary,
                )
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

    fun updateHandoffCardStatus(targetConversationId: String, status: String) {
        _state.update { current ->
            var changed = false
            val updated = current.items.map { item ->
                if (item is TimelineItem.HandoffCard && item.targetConversationId == targetConversationId) {
                    changed = true
                    item.copy(status = status)
                } else {
                    item
                }
            }
            if (changed) current.copy(items = updated) else current
        }
    }

    suspend fun cancelTurn() {
        val sid = _state.value.sessionId ?: return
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
        val deferred = pendingPermissionDeferreds.remove(requestId) ?: return false
        val options = pendingPermissionOptions.remove(requestId).orEmpty()
        val payload = buildPermissionOutcome(decision, options, explicitOptionId)
        _state.update {
            if (it.pendingPermission?.requestId == requestId) {
                it.copy(
                    pendingPermission = null,
                    status = if (it.pendingQuestion != null) "awaiting_approval" else "streaming",
                )
            } else {
                it
            }
        }
        return deferred.complete(payload)
    }

    fun resolveQuestion(
        requestId: String,
        action: String,
        content: Map<String, JsonElement> = emptyMap(),
    ): Boolean {
        val deferred = pendingQuestionDeferreds.remove(requestId) ?: return false
        val payload = buildJsonObject {
            put("action", action)
            if (action == "accept") {
                put("content", JsonObject(content))
            }
        }
        _state.update {
            if (it.pendingQuestion?.requestId == requestId) {
                it.copy(
                    pendingQuestion = null,
                    status = if (it.pendingPermission != null) "awaiting_approval" else "streaming",
                )
            } else {
                it
            }
        }
        return deferred.complete(payload)
    }

    suspend fun closeSession() {
        val sid = _state.value.sessionId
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
        _state.update {
            it.copy(
                sessionId = null,
                status = "idle",
                pendingPermission = null,
                pendingQuestion = null,
            )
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
                "elicitation/create" -> awaitQuestion(params)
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
        val deferred = CompletableDeferred<JsonObject>()
        pendingPermissionDeferreds[requestId] = deferred
        pendingPermissionOptions[requestId] = options

        _state.update {
            it.copy(
                status = "awaiting_approval",
                pendingPermission = PendingPermission(
                    requestId = requestId,
                    toolCallId = toolCallId,
                    title = title,
                    kind = kind,
                    summary = summary,
                    rawInputJson = rawInput?.toString(),
                    options = options,
                ),
            )
        }
        return deferred.await()
    }

    private suspend fun awaitQuestion(params: JsonObject): JsonObject {
        val requestId = "q_${UUID.randomUUID().toString().take(8)}"
        val message = params["message"]?.jsonPrimitive?.contentOrNull ?: "Question from Agynt"
        val schema = params["requestedSchema"] as? JsonObject ?: buildJsonObject {}
        val fields = parseQuestionFields(schema)
        val deferred = CompletableDeferred<JsonObject>()
        pendingQuestionDeferreds[requestId] = deferred

        _state.update {
            it.copy(
                status = "awaiting_approval",
                pendingQuestion = PendingQuestion(
                    requestId = requestId,
                    message = message,
                    fields = fields,
                    requestedSchema = schema,
                ),
            )
        }
        return deferred.await()
    }

    private fun applySessionUpdate(update: JsonObject) {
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
                val used = update["used"]?.jsonPrimitive?.longOrNull ?: 0L
                val size = update["size"]?.jsonPrimitive?.longOrNull ?: 0L
                _state.update { it.copy(usage = TokenUsage(used = used, size = size)) }
            }
            "session_info_update" -> {
                val title = update["title"]?.jsonPrimitive?.contentOrNull
                if (!title.isNullOrBlank()) {
                    _state.update { it.copy(title = title) }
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
        _state.update { it.copy(items = it.items + item) }
    }

    private fun appendOrMergeText(isAssistant: Boolean, chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { current ->
            val last = current.items.lastOrNull()
            val updated = if (isAssistant && last is TimelineItem.AssistantMessage) {
                current.items.dropLast(1) + last.copy(text = last.text + chunk)
            } else if (!isAssistant && last is TimelineItem.UserMessage) {
                current.items.dropLast(1) + last.copy(text = last.text + chunk)
            } else {
                val item = if (isAssistant) {
                    TimelineItem.AssistantMessage(nextItemId("a"), chunk)
                } else {
                    TimelineItem.UserMessage(nextItemId("u"), chunk)
                }
                current.items + item
            }
            current.copy(items = updated)
        }
    }

    private fun appendOrMergeThought(chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { current ->
            val last = current.items.lastOrNull()
            val updated = if (last is TimelineItem.ThoughtBlock) {
                current.items.dropLast(1) + last.copy(text = last.text + chunk)
            } else {
                current.items + TimelineItem.ThoughtBlock(nextItemId("th"), chunk)
            }
            current.copy(items = updated)
        }
    }

    private fun upsertToolCall(
        callId: String,
        title: String?,
        kind: String?,
        status: String?,
        detail: String?,
    ) {
        _state.update { current ->
            val idx = current.items.indexOfLast { it is TimelineItem.ToolCallBlock && it.toolCallId == callId }
            val updated = if (idx >= 0) {
                val existing = current.items[idx] as TimelineItem.ToolCallBlock
                current.items.toMutableList().apply {
                    set(
                        idx,
                        existing.copy(
                            title = title?.takeIf { it.isNotBlank() } ?: existing.title,
                            kind = kind?.takeIf { it.isNotBlank() } ?: existing.kind,
                            status = status?.takeIf { it.isNotBlank() } ?: existing.status,
                            detail = detail?.takeIf { it.isNotBlank() } ?: existing.detail,
                        ),
                    )
                }
            } else {
                current.items + TimelineItem.ToolCallBlock(
                    id = nextItemId("tc"),
                    toolCallId = callId,
                    title = title ?: "Tool call",
                    kind = kind ?: "other",
                    status = status ?: "pending",
                    detail = detail.orEmpty(),
                )
            }
            current.copy(items = updated)
        }
    }

    private fun cancelPendingGates() {
        val cancelledOutcome = buildJsonObject {
            put("outcome", buildJsonObject { put("outcome", "cancelled") })
        }
        pendingPermissionDeferreds.keys.toList().forEach { key ->
            pendingPermissionOptions.remove(key)
            pendingPermissionDeferreds.remove(key)?.complete(cancelledOutcome)
        }
        val cancelledQuestion = buildJsonObject { put("action", "cancel") }
        pendingQuestionDeferreds.keys.toList().forEach { key ->
            pendingQuestionDeferreds.remove(key)?.complete(cancelledQuestion)
        }
        _state.update { it.copy(pendingPermission = null, pendingQuestion = null) }
    }

    private fun failAllPending(error: Throwable) {
        pendingRequests.keys.toList().forEach { key ->
            pendingRequests.remove(key)?.completeExceptionally(error)
        }
        cancelPendingGates()
    }

    private fun nextItemId(prefix: String): String = "${prefix}_${++itemCounter}"

    companion object {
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
    }
}
