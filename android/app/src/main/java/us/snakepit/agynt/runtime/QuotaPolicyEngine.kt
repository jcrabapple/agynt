package us.snakepit.agynt.runtime

import us.snakepit.agynt.acp.ConfigChoice
import us.snakepit.agynt.acp.ConfigOption
import java.util.Locale

enum class QuotaBucketFamily(
    val storageKey: String,
    val displayName: String,
    val shortLabel: String,
) {
    GEMINI("gemini", "Gemini", "Gemini"),
    THIRD_PARTY("third_party", "Claude & GPT", "Claude & GPT");

    fun sibling(): QuotaBucketFamily = when (this) {
        GEMINI -> THIRD_PARTY
        THIRD_PARTY -> GEMINI
    }

    companion object {
        fun fromStorage(raw: String?): QuotaBucketFamily? = when (raw?.trim()?.lowercase(Locale.US)) {
            "gemini" -> GEMINI
            "third_party", "3p", "claude", "gpt" -> THIRD_PARTY
            else -> null
        }
    }
}

data class PreFlightQuotaGuardState(
    val activeFamily: QuotaBucketFamily,
    val activeBucket: QuotaBucketSnapshot,
    val siblingFamily: QuotaBucketFamily,
    val siblingBucket: QuotaBucketSnapshot?,
    val siblingModelChoice: ConfigChoice?,
    val activePercentLabel: String,
    val resetCountdownLabel: String,
    val shortCountdownLabel: String?,
    val siblingNote: String,
    val interceptedPrompt: String? = null,
) {
    val canSwitchToSibling: Boolean
        get() = siblingModelChoice != null && (siblingBucket == null || siblingBucket.tier != QuotaTier.CRITICAL)

    val switchButtonLabel: String
        get() = "Switch to ${siblingFamily.shortLabel}"

    val queueButtonLabel: String
        get() = shortCountdownLabel?.let { "Queue for $it" } ?: "Queue for reset"
}

sealed interface RoutineQuotaDecision {
    data object Run : RoutineQuotaDecision
    data class Defer(
        val bucketFamily: QuotaBucketFamily,
        val remainingPercent: Double,
        val resetTimeIso: String?,
        val deferUntilMs: Long,
        val summary: String,
    ) : RoutineQuotaDecision
}

/**
 * Pure JVM quota-aware execution policy engine.
 * Maps ACP model config options to 5-hour quota buckets, evaluates pre-flight guards,
 * computes routine deferral windows, enforces opportunistic refresh throttling, and
 * determines reset-window AlarmManager wakeup timestamps.
 */
object QuotaPolicyEngine {
    const val OPPORTUNISTIC_REFRESH_MIN_INTERVAL_MS: Long = 5L * 60L * 1_000L
    const val RESET_ALARM_BUFFER_MS: Long = 5_000L
    const val FALLBACK_DEFER_WINDOW_MS: Long = 15L * 60L * 1_000L

