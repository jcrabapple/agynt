package us.snakepit.agynt

import android.Manifest
import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowBroadcastPendingResult
import us.snakepit.agynt.backup.BackupSyncReceiver
import us.snakepit.agynt.backup.BackupSyncScheduler
import us.snakepit.agynt.backup.BackupSyncService
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.ReminderBootReceiver
import us.snakepit.agynt.service.ReminderReceiver
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.service.RoutineExecOutput
import us.snakepit.agynt.service.RoutineReceiver
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineScheduler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class Wave1AlarmsAndServicesTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        BackupSyncService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.executeRoutineOverride = null
        AgyntSessionService.isRunning = false
    }

    @After
    fun tearDown() {
        BackupSyncService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.serviceStarter = { ctx, intent -> ContextCompat.startForegroundService(ctx, intent) }
        RoutineRunnerService.executeRoutineOverride = null
        AgyntSessionService.isRunning = false
        app.onInboxChanged = null
        app.onRoutineFinished = null
        app.onStopActiveSession = null
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    private fun attachPendingResult(receiver: BroadcastReceiver): BroadcastReceiver.PendingResult {
        val create = ShadowBroadcastPendingResult::class.java.getDeclaredMethod(
            "create",
            Int::class.javaPrimitiveType,
            String::class.java,
            android.os.Bundle::class.java,
            Boolean::class.javaPrimitiveType,
        )
        create.isAccessible = true
        val pending = create.invoke(null, 0, null, null, false) as BroadcastReceiver.PendingResult
        val setPending = BroadcastReceiver::class.java.getMethod(
            "setPendingResult",
            BroadcastReceiver.PendingResult::class.java,
        )
        setPending.invoke(receiver, pending)
        return pending
    }

    private fun awaitPendingResultFinished(receiver: BroadcastReceiver, timeoutMs: Long = 5_000L) {
        val shadow = shadowOf(receiver)
        assertTrue("Expected receiver to call goAsync()", shadow.wentAsync())
        val pending = shadow.originalPendingResult
        assertNotNull("Expected non-null PendingResult from goAsync()", pending)
        val future = shadowOf(pending).future
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
        assertTrue("Expected PendingResult.finish() to be called", future.isDone)
    }

    private fun scheduledAlarmActions(): List<String?> {
        val am = app.getSystemService(AlarmManager::class.java)
        return shadowOf(am).scheduledAlarms.map { alarm ->
            @Suppress("DEPRECATION")
            val pi = alarm.operation
            pi?.let { shadowOf(it).savedIntent?.action }
        }
    }

    @Test
    fun backupSyncReceiverReschedulesNextAlarmBeforeBlockedFgsStartAndSurfacesAlert() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.preferences.setWebDavConfig(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 12,
        )
        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()

        BackupSyncService.serviceStarter = { _, _ ->
            throw ForegroundServiceStartNotAllowedException("startForegroundService not allowed from background")
        }

        val inboxLatch = CountDownLatch(1)
        app.onInboxChanged = { inboxLatch.countDown() }

        val receiver = BackupSyncReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(app, Intent(BackupSyncReceiver.ACTION_SCHEDULED_BACKUP))

        awaitPendingResultFinished(receiver)
        assertTrue("Expected inbox alert callback", inboxLatch.await(5, TimeUnit.SECONDS))

        // 1. Next backup alarm MUST still be armed even though FGS start failed.
        assertTrue(
            "Expected next scheduled backup alarm to be armed, saw: ${scheduledAlarmActions()}",
            scheduledAlarmActions().contains(BackupSyncReceiver.ACTION_SCHEDULED_BACKUP),
        )

        // 2. Visible inbox alert recorded.
        val items = app.routineStore.listInboxItems()
        assertTrue(
            "Expected backup FGS blocked inbox alert, saw: $items",
            items.any { it.source == BackupSyncReceiver.SOURCE_BACKUP_SYNC && it.title.contains("blocked", ignoreCase = true) },
        )

        // 3. Status notification posted.
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(
            "Expected backup status notification to be posted",
            shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_BACKUP_STATUS),
        )
    }

    @Test
    fun backupSyncSchedulerArmsExactWhenPermittedAndFallsBackToInexactWhenDenied() {
        app.preferences.setWebDavConfig(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 6,
        )
        val am = app.getSystemService(AlarmManager::class.java)

        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(am).scheduledAlarms.clear()
        assertTrue(BackupSyncScheduler.syncSchedule(app, app.preferences, nowMs = 1_000_000L))
        assertEquals(1, shadowOf(am).scheduledAlarms.size)
        assertTrue(shadowOf(am).scheduledAlarms.first().isAllowWhileIdle)

        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        shadowOf(am).scheduledAlarms.clear()
        assertTrue(BackupSyncScheduler.syncSchedule(app, app.preferences, nowMs = 1_000_000L))
        assertEquals(1, shadowOf(am).scheduledAlarms.size)
        assertTrue(shadowOf(am).scheduledAlarms.first().isAllowWhileIdle)
    }

    @Test
    fun routineReceiverReschedulesNextOccurrenceBeforeBlockedFgsStartAndSurfacesAlert() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val routine = RoutineRecord(
            routineId = "r_crit02_1",
            title = "Morning Check",
            prompt = "Summarize inbox",
            cronOrSchedule = "daily@08:00",
            enabled = true,
            createdAt = "2026-12-29T07:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)

        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()

        RoutineRunnerService.serviceStarter = { _, _ ->
            throw ForegroundServiceStartNotAllowedException("blocked")
        }

        val finishedLatch = CountDownLatch(1)
        app.onRoutineFinished = { id, _, status, _ ->
            if (id == routine.routineId && status == "error") finishedLatch.countDown()
        }

        val receiver = RoutineReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(
            app,
            Intent(RoutineReceiver.ACTION_FIRE_ROUTINE)
                .putExtra(RoutineReceiver.EXTRA_ROUTINE_ID, routine.routineId),
        )

        awaitPendingResultFinished(receiver)
        assertTrue("Expected onRoutineFinished callback", finishedLatch.await(5, TimeUnit.SECONDS))

        // Next routine alarm must be armed despite blocked FGS launch.
        assertTrue(
            "Expected next routine alarm to be armed, saw: ${scheduledAlarmActions()}",
            scheduledAlarmActions().contains(RoutineReceiver.ACTION_FIRE_ROUTINE),
        )

        val updated = app.routineStore.getRoutine(routine.routineId)
        assertEquals("fgs_blocked", updated?.lastStatus)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.routineFailureNotificationId(routine.routineId)))
    }

    @Test
    fun manifestDeclaresAllRescheduleBroadcastActionsOnReminderBootReceiver() {
        val actions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
        for (action in actions) {
            val resolved = app.packageManager.queryBroadcastReceivers(Intent(action), 0)
            assertTrue(
                "Expected ReminderBootReceiver to handle $action, resolved=${resolved.map { it.activityInfo?.name }}",
                resolved.any { it.activityInfo?.name == ReminderBootReceiver::class.java.name },
            )
        }
    }

    @Test
    fun reminderBootReceiverReschedulesAllAcrossUpdateTimezoneTimeSetAndExactAlarmActions() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val futureTrigger = System.currentTimeMillis() + 3_600_000L
        app.reminderStore.createReminder(
            title = "Future Reminder",
            notes = "Check tests",
            triggerAtMs = futureTrigger,
        )
        app.routineStore.upsertRoutine(
            RoutineRecord(
                routineId = "r_boot_1",
                title = "Daily Digest",
                prompt = "Summarize",
                cronOrSchedule = "daily@09:00",
                enabled = true,
                createdAt = "2026-12-29T08:00:00Z",
            ),
        )
        app.preferences.setWebDavConfig(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 24,
        )

        val am = app.getSystemService(AlarmManager::class.java)
        val actions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )

        for (action in actions) {
            shadowOf(am).scheduledAlarms.clear()
            val receiver = ReminderBootReceiver()
            attachPendingResult(receiver)
            receiver.onReceive(app, Intent(action))
            awaitPendingResultFinished(receiver)

            val scheduled = scheduledAlarmActions()
            assertTrue("Missing reminder alarm for $action: $scheduled", scheduled.contains(ReminderReceiver.ACTION_FIRE))
            assertTrue("Missing routine alarm for $action: $scheduled", scheduled.contains(RoutineReceiver.ACTION_FIRE_ROUTINE))
            assertTrue("Missing backup alarm for $action: $scheduled", scheduled.contains(BackupSyncReceiver.ACTION_SCHEDULED_BACKUP))
        }

        // Calling startup helper multiple times is idempotent and handles overdue reminders cleanly.
        val overdue = app.reminderStore.createReminder(
            title = "Overdue",
            notes = "Fire once",
            triggerAtMs = System.currentTimeMillis() - 60_000L,
        )
        val first = ReminderBootReceiver.rescheduleAll(app)
        assertTrue(app.reminderStore.getReminder(overdue.reminderId)?.fired == true)
        assertEquals(1, first.remindersScheduled)
        assertEquals(1, first.routinesScheduled)
        assertTrue(first.backupScheduled)

        val second = ReminderBootReceiver.rescheduleAll(app)
        assertEquals(1, second.remindersScheduled)
        assertEquals(1, second.routinesScheduled)
        assertTrue(second.backupScheduled)
    }

    @Test
    fun agyntSessionServiceOnTimeoutStopsGracefullyAndPostsStatusNotification() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val stopCalled = AtomicBoolean(false)
        app.isSessionActive = true
        app.onStopActiveSession = { stopCalled.set(true) }

        val controller = Robolectric.buildService(AgyntSessionService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, AgyntSessionService::class.java).apply {
                action = AgyntSessionService.ACTION_START_OR_UPDATE
            },
            0,
            1,
        )
        assertTrue(AgyntSessionService.isRunning)

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertFalse(AgyntSessionService.isRunning)
        assertFalse(app.isSessionActive)
        assertTrue(stopCalled.get())
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_SESSION_STATUS))
    }

    @Test
    fun routineRunnerServiceOnTimeoutCancelsWorkPreservesScheduleAndStopsSelf() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val routine = RoutineRecord(
            routineId = "r_timeout_1",
            title = "Long Routine",
            prompt = "Check logs",
            cronOrSchedule = "daily@10:00",
            enabled = true,
            createdAt = "2026-12-29T08:00:00Z",
        )
        app.routineStore.upsertRoutine(routine)

        val startedLatch = CountDownLatch(1)
        val cancelledLatch = CountDownLatch(1)
        val hangGate = CompletableDeferred<Unit>()
        RoutineRunnerService.executeRoutineOverride = { _, _, _ ->
            startedLatch.countDown()
            try {
                hangGate.await()
            } finally {
                cancelledLatch.countDown()
            }
            RoutineExecOutput(
                exitCode = 0,
                stdout = "{}",
                stderr = "",
                timedOut = false,
                conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                agentId = AgyCliContract.GUEST_AGENT_NAME,
            )
        }

        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()

        val controller = Robolectric.buildService(RoutineRunnerService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, RoutineRunnerService::class.java)
                .putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
                .putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, false),
            0,
            1,
        )
        assertTrue("Expected routine execution to start", startedLatch.await(5, TimeUnit.SECONDS))

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertTrue("Expected running routine coroutine to be cancelled on timeout", cancelledLatch.await(5, TimeUnit.SECONDS))
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(
            "Expected next routine alarm to remain armed after timeout",
            scheduledAlarmActions().contains(RoutineReceiver.ACTION_FIRE_ROUTINE),
        )
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_ROUTINE_STATUS))
    }

    @Test
    fun backupSyncServiceOnTimeoutStopsSelfPreservesScheduleAndPostsStatus() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.preferences.setWebDavConfig(
            serverUrl = "https://dav.example.com",
            remotePath = "agynt-backups",
            autoSyncEnabled = true,
            syncIntervalHours = 8,
        )
        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()

        val controller = Robolectric.buildService(BackupSyncService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(app, BackupSyncService::class.java), 0, 1)
        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(
            "Expected next backup alarm to remain armed after timeout",
            scheduledAlarmActions().contains(BackupSyncReceiver.ACTION_SCHEDULED_BACKUP),
        )
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_BACKUP_STATUS))
    }

    @Test
    fun concurrentRoutineRunsDoNotDemoteForegroundUntilLastCompletes() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val rA = RoutineRecord(
            routineId = "r_conc_a",
            title = "Routine Alpha",
            prompt = "Alpha",
            cronOrSchedule = "daily@08:00",
            enabled = true,
            createdAt = "2026-12-29T08:00:00Z",
        )
        val rB = RoutineRecord(
            routineId = "r_conc_b",
            title = "Routine Beta",
            prompt = "Beta",
            cronOrSchedule = "daily@08:00",
            enabled = true,
            createdAt = "2026-12-29T08:00:00Z",
        )
        app.routineStore.upsertRoutine(rA)
        app.routineStore.upsertRoutine(rB)

        val startedA = CountDownLatch(1)
        val startedB = CountDownLatch(1)
        val releaseA = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        val finishedA = CountDownLatch(1)
        val finishedB = CountDownLatch(1)

        app.onRoutineFinished = { id, _, _, _ ->
            if (id == rA.routineId) finishedA.countDown()
            if (id == rB.routineId) finishedB.countDown()
        }

        RoutineRunnerService.executeRoutineOverride = { _, routine, _ ->
            if (routine.routineId == rA.routineId) {
                startedA.countDown()
                releaseA.await()
            } else {
                startedB.countDown()
                releaseB.await()
            }
            RoutineExecOutput(
                exitCode = 0,
                stdout = """{"response":"[SILENT]"}""",
                stderr = "",
                timedOut = false,
                conversationMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                agentId = AgyCliContract.GUEST_AGENT_NAME,
            )
        }

        val controller = Robolectric.buildService(RoutineRunnerService::class.java).create()
        val service = controller.get()

        service.onStartCommand(
            Intent(app, RoutineRunnerService::class.java).putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, rA.routineId),
            0,
            1,
        )
        service.onStartCommand(
            Intent(app, RoutineRunnerService::class.java).putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, rB.routineId),
            0,
            2,
        )
        assertTrue(startedA.await(5, TimeUnit.SECONDS))
        assertTrue(startedB.await(5, TimeUnit.SECONDS))
        assertEquals(2, service.activeRunCountForTesting())

        // Complete Routine B (startId=2, the latest startId!) FIRST while Routine A is still active.
        releaseB.complete(Unit)
        assertTrue(finishedB.await(5, TimeUnit.SECONDS))

        // Give finishRun a brief moment to execute after onRoutineFinished callback.
        val deadline = System.currentTimeMillis() + 2_000L
        while (service.activeRunCountForTesting() > 1 && System.currentTimeMillis() < deadline) {
            LockSupport.parkNanos(2_000_000L)
        }
        assertEquals(1, service.activeRunCountForTesting())
        assertFalse(
            "Foreground must NOT be dropped while Routine A is still executing",
            shadowOf(service).isForegroundStopped,
        )
        assertFalse(
            "Service must NOT call stopSelf while Routine A is still executing",
            shadowOf(service).isStoppedBySelf,
        )

        // Now complete Routine A -> active set empties -> foreground dropped & stopSelf called.
        releaseA.complete(Unit)
        assertTrue(finishedA.await(5, TimeUnit.SECONDS))
        val stopDeadline = System.currentTimeMillis() + 2_000L
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < stopDeadline) {
            LockSupport.parkNanos(2_000_000L)
        }
        assertEquals(0, service.activeRunCountForTesting())
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun notificationIdRangesAreStrictlyDisjointAcrossAllCategories() {
        val fixedIds = setOf(
            AgyntNotifications.NOTIF_ID_ONGOING,
            AgyntNotifications.NOTIF_ID_ROUTINE,
            AgyntNotifications.NOTIF_ID_BACKUP,
            AgyntNotifications.NOTIF_ID_BACKUP_STATUS,
            AgyntNotifications.NOTIF_ID_SESSION_STATUS,
            AgyntNotifications.NOTIF_ID_ROUTINE_STATUS,
        )
        val guardIds = (0 until 200).map { AgyntNotifications.actionGuardNotificationId("req_$it") }.toSet()
        val routineOkIds = (0 until 200).map { AgyntNotifications.routineResultNotificationId("inbox_$it") }.toSet()
        val routineErrIds = (0 until 200).map { AgyntNotifications.routineFailureNotificationId("routine_$it") }.toSet()
        val ntfyReservedRange = 40_000..79_999
        val upIds = (0 until 200).map { AgyntNotifications.unifiedPushNotificationId("msg_$it") }.toSet()
        val reminderIds = (0 until 200).map { AgyntNotifications.reminderNotificationId("rem_$it") }.toSet()

        assertTrue(fixedIds.all { it in 1_000..1_099 })
        assertTrue(guardIds.all { it in 1_100..1_999 })
        assertTrue(routineOkIds.all { it in 10_000..24_999 })
        assertTrue(routineErrIds.all { it in 25_000..39_999 })
        assertTrue(upIds.all { it in 80_000..99_999 })
        assertTrue(reminderIds.all { it in 100_000..1_099_999 })

        val buckets = listOf(fixedIds, guardIds, routineOkIds, routineErrIds, upIds, reminderIds)
        for (i in buckets.indices) {
            assertTrue(buckets[i].none { it in ntfyReservedRange })
            for (j in i + 1 until buckets.size) {
                assertTrue(
                    "Notification ID collision between bucket $i and $j",
                    buckets[i].intersect(buckets[j]).isEmpty(),
                )
            }
        }
    }

    @Test
    fun reminderReceiverAndBootCatchUpKeepReminderPendingWhenNotificationPermissionDenied() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val future = app.reminderStore.createReminder(
            title = "Pay rent",
            notes = "Due today",
            triggerAtMs = System.currentTimeMillis() + 60_000L,
        )
        val overdue = app.reminderStore.createReminder(
            title = "Overdue call",
            notes = "Call bank",
            triggerAtMs = System.currentTimeMillis() - 30_000L,
        )

        // 1. Denied permission on ReminderReceiver -> NOT marked fired.
        val receiver = ReminderReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(
            app,
            Intent(ReminderReceiver.ACTION_FIRE).putExtra(ReminderReceiver.EXTRA_REMINDER_ID, future.reminderId),
        )
        awaitPendingResultFinished(receiver)
        assertFalse(
            "Reminder must NOT be marked fired when safeNotify returns false",
            app.reminderStore.getReminder(future.reminderId)!!.fired,
        )

        // 2. Denied permission on overdue catch-up -> NOT marked fired.
        ReminderScheduler.rescheduleAllPending(app, app.reminderStore)
        assertFalse(
            "Overdue reminder must NOT be marked fired when notification permission denied",
            app.reminderStore.getReminder(overdue.reminderId)!!.fired,
        )

        // 3. Once permission is granted, delivery succeeds and marks fired.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val receiver2 = ReminderReceiver()
        attachPendingResult(receiver2)
        receiver2.onReceive(
            app,
            Intent(ReminderReceiver.ACTION_FIRE).putExtra(ReminderReceiver.EXTRA_REMINDER_ID, future.reminderId),
        )
        awaitPendingResultFinished(receiver2)
        assertTrue(app.reminderStore.getReminder(future.reminderId)!!.fired)
    }
}
