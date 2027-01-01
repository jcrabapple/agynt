package us.snakepit.agynt.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.data.WebSearchProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WebSearchConfig(
    val provider: WebSearchProvider = WebSearchProvider.DEFAULT_KEYLESS,
    val apiKey: String? = null,
    val searxngUrl: String = "",
)

data class WebSearchResultItem(
    val title: String,
    val url: String,
    val snippet: String,
)

data class WebSearchOutcome(
    val providerUsed: WebSearchProvider,
    val results: List<WebSearchResultItem>,
    val fallbackNote: String? = null,
)

data class WebFetchOutcome(
    val finalUrl: String,
    val title: String,
    val text: String,
    val truncated: Boolean,
)

/**
 * Pure-JVM implementation of built-in `web_search` and `web_fetch` phone tools.
 *
 * - `web_search` supports a keyless default provider (DuckDuckGo HTML + Instant Answer fallback)
 *   plus optional Brave, Tavily, Exa, and SearXNG adapters with automatic fallback to keyless on
 *   HTTP 429, 5xx, auth, or network errors.
 * - `web_fetch` enforces http/https scheme validation, SSRF IP blocking (including across
 *   redirects), binary content-type rejection, 2 MB download cap, 15s timeout, HTML cleanup,
 *   and 16,000-character truncation.
 */
