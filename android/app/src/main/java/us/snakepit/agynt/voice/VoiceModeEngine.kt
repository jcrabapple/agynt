package us.snakepit.agynt.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import us.snakepit.agynt.accessibility.PriorScreenSnapshot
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

enum class VoiceSessionScope {
    LOCAL,
    LOCAL_ISOLATED,
    REMOTE_SSH,
    CLOUD,
}

@Immutable
data class VoiceBriefingItem(
    val itemId: String,
    val title: String,
    val summaryMarkdown: String,
    val spokenSummary: String,
    val conversationId: String? = null,
)

@Immutable
data class VoiceBriefingQueueState(
    val items: List<VoiceBriefingItem>,
    val currentIndex: Int = 0,
) {
    val currentItem: VoiceBriefingItem?
        get() = items.getOrNull(currentIndex)

    val totalCount: Int
        get() = items.size

    val displayPosition: Int
        get() = if (currentItem != null) currentIndex + 1 else 0

    val hasNext: Boolean
        get() = currentIndex + 1 < items.size

    val isActive: Boolean
        get() = currentItem != null
}

object VoiceBriefingQueue {
    fun start(
        items: List<VoiceBriefingItem>,
        startItemId: String? = null,
    ): VoiceBriefingQueueState? {
        if (items.isEmpty()) return null
        val ordered = if (!startItemId.isNullOrBlank()) {
            val chosen = items.firstOrNull { it.itemId == startItemId }
            if (chosen != null) {
                listOf(chosen) + items.filterNot { it.itemId == startItemId }
            } else {
                items
            }
        } else {
            items
        }
        return VoiceBriefingQueueState(items = ordered, currentIndex = 0)
    }

    fun advanceNext(state: VoiceBriefingQueueState?): VoiceBriefingQueueState? {
        if (state == null || !state.hasNext) return null
        return state.copy(currentIndex = state.currentIndex + 1)
    }

    fun skipCurrent(state: VoiceBriefingQueueState?): VoiceBriefingQueueState? =
        advanceNext(state)

    fun markCurrentReadAndAdvance(
        state: VoiceBriefingQueueState?,
    ): Pair<String?, VoiceBriefingQueueState?> {
        val current = state?.currentItem ?: return null to null
        return current.itemId to advanceNext(state)
    }

    fun followUpCurrent(
        state: VoiceBriefingQueueState?,
    ): Pair<VoiceBriefingItem?, VoiceBriefingQueueState?> {
        val current = state?.currentItem ?: return null to null
        return current to null
    }

    fun formatSpokenBriefing(
        item: VoiceBriefingItem,
        position: Int,
        total: Int,
    ): String {
        val cleanTitle = item.title.trim().ifEmpty { "Inbox briefing" }
        val spokenBody = item.spokenSummary.ifBlank {
            VoiceSpeechFormatter.toSpokenText(item.summaryMarkdown)
        }
        val prefix = if (total > 1) "Briefing $position of $total: $cleanTitle." else "$cleanTitle."
        return if (spokenBody.isBlank()) prefix else "$prefix $spokenBody"
    }
}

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
    val partialTranscript: String = "",
    val lastSpokenReply: String = "",
    val statusHint: String = "Listening. Ask anything.",
    val selectedVoiceId: String? = null,
    val availableVoices: List<VoiceOption> = emptyList(),
    val showVoicePicker: Boolean = false,
    val errorMessage: String? = null,
    val isRetryPaused: Boolean = false,
    val speakingMessageId: String? = null,
    val sessionScope: VoiceSessionScope = VoiceSessionScope.LOCAL,
    val sessionScopeLabel: String = "Local Voice",
    val briefingQueue: VoiceBriefingQueueState? = null,
    val isPlaybackOnly: Boolean = false,
    val attachedPriorScreen: PriorScreenSnapshot? = null,
    val attachedPriorScreenAgeSeconds: Long = 0L,
    val screenOffCockpitEnabled: Boolean = true,
    val audioRouteLabel: String = "Phone",
    val isBluetoothRoute: Boolean = false,
    val approvalQueue: List<VoiceApprovalQueueItem> = emptyList(),
    val activeSessions: List<VoiceActiveSessionItem> = emptyList(),
    val ttsProvider: TtsProvider = TtsProvider.SYSTEM,
    val sttProvider: SttProvider = SttProvider.SYSTEM,
    val ttsProviderMissingKey: Boolean = false,
)

enum class VoiceRecoveryAction {
    RETRY,
    OPEN_SETTINGS,
    OPEN_VOICE_SETTINGS,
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
        VoiceRecoveryAction.OPEN_VOICE_SETTINGS -> "Voice Settings"
    },
    val isWarning: Boolean = false,
)

