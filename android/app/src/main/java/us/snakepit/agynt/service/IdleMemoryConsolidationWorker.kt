package us.snakepit.agynt.service

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.memory.MemoryConsolidationEngine
import us.snakepit.agynt.memory.MemoryConsolidationProposal
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.runtime.RoutineQuotaDecision
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker that stages review-first memory consolidation proposals
 * passively while the phone is idle on unmetered Wi-Fi and charging, gated by
 * 5-hour quota health and new daily log activity.
 *
 * Guardrails:
 * - Never writes directly to `MEMORY.md` or `projects/<slug>/MEMORY.md`.
 * - Defers when 5-hour quota is CRITICAL via [QuotaPolicyEngine.evaluateRoutineDeferral].
 * - Skips when no new daily log content exists since the last idle run.
 */
class IdleMemoryConsolidationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? AgyntApp ?: return Result.success()
        app.preferences.hydrate()
        if (!app.preferences.autoConsolidateIdle.value) {
            return Result.success()
        }

        val nowMs = IdleMemoryConsolidationScheduler.clockMs()
        val quotaSnapshot = IdleMemoryConsolidationScheduler.quotaSnapshotProvider(app)
        val quotaDecision = QuotaPolicyEngine.evaluateRoutineDeferral(
            snapshot = quotaSnapshot,
            modelId = null,
            nowMs = nowMs,
        )
        if (quotaDecision is RoutineQuotaDecision.Defer) {
            runCatching {
                Log.i(TAG, "Deferring idle memory consolidation: ${quotaDecision.summary}")
            }
            return Result.retry()
        }

        val workspaceManager = app.workspaceManager
        val dailyLogs = runCatching { workspaceManager.listRecentDailyLogContents(limit = 7) }
            .getOrDefault(emptyList())
        if (dailyLogs.isEmpty()) {
            return Result.success()
        }

        val watermark = MemoryConsolidationEngine.computeDailyLogsWatermark(dailyLogs)
        val previousWatermark = app.preferences.lastIdleConsolidationWatermark.value
        if (watermark.isNotEmpty() && watermark == previousWatermark) {
            return Result.success()
        }

        val memoryMarkdown = runCatching { workspaceManager.readFile("MEMORY.md") }.getOrDefault("")
        val projectMemories = runCatching { workspaceManager.listProjectMemoryContents() }
            .getOrDefault(emptyList())
        val existingSlugs = runCatching { workspaceManager.listSkills().map { it.slug }.toSet() }
            .getOrDefault(emptySet())

        val proposal = IdleMemoryConsolidationScheduler.consolidationRunner(
            app,
            memoryMarkdown,
            projectMemories,
            dailyLogs,
            existingSlugs,
        ) ?: return Result.success()

        app.preferences.setLastIdleConsolidationWatermark(watermark)

        if (!proposal.isEmpty) {
            val staged = proposal.copy(
                stagedAtMs = nowMs,
                source = MemoryConsolidationEngine.SOURCE_IDLE,
            )
            runCatching {
                workspaceManager.saveStagedConsolidationProposal(staged)
                app.onStagedConsolidationChanged?.invoke()
            }.onFailure { t ->
                runCatching {
                    Log.w(TAG, "Failed to save staged consolidation proposal: ${t.message}")
                }
            }
        }

        return Result.success()
    }

    companion object {
        private const val TAG = "IdleMemoryConsolidation"
    }
}

/**
 * Schedules or cancels periodic [IdleMemoryConsolidationWorker] work gated by
 * unmetered Wi-Fi and charging constraints via [RoutineConstraintQueue.buildConstraints].
 */
object IdleMemoryConsolidationScheduler {
    private const val TAG = "IdleMemoryConsolidation"
    const val UNIQUE_WORK_NAME = "agynt_idle_memory_consolidation"
    const val WORK_TAG = "agynt_idle_memory_consolidation"
    const val REPEAT_INTERVAL_HOURS = 6L

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var workManagerProvider: (Context) -> WorkManager? = { ctx ->
        runCatching { WorkManager.getInstance(ctx) }.onFailure { t ->
            runCatching {
                Log.w(TAG, "WorkManager unavailable (${t::class.java.simpleName}): ${t.message}")
            }
        }.getOrNull()
    }

