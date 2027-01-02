package us.snakepit.agynt.runtime

import android.content.Context
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class DoctorCheckStatus {
    PASS,
    WARN,
    FAIL,
    SKIPPED,
}

enum class DoctorCheckCategory {
    ANDROID_RELIABILITY,
    RUNTIME,
    EXTERNAL_ENDPOINTS,
}

sealed class DoctorFixAction(val label: String) {
    data object OpenBatterySettings : DoctorFixAction("Fix")
    data object OpenExactAlarmSettings : DoctorFixAction("Allow")
    data object OpenNotificationSettings : DoctorFixAction("Allow")
    data object PruneBackups : DoctorFixAction("Prune")
    data object OpenGoogleSignIn : DoctorFixAction("Sign in")
    data class RetryEndpointProbe(val checkId: String) : DoctorFixAction("Retry")
}

data class DoctorCheckResult(
    val id: String,
    val title: String,
    val status: DoctorCheckStatus,
    val summary: String,
    val detail: String? = null,
    val category: DoctorCheckCategory = DoctorCheckCategory.RUNTIME,
    val fixAction: DoctorFixAction? = null,
)

data class DoctorReport(
    val checks: List<DoctorCheckResult>,
    val generatedAtMs: Long,
    val agyVersion: String? = null,
    val storage: StorageMetrics? = null,
    val freeSpaceBytes: Long = 0L,
    val promptBytes: Long = 0L,
    val liveProbesIncluded: Boolean = false,
) {
    val hasFailures: Boolean
        get() = checks.any { it.status == DoctorCheckStatus.FAIL }

    val hasWarnings: Boolean
        get() = checks.any { it.status == DoctorCheckStatus.WARN }

    val localCheckCount: Int
        get() = checks.count { it.category != DoctorCheckCategory.EXTERNAL_ENDPOINTS }

    val liveCheckCount: Int
        get() = checks.count { it.category == DoctorCheckCategory.EXTERNAL_ENDPOINTS }
}

data class McpServerSnapshot(
    val isRunning: Boolean,
    val port: Int,
    val serverUrl: String,
    val bearerToken: String,
)

data class ExternalMcpEndpoint(
    val serverId: String,
    val name: String,
    val transport: McpTransport,
)

data class ExternalSshEndpoint(
    val hostId: String,
    val label: String,
    val hostname: String,
    val port: Int,
)

data class ExternalProbeOutcome(
    val success: Boolean,
    val summary: String,
    val detail: String? = null,
    val timedOut: Boolean = false,
)

interface SystemDoctorProbe {
    fun probeInstallState(): InstallProbeResult
    fun missingNativeLibs(): List<String>
    fun missingNativeSymlinks(): List<String>
    fun hasAgyBinary(): Boolean
    suspend fun readAgyVersion(): String?
    suspend fun checkAuthStatus(): Boolean
    fun mcpServerSnapshot(): McpServerSnapshot
    suspend fun pingMcpServer(snapshot: McpServerSnapshot, timeoutMs: Int): Boolean
    fun measureStorageUsage(): StorageMetrics
    fun usableStorageBytes(): Long
    fun listWorkspaceFiles(): List<MemoryFileEntry>
    fun isIgnoringBatteryOptimizations(): Boolean = true
    fun canScheduleExactAlarms(): Boolean = true
    fun hasNotificationPermission(): Boolean = true
    suspend fun listExternalMcpServers(): List<ExternalMcpEndpoint> = emptyList()
    suspend fun probeExternalMcpServer(
        endpoint: ExternalMcpEndpoint,
        timeoutMs: Long,
    ): ExternalProbeOutcome = ExternalProbeOutcome(
        success = false,
        summary = "Unavailable",
        detail = "External MCP probe is not configured.",
    )
    suspend fun listRemoteHosts(): List<ExternalSshEndpoint> = emptyList()
    suspend fun probeRemoteHost(
        endpoint: ExternalSshEndpoint,
        timeoutMs: Long,
    ): ExternalProbeOutcome = ExternalProbeOutcome(
        success = false,
        summary = "Unavailable",
        detail = "SSH probe is not configured.",
    )
    fun nowMs(): Long = System.currentTimeMillis()
}

