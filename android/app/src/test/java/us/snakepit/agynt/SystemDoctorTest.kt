package us.snakepit.agynt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.runtime.DoctorCheckStatus
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.runtime.McpServerSnapshot
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.runtime.SystemDoctorProbe
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class SystemDoctorTest {

    private class FakeDoctorProbe(
        var installState: InstallProbeResult = InstallProbeResult.READY_TO_RESUME,
        var missingLibs: List<String> = emptyList(),
        var missingSymlinks: List<String> = emptyList(),
        var hasAgy: Boolean = true,
        var agyVersion: String? = "1.6.5",
        var signedIn: Boolean = true,
        var authThrows: Throwable? = null,
        var mcpSnapshot: McpServerSnapshot = McpServerSnapshot(
            isRunning = true,
            port = 41982,
            serverUrl = "http://127.0.0.1:41982/mcp",
            bearerToken = "test-bearer-token-1234567890abcdef",
        ),
        var mcpHealthy: Boolean = true,
        var storage: StorageMetrics = StorageMetrics(
            rootfsBytes = 400L * 1024 * 1024,
            agyBinaryBytes = 120L * 1024 * 1024,
            oldBackupsBytes = 0L,
            homeBytes = 80L * 1024 * 1024,
            cacheBytes = 12L * 1024 * 1024,
        ),
        var usableBytes: Long = 18L * 1024 * 1024 * 1024,
        var workspaceFiles: List<MemoryFileEntry> = listOf(
            MemoryFileEntry("SOUL.md", "SOUL.md", "core", true, 2048L, 0L),
            MemoryFileEntry("USER.md", "USER.md", "core", true, 1024L, 0L),
            MemoryFileEntry("MEMORY.md", "MEMORY.md", "core", true, 2048L, 0L),
        ),
        var fixedNowMs: Long = 1_760_000_000_000L,
    ) : SystemDoctorProbe {
        var authCheckCalled = false

        override fun probeInstallState(): InstallProbeResult = installState
        override fun missingNativeLibs(): List<String> = missingLibs
        override fun missingNativeSymlinks(): List<String> = missingSymlinks
        override fun hasAgyBinary(): Boolean = hasAgy
        override suspend fun readAgyVersion(): String? = agyVersion
        override suspend fun checkAuthStatus(): Boolean {
            authCheckCalled = true
            authThrows?.let { throw it }
            return signedIn
        }
        override fun mcpServerSnapshot(): McpServerSnapshot = mcpSnapshot
        override suspend fun pingMcpServer(snapshot: McpServerSnapshot, timeoutMs: Int): Boolean = mcpHealthy
        override fun measureStorageUsage(): StorageMetrics = storage
        override fun usableStorageBytes(): Long = usableBytes
        override fun listWorkspaceFiles(): List<MemoryFileEntry> = workspaceFiles
        override fun nowMs(): Long = fixedNowMs
    }

    @Test
    fun allFiveChecksPassWhenRuntimeIsHealthy() = runTest {
        val probe = FakeDoctorProbe()
        val report = SystemDoctor(probe).runChecks()

        assertEquals(5, report.checks.size)
        assertFalse(report.hasFailures)
        assertFalse(report.hasWarnings)
        assertTrue(report.checks.all { it.status == DoctorCheckStatus.PASS })
        assertEquals("1.6.5", report.agyVersion)
        assertTrue(report.checks[0].summary.contains("agy 1.6.5"))
        assertEquals("Signed in", report.checks[1].summary)
        assertEquals("127.0.0.1:41982 · Healthy", report.checks[2].summary)
    }

    @Test
    fun missingRootfsFailsRootfsAndSkipsAgyAuthWithoutCrashing() = runTest {
        val probe = FakeDoctorProbe(
            installState = InstallProbeResult.FRESH,
            hasAgy = false,
            agyVersion = null,
            authThrows = IllegalStateException("should not invoke proot when agy is absent"),
            workspaceFiles = emptyList(),
        )
        val report = SystemDoctor(probe).runChecks()

        val rootfs = report.checks.first { it.id == SystemDoctor.CHECK_ID_ROOTFS }
        val auth = report.checks.first { it.id == SystemDoctor.CHECK_ID_AUTH }
        assertEquals(DoctorCheckStatus.FAIL, rootfs.status)
        assertEquals(DoctorCheckStatus.SKIPPED, auth.status)
        assertFalse(probe.authCheckCalled)
    }

    @Test
    fun partialInstallAndMissingSymlinksReturnWarnAndMissingNativeLibsFail() = runTest {
        val partialReport = SystemDoctor(
            FakeDoctorProbe(installState = InstallProbeResult.PARTIAL, hasAgy = false),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.WARN,
            partialReport.checks.first { it.id == SystemDoctor.CHECK_ID_ROOTFS }.status,
        )

        val missingSymlinkReport = SystemDoctor(
            FakeDoctorProbe(missingSymlinks = listOf("libtalloc.so.2")),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.WARN,
            missingSymlinkReport.checks.first { it.id == SystemDoctor.CHECK_ID_ROOTFS }.status,
        )

        val missingNativeReport = SystemDoctor(
            FakeDoctorProbe(missingLibs = listOf("libproot.so")),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.FAIL,
            missingNativeReport.checks.first { it.id == SystemDoctor.CHECK_ID_ROOTFS }.status,
        )
    }

    @Test
    fun signedOutAgyFailsAuthCheck() = runTest {
        val report = SystemDoctor(FakeDoctorProbe(signedIn = false)).runChecks()
        val auth = report.checks.first { it.id == SystemDoctor.CHECK_ID_AUTH }
        assertEquals(DoctorCheckStatus.FAIL, auth.status)
        assertEquals("Signed out", auth.summary)
    }

    @Test
    fun stoppedAndUnreachableMcpServerReportFailAndWarn() = runTest {
        val stoppedReport = SystemDoctor(
            FakeDoctorProbe(
                mcpSnapshot = McpServerSnapshot(isRunning = false, port = 0, serverUrl = "http://127.0.0.1:0/mcp", bearerToken = ""),
            ),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.FAIL,
            stoppedReport.checks.first { it.id == SystemDoctor.CHECK_ID_MCP }.status,
        )

        val unreachableReport = SystemDoctor(
            FakeDoctorProbe(mcpHealthy = false),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.WARN,
            unreachableReport.checks.first { it.id == SystemDoctor.CHECK_ID_MCP }.status,
        )
    }

    @Test
    fun lowFreeSpaceReturnsWarnAndFailThresholds() = runTest {
        val warnReport = SystemDoctor(
            FakeDoctorProbe(usableBytes = 512L * 1024 * 1024),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.WARN,
            warnReport.checks.first { it.id == SystemDoctor.CHECK_ID_STORAGE }.status,
        )

        val failReport = SystemDoctor(
            FakeDoctorProbe(usableBytes = 128L * 1024 * 1024),
        ).runChecks()
        assertEquals(
            DoctorCheckStatus.FAIL,
            failReport.checks.first { it.id == SystemDoctor.CHECK_ID_STORAGE }.status,
        )
    }

    @Test
    fun largePromptFilesTriggerWarnAndFail() = runTest {
        val warnFiles = listOf(
            MemoryFileEntry("SOUL.md", "SOUL.md", "core", true, 6_000L, 0L),
            MemoryFileEntry("USER.md", "USER.md", "core", true, 4_000L, 0L),
            MemoryFileEntry("MEMORY.md", "MEMORY.md", "core", true, 4_540L, 0L),
        )
        val warnReport = SystemDoctor(FakeDoctorProbe(workspaceFiles = warnFiles)).runChecks()
        val warnPrompt = warnReport.checks.first { it.id == SystemDoctor.CHECK_ID_PROMPT }
        assertEquals(DoctorCheckStatus.WARN, warnPrompt.status)
        assertTrue(warnPrompt.summary.contains("14.2 KB"))

        val failFiles = listOf(
            MemoryFileEntry("SOUL.md", "SOUL.md", "core", true, 70_000L, 0L),
        )
        val failReport = SystemDoctor(FakeDoctorProbe(workspaceFiles = failFiles)).runChecks()
        assertEquals(
            DoctorCheckStatus.FAIL,
            failReport.checks.first { it.id == SystemDoctor.CHECK_ID_PROMPT }.status,
        )
    }

    @Test
    fun probeLoopbackMcpSucceedsAgainstLocalHttpEndpointAndFailsOnClosedPort() {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = thread(isDaemon = true) {
            runCatching {
                server.accept().use { client ->
                    client.getInputStream().read(ByteArray(1024))
                    val body = """{"jsonrpc":"2.0","id":"doctor-ping","result":{}}"""
                    val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body"
                    client.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    client.getOutputStream().flush()
                }
            }
        }
        try {
            assertTrue(
                SystemDoctor.probeLoopbackMcp(
                    serverUrl = "http://127.0.0.1:$port/mcp",
                    bearerToken = "secret-token",
                    timeoutMs = 2_000,
                ),
            )
        } finally {
            server.close()
            worker.join(1_000)
        }

        // Closed port must return false promptly
        assertFalse(
            SystemDoctor.probeLoopbackMcp(
                serverUrl = "http://127.0.0.1:$port/mcp",
                bearerToken = "secret-token",
                timeoutMs = 500,
            ),
        )
    }

    @Test
    fun buildRedactedBundleStripsAllSensitiveSecretsAndCapsLogLinesTo120() = runTest {
        val report = SystemDoctor(FakeDoctorProbe()).runChecks()
        val secretLogs = listOf(
            "Authorization: Bearer super_secret_jwt_token_1234567890",
            "OAuth token ya29.a0AfB_byC1234567890secretOAuthToken",
            "Google key AIzaSyD1234567890abcdef1234567890abcdef",
            "OpenAI key sk-proj1234567890abcdef1234567890",
            "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEAsecretkeymaterial\n-----END RSA PRIVATE KEY-----",
            "MY_API_TOKEN=topsecretvalue999",
        )
        val manyStderr = (1..100).map { "stderr line $it" }
        val manyBootstrap = (1..100).map { "bootstrap line $it" } + secretLogs

        val bundle = SystemDoctor.buildRedactedBundle(
            report = report,
            bootstrapStateSummary = "Ready (agy 1.6.5)",
            agyVersion = "1.6.5",
            acpServerVersion = "1.6.5",
            stderrTail = manyStderr,
            bootstrapLogs = manyBootstrap,
            appVersion = "0.1.0 (1)",
            deviceSummary = "Android 15",
        )

        // Secrets must never appear in the exported bundle
        assertFalse(bundle.contains("super_secret_jwt_token_1234567890"))
        assertFalse(bundle.contains("ya29.a0AfB_byC1234567890secretOAuthToken"))
        assertFalse(bundle.contains("AIzaSyD1234567890abcdef1234567890abcdef"))
        assertFalse(bundle.contains("sk-proj1234567890abcdef1234567890"))
        assertFalse(bundle.contains("MIIEowIBAAKCAQEAsecretkeymaterial"))
        assertFalse(bundle.contains("topsecretvalue999"))

        // Redaction markers must be present
        assertTrue(bundle.contains("[REDACTED]"))
        assertTrue(bundle.contains("[REDACTED_OAUTH_TOKEN]"))
        assertTrue(bundle.contains("[REDACTED_API_KEY]"))
        assertTrue(bundle.contains("[REDACTED_KEY]"))
        assertTrue(bundle.contains("[REDACTED_PRIVATE_KEY]"))

        // Total exported stderr + bootstrap lines must be capped at 120
        val stderrExported = bundle.lines().count { it.startsWith("stderr line ") }
        val bootstrapExported = bundle.lines().count { it.startsWith("bootstrap line ") }
        assertTrue("Expected <= 120 exported log lines, got ${stderrExported + bootstrapExported + secretLogs.size}",
            stderrExported + bootstrapExported + secretLogs.size <= SystemDoctor.MAX_EXPORTED_LOG_LINES)
    }

    @Test
    fun probeLoopbackMcpSucceedsAgainstRealHardenedMcpServer() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backend = object : PhoneToolBackend {
            override fun deviceStatus(): String = "ok"
            override fun notesSearch(query: String): String = ""
            override fun notesAppend(relativePath: String, content: String): String = ""
            override fun remindersList(includeFired: Boolean): String = ""
            override fun remindersCreate(title: String, notes: String, triggerAtMs: Long): String = ""
            override fun shareInboxList(limit: Int): String = ""
            override fun clipboardRead(): String = ""
            override fun clipboardWrite(text: String): String = ""
            override fun calendarListEvents(daysAhead: Int): String = ""
            override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String): String = ""
            override fun openUrl(url: String): String = ""
            override fun composeEmail(to: String, subject: String, body: String): String = ""
            override fun composeSms(to: String, body: String): String = ""
            override fun postNotification(title: String, body: String): String = ""
            override fun remoteHostsList(): String = ""
            override fun dispatchRemoteTask(hostId: String, workspacePath: String, prompt: String, background: Boolean): String = ""
            override fun screenReadTree(maxNodes: Int): String = ""
            override fun screenDescribeNode(nodeId: String): UiNodeSummary? = null
            override fun screenTap(nodeId: String): String = ""
            override fun screenType(nodeId: String, text: String): String = ""
            override fun screenScroll(direction: ScrollDirection): String = ""
            override fun appLaunch(packageName: String): String = ""
        }
        val broker = ActionGuardBroker(hasAllowRule = { false }, saveAllowRule = {})
        val registry = PhoneToolRegistry(backend = backend, enabledGroupsProvider = { emptySet() }, actionGuardBroker = broker)
        val server = AgyntAndroidMcpServer(registry, scope = scope)
        try {
            server.start()
            assertTrue(
                SystemDoctor.probeLoopbackMcp(
                    serverUrl = server.serverUrl,
                    bearerToken = server.bearerToken,
                    timeoutMs = 2_000,
                ),
            )
            assertFalse(
                SystemDoctor.probeLoopbackMcp(
                    serverUrl = server.serverUrl,
                    bearerToken = "wrong-token",
                    timeoutMs = 2_000,
                ),
            )
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
