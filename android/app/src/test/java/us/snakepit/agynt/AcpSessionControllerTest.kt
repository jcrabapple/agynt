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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
import org.junit.Assert.assertFalse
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

    private fun sessionUpdateFrame(sessionId: String, update: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", "session/update")
        put(
            "params",
            buildJsonObject {
                put("sessionId", sessionId)
                put("update", update)
            },
        )
    }

    private fun textChunkFrame(sessionId: String, updateType: String, text: String): JsonObject =
        sessionUpdateFrame(
            sessionId,
            buildJsonObject {
                put("sessionUpdate", updateType)
                put("content", buildJsonObject { put("type", "text"); put("text", text) })
            },
        )

    private fun toolCallFrame(
        sessionId: String,
        updateType: String,
        toolCallId: String,
        title: String? = null,
        kind: String? = null,
        status: String? = null,
        detail: String? = null,
    ): JsonObject = sessionUpdateFrame(
        sessionId,
        buildJsonObject {
            put("sessionUpdate", updateType)
            put("toolCallId", toolCallId)
            if (title != null) put("title", title)
            if (kind != null) put("kind", kind)
            if (status != null) put("status", status)
            if (detail != null) put("diff", detail)
        },
    )

    @Test
    fun streamingCoalescesTextThoughtAndIndexedToolCallsWithBoundedEmissions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        val promptReqId = CompletableDeferred<Int>()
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
                        put("result", buildJsonObject { put("sessionId", "sess-scale") })
                    },
                )
                "session/prompt" -> promptReqId.complete(id!!)
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        var stateEmissions = 0
        val collectorJob = controllerScope.launch {
            controller.state.collect {
                stateEmissions++
            }
        }

        val promptJob = controllerScope.launch { controller.sendPrompt("Stream lots of data") }
        val pid = promptReqId.await()

        val emissionsBeforeStream = stateEmissions

        // 500 thought chunks
        val expectedThought = StringBuilder()
        for (i in 0 until 500) {
            val chunk = "th_${i.toString().padStart(4, '0')} "
            expectedThought.append(chunk)
            transport.emitFromServer(textChunkFrame("sess-scale", "agent_thought_chunk", chunk))
        }
        val thoughtIdAfterFirst = controller.state.value.items.filterIsInstance<TimelineItem.ThoughtBlock>().single().id

        // Trigger a coalesced timer flush midway through and verify ID stability
        advanceTimeBy(AcpSessionController.DEFAULT_FLUSH_INTERVAL_MS)
        runCurrent()
        val thoughtAfterTimer = controller.state.value.items.filterIsInstance<TimelineItem.ThoughtBlock>().single()
        assertEquals(thoughtIdAfterFirst, thoughtAfterTimer.id)
        assertEquals(expectedThought.toString(), thoughtAfterTimer.text)

        // 200 interleaved tool-call updates across 20 distinct tool calls (10 updates each)
        val initialToolIds = HashMap<String, String>()
        for (round in 0 until 10) {
            for (tc in 0 until 20) {
                val callId = "tc_$tc"
                val updateType = if (round == 0) "tool_call" else "tool_call_update"
                val status = if (round == 9) "completed" else "running_$round"
                transport.emitFromServer(
                    toolCallFrame(
                        sessionId = "sess-scale",
                        updateType = updateType,
                        toolCallId = callId,
                        title = "Tool $tc",
                        kind = "execute",
                        status = status,
                        detail = "step-$round",
                    ),
                )
                if (round == 0) {
                    val block = controller.state.value.items
                        .filterIsInstance<TimelineItem.ToolCallBlock>()
                        .single { it.toolCallId == callId }
                    initialToolIds[callId] = block.id
                }
            }
        }

        // 2,000 assistant text chunks
        val expectedText = StringBuilder()
        for (i in 0 until 2_000) {
            val chunk = "ch_${i.toString().padStart(4, '0')} "
            expectedText.append(chunk)
            transport.emitFromServer(textChunkFrame("sess-scale", "agent_message_chunk", chunk))
        }
        val snapshotBeforeFinish = controller.state.value.items
        val assistantIdBeforeFinish = snapshotBeforeFinish.filterIsInstance<TimelineItem.AssistantMessage>().single().id

        // Finish prompt turn (must flush all remaining buffered chunks synchronously)
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", pid)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        promptJob.join()

        val streamEmissions = stateEmissions - emissionsBeforeStream
        val finalItems = controller.state.value.items

        // Verify exact concatenated thought and assistant text with stable IDs
        val finalThought = finalItems.filterIsInstance<TimelineItem.ThoughtBlock>().single()
        assertEquals(thoughtIdAfterFirst, finalThought.id)
        assertEquals(expectedThought.toString(), finalThought.text)

        val finalAssistant = finalItems.filterIsInstance<TimelineItem.AssistantMessage>().single()
        assertEquals(assistantIdBeforeFinish, finalAssistant.id)
        assertEquals(expectedText.toString(), finalAssistant.text)

        // Verify previously captured snapshot was immutable
        assertTrue(
            snapshotBeforeFinish.filterIsInstance<TimelineItem.AssistantMessage>().single().text.length <
                finalAssistant.text.length,
        )

        // Verify all 20 tool calls updated in place with stable IDs
        val finalTools = finalItems.filterIsInstance<TimelineItem.ToolCallBlock>()
        assertEquals(20, finalTools.size)
        for (tc in 0 until 20) {
            val callId = "tc_$tc"
            val block = finalTools.single { it.toolCallId == callId }
            assertEquals(initialToolIds[callId], block.id)
            assertEquals("completed", block.status)
            assertEquals("step-9", block.detail)
        }

        // 2,700 total input chunks should produce far fewer state emissions (bounded coalescing)
        assertTrue(
            "Expected bounded state emissions (<< 2700), got $streamEmissions",
            streamEmissions < 300,
        )

        collectorJob.cancel()
    }

    @Test
    fun boundaryFlushesExposeBufferedTextBeforePermissionQuestionPromptLoadAndExternalMutations() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
            flushIntervalMs = 60_000L, // Long interval to prove flushes are synchronous at boundaries
        )

        val promptReqId = CompletableDeferred<Int>()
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
                        put("result", buildJsonObject { put("sessionId", "sess-bound") })
                    },
                )
                "session/prompt" -> promptReqId.complete(id!!)
                "session/load" -> {
                    transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "Loaded "))
                    transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "buffered history"))
                    // Before session/load finishes, second chunk is still buffered
                    assertEquals(
                        "Loaded ",
                        controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
                    )
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonObject {})
                        },
                    )
                }
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        val observedStates = mutableListOf<us.snakepit.agynt.acp.SessionUiState>()
        val collectorJob = controllerScope.launch {
            controller.state.collect { observedStates.add(it) }
        }

        val promptJob = controllerScope.launch { controller.sendPrompt("Check boundaries") }
        val pid = promptReqId.await()

        // 1. Permission boundary: stream 2 chunks, verify chunk 2 is buffered, then request permission
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "Before "))
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "permission"))
        assertEquals(
            "Before ",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )

        observedStates.clear()
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 701)
                put("method", "session/request_permission")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-bound")
                        put("toolCall", buildJsonObject { put("toolCallId", "tc-p"); put("title", "Run") })
                        put(
                            "options",
                            buildJsonArray {
                                add(buildJsonObject { put("optionId", "opt-1"); put("name", "Allow"); put("kind", "allow_once") })
                            },
                        )
                    },
                )
            },
        )
        val permState = observedStates.firstOrNull { it.pendingPermission != null }
        assertNotNull("Expected pendingPermission state", permState)
        // Buffered text must already be flushed when pendingPermission is set
        assertEquals(
            "Before permission",
            permState!!.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        assertEquals(
            "Before permission",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        controller.resolvePermission(controller.state.value.pendingPermission!!.requestId, PermissionDecision.ALLOW_ONCE)

        // 2. Question boundary: stream more text, verify buffered, then trigger elicitation/create
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", " + before question"))
        assertEquals(
            "Before permission",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        observedStates.clear()
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 702)
                put("method", "elicitation/create")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "sess-bound")
                        put("message", "Continue?")
                        put("requestedSchema", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) })
                    },
                )
            },
        )
        val qState = observedStates.firstOrNull { it.pendingQuestion != null }
        assertNotNull("Expected pendingQuestion state", qState)
        assertEquals(
            "Before permission + before question",
            qState!!.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        controller.resolveQuestion(controller.state.value.pendingQuestion!!.requestId, "accept")

        // 3. sendPrompt completion boundary
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", " + done"))
        assertEquals(
            "Before permission + before question",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", pid)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        promptJob.join()
        assertEquals(
            "Before permission + before question + done",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )

        // 4. appendExternalItem boundary
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", " + pre-ext"))
        assertEquals(
            "Before permission + before question + done",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        controller.appendExternalItem(
            TimelineItem.HandoffCard("ho_b", "conv_b", "Host", "/tmp", "cmd", "starting"),
        )
        assertEquals(
            "Before permission + before question + done + pre-ext",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        assertTrue(controller.state.value.items.last() is TimelineItem.HandoffCard)

        // 5. updateHandoffCardStatus boundary
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "After handoff "))
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", "buffered tail"))
        assertEquals(
            "After handoff ",
            (controller.state.value.items.last() as TimelineItem.AssistantMessage).text,
        )
        controller.updateHandoffCardStatus("conv_b", "completed")
        assertEquals(
            "After handoff buffered tail",
            (controller.state.value.items.last() as TimelineItem.AssistantMessage).text,
        )
        assertEquals(
            "completed",
            controller.state.value.items.filterIsInstance<TimelineItem.HandoffCard>().single().status,
        )

        // 6. loadSession completion boundary
        controller.loadSession("sess-bound", "/root/agynt")
        assertEquals(
            "Loaded buffered history",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )

        // 7. disconnectPreservingView boundary
        transport.emitFromServer(textChunkFrame("sess-bound", "agent_message_chunk", " + before disconnect"))
        assertEquals(
            "Loaded buffered history",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )
        controller.disconnectPreservingView()
        assertEquals(
            "Loaded buffered history + before disconnect",
            controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single().text,
        )

        collectorJob.cancel()
    }

    @Test
    fun benchmarkMetric1StreamingReducer2000ChunksInto50ItemTimeline() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        val baseItems = (0 until 50).map { i ->
            if (i % 2 == 0) {
                TimelineItem.AssistantMessage("a_seed_$i", "Assistant reply $i")
            } else {
                TimelineItem.UserMessage("u_seed_$i", "User message $i")
            }
        }
        val updates = List(2_000) {
            buildJsonObject {
                put("sessionUpdate", "agent_message_chunk")
                put("content", buildJsonObject { put("type", "text"); put("text", "0123456789") })
            }
        }

        fun runOnce(): Double {
            controller.restoreCachedView("sess-bench", "Bench", baseItems)
            val startNs = System.nanoTime()
            for (update in updates) {
                controller.applySessionUpdate(update)
            }
            advanceTimeBy(AcpSessionController.DEFAULT_FLUSH_INTERVAL_MS)
            runCurrent()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            val assistant = controller.state.value.items.last() as TimelineItem.AssistantMessage
            assertEquals(20_000, assistant.text.length)
            return elapsedMs
        }

        // 2 warmup runs
        repeat(2) { runOnce() }

        // 5 measured runs
        val measuredMs = DoubleArray(5) { runOnce() }

        val sorted = measuredMs.sorted()
        val medianMs = sorted[sorted.size / 2]
        val maxMs = sorted.last()
        val minMs = sorted.first()
        println(
            "Metric 1 Benchmark (2000 x 10-char chunks into 50-item timeline): " +
                "min=${"%.2f".format(minMs)}ms, median=${"%.2f".format(medianMs)}ms, max=${"%.2f".format(maxMs)}ms",
        )

        // Baseline was 45.04 ms median, 233.15 ms max; require >= 80% drop (< 9.0 ms median) and no 200+ ms GC spike
        assertTrue(
            "Expected median < 9.0 ms (>= 80% drop from 45.04 ms baseline), got $medianMs ms",
            medianMs < 9.0,
        )
        assertTrue(
            "Expected max < 100.0 ms (no GC spike), got $maxMs ms",
            maxMs < 100.0,
        )
    }

    @Test
    fun initializeAdvertisesTruthfulCapabilitiesAndRejectsUnimplementedClientMethodsWith32601() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var initFrame: JsonObject? = null
        val clientResponses = mutableMapOf<Int, JsonObject>()
        transport.onSend = { frame ->
            val method = frame["method"]?.jsonPrimitive?.contentOrNull
            val id = frame["id"]?.jsonPrimitive?.int
            when (method) {
                "initialize" -> {
                    initFrame = frame
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put("result", buildJsonObject { put("protocolVersion", 1) })
                        },
                    )
                }
                null -> if (id != null) clientResponses[id] = frame
            }
        }

        controller.initialize()

        val caps = initFrame?.get("params")?.jsonObject?.get("clientCapabilities")?.jsonObject
        assertNotNull(caps)
        val fsCaps = caps!!["fs"]?.jsonObject
        assertEquals(false, fsCaps?.get("readTextFile")?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, fsCaps?.get("writeTextFile")?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, caps["terminal"]?.jsonPrimitive?.booleanOrNull)
        val elicitationCaps = caps["elicitation"]?.jsonObject
        assertNotNull(elicitationCaps?.get("form"))
        assertNull("Must not advertise unimplemented elicitation.url", elicitationCaps?.get("url"))

        // Server invokes unimplemented methods -> controller responds with -32601
        val unsupported = listOf(
            801 to ("fs/read_text_file" to buildJsonObject { put("path", "/etc/passwd") }),
            802 to ("fs/write_text_file" to buildJsonObject { put("path", "/tmp/x"); put("content", "hi") }),
            803 to ("terminal/create" to buildJsonObject { put("command", "ls") }),
            804 to ("elicitation/create" to buildJsonObject { put("mode", "url"); put("url", "https://example.com") }),
        )
        for ((rpcId, pair) in unsupported) {
            transport.emitFromServer(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", rpcId)
                    put("method", pair.first)
                    put("params", pair.second)
                },
            )
            val errCode = clientResponses[rpcId]?.get("error")?.jsonObject?.get("code")?.jsonPrimitive?.int
            assertEquals("Expected -32601 for ${pair.first}", -32601, errCode)
        }
    }

    @Test
    fun concurrentPermissionAndQuestionRequestsQueueInFifoOrderWithoutOrphaning() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        val responses = mutableMapOf<Int, JsonObject>()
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
                        put("result", buildJsonObject { put("sessionId", "sess-fifo") })
                    },
                )
                null -> if (id != null) responses[id] = frame
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        fun permReq(rpcId: Int, toolId: String, title: String) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", rpcId)
            put("method", "session/request_permission")
            put(
                "params",
                buildJsonObject {
                    put("sessionId", "sess-fifo")
                    put("toolCall", buildJsonObject { put("toolCallId", toolId); put("title", title) })
                    put(
                        "options",
                        buildJsonArray {
                            add(buildJsonObject { put("optionId", "allow_$toolId"); put("name", "Allow"); put("kind", "allow_once") })
                            add(buildJsonObject { put("optionId", "deny_$toolId"); put("name", "Deny"); put("kind", "reject_once") })
                        },
                    )
                },
            )
        }

        fun questionReq(rpcId: Int, message: String) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", rpcId)
            put("method", "elicitation/create")
            put(
                "params",
                buildJsonObject {
                    put("sessionId", "sess-fifo")
                    put("message", message)
                    put("requestedSchema", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) })
                },
            )
        }

        // Send two concurrent permission requests and two concurrent question requests
        transport.emitFromServer(permReq(1001, "tc_1", "First tool"))
        transport.emitFromServer(permReq(1002, "tc_2", "Second tool"))
        transport.emitFromServer(questionReq(2001, "First question"))
        transport.emitFromServer(questionReq(2002, "Second question"))

        // First permission and first question must remain at head (never overwritten!)
        val p1 = controller.state.value.pendingPermission
        val q1 = controller.state.value.pendingQuestion
        assertEquals("First tool", p1?.title)
        assertEquals("First question", q1?.message)
        assertEquals("awaiting_approval", controller.state.value.status)

        // Resolve first permission -> second permission promotes immediately; status stays awaiting_approval
        assertTrue(controller.resolvePermission(p1!!.requestId, PermissionDecision.ALLOW_ONCE))
        assertEquals("allow_tc_1", responses[1001]?.get("result")?.jsonObject?.get("outcome")?.jsonObject?.get("optionId")?.jsonPrimitive?.contentOrNull)
        val p2 = controller.state.value.pendingPermission
        assertEquals("Second tool", p2?.title)
        assertEquals("awaiting_approval", controller.state.value.status)

        // Resolve second permission -> permission slot clears, question 1 still awaits
        assertTrue(controller.resolvePermission(p2!!.requestId, PermissionDecision.DENY))
        assertEquals("deny_tc_2", responses[1002]?.get("result")?.jsonObject?.get("outcome")?.jsonObject?.get("optionId")?.jsonPrimitive?.contentOrNull)
        assertNull(controller.state.value.pendingPermission)
        assertEquals("awaiting_approval", controller.state.value.status)

        // Resolve first question -> second question promotes
        assertTrue(controller.resolveQuestion(q1!!.requestId, "accept", mapOf("k" to JsonPrimitive("v1"))))
        assertEquals("accept", responses[2001]?.get("result")?.jsonObject?.get("action")?.jsonPrimitive?.contentOrNull)
        val q2 = controller.state.value.pendingQuestion
        assertEquals("Second question", q2?.message)

        // Cancel turn while second question is still queued -> must cancel without orphaning
        controller.cancelTurn()
        assertEquals("cancel", responses[2002]?.get("result")?.jsonObject?.get("action")?.jsonPrimitive?.contentOrNull)
        assertNull(controller.state.value.pendingQuestion)
    }

    @Test
    fun filtersSessionUpdatesBySessionIdAndHandlesConfigOptionUpdates() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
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
                        put("result", buildJsonObject { put("sessionId", "sess-active") })
                    },
                )
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        // Stale update from another session must be ignored
        transport.emitFromServer(textChunkFrame("sess-stale", "agent_message_chunk", "LEAKED FROM OLD CHAT"))
        assertTrue(controller.state.value.items.isEmpty())

        // Matching session update applies
        transport.emitFromServer(textChunkFrame("sess-active", "agent_message_chunk", "Clean reply"))
        val assistant = controller.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single()
        assertEquals("Clean reply", assistant.text)

        // config_option_update with full array
        transport.emitFromServer(
            sessionUpdateFrame(
                "sess-active",
                buildJsonObject {
                    put("sessionUpdate", "config_option_update")
                    put(
                        "configOptions",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("id", "model")
                                    put("name", "Model")
                                    put("category", "model")
                                    put("currentValue", "gemini-4-hydrogen")
                                    put("options", buildJsonArray {})
                                },
                            )
                        },
                    )
                },
            ),
        )
        assertEquals("gemini-4-hydrogen", controller.state.value.configOptions.single().currentValue)

        // config_option_update for wrong session is ignored
        transport.emitFromServer(
            sessionUpdateFrame(
                "sess-stale",
                buildJsonObject {
                    put("sessionUpdate", "config_option_update")
                    put("configId", "model")
                    put("value", "wrong-model")
                },
            ),
        )
        assertEquals("gemini-4-hydrogen", controller.state.value.configOptions.single().currentValue)

        // config_option_update with single configId/value on active session applies
        transport.emitFromServer(
            sessionUpdateFrame(
                "sess-active",
                buildJsonObject {
                    put("sessionUpdate", "config_option_update")
                    put("configId", "model")
                    put("value", "gemini-4-neon")
                },
            ),
        )
        assertEquals("gemini-4-neon", controller.state.value.configOptions.single().currentValue)
    }

    @Test
    fun concurrentSendPromptCallsSerializeInStrictFifoOrder() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        val promptOrder = mutableListOf<Pair<Int, String>>()
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        var maxConcurrent = 0
        val promptGate = mutableListOf<Pair<Int, CompletableDeferred<Unit>>>()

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
                        put("result", buildJsonObject { put("sessionId", "sess-q") })
                    },
                )
                "session/prompt" -> {
                    val active = inFlight.incrementAndGet()
                    if (active > maxConcurrent) maxConcurrent = active
                    val text = frame["params"]?.jsonObject
                        ?.get("prompt")?.jsonArray
                        ?.firstOrNull()?.jsonObject
                        ?.get("text")?.jsonPrimitive?.contentOrNull
                        .orEmpty()
                    promptOrder += id!! to text
                    val release = CompletableDeferred<Unit>()
                    promptGate += id to release
                }
            }
        }

        controller.initialize()
        controller.newSession("/root/agynt")

        val j1 = controllerScope.launch { controller.sendPrompt("First") }
        val j2 = controllerScope.launch { controller.sendPrompt("Second") }
        val j3 = controllerScope.launch { controller.sendPrompt("Third") }

        // Only the 1st prompt should have been sent so far
        assertEquals(1, promptOrder.size)
        assertEquals("First", promptOrder[0].second)
        assertEquals(1, maxConcurrent)

        // Complete prompt 1 -> prompt 2 dispatches
        inFlight.decrementAndGet()
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", promptOrder[0].first)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        j1.join()

        assertEquals(2, promptOrder.size)
        assertEquals("Second", promptOrder[1].second)
        assertEquals(1, maxConcurrent)

        // Complete prompt 2 -> prompt 3 dispatches
        inFlight.decrementAndGet()
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", promptOrder[1].first)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        j2.join()

        assertEquals(3, promptOrder.size)
        assertEquals("Third", promptOrder[2].second)
        assertEquals(1, maxConcurrent)

        // Complete prompt 3
        inFlight.decrementAndGet()
        transport.emitFromServer(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", promptOrder[2].first)
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            },
        )
        j3.join()

        val userTexts = controller.state.value.items
            .filterIsInstance<TimelineItem.UserMessage>()
            .map { it.text }
        assertEquals(listOf("First", "Second", "Third"), userTexts)
    }
}