    @Volatile
    internal var quotaSnapshotProvider: (AgyntApp) -> AgyQuotaSnapshot? = { app ->
        QuotaSyncCoordinator.currentCachedSnapshot(app)
    }

    @Volatile
    internal var consolidationRunner: suspend (
        app: AgyntApp,
        memoryMarkdown: String,
        projectMemories: List<Pair<String, String>>,
        dailyLogs: List<Pair<String, String>>,
        existingSkillSlugs: Set<String>,
    ) -> MemoryConsolidationProposal? = { app, memoryMarkdown, projectMemories, dailyLogs, existingSkillSlugs ->
        val prompt = MemoryConsolidationEngine.buildConsolidationPrompt(
            memoryMarkdown = memoryMarkdown,
            dailyLogs = dailyLogs,
            existingSkillSlugs = existingSkillSlugs,
            projectMemories = projectMemories,
        )
        val execResult = runCatching {
            app.runtimeManager.runProotOneShot(
                command = MemoryConsolidationEngine.buildCommand(prompt),
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 120_000L,
            )
        }.getOrNull()
        execResult
            ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
            ?.let {
                MemoryConsolidationEngine.parseConsolidationOutput(
                    rawStdout = it.stdout,
                    sourceDailyFiles = dailyLogs.map { (path, _) -> path },
                    existingSkillSlugs = existingSkillSlugs,
                )
            }
            ?: MemoryConsolidationEngine.buildFallbackProposal(
                memoryMarkdown = memoryMarkdown,
                dailyLogs = dailyLogs,
                projectMemories = projectMemories,
            )
    }

    fun buildIdleConstraints(): Constraints = RoutineConstraintQueue.buildConstraints(
        requireWifi = true,
        requireCharging = true,
    )

    fun sync(context: Context, enabled: Boolean): Boolean {
        val wm = workManagerProvider(context) ?: return false
        if (!enabled) {
            runCatching { wm.cancelUniqueWork(UNIQUE_WORK_NAME) }
            return false
        }
        val request = PeriodicWorkRequestBuilder<IdleMemoryConsolidationWorker>(
            REPEAT_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(buildIdleConstraints())
            .addTag(WORK_TAG)
            .build()
        return runCatching {
            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
            true
        }.onFailure { t ->
            runCatching {
                Log.w(TAG, "Failed to schedule idle memory consolidation: ${t.message}")
            }
        }.getOrDefault(false)
    }

    internal fun resetForTesting() {
        clockMs = { System.currentTimeMillis() }
        workManagerProvider = { ctx ->
            runCatching { WorkManager.getInstance(ctx) }.getOrNull()
        }
        quotaSnapshotProvider = { app ->
            QuotaSyncCoordinator.currentCachedSnapshot(app)
        }
        consolidationRunner = { app, memoryMarkdown, projectMemories, dailyLogs, existingSkillSlugs ->
            val prompt = MemoryConsolidationEngine.buildConsolidationPrompt(
                memoryMarkdown = memoryMarkdown,
                dailyLogs = dailyLogs,
                existingSkillSlugs = existingSkillSlugs,
                projectMemories = projectMemories,
            )
            val execResult = runCatching {
                app.runtimeManager.runProotOneShot(
                    command = MemoryConsolidationEngine.buildCommand(prompt),
                    guestCwd = AgyCliContract.GUEST_WORKSPACE,
                    timeoutMs = 120_000L,
                )
            }.getOrNull()
            execResult
                ?.takeIf { !it.timedOut && it.stdout.isNotBlank() }
                ?.let {
                    MemoryConsolidationEngine.parseConsolidationOutput(
                        rawStdout = it.stdout,
                        sourceDailyFiles = dailyLogs.map { (path, _) -> path },
                        existingSkillSlugs = existingSkillSlugs,
                    )
                }
                ?: MemoryConsolidationEngine.buildFallbackProposal(
                    memoryMarkdown = memoryMarkdown,
                    dailyLogs = dailyLogs,
                    projectMemories = projectMemories,
                )
        }
    }
}
