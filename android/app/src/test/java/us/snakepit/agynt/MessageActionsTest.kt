package us.snakepit.agynt

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
import us.snakepit.agynt.acp.AssistantVersionMeta
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.ui.MessageActionsHelper
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class MessageActionsTest {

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
    fun formatQuotedPromptPrependsMarkdownBlockquote() {
        val result = MessageActionsHelper.formatQuotedPrompt(
            quotedText = "Line one\n\nLine two",
            replyText = "Can you expand on line two?",
        )
        assertEquals("> Line one\n>\n> Line two\n\nCan you expand on line two?", result)
    }

    @Test
    fun buildSeededPromptPassesThroughWhenNoPriorTurns() {
        val prompt = MessageActionsHelper.buildSeededPrompt(
            retainedItems = listOf(TimelineItem.SystemNotice("s1", "Connected")),
            nextUserPrompt = "Hello",
        )
        assertEquals("Hello", prompt)
    }

    @Test
    fun buildSeededPromptIncludesPriorUserAndAssistantTurns() {
        val retained = listOf(
            TimelineItem.UserMessage("u1", "Draft a Kyoto itinerary."),
            TimelineItem.AssistantMessage("a1", "Day 1: Honen-in and Nanzen-in."),
            TimelineItem.ThoughtBlock("th1", "internal thought"),
        )
        val seeded = MessageActionsHelper.buildSeededPrompt(retained, "Make it 2 days instead.")
        assertTrue(seeded.contains("[Prior conversation context]"))
        assertTrue(seeded.contains("User: Draft a Kyoto itinerary."))
        assertTrue(seeded.contains("Assistant: Day 1: Honen-in and Nanzen-in."))
        assertFalse(seeded.contains("internal thought"))
        assertTrue(seeded.contains("[Current message]"))
        assertTrue(seeded.endsWith("Make it 2 days instead."))
    }

    @Test
    fun computeEditRewindTruncatesTargetAndCountsLaterTurns() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "First prompt"),
            TimelineItem.AssistantMessage("a1", "First reply"),
            TimelineItem.UserMessage("u2", "Second prompt"),
            TimelineItem.AssistantMessage("a2", "Second reply"),
        )

        val planFirst = MessageActionsHelper.computeEditRewind(items, "u1", "Updated first prompt")
        assertNotNull(planFirst)
        assertTrue(planFirst!!.retainedItems.isEmpty())
        assertEquals("Updated first prompt", planFirst.promptToSend)
        assertEquals(3, planFirst.truncatedMessageCount)
        assertTrue(planFirst.truncatesLaterTurns)

        val planSecond = MessageActionsHelper.computeEditRewind(items, "u2", "Updated second")
        assertNotNull(planSecond)
        assertEquals(listOf("u1", "a1"), planSecond!!.retainedItems.map { it.id })
        assertEquals(1, planSecond.truncatedMessageCount)
        assertTrue(planSecond.truncatesLaterTurns)

        assertNull(MessageActionsHelper.computeEditRewind(items, "a1", "Not a user msg"))
    }

    @Test
    fun computeRegenerateRewindFindsPrecedingPromptAndDetectsLaterTurns() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "First prompt"),
            TimelineItem.AssistantMessage("a1", "First reply"),
            TimelineItem.UserMessage("u2", "Second prompt"),
            TimelineItem.AssistantMessage("a2", "Second reply"),
        )

        // Regenerating the latest assistant reply does not truncate any later turns.
        val latestPlan = MessageActionsHelper.computeRegenerateRewind(items, "a2")
        assertNotNull(latestPlan)
        assertEquals(listOf("u1", "a1"), latestPlan!!.retainedItems.map { it.id })
        assertEquals("Second prompt", latestPlan.promptToSend)
        assertEquals(0, latestPlan.truncatedMessageCount)
        assertFalse(latestPlan.truncatesLaterTurns)

        // Regenerating an earlier assistant reply truncates subsequent turns.
        val earlierPlan = MessageActionsHelper.computeRegenerateRewind(items, "a1")
        assertNotNull(earlierPlan)
        assertTrue(earlierPlan!!.retainedItems.isEmpty())
        assertEquals("First prompt", earlierPlan.promptToSend)
        assertEquals(2, earlierPlan.truncatedMessageCount)
        assertTrue(earlierPlan.truncatesLaterTurns)
    }

    @Test
    fun computeForkPrefixAndDeriveForkTitle() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "Prompt 1"),
            TimelineItem.AssistantMessage("a1", "Reply 1"),
            TimelineItem.UserMessage("u2", "Prompt 2"),
        )
        val prefix = MessageActionsHelper.computeForkPrefix(items, "a1")
        assertNotNull(prefix)
        assertEquals(listOf("u1", "a1"), prefix!!.map { it.id })

        assertEquals("Weekend trip (Fork)", MessageActionsHelper.deriveForkTitle("Weekend trip"))
        assertEquals("Weekend trip (Fork)", MessageActionsHelper.deriveForkTitle("Weekend trip (Fork)"))
        assertEquals("New Chat (Fork)", MessageActionsHelper.deriveForkTitle("   "))
    }

    @Test
    fun saveToMemoryAppendAndCreateNoteWorkWithWorkspaceManager() {
        val root = Files.createTempDirectory("agynt_msg_actions_test").toFile()
        try {
            val workspace = AssistantWorkspaceManager(
                workspaceDir = File(root, "agynt"),
                agentFile = File(root, "agents/agynt.md"),
            )
            workspace.seedIfMissing()

            val existing = workspace.readFile("MEMORY.md")
            val updated = MessageActionsHelper.formatMemoryAppend(
                existingContent = existing,
                messageText = "Honen-in opens at 6:00 AM.",
                timestampIso = "2026-12-29T09:00:00Z",
            )
            workspace.writeFile("MEMORY.md", updated)
            val reread = workspace.readFile("MEMORY.md")
            assertTrue(reread.contains("- [2026-12-29] Honen-in opens at 6:00 AM."))

            val title = MessageActionsHelper.deriveNoteTitle("# Kyoto Gardens\nVisit Honen-in early.")
            assertEquals("Kyoto Gardens", title)
            val note = workspace.createNote(title, "Visit Honen-in early.")
            assertTrue(note.relativePath.startsWith("notes/kyoto-gardens"))
            assertTrue(workspace.listFiles().any { it.relativePath == note.relativePath })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acpSessionControllerRewindPreservesRetainedItemsAndSendsSeededWirePrompt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var sessionCounter = 0
        var lastPromptWireText: String? = null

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
                "session/new" -> {
                    sessionCounter++
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put(
                                "result",
                                buildJsonObject {
                                    put("sessionId", "sess-$sessionCounter")
                                    put("configOptions", buildJsonArray {})
                                },
                            )
                        },
                    )
                }
                "session/prompt" -> {
                    val promptArr = frame["params"]?.jsonObject?.get("prompt")?.jsonArray
                    lastPromptWireText = promptArr?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_message_chunk")
                                            put("content", buildJsonObject { put("type", "text"); put("text", "Fresh answer.") })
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
                            put("result", buildJsonObject { put("stopReason", "end_turn") })
                        },
                    )
                }
            }
        }

        val retained = listOf(
            TimelineItem.UserMessage("u1", "Original turn 1"),
            TimelineItem.AssistantMessage("a1", "Original reply 1"),
        )
        val freshSid = controller.startFreshSessionWithItems(
            cwd = "/root/agynt",
            title = "Kyoto Trip",
            retainedItems = retained,
        )
        assertEquals("sess-1", freshSid)
        assertEquals("Kyoto Trip", controller.state.value.title)
        assertEquals(2, controller.state.value.items.size)

        val wirePrompt = MessageActionsHelper.buildSeededPrompt(retained, "Edited turn 2")
        controller.sendPrompt(text = "Edited turn 2", wirePromptText = wirePrompt)

        // Wire RPC received the seeded context, while the UI timeline displays the clean user message.
        assertNotNull(lastPromptWireText)
        assertTrue(lastPromptWireText!!.contains("Original turn 1"))
        assertTrue(lastPromptWireText!!.contains("Edited turn 2"))

        val finalItems = controller.state.value.items
        assertEquals(4, finalItems.size)
        assertEquals("Edited turn 2", (finalItems[2] as TimelineItem.UserMessage).text)
        assertEquals("Fresh answer.", (finalItems[3] as TimelineItem.AssistantMessage).text)

        // Delete item via replaceTimelineItems
        controller.replaceTimelineItems(finalItems.filterNot { it.id == finalItems[3].id })
        assertEquals(3, controller.state.value.items.size)
    }

    @Test
    fun computeRegenerateRewindPreservesArchivedAssistantAndStableVersionGroupId() {
        val v1 = TimelineItem.AssistantMessage("a2", "Second reply v1")
        val items = listOf(
            TimelineItem.UserMessage("u1", "First prompt"),
            TimelineItem.AssistantMessage("a1", "First reply"),
            TimelineItem.UserMessage("u2", "Second prompt"),
            v1,
        )

        val firstPlan = MessageActionsHelper.computeRegenerateRewind(items, "a2")
        assertNotNull(firstPlan)
        assertEquals(v1, firstPlan!!.archivedAssistantMessage)
        assertEquals("vg_a2", firstPlan.versionGroupId)
        assertFalse(firstPlan.truncatesLaterTurns)

        val v2 = TimelineItem.AssistantMessage(
            id = "a2_v2",
            text = "Second reply v2",
            versionGroupId = "vg_a2",
            versionIndex = 2,
            versionCount = 2,
        )
        val itemsAfterRegen = listOf(
            TimelineItem.UserMessage("u1", "First prompt"),
            TimelineItem.AssistantMessage("a1", "First reply"),
            TimelineItem.UserMessage("u2", "Second prompt"),
            v2,
        )
        val secondPlan = MessageActionsHelper.computeRegenerateRewind(itemsAfterRegen, "a2_v2")
        assertNotNull(secondPlan)
        assertEquals(v2, secondPlan!!.archivedAssistantMessage)
        assertEquals("vg_a2", secondPlan.versionGroupId)
    }

    @Test
    fun applySwitchedAssistantVersionAndBuildSeededPromptUsesSelectedVersion() {
        val itemsWithV2 = listOf(
            TimelineItem.UserMessage("u1", "Summarize SQLite WAL migration."),
            TimelineItem.AssistantMessage(
                id = "a1_v2",
                text = "Version 2 reply about triggers.",
                versionGroupId = "vg_a1",
                versionIndex = 2,
                versionCount = 2,
            ),
        )

        val itemsWithV1 = MessageActionsHelper.applySwitchedAssistantVersion(
            items = itemsWithV2,
            targetMessageId = "a1_v2",
            switchedMessageId = "a1_v1",
            switchedText = "Version 1 reply about additive CREATE TABLE IF NOT EXISTS.",
            versionGroupId = "vg_a1",
            versionIndex = 1,
            versionCount = 2,
        )
        assertNotNull(itemsWithV1)
        val switchedAssistant = itemsWithV1!![1] as TimelineItem.AssistantMessage
        assertEquals("a1_v1", switchedAssistant.id)
        assertEquals(1, switchedAssistant.versionIndex)
        assertEquals(2, switchedAssistant.versionCount)
        assertEquals("vg_a1", switchedAssistant.versionGroupId)

        val seeded = MessageActionsHelper.buildSeededPrompt(itemsWithV1, "Show an example of onUpgrade.")
        assertTrue(seeded.contains("Version 1 reply about additive CREATE TABLE IF NOT EXISTS."))
        assertFalse(seeded.contains("Version 2 reply about triggers."))
        assertTrue(seeded.endsWith("Show an example of onUpgrade."))
    }

    @Test
    fun computeForkPrefixStripsVersionSwitcherMetadata() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "Prompt 1"),
            TimelineItem.AssistantMessage(
                id = "a1_v2",
                text = "Reply 1 v2",
                versionGroupId = "vg_a1",
                versionIndex = 2,
                versionCount = 2,
            ),
            TimelineItem.UserMessage("u2", "Prompt 2"),
        )
        val prefix = MessageActionsHelper.computeForkPrefix(items, "a1_v2")
        assertNotNull(prefix)
        val forkedAssistant = prefix!![1] as TimelineItem.AssistantMessage
        assertNull(forkedAssistant.versionGroupId)
        assertEquals(1, forkedAssistant.versionIndex)
        assertEquals(1, forkedAssistant.versionCount)
    }

    @Test
    fun acpSessionControllerTagsRegeneratedAssistantVersionAndClearsSessionOnSwitch() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val transport = FakeAcpTransport()
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            scope = controllerScope,
        )

        var sessionCounter = 0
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
                "session/new" -> {
                    sessionCounter++
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id!!)
                            put(
                                "result",
                                buildJsonObject {
                                    put("sessionId", "sess-$sessionCounter")
                                    put("configOptions", buildJsonArray {})
                                },
                            )
                        },
                    )
                }
                "session/prompt" -> {
                    transport.emitFromServer(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_message_chunk")
                                            put("content", buildJsonObject { put("type", "text"); put("text", "Regenerated v2 answer.") })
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
                            put("result", buildJsonObject { put("stopReason", "end_turn") })
                        },
                    )
                }
            }
        }

        val freshSid = controller.startFreshSessionWithItems(
            cwd = "/root/agynt",
            title = "WAL Migration",
            retainedItems = emptyList(),
        )
        assertEquals("sess-1", freshSid)

        controller.sendPrompt(
            text = "Summarize SQLite WAL migration",
            assistantVersionMeta = AssistantVersionMeta(groupId = "vg_a1", versionIndex = 2, versionCount = 2),
        )

        val assistant = controller.state.value.items.last() as TimelineItem.AssistantMessage
        assertEquals("Regenerated v2 answer.", assistant.text)
        assertEquals("vg_a1", assistant.versionGroupId)
        assertEquals(2, assistant.versionIndex)
        assertEquals(2, assistant.versionCount)

        // Switching version clears sessionId so the next user prompt starts a fresh seeded session.
        val switchedItems = MessageActionsHelper.applySwitchedAssistantVersion(
            items = controller.state.value.items,
            targetMessageId = assistant.id,
            switchedMessageId = "a1",
            switchedText = "Original v1 answer.",
            versionGroupId = "vg_a1",
            versionIndex = 1,
            versionCount = 2,
        )!!
        controller.replaceTimelineItems(switchedItems, clearSessionId = true)
        assertNull(controller.state.value.sessionId)
        val restored = controller.state.value.items.last() as TimelineItem.AssistantMessage
        assertEquals("Original v1 answer.", restored.text)
        assertEquals(1, restored.versionIndex)
        assertEquals(2, restored.versionCount)
    }
}
