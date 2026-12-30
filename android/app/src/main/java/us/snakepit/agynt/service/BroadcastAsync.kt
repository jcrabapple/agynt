package us.snakepit.agynt.service

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import us.snakepit.agynt.runtime.SecretRedactor
import java.util.concurrent.atomic.AtomicBoolean

internal object BroadcastAsyncDiagnostics {
    const val DEFAULT_TIMEOUT_MS = 9_000L

    @Volatile
    internal var logger: ((tag: String, message: String, error: Throwable?) -> Unit)? = null

    fun warn(tag: String, message: String, error: Throwable? = null) {
        val redacted = SecretRedactor.redact(message)
        logger?.invoke(tag, redacted, error)
        runCatching {
            if (error != null) {
                Log.w(tag, redacted, error)
            } else {
                Log.w(tag, redacted)
            }
        }
    }
}

internal fun BroadcastReceiver.goAsyncOn(
    scope: CoroutineScope,
    timeoutMs: Long = BroadcastAsyncDiagnostics.DEFAULT_TIMEOUT_MS,
    tag: String = this::class.java.simpleName.ifBlank { "BroadcastAsync" },
    onFinally: () -> Unit = {},
    block: suspend () -> Unit,
) {
    val pending = goAsync()
    val finished = AtomicBoolean(false)
    fun finishOnce() {
        if (finished.compareAndSet(false, true)) {
            try {
                onFinally()
            } catch (t: Throwable) {
                BroadcastAsyncDiagnostics.warn(
                    tag,
                    "goAsyncOn onFinally failed (${t::class.java.simpleName}): ${t.message.orEmpty()}",
                    t,
                )
            } finally {
                pending?.finish()
            }
        }
    }
    try {
        val job = scope.launch {
            try {
                withTimeout(timeoutMs) {
                    block()
                }
            } catch (tce: TimeoutCancellationException) {
                BroadcastAsyncDiagnostics.warn(
                    tag,
                    "goAsyncOn timed out after ${timeoutMs}ms: ${tce.message.orEmpty()}",
                    tce,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                BroadcastAsyncDiagnostics.warn(
                    tag,
                    "goAsyncOn failed (${t::class.java.simpleName}): ${t.message.orEmpty()}",
                    t,
                )
            } finally {
                finishOnce()
            }
        }
        job.invokeOnCompletion { finishOnce() }
    } catch (t: Throwable) {
        BroadcastAsyncDiagnostics.warn(
            tag,
            "goAsyncOn launch failed (${t::class.java.simpleName}): ${t.message.orEmpty()}",
            t,
        )
        finishOnce()
    }
}
