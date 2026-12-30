package us.snakepit.agynt

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.AcpRpcException
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.ui.AgyntViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class CloudRemoteAgentTransportTest {

    private lateinit var app: AgyntApp
    private lateinit var runtimeManager: ProotRuntimeManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runtimeManager = ProotRuntimeManager(app)
        runtimeManager.ensureDirectories()
    }

    @After
    fun tearDown() {
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private class FakeCloudProcess(
        stdoutLines: List<String> = emptyList(),
        stderrLines: List<String> = emptyList(),
        private val exitCodeValue: Int = 0,
        private val blockUntilDestroyed: Boolean = false,
    ) : Process() {
        private val pipedOutIn = PipedInputStream()
        private val pipedOutWriter = if (blockUntilDestroyed) PipedOutputStream(pipedOutIn) else null
        private val stdoutStream: InputStream = if (blockUntilDestroyed) {
            pipedOutIn
        } else {
            ByteArrayInputStream(stdoutLines.joinToString("\n", postfix = "\n").toByteArray(StandardCharsets.UTF_8))
        }
        private val stderrStream: InputStream =
            ByteArrayInputStream(stderrLines.joinToString("\n", postfix = "\n").toByteArray(StandardCharsets.UTF_8))
        private val stdinSink = ByteArrayOutputStream()
        private val doneLatch = CountDownLatch(1)
        val destroyed = AtomicBoolean(false)

        init {
            if (blockUntilDestroyed && stdoutLines.isNotEmpty() && pipedOutWriter != null) {
                pipedOutWriter.write(stdoutLines.joinToString("\n", postfix = "\n").toByteArray(StandardCharsets.UTF_8))
                pipedOutWriter.flush()
            }
        }

        override fun getOutputStream(): OutputStream = stdinSink
        override fun getInputStream(): InputStream = stdoutStream
        override fun getErrorStream(): InputStream = stderrStream

        override fun waitFor(): Int {
            if (blockUntilDestroyed) {
                doneLatch.await(10, TimeUnit.SECONDS)
            }
            return if (destroyed.get()) 137 else exitCodeValue
        }

        override fun exitValue(): Int = if (destroyed.get()) 137 else exitCodeValue

        override fun destroy() {
            destroyed.set(true)
            runCatching { pipedOutWriter?.close() }
            runCatching { stdoutStream.close() }
            doneLatch.countDown()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }

        override fun isAlive(): Boolean = blockUntilDestroyed && !destroyed.get() && doneLatch.count > 0
    }

    @Test
    fun preservesRealCloudConversationIdAcrossReopenAndUpdatesToolCallsInPlace() = runBlocking {
        val capturedArgs = mutableListOf<List<String>>()
        var runCount = 0

        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val transport1 = CloudRemoteAgentTransport(
                runtimeManager = runtimeManager,
                projectName = "agynt",
                agyVersion = "1.6.5",
                processStarter = { args ->
                    capturedArgs += args
                    runCount++
                    FakeCloudProcess(
                        stdoutLines = listOf(
                            """{"event":"init","conversation_id":"real-cloud-uuid-9876"}""",
                            """{"event":"step_update","step_update":{"conversation_id":"real-cloud-uuid-9876","step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"run_command"}}""",
                            """{"event":"step_update","step_update":{"conversation_id":"real-cloud-uuid-9876","step_index":2,"state":"DONE","step_type":"tool","tool_name":"run_command","output":"ok"}}""",
                            """{"event":"step_update","step_update":{"conversation_id":"real-cloud-uuid-9876","step_index":3,"state":"ACTIVE","step_type":"agent_response","text_delta":"Turn 1 complete."}}""",
                            """{"event":"result","result":{"conversation_id":"real-cloud-uuid-9876","status":"SUCCESS","response":"Turn 1 complete."}}""",
                        ),
                    )
                },
            )
            val ctrl1 = AcpSessionController(
                transport = transport1,
                target = ExecutionTarget.CloudRemoteAgent("agynt"),
                scope = controllerScope,
            )
            ctrl1.initialize(timeoutMs = 5_000L)
            val initialSid = ctrl1.newSession("agynt", timeoutMs = 5_000L)
            assertTrue(initialSid.startsWith("cloud_"))

            ctrl1.sendPrompt("First cloud prompt")

            // Real cloud conversation_id must replace the synthetic cloud_<8> ID in controller state!
            assertEquals("real-cloud-uuid-9876", ctrl1.state.value.sessionId)

            // Tool card must be updated in place (1 ToolCallBlock, not 2!)
            val tools = ctrl1.state.value.items.filterIsInstance<TimelineItem.ToolCallBlock>()
            assertEquals("Expected single stable tool card across ACTIVE -> DONE, got $tools", 1, tools.size)
            assertEquals("run_command", tools[0].title)
            assertEquals("completed", tools[0].status)
            assertEquals("ok", tools[0].detail)

            val assistant = ctrl1.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single()
            assertEquals("Turn 1 complete.", assistant.text)

            // Also verify flat tool_call updates without explicit ID correlate by title into 1 card
            ctrl1.disconnectPreservingView()

            val persistedRealSid = ctrl1.state.value.sessionId!!

            // Reopen in a brand-new CloudRemoteAgentTransport + AcpSessionController
            val transport2 = CloudRemoteAgentTransport(
                runtimeManager = runtimeManager,
                projectName = "agynt",
                agyVersion = "1.6.5",
                processStarter = { args ->
                    capturedArgs += args
                    runCount++
                    FakeCloudProcess(
                        stdoutLines = listOf(
                            """{"conversation_id":"real-cloud-uuid-9876","tool_call":{"title":"git status","status":"running"}}""",
                            """{"conversation_id":"real-cloud-uuid-9876","tool_call":{"title":"git status","status":"completed"}}""",
                            """{"conversation_id":"real-cloud-uuid-9876","response":"Turn 2 complete."}""",
                        ),
                    )
                },
            )
            val ctrl2 = AcpSessionController(
                transport = transport2,
                target = ExecutionTarget.CloudRemoteAgent("agynt"),
                scope = controllerScope,
            )
            val resumedSid = ctrl2.attachOrResume(persistedRealSid, "agynt", timeoutMs = 5_000L)
            assertEquals("real-cloud-uuid-9876", resumedSid)
            ctrl2.sendPrompt("Follow-up cloud prompt")

            assertEquals(2, capturedArgs.size)
            // Turn 1 had no --conversation flag
            assertFalse(capturedArgs[0].contains("--conversation"))
            // Turn 2 after reopen MUST pass --conversation real-cloud-uuid-9876
            val convIdx = capturedArgs[1].indexOf("--conversation")
            assertTrue("Expected --conversation in reopened command: ${capturedArgs[1]}", convIdx >= 0)
            assertEquals("real-cloud-uuid-9876", capturedArgs[1][convIdx + 1])

            val turn2Tools = ctrl2.state.value.items.filterIsInstance<TimelineItem.ToolCallBlock>()
            assertEquals("Expected single stable flat tool card across running -> completed, got $turn2Tools", 1, turn2Tools.size)
            assertEquals("completed", turn2Tools[0].status)
            ctrl2.disconnectPreservingView()
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun unsupportedMethodReturns32601ImmediatelyInsteadOfHanging() = runBlocking {
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val transport = CloudRemoteAgentTransport(
                runtimeManager = runtimeManager,
                projectName = "agynt",
                agyVersion = "1.6.5",
            )
            val ctrl = AcpSessionController(
                transport = transport,
                target = ExecutionTarget.CloudRemoteAgent("agynt"),
                scope = controllerScope,
            )
            ctrl.initialize(timeoutMs = 5_000L)
            ctrl.newSession("agynt", timeoutMs = 5_000L)

            val startNs = System.nanoTime()
            var caught: AcpRpcException? = null
            try {
                ctrl.setConfigOption("model", "gemini-4")
            } catch (rpc: AcpRpcException) {
                caught = rpc
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertNotNull("Expected AcpRpcException(-32601)", caught)
            assertEquals(-32601, caught!!.code)
            assertTrue("Expected fast -32601 instead of 15s timeout, took ${elapsedMs}ms", elapsedMs < 2_000L)

            // Also test raw unknown method frame directly
            val frames = mutableListOf<JsonObject>()
            val collector = launch {
                transport.incomingFrames.take(1).toList(frames)
            }
            kotlinx.coroutines.yield()
            transport.send(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 77)
                    put("method", "unknown/method")
                    put("params", buildJsonObject {})
                },
            )
            withTimeout(2_000L) { collector.join() }
            assertEquals(77, frames[0]["id"]?.jsonPrimitive?.int)
            assertEquals(-32601, frames[0]["error"]?.jsonObject?.get("code")?.jsonPrimitive?.int)
            ctrl.disconnectPreservingView()
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun disconnectCancelsProcessAndCoroutineStderrDrainageWithoutErrorFrameLeak() = runBlocking {
        val processStarted = CompletableDeferred<FakeCloudProcess>()
        val emittedFrames = mutableListOf<JsonObject>()

        val transport = CloudRemoteAgentTransport(
            runtimeManager = runtimeManager,
            projectName = "agynt",
            agyVersion = "1.6.5",
            processStarter = {
                FakeCloudProcess(
                    stdoutLines = listOf("""{"event":"init","conversation_id":"cancel-cid-1"}"""),
                    stderrLines = listOf("stderr line with Bearer sk-secret-1234567890"),
                    blockUntilDestroyed = true,
                ).also { processStarted.complete(it) }
            },
        )
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val collector = collectorScope.launch {
            transport.incomingFrames.collect { emittedFrames += it }
        }
        try {
            transport.connect()
            transport.send(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 10)
                    put("method", "session/prompt")
                    put(
                        "params",
                        buildJsonObject {
                            put("sessionId", "cloud_1234")
                            put("prompt", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", "wait") }) })
                        },
                    )
                },
            )
            val proc = withTimeout(3_000L) { processStarted.await() }
            // Give stderr coroutine a moment to drain redacted line
            val deadline = System.currentTimeMillis() + 1_500L
            while (transport.stderrTail.value.isEmpty() && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(10)
            }
            assertTrue(transport.stderrTail.value.isNotEmpty())
            assertFalse(transport.stderrTail.value.last().contains("sk-secret-1234567890"))

            transport.disconnect(graceful = false)
            assertTrue("Expected disconnect() to destroy active process", proc.destroyed.get())
            assertFalse(transport.hasActiveScopeForTesting())
            // Must NOT emit a -32000 error frame when disconnected/cancelled
            assertTrue(
                "Did not expect -32000 error frame on disconnect cancellation, got $emittedFrames",
                emittedFrames.none { it["error"]?.jsonObject?.get("code")?.jsonPrimitive?.int == -32000 },
            )
        } finally {
            collector.cancel()
            collectorScope.cancel()
        }
    }

    private class StreamingCloudProcess : Process() {
        private val pipedOutIn = PipedInputStream(65_536)
        private val pipedOutWriter = PipedOutputStream(pipedOutIn)
        private val stderrStream = ByteArrayInputStream(ByteArray(0))
        private val stdinSink = ByteArrayOutputStream()
        private val doneLatch = CountDownLatch(1)
        val destroyed = AtomicBoolean(false)

        fun emitLine(line: String) {
            pipedOutWriter.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            pipedOutWriter.flush()
        }

        fun finish() {
            runCatching { pipedOutWriter.close() }
            doneLatch.countDown()
        }

        override fun getOutputStream(): OutputStream = stdinSink
        override fun getInputStream(): InputStream = pipedOutIn
        override fun getErrorStream(): InputStream = stderrStream

        override fun waitFor(): Int {
            doneLatch.await(10, TimeUnit.SECONDS)
            return if (destroyed.get()) 137 else 0
        }

        override fun exitValue(): Int = if (destroyed.get()) 137 else 0

        override fun destroy() {
            destroyed.set(true)
            runCatching { pipedOutWriter.close() }
            runCatching { pipedOutIn.close() }
            doneLatch.countDown()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }

        override fun isAlive(): Boolean = !destroyed.get() && doneLatch.count > 0
    }

    @Test
    fun multiTurnSameStepIndexDoesNotOverwritePreviousTurnToolCall() = runBlocking {
        val emittedToolFrames = mutableListOf<JsonObject>()
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var turn = 0
        val transport = CloudRemoteAgentTransport(
            runtimeManager = runtimeManager,
            projectName = "agynt",
            agyVersion = "1.6.5",
            processStarter = {
                turn++
                FakeCloudProcess(
                    stdoutLines = listOf(
                        """{"event":"init","conversation_id":"real-multi-turn-1"}""",
                        """{"event":"step_update","step_update":{"conversation_id":"real-multi-turn-1","step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"git status"}}""",
                        """{"event":"step_update","step_update":{"conversation_id":"real-multi-turn-1","step_index":2,"state":"DONE","step_type":"tool","tool_name":"git status","output":"turn-$turn-ok"}}""",
                        """{"event":"result","result":{"conversation_id":"real-multi-turn-1","status":"SUCCESS","response":"Reply $turn"}}""",
                    ),
                )
            },
        )
        val collector = collectorScope.launch {
            transport.incomingFrames.collect { frame ->
                val upd = frame["params"]?.jsonObject?.get("update")?.jsonObject
                val kind = upd?.get("sessionUpdate")?.jsonPrimitive?.contentOrNull
                if (kind == "tool_call" || kind == "tool_call_update") {
                    emittedToolFrames += upd
                }
            }
        }
        try {
            val ctrl = AcpSessionController(
                transport = transport,
                target = ExecutionTarget.CloudRemoteAgent("agynt"),
                scope = controllerScope,
            )
            ctrl.initialize(timeoutMs = 5_000L)
            ctrl.newSession("agynt", timeoutMs = 5_000L)
            ctrl.sendPrompt("Turn 1")
            ctrl.sendPrompt("Turn 2")

            val tools = ctrl.state.value.items.filterIsInstance<TimelineItem.ToolCallBlock>()
            assertEquals("Expected 2 distinct completed tool blocks across 2 turns, got $tools", 2, tools.size)
            assertEquals("turn-1-ok", tools[0].detail)
            assertEquals("turn-2-ok", tools[1].detail)
            assertTrue(tools[0].toolCallId != tools[1].toolCallId)
            assertEquals("completed", tools[0].status)
            assertEquals("completed", tools[1].status)

            // Each turn should emit tool_call first, then tool_call_update with the same toolCallId
            assertEquals(4, emittedToolFrames.size)
            assertEquals("tool_call", emittedToolFrames[0]["sessionUpdate"]?.jsonPrimitive?.contentOrNull)
            assertEquals("tool_call_update", emittedToolFrames[1]["sessionUpdate"]?.jsonPrimitive?.contentOrNull)
            assertEquals(
                emittedToolFrames[0]["toolCallId"]?.jsonPrimitive?.contentOrNull,
                emittedToolFrames[1]["toolCallId"]?.jsonPrimitive?.contentOrNull,
            )
            assertEquals("tool_call", emittedToolFrames[2]["sessionUpdate"]?.jsonPrimitive?.contentOrNull)
            assertEquals("tool_call_update", emittedToolFrames[3]["sessionUpdate"]?.jsonPrimitive?.contentOrNull)
            assertEquals(
                emittedToolFrames[2]["toolCallId"]?.jsonPrimitive?.contentOrNull,
                emittedToolFrames[3]["toolCallId"]?.jsonPrimitive?.contentOrNull,
            )
            ctrl.disconnectPreservingView()
        } finally {
            collector.cancel()
            collectorScope.cancel()
            controllerScope.cancel()
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun navigatingAwayKeepsCloudTurnAlivePersistsBackgroundResponseAndResumesWithRealId() {
        val capturedArgs = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val turn1Proc = StreamingCloudProcess()
        val turn1Started = AtomicBoolean(false)
        var invocation = 0

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(
                    application = app,
                    ioDispatcher = Dispatchers.IO,
                    cloudTransportFactory = { projectName, agyVer ->
                        CloudRemoteAgentTransport(
                            runtimeManager = runtimeManager,
                            projectName = projectName,
                            agyVersion = agyVer,
                            processStarter = { args ->
                                capturedArgs += args
                                invocation++
                                if (invocation == 1) {
                                    turn1Started.set(true)
                                    turn1Proc
                                } else {
                                    FakeCloudProcess(
                                        stdoutLines = listOf(
                                            """{"event":"result","result":{"conversation_id":"real-bg-conv-42","status":"SUCCESS","response":"Resumed turn 2"}}""",
                                        ),
                                    )
                                }
                            },
                        )
                    },
                ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        try {
            vm.startCloudProjectChat(projectName = "agynt")
            val cloudConvId = vm.activeConversationId.value!!
            waitUntil { app.conversationStore.getConversation(cloudConvId) != null }

            vm.sendPrompt("Run tests in cloud")
            waitUntil { turn1Started.get() }
            assertTrue("Expected Cloud process to start", turn1Started.get())

            // Emit init + active tool step while viewing the Cloud chat
            turn1Proc.emitLine("""{"event":"init","conversation_id":"real-bg-conv-42"}""")
            turn1Proc.emitLine("""{"event":"step_update","step_update":{"conversation_id":"real-bg-conv-42","step_index":1,"state":"ACTIVE","step_type":"tool","tool_name":"run_command"}}""")

            // Wait until ViewModel sees the running Cloud turn
            waitUntil { vm.runningCloudConversationId.value == cloudConvId && app.isSessionActive }
            assertEquals(cloudConvId, vm.runningCloudConversationId.value)
            assertTrue(vm.isCloudSessionBusy())
            assertTrue("Expected app.isSessionActive to be true while Cloud turn runs", app.isSessionActive)

            // Navigate away back to hub and start a local chat while Cloud is still streaming!
            vm.backToHub()
            vm.startNewConversation()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Active conversation should now be a different local chat", vm.activeConversationId.value == cloudConvId)
            assertFalse("Cloud process must NOT be destroyed when navigating away", turn1Proc.destroyed.get())
            assertTrue("Cloud session must remain busy in background", vm.isCloudSessionBusy())
            assertEquals(cloudConvId, vm.runningCloudConversationId.value)
            assertTrue("Expected session service keepalive to stay active while Cloud runs in background", app.isSessionActive)

            // Finish the Cloud turn while the user is away
            turn1Proc.emitLine("""{"event":"step_update","step_update":{"conversation_id":"real-bg-conv-42","step_index":1,"state":"DONE","step_type":"tool","tool_name":"run_command","output":"All green"}}""")
            turn1Proc.emitLine("""{"event":"step_update","step_update":{"conversation_id":"real-bg-conv-42","step_index":2,"state":"ACTIVE","step_type":"agent_response","text_delta":"Background reply saved."}}""")
            turn1Proc.emitLine("""{"event":"result","result":{"conversation_id":"real-bg-conv-42","status":"SUCCESS","response":"Background reply saved."}}""")
            turn1Proc.finish()

            // Wait until background persistence saves the completed response & real conversation ID
            waitUntil {
                val rec = app.conversationStore.getConversation(cloudConvId)
                val msgs = app.conversationStore.loadMessages(cloudConvId)
                vm.runningCloudConversationId.value == null &&
                    rec?.acpSessionId == "real-bg-conv-42" &&
                    msgs.any { it is TimelineItem.AssistantMessage && it.text.contains("Background reply saved.") }
            }

            assertEquals(null, vm.runningCloudConversationId.value)
            assertFalse(vm.isCloudSessionBusy())
            val savedRecord = app.conversationStore.getConversation(cloudConvId)
            assertNotNull(savedRecord)
            assertEquals("real-bg-conv-42", savedRecord!!.acpSessionId)

            val savedMsgs = app.conversationStore.loadMessages(cloudConvId)
            val savedTools = savedMsgs.filterIsInstance<TimelineItem.ToolCallBlock>()
            assertEquals("Expected 1 deduplicated completed tool block persisted, got $savedTools", 1, savedTools.size)
            assertEquals("completed", savedTools[0].status)
            assertTrue(savedMsgs.any { it is TimelineItem.AssistantMessage && it.text.contains("Background reply saved.") })

            // Reopen the completed Cloud chat and send a follow-up prompt; verify --conversation real-bg-conv-42
            vm.openConversation(cloudConvId)
            waitUntil { vm.activeConversationId.value == cloudConvId }
            assertEquals(cloudConvId, vm.activeConversationId.value)

            vm.sendPrompt("Follow up after reopen")
            waitUntil { capturedArgs.size >= 2 }
            assertEquals(2, capturedArgs.size)
            assertFalse(capturedArgs[0].contains("--conversation"))
            val convIdx = capturedArgs[1].indexOf("--conversation")
            assertTrue("Expected --conversation in reopened follow-up args: ${capturedArgs[1]}", convIdx >= 0)
            assertEquals("real-bg-conv-42", capturedArgs[1][convIdx + 1])
        } finally {
            turn1Proc.destroy()
            store.clear()
        }
    }
}
