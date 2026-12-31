package us.snakepit.agynt.ui

import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.TimelineItem

data class RewindPlan(
    val retainedItems: List<TimelineItem>,
    val promptToSend: String,
    val truncatedMessageCount: Int,
    val attachments: List<ComposerAttachment> = emptyList(),
    val archivedAssistantMessage: TimelineItem.AssistantMessage? = null,
    val versionGroupId: String? = null,
) {
    val truncatesLaterTurns: Boolean
        get() = truncatedMessageCount > 0
}

/**
 * Pure, unit-testable helpers for per-message chat actions (quote, edit & resend,
 * regenerate, fork, and save to memory).
 */
object MessageActionsHelper {
    private const val MAX_SEEDED_TURNS = 16
    private const val MAX_TURN_CHARS = 1200

    /**
     * Prepends a Markdown blockquote for [quotedText] ahead of [replyText].
     */
    fun formatQuotedPrompt(quotedText: String, replyText: String): String {
        val cleanReply = replyText.trim()
        val cleanQuote = quotedText.trim()
        if (cleanQuote.isEmpty()) return cleanReply
        val quotedLines = cleanQuote
            .replace("\r\n", "\n")
            .lines()
            .joinToString("\n") { line ->
                if (line.isBlank()) ">" else "> $line"
            }
        return if (cleanReply.isEmpty()) quotedLines else "$quotedLines\n\n$cleanReply"
    }

    /**
     * Seeds prior [retainedItems] turns as a concise transcript prefix ahead of [nextUserPrompt]
     * when starting a fresh ACP session after Edit & Resend, Regenerate, or Fork.
     * Returns [nextUserPrompt] unchanged when there are no prior user/assistant turns.
     */
    fun buildSeededPrompt(retainedItems: List<TimelineItem>, nextUserPrompt: String): String {
        val cleanPrompt = nextUserPrompt.trim()
        val turns = retainedItems.mapNotNull { item ->
            when (item) {
                is TimelineItem.UserMessage -> {
                    val attHint = if (item.attachments.isNotEmpty()) {
                        " [Attached: ${item.attachments.joinToString(", ") { it.displayName }}]"
                    } else ""
                    "User: ${item.text.trim().take(MAX_TURN_CHARS)}$attHint"
                }
                is TimelineItem.AssistantMessage -> "Assistant: ${item.text.trim().take(MAX_TURN_CHARS)}"
                else -> null
            }
        }.takeLast(MAX_SEEDED_TURNS)

        if (turns.isEmpty()) return cleanPrompt

        return buildString {
            appendLine("[Prior conversation context]")
            turns.forEach { appendLine(it) }
            appendLine()
            appendLine("[Current message]")
            append(cleanPrompt)
        }
    }

    /**
     * Computes the timeline truncation plan for editing and resending [targetMessageId].
     * Returns null if [targetMessageId] is not a [TimelineItem.UserMessage] in [items].
     */
    fun computeEditRewind(
        items: List<TimelineItem>,
        targetMessageId: String,
        editedText: String,
    ): RewindPlan? {
        val idx = items.indexOfFirst { it.id == targetMessageId && it is TimelineItem.UserMessage }
        if (idx < 0) return null
        val targetMsg = items[idx] as TimelineItem.UserMessage
        val retained = items.subList(0, idx).toList()
        val trailingTurns = items.subList(idx + 1, items.size).count {
            it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage
        }
        return RewindPlan(
            retainedItems = retained,
            promptToSend = editedText.trim(),
            truncatedMessageCount = trailingTurns,
            attachments = targetMsg.attachments,
        )
    }

