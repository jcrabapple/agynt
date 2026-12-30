package us.snakepit.agynt

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.ssh.SshAuthConfig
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

        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }

        val (vm, store) = newViewModel()
        try {
            assertTrue("Expected initial refreshAllData() to complete", initDone.await(5, TimeUnit.SECONDS))
            withTimeout(5_000L) {
                vm.projectMemoryBrief.first { it.includedFiles.isNotEmpty() }
            }

            val readThreads = CopyOnWriteArrayList<Thread>()
            app.workspaceManager.onFileRead = { readThreads.add(it) }

            val content = vm.readMemoryFile("notes/async-test.md")
            assertEquals("# Hello Async Memory", content)
            assertTrue(
                "Expected workspaceManager.readFile() to be invoked, saw: $readThreads",
                readThreads.isNotEmpty(),
            )
            assertTrue(
                "Expected workspaceManager.readFile() off main thread, saw: $readThreads",
                readThreads.none { it == mainThread },
            )
        } finally {
            store.clear()
        }
    }

    @Test
    fun renamePinAndDeleteConversationSkipVaultAndMemoryWalkAndRefreshWidgetsOnce() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue("Expected initial refreshAllData to finish", initDone.await(5, TimeUnit.SECONDS))

            app.conversationStore.upsertConversation(
                us.snakepit.agynt.data.ConversationRecord(
                    conversationId = "conv_focused_1",
                    mode = us.snakepit.agynt.data.ConversationRecord.MODE_PROJECT_SSH,
                    workspacePath = "~/repo",
                    title = "Initial Title",
                    updatedAt = "2026-12-29T05:00:00Z",
                    createdAt = "2026-12-29T05:00:00Z",
                ),
            )

            val vaultCalls = AtomicInteger(0)
            val fileReadCalls = AtomicInteger(0)
            val widgetCalls = AtomicInteger(0)
            var actionLatch = CountDownLatch(1)

            app.sshKeyVault.onVaultAccess = { vaultCalls.incrementAndGet() }
            app.workspaceManager.onFileRead = { fileReadCalls.incrementAndGet() }
            AgyntWidgets.onRefreshAll = {
                widgetCalls.incrementAndGet()
                actionLatch.countDown()
            }

            // 1. Rename
            vm.renameConversation("conv_focused_1", "Renamed Chat")
            assertTrue("Expected rename widget refresh", actionLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertEquals("Renamed Chat", vm.conversations.value.first { it.conversationId == "conv_focused_1" }.title)
            assertEquals("Renamed Chat", vm.projectConversations.value.first { it.conversationId == "conv_focused_1" }.title)
            assertEquals(1, widgetCalls.get())
            assertEquals(0, vaultCalls.get())
            assertEquals(0, fileReadCalls.get())

            // 2. Pin
            actionLatch = CountDownLatch(1)
            vm.togglePinConversation("conv_focused_1", true)
            assertTrue("Expected pin widget refresh", actionLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertTrue(vm.conversations.value.first { it.conversationId == "conv_focused_1" }.isPinned)
            assertEquals(2, widgetCalls.get())
            assertEquals(0, vaultCalls.get())
            assertEquals(0, fileReadCalls.get())

            // 3. Delete
            actionLatch = CountDownLatch(1)
            vm.deleteConversation("conv_focused_1")
            assertTrue("Expected delete widget refresh", actionLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertTrue(vm.conversations.value.none { it.conversationId == "conv_focused_1" })
            assertTrue(vm.projectConversations.value.none { it.conversationId == "conv_focused_1" })
            assertEquals(3, widgetCalls.get())
            assertEquals(0, vaultCalls.get())
            assertEquals(0, fileReadCalls.get())
        } finally {
            store.clear()
        }
    }

    private class TeardownTrackingTransport(
        private val sessionId: String,
        private val disconnectLatch: CountDownLatch,
    ) : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incomingFrames = MutableSharedFlow<JsonObject>(replay = 0, extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames.asSharedFlow()

        private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderrTail.asStateFlow()

        @Volatile
        var disconnectStarted = false

        @Volatile
        var disconnectCompleted = false

        @Volatile
        var disconnectCancelled = false

        @Volatile
        var closeRpcSent = false

        override suspend fun connect() {
            if (_state.value is TransportState.Connected) return
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            val id = frame["id"] ?: return
            val method = frame["method"]?.jsonPrimitive?.content ?: return
            when (method) {
                "initialize" -> _incomingFrames.emit(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put(
                            "result",
                            buildJsonObject {
                                put("protocolVersion", 1)
                                put("agentInfo", buildJsonObject { put("name", "fake"); put("version", "1.0") })
                            },
                        )
                    },
                )
                "session/new" -> _incomingFrames.emit(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put(
                            "result",
                            buildJsonObject {
                                put("sessionId", sessionId)
                                put("configOptions", buildJsonArray {})
                            },
                        )
                    },
                )
                "session/close" -> {
                    closeRpcSent = true
                    _incomingFrames.emit(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", buildJsonObject {})
                        },
                    )
                }
            }
        }

        override suspend fun disconnect(graceful: Boolean) {
            disconnectStarted = true
            try {
                // Simulate async socket/process teardown that would be aborted if launched on viewModelScope.
                delay(60)
                disconnectCompleted = true
                _state.value = TransportState.Disconnected
            } catch (c: CancellationException) {
                disconnectCancelled = true
                throw c
            } finally {
                disconnectLatch.countDown()
            }
        }
    }

    @Test
    fun onClearedDisconnectsLocalRemoteAndCloudTransportsOffViewModelScopeWithoutCancellation() = runBlocking {
        val disconnectLatch = CountDownLatch(3)
        val localTransport = TeardownTrackingTransport("local_sid", disconnectLatch)
        val remoteTransport = TeardownTrackingTransport("remote_sid", disconnectLatch)
        val cloudTransport = TeardownTrackingTransport("cloud_sid", disconnectLatch)

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AgyntViewModel(
                application = app,
                ioDispatcher = Dispatchers.IO,
                localTransportFactory = { _, _ -> localTransport },
                remoteTransportFactory = { _, _, _ -> remoteTransport },
                cloudTransportFactory = { _, _ -> cloudTransport },
            ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]

        val dummyHost = RemoteHostRecord(
            hostId = "host_teardown",
            label = "Test Host",
            hostname = "127.0.0.1",
            port = 22,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            createdAt = "2026-12-29T00:00:00Z",
        )

        localTransport.connect()
        val localCtrl = vm.localControllerForTesting()
        localCtrl.initialize(timeoutMs = 5_000L)
        localCtrl.newSession("/root/agynt", timeoutMs = 5_000L)

        remoteTransport.connect()
        val remoteCtrl = vm.ensureRemoteController(
            conversationId = "conv_remote_teardown",
            host = dummyHost,
            auth = SshAuthConfig.TailscaleSsh,
            workspace = "~/repo",
            cachedSid = null,
        )
        remoteCtrl.initialize(timeoutMs = 5_000L)
        remoteCtrl.newSession("~/repo", timeoutMs = 5_000L)

        cloudTransport.connect()
        val cloudCtrl = vm.ensureCloudController(
            conversationId = "conv_cloud_teardown",
            projectName = "proj",
            agyVersion = "1.6.5",
            cachedSid = null,
        )
        cloudCtrl.initialize(timeoutMs = 5_000L)
        cloudCtrl.newSession("proj", timeoutMs = 5_000L)

        // Trigger ViewModel.onCleared(), which cancels viewModelScope immediately after launching teardown.
        store.clear()

        assertTrue(
            "Expected all three transports to complete disconnect() after onCleared()",
            disconnectLatch.await(5, TimeUnit.SECONDS),
        )
        assertTrue("Local transport disconnect should start", localTransport.disconnectStarted)
        assertTrue("Local transport disconnect should complete without cancellation", localTransport.disconnectCompleted)
        assertFalse("Local transport disconnect must not be cancelled", localTransport.disconnectCancelled)
        assertTrue("Local transport should receive session/close", localTransport.closeRpcSent)
        assertTrue(localTransport.state.value is TransportState.Disconnected)

        assertTrue("Remote transport disconnect should start", remoteTransport.disconnectStarted)
        assertTrue("Remote transport disconnect should complete without cancellation", remoteTransport.disconnectCompleted)
        assertFalse("Remote transport disconnect must not be cancelled", remoteTransport.disconnectCancelled)
        assertTrue("Remote transport should receive session/close", remoteTransport.closeRpcSent)
        assertTrue(remoteTransport.state.value is TransportState.Disconnected)

        assertTrue("Cloud transport disconnect should start", cloudTransport.disconnectStarted)
        assertTrue("Cloud transport disconnect should complete without cancellation", cloudTransport.disconnectCompleted)
        assertFalse("Cloud transport disconnect must not be cancelled", cloudTransport.disconnectCancelled)
        assertTrue("Cloud transport should receive session/close", cloudTransport.closeRpcSent)
        assertTrue(cloudTransport.state.value is TransportState.Disconnected)
    }

    @Test
    fun appBackgroundingViaForegroundTrackerStopsActiveVoiceAndDictation() {
        setBootstrapStateReady()
        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AgyntViewModel(app, ioDispatcher = Dispatchers.IO) as T
            },
        )[AgyntViewModel::class.java]

        val engine = vm.voiceEngineForTesting()
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { android.speech.SpeechRecognizer.createSpeechRecognizer(app) }

        // Simulate Activity entering foreground
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).create().get()
        app.foregroundTracker.onActivityStarted(activity)
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()

        vm.startVoiceMode()
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(vm.voiceState.value.isActive)

        // Simulate Activity backgrounding (onActivityStopped)
        app.foregroundTracker.onActivityStopped(activity)
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        // Wait briefly for coroutine flow collector on main dispatcher
        val deadline = System.currentTimeMillis() + 2_000L
        while (vm.voiceState.value.isActive && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertFalse("Voice mode must stop when app backgrounds", vm.voiceState.value.isActive)

        // Also verify direct vm.onAppBackgrounded() stops active dictation
        vm.startDictation()
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(vm.voiceState.value.isDictating)

        vm.onAppBackgrounded()
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Dictation must stop on onAppBackgrounded()", vm.voiceState.value.isDictating)

        store.clear()
    }
}
