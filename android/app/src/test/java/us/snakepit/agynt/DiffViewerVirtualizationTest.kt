package us.snakepit.agynt

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.DiffFileBlock
import us.snakepit.agynt.ui.DiffLineEntry
import us.snakepit.agynt.ui.DiffLineType
import us.snakepit.agynt.ui.DiffParser
import us.snakepit.agynt.ui.DiffRow
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.DiffViewerContent
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class DiffViewerVirtualizationTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    @Test
    fun diffViewerSourceNeverParsesDuringCompositionAndUsesLazyColumn() {
        val diffViewerFile = locateSourceFile("android/app/src/main/java/us/snakepit/agynt/ui/DiffViewer.kt")
        val source = diffViewerFile.readText()
        val sheetSectionStart = source.indexOf("fun DiffViewerSheet(")
        assertTrue("Expected DiffViewerSheet in DiffViewer.kt", sheetSectionStart >= 0)
        val uiSection = source.substring(sheetSectionStart)

        assertFalse(
            "DiffViewerSheet/DiffViewerContent must never call DiffParser.parse during composition",
            uiSection.contains("DiffParser.parse"),
        )
        assertFalse(
            "DiffViewerSheet/DiffViewerContent must not wrap diff lines in verticalScroll",
            uiSection.contains("verticalScroll"),
        )
        assertTrue(
            "DiffViewerContent must render rows in a LazyColumn",
            uiSection.contains("LazyColumn("),
        )
        assertTrue(
            "LazyColumn items must pass explicit key parameter",
            uiSection.contains("key = { it.id }"),
        )
        assertTrue(
            "LazyColumn items must pass explicit contentType parameter",
            uiSection.contains("contentType = { it.contentType }"),
        )
    }

    @Test
    fun fetchRemoteDiffParsesOffMainDispatcherAndCancelsSupersededFetches() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val rawDefaultDispatcher = StandardTestDispatcher(testScheduler)
        val defaultDispatchCount = AtomicInteger(0)
        val trackingDefaultDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                defaultDispatchCount.incrementAndGet()
                rawDefaultDispatcher.dispatch(context, block)
            }
        }
        Dispatchers.setMain(mainDispatcher)

        val hostId = "host-diff-test"
        app.remoteHostStore.upsertHost(
            RemoteHostRecord(
                hostId = hostId,
                label = "Test Host",
                hostname = "127.0.0.1",
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                createdAt = "2026-01-01T00:00:00Z",
            ),
        )

        val firstFetchDeferred = CompletableDeferred<String>()
        val secondFetchDeferred = CompletableDeferred<String>()
        val fetchCallCount = AtomicInteger(0)

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(
                    application = app,
                    ioDispatcher = ioDispatcher,
                    defaultDispatcher = trackingDefaultDispatcher,
                    remoteDiffFetcher = { _: RemoteHostRecord, _: SshAuthConfig, _: String ->
                        when (fetchCallCount.incrementAndGet()) {
                            1 -> firstFetchDeferred.await()
                            else -> secondFetchDeferred.await()
                        }
                    },
                ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        try {
            setPrivateStateFlow(vm, "_activeHostId", hostId)
            setPrivateStateFlow(vm, "_activeWorkspacePath", "/workspace/repo")

            // Start first fetch; it suspends awaiting firstFetchDeferred
            vm.fetchRemoteDiff()
            advanceUntilIdle()
            assertTrue("Expected loading state while first fetch is in flight", vm.remoteDiffState.value.isLoading)
            assertEquals(1, fetchCallCount.get())

            // Start second fetch before first completes -> must cancel first fetch
            vm.fetchRemoteDiff()
            advanceUntilIdle()
            assertTrue("Expected loading state while second fetch is in flight", vm.remoteDiffState.value.isLoading)
            assertEquals(2, fetchCallCount.get())

            // Complete stale first fetch -> must NOT overwrite state
            firstFetchDeferred.complete(
                "diff --git a/Stale.kt b/Stale.kt\n@@ -1 +1 @@\n-stale\n+stale2\n",
            )
            advanceUntilIdle()
            assertTrue("Stale cancelled fetch must not clear loading state", vm.remoteDiffState.value.isLoading)

            // Complete newer second fetch -> parsed on defaultDispatcher and published
            val dispatchesBeforeComplete = defaultDispatchCount.get()
            secondFetchDeferred.complete(
                "diff --git a/Fresh.kt b/Fresh.kt\r\n@@ -1 +1 @@\r\n-old\r\n+new\r\n",
            )
            advanceUntilIdle()

            assertTrue(
                "Expected DiffParser.parseToState to dispatch on defaultDispatcher (off Main)",
                defaultDispatchCount.get() > dispatchesBeforeComplete,
            )
            val state = vm.remoteDiffState.value
            assertFalse(state.isLoading)
            assertNull(state.errorMessage)
            assertFalse(state.parsed.isEmpty)
            val header = state.parsed.rows.first() as DiffRow.FileHeader
            assertEquals("Fresh.kt", header.filePath)
            assertEquals(1, header.added)
            assertEquals(1, header.removed)
        } finally {
            store.clear()
        }
    }

    @Test
    fun large30060LineDiffFlattensCleanlyMeetsLatencyTargetAndVirtualizesToViewport() {
        // 60 files * (1 hunk header + 500 body lines) = 30,060 diff lines (~1.56 MiB)
        val payload30k = buildSyntheticDiff(fileCount = 60, bodyLinesPerFile = 500)
        val payloadBytes = payload30k.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected ~1.5 MiB synthetic diff, got $payloadBytes bytes", payloadBytes > 1_400_000)

        // Verify flatten without OOM and unique keys
        val parsedState = DiffParser.parseToState(payload30k)
        assertFalse(parsedState.isEmpty)
        assertNull(parsedState.rawFallbackText)
        // 60 files * (1 header + 501 lines + 1 footer spacer) = 30,180 rows
        assertEquals(60 * (1 + 501 + 1), parsedState.rows.size)

        // Warm benchmark comparing legacy vs streaming parser across 1,010..30,060 lines
        val sizes = listOf(
            2 to 500,   // 1,002 diff lines
            10 to 500,  // 5,010 diff lines
            30 to 500,  // 15,030 diff lines
            60 to 500,  // 30,060 diff lines
        )
        var streaming30kMedianMs = Double.MAX_VALUE
        for ((files, bodyLines) in sizes) {
            val payload = buildSyntheticDiff(files, bodyLines)
            // Warmup
            repeat(5) {
                legacyParse(payload)
                DiffParser.parse(payload)
            }
            val legacyTimes = DoubleArray(11) {
                val t0 = System.nanoTime()
                legacyParse(payload)
                (System.nanoTime() - t0) / 1_000_000.0
            }.sorted()
            val streamingTimes = DoubleArray(11) {
                val t0 = System.nanoTime()
                DiffParser.parse(payload)
                (System.nanoTime() - t0) / 1_000_000.0
            }.sorted()
            val legacyMed = legacyTimes[legacyTimes.size / 2]
            val streamMed = streamingTimes[streamingTimes.size / 2]
            println(
                "DIFF_BENCH lines=${files * (bodyLines + 1)} bytes=${payload.length} " +
                    "legacy_median_ms=${"%.2f".format(legacyMed)} streaming_median_ms=${"%.2f".format(streamMed)}",
            )
            if (files == 60) {
                streaming30kMedianMs = streamMed
            }
        }
        assertTrue(
            "Expected streaming warm median on 30,060-line diff < 8.92 ms baseline, got ${"%.2f".format(streaming30kMedianMs)} ms",
            streaming30kMedianMs < 8.92,
        )

        // Verify O(V) LazyColumn virtualization in a bounded 360x640dp viewport
        val composedRowIds = LinkedHashSet<String>()
        val diffUiState = DiffUiState(parsed = parsedState, isLoading = false, errorMessage = null)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                AgyntTheme {
                    DiffViewerContent(
                        title = "Files Changed · Remote",
                        diffState = diffUiState,
                        modifier = Modifier.size(width = 360.dp, height = 640.dp),
                        onRowComposedForTest = { id -> composedRowIds.add(id) },
                    )
                }
            }
            ShadowLooper.idleMainLooper()

            println("DIFF_VIRTUALIZATION total_rows=${parsedState.rows.size} composed_rows=${composedRowIds.size}")
            assertTrue("Expected at least some visible rows to compose", composedRowIds.isNotEmpty())
            assertTrue(
                "Expected O(V) composed rows (< 150) out of ${parsedState.rows.size}, got ${composedRowIds.size}",
                composedRowIds.size < 150,
            )
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun buildSyntheticDiff(fileCount: Int, bodyLinesPerFile: Int): String {
        val sb = StringBuilder(fileCount * bodyLinesPerFile * 56)
        for (f in 0 until fileCount) {
            val path = "android/app/src/main/java/us/snakepit/agynt/File$f.kt"
            sb.append("diff --git a/").append(path).append(" b/").append(path).append("\r\n")
            sb.append("index 1111111..2222222 100644\r\n")
            sb.append("--- a/").append(path).append("\r\n")
            sb.append("+++ b/").append(path).append("\r\n")
            sb.append("@@ -1,").append(bodyLinesPerFile).append(" +1,").append(bodyLinesPerFile).append(" @@\r\n")
            for (l in 0 until bodyLinesPerFile) {
                val prefix = when (l % 4) {
                    0 -> "+"
                    1 -> "-"
                    else -> " "
                }
                sb.append(prefix)
                    .append("    val diffLineValue_").append(f).append('_').append(l)
                    .append(" = computeMetric(").append(l).append(")\r\n")
            }
        }
        return sb.toString()
    }

    /** Exact pre-fix DiffParser.parse implementation for apples-to-apples JVM benchmark comparison. */
    private fun legacyParse(rawDiff: String): List<DiffFileBlock> {
        val text = rawDiff.replace("\r\n", "\n")
        if (text.isBlank()) return emptyList()
        val files = mutableListOf<DiffFileBlock>()
        var currentPath: String? = null
        var lines = mutableListOf<DiffLineEntry>()
        var added = 0
        var removed = 0
        fun flush() {
            val path = currentPath
            if (path != null || lines.isNotEmpty()) {
                files.add(DiffFileBlock(path ?: "changes", added, removed, lines))
                lines = mutableListOf()
                added = 0
                removed = 0
            }
        }
        for (line in text.trimEnd('\n').lines()) {
            when {
                line.startsWith("diff --git ") -> {
                    flush()
                    val bPart = line.substringAfter(" b/", missingDelimiterValue = "").trim()
                    currentPath = bPart.ifEmpty { line.removePrefix("diff --git ").trim() }
                }
                line.startsWith("+++ b/") -> {
                    if (currentPath == null) currentPath = line.removePrefix("+++ b/").trim()
                }
                line.startsWith("index ") || line.startsWith("--- ") || line.startsWith("+++ ") -> Unit
                line.startsWith("@@") -> lines.add(DiffLineEntry(DiffLineType.HUNK, line))
                line.startsWith("+") && currentPath != null -> {
                    added++
                    lines.add(DiffLineEntry(DiffLineType.ADDED, line))
                }
                line.startsWith("-") && currentPath != null -> {
                    removed++
                    lines.add(DiffLineEntry(DiffLineType.REMOVED, line))
                }
                currentPath != null && lines.isNotEmpty() -> lines.add(DiffLineEntry(DiffLineType.CONTEXT, line))
            }
        }
        flush()
        return files
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setPrivateStateFlow(target: Any, fieldName: String, value: T) {
        val field = target.javaClass.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(target) as MutableStateFlow<T>).value = value
    }

    private fun locateSourceFile(repoRelativePath: String): File {
        val candidates = listOf(
            File(repoRelativePath),
            File("../$repoRelativePath"),
            File("../../$repoRelativePath"),
            File("/app/agynt/$repoRelativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $repoRelativePath from ${File(".").absolutePath}")
    }
}
