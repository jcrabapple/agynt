package us.snakepit.agynt

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import us.snakepit.agynt.backup.Argon2Params
import us.snakepit.agynt.backup.AwsSigV4Signer
import us.snakepit.agynt.backup.BackupCrypto
import us.snakepit.agynt.backup.CloudBackupConfig
import us.snakepit.agynt.backup.CloudBackupProviderType
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.backup.S3BackupClient
import us.snakepit.agynt.backup.S3BackupProvider
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.IOException
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

class S3BackupClientTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val objects = ConcurrentHashMap<String, ByteArray>()
    private val lastAuthHeader = AtomicReference<String?>()
    private val lastPayloadHash = AtomicReference<String?>()

    private val accessKeyId = "AKIAIOSFODNN7EXAMPLE"
    private val secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/my-bucket") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization")
            val payloadHash = exchange.requestHeaders.getFirst("x-amz-content-sha256")
            lastAuthHeader.set(auth)
            lastPayloadHash.set(payloadHash)

            if (auth == null || !auth.startsWith("AWS4-HMAC-SHA256 Credential=$accessKeyId/")) {
                val errXml = """<?xml version="1.0" encoding="UTF-8"?><Error><Code>InvalidAccessKeyId</Code></Error>"""
                    .toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(403, errXml.size.toLong())
                exchange.responseBody.use { it.write(errXml) }
                exchange.close()
                return@createContext
            }

            val path = exchange.requestURI.path
            val query = exchange.requestURI.rawQuery.orEmpty()
            when (exchange.requestMethod.uppercase()) {
                "PUT" -> {
                    val key = path.removePrefix("/my-bucket/")
                    val body = exchange.requestBody.readBytes()
                    objects[key] = body
                    exchange.sendResponseHeaders(200, -1)
                }
                "GET" -> {
                    if (path == "/my-bucket" || path == "/my-bucket/") {
                        val params = parseQueryParams(query)
                        val prefix = params["prefix"].orEmpty()
                        val matching = objects.entries
                            .filter { it.key.startsWith(prefix) }
                            .sortedBy { it.key }
                        val xml = buildString {
                            append("""<?xml version="1.0" encoding="UTF-8"?>""")
                            append("""<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">""")
                            append("<Name>my-bucket</Name>")
                            append("<IsTruncated>false</IsTruncated>")
                            matching.forEach { (k, v) ->
                                append("<Contents>")
                                append("<Key>$k</Key>")
                                append("<LastModified>2026-12-29T10:00:00.000Z</LastModified>")
                                append("<Size>${v.size}</Size>")
                                append("</Contents>")
                            }
                            append("</ListBucketResult>")
                        }.toByteArray(Charsets.UTF_8)
                        exchange.responseHeaders.add("Content-Type", "application/xml")
                        exchange.sendResponseHeaders(200, xml.size.toLong())
                        exchange.responseBody.use { it.write(xml) }
                    } else {
                        val key = path.removePrefix("/my-bucket/")
                        val data = objects[key]
                        if (data == null) {
                            exchange.sendResponseHeaders(404, -1)
                        } else {
                            exchange.sendResponseHeaders(200, data.size.toLong())
                            exchange.responseBody.use { it.write(data) }
                        }
                    }
                }
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun sigV4CanonicalRequestAndDeterministicSignature() {
        // Known AWS S3 SigV4 vector (GET empty payload on 2013-05-24T00:00:00Z)
        val emptyPayloadHash = S3BackupClient.sha256Hex(ByteArray(0))
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            emptyPayloadHash,
        )

        val instant = Instant.parse("2013-05-24T00:00:00Z")
        val sig1 = AwsSigV4Signer.sign(
            method = "GET",
            canonicalUri = "/my-bucket",
            canonicalQueryString = "list-type=2&max-keys=1&prefix=agynt-backups%2F",
            host = "s3.us-east-1.amazonaws.com",
            payloadHash = emptyPayloadHash,
            region = "us-east-1",
            service = "s3",
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
            now = instant,
        )
        val sig2 = AwsSigV4Signer.sign(
            method = "GET",
            canonicalUri = "/my-bucket",
            canonicalQueryString = "list-type=2&max-keys=1&prefix=agynt-backups%2F",
            host = "s3.us-east-1.amazonaws.com",
            payloadHash = emptyPayloadHash,
            region = "us-east-1",
            service = "s3",
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
            now = instant,
        )

        assertEquals("20130524T000000Z", sig1.amzDate)
        assertEquals("20130524", sig1.dateStamp)
        assertEquals(64, sig1.signature.length)
        assertEquals(sig1.signature, sig2.signature)
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=$accessKeyId/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=${sig1.signature}",
            sig1.authorizationHeader,
        )

        // Changing secret key must change signature
        val sigDifferentSecret = AwsSigV4Signer.sign(
            method = "GET",
            canonicalUri = "/my-bucket",
            canonicalQueryString = "list-type=2&max-keys=1&prefix=agynt-backups%2F",
            host = "s3.us-east-1.amazonaws.com",
            payloadHash = emptyPayloadHash,
            region = "us-east-1",
            service = "s3",
            accessKeyId = accessKeyId,
            secretAccessKey = "different-secret-key",
            now = instant,
        )
        assertNotEquals(sig1.signature, sigDifferentSecret.signature)
    }

    @Test
    fun s3ProviderTestUploadListDownloadRoundtrip() {
        val client = S3BackupClient(allowInsecureHttpForTest = true)
        val config = CloudBackupConfig.S3(
            endpointUrl = baseUrl,
            bucket = "my-bucket",
            region = "auto",
            prefix = "agynt-backups/",
            accessKeyId = accessKeyId,
            secretAccessKey = secretAccessKey,
        )
        val provider = S3BackupProvider(client = client, config = config)

        val fastParams = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
        val payload = BackupCrypto.encrypt("s3-workspace-payload".toByteArray(), "backup-pass", fastParams)

        assertTrue(provider.testConnection().isSuccess)
        assertTrue(lastAuthHeader.get().orEmpty().contains("AWS4-HMAC-SHA256"))

        provider.uploadBackup("agynt-backup-20261229.agyntbak", payload)
        assertEquals(S3BackupClient.sha256Hex(payload), lastPayloadHash.get())

        // Non-backup and nested objects should be excluded by listBackups
        objects["agynt-backups/readme.txt"] = "ignore".toByteArray()
        objects["agynt-backups/nested/other.agyntbak"] = "ignore".toByteArray()

        val backups = provider.listBackups()
        assertEquals(1, backups.size)
        assertEquals("agynt-backup-20261229.agyntbak", backups[0].name)
        assertEquals(payload.size.toLong(), backups[0].sizeBytes)
        assertTrue(backups[0].lastModifiedMs > 0L)

        val downloaded = provider.downloadBackup(backups[0].name)
        assertArrayEquals(payload, downloaded)
        assertEquals("s3-workspace-payload", String(BackupCrypto.decrypt(downloaded, "backup-pass")))
    }

    @Test(expected = IOException::class)
    fun s3RejectsBadCredentials() {
        val client = S3BackupClient(allowInsecureHttpForTest = true)
        client.listBackups(
            endpointUrl = baseUrl,
            bucket = "my-bucket",
            region = "us-east-1",
            prefix = "agynt-backups/",
            accessKeyId = "AKIAINVALIDKEY000000",
            secretAccessKey = "wrong-secret",
        )
    }

    @Test
    fun parseListObjectsV2XmlFiltersSortsAndHandlesPagination() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
              <Name>my-bucket</Name>
              <IsTruncated>true</IsTruncated>
              <NextContinuationToken>token-page-2</NextContinuationToken>
              <Contents>
                <Key>phone/older.agyntbak</Key>
                <LastModified>2026-12-20T08:00:00.000Z</LastModified>
                <Size>1024</Size>
              </Contents>
              <Contents>
                <Key>phone/notes.txt</Key>
                <LastModified>2026-12-29T08:00:00.000Z</LastModified>
                <Size>64</Size>
              </Contents>
              <Contents>
                <Key>phone/sub/nested.agyntbak</Key>
                <LastModified>2026-12-29T09:00:00.000Z</LastModified>
                <Size>512</Size>
              </Contents>
              <Contents>
                <Key>phone/newer.agyntbak</Key>
                <LastModified>2026-12-29T12:00:00.000Z</LastModified>
                <Size>2048</Size>
              </Contents>
            </ListBucketResult>
        """.trimIndent()

        val client = S3BackupClient(allowInsecureHttpForTest = true)
        val page = client.parseListObjectsV2Xml(xml, "phone/")
        assertTrue(page.isTruncated)
        assertEquals("token-page-2", page.nextContinuationToken)
        // Nested key phone/sub/nested.agyntbak is excluded; direct children are returned
        assertEquals(3, page.entries.size)
        assertEquals(listOf("older.agyntbak", "notes.txt", "newer.agyntbak"), page.entries.map { it.name })
        assertTrue(page.entries[2].lastModifiedMs > page.entries[0].lastModifiedMs)
    }

    @Test
    fun parseListObjectsV2XmlRejectsXxePayload() {
        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <ListBucketResult><Contents><Key>&xxe;</Key></Contents></ListBucketResult>
        """.trimIndent()

        val client = S3BackupClient(allowInsecureHttpForTest = true)
        val result = runCatching { client.parseListObjectsV2Xml(xxeXml, "") }
        assertTrue("XXE payload must be rejected", result.isFailure)
    }

    @Test
    fun endpointValidationEnforcesHttpsAndBlocksSsrf() {
        val strictClient = S3BackupClient(allowInsecureHttpForTest = false)

        val disallowed = listOf(
            "http://s3.us-east-1.amazonaws.com",
            "https://localhost:9000",
            "https://127.0.0.1:9000",
            "https://[::1]:9000",
            "https://169.254.169.254",
            "https://0.0.0.0",
            "https://user:pass@s3.us-east-1.amazonaws.com",
            "https://s3.us-east-1.amazonaws.com?foo=bar",
            "https://s3.us-east-1.amazonaws.com#frag",
        )
        for (url in disallowed) {
            val res = runCatching { strictClient.validateEndpointUrl(url) }
            assertTrue("Expected rejection for $url", res.isFailure)
        }

        // Valid HTTPS endpoint passes validation
        val valid = strictClient.validateEndpointUrl("https://account123.r2.cloudflarestorage.com/")
        assertEquals("https", valid.scheme)
        assertEquals("account123.r2.cloudflarestorage.com", valid.host)
    }

    @Test
    fun bucketAndFilenameValidationRejectsTraversalAndInvalidNames() {
        val client = S3BackupClient(allowInsecureHttpForTest = true)
        assertTrue(runCatching { client.testConnection(baseUrl, "../bad", "us-east-1", "", accessKeyId, secretAccessKey).getOrThrow() }.isFailure)
        assertTrue(runCatching { client.testConnection(baseUrl, "UPPERCASE", "us-east-1", "", accessKeyId, secretAccessKey).getOrThrow() }.isFailure)
        assertTrue(runCatching { client.downloadBackup(baseUrl, "my-bucket", "us-east-1", "", "../evil.agyntbak", accessKeyId, secretAccessKey) }.isFailure)
    }

    @Test
    fun secretRedactorRedactsS3CredentialsAndSigV4Headers() {
        val raw = buildString {
            append("Authorization: AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20261229/us-east-1/s3/aws4_request, ")
            append("SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\n")
            append("X-Amz-Signature=deadbeef1234&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20261229\n")
            append("""{"accessKeyId":"AKIAIOSFODNN7EXAMPLE","secretAccessKey":"wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"}""")
        }
        val redacted = SecretRedactor.redact(raw)
        assertFalse(redacted.contains("AKIAIOSFODNN7EXAMPLE"))
        assertFalse(redacted.contains("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"))
        assertFalse(redacted.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(redacted.contains("deadbeef1234"))
    }

    @Test
    fun portablePreferencesBackwardCompatibilityDefaultsToWebDav() {
        val legacyJson = """
            {
              "themePreset": "MIDNIGHT",
              "keepaliveEnabled": true,
              "idleTimeoutMinutes": 15,
              "enabledToolGroups": ["NOTES"],
              "ntfyEnabled": false,
              "ntfyServerUrl": "",
              "ntfyTopic": "",
              "webdavServerUrl": "https://dav.example.com",
              "webdavRemotePath": "agynt-backups",
              "webdavAutoSyncEnabled": true,
              "webdavSyncIntervalHours": 24
            }
        """.trimIndent()
        val parsed = testJson.decodeFromString(PortablePreferences.serializer(), legacyJson)
        assertEquals(CloudBackupProviderType.WEBDAV.storageKey, parsed.backupProvider)
        assertEquals("", parsed.s3EndpointUrl)
        assertEquals("", parsed.s3Bucket)
        assertEquals(PortablePreferences.DEFAULT_S3_REGION, parsed.s3Region)
        assertEquals(PortablePreferences.DEFAULT_S3_PREFIX, parsed.s3Prefix)
        assertEquals("https://dav.example.com", parsed.webdavServerUrl)
    }

    companion object {
        private val testJson = Json { ignoreUnknownKeys = true }
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val value = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            key to value
        }.toMap()
    }
}
