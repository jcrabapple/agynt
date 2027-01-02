package us.snakepit.agynt.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class InlineProcessTextPhase {
    AWAITING_CONFIRMATION,
    CONNECTING,
    STREAMING,
    COMPLETED,
    CANCELLED,
    ERROR,
}

data class InlineProcessTextUiState(
    val phase: InlineProcessTextPhase = InlineProcessTextPhase.CONNECTING,
    val responseText: String = "",
    val errorMessage: String? = null,
    val activePresetLabel: String? = null,
    val activeInstruction: String = "",
)

/**
 * Runs a scoped, single-turn local assistant execution inside the translucent
 * ACTION_PROCESS_TEXT overlay using [LocalProotAcpTransport] and [AcpSessionController].
 *
 * Guardrails:
 * - Autonomous Android MCP phone-tool side effects are disabled via an isolated empty
 *   `mcp_config.json` (`{"mcpServers":{}}`) and automatic denial of any ACP permission gate.
 * - Dismissing the overlay calls [close], which cancels any active turn and forcibly
 *   disconnects the transport on a dedicated IO teardown scope so no `proot` child leaks.
 */
class InlineProcessTextRunner(
    private val transportFactory: () -> AcpTransport,
    private val guestCwd: String = AgyCliContract.GUEST_WORKSPACE,
    initialPhase: InlineProcessTextPhase = InlineProcessTextPhase.CONNECTING,
    private val flushIntervalMs: Long = 40L,
) {
    private val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private val turnGeneration = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var activeTransport: AcpTransport? = null

    @Volatile
    private var activeController: AcpSessionController? = null

    @Volatile
    private var stateObserverJob: Job? = null

    @Volatile
    private var activeTurnJob: Job? = null

    @Volatile
    private var closeJob: Job? = null

    private val _uiState = MutableStateFlow(InlineProcessTextUiState(phase = initialPhase))
    val uiState: StateFlow<InlineProcessTextUiState> = _uiState.asStateFlow()

    fun runPrompt(
        presetLabel: String?,
        instruction: String,
        promptText: String,
    ) {
        if (closed.get()) return
        val cleanPrompt = promptText.trim()
        if (cleanPrompt.isEmpty()) return

        val myGen = turnGeneration.incrementAndGet()
        activeTurnJob?.cancel()

        val alreadyConnected = activeController?.state?.value?.transportState is TransportState.Connected
        _uiState.value = InlineProcessTextUiState(
            phase = if (alreadyConnected) InlineProcessTextPhase.STREAMING else InlineProcessTextPhase.CONNECTING,
            responseText = "",
            errorMessage = null,
            activePresetLabel = presetLabel,
            activeInstruction = instruction,
        )

        activeTurnJob = runnerScope.launch {
            try {
                sessionMutex.withLock {
                    if (closed.get() || turnGeneration.get() != myGen) return@withLock

                    val controller = ensureSessionReadyLocked(myGen) ?: return@withLock
                    if (closed.get() || turnGeneration.get() != myGen) return@withLock

                    _uiState.update { current ->
                        if (turnGeneration.get() != myGen) current
                        else current.copy(
                            phase = InlineProcessTextPhase.STREAMING,
                            errorMessage = null,
                        )
                    }

                    controller.sendPrompt(
                        text = cleanPrompt,
                        appendUserMessage = false,
                    )

                    if (closed.get() || turnGeneration.get() != myGen) return@withLock

                    val finalState = controller.state.value
                    val finalReply = finalState.items
                        .filterIsInstance<TimelineItem.AssistantMessage>()
                        .joinToString("\n\n") { it.text }
                        .trim()

                    val wasCancelled = finalState.items.any {
                        it is TimelineItem.SystemNotice &&
                            !it.isError &&
                            it.message.contains("cancelled", ignoreCase = true)
                    }

                    when {
                        wasCancelled -> {
                            _uiState.update { current ->
                                if (turnGeneration.get() != myGen) current
                                else current.copy(
                                    phase = InlineProcessTextPhase.CANCELLED,
                                    responseText = finalReply.ifEmpty { current.responseText },
                                )
                            }
                        }
                        finalState.status == "error" -> {
                            val err = SecretRedactor.redact(
                                finalState.errorMessage ?: "Unable to generate a response.",
                            )
                            _uiState.update { current ->
                                if (turnGeneration.get() != myGen) current
                                else current.copy(
                                    phase = InlineProcessTextPhase.ERROR,
                                    responseText = finalReply.ifEmpty { current.responseText },
                                    errorMessage = err,
                                )
                            }
                        }
                        else -> {
                            _uiState.update { current ->
                                if (turnGeneration.get() != myGen) current
                                else current.copy(
                                    phase = InlineProcessTextPhase.COMPLETED,
                                    responseText = finalReply.ifEmpty { current.responseText },
                                    errorMessage = null,
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                if (!closed.get() && turnGeneration.get() == myGen) {
                    _uiState.update { current ->
                        if (turnGeneration.get() != myGen) current
                        else current.copy(phase = InlineProcessTextPhase.CANCELLED)
                    }
                }
            } catch (t: Throwable) {
                if (!closed.get() && turnGeneration.get() == myGen) {
                    val safeMsg = SecretRedactor.redact(t.message ?: "Unable to generate a response.")
                    _uiState.update { current ->
                        if (turnGeneration.get() != myGen) current
                        else current.copy(
                            phase = InlineProcessTextPhase.ERROR,
                            errorMessage = safeMsg,
                        )
                    }
                }
            }
        }
    }

    private suspend fun ensureSessionReadyLocked(expectedGen: Int): AcpSessionController? {
        val existing = activeController
        if (existing != null && existing.state.value.transportState is TransportState.Connected) {
            runCatching { existing.cancelTurn() }
            if (closed.get() || turnGeneration.get() != expectedGen) return null
            existing.newSession(cwd = guestCwd, timeoutMs = CONNECT_TIMEOUT_MS)
            return existing
        }

        // Clean up any stale transport before spinning up a fresh local process.
        stateObserverJob?.cancel()
        stateObserverJob = null
        activeTransport?.let { prev ->
            runCatching { prev.disconnect(graceful = false) }
        }
        activeTransport = null
        activeController = null

        if (closed.get() || turnGeneration.get() != expectedGen) return null

        val transport = transportFactory()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant(guestCwd),
            scope = sessionScope,
            flushIntervalMs = flushIntervalMs,
        )
        activeTransport = transport
        activeController = controller

        stateObserverJob = sessionScope.launch {
            controller.state.collect { state ->
                // Guardrail: never allow autonomous tool side effects during inline overlay turns.
                state.pendingPermission?.let { perm ->
                    controller.resolvePermission(perm.requestId, PermissionDecision.DENY)
                }
                state.pendingQuestion?.let { q ->
                    controller.resolveQuestion(q.requestId, action = "cancel")
                }

                val streamed = state.items
                    .filterIsInstance<TimelineItem.AssistantMessage>()
                    .joinToString("\n\n") { it.text }
                    .trim()
                if (streamed.isNotEmpty()) {
                    _uiState.update { current ->
                        if (current.phase == InlineProcessTextPhase.CONNECTING ||
                            current.phase == InlineProcessTextPhase.STREAMING
                        ) {
                            current.copy(
                                phase = InlineProcessTextPhase.STREAMING,
                                responseText = streamed,
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }

        controller.initialize(timeoutMs = CONNECT_TIMEOUT_MS)
        if (closed.get() || turnGeneration.get() != expectedGen) return null
        controller.newSession(cwd = guestCwd, timeoutMs = CONNECT_TIMEOUT_MS)
        return controller
    }

    fun cancelActiveTurn() {
        if (closed.get()) return
        turnGeneration.incrementAndGet()
        activeTurnJob?.cancel()
        activeTurnJob = null
        _uiState.update { current ->
            if (current.phase == InlineProcessTextPhase.CONNECTING ||
                current.phase == InlineProcessTextPhase.STREAMING
            ) {
                current.copy(phase = InlineProcessTextPhase.CANCELLED)
            } else {
                current
            }
        }
        val controller = activeController
        if (controller != null) {
            runnerScope.launch {
                runCatching { controller.cancelTurn() }
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        turnGeneration.incrementAndGet()
        activeTurnJob?.cancel()
        activeTurnJob = null
        stateObserverJob?.cancel()
        stateObserverJob = null

        val controller = activeController
        val transport = activeTransport
        activeController = null
        activeTransport = null

        closeJob = teardownScope.launch {
            withContext(NonCancellable + Dispatchers.IO) {
                if (controller != null) {
                    runCatching { controller.cancelTurn() }
                }
                if (transport != null) {
                    runCatching { transport.disconnect(graceful = false) }
                }
                runnerScope.cancel()
                sessionScope.cancel()
                teardownScope.cancel()
            }
        }
    }

    internal suspend fun closeAndAwait() {
        close()
        closeJob?.join()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /**
         * Creates a temporary owner-only (`0600`) MCP configuration with an empty
         * `mcpServers` map so inline overlay turns cannot invoke Android MCP phone tools
         * or external MCP servers.
         */
        fun createIsolatedNoMcpConfigFile(tmpDir: File): File {
            tmpDir.mkdirs()
            val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
            val file = File(tmpDir, "overlay_nomcp_$suffix.json")
            file.writeText("{\"mcpServers\":{}}\n", Charsets.UTF_8)
            McpConfigRegistrar.hardenOwnerOnlyPermissions(file, isDir = false)
            return file
        }

        fun createLocalRunner(
            runtimeManager: ProotRuntimeManager,
            initialPhase: InlineProcessTextPhase = InlineProcessTextPhase.CONNECTING,
        ): InlineProcessTextRunner = InlineProcessTextRunner(
            transportFactory = {
                LocalProotAcpTransport(
                    runtimeManager = runtimeManager,
                    agentName = AgyCliContract.GUEST_AGENT_NAME,
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    mcpConfigFileProvider = {
                        createIsolatedNoMcpConfigFile(runtimeManager.paths.tmpDir)
                    },
                )
            },
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            initialPhase = initialPhase,
        )
    }
}
