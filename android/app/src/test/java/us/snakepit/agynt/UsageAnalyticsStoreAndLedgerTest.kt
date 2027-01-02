package us.snakepit.agynt

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.AcpTransport
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.acp.TurnUsageDelta
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.DailyUsageBucket
import us.snakepit.agynt.data.RankedUsageItem
import us.snakepit.agynt.data.UsageAnalyticsSnapshot
import us.snakepit.agynt.data.UsageAnalyticsStore
import us.snakepit.agynt.data.UsagePeriodTotals
import us.snakepit.agynt.data.UsageTimeRange
import us.snakepit.agynt.data.UsageTokenFormatter
import us.snakepit.agynt.service.RoutineOutputParser
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.UsageStatisticsSheetContent
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class UsageAnalyticsStoreAndLedgerTest {

    private class FakeAcpTransport(
        private val onPromptSent: suspend (FakeAcpTransport, Int) -> Unit = { _, _ -> },
    ) : AcpTransport {
        private val _incoming = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
        override val incomingFrames: SharedFlow<JsonObject> = _incoming.asSharedFlow()

        private val _state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        override val state: StateFlow<TransportState> = _state.asStateFlow()

        private val _stderr = MutableStateFlow<List<String>>(emptyList())
        override val stderrTail: StateFlow<List<String>> = _stderr.asStateFlow()

        private var promptCount = 0

        override suspend fun connect() {
            _state.value = TransportState.Connected
        }

        override suspend fun disconnect(graceful: Boolean) {
            _state.value = TransportState.Disconnected
        }

        override suspend fun send(frame: JsonObject) {
            val id = frame["id"]?.jsonPrimitive?.int ?: return
            val method = frame["method"]?.jsonPrimitive?.content ?: return
            when (method) {
                "initialize" -> emitResult(id, buildJsonObject {})
                "session/new" -> emitResult(
                    id,
                    buildJsonObject {
                        put("sessionId", "sess_usage_1")
                    },
                )
                "session/prompt" -> {
                    promptCount += 1
                    onPromptSent(this, promptCount)
                    emitResult(id, buildJsonObject { put("stopReason", "end_turn") })
                }
                "session/close" -> emitResult(id, buildJsonObject {})
                else -> emitResult(id, buildJsonObject {})
            }
        }

        suspend fun emitUsageUpdate(update: JsonObject) {
            _incoming.emit(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "session/update")
                    put(
                        "params",
                        buildJsonObject {
                            put("sessionId", "sess_usage_1")
                            put("update", update)
                        },
                    )
                },
            )
        }

        private suspend fun emitResult(id: Int, result: JsonObject) {
            _incoming.emit(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", result)
                },
            )
        }
    }

    private fun newDbHelper(): AgyntDbHelper {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AgyntDbHelper(context, dbName = "usage_test_${UUID.randomUUID()}.db")
    }

    @Test
    fun schemaV10CreatesTokenUsageLedgerAndSupportsIdempotentUpgradeAndDowngrade() {
        val dbHelper = newDbHelper()
        try {
            assertEquals(10, AgyntDbHelper.SCHEMA_VERSION)
            val db = dbHelper.writableDatabase
            assertTrue(dbHelper.tableExists(db, UsageAnalyticsStore.TABLE_NAME))

            // Idempotent re-upgrade from v9 -> v10
            dbHelper.onUpgrade(db, 9, 10)
            assertTrue(dbHelper.tableExists(db, UsageAnalyticsStore.TABLE_NAME))

            // Safe additive downgrade v10 -> v9
            dbHelper.onDowngrade(db, 10, 9)
            assertTrue(dbHelper.tableExists(db, UsageAnalyticsStore.TABLE_NAME))
        } finally {
            dbHelper.close()
        }
    }

    @Test
    fun tokenUsageParserHandlesSplitsAndOmitsAbsentSplitsWithoutFabricating() {
        val aggregateOnly = buildJsonObject {
            put("sessionUpdate", "usage_update")
            put("used", 4200L)
            put("size", 128000L)
        }
        val parsedAgg = AcpSessionController.parseTokenUsage(aggregateOnly)
        assertEquals(4200L, parsedAgg.used)
        assertEquals(128000L, parsedAgg.size)
        assertNull(parsedAgg.input)
        assertNull(parsedAgg.output)
        assertNull(parsedAgg.cached)

        val withSplits = buildJsonObject {
            put("sessionUpdate", "usage_update")
            put("used", 5600L)
            put("size", 200000L)
            put("input", 3000L)
            put("output", 1600L)
            put("cached", 1000L)
        }
        val parsedSplits = AcpSessionController.parseTokenUsage(withSplits)
        assertEquals(5600L, parsedSplits.used)
        assertEquals(200000L, parsedSplits.size)
        assertEquals(3000L, parsedSplits.input)
        assertEquals(1600L, parsedSplits.output)
        assertEquals(1000L, parsedSplits.cached)
    }

    @Test
    fun sessionControllerCapturesPerTurnDeltasClampsNegativeResetsAndFlushesOnClose() = runBlocking {
        val recorded = CopyOnWriteArrayList<TurnUsageDelta>()
        val transport = FakeAcpTransport { t, turnNum ->
            when (turnNum) {
                1 -> t.emitUsageUpdate(
                    buildJsonObject {
                        put("sessionUpdate", "usage_update")
                        put("used", 1500L)
                        put("size", 128000L)
                    },
                )
                2 -> t.emitUsageUpdate(
                    buildJsonObject {
                        put("sessionUpdate", "usage_update")
                        put("used", 3800L)
                        put("size", 128000L)
                    },
                )
                3 -> t.emitUsageUpdate(
                    // Simulate context compaction/reset lowering used from 3800 -> 400
                    buildJsonObject {
                        put("sessionUpdate", "usage_update")
                        put("used", 400L)
                        put("size", 128000L)
                    },
                )
                4 -> t.emitUsageUpdate(
                    buildJsonObject {
                        put("sessionUpdate", "usage_update")
                        put("used", 1100L)
                        put("size", 128000L)
                    },
                )
            }
        }
        val controller = AcpSessionController(
            transport = transport,
            target = ExecutionTarget.LocalAssistant("/root/agynt"),
            onTurnUsageRecorded = { recorded.add(it) },
        )
        try {
            controller.initialize()
            controller.newSession("/root/agynt")

            controller.sendPrompt("Turn 1")
            controller.sendPrompt("Turn 2")
            controller.sendPrompt("Turn 3 after reset")
            controller.sendPrompt("Turn 4 post reset")

            // Trailing usage_update before close should flush on closeSession()
            transport.emitUsageUpdate(
                buildJsonObject {
                    put("sessionUpdate", "usage_update")
                    put("used", 1600L)
                    put("size", 128000L)
                },
            )
            // Yield briefly so collector processes the trailing frame
            kotlinx.coroutines.delay(40)
            controller.closeSession()

            assertEquals(5, recorded.size)
            assertEquals(1500L, recorded[0].totalTokens)
            assertNull(recorded[0].inputTokens)
            assertEquals(2300L, recorded[1].totalTokens)
            assertEquals(0L, recorded[2].totalTokens) // Clamped negative delta to 0
            assertEquals(700L, recorded[3].totalTokens) // 1100 - 400
            assertEquals(500L, recorded[4].totalTokens) // Trailing 1600 - 1100 flushed on close
        } finally {
            transport.disconnect(graceful = false)
        }
    }

    @Test
    fun routineOutputParserExtractsOptionalUsageAndModelId() {
        val withUsage = """{"conversation_id":"c_1","status":"SUCCESS","model":"gemini-2.5-pro","response":"All clear","usage":{"input_tokens":500,"output_tokens":200,"cached_tokens":100,"total_tokens":800,"context_size":128000}}"""
        val parsed = RoutineOutputParser.parse(withUsage)
        assertEquals("gemini-2.5-pro", parsed.modelId)
        assertNotNull(parsed.usage)
        assertEquals(800L, parsed.usage!!.used)
        assertEquals(500L, parsed.usage!!.input)
        assertEquals(200L, parsed.usage!!.output)
        assertEquals(100L, parsed.usage!!.cached)

        val withoutUsage = """{"conversation_id":"c_2","status":"SUCCESS","response":"Done"}"""
        val parsedNoUsage = RoutineOutputParser.parse(withoutUsage)
        assertNull(parsedNoUsage.usage)
        assertNull(parsedNoUsage.modelId)
    }

    @Test
    fun usageAnalyticsStoreAggregatesRangesHeatmapRankingsAndRespectsOffMainThreadGuard() = runBlocking {
        val dbHelper = newDbHelper()
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2027, 1, 2)
        val nowMs = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val mainThread = Looper.getMainLooper().thread
        val touchedMainThread = AtomicBoolean(false)
        dbHelper.onDbAccess = { thread ->
            if (thread === mainThread) {
                touchedMainThread.set(true)
            }
        }

        val store = UsageAnalyticsStore(
            dbHelper = dbHelper,
            ioDispatcher = Dispatchers.IO,
            clockMs = { nowMs },
            zoneIdProvider = { zone },
        )
        try {
            fun dayMs(daysAgo: Long): Long =
                today.minusDays(daysAgo).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

            // Within 7D (with splits)
            store.recordTurnUsageAsync(
                conversationId = "conv_1",
                acpSessionId = "s_1",
                modelId = "gemini-2.5-pro",
                personaSlug = "agynt",
                executionMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                sourceKind = UsageAnalyticsStore.SOURCE_CHAT,
                inputTokens = 600L,
                outputTokens = 300L,
                cachedTokens = 100L,
                totalTokens = 1000L,
                contextSize = 128_000L,
                recordedAtMs = dayMs(0),
            )
            store.recordTurnUsageAsync(
                conversationId = "conv_2",
                acpSessionId = "s_2",
                modelId = "claude-sonnet",
                personaSlug = "code-reviewer",
                executionMode = ConversationRecord.MODE_PROJECT_SSH,
                sourceKind = UsageAnalyticsStore.SOURCE_CHAT,
                inputTokens = null,
                outputTokens = null,
                cachedTokens = null,
                totalTokens = 500L,
                contextSize = 200_000L,
                recordedAtMs = dayMs(3),
            )
            // Within 30D (outside 7D), routine source
            store.recordTurnUsageAsync(
                conversationId = null,
                acpSessionId = null,
                modelId = "gemini-2.5-pro",
                personaSlug = "daily-briefings",
                executionMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                sourceKind = UsageAnalyticsStore.SOURCE_ROUTINE,
                inputTokens = null,
                outputTokens = null,
                cachedTokens = null,
                totalTokens = 2000L,
                contextSize = 0L,
                recordedAtMs = dayMs(15),
            )
            // Within 90D (outside 30D)
            store.recordTurnUsageAsync(
                conversationId = "conv_old",
                acpSessionId = "s_old",
                modelId = "gpt-4o",
                personaSlug = "agynt",
                executionMode = ConversationRecord.MODE_PROJECT_CLOUD,
                sourceKind = UsageAnalyticsStore.SOURCE_CHAT,
                totalTokens = 4000L,
                recordedAtMs = dayMs(50),
            )
            // Older than 90D (All time only)
            store.recordTurnUsageAsync(
                conversationId = "conv_ancient",
                acpSessionId = "s_ancient",
                modelId = "gpt-4o",
                personaSlug = "agynt",
                executionMode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                sourceKind = UsageAnalyticsStore.SOURCE_CHAT,
                totalTokens = 8000L,
                recordedAtMs = dayMs(120),
            )

            val sevenDay = store.loadSevenDaySummary()
            assertEquals(1500L, sevenDay.totalTokens)
            assertEquals(2, sevenDay.turnCount)
            assertEquals(2, sevenDay.activeDays)
            assertEquals(600L, sevenDay.inputTokens)

            val t0 = System.nanoTime()
            val snap7 = store.loadSnapshot(UsageTimeRange.SEVEN_DAYS)
            val snap30 = store.loadSnapshot(UsageTimeRange.THIRTY_DAYS)
            val snap90 = store.loadSnapshot(UsageTimeRange.NINETY_DAYS)
            val snapAll = store.loadSnapshot(UsageTimeRange.ALL_TIME)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("Expected aggregate queries < 200ms per switch, got ${elapsedMs}ms total for 4", elapsedMs < 800L)
            assertEquals(1500L, snap7.totals.totalTokens)
            assertEquals(3500L, snap30.totals.totalTokens)
            assertEquals(7500L, snap90.totals.totalTokens)
            assertEquals(15500L, snapAll.totals.totalTokens)
            assertEquals(84, snap30.heatmapDays.size)
            assertEquals("2027-01-02", snap30.heatmapDays.last().localDate)
            assertEquals(1000L, snap30.heatmapDays.last().totalTokens)

            // Rankings in 30D: gemini-2.5-pro (3000) > claude-sonnet (500)
            assertEquals("gemini-2.5-pro", snap30.topModels.first().key)
            assertEquals(3000L, snap30.topModels.first().totalTokens)
            assertEquals("daily-briefings", snap30.topPersonas.first().key)
            assertEquals("Daily Briefings", snap30.topPersonas.first().displayLabel)

            assertFalse("Expected all SQLite operations off main thread", touchedMainThread.get())
        } finally {
            dbHelper.close()
        }
    }

    @Test
    fun usageStatisticsSheetRendersEmptyStateAndPopulatedStateWithHeatmapInteraction() {
        // 1. Empty state in Obsidian theme
        val emptyActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        emptyActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                UsageStatisticsSheetContent(
                    snapshot = UsageAnalyticsSnapshot(hasAnyData = false),
                    selectedRange = UsageTimeRange.THIRTY_DAYS,
                    isLoading = false,
                    onSelectRange = {},
                    onDismiss = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        val emptyStrings = collectSemanticsStrings(emptyActivity)
        assertTrue("Expected empty state headline", emptyStrings.any { it.contains("No usage recorded yet") })

        // 2. Populated state with Warm Daylight theme, no splits fabricated, and interactive heatmap tap
        val today = LocalDate.of(2027, 1, 2)
        val heatmap = List(84) { idx ->
            val date = today.minusDays((83 - idx).toLong()).toString()
            when (idx) {
                82 -> DailyUsageBucket(localDate = date, turnCount = 5, totalTokens = 12_400L, intensityLevel = 2)
                83 -> DailyUsageBucket(localDate = date, turnCount = 14, totalTokens = 96_400L, intensityLevel = 4)
                else -> DailyUsageBucket(localDate = date, turnCount = 0, totalTokens = 0L, intensityLevel = 0)
            }
        }
        val snapshot = UsageAnalyticsSnapshot(
            range = UsageTimeRange.THIRTY_DAYS,
            totals = UsagePeriodTotals(
                totalTokens = 108_800L,
                inputTokens = null,
                outputTokens = null,
                cachedTokens = null,
                turnCount = 19,
                activeDays = 2,
            ),
            heatmapDays = heatmap,
            topModels = listOf(
                RankedUsageItem("gemini-2.5-pro", "Gemini 2.5 Pro", 70_000L, 12, 0.64f),
                RankedUsageItem("claude-sonnet", "Claude Sonnet", 38_800L, 7, 0.36f),
            ),
            topPersonas = listOf(
                RankedUsageItem("agynt", "Agynt", 108_800L, 19, 1.0f),
            ),
            hasAnyData = true,
        )
        var selectedRange = UsageTimeRange.THIRTY_DAYS
        val popActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        popActivity.setContent {
            AgyntTheme(preset = AgyntThemePreset.WARM_DAYLIGHT) {
                UsageStatisticsSheetContent(
                    snapshot = snapshot,
                    selectedRange = selectedRange,
                    isLoading = false,
                    onSelectRange = { selectedRange = it },
                    onDismiss = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()

        val popNodes = collectSemanticsNodes(popActivity)
        val popStrings = popNodes.flatMap { nodeStrings(it) }
        assertTrue("Expected Usage Statistics title", popStrings.any { it.contains("Usage Statistics") })
        assertTrue("Expected formatted total tokens", popStrings.any { it.contains("108.8K tokens") || it.contains("109K tokens") })
        assertFalse("Should not fabricate in/out/cached splits when absent", popStrings.any { it.contains(" in · ") })
        assertTrue("Expected Top Models section", popStrings.any { it.contains("Top Models") })
        assertTrue("Expected Gemini 2.5 Pro ranking", popStrings.any { it.contains("Gemini 2.5 Pro") })
        assertTrue("Expected Top Personas section", popStrings.any { it.contains("Top Personas") })

        // Tap yesterday's heatmap cell (idx 82: 5 turns, 12.4K tokens)
        val yesterdayLabel = UsageTokenFormatter.formatShortDayLabel(heatmap[82].localDate)
        val yesterdayNode = popNodes.firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { it.contains(yesterdayLabel) && it.contains("5 turns") } == true
        }
        assertNotNull("Expected accessible heatmap cell for $yesterdayLabel", yesterdayNode)
        yesterdayNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        ShadowLooper.idleMainLooper()

        val afterTapStrings = collectSemanticsStrings(popActivity)
        assertTrue(
            "Expected selected-day strip to update to $yesterdayLabel · 5 turns · 12.4K tokens",
            afterTapStrings.any { it.contains("$yesterdayLabel · 5 turns · 12.4K tokens") },
        )

        // Tap 7D range tab
        val sevenDayTab = popNodes.firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { it == UsageTimeRange.SEVEN_DAYS.accessibilityLabel } == true
        }
        assertNotNull("Expected 7D range tab", sevenDayTab)
        sevenDayTab!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals(UsageTimeRange.SEVEN_DAYS, selectedRange)
    }

    private fun collectSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        fun walk(view: View) {
            if (view is RootForTest) roots.add(view)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }
        walk(activity.window.decorView)
        return roots.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }
    }

    private fun collectSemanticsStrings(activity: ComponentActivity): List<String> =
        collectSemanticsNodes(activity).flatMap { nodeStrings(it) }

    private fun nodeStrings(node: SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
    }
}
