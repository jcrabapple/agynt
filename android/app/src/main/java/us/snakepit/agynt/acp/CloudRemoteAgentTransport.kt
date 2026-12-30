package us.snakepit.agynt.acp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotCommandBuilder
import us.snakepit.agynt.runtime.ProotLaunchConfig
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID

data class CloudStreamEvent(
    val conversationId: String? = null,
    val textDelta: String? = null,
    val finalResponse: String? = null,
    val toolTitle: String? = null,
    val toolStatus: String? = null,
    val toolDetail: String? = null,
)

/**
 * Pure JVM command builder for `agy --remote-agent --output-format stream-json -p=<prompt>`.
 */
object CloudCommandBuilder {
    fun buildCommand(
        promptText: String,
        projectName: String?,
        conversationId: String?,
        agyBin: String = AgyCliContract.GUEST_AGY_BIN,
    ): List<String> = buildList {
        add(agyBin)
        add("--remote-agent")
        if (!projectName.isNullOrBlank()) {
            add("--project")
            add(projectName.trim())
        }
        if (!conversationId.isNullOrBlank()) {
            add("--conversation")
            add(conversationId)
        }
        add("--output-format")
        add("stream-json")
        add("-p=$promptText")
    }
}

/**
 * Pure JVM parser for `agy --remote-agent --output-format stream-json -p=<prompt>` NDJSON lines,
 * supporting both `agy 1.6.5` nested envelopes and flat event objects.
 */
object CloudStreamJsonParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseLine(line: String): CloudStreamEvent? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null

        val event = obj["event"]?.jsonPrimitive?.contentOrNull
        if (event != null) {
            return when (event) {
                "init" -> {
                    val cid = obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                        ?: (obj["init"] as? JsonObject)?.get("conversation_id")?.jsonPrimitive?.contentOrNull
                    if (cid != null) CloudStreamEvent(conversationId = cid) else null
                }
                "step_update" -> {
                    val step = obj["step_update"] as? JsonObject ?: return null
                    val cid = step["conversation_id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                    val stepType = step["step_type"]?.jsonPrimitive?.contentOrNull
                    val delta = if (stepType == "agent_response") {
                        step["text_delta"]?.jsonPrimitive?.contentOrNull
                    } else {
                        null
                    }
                    val toolTitle = if (stepType == "tool") {
                        step["tool_name"]?.jsonPrimitive?.contentOrNull
                            ?: (step["tool_info"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                    } else {
                        null
                    }
                    val toolStatus = if (stepType == "tool") {
                        when (val rawState = step["state"]?.jsonPrimitive?.contentOrNull?.uppercase()) {
                            "ACTIVE" -> "running"
                            "DONE" -> "completed"
                            null -> null
                            else -> rawState.lowercase()
                        }
                    } else {
                        null
                    }
                    val toolDetail = if (stepType == "tool") {
                        step["diff"]?.jsonPrimitive?.contentOrNull
                            ?: step["output"]?.jsonPrimitive?.contentOrNull
                            ?: step["detail"]?.jsonPrimitive?.contentOrNull
                            ?: (step["tool_info"] as? JsonObject)?.let { info ->
                                info["diff"]?.jsonPrimitive?.contentOrNull
                                    ?: info["output"]?.jsonPrimitive?.contentOrNull
                                    ?: info["result"]?.jsonPrimitive?.contentOrNull
                            }
                    } else {
                        null
                    }
                    if (cid == null && delta == null && toolTitle == null) null
                    else CloudStreamEvent(
                        conversationId = cid,
                        textDelta = delta,
                        toolTitle = toolTitle,
                        toolStatus = toolStatus,
                        toolDetail = toolDetail,
                    )
                }
                "result" -> {
                    val resultObj = obj["result"] as? JsonObject ?: return null
                    val cid = resultObj["conversation_id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                    val finalResp = resultObj["response"]?.jsonPrimitive?.contentOrNull
                    if (cid == null && finalResp == null) null
                    else CloudStreamEvent(conversationId = cid, finalResponse = finalResp)
                }
                else -> null
            }
        }

        val cid = obj["conversation_id"]?.jsonPrimitive?.contentOrNull
            ?: obj["session_id"]?.jsonPrimitive?.contentOrNull
        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull
            ?: obj["text"]?.jsonPrimitive?.contentOrNull
            ?: (obj["content"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        val finalResp = obj["response"]?.jsonPrimitive?.contentOrNull
            ?: obj["result"]?.jsonPrimitive?.contentOrNull
        val toolTitle = obj["tool"]?.jsonPrimitive?.contentOrNull
            ?: obj["tool_name"]?.jsonPrimitive?.contentOrNull
            ?: (obj["tool_call"] as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull
        val toolStatus = obj["tool_status"]?.jsonPrimitive?.contentOrNull
            ?: (obj["tool_call"] as? JsonObject)?.get("status")?.jsonPrimitive?.contentOrNull
        val toolDetail = obj["diff"]?.jsonPrimitive?.contentOrNull
            ?: obj["tool_output"]?.jsonPrimitive?.contentOrNull
            ?: (obj["tool_call"] as? JsonObject)?.let { tc ->
                tc["diff"]?.jsonPrimitive?.contentOrNull
                    ?: tc["output"]?.jsonPrimitive?.contentOrNull
                    ?: tc["detail"]?.jsonPrimitive?.contentOrNull
            }
        if (cid == null && delta == null && finalResp == null && toolTitle == null) return null
        return CloudStreamEvent(
            conversationId = cid,
            textDelta = delta,
            finalResponse = finalResp,
            toolTitle = toolTitle,
            toolStatus = toolStatus,
            toolDetail = toolDetail,
        )
    }
}

/**
 * Adapts `agy --remote-agent --output-format stream-json -p=<prompt>` running inside local
 * `proot` into the unified [AcpTransport] interface so Cloud Agents reuse the
 * exact same chat timeline, controller, and persistence stack.
 */
class CloudRemoteAgentTransport(
    private val runtimeManager: ProotRuntimeManager,
    private val projectName: String?,
    private val agyVersion: String,
    private val onBeforeRun: () -> Unit = {},
) : AcpTransport {
    private val scopeLock = Any()

    @Volatile
    private var scope: CoroutineScope? = null

    private fun ensureScope(): CoroutineScope = synchronized(scopeLock) {
        val current = scope
        if (current != null && current.isActive) return current
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
    }

    private fun cancelScope() {
        val toCancel = synchronized(scopeLock) {
            scope.also { scope = null }
        }
        toCancel?.cancel()
    }

    internal fun hasActiveScopeForTesting(): Boolean = scope?.isActive == true

    private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incomingFrames = MutableSharedFlow<JsonObject>(
        replay = 0,
        extraBufferCapacity = 256,
    )
    override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames.asSharedFlow()

    private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
    override val stderrTail: StateFlow<List<String>> = _stderrTail.asStateFlow()

    @Volatile
    private var remoteConversationId: String? = null

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var promptJob: Job? = null

    @Volatile
    private var cancelled = false

    override suspend fun connect() {
        _state.value = TransportState.Connected
    }

    override suspend fun send(frame: JsonObject) {
        val id = frame["id"]
        val method = frame["method"]?.jsonPrimitive?.contentOrNull ?: return
        val params = frame["params"] as? JsonObject ?: buildJsonObject {}

        when (method) {
            "initialize" -> {
                if (id != null) {
                    _incomingFrames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put(
                                "result",
                                buildJsonObject {
                                    put("protocolVersion", 1)
                                    put(
                                        "agentInfo",
                                        buildJsonObject {
                                            put("name", "Antigravity Cloud Agent")
                                            put("version", agyVersion)
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
            }
            "session/new" -> {
                remoteConversationId = null
                if (id != null) {
                    _incomingFrames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put(
                                "result",
                                buildJsonObject {
                                    put("sessionId", "cloud_${UUID.randomUUID().toString().take(8)}")
                                    put("configOptions", buildJsonArray {})
                                },
                            )
                        },
                    )
                }
            }
            "session/load" -> {
                val sid = params["sessionId"]?.jsonPrimitive?.contentOrNull
                remoteConversationId = sid?.takeUnless { it.startsWith("cloud_") }
                if (id != null) {
                    _incomingFrames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", buildJsonObject { put("configOptions", buildJsonArray {}) })
                        },
                    )
                }
            }
            "session/prompt" -> {
                val sid = params["sessionId"]?.jsonPrimitive?.contentOrNull ?: "cloud_session"
                val promptArr = params["prompt"] as? JsonArray
                val promptText = promptArr
                    ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                    ?.joinToString("\n")
                    .orEmpty()
                if (id != null) {
                    cancelled = false
                    promptJob?.cancel()
                    promptJob = ensureScope().launch { runCloudPrompt(id, sid, promptText) }
                }
            }
            "session/cancel" -> {
                cancelled = true
                runCatching { activeProcess?.destroyForcibly() }
            }
            "session/close" -> {
                cancelled = true
                runCatching { activeProcess?.destroyForcibly() }
                if (id != null) {
                    _incomingFrames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", buildJsonObject {})
                        },
                    )
                }
            }
        }
    }

    private suspend fun runCloudPrompt(
        rpcId: kotlinx.serialization.json.JsonElement,
        sessionId: String,
        promptText: String,
    ) = withContext(Dispatchers.IO) {
        onBeforeRun()
        runtimeManager.syncResolvConf()
        val args = CloudCommandBuilder.buildCommand(
            promptText = promptText,
            projectName = projectName,
            conversationId = remoteConversationId,
        )
        val pb = ProotCommandBuilder.createProcessBuilder(
            paths = runtimeManager.paths,
            config = ProotLaunchConfig(
                guestCommand = args,
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                disableSeccomp = runtimeManager.disableSeccomp,
            ),
        )
        var streamedAnyDelta = false
        var finalFallback: String? = null
        val stderrLines = mutableListOf<String>()
        var toolSeq = 0

        try {
            val proc = pb.start()
            activeProcess = proc

            val stderrThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).useLines { seq ->
                        seq.forEach { line ->
                            val clean = SecretRedactor.redact(line.trimEnd())
                            if (clean.isNotEmpty()) {
                                synchronized(stderrLines) {
                                    stderrLines.add(clean)
                                    if (stderrLines.size > 50) stderrLines.removeAt(0)
                                }
                                _stderrTail.value = (_stderrTail.value + clean).takeLast(50)
                            }
                        }
                    }
                }
            }
            stderrThread.start()

            BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8), 32_768).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val ev = CloudStreamJsonParser.parseLine(line) ?: continue
                    ev.conversationId?.takeIf { it.isNotBlank() }?.let { remoteConversationId = it }
                    if (ev.toolTitle != null) {
                        val callId = "cloud_tc_${++toolSeq}"
                        _incomingFrames.emit(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("method", "session/update")
                                put(
                                    "params",
                                    buildJsonObject {
                                        put("sessionId", sessionId)
                                        put(
                                            "update",
                                            buildJsonObject {
                                                put("sessionUpdate", "tool_call")
                                                put("toolCallId", callId)
                                                put("title", ev.toolTitle)
                                                put("kind", "other")
                                                put("status", ev.toolStatus ?: "completed")
                                                if (!ev.toolDetail.isNullOrBlank()) {
                                                    put("diff", ev.toolDetail)
                                                }
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    }
                    if (!ev.textDelta.isNullOrEmpty()) {
                        streamedAnyDelta = true
                        emitAssistantChunk(sessionId, ev.textDelta)
                    }
                    if (!ev.finalResponse.isNullOrBlank()) {
                        finalFallback = ev.finalResponse
                    }
                }
            }

            val exitCode = proc.waitFor()
            stderrThread.join(1_500L)
            activeProcess = null

            if (!streamedAnyDelta && !finalFallback.isNullOrBlank()) {
                emitAssistantChunk(sessionId, finalFallback)
            }

            if (cancelled) {
                emitPromptResult(rpcId, "cancelled")
            } else if (exitCode != 0 && !streamedAnyDelta && finalFallback.isNullOrBlank()) {
                val errDetail = synchronized(stderrLines) { stderrLines.lastOrNull() }
                    ?: "Cloud agent exited with code $exitCode"
                _incomingFrames.emit(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", rpcId)
                        put(
                            "error",
                            buildJsonObject {
                                put("code", -32000)
                                put("message", errDetail)
                            },
                        )
                    },
                )
            } else {
                emitPromptResult(rpcId, "end_turn")
            }
        } catch (c: CancellationException) {
            activeProcess?.let { runCatching { it.destroyForcibly() } }
            activeProcess = null
            throw c
        } catch (t: Throwable) {
            activeProcess = null
            if (cancelled) {
                emitPromptResult(rpcId, "cancelled")
            } else {
                _incomingFrames.emit(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", rpcId)
                        put(
                            "error",
                            buildJsonObject {
                                put("code", -32000)
                                put("message", SecretRedactor.redact(t.message ?: t::class.java.simpleName))
                            },
                        )
                    },
                )
            }
        }
    }

    private suspend fun emitAssistantChunk(sessionId: String, text: String) {
        _incomingFrames.emit(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "session/update")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put(
                            "update",
                            buildJsonObject {
                                put("sessionUpdate", "agent_message_chunk")
                                put(
                                    "content",
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", text)
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
    }

    private suspend fun emitPromptResult(
        rpcId: kotlinx.serialization.json.JsonElement,
        stopReason: String,
    ) {
        _incomingFrames.emit(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", rpcId)
                put("result", buildJsonObject { put("stopReason", stopReason) })
            },
        )
    }

    override suspend fun disconnect(graceful: Boolean) = withContext(NonCancellable + Dispatchers.IO) {
        cancelled = true
        val proc = activeProcess
        activeProcess = null
        runCatching { proc?.destroyForcibly() }
        promptJob?.cancel()
        promptJob = null
        cancelScope()
        _state.value = TransportState.Disconnected
    }
}
