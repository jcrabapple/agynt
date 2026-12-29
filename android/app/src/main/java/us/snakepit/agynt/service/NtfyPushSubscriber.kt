package us.snakepit.agynt.service

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.widget.AgyntWidgets
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.LinkedHashSet
import java.util.UUID
import java.util.concurrent.TimeUnit

data class NtfyAlertEvent(
    val id: String,
    val title: String,
    val message: String,
    val timeEpochSec: Long,
)

object NtfyPushParser {
    private val json = Json { ignoreUnknownKeys = true }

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
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // streaming NDJSON
        .build(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val seenIds = LinkedHashSet<String>()
    private var streamJob: Job? = null

    fun syncWithPreferences() {
        streamJob?.cancel()
        streamJob = null
        _isConnected.value = false

        // When UnifiedPush is active, let the installed distributor app deliver messages instead of opening a duplicate SSE stream.
        if (!preferences.upEndpoint.value.isNullOrBlank()) return
        if (!preferences.ntfyEnabled.value) return
        val topic = preferences.ntfyTopic.value.trim().trim('/')
        if (topic.isEmpty()) return
        val server = preferences.ntfyServerUrl.value.trim().trimEnd('/').ifEmpty {
            AgyntPreferences.DEFAULT_NTFY_SERVER_URL
        }
        val url = "$server/$topic/json"

        streamJob = scope.launch {
            var backoffMs = 3_000L
            while (true) {
                try {
                    val token = runCatching {
                        sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem
                    }.getOrNull()?.takeIf { it.isNotBlank() }

                    val reqBuilder = Request.Builder().url(url)
                    if (token != null) {
                        reqBuilder.header("Authorization", "Bearer $token")
                    }
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("ntfy HTTP ${resp.code}")
                        }
                        _isConnected.value = true
                        backoffMs = 3_000L
                        val body = resp.body
                        BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)).use { reader ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                val alert = NtfyPushParser.parseLine(line) ?: continue
                                recordIncomingAlert(alert)
                            }
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    _isConnected.value = false
                }
                _isConnected.value = false
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(30_000L)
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

        val token = runCatching {
            sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem
        }.getOrNull()?.takeIf { it.isNotBlank() }

        val topic = preferences.ntfyTopic.value.trim().trim('/')
        if (topic.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an ntfy topic first."))
        }
        val server = preferences.ntfyServerUrl.value.trim().trimEnd('/').ifEmpty {
            AgyntPreferences.DEFAULT_NTFY_SERVER_URL
        }
        val url = "$server/$topic"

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
        streamJob?.cancel()
        streamJob = null
        _isConnected.value = false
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
        AgyntNotifications.safeNotify(
            context = context,
            id = 40_000 + ((alert.id.hashCode() and 0x7fffffff) % 40_000),
            notification = AgyntNotifications.buildInboxNotification(
                context = context,
                title = alert.title,
                body = alert.message.take(400),
                conversationId = null,
            ),
        )
        AgyntWidgets.refreshAll(context)
        onInboxUpdated()
    }
}
