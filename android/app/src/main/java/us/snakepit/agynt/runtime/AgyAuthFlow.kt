package us.snakepit.agynt.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.OutputStreamWriter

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

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private var readerJob: Job? = null
    private val logLines = mutableListOf<String>()

    fun startLogin() {
        cancel()
        logLines.clear()
        _state.value = AuthUiState.Starting()

        readerJob = scope.launch {
            try {
                runtimeManager.syncResolvConf()
                val pb = ProotCommandBuilder.createProcessBuilder(
                    paths = runtimeManager.paths,
                    config = ProotLaunchConfig(
                        guestCommand = listOf(AgyCliContract.GUEST_AGY_BIN, "login", "--no-browser"),
                        guestCwd = AgyCliContract.GUEST_HOME,
                        disableSeccomp = runtimeManager.disableSeccomp,
                    ),
                )
                pb.redirectErrorStream(true)
                val proc = pb.start()
                activeProcess = proc
                stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))

                var detectedUrl: String? = null
                val reader = proc.inputStream.bufferedReader(Charsets.UTF_8)
                val buffer = CharArray(1024)
                val accumulator = StringBuilder()

                while (true) {
                    val count = reader.read(buffer)
                    if (count <= 0) break
                    val chunk = String(buffer, 0, count)
                    accumulator.append(chunk)
                    val cleanChunk = SecretRedactor.redact(stripAnsi(chunk)).trim()
                    if (cleanChunk.isNotEmpty()) {
                        logLines.add(cleanChunk)
                        if (logLines.size > 40) logLines.removeAt(0)
                    }
                    if (detectedUrl == null) {
                        val url = parseAuthUrl(accumulator.toString())
                        if (url != null) {
                            detectedUrl = url
                            _state.value = AuthUiState.AwaitingCode(
                                authUrl = url,
                                redactedLog = logLines.joinToString("\n"),
                            )
                        } else if (_state.value is AuthUiState.Starting) {
                            _state.value = AuthUiState.Starting(logLines.joinToString("\n"))
                        }
                    }
                }

                val exitCode = proc.waitFor()
                val signedIn = runtimeManager.checkAuthStatus()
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
                        redactedLog = logLines.joinToString("\n"),
                    )
                }
            } catch (t: Throwable) {
                if (_state.value !is AuthUiState.Idle) {
                    _state.value = AuthUiState.Failed(
                        message = SecretRedactor.redact(t.message ?: t::class.java.simpleName),
                        redactedLog = logLines.joinToString("\n"),
                    )
                }
            } finally {
                activeProcess = null
                stdinWriter = null
            }
        }
    }

    suspend fun submitCode(code: String): Unit = withContext(Dispatchers.IO) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return@withContext
        val writer = stdinWriter ?: return@withContext
        val currentUrl = (_state.value as? AuthUiState.AwaitingCode)?.authUrl.orEmpty()
        _state.value = AuthUiState.Submitting(currentUrl)
        try {
            writer.write(trimmed)
            writer.newLine()
            writer.flush()
        } catch (t: Throwable) {
            _state.value = AuthUiState.Failed(
                message = "Failed to send authorization code: ${SecretRedactor.redact(t.message ?: "I/O error")}",
                redactedLog = logLines.joinToString("\n"),
            )
        }
    }

    fun cancel() {
        readerJob?.cancel()
        readerJob = null
        try {
            stdinWriter?.close()
        } catch (_: Throwable) {
        }
        stdinWriter = null
        activeProcess?.let {
            it.destroy()
            if (it.isAlive) it.destroyForcibly()
        }
        activeProcess = null
        _state.value = AuthUiState.Idle
    }

    companion object {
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
