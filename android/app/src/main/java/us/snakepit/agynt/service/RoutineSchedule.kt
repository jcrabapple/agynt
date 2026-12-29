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

/**
 * Pure JVM schedule math for local routines:
 *   - `daily@HH:mm`
 *   - `weekdays@HH:mm`
 *   - `every:Nh` (1..24)
 */
object RoutineSchedule {
    private val timeRegex = Regex("""^(\d{1,2}):(\d{2})$""")
    private val everyRegex = Regex("""^every:(\d+)h$""", RegexOption.IGNORE_CASE)

    fun computeNextTriggerMs(
        schedule: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val raw = schedule.trim()
        everyRegex.matchEntire(raw)?.let { match ->
            val hours = (match.groupValues[1].toIntOrNull() ?: 6).coerceIn(1, 24)
            return nowMs + hours * 3_600_000L
        }

        val parts = raw.split("@", limit = 2)
        if (parts.size == 2) {
            val mode = parts[0].trim().lowercase(Locale.US)
            val timeMatch = timeRegex.matchEntire(parts[1].trim())
            if (timeMatch != null) {
                val hour = (timeMatch.groupValues[1].toIntOrNull() ?: 7).coerceIn(0, 23)
                val minute = (timeMatch.groupValues[2].toIntOrNull() ?: 30).coerceIn(0, 59)
                val targetTime = LocalTime.of(hour, minute)
                val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
                var candidate = nowZdt.with(targetTime).withSecond(0).withNano(0)
                if (!candidate.isAfter(nowZdt)) {
                    candidate = candidate.plusDays(1)
                }
                if (mode == "weekdays") {
                    while (candidate.dayOfWeek == DayOfWeek.SATURDAY || candidate.dayOfWeek == DayOfWeek.SUNDAY) {
                        candidate = candidate.plusDays(1)
                    }
                }
                return candidate.toInstant().toEpochMilli()
            }
        }

        // Safe fallback: 24h from now
        return nowMs + 86_400_000L
    }

    fun formatScheduleLabel(schedule: String): String {
        val raw = schedule.trim()
        everyRegex.matchEntire(raw)?.let { match ->
            val hours = (match.groupValues[1].toIntOrNull() ?: 6).coerceIn(1, 24)
            return "Every ${hours}h"
        }
        val parts = raw.split("@", limit = 2)
        if (parts.size == 2) {
            val mode = parts[0].trim().lowercase(Locale.US)
            val timeMatch = timeRegex.matchEntire(parts[1].trim())
            if (timeMatch != null) {
                val hh = (timeMatch.groupValues[1].toIntOrNull() ?: 0).coerceIn(0, 23)
                val mm = (timeMatch.groupValues[2].toIntOrNull() ?: 0).coerceIn(0, 59)
                val formatted = String.format(Locale.US, "%02d:%02d", hh, mm)
                return when (mode) {
                    "weekdays" -> "Weekdays at $formatted"
                    else -> "Daily at $formatted"
                }
            }
        }
        return raw.ifEmpty { "Daily at 07:30" }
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
