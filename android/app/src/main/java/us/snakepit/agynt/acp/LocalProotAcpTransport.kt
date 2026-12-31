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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotCommandBuilder
import us.snakepit.agynt.runtime.ProotLaunchConfig
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit

/**
 * Launches unmodified `agy acp --stdio` inside the on-device Debian proot rootfs
 * and speaks newline-delimited JSON-RPC 2.0 over stdin/stdout.
 */
class LocalProotAcpTransport(
    private val runtimeManager: ProotRuntimeManager,
    private val agentName: String? = AgyCliContract.GUEST_AGENT_NAME,
    private val guestCwd: String = AgyCliContract.GUEST_WORKSPACE,
    private val onBeforeConnect: (() -> Unit)? = null,
    private val mcpConfigFileProvider: (() -> File?)? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : AcpTransport {

    private val scopeLock = Any()

    @Volatile
    private var scope: CoroutineScope? = null
    private val writeMutex = Mutex()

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
    private var process: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null

    @Volatile
    private var closing = false

    @Volatile
    private var isolatedMcpConfigFile: File? = null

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

    override suspend fun connect(): Unit = withContext(Dispatchers.IO) {
        if (_state.value is TransportState.Connected) return@withContext
        stdoutJob?.cancel()
        stderrJob?.cancel()
        stdoutJob = null
        stderrJob = null
        cancelScope()
        closing = false
        _state.value = TransportState.Connecting
        _stderrTail.value = emptyList()

        try {
            runtimeManager.syncResolvConf()
            onBeforeConnect?.invoke()
            isolatedMcpConfigFile?.let { runCatching { it.delete() } }
            val sessionMcpConfig = mcpConfigFileProvider?.invoke()
            isolatedMcpConfigFile = sessionMcpConfig
            val guestCmd = buildList {
                add(AgyCliContract.GUEST_AGY_BIN)
                add("acp")
                add("--stdio")
                if (!agentName.isNullOrBlank()) {
                    add("--agent")
                    add(agentName)
                }
            }
            val bindMounts = if (sessionMcpConfig != null) {
                listOf(sessionMcpConfig to AgyCliContract.GUEST_MCP_CONFIG_FILE)
            } else {
                emptyList()
            }
            val pb = ProotCommandBuilder.createProcessBuilder(
                paths = runtimeManager.paths,
                config = ProotLaunchConfig(
                    guestCommand = guestCmd,
                    guestCwd = guestCwd,
                    disableSeccomp = runtimeManager.disableSeccomp,
                    extraBindMounts = bindMounts,
                ),
            )
            val proc = pb.start()
            process = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))

            val activeScope = ensureScope()
            stderrJob = activeScope.launch { readStderr(proc) }
            stdoutJob = activeScope.launch { readStdout(proc) }

            _state.value = TransportState.Connected
        } catch (t: Throwable) {
            stdoutJob?.cancel()
            stderrJob?.cancel()
            stdoutJob = null
            stderrJob = null
            cancelScope()
            runCatching { stdinWriter?.close() }
            runCatching { process?.destroyForcibly() }
            stdinWriter = null
            process = null
            runCatching { isolatedMcpConfigFile?.delete() }
            isolatedMcpConfigFile = null
            if (t is CancellationException) throw t
            val msg = SecretRedactor.redact(t.message ?: t::class.java.simpleName)
            _state.value = TransportState.Error(msg)
            throw IOException("Failed to start local agy acp process: $msg", t)
        }
    }

    override suspend fun send(frame: JsonObject): Unit = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val writer = stdinWriter ?: throw IOException("ACP transport is not connected.")
            val line = frame.toString()
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }
    }

    override suspend fun disconnect(graceful: Boolean): Unit = withContext(NonCancellable + Dispatchers.IO) {
        closing = true
        _state.value = TransportState.Closing
        val proc = process
        val writer = stdinWriter
        stdinWriter = null
        process = null

        try {
            writer?.close()
        } catch (_: Throwable) {
        }

        if (proc != null) {
            if (graceful) {
                proc.waitFor(2, TimeUnit.SECONDS)
            }
            if (proc.isAlive) {
                proc.destroy()
                proc.waitFor(2, TimeUnit.SECONDS)
            }
            if (proc.isAlive) {
                proc.destroyForcibly()
                proc.waitFor(1, TimeUnit.SECONDS)
            }
        }

        stdoutJob?.cancel()
        stderrJob?.cancel()
        stdoutJob = null
        stderrJob = null
        runCatching { isolatedMcpConfigFile?.delete() }
        isolatedMcpConfigFile = null
        cancelScope()
        _state.value = TransportState.Disconnected
    }

    private suspend fun readStdout(proc: Process) {
        try {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8), 65_536).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val obj = try {
                        json.parseToJsonElement(trimmed).jsonObject
                    } catch (t: Throwable) {
                        appendStderr("Ignored non-JSON stdout line: ${trimmed.take(180)}")
                        continue
                    }
                    _incomingFrames.emit(obj)
                }
            }
            val rc = runCatching { proc.waitFor() }.getOrNull()
            if (!closing) {
                val tailMsg = _stderrTail.value.lastOrNull()?.let { ": $it" }.orEmpty()
                _state.value = TransportState.Error("agy acp exited unexpectedly (code ${rc ?: "?"})$tailMsg")
            }
        } catch (t: Throwable) {
            if (!closing) {
                _state.value = TransportState.Error(
                    SecretRedactor.redact(t.message ?: "ACP stdout read failed"),
                )
            }
        }
    }

    private fun readStderr(proc: Process) {
        runCatching {
            BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8), 8_192).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    appendStderr(line)
                }
            }
        }
    }

    private fun appendStderr(line: String) {
        val clean = SecretRedactor.redact(line.trimEnd())
        if (clean.isEmpty()) return
        _stderrTail.value = (_stderrTail.value + clean).takeLast(50)
    }
}
