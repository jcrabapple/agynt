package us.snakepit.agynt.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.CloudStreamEvent
import us.snakepit.agynt.acp.CloudStreamJsonParser
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MissingSshCredentialsException(
    message: String = "Host or SSH key unavailable.",
) : IllegalStateException(message)

/**
 * Pure JVM/Android zero-gateway SSH client built on `com.github.mwiede:jsch`.
 * Handles strict TOFU SHA-256 host key pinning, Ed25519 / imported keys,
 * Tailscale SSH (`none`), 3-leg Antigravity onboarding probes, SFTP browsing,
 * git diffs, `@file` search, and detached `agy server` execution.
 */
class SshClientManager(
    private val idleTtlMs: Long = DEFAULT_IDLE_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    internal data class SessionPoolKey(
        val hostId: String,
        val hostname: String,
        val port: Int,
        val username: String,
        val authType: String,
        val hostKeySha256: String?,
    )

    private class PooledSession(
        val session: Session,
        val createdAtMs: Long,
        @Volatile var lastUsedAtMs: Long,
    )

    private class PoolSlot {
        val mutex = Mutex()
        @Volatile
        var entry: PooledSession? = null
        @Volatile
        var invalidated: Boolean = false
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val sessionPool = ConcurrentHashMap<SessionPoolKey, PoolSlot>()
    private val lastProbeLatenciesMs = ConcurrentHashMap<String, Long>()

    private fun recordHostLatency(host: RemoteHostRecord, latencyMs: Long) {
        val clamped = latencyMs.coerceAtLeast(1L)
        if (host.hostId.isNotBlank()) {
            lastProbeLatenciesMs["id:${host.hostId}"] = clamped
        }
        if (host.hostname.isNotBlank()) {
            lastProbeLatenciesMs["ep:${host.hostname}:${host.port}"] = clamped
        }
    }

    fun getHostLatencyMs(hostId: String): Long? = lastProbeLatenciesMs["id:$hostId"]

    fun getEndpointLatencyMs(hostname: String, port: Int): Long? =
        lastProbeLatenciesMs["ep:$hostname:$port"]

    fun clearHostLatency(hostId: String) {
        lastProbeLatenciesMs.remove("id:$hostId")
    }

    fun snapshotHostLatencies(): Map<String, Long> =
        lastProbeLatenciesMs.entries
            .filter { it.key.startsWith("id:") }
            .associate { it.key.removePrefix("id:") to it.value }

    private fun poolKeyFor(host: RemoteHostRecord): SessionPoolKey = SessionPoolKey(
        hostId = host.hostId,
        hostname = host.hostname,
        port = host.port,
        username = host.username,
        authType = host.authType,
        hostKeySha256 = host.hostKeySha256?.trim()?.ifEmpty { null },
    )

    private fun isExpired(entry: PooledSession, nowMs: Long): Boolean =
        idleTtlMs <= 0L || (nowMs - entry.lastUsedAtMs) >= idleTtlMs

    private fun evictExpiredSlots(nowMs: Long, skipKey: SessionPoolKey) {
        val iterator = sessionPool.entries.iterator()
        while (iterator.hasNext()) {
            val (key, slot) = iterator.next()
            if (key == skipKey) continue
            val current = slot.entry ?: continue
            if (!current.session.isConnected || isExpired(current, nowMs)) {
                if (slot.mutex.tryLock()) {
                    try {
                        val lockedCurrent = slot.entry
                        if (lockedCurrent != null && (!lockedCurrent.session.isConnected || isExpired(lockedCurrent, nowMs))) {
                            slot.entry = null
                            runCatching { lockedCurrent.session.disconnect() }
                        }
                    } finally {
                        slot.mutex.unlock()
                    }
                }
            }
        }
    }

    private suspend fun acquirePooledSession(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        forceFresh: Boolean = false,
    ): Pair<PooledSession, Boolean> {
        val key = poolKeyFor(host)
        val now = clockMs()
        evictExpiredSlots(now, skipKey = key)

        while (true) {
            val slot = sessionPool.computeIfAbsent(key) { PoolSlot() }
            val result = slot.mutex.withLock {
                if (slot.invalidated) {
                    return@withLock null
                }
                val currentNow = clockMs()
                val existing = slot.entry
                if (!forceFresh && existing != null && existing.session.isConnected && !isExpired(existing, currentNow)) {
                    existing.lastUsedAtMs = currentNow
                    return@withLock existing to true
                }
                if (existing != null) {
                    slot.entry = null
                    runCatching { existing.session.disconnect() }
                }
                val auth = authProvider() ?: throw MissingSshCredentialsException()
                val (session, _) = openSession(host, auth)
                val openedAt = clockMs()
                val fresh = PooledSession(
                    session = session,
                    createdAtMs = openedAt,
                    lastUsedAtMs = openedAt,
                )
                if (!slot.invalidated) {
                    slot.entry = fresh
                }
                fresh to false
            }
            if (result != null) return result
        }
    }

    private suspend fun evictPooledSession(host: RemoteHostRecord, broken: PooledSession) {
        val key = poolKeyFor(host)
        val slot = sessionPool[key]
        if (slot != null) {
            slot.mutex.withLock {
                if (slot.entry === broken) {
                    slot.entry = null
                }
            }
        }
        runCatching { broken.session.disconnect() }
    }

    private fun isRetryableSessionFailure(t: Throwable, session: Session): Boolean {
        if (t is CancellationException) return false
        if (t is HostKeyMismatchException || t is HostKeyUnverifiedException || t is MissingSshCredentialsException) {
            return false
        }
        if (!session.isConnected) return true
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is JSchException || cur is IOException) return true
            cur = cur.cause
        }
        return false
    }

    private suspend fun <T> withPooledSession(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        block: (Session) -> T,
    ): T {
        val (pooled, fromPool) = acquirePooledSession(host, authProvider, forceFresh = false)
        return try {
            val out = block(pooled.session)
            pooled.lastUsedAtMs = clockMs()
            out
        } catch (t: Throwable) {
            if (!fromPool || !isRetryableSessionFailure(t, pooled.session)) {
                if (!pooled.session.isConnected) {
                    evictPooledSession(host, pooled)
                }
                throw t
            }
            evictPooledSession(host, pooled)
            val (fresh, _) = acquirePooledSession(host, authProvider, forceFresh = true)
            try {
                val out = block(fresh.session)
                fresh.lastUsedAtMs = clockMs()
                out
            } catch (retryErr: Throwable) {
                if (!fresh.session.isConnected) {
                    evictPooledSession(host, fresh)
                }
                throw retryErr
            }
        }
    }

    fun invalidateHost(hostId: String) {
        val keys = sessionPool.keys.filter { it.hostId == hostId }
        for (key in keys) {
            val slot = sessionPool.remove(key) ?: continue
            slot.invalidated = true
            val entry = slot.entry
            slot.entry = null
            if (entry != null) {
                runCatching { entry.session.disconnect() }
            }
        }
    }

    fun closeAll() {
        val keys = sessionPool.keys.toList()
        for (key in keys) {
            val slot = sessionPool.remove(key) ?: continue
            slot.invalidated = true
            val entry = slot.entry
            slot.entry = null
            if (entry != null) {
                runCatching { entry.session.disconnect() }
            }
        }
    }

    internal fun activePooledSessionCount(): Int =
        sessionPool.values.count { it.entry?.session?.isConnected == true }

    internal fun openSession(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        acceptUnknownFingerprint: String? = null,
        connectTimeoutMs: Int = 15_000,
    ): Pair<Session, String> {
        SshCryptoInit.ensureBouncyCastle()
        val jsch = JSch()

        val observedFingerprint = arrayOfNulls<String>(1)
        val observedType = arrayOfNulls<String>(1)
        val tofuError = arrayOfNulls<SecurityException>(1)

        val expected = host.hostKeySha256?.trim()?.ifEmpty { null }

        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(hostName: String?, key: ByteArray?): Int {
                if (key == null) return HostKeyRepository.NOT_INCLUDED
                val hk = runCatching { HostKey(hostName ?: host.hostname, key) }.getOrNull()
                val actualType = hk?.type ?: "unknown"
                val actualFp = SshKeyVault.computeSha256Fingerprint(key)
                observedFingerprint[0] = actualFp
                observedType[0] = actualType

                return when {
                    expected != null -> {
                        if (actualFp == expected) {
                            HostKeyRepository.OK
                        } else {
                            tofuError[0] = HostKeyMismatchException(expected, actualFp, actualType)
                            HostKeyRepository.CHANGED
                        }
                    }
                    acceptUnknownFingerprint != null && acceptUnknownFingerprint == actualFp -> {
                        HostKeyRepository.OK
                    }
                    else -> {
                        tofuError[0] = HostKeyUnverifiedException(actualFp, actualType)
                        HostKeyRepository.NOT_INCLUDED
                    }
                }
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "agynt-tofu-pin"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }

        val session = jsch.getSession(host.username, host.hostname, host.port)
        session.setSocketFactory(
            object : com.jcraft.jsch.SocketFactory {
                override fun createSocket(h: String, p: Int): java.net.Socket =
                    java.net.Socket(h, p).apply { tcpNoDelay = true }

                override fun getInputStream(socket: java.net.Socket): java.io.InputStream =
                    socket.getInputStream()

                override fun getOutputStream(socket: java.net.Socket): java.io.OutputStream =
                    socket.getOutputStream()
            },
        )
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("HashKnownHosts", "yes")
        session.serverAliveInterval = 15_000
        session.serverAliveCountMax = 3

        when (auth) {
            is SshAuthConfig.KeyAuth -> {
                val privBytes = auth.privateKeyPem.toByteArray(StandardCharsets.UTF_8)
                val passBytes = auth.passphrase?.takeIf { it.isNotEmpty() }?.toByteArray(StandardCharsets.UTF_8)
                jsch.addIdentity("agynt-${host.hostId}", privBytes, null, passBytes)
                session.setConfig("PreferredAuthentications", "publickey")
            }
            SshAuthConfig.TailscaleSsh -> {
                session.setConfig("PreferredAuthentications", "none,publickey")
                session.userInfo = object : UserInfo, UIKeyboardInteractive {
                    override fun getPassphrase(): String? = null
                    override fun getPassword(): String? = null
                    override fun promptPassword(message: String?): Boolean = false
                    override fun promptPassphrase(message: String?): Boolean = false
                    override fun promptYesNo(message: String?): Boolean = false
                    override fun showMessage(message: String?) = Unit
                    override fun promptKeyboardInteractive(
                        destination: String?,
                        name: String?,
                        instruction: String?,
                        prompt: Array<out String>?,
                        echo: BooleanArray?,
                    ): Array<String> = emptyArray()
                }
            }
        }

        try {
            session.connect(connectTimeoutMs)
        } catch (t: Throwable) {
            runCatching { session.disconnect() }
            tofuError[0]?.let { throw it }
            throw t
        }
        return session to (observedFingerprint[0] ?: expected.orEmpty())
    }

    /**
     * 3-leg zero-gateway onboarding probe:
     *   Leg 1: SSH handshake + TOFU SHA-256 fingerprint pin
     *   Leg 2: Locate `agy`, check `agy --version`, check `agy login --status`
     *   Leg 3: Open `agy acp --stdio`, send ACP `initialize`, close cleanly
     */
    suspend fun verifyHost(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        acceptUnknownFingerprint: String? = null,
        onProgress: ((SshProbeProgress) -> Unit)? = null,
    ): SshProbeResult = withContext(Dispatchers.IO) {
        onProgress?.invoke(SshProbeProgress(leg1 = ProbeLegState.RUNNING))
        val connectStartNs = System.nanoTime()
        val (session, fp) = try {
            openSession(host, auth, acceptUnknownFingerprint)
        } catch (unverified: HostKeyUnverifiedException) {
            onProgress?.invoke(SshProbeProgress(leg1 = ProbeLegState.FAILED))
            return@withContext SshProbeResult(
                leg1Ok = false,
                hostKeySha256 = unverified.fingerprintSha256,
                hostKeyType = unverified.keyType,
                errorLeg = 1,
                errorMessage = unverified.message,
            )
        } catch (mismatch: HostKeyMismatchException) {
            onProgress?.invoke(SshProbeProgress(leg1 = ProbeLegState.FAILED))
            return@withContext SshProbeResult(
                leg1Ok = false,
                hostKeySha256 = mismatch.actualSha256,
                hostKeyType = mismatch.keyType,
                errorLeg = 1,
                errorMessage = "The host's SSH key changed since it was last saved. Verify the machine wasn't replaced or tampered with before trusting the new key.",
                technicalDetails = mismatch.message,
            )
        } catch (t: Throwable) {
            onProgress?.invoke(SshProbeProgress(leg1 = ProbeLegState.FAILED))
            val raw = SecretRedactor.redact(t.message ?: t::class.java.simpleName)
            return@withContext SshProbeResult(
                leg1Ok = false,
                errorLeg = 1,
                errorMessage = formatSshError(t, host, auth),
                technicalDetails = raw,
            )
        }
        val connectLatencyMs = ((System.nanoTime() - connectStartNs) / 1_000_000L).coerceAtLeast(1L)
        recordHostLatency(host, connectLatencyMs)

        try {
            // Leg 2: Probe agy path, version, and sign-in status
            onProgress?.invoke(
                SshProbeProgress(
                    leg1 = ProbeLegState.PASSED,
                    leg2 = ProbeLegState.RUNNING,
                    leg3 = ProbeLegState.PENDING,
                ),
            )
            val probeCmd = buildString {
                append(REMOTE_PATH_EXPORT)
                append("AGY=$(command -v agy || echo \"\$HOME/.local/bin/agy\"); ")
                append("echo \"BIN:\$AGY\"; ")
                append("if [ ! -x \"\$AGY\" ]; then echo \"MISSING\"; exit 12; fi; ")
                append("echo \"VER:$(\"\$AGY\" --version 2>/dev/null | head -n1)\"; ")
                append("\"\$AGY\" login --status >/dev/null 2>&1 && echo \"AUTH:OK\" || echo \"AUTH:NO\"")
            }
            val leg2 = execOnSession(session, probeCmd, timeoutMs = 15_000L)
            if (leg2.exitCode == 12 || leg2.stdout.contains("MISSING")) {
                onProgress?.invoke(
                    SshProbeProgress(
                        leg1 = ProbeLegState.PASSED,
                        leg2 = ProbeLegState.FAILED,
                        leg3 = ProbeLegState.PENDING,
                    ),
                )
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    errorLeg = 2,
                    errorMessage = "Antigravity CLI was not found on this host. Install it on the remote machine and try again.",
                    technicalDetails = "Executable not found on PATH or ~/.local/bin/agy.",
                )
            }
            if (leg2.exitCode != 0) {
                onProgress?.invoke(
                    SshProbeProgress(
                        leg1 = ProbeLegState.PASSED,
                        leg2 = ProbeLegState.FAILED,
                        leg3 = ProbeLegState.PENDING,
                    ),
                )
                val stderr = SecretRedactor.redact(leg2.stderr.ifBlank { "Exit code ${leg2.exitCode}" })
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    errorLeg = 2,
                    errorMessage = "Connected over SSH, but the remote engine check failed. Confirm Antigravity is installed and runnable for ${host.username}.",
                    technicalDetails = stderr,
                )
            }

            var agyBin = host.agyBinPath
            var agyVer = ""
            var signedIn = false
            leg2.stdout.lineSequence().forEach { line ->
                when {
                    line.startsWith("BIN:") -> agyBin = line.removePrefix("BIN:").trim()
                    line.startsWith("VER:") -> agyVer = line.removePrefix("VER:").trim()
                    line.trim() == "AUTH:OK" -> signedIn = true
                }
            }
            if (agyVer.isBlank()) {
                onProgress?.invoke(
                    SshProbeProgress(
                        leg1 = ProbeLegState.PASSED,
                        leg2 = ProbeLegState.FAILED,
                        leg3 = ProbeLegState.PENDING,
                    ),
                )
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    detectedAgyBin = agyBin,
                    errorLeg = 2,
                    errorMessage = "Found Antigravity on this host, but it did not report a version. Try reinstalling or updating it on the remote machine.",
                    technicalDetails = "Path: $agyBin",
                )
            }
            if (!signedIn) {
                onProgress?.invoke(
                    SshProbeProgress(
                        leg1 = ProbeLegState.PASSED,
                        leg2 = ProbeLegState.FAILED,
                        leg3 = ProbeLegState.PENDING,
                    ),
                )
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    detectedAgyBin = agyBin,
                    agyVersion = agyVer,
                    agySignedIn = false,
                    errorLeg = 2,
                    errorMessage = "Antigravity ($agyVer) is installed, but this host is not signed in. Sign in on the remote machine first, then try again.",
                )
            }

            // Leg 3: ACP initialize handshake
            onProgress?.invoke(
                SshProbeProgress(
                    leg1 = ProbeLegState.PASSED,
                    leg2 = ProbeLegState.PASSED,
                    leg3 = ProbeLegState.RUNNING,
                ),
            )
            val acpVersion = runAcpInitializeProbe(session, agyBin)
                ?: run {
                    onProgress?.invoke(
                        SshProbeProgress(
                            leg1 = ProbeLegState.PASSED,
                            leg2 = ProbeLegState.PASSED,
                            leg3 = ProbeLegState.FAILED,
                        ),
                    )
                    return@withContext SshProbeResult(
                        leg1Ok = true,
                        leg2Ok = true,
                        leg3Ok = false,
                        hostKeySha256 = fp,
                        detectedAgyBin = agyBin,
                        agyVersion = agyVer,
                        agySignedIn = true,
                        errorLeg = 3,
                        errorMessage = "Could not start a live session on this host. Make sure Antigravity is up to date on the remote machine.",
                        technicalDetails = "Remote live session initialize handshake timed out or returned no response.",
                    )
                }

            onProgress?.invoke(
                SshProbeProgress(
                    leg1 = ProbeLegState.PASSED,
                    leg2 = ProbeLegState.PASSED,
                    leg3 = ProbeLegState.PASSED,
                ),
            )
            SshProbeResult(
                leg1Ok = true,
                leg2Ok = true,
                leg3Ok = true,
                hostKeySha256 = fp,
                detectedAgyBin = agyBin,
                agyVersion = agyVer,
                agySignedIn = true,
                acpServerVersion = acpVersion,
            )
        } finally {
            runCatching { session.disconnect() }
        }
    }

    suspend fun runOneShot(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        command: String,
        timeoutMs: Long = 20_000L,
    ): SshExecResult = runOneShot(
        host = host,
        authProvider = { auth },
        command = command,
        timeoutMs = timeoutMs,
    )

    suspend fun runOneShot(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        command: String,
        timeoutMs: Long = 20_000L,
    ): SshExecResult = withContext(Dispatchers.IO) {
        withPooledSession(host, authProvider) { session ->
            execOnSession(session, REMOTE_PATH_EXPORT + command, timeoutMs)
        }
    }

    suspend fun listDirectory(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        path: String,
    ): RemoteDirListing = listDirectory(
        host = host,
        authProvider = { auth },
        path = path,
    )

    suspend fun listDirectory(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        path: String,
    ): RemoteDirListing = withContext(Dispatchers.IO) {
        withPooledSession(host, authProvider) { session ->
            var sftp: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                sftp = ch
                ch.connect(15_000)
                val requested = when {
                    path.isBlank() || path == "~" -> ch.home
                    path.startsWith("~/") -> "${ch.home}/${path.removePrefix("~/")}"
                    else -> path
                }
                val resolved = runCatching { ch.realpath(requested) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: requested
                @Suppress("UNCHECKED_CAST")
                val raw = ch.ls(resolved) as VectorLike
                val entries = raw.filterIsInstance<ChannelSftp.LsEntry>()
                    .filter { it.filename != "." && it.filename != ".." }
                    .map { entry ->
                        val base = resolved.trimEnd('/')
                        val full = if (base.isEmpty()) "/${entry.filename}" else "$base/${entry.filename}"
                        RemoteDirEntry(
                            name = entry.filename,
                            fullPath = full,
                            isDirectory = entry.attrs.isDir,
                        )
                    }
                    .sortedWith(compareByDescending<RemoteDirEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
                RemoteDirListing(resolvedPath = resolved, entries = entries)
            } finally {
                runCatching { sftp?.disconnect() }
            }
        }
    }

    suspend fun listWorkspaceFiles(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        query: String = "",
        maxResults: Int = 100,
    ): List<String> = listWorkspaceFiles(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        query = query,
        maxResults = maxResults,
    )

    suspend fun listWorkspaceFiles(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        query: String = "",
        maxResults: Int = 100,
    ): List<String> = withContext(Dispatchers.IO) {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val cmd = "cd $cwdQuoted && (rg --files --hidden -g '!.git' 2>/dev/null || find . -maxdepth 4 -not -path '*/.git/*' -type f | sed 's|^\\./||') | head -n 400"
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 15_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) return@withContext emptyList()
        val q = query.trim().lowercase()
        res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && (q.isEmpty() || it.lowercase().contains(q)) }
            .take(maxResults)
            .toList()
    }

    suspend fun fetchGitDiff(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
    ): String = fetchGitDiff(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
    )

    suspend fun fetchGitDiff(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
    ): String = withContext(Dispatchers.IO) {
        val cmd = SshGitCommandBuilder.buildFetchGitDiffCommand(workspacePath)
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "git diff failed (exit ${res.exitCode})" })
        }
        res.stdout
    }

    suspend fun stageFile(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        relativePath: String,
    ) = stageFile(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        relativePath = relativePath,
    )

    suspend fun stageFile(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        relativePath: String,
    ): Unit = withContext(Dispatchers.IO) {
        val cmd = SshGitCommandBuilder.buildStageFileCommand(workspacePath, relativePath)
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0) {
            throw IllegalStateException(res.stderr.ifBlank { "git add failed (exit ${res.exitCode})" })
        }
    }

    suspend fun unstageFile(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        relativePath: String,
    ) = unstageFile(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        relativePath = relativePath,
    )

    suspend fun unstageFile(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        relativePath: String,
    ): Unit = withContext(Dispatchers.IO) {
        val cmd = SshGitCommandBuilder.buildUnstageFileCommand(workspacePath, relativePath)
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0) {
            throw IllegalStateException(res.stderr.ifBlank { "git unstage failed (exit ${res.exitCode})" })
        }
    }

    suspend fun revertFile(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        relativePath: String,
    ) = revertFile(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        relativePath = relativePath,
    )

    suspend fun revertFile(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        relativePath: String,
    ): Unit = withContext(Dispatchers.IO) {
        val cmd = SshGitCommandBuilder.buildRevertFileCommand(workspacePath, relativePath)
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0) {
            throw IllegalStateException(res.stderr.ifBlank { "git revert failed (exit ${res.exitCode})" })
        }
    }

    suspend fun captureShadowSnapshot(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        conversationId: String,
        turnId: String,
        phase: String,
        preTreeOid: String? = null,
    ): RemoteGitSnapshotResult = captureShadowSnapshot(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        conversationId = conversationId,
        turnId = turnId,
        phase = phase,
        preTreeOid = preTreeOid,
    )

    suspend fun captureShadowSnapshot(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        conversationId: String,
        turnId: String,
        phase: String,
        preTreeOid: String? = null,
    ): RemoteGitSnapshotResult = withContext(Dispatchers.IO) {
        val refName = SshGitCommandBuilder.buildCheckpointRefName(conversationId, turnId, phase)
        val cmd = SshGitCommandBuilder.buildCaptureShadowSnapshotCommand(
            workspacePath = workspacePath,
            conversationId = conversationId,
            turnId = turnId,
            phase = phase,
            preTreeOid = preTreeOid,
        )
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 15_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "git shadow snapshot failed (exit ${res.exitCode})" })
        }
        SshGitCommandBuilder.parseCaptureShadowSnapshotOutput(res.stdout, refName)
    }

    suspend fun checkGitCheckpointConflicts(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        postTreeOid: String,
        relativePaths: List<String>,
    ): RemoteGitConflictCheckResult = checkGitCheckpointConflicts(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        postTreeOid = postTreeOid,
        relativePaths = relativePaths,
    )

    suspend fun checkGitCheckpointConflicts(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        postTreeOid: String,
        relativePaths: List<String>,
    ): RemoteGitConflictCheckResult = withContext(Dispatchers.IO) {
        if (relativePaths.isEmpty()) {
            return@withContext RemoteGitConflictCheckResult(
                isGitRepo = true,
                conflictedPaths = emptySet(),
                cleanPaths = emptySet(),
            )
        }
        val cmd = SshGitCommandBuilder.buildCheckConflictsCommand(
            workspacePath = workspacePath,
            postTreeOid = postTreeOid,
            relativePaths = relativePaths,
        )
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 15_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "git conflict check failed (exit ${res.exitCode})" })
        }
        SshGitCommandBuilder.parseCheckConflictsOutput(res.stdout, relativePaths)
    }

    suspend fun restoreGitCheckpoint(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        preTreeOid: String,
        postTreeOid: String?,
        pathsToRestore: List<String>,
        pathsToDelete: List<String>,
    ): RemoteGitRollbackResult = restoreGitCheckpoint(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        preTreeOid = preTreeOid,
        postTreeOid = postTreeOid,
        pathsToRestore = pathsToRestore,
        pathsToDelete = pathsToDelete,
    )

    suspend fun restoreGitCheckpoint(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        preTreeOid: String,
        postTreeOid: String?,
        pathsToRestore: List<String>,
        pathsToDelete: List<String>,
    ): RemoteGitRollbackResult = withContext(Dispatchers.IO) {
        if (pathsToRestore.isEmpty() && pathsToDelete.isEmpty()) {
            return@withContext RemoteGitRollbackResult()
        }
        val cmd = SshGitCommandBuilder.buildRestoreCheckpointCommand(
            workspacePath = workspacePath,
            preTreeOid = preTreeOid,
            postTreeOid = postTreeOid,
            pathsToRestore = pathsToRestore,
            pathsToDelete = pathsToDelete,
        )
        val res = runOneShot(host, authProvider, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "git checkpoint restore failed (exit ${res.exitCode})" })
        }
        SshGitCommandBuilder.parseRestoreCheckpointOutput(res.stdout)
    }

    suspend fun pruneGitCheckpointRefs(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        refNames: List<String>,
    ) = pruneGitCheckpointRefs(
        host = host,
        authProvider = { auth },
        workspacePath = workspacePath,
        refNames = refNames,
    )

    suspend fun pruneGitCheckpointRefs(
        host: RemoteHostRecord,
        authProvider: suspend () -> SshAuthConfig?,
        workspacePath: String,
        refNames: List<String>,
    ): Unit = withContext(Dispatchers.IO) {
        if (refNames.isEmpty()) return@withContext
        val cmd = SshGitCommandBuilder.buildPruneCheckpointRefsCommand(workspacePath, refNames)
        runOneShot(host, authProvider, cmd, timeoutMs = 15_000L)
    }

    /**
     * Runs a prompt via Antigravity's built-in persistent daemon (`agy server start`
     * + `agy --server --output-format stream-json -p=<prompt>`), allowing long remote coding
     * jobs to finish on the host even if the phone disconnects.
     */
    suspend fun runDetachedServerTurn(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        acpSessionId: String?,
        prompt: String,
        onTextDelta: (String) -> Unit,
        onSessionId: (String) -> Unit,
        readTimeoutMs: Long = DEFAULT_DETACHED_READ_TIMEOUT_MS,
        closeWaitTimeoutMs: Long = DEFAULT_DETACHED_CLOSE_WAIT_MS,
        onToolEvent: ((CloudStreamEvent) -> Unit)? = null,
    ): SshExecResult = withContext(Dispatchers.IO) {
        val (session, _) = openSession(host, auth)
        var channel: ChannelExec? = null
        val timedOut = AtomicBoolean(false)
        val cancelledByCoroutine = AtomicBoolean(false)
        val finishedNormally = AtomicBoolean(false)
        val readWatchdogRef = AtomicReference<ScheduledFuture<*>?>(null)
        fun armReadWatchdog(ch: ChannelExec) {
            if (readTimeoutMs <= 0L) return
            val next = timeoutScheduler.schedule(
                {
                    timedOut.set(true)
                    runCatching { ch.disconnect() }
                },
                readTimeoutMs.coerceAtLeast(1L),
                TimeUnit.MILLISECONDS,
            )
            readWatchdogRef.getAndSet(next)?.cancel(false)
        }
        try {
            coroutineScope {
                val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finishedNormally.get()) {
                            cancelledByCoroutine.set(true)
                            readWatchdogRef.getAndSet(null)?.cancel(false)
                            runCatching { channel?.disconnect() }
                            runCatching { session.disconnect() }
                        }
                    }
                }
                try {
                    coroutineContext.ensureActive()
                    val agyCmd = if (host.agyBinPath.startsWith("~/")) {
                        SshShellEscaper.quoteRemotePath(host.agyBinPath)
                    } else {
                        SshShellEscaper.quote(host.agyBinPath.ifBlank { "agy" })
                    }
                    val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
                    val convFlag = if (!acpSessionId.isNullOrBlank()) {
                        "--conversation ${SshShellEscaper.quote(acpSessionId)} "
                    } else {
                        ""
                    }
                    val cmd = buildString {
                        append(REMOTE_PATH_EXPORT)
                        append("$agyCmd server start >/dev/null 2>&1 || true; ")
                        append("cd $cwdQuoted && ")
                        append("$agyCmd --server --output-format stream-json $convFlag${SshShellEscaper.quote("-p=$prompt")}")
                    }
                    val ch = session.openChannel("exec") as ChannelExec
                    channel = ch
                    ch.setCommand(cmd)
                    val stdout = ch.inputStream
                    val stderrBuf = BoundedByteArrayOutputStream(MAX_EXEC_STDERR_BYTES)
                    ch.setErrStream(stderrBuf)
                    ch.connect(15_000)

                    val rawOut = StringBuilder()
                    var rawOutTruncated = false
                    var streamedDelta = false
                    var finalFallback: String? = null
                    try {
                        BufferedReader(InputStreamReader(stdout, StandardCharsets.UTF_8), 32_768).use { reader ->
                            while (true) {
                                coroutineContext.ensureActive()
                                armReadWatchdog(ch)
                                val line = reader.readLine() ?: break
                                readWatchdogRef.getAndSet(null)?.cancel(false)
                                coroutineContext.ensureActive()
                                if (rawOut.length < MAX_EXEC_STDOUT_BYTES) {
                                    val remaining = MAX_EXEC_STDOUT_BYTES - rawOut.length
                                    if (line.length + 1 <= remaining) {
                                        rawOut.appendLine(line)
                                    } else {
                                        rawOut.append(line.take(remaining))
                                        rawOutTruncated = true
                                    }
                                } else if (!rawOutTruncated) {
                                    rawOutTruncated = true
                                }
                                val ev = CloudStreamJsonParser.parseLine(line) ?: continue
                                ev.conversationId?.takeIf { it.isNotBlank() }?.let { onSessionId(it) }
                                if (ev.toolTitle != null) {
                                    onToolEvent?.invoke(ev)
                                }
                                if (!ev.textDelta.isNullOrEmpty()) {
                                    streamedDelta = true
                                    onTextDelta(ev.textDelta)
                                }
                                if (!ev.finalResponse.isNullOrBlank()) {
                                    finalFallback = ev.finalResponse
                                }
                            }
                        }
                    } catch (ioe: IOException) {
                        if (cancelledByCoroutine.get()) {
                            throw CancellationException("Detached SSH turn cancelled", ioe)
                        }
                        if (!timedOut.get()) {
                            throw ioe
                        }
                    } finally {
                        readWatchdogRef.getAndSet(null)?.cancel(false)
                    }

                    if (cancelledByCoroutine.get()) {
                        throw CancellationException("Detached SSH turn cancelled")
                    }
                    coroutineContext.ensureActive()

                    val fallback = finalFallback
                    if (!streamedDelta && !fallback.isNullOrBlank()) {
                        onTextDelta(fallback)
                    }

                    if (!timedOut.get()) {
                        awaitChannelClose(
                            isClosed = { ch.isClosed },
                            disconnect = { runCatching { ch.disconnect() } },
                            timeoutMs = closeWaitTimeoutMs,
                        )
                    }
                    val didTimeout = timedOut.get()
                    val stderrText = if (didTimeout && stderrBuf.sizeBytes() == 0) {
                        "Detached SSH read timed out after ${readTimeoutMs}ms."
                    } else {
                        stderrBuf.toUtf8String()
                    }
                    finishedNormally.set(true)
                    cancelWatcher.cancel()
                    SshExecResult(
                        exitCode = if (!didTimeout && ch.isClosed) ch.exitStatus else -1,
                        stdout = rawOut.toString(),
                        stderr = SecretRedactor.redact(stderrText),
                        timedOut = didTimeout,
                    )
                } finally {
                    finishedNormally.set(true)
                    cancelWatcher.cancel()
                }
            }
        } finally {
            readWatchdogRef.getAndSet(null)?.cancel(false)
            runCatching { channel?.disconnect() }
            runCatching { session.disconnect() }
        }
    }

    private fun runAcpInitializeProbe(session: Session, agyBin: String): String? {
        var channel: ChannelExec? = null
        return try {
            val ch = session.openChannel("exec") as ChannelExec
            channel = ch
            val quotedBin = if (agyBin.startsWith("~/")) {
                SshShellEscaper.quoteRemotePath(agyBin)
            } else {
                SshShellEscaper.quote(agyBin)
            }
            ch.setCommand("$REMOTE_PATH_EXPORT$quotedBin acp --stdio")
            val input = ch.inputStream
            val output = ch.outputStream
            ch.connect(15_000)

            val initFrame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "initialize")
                put(
                    "params",
                    buildJsonObject {
                        put("protocolVersion", 1)
                        put("clientCapabilities", buildJsonObject {})
                        put(
                            "clientInfo",
                            buildJsonObject {
                                put("name", "agynt-android-probe")
                                put("version", BuildConfig.VERSION_NAME)
                            },
                        )
                    },
                )
            }
            OutputStreamWriter(output, StandardCharsets.UTF_8).use { writer ->
                writer.write(initFrame.toString())
                writer.write("\n")
                writer.flush()

                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8), 16_384).use { reader ->
                    val deadline = System.currentTimeMillis() + 12_000L
                    while (System.currentTimeMillis() < deadline) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
                        val result = obj["result"] as? JsonObject ?: continue
                        val version = (result["agentInfo"] as? JsonObject)?.get("version")?.jsonPrimitive?.contentOrNull
                        return version ?: "unknown"
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { channel?.disconnect() }
        }
    }

    internal fun execOnSession(session: Session, command: String, timeoutMs: Long): SshExecResult {
        var channel: ChannelExec? = null
        val timedOut = AtomicBoolean(false)
        var timeoutFuture: java.util.concurrent.ScheduledFuture<*>? = null
        return try {
            val ch = session.openChannel("exec") as ChannelExec
            channel = ch
            ch.setCommand(command)
            val stdout = ch.inputStream
            val stderrBuf = BoundedByteArrayOutputStream(MAX_EXEC_STDERR_BYTES)
            ch.setErrStream(stderrBuf)
            val connectTimeout = timeoutMs.coerceIn(1_000L, 15_000L).toInt()
            ch.connect(connectTimeout)

            val deadline = System.currentTimeMillis() + timeoutMs
            timeoutFuture = timeoutScheduler.schedule(
                {
                    timedOut.set(true)
                    runCatching { ch.disconnect() }
                },
                timeoutMs.coerceAtLeast(1L),
                TimeUnit.MILLISECONDS,
            )

            val outBuf = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            try {
                while (true) {
                    val n = stdout.read(buf)
                    if (n == -1) break
                    if (n > 0 && outBuf.size() < MAX_EXEC_STDOUT_BYTES) {
                        val remaining = MAX_EXEC_STDOUT_BYTES - outBuf.size()
                        outBuf.write(buf, 0, minOf(n, remaining))
                    }
                }
            } catch (ioe: IOException) {
                if (!timedOut.get() && !session.isConnected) {
                    throw ioe
                }
            }

            while (!timedOut.get() && !ch.isClosed && System.currentTimeMillis() < deadline) {
                if (!session.isConnected) {
                    throw IOException("SSH session disconnected before channel closed")
                }
                Thread.sleep(1)
            }

            val didTimeout = timedOut.get() || !ch.isClosed
            SshExecResult(
                exitCode = if (!didTimeout && ch.isClosed) ch.exitStatus else -1,
                stdout = outBuf.toString(StandardCharsets.UTF_8.name()),
                stderr = stderrBuf.toUtf8String(),
                timedOut = didTimeout,
            )
        } finally {
            timeoutFuture?.cancel(false)
            runCatching { channel?.disconnect() }
        }
    }

    internal class BoundedByteArrayOutputStream(
        private val maxBytes: Int,
    ) : OutputStream() {
        private val lock = Any()
        private val buf = ByteArrayOutputStream()
        private var truncated = false

        override fun write(b: Int) {
            synchronized(lock) {
                if (buf.size() < maxBytes) {
                    buf.write(b)
                } else {
                    truncated = true
                }
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (off < 0 || len < 0 || off + len > b.size) throw IndexOutOfBoundsException()
            if (len == 0) return
            synchronized(lock) {
                val remaining = maxBytes - buf.size()
                if (remaining > 0) {
                    val toWrite = minOf(len, remaining)
                    buf.write(b, off, toWrite)
                    if (toWrite < len) truncated = true
                } else {
                    truncated = true
                }
            }
        }

        fun sizeBytes(): Int = synchronized(lock) { buf.size() }

        fun wasTruncated(): Boolean = synchronized(lock) { truncated }

        fun toUtf8String(): String = synchronized(lock) {
            val base = buf.toString(StandardCharsets.UTF_8.name())
            if (truncated) "$base\n[stderr truncated at $maxBytes bytes]" else base
        }
    }

    internal class DetachedTextCoalescer {
        private val lock = Any()
        private val buffer = StringBuilder()
        private var dirty = false

        fun append(delta: String): Boolean {
            if (delta.isEmpty()) return false
            synchronized(lock) {
                buffer.append(delta)
                dirty = true
            }
            return true
        }

        fun flushIfDirty(): String? = synchronized(lock) {
            if (!dirty) return null
            dirty = false
            buffer.toString()
        }

        fun snapshot(): String = synchronized(lock) { buffer.toString() }

        fun isBlank(): Boolean = synchronized(lock) {
            if (buffer.isEmpty()) return@synchronized true
            for (i in 0 until buffer.length) {
                if (!buffer[i].isWhitespace()) return@synchronized false
            }
            true
        }

        fun length(): Int = synchronized(lock) { buffer.length }
    }

    companion object {
        const val DEFAULT_IDLE_TTL_MS = 120_000L
        const val MAX_EXEC_STDOUT_BYTES = 2 * 1024 * 1024
        const val MAX_EXEC_STDERR_BYTES = 512 * 1024
        const val DEFAULT_DETACHED_READ_TIMEOUT_MS = 180_000L
        const val DEFAULT_DETACHED_CLOSE_WAIT_MS = 2_000L
        const val REMOTE_PATH_EXPORT =
            "export PATH=\"\$HOME/.local/bin:/usr/local/bin:/opt/homebrew/bin:\$PATH\"; "

        internal suspend fun awaitChannelClose(
            isClosed: () -> Boolean,
            disconnect: () -> Unit,
            timeoutMs: Long,
        ) {
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1L)
            while (!isClosed() && System.currentTimeMillis() < deadline) {
                kotlin.coroutines.coroutineContext.ensureActive()
                delay(10)
            }
            if (!isClosed()) {
                disconnect()
            }
        }

        private val timeoutScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "agynt-ssh-exec-timeout").apply { isDaemon = true }
        }

        fun formatSshError(t: Throwable, host: RemoteHostRecord, auth: SshAuthConfig): String {
            val combined = buildString {
                var cur: Throwable? = t
                while (cur != null) {
                    append(cur::class.java.simpleName)
                    append(": ")
                    append(cur.message.orEmpty())
                    append('\n')
                    cur = cur.cause
                }
            }.lowercase()

            return when {
                "auth fail" in combined || "userauth fail" in combined || "auth cancel" in combined -> {
                    if (auth is SshAuthConfig.TailscaleSsh) {
                        "Tailscale SSH authentication failed for ${host.username}@${host.hostname}. Confirm Tailscale is connected on both devices and Tailscale SSH is enabled on the host."
                    } else {
                        "Authentication failed for ${host.username}@${host.hostname}. Make sure your public key is added to ~/.ssh/authorized_keys on the host and your username is correct."
                    }
                }
                "invalid privatekey" in combined || "passphrase" in combined || "decrypt" in combined -> {
                    "Could not unlock the SSH private key. Check that the key format is valid and the passphrase is correct."
                }
                "unknownhostexception" in combined || "name or service not known" in combined || "nodename nor servname" in combined -> {
                    "Could not find \"${host.hostname}\". Check the hostname or IP address and your Wi-Fi or VPN connection."
                }
                "connection refused" in combined || "econnrefused" in combined -> {
                    "Connection refused on ${host.hostname}:${host.port}. Make sure the SSH server is running and port ${host.port} is open."
                }
                "timed out" in combined || "timeout" in combined || "sockettimeoutexception" in combined -> {
                    "Connection to ${host.hostname}:${host.port} timed out. Make sure the host is awake, reachable on your network, and not blocked by a firewall."
                }
                "network is unreachable" in combined || "no route to host" in combined || "enetunreach" in combined || "ehostunreach" in combined -> {
                    "Could not reach ${host.hostname}. Check your Wi-Fi, mobile data, or VPN connection."
                }
                else -> {
                    val redacted = SecretRedactor.redact(t.message ?: t::class.java.simpleName)
                    "Could not connect to ${host.hostname}:${host.port}. $redacted"
                }
            }
        }
    }
}

private typealias VectorLike = java.util.Vector<*>
