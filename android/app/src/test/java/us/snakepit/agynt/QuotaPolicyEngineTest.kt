package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.ConfigChoice
import us.snakepit.agynt.acp.ConfigOption
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaPolicyEngine
import us.snakepit.agynt.runtime.RoutineQuotaDecision
import java.time.Instant

class QuotaPolicyEngineTest {

    private val baseNowMs = Instant.parse("2026-06-01T12:00:00Z").toEpochMilli()

    private fun bucket(
        id: String,
        pct: Double,
        resetIso: String?,
        window: String = "5h",
    ) = QuotaBucketSnapshot(
        id = id,
        name = id,
        window = window,
        remainingPercent = pct,
        resetTimeIso = resetIso,
        tier = AgyQuotaParser.tierFor(pct),
    )

    private fun modelConfigOption(current: String): List<ConfigOption> = listOf(
        ConfigOption(
            id = "model",
            name = "Model",
            category = "model",
            currentValue = current,
            options = listOf(
                ConfigChoice(value = "claude-sonnet-4-5", name = "Claude Sonnet 4.5"),
                ConfigChoice(value = "gemini-2.5-pro", name = "Gemini 2.5 Pro"),
                ConfigChoice(value = "gpt-5", name = "GPT-5"),
            ),
        ),
    )

    @Test
    fun `maps gemini and third-party model identifiers accurately`() {
        assertEquals(QuotaBucketFamily.GEMINI, QuotaPolicyEngine.mapModelToBucketFamily("gemini-2.5-pro"))
        assertEquals(QuotaBucketFamily.GEMINI, QuotaPolicyEngine.mapModelToBucketFamily("Gemini 2.5 Flash"))
        assertEquals(QuotaBucketFamily.THIRD_PARTY, QuotaPolicyEngine.mapModelToBucketFamily("claude-sonnet-4-5"))
        assertEquals(QuotaBucketFamily.THIRD_PARTY, QuotaPolicyEngine.mapModelToBucketFamily("claude-opus-4"))
        assertEquals(QuotaBucketFamily.THIRD_PARTY, QuotaPolicyEngine.mapModelToBucketFamily("gpt-5"))
        assertEquals(QuotaBucketFamily.THIRD_PARTY, QuotaPolicyEngine.mapModelToBucketFamily("o3-mini"))
        assertNull(QuotaPolicyEngine.mapModelToBucketFamily("custom-local-model"))
        assertNull(QuotaPolicyEngine.mapModelToBucketFamily(null))
    }

    @Test
    fun `pre-flight guard triggers on CRITICAL active 5h bucket and offers healthy sibling`() {
        val resetIso = Instant.ofEpochMilli(baseNowMs + (78L * 60_000L)).toString()
        val snapshot = AgyQuotaSnapshot(
            fetchedAtIso = Instant.ofEpochMilli(baseNowMs).toString(),
            geminiFiveHour = bucket("gemini-5h", 82.0, resetIso),
            geminiWeekly = bucket("gemini-weekly", 90.0, null, window = "weekly"),
            thirdPartyFiveHour = bucket("3p-5h", 8.0, resetIso),
            thirdPartyWeekly = bucket("3p-weekly", 64.0, null, window = "weekly"),
        )

        val guard = QuotaPolicyEngine.evaluatePreFlightGuard(
            snapshot = snapshot,
            configOptions = modelConfigOption("claude-sonnet-4-5"),
            nowMs = baseNowMs,
            interceptedPrompt = "Refactor the auth middleware",
        )

        assertNotNull(guard)
        assertEquals(QuotaBucketFamily.THIRD_PARTY, guard!!.activeFamily)
        assertEquals(QuotaBucketFamily.GEMINI, guard.siblingFamily)
        assertTrue(guard.canSwitchToSibling)
        assertEquals("gemini-2.5-pro", guard.siblingModelChoice?.value)
        assertEquals("Switch to Gemini", guard.switchButtonLabel)
        assertEquals("Queue for 1h 18m", guard.queueButtonLabel)
        assertEquals("8.0%", guard.activePercentLabel)
        assertEquals("Gemini 5h is healthy at 82%.", guard.siblingNote)
        assertEquals("Refactor the auth middleware", guard.interceptedPrompt)
    }

    @Test
    fun `pre-flight guard returns null when active 5h bucket is healthy or warning`() {
        val resetIso = Instant.ofEpochMilli(baseNowMs + 3_600_000L).toString()
        val snapshot = AgyQuotaSnapshot(
            fetchedAtIso = Instant.ofEpochMilli(baseNowMs).toString(),
            geminiFiveHour = bucket("gemini-5h", 82.0, resetIso),
            geminiWeekly = null,
            thirdPartyFiveHour = bucket("3p-5h", 25.0, resetIso),
            thirdPartyWeekly = null,
        )

        assertNull(
            QuotaPolicyEngine.evaluatePreFlightGuard(
                snapshot = snapshot,
                configOptions = modelConfigOption("claude-sonnet-4-5"),
                nowMs = baseNowMs,
            ),
        )
    }

