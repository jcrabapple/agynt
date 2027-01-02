package us.snakepit.agynt.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.RemoteGitCheckpoint
import us.snakepit.agynt.data.ReversibleChangeItem
import us.snakepit.agynt.data.SideEffectActionKind
import us.snakepit.agynt.data.SideEffectReceipt
import us.snakepit.agynt.data.SideEffectStatus
import us.snakepit.agynt.data.WorkspaceCheckpoint
import us.snakepit.agynt.ssh.RemoteGitChangeType
import java.util.Locale

data class RewindPlan(
    val retainedItems: List<TimelineItem>,
    val promptToSend: String,
    val truncatedMessageCount: Int,
    val attachments: List<ComposerAttachment> = emptyList(),
    val archivedAssistantMessage: TimelineItem.AssistantMessage? = null,
    val versionGroupId: String? = null,
    val discardedTurnMessageIds: List<String> = emptyList(),
    val reversibleChanges: List<ReversibleChangeItem> = emptyList(),
    val irreversibleChanges: List<ReversibleChangeItem> = emptyList(),
    val hasNonGitRemoteWorkspace: Boolean = false,
    val isCloudNonReversible: Boolean = false,
) {
    val truncatesLaterTurns: Boolean
        get() = truncatedMessageCount > 0

    val hasReversibleChanges: Boolean
        get() = reversibleChanges.isNotEmpty()

    val hasRemoteGitChanges: Boolean
        get() = reversibleChanges.any { it.remoteCheckpointId != null }

    val requiresConfirmation: Boolean
        get() = truncatesLaterTurns || hasReversibleChanges || isCloudNonReversible || hasNonGitRemoteWorkspace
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
        val discardedTurnIds = items.subList(idx, items.size)
            .filterIsInstance<TimelineItem.UserMessage>()
            .map { it.id }
        val trailingTurns = items.subList(idx + 1, items.size).count {
            it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage
        }
        return RewindPlan(
            retainedItems = retained,
            promptToSend = editedText.trim(),
            truncatedMessageCount = trailingTurns,
            attachments = targetMsg.attachments,
            discardedTurnMessageIds = discardedTurnIds,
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
        val discardedTurnIds = items.subList(userIdx, items.size)
            .filterIsInstance<TimelineItem.UserMessage>()
            .map { it.id }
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
            discardedTurnMessageIds = discardedTurnIds,
        )
    }

    private val ledgerJson = Json { ignoreUnknownKeys = true }

    /**
     * Populates [RewindPlan.reversibleChanges] and [RewindPlan.irreversibleChanges] from
     * ledger receipts and workspace checkpoints belonging to [RewindPlan.discardedTurnMessageIds].
     * Deduplicates `notes_append` receipts against matching pending workspace checkpoints so each
     * file mutation appears once.
     */
    fun populateRewindChanges(
        plan: RewindPlan,
        receipts: List<SideEffectReceipt>,
        checkpoints: List<WorkspaceCheckpoint>,
        remoteGitCheckpoints: List<RemoteGitCheckpoint> = emptyList(),
        conflictedRemotePaths: Set<String> = emptySet(),
        conversationMode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
    ): RewindPlan {
        val isCloudMode = conversationMode == ConversationRecord.MODE_PROJECT_CLOUD
        if (plan.discardedTurnMessageIds.isEmpty()) {
            return plan.copy(isCloudNonReversible = isCloudMode)
        }
        val turnSet = plan.discardedTurnMessageIds.toSet()

        val pendingCheckpoints = checkpoints.filter {
            it.turnMessageId in turnSet && it.status == SideEffectStatus.PENDING
        }
        val checkpointKeySet = pendingCheckpoints.map { it.turnMessageId to it.relativePath }.toSet()

        val reversible = mutableListOf<ReversibleChangeItem>()
        val irreversible = mutableListOf<ReversibleChangeItem>()

        // Remote Git checkpoints from discarded SSH turns
        val matchingRemoteCps = remoteGitCheckpoints.filter { it.turnMessageId in turnSet }
        val hasNonGitRemote = matchingRemoteCps.any { !it.isGitRepo }
        val pendingRemoteCps = matchingRemoteCps
            .filter { it.isGitRepo && it.status == SideEffectStatus.PENDING && it.changedFiles.isNotEmpty() }
            .sortedBy { it.createdAtMs } // oldest first so earliest changeType (e.g. ADDED) wins across turns

        data class MergedRemoteFile(
            val checkpointId: String,
            val hostLabel: String,
            val path: String,
            val changeType: RemoteGitChangeType,
            val createdAtMs: Long,
        )
        val mergedByRepoPath = linkedMapOf<Pair<String, String>, MergedRemoteFile>()
        for (cp in pendingRemoteCps) {
            val repoKey = "${cp.hostId}:${cp.workspacePath}"
            val hostName = cp.hostLabel.ifBlank { "remote" }
            for (entry in cp.changedFiles) {
                val key = repoKey to entry.path
                val existing = mergedByRepoPath[key]
                if (existing == null) {
                    mergedByRepoPath[key] = MergedRemoteFile(
                        checkpointId = cp.checkpointId,
                        hostLabel = hostName,
                        path = entry.path,
                        changeType = entry.changeType,
                        createdAtMs = cp.createdAtMs,
                    )
                } else {
                    // Keep ADDED if the file was created in an earlier discarded turn and edited later
                    val effectiveType = if (existing.changeType == RemoteGitChangeType.ADDED) {
                        RemoteGitChangeType.ADDED
                    } else {
                        entry.changeType
                    }
                    mergedByRepoPath[key] = existing.copy(
                        changeType = effectiveType,
                        createdAtMs = maxOf(existing.createdAtMs, cp.createdAtMs),
                    )
                }
            }
        }
        for (item in mergedByRepoPath.values) {
            val isConflict = item.path in conflictedRemotePaths
            val category = if (isConflict) {
                "Conflict detected"
            } else {
                "Remote Git · ${item.hostLabel}"
            }
            val action = when {
                isConflict -> "Skip"
                item.changeType == RemoteGitChangeType.ADDED -> "Delete new"
                else -> "Restore"
            }
            reversible.add(
                ReversibleChangeItem(
                    id = "${item.checkpointId}:${item.path}",
                    categoryLabel = category,
                    title = item.path,
                    actionLabel = action,
                    isMonospaceTitle = true,
                    createdAtMs = item.createdAtMs,
                    reversible = true,
                    remoteCheckpointId = item.checkpointId,
                    isConflict = isConflict,
                ),
            )
        }

        for (cp in pendingCheckpoints) {
            reversible.add(
                ReversibleChangeItem(
                    id = cp.checkpointId,
                    categoryLabel = "Workspace file",
                    title = cp.relativePath,
                    actionLabel = if (cp.existedBefore) "Restore prior version" else "Delete created file",
                    isMonospaceTitle = true,
                    createdAtMs = cp.createdAtMs,
                    reversible = true,
                    checkpointId = cp.checkpointId,
                ),
            )
        }

        for (receipt in receipts) {
            if (receipt.turnMessageId !in turnSet) continue
            if (!receipt.reversible || receipt.status == SideEffectStatus.IRREVERSIBLE) {
                irreversible.add(
                    ReversibleChangeItem(
                        id = receipt.receiptId,
                        categoryLabel = "Device action",
                        title = receipt.title,
                        actionLabel = "Cannot be undone",
                        isMonospaceTitle = false,
                        createdAtMs = receipt.createdAtMs,
                        reversible = false,
                        receiptId = receipt.receiptId,
                    ),
                )
                continue
            }
            if (receipt.status != SideEffectStatus.PENDING) continue
            if (receipt.actionKind == SideEffectActionKind.NOTES_APPEND) {
                val relPath = runCatching {
                    ledgerJson.parseToJsonElement(receipt.inversePayloadJson)
                        .jsonObject["relativePath"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                if (relPath != null && (receipt.turnMessageId to relPath) in checkpointKeySet) {
                    continue
                }
            }
            val (category, isMono) = when (receipt.actionKind) {
                SideEffectActionKind.CALENDAR_CREATE_EVENT -> "Calendar event" to false
                SideEffectActionKind.REMINDER_CREATE -> "Reminder" to false
                SideEffectActionKind.CLIPBOARD_WRITE -> "Clipboard" to false
                SideEffectActionKind.NOTES_APPEND -> "Workspace file" to true
                else -> "Action" to false
            }
            reversible.add(
                ReversibleChangeItem(
                    id = receipt.receiptId,
                    categoryLabel = category,
                    title = receipt.title,
                    actionLabel = receipt.summary.ifBlank { "Undo" },
                    isMonospaceTitle = isMono,
                    createdAtMs = receipt.createdAtMs,
                    reversible = true,
                    receiptId = receipt.receiptId,
                ),
            )
        }

        reversible.sortWith(compareBy<ReversibleChangeItem> { it.isConflict }.thenByDescending { it.createdAtMs })
        irreversible.sortByDescending { it.createdAtMs }
        return plan.copy(
            reversibleChanges = reversible,
            irreversibleChanges = irreversible,
            hasNonGitRemoteWorkspace = hasNonGitRemote,
            isCloudNonReversible = isCloudMode,
        )
    }

    /**
     * Matches a completed [TimelineItem.ToolCallBlock] to its [SideEffectReceipt], first by
     * exact [TimelineItem.ToolCallBlock.toolCallId], then by turn message ID + normalized tool name
     * and occurrence order within that turn.
     */
    fun matchReceiptForToolBlock(
        items: List<TimelineItem>,
        toolBlock: TimelineItem.ToolCallBlock,
        receipts: List<SideEffectReceipt>,
    ): SideEffectReceipt? {
        if (receipts.isEmpty()) return null
        receipts.firstOrNull { !it.toolCallId.isNullOrBlank() && it.toolCallId == toolBlock.toolCallId }
            ?.let { return it }

        val blockIndex = items.indexOfFirst { it.id == toolBlock.id }
        if (blockIndex < 0) return null
        val turnUserId = (blockIndex - 1 downTo 0)
            .firstOrNull { items[it] is TimelineItem.UserMessage }
            ?.let { items[it].id }
            ?: return null

        val matchedToolName = inferKnownToolName(toolBlock) ?: return null
        val turnReceipts = receipts
            .filter { it.turnMessageId == turnUserId && it.toolName == matchedToolName }
            .sortedBy { it.createdAtMs }
        if (turnReceipts.isEmpty()) return null

        val turnStartIdx = items.indexOfFirst { it.id == turnUserId }
        val sameToolBlocksBefore = items.subList(turnStartIdx + 1, blockIndex + 1)
            .filterIsInstance<TimelineItem.ToolCallBlock>()
            .filter { inferKnownToolName(it) == matchedToolName }
        val occurrenceIdx = sameToolBlocksBefore.indexOfFirst { it.id == toolBlock.id }
        return turnReceipts.getOrNull(occurrenceIdx) ?: turnReceipts.lastOrNull()
    }

    internal fun inferKnownToolName(toolBlock: TimelineItem.ToolCallBlock): String? {
        val hay = "${toolBlock.title} ${toolBlock.kind} ${toolBlock.detail}".lowercase(Locale.US)
        return KNOWN_LEDGER_TOOLS.firstOrNull { toolName -> hay.contains(toolName) }
            ?: when {
                hay.contains("calendar") && (hay.contains("create") || hay.contains("event")) -> "calendar_create_event"
                hay.contains("reminder") && hay.contains("create") -> "reminders_create"
                hay.contains("clipboard") && hay.contains("write") -> "clipboard_write"
                hay.contains("notes") && hay.contains("append") -> "notes_append"
                else -> null
            }
    }

    private val KNOWN_LEDGER_TOOLS = listOf(
        "reminders_create",
        "calendar_create_event",
        "clipboard_write",
        "notes_append",
        "intent_open_url",
        "intent_compose_email",
        "intent_compose_sms",
        "notification_post",
        "screen_tap",
        "screen_type",
        "screen_scroll",
        "app_launch",
    )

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
