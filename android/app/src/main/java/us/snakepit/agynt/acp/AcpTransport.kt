package us.snakepit.agynt.acp

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * Single transport contract shared by local proot `agy acp --stdio`,
 * remote SSH `exec` (Wave 4), and cloud `--remote-agent` (Wave 5).
 */
interface AcpTransport {
    val state: StateFlow<TransportState>
    val incomingFrames: SharedFlow<JsonObject>
    val stderrTail: StateFlow<List<String>>

    suspend fun connect()
    suspend fun send(frame: JsonObject)
    suspend fun disconnect(graceful: Boolean = true)
}
