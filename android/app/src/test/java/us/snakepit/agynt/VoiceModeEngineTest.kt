package us.snakepit.agynt

import android.app.Application
import android.content.Context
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
}
