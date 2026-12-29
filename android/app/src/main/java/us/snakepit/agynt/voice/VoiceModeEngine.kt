package us.snakepit.agynt.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID

enum class VoiceModePhase {
    IDLE,
    CONNECTING,
    LISTENING,
    PROCESSING,
    SPEAKING,
}

@Immutable
data class VoiceOption(
    val id: String,
    val displayName: String,
    val localeTag: String,
)

@Immutable
data class VoiceModeUiState(
    val isActive: Boolean = false,
    val isDictating: Boolean = false,
    val phase: VoiceModePhase = VoiceModePhase.IDLE,
    val micMuted: Boolean = false,
    val agentMuted: Boolean = false,
    val minimized: Boolean = false,
    val speed: Float = 1.0f,
    val elapsedSeconds: Long = 0L,
    val rmsLevel: Float = 0f,
    val partialTranscript: String = "",
    val lastSpokenReply: String = "",
    val statusHint: String = "Listening. Ask anything.",
    val selectedVoiceId: String? = null,
    val availableVoices: List<VoiceOption> = emptyList(),
    val showVoicePicker: Boolean = false,
    val errorMessage: String? = null,
    val isRetryPaused: Boolean = false,
    val speakingMessageId: String? = null,
)

enum class VoiceRecoveryAction {
    RETRY,
    OPEN_SETTINGS,
}

enum class VoiceRecoveryMode {
    VOICE,
    DICTATE,
}

@Immutable
data class VoiceRecoveryBannerState(
    val message: String,
    val action: VoiceRecoveryAction,
    val mode: VoiceRecoveryMode,
    val actionLabel: String = when (action) {
        VoiceRecoveryAction.RETRY -> "Retry"
        VoiceRecoveryAction.OPEN_SETTINGS -> "Open Settings"
    },
)

object VoiceRetryPolicy {
    const val MAX_AUTO_RETRIES = 3
    private val BACKOFF_DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)

    fun nextBackoffDelayMs(consecutiveErrors: Int): Long? {
        if (consecutiveErrors <= 0 || consecutiveErrors > MAX_AUTO_RETRIES) return null
        return BACKOFF_DELAYS_MS[consecutiveErrors - 1]
    }
}

data class VoiceDescriptor(
    val id: String,
    val locale: Locale,
    val isNetwork: Boolean,
)

object VoiceLabelFormatter {
    private val ignoredTokens = setOf("x", "local", "network", "language", "default", "tts")

    fun formatOptions(
        voices: List<VoiceDescriptor>,
        displayLocale: Locale = Locale.getDefault(),
    ): List<VoiceOption> {
        val baseLabels = voices.map { v ->
            val language = v.locale.getDisplayLanguage(displayLocale)
                .ifBlank { v.locale.language }
                .replaceFirstChar { it.titlecase(displayLocale) }
            val country = v.locale.getDisplayCountry(displayLocale).takeIf { it.isNotBlank() }
            val localePart = if (country != null) "$language ($country)" else language
            val tier = if (v.isNetwork) "Network" else "Local"
            val variant = extractVariantToken(v.id, v.locale)
            val label = if (variant != null) {
                "$localePart · $variant · $tier"
            } else {
                "$localePart · $tier"
            }
            v to label
        }

        val totals = baseLabels.groupingBy { it.second }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return baseLabels.map { (v, base) ->
            val finalLabel = if ((totals[base] ?: 0) > 1) {
                val n = (seen[base] ?: 0) + 1
                seen[base] = n
                "$base #$n"
            } else {
                base
            }
            VoiceOption(
                id = v.id,
                displayName = finalLabel,
                localeTag = v.locale.toLanguageTag(),
            )
        }
    }

    private fun extractVariantToken(voiceId: String, locale: Locale): String? {
        val langLower = locale.language.lowercase(Locale.US)
        val countryLower = locale.country.lowercase(Locale.US)
        val tokens = voiceId
            .split('-', '_')
            .map { it.trim() }
            .filter { token ->
                if (token.isEmpty()) return@filter false
                val low = token.lowercase(Locale.US)
                low !in ignoredTokens && low != langLower && low != countryLower
            }
        if (tokens.isEmpty()) return null
        val chosen = tokens.last()
        return if (chosen.length <= 4 && chosen.all { it.isLetterOrDigit() }) {
            chosen.uppercase(Locale.US)
        } else {
            chosen.replaceFirstChar { it.titlecase(Locale.US) }
        }
    }
}

sealed interface VoiceTurnAction {
    data object None : VoiceTurnAction
    data class KeepWorking(val hint: String) : VoiceTurnAction
    data class Speak(val messageId: String, val text: String) : VoiceTurnAction
    data object ResumeListening : VoiceTurnAction
}

