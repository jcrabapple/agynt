package us.snakepit.agynt.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

sealed interface AuthUiState {
    data object Idle : AuthUiState
    data class Starting(val redactedLog: String = "") : AuthUiState
    data class AwaitingCode(val authUrl: String, val redactedLog: String) : AuthUiState
    data class Submitting(val authUrl: String) : AuthUiState
    data object Authenticated : AuthUiState
    data class Failed(val message: String, val redactedLog: String) : AuthUiState
}

/**
 * Drives `agy login --no-browser` inside proot without ever reading or
 * touching Antigravity's OAuth tokens. Captures the official Google OAuth URL
 * so the UI can open a Chrome Custom Tab, then pipes the pasted authorization
 * code straight back to `agy`'s stdin.
 */
class AgyAuthFlow(
    private val runtimeManager: ProotRuntimeManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    private val stateLock = Any()
    private val generation = AtomicLong(0L)

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private var readerJob: Job? = null
    private val logLines = mutableListOf<String>()

    @Volatile
    internal var processStarter: (() -> Process)? = null

    @Volatile
    internal var authTimeoutMs: Long = DEFAULT_AUTH_TIMEOUT_MS

    @Volatile
    internal var waitForExitTimeoutMs: Long = DEFAULT_WAIT_FOR_EXIT_TIMEOUT_MS

    private fun appendLogLine(cleanChunk: String): String = synchronized(logLines) {
        logLines.add(cleanChunk)
        if (logLines.size > 40) logLines.removeAt(0)
        logLines.joinToString("\n")
    }

    private fun snapshotLogs(): String = synchronized(logLines) {
        logLines.joinToString("\n")
    }

    private fun destroyProcessSafely(proc: Process?) {
        if (proc == null) return
        runCatching {
            proc.destroy()
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    fun startLogin() {
        val myGen: Long
        val prevJob: Job?
        val prevWriter: BufferedWriter?
        val prevProcess: Process?
        synchronized(stateLock) {
            myGen = generation.incrementAndGet()
            prevJob = readerJob
            readerJob = null
            prevWriter = stdinWriter
            stdinWriter = null
            prevProcess = activeProcess
            activeProcess = null
            synchronized(logLines) {
                logLines.clear()
            }
            _state.value = AuthUiState.Starting()
        }
        prevJob?.cancel()
        runCatching { prevWriter?.close() }
        destroyProcessSafely(prevProcess)

        val launchedJob = scope.launch {
            var proc: Process? = null
            var reader: BufferedReader? = null
            val timedOut = AtomicBoolean(false)
            val finishedNormally = AtomicBoolean(false)
            try {
                if (generation.get() != myGen) return@launch
                val starter = processStarter
                if (starter == null) {
                    runtimeManager.syncResolvConf()
                }
                coroutineContext.ensureActive()
                if (generation.get() != myGen) return@launch

                val startedProc = starter?.invoke() ?: run {
                    val pb = ProotCommandBuilder.createProcessBuilder(
                        paths = runtimeManager.paths,
                        config = ProotLaunchConfig(
                            guestCommand = listOf(AgyCliContract.GUEST_AGY_BIN, "login", "--no-browser"),
                            guestCwd = AgyCliContract.GUEST_HOME,
                            disableSeccomp = runtimeManager.disableSeccomp,
                        ),
                    )
                    pb.redirectErrorStream(true)
                    pb.start()
                }
                proc = startedProc

                synchronized(stateLock) {
                    if (generation.get() != myGen) {
                        destroyProcessSafely(startedProc)
                        return@launch
                    }
                    activeProcess = startedProc
                    stdinWriter = BufferedWriter(OutputStreamWriter(startedProc.outputStream, Charsets.UTF_8))
                }

                var detectedUrl: String? = null
                coroutineScope {
                    val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!finishedNormally.get()) destroyProcessSafely(startedProc)
                        }
                    }
                    val watchdog = launch {
                        delay(authTimeoutMs)
                        timedOut.set(true)
                        destroyProcessSafely(startedProc)
                    }
                    try {
                        val procReader = startedProc.inputStream.bufferedReader(Charsets.UTF_8)
                        reader = procReader
                        val buffer = CharArray(1024)
                        val accumulator = StringBuilder()

                        while (true) {
                            coroutineContext.ensureActive()
                            if (generation.get() != myGen) break
                            val count = procReader.read(buffer)
                            if (count <= 0) break
                            if (generation.get() != myGen) break
                            val chunk = String(buffer, 0, count)
                            accumulator.append(chunk)
                            val cleanChunk = SecretRedactor.redact(stripAnsi(chunk)).trim()
                            val logSnapshot = if (cleanChunk.isNotEmpty()) {
                                appendLogLine(cleanChunk)
                            } else {
                                snapshotLogs()
                            }
                            if (detectedUrl == null) {
                                val url = parseAuthUrl(accumulator.toString())
                                if (url != null) {
                                    detectedUrl = url
                                    if (generation.get() == myGen) {
                                        _state.value = AuthUiState.AwaitingCode(
                                            authUrl = url,
                                            redactedLog = logSnapshot,
                                        )
                                    }
                                } else if (generation.get() == myGen && _state.value is AuthUiState.Starting) {
                                    _state.value = AuthUiState.Starting(logSnapshot)
                                }
                            }
                        }

                        coroutineContext.ensureActive()
                        if (generation.get() != myGen) return@coroutineScope

                        if (timedOut.get()) {
                            _state.value = AuthUiState.Failed(
                                message = "Sign-in timed out. Please try again.",
                                redactedLog = snapshotLogs(),
                            )
                            return@coroutineScope
                        }

                        val exited = startedProc.waitFor(waitForExitTimeoutMs, TimeUnit.MILLISECONDS)
                        if (!exited || timedOut.get()) {
                            destroyProcessSafely(startedProc)
                            if (generation.get() == myGen) {
                                _state.value = AuthUiState.Failed(
                                    message = "Sign-in timed out waiting for agy to finish.",
                                    redactedLog = snapshotLogs(),
                                )
                            }
                            return@coroutineScope
                        }

                        coroutineContext.ensureActive()
                        if (generation.get() != myGen) return@coroutineScope

                        val exitCode = startedProc.exitValue()
                        val signedIn = runtimeManager.checkAuthStatus()
                        if (generation.get() != myGen) return@coroutineScope
                        if (exitCode == 0 && signedIn) {
                            _state.value = AuthUiState.Authenticated
                            runtimeManager.refreshReadyState()
                        } else {
                            _state.value = AuthUiState.Failed(
                                message = if (detectedUrl == null) {
                                    "Did not receive sign-in URL from agy (exit $exitCode)."
                                } else {
                                    "Sign-in did not complete (exit $exitCode). Please try again."
                                },
                                redactedLog = snapshotLogs(),
                            )
                        }
                        finishedNormally.set(true)
                    } finally {
                        watchdog.cancel()
                        cancelWatcher.cancel()
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (generation.get() == myGen && _state.value !is AuthUiState.Idle) {
                    val msg = if (timedOut.get()) {
                        "Sign-in timed out. Please try again."
                    } else {
                        SecretRedactor.redact(t.message ?: t::class.java.simpleName)
                    }
                    _state.value = AuthUiState.Failed(
                        message = msg,
                        redactedLog = snapshotLogs(),
                    )
                }
            } finally {
                withContext(NonCancellable) {
                    runCatching { reader?.close() }
                    synchronized(stateLock) {
                        if (generation.get() == myGen) {
                            runCatching { stdinWriter?.close() }
                            stdinWriter = null
                            if (activeProcess === proc) {
                                activeProcess = null
                            }
                        }
                    }
                    if (proc != null && proc.isAlive) {
                        proc.destroy()
                        runCatching {
                            if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                                proc.destroyForcibly()
                            }
                        }
                    }
                }
            }
        }
        synchronized(stateLock) {
            if (generation.get() == myGen) {
                readerJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
    }

    suspend fun submitCode(code: String): Unit = withContext(Dispatchers.IO) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return@withContext
        val (writer, submitGen) = synchronized(stateLock) {
            stdinWriter to generation.get()
        }
        if (writer == null) return@withContext
        val currentUrl = (_state.value as? AuthUiState.AwaitingCode)?.authUrl.orEmpty()
        _state.value = AuthUiState.Submitting(currentUrl)
        try {
            writer.write(trimmed)
            writer.newLine()
            writer.flush()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (generation.get() == submitGen && _state.value !is AuthUiState.Idle) {
                _state.value = AuthUiState.Failed(
                    message = "Failed to send authorization code: ${SecretRedactor.redact(t.message ?: "I/O error")}",
                    redactedLog = snapshotLogs(),
                )
            }
        }
    }

    fun cancel() {
        val prevJob: Job?
        val prevWriter: BufferedWriter?
        val prevProcess: Process?
        synchronized(stateLock) {
            generation.incrementAndGet()
            prevJob = readerJob
            readerJob = null
            prevWriter = stdinWriter
            stdinWriter = null
            prevProcess = activeProcess
            activeProcess = null
            _state.value = AuthUiState.Idle
        }
        prevJob?.cancel()
        runCatching { prevWriter?.close() }
        destroyProcessSafely(prevProcess)
    }

    companion object {
        private const val DEFAULT_AUTH_TIMEOUT_MS = 10L * 60L * 1000L
        private const val DEFAULT_WAIT_FOR_EXIT_TIMEOUT_MS = 30_000L
        private val ansiRegex = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
        private val googleAuthUrlRegex = Regex("""https://accounts\.google\.com/[^\s"'<>]+""")
        private val anyHttpsUrlRegex = Regex("""https://[^\s"'<>]+""")

        fun stripAnsi(input: String): String = ansiRegex.replace(input, "")

        fun parseAuthUrl(rawOutput: String): String? {
            val clean = stripAnsi(rawOutput)
            val google = googleAuthUrlRegex.find(clean)?.value
            if (google != null) return google.trimEnd('.', ',', ')')
            val fallback = anyHttpsUrlRegex.findAll(clean)
                .map { it.value.trimEnd('.', ',', ')') }
                .firstOrNull { url ->
                    url.contains("oauth", ignoreCase = true) ||
                        url.contains("auth", ignoreCase = true) ||
                        url.contains("login", ignoreCase = true)
                }
            return fallback
        }
    }
}
