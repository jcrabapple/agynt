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
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import java.util.concurrent.atomic.AtomicBoolean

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

internal data class RoutineExecOutput(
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
 * Short-lived dataSync foreground service that runs scheduled local and remote routines,
 * suppresses explicit `[SILENT]`, writes to the Inbox + notification, and preserves schedules.
 */
class RoutineRunnerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val activeRuns = LinkedHashMap<Int, String>()
    private val activeRoutineIds = LinkedHashMap<Int, String>()
    private val activeJobs = LinkedHashMap<Int, Job>()
    private var latestStartId: Int = 0
    private val timedOut = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val routineId = intent?.getStringExtra(EXTRA_ROUTINE_ID)
        val forceRun = intent?.getBooleanExtra(EXTRA_FORCE_RUN, false) ?: false

        val titlesSnapshot: List<String>
        synchronized(stateLock) {
            if (activeRuns.isEmpty()) {
                timedOut.set(false)
            }
            latestStartId = startId
            activeRuns[startId] = "Agynt Routine"
            if (!routineId.isNullOrBlank()) {
                activeRoutineIds[startId] = routineId
            }
            titlesSnapshot = activeRuns.values.toList()
        }

        val notif = buildForegroundNotification(titlesSnapshot)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                AgyntNotifications.NOTIF_ID_ROUTINE,
                notif,
                fgsType,
            )
        } catch (t: Throwable) {
            runCatching {
                Log.e(TAG, "RoutineRunnerService startForeground failed (${t::class.java.simpleName})", t)
            }
            finishRun(startId)
            return START_NOT_STICKY
        }

        if (routineId.isNullOrBlank()) {
            finishRun(startId)
            return START_NOT_STICKY
        }

        val job = serviceScope.launch {
            val app = applicationContext as? AgyntApp
            var loadedRoutine: RoutineRecord? = null
            var resultRecorded = false
            try {
                if (app == null) return@launch
                val routine = app.routineStore.getRoutine(routineId) ?: return@launch
                loadedRoutine = routine
                if (!routine.enabled && !forceRun) {
                    RoutineScheduler.cancelRoutine(app, routineId)
                    return@launch
                }

                // Ensure the next occurrence is armed BEFORE executing so process death or
                // FGS timeout never loses future scheduled runs.
                if (routine.enabled) {
                    RoutineScheduler.scheduleNextAfterFire(app, routine)
                }

                synchronized(stateLock) {
                    if (activeRuns.containsKey(startId) && !timedOut.get()) {
                        activeRuns[startId] = routine.title.ifBlank { "Agynt Routine" }
                        updateForegroundNotificationLocked(activeRuns.values.toList())
                    }
                }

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
                    resultRecorded = true
                    app.onRoutineFinished?.invoke(routine.routineId, routine.title, "skipped_constraints", summary)
                    return@launch
                }

                val effectivePrompt = RoutineCommandBuilder.buildEffectivePrompt(
                    prompt = routine.prompt,
                    silentUnlessNotable = routine.silentUnlessNotable,
                )
                val execOutput = executeRoutineOverride?.invoke(app, routine, effectivePrompt)
                    ?: executeRoutine(app, routine, effectivePrompt)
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
                            id = AgyntNotifications.routineResultNotificationId(itemId),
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
                resultRecorded = true
                app.onRoutineFinished?.invoke(routine.routineId, routine.title, terminalStatus, terminalSummary)
            } catch (ce: CancellationException) {
                if (timedOut.get() && app != null && !resultRecorded) {
                    val title = loadedRoutine?.title ?: "Routine"
                    val summary = "Routine stopped: foreground service time limit reached."
                    runCatching {
                        app.routineStore.recordRunResult(
                            routineId = routineId,
                            runAtIso = ConversationStore.nowIso(),
                            status = "timeout",
                            summary = summary,
                            conversationId = null,
                        )
                    }
                    app.onRoutineFinished?.invoke(routineId, title, "timeout", summary)
                }
                throw ce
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
                        RoutineScheduler.scheduleNextAfterFire(app, currentRoutine)
                    }
                    app.onRoutineFinished?.invoke(routineId, title, "error", err)
                }
            } finally {
                finishRun(startId)
            }
        }
        synchronized(stateLock) {
            if (activeRuns.containsKey(startId)) {
                activeJobs[startId] = job
            }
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
        if (!timedOut.compareAndSet(false, true)) {
            stopSelf(startId)
            return
        }
        runCatching {
            Log.w(TAG, "RoutineRunnerService onTimeout startId=$startId fgsType=$fgsType")
        }
        val jobsToCancel: List<Job>
        val lastId: Int
        synchronized(stateLock) {
            jobsToCancel = activeJobs.values.toList()
            activeJobs.clear()
            activeRuns.clear()
            activeRoutineIds.clear()
            lastId = latestStartId
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        jobsToCancel.forEach { it.cancel(CancellationException("FGS dataSync timeout")) }

        AgyntNotifications.safeNotify(
            context = this,
            id = AgyntNotifications.NOTIF_ID_ROUTINE_STATUS,
            notification = AgyntNotifications.buildInboxNotification(
                context = this,
                title = "Routine paused by system",
                body = "Background routine hit the system time limit. Future schedules remain armed.",
                conversationId = null,
            ),
        )
        stopSelf(startId)
        if (lastId > startId) {
            stopSelf()
        }
    }

    private fun buildForegroundNotification(activeTitles: List<String>) =
        if (activeTitles.size <= 1) {
            val title = activeTitles.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Agynt Routine"
            AgyntNotifications.buildOngoingNotification(
                context = this,
                title = title,
                subtitle = "Running scheduled check-in...",
            )
        } else {
            AgyntNotifications.buildOngoingNotification(
                context = this,
                title = "Agynt Routines (${activeTitles.size} running)",
                subtitle = activeTitles.joinToString(", ").take(120),
            )
        }

    private fun updateForegroundNotificationLocked(activeTitles: List<String>) {
        val updatedNotif = buildForegroundNotification(activeTitles)
        runCatching {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                AgyntNotifications.NOTIF_ID_ROUTINE,
                updatedNotif,
                fgsType,
            )
        }
    }

    private fun finishRun(startId: Int) {
        synchronized(stateLock) {
            activeRuns.remove(startId)
            activeRoutineIds.remove(startId)
            activeJobs.remove(startId)
            if (timedOut.get()) return
            if (activeRuns.isEmpty()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            } else {
                // Keep foreground protection alive while other concurrent routines finish.
                updateForegroundNotificationLocked(activeRuns.values.toList())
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

        val routineAgentSlug = AgyCliContract.GUEST_AGENT_NAME
        app.mcpInitJob.join()
        val routineMcpServer = app.createPersonaScopedMcpServer(
            personaSlug = routineAgentSlug,
            allowInteractiveUi = false,
        )
        routineMcpServer.start()
        val res = try {
            app.syncMcpConfig(loopbackServerOverride = routineMcpServer)
            app.runtimeManager.runProotOneShot(
                command = RoutineCommandBuilder.buildCommand(effectivePrompt, agentName = routineAgentSlug),
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 180_000L,
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { routineMcpServer.stop() }
                runCatching { app.syncMcpConfig() }
            }
        }
        return RoutineExecOutput(
            exitCode = res.exitCode,
            stdout = res.stdout,
            stderr = res.stderr,
            timedOut = res.timedOut,
            conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            hostId = null,
            projectId = null,
            workspacePath = AgyCliContract.GUEST_WORKSPACE,
            agentId = routineAgentSlug,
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

    internal fun activeRunCountForTesting(): Int = synchronized(stateLock) { activeRuns.size }

    override fun onDestroy() {
        synchronized(stateLock) {
            activeJobs.clear()
            activeRuns.clear()
            activeRoutineIds.clear()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RoutineRunnerService"
        const val EXTRA_ROUTINE_ID = "routine_id"
        const val EXTRA_FORCE_RUN = "force_run"

        @Volatile
        internal var serviceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ContextCompat.startForegroundService(ctx, intent)
        }

        @Volatile
        internal var executeRoutineOverride: (suspend (AgyntApp, RoutineRecord, String) -> RoutineExecOutput)? = null

        internal fun failureNotificationId(routineId: String): Int =
            AgyntNotifications.routineFailureNotificationId(routineId)

        fun start(
            context: Context,
            routineId: String,
            forceRun: Boolean = false,
        ): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                putExtra(EXTRA_ROUTINE_ID, routineId)
                putExtra(EXTRA_FORCE_RUN, forceRun)
            }
            return try {
                serviceStarter(context, intent)
                null
            } catch (t: Throwable) {
                runCatching {
                    Log.w(TAG, "Failed to start RoutineRunnerService for $routineId (${t::class.java.simpleName})", t)
                }
                t
            }
        }

        fun triggerNow(context: Context, routineId: String) {
            start(context, routineId, forceRun = true)
        }
    }
}
