package us.snakepit.agynt.mcp

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.BuildConfig
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-dependency loopback-only Streamable-HTTP MCP server (`127.0.0.1:<ephemeral>`).
 * Mints a fresh 256-bit random Bearer token on every start() and validates it with
 * constant-time MessageDigest.isEqual before dispatching any MCP method.
 */
class AgyntAndroidMcpServer(
    private val toolRegistry: PhoneToolRegistry,
    private val serverVersion: String = BuildConfig.VERSION_NAME,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val maxConcurrentConnections: Int = MAX_CONCURRENT_CONNECTIONS,
    private val preAuthReadTimeoutMs: Int = PRE_AUTH_READ_TIMEOUT_MS,
) {
    init {
        require(maxConcurrentConnections > 0) { "maxConcurrentConnections must be positive" }
        require(preAuthReadTimeoutMs > 0) { "preAuthReadTimeoutMs must be positive" }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val random = SecureRandom()
    private val connectionSemaphore = Semaphore(maxConcurrentConnections)
    private val activeSockets = mutableSetOf<Socket>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var sessionJob: CompletableJob? = null

    @Volatile
    private var acceptJob: Job? = null

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    var bearerToken: String = ""
        private set

    val serverUrl: String
        get() = "http://127.0.0.1:$port/mcp"

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    internal fun activeJobCountForTesting(): Int = sessionJob?.children?.count { it.isActive } ?: 0

    @Synchronized
    fun start() {
        if (isRunning) return
        val tokenBytes = ByteArray(32)
        random.nextBytes(tokenBytes)
        bearerToken = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)

        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        port = socket.localPort
        serverSocket = socket

        val activeSessionJob = SupervisorJob(scope.coroutineContext[Job])
        val sessionScope = CoroutineScope(scope.coroutineContext + activeSessionJob)
        sessionJob = activeSessionJob

        acceptJob = sessionScope.launch {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                if (!connectionSemaphore.tryAcquire()) {
                    runCatching {
                        client.use { rejected ->
                            rejected.soTimeout = 1_000
                            writeResponse(
                                rejected.getOutputStream(),
                                503,
                                "Service Unavailable",
                                "application/json",
                                """{"error":"service_unavailable"}""",
                            )
                        }
                    }
                    continue
                }
                val released = AtomicBoolean(false)
                val releaseOnce = {
                    if (released.compareAndSet(false, true)) {
                        connectionSemaphore.release()
                    }
                }
                synchronized(activeSockets) {
                    activeSockets.add(client)
                }
                try {
                    val job = sessionScope.launch {
                        try {
                            handleConnection(client)
                        } finally {
                            synchronized(activeSockets) { activeSockets.remove(client) }
                            releaseOnce()
                        }
                    }
                    job.invokeOnCompletion {
                        synchronized(activeSockets) { activeSockets.remove(client) }
                        if (released.compareAndSet(false, true)) {
                            runCatching { client.close() }
                            connectionSemaphore.release()
                        }
                    }
                } catch (_: Throwable) {
                    synchronized(activeSockets) { activeSockets.remove(client) }
                    runCatching { client.close() }
                    releaseOnce()
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        val sock = serverSocket
        serverSocket = null
        runCatching { sock?.close() }
        port = 0
        acceptJob?.cancel()
        acceptJob = null
        sessionJob?.cancel()
        sessionJob = null
        val socketsToClose = synchronized(activeSockets) {
            activeSockets.toList().also { activeSockets.clear() }
        }
        socketsToClose.forEach { client -> runCatching { client.close() } }
    }

    private suspend fun handleConnection(socket: Socket) {
        socket.use { client ->
            client.soTimeout = preAuthReadTimeoutMs
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val head = try {
                readHttpHead(input)
            } catch (_: HeadersTooLargeException) {
                writeResponse(
                    output,
                    431,
                    "Request Header Fields Too Large",
                    "application/json",
                    """{"error":"headers_too_large"}""",
                )
                return
            } catch (_: Throwable) {
                return
            } ?: return

            if (!head.path.startsWith("/mcp")) {
                writeResponse(output, 404, "Not Found", "application/json", """{"error":"not_found"}""")
                return
            }

            if (!isAuthorized(head.headers["authorization"])) {
                writeResponse(output, 401, "Unauthorized", "application/json", """{"error":"unauthorized"}""")
                return
            }

            client.soTimeout = POST_AUTH_READ_TIMEOUT_MS

            when (head.method) {
                "GET" -> writeResponse(output, 405, "Method Not Allowed", "application/json", """{"error":"method_not_allowed"}""")
                "DELETE" -> writeResponse(output, 200, "OK", "application/json", """{"ok":true}""")
                "POST" -> {
                    val body = try {
                        readHttpBody(input, head.headers)
                    } catch (_: BodyTooLargeException) {
                        writeResponse(output, 413, "Payload Too Large", "application/json", """{"error":"payload_too_large"}""")
                        return
                    } catch (_: Throwable) {
                        return
                    }
                    handlePost(body, output)
                }
                else -> writeResponse(output, 405, "Method Not Allowed", "application/json", """{"error":"method_not_allowed"}""")
            }
        }
    }

    private suspend fun handlePost(body: String, output: OutputStream) {
        val frame = try {
            json.parseToJsonElement(body).jsonObject
        } catch (_: Throwable) {
            val err = buildRpcError(JsonNull, -32700, "Parse error")
            writeResponse(output, 400, "Bad Request", "application/json", err.toString())
            return
        }

        val idElem = frame["id"]?.takeIf { it !is JsonNull && it !is JsonObject && it !is JsonArray }
        val method = frame["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = frame["params"] as? JsonObject ?: buildJsonObject {}

        if (idElem == null) {
            // Notification (e.g., notifications/initialized)
            writeResponse(output, 202, "Accepted", "application/json", "")
            return
        }

        val response = when (method) {
            "initialize" -> {
                val clientProto = params["protocolVersion"]?.jsonPrimitive?.contentOrNull ?: DEFAULT_PROTOCOL_VERSION
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", idElem)
                    put(
                        "result",
                        buildJsonObject {
                            put("protocolVersion", clientProto)
                            put(
                                "capabilities",
                                buildJsonObject {
                                    put("tools", buildJsonObject { put("listChanged", true) })
                                },
                            )
                            put(
                                "serverInfo",
                                buildJsonObject {
                                    put("name", "agynt-android")
                                    put("version", serverVersion)
                                },
                            )
                        },
                    )
                }
            }
            "ping" -> buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", idElem)
                put("result", buildJsonObject {})
            }
            "tools/list" -> buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", idElem)
                put("result", buildJsonObject { put("tools", toolRegistry.listEnabledToolsJson()) })
            }
            "tools/call" -> {
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = params["arguments"] as? JsonObject ?: buildJsonObject {}
                val result = toolRegistry.callTool(toolName, args)
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", idElem)
                    put(
                        "result",
                        buildJsonObject {
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", result.text)
                                        },
                                    )
                                    result.images.forEach { img ->
                                        add(
                                            buildJsonObject {
                                                put("type", "image")
                                                put("data", img.base64Data)
                                                put("mimeType", img.mimeType)
                                            },
                                        )
                                    }
                                },
                            )
                            put("isError", result.isError)
                        },
                    )
                }
            }
            else -> buildRpcError(idElem, -32601, "Method not found: $method")
        }
        writeResponse(output, 200, "OK", "application/json", response.toString())
    }

    private fun isAuthorized(authHeader: String?): Boolean {
        val expected = bearerToken
        if (expected.isEmpty() || authHeader.isNullOrBlank()) return false
        if (!authHeader.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = authHeader.substring(7).trim()
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8),
        )
    }

    private fun buildRpcError(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }

    private data class HttpHead(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    private class BodyTooLargeException : IOException("Request body exceeds limit")

    private class HeadersTooLargeException : IOException("Request headers exceed limit")

    private class LineTooLongException : IOException("Header line too long")

    private fun readHttpHead(input: BufferedInputStream): HttpHead? {
        val requestLine = try {
            readAsciiLine(input, MAX_HEADER_BYTES)
        } catch (_: LineTooLongException) {
            throw HeadersTooLargeException()
        } ?: return null
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')

        val headers = mutableMapOf<String, String>()
        var headerCount = 0
        var totalHeaderBytes = 0
        while (true) {
            val remainingBytes = (MAX_HEADER_BYTES - totalHeaderBytes).coerceAtLeast(0)
            val line = try {
                readAsciiLine(input, remainingBytes + 1)
            } catch (_: LineTooLongException) {
                throw HeadersTooLargeException()
            } ?: break
            if (line.isEmpty()) break
            headerCount += 1
            if (headerCount > MAX_HEADER_COUNT) throw HeadersTooLargeException()
            totalHeaderBytes += line.length + 2
            if (totalHeaderBytes > MAX_HEADER_BYTES) throw HeadersTooLargeException()
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        return HttpHead(method, path, headers)
    }

    private fun readHttpBody(input: BufferedInputStream, headers: Map<String, String>): String {
        val transferEncoding = headers["transfer-encoding"]?.lowercase().orEmpty()
        val bodyBytes = when {
            transferEncoding.contains("chunked") -> readChunkedBody(input)
            headers.containsKey("content-length") -> {
                val len = headers["content-length"]?.toLongOrNull() ?: 0L
                if (len < 0L || len > MAX_BODY_BYTES.toLong()) throw BodyTooLargeException()
                readFixedBytes(input, len.toInt())
            }
            else -> ByteArray(0)
        }
        return String(bodyBytes, Charsets.UTF_8)
    }

    private fun readAsciiLine(
        input: BufferedInputStream,
        maxLineBytes: Int = MAX_LINE_BYTES,
    ): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else String(buf.toByteArray(), Charsets.ISO_8859_1)
            }
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.ISO_8859_1)
            }
            if (buf.size() >= maxLineBytes) throw LineTooLongException()
            buf.write(b)
            prev = b
        }
    }

    private fun readFixedBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun readChunkedBody(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) {
                readAsciiLine(input)
                break
            }
            if (out.size() + size > MAX_BODY_BYTES) throw BodyTooLargeException()
            val chunk = readFixedBytes(input, size)
            out.write(chunk)
            readAsciiLine(input)
        }
        return out.toByteArray()
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: String,
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        runCatching {
            output.write(header)
            if (bodyBytes.isNotEmpty()) output.write(bodyBytes)
            output.flush()
        }
    }

    companion object {
        const val DEFAULT_PROTOCOL_VERSION = "2025-03-26"
        const val MAX_BODY_BYTES = 2 * 1024 * 1024
        const val MAX_HEADER_COUNT = 64
        const val MAX_HEADER_BYTES = 32 * 1024
        const val MAX_CONCURRENT_CONNECTIONS = 16
        const val PRE_AUTH_READ_TIMEOUT_MS = 5_000
        const val POST_AUTH_READ_TIMEOUT_MS = 30_000
        private const val MAX_LINE_BYTES = 16_384
    }
}
