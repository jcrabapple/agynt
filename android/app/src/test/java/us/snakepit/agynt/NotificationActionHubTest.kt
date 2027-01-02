package us.snakepit.agynt

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBroadcastPendingResult
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.InlineAcpPermissionPrompt
import us.snakepit.agynt.service.NotificationActionReceiver
import us.snakepit.agynt.service.ReminderReceiver
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class NotificationActionHubTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationActionReceiver.clockMs = { System.currentTimeMillis() }
    }

    @After
    fun tearDown() {
        NotificationActionReceiver.clockMs = { System.currentTimeMillis() }
        app.onResolveAcpPermission = null
        app.onDispatchInlineReply = null
        app.onInboxChanged = null
        app.onQuotaQueueChanged = null
        AgyntSessionService.isRunning = false
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    private fun attachPendingResult(receiver: BroadcastReceiver): BroadcastReceiver.PendingResult {
        val create = ShadowBroadcastPendingResult::class.java.getDeclaredMethod(
            "create",
            Int::class.javaPrimitiveType,
            String::class.java,
            Bundle::class.java,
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

    @Test
    fun notificationActionReceiverIsRegisteredAndNonExportedInManifest() {
        val info = app.packageManager.getReceiverInfo(
            ComponentName(app, NotificationActionReceiver::class.java),
            0,
        )
        assertNotNull(info)
        assertFalse("NotificationActionReceiver must not be exported", info.exported)
    }

    @Test
    fun acpApprovalNotificationIdsAreDisjointFromAllOtherCategories() {
        val acpIds = (0 until 200).map {
            AgyntNotifications.acpApprovalNotificationId("conv_$it", "perm_$it")
        }.toSet()
        assertTrue(acpIds.all { it in 2_000..9_999 })

        val guardIds = (0 until 200).map { AgyntNotifications.actionGuardNotificationId("req_$it") }.toSet()
        val routineOkIds = (0 until 200).map { AgyntNotifications.routineResultNotificationId("inbox_$it") }.toSet()
        val routineErrIds = (0 until 200).map { AgyntNotifications.routineFailureNotificationId("routine_$it") }.toSet()
        val upIds = (0 until 200).map { AgyntNotifications.unifiedPushNotificationId("msg_$it") }.toSet()
        val reminderIds = (0 until 200).map { AgyntNotifications.reminderNotificationId("rem_$it") }.toSet()

        assertTrue(acpIds.intersect(guardIds).isEmpty())
        assertTrue(acpIds.intersect(routineOkIds).isEmpty())
        assertTrue(acpIds.intersect(routineErrIds).isEmpty())
        assertTrue(acpIds.intersect(upIds).isEmpty())
        assertTrue(acpIds.intersect(reminderIds).isEmpty())
    }

    @Test
    fun ongoingAcpApprovalNotificationRedactsSecretsSetsPrivateVisibilityAndAttachesImmutableActions() {
        val prompt = InlineAcpPermissionPrompt(
            conversationId = "conv_local_1",
            requestId = "perm_123",
            sessionLabel = "Local Assistant",
            toolTitle = "Run shell command",
            commandPreview = "curl -H 'Authorization: Bearer sk-secret-token-99999999' https://api.example.com",
            isRemoteHandoff = false,
        )
        val notif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Local Assistant",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineAcpPermission = prompt,
            conversationId = "conv_local_1",
            showStopAction = true,
        )

        assertEquals(AgyntNotifications.CHANNEL_ATTENTION, notif.channelId)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notif.visibility)
        assertNotNull("Public version must be set for VISIBILITY_PRIVATE", notif.publicVersion)
        assertEquals(
            "Approval needed",
            notif.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )

        val title = notif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = notif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertEquals("Local Assistant needs approval", title)
        assertTrue("BigText should include tool title", bigText.contains("Run shell command"))
        assertFalse("Secrets must be redacted from BigText", bigText.contains("sk-secret-token-99999999"))

        val actions = notif.actions.orEmpty()
        assertEquals(listOf("Deny", "Trust 24h", "Allow once"), actions.map { it.title.toString() })
        for (action in actions) {
            val piShadow = shadowOf(action.actionIntent)
            assertTrue(
                "Approval button PendingIntent must be FLAG_IMMUTABLE",
                (piShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
            )
            assertEquals(0, piShadow.flags and PendingIntent.FLAG_MUTABLE)
            assertEquals(NotificationActionReceiver.ACTION_ACP_APPROVAL, piShadow.savedIntent.action)
        }
    }

    @Test
    fun sessionServiceStartOrUpdateReconstructsInlineAcpPermissionPromptWithRedaction() {
        val prompt = InlineAcpPermissionPrompt(
            conversationId = "conv_local_2",
            requestId = "perm_456",
            sessionLabel = "Local Dev",
            toolTitle = "Run pytest",
            commandPreview = "TOKEN=ghp_1234567890abcdef1234567890abcdef1234 pytest -q",
            isRemoteHandoff = false,
        )
        AgyntSessionService.startOrUpdate(
            context = app,
            title = "Local Dev",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineAcpPermission = prompt,
            conversationId = "conv_local_2",
        )
        val startedIntent = shadowOf(app).nextStartedService
        assertNotNull(startedIntent)
        val rawExtra = startedIntent.getStringExtra("acp_command_preview").orEmpty()
        assertFalse("Intent extra must not contain raw secret", rawExtra.contains("ghp_1234567890abcdef1234567890abcdef1234"))

        val controller = Robolectric.buildService(AgyntSessionService::class.java, startedIntent)
        val service = controller.create().startCommand(0, 1).get()
        val fgNotif = shadowOf(service).lastForegroundNotification
        assertNotNull(fgNotif)
        assertEquals(listOf("Deny", "Trust 24h", "Allow once"), fgNotif.actions.orEmpty().map { it.title.toString() })
    }

    @Test
    fun remoteAcpApprovalBroadcastResolvesPermissionAndCancelsNotificationWithoutLaunchingActivity() {
        val notifId = AgyntNotifications.acpApprovalNotificationId("conv_remote_1", "perm_remote_1")
        val prompt = InlineAcpPermissionPrompt(
            conversationId = "conv_remote_1",
            requestId = "perm_remote_1",
            sessionLabel = "Remote · prod-api",
            toolTitle = "Run shell command in /srv/prod-api",
            commandPreview = "pytest tests/auth/test_tokens.py -q",
            isRemoteHandoff = true,
        )
        val notif = AgyntNotifications.buildAcpApprovalNotification(app, prompt, notifId)
        assertTrue(AgyntNotifications.safeNotify(app, notifId, notif))

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(notifId))

        var captured: Triple<String, String, PermissionDecision>? = null
        var capturedRemote: Boolean? = null
        app.onResolveAcpPermission = { convId, reqId, decision, isRemote ->
            captured = Triple(convId, reqId, decision)
            capturedRemote = isRemote
            true
        }

        val allowOnceAction = notif.actions.first { it.title.toString() == "Allow once" }
        val intent = shadowOf(allowOnceAction.actionIntent).savedIntent
        NotificationActionReceiver().onReceive(app, intent)

        assertEquals(Triple("conv_remote_1", "perm_remote_1", PermissionDecision.ALLOW_ONCE), captured)
        assertEquals(true, capturedRemote)
        assertNull("Remote approval notification should be cancelled after decision", shadowOf(nm).getNotification(notifId))
        assertNull("Must not launch MainActivity", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun inboxNotificationHasPrivateVisibilityMutableRemoteInputAndImmutableMarkRead() {
        val notifId = AgyntNotifications.routineResultNotificationId("inbox_1")
        val notif = AgyntNotifications.buildInboxNotification(
            context = app,
            title = "Morning Dev Briefing",
            body = "3 PRs ready for review and 1 flaky auth test flagged overnight.",
            conversationId = "conv_brief_1",
            itemId = "inbox_1",
            notificationId = notifId,
        )

        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notif.visibility)
        assertNotNull(notif.publicVersion)
        assertEquals(
            "New inbox update",
            notif.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )

        val actions = notif.actions.orEmpty()
        assertEquals(listOf("Reply", "Mark read"), actions.map { it.title.toString() })

        val replyAction = actions[0]
        assertNotNull(replyAction.remoteInputs)
        assertEquals(1, replyAction.remoteInputs.size)
        assertEquals(NotificationActionReceiver.KEY_INLINE_REPLY, replyAction.remoteInputs[0].resultKey)
        val replyPiShadow = shadowOf(replyAction.actionIntent)
        assertTrue(
            "RemoteInput PendingIntent must be FLAG_MUTABLE on API 31+",
            (replyPiShadow.flags and PendingIntent.FLAG_MUTABLE) != 0,
        )
        assertEquals(0, replyPiShadow.flags and PendingIntent.FLAG_IMMUTABLE)

        val markReadAction = actions[1]
        val markReadPiShadow = shadowOf(markReadAction.actionIntent)
        assertTrue(
            "Mark read button PendingIntent must be FLAG_IMMUTABLE",
            (markReadPiShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
        )
        assertEquals(0, markReadPiShadow.flags and PendingIntent.FLAG_MUTABLE)
    }

    @Test
    fun inboxRemoteInputDispatchesLiveMarksItemReadAndPostsSentConfirmation() {
        val itemId = "inbox_live_1"
        val convId = "conv_live_1"
        val notifId = AgyntNotifications.routineResultNotificationId(itemId)
        app.routineStore.addInboxItem(
            InboxItemRecord(
                itemId = itemId,
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Morning Dev Briefing",
                summaryMarkdown = "Summary",
                conversationId = convId,
                isRead = false,
                createdAt = ConversationStore.nowIso(),
            ),
        )

        var dispatchedReply: Triple<String?, String?, String>? = null
        app.onDispatchInlineReply = { cId, iId, text ->
            dispatchedReply = Triple(cId, iId, text)
            true
        }

        val replyIntent = NotificationActionReceiver.createInboxReplyIntent(
            context = app,
            itemId = itemId,
            conversationId = convId,
            title = "Morning Dev Briefing",
            notificationId = notifId,
        )
        val results = Bundle().apply {
            putCharSequence(NotificationActionReceiver.KEY_INLINE_REPLY, "Check the flaky auth test logs first")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionReceiver.KEY_INLINE_REPLY).build()),
            replyIntent,
            results,
        )

        val receiver = NotificationActionReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(app, replyIntent)
        awaitPendingResultFinished(receiver)

        assertEquals(Triple(convId, itemId, "Check the flaky auth test logs first"), dispatchedReply)
        assertTrue("Inbox item should be marked read", app.routineStore.getInboxItem(itemId)?.isRead == true)
        assertTrue("Live dispatch should not enqueue fallback prompt", app.queuedPromptStore.listPending().isEmpty())

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val updatedNotif = shadowOf(nm).getNotification(notifId)
        assertNotNull("Confirmation notification must replace shade spinner", updatedNotif)
        val text = updatedNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Confirmation should say Reply sent, got: $text", text.startsWith("Reply sent:"))
        assertTrue("Confirmation notification should have no lingering actions", updatedNotif.actions.isNullOrEmpty())
        assertNull("Must not launch MainActivity", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun inboxRemoteInputQueuesPromptWhenSessionDetachedAndPostsQueuedConfirmation() {
        val itemId = "inbox_detached_1"
        val convId = "conv_detached_1"
        val notifId = AgyntNotifications.routineResultNotificationId(itemId)
        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = convId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = AgyCliContract.GUEST_WORKSPACE,
                title = "Morning Briefing",
                updatedAt = ConversationStore.nowIso(),
                createdAt = ConversationStore.nowIso(),
            ),
        )
        app.routineStore.addInboxItem(
            InboxItemRecord(
                itemId = itemId,
                source = InboxItemRecord.SOURCE_ROUTINE,
                title = "Morning Briefing",
                summaryMarkdown = "Details",
                conversationId = convId,
                isRead = false,
                createdAt = ConversationStore.nowIso(),
            ),
        )
        // Simulate process restart / detached session (no live callback registered)
        app.onDispatchInlineReply = null

        val replyIntent = NotificationActionReceiver.createInboxReplyIntent(
            context = app,
            itemId = itemId,
            conversationId = convId,
            title = "Morning Briefing",
            notificationId = notifId,
        )
        val results = Bundle().apply {
            putCharSequence(NotificationActionReceiver.KEY_INLINE_REPLY, "Summarize the PRs")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionReceiver.KEY_INLINE_REPLY).build()),
            replyIntent,
            results,
        )

        val receiver = NotificationActionReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(app, replyIntent)
        awaitPendingResultFinished(receiver)

        assertTrue(app.routineStore.getInboxItem(itemId)?.isRead == true)
        val pending = app.queuedPromptStore.listPending()
        assertEquals(1, pending.size)
        assertEquals(convId, pending[0].conversationId)
        assertEquals("Summarize the PRs", pending[0].promptText)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val updatedNotif = shadowOf(nm).getNotification(notifId)
        assertNotNull(updatedNotif)
        val text = updatedNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Confirmation should say Reply queued, got: $text", text.startsWith("Reply queued:"))
    }

    @Test
    fun inboxMarkReadMarksItemReadAndCancelsNotification() {
        val itemId = "inbox_read_1"
        val notifId = AgyntNotifications.routineResultNotificationId(itemId)
        app.routineStore.addInboxItem(
            InboxItemRecord(
                itemId = itemId,
                source = InboxItemRecord.SOURCE_PUSH_HOOK,
                title = "CI Passed",
                summaryMarkdown = "All checks green",
                conversationId = null,
                isRead = false,
                createdAt = ConversationStore.nowIso(),
            ),
        )
        AgyntNotifications.safeNotify(
            app,
            notifId,
            AgyntNotifications.buildInboxNotification(app, "CI Passed", "All checks green", null, itemId, notifId),
        )

        val intent = NotificationActionReceiver.createInboxMarkReadIntent(app, itemId, notifId)
        val receiver = NotificationActionReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(app, intent)
        awaitPendingResultFinished(receiver)

        assertTrue(app.routineStore.getInboxItem(itemId)?.isRead == true)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNull(shadowOf(nm).getNotification(notifId))
    }

    @Test
    fun reminderNotificationActionsSnooze15mAndDoneUpdateStoreAlarmAndNotification() {
        val fixedNow = 1_800_000_000_000L
        NotificationActionReceiver.clockMs = { fixedNow }

        val reminder = app.reminderStore.createReminder(
            title = "Review PR #142",
            notes = "Verify OAuth token refresh edge cases before release.",
            triggerAtMs = fixedNow - 1_000L,
        )
        app.reminderStore.markFired(reminder.reminderId)
        val notifId = AgyntNotifications.reminderNotificationId(reminder.reminderId)
        val notif = AgyntNotifications.buildReminderNotification(
            context = app,
            title = reminder.title,
            notes = reminder.notes,
            reminderId = reminder.reminderId,
            notificationId = notifId,
        )
        assertEquals(listOf("Snooze 15m", "Done"), notif.actions.orEmpty().map { it.title.toString() })
        for (action in notif.actions.orEmpty()) {
            val piShadow = shadowOf(action.actionIntent)
            assertTrue((piShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
            assertEquals(0, piShadow.flags and PendingIntent.FLAG_MUTABLE)
        }
        assertTrue(AgyntNotifications.safeNotify(app, notifId, notif))

        // 1. Tap Snooze 15m
        val am = app.getSystemService(AlarmManager::class.java)
        shadowOf(am).scheduledAlarms.clear()
        val snoozeIntent = shadowOf(notif.actions[0].actionIntent).savedIntent
        val snoozeReceiver = NotificationActionReceiver()
        attachPendingResult(snoozeReceiver)
        snoozeReceiver.onReceive(app, snoozeIntent)
        awaitPendingResultFinished(snoozeReceiver)

        val snoozedRecord = app.reminderStore.getReminder(reminder.reminderId)
        assertNotNull(snoozedRecord)
        assertFalse("Snoozed reminder must be reset to unfired", snoozedRecord!!.fired)
        assertEquals(fixedNow + NotificationActionReceiver.SNOOZE_DURATION_MS, snoozedRecord.triggerAtMs)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNull("Snooze must dismiss current notification", shadowOf(nm).getNotification(notifId))
        val scheduledActions = shadowOf(am).scheduledAlarms.mapNotNull { alarm ->
            @Suppress("DEPRECATION")
            alarm.operation?.let { shadowOf(it).savedIntent?.action }
        }
        assertTrue("Expected rescheduled ReminderReceiver alarm", scheduledActions.contains(ReminderReceiver.ACTION_FIRE))

        // 2. Tap Done
        assertTrue(AgyntNotifications.safeNotify(app, notifId, notif))
        val doneIntent = shadowOf(notif.actions[1].actionIntent).savedIntent
        val doneReceiver = NotificationActionReceiver()
        attachPendingResult(doneReceiver)
        doneReceiver.onReceive(app, doneIntent)
        awaitPendingResultFinished(doneReceiver)

        val doneRecord = app.reminderStore.getReminder(reminder.reminderId)
        assertNotNull(doneRecord)
        assertTrue("Done reminder must be marked fired", doneRecord!!.fired)
        assertNull("Done must dismiss current notification", shadowOf(nm).getNotification(notifId))
        assertNull("Must not launch MainActivity", shadowOf(app).nextStartedActivity)
    }
}
