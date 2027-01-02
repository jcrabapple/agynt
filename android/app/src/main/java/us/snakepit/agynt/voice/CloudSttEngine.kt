package us.snakepit.agynt.voice

import android.speech.SpeechRecognizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.SharedClients
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Cloud [SttEngine] supporting OpenAI Whisper, Groq Whisper, and custom OpenAI-compatible
 * `/audio/transcriptions` endpoints. Captures microphone audio via [PcmAudioRecorder],
 * emits RMS levels, detects end-of-speech, uploads WAV via OkHttp multipart POST,
 * and returns the transcript.
 */
class CloudSttEngine(
    override val provider: SttProvider,
    private val model: String,
    private val customBaseUrl: String,
    private val apiKeyProvider: () -> String?,
    private val recorder: PcmAudioRecorder = AndroidAudioRecordPcmRecorder(),
    baseHttpClient: OkHttpClient = SharedClients.okHttp,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agynt-cloud-stt").apply { isDaemon = true }
    },
    private val ownsExecutor: Boolean = true,
) : SttEngine {

    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val cancelled = AtomicBoolean(false)
    private val inFlightCall = AtomicReference<Call?>(null)

    @Volatile
    private var released = false

    override fun isAvailable(): Boolean {
        if (released) return false
        if (provider.requiresApiKey && apiKeyProvider()?.trim().isNullOrEmpty()) return false
        if (provider.requiresBaseUrl && customBaseUrl.trim().isEmpty()) return false
        return true
    }

    override fun startListening(listener: SttListener): Boolean {
        if (released) return false
        stopListening()

        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (provider.requiresApiKey && apiKey.isEmpty()) {
            listener.onError(
                errorCode = SpeechRecognizer.ERROR_CLIENT,
                message = "Missing ${provider.label} API key",
                isFallbackEligible = true,
            )
            return true
        }
        if (provider.requiresBaseUrl && customBaseUrl.trim().isEmpty()) {
            listener.onError(
                errorCode = SpeechRecognizer.ERROR_CLIENT,
                message = "Missing custom STT base URL",
                isFallbackEligible = true,
            )
            return true
        }

        val sessionCancelled = AtomicBoolean(false)
        cancelled.set(false)
        val isStopped = { released || cancelled.get() || sessionCancelled.get() }

        executor.execute {
            if (isStopped()) return@execute
            val capture = try {
                recorder.captureUtterance(
                    isCancelled = isStopped,
                    onReady = {
                        if (!isStopped()) listener.onReadyForSpeech()
                    },
                    onRmsLevel = { level ->
                        if (!isStopped()) listener.onRmsChanged(level)
                    },
                    onEndOfSpeech = {
                        if (!isStopped()) listener.onEndOfSpeech()
                    },
                )
            } catch (t: SecurityException) {
                if (!isStopped()) {
                    listener.onError(
                        errorCode = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                        message = VoiceErrorMapper.PERMISSION_REQUIRED_MESSAGE,
                        isFallbackEligible = false,
                    )
                }
                return@execute
            } catch (t: Throwable) {
                if (!isStopped()) {
                    listener.onError(
                        errorCode = SpeechRecognizer.ERROR_AUDIO,
                        message = t.message?.take(80) ?: "Microphone capture failed",
                        isFallbackEligible = true,
                    )
                }
                return@execute
            }

            if (isStopped()) return@execute
            if (!capture.hadSpeech || capture.wavBytes.isEmpty()) {
                listener.onError(
                    errorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    message = "No speech detected",
                    isFallbackEligible = false,
                )
                return@execute
            }

            val request = try {
                buildTranscriptionRequest(
                    wavBytes = capture.wavBytes,
                    modelName = provider.resolvedModel(model),
                    apiKey = apiKey,
                )
            } catch (t: Throwable) {
                listener.onError(
                    errorCode = SpeechRecognizer.ERROR_CLIENT,
                    message = t.message ?: "Invalid STT endpoint URL",
                    isFallbackEligible = true,
                )
                return@execute
            }

            val call = httpClient.newCall(request)
            inFlightCall.set(call)
            try {
                call.execute().use { response ->
                    inFlightCall.compareAndSet(call, null)
                    if (isStopped()) return@execute
                    if (!response.isSuccessful) {
                        val code = response.code
                        val (errCode, msg) = when (code) {
                            401, 403 -> SpeechRecognizer.ERROR_SERVER to "invalid API key (HTTP $code)"
                            429 -> SpeechRecognizer.ERROR_TOO_MANY_REQUESTS to "rate limited (HTTP 429)"
                            else -> SpeechRecognizer.ERROR_SERVER to "HTTP $code"
                        }
                        listener.onError(errCode, msg, isFallbackEligible = true)
                        return@execute
                    }
                    val bodyText = response.body.string()
                    val transcript = parseTranscript(bodyText)
                    if (isStopped()) return@execute
                    if (transcript.isNotBlank()) {
                        listener.onFinalResult(transcript)
                    } else {
                        listener.onError(
                            errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                            message = "No speech recognized",
                            isFallbackEligible = false,
                        )
                    }
                }
            } catch (e: SocketTimeoutException) {
                inFlightCall.compareAndSet(call, null)
                if (!isStopped()) {
                    listener.onError(
                        errorCode = SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                        message = "transcription timed out",
                        isFallbackEligible = true,
                    )
                }
            } catch (e: IOException) {
                inFlightCall.compareAndSet(call, null)
                if (call.isCanceled() || isStopped()) return@execute
                listener.onError(
                    errorCode = SpeechRecognizer.ERROR_NETWORK,
                    message = e.message?.take(80) ?: "network error",
                    isFallbackEligible = true,
                )
            } catch (t: Throwable) {
                inFlightCall.compareAndSet(call, null)
                if (!isStopped()) {
                    listener.onError(
                        errorCode = SpeechRecognizer.ERROR_SERVER,
                        message = t.message?.take(80) ?: "STT error",
                        isFallbackEligible = true,
                    )
                }
            }
        }
        return true
    }

    override fun stopListening() {
        cancelled.set(true)
        inFlightCall.getAndSet(null)?.cancel()
    }

    override fun release() {
        released = true
        stopListening()
        if (ownsExecutor) {
            runCatching { executor.shutdownNow() }
        }
    }

    internal fun buildTranscriptionRequest(
        wavBytes: ByteArray,
        modelName: String,
        apiKey: String,
    ): Request {
        val url = when (provider) {
            SttProvider.OPENAI -> OPENAI_STT_URL
            SttProvider.GROQ -> GROQ_STT_URL
            SttProvider.CUSTOM -> CloudTtsEngine.normalizeOpenAiCompatibleUrl(
                baseUrl = customBaseUrl,
                suffixPath = "audio/transcriptions",
            )
            SttProvider.SYSTEM -> error("CloudSttEngine cannot be used with SYSTEM provider")
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "speech.wav",
                wavBytes.toRequestBody(WAV_MEDIA_TYPE),
            )
            .addFormDataPart("model", modelName)
            .addFormDataPart("response_format", "json")
            .apply {
                val lang = Locale.getDefault().language
                if (lang.isNotBlank()) {
                    addFormDataPart("language", lang)
                }
            }
            .build()

        return Request.Builder()
            .url(url)
            .apply {
                if (apiKey.isNotBlank()) {
                    header("Authorization", "Bearer $apiKey")
                }
            }
            .post(multipart)
            .build()
    }

    internal fun parseTranscript(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        }.getOrDefault(trimmed)
    }

    companion object {
        private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
        const val OPENAI_STT_URL = "https://api.openai.com/v1/audio/transcriptions"
        const val GROQ_STT_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val READ_TIMEOUT_SECONDS = 20L
        const val WRITE_TIMEOUT_SECONDS = 20L
        const val CALL_TIMEOUT_SECONDS = 35L
    }
}