object VoiceTurnCoordinator {
    fun resolve(
        status: String,
        needsApproval: Boolean,
        wasStreamingForVoice: Boolean,
        isEngineProcessing: Boolean,
        lastAssistantId: String?,
        lastAssistantText: String?,
        lastSpokenMessageId: String?,
    ): VoiceTurnAction {
        if (needsApproval) {
            return VoiceTurnAction.KeepWorking("Waiting for your approval...")
        }
        if (status == "streaming" || status == "connecting") {
            return VoiceTurnAction.KeepWorking("Thinking...")
        }
        if (status == "error") {
            return if (wasStreamingForVoice || isEngineProcessing) {
                VoiceTurnAction.ResumeListening
            } else {
                VoiceTurnAction.None
            }
        }
        if (wasStreamingForVoice && status == "idle") {
            val text = lastAssistantText.orEmpty()
            val hasNewMessage = lastAssistantId != null && lastAssistantId != lastSpokenMessageId
            if (hasNewMessage && VoiceSpeechFormatter.toSpokenText(text).isNotBlank()) {
                return VoiceTurnAction.Speak(lastAssistantId, text)
            }
            return VoiceTurnAction.ResumeListening
        }
        return VoiceTurnAction.None
    }
}

object VoiceErrorMapper {
    const val UNAVAILABLE_MESSAGE = "Speech recognition service is unavailable on this device."
    const val INIT_FAILED_MESSAGE = "Unable to initialize speech recognition on this device."
    const val START_FAILED_MESSAGE = "Couldn't start microphone listening. Please try again."
    const val PERMISSION_REQUIRED_MESSAGE = "Microphone access is needed for voice chat and dictation."
    const val PERMISSION_PERMANENTLY_DENIED_MESSAGE =
        "Microphone access is blocked. Enable it in Settings to use Voice Mode."

    fun toPermissionDeniedBanner(
        permanentlyDenied: Boolean,
        mode: VoiceRecoveryMode = VoiceRecoveryMode.VOICE,
    ): VoiceRecoveryBannerState = VoiceRecoveryBannerState(
        message = if (permanentlyDenied) PERMISSION_PERMANENTLY_DENIED_MESSAGE else PERMISSION_REQUIRED_MESSAGE,
        action = if (permanentlyDenied) VoiceRecoveryAction.OPEN_SETTINGS else VoiceRecoveryAction.RETRY,
        mode = mode,
    )

    fun toUserMessage(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Speech recognition timed out. Check your connection and try again."
        SpeechRecognizer.ERROR_NETWORK ->
            "Network error during speech recognition. Check your connection and try again."
        SpeechRecognizer.ERROR_AUDIO ->
            "Couldn't record audio from the microphone. Check that no other app is using it and try again."
        SpeechRecognizer.ERROR_SERVER ->
            "Speech recognition service returned an error. Try again in a moment."
        SpeechRecognizer.ERROR_CLIENT ->
            "Speech recognition was interrupted. Try again."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "No speech was heard. Tap to try again."
        SpeechRecognizer.ERROR_NO_MATCH ->
            "Didn't catch that. Tap to try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Speech recognition is busy right now. Try again in a moment."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            PERMISSION_REQUIRED_MESSAGE
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
            "Too many speech requests right now. Please wait a moment and try again."
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
            "Lost connection to the speech recognition service. Try again."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
            "This language isn't supported for speech recognition on your device."
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "Speech recognition language pack is unavailable on your device."
        else ->
            "Speech recognition couldn't complete. Please try again."
    }

    fun toRecoveryBanner(
        errorCode: Int,
        mode: VoiceRecoveryMode,
    ): VoiceRecoveryBannerState {
        val action = if (errorCode == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            VoiceRecoveryAction.OPEN_SETTINGS
        } else {
            VoiceRecoveryAction.RETRY
        }
        return VoiceRecoveryBannerState(
            message = toUserMessage(errorCode),
            action = action,
            mode = mode,
        )
    }
}

sealed interface VoiceIntent {
    data object EndCall : VoiceIntent
    data object StopTurn : VoiceIntent
    data class PermissionDecision(val decision: String) : VoiceIntent
    data class PromptText(val text: String) : VoiceIntent
}

object VoiceSpeechFormatter {
    private val fencedCodeRegex = Regex("```[\\s\\S]*?```")
    private val inlineCodeRegex = Regex("`([^`]+)`")
    private val markdownLinkRegex = Regex("\\[([^\\]]+)]\\([^)]+\\)")
    private val markdownSymbolRegex = Regex("[*_~#>]+")
    private val whitespaceRegex = Regex("\\s+")

