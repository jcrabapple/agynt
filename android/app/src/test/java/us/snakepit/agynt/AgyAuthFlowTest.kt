package us.snakepit.agynt

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SecretRedactor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class AgyAuthFlowTest {

    private lateinit var app: AgyntApp
    private lateinit var runtimeManager: ProotRuntimeManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runtimeManager = ProotRuntimeManager(app)
        runtimeManager.ensureDirectories()
        // Pretend agy binary exists so checkAuthStatus/refreshReadyState use prootRunner
        java.io.File(runtimeManager.paths.homeDir, ".local/bin/agy").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true)
        }
    }

    @After
    fun tearDown() {
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    private class FakeInteractiveProcess(
        private val holdEofLatch: CountDownLatch? = null,
    ) : Process() {
        private val stdoutOut = PipedOutputStream()
        private val stdoutIn = PipedInputStream(stdoutOut, 4096)
        private val stdinOut = PipedOutputStream()
        private val stdinIn = PipedInputStream(stdinOut, 4096)
        private val alive = AtomicBoolean(true)
        private val exitLatch = CountDownLatch(1)
        val readerClosedLatch = CountDownLatch(1)

        private val wrappedStdout = object : InputStream() {
            override fun read(): Int {
                val b = stdoutIn.read()
                if (b < 0) holdEofLatch?.await(5, TimeUnit.SECONDS)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = stdoutIn.read(b, off, len)
                if (n < 0) holdEofLatch?.await(5, TimeUnit.SECONDS)
                return n
            }

            override fun close() {
                stdoutIn.close()
                readerClosedLatch.countDown()
            }
        }

        @Volatile
        private var exitCodeValue: Int = 0

        val destroyed = AtomicBoolean(false)

        fun emitStdout(text: String) {
            stdoutOut.write(text.toByteArray(Charsets.UTF_8))
            stdoutOut.flush()
        }

        fun closeStdout() {
            runCatching { stdoutOut.close() }
        }

        fun readSubmittedLine(timeoutMs: Long = 3_000L): String? {
            val deadline = System.currentTimeMillis() + timeoutMs
            val sb = StringBuilder()
            while (System.currentTimeMillis() < deadline) {
                if (stdinIn.available() > 0) {
                    val b = stdinIn.read()
                    if (b < 0) break
                    if (b == '\n'.code) return sb.toString().trimEnd('\r')
                    sb.append(b.toChar())
                } else {
                    Thread.sleep(10)
                }
            }
            return null
        }

        fun finishWithExit(code: Int) {
            exitCodeValue = code
            alive.set(false)
            closeStdout()
            exitLatch.countDown()
        }

        override fun getOutputStream(): OutputStream = stdinOut
        override fun getInputStream(): InputStream = wrappedStdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            exitLatch.await()
            return exitCodeValue
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean =
            exitLatch.await(timeout, unit)

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("still running")
            return exitCodeValue
        }

        override fun isAlive(): Boolean = alive.get()

        override fun destroy() {
            destroyed.set(true)
            exitCodeValue = 143
            alive.set(false)
            runCatching { stdoutOut.close() }
            runCatching { stdinOut.close() }
            exitLatch.countDown()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }

    @Test
    fun parsesGoogleOauthUrlStrippingAnsiSequences() {
        val raw = "\u001B[36mOpen this URL in your browser:\u001B[0m\n" +
            "  \u001B[4mhttps://accounts.google.com/o/oauth2/v2/auth?client_id=123&scope=openid\u001B[0m\n" +
            "Paste the authorization code:"
        assertEquals(
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=123&scope=openid",
            AgyAuthFlow.parseAuthUrl(raw),
        )
    }

    @Test
    fun ignoresNonAuthUrls() {
        val noise = "Docs: https://antigravity.google/docs/cli and https://example.com/hello"
        assertNull(AgyAuthFlow.parseAuthUrl(noise))
    }

    @Test
    fun redactorMasksSensitiveTokens() {
        val sample = "Authorization: Bearer ya29.a0AfH6SMC_1234567890 AIzaSyD12345678901234567890123456 API_KEY=supersecret"
        val redacted = SecretRedactor.redact(sample)
        assertEquals(
            "Authorization: Bearer [REDACTED] [REDACTED_API_KEY] API_KEY=[REDACTED]",
            redacted,
        )
    }

    @Test
    fun generationGuardPreventsOldProcessFinallyFromClobberingRestartedLogin() = runBlocking {
        val holdProc1Eof = CountDownLatch(1)
        val proc1 = FakeInteractiveProcess(holdEofLatch = holdProc1Eof)
        val proc2 = FakeInteractiveProcess()
        val starts = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)

        runtimeManager.prootRunner = { _, _, _ ->
            ProcessResult(exitCode = 0, stdout = "1.8.0\n", stderr = "")
        }

        val flow = AgyAuthFlow(runtimeManager)
        flow.processStarter = {
            if (starts.getAndIncrement() == 0) {
                firstStarted.countDown()
                proc1
            } else {
                secondStarted.countDown()
                proc2
            }
        }

        flow.startLogin()
        assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
        proc1.emitStdout("Open https://accounts.google.com/o/oauth2/v2/auth?client_id=one\n")
        awaitCondition { flow.state.value is AuthUiState.AwaitingCode }

        // Rapid restart while proc1's reader is still blocked before exiting into finally
        flow.startLogin()
        assertTrue(secondStarted.await(3, TimeUnit.SECONDS))
        assertTrue("Old process should be destroyed on restart", proc1.destroyed.get())

        proc2.emitStdout("Open https://accounts.google.com/o/oauth2/v2/auth?client_id=two\n")
        awaitCondition {
            val st = flow.state.value
            st is AuthUiState.AwaitingCode && st.authUrl.contains("client_id=two")
        }

        // Now release proc1's reader and wait until proc1's finally has closed reader & executed
        holdProc1Eof.countDown()
        assertTrue(proc1.readerClosedLatch.await(3, TimeUnit.SECONDS))
        Thread.sleep(30)

        // Submit code -> must reach proc2 (proving proc1's finally did NOT clear stdinWriter)
        flow.submitCode("auth-code-2")
        assertEquals("auth-code-2", proc2.readSubmittedLine())
        assertTrue(flow.state.value is AuthUiState.Submitting)

        proc2.finishWithExit(0)
        awaitCondition { flow.state.value is AuthUiState.Authenticated }
        assertFalse(proc2.destroyed.get())
    }

    @Test
    fun cancelDoesNotReportFailedStateAndDestroysActiveProcess() = runBlocking {
        val proc = FakeInteractiveProcess()
        val started = CountDownLatch(1)
        val flow = AgyAuthFlow(runtimeManager)
        flow.processStarter = {
            started.countDown()
            proc
        }

        flow.startLogin()
        assertTrue(started.await(3, TimeUnit.SECONDS))
        proc.emitStdout("Starting login...\n")
        awaitCondition { flow.state.value is AuthUiState.Starting }

        flow.cancel()
        assertTrue(proc.destroyed.get())
        assertEquals(AuthUiState.Idle, flow.state.value)

        // Give cancelled reader coroutine time to finish finally/catch — must remain Idle, never Failed!
        Thread.sleep(100)
        assertEquals(AuthUiState.Idle, flow.state.value)
    }

    @Test
    fun authTimeoutDestroysHungProcessAndReportsFailed() = runBlocking {
        val proc = FakeInteractiveProcess()
        val flow = AgyAuthFlow(runtimeManager)
        flow.authTimeoutMs = 150L
        flow.processStarter = { proc }

        flow.startLogin()
        awaitCondition(timeoutMs = 4_000L) { flow.state.value is AuthUiState.Failed }

        val failed = flow.state.value as AuthUiState.Failed
        assertTrue("Expected timeout failure message, got: ${failed.message}", failed.message.contains("timed out"))
        assertTrue("Expected hung process to be destroyed on timeout", proc.destroyed.get())
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15)
        }
        assertTrue("Timed out waiting for condition; state=${runtimeManager.state.value}", predicate())
    }
}
