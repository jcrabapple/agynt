package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import us.snakepit.agynt.memory.InlineSkillCompiler
import us.snakepit.agynt.service.RoutineCommandBuilder
import us.snakepit.agynt.service.RoutineOutputParser
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduleSpec
import us.snakepit.agynt.service.RoutineScheduler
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

    @Test
    fun prependsRedactedCompiledSkillsToRoutineEffectivePromptAndFormatsUnavailableWarning() {
        val secretToken = "ghp_1234567890abcdefghijklmnopqrstuvwx"
        val compiled = InlineSkillCompiler.compileFromContents(
            requestedSlugs = listOf("repo-audit", "deleted-skill"),
            loadSkill = { slug ->
                if (slug == "repo-audit") {
                    "---\nname: repo-audit\ndescription: Audit repo\nenabled: true\n---\nCheck CI and never leak $secretToken."
                } else {
                    null
                }
            },
        )

        val effective = RoutineCommandBuilder.buildEffectivePrompt(
            prompt = "Check open PRs",
            silentUnlessNotable = true,
            compiledSkills = compiled,
        )
        assertTrue(effective.startsWith("<active_skills>"))
        assertTrue(effective.contains("### /repo-audit"))
        assertTrue(effective.contains("Check open PRs"))
        assertTrue(effective.contains("[SILENT]"))
        assertFalse(effective.contains(secretToken))
        assertFalse(effective.contains("/root/agynt/skills/"))

        val remoteCmd = RoutineCommandBuilder.buildRemoteShellCommand(
            agyBinPath = "~/.local/bin/agy",
            workspacePath = "~/src/agynt-api",
            prompt = effective,
        )
        assertTrue(remoteCmd.contains("<active_skills>"))
        assertFalse(remoteCmd.contains(secretToken))
        assertFalse(remoteCmd.contains("/root/agynt/skills/"))

        val summary = RoutineCommandBuilder.appendSkillWarningToSummary("All checks green", compiled)
        assertTrue(summary.contains("All checks green"))
        assertTrue(summary.contains("Warning: Skipped unavailable skill(s): /deleted-skill"))
    }

    @Test
    fun computesSpringForwardAndFallBackDstNextTriggersWithoutDriftOrDoubleFire() {
        val ny = ZoneId.of("America/New_York")

        // Spring-forward: 2026-03-08 02:00 EST -> 03:00 EDT.
        // 1. Before jump at 01:00 EST, daily@02:30 resolves to 03:30 EDT (first valid instant after gap).
        val beforeSpringGap = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, ny).toInstant().toEpochMilli()
        val springTrigger = RoutineScheduler.computeNextTriggerMs("daily@02:30", beforeSpringGap, ny)
        assertEquals(
            ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, ny).toInstant().toEpochMilli(),
            springTrigger,
        )

        // 2. Immediately after firing at 03:30:01 EDT on spring-forward day, next day MUST return to 02:30 EDT (not drift to 03:30!).
        val afterSpringFire = ZonedDateTime.of(2026, 3, 8, 3, 30, 1, 0, ny).toInstant().toEpochMilli()
        val nextDayAfterSpring = RoutineScheduler.computeNextTriggerMs("daily@02:30", afterSpringFire, ny)
        assertEquals(
            ZonedDateTime.of(2026, 3, 9, 2, 30, 0, 0, ny).toInstant().toEpochMilli(),
            nextDayAfterSpring,
        )

        // 3. Normal wall-clock across spring-forward (2026-03-07 08:30 EST -> 2026-03-08 08:00 EDT).
        val dayBeforeSpring = ZonedDateTime.of(2026, 3, 7, 8, 30, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 8, 8, 0, 0, 0, ny).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("daily@08:00", dayBeforeSpring, ny),
        )

        // 4. Weekdays@02:30 on Saturday 2026-03-07 03:00 EST -> Monday 2026-03-09 02:30 EDT.
        val satBeforeSpring = ZonedDateTime.of(2026, 3, 7, 3, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 9, 2, 30, 0, 0, ny).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("weekdays@02:30", satBeforeSpring, ny),
        )

        // Fall-back: 2026-11-01 01:59:59 EDT (-04:00) -> 01:00:00 EST (-05:00).
        // 5. Before overlap at 00:30 EDT, daily@01:30 selects the earlier (-04:00) occurrence.
        val beforeFallBack = ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, ny).toInstant().toEpochMilli()
        val firstOverlapInstant = RoutineScheduler.computeNextTriggerMs("daily@01:30", beforeFallBack, ny)
        assertEquals(
            java.time.OffsetDateTime.of(2026, 11, 1, 1, 30, 0, 0, java.time.ZoneOffset.ofHours(-4)).toInstant().toEpochMilli(),
            firstOverlapInstant,
        )

        // 6. During the second 01:15 (-05:00) after the routine already fired at 01:30 EDT (-04:00),
        // next trigger MUST jump to 2026-11-02 01:30 EST (-05:00) instead of double-firing at 01:30 EST!
        val duringSecondOverlapHour = java.time.OffsetDateTime
            .of(2026, 11, 1, 1, 15, 0, 0, java.time.ZoneOffset.ofHours(-5))
            .toInstant()
            .toEpochMilli()
        val nextDayAfterFallBack = RoutineScheduler.computeNextTriggerMs("daily@01:30", duringSecondOverlapHour, ny)
        assertEquals(
            ZonedDateTime.of(2026, 11, 2, 1, 30, 0, 0, ny).toInstant().toEpochMilli(),
            nextDayAfterFallBack,
        )

        // 7. Interval schedule across spring-forward adds exact elapsed hours.
        assertEquals(
            beforeSpringGap + 6 * 3_600_000L,
            RoutineScheduler.computeNextTriggerMs("every:6h", beforeSpringGap, ny),
        )
    }

    @Test
    fun parsesAndEvaluatesFiveFieldCronExpressions() {
        val utc = ZoneId.of("UTC")
        // Friday 2026-12-25 10:07 UTC
        val friMorning = ZonedDateTime.of(2026, 12, 25, 10, 7, 0, 0, utc).toInstant().toEpochMilli()

        // Step expression: every 15 minutes
        val next15 = RoutineSchedule.computeNextTriggerMs("cron:*/15 * * * *", friMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 25, 10, 15, 0, 0, utc).toInstant().toEpochMilli(),
            next15,
        )

        // Weekday named range + hour: 09:00 Mon-Fri -> Monday Dec 28 09:00 UTC
        val nextWeekday = RoutineSchedule.computeNextTriggerMs("cron:0 9 * * mon-fri", friMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            nextWeekday,
        )

        // Sunday as 0 and 7 both match Sunday Dec 27 2026
        val nextSun0 = RoutineSchedule.computeNextTriggerMs("cron:30 8 * * 0", friMorning, utc)
        val nextSun7 = RoutineSchedule.computeNextTriggerMs("cron:30 8 * * 7", friMorning, utc)
        val expectedSun = ZonedDateTime.of(2026, 12, 27, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(expectedSun, nextSun0)
        assertEquals(expectedSun, nextSun7)

        // Named months + list + range-with-step
        val namedMonth = RoutineSchedule.computeNextTriggerMs("cron:0 8 1 jan,jun,dec *", friMorning, utc)
        assertEquals(
            ZonedDateTime.of(2027, 1, 1, 8, 0, 0, 0, utc).toInstant().toEpochMilli(),
            namedMonth,
        )

        // Vixie DOM/DOW OR semantics: 15th of month OR every Monday.
        // Starting Fri Dec 25 10:07 -> next match is Mon Dec 28 (via DOW) before Jan 15 (via DOM).
        val orMatch = RoutineSchedule.computeNextTriggerMs("cron:0 9 15 * mon", friMorning, utc)
        assertEquals(
            ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            orMatch,
        )

        // Formatting label
        assertEquals("0 9 * * 1-5", RoutineSchedule.formatScheduleLabel("cron:0 9 * * 1-5"))

        // Invalid cron expressions
        val badCrons = listOf(
            "cron:",
            "cron:* * * *",
            "cron:* * * * * *",
            "cron:60 * * * *",
            "cron:* 24 * * *",
            "cron:* * 0 * *",
            "cron:* * 32 * *",
            "cron:* * * 13 *",
            "cron:* * * * 8",
            "cron:*/0 * * * *",
            "cron:10-5 * * * *",
            "cron:0 0 * foo *",
            "cron:0 0 * * funday",
            "cron:0 0 30 2 *",
        )
        for (bad in badCrons) {
            assertFalse("Expected invalid cron: $bad", RoutineSchedule.isValid(bad))
            assertNotNull("Expected error for bad cron: $bad", RoutineSchedule.validate(bad))
            assertNull("Expected null trigger for bad cron: $bad", RoutineSchedule.computeNextTriggerMsOrNull(bad, friMorning, utc))
        }
    }

    @Test
    fun parsesAndEvaluatesOneShotSchedules() {
        val utc = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 25, 10, 0, 0, 0, utc).toInstant().toEpochMilli()

        // Future ISO Z timestamp
        val futureSpec = RoutineSchedule.parseOrNull("once:2026-12-25T15:30:00Z")
        assertTrue(futureSpec is RoutineScheduleSpec.OneShot)
        val expectedFuture = ZonedDateTime.of(2026, 12, 25, 15, 30, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(expectedFuture, RoutineSchedule.computeNextTriggerMsOrNull("once:2026-12-25T15:30:00Z", nowMs, utc))

        // Future ISO timestamp with offset (+09:00)
        val offsetTrigger = RoutineSchedule.computeNextTriggerMsOrNull("once:2026-12-26T00:30:00+09:00", nowMs, utc)
        assertEquals(expectedFuture, offsetTrigger)

        // Past one-shot returns null next trigger (won't re-arm)
        assertNull(RoutineSchedule.computeNextTriggerMsOrNull("once:2026-12-25T09:59:00Z", nowMs, utc))
        assertNull(RoutineSchedule.computeNextTriggerMsOrNull("once:2026-12-25T10:00:00Z", nowMs, utc))

        // Invalid one-shot syntax
        assertFalse(RoutineSchedule.isValid("once:"))
        assertFalse(RoutineSchedule.isValid("once:not-a-timestamp"))
        assertNotNull(RoutineSchedule.validate("once:2026-99-99"))

        // Formatted label respects timezone
        val tokyoLabel = RoutineSchedule.formatScheduleLabel("once:2026-12-25T15:30:00Z", ZoneId.of("Asia/Tokyo"))
        assertTrue("Expected Tokyo time 00:30 in label, saw: $tokyoLabel", tokyoLabel.contains("00:30"))
    }

    @Test
    fun evaluatesCronExpressionsAcrossIanaTimezonesAndDstTransitions() {
        val ny = ZoneId.of("America/New_York")
        val tokyo = ZoneId.of("Asia/Tokyo")

        // Same instant evaluated in Tokyo vs New York produces different wall-clock trigger times.
        val baseUtc = ZonedDateTime.of(2026, 12, 25, 12, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        val nyTrigger = RoutineScheduler.computeNextTriggerMs("cron:0 9 * * *", baseUtc, ny)
        val tokyoTrigger = RoutineScheduler.computeNextTriggerMs("cron:0 9 * * *", baseUtc, tokyo)
        // At 12:00 UTC: NY is 07:00 EST (same day 09:00 EST = 14:00 UTC); Tokyo is 21:00 JST (next day 09:00 JST = 00:00 UTC Dec 26)
        assertEquals(ZonedDateTime.of(2026, 12, 25, 9, 0, 0, 0, ny).toInstant().toEpochMilli(), nyTrigger)
        assertEquals(ZonedDateTime.of(2026, 12, 26, 9, 0, 0, 0, tokyo).toInstant().toEpochMilli(), tokyoTrigger)

        // Spring-forward: 2026-03-08 02:00 EST -> 03:00 EDT.
        val beforeSpringGap = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, ny).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("cron:30 2 * * *", beforeSpringGap, ny),
        )
        val afterSpringFire = ZonedDateTime.of(2026, 3, 8, 3, 30, 1, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 9, 2, 30, 0, 0, ny).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("cron:30 2 * * *", afterSpringFire, ny),
        )

        // Fall-back: 2026-11-01 01:59:59 EDT (-04:00) -> 01:00:00 EST (-05:00).
        val beforeFallBack = ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            java.time.OffsetDateTime.of(2026, 11, 1, 1, 30, 0, 0, java.time.ZoneOffset.ofHours(-4)).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("cron:30 1 * * *", beforeFallBack, ny),
        )
        val duringSecondOverlapHour = java.time.OffsetDateTime
            .of(2026, 11, 1, 1, 15, 0, 0, java.time.ZoneOffset.ofHours(-5))
            .toInstant()
            .toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 11, 2, 1, 30, 0, 0, ny).toInstant().toEpochMilli(),
            RoutineScheduler.computeNextTriggerMs("cron:30 1 * * *", duringSecondOverlapHour, ny),
        )
    }
}