object VoiceRetryPolicy {
    const val MAX_AUTO_RETRIES = 3
    const val MAX_RECOVERABLE_RETRIES = 4
    private val BACKOFF_DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)
    private val RECOVERABLE_BACKOFF_DELAYS_MS = longArrayOf(350L, 750L, 1_500L, 3_000L)

    fun nextBackoffDelayMs(consecutiveErrors: Int): Long? {
        if (consecutiveErrors <= 0 || consecutiveErrors > MAX_AUTO_RETRIES) return null
        return BACKOFF_DELAYS_MS[consecutiveErrors - 1]
    }

    fun nextRecoverableBackoffDelayMs(consecutiveRecoverable: Int): Long? {
        if (consecutiveRecoverable <= 0 || consecutiveRecoverable > MAX_RECOVERABLE_RETRIES) return null
        return RECOVERABLE_BACKOFF_DELAYS_MS[consecutiveRecoverable - 1]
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
    data class SpeakApproval(
        val approvalKey: String,
        val spokenPrompt: String,
        val hint: String = "Waiting for your approval...",
    ) : VoiceTurnAction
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
        activeApprovalKey: String? = null,
        activeApprovalPrompt: String? = null,
        lastSpokenApprovalKey: String? = null,
    ): VoiceTurnAction {
        if (!activeApprovalKey.isNullOrBlank() &&
            !activeApprovalPrompt.isNullOrBlank() &&
            activeApprovalKey != lastSpokenApprovalKey
        ) {
            return VoiceTurnAction.SpeakApproval(
                approvalKey = activeApprovalKey,
                spokenPrompt = activeApprovalPrompt,
                hint = "Waiting for your approval...",
            )
        }
        if (needsApproval || !activeApprovalKey.isNullOrBlank()) {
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
    const val TTS_INIT_FAILED_MESSAGE = "Text-to-speech is unavailable on this device."
    const val TTS_SPEAK_FAILED_MESSAGE =
        "Couldn't play voice response. Check your device text-to-speech settings."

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
    data object NextQueuedApproval : VoiceIntent
    data object ListActiveSessions : VoiceIntent
    data class SwitchSessionFocus(val targetQuery: String) : VoiceIntent
    data object ReadBriefings : VoiceIntent
    data object NextBriefing : VoiceIntent
    data object SkipBriefing : VoiceIntent
    data object MarkBriefingRead : VoiceIntent
    data object FollowUpBriefing : VoiceIntent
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

    private val readBriefingsPhrases = setOf(
        "read my inbox",
        "read inbox",
        "read my briefings",
        "read briefings",
        "read my unread briefings",
        "read unread briefings",
        "play briefings",
        "play my briefings",
        "play inbox",
        "play my inbox",
        "check my inbox",
        "check inbox",
        "inbox briefings",
        "morning briefing",
        "morning briefings",
    )

    private val nextBriefingPhrases = setOf(
        "next",
        "next briefing",
        "next item",
        "next one",
        "continue",
    )

    private val skipBriefingPhrases = setOf(
        "skip",
        "skip briefing",
        "skip this",
        "skip it",
        "skip one",
    )

    private val markReadPhrases = setOf(
        "mark read",
        "mark as read",
        "mark it read",
        "mark this read",
        "mark briefing read",
        "done",
        "got it",
    )

    private val followUpPhrases = setOf(
        "follow up",
        "followup",
        "follow up on this",
        "open this",
        "tell me more",
        "ask about this",
        "drill in",
    )

    private val listSessionsPhrases = setOf(
        "what is running",
        "what's running",
        "whats running",
        "list sessions",
        "list active sessions",
        "active sessions",
        "status check",
        "session status",
        "agent status",
        "what are the agents doing",
        "what agents are running",
    )

    private val nextQueuedApprovalPhrases = setOf(
        "next",
        "next approval",
        "next item",
        "next request",
        "next one",
        "skip",
        "skip approval",
        "skip this",
        "skip it",
    )

    private val switchFocusRegex = Regex(
        "^(?:switch(?:\\s+voice)?(?:\\s+focus)?\\s+to|focus(?:\\s+on)?|talk\\s+to)\\s+(.+)$",
    )

    fun parseUtterance(
        utterance: String,
        hasPendingPermission: Boolean,
        isTurnActive: Boolean,
        isBriefingActive: Boolean = false,
    ): VoiceIntent {
        val norm = utterance.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (norm in setOf("bye", "goodbye", "end the call", "end call", "end voice mode", "hang up", "stop voice mode")) {
            return VoiceIntent.EndCall
        }

        if (hasPendingPermission) {
            if (norm in nextQueuedApprovalPhrases) {
                return VoiceIntent.NextQueuedApproval
            }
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

        if (norm in listSessionsPhrases) {
            return VoiceIntent.ListActiveSessions
        }

        val switchMatch = switchFocusRegex.matchEntire(norm)
        if (switchMatch != null) {
            val target = switchMatch.groupValues[1].trim()
            if (target.isNotBlank()) {
                return VoiceIntent.SwitchSessionFocus(target)
            }
        }

        if (norm in readBriefingsPhrases) {
            return VoiceIntent.ReadBriefings
        }

        if (isBriefingActive) {
            if (norm in markReadPhrases) {
                return VoiceIntent.MarkBriefingRead
            }
            if (norm in skipBriefingPhrases) {
                return VoiceIntent.SkipBriefing
            }
            if (norm in nextBriefingPhrases) {
                return VoiceIntent.NextBriefing
            }
            if (norm in followUpPhrases) {
                return VoiceIntent.FollowUpBriefing
            }
        }

        if (isTurnActive && norm in setOf("stop", "cancel", "cancel that", "never mind", "nevermind", "abort")) {
            return VoiceIntent.StopTurn
        }

        return VoiceIntent.PromptText(utterance.trim())
    }
}

internal enum class VoiceAudioFocusMode {
    PLAYBACK,
}

internal interface VoiceAudioFocusController {
    fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean
    fun abandonFocus()
}

internal class AndroidAudioFocusController(
    context: Context,
    private val handler: Handler,
) : VoiceAudioFocusController {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var activeRequest: AudioFocusRequest? = null
    private var activeMode: VoiceAudioFocusMode? = null

    override fun requestFocus(mode: VoiceAudioFocusMode, onFocusChange: (Int) -> Unit): Boolean {
        val am = audioManager ?: return true
        if (activeRequest != null && activeMode == mode) {
            return true
        }
        abandonFocus()
        val focusGain = when (mode) {
            VoiceAudioFocusMode.PLAYBACK -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        var reqRef: AudioFocusRequest? = null
        val request = AudioFocusRequest.Builder(focusGain)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener({ change ->
                if (activeRequest === reqRef) {
                    onFocusChange(change)
                }
            }, handler)
            .build()
        reqRef = request
        val res = am.requestAudioFocus(request)
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            activeRequest = request
            activeMode = mode
            return true
        }
        return false
    }

    override fun abandonFocus() {
        val req = activeRequest ?: return
        activeRequest = null
        activeMode = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }
}

class AndroidVoiceEngine(
    context: Context,
    initialSpeed: Float = 1.0f,
    initialVoiceId: String? = null,
    initialScreenOffCockpitEnabled: Boolean = true,
    private val onDictationPartial: (String) -> Unit = {},
    private val onDictationFinal: (String) -> Unit = {},
    private val onVoiceModeUtterance: (String) -> Unit,
    private val onVoiceError: (String) -> Unit = {},
    private val onVoiceRecoveryError: (VoiceRecoveryBannerState) -> Unit = {},
    private val onSpeedChanged: (Float) -> Unit = {},
    private val onVoiceSelected: (String) -> Unit = {},
    private val onScreenOffCockpitChanged: (Boolean) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioDeviceCallback: AudioDeviceCallback? = null

    private val _state = MutableStateFlow(
        VoiceModeUiState(
            speed = initialSpeed.coerceIn(0.75f, 2.0f),
            selectedVoiceId = initialVoiceId,
            screenOffCockpitEnabled = initialScreenOffCockpitEnabled,
        ),
    )
    val state: StateFlow<VoiceModeUiState> = _state.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    internal fun syncPersistedPreferences(speed: Float, voiceId: String?) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        _state.value = _state.value.copy(
            speed = clamped,
            selectedVoiceId = voiceId,
        )
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var isSttListening: Boolean = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeechAfterInit: String? = null
    private var pendingStandaloneSpeech: Pair<String, String>? = null
    private var pendingSystemFallbackInitCallbacks = mutableListOf<(Boolean) -> Unit>()
    private var activeVoiceUtteranceId: String? = null
    private var activePreviewUtteranceId: String? = null
    private var activeStandaloneUtteranceId: String? = null
    private var elapsedTicker: Runnable? = null

    @Volatile
    private var voiceStartedAtMs: Long = 0L
    private var isRestartScheduled = false
    private var pendingRestartRunnable: Runnable? = null
    private var consecutiveErrorCount = 0
    private var consecutiveRecoverableCount = 0
    private var pausedByTransientAudioFocus = false

    @Volatile
    private var isReleased = false

    @Volatile
    internal var audioFocusController: VoiceAudioFocusController =
        AndroidAudioFocusController(appContext, mainHandler)

    @Volatile
    internal var speechRecognizerFactory: ((Context) -> SpeechRecognizer?)? = null

    @Volatile
    internal var speechAvailabilityChecker: ((Context) -> Boolean)? = null

    @Volatile
    internal var ttsSpeakDelegate: ((text: String, utteranceId: String) -> Int)? = null

    @Volatile
    internal var ttsStopDelegate: (() -> Unit)? = null

    @Volatile
    internal var cloudTtsEngineFactory: ((VoiceEngineConfig, () -> String?) -> TtsEngine)? = null

    @Volatile
    internal var cloudSttEngineFactory: ((VoiceEngineConfig, () -> String?) -> SttEngine)? = null

    private val systemTtsAdapter: TtsEngine = object : TtsEngine {
        override val provider: TtsProvider = TtsProvider.SYSTEM

        override val isReady: Boolean
            get() = ttsReady || ttsSpeakDelegate != null

        override fun initialize(onReady: (Boolean) -> Unit) {
            runOnMain {
                if (isReleased) {
                    onReady(false)
                    return@runOnMain
                }
                if (ttsReady || ttsSpeakDelegate != null) {
                    onReady(true)
                    return@runOnMain
                }
                pendingSystemFallbackInitCallbacks.add(onReady)
                initializeSystemTtsIfNeeded()
            }
        }

        override fun speak(request: TtsSpeakRequest, listener: TtsPlaybackListener): Boolean {
            if (isReleased) return false
            tts?.setSpeechRate(request.speed.coerceIn(0.75f, 2.0f))
            if (!request.voiceId.isNullOrBlank()) {
                runCatching { tts?.voices?.firstOrNull { it.name == request.voiceId } }
                    .getOrNull()
                    ?.let { match -> tts?.voice = match }
            }
            val result = ttsSpeakDelegate?.invoke(request.text, request.utteranceId)
                ?: tts?.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, request.utteranceId)
            return result == TextToSpeech.SUCCESS
        }

        override fun stop() {
            ttsStopDelegate?.invoke() ?: runCatching { tts?.stop() }
        }

        override fun setSpeed(speed: Float) {
            runCatching { tts?.setSpeechRate(speed.coerceIn(0.75f, 2.0f)) }
        }

        override fun selectVoice(voiceId: String) {
            val match = runCatching { tts?.voices?.firstOrNull { it.name == voiceId } }.getOrNull()
            if (match != null) tts?.voice = match
        }

        override fun listVoices(): List<VoiceOption> = listSystemVoices()

        override fun release() {
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
            pendingSystemFallbackInitCallbacks.clear()
        }
    }

    private val systemSttAdapter: SttEngine = object : SttEngine {
        override val provider: SttProvider = SttProvider.SYSTEM

        override fun isAvailable(): Boolean =
            speechAvailabilityChecker?.invoke(appContext) ?: SpeechRecognizer.isRecognitionAvailable(appContext)

        override fun startListening(listener: SttListener): Boolean {
            val recognizer = speechRecognizerFactory?.invoke(appContext)
                ?: runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            if (recognizer == null) {
                return false
            }
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = listener.onReadyForSpeech()
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) {
                    listener.onRmsChanged(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = listener.onEndOfSpeech()
                override fun onError(error: Int) {
                    listener.onError(
                        errorCode = error,
                        message = VoiceErrorMapper.toUserMessage(error),
                        isFallbackEligible = false,
                    )
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    listener.onFinalResult(best)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) listener.onPartialResult(partial)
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
                stopListening()
                val err = started.exceptionOrNull()
                val msg = err?.message?.takeIf { it.isNotBlank() } ?: VoiceErrorMapper.START_FAILED_MESSAGE
                _state.update { it.copy(errorMessage = msg) }
                return false
            }
            return true
        }

        override fun stopListening() {
            speechRecognizer?.let { rec ->
                runCatching { rec.cancel() }
                runCatching { rec.destroy() }
            }
            speechRecognizer = null
        }

        override fun release() {
            stopListening()
        }
    }

    internal val engineRegistry: VoiceEngineRegistry = VoiceEngineRegistry(
        systemTtsEngine = systemTtsAdapter,
        systemSttEngine = systemSttAdapter,
        cloudTtsFactory = { cfg, keyProvider ->
            cloudTtsEngineFactory?.invoke(cfg, keyProvider) ?: CloudTtsEngine(
                provider = cfg.ttsProvider,
                model = cfg.ttsModel,
                customBaseUrl = cfg.ttsCustomBaseUrl,
                apiKeyProvider = keyProvider,
                audioPlayer = MediaPlayerCloudAudioPlayer(appContext.cacheDir),
            )
        },
        cloudSttFactory = { cfg, keyProvider ->
            cloudSttEngineFactory?.invoke(cfg, keyProvider) ?: CloudSttEngine(
                provider = cfg.sttProvider,
                model = cfg.sttModel,
                customBaseUrl = cfg.sttCustomBaseUrl,
                apiKeyProvider = keyProvider,
            )
        },
        onFallbackNotice = { banner ->
            runOnMain {
                if (!isReleased) {
                    onVoiceRecoveryError(banner)
                }
            }
        },
    )

    fun updateEngineConfig(
        config: VoiceEngineConfig,
        apiKeyProvider: (String) -> String?,
    ) {
        if (isReleased) return
        engineRegistry.configure(config, apiKeyProvider)
        val missingKey = config.ttsProvider.requiresApiKey && !engineRegistry.hasApiKeyFor(config.ttsProvider)
        runOnMain {
            if (isReleased) return@runOnMain
            _state.update {
                it.copy(
                    ttsProvider = config.ttsProvider,
                    sttProvider = config.sttProvider,
                    ttsProviderMissingKey = missingKey,
                )
            }
            refreshAvailableVoices()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun abandonAudioFocusIfIdle() {
        val hasTts = activeVoiceUtteranceId != null ||
            activePreviewUtteranceId != null ||
            activeStandaloneUtteranceId != null
        if (!hasTts && !pausedByTransientAudioFocus) {
            audioFocusController.abandonFocus()
        }
    }

    private fun defaultListeningHint(st: VoiceModeUiState): String = when {
        st.briefingQueue?.isActive == true && st.isPlaybackOnly ->
            "Use Mark read, Skip, or Follow up."
        st.briefingQueue?.isActive == true ->
            "Say \"next\", \"mark read\", or \"follow up\"."
        st.micMuted -> "Microphone muted"
        else -> "Listening. Ask anything."
    }

    private fun stopAllTtsInternal() {
        activeVoiceUtteranceId = null
        activePreviewUtteranceId = null
        activeStandaloneUtteranceId = null
        pendingSpeechAfterInit = null
        pendingStandaloneSpeech = null
        engineRegistry.stopSpeaking()
        _state.update { it.copy(speakingMessageId = null) }
    }

    fun initializeTtsIfNeeded() {
        if (isReleased) return
        if (engineRegistry.isActiveTtsCloud()) {
            refreshAvailableVoices()
            return
        }
        initializeSystemTtsIfNeeded()
    }

    private fun initializeSystemTtsIfNeeded() {
        if (isReleased || tts != null) return
        var createdTts: TextToSpeech? = null
        var syncInitStatus: Int? = null
        var constructorDone = false
        createdTts = TextToSpeech(appContext) { status ->
            if (!constructorDone) {
                syncInitStatus = status
            } else {
                handleTtsInitResult(createdTts, status)
            }
        }
        constructorDone = true
        if (isReleased) {
            runCatching { createdTts.shutdown() }
        } else {
            tts = createdTts
            syncInitStatus?.let { handleTtsInitResult(createdTts, it) }
        }
    }

    internal fun handleTtsInitResult(createdTts: TextToSpeech?, status: Int) {
        runOnMain {
            if (isReleased || (tts != null && tts !== createdTts)) {
                runCatching { createdTts?.shutdown() }
                if (isReleased) {
                    tts = null
                    ttsReady = false
                }
                return@runOnMain
            }
            if (tts == null && createdTts != null) {
                tts = createdTts
            }
            val activeTts = createdTts ?: tts
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                activeTts?.language = Locale.getDefault()
                activeTts?.setSpeechRate(_state.value.speed)
                _state.value.selectedVoiceId?.let { savedId ->
                    runCatching { activeTts?.voices?.firstOrNull { it.name == savedId } }.getOrNull()?.let { match ->
                        activeTts?.voice = match
                    }
                }
                activeTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        handleTtsStart(utteranceId)
                    }

                    override fun onDone(utteranceId: String?) {
                        handleTtsDone(utteranceId, interrupted = false)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        handleTtsDone(utteranceId, interrupted = interrupted)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        handleTtsDone(utteranceId, interrupted = false)
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        handleTtsDone(utteranceId, interrupted = false)
                    }
                })
                refreshAvailableVoices()
                if (pendingSystemFallbackInitCallbacks.isNotEmpty()) {
                    val callbacks = pendingSystemFallbackInitCallbacks.toList()
                    pendingSystemFallbackInitCallbacks.clear()
                    callbacks.forEach { it(true) }
                }
                pendingSpeechAfterInit?.let { queued ->
                    pendingSpeechAfterInit = null
                    speak(queued)
                } ?: pendingStandaloneSpeech?.let { (msgId, queuedText) ->
                    pendingStandaloneSpeech = null
                    speakStandaloneInternal(msgId, queuedText)
                }
            } else {
                if (pendingSystemFallbackInitCallbacks.isNotEmpty()) {
                    val callbacks = pendingSystemFallbackInitCallbacks.toList()
                    pendingSystemFallbackInitCallbacks.clear()
                    callbacks.forEach { it(false) }
                }
                val msg = VoiceErrorMapper.TTS_INIT_FAILED_MESSAGE
                val hadPendingSpeech = pendingSpeechAfterInit != null ||
                    pendingStandaloneSpeech != null ||
                    _state.value.speakingMessageId != null
                runCatching { createdTts?.shutdown() }
                tts = null
                ttsReady = false
                stopAllTtsInternal()
                if (_state.value.isActive && _state.value.phase == VoiceModePhase.PROCESSING) {
                    _state.update {
                        val next = it.copy(
                            phase = VoiceModePhase.LISTENING,
                            errorMessage = msg,
                        )
                        next.copy(statusHint = defaultListeningHint(next))
                    }
                    if (!_state.value.micMuted && !_state.value.isPlaybackOnly && !_state.value.isRetryPaused) {
                        startListeningInternal()
                    } else {
                        abandonAudioFocusIfIdle()
                    }
                } else {
                    _state.update { it.copy(errorMessage = msg) }
                    abandonAudioFocusIfIdle()
                }
                if (hadPendingSpeech) {
                    onVoiceError(msg)
                }
            }
        }
    }

    internal fun handleTtsStart(utteranceId: String?) {
        runOnMain {
            if (isReleased || utteranceId == null) return@runOnMain
            if (utteranceId == activeStandaloneUtteranceId || utteranceId == activePreviewUtteranceId) {
                return@runOnMain
            }
            if (utteranceId != activeVoiceUtteranceId) {
                return@runOnMain
            }
            if (_state.value.isActive) {
                _state.update {
                    it.copy(
                        phase = VoiceModePhase.SPEAKING,
                        statusHint = "Agynt is speaking...",
                        errorMessage = null,
                    )
                }
            }
        }
    }

    internal fun handleTtsDone(utteranceId: String?, interrupted: Boolean = false) {
        runOnMain {
            if (isReleased || utteranceId == null) return@runOnMain
            when (utteranceId) {
                activeStandaloneUtteranceId -> {
                    activeStandaloneUtteranceId = null
                    _state.update { it.copy(speakingMessageId = null) }
                    abandonAudioFocusIfIdle()
                }
                activePreviewUtteranceId -> {
                    activePreviewUtteranceId = null
                    val st = _state.value
                    when {
                        st.isActive && !st.micMuted && !st.isRetryPaused -> startListeningInternal()
                        st.isDictating -> {
                            if (!startListeningInternal()) {
                                _rmsLevel.value = 0f
                                _state.update { it.copy(isDictating = false, partialTranscript = "") }
                            }
                        }
                        else -> abandonAudioFocusIfIdle()
                    }
                }
                activeVoiceUtteranceId -> {
                    activeVoiceUtteranceId = null
                    if (!interrupted && _state.value.isActive) {
                        consecutiveRecoverableCount = 0
                        _state.update {
                            it.copy(
                                phase = VoiceModePhase.LISTENING,
                                statusHint = defaultListeningHint(it),
                            )
                        }
                        if (!_state.value.micMuted && !_state.value.isPlaybackOnly && !_state.value.isRetryPaused) {
                            startListeningInternal()
                        } else {
                            abandonAudioFocusIfIdle()
                        }
                    } else {
                        abandonAudioFocusIfIdle()
                    }
                }
                else -> Unit // Stale or superseded utterance ID; ignore.
            }
        }
    }

    internal fun handleAudioFocusChange(focusChange: Int) {
        runOnMain {
            if (isReleased) return@runOnMain
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    pausedByTransientAudioFocus = false
                    audioFocusController.abandonFocus()
                    val st = _state.value
                    if (st.isDictating) {
                        stopDictationInternal()
                    }
                    stopAllTtsInternal()
                    if (st.isActive) {
                        stopListeningInternal()
                        _rmsLevel.value = 0f
                        _state.update {
                            it.copy(
                                phase = VoiceModePhase.IDLE,
                                isRetryPaused = true,
                                errorMessage = "Audio focus lost.",
                                statusHint = "Audio focus lost. Tap Retry to resume.",
                            )
                        }
                        onVoiceError("Audio focus lost.")
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    val st = _state.value
                    if (st.isDictating) {
                        stopDictationInternal()
                    }
                    if (activeStandaloneUtteranceId != null || pendingStandaloneSpeech != null || activePreviewUtteranceId != null) {
                        stopAllTtsInternal()
                    }
                    if (st.isActive) {
                        val shouldResumeOnGain = speechRecognizer != null ||
                            isSttListening ||
                            isRestartScheduled ||
                            activeVoiceUtteranceId != null ||
                            st.phase == VoiceModePhase.SPEAKING ||
                            st.phase == VoiceModePhase.LISTENING ||
                            st.phase == VoiceModePhase.CONNECTING
                        if (shouldResumeOnGain && !st.micMuted && !st.isRetryPaused) {
                            pausedByTransientAudioFocus = true
                        }
                        stopListeningInternal()
                        if (st.phase == VoiceModePhase.SPEAKING || activeVoiceUtteranceId != null) {
                            stopAllTtsInternal()
                        }
                        _rmsLevel.value = 0f
                        _state.update {
                            it.copy(
                                statusHint = "Paused for another audio app...",
                            )
                        }
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (pausedByTransientAudioFocus) {
                        pausedByTransientAudioFocus = false
                        val st = _state.value
                        if (st.isActive && !st.micMuted && !st.isRetryPaused) {
                            _state.update {
                                it.copy(
                                    phase = VoiceModePhase.LISTENING,
                                    statusHint = "Listening. Ask anything.",
                                )
                            }
                            startListeningInternal()
                        }
                    }
                }
            }
        }
    }

    fun onAppBackgrounded(preserveVoiceCockpit: Boolean = false) {
        runOnMain {
            if (isReleased) return@runOnMain
            val st = _state.value
            if (st.isDictating) {
                stopDictationInternal()
            }
            if (st.isActive && preserveVoiceCockpit) {
                // Keep Voice Cockpit listening and TTS playback alive under AgyntSessionService.
                if (
                    activeStandaloneUtteranceId != null ||
                    pendingStandaloneSpeech != null ||
                    activePreviewUtteranceId != null ||
                    _state.value.speakingMessageId != null
                ) {
                    stopStandaloneSpeech()
                }
                return@runOnMain
            }
            pausedByTransientAudioFocus = false
            if (st.isActive) {
                stopVoiceModeInternal()
            }
            if (
                activeStandaloneUtteranceId != null ||
                pendingStandaloneSpeech != null ||
                activePreviewUtteranceId != null ||
                _state.value.speakingMessageId != null
            ) {
                stopAllTtsInternal()
            }
            abandonAudioFocusIfIdle()
        }
    }

    fun setScreenOffCockpitEnabled(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(screenOffCockpitEnabled = enabled) }
        onScreenOffCockpitChanged(enabled)
    }

    fun setApprovalQueue(items: List<VoiceApprovalQueueItem>) {
        if (isReleased) return
        _state.update { it.copy(approvalQueue = items) }
    }

    fun setActiveSessions(sessions: List<VoiceActiveSessionItem>) {
        if (isReleased) return
        _state.update { it.copy(activeSessions = sessions) }
    }

    fun refreshAudioRoute() {
        if (isReleased) return
        val devices = runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map { it.type }.orEmpty()
        }.getOrDefault(emptyList())
        val (label, isBluetooth) = VoiceAudioRouteResolver.resolve(devices)
        _state.update {
            if (it.audioRouteLabel == label && it.isBluetoothRoute == isBluetooth) {
                it
            } else {
                it.copy(audioRouteLabel = label, isBluetoothRoute = isBluetooth)
            }
        }
    }

    private fun registerAudioRouteMonitor() {
        val am = audioManager ?: return
        if (audioDeviceCallback != null) {
            refreshAudioRoute()
            return
        }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshAudioRoute()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshAudioRoute()
            }
        }
        audioDeviceCallback = callback
        runCatching { am.registerAudioDeviceCallback(callback, mainHandler) }
        refreshAudioRoute()
    }

    private fun unregisterAudioRouteMonitor() {
        val cb = audioDeviceCallback ?: return
        audioDeviceCallback = null
        runCatching { audioManager?.unregisterAudioDeviceCallback(cb) }
    }

    private fun listSystemVoices(): List<VoiceOption> {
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
        return VoiceLabelFormatter.formatOptions(descriptors)
    }

    private fun refreshAvailableVoices() {
        val options = engineRegistry.listVoicesForActiveTts()
        val currentId = if (engineRegistry.isActiveTtsCloud()) {
            options.firstOrNull()?.id
        } else {
            runCatching { tts?.voice?.name }.getOrNull()
        }
        _state.update { st ->
            val keepExisting = st.selectedVoiceId != null &&
                (options.isEmpty() || options.any { it.id == st.selectedVoiceId })
            st.copy(
                availableVoices = options,
                selectedVoiceId = if (keepExisting) st.selectedVoiceId else currentId,
            )
        }
    }

    internal fun isRecognitionAvailable(): Boolean = engineRegistry.isRecognitionAvailable()

    internal var elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() }

    fun setSessionScope(scope: VoiceSessionScope, label: String) {
        if (isReleased) return
        _state.update {
            it.copy(
                sessionScope = scope,
                sessionScopeLabel = label,
            )
        }
    }

    fun setAttachedPriorScreen(snapshot: PriorScreenSnapshot?) {
        if (isReleased) return
        val nowMs = elapsedRealtimeProvider()
        val fresh = snapshot?.takeIf { it.isFresh(nowMs) }
        _state.update {
            it.copy(
                attachedPriorScreen = fresh,
                attachedPriorScreenAgeSeconds = fresh?.ageSeconds(nowMs) ?: 0L,
            )
        }
    }

    fun consumeAttachedPriorScreenIfFresh(): PriorScreenSnapshot? {
        val current = _state.value.attachedPriorScreen ?: return null
        val nowMs = elapsedRealtimeProvider()
        _state.update {
            it.copy(
                attachedPriorScreen = null,
                attachedPriorScreenAgeSeconds = 0L,
            )
        }
        return current.takeIf { it.isFresh(nowMs) }
    }

    fun setBriefingQueue(queue: VoiceBriefingQueueState?) {
        if (isReleased) return
        _state.update {
            val next = it.copy(briefingQueue = queue)
            if (next.phase == VoiceModePhase.LISTENING) {
                next.copy(statusHint = defaultListeningHint(next))
            } else {
                next
            }
        }
    }

    fun startVoiceMode(
        allowPlaybackOnly: Boolean = false,
        forcePlaybackOnly: Boolean = false,
    ) {
        runOnMain {
            if (isReleased) return@runOnMain
            val canRecognize = !forcePlaybackOnly && isRecognitionAvailable()
            if (!canRecognize) {
                if (!allowPlaybackOnly) {
                    val msg = VoiceErrorMapper.UNAVAILABLE_MESSAGE
                    _state.update { it.copy(errorMessage = msg) }
                    reportError(
                        VoiceRecoveryBannerState(
                            message = msg,
                            action = VoiceRecoveryAction.RETRY,
                            mode = VoiceRecoveryMode.VOICE,
                        ),
                    )
                    return@runOnMain
                }
                pausedByTransientAudioFocus = false
                stopDictationInternal()
                stopListeningInternal()
                initializeTtsIfNeeded()
                consecutiveErrorCount = 0
                consecutiveRecoverableCount = 0
                if (voiceStartedAtMs == 0L) voiceStartedAtMs = System.currentTimeMillis()
                _state.update {
                    val next = it.copy(
                        isActive = true,
                        isDictating = false,
                        isPlaybackOnly = true,
                        micMuted = true,
                        minimized = false,
                        phase = VoiceModePhase.LISTENING,
                        partialTranscript = "",
                        errorMessage = null,
                        isRetryPaused = false,
                        speakingMessageId = null,
                    )
                    next.copy(statusHint = defaultListeningHint(next))
                }
                startElapsedTimer()
                registerAudioRouteMonitor()
                return@runOnMain
            }
            pausedByTransientAudioFocus = false
            if (_state.value.isActive) {
                initializeTtsIfNeeded()
                registerAudioRouteMonitor()
                consecutiveErrorCount = 0
                consecutiveRecoverableCount = 0
                _state.update {
                    it.copy(
                        isDictating = false,
                        isPlaybackOnly = false,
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
                return@runOnMain
            }
            stopDictationInternal()
            stopAllTtsInternal()
            initializeTtsIfNeeded()
            consecutiveErrorCount = 0
            consecutiveRecoverableCount = 0
            voiceStartedAtMs = System.currentTimeMillis()
            _state.update {
                it.copy(
                    isActive = true,
                    isDictating = false,
                    isPlaybackOnly = false,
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
                registerAudioRouteMonitor()
            } else if (allowPlaybackOnly) {
                _state.update {
                    val next = it.copy(
                        isActive = true,
                        isPlaybackOnly = true,
                        micMuted = true,
                        phase = VoiceModePhase.LISTENING,
                        errorMessage = null,
                        isRetryPaused = false,
                    )
                    next.copy(statusHint = defaultListeningHint(next))
                }
                startElapsedTimer()
                registerAudioRouteMonitor()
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
                abandonAudioFocusIfIdle()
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
        runOnMain {
            if (isReleased) return@runOnMain
            if (!isRecognitionAvailable()) {
                val msg = VoiceErrorMapper.UNAVAILABLE_MESSAGE
                _state.update { it.copy(errorMessage = msg) }
                reportError(
                    VoiceRecoveryBannerState(
                        message = msg,
                        action = VoiceRecoveryAction.RETRY,
                        mode = VoiceRecoveryMode.DICTATE,
                    ),
                )
                return@runOnMain
            }
            if (_state.value.isDictating) return@runOnMain

            // Keep inline dictation, standalone TTS, and full Voice Mode strictly mutually exclusive.
            if (_state.value.isActive) {
                stopVoiceModeInternal()
            }
            if (
                activeStandaloneUtteranceId != null ||
                pendingStandaloneSpeech != null ||
                activePreviewUtteranceId != null ||
                _state.value.speakingMessageId != null
            ) {
                stopAllTtsInternal()
            }

            consecutiveErrorCount = 0
            consecutiveRecoverableCount = 0
            _rmsLevel.value = 0f
            _state.update {
                it.copy(
                    isActive = false,
                    isDictating = true,
                    phase = VoiceModePhase.IDLE,
                    partialTranscript = "",
                    errorMessage = null,
                )
            }
            if (!startListeningInternal()) {
                _rmsLevel.value = 0f
                _state.update { it.copy(isDictating = false, partialTranscript = "") }
                abandonAudioFocusIfIdle()
            }
        }
    }

    fun stopDictation() {
        runOnMain {
            stopDictationInternal()
        }
    }

    fun stopVoiceMode(): Long {
        val duration = if (voiceStartedAtMs > 0L) {
            ((System.currentTimeMillis() - voiceStartedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            _state.value.elapsedSeconds
        }
        runOnMain {
            stopVoiceModeInternal()
        }
        return duration
    }

    private fun stopVoiceModeInternal() {
        stopElapsedTimer()
        unregisterAudioRouteMonitor()
        stopListeningInternal()
        stopAllTtsInternal()
        pausedByTransientAudioFocus = false
        voiceStartedAtMs = 0L
        consecutiveErrorCount = 0
        consecutiveRecoverableCount = 0
        _rmsLevel.value = 0f
        _state.update {
            it.copy(
                isActive = false,
                isDictating = false,
                isPlaybackOnly = false,
                phase = VoiceModePhase.IDLE,
                partialTranscript = "",
                showVoicePicker = false,
                errorMessage = null,
                isRetryPaused = false,
                speakingMessageId = null,
                briefingQueue = null,
                attachedPriorScreen = null,
                attachedPriorScreenAgeSeconds = 0L,
            )
        }
        abandonAudioFocusIfIdle()
    }

    private fun stopDictationInternal() {
        if (!_state.value.isDictating) return
        stopListeningInternal()
        _rmsLevel.value = 0f
        _state.update { it.copy(isDictating = false, partialTranscript = "") }
        abandonAudioFocusIfIdle()
    }

    fun toggleMicMuted() {
        runOnMain {
            if (isReleased) return@runOnMain
            if (_state.value.isPlaybackOnly) {
                return@runOnMain
            }
            val nextMuted = !_state.value.micMuted
            if (!nextMuted) {
                consecutiveErrorCount = 0
                consecutiveRecoverableCount = 0
            } else {
                _rmsLevel.value = 0f
            }
            _state.update {
                val updated = it.copy(
                    micMuted = nextMuted,
                    isRetryPaused = if (!nextMuted) false else it.isRetryPaused,
                    errorMessage = if (!nextMuted) null else it.errorMessage,
                )
                updated.copy(statusHint = defaultListeningHint(updated))
            }
            if (nextMuted) {
                pausedByTransientAudioFocus = false
                stopListeningInternal()
                abandonAudioFocusIfIdle()
            } else if (_state.value.isActive && _state.value.phase != VoiceModePhase.SPEAKING) {
                startListeningInternal()
            }
        }
    }

    fun toggleAgentMuted() {
        runOnMain {
            if (isReleased) return@runOnMain
            val nextMuted = !_state.value.agentMuted
            _state.update { it.copy(agentMuted = nextMuted) }
            if (nextMuted) {
                stopAllTtsInternal()
                if (_state.value.isActive && !_state.value.micMuted && !_state.value.isRetryPaused) {
                    _state.update { it.copy(phase = VoiceModePhase.LISTENING, statusHint = "Listening. Ask anything.") }
                    startListeningInternal()
                } else {
                    abandonAudioFocusIfIdle()
                }
            }
        }
    }

    fun setMinimized(minimized: Boolean) {
        if (isReleased) return
        if (minimized) {
            _rmsLevel.value = 0f
        }
        _state.update { it.copy(minimized = minimized) }
    }

    fun setShowVoicePicker(show: Boolean) {
        if (isReleased) return
        if (show) initializeTtsIfNeeded()
        _state.update { it.copy(showVoicePicker = show) }
    }

    fun selectVoice(voiceId: String, preview: Boolean = true) {
        runOnMain {
            if (isReleased) return@runOnMain
            engineRegistry.activeTtsEngine().selectVoice(voiceId)
            _state.update { it.copy(selectedVoiceId = voiceId) }
            onVoiceSelected(voiceId)
            val canSpeakPreview = preview &&
                (engineRegistry.isActiveTtsCloud() || ttsReady || ttsSpeakDelegate != null) &&
                !_state.value.agentMuted
            if (canSpeakPreview) {
                playPreviewUtterance(voiceId)
            }
        }
    }

    fun previewCurrentVoice() {
        runOnMain {
            if (isReleased) return@runOnMain
            if (!engineRegistry.isActiveTtsCloud() && !ttsReady && ttsSpeakDelegate == null) {
                initializeTtsIfNeeded()
                return@runOnMain
            }
            playPreviewUtterance(_state.value.selectedVoiceId)
        }
    }

    private fun playPreviewUtterance(voiceId: String?) {
        val wasDictating = _state.value.isDictating
        if (_state.value.isActive || wasDictating) {
            stopListeningInternal()
        }
        pendingStandaloneSpeech = null
        activeStandaloneUtteranceId = null
        activeVoiceUtteranceId = null
        val previewUtteranceId = "preview_${UUID.randomUUID()}"
        activePreviewUtteranceId = previewUtteranceId
        _state.update { it.copy(speakingMessageId = null) }

        val focusGranted = audioFocusController.requestFocus(
            VoiceAudioFocusMode.PLAYBACK,
            ::handleAudioFocusChange,
        )
        val previewText = "Hi, I'm Agynt. Ready when you are."
        val started = if (focusGranted) {
            engineRegistry.speak(
                request = TtsSpeakRequest(
                    text = previewText,
                    utteranceId = previewUtteranceId,
                    voiceId = voiceId,
                    speed = _state.value.speed,
                    model = engineRegistry.config.effectiveTtsModel(),
                ),
                listener = createTtsPlaybackListener(isStandalone = false, isPreview = true),
            )
        } else {
            false
        }
        if (!started) {
            activePreviewUtteranceId = null
            val st = _state.value
            when {
                st.isActive && !st.micMuted && !st.isRetryPaused -> startListeningInternal()
                st.isDictating -> {
                    if (!startListeningInternal()) {
                        _rmsLevel.value = 0f
                        _state.update { it.copy(isDictating = false, partialTranscript = "") }
                        abandonAudioFocusIfIdle()
                    }
                }
                else -> abandonAudioFocusIfIdle()
            }
        }
    }

    private fun createTtsPlaybackListener(
        isStandalone: Boolean,
        isPreview: Boolean,
    ): TtsPlaybackListener = object : TtsPlaybackListener {
        override fun onStart(utteranceId: String) {
            handleTtsStart(utteranceId)
        }

        override fun onDone(utteranceId: String, interrupted: Boolean) {
            handleTtsDone(utteranceId, interrupted = interrupted)
        }

        override fun onError(utteranceId: String, errorMessage: String, isFallbackEligible: Boolean) {
            runOnMain {
                if (isReleased) return@runOnMain
                val msg = errorMessage.ifBlank { VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE }
                if (isStandalone && utteranceId == activeStandaloneUtteranceId) {
                    activeStandaloneUtteranceId = null
                    _state.update { it.copy(errorMessage = msg, speakingMessageId = null) }
                    onVoiceError(msg)
                    abandonAudioFocusIfIdle()
                } else if (isPreview && utteranceId == activePreviewUtteranceId) {
                    activePreviewUtteranceId = null
                    _state.update { it.copy(errorMessage = msg) }
                    onVoiceError(msg)
                    abandonAudioFocusIfIdle()
                } else if (!isStandalone && !isPreview && utteranceId == activeVoiceUtteranceId) {
                    activeVoiceUtteranceId = null
                    _state.update { it.copy(errorMessage = msg) }
                    onVoiceError(msg)
                    resumeListening()
                }
            }
        }
    }

    fun cycleSpeed() {
        if (isReleased) return
        val steps = listOf(0.85f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val cur = _state.value.speed
        val next = steps.firstOrNull { it > cur + 0.01f } ?: steps.first()
        setSpeed(next)
    }

    fun setSpeed(speed: Float) {
        if (isReleased) return
        val clamped = speed.coerceIn(0.75f, 2.0f)
        _state.update { it.copy(speed = clamped) }
        onSpeedChanged(clamped)
        runOnMain {
            if (!isReleased) engineRegistry.activeTtsEngine().setSpeed(clamped)
        }
    }

    fun setWorkingHint(hint: String) {
        runOnMain {
            if (isReleased || !_state.value.isActive) return@runOnMain
            _state.update { it.copy(phase = VoiceModePhase.PROCESSING, statusHint = hint) }
            val cur = _state.value
            if (!cur.micMuted && !cur.isRetryPaused && speechRecognizer == null && !isSttListening && !isRestartScheduled) {
                scheduleListenRestart(250L)
            }
        }
    }

    fun resumeListening(hint: String? = null) {
        runOnMain {
            if (isReleased || !_state.value.isActive) return@runOnMain
            val cur = _state.value
            val nextHint = hint ?: defaultListeningHint(cur)
            _state.update {
                it.copy(
                    phase = VoiceModePhase.LISTENING,
                    partialTranscript = "",
                    statusHint = nextHint,
                )
            }
            if (!cur.micMuted && !cur.isPlaybackOnly && !cur.isRetryPaused && speechRecognizer == null && !isSttListening && !isRestartScheduled) {
                startListeningInternal()
            } else if (cur.micMuted || cur.isPlaybackOnly || cur.isRetryPaused) {
                abandonAudioFocusIfIdle()
            }
        }
    }

    fun retryListening() {
        runOnMain {
            if (isReleased || !_state.value.isActive) return@runOnMain
            pausedByTransientAudioFocus = false
            consecutiveErrorCount = 0
            consecutiveRecoverableCount = 0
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
        if (isReleased) return
        val spoken = VoiceSpeechFormatter.toSpokenText(rawText)
        if (spoken.isBlank()) {
            resumeListening()
            return
        }
        runOnMain {
            if (isReleased) return@runOnMain
            _state.update { it.copy(lastSpokenReply = spoken) }
            if (!_state.value.isActive) return@runOnMain
            if (_state.value.agentMuted) {
                _state.update {
                    it.copy(
                        phase = VoiceModePhase.LISTENING,
                        statusHint = if (it.micMuted) "Microphone muted" else "Listening. Ask anything.",
                    )
                }
                if (!_state.value.micMuted && !_state.value.isRetryPaused) {
                    startListeningInternal()
                } else {
                    abandonAudioFocusIfIdle()
                }
                return@runOnMain
            }
            if (interruptMic) stopListeningInternal()
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            activePreviewUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
            if (!engineRegistry.isActiveTtsCloud() && !ttsReady && ttsSpeakDelegate == null) {
                pendingSpeechAfterInit = spoken
                initializeTtsIfNeeded()
                return@runOnMain
            }
            if (!audioFocusController.requestFocus(VoiceAudioFocusMode.PLAYBACK, ::handleAudioFocusChange)) {
                activeVoiceUtteranceId = null
                resumeListening()
                return@runOnMain
            }
            val utteranceId = "agt_${UUID.randomUUID()}"
            activeVoiceUtteranceId = utteranceId
            val started = engineRegistry.speak(
                request = TtsSpeakRequest(
                    text = spoken,
                    utteranceId = utteranceId,
                    voiceId = _state.value.selectedVoiceId,
                    speed = _state.value.speed,
                    model = engineRegistry.config.effectiveTtsModel(),
                ),
                listener = createTtsPlaybackListener(isStandalone = false, isPreview = false),
            )
            if (!started) {
                val msg = VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE
                _state.update { it.copy(errorMessage = msg) }
                onVoiceError(msg)
                activeVoiceUtteranceId = null
                resumeListening()
            }
        }
    }

    /**
     * Speaks a single message aloud without activating Voice Mode or opening the microphone.
     */
    fun speakStandalone(messageId: String, rawText: String) {
        if (isReleased) return
        val spoken = VoiceSpeechFormatter.toSpokenText(rawText, maxChars = 4000)
        if (spoken.isBlank()) return
        runOnMain {
            if (isReleased) return@runOnMain
            if (_state.value.isDictating) stopDictationInternal()
            if (_state.value.isActive) stopVoiceModeInternal()
            _state.update { it.copy(speakingMessageId = messageId, errorMessage = null) }
            if (!engineRegistry.isActiveTtsCloud() && !ttsReady && ttsSpeakDelegate == null) {
                pendingStandaloneSpeech = messageId to spoken
                initializeTtsIfNeeded()
                return@runOnMain
            }
            speakStandaloneInternal(messageId, spoken)
        }
    }

    private fun speakStandaloneInternal(messageId: String, spoken: String) {
        if (isReleased) return
        if (!audioFocusController.requestFocus(VoiceAudioFocusMode.PLAYBACK, ::handleAudioFocusChange)) {
            activeStandaloneUtteranceId = null
            _state.update { it.copy(speakingMessageId = null) }
            return
        }
        val utteranceId = "standalone_${UUID.randomUUID()}"
        activeVoiceUtteranceId = null
        activePreviewUtteranceId = null
        activeStandaloneUtteranceId = utteranceId
        _state.update { it.copy(speakingMessageId = messageId) }
        val started = engineRegistry.speak(
            request = TtsSpeakRequest(
                text = spoken,
                utteranceId = utteranceId,
                voiceId = _state.value.selectedVoiceId,
                speed = _state.value.speed,
                model = engineRegistry.config.effectiveTtsModel(),
            ),
            listener = createTtsPlaybackListener(isStandalone = true, isPreview = false),
        )
        if (!started) {
            val msg = VoiceErrorMapper.TTS_SPEAK_FAILED_MESSAGE
            _state.update { it.copy(errorMessage = msg, speakingMessageId = null) }
            onVoiceError(msg)
            activeStandaloneUtteranceId = null
            abandonAudioFocusIfIdle()
        }
    }

    fun stopStandaloneSpeech() {
        runOnMain {
            if (isReleased) return@runOnMain
            val hadStandalone = activeStandaloneUtteranceId != null ||
                pendingStandaloneSpeech != null ||
                _state.value.speakingMessageId != null
            pendingStandaloneSpeech = null
            activeStandaloneUtteranceId = null
            if (hadStandalone) {
                engineRegistry.stopSpeaking()
                _state.update { it.copy(speakingMessageId = null) }
                abandonAudioFocusIfIdle()
            }
        }
    }

    fun interruptSpeakingAndListen() {
        runOnMain {
            if (isReleased) return@runOnMain
            stopAllTtsInternal()
            val cur = _state.value
            if (cur.isActive && !cur.micMuted && !cur.isPlaybackOnly) {
                consecutiveErrorCount = 0
                consecutiveRecoverableCount = 0
                _state.update {
                    val updated = it.copy(
                        phase = VoiceModePhase.LISTENING,
                        isRetryPaused = false,
                        errorMessage = null,
                    )
                    updated.copy(statusHint = defaultListeningHint(updated))
                }
                startListeningInternal()
            } else {
                if (cur.isActive) {
                    _state.update {
                        val updated = it.copy(phase = VoiceModePhase.LISTENING)
                        updated.copy(statusHint = defaultListeningHint(updated))
                    }
                }
                abandonAudioFocusIfIdle()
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
        if (isReleased) return
        _rmsLevel.value = 0f
        val cur = _state.value
        if (cur.isDictating) {
            stopListeningInternal()
            _state.update { it.copy(isDictating = false) }
            abandonAudioFocusIfIdle()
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
                consecutiveRecoverableCount += 1
                val delayMs = VoiceRetryPolicy.nextRecoverableBackoffDelayMs(consecutiveRecoverableCount)
                if (delayMs != null) {
                    scheduleListenRestart(delayMs)
                } else {
                    stopListeningInternal()
                    val msg = VoiceErrorMapper.toUserMessage(error)
                    _state.update {
                        it.copy(
                            errorMessage = msg,
                            isRetryPaused = true,
                            statusHint = "Listening paused. Tap Retry to resume.",
                        )
                    }
                    abandonAudioFocusIfIdle()
                }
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
                    abandonAudioFocusIfIdle()
                }
            }
        }
    }

    internal fun handleEmptyRecognitionResult() {
        if (isReleased) return
        val cur = _state.value
        if (!cur.isActive || cur.micMuted || cur.isRetryPaused || cur.phase == VoiceModePhase.SPEAKING) return
        consecutiveRecoverableCount += 1
        val delayMs = VoiceRetryPolicy.nextRecoverableBackoffDelayMs(consecutiveRecoverableCount)
        if (delayMs != null) {
            scheduleListenRestart(delayMs)
        } else {
            stopListeningInternal()
            _state.update {
                it.copy(
                    errorMessage = "No speech detected. Tap Retry to resume.",
                    isRetryPaused = true,
                    statusHint = "Listening paused. Tap Retry to resume.",
                )
            }
            abandonAudioFocusIfIdle()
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
        // Android's system RecognitionService acquires its own exclusive transient capture focus
        // in another UID, so release any app-held PLAYBACK focus before starting recognition.
        pausedByTransientAudioFocus = false
        audioFocusController.abandonFocus()

        val sttListener = object : SttListener {
            override fun onReadyForSpeech() {
                runOnMain {
                    if (isReleased) return@runOnMain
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
            }

            override fun onRmsChanged(level: Float) {
                val cur = _state.value
                if (!cur.isActive || cur.minimized || cur.micMuted) return
                _rmsLevel.value = level.coerceIn(0f, 1f)
            }

            override fun onPartialResult(text: String) {
                val partial = text.trim()
                if (partial.isEmpty()) return
                runOnMain {
                    if (isReleased) return@runOnMain
                    _state.update { it.copy(partialTranscript = partial) }
                    if (_state.value.isDictating) onDictationPartial(partial)
                }
            }

            override fun onFinalResult(text: String) {
                runOnMain {
                    if (isReleased) return@runOnMain
                    val best = text.trim()
                    val cur = _state.value
                    _rmsLevel.value = 0f
                    _state.update { it.copy(partialTranscript = "") }

                    if (cur.isDictating) {
                        stopListeningInternal()
                        _state.update { it.copy(isDictating = false) }
                        abandonAudioFocusIfIdle()
                        if (best.isNotEmpty()) onDictationFinal(best)
                        return@runOnMain
                    }

                    if (cur.isActive) {
                        if (best.isNotEmpty()) {
                            stopListeningInternal()
                            consecutiveErrorCount = 0
                            consecutiveRecoverableCount = 0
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
                            val updated = _state.value
                            if (
                                updated.isActive &&
                                !updated.micMuted &&
                                !updated.isPlaybackOnly &&
                                !updated.isRetryPaused &&
                                updated.phase != VoiceModePhase.PROCESSING &&
                                updated.phase != VoiceModePhase.SPEAKING &&
                                speechRecognizer == null &&
                                !isSttListening
                            ) {
                                scheduleListenRestart(350L)
                            }
                        } else if (!cur.micMuted && !cur.isRetryPaused) {
                            handleEmptyRecognitionResult()
                        }
                    }
                }
            }

            override fun onEndOfSpeech() {
                _rmsLevel.value = 0f
            }

            override fun onError(errorCode: Int, message: String, isFallbackEligible: Boolean) {
                runOnMain {
                    handleRecognitionError(errorCode)
                }
            }
        }

        val started = engineRegistry.startListening(mode = mode, listener = sttListener)
        if (!started) {
            stopListeningInternal()
            val msg = _state.value.errorMessage?.takeIf { it.isNotBlank() }
                ?: VoiceErrorMapper.INIT_FAILED_MESSAGE
            _state.update {
                it.copy(
                    errorMessage = msg,
                    isRetryPaused = it.isActive,
                )
            }
            abandonAudioFocusIfIdle()
            reportError(VoiceRecoveryBannerState(msg, VoiceRecoveryAction.RETRY, mode))
            return false
        }
        isSttListening = true
        return true
    }

    private fun scheduleListenRestart(delayMs: Long) {
        if (isReleased || isRestartScheduled) return
        val initial = _state.value
        if (
            !initial.isActive ||
            initial.micMuted ||
            initial.isPlaybackOnly ||
            initial.isRetryPaused ||
            initial.phase == VoiceModePhase.PROCESSING ||
            initial.phase == VoiceModePhase.SPEAKING
        ) {
            return
        }
        isRestartScheduled = true
        val runnable = Runnable {
            pendingRestartRunnable = null
            isRestartScheduled = false
            if (isReleased) return@Runnable
            val cur = _state.value
            if (
                cur.isActive &&
                !cur.micMuted &&
                !cur.isPlaybackOnly &&
                !cur.isRetryPaused &&
                cur.phase != VoiceModePhase.PROCESSING &&
                cur.phase != VoiceModePhase.SPEAKING
            ) {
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
        isSttListening = false
        engineRegistry.stopListening()
        speechRecognizer = null
    }

    private fun startElapsedTimer() {
        stopElapsedTimer()
        val runnable = object : Runnable {
            override fun run() {
                if (_state.value.isActive && voiceStartedAtMs > 0L) {
                    val secs = ((System.currentTimeMillis() - voiceStartedAtMs) / 1000L).coerceAtLeast(0L)
                    val nowElapsed = elapsedRealtimeProvider()
                    _state.update { st ->
                        val attached = st.attachedPriorScreen
                        val stillFresh = attached?.takeIf { it.isFresh(nowElapsed) }
                        st.copy(
                            elapsedSeconds = secs,
                            attachedPriorScreen = stillFresh,
                            attachedPriorScreenAgeSeconds = stillFresh?.ageSeconds(nowElapsed) ?: 0L,
                        )
                    }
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
        runOnMain {
            stopElapsedTimer()
            unregisterAudioRouteMonitor()
            stopListeningInternal()
            stopAllTtsInternal()
            audioFocusController.abandonFocus()
            engineRegistry.release()
            tts = null
            ttsReady = false
            pausedByTransientAudioFocus = false
            consecutiveErrorCount = 0
            consecutiveRecoverableCount = 0
            voiceStartedAtMs = 0L
            _rmsLevel.value = 0f
            _state.value = VoiceModeUiState()
        }
    }
}
