package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

enum class UsageTimeRange(
    val label: String,
    val days: Int?,
    val accessibilityLabel: String,
) {
    SEVEN_DAYS("7D", 7, "Last 7 days"),
    THIRTY_DAYS("30D", 30, "Last 30 days"),
    NINETY_DAYS("90D", 90, "Last 90 days"),
    ALL_TIME("All", null, "All time"),
}

@Immutable
data class TokenUsageEntry(
    val entryId: String,
    val conversationId: String?,
    val acpSessionId: String?,
    val modelId: String,
    val personaSlug: String,
    val executionMode: String,
    val sourceKind: String,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val cachedTokens: Long?,
    val totalTokens: Long,
    val contextSize: Long,
    val recordedAtMs: Long,
    val localDate: String,
)

@Immutable
data class UsagePeriodTotals(
    val totalTokens: Long = 0L,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cachedTokens: Long? = null,
    val turnCount: Int = 0,
    val activeDays: Int = 0,
) {
    val hasTokenSplit: Boolean
        get() = inputTokens != null || outputTokens != null || cachedTokens != null
}

@Immutable
data class DailyUsageBucket(
    val localDate: String,
    val turnCount: Int,
    val totalTokens: Long,
    val intensityLevel: Int,
)

@Immutable
data class RankedUsageItem(
    val key: String,
    val displayLabel: String,
    val totalTokens: Long,
    val turnCount: Int,
    val shareFraction: Float,
)

@Immutable
data class UsageAnalyticsSnapshot(
    val range: UsageTimeRange = UsageTimeRange.THIRTY_DAYS,
    val totals: UsagePeriodTotals = UsagePeriodTotals(),
    val heatmapDays: List<DailyUsageBucket> = emptyList(),
    val topModels: List<RankedUsageItem> = emptyList(),
    val topPersonas: List<RankedUsageItem> = emptyList(),
    val hasAnyData: Boolean = false,
)

object UsageTokenFormatter {
    private val localDateFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val shortDayFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

    fun formatCompact(tokens: Long): String {
        val safe = tokens.coerceAtLeast(0L)
        return when {
            safe >= 1_000_000_000L -> formatScaled(safe / 1_000_000_000.0, "B")
            safe >= 1_000_000L -> formatScaled(safe / 1_000_000.0, "M")
            safe >= 1_000L -> formatScaled(safe / 1_000.0, "K")
            else -> safe.toString()
        }
    }

    private fun formatScaled(value: Double, suffix: String): String {
        val formatted = when {
            value >= 100.0 -> String.format(Locale.US, "%.0f", value)
            value >= 10.0 -> String.format(Locale.US, "%.1f", value)
            else -> String.format(Locale.US, "%.2f", value)
        }.trimEnd('0').trimEnd('.')
        return "$formatted$suffix"
    }

    fun formatLocalDateKey(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate().format(localDateFormatter)

    fun formatShortDayLabel(localDate: String): String = runCatching {
        LocalDate.parse(localDate, localDateFormatter).format(shortDayFormatter)
    }.getOrDefault(localDate)

    fun formatSplitBreakdown(totals: UsagePeriodTotals): String? {
        if (!totals.hasTokenSplit) return null
        val parts = buildList {
            totals.inputTokens?.let { add("${formatCompact(it)} in") }
            totals.outputTokens?.let { add("${formatCompact(it)} out") }
            totals.cachedTokens?.let { add("${formatCompact(it)} cached") }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun formatModelDisplayName(modelId: String, knownModelNames: Map<String, String> = emptyMap()): String {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty() || trimmed.equals("unknown", ignoreCase = true) || trimmed.equals("default", ignoreCase = true)) {
            return "Default model"
        }
        knownModelNames[trimmed]?.takeIf { it.isNotBlank() }?.let { return it }
        return trimmed
    }

    fun formatPersonaDisplayName(personaSlug: String, knownPersonaNames: Map<String, String> = emptyMap()): String {
        val trimmed = personaSlug.trim()
        if (trimmed.isEmpty()) return "Agynt"
        knownPersonaNames[trimmed]?.takeIf { it.isNotBlank() }?.let { return it }
        if (trimmed.equals(BuiltinPersonas.SLUG_AGYNT, ignoreCase = true)) return "Agynt"
        return trimmed
            .split('-', '_')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString() }
            }
            .ifBlank { trimmed }
    }
}

/**
 * Thread-safe SQLite repository for durable per-turn token usage analytics.
 * All database writes and aggregate queries execute off the main thread when using
 * the suspending APIs, respecting [AgyntDbHelper.onDbAccess] thread checks.
 */
