package us.snakepit.agynt.ui

import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.acp.TokenUsage
import us.snakepit.agynt.runtime.SecretRedactor
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

enum class ContextUsageTone {
    NORMAL,
    WARNING,
    CRITICAL,
}

/**
 * Pure, JVM-testable formatting, threshold, and thread-compression helpers for the
 * live chat context-window pill, `/usage` local notice, and `/compress` child-chat fork.
 */
object ContextUsageHelper {
    const val WARNING_THRESHOLD_PERCENT = 70
    const val CRITICAL_THRESHOLD_PERCENT = 90
    private const val MAX_SUMMARY_CHARS = 1150

    private val filePathRegex = Regex(
        """(?:^|[\s`("'])(/?(?:[A-Za-z0-9._-]+/)+[A-Za-z0-9._-]+\.[A-Za-z0-9]{1,10})(?=$|[\s`)"':,;])""",
    )

    fun isVisible(usage: TokenUsage): Boolean = usage.size > 0L

    fun computeUsagePercent(usage: TokenUsage): Int {
        if (usage.size <= 0L) return 0
        val clampedUsed = usage.used.coerceAtLeast(0L)
        return ((clampedUsed.toDouble() / usage.size.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    }

    fun computeUsageFraction(usage: TokenUsage): Float {
        if (usage.size <= 0L) return 0f
        val clampedUsed = usage.used.coerceAtLeast(0L)
        return (clampedUsed.toFloat() / usage.size.toFloat()).coerceIn(0f, 1f)
    }

    fun computeRemainingTokens(usage: TokenUsage): Long {
        if (usage.size <= 0L) return 0L
        return (usage.size - usage.used.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun resolveTone(percent: Int): ContextUsageTone = when {
        percent >= CRITICAL_THRESHOLD_PERCENT -> ContextUsageTone.CRITICAL
        percent >= WARNING_THRESHOLD_PERCENT -> ContextUsageTone.WARNING
        else -> ContextUsageTone.NORMAL
    }

    fun resolveTone(usage: TokenUsage): ContextUsageTone = resolveTone(computeUsagePercent(usage))

    fun formatAbbreviatedTokens(tokens: Long): String {
        val safe = tokens.coerceAtLeast(0L)
        return when {
            safe < 1_000L -> safe.toString()
            safe >= 999_500L -> {
                val millions = safe / 1_000_000.0
                val roundedTenths = (millions * 10.0).roundToInt()
                if (roundedTenths % 10 == 0) {
                    "${roundedTenths / 10}M"
                } else {
                    String.format(Locale.US, "%.1fM", roundedTenths / 10.0)
                }
            }
            safe < 10_000L -> {
                val thousands = safe / 1_000.0
                val roundedTenths = (thousands * 10.0).roundToInt()
                if (roundedTenths % 10 == 0) {
                    "${roundedTenths / 10}k"
                } else {
                    String.format(Locale.US, "%.1fk", roundedTenths / 10.0)
                }
            }
            else -> "${(safe / 1_000.0).roundToInt()}k"
        }
    }

    fun formatPillSummary(usage: TokenUsage): String {
        val pct = computeUsagePercent(usage)
        val used = formatAbbreviatedTokens(usage.used)
        val size = formatAbbreviatedTokens(usage.size)
        return "$pct% · $used / $size"
    }

    fun formatExactTokens(tokens: Long): String =
        NumberFormat.getIntegerInstance(Locale.US).format(tokens.coerceAtLeast(0L))

    fun formatUsageNotice(usage: TokenUsage): String {
        if (usage.size <= 0L) {
            return "Context usage is not reported yet for this session. Send a turn to populate live token counts."
        }
        val pct = computeUsagePercent(usage)
        val used = usage.used.coerceAtLeast(0L)
        val remaining = computeRemainingTokens(usage)
        return "Context usage: ${formatExactTokens(used)} / ${formatExactTokens(usage.size)} tokens " +
            "($pct% used · ${formatExactTokens(remaining)} remaining)"
    }

    fun deriveCompressedTitle(existingTitle: String): String {
        val clean = existingTitle.trim().ifEmpty { "New Chat" }
        return if (clean.endsWith("(Compressed)")) clean else "$clean (Compressed)"
    }

    fun hasCompressibleTurns(items: List<TimelineItem>): Boolean =
        items.any { it is TimelineItem.UserMessage || it is TimelineItem.AssistantMessage }

    /**
     * Builds a concise, secret-redacted Markdown handoff summary of [items] suitable for
     * seeding a clean compressed child conversation. Captures the original goal, key decisions
     * and outcomes, referenced file paths, and latest open context.
     */
    fun buildCompressedHandoffSummary(
        title: String,
        items: List<TimelineItem>,
        usage: TokenUsage = TokenUsage(),
        focusHint: String? = null,
    ): String {
        val userTurns = items.filterIsInstance<TimelineItem.UserMessage>()
            .map { SecretRedactor.redact(it.text.trim()) }
            .filter { it.isNotEmpty() }
        val assistantTurns = items.filterIsInstance<TimelineItem.AssistantMessage>()
            .map { SecretRedactor.redact(it.text.trim()) }
            .filter { it.isNotEmpty() }
        val toolTitles = items.filterIsInstance<TimelineItem.ToolCallBlock>()
            .map { SecretRedactor.redact(it.title.trim()) }
            .filter { it.isNotEmpty() }
            .distinct()
            .takeLast(4)

        val referencedFiles = linkedSetOf<String>()
        items.forEach { item ->
            val text = when (item) {
                is TimelineItem.UserMessage -> item.text
                is TimelineItem.AssistantMessage -> item.text
                is TimelineItem.ToolCallBlock -> "${item.title} ${item.detail}"
                else -> ""
            }
            filePathRegex.findAll(text).forEach { match ->
                val path = match.groupValues[1].trim()
                if (path.isNotEmpty() && !path.startsWith("http")) {
                    referencedFiles.add(SecretRedactor.redact(path))
                }
            }
        }

        val cleanTitle = title.trim().ifEmpty { "Previous Chat" }
        val totalTurns = userTurns.size + assistantTurns.size

        val raw = buildString {
            appendLine("### Compressed Context Handoff")
            append("From **$cleanTitle** ($totalTurns turns")
            if (usage.size > 0L) {
                append(" · ${formatPillSummary(usage)}")
            }
            appendLine(")")
            val cleanFocus = focusHint?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanFocus != null) {
                appendLine("- **Focus:** ${SecretRedactor.redact(cleanFocus).take(160)}")
            }
            userTurns.firstOrNull()?.let { goal ->
                appendLine("- **Goal:** ${collapseSingleLine(goal, 180)}")
            }
            if (userTurns.size > 1) {
                val recentRequests = userTurns.drop(1).takeLast(2)
                recentRequests.forEach { req ->
                    appendLine("- **Follow-up:** ${collapseSingleLine(req, 150)}")
                }
            }
            val keyPoints = extractKeyAssistantPoints(assistantTurns)
            if (keyPoints.isNotEmpty()) {
                appendLine("- **Key outcomes:**")
                keyPoints.forEach { point ->
                    appendLine("  - $point")
                }
            }
            if (referencedFiles.isNotEmpty()) {
                val fileList = referencedFiles.take(6).joinToString(", ") { "`$it`" }
                appendLine("- **Files:** $fileList")
            }
            if (toolTitles.isNotEmpty() && referencedFiles.isEmpty()) {
                appendLine("- **Tools used:** ${toolTitles.joinToString(", ")}")
            }
        }.trim()

        return if (raw.length <= MAX_SUMMARY_CHARS) {
            raw
        } else {
            raw.take(MAX_SUMMARY_CHARS - 1).trimEnd() + "…"
        }
    }

    private fun extractKeyAssistantPoints(assistantTurns: List<String>): List<String> {
        if (assistantTurns.isEmpty()) return emptyList()
        val points = mutableListOf<String>()
        val recentTurns = assistantTurns.takeLast(3)
        for (turn in recentTurns) {
            val lines = turn.replace("\r\n", "\n").lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("```") }
            val bulletLines = lines.filter {
                it.startsWith("- ") || it.startsWith("* ") || it.matches(Regex("""^\d+\.\s+.*"""))
            }
            if (bulletLines.isNotEmpty()) {
                bulletLines.take(2).forEach { line ->
                    val cleaned = line.replace(Regex("""^(?:[-*]|\d+\.)\s+"""), "").trim()
                    if (cleaned.isNotEmpty()) {
                        points.add(collapseSingleLine(cleaned, 160))
                    }
                }
            } else {
                lines.firstOrNull()?.let { first ->
                    points.add(collapseSingleLine(first, 180))
                }
            }
            if (points.size >= 4) break
        }
        return points.distinct().take(4)
    }

    private fun collapseSingleLine(text: String, maxChars: Int): String {
        val collapsed = text.replace(Regex("""\s+"""), " ").trim()
        return if (collapsed.length <= maxChars) collapsed else collapsed.take(maxChars - 1).trimEnd() + "…"
    }
}
