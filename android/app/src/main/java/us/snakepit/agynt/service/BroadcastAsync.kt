package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal fun BroadcastReceiver.goAsyncOn(
    scope: CoroutineScope,
    onFinally: () -> Unit = {},
    block: suspend () -> Unit,
) {
    val pending = goAsync()
    val finished = AtomicBoolean(false)
    fun finishOnce() {
        if (finished.compareAndSet(false, true)) {
            try {
                onFinally()
            } finally {
                pending?.finish()
            }
        }
    }
    try {
        val job = scope.launch {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep BroadcastReceiver coroutine failures non-fatal to the app process.
            } finally {
                finishOnce()
            }
        }
        job.invokeOnCompletion { finishOnce() }
    } catch (_: Throwable) {
        finishOnce()
    }
}
