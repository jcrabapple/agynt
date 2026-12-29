package us.snakepit.agynt.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Lightweight `dataSync` foreground service protecting active local proot turns
 * from Android 12+ Phantom Process Killer / background freezing.
 */
class AgyntSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            AgyntNotifications.cancel(this, AgyntNotifications.NOTIF_ID_ONGOING)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Agynt"
        val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "Working on-device..."
        val needsAttention = intent?.getBooleanExtra(EXTRA_NEEDS_ATTENTION, false) ?: false
        val inlineGuard = intent?.getStringExtra(EXTRA_GUARD_REQUEST_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let { reqId ->
                InlineActionGuardPrompt(
                    requestId = reqId,
                    headline = intent.getStringExtra(EXTRA_GUARD_HEADLINE).orEmpty().ifBlank { title },
                    summary = intent.getStringExtra(EXTRA_GUARD_SUMMARY).orEmpty().ifBlank { subtitle },
                    isSensitive = intent.getBooleanExtra(EXTRA_GUARD_SENSITIVE, false),
                )
            }

        val notification = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = title,
            subtitle = subtitle,
            needsAttention = needsAttention,
            inlineGuard = inlineGuard,
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                AgyntNotifications.NOTIF_ID_ONGOING,
                notification,
                fgsType,
            )
        } catch (_: Throwable) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_OR_UPDATE = "us.snakepit.agynt.action.SESSION_KEEPALIVE"
        const val ACTION_STOP = "us.snakepit.agynt.action.SESSION_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_NEEDS_ATTENTION = "needs_attention"
        private const val EXTRA_GUARD_REQUEST_ID = "guard_request_id"
        private const val EXTRA_GUARD_HEADLINE = "guard_headline"
        private const val EXTRA_GUARD_SUMMARY = "guard_summary"
        private const val EXTRA_GUARD_SENSITIVE = "guard_sensitive"

        fun startOrUpdate(
            context: Context,
            title: String,
            subtitle: String,
            needsAttention: Boolean = false,
            inlineGuard: InlineActionGuardPrompt? = null,
        ) {
            val intent = Intent(context, AgyntSessionService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_NEEDS_ATTENTION, needsAttention)
                if (inlineGuard != null) {
                    putExtra(EXTRA_GUARD_REQUEST_ID, inlineGuard.requestId)
                    putExtra(EXTRA_GUARD_HEADLINE, inlineGuard.headline)
                    putExtra(EXTRA_GUARD_SUMMARY, inlineGuard.summary)
                    putExtra(EXTRA_GUARD_SENSITIVE, inlineGuard.isSensitive)
                }
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                // On strict background launch restrictions, skip silently.
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AgyntSessionService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.stopService(intent)
            }
            AgyntNotifications.cancel(context, AgyntNotifications.NOTIF_ID_ONGOING)
        }
    }
}
