package us.snakepit.agynt

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.runtime.BatchedStartupProbe
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.ProotRuntimeManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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
class ProotBootstrapRegressionTest {

    private lateinit var app: AgyntApp
    private lateinit var manager: ProotRuntimeManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        manager = ProotRuntimeManager(app)
        manager.ensureDirectories()
        manager.prepareNativeSymlinksOverride = {}
    }

    @After
    fun tearDown() {
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private fun seedReadyToResumeFilesystem() {
        File(manager.paths.rootfsDir, ".rootfs_ready").writeText("Debian Bookworm\n")
        File(manager.paths.rootfsDir, "etc/ssl/certs/ca-certificates.crt").apply {
            parentFile?.mkdirs()
            writeText("-----BEGIN CERTIFICATE-----\n")
        }
        File(manager.paths.rootfsDir, "usr/bin/curl").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true)
        }
        File(manager.paths.homeDir, ".local/bin/agy").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\necho 1.8.0\n")
            setExecutable(true)
        }
        assertEquals(InstallProbeResult.READY_TO_RESUME, manager.probeInstallState())
    }

    private fun batchedProbeStdout(version: String, authRc: Int): String = """
        ${BatchedStartupProbe.VER_RC_PREFIX}0
        ${BatchedStartupProbe.VER_BEGIN_MARKER}
        $version
        ${BatchedStartupProbe.VER_END_MARKER}
        ${BatchedStartupProbe.AUTH_RC_PREFIX}$authRc
    """.trimIndent() + "\n"

    @Test
    fun readyToResumeBootstrapRunsAtMostOneProotOneResolvWriteAndZeroStorageWalks() = runBlocking {
        seedReadyToResumeFilesystem()

        val prootInvocations = AtomicInteger(0)
        val resolvWrites = AtomicInteger(0)
        val storageWalks = AtomicInteger(0)

        manager.onResolvConfWritten = { _, _ -> resolvWrites.incrementAndGet() }
        manager.onMeasureStorageCalled = { storageWalks.incrementAndGet() }
        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = batchedProbeStdout("1.8.0", authRc = 0), stderr = "")
        }

        manager.bootstrap()

        val state = manager.state.value
        assertTrue("Expected BootstrapState.Ready, got $state", state is BootstrapState.Ready)
        val ready = state as BootstrapState.Ready
        assertEquals("1.8.0", ready.agyVersion)
        assertNull("Expected storage to be deferred until on-demand calculation", ready.storage)
        assertNull("Expected storageMetrics flow to remain null until requested", manager.storageMetrics.value)
        assertNotNull("Expected lastBootstrapElapsedMs to be recorded", manager.lastBootstrapElapsedMs)
        assertEquals(manager.lastBootstrapElapsedMs, ready.bootstrapElapsedMs)

        assertEquals("Expected at most one proot subprocess on READY_TO_RESUME launch", 1, prootInvocations.get())
        assertEquals("Expected at most one etc/resolv.conf write during bootstrap", 1, resolvWrites.get())
        assertEquals("Expected zero measureStorageUsage() calls during bootstrap", 0, storageWalks.get())
    }

    @Test
    fun readyToResumeBootstrapTransitionsToAwaitingSignInWhenAuthStatusNonZero() = runBlocking {
        seedReadyToResumeFilesystem()

        val prootInvocations = AtomicInteger(0)
        val storageWalks = AtomicInteger(0)

        manager.onMeasureStorageCalled = { storageWalks.incrementAndGet() }
        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = batchedProbeStdout("1.8.0", authRc = 1), stderr = "")
        }

        manager.bootstrap()

        assertEquals(BootstrapState.AwaitingSignIn, manager.state.value)
        assertEquals(1, prootInvocations.get())
        assertEquals(0, storageWalks.get())
    }

    @Test
    fun refreshReadyStateUsesSingleBatchedProotAndSkipsSynchronousStorageWalk() = runBlocking {
        seedReadyToResumeFilesystem()

        val prootInvocations = AtomicInteger(0)
        val storageWalks = AtomicInteger(0)

        manager.onMeasureStorageCalled = { storageWalks.incrementAndGet() }
        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = batchedProbeStdout("1.8.1", authRc = 0), stderr = "")
        }

        manager.refreshReadyState()

        val state = manager.state.value
        assertTrue("Expected BootstrapState.Ready, got $state", state is BootstrapState.Ready)
        assertEquals("1.8.1", (state as BootstrapState.Ready).agyVersion)
        assertEquals(1, prootInvocations.get())
        assertEquals(0, storageWalks.get())
    }

    @Test
    fun pruneOldBackupsChecksAgyVersionOnlyOnce() = runBlocking {
        seedReadyToResumeFilesystem()
        File(manager.paths.homeDir, ".local/bin/agy.12345.old").writeText("old-backup")

        val prootInvocations = AtomicInteger(0)
        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = "1.8.0\n", stderr = "")
        }

        val removed = manager.pruneOldBackups()
        assertEquals(1, removed)
        assertEquals("Expected pruneOldBackups() to invoke readAgyVersion() once", 1, prootInvocations.get())
    }

    @Test
    fun bootstrapSingleFlightCoalescesConcurrentDoubleTaps() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        seedReadyToResumeFilesystem()

        val prootInvocations = AtomicInteger(0)
        val enteredRunner = CountDownLatch(1)
        val releaseRunner = CountDownLatch(1)

        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            enteredRunner.countDown()
            assertTrue(releaseRunner.await(5, TimeUnit.SECONDS))
            ProcessResult(exitCode = 0, stdout = batchedProbeStdout("1.8.0", authRc = 0), stderr = "")
        }

        coroutineScope {
            val first = async { manager.bootstrap() }
            assertTrue(enteredRunner.await(3, TimeUnit.SECONDS))
            val second = async { manager.bootstrap() }
            kotlinx.coroutines.delay(50)
            assertEquals("Concurrent bootstrap() must coalesce into one flight", 1, prootInvocations.get())
            releaseRunner.countDown()
            first.await()
            second.await()
        }
        assertEquals(1, prootInvocations.get())
        assertTrue(manager.state.value is BootstrapState.Ready)
    }

    @Test
    fun bootstrapCancellationPropagatesInsteadOfOverwritingWithFailed() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        seedReadyToResumeFilesystem()
        val enteredInstaller = CountDownLatch(1)
        val releaseInstaller = CountDownLatch(1)
        File(manager.paths.homeDir, ".local/bin/agy").delete()

        val fakeProc = SleepingFakeProcess(releaseInstaller)
        manager.installerProcessStarter = {
            enteredInstaller.countDown()
            fakeProc
        }

        val job = launch {
            manager.bootstrap()
        }
        assertTrue(enteredInstaller.await(3, TimeUnit.SECONDS))
        job.cancel()
        job.join()

        assertTrue("Expected job to be cancelled", job.isCancelled)
        assertTrue("Expected installer process to be destroyed on cancel", fakeProc.destroyed.get())
        assertFalse(
            "Cancellation must not map to BootstrapState.Failed, got ${manager.state.value}",
            manager.state.value is BootstrapState.Failed,
        )
    }

    @Test
    fun installAgyCliTimesOutAndDestroysHungProcess() = runBlocking {
        File(manager.paths.rootfsDir, ".rootfs_ready").writeText("Debian Bookworm\n")
        File(manager.paths.rootfsDir, "etc/ssl/certs/ca-certificates.crt").apply {
            parentFile?.mkdirs()
            writeText("cert\n")
        }
        File(manager.paths.rootfsDir, "usr/bin/curl").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true)
        }
        val fakeProc = SleepingFakeProcess(CountDownLatch(1))
        manager.installerTimeoutMs = 150L
        manager.installerProcessStarter = { fakeProc }

        manager.bootstrap()

        val state = manager.state.value
        assertTrue("Expected Failed state on installer timeout, got $state", state is BootstrapState.Failed)
        val failed = state as BootstrapState.Failed
        assertEquals("install_agy", failed.step)
        assertTrue(failed.message.contains("timed out"))
        assertTrue(fakeProc.destroyed.get())
    }

    @Test
    fun runProotOneShotBoundsLargeOutputAndDestroysOnTimeout() {
        val largeStdout = ("x".repeat(1024) + "\n").repeat(350) // > 350 KB
        val largeStderr = ("e".repeat(1024) + "\n").repeat(350)
        manager.processStarterOverride = { _, _ ->
            StaticFakeProcess(exitCode = 0, stdout = largeStdout, stderr = largeStderr)
        }

        val bounded = manager.runProotOneShot(listOf("/bin/echo"), timeoutMs = 5_000L)
        assertEquals(0, bounded.exitCode)
        assertFalse(bounded.timedOut)
        assertTrue(bounded.stdout.length <= 256 * 1024)
        assertTrue(bounded.stderr.length <= 256 * 1024)

        val hung = SleepingFakeProcess(CountDownLatch(1))
        manager.processStarterOverride = { _, _ -> hung }
        val timedOut = manager.runProotOneShot(listOf("/bin/sleep"), timeoutMs = 100L)
        assertTrue(timedOut.timedOut)
        assertEquals(-1, timedOut.exitCode)
        assertTrue(hung.destroyed.get())
    }

    @Test
    fun updateAgyCliSurfacesFailureWhenExitNonZeroEvenIfOldBinaryStillExists() = runBlocking {
        seedReadyToResumeFilesystem()
        manager.prootRunner = { cmd, _, _ ->
            if (cmd.contains("update")) {
                ProcessResult(exitCode = 1, stdout = "", stderr = "network unreachable")
            } else {
                ProcessResult(exitCode = 0, stdout = "1.8.0\n", stderr = "")
            }
        }

        val res = manager.updateAgyCli()
        assertEquals(1, res.exitCode)
        val logs = manager.logLines.value
        assertTrue(logs.any { it.contains("agy update failed (exit 1)") })
        assertFalse(logs.any { it.contains("agy update finished") })
    }

    @Test
    fun bootstrapRejectsLowFreeStorageBeforeDownloadingRootfs() = runBlocking {
        File(manager.paths.rootfsDir, ".rootfs_ready").delete()
        manager.usableSpaceProvider = { 100L * 1024L * 1024L }

        manager.bootstrap()

        val state = manager.state.value
        assertTrue("Expected BootstrapState.Failed on low disk space, got $state", state is BootstrapState.Failed)
        val failed = state as BootstrapState.Failed
        assertEquals("download_rootfs", failed.step)
        assertTrue(failed.message.contains("Insufficient free storage"))
    }

    @Test
    fun initializeOnLaunchSkipsBootstrapWhenAlreadyReadyAndInstalled() = runBlocking {
        seedReadyToResumeFilesystem()

        val prootInvocations = AtomicInteger(0)
        manager.prootRunner = { _, _, _ ->
            prootInvocations.incrementAndGet()
            ProcessResult(exitCode = 0, stdout = batchedProbeStdout("1.8.0", authRc = 0), stderr = "")
        }

        // Initial launch bootstraps once and reaches Ready.
        manager.initializeOnLaunch()
        assertTrue(manager.state.value is BootstrapState.Ready)
        assertEquals(1, prootInvocations.get())

        // Warm re-launch sees Ready + READY_TO_RESUME and skips proot completely.
        manager.initializeOnLaunch()
        assertTrue(manager.state.value is BootstrapState.Ready)
        assertEquals("Expected warm initializeOnLaunch() to skip redundant proot probe", 1, prootInvocations.get())
    }

    private class SleepingFakeProcess(private val releaseLatch: CountDownLatch) : Process() {
        private val stdoutOut = PipedOutputStream()
        private val stdoutIn = PipedInputStream(stdoutOut, 4096)
        private val alive = AtomicBoolean(true)
        val destroyed = AtomicBoolean(false)

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = stdoutIn
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            releaseLatch.await()
            return if (destroyed.get()) 143 else 0
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean =
            releaseLatch.await(timeout, unit)

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("alive")
            return if (destroyed.get()) 143 else 0
        }

        override fun isAlive(): Boolean = alive.get()

        override fun destroy() {
            destroyed.set(true)
            alive.set(false)
            runCatching { stdoutOut.close() }
            releaseLatch.countDown()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }

    private class StaticFakeProcess(
        private val exitCode: Int,
        stdout: String,
        stderr: String,
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(Charsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(Charsets.UTF_8))

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = exitCode
        override fun isAlive(): Boolean = false
        override fun destroy() = Unit
        override fun destroyForcibly(): Process = this
    }
}
