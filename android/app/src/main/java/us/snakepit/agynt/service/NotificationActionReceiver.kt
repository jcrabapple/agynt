package us.snakepit.agynt.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.RemoteInput
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

/**
 * Centralized non-exported BroadcastReceiver handling inline notification shade actions
 * without launching MainActivity:
 * - Local & remote ACP permission approvals (Deny / Always / Allow once)
 * - Inbox RemoteInput direct replies (live dispatch or QueuedPromptStore fallback)
 * - Inbox Mark read
 * - Reminder Snooze 15m and Done
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? AgyntApp ?: return
        when (action) {
            ACTION_ACP_APPROVAL -> handleAcpApproval(app, intent)
            ACTION_INBOX_REPLY -> handleInboxReply(app, intent)
            ACTION_INBOX_MARK_READ -> handleInboxMarkRead(app, intent)
            ACTION_REMINDER_SNOOZE -> handleReminderSnooze(app, intent)
            ACTION_REMINDER_DONE -> handleReminderDone(app, intent)
        }
    }

    private fun handleAcpApproval(app: AgyntApp, intent: Intent) {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() } ?: return
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID).orEmpty()
        val rawDecision = intent.getStringExtra(EXTRA_DECISION)?.takeIf { it.isNotBlank() } ?: return
        val decision = runCatching { PermissionDecision.valueOf(rawDecision) }.getOrNull() ?: return
        val isRemoteHandoff = intent.getBooleanExtra(EXTRA_IS_REMOTE_HANDOFF, false)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, NO_NOTIFICATION_ID)

        app.onResolveAcpPermission?.invoke(conversationId, requestId, decision, isRemoteHandoff)

        if (notificationId != NO_NOTIFICATION_ID && notificationId != AgyntNotifications.NOTIF_ID_ONGOING) {
            AgyntNotifications.cancel(app, notificationId)
        }
    }

    private fun handleInboxReply(app: AgyntApp, intent: Intent) {
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_INLINE_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)?.takeIf { it.isNotBlank() }
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID)?.takeIf { it.isNotBlank() }
        val notifTitle = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Agynt"
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, NO_NOTIFICATION_ID)

        if (replyText.isBlank()) {
            if (notificationId != NO_NOTIFICATION_ID) {
                AgyntNotifications.cancel(app, notificationId)
            }
            return
        }

        goAsyncOn(app.appScope) {
            if (itemId != null) {
                app.routineStore.markInboxRead(itemId)
                app.onInboxChanged?.invoke()
            }

            val dispatchedLive = runCatching {
                app.onDispatchInlineReply?.invoke(conversationId, itemId, replyText) == true
            }.getOrDefault(false)

            val resolvedConversationId: String? = if (dispatchedLive) {
                conversationId
            } else {
                enqueueFallbackReply(
                    app = app,
                    conversationId = conversationId,
                    itemId = itemId,
                    fallbackTitle = notifTitle,
                    replyText = replyText,
                )
            }

            if (notificationId != NO_NOTIFICATION_ID) {
                val safePreview = SecretRedactor.redact(replyText).take(120)
                val confirmationBody = if (dispatchedLive) {
                    "Reply sent: $safePreview"
                } else {
                    "Reply queued: $safePreview"
                }
                AgyntNotifications.safeNotify(
                    context = app,
                    id = notificationId,
                    notification = AgyntNotifications.buildInboxReplyConfirmationNotification(
                        context = app,
                        title = notifTitle,
                        confirmationText = confirmationBody,
                        conversationId = resolvedConversationId,
                    ),
                )
            }
            AgyntWidgets.refreshAll(app)
        }
    }

    private fun enqueueFallbackReply(
        app: AgyntApp,
        conversationId: String?,
        itemId: String?,
        fallbackTitle: String,
        replyText: String,
    ): String {
        val nowMs = clockMs()
        val nowIso = ConversationStore.nowIso()
        val existing = conversationId?.let { app.conversationStore.getConversation(it) }
        val inboxItem = itemId?.let { app.routineStore.getInboxItem(it) }

        val targetConv = if (existing != null) {
            existing
        } else {
            val newConvId = conversationId ?: "conv_reply_${UUID.randomUUID().toString().take(8)}"
            val created = ConversationRecord(
                conversationId = newConvId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                title = (inboxItem?.title ?: fallbackTitle).ifBlank { "Inbox Reply" }.take(80),
                preview = replyText.take(120),
                status = "idle",
                agentId = "agynt",
                updatedAt = nowIso,
                createdAt = nowIso,
            )
            app.conversationStore.upsertConversation(created)
            created
        }

        val queued = QueuedPromptRecord(
            promptId = "qp_reply_${UUID.randomUUID().toString().take(8)}",
            conversationId = targetConv.conversationId,
            conversationTitle = targetConv.title.ifBlank { fallbackTitle },
            mode = targetConv.mode,
            hostId = targetConv.hostId,
            projectId = targetConv.projectId,
            workspacePath = targetConv.workspacePath,
            agentId = targetConv.agentId,
            modelId = targetConv.modelId,
            targetBucket = TARGET_BUCKET_INLINE_REPLY,
            promptText = replyText,
            scheduledForIso = nowIso,
            scheduledForMs = nowMs,
            status = QueuedPromptRecord.STATUS_PENDING,
            createdAt = nowIso,
            updatedAt = nowIso,
        )
        app.queuedPromptStore.enqueue(queued)
        runCatching { QuotaResetScheduler.syncFromStoredState(app, nowMs) }
        app.onQuotaQueueChanged?.invoke(targetConv.conversationId)
        return targetConv.conversationId
    }

    private fun handleInboxMarkRead(app: AgyntApp, intent: Intent) {
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)?.takeIf { it.isNotBlank() }
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, NO_NOTIFICATION_ID)
        goAsyncOn(app.appScope) {
            if (itemId != null) {
                app.routineStore.markInboxRead(itemId)
                app.onInboxChanged?.invoke()
            }
            if (notificationId != NO_NOTIFICATION_ID) {
                AgyntNotifications.cancel(app, notificationId)
            }
            AgyntWidgets.refreshAll(app)
        }
    }

    private fun handleReminderSnooze(app: AgyntApp, intent: Intent) {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.takeIf { it.isNotBlank() } ?: return
        val notificationId = intent.getIntExtra(
            EXTRA_NOTIFICATION_ID,
            AgyntNotifications.reminderNotificationId(reminderId),
        )
        goAsyncOn(app.appScope) {
            val newTriggerAtMs = clockMs() + SNOOZE_DURATION_MS
            val updated = app.reminderStore.rescheduleReminder(reminderId, newTriggerAtMs)
            if (updated != null) {
                ReminderScheduler.scheduleReminder(app, updated)
            }
            AgyntNotifications.cancel(app, notificationId)
            AgyntWidgets.refreshAll(app)
        }
    }

    private fun handleReminderDone(app: AgyntApp, intent: Intent) {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.takeIf { it.isNotBlank() } ?: return
        val notificationId = intent.getIntExtra(
            EXTRA_NOTIFICATION_ID,
            AgyntNotifications.reminderNotificationId(reminderId),
        )
        goAsyncOn(app.appScope) {
            app.reminderStore.markFired(reminderId)
            ReminderScheduler.cancelReminder(app, reminderId)
            AgyntNotifications.cancel(app, notificationId)
            AgyntWidgets.refreshAll(app)
        }
    }

    companion object {
        const val ACTION_ACP_APPROVAL = "us.snakepit.agynt.action.NOTIFICATION_ACP_APPROVAL"
        const val ACTION_INBOX_REPLY = "us.snakepit.agynt.action.NOTIFICATION_INBOX_REPLY"
        const val ACTION_INBOX_MARK_READ = "us.snakepit.agynt.action.NOTIFICATION_INBOX_MARK_READ"
        const val ACTION_REMINDER_SNOOZE = "us.snakepit.agynt.action.NOTIFICATION_REMINDER_SNOOZE"
        const val ACTION_REMINDER_DONE = "us.snakepit.agynt.action.NOTIFICATION_REMINDER_DONE"

        const val KEY_INLINE_REPLY = "agynt_inline_reply"

        const val EXTRA_CONVERSATION_ID = "conversation_id"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_DECISION = "decision"
        const val EXTRA_IS_REMOTE_HANDOFF = "is_remote_handoff"
        const val EXTRA_ITEM_ID = "item_id"
        const val EXTRA_REMINDER_ID = "reminder_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_TITLE = "title"

        const val SNOOZE_DURATION_MS = 15L * 60L * 1000L
        const val TARGET_BUCKET_INLINE_REPLY = "inline_reply"
        private const val NO_NOTIFICATION_ID = -1

        @Volatile
        internal var clockMs: () -> Long = { System.currentTimeMillis() }

        private fun requestCodeFor(key: String, offset: Int): Int =
            ((key.hashCode() and 0x00FFFFFF) xor (offset shl 24))

        fun createAcpApprovalIntent(
            context: Context,
            conversationId: String,
            requestId: String,
            decision: PermissionDecision,
            isRemoteHandoff: Boolean,
            notificationId: Int,
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_ACP_APPROVAL
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_REQUEST_ID, requestId)
            putExtra(EXTRA_DECISION, decision.name)
            putExtra(EXTRA_IS_REMOTE_HANDOFF, isRemoteHandoff)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }

        fun createAcpApprovalPendingIntent(
            context: Context,
            conversationId: String,
            requestId: String,
            decision: PermissionDecision,
            isRemoteHandoff: Boolean,
            notificationId: Int,
            requestCodeOffset: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor("acp|$conversationId|$requestId", requestCodeOffset),
            createAcpApprovalIntent(
                context = context,
                conversationId = conversationId,
                requestId = requestId,
                decision = decision,
                isRemoteHandoff = isRemoteHandoff,
                notificationId = notificationId,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun createInboxReplyIntent(
            context: Context,
            itemId: String?,
            conversationId: String?,
            title: String,
            notificationId: Int,
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_INBOX_REPLY
            if (!itemId.isNullOrBlank()) putExtra(EXTRA_ITEM_ID, itemId)
            if (!conversationId.isNullOrBlank()) putExtra(EXTRA_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }

        fun createInboxReplyPendingIntent(
            context: Context,
            itemId: String?,
            conversationId: String?,
            title: String,
            notificationId: Int,
        ): PendingIntent {
            val mutabilityFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            return PendingIntent.getBroadcast(
                context,
                requestCodeFor("inbox_reply|${itemId ?: conversationId ?: notificationId}", 11),
                createInboxReplyIntent(
                    context = context,
                    itemId = itemId,
                    conversationId = conversationId,
                    title = title,
                    notificationId = notificationId,
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or mutabilityFlag,
            )
        }

        fun createInboxMarkReadIntent(
            context: Context,
            itemId: String?,
            notificationId: Int,
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_INBOX_MARK_READ
            if (!itemId.isNullOrBlank()) putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }

        fun createInboxMarkReadPendingIntent(
            context: Context,
            itemId: String?,
            notificationId: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor("inbox_read|${itemId ?: notificationId}", 12),
            createInboxMarkReadIntent(
                context = context,
                itemId = itemId,
                notificationId = notificationId,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun createReminderSnoozeIntent(
            context: Context,
            reminderId: String,
            notificationId: Int,
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_REMINDER_SNOOZE
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }

        fun createReminderSnoozePendingIntent(
            context: Context,
            reminderId: String,
            notificationId: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor("rem_snooze|$reminderId", 21),
            createReminderSnoozeIntent(context, reminderId, notificationId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun createReminderDoneIntent(
            context: Context,
            reminderId: String,
            notificationId: Int,
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_REMINDER_DONE
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }

        fun createReminderDonePendingIntent(
            context: Context,
            reminderId: String,
            notificationId: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor("rem_done|$reminderId", 22),
            createReminderDoneIntent(context, reminderId, notificationId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
