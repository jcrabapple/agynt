package us.snakepit.agynt

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import us.snakepit.agynt.runtime.IdleProcessReaper

@OptIn(ExperimentalCoroutinesApi::class)
class IdleProcessReaperTest {

    @Test
    fun firesAfterTimeoutAndResetsOnBusyOrRepeatedIdle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        var fired = 0
        var timeoutMs = 10_000L

        val reaper = IdleProcessReaper(
            scope = scope,
            timeoutMsProvider = { timeoutMs },
            onTimeout = { fired++ },
        )

        reaper.markIdle()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(0, fired)

        // Reset countdown
        reaper.markIdle()
        advanceTimeBy(8_000L)
        runCurrent()
        assertEquals(0, fired)

        // Cancel when busy
        reaper.markBusy()
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(0, fired)

        // Normal expiration
        reaper.markIdle()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, fired)

        // Disabled when timeout == 0
        timeoutMs = 0L
        reaper.markIdle()
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, fired)
    }
}
