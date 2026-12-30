package us.snakepit.agynt.backup

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.xml.sax.InputSource
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lightweight WebDAV sync client built on OkHttp supporting MKCOL, PROPFIND, PUT, and GET.
 */
class WebDavClient(
    private val httpClient: OkHttpClient = SharedClients.okHttp.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val allowInsecureHttpForTest: Boolean = false,
) {
    private fun validateBaseUrl(rawUrl: String): HttpUrl {
        val parsed = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid WebDAV server URL.")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw SecurityException("Credentials in WebDAV URL are not allowed.")
        }
        if (parsed.query != null || parsed.fragment != null) {
            throw IllegalArgumentException("WebDAV server URL must not contain query parameters or fragments.")
        }
        if (!allowInsecureHttpForTest) {
            if (!parsed.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("WebDAV server URL must use HTTPS.")
            }
            val host = parsed.host.lowercase()
            if (host == "localhost" || host == "::1") {
                throw SecurityException("Loopback WebDAV hosts are not allowed.")
            }
            val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
            for (addr in resolved) {
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress) {
                    throw SecurityException("Disallowed WebDAV target address.")
                }
            }
        }
        return parsed
    }

    fun testConnection(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String,
    ): Result<Unit> = runCatching {
        val collectionUrl = buildCollectionUrl(validateBaseUrl(serverUrl), remotePath)
        ensureCollection(serverUrl, remotePath, username, password)
        val req = Request.Builder()
            .url(collectionUrl)
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            .header("Depth", "0")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful && resp.code != 207) {
                throw IOException("WebDAV connection check failed (HTTP ${resp.code}).")
            }
        }
    }

    fun ensureCollection(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String,
    ) {
        val base = validateBaseUrl(serverUrl)
        val segments = remotePath.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return

        val auth = Credentials.basic(username, password, Charsets.UTF_8)
        var current = base.newBuilder()
        for (segment in segments) {
            current = current.addPathSegment(segment)
            val targetUrl = current.build().newBuilder().addPathSegment("").build()
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", auth)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                // 201 Created, 200/204 OK, 405 Method Not Allowed (already exists)
                val ok = resp.code in listOf(200, 201, 204, 405)
                if (!ok) {
                    if (resp.code == 401 || resp.code == 403) {
                        throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
                    }
                    throw IOException("WebDAV MKCOL failed for ${SecretRedactor.redact(targetUrl.toString())} (HTTP ${resp.code}).")
                }
            }
        }
    }

    fun listBackups(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String,
    ): List<RemoteBackupEntry> {
        val collectionUrl = buildCollectionUrl(validateBaseUrl(serverUrl), remotePath)
        val req = Request.Builder()
            .url(collectionUrl)
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 404) return emptyList()
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful && resp.code != 207) {
                throw IOException("WebDAV PROPFIND failed (HTTP ${resp.code}).")
            }
            val xml = readBoundedString(resp.body, MAX_PROPFIND_BYTES)
            return parsePropfindXml(xml)
                .filter { it.name.endsWith(BACKUP_EXTENSION, ignoreCase = true) }
                .sortedByDescending { it.lastModifiedMs }
        }
    }

    fun uploadBackup(
        serverUrl: String,
        remotePath: String,
        fileName: String,
        data: ByteArray,
        username: String,
        password: String,
    ): RemoteBackupEntry {
        val base = validateBaseUrl(serverUrl)
        ensureCollection(serverUrl, remotePath, username, password)
        val safeName = sanitizeFileName(fileName)
        val targetUrl = "${buildCollectionUrl(base, remotePath)}${encodeSegment(safeName)}"
        val req = Request.Builder()
            .url(targetUrl)
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            .put(data.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("WebDAV upload failed (HTTP ${resp.code}).")
            }
        }
        return RemoteBackupEntry(
            name = safeName,
            href = targetUrl,
            sizeBytes = data.size.toLong(),
            lastModifiedMs = System.currentTimeMillis(),
        )
    }

    fun downloadBackup(
        serverUrl: String,
        remotePath: String,
        fileName: String,
        username: String,
        password: String,
        maxBytes: Long = MAX_DOWNLOAD_BYTES,
    ): ByteArray {
        val safeName = sanitizeFileName(fileName)
        val targetUrl = "${buildCollectionUrl(validateBaseUrl(serverUrl), remotePath)}${encodeSegment(safeName)}"
        val req = Request.Builder()
            .url(targetUrl)
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("WebDAV download failed (HTTP ${resp.code}).")
            }
            val body = resp.body
            val contentLength = body.contentLength()
            if (contentLength > maxBytes) {
                throw BackupValidationException("Remote backup exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MiB).")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw BackupValidationException("Remote backup exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MiB).")
                    }
                    out.write(buf, 0, read)
                }
            }
            return out.toByteArray()
        }
    }

    internal fun parsePropfindXml(xml: String): List<RemoteBackupEntry> {
        if (xml.isBlank()) return emptyList()
        val entries = mutableListOf<RemoteBackupEntry>()
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val responses = doc.getElementsByTagNameNS("*", "response")
        for (i in 0 until responses.length) {
            val respEl = responses.item(i) as? Element ?: continue
            val isCollection = respEl.getElementsByTagNameNS("*", "collection").length > 0
            if (isCollection) continue
            val href = firstChildText(respEl, "href").trim()
            if (href.isBlank() || href.endsWith("/")) continue
            val rawName = href.trimEnd('/').substringAfterLast('/')
            val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (decodedName.isBlank()) continue
            val sizeBytes = firstChildText(respEl, "getcontentlength").trim().toLongOrNull() ?: 0L
            val lastModRaw = firstChildText(respEl, "getlastmodified").trim()
                .ifBlank { firstChildText(respEl, "creationdate").trim() }
            val lastModifiedMs = if (lastModRaw.isNotBlank()) parseHttpOrIsoDate(lastModRaw) else 0L
            entries.add(
                RemoteBackupEntry(
                    name = decodedName,
                    href = href,
                    sizeBytes = sizeBytes,
                    lastModifiedMs = lastModifiedMs,
                ),
            )
        }
        return entries
    }

    private fun firstChildText(parent: Element, localName: String): String {
        val nodes = parent.getElementsByTagNameNS("*", localName)
        if (nodes.length == 0) return ""
        return nodes.item(0)?.textContent.orEmpty()
    }

    private fun readBoundedString(body: okhttp3.ResponseBody, maxBytes: Long): String {
        if (body.contentLength() > maxBytes) {
            throw IOException("WebDAV response exceeds maximum size limit.")
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("WebDAV response exceeds maximum size limit.")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val BACKUP_EXTENSION = ".agyntbak"
        const val MAX_DOWNLOAD_BYTES = 100L * 1024 * 1024
        const val MAX_PROPFIND_BYTES = 2L * 1024 * 1024
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:creationdate/>
  </d:prop>
</d:propfind>"""

        fun normalizeBaseUrl(rawUrl: String): String {
            val parsed = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw IllegalArgumentException("WebDAV server URL must be a valid https:// URL.")
            return parsed.toString().trimEnd('/')
        }

        fun buildCollectionUrl(base: HttpUrl, remotePath: String): String {
            val cleanBase = base.toString().trimEnd('/')
            val segments = remotePath.trim('/').split('/').filter { it.isNotBlank() }
            if (segments.isEmpty()) return "$cleanBase/"
            val encodedPath = segments.joinToString("/") { encodeSegment(it) }
            return "$cleanBase/$encodedPath/"
        }

        fun buildCollectionUrl(serverUrl: String, remotePath: String): String {
            val base = normalizeBaseUrl(serverUrl).toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid WebDAV URL.")
            return buildCollectionUrl(base, remotePath)
        }

        private fun encodeSegment(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

        private fun sanitizeFileName(name: String): String {
            val cleaned = name.trim()
            require(cleaned.isNotEmpty() && !cleaned.contains('/') && !cleaned.contains('\\') && cleaned != "." && cleaned != "..") {
                "Invalid remote backup filename: $name"
            }
            return cleaned
        }

        private fun parseHttpOrIsoDate(raw: String): Long {
            runCatching {
                return ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }
            runCatching {
                return Instant.parse(raw).toEpochMilli()
            }
            return 0L
        }
    }
}
