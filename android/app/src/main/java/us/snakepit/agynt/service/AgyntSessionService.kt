package us.snakepit.agynt.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import us.snakepit.agynt.AgyntApp

/**
 * Lightweight `dataSync` foreground service protecting active local proot turns
 * from Android 12+ Phantom Process Killer / background freezing.
 */
class AgyntSessionService : Service() {

    @Volatile
    private var latestStartId: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            (applicationContext as? AgyntApp)?.let { app ->
                app.isSessionActive = false
                runCatching { app.remoteOrchestrationCoordinator.onSessionServiceTimeout() }
                runCatching { app.onStopActiveSession?.invoke() }
            }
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
        val conversationId = intent?.getStringExtra(EXTRA_CONVERSATION_ID)

        val notification = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = title,
            subtitle = subtitle,
            needsAttention = needsAttention,
            inlineGuard = inlineGuard,
            conversationId = conversationId,
            showStopAction = true,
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
            isRunning = true
        } catch (t: Throwable) {
            runCatching {
                Log.w(TAG, "AgyntSessionService startForeground failed (${t::class.java.simpleName})")
            }
            isRunning = false
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId, fgsType = null)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId, fgsType = fgsType)
    }

    private fun handleTimeout(startId: Int, fgsType: Int?) {
        runCatching {
            Log.w(TAG, "AgyntSessionService onTimeout startId=$startId fgsType=$fgsType")
        }
        isRunning = false
        (applicationContext as? AgyntApp)?.let { app ->
            app.isSessionActive = false
            runCatching { app.remoteOrchestrationCoordinator.onSessionServiceTimeout() }
            runCatching { app.onStopActiveSession?.invoke() }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        AgyntNotifications.cancel(this, AgyntNotifications.NOTIF_ID_ONGOING)
        AgyntNotifications.safeNotify(
            context = this,
            id = AgyntNotifications.NOTIF_ID_SESSION_STATUS,
            notification = AgyntNotifications.buildAgentNotification(
                context = this,
                title = "Agynt session paused",
                body = "Background session time limit reached. Reopen Agynt to continue.",
            ),
        )
        stopSelf(startId)
        if (latestStartId > startId) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        isRunning = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AgyntSessionService"
        const val ACTION_START_OR_UPDATE = "us.snakepit.agynt.action.SESSION_KEEPALIVE"
        const val ACTION_STOP = "us.snakepit.agynt.action.SESSION_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_NEEDS_ATTENTION = "needs_attention"
        private const val EXTRA_GUARD_REQUEST_ID = "guard_request_id"
        private const val EXTRA_GUARD_HEADLINE = "guard_headline"
        private const val EXTRA_GUARD_SUMMARY = "guard_summary"
        private const val EXTRA_GUARD_SENSITIVE = "guard_sensitive"
        private const val EXTRA_CONVERSATION_ID = "conversation_id"

        @Volatile
        var isRunning: Boolean = false
            internal set

        fun startOrUpdate(
            context: Context,
            title: String,
            subtitle: String,
            needsAttention: Boolean = false,
            inlineGuard: InlineActionGuardPrompt? = null,
            conversationId: String? = null,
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
                if (!conversationId.isNullOrBlank()) {
                    putExtra(EXTRA_CONVERSATION_ID, conversationId)
                }
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                // On strict background launch restrictions, skip silently.
            }
        }

        fun stop(context: Context) {
            isRunning = false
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
