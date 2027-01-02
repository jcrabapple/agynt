package us.snakepit.agynt.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.data.McpToolInfo
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

data class McpTestResult(
    val success: Boolean,
    val toolCount: Int? = null,
    val message: String,
    val discoveredTools: List<McpToolInfo> = emptyList(),
)

/**
 * Probes external MCP servers:
 * - Streamable HTTP: JSON-RPC `initialize` -> `notifications/initialized` -> `tools/list`
 * - SSE: opens GET SSE stream for `endpoint` event, then sends `initialize` + `tools/list`
 * - STDIO: checks executable availability inside proot via `command -v`, then runs a bounded
 *   JSON-RPC `initialize` + `tools/list` probe (falling back to executable readiness on timeout)
 *
 * Secret tokens and header values are never included in returned messages.
 */
class McpConnectionTester(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clientVersion: String = BuildConfig.VERSION_NAME,
    private val allowInsecureHttpForTest: Boolean = false,
    private val prootExecutableChecker: (executable: String) -> ProcessResult,
    private val prootStdioProcessStarter: ((command: List<String>, env: Map<String, String>) -> Process)? = null,
    private val stdioProbeTimeoutMs: Long = DEFAULT_STDIO_PROBE_TIMEOUT_MS,
) {
    private val json = SharedClients.json

    fun test(config: ManagedMcpServerConfig): McpTestResult = when (config.transport) {
        McpTransport.STREAMABLE_HTTP -> testStreamableHttp(config)
        McpTransport.SSE -> testSse(config)
        McpTransport.STDIO -> testStdio(config)
    }

    private fun validateEndpointUrl(raw: String): HttpUrl? {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return null
        if (!allowInsecureHttpForTest && !parsed.scheme.equals("https", ignoreCase = true)) {
            return null
        }
        return parsed
    }

    private fun validateHeaders(headers: Map<String, String>): String? {
        for ((k, v) in headers) {
            if (k.any { it == '\r' || it == '\n' || it == '\u0000' } ||
                v.any { it == '\r' || it == '\n' || it == '\u0000' }
            ) {
                return "HTTP header names and values must not contain control characters."
            }
        }
        return null
    }

    private fun testStreamableHttp(config: ManagedMcpServerConfig): McpTestResult {
        val rawUrl = config.endpointUrl?.trim().orEmpty()
        val parsedUrl = validateEndpointUrl(rawUrl)
            ?: return McpTestResult(
                success = false,
                message = if (allowInsecureHttpForTest) "Invalid endpoint URL." else "Endpoint URL must use HTTPS.",
            )
        val headers = McpConfigRegistrar.resolveHttpHeaders(config.bearerToken, config.headers)
        validateHeaders(headers)?.let { return McpTestResult(success = false, message = it) }
        val url = parsedUrl.toString()

        return try {
            val initPayload = buildInitializeRequest(id = 1)
            val initResp = postJsonRpc(url, initPayload, headers, sessionId = null)
            if (initResp.errorMessage != null) {
                return McpTestResult(success = false, message = initResp.errorMessage)
            }

            // Best-effort notifications/initialized
            runCatching {
                val notif = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                }
                postJsonRpc(url, notif, headers, sessionId = initResp.sessionId, expectBody = false)
            }

            val toolsPayload = buildToolsListRequest(id = 2)
            val toolsResp = postJsonRpc(url, toolsPayload, headers, sessionId = initResp.sessionId)
            if (toolsResp.errorMessage != null) {
                return McpTestResult(success = false, message = toolsResp.errorMessage)
            }

            val discoveredTools = extractTools(toolsResp.rpcBody)
            if (discoveredTools != null) {
                val count = discoveredTools.size
                val suffix = if (count == 1) "tool" else "tools"
                McpTestResult(
                    success = true,
                    toolCount = count,
                    message = "Connected · $count $suffix",
                    discoveredTools = discoveredTools,
                )
            } else {
                McpTestResult(
                    success = true,
                    toolCount = 0,
                    message = "Connected · 0 tools",
                    discoveredTools = emptyList(),
                )
            }
        } catch (e: UnknownHostException) {
            McpTestResult(success = false, message = "Host not found: ${e.message ?: "check URL"}")
        } catch (_: SocketTimeoutException) {
            McpTestResult(success = false, message = "Connection timed out while contacting MCP server.")
        } catch (t: Throwable) {
            McpTestResult(success = false, message = sanitizeErrorMessage(t.message, config))
        }
    }

    private fun testSse(config: ManagedMcpServerConfig): McpTestResult {
        val url = config.endpointUrl?.trim().orEmpty()
        val parsedUrl = validateEndpointUrl(url)
            ?: return McpTestResult(
                success = false,
                message = if (allowInsecureHttpForTest) "Invalid SSE endpoint URL." else "SSE endpoint URL must use HTTPS.",
            )
        val headers = McpConfigRegistrar.resolveHttpHeaders(config.bearerToken, config.headers)
        validateHeaders(headers)?.let { return McpTestResult(success = false, message = it) }

        val reqBuilder = Request.Builder()
            .url(parsedUrl)
            .get()
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return McpTestResult(success = false, message = httpStatusError(resp.code))
                }
                val body = resp.body
                val reader = body.charStream().buffered()

                // Read until we receive an `endpoint` event (bounded lines so we don't hang forever)
                val postEndpointRaw = readSseEndpointEvent(reader)
                    ?: return McpTestResult(
                        success = false,
                        message = "SSE stream opened but did not advertise a message endpoint event.",
                    )

                val resolvedPost = parsedUrl.resolve(postEndpointRaw)
                    ?: return McpTestResult(success = false, message = "Invalid SSE message endpoint advertised by server.")
                if (!resolvedPost.scheme.equals(parsedUrl.scheme, ignoreCase = true) ||
                    !resolvedPost.host.equals(parsedUrl.host, ignoreCase = true) ||
                    resolvedPost.port != parsedUrl.port
                ) {
                    return McpTestResult(
                        success = false,
                        message = "SSE message endpoint must share the same origin as the stream URL.",
                    )
                }
                val postUrl = resolvedPost.toString()

                // Send initialize
                val initPayload = buildInitializeRequest(id = 1)
                val initResp = postJsonRpc(postUrl, initPayload, headers, sessionId = null, expectBody = false)
                if (initResp.errorMessage != null) {
                    return McpTestResult(success = false, message = initResp.errorMessage)
                }
                val initRpc = initResp.rpcBody ?: readSseJsonRpcResponse(reader, expectedId = 1)
                val initRpcErr = initRpc?.let { extractRpcError(it) }
                if (initRpcErr != null) {
                    return McpTestResult(success = false, message = "MCP error: $initRpcErr")
                }

                // Best-effort notifications/initialized
                runCatching {
                    val notif = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", "notifications/initialized")
                    }
                    postJsonRpc(postUrl, notif, headers, sessionId = initResp.sessionId, expectBody = false)
                }

                // Send tools/list
                val toolsPayload = buildToolsListRequest(id = 2)
                val toolsResp = postJsonRpc(postUrl, toolsPayload, headers, sessionId = initResp.sessionId, expectBody = false)
                if (toolsResp.errorMessage != null) {
                    return McpTestResult(success = false, message = toolsResp.errorMessage)
                }
                val toolsRpc = toolsResp.rpcBody ?: readSseJsonRpcResponse(reader, expectedId = 2)
                val toolsRpcErr = toolsRpc?.let { extractRpcError(it) }
                if (toolsRpcErr != null) {
                    return McpTestResult(success = false, message = "MCP error: $toolsRpcErr")
                }

                val discoveredTools = extractTools(toolsRpc).orEmpty()
                val toolsCount = discoveredTools.size
                val suffix = if (toolsCount == 1) "tool" else "tools"
                McpTestResult(
                    success = true,
                    toolCount = toolsCount,
                    message = "Connected · $toolsCount $suffix",
                    discoveredTools = discoveredTools,
                )
            }
        } catch (e: UnknownHostException) {
            McpTestResult(success = false, message = "Host not found: ${e.message ?: "check URL"}")
        } catch (_: SocketTimeoutException) {
            McpTestResult(success = false, message = "Timed out waiting for SSE handshake.")
        } catch (t: Throwable) {
            McpTestResult(success = false, message = sanitizeErrorMessage(t.message, config))
        }
    }

    private fun testStdio(config: ManagedMcpServerConfig): McpTestResult {
        val cmd = config.command?.trim().orEmpty()
        if (cmd.isEmpty()) {
            return McpTestResult(success = false, message = "Command is required for STDIO servers.")
        }
        return try {
            val result = prootExecutableChecker(cmd)
            if (result.timedOut) {
                McpTestResult(success = false, message = "Timed out checking '$cmd' in Debian runtime.")
            } else if (result.exitCode == 0) {
                val resolvedPath = result.stdout.trim().lines().firstOrNull()?.takeIf { it.isNotBlank() } ?: cmd
                val probedTools = probeStdioTools(cmd, config)
                if (probedTools != null) {
                    val count = probedTools.size
                    val suffix = if (count == 1) "tool" else "tools"
                    McpTestResult(
                        success = true,
                        toolCount = count,
                        message = "Connected · $count $suffix",
                        discoveredTools = probedTools,
                    )
                } else {
                    McpTestResult(success = true, toolCount = null, message = "Ready · $resolvedPath")
                }
            } else {
                McpTestResult(
                    success = false,
                    message = "Executable '$cmd' not found in Debian runtime PATH.",
                )
            }
        } catch (t: Throwable) {
            McpTestResult(success = false, message = sanitizeErrorMessage(t.message, config))
        }
    }

    private fun probeStdioTools(cmd: String, config: ManagedMcpServerConfig): List<McpToolInfo>? {
        val starter = prootStdioProcessStarter ?: return null
        val boundedTimeoutMs = stdioProbeTimeoutMs.coerceIn(100L, MAX_STDIO_PROBE_TIMEOUT_MS)
        val process = runCatching { starter(listOf(cmd) + config.args, config.env) }.getOrNull() ?: return null
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "agynt-mcp-stdio-probe").apply { isDaemon = true }
        }
        val stderrDrain = Thread({
            runCatching {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var drained = 0
                    while (drained < MAX_STDIO_PROBE_LINES) {
                        if (reader.readLine() == null) break
                        drained++
                    }
                }
            }
        }, "agynt-mcp-stdio-stderr").apply { isDaemon = true }
        stderrDrain.start()

        return try {
            val future = executor.submit(
                Callable<List<McpToolInfo>?> {
                    val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
                    val reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))

                    // 1. Send initialize
                    writer.write(buildInitializeRequest(id = 1).toString())
                    writer.newLine()
                    writer.flush()

                    val initResp = readStdioJsonRpcResponse(reader, expectedId = 1) ?: return@Callable null
                    if (extractRpcError(initResp) != null) return@Callable null

                    // 2. Send notifications/initialized + tools/list
                    val notif = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", "notifications/initialized")
                    }
                    writer.write(notif.toString())
                    writer.newLine()
                    writer.write(buildToolsListRequest(id = 2).toString())
                    writer.newLine()
                    writer.flush()

                    val toolsResp = readStdioJsonRpcResponse(reader, expectedId = 2) ?: return@Callable null
                    if (extractRpcError(toolsResp) != null) return@Callable null
                    extractTools(toolsResp)
                },
            )
            try {
                future.get(boundedTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                null
            } catch (_: Throwable) {
                future.cancel(true)
                null
            }
        } finally {
            runCatching { process.outputStream.close() }
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.destroy() }
            runCatching {
                if (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(300, TimeUnit.MILLISECONDS)
                }
            }
            executor.shutdownNow()
        }
    }

    private fun readStdioJsonRpcResponse(reader: BufferedReader, expectedId: Int): JsonObject? {
        var linesRead = 0
        var totalChars = 0
        while (linesRead < MAX_STDIO_PROBE_LINES && totalChars < MAX_RESPONSE_BYTES) {
            val line = reader.readLine() ?: return null
            linesRead++
            totalChars += line.length
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) continue
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
            if (obj["id"]?.jsonPrimitive?.contentOrNull == expectedId.toString()) {
                return obj
            }
        }
        return null
    }

    private data class RpcPostResult(
        val rpcBody: JsonObject? = null,
        val sessionId: String? = null,
        val errorMessage: String? = null,
    )

    private fun postJsonRpc(
        url: String,
        payload: JsonObject,
        headers: Map<String, String>,
        sessionId: String?,
        expectBody: Boolean = true,
    ): RpcPostResult {
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.header("Mcp-Session-Id", sessionId)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val newSessionId = resp.header("Mcp-Session-Id") ?: sessionId
            if (!resp.isSuccessful) {
                return RpcPostResult(errorMessage = httpStatusError(resp.code))
            }
            val contentType = resp.header("Content-Type").orEmpty()
            val parsed = if (contentType.contains("text/event-stream", ignoreCase = true)) {
                readFirstJsonObjectFromSseReader(resp.body.charStream().buffered())
            } else {
                val rawBody = readBodyCapped(resp.body).trim()
                if (rawBody.isEmpty()) {
                    return if (expectBody) {
                        RpcPostResult(errorMessage = "MCP server returned an empty response body.")
                    } else {
                        RpcPostResult(sessionId = newSessionId)
                    }
                }
                if (rawBody.startsWith("data:") || rawBody.startsWith("event:")) {
                    parseFirstJsonObjectFromSseText(rawBody)
                } else {
                    runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                }
            }
            if (parsed == null) {
                return if (expectBody) {
                    RpcPostResult(errorMessage = "Server did not return a valid JSON-RPC response.")
                } else {
                    RpcPostResult(sessionId = newSessionId)
                }
            }
            val rpcErr = extractRpcError(parsed)
            if (rpcErr != null) {
                return RpcPostResult(errorMessage = "MCP error: $rpcErr")
            }
            return RpcPostResult(rpcBody = parsed, sessionId = newSessionId)
        }
    }

    private fun readSseEndpointEvent(reader: BufferedReader): String? {
        var eventType: String? = null
        val dataLines = mutableListOf<String>()
        var linesRead = 0
        while (linesRead < 200) {
            val line = reader.readLine() ?: break
            linesRead++
            if (line.isEmpty()) {
                if (dataLines.isNotEmpty()) {
                    val data = dataLines.joinToString("\n").trim()
                    if (eventType.equals("endpoint", ignoreCase = true) || (eventType == null && (data.startsWith("/") || data.startsWith("http")))) {
                        return data
                    }
                }
                eventType = null
                dataLines.clear()
            } else if (line.startsWith("event:")) {
                eventType = line.removePrefix("event:").trim()
            } else if (line.startsWith("data:")) {
                dataLines.add(line.removePrefix("data:").trim())
            }
        }
        if (dataLines.isNotEmpty() && eventType.equals("endpoint", ignoreCase = true)) {
            return dataLines.joinToString("\n").trim()
        }
        return null
    }

    private fun readSseJsonRpcResponse(reader: BufferedReader, expectedId: Int): JsonObject? {
        val dataLines = mutableListOf<String>()
        var linesRead = 0
        while (linesRead < 400) {
            val line = reader.readLine() ?: break
            linesRead++
            if (line.isEmpty()) {
                if (dataLines.isNotEmpty()) {
                    val raw = dataLines.joinToString("\n").trim()
                    dataLines.clear()
                    val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    if (obj != null && obj["id"]?.jsonPrimitive?.contentOrNull == expectedId.toString()) {
                        return obj
                    }
                }
            } else if (line.startsWith("data:")) {
                dataLines.add(line.removePrefix("data:").trim())
            }
        }
        return null
    }

    private fun parseFirstJsonObjectFromSseText(raw: String): JsonObject? {
        val dataLines = mutableListOf<String>()
        for (line in raw.lines()) {
            if (line.isBlank()) {
                if (dataLines.isNotEmpty()) {
                    val candidate = dataLines.joinToString("\n").trim()
                    dataLines.clear()
                    val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
                    if (parsed != null) return parsed
                }
            } else if (line.startsWith("data:")) {
                dataLines.add(line.removePrefix("data:").trim())
            }
        }
        if (dataLines.isNotEmpty()) {
            val candidate = dataLines.joinToString("\n").trim()
            return runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
        }
        return null
    }

    private fun buildInitializeRequest(id: Int): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "initialize")
        put(
            "params",
            buildJsonObject {
                put("protocolVersion", "2024-11-05")
                put("capabilities", buildJsonObject {})
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", "agynt-android")
                        put("version", clientVersion)
                    },
                )
            },
        )
    }

    private fun buildToolsListRequest(id: Int): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "tools/list")
        put("params", buildJsonObject {})
    }

    internal fun extractTools(rpcBody: JsonObject?): List<McpToolInfo>? {
        val result = rpcBody?.get("result") as? JsonObject ?: return null
        val tools = result["tools"] as? JsonArray ?: return null
        val rawTools = tools.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            McpToolInfo(name = name, description = description)
        }
        return McpToolInfo.sanitizeCatalog(rawTools)
    }

    private fun extractRpcError(rpcBody: JsonObject): String? {
        val err = rpcBody["error"] as? JsonObject ?: return null
        return err["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown JSON-RPC error"
    }

    private fun httpStatusError(code: Int): String = when (code) {
        401 -> "Authentication failed (HTTP 401). Check your bearer token or headers."
        403 -> "Access denied (HTTP 403). Verify token permissions."
        404 -> "Endpoint not found (HTTP 404). Verify the server URL."
        405 -> "Method not allowed (HTTP 405). Check whether this server uses Streamable HTTP or SSE."
        else -> "Server returned HTTP $code."
    }

    private fun readBodyCapped(body: okhttp3.ResponseBody): String {
        val declared = body.contentLength()
        if (declared > MAX_RESPONSE_BYTES) {
            throw IOException("MCP response exceeded 1 MiB limit.")
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_RESPONSE_BYTES) {
                    throw IOException("MCP response exceeded 1 MiB limit.")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readFirstJsonObjectFromSseReader(reader: BufferedReader): JsonObject? {
        val dataLines = mutableListOf<String>()
        var linesRead = 0
        var totalChars = 0
        while (linesRead < 400 && totalChars < MAX_RESPONSE_BYTES) {
            val line = reader.readLine() ?: break
            linesRead++
            totalChars += line.length
            if (line.isBlank()) {
                if (dataLines.isNotEmpty()) {
                    val candidate = dataLines.joinToString("\n").trim()
                    dataLines.clear()
                    val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
                    if (parsed != null) return parsed
                }
            } else if (line.startsWith("data:")) {
                dataLines.add(line.removePrefix("data:").trim())
            }
        }
        if (dataLines.isNotEmpty()) {
            val candidate = dataLines.joinToString("\n").trim()
            return runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
        }
        return null
    }

    private fun sanitizeErrorMessage(raw: String?, config: ManagedMcpServerConfig): String {
        var msg = raw?.trim().takeUnless { it.isNullOrEmpty() } ?: "Connection test failed."
        val secrets = buildList {
            config.bearerToken?.trim()?.takeIf { it.length >= 4 }?.let { add(it) }
            config.headers.values.forEach { v -> if (v.trim().length >= 4) add(v.trim()) }
            config.env.values.forEach { v -> if (v.trim().length >= 4) add(v.trim()) }
        }
        for (secret in secrets) {
            msg = msg.replace(secret, "[REDACTED]")
        }
        return SecretRedactor.redact(msg).take(180)
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 1024 * 1024
        private const val MAX_STDIO_PROBE_LINES = 400
        const val DEFAULT_STDIO_PROBE_TIMEOUT_MS = 10_000L
        private const val MAX_STDIO_PROBE_TIMEOUT_MS = 10_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = SharedClients.okHttp.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
