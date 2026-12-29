package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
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
                    app.routineStore.addInboxItem(
                        InboxItemRecord(
                            itemId = "up_${UUID.randomUUID().toString().take(10)}",
                            source = InboxItemRecord.SOURCE_PUSH_HOOK,
                            title = parsed.title,
                            summaryMarkdown = parsed.message,
                            conversationId = null,
                            isRead = false,
                            createdAt = ConversationStore.nowIso(),
                        ),
                    )
                    AgyntNotifications.safeNotify(
                        context = app,
                        id = 80_000 + ((parsed.message.hashCode() and 0x7fffffff) % 15_000),
                        notification = AgyntNotifications.buildInboxNotification(
                            context = app,
                            title = parsed.title,
                            body = parsed.message.take(400),
                            conversationId = null,
                        ),
                    )
                    AgyntWidgets.refreshAll(app)
                    app.onInboxChanged?.invoke()
                }
            }
        }
    }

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
    }
}
