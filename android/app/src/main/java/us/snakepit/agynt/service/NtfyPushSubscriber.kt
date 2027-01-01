package us.snakepit.agynt.service

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.LinkedHashSet
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

data class NtfyAlertEvent(
    val id: String,
    val title: String,
    val message: String,
    val timeEpochSec: Long,
)

object NtfyPushParser {
    private val json = SharedClients.json

    fun parseLine(line: String): NtfyAlertEvent? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
        val event = obj["event"]?.jsonPrimitive?.contentOrNull ?: return null
        if (event != "message") return null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val message = obj["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Remote Task Alert"
        val timeSec = obj["time"]?.jsonPrimitive?.longOrNull ?: 0L
        return NtfyAlertEvent(id = id, title = title, message = message, timeEpochSec = timeSec)
    }
}

object NtfyHookSnippetGenerator {
    fun generateCurlSnippet(
        serverUrl: String,
        topic: String,
        hasAuthToken: Boolean,
    ): String {
        val base = serverUrl.trim().trimEnd('/').ifEmpty { AgyntPreferences.DEFAULT_NTFY_SERVER_URL }
        val cleanTopic = topic.trim().trim('/').ifEmpty { "your-agynt-topic" }
        val authPart = if (hasAuthToken) """-H "Authorization: Bearer ${'$'}NTFY_TOKEN" """ else ""
        return """curl -fsS ${authPart}-H "Title: Agynt task finished" -d "Remote task completed on ${'$'}(hostname)" "$base/$cleanTopic""""
    }

    fun generateUnifiedPushCurlSnippet(endpoint: String): String {
        val cleanEndpoint = endpoint.trim().ifEmpty { "https://ntfy.sh/your-up-topic?up=1" }
        return """curl -fsS -H "Content-Type: application/json" -d '{"title":"Agynt task finished","message":"Remote task completed"}' "$cleanEndpoint""""
    }
}

/**
 * Optional zero-gateway ntfy.sh NDJSON stream subscriber so remote `agy server`
 * host hooks can alert the phone when long jobs finish.
 */
