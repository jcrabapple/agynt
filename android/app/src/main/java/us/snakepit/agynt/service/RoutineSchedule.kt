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
import java.util.Locale

data class ParsedRoutineOutput(
    val conversationId: String?,
    val text: String,
    val isSilent: Boolean,
    val cliStatus: String? = null,
    val isEmpty: Boolean = false,
)

sealed interface RoutineScheduleSpec {
    data class Daily(val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class Weekdays(val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class CustomDays(val days: Set<DayOfWeek>, val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class EveryHours(val hours: Int) : RoutineScheduleSpec
}

/**
 * Pure JVM schedule math and validation for routines:
 *   - `daily@HH:mm`
 *   - `weekdays@HH:mm`
 *   - `days:mon,wed,fri@HH:mm`
 *   - `every:Nh` (1..24)
 */
object RoutineSchedule {
    private val timeRegex = Regex("""^(\d{1,2}):(\d{2})$""")
    private val everyRegex = Regex("""^every:(\d+)h$""", RegexOption.IGNORE_CASE)

    val orderedDays: List<DayOfWeek> = listOf(
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY,
        DayOfWeek.SATURDAY,
        DayOfWeek.SUNDAY,
    )

    private val tokenToDay: Map<String, DayOfWeek> = mapOf(
        "mon" to DayOfWeek.MONDAY,
        "tue" to DayOfWeek.TUESDAY,
        "wed" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY,
        "sat" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY,
    )

    private val dayToToken: Map<DayOfWeek, String> = mapOf(
        DayOfWeek.MONDAY to "mon",
        DayOfWeek.TUESDAY to "tue",
        DayOfWeek.WEDNESDAY to "wed",
        DayOfWeek.THURSDAY to "thu",
        DayOfWeek.FRIDAY to "fri",
        DayOfWeek.SATURDAY to "sat",
        DayOfWeek.SUNDAY to "sun",
    )

    private val dayToShortLabel: Map<DayOfWeek, String> = mapOf(
        DayOfWeek.MONDAY to "Mon",
        DayOfWeek.TUESDAY to "Tue",
        DayOfWeek.WEDNESDAY to "Wed",
        DayOfWeek.THURSDAY to "Thu",
        DayOfWeek.FRIDAY to "Fri",
        DayOfWeek.SATURDAY to "Sat",
        DayOfWeek.SUNDAY to "Sun",
    )

    fun parseOrNull(schedule: String): RoutineScheduleSpec? {
        val raw = schedule.trim()
        if (raw.isEmpty()) return null

        everyRegex.matchEntire(raw)?.let { match ->
            val hours = match.groupValues[1].toIntOrNull() ?: return null
            if (hours !in 1..24) return null
            return RoutineScheduleSpec.EveryHours(hours)
        }

        val parts = raw.split("@", limit = 2)
        if (parts.size != 2) return null

        val mode = parts[0].trim().lowercase(Locale.US)
        val timeMatch = timeRegex.matchEntire(parts[1].trim()) ?: return null
        val hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null

        return when {
            mode == "daily" -> RoutineScheduleSpec.Daily(hour, minute)
            mode == "weekdays" -> RoutineScheduleSpec.Weekdays(hour, minute)
            mode.startsWith("days:") -> {
                val rawDays = mode.removePrefix("days:").trim()
                if (rawDays.isEmpty()) return null
                val tokens = rawDays.split(",").map { it.trim() }
                if (tokens.any { it.isEmpty() }) return null
                val parsedDays = LinkedHashSet<DayOfWeek>()
                for (token in tokens) {
                    val day = tokenToDay[token] ?: return null
                    parsedDays.add(day)
                }
                if (parsedDays.isEmpty()) return null
                RoutineScheduleSpec.CustomDays(parsedDays, hour, minute)
            }
            else -> null
        }
    }

    fun validate(schedule: String): String? {
        val raw = schedule.trim()
        if (raw.isEmpty()) return "Schedule cannot be empty."

        everyRegex.matchEntire(raw)?.let { match ->
            val hours = match.groupValues[1].toIntOrNull()
            return if (hours == null || hours !in 1..24) {
                "Interval must be between 1 and 24 hours."
            } else {
                null
            }
        }

        val parts = raw.split("@", limit = 2)
        if (parts.size != 2) {
            return "Use daily@HH:mm, weekdays@HH:mm, days:mon,wed,fri@HH:mm, or every:Nh."
        }
        val mode = parts[0].trim().lowercase(Locale.US)
        val timeMatch = timeRegex.matchEntire(parts[1].trim())
            ?: return "Invalid time format; expected HH:mm."
        val hour = timeMatch.groupValues[1].toIntOrNull()
        val minute = timeMatch.groupValues[2].toIntOrNull()
        if (hour == null || hour !in 0..23 || minute == null || minute !in 0..59) {
            return "Time must be between 00:00 and 23:59."
        }

        return when {
            mode == "daily" || mode == "weekdays" -> null
            mode.startsWith("days:") -> {
                val rawDays = mode.removePrefix("days:").trim()
                if (rawDays.isEmpty()) return "Select at least one day of the week."
                val tokens = rawDays.split(",").map { it.trim() }
                if (tokens.any { it.isEmpty() || it !in tokenToDay }) {
                    "Use 3-letter weekdays (mon, tue, wed, thu, fri, sat, sun)."
                } else {
                    null
                }
            }
            else -> "Unsupported schedule mode \"$mode\"."
        }
    }

    fun isValid(schedule: String): Boolean = parseOrNull(schedule) != null

    fun toScheduleString(spec: RoutineScheduleSpec): String = when (spec) {
        is RoutineScheduleSpec.Daily ->
            String.format(Locale.US, "daily@%02d:%02d", spec.hour.coerceIn(0, 23), spec.minute.coerceIn(0, 59))
        is RoutineScheduleSpec.Weekdays ->
            String.format(Locale.US, "weekdays@%02d:%02d", spec.hour.coerceIn(0, 23), spec.minute.coerceIn(0, 59))
        is RoutineScheduleSpec.CustomDays -> {
            val tokens = orderedDays.filter { it in spec.days }.mapNotNull { dayToToken[it] }
            require(tokens.isNotEmpty()) { "CustomDays schedule must include at least one day." }
            String.format(
                Locale.US,
                "days:%s@%02d:%02d",
                tokens.joinToString(","),
                spec.hour.coerceIn(0, 23),
                spec.minute.coerceIn(0, 59),
            )
        }
        is RoutineScheduleSpec.EveryHours ->
            "every:${spec.hours.coerceIn(1, 24)}h"
    }

    fun computeNextTriggerMsOrNull(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val spec = parseOrNull(schedule) ?: return null
        return when (spec) {
            is RoutineScheduleSpec.EveryHours -> nowMs + spec.hours * 3_600_000L
            is RoutineScheduleSpec.Daily -> {
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(LocalTime.of(spec.hour, spec.minute)).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                candidate.toInstant().toEpochMilli()
            }
            is RoutineScheduleSpec.Weekdays -> {
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(LocalTime.of(spec.hour, spec.minute)).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                while (candidate.dayOfWeek == DayOfWeek.SATURDAY || candidate.dayOfWeek == DayOfWeek.SUNDAY) {
                    candidate = candidate.plusDays(1)
                }
                candidate.toInstant().toEpochMilli()
            }
            is RoutineScheduleSpec.CustomDays -> {
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(LocalTime.of(spec.hour, spec.minute)).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                var guard = 0
                while (candidate.dayOfWeek !in spec.days && guard < 8) {
                    candidate = candidate.plusDays(1)
                    guard++
                }
                candidate.toInstant().toEpochMilli()
            }
        }
    }

    fun computeNextTriggerMs(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        return computeNextTriggerMsOrNull(schedule, nowMs, zoneId)
            ?: throw IllegalArgumentException(validate(schedule) ?: "Invalid routine schedule: $schedule")
    }

    fun formatScheduleLabel(schedule: String): String {
        val spec = parseOrNull(schedule) ?: return schedule.trim().ifEmpty { "Invalid schedule" }
        return when (spec) {
            is RoutineScheduleSpec.EveryHours -> "Every ${spec.hours}h"
            is RoutineScheduleSpec.Daily ->
                String.format(Locale.US, "Daily at %02d:%02d", spec.hour, spec.minute)
            is RoutineScheduleSpec.Weekdays ->
                String.format(Locale.US, "Weekdays at %02d:%02d", spec.hour, spec.minute)
            is RoutineScheduleSpec.CustomDays -> {
                val dayLabels = orderedDays.filter { it in spec.days }.mapNotNull { dayToShortLabel[it] }
                val formattedTime = String.format(Locale.US, "%02d:%02d", spec.hour, spec.minute)
                "${dayLabels.joinToString(", ")} at $formattedTime"
            }
        }
    }

    fun formatNextRunPreview(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val nextMs = computeNextTriggerMsOrNull(schedule, nowMs, zoneId) ?: return null
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nextMs), zoneId)
        val day = dayToShortLabel[zdt.dayOfWeek] ?: ""
        return String.format(Locale.US, "Next run: %s %02d:%02d", day, zdt.hour, zdt.minute)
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
