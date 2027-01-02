package us.snakepit.agynt.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

data class TtsSpeakRequest(
    val text: String,
    val utteranceId: String,
    val voiceId: String?,
    val speed: Float,
    val model: String,
)

interface TtsPlaybackListener {
    fun onStart(utteranceId: String)
    fun onDone(utteranceId: String, interrupted: Boolean = false)
    fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean)
}

interface TtsEngine {
    val provider: TtsProvider
    val isReady: Boolean
    fun initialize(onReady: (Boolean) -> Unit)
    fun speak(request: TtsSpeakRequest, listener: TtsPlaybackListener): Boolean
    fun stop()
    fun setSpeed(speed: Float)
    fun selectVoice(voiceId: String)
    fun listVoices(): List<VoiceOption>
    fun release()
}

interface SttListener {
    fun onReadyForSpeech()
    fun onRmsChanged(level: Float)
    fun onPartialResult(text: String)
    fun onFinalResult(text: String)
    fun onEndOfSpeech()
    fun onError(errorCode: Int, message: String, isFallbackEligible: Boolean)
}

interface SttEngine {
    val provider: SttProvider
    fun isAvailable(): Boolean
    fun startListening(listener: SttListener): Boolean
    fun stopListening()
    fun release()
}

interface CloudAudioPlayer {
    fun play(
        audioBytes: ByteArray,
        fileExtension: String,
        speed: Float,
        onStarted: () -> Unit,
        onCompleted: (interrupted: Boolean) -> Unit,
        onError: (String) -> Unit,
    )
    fun stop()
    fun release()
}

class MediaPlayerCloudAudioPlayer(
    private val cacheDir: File,
) : CloudAudioPlayer {
    private val lock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var activeTempFile: File? = null
    private var activeCompletion: ((Boolean) -> Unit)? = null

    override fun play(
        audioBytes: ByteArray,
        fileExtension: String,
        speed: Float,
        onStarted: () -> Unit,
        onCompleted: (interrupted: Boolean) -> Unit,
        onError: (String) -> Unit,
    ) {
        stopInternal(notifyInterrupted = true)
        val ext = fileExtension.trim().trimStart('.').ifEmpty { "mp3" }
        val tempFile = try {
            cacheDir.mkdirs()
            File.createTempFile("agynt_tts_", ".$ext", cacheDir).apply {
                writeBytes(audioBytes)
            }
        } catch (t: Throwable) {
            onError("Failed to buffer TTS audio: ${t.message ?: "I/O error"}")
            return
        }

        val player = MediaPlayer()
        synchronized(lock) {
            mediaPlayer = player
            activeTempFile = tempFile
            activeCompletion = onCompleted
        }
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            player.setAudioAttributes(attrs)
            player.setDataSource(tempFile.absolutePath)
            player.setOnCompletionListener {
                val cb = clearPlayerIfSame(player)
                cb?.invoke(false)
            }
            player.setOnErrorListener { _, what, extra ->
                clearPlayerIfSame(player)
                onError("Audio playback failed ($what/$extra).")
                true
            }
            player.prepare()
            val clampedSpeed = speed.coerceIn(0.75f, 2.0f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && kotlin.math.abs(clampedSpeed - 1.0f) > 0.02f) {
                runCatching {
                    player.playbackParams = PlaybackParams().setSpeed(clampedSpeed)
                }
            }
            synchronized(lock) {
                if (mediaPlayer !== player) {
                    runCatching { player.release() }
                    runCatching { tempFile.delete() }
                    return
                }
            }
            onStarted()
            player.start()
        } catch (t: Throwable) {
            clearPlayerIfSame(player)
            onError("Unable to play cloud audio: ${t.message ?: "codec error"}")
        }
    }

    override fun stop() {
        stopInternal(notifyInterrupted = true)
    }

    override fun release() {
        stopInternal(notifyInterrupted = false)
    }

    private fun stopInternal(notifyInterrupted: Boolean) {
        val player: MediaPlayer?
        val tempFile: File?
        val cb: ((Boolean) -> Unit)?
        synchronized(lock) {
            player = mediaPlayer
            tempFile = activeTempFile
            cb = activeCompletion
            mediaPlayer = null
            activeTempFile = null
            activeCompletion = null
        }
        if (player != null) {
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
        runCatching { tempFile?.delete() }
        if (notifyInterrupted) {
            cb?.invoke(true)
        }
    }

    private fun clearPlayerIfSame(target: MediaPlayer): ((Boolean) -> Unit)? {
        val tempFile: File?
        val cb: ((Boolean) -> Unit)?
        synchronized(lock) {
            if (mediaPlayer !== target) return null
            mediaPlayer = null
            tempFile = activeTempFile
            activeTempFile = null
            cb = activeCompletion
            activeCompletion = null
        }
        runCatching { target.release() }
        runCatching { tempFile?.delete() }
        return cb
    }
}

