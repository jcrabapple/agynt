package us.snakepit.agynt.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import us.snakepit.agynt.mcp.AgyntAndroidMcpServer
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemoryFileEntry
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

data class DoctorCheckResult(
    val id: String,
    val title: String,
    val status: DoctorCheckStatus,
    val summary: String,
    val detail: String? = null,
)

data class DoctorReport(
    val checks: List<DoctorCheckResult>,
    val generatedAtMs: Long,
    val agyVersion: String? = null,
    val storage: StorageMetrics? = null,
    val freeSpaceBytes: Long = 0L,
    val promptBytes: Long = 0L,
) {
    val hasFailures: Boolean
        get() = checks.any { it.status == DoctorCheckStatus.FAIL }

    val hasWarnings: Boolean
        get() = checks.any { it.status == DoctorCheckStatus.WARN }
}

data class McpServerSnapshot(
    val isRunning: Boolean,
    val port: Int,
    val serverUrl: String,
    val bearerToken: String,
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
    fun nowMs(): Long = System.currentTimeMillis()
}

class AndroidSystemDoctorProbe(
    private val runtimeManager: ProotRuntimeManager,
    mcpServer: AgyntAndroidMcpServer? = null,
    private val workspaceManager: AssistantWorkspaceManager,
    private val mcpServerProvider: () -> AgyntAndroidMcpServer = {
        requireNotNull(mcpServer) { "mcpServer or mcpServerProvider must be provided" }
    },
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
}

/**
 * Runs five non-blocking runtime health checks off the main thread and builds
 * redacted plain-text diagnostic bundles safe for clipboard copy and ACTION_SEND.
 */
class SystemDoctor(
    private val probe: SystemDoctorProbe,
) {
    suspend fun runChecks(): DoctorReport = withContext(Dispatchers.IO) {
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

        DoctorReport(
            checks = listOf(rootfsCheck, authCheck, mcpCheck, storageCheck, promptCheck),
            generatedAtMs = probe.nowMs(),
            agyVersion = agyVersion,
            storage = storage,
            freeSpaceBytes = freeBytes,
            promptBytes = corePromptBytes,
        )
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
            )
        }
        return when (installState) {
            InstallProbeResult.FRESH -> DoctorCheckResult(
                id = CHECK_ID_ROOTFS,
                title = "Debian rootfs & proot",
                status = DoctorCheckStatus.FAIL,
                summary = "Not installed",
                detail = "Debian rootfs and agy binary have not been extracted yet.",
            )
            InstallProbeResult.PARTIAL -> DoctorCheckResult(
                id = CHECK_ID_ROOTFS,
                title = "Debian rootfs & proot",
                status = DoctorCheckStatus.WARN,
                summary = "Partial install",
                detail = "Rootfs or agy binary is incomplete; resume setup to repair.",
            )
            InstallProbeResult.READY_TO_RESUME -> {
                if (missingSymlinks.isNotEmpty()) {
                    DoctorCheckResult(
                        id = CHECK_ID_ROOTFS,
                        title = "Debian rootfs & proot",
                        status = DoctorCheckStatus.WARN,
                        summary = "Symlinks pending",
                        detail = "Missing versioned symlinks: ${missingSymlinks.joinToString(", ")}",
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
                    )
                } else {
                    DoctorCheckResult(
                        id = CHECK_ID_AUTH,
                        title = "agy authentication",
                        status = DoctorCheckStatus.FAIL,
                        summary = "Signed out",
                        detail = "Run Google sign-in to authenticate agy CLI.",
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
            )
        } else {
            DoctorCheckResult(
                id = CHECK_ID_MCP,
                title = "Loopback MCP server",
                status = DoctorCheckStatus.WARN,
                summary = "127.0.0.1:${snapshot.port} · Unreachable",
                detail = "Server is bound but did not respond to loopback ping within ${MCP_PROBE_TIMEOUT_MS}ms.",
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
        return when {
            freeSpaceBytes < STORAGE_FAIL_FREE_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.FAIL,
                summary = summary,
                detail = "Less than ${formatBytesCompact(STORAGE_FAIL_FREE_BYTES)} free; rootfs operations may fail.",
            )
            freeSpaceBytes < STORAGE_WARN_FREE_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Free space is below ${formatBytesCompact(STORAGE_WARN_FREE_BYTES)}.",
            )
            oldBackupsBytes >= OLD_BACKUPS_WARN_BYTES -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Old agy backups occupy ${formatBytesCompact(oldBackupsBytes)}; prune backups to reclaim space.",
            )
            else -> DoctorCheckResult(
                id = CHECK_ID_STORAGE,
                title = "Storage & free space",
                status = DoctorCheckStatus.PASS,
                summary = summary,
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
            )
            coreBytes > PROMPT_WARN_BYTES -> DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.WARN,
                summary = summary,
                detail = "Core prompt files exceed ${formatKb(PROMPT_WARN_BYTES)}.",
            )
            else -> DoctorCheckResult(
                id = CHECK_ID_PROMPT,
                title = "Prompt size",
                status = DoctorCheckStatus.PASS,
                summary = summary,
            )
        }
    }

    companion object {
        const val CHECK_ID_ROOTFS = "rootfs"
        const val CHECK_ID_AUTH = "auth"
        const val CHECK_ID_MCP = "mcp"
        const val CHECK_ID_STORAGE = "storage"
        const val CHECK_ID_PROMPT = "prompt_size"

        const val MCP_PROBE_TIMEOUT_MS = 2_000
        const val MAX_EXPORTED_LOG_LINES = 120

        const val STORAGE_FAIL_FREE_BYTES = 256L * 1024L * 1024L
        const val STORAGE_WARN_FREE_BYTES = 1024L * 1024L * 1024L
        const val OLD_BACKUPS_WARN_BYTES = 100L * 1024L * 1024L

        const val PROMPT_WARN_BYTES = 12L * 1024L
        const val PROMPT_FAIL_BYTES = 64L * 1024L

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
                sb.appendLine()
                sb.appendLine("-- Health Checks --")
                for (check in report.checks) {
                    val badge = check.status.name
                    sb.appendLine("[$badge] ${check.title}: ${check.summary}")
                    if (!check.detail.isNullOrBlank()) {
                        sb.appendLine("    ${check.detail}")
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
