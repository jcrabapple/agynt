package us.snakepit.agynt.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import us.snakepit.agynt.MainActivity
import us.snakepit.agynt.R
import us.snakepit.agynt.ReminderNotificationTrampolineActivity
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.runtime.SecretRedactor
import java.util.concurrent.atomic.AtomicBoolean

data class InlineActionGuardPrompt(
    val requestId: String,
    val headline: String,
    val summary: String,
    val isSensitive: Boolean,
)

data class InlineAcpPermissionPrompt(
    val conversationId: String,
    val requestId: String,
    val sessionLabel: String,
    val toolTitle: String,
    val commandPreview: String,
    val isRemoteHandoff: Boolean = false,
    val isRedacted: Boolean = false,
    val allowLease: Boolean = true,
)

object AgyntNotifications {
    const val CHANNEL_ACTIVE = "agynt_active_session"
    const val CHANNEL_ATTENTION = "agynt_attention"
    const val CHANNEL_REMINDERS = "agynt_reminders"

    // Fixed foreground-service & status notification IDs: [1_000, 1_099]
    const val NOTIF_ID_ONGOING = 1001
    const val NOTIF_ID_ROUTINE = 1002
    const val NOTIF_ID_BACKUP = 1003
    const val NOTIF_ID_BACKUP_STATUS = 1004
    const val NOTIF_ID_SESSION_STATUS = 1005
    const val NOTIF_ID_ROUTINE_STATUS = 1006

    // Strictly disjoint dynamic notification ID ranges:
    // - Action Guard:     [1_100, 1_999]
    // - ACP Approvals:    [2_000, 9_999]
    // - Routine results:  [10_000, 24_999]
    // - Routine failures: [25_000, 39_999]
    // - Ntfy / Agent:     [40_000, 79_999] (reserved for NtfyPushSubscriber & AndroidPhoneToolBackend)
    // - UnifiedPush:      [80_000, 99_999]
    // - Reminders:        [100_000, 1_099_999]
    const val ACTION_GUARD_ID_BASE = 1_100
    const val ACTION_GUARD_ID_SPAN = 900
    const val ACP_APPROVAL_ID_BASE = 2_000
    const val ACP_APPROVAL_ID_SPAN = 8_000
    const val ROUTINE_RESULT_ID_BASE = 10_000
    const val ROUTINE_RESULT_ID_SPAN = 15_000
    const val ROUTINE_FAILURE_ID_BASE = 25_000
    const val ROUTINE_FAILURE_ID_SPAN = 15_000
    const val UNIFIED_PUSH_ID_BASE = 80_000
    const val UNIFIED_PUSH_ID_SPAN = 20_000
    const val REMINDER_ID_BASE = 100_000
    const val REMINDER_ID_SPAN = 1_000_000

    private fun boundedHashOffset(key: String, span: Int): Int =
        (key.hashCode() and 0x7fffffff) % span

    fun actionGuardNotificationId(requestId: String): Int =
        ACTION_GUARD_ID_BASE + boundedHashOffset("guard|$requestId", ACTION_GUARD_ID_SPAN)

    fun acpApprovalNotificationId(conversationId: String, requestId: String): Int =
        ACP_APPROVAL_ID_BASE + boundedHashOffset("acp_perm|$conversationId|$requestId", ACP_APPROVAL_ID_SPAN)

    fun routineResultNotificationId(itemId: String): Int =
        ROUTINE_RESULT_ID_BASE + boundedHashOffset("routine_ok|$itemId", ROUTINE_RESULT_ID_SPAN)

    fun routineFailureNotificationId(routineId: String): Int =
        ROUTINE_FAILURE_ID_BASE + boundedHashOffset("routine_err|$routineId", ROUTINE_FAILURE_ID_SPAN)

    fun unifiedPushNotificationId(key: String): Int =
        UNIFIED_PUSH_ID_BASE + boundedHashOffset("up|$key", UNIFIED_PUSH_ID_SPAN)

    fun reminderNotificationId(reminderId: String): Int =
        REMINDER_ID_BASE + boundedHashOffset("agynt_rem|$reminderId", REMINDER_ID_SPAN)

    private fun buildPublicNotification(
        context: Context,
        channelId: String,
        contentText: String,
    ): Notification = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(R.drawable.ic_splash)
        .setContentTitle("Agynt")
        .setContentText(contentText)
        .build()

    private val channelsRegistered = AtomicBoolean(false)

    @Volatile
    internal var onCreateChannelForTesting: ((String) -> Unit)? = null

    @Volatile
    internal var onCancelForTesting: ((Int) -> Unit)? = null