    /**
     * Computes the timeline truncation plan for regenerating [targetAssistantId].
     * Locates the preceding [TimelineItem.UserMessage], retains everything before it,
     * preserves [targetAssistantId] for sibling version archival, and counts any
     * conversational turns after [targetAssistantId] that will be discarded.
     */
    fun computeRegenerateRewind(
        items: List<TimelineItem>,
        targetAssistantId: String,
    ): RewindPlan? {
        val assistantIdx = items.indexOfFirst {
            it.id == targetAssistantId && it is TimelineItem.AssistantMessage
        }
        if (assistantIdx < 0) return null
        val targetAssistant = items[assistantIdx] as TimelineItem.AssistantMessage

        val userIdx = (assistantIdx - 1 downTo 0).firstOrNull {
            items[it] is TimelineItem.UserMessage
        } ?: return null
        val userMsg = items[userIdx] as TimelineItem.UserMessage

        val retained = items.subList(0, userIdx).toList()
        val trailingTurns = items.subList(assistantIdx + 1, items.size).count {
            it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage
        }
        val groupId = targetAssistant.versionGroupId?.takeIf { it.isNotBlank() }
            ?: "vg_${targetAssistant.id}"
        return RewindPlan(
            retainedItems = retained,
            promptToSend = userMsg.text,
            truncatedMessageCount = trailingTurns,
            attachments = userMsg.attachments,
            archivedAssistantMessage = targetAssistant,
            versionGroupId = groupId,
        )
    }

    /**
     * Projects a switched sibling response version onto [items] in place of [targetMessageId].
     * Returns null if [targetMessageId] is not an assistant message in [items].
     */
    fun applySwitchedAssistantVersion(
        items: List<TimelineItem>,
        targetMessageId: String,
        switchedMessageId: String,
        switchedText: String,
        versionGroupId: String,
        versionIndex: Int,
        versionCount: Int,
    ): List<TimelineItem>? {
        val idx = items.indexOfFirst {
            it.id == targetMessageId && it is TimelineItem.AssistantMessage
        }
        if (idx < 0) return null
        val existing = items[idx] as TimelineItem.AssistantMessage
        val replacement = existing.copy(
            id = switchedMessageId,
            text = switchedText,
            versionGroupId = versionGroupId,
            versionIndex = versionIndex,
            versionCount = versionCount,
        )
        return items.toMutableList().apply {
            this[idx] = replacement
        }
    }

    /**
     * Returns the inclusive prefix of [items] up to and including [targetMessageId] for forking.
     * Strips multi-version switcher metadata because forked chats start with a single linear branch.
     */
    fun computeForkPrefix(items: List<TimelineItem>, targetMessageId: String): List<TimelineItem>? {
        val idx = items.indexOfFirst { it.id == targetMessageId }
        if (idx < 0) return null
        return items.subList(0, idx + 1).map { item ->
            if (item is TimelineItem.AssistantMessage && (item.versionGroupId != null || item.versionCount > 1)) {
                item.copy(versionGroupId = null, versionIndex = 1, versionCount = 1)
            } else {
                item
            }
        }
    }

    fun deriveForkTitle(existingTitle: String): String {
        val clean = existingTitle.trim().ifEmpty { "New Chat" }
        return if (clean.endsWith("(Fork)")) clean else "$clean (Fork)"
    }

    /**
     * Appends [messageText] as a timestamped Markdown section to existing `MEMORY.md` content.
     */
    fun formatMemoryAppend(
        existingContent: String,
        messageText: String,
        timestampIso: String,
    ): String {
        val cleanMsg = messageText.trim()
        val base = existingContent.trimEnd()
        val dateTag = timestampIso.take(10).ifBlank { "note" }
        return buildString {
            if (base.isNotEmpty()) {
                append(base)
                append("\n\n")
            }
            append("- [$dateTag] ")
            val lines = cleanMsg.replace("\r\n", "\n").lines()
            if (lines.size <= 1) {
                append(cleanMsg)
            } else {
                appendLine(lines.first())
                lines.drop(1).forEach { line ->
                    appendLine(if (line.isBlank()) "" else "  $line")
                }
            }
            if (!endsWith("\n")) append("\n")
        }
    }

    fun deriveNoteTitle(messageText: String): String {
        val firstLine = messageText
            .replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim().trimStart('#', '-', '*', '>', ' ') }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        return firstLine.take(56).trim().ifEmpty { "Saved Message" }
    }
}