data class PcmCaptureResult(
    val wavBytes: ByteArray,
    val hadSpeech: Boolean,
)

interface PcmAudioRecorder {
    fun captureUtterance(
        isCancelled: () -> Boolean,
        onReady: () -> Unit,
        onRmsLevel: (Float) -> Unit,
        onEndOfSpeech: () -> Unit,
    ): PcmCaptureResult
}

object WavPcmEncoder {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    fun encodePcm16ToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcmBytes.size
        val chunkSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        val out = ByteArray(44 + dataSize)
        System.arraycopy(header, 0, out, 0, 44)
        System.arraycopy(pcmBytes, 0, out, 44, dataSize)
        return out
    }
}

/**
 * Captures 16kHz mono PCM-16 audio from Android [AudioRecord] with energy-based
 * RMS metering and automatic end-of-speech silence detection.
 */
class AndroidAudioRecordPcmRecorder(
    private val sampleRateHz: Int = WavPcmEncoder.SAMPLE_RATE_HZ,
    private val speechRmsThreshold: Float = 0.045f,
    private val trailingSilenceMs: Long = 1_400L,
    private val initialNoSpeechTimeoutMs: Long = 6_500L,
    private val maxUtteranceMs: Long = 45_000L,
) : PcmAudioRecorder {

    @Suppress("MissingPermission")
    override fun captureUtterance(
        isCancelled: () -> Boolean,
        onReady: () -> Unit,
        onRmsLevel: (Float) -> Unit,
        onEndOfSpeech: () -> Unit,
    ): PcmCaptureResult {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            throw IllegalStateException("Microphone AudioRecord is unavailable on this device.")
        }
        val bufferSize = maxOf(minBuf * 2, sampleRateHz / 5 * 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            throw IllegalStateException("Couldn't initialize microphone capture.")
        }

        val pcmOut = ByteArrayOutputStream()
        val shortBuf = ShortArray(sampleRateHz / 20) // 50ms chunks
        val byteBuf = ByteArray(shortBuf.size * 2)
        val startedAtMs = System.currentTimeMillis()
        var speechDetected = false
        var lastSpeechAtMs = startedAtMs

        try {
            recorder.startRecording()
            onReady()
            while (!isCancelled()) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read < 0) {
                    throw IllegalStateException("Microphone read failed ($read).")
                }
                if (read == 0) continue

                var sumSq = 0.0
                for (i in 0 until read) {
                    val sample = shortBuf[i].toInt()
                    val norm = sample / 32768.0
                    sumSq += norm * norm
                    byteBuf[i * 2] = (sample and 0xFF).toByte()
                    byteBuf[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
                }
                pcmOut.write(byteBuf, 0, read * 2)

                val rms = sqrt(sumSq / read).toFloat()
                val visualLevel = (rms * 5.0f).coerceIn(0f, 1f)
                onRmsLevel(visualLevel)

                val now = System.currentTimeMillis()
                if (rms >= speechRmsThreshold) {
                    speechDetected = true
                    lastSpeechAtMs = now
                }
                if (speechDetected && now - lastSpeechAtMs >= trailingSilenceMs) {
                    break
                }
                if (!speechDetected && now - startedAtMs >= initialNoSpeechTimeoutMs) {
                    break
                }
                if (now - startedAtMs >= maxUtteranceMs) {
                    break
                }
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            onRmsLevel(0f)
            onEndOfSpeech()
        }

        val pcmBytes = pcmOut.toByteArray()
        val wavBytes = if (speechDetected && pcmBytes.isNotEmpty()) {
            WavPcmEncoder.encodePcm16ToWav(pcmBytes, sampleRate = sampleRateHz)
        } else {
            ByteArray(0)
        }
        return PcmCaptureResult(wavBytes = wavBytes, hadSpeech = speechDetected && wavBytes.isNotEmpty())
    }
}

