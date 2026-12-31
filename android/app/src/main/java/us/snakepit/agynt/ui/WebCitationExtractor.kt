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

        // LinkedHashMap preserves order; we prefer entries with a descriptive title.
        val byNormalizedUrl = LinkedHashMap<String, WebCitation>()

        fun register(rawUrl: String, rawTitle: String = "") {
            val cleanedUrl = sanitizeUrl(rawUrl) ?: return
            val domain = extractDomain(cleanedUrl) ?: return
            val key = normalizeUrlKey(cleanedUrl)
            val cleanTitle = rawTitle.trim().replace(Regex("\\s+"), " ")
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
        MARKDOWN_LINK_REGEX.findAll(assistantMsg.text).forEach { match ->
            register(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
        }

        // 2. Tool call details (structured web_search / web_fetch output or JSON input/output).
        for (tool in turnWebTools) {
            val detail = tool.detail.replace("\\/", "/")
            if (detail.isBlank()) continue

            NUMBERED_RESULT_REGEX.findAll(detail).forEach { match ->
                register(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
            }
            FETCH_HEADER_REGEX.findAll(detail).forEach { match ->
                register(rawUrl = match.groupValues[2], rawTitle = match.groupValues[1])
            }
            JSON_URL_REGEX.findAll(detail).forEach { match ->
                register(rawUrl = match.groupValues[1])
            }
            BARE_URL_REGEX.findAll(detail).forEach { match ->
                register(rawUrl = match.value)
            }
        }

        // 3. Bare URLs in the assistant reply as a final fallback.
        BARE_URL_REGEX.findAll(assistantMsg.text).forEach { match ->
            register(rawUrl = match.value)
        }

        return byNormalizedUrl.values.toList()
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
