package us.snakepit.agynt.ui

import kotlinx.coroutines.Job
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem

internal data class RemoteSessionHandle(
    val conversationId: String,
    val mode: String,
    val hostId: String? = null,
    val projectId: String? = null,
    val targetLabel: String,
    var workspacePath: String,
    val controller: AcpSessionController? = null,
    val transport: AcpTransport? = null,
    var observerJob: Job? = null,
    var executionJob: Job? = null,
    var reconnectJob: Job? = null,
    var isDetached: Boolean = false,
    var lastActivityMs: Long = System.currentTimeMillis(),
    var lastTerminalNotificationKey: String? = null,
    var lastApprovalNotificationId: String? = null,
) {
    val isAwaitingApproval: Boolean
        get() {
            val st = controller?.state?.value
            return st?.status == "awaiting_approval" || st?.pendingPermission != null
        }

    val isBusy: Boolean
        get() {
            val st = controller?.state?.value?.status
            return st == "connecting" ||
                st == "streaming" ||
                st == "awaiting_approval" ||
                executionJob?.isActive == true
        }
}

/**
 * Bounded per-conversation pool of active remote SSH and Cloud Agent session handles.
 * Evicts idle completed handles first to protect mobile battery and memory while
 * allowing multiple delegated tasks to run concurrently without cancelling each other.
 */
internal class RemoteSessionPool(
    val maxHandles: Int = DEFAULT_MAX_HANDLES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val handles = LinkedHashMap<String, RemoteSessionHandle>()

    fun get(conversationId: String): RemoteSessionHandle? = synchronized(lock) {
        handles[conversationId]
    }

    fun touch(conversationId: String) = synchronized(lock) {
        handles[conversationId]?.lastActivityMs = clockMs()
    }

    fun snapshot(): List<RemoteSessionHandle> = synchronized(lock) {
        handles.values.toList()
    }

    fun size(): Int = synchronized(lock) { handles.size }

    fun hasAnyBusy(): Boolean = synchronized(lock) {
        handles.values.any { it.isBusy }
    }

    /**
     * Inserts or replaces [handle] in the pool, returning any replaced or evicted handles
     * that the caller should cancel and disconnect outside the pool lock.
     */
    fun put(
        handle: RemoteSessionHandle,
        protectedConversationId: String? = null,
    ): List<RemoteSessionHandle> = synchronized(lock) {
        handle.lastActivityMs = clockMs()
        val evicted = mutableListOf<RemoteSessionHandle>()
        val previous = handles.put(handle.conversationId, handle)
        if (previous != null && previous !== handle) {
            evicted.add(previous)
        }
        while (handles.size > maxHandles) {
            val candidate = selectEvictionCandidateLocked(
                excludeIds = setOfNotNull(handle.conversationId, protectedConversationId),
            ) ?: selectEvictionCandidateLocked(
                excludeIds = setOf(handle.conversationId),
            ) ?: break
            handles.remove(candidate.conversationId)?.let { evicted.add(it) }
        }
        evicted
    }

    fun remove(conversationId: String): RemoteSessionHandle? = synchronized(lock) {
        handles.remove(conversationId)
    }

    fun removeAll(): List<RemoteSessionHandle> = synchronized(lock) {
        val all = handles.values.toList()
        handles.clear()
        all
    }

    private fun selectEvictionCandidateLocked(excludeIds: Set<String>): RemoteSessionHandle? {
        val eligible = handles.values.filter { it.conversationId !in excludeIds }
        if (eligible.isEmpty()) return null
        val idleCompleted = eligible.filter { !it.isBusy }
        if (idleCompleted.isNotEmpty()) {
            return idleCompleted.minByOrNull { it.lastActivityMs }
        }
        val nonApprovalBusy = eligible.filter { !it.isAwaitingApproval }
        if (nonApprovalBusy.isNotEmpty()) {
            return nonApprovalBusy.minByOrNull { it.lastActivityMs }
        }
        return eligible.minByOrNull { it.lastActivityMs }
    }

    companion object {
        const val DEFAULT_MAX_HANDLES = 4
    }
}

internal object RemoteOutcomeExtractor {
    private val FILE_EDIT_KEYWORDS = listOf(
        "edit",
        "write",
        "create",
        "delete",
        "remove",
        "patch",
        "replace",
        "modify",
        "save",
        "update_file",
        "apply_patch",
    )

    private val PATH_TOKEN_REGEX = Regex(
        """(?:^|[\s`'":(\[])((?:~|\.\.?|/)?[A-Za-z0-9_.\-/]+\.[A-Za-z0-9_]{1,12})(?:$|[\s`'":),\]])""",
    )

    fun extractChangedFiles(items: List<TimelineItem>): List<String> {
        val files = LinkedHashSet<String>()
        items.filterIsInstance<TimelineItem.ToolCallBlock>().forEach { tc ->
            val kindLower = tc.kind.lowercase()
            val titleLower = tc.title.lowercase()
            val isFileChange = FILE_EDIT_KEYWORDS.any { kw -> kw in kindLower || kw in titleLower }
            if (!isFileChange) return@forEach
            val combined = "${tc.title}\n${tc.detail}"
            var matchedAny = false
            PATH_TOKEN_REGEX.findAll(combined).forEach { match ->
                val path = match.groupValues[1].trim()
                if (path.isNotBlank() && !path.startsWith("http://") && !path.startsWith("https://")) {
                    files.add(path)
                    matchedAny = true
                }
            }
            if (!matchedAny && tc.title.isNotBlank()) {
                files.add(tc.title.trim())
            }
        }
        return files.toList()
    }

    fun extractLatestReply(items: List<TimelineItem>, maxChars: Int = 2000): String? {
        val lastAssistant = items.lastOrNull { it is TimelineItem.AssistantMessage } as? TimelineItem.AssistantMessage
        val text = lastAssistant?.text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (text.length <= maxChars) text else text.take(maxChars - 1).trimEnd() + "…"
    }

    fun extractConciseOutcome(items: List<TimelineItem>, maxChars: Int = 180): String? {
        val raw = extractLatestReply(items, maxChars = maxChars * 2) ?: return null
        val singleLine = raw
            .replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim().removePrefix("- ").removePrefix("* ").trimStart('#').trim() }
            .filter { it.isNotBlank() && !it.startsWith("```") }
            .joinToString(" ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (singleLine.isEmpty()) return null
        return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars - 1).trimEnd() + "…"
    }

    fun extractLatestError(state: SessionUiState): String? {
        val errNotice = state.items.lastOrNull { it is TimelineItem.SystemNotice && it.isError } as? TimelineItem.SystemNotice
        return (state.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
            ?: errNotice?.message?.trim()?.takeIf { it.isNotEmpty() })
            ?.take(220)
    }
}
