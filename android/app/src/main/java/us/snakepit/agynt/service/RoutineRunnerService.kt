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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.acp.CloudCommandBuilder
import us.snakepit.agynt.acp.CloudStreamJsonParser
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.memory.CompiledInlineSkills
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.memory.PromptVariableContext
import us.snakepit.agynt.memory.PromptVariableEngine
import us.snakepit.agynt.memory.SessionDistillationEngine
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.runtime.RoutineQuotaDecision
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshExecAcpTransport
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
        compiledSkills: CompiledInlineSkills? = null,
    ): String {
        val trimmed = prompt.trim()
        val withSilent = if (!silentUnlessNotable || trimmed.contains("[SILENT]", ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed\n\n$SILENT_NEWS_INSTRUCTION"
        }
        return InlineSkillCompiler.prependCompiledSkills(withSilent, compiledSkills)
    }

    fun appendSkillWarningToSummary(
        summary: String,
        compiledSkills: CompiledInlineSkills?,
    ): String {
        val warning = compiledSkills?.warningMessage?.takeIf { it.isNotBlank() } ?: return summary
        val cleanSummary = summary.trim()
        return if (cleanSummary.isEmpty()) {
            "Warning: $warning"
        } else {
            "$cleanSummary · Warning: $warning"
        }
    }

    fun buildCommand(
        prompt: String,
        agentName: String = AgyCliContract.GUEST_AGENT_NAME,
        agyBin: String = AgyCliContract.GUEST_AGY_BIN,
        modelId: String? = null,
    ): List<String> = buildList {
        add(agyBin)
        add("--agent")
        add(agentName)
        val cleanModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanModel != null) {
            add("--model")
            add(cleanModel)
        }
        add("--dangerously-skip-permissions")
        add("--output-format")
        add("json")
        add("--print-timeout")
        add("150s")
        add("-p=$prompt")
    }

    fun buildRemoteShellCommand(
        agyBinPath: String,
        workspacePath: String,
        prompt: String,
        agentName: String? = null,
        thoughtLevel: String? = null,
        modelId: String? = null,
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
        val effortPrefix = thoughtLevel?.trim()?.takeIf { it.isNotEmpty() }?.let { level ->
            "export AGYNT_THOUGHT_LEVEL=${SshShellEscaper.quote(level)}; "
        }.orEmpty()
        val modelFlag = modelId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            "--model ${SshShellEscaper.quote(it)} "
        }.orEmpty()
        return buildString {
            append(SshClientManager.REMOTE_PATH_EXPORT)
            append(effortPrefix)
            append("cd -- ")
            append(cwdQuoted)
            append(" && ")
            append(agyCmd)
            append(" ")
            append(agentFlag)
            append(modelFlag)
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
    val stagedActionIds: List<String> = emptyList(),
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
    private val activeQueuedPromptIds = HashSet<String>()
    private val activeJobs = LinkedHashMap<Int, Job>()
    private val cancelledStartIds = HashSet<Int>()
    private var latestStartId: Int = 0
    private val timedOut = AtomicBoolean(false)
    private val destroyed = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val routineId = intent?.getStringExtra(EXTRA_ROUTINE_ID)
        val queuedPromptId = intent?.getStringExtra(EXTRA_QUEUED_PROMPT_ID)
        val forceRun = intent?.getBooleanExtra(EXTRA_FORCE_RUN, false) ?: false
        val eventContextJson = intent?.getStringExtra(EXTRA_EVENT_CONTEXT_JSON)
        val fromConstraintQueue = intent?.getBooleanExtra(EXTRA_FROM_CONSTRAINT_QUEUE, false) ?: false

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
                        runQueuedPromptById(app, queuedPromptId)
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
                if (routine.enabled && !fromConstraintQueue && routine.triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                    RoutineScheduler.scheduleNextAfterFire(app, routine)
                }

                val eventContext = RoutineEventContext.fromJsonOrNull(eventContextJson)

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
                    handleUnmetConstraints(
                        app = app,
                        routine = routine,
                        nowIso = nowIso,
                        eventContextJson = eventContextJson,
                    )
                    resultRecorded = true
                    return@launch
                }

                if (!forceRun && maybeDeferRoutineForQuota(app, routine, nowIso)) {
                    resultRecorded = true
                    return@launch
                }

                if (routine.deferredUntilIso != null) {
                    app.routineStore.setRoutineDeferredUntil(routine.routineId, null)
                }
                if (routine.queuedConstraintsUntilIso != null) {
                    app.routineStore.setRoutineQueuedConstraintsUntil(routine.routineId, null)
                }

                runRoutineAndRecord(app, routine, eventContext)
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
                    maybeFallbackReminderNotification(app, RoutineEventContext.fromJsonOrNull(eventContextJson))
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
                    val eventCtx = RoutineEventContext.fromJsonOrNull(eventContextJson)
                    if (!maybeFallbackReminderNotification(app, eventCtx)) {
                        notifyRoutineFailure(app, routineId, title, err)
                    }
                    if (currentRoutine?.enabled == true && currentRoutine.triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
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

    private fun handleUnmetConstraints(
        app: AgyntApp,
        routine: RoutineRecord,
        nowIso: String,
        eventContextJson: String?,
        afterQuotaReset: Boolean = false,
    ) {
        val waitingLabel = RoutineConstraintQueue.formatWaitingLabel(
            requireWifi = routine.requireWifi,
            requireCharging = routine.requireCharging,
        )
        if (routine.waitsForConstraints) {
            val nowMs = RoutineConstraintQueue.clockMs()
            val expiryMinutes = routine.expiryMinutes.coerceIn(5, 1440)
            val expiresAtMs = nowMs + expiryMinutes * 60_000L
            val expiryIso = RoutineConstraintQueue.computeExpiryIso(expiresAtMs)
            val enqueued = RoutineConstraintQueue.enqueueConstraintDeferred(
                context = app,
                routine = routine,
                expiresAtMs = expiresAtMs,
                eventContextJson = eventContextJson,
            )
            if (enqueued) {
                val expiryLabel = if (expiryMinutes >= 60 && expiryMinutes % 60 == 0) {
                    "${expiryMinutes / 60}h"
                } else {
                    "${expiryMinutes}m"
                }
                val summary = "Queued: waiting for $waitingLabel (expires in $expiryLabel)."
                app.routineStore.setRoutineQueuedConstraintsUntil(routine.routineId, expiryIso)
                app.routineStore.recordRunResult(
                    routineId = routine.routineId,
                    runAtIso = nowIso,
                    status = RoutineConstraintQueue.STATUS_QUEUED_CONSTRAINTS,
                    summary = summary,
                    conversationId = null,
                )
                app.onRoutineFinished?.invoke(
                    routine.routineId,
                    routine.title,
                    RoutineConstraintQueue.STATUS_QUEUED_CONSTRAINTS,
                    summary,
                )
                return
            }
        }

        val summary = if (afterQuotaReset) {
            "Skipped after reset: waiting for required $waitingLabel constraint."
        } else {
            "Skipped: waiting for required $waitingLabel constraint."
        }
        app.routineStore.setRoutineQueuedConstraintsUntil(routine.routineId, null)
        app.routineStore.recordRunResult(
            routineId = routine.routineId,
            runAtIso = nowIso,
            status = "skipped_constraints",
            summary = summary,
            conversationId = null,
        )
        app.onRoutineFinished?.invoke(routine.routineId, routine.title, "skipped_constraints", summary)
    }

    private fun maybeFallbackReminderNotification(
        app: AgyntApp,
        eventContext: RoutineEventContext?,
    ): Boolean {
        val reminderId = eventContext?.reminderId?.takeIf { it.isNotBlank() } ?: return false
        val notifId = AgyntNotifications.reminderNotificationId(reminderId)
        AgyntNotifications.safeNotify(
            context = app,
            id = notifId,
            notification = AgyntNotifications.buildReminderNotification(
                context = app,
                title = eventContext.title.ifBlank { "Reminder" },
                notes = eventContext.body,
                reminderId = reminderId,
                conversationId = null,
                notificationId = notifId,
            ),
        )
        return true
    }

    internal fun interpolateRoutinePrompt(
        app: AgyntApp,
        routine: RoutineRecord,
        now: Instant = Instant.now(),
    ): String = interpolateRoutinePrompt(
        app = app,
        routine = routine,
        now = now,
        zoneId = RoutineScheduler.resolveZoneId(routine.timezoneId),
    )

    private suspend fun runRoutineAndRecord(
        app: AgyntApp,
        routine: RoutineRecord,
        eventContext: RoutineEventContext? = null,
    ) {
        val compiledSkills = if (routine.skillSlugs.isNotEmpty()) {
            runCatching {
                InlineSkillCompiler.compileFromWorkspace(
                    workspaceManager = app.workspaceManager,
                    slugs = routine.skillSlugs,
                )
            }.getOrElse {
                CompiledInlineSkills(
                    block = "",
                    includedSlugs = emptyList(),
                    skippedSlugs = routine.skillSlugs,
                    charCount = 0,
                    maxChars = InlineSkillCompiler.DEFAULT_MAX_CHARS,
                    wasTruncated = false,
                )
            }
        } else {
            null
        }
        val interpolatedPrompt = interpolateRoutinePrompt(app, routine)
        val promptWithEvent = RoutineEventContextFormatter.buildPromptWithEventContext(
            basePrompt = interpolatedPrompt,
            eventContext = eventContext,
        )
        val effectivePrompt = RoutineCommandBuilder.buildEffectivePrompt(
            prompt = promptWithEvent,
            silentUnlessNotable = routine.silentUnlessNotable,
            compiledSkills = compiledSkills,
        )
        val convId = "rconv_${UUID.randomUUID().toString().take(12)}"
        val execOutput = executeRoutineOverride?.invoke(app, routine, effectivePrompt)
            ?: executeRoutine(app, routine, effectivePrompt, convId)
        val parsed = RoutineOutputParser.parse(execOutput.stdout)
        val doneIso = ConversationStore.nowIso()
        val terminalStatus: String
        val terminalSummary: String

        val stagedActionIds = execOutput.stagedActionIds
        when {
            execOutput.timedOut -> {
                app.routineStore.deleteUnlinkedStagedActions(stagedActionIds)
                terminalStatus = "error"
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(
                    "Routine timed out before finishing.",
                    compiledSkills,
                )
                app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                if (!maybeFallbackReminderNotification(app, eventContext)) {
                    notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                }
            }
            !parsed.cliStatus.isNullOrBlank() &&
                !parsed.cliStatus.equals("SUCCESS", ignoreCase = true) &&
                parsed.text.isBlank() &&
                stagedActionIds.isEmpty() -> {
                terminalStatus = "error"
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(
                    "Routine stopped (${parsed.cliStatus}).",
                    compiledSkills,
                )
                app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                if (!maybeFallbackReminderNotification(app, eventContext)) {
                    notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                }
            }
            execOutput.exitCode != 0 && parsed.text.isBlank() && stagedActionIds.isEmpty() -> {
                terminalStatus = "error"
                val baseError = SecretRedactor.redact(
                    execOutput.stderr.trim()
                        .ifBlank { execOutput.stdout.trim() }
                        .ifBlank { "Routine exited with code ${execOutput.exitCode}" },
                ).take(300)
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(baseError, compiledSkills)
                app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                if (!maybeFallbackReminderNotification(app, eventContext)) {
                    notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                }
            }
            parsed.isSilent && stagedActionIds.isEmpty() -> {
                terminalStatus = "silent"
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(
                    "No alert needed ([SILENT]).",
                    compiledSkills,
                )
                app.routineStore.recordRunResult(
                    routineId = routine.routineId,
                    runAtIso = doneIso,
                    status = terminalStatus,
                    summary = terminalSummary,
                    conversationId = null,
                )
                handlePostExecutionRepeatState(app, routine)
            }
            (parsed.isEmpty || parsed.text.isBlank()) && stagedActionIds.isEmpty() -> {
                terminalStatus = "error"
                val baseError = SecretRedactor.redact(
                    execOutput.stderr.trim().ifBlank { "Routine finished with an empty response." },
                ).take(300)
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(baseError, compiledSkills)
                app.routineStore.recordRunResult(routine.routineId, doneIso, terminalStatus, terminalSummary, null)
                if (!maybeFallbackReminderNotification(app, eventContext)) {
                    notifyRoutineFailure(app, routine.routineId, routine.title, terminalSummary)
                }
            }
            else -> {
                val effectiveText = parsed.text.takeIf { it.isNotBlank() && !parsed.isSilent }
                    ?: if (stagedActionIds.size == 1) {
                        "Staged 1 action proposal for your review."
                    } else {
                        "Staged ${stagedActionIds.size} action proposals for your review."
                    }
                terminalStatus = "ok"
                terminalSummary = RoutineCommandBuilder.appendSkillWarningToSummary(
                    AgyntMarkdownParser.toPlainPreview(effectiveText, 180),
                    compiledSkills,
                )
                val displayTitle = when {
                    eventContext != null && eventContext.title.isNotBlank() &&
                        eventContext.triggerKind == RoutineRecord.TRIGGER_KIND_REMINDER_DUE ->
                        eventContext.title.take(120)
                    eventContext != null && eventContext.title.isNotBlank() &&
                        eventContext.triggerKind == RoutineRecord.TRIGGER_KIND_PUSH_ALERT ->
                        "${routine.title}: ${eventContext.title}".take(120)
                    else -> routine.title
                }
                deliverRoutineOutput(
                    app = app,
                    routine = routine,
                    execOutput = execOutput,
                    parsed = parsed,
                    doneIso = doneIso,
                    terminalSummary = terminalSummary,
                    promptWithEvent = promptWithEvent,
                    effectiveText = effectiveText,
                    displayTitle = displayTitle,
                    eventContext = eventContext,
                    stagedActionIds = stagedActionIds,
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

    private suspend fun deliverRoutineOutput(
        app: AgyntApp,
        routine: RoutineRecord,
        execOutput: RoutineExecOutput,
        parsed: ParsedRoutineOutput,
        doneIso: String,
        terminalSummary: String,
        promptWithEvent: String,
        effectiveText: String,
        displayTitle: String,
        eventContext: RoutineEventContext?,
        stagedActionIds: List<String>,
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
                if (stagedActionIds.isNotEmpty()) {
                    val itemId = "inbox_${UUID.randomUUID().toString().take(10)}"
                    app.routineStore.addInboxItem(
                        InboxItemRecord(
                            itemId = itemId,
                            source = InboxItemRecord.SOURCE_ROUTINE,
                            title = displayTitle,
                            summaryMarkdown = effectiveText,
                            conversationId = null,
                            isRead = false,
                            createdAt = doneIso,
                        ),
                    )
                    app.routineStore.linkStagedActionsToInboxItem(stagedActionIds, itemId)
                    AgyntWidgets.refreshAll(app)
                    app.onInboxChanged?.invoke()
                }
            }
            RoutineRecord.DELIVERY_CONVERSATION -> {
                val targetConvId = routine.deliveryConversationId?.trim()?.takeIf { it.isNotEmpty() }
                val existingConv = targetConvId?.let { app.conversationStore.getConversation(it) }
                val deliveredConvId = if (existingConv != null) {
                    val existingMessages = app.conversationStore.loadMessages(existingConv.conversationId)
                    val updatedMessages = existingMessages + TimelineItem.AssistantMessage(
                        "a_${UUID.randomUUID().toString().take(6)}",
                        effectiveText,
                    )
                    app.conversationStore.upsertConversation(
                        existingConv.copy(
                            preview = AgyntMarkdownParser.toPlainPreview(effectiveText, 140),
                            status = "idle",
                            acpSessionId = parsed.conversationId ?: existingConv.acpSessionId,
                            updatedAt = doneIso,
                        ),
                    )
                    app.conversationStore.replaceMessages(existingConv.conversationId, updatedMessages)
                    maybeAutoDistillRoutineRun(app, routine, updatedMessages)
                    existingConv.conversationId
                } else {
                    createRoutineConversation(app, routine, execOutput, parsed, doneIso, promptWithEvent, effectiveText, displayTitle)
                }
                if (stagedActionIds.isNotEmpty()) {
                    val itemId = "inbox_${UUID.randomUUID().toString().take(10)}"
                    app.routineStore.addInboxItem(
                        InboxItemRecord(
                            itemId = itemId,
                            source = InboxItemRecord.SOURCE_ROUTINE,
                            title = displayTitle,
                            summaryMarkdown = effectiveText,
                            conversationId = deliveredConvId,
                            isRead = false,
                            createdAt = doneIso,
                        ),
                    )
                    app.routineStore.linkStagedActionsToInboxItem(stagedActionIds, itemId)
                    AgyntWidgets.refreshAll(app)
                    app.onInboxChanged?.invoke()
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
                val convId = createRoutineConversation(app, routine, execOutput, parsed, doneIso, promptWithEvent, effectiveText, displayTitle)
                val itemId = "inbox_${UUID.randomUUID().toString().take(10)}"
                app.routineStore.addInboxItem(
                    InboxItemRecord(
                        itemId = itemId,
                        source = InboxItemRecord.SOURCE_ROUTINE,
                        title = displayTitle,
                        summaryMarkdown = effectiveText,
                        conversationId = convId,
                        isRead = false,
                        createdAt = doneIso,
                    ),
                )
                if (stagedActionIds.isNotEmpty()) {
                    app.routineStore.linkStagedActionsToInboxItem(stagedActionIds, itemId)
                }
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
                val convId = createRoutineConversation(app, routine, execOutput, parsed, doneIso, promptWithEvent, effectiveText, displayTitle)
                val itemId = "inbox_${UUID.randomUUID().toString().take(10)}"
                app.routineStore.addInboxItem(
                    InboxItemRecord(
                        itemId = itemId,
                        source = InboxItemRecord.SOURCE_ROUTINE,
                        title = displayTitle,
                        summaryMarkdown = effectiveText,
                        conversationId = convId,
                        isRead = false,
                        createdAt = doneIso,
                    ),
                )
                if (stagedActionIds.isNotEmpty()) {
                    app.routineStore.linkStagedActionsToInboxItem(stagedActionIds, itemId)
                }
                app.routineStore.recordRunResult(
                    routineId = routine.routineId,
                    runAtIso = doneIso,
                    status = "ok",
                    summary = terminalSummary,
                    conversationId = convId,
                )
                val reminderId = eventContext?.reminderId?.takeIf { it.isNotBlank() }
                if (reminderId != null) {
                    val notifId = AgyntNotifications.reminderNotificationId(reminderId)
                    AgyntNotifications.safeNotify(
                        context = app,
                        id = notifId,
                        notification = AgyntNotifications.buildReminderNotification(
                            context = app,
                            title = displayTitle,
                            notes = AgyntMarkdownParser.toPlainPreview(effectiveText, 400),
                            reminderId = reminderId,
                            conversationId = convId,
                            notificationId = notifId,
                        ),
                    )
                } else {
                    val notifId = AgyntNotifications.routineResultNotificationId(itemId)
                    AgyntNotifications.safeNotify(
                        context = app,
                        id = notifId,
                        notification = AgyntNotifications.buildInboxNotification(
                            context = app,
                            title = displayTitle,
                            body = AgyntMarkdownParser.toPlainPreview(effectiveText, 400),
                            conversationId = convId,
                            itemId = itemId,
                            notificationId = notifId,
                        ),
                    )
                }
                AgyntWidgets.refreshAll(app)
                app.onInboxChanged?.invoke()
            }
        }
    }

    private suspend fun createRoutineConversation(
        app: AgyntApp,
        routine: RoutineRecord,
        execOutput: RoutineExecOutput,
        parsed: ParsedRoutineOutput,
        doneIso: String,
        promptWithEvent: String,
        effectiveText: String,
        displayTitle: String,
    ): String {
        val convId = "rconv_${UUID.randomUUID().toString().take(12)}"
        val existingItems = app.conversationStore.loadMessages(convId)
        val handoffCards = existingItems.filterIsInstance<TimelineItem.HandoffCard>()
        val synthesisMsgs = existingItems.filter {
            it is TimelineItem.AssistantMessage && it.synthesisBatchId != null
        }
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                mode = execOutput.conversationMode,
                hostId = execOutput.hostId,
                projectId = execOutput.projectId,
                acpSessionId = parsed.conversationId,
                workspacePath = execOutput.workspacePath,
                title = displayTitle,
                preview = AgyntMarkdownParser.toPlainPreview(effectiveText, 140),
                status = "idle",
                agentId = execOutput.agentId,
                updatedAt = doneIso,
                createdAt = doneIso,
            ),
        )
        val combinedMessages = buildList {
            add(TimelineItem.UserMessage("u_${UUID.randomUUID().toString().take(6)}", promptWithEvent))
            addAll(handoffCards)
            add(TimelineItem.AssistantMessage("a_${UUID.randomUUID().toString().take(6)}", effectiveText))
            addAll(synthesisMsgs)
        }
        app.conversationStore.replaceMessages(convId, combinedMessages)
        maybeAutoDistillRoutineRun(app, routine, combinedMessages)
        return convId
    }

    internal suspend fun maybeAutoDistillRoutineRun(
        app: AgyntApp,
        routine: RoutineRecord,
        items: List<TimelineItem>,
    ) {
        if (!app.preferences.autoDistillProjectSessions.value) return
        runCatching {
            val targetLabel = if (routine.targetMode == ConversationRecord.MODE_PROJECT_SSH) {
                "Routine · SSH"
            } else {
                "Routine · On Device"
            }
            val prompt = SessionDistillationEngine.buildDistillationPrompt(
                title = routine.title,
                targetLabel = targetLabel,
                items = items,
            )
            val execResult = runCatching {
                app.runtimeManager.runProotOneShot(
                    command = SessionDistillationEngine.buildCommand(prompt),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 90_000L,
                )
            }.getOrNull()
            val distilled = execResult
                ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
                ?.let { SessionDistillationEngine.parseDistillationOutput(it.stdout) }
                ?: SessionDistillationEngine.buildFallbackDistillation(routine.title, items)
            app.workspaceManager.appendDailyLog(
                dateStr = SessionDistillationEngine.todayDateStr(),
                heading = SessionDistillationEngine.currentTimeHeading(routine.title, targetLabel),
                bodyMarkdown = distilled.dailySummaryMarkdown,
            )
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { Log.w(TAG, "Optional routine auto-distillation skipped: ${err.message}") }
        }
    }

    private fun resolveRoutineModelId(app: AgyntApp, routine: RoutineRecord): String? {
        if ((routine.targetMode == ConversationRecord.MODE_PROJECT_SSH ||
                routine.targetMode == ConversationRecord.MODE_PROJECT_CLOUD) &&
            !routine.projectId.isNullOrBlank()
        ) {
            val projectModel = runCatching { app.remoteHostStore.getProject(routine.projectId)?.defaultModel }.getOrNull()
            if (!projectModel.isNullOrBlank()) return projectModel
        }
        return runCatching { app.personaStore.getPersonaBySlug(routine.personaSlug)?.defaultModelId }.getOrNull()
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

    internal suspend fun executeRoutineForTesting(
        app: AgyntApp,
        routineId: String,
        forceRun: Boolean,
        eventContext: RoutineEventContext? = null,
    ) {
        val routine = app.routineStore.getRoutine(routineId) ?: return
        val nowIso = ConversationStore.nowIso()
        if (!forceRun && !meetsConstraints(routine.requireWifi, routine.requireCharging)) {
            handleUnmetConstraints(
                app = app,
                routine = routine,
                nowIso = nowIso,
                eventContextJson = eventContext?.toJson(),
            )
            return
        }
        if (!forceRun && maybeDeferRoutineForQuota(app, routine, nowIso)) {
            return
        }
        if (routine.queuedConstraintsUntilIso != null) {
            app.routineStore.setRoutineQueuedConstraintsUntil(routine.routineId, null)
        }
        runRoutineAndRecord(app, routine, eventContext)
    }

    internal suspend fun runQueuedPromptNowForTesting(app: AgyntApp, queuedPromptId: String) {
        runQueuedPromptById(app, queuedPromptId)
    }

    private suspend fun runQueuedPromptById(app: AgyntApp, queuedPromptId: String) {
        val queued = app.queuedPromptStore.getPrompt(queuedPromptId) ?: return
        val runnable = when (queued.status) {
            QueuedPromptRecord.STATUS_PENDING -> queued
            QueuedPromptRecord.STATUS_FAILED -> {
                if (!app.queuedPromptStore.requeueFailedToPending(queued.promptId)) return
                queued.copy(status = QueuedPromptRecord.STATUS_PENDING, lastError = null)
            }
            else -> return
        }
        executeAndDeliverQueuedPrompt(app, runnable)
        runCatching { QuotaSyncCoordinator.refreshIfEligible(app, force = false) }
    }

    private suspend fun handleQuotaResetDrain(app: AgyntApp) {
        val nowMs = QuotaSyncCoordinator.clockMs()
        val activePromptIds = synchronized(stateLock) { activeQueuedPromptIds.toSet() }
        val recoveredCount = app.queuedPromptStore.resetAllRunningToPending(
            queueReason = QueuedPromptRecord.REASON_QUOTA_RESET,
            excludePromptIds = activePromptIds,
        )
        if (recoveredCount > 0) {
            app.onQuotaQueueChanged?.invoke(null)
        }
        // Re-verify fresh quota before draining queued prompts or deferred routines.
        val refreshOutcome = QuotaSyncCoordinator.refreshIfEligible(app, force = true)
        val freshSnapshot = refreshOutcome.snapshot
        if (freshSnapshot == null) {
            QuotaResetScheduler.scheduleRetryBackoffAlarm(app, nowMs)
            return
        }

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
                        handleUnmetConstraints(
                            app = app,
                            routine = routine,
                            nowIso = ConversationStore.nowIso(),
                            eventContextJson = null,
                            afterQuotaReset = true,
                        )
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
        synchronized(stateLock) { activeQueuedPromptIds.add(prompt.promptId) }
        app.onQuotaQueueChanged?.invoke(prompt.conversationId)
        try {
            val execOutput = executeQueuedPromptOverride?.invoke(app, prompt)
                ?: executeQueuedPrompt(app, prompt)
            val parsed = if (execOutput.conversationMode == ConversationRecord.MODE_PROJECT_CLOUD) {
                parseCloudOneShotOutput(execOutput.stdout)
            } else {
                RoutineOutputParser.parse(execOutput.stdout)
            }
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
            if (t is CancellationException) {
                withContext(NonCancellable) {
                    runCatching { app.queuedPromptStore.resetRunningToPending(prompt.promptId) }
                    runCatching { app.onQuotaQueueChanged?.invoke(prompt.conversationId) }
                }
                throw t
            }
            val err = SecretRedactor.redact(t.message ?: t::class.java.simpleName).take(240)
            app.queuedPromptStore.markFailed(prompt.promptId, err)
            notifyRoutineFailure(app, prompt.promptId, prompt.conversationTitle.ifBlank { "Queued prompt" }, err)
            app.onQuotaQueueChanged?.invoke(prompt.conversationId)
        } finally {
            synchronized(stateLock) { activeQueuedPromptIds.remove(prompt.promptId) }
        }
    }

    internal fun parseCloudOneShotOutput(rawStdout: String): ParsedRoutineOutput {
        val trimmed = rawStdout.trim()
        if (trimmed.isEmpty()) {
            return ParsedRoutineOutput(
                conversationId = null,
                text = "",
                isSilent = false,
                cliStatus = null,
                isEmpty = true,
            )
        }
        var conversationId: String? = null
        var finalResponse: String? = null
        val streamedDeltas = StringBuilder()
        var parsedAnyEvent = false

        for (line in trimmed.lineSequence()) {
            val event = CloudStreamJsonParser.parseLine(line) ?: continue
            parsedAnyEvent = true
            event.conversationId?.takeIf { it.isNotBlank() }?.let { conversationId = it }
            event.textDelta?.let { streamedDeltas.append(it) }
            event.finalResponse?.takeIf { it.isNotBlank() }?.let { finalResponse = it }
        }

        if (!parsedAnyEvent) {
            return RoutineOutputParser.parse(rawStdout)
        }

        val text = (finalResponse ?: streamedDeltas.toString()).trim()
        return ParsedRoutineOutput(
            conversationId = conversationId,
            text = text,
            isSilent = false,
            cliStatus = null,
            isEmpty = text.isEmpty(),
        )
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
                modelId = prompt.modelId,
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

        if (prompt.mode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val existingConv = app.conversationStore.getConversation(prompt.conversationId)
            val rawProject = prompt.workspacePath.trim()
                .ifEmpty { existingConv?.workspacePath?.trim().orEmpty() }
            val projectName = rawProject.takeIf { it.isNotEmpty() && it != "default" }
            val remoteConversationId = existingConv?.acpSessionId?.takeIf { it.isNotBlank() }
            val cloudCmd = CloudCommandBuilder.buildCommand(
                promptText = prompt.promptText,
                projectName = projectName,
                conversationId = remoteConversationId,
                modelId = prompt.modelId,
            )
            val res = prootOneShotOverride?.invoke(cloudCmd) ?: app.runtimeManager.runProotOneShot(
                command = cloudCmd,
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 180_000L,
            )
            return RoutineExecOutput(
                exitCode = res.exitCode,
                stdout = res.stdout,
                stderr = res.stderr,
                timedOut = res.timedOut,
                conversationMode = ConversationRecord.MODE_PROJECT_CLOUD,
                hostId = null,
                projectId = prompt.projectId,
                workspacePath = prompt.workspacePath,
                agentId = prompt.agentId,
            )
        }

        val agentName = prompt.agentId?.takeIf { it.isNotBlank() } ?: AgyCliContract.GUEST_AGENT_NAME
        val isolatedMcpConfig = app.createIsolatedMcpConfigFile(
            personaSlug = agentName,
            loopbackServer = app.mcpServer,
            prefix = "queued_mcp",
        )
        val localCmd = RoutineCommandBuilder.buildCommand(
            prompt = prompt.promptText,
            agentName = agentName,
            modelId = prompt.modelId,
        )
        val res = try {
            prootOneShotOverride?.invoke(localCmd) ?: app.runtimeManager.runProotOneShot(
                command = localCmd,
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 180_000L,
                extraBindMounts = listOf(isolatedMcpConfig to AgyCliContract.GUEST_MCP_CONFIG_FILE),
            )
        } finally {
            runCatching { isolatedMcpConfig.delete() }
        }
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
            if (timedOut.get() || destroyed.get()) return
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
        routineConversationId: String,
    ): RoutineExecOutput {
        val boundSlug = routine.personaSlug.trim().ifEmpty { BuiltinPersonas.SLUG_AGYNT }
        val persona = runCatching { app.personaStore.getPersonaBySlug(boundSlug) }.getOrNull()
            ?: runCatching { app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT) }.getOrNull()
        val routineAgentSlug = persona?.slug ?: BuiltinPersonas.SLUG_AGYNT
        val personaInstructions = runCatching {
            app.workspaceManager.readPersonaInstructions(routineAgentSlug)
        }.getOrDefault("").trim().takeIf { it.isNotEmpty() }

        if (routine.targetMode == ConversationRecord.MODE_PROJECT_CLOUD) {
            val projectId = routine.projectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("Cloud Agent routine has no pinned project configured.")
            val project = app.remoteHostStore.getProject(projectId)
                ?: throw IllegalStateException("Pinned Cloud Agent project was deleted or not found.")
            val projectName = project.workspacePath.trim()
                .takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
            val isolatedMcpConfig = app.createIsolatedMcpConfigFile(
                personaSlug = routineAgentSlug,
                loopbackServer = null,
                prefix = "cloud_routine_mcp",
            )
            val res = try {
                app.runtimeManager.runProotOneShot(
                    command = CloudCommandBuilder.buildCommand(
                        promptText = effectivePrompt,
                        projectName = projectName,
                        conversationId = null,
                        personaInstructions = personaInstructions,
                        thoughtLevel = persona?.defaultThoughtLevel,
                    ),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 180_000L,
                    extraBindMounts = listOf(isolatedMcpConfig to AgyCliContract.GUEST_MCP_CONFIG_FILE),
                )
            } finally {
                runCatching { isolatedMcpConfig.delete() }
            }
            return RoutineExecOutput(
                exitCode = res.exitCode,
                stdout = normalizeCloudRoutineStdout(res.stdout),
                stderr = res.stderr,
                timedOut = res.timedOut,
                conversationMode = ConversationRecord.MODE_PROJECT_CLOUD,
                hostId = null,
                projectId = project.projectId,
                workspacePath = project.workspacePath,
                agentId = routineAgentSlug,
            )
        }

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

            val promptWithPersona = if (personaInstructions != null) {
                SshExecAcpTransport.prependPersonaInstructions(effectivePrompt, personaInstructions)
            } else {
                effectivePrompt
            }
            val remoteCmd = RoutineCommandBuilder.buildRemoteShellCommand(
                agyBinPath = host.agyBinPath,
                workspacePath = project.workspacePath,
                prompt = promptWithPersona,
                agentName = project.defaultAgent,
                thoughtLevel = persona?.defaultThoughtLevel,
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
                agentId = routineAgentSlug,
            )
        }

        app.mcpInitJob.join()
        val startIso = ConversationStore.nowIso()
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = routineConversationId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                title = routine.title,
                preview = routine.prompt.take(120),
                status = "streaming",
                agentId = routineAgentSlug,
                updatedAt = startIso,
                createdAt = startIso,
            ),
        )
        app.remoteOrchestrationCoordinator.beginHeadlessParentTurn(routineConversationId)
        val stagedActionIds = java.util.Collections.synchronizedList(mutableListOf<String>())
        val routineMcpServer = app.createPersonaScopedMcpServer(
            personaSlug = routineAgentSlug,
            allowInteractiveUi = false,
            onStageAction = { proposal ->
                val actionId = "staged_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                val nowMs = stagedActionClockMs()
                val matcherJson = if (proposal.allowSavedRule) {
                    PermissionRuleMatcher.extractMatcherJson(proposal.toolName, proposal.rawArgsJson)
                } else {
                    null
                }
                val record = StagedActionRecord(
                    actionId = actionId,
                    inboxItemId = null,
                    routineId = routine.routineId,
                    toolName = proposal.toolName,
                    headline = proposal.headline,
                    summary = proposal.summary,
                    rawArgsJson = proposal.rawArgsJson,
                    matcherJson = matcherJson,
                    allowSavedRule = proposal.allowSavedRule,
                    status = StagedActionRecord.STATUS_PENDING,
                    createdAt = Instant.ofEpochMilli(nowMs).toString(),
                    expiresAtMs = nowMs + stagedActionExpirationWindowMs,
                )
                app.routineStore.insertStagedAction(record)
                stagedActionIds.add(actionId)
                true
            },
        )
        routineMcpServer.start()
        val isolatedMcpConfig = app.createIsolatedMcpConfigFile(
            personaSlug = routineAgentSlug,
            loopbackServer = routineMcpServer,
            prefix = "routine_mcp",
        )
        val res = try {
            app.runtimeManager.runProotOneShot(
                command = RoutineCommandBuilder.buildCommand(effectivePrompt, agentName = routineAgentSlug),
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 180_000L,
                extraBindMounts = listOf(isolatedMcpConfig to AgyCliContract.GUEST_MCP_CONFIG_FILE),
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { app.remoteOrchestrationCoordinator.endHeadlessParentTurn(routineConversationId) }
                runCatching { routineMcpServer.stop() }
                runCatching { isolatedMcpConfig.delete() }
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
            stagedActionIds = synchronized(stagedActionIds) { stagedActionIds.toList() },
        )
    }

    private fun normalizeCloudRoutineStdout(rawStdout: String): String {
        val trimmed = rawStdout.trim()
        if (trimmed.isEmpty()) return rawStdout
        var conversationId: String? = null
        val deltas = StringBuilder()
        var finalResponse: String? = null
        var parsedAnyEvent = false
        for (line in trimmed.lineSequence()) {
            val ev = CloudStreamJsonParser.parseLine(line) ?: continue
            parsedAnyEvent = true
            ev.conversationId?.let { conversationId = it }
            ev.textDelta?.let { deltas.append(it) }
            ev.finalResponse?.let { finalResponse = it }
        }
        val responseText = finalResponse?.takeIf { it.isNotBlank() } ?: deltas.toString().takeIf { it.isNotBlank() }
        if (!parsedAnyEvent || responseText == null) {
            return rawStdout
        }
        return buildJsonObject {
            conversationId?.let { put("conversation_id", it) }
            put("response", responseText)
            put("status", "SUCCESS")
        }.toString()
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
        meetsConstraintsOverride?.let { return it(requireWifi, requireCharging) }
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
        destroyed.set(true)
        serviceScope.cancel()
        synchronized(stateLock) {
            activeJobs.clear()
            activeRuns.clear()
            activeRoutineIds.clear()
            activeQueuedPromptIds.clear()
        }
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
        const val EXTRA_EVENT_CONTEXT_JSON = "event_context_json"
        const val EXTRA_FROM_CONSTRAINT_QUEUE = "from_constraint_queue"

        @Volatile
        internal var serviceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ContextCompat.startForegroundService(ctx, intent)
        }

        @Volatile
        internal var meetsConstraintsOverride: ((Boolean, Boolean) -> Boolean)? = null

        @Volatile
        internal var stopServiceStarter: (Context, Intent) -> Unit = { ctx, intent ->
            ctx.startService(intent)
        }

        @Volatile
        internal var executeRoutineOverride: (suspend (AgyntApp, RoutineRecord, String) -> RoutineExecOutput)? = null

        internal fun interpolateRoutinePrompt(
            app: AgyntApp,
            routine: RoutineRecord,
            now: Instant = Instant.now(),
            zoneId: java.time.ZoneId = RoutineScheduler.resolveZoneId(routine.timezoneId),
        ): String {
            if (!routine.prompt.contains("{{")) return routine.prompt
            val boundSlug = routine.personaSlug.trim().ifEmpty { BuiltinPersonas.SLUG_AGYNT }
            val persona = runCatching { app.personaStore.getPersonaBySlug(boundSlug) }.getOrNull()
                ?: runCatching { app.personaStore.getPersonaBySlug(BuiltinPersonas.SLUG_AGYNT) }.getOrNull()
            val variableContext = if (persona != null) {
                PromptVariableContext.forPersona(
                    persona = persona,
                    activeModelId = persona.defaultModelId,
                    now = now,
                    zoneId = zoneId,
                )
            } else {
                PromptVariableContext(
                    now = now,
                    zoneId = zoneId,
                    personaName = boundSlug.ifBlank { "Agynt" },
                )
            }
            return PromptVariableEngine.interpolate(routine.prompt, variableContext)
        }

        @Volatile
        internal var executeQueuedPromptOverride: (suspend (AgyntApp, QueuedPromptRecord) -> RoutineExecOutput)? = null

        @Volatile
        var stagedActionExpirationWindowMs: Long = StagedActionRecord.DEFAULT_EXPIRATION_MS

        @Volatile
        internal var stagedActionClockMs: () -> Long = { System.currentTimeMillis() }

        @Volatile
        internal var prootOneShotOverride: ((List<String>) -> ProcessResult)? = null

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
            eventContextJson: String? = null,
            fromConstraintQueue: Boolean = false,
        ): Throwable? {
            val intent = Intent(context, RoutineRunnerService::class.java).apply {
                putExtra(EXTRA_ROUTINE_ID, routineId)
                putExtra(EXTRA_FORCE_RUN, forceRun)
                if (!eventContextJson.isNullOrBlank()) {
                    putExtra(EXTRA_EVENT_CONTEXT_JSON, eventContextJson)
                }
                if (fromConstraintQueue) {
                    putExtra(EXTRA_FROM_CONSTRAINT_QUEUE, true)
                }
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
