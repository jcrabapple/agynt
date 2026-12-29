package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.service.RoutineFrequency
import us.snakepit.agynt.service.RoutineOutputParser
import us.snakepit.agynt.service.RoutineSchedule
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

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

    @Test
    fun rejectsMalformedSchedulesWithoutSilentFallback() {
        val invalidInputs = listOf(
            "",
            "   ",
            "daily@25:00",
            "daily@12:60",
            "daily@abc",
            "weekdays@99:00",
            "every:0h",
            "every:25h",
            "weekly@07:30",
            "not-a-schedule",
        )
        invalidInputs.forEach { bad ->
            assertFalse("Expected invalid: '$bad'", RoutineSchedule.isValid(bad))
            assertNotNull("Expected error message for '$bad'", RoutineSchedule.validate(bad))
            assertNull("Expected null next trigger for '$bad'", RoutineSchedule.computeNextTriggerMsOrNull(bad))
            assertEquals("Invalid schedule", RoutineSchedule.formatScheduleLabel(bad))
            var threw = false
            try {
                RoutineSchedule.computeNextTriggerMs(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for '$bad'", threw)
        }
    }

    @Test
    fun buildsPersistedScheduleStringsAndPlainPreviews() {
        val daily = RoutineSchedule.buildScheduleString(RoutineFrequency.DAILY, 7, 30, 6)
        assertEquals("daily@07:30", daily)
        assertEquals("Runs every day at 7:30 AM", RoutineSchedule.formatSchedulePreview(daily, Locale.US))

        val weekdays = RoutineSchedule.buildScheduleString(RoutineFrequency.WEEKDAYS, 18, 5, 6)
        assertEquals("weekdays@18:05", weekdays)
        assertEquals("Runs Monday through Friday at 6:05 PM", RoutineSchedule.formatSchedulePreview(weekdays, Locale.US))

        val hourly = RoutineSchedule.buildScheduleString(RoutineFrequency.EVERY_N_HOURS, 7, 30, 1)
        assertEquals("every:1h", hourly)
        assertEquals("Runs every hour", RoutineSchedule.formatSchedulePreview(hourly, Locale.US))

        val everySix = RoutineSchedule.buildScheduleString(RoutineFrequency.EVERY_N_HOURS, 7, 30, 6)
        assertEquals("every:6h", everySix)
        assertEquals("Runs every 6 hours", RoutineSchedule.formatSchedulePreview(everySix, Locale.US))
    }
}
