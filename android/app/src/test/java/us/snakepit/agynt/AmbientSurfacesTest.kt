package us.snakepit.agynt

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.AskAgyntTileService
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.widget.ActiveTasksWidgetProvider
import us.snakepit.agynt.widget.AgyntWidgets
import us.snakepit.agynt.widget.QuotaGaugeWidgetProvider
import us.snakepit.agynt.widget.QuotaRefreshReceiver
import us.snakepit.agynt.widget.QuotaSyncStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class AmbientSurfacesTest {

    private lateinit var app: Application
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        QuotaRefreshReceiver.resetForTesting()
        AgyntSessionService.isRunning = false
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        QuotaRefreshReceiver.scopeOverride = testScope
        AgyntWidgets.widgetScopeOverride = testScope
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        runBlocking {
            testScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        }
        testScope.cancel()
        AgyntWidgets.widgetScopeOverride = null
        QuotaRefreshReceiver.resetForTesting()
        AgyntSessionService.isRunning = false
    }

    @Test
    fun ongoingNotificationIncludesConversationDeepLinkAndStopAction() {
        val notif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Calendar sync",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            conversationId = "conv_approval_42",
            showStopAction = true,
        )

        val contentIntent = Shadows.shadowOf(notif.contentIntent).savedIntent
        assertEquals(
            "conv_approval_42",
            contentIntent.getStringExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID),
        )

        val actions = notif.actions
        assertNotNull("Expected Stop action on ongoing session notification", actions)
        assertEquals(1, actions.size)
        assertEquals("Stop", actions[0].title.toString())
        val stopIntent = Shadows.shadowOf(actions[0].actionIntent).savedIntent
        assertEquals(AgyntSessionService.ACTION_STOP, stopIntent.action)
    }

    @Test
    fun ongoingNotificationOmitsStopActionAndConversationExtraByDefault() {
        val notif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Agynt Backup",
            subtitle = "Uploading...",
        )

        val contentIntent = Shadows.shadowOf(notif.contentIntent).savedIntent
        assertNull(contentIntent.getStringExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID))
        assertTrue(notif.actions == null || notif.actions.isEmpty())
    }

    @Test
    @Config(application = AgyntApp::class)
    fun sessionServiceActionStopInvokesStopCallbackAndClearsRunningState() {
        val agyntApp = ApplicationProvider.getApplicationContext<AgyntApp>()
        val stopInvoked = AtomicBoolean(false)
        agyntApp.onStopActiveSession = { stopInvoked.set(true) }
        agyntApp.isSessionActive = true
        AgyntSessionService.isRunning = true

        val controller = Robolectric.buildService(AgyntSessionService::class.java).create()
        val stopIntent = Intent(agyntApp, AgyntSessionService::class.java).apply {
            action = AgyntSessionService.ACTION_STOP
        }
        controller.get().onStartCommand(stopIntent, 0, 1)

        assertTrue("Expected ACTION_STOP to invoke onStopActiveSession callback", stopInvoked.get())
        assertFalse("Expected isSessionActive to be cleared", agyntApp.isSessionActive)
        assertFalse("Expected AgyntSessionService.isRunning to be cleared", AgyntSessionService.isRunning)
    }

    @Test
    fun askAgyntTileReflectsIdleAndActiveStatesWithVoiceSubtitle() {
        val controller = Robolectric.buildService(AskAgyntTileService::class.java).create()
        val service = controller.get()

        AgyntSessionService.isRunning = false
        service.onStartListening()
        val idleTile = service.qsTile
        assertNotNull(idleTile)
        assertEquals(Tile.STATE_INACTIVE, idleTile.state)
        assertEquals("Ask Agynt", idleTile.label.toString())
        assertEquals("Voice", idleTile.subtitle?.toString())

        AgyntSessionService.isRunning = true
        service.onStartListening()
        assertEquals(Tile.STATE_ACTIVE, service.qsTile.state)
    }

    @Test
    fun quickAskWidgetVoiceButtonLaunchesIsolatedAmbientVoice() {
        val manager = AppWidgetManager.getInstance(app)
        val widgetId = Shadows.shadowOf(manager).createWidget(
            us.snakepit.agynt.widget.QuickAskWidgetProvider::class.java,
            R.layout.widget_quick_ask,
        )
        AgyntWidgets.renderQuickAsk(
            app,
            AgyntWidgets.WidgetDataSnapshot(conversations = emptyList(), unreadInboxCount = 2),
        )
        val view = Shadows.shadowOf(manager).getViewFor(widgetId)
        view.findViewById<View>(R.id.qa_voice_btn).performClick()
        val launched = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected tapping qa_voice_btn to launch MainActivity", launched)
        assertEquals(
            MainActivity.LAUNCH_ACTION_AMBIENT_VOICE,
            launched.getStringExtra(MainActivity.EXTRA_LAUNCH_ACTION),
        )
        assertTrue(
            "Expected ambient widget voice launch to isolate session",
            launched.getBooleanExtra(MainActivity.EXTRA_ISOLATE_VOICE_SESSION, false),
        )
    }

    @Test
    fun activeTasksWidgetMakesEmptyPromptTappableAndUsesSemanticStatusDots() {
        val manager = AppWidgetManager.getInstance(app)
        val widgetId = Shadows.shadowOf(manager).createWidget(
            ActiveTasksWidgetProvider::class.java,
            R.layout.widget_active_tasks,
        )

        // Empty state: at_empty and at_root must launch MainActivity on click.
        AgyntWidgets.renderActiveTasks(
            app,
            AgyntWidgets.WidgetDataSnapshot(conversations = emptyList(), unreadInboxCount = 0),
        )
        val emptyView = Shadows.shadowOf(manager).getViewFor(widgetId)
        val emptyPrompt = emptyView.findViewById<View>(R.id.at_empty)
        assertEquals(View.VISIBLE, emptyPrompt.visibility)
        emptyPrompt.performClick()
        val launchedFromEmpty = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected tapping at_empty to launch MainActivity", launchedFromEmpty)
        assertEquals(MainActivity::class.java.name, launchedFromEmpty.component?.className)

        // Populated state: approval=amber, running=emerald, error=crimson.
        val convos = listOf(
            ConversationRecord(
                conversationId = "c_approval",
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                workspacePath = "/root/agynt",
                title = "Calendar sync",
                preview = "Waiting",
                status = "awaiting_approval",
                updatedAt = "2026-12-29T12:00:00Z",
                createdAt = "2026-12-29T11:00:00Z",
            ),
            ConversationRecord(
                conversationId = "c_running",
                mode = ConversationRecord.MODE_PROJECT_SSH,
                workspacePath = "/src/app",
                title = "Build refactor",
                preview = "Working",
                status = "streaming",
                updatedAt = "2026-12-29T11:55:00Z",
                createdAt = "2026-12-29T11:00:00Z",
            ),
            ConversationRecord(
                conversationId = "c_error",
                mode = ConversationRecord.MODE_PROJECT_CLOUD,
                workspacePath = "staging",
                title = "Deploy staging",
                preview = "Boom",
                status = "error",
                updatedAt = "2026-12-29T11:50:00Z",
                createdAt = "2026-12-29T11:00:00Z",
            ),
        )
        AgyntWidgets.renderActiveTasks(
            app,
            AgyntWidgets.WidgetDataSnapshot(conversations = convos, unreadInboxCount = 0),
        )
        val populatedView = Shadows.shadowOf(manager).getViewFor(widgetId)
        val dot1 = populatedView.findViewById<ImageView>(R.id.at_row_1_dot)
        val dot2 = populatedView.findViewById<ImageView>(R.id.at_row_2_dot)
        val dot3 = populatedView.findViewById<ImageView>(R.id.at_row_3_dot)

        assertEquals(R.drawable.widget_dot_amber, Shadows.shadowOf(dot1.drawable).createdFromResId)
        assertEquals(R.drawable.widget_dot_emerald, Shadows.shadowOf(dot2.drawable).createdFromResId)
        assertEquals(R.drawable.widget_dot_crimson, Shadows.shadowOf(dot3.drawable).createdFromResId)
    }

    @Test
    fun quotaRefreshRendersSyncingThenFailureWithoutGoAsync() {
        val manager = AppWidgetManager.getInstance(app)
        val widgetId = Shadows.shadowOf(manager).createWidget(
            QuotaGaugeWidgetProvider::class.java,
            R.layout.widget_quota_gauge,
        )
        runBlocking {
            testScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        }

        val runnerStarted = CountDownLatch(1)
        val releaseRunner = CountDownLatch(1)
        QuotaRefreshReceiver.quotaRunner = {
            runnerStarted.countDown()
            releaseRunner.await(5, TimeUnit.SECONDS)
            ProcessResult(exitCode = 1, stdout = "", stderr = "cli error")
        }

        val receiver = QuotaRefreshReceiver()
        receiver.onReceive(app, Intent(AgyntWidgets.ACTION_REFRESH_QUOTA))
        assertTrue("Quota runner should start asynchronously", runnerStarted.await(5, TimeUnit.SECONDS))

        val syncingView = Shadows.shadowOf(manager).getViewFor(widgetId)
        assertEquals("Syncing...", syncingView.findViewById<TextView>(R.id.qg_subtitle).text.toString())

        releaseRunner.countDown()
        runBlocking {
            testScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        }

        val failedView = Shadows.shadowOf(manager).getViewFor(widgetId)
        assertEquals(
            "Sync failed · Tap to retry",
            failedView.findViewById<TextView>(R.id.qg_subtitle).text.toString(),
        )
    }

    @Test
    @Config(application = AgyntApp::class)
    fun quotaGaugeTintsAllProgressBarsByWindowTier() {
        val agyntApp = ApplicationProvider.getApplicationContext<AgyntApp>()
        val manager = AppWidgetManager.getInstance(agyntApp)
        val widgetId = Shadows.shadowOf(manager).createWidget(
            QuotaGaugeWidgetProvider::class.java,
            R.layout.widget_quota_gauge,
        )

        val sampleJson =
            """{"groups":[{"name":"Gemini","buckets":[{"id":"gemini-5h","name":"5h","window":"5h","remaining_percent":18.0},{"id":"gemini-weekly","name":"Weekly","window":"weekly","remaining_percent":74.0}]},{"name":"Claude & GPT","buckets":[{"id":"3p-5h","name":"5h","window":"5h","remaining_percent":8.0}]}]}"""
        agyntApp.preferences.saveQuotaSnapshot(sampleJson, "2026-12-29T14:45:00Z")

        AgyntWidgets.renderQuotaGauge(agyntApp, QuotaSyncStatus.IDLE)
        val view = Shadows.shadowOf(manager).getViewFor(widgetId)

        val g5Bar = view.findViewById<ProgressBar>(R.id.qg_gemini_5h_bar)
        val gwBar = view.findViewById<ProgressBar>(R.id.qg_gemini_weekly_bar)
        val tp5Bar = view.findViewById<ProgressBar>(R.id.qg_3p_5h_bar)

        assertEquals(
            agyntApp.getColor(R.color.widget_amber),
            g5Bar.progressTintList?.defaultColor,
        )
        assertEquals(
            agyntApp.getColor(R.color.widget_sky),
            gwBar.progressTintList?.defaultColor,
        )
        assertEquals(
            agyntApp.getColor(R.color.widget_crimson),
            tp5Bar.progressTintList?.defaultColor,
        )
    }

    @Test
    @Config(application = AgyntApp::class)
    fun routineRunnerPostsFailureNotificationAndUpdatesForegroundTitle() {
        val agyntApp = ApplicationProvider.getApplicationContext<AgyntApp>()
        Shadows.shadowOf(agyntApp).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val routine = RoutineRecord(
            routineId = "r_fail_1",
            title = "Morning Briefing",
            prompt = "Check calendar",
            targetMode = ConversationRecord.MODE_PROJECT_SSH,
            projectId = null,
            cronOrSchedule = "daily:08:00",
            enabled = true,
            createdAt = "2026-12-29T08:00:00Z",
        )
        agyntApp.routineStore.upsertRoutine(routine)

        val finishedLatch = CountDownLatch(1)
        agyntApp.onRoutineFinished = { id, _, status, _ ->
            if (id == routine.routineId && status == "error") {
                finishedLatch.countDown()
            }
        }

        val controller = Robolectric.buildService(RoutineRunnerService::class.java).create()
        val intent = Intent(agyntApp, RoutineRunnerService::class.java).apply {
            putExtra(RoutineRunnerService.EXTRA_ROUTINE_ID, routine.routineId)
            putExtra(RoutineRunnerService.EXTRA_FORCE_RUN, true)
        }
        controller.get().onStartCommand(intent, 0, 1)

        assertTrue("Expected routine to finish with error", finishedLatch.await(5, TimeUnit.SECONDS))

        val nm = agyntApp.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = Shadows.shadowOf(nm).getNotification(RoutineRunnerService.failureNotificationId(routine.routineId))
        assertNotNull("Expected failure notification to be posted", posted)
        assertEquals("Morning Briefing failed", posted.extras.getString(Notification.EXTRA_TITLE))
        val body = posted.extras.getString(Notification.EXTRA_TEXT).orEmpty()
        assertTrue("Expected failure summary in notification body, got: $body", body.contains("pinned project"))
        val contentIntent = Shadows.shadowOf(posted.contentIntent).savedIntent
        assertEquals(
            MainActivity.LAUNCH_ACTION_INBOX,
            contentIntent.getStringExtra(MainActivity.EXTRA_LAUNCH_ACTION),
        )
    }
}
