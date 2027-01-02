package us.snakepit.agynt

import android.content.Context
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.voice.AndroidVoiceEngine
import us.snakepit.agynt.voice.CloudAudioPlayer
import us.snakepit.agynt.voice.CloudSttEngine
import us.snakepit.agynt.voice.CloudTtsEngine
import us.snakepit.agynt.voice.PcmAudioRecorder
import us.snakepit.agynt.voice.PcmCaptureResult
import us.snakepit.agynt.voice.SttEngine
import us.snakepit.agynt.voice.SttListener
import us.snakepit.agynt.voice.SttProvider
import us.snakepit.agynt.voice.TtsEngine
import us.snakepit.agynt.voice.TtsPlaybackListener
import us.snakepit.agynt.voice.TtsProvider
import us.snakepit.agynt.voice.TtsSpeakRequest
import us.snakepit.agynt.voice.VoiceEngineConfig
import us.snakepit.agynt.voice.VoiceEngineRegistry
import us.snakepit.agynt.voice.VoiceOption
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.voice.VoiceRecoveryMode
import us.snakepit.agynt.voice.WavPcmEncoder
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AgyntRobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceEngineRegistryAndFallbackTest {

    private class FakeCloudAudioPlayer : CloudAudioPlayer {
        var lastPlayedBytes: ByteArray? = null
        var lastExtension: String? = null
        var lastSpeed: Float = 1.0f
        var stopCount: Int = 0

        override fun play(
            audioBytes: ByteArray,
            fileExtension: String,
            speed: Float,
            onStarted: () -> Unit,
            onCompleted: (interrupted: Boolean) -> Unit,
            onError: (String) -> Unit,
        ) {
            lastPlayedBytes = audioBytes
            lastExtension = fileExtension
            lastSpeed = speed
            onStarted()
            onCompleted(false)
        }

        override fun stop() {
            stopCount++
        }

        override fun release() = Unit
    }

    private class FakePcmAudioRecorder(
        private val wavBytes: ByteArray = WavPcmEncoder.encodePcm16ToWav(ByteArray(3200) { 0x10 }),
    ) : PcmAudioRecorder {
        override fun captureUtterance(
            isCancelled: () -> Boolean,
            onReady: () -> Unit,
            onRmsLevel: (Float) -> Unit,
            onEndOfSpeech: () -> Unit,
        ): PcmCaptureResult {
            onReady()
            onRmsLevel(0.65f)
            onEndOfSpeech()
            return PcmCaptureResult(wavBytes = wavBytes, hadSpeech = true)
        }
    }

    private fun mockHttpClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    @Test
    fun cloudTtsOpenAiSynthesizesAndPlaysAudio() {
        var capturedRequest: Request? = null
        val client = mockHttpClient { req ->
            capturedRequest = req
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "audio/mpeg")
                .body(byteArrayOf(0x49, 0x44, 0x33, 0x03).toResponseBody("audio/mpeg".toMediaType()))
                .build()
        }
        val player = FakeCloudAudioPlayer()
        val engine = CloudTtsEngine(
            provider = TtsProvider.OPENAI,
            model = "gpt-4o-mini-tts",
            customBaseUrl = "",
            apiKeyProvider = { "sk-test-openai" },
            audioPlayer = player,
            baseHttpClient = client,
        )

        val doneLatch = CountDownLatch(1)
        var startedId: String? = null
        var doneId: String? = null
        engine.speak(
            request = TtsSpeakRequest("Hello neural world", "utt_1", "nova", 1.25f, "gpt-4o-mini-tts"),
            listener = object : TtsPlaybackListener {
                override fun onStart(utteranceId: String) { startedId = utteranceId }
                override fun onDone(utteranceId: String, interrupted: Boolean) {
                    doneId = utteranceId
                    doneLatch.countDown()
                }
                override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) {
                    doneLatch.countDown()
                }
            },
        )

        assertTrue("TTS should complete within timeout", doneLatch.await(3, TimeUnit.SECONDS))
        assertEquals("https://api.openai.com/v1/audio/speech", capturedRequest?.url.toString())
        assertEquals("Bearer sk-test-openai", capturedRequest?.header("Authorization"))
        assertEquals("utt_1", startedId)
        assertEquals("utt_1", doneId)
        assertNotNull(player.lastPlayedBytes)
        assertEquals(4, player.lastPlayedBytes?.size)
        engine.release()
    }

    @Test
    fun cloudTtsGeminiWrapsRawL16PcmInWavHeader() {
        val rawPcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val b64 = Base64.getEncoder().encodeToString(rawPcm)
        val geminiJson = """
            {"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;rate=24000","data":"$b64"}}]}}]}
        """.trimIndent()
        var capturedRequest: Request? = null
        val client = mockHttpClient { req ->
            capturedRequest = req
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .body(geminiJson.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val player = FakeCloudAudioPlayer()
        val engine = CloudTtsEngine(
            provider = TtsProvider.GEMINI,
            model = "gemini-2.5-flash-preview-tts",
            customBaseUrl = "",
            apiKeyProvider = { "AIzaTestKey" },
            audioPlayer = player,
            baseHttpClient = client,
        )

        val doneLatch = CountDownLatch(1)
        engine.speak(
            request = TtsSpeakRequest("Gemini test", "utt_gem", "Kore", 1.15f, "gemini-2.5-flash-preview-tts"),
            listener = object : TtsPlaybackListener {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String, interrupted: Boolean) { doneLatch.countDown() }
                override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) { doneLatch.countDown() }
            },
        )

        assertTrue(doneLatch.await(3, TimeUnit.SECONDS))
        assertEquals("AIzaTestKey", capturedRequest?.header("x-goog-api-key"))
        val played = requireNotNull(player.lastPlayedBytes)
        // Standard 44-byte RIFF/WAVE header + 6 bytes PCM
        assertEquals(50, played.size)
        assertEquals("RIFF", String(played, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(played, 8, 4, Charsets.US_ASCII))
        assertEquals(1.15f, player.lastSpeed, 0.001f)
        engine.release()
    }

    @Test
    fun cloudSttUploadsWavAndDeliversTranscriptAndRms() {
        var capturedUrl: String? = null
        var capturedAuth: String? = null
        val client = mockHttpClient { req ->
            capturedUrl = req.url.toString()
            capturedAuth = req.header("Authorization")
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"text":"deploy the release branch"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }

        val stt = CloudSttEngine(
            provider = SttProvider.GROQ,
            model = "whisper-large-v3-turbo",
            customBaseUrl = "",
            apiKeyProvider = { "gsk_test_key" },
            recorder = FakePcmAudioRecorder(),
            baseHttpClient = client,
        )

        val latch = CountDownLatch(1)
        val rmsUpdates = mutableListOf<Float>()
        val finalTranscript = AtomicReference<String?>(null)
        stt.startListening(
            object : SttListener {
                override fun onReadyForSpeech() = Unit
                override fun onRmsChanged(level: Float) { rmsUpdates.add(level) }
                override fun onPartialResult(text: String) = Unit
                override fun onFinalResult(text: String) {
                    finalTranscript.set(text)
                    latch.countDown()
                }
                override fun onEndOfSpeech() = Unit
                override fun onError(errorCode: Int, message: String, isFallbackEligible: Boolean) {
                    latch.countDown()
                }
            },
        )

        assertTrue(latch.await(3, TimeUnit.SECONDS))
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", capturedUrl)
        assertEquals("Bearer gsk_test_key", capturedAuth)
        assertEquals("deploy the release branch", finalTranscript.get())
        assertTrue(rmsUpdates.any { it > 0.5f })
        stt.release()
    }

    @Test
    fun wavPcmEncoderProducesValidRiffWaveHeader() {
        val pcm = ByteArray(1600) { 0x05 }
        val wav = WavPcmEncoder.encodePcm16ToWav(pcm, sampleRate = 16000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    private fun stubTtsEngine(
        provider: TtsProvider,
        onSpeak: (TtsSpeakRequest, TtsPlaybackListener) -> Boolean,
    ): TtsEngine = object : TtsEngine {
        override val provider = provider
        override val isReady = true
        override fun initialize(onReady: (Boolean) -> Unit) = onReady(true)
        override fun speak(request: TtsSpeakRequest, listener: TtsPlaybackListener): Boolean = onSpeak(request, listener)
        override fun stop() = Unit
        override fun setSpeed(speed: Float) = Unit
        override fun selectVoice(voiceId: String) = Unit
        override fun listVoices(): List<VoiceOption> = provider.defaultVoices
        override fun release() = Unit
    }

    private fun stubSttEngine(
        provider: SttProvider,
        available: Boolean = true,
        onStart: (SttListener) -> Boolean = { true },
    ): SttEngine = object : SttEngine {
        override val provider = provider
        override fun isAvailable(): Boolean = available
        override fun startListening(listener: SttListener): Boolean = onStart(listener)
        override fun stopListening() = Unit
        override fun release() = Unit
    }

    @Test
    fun registryFallsBackToSystemTtsAndEmitsWarningNoticeOnCloudError() {
        var systemSpeakCount = 0
        val systemTts = stubTtsEngine(TtsProvider.SYSTEM) { req, listener ->
            systemSpeakCount++
            listener.onStart(req.utteranceId)
            listener.onDone(req.utteranceId, false)
            true
        }
        val failingCloudTts = stubTtsEngine(TtsProvider.OPENAI) { req, listener ->
            listener.onError(req.utteranceId, "rate limited (HTTP 429)", isFallbackEligible = true)
            true
        }
        val noopStt = stubSttEngine(SttProvider.SYSTEM)

        var fallbackBanner: VoiceRecoveryBannerState? = null
        val registry = VoiceEngineRegistry(
            systemTtsEngine = systemTts,
            systemSttEngine = noopStt,
            cloudTtsFactory = { _, _ -> failingCloudTts },
            cloudSttFactory = { _, _ -> noopStt },
            onFallbackNotice = { fallbackBanner = it },
        )
        registry.configure(
            newConfig = VoiceEngineConfig(
                ttsProvider = TtsProvider.OPENAI,
                systemFallbackEnabled = true,
            ),
            keyProvider = { "sk-key" },
        )

        var doneId: String? = null
        registry.speak(
            request = TtsSpeakRequest("Fallback test", "utt_fb", "nova", 1.0f, "gpt-4o-mini-tts"),
            listener = object : TtsPlaybackListener {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String, interrupted: Boolean) { doneId = utteranceId }
                override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) = Unit
            },
        )

        assertEquals(1, systemSpeakCount)
        assertEquals("utt_fb", doneId)
        assertNotNull(fallbackBanner)
        assertTrue(fallbackBanner!!.isWarning)
        assertEquals(VoiceRecoveryAction.OPEN_VOICE_SETTINGS, fallbackBanner!!.action)
        assertTrue(fallbackBanner!!.message.contains("OpenAI"))
    }

    @Test
    fun registryDoesNotFallBackWhenSystemFallbackDisabled() {
        var systemSpeakCount = 0
        val systemTts = stubTtsEngine(TtsProvider.SYSTEM) { req, listener ->
            systemSpeakCount++
            listener.onDone(req.utteranceId, false)
            true
        }
        val failingCloudTts = stubTtsEngine(TtsProvider.ELEVENLABS) { req, listener ->
            listener.onError(req.utteranceId, "network offline", isFallbackEligible = true)
            true
        }
        val noopStt = stubSttEngine(SttProvider.SYSTEM)

        var fallbackBanner: VoiceRecoveryBannerState? = null
        val registry = VoiceEngineRegistry(
            systemTtsEngine = systemTts,
            systemSttEngine = noopStt,
            cloudTtsFactory = { _, _ -> failingCloudTts },
            cloudSttFactory = { _, _ -> noopStt },
            onFallbackNotice = { fallbackBanner = it },
        )
        registry.configure(
            newConfig = VoiceEngineConfig(
                ttsProvider = TtsProvider.ELEVENLABS,
                systemFallbackEnabled = false,
            ),
            keyProvider = { "xi-key" },
        )

        var errorMsg: String? = null
        registry.speak(
            request = TtsSpeakRequest("No fallback", "utt_nf", "21m00Tcm4TlvDq8ikWAM", 1.0f, "eleven_flash_v2_5"),
            listener = object : TtsPlaybackListener {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String, interrupted: Boolean) = Unit
                override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) {
                    errorMsg = errorMessage
                }
            },
        )

        assertEquals(0, systemSpeakCount)
        assertEquals("network offline", errorMsg)
        assertNull(fallbackBanner)
    }

    @Test
    fun registryFallsBackToSystemSttOnCloudSttError() {
        var systemSttStarted = false
        val systemStt = stubSttEngine(SttProvider.SYSTEM) { listener ->
            systemSttStarted = true
            listener.onFinalResult("fallback transcript")
            true
        }
        val failingCloudStt = stubSttEngine(SttProvider.OPENAI) { listener ->
            listener.onError(SpeechRecognizer.ERROR_NETWORK_TIMEOUT, "timed out", isFallbackEligible = true)
            true
        }
        val noopTts = stubTtsEngine(TtsProvider.SYSTEM) { _, _ -> true }

        var fallbackBanner: VoiceRecoveryBannerState? = null
        val registry = VoiceEngineRegistry(
            systemTtsEngine = noopTts,
            systemSttEngine = systemStt,
            cloudTtsFactory = { _, _ -> noopTts },
            cloudSttFactory = { _, _ -> failingCloudStt },
            onFallbackNotice = { fallbackBanner = it },
        )
        registry.configure(
            newConfig = VoiceEngineConfig(
                sttProvider = SttProvider.OPENAI,
                systemFallbackEnabled = true,
            ),
            keyProvider = { "sk-key" },
        )

        var transcript: String? = null
        registry.startListening(
            mode = VoiceRecoveryMode.VOICE,
            listener = object : SttListener {
                override fun onReadyForSpeech() = Unit
                override fun onRmsChanged(level: Float) = Unit
                override fun onPartialResult(text: String) = Unit
                override fun onFinalResult(text: String) { transcript = text }
                override fun onEndOfSpeech() = Unit
                override fun onError(errorCode: Int, message: String, isFallbackEligible: Boolean) = Unit
            },
        )

        assertTrue(systemSttStarted)
        assertEquals("fallback transcript", transcript)
        assertNotNull(fallbackBanner)
        assertTrue(fallbackBanner!!.isWarning)
    }

    @Test
    fun cloudSttIsAvailableEvenWhenAndroidSystemSpeechRecognizerIsMissing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = AndroidVoiceEngine(
            context = context,
            onVoiceModeUtterance = {},
        ).apply {
            speechAvailabilityChecker = { false }
        }

        assertFalse("System STT should report unavailable when SpeechRecognizer is missing", engine.isRecognitionAvailable())

        engine.updateEngineConfig(
            config = VoiceEngineConfig(
                sttProvider = SttProvider.OPENAI,
                sttModel = "whisper-1",
                systemFallbackEnabled = true,
            ),
            apiKeyProvider = { key -> if (key == "openai") "sk-cloud-stt-key" else null },
        )
        assertTrue("Cloud STT should report available even without Android SpeechRecognizer", engine.isRecognitionAvailable())
        engine.release()
    }
}
