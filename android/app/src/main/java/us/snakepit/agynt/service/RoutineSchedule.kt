package us.snakepit.agynt.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import us.snakepit.agynt.acp.TokenUsage
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

data class ParsedRoutineOutput(
    val conversationId: String?,
    val text: String,
    val isSilent: Boolean,
    val cliStatus: String? = null,
    val isEmpty: Boolean = false,
    val usage: TokenUsage? = null,
    val modelId: String? = null,
)

sealed interface RoutineScheduleSpec {
    data class Daily(val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class Weekdays(val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class CustomDays(val days: Set<DayOfWeek>, val hour: Int, val minute: Int) : RoutineScheduleSpec
    data class EveryHours(val hours: Int) : RoutineScheduleSpec
    data class OneShot(val triggerAtIso: String, val triggerAtEpochMs: Long) : RoutineScheduleSpec
    data class Cron(
        val expression: String,
        val minutes: Set<Int>,
        val hours: Set<Int>,
        val daysOfMonth: Set<Int>,
        val months: Set<Int>,
        val daysOfWeek: Set<DayOfWeek>,
        val domWildcard: Boolean,
        val dowWildcard: Boolean,
    ) : RoutineScheduleSpec
}

/**
 * Pure JVM schedule math and validation for routines:
 *   - `daily@HH:mm`
 *   - `weekdays@HH:mm`
 *   - `days:mon,wed,fri@HH:mm`
 *   - `every:Nh` (1..24)
 *   - `once:<iso-8601>`
 *   - `cron:<min> <hour> <dom> <month> <dow>`
 */
object RoutineSchedule {
    private val timeRegex = Regex("""^(\d{1,2}):(\d{2})$""")
    private val everyRegex = Regex("""^every:(\d+)h$""", RegexOption.IGNORE_CASE)
    private val whitespaceRegex = Regex("""\s+""")
    private val oneShotLabelFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)

    private val monthNameToNumber: Map<String, Int> = mapOf(
        "jan" to 1,
        "feb" to 2,
        "mar" to 3,
        "apr" to 4,
        "may" to 5,
        "jun" to 6,
        "jul" to 7,
        "aug" to 8,
        "sep" to 9,
        "oct" to 10,
        "nov" to 11,
        "dec" to 12,
    )

    private val cronDowNameToNumber: Map<String, Int> = mapOf(
        "sun" to 0,
        "mon" to 1,
        "tue" to 2,
        "wed" to 3,
        "thu" to 4,
        "fri" to 5,
        "sat" to 6,
    )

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

    private fun cronNumberToDayOfWeek(num: Int): DayOfWeek = when (num) {
        0, 7 -> DayOfWeek.SUNDAY
        1 -> DayOfWeek.MONDAY
        2 -> DayOfWeek.TUESDAY
        3 -> DayOfWeek.WEDNESDAY
        4 -> DayOfWeek.THURSDAY
        5 -> DayOfWeek.FRIDAY
        6 -> DayOfWeek.SATURDAY
        else -> throw IllegalArgumentException("Invalid cron day-of-week: $num")
    }

    private fun parseOneShotIsoOrNull(rawIso: String): Pair<String, Long>? {
        val trimmed = rawIso.trim()
        if (trimmed.isEmpty()) return null
        val instant = runCatching { Instant.parse(trimmed) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).toInstant() }.getOrNull()
            ?: return null
        return trimmed to instant.toEpochMilli()
    }

    private data class CronFieldResult(
        val values: Set<Int>?,
        val error: String?,
    )

    private fun parseCronAtom(
        token: String,
        min: Int,
        max: Int,
        names: Map<String, Int>?,
    ): Int? {
        val lower = token.lowercase(Locale.US)
        if (names != null && lower in names) {
            return names[lower]
        }
        val num = lower.toIntOrNull() ?: return null
        return if (num in min..max) num else null
    }

