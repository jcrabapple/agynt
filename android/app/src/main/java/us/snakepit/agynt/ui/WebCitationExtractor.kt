package us.snakepit.agynt.ui

import us.snakepit.agynt.acp.TimelineItem
import java.net.URI
import java.util.Locale

data class WebCitation(
    val url: String,
    val domain: String,
    val title: String,
) {
    fun displayLabel(maxTitleChars: Int = 28): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || cleanTitle.equals(domain, ignoreCase = true) || cleanTitle.equals(url, ignoreCase = true)) {
            return domain
        }
        val clipped = if (cleanTitle.length > maxTitleChars) {
            cleanTitle.take(maxTitleChars - 1).trimEnd() + "…"
        } else {
            cleanTitle
        }
        return "$domain · $clipped"
    }
}

data class ParsedWebCitation(
    val key: String,
    val citation: WebCitation,
)

internal var onToolCitationsExtractedForTest: ((List<TimelineItem.ToolCallBlock>) -> Unit)? = null
internal var onTurnCitationsMergedForTest: ((String) -> Unit)? = null

object WebCitationExtractor {
    private val MARKDOWN_LINK_REGEX = Regex("""\[([^\]\n]{1,120})]\((https?://[^\s)]+)\)""")
    private val NUMBERED_RESULT_REGEX = Regex(
        """(?m)^\s*\d+\.\s+([^\n]+)\n\s*URL:\s*(https?://\S+)""",
    )
    private val FETCH_HEADER_REGEX = Regex(
        """(?m)^Title:\s*([^\n]+)\nURL:\s*(https?://\S+)""",
    )
    private val JSON_URL_REGEX = Regex(""""url"\s*:\s*"(https?://[^"]+)"""")
    private val BARE_URL_REGEX = Regex("""https?://[^\s<>"')\]}]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun isWebResearchToolCall(item: TimelineItem.ToolCallBlock): Boolean {
        val titleLower = item.title.lowercase(Locale.US)
        val kindLower = item.kind.lowercase(Locale.US)
        return "web_search" in titleLower ||
            "web search" in titleLower ||
            "web_fetch" in titleLower ||
            "web fetch" in titleLower ||
            "web_search" in kindLower ||
            "web_fetch" in kindLower
    }

    fun formatWebToolTitle(rawTitle: String): String {
        val lower = rawTitle.trim().lowercase(Locale.US)
        return when {
            lower == "web_search" || lower.endsWith(":web_search") || lower.endsWith("__web_search") || lower.endsWith("/web_search") ->
                "Web Search"
            lower == "web_fetch" || lower.endsWith(":web_fetch") || lower.endsWith("__web_fetch") || lower.endsWith("/web_fetch") ->
                "Web Fetch"
            else -> rawTitle
        }
    }

    fun collectTurnWebToolsByAssistantId(
        items: List<TimelineItem>,
    ): Map<String, List<TimelineItem.ToolCallBlock>> {
        val result = HashMap<String, List<TimelineItem.ToolCallBlock>>()
        val currentTurnWebTools = mutableListOf<TimelineItem.ToolCallBlock>()
        for (item in items) {
            when (item) {
                is TimelineItem.UserMessage -> currentTurnWebTools.clear()
                is TimelineItem.ToolCallBlock -> {
                    if (isWebResearchToolCall(item)) {
                        currentTurnWebTools.add(item)
                    }
                }
                is TimelineItem.AssistantMessage -> {
                    result.putIfAbsent(
                        item.id,
                        if (currentTurnWebTools.isEmpty()) emptyList() else currentTurnWebTools.toList(),
                    )
                }
                else -> Unit
            }
        }
        return result
    }

    fun extractToolCitations(
        turnWebTools: List<TimelineItem.ToolCallBlock>,
    ): List<ParsedWebCitation> {
        onToolCitationsExtractedForTest?.invoke(turnWebTools)
        if (turnWebTools.isEmpty()) return emptyList()

        // LinkedHashMap preserves order; keep uncapped so markdown links with blank titles
        // can still upgrade titles from later tool outputs during merge.
        val byNormalizedUrl = LinkedHashMap<String, WebCitation>()

        fun registerTool(rawUrl: String, rawTitle: String = "") {
            val (cleanedUrl, domain) = parseUrlAndDomain(rawUrl) ?: return
            val key = normalizeUrlKey(cleanedUrl)
            val cleanTitle = normalizeTitle(rawTitle)
            val existing = byNormalizedUrl[key]
            if (existing == null) {
                byNormalizedUrl[key] = WebCitation(url = cleanedUrl, domain = domain, title = cleanTitle)
            } else if (existing.title.isBlank() && cleanTitle.isNotBlank()) {
                byNormalizedUrl[key] = existing.copy(title = cleanTitle)
            }
        }

        for (tool in turnWebTools) {
            val rawDetail = tool.detail
            if (rawDetail.isBlank()) continue
            val detail = if ("\\/" in rawDetail) rawDetail.replace("\\/", "/") else rawDetail

            NUMBERED_RESULT_REGEX.findAll(detail).forEach { match ->
                registerTool(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
            }
            FETCH_HEADER_REGEX.findAll(detail).forEach { match ->
                registerTool(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
            }
            JSON_URL_REGEX.findAll(detail).forEach { match ->
                registerTool(rawUrl = match.groupValues[1])
            }
            BARE_URL_REGEX.findAll(detail).forEach { match ->
                registerTool(rawUrl = match.value)
            }
        }

        return byNormalizedUrl.entries.map { (key, citation) ->
            ParsedWebCitation(key = key, citation = citation)
        }
    }

    fun mergeTurnCitations(
        assistantText: String,
        toolCitations: List<ParsedWebCitation>,
        maxCitations: Int = 8,
    ): List<WebCitation> {
        onTurnCitationsMergedForTest?.invoke(assistantText)
        if (maxCitations <= 0) return emptyList()

        val hasHttpUrl = assistantText.contains("http://") || assistantText.contains("https://")
        if (!hasHttpUrl) {
            return if (toolCitations.isEmpty()) {
                emptyList()
            } else {
                toolCitations.take(maxCitations).map { it.citation }
            }
        }

        // LinkedHashMap preserves order; we prefer entries with a descriptive title.
        val byNormalizedUrl = LinkedHashMap<String, WebCitation>()

        fun register(rawUrl: String, rawTitle: String = "") {
            val (cleanedUrl, domain) = parseUrlAndDomain(rawUrl) ?: return
            val key = normalizeUrlKey(cleanedUrl)
            val cleanTitle = normalizeTitle(rawTitle)
            val existing = byNormalizedUrl[key]
            if (existing == null) {
                if (byNormalizedUrl.size < maxCitations) {
                    byNormalizedUrl[key] = WebCitation(url = cleanedUrl, domain = domain, title = cleanTitle)
                }
            } else if (existing.title.isBlank() && cleanTitle.isNotBlank()) {
                byNormalizedUrl[key] = existing.copy(title = cleanTitle)
            }
        }

        // 1. Markdown links in the assistant reply (usually have the cleanest human titles).
        MARKDOWN_LINK_REGEX.findAll(assistantText).forEach { match ->
            register(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
        }

        // 2. Pre-extracted tool call citations.
        for (parsed in toolCitations) {
            val existing = byNormalizedUrl[parsed.key]
            if (existing == null) {
                if (byNormalizedUrl.size < maxCitations) {
                    byNormalizedUrl[parsed.key] = parsed.citation
                }
            } else if (existing.title.isBlank() && parsed.citation.title.isNotBlank()) {
                byNormalizedUrl[parsed.key] = existing.copy(title = parsed.citation.title)
            }
        }

        // 3. Bare URLs in the assistant reply as a final fallback.
        if (byNormalizedUrl.size < maxCitations) {
            for (match in BARE_URL_REGEX.findAll(assistantText)) {
                if (byNormalizedUrl.size >= maxCitations) break
                register(rawUrl = match.value)
            }
        }

        return byNormalizedUrl.values.toList()
    }

    fun extractTurnCitations(
        items: List<TimelineItem>,
        assistantMessageId: String,
        maxCitations: Int = 8,
    ): List<WebCitation> {
        val msgIndex = items.indexOfFirst { it is TimelineItem.AssistantMessage && it.id == assistantMessageId }
        if (msgIndex < 0) return emptyList()
        val assistantMsg = items[msgIndex] as TimelineItem.AssistantMessage

        // Collect web_search / web_fetch tool calls in this turn (since the preceding UserMessage).
        val turnWebTools = mutableListOf<TimelineItem.ToolCallBlock>()
        for (i in (msgIndex - 1) downTo 0) {
            val prev = items[i]
            if (prev is TimelineItem.UserMessage) break
            if (prev is TimelineItem.ToolCallBlock && isWebResearchToolCall(prev)) {
                turnWebTools.add(prev)
            }
        }
        if (turnWebTools.isEmpty()) return emptyList()
        turnWebTools.reverse()

        val toolCitations = extractToolCitations(turnWebTools)
        return mergeTurnCitations(
            assistantText = assistantMsg.text,
            toolCitations = toolCitations,
            maxCitations = maxCitations,
        )
    }

    private fun parseUrlAndDomain(raw: String): Pair<String, String>? {
        val trimmed = raw.trim().trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '"', '\'')
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
        return trimmed to host.removePrefix("www.")
    }

    private fun normalizeTitle(rawTitle: String): String {
        val trimmed = rawTitle.trim()
        return if (trimmed.isEmpty()) "" else trimmed.replace(WHITESPACE_REGEX, " ")
    }

    internal fun sanitizeUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '"', '\'')
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return trimmed
    }

    internal fun extractDomain(url: String): String? {
        val host = runCatching { URI(url).host?.lowercase(Locale.US) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return null
        return host.removePrefix("www.")
    }

    private fun normalizeUrlKey(url: String): String =
        url.trim().trimEnd('/').lowercase(Locale.US)
}
