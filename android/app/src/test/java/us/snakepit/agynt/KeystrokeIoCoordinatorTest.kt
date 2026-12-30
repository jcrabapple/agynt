package us.snakepit.agynt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.ui.KeystrokeIoCoordinator
import us.snakepit.agynt.ui.RemoteFileQuery
import us.snakepit.agynt.ui.RemoteFilesFetchOutcome
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
class KeystrokeIoCoordinatorTest {

    @Test
    fun memorySearchCollapsesRapidBurstAndPreventsStaleOverwrite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val invokedQueries = mutableListOf<String>()
        var latestResults: List<MemorySearchHit> = emptyList()
        val slowGate = CompletableDeferred<Unit>()
        var failNext = false

        val coordinator = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = dispatcher,
            searchMemory = { query ->
                invokedQueries.add(query)
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("disk read error")
                }
                if (query == "slow") {
                    slowGate.await()
                }
                listOf(MemorySearchHit("notes/$query.md", "$query.md", 1, "hit:$query"))
            },
            onMemorySearchResults = { latestResults = it },
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { _, _, _ -> },
            deleteDraft = {},
        )

        // 10 rapid keystrokes spaced 20 ms apart (< 200 ms debounce window)
        val burst = "keystrokes"
        for (i in 1..burst.length) {
            coordinator.submitMemorySearch(burst.substring(0, i))
            advanceTimeBy(20L)
            runCurrent()
        }
        assertEquals("No scan should execute during rapid typing burst", emptyList<String>(), invokedQueries)

        // Finish remaining debounce window (180 ms left after last 20 ms step)
        advanceTimeBy(180L)
        runCurrent()
        assertEquals(listOf("keystrokes"), invokedQueries)
        assertEquals(listOf("hit:keystrokes"), latestResults.map { it.snippet })

        // Start a slow scan, then supersede it with a newer query before it finishes
        coordinator.submitMemorySearch("slow")
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(listOf("keystrokes", "slow"), invokedQueries)

        coordinator.submitMemorySearch("fast")
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(listOf("keystrokes", "slow", "fast"), invokedQueries)
        assertEquals(listOf("hit:fast"), latestResults.map { it.snippet })

        // Unblock the superseded slow scan; it must never overwrite "fast"
        slowGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("hit:fast"), latestResults.map { it.snippet })

        // Non-cancellation error returns emptyList() and keeps pipeline alive
        failNext = true
        coordinator.submitMemorySearch("broken")
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(emptyList<MemorySearchHit>(), latestResults)

        coordinator.submitMemorySearch("recovered")
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(listOf("hit:recovered"), latestResults.map { it.snippet })

        scope.cancel()
    }

    @Test
    fun memorySearchBlankClearsImmediatelyWithoutWaitingForDebounce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val invokedQueries = mutableListOf<String>()
        var latestResults: List<MemorySearchHit> = emptyList()

        val coordinator = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = dispatcher,
            searchMemory = { query ->
                invokedQueries.add(query)
                listOf(MemorySearchHit("notes/a.md", "a.md", 1, "hit:$query"))
            },
            onMemorySearchResults = { latestResults = it },
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { _, _, _ -> },
            deleteDraft = {},
        )

        // Populate initial results
        coordinator.submitMemorySearch("notes")
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(1, latestResults.size)
        assertEquals(listOf("notes"), invokedQueries)

        // Clearing to blank must clear immediately at 0 ms without waiting 200 ms
        coordinator.submitMemorySearch("")
        runCurrent()
        assertEquals(emptyList<MemorySearchHit>(), latestResults)
        assertEquals(listOf("notes"), invokedQueries)

        // Typing then clearing before debounce elapses cancels pending scan
        coordinator.submitMemorySearch("pending")
        advanceTimeBy(100L)
        runCurrent()
        coordinator.submitMemorySearch("   ")
        runCurrent()
        assertEquals(emptyList<MemorySearchHit>(), latestResults)

        advanceTimeBy(500L)
        runCurrent()
        assertEquals(listOf("notes"), invokedQueries)

        scope.cancel()
    }

    @Test
    fun remoteFilePickerFetchesEmptyImmediatelyDebouncesFilterAndGuardsCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fetchedQueries = mutableListOf<RemoteFileQuery>()
        val loadingHistory = mutableListOf<Boolean>()
        var currentFiles: List<String> = emptyList()
        var currentLoading = false
        var currentError: String? = null
        val slowFetchGate = CompletableDeferred<Unit>()
        val fastFetchGate = CompletableDeferred<Unit>()

        val coordinator = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = dispatcher,
            searchMemory = { emptyList() },
            onMemorySearchResults = {},
            fetchRemoteFiles = { req ->
                fetchedQueries.add(req)
                when (req.query) {
                    "old" -> {
                        slowFetchGate.await()
                        RemoteFilesFetchOutcome.Success(listOf("stale/old.kt"))
                    }
                    "new" -> {
                        fastFetchGate.await()
                        RemoteFilesFetchOutcome.Success(listOf("src/new.kt"))
                    }
                    "fail" -> RemoteFilesFetchOutcome.Error("SSH unreachable")
                    else -> RemoteFilesFetchOutcome.Success(listOf("file_${req.query}.kt"))
                }
            },
            onRemoteFilesLoading = {
                currentLoading = it
                loadingHistory.add(it)
            },
            onRemoteFilesResult = { currentFiles = it },
            onRemoteFilesError = { currentError = it },
            persistDraft = { _, _, _ -> },
            deleteDraft = {},
        )

        // Opening the @file sheet with empty query fetches immediately (0 ms delay)
        coordinator.submitRemoteFileSearch("host-1", "/repo", "")
        runCurrent()
        assertEquals(1, fetchedQueries.size)
        assertEquals("", fetchedQueries.last().query)
        assertEquals(listOf("file_.kt"), currentFiles)
        assertFalse(currentLoading)
        assertNull(currentError)

        // Typing 10 filter characters rapidly collapses into 1 SSH call after 250 ms
        val filter = "abcdefghij"
        for (i in 1..filter.length) {
            coordinator.submitRemoteFileSearch("host-1", "/repo", filter.substring(0, i))
            advanceTimeBy(20L)
            runCurrent()
        }
        assertEquals("No SSH call should fire during rapid typing", 1, fetchedQueries.size)
        assertTrue("Loading indicator should remain true while debouncing", currentLoading)

        advanceTimeBy(230L)
        runCurrent()
        assertEquals(2, fetchedQueries.size)
        assertEquals("abcdefghij", fetchedQueries.last().query)
        assertEquals(listOf("file_abcdefghij.kt"), currentFiles)
        assertFalse(currentLoading)

        // Slow earlier SSH call cancelled by newer query must NOT clobber _remoteFiles or clear _remoteFilesLoading
        coordinator.submitRemoteFileSearch("host-1", "/repo", "old")
        advanceTimeBy(250L)
        runCurrent()
        assertTrue(currentLoading)
        assertEquals("old", fetchedQueries.last().query)

        coordinator.submitRemoteFileSearch("host-1", "/repo", "new")
        advanceTimeBy(250L)
        runCurrent()
        assertEquals("new", fetchedQueries.last().query)
        assertTrue("Cancelled 'old' fetch must not clear _remoteFilesLoading", currentLoading)

        // Completing slowFetchGate after cancellation must have zero effect
        slowFetchGate.complete(Unit)
        runCurrent()
        assertTrue(currentLoading)
        assertEquals(listOf("file_abcdefghij.kt"), currentFiles)

        // Completing the active "new" fetch updates results and clears loading
        fastFetchGate.complete(Unit)
        runCurrent()
        assertFalse(currentLoading)
        assertEquals(listOf("src/new.kt"), currentFiles)
        assertNull(currentError)

        // Non-cancellation error clears results, sets error, and clears loading
        coordinator.submitRemoteFileSearch("host-1", "/repo", "fail")
        advanceTimeBy(250L)
        runCurrent()
        assertFalse(currentLoading)
        assertEquals(emptyList<String>(), currentFiles)
        assertEquals("SSH unreachable", currentError)

        scope.cancel()
    }

    @Test
    fun draftPersistenceCollapsesBurstAndSerializesClearBeforePendingSave() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val events = mutableListOf<String>()
        val persistedState = mutableMapOf<String, String>()
        var inFlightCount = 0
        var maxConcurrent = 0
        val inFlightSaveGate = CompletableDeferred<Unit>()
        var holdNextSave = false

        val coordinator = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = dispatcher,
            searchMemory = { emptyList() },
            onMemorySearchResults = {},
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { convId, text, _ ->
                inFlightCount++
                if (inFlightCount > maxConcurrent) maxConcurrent = inFlightCount
                try {
                    events.add("save:$convId:$text")
                    if (holdNextSave) {
                        holdNextSave = false
                        inFlightSaveGate.await()
                    }
                    persistedState[convId] = text
                } finally {
                    inFlightCount--
                }
            },
            deleteDraft = { convId ->
                inFlightCount++
                if (inFlightCount > maxConcurrent) maxConcurrent = inFlightCount
                try {
                    events.add("clear:$convId")
                    persistedState.remove(convId)
                } finally {
                    inFlightCount--
                }
            },
        )

        // 20 rapid keystrokes spaced 15 ms apart (< 300 ms debounce)
        val message = "0123456789abcdefghij"
        for (i in 1..message.length) {
            coordinator.scheduleDraftSave("conv-1", message.substring(0, i))
            advanceTimeBy(15L)
            runCurrent()
        }
        assertEquals("No SQLite write should occur during rapid typing", emptyList<String>(), events)

        advanceTimeBy(285L)
        runCurrent()
        assertEquals(listOf("save:conv-1:$message"), events)
        assertEquals(message, persistedState["conv-1"])

        // Typing a new draft then calling clearDraft (sendPrompt) cancels pending save so it never reappears
        events.clear()
        coordinator.scheduleDraftSave("conv-1", "about to send")
        advanceTimeBy(120L)
        runCurrent()
        coordinator.clearDraft("conv-1")
        runCurrent()
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(listOf("clear:conv-1"), events)
        assertNull(persistedState["conv-1"])

        // In-flight save racing with clearDraft is strictly serialized behind Mutex
        events.clear()
        holdNextSave = true
        coordinator.scheduleDraftSave("conv-1", "in-flight draft")
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(listOf("save:conv-1:in-flight draft"), events)

        coordinator.clearDraft("conv-1")
        runCurrent()
        // clearDraft must wait for in-flight save to release Mutex
        assertEquals(listOf("save:conv-1:in-flight draft"), events)

        inFlightSaveGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("save:conv-1:in-flight draft", "clear:conv-1"), events)
        assertNull("Sent draft must never reappear after clearDraft", persistedState["conv-1"])
        assertEquals("Draft operations must never execute concurrently", 1, maxConcurrent)

        // cancelDraft (deleteConversation) prevents pending save from ever executing
        events.clear()
        coordinator.scheduleDraftSave("conv-deleted", "do not resurrect")
        advanceTimeBy(100L)
        coordinator.cancelDraft("conv-deleted")
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(emptyList<String>(), events)
        assertNull(persistedState["conv-deleted"])

        scope.cancel()
    }

    @Test
    fun draftFlushPersistsImmediatelyOnNavigationAndOnClearedShutdown() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val persisted = mutableMapOf<String, Pair<String, List<ComposerAttachment>>>()
        val saveCalls = AtomicInteger(0)

        val coordinator = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = dispatcher,
            searchMemory = { emptyList() },
            onMemorySearchResults = {},
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { convId, text, atts ->
                saveCalls.incrementAndGet()
                persisted[convId] = text to atts
            },
            deleteDraft = { convId -> persisted.remove(convId) },
            shutdownScopeFactory = { CoroutineScope(SupervisorJob() + dispatcher) },
        )

        // Flush on backToHub / openConversation before 300 ms elapses
        coordinator.scheduleDraftSave("conv-nav", "unsaved navigation draft")
        advanceTimeBy(50L)
        runCurrent()
        assertEquals(0, saveCalls.get())

        coordinator.flushDraft("conv-nav")
        runCurrent()
        assertEquals(1, saveCalls.get())
        assertEquals("unsaved navigation draft", persisted["conv-nav"]?.first)

        // Advancing past original 300 ms window must not trigger a duplicate write
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(1, saveCalls.get())

        // Flush on onCleared() after viewModelScope is cancelled
        coordinator.scheduleDraftSave("conv-shutdown", "last 50ms of typing")
        advanceTimeBy(50L)
        runCurrent()
        assertEquals(1, saveCalls.get())

        scope.cancel()
        coordinator.flushAllDraftsForShutdown()
        runCurrent()
        assertEquals(2, saveCalls.get())
        assertEquals("last 50ms of typing", persisted["conv-shutdown"]?.first)
    }

    @Test
    fun memorySearchBurstBenchmarkOver100NotesFiles() = runBlocking {
        val tempRoot = Files.createTempDirectory("agynt_keystroke_bench_").toFile()
        try {
            val workspaceDir = File(tempRoot, "workspace")
            val agentFile = File(tempRoot, "agents/agynt.md")
            val manager = AssistantWorkspaceManager(workspaceDir, agentFile)
            manager.seedIfMissing()

            // Create 100 markdown notes totaling ~5,010 KiB (~51.3 KB per file)
            val fillerLine = "Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt.\n"
            val targetBytesPerFile = 51_300
            val repeats = targetBytesPerFile / fillerLine.length
            val bodyBuilder = StringBuilder(targetBytesPerFile + 128)
            repeat(repeats) { bodyBuilder.append(fillerLine) }
            val commonBody = bodyBuilder.toString()

            var totalBytes = 0L
            for (i in 1..100) {
                val noteContent = if (i % 20 == 0) {
                    "# Note $i\n$commonBody\nMatching sentinel: keystrokes benchmark hit #$i\n"
                } else {
                    "# Note $i\n$commonBody"
                }
                val file = File(workspaceDir, "notes/note_${i.toString().padStart(3, '0')}.md")
                file.parentFile?.mkdirs()
                file.writeText(noteContent, Charsets.UTF_8)
                totalBytes += file.length()
            }

            val query = "keystrokes"
            val prefixes = (1..query.length).map { query.substring(0, it) }

            // Warmup JIT
            manager.search(query)

            // 1. Baseline: 10 uncoordinated scans (1 per keystroke)
            val baselineTimesMs = mutableListOf<Double>()
            var baselineScanCount = 0
            var baselineFinalHits: List<MemorySearchHit> = emptyList()
            repeat(5) {
                baselineScanCount = 0
                val elapsedNs = measureNanoTime {
                    for (prefix in prefixes) {
                        baselineScanCount++
                        baselineFinalHits = manager.search(prefix)
                    }
                }
                baselineTimesMs.add(elapsedNs / 1_000_000.0)
            }

            // 2. Coordinated: 10 keystrokes routed through KeystrokeIoCoordinator (1ms debounce for wall-clock bench)
            val coordinatedTimesMs = mutableListOf<Double>()
            var coordinatedScanCount = 0
            var coordinatedFinalHits: List<MemorySearchHit> = emptyList()
            repeat(5) {
                val benchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val scans = AtomicInteger(0)
                val done = CompletableDeferred<List<MemorySearchHit>>()
                val coordinator = KeystrokeIoCoordinator(
                    scope = benchScope,
                    ioDispatcher = Dispatchers.IO,
                    memorySearchDebounceMs = 5L,
                    searchMemory = { q ->
                        scans.incrementAndGet()
                        manager.search(q)
                    },
                    onMemorySearchResults = { hits ->
                        if (!done.isCompleted) done.complete(hits)
                    },
                    fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
                    onRemoteFilesLoading = {},
                    onRemoteFilesResult = {},
                    onRemoteFilesError = {},
                    persistDraft = { _, _, _ -> },
                    deleteDraft = {},
                )

                val elapsedNs = measureNanoTime {
                    for (prefix in prefixes) {
                        coordinator.submitMemorySearch(prefix)
                    }
                    coordinatedFinalHits = done.await()
                }
                coordinatedScanCount = scans.get()
                coordinatedTimesMs.add(elapsedNs / 1_000_000.0)
                benchScope.cancel()
            }

            baselineTimesMs.sort()
            coordinatedTimesMs.sort()
            val baselineMedian = baselineTimesMs[baselineTimesMs.size / 2]
            val coordinatedMedian = coordinatedTimesMs[coordinatedTimesMs.size / 2]
            val reductionPct = ((baselineMedian - coordinatedMedian) / baselineMedian) * 100.0

            println(
                "BENCHMARK_RESULT: files=100 totalKB=${totalBytes / 1024} " +
                    "baselineScans=$baselineScanCount baselineMedianMs=${"%.2f".format(baselineMedian)} " +
                    "(min=${"%.2f".format(baselineTimesMs.first())}, max=${"%.2f".format(baselineTimesMs.last())}) " +
                    "coordinatedScans=$coordinatedScanCount coordinatedMedianMs=${"%.2f".format(coordinatedMedian)} " +
                    "(min=${"%.2f".format(coordinatedTimesMs.first())}, max=${"%.2f".format(coordinatedTimesMs.last())}) " +
                    "reductionPct=${"%.1f".format(reductionPct)}%",
            )

            assertEquals(10, baselineScanCount)
            assertEquals(1, coordinatedScanCount)
            assertEquals(5, coordinatedFinalHits.size)
            assertEquals(baselineFinalHits, coordinatedFinalHits)
            assertTrue(
                "Expected at least 75% latency reduction (baseline=${"%.2f".format(baselineMedian)}ms, coordinated=${"%.2f".format(coordinatedMedian)}ms, reduction=${"%.1f".format(reductionPct)}%)",
                reductionPct >= 75.0,
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