    internal fun resetChannelsForTesting() {
        channelsRegistered.set(false)
    }

    private fun formatAcpApprovalExpandedText(
        toolTitle: String,
        commandPreview: String,
        isRedacted: Boolean = false,
    ): Pair<String, String> {
        val safeTitle = (if (isRedacted) toolTitle else SecretRedactor.redact(toolTitle))
            .trim()
            .ifBlank { "Tool permission requested" }
        val safePreview = (if (isRedacted) commandPreview else SecretRedactor.redact(commandPreview))
            .trim()
        val expanded = if (safePreview.isNotBlank() && safePreview != safeTitle) {
            "$safeTitle\n$safePreview"
        } else {
            safeTitle
        }
        return safeTitle to expanded
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (channelsRegistered.get()) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (!channelsRegistered.compareAndSet(false, true)) return
        val activeChannel = NotificationChannel(
            CHANNEL_ACTIVE,
            "Active Assistant Session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Agynt responsive while a turn is running on-device."
            setShowBadge(false)
        }
        val attentionChannel = NotificationChannel(
            CHANNEL_ATTENTION,
            "Approval Needed",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when Agynt needs approval or input."
        }
        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            "Reminders & Assistant Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Reminders and notifications posted by Agynt."
        }
        try {
            nm.createNotificationChannel(activeChannel)
            onCreateChannelForTesting?.invoke(activeChannel.id)
            nm.createNotificationChannel(attentionChannel)
            onCreateChannelForTesting?.invoke(attentionChannel.id)
            nm.createNotificationChannel(remindersChannel)
            onCreateChannelForTesting?.invoke(remindersChannel.id)
        } catch (t: Throwable) {
            channelsRegistered.set(false)
            throw t
        }
    }

    fun buildReminderNotification(
        context: Context,
        title: String,
        notes: String,
        reminderId: String? = null,
        conversationId: String? = null,
        notificationId: Int? = null,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, ReminderNotificationTrampolineActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
            if (!reminderId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_REMINDER_ID, reminderId)
            }
        }
        val reqCode = when {
            !conversationId.isNullOrBlank() -> conversationId.hashCode()
            !reminderId.isNullOrBlank() -> reminderNotificationId(reminderId)
            else -> 1
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            reqCode,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val effectiveBody = notes.ifBlank { "Agynt reminder" }
        val builder = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(effectiveBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(effectiveBody))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(contentIntent)

        if (!reminderId.isNullOrBlank()) {
            val effectiveNotifId = notificationId ?: reminderNotificationId(reminderId)
            builder.addAction(
                0,
                "Snooze 15m",
                NotificationActionReceiver.createReminderSnoozePendingIntent(
                    context = context,
                    reminderId = reminderId,
                    notificationId = effectiveNotifId,
                ),
            )
            builder.addAction(
                0,
                "Done",
                NotificationActionReceiver.createReminderDonePendingIntent(
                    context = context,
                    reminderId = reminderId,
                    notificationId = effectiveNotifId,
                ),
            )
        }
        return builder.build()
    }

    fun buildAgentNotification(
        context: Context,
        title: String,
        body: String,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            2,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
    }

    fun buildInboxNotification(
        context: Context,
        title: String,
        body: String,
        conversationId: String? = null,
        itemId: String? = null,
        notificationId: Int? = null,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            } else {
                putExtra(MainActivity.EXTRA_LAUNCH_ACTION, MainActivity.LAUNCH_ACTION_INBOX)
            }
        }
        val effectiveNotifId = notificationId
            ?: itemId?.takeIf { it.isNotBlank() }?.let { routineResultNotificationId(it) }
            ?: conversationId?.takeIf { it.isNotBlank() }?.let { routineResultNotificationId(it) }
            ?: NOTIF_ID_ROUTINE_STATUS
        val reqCode = conversationId?.hashCode() ?: itemId?.hashCode() ?: 3
        val contentIntent = PendingIntent.getActivity(
            context,
            reqCode,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_INLINE_REPLY)
            .setLabel("Reply...")
            .build()
        val replyAction = NotificationCompat.Action.Builder(
            0,
            "Reply",
            NotificationActionReceiver.createInboxReplyPendingIntent(
                context = context,
                itemId = itemId,
                conversationId = conversationId,
                title = title,
                notificationId = effectiveNotifId,
            ),
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val markReadAction = NotificationCompat.Action.Builder(
            0,
            "Mark read",
            NotificationActionReceiver.createInboxMarkReadPendingIntent(
                context = context,
                itemId = itemId,
                notificationId = effectiveNotifId,
            ),
        ).build()

        return NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicNotification(
                    context = context,
                    channelId = CHANNEL_REMINDERS,
                    contentText = "New inbox update",
                ),
            )
            .setContentIntent(contentIntent)
            .addAction(replyAction)
            .addAction(markReadAction)
            .build()
    }

    fun buildInboxReplyConfirmationNotification(
        context: Context,
        title: String,
        confirmationText: String,
        conversationId: String? = null,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            } else {
                putExtra(MainActivity.EXTRA_LAUNCH_ACTION, MainActivity.LAUNCH_ACTION_INBOX)
            }
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            conversationId?.hashCode() ?: 4,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(confirmationText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(confirmationText))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicNotification(
                    context = context,
                    channelId = CHANNEL_REMINDERS,
                    contentText = "Reply updated",
                ),
            )
            .setContentIntent(contentIntent)
            .build()
    }

    fun buildAcpApprovalNotification(
        context: Context,
        prompt: InlineAcpPermissionPrompt,
        notificationId: Int = acpApprovalNotificationId(prompt.conversationId, prompt.requestId),
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (prompt.conversationId.isNotBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, prompt.conversationId)
            }
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            notificationId,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val safeLabel = prompt.sessionLabel.trim().ifBlank { "Agynt" }
        val notifTitle = if (safeLabel.endsWith("needs approval", ignoreCase = true)) {
            safeLabel
        } else {
            "$safeLabel needs approval"
        }
        val (safeToolTitle, expandedText) = formatAcpApprovalExpandedText(
            toolTitle = prompt.toolTitle,
            commandPreview = prompt.commandPreview,
            isRedacted = prompt.isRedacted,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(notifTitle)
            .setContentText(safeToolTitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicNotification(
                    context = context,
                    channelId = CHANNEL_ATTENTION,
                    contentText = "Approval needed",
                ),
            )
            .setContentIntent(contentIntent)
            .addAction(
                0,
                "Deny",
                NotificationActionReceiver.createAcpApprovalPendingIntent(
                    context = context,
                    conversationId = prompt.conversationId,
                    requestId = prompt.requestId,
                    decision = PermissionDecision.DENY,
                    isRemoteHandoff = prompt.isRemoteHandoff,
                    notificationId = notificationId,
                    requestCodeOffset = 1,
                ),
            )
        if (prompt.allowLease) {
            builder.addAction(
                0,
                "Trust 24h",
                NotificationActionReceiver.createAcpApprovalPendingIntent(
                    context = context,
                    conversationId = prompt.conversationId,
                    requestId = prompt.requestId,
                    decision = PermissionDecision.ALLOW_ALWAYS,
                    isRemoteHandoff = prompt.isRemoteHandoff,
                    notificationId = notificationId,
                    requestCodeOffset = 2,
                ),
            )
        }
        builder.addAction(
            0,
            "Allow once",
            NotificationActionReceiver.createAcpApprovalPendingIntent(
                context = context,
                conversationId = prompt.conversationId,
                requestId = prompt.requestId,
                decision = PermissionDecision.ALLOW_ONCE,
                isRemoteHandoff = prompt.isRemoteHandoff,
                notificationId = notificationId,
                requestCodeOffset = 3,
            ),
        )
        return builder.build()
    }

    fun buildOngoingNotification(
        context: Context,
        title: String,
        subtitle: String,
        needsAttention: Boolean = false,
        inlineGuard: InlineActionGuardPrompt? = null,
        inlineAcpPermission: InlineAcpPermissionPrompt? = null,
        conversationId: String? = null,
        showStopAction: Boolean = false,
        stopPendingIntent: PendingIntent? = null,
    ): Notification {
        ensureChannels(context)
        val effectiveConvId = conversationId?.takeIf { it.isNotBlank() }
            ?: inlineAcpPermission?.conversationId?.takeIf { it.isNotBlank() }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!effectiveConvId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, effectiveConvId)
            }
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hasInlineApproval = inlineGuard != null || inlineAcpPermission != null
        val channelId = if (needsAttention || hasInlineApproval) CHANNEL_ATTENTION else CHANNEL_ACTIVE
        val acpFormatted = if (inlineGuard == null && inlineAcpPermission != null) {
            formatAcpApprovalExpandedText(
                toolTitle = inlineAcpPermission.toolTitle,
                commandPreview = inlineAcpPermission.commandPreview,
                isRedacted = inlineAcpPermission.isRedacted,
            )
        } else {
            null
        }
        val effectiveTitle = when {
            inlineGuard != null -> inlineGuard.headline.takeIf { it.isNotBlank() } ?: title
            inlineAcpPermission != null -> {
                val label = inlineAcpPermission.sessionLabel.trim().ifBlank { title.ifBlank { "Agynt" } }
                if (label.endsWith("needs approval", ignoreCase = true)) label else "$label needs approval"
            }
            else -> title
        }
        val effectiveBody = when {
            inlineGuard != null -> inlineGuard.summary.takeIf { it.isNotBlank() } ?: subtitle
            acpFormatted != null -> acpFormatted.first
            else -> subtitle
        }
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(effectiveTitle)
            .setContentText(effectiveBody)
            .setOngoing(true)
            .setOnlyAlertOnce(!needsAttention && !hasInlineApproval)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)

        if (inlineGuard != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(effectiveBody))
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(
                buildPublicNotification(
                    context = context,
                    channelId = channelId,
                    contentText = "Approval needed",
                ),
            )
            builder.addAction(
                0,
                "Deny",
                ActionGuardNotificationReceiver.createPendingIntent(
                    context = context,
                    requestId = inlineGuard.requestId,
                    decision = ActionGuardDecision.DENY,
                    requestCodeOffset = 1,
                ),
            )
            if (!inlineGuard.isSensitive) {
                builder.addAction(
                    0,
                    "Trust 24h",
                    ActionGuardNotificationReceiver.createPendingIntent(
                        context = context,
                        requestId = inlineGuard.requestId,
                        decision = ActionGuardDecision.ALLOW_ALWAYS,
                        requestCodeOffset = 2,
                    ),
                )
            }
            builder.addAction(
                0,
                "Allow once",
                ActionGuardNotificationReceiver.createPendingIntent(
                    context = context,
                    requestId = inlineGuard.requestId,
                    decision = ActionGuardDecision.ALLOW_ONCE,
                    requestCodeOffset = 3,
                ),
            )
        } else if (inlineAcpPermission != null && acpFormatted != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(acpFormatted.second))
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(
                buildPublicNotification(
                    context = context,
                    channelId = channelId,
                    contentText = "Approval needed",
                ),
            )
            builder.addAction(
                0,
                "Deny",
                NotificationActionReceiver.createAcpApprovalPendingIntent(
                    context = context,
                    conversationId = inlineAcpPermission.conversationId,
                    requestId = inlineAcpPermission.requestId,
                    decision = PermissionDecision.DENY,
                    isRemoteHandoff = inlineAcpPermission.isRemoteHandoff,
                    notificationId = NOTIF_ID_ONGOING,
                    requestCodeOffset = 1,
                ),
            )
            if (inlineAcpPermission.allowLease) {
                builder.addAction(
                    0,
                    "Trust 24h",
                    NotificationActionReceiver.createAcpApprovalPendingIntent(
                        context = context,
                        conversationId = inlineAcpPermission.conversationId,
                        requestId = inlineAcpPermission.requestId,
                        decision = PermissionDecision.ALLOW_ALWAYS,
                        isRemoteHandoff = inlineAcpPermission.isRemoteHandoff,
                        notificationId = NOTIF_ID_ONGOING,
                        requestCodeOffset = 2,
                    ),
                )
            }
            builder.addAction(
                0,
                "Allow once",
                NotificationActionReceiver.createAcpApprovalPendingIntent(
                    context = context,
                    conversationId = inlineAcpPermission.conversationId,
                    requestId = inlineAcpPermission.requestId,
                    decision = PermissionDecision.ALLOW_ONCE,
                    isRemoteHandoff = inlineAcpPermission.isRemoteHandoff,
                    notificationId = NOTIF_ID_ONGOING,
                    requestCodeOffset = 3,
                ),
            )
        } else if (stopPendingIntent != null) {
            builder.addAction(0, "Stop", stopPendingIntent)
        } else if (showStopAction) {
            val stopIntent = Intent(context, AgyntSessionService::class.java).apply {
                action = AgyntSessionService.ACTION_STOP
            }
            val sessionStopPi = PendingIntent.getService(
                context,
                STOP_ACTION_REQUEST_CODE,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Stop", sessionStopPi)
        }
        return builder.build()
    }

    private const val STOP_ACTION_REQUEST_CODE = 1009

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun safeNotify(context: Context, id: Int, notification: Notification): Boolean {
        if (!hasNotificationPermission(context)) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return try {
            nm.notify(id, notification)
            if (id == NOTIF_ID_ONGOING) {
                AgyntSessionService.markOngoingNotificationActive(true)
            }
            true
        } catch (_: SecurityException) {
            // Permission revoked concurrently.
            false
        }
    }

    fun cancel(context: Context, id: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(id)
        if (id == NOTIF_ID_ONGOING) {
            AgyntSessionService.markOngoingNotificationActive(false)
        }
        onCancelForTesting?.invoke(id)
    }
}
