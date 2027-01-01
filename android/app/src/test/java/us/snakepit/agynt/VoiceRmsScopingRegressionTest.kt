package us.snakepit.agynt

import android.app.Application
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ChatConsoleScreenContent
import us.snakepit.agynt.ui.ChatsHubRoute
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.VoiceModeCallPanel
import us.snakepit.agynt.ui.onAssistantMessageRowComposedForTest
import us.snakepit.agynt.ui.onChatConsoleScreenContentComposedForTest
import us.snakepit.agynt.ui.onChatsHubRouteComposedForTest
import us.snakepit.agynt.ui.onVoiceEqualizerBarHeightsForTest
import us.snakepit.agynt.ui.onVoiceModeCallPanelComposedForTest
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceAudioFocusController
import us.snakepit.agynt.voice.VoiceAudioFocusMode
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class VoiceRmsScopingRegressionTest {

    private class FakeFocusController : VoiceAudioFocusController {
        override fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean = true
        override fun abandonFocus() = Unit
    }

    @After
    fun tearDown() {
        onChatConsoleScreenContentComposedForTest = null
        onAssistantMessageRowComposedForTest = null
        onVoiceModeCallPanelComposedForTest = null
        onVoiceEqualizerBarHeightsForTest = null
        onChatsHubRouteComposedForTest = null
    }

    @Test
    fun rmsCallbacksCauseZeroRecompositionsInConsoleAssistantRowsVoicePanelAndChatsHub() {
        val agyntApp = ApplicationProvider.getApplicationContext<Application>() as AgyntApp
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(agyntApp, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val engine = vm.voiceEngineForTesting()
            engine.audioFocusController = FakeFocusController()
            engine.speechAvailabilityChecker = { true }
            var activeRecognizer: SpeechRecognizer? = null
            engine.speechRecognizerFactory = { ctx ->
                SpeechRecognizer.createSpeechRecognizer(ctx).also { activeRecognizer = it }
            }

            engine.startVoiceMode()
            ShadowLooper.idleMainLooper()
            assertNotNull("Expected SpeechRecognizer to be created", activeRecognizer)
            val shadowRecognizer = shadowOf(activeRecognizer!!)
            shadowRecognizer.triggerOnReadyForSpeech(null)
            ShadowLooper.idleMainLooper()

            var consoleCompositions = 0
            var assistantRowCompositions = 0
            var voicePanelCompositions = 0
            var chatsHubCompositions = 0
            val equalizerSnapshots = mutableListOf<List<Float>>()

            onChatConsoleScreenContentComposedForTest = { consoleCompositions++ }
            onAssistantMessageRowComposedForTest = { assistantRowCompositions++ }
            onVoiceModeCallPanelComposedForTest = { voicePanelCompositions++ }
            onChatsHubRouteComposedForTest = { chatsHubCompositions++ }
            onVoiceEqualizerBarHeightsForTest = { equalizerSnapshots.add(it) }

            val sessionState = SessionUiState(
                items = listOf(
                    TimelineItem.AssistantMessage(id = "a1", text = "First assistant response"),
                    TimelineItem.AssistantMessage(id = "a2", text = "Second assistant response"),
                ),
            )
            val bootstrapReady = BootstrapState.Ready(
                agyVersion = "1.0.0",
                bootstrapElapsedMs = 100L,
            )

            controller.get().setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    val voiceState by vm.voiceState.collectAsState()
                    Column {
                        ChatConsoleScreenContent(
                            bootstrapState = bootstrapReady,
                            sessionState = sessionState,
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
                            voiceState = voiceState,
                            voiceRmsLevelFlow = vm.voiceRmsLevel,
                            voiceRecoveryBanner = null,
                            conversationId = "c1",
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
                        ChatsHubRoute(
                            vm = vm,
                            onStartVoiceMode = {},
                            onVoiceRecoveryAction = {},
                        )
                    }
                }
            }
            repeat(3) {
                ShadowLooper.idleMainLooper()
            }

            assertTrue("Initial render should compose ChatConsoleScreenContent", consoleCompositions > 0)
            assertTrue("Initial render should compose AssistantMessage rows", assistantRowCompositions >= 2)
            assertTrue("Initial render should compose VoiceModeCallPanel", voicePanelCompositions > 0)
            assertTrue("Initial render should compose ChatsHubRoute", chatsHubCompositions > 0)

            // Stop the 1 Hz elapsedSeconds timer so the 30-frame check strictly isolates onRmsChanged callbacks
            val stopTimerMethod = AndroidVoiceEngine::class.java.getDeclaredMethod("stopElapsedTimer")
            stopTimerMethod.isAccessible = true
            stopTimerMethod.invoke(engine)

            // Reset counters after initial composition
            consoleCompositions = 0
            assistantRowCompositions = 0
            voicePanelCompositions = 0
            chatsHubCompositions = 0
            equalizerSnapshots.clear()

            for (i in 1..30) {
                val rmsDb = -1.5f + (i * 0.35f)
                shadowRecognizer.triggerOnRmsChanged(rmsDb)
                ShadowLooper.idleMainLooper()
            }

            assertEquals("ChatConsoleScreenContent must not recompose on onRmsChanged", 0, consoleCompositions)
            assertEquals("AssistantMessage rows must not recompose on onRmsChanged", 0, assistantRowCompositions)
            assertEquals("VoiceModeCallPanel outer container must not recompose on onRmsChanged", 0, voicePanelCompositions)
            assertEquals("ChatsHubRoute must not recompose on onRmsChanged", 0, chatsHubCompositions)
            assertTrue(
                "VoiceEqualizerBars must still recompose and animate on rmsLevel changes",
                equalizerSnapshots.isNotEmpty(),
            )
            val firstMax = equalizerSnapshots.first().maxOrNull() ?: 0f
            val lastMax = equalizerSnapshots.last().maxOrNull() ?: 0f
            assertTrue(
                "Expected equalizer bar height to grow as RMS increases (first=$firstMax, last=$lastMax)",
                lastMax > firstMax + 5f,
            )

            // Verify ChatsHubRoute also records 0 recompositions on 1 Hz elapsedSeconds ticks while isActive stays true
            chatsHubCompositions = 0
            val stateField = AndroidVoiceEngine::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(engine) as MutableStateFlow<VoiceModeUiState>
            for (sec in 1L..5L) {
                stateFlow.value = stateFlow.value.copy(elapsedSeconds = sec)
                ShadowLooper.idleMainLooper()
            }
            assertEquals(
                "ChatsHubRoute must not recompose on elapsedSeconds ticks while isActive stays unchanged",
                0,
                chatsHubCompositions,
            )

            // Dictation mode: 30 onRmsChanged callbacks cause 0 recompositions everywhere
            engine.startDictation()
            ShadowLooper.idleMainLooper()
            val dictationRecognizer = shadowOf(activeRecognizer)
            consoleCompositions = 0
            assistantRowCompositions = 0
            voicePanelCompositions = 0
            chatsHubCompositions = 0

            for (i in 1..30) {
                dictationRecognizer.triggerOnRmsChanged(-1.5f + (i * 0.35f))
                ShadowLooper.idleMainLooper()
            }

            assertEquals("ChatConsoleScreenContent must not recompose during dictation onRmsChanged", 0, consoleCompositions)
            assertEquals("AssistantMessage rows must not recompose during dictation onRmsChanged", 0, assistantRowCompositions)
            assertEquals("VoiceModeCallPanel must not recompose during dictation onRmsChanged", 0, voicePanelCompositions)
            assertEquals("ChatsHubRoute must not recompose during dictation onRmsChanged", 0, chatsHubCompositions)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
            store.clear()
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.mcpServer.stop()
            agyntApp.ntfyPushSubscriber.stop()
        }
    }

    @Test
    fun voiceEqualizerBarsUpdatesBarHeightsWhenListeningAndExpandedUnmuted() {
        val rmsFlow = MutableStateFlow(0f)
        var voicePanelCompositions = 0
        val barHeightSnapshots = mutableListOf<List<Float>>()

        onVoiceModeCallPanelComposedForTest = { voicePanelCompositions++ }
        onVoiceEqualizerBarHeightsForTest = { barHeightSnapshots.add(it) }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    VoiceModeCallPanel(
                        voiceState = VoiceModeUiState(
                            isActive = true,
                            minimized = false,
                            micMuted = false,
                            phase = VoiceModePhase.LISTENING,
                        ),
                        voiceRmsLevelFlow = rmsFlow,
                        onToggleMicMuted = {},
                        onToggleAgentMuted = {},
                        onCycleSpeed = {},
                        onOpenVoicePicker = {},
                        onToggleMinimized = {},
                        onInterruptSpeaking = {},
                        onEndCall = {},
                    )
                }
            }
            repeat(3) { ShadowLooper.idleMainLooper() }

            assertTrue("Expected initial equalizer bar heights", barHeightSnapshots.isNotEmpty())
            val baselineMaxBar = barHeightSnapshots.last().maxOrNull() ?: 0f
            voicePanelCompositions = 0

            rmsFlow.value = 1.0f
            repeat(20) {
                ShadowLooper.idleMainLooper()
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
            }

            val animatedMaxBar = barHeightSnapshots.last().maxOrNull() ?: 0f
            assertTrue(
                "Expected VoiceEqualizerBars height to increase when rmsLevel increases (baseline=$baselineMaxBar, animated=$animatedMaxBar)",
                animatedMaxBar > baselineMaxBar + 5f,
            )
            assertEquals(
                "VoiceModeCallPanel outer container must not recompose while VoiceEqualizerBars animates",
                0,
                voicePanelCompositions,
            )
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
