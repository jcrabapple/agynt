package us.snakepit.agynt

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.CloudRemoteAgentTransport
import us.snakepit.agynt.acp.LocalProotAcpTransport
import us.snakepit.agynt.acp.TransportState
import us.snakepit.agynt.runtime.ProotRuntimeManager

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class TransportScopeLifecycleTest {

    private lateinit var app: AgyntApp
    private lateinit var runtimeManager: ProotRuntimeManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runtimeManager = ProotRuntimeManager(app)
        runtimeManager.ensureDirectories()
    }

    @After
    fun tearDown() {
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    @Test
    fun cloudTransportCancelsInternalScopeOnDisconnectAndRecreatesOnNextPrompt() = runBlocking {
        val transport = CloudRemoteAgentTransport(
            runtimeManager = runtimeManager,
            projectName = "demo",
            agyVersion = "1.6.5",
            onBeforeRun = {},
        )
        assertFalse(transport.hasActiveScopeForTesting())

        transport.connect()
        assertTrue(transport.state.value is TransportState.Connected)

        transport.send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "session/prompt")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "cloud_12345678")
                        put(
                            "prompt",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", "hello")
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
        assertTrue("Expected active internal scope while prompt is running", transport.hasActiveScopeForTesting())

        transport.disconnect(graceful = false)
        assertFalse("Expected internal scope to be cancelled after disconnect()", transport.hasActiveScopeForTesting())
        assertTrue(transport.state.value is TransportState.Disconnected)

        // Reconnect and dispatch a second prompt: fresh internal scope is created and later cancelled.
        transport.connect()
        transport.send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 2)
                put("method", "session/prompt")
                put(
                    "params",
                    buildJsonObject {
                        put("sessionId", "cloud_12345678")
                        put("prompt", buildJsonArray {})
                    },
                )
            },
        )
        assertTrue("Expected fresh active scope after reconnect + prompt", transport.hasActiveScopeForTesting())

        transport.disconnect(graceful = false)
        assertFalse(transport.hasActiveScopeForTesting())
        assertTrue(transport.state.value is TransportState.Disconnected)
    }

    @Test
    fun localProotTransportDoesNotLeakScopeOnFailedConnectOrDisconnect() = runBlocking {
        val transport = LocalProotAcpTransport(
            runtimeManager = runtimeManager,
            agentName = "agynt",
        )
        assertFalse(transport.hasActiveScopeForTesting())

        val failed = runCatching { transport.connect() }
        assertTrue("Expected connect() without native proot binary to fail", failed.isFailure)
        assertFalse("Failed connect() must not leave an active scope", transport.hasActiveScopeForTesting())
        assertTrue(transport.state.value is TransportState.Error)

        transport.disconnect(graceful = false)
        assertFalse(transport.hasActiveScopeForTesting())
        assertTrue(transport.state.value is TransportState.Disconnected)
    }
}
