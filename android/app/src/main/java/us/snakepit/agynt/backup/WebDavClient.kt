package us.snakepit.agynt.backup

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.URI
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
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    fun testConnection(
        serverUrl: String,
        remotePath: String,
        username: String,
        password: String,
    ): Result<Unit> = runCatching {
        val collectionUrl = buildCollectionUrl(serverUrl, remotePath)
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
        val base = normalizeBaseUrl(serverUrl)
        val segments = remotePath.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return

        val auth = Credentials.basic(username, password, Charsets.UTF_8)
        var current = base
        for (segment in segments) {
            current = "$current/${encodeSegment(segment)}"
            val req = Request.Builder()
                .url("$current/")
                .header("Authorization", auth)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                // 201 Created, 200/204 OK, 405 Method Not Allowed (already exists), 301/302/409 (exists on some servers)
                val ok = resp.code in listOf(200, 201, 204, 301, 302, 405)
                if (!ok) {
                    if (resp.code == 401 || resp.code == 403) {
                        throw IOException("WebDAV authentication failed (HTTP ${resp.code}).")
                    }
                    throw IOException("WebDAV MKCOL failed for $current/ (HTTP ${resp.code}).")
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
        val collectionUrl = buildCollectionUrl(serverUrl, remotePath)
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
            val xml = resp.body.string()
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
        ensureCollection(serverUrl, remotePath, username, password)
        val safeName = sanitizeFileName(fileName)
        val targetUrl = "${buildCollectionUrl(serverUrl, remotePath)}${encodeSegment(safeName)}"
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
        val targetUrl = "${buildCollectionUrl(serverUrl, remotePath)}${encodeSegment(safeName)}"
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

    companion object {
        const val BACKUP_EXTENSION = ".agyntbak"
        const val MAX_DOWNLOAD_BYTES = 100L * 1024 * 1024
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
            val trimmed = rawUrl.trim().trimEnd('/')
            require(trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
                "WebDAV server URL must start with https:// or http://"
            }
            // Validate URI syntax
            URI(trimmed)
            return trimmed
        }

        fun buildCollectionUrl(serverUrl: String, remotePath: String): String {
            val base = normalizeBaseUrl(serverUrl)
            val segments = remotePath.trim('/').split('/').filter { it.isNotBlank() }
            if (segments.isEmpty()) return "$base/"
            val encodedPath = segments.joinToString("/") { encodeSegment(it) }
            return "$base/$encodedPath/"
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
