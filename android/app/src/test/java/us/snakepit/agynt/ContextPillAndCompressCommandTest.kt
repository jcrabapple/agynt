package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.AvailableCommand
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TokenUsage
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BuiltInClientCommand
import us.snakepit.agynt.ui.ChatComposerBar
import us.snakepit.agynt.ui.ChatOverflowMenuItems
import us.snakepit.agynt.ui.ContextUsageDetailCard
import us.snakepit.agynt.ui.ContextUsageHelper
import us.snakepit.agynt.ui.ContextUsagePill
import us.snakepit.agynt.ui.ContextUsageTone
import us.snakepit.agynt.ui.SlashPickerItem
import us.snakepit.agynt.ui.SlashPromptBuilder

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class ContextPillAndCompressCommandTest {

    private var app: AgyntApp? = null
    private val controllers = mutableListOf<ActivityController<ComponentActivity>>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
    }

    @After
    fun tearDown() {
        ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { it.dismiss() }
        controllers.forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        controllers.clear()
        ShadowLooper.idleMainLooper()
        app?.let { agyntApp ->
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.ntfyPushSubscriber.stop()
            agyntApp.mcpServer.stop()
            runCatching { agyntApp.dbHelper.close() }
        }
    }

    private fun buildActivity(): ComponentActivity {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume().visible()
        controllers += controller
        return controller.get()
    }

    private fun pumpFrames(steps: Int = 6) {
        repeat(steps) {
            ShadowLooper.idleMainLooper()
        }
    }

    private fun findRootsForTest(group: ViewGroup, out: MutableList<RootForTest>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) out += child
            if (child is ViewGroup) findRootsForTest(child, out)
        }
    }

    private fun collectNodes(
        activity: ComponentActivity,
        mergingEnabled: Boolean = false,
    ): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        (activity.window.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        return roots.distinct().flatMap {
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled)
        }
    }

    private fun SemanticsNode.allLabels(): List<String> {
        val texts = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val descs = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return texts + descs
    }

    private fun clickNode(activity: ComponentActivity, label: String) {
        val merged = collectNodes(activity, mergingEnabled = true)
        val target = merged.firstOrNull { node ->
            node.allLabels().any { it == label || it.contains(label) } &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        } ?: error("Could not find clickable node matching '$label'. Labels=${merged.flatMap { it.allLabels() }}")
        target.config[SemanticsActions.OnClick].action?.invoke()
        pumpFrames()
    }

    private class RecordingAcpTransport : AcpTransport {
        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state
        private val _incomingFrames = MutableSharedFlow<JsonObject>(extraBufferCapacity = 32)
        override val incomingFrames: SharedFlow<JsonObject> = _incomingFrames
        private val _stderrTail = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderrTail
        val sentFrames = mutableListOf<JsonObject>()

        fun emitIncoming(jsonLine: String) {
            _incomingFrames.tryEmit(Json.parseToJsonElement(jsonLine).jsonObject)
        }

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun send(frame: JsonObject) {
            sentFrames += frame
            val method = frame["method"]?.toString()?.trim('"')
            val id = frame["id"]
            if (id != null && method == "initialize") {
                _incomingFrames.tryEmit(
                    Json.parseToJsonElement(
                        """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":1,"agentInfo":{"name":"agy","version":"1.6.5"}}}""",
                    ).jsonObject,
                )
            } else if (id != null && method == "session/new") {
                _incomingFrames.tryEmit(
                    Json.parseToJsonElement(
                        """{"jsonrpc":"2.0","id":$id,"result":{"sessionId":"sid_1"}}""",
                    ).jsonObject,
                )
            }
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()
    }

    // --- 1. Pure ContextUsageHelper formatting, thresholds, and handoff summary ---

    @Test
    fun contextUsageHelperFormatsCountsAndResolvesTintThresholds() {
        assertFalse(ContextUsageHelper.isVisible(TokenUsage(used = 0L, size = 0L)))
        assertTrue(ContextUsageHelper.isVisible(TokenUsage(used = 0L, size = 200_000L)))

        val usage64 = TokenUsage(used = 128_000L, size = 200_000L)
        assertEquals(64, ContextUsageHelper.computeUsagePercent(usage64))
        assertEquals(72_000L, ContextUsageHelper.computeRemainingTokens(usage64))
        assertEquals("64% · 128k / 200k", ContextUsageHelper.formatPillSummary(usage64))
        assertEquals(ContextUsageTone.NORMAL, ContextUsageHelper.resolveTone(usage64))

        val usage78 = TokenUsage(used = 156_000L, size = 200_000L)
        assertEquals("78% · 156k / 200k", ContextUsageHelper.formatPillSummary(usage78))
        assertEquals(ContextUsageTone.WARNING, ContextUsageHelper.resolveTone(usage78))

        // Boundary checks: 69% sky, 70% amber, 89% amber, 90% crimson
        assertEquals(ContextUsageTone.NORMAL, ContextUsageHelper.resolveTone(69))
        assertEquals(ContextUsageTone.WARNING, ContextUsageHelper.resolveTone(70))
        assertEquals(ContextUsageTone.WARNING, ContextUsageHelper.resolveTone(89))
        assertEquals(ContextUsageTone.CRITICAL, ContextUsageHelper.resolveTone(90))
        assertEquals(ContextUsageTone.CRITICAL, ContextUsageHelper.resolveTone(100))

        // Abbreviated token scale checks
        assertEquals("512", ContextUsageHelper.formatAbbreviatedTokens(512L))
        assertEquals("1.5k", ContextUsageHelper.formatAbbreviatedTokens(1_500L))
        assertEquals("1M", ContextUsageHelper.formatAbbreviatedTokens(1_000_000L))
        assertEquals("1.5M", ContextUsageHelper.formatAbbreviatedTokens(1_500_000L))

        // Usage notice text
        val notice = ContextUsageHelper.formatUsageNotice(usage64)
        assertTrue("Expected exact used tokens in notice: $notice", notice.contains("128,000"))
        assertTrue("Expected exact window size in notice: $notice", notice.contains("200,000"))
        assertTrue("Expected percentage in notice: $notice", notice.contains("64%"))
        assertTrue("Expected remaining tokens in notice: $notice", notice.contains("72,000"))

        val emptyNotice = ContextUsageHelper.formatUsageNotice(TokenUsage(0L, 0L))
        assertTrue(emptyNotice.contains("not reported yet", ignoreCase = true))
    }

    @Test
    fun contextUsageHelperBuildsConciseRedactedHandoffSummary() {
        val items = listOf(
            TimelineItem.UserMessage(
                id = "u1",
                text = "Summarize the remaining transport race conditions in android/app/src/main/java/us/snakepit/agynt/acp/transport.kt",
            ),
            TimelineItem.AssistantMessage(
                id = "a1",
                text = """
                    Two race conditions remain:
                    - Concurrent ack() and close() can deadlock on stateLock.
                    - Reconnect timer fires after manual dispose() if not cancelled.
                """.trimIndent(),
            ),
        )
        val summary = ContextUsageHelper.buildCompressedHandoffSummary(
            title = "Refactoring ACP transport",
            items = items,
            usage = TokenUsage(156_000L, 200_000L),
            focusHint = "keep lock ordering notes",
        )
        assertTrue(summary.contains("Refactoring ACP transport"))
        assertTrue(summary.contains("78% · 156k / 200k"))
        assertTrue(summary.contains("keep lock ordering notes"))
        assertTrue(summary.contains("transport.kt"))
        assertTrue(summary.contains("stateLock"))
        assertEquals("Refactoring ACP transport (Compressed)", ContextUsageHelper.deriveCompressedTitle("Refactoring ACP transport"))
        assertEquals("Refactoring ACP transport (Compressed)", ContextUsageHelper.deriveCompressedTitle("Refactoring ACP transport (Compressed)"))
    }

    // --- 2. Built-in /compress and /usage slash commands ---

    @Test
    fun slashPromptBuilderRegistersAndParsesBuiltInCompressAndUsageCommands() {
        val skills = listOf(
            SkillEntry(
                slug = "code-review",
                name = "code-review",
                description = "Review diffs carefully",
                enabled = true,
                relativePath = "skills/code-review/SKILL.md",
                sizeBytes = 64L,
                lastModifiedMs = 0L,
            ),
        )
        val acpCommands = listOf(
            AvailableCommand("usage", "Server usage command"),
            AvailableCommand("clear", "Reset context"),
        )

        val items = SlashPromptBuilder.filterItems(
            skills = skills,
            commands = acpCommands,
            query = "",
            includeBuiltInCommands = true,
        )
        val labels = items.map { it.slashLabel }
        assertTrue("Expected /compress in $labels", "/compress" in labels)
        assertTrue("Expected /usage in $labels", "/usage" in labels)
        assertTrue("Expected /clear in $labels", "/clear" in labels)
        assertTrue("Expected /code-review in $labels", "/code-review" in labels)
        // Deduplicated: /usage should appear exactly once with built-in description
        assertEquals(1, labels.count { it == "/usage" })
        val usageItem = items.first { it.slashLabel == "/usage" } as SlashPickerItem.Command
        assertEquals("Show current context token counts", usageItem.description)

        val comFiltered = SlashPromptBuilder.filterItems(
            skills = skills,
            commands = acpCommands,
            query = "com",
            includeBuiltInCommands = true,
        )
        assertEquals(listOf("/compress"), comFiltered.map { it.slashLabel })

        // Parser tests
        assertEquals(BuiltInClientCommand.USAGE, SlashPromptBuilder.parseBuiltInClientCommand("/usage")?.command)
        assertEquals(BuiltInClientCommand.USAGE, SlashPromptBuilder.parseBuiltInClientCommand("  /USAGE  ")?.command)
        assertNull(SlashPromptBuilder.parseBuiltInClientCommand("/usage extra"))
        val compressSimple = SlashPromptBuilder.parseBuiltInClientCommand("/compress")
        assertEquals(BuiltInClientCommand.COMPRESS, compressSimple?.command)
        assertEquals("", compressSimple?.argument)
        val compressWithArg = SlashPromptBuilder.parseBuiltInClientCommand("/compress focus on auth")
        assertEquals(BuiltInClientCommand.COMPRESS, compressWithArg?.command)
        assertEquals("focus on auth", compressWithArg?.argument)
        assertNull(SlashPromptBuilder.parseBuiltInClientCommand("normal prompt"))
    }

    // --- 3. ViewModel /usage interception & /compress child-chat fork ---

    @Test
    fun submittingUsageInsertsLocalSystemNoticeWithZeroAcpCalls() {
        val agyntApp = requireNotNull(app)
        val transport = RecordingAcpTransport()
        val vm = AgyntViewModel(
            application = agyntApp,
            ioDispatcher = Dispatchers.IO,
            localTransportFactory = { _, _ -> transport },
        )

        // Connect and initialize local session, then emit ACP usage_update
        val localCtrl = vm.localControllerForTesting()
        runBlocking {
            transport.connect()
            localCtrl.initialize(timeoutMs = 5_000L)
            localCtrl.newSession("/root/agynt", timeoutMs = 5_000L)
        }
        transport.sentFrames.clear()

        transport.emitIncoming(
            """{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"sid_1","update":{"sessionUpdate":"usage_update","used":128000,"size":200000}}}""",
        )
        waitUntil { vm.sessionState.value.usage.size == 200_000L }
        assertEquals(128_000L, vm.sessionState.value.usage.used)
        assertEquals(200_000L, vm.sessionState.value.usage.size)

        vm.onDraftChange("/usage")
        vm.sendPrompt("/usage")
        pumpFrames()

        // Draft cleared, zero network/ACP prompt calls sent
        assertEquals("", vm.activeDraft.value)
        assertTrue("Expected zero ACP transport sends for /usage, got ${transport.sentFrames}", transport.sentFrames.isEmpty())

        val notices = vm.sessionState.value.items.filterIsInstance<TimelineItem.SystemNotice>()
        assertTrue("Expected a local SystemNotice after /usage, got ${vm.sessionState.value.items}", notices.isNotEmpty())
        val lastNotice = notices.last().message
        assertTrue("Expected 128,000 in notice: $lastNotice", lastNotice.contains("128,000"))
        assertTrue("Expected 200,000 in notice: $lastNotice", lastNotice.contains("200,000"))
        assertTrue("Expected 64% in notice: $lastNotice", lastNotice.contains("64%"))
        assertTrue("Expected 72,000 remaining in notice: $lastNotice", lastNotice.contains("72,000"))
        assertEquals("idle", localCtrl.state.value.status)
    }

    @Test
    fun submittingCompressCreatesLinkedChildChatAndPreservesParentIntact() {
        val agyntApp = requireNotNull(app)
        val transport = RecordingAcpTransport()
        val vm = AgyntViewModel(
            application = agyntApp,
            ioDispatcher = Dispatchers.IO,
            localTransportFactory = { _, _ -> transport },
        )

        val parentId = "conv_parent_compress_test"
        val now = ConversationStore.nowIso()
        val parentMessages = listOf(
            TimelineItem.UserMessage("u1", "Investigate lock ordering in android/app/src/main/java/us/snakepit/agynt/acp/transport.kt"),
            TimelineItem.AssistantMessage("a1", "- Found deadlock between ack() and close() on stateLock.\n- Next: cancel reconnect timer on dispose()."),
        )
        agyntApp.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = parentId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                acpSessionId = "acp_parent_sid",
                workspacePath = "/root/agynt",
                title = "Refactoring ACP transport",
                preview = "Found deadlock between ack() and close()",
                status = "idle",
                modelId = "claude-3.7-sonnet",
                thoughtLevel = "high",
                agentId = "agynt",
                parentConversationId = null,
                isPinned = false,
                updatedAt = now,
                createdAt = now,
            ),
        )
        agyntApp.conversationStore.replaceMessages(parentId, parentMessages)

        vm.openConversation(parentId)
        waitUntil { vm.activeConversationId.value == parentId && vm.sessionState.value.items.size == 2 }

        vm.onDraftChange("/compress")
        vm.sendPrompt("/compress")
        waitUntil {
            val id = vm.activeConversationId.value
            id != null && id != parentId && vm.sessionState.value.items.isNotEmpty()
        }

        val childId = vm.activeConversationId.value
        assertNotNull("Expected new child conversation to be opened", childId)
        assertFalse("Expected child conversation ID to differ from parent", childId == parentId)

        val childRecord = agyntApp.conversationStore.getConversation(childId!!)
        assertNotNull(childRecord)
        assertEquals(parentId, childRecord!!.parentConversationId)
        assertNull("Compressed child chat should start with a fresh ACP session", childRecord.acpSessionId)
        assertEquals("Refactoring ACP transport (Compressed)", childRecord.title)

        val childMessages = agyntApp.conversationStore.loadMessages(childId)
        assertTrue(childMessages.any { it is TimelineItem.SystemNotice && it.message.contains("Compressed from") })
        val summaryMsg = childMessages.filterIsInstance<TimelineItem.AssistantMessage>().firstOrNull()
        assertNotNull("Expected seeded AssistantMessage summary in child chat", summaryMsg)
        assertTrue(summaryMsg!!.text.contains("transport.kt"))
        assertTrue(summaryMsg.text.contains("stateLock"))

        // Parent thread must remain completely untouched
        val reloadedParentMessages = agyntApp.conversationStore.loadMessages(parentId)
        assertEquals(parentMessages.size, reloadedParentMessages.size)
        assertEquals(parentMessages.map { it.id }, reloadedParentMessages.map { it.id })
        assertTrue("Expected zero ACP transport sends during /compress", transport.sentFrames.isEmpty())
    }

    @Test
    fun compressActionDoesNotForkWhenConversationHasNoTurns() {
        val agyntApp = requireNotNull(app)
        val vm = AgyntViewModel(
            application = agyntApp,
            ioDispatcher = Dispatchers.IO,
            localTransportFactory = { _, _ -> RecordingAcpTransport() },
        )

        val emptyConvId = "conv_empty_compress_guard"
        val now = ConversationStore.nowIso()
        agyntApp.conversationStore.upsertConversation(
            ConversationRecord(
                conversationId = emptyConvId,
                mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                hostId = null,
                projectId = null,
                acpSessionId = null,
                workspacePath = "/root/agynt",
                title = "Empty Chat",
                preview = "",
                status = "idle",
                modelId = null,
                thoughtLevel = null,
                agentId = "agynt",
                parentConversationId = null,
                isPinned = false,
                updatedAt = now,
                createdAt = now,
            ),
        )
        vm.openConversation(emptyConvId)
        waitUntil { vm.activeConversationId.value == emptyConvId }

        vm.compressConversationToNewChat()
        pumpFrames()

        assertEquals(emptyConvId, vm.activeConversationId.value)
        assertTrue(
            "No child conversation should be created for empty chat",
            agyntApp.conversationStore.listConversations().none { it.parentConversationId == emptyConvId },
        )
    }

    // --- 4. Robolectric Compose UI checks ---

    @Test
    fun contextUsagePillHidesWhenSizeIsZeroAndOpensQuickActionCardOnTap() {
        // Hidden when size == 0
        val emptyActivity = buildActivity()
        emptyActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ContextUsagePill(
                    usage = TokenUsage(used = 0L, size = 0L),
                    canCompress = true,
                    onPillClick = {},
                    onCompressClick = {},
                )
            }
        }
        pumpFrames()
        val emptyLabels = collectNodes(emptyActivity, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Context pill must render nothing when usage.size == 0, got $emptyLabels", emptyLabels.isEmpty())

        // Visible inside ChatComposerBar when size > 0; tapping opens detail card with exact counts & Compress to new chat
        var compressTriggered = 0
        val activeActivity = buildActivity()
        activeActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatComposerBar(
                    draftText = "/",
                    isStreaming = false,
                    voiceActive = false,
                    contextUsage = TokenUsage(used = 128_000L, size = 200_000L),
                    hasConversationTurns = true,
                    onDraftChange = {},
                    onSendPrompt = {},
                    onCancelTurn = {},
                    onStartVoiceMode = {},
                    onStopVoiceMode = {},
                    onCompressToNewChat = { compressTriggered++ },
                )
            }
        }
        pumpFrames()

        val initialLabels = collectNodes(activeActivity, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Expected live pill summary '64% · 128k / 200k' in $initialLabels", initialLabels.any { it.contains("64% · 128k / 200k") })
        assertTrue("Expected /compress in docked slash picker, got $initialLabels", initialLabels.any { it == "/compress" })
        assertTrue("Expected /usage in docked slash picker, got $initialLabels", initialLabels.any { it == "/usage" })

        // Tap the pill to open quick-action detail card
        clickNode(activeActivity, "Context window 64% · 128k / 200k")
        val expandedLabels = collectNodes(activeActivity, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Expected exact used tokens in detail card: $expandedLabels", expandedLabels.any { it.contains("128,000 / 200,000") })
        assertTrue("Expected exact remaining tokens in detail card: $expandedLabels", expandedLabels.any { it.contains("72,000 tokens") })
        assertTrue("Expected 'Compress to new chat' button in detail card: $expandedLabels", expandedLabels.any { it.contains("Compress to new chat") })

        // Tap Compress to new chat
        clickNode(activeActivity, "Compress to new chat")
        assertEquals(1, compressTriggered)
    }

    @Test
    fun contextUsageDetailCardDisablesCompressWhileStreaming() {
        var compressTriggered = 0
        val activity = buildActivity()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ContextUsageDetailCard(
                    usage = TokenUsage(used = 184_000L, size = 200_000L),
                    canCompress = false,
                    isStreaming = true,
                    hasConversationTurns = true,
                    onDismiss = {},
                    onCompressToNewChat = { compressTriggered++ },
                )
            }
        }
        pumpFrames()

        val nodes = collectNodes(activity, mergingEnabled = true)
        val labels = nodes.flatMap { it.allLabels() }
        assertTrue("Expected 92% badge in $labels", labels.any { it == "92%" })
        assertTrue("Expected streaming hint in $labels", labels.any { it.contains("Wait for the current turn") })
        val compressBtn = nodes.firstOrNull { it.allLabels().any { l -> l.contains("Compress to new chat") } }
        assertNotNull(compressBtn)
        assertNotNull(
            "Compress to new chat button must be disabled while streaming",
            compressBtn!!.config.getOrNull(SemanticsProperties.Disabled),
        )
        assertEquals(0, compressTriggered)
    }

    @Test
    fun overflowMenuShowsCompressToNewChatOnlyWhenConversationHasTurns() {
        var compressed = false
        val withTurnsActivity = buildActivity()
        withTurnsActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ChatOverflowMenuItems(
                        isProjectMode = false,
                        isCloudMode = false,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        hasConversationTurns = true,
                        isStreaming = false,
                        onCompressToNewChat = { compressed = true },
                    )
                }
            }
        }
        pumpFrames()

        val withTurnsLabels = collectNodes(withTurnsActivity, mergingEnabled = true).flatMap { it.allLabels() }
        assertTrue("Expected 'Compress to new chat' in overflow menu, got $withTurnsLabels", withTurnsLabels.contains("Compress to new chat"))
        clickNode(withTurnsActivity, "Compress to new chat")
        assertTrue("Expected onCompressToNewChat to fire from overflow menu", compressed)

        val emptyActivity = buildActivity()
        emptyActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                Column {
                    ChatOverflowMenuItems(
                        isProjectMode = false,
                        isCloudMode = false,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        hasConversationTurns = false,
                    )
                }
            }
        }
        pumpFrames()

        val emptyLabels = collectNodes(emptyActivity, mergingEnabled = true).flatMap { it.allLabels() }
        assertFalse(
            "Expected 'Compress to new chat' to be hidden when conversation has no turns, got $emptyLabels",
            emptyLabels.contains("Compress to new chat"),
        )
    }
}
