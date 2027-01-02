package us.snakepit.agynt.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import us.snakepit.agynt.data.SharedClients
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

data class StorageMetrics(
    val rootfsBytes: Long,
    val agyBinaryBytes: Long,
    val oldBackupsBytes: Long,
    val homeBytes: Long,
    val cacheBytes: Long,
) {
    val totalBytes: Long
        get() = rootfsBytes + agyBinaryBytes + oldBackupsBytes + homeBytes + cacheBytes
}

data class ProcessResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
)

sealed interface BootstrapState {
    data object NotStarted : BootstrapState
    data class AwaitingConsent(val isPartialInstall: Boolean = false) : BootstrapState
    data object Checking : BootstrapState
    data class DownloadingRootfs(val progress: Float, val distroName: String) : BootstrapState
    data class ExtractingRootfs(val progress: Float) : BootstrapState
    data class InstallingAgy(val logTail: String) : BootstrapState
    data object SeedingWorkspace : BootstrapState
    data object AwaitingSignIn : BootstrapState
    data class Ready(
        val agyVersion: String,
        val storage: StorageMetrics? = null,
        val bootstrapElapsedMs: Long?,
    ) : BootstrapState
    data class Failed(
        val step: String,
        val message: String,
        val redactedLog: String,
    ) : BootstrapState
}

enum class InstallProbeResult {
    FRESH,
    PARTIAL,
    READY_TO_RESUME,
}

/**
 * Pure JVM helper deciding whether launch should pause on the first-run
 * consent screen or auto-resume straight into runtime verification/chat.
 */
object RuntimeInstallProbe {
    fun evaluate(rootfsMarker: File, agyBinary: File): InstallProbeResult {
        val hasRootfs = rootfsMarker.isFile
        val hasAgy = agyBinary.isFile && agyBinary.length() > 0L
        return when {
            hasRootfs && hasAgy -> InstallProbeResult.READY_TO_RESUME
            hasRootfs || hasAgy -> InstallProbeResult.PARTIAL
            else -> InstallProbeResult.FRESH
        }
    }
}

/**
 * Pure JVM helper kept outside Android API dependencies so backup pruning
 * safety rules are unit-testable.
 */
object AgyBackupPruner {
    private val backupRegex = Regex("""^agy\..+\.old$""")

    fun pruneOldAgyBackups(binDir: File, currentAgyValid: Boolean): Int {
        if (!currentAgyValid) return 0
        val currentAgy = File(binDir, "agy")
        if (!currentAgy.isFile || currentAgy.length() == 0L) return 0
        val candidates = binDir.listFiles { _, name -> backupRegex.matches(name) } ?: return 0
        var removed = 0
        for (file in candidates) {
            if (file.isFile && file.delete()) {
                removed++
            }
        }
        return removed
    }
}

class ProotRuntimeManager(private val context: Context) {

    val paths = ProotPaths(
        nativeLibDir = File(context.applicationInfo.nativeLibraryDir ?: File(context.filesDir, "native-lib").absolutePath),
        prootLibDir = File(context.filesDir, "proot-lib"),
        rootfsDir = File(context.filesDir, "rootfs"),
        homeDir = File(context.filesDir, "home"),
        tmpDir = File(context.cacheDir, "tmp"),
    )

    private val rootfsMarker = File(paths.rootfsDir, ".rootfs_ready")
    private val localBinDir = File(paths.homeDir, ".local/bin")
    private val agyBinary = File(localBinDir, "agy")
    private val workspaceDir = File(paths.homeDir, "agynt")
    private val agentFile = File(paths.homeDir, ".gemini/config/agents/agynt.md")
    val workspaceManager = AssistantWorkspaceManager(workspaceDir, agentFile)

    private val httpClient = SharedClients.okHttp.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<BootstrapState>(BootstrapState.NotStarted)
    val state: StateFlow<BootstrapState> = _state.asStateFlow()

    private val _storageMetrics = MutableStateFlow<StorageMetrics?>(null)
    val storageMetrics: StateFlow<StorageMetrics?> = _storageMetrics.asStateFlow()

    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    val logLines: StateFlow<List<String>> = _logLines.asStateFlow()

