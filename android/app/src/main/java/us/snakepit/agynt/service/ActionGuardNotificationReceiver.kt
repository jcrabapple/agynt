package us.snakepit.agynt.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.mcp.ActionGuardDecision

/**
 * Resolves a pending Action Guard request directly from inline notification actions
 * without foregrounding MainActivity.
 */
class ActionGuardNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_RESOLVE_GUARD) return
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() } ?: return
        val rawDecision = intent.getStringExtra(EXTRA_DECISION)?.takeIf { it.isNotBlank() } ?: return
        val decision = runCatching { ActionGuardDecision.valueOf(rawDecision) }.getOrNull() ?: return
        val app = context.applicationContext as? AgyntApp ?: return
        app.actionGuardBroker.resolve(requestId, decision)
    }

    companion object {
        const val ACTION_RESOLVE_GUARD = "us.snakepit.agynt.action.RESOLVE_ACTION_GUARD"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_DECISION = "decision"

        fun createIntent(
            context: Context,
            requestId: String,
            decision: ActionGuardDecision,
        ): Intent = Intent(context, ActionGuardNotificationReceiver::class.java).apply {
            action = ACTION_RESOLVE_GUARD
            putExtra(EXTRA_REQUEST_ID, requestId)
            putExtra(EXTRA_DECISION, decision.name)
        }

        fun createPendingIntent(
            context: Context,
            requestId: String,
            decision: ActionGuardDecision,
            requestCodeOffset: Int,
        ): PendingIntent {
            val reqCode = (requestId.hashCode() and 0x0FFFFFFF) xor (requestCodeOffset shl 20)
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                createIntent(context, requestId, decision),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
