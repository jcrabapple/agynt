package us.snakepit.agynt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.accessibility.ScrollDirection
import us.snakepit.agynt.accessibility.UiNodeSummary
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.runtime.DoctorCheckCategory
import us.snakepit.agynt.runtime.DoctorCheckStatus
import us.snakepit.agynt.runtime.DoctorFixAction
import us.snakepit.agynt.runtime.ExternalMcpEndpoint
import us.snakepit.agynt.runtime.ExternalProbeOutcome
import us.snakepit.agynt.runtime.ExternalSshEndpoint
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.runtime.McpServerSnapshot
import us.snakepit.agynt.runtime.StorageMetrics
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.runtime.SystemDoctorProbe
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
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
        var batteryExempt: Boolean = true,
        var exactAlarmsAllowed: Boolean = true,
        var notificationsAllowed: Boolean = true,
        var externalMcpServers: List<ExternalMcpEndpoint> = emptyList(),
        var remoteHosts: List<ExternalSshEndpoint> = emptyList(),
        var mcpProbeHandler: suspend (ExternalMcpEndpoint, Long) -> ExternalProbeOutcome = { _, _ ->
            ExternalProbeOutcome(success = true, summary = "Connected · 5 tools")
        },
        var sshProbeHandler: suspend (ExternalSshEndpoint, Long) -> ExternalProbeOutcome = { _, _ ->
            ExternalProbeOutcome(success = true, summary = "Connected · 24ms")
        },
        var fixedNowMs: Long = 1_760_000_000_000L,
    ) : SystemDoctorProbe {
        var authCheckCalled = false
        val externalMcpProbeCalls = AtomicInteger(0)
        val remoteHostProbeCalls = AtomicInteger(0)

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
        override fun isIgnoringBatteryOptimizations(): Boolean = batteryExempt
        override fun canScheduleExactAlarms(): Boolean = exactAlarmsAllowed
        override fun hasNotificationPermission(): Boolean = notificationsAllowed
        override suspend fun listExternalMcpServers(): List<ExternalMcpEndpoint> = externalMcpServers
        override suspend fun probeExternalMcpServer(
            endpoint: ExternalMcpEndpoint,
            timeoutMs: Long,
        ): ExternalProbeOutcome {
            externalMcpProbeCalls.incrementAndGet()
            return mcpProbeHandler(endpoint, timeoutMs)
        }
        override suspend fun listRemoteHosts(): List<ExternalSshEndpoint> = remoteHosts
        override suspend fun probeRemoteHost(
            endpoint: ExternalSshEndpoint,
            timeoutMs: Long,
        ): ExternalProbeOutcome {
            remoteHostProbeCalls.incrementAndGet()
            return sshProbeHandler(endpoint, timeoutMs)
        }
        override fun nowMs(): Long = fixedNowMs
    }

    @Test
    fun allEightLocalChecksPassWhenRuntimeAndAndroidReliabilityAreHealthy() = runTest {
        val probe = FakeDoctorProbe()
        val report = SystemDoctor(probe).runChecks()

        assertEquals(8, report.checks.size)
        assertEquals(8, report.localCheckCount)
        assertEquals(0, report.liveCheckCount)
        assertFalse(report.liveProbesIncluded)
        assertFalse(report.hasFailures)
        assertFalse(report.hasWarnings)
        assertTrue(report.checks.all { it.status == DoctorCheckStatus.PASS })
        assertTrue(report.checks.all { it.fixAction == null })
        assertEquals("1.6.5", report.agyVersion)

        val battery = report.checks.first { it.id == SystemDoctor.CHECK_ID_BATTERY }
        val alarms = report.checks.first { it.id == SystemDoctor.CHECK_ID_EXACT_ALARMS }
        val notifs = report.checks.first { it.id == SystemDoctor.CHECK_ID_NOTIFICATIONS }
        val rootfs = report.checks.first { it.id == SystemDoctor.CHECK_ID_ROOTFS }
        val auth = report.checks.first { it.id == SystemDoctor.CHECK_ID_AUTH }
        val mcp = report.checks.first { it.id == SystemDoctor.CHECK_ID_MCP }

        assertEquals(DoctorCheckCategory.ANDROID_RELIABILITY, battery.category)
        assertEquals("Unrestricted", battery.summary)
        assertEquals(DoctorCheckCategory.ANDROID_RELIABILITY, alarms.category)
        assertEquals("Allowed", alarms.summary)
        assertEquals(DoctorCheckCategory.ANDROID_RELIABILITY, notifs.category)
        assertEquals("Allowed", notifs.summary)
        assertTrue(rootfs.summary.contains("agy 1.6.5"))
        assertEquals("Signed in", auth.summary)
        assertEquals("127.0.0.1:41982 · Healthy", mcp.summary)
    }

    @Test
    fun androidReliabilityChecksWarnWithStructuredFixActionsWhenDenied() = runTest {
        val probe = FakeDoctorProbe(
            batteryExempt = false,
            exactAlarmsAllowed = false,
            notificationsAllowed = false,
        )
        val report = SystemDoctor(probe).runChecks()

        val battery = report.checks.first { it.id == SystemDoctor.CHECK_ID_BATTERY }
        val alarms = report.checks.first { it.id == SystemDoctor.CHECK_ID_EXACT_ALARMS }
        val notifs = report.checks.first { it.id == SystemDoctor.CHECK_ID_NOTIFICATIONS }

        assertEquals(DoctorCheckStatus.WARN, battery.status)
        assertEquals("Restricted", battery.summary)
        assertEquals(DoctorFixAction.OpenBatterySettings, battery.fixAction)
        assertEquals("Fix", battery.fixAction?.label)

        assertEquals(DoctorCheckStatus.WARN, alarms.status)
        assertEquals("Denied", alarms.summary)
        assertEquals(DoctorFixAction.OpenExactAlarmSettings, alarms.fixAction)
        assertEquals("Allow", alarms.fixAction?.label)

        assertEquals(DoctorCheckStatus.WARN, notifs.status)
        assertEquals("Denied", notifs.summary)
        assertEquals(DoctorFixAction.OpenNotificationSettings, notifs.fixAction)
        assertEquals("Allow", notifs.fixAction?.label)
    }

    @Test
    fun oldBackupsWarningCarriesPruneFixAction() = runTest {
        val probe = FakeDoctorProbe(
            storage = StorageMetrics(
                rootfsBytes = 400L * 1024 * 1024,
                agyBinaryBytes = 120L * 1024 * 1024,
                oldBackupsBytes = 180L * 1024 * 1024,
                homeBytes = 80L * 1024 * 1024,
                cacheBytes = 12L * 1024 * 1024,
            ),
        )
        val report = SystemDoctor(probe).runChecks()
        val storage = report.checks.first { it.id == SystemDoctor.CHECK_ID_STORAGE }

        assertEquals(DoctorCheckStatus.WARN, storage.status)
        assertEquals(DoctorFixAction.PruneBackups, storage.fixAction)
        assertEquals("Prune", storage.fixAction?.label)
    }

    @Test
    fun defaultRunDoesNotInvokeExternalLiveProbes() = runTest {
        val probe = FakeDoctorProbe(
            externalMcpServers = listOf(
                ExternalMcpEndpoint("mcp_1", "GitHub", McpTransport.STREAMABLE_HTTP),
            ),
            remoteHosts = listOf(
                ExternalSshEndpoint("host_1", "build-box", "10.0.0.5", 22),
            ),
        )
        val report = SystemDoctor(probe).runChecks()

        assertEquals(0, probe.externalMcpProbeCalls.get())
        assertEquals(0, probe.remoteHostProbeCalls.get())
        assertEquals(0, report.liveCheckCount)
        assertFalse(report.liveProbesIncluded)
    }

    @Test
    fun liveProbesRunInParallelEnforceTimeoutsAndRedactSecrets() = runTest {
        val probe = FakeDoctorProbe(
            externalMcpServers = listOf(
                ExternalMcpEndpoint("mcp_gh", "GitHub", McpTransport.STREAMABLE_HTTP),
                ExternalMcpEndpoint("mcp_bad", "PrivateAPI", McpTransport.SSE),
            ),
            remoteHosts = listOf(
                ExternalSshEndpoint("ssh_ok", "dev-box", "10.0.0.2", 22),
                ExternalSshEndpoint("ssh_slow", "build-box", "10.0.0.9", 22),
            ),
            mcpProbeHandler = { ep, _ ->
                if (ep.serverId == "mcp_gh") {
                    delay(120)
                    ExternalProbeOutcome(success = true, summary = "Connected · 14 tools")
                } else {
                    delay(120)
                    ExternalProbeOutcome(
                        success = false,
                        summary = "Unreachable",
                        detail = "Authorization: Bearer super_secret_mcp_token_1234567890 rejected",
                    )
                }
            },
            sshProbeHandler = { ep, _ ->
                if (ep.hostId == "ssh_ok") {
                    delay(120)
                    ExternalProbeOutcome(success = true, summary = "Connected · 18ms")
                } else {
                    // Exceeds per-endpoint timeout
                    delay(5_000)
                    ExternalProbeOutcome(success = true, summary = "Should have timed out")
                }
            },
        )

        val startMs = System.currentTimeMillis()
        val report = SystemDoctor(probe).runChecks(
            includeLiveProbes = true,
            liveProbeTimeoutMs = 350L,
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(report.liveProbesIncluded)
        assertEquals(8, report.localCheckCount)
        assertEquals(4, report.liveCheckCount)
        assertEquals(2, probe.externalMcpProbeCalls.get())
        assertEquals(2, probe.remoteHostProbeCalls.get())
        // Parallel execution with 350ms timeout should complete well under 2s
        assertTrue("Expected parallel bounded execution, took ${elapsedMs}ms", elapsedMs < 2_000L)

        val gh = report.checks.first { it.id == "${SystemDoctor.CHECK_ID_EXTERNAL_MCP_PREFIX}mcp_gh" }
        assertEquals(DoctorCheckStatus.PASS, gh.status)
        assertEquals("Connected · 14 tools", gh.summary)
        assertNull(gh.fixAction)

        val bad = report.checks.first { it.id == "${SystemDoctor.CHECK_ID_EXTERNAL_MCP_PREFIX}mcp_bad" }
        assertEquals(DoctorCheckStatus.FAIL, bad.status)
        assertFalse(bad.detail.orEmpty().contains("super_secret_mcp_token_1234567890"))
        assertTrue(bad.detail.orEmpty().contains("[REDACTED]"))
        assertEquals(DoctorFixAction.RetryEndpointProbe(bad.id), bad.fixAction)

        val slow = report.checks.first { it.id == "${SystemDoctor.CHECK_ID_EXTERNAL_SSH_PREFIX}ssh_slow" }
        assertEquals(DoctorCheckStatus.FAIL, slow.status)
        assertTrue(slow.summary.startsWith("Timed out"))
        assertEquals("Host unreachable on port 22.", slow.detail)
        assertEquals(DoctorFixAction.RetryEndpointProbe(slow.id), slow.fixAction)
    }

    @Test
    fun retryExternalProbeUpdatesTargetedEndpointWithoutResettingOtherChecks() = runTest {
        var shouldPass = false
        val probe = FakeDoctorProbe(
            remoteHosts = listOf(
                ExternalSshEndpoint("ssh_1", "build-box", "10.0.0.9", 22),
            ),
            sshProbeHandler = { _, _ ->
                if (shouldPass) {
                    ExternalProbeOutcome(success = true, summary = "Connected · 12ms")
                } else {
                    ExternalProbeOutcome(success = false, summary = "Unreachable", detail = "Connection refused")
                }
            },
        )
        val doctor = SystemDoctor(probe)
        val initial = doctor.runChecks(includeLiveProbes = true, liveProbeTimeoutMs = 1_000L)
        val checkId = "${SystemDoctor.CHECK_ID_EXTERNAL_SSH_PREFIX}ssh_1"
        assertEquals(DoctorCheckStatus.FAIL, initial.checks.first { it.id == checkId }.status)

        shouldPass = true
        val retried = doctor.retryExternalProbe(initial, checkId, liveProbeTimeoutMs = 1_000L)
        val updated = retried.checks.first { it.id == checkId }
        assertEquals(DoctorCheckStatus.PASS, updated.status)
        assertEquals("Connected · 12ms", updated.summary)
        assertNull(updated.fixAction)
        assertEquals(initial.checks.size, retried.checks.size)
    }

    @Test
    fun liveProbesCancelCleanlyWhenParentJobIsCancelled() = runTest {
        val probe = FakeDoctorProbe(
            remoteHosts = listOf(
                ExternalSshEndpoint("ssh_hang", "hang-box", "10.0.0.10", 22),
            ),
            sshProbeHandler = { _, _ ->
                delay(10_000)
                ExternalProbeOutcome(success = true, summary = "Connected")
            },
        )
        val doctor = SystemDoctor(probe)
        val job = launch(Dispatchers.IO) {
            doctor.runChecks(includeLiveProbes = true, liveProbeTimeoutMs = 10_000L)
        }
        delay(100)
        val cancelStart = System.currentTimeMillis()
        job.cancel()
        job.join()
        val cancelElapsed = System.currentTimeMillis() - cancelStart
        assertTrue(job.isCancelled)
        assertTrue("Expected prompt cancellation, took ${cancelElapsed}ms", cancelElapsed < 1_000L)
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
    fun signedOutAgyFailsAuthCheckWithGoogleSignInFix() = runTest {
        val report = SystemDoctor(FakeDoctorProbe(signedIn = false)).runChecks()
        val auth = report.checks.first { it.id == SystemDoctor.CHECK_ID_AUTH }
        assertEquals(DoctorCheckStatus.FAIL, auth.status)
        assertEquals("Signed out", auth.summary)
        assertEquals(DoctorFixAction.OpenGoogleSignIn, auth.fixAction)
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
    fun buildRedactedBundleStripsAllSensitiveSecretsIncludesNewChecksAndCapsLogLinesTo120() = runTest {
        val probe = FakeDoctorProbe(
            batteryExempt = false,
            externalMcpServers = listOf(ExternalMcpEndpoint("m1", "GitHub", McpTransport.STREAMABLE_HTTP)),
            remoteHosts = listOf(ExternalSshEndpoint("h1", "build-box", "10.0.0.2", 22)),
            sshProbeHandler = { _, _ ->
                ExternalProbeOutcome(
                    success = false,
                    summary = "Auth failed",
                    detail = "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjE=\n-----END OPENSSH PRIVATE KEY-----",
                )
            },
        )
        val report = SystemDoctor(probe).runChecks(includeLiveProbes = true, liveProbeTimeoutMs = 1_000L)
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

        // New Android reliability and live probe checks must be present
        assertTrue(bundle.contains("[Android reliability]"))
        assertTrue(bundle.contains("[WARN] Battery optimization: Restricted"))
        assertTrue(bundle.contains("[PASS] Exact alarms: Allowed"))
        assertTrue(bundle.contains("[PASS] Notifications: Allowed"))
        assertTrue(bundle.contains("[External endpoints]"))
        assertTrue(bundle.contains("[PASS] MCP · GitHub: Connected · 5 tools"))
        assertTrue(bundle.contains("[FAIL] SSH · build-box: Auth failed"))

        // Secrets must never appear in the exported bundle
        assertFalse(bundle.contains("b3BlbnNzaC1rZXktdjE="))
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
