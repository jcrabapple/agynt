package us.snakepit.agynt

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.ui.AgyntTab
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.widget.AgyntWidgets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class AgyntViewModelConcurrencyTest {

    private lateinit var app: AgyntApp
    private lateinit var mainThread: Thread

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mainThread = Looper.getMainLooper().thread
    }

    @After
    fun tearDown() {
        app.dbHelper.onDbAccess = null
        app.sshKeyVault.onVaultAccess = null
        app.workspaceManager.onFileRead = null
        AgyntWidgets.onRefreshAll = null
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private fun setBootstrapStateReady() {
        val stateField = app.runtimeManager.javaClass.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(app.runtimeManager) as kotlinx.coroutines.flow.MutableStateFlow<BootstrapState>
        flow.value = BootstrapState.Ready(
            agyVersion = "0.1.0-test",
            storage = StorageMetrics(0L, 0L, 0L, 0L, 0L),
            bootstrapElapsedMs = 10L,
        )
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

    @Test
    fun initRunsStoreVaultAndWidgetsOffMainThreadAndDeduplicatesStartupRefreshes() {
        // Pre-set BootstrapState.Ready to reproduce the duplicate cold-start emission path.
        setBootstrapStateReady()

        val dbThreads = CopyOnWriteArrayList<Thread>()
        val vaultThreads = CopyOnWriteArrayList<Thread>()
        val widgetThreads = CopyOnWriteArrayList<Thread>()
        val widgetRefreshCount = AtomicInteger(0)
        val firstRefreshDone = CountDownLatch(1)

        app.dbHelper.onDbAccess = { dbThreads.add(it) }
        app.sshKeyVault.onVaultAccess = { vaultThreads.add(it) }
        AgyntWidgets.onRefreshAll = { thread ->
            widgetThreads.add(thread)
            widgetRefreshCount.incrementAndGet()
            firstRefreshDone.countDown()
        }

        val (_, store) = newViewModel()
        try {
            assertTrue("Expected initial refreshAllData() to complete", firstRefreshDone.await(5, TimeUnit.SECONDS))
            // Give any duplicate startup coroutine time to settle if it were erroneously launched.
            Thread.sleep(250)

            assertTrue("Expected SQLite queries during init", dbThreads.isNotEmpty())
            assertTrue("Expected zero SQLite queries on main thread, saw: $dbThreads", dbThreads.none { it == mainThread })

            assertTrue("Expected SshKeyVault.loadKey() during init", vaultThreads.isNotEmpty())
            assertTrue("Expected zero SshKeyVault calls on main thread, saw: $vaultThreads", vaultThreads.none { it == mainThread })

            assertTrue("Expected AgyntWidgets.refreshAll() off main thread", widgetThreads.none { it == mainThread })
            assertEquals(
                "Expected exactly one deduplicated widget refresh pass on startup",
                1,
                widgetRefreshCount.get(),
            )
        } finally {
            store.clear()
        }
    }

    @Test
    fun selectTabMindDispatchesPermissionRulesAndRoutinesOffMainThread() {
        app.permissionRuleStore.upsertAllowRule(AgyntApp.MCP_RULE_SCOPE, "get_battery")

        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            val dbThreads = CopyOnWriteArrayList<Thread>()
            val tabRefreshLatch = CountDownLatch(1)
            app.dbHelper.onDbAccess = { dbThreads.add(it) }
            AgyntWidgets.onRefreshAll = { tabRefreshLatch.countDown() }

            vm.selectTab(AgyntTab.MIND)

            assertTrue("Expected MIND tab refresh to complete", tabRefreshLatch.await(5, TimeUnit.SECONDS))
            // Wait briefly for permission rules coroutine to finish as well
            val deadline = System.currentTimeMillis() + 3_000L
            while (vm.permissionRules.value.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }

            assertTrue("Expected permission rules to be loaded", vm.permissionRules.value.any { it.toolName == "get_battery" })
            assertTrue("Expected SQLite queries on MIND tab switch", dbThreads.isNotEmpty())
            assertTrue("Expected zero SQLite queries on main thread, saw: $dbThreads", dbThreads.none { it == mainThread })
        } finally {
            store.clear()
        }
    }

    @Test
    fun readMemoryFileExecutesOffMainThreadAndReturnsContent() = runBlocking {
        app.mcpInitJob.join()
        app.workspaceManager.writeFile("notes/async-test.md", "# Hello Async Memory")

        val readThreads = CopyOnWriteArrayList<Thread>()
        app.workspaceManager.onFileRead = { readThreads.add(it) }

        val (vm, store) = newViewModel()
        try {
            val content = vm.readMemoryFile("notes/async-test.md")
            assertEquals("# Hello Async Memory", content)
            assertEquals(1, readThreads.size)
            assertTrue(
                "Expected workspaceManager.readFile() off main thread, saw: $readThreads",
                readThreads.none { it == mainThread },
            )
        } finally {
            store.clear()
        }
    }
}
