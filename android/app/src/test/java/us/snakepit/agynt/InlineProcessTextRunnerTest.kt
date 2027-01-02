package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.service.InlineProcessTextPhase
import us.snakepit.agynt.service.InlineProcessTextRunner
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InlineProcessTextRunnerTest {

    private class FakeProcessTextTransport(
        private val holdPromptUntilCancelled: Boolean = false,
        private val emitPermissionBeforeReply: Boolean = false,
        private val replyChunks: List<String> = listOf("Hi team, ", "tonight's deploy succeeded."),
    ) : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incomingFrames = MutableSharedFlow<JsonObject>(replay = 0, extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames.asSharedFlow()

        private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderrTail.asStateFlow()

        val sentMethods = CopyOnWriteArrayList<String>()
        val permissionResponses = CopyOnWriteArrayList<JsonObject>()
        val disconnectCalls = CopyOnWriteArrayList<Boolean>()
        val promptStarted = CompletableDeferred<Unit>()
        val cancelReceived = CompletableDeferred<Unit>()
        private val sessionCounter = AtomicInteger(0)
        private var pendingPromptId: Int? = null

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            if (method != null) {
                sentMethods.add(method)
                val id = frame["id"]?.jsonPrimitive?.intOrNull
                when (method) {
                    "initialize" -> {
                        _incomingFrames.emit(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                if (id != null) put("id", id)
                                put(
                                    "result",
                                    buildJsonObject {
                                        put("agentInfo", buildJsonObject { put("version", "1.6.5") })
                                    },
                                )
                            },
                        )
                    }
                    "session/new" -> {
                        val sid = "sess_inline_${sessionCounter.incrementAndGet()}"
                        _incomingFrames.emit(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                if (id != null) put("id", id)
                                put("result", buildJsonObject { put("sessionId", sid) })
                            },
                        )
                    }
                    "session/prompt" -> {
                        val sid = frame["params"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.contentOrNull.orEmpty()
                        pendingPromptId = id
                        if (!promptStarted.isCompleted) promptStarted.complete(Unit)
                        if (emitPermissionBeforeReply) {
                            _incomingFrames.emit(
                                buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("id", 9001)
                                    put("method", "session/request_permission")
                                    put(
                                        "params",
                                        buildJsonObject {
                                            put("sessionId", sid)
                                            put(
                                                "toolCall",
                                                buildJsonObject {
                                                    put("toolCallId", "tc_1")
                                                    put("title", "clipboard_write")
                                                    put("kind", "tool")
                                                },
                                            )
                                            put(
                                                "options",
                                                buildJsonArray {
                                                    add(
                                                        buildJsonObject {
                                                            put("optionId", "allow_once")
                                                            put("name", "Allow once")
                                                            put("kind", "allow_once")
                                                        },
                                                    )
                                                    add(
                                                        buildJsonObject {
                                                            put("optionId", "reject_once")
                                                            put("name", "Deny")
                                                            put("kind", "reject_once")
                                                        },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        }
                        if (holdPromptUntilCancelled) {
                            _incomingFrames.emit(
                                buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("method", "session/update")
                                    put(
                                        "params",
                                        buildJsonObject {
                                            put("sessionId", sid)
                                            put(
                                                "update",
                                                buildJsonObject {
                                                    put("sessionUpdate", "agent_message_chunk")
                                                    put(
                                                        "content",
                                                        buildJsonObject {
                                                            put("type", "text")
                                                            put("text", "Partial streamed reply...")
                                                        },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        } else {
                            for (chunk in replyChunks) {
                                _incomingFrames.emit(
                                    buildJsonObject {
                                        put("jsonrpc", "2.0")
                                        put("method", "session/update")
                                        put(
                                            "params",
                                            buildJsonObject {
                                                put("sessionId", sid)
                                                put(
                                                    "update",
                                                    buildJsonObject {
                                                        put("sessionUpdate", "agent_message_chunk")
                                                        put(
                                                            "content",
                                                            buildJsonObject {
                                                                put("type", "text")
                                                                put("text", chunk)
                                                            },
                                                        )
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            }
                            _incomingFrames.emit(
                                buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    if (id != null) put("id", id)
                                    put("result", buildJsonObject { put("stopReason", "end_turn") })
                                },
                            )
                        }
                    }
                    "session/cancel" -> {
                        if (!cancelReceived.isCompleted) cancelReceived.complete(Unit)
                        val pid = pendingPromptId
                        if (pid != null) {
                            pendingPromptId = null
                            _incomingFrames.emit(
                                buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("id", pid)
                                    put("result", buildJsonObject { put("stopReason", "cancelled") })
                                },
                            )
                        }
                    }
                }
            } else if (frame["id"]?.jsonPrimitive?.intOrNull == 9001) {
                permissionResponses.add(frame)
            }
        }

        override suspend fun disconnect(graceful: Boolean) {
            disconnectCalls.add(graceful)
            _state.value = TransportState.Disconnected
        }
    }

    @Test
    fun streamsReplyToCompletionAndAutoDeniesUnexpectedPermissions() = runBlocking {
        val fakeTransport = FakeProcessTextTransport(
            emitPermissionBeforeReply = true,
            replyChunks = listOf("Hi team, ", "checking in on tonight's deploy."),
        )
        val runner = InlineProcessTextRunner(
            transportFactory = { fakeTransport },
            flushIntervalMs = 5L,
        )
        try {
            runner.runPrompt(
                presetLabel = "Polish",
                instruction = "Polish this text",
                promptText = "Polish this text\n\nhey team deploy ok?",
            )

            withTimeout(5_000L) {
                while (runner.uiState.value.phase != InlineProcessTextPhase.COMPLETED) {
                    delay(10L)
                }
            }

            assertEquals("Hi team, checking in on tonight's deploy.", runner.uiState.value.responseText)
            assertEquals("Polish", runner.uiState.value.activePresetLabel)
            assertTrue(
                "Autonomous permission requests must be auto-denied during inline overlay turns",
                fakeTransport.permissionResponses.isNotEmpty(),
            )
            val outcomeJson = fakeTransport.permissionResponses.first().toString()
            assertTrue(
                "Permission response must deny or reject_once: $outcomeJson",
                outcomeJson.contains("reject_once") || outcomeJson.contains("cancelled"),
            )
        } finally {
            runner.closeAndAwait()
        }
    }

    @Test
    fun dismissMidStreamCancelsTurnAndForciblyDisconnectsTransport() = runBlocking {
        val fakeTransport = FakeProcessTextTransport(holdPromptUntilCancelled = true)
        val runner = InlineProcessTextRunner(
            transportFactory = { fakeTransport },
            flushIntervalMs = 5L,
        )

        runner.runPrompt(
            presetLabel = "Shorten",
            instruction = "Shorten this text",
            promptText = "Shorten this text\n\nvery long draft",
        )

        withTimeout(5_000L) {
            fakeTransport.promptStarted.await()
            while (runner.uiState.value.responseText.isEmpty()) {
                delay(10L)
            }
        }
        assertEquals(InlineProcessTextPhase.STREAMING, runner.uiState.value.phase)
        assertTrue(runner.uiState.value.responseText.contains("Partial streamed reply"))

        // Dismiss overlay mid-stream -> must cancel turn and forcibly disconnect (graceful = false).
        runner.closeAndAwait()

        assertTrue("session/cancel must be sent on dismiss", fakeTransport.sentMethods.contains("session/cancel"))
        assertEquals(listOf(false), fakeTransport.disconnectCalls.toList())
        assertEquals(TransportState.Disconnected, fakeTransport.state.value)
    }

    @Test
    fun isolatedNoMcpConfigFileContainsEmptyServersMap() {
        val tmpDir = Files.createTempDirectory("agynt-overlay-nomcp").toFile()
        try {
            val file = InlineProcessTextRunner.createIsolatedNoMcpConfigFile(tmpDir)
            assertTrue(file.isFile)
            assertEquals("{\"mcpServers\":{}}\n", file.readText(Charsets.UTF_8))
            assertFalse(file.readText(Charsets.UTF_8).contains("agynt-android"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
