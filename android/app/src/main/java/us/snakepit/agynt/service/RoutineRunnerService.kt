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
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshShellEscaper
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.UUID

/**
 * Pure JVM command builder for scheduled local and remote SSH routines so `agy 1.6.5`
 * attaches the prompt directly to `-p=<prompt>` and keeps flags separate.
 */
object RoutineCommandBuilder {
    const val SILENT_NEWS_INSTRUCTION =
        "If there is nothing notable or new to report, reply with exactly [SILENT]."

    fun buildEffectivePrompt(
        prompt: String,
        silentUnlessNotable: Boolean,
    ): String {
        val trimmed = prompt.trim()
        if (!silentUnlessNotable) return trimmed
        if (trimmed.contains("[SILENT]", ignoreCase = true)) return trimmed
        return "$trimmed\n\n$SILENT_NEWS_INSTRUCTION"
    }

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

    fun buildRemoteShellCommand(
        agyBinPath: String,
        workspacePath: String,
        prompt: String,
        agentName: String? = null,
    ): String {
        val cleanBin = agyBinPath.trim().ifEmpty { "agy" }
        val agyCmd = if (cleanBin.startsWith("~/")) {
            SshShellEscaper.quoteRemotePath(cleanBin)
        } else {
            SshShellEscaper.quote(cleanBin)
        }
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val agentFlag = agentName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            "${SshShellEscaper.quote("--agent=$it")} "
        }.orEmpty()
        return buildString {
            append(SshClientManager.REMOTE_PATH_EXPORT)
            append("cd -- ")
            append(cwdQuoted)
            append(" && ")
            append(agyCmd)
            append(" ")
            append(agentFlag)
            append("--dangerously-skip-permissions --output-format json --print-timeout 150s ")
            append(SshShellEscaper.quote("-p=$prompt"))
        }
    }
}

