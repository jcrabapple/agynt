package us.snakepit.agynt.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import us.snakepit.agynt.acp.TimelineItem

/**
 * Pure-JVM helpers for in-chat Find matching, step navigation, messageSeq-to-entry lookup,
 * and highlight span construction.
 */
object ChatFindEngine {

    fun extractSearchableText(entry: ChatDisplayEntry): String = when (entry) {
        is ChatDisplayEntry.Single -> extractItemText(entry.item)
        is ChatDisplayEntry.ToolGroup -> entry.tools.joinToString("\n") { extractItemText(it) }
        is ChatDisplayEntry.OrchestrationBatchGroup -> entry.cards.joinToString("\n") { extractItemText(it) }
    }

    fun extractItemText(item: TimelineItem): String = when (item) {
        is TimelineItem.UserMessage -> item.text
        is TimelineItem.AssistantMessage -> item.text
        is TimelineItem.ThoughtBlock -> item.text
        is TimelineItem.ToolCallBlock -> listOf(item.title, item.status, item.detail)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        is TimelineItem.SystemNotice -> item.message
        is TimelineItem.HandoffCard -> listOf(item.hostLabel, item.workspacePath, item.promptPreview)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    /**
     * Returns the list of display-entry indices matching [query] (case-insensitive substring).
     */
    fun findMatchingEntryIndices(
        entries: List<ChatDisplayEntry>,
        query: String,
    ): List<Int> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        entries.forEachIndexed { idx, entry ->
            if (extractSearchableText(entry).contains(needle, ignoreCase = true)) {
                out.add(idx)
            }
        }
        return out
    }

    /**
     * Steps forward or backward through match indices with wrap-around.
     */
    fun stepMatchIndex(currentIndex: Int, totalMatches: Int, forward: Boolean): Int {
        if (totalMatches <= 0) return -1
        val safeCurrent = if (currentIndex in 0 until totalMatches) currentIndex else 0
        return if (forward) {
            (safeCurrent + 1) % totalMatches
        } else {
            (safeCurrent - 1 + totalMatches) % totalMatches
        }
    }

    /**
     * Maps a 1-based persisted `messages.seq` from SQLite FTS search to the corresponding
     * index in [entries] (accounting for grouped read-tool runs).
     */
    fun findEntryIndexForMessageSeq(
        items: List<TimelineItem>,
        entries: List<ChatDisplayEntry>,
        messageSeq: Int,
    ): Int? {
        val itemIdx = messageSeq - 1
        if (itemIdx !in items.indices) return null
        val targetId = items[itemIdx].id
        val index = entries.indexOfFirst { entry ->
            when (entry) {
                is ChatDisplayEntry.Single -> entry.item.id == targetId
                is ChatDisplayEntry.ToolGroup -> entry.tools.any { it.id == targetId }
                is ChatDisplayEntry.OrchestrationBatchGroup -> entry.cards.any { it.id == targetId }
            }
        }
        return index.takeIf { it >= 0 }
    }

    /**
     * Builds an [AnnotatedString] highlighting all case-insensitive occurrences of [terms].
     */
    fun buildHighlightedText(
        text: String,
        terms: List<String>,
        highlightInk: Color,
        highlightBg: Color,
    ): AnnotatedString {
        val cleanTerms = terms.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (text.isEmpty() || cleanTerms.isEmpty()) return AnnotatedString(text)

        val lower = text.lowercase()
        val ranges = mutableListOf<IntRange>()
        for (term in cleanTerms) {
            val needle = term.lowercase()
            var start = 0
            while (true) {
                val found = lower.indexOf(needle, start)
                if (found < 0) break
                ranges.add(found until (found + needle.length))
                start = found + needle.length
            }
        }
        if (ranges.isEmpty()) return AnnotatedString(text)

        // Merge overlapping ranges
        val sorted = ranges.sortedBy { it.first }
        val merged = mutableListOf<IntRange>()
        for (r in sorted) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
            } else {
                merged.add(r)
            }
        }

        val highlightStyle = SpanStyle(
            color = highlightInk,
            background = highlightBg,
            fontWeight = FontWeight.Medium,
        )
        return buildAnnotatedString {
            append(text)
            for (r in merged) {
                addStyle(highlightStyle, r.first, r.last + 1)
            }
        }
    }
}
