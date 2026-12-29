package us.snakepit.agynt.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class RoutineFrequency(val label: String) {
    DAILY("Daily"),
    WEEKDAYS("Weekdays"),
    EVERY_N_HOURS("Every N hours"),
}

sealed interface ParsedSchedule {
    data class Daily(val hour: Int, val minute: Int) : ParsedSchedule
    data class Weekdays(val hour: Int, val minute: Int) : ParsedSchedule
    data class EveryHours(val hours: Int) : ParsedSchedule
}

data class ParsedRoutineOutput(
    val conversationId: String?,
    val text: String,
    val isSilent: Boolean,
    val cliStatus: String? = null,
    val isEmpty: Boolean = false,
)

/**
 * Pure JVM schedule math for local routines:
 *   - `daily@HH:mm`
 *   - `weekdays@HH:mm`
 *   - `every:Nh` (1..24)
 */
object RoutineSchedule {
    private val timeRegex = Regex("""^(\d{1,2}):(\d{2})$""")
    private val everyRegex = Regex("""^every:(\d+)h$""", RegexOption.IGNORE_CASE)

    fun parseOrNull(schedule: String): ParsedSchedule? {
        val raw = schedule.trim()
        if (raw.isEmpty()) return null

        everyRegex.matchEntire(raw)?.let { match ->
            val hours = match.groupValues[1].toIntOrNull() ?: return null
            if (hours !in 1..24) return null
            return ParsedSchedule.EveryHours(hours)
        }

        val parts = raw.split("@", limit = 2)
        if (parts.size == 2) {
            val mode = parts[0].trim().lowercase(Locale.US)
            val timeMatch = timeRegex.matchEntire(parts[1].trim()) ?: return null
            val hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
            val minute = timeMatch.groupValues[2].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59) return null
            return when (mode) {
                "daily" -> ParsedSchedule.Daily(hour, minute)
                "weekdays" -> ParsedSchedule.Weekdays(hour, minute)
                else -> null
            }
        }

        return null
    }

    fun isValid(schedule: String): Boolean = parseOrNull(schedule) != null

    fun validate(schedule: String): String? {
        if (schedule.isBlank()) return "Choose a schedule before saving."
        return if (parseOrNull(schedule) != null) {
            null
        } else {
            "Invalid schedule. Choose Daily, Weekdays, or Every 1–24 hours."
        }
    }

    fun buildScheduleString(
        frequency: RoutineFrequency,
        hour: Int,
        minute: Int,
        intervalHours: Int,
    ): String = when (frequency) {
        RoutineFrequency.DAILY -> String.format(Locale.US, "daily@%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        RoutineFrequency.WEEKDAYS -> String.format(Locale.US, "weekdays@%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        RoutineFrequency.EVERY_N_HOURS -> "every:${intervalHours.coerceIn(1, 24)}h"
    }

    fun computeNextTriggerMsOrNull(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val parsed = parseOrNull(schedule) ?: return null
        return when (parsed) {
            is ParsedSchedule.EveryHours -> nowMs + parsed.hours * 3_600_000L
            is ParsedSchedule.Daily -> {
                val targetTime = LocalTime.of(parsed.hour, parsed.minute)
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(targetTime).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                candidate.toInstant().toEpochMilli()
            }
            is ParsedSchedule.Weekdays -> {
                val targetTime = LocalTime.of(parsed.hour, parsed.minute)
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(targetTime).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                while (candidate.dayOfWeek == DayOfWeek.SATURDAY || candidate.dayOfWeek == DayOfWeek.SUNDAY) {
                    candidate = candidate.plusDays(1)
                }
                candidate.toInstant().toEpochMilli()
            }
        }
    }

    fun computeNextTriggerMs(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long = computeNextTriggerMsOrNull(schedule, nowMs, zoneId)
        ?: throw IllegalArgumentException("Invalid routine schedule: $schedule")

    fun formatScheduleLabel(schedule: String): String {
        val parsed = parseOrNull(schedule) ?: return "Invalid schedule"
        return when (parsed) {
            is ParsedSchedule.EveryHours -> "Every ${parsed.hours}h"
            is ParsedSchedule.Daily -> String.format(Locale.US, "Daily at %02d:%02d", parsed.hour, parsed.minute)
            is ParsedSchedule.Weekdays -> String.format(Locale.US, "Weekdays at %02d:%02d", parsed.hour, parsed.minute)
        }
    }

    fun formatLocalTime(hour: Int, minute: Int, locale: Locale = Locale.getDefault()): String {
        val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        return time.format(DateTimeFormatter.ofPattern("h:mm a", locale))
    }

    fun formatSchedulePreview(schedule: String, locale: Locale = Locale.getDefault()): String? {
        val parsed = parseOrNull(schedule) ?: return null
        return when (parsed) {
            is ParsedSchedule.Daily -> "Runs every day at ${formatLocalTime(parsed.hour, parsed.minute, locale)}"
            is ParsedSchedule.Weekdays -> "Runs Monday through Friday at ${formatLocalTime(parsed.hour, parsed.minute, locale)}"
            is ParsedSchedule.EveryHours -> if (parsed.hours == 1) "Runs every hour" else "Runs every ${parsed.hours} hours"
        }
    }
}

object RoutineOutputParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(rawStdout: String): ParsedRoutineOutput {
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

        val jsonLine = trimmed.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.startsWith("{") && it.endsWith("}") }
        if (jsonLine != null) {
            val obj = runCatching { json.parseToJsonElement(jsonLine).jsonObject }.getOrNull()
            if (obj != null) {
                val sid = obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["session_id"]?.jsonPrimitive?.contentOrNull
                val cliStatus = obj["status"]?.jsonPrimitive?.contentOrNull
                val text = (
                    obj["response"]?.jsonPrimitive?.contentOrNull
                        ?: obj["result"]?.jsonPrimitive?.contentOrNull
                        ?: obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                    ).trim()
                val silent = text.equals("[SILENT]", ignoreCase = true) ||
                    text.startsWith("[SILENT]", ignoreCase = true)
                return ParsedRoutineOutput(
                    conversationId = sid,
                    text = text,
                    isSilent = silent,
                    cliStatus = cliStatus,
                    isEmpty = text.isEmpty(),
                )
            }
        }

        val silent = trimmed.equals("[SILENT]", ignoreCase = true) ||
            trimmed.startsWith("[SILENT]", ignoreCase = true)
        return ParsedRoutineOutput(
            conversationId = null,
            text = trimmed,
            isSilent = silent,
            cliStatus = null,
            isEmpty = trimmed.isEmpty(),
        )
    }
}
