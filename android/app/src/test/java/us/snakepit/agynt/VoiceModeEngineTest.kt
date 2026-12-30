package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.VoiceAudioFocusController
import us.snakepit.agynt.voice.VoiceAudioFocusMode
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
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
        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(engine.state.value.isActive)
        assertTrue(fakeFocus.requestedModes.contains(VoiceAudioFocusMode.CAPTURE))
        assertTrue(fakeFocus.isHeld)

        // App moves to background -> must stop voice mode and abandon audio focus
        engine.onAppBackgrounded()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(engine.state.value.isActive)
        assertEquals(VoiceModePhase.IDLE, engine.state.value.phase)
        assertFalse(fakeFocus.isHeld)
        assertTrue(fakeFocus.abandonCount >= 1)

        // Also stops active dictation cleanly
        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertTrue(fakeFocus.isHeld)

        engine.onAppBackgrounded()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(engine.state.value.isDictating)
        assertFalse(fakeFocus.isHeld)

        engine.release()
    }

    @Test
    fun audioFocusLossPausesAndAbandonsAndTransientLossResumesOnGain() {
        val fakeFocus = FakeAudioFocusController()
        val engine = AndroidVoiceEngine(
            context = context(),
            onVoiceModeUtterance = {},
        )
        engine.audioFocusController = fakeFocus
        engine.speechAvailabilityChecker = { true }
        engine.speechRecognizerFactory = { SpeechRecognizer.createSpeechRecognizer(context()) }

        engine.startVoiceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isActive)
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

        // Permanent loss stops active capture/TTS, pauses with Retry, and abandons focus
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

        engine.startDictation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)

        engine.selectVoice("en-us-x-sfg-local", preview = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, spokenIds.size)
        val previewId = spokenIds.single()
        assertTrue(previewId.startsWith("preview_"))
        assertTrue(engine.state.value.isDictating)

        // Preview completes -> dictation must still be active and listening restarted with CAPTURE focus
        fakeFocus.requestedModes.clear()
        engine.handleTtsDone(previewId)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.state.value.isDictating)
        assertTrue(fakeFocus.requestedModes.contains(VoiceAudioFocusMode.CAPTURE))

        engine.release()
    }
}
