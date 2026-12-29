package us.snakepit.agynt

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import us.snakepit.agynt.backup.Argon2Params
import us.snakepit.agynt.backup.BackupCrypto
import us.snakepit.agynt.backup.WebDavClient
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class WebDavClientTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val collections = ConcurrentHashMap.newKeySet<String>()
    private val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:secret123".toByteArray())

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dav") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth != expectedAuth) {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
                return@createContext
            }

            val path = exchange.requestURI.path
            when (exchange.requestMethod.uppercase()) {
                "MKCOL" -> {
                    val already = !collections.add(path.trimEnd('/'))
                    exchange.sendResponseHeaders(if (already) 405 else 201, -1)
                }
                "PUT" -> {
                    val body = exchange.requestBody.readBytes()
                    files[path] = body
                    exchange.sendResponseHeaders(201, -1)
                }
                "GET" -> {
                    val data = files[path]
                    if (data == null) {
                        exchange.sendResponseHeaders(404, -1)
                    } else {
                        exchange.sendResponseHeaders(200, data.size.toLong())
                        exchange.responseBody.use { it.write(data) }
                    }
                }
                "PROPFIND" -> {
                    val depth = exchange.requestHeaders.getFirst("Depth") ?: "1"
                    val prefix = path.trimEnd('/') + "/"
                    val xml = buildString {
                        append("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">""")
                        append("""<d:response><d:href>$prefix</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>""")
                        if (depth != "0") {
                            files.entries.filter { it.key.startsWith(prefix) }.forEach { (k, v) ->
                                append(
                                    """<d:response><d:href>$k</d:href><d:propstat><d:prop>
                                    |<d:resourcetype/>
                                    |<d:getcontentlength>${v.size}</d:getcontentlength>
                                    |<d:getlastmodified>Tue, 29 Dec 2026 10:00:00 GMT</d:getlastmodified>
                                    |</d:prop></d:propstat></d:response>""".trimMargin(),
                                )
                            }
                        }
                        append("</d:multistatus>")
                    }.toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
                    exchange.sendResponseHeaders(207, xml.size.toLong())
                    exchange.responseBody.use { it.write(xml) }
                }
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}/dav"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun webDavMkcolPutPropfindGetRoundtrip() {
        val client = WebDavClient(allowInsecureHttpForTest = true)
        val fastParams = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
        val payload = BackupCrypto.encrypt("encrypted-archive-bytes".toByteArray(), "passphrase", fastParams)

        val testRes = client.testConnection(baseUrl, "agynt/backups", "alice", "secret123")
        assertTrue(testRes.isSuccess)

        client.uploadBackup(baseUrl, "agynt/backups", "agynt-backup-20261229.agyntbak", payload, "alice", "secret123")
        // Non-backup file should be ignored by listBackups
        files["/dav/agynt/backups/readme.txt"] = "ignore me".toByteArray()

        val backups = client.listBackups(baseUrl, "agynt/backups", "alice", "secret123")
        assertEquals(1, backups.size)
        assertEquals("agynt-backup-20261229.agyntbak", backups[0].name)
        assertEquals(payload.size.toLong(), backups[0].sizeBytes)
        assertTrue(backups[0].lastModifiedMs > 0L)

        val downloaded = client.downloadBackup(baseUrl, "agynt/backups", backups[0].name, "alice", "secret123")
        assertArrayEquals(payload, downloaded)
        assertEquals("encrypted-archive-bytes", String(BackupCrypto.decrypt(downloaded, "passphrase")))
    }

    @Test(expected = IOException::class)
    fun webDavRejectsBadCredentials() {
        val client = WebDavClient(allowInsecureHttpForTest = true)
        client.listBackups(baseUrl, "agynt", "alice", "wrong-password")
    }
}
