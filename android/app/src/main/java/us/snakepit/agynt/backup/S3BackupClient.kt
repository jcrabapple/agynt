package us.snakepit.agynt.backup

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.w3c.dom.Element
import org.xml.sax.InputSource
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lightweight S3-compatible backup client built on OkHttp using path-style addressing
 * and minimal AWS Signature Version 4 signing (no external AWS SDK dependency).
 * Supports AWS S3, Cloudflare R2, Backblaze B2, and MinIO.
 */
class S3BackupClient(
    private val httpClient: OkHttpClient = SharedClients.okHttp.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val allowInsecureHttpForTest: Boolean = false,
    private val clock: () -> Instant = { Instant.now() },
) {
    internal fun validateEndpointUrl(rawUrl: String): HttpUrl {
        val parsed = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid S3 endpoint URL.")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw SecurityException("Credentials in S3 endpoint URL are not allowed.")
        }
        if (parsed.query != null || parsed.fragment != null) {
            throw IllegalArgumentException("S3 endpoint URL must not contain query parameters or fragments.")
        }
        if (!allowInsecureHttpForTest) {
            if (!parsed.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("S3 endpoint URL must use HTTPS.")
            }
            val host = parsed.host.lowercase()
            if (host == "localhost" || host == "::1") {
                throw SecurityException("Loopback S3 hosts are not allowed.")
            }
            val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
            for (addr in resolved) {
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress) {
                    throw SecurityException("Disallowed S3 target address.")
                }
            }
        }
        return parsed
    }

    fun testConnection(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String,
        secretAccessKey: String,
    ): Result<Unit> = runCatching {
        val base = validateEndpointUrl(endpointUrl)
        val cleanBucket = validateBucketName(bucket)
        val cleanRegion = normalizeRegion(region)
        val cleanPrefix = normalizePrefix(prefix)
        val query = buildList {
            add("list-type" to "2")
            add("max-keys" to "1")
            if (cleanPrefix.isNotEmpty()) {
                add("prefix" to cleanPrefix)
            }
        }
        val req = buildSignedRequest(
            method = "GET",
            baseUrl = base,
            pathSegments = listOf(cleanBucket),
            queryParams = query,
            body = ByteArray(0),
            contentType = null,
            region = cleanRegion,
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
            now = clock(),
        )
        httpClient.newCall(req).execute().use { resp ->
            when {
                resp.code == 401 || resp.code == 403 ->
                    throw IOException("S3 authentication failed (HTTP ${resp.code}).")
                resp.code == 404 ->
                    throw IOException("S3 bucket \"$cleanBucket\" not found (HTTP 404).")
                !resp.isSuccessful ->
                    throw IOException("S3 connection check failed (HTTP ${resp.code}).")
            }
        }
    }

    fun listBackups(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        accessKeyId: String,
        secretAccessKey: String,
    ): List<RemoteBackupEntry> {
        val base = validateEndpointUrl(endpointUrl)
        val cleanBucket = validateBucketName(bucket)
        val cleanRegion = normalizeRegion(region)
        val cleanPrefix = normalizePrefix(prefix)

        val entries = mutableListOf<RemoteBackupEntry>()
        var continuationToken: String? = null
        var pageCount = 0

        do {
            pageCount += 1
            val query = buildList {
                add("list-type" to "2")
                if (cleanPrefix.isNotEmpty()) {
                    add("prefix" to cleanPrefix)
                }
                if (!continuationToken.isNullOrBlank()) {
                    add("continuation-token" to continuationToken)
                }
            }
            val req = buildSignedRequest(
                method = "GET",
                baseUrl = base,
                pathSegments = listOf(cleanBucket),
                queryParams = query,
                body = ByteArray(0),
                contentType = null,
                region = cleanRegion,
                accessKeyId = accessKeyId,
                secretAccessKey = secretAccessKey,
                now = clock(),
            )
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw IOException("S3 authentication failed (HTTP ${resp.code}).")
                }
                if (resp.code == 404) {
                    throw IOException("S3 bucket \"$cleanBucket\" not found (HTTP 404).")
                }
                if (!resp.isSuccessful) {
                    throw IOException("S3 ListObjectsV2 failed (HTTP ${resp.code}).")
                }
                val xml = readBoundedString(resp.body, MAX_LIST_RESPONSE_BYTES)
                val page = parseListObjectsV2Xml(xml, cleanPrefix)
                entries.addAll(page.entries)
                continuationToken = if (page.isTruncated) page.nextContinuationToken else null
            }
        } while (!continuationToken.isNullOrBlank() && pageCount < MAX_LIST_PAGES)

        return entries
            .filter { it.name.endsWith(WebDavClient.BACKUP_EXTENSION, ignoreCase = true) }
            .sortedByDescending { it.lastModifiedMs }
    }

    fun uploadBackup(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        fileName: String,
        data: ByteArray,
        accessKeyId: String,
        secretAccessKey: String,
    ): RemoteBackupEntry {
        val base = validateEndpointUrl(endpointUrl)
        val cleanBucket = validateBucketName(bucket)
        val cleanRegion = normalizeRegion(region)
        val cleanPrefix = normalizePrefix(prefix)
        val safeName = sanitizeFileName(fileName)
        val keySegments = buildObjectPathSegments(cleanBucket, cleanPrefix, safeName)

        val req = buildSignedRequest(
            method = "PUT",
            baseUrl = base,
            pathSegments = keySegments,
            queryParams = emptyList(),
            body = data,
            contentType = OCTET_STREAM_MEDIA_TYPE,
            region = cleanRegion,
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
            now = clock(),
        )
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("S3 authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("S3 upload failed (HTTP ${resp.code}).")
            }
        }
        return RemoteBackupEntry(
            name = safeName,
            href = "$cleanPrefix$safeName",
            sizeBytes = data.size.toLong(),
            lastModifiedMs = clock().toEpochMilli(),
        )
    }

    fun downloadBackup(
        endpointUrl: String,
        bucket: String,
        region: String,
        prefix: String,
        fileName: String,
        accessKeyId: String,
        secretAccessKey: String,
        maxBytes: Long = WebDavClient.MAX_DOWNLOAD_BYTES,
    ): ByteArray {
        val base = validateEndpointUrl(endpointUrl)
        val cleanBucket = validateBucketName(bucket)
        val cleanRegion = normalizeRegion(region)
        val cleanPrefix = normalizePrefix(prefix)
        val safeName = sanitizeFileName(fileName)
        val keySegments = buildObjectPathSegments(cleanBucket, cleanPrefix, safeName)

        val req = buildSignedRequest(
            method = "GET",
            baseUrl = base,
            pathSegments = keySegments,
            queryParams = emptyList(),
            body = ByteArray(0),
            contentType = null,
            region = cleanRegion,
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
            now = clock(),
        )
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("S3 authentication failed (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("S3 download failed (HTTP ${resp.code}).")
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

    internal data class ListObjectsPage(
        val entries: List<RemoteBackupEntry>,
        val isTruncated: Boolean,
        val nextContinuationToken: String?,
    )

    internal fun parseListObjectsV2Xml(xml: String, normalizedPrefix: String = ""): ListObjectsPage {
        if (xml.isBlank()) return ListObjectsPage(emptyList(), false, null)
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val isTruncated = firstTagText(doc.documentElement, "IsTruncated").equals("true", ignoreCase = true)
        val nextToken = firstTagText(doc.documentElement, "NextContinuationToken").trim().ifBlank { null }

        val entries = mutableListOf<RemoteBackupEntry>()
        val contents = doc.getElementsByTagNameNS("*", "Contents")
        for (i in 0 until contents.length) {
            val item = contents.item(i) as? Element ?: continue
            val key = firstTagText(item, "Key").trim()
            if (key.isBlank() || key.endsWith("/")) continue
            val relativeKey = if (normalizedPrefix.isNotEmpty() && key.startsWith(normalizedPrefix)) {
                key.removePrefix(normalizedPrefix)
            } else {
                key
            }
            // Only surface direct children under the configured prefix so upload/download paths match.
            if (relativeKey.isBlank() || relativeKey.contains('/')) continue
            val sizeBytes = firstTagText(item, "Size").trim().toLongOrNull() ?: 0L
            val lastModRaw = firstTagText(item, "LastModified").trim()
            val lastModifiedMs = if (lastModRaw.isNotBlank()) {
                runCatching { Instant.parse(lastModRaw).toEpochMilli() }.getOrDefault(0L)
            } else {
                0L
            }
            entries.add(
                RemoteBackupEntry(
                    name = relativeKey,
                    href = key,
                    sizeBytes = sizeBytes,
                    lastModifiedMs = lastModifiedMs,
                ),
            )
        }
        return ListObjectsPage(
            entries = entries,
            isTruncated = isTruncated,
            nextContinuationToken = nextToken,
        )
    }

    private fun firstTagText(parent: Element, localName: String): String {
        val nodes = parent.getElementsByTagNameNS("*", localName)
        if (nodes.length == 0) return ""
        return nodes.item(0)?.textContent.orEmpty()
    }

    private fun readBoundedString(body: ResponseBody, maxBytes: Long): String {
        if (body.contentLength() > maxBytes) {
            throw IOException("S3 response exceeds maximum size limit.")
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
                    throw IOException("S3 response exceeds maximum size limit.")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal fun buildSignedRequest(
        method: String,
        baseUrl: HttpUrl,
        pathSegments: List<String>,
        queryParams: List<Pair<String, String>>,
        body: ByteArray,
        contentType: okhttp3.MediaType?,
        region: String,
        accessKeyId: String,
        secretAccessKey: String,
        now: Instant,
    ): Request {
        val cleanAccessKey = accessKeyId.trim()
        val cleanSecretKey = secretAccessKey.trim()
        require(cleanAccessKey.isNotEmpty() && cleanSecretKey.isNotEmpty()) {
            "S3 access key and secret key are required."
        }

        val basePathSegments = baseUrl.pathSegments.filter { it.isNotEmpty() }
        val allSegments = basePathSegments + pathSegments
        val canonicalUri = "/" + allSegments.joinToString("/") { awsUriEncode(it) }

        val sortedQuery = queryParams
            .map { (k, v) -> awsUriEncode(k) to awsUriEncode(v) }
            .sortedWith(compareBy({ it.first }, { it.second }))
        val canonicalQueryString = sortedQuery.joinToString("&") { (k, v) -> "$k=$v" }

        val hostHeader = formatHostHeader(baseUrl)
        val payloadHash = sha256Hex(body)
        val sig = AwsSigV4Signer.sign(
            method = method,
            canonicalUri = canonicalUri,
            canonicalQueryString = canonicalQueryString,
            host = hostHeader,
            payloadHash = payloadHash,
            region = region,
            service = S3_SERVICE,
            accessKeyId = cleanAccessKey,
            secretAccessKey = cleanSecretKey,
            now = now,
        )

        val fullUrlString = buildString {
            append(baseUrl.scheme)
            append("://")
            append(hostHeader)
            append(canonicalUri)
            if (canonicalQueryString.isNotEmpty()) {
                append('?')
                append(canonicalQueryString)
            }
        }

        val builder = Request.Builder()
            .url(fullUrlString)
            .header("Host", hostHeader)
            .header("x-amz-date", sig.amzDate)
            .header("x-amz-content-sha256", payloadHash)
            .header("Authorization", sig.authorizationHeader)

        when (method.uppercase()) {
            "PUT" -> builder.put(body.toRequestBody(contentType ?: OCTET_STREAM_MEDIA_TYPE))
            "GET" -> builder.get()
            "HEAD" -> builder.head()
            else -> builder.method(method.uppercase(), body.toRequestBody(contentType))
        }
        return builder.build()
    }

    companion object {
        const val S3_SERVICE = "s3"
        const val MAX_LIST_RESPONSE_BYTES = 4L * 1024 * 1024
        const val MAX_LIST_PAGES = 20
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private val BUCKET_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{1,61}[a-zA-Z0-9]$")

        fun normalizeEndpointUrl(rawUrl: String): String {
            val parsed = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw IllegalArgumentException("S3 endpoint URL must be a valid https:// URL.")
            return parsed.toString().trimEnd('/')
        }

        fun validateBucketName(rawBucket: String): String {
            val clean = rawBucket.trim()
            require(
                clean.isNotEmpty() &&
                    !clean.contains('/') &&
                    !clean.contains('\\') &&
                    !clean.contains("..") &&
                    BUCKET_REGEX.matches(clean),
            ) {
                "Invalid S3 bucket name: ${SecretRedactor.redact(rawBucket)}"
            }
            return clean
        }

        fun normalizeRegion(rawRegion: String): String =
            rawRegion.trim().ifBlank { PortablePreferences.DEFAULT_S3_REGION }

        fun normalizePrefix(rawPrefix: String): String {
            val trimmed = rawPrefix.trim().trim('/')
            return if (trimmed.isEmpty()) "" else "$trimmed/"
        }

        private fun buildObjectPathSegments(bucket: String, normalizedPrefix: String, safeName: String): List<String> {
            val prefixSegments = normalizedPrefix.trim('/').split('/').filter { it.isNotBlank() }
            return buildList {
                add(bucket)
                addAll(prefixSegments)
                add(safeName)
            }
        }

        private fun sanitizeFileName(name: String): String {
            val cleaned = name.trim()
            require(cleaned.isNotEmpty() && !cleaned.contains('/') && !cleaned.contains('\\') && cleaned != "." && cleaned != "..") {
                "Invalid remote backup filename: $name"
            }
            return cleaned
        }

        internal fun formatHostHeader(url: HttpUrl): String {
            val host = if (url.host.contains(':')) "[${url.host}]" else url.host
            val isDefaultPort = (url.scheme.equals("https", ignoreCase = true) && url.port == 443) ||
                (url.scheme.equals("http", ignoreCase = true) && url.port == 80)
            return if (isDefaultPort) host else "$host:${url.port}"
        }

        internal fun awsUriEncode(input: String): String {
            val bytes = input.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder(bytes.size)
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val isUnreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
                if (isUnreserved) {
                    sb.append(c.toChar())
                } else {
                    sb.append('%')
                    sb.append(HEX_UPPER[c ushr 4])
                    sb.append(HEX_UPPER[c and 0x0F])
                }
            }
            return sb.toString()
        }

        internal fun sha256Hex(data: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(data)
            return toLowerHex(digest)
        }

        internal fun toLowerHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_LOWER[v ushr 4]
                out[i * 2 + 1] = HEX_LOWER[v and 0x0F]
            }
            return String(out)
        }

        private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
        private val HEX_LOWER = "0123456789abcdef".toCharArray()
    }
}