    fun toSpokenText(markdown: String, maxChars: Int = 700): String {
        if (markdown.isBlank()) return ""
        val hadCodeBlock = fencedCodeRegex.containsMatchIn(markdown)
        var cleaned = fencedCodeRegex.replace(markdown, " ")
        cleaned = markdownLinkRegex.replace(cleaned, "$1")
        cleaned = inlineCodeRegex.replace(cleaned, "$1")
        cleaned = markdownSymbolRegex.replace(cleaned, " ")
        cleaned = cleaned.replace("|", " ").replace("---", " ")
        cleaned = whitespaceRegex.replace(cleaned, " ").trim()

        if (cleaned.isEmpty() && hadCodeBlock) {
            return "I've added the code in the chat."
        }
        val clipped = if (cleaned.length > maxChars) {
            val cut = cleaned.substring(0, maxChars)
            val sentenceEnd = maxOf(cut.lastIndexOf('.'), cut.lastIndexOf('!'), cut.lastIndexOf('?'))
            if (sentenceEnd > maxChars / 2) cut.substring(0, sentenceEnd + 1) else "$cut..."
        } else {
            cleaned
        }
        return if (hadCodeBlock && clipped.length < maxChars - 40) {
            "$clipped Code details are in the chat."
        } else {
            clipped
        }
    }

    /**
     * Merges a live or final dictation segment onto an existing composer draft prefix
     * without duplicating spaces or mangling punctuation.
     */
    fun mergeDictationText(baseDraft: String, spoken: String): String {
        val cleanSpoken = spoken.trim()
        if (cleanSpoken.isEmpty()) return baseDraft
        if (baseDraft.isBlank()) return cleanSpoken
        if (baseDraft.endsWith("\n")) {
            return "$baseDraft$cleanSpoken"
        }
        val trimmedBase = baseDraft.trimEnd()
        return "$trimmedBase $cleanSpoken"
    }
}

object VoiceCommandParser {
    private val destructivePatterns = listOf(
        "rm ", "rm -", "sudo ", "mkfs", "dd ", "git push --force", "git push -f",
        "drop table", "truncate ", "chmod 777",
    )
    private val negatedAllowRegex = Regex(
        "\\b(don't|dont|do not|never|not|cannot|can't|cant)\\b.*\\b(allow|approve|proceed|go ahead|yes)\\b",
    )

    fun isDestructiveCommand(commandSummary: String): Boolean {
        val low = commandSummary.lowercase(Locale.US)
        return destructivePatterns.any { low.contains(it) }
    }

    fun parseUtterance(
        utterance: String,
        hasPendingPermission: Boolean,
        isTurnActive: Boolean,
    ): VoiceIntent {
        val norm = utterance.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (norm in setOf("bye", "goodbye", "end the call", "end call", "end voice mode", "hang up", "stop voice mode")) {
            return VoiceIntent.EndCall
        }

        if (hasPendingPermission) {
            if (norm.contains("deny") ||
                norm == "no" ||
                norm.startsWith("no ") ||
                norm in setOf("nope", "nah", "don't", "dont", "do not", "never") ||
                norm.contains("reject") ||
                norm.contains("decline") ||
                norm.contains("refuse") ||
                norm.contains("cancel") ||
                norm == "stop" ||
                negatedAllowRegex.containsMatchIn(norm)
            ) {
                return VoiceIntent.PermissionDecision("deny")
            }
            if (norm.contains("always allow") || norm.contains("allow for this project") || norm.contains("allow for this workspace") || norm.contains("allow always")) {
                return VoiceIntent.PermissionDecision("allow_rule")
            }
            if (norm.contains("allow") || norm == "yes" || norm == "approve" || norm == "go ahead" || norm == "proceed") {
                return VoiceIntent.PermissionDecision("allow_once")
            }
        }

        if (isTurnActive && norm in setOf("stop", "cancel", "cancel that", "never mind", "nevermind", "abort")) {
            return VoiceIntent.StopTurn
        }

        return VoiceIntent.PromptText(utterance.trim())
    }
}