private data class RoutineExecOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val conversationMode: String,
    val hostId: String?,
    val projectId: String?,
    val workspacePath: String,
    val agentId: String?,
)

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
            var loadedRoutine: RoutineRecord? = null
            try {
                if (app == null) return@launch
                val routine = app.routineStore.getRoutine(routineId) ?: return@launch
                loadedRoutine = routine
                if (!routine.enabled && !forceRun) return@launch

                updateForegroundTitle(routine.title)

                val nowIso = ConversationStore.nowIso()
                if (!forceRun && !meetsConstraints(routine.requireWifi, routine.requireCharging)) {
                    val summary = "Skipped: waiting for required Wi-Fi/charging constraint."
                    app.routineStore.recordRunResult(
                        routineId = routine.routineId,
                        runAtIso = nowIso,
                        status = "skipped_constraints",
                        summary = summary,
                        conversationId = null,
                    )
                    if (routine.enabled) RoutineScheduler.scheduleRoutine(app, routine)
                    app.onRoutineFinished?.invoke(routine.routineId, routine.title, "skipped_constraints", summary)
                    return@launch
                }

                val effectivePrompt = RoutineCommandBuilder.buildEffectivePrompt(
                    prompt = routine.prompt,
                    silentUnlessNotable = routine.silentUnlessNotable,
                )
                val execOutput = executeRoutine(app, routine, effectivePrompt)
                val parsed = RoutineOutputParser.parse(execOutput.stdout)
                val doneIso = ConversationStore.nowIso()
                val terminalStatus: String
                val terminalSummary: String

                when {
                    execOutput.timedOut -> {
                        terminalStatus = "error"
                        terminalSummary = "Routine timed out before finishing."
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                        notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                    }
                    !parsed.cliStatus.isNullOrBlank() &&
                        !parsed.cliStatus.equals("SUCCESS", ignoreCase = true) &&
                        parsed.text.isBlank() -> {
                        terminalStatus = "error"
                        terminalSummary = "Routine stopped (${parsed.cliStatus})."
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                        notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                    }
                    execOutput.exitCode != 0 && parsed.text.isBlank() -> {
                        terminalStatus = "error"
                        terminalSummary = SecretRedactor.redact(
                            execOutput.stderr.trim()
                                .ifBlank { execOutput.stdout.trim() }
                                .ifBlank { "Routine exited with code ${execOutput.exitCode}" },
                        ).take(300)
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                        notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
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
                            execOutput.stderr.trim().ifBlank { "Routine finished with an empty response." },
                        ).take(300)
                        app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                        notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                    }
                    else -> {
                        terminalStatus = "ok"
                        terminalSummary = AgyntMarkdownParser.toPlainPreview(parsed.text, 180)
                        val convId = "rconv_${UUID.randomUUID().toString().take(12)}"
                        app.conversationStore.upsertConversation(
                            ConversationRecord(
                                conversationId = convId,
                                mode = execOutput.conversationMode,
                                hostId = execOutput.hostId,
                                projectId = execOutput.projectId,
                                acpSessionId = parsed.conversationId,
                                workspacePath = execOutput.workspacePath,
                                title = routine.title,
                                preview = AgyntMarkdownParser.toPlainPreview(parsed.text, 140),
                                status = "idle",
                                agentId = execOutput.agentId,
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
                                body = AgyntMarkdownParser.toPlainPreview(parsed.text, 400),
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
                    val currentRoutine = loadedRoutine ?: runCatching { app.routineStore.getRoutine(routineId) }.getOrNull()
                    val title = currentRoutine?.title ?: "Routine"
                    app.routineStore.recordRunResult(
                        routineId = routineId,
                        runAtIso = ConversationStore.nowIso(),
                        status = "error",
                        summary = err,
                        conversationId = null,
                    )
                    notifyRoutineFailure(app, routineId, title, err)
                    if (currentRoutine?.enabled == true) {
                        RoutineScheduler.scheduleRoutine(app, currentRoutine)
                    }
                    app.onRoutineFinished?.invoke(routineId, title, "error", err)
                }
            } finally {
                finishSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun updateForegroundTitle(routineTitle: String) {
        val displayTitle = routineTitle.ifBlank { "Agynt Routine" }
        val updatedNotif = AgyntNotifications.buildOngoingNotification(
            context = this,
            title = displayTitle,
            subtitle = "Running scheduled check-in...",
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    AgyntNotifications.NOTIF_ID_ROUTINE,
                    updatedNotif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(AgyntNotifications.NOTIF_ID_ROUTINE, updatedNotif)
            }
        }
    }

    private fun notifyRoutineFailure(
        app: AgyntApp,
        routineId: String,
        routineTitle: String,
        summary: String,
    ) {
        val safeTitle = routineTitle.ifBlank { "Routine" }
        val safeBody = SecretRedactor.redact(summary).ifBlank { "Routine failed." }.take(300)
        AgyntNotifications.safeNotify(
            context = app,
            id = failureNotificationId(routineId),
            notification = AgyntNotifications.buildInboxNotification(
                context = app,
                title = "$safeTitle failed",
                body = safeBody,
                conversationId = null,
            ),
        )
    }

    private suspend fun executeRoutine(
        app: AgyntApp,
        routine: RoutineRecord,
        effectivePrompt: String,
    ): RoutineExecOutput {
        if (routine.targetMode == ConversationRecord.MODE_PROJECT_SSH) {
            val projectId = routine.projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("Remote SSH routine has no pinned project configured.")
            val project = app.remoteHostStore.getProject(projectId)
                ?: throw IllegalStateException("Pinned SSH project was deleted or not found.")
            val hostId = project.hostId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("Pinned project \"${project.label}\" is missing its SSH host.")
            val host = app.remoteHostStore.getHost(hostId)
                ?: throw IllegalStateException("Remote SSH host for \"${project.label}\" was deleted or not found.")
            val auth = loadAuthForHost(app, host)
                ?: throw IllegalStateException("SSH key not found in vault for host \"${host.label}\".")

            val remoteCmd = RoutineCommandBuilder.buildRemoteShellCommand(
                agyBinPath = host.agyBinPath,
                workspacePath = project.workspacePath,
                prompt = effectivePrompt,
                agentName = project.defaultAgent,
            )
            val (session, _) = app.sshClientManager.openSession(
                host = host,
                auth = auth,
                acceptUnknownFingerprint = null,
            )
            val sshRes = try {
                app.sshClientManager.execOnSession(session, remoteCmd, timeoutMs = 180_000L)
            } finally {
                runCatching { session.disconnect() }
            }
            return RoutineExecOutput(
                exitCode = sshRes.exitCode,
                stdout = sshRes.stdout,
                stderr = sshRes.stderr,
                timedOut = sshRes.timedOut,
                conversationMode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = host.hostId,
                projectId = project.projectId,
                workspacePath = project.workspacePath,
                agentId = project.defaultAgent,
            )
        }

        app.syncMcpConfig()
        val res = app.runtimeManager.runProotOneShot(
            command = RoutineCommandBuilder.buildCommand(effectivePrompt),
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            timeoutMs = 180_000L,
        )
        return RoutineExecOutput(
            exitCode = res.exitCode,
            stdout = res.stdout,
            stderr = res.stderr,
            timedOut = res.timedOut,
            conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            hostId = null,
            projectId = null,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            agentId = AgyCliContract.GUEST_AGENT_NAME,
        )
    }

    private fun loadAuthForHost(app: AgyntApp, host: RemoteHostRecord): SshAuthConfig? {
        if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) {
            return SshAuthConfig.TailscaleSsh
        }
        val ref = host.vaultKeyRef ?: return null
        val cred = app.sshKeyVault.loadKey(ref) ?: return null
        return SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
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

        internal fun failureNotificationId(routineId: String): Int =
            20_000 + (("routine_err_$routineId").hashCode() and 0x7fffffff) % 50_000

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
