package us.snakepit.agynt

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineStore

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class RoutineStoreTest {

    @Test
    fun managesRoutinesAndInboxLifecycle() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            val rt = RoutineRecord(
                routineId = "rt_1",
                title = "Morning Briefing",
                prompt = "Summarize my day.",
                cronOrSchedule = "daily@07:30",
                enabled = true,
                requireWifi = true,
                createdAt = "2026-12-29T01:00:00Z",
            )
            store.upsertRoutine(rt)
            assertEquals(1, store.listRoutines().size)
            assertEquals(1, store.listRoutines(enabledOnly = true).size)

            store.setRoutineEnabled("rt_1", false)
            assertFalse(store.getRoutine("rt_1")!!.enabled)
            assertTrue(store.listRoutines(enabledOnly = true).isEmpty())

            store.recordRunResult("rt_1", "2026-12-29T07:30:00Z", "ok", "All clear", "rconv_1")
            val ran = store.getRoutine("rt_1")!!
            assertEquals("ok", ran.lastStatus)
            assertEquals("All clear", ran.lastSummary)
            assertEquals("rconv_1", ran.lastConversationId)

            assertTrue(store.deleteRoutine("rt_1"))
            assertNull(store.getRoutine("rt_1"))

            // Inbox CRUD
            store.addInboxItem(
                InboxItemRecord("i1", InboxItemRecord.SOURCE_ROUTINE, "Morning", "Summary 1", "rconv_1", false, "2026-12-29T07:30:00Z"),
            )
            store.addInboxItem(
                InboxItemRecord("i2", InboxItemRecord.SOURCE_PUSH_HOOK, "Workstation", "Build passed", null, false, "2026-12-29T08:00:00Z"),
            )
            assertEquals(2, store.unreadCount())
            assertEquals("i2", store.listInboxItems().first().itemId)

            store.markInboxRead("i2")
            assertEquals(1, store.unreadCount())
            assertEquals(listOf("i1"), store.listInboxItems(unreadOnly = true).map { it.itemId })

            store.markAllInboxRead()
            assertEquals(0, store.unreadCount())

            assertTrue(store.deleteInboxItem("i1"))
            assertEquals(1, store.listInboxItems().size)
        } finally {
            helper.close()
        }
    }

    @Test
    fun recordsRunHistoryPrunesTo50AndPreservesRunsOnEdit() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            val rt = RoutineRecord(
                routineId = "rt_hist",
                title = "PR Triage",
                prompt = "Check open PRs.",
                targetMode = ConversationRecord.MODE_PROJECT_SSH,
                projectId = "proj_api",
                cronOrSchedule = "days:mon,wed,fri@08:30",
                enabled = true,
                requireWifi = true,
                silentUnlessNotable = true,
                createdAt = "2026-12-29T01:00:00Z",
            )
            store.upsertRoutine(rt)

            val saved = store.getRoutine("rt_hist")!!
            assertEquals(ConversationRecord.MODE_PROJECT_SSH, saved.targetMode)
            assertEquals("proj_api", saved.projectId)
            assertTrue(saved.silentUnlessNotable)

            // Record 60 runs across all statuses and verify newest 50 are retained
            for (i in 1..60) {
                val status = when (i % 4) {
                    0 -> "error"
                    1 -> "ok"
                    2 -> "silent"
                    else -> "skipped_constraints"
                }
                val ts = String.format("2026-12-29T%02d:%02d:00Z", i / 60, i % 60)
                store.recordRunResult(
                    routineId = "rt_hist",
                    runAtIso = ts,
                    status = status,
                    summary = "Run #$i",
                    conversationId = if (status == "ok") "conv_$i" else null,
                )
            }

            val runs = store.listRoutineRuns("rt_hist")
            assertEquals(RoutineStore.MAX_RUN_HISTORY_PER_ROUTINE, runs.size)
            assertEquals("Run #60", runs.first().summary)
            assertEquals("Run #11", runs.last().summary)
            assertEquals(50, store.listRoutineRunCounts()["rt_hist"])

            // Editing the routine in place must NOT cascade-delete routine_runs
            store.upsertRoutine(
                saved.copy(
                    title = "PR Triage Updated",
                    cronOrSchedule = "daily@09:00",
                    silentUnlessNotable = false,
                ),
            )
            val edited = store.getRoutine("rt_hist")!!
            assertEquals("PR Triage Updated", edited.title)
            assertFalse(edited.silentUnlessNotable)
            assertEquals(50, store.listRoutineRuns("rt_hist").size)

            // Deleting the routine must cascade-delete all routine_runs
            assertTrue(store.deleteRoutine("rt_hist"))
            assertTrue(store.listRoutineRuns("rt_hist").isEmpty())
            assertNull(store.listRoutineRunCounts()["rt_hist"])
        } finally {
            helper.close()
        }
    }

    @Test
    fun migratesV2DatabaseToV3PreservingExistingRoutines() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        // Create a v2 database with the exact v2 routines schema (no silent_unless_notable, no routine_runs)
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE routines (
                    routine_id           TEXT PRIMARY KEY,
                    title                TEXT NOT NULL,
                    prompt               TEXT NOT NULL,
                    target_mode          TEXT NOT NULL DEFAULT 'assistant_local',
                    project_id           TEXT,
                    cron_or_schedule     TEXT NOT NULL,
                    enabled              INTEGER NOT NULL DEFAULT 1,
                    require_wifi         INTEGER NOT NULL DEFAULT 0,
                    require_charging     INTEGER NOT NULL DEFAULT 0,
                    last_run_at          TEXT,
                    last_status          TEXT,
                    last_summary         TEXT,
                    last_conversation_id TEXT,
                    created_at           TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO routines (routine_id, title, prompt, cron_or_schedule, enabled, created_at)
                VALUES
                    ('rt_v2_daily', 'Daily Brief', 'Summarize day', 'daily@07:30', 1, '2026-12-01T00:00:00Z'),
                    ('rt_v2_week', 'Work Check', 'Check standup', 'weekdays@09:00', 1, '2026-12-01T00:00:00Z'),
                    ('rt_v2_int', 'Pulse', 'Check inbox', 'every:6h', 1, '2026-12-01T00:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 2
        } finally {
            rawDb.close()
        }

        // Opening via AgyntDbHelper (version 3) must migrate cleanly without losing existing routines
        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            val migrated = store.listRoutines()
            assertEquals(3, migrated.size)
            val daily = store.getRoutine("rt_v2_daily")!!
            assertEquals("daily@07:30", daily.cronOrSchedule)
            assertFalse(daily.silentUnlessNotable)
            assertEquals("weekdays@09:00", store.getRoutine("rt_v2_week")!!.cronOrSchedule)
            assertEquals("every:6h", store.getRoutine("rt_v2_int")!!.cronOrSchedule)

            // Verify routine_runs table is usable immediately after migration
            store.recordRunResult("rt_v2_daily", "2026-12-29T07:30:00Z", "silent", "No alert needed ([SILENT]).", null)
            val runs = store.listRoutineRuns("rt_v2_daily")
            assertEquals(1, runs.size)
            assertEquals("silent", runs.first().status)
            assertTrue(daily.skillSlugs.isEmpty())
        } finally {
            helper.close()
        }
    }

    @Test
    fun persistsAndUpdatesRoutineSkillSlugsAcrossReopen() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        if (dbFile.exists()) dbFile.delete()

        val helper1 = AgyntDbHelper(context)
        try {
            val store1 = RoutineStore(helper1)
            store1.upsertRoutine(
                RoutineRecord(
                    routineId = "rt_skills",
                    title = "Morning Audit",
                    prompt = "Audit open PRs.",
                    targetMode = ConversationRecord.MODE_PROJECT_SSH,
                    projectId = "proj_api",
                    cronOrSchedule = "daily@08:00",
                    skillSlugs = listOf("code-review", "release-check", "code-review", "/triage"),
                    createdAt = "2026-12-30T00:00:00Z",
                ),
            )
        } finally {
            helper1.close()
        }

        // Reopen database to verify persistence across app restarts
        val helper2 = AgyntDbHelper(context)
        try {
            val store2 = RoutineStore(helper2)
            val loaded = store2.getRoutine("rt_skills")!!
            assertEquals(listOf("code-review", "release-check", "triage"), loaded.skillSlugs)

            // Update skills and confirm update persists
            store2.upsertRoutine(loaded.copy(skillSlugs = listOf("release-check")))
            assertEquals(listOf("release-check"), store2.getRoutine("rt_skills")!!.skillSlugs)
        } finally {
            helper2.close()
        }
    }

    @Test
    fun migratesV8DatabaseToV9PreservingRoutinesWithSafeDefaults() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE routines (
                    routine_id            TEXT PRIMARY KEY,
                    title                 TEXT NOT NULL,
                    prompt                TEXT NOT NULL,
                    target_mode           TEXT NOT NULL DEFAULT 'assistant_local',
                    project_id            TEXT,
                    cron_or_schedule      TEXT NOT NULL,
                    enabled               INTEGER NOT NULL DEFAULT 1,
                    require_wifi          INTEGER NOT NULL DEFAULT 0,
                    require_charging      INTEGER NOT NULL DEFAULT 0,
                    silent_unless_notable INTEGER NOT NULL DEFAULT 0,
                    quota_policy          TEXT NOT NULL DEFAULT 'protect',
                    deferred_until_iso    TEXT,
                    last_run_at           TEXT,
                    last_status           TEXT,
                    last_summary          TEXT,
                    last_conversation_id  TEXT,
                    created_at            TEXT NOT NULL
                )
                """.trimIndent(),
            )
            rawDb.execSQL(
                """
                INSERT INTO routines (routine_id, title, prompt, cron_or_schedule, enabled, created_at)
                VALUES ('rt_v8', 'Legacy Daily', 'Check agenda', 'daily@08:00', 1, '2026-12-01T00:00:00Z')
                """.trimIndent(),
            )
            rawDb.version = 8
        } finally {
            rawDb.close()
        }

        val helper = AgyntDbHelper(context)
        val store = RoutineStore(helper)
        try {
            val migrated = store.getRoutine("rt_v8")!!
            assertEquals("Legacy Daily", migrated.title)
            assertEquals("daily@08:00", migrated.cronOrSchedule)
            assertNull(migrated.timezoneId)
            assertNull(migrated.maxRuns)
            assertEquals(0, migrated.completedRuns)
            assertEquals(RoutineRecord.DELIVERY_INBOX_NOTIFY, migrated.deliveryTarget)
            assertNull(migrated.deliveryConversationId)

            // Verify new columns persist and incrementCompletedRuns updates atomically.
            store.upsertRoutine(
                migrated.copy(
                    cronOrSchedule = "cron:0 9 * * 1-5",
                    timezoneId = "America/New_York",
                    maxRuns = 5,
                    deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
                    deliveryConversationId = "conv_target_1",
                ),
            )
            val updated = store.getRoutine("rt_v8")!!
            assertEquals("cron:0 9 * * 1-5", updated.cronOrSchedule)
            assertEquals("America/New_York", updated.timezoneId)
            assertEquals(5, updated.maxRuns)
            assertEquals(0, updated.completedRuns)
            assertEquals(RoutineRecord.DELIVERY_CONVERSATION, updated.deliveryTarget)
            assertEquals("conv_target_1", updated.deliveryConversationId)

            assertEquals(1, store.incrementCompletedRuns("rt_v8"))
            assertEquals(2, store.incrementCompletedRuns("rt_v8"))
            assertEquals(2, store.getRoutine("rt_v8")!!.completedRuns)
        } finally {
            helper.close()
        }
    }
}