class AndroidSystemDoctorProbe(
    private val runtimeManager: ProotRuntimeManager,
    mcpServer: AgyntAndroidMcpServer? = null,
    private val workspaceManager: AssistantWorkspaceManager,
    private val mcpServerProvider: () -> AgyntAndroidMcpServer = {
        requireNotNull(mcpServer) { "mcpServer or mcpServerProvider must be provided" }
    },
    private val context: Context? = null,
    private val mcpServerStore: McpServerStore? = null,
    private val mcpSecretVaultProvider: (() -> McpSecretVault)? = null,
    private val mcpConnectionTester: McpConnectionTester? = null,
    private val remoteHostStore: RemoteHostStore? = null,
    private val sshKeyVaultProvider: (() -> SshKeyVault)? = null,
    private val sshClientManager: SshClientManager? = null,
) : SystemDoctorProbe {
    private val mcpServer: AgyntAndroidMcpServer
        get() = mcpServerProvider()

    override fun probeInstallState(): InstallProbeResult = runtimeManager.probeInstallState()

    override fun missingNativeLibs(): List<String> = runtimeManager.missingNativeLibs()

    override fun missingNativeSymlinks(): List<String> = runtimeManager.missingNativeSymlinks()

    override fun hasAgyBinary(): Boolean = runtimeManager.hasAgyBinary()

    override suspend fun readAgyVersion(): String? = runtimeManager.readAgyVersion()

    override suspend fun checkAuthStatus(): Boolean = runtimeManager.checkAuthStatus()

    override fun mcpServerSnapshot(): McpServerSnapshot = McpServerSnapshot(
        isRunning = mcpServer.isRunning,
        port = mcpServer.port,
        serverUrl = mcpServer.serverUrl,
        bearerToken = mcpServer.bearerToken,
    )

    override suspend fun pingMcpServer(snapshot: McpServerSnapshot, timeoutMs: Int): Boolean =
        SystemDoctor.probeLoopbackMcp(
            serverUrl = snapshot.serverUrl,
            bearerToken = snapshot.bearerToken,
            timeoutMs = timeoutMs,
        )

    override fun measureStorageUsage(): StorageMetrics = runtimeManager.measureStorageUsage()

    override fun usableStorageBytes(): Long = runtimeManager.usableStorageBytes()

    override fun listWorkspaceFiles(): List<MemoryFileEntry> =
        if (workspaceManager.workspaceDir.isDirectory) {
            workspaceManager.listFiles()
        } else {
            emptyList()
        }

    override fun isIgnoringBatteryOptimizations(): Boolean {
        val ctx = context ?: return true
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(true)
    }

    override fun canScheduleExactAlarms(): Boolean {
        val ctx = context ?: return true
        return ReminderScheduler.canScheduleExactAlarms(ctx)
    }

    override fun hasNotificationPermission(): Boolean {
        val ctx = context ?: return true
        if (!AgyntNotifications.hasNotificationPermission(ctx)) return false
        return runCatching { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(true)
    }

    override suspend fun listExternalMcpServers(): List<ExternalMcpEndpoint> = withContext(Dispatchers.IO) {
        mcpServerStore?.listServers()
            .orEmpty()
            .filter { it.enabled }
            .map {
                ExternalMcpEndpoint(
                    serverId = it.serverId,
                    name = it.name,
                    transport = it.transport,
                )
            }
    }

    override suspend fun probeExternalMcpServer(
        endpoint: ExternalMcpEndpoint,
        timeoutMs: Long,
    ): ExternalProbeOutcome = withContext(Dispatchers.IO) {
        val store = mcpServerStore ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Unavailable",
            detail = "External MCP store not available.",
        )
        val tester = mcpConnectionTester ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Unavailable",
            detail = "MCP connection tester not available.",
        )
        val record = store.getServer(endpoint.serverId) ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Not found",
            detail = "MCP server configuration was removed.",
        )
        val secret = record.vaultKeyRef?.let { keyRef ->
            runCatching { mcpSecretVaultProvider?.invoke()?.loadSecret(keyRef) }.getOrNull()
        } ?: StoredMcpSecret()
        val config = ManagedMcpServerConfig(
            name = record.name,
            transport = record.transport,
            enabled = record.enabled,
            endpointUrl = record.endpointUrl,
            command = record.command,
            args = record.args,
            bearerToken = secret.bearerToken,
            headers = secret.headers,
            env = secret.env,
        )
        val result = tester.withCallTimeout(timeoutMs).test(config)
        val redactedMsg = SecretRedactor.redact(result.message)
        if (result.success) {
            ExternalProbeOutcome(
                success = true,
                summary = redactedMsg,
            )
        } else {
            val isTimeout = redactedMsg.contains("timed out", ignoreCase = true) ||
                redactedMsg.contains("timeout", ignoreCase = true)
            val secs = (timeoutMs / 1_000L).coerceAtLeast(1L)
            ExternalProbeOutcome(
                success = false,
                timedOut = isTimeout,
                summary = if (isTimeout) "Timed out (${secs}s)" else "Unreachable",
                detail = redactedMsg,
            )
        }
    }

    override suspend fun listRemoteHosts(): List<ExternalSshEndpoint> = withContext(Dispatchers.IO) {
        remoteHostStore?.listHosts()
            .orEmpty()
            .map {
                ExternalSshEndpoint(
                    hostId = it.hostId,
                    label = it.label.ifBlank { it.hostname },
                    hostname = it.hostname,
                    port = it.port,
                )
            }
    }

    override suspend fun probeRemoteHost(
        endpoint: ExternalSshEndpoint,
        timeoutMs: Long,
    ): ExternalProbeOutcome = withContext(Dispatchers.IO) {
        val store = remoteHostStore ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Unavailable",
            detail = "Remote host store not available.",
        )
        val client = sshClientManager ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Unavailable",
            detail = "SSH client manager not available.",
        )
        val host = store.getHost(endpoint.hostId) ?: return@withContext ExternalProbeOutcome(
            success = false,
            summary = "Not found",
            detail = "Saved SSH host was removed.",
        )
        val auth = if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) {
            SshAuthConfig.TailscaleSsh
        } else {
            val ref = host.vaultKeyRef
            val cred = ref?.let { runCatching { sshKeyVaultProvider?.invoke()?.loadKey(it) }.getOrNull() }
            if (cred == null) {
                return@withContext ExternalProbeOutcome(
                    success = false,
                    summary = "Missing key",
                    detail = "Saved SSH key is unavailable in Android Keystore.",
                )
            }
            SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
        }
        val probeRes = client.probeHostConnectivity(
            host = host,
            auth = auth,
            timeoutMs = timeoutMs.toInt().coerceAtLeast(500),
        )
        ExternalProbeOutcome(
            success = probeRes.success,
            timedOut = probeRes.timedOut,
            summary = SecretRedactor.redact(probeRes.summary),
            detail = probeRes.detail?.let { SecretRedactor.redact(it) },
        )
    }
}

