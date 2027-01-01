package us.snakepit.agynt

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.ChatConsoleScreenContent
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.MarkdownContent
import us.snakepit.agynt.ui.onInlineSpanBuiltForTest
import us.snakepit.agynt.ui.onToolCitationsExtractedForTest
import us.snakepit.agynt.ui.onTurnCitationsMergedForTest
import us.snakepit.agynt.voice.VoiceModeUiState

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ComposeScopingRegressionTest {

    @Test
    fun markdownContentSkipsInlineSpanBuildForUnchangedPrefixBlocksOnStreamingAppend() {
        val builtTexts = mutableListOf<String>()
        onInlineSpanBuiltForTest = { builtTexts.add(it) }
        var activityController: org.robolectric.android.controller.ActivityController<ComponentActivity>? = null
        try {
            val markdownState = mutableStateOf(
                """
                # Overview

                First **bold** paragraph with [link](https://example.com).

                - Bullet *one*
                - Bullet `two`

                > Quoted ~~text~~

                Trailing
                """.trimIndent(),
            )
            val themeState = mutableStateOf(AgyntThemePreset.OBSIDIAN)

            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activityController = controller
            controller.get().setContent {
                AgyntTheme(preset = themeState.value) {
                    MarkdownContent(markdown = markdownState.value)
                }
            }
            ShadowLooper.idleMainLooper()

            val completedPrefixTexts = setOf(
                "Overview",
                "First **bold** paragraph with [link](https://example.com).",
                "Bullet *one*",
                "Bullet `two`",
                "Quoted ~~text~~",
            )
            assertTrue(
                "Initial render should build inline spans for all prefix blocks",
                builtTexts.containsAll(completedPrefixTexts),
            )

            // Clear counter and append 20 streaming tokens to the trailing block + a new block
            builtTexts.clear()
            for (i in 1..20) {
                markdownState.value += " tok$i"
                ShadowLooper.idleMainLooper()
            }
            markdownState.value += "\n\nNew **final** paragraph."
            ShadowLooper.idleMainLooper()

            val redundantPrefixBuilds = builtTexts.filter { it in completedPrefixTexts }
            assertEquals(
                "Expected zero redundant buildInlineAnnotatedString calls for completed prefix blocks, got: $redundantPrefixBuilds",
                emptyList<String>(),
                redundantPrefixBuilds,
            )
            assertTrue(
                "New block should still build inline spans",
                builtTexts.contains("New **final** paragraph."),
            )

            // Changing theme palette must invalidate remember(block.text, colors)
            builtTexts.clear()
            themeState.value = AgyntThemePreset.WARM_DAYLIGHT
            ShadowLooper.idleMainLooper()
            assertTrue(
                "Theme change should rebuild inline spans with new palette",
                builtTexts.containsAll(completedPrefixTexts),
            )
        } finally {
            onInlineSpanBuiltForTest = null
            activityController?.pause()?.stop()?.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Composable
    private fun ScopedTimeline(
        streamFlow: MutableStateFlow<String>,
        onCompose: () -> Unit,
    ) {
        val streamText by streamFlow.collectAsState()
        onCompose()
        Text(text = streamText)
    }

    @Composable
    private fun ScopedComposer(
        draft: MutableStateFlow<String>,
        onCompose: () -> Unit,
    ) {
        val text by draft.collectAsState()
        onCompose()
        Text(text = text)
    }

    @Test
    fun keyedEdgeToEdgeAndScopedDraftCollectionAvoidRootAndTimelineRecompositions() {
        val themeFlow = MutableStateFlow(AgyntThemePreset.OBSIDIAN)
        val draftFlow = MutableStateFlow("")
        val streamTokenFlow = MutableStateFlow("start")

        var edgeToEdgeCalls = 0
        var rootCompositions = 0
        var timelineCompositions = 0
        var composerCompositions = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                rootCompositions++
                val themePreset by themeFlow.collectAsState()

                LaunchedEffect(themePreset.isLight) {
                    edgeToEdgeCalls++
                }

                AgyntTheme(preset = themePreset) {
                    Column {
                        ScopedTimeline(streamTokenFlow) { timelineCompositions++ }
                        ScopedComposer(draftFlow) { composerCompositions++ }
                    }
                }
            }
            ShadowLooper.idleMainLooper()

            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)
            val initialTimelineCompositions = timelineCompositions

            // 50 draft keystrokes: 0 edge-to-edge calls, 0 root recompositions, 0 timeline recompositions
            for (i in 1..50) {
                draftFlow.value += "a"
                ShadowLooper.idleMainLooper()
            }
            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)
            assertEquals(initialTimelineCompositions, timelineCompositions)
            assertTrue(composerCompositions > 1)

            // 100 streaming tokens: 0 edge-to-edge calls, 0 root recompositions
            for (i in 1..100) {
                streamTokenFlow.value += " tok$i"
                ShadowLooper.idleMainLooper()
            }
            assertEquals(1, edgeToEdgeCalls)
            assertEquals(1, rootCompositions)

            // Switching light/dark polarity triggers edge-to-edge once
            themeFlow.value = AgyntThemePreset.WARM_DAYLIGHT
            ShadowLooper.idleMainLooper()
            assertEquals(2, edgeToEdgeCalls)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun citationMemoizationSkipsSettledTurnsAndToolReparsingAcross20StreamingFlushes() {
        val toolExtractions = mutableListOf<List<TimelineItem.ToolCallBlock>>()
        val mergedTexts = mutableListOf<String>()
        onToolCitationsExtractedForTest = { tools ->
            if (tools.isNotEmpty()) toolExtractions.add(tools)
        }
        onTurnCitationsMergedForTest = { text -> mergedTexts.add(text) }

        val settledTool1 = TimelineItem.ToolCallBlock(
            id = "t1",
            toolCallId = "c1",
            title = "agynt-android:web_search",
            kind = "mcp",
            status = "completed",
            detail = "1. Kotlin Docs\n   URL: https://kotlinlang.org/docs/home.html",
        )
        val settledMsg1 = TimelineItem.AssistantMessage(
            id = "a1",
            text = "Settled summary one.",
        )
        val settledTool2 = TimelineItem.ToolCallBlock(
            id = "t2",
            toolCallId = "c2",
            title = "web_fetch",
            kind = "mcp",
            status = "completed",
            detail = "Title: Compose Performance\nURL: https://developer.android.com/develop/ui/compose/performance",
        )
        val settledMsg2 = TimelineItem.AssistantMessage(
            id = "a2",
            text = "Settled summary two with [Compose](https://developer.android.com/develop/ui/compose/performance).",
        )
        val activeTool3 = TimelineItem.ToolCallBlock(
            id = "t3",
            toolCallId = "c3",
            title = "web_search",
            kind = "mcp",
            status = "completed",
            detail = "1. Streaming Source\n   URL: https://example.com/streaming-source",
        )
        val initialActiveMsg3 = TimelineItem.AssistantMessage(
            id = "a3",
            text = "Streaming start",
        )

        val basePrefix = listOf<TimelineItem>(
            TimelineItem.UserMessage(id = "u1", text = "First question"),
            settledTool1,
            settledMsg1,
            TimelineItem.UserMessage(id = "u2", text = "Second question"),
            settledTool2,
            settledMsg2,
            TimelineItem.UserMessage(id = "u3", text = "Third question"),
            activeTool3,
        )
        val sessionState = mutableStateOf(
            SessionUiState(
                items = ArrayList(basePrefix + initialActiveMsg3),
            ),
        )
        val bootstrapReady = BootstrapState.Ready(
            agyVersion = "1.0.0",
            bootstrapElapsedMs = 100L,
        )
        val rmsFlow = MutableStateFlow(0f)

        var controller: org.robolectric.android.controller.ActivityController<ComponentActivity>? = null
        try {
            controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            controller.get().setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ChatConsoleScreenContent(
                        bootstrapState = bootstrapReady,
                        sessionState = sessionState.value,
                        isProjectMode = false,
                        isCloudMode = false,
                        projectHostLabel = null,
                        projectWorkspacePath = null,
                        projectAttachMode = RemoteAttachMode.ACP_DIRECT,
                        isReconnecting = false,
                        runtimeAwake = true,
                        bootstrapLogs = emptyList(),
                        pendingActionGuard = null,
                        remoteDiffState = DiffUiState(),
                        remoteFiles = emptyList(),
                        remoteFilesLoading = false,
                        voiceState = VoiceModeUiState(),
                        voiceRmsLevelFlow = rmsFlow,
                        voiceRecoveryBanner = null,
                        conversationId = "c-citations",
                        onBack = {},
                        onAppendFileMention = {},
                        onNewChat = {},
                        onOpenConversation = {},
                        onReconnectRemote = {},
                        onToggleAttachMode = {},
                        onFetchRemoteDiff = {},
                        onFetchRemoteFiles = {},
                        onSelectConfigOption = { _, _ -> },
                        onResolvePermission = { _, _, _ -> },
                        onResolveQuestion = { _, _, _ -> },
                        onResolveActionGuard = { _, _ -> },
                        onStopVoiceMode = {},
                        onToggleVoiceMicMuted = {},
                        onToggleVoiceAgentMuted = {},
                        onCycleVoiceSpeed = {},
                        onSetVoiceMinimized = {},
                        onSetShowVoicePicker = {},
                        onSelectVoice = {},
                        onInterruptVoiceSpeaking = {},
                        onVoiceRecoveryAction = {},
                        onDismissVoiceRecoveryBanner = {},
                        onRunSystemDoctor = {},
                        onBuildRedactedBundle = { "" },
                        onPruneBackups = {},
                        onSignOut = {},
                        onOpenMind = {},
                        composer = { _, _, _, _, _ -> },
                    )
                }
            }
            repeat(3) { ShadowLooper.idleMainLooper() }

            val extractedToolIds = toolExtractions.flatten().map { it.id }.toSet()
            assertTrue(
                "Initial render should extract tool citations for all 3 visible web turns, got: $extractedToolIds",
                extractedToolIds.containsAll(setOf(settledTool1.id, settledTool2.id, activeTool3.id)),
            )
            assertTrue(
                "Initial render should merge citations for all 3 visible assistant messages, got: $mergedTexts",
                mergedTexts.containsAll(setOf(settledMsg1.text, settledMsg2.text, initialActiveMsg3.text)),
            )

            // Clear counters and simulate 20 streaming flushes replacing sessionState.items each time.
            toolExtractions.clear()
            mergedTexts.clear()

            var streamingText = initialActiveMsg3.text
            for (i in 1..20) {
                streamingText += " tok$i"
                sessionState.value = sessionState.value.copy(
                    items = ArrayList(basePrefix + initialActiveMsg3.copy(text = streamingText)),
                )
                ShadowLooper.idleMainLooper()
            }

            assertEquals(
                "Tool citations must never re-parse during 20 streaming flushes",
                emptyList<List<TimelineItem.ToolCallBlock>>(),
                toolExtractions,
            )
            val settledTexts = setOf(settledMsg1.text, settledMsg2.text)
            val redundantSettledMerges = mergedTexts.filter { it in settledTexts }
            assertEquals(
                "Settled assistant turns must not recompute citations on streaming flushes",
                emptyList<String>(),
                redundantSettledMerges,
            )
            assertTrue(
                "Active streaming turn should still merge citations when its text updates",
                mergedTexts.any { it.startsWith("Streaming start") },
            )
        } finally {
            onToolCitationsExtractedForTest = null
            onTurnCitationsMergedForTest = null
            controller?.pause()?.stop()?.destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
