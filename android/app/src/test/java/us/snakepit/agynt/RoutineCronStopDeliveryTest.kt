package us.snakepit.agynt

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.RoutineExecOutput
import us.snakepit.agynt.service.RoutineReceiver
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.MindInboxUiState
import us.snakepit.agynt.ui.MindScreen
import us.snakepit.agynt.ui.MindSection
import us.snakepit.agynt.ui.MindSettingsUiState
import us.snakepit.agynt.ui.MindToolsUiState
import us.snakepit.agynt.ui.RoutineDraft
import us.snakepit.agynt.ui.RoutineEditorSheet
import us.snakepit.agynt.ui.controllers.RoutineAndPushCoordinator
import us.snakepit.agynt.ui.formatRoutineNextRunPreview
import us.snakepit.agynt.ui.validateRoutineDraft
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class RoutineCronStopDeliveryTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        RoutineRunnerService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.stopServiceStarter = { ctx, intent -> ctx.startService(intent) }
        RoutineRunnerService.executeRoutineOverride = null
    }

    @After
    fun tearDown() {
        RoutineRunnerService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.stopServiceStarter = { ctx, intent -> ctx.startService(intent) }
        RoutineRunnerService.executeRoutineOverride = null
        app.onInboxChanged = null
        app.onRoutineFinished = null
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    private fun awaitServiceStopped(service: RoutineRunnerService, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(15)
        }
    }

    private fun pumpFrames(steps: Int = 6) {
        repeat(steps) {
            ShadowLooper.idleMainLooper()
        }
    }

    private fun findRootsForTest(group: ViewGroup, out: MutableList<RootForTest>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) out += child
            if (child is ViewGroup) findRootsForTest(child, out)
        }
    }

    private fun collectNodes(
        activity: ComponentActivity,
        includeDialogs: Boolean = true,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        (activity.window.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        if (includeDialogs) {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { dialog ->
                (dialog.window?.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
            }
            runCatching {
                val shadowWm = Shadow.extract<ShadowWindowManagerImpl>(activity.windowManager)
                shadowWm.views.forEach { view ->
                    if (view is ViewGroup) findRootsForTest(view, roots)
                }
            }
        }
        return roots.distinct().flatMap {
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled)
        }
    }

    private fun SemanticsNode.allLabels(): List<String> {
        val texts = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val descs = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return texts + descs
    }

    private fun clickNode(activity: ComponentActivity, label: String, includeDialogs: Boolean = true) {
        val merged = collectNodes(activity, includeDialogs = includeDialogs, mergingEnabled = true)
        val target = merged.firstOrNull { node ->
            node.allLabels().any { it == label || it.contains(label) } &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        } ?: error("Could not find clickable node matching '$label'. Labels=${merged.flatMap { it.allLabels() }}")
        target.config[SemanticsActions.OnClick].action?.invoke()
        pumpFrames()
    }

    @Test
    fun stopActionCancelsInFlightRoutineRecordsCancelledWithoutFailureAlertAndKeepsAlarmArmed() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val routine = RoutineRecord(
            routineId = "rt_stop_me",
            title = "Long Research",
            prompt = "Research thoroughly",
            cronOrSchedule = "cron:0 9 * * 1-5",
            timezoneId = "America/New_York",
            enabled = true,
            createdAt = "2026-12-25T00:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)
        RoutineScheduler.scheduleRoutine(app, routine)

        val am = app.getSystemService(AlarmManager::class.java)
        assertTrue(
            "Expected future alarm to be armed",
            shadowOf(am).scheduledAlarms.isNotEmpty(),
        )

        val startedLatch = CountDownLatch(1)
        val finishedLatch = CountDownLatch(1)
        val finishedStatus = AtomicReference<String?>(null)
        app.onRoutineFinished = { routineId, _, status, _ ->
            if (routineId == routine.routineId) {
                finishedStatus.set(status)
                finishedLatch.countDown()
            }
        }

        RoutineRunnerService.executeRoutineOverride = { _, _, _ ->
            startedLatch.countDown()
            // Suspend until cancelled by ACTION_STOP_ROUTINE
            CompletableDeferred<RoutineExecOutput>().await()
        }

        val controller = Robolectric.buildService(RoutineRunnerService::class.java).create()
        val service = controller.get()
        try {
            val runIntent = Intent(app, RoutineRunnerService::class.java).apply {
                putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
                putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
            }
            service.onStartCommand(runIntent, 0, 1)
            assertTrue("Expected routine execution to start", startedLatch.await(5, TimeUnit.SECONDS))

            // Verify foreground notification has a routine-scoped Stop action targeting ACTION_STOP_ROUTINE.
            val fgNotif = shadowOf(service).lastForegroundNotification
            assertNotNull("Expected foreground notification", fgNotif)
            val stopAction = fgNotif.actions?.firstOrNull { it.title?.toString() == "Stop" }
            assertNotNull("Expected Stop action on foreground notification", stopAction)
            val stopSavedIntent = shadowOf(stopAction!!.actionIntent).savedIntent
            assertEquals(RoutineRunnerService.ACTION_STOP_ROUTINE, stopSavedIntent.action)
            assertEquals(routine.routineId, stopSavedIntent.getStringExtra(RoutineRunnerService.EXTRA_ROUTINE_ID))

            // Trigger stop action.
            val stopIntent = Intent(app, RoutineRunnerService::class.java).apply {
                action = RoutineRunnerService.ACTION_STOP_ROUTINE
                putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
            }
            service.onStartCommand(stopIntent, 0, 2)

            assertTrue("Expected onRoutineFinished callback", finishedLatch.await(5, TimeUnit.SECONDS))
            assertEquals("cancelled", finishedStatus.get())
            awaitServiceStopped(service)

            // Run history must record "cancelled", completedRuns must stay 0, and routine remains enabled.
            val updated = app.routineStore.getRoutine(routine.routineId)!!
            assertEquals("cancelled", updated.lastStatus)
            assertEquals(0, updated.completedRuns)
            assertTrue(updated.enabled)
            val runs = app.routineStore.listRoutineRuns(routine.routineId)
            assertEquals(1, runs.size)
            assertEquals("cancelled", runs.first().status)

            // No failure inbox item or failure notification posted.
            assertTrue("Expected no failure inbox item on cancel", app.routineStore.listInboxItems().isEmpty())
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertEquals(0, shadowOf(nm).allNotifications.size)

            // Future alarm remains armed.
            assertTrue(
                "Expected future alarm to remain armed after stop",
                shadowOf(am).scheduledAlarms.isNotEmpty(),
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun deleteRoutineCancelsActiveExecutionAndPendingAlarm() {
        val routine = RoutineRecord(
            routineId = "rt_del_active",
            title = "Delete Me",
            prompt = "Test",
            cronOrSchedule = "daily@09:00",
            enabled = true,
            createdAt = "2026-12-25T00:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)
        RoutineScheduler.scheduleRoutine(app, routine)
        val am = app.getSystemService(AlarmManager::class.java)
        assertTrue(shadowOf(am).scheduledAlarms.isNotEmpty())

        val stoppedIds = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coordinator = RoutineAndPushCoordinator(
                app = app,
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                routineStore = app.routineStore,
                preferences = app.preferences,
                sshKeyVault = app.sshKeyVault,
                ntfySubscriber = app.ntfyPushSubscriber,
                runtimeManager = app.runtimeManager,
                onNavigateToChatConversation = {},
                onStartNewChatWithPrompt = {},
                onRoutineStop = { stoppedIds.add(it) },
                emitNotice = { _, _, _ -> },
            )
            coordinator.deleteRoutine(routine.routineId)

            assertEquals(listOf(routine.routineId), stoppedIds)
            assertNull(app.routineStore.getRoutine(routine.routineId))
            assertTrue(
                "Expected pending alarm to be cancelled on delete",
                shadowOf(am).scheduledAlarms.isEmpty(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun oneShotAndRepeatLimitedRoutinesAutoDisableAndCancelAlarmsAfterCompletion() {
        // 1. One-shot routine auto-disables after successful execution.
        val futureIso = Instant.now().plusSeconds(3600).toString()
        val oneShot = RoutineRecord(
            routineId = "rt_once_auto",
            title = "One-shot Reminder",
            prompt = "Ping once",
            cronOrSchedule = "once:$futureIso",
            enabled = true,
            deliveryTarget = RoutineRecord.DELIVERY_HISTORY_ONLY,
            createdAt = "2026-12-25T00:00:00Z",
        )
        app.routineStore.upsertRoutine(oneShot)
        RoutineScheduler.scheduleRoutine(app, oneShot)

        // 2. Repeat-limited routine (maxRuns = 2) stays enabled after run 1, auto-disables after run 2.
        val limited = RoutineRecord(
            routineId = "rt_limit_2",
            title = "Twice Only",
            prompt = "Run twice",
            cronOrSchedule = "daily@09:00",
            maxRuns = 2,
            completedRuns = 0,
            enabled = true,
            deliveryTarget = RoutineRecord.DELIVERY_HISTORY_ONLY,
            createdAt = "2026-12-25T00:00:00Z",
        )
        app.routineStore.upsertRoutine(limited)
        RoutineScheduler.scheduleRoutine(app, limited)

        RoutineRunnerService.executeRoutineOverride = { _, _, _ ->
            RoutineExecOutput(
                exitCode = 0,
                stdout = """{"response":"Completed successfully."}""",
                stderr = "",
                timedOut = false,
                conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                workspacePath = "/root",
                agentId = null,
            )
        }

        fun runRoutineOnce(routineId: String, startId: Int) {
            val doneLatch = CountDownLatch(1)
            app.onRoutineFinished = { id, _, _, _ -> if (id == routineId) doneLatch.countDown() }
            val ctrl = Robolectric.buildService(RoutineRunnerService::class.java).create()
            try {
                ctrl.get().onStartCommand(
                    Intent(app, RoutineRunnerService::class.java).apply {
                        putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routineId)
                        putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
                    },
                    0,
                    startId,
                )
                assertTrue("Expected $routineId to finish", doneLatch.await(5, TimeUnit.SECONDS))
                awaitServiceStopped(ctrl.get())
            } finally {
                ctrl.destroy()
            }
        }

        runRoutineOnce(oneShot.routineId, 1)
        val oneShotAfter = app.routineStore.getRoutine(oneShot.routineId)!!
        assertEquals(1, oneShotAfter.completedRuns)
        assertFalse("One-shot routine should auto-disable after execution", oneShotAfter.enabled)

        // Run 1 of 2
        runRoutineOnce(limited.routineId, 2)
        val limitedAfter1 = app.routineStore.getRoutine(limited.routineId)!!
        assertEquals(1, limitedAfter1.completedRuns)
        assertTrue("Repeat-limited routine should stay enabled after 1 of 2 runs", limitedAfter1.enabled)

        // Run 2 of 2 -> auto-disables and cancels alarm
        runRoutineOnce(limited.routineId, 3)
        val limitedAfter2 = app.routineStore.getRoutine(limited.routineId)!!
        assertEquals(2, limitedAfter2.completedRuns)
        assertFalse("Repeat-limited routine should auto-disable when completedRuns == maxRuns", limitedAfter2.enabled)

        val am = app.getSystemService(AlarmManager::class.java)
        val remainingActions = shadowOf(am).scheduledAlarms.mapNotNull { alarm ->
            @Suppress("DEPRECATION")
            alarm.operation?.let { shadowOf(it).savedIntent?.getStringExtra(RoutineReceiver.EXTRA_ROUTINE_ID) }
        }
        assertFalse("Expected one-shot alarm cancelled", remainingActions.contains(oneShot.routineId))
        assertFalse("Expected exhausted routine alarm cancelled", remainingActions.contains(limited.routineId))
    }

    @Test
    fun deliveryTargetsRouteOutputsToExactExpectedDestinations() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Pre-create a target conversation for DELIVERY_CONVERSATION
        val targetConvId = "conv_append_target"
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = targetConvId,
                title = "Ops Log",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root",
                createdAt = "2026-12-25T00:00:00Z",
                updatedAt = "2026-12-25T00:00:00Z",
            ),
        )

        RoutineRunnerService.executeRoutineOverride = { _, routine, _ ->
            RoutineExecOutput(
                exitCode = 0,
                stdout = """{"response":"Output for ${routine.routineId}"}""",
                stderr = "",
                timedOut = false,
                conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                workspacePath = "/root",
                agentId = null,
            )
        }

        fun runDeliveryCase(routine: RoutineRecord, startId: Int) {
            app.routineStore.upsertRoutine(routine)
            val doneLatch = CountDownLatch(1)
            app.onRoutineFinished = { id, _, _, _ -> if (id == routine.routineId) doneLatch.countDown() }
            val ctrl = Robolectric.buildService(RoutineRunnerService::class.java).create()
            try {
                ctrl.get().onStartCommand(
                    Intent(app, RoutineRunnerService::class.java).apply {
                        putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
                        putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
                    },
                    0,
                    startId,
                )
                assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
                awaitServiceStopped(ctrl.get())
            } finally {
                ctrl.destroy()
            }
        }

        // 1. DELIVERY_INBOX_NOTIFY -> new conversation + inbox item + Android notification
        runDeliveryCase(
            RoutineRecord(
                routineId = "rt_deliv_notify",
                title = "Notify Routine",
                prompt = "p1",
                cronOrSchedule = "daily@09:00",
                deliveryTarget = RoutineRecord.DELIVERY_INBOX_NOTIFY,
                createdAt = "2026-12-25T00:00:00Z",
            ),
            1,
        )
        assertEquals(1, app.routineStore.listInboxItems().count { it.title == "Notify Routine" })
        assertTrue(shadowOf(nm).allNotifications.isNotEmpty())
        assertNotNull(app.routineStore.getRoutine("rt_deliv_notify")!!.lastConversationId)
        nm.cancelAll()

        // 2. DELIVERY_INBOX_SILENT -> new conversation + inbox item, NO Android notification
        runDeliveryCase(
            RoutineRecord(
                routineId = "rt_deliv_silent",
                title = "Silent Inbox Routine",
                prompt = "p2",
                cronOrSchedule = "daily@09:00",
                deliveryTarget = RoutineRecord.DELIVERY_INBOX_SILENT,
                createdAt = "2026-12-25T00:00:00Z",
            ),
            2,
        )
        assertEquals(1, app.routineStore.listInboxItems().count { it.title == "Silent Inbox Routine" })
        assertEquals(0, shadowOf(nm).allNotifications.size)
        assertNotNull(app.routineStore.getRoutine("rt_deliv_silent")!!.lastConversationId)

        // 3. DELIVERY_CONVERSATION -> appends assistant message to targetConvId, NO inbox item, NO notification
        val convCountBefore = app.conversationStore.listConversations().size
        runDeliveryCase(
            RoutineRecord(
                routineId = "rt_deliv_chat",
                title = "Append Chat Routine",
                prompt = "p3",
                cronOrSchedule = "daily@09:00",
                deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
                deliveryConversationId = targetConvId,
                createdAt = "2026-12-25T00:00:00Z",
            ),
            3,
        )
        assertEquals(convCountBefore, app.conversationStore.listConversations().size)
        assertEquals(0, app.routineStore.listInboxItems().count { it.title == "Append Chat Routine" })
        assertEquals(0, shadowOf(nm).allNotifications.size)
        assertEquals(targetConvId, app.routineStore.getRoutine("rt_deliv_chat")!!.lastConversationId)
        val appendedMessages = app.conversationStore.loadMessages(targetConvId)
        assertEquals(1, appendedMessages.size)
        val assistantMsg = appendedMessages.first() as TimelineItem.AssistantMessage
        assertEquals("Output for rt_deliv_chat", assistantMsg.text)

        // 4. DELIVERY_HISTORY_ONLY -> run history only, NO new conversation, NO inbox item, NO notification
        val convCountBeforeHist = app.conversationStore.listConversations().size
        runDeliveryCase(
            RoutineRecord(
                routineId = "rt_deliv_hist",
                title = "History Only Routine",
                prompt = "p4",
                cronOrSchedule = "daily@09:00",
                deliveryTarget = RoutineRecord.DELIVERY_HISTORY_ONLY,
                createdAt = "2026-12-25T00:00:00Z",
            ),
            4,
        )
        assertEquals(convCountBeforeHist, app.conversationStore.listConversations().size)
        assertEquals(0, app.routineStore.listInboxItems().count { it.title == "History Only Routine" })
        assertEquals(0, shadowOf(nm).allNotifications.size)
        val histRoutine = app.routineStore.getRoutine("rt_deliv_hist")!!
        assertNull(histRoutine.lastConversationId)
        assertEquals("ok", histRoutine.lastStatus)
        assertEquals(1, app.routineStore.listRoutineRuns("rt_deliv_hist").size)
    }

    @Test
    fun draftValidationAndNextRunPreviewHandleCronOneShotTimezoneLimitAndDelivery() {
        val nowMs = ZonedDateTime.of(2026, 12, 25, 10, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()

        // Invalid cron
        val badCron = validateRoutineDraft(
            title = "Standup",
            prompt = "Check PRs",
            builtSchedule = "cron:99 9 * * *",
            targetProjectMissing = false,
            nowMs = nowMs,
        )
        assertFalse(badCron.isValid)
        assertNotNull(badCron.scheduleError)

        // Past one-shot
        val pastOneShot = validateRoutineDraft(
            title = "One-shot",
            prompt = "Remind",
            builtSchedule = "once:2026-12-25T09:00:00Z",
            targetProjectMissing = false,
            nowMs = nowMs,
        )
        assertFalse(pastOneShot.isValid)
        assertNotNull(pastOneShot.scheduleError)

        // Missing target conversation for Append to chat
        val missingChat = validateRoutineDraft(
            title = "Append",
            prompt = "Log status",
            builtSchedule = "cron:0 9 * * 1-5",
            targetProjectMissing = false,
            deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
            deliveryConversationId = null,
            nowMs = nowMs,
        )
        assertFalse(missingChat.isValid)
        assertNotNull(missingChat.deliveryError)

        // Invalid timezone & invalid repeat limit
        val badTzAndLimit = validateRoutineDraft(
            title = "Bad",
            prompt = "Test",
            builtSchedule = "daily@09:00",
            targetProjectMissing = false,
            timezoneId = "Mars/Olympus",
            maxRuns = 0,
            nowMs = nowMs,
        )
        assertFalse(badTzAndLimit.isValid)
        assertNotNull(badTzAndLimit.timezoneError)
        assertNotNull(badTzAndLimit.maxRunsError)

        // Next-run preview includes timezone abbreviation when requested
        val ny = ZoneId.of("America/New_York")
        val preview = formatRoutineNextRunPreview(
            schedule = "cron:0 9 * * 1-5",
            nowMs = nowMs,
            zoneId = ny,
            includeZoneAbbrev = true,
        )
        assertNotNull(preview)
        assertTrue("Expected preview to contain 09:00 and EST, saw: $preview", preview!!.contains("09:00") && preview.contains("EST"))
    }

    @Test
    fun routineEditorSheetAndMindScreenComposeInObsidianAndWarmDaylightThemes() {
        val sampleConversations = listOf(
            ConversationRecord(
                conversationId = "conv_1",
                title = "Engineering Ops",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root",
                createdAt = "2026-12-25T00:00:00Z",
                updatedAt = "2026-12-25T00:00:00Z",
            ),
        )
        val cronRoutine = RoutineRecord(
            routineId = "rt_ui_cron",
            title = "Weekday PR Triage",
            prompt = "Summarize open PRs",
            cronOrSchedule = "cron:0 9 * * 1-5",
            timezoneId = "America/New_York",
            maxRuns = 5,
            completedRuns = 2,
            deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
            deliveryConversationId = "conv_1",
            enabled = true,
            createdAt = "2026-12-25T00:00:00Z",
        )
        val readyState = BootstrapState.Ready(
            agyVersion = "0.1.0-test",
            storage = StorageMetrics(1024L, 1024L, 1024L, 1024L, 1024L),
            bootstrapElapsedMs = 10L,
        )

        for (preset in listOf(AgyntThemePreset.OBSIDIAN, AgyntThemePreset.WARM_DAYLIGHT)) {
            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                activityController.get().setContent {
                    AgyntTheme(preset = preset) {
                        MindScreen(
                            selectedSection = MindSection.INBOX,
                            inboxState = MindInboxUiState(
                                routines = listOf(cronRoutine),
                                routineRunCounts = mapOf(cronRoutine.routineId to 2),
                                runningRoutineIds = setOf(cronRoutine.routineId),
                                conversations = sampleConversations,
                            ),
                            toolsState = MindToolsUiState(
                                runtimeAwake = true,
                                mcpPort = 18791,
                            ),
                            settingsState = MindSettingsUiState(
                                bootstrapState = readyState,
                                runtimeAwake = true,
                                themePreset = preset,
                                keepaliveEnabled = false,
                                idleTimeoutMinutes = 10,
                                backupUiState = BackupUiState(),
                            ),
                        )
                        RoutineEditorSheet(
                            editingRoutine = cronRoutine,
                            runCount = 2,
                            pinnedProjects = emptyList(),
                            conversations = sampleConversations,
                            onDismiss = {},
                            onOpenHistory = {},
                            onSave = {},
                        )
                    }
                }
                ShadowLooper.idleMainLooper()
            } finally {
                activityController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun deliveryValidationAppliesAcrossAllNonScheduleTriggerKinds() {
        val nonScheduleKinds = listOf(
            RoutineRecord.TRIGGER_KIND_PUSH_ALERT,
            RoutineRecord.TRIGGER_KIND_REMINDER_DUE,
            RoutineRecord.TRIGGER_KIND_DEVICE_STATE,
        )
        for (kind in nonScheduleKinds) {
            val unselected = validateRoutineDraft(
                title = "Event Routine",
                prompt = "Handle event",
                builtSchedule = null,
                targetProjectMissing = false,
                triggerKind = kind,
                deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
                deliveryConversationId = null,
            )
            assertFalse("Expected invalid draft for $kind without target chat", unselected.isValid)
            assertNull("Expected no schedule error for non-schedule trigger $kind", unselected.scheduleError)
            assertEquals("Select a target chat for Append to chat delivery.", unselected.deliveryError)

            val missing = validateRoutineDraft(
                title = "Event Routine",
                prompt = "Handle event",
                builtSchedule = null,
                targetProjectMissing = false,
                triggerKind = kind,
                deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
                deliveryConversationId = "conv_deleted",
                deliveryConversationMissing = true,
            )
            assertFalse("Expected invalid draft for $kind with missing chat", missing.isValid)
            assertEquals(
                "Selected target conversation no longer exists. Pick another chat.",
                missing.deliveryError,
            )

            val validChat = validateRoutineDraft(
                title = "Event Routine",
                prompt = "Handle event",
                builtSchedule = null,
                targetProjectMissing = false,
                triggerKind = kind,
                deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
                deliveryConversationId = "conv_ops",
                deliveryConversationMissing = false,
            )
            assertTrue("Expected valid draft for $kind with target chat", validChat.isValid)
            assertNull(validChat.deliveryError)

            for (otherDelivery in listOf(
                RoutineRecord.DELIVERY_INBOX_NOTIFY,
                RoutineRecord.DELIVERY_INBOX_SILENT,
                RoutineRecord.DELIVERY_HISTORY_ONLY,
            )) {
                val validOther = validateRoutineDraft(
                    title = "Event Routine",
                    prompt = "Handle event",
                    builtSchedule = null,
                    targetProjectMissing = false,
                    triggerKind = kind,
                    deliveryTarget = otherDelivery,
                    deliveryConversationId = null,
                )
                assertTrue("Expected valid draft for $kind with $otherDelivery", validOther.isValid)
                assertNull(validOther.deliveryError)
            }
        }
    }

    @Test
    fun routineEditorSheetRendersDeliveryTargetForAllNonScheduleTriggerKinds() {
        val nonScheduleKinds = listOf(
            RoutineRecord.TRIGGER_KIND_PUSH_ALERT,
            RoutineRecord.TRIGGER_KIND_REMINDER_DUE,
            RoutineRecord.TRIGGER_KIND_DEVICE_STATE,
        )

        for (kind in nonScheduleKinds) {
            val routine = RoutineRecord(
                routineId = "rt_delivery_$kind",
                title = "Event Routine",
                prompt = "Summarize event",
                cronOrSchedule = "daily@09:00",
                triggerKind = kind,
                deliveryTarget = RoutineRecord.DELIVERY_INBOX_NOTIFY,
                enabled = true,
                createdAt = "2026-12-25T00:00:00Z",
            )
            val controller = Robolectric.buildActivity(ComponentActivity::class.java)
                .create().start().resume().visible()
            try {
                val activity = controller.get()
                activity.setContent {
                    AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                        RoutineEditorSheet(
                            editingRoutine = routine,
                            runCount = 0,
                            pinnedProjects = emptyList(),
                            conversations = emptyList(),
                            onDismiss = {},
                            onOpenHistory = {},
                            onSave = {},
                        )
                    }
                }
                pumpFrames()

                val labels = collectNodes(activity, includeDialogs = true, mergingEnabled = false)
                    .flatMap { it.allLabels() }
                assertTrue("Expected Delivery target heading for $kind", "Delivery target" in labels)
                assertTrue("Expected Inbox & alert option for $kind", "Inbox & alert" in labels)
                assertTrue("Expected Inbox only option for $kind", "Inbox only" in labels)
                assertTrue("Expected Append to chat option for $kind", "Append to chat" in labels)
                assertTrue("Expected History only option for $kind", "History only" in labels)
                assertFalse("Expected Schedule timezone card hidden for $kind", "Timezone" in labels)
                assertFalse("Expected Schedule repeat limit card hidden for $kind", "Repeat limit" in labels)
            } finally {
                ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
                controller.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun routineEditorSheetAllowsRecoveringFromIncompleteAppendToChatAfterSwitchingTrigger() {
        val saveLabel = app.getString(R.string.routine_save_action)
        val sampleConversations = listOf(
            ConversationRecord(
                conversationId = "conv_ops",
                title = "Ops Log",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root",
                createdAt = "2026-12-25T00:00:00Z",
                updatedAt = "2026-12-25T00:00:00Z",
            ),
        )
        val routine = RoutineRecord(
            routineId = "rt_recover_append",
            title = "Alert Watcher",
            prompt = "Check incoming alerts",
            cronOrSchedule = "daily@09:00",
            triggerKind = RoutineRecord.TRIGGER_KIND_SCHEDULE,
            deliveryTarget = RoutineRecord.DELIVERY_INBOX_NOTIFY,
            enabled = true,
            createdAt = "2026-12-25T00:00:00Z",
        )
        val savedDraft = AtomicReference<RoutineDraft?>(null)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
            .create().start().resume().visible()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    RoutineEditorSheet(
                        editingRoutine = routine,
                        runCount = 0,
                        pinnedProjects = emptyList(),
                        conversations = sampleConversations,
                        onDismiss = {},
                        onOpenHistory = {},
                        onSave = { savedDraft.set(it) },
                    )
                }
            }
            pumpFrames()

            // Select Append to chat while on Schedule without picking a conversation, then switch to Push alert.
            clickNode(activity, "Append to chat")
            clickNode(activity, "Push alert")

            val labelsAfterSwitch = collectNodes(activity, includeDialogs = true, mergingEnabled = false)
                .flatMap { it.allLabels() }
            assertFalse("Expected Schedule timezone card hidden after switching to Push alert", "Timezone" in labelsAfterSwitch)
            assertFalse("Expected Schedule repeat limit card hidden after switching to Push alert", "Repeat limit" in labelsAfterSwitch)
            assertTrue("Expected Delivery target heading visible", "Delivery target" in labelsAfterSwitch)
            assertTrue("Expected Target chat row visible", "Target chat: Select a conversation" in labelsAfterSwitch)

            // Attempting to save without a target chat should block save and show the inline delivery error.
            clickNode(activity, saveLabel)
            assertNull("Expected save to be blocked until target chat is selected", savedDraft.get())
            val labelsAfterFailedSave = collectNodes(activity, includeDialogs = true, mergingEnabled = false)
                .flatMap { it.allLabels() }
            val errorOccurrences = labelsAfterFailedSave.count {
                it == "Select a target chat for Append to chat delivery."
            }
            assertTrue(
                "Expected inline and footer delivery error messages (found $errorOccurrences)",
                errorOccurrences >= 2,
            )

            // Recover by picking the conversation via the visible Target chat row and saving again.
            clickNode(activity, "Target chat: Select a conversation")
            clickNode(activity, "Ops Log")
            clickNode(activity, saveLabel)

            val saved = savedDraft.get()
            assertNotNull("Expected save to succeed after selecting target chat", saved)
            assertEquals(RoutineRecord.TRIGGER_KIND_PUSH_ALERT, saved!!.triggerKind)
            assertEquals(RoutineRecord.DELIVERY_CONVERSATION, saved.deliveryTarget)
            assertEquals("conv_ops", saved.deliveryConversationId)
        } finally {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun routineEditorSheetEmptyConversationsKeepsHintAndAllowsSwitchingDeliveryTargetToSave() {
        val saveLabel = app.getString(R.string.routine_save_action)
        val routine = RoutineRecord(
            routineId = "rt_empty_convs",
            title = "Reminder Handler",
            prompt = "Log reminder",
            cronOrSchedule = "daily@09:00",
            triggerKind = RoutineRecord.TRIGGER_KIND_REMINDER_DUE,
            deliveryTarget = RoutineRecord.DELIVERY_CONVERSATION,
            deliveryConversationId = null,
            enabled = true,
            createdAt = "2026-12-25T00:00:00Z",
        )
        val savedDraft = AtomicReference<RoutineDraft?>(null)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
            .create().start().resume().visible()
        try {
            val activity = controller.get()
            activity.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    RoutineEditorSheet(
                        editingRoutine = routine,
                        runCount = 0,
                        pinnedProjects = emptyList(),
                        conversations = emptyList(),
                        onDismiss = {},
                        onOpenHistory = {},
                        onSave = { savedDraft.set(it) },
                    )
                }
            }
            pumpFrames()

            clickNode(activity, saveLabel)
            assertNull("Expected save to be blocked when no conversations exist for Append to chat", savedDraft.get())

            val labelsAfterSave = collectNodes(activity, includeDialogs = true, mergingEnabled = false)
                .flatMap { it.allLabels() }
            assertTrue(
                "Expected empty-conversations hint text to remain visible",
                "Start a conversation in the Chat tab first to append routine output to it." in labelsAfterSave,
            )
            assertTrue(
                "Expected delivery validation error to be displayed",
                "Select a target chat for Append to chat delivery." in labelsAfterSave,
            )

            // Switch to History only and save.
            clickNode(activity, "History only")
            clickNode(activity, saveLabel)

            val saved = savedDraft.get()
            assertNotNull("Expected save to succeed after switching to History only", saved)
            assertEquals(RoutineRecord.TRIGGER_KIND_REMINDER_DUE, saved!!.triggerKind)
            assertEquals(RoutineRecord.DELIVERY_HISTORY_ONLY, saved.deliveryTarget)
            assertNull(saved.deliveryConversationId)
        } finally {
            ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
