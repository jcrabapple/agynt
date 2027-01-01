package us.snakepit.agynt

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.PendingPermission
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.AgyntSessionService
import us.snakepit.agynt.service.InlineAcpPermissionPrompt
import us.snakepit.agynt.ui.AgyntViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class NotificationDeduplicationAndMemoizationTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        AgyntSessionService.resetForTesting()
        AgyntNotifications.resetChannelsForTesting()
        AgyntNotifications.onCreateChannelForTesting = null
        AgyntNotifications.onCancelForTesting = null
        SecretRedactor.onRedactForTesting = null
    }

    @After
    fun tearDown() {
        AgyntSessionService.resetForTesting()
        AgyntNotifications.resetChannelsForTesting()
        AgyntNotifications.onCreateChannelForTesting = null
        AgyntNotifications.onCancelForTesting = null
        SecretRedactor.onRedactForTesting = null
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    private fun newViewModel(): Pair<AgyntViewModel, ViewModelStore> {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(app, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionStateFlow(vm: AgyntViewModel): MutableStateFlow<SessionUiState> {
        val field = AgyntViewModel::class.java.getDeclaredField("_sessionState")
        field.isAccessible = true
        return field.get(vm) as MutableStateFlow<SessionUiState>
    }

    private fun drainStartedServices(): List<Intent> {
        val started = mutableListOf<Intent>()
        val shadowApp = shadowOf(app)
        while (true) {
            val next = shadowApp.nextStartedService ?: break
            started.add(next)
        }
        return started
    }

    @Test
    fun streamingTimelineFlushesWithUnchangedMetadataInvokeStartOrUpdateOnce() {
        app.preferences.setKeepaliveEnabled(true)
        val startOrUpdateCalls = AtomicInteger(0)
        AgyntSessionService.onStartOrUpdateForTesting = { startOrUpdateCalls.incrementAndGet() }

        val (vm, store) = newViewModel()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            drainStartedServices()
            startOrUpdateCalls.set(0)

            val stateFlow = sessionStateFlow(vm)
            val baseTarget = ExecutionTarget.LocalAssistant("/root/agynt")
            for (i in 1..30) {
                stateFlow.value = SessionUiState(
                    target = baseTarget,
                    status = "streaming",
                    title = "Streaming refactor",
                    items = listOf(
                        TimelineItem.AssistantMessage(
                            id = "msg_1",
                            text = "Token chunk $i",
                        ),
                    ),
                )
                shadowOf(Looper.getMainLooper()).idle()
            }

            assertEquals(
                "30 consecutive streaming flushes with unchanged metadata must invoke startOrUpdate once",
                1,
                startOrUpdateCalls.get(),
            )
            assertEquals(1, drainStartedServices().size)

            // Changing notification-relevant metadata must still trigger an update immediately.
            stateFlow.value = stateFlow.value.copy(title = "Streaming refactor · step 2")
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                "Changing notification title should invoke startOrUpdate again",
                2,
                startOrUpdateCalls.get(),
            )
            assertEquals(1, drainStartedServices().size)
        } finally {
            store.clear()
        }
    }

    @Test
    fun ensureChannelsRegistersEachChannelOncePerProcessAcrossRepeatedBuilds() {
        val createdChannels = CopyOnWriteArrayList<String>()
        AgyntNotifications.onCreateChannelForTesting = { channelId -> createdChannels.add(channelId) }

        repeat(3) {
            AgyntNotifications.ensureChannels(app)
        }
        repeat(5) { idx ->
            AgyntNotifications.buildOngoingNotification(
                context = app,
                title = "Session $idx",
                subtitle = "Working...",
            )
        }
        repeat(2) { idx ->
            AgyntNotifications.buildAgentNotification(
                context = app,
                title = "Alert $idx",
                body = "Body $idx",
            )
        }

        assertEquals(
            "Expected exactly 3 createNotificationChannel calls across repeated builds",
            listOf(
                AgyntNotifications.CHANNEL_ACTIVE,
                AgyntNotifications.CHANNEL_ATTENTION,
                AgyntNotifications.CHANNEL_REMINDERS,
            ),
            createdChannels.toList(),
        )
    }

    @Test
    fun sessionServiceStopSkipsIdleCallsAndCancelsKeepaliveOffFallbackNotification() {
        val stopServiceCalls = AtomicInteger(0)
        val cancelCalls = CopyOnWriteArrayList<Int>()
        AgyntNotifications.onCancelForTesting = { notifId -> cancelCalls.add(notifId) }

        val countingContext = object : ContextWrapper(app) {
            override fun stopService(name: Intent?): Boolean {
                stopServiceCalls.incrementAndGet()
                return super.stopService(name)
            }
        }

        // Idle emissions with no running service or active ongoing notification perform zero IPCs.
        repeat(5) {
            AgyntSessionService.stop(countingContext)
        }
        assertEquals(0, stopServiceCalls.get())
        assertTrue("Expected zero NotificationManager.cancel calls when idle", cancelCalls.isEmpty())

        // Keepalive-off inline fallback notification posts NOTIF_ID_ONGOING without running the FGS.
        val fallbackNotif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Local Assistant",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineAcpPermission = InlineAcpPermissionPrompt(
                conversationId = "conv_fallback_1",
                requestId = "perm_fallback_1",
                sessionLabel = "Local Assistant",
                toolTitle = "Run tests",
                commandPreview = "./gradlew test",
            ),
        )
        assertTrue(
            AgyntNotifications.safeNotify(
                app,
                AgyntNotifications.NOTIF_ID_ONGOING,
                fallbackNotif,
            ),
        )
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_ONGOING))

        // Clearing the fallback prompt cancels NOTIF_ID_ONGOING without calling stopService.
        AgyntSessionService.stop(countingContext)
        assertEquals(0, stopServiceCalls.get())
        assertEquals(listOf(AgyntNotifications.NOTIF_ID_ONGOING), cancelCalls.toList())
        assertNull(shadowOf(nm).getNotification(AgyntNotifications.NOTIF_ID_ONGOING))

        // Subsequent idle stops perform zero additional IPCs.
        AgyntSessionService.stop(countingContext)
        assertEquals(0, stopServiceCalls.get())
        assertEquals(1, cancelCalls.size)

        // Explicit forceCancelNotification still cancels NOTIF_ID_ONGOING without calling stopService.
        AgyntSessionService.stop(countingContext, forceCancelNotification = true)
        assertEquals(0, stopServiceCalls.get())
        assertEquals(2, cancelCalls.size)
    }

    @Test
    fun inlineAcpPermissionRedactsOncePerFieldThroughViewModelServiceAndNotification() {
        app.preferences.setKeepaliveEnabled(true)
        val pipelineRedactedInputs = CopyOnWriteArrayList<String>()

        val (vm, store) = newViewModel()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            drainStartedServices()

            SecretRedactor.onRedactForTesting = { input ->
                val frames = Thread.currentThread().stackTrace
                val isVoiceSupervision = frames.any { frame ->
                    frame.methodName == "syncVoiceSupervisionQueue" ||
                        frame.className.contains("VoiceSupervisionQueue")
                }
                val isNotificationPipeline = !isVoiceSupervision && frames.any { frame ->
                    val cls = frame.className
                    cls.startsWith("us.snakepit.agynt.ui.AgyntViewModel") ||
                        cls.startsWith("us.snakepit.agynt.service.AgyntSessionService") ||
                        cls.startsWith("us.snakepit.agynt.service.AgyntNotifications")
                }
                if (isNotificationPipeline) {
                    pipelineRedactedInputs.add(input)
                }
            }

            val secretTitle = "Run curl with Bearer sk-title-secret-1234567890"
            val secretPreview = "API_KEY=ghp_1234567890abcdef1234567890abcdef1234 curl https://api.example.com"
            sessionStateFlow(vm).value = SessionUiState(
                target = ExecutionTarget.LocalAssistant("/root/agynt"),
                status = "awaiting_approval",
                title = "Local Assistant",
                pendingPermission = PendingPermission(
                    requestId = "perm_redact_1",
                    toolCallId = "tc_1",
                    title = secretTitle,
                    kind = "execute",
                    summary = secretPreview,
                    rawInputJson = null,
                    options = emptyList(),
                ),
            )
            shadowOf(Looper.getMainLooper()).idle()

            val startedServices = drainStartedServices()
            assertEquals("Expected one startForegroundService intent", 1, startedServices.size)
            val startedIntent = startedServices.single()
            assertTrue(
                "Intent should carry EXTRA_ACP_ALREADY_REDACTED = true",
                startedIntent.getBooleanExtra(AgyntSessionService.EXTRA_ACP_ALREADY_REDACTED, false),
            )
            assertFalse(
                "Intent title extra must be redacted",
                startedIntent.getStringExtra("acp_tool_title").orEmpty().contains("sk-title-secret-1234567890"),
            )
            assertFalse(
                "Intent preview extra must be redacted",
                startedIntent.getStringExtra("acp_command_preview").orEmpty().contains("ghp_1234567890abcdef1234567890abcdef1234"),
            )

            // Deliver intent through AgyntSessionService -> AgyntNotifications.buildOngoingNotification.
            val downstreamRedactions = CopyOnWriteArrayList<String>()
            SecretRedactor.onRedactForTesting = { input -> downstreamRedactions.add(input) }
            val service = Robolectric.buildService(AgyntSessionService::class.java, startedIntent)
                .create()
                .startCommand(0, 1)
                .get()
            val fgNotif = shadowOf(service).lastForegroundNotification
            assertNotNull(fgNotif)
            val bigText = fgNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            assertFalse("Notification text must not leak title secret", bigText.contains("sk-title-secret-1234567890"))
            assertFalse("Notification text must not leak command secret", bigText.contains("ghp_1234567890abcdef1234567890abcdef1234"))
            assertEquals(listOf("Deny", "Always", "Allow once"), fgNotif.actions.orEmpty().map { it.title.toString() })

            assertEquals(
                "AgyntViewModel -> AgyntSessionService.startOrUpdate should redact each field once",
                listOf(secretTitle, secretPreview),
                pipelineRedactedInputs.toList(),
            )
            assertTrue(
                "Downstream AgyntSessionService.onStartCommand -> AgyntNotifications should perform zero extra redactions, saw: $downstreamRedactions",
                downstreamRedactions.isEmpty(),
            )
        } finally {
            store.clear()
        }

        // Direct unredacted callers with default isRedacted = false must still defensively redact secrets once per field.
        val directRedactions = CopyOnWriteArrayList<String>()
        SecretRedactor.onRedactForTesting = { input -> directRedactions.add(input) }
        val directPrompt = InlineAcpPermissionPrompt(
            conversationId = "conv_direct_1",
            requestId = "perm_direct_1",
            sessionLabel = "Direct Caller",
            toolTitle = "Run sk-direct-secret-9999999999",
            commandPreview = "TOKEN=ghp_abcdef1234567890abcdef1234567890abcd ./run.sh",
        )
        val directNotif = AgyntNotifications.buildOngoingNotification(
            context = app,
            title = "Direct Caller",
            subtitle = "Waiting for your approval",
            needsAttention = true,
            inlineAcpPermission = directPrompt,
        )
        val directBigText = directNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertFalse(directBigText.contains("sk-direct-secret-9999999999"))
        assertFalse(directBigText.contains("ghp_abcdef1234567890abcdef1234567890abcd"))
        assertEquals(2, directRedactions.size)
    }
}
