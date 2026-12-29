package us.snakepit.agynt.data

/**
 * Pure-JVM helper for sanitizing user search input into safe SQLite FTS5/FTS4 queries,
 * counting term matches, and extracting readable snippets centered around matched terms.
 */
object FtsQuerySanitizer {
    private val tokenSplitRegex = Regex("""[^\p{L}\p{N}_]+""")
    private val whitespaceRegex = Regex("""\s+""")

    /**
     * Extracts normalized searchable tokens from a raw user query.
     * Strips FTS syntax punctuation so queries like `sqlite-migration` or `"unclosed` never crash SQLite.
     */
    fun extractTerms(rawQuery: String): List<String> {
        if (rawQuery.isBlank()) return emptyList()
        return rawQuery
            .trim()
            .split(tokenSplitRegex)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /**
     * Builds a safe prefix-matching FTS query compatible with both FTS5 and FTS4 (`unicode61`).
     * Lowercasing tokens also prevents uppercase FTS operators (`AND`, `OR`, `NOT`, `NEAR`) from
     * being interpreted as syntax keywords.
     */
    fun buildFtsMatchQuery(rawQuery: String): String {
        val terms = extractTerms(rawQuery)
        if (terms.isEmpty()) return ""
        return terms.joinToString(" ") { "$it*" }
    }

    /**
     * Counts non-overlapping case-insensitive occurrences of any query term in [text].
     */
    fun countOccurrences(text: String, terms: List<String>): Int {
        if (text.isBlank() || terms.isEmpty()) return 0
        val lower = text.lowercase()
        var total = 0
        for (term in terms) {
            if (term.isEmpty()) continue
            var startIndex = 0
            while (true) {
                val found = lower.indexOf(term, startIndex)
                if (found < 0) break
                total++
                startIndex = found + term.length
            }
        }
        return total
    }

    /**
     * Extracts a compact plain-text snippet centered around the first matching term.
     */
    fun extractSnippet(plainText: String, terms: List<String>, maxChars: Int = 140): String {
        val cleaned = plainText.replace(whitespaceRegex, " ").trim()
        if (cleaned.isEmpty()) return ""
        if (cleaned.length <= maxChars) return cleaned

        val lower = cleaned.lowercase()
        val firstMatchIdx = terms
            .mapNotNull { term -> lower.indexOf(term).takeIf { it >= 0 } }
            .minOrNull()

        if (firstMatchIdx == null) {
            return cleaned.take(maxChars - 1).trimEnd() + "…"
        }

        val leadContext = (maxChars / 3).coerceAtLeast(24)
        var start = (firstMatchIdx - leadContext).coerceAtLeast(0)
        if (start > 0) {
            val nextSpace = cleaned.indexOf(' ', start)
            if (nextSpace in (start + 1) until firstMatchIdx) {
                start = nextSpace + 1
            }
        }

        val available = maxChars - (if (start > 0) 1 else 0)
        var end = (start + available).coerceAtMost(cleaned.length)
        if (end < cleaned.length) {
            val prevSpace = cleaned.lastIndexOf(' ', end - 1)
            if (prevSpace > firstMatchIdx) {
                end = prevSpace
            }
        }

        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < cleaned.length) "…" else ""
        return prefix + cleaned.substring(start, end).trim() + suffix
    }
}
