package us.snakepit.agynt.voice

import android.media.AudioDeviceInfo
import android.os.Build
import androidx.compose.runtime.Immutable
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.runtime.SecretRedactor

enum class VoiceApprovalSource {
    FOREGROUND_ACP,
    FOREGROUND_ACTION_GUARD,
    REMOTE_HANDOFF,
}

enum class VoiceCockpitMediaAction {
    PLAY_PAUSE,
    NEXT,
    PREVIOUS,
    STOP,
}

enum class VoiceCockpitResolvedMediaAction {
    INTERRUPT_TTS,
    TOGGLE_MIC_MUTE,
    APPROVE_ACTIVE,
    DENY_ACTIVE,
    NEXT_QUEUED_EVENT,
    END_VOICE_MODE,
}

@Immutable
data class VoiceApprovalQueueItem(
    val key: String,
    val source: VoiceApprovalSource,
    val conversationId: String,
    val requestId: String,
    val sessionLabel: String,
    val toolName: String = "",
    val toolTitle: String,
    val commandPreview: String,
    val isDestructive: Boolean,
    val isMandatoryOneTime: Boolean,
    val isRemoteHandoff: Boolean,
    val createdAtMs: Long = 0L,
    val isAutoApprovedByLease: Boolean = false,
) {
    val requiresOnScreenConfirmation: Boolean
        get() = isDestructive || isMandatoryOneTime

    val shouldSkipVoicePrompt: Boolean
        get() = isAutoApprovedByLease && !requiresOnScreenConfirmation

    val displayCommand: String
        get() = commandPreview.ifBlank { toolTitle }.ifBlank { "Tool execution requested" }
}

@Immutable
data class VoiceActiveSessionItem(
    val conversationId: String,
    val label: String,
    val statusSummary: String,
    val scope: VoiceSessionScope,
    val isFocused: Boolean,
    val isBusy: Boolean,
)

object VoiceMediaButtonMapper {
    fun resolve(
        action: VoiceCockpitMediaAction,
        isSpeaking: Boolean,
        hasPendingApproval: Boolean,
        hasQueuedBriefing: Boolean,
    ): VoiceCockpitResolvedMediaAction = when (action) {
        VoiceCockpitMediaAction.PLAY_PAUSE -> {
            if (isSpeaking) {
                VoiceCockpitResolvedMediaAction.INTERRUPT_TTS
            } else {
                VoiceCockpitResolvedMediaAction.TOGGLE_MIC_MUTE
            }
        }
        VoiceCockpitMediaAction.NEXT -> {
            when {
                hasPendingApproval -> VoiceCockpitResolvedMediaAction.APPROVE_ACTIVE
                hasQueuedBriefing -> VoiceCockpitResolvedMediaAction.NEXT_QUEUED_EVENT
                else -> VoiceCockpitResolvedMediaAction.NEXT_QUEUED_EVENT
            }
        }
        VoiceCockpitMediaAction.PREVIOUS -> {
            when {
                hasPendingApproval -> VoiceCockpitResolvedMediaAction.DENY_ACTIVE
                else -> VoiceCockpitResolvedMediaAction.NEXT_QUEUED_EVENT
            }
        }
        VoiceCockpitMediaAction.STOP -> {
            if (isSpeaking) {
                VoiceCockpitResolvedMediaAction.INTERRUPT_TTS
            } else {
                VoiceCockpitResolvedMediaAction.END_VOICE_MODE
            }
        }
    }
}

