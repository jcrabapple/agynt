package us.snakepit.agynt.service

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.RoutineRecord
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker that executes a deferred routine once required Wi-Fi and/or
 * charging constraints become true before its expiry window ends.
 */
class DeferredRoutineWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val routineId = inputData.getString(KEY_ROUTINE_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.success()
        val expiresAtMs = inputData.getLong(KEY_EXPIRES_AT_MS, 0L)
        val eventContextJson = inputData.getString(KEY_EVENT_CONTEXT_JSON)
        val app = applicationContext as? AgyntApp ?: return Result.success()

        val routine = app.routineStore.getRoutine(routineId) ?: return Result.success()
        if (!routine.enabled) {
            app.routineStore.setRoutineQueuedConstraintsUntil(routineId, null)
            return Result.success()
        }

        val nowMs = RoutineConstraintQueue.clockMs()
        if (expiresAtMs > 0L && nowMs > expiresAtMs) {
            val summary = "Expired: required device constraints were not met before the deadline."
            app.routineStore.setRoutineQueuedConstraintsUntil(routineId, null)
            app.routineStore.recordRunResult(
                routineId = routineId,
                runAtIso = ConversationStore.nowIso(),
                status = STATUS_EXPIRED_CONSTRAINTS,
                summary = summary,
                conversationId = null,
            )
            app.onRoutineFinished?.invoke(routineId, routine.title, STATUS_EXPIRED_CONSTRAINTS, summary)
            return Result.success()
        }

        app.routineStore.setRoutineQueuedConstraintsUntil(routineId, null)
        val startErr = RoutineConstraintQueue.routineStarter(
            app,
            routineId,
            eventContextJson,
            true,
        )
        return if (startErr != null && runAttemptCount < 2) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        const val KEY_ROUTINE_ID = "routine_id"
        const val KEY_EXPIRES_AT_MS = "expires_at_ms"
        const val KEY_EVENT_CONTEXT_JSON = "event_context_json"
        const val STATUS_EXPIRED_CONSTRAINTS = "expired_constraints"
    }
}

/**
 * WorkManager worker that listens for device state transitions (Wi-Fi connected,
 * charging connected, or both) for routines configured with `triggerKind = device_state`.
 */
class DeviceStateRoutineWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val routineId = inputData.getString(KEY_ROUTINE_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.success()
        val stateKind = inputData.getString(KEY_DEVICE_STATE)
            ?: RoutineRecord.DEVICE_STATE_WIFI_CONNECTED
        val app = applicationContext as? AgyntApp ?: return Result.success()

        val routine = app.routineStore.getRoutine(routineId) ?: return Result.success()
        if (!routine.enabled || routine.triggerKind != RoutineRecord.TRIGGER_KIND_DEVICE_STATE) {
            return Result.success()
        }

        RoutineTriggerDispatcher.dispatchDeviceState(
            context = app,
            routineStore = app.routineStore,
            stateKind = stateKind,
            detail = "Device condition met: ${RoutineTriggerDispatcher.formatDeviceStateLabel(stateKind)}",
            routineIdFilter = routineId,
        )

        // Re-arm after cooldown so future transitions continue to trigger without spinning.
        val cooldownMinutes = routine.cooldownMinutes.coerceAtLeast(1)
        RoutineConstraintQueue.syncDeviceStateRoutine(
            context = app,
            routine = routine,
            initialDelayMinutes = cooldownMinutes.toLong(),
        )
        return Result.success()
    }

    companion object {
        const val KEY_ROUTINE_ID = "routine_id"
        const val KEY_DEVICE_STATE = "device_state"
    }
}

/**
 * Manages WorkManager-backed constraint-deferred routine runs and reactive
 * `device_state` routine triggers.
 */
object RoutineConstraintQueue {
    private const val TAG = "RoutineConstraintQueue"
    const val STATUS_QUEUED_CONSTRAINTS = "queued_constraints"

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var routineStarter: (Context, String, String?, Boolean) -> Throwable? = { ctx, routineId, eventContextJson, fromQueue ->
        RoutineRunnerService.start(
            context = ctx,
            routineId = routineId,
            forceRun = false,
            eventContextJson = eventContextJson,
            fromConstraintQueue = fromQueue,
        )
    }

    @Volatile
    internal var workManagerProvider: (Context) -> WorkManager? = { ctx ->
        runCatching { WorkManager.getInstance(ctx) }.onFailure { t ->
            runCatching {
                Log.w(TAG, "WorkManager unavailable (${t::class.java.simpleName}): ${t.message}")
            }
        }.getOrNull()
    }

    fun deferredWorkName(routineId: String): String = "agynt_deferred_routine_$routineId"

    fun deviceStateWorkName(routineId: String): String = "agynt_device_state_routine_$routineId"

