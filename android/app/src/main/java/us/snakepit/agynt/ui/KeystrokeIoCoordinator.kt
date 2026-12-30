package us.snakepit.agynt.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.memory.MemorySearchHit

data class RemoteFileQuery(
    val hostId: String,
    val workspace: String,
    val query: String,
)

sealed interface RemoteFilesFetchOutcome {
    data class Success(val files: List<String>) : RemoteFilesFetchOutcome
    data class Error(val message: String?) : RemoteFilesFetchOutcome
}

/**
 * Pure-Kotlin coordinator for keystroke-driven I/O across memory search,
 * remote `@file` SSH lookups, and chat composer draft persistence.
 *
 * - Memory search: debounced (200 ms; 0 ms for blank queries) single-flight
 *   [collectLatest] pipeline backed by [MutableSharedFlow] with
 *   [BufferOverflow.DROP_OLDEST] and [distinctUntilChanged].
 * - Remote `@file` lookups: debounced (250 ms; 0 ms for empty initial sheet-open
 *   queries) single-flight [collectLatest] pipeline that prevents cancelled
 *   requests from overwriting results or clearing loading state.
 * - Draft persistence: debounced (300 ms) writes serialized behind a single
 *   [Mutex] with per-conversation generation tracking, immediate [NonCancellable]
 *   flushing on navigation/shutdown, and cancellation before clear/delete.
 */