object VoiceAudioRouteResolver {
    fun resolve(outputDeviceTypes: Collection<Int>): Pair<String, Boolean> {
        val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            outputDeviceTypes.any {
                it == AudioDeviceInfo.TYPE_BLE_HEADSET || it == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
        val isBluetooth = isBleHeadset || outputDeviceTypes.any {
            it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it == AudioDeviceInfo.TYPE_HEARING_AID
        }
        if (isBluetooth) {
            return "Earbuds" to true
        }
        val isWiredHeadset = outputDeviceTypes.any {
            it == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (isWiredHeadset) {
            return "Headphones" to false
        }
        return "Phone" to false
    }
}

/**
 * Pure cross-session voice supervision queue that tracks pending approvals across
 * foreground ACP, Action Guard, and background SSH/Cloud remote handoffs.
 * Preserves stable FIFO ordering, redacts secrets before display or TTS, and
 * enforces destructive / mandatory one-time confirmation flags.
 */
class VoiceSupervisionQueue {
    private val orderedKeys = ArrayDeque<String>()
    private val itemsByKey = LinkedHashMap<String, VoiceApprovalQueueItem>()

    fun sync(candidates: List<VoiceApprovalQueueItem>): List<VoiceApprovalQueueItem> {
        val eligible = candidates.filterNot { it.shouldSkipVoicePrompt }
        val incomingByKey = eligible.associateBy { it.key }
        // Remove resolved / disappeared items
        val iter = orderedKeys.iterator()
        while (iter.hasNext()) {
            val key = iter.next()
            if (key !in incomingByKey) {
                iter.remove()
                itemsByKey.remove(key)
            }
        }
        // Update existing items and append new ones in order
        for (item in eligible) {
            if (item.key !in itemsByKey) {
                orderedKeys.addLast(item.key)
            }
            itemsByKey[item.key] = item
        }
        return snapshot()
    }

    fun snapshot(): List<VoiceApprovalQueueItem> =
        orderedKeys.mapNotNull { itemsByKey[it] }

    fun activeItem(): VoiceApprovalQueueItem? =
        orderedKeys.firstOrNull()?.let { itemsByKey[it] }

    fun skipToNext(): VoiceApprovalQueueItem? {
        if (orderedKeys.size > 1) {
            val head = orderedKeys.removeFirst()
            orderedKeys.addLast(head)
        }
        return activeItem()
    }

    fun clear() {
        orderedKeys.clear()
        itemsByKey.clear()
    }

    companion object {
        fun createActionGuardItem(
            conversationId: String,
            requestId: String,
            sessionLabel: String,
            toolName: String,
            headline: String,
            summary: String,
            isSensitive: Boolean,
            createdAtMs: Long = System.currentTimeMillis(),
        ): VoiceApprovalQueueItem {
            val redactedTitle = SecretRedactor.redact(headline.trim()).ifBlank { "Phone action" }
            val redactedSummary = SecretRedactor.redact(summary.trim())
            val combined = "$redactedTitle $redactedSummary"
            val mandatoryOneTime = isSensitive || ActionGuardBroker.isMandatoryOneTimeTool(toolName)
            return VoiceApprovalQueueItem(
                key = "guard:$requestId",
                source = VoiceApprovalSource.FOREGROUND_ACTION_GUARD,
                conversationId = conversationId,
                requestId = requestId,
                sessionLabel = sessionLabel.trim().ifBlank { "Local Voice" },
                toolName = toolName,
                toolTitle = redactedTitle,
                commandPreview = redactedSummary,
                isDestructive = VoiceCommandParser.isDestructiveCommand(combined),
                isMandatoryOneTime = mandatoryOneTime,
                isRemoteHandoff = false,
                createdAtMs = createdAtMs,
            )
        }

        fun createAcpPermissionItem(
            conversationId: String,
            requestId: String,
            sessionLabel: String,
            toolTitle: String,
            commandPreview: String,
            isRemoteHandoff: Boolean,
            createdAtMs: Long = System.currentTimeMillis(),
        ): VoiceApprovalQueueItem {
            val redactedTitle = SecretRedactor.redact(toolTitle.trim()).ifBlank { "Tool execution" }
            val redactedPreview = SecretRedactor.redact(commandPreview.trim())
            val combined = "$redactedTitle $redactedPreview"
            return VoiceApprovalQueueItem(
                key = "acp:$conversationId:$requestId",
                source = if (isRemoteHandoff) {
                    VoiceApprovalSource.REMOTE_HANDOFF
                } else {
                    VoiceApprovalSource.FOREGROUND_ACP
                },
                conversationId = conversationId,
                requestId = requestId,
                sessionLabel = sessionLabel.trim().ifBlank { "Agynt" },
                toolTitle = redactedTitle,
                commandPreview = redactedPreview,
                isDestructive = VoiceCommandParser.isDestructiveCommand(combined),
                isMandatoryOneTime = false,
                isRemoteHandoff = isRemoteHandoff,
                createdAtMs = createdAtMs,
            )
        }

        fun formatSpokenApprovalPrompt(item: VoiceApprovalQueueItem): String {
            val safeLabel = item.sessionLabel.trim().ifBlank { "Agynt" }
            val rawSummary = item.commandPreview.ifBlank { item.toolTitle }.ifBlank { "run a tool" }
            val safeSummary = VoiceSpeechFormatter.toSpokenText(
                SecretRedactor.redact(rawSummary),
                maxChars = 160,
            ).ifBlank { "run a tool" }
            return when {
                item.isDestructive ->
                    "$safeLabel proposed a destructive command: $safeSummary. On-screen confirmation is required."
                item.isMandatoryOneTime ->
                    "$safeLabel requests a sensitive phone action: $safeSummary. On-screen confirmation is required."
                else ->
                    "$safeLabel needs approval: $safeSummary. Say allow once or deny."
            }
        }
    }
}