    private fun parseCronField(
        rawField: String,
        fieldLabel: String,
        min: Int,
        max: Int,
        names: Map<String, Int>? = null,
        normalizeSunday: Boolean = false,
    ): CronFieldResult {
        val trimmed = rawField.trim()
        if (trimmed.isEmpty()) {
            return CronFieldResult(null, "Missing $fieldLabel field.")
        }
        val segments = trimmed.split(",")
        val out = LinkedHashSet<Int>()
        for (segment in segments) {
            if (segment.isEmpty()) {
                return CronFieldResult(null, "Empty list item in $fieldLabel field.")
            }
            val slashParts = segment.split("/")
            if (slashParts.size > 2) {
                return CronFieldResult(null, "Invalid step syntax \"$segment\" in $fieldLabel field.")
            }
            val base = slashParts[0]
            val step = if (slashParts.size == 2) {
                val parsedStep = slashParts[1].toIntOrNull()
                if (parsedStep == null || parsedStep <= 0) {
                    return CronFieldResult(null, "Step in $fieldLabel must be a positive integer.")
                }
                parsedStep
            } else {
                1
            }

            val rangeStart: Int
            val rangeEnd: Int
            when {
                base == "*" -> {
                    rangeStart = min
                    rangeEnd = if (normalizeSunday) 6 else max
                }
                base.contains("-") -> {
                    val bounds = base.split("-")
                    if (bounds.size != 2 || bounds[0].isEmpty() || bounds[1].isEmpty()) {
                        return CronFieldResult(null, "Invalid range \"$base\" in $fieldLabel field.")
                    }
                    val startVal = parseCronAtom(bounds[0], min, max, names)
                        ?: return CronFieldResult(null, "Value \"${bounds[0]}\" out of range ($min-$max) in $fieldLabel.")
                    val endVal = parseCronAtom(bounds[1], min, max, names)
                        ?: return CronFieldResult(null, "Value \"${bounds[1]}\" out of range ($min-$max) in $fieldLabel.")
                    if (startVal > endVal) {
                        return CronFieldResult(null, "Range start exceeds end in $fieldLabel (\"$base\").")
                    }
                    rangeStart = startVal
                    rangeEnd = endVal
                }
                else -> {
                    val single = parseCronAtom(base, min, max, names)
                        ?: return CronFieldResult(null, "Value \"$base\" out of range ($min-$max) in $fieldLabel.")
                    rangeStart = single
                    rangeEnd = if (slashParts.size == 2) {
                        if (normalizeSunday) 6 else max
                    } else {
                        single
                    }
                }
            }

            var v = rangeStart
            while (v <= rangeEnd) {
                out.add(if (normalizeSunday && v == 7) 0 else v)
                v += step
            }
        }
        if (out.isEmpty()) {
            return CronFieldResult(null, "No values matched in $fieldLabel field.")
        }
        return CronFieldResult(out, null)
    }

    private fun parseCronExpression(rawExpr: String): Pair<RoutineScheduleSpec.Cron?, String?> {
        val normalized = rawExpr.trim().replace(whitespaceRegex, " ")
        if (normalized.isEmpty()) {
            return null to "Enter a 5-field cron expression (e.g. 0 9 * * 1)."
        }
        val fields = normalized.split(" ")
        if (fields.size != 5) {
            return null to "Cron expression must have exactly 5 fields: min hour day month weekday."
        }

        val minRes = parseCronField(fields[0], "minute", 0, 59)
        if (minRes.error != null || minRes.values == null) return null to minRes.error

        val hourRes = parseCronField(fields[1], "hour", 0, 23)
        if (hourRes.error != null || hourRes.values == null) return null to hourRes.error

        val domRes = parseCronField(fields[2], "day of month", 1, 31)
        if (domRes.error != null || domRes.values == null) return null to domRes.error

        val monthRes = parseCronField(fields[3], "month", 1, 12, names = monthNameToNumber)
        if (monthRes.error != null || monthRes.values == null) return null to monthRes.error

        val dowRes = parseCronField(fields[4], "day of week", 0, 7, names = cronDowNameToNumber, normalizeSunday = true)
        if (dowRes.error != null || dowRes.values == null) return null to dowRes.error

        val domWildcard = fields[2] == "*"
        val dowWildcard = fields[4] == "*"

        // Reject impossible month + day-of-month combinations when day-of-week is wildcarded (e.g. Feb 30/31).
        if (!domWildcard && dowWildcard) {
            val maxDaysByMonth = mapOf(
                1 to 31, 2 to 29, 3 to 31, 4 to 30, 5 to 31, 6 to 30,
                7 to 31, 8 to 31, 9 to 30, 10 to 31, 11 to 30, 12 to 31,
            )
            val hasAnyValidDate = monthRes.values.any { m ->
                val maxDay = maxDaysByMonth[m] ?: 31
                domRes.values.any { d -> d <= maxDay }
            }
            if (!hasAnyValidDate) {
                return null to "Cron date combination never occurs on the calendar."
            }
        }

        val dowSet = dowRes.values.mapTo(LinkedHashSet()) { cronNumberToDayOfWeek(it) }
        return RoutineScheduleSpec.Cron(
            expression = normalized,
            minutes = minRes.values,
            hours = hourRes.values,
            daysOfMonth = domRes.values,
            months = monthRes.values,
            daysOfWeek = dowSet,
            domWildcard = domWildcard,
            dowWildcard = dowWildcard,
        ) to null
    }

