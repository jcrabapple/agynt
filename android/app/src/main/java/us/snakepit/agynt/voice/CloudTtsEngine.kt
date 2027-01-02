package us.snakepit.agynt.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.SharedClients
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Cloud neural [TtsEngine] supporting OpenAI, ElevenLabs, Gemini, Groq,
 * and custom OpenAI-compatible `/audio/speech` endpoints over OkHttp.
 */
class CloudTtsEngine(
    override val provider: TtsProvider,
    private val model: String,
    private val customBaseUrl: String,
    private val apiKeyProvider: () -> String?,
    private val audioPlayer: CloudAudioPlayer,
    baseHttpClient: OkHttpClient = SharedClients.okHttp,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agynt-cloud-tts").apply { isDaemon = true }
    },
    private val ownsExecutor: Boolean = true,
) : TtsEngine {

    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val inFlightCall = AtomicReference<Call?>(null)

    @Volatile
    private var activeUtteranceId: String? = null

    @Volatile
    private var selectedVoiceId: String? = provider.defaultVoiceId()

    @Volatile
    private var currentSpeed: Float = 1.0f

    @Volatile
    private var released: Boolean = false

    override val isReady: Boolean
        get() = !released

    override fun initialize(onReady: (Boolean) -> Unit) {
        onReady(!released)
    }

    override fun speak(request: TtsSpeakRequest, listener: TtsPlaybackListener): Boolean {
        if (released) return false
        stop()

        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (provider.requiresApiKey && apiKey.isEmpty()) {
            listener.onError(
                utteranceId = request.utteranceId,
                errorMessage = "Missing API key",
                isFallbackEligible = true,
            )
            return true
        }
        if (provider.requiresBaseUrl && customBaseUrl.trim().isEmpty()) {
            listener.onError(
                utteranceId = request.utteranceId,
                errorMessage = "Missing custom base URL",
                isFallbackEligible = true,
            )
            return true
        }

        val voiceId = request.voiceId?.takeIf { it.isNotBlank() }
            ?: selectedVoiceId
            ?: provider.defaultVoiceId()
            ?: "alloy"
        val effectiveModel = request.model.trim().ifEmpty { provider.resolvedModel(model) }
        val speed = request.speed.coerceIn(0.75f, 2.0f)
        activeUtteranceId = request.utteranceId

        val httpRequest = try {
            buildHttpRequest(
                text = request.text,
                voiceId = voiceId,
                modelName = effectiveModel,
                speed = speed,
                apiKey = apiKey,
            )
        } catch (t: Throwable) {
            activeUtteranceId = null
            listener.onError(
                utteranceId = request.utteranceId,
                errorMessage = t.message ?: "Invalid TTS endpoint configuration",
                isFallbackEligible = true,
            )
            return true
        }

        executor.execute {
            if (released || activeUtteranceId != request.utteranceId) return@execute
            val call = httpClient.newCall(httpRequest)
            inFlightCall.set(call)
            try {
                call.execute().use { response ->
                    inFlightCall.compareAndSet(call, null)
                    if (released || activeUtteranceId != request.utteranceId) return@execute
                    if (!response.isSuccessful) {
                        val statusCode = response.code
                        val shortErr = when (statusCode) {
                            401, 403 -> "invalid API key (HTTP $statusCode)"
                            429 -> "rate limited (HTTP 429)"
                            else -> "HTTP $statusCode"
                        }
                        if (activeUtteranceId == request.utteranceId) {
                            activeUtteranceId = null
                            listener.onError(request.utteranceId, shortErr, isFallbackEligible = true)
                        }
                        return@execute
                    }
                    val bodyBytes = response.body.bytes()
                    if (bodyBytes.isEmpty()) {
                        if (activeUtteranceId == request.utteranceId) {
                            activeUtteranceId = null
                            listener.onError(request.utteranceId, "empty audio response", isFallbackEligible = true)
                        }
                        return@execute
                    }

                    val (playableBytes, extension) = decodeProviderAudio(
                        bodyBytes = bodyBytes,
                        contentType = response.header("Content-Type").orEmpty(),
                    )
                    if (released || activeUtteranceId != request.utteranceId) return@execute

                    // Providers that already apply speed server-side (OpenAI/Custom) play at 1.0f
                    val playbackSpeed = when (provider) {
                        TtsProvider.OPENAI, TtsProvider.CUSTOM -> 1.0f
                        else -> speed
                    }
                    audioPlayer.play(
                        audioBytes = playableBytes,
                        fileExtension = extension,
                        speed = playbackSpeed,
                        onStarted = {
                            if (!released && activeUtteranceId == request.utteranceId) {
                                listener.onStart(request.utteranceId)
                            }
                        },
                        onCompleted = { interrupted ->
                            if (activeUtteranceId == request.utteranceId) {
                                activeUtteranceId = null
                            }
                            listener.onDone(request.utteranceId, interrupted = interrupted)
                        },
                        onError = { errMsg ->
                            if (activeUtteranceId == request.utteranceId) {
                                activeUtteranceId = null
                                listener.onError(request.utteranceId, errMsg, isFallbackEligible = true)
                            }
                        },
                    )
                }
            } catch (e: SocketTimeoutException) {
                inFlightCall.compareAndSet(call, null)
                if (activeUtteranceId == request.utteranceId) {
                    activeUtteranceId = null
                    listener.onError(request.utteranceId, "request timed out", isFallbackEligible = true)
                }
            } catch (e: IOException) {
                inFlightCall.compareAndSet(call, null)
                if (call.isCanceled() || activeUtteranceId != request.utteranceId) {
                    return@execute
                }
                activeUtteranceId = null
                listener.onError(
                    request.utteranceId,
                    e.message?.take(80) ?: "network error",
                    isFallbackEligible = true,
                )
            } catch (t: Throwable) {
                inFlightCall.compareAndSet(call, null)
                if (activeUtteranceId == request.utteranceId) {
                    activeUtteranceId = null
                    listener.onError(
                        request.utteranceId,
                        t.message?.take(80) ?: "TTS error",
                        isFallbackEligible = true,
                    )
                }
            }
        }
        return true
    }

    override fun stop() {
        activeUtteranceId = null
        inFlightCall.getAndSet(null)?.cancel()
        audioPlayer.stop()
    }

    override fun setSpeed(speed: Float) {
        currentSpeed = speed.coerceIn(0.75f, 2.0f)
    }

    override fun selectVoice(voiceId: String) {
        if (voiceId.isNotBlank()) {
            selectedVoiceId = voiceId
        }
    }

    override fun listVoices(): List<VoiceOption> = provider.defaultVoices

    override fun release() {
        released = true
        stop()
        audioPlayer.release()
        if (ownsExecutor) {
            runCatching { executor.shutdownNow() }
        }
    }

    internal fun buildHttpRequest(
        text: String,
        voiceId: String,
        modelName: String,
        speed: Float,
        apiKey: String,
    ): Request = when (provider) {
        TtsProvider.OPENAI -> {
            val payload = buildJsonObject {
                put("model", modelName)
                put("input", text)
                put("voice", voiceId)
                put("speed", speed.toDouble())
                put("response_format", "mp3")
            }.toString()
            Request.Builder()
                .url(OPENAI_TTS_URL)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        TtsProvider.ELEVENLABS -> {
            val payload = buildJsonObject {
                put("text", text)
                put("model_id", modelName)
            }.toString()
            Request.Builder()
                .url("$ELEVENLABS_TTS_BASE_URL/$voiceId")
                .header("xi-api-key", apiKey)
                .header("Accept", "audio/mpeg")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        TtsProvider.GEMINI -> {
            val payload = buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(buildJsonObject { put("text", text) })
                                    },
                                )
                            },
                        )
                    },
                )
                put(
                    "generationConfig",
                    buildJsonObject {
                        put(
                            "responseModalities",
                            buildJsonArray {
                                add(JsonPrimitive("AUDIO"))
                            },
                        )
                        put(
                            "speechConfig",
                            buildJsonObject {
                                put(
                                    "voiceConfig",
                                    buildJsonObject {
                                        put(
                                            "prebuiltVoiceConfig",
                                            buildJsonObject {
                                                put("voiceName", voiceId)
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString()
            Request.Builder()
                .url("$GEMINI_MODELS_BASE_URL/$modelName:generateContent")
                .header("x-goog-api-key", apiKey)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        TtsProvider.GROQ -> {
            val payload = buildJsonObject {
                put("model", modelName)
                put("input", text)
                put("voice", voiceId)
                put("response_format", "wav")
            }.toString()
            Request.Builder()
                .url(GROQ_TTS_URL)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        TtsProvider.CUSTOM -> {
            val endpoint = normalizeOpenAiCompatibleUrl(customBaseUrl, "audio/speech")
            val payload = buildJsonObject {
                put("model", modelName)
                put("input", text)
                put("voice", voiceId)
                put("speed", speed.toDouble())
                put("response_format", "mp3")
            }.toString()
            Request.Builder()
                .url(endpoint)
                .apply {
                    if (apiKey.isNotBlank()) {
                        header("Authorization", "Bearer $apiKey")
                    }
                }
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        TtsProvider.SYSTEM -> error("CloudTtsEngine cannot be used with SYSTEM provider")
    }

    internal fun decodeProviderAudio(
        bodyBytes: ByteArray,
        contentType: String,
    ): Pair<ByteArray, String> {
        if (provider == TtsProvider.GEMINI) {
            val root = json.parseToJsonElement(String(bodyBytes, Charsets.UTF_8)).jsonObject
            val candidates = root["candidates"]?.jsonArray
            val parts = candidates?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
            val inlineData: JsonObject? = parts
                ?.mapNotNull { it.jsonObject["inlineData"]?.jsonObject }
                ?.firstOrNull()
            val b64Data = inlineData?.get("data")?.jsonPrimitive?.contentOrNull
                ?: throw IllegalStateException("Gemini response did not include audio data")
            val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(java.util.Locale.US)
            val decoded = Base64.getDecoder().decode(b64Data)
            return if (mimeType.contains("l16") || mimeType.contains("pcm")) {
                val rateMatch = Regex("rate=(\\d+)").find(mimeType)
                val sampleRate = rateMatch?.groupValues?.get(1)?.toIntOrNull() ?: 24_000
                WavPcmEncoder.encodePcm16ToWav(decoded, sampleRate = sampleRate) to "wav"
            } else if (mimeType.contains("wav")) {
                decoded to "wav"
            } else {
                decoded to "mp3"
            }
        }

        val lowerType = contentType.lowercase(java.util.Locale.US)
        val ext = when {
            lowerType.contains("wav") || provider == TtsProvider.GROQ -> "wav"
            lowerType.contains("ogg") || lowerType.contains("opus") -> "ogg"
            else -> "mp3"
        }
        return bodyBytes to ext
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val OPENAI_TTS_URL = "https://api.openai.com/v1/audio/speech"
        const val ELEVENLABS_TTS_BASE_URL = "https://api.elevenlabs.io/v1/text-to-speech"
        const val GEMINI_MODELS_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val GROQ_TTS_URL = "https://api.groq.com/openai/v1/audio/speech"
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val READ_TIMEOUT_SECONDS = 20L
        const val WRITE_TIMEOUT_SECONDS = 15L
        const val CALL_TIMEOUT_SECONDS = 30L

        internal fun normalizeOpenAiCompatibleUrl(baseUrl: String, suffixPath: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            require(clean.startsWith("https://") || clean.startsWith("http://")) {
                "Custom base URL must start with http:// or https://"
            }
            val cleanSuffix = suffixPath.trimStart('/')
            return if (clean.endsWith("/$cleanSuffix")) {
                clean
            } else {
                "$clean/$cleanSuffix"
            }
        }
    }
}
