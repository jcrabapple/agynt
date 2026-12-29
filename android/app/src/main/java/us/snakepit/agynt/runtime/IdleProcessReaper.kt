package us.snakepit.agynt.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coroutine-testable idle countdown that gracefully shuts down the local proot
 * `agy acp` process when Agynt sits idle in the background.
 */
class IdleProcessReaper(
    private val scope: CoroutineScope,
    private val timeoutMsProvider: () -> Long,
    private val onTimeout: suspend () -> Unit,
) {
    private var timerJob: Job? = null

    fun markBusy() {
        timerJob?.cancel()
        timerJob = null
    }

    fun markIdle() {
        timerJob?.cancel()
        val timeoutMs = timeoutMsProvider()
        if (timeoutMs <= 0L) {
            timerJob = null
            return
        }
        timerJob = scope.launch {
            delay(timeoutMs)
            timerJob = null
            onTimeout()
        }
    }

    fun cancel() {
        timerJob?.cancel()
        timerJob = null
    }
}