    fun parseOrNull(schedule: String): RoutineScheduleSpec? {
        val raw = schedule.trim()
        if (raw.isEmpty()) return null

        if (raw.startsWith("cron:", ignoreCase = true)) {
            val expr = raw.substring(5)
            return parseCronExpression(expr).first
        }

        if (raw.startsWith("once:", ignoreCase = true)) {
            val iso = raw.substring(5)
            val (cleanIso, epochMs) = parseOneShotIsoOrNull(iso) ?: return null
            return RoutineScheduleSpec.OneShot(cleanIso, epochMs)
        }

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

        if (raw.startsWith("cron:", ignoreCase = true)) {
            return parseCronExpression(raw.substring(5)).second
        }

        if (raw.startsWith("once:", ignoreCase = true)) {
            val iso = raw.substring(5).trim()
            if (iso.isEmpty()) return "Select a target date and time for this one-shot routine."
            return if (parseOneShotIsoOrNull(iso) == null) {
                "Invalid one-shot timestamp; expected ISO-8601 (e.g. 2026-12-29T09:00:00Z)."
            } else {
                null
            }
        }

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
            return "Use daily@HH:mm, weekdays@HH:mm, days:mon,wed,fri@HH:mm, every:Nh, once:<iso>, or cron:<5-fields>."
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
        is RoutineScheduleSpec.OneShot ->
            "once:${spec.triggerAtIso.trim()}"
        is RoutineScheduleSpec.Cron ->
            "cron:${spec.expression.trim().replace(whitespaceRegex, " ")}"
    }

    private fun cronDateMatches(spec: RoutineScheduleSpec.Cron, date: LocalDate): Boolean {
        if (date.monthValue !in spec.months) return false
        val domMatch = date.dayOfMonth in spec.daysOfMonth
        val dowMatch = date.dayOfWeek in spec.daysOfWeek
        return when {
            !spec.domWildcard && !spec.dowWildcard -> domMatch || dowMatch
            else -> domMatch && dowMatch
        }
    }

    internal fun computeNextCronTriggerMsOrNull(
        spec: RoutineScheduleSpec.Cron,
        nowMs: Long,
        zoneId: ZoneId,
    ): Long? {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val sortedMinutes = spec.minutes.sorted()
        val sortedHours = spec.hours.sorted()
        val startDate = nowZdt.toLocalDate()
        val maxDate = startDate.plusYears(4)

        var date = startDate
        while (!date.isAfter(maxDate)) {
            if (date.monthValue !in spec.months) {
                date = date.plusMonths(1).withDayOfMonth(1)
                continue
            }
            if (!cronDateMatches(spec, date)) {
                date = date.plusDays(1)
                continue
            }
            for (hour in sortedHours) {
                for (minute in sortedMinutes) {
                    val candidate = ZonedDateTime.of(
                        LocalDateTime.of(date, LocalTime.of(hour, minute)),
                        zoneId,
                    ).withEarlierOffsetAtOverlap()
                    val candidateMs = candidate.toInstant().toEpochMilli()
                    if (candidateMs > nowMs) {
                        return candidateMs
                    }
                }
            }
            date = date.plusDays(1)
        }
        return null
    }