    private val resolvConfLock = Any()
    private val bootstrapLock = Any()
    private val bootstrapMutex = Mutex()
    private var inFlightBootstrap: CompletableDeferred<Unit>? = null

    @Volatile
    private var lastResolvConfContent: String? = null

    @Volatile
    private var lastStorageMeasuredAtMs: Long = 0L

    @Volatile
    var disableSeccomp: Boolean = true

    @Volatile
    var lastBootstrapElapsedMs: Long? = null
        private set

    @Volatile
    var onWorkspaceSeeded: (() -> Unit)? = null

    @Volatile
    internal var prootRunner: ((command: List<String>, guestCwd: String, timeoutMs: Long) -> ProcessResult)? = null

    @Volatile
    internal var lastOneShotBindMounts: List<Pair<File, String>> = emptyList()
        private set

    @Volatile
    internal var processStarterOverride: ((command: List<String>, guestCwd: String) -> Process)? = null

    @Volatile
    internal var installerProcessStarter: (() -> Process)? = null

    @Volatile
    internal var installerTimeoutMs: Long = DEFAULT_INSTALLER_TIMEOUT_MS

    @Volatile
    internal var usableSpaceProvider: (() -> Long)? = null

    @Volatile
    internal var onResolvConfWritten: ((File, String) -> Unit)? = null

    @Volatile
    internal var onMeasureStorageCalled: (() -> Unit)? = null

    @Volatile
    internal var prepareNativeSymlinksOverride: (() -> Unit)? = null

    private val androidSymlinkOps = object : TarXzExtractor.SymlinkOps {
        override fun createSymlink(link: File, target: String) {
            if (link.exists() || isSymlink(link)) {
                link.delete()
            }
            Os.symlink(target, link.absolutePath)
        }
    }

    private fun isSymlink(file: File): Boolean = try {
        val stat = Os.lstat(file.absolutePath)
        (stat.st_mode and 0xF000) == 0xA000
    } catch (_: Throwable) {
        false
    }

    private fun appendLog(line: String) {
        val clean = SecretRedactor.redact(line.trimEnd())
        if (clean.isEmpty()) return
        val next = (_logLines.value + clean).takeLast(120)
        _logLines.value = next
    }

    private fun currentLogTail(): String = _logLines.value.takeLast(12).joinToString("\n")

    fun ensureDirectories() {
        paths.prootLibDir.mkdirs()
        paths.rootfsDir.mkdirs()
        paths.homeDir.mkdirs()
        paths.tmpDir.mkdirs()
        localBinDir.mkdirs()
        workspaceDir.mkdirs()
    }

    fun prepareNativeSymlinks() {
        prepareNativeSymlinksOverride?.let {
            ensureDirectories()
            it.invoke()
            return
        }
        ensureDirectories()
        val missing = AgyCliContract.REQUIRED_NATIVE_LIBS.filterNot {
            File(paths.nativeLibDir, it).isFile
        }
        if (missing.isNotEmpty()) {
            throw IOException(
                "Missing native proot libraries in ${paths.nativeLibDir.absolutePath}: ${missing.joinToString()}",
            )
        }
        for ((symlinkName, targetName) in AgyCliContract.VERSIONED_LIB_SYMLINKS) {
            val linkFile = File(paths.prootLibDir, symlinkName)
            val targetFile = File(paths.nativeLibDir, targetName)
            if (linkFile.exists() || isSymlink(linkFile)) {
                linkFile.delete()
            }
            Os.symlink(targetFile.absolutePath, linkFile.absolutePath)
        }
        appendLog("Prepared proot native libraries and symlinks.")
    }