class NtfyPushSubscriber(
    private val context: Context,
    private val preferences: AgyntPreferences,
    private val sshKeyVault: SshKeyVault,
    private val routineStore: RoutineStore,
    private val onInboxUpdated: () -> Unit = {},
    private val client: OkHttpClient = SharedClients.okHttp.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // streaming NDJSON
        .build(),
    private val allowInsecureHttpForTest: Boolean = false,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val seenIds = LinkedHashSet<String>()
    private val streamLock = Any()
    private val streamGeneration = AtomicLong(0L)
    private val activeCall = AtomicReference<Call?>(null)
    private var streamJob: Job? = null

    @Volatile
    internal var initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS

    private fun validateServerUrlSyntax(rawUrl: String): HttpUrl {
        val parsed = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid ntfy server URL.")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw SecurityException("Credentials in ntfy URL are not allowed.")
        }
        if (parsed.query != null || parsed.fragment != null) {
            throw IllegalArgumentException("ntfy server URL must not contain query parameters or fragments.")
        }
        if (!allowInsecureHttpForTest) {
            if (!parsed.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("ntfy server URL must use HTTPS.")
            }
            val host = parsed.host.lowercase()
            if (host == "localhost" || host == "::1") {
                throw SecurityException("Loopback ntfy hosts are not allowed.")
            }
        }
        return parsed
    }

    private fun validateServerUrl(rawUrl: String): HttpUrl {
        val parsed = validateServerUrlSyntax(rawUrl)
        if (!allowInsecureHttpForTest) {
            val host = parsed.host.lowercase()
            val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
            for (addr in resolved) {
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress) {
                    throw SecurityException("Disallowed ntfy target address.")
                }
            }
        }
        return parsed
    }

    fun syncWithPreferences() {
        val myGen: Long
        val prevJob: Job?
        synchronized(streamLock) {
            myGen = streamGeneration.incrementAndGet()
            prevJob = streamJob
            streamJob = null
            _isConnected.value = false
            _lastError.value = null
        }
        activeCall.getAndSet(null)?.cancel()
        prevJob?.cancel()

        // When UnifiedPush is active, let the installed distributor app deliver messages instead of opening a duplicate SSE stream.
        if (!preferences.upEndpoint.value.isNullOrBlank()) return
        if (!preferences.ntfyEnabled.value) return
        val topic = preferences.ntfyTopic.value.trim().trim('/')
        if (topic.isEmpty()) return
        val server = preferences.ntfyServerUrl.value.trim().trimEnd('/').ifEmpty {
            AgyntPreferences.DEFAULT_NTFY_SERVER_URL
        }
        val syntaxChecked = runCatching { validateServerUrlSyntax(server) }
        if (syntaxChecked.isFailure) {
            val err = syntaxChecked.exceptionOrNull()
            if (streamGeneration.get() == myGen) {
                _lastError.value = SecretRedactor.redact(err?.message ?: "Invalid ntfy server URL.")
            }
            return
        }

        val launched = scope.launch {
            val validatedBase = runCatching { validateServerUrl(server) }.getOrElse { err ->
                _isConnected.value = false
                if (streamGeneration.get() == myGen) {
                    _lastError.value = SecretRedactor.redact(err.message ?: "Invalid ntfy server URL.")
                }
                return@launch
            }
            val url = validatedBase.newBuilder()
                .addPathSegment(topic)
                .addPathSegment("json")
                .build()
            var backoffMs = initialBackoffMs.coerceAtLeast(10L)
            while (true) {
                coroutineContext.ensureActive()
                if (streamGeneration.get() != myGen) return@launch
                var call: Call? = null
                val callDone = AtomicBoolean(false)
                var permanentStop = false
                try {
                    val token = runCatching {
                        sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem
                    }.getOrNull()?.takeIf { it.isNotBlank() }

                    val reqBuilder = Request.Builder().url(url)
                    if (token != null) {
                        reqBuilder.header("Authorization", "Bearer $token")
                    }
                    val newCall = client.newCall(reqBuilder.build())
                    call = newCall
                    activeCall.getAndSet(newCall)?.cancel()
                    if (streamGeneration.get() != myGen) {
                        newCall.cancel()
                        return@launch
                    }

                    coroutineScope {
                        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                awaitCancellation()
                            } finally {
                                if (!callDone.get()) {
                                    activeCall.compareAndSet(newCall, null)
                                    newCall.cancel()
                                }
                            }
                        }
                        try {
                            newCall.execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    if (isPermanentClientError(resp.code)) {
                                        _isConnected.value = false
                                        if (streamGeneration.get() == myGen) {
                                            _lastError.value = permanentErrorMessage(resp.code)
                                        }
                                        permanentStop = true
                                        return@coroutineScope
                                    }
                                    throw IllegalStateException("ntfy HTTP ${resp.code}")
                                }
                                if (streamGeneration.get() != myGen) {
                                    permanentStop = true
                                    return@coroutineScope
                                }
                                _lastError.value = null
                                _isConnected.value = true
                                backoffMs = initialBackoffMs.coerceAtLeast(10L)
                                val body = resp.body
                                BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)).use { reader ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        if (streamGeneration.get() != myGen) {
                                            permanentStop = true
                                            return@coroutineScope
                                        }
                                        val line = reader.readLine() ?: break
                                        coroutineContext.ensureActive()
                                        if (streamGeneration.get() != myGen) {
                                            permanentStop = true
                                            return@coroutineScope
                                        }
                                        val alert = NtfyPushParser.parseLine(line) ?: continue
                                        recordIncomingAlert(alert)
                                    }
                                }
                            }
                            callDone.set(true)
                        } finally {
                            cancelWatcher.cancel()
                        }
                    }
                    if (permanentStop) return@launch
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    _isConnected.value = false
                    if (streamGeneration.get() == myGen) {
                        _lastError.value = SecretRedactor.redact(t.message ?: "ntfy connection error")
                    }
                } finally {
                    call?.let { activeCall.compareAndSet(it, null) }
                }
                _isConnected.value = false
                if (streamGeneration.get() != myGen) return@launch
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
        synchronized(streamLock) {
            if (streamGeneration.get() == myGen) {
                streamJob = launched
            } else {
                launched.cancel()
            }
        }
    }

    suspend fun sendTestAlert(): Result<String> = withContext(Dispatchers.IO) {
        val upEndpoint = preferences.upEndpoint.value?.trim()?.takeIf { it.isNotEmpty() }
        if (upEndpoint != null) {
            val parsedEndpoint = UnifiedPushEndpointParser.parse(upEndpoint)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("UnifiedPush endpoint must be a valid public HTTPS URL."),
                )
            val payload = buildJsonObject {
                put("title", "Agynt Test Alert")
                put("message", "Connected to Agynt via ntfy UnifiedPush!")
            }.toString()
            return@withContext runCatching {
                val request = Request.Builder()
                    .url(parsedEndpoint.fullEndpoint)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("ntfy returned HTTP ${resp.code}")
                    }
                    "Test alert sent via UnifiedPush."
                }
            }.recoverCatching { t ->
                throw IllegalStateException(SecretRedactor.redact(t.message ?: "Failed to send test alert."))
            }
        }

        val topic = preferences.ntfyTopic.value.trim().trim('/')
        if (topic.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an ntfy topic first."))
        }
        val server = preferences.ntfyServerUrl.value.trim().trimEnd('/').ifEmpty {
            AgyntPreferences.DEFAULT_NTFY_SERVER_URL
        }
        val validatedBase = runCatching { validateServerUrl(server) }.getOrElse { err ->
            return@withContext Result.failure(
                IllegalArgumentException(SecretRedactor.redact(err.message ?: "Invalid ntfy server URL.")),
            )
        }
        val url = validatedBase.newBuilder()
            .addPathSegment(topic)
            .build()

        val token = runCatching {
            sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem
        }.getOrNull()?.takeIf { it.isNotBlank() }

        runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Title", "Agynt Test Alert")
                .post("Connected to Agynt push alerts.".toRequestBody("text/plain; charset=utf-8".toMediaType()))
            if (token != null) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("ntfy returned HTTP ${resp.code}")
                }
                "Test alert sent to $topic."
            }
        }.recoverCatching { t ->
            throw IllegalStateException(SecretRedactor.redact(t.message ?: "Failed to send test alert."))
        }
    }

    fun stop() {
        val prevJob: Job?
        synchronized(streamLock) {
            streamGeneration.incrementAndGet()
            prevJob = streamJob
            streamJob = null
            _isConnected.value = false
        }
        activeCall.getAndSet(null)?.cancel()
        prevJob?.cancel()
    }

    private fun recordIncomingAlert(alert: NtfyAlertEvent) {
        synchronized(seenIds) {
            if (!seenIds.add(alert.id)) return
            if (seenIds.size > 200) {
                val iter = seenIds.iterator()
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
        }
        val dispatch = RoutineTriggerDispatcher.dispatchPushAlert(
            context = context,
            routineStore = routineStore,
            source = "ntfy",
            title = alert.title,
            message = alert.message,
            topic = preferences.ntfyTopic.value.takeIf { it.isNotBlank() },
            messageId = alert.id,
        )
        if (dispatch.triggeredCount == 0) {
            val itemId = "push_${UUID.randomUUID().toString().take(10)}"
            routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = itemId,
                    source = InboxItemRecord.SOURCE_PUSH_HOOK,
                    title = alert.title,
                    summaryMarkdown = alert.message,
                    conversationId = null,
                    isRead = false,
                    createdAt = ConversationStore.nowIso(),
                ),
            )
            val notifId = notificationIdFor(alert.id)
            AgyntNotifications.safeNotify(
                context = context,
                id = notifId,
                notification = AgyntNotifications.buildInboxNotification(
                    context = context,
                    title = alert.title,
                    body = alert.message.take(400),
                    conversationId = null,
                    itemId = itemId,
                    notificationId = notifId,
                ),
            )
            AgyntWidgets.refreshAll(context)
            onInboxUpdated()
        }
    }

    companion object {
        internal const val NTFY_NOTIF_ID_BASE = 40_000
        internal const val NTFY_NOTIF_ID_SPAN = 30_000
        private const val DEFAULT_INITIAL_BACKOFF_MS = 3_000L
        private const val MAX_BACKOFF_MS = 30_000L

        internal fun notificationIdFor(alertId: String): Int =
            NTFY_NOTIF_ID_BASE + ((alertId.hashCode() and 0x7fffffff) % NTFY_NOTIF_ID_SPAN)

        internal fun isPermanentClientError(httpCode: Int): Boolean =
            httpCode in 400..499 && httpCode != 408 && httpCode != 429

        private fun permanentErrorMessage(httpCode: Int): String = when (httpCode) {
            401, 403 -> "ntfy authentication failed (HTTP $httpCode). Check your token."
            404 -> "ntfy topic not found (HTTP 404)."
            else -> "ntfy request rejected (HTTP $httpCode)."
        }
    }
}