    fun computeNextTriggerMsOrNull(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val spec = parseOrNull(schedule) ?: return null
        return when (spec) {
            is RoutineScheduleSpec.EveryHours -> nowMs + spec.hours * 3_600_000L
            is RoutineScheduleSpec.OneShot ->
                if (spec.triggerAtEpochMs > nowMs) spec.triggerAtEpochMs else null
            is RoutineScheduleSpec.Cron ->
                computeNextCronTriggerMsOrNull(spec, nowMs, zoneId)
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
    ): Long = computeNextTriggerMsOrNull(schedule, nowMs, zoneId)
        ?: throw IllegalArgumentException(validate(schedule) ?: "Invalid routine schedule: $schedule")

    fun formatScheduleLabel(
        schedule: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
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
            is RoutineScheduleSpec.OneShot -> {
                val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(spec.triggerAtEpochMs), zoneId)
                "Once · ${zdt.format(oneShotLabelFormatter)}"
            }
            is RoutineScheduleSpec.Cron -> spec.expression
        }
    }

    fun formatNextRunPreview(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        includeZoneAbbrev: Boolean = false,
    ): String? {
        val nextMs = computeNextTriggerMsOrNull(schedule, nowMs, zoneId) ?: return null
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nextMs), zoneId)
        val day = dayToShortLabel[zdt.dayOfWeek] ?: ""
        val base = String.format(Locale.US, "Next run: %s %02d:%02d", day, zdt.hour, zdt.minute)
        if (!includeZoneAbbrev) return base
        val tzAbbrev = zdt.zone.getDisplayName(TextStyle.SHORT, Locale.US)
        return "$base $tzAbbrev"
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
                val usage = parseUsage(obj)
                val modelId = obj["model"]?.jsonPrimitive?.contentOrNull
                    ?: obj["model_id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["modelId"]?.jsonPrimitive?.contentOrNull
                return ParsedRoutineOutput(
                    conversationId = sid,
                    text = text,
                    isSilent = silent,
                    cliStatus = cliStatus,
                    isEmpty = text.isEmpty(),
                    usage = usage,
                    modelId = modelId?.trim()?.takeIf { it.isNotEmpty() },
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

    private fun parseUsage(root: JsonObject): TokenUsage? {
        val usageObj = (root["usage"] as? JsonObject)
            ?: (root["token_usage"] as? JsonObject)
            ?: (root["tokenUsage"] as? JsonObject)
            ?: (root["tokens"] as? JsonObject)
            ?: return null
        val input = firstLong(usageObj, "input", "inputTokens", "input_tokens", "promptTokens", "prompt_tokens")
            ?.coerceAtLeast(0L)
        val output = firstLong(usageObj, "output", "outputTokens", "output_tokens", "completionTokens", "completion_tokens")
            ?.coerceAtLeast(0L)
        val cached = firstLong(usageObj, "cached", "cachedTokens", "cached_tokens", "cacheReadTokens", "cache_read_tokens")
            ?.coerceAtLeast(0L)
        val rawUsed = firstLong(usageObj, "used", "total", "totalTokens", "total_tokens")
            ?.coerceAtLeast(0L)
        val used = rawUsed ?: if (input != null || output != null || cached != null) {
            (input ?: 0L) + (output ?: 0L) + (cached ?: 0L)
        } else {
            return null
        }
        val size = firstLong(usageObj, "size", "contextSize", "context_size")?.coerceAtLeast(0L) ?: 0L
        return TokenUsage(
            used = used,
            size = size,
            input = input,
            output = output,
            cached = cached,
        )
    }

    private fun firstLong(obj: JsonObject, vararg keys: String): Long? {
        for (key in keys) {
            val value = obj[key]?.jsonPrimitive?.longOrNull
            if (value != null) return value
        }
        return null
    }
}
