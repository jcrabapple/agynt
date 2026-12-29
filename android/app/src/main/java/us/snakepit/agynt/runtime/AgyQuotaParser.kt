package us.snakepit.agynt.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.roundToInt

enum class QuotaTier {
    HEALTHY,
    WARNING,
    CRITICAL,
}

data class QuotaBucketSnapshot(
    val id: String,
    val name: String,
    val window: String,
    val remainingPercent: Double,
    val resetTimeIso: String?,
    val tier: QuotaTier,
)

data class AgyQuotaSnapshot(
    val geminiFiveHour: QuotaBucketSnapshot?,
    val geminiWeekly: QuotaBucketSnapshot?,
    val thirdPartyFiveHour: QuotaBucketSnapshot?,
    val thirdPartyWeekly: QuotaBucketSnapshot?,
    val fetchedAtIso: String?,
)

/**
 * Pure JVM parser and formatter for `agy usage --json`.
 */
object AgyQuotaParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun tierFor(remainingPercent: Double): QuotaTier = when {
        remainingPercent < 15.0 -> QuotaTier.CRITICAL
        remainingPercent < 40.0 -> QuotaTier.WARNING
        else -> QuotaTier.HEALTHY
    }

    fun parse(rawJson: String, fetchedAtIso: String? = null): AgyQuotaSnapshot? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        val jsonLine = trimmed.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("{") }
            ?: return null
        val root = runCatching { json.parseToJsonElement(jsonLine).jsonObject }.getOrNull() ?: return null
        val data = ((root["command"] as? JsonObject)?.get("data") as? JsonObject) ?: root
        val groups = data["groups"] as? JsonArray ?: return null

        var gemini5h: QuotaBucketSnapshot? = null
        var geminiWeekly: QuotaBucketSnapshot? = null
        var thirdParty5h: QuotaBucketSnapshot? = null
        var thirdPartyWeekly: QuotaBucketSnapshot? = null

        for (groupElem in groups) {
            val group = groupElem as? JsonObject ?: continue
            val groupName = group["name"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.US)
            val buckets = group["buckets"] as? JsonArray ?: continue
            val isGemini = groupName.contains("gemini")
            val isThirdParty = groupName.contains("claude") || groupName.contains("gpt") || groupName.contains("3p")

            for (bucketElem in buckets) {
                val b = bucketElem as? JsonObject ?: continue
                val id = b["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = b["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val window = b["window"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.US)
                val fraction = b["remaining_fraction"]?.jsonPrimitive?.doubleOrNull
                val pct = (if (fraction != null) fraction * 100.0 else b["remaining_percent"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
                    .coerceIn(0.0, 100.0)
                val resetIso = b["reset_time"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val snap = QuotaBucketSnapshot(
                    id = id,
                    name = name,
                    window = window,
                    remainingPercent = pct,
                    resetTimeIso = resetIso,
                    tier = tierFor(pct),
                )
                val idLower = id.lowercase(Locale.US)
                val is5h = window == "5h" || idLower.endsWith("-5h")
                val isWeekly = window == "weekly" || idLower.endsWith("-weekly")
                when {
                    (isGemini || idLower.startsWith("gemini-")) && is5h -> if (gemini5h == null) gemini5h = snap
                    (isGemini || idLower.startsWith("gemini-")) && isWeekly -> if (geminiWeekly == null) geminiWeekly = snap
                    (isThirdParty || idLower.startsWith("3p-")) && is5h -> if (thirdParty5h == null) thirdParty5h = snap
                    (isThirdParty || idLower.startsWith("3p-")) && isWeekly -> if (thirdPartyWeekly == null) thirdPartyWeekly = snap
                }
            }
        }

        if (gemini5h == null && geminiWeekly == null && thirdParty5h == null && thirdPartyWeekly == null) {
            return null
        }
        return AgyQuotaSnapshot(
            geminiFiveHour = gemini5h,
            geminiWeekly = geminiWeekly,
            thirdPartyFiveHour = thirdParty5h,
            thirdPartyWeekly = thirdPartyWeekly,
            fetchedAtIso = fetchedAtIso,
        )
    }

    fun formatPercent(pct: Double): String {
        val clamped = pct.coerceIn(0.0, 100.0)
        return if (clamped > 0.0 && clamped < 10.0) {
            String.format(Locale.US, "%.1f%%", clamped)
        } else {
            "${clamped.roundToInt()}%"
        }
    }

    fun formatFriendlyReset(resetTimeIso: String?, nowEpochMillis: Long): String {
        val raw = resetTimeIso?.trim().orEmpty()
        if (raw.isEmpty()) return "No active window"
        val targetMillis = parseIsoMillisOrNull(raw) ?: return raw
        val remainingSec = (targetMillis - nowEpochMillis) / 1_000L
        if (remainingSec <= 0L) return "Resetting soon"

        val days = remainingSec / 86_400L
        val hours = (remainingSec % 86_400L) / 3_600L
        val minutes = (remainingSec % 3_600L) / 60L

        return when {
            days > 0L && hours > 0L -> "Resets in ${days}d ${hours}h"
            days > 0L -> "Resets in ${days}d"
            hours > 0L && minutes > 0L -> "Resets in ${hours}h ${minutes}m"
            hours > 0L -> "Resets in ${hours}h"
            minutes > 0L -> "Resets in ${minutes}m"
            else -> "Resets in <1m"
        }
    }

    fun formatRelativeAge(iso: String?, nowEpochMillis: Long): String? {
        val raw = iso?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val tsMillis = parseIsoMillisOrNull(raw) ?: return null
        val elapsedMin = Duration.ofMillis((nowEpochMillis - tsMillis).coerceAtLeast(0L)).toMinutes()
        return when {
            elapsedMin < 1L -> "Just now"
            elapsedMin < 60L -> "${elapsedMin}m ago"
            elapsedMin < 24L * 60L -> "${elapsedMin / 60L}h ago"
            else -> "${elapsedMin / (24L * 60L)}d ago"
        }
    }

    private fun parseIsoMillisOrNull(iso: String): Long? =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
}
