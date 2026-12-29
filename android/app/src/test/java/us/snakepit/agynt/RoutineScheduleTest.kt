package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.service.RoutineOutputParser
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduleSpec
import java.time.DayOfWeek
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

    @Test
    fun parsesAndComputesCustomWeekdaySchedules() {
        val utc = ZoneId.of("UTC")
        // Tuesday 2026-12-29 09:00 UTC
        val tuesdayMorning = ZonedDateTime.of(2026, 12, 29, 9, 0, 0, 0, utc).toInstant().toEpochMilli()

        val spec = RoutineSchedule.parseOrNull("days:fri,mon,wed@08:30")
        assertTrue(spec is RoutineScheduleSpec.CustomDays)
        val custom = spec as RoutineScheduleSpec.CustomDays
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), custom.days)
        assertEquals(8, custom.hour)
        assertEquals(30, custom.minute)
        assertEquals("days:mon,wed,fri@08:30", RoutineSchedule.toScheduleString(custom))
        assertEquals("Mon, Wed, Fri at 08:30", RoutineSchedule.formatScheduleLabel("days:mon,wed,fri@08:30"))

        // Next matching day after Tuesday 09:00 is Wednesday Dec 30 08:30 UTC
        val nextWed = RoutineSchedule.computeNextTriggerMs("days:mon,wed,fri@08:30", tuesdayMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 30, 8, 30, 0, 0, utc).toInstant().toEpochMilli(),
            nextWed,
        )
        assertEquals("Next run: Wed 08:30", RoutineSchedule.formatNextRunPreview("days:mon,wed,fri@08:30", tuesdayMorning, utc))

        // On Friday 09:00, days:mon,wed,fri@08:30 wraps over the weekend to Monday Jan 4 08:30 UTC
        val fridayAfter = ZonedDateTime.of(2027, 1, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val nextMon = RoutineSchedule.computeNextTriggerMs("days:mon,wed,fri@08:30", fridayAfter, utc)
        assertEquals(
            ZonedDateTime.of(2027, 1, 4, 8, 30, 0, 0, utc).toInstant().toEpochMilli(),
            nextMon,
        )
        assertEquals("Next run: Mon 08:30", RoutineSchedule.formatNextRunPreview("days:mon,wed,fri@08:30", fridayAfter, utc))
    }

    @Test
    fun rejectsInvalidSchedulesExplicitlyWithoutFallback() {
        val utc = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 29, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val invalidSchedules = listOf(
            "",
            "daly@08:30",
            "daily@25:00",
            "daily@08:60",
            "daily@8:5",
            "weekdays@",
            "days:@08:30",
            "days:mon,funday@08:30",
            "days:mon,,wed@08:30",
            "every:0h",
            "every:25h",
            "every:abc",
        )
        for (bad in invalidSchedules) {
            assertFalse("Expected invalid: $bad", RoutineSchedule.isValid(bad))
            assertNotNull("Expected error message for: $bad", RoutineSchedule.validate(bad))
            assertNull("Expected null trigger for: $bad", RoutineSchedule.computeNextTriggerMsOrNull(bad, nowMs, utc))
            assertNull("Expected null preview for: $bad", RoutineSchedule.formatNextRunPreview(bad, nowMs, utc))
            try {
                RoutineSchedule.computeNextTriggerMs(bad, nowMs, utc)
                fail("Expected IllegalArgumentException for invalid schedule: $bad")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test
    fun buildsSilentPromptAndRemoteSshCommandSafely() {
        val normal = RoutineCommandBuilder.buildEffectivePrompt("Check open PRs", silentUnlessNotable = false)
        assertEquals("Check open PRs", normal)

        val silent = RoutineCommandBuilder.buildEffectivePrompt("Check open PRs", silentUnlessNotable = true)
        assertTrue(silent.contains("[SILENT]"))
        assertTrue(silent.startsWith("Check open PRs"))

        val alreadySilent = RoutineCommandBuilder.buildEffectivePrompt(
            "Check open PRs. Reply [SILENT] if none.",
            silentUnlessNotable = true,
        )
        assertEquals("Check open PRs. Reply [SILENT] if none.", alreadySilent)

        val remoteCmd = RoutineCommandBuilder.buildRemoteShellCommand(
            agyBinPath = "~/.local/bin/agy",
            workspacePath = "~/src/agynt-api",
            prompt = "Check PRs & report 'blockers'",
            agentName = "reviewer",
        )
        assertTrue(remoteCmd.contains("cd -- \"\$HOME/\"'src/agynt-api'"))
        assertTrue(remoteCmd.contains("\"\$HOME/\"'.local/bin/agy'"))
        assertTrue(remoteCmd.contains("'--agent=reviewer'"))
        assertTrue(remoteCmd.contains("--output-format json"))
        assertTrue(remoteCmd.contains("'-p=Check PRs & report '\"'\"'blockers'\"'\"''"))
    }
}
