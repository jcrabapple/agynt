package us.snakepit.agynt

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.File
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
}
