package us.snakepit.agynt.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Zero-gateway SSH transport speaking newline-delimited ACP JSON-RPC 2.0 directly
 * to `agy acp --stdio` on a remote Linux/macOS host via a JSch exec channel.
 */
class SshExecAcpTransport(
    private val sshClient: SshClientManager,
    private val host: RemoteHostRecord,
    private val auth: SshAuthConfig,
    private val workspacePath: String,
    private val acceptUnknownFingerprint: String? = null,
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
    private var session: Session? = null

    @Volatile
    private var channel: ChannelExec? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null

    @Volatile
    private var closing = false

    @Volatile
    var resolvedWorkspacePath: String = workspacePath
        private set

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
        runCatching { stdinWriter?.close() }
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        stdinWriter = null
        channel = null
        session = null
        closing = false
        _state.value = TransportState.Connecting
        _stderrTail.value = emptyList()

        try {
            val (sshSession, _) = sshClient.openSession(host, auth, acceptUnknownFingerprint)
            session = sshSession
            val trimmedWorkspace = workspacePath.trim()
            if (trimmedWorkspace == "~" || trimmedWorkspace.startsWith("~/")) {
                val pwdRes = runCatching {
                    sshClient.execOnSession(
                        sshSession,
                        "cd ${SshShellEscaper.quoteRemotePath(trimmedWorkspace)} && pwd",
                        timeoutMs = 8_000L,
                    )
                }.getOrNull()
                val absPath = pwdRes
                    ?.takeIf { it.exitCode == 0 }
                    ?.stdout
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.firstOrNull { it.startsWith("/") }
                resolvedWorkspacePath = absPath ?: workspacePath
            } else {
                resolvedWorkspacePath = workspacePath
            }
            val execChannel = sshSession.openChannel("exec") as ChannelExec
            channel = execChannel

            val agyQuoted = if (host.agyBinPath.startsWith("~/")) {
                SshShellEscaper.quoteRemotePath(host.agyBinPath)
            } else {
                SshShellEscaper.quote(host.agyBinPath.ifBlank { "agy" })
            }
            val cwdQuoted = SshShellEscaper.quoteRemotePath(resolvedWorkspacePath)
            execChannel.setCommand(
                "${SshClientManager.REMOTE_PATH_EXPORT}cd $cwdQuoted && $agyQuoted acp --stdio",
            )

            val stdoutStream = execChannel.inputStream
            val stderrStream = execChannel.errStream
            val stdinStream = execChannel.outputStream

            execChannel.connect(15_000)
            stdinWriter = BufferedWriter(OutputStreamWriter(stdinStream, Charsets.UTF_8))

            val activeScope = ensureScope()
            stderrJob = activeScope.launch { readStderr(stderrStream) }
            stdoutJob = activeScope.launch { readStdout(stdoutStream) }

            _state.value = TransportState.Connected
        } catch (t: Throwable) {
            stdoutJob?.cancel()
            stderrJob?.cancel()
            stdoutJob = null
            stderrJob = null
            cancelScope()
            runCatching { stdinWriter?.close() }
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
            channel = null
            session = null
            stdinWriter = null
            if (t is CancellationException) throw t
            val msg = SecretRedactor.redact(t.message ?: t::class.java.simpleName)
            _state.value = TransportState.Error(msg)
            throw IOException("SSH ACP connect failed: $msg", t)
        }
    }

    override suspend fun send(frame: JsonObject): Unit = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val writer = stdinWriter ?: throw IOException("SSH ACP transport is not connected.")
            writer.write(frame.toString())
            writer.write("\n")
            writer.flush()
        }
    }

    override suspend fun disconnect(graceful: Boolean): Unit = withContext(NonCancellable + Dispatchers.IO) {
        closing = true
        _state.value = TransportState.Closing
        val w = stdinWriter
        val ch = channel
        val sess = session
        stdinWriter = null
        channel = null
        session = null

        runCatching { w?.close() }
        if (graceful && ch != null) {
            val deadline = System.currentTimeMillis() + 1_200L
            while (!ch.isClosed && System.currentTimeMillis() < deadline) {
                delay(40)
            }
        }
        runCatching { ch?.disconnect() }
        runCatching { sess?.disconnect() }
        stdoutJob?.cancel()
        stderrJob?.cancel()
        stdoutJob = null
        stderrJob = null
        cancelScope()
        _state.value = TransportState.Disconnected
    }

    private suspend fun readStdout(stream: java.io.InputStream) {
        try {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 65_536).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val obj = try {
                        json.parseToJsonElement(trimmed).jsonObject
                    } catch (_: Throwable) {
                        appendStderr("Ignored non-JSON stdout: ${trimmed.take(180)}")
                        continue
                    }
                    _incomingFrames.emit(obj)
                }
            }
            if (!closing) {
                withTimeoutOrNull(200L) { stderrJob?.join() }
                val exit = runCatching { channel?.exitStatus }.getOrNull()
                val tail = _stderrTail.value.lastOrNull()?.let { ": $it" }.orEmpty()
                _state.value = TransportState.Error("Remote agy acp disconnected (exit ${exit ?: "?"})$tail")
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (!closing) {
                withTimeoutOrNull(200L) { stderrJob?.join() }
                _state.value = TransportState.Error(SecretRedactor.redact(t.message ?: "SSH stream error"))
            }
        } finally {
            if (!closing) {
                runCatching { stdinWriter?.close() }
                runCatching { channel?.disconnect() }
                runCatching { session?.disconnect() }
                stdinWriter = null
                channel = null
                session = null
            }
        }
    }

    private fun readStderr(stream: java.io.InputStream) {
        runCatching {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 8_192).use { reader ->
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

    sealed interface ReconnectOutcome {
        data object Reconnected : ReconnectOutcome
        data object Aborted : ReconnectOutcome
        data class Exhausted(val lastError: Throwable?) : ReconnectOutcome
    }

    companion object {
        /** Progressive 5-try mobile reconnect backoff schedule (1..15s) per SPEC.md D8/D14. */
        val RECONNECT_BACKOFF_DELAYS_MS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

        suspend fun runReconnectWithBackoff(
            delaysMs: List<Long> = RECONNECT_BACKOFF_DELAYS_MS,
            shouldContinue: () -> Boolean = { true },
            delayFn: suspend (Long) -> Unit = { delay(it) },
            onCleanupFailedAttempt: suspend () -> Unit = {},
            attemptConnect: suspend () -> Unit,
        ): ReconnectOutcome {
            var lastError: Throwable? = null
            for (waitMs in delaysMs) {
                delayFn(waitMs)
                if (!shouldContinue()) {
                    return ReconnectOutcome.Aborted
                }
                val attempt = runCatching { attemptConnect() }
                if (attempt.isSuccess) {
                    return ReconnectOutcome.Reconnected
                }
                val err = attempt.exceptionOrNull()!!
                if (err is CancellationException) throw err
                lastError = err
                runCatching { onCleanupFailedAttempt() }
            }
            return ReconnectOutcome.Exhausted(lastError)
        }
    }
}
