package us.snakepit.agynt

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.session.Session as MinaSession
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.UserAuthNoneFactory
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.acp.AcpSessionController
import us.snakepit.agynt.acp.ExecutionTarget
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.ssh.HostKeyMismatchException
import us.snakepit.agynt.ssh.HostKeyUnverifiedException
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshExecAcpTransport
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.security.PublicKey
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SshExecAcpTransportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private object NoopCipher : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray) = EncryptedPayload(ByteArray(12), plaintext)
        override fun decrypt(payload: EncryptedPayload) = payload.ciphertext
    }

    private fun startEmbeddedSshd(
        allowNoneAuth: Boolean = false,
        acceptedClientKey: PublicKey? = null,
        sftpRoot: File = tempFolder.root,
        loadCalls: AtomicInteger = AtomicInteger(0),
        fixedPort: Int = 0,
        sessionCreatedCounter: AtomicInteger? = null,
    ): Pair<SshServer, String> {
        SshCryptoInit.ensureBouncyCastle()
        val hostKeyFile = File(tempFolder.root, "hostkey_${System.nanoTime()}.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = fixedPort
            CoreModuleProperties.TCP_NODELAY.set(this, true)
            setKeyPairProvider(keyProvider)
            if (allowNoneAuth) {
                userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            } else {
                publickeyAuthenticator = PublickeyAuthenticator { _, key, _ ->
                    acceptedClientKey != null && KeyUtils.compareKeys(key, acceptedClientKey)
                }
            }
            if (sessionCreatedCounter != null) {
                addSessionListener(
                    object : SessionListener {
                        override fun sessionCreated(session: MinaSession) {
                            sessionCreatedCounter.incrementAndGet()
                        }
                    },
                )
            }
            commandFactory = CommandFactory { _, cmd ->
                MockRemoteCommand(cmd, json, loadCalls)
            }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(sftpRoot.toPath())
        }
        sshd.start()

        val serverKey = keyProvider.loadKeys(null).first().public
        val buf = ByteArrayBuffer()
        buf.putRawPublicKey(serverKey)
        val fp = SshKeyVault.computeSha256Fingerprint(buf.compactData)
        return sshd to fp
    }

    private class MockRemoteCommand(
        private val cmd: String,
        private val json: Json,
        private val loadCalls: AtomicInteger,
    ) : Command {
        private var input: InputStream? = null
        private var output: OutputStream? = null
        private var errorStream: OutputStream? = null
        private var exitCallback: ExitCallback? = null
        private var worker: Thread? = null

        override fun setInputStream(inStream: InputStream) {
            input = inStream
        }

        override fun setOutputStream(outStream: OutputStream) {
            output = outStream
        }

        override fun setErrorStream(errStream: OutputStream) {
            errorStream = errStream
        }

        override fun setExitCallback(callback: ExitCallback) {
            exitCallback = callback
        }

        override fun start(channel: ChannelSession, env: Environment) {
            worker = thread(isDaemon = true, name = "mock-sshd-cmd") {
                val out = output ?: return@thread
                val inp = input ?: return@thread
                val err = errorStream
                try {
                    if (cmd.contains("acp --stdio")) {
                        runAcpLoop(inp, out)
                    } else if (cmd.contains("--server") && cmd.contains("detached-stall")) {
                        out.write("""{"event":"init","conversation_id":"det-stall-1"}""" .toByteArray(StandardCharsets.UTF_8))
                        out.write('\n'.code)
                        out.flush()
                        Thread.sleep(5_000)
                    } else if (cmd.contains("--server") && cmd.contains("detached-huge-stderr")) {
                        val chunk = ("E".repeat(1023) + "\n").toByteArray(StandardCharsets.UTF_8)
                        repeat(700) {
                            err?.write(chunk)
                        }
                        err?.flush()
                        out.write("""{"event":"init","conversation_id":"det-err-1"}""" .toByteArray(StandardCharsets.UTF_8))
                        out.write('\n'.code)
                        out.write("""{"event":"result","result":{"conversation_id":"det-err-1","response":"ok"}}""" .toByteArray(StandardCharsets.UTF_8))
                        out.write('\n'.code)
                        out.flush()
                    } else if (cmd.contains("--server") && cmd.contains("detached-hang-close")) {
                        out.write("""{"event":"init","conversation_id":"det-close-1"}""" .toByteArray(StandardCharsets.UTF_8))
                        out.write('\n'.code)
                        out.write("""{"event":"result","result":{"conversation_id":"det-close-1","response":"done"}}""" .toByteArray(StandardCharsets.UTF_8))
                        out.write('\n'.code)
                        out.flush()
                        out.close()
                        Thread.sleep(5_000)
                    } else if (cmd.contains("huge-stderr")) {
                        val chunk = ("X".repeat(1023) + "\n").toByteArray(StandardCharsets.UTF_8)
                        repeat(700) {
                            err?.write(chunk)
                        }
                        err?.flush()
                        out.write("ok\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("&& pwd")) {
                        out.write("/home/dev/projects/agynt\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("login --status")) {
                        val reply = "BIN:/usr/local/bin/agy\nVER:1.6.5\nAUTH:OK\n"
                        out.write(reply.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("git status --short") || cmd.contains("status --short")) {
                        val diff = " M src/Main.kt\n\ndiff --git a/src/Main.kt b/src/Main.kt\n+println(\"ok\")\n"
                        out.write(diff.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("rg --files")) {
                        val files = "src/Main.kt\nsrc/SshClientManager.kt\nREADME.md\n"
                        out.write(files.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("sleep-forever")) {
                        Thread.sleep(5_000)
                    } else if (cmd.contains("exit-code-7")) {
                        out.write("partial-output\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                        exitCallback?.onExit(7)
                        return@thread
                    } else if (cmd.contains("echo-ping")) {
                        out.write("pong\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                } catch (_: Throwable) {
                    exitCallback?.onExit(1)
                }
            }
        }

        private fun runAcpLoop(inp: InputStream, out: OutputStream) {
            val reader = BufferedReader(InputStreamReader(inp, StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(out, StandardCharsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val frame = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val id = frame["id"]
                val method = frame["method"]?.jsonPrimitive?.contentOrNull ?: continue
                val params = frame["params"] as? JsonObject

                when (method) {
                    "initialize" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            if (id != null) put("id", id)
                            put(
                                "result",
                                buildJsonObject {
                                    put("protocolVersion", 1)
                                    put("agentInfo", buildJsonObject { put("name", "agy-mock"); put("version", "1.6.5") })
                                },
                            )
                        }
                        writeFrame(writer, resp)
                    }
                    "session/new" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            if (id != null) put("id", id)
                            put(
                                "result",
                                buildJsonObject {
                                    put("sessionId", "remote-sess-42")
                                    put("configOptions", buildJsonArray {})
                                },
                            )
                        }
                        writeFrame(writer, resp)
                    }
                    "session/load" -> {
                        loadCalls.incrementAndGet()
                        val sid = params?.get("sessionId")?.jsonPrimitive?.contentOrNull ?: "remote-sess-42"
                        val replay = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("method", "session/update")
                            put(
                                "params",
                                buildJsonObject {
                                    put("sessionId", sid)
                                    put(
                                        "update",
                                        buildJsonObject {
                                            put("sessionUpdate", "agent_message_chunk")
                                            put("content", buildJsonObject { put("type", "text"); put("text", "Replayed remote turn") })
                                        },
                                    )
                                },
                            )
                        }
                        writeFrame(writer, replay)
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            if (id != null) put("id", id)
                            put("result", buildJsonObject { put("configOptions", buildJsonArray {}) })
                        }
                        writeFrame(writer, resp)
                    }
                    "session/prompt" -> {
                        val sid = params?.get("sessionId")?.jsonPrimitive?.contentOrNull ?: "remote-sess-42"
                        for (chunk in listOf("Hello ", "from remote agy!")) {
                            val note = buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("method", "session/update")
                                put(
                                    "params",
                                    buildJsonObject {
                                        put("sessionId", sid)
                                        put(
                                            "update",
                                            buildJsonObject {
                                                put("sessionUpdate", "agent_message_chunk")
                                                put("content", buildJsonObject { put("type", "text"); put("text", chunk) })
                                            },
                                        )
                                    },
                                )
                            }
                            writeFrame(writer, note)
                        }
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            if (id != null) put("id", id)
                            put("result", buildJsonObject { put("stopReason", "end_turn") })
                        }
                        writeFrame(writer, resp)
                    }
                    "session/close" -> {
                        val resp = buildJsonObject {
                            put("jsonrpc", "2.0")
                            if (id != null) put("id", id)
                            put("result", buildJsonObject {})
                        }
                        writeFrame(writer, resp)
                        return
                    }
                }
            }
        }

        private fun writeFrame(writer: BufferedWriter, frame: JsonObject) {
            writer.write(frame.toString())
            writer.write("\n")
            writer.flush()
        }

        override fun destroy(channel: ChannelSession) {
            worker?.interrupt()
        }
    }

    private fun parseOpenSshPublicKey(openSshLine: String): PublicKey {
        val parts = openSshLine.trim().split(Regex("\\s+"))
        val blob = Base64.getDecoder().decode(parts[1])
        return ByteArrayBuffer(blob).rawPublicKey
    }

    private fun hostRecord(port: Int, pinnedFp: String?, authType: String): RemoteHostRecord = RemoteHostRecord(
        hostId = "h1",
        label = "Test Host",
        hostname = "127.0.0.1",
        port = port,
        username = "dev",
        authType = authType,
        hostKeySha256 = pinnedFp,
        agyBinPath = "/usr/local/bin/agy",
        defaultWorkspace = "/",
        createdAt = "2026-12-29T00:00:00Z",
    )

    @Test
    fun enforcesStrictTofuPinningAndCompletesAcpRoundTripAndSftpListing() = runBlocking {
        val vault = SshKeyVault(File(tempFolder.root, "vault.json"), NoopCipher)
        val kp = vault.generateEd25519Keypair("agynt@test")
        val clientPubKey = parseOpenSshPublicKey(kp.publicKeyOpenSsh)

        val sftpRoot = tempFolder.newFolder("workspace")
        File(sftpRoot, "src").mkdirs()
        File(sftpRoot, "README.md").writeText("hello")

        val loadCalls = AtomicInteger(0)
        val (sshd, expectedFp) = startEmbeddedSshd(
            allowNoneAuth = false,
            acceptedClientKey = clientPubKey,
            sftpRoot = sftpRoot,
            loadCalls = loadCalls,
        )
        val client = SshClientManager()
        val keyAuth = SshAuthConfig.KeyAuth(kp.privateKeyPem)

        try {
            // 1. First-seen host key throws HostKeyUnverifiedException
            var unverified: HostKeyUnverifiedException? = null
            try {
                client.openSession(hostRecord(sshd.port, pinnedFp = null, RemoteHostRecord.AUTH_ED25519_GENERATED), keyAuth)
            } catch (e: HostKeyUnverifiedException) {
                unverified = e
            }
            assertEquals(expectedFp, unverified?.fingerprintSha256)

            // 2. Mismatched pinned fingerprint throws HostKeyMismatchException
            var mismatch: HostKeyMismatchException? = null
            try {
                client.openSession(hostRecord(sshd.port, pinnedFp = "SHA256:badfingerprint", RemoteHostRecord.AUTH_ED25519_GENERATED), keyAuth)
            } catch (e: HostKeyMismatchException) {
                mismatch = e
            }
            assertEquals(expectedFp, mismatch?.actualSha256)

            // 3. Pinned host passes 3-leg verifyHost probe
            val pinned = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_ED25519_GENERATED)
            val probe = client.verifyHost(pinned, keyAuth)
            assertTrue("Expected verifyHost to pass: $probe", probe.allOk)
            assertEquals("1.6.5", probe.agyVersion)
            assertEquals("1.6.5", probe.acpServerVersion)

            // 4. SshExecAcpTransport + AcpSessionController full round-trip
            val target = ExecutionTarget.RemoteSsh(pinned.hostId, "/workspace")
            val transport1 = SshExecAcpTransport(client, pinned, keyAuth, "/workspace")
            val controller1 = AcpSessionController(transport1, target)
            controller1.initialize(timeoutMs = 10_000L)
            val sid = controller1.newSession("/workspace", timeoutMs = 10_000L)
            assertEquals("remote-sess-42", sid)

            controller1.sendPrompt("Ping remote")
            val reply = controller1.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single()
            assertEquals("Hello from remote agy!", reply.text)
            controller1.disconnectPreservingView()

            // 5. Reconnect and resume via session/load
            val transport2 = SshExecAcpTransport(client, pinned, keyAuth, "/workspace")
            val controller2 = AcpSessionController(transport2, target)
            val resumedId = controller2.attachOrResume(sid, "/workspace", timeoutMs = 10_000L)
            assertEquals("remote-sess-42", resumedId)
            assertEquals(1, loadCalls.get())
            val replayed = controller2.state.value.items.filterIsInstance<TimelineItem.AssistantMessage>().single()
            assertEquals("Replayed remote turn", replayed.text)
            controller2.disconnectPreservingView()

            // 6. SFTP directory listing returns directories first
            val entries = client.listDirectory(pinned, keyAuth, "/")
            assertEquals(2, entries.size)
            assertEquals("src", entries[0].name)
            assertTrue(entries[0].isDirectory)
            assertEquals("README.md", entries[1].name)
            assertFalse(entries[1].isDirectory)
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun supportsTailscaleNoneAuthMode() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        try {
            val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
            val probe = client.verifyHost(host, SshAuthConfig.TailscaleSsh)
            assertTrue("Expected Tailscale none-auth probe to pass: $probe", probe.allOk)
            assertEquals(expectedFp, probe.hostKeySha256)
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun resolvesTildeWorkspacePathOnConnect() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        try {
            val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
            val transport = SshExecAcpTransport(client, host, SshAuthConfig.TailscaleSsh, "~/projects/agynt")
            transport.connect()
            assertEquals("/home/dev/projects/agynt", transport.resolvedWorkspacePath)
            transport.disconnect(graceful = true)
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun verifyHostEmitsIncrementalPerLegProgressAndFormatsErrorsInPlainEnglish() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        val snapshots = mutableListOf<us.snakepit.agynt.ssh.SshProbeProgress>()
        try {
            val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
            val probe = client.verifyHost(host, SshAuthConfig.TailscaleSsh) { progress ->
                snapshots += progress
            }
            assertTrue("Expected probe to pass: $probe", probe.allOk)
            assertTrue(
                "Expected incremental snapshots showing leg1 RUNNING -> leg2 RUNNING -> leg3 RUNNING -> all PASSED, got $snapshots",
                snapshots.any { it.leg1 == us.snakepit.agynt.ssh.ProbeLegState.RUNNING && it.leg2 == us.snakepit.agynt.ssh.ProbeLegState.PENDING } &&
                    snapshots.any { it.leg1 == us.snakepit.agynt.ssh.ProbeLegState.PASSED && it.leg2 == us.snakepit.agynt.ssh.ProbeLegState.RUNNING } &&
                    snapshots.any { it.leg2 == us.snakepit.agynt.ssh.ProbeLegState.PASSED && it.leg3 == us.snakepit.agynt.ssh.ProbeLegState.RUNNING } &&
                    snapshots.last().leg3 == us.snakepit.agynt.ssh.ProbeLegState.PASSED,
            )

            val authHint = SshClientManager.formatSshError(
                com.jcraft.jsch.JSchException("Auth fail"),
                host,
                SshAuthConfig.KeyAuth("pem"),
            )
            assertTrue(authHint.contains("authorized_keys"))
            assertFalse(authHint.contains("`"))

            val refusedHint = SshClientManager.formatSshError(
                java.net.ConnectException("Connection refused"),
                host,
                SshAuthConfig.TailscaleSsh,
            )
            assertTrue("Got: $refusedHint", refusedHint.contains("Connection refused") && refusedHint.contains("SSH server"))

            val dnsHint = SshClientManager.formatSshError(
                java.net.UnknownHostException("bad.host"),
                host,
                SshAuthConfig.TailscaleSsh,
            )
            assertTrue("Got: $dnsHint", dnsHint.contains("Could not find"))
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun pooledSessionReusesSingleHandshakeAndInvokesLazyAuthProviderOnce() = runBlocking {
        val vault = SshKeyVault(File(tempFolder.root, "vault_pool.json"), NoopCipher)
        val kp = vault.generateEd25519Keypair("agynt@pool")
        val clientPubKey = parseOpenSshPublicKey(kp.publicKeyOpenSsh)
        val sftpRoot = tempFolder.newFolder("pool_workspace")
        File(sftpRoot, "src").mkdirs()
        File(sftpRoot, "README.md").writeText("hello")

        val sessionCounter = AtomicInteger(0)
        val (sshd, expectedFp) = startEmbeddedSshd(
            allowNoneAuth = false,
            acceptedClientKey = clientPubKey,
            sftpRoot = sftpRoot,
            sessionCreatedCounter = sessionCounter,
        )
        var nowMs = 1_000L
        val client = SshClientManager(idleTtlMs = 120_000L, clockMs = { nowMs })
        val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_ED25519_GENERATED)
        val keyAuth = SshAuthConfig.KeyAuth(kp.privateKeyPem)
        val authCalls = AtomicInteger(0)
        val lazyAuth: suspend () -> SshAuthConfig? = {
            authCalls.incrementAndGet()
            keyAuth
        }

        try {
            // 5 sequential runOneShot and listDirectory calls against the same host
            val r1 = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, r1.exitCode)
            assertEquals("pong\n", r1.stdout)

            val d1 = client.listDirectory(host, lazyAuth, "/")
            assertEquals(2, d1.size)

            val r2 = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, r2.exitCode)

            val d2 = client.listDirectory(host, lazyAuth, "/")
            assertEquals(2, d2.size)

            val r3 = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, r3.exitCode)

            assertEquals("Expected exactly 1 SSH session for 5 sequential calls", 1, sessionCounter.get())
            assertEquals("Expected lazy authProvider to run exactly once", 1, authCalls.get())

            // Concurrent calls also share the same pooled session
            val concurrentResults = (1..4).map {
                async { client.runOneShot(host, lazyAuth, "echo-ping") }
            }.awaitAll()
            assertTrue(concurrentResults.all { it.exitCode == 0 && it.stdout == "pong\n" })
            assertEquals("Expected still 1 SSH session after concurrent calls", 1, sessionCounter.get())
            assertEquals("Expected still 1 authProvider call after concurrent calls", 1, authCalls.get())

            // Advancing clock past idle TTL evicts the session and triggers 1 new handshake
            nowMs += 120_001L
            val afterTtl = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, afterTtl.exitCode)
            assertEquals("Expected new session after idle TTL expiration", 2, sessionCounter.get())
            assertEquals("Expected authProvider to run on TTL reconnect", 2, authCalls.get())

            // invalidateHost evicts the host's pooled session
            client.invalidateHost(host.hostId)
            assertEquals(0, client.activePooledSessionCount())
            val afterInvalidate = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, afterInvalidate.exitCode)
            assertEquals("Expected new session after invalidateHost", 3, sessionCounter.get())
            assertEquals(3, authCalls.get())

            // closeAll disconnects all pooled sessions
            client.closeAll()
            assertEquals(0, client.activePooledSessionCount())
        } finally {
            client.closeAll()
            sshd.stop(true)
        }
    }

    @Test
    fun staleSessionRecoveryReconnectsOnceAndEnforcesStrictTofuOnHostKeyChange() = runBlocking {
        val sessionCounter = AtomicInteger(0)
        val (sshd, expectedFp) = startEmbeddedSshd(
            allowNoneAuth = true,
            sessionCreatedCounter = sessionCounter,
        )
        val port = sshd.port
        val client = SshClientManager()
        val host = hostRecord(port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
        val authCalls = AtomicInteger(0)
        val lazyAuth: suspend () -> SshAuthConfig? = {
            authCalls.incrementAndGet()
            SshAuthConfig.TailscaleSsh
        }

        var restartedSshd: SshServer? = null
        try {
            // 1. Warm up pooled session
            val first = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, first.exitCode)
            assertEquals("pong\n", first.stdout)
            assertEquals(1, sessionCounter.get())
            assertEquals(1, authCalls.get())

            // 2. Forcibly close server-side session(s)
            sshd.activeSessions.forEach { it.close(true) }
            Thread.sleep(80)

            // 3. Second call detects dead session, reconnects once, and succeeds
            val second = client.runOneShot(host, lazyAuth, "echo-ping")
            assertEquals(0, second.exitCode)
            assertEquals("pong\n", second.stdout)
            assertEquals("Expected exactly 1 reconnect after forced server close", 2, sessionCounter.get())
            assertEquals("Expected lazy authProvider to run on reconnect", 2, authCalls.get())

            // 4. Stop server and restart on the SAME port with a brand-new host key
            sshd.stop(true)
            val (newSshd, newFp) = startEmbeddedSshd(
                allowNoneAuth = true,
                fixedPort = port,
            )
            restartedSshd = newSshd
            assertFalse("Expected new server to have a distinct host key fingerprint", newFp == expectedFp)

            // 5. Next call must detect stale session, attempt reconnect, and reject mismatched key
            var mismatch: HostKeyMismatchException? = null
            try {
                client.runOneShot(host, lazyAuth, "echo-ping")
            } catch (e: HostKeyMismatchException) {
                mismatch = e
            }
            assertEquals(expectedFp, mismatch?.expectedSha256)
            assertEquals(newFp, mismatch?.actualSha256)
        } finally {
            client.closeAll()
            runCatching { sshd.stop(true) }
            runCatching { restartedSshd?.stop(true) }
        }
    }

    @Test
    fun execOnSessionUsesBlockingReadUnder25msFloorAndPreservesExitCodeAndTimeout() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
        val (session, _) = client.openSession(host, SshAuthConfig.TailscaleSsh)
        try {
            // Warm up channel execution
            val warm = client.execOnSession(session, "echo-ping", timeoutMs = 5_000L)
            assertEquals(0, warm.exitCode)
            assertEquals("pong\n", warm.stdout)
            assertFalse(warm.timedOut)

            // Measure 5 fast commands and assert completion well under the prior 25 ms polling floor
            val durationsMs = (1..5).map {
                val startNs = System.nanoTime()
                val res = client.execOnSession(session, "echo-ping", timeoutMs = 5_000L)
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                assertEquals(0, res.exitCode)
                assertEquals("pong\n", res.stdout)
                assertFalse(res.timedOut)
                elapsedMs
            }.sorted()
            val medianMs = durationsMs[durationsMs.size / 2]
            println("[BlockingReadBenchmark] durationsMs=$durationsMs medianMs=$medianMs")
            assertTrue(
                "Expected median fast execOnSession latency well under 25 ms polling floor, got ${medianMs}ms ($durationsMs)",
                medianMs < 15.0,
            )

            // Non-zero exit code equivalence
            val nonZero = client.execOnSession(session, "exit-code-7", timeoutMs = 5_000L)
            assertEquals(7, nonZero.exitCode)
            assertEquals("partial-output\n", nonZero.stdout)
            assertFalse(nonZero.timedOut)

            // Timeout enforcement disconnects channel and returns timedOut=true, exitCode=-1
            val timedOut = client.execOnSession(session, "sleep-forever", timeoutMs = 80L)
            assertTrue("Expected timedOut=true for slow command", timedOut.timedOut)
            assertEquals(-1, timedOut.exitCode)
        } finally {
            runCatching { session.disconnect() }
            sshd.stop(true)
        }
    }

    @Test
    fun benchmarkTenConsecutiveHelperOperationsConfirmsO1HandshakesAndLatencyReduction() = runBlocking {
        val vault = SshKeyVault(File(tempFolder.root, "vault_bench.json"), NoopCipher)
        val kp = vault.generateEd25519Keypair("agynt@bench")
        val clientPubKey = parseOpenSshPublicKey(kp.publicKeyOpenSsh)
        vault.storeKey("ssh_h1", kp.privateKeyPem, publicKeyOpenSsh = kp.publicKeyOpenSsh)

        val sftpRoot = tempFolder.newFolder("bench_workspace")
        File(sftpRoot, "src").mkdirs()
        File(sftpRoot, "README.md").writeText("benchmark")

        val sessionCounter = AtomicInteger(0)
        val (sshd, expectedFp) = startEmbeddedSshd(
            allowNoneAuth = false,
            acceptedClientKey = clientPubKey,
            sftpRoot = sftpRoot,
            sessionCreatedCounter = sessionCounter,
        )
        val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_ED25519_GENERATED)
            .copy(vaultKeyRef = "ssh_h1")

        val vaultLoads = AtomicInteger(0)
        vault.onVaultAccess = { vaultLoads.incrementAndGet() }

        suspend fun loadAuthFromVault(): SshAuthConfig {
            val cred = vault.loadKey(host.vaultKeyRef!!)!!
            return SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
        }

        try {
            // BEFORE: 10 consecutive helper operations with unpooled sessions + per-op vault decrypt
            sessionCounter.set(0)
            vaultLoads.set(0)
            val beforeStartNs = System.nanoTime()
            for (i in 0 until 10) {
                val unpooledClient = SshClientManager()
                try {
                    val auth = loadAuthFromVault()
                    when (i % 3) {
                        0 -> assertEquals(2, unpooledClient.listDirectory(host, auth, "/").size)
                        1 -> assertTrue(unpooledClient.fetchGitDiff(host, auth, "/").contains("src/Main.kt"))
                        else -> assertEquals(3, unpooledClient.listWorkspaceFiles(host, auth, "/").size)
                    }
                } finally {
                    unpooledClient.closeAll()
                }
            }
            val beforeMs = (System.nanoTime() - beforeStartNs) / 1_000_000.0
            val beforeHandshakes = sessionCounter.get()
            val beforeVaultLoads = vaultLoads.get()

            // AFTER: 10 consecutive identical helper operations with pooled SshClientManager + lazy authProvider
            sessionCounter.set(0)
            vaultLoads.set(0)
            val pooledClient = SshClientManager()
            val afterStartNs = System.nanoTime()
            try {
                for (i in 0 until 10) {
                    when (i % 3) {
                        0 -> assertEquals(2, pooledClient.listDirectory(host, ::loadAuthFromVault, "/").size)
                        1 -> assertTrue(pooledClient.fetchGitDiff(host, ::loadAuthFromVault, "/").contains("src/Main.kt"))
                        else -> assertEquals(3, pooledClient.listWorkspaceFiles(host, ::loadAuthFromVault, "/").size)
                    }
                }
            } finally {
                pooledClient.closeAll()
            }
            val afterMs = (System.nanoTime() - afterStartNs) / 1_000_000.0
            val afterHandshakes = sessionCounter.get()
            val afterVaultLoads = vaultLoads.get()

            println(
                "[SshPoolBenchmark] 10 helper ops: " +
                    "BEFORE(handshakes=$beforeHandshakes, vaultLoads=$beforeVaultLoads, elapsedMs=${"%.2f".format(beforeMs)}) vs " +
                    "AFTER(handshakes=$afterHandshakes, vaultLoads=$afterVaultLoads, elapsedMs=${"%.2f".format(afterMs)}) " +
                    "speedup=${"%.2f".format(beforeMs / afterMs.coerceAtLeast(0.01))}x",
            )

            assertEquals("Before baseline should run 10 SSH handshakes", 10, beforeHandshakes)
            assertEquals("Before baseline should run 10 SshKeyVault.loadKey calls", 10, beforeVaultLoads)
            assertEquals("Pooled client should run 1 SSH handshake", 1, afterHandshakes)
            assertEquals("Pooled client should run 1 SshKeyVault.loadKey call", 1, afterVaultLoads)
            assertTrue(
                "Expected pooled execution (${afterMs}ms) to be faster than unpooled baseline (${beforeMs}ms)",
                afterMs < beforeMs,
            )
        } finally {
            vault.onVaultAccess = null
            sshd.stop(true)
        }
    }

    @Test
    fun disconnectCancelsInternalTransportScopeAndReconnectCreatesFreshScope() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        try {
            val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
            val transport = SshExecAcpTransport(client, host, SshAuthConfig.TailscaleSsh, "/")
            assertFalse(transport.hasActiveScopeForTesting())

            transport.connect()
            assertTrue("Expected active internal scope after connect()", transport.hasActiveScopeForTesting())

            transport.disconnect(graceful = true)
            assertFalse("Expected internal scope to be cancelled after disconnect()", transport.hasActiveScopeForTesting())
            assertTrue(transport.state.value is us.snakepit.agynt.acp.TransportState.Disconnected)

            // Reconnecting the same transport instance creates a fresh active scope.
            transport.connect()
            assertTrue("Expected fresh active internal scope on reconnect", transport.hasActiveScopeForTesting())
            assertTrue(transport.state.value is us.snakepit.agynt.acp.TransportState.Connected)

            transport.disconnect(graceful = true)
            assertFalse(transport.hasActiveScopeForTesting())
        } finally {
            client.closeAll()
            sshd.stop(true)
        }
    }

    @Test
    fun execOnSessionAndDetachedTurnCapVerboseStderrAtBoundedLimit() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
        val (session, _) = client.openSession(host, SshAuthConfig.TailscaleSsh)
        try {
            val execRes = client.execOnSession(session, "huge-stderr", timeoutMs = 5_000L)
            assertEquals(0, execRes.exitCode)
            assertEquals("ok\n", execRes.stdout)
            assertTrue(
                "Expected stderr to be capped near MAX_EXEC_STDERR_BYTES, got ${execRes.stderr.length}",
                execRes.stderr.length <= SshClientManager.MAX_EXEC_STDERR_BYTES + 128,
            )
            assertTrue(execRes.stderr.contains("[stderr truncated at"))

            val chunks = mutableListOf<String>()
            val detachedRes = client.runDetachedServerTurn(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = "/workspace",
                acpSessionId = null,
                prompt = "detached-huge-stderr",
                onTextDelta = { chunks += it },
                onSessionId = {},
            )
            assertEquals(0, detachedRes.exitCode)
            assertEquals(listOf("ok"), chunks)
            assertTrue(
                "Expected detached stderr to be capped near MAX_EXEC_STDERR_BYTES, got ${detachedRes.stderr.length}",
                detachedRes.stderr.length <= SshClientManager.MAX_EXEC_STDERR_BYTES + 128,
            )
            assertTrue(detachedRes.stderr.contains("[stderr truncated at"))
        } finally {
            runCatching { session.disconnect() }
            client.closeAll()
            sshd.stop(true)
        }
    }

    @Test
    fun runDetachedServerTurnEnforcesReadTimeoutCooperativeCancelAndBoundedCloseWait() = runBlocking {
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true)
        val client = SshClientManager()
        val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
        try {
            // 1. Read inactivity timeout returns timedOut=true promptly instead of blocking 5s
            val seenIds = mutableListOf<String>()
            val timeoutStartNs = System.nanoTime()
            val timedOutRes = client.runDetachedServerTurn(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = "/workspace",
                acpSessionId = null,
                prompt = "detached-stall",
                onTextDelta = {},
                onSessionId = { seenIds += it },
                readTimeoutMs = 120L,
            )
            val timeoutElapsedMs = (System.nanoTime() - timeoutStartNs) / 1_000_000L
            assertEquals(listOf("det-stall-1"), seenIds)
            assertTrue("Expected timedOut=true", timedOutRes.timedOut)
            assertEquals(-1, timedOutRes.exitCode)
            assertTrue("Expected prompt timeout (<1500ms), got ${timeoutElapsedMs}ms", timeoutElapsedMs < 1_500L)

            // 2. Cooperative coroutine cancellation interrupts blocking readLine immediately
            val cancelStarted = java.util.concurrent.CountDownLatch(1)
            val cancelJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                client.runDetachedServerTurn(
                    host = host,
                    auth = SshAuthConfig.TailscaleSsh,
                    workspacePath = "/workspace",
                    acpSessionId = null,
                    prompt = "detached-stall",
                    onTextDelta = {},
                    onSessionId = { cancelStarted.countDown() },
                    readTimeoutMs = 10_000L,
                )
            }
            assertTrue(cancelStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
            val cancelStartNs = System.nanoTime()
            cancelJob.cancel()
            val cancelCaught = runCatching { cancelJob.await() }.exceptionOrNull()
            val cancelElapsedMs = (System.nanoTime() - cancelStartNs) / 1_000_000L
            assertTrue("Expected CancellationException, got $cancelCaught", cancelCaught is kotlinx.coroutines.CancellationException)
            assertTrue("Expected fast cancel (<1500ms), got ${cancelElapsedMs}ms", cancelElapsedMs < 1_500L)

            // 3. Bounded close wait when stdout hits EOF (unit test on awaitChannelClose) + post-result hang
            var disconnectedOnCloseWait = false
            val closeWaitStartNs = System.nanoTime()
            SshClientManager.awaitChannelClose(
                isClosed = { false },
                disconnect = { disconnectedOnCloseWait = true },
                timeoutMs = 80L,
            )
            val closeWaitElapsedMs = (System.nanoTime() - closeWaitStartNs) / 1_000_000L
            assertTrue("Expected awaitChannelClose to disconnect stuck channel", disconnectedOnCloseWait)
            assertTrue("Expected bounded awaitChannelClose (<1000ms), got ${closeWaitElapsedMs}ms", closeWaitElapsedMs < 1_000L)

            val closeStartNs = System.nanoTime()
            val closeChunks = mutableListOf<String>()
            val closeRes = client.runDetachedServerTurn(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = "/workspace",
                acpSessionId = null,
                prompt = "detached-hang-close",
                onTextDelta = { closeChunks += it },
                onSessionId = {},
                readTimeoutMs = 150L,
                closeWaitTimeoutMs = 80L,
            )
            val closeElapsedMs = (System.nanoTime() - closeStartNs) / 1_000_000L
            assertEquals(listOf("done"), closeChunks)
            assertTrue(closeRes.timedOut)
            assertTrue("Expected bounded hang exit (<1500ms), got ${closeElapsedMs}ms", closeElapsedMs < 1_500L)
        } finally {
            client.closeAll()
            sshd.stop(true)
        }
    }

    @Test
    fun reconnectBackoffUsesFiveProgressiveTriesAndCleansUpAfterEachFailure() = runBlocking {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L), SshExecAcpTransport.RECONNECT_BACKOFF_DELAYS_MS)

        val observedDelays = mutableListOf<Long>()
        var attempts = 0
        var cleanups = 0

        val exhausted = SshExecAcpTransport.runReconnectWithBackoff(
            delayFn = { observedDelays += it },
            onCleanupFailedAttempt = { cleanups++ },
        ) {
            attempts++
            throw java.io.IOException("attempt $attempts failed")
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L), observedDelays)
        assertEquals(5, attempts)
        assertEquals(5, cleanups)
        assertTrue(exhausted is SshExecAcpTransport.ReconnectOutcome.Exhausted)
        assertEquals(
            "attempt 5 failed",
            (exhausted as SshExecAcpTransport.ReconnectOutcome.Exhausted).lastError?.message,
        )

        // Succeeds on 3rd attempt and stops retrying
        observedDelays.clear()
        attempts = 0
        cleanups = 0
        val reconnected = SshExecAcpTransport.runReconnectWithBackoff(
            delayFn = { observedDelays += it },
            onCleanupFailedAttempt = { cleanups++ },
        ) {
            attempts++
            if (attempts < 3) throw java.io.IOException("transient $attempts")
        }
        assertEquals(SshExecAcpTransport.ReconnectOutcome.Reconnected, reconnected)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), observedDelays)
        assertEquals(3, attempts)
        assertEquals(2, cleanups)
    }

    @Test
    fun listDirectoryReturnsCanonicalResolvedPathAndComputesParentFromHome() = runBlocking {
        val sftpDir = tempFolder.newFolder("sftp_home_test")
        File(sftpDir, "src").mkdirs()
        File(sftpDir, "README.md").writeText("# Agynt")
        val (sshd, expectedFp) = startEmbeddedSshd(allowNoneAuth = true, sftpRoot = sftpDir)
        val client = SshClientManager()
        try {
            val host = hostRecord(sshd.port, pinnedFp = expectedFp, RemoteHostRecord.AUTH_TAILSCALE_SSH)
            val homeListing = client.listDirectory(host, SshAuthConfig.TailscaleSsh, "~")
            assertTrue("Expected resolvedPath to start with '/': ${homeListing.resolvedPath}", homeListing.resolvedPath.startsWith("/"))
            assertFalse("Expected resolvedPath not to remain '~'", homeListing.resolvedPath == "~")
            assertEquals(2, homeListing.entries.size)

            val subListing = client.listDirectory(host, SshAuthConfig.TailscaleSsh, "~/src")
            assertTrue("Expected resolvedPath to end with '/src': ${subListing.resolvedPath}", subListing.resolvedPath.endsWith("/src"))
            assertEquals(homeListing.resolvedPath, us.snakepit.agynt.ui.computeRemoteParentPath(subListing.resolvedPath))

            // Verify computeRemoteParentPath handles canonical paths and root cleanly
            assertEquals("/home", us.snakepit.agynt.ui.computeRemoteParentPath("/home/alice"))
            assertEquals("/home", us.snakepit.agynt.ui.computeRemoteParentPath("/home/alice/"))
            assertEquals("/", us.snakepit.agynt.ui.computeRemoteParentPath("/home"))
            assertEquals("/", us.snakepit.agynt.ui.computeRemoteParentPath("/"))
        } finally {
            client.closeAll()
            sshd.stop(true)
        }
    }
}