class UsageAnalyticsStore(
    private val dbHelper: AgyntDbHelper,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T =
        dbHelper.withSharedLock { synchronized(lock, block) }

    suspend fun recordTurnUsageAsync(
        conversationId: String?,
        acpSessionId: String?,
        modelId: String?,
        personaSlug: String?,
        executionMode: String,
        sourceKind: String = SOURCE_CHAT,
        inputTokens: Long? = null,
        outputTokens: Long? = null,
        cachedTokens: Long? = null,
        totalTokens: Long,
        contextSize: Long = 0L,
        recordedAtMs: Long = clockMs(),
    ): TokenUsageEntry = withContext(ioDispatcher) {
        recordTurnUsage(
            conversationId = conversationId,
            acpSessionId = acpSessionId,
            modelId = modelId,
            personaSlug = personaSlug,
            executionMode = executionMode,
            sourceKind = sourceKind,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedTokens = cachedTokens,
            totalTokens = totalTokens,
            contextSize = contextSize,
            recordedAtMs = recordedAtMs,
        )
    }

    fun recordTurnUsage(
        conversationId: String?,
        acpSessionId: String?,
        modelId: String?,
        personaSlug: String?,
        executionMode: String,
        sourceKind: String = SOURCE_CHAT,
        inputTokens: Long? = null,
        outputTokens: Long? = null,
        cachedTokens: Long? = null,
        totalTokens: Long,
        contextSize: Long = 0L,
        recordedAtMs: Long = clockMs(),
    ): TokenUsageEntry = withDbLock {
        val db = dbHelper.writableDatabase
        val safeInput = inputTokens?.coerceAtLeast(0L)
        val safeOutput = outputTokens?.coerceAtLeast(0L)
        val safeCached = cachedTokens?.coerceAtLeast(0L)
        val safeTotal = totalTokens.coerceAtLeast(0L)
        val safeContextSize = contextSize.coerceAtLeast(0L)
        val normalizedModel = modelId?.trim().orEmpty()
        val normalizedPersona = personaSlug?.trim().orEmpty().ifEmpty { BuiltinPersonas.SLUG_AGYNT }
        val normalizedMode = executionMode.trim().ifEmpty { ConversationRecord.MODE_ASSISTANT_LOCAL }
        val normalizedSource = if (sourceKind == SOURCE_ROUTINE) SOURCE_ROUTINE else SOURCE_CHAT
        val localDate = UsageTokenFormatter.formatLocalDateKey(recordedAtMs, zoneIdProvider())
        val entry = TokenUsageEntry(
            entryId = "tu_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            conversationId = conversationId?.trim()?.takeIf { it.isNotEmpty() },
            acpSessionId = acpSessionId?.trim()?.takeIf { it.isNotEmpty() },
            modelId = normalizedModel,
            personaSlug = normalizedPersona,
            executionMode = normalizedMode,
            sourceKind = normalizedSource,
            inputTokens = safeInput,
            outputTokens = safeOutput,
            cachedTokens = safeCached,
            totalTokens = safeTotal,
            contextSize = safeContextSize,
            recordedAtMs = recordedAtMs,
            localDate = localDate,
        )
        val values = ContentValues().apply {
            put("entry_id", entry.entryId)
            put("conversation_id", entry.conversationId)
            put("acp_session_id", entry.acpSessionId)
            put("model_id", entry.modelId)
            put("persona_slug", entry.personaSlug)
            put("execution_mode", entry.executionMode)
            put("source_kind", entry.sourceKind)
            if (entry.inputTokens != null) put("input_tokens", entry.inputTokens) else putNull("input_tokens")
            if (entry.outputTokens != null) put("output_tokens", entry.outputTokens) else putNull("output_tokens")
            if (entry.cachedTokens != null) put("cached_tokens", entry.cachedTokens) else putNull("cached_tokens")
            put("total_tokens", entry.totalTokens)
            put("context_size", entry.contextSize)
            put("recorded_at_ms", entry.recordedAtMs)
            put("local_date", entry.localDate)
        }
        db.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        entry
    }

    suspend fun loadSevenDaySummary(): UsagePeriodTotals = withContext(ioDispatcher) {
        withDbLock {
            val db = dbHelper.readableDatabase
            val today = Instant.ofEpochMilli(clockMs()).atZone(zoneIdProvider()).toLocalDate()
            val startDate = today.minusDays(6L).format(DateTimeFormatter.ISO_LOCAL_DATE)
            queryPeriodTotals(db, startDate)
        }
    }

    suspend fun loadSnapshot(
        range: UsageTimeRange,
        personaNames: Map<String, String> = emptyMap(),
        modelNames: Map<String, String> = emptyMap(),
        maxRankItems: Int = DEFAULT_MAX_RANK_ITEMS,
    ): UsageAnalyticsSnapshot = withContext(ioDispatcher) {
        withDbLock {
            val db = dbHelper.readableDatabase
            val today = Instant.ofEpochMilli(clockMs()).atZone(zoneIdProvider()).toLocalDate()
            val startDate = range.days?.let { days ->
                today.minusDays((days - 1).toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
            }
            val totalRowsEver = queryTotalRowCount(db)
            val totals = queryPeriodTotals(db, startDate)
            val heatmap = queryTwelveWeekHeatmap(db, today)
            val topModels = queryTopRankings(
                db = db,
                column = "model_id",
                startDate = startDate,
                periodTotalTokens = totals.totalTokens,
                periodTurnCount = totals.turnCount,
                limit = maxRankItems,
            ) { key -> UsageTokenFormatter.formatModelDisplayName(key, modelNames) }
            val topPersonas = queryTopRankings(
                db = db,
                column = "persona_slug",
                startDate = startDate,
                periodTotalTokens = totals.totalTokens,
                periodTurnCount = totals.turnCount,
                limit = maxRankItems,
            ) { key -> UsageTokenFormatter.formatPersonaDisplayName(key, personaNames) }
            UsageAnalyticsSnapshot(
                range = range,
                totals = totals,
                heatmapDays = heatmap,
                topModels = topModels,
                topPersonas = topPersonas,
                hasAnyData = totalRowsEver > 0,
            )
        }
    }

    fun listRecentEntries(limit: Int = 50): List<TokenUsageEntry> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<TokenUsageEntry>()
        db.rawQuery(
            """
            SELECT entry_id, conversation_id, acp_session_id, model_id, persona_slug,
                   execution_mode, source_kind, input_tokens, output_tokens, cached_tokens,
                   total_tokens, context_size, recorded_at_ms, local_date
            FROM $TABLE_NAME
            ORDER BY recorded_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 500).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TokenUsageEntry(
                        entryId = c.getString(0),
                        conversationId = if (c.isNull(1)) null else c.getString(1),
                        acpSessionId = if (c.isNull(2)) null else c.getString(2),
                        modelId = c.getString(3).orEmpty(),
                        personaSlug = c.getString(4).orEmpty(),
                        executionMode = c.getString(5).orEmpty(),
                        sourceKind = c.getString(6).orEmpty(),
                        inputTokens = if (c.isNull(7)) null else c.getLong(7),
                        outputTokens = if (c.isNull(8)) null else c.getLong(8),
                        cachedTokens = if (c.isNull(9)) null else c.getLong(9),
                        totalTokens = c.getLong(10),
                        contextSize = c.getLong(11),
                        recordedAtMs = c.getLong(12),
                        localDate = c.getString(13).orEmpty(),
                    ),
                )
            }
        }
        out
    }

    private fun queryTotalRowCount(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM $TABLE_NAME", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    private fun queryPeriodTotals(db: SQLiteDatabase, startDate: String?): UsagePeriodTotals {
        val whereClause = if (startDate != null) "WHERE local_date >= ?" else ""
        val args = if (startDate != null) arrayOf(startDate) else null
        return db.rawQuery(
            """
            SELECT
                COALESCE(SUM(total_tokens), 0),
                SUM(input_tokens),
                COUNT(input_tokens),
                SUM(output_tokens),
                COUNT(output_tokens),
                SUM(cached_tokens),
                COUNT(cached_tokens),
                COUNT(*),
                COUNT(DISTINCT local_date)
            FROM $TABLE_NAME
            $whereClause
            """.trimIndent(),
            args,
        ).use { c ->
            if (!c.moveToFirst()) {
                UsagePeriodTotals()
            } else {
                UsagePeriodTotals(
                    totalTokens = c.getLong(0).coerceAtLeast(0L),
                    inputTokens = if (c.getInt(2) > 0 && !c.isNull(1)) c.getLong(1).coerceAtLeast(0L) else null,
                    outputTokens = if (c.getInt(4) > 0 && !c.isNull(3)) c.getLong(3).coerceAtLeast(0L) else null,
                    cachedTokens = if (c.getInt(6) > 0 && !c.isNull(5)) c.getLong(5).coerceAtLeast(0L) else null,
                    turnCount = c.getInt(7).coerceAtLeast(0),
                    activeDays = c.getInt(8).coerceAtLeast(0),
                )
            }
        }
    }

    private fun queryTwelveWeekHeatmap(
        db: SQLiteDatabase,
        today: LocalDate,
    ): List<DailyUsageBucket> {
        val totalDays = HEATMAP_WEEKS * DAYS_PER_WEEK
        val startDay = today.minusDays((totalDays - 1).toLong())
        val startDateKey = startDay.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val endDateKey = today.format(DateTimeFormatter.ISO_LOCAL_DATE)

        val byDate = HashMap<String, Pair<Int, Long>>(totalDays)
        db.rawQuery(
            """
            SELECT local_date, COUNT(*), COALESCE(SUM(total_tokens), 0)
            FROM $TABLE_NAME
            WHERE local_date >= ? AND local_date <= ?
            GROUP BY local_date
            """.trimIndent(),
            arrayOf(startDateKey, endDateKey),
        ).use { c ->
            while (c.moveToNext()) {
                val dateKey = c.getString(0) ?: continue
                val turns = c.getInt(1).coerceAtLeast(0)
                val tokens = c.getLong(2).coerceAtLeast(0L)
                byDate[dateKey] = turns to tokens
            }
        }

        val maxTokens = byDate.values.maxOfOrNull { it.second } ?: 0L
        val maxTurns = byDate.values.maxOfOrNull { it.first } ?: 0

        return List(totalDays) { offset ->
            val date = startDay.plusDays(offset.toLong())
            val key = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val (turns, tokens) = byDate[key] ?: (0 to 0L)
            val level = computeIntensityLevel(tokens, turns, maxTokens, maxTurns)
            DailyUsageBucket(
                localDate = key,
                turnCount = turns,
                totalTokens = tokens,
                intensityLevel = level,
            )
        }
    }

    private fun queryTopRankings(
        db: SQLiteDatabase,
        column: String,
        startDate: String?,
        periodTotalTokens: Long,
        periodTurnCount: Int,
        limit: Int,
        labelResolver: (String) -> String,
    ): List<RankedUsageItem> {
        val whereClause = if (startDate != null) "WHERE local_date >= ?" else ""
        val args = if (startDate != null) arrayOf(startDate, limit.toString()) else arrayOf(limit.toString())
        val out = mutableListOf<RankedUsageItem>()
        db.rawQuery(
            """
            SELECT $column, COALESCE(SUM(total_tokens), 0) AS tok_sum, COUNT(*) AS turn_cnt
            FROM $TABLE_NAME
            $whereClause
            GROUP BY $column
            ORDER BY tok_sum DESC, turn_cnt DESC, $column ASC
            LIMIT ?
            """.trimIndent(),
            args,
        ).use { c ->
            while (c.moveToNext()) {
                val rawKey = c.getString(0).orEmpty()
                val tokens = c.getLong(1).coerceAtLeast(0L)
                val turns = c.getInt(2).coerceAtLeast(0)
                val share = when {
                    periodTotalTokens > 0L -> (tokens.toFloat() / periodTotalTokens.toFloat()).coerceIn(0f, 1f)
                    periodTurnCount > 0 -> (turns.toFloat() / periodTurnCount.toFloat()).coerceIn(0f, 1f)
                    else -> 0f
                }
                out.add(
                    RankedUsageItem(
                        key = rawKey,
                        displayLabel = labelResolver(rawKey),
                        totalTokens = tokens,
                        turnCount = turns,
                        shareFraction = share,
                    ),
                )
            }
        }
        return out
    }

    companion object {
        const val TABLE_NAME = "token_usage_ledger"
        const val SOURCE_CHAT = "chat"
        const val SOURCE_ROUTINE = "routine"
        const val HEATMAP_WEEKS = 12
        const val DAYS_PER_WEEK = 7
        const val DEFAULT_MAX_RANK_ITEMS = 6

        internal fun computeIntensityLevel(
            tokens: Long,
            turns: Int,
            maxTokens: Long,
            maxTurns: Int,
        ): Int {
            if (turns <= 0 && tokens <= 0L) return 0
            val ratio = when {
                maxTokens > 0L && tokens > 0L -> tokens.toDouble() / maxTokens.toDouble()
                maxTurns > 0 -> turns.toDouble() / maxTurns.toDouble()
                else -> 0.0
            }
            if (ratio <= 0.0) return 1
            return ceil(ratio * 4.0).toInt().coerceIn(1, 4)
        }
    }
}
