package us.snakepit.agynt.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.acp.CloudStreamJsonParser
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Pure JVM/Android zero-gateway SSH client built on `com.github.mwiede:jsch`.
 * Handles strict TOFU SHA-256 host key pinning, Ed25519 / imported keys,
 * Tailscale SSH (`none`), 3-leg Antigravity onboarding probes, SFTP browsing,
 * git diffs, `@file` search, and detached `agy server` execution.
 */
class SshClientManager {

    private val json = Json { ignoreUnknownKeys = true }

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
    ): SshProbeResult = withContext(Dispatchers.IO) {
        val (session, fp) = try {
            openSession(host, auth, acceptUnknownFingerprint)
        } catch (unverified: HostKeyUnverifiedException) {
            return@withContext SshProbeResult(
                leg1Ok = false,
                hostKeySha256 = unverified.fingerprintSha256,
                hostKeyType = unverified.keyType,
                errorLeg = 1,
                errorMessage = unverified.message,
            )
        } catch (mismatch: HostKeyMismatchException) {
            return@withContext SshProbeResult(
                leg1Ok = false,
                hostKeySha256 = mismatch.actualSha256,
                hostKeyType = mismatch.keyType,
                errorLeg = 1,
                errorMessage = mismatch.message,
            )
        } catch (t: Throwable) {
            return@withContext SshProbeResult(
                leg1Ok = false,
                errorLeg = 1,
                errorMessage = SecretRedactor.redact(t.message ?: t::class.java.simpleName),
            )
        }

        try {
            // Leg 2: Probe agy path, version, and sign-in status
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
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    errorLeg = 2,
                    errorMessage = "Could not find executable `agy` on remote host PATH or ~/.local/bin/agy.",
                )
            }
            if (leg2.exitCode != 0) {
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    errorLeg = 2,
                    errorMessage = SecretRedactor.redact(leg2.stderr.ifBlank { "agy probe failed (exit ${leg2.exitCode})" }),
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
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    detectedAgyBin = agyBin,
                    errorLeg = 2,
                    errorMessage = "Found agy at $agyBin, but `agy --version` returned no output.",
                )
            }
            if (!signedIn) {
                return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = false,
                    hostKeySha256 = fp,
                    detectedAgyBin = agyBin,
                    agyVersion = agyVer,
                    agySignedIn = false,
                    errorLeg = 2,
                    errorMessage = "Found agy $agyVer, but host is not signed in. Run `agy login` on the host first.",
                )
            }

            // Leg 3: ACP initialize handshake
            val acpVersion = runAcpInitializeProbe(session, agyBin)
                ?: return@withContext SshProbeResult(
                    leg1Ok = true,
                    leg2Ok = true,
                    leg3Ok = false,
                    hostKeySha256 = fp,
                    detectedAgyBin = agyBin,
                    agyVersion = agyVer,
                    agySignedIn = true,
                    errorLeg = 3,
                    errorMessage = "`agy acp --stdio` did not respond to ACP initialize.",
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
    ): SshExecResult = withContext(Dispatchers.IO) {
        val (session, _) = openSession(host, auth)
        try {
            execOnSession(session, REMOTE_PATH_EXPORT + command, timeoutMs)
        } finally {
            runCatching { session.disconnect() }
        }
    }

    suspend fun listDirectory(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        path: String,
    ): List<RemoteDirEntry> = withContext(Dispatchers.IO) {
        val (session, _) = openSession(host, auth)
        var sftp: ChannelSftp? = null
        try {
            val ch = session.openChannel("sftp") as ChannelSftp
            sftp = ch
            ch.connect(15_000)
            val resolved = when {
                path.isBlank() || path == "~" -> ch.home
                path.startsWith("~/") -> "${ch.home}/${path.removePrefix("~/")}"
                else -> path
            }
            @Suppress("UNCHECKED_CAST")
            val raw = ch.ls(resolved) as VectorLike
            raw.filterIsInstance<ChannelSftp.LsEntry>()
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
        } finally {
            runCatching { sftp?.disconnect() }
            runCatching { session.disconnect() }
        }
    }

    suspend fun listWorkspaceFiles(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
        query: String = "",
    ): List<String> = withContext(Dispatchers.IO) {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val cmd = "cd $cwdQuoted && (rg --files --hidden -g '!.git' 2>/dev/null || find . -maxdepth 4 -not -path '*/.git/*' -type f | sed 's|^\\./||') | head -n 400"
        val res = runOneShot(host, auth, cmd, timeoutMs = 15_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) return@withContext emptyList()
        val q = query.trim().lowercase()
        res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && (q.isEmpty() || it.lowercase().contains(q)) }
            .take(100)
            .toList()
    }

    suspend fun fetchGitDiff(
        host: RemoteHostRecord,
        auth: SshAuthConfig,
        workspacePath: String,
    ): String = withContext(Dispatchers.IO) {
        val cwdQuoted = SshShellEscaper.quoteRemotePath(workspacePath)
        val cmd = "cd $cwdQuoted && git status --short && echo '' && git diff"
        val res = runOneShot(host, auth, cmd, timeoutMs = 20_000L)
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "git diff failed (exit ${res.exitCode})" })
        }
        res.stdout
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
    ): SshExecResult = withContext(Dispatchers.IO) {
        val (session, _) = openSession(host, auth)
        var channel: ChannelExec? = null
        try {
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
            val stderrBuf = ByteArrayOutputStream()
            ch.setErrStream(stderrBuf)
            ch.connect(15_000)

            val rawOut = StringBuilder()
            var streamedDelta = false
            var finalFallback: String? = null
            BufferedReader(InputStreamReader(stdout, StandardCharsets.UTF_8), 32_768).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    rawOut.appendLine(line)
                    val ev = CloudStreamJsonParser.parseLine(line) ?: continue
                    ev.conversationId?.takeIf { it.isNotBlank() }?.let { onSessionId(it) }
                    if (!ev.textDelta.isNullOrEmpty()) {
                        streamedDelta = true
                        onTextDelta(ev.textDelta)
                    }
                    if (!ev.finalResponse.isNullOrBlank()) {
                        finalFallback = ev.finalResponse
                    }
                }
            }
            if (!streamedDelta && !finalFallback.isNullOrBlank()) {
                onTextDelta(finalFallback)
            }

            while (!ch.isClosed) {
                Thread.sleep(50)
            }
            SshExecResult(
                exitCode = ch.exitStatus,
                stdout = rawOut.toString(),
                stderr = SecretRedactor.redact(stderrBuf.toString(StandardCharsets.UTF_8.name())),
            )
        } finally {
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
                                put("version", "0.1.0")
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
        return try {
            val ch = session.openChannel("exec") as ChannelExec
            channel = ch
            ch.setCommand(command)
            val stdout = ch.inputStream
            val stderrBuf = ByteArrayOutputStream()
            ch.setErrStream(stderrBuf)
            ch.connect(15_000)

            val outBuf = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                while (stdout.available() > 0) {
                    val n = stdout.read(buf)
                    if (n <= 0) break
                    if (outBuf.size() < 2 * 1024 * 1024) {
                        outBuf.write(buf, 0, n)
                    }
                }
                if (ch.isClosed) {
                    if (stdout.available() > 0) continue
                    break
                }
                Thread.sleep(25)
            }
            SshExecResult(
                exitCode = if (ch.isClosed) ch.exitStatus else -1,
                stdout = outBuf.toString(StandardCharsets.UTF_8.name()),
                stderr = stderrBuf.toString(StandardCharsets.UTF_8.name()),
                timedOut = !ch.isClosed,
            )
        } finally {
            runCatching { channel?.disconnect() }
        }
    }

    companion object {
        const val REMOTE_PATH_EXPORT =
            "export PATH=\"\$HOME/.local/bin:/usr/local/bin:/opt/homebrew/bin:\$PATH\"; "
    }
}

private typealias VectorLike = java.util.Vector<*>