@OptIn(FlowPreview::class)
class KeystrokeIoCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val memorySearchDebounceMs: Long = DEFAULT_MEMORY_SEARCH_DEBOUNCE_MS,
    private val remoteFilesDebounceMs: Long = DEFAULT_REMOTE_FILES_DEBOUNCE_MS,
    private val draftSaveDebounceMs: Long = DEFAULT_DRAFT_SAVE_DEBOUNCE_MS,
    private val searchMemory: suspend (query: String) -> List<MemorySearchHit>,
    private val onMemorySearchResults: (List<MemorySearchHit>) -> Unit,
    private val fetchRemoteFiles: suspend (RemoteFileQuery) -> RemoteFilesFetchOutcome,
    private val onRemoteFilesLoading: (Boolean) -> Unit,
    private val onRemoteFilesResult: (List<String>) -> Unit,
    private val onRemoteFilesError: (String?) -> Unit,
    private val persistDraft: suspend (conversationId: String, text: String, attachments: List<ComposerAttachment>) -> Unit,
    private val deleteDraft: suspend (conversationId: String) -> Unit,
    private val shutdownScopeFactory: () -> CoroutineScope = { CoroutineScope(SupervisorJob() + ioDispatcher) },
) {
    private data class PendingDraft(
        val conversationId: String,
        val text: String,
        val attachments: List<ComposerAttachment>,
        val generation: Long,
    )

    private val memorySearchQueries = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val remoteFileQueries = MutableSharedFlow<RemoteFileQuery>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val draftMutex = Mutex()
    private val draftLock = Any()
    private val pendingDrafts = mutableMapOf<String, PendingDraft>()
    private val draftDebounceJobs = mutableMapOf<String, Job>()
    private val draftGenerations = mutableMapOf<String, Long>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            memorySearchQueries
                .distinctUntilChanged()
                .debounce { query -> if (query.isBlank()) 0L else memorySearchDebounceMs }
                .collectLatest { query ->
                    if (query.isBlank()) {
                        onMemorySearchResults(emptyList())
                        return@collectLatest
                    }
                    val hits = try {
                        withContext(ioDispatcher) { searchMemory(query) }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        emptyList()
                    }
                    ensureActive()
                    onMemorySearchResults(hits)
                }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            remoteFileQueries
                .debounce { req -> if (req.query.isEmpty()) 0L else remoteFilesDebounceMs }
                .collectLatest { req ->
                    onRemoteFilesLoading(true)
                    onRemoteFilesError(null)
                    val outcome = try {
                        withContext(ioDispatcher) { fetchRemoteFiles(req) }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        RemoteFilesFetchOutcome.Error(t.message)
                    }
                    ensureActive()
                    when (outcome) {
                        is RemoteFilesFetchOutcome.Success -> {
                            onRemoteFilesResult(outcome.files)
                            onRemoteFilesError(null)
                        }
                        is RemoteFilesFetchOutcome.Error -> {
                            onRemoteFilesResult(emptyList())
                            onRemoteFilesError(outcome.message)
                        }
                    }
                    onRemoteFilesLoading(false)
                }
        }
    }

    fun submitMemorySearch(query: String) {
        memorySearchQueries.tryEmit(query)
    }

    fun submitRemoteFileSearch(hostId: String, workspace: String, query: String) {
        onRemoteFilesLoading(true)
        onRemoteFilesError(null)
        remoteFileQueries.tryEmit(RemoteFileQuery(hostId = hostId, workspace = workspace, query = query))
    }

    fun scheduleDraftSave(
        conversationId: String,
        text: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ) {
        val pending: PendingDraft
        synchronized(draftLock) {
            val gen = nextGenerationLocked(conversationId)
            draftDebounceJobs.remove(conversationId)?.cancel()
            pending = PendingDraft(
                conversationId = conversationId,
                text = text,
                attachments = attachments,
                generation = gen,
            )
            pendingDrafts[conversationId] = pending
            draftDebounceJobs[conversationId] = scope.launch {
                delay(draftSaveDebounceMs)
                val toWrite = synchronized(draftLock) {
                    val current = pendingDrafts[conversationId]
                    if (current != null && current.generation == gen) {
                        pendingDrafts.remove(conversationId)
                        draftDebounceJobs.remove(conversationId)
                        current
                    } else {
                        null
                    }
                } ?: return@launch
                withContext(ioDispatcher + NonCancellable) {
                    draftMutex.withLock {
                        if (isCurrentGeneration(conversationId, toWrite.generation)) {
                            persistDraft(toWrite.conversationId, toWrite.text, toWrite.attachments)
                        }
                    }
                }
            }
        }
    }

    fun saveDraftNow(
        conversationId: String,
        text: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ): Job {
        val gen = synchronized(draftLock) {
            val next = nextGenerationLocked(conversationId)
            draftDebounceJobs.remove(conversationId)?.cancel()
            pendingDrafts.remove(conversationId)
            next
        }
        val targetScope = if (scope.isActive) scope else shutdownScopeFactory()
        return targetScope.launch(ioDispatcher + NonCancellable) {
            draftMutex.withLock {
                if (isCurrentGeneration(conversationId, gen)) {
                    persistDraft(conversationId, text, attachments)
                }
            }
        }
    }

    fun clearDraft(conversationId: String): Job {
        val gen = synchronized(draftLock) {
            val next = nextGenerationLocked(conversationId)
            draftDebounceJobs.remove(conversationId)?.cancel()
            pendingDrafts.remove(conversationId)
            next
        }
        val targetScope = if (scope.isActive) scope else shutdownScopeFactory()
        return targetScope.launch(ioDispatcher + NonCancellable) {
            draftMutex.withLock {
                if (isCurrentGeneration(conversationId, gen)) {
                    deleteDraft(conversationId)
                }
            }
        }
    }

    fun cancelDraft(conversationId: String) {
        synchronized(draftLock) {
            nextGenerationLocked(conversationId)
            draftDebounceJobs.remove(conversationId)?.cancel()
            pendingDrafts.remove(conversationId)
        }
    }

    fun flushDraft(conversationId: String?): Job? {
        if (conversationId == null) return null
        val pending = synchronized(draftLock) {
            draftDebounceJobs.remove(conversationId)?.cancel()
            pendingDrafts.remove(conversationId)
        } ?: return null
        val targetScope = if (scope.isActive) scope else shutdownScopeFactory()
        return targetScope.launch(ioDispatcher + NonCancellable) {
            draftMutex.withLock {
                if (isCurrentGeneration(pending.conversationId, pending.generation)) {
                    persistDraft(pending.conversationId, pending.text, pending.attachments)
                }
            }
        }
    }

    fun flushAllDraftsForShutdown(): Job? {
        val drained = synchronized(draftLock) {
            draftDebounceJobs.values.forEach { it.cancel() }
            draftDebounceJobs.clear()
            val items = pendingDrafts.values.toList()
            pendingDrafts.clear()
            items
        }
        if (drained.isEmpty()) return null
        return shutdownScopeFactory().launch(ioDispatcher + NonCancellable) {
            draftMutex.withLock {
                drained.forEach { pending ->
                    if (isCurrentGeneration(pending.conversationId, pending.generation)) {
                        runCatching {
                            persistDraft(pending.conversationId, pending.text, pending.attachments)
                        }
                    }
                }
            }
        }
    }

    private fun nextGenerationLocked(conversationId: String): Long {
        val next = (draftGenerations[conversationId] ?: 0L) + 1L
        draftGenerations[conversationId] = next
        return next
    }

    private fun isCurrentGeneration(conversationId: String, generation: Long): Boolean =
        synchronized(draftLock) { draftGenerations[conversationId] == generation }

    companion object {
        const val DEFAULT_MEMORY_SEARCH_DEBOUNCE_MS = 200L
        const val DEFAULT_REMOTE_FILES_DEBOUNCE_MS = 250L
        const val DEFAULT_DRAFT_SAVE_DEBOUNCE_MS = 300L
    }
}
