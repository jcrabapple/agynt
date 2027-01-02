package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.runtime.ProcessResult
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class McpConnectionTesterTest {

    @Test
    fun testsStreamableHttpInitializeAndToolsList() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = thread(isDaemon = true) {
            repeat(3) {
                val sock = runCatching { server.accept() }.getOrNull() ?: return@repeat
                sock.use { client ->
                    val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                    var contentLength = 0
                    var authHeader: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        } else if (line.startsWith("Authorization:", ignoreCase = true)) {
                            authHeader = line.substringAfter(":").trim()
                        }
                    }
                    val buf = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    val body = String(buf, 0, read)
                    val out = client.getOutputStream()
                    if (authHeader != "Bearer test-secret-token") {
                        val resp = "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray())
                        out.flush()
                        return@use
                    }
                    val respBody = when {
                        body.contains("\"initialize\"") ->
                            """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{},"serverInfo":{"name":"stub"}}}"""
                        body.contains("\"tools/list\"") ->
                            """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"t1"},{"name":"t2"},{"name":"t3"}]}}"""
                        else -> ""
                    }
                    val status = if (respBody.isEmpty()) "202 Accepted" else "200 OK"
                    val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${respBody.length}\r\nConnection: close\r\n\r\n$respBody"
                    out.write(resp.toByteArray())
                    out.flush()
                }
            }
        }

        try {
            val tester = McpConnectionTester(
                allowInsecureHttpForTest = true,
                prootExecutableChecker = { ProcessResult(1, "", "") },
            )
            val result = tester.test(
                ManagedMcpServerConfig(
                    name = "Stub HTTP",
                    transport = McpTransport.STREAMABLE_HTTP,
                    enabled = true,
                    endpointUrl = "http://127.0.0.1:$port/mcp",
                    bearerToken = "test-secret-token",
                ),
            )
            assertTrue(result.message, result.success)
            assertEquals(3, result.toolCount)
            assertEquals("Connected · 3 tools", result.message)
            assertEquals(listOf("t1", "t2", "t3"), result.discoveredTools.map { it.name })
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test
    fun truncatesToolDescriptionsTo200CharsAndCapsCatalogAt256() {
        val longDesc = "d".repeat(260)
        val toolsJson = (1..265).joinToString(",") { i ->
            """{"name":"tool_$i","description":"$longDesc"}"""
        }
        val rpc = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[$toolsJson]}}""",
        ) as kotlinx.serialization.json.JsonObject
        val tester = McpConnectionTester(
            prootExecutableChecker = { ProcessResult(1, "", "") },
        )
        val extracted = tester.extractTools(rpc)!!
        assertEquals(256, extracted.size)
        assertEquals("tool_1", extracted.first().name)
        assertEquals("tool_256", extracted.last().name)
        assertEquals(200, extracted.first().description.length)
    }

    @Test
    fun testsSseInitializeAndExtractsDiscoveredTools() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = thread(isDaemon = true) {
            // 1. GET /sse
            val sseSock = runCatching { server.accept() }.getOrNull() ?: return@thread
            sseSock.use { sseClient ->
                val sseReader = BufferedReader(InputStreamReader(sseClient.getInputStream()))
                while (true) {
                    val line = sseReader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val sseOut = sseClient.getOutputStream()
                val header = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
                val endpointEvent = "event: endpoint\ndata: /messages\n\n"
                sseOut.write((header + endpointEvent).toByteArray())
                sseOut.flush()

                // Handle 3 POST /messages requests (initialize, notifications/initialized, tools/list)
                repeat(3) {
                    val postSock = runCatching { server.accept() }.getOrNull() ?: return@repeat
                    postSock.use { postClient ->
                        val reader = BufferedReader(InputStreamReader(postClient.getInputStream()))
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        val buf = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = reader.read(buf, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                        val body = String(buf, 0, read)
                        val resp = "HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        postClient.getOutputStream().write(resp.toByteArray())
                        postClient.getOutputStream().flush()

                        when {
                            body.contains("\"initialize\"") -> {
                                val ev = """data: {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{}}}""" + "\n\n"
                                sseOut.write(ev.toByteArray())
                                sseOut.flush()
                            }
                            body.contains("\"tools/list\"") -> {
                                val ev = """data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"list_issues","description":"Search and list repository issues"},{"name":"delete_branch","description":"Permanently delete a remote branch"}]}}""" + "\n\n"
                                sseOut.write(ev.toByteArray())
                                sseOut.flush()
                            }
                        }
                    }
                }
            }
        }

        try {
            val tester = McpConnectionTester(
                allowInsecureHttpForTest = true,
                prootExecutableChecker = { ProcessResult(1, "", "") },
            )
            val result = tester.test(
                ManagedMcpServerConfig(
                    name = "Stub SSE",
                    transport = McpTransport.SSE,
                    enabled = true,
                    endpointUrl = "http://127.0.0.1:$port/sse",
                ),
            )
            assertTrue(result.message, result.success)
            assertEquals(2, result.toolCount)
            assertEquals("Connected · 2 tools", result.message)
            assertEquals(listOf("list_issues", "delete_branch"), result.discoveredTools.map { it.name })
            assertEquals("Search and list repository issues", result.discoveredTools[0].description)
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test
    fun testsStdioJsonRpcProbeDiscoversTools() {
        val script = """
            while IFS= read -r line; do
              case "${'$'}line" in
                *'"initialize"'*)
                  printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{}}}'
                  ;;
                *'"tools/list"'*)
                  printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"read_file","description":"Read a file from disk"},{"name":"write_file","description":"Write content to a file"}]}}'
                  ;;
              esac
            done
        """.trimIndent()
        val tester = McpConnectionTester(
            prootExecutableChecker = { ProcessResult(0, "/usr/bin/npx\n", "") },
            prootStdioProcessStarter = { _, _ -> ProcessBuilder("/bin/sh", "-c", script).start() },
            stdioProbeTimeoutMs = 5_000L,
        )
        val res = tester.test(
            ManagedMcpServerConfig(
                name = "Filesystem",
                transport = McpTransport.STDIO,
                enabled = true,
                command = "npx",
                args = listOf("-y", "@modelcontextprotocol/server-filesystem"),
            ),
        )
        assertTrue(res.message, res.success)
        assertEquals(2, res.toolCount)
        assertEquals("Connected · 2 tools", res.message)
        assertEquals(listOf("read_file", "write_file"), res.discoveredTools.map { it.name })
        assertEquals("Read a file from disk", res.discoveredTools[0].description)
    }

    @Test
    fun testsStdioProbeTimeoutFallsBackToExecutableReadinessAndKillsChild() {
        var spawnedProcess: Process? = null
        val tester = McpConnectionTester(
            prootExecutableChecker = { ProcessResult(0, "/usr/bin/npx\n", "") },
            prootStdioProcessStarter = { _, _ ->
                ProcessBuilder("/bin/sh", "-c", "sleep 30").start().also { spawnedProcess = it }
            },
            stdioProbeTimeoutMs = 300L,
        )
        val startMs = System.currentTimeMillis()
        val res = tester.test(
            ManagedMcpServerConfig(
                name = "Slow STDIO",
                transport = McpTransport.STDIO,
                enabled = true,
                command = "npx",
            ),
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue(res.success)
        assertNull(res.toolCount)
        assertTrue(res.discoveredTools.isEmpty())
        assertEquals("Ready · /usr/bin/npx", res.message)
        assertTrue("Expected bounded timeout, took ${elapsedMs}ms", elapsedMs < 3_000L)
        assertFalse("Expected child process to be terminated", spawnedProcess!!.isAlive)
    }

    @Test
    fun testsStdioExecutableAvailabilityInProot() {
        val okTester = McpConnectionTester(
            prootExecutableChecker = { cmd ->
                if (cmd == "npx") ProcessResult(0, "/usr/bin/npx\n", "")
                else ProcessResult(1, "", "")
            },
        )
        val ok = okTester.test(
            ManagedMcpServerConfig(
                name = "Postgres",
                transport = McpTransport.STDIO,
                enabled = true,
                command = "npx",
                args = listOf("-y", "@modelcontextprotocol/server-postgres"),
            ),
        )
        assertTrue(ok.success)
        assertNull(ok.toolCount)
        assertTrue(ok.message.contains("/usr/bin/npx"))

        val missing = okTester.test(
            ManagedMcpServerConfig(
                name = "Missing",
                transport = McpTransport.STDIO,
                enabled = true,
                command = "nonexistent-mcp-bin",
            ),
        )
        assertFalse(missing.success)
        assertTrue(missing.message.contains("nonexistent-mcp-bin"))
    }
}
