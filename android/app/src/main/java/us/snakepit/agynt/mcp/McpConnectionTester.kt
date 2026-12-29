package us.snakepit.agynt.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.runtime.ProcessResult
import java.io.BufferedReader
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class McpTestResult(
    val success: Boolean,
    val toolCount: Int? = null,
    val message: String,
)

/**
 * Probes external MCP servers:
 * - Streamable HTTP: JSON-RPC `initialize` -> `notifications/initialized` -> `tools/list`
 * - SSE: opens GET SSE stream for `endpoint` event, then sends `initialize` + `tools/list`
 * - STDIO: checks executable availability inside the proot Debian runtime via `command -v`
 *
 * Secret tokens and header values are never included in returned messages.
 */
class McpConnectionTester(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clientVersion: String = "0.1.0",
    private val prootExecutableChecker: (executable: String) -> ProcessResult,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun test(config: ManagedMcpServerConfig): McpTestResult = when (config.transport) {
        McpTransport.STREAMABLE_HTTP -> testStreamableHttp(config)
        McpTransport.SSE -> testSse(config)
        McpTransport.STDIO -> testStdio(config)
    }

    private fun testStreamableHttp(config: ManagedMcpServerConfig): McpTestResult {
        val url = config.endpointUrl?.trim().orEmpty()
        if (url.toHttpUrlOrNull() == null) {
            return McpTestResult(success = false, message = "Invalid endpoint URL. Expected http:// or https://.")
        }
        val headers = McpConfigRegistrar.resolveHttpHeaders(config.bearerToken, config.headers)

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

            val toolsCount = extractToolCount(toolsResp.rpcBody)
            if (toolsCount != null) {
                val suffix = if (toolsCount == 1) "tool" else "tools"
                McpTestResult(success = true, toolCount = toolsCount, message = "Connected · $toolsCount $suffix")
            } else {
                McpTestResult(success = true, toolCount = 0, message = "Connected · 0 tools")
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
        val parsedUrl = url.toHttpUrlOrNull()
            ?: return McpTestResult(success = false, message = "Invalid SSE endpoint URL. Expected http:// or https://.")
        val headers = McpConfigRegistrar.resolveHttpHeaders(config.bearerToken, config.headers)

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

                val postUrl = parsedUrl.resolve(postEndpointRaw)?.toString()
                    ?: return McpTestResult(success = false, message = "Invalid SSE message endpoint advertised by server.")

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

                val toolsCount = extractToolCount(toolsRpc) ?: 0
                val suffix = if (toolsCount == 1) "tool" else "tools"
                McpTestResult(success = true, toolCount = toolsCount, message = "Connected · $toolsCount $suffix")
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
                McpTestResult(success = true, toolCount = null, message = "Ready · $resolvedPath")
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
            val rawBody = resp.body.string().trim()
            if (rawBody.isEmpty()) {
                return if (expectBody) {
                    RpcPostResult(errorMessage = "MCP server returned an empty response body.")
                } else {
                    RpcPostResult(sessionId = newSessionId)
                }
            }
            val contentType = resp.header("Content-Type").orEmpty()
            val parsed = if (contentType.contains("text/event-stream", ignoreCase = true) || rawBody.startsWith("data:") || rawBody.startsWith("event:")) {
                parseFirstJsonObjectFromSseText(rawBody)
            } else {
                runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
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

    private fun extractToolCount(rpcBody: JsonObject?): Int? {
        val result = rpcBody?.get("result") as? JsonObject ?: return null
        val tools = result["tools"] as? JsonArray ?: return null
        return tools.size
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
        return msg.take(180)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
