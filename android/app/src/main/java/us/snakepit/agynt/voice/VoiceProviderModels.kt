package us.snakepit.agynt.voice

import androidx.compose.runtime.Immutable

enum class TtsProvider(
    val storageKey: String,
    val label: String,
    val vaultKey: String,
    val defaultModel: String,
    val availableModels: List<String>,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
    val defaultVoices: List<VoiceOption>,
) {
    SYSTEM(
        storageKey = "system",
        label = "System",
        vaultKey = "",
        defaultModel = "android-tts",
        availableModels = listOf("android-tts"),
        requiresApiKey = false,
        requiresBaseUrl = false,
        defaultVoices = emptyList(),
    ),
    OPENAI(
        storageKey = "openai",
        label = "OpenAI",
        vaultKey = "openai",
        defaultModel = "gpt-4o-mini-tts",
        availableModels = listOf("gpt-4o-mini-tts", "tts-1-hd", "tts-1"),
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultVoices = listOf(
            VoiceOption("nova", "Nova (Neural)", "en-US"),
            VoiceOption("alloy", "Alloy (Neural)", "en-US"),
            VoiceOption("ash", "Ash (Neural)", "en-US"),
            VoiceOption("coral", "Coral (Neural)", "en-US"),
            VoiceOption("echo", "Echo (Neural)", "en-US"),
            VoiceOption("fable", "Fable (Neural)", "en-GB"),
            VoiceOption("onyx", "Onyx (Neural)", "en-US"),
            VoiceOption("sage", "Sage (Neural)", "en-US"),
            VoiceOption("shimmer", "Shimmer (Neural)", "en-US"),
        ),
    ),
    ELEVENLABS(
        storageKey = "elevenlabs",
        label = "ElevenLabs",
        vaultKey = "elevenlabs",
        defaultModel = "eleven_flash_v2_5",
        availableModels = listOf("eleven_flash_v2_5", "eleven_turbo_v2_5", "eleven_multilingual_v2"),
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultVoices = listOf(
            VoiceOption("21m00Tcm4TlvDq8ikWAM", "Rachel (Neural)", "en-US"),
            VoiceOption("EXAVITQu4vr4xnSDxMaL", "Bella (Neural)", "en-US"),
            VoiceOption("ErXwobaYiN019PkySvjV", "Antoni (Neural)", "en-US"),
            VoiceOption("MF3mGyEYCl7XYWbV9V6O", "Elli (Neural)", "en-US"),
            VoiceOption("TxGEqnHWrfWFTfGW9XjX", "Josh (Neural)", "en-US"),
            VoiceOption("pNInz6obpgDQGcFmaJgB", "Adam (Neural)", "en-US"),
        ),
    ),
    GEMINI(
        storageKey = "gemini",
        label = "Gemini",
        vaultKey = "gemini",
        defaultModel = "gemini-2.5-flash-preview-tts",
        availableModels = listOf("gemini-2.5-flash-preview-tts", "gemini-2.5-pro-preview-tts"),
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultVoices = listOf(
            VoiceOption("Kore", "Kore (Neural)", "en-US"),
            VoiceOption("Puck", "Puck (Neural)", "en-US"),
            VoiceOption("Zephyr", "Zephyr (Neural)", "en-US"),
            VoiceOption("Aoede", "Aoede (Neural)", "en-US"),
            VoiceOption("Charon", "Charon (Neural)", "en-US"),
            VoiceOption("Fenrir", "Fenrir (Neural)", "en-US"),
            VoiceOption("Leda", "Leda (Neural)", "en-US"),
            VoiceOption("Orus", "Orus (Neural)", "en-US"),
        ),
    ),
    GROQ(
        storageKey = "groq",
        label = "Groq",
        vaultKey = "groq",
        defaultModel = "playai-tts",
        availableModels = listOf("playai-tts", "playai-tts-arabic"),
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultVoices = listOf(
            VoiceOption("Fritz-PlayAI", "Fritz (Neural)", "en-US"),
            VoiceOption("Arista-PlayAI", "Arista (Neural)", "en-US"),
            VoiceOption("Atlas-PlayAI", "Atlas (Neural)", "en-US"),
            VoiceOption("Celeste-PlayAI", "Celeste (Neural)", "en-US"),
            VoiceOption("Cheyenne-PlayAI", "Cheyenne (Neural)", "en-US"),
            VoiceOption("Chip-PlayAI", "Chip (Neural)", "en-US"),
        ),
    ),
    CUSTOM(
        storageKey = "custom",
        label = "Custom",
        vaultKey = "custom_tts",
        defaultModel = "tts-1",
        availableModels = listOf("tts-1", "gpt-4o-mini-tts"),
        requiresApiKey = false,
        requiresBaseUrl = true,
        defaultVoices = listOf(
            VoiceOption("alloy", "Alloy", "en-US"),
            VoiceOption("nova", "Nova", "en-US"),
            VoiceOption("echo", "Echo", "en-US"),
            VoiceOption("shimmer", "Shimmer", "en-US"),
        ),
    ),
    ;

    fun resolvedModel(configuredModel: String): String =
        configuredModel.trim().ifEmpty { defaultModel }

    fun defaultVoiceId(): String? = defaultVoices.firstOrNull()?.id

    companion object {
        fun fromStorage(raw: String?): TtsProvider =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: SYSTEM

        /** Ordered for UI chip bars: cloud neural providers first, then System. */
        val displayOrder: List<TtsProvider> = listOf(
            OPENAI,
            ELEVENLABS,
            GEMINI,
            GROQ,
            CUSTOM,
            SYSTEM,
        )
    }
}

