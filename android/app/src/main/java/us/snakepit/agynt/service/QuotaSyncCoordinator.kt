package us.snakepit.agynt.service

import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.widget.AgyntWidgets
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class QuotaRefreshOutcome(
    val snapshot: AgyQuotaSnapshot?,
    val throttled: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Coordinates throttled opportunistic and forced `agy usage --json` refreshes across
 * ViewModel turns, background routines, and reset-window alarms.
 */
object QuotaSyncCoordinator {
    private val refreshInFlight = AtomicBoolean(false)
    private val lastAttemptEpochMs = AtomicLong(0L)

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var quotaRunner: (AgyntApp) -> ProcessResult = { app ->
        app.runtimeManager.runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
            guestCwd = AgyCliContract.GUEST_WORKSPACE,
            timeoutMs = 25_000L,
        )
    }

    fun refreshIfEligible(
        app: AgyntApp,
        force: Boolean = false,
    ): QuotaRefreshOutcome {
        val nowMs = clockMs()
        if (!force) {
            if (!app.preferences.quotaAutoSyncEnabled.value) {
                return QuotaRefreshOutcome(snapshot = currentCachedSnapshot(app), throttled = true)
            }
            val eligible = QuotaPolicyEngine.shouldRunOpportunisticRefresh(
                lastFetchedAtIso = app.preferences.cachedQuotaFetchedAt.value,
                lastAttemptEpochMs = lastAttemptEpochMs.get(),
                nowMs = nowMs,
            )
            if (!eligible) {
                return QuotaRefreshOutcome(snapshot = currentCachedSnapshot(app), throttled = true)
            }
        }

        if (!refreshInFlight.compareAndSet(false, true)) {
            return QuotaRefreshOutcome(snapshot = currentCachedSnapshot(app), throttled = true)
        }
        lastAttemptEpochMs.set(nowMs)
        return try {
            val res = quotaRunner(app)
            val nowIso = Instant.ofEpochMilli(nowMs).toString()
            val parsed = if (res.exitCode == 0) AgyQuotaParser.parse(res.stdout, nowIso) else null
            if (parsed != null) {
                app.preferences.saveQuotaSnapshot(res.stdout, nowIso)
                app.preferences.resetQuotaRefreshBackoffAttempts()
                QuotaResetScheduler.syncResetAlarm(app, parsed, nowMs)
                runCatching { AgyntWidgets.refreshAll(app) }
                QuotaRefreshOutcome(snapshot = parsed)
            } else {
                val err = res.stderr.trim().take(160).ifBlank { "Could not read quota usage." }
                QuotaRefreshOutcome(snapshot = null, errorMessage = err)
            }
        } catch (t: Throwable) {
            QuotaRefreshOutcome(snapshot = null, errorMessage = t.message ?: "Quota refresh failed.")
        } finally {
            refreshInFlight.set(false)
        }
    }

    fun currentCachedSnapshot(app: AgyntApp): AgyQuotaSnapshot? {
        val raw = app.preferences.cachedQuotaJson.value ?: return null
        return AgyQuotaParser.parse(raw, app.preferences.cachedQuotaFetchedAt.value)
    }

    internal fun resetForTesting() {
        refreshInFlight.set(false)
        lastAttemptEpochMs.set(0L)
        clockMs = { System.currentTimeMillis() }
        quotaRunner = { app ->
            app.runtimeManager.runProotOneShot(
                command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
                guestCwd = AgyCliContract.GUEST_WORKSPACE,
                timeoutMs = 25_000L,
            )
        }
    }
}
