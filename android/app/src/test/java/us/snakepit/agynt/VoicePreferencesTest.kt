package us.snakepit.agynt

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.voice.SttProvider
import us.snakepit.agynt.voice.TtsProvider

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class VoicePreferencesTest {

    @Test
    fun persistsAndHydratesVoiceEnginePreferencesWithoutStoringApiKeys() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawPrefs = context.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val prefs = AgyntPreferences(context)
        prefs.hydrate()

        // Zero-config defaults must be Android System with automatic fallback enabled
        assertEquals(TtsProvider.SYSTEM, prefs.ttsProvider.value)
        assertEquals(SttProvider.SYSTEM, prefs.sttProvider.value)
        assertTrue(prefs.voiceSystemFallbackEnabled.value)

        // Update all voice engine preferences
        prefs.setTtsProvider(TtsProvider.OPENAI)
        prefs.setTtsModel("gpt-4o-mini-tts")
        prefs.setTtsCustomBaseUrl("https://tts.internal.local/v1")
        prefs.setSttProvider(SttProvider.GROQ)
        prefs.setSttModel("whisper-large-v3-turbo")
        prefs.setSttCustomBaseUrl("https://stt.internal.local/v1")
        prefs.setVoiceSystemFallbackEnabled(false)

        // Re-hydrate in a fresh instance
        val reloaded = AgyntPreferences(context)
        reloaded.hydrate()
        assertEquals(TtsProvider.OPENAI, reloaded.ttsProvider.value)
        assertEquals("gpt-4o-mini-tts", reloaded.ttsModel.value)
        assertEquals("https://tts.internal.local/v1", reloaded.ttsCustomBaseUrl.value)
        assertEquals(SttProvider.GROQ, reloaded.sttProvider.value)
        assertEquals("whisper-large-v3-turbo", reloaded.sttModel.value)
        assertEquals("https://stt.internal.local/v1", reloaded.sttCustomBaseUrl.value)
        assertFalse(reloaded.voiceSystemFallbackEnabled.value)

        // Verify no API key preference keys exist in SharedPreferences
        val allKeys = rawPrefs.all.keys
        assertFalse(allKeys.any { it.contains("api_key", ignoreCase = true) || it.contains("secret", ignoreCase = true) })
    }

    @Test
    fun providerEnumsResolveStorageKeysAndDefaults() {
        assertEquals(TtsProvider.OPENAI, TtsProvider.fromStorage("openai"))
        assertEquals(TtsProvider.ELEVENLABS, TtsProvider.fromStorage("elevenlabs"))
        assertEquals(TtsProvider.GEMINI, TtsProvider.fromStorage("gemini"))
        assertEquals(TtsProvider.GROQ, TtsProvider.fromStorage("groq"))
        assertEquals(TtsProvider.CUSTOM, TtsProvider.fromStorage("custom"))
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStorage("unknown_value"))
        assertEquals(TtsProvider.SYSTEM, TtsProvider.fromStorage(null))

        assertEquals(SttProvider.OPENAI, SttProvider.fromStorage("openai"))
        assertEquals(SttProvider.GROQ, SttProvider.fromStorage("groq"))
        assertEquals(SttProvider.CUSTOM, SttProvider.fromStorage("custom"))
        assertEquals(SttProvider.SYSTEM, SttProvider.fromStorage("invalid"))

        assertEquals("gpt-4o-mini-tts", TtsProvider.OPENAI.resolvedModel(""))
        assertEquals("tts-1-hd", TtsProvider.OPENAI.resolvedModel("tts-1-hd"))
        assertEquals("nova", TtsProvider.OPENAI.defaultVoiceId())
        assertEquals("whisper-large-v3-turbo", SttProvider.GROQ.resolvedModel(""))
    }
}
