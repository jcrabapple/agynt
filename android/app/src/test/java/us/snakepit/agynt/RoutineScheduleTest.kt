package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.service.RoutineOutputParser
import us.snakepit.agynt.service.RoutineSchedule
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class RoutineScheduleTest {

    @Test
    fun computesDailyWeekdayAndIntervalNextTriggers() {
        val utc = ZoneId.of("UTC")
        // Friday 2026-12-25 10:00 UTC
        val fridayMorning = ZonedDateTime.of(2026, 12, 25, 10, 0, 0, 0, utc).toInstant().toEpochMilli()

        // Same day later
        val laterToday = RoutineSchedule.computeNextTriggerMs("daily@18:30", fridayMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 25, 18, 30, 0, 0, utc).toInstant().toEpochMilli(),
            laterToday,
        )

        // Already passed -> tomorrow (Saturday)
        val tomorrow = RoutineSchedule.computeNextTriggerMs("daily@07:30", fridayMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 26, 7, 30, 0, 0, utc).toInstant().toEpochMilli(),
            tomorrow,
        )

        // Weekdays skips Sat/Sun -> Monday Dec 28
        val monday = RoutineSchedule.computeNextTriggerMs("weekdays@07:30", fridayMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 28, 7, 30, 0, 0, utc).toInstant().toEpochMilli(),
            monday,
        )

        // Interval
        val sixHours = RoutineSchedule.computeNextTriggerMs("every:6h", fridayMorning, utc)
        assertEquals(fridayMorning + 6 * 3_600_000L, sixHours)

        // Labels
        assertEquals("Daily at 07:30", RoutineSchedule.formatScheduleLabel("daily@7:30"))
        assertEquals("Weekdays at 08:00", RoutineSchedule.formatScheduleLabel("weekdays@08:00"))
        assertEquals("Every 6h", RoutineSchedule.formatScheduleLabel("every:6h"))
    }

    @Test
    fun parsesRoutineOutputJsonPlainAndSilent() {
        val jsonOut = RoutineOutputParser.parse(
            """{"conversation_id":"conv_42","response":"Good morning! You have 2 events."}""",
        )
        assertEquals("conv_42", jsonOut.conversationId)
        assertEquals("Good morning! You have 2 events.", jsonOut.text)
        assertFalse(jsonOut.isSilent)

        val silentJson = RoutineOutputParser.parse(
            """{"conversation_id":"conv_43","response":"[SILENT]"}""",
        )
        assertTrue(silentJson.isSilent)
        assertFalse(silentJson.isEmpty)

        val silentPlain = RoutineOutputParser.parse("[silent] nothing urgent")
        assertTrue(silentPlain.isSilent)
        assertFalse(silentPlain.isEmpty)

        val cancelled = RoutineOutputParser.parse(
            """{"conversation_id":"c1","status":"CANCELLED","response":""}""",
        )
        assertFalse(cancelled.isSilent)
        assertTrue(cancelled.isEmpty)
        assertEquals("CANCELLED", cancelled.cliStatus)

        val blank = RoutineOutputParser.parse("   ")
        assertFalse(blank.isSilent)
        assertTrue(blank.isEmpty)
    }

    @Test
    fun buildsRoutinePrintCommandWithAttachedPromptFlag() {
        val cmd = RoutineCommandBuilder.buildCommand("- Summarize today's agenda")
        assertEquals(
            listOf(
                "/root/.local/bin/agy",
                "--agent",
                "agynt",
                "--dangerously-skip-permissions",
                "--output-format",
                "json",
                "--print-timeout",
                "150s",
                "-p=- Summarize today's agenda",
            ),
            cmd,
        )
        assertFalse(cmd.contains("-p"))
    }
}
