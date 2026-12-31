package us.snakepit.agynt.service

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

class RoutineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FIRE_ROUTINE) return
        val routineId = intent.getStringExtra(EXTRA_ROUTINE_ID)?.takeIf { it.isNotBlank() } ?: return
        val app = context.applicationContext as? AgyntApp
        if (app == null) {
            RoutineRunnerService.start(context, routineId, forceRun = false)
            return
        }

        goAsyncOn(app.appScope) {
            val routine = app.routineStore.getRoutine(routineId)
            if (routine != null) {
                if (!routine.enabled) {
                    RoutineScheduler.cancelRoutine(app, routineId)
                    return@goAsyncOn
                }
                // Arm the next occurrence BEFORE starting the FGS so a blocked FGS launch
                // or mid-run process kill never permanently strands this routine.
                RoutineScheduler.scheduleNextAfterFire(app, routine)
            }

            val startError = RoutineRunnerService.start(app, routineId, forceRun = false)
            if (startError != null) {
                val isFgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    startError is ForegroundServiceStartNotAllowedException
                val title = routine?.title?.ifBlank { null } ?: "Routine"
                val detail = SecretRedactor.redact(
                    startError.message ?: startError::class.java.simpleName,
                ).take(200)
                runCatching {
                    Log.e(
                        TAG,
                        "Routine $routineId could not start foreground service " +
                            "(fgsBlocked=$isFgsBlocked): $detail",
                        startError,
                    )
                }
                val summary = if (isFgsBlocked) {
                    "Android blocked the background routine service. Grant \"Alarms & reminders\" exact-alarm access or run \"$title\" manually."
                } else {
                    "Could not start routine service ($detail). Next occurrence remains scheduled."
                }
                app.routineStore.recordRunResult(
                    routineId = routineId,
                    runAtIso = ConversationStore.nowIso(),
                    status = if (isFgsBlocked) "fgs_blocked" else "error",
                    summary = summary,
                    conversationId = null,
                )
                val itemId = "routine_fgs_${UUID.randomUUID().toString().take(8)}"
                app.routineStore.addInboxItem(
                    InboxItemRecord(
                        itemId = itemId,
                        source = InboxItemRecord.SOURCE_ROUTINE,
                        title = "$title blocked in background",
                        summaryMarkdown = summary,
                        conversationId = null,
                        isRead = false,
                        createdAt = ConversationStore.nowIso(),
                    ),
                )
                val notifId = AgyntNotifications.routineFailureNotificationId(routineId)
                AgyntNotifications.safeNotify(
                    context = app,
                    id = notifId,
                    notification = AgyntNotifications.buildInboxNotification(
                        context = app,
                        title = "$title blocked in background",
                        body = summary,
                        conversationId = null,
                        itemId = itemId,
                        notificationId = notifId,
                    ),
                )
                AgyntWidgets.refreshAll(app)
                app.onInboxChanged?.invoke()
                app.onRoutineFinished?.invoke(routineId, title, "error", summary)
            }
        }
    }

    companion object {
        private const val TAG = "RoutineReceiver"
        const val ACTION_FIRE_ROUTINE = "us.snakepit.agynt.action.FIRE_ROUTINE"
        const val EXTRA_ROUTINE_ID = "routine_id"
    }
}