enum class SttProvider(
    val storageKey: String,
    val label: String,
    val chipLabel: String,
    val vaultKey: String,
    val defaultModel: String,
    val availableModels: List<String>,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
) {
    SYSTEM(
        storageKey = "system",
        label = "System",
        chipLabel = "System",
        vaultKey = "",
        defaultModel = "android-stt",
        availableModels = listOf("android-stt"),
        requiresApiKey = false,
        requiresBaseUrl = false,
    ),
    OPENAI(
        storageKey = "openai",
        label = "OpenAI",
        chipLabel = "OpenAI Whisper",
        vaultKey = "openai",
        defaultModel = "whisper-1",
        availableModels = listOf("whisper-1", "gpt-4o-mini-transcribe", "gpt-4o-transcribe"),
        requiresApiKey = true,
        requiresBaseUrl = false,
    ),
    GROQ(
        storageKey = "groq",
        label = "Groq",
        chipLabel = "Groq Whisper",
        vaultKey = "groq",
        defaultModel = "whisper-large-v3-turbo",
        availableModels = listOf("whisper-large-v3-turbo", "whisper-large-v3", "distil-whisper-large-v3-en"),
        requiresApiKey = true,
        requiresBaseUrl = false,
    ),
    CUSTOM(
        storageKey = "custom",
        label = "Custom",
        chipLabel = "Custom",
        vaultKey = "custom_stt",
        defaultModel = "whisper-1",
        availableModels = listOf("whisper-1"),
        requiresApiKey = false,
        requiresBaseUrl = true,
    ),
    ;

    fun resolvedModel(configuredModel: String): String =
        configuredModel.trim().ifEmpty { defaultModel }

    companion object {
        fun fromStorage(raw: String?): SttProvider =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: SYSTEM

        val displayOrder: List<SttProvider> = listOf(
            OPENAI,
            GROQ,
            CUSTOM,
            SYSTEM,
        )
    }
}

@Immutable
data class VoiceEngineConfig(
    val ttsProvider: TtsProvider = TtsProvider.SYSTEM,
    val ttsModel: String = "",
    val ttsCustomBaseUrl: String = "",
    val sttProvider: SttProvider = SttProvider.SYSTEM,
    val sttModel: String = "",
    val sttCustomBaseUrl: String = "",
    val systemFallbackEnabled: Boolean = true,
) {
    fun effectiveTtsModel(): String = ttsProvider.resolvedModel(ttsModel)
    fun effectiveSttModel(): String = sttProvider.resolvedModel(sttModel)
}
