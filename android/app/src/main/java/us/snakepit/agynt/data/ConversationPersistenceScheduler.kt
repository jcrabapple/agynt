package us.snakepit.agynt.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ui.AgyntMarkdownParser

/**
 * Snapshot of conversation metadata and timeline state queued for persistence.
 */
data class ConversationPersistSnapshot(
    val conversationId: String,
    val mode: String,
    val hostId: String?,
    val workspacePath: String,
    val agentId: String?,
    val state: SessionUiState,
    val fallbackTitle: String = "New Chat",
    val deriveTitleFromFirstUserMessage: Boolean = true,
)

/**
 * Single-writer, per-conversation coalesced persistence scheduler.
 *
 * - Serializes SQLite writes per conversation so stale IO jobs cannot overwrite newer state.
 * - Coalesces rapid `"streaming"` text chunks to flush at most once per [coalesceIntervalMs].
 * - Flushes immediately on status transitions, item count changes, title/sessionId changes,
 *   conversation switches, app backgrounding, and ViewModel shutdown.
 * - Invokes sidebar list and widget refresh callbacks only on structural/metadata transitions
 *   (new conversation, status change, title change, or pin change).
 */
class ConversationPersistenceScheduler(
    private val scope: CoroutineScope,
    private val conversationStore: ConversationStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val coalesceIntervalMs: Long = DEFAULT_COALESCE_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onConversationsListInvalidated: (mode: String) -> Unit = {},
    private val onWidgetsInvalidated: () -> Unit = {},
    private val shutdownScopeFactory: (() -> CoroutineScope)? = null,
    private val shutdownFlushTimeoutMs: Long = DEFAULT_SHUTDOWN_FLUSH_TIMEOUT_MS,
) {
    private class ConversationWriterState {
        var pending: ConversationPersistSnapshot? = null
        var lastScheduledState: SessionUiState? = null
        var lastObservedStatus: String? = null
        var lastObservedItemCount: Int? = null
        var lastObservedTitle: String? = null
        var lastObservedSessionId: String? = null
        var immediateRequested: Boolean = false
        var hasFlushed: Boolean = false
        var lastFlushAtMs: Long = 0L
        var cancelled: Boolean = false
        var workerJob: Job? = null
        var wakeSignal: CompletableDeferred<Unit>? = null
    }

    private val stateLock = Any()
    private val writers = mutableMapOf<String, ConversationWriterState>()
    private val cancelledIds = mutableSetOf<String>()

    @Volatile
    private var lastShutdownJob: Job? = null

    fun schedule(
        snapshot: ConversationPersistSnapshot,
        forceImmediate: Boolean = false,
    ) {
        val st = snapshot.state
        synchronized(stateLock) {
            cancelledIds.remove(snapshot.conversationId)
            val entry = writers.getOrPut(snapshot.conversationId) { ConversationWriterState() }
            if (entry.cancelled) {
                entry.cancelled = false
            }
            if (!forceImmediate && entry.lastScheduledState == st) {
                return
            }

            val isImmediate = forceImmediate ||
                entry.lastObservedStatus == null ||
                entry.lastObservedStatus != st.status ||
                st.status != "streaming" ||
                entry.lastObservedItemCount != st.items.size ||
                entry.lastObservedTitle != st.title ||
                entry.lastObservedSessionId != st.sessionId

            entry.lastScheduledState = st
            entry.lastObservedStatus = st.status
            entry.lastObservedItemCount = st.items.size
            entry.lastObservedTitle = st.title
            entry.lastObservedSessionId = st.sessionId
            entry.pending = snapshot

            if (isImmediate) {
                entry.immediateRequested = true
                entry.wakeSignal?.complete(Unit)
            }

            if (entry.workerJob?.isActive != true) {
                entry.workerJob = scope.launch(ioDispatcher) {
                    runWriterLoop(entry)
                }
            }
        }
    }

    fun flushNow(conversationId: String?) {
        if (conversationId == null) return
        synchronized(stateLock) {
            val entry = writers[conversationId] ?: return
            if (entry.cancelled || entry.pending == null) return
            entry.immediateRequested = true
            entry.wakeSignal?.complete(Unit)
            if (entry.workerJob?.isActive != true) {
                entry.workerJob = scope.launch(ioDispatcher) {
                    runWriterLoop(entry)
                }
            }
        }
    }

    fun flushAllNow() {
        synchronized(stateLock) {
            writers.values.forEach { entry ->
                if (!entry.cancelled && entry.pending != null) {
                    entry.immediateRequested = true
                    entry.wakeSignal?.complete(Unit)
                    if (entry.workerJob?.isActive != true) {
                        entry.workerJob = scope.launch(ioDispatcher) {
                            runWriterLoop(entry)
                        }
                    }
                }
            }
        }
    }

    fun flushAllForShutdown(): Job? {
        val pendingSnapshots = mutableListOf<ConversationPersistSnapshot>()
        synchronized(stateLock) {
            writers.values.forEach { entry ->
                entry.cancelled = true
                entry.pending?.let { pendingSnapshots.add(it) }
                entry.pending = null
                entry.immediateRequested = false
                entry.wakeSignal?.complete(Unit)
            }
        }
        if (pendingSnapshots.isEmpty()) return null
        val customFactory = shutdownScopeFactory
        val job = if (customFactory != null) {
            customFactory().launch(ioDispatcher + NonCancellable) {
                withTimeoutOrNull(shutdownFlushTimeoutMs) {
                    pendingSnapshots.forEach { snapshot ->
                        runCatching { persistSnapshot(snapshot) }
                    }
                }
            }
        } else {
            val boundedScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            boundedScope.launch(NonCancellable) {
                try {
                    withTimeoutOrNull(shutdownFlushTimeoutMs) {
                        pendingSnapshots.forEach { snapshot ->
                            runCatching { persistSnapshot(snapshot) }
                        }
                    }
                } finally {
                    boundedScope.cancel()
                }
            }
        }
        lastShutdownJob = job
        return job
    }

    suspend fun flushAllForShutdownAndJoin(timeoutMs: Long = shutdownFlushTimeoutMs): Boolean {
        val shutdownJob = flushAllForShutdown()
        val inFlightJobs = synchronized(stateLock) {
            writers.values.mapNotNull { it.workerJob }
        }
        val completed = withTimeoutOrNull(timeoutMs) {
            inFlightJobs.forEach { job -> runCatching { job.join() } }
            shutdownJob?.let { runCatching { it.join() } }
            true
        }
        return completed ?: false
    }

    fun cancel(conversationId: String) {
        synchronized(stateLock) {
            cancelledIds.add(conversationId)
            val entry = writers.remove(conversationId) ?: return
            entry.cancelled = true
            entry.pending = null
            entry.immediateRequested = false
            entry.wakeSignal?.complete(Unit)
            entry.workerJob?.cancel()
            entry.workerJob = null
        }
    }

    suspend fun cancelAllAndJoin() {
        val jobs = mutableListOf<Job>()
        synchronized(stateLock) {
            writers.forEach { (id, entry) ->
                cancelledIds.add(id)
                entry.cancelled = true
                entry.pending = null
                entry.immediateRequested = false
                entry.wakeSignal?.complete(Unit)
                entry.workerJob?.let {
                    jobs.add(it)
                    it.cancel()
                }
                entry.workerJob = null
            }
            writers.clear()
        }
        lastShutdownJob?.let { jobs.add(it) }
        jobs.forEach { job -> runCatching { job.join() } }
    }

    private suspend fun runWriterLoop(entry: ConversationWriterState) {
        while (true) {
            var waitMs = 0L
            var wakeSignal: CompletableDeferred<Unit>? = null
            var snapshotToWrite: ConversationPersistSnapshot? = null

            synchronized(stateLock) {
                if (entry.cancelled) {
                    entry.pending = null
                    entry.workerJob = null
                    entry.wakeSignal = null
                    return
                }
                val pending = entry.pending
                if (pending == null) {
                    entry.workerJob = null
                    entry.wakeSignal = null
                    return
                }
                val elapsed = if (entry.hasFlushed) {
                    (clockMs() - entry.lastFlushAtMs).coerceAtLeast(0L)
                } else {
                    coalesceIntervalMs
                }
                val remaining = if (entry.immediateRequested) 0L else (coalesceIntervalMs - elapsed)
                if (remaining > 0L) {
                    val signal = CompletableDeferred<Unit>()
                    entry.wakeSignal = signal
                    waitMs = remaining
                    wakeSignal = signal
                } else {
                    entry.pending = null
                    entry.immediateRequested = false
                    entry.wakeSignal = null
                    snapshotToWrite = pending
                }
            }

            if (snapshotToWrite == null && wakeSignal != null) {
                withTimeoutOrNull(waitMs) {
                    wakeSignal.await()
                }
                continue
            }

            val snapshot = snapshotToWrite ?: continue
            val isCancelled = synchronized(stateLock) {
                entry.cancelled || cancelledIds.contains(snapshot.conversationId)
            }
            if (isCancelled) {
                continue
            }
            withContext(NonCancellable) {
                val stillCancelled = synchronized(stateLock) {
                    entry.cancelled || cancelledIds.contains(snapshot.conversationId)
                }
                if (!stillCancelled) {
                    persistSnapshot(snapshot)
                }
            }
            synchronized(stateLock) {
                entry.hasFlushed = true
                entry.lastFlushAtMs = clockMs()
            }
        }
    }

    private fun persistSnapshot(snapshot: ConversationPersistSnapshot) {
        synchronized(stateLock) {
            if (cancelledIds.contains(snapshot.conversationId)) return
        }
        val existing = conversationStore.getConversation(snapshot.conversationId)
        val now = ConversationStore.nowIso()
        val st = snapshot.state

        val preview = st.items.lastOrNull {
            it is TimelineItem.AssistantMessage || it is TimelineItem.UserMessage
        }?.let {
            when (it) {
                is TimelineItem.AssistantMessage -> it.text
                is TimelineItem.UserMessage -> it.text.ifBlank {
                    it.attachments.firstOrNull()?.let { att -> "Attachment: ${att.displayName}" }.orEmpty()
                }
                else -> ""
            }
        }.orEmpty().let { AgyntMarkdownParser.toPlainPreview(it, 140) }

        val derivedTitle = when {
            st.title.isNotBlank() && st.title != "New Chat" -> st.title
            existing != null && existing.title != "New Chat" -> existing.title
            snapshot.deriveTitleFromFirstUserMessage -> st.items.firstOrNull { it is TimelineItem.UserMessage }
                ?.let { (it as TimelineItem.UserMessage).text.replace('\n', ' ').trim().take(48) }
                ?.ifBlank { snapshot.fallbackTitle }
                ?: snapshot.fallbackTitle
            else -> snapshot.fallbackTitle
        }

        val record = ConversationRecord(
            conversationId = snapshot.conversationId,
            mode = existing?.mode ?: snapshot.mode,
            hostId = existing?.hostId ?: snapshot.hostId,
            projectId = existing?.projectId,
            acpSessionId = st.sessionId ?: existing?.acpSessionId,
            workspacePath = existing?.workspacePath ?: snapshot.workspacePath,
            title = derivedTitle,
            preview = preview.ifBlank { existing?.preview.orEmpty() },
            status = st.status,
            modelId = st.configOptions.firstOrNull { it.id == "model" }?.currentValue ?: existing?.modelId,
            thoughtLevel = st.configOptions.firstOrNull { it.id == "thought_level" }?.currentValue ?: existing?.thoughtLevel,
            agentId = existing?.agentId ?: snapshot.agentId,
            parentConversationId = existing?.parentConversationId,
            isPinned = existing?.isPinned ?: false,
            updatedAt = now,
            createdAt = existing?.createdAt ?: now,
        )

        conversationStore.upsertConversation(record)
        if (st.items.isNotEmpty()) {
            conversationStore.syncMessages(snapshot.conversationId, st.items)
        }

        val structuralChange = existing == null ||
            existing.status != record.status ||
            existing.title != record.title ||
            existing.isPinned != record.isPinned

        if (structuralChange) {
            onConversationsListInvalidated(record.mode)
            onWidgetsInvalidated()
        }
    }

    companion object {
        const val DEFAULT_COALESCE_INTERVAL_MS = 1_000L
        const val DEFAULT_SHUTDOWN_FLUSH_TIMEOUT_MS = 5_000L

        internal fun shouldPersistRemoteInBackground(
            isViewingThis: Boolean,
            state: SessionUiState,
        ): Boolean = !isViewingThis && (state.items.isNotEmpty() || state.sessionId != null)
    }
}