/**
 * Runs non-blocking Android reliability, local runtime, and opt-in external
 * live health checks off the main thread and builds redacted plain-text
 * diagnostic bundles safe for clipboard copy and ACTION_SEND.
 */
class SystemDoctor(
    private val probe: SystemDoctorProbe,
) {
    suspend fun runChecks(
        includeLiveProbes: Boolean = false,
        liveProbeTimeoutMs: Long = LIVE_PROBE_TIMEOUT_MS,
    ): DoctorReport = withContext(Dispatchers.IO) {
        val batteryCheck = evaluateBatteryCheck()
        val exactAlarmsCheck = evaluateExactAlarmsCheck()
        val notificationsCheck = evaluateNotificationsCheck()

        val installState = runCatching { probe.probeInstallState() }
            .getOrDefault(InstallProbeResult.FRESH)
        val missingLibs = runCatching { probe.missingNativeLibs() }.getOrDefault(emptyList())
        val missingSymlinks = runCatching { probe.missingNativeSymlinks() }.getOrDefault(emptyList())
        val hasAgy = runCatching { probe.hasAgyBinary() }.getOrDefault(false)

        val agyVersion = if (installState == InstallProbeResult.READY_TO_RESUME && hasAgy) {
            runCatching { probe.readAgyVersion() }.getOrNull()
        } else {
            null
        }

        val rootfsCheck = evaluateRootfsCheck(
            installState = installState,
            missingLibs = missingLibs,
            missingSymlinks = missingSymlinks,
            agyVersion = agyVersion,
        )

        val authCheck = evaluateAuthCheck(
            installState = installState,
            hasAgy = hasAgy,
        )

        val mcpCheck = evaluateMcpCheck()

        val storage = runCatching { probe.measureStorageUsage() }.getOrNull()
        val freeBytes = runCatching { probe.usableStorageBytes() }.getOrDefault(0L)
        val storageCheck = evaluateStorageCheck(storage = storage, freeSpaceBytes = freeBytes)

        val workspaceFiles = runCatching { probe.listWorkspaceFiles() }.getOrDefault(emptyList())
        val corePromptBytes = workspaceFiles.filter { it.isCore }.sumOf { it.sizeBytes }
        val promptCheck = evaluatePromptSizeCheck(workspaceFiles)

        val externalChecks = if (includeLiveProbes) {
            runExternalLiveProbes(liveProbeTimeoutMs)
        } else {
            emptyList()
        }

        DoctorReport(
            checks = listOf(
                batteryCheck,
                exactAlarmsCheck,
                notificationsCheck,
                rootfsCheck,
                authCheck,
                mcpCheck,
                storageCheck,
                promptCheck,
            ) + externalChecks,
            generatedAtMs = probe.nowMs(),
            agyVersion = agyVersion,
            storage = storage,
            freeSpaceBytes = freeBytes,
            promptBytes = corePromptBytes,
            liveProbesIncluded = includeLiveProbes,
        )
    }

    suspend fun retryExternalProbe(
        currentReport: DoctorReport,
        checkId: String,
        liveProbeTimeoutMs: Long = LIVE_PROBE_TIMEOUT_MS,
    ): DoctorReport = withContext(Dispatchers.IO) {
        val updatedCheck = when {
            checkId.startsWith(CHECK_ID_EXTERNAL_MCP_PREFIX) -> {
                val serverId = checkId.removePrefix(CHECK_ID_EXTERNAL_MCP_PREFIX)
                val endpoint = runCatching { probe.listExternalMcpServers() }
                    .getOrDefault(emptyList())
                    .firstOrNull { it.serverId == serverId }
                if (endpoint != null) {
                    evaluateExternalMcpEndpoint(endpoint, liveProbeTimeoutMs)
                } else {
                    null
                }
            }
            checkId.startsWith(CHECK_ID_EXTERNAL_SSH_PREFIX) -> {
                val hostId = checkId.removePrefix(CHECK_ID_EXTERNAL_SSH_PREFIX)
                val endpoint = runCatching { probe.listRemoteHosts() }
                    .getOrDefault(emptyList())
                    .firstOrNull { it.hostId == hostId }
                if (endpoint != null) {
                    evaluateExternalSshEndpoint(endpoint, liveProbeTimeoutMs)
                } else {
                    null
                }
            }
            else -> null
        } ?: return@withContext currentReport

        val replaced = currentReport.checks.map { existing ->
            if (existing.id == checkId) updatedCheck else existing
        }
        currentReport.copy(
            checks = replaced,
            generatedAtMs = probe.nowMs(),
            liveProbesIncluded = true,
        )
    }

    private fun evaluateBatteryCheck(): DoctorCheckResult {
        val exempt = runCatching { probe.isIgnoringBatteryOptimizations() }.getOrDefault(false)
        return if (exempt) {
            DoctorCheckResult(
                id = CHECK_ID_BATTERY,
                title = "Battery optimization",
                status = DoctorCheckStatus.PASS,
                summary = "Unrestricted",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
            )
        } else {
            DoctorCheckResult(
                id = CHECK_ID_BATTERY,
                title = "Battery optimization",
                status = DoctorCheckStatus.WARN,
                summary = "Restricted",
                detail = "Background routines may pause in Doze.",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
                fixAction = DoctorFixAction.OpenBatterySettings,
            )
        }
    }

    private fun evaluateExactAlarmsCheck(): DoctorCheckResult {
        val allowed = runCatching { probe.canScheduleExactAlarms() }.getOrDefault(false)
        return if (allowed) {
            DoctorCheckResult(
                id = CHECK_ID_EXACT_ALARMS,
                title = "Exact alarms",
                status = DoctorCheckStatus.PASS,
                summary = "Allowed",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
            )
        } else {
            DoctorCheckResult(
                id = CHECK_ID_EXACT_ALARMS,
                title = "Exact alarms",
                status = DoctorCheckStatus.WARN,
                summary = "Denied",
                detail = "Scheduled reminders may fire late.",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
                fixAction = DoctorFixAction.OpenExactAlarmSettings,
            )
        }
    }

    private fun evaluateNotificationsCheck(): DoctorCheckResult {
        val allowed = runCatching { probe.hasNotificationPermission() }.getOrDefault(false)
        return if (allowed) {
            DoctorCheckResult(
                id = CHECK_ID_NOTIFICATIONS,
                title = "Notifications",
                status = DoctorCheckStatus.PASS,
                summary = "Allowed",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
            )
        } else {
            DoctorCheckResult(
                id = CHECK_ID_NOTIFICATIONS,
                title = "Notifications",
                status = DoctorCheckStatus.WARN,
                summary = "Denied",
                detail = "Reminder alerts and routine updates may be hidden.",
                category = DoctorCheckCategory.ANDROID_RELIABILITY,
                fixAction = DoctorFixAction.OpenNotificationSettings,
            )
        }
    }

    private suspend fun runExternalLiveProbes(timeoutMs: Long): List<DoctorCheckResult> = coroutineScope {
        val mcpEndpoints = runCatching { probe.listExternalMcpServers() }.getOrDefault(emptyList())
        val sshEndpoints = runCatching { probe.listRemoteHosts() }.getOrDefault(emptyList())

        val mcpDeferred = mcpEndpoints.map { endpoint ->
            async { evaluateExternalMcpEndpoint(endpoint, timeoutMs) }
        }
        val sshDeferred = sshEndpoints.map { endpoint ->
            async { evaluateExternalSshEndpoint(endpoint, timeoutMs) }
        }
        (mcpDeferred + sshDeferred).awaitAll()
    }

    private suspend fun evaluateExternalMcpEndpoint(
        endpoint: ExternalMcpEndpoint,
        timeoutMs: Long,
    ): DoctorCheckResult {
        val checkId = "$CHECK_ID_EXTERNAL_MCP_PREFIX${endpoint.serverId}"
        val title = "MCP · ${endpoint.name}"
        val boundedMs = timeoutMs.coerceAtLeast(100L)
        val outcome = try {
            withTimeoutOrNull(boundedMs) {
                probe.probeExternalMcpServer(endpoint, boundedMs)
            } ?: ExternalProbeOutcome(
                success = false,
                timedOut = true,
                summary = "Timed out (${formatTimeoutSeconds(boundedMs)})",
                detail = "MCP server did not respond within ${formatTimeoutSeconds(boundedMs)}.",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ExternalProbeOutcome(
                success = false,
                summary = "Unreachable",
                detail = SecretRedactor.redact(t.message ?: t::class.java.simpleName),
            )
        }
        val redactedSummary = SecretRedactor.redact(outcome.summary)
        val redactedDetail = outcome.detail?.let { SecretRedactor.redact(it) }
        return if (outcome.success) {
            DoctorCheckResult(
                id = checkId,
                title = title,
                status = DoctorCheckStatus.PASS,
                summary = redactedSummary,
                category = DoctorCheckCategory.EXTERNAL_ENDPOINTS,
            )
        } else {
            DoctorCheckResult(
                id = checkId,
                title = title,
                status = DoctorCheckStatus.FAIL,
                summary = redactedSummary,
                detail = redactedDetail,
                category = DoctorCheckCategory.EXTERNAL_ENDPOINTS,
                fixAction = DoctorFixAction.RetryEndpointProbe(checkId),
            )
        }
    }

    private suspend fun evaluateExternalSshEndpoint(
        endpoint: ExternalSshEndpoint,
        timeoutMs: Long,
    ): DoctorCheckResult {
        val checkId = "$CHECK_ID_EXTERNAL_SSH_PREFIX${endpoint.hostId}"
        val title = "SSH · ${endpoint.label}"
        val boundedMs = timeoutMs.coerceAtLeast(100L)
        val outcome = try {
            withTimeoutOrNull(boundedMs) {
                probe.probeRemoteHost(endpoint, boundedMs)
            } ?: ExternalProbeOutcome(
                success = false,
                timedOut = true,
                summary = "Timed out (${formatTimeoutSeconds(boundedMs)})",
                detail = "Host unreachable on port ${endpoint.port}.",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ExternalProbeOutcome(
                success = false,
                summary = "Unreachable",
                detail = SecretRedactor.redact(t.message ?: t::class.java.simpleName),
            )
        }
        val redactedSummary = SecretRedactor.redact(outcome.summary)
        val redactedDetail = outcome.detail?.let { SecretRedactor.redact(it) }
        return if (outcome.success) {
            DoctorCheckResult(
                id = checkId,
                title = title,
                status = DoctorCheckStatus.PASS,
                summary = redactedSummary,
                category = DoctorCheckCategory.EXTERNAL_ENDPOINTS,
            )
        } else {
            DoctorCheckResult(
                id = checkId,
                title = title,
                status = DoctorCheckStatus.FAIL,
                summary = redactedSummary,
                detail = redactedDetail,
                category = DoctorCheckCategory.EXTERNAL_ENDPOINTS,
                fixAction = DoctorFixAction.RetryEndpointProbe(checkId),
            )
        }
    }

    private fun evaluateRootfsCheck(
        installState: InstallProbeResult,
        missingLibs: List<String>,
        missingSymlinks: List<String>,
        agyVersion: String?,
    ): DoctorCheckResult {
        if (missingLibs.isNotEmpty()) {
            return DoctorCheckResult(
                id = CHECK_ID_ROOTFS,
                title = "Debian rootfs & proot",
                status = DoctorCheckStatus.FAIL,
                summary = "Missing native libs",
                detail = "Missing: ${missingLibs.joinToString(", ")}",
                category = DoctorCheckCategory.RUNTIME,
            )
        }
        return when (installState) {
            InstallProbeResult.FRESH -> DoctorCheckResult(
                id = CHECK_ID_ROOTFS,
                title = "Debian rootfs & proot",
                status = DoctorCheckStatus.FAIL,
                summary = "Not installed",
                detail = "Debian rootfs and agy binary have not been extracted yet.",
                category = DoctorCheckCategory.RUNTIME,
            )
            InstallProbeResult.PARTIAL -> DoctorCheckResult(
                id = CHECK_ID_ROOTFS,
                title = "Debian rootfs & proot",
                status = DoctorCheckStatus.WARN,
                summary = "Partial install",
                detail = "Rootfs or agy binary is incomplete; resume setup to repair.",
                category = DoctorCheckCategory.RUNTIME,
            )
            InstallProbeResult.READY_TO_RESUME -> {
                if (missingSymlinks.isNotEmpty()) {
                    DoctorCheckResult(
                        id = CHECK_ID_ROOTFS,
                        title = "Debian rootfs & proot",
                        status = DoctorCheckStatus.WARN,
                        summary = "Symlinks pending",
                        detail = "Missing versioned symlinks: ${missingSymlinks.joinToString(", ")}",
                        category = DoctorCheckCategory.RUNTIME,
                    )
                } else {
                    val verLabel = agyVersion?.takeIf { it.isNotBlank() }?.let {
                        val normalized = if (it.startsWith("agy", ignoreCase = true)) it else "agy $it"
                        "Ready · $normalized"
                    } ?: "Ready"
                    DoctorCheckResult(
                        id = CHECK_ID_ROOTFS,
                        title = "Debian rootfs & proot",
                        status = DoctorCheckStatus.PASS,
                        summary = verLabel,
                        category = DoctorCheckCategory.RUNTIME,
                    )
                }
            }
        }
    }

    private suspend fun evaluateAuthCheck(
        installState: InstallProbeResult,
        hasAgy: Boolean,
    ): DoctorCheckResult {
        if (installState != InstallProbeResult.READY_TO_RESUME || !hasAgy) {
            return DoctorCheckResult(
                id = CHECK_ID_AUTH,
                title = "agy authentication",
                status = DoctorCheckStatus.SKIPPED,
                summary = "Skipped · agy absent",
                detail = "Skipped until Debian rootfs and agy CLI finish installing.",
                category = DoctorCheckCategory.RUNTIME,
            )
        }
        val authResult = runCatching { probe.checkAuthStatus() }
        return authResult.fold(
            onSuccess = { signedIn ->
                if (signedIn) {
                    DoctorCheckResult(
                        id = CHECK_ID_AUTH,
                        title = "agy authentication",
                        status = DoctorCheckStatus.PASS,
                        summary = "Signed in",
                        category = DoctorCheckCategory.RUNTIME,
                    )
                } else {
                    DoctorCheckResult(
                        id = CHECK_ID_AUTH,
                        title = "agy authentication",
                        status = DoctorCheckStatus.FAIL,
                        summary = "Signed out",
                        detail = "Run Google sign-in to authenticate agy CLI.",
                        category = DoctorCheckCategory.RUNTIME,
                        fixAction = DoctorFixAction.OpenGoogleSignIn,
                    )
                }
            },
            onFailure = { err ->
                DoctorCheckResult(
                    id = CHECK_ID_AUTH,
                    title = "agy authentication",
                    status = DoctorCheckStatus.FAIL,
                    summary = "Check failed",
                    detail = SecretRedactor.redact(err.message ?: err::class.java.simpleName),
                    category = DoctorCheckCategory.RUNTIME,
                    fixAction = DoctorFixAction.OpenGoogleSignIn,
                )
            },
        )
    }

    private suspend fun evaluateMcpCheck(): DoctorCheckResult {
        val snapshot = runCatching { probe.mcpServerSnapshot() }.getOrNull()
        if (snapshot == null || !snapshot.isRunning || snapshot.port <= 0) {
            return DoctorCheckResult(
                id = CHECK_ID_MCP,
                title = "Loopback MCP server",
                status = DoctorCheckStatus.FAIL,
                summary = "Stopped",
                detail = "Loopback Streamable-HTTP MCP server is not running.",
                category = DoctorCheckCategory.RUNTIME,
            )
        }
        val healthy = runCatching {
            probe.pingMcpServer(snapshot, MCP_PROBE_TIMEOUT_MS)
        }.getOrDefault(false)
        return if (healthy) {
            DoctorCheckResult(
                id = CHECK_ID_MCP,
                title = "Loopback MCP server",
                status = DoctorCheckStatus.PASS,
                summary = "127.0.0.1:${snapshot.port} · Healthy",
                category = DoctorCheckCategory.RUNTIME,
            )
        } else {
            DoctorCheckResult(
                id = CHECK_ID_MCP,
                title = "Loopback MCP server",
                status = DoctorCheckStatus.WARN,
                summary = "127.0.0.1:${snapshot.port} · Unreachable",
                detail = "Server is bound but did not respond to loopback ping within ${MCP_PROBE_TIMEOUT_MS}ms.",
                category = DoctorCheckCategory.RUNTIME,
            )
        }
    }

    private fun evaluateStorageCheck(
        storage: StorageMetrics?,
        freeSpaceBytes: Long,
    ): DoctorCheckResult {
        val usedBytes = storage?.totalBytes ?: 0L
        val oldBackupsBytes = storage?.oldBackupsBytes ?: 0L
        val summary = "${formatBytesCompact(usedBytes)} used · ${formatBytesCompact(freeSpaceBytes)} free"
        val pruneFix = if (oldBackupsBytes > 0L) DoctorFixAction.PruneBackups else null
        return when {
            freeSpaceBytes < STORAGE_FAIL_FREE_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.FAIL,
                summary = summary,
                detail = "Less than ${formatBytesCompact(STORAGE_FAIL_FREE_BYTES)} free; rootfs operations may fail.",
                category = DoctorCheckCategory.RUNTIME,
                fixAction = pruneFix,
            )
            freeSpaceBytes < STORAGE_WARN_FREE_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Free space is below ${formatBytesCompact(STORAGE_WARN_FREE_BYTES)}.",
                category = DoctorCheckCategory.RUNTIME,
                fixAction = pruneFix,
            )
            oldBackupsBytes >= OLD_BACKUPS_WARN_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Old backups use ${formatBytesCompact(oldBackupsBytes)}.",
                category = DoctorCheckCategory.RUNTIME,
                fixAction = DoctorFixAction.PruneBackups,
            )
            else -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.PASS,
                summary = summary,
                category = DoctorCheckCategory.RUNTIME,
            )
        }
    }

    private fun evaluatePromptSizeCheck(files: List<MemoryFileEntry>): DoctorCheckResult {
        val coreFiles = files.filter { it.isCore }
        if (coreFiles.isEmpty()) {
            return DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.PASS,
                summary = "0.0 KB (unseeded)",
                detail = "Core prompt files will be seeded when setup completes.",
                category = DoctorCheckCategory.RUNTIME,
            )
        }
        val coreBytes = coreFiles.sumOf { it.sizeBytes }
        val names = coreFiles.joinToString(", ") { it.displayName.removeSuffix(".md") }
        val summary = "${formatKb(coreBytes)} ($names)"
        return when {
            coreBytes > PROMPT_FAIL_BYTES -> DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.FAIL,
                summary = summary,
                detail = "Core prompt files exceed ${formatKb(PROMPT_FAIL_BYTES)}; trim SOUL/USER/MEMORY to avoid context bloat.",
                category = DoctorCheckCategory.RUNTIME,
            )
            coreBytes > PROMPT_WARN_BYTES -> DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Core prompt files exceed ${formatKb(PROMPT_WARN_BYTES)}.",
                category = DoctorCheckCategory.RUNTIME,
            )
            else -> DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.PASS,
                summary = summary,
                category = DoctorCheckCategory.RUNTIME,
            )
        }
    }

    companion object {
        const val CHECK_ID_BATTERY = "battery_optimization"
        const val CHECK_ID_EXACT_ALARMS = "exact_alarms"
        const val CHECK_ID_NOTIFICATIONS = "notifications"
        const val CHECK_ID_ROOTFS = "rootfs"
        const val CHECK_ID_AUTH = "auth"
        const val CHECK_ID_MCP = "mcp"
        const val CHECK_ID_STORAGE = "storage"
        const val CHECK_ID_PROMPT = "prompt_size"
        const val CHECK_ID_EXTERNAL_MCP_PREFIX = "ext_mcp_"
        const val CHECK_ID_EXTERNAL_SSH_PREFIX = "ext_ssh_"

        const val MCP_PROBE_TIMEOUT_MS = 2_000
        const val LIVE_PROBE_TIMEOUT_MS = 5_000L
        const val MAX_EXPORTED_LOG_LINES = 120

        const val STORAGE_FAIL_FREE_BYTES = 256L * 1024L * 1024L
        const val STORAGE_WARN_FREE_BYTES = 1024L * 1024L * 1024L
        const val OLD_BACKUPS_WARN_BYTES = 100L * 1024L * 1024L

        const val PROMPT_WARN_BYTES = 12L * 1024L
        const val PROMPT_FAIL_BYTES = 64L * 1024L

        private fun formatTimeoutSeconds(timeoutMs: Long): String {
            val secs = (timeoutMs / 1_000L).coerceAtLeast(1L)
            return "${secs}s"
        }

        fun probeLoopbackMcp(
            serverUrl: String,
            bearerToken: String,
            timeoutMs: Int = MCP_PROBE_TIMEOUT_MS,
        ): Boolean {
            val conn = (URI(serverUrl).toURL().openConnection(Proxy.NO_PROXY) as? HttpURLConnection) ?: return false
            return try {
                conn.requestMethod = "POST"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                if (bearerToken.isNotBlank()) {
                    conn.setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write("""{"jsonrpc":"2.0","id":"doctor-ping","method":"ping"}""")
                }
                conn.responseCode in 200..299
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        /**
         * Formats a redacted plain-text diagnostic support bundle capped to at most
         * [MAX_EXPORTED_LOG_LINES] log lines total so ACTION_SEND intents stay well
         * below Android's binder transaction limit.
         */
        fun buildRedactedBundle(
            report: DoctorReport?,
            bootstrapStateSummary: String,
            agyVersion: String?,
            acpServerVersion: String?,
            stderrTail: List<String>,
            bootstrapLogs: List<String>,
            appVersion: String = "",
            deviceSummary: String = "",
        ): String {
            val sb = StringBuilder()
            sb.appendLine("=== Agynt System Doctor Report ===")
            if (appVersion.isNotBlank()) {
                sb.appendLine("App: $appVersion")
            }
            if (deviceSummary.isNotBlank()) {
                sb.appendLine("Device: $deviceSummary")
            }
            sb.appendLine("Bootstrap state: $bootstrapStateSummary")
            sb.appendLine("agy version: ${agyVersion ?: report?.agyVersion ?: "unknown"}")
            sb.appendLine("ACP server: ${acpServerVersion ?: "sleeping"}")
            if (report != null) {
                sb.appendLine("Generated: ${formatUtcIso(report.generatedAtMs)}")
                sb.appendLine("Live probes: ${if (report.liveProbesIncluded) "enabled" else "off"}")
                sb.appendLine()
                sb.appendLine("-- Health Checks --")
                val grouped = listOf(
                    DoctorCheckCategory.ANDROID_RELIABILITY to "Android reliability",
                    DoctorCheckCategory.RUNTIME to "Runtime",
                    DoctorCheckCategory.EXTERNAL_ENDPOINTS to "External endpoints",
                )
                for ((category, heading) in grouped) {
                    val items = report.checks.filter { it.category == category }
                    if (items.isEmpty()) continue
                    sb.appendLine("[$heading]")
                    for (check in items) {
                        val badge = check.status.name
                        sb.appendLine("[$badge] ${check.title}: ${check.summary}")
                        if (!check.detail.isNullOrBlank()) {
                            sb.appendLine("    ${check.detail}")
                        }
                    }
                }
                report.storage?.let { s ->
                    sb.appendLine()
                    sb.appendLine("-- Storage Breakdown --")
                    sb.appendLine("Debian rootfs: ${formatBytesCompact(s.rootfsBytes)}")
                    sb.appendLine("agy binary: ${formatBytesCompact(s.agyBinaryBytes)}")
                    sb.appendLine("Old agy backups: ${formatBytesCompact(s.oldBackupsBytes)}")
                    sb.appendLine("Home & memory: ${formatBytesCompact(s.homeBytes)}")
                    sb.appendLine("Cache: ${formatBytesCompact(s.cacheBytes)}")
                    sb.appendLine("Total used: ${formatBytesCompact(s.totalBytes)}")
                    sb.appendLine("Free space: ${formatBytesCompact(report.freeSpaceBytes)}")
                }
            } else {
                sb.appendLine()
                sb.appendLine("-- Health Checks --")
                sb.appendLine("System Doctor has not been run yet.")
            }

            // Cap combined log tail to MAX_EXPORTED_LOG_LINES total
            val stderrCap = (MAX_EXPORTED_LOG_LINES / 2).coerceAtLeast(1)
            val stderrLines = stderrTail.takeLast(stderrCap)
            val bootstrapCap = (MAX_EXPORTED_LOG_LINES - stderrLines.size).coerceAtLeast(0)
            val bootstrapLines = bootstrapLogs.takeLast(bootstrapCap)

            sb.appendLine()
            sb.appendLine("-- ACP stderr tail (${stderrLines.size} lines) --")
            if (stderrLines.isEmpty()) {
                sb.appendLine("(empty)")
            } else {
                stderrLines.forEach { sb.appendLine(it) }
            }

            sb.appendLine()
            sb.appendLine("-- Bootstrap log tail (${bootstrapLines.size} lines) --")
            if (bootstrapLines.isEmpty()) {
                sb.appendLine("(empty)")
            } else {
                bootstrapLines.forEach { sb.appendLine(it) }
            }

            return SecretRedactor.redact(sb.toString().trimEnd())
        }

        fun formatBytesCompact(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            val gb = 1024.0 * 1024.0 * 1024.0
            val mb = 1024.0 * 1024.0
            val kb = 1024.0
            return when {
                safe >= gb -> String.format(Locale.US, "%.1f GB", safe / gb)
                safe >= mb -> String.format(Locale.US, "%.0f MB", safe / mb)
                safe >= kb -> String.format(Locale.US, "%.1f KB", safe / kb)
                else -> "$safe B"
            }
        }

        fun formatKb(bytes: Long): String =
            String.format(Locale.US, "%.1f KB", bytes.coerceAtLeast(0L) / 1024.0)

        private fun formatUtcIso(epochMs: Long): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(epochMs))
        }
    }
}