/**
 * Pure-Kotlin AWS Signature Version 4 signer using standard JCA HMAC-SHA256 & SHA-256.
 */
object AwsSigV4Signer {
    private val AMZ_DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DATE_STAMP_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)

    data class SignatureResult(
        val amzDate: String,
        val dateStamp: String,
        val canonicalRequest: String,
        val stringToSign: String,
        val signature: String,
        val authorizationHeader: String,
    )

    fun sign(
        method: String,
        canonicalUri: String,
        canonicalQueryString: String,
        host: String,
        payloadHash: String,
        region: String,
        service: String,
        accessKeyId: String,
        secretAccessKey: String,
        now: Instant,
    ): SignatureResult {
        val amzDate = AMZ_DATE_FORMAT.format(now)
        val dateStamp = DATE_STAMP_FORMAT.format(now)
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"
        val canonicalHeaders = buildString {
            append("host:").append(host.trim()).append('\n')
            append("x-amz-content-sha256:").append(payloadHash).append('\n')
            append("x-amz-date:").append(amzDate).append('\n')
        }
        val canonicalRequest = buildString {
            append(method.uppercase()).append('\n')
            append(canonicalUri).append('\n')
            append(canonicalQueryString).append('\n')
            append(canonicalHeaders).append('\n')
            append(signedHeaders).append('\n')
            append(payloadHash)
        }
        val credentialScope = "$dateStamp/$region/$service/aws4_request"
        val canonicalRequestHash = S3BackupClient.sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8))
        val stringToSign = buildString {
            append("AWS4-HMAC-SHA256\n")
            append(amzDate).append('\n')
            append(credentialScope).append('\n')
            append(canonicalRequestHash)
        }
        val signingKey = deriveSigningKey(secretAccessKey, dateStamp, region, service)
        val signature = S3BackupClient.toLowerHex(hmacSha256(signingKey, stringToSign.toByteArray(Charsets.UTF_8)))
        val authorizationHeader =
            "AWS4-HMAC-SHA256 Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

        return SignatureResult(
            amzDate = amzDate,
            dateStamp = dateStamp,
            canonicalRequest = canonicalRequest,
            stringToSign = stringToSign,
            signature = signature,
            authorizationHeader = authorizationHeader,
        )
    }

    private fun deriveSigningKey(
        secretAccessKey: String,
        dateStamp: String,
        region: String,
        service: String,
    ): ByteArray {
        val kSecret = "AWS4$secretAccessKey".toByteArray(Charsets.UTF_8)
        val kDate = hmacSha256(kSecret, dateStamp.toByteArray(Charsets.UTF_8))
        val kRegion = hmacSha256(kDate, region.toByteArray(Charsets.UTF_8))
        val kService = hmacSha256(kRegion, service.toByteArray(Charsets.UTF_8))
        return hmacSha256(kService, "aws4_request".toByteArray(Charsets.UTF_8))
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
