package us.snakepit.agynt

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.StrictMode
import android.os.strictmode.Violation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBroadcastPendingResult
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.service.BroadcastAsyncDiagnostics
import us.snakepit.agynt.service.ReminderBootReceiver
import us.snakepit.agynt.service.ReminderReceiver
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.service.UnifiedPushReceiver
import us.snakepit.agynt.service.goAsyncOn
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.LaunchScreen
import us.snakepit.agynt.widget.ActiveTasksWidgetProvider
import us.snakepit.agynt.widget.AgyntWidgets
import us.snakepit.agynt.widget.QuickAskWidgetProvider
import us.snakepit.agynt.widget.QuotaGaugeWidgetProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class MainThreadOffloadTest {

    private lateinit var app: AgyntApp
    private lateinit var mainThread: Thread

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mainThread = Looper.getMainLooper().thread
        UnifiedPushReceiver.resetDedupeCacheForTesting(app)
        BroadcastAsyncDiagnostics.logger = null
    }

    @After
    fun tearDown() {
        app.dbHelper.onDbAccess = null
        app.sshKeyVault.onVaultAccess = null
        app.workspaceManager.onFileRead = null
        app.onMcpConfigSync = null
        app.onInboxChanged = null
        AgyntApp.testOnDbAccessHook = null
        AgyntApp.testOnPreferencesInitHook = null
        AgyntApp.testOnStartupStepHook = null
        AgyntApp.testStartupDispatcher = null
        AgyQuotaParser.testOnParseHook = null
        AgyntWidgets.onRefreshAll = null
        BroadcastAsyncDiagnostics.logger = null
        UnifiedPushReceiver.resetDedupeCacheForTesting(app)
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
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

    @Test
    fun appOnCreateOffloadsMcpInitAndDoesNotBlockMainThread() = runBlocking {
        // AgyntApp.onCreate() already ran on mainThread during Robolectric setup.
        // Verify mcpInitJob was scheduled on appScope and completes cleanly.
        assertNotNull(app.mcpInitJob)
        assertNotNull(app.startupInitJob)
        val syncThreads = CopyOnWriteArrayList<Thread>()
        app.onMcpConfigSync = { syncThreads.add(it) }
        app.mcpInitJob.join()
        assertTrue("MCP server should be running after mcpInitJob completes", app.mcpServer.isRunning)
        assertTrue("MCP server port should be non-zero", app.mcpServer.port > 0)
        assertTrue(syncThreads.none { it == mainThread })
    }

    @Test
    fun appOnCreatePerformsZeroMainThreadDbPrefsOrIpcAndOffloadsStartupInit() = runBlocking {
        val dbThreads = CopyOnWriteArrayList<Thread>()
        val prefsThreads = CopyOnWriteArrayList<Thread>()
        val stepThreads = CopyOnWriteArrayList<Pair<String, Thread>>()

        AgyntApp.testOnDbAccessHook = { dbThreads.add(it) }
        AgyntApp.testOnPreferencesInitHook = { prefsThreads.add(it) }
        AgyntApp.testOnStartupStepHook = { step, thread -> stepThreads.add(step to thread) }

        val freshApp = AgyntApp()
        try {
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, app.baseContext)

            freshApp.onCreate()

            // Immediately after onCreate() returns on mainThread, zero synchronous DB or SharedPreferences IO ran on mainThread.
            assertTrue(
                "Expected zero SQLite access on main thread during AgyntApp.onCreate(), saw: $dbThreads",
                dbThreads.none { it == mainThread },
            )
            assertTrue(
                "Expected zero AgyntPreferences initialization on main thread during AgyntApp.onCreate(), saw: $prefsThreads",
                prefsThreads.none { it == mainThread },
            )
            assertTrue(
                "Expected zero startup steps on main thread during AgyntApp.onCreate(), saw: $stepThreads",
                stepThreads.none { it.second == mainThread },
            )
            assertNotNull("Expected StrictMode ThreadPolicy to be configured", StrictMode.getThreadPolicy())

            freshApp.mcpInitJob.join()
            freshApp.startupInitJob.join()

            assertTrue("Expected SQLite access in background startup init", dbThreads.isNotEmpty())
            assertTrue("Expected zero SQLite access on main thread overall, saw: $dbThreads", dbThreads.none { it == mainThread })
            assertTrue("Expected AgyntPreferences warm-up in background", prefsThreads.isNotEmpty())
            assertTrue("Expected zero AgyntPreferences init on main thread overall, saw: $prefsThreads", prefsThreads.none { it == mainThread })

            val recordedSteps = stepThreads.map { it.first }.toSet()
            assertTrue("Expected preferences step, got $recordedSteps", AgyntApp.STEP_PREFERENCES in recordedSteps)
            assertTrue("Expected personas step, got $recordedSteps", AgyntApp.STEP_PERSONAS in recordedSteps)
            assertTrue("Expected unified_push step, got $recordedSteps", AgyntApp.STEP_UNIFIED_PUSH in recordedSteps)
            assertTrue("Expected ntfy_sync step, got $recordedSteps", AgyntApp.STEP_NTFY_SYNC in recordedSteps)
            assertTrue("Expected reschedule_all step, got $recordedSteps", AgyntApp.STEP_RESCHEDULE_ALL in recordedSteps)
            assertTrue(
                "Expected all background startup steps off main thread, saw: $stepThreads",
                stepThreads.none { it.second == mainThread },
            )
            assertTrue("Expected built-in personas seeded", freshApp.personaStore.listPersonas().isNotEmpty())
            assertNotNull("Expected activePersonaToolGroups populated", freshApp.activePersonaToolGroups)
        } finally {
            if (freshApp.mcpServer.isRunning) {
                freshApp.mcpServer.stop()
            }
            freshApp.appScope.cancel()
        }
    }

    @Test
    fun quickAskWidgetOnUpdateUsesGoAsyncAndRunsSqliteOffMainThread() {
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).createWidgets(QuickAskWidgetProvider::class.java, R.layout.widget_quick_ask, 1)

        val dbThreads = CopyOnWriteArrayList<Thread>()
        app.dbHelper.onDbAccess = { dbThreads.add(it) }

        val provider = QuickAskWidgetProvider()
        attachPendingResult(provider)
        provider.onUpdate(app, manager, intArrayOf(1))

        awaitPendingResultFinished(provider)
        assertTrue("Expected widget update to query SQLite", dbThreads.isNotEmpty())
        assertTrue(
            "Expected zero SQLite queries on main thread, saw: $dbThreads",
            dbThreads.none { it == mainThread },
        )
    }

    @Test
    fun activeTasksWidgetOnUpdateUsesGoAsyncAndRunsSqliteOffMainThread() {
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).createWidgets(ActiveTasksWidgetProvider::class.java, R.layout.widget_active_tasks, 1)

        val dbThreads = CopyOnWriteArrayList<Thread>()
        app.dbHelper.onDbAccess = { dbThreads.add(it) }

        val provider = ActiveTasksWidgetProvider()
        attachPendingResult(provider)
        provider.onUpdate(app, manager, intArrayOf(1))

        awaitPendingResultFinished(provider)
        assertTrue("Expected widget update to query SQLite", dbThreads.isNotEmpty())
        assertTrue(
            "Expected zero SQLite queries on main thread, saw: $dbThreads",
            dbThreads.none { it == mainThread },
        )
    }

    @Test
    fun quotaGaugeWidgetOnUpdateUsesGoAsync() {
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).createWidgets(QuotaGaugeWidgetProvider::class.java, R.layout.widget_quota_gauge, 1)

        val provider = QuotaGaugeWidgetProvider()
        attachPendingResult(provider)
        provider.onUpdate(app, manager, intArrayOf(1))

        awaitPendingResultFinished(provider)
    }

    @Test
    fun widgetsRefreshAllFetchesSnapshotOnceForBothWidgets() {
        runBlocking { app.mcpInitJob.join() }
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).createWidgets(QuickAskWidgetProvider::class.java, R.layout.widget_quick_ask, 1)
        shadowOf(manager).createWidgets(ActiveTasksWidgetProvider::class.java, R.layout.widget_active_tasks, 1)
        // Wait for async onUpdate calls triggered by createWidgets() to settle.
        runBlocking { app.appScope.coroutineContext[Job]?.children?.toList()?.joinAll() }

        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv_widget",
                workspacePath = "/root/agynt",
                title = "Widget Test",
                updatedAt = "2026-12-29T01:00:00Z",
                createdAt = "2026-12-29T01:00:00Z",
            ),
        )

        val dbReads = AtomicInteger(0)
        app.dbHelper.onDbAccess = { dbReads.incrementAndGet() }

        AgyntWidgets.refreshAll(app)

        // One getWidgetSummary() + one unreadCount() shared between QuickAsk and ActiveTasks
        assertEquals(2, dbReads.get())
    }

    @Test
    fun widgetsRefreshAllSkipsUnreadCountWhenOnlyActiveTasksInstalled() {
        runBlocking { app.mcpInitJob.join() }
        val manager = AppWidgetManager.getInstance(app)
        // Zero widgets installed -> zero DB reads
        val zeroReads = AtomicInteger(0)
        app.dbHelper.onDbAccess = { zeroReads.incrementAndGet() }
        AgyntWidgets.refreshAll(app)
        assertEquals(0, zeroReads.get())

        // Install only ActiveTasksWidgetProvider
        app.dbHelper.onDbAccess = null
        shadowOf(manager).createWidgets(ActiveTasksWidgetProvider::class.java, R.layout.widget_active_tasks, 1)
        runBlocking { app.appScope.coroutineContext[Job]?.children?.toList()?.joinAll() }

        app.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = "conv_active_only",
                workspacePath = "/root/agynt",
                title = "Active Only",
                status = "streaming",
                updatedAt = "2026-12-29T01:00:00Z",
                createdAt = "2026-12-29T01:00:00Z",
            ),
        )

        val dbReads = AtomicInteger(0)
        app.dbHelper.onDbAccess = { dbReads.incrementAndGet() }

        AgyntWidgets.refreshAll(app)

        // Only one ConversationStore.getWidgetSummary() read; routineStore.unreadCount() is skipped.
        assertEquals(1, dbReads.get())
    }

    @Test
    fun unifiedPushReceiverMessageUsesGoAsyncAndRunsOffMainThread() {
        val dbThreads = CopyOnWriteArrayList<Thread>()
        val widgetThreads = CopyOnWriteArrayList<Thread>()
        val inboxChangedLatch = CountDownLatch(1)
        app.dbHelper.onDbAccess = { dbThreads.add(it) }
        AgyntWidgets.onRefreshAll = { widgetThreads.add(it) }
        app.onInboxChanged = { inboxChangedLatch.countDown() }

        val token = app.preferences.getOrCreateUpToken()
        app.preferences.setUpPendingRegistration(UnifiedPushManager.NTFY_PACKAGE)
        val receiver = UnifiedPushReceiver()
        attachPendingResult(receiver)
        val intent = Intent(UnifiedPushReceiver.ACTION_MESSAGE).apply {
            putExtra(UnifiedPushReceiver.EXTRA_TOKEN, token)
            putExtra(UnifiedPushReceiver.EXTRA_MESSAGE, """{"title":"Build Done","message":"CI green"}""")
        }
        receiver.onReceive(app, intent)

        awaitPendingResultFinished(receiver)
        assertTrue(inboxChangedLatch.await(5, TimeUnit.SECONDS))
        assertTrue("Expected SQLite insert on background thread", dbThreads.isNotEmpty())
        assertTrue("Expected zero SQLite calls on main thread", dbThreads.none { it == mainThread })
        assertTrue("Expected widget refresh off main thread", widgetThreads.isNotEmpty() && widgetThreads.none { it == mainThread })

        app.dbHelper.onDbAccess = null
        val items = app.routineStore.listInboxItems(limit = 10)
        assertTrue(items.any { it.source == InboxItemRecord.SOURCE_PUSH_HOOK && it.title == "Build Done" })
    }

    @Test
    fun reminderReceiverUsesGoAsyncAndRunsOffMainThread() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val created = app.reminderStore.createReminder(
            title = "Standup",
            notes = "Daily sync",
            triggerAtMs = System.currentTimeMillis() + 60_000L,
        )

        val dbThreads = CopyOnWriteArrayList<Thread>()
        app.dbHelper.onDbAccess = { dbThreads.add(it) }

        val receiver = ReminderReceiver()
        attachPendingResult(receiver)
        val intent = Intent(ReminderReceiver.ACTION_FIRE).apply {
            putExtra(ReminderReceiver.EXTRA_REMINDER_ID, created.reminderId)
        }
        receiver.onReceive(app, intent)

        awaitPendingResultFinished(receiver)
        assertTrue("Expected SQLite reads/writes off main thread", dbThreads.isNotEmpty())
        assertTrue("Expected zero SQLite calls on main thread", dbThreads.none { it == mainThread })

        app.dbHelper.onDbAccess = null
        val updated = app.reminderStore.getReminder(created.reminderId)
        assertNotNull(updated)
        assertTrue("Expected reminder to be marked fired", updated!!.fired)
    }

    @Test
    fun reminderBootReceiverUsesGoAsyncAndRunsOffMainThread() {
        app.reminderStore.createReminder(
            title = "Future reminder",
            notes = "",
            triggerAtMs = System.currentTimeMillis() + 300_000L,
        )

        val dbThreads = CopyOnWriteArrayList<Thread>()
        app.dbHelper.onDbAccess = { dbThreads.add(it) }

        val receiver = ReminderBootReceiver()
        attachPendingResult(receiver)
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        awaitPendingResultFinished(receiver)
        assertTrue("Expected boot rescheduler to query SQLite off main thread", dbThreads.isNotEmpty())
        assertTrue("Expected zero SQLite calls on main thread", dbThreads.none { it == mainThread })
    }

    @Test
    fun goAsyncOnAlwaysFinishesPendingResultWhenBlockThrows() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ranThread = CopyOnWriteArrayList<Thread>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                goAsyncOn(scope) {
                    ranThread.add(Thread.currentThread())
                    throw IllegalStateException("boom")
                }
            }
        }
        attachPendingResult(receiver)
        receiver.onReceive(app, Intent("test.THROW"))
        awaitPendingResultFinished(receiver)
        assertEquals(1, ranThread.size)
        assertNotEquals(mainThread, ranThread.first())
    }

    @Test
    fun goAsyncOnTimesOutHangingBlockAndLogsDiagnostic() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logs = CopyOnWriteArrayList<String>()
        BroadcastAsyncDiagnostics.logger = { tag, msg, _ -> logs.add("$tag: $msg") }
        val neverCompletes = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                goAsyncOn(scope, timeoutMs = 100L) {
                    neverCompletes.await()
                }
            }
        }
        attachPendingResult(receiver)
        receiver.onReceive(app, Intent("test.HANG"))
        awaitPendingResultFinished(receiver)
        assertTrue("Expected timeout warning in logs, got: $logs", logs.any { it.contains("timed out", ignoreCase = true) })
    }

    @Test
    fun goAsyncOnFinishesPendingResultEvenWhenOnFinallyThrows() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logs = CopyOnWriteArrayList<String>()
        BroadcastAsyncDiagnostics.logger = { tag, msg, _ -> logs.add("$tag: $msg") }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                goAsyncOn(scope, onFinally = { throw IllegalStateException("cleanup boom") }) {
                    // no-op
                }
            }
        }
        attachPendingResult(receiver)
        receiver.onReceive(app, Intent("test.FINALLY_THROW"))
        awaitPendingResultFinished(receiver)
        assertTrue("Expected onFinally warning in logs, got: $logs", logs.any { it.contains("onFinally failed", ignoreCase = true) })
    }

    private fun seedPopulatedPrefsOnDisk(
        context: Context,
        themePreset: AgyntThemePreset = AgyntThemePreset.WARM_DAYLIGHT,
        personalizationCompleted: Boolean = true,
        quotaJson: String = SAMPLE_QUOTA_JSON,
        quotaFetchedAt: String = "2027-01-01T00:00:00Z",
    ) {
        context.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("theme_preset", themePreset.storageValue)
            .putBoolean("has_completed_personalization", personalizationCompleted)
            .putString("cached_quota_json", quotaJson)
            .putString("cached_quota_fetched_at", quotaFetchedAt)
            .putFloat("voice_speed", 1.35f)
            .commit()
    }

    private fun createFreshColdApp(): AgyntApp {
        val freshApp = AgyntApp()
        val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        attachMethod.invoke(freshApp, app.baseContext)
        return freshApp
    }

    private fun waitUntilOnMain(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out after ${timeoutMs}ms waiting for condition", predicate())
    }

    @Test
    fun coldStartViewModelConstructionPerformsZeroMainThreadPrefsDbOrQuotaParse() = runBlocking {
        seedPopulatedPrefsOnDisk(app.baseContext)

        val dbThreads = CopyOnWriteArrayList<Thread>()
        val prefsThreads = CopyOnWriteArrayList<Thread>()
        val quotaParseThreads = CopyOnWriteArrayList<Thread>()

        AgyntApp.testOnDbAccessHook = { dbThreads.add(it) }
        AgyntApp.testOnPreferencesInitHook = { prefsThreads.add(it) }
        AgyQuotaParser.testOnParseHook = { quotaParseThreads.add(it) }

        assertEquals("Test must run on main thread", mainThread, Thread.currentThread())

        val freshApp = createFreshColdApp()
        val store = ViewModelStore()
        try {
            freshApp.onCreate()
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(freshApp, ioDispatcher = Dispatchers.IO) as T
            }
            val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]

            // Immediately after AgyntApp.onCreate() + AgyntViewModel construction on mainThread:
            assertTrue(
                "Expected zero SharedPreferences disk reads on main thread, saw: $prefsThreads",
                prefsThreads.none { it == mainThread },
            )
            assertTrue(
                "Expected zero SQLite queries on main thread, saw: $dbThreads",
                dbThreads.none { it == mainThread },
            )
            assertTrue(
                "Expected zero AgyQuotaParser.parse calls on main thread, saw: $quotaParseThreads",
                quotaParseThreads.none { it == mainThread },
            )

            freshApp.startupInitJob.join()
            freshApp.mcpInitJob.join()
            waitUntilOnMain { vm.isPreferencesLoaded.value && vm.quotaSnapshot.value != null }

            assertTrue("Expected SharedPreferences hydration on background thread", prefsThreads.isNotEmpty())
            assertTrue(
                "Expected zero SharedPreferences disk reads on main thread overall, saw: $prefsThreads",
                prefsThreads.none { it == mainThread },
            )
            assertTrue(
                "Expected zero SQLite queries on main thread overall, saw: $dbThreads",
                dbThreads.none { it == mainThread },
            )
            assertTrue("Expected quota JSON parsing on background dispatcher", quotaParseThreads.isNotEmpty())
            assertTrue(
                "Expected zero AgyQuotaParser.parse calls on main thread overall, saw: $quotaParseThreads",
                quotaParseThreads.none { it == mainThread },
            )

            assertEquals(AgyntThemePreset.WARM_DAYLIGHT, vm.themePreset.value)
            assertTrue(vm.hasCompletedPersonalization.value)
            assertNotNull(vm.quotaSnapshot.value?.geminiFiveHour)
        } finally {
            store.clear()
            if (freshApp.isMcpServerInitialized && freshApp.mcpServer.isRunning) {
                freshApp.mcpServer.stop()
            }
            freshApp.appScope.cancel()
        }
    }

    @Test
    fun viewModelConstructionDoesNotInitializeDeferredColdServices() {
        seedPopulatedPrefsOnDisk(app.baseContext)
        val pausedStartup = StandardTestDispatcher()
        val pausedIo = StandardTestDispatcher()
        AgyntApp.testStartupDispatcher = pausedStartup

        val freshApp = createFreshColdApp()
        val store = ViewModelStore()
        try {
            freshApp.onCreate()
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(freshApp, ioDispatcher = pausedIo) as T
            }
            val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]

            assertFalse("AgyntViewModel must not initialize mcpServer on construction", freshApp.isMcpServerInitialized)
            assertFalse("AgyntViewModel must not initialize workspaceBackupManager on construction", freshApp.isWorkspaceBackupManagerInitialized)
            assertFalse("AgyntViewModel must not initialize sshKeyVault on construction", freshApp.isSshKeyVaultInitialized)
            assertFalse("AgyntViewModel must not initialize mcpSecretVault on construction", freshApp.isMcpSecretVaultInitialized)
            assertFalse("AgyntViewModel must not initialize ntfyPushSubscriber on construction", freshApp.isNtfyPushSubscriberInitialized)
            assertFalse("AgyntViewModel must not initialize actionGuardBroker on construction", freshApp.isActionGuardBrokerInitialized)
            assertFalse("AgyntViewModel must not initialize authFlow on construction", freshApp.isAuthFlowInitialized)
            assertFalse("Preferences must not hydrate synchronously during ViewModel construction", vm.isPreferencesLoaded.value)
            assertTrue("Splash must stay on screen while preferences are not loaded", vm.keepSplashOnScreen.value)
        } finally {
            store.clear()
            freshApp.appScope.cancel()
        }
    }

    @Test
    fun returningUserKeepsSplashUntilPreferencesHydrateThenEntersShellWithSavedThemeAndNoOnboardingFlicker() = runBlocking {
        seedPopulatedPrefsOnDisk(
            context = app.baseContext,
            themePreset = AgyntThemePreset.WARM_DAYLIGHT,
            personalizationCompleted = true,
        )
        val pausedStartup = StandardTestDispatcher()
        val pausedIo = StandardTestDispatcher()
        AgyntApp.testStartupDispatcher = pausedStartup

        val freshApp = createFreshColdApp()
        val store = ViewModelStore()
        try {
            freshApp.onCreate()
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(freshApp, ioDispatcher = pausedIo) as T
            }
            val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]

            // Let initializeOnLaunch settle on IO, then simulate runtime Ready before preferences hydrate.
            shadowOf(Looper.getMainLooper()).idle()
            val stateField = freshApp.runtimeManager::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(freshApp.runtimeManager) as kotlinx.coroutines.flow.MutableStateFlow<BootstrapState>
            stateFlow.value = BootstrapState.Ready(agyVersion = "1.8.0", storage = null, bootstrapElapsedMs = 50L)
            shadowOf(Looper.getMainLooper()).idle()

            // Before preferences finish hydrating: stay on SPLASH, never ONBOARDING.
            assertFalse(vm.isPreferencesLoaded.value)
            assertEquals(LaunchScreen.SPLASH, vm.launchScreen.value)
            assertTrue(vm.keepSplashOnScreen.value)

            // Hydrate preferences on IO thread (simulating startupInitJob).
            withContext(Dispatchers.IO) {
                freshApp.preferences.hydrate()
            }
            waitUntilOnMain { vm.isPreferencesLoaded.value && vm.launchScreen.value == LaunchScreen.SHELL }

            assertEquals(AgyntThemePreset.WARM_DAYLIGHT, vm.themePreset.value)
            assertTrue(vm.hasCompletedPersonalization.value)
            assertEquals(LaunchScreen.SHELL, vm.launchScreen.value)
            assertFalse(vm.keepSplashOnScreen.value)
        } finally {
            store.clear()
            freshApp.appScope.cancel()
        }
    }

    @Test
    fun preferencesProtectEarlyWritesBeforeHydrationAndAutoHydrateOffMainThread() = runBlocking {
        seedPopulatedPrefsOnDisk(
            context = app.baseContext,
            themePreset = AgyntThemePreset.WARM_DAYLIGHT,
            personalizationCompleted = true,
        )

        val diskOpenThreads = CopyOnWriteArrayList<Thread>()
        val prefs = AgyntPreferences(app.baseContext) { diskOpenThreads.add(it) }

        // Constructor does not touch disk.
        assertFalse(prefs.isLoaded.value)
        assertTrue(diskOpenThreads.isEmpty())

        // Early write on main thread before hydrate() updates in-memory state without opening disk.
        prefs.setKeepaliveEnabled(false)
        prefs.setIdleTimeoutMinutes(42)
        assertFalse(prefs.keepaliveEnabled.value)
        assertEquals(42, prefs.idleTimeoutMinutes.value)
        assertTrue("Early main-thread writes must not open SharedPreferences on main thread", diskOpenThreads.isEmpty())

        // Hydrating on IO loads untouched keys from disk while preserving early writes and flushing them.
        withContext(Dispatchers.IO) {
            prefs.hydrate()
        }
        assertTrue(prefs.isLoaded.value)
        assertEquals(1, diskOpenThreads.size)
        assertNotEquals(mainThread, diskOpenThreads.first())
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT, prefs.themePreset.value)
        assertTrue(prefs.hasCompletedPersonalization.value)
        assertFalse("Early keepalive write must not be overwritten by stale disk value", prefs.keepaliveEnabled.value)
        assertEquals("Early idle timeout write must not be overwritten by stale disk value", 42, prefs.idleTimeoutMinutes.value)

        // Calling hydrate() again is an idempotent no-op.
        withContext(Dispatchers.IO) {
            prefs.hydrate()
        }
        assertEquals(1, diskOpenThreads.size)

        // A fresh instance read off the main thread auto-hydrates and observes flushed early writes.
        val backgroundDiskOpenThreads = CopyOnWriteArrayList<Thread>()
        val bgPrefs = AgyntPreferences(app.baseContext) { backgroundDiskOpenThreads.add(it) }
        val (bgKeepalive, bgIdle, bgTheme) = withContext(Dispatchers.IO) {
            Triple(
                bgPrefs.keepaliveEnabled.value,
                bgPrefs.idleTimeoutMinutes.value,
                bgPrefs.themePreset.value,
            )
        }
        assertTrue(bgPrefs.isLoaded.value)
        assertEquals(1, backgroundDiskOpenThreads.size)
        assertNotEquals(mainThread, backgroundDiskOpenThreads.first())
        assertFalse(bgKeepalive)
        assertEquals(42, bgIdle)
        assertEquals(AgyntThemePreset.WARM_DAYLIGHT, bgTheme)
    }

    @Test
    fun benchmarkColdStartViewModelConstructionAndStrictMode() = runBlocking {
        seedPopulatedPrefsOnDisk(app.baseContext)

        val violations = CopyOnWriteArrayList<Violation>()
        val prevPolicy = StrictMode.getThreadPolicy()
        val mainPrefsOpens = AtomicInteger(0)
        val mainDbAccesses = AtomicInteger(0)
        val mainQuotaParses = AtomicInteger(0)

        AgyntApp.testOnPreferencesInitHook = { if (it == mainThread) mainPrefsOpens.incrementAndGet() }
        AgyntApp.testOnDbAccessHook = { if (it == mainThread) mainDbAccesses.incrementAndGet() }
        AgyQuotaParser.testOnParseHook = { if (it == mainThread) mainQuotaParses.incrementAndGet() }

        try {
            val durationsMs = mutableListOf<Double>()
            val totalRuns = 6 // 1 warmup + 5 measured runs
            for (run in 0 until totalRuns) {
                val freshApp = createFreshColdApp()
                val store = ViewModelStore()
                try {
                    freshApp.onCreate()
                    // Re-apply listener policy after AgyntApp.onCreate()'s penaltyLog() policy so we capture violations.
                    StrictMode.setThreadPolicy(
                        StrictMode.ThreadPolicy.Builder()
                            .detectDiskReads()
                            .detectDiskWrites()
                            .detectNetwork()
                            .penaltyListener(Runnable::run) { violation -> violations.add(violation) }
                            .build(),
                    )
                    val factory = object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            AgyntViewModel(freshApp, ioDispatcher = Dispatchers.IO) as T
                    }
                    val t0 = System.nanoTime()
                    ViewModelProvider(store, factory)[AgyntViewModel::class.java]
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                    if (run > 0) {
                        durationsMs.add(elapsedMs)
                    }
                    freshApp.startupInitJob.join()
                    freshApp.mcpInitJob.join()
                } finally {
                    store.clear()
                    if (freshApp.isMcpServerInitialized && freshApp.mcpServer.isRunning) {
                        freshApp.mcpServer.stop()
                    }
                    freshApp.appScope.cancel()
                }
            }
            val sorted = durationsMs.sorted()
            val medianMs = sorted[sorted.size / 2]
            println(
                "COLD_START_BENCH runs=${durationsMs.size} median_ms=${"%.2f".format(medianMs)} " +
                    "min_ms=${"%.2f".format(sorted.first())} max_ms=${"%.2f".format(sorted.last())} " +
                    "strict_mode_violations=${violations.size} " +
                    "main_prefs_opens=${mainPrefsOpens.get()} main_db_accesses=${mainDbAccesses.get()} " +
                    "main_quota_parses=${mainQuotaParses.get()}",
            )
            assertEquals("Expected zero StrictMode violations during cold ViewModel construction", 0, violations.size)
            assertEquals("Expected zero main-thread SharedPreferences opens", 0, mainPrefsOpens.get())
            assertEquals("Expected zero main-thread SQLite accesses", 0, mainDbAccesses.get())
            assertEquals("Expected zero main-thread quota JSON parses", 0, mainQuotaParses.get())
        } finally {
            StrictMode.setThreadPolicy(prevPolicy)
        }
    }

    companion object {
        private const val SAMPLE_QUOTA_JSON = """
            {
              "command": {
                "data": {
                  "groups": [
                    {
                      "name": "Gemini",
                      "buckets": [
                        {"id": "gemini-5h", "name": "Gemini 5h", "window": "5h", "remaining_percent": 82.0, "reset_time": "2027-01-01T05:00:00Z"},
                        {"id": "gemini-weekly", "name": "Gemini Weekly", "window": "weekly", "remaining_percent": 91.0, "reset_time": "2027-01-07T00:00:00Z"}
                      ]
                    }
                  ]
                }
              }
            }
        """
    }
}
