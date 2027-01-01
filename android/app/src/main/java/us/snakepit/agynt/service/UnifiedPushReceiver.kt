package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.widget.AgyntWidgets
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

/**
 * Receives messages and registration lifecycle callbacks from UnifiedPush
 * distributors (e.g. ntfy Android app) and routes alerts into the local Inbox.
 */
class UnifiedPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? AgyntApp ?: return
        if (app.preferences.upDistributorPackage.value.isNullOrBlank()) {
            return
        }
        val expectedToken = app.preferences.getUpToken()
        val incomingToken = intent.getStringExtra(EXTRA_TOKEN)
        if (expectedToken.isNullOrBlank() || incomingToken.isNullOrBlank()) {
            return
        }
        if (!MessageDigest.isEqual(
                expectedToken.toByteArray(StandardCharsets.UTF_8),
                incomingToken.toByteArray(StandardCharsets.UTF_8),
            )
        ) {
            return
        }

        when (action) {
            ACTION_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT)?.trim().orEmpty()
                val parsed = UnifiedPushEndpointParser.parse(endpoint)
                if (parsed != null) {
                    app.preferences.saveUpEndpoint(
                        endpoint = parsed.fullEndpoint,
                        serverUrl = parsed.serverUrl,
                        topic = parsed.topic,
                    )
                } else {
                    app.preferences.setUpRegistrationError("Unrecognized UnifiedPush endpoint received.")
                }
                app.ntfyPushSubscriber.syncWithPreferences()
                app.onPushStateChanged?.invoke()
            }

            ACTION_REGISTRATION_FAILED -> {
                val reason = intent.getStringExtra(EXTRA_MESSAGE)?.takeIf { it.isNotBlank() }
                    ?: intent.getStringExtra(EXTRA_REASON)?.takeIf { it.isNotBlank() }
                    ?: "UnifiedPush registration failed."
                app.preferences.setUpRegistrationError(reason)
                app.onPushStateChanged?.invoke()
            }

            ACTION_UNREGISTERED -> {
                app.preferences.clearUpRegistration(dismissAutoConfig = app.preferences.upAutoConfigDismissed)
                app.ntfyPushSubscriber.syncWithPreferences()
                app.onPushStateChanged?.invoke()
            }

            ACTION_MESSAGE -> {
                val raw = intent.getByteArrayExtra(EXTRA_BYTES_MESSAGE)
                    ?.toString(StandardCharsets.UTF_8)
                    ?: intent.getStringExtra(EXTRA_MESSAGE)
                    ?: return
                val parsed = UnifiedPushPayloadParser.parse(raw) ?: return

                goAsyncOn(app.appScope) {
                    if (!markSeenIfNew(app, parsed)) {
                        return@goAsyncOn
                    }
                    val dispatch = RoutineTriggerDispatcher.dispatchPushAlert(
                        context = app,
                        routineStore = app.routineStore,
                        source = "unifiedpush",
                        title = parsed.title,
                        message = parsed.message,
                        topic = app.preferences.ntfyTopic.value.takeIf { it.isNotBlank() },
                        messageId = parsed.messageId,
                    )
                    if (dispatch.triggeredCount == 0) {
                        val itemId = "up_${UUID.randomUUID().toString().take(10)}"
                        app.routineStore.addInboxItem(
                            InboxItemRecord(
                                itemId = itemId,
                                source = InboxItemRecord.SOURCE_PUSH_HOOK,
                                title = parsed.title,
                                summaryMarkdown = parsed.message,
                                conversationId = null,
                                isRead = false,
                                createdAt = ConversationStore.nowIso(),
                            ),
                        )
                        val notifKey = parsed.messageId ?: "${parsed.title}\u0000${parsed.message}"
                        val notifId = AgyntNotifications.unifiedPushNotificationId(notifKey)
                        AgyntNotifications.safeNotify(
                            context = app,
                            id = notifId,
                            notification = AgyntNotifications.buildInboxNotification(
                                context = app,
                                title = parsed.title,
                                body = parsed.message.take(400),
                                conversationId = null,
                                itemId = itemId,
                                notificationId = notifId,
                            ),
                        )
                        AgyntWidgets.refreshAll(app)
                        app.onInboxChanged?.invoke()
                    }
                }
            }
        }
    }

    @Serializable
    private data class DedupeEntry(
        val key: String,
        val seenAtMs: Long,
    )

    companion object {
        const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_REASON = "reason"
        const val EXTRA_BYTES_MESSAGE = "bytesMessage"

        private const val DEDUPE_PREFS_NAME = "agynt_up_dedupe"
        private const val KEY_RECENT_ENTRIES = "recent_entries"
        private const val MAX_DEDUPE_ENTRIES = 200
        private const val CONTENT_HASH_DEDUPE_WINDOW_MS = 10 * 60_000L

        private val dedupeLock = Any()
        private val dedupeJson = Json { ignoreUnknownKeys = true }
        private val inMemoryRecent = LinkedHashMap<String, Long>(MAX_DEDUPE_ENTRIES, 0.75f, true)
        private var loadedFromPrefs = false

        @Volatile
        internal var clockMs: () -> Long = { System.currentTimeMillis() }

        internal fun markSeenIfNew(
            context: Context,
            parsed: ParsedPushMessage,
        ): Boolean = synchronized(dedupeLock) {
            val nowMs = clockMs()
            val prefs = context.getSharedPreferences(DEDUPE_PREFS_NAME, Context.MODE_PRIVATE)
            if (!loadedFromPrefs) {
                val raw = prefs.getString(KEY_RECENT_ENTRIES, null)
                if (!raw.isNullOrBlank()) {
                    val entries = runCatching { dedupeJson.decodeFromString<List<DedupeEntry>>(raw) }
                        .getOrDefault(emptyList())
                    for (entry in entries) {
                        inMemoryRecent[entry.key] = entry.seenAtMs
                    }
                }
                loadedFromPrefs = true
            }

            val explicitId = parsed.messageId?.trim()?.takeIf { it.isNotEmpty() }
            val key = if (explicitId != null) {
                "id:$explicitId"
            } else {
                "hash:${sha256Hex("${parsed.title}\u0000${parsed.message}")}"
            }

            val previousTs = inMemoryRecent[key]
            if (previousTs != null) {
                val isDuplicate = if (explicitId != null) {
                    true
                } else {
                    (nowMs - previousTs) <= CONTENT_HASH_DEDUPE_WINDOW_MS
                }
                if (isDuplicate) {
                    return@synchronized false
                }
            }

            inMemoryRecent[key] = nowMs
            while (inMemoryRecent.size > MAX_DEDUPE_ENTRIES) {
                val oldest = inMemoryRecent.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                }
            }

            val serialized = dedupeJson.encodeToString(
                inMemoryRecent.entries.map { DedupeEntry(key = it.key, seenAtMs = it.value) },
            )
            prefs.edit { putString(KEY_RECENT_ENTRIES, serialized) }
            true
        }

        internal fun resetDedupeCacheForTesting(
            context: Context? = null,
            clearPrefs: Boolean = true,
        ) = synchronized(dedupeLock) {
            inMemoryRecent.clear()
            loadedFromPrefs = false
            if (clearPrefs && context != null) {
                context.getSharedPreferences(DEDUPE_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit { clear() }
            }
        }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xff
                sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0f])
            }
            return sb.toString()
        }

        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )
    }
}