    fun syncResolvConf(explicitDnsServers: List<String>? = null) {
        val etcDir = File(paths.rootfsDir, "etc")
        etcDir.mkdirs()
        val dnsServers = mutableListOf<String>()
        if (!explicitDnsServers.isNullOrEmpty()) {
            explicitDnsServers.forEach { raw ->
                val host = raw.substringBefore('%').trim()
                if (host.isNotEmpty()) {
                    dnsServers.add(host)
                }
            }
        } else {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val active = cm?.activeNetwork
                val props = if (active != null) cm.getLinkProperties(active) else null
                props?.dnsServers?.forEach { addr ->
                    val host = addr.hostAddress?.substringBefore('%')
                    if (!host.isNullOrBlank()) {
                        dnsServers.add(host)
                    }
                }
            } catch (_: Throwable) {
                // Fall back to public resolvers below.
            }
        }
        if (dnsServers.isEmpty()) {
            dnsServers.add(AgyCliContract.FALLBACK_DNS_PRIMARY)
            dnsServers.add(AgyCliContract.FALLBACK_DNS_SECONDARY)
        }
        val content = dnsServers.distinct().joinToString("\n") { "nameserver $it" } + "\n"
        val resolvFile = File(etcDir, "resolv.conf")
        synchronized(resolvConfLock) {
            if (lastResolvConfContent == content && resolvFile.isFile) {
                return
            }
            if (resolvFile.isFile && runCatching { resolvFile.readText() }.getOrNull() == content) {
                lastResolvConfContent = content
                return
            }
            resolvFile.writeText(content)
            lastResolvConfContent = content
            onResolvConfWritten?.invoke(resolvFile, content)
        }
    }

    suspend fun initializeOnLaunch(): Unit = withContext(Dispatchers.IO) {
        val probe = RuntimeInstallProbe.evaluate(rootfsMarker, agyBinary)
        if (probe == InstallProbeResult.READY_TO_RESUME && _state.value is BootstrapState.Ready) {
            return@withContext
        }
        when (probe) {
            InstallProbeResult.READY_TO_RESUME -> bootstrap()
            InstallProbeResult.PARTIAL -> {
                _state.value = BootstrapState.AwaitingConsent(isPartialInstall = true)
            }
            InstallProbeResult.FRESH -> {
                _state.value = BootstrapState.AwaitingConsent(isPartialInstall = false)
            }
        }
    }

    suspend fun bootstrap() {
        val (deferred, isOwner) = synchronized(bootstrapLock) {
            val existing = inFlightBootstrap
            if (existing != null && existing.isActive) {
                existing to false
            } else {
                val created = CompletableDeferred<Unit>()
                inFlightBootstrap = created
                created to true
            }
        }
        if (!isOwner) {
            deferred.await()
            return
        }
        try {
            bootstrapMutex.withLock {
                withContext(Dispatchers.IO) {
                    bootstrapInternal()
                }
            }
            deferred.complete(Unit)
        } catch (c: CancellationException) {
            deferred.cancel(c)
            throw c
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            synchronized(bootstrapLock) {
                if (inFlightBootstrap === deferred) {
                    inFlightBootstrap = null
                }
            }
        }
    }

    private suspend fun bootstrapInternal() {
        val startedAt = System.currentTimeMillis()
        var currentStep = "checking"
        try {
            coroutineContext.ensureActive()
            _state.value = BootstrapState.Checking
            appendLog("Starting runtime check (ABIs: ${Build.SUPPORTED_ABIS.joinToString()}).")

            currentStep = "native_libs"
            prepareNativeSymlinks()
            coroutineContext.ensureActive()

            if (!rootfsMarker.isFile) {
                currentStep = "download_rootfs"
                val freeBeforeDownload = usableSpaceProvider?.invoke() ?: usableStorageBytes()
                if (freeBeforeDownload < MIN_BOOTSTRAP_FREE_BYTES) {
                    throw IOException(
                        "Insufficient free storage (${freeBeforeDownload / (1024 * 1024)} MB available; at least ${MIN_BOOTSTRAP_FREE_BYTES / (1024 * 1024)} MB required).",
                    )
                }
                val spec = AgyCliContract.rootfsForAbis(Build.SUPPORTED_ABIS)
                    ?: throw IOException("Unsupported CPU ABI: ${Build.SUPPORTED_ABIS.joinToString()}. Requires arm64-v8a or x86_64.")
                val archive = File(context.cacheDir, "rootfs.tar.xz.part")
                try {
                    downloadAndVerifyRootfs(spec, archive)
                    coroutineContext.ensureActive()

                    currentStep = "extract_rootfs"
                    val freeBeforeExtract = usableSpaceProvider?.invoke() ?: usableStorageBytes()
                    val requiredExtractBytes = maxOf(archive.length() * 3L, MIN_EXTRACT_FREE_BYTES)
                    if (freeBeforeExtract < requiredExtractBytes) {
                        throw IOException(
                            "Insufficient free storage for rootfs extraction (${freeBeforeExtract / (1024 * 1024)} MB available; ${requiredExtractBytes / (1024 * 1024)} MB required).",
                        )
                    }
                    _state.value = BootstrapState.ExtractingRootfs(0f)
                    appendLog("Extracting ${spec.distroName}...")
                    val stats = TarXzExtractor.extract(
                        archiveFile = archive,
                        destDir = paths.rootfsDir,
                        stripTopLevelDir = spec.stripTopLevelDir,
                        symlinkOps = androidSymlinkOps,
                        onProgress = { read, total ->
                            _state.value = BootstrapState.ExtractingRootfs(
                                (read.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                            )
                        },
                    )
                    coroutineContext.ensureActive()
                    rootfsMarker.writeText("${spec.distroName}\nsha256=${spec.sha256}\n")
                    appendLog("Extracted ${stats.files} files, ${stats.directories} dirs, ${stats.symlinks} symlinks.")
                } finally {
                    archive.delete()
                }
            }

            currentStep = "rootfs_prereqs"
            coroutineContext.ensureActive()
            syncResolvConf()
            ensureCurlAndCerts()
            coroutineContext.ensureActive()

            currentStep = "install_agy"
            val initialProbe = if (agyBinary.isFile && agyBinary.length() > 0L) {
                probeVersionAndAuth()
            } else {
                BatchedProbeResult(agyVersion = null, signedIn = false)
            }

            val finalProbe = if (initialProbe.agyVersion != null) {
                appendLog("Found existing agy ${initialProbe.agyVersion}.")
                initialProbe
            } else {
                installAgyCli()
                val installedProbe = probeVersionAndAuth()
                if (installedProbe.agyVersion == null) {
                    throw IOException("agy installation finished, but `agy --version` failed.")
                }
                installedProbe
            }

            val verifiedVersion = finalProbe.agyVersion
                ?: throw IOException("agy installation finished, but `agy --version` was empty.")
            val pruned = AgyBackupPruner.pruneOldAgyBackups(localBinDir, currentAgyValid = true)
            if (pruned > 0) {
                appendLog("Pruned $pruned old agy backup file(s).")
            }

            currentStep = "seed_workspace"
            coroutineContext.ensureActive()
            _state.value = BootstrapState.SeedingWorkspace
            seedWorkspaceAndAgent()

            currentStep = "auth_status"
            val signedIn = finalProbe.signedIn
            if (signedIn) {
                val elapsed = System.currentTimeMillis() - startedAt
                lastBootstrapElapsedMs = elapsed
                _state.value = BootstrapState.Ready(
                    agyVersion = verifiedVersion,
                    storage = _storageMetrics.value,
                    bootstrapElapsedMs = elapsed,
                )
                appendLog("Runtime ready (agy $verifiedVersion) in ${elapsed}ms.")
            } else {
                lastBootstrapElapsedMs = System.currentTimeMillis() - startedAt
                _state.value = BootstrapState.AwaitingSignIn
                appendLog("Runtime ready; waiting for Google sign-in.")
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val msg = SecretRedactor.redact(t.message ?: t::class.java.simpleName)
            appendLog("FAILED [$currentStep]: $msg")
            _state.value = BootstrapState.Failed(
                step = currentStep,
                message = msg,
                redactedLog = currentLogTail(),
            )
        }
    }

    suspend fun refreshReadyState(): Unit = withContext(Dispatchers.IO) {
        val probe = probeVersionAndAuth()
        val ver = probe.agyVersion
        if (ver == null) {
            _state.value = BootstrapState.NotStarted
            return@withContext
        }
        if (probe.signedIn) {
            _state.value = BootstrapState.Ready(
                agyVersion = ver,
                storage = _storageMetrics.value,
                bootstrapElapsedMs = lastBootstrapElapsedMs,
            )
        } else {
            _state.value = BootstrapState.AwaitingSignIn
        }
    }

    suspend fun probeVersionAndAuth(): BatchedProbeResult = withContext(Dispatchers.IO) {
        if (!agyBinary.isFile) {
            return@withContext BatchedProbeResult(agyVersion = null, signedIn = false)
        }
        val res = runProotOneShot(
            command = BatchedStartupProbe.buildCommand(AgyCliContract.GUEST_AGY_BIN),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 20_000L,
        )
        BatchedStartupProbe.parse(res)
    }

    suspend fun refreshStorageUsage(force: Boolean = false): StorageMetrics = withContext(Dispatchers.IO) {
        val cached = _storageMetrics.value
        val ageMs = System.currentTimeMillis() - lastStorageMeasuredAtMs
        if (!force && cached != null && ageMs < STORAGE_FRESHNESS_MS) {
            return@withContext cached
        }
        measureStorageUsage()
    }

    suspend fun checkAuthStatus(): Boolean = withContext(Dispatchers.IO) {
        if (!agyBinary.isFile) return@withContext false
        syncResolvConf()
        val res = runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "login", "--status"),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 20_000L,
        )
        res.exitCode == 0
    }

    suspend fun readAgyVersion(): String? = withContext(Dispatchers.IO) {
        if (!agyBinary.isFile) return@withContext null
        val res = runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "--version"),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 15_000L,
        )
        if (res.exitCode == 0) {
            res.stdout.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        } else {
            null
        }
    }

    suspend fun pruneOldBackups(): Int = withContext(Dispatchers.IO) {
        val ver = readAgyVersion()
        val removed = AgyBackupPruner.pruneOldAgyBackups(localBinDir, currentAgyValid = ver != null)
        appendLog("Manual prune removed $removed backup file(s).")
        if (ver != null && _state.value is BootstrapState.Ready) {
            _state.value = BootstrapState.Ready(ver, _storageMetrics.value, lastBootstrapElapsedMs)
        }
        removed
    }

    suspend fun signOut(): Unit = withContext(Dispatchers.IO) {
        runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "logout"),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 15_000L,
        )
        appendLog("Signed out of Antigravity CLI.")
        _state.value = BootstrapState.AwaitingSignIn
    }

    suspend fun updateAgyCli(): ProcessResult = withContext(Dispatchers.IO) {
        appendLog("Running agy update...")
        val res = runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "update"),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 180_000L,
        )
        val updateSucceeded = res.exitCode == 0 && !res.timedOut
        val verifiedVer = readAgyVersion()
        if (updateSucceeded && verifiedVer != null) {
            val pruned = AgyBackupPruner.pruneOldAgyBackups(localBinDir, currentAgyValid = true)
            appendLog("agy update finished (version $verifiedVer, pruned $pruned backup(s)).")
            if (_state.value is BootstrapState.Ready) {
                _state.value = BootstrapState.Ready(verifiedVer, _storageMetrics.value, lastBootstrapElapsedMs)
            }
            res
        } else {
            val reason = when {
                res.timedOut -> "agy update timed out"
                res.exitCode != 0 -> "agy update failed (exit ${res.exitCode})"
                else -> "agy update exited 0 but agy --version failed"
            }
            val detail = SecretRedactor.redact((res.stderr.ifBlank { res.stdout }).takeLast(200))
            appendLog(if (detail.isNotBlank()) "$reason: $detail" else reason)
            if (verifiedVer != null && _state.value is BootstrapState.Ready) {
                _state.value = BootstrapState.Ready(verifiedVer, _storageMetrics.value, lastBootstrapElapsedMs)
            }
            if (res.exitCode == 0 && verifiedVer == null) {
                res.copy(exitCode = -1)
            } else {
                res
            }
        }
    }

    suspend fun compactConversations(): ProcessResult = withContext(Dispatchers.IO) {
        appendLog("Running agy conversations compact...")
        val res = runProotOneShot(
            command = listOf(AgyCliContract.GUEST_AGY_BIN, "conversations", "compact"),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 60_000L,
        )
        appendLog("Compaction finished (exit ${res.exitCode}).")
        val ver = readAgyVersion()
        if (ver != null && _state.value is BootstrapState.Ready) {
            _state.value = BootstrapState.Ready(ver, _storageMetrics.value, lastBootstrapElapsedMs)
        }
        res
    }

    private suspend fun downloadAndVerifyRootfs(spec: AgyCliContract.RootfsSpec, destFile: File) {
        _state.value = BootstrapState.DownloadingRootfs(0f, spec.distroName)
        appendLog("Downloading ${spec.distroName}...")
        val req = Request.Builder().url(spec.url).build()
        val call = httpClient.newCall(req)
        val downloadDone = AtomicBoolean(false)
        try {
            coroutineScope {
                val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!downloadDone.get()) call.cancel()
                    }
                }
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IOException("Rootfs download failed: HTTP ${resp.code}")
                        }
                        val body = resp.body
                        val total = body.contentLength()
                        val digest = MessageDigest.getInstance("SHA-256")
                        var downloaded = 0L
                        var lastPct = -1

                        body.byteStream().use { input ->
                            FileOutputStream(destFile).use { output ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    digest.update(buf, 0, n)
                                    downloaded += n
                                    if (total > 0) {
                                        val pct = ((downloaded * 100L) / total).toInt()
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            _state.value = BootstrapState.DownloadingRootfs(
                                                (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                                                spec.distroName,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                        if (!actualHex.equals(spec.sha256, ignoreCase = true)) {
                            destFile.delete()
                            throw SecurityException(
                                "Rootfs SHA-256 mismatch: expected ${spec.sha256}, got $actualHex",
                            )
                        }
                        appendLog("Rootfs downloaded and SHA-256 verified ($downloaded bytes).")
                    }
                    downloadDone.set(true)
                } finally {
                    cancelWatcher.cancel()
                }
            }
        } catch (t: Throwable) {
            destFile.delete()
            throw t
        }
    }

    private fun ensureCurlAndCerts() {
        if (RootfsPrereqChecker.hasCurlAndCaCerts(paths.rootfsDir)) {
            appendLog("curl and ca-certificates already present in Debian rootfs.")
            return
        }
        _state.value = BootstrapState.InstallingAgy("Installing curl and CA certificates...")
        appendLog("Installing curl and ca-certificates inside Debian rootfs...")
        val install = runProotOneShot(
            command = listOf(
                "/bin/bash",
                "-lc",
                "DEBIAN_FRONTEND=noninteractive apt-get update && apt-get install -y --no-install-recommends curl ca-certificates",
            ),
            guestCwd = AgyCliContract.GUEST_HOME,
            timeoutMs = 240_000L,
        )
        if (install.exitCode != 0) {
            throw IOException("Failed to install curl/ca-certificates (exit ${install.exitCode}): ${install.stderr.takeLast(300)}")
        }
    }

    private fun destroyProcessForcibly(proc: Process?) {
        if (proc == null) return
        runCatching {
            proc.destroy()
            if (proc.isAlive) proc.destroyForcibly()
        }
        runCatching { proc.outputStream.close() }
    }

    internal suspend fun installAgyCli() {
        _state.value = BootstrapState.InstallingAgy("Downloading official Antigravity CLI...")
        appendLog("Running official installer: ${AgyCliContract.AGY_INSTALLER_URL}")
        val cmd = "curl -fsSL ${AgyCliContract.AGY_INSTALLER_URL} | bash"
        val proc = installerProcessStarter?.invoke() ?: run {
            val pb = ProotCommandBuilder.createProcessBuilder(
                paths = paths,
                config = ProotLaunchConfig(
                    guestCommand = listOf("/bin/bash", "-lc", cmd),
                    guestCwd = AgyCliContract.GUEST_HOME,
                    disableSeccomp = disableSeccomp,
                ),
            )
            pb.redirectErrorStream(true)
            pb.start()
        }
        val timedOut = AtomicBoolean(false)
        val finishedNormally = AtomicBoolean(false)
        val lines = mutableListOf<String>()
        try {
            coroutineScope {
                val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finishedNormally.get()) destroyProcessForcibly(proc)
                    }
                }
                val watchdog = launch {
                    delay(installerTimeoutMs)
                    timedOut.set(true)
                    destroyProcessForcibly(proc)
                }
                try {
                    proc.inputStream.bufferedReader().useLines { seq ->
                        for (line in seq) {
                            coroutineContext.ensureActive()
                            val clean = SecretRedactor.redact(line)
                            lines.add(clean)
                            if (lines.size > 200) lines.removeAt(0)
                            appendLog(clean)
                            _state.value = BootstrapState.InstallingAgy(lines.takeLast(8).joinToString("\n"))
                        }
                    }
                    coroutineContext.ensureActive()
                    val finished = proc.waitFor(5_000L, TimeUnit.MILLISECONDS)
                    if (!finished) {
                        timedOut.set(true)
                        destroyProcessForcibly(proc)
                    }
                    finishedNormally.set(true)
                } finally {
                    watchdog.cancel()
                    cancelWatcher.cancel()
                }
            }
        } finally {
            if (proc.isAlive) {
                destroyProcessForcibly(proc)
            }
        }
        if (timedOut.get()) {
            throw IOException("Official agy installer timed out after ${installerTimeoutMs / 1000L}s.")
        }
        val rc = proc.exitValue()
        if (rc != 0) {
            throw IOException("Official agy installer failed (exit $rc): ${lines.takeLast(8).joinToString("\n")}")
        }
    }

    private fun seedWorkspaceAndAgent() {
        workspaceManager.seedIfMissing()
        onWorkspaceSeeded?.invoke()
    }

    fun startProotProcess(
        command: List<String>,
        extraGuestEnv: Map<String, String> = emptyMap(),
        guestCwd: String = AgyCliContract.GUEST_HOME,
        extraBindMounts: List<Pair<File, String>> = emptyList(),
    ): Process {
        syncResolvConf()
        processStarterOverride?.let { starter ->
            return starter(command, guestCwd)
        }
        val pb = ProotCommandBuilder.createProcessBuilder(
            paths = paths,
            config = ProotLaunchConfig(
                guestCommand = command,
                guestCwd = guestCwd,
                disableSeccomp = disableSeccomp,
                extraGuestEnv = extraGuestEnv,
                extraBindMounts = extraBindMounts,
            ),
        )
        return pb.start()
    }

    fun runProotOneShot(
        command: List<String>,
        guestCwd: String = AgyCliContract.GUEST_WORKSPACE,
        timeoutMs: Long = 30_000L,
        extraBindMounts: List<Pair<File, String>> = emptyList(),
    ): ProcessResult {
        syncResolvConf()
        lastOneShotBindMounts = extraBindMounts
        prootRunner?.let { runner ->
            return runner(command, guestCwd, timeoutMs)
        }
        val proc = processStarterOverride?.invoke(command, guestCwd) ?: run {
            val pb = ProotCommandBuilder.createProcessBuilder(
                paths = paths,
                config = ProotLaunchConfig(
                    guestCommand = command,
                    guestCwd = guestCwd,
                    disableSeccomp = disableSeccomp,
                    extraBindMounts = extraBindMounts,
                ),
            )
            pb.start()
        }
        val stdoutBuf = BoundedOutputBuffer(MAX_ONESHOT_OUTPUT_CHARS)
        val stderrBuf = BoundedOutputBuffer(MAX_ONESHOT_OUTPUT_CHARS)

        val stdoutThread = Thread({
            runCatching {
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { stdoutBuf.appendLine(it) }
                }
            }
        }, "agynt-proot-stdout").apply { isDaemon = true }

        val stderrThread = Thread({
            runCatching {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.forEach { stderrBuf.appendLine(it) }
                }
            }
        }, "agynt-proot-stderr").apply { isDaemon = true }

        stdoutThread.start()
        stderrThread.start()

        val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            destroyProcessForcibly(proc)
            runCatching { proc.waitFor(500, TimeUnit.MILLISECONDS) }
            stdoutThread.join(1000)
            stderrThread.join(1000)
            return ProcessResult(-1, stdoutBuf.snapshot(), stderrBuf.snapshot(), timedOut = true)
        }
        stdoutThread.join(2000)
        stderrThread.join(2000)
        if (stdoutThread.isAlive || stderrThread.isAlive) {
            runCatching { proc.inputStream.close() }
            runCatching { proc.errorStream.close() }
            stdoutThread.join(500)
            stderrThread.join(500)
        }
        return ProcessResult(proc.exitValue(), stdoutBuf.snapshot(), stderrBuf.snapshot())
    }

    private class BoundedOutputBuffer(private val maxChars: Int) {
        private val sb = StringBuilder()

        @Synchronized
        fun appendLine(line: String) {
            if (sb.length >= maxChars) return
            val remaining = maxChars - sb.length
            if (line.length + 1 <= remaining) {
                sb.append(line).append('\n')
            } else {
                sb.append(line, 0, (remaining - 1).coerceAtLeast(0))
                if (sb.length < maxChars) sb.append('\n')
            }
        }

        @Synchronized
        fun snapshot(): String = sb.toString()
    }

    fun probeInstallState(): InstallProbeResult =
        RuntimeInstallProbe.evaluate(rootfsMarker, agyBinary)

    fun hasAgyBinary(): Boolean = agyBinary.isFile && agyBinary.length() > 0L

    fun missingNativeLibs(): List<String> =
        AgyCliContract.REQUIRED_NATIVE_LIBS.filterNot { File(paths.nativeLibDir, it).isFile }

    fun missingNativeSymlinks(): List<String> =
        AgyCliContract.VERSIONED_LIB_SYMLINKS.keys.filterNot { name ->
            val linkFile = File(paths.prootLibDir, name)
            linkFile.exists() || isSymlink(linkFile)
        }

    fun usableStorageBytes(): Long = context.filesDir.usableSpace

    fun measureStorageUsage(): StorageMetrics {
        onMeasureStorageCalled?.invoke()
        val agyBytes = if (agyBinary.isFile) agyBinary.length() else 0L
        val oldBackups = localBinDir.listFiles { _, name -> Regex("""^agy\..+\.old$""").matches(name) }
            ?.sumOf { it.length() } ?: 0L
        val rawHomeBytes = dirSize(paths.homeDir)
        val metrics = StorageMetrics(
            rootfsBytes = dirSize(paths.rootfsDir),
            agyBinaryBytes = agyBytes,
            oldBackupsBytes = oldBackups,
            homeBytes = (rawHomeBytes - agyBytes - oldBackups).coerceAtLeast(0L),
            cacheBytes = dirSize(context.cacheDir),
        )
        _storageMetrics.value = metrics
        lastStorageMeasuredAtMs = System.currentTimeMillis()
        return metrics
    }

    private fun androidLstat(file: File): EntryStat? = try {
        val stat = Os.lstat(file.absolutePath)
        val mode = stat.st_mode and 0xF000
        EntryStat(
            isSymlink = mode == 0xA000,
            isDirectory = mode == 0x4000,
            isRegularFile = mode == 0x8000,
            sizeBytes = if (mode == 0x8000) stat.st_size else 0L,
        )
    } catch (_: Throwable) {
        null
    }

    private fun dirSize(root: File): Long =
        DirectorySizeCalculator.dirSize(root, ::androidLstat)

    companion object {
        private const val STORAGE_FRESHNESS_MS = 30_000L
        private const val DEFAULT_INSTALLER_TIMEOUT_MS = 180_000L
        private const val MAX_ONESHOT_OUTPUT_CHARS = 256 * 1024
        internal const val MIN_BOOTSTRAP_FREE_BYTES = 500L * 1024L * 1024L
        internal const val MIN_EXTRACT_FREE_BYTES = 350L * 1024L * 1024L
    }
}
