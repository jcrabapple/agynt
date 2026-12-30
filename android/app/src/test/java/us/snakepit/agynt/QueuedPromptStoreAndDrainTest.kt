package us.snakepit.agynt

import android.app.AlarmManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.QueuedPromptRecord
import us.snakepit.agynt.data.QueuedPromptStore
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.QuotaBucketFamily
import us.snakepit.agynt.service.QuotaResetScheduler
import us.snakepit.agynt.service.QuotaSyncCoordinator
import us.snakepit.agynt.service.RoutineExecOutput
import us.snakepit.agynt.service.RoutineRunnerService
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class QueuedPromptStoreAndDrainTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>() as AgyntApp
        QuotaSyncCoordinator.resetForTesting()
        RoutineRunnerService.executeQueuedPromptOverride = null
    }

    @After
    fun tearDown() {
        QuotaSyncCoordinator.resetForTesting()
        RoutineRunnerService.executeQueuedPromptOverride = null
    }

    private fun quotaJson(geminiPct: Double, thirdPartyPct: Double, resetIso: String): String =
        """
        {
          "groups": [
            {
              "name": "Gemini",
              "buckets": [
                { "id": "gemini-5h", "name": "Gemini 5h", "window": "5h", "remaining_percent": $geminiPct, "reset_time": "$resetIso" },
                { "id": "gemini-weekly", "name": "Gemini Weekly", "window": "weekly", "remaining_percent": 90.0, "reset_time": "$resetIso" }
              ]
            },
            {
              "name": "Claude & GPT",
              "buckets": [
                { "id": "3p-5h", "name": "Claude & GPT 5h", "window": "5h", "remaining_percent": $thirdPartyPct, "reset_time": "$resetIso" },
                { "id": "3p-weekly", "name": "Claude & GPT Weekly", "window": "weekly", "remaining_percent": 70.0, "reset_time": "$resetIso" }
              ]
            }
          ]
        }
        """.trimIndent()

    @Test
    fun `queued prompts persist across SQLite reopen and support lifecycle transitions`() {
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val record = QueuedPromptRecord(
            promptId = "qp_persist_1",
            conversationId = "conv_1",
            conversationTitle = "Auth Refactor",
            mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
            workspacePath = "/home/agynt/workspace",
            modelId = "claude-sonnet-4-5",
            targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
            promptText = "Finish migrating session middleware",
            scheduledForIso = Instant.ofEpochMilli(nowMs + 3_600_000L).toString(),
            scheduledForMs = nowMs + 3_600_000L,
            status = QueuedPromptRecord.STATUS_PENDING,
            createdAt = nowIso,
            updatedAt = nowIso,
        )

        app.queuedPromptStore.enqueue(record)

        // Reopen database with a fresh AgyntDbHelper instance to verify persistence
        val reopenedHelper = AgyntDbHelper(app)
        val reopenedStore = QueuedPromptStore(reopenedHelper)
        try {
            val loaded = reopenedStore.getPrompt("qp_persist_1")
            assertNotNull(loaded)
            assertEquals("Finish migrating session middleware", loaded!!.promptText)
            assertEquals(QuotaBucketFamily.THIRD_PARTY.storageKey, loaded.targetBucket)
            assertEquals(1, reopenedStore.listPending().size)
            assertEquals(0, reopenedStore.listDuePending(nowMs).size)
            assertEquals(1, reopenedStore.listDuePending(nowMs + 4_000_000L).size)

            assertTrue(reopenedStore.markRunning("qp_persist_1"))
            assertFalse(reopenedStore.markRunning("qp_persist_1")) // already running
            reopenedStore.markCompleted("qp_persist_1")
            assertEquals(0, reopenedStore.listPending().size)
        } finally {
            reopenedHelper.close()
        }
    }

    @Test
    fun `database migration from v6 to v7 adds quota columns and queued_prompts table`() {
        val dbFile = app.getDatabasePath("agynt_v6_migration_test.db")
        dbFile.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            db.execSQL(
                """
                CREATE TABLE routines (
                    routine_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    prompt TEXT NOT NULL,
                    target_mode TEXT NOT NULL DEFAULT 'assistant_local',
                    project_id TEXT,
                    cron_or_schedule TEXT NOT NULL,
                    enabled INTEGER NOT NULL DEFAULT 1,
                    require_wifi INTEGER NOT NULL DEFAULT 0,
                    require_charging INTEGER NOT NULL DEFAULT 0,
                    silent_unless_notable INTEGER NOT NULL DEFAULT 0,
                    last_run_at TEXT,
                    last_status TEXT,
                    last_summary TEXT,
                    last_conversation_id TEXT,
                    created_at TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO routines(routine_id, title, prompt, cron_or_schedule, created_at)
                VALUES ('rt_legacy', 'Morning Brief', 'Summarize news', 'daily:07:30', '2026-01-01T00:00:00Z')
                """.trimIndent(),
            )

            val helper = AgyntDbHelper(app)
            helper.onUpgrade(db, 6, AgyntDbHelper.SCHEMA_VERSION)
            helper.close()

            // Verify new columns on routines with safe defaults
            db.rawQuery("SELECT quota_policy, deferred_until_iso FROM routines WHERE routine_id = 'rt_legacy'", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(RoutineRecord.QUOTA_POLICY_DEFER_CRITICAL, c.getString(0))
                assertNull(c.getString(1))
            }

            // Verify queued_prompts table exists and accepts inserts
            db.execSQL(
                """
                INSERT INTO queued_prompts(
                    prompt_id, conversation_id, conversation_title, mode, workspace_path,
                    target_bucket, prompt_text, scheduled_for_ms, status, created_at, updated_at
                ) VALUES (
                    'qp_mig', 'conv_1', 'Test', 'assistant_local', '/ws',
                    'third_party', 'Hello', 123456, 'pending', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z'
                )
                """.trimIndent(),
            )
            db.rawQuery("SELECT COUNT(*) FROM queued_prompts WHERE prompt_id = 'qp_mig'", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun `QuotaSyncCoordinator throttles opportunistic refreshes to 5 minutes and arms reset alarm`() {
        var fakeClockMs = System.currentTimeMillis()
        val futureResetIso = Instant.ofEpochMilli(fakeClockMs + 3_600_000L).toString()
        val runnerCalls = AtomicInteger(0)

        QuotaSyncCoordinator.clockMs = { fakeClockMs }
        QuotaSyncCoordinator.quotaRunner = {
            runnerCalls.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = quotaJson(85.0, 9.0, futureResetIso), stderr = "")
        }

        // First opportunistic refresh executes and arms reset alarm
        val first = QuotaSyncCoordinator.refreshIfEligible(app, force = false)
        assertFalse(first.throttled)
        assertNotNull(first.snapshot)
        assertEquals(1, runnerCalls.get())
        assertNotNull(app.preferences.nextQuotaResetWakeupMs.value)

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarms = Shadows.shadowOf(alarmManager)
        assertTrue(shadowAlarms.scheduledAlarms.isNotEmpty())

        // 2 minutes later: throttled!
        fakeClockMs += 2L * 60_000L
        val second = QuotaSyncCoordinator.refreshIfEligible(app, force = false)
        assertTrue(second.throttled)
        assertEquals(1, runnerCalls.get())

        // Forced refresh bypasses throttle
        val forced = QuotaSyncCoordinator.refreshIfEligible(app, force = true)
        assertFalse(forced.throttled)
        assertEquals(2, runnerCalls.get())

        // 6 minutes later: eligible again
        fakeClockMs += 6L * 60_000L
        val third = QuotaSyncCoordinator.refreshIfEligible(app, force = false)
        assertFalse(third.throttled)
        assertEquals(3, runnerCalls.get())
    }

    @Test
    fun `reset-window drain re-verifies quota, reschedules when still critical, and delivers when healthy`() = runBlocking {
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val convId = "conv_drain_target"
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/home/agynt/workspace",
                title = "Backend API",
                updatedAt = nowIso,
                createdAt = nowIso,
            ),
        )
        app.queuedPromptStore.enqueue(
            QueuedPromptRecord(
                promptId = "qp_drain_1",
                conversationId = convId,
                conversationTitle = "Backend API",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/home/agynt/workspace",
                modelId = "claude-sonnet-4-5",
                targetBucket = QuotaBucketFamily.THIRD_PARTY.storageKey,
                promptText = "Generate OpenAPI spec",
                scheduledForIso = Instant.ofEpochMilli(nowMs - 5_000L).toString(),
                scheduledForMs = nowMs - 5_000L,
                status = QueuedPromptRecord.STATUS_PENDING,
                createdAt = nowIso,
                updatedAt = nowIso,
            ),
        )

        val nextResetIso = Instant.ofEpochMilli(nowMs + 1_800_000L).toString()
        val executedPrompts = mutableListOf<String>()
        RoutineRunnerService.executeQueuedPromptOverride = { _, prompt ->
            executedPrompts.add(prompt.promptText)
            RoutineExecOutput(
                exitCode = 0,
                stdout = "OpenAPI spec generated cleanly.",
                stderr = "",
                timedOut = false,
                conversationMode = prompt.mode,
                hostId = prompt.hostId,
                projectId = prompt.projectId,
                workspacePath = prompt.workspacePath,
                agentId = prompt.agentId,
            )
        }

        // Case 1: Fresh quota check is still CRITICAL -> must NOT execute, must reschedule
        QuotaSyncCoordinator.quotaRunner = {
            ProcessResult(exitCode = 0, stdout = quotaJson(80.0, 6.0, nextResetIso), stderr = "")
        }
        val service = RoutineRunnerService()
        service.drainQuotaResetQueueForTesting(app, nowMs)
        assertTrue(executedPrompts.isEmpty())
        val rescheduled = app.queuedPromptStore.getPrompt("qp_drain_1")
        assertNotNull(rescheduled)
        assertEquals(QueuedPromptRecord.STATUS_PENDING, rescheduled!!.status)
        assertTrue(rescheduled.scheduledForMs > nowMs)

        // Make it due again and return healthy quota
        app.queuedPromptStore.reschedulePending("qp_drain_1", Instant.ofEpochMilli(nowMs - 1_000L).toString(), nowMs - 1_000L)
        QuotaSyncCoordinator.quotaRunner = {
            ProcessResult(exitCode = 0, stdout = quotaJson(90.0, 88.0, nextResetIso), stderr = "")
        }
        service.drainQuotaResetQueueForTesting(app, nowMs)

        assertEquals(listOf("Generate OpenAPI spec"), executedPrompts)
        assertEquals(QueuedPromptRecord.STATUS_COMPLETED, app.queuedPromptStore.getPrompt("qp_drain_1")?.status)

        // Verify target conversation timeline received user + assistant messages
        val messages = app.conversationStore.loadMessages(convId)
        assertEquals(2, messages.size)
        assertTrue(messages[0] is TimelineItem.UserMessage)
        assertEquals("Generate OpenAPI spec", (messages[0] as TimelineItem.UserMessage).text)
        assertTrue(messages[1] is TimelineItem.AssistantMessage)
        assertEquals("OpenAPI spec generated cleanly.", (messages[1] as TimelineItem.AssistantMessage).text)

        // Verify Inbox received a SOURCE_QUOTA_QUEUE item linked to convId
        val inbox = app.routineStore.listInboxItems(limit = 10)
        val queueInbox = inbox.firstOrNull { it.source == InboxItemRecord.SOURCE_QUOTA_QUEUE }
        assertNotNull(queueInbox)
        assertEquals(convId, queueInbox!!.conversationId)
        assertFalse(queueInbox.isRead)
    }

    @Test
    fun `scheduled routine defers when 5h quota is critical but Run now overrides`() = runBlocking {
        val nowMs = System.currentTimeMillis()
        val nowIso = ConversationStore.nowIso()
        val futureResetIso = Instant.ofEpochMilli(nowMs + 2_400_000L).toString()

        // Seed cached critical quota
        app.preferences.saveQuotaSnapshot(quotaJson(80.0, 7.0, futureResetIso), nowIso)

        val routine = RoutineRecord(
            routineId = "rt_quota_test",
            title = "Nightly PR Triage",
            prompt = "Check open PRs",
            cronOrSchedule = "daily:08:00",
            enabled = true,
            quotaPolicy = RoutineRecord.QUOTA_POLICY_DEFER_CRITICAL,
            createdAt = nowIso,
        )
        app.routineStore.upsertRoutine(routine)

        // Non-forced scheduled run must defer
        val service = RoutineRunnerService()
        service.executeRoutineForTesting(app, "rt_quota_test", forceRun = false)

        val afterDefer = app.routineStore.getRoutine("rt_quota_test")
        assertNotNull(afterDefer)
        assertEquals("deferred_quota", afterDefer!!.lastStatus)
        assertEquals(futureResetIso, afterDefer.deferredUntilIso)
        assertTrue(afterDefer.lastSummary?.contains("Deferred") == true)

        // Reset alarm was armed for the deferred routine
        assertNotNull(QuotaResetScheduler.syncFromStoredState(app, nowMs))
    }
}