class WebResearchEngine(
    private val httpClient: OkHttpClient = SharedClients.okHttp,
    private val configProvider: () -> WebSearchConfig = { WebSearchConfig() },
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    private val json: Json = SharedClients.json,
) {
    private val searchClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun fetchClientFor(pinnedHost: String, pinnedAddresses: List<InetAddress>): OkHttpClient =
        httpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (hostname.equals(pinnedHost, ignoreCase = true) && pinnedAddresses.isNotEmpty()) {
                            return pinnedAddresses
                        }
                        val resolved = dnsResolver(hostname)
                        validateResolvedAddresses(hostname, resolved)
                        return resolved
                    }
                },
            )
            .build()

    fun webSearch(query: String, maxResults: Int = DEFAULT_MAX_RESULTS): String {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            throw IllegalArgumentException("Search query cannot be blank.")
        }
        val limit = maxResults.coerceIn(1, MAX_SEARCH_RESULTS)
        val outcome = executeSearch(cleanQuery, limit, configProvider())
        return formatSearchOutcome(cleanQuery, outcome)
    }

    fun executeSearch(
        query: String,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        config: WebSearchConfig = configProvider(),
        allowFallback: Boolean = true,
    ): WebSearchOutcome {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            throw IllegalArgumentException("Search query cannot be blank.")
        }
        val limit = maxResults.coerceIn(1, MAX_SEARCH_RESULTS)

        if (config.provider == WebSearchProvider.DEFAULT_KEYLESS) {
            val results = searchKeyless(cleanQuery, limit)
            return WebSearchOutcome(providerUsed = WebSearchProvider.DEFAULT_KEYLESS, results = results)
        }

        val primaryFailureReason: String = try {
            val results = when (config.provider) {
                WebSearchProvider.BRAVE -> {
                    val key = config.apiKey?.trim().orEmpty()
                    if (key.isEmpty()) throw IllegalStateException("API key not configured")
                    searchBrave(cleanQuery, limit, key)
                }
                WebSearchProvider.TAVILY -> {
                    val key = config.apiKey?.trim().orEmpty()
                    if (key.isEmpty()) throw IllegalStateException("API key not configured")
                    searchTavily(cleanQuery, limit, key)
                }
                WebSearchProvider.EXA -> {
                    val key = config.apiKey?.trim().orEmpty()
                    if (key.isEmpty()) throw IllegalStateException("API key not configured")
                    searchExa(cleanQuery, limit, key)
                }
                WebSearchProvider.SEARXNG -> {
                    val baseUrl = config.searxngUrl.trim().trimEnd('/')
                    if (baseUrl.isEmpty()) throw IllegalStateException("SearXNG URL not configured")
                    validateHttpScheme(baseUrl)
                    searchSearxng(cleanQuery, limit, baseUrl)
                }
                WebSearchProvider.DEFAULT_KEYLESS -> searchKeyless(cleanQuery, limit)
            }
            return WebSearchOutcome(providerUsed = config.provider, results = results)
        } catch (t: Throwable) {
            if (!allowFallback) throw t
            t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
        }

        val fallbackResults = searchKeyless(cleanQuery, limit)
        val note = "${config.provider.label} failed ($primaryFailureReason); fell back to ${WebSearchProvider.DEFAULT_KEYLESS.label}."
        return WebSearchOutcome(
            providerUsed = WebSearchProvider.DEFAULT_KEYLESS,
            results = fallbackResults,
            fallbackNote = note,
        )
    }

    fun webFetch(url: String, maxChars: Int = MAX_FETCH_CHARS): String {
        val outcome = executeFetch(url, maxChars)
        return buildString {
            if (outcome.title.isNotBlank()) {
                appendLine("Title: ${outcome.title}")
            }
            appendLine("URL: ${outcome.finalUrl}")
            appendLine()
            append(outcome.text)
            if (outcome.truncated) {
                append("\n\n[Truncated at ${maxChars.coerceIn(MIN_FETCH_CHARS, MAX_FETCH_CHARS)} characters]")
            }
        }.trim()
    }

    fun executeFetch(url: String, maxChars: Int = MAX_FETCH_CHARS): WebFetchOutcome {
        val limitChars = maxChars.coerceIn(MIN_FETCH_CHARS, MAX_FETCH_CHARS)
        var currentUrl = url.trim()
        var hops = 0

        while (true) {
            val validated = validateFetchUrl(currentUrl)
            val client = fetchClientFor(validated.host, validated.addresses)
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html, application/xhtml+xml, text/plain, text/markdown, application/json;q=0.9, */*;q=0.1")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val location = resp.header("Location")?.trim()
                        ?: throw IOException("Redirect response (HTTP ${resp.code}) missing Location header.")
                    if (hops >= MAX_REDIRECTS) {
                        throw IOException("Too many redirects (max $MAX_REDIRECTS).")
                    }
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    hops++
                    return@use
                }

                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} fetching $currentUrl")
                }

                val contentType = resp.header("Content-Type").orEmpty()
                if (isBinaryContentType(contentType)) {
                    throw IllegalArgumentException("Rejected binary content type: ${contentType.substringBefore(';').trim()}")
                }

                val declaredLength = resp.header("Content-Length")?.trim()?.toLongOrNull()
                if (declaredLength != null && declaredLength > MAX_DOWNLOAD_BYTES) {
                    throw IllegalArgumentException("Response exceeds 2 MB download limit ($declaredLength bytes).")
                }

                val rawBytes = readBoundedBytes(resp.body.byteStream(), MAX_DOWNLOAD_BYTES)
                if (contentType.isBlank() && looksBinary(rawBytes)) {
                    throw IllegalArgumentException("Rejected binary response payload.")
                }

                val charset = parseCharset(contentType) ?: Charsets.UTF_8
                val rawText = String(rawBytes, charset)
                val lowerCt = contentType.lowercase(Locale.US)
                val isHtml = lowerCt.contains("text/html") ||
                    lowerCt.contains("application/xhtml+xml") ||
                    (lowerCt.isBlank() && rawText.trimStart().startsWith("<"))

                val (title, extracted) = if (isHtml) {
                    extractReadableHtml(rawText)
                } else {
                    "" to normalizeWhitespace(rawText)
                }

                val truncated = extracted.length > limitChars
                val boundedText = if (truncated) extracted.take(limitChars).trimEnd() else extracted
                return WebFetchOutcome(
                    finalUrl = currentUrl,
                    title = title,
                    text = boundedText,
                    truncated = truncated,
                )
            }
        }
    }

    private fun searchBrave(query: String, maxResults: Int, apiKey: String): List<WebSearchResultItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://api.search.brave.com/res/v1/web/search?q=$encoded&count=$maxResults")
            .header("Accept", "application/json")
            .header("X-Subscription-Token", apiKey)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val body = executeJsonRequest(req, "Brave")
        val root = json.parseToJsonElement(body).jsonObject
        val results = root["web"]?.jsonObject?.get("results")?.jsonArray ?: JsonArray(emptyList())
        return results.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val title = decodeHtmlEntities(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()).trim()
            val snippet = decodeHtmlEntities(obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()).trim()
            if (url.isBlank()) null else WebSearchResultItem(title = title.ifBlank { url }, url = url, snippet = snippet)
        }.take(maxResults)
    }

    private fun searchTavily(query: String, maxResults: Int, apiKey: String): List<WebSearchResultItem> {
        val payload = buildJsonObject {
            put("api_key", apiKey)
            put("query", query)
            put("max_results", maxResults)
            put("search_depth", "basic")
        }.toString()
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = executeJsonRequest(req, "Tavily")
        val root = json.parseToJsonElement(body).jsonObject
        val results = root["results"]?.jsonArray ?: JsonArray(emptyList())
        return results.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val snippet = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (url.isBlank()) null else WebSearchResultItem(title = title.ifBlank { url }, url = url, snippet = snippet)
        }.take(maxResults)
    }

    private fun searchExa(query: String, maxResults: Int, apiKey: String): List<WebSearchResultItem> {
        val payload = buildJsonObject {
            put("query", query)
            put("numResults", maxResults)
            put(
                "contents",
                buildJsonObject {
                    put("highlights", buildJsonObject { put("numSentences", 2) })
                },
            )
        }.toString()
        val req = Request.Builder()
            .url("https://api.exa.ai/search")
            .header("Accept", "application/json")
            .header("x-api-key", apiKey)
            .header("User-Agent", USER_AGENT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = executeJsonRequest(req, "Exa")
        val root = json.parseToJsonElement(body).jsonObject
        val results = root["results"]?.jsonArray ?: JsonArray(emptyList())
        return results.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val highlight = (obj["highlights"] as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val snippet = highlight
                .ifBlank { obj["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }
                .ifBlank { obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(320) }
            if (url.isBlank()) null else WebSearchResultItem(title = title.ifBlank { url }, url = url, snippet = snippet)
        }.take(maxResults)
    }

    private fun searchSearxng(query: String, maxResults: Int, baseUrl: String): List<WebSearchResultItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val endpoint = if (baseUrl.endsWith("/search")) {
            "$baseUrl?q=$encoded&format=json"
        } else {
            "$baseUrl/search?q=$encoded&format=json"
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val body = executeJsonRequest(req, "SearXNG")
        val root = json.parseToJsonElement(body).jsonObject
        val results = root["results"]?.jsonArray ?: JsonArray(emptyList())
        return results.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val snippet = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (url.isBlank()) null else WebSearchResultItem(title = title.ifBlank { url }, url = url, snippet = snippet)
        }.take(maxResults)
    }

    private fun searchKeyless(query: String, maxResults: Int): List<WebSearchResultItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val htmlReq = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$encoded")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        val htmlResults = runCatching {
            searchClient.newCall(htmlReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}")
                }
                val html = resp.body.string()
                parseDuckDuckGoHtml(html, maxResults)
            }
        }.getOrDefault(emptyList())

        if (htmlResults.isNotEmpty()) return htmlResults

        // Fallback to DuckDuckGo Instant Answer JSON API
        val apiReq = Request.Builder()
            .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            searchClient.newCall(apiReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val raw = resp.body.string()
                parseDuckDuckGoInstantAnswer(raw, maxResults)
            }
        }.getOrDefault(emptyList())
    }

    private fun executeJsonRequest(req: Request, providerName: String): String {
        searchClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            return resp.body.string().takeIf { it.isNotBlank() }
                ?: throw IOException("Empty response from $providerName")
        }
    }

    internal data class ValidatedUrl(
        val uri: URI,
        val host: String,
        val addresses: List<InetAddress>,
    )

    internal fun validateFetchUrl(rawUrl: String): ValidatedUrl {
        val uri = validateHttpScheme(rawUrl)
        val host = uri.host?.trim()?.lowercase(Locale.US)?.trim('[', ']')
            ?: throw SecurityException("Rejected URL: missing host.")
        if (host.isBlank()) {
            throw SecurityException("Rejected URL: missing host.")
        }
        if (isBlockedHostname(host)) {
            throw SecurityException("Blocked private or local host: $host")
        }
        val addresses = try {
            dnsResolver(host)
        } catch (t: Throwable) {
            throw IOException("Could not resolve host '$host': ${t.message ?: t::class.java.simpleName}")
        }
        if (addresses.isEmpty()) {
            throw IOException("Could not resolve host '$host'.")
        }
        validateResolvedAddresses(host, addresses)
        return ValidatedUrl(uri = uri, host = host, addresses = addresses)
    }

    companion object {
        const val DEFAULT_MAX_RESULTS = 5
        const val MAX_SEARCH_RESULTS = 10
        const val MIN_FETCH_CHARS = 500
        const val MAX_FETCH_CHARS = 16_000
        const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024 // 2 MB
        const val REQUEST_TIMEOUT_SECONDS = 15L
        const val MAX_REDIRECTS = 5

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val TITLE_REGEX = Regex("(?is)<title[^>]*>(.*?)</title>")
        private val COMMENT_REGEX = Regex("(?s)<!--.*?-->")
        private val SCRIPT_STYLE_REGEX = Regex(
            "(?is)<(script|style|noscript|svg|iframe|object|embed|template)\\b[^>]*>.*?</\\1>",
        )
        private val CHROME_BLOCK_REGEX = Regex(
            "(?is)<(nav|header|footer|aside|form)\\b[^>]*>.*?</\\1>",
        )
        private val BLOCK_BREAK_REGEX = Regex(
            "(?i)</?(p|div|section|article|main|h[1-6]|li|ul|ol|tr|table|blockquote|pre|hr|br)\\b[^>]*>",
        )
        private val TAG_REGEX = Regex("(?s)<[^>]+>")
        private val HORIZONTAL_WHITESPACE_REGEX = Regex("[ \\t\\u00A0]+")
        private val EXCESS_NEWLINES_REGEX = Regex("\n{3,}")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val MAX_ENTITY_SCAN_LEN = 32

        private val DDG_LINK_REGEX = Regex(
            """(?is)<a\b[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
        )
        private val DDG_SNIPPET_REGEX = Regex(
            """(?is)<(?:a|div|span)\b[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div|span)>""",
        )

        fun validateHttpScheme(rawUrl: String): URI {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                throw SecurityException("Rejected URL: empty URL.")
            }
            val uri = runCatching { URI(trimmed) }.getOrElse {
                throw SecurityException("Invalid URL syntax: $trimmed")
            }
            val scheme = uri.scheme?.lowercase(Locale.US)
            if (scheme != "http" && scheme != "https") {
                throw SecurityException("Rejected URL scheme '${scheme ?: "none"}': only http:// and https:// are allowed.")
            }
            return uri
        }

        fun isBlockedHostname(host: String): Boolean {
            val h = host.trim().lowercase(Locale.US).trimEnd('.')
            return h == "localhost" ||
                h.endsWith(".localhost") ||
                h.endsWith(".local") ||
                h.endsWith(".internal") ||
                h == "metadata.google.internal"
        }

        fun validateResolvedAddresses(host: String, addresses: List<InetAddress>) {
            for (addr in addresses) {
                if (isBlockedAddress(addr)) {
                    throw SecurityException(
                        "Blocked SSRF target '$host' resolving to restricted address ${addr.hostAddress}.",
                    )
                }
            }
        }

        fun isBlockedAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return true
            }
            val bytes = addr.address
            if (addr is Inet4Address || bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // 0.0.0.0/8 ("this network")
                if (b0 == 0) return true
                // 10.0.0.0/8
                if (b0 == 10) return true
                // 100.64.0.0/10 (CGNAT / shared address space)
                if (b0 == 100 && (b1 and 0xC0) == 64) return true
                // 127.0.0.0/8 (loopback)
                if (b0 == 127) return true
                // 169.254.0.0/16 (link-local / cloud metadata)
                if (b0 == 169 && b1 == 254) return true
                // 172.16.0.0/12
                if (b0 == 172 && b1 in 16..31) return true
                // 192.168.0.0/16
                if (b0 == 192 && b1 == 168) return true
                // 240.0.0.0/4 (reserved / broadcast)
                if (b0 >= 240) return true
            } else if (addr is Inet6Address || bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // fc00::/7 (Unique Local Address)
                if ((b0 and 0xFE) == 0xFC) return true
                // fe80::/10 (Link-local)
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
                // IPv4-mapped IPv6 ::ffff:0:0/96
                val isV4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                if (isV4Mapped) {
                    val v4 = InetAddress.getByAddress(bytes.copyOfRange(12, 16))
                    return isBlockedAddress(v4)
                }
            }
            return false
        }

        fun isBinaryContentType(contentType: String): Boolean {
            val mime = contentType.substringBefore(';').trim().lowercase(Locale.US)
            if (mime.isEmpty()) return false
            if (mime.startsWith("text/")) return false
            if (mime in setOf(
                    "application/json",
                    "application/ld+json",
                    "application/xml",
                    "application/xhtml+xml",
                    "application/rss+xml",
                    "application/atom+xml",
                    "application/javascript",
                    "application/x-javascript",
                ) || mime.endsWith("+json") || mime.endsWith("+xml")
            ) {
                return false
            }
            return true
        }

        fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val remaining = maxBytes - total
                if (remaining <= 0) break
                val read = stream.read(buf, 0, minOf(buf.size, remaining))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            return out.toByteArray()
        }

        private fun looksBinary(bytes: ByteArray): Boolean {
            val sampleLen = minOf(bytes.size, 1024)
            if (sampleLen == 0) return false
            var suspicious = 0
            for (i in 0 until sampleLen) {
                val b = bytes[i].toInt() and 0xFF
                if (b == 0) return true
                if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) suspicious++
            }
            return suspicious.toFloat() / sampleLen > 0.15f
        }

        private fun parseCharset(contentType: String): Charset? {
            val match = Regex("(?i)charset=([A-Za-z0-9._-]+)").find(contentType) ?: return null
            return runCatching { Charset.forName(match.groupValues[1]) }.getOrNull()
        }

        fun extractReadableHtml(html: String): Pair<String, String> {
            val title = TITLE_REGEX.find(html)?.groupValues?.get(1)
                ?.let { stripTagsAndDecode(it) }
                ?.replace(WHITESPACE_REGEX, " ")
                ?.trim()
                .orEmpty()

            val noCommentsOrScripts = SCRIPT_STYLE_REGEX.replace(COMMENT_REGEX.replace(html, " "), " ")
            val withoutChrome = CHROME_BLOCK_REGEX.replace(noCommentsOrScripts, "\n")

            val cleanedPreferred = htmlFragmentToText(withoutChrome)
            if (cleanedPreferred.length >= 120) {
                return title to cleanedPreferred
            }
            val cleanedFallback = htmlFragmentToText(noCommentsOrScripts)
            val bestText = if (cleanedPreferred.length * 4 >= cleanedFallback.length) {
                cleanedPreferred
            } else {
                cleanedFallback
            }
            return title to bestText
        }

        private fun htmlFragmentToText(fragment: String): String {
            val withBreaks = BLOCK_BREAK_REGEX.replace(fragment, "\n")
            val stripped = TAG_REGEX.replace(withBreaks, " ")
            val decoded = decodeHtmlEntities(stripped)
            return normalizeWhitespace(decoded)
        }

        private fun stripTagsAndDecode(raw: String): String =
            decodeHtmlEntities(TAG_REGEX.replace(raw, " "))

        fun normalizeWhitespace(text: String): String =
            text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .lines()
                .map { it.replace(HORIZONTAL_WHITESPACE_REGEX, " ").trim() }
                .joinToString("\n")
                .replace(EXCESS_NEWLINES_REGEX, "\n\n")
                .trim()

        fun decodeHtmlEntities(input: String): String {
            if (!input.contains('&')) return input
            val len = input.length
            val out = StringBuilder(len)
            var i = 0
            while (i < len) {
                val amp = input.indexOf('&', i)
                if (amp < 0) {
                    out.append(input, i, len)
                    break
                }
                if (amp > i) {
                    out.append(input, i, amp)
                }
                val start = amp + 1
                val semi = findEntityEnd(input, start, len)
                if (semi > start) {
                    val named = decodeNamedEntity(input, start, semi)
                    if (named != null) {
                        out.append(named)
                        i = semi + 1
                        continue
                    }
                    val codePoint = decodeNumericEntity(input, start, semi)
                    if (codePoint >= 0) {
                        out.appendCodePoint(codePoint)
                        i = semi + 1
                        continue
                    }
                }
                out.append('&')
                i = start
            }
            return out.toString()
        }

        private fun findEntityEnd(input: String, start: Int, len: Int): Int {
            val limit = minOf(len, start + MAX_ENTITY_SCAN_LEN)
            var j = start
            while (j < limit) {
                val c = input[j]
                if (c == ';') return j
                val validChar = (c in '0'..'9') ||
                    (c in 'a'..'z') ||
                    (c in 'A'..'Z') ||
                    (c == '#' && j == start)
                if (!validChar) return -1
                j++
            }
            return -1
        }

        private fun decodeNamedEntity(input: String, start: Int, end: Int): String? {
            return when (end - start) {
                2 -> when {
                    input.regionMatches(start, "lt", 0, 2) -> "<"
                    input.regionMatches(start, "gt", 0, 2) -> ">"
                    else -> null
                }
                3 -> if (input.regionMatches(start, "amp", 0, 3)) "&" else null
                4 -> when {
                    input.regionMatches(start, "nbsp", 0, 4) -> " "
                    input.regionMatches(start, "quot", 0, 4) -> "\""
                    input.regionMatches(start, "apos", 0, 4) -> "'"
                    else -> null
                }
                5 -> when {
                    input.regionMatches(start, "mdash", 0, 5) -> "—"
                    input.regionMatches(start, "ndash", 0, 5) -> "–"
                    input.regionMatches(start, "lsquo", 0, 5) -> "‘"
                    input.regionMatches(start, "rsquo", 0, 5) -> "’"
                    input.regionMatches(start, "ldquo", 0, 5) -> "“"
                    input.regionMatches(start, "rdquo", 0, 5) -> "”"
                    else -> null
                }
                6 -> if (input.regionMatches(start, "hellip", 0, 6)) "…" else null
                else -> null
            }
        }

        private fun decodeNumericEntity(input: String, start: Int, end: Int): Int {
            if (start >= end || input[start] != '#') return -1
            var pos = start + 1
            if (pos >= end) return -1
            val isHex = input[pos] == 'x' || input[pos] == 'X'
            if (isHex) {
                pos++
                if (pos >= end) return -1
            }
            val radix = if (isHex) 16 else 10
            var codePoint = 0
            while (pos < end) {
                val c = input[pos]
                val digit = when {
                    c in '0'..'9' -> c - '0'
                    isHex && c in 'a'..'f' -> c - 'a' + 10
                    isHex && c in 'A'..'F' -> c - 'A' + 10
                    else -> return -1
                }
                codePoint = codePoint * radix + digit
                if (codePoint > Character.MAX_CODE_POINT) return -1
                pos++
            }
            return if (Character.isValidCodePoint(codePoint)) codePoint else -1
        }

        internal fun parseDuckDuckGoHtml(html: String, maxResults: Int): List<WebSearchResultItem> {
            val links = DDG_LINK_REGEX.findAll(html).toList()
            if (links.isEmpty()) return emptyList()
            val snippets = DDG_SNIPPET_REGEX.findAll(html).map {
                normalizeWhitespace(stripTagsAndDecode(it.groupValues[1]))
            }.toList()

            val results = mutableListOf<WebSearchResultItem>()
            for ((index, match) in links.withIndex()) {
                val rawHref = decodeHtmlEntities(match.groupValues[1]).trim()
                val resolvedUrl = unwrapDuckDuckGoRedirect(rawHref)
                if (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://")) continue
                val title = normalizeWhitespace(stripTagsAndDecode(match.groupValues[2]))
                val snippet = snippets.getOrNull(index).orEmpty()
                results.add(
                    WebSearchResultItem(
                        title = title.ifBlank { resolvedUrl },
                        url = resolvedUrl,
                        snippet = snippet,
                    ),
                )
                if (results.size >= maxResults) break
            }
            return results
        }

        private fun unwrapDuckDuckGoRedirect(href: String): String {
            val normalized = if (href.startsWith("//")) "https:$href" else href
            val uddgMatch = Regex("[?&]uddg=([^&]+)").find(normalized) ?: return normalized
            return runCatching {
                URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8")
            }.getOrDefault(normalized)
        }

        internal fun parseDuckDuckGoInstantAnswer(
            rawJson: String,
            maxResults: Int,
            json: Json = SharedClients.json,
        ): List<WebSearchResultItem> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return emptyList()
            val out = mutableListOf<WebSearchResultItem>()
            val abstractUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val abstractText = root["AbstractText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val heading = root["Heading"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (abstractUrl.isNotBlank() && abstractText.isNotBlank()) {
                out.add(
                    WebSearchResultItem(
                        title = heading.ifBlank { abstractUrl },
                        url = abstractUrl,
                        snippet = abstractText,
                    ),
                )
            }
            fun collectTopics(arr: JsonArray?) {
                if (arr == null) return
                for (elem in arr) {
                    if (out.size >= maxResults) return
                    val obj = elem as? JsonObject ?: continue
                    val nested = obj["Topics"] as? JsonArray
                    if (nested != null) {
                        collectTopics(nested)
                        continue
                    }
                    val firstUrl = obj["FirstURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val text = obj["Text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (firstUrl.startsWith("http://") || firstUrl.startsWith("https://")) {
                        val title = text.substringBefore(" - ").ifBlank { firstUrl }
                        out.add(WebSearchResultItem(title = title, url = firstUrl, snippet = text))
                    }
                }
            }
            collectTopics(root["RelatedTopics"] as? JsonArray)
            return out.take(maxResults)
        }

        fun formatSearchOutcome(query: String, outcome: WebSearchOutcome): String = buildString {
            appendLine("Provider: ${outcome.providerUsed.label}")
            appendLine("Query: $query")
            if (!outcome.fallbackNote.isNullOrBlank()) {
                appendLine("Note: ${outcome.fallbackNote}")
            }
            appendLine()
            if (outcome.results.isEmpty()) {
                append("No search results found.")
            } else {
                outcome.results.forEachIndexed { idx, item ->
                    appendLine("${idx + 1}. ${item.title}")
                    appendLine("   URL: ${item.url}")
                    if (item.snippet.isNotBlank()) {
                        appendLine("   Snippet: ${item.snippet}")
                    }
                    if (idx < outcome.results.lastIndex) appendLine()
                }
            }
        }.trim()
    }
}