    fun mapModelToBucketFamily(modelIdOrName: String?): QuotaBucketFamily? {
        val normalized = modelIdOrName?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalized.isEmpty()) return null
        return when {
            normalized.contains("gemini") -> QuotaBucketFamily.GEMINI
            normalized.contains("claude") ||
                normalized.contains("sonnet") ||
                normalized.contains("opus") ||
                normalized.contains("haiku") ||
                normalized.contains("anthropic") ||
                normalized.contains("gpt") ||
                normalized.contains("openai") ||
                normalized.contains("3p") ||
                normalized.startsWith("o1") ||
                normalized.startsWith("o3") ||
                normalized.startsWith("o4") ||
                normalized.contains("-o1") ||
                normalized.contains("-o3") ||
                normalized.contains("-o4") ||
                normalized.contains("/o1") ||
                normalized.contains("/o3") ||
                normalized.contains("/o4") -> QuotaBucketFamily.THIRD_PARTY
            else -> null
        }
    }

    fun resolveModelConfigOption(configOptions: List<ConfigOption>): ConfigOption? =
        configOptions.firstOrNull { opt ->
            opt.id.equals("model", ignoreCase = true) ||
                opt.category.equals("model", ignoreCase = true)
        }

    fun resolveActiveModelId(
        configOptions: List<ConfigOption>,
        fallbackModelId: String? = null,
    ): String? {
        val modelOpt = resolveModelConfigOption(configOptions)
        val fromConfig = modelOpt?.currentValue?.trim()?.takeIf { it.isNotEmpty() }
        if (fromConfig != null) return fromConfig
        return fallbackModelId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun resolveActiveBucketFamily(
        configOptions: List<ConfigOption>,
        fallbackModelId: String? = null,
    ): QuotaBucketFamily? {
        val modelOpt = resolveModelConfigOption(configOptions)
        if (modelOpt != null) {
            val currentVal = modelOpt.currentValue.trim()
            mapModelToBucketFamily(currentVal)?.let { return it }
            val matchingChoice = modelOpt.options.firstOrNull { it.value.equals(currentVal, ignoreCase = true) }
            mapModelToBucketFamily(matchingChoice?.name)?.let { return it }
        }
        return mapModelToBucketFamily(fallbackModelId)
    }

    fun findSiblingModelChoice(
        modelOption: ConfigOption?,
        targetFamily: QuotaBucketFamily,
    ): ConfigChoice? {
        if (modelOption == null) return null
        return modelOption.options.firstOrNull { choice ->
            val mapped = mapModelToBucketFamily(choice.value) ?: mapModelToBucketFamily(choice.name)
            mapped == targetFamily
        }
    }

    fun fiveHourBucketFor(
        snapshot: AgyQuotaSnapshot?,
        family: QuotaBucketFamily,
    ): QuotaBucketSnapshot? = when (family) {
        QuotaBucketFamily.GEMINI -> snapshot?.geminiFiveHour
        QuotaBucketFamily.THIRD_PARTY -> snapshot?.thirdPartyFiveHour
    }

    fun evaluatePreFlightGuard(
        snapshot: AgyQuotaSnapshot?,
        configOptions: List<ConfigOption>,
        fallbackModelId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        interceptedPrompt: String? = null,
    ): PreFlightQuotaGuardState? {
        if (snapshot == null) return null
        val activeFamily = resolveActiveBucketFamily(configOptions, fallbackModelId) ?: return null
        val activeBucket = fiveHourBucketFor(snapshot, activeFamily) ?: return null
        if (activeBucket.tier != QuotaTier.CRITICAL) return null

        val siblingFamily = activeFamily.sibling()
        val siblingBucket = fiveHourBucketFor(snapshot, siblingFamily)
        val modelOption = resolveModelConfigOption(configOptions)
        val siblingChoice = if (siblingBucket == null || siblingBucket.tier != QuotaTier.CRITICAL) {
            findSiblingModelChoice(modelOption, siblingFamily)
        } else {
            null
        }

        val activePctLabel = AgyQuotaParser.formatPercent(activeBucket.remainingPercent)
        val resetCountdown = AgyQuotaParser.formatFriendlyReset(activeBucket.resetTimeIso, nowMs)
        val shortCountdown = AgyQuotaParser.formatShortCountdown(activeBucket.resetTimeIso, nowMs)

        val siblingNote = when {
            siblingBucket != null && siblingBucket.tier == QuotaTier.HEALTHY ->
                "${siblingFamily.displayName} 5h is healthy at ${AgyQuotaParser.formatPercent(siblingBucket.remainingPercent)}."
            siblingBucket != null && siblingBucket.tier == QuotaTier.WARNING ->
                "${siblingFamily.displayName} 5h has ${AgyQuotaParser.formatPercent(siblingBucket.remainingPercent)} remaining."
            siblingBucket != null && siblingBucket.tier == QuotaTier.CRITICAL ->
                "Both 5h buckets are critical. Queue for reset or send anyway."
            else ->
                "Queue this prompt until the 5h window resets or send anyway."
        }

        return PreFlightQuotaGuardState(
            activeFamily = activeFamily,
            activeBucket = activeBucket,
            siblingFamily = siblingFamily,
            siblingBucket = siblingBucket,
            siblingModelChoice = siblingChoice,
            activePercentLabel = activePctLabel,
            resetCountdownLabel = resetCountdown,
            shortCountdownLabel = shortCountdown,
            siblingNote = siblingNote,
            interceptedPrompt = interceptedPrompt,
        )
    }

    fun evaluateRoutineDeferral(
        snapshot: AgyQuotaSnapshot?,
        modelId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): RoutineQuotaDecision {
        if (snapshot == null) return RoutineQuotaDecision.Run
        val explicitFamily = mapModelToBucketFamily(modelId)
        val targetPair: Pair<QuotaBucketFamily, QuotaBucketSnapshot>? = if (explicitFamily != null) {
            fiveHourBucketFor(snapshot, explicitFamily)?.let { explicitFamily to it }
        } else {
            // When no explicit model is configured on the routine, protect whichever 5h bucket is CRITICAL
            // (checking third-party first if both are critical, otherwise whichever is critical).
            val tp = snapshot.thirdPartyFiveHour
            val gm = snapshot.geminiFiveHour
            when {
                tp != null && tp.tier == QuotaTier.CRITICAL -> QuotaBucketFamily.THIRD_PARTY to tp
                gm != null && gm.tier == QuotaTier.CRITICAL -> QuotaBucketFamily.GEMINI to gm
                else -> null
            }
        }
        val (family, bucket) = targetPair ?: return RoutineQuotaDecision.Run
        if (bucket.tier != QuotaTier.CRITICAL) return RoutineQuotaDecision.Run

        val parsedResetMs = bucket.resetTimeIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it) }
        val deferUntilMs = if (parsedResetMs != null && parsedResetMs > nowMs) {
            parsedResetMs + RESET_ALARM_BUFFER_MS
        } else {
            nowMs + FALLBACK_DEFER_WINDOW_MS
        }
        val pctLabel = AgyQuotaParser.formatPercent(bucket.remainingPercent)
        val resetLabel = AgyQuotaParser.formatFriendlyReset(bucket.resetTimeIso, nowMs)
        val summary = "Deferred until quota resets ($resetLabel · ${family.displayName} 5h at $pctLabel)."
        return RoutineQuotaDecision.Defer(
            bucketFamily = family,
            remainingPercent = bucket.remainingPercent,
            resetTimeIso = bucket.resetTimeIso,
            deferUntilMs = deferUntilMs,
            summary = summary,
        )
    }

    fun earliestFutureResetEpochMs(
        snapshot: AgyQuotaSnapshot?,
        nowMs: Long = System.currentTimeMillis(),
        bufferMs: Long = RESET_ALARM_BUFFER_MS,
    ): Long? {
        if (snapshot == null) return null
        val fiveHourCandidates = listOfNotNull(
            snapshot.geminiFiveHour?.resetTimeIso,
            snapshot.thirdPartyFiveHour?.resetTimeIso,
        ).mapNotNull { AgyQuotaParser.parseIsoMillisOrNull(it) }
            .filter { it > nowMs }

        val earliestFiveHour = fiveHourCandidates.minOrNull()
        if (earliestFiveHour != null) {
            return earliestFiveHour + bufferMs
        }

        val weeklyCandidates = listOfNotNull(
            snapshot.geminiWeekly?.resetTimeIso,
            snapshot.thirdPartyWeekly?.resetTimeIso,
        ).mapNotNull { AgyQuotaParser.parseIsoMillisOrNull(it) }
            .filter { it > nowMs }

        return weeklyCandidates.minOrNull()?.plus(bufferMs)
    }

    fun isBucketHealthyForDrain(
        snapshot: AgyQuotaSnapshot?,
        family: QuotaBucketFamily,
    ): Boolean {
        val bucket = fiveHourBucketFor(snapshot, family) ?: return false
        return bucket.tier != QuotaTier.CRITICAL
    }

    fun shouldRunOpportunisticRefresh(
        lastFetchedAtIso: String?,
        lastAttemptEpochMs: Long,
        nowMs: Long,
        minIntervalMs: Long = OPPORTUNISTIC_REFRESH_MIN_INTERVAL_MS,
    ): Boolean {
        if (lastAttemptEpochMs > 0L && nowMs - lastAttemptEpochMs < minIntervalMs) {
            return false
        }
        val fetchedMs = lastFetchedAtIso?.let { AgyQuotaParser.parseIsoMillisOrNull(it) }
        if (fetchedMs != null && nowMs - fetchedMs < minIntervalMs) {
            return false
        }
        return true
    }
}
