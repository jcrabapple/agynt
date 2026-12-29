package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal fun BroadcastReceiver.goAsyncOn(
    scope: CoroutineScope,
    block: suspend () -> Unit,
) {
    val pending = goAsync()
    val finished = AtomicBoolean(false)
    fun finishOnce() {
        if (finished.compareAndSet(false, true)) {
            pending?.finish()
        }
    }
    val job = scope.launch {
        try {
            block()
        } finally {
            finishOnce()
        }
    }
    job.invokeOnCompletion { finishOnce() }
}