    fun buildConstraints(requireWifi: Boolean, requireCharging: Boolean): Constraints {
        val builder = Constraints.Builder()
        if (requireWifi) {
            builder.setRequiredNetworkType(NetworkType.UNMETERED)
        }
        if (requireCharging) {
            builder.setRequiresCharging(true)
        }
        return builder.build()
    }

    fun formatWaitingLabel(requireWifi: Boolean, requireCharging: Boolean): String = when {
        requireWifi && requireCharging -> "Wi-Fi and charging"
        requireWifi -> "Wi-Fi"
        requireCharging -> "charging"
        else -> "device constraints"
    }

    fun enqueueConstraintDeferred(
        context: Context,
        routine: RoutineRecord,
        expiresAtMs: Long,
        eventContextJson: String? = null,
    ): Boolean {
        val wm = workManagerProvider(context) ?: return false
        val constraints = buildConstraints(
            requireWifi = routine.requireWifi,
            requireCharging = routine.requireCharging,
        )
        val inputData = Data.Builder()
            .putString(DeferredRoutineWorker.KEY_ROUTINE_ID, routine.routineId)
            .putLong(DeferredRoutineWorker.KEY_EXPIRES_AT_MS, expiresAtMs)
            .apply {
                if (!eventContextJson.isNullOrBlank()) {
                    putString(DeferredRoutineWorker.KEY_EVENT_CONTEXT_JSON, eventContextJson)
                }
            }
            .build()
        val request = OneTimeWorkRequestBuilder<DeferredRoutineWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .addTag("agynt_deferred_routine")
            .build()
        return runCatching {
            wm.enqueueUniqueWork(
                deferredWorkName(routine.routineId),
                ExistingWorkPolicy.REPLACE,
                request,
            )
            true
        }.onFailure { t ->
            runCatching {
                Log.w(TAG, "Failed to enqueue deferred routine ${routine.routineId}: ${t.message}")
            }
        }.getOrDefault(false)
    }

    fun syncDeviceStateRoutine(
        context: Context,
        routine: RoutineRecord,
        initialDelayMinutes: Long = 0L,
    ): Boolean {
        val wm = workManagerProvider(context) ?: return false
        if (!routine.enabled || routine.triggerKind != RoutineRecord.TRIGGER_KIND_DEVICE_STATE) {
            runCatching { wm.cancelUniqueWork(deviceStateWorkName(routine.routineId)) }
            return false
        }
        val stateKind = routine.triggerFilter.trim().ifEmpty { RoutineRecord.DEVICE_STATE_WIFI_CONNECTED }
        val requireWifi = routine.requireWifi ||
            stateKind == RoutineRecord.DEVICE_STATE_WIFI_CONNECTED ||
            stateKind == RoutineRecord.DEVICE_STATE_WIFI_AND_CHARGING
        val requireCharging = routine.requireCharging ||
            stateKind == RoutineRecord.DEVICE_STATE_CHARGING_CONNECTED ||
            stateKind == RoutineRecord.DEVICE_STATE_WIFI_AND_CHARGING

        val constraints = buildConstraints(requireWifi = requireWifi, requireCharging = requireCharging)
        val inputData = Data.Builder()
            .putString(DeviceStateRoutineWorker.KEY_ROUTINE_ID, routine.routineId)
            .putString(DeviceStateRoutineWorker.KEY_DEVICE_STATE, stateKind)
            .build()
        val requestBuilder = OneTimeWorkRequestBuilder<DeviceStateRoutineWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .addTag("agynt_device_state_routine")
        if (initialDelayMinutes > 0L) {
            requestBuilder.setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
        }
        return runCatching {
            wm.enqueueUniqueWork(
                deviceStateWorkName(routine.routineId),
                ExistingWorkPolicy.REPLACE,
                requestBuilder.build(),
            )
            true
        }.onFailure { t ->
            runCatching {
                Log.w(TAG, "Failed to sync device-state routine ${routine.routineId}: ${t.message}")
            }
        }.getOrDefault(false)
    }

    fun cancelRoutineWork(context: Context, routineId: String) {
        val wm = workManagerProvider(context) ?: return
        runCatching { wm.cancelUniqueWork(deferredWorkName(routineId)) }
        runCatching { wm.cancelUniqueWork(deviceStateWorkName(routineId)) }
    }

    fun computeExpiryIso(expiresAtMs: Long): String = Instant.ofEpochMilli(expiresAtMs).toString()

    internal fun resetForTesting() {
        clockMs = { System.currentTimeMillis() }
        routineStarter = { ctx, routineId, eventContextJson, fromQueue ->
            RoutineRunnerService.start(
                context = ctx,
                routineId = routineId,
                forceRun = false,
                eventContextJson = eventContextJson,
                fromConstraintQueue = fromQueue,
            )
        }
        workManagerProvider = { ctx ->
            runCatching { WorkManager.getInstance(ctx) }.getOrNull()
        }
    }
}
