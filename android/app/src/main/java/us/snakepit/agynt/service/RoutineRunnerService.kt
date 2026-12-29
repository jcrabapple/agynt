package us.snakepit.agynt.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

/**
 * Pure JVM command builder for scheduled local routines so `agy 1.6.5`
 * attaches the prompt directly to `-p=<prompt>` and keeps flags separate.
 */
object RoutineCommandBuilder {
    fun buildCommand(
        prompt: String,
        agentName: String = AgyCliContract.GUEST_AGENT_NAME,
        agyBin: String = AgyCliContract.GUEST_AGY_BIN,
    ): List<String> = listOf(
        agyBin,
        "--agent",
        agentName,
        "--dangerously-skip-permissions",
        "--output-format",
        "json",
        "--print-timeout",
        "150s",
        "-p=$prompt",
    )
}

/**
 * Short-lived dataSync foreground service that runs a scheduled local routine
 * via `agy --agent agynt --dangerously-skip-permissions --output-format json --print-timeout 150s -p=<prompt>`,
 * suppresses explicit `[SILENT]`, writes to the Inbox + notification, and reschedules.
 */
class RoutineRunnerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val routineId = intent?.getStringExtra(EXTRA_ROUTINE_ID)
        val forceRun = intent?.getBooleanExtra(EXTRA_FORCE_RUN, false) ?: false

        val notif = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = "Agynt Routine",
            subtitle = "Running scheduled check-in...",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AgyntNotifications.NOTIF_ID_ROUTINE,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(AgyntNotifications.NOTIF_ID_ROUTINE, notif)
        }

        if (routineId.isNullOrBlank()) {
            finishSelf(startId)
            return START_NOT_STICKY
        }

        serviceScope.launch {
            val app = applicationContext as? AgyntApp
            try {
                if (app == null) return@launch
                val routine = app.routineStore.getRoutine(routineId) ?: return@launch
                if (!routine.enabled && !forceRun) return@launch

                val nowIso = ConversationStore.nowIso()
                if (!forceRun && !meetsConstraints(routine.requireWifi, routine.requireCharging)) {
                    val summary = "Skipped: waiting for required Wi-Fi/charging constraint."
                    app.routineStore.recordRunResult(
                        routineId = routine.routineId,
                        runAtIso = nowIso,
                        status = "skipped_constraints",
                        summary = summary,
                        conversationId = routine.lastConversationId,
                    )
                    if (routine.enabled) RoutineScheduler.scheduleRoutine(app, routine)
                    app.onRoutineFinished?.invoke(routine.routineId, routine.title, "skipped_constraints", summary)
                    return@launch
                }

                app.syncMcpConfig()
                val res = app.runtimeManager.runProotOneShot(
                    command = RoutineCommandBuilder.buildCommand(routine.prompt),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 180_000L,
                )
                val parsed = RoutineOutputParser.parse(res.stdout)
                val doneIso = ConversationStore.nowIso()
                val terminalStatus: String
                val terminalSummary: String

                when {
                    res.timedOut -> {
                        terminalStatus = "error"
                        terminalSummary = "Routine timed out before finishing."
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                    }
                    !parsed.cliStatus.isNullOrBlank() &&
                        !parsed.cliStatus.equals("SUCCESS", ignoreCase = true) &&
                        parsed.text.isBlank() -> {
                        terminalStatus = "error"
                        terminalSummary = "Routine stopped (${parsed.cliStatus})."
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                    }
                    res.exitCode != 0 && parsed.text.isBlank() -> {
                        terminalStatus = "error"
                        terminalSummary = SecretRedactor.redact(
                            res.stderr.trim()
                                .ifBlank { res.stdout.trim() }
                                .ifBlank { "Routine exited with code ${res.exitCode}" },
                        ).take(300)
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                    }
                    parsed.isSilent -> {
                        terminalStatus = "silent"
                        terminalSummary = "No alert needed ([SILENT])."
                        app.routineStore.recordRunResult(
                            routineId = routine.routineId,
                            runAtIso = doneIso,
                            status = terminalStatus,
                            summary = terminalSummary,
                            conversationId = null,
                        )
                    }
                    parsed.isEmpty || parsed.text.isBlank() -> {
                        terminalStatus = "error"
                        terminalSummary = SecretRedactor.redact(
                            res.stderr.trim().ifBlank { "Routine finished with an empty response." },
                        ).take(300)
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                    }
                    else -> {
                        terminalStatus = "ok"
                        terminalSummary = AgyntMarkdownParser.toPlainPreview(parsed.text, 180)
                        val convId = "rconv_${UUID.randomUUID().toString().take(12)}"
                        app.conversationStore.upsertConversation(
                            ConversationRecord(
                                conversationId = convId,
                                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                                acpSessionId = parsed.conversationId,
                                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                                title = routine.title,
                                preview = AgyntMarkdownParser.toPlainPreview(parsed.text, 140),
                                status = "idle",
                                agentId = AgyCliContract.GUEST_AGENT_NAME,
                                updatedAt = doneIso,
                                createdAt = doneIso,
                            ),
                        )
                        app.conversationStore.replaceMessages(
                            convId,
                            listOf(
                                TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", routine.prompt),
                                TimelineItem.AssistantMessage("a_${UUID.randomUUID().toString().take(6)}", parsed.text),
                            ),
                        )
                        val itemId = "inbox_${UUID.randomUUID().toString().take(10)}"
                        app.routineStore.addInboxItem(
                            InboxItemRecord(
                                itemId = itemId,
                                source = InboxItemRecord.SOURCE_ROUTINE,
                                title = routine.title,
                                summaryMarkdown = parsed.text,
                                conversationId = convId,
                                isRead = false,
                                createdAt = doneIso,
                            ),
                        )
                        app.routineStore.recordRunResult(
                            routineId = routine.routineId,
                            runAtIso = doneIso,
                            status = terminalStatus,
                            summary = terminalSummary,
                            conversationId = convId,
                        )
                        AgyntNotifications.safeNotify(
                            context = app,
                            id = 20_000 + ((itemId.hashCode() and 0x7fffffff) % 50_000),
                            notification = AgyntNotifications.buildInboxNotification(
                                context = app,
                                title = routine.title,
                                body = parsed.text.take(400),
                                conversationId = convId,
                            ),
                        )
                        AgyntWidgets.refreshAll(app)
                        app.onInboxChanged?.invoke()
                    }
                }
                if (routine.enabled) RoutineScheduler.scheduleRoutine(app, routine)
                app.onRoutineFinished?.invoke(routine.routineId, routine.title, terminalStatus, terminalSummary)
            } catch (t: Throwable) {
                if (app != null) {
                    val err = SecretRedactor.redact(t.message ?: t::class.java.simpleName).take(240)
                    val title = runCatching { app.routineStore.getRoutine(routineId)?.title }.getOrNull() ?: "Routine"
                    app.routineStore.recordRunResult(
                        routineId = routineId,
                        runAtIso = ConversationStore.nowIso(),
                        status = "error",
                        summary = err,
                        conversationId = null,
                    )
                    app.onRoutineFinished?.invoke(routineId, title, "error", err)
                }
            } finally {
                finishSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun meetsConstraints(requireWifi: Boolean, requireCharging: Boolean): Boolean {
        if (requireWifi) {
            val cm = getSystemService(ConnectivityManager::class.java)
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            if (!onWifi) return false
        }
        if (requireCharging) {
            val bm = getSystemService(BatteryManager::class.java)
            if (bm?.isCharging != true) return false
        }
        return true
    }

    private fun finishSelf(startId: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROUTINE_ID = "routine_id"
        const val EXTRA_FORCE_RUN = "force_run"

        fun triggerNow(context: Context, routineId: String) {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                putExtra(EXTRA_ROUTINE_ID, routineId)
                putExtra(EXTRA_FORCE_RUN, true)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
