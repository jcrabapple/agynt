package us.snakepit.agynt

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class McpStartupOrderingTest {

    private lateinit var app: AgyntApp
    private lateinit var mainThread: Thread

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mainThread = Looper.getMainLooper().thread
    }

    @After
    fun tearDown() {
        app.onMcpConfigSync = null
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    @Test
    fun syncMcpConfigStartsOrWaitsForServerAndWritesValidLoopbackConfig() = runBlocking {
        // Wait for initial startup job, then stop server and remove config to test
        // cold/racy syncMcpConfig() calls (e.g. from onBeforeConnect / onWorkspaceSeeded).
        app.mcpInitJob.join()
        app.mcpServer.stop()
        assertFalse(app.mcpServer.isRunning)

        val cfgFile = File(app.runtimeManager.paths.homeDir, ".gemini/config/mcp_config.json")
        cfgFile.delete()
        assertFalse(cfgFile.exists())

        val syncThreads = CopyOnWriteArrayList<Thread>()
        app.onMcpConfigSync = { syncThreads.add(it) }

        // Fire concurrent callers from Dispatchers.IO as ProotRuntimeManager / transports do.
        val jobs = (1..4).map {
            async(Dispatchers.IO) {
                app.syncMcpConfig()
            }
        }
        jobs.awaitAll()

        assertTrue("Expected mcpServer to be started by syncMcpConfig()", app.mcpServer.isRunning)
        assertTrue("Expected non-zero ephemeral port", app.mcpServer.port > 0)
        assertTrue("Expected non-empty bearer token", app.mcpServer.bearerToken.isNotBlank())
        assertTrue("Expected syncMcpConfig calls off main thread", syncThreads.none { it == mainThread })

        assertTrue("Expected mcp_config.json to be written", cfgFile.isFile)
        val root = Json.parseToJsonElement(cfgFile.readText()).jsonObject
        val server = root["mcpServers"]!!.jsonObject[us.snakepit.agynt.mcp.McpConfigRegistrar.SERVER_NAME]!!.jsonObject
        val url = server["serverUrl"]!!.jsonPrimitive.contentOrNull.orEmpty()
        val auth = server["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.contentOrNull.orEmpty()

        assertEquals("http://127.0.0.1:${app.mcpServer.port}/mcp", url)
        assertEquals("Bearer ${app.mcpServer.bearerToken}", auth)
    }
}