/**
 * Coordinates active TTS and STT engines with automatic fallback to Android system engines
 * when cloud calls fail or time out and [VoiceEngineConfig.systemFallbackEnabled] is true.
 */
class VoiceEngineRegistry(
    private val systemTtsEngine: TtsEngine,
    private val systemSttEngine: SttEngine,
    private val cloudTtsFactory: (VoiceEngineConfig, () -> String?) -> TtsEngine,
    private val cloudSttFactory: (VoiceEngineConfig, () -> String?) -> SttEngine,
    private val onFallbackNotice: (VoiceRecoveryBannerState) -> Unit = {},
) {
    @Volatile
    var config: VoiceEngineConfig = VoiceEngineConfig()
        private set

    @Volatile
    private var apiKeyProvider: (String) -> String? = { null }

    private var activeCloudTts: TtsEngine? = null
    private var activeCloudStt: SttEngine? = null

    fun configure(
        newConfig: VoiceEngineConfig,
        keyProvider: (String) -> String?,
    ) {
        val ttsChanged = config.ttsProvider != newConfig.ttsProvider ||
            config.ttsModel != newConfig.ttsModel ||
            config.ttsCustomBaseUrl != newConfig.ttsCustomBaseUrl
        val sttChanged = config.sttProvider != newConfig.sttProvider ||
            config.sttModel != newConfig.sttModel ||
            config.sttCustomBaseUrl != newConfig.sttCustomBaseUrl

        config = newConfig
        apiKeyProvider = keyProvider

        if (ttsChanged) {
            activeCloudTts?.release()
            activeCloudTts = null
        }
        if (sttChanged) {
            activeCloudStt?.release()
            activeCloudStt = null
        }
    }

    fun hasApiKeyFor(provider: TtsProvider): Boolean {
        if (!provider.requiresApiKey) return true
        return !apiKeyProvider(provider.vaultKey).isNullOrBlank()
    }

    fun hasApiKeyFor(provider: SttProvider): Boolean {
        if (!provider.requiresApiKey) return true
        return !apiKeyProvider(provider.vaultKey).isNullOrBlank()
    }

    fun isActiveTtsCloud(): Boolean = config.ttsProvider != TtsProvider.SYSTEM

    fun isActiveSttCloud(): Boolean = config.sttProvider != SttProvider.SYSTEM

    fun activeTtsEngine(): TtsEngine {
        val provider = config.ttsProvider
        if (provider == TtsProvider.SYSTEM) return systemTtsEngine
        return activeCloudTts ?: cloudTtsFactory(config) {
            if (provider.vaultKey.isEmpty()) null else apiKeyProvider(provider.vaultKey)
        }.also { activeCloudTts = it }
    }

    fun activeSttEngine(): SttEngine {
        val provider = config.sttProvider
        if (provider == SttProvider.SYSTEM) return systemSttEngine
        return activeCloudStt ?: cloudSttFactory(config) {
            if (provider.vaultKey.isEmpty()) null else apiKeyProvider(provider.vaultKey)
        }.also { activeCloudStt = it }
    }

    fun isRecognitionAvailable(): Boolean {
        val active = activeSttEngine()
        if (active.isAvailable()) return true
        if (config.sttProvider != SttProvider.SYSTEM && config.systemFallbackEnabled) {
            return systemSttEngine.isAvailable()
        }
        return false
    }

    fun listVoicesForActiveTts(): List<VoiceOption> = activeTtsEngine().listVoices()

    fun speak(
        request: TtsSpeakRequest,
        listener: TtsPlaybackListener,
    ): Boolean {
        val engine = activeTtsEngine()
        if (engine.provider == TtsProvider.SYSTEM) {
            return engine.speak(request, listener)
        }

        val fallbackTriggered = AtomicBoolean(false)
        val wrappingListener = object : TtsPlaybackListener {
            override fun onStart(utteranceId: String) = listener.onStart(utteranceId)
            override fun onDone(utteranceId: String, interrupted: Boolean) = listener.onDone(utteranceId, interrupted)
            override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) {
                if (isFallbackEligible && config.systemFallbackEnabled && fallbackTriggered.compareAndSet(false, true)) {
                    emitFallbackBanner(
                        message = "${engine.provider.label} TTS unavailable ($errorMessage). Switched to Android System voice.",
                        mode = VoiceRecoveryMode.VOICE,
                    )
                    fallbackSpeakOnSystem(request, listener)
                } else {
                    listener.onError(utteranceId, errorMessage, isFallbackEligible = false)
                }
            }
        }

        val started = engine.speak(request, wrappingListener)
        if (!started && config.systemFallbackEnabled && fallbackTriggered.compareAndSet(false, true)) {
            emitFallbackBanner(
                message = "${engine.provider.label} TTS unavailable. Switched to Android System voice.",
                mode = VoiceRecoveryMode.VOICE,
            )
            return fallbackSpeakOnSystem(request, listener)
        }
        return started
    }

    private fun fallbackSpeakOnSystem(
        request: TtsSpeakRequest,
        listener: TtsPlaybackListener,
    ): Boolean {
        if (!systemTtsEngine.isReady) {
            systemTtsEngine.initialize { ready ->
                if (ready) {
                    val ok = systemTtsEngine.speak(request.copy(voiceId = null), listener)
                    if (!ok) {
                        listener.onError(request.utteranceId, VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE, false)
                    }
                } else {
                    listener.onError(request.utteranceId, VoiceErrorMapper.TTS_INIT_FAILED_MESSAGE, false)
                }
            }
            return true
        }
        return systemTtsEngine.speak(request.copy(voiceId = null), listener)
    }

    fun startListening(
        mode: VoiceRecoveryMode,
        listener: SttListener,
    ): Boolean {
        val engine = activeSttEngine()
        if (engine.provider == SttProvider.SYSTEM) {
            return engine.startListening(listener)
        }

        if (!engine.isAvailable()) {
            if (config.systemFallbackEnabled && systemSttEngine.isAvailable()) {
                emitFallbackBanner(
                    message = "${engine.provider.label} STT needs configuration. Using Android System dictation.",
                    mode = mode,
                )
                return systemSttEngine.startListening(listener)
            }
            listener.onError(
                errorCode = android.speech.SpeechRecognizer.ERROR_CLIENT,
                message = "${engine.provider.label} STT is not configured. Add an API key in Voice Engines settings.",
                isFallbackEligible = false,
            )
            return false
        }

        val fallbackTriggered = AtomicBoolean(false)
        val wrappingListener = object : SttListener {
            override fun onReadyForSpeech() = listener.onReadyForSpeech()
            override fun onRmsChanged(level: Float) = listener.onRmsChanged(level)
            override fun onPartialResult(text: String) = listener.onPartialResult(text)
            override fun onFinalResult(text: String) = listener.onFinalResult(text)
            override fun onEndOfSpeech() = listener.onEndOfSpeech()
            override fun onError(errorCode: Int, message: String, isFallbackEligible: Boolean) {
                if (isFallbackEligible &&
                    config.systemFallbackEnabled &&
                    systemSttEngine.isAvailable() &&
                    fallbackTriggered.compareAndSet(false, true)
                ) {
                    engine.stopListening()
                    emitFallbackBanner(
                        message = "${engine.provider.label} STT failed ($message). Switched to Android System speech.",
                        mode = mode,
                    )
                    if (!systemSttEngine.startListening(listener)) {
                        listener.onError(errorCode, message, isFallbackEligible = false)
                    }
                } else {
                    listener.onError(errorCode, message, isFallbackEligible = false)
                }
            }
        }

        val started = engine.startListening(wrappingListener)
        if (!started &&
            config.systemFallbackEnabled &&
            systemSttEngine.isAvailable() &&
            fallbackTriggered.compareAndSet(false, true)
        ) {
            emitFallbackBanner(
                message = "${engine.provider.label} STT unavailable. Switched to Android System speech.",
                mode = mode,
            )
            return systemSttEngine.startListening(listener)
        }
        return started
    }

    fun stopSpeaking() {
        activeCloudTts?.stop()
        systemTtsEngine.stop()
    }

    fun stopListening() {
        activeCloudStt?.stopListening()
        systemSttEngine.stopListening()
    }

    fun release() {
        activeCloudTts?.release()
        activeCloudTts = null
        activeCloudStt?.release()
        activeCloudStt = null
        systemTtsEngine.release()
        systemSttEngine.release()
    }

    private fun emitFallbackBanner(message: String, mode: VoiceRecoveryMode) {
        onFallbackNotice(
            VoiceRecoveryBannerState(
                message = message,
                action = VoiceRecoveryAction.OPEN_VOICE_SETTINGS,
                mode = mode,
                actionLabel = "Voice Settings",
                isWarning = true,
            ),
        )
    }
}
