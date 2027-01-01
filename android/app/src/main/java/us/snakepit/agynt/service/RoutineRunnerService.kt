package us.snakepit.agynt.service

import android.app.PendingIntent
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
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.runtime.RoutineQuotaDecision
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshShellEscaper
import us.snakepit.agynt.ui.AgyntMarkdownParser
import us.snakepit.agynt.widget.AgyntWidgets
import java.time.Instant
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
    private val cancelledStartIds = HashSet<Int>()
    private var latestStartId: Int = 0
    private val timedOut = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val routineId = intent?.getStringExtra(EXTRA_ROUTINE_ID)
        val queuedPromptId = intent?.getStringExtra(EXTRA_QUEUED_PROMPT_ID)
        val forceRun = intent?.getBooleanExtra(EXTRA_FORCE_RUN, false) ?: false

        if (action == ACTION_STOP_ROUTINE) {
            handleStopRoutineIntent(routineId, startId)
            return START_NOT_STICKY
        }

        val initialTitle = when {
            action == ACTION_QUOTA_RESET_DRAIN -> "Quota Reset Sync"
            !queuedPromptId.isNullOrBlank() -> "Queued Prompt"
            else -> "Agynt Routine"
        }

        val titlesSnapshot: List<String>
        val routineIdsSnapshot: List<String>
        synchronized(stateLock) {
            if (activeRuns.isEmpty()) {
                timedOut.set(false)
            }
            latestStartId = startId
            activeRuns[startId] = initialTitle
            if (!routineId.isNullOrBlank()) {
                activeRoutineIds[startId] = routineId
            }
            titlesSnapshot = activeRuns.values.toList()
            routineIdsSnapshot = activeRoutineIds.values.toList()
        }

        val notif = buildForegroundNotification(titlesSnapshot, routineIdsSnapshot)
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

        if (action == ACTION_QUOTA_RESET_DRAIN) {
            val job = serviceScope.launch {
                val app = applicationContext as? AgyntApp
                try {
                    if (app != null) {
                        handleQuotaResetDrain(app)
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

        if (action == ACTION_RUN_QUEUED_PROMPT && !queuedPromptId.isNullOrBlank()) {
            val job = serviceScope.launch {
                val app = applicationContext as? AgyntApp
                try {
                    if (app != null) {
                        val queued = app.queuedPromptStore.getPrompt(queuedPromptId)
                        if (queued != null && queued.status == QueuedPromptRecord.STATUS_PENDING) {
                            executeAndDeliverQueuedPrompt(app, queued)
                            runCatching { QuotaSyncCoordinator.refreshIfEligible(app, force = false) }
                        }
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
                        updateForegroundNotificationLocked(
                            activeRuns.values.toList(),
                            activeRoutineIds.values.toList(),
                        )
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

                if (!forceRun && maybeDeferRoutineForQuota(app, routine, nowIso)) {
                    resultRecorded = true
                    return@launch
                }

                if (routine.deferredUntilIso != null) {
                    app.routineStore.setRoutineDeferredUntil(routine.routineId, null)
                }

                runRoutineAndRecord(app, routine)
                resultRecorded = true
                runCatching { QuotaSyncCoordinator.refreshIfEligible(app, force = false) }
            } catch (ce: CancellationException) {
                val wasUserCancelled = synchronized(stateLock) { cancelledStartIds.remove(startId) }
                if (wasUserCancelled && app != null && !resultRecorded) {
                    val title = loadedRoutine?.title ?: "Routine"
                    val summary = "Cancelled by user."
                    withContext(NonCancellable) {
                        runCatching {
                            app.routineStore.recordRunResult(
                                routineId = routineId,
                                runAtIso = ConversationStore.nowIso(),
                                status = "cancelled",
                                summary = summary,
                                conversationId = null,
                            )
                        }
                    }
                    resultRecorded = true
                    app.onRoutineFinished?.invoke(routineId, title, "cancelled", summary)
                } else if (timedOut.get() && app != null && !resultRecorded) {
                    val title = loadedRoutine?.title ?: "Routine"
                    val summary = "Routine stopped: foreground service time limit reached."
                    withContext(NonCancellable) {
                        runCatching {
                            app.routineStore.recordRunResult(
                                routineId = routineId,
                                runAtIso = ConversationStore.nowIso(),
                                status = "timeout",
                                summary = summary,
                                conversationId = null,
                            )
                        }
                    }
                    resultRecorded = true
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

    private suspend fun runRoutineAndRecord(
        app: AgyntApp,
        routine: RoutineRecord,
    ) {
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
                handlePostExecutionRepeatState(app, routine)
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
                deliverRoutineOutput(
                    app = app,
                    routine = routine,
                    execOutput = execOutput,
                    parsed = parsed,
                    doneIso = doneIso,
                    terminalSummary = terminalSummary,
                )
                handlePostExecutionRepeatState(app, routine)
            }
        }
        app.onRoutineFinished?.invoke(routine.routineId, routine.title, terminalStatus, terminalSummary)
    }

    private fun handlePostExecutionRepeatState(app: AgyntApp, routine: RoutineRecord) {
        val updatedCount = app.routineStore.incrementCompletedRuns(routine.routineId)
        val refreshed = routine.copy(completedRuns = updatedCount)
        RoutineScheduler.disableIfExhausted(app, app.routineStore, refreshed)
    }

    private fun deliverRoutineOutput(
        app: AgyntApp,
        routine: RoutineRecord,
        execOutput: RoutineExecOutput,
        parsed: ParsedRoutineOutput,
        doneIso: String,
        terminalSummary: String,
    ) {
        when (routine.deliveryTarget) {
            RoutineRecord.DELIVERY_HISTORY_ONLY -> {
                app.routineStore.recordRunResult(
                    routineId = routine.routineId,
                    runAtIso = doneIso,
                    status = "ok",
                    summary = terminalSummary,
                    conversationId = null,
                )
            }
            RoutineRecord.DELIVERY_CONVERSATION -> {
                val targetConvId = routine.deliveryConversationId?.trim()?.takeIf { it.isNotEmpty() }
                val existingConv = targetConvId?.let { app.conversationStore.getConversation(it) }
                val deliveredConvId = if (existingConv != null) {
                    val existingMessages = app.conversationStore.loadMessages(existingConv.conversationId)
                    val updatedMessages = existingMessages + TimelineItem.AssistantMessage(
                        "a_${UUID.randomUUID().toString().take(6)}",
                        parsed.text,
                    )
                    app.conversationStore.upsertConversation(
                        existingConv.copy(
                            preview = AgyntMarkdownParser.toPlainPreview(parsed.text, 140),
                            status = "idle",
                            acpSessionId = parsed.conversationId ?: existingConv.acpSessionId,
                            updatedAt = doneIso,
                        ),
                    )
                    app.conversationStore.replaceMessages(existingConv.conversationId, updatedMessages)
                    existingConv.conversationId
                } else {
                    createRoutineConversation(app, routine, execOutput, parsed, doneIso)
                }
                app.routineStore.recordRunResult(
                    routineId = routine.routineId,
                    runAtIso = doneIso,
                    status = "ok",
                    summary = terminalSummary,
                    conversationId = deliveredConvId,
                )
            }
            RoutineRecord.DELIVERY_INBOX_SILENT -> {
                val convId = createRoutineConversation(app, routine, execOutput, parsed, doneIso)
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
                    status = "ok",
                    summary = terminalSummary,
                    conversationId = convId,
                )
                AgyntWidgets.refreshAll(app)
                app.onInboxChanged?.invoke()
            }
            else -> {
                // Default: RoutineRecord.DELIVERY_INBOX_NOTIFY
                val convId = createRoutineConversation(app, routine, execOutput, parsed, doneIso)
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
                    status = "ok",
                    summary = terminalSummary,
                    conversationId = convId,
                )
                val notifId = AgyntNotifications.routineResultNotificationId(itemId)
                AgyntNotifications.safeNotify(
                    context = app,
                    id = notifId,
                    notification = AgyntNotifications.buildInboxNotification(
                        context = app,
                        title = routine.title,
                        body = AgyntMarkdownParser.toPlainPreview(parsed.text, 400),
                        conversationId = convId,
                        itemId = itemId,
                        notificationId = notifId,
                    ),
                )
                AgyntWidgets.refreshAll(app)
                app.onInboxChanged?.invoke()
            }
        }
    }

    private fun createRoutineConversation(
        app: AgyntApp,
        routine: RoutineRecord,
        execOutput: RoutineExecOutput,
        parsed: ParsedRoutineOutput,
        doneIso: String,
    ): String {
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
        return convId
    }

    private fun resolveRoutineModelId(app: AgyntApp, routine: RoutineRecord): String? {
        if (routine.targetMode == ConversationRecord.MODE_PROJECT_SSH && !routine.projectId.isNullOrBlank()) {
            return runCatching { app.remoteHostStore.getProject(routine.projectId)?.defaultModel }.getOrNull()
        }
        return null
    }

    internal suspend fun drainQuotaResetQueueForTesting(app: AgyntApp, nowMs: Long = System.currentTimeMillis()) {
        val prevClock = QuotaSyncCoordinator.clockMs
        QuotaSyncCoordinator.clockMs = { nowMs }
        try {
            handleQuotaResetDrain(app)
        } finally {
            QuotaSyncCoordinator.clockMs = prevClock
        }
    }

    private fun maybeDeferRoutineForQuota(
        app: AgyntApp,
        routine: RoutineRecord,
        nowIso: String,
    ): Boolean {
        if (!routine.protectsQuota) return false
        val cachedQuota = QuotaSyncCoordinator.currentCachedSnapshot(app)
        val routineModelId = resolveRoutineModelId(app, routine)
        val decision = QuotaPolicyEngine.evaluateRoutineDeferral(
            snapshot = cachedQuota,
            modelId = routineModelId,
        )
        if (decision !is RoutineQuotaDecision.Defer) return false
        val deferIso = decision.resetTimeIso ?: Instant.ofEpochMilli(decision.deferUntilMs).toString()
        app.routineStore.setRoutineDeferredUntil(routine.routineId, deferIso)
        app.routineStore.recordRunResult(
            routineId = routine.routineId,
            runAtIso = nowIso,
            status = "deferred_quota",
            summary = decision.summary,
            conversationId = null,
        )
        QuotaResetScheduler.syncResetAlarm(
            context = app,
            snapshot = cachedQuota,
            explicitEarliestMs = decision.deferUntilMs,
        )
        app.onRoutineFinished?.invoke(routine.routineId, routine.title, "deferred_quota", decision.summary)
        return true
    }

    internal suspend fun executeRoutineForTesting(app: AgyntApp, routineId: String, forceRun: Boolean) {
        val routine = app.routineStore.getRoutine(routineId) ?: return
        val nowIso = ConversationStore.nowIso()
        if (!forceRun && maybeDeferRoutineForQuota(app, routine, nowIso)) {
            return
        }
        runRoutineAndRecord(app, routine)
    }

    private suspend fun handleQuotaResetDrain(app: AgyntApp) {
        val nowMs = QuotaSyncCoordinator.clockMs()
        // Re-verify fresh quota before draining queued prompts or deferred routines.
        val refreshOutcome = QuotaSyncCoordinator.refreshIfEligible(app, force = true)
        val freshSnapshot = refreshOutcome.snapshot ?: return

        var ranAnyWork = false

        // 1. Drain pending queued prompts whose target 5h bucket is now healthy.
        val pendingPrompts = app.queuedPromptStore.listPending(QueuedPromptRecord.REASON_QUOTA_RESET)
            .filter { it.status == QueuedPromptRecord.STATUS_PENDING }
        for (prompt in pendingPrompts) {
            val family = QuotaBucketFamily.fromStorage(prompt.targetBucket) ?: QuotaBucketFamily.THIRD_PARTY
            if (QuotaPolicyEngine.isBucketHealthyForDrain(freshSnapshot, family)) {
                executeAndDeliverQueuedPrompt(app, prompt)
                ranAnyWork = true
            } else {
                val bucket = QuotaPolicyEngine.fiveHourBucketFor(freshSnapshot, family)
                val updatedResetIso = bucket?.resetTimeIso
                val updatedResetMs = updatedResetIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it) }
                    ?.takeIf { it > nowMs }
                    ?.plus(QuotaPolicyEngine.RESET_ALARM_BUFFER_MS)
                    ?: (nowMs + QuotaPolicyEngine.FALLBACK_DEFER_WINDOW_MS)
                app.queuedPromptStore.reschedulePending(
                    promptId = prompt.promptId,
                    scheduledForIso = updatedResetIso,
                    scheduledForMs = updatedResetMs,
                )
            }
        }

        // 2. Drain deferred routines whose target 5h bucket is now healthy.
        val deferredRoutines = app.routineStore.listDeferredRoutines()
        for (routine in deferredRoutines) {
            val modelId = resolveRoutineModelId(app, routine)
            when (val decision = QuotaPolicyEngine.evaluateRoutineDeferral(freshSnapshot, modelId, nowMs)) {
                is RoutineQuotaDecision.Defer -> {
                    val updatedIso = decision.resetTimeIso ?: Instant.ofEpochMilli(decision.deferUntilMs).toString()
                    app.routineStore.setRoutineDeferredUntil(routine.routineId, updatedIso)
                }
                RoutineQuotaDecision.Run -> {
                    app.routineStore.setRoutineDeferredUntil(routine.routineId, null)
                    if (!meetsConstraints(routine.requireWifi, routine.requireCharging)) {
                        val summary = "Skipped after reset: waiting for required Wi-Fi/charging constraint."
                        app.routineStore.recordRunResult(
                            routineId = routine.routineId,
                            runAtIso = ConversationStore.nowIso(),
                            status = "skipped_constraints",
                            summary = summary,
                            conversationId = null,
                        )
                        app.onRoutineFinished?.invoke(routine.routineId, routine.title, "skipped_constraints", summary)
                    } else {
                        runCatching { runRoutineAndRecord(app, routine) }
                        ranAnyWork = true
                    }
                }
            }
        }

        // Re-arm reset alarm for the next reset window or any still-deferred items.
        QuotaResetScheduler.syncResetAlarm(app, freshSnapshot, QuotaSyncCoordinator.clockMs())
        if (ranAnyWork) {
            app.onQuotaQueueChanged?.invoke(null)
            runCatching { AgyntWidgets.refreshAll(app) }
        }
    }

    private suspend fun executeAndDeliverQueuedPrompt(
        app: AgyntApp,
        prompt: QueuedPromptRecord,
    ) {
        if (!app.queuedPromptStore.markRunning(prompt.promptId)) return
        app.onQuotaQueueChanged?.invoke(prompt.conversationId)
        try {
            val execOutput = executeQueuedPromptOverride?.invoke(app, prompt)
                ?: executeQueuedPrompt(app, prompt)
            val parsed = RoutineOutputParser.parse(execOutput.stdout)
            val doneIso = ConversationStore.nowIso()
            val hasResponse = !execOutput.timedOut && !parsed.isEmpty && parsed.text.isNotBlank()
            if (!hasResponse) {
                val err = SecretRedactor.redact(
                    when {
                        execOutput.timedOut -> "Queued prompt timed out."
                        execOutput.stderr.isNotBlank() -> execOutput.stderr.trim()
                        else -> "Queued prompt finished with an empty response."
                    },
                ).take(260)
                app.queuedPromptStore.markFailed(prompt.promptId, err, doneIso)
                notifyRoutineFailure(app, prompt.promptId, prompt.conversationTitle.ifBlank { "Queued prompt" }, err)
                app.onQuotaQueueChanged?.invoke(prompt.conversationId)
                return
            }

            // Deliver user prompt + assistant reply to the target conversation timeline.
            val existingConv = app.conversationStore.getConversation(prompt.conversationId)
            val existingMessages = if (existingConv != null) {
                app.conversationStore.loadMessages(prompt.conversationId)
            } else {
                emptyList()
            }
            val updatedMessages = existingMessages + listOf(
                TimelineItem.UserMessage("qu_${UUID.randomUUID().toString().take(6)}", prompt.promptText),
                TimelineItem.AssistantMessage("qa_${UUID.randomUUID().toString().take(6)}", parsed.text),
            )
            val title = existingConv?.title?.takeIf { it.isNotBlank() }
                ?: prompt.conversationTitle.ifBlank { "Queued Prompt" }
            val convRecord = existingConv?.copy(
                preview = AgyntMarkdownParser.toPlainPreview(parsed.text, 140),
                status = "idle",
                acpSessionId = parsed.conversationId ?: existingConv.acpSessionId,
                updatedAt = doneIso,
            ) ?: ConversationRecord(
                conversationId = prompt.conversationId,
                mode = prompt.mode,
                hostId = prompt.hostId,
                projectId = prompt.projectId,
                acpSessionId = parsed.conversationId,
                workspacePath = prompt.workspacePath,
                title = title,
                preview = AgyntMarkdownParser.toPlainPreview(parsed.text, 140),
                status = "idle",
                modelId = prompt.modelId,
                agentId = prompt.agentId,
                updatedAt = doneIso,
                createdAt = doneIso,
            )
            app.conversationStore.upsertConversation(convRecord)
            app.conversationStore.replaceMessages(prompt.conversationId, updatedMessages)

            val itemId = "qinbox_${UUID.randomUUID().toString().take(10)}"
            app.routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = itemId,
                    source = InboxItemRecord.SOURCE_QUOTA_QUEUE,
                    title = "Queued prompt ready: $title",
                    summaryMarkdown = parsed.text,
                    conversationId = prompt.conversationId,
                    isRead = false,
                    createdAt = doneIso,
                ),
            )
            app.queuedPromptStore.markCompleted(prompt.promptId, doneIso)
            val notifId = AgyntNotifications.routineResultNotificationId(itemId)
            AgyntNotifications.safeNotify(
                context = app,
                id = notifId,
                notification = AgyntNotifications.buildInboxNotification(
                    context = app,
                    title = "Queued prompt ready: $title",
                    body = AgyntMarkdownParser.toPlainPreview(parsed.text, 400),
                    conversationId = prompt.conversationId,
                    itemId = itemId,
                    notificationId = notifId,
                ),
            )
            AgyntWidgets.refreshAll(app)
            app.onInboxChanged?.invoke()
            app.onQuotaQueueChanged?.invoke(prompt.conversationId)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val err = SecretRedactor.redact(t.message ?: t::class.java.simpleName).take(240)
            app.queuedPromptStore.markFailed(prompt.promptId, err)
            notifyRoutineFailure(app, prompt.promptId, prompt.conversationTitle.ifBlank { "Queued prompt" }, err)
            app.onQuotaQueueChanged?.invoke(prompt.conversationId)
        }
    }

    private suspend fun executeQueuedPrompt(
        app: AgyntApp,
        prompt: QueuedPromptRecord,
    ): RoutineExecOutput {
        if (prompt.mode == ConversationRecord.MODE_PROJECT_SSH) {
            val hostId = prompt.hostId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("Queued SSH prompt is missing its host.")
            val host = app.remoteHostStore.getHost(hostId)
                ?: throw IllegalStateException("Remote SSH host was deleted or not found.")
            val auth = loadAuthForHost(app, host)
                ?: throw IllegalStateException("SSH key not found in vault for host \"${host.label}\".")
            val remoteCmd = RoutineCommandBuilder.buildRemoteShellCommand(
                agyBinPath = host.agyBinPath,
                workspacePath = prompt.workspacePath,
                prompt = prompt.promptText,
                agentName = prompt.agentId,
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
                projectId = prompt.projectId,
                workspacePath = prompt.workspacePath,
                agentId = prompt.agentId,
            )
        }

        app.syncMcpConfig()
        val agentName = prompt.agentId?.takeIf { it.isNotBlank() } ?: AgyCliContract.GUEST_AGENT_NAME
        val res = app.runtimeManager.runProotOneShot(
            command = RoutineCommandBuilder.buildCommand(
                prompt = prompt.promptText,
                agentName = agentName,
            ),
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            timeoutMs = 180_000L,
        )
        return RoutineExecOutput(
            exitCode = res.exitCode,
            stdout = res.stdout,
            stderr = res.stderr,
            timedOut = res.timedOut,
            conversationMode = prompt.mode,
            hostId = prompt.hostId,
            projectId = prompt.projectId,
            workspacePath = prompt.workspacePath,
            agentId = agentName,
        )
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

    private fun handleStopRoutineIntent(routineId: String?, startId: Int) {
        val jobsToCancel = mutableListOf<Job>()
        val noActiveRuns: Boolean
        synchronized(stateLock) {
            val matchingStartIds = if (routineId.isNullOrBlank()) {
                activeRoutineIds.keys.toList()
            } else {
                activeRoutineIds.entries.filter { it.value == routineId }.map { it.key }
            }
            for (id in matchingStartIds) {
                cancelledStartIds.add(id)
                activeJobs[id]?.let { jobsToCancel.add(it) }
            }
            noActiveRuns = activeRuns.isEmpty()
        }
        jobsToCancel.forEach { it.cancel(CancellationException("Cancelled by user")) }
        if (noActiveRuns) {
            stopSelf(startId)
        }
    }

    private fun buildStopPendingIntent(activeRoutineIds: List<String>): PendingIntent? {
        if (activeRoutineIds.isEmpty()) return null
        val targetRoutineId = if (activeRoutineIds.size == 1) activeRoutineIds.first() else null
        val stopIntent = Intent(this, RoutineRunnerService::class.java).apply {
            action = ACTION_STOP_ROUTINE
            if (targetRoutineId != null) {
                putExtra(EXTRA_ROUTINE_ID, targetRoutineId)
            }
        }
        val reqCode = stopRequestCodeForRoutine(targetRoutineId)
        return PendingIntent.getService(
            this,
            reqCode,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun buildForegroundNotification(
        activeTitles: List<String>,
        activeRoutineIds: List<String> = emptyList(),
    ) =
        if (activeTitles.size <= 1) {
            val title = activeTitles.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Agynt Routine"
            AgyntNotifications.buildOngoingNotification(
                context = this,
                title = title,
                subtitle = "Running scheduled check-in...",
                stopPendingIntent = buildStopPendingIntent(activeRoutineIds),
            )
        } else {
            AgyntNotifications.buildOngoingNotification(
                context = this,
                title = "Agynt Routines (${activeTitles.size} running)",
                subtitle = activeTitles.joinToString(", ").take(120),
                stopPendingIntent = buildStopPendingIntent(activeRoutineIds),
            )
        }

    private fun updateForegroundNotificationLocked(
        activeTitles: List<String>,
        activeRoutineIds: List<String>,
    ) {
        val updatedNotif = buildForegroundNotification(activeTitles, activeRoutineIds)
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
            cancelledStartIds.remove(startId)
            if (timedOut.get()) return
            if (activeRuns.isEmpty()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            } else {
                // Keep foreground protection alive while other concurrent routines finish.
                updateForegroundNotificationLocked(
                    activeRuns.values.toList(),
                    activeRoutineIds.values.toList(),
                )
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
            cancelledStartIds.clear()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RoutineRunnerService"
        const val ACTION_QUOTA_RESET_DRAIN = "us.snakepit.agynt.action.QUOTA_RESET_DRAIN"
        const val ACTION_RUN_QUEUED_PROMPT = "us.snakepit.agynt.action.RUN_QUEUED_PROMPT"
        const val ACTION_STOP_ROUTINE = "us.snakepit.agynt.action.STOP_ROUTINE"
        const val EXTRA_ROUTINE_ID = "routine_id"
        const val EXTRA_QUEUED_PROMPT_ID = "queued_prompt_id"
        const val EXTRA_FORCE_RUN = "force_run"

        @Volatile
        internal var serviceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ContextCompat.startForegroundService(ctx, intent)
        }

        @Volatile
        internal var stopServiceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ctx.startService(intent)
        }

        @Volatile
        internal var executeRoutineOverride: (suspend (AgyntApp, RoutineRecord, String) -> RoutineExecOutput)? = null

        @Volatile
        internal var executeQueuedPromptOverride: (suspend (AgyntApp, QueuedPromptRecord) -> RoutineExecOutput)? = null

        internal fun failureNotificationId(routineId: String): Int =
            AgyntNotifications.routineFailureNotificationId(routineId)

        internal fun stopRequestCodeForRoutine(routineId: String?): Int {
            if (routineId.isNullOrBlank()) return 1_900_000
            val hash = "agynt_routine_stop|$routineId".hashCode()
            return 1_900_001 + ((hash and 0x7fffffff) % 99_000)
        }

        fun start(
            context: Context,
            routineId: String,
            forceRun: Boolean = false,
        ): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                putExtra(EXTRA_ROUTINE_ID, routineId)
                putExtra(EXTRA_FORCE_RUN, forceRun)
            }
            return startServiceSafely(context, intent, "routine $routineId")
        }

        fun stopRoutine(
            context: Context,
            routineId: String,
        ): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                action = ACTION_STOP_ROUTINE
                putExtra(EXTRA_ROUTINE_ID, routineId)
            }
            return try {
                stopServiceStarter(context, intent)
                null
            } catch (t: Throwable) {
                runCatching {
                    Log.w(TAG, "Failed to send stop intent for routine $routineId (${t::class.java.simpleName})", t)
                }
                t
            }
        }

        fun startQuotaResetDrain(context: Context): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                action = ACTION_QUOTA_RESET_DRAIN
            }
            return startServiceSafely(context, intent, "quota reset drain")
        }

        fun runQueuedPromptNow(context: Context, promptId: String): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                action = ACTION_RUN_QUEUED_PROMPT
                putExtra(EXTRA_QUEUED_PROMPT_ID, promptId)
            }
            return startServiceSafely(context, intent, "queued prompt $promptId")
        }

        private fun startServiceSafely(context: Context, intent: Intent, label: String): Throwable? =
            try {
                serviceStarter(context, intent)
                null
            } catch (t: Throwable) {
                runCatching {
                    Log.w(TAG, "Failed to start RoutineRunnerService for $label (${t::class.java.simpleName})", t)
                }
                t
            }

        fun triggerNow(context: Context, routineId: String) {
            start(context, routineId, forceRun = true)
        }
    }
}
