package us.snakepit.agynt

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
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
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
    ): Pair<SshServer, String> {
        SshCryptoInit.ensureBouncyCastle()
        val hostKeyFile = File(tempFolder.root, "hostkey_${System.nanoTime()}.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            setKeyPairProvider(keyProvider)
            if (allowNoneAuth) {
                userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            } else {
                publickeyAuthenticator = PublickeyAuthenticator { _, key, _ ->
                    acceptedClientKey != null && KeyUtils.compareKeys(key, acceptedClientKey)
                }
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
        private var exitCallback: ExitCallback? = null
        private var worker: Thread? = null

        override fun setInputStream(inStream: InputStream) {
            input = inStream
        }

        override fun setOutputStream(outStream: OutputStream) {
            output = outStream
        }

        override fun setErrorStream(errStream: OutputStream) = Unit

        override fun setExitCallback(callback: ExitCallback) {
            exitCallback = callback
        }

        override fun start(channel: ChannelSession, env: Environment) {
            worker = thread(isDaemon = true, name = "mock-sshd-cmd") {
                val out = output ?: return@thread
                val inp = input ?: return@thread
                try {
                    if (cmd.contains("acp --stdio")) {
                        runAcpLoop(inp, out)
                    } else if (cmd.contains("&& pwd")) {
                        out.write("/home/dev/projects/agynt\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } else if (cmd.contains("login --status")) {
                        val reply = "BIN:/usr/local/bin/agy\nVER:1.6.5\nAUTH:OK\n"
                        out.write(reply.toByteArray(StandardCharsets.UTF_8))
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
}