    @Test
    fun `pre-flight guard disables sibling switch when both 5h buckets are critical`() {
        val resetIso = Instant.ofEpochMilli(baseNowMs + 1_800_000L).toString()
        val snapshot = AgyQuotaSnapshot(
            fetchedAtIso = Instant.ofEpochMilli(baseNowMs).toString(),
            geminiFiveHour = bucket("gemini-5h", 5.0, resetIso),
            geminiWeekly = null,
            thirdPartyFiveHour = bucket("3p-5h", 8.0, resetIso),
            thirdPartyWeekly = null,
        )

        val guard = QuotaPolicyEngine.evaluatePreFlightGuard(
            snapshot = snapshot,
            configOptions = modelConfigOption("claude-sonnet-4-5"),
            nowMs = baseNowMs,
        )

        assertNotNull(guard)
        assertFalse(guard!!.canSwitchToSibling)
        assertNull(guard.siblingModelChoice)
        assertTrue(guard.siblingNote.contains("Both 5h buckets are critical"))
    }

    @Test
    fun `routine deferral triggers on CRITICAL 5h quota and computes reset wakeup`() {
        val resetMs = baseNowMs + (45L * 60_000L)
        val resetIso = Instant.ofEpochMilli(resetMs).toString()
        val snapshot = AgyQuotaSnapshot(
            fetchedAtIso = Instant.ofEpochMilli(baseNowMs).toString(),
            geminiFiveHour = bucket("gemini-5h", 88.0, resetIso),
            geminiWeekly = null,
            thirdPartyFiveHour = bucket("3p-5h", 10.0, resetIso),
            thirdPartyWeekly = null,
        )

        val decision = QuotaPolicyEngine.evaluateRoutineDeferral(
            snapshot = snapshot,
            modelId = null,
            nowMs = baseNowMs,
        )
        assertTrue(decision is RoutineQuotaDecision.Defer)
        val defer = decision as RoutineQuotaDecision.Defer
        assertEquals(QuotaBucketFamily.THIRD_PARTY, defer.bucketFamily)
        assertEquals(resetMs + QuotaPolicyEngine.RESET_ALARM_BUFFER_MS, defer.deferUntilMs)

        // Explicit healthy model runs without deferral
        val geminiDecision = QuotaPolicyEngine.evaluateRoutineDeferral(
            snapshot = snapshot,
            modelId = "gemini-2.5-pro",
            nowMs = baseNowMs,
        )
        assertEquals(RoutineQuotaDecision.Run, geminiDecision)
    }

    @Test
    fun `opportunistic refresh enforces 5-minute throttle`() {
        val recentIso = Instant.ofEpochMilli(baseNowMs - 2L * 60_000L).toString()
        assertFalse(
            QuotaPolicyEngine.shouldRunOpportunisticRefresh(
                lastFetchedAtIso = recentIso,
                lastAttemptEpochMs = 0L,
                nowMs = baseNowMs,
            ),
        )

        val staleIso = Instant.ofEpochMilli(baseNowMs - 6L * 60_000L).toString()
        assertTrue(
            QuotaPolicyEngine.shouldRunOpportunisticRefresh(
                lastFetchedAtIso = staleIso,
                lastAttemptEpochMs = baseNowMs - 6L * 60_000L,
                nowMs = baseNowMs,
            ),
        )

        // Even if cached snapshot is stale, a recent failed attempt still throttles
        assertFalse(
            QuotaPolicyEngine.shouldRunOpportunisticRefresh(
                lastFetchedAtIso = staleIso,
                lastAttemptEpochMs = baseNowMs - 60_000L,
                nowMs = baseNowMs,
            ),
        )
    }

    @Test
    fun `earliest future reset picks earliest 5h bucket over weekly`() {
        val fiveHourEarly = baseNowMs + 30L * 60_000L
        val fiveHourLate = baseNowMs + 120L * 60_000L
        val weekly = baseNowMs + 24L * 3_600_000L
        val snapshot = AgyQuotaSnapshot(
            fetchedAtIso = Instant.ofEpochMilli(baseNowMs).toString(),
            geminiFiveHour = bucket("gemini-5h", 70.0, Instant.ofEpochMilli(fiveHourLate).toString()),
            geminiWeekly = bucket("gemini-weekly", 90.0, Instant.ofEpochMilli(weekly).toString(), window = "weekly"),
            thirdPartyFiveHour = bucket("3p-5h", 12.0, Instant.ofEpochMilli(fiveHourEarly).toString()),
            thirdPartyWeekly = bucket("3p-weekly", 60.0, Instant.ofEpochMilli(weekly).toString(), window = "weekly"),
        )

        val earliest = QuotaPolicyEngine.earliestFutureResetEpochMs(snapshot, baseNowMs)
        assertEquals(fiveHourEarly + QuotaPolicyEngine.RESET_ALARM_BUFFER_MS, earliest)
    }

    @Test
    fun `formatShortCountdown formats hours and minutes cleanly`() {
        assertEquals("1h 18m", AgyQuotaParser.formatShortCountdown(Instant.ofEpochMilli(baseNowMs + 78L * 60_000L).toString(), baseNowMs))
        assertEquals("45m", AgyQuotaParser.formatShortCountdown(Instant.ofEpochMilli(baseNowMs + 45L * 60_000L).toString(), baseNowMs))
        assertEquals("<1m", AgyQuotaParser.formatShortCountdown(Instant.ofEpochMilli(baseNowMs + 20_000L).toString(), baseNowMs))
        assertNull(AgyQuotaParser.formatShortCountdown(Instant.ofEpochMilli(baseNowMs - 5_000L).toString(), baseNowMs))
    }
}