class AndroidVoiceEngine(
    context: Context,
    initialSpeed: Float = 1.0f,
    initialVoiceId: String? = null,
    private val onDictationPartial: (String) -> Unit = {},
    private val onDictationFinal: (String) -> Unit = {},
    private val onVoiceModeUtterance: (String) -> Unit,
    private val onVoiceError: (String) -> Unit = {},
    private val onVoiceRecoveryError: (VoiceRecoveryBannerState) -> Unit = {},
    private val onSpeedChanged: (Float) -> Unit = {},
    private val onVoiceSelected: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(
        VoiceModeUiState(
            speed = initialSpeed.coerceIn(0.75f, 2.0f),
            selectedVoiceId = initialVoiceId,
        ),
    )
    val state: StateFlow<VoiceModeUiState> = _state.asStateFlow()

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeechAfterInit: String? = null
    private var pendingStandaloneSpeech: Pair<String, String>? = null
    private var activeStandaloneUtteranceId: String? = null
    private var elapsedTicker: Runnable? = null
    private var voiceStartedAtMs: Long = 0L
    private var isRestartScheduled = false
    private var pendingRestartRunnable: Runnable? = null
    private var consecutiveErrorCount = 0

    @Volatile
    private var isReleased = false

    fun initializeTtsIfNeeded() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(_state.value.speed)
                _state.value.selectedVoiceId?.let { savedId ->
                    runCatching { tts?.voices?.firstOrNull { it.name == savedId } }.getOrNull()?.let { match ->
                        tts?.voice = match
                    }
                }
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId != null && utteranceId == activeStandaloneUtteranceId) {
                                return@post
                            }
                            if (_state.value.isActive) {
                                _state.update {
                                    it.copy(
                                        phase = VoiceModePhase.SPEAKING,
                                        statusHint = "Agynt is speaking...",
                                    )
                                }
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId != null && utteranceId == activeStandaloneUtteranceId) {
                                activeStandaloneUtteranceId = null
                                _state.update { it.copy(speakingMessageId = null) }
                                return@post
                            }
                            if (_state.value.isActive) {
                                _state.update {
                                    it.copy(
                                        phase = VoiceModePhase.LISTENING,
                                        statusHint = if (it.micMuted) "Microphone muted" else "Listening. Ask anything.",
                                    )
                                }
                                if (!_state.value.micMuted && !_state.value.isRetryPaused) {
                                    startListeningInternal()
                                }
                            }
                        }
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        onDone(utteranceId)
                    }
                })
                refreshAvailableVoices()
                pendingSpeechAfterInit?.let { queued ->
                    pendingSpeechAfterInit = null
                    speak(queued)
                } ?: pendingStandaloneSpeech?.let { (msgId, queuedText) ->
                    pendingStandaloneSpeech = null
                    speakStandaloneInternal(msgId, queuedText)
                }
            } else {
                mainHandler.post {
                    runCatching { tts?.shutdown() }
                    tts = null
                    ttsReady = false
                    pendingSpeechAfterInit = null
                    pendingStandaloneSpeech = null
                    activeStandaloneUtteranceId = null
                    _state.update { it.copy(speakingMessageId = null) }
                    if (_state.value.isActive && _state.value.phase == VoiceModePhase.PROCESSING) {
                        _state.update {
                            it.copy(
                                phase = VoiceModePhase.LISTENING,
                                statusHint = if (it.micMuted) "Microphone muted" else "Listening. Ask anything.",
                            )
                        }
                        if (!_state.value.micMuted) startListeningInternal()
                    }
                }
            }
        }
    }

    private fun refreshAvailableVoices() {
        val rawVoices: Set<Voice> = runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
        val localeLang = Locale.getDefault().language
        val descriptors = rawVoices
            .filter { !it.isNetworkConnectionRequired || it.locale.language == localeLang }
            .sortedWith(
                compareByDescending<Voice> { it.locale.language == localeLang }
                    .thenBy { it.locale.country }
                    .thenBy { it.isNetworkConnectionRequired }
                    .thenBy { it.name },
            )
            .take(18)
            .map { v ->
                VoiceDescriptor(
                    id = v.name,
                    locale = v.locale,
                    isNetwork = v.isNetworkConnectionRequired,
                )
            }
        val options = VoiceLabelFormatter.formatOptions(descriptors)
        val currentId = runCatching { tts?.voice?.name }.getOrNull()
        _state.update {
            it.copy(
                availableVoices = options,
                selectedVoiceId = it.selectedVoiceId ?: currentId,
            )
        }
    }

    fun startVoiceMode() {
        mainHandler.post {
            if (isReleased) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                val msg = VoiceErrorMapper.UNAVAILABLE_MESSAGE
                _state.update { it.copy(errorMessage = msg) }
                reportError(
                    VoiceRecoveryBannerState(
                        message = msg,
                        action = VoiceRecoveryAction.RETRY,
                        mode = VoiceRecoveryMode.VOICE,
                    ),
                )
                return@post
            }
            if (_state.value.isActive) {
                initializeTtsIfNeeded()
                consecutiveErrorCount = 0
                _state.update {
                    it.copy(
                        isDictating = false,
                        micMuted = false,
                        phase = VoiceModePhase.CONNECTING,
                        statusHint = "Connecting...",
                        errorMessage = null,
                        isRetryPaused = false,
                    )
                }
                if (startListeningInternal()) {
                    if (voiceStartedAtMs == 0L) voiceStartedAtMs = System.currentTimeMillis()
                    startElapsedTimer()
                }
                return@post
            }
            stopDictationInternal()
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            initializeTtsIfNeeded()
            consecutiveErrorCount = 0
            voiceStartedAtMs = System.currentTimeMillis()
            _state.update {
                it.copy(
                    isActive = true,
                    isDictating = false,
                    phase = VoiceModePhase.CONNECTING,
                    micMuted = false,
                    minimized = false,
                    elapsedSeconds = 0L,
                    partialTranscript = "",
                    lastSpokenReply = "",
                    statusHint = "Connecting...",
                    errorMessage = null,
                    isRetryPaused = false,
                    speakingMessageId = null,
                )
            }
            if (startListeningInternal()) {
                startElapsedTimer()
            } else {
                val failureMsg = _state.value.errorMessage ?: VoiceErrorMapper.START_FAILED_MESSAGE
                voiceStartedAtMs = 0L
                _state.update {
                    it.copy(
                        isActive = false,
                        phase = VoiceModePhase.IDLE,
                        statusHint = "Listening. Ask anything.",
                        isRetryPaused = false,
                    )
                }
                reportError(
                    VoiceRecoveryBannerState(
                        message = failureMsg,
                        action = VoiceRecoveryAction.RETRY,
                        mode = VoiceRecoveryMode.VOICE,
                    ),
                )
            }
        }
    }

    fun startDictation() {
        mainHandler.post {
            if (isReleased) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                val msg = VoiceErrorMapper.UNAVAILABLE_MESSAGE
                _state.update { it.copy(errorMessage = msg) }
                reportError(
                    VoiceRecoveryBannerState(
                        message = msg,
                        action = VoiceRecoveryAction.RETRY,
                        mode = VoiceRecoveryMode.DICTATE,
                    ),
                )
                return@post
            }
            if (_state.value.isDictating) return@post

            // Keep inline dictation, standalone TTS, and full Voice Mode strictly mutually exclusive.
            if (_state.value.isActive) {
                stopVoiceModeInternal()
            }
            if (activeStandaloneUtteranceId != null || pendingStandaloneSpeech != null || _state.value.speakingMessageId != null) {
                pendingStandaloneSpeech = null
                activeStandaloneUtteranceId = null
                tts?.stop()
                _state.update { it.copy(speakingMessageId = null) }
            }

            _state.update {
                it.copy(
                    isActive = false,
                    isDictating = true,
                    phase = VoiceModePhase.IDLE,
                    rmsLevel = 0f,
                    partialTranscript = "",
                    errorMessage = null,
                )
            }
            if (!startListeningInternal()) {
                _state.update { it.copy(isDictating = false, rmsLevel = 0f, partialTranscript = "") }
            }
        }
    }

    fun stopDictation() {
        mainHandler.post {
            stopDictationInternal()
        }
    }

    fun stopVoiceMode(): Long {
        val duration = if (voiceStartedAtMs > 0L) {
            ((System.currentTimeMillis() - voiceStartedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            _state.value.elapsedSeconds
        }
        mainHandler.post {
            stopVoiceModeInternal()
        }
        return duration
    }

    private fun stopVoiceModeInternal() {
        stopElapsedTimer()
        stopListeningInternal()
        tts?.stop()
        pendingStandaloneSpeech = null
        activeStandaloneUtteranceId = null
        voiceStartedAtMs = 0L
        consecutiveErrorCount = 0
        _state.update {
            it.copy(
                isActive = false,
                isDictating = false,
                phase = VoiceModePhase.IDLE,
                rmsLevel = 0f,
                partialTranscript = "",
                showVoicePicker = false,
                errorMessage = null,
                isRetryPaused = false,
                speakingMessageId = null,
            )
        }
    }

    private fun stopDictationInternal() {
        if (!_state.value.isDictating) return
        stopListeningInternal()
        _state.update { it.copy(isDictating = false, rmsLevel = 0f, partialTranscript = "") }
    }

    fun toggleMicMuted() {
        mainHandler.post {
            val nextMuted = !_state.value.micMuted
            if (!nextMuted) {
                consecutiveErrorCount = 0
            }
            _state.update {
                it.copy(
                    micMuted = nextMuted,
                    rmsLevel = if (nextMuted) 0f else it.rmsLevel,
                    isRetryPaused = if (!nextMuted) false else it.isRetryPaused,
                    errorMessage = if (!nextMuted) null else it.errorMessage,
                    statusHint = if (nextMuted) "Microphone muted" else "Listening. Ask anything.",
                )
            }
            if (nextMuted) {
                stopListeningInternal()
            } else if (_state.value.isActive && _state.value.phase != VoiceModePhase.SPEAKING) {
                startListeningInternal()
            }
        }
    }

    fun toggleAgentMuted() {
        mainHandler.post {
            val nextMuted = !_state.value.agentMuted
            _state.update { it.copy(agentMuted = nextMuted) }
            if (nextMuted) {
                tts?.stop()
                pendingStandaloneSpeech = null
                activeStandaloneUtteranceId = null
                _state.update { it.copy(speakingMessageId = null) }
                if (_state.value.isActive && !_state.value.micMuted) {
                    _state.update { it.copy(phase = VoiceModePhase.LISTENING, statusHint = "Listening. Ask anything.") }
                    startListeningInternal()
                }
            }
        }
    }

    fun setMinimized(minimized: Boolean) {
        _state.update { it.copy(minimized = minimized) }
    }

    fun setShowVoicePicker(show: Boolean) {
        if (show) initializeTtsIfNeeded()
        _state.update { it.copy(showVoicePicker = show) }
    }

    fun selectVoice(voiceId: String, preview: Boolean = true) {
        mainHandler.post {
            val match = runCatching { tts?.voices?.firstOrNull { it.name == voiceId } }.getOrNull()
            if (match != null) tts?.voice = match
            _state.update { it.copy(selectedVoiceId = voiceId) }
            onVoiceSelected(voiceId)
            if (preview && ttsReady && !_state.value.agentMuted) {
                stopListeningInternal()
                pendingStandaloneSpeech = null
                activeStandaloneUtteranceId = null
                _state.update { it.copy(speakingMessageId = null) }
                tts?.setSpeechRate(_state.value.speed)
                val result = tts?.speak(
                    "Hi, I'm Agynt. Ready when you are.",
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "preview_${UUID.randomUUID()}",
                )
                if (result != TextToSpeech.SUCCESS && _state.value.isActive && !_state.value.micMuted && !_state.value.isRetryPaused) {
                    startListeningInternal()
                }
            }
        }
    }

    fun cycleSpeed() {
        val steps = listOf(0.85f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val cur = _state.value.speed
        val next = steps.firstOrNull { it > cur + 0.01f } ?: steps.first()
        setSpeed(next)
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        _state.update { it.copy(speed = clamped) }
        onSpeedChanged(clamped)
        mainHandler.post { tts?.setSpeechRate(clamped) }
    }

    fun setWorkingHint(hint: String) {
        mainHandler.post {
            if (isReleased || !_state.value.isActive) return@post
            _state.update { it.copy(phase = VoiceModePhase.PROCESSING, statusHint = hint) }
            val cur = _state.value
            if (!cur.micMuted && !cur.isRetryPaused && speechRecognizer == null && !isRestartScheduled) {
                scheduleListenRestart(250L)
            }
        }
    }

    fun resumeListening(hint: String? = null) {
        mainHandler.post {
            if (isReleased || !_state.value.isActive) return@post
            val cur = _state.value
            val nextHint = hint ?: if (cur.micMuted) "Microphone muted" else "Listening. Ask anything."
            _state.update {
                it.copy(
                    phase = VoiceModePhase.LISTENING,
                    partialTranscript = "",
                    statusHint = nextHint,
                )
            }
            if (!cur.micMuted && !cur.isRetryPaused && speechRecognizer == null && !isRestartScheduled) {
                startListeningInternal()
            }
        }
    }

    fun retryListening() {
        mainHandler.post {
            if (isReleased || !_state.value.isActive) return@post
            consecutiveErrorCount = 0
            _state.update {
                it.copy(
                    micMuted = false,
                    isRetryPaused = false,
                    errorMessage = null,
                    phase = VoiceModePhase.CONNECTING,
                    statusHint = "Reconnecting...",
                )
            }
            startListeningInternal()
        }
    }

    fun speak(rawText: String, interruptMic: Boolean = true) {
        val spoken = VoiceSpeechFormatter.toSpokenText(rawText)
        if (spoken.isBlank()) {
            resumeListening()
            return
        }
        mainHandler.post {
            _state.update { it.copy(lastSpokenReply = spoken) }
            if (!_state.value.isActive) return@post
            if (_state.value.agentMuted) {
                _state.update {
                    it.copy(
                        phase = VoiceModePhase.LISTENING,
                        statusHint = if (it.micMuted) "Microphone muted" else "Listening. Ask anything.",
                    )
                }
                if (!_state.value.micMuted && !_state.value.isRetryPaused) startListeningInternal()
                return@post
            }
            if (interruptMic) stopListeningInternal()
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
            if (!ttsReady) {
                pendingSpeechAfterInit = spoken
                initializeTtsIfNeeded()
                return@post
            }
            tts?.setSpeechRate(_state.value.speed)
            val result = tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "agt_${UUID.randomUUID()}")
            if (result != TextToSpeech.SUCCESS) {
                resumeListening()
            }
        }
    }

    /**
     * Speaks a single message aloud without activating Voice Mode or opening the microphone.
     */
    fun speakStandalone(messageId: String, rawText: String) {
        val spoken = VoiceSpeechFormatter.toSpokenText(rawText, maxChars = 4000)
        if (spoken.isBlank()) return
        mainHandler.post {
            if (isReleased) return@post
            if (_state.value.isDictating) stopDictationInternal()
            if (_state.value.isActive) stopVoiceModeInternal()
            _state.update { it.copy(speakingMessageId = messageId) }
            if (!ttsReady) {
                pendingStandaloneSpeech = messageId to spoken
                initializeTtsIfNeeded()
                return@post
            }
            speakStandaloneInternal(messageId, spoken)
        }
    }

    private fun speakStandaloneInternal(messageId: String, spoken: String) {
        if (isReleased) return
        val utteranceId = "standalone_${UUID.randomUUID()}"
        activeStandaloneUtteranceId = utteranceId
        _state.update { it.copy(speakingMessageId = messageId) }
        tts?.setSpeechRate(_state.value.speed)
        val result = tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            activeStandaloneUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
        }
    }

    fun stopStandaloneSpeech() {
        mainHandler.post {
            val hadStandalone = activeStandaloneUtteranceId != null ||
                pendingStandaloneSpeech != null ||
                _state.value.speakingMessageId != null
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            if (hadStandalone) {
                tts?.stop()
                _state.update { it.copy(speakingMessageId = null) }
            }
        }
    }

    fun interruptSpeakingAndListen() {
        mainHandler.post {
            tts?.stop()
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
            if (_state.value.isActive && !_state.value.micMuted) {
                consecutiveErrorCount = 0
                _state.update {
                    it.copy(
                        phase = VoiceModePhase.LISTENING,
                        isRetryPaused = false,
                        errorMessage = null,
                        statusHint = "Listening. Ask anything.",
                    )
                }
                startListeningInternal()
            }
        }
    }

    private fun reportError(banner: VoiceRecoveryBannerState) {
        onVoiceError(banner.message)
        if (!_state.value.isActive) {
            onVoiceRecoveryError(banner)
        }
    }

    internal fun handleRecognitionError(error: Int) {
        _state.update { it.copy(rmsLevel = 0f) }
        val cur = _state.value
        if (cur.isDictating) {
            stopListeningInternal()
            _state.update { it.copy(isDictating = false) }
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                val banner = VoiceErrorMapper.toRecoveryBanner(error, VoiceRecoveryMode.DICTATE)
                _state.update { it.copy(errorMessage = banner.message) }
                reportError(banner)
            }
            return
        }
        if (cur.isActive && !cur.micMuted && cur.phase != VoiceModePhase.SPEAKING) {
            val recoverable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
            if (recoverable) {
                scheduleListenRestart(350L)
            } else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                val banner = VoiceErrorMapper.toRecoveryBanner(error, VoiceRecoveryMode.VOICE)
                stopVoiceModeInternal()
                onVoiceRecoveryError(banner)
            } else {
                val msg = VoiceErrorMapper.toUserMessage(error)
                consecutiveErrorCount += 1
                val delayMs = VoiceRetryPolicy.nextBackoffDelayMs(consecutiveErrorCount)
                if (delayMs != null) {
                    _state.update {
                        it.copy(
                            errorMessage = msg,
                            isRetryPaused = false,
                            statusHint = "Retrying ($consecutiveErrorCount/${VoiceRetryPolicy.MAX_AUTO_RETRIES})...",
                        )
                    }
                    scheduleListenRestart(delayMs)
                } else {
                    stopListeningInternal()
                    _state.update {
                        it.copy(
                            errorMessage = msg,
                            isRetryPaused = true,
                            statusHint = "Voice recognition paused. Tap Retry to try again.",
                        )
                    }
                }
            }
        }
    }

    private fun startListeningInternal(): Boolean {
        if (isReleased) return false
        isRestartScheduled = false
        val st = _state.value
        if (!st.isActive && !st.isDictating) return false
        if (st.isActive && st.micMuted) return false
        val mode = if (st.isDictating) VoiceRecoveryMode.DICTATE else VoiceRecoveryMode.VOICE

        stopListeningInternal()
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            val msg = VoiceErrorMapper.INIT_FAILED_MESSAGE
            _state.update {
                it.copy(
                    errorMessage = msg,
                    isRetryPaused = it.isActive,
                )
            }
            reportError(VoiceRecoveryBannerState(msg, VoiceRecoveryAction.RETRY, mode))
            return false
        }
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrorCount = 0
                _state.update {
                    val keepProcessing = it.isActive && it.phase == VoiceModePhase.PROCESSING
                    it.copy(
                        phase = when {
                            !it.isActive -> it.phase
                            keepProcessing -> VoiceModePhase.PROCESSING
                            else -> VoiceModePhase.LISTENING
                        },
                        statusHint = when {
                            keepProcessing -> it.statusHint
                            it.micMuted -> "Microphone muted"
                            else -> "Listening. Ask anything."
                        },
                        errorMessage = null,
                        isRetryPaused = false,
                    )
                }
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                _state.update { it.copy(rmsLevel = normalized) }
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                _state.update { it.copy(rmsLevel = 0f) }
            }

            override fun onError(error: Int) {
                handleRecognitionError(error)
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull()?.trim().orEmpty()
                val cur = _state.value
                _state.update { it.copy(rmsLevel = 0f, partialTranscript = "") }

                if (cur.isDictating) {
                    stopListeningInternal()
                    _state.update { it.copy(isDictating = false) }
                    if (best.isNotEmpty()) onDictationFinal(best)
                    return
                }

                if (cur.isActive) {
                    if (best.isNotEmpty()) {
                        consecutiveErrorCount = 0
                        _state.update {
                            it.copy(
                                phase = VoiceModePhase.PROCESSING,
                                partialTranscript = best,
                                statusHint = "Heard: $best",
                                errorMessage = null,
                                isRetryPaused = false,
                            )
                        }
                        onVoiceModeUtterance(best)
                        if (!cur.micMuted) {
                            scheduleListenRestart(350L)
                        }
                    } else if (!cur.micMuted && !cur.isRetryPaused) {
                        scheduleListenRestart(250L)
                    }
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isEmpty()) return
                _state.update { it.copy(partialTranscript = partial) }
                if (_state.value.isDictating) onDictationPartial(partial)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        }
        val started = runCatching { recognizer.startListening(intent) }
        if (started.isFailure) {
            stopListeningInternal()
            val err = started.exceptionOrNull()
            val msg = err?.message?.takeIf { it.isNotBlank() } ?: VoiceErrorMapper.START_FAILED_MESSAGE
            _state.update {
                it.copy(
                    errorMessage = msg,
                    isRetryPaused = it.isActive,
                )
            }
            reportError(VoiceRecoveryBannerState(msg, VoiceRecoveryAction.RETRY, mode))
            return false
        }
        return true
    }

    private fun scheduleListenRestart(delayMs: Long) {
        if (isReleased || isRestartScheduled) return
        isRestartScheduled = true
        val runnable = Runnable {
            pendingRestartRunnable = null
            isRestartScheduled = false
            if (isReleased) return@Runnable
            val cur = _state.value
            if (cur.isActive && !cur.micMuted && !cur.isRetryPaused && cur.phase != VoiceModePhase.SPEAKING) {
                startListeningInternal()
            }
        }
        pendingRestartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun stopListeningInternal() {
        pendingRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRestartRunnable = null
        isRestartScheduled = false
        speechRecognizer?.let { rec ->
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
        speechRecognizer = null
    }

    private fun startElapsedTimer() {
        stopElapsedTimer()
        val runnable = object : Runnable {
            override fun run() {
                if (_state.value.isActive && voiceStartedAtMs > 0L) {
                    val secs = ((System.currentTimeMillis() - voiceStartedAtMs) / 1000L).coerceAtLeast(0L)
                    _state.update { it.copy(elapsedSeconds = secs) }
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
        elapsedTicker = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun stopElapsedTimer() {
        elapsedTicker?.let { mainHandler.removeCallbacks(it) }
        elapsedTicker = null
    }

    fun release() {
        isReleased = true
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            stopElapsedTimer()
            stopListeningInternal()
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
            pendingSpeechAfterInit = null
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            voiceStartedAtMs = 0L
            _state.value = VoiceModeUiState()
        }
    }
}
