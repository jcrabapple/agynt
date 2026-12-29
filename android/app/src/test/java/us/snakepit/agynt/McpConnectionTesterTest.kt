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
        } finally {
            server.close()
            worker.join(2000)
        }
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
