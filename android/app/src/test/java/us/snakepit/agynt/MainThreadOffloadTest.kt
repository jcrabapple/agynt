package us.snakepit.agynt

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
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
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.service.BroadcastAsyncDiagnostics
import us.snakepit.agynt.service.ReminderBootReceiver
import us.snakepit.agynt.service.ReminderReceiver
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.service.UnifiedPushReceiver
import us.snakepit.agynt.service.goAsyncOn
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
        val syncThreads = CopyOnWriteArrayList<Thread>()
        app.onMcpConfigSync = { syncThreads.add(it) }
        app.mcpInitJob.join()
        assertTrue("MCP server should be running after mcpInitJob completes", app.mcpServer.isRunning)
        assertTrue("MCP server port should be non-zero", app.mcpServer.port > 0)
        assertTrue(syncThreads.none { it == mainThread })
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
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).createWidgets(QuickAskWidgetProvider::class.java, R.layout.widget_quick_ask, 1)
        shadowOf(manager).createWidgets(ActiveTasksWidgetProvider::class.java, R.layout.widget_active_tasks, 1)
        // Wait for async onUpdate calls triggered by createWidgets() to settle.
        Thread.sleep(200)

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
        Thread.sleep(200)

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
}
