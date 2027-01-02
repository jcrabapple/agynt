package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceAudioFocusController
import us.snakepit.agynt.voice.VoiceAudioFocusMode
import us.snakepit.agynt.voice.VoiceErrorMapper
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.voice.VoiceSessionScope
import java.time.Duration

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceModeEngineTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun setActiveListening(engine: AndroidVoiceEngine) {
        val stateField = AndroidVoiceEngine::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(engine) as kotlinx.coroutines.flow.MutableStateFlow<us.snakepit.agynt.voice.VoiceModeUiState>
        flow.value = flow.value.copy(
            isActive = true,
            phase = VoiceModePhase.LISTENING,
            micMuted = false,
            errorMessage = null,
            isRetryPaused = false,
        )
    }

    @Test
    fun capsNonRecoverableRetriesAtThreeAndRoutesErrorsInlineOnly() {
        val recoveryBanners = mutableListOf<VoiceRecoveryBannerState>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
            onVoiceRecoveryError = { recoveryBanners += it },
        )
        setActiveListening(engine)

        // First 3 non-recoverable errors retry with backoff and keep error inline
        engine.handleRecognitionError(SpeechRecognizer.ERROR_NETWORK)
        assertFalse(engine.state.value.isRetryPaused)
        assertNotNull(engine.state.value.errorMessage)
        assertTrue(engine.state.value.statusHint.contains("1/3"))
        assertTrue(recoveryBanners.isEmpty())

        engine.handleRecognitionError(SpeechRecognizer.ERROR_NETWORK)
        assertFalse(engine.state.value.isRetryPaused)
        assertTrue(engine.state.value.statusHint.contains("2/3"))
        assertTrue(recoveryBanners.isEmpty())

        engine.handleRecognitionError(SpeechRecognizer.ERROR_NETWORK)
        assertFalse(engine.state.value.isRetryPaused)
        assertTrue(engine.state.value.statusHint.contains("3/3"))
        assertTrue(recoveryBanners.isEmpty())

        // 4th consecutive error pauses auto-retry and shows manual retry state
        engine.handleRecognitionError(SpeechRecognizer.ERROR_NETWORK)
        assertTrue(engine.state.value.isRetryPaused)
        assertTrue(engine.state.value.statusHint.contains("Retry"))
        assertTrue(recoveryBanners.isEmpty())

        // Manual retry resets paused state
        engine.retryListening()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(engine.state.value.isRetryPaused)

        engine.release()
    }

    @Test
    fun permissionErrorStopsVoiceModeAndEmitsOpenSettingsBanner() {
        val recoveryBanners = mutableListOf<VoiceRecoveryBannerState>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
            onVoiceRecoveryError = { recoveryBanners += it },
        )
        setActiveListening(engine)

        engine.handleRecognitionError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(engine.state.value.isActive)
        assertEquals(1, recoveryBanners.size)
        assertEquals(VoiceRecoveryAction.OPEN_SETTINGS, recoveryBanners.first().action)

        engine.release()
    }

    @Test
    fun blankSpeakAndResumeListeningRecoverFromProcessing() {
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        setActiveListening(engine)

        engine.setWorkingHint("Thinking...")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.PROCESSING, engine.state.value.phase)
        assertEquals("Thinking...", engine.state.value.statusHint)

        // Blank spoken reply should resume LISTENING instead of stranding in PROCESSING
        engine.speak("   ")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertNull(engine.state.value.errorMessage)

        engine.release()
    }

    @Test
    fun selectVoiceRespectsAgentMutedAndUpdatesSelectedVoice() {
        val selectedIds = mutableListOf<String>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
            onVoiceSelected = { selectedIds += it },
        )
        setActiveListening(engine)
        engine.toggleAgentMuted()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.agentMuted)

        engine.selectVoice("en-us-x-sfg-local", preview = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertEquals("en-us-x-sfg-local", engine.state.value.selectedVoiceId)
        assertEquals(listOf("en-us-x-sfg-local"), selectedIds)
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)

        engine.release()
    }

    private class FakeAudioFocusController(
        var grantFocus: Boolean = true,
    ) : VoiceAudioFocusController {
        val requestedModes = mutableListOf<VoiceAudioFocusMode>()
        var abandonCount = 0
        var lastListener: ((Int) -> Unit)? = null
        var isHeld = false

        override fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean {
            requestedModes.add(mode)
            lastListener = onFocusChange
            if (!grantFocus) return false
            isHeld = true
            return true
        }

        override fun abandonFocus() {
            if (isHeld) {
                abandonCount++
                isHeld = false
            }
        }
    }

    @Test
    fun onAppBackgroundedStopsActiveVoiceModeAndDictationAndAbandonsAudioFocus() {
        val fakeFocus = FakeAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { null } // Test with state + focus via retry/start

        // Start voice mode (with fake recognizer via reflection/state, or fallback SpeechRecognizer)
        val realRec = SpeechRecognizer.createSpeechRecognizer(context())
        engine.speechRecognizerFactory = { realRec }
        engine.ttsSpeakDelegate = { _, _ -> TextToSpeech.SUCCESS }
        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(engine.state.value.isActive)
        assertTrue(fakeFocus.requestedModes.isEmpty())
        assertFalse(fakeFocus.isHeld)

        // TTS playback acquires PLAYBACK focus
        engine.speak("Checking status")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(VoiceAudioFocusMode.PLAYBACK), fakeFocus.requestedModes)
        assertTrue(fakeFocus.isHeld)

        // App moves to background -> must stop voice mode and abandon audio focus
        engine.onAppBackgrounded()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(engine.state.value.isActive)
        assertEquals(VoiceModePhase.IDLE, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)
        assertTrue(fakeFocus.abandonCount >= 1)

        // Also stops active dictation cleanly without holding app-level focus
        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertFalse(fakeFocus.isHeld)

        engine.onAppBackgrounded()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(engine.state.value.isDictating)
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    fun audioFocusLossPausesAndAbandonsAndTransientLossResumesOnGain() {
        val fakeFocus = FakeAudioFocusController()
        val spokenIds = mutableListOf<String>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { SpeechRecognizer.createSpeechRecognizer(context()) }
        engine.ttsSpeakDelegate = { _, utteranceId ->
            spokenIds += utteranceId
            TextToSpeech.SUCCESS
        }

        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertFalse(fakeFocus.isHeld)

        // Speak a response so app-level PLAYBACK focus is held
        engine.speak("First response")
        shadowOf(Looper.getMainLooper()).idle()
        engine.handleTtsStart(spokenIds.last())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fakeFocus.isHeld)

        // Transient loss pauses without abandoning permanent retry state, then GAIN resumes
        engine.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertFalse(engine.state.value.isRetryPaused)
        assertTrue(engine.state.value.statusHint.contains("Paused"))

        engine.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)

        // Permanent loss during TTS stops active playback, pauses with Retry, and abandons focus
        engine.speak("Second response")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fakeFocus.isHeld)
        engine.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isRetryPaused)
        assertFalse(fakeFocus.isHeld)
        assertEquals("Audio focus lost.", engine.state.value.errorMessage)

        engine.release()
    }

    @Test
    fun capsRecoverableSttErrorsEvenAcrossReadyForSpeechCallbacks() {
        val fakeFocus = FakeAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        setActiveListening(engine)

        // 4 recoverable errors schedule retries (below cap)
        repeat(4) {
            engine.handleRecognitionError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            assertFalse("Retry #$it should not pause yet", engine.state.value.isRetryPaused)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        }

        // 5th consecutive recoverable error must hit cap, pause, and abandon focus
        engine.handleRecognitionError(SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue(engine.state.value.isRetryPaused)
        assertTrue(engine.state.value.statusHint.contains("Retry"))
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    fun ignoresStaleUtteranceOnDoneAndBlocksTtsPostRelease() {
        val fakeFocus = FakeAudioFocusController()
        val spokenIds = mutableListOf<String>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { SpeechRecognizer.createSpeechRecognizer(context()) }
        engine.ttsSpeakDelegate = { _, utteranceId ->
            spokenIds.add(utteranceId)
            android.speech.tts.TextToSpeech.SUCCESS
        }

        setActiveListening(engine)
        engine.speak("First reply")
        shadowOf(Looper.getMainLooper()).idle()
        val firstId = spokenIds.last()
        engine.handleTtsStart(firstId)
        assertEquals(VoiceModePhase.SPEAKING, engine.state.value.phase)

        // Supersede with a second speak()
        engine.speak("Second reply")
        shadowOf(Looper.getMainLooper()).idle()
        val secondId = spokenIds.last()
        engine.handleTtsStart(secondId)
        assertEquals(VoiceModePhase.SPEAKING, engine.state.value.phase)

        // Late onDone for superseded firstId MUST be ignored (phase stays SPEAKING)
        engine.handleTtsDone(firstId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.SPEAKING, engine.state.value.phase)

        // Current secondId onDone transitions back to LISTENING
        engine.handleTtsDone(secondId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)

        // Release guards future speak/TTS calls
        engine.release()
        shadowOf(Looper.getMainLooper()).idle()
        val countBeforeRelease = spokenIds.size
        engine.speak("Should not speak after release")
        engine.speakStandalone("m1", "Should not speak standalone")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(countBeforeRelease, spokenIds.size)
        assertFalse(engine.state.value.isActive)
    }

    @Test
    fun selectVoicePreviewDuringDictationRestartsDictationOnCompletion() {
        val fakeFocus = FakeAudioFocusController()
        val spokenIds = mutableListOf<String>()
        var createdRecognizers = 0
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = {
            createdRecognizers += 1
            SpeechRecognizer.createSpeechRecognizer(context())
        }
        engine.ttsSpeakDelegate = { _, utteranceId ->
            spokenIds.add(utteranceId)
            android.speech.tts.TextToSpeech.SUCCESS
        }

        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertEquals(1, createdRecognizers)

        engine.selectVoice("en-us-x-sfg-local", preview = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, spokenIds.size)
        val previewId = spokenIds.single()
        assertTrue(previewId.startsWith("preview_"))
        assertTrue(engine.state.value.isDictating)
        assertTrue(fakeFocus.requestedModes.contains(VoiceAudioFocusMode.PLAYBACK))
        assertTrue(fakeFocus.isHeld)

        // Preview completes -> dictation stays active, PLAYBACK focus abandoned, fresh recognizer started
        val recognizersBeforeDone = createdRecognizers
        val abandonsBeforeDone = fakeFocus.abandonCount
        engine.handleTtsDone(previewId)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertFalse(fakeFocus.isHeld)
        assertTrue(fakeFocus.abandonCount > abandonsBeforeDone)
        assertEquals(recognizersBeforeDone + 1, createdRecognizers)

        engine.release()
    }

    @Test
    fun speechRecognizerTransientFocusTakeoverDoesNotCancelDictationOrLoopVoiceMode() {
        val fakeFocus = FakeAudioFocusController()
        val spokenIds = mutableListOf<String>()
        var createdRecognizers = 0
        var takeoverDispatches = 0
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        // Simulate GoogleTTSRecognitionService acquiring exclusive transient focus whenever
        // SpeechRecognizer starts while the app still holds audio focus.
        engine.speechRecognizerFactory = { ctx ->
            createdRecognizers += 1
            if (fakeFocus.isHeld) {
                takeoverDispatches += 1
                fakeFocus.lastListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            }
            SpeechRecognizer.createSpeechRecognizer(ctx)
        }
        engine.ttsSpeakDelegate = { _, utteranceId ->
            spokenIds += utteranceId
            TextToSpeech.SUCCESS
        }

        // (a) Inline dictation stays active with 1 recognizer and no app-held focus
        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertEquals(1, createdRecognizers)
        assertFalse(fakeFocus.isHeld)
        assertEquals(0, takeoverDispatches)
        engine.stopDictation()
        shadowOf(Looper.getMainLooper()).idle()

        // (b) Voice mode stays active with 1 recognizer and does not pause/loop
        createdRecognizers = 0
        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertEquals(1, createdRecognizers)
        assertFalse(engine.state.value.statusHint.contains("Paused"))
        assertFalse(fakeFocus.isHeld)
        assertEquals(0, takeoverDispatches)

        // (c) Voice mode TTS -> onDone abandons PLAYBACK focus before creating SpeechRecognizer
        engine.speak("Reply")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fakeFocus.isHeld)
        val replyId = spokenIds.last()
        engine.handleTtsStart(replyId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.SPEAKING, engine.state.value.phase)

        val recognizersBeforeDone = createdRecognizers
        engine.handleTtsDone(replyId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)
        assertEquals(recognizersBeforeDone + 1, createdRecognizers)
        assertEquals(0, takeoverDispatches)

        engine.release()
    }

    @Test
    fun playbackOnlyBriefingSpeaksWithoutSpeechRecognizerAndAbandonsPlaybackFocus() {
        val fakeFocus = FakeAudioFocusController()
        val spokenTexts = mutableListOf<Pair<String, String>>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { false }
        engine.ttsSpeakDelegate = { text, utteranceId ->
            spokenTexts.add(text to utteranceId)
            android.speech.tts.TextToSpeech.SUCCESS
        }

        // SpeechRecognizer unavailable, but allowPlaybackOnly=true still activates Voice Mode for briefings
        engine.startVoiceMode(allowPlaybackOnly = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
        assertTrue(engine.state.value.isPlaybackOnly)
        assertTrue(engine.state.value.micMuted)
        assertNull(engine.state.value.errorMessage)

        engine.speak("Briefing 1 of 2: Morning Digest. All checks green.")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, spokenTexts.size)
        val utteranceId = spokenTexts.single().second
        assertEquals(listOf(VoiceAudioFocusMode.PLAYBACK), fakeFocus.requestedModes)
        assertTrue(fakeFocus.isHeld)

        // Utterance completes in playback-only mode -> must abandon audio focus
        engine.handleTtsDone(utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(fakeFocus.isHeld)
        assertTrue(fakeFocus.abandonCount >= 1)

        // Speaking again and stopping voice mode must also abandon audio focus
        engine.speak("Briefing 2 of 2: Deploy complete.")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fakeFocus.isHeld)
        engine.stopVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(engine.state.value.isActive)
        assertFalse(engine.state.value.isPlaybackOnly)
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    @Config(application = AgyntApp::class)
    fun isolatedAmbientVoiceLeavesActiveSshSessionUntouchedAndPlaysUnreadBriefings() {
        val agyntApp = ApplicationProvider.getApplicationContext<AgyntApp>()
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(agyntApp, Dispatchers.IO) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        try {
            val engine = vm.voiceEngineForTesting()
            val fakeFocus = FakeAudioFocusController()
            val spokenTexts = mutableListOf<String>()
            engine.audioFocusController = fakeFocus
            engine.speechAvailabilityChecker = { false }
            engine.ttsSpeakDelegate = { text, _ ->
                spokenTexts.add(text)
                android.speech.tts.TextToSpeech.SUCCESS
            }

            // Seed remote host so FK constraint on conversations.host_id succeeds
            agyntApp.remoteHostStore.upsertHost(
                RemoteHostRecord(
                    hostId = "host_1",
                    label = "Devbox",
                    hostname = "devbox.local",
                    username = "dev",
                    authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                    createdAt = "2026-12-29T10:00:00Z",
                ),
            )

            // Simulate an active remote SSH conversation
            val sshConv = ConversationRecord(
                conversationId = "conv_ssh_remote_1",
                mode = ConversationRecord.MODE_PROJECT_SSH,
                hostId = "host_1",
                workspacePath = "/home/dev/agynt",
                title = "Remote Refactor",
                preview = "Working on SSH",
                status = "idle",
                updatedAt = "2026-12-29T12:00:00Z",
                createdAt = "2026-12-29T11:00:00Z",
            )
            agyntApp.conversationStore.upsertConversation(sshConv)
            vm.openConversation(sshConv.conversationId)
            shadowOf(Looper.getMainLooper()).idle()
            val openDeadline = System.currentTimeMillis() + 3_000L
            while (vm.activeConversationMode.value != ConversationRecord.MODE_PROJECT_SSH && System.currentTimeMillis() < openDeadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15)
            }
            assertEquals(ConversationRecord.MODE_PROJECT_SSH, vm.activeConversationMode.value)

            // Ambient isolated voice launch must bind to a fresh local assistant conversation
            vm.startVoiceMode(isolateLocalSession = true, allowPlaybackOnly = true)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(ConversationRecord.MODE_ASSISTANT_LOCAL, vm.activeConversationMode.value)
            assertNotEquals(sshConv.conversationId, vm.activeConversationId.value)
            assertEquals(VoiceSessionScope.LOCAL_ISOLATED, vm.voiceState.value.sessionScope)
            assertEquals("Local Voice · Isolated", vm.voiceState.value.sessionScopeLabel)

            // Remote SSH conversation record remains untouched
            val persistedSsh = agyntApp.conversationStore.getConversation(sshConv.conversationId)
            assertNotNull(persistedSsh)
            assertEquals(ConversationRecord.MODE_PROJECT_SSH, persistedSsh?.mode)
            assertEquals("Remote Refactor", persistedSsh?.title)

            // Seed unread inbox items and play briefings
            agyntApp.routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = "inb_1",
                    source = InboxItemRecord.SOURCE_ROUTINE,
                    title = "Morning Repo Digest",
                    summaryMarkdown = "**Three PRs** merged overnight.",
                    isRead = false,
                    createdAt = "2026-12-29T09:00:00Z",
                ),
            )
            agyntApp.routineStore.addInboxItem(
                InboxItemRecord(
                    itemId = "inb_2",
                    source = InboxItemRecord.SOURCE_PUSH_HOOK,
                    title = "Nightly Build",
                    summaryMarkdown = "All tests passed.",
                    isRead = false,
                    createdAt = "2026-12-29T08:00:00Z",
                ),
            )

            vm.playUnreadBriefings(isolateLocalSession = true, forcePlaybackOnly = true)
            val queueDeadline = System.currentTimeMillis() + 3_000L
            while (vm.voiceState.value.briefingQueue == null && System.currentTimeMillis() < queueDeadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15)
            }
            shadowOf(Looper.getMainLooper()).idle()

            val queue = vm.voiceState.value.briefingQueue
            assertNotNull("Expected briefing queue to be populated", queue)
            assertEquals(2, queue?.totalCount)
            assertEquals("inb_1", queue?.currentItem?.itemId)
            assertTrue(spokenTexts.any { it.contains("Morning Repo Digest") && it.contains("Three PRs merged overnight.") })

            // Mark read advances to item 2 and persists is_read = true
            vm.markCurrentBriefingRead()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("inb_2", vm.voiceState.value.briefingQueue?.currentItem?.itemId)
            val readDeadline = System.currentTimeMillis() + 3_000L
            while (agyntApp.routineStore.listInboxItems(unreadOnly = true).any { it.itemId == "inb_1" } && System.currentTimeMillis() < readDeadline) {
                Thread.sleep(15)
            }
            assertFalse(agyntApp.routineStore.listInboxItems(unreadOnly = true).any { it.itemId == "inb_1" })

            // Follow up pauses/clears queue and marks second item read
            vm.followUpCurrentBriefing()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(vm.voiceState.value.briefingQueue)
            val followDeadline = System.currentTimeMillis() + 3_000L
            while (agyntApp.routineStore.unreadCount() > 0 && System.currentTimeMillis() < followDeadline) {
                Thread.sleep(15)
            }
            assertEquals(0, agyntApp.routineStore.unreadCount())
        } finally {
            store.clear()
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.mcpServer.stop()
        }
    }

    @Test
    fun ttsInitFailureWithPendingSpeechSurfacesErrorAndRecoversFromProcessing() {
        val fakeFocus = FakeAudioFocusController()
        val voiceErrors = mutableListOf<String>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
            onVoiceError = { voiceErrors += it },
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { false }

        engine.startVoiceMode(allowPlaybackOnly = true)
        shadowOf(Looper.getMainLooper()).idle()
        engine.setWorkingHint("Thinking...")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VoiceModePhase.PROCESSING, engine.state.value.phase)

        // Queue speech while TTS is not yet ready
        engine.speak("Morning briefing summary.")
        shadowOf(Looper.getMainLooper()).idle()

        val ttsField = AndroidVoiceEngine::class.java.getDeclaredField("tts")
        ttsField.isAccessible = true
        val createdTts = ttsField.get(engine) as TextToSpeech?

        engine.handleTtsInitResult(createdTts, TextToSpeech.ERROR)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(VoiceErrorMapper.TTS_INIT_FAILED_MESSAGE, engine.state.value.errorMessage)
        assertEquals(listOf(VoiceErrorMapper.TTS_INIT_FAILED_MESSAGE), voiceErrors)
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    fun speakAndSpeakStandaloneSurfaceErrorsOnNonSuccessTtsResult() {
        val fakeFocus = FakeAudioFocusController()
        val voiceErrors = mutableListOf<String>()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
            onVoiceError = { voiceErrors += it },
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { false }
        engine.ttsSpeakDelegate = { _, _ -> TextToSpeech.ERROR }

        // Playback-only speak() failure surfaces error and abandons focus
        engine.startVoiceMode(allowPlaybackOnly = true)
        shadowOf(Looper.getMainLooper()).idle()
        engine.speak("Briefing 1 of 1: Build succeeded.")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE, engine.state.value.errorMessage)
        assertEquals(listOf(VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE), voiceErrors)
        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)

        // Standalone speakStandalone() failure surfaces error, clears speakingMessageId, and abandons focus
        voiceErrors.clear()
        engine.speakStandalone("msg_42", "Standalone message text.")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE, engine.state.value.errorMessage)
        assertEquals(listOf(VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE), voiceErrors)
        assertNull(engine.state.value.speakingMessageId)
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    fun onResultsSkipsSttRestartDuringProcessingAndAfterPostUtteranceMute() {
        val fakeFocus = FakeAudioFocusController()
        var createdRecognizers = 0
        var lastRecognizer: SpeechRecognizer? = null
        var utteranceAction: (AndroidVoiceEngine, String) -> Unit = { _, _ -> }
        lateinit var engine: AndroidVoiceEngine
        engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = { text -> utteranceAction(engine, text) },
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { ctx ->
            createdRecognizers += 1
            SpeechRecognizer.createSpeechRecognizer(ctx).also { lastRecognizer = it }
        }

        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, createdRecognizers)

        // 1. Utterance keeps phase in PROCESSING -> must NOT schedule STT restart
        utteranceAction = { _, _ -> /* normal prompt: stays in PROCESSING waiting for agent/TTS */ }
        val results1 = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("check my builds"))
        }
        shadowOf(lastRecognizer!!).triggerOnResults(results1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(VoiceModePhase.PROCESSING, engine.state.value.phase)
        assertEquals(1, createdRecognizers)

        // 2. Resume listening and verify post-utterance mute blocks restart even if phase leaves PROCESSING
        engine.resumeListening()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, createdRecognizers)

        utteranceAction = { eng, _ ->
            eng.toggleMicMuted()
            eng.resumeListening()
        }
        val results2 = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("mute now"))
        }
        shadowOf(lastRecognizer).triggerOnResults(results2)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(engine.state.value.micMuted)
        assertEquals(2, createdRecognizers)

        // 3. Unmute and verify synchronous local command calling resumeListening() restarts STT once cleanly
        engine.toggleMicMuted()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, createdRecognizers)

        utteranceAction = { eng, _ ->
            eng.resumeListening()
        }
        val results3 = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("local command"))
        }
        shadowOf(lastRecognizer).triggerOnResults(results3)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(VoiceModePhase.LISTENING, engine.state.value.phase)
        assertEquals(4, createdRecognizers)

        engine.release()
    }

    @Test
    fun onRmsChangedDuringDictationKeepsRmsAtZeroAndEmitsNoStateChanges() {
        val fakeFocus = FakeAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        var activeRecognizer: SpeechRecognizer? = null
        engine.speechRecognizerFactory = { ctx ->
            SpeechRecognizer.createSpeechRecognizer(ctx).also { activeRecognizer = it }
        }

        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertFalse(engine.state.value.isActive)
        assertNotNull(activeRecognizer)

        val shadowRecognizer = shadowOf(activeRecognizer!!)
        val stateBefore = engine.state.value
        val stateEmissions = mutableListOf<us.snakepit.agynt.voice.VoiceModeUiState>()
        val collectJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch {
            engine.state.collect { stateEmissions.add(it) }
        }
        try {
            stateEmissions.clear()
            for (i in 1..30) {
                shadowRecognizer.triggerOnRmsChanged(-1f + i * 0.35f)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
            assertEquals(stateBefore, engine.state.value)
            assertTrue(
                "Expected zero voiceEngine.state emissions during dictation onRmsChanged, got ${stateEmissions.size}",
                stateEmissions.isEmpty(),
            )
        } finally {
            collectJob.cancel()
            engine.release()
        }
    }

    @Test
    fun onRmsChangedUpdatesDedicatedFlowWhenActiveExpandedUnmutedAndResetsOnLifecycleEvents() {
        val fakeFocus = FakeAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        var activeRecognizer: SpeechRecognizer? = null
        engine.speechRecognizerFactory = { ctx ->
            SpeechRecognizer.createSpeechRecognizer(ctx).also { activeRecognizer = it }
        }

        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(activeRecognizer)
        val shadowRecognizer = shadowOf(activeRecognizer!!)
        shadowRecognizer.triggerOnReadyForSpeech(null)
        shadowOf(Looper.getMainLooper()).idle()

        val stateEmissions = mutableListOf<us.snakepit.agynt.voice.VoiceModeUiState>()
        val collectJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch {
            engine.state.collect { stateEmissions.add(it) }
        }
        try {
            stateEmissions.clear()

            // Active, expanded, unmuted -> updates rmsLevel without emitting on engine.state
            shadowRecognizer.triggerOnRmsChanged(10f)
            assertEquals(1f, engine.rmsLevel.value, 0.0001f)
            assertTrue("onRmsChanged must not emit on engine.state", stateEmissions.isEmpty())

            // onEndOfSpeech resets rmsLevel without emitting on engine.state
            shadowRecognizer.triggerOnEndOfSpeech()
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
            assertTrue("onEndOfSpeech must not emit on engine.state", stateEmissions.isEmpty())

            // Minimized gates out onRmsChanged and resets rmsLevel
            shadowRecognizer.triggerOnRmsChanged(7f)
            assertTrue(engine.rmsLevel.value > 0.5f)
            engine.setMinimized(true)
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
            shadowRecognizer.triggerOnRmsChanged(10f)
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)

            // Un-minimize resumes updates
            engine.setMinimized(false)
            shadowRecognizer.triggerOnRmsChanged(10f)
            assertEquals(1f, engine.rmsLevel.value, 0.0001f)

            // Muting mic resets rmsLevel and gates out further updates
            engine.toggleMicMuted()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
            shadowRecognizer.triggerOnRmsChanged(10f)
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)

            // Unmute and test onResults reset
            engine.toggleMicMuted()
            shadowOf(Looper.getMainLooper()).idle()
            val resumedShadow = shadowOf(activeRecognizer)
            resumedShadow.triggerOnRmsChanged(10f)
            assertEquals(1f, engine.rmsLevel.value, 0.0001f)
            resumedShadow.triggerOnResults(Bundle())
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)

            // stopVoiceMode resets rmsLevel
            resumedShadow.triggerOnRmsChanged(10f)
            assertEquals(1f, engine.rmsLevel.value, 0.0001f)
            engine.stopVoiceMode()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
        } finally {
            collectJob.cancel()
            engine.release()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0f, engine.rmsLevel.value, 0.0001f)
        }
    }

    @Test
    fun handleTtsInitResultConfiguresCreatedTtsEvenBeforeFieldAssignment() {
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        val createdTts = TextToSpeech(context()) { }
        try {
            // Simulate early/synchronous OnInitListener callback arriving while engine.tts is still null
            engine.handleTtsInitResult(createdTts, TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()

            val ttsField = AndroidVoiceEngine::class.java.getDeclaredField("tts").apply { isAccessible = true }
            val ttsReadyField = AndroidVoiceEngine::class.java.getDeclaredField("ttsReady").apply { isAccessible = true }
            assertEquals(createdTts, ttsField.get(engine))
            assertTrue(ttsReadyField.getBoolean(engine))
        } finally {
            engine.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
