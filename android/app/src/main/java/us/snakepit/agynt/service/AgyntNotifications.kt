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
import androidx.core.content.ContextCompat
import us.snakepit.agynt.MainActivity
import us.snakepit.agynt.R
import us.snakepit.agynt.mcp.ActionGuardDecision

data class InlineActionGuardPrompt(
    val requestId: String,
    val headline: String,
    val summary: String,
    val isSensitive: Boolean,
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
    // - Routine results:  [10_000, 24_999]
    // - Routine failures: [25_000, 39_999]
    // - Ntfy / Agent:     [40_000, 79_999] (reserved for NtfyPushSubscriber & AndroidPhoneToolBackend)
    // - UnifiedPush:      [80_000, 99_999]
    // - Reminders:        [100_000, 1_099_999]
    const val ACTION_GUARD_ID_BASE = 1_100
    const val ACTION_GUARD_ID_SPAN = 900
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

    fun routineResultNotificationId(itemId: String): Int =
        ROUTINE_RESULT_ID_BASE + boundedHashOffset("routine_ok|$itemId", ROUTINE_RESULT_ID_SPAN)

    fun routineFailureNotificationId(routineId: String): Int =
        ROUTINE_FAILURE_ID_BASE + boundedHashOffset("routine_err|$routineId", ROUTINE_FAILURE_ID_SPAN)

    fun unifiedPushNotificationId(key: String): Int =
        UNIFIED_PUSH_ID_BASE + boundedHashOffset("up|$key", UNIFIED_PUSH_ID_SPAN)

    fun reminderNotificationId(reminderId: String): Int =
        REMINDER_ID_BASE + boundedHashOffset("agynt_rem|$reminderId", REMINDER_ID_SPAN)

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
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
        nm.createNotificationChannel(activeChannel)
        nm.createNotificationChannel(attentionChannel)
        nm.createNotificationChannel(remindersChannel)
    }

    fun buildReminderNotification(
        context: Context,
        title: String,
        notes: String,
        reminderId: String? = null,
        conversationId: String? = null,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
            if (!reminderId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_REMINDER_ID, reminderId)
            }
            if (title.isNotBlank()) {
                putExtra(MainActivity.EXTRA_REMINDER_TITLE, title)
            }
            if (notes.isNotBlank()) {
                putExtra(MainActivity.EXTRA_REMINDER_NOTES, notes)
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
        val displayBody = notes.ifBlank { "Agynt reminder" }
        return NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(displayBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(displayBody))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(contentIntent)
            .build()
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
        val reqCode = conversationId?.hashCode() ?: 3
        val contentIntent = PendingIntent.getActivity(
            context,
            reqCode,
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

    fun buildOngoingNotification(
        context: Context,
        title: String,
        subtitle: String,
        needsAttention: Boolean = false,
        inlineGuard: InlineActionGuardPrompt? = null,
        conversationId: String? = null,
        showStopAction: Boolean = false,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val channelId = if (needsAttention || inlineGuard != null) CHANNEL_ATTENTION else CHANNEL_ACTIVE
        val effectiveTitle = inlineGuard?.headline?.takeIf { it.isNotBlank() } ?: title
        val effectiveBody = inlineGuard?.summary?.takeIf { it.isNotBlank() } ?: subtitle
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(effectiveTitle)
            .setContentText(effectiveBody)
            .setOngoing(true)
            .setOnlyAlertOnce(!needsAttention && inlineGuard == null)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)

        if (inlineGuard != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(effectiveBody))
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
                    "Always",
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
        } else if (showStopAction) {
            val stopIntent = Intent(context, AgyntSessionService::class.java).apply {
                action = AgyntSessionService.ACTION_STOP
            }
            val stopPendingIntent = PendingIntent.getService(
                context,
                STOP_ACTION_REQUEST_CODE,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Stop", stopPendingIntent)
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
            true
        } catch (_: SecurityException) {
            // Permission revoked concurrently.
            false
        }
    }

    fun cancel(context: Context, id: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(id)
    }
}
