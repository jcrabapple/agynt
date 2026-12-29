package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import us.snakepit.agynt.acp.ComposerAttachment
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState

@OptIn(ExperimentalCoroutinesApi::class)
class AcpSessionControllerTest {

    private class FakeAcpTransport : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _incoming = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incoming.asSharedFlow()

        private val _stderr = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderr.asStateFlow()

        val sentFrames = mutableListOf<JsonObject>()
        var onSend: (suspend (JsonObject) -> Unit)? = null

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            sentFrames.add(frame)
            onSend?.invoke(frame)
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }

        suspend fun emitFromServer(frame: JsonObject) {
            _incoming.emit(frame)
        }
    }

    @Test
    fun fullLifecycleStreamsUpdatesAndHandlesPermissionElicitationAndCancel() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var permResponse: JsonObject? = null
        var questionResponse: JsonObject? = null
        var cancelSeen = false
        val promptReqId = CompletableDeferred<Int>()

        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put(
                            "result",
                            buildJsonObject {
                                put("protocolVersion", 1)
                                put("agentInfo", buildJsonObject { put("name", "Antigravity"); put("version", "1.6.5") })
                            },
                        )
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put(
                            "result",
                            buildJsonObject {
                                put("sessionId", "sess-123")
                                put(
                                    "configOptions",
                                    buildJsonArray {
                                        add(
                                            buildJsonObject {
                                                put("id", "model")
                                                put("name", "Model")
                                                put("category", "model")
                                                put("currentValue", "gemini-helium")
                                                put("options", buildJsonArray {})
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
                "session/load" -> {
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put("sessionId", "sess-123")
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_message_chunk")
                                            put("content", buildJsonObject { put("type", "text"); put("text", "Loaded reply") })
                                        },
                                    )
                                },
                            )
                        },
                    )
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonObject {})
                        },
                    )
                }
                "session/prompt" -> {
                    promptReqId.complete(id!!)
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put("sessionId", "sess-123")
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_thought_chunk")
                                            put("content", buildJsonObject { put("type", "text"); put("text", "Checking ") })
                                        },
                                    )
                                },
                            )
                        },
                    )
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put("sessionId", "sess-123")
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "tool_call")
                                            put("toolCallId", "tc-1")
                                            put("title", "Read notes")
                                            put("kind", "read")
                                            put("status", "pending")
                                        },
                                    )
                                },
                            )
                        },
                    )
                    // Server-initiated permission request
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", 900)
                            put("method", "session/request_permission")
                            put(
                                "params",
                                buildJsonObject {
                                    put("sessionId", "sess-123")
                                    put(
                                        "toolCall",
                                        buildJsonObject {
                                            put("toolCallId", "tc-1")
                                            put("title", "Run command")
                                            put("kind", "execute")
                                            put("rawInput", buildJsonObject { put("CommandLine", "ls -la") })
                                        },
                                    )
                                    put(
                                        "options",
                                        buildJsonArray {
                                            add(buildJsonObject { put("optionId", "opt-allow-once"); put("name", "Allow once"); put("kind", "allow_once") })
                                            add(buildJsonObject { put("optionId", "opt-reject"); put("name", "Reject"); put("kind", "reject_once") })
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                "session/cancel" -> {
                    cancelSeen = true
                }
                null -> {
                    // Client response to server-initiated request
                    when (id) {
                        900 -> permResponse = frame["result"] as? JsonObject
                        901 -> questionResponse = frame["result"] as? JsonObject
                    }
                }
            }
        }

        // initialize + session/new
        controller.initialize()
        assertEquals("1.6.5", controller.state.value.agyServerVersion)
        val sid = controller.newSession("/root/agynt")
        assertEquals("sess-123", sid)

        // Start prompt turn
        val promptJob = controllerScope.launch { controller.sendPrompt("Hello") }
        val pid = promptReqId.await()

        val perm = controller.state.value.pendingPermission
        assertNotNull(perm)
        assertEquals("awaiting_approval", controller.state.value.status)

        // Verify exact nested ACP permission outcome shape
        controller.resolvePermission(perm!!.requestId, PermissionDecision.ALLOW_ONCE)
        assertEquals(
            "selected",
            permResponse?.get("outcome")?.jsonObject?.get("outcome")?.jsonPrimitive?.contentOrNull,
        )
        assertEquals(
            "opt-allow-once",
            permResponse?.get("outcome")?.jsonObject?.get("optionId")?.jsonPrimitive?.contentOrNull,
        )

        // Trigger elicitation/create
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 901)
                put("method", "elicitation/create")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-123")
                        put("message", "Pick one")
                        put(
                            "requestedSchema",
                            buildJsonObject {
                                put("type", "object")
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put(
                                            "q_0",
                                            buildJsonObject {
                                                put("type", "string")
                                                put("title", "Color")
                                                put("enum", buildJsonArray { add(JsonPrimitive("Blue")) })
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
        val q = controller.state.value.pendingQuestion
        assertNotNull(q)
        controller.resolveQuestion(q!!.requestId, "accept", mapOf("q_0" to JsonPrimitive("Blue")))
        assertEquals("accept", questionResponse?.get("action")?.jsonPrimitive?.contentOrNull)
        assertEquals("Blue", questionResponse?.get("content")?.jsonObject?.get("q_0")?.jsonPrimitive?.contentOrNull)

        // Stream prose + usage + title update, then complete turn
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "session/update")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-123")
                        put(
                            "update",
                            buildJsonObject {
                                put("sessionUpdate", "agent_message_chunk")
                                put("content", buildJsonObject { put("type", "text"); put("text", "Hi there!") })
                            },
                        )
                    },
                )
            },
        )
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "session/update")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-123")
                        put("update", buildJsonObject { put("sessionUpdate", "usage_update"); put("used", 42); put("size", 1000) })
                    },
                )
            },
        )
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "session/update")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-123")
                        put("update", buildJsonObject { put("sessionUpdate", "session_info_update"); put("title", "Greeting") })
                    },
                )
            },
        )
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", pid)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        promptJob.join()

        val st = controller.state.value
        assertEquals("idle", st.status)
        assertEquals("Greeting", st.title)
        assertEquals(42L, st.usage.used)
        assertTrue(st.items.any { it is TimelineItem.ThoughtBlock })
        assertTrue(st.items.any { it is TimelineItem.ToolCallBlock })
        assertTrue(st.items.any { it is TimelineItem.AssistantMessage && it.text == "Hi there!" })
        assertNull(st.pendingPermission)
        assertNull(st.pendingQuestion)

        // Cancel emits session/cancel
        controller.cancelTurn()
        assertTrue(cancelSeen)

        // Load session replays history
        controller.loadSession("sess-123", "/root/agynt")
        assertTrue(controller.state.value.items.any { it is TimelineItem.AssistantMessage && it.text == "Loaded reply" })
    }

    @Test
    fun buildPermissionOutcomeFallsBackToCancelledWhenNoRejectOptionExists() {
        val outcome = AcpSessionController.buildPermissionOutcome(
            decision = PermissionDecision.DENY,
            options = emptyList(),
        )
        assertEquals(
            "cancelled",
            outcome["outcome"]?.jsonObject?.get("outcome")?.jsonPrimitive?.contentOrNull,
        )
    }

    @Test
    fun updateHandoffCardStatusUpdatesOnlyMatchingCard() {
        val controller = AcpSessionController(
            transport = FakeAcpTransport(),
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
        )
        controller.appendExternalItem(TimelineItem.UserMessage("u1", "Check repo"))
        controller.appendExternalItem(
            TimelineItem.HandoffCard("ho1", "pconv_a", "Workstation", "/home/dev/projects/agynt", "git status", "starting"),
        )
        controller.appendExternalItem(
            TimelineItem.HandoffCard("ho2", "pconv_b", "Workstation", "/tmp", "ls", "starting"),
        )

        controller.updateHandoffCardStatus("pconv_a", "running")
        controller.updateHandoffCardStatus("pconv_a", "completed")

        val items = controller.state.value.items
        assertEquals(3, items.size)
        assertEquals("Check repo", (items[0] as TimelineItem.UserMessage).text)
        assertEquals("completed", (items[1] as TimelineItem.HandoffCard).status)
        assertEquals("starting", (items[2] as TimelineItem.HandoffCard).status)
    }

    @Test
    fun sendPromptDoesNotInvokeOnDispatchedWhenTransportSendThrowsSynchronously() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.RemoteSsh("h1", "/repo"),
            scope = controllerScope,
        )

        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("protocolVersion", 1) })
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("sessionId", "sess-sync") })
                    },
                )
                "session/prompt" -> throw java.io.IOException("Pipe closed")
            }
        }

        controller.initialize()
        controller.newSession("/repo")

        var dispatched = false
        var caught: Throwable? = null
        try {
            controller.sendPrompt("Keep my draft safe") { dispatched = true }
        } catch (t: Throwable) {
            caught = t
        }

        assertNotNull(caught)
        assertEquals(false, dispatched)
        assertTrue(controller.state.value.items.none { it is TimelineItem.UserMessage })
    }

    @Test
    fun midTurnDisconnectAppendsPlainLanguageNoticeWithRecoveryMetadata() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.RemoteSsh("h1", "/repo"),
            scope = controllerScope,
        )

        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("protocolVersion", 1) })
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("sessionId", "sess-mid") })
                    },
                )
                "session/prompt" -> {
                    // Simulate mid-turn disconnect after request frame was sent
                    controllerScope.launch {
                        transport.disconnect(graceful = false)
                    }
                }
            }
        }

        controller.initialize()
        controller.newSession("/repo")

        var dispatched = false
        controller.sendPrompt("Patch refreshToken") { dispatched = true }

        assertTrue(dispatched)
        val notice = controller.state.value.items.lastOrNull() as? TimelineItem.SystemNotice
        assertNotNull(notice)
        assertTrue(notice!!.isError)
        assertEquals("Connection lost mid-reply.", notice.message)
        assertEquals("reconnect", notice.recoveryAction)
        assertEquals("Patch refreshToken", notice.failedPrompt)
    }

    @Test
    fun sendPromptEmitsStructuredMultimodalBlocksAndRecordsAttachments() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var capturedPromptFrame: JsonObject? = null
        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("protocolVersion", 1) })
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("sessionId", "sess-mm") })
                    },
                )
                "session/prompt" -> {
                    capturedPromptFrame = frame
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonObject { put("stopReason", "end_turn") })
                        },
                    )
                }
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        val imageAtt = ComposerAttachment(
            id = "att_img",
            displayName = "board.jpg",
            storedName = "aaaa1111_board.jpg",
            guestPath = "/root/agynt/incoming/aaaa1111_board.jpg",
            localPath = "/tmp/aaaa1111_board.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024L,
            isImage = true,
        )
        val pdfAtt = ComposerAttachment(
            id = "att_pdf",
            displayName = "spec.pdf",
            storedName = "bbbb2222_spec.pdf",
            guestPath = "/root/agynt/incoming/bbbb2222_spec.pdf",
            localPath = "/tmp/bbbb2222_spec.pdf",
            mimeType = "application/pdf",
            sizeBytes = 2048L,
            isImage = false,
        )

        controller.sendPrompt(
            text = "Summarize these",
            attachments = listOf(imageAtt, pdfAtt),
            imageEncoder = { "FAKE_BASE64_DATA" to "image/jpeg" },
        )

        val blocks = capturedPromptFrame
            ?.get("params")?.jsonObject
            ?.get("prompt")?.jsonArray
        assertNotNull(blocks)
        assertEquals(3, blocks!!.size)

        assertEquals("text", blocks[0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Summarize these", blocks[0].jsonObject["text"]?.jsonPrimitive?.contentOrNull)

        assertEquals("image", blocks[1].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("FAKE_BASE64_DATA", blocks[1].jsonObject["data"]?.jsonPrimitive?.contentOrNull)
        assertEquals("image/jpeg", blocks[1].jsonObject["mimeType"]?.jsonPrimitive?.contentOrNull)

        assertEquals("resource_link", blocks[2].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("file:///root/agynt/incoming/bbbb2222_spec.pdf", blocks[2].jsonObject["uri"]?.jsonPrimitive?.contentOrNull)
        assertEquals("spec.pdf", blocks[2].jsonObject["name"]?.jsonPrimitive?.contentOrNull)

        val userMsg = controller.state.value.items.firstOrNull() as? TimelineItem.UserMessage
        assertNotNull(userMsg)
        assertEquals(listOf(imageAtt, pdfAtt), userMsg!!.attachments)
    }

    @Test
    fun sendPromptFallsBackToPlainTextPathReferencesWhenMultimodalRejected() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        val promptFrames = mutableListOf<JsonObject>()
        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("protocolVersion", 1) })
                    },
                )
                "session/new" -> transport.emitFromServer(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("result", buildJsonObject { put("sessionId", "sess-fb") })
                    },
                )
                "session/prompt" -> {
                    promptFrames.add(frame)
                    if (promptFrames.size == 1) {
                        transport.emitFromServer(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", id!!)
                                put(
                                    "error",
                                    buildJsonObject {
                                        put("code", -32602)
                                        put("message", "Unsupported content block type: resource_link")
                                    },
                                )
                            },
                        )
                    } else {
                        transport.emitFromServer(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", id!!)
                                put("result", buildJsonObject { put("stopReason", "end_turn") })
                            },
                        )
                    }
                }
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        val pdfAtt = ComposerAttachment(
            id = "att_pdf",
            displayName = "report.pdf",
            storedName = "cccc3333_report.pdf",
            guestPath = "/root/agynt/incoming/cccc3333_report.pdf",
            localPath = "/tmp/cccc3333_report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 5120L,
            isImage = false,
        )

        controller.sendPrompt(
            text = "Read this report",
            attachments = listOf(pdfAtt),
            imageEncoder = { null },
        )

        assertEquals(2, promptFrames.size)
        assertEquals("idle", controller.state.value.status)

        val fallbackBlocks = promptFrames[1]["params"]?.jsonObject?.get("prompt")?.jsonArray
        assertNotNull(fallbackBlocks)
        assertEquals(1, fallbackBlocks!!.size)
        assertEquals("text", fallbackBlocks[0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        val fallbackText = fallbackBlocks[0].jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(fallbackText.contains("Read this report"))
        assertTrue(fallbackText.contains("/root/agynt/incoming/cccc3333_report.pdf"))
    }
}
