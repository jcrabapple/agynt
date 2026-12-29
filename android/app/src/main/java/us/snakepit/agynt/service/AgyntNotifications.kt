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

object AgyntNotifications {
    const val CHANNEL_ACTIVE = "agynt_active_session"
    const val CHANNEL_ATTENTION = "agynt_attention"
    const val NOTIF_ID_ONGOING = 1001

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
        nm.createNotificationChannel(activeChannel)
        nm.createNotificationChannel(attentionChannel)
    }

    fun buildOngoingNotification(
        context: Context,
        title: String,
        subtitle: String,
        needsAttention: Boolean = false,
    ): Notification {
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val channelId = if (needsAttention) CHANNEL_ATTENTION else CHANNEL_ACTIVE
        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_splash)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(!needsAttention)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)
            .build()
    }

    fun safeNotify(context: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            nm.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently.
        }
    }

    fun cancel(context: Context, id: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(id)
    }
}
