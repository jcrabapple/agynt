package us.snakepit.agynt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.session.Session as MinaSession
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.UserAuthNoneFactory
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.ssh.RemoteWorkspaceFileCache
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RemoteFilesFilteringTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun startMockFileListSshd(
        remoteListCalls: AtomicInteger,
        sessionCounter: AtomicInteger,
        responseDelayMs: Long = 0L,
    ): Pair<SshServer, String> {
        SshCryptoInit.ensureBouncyCastle()
        val hostKeyFile = File(tempFolder.root, "vm_hostkey_${System.nanoTime()}.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }
        val filesPayload = listOf(
            "README.md",
            "src/Main.kt",
            "src/SshClientManager.kt",
            "src/SshExecAcpTransport.kt",
            "src/ui/AgyntViewModel.kt",
            "src/ui/ChatConsoleScreen.kt",
        ).joinToString("\n") + "\n"

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            CoreModuleProperties.TCP_NODELAY.set(this, true)
            setKeyPairProvider(keyProvider)
            userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            addSessionListener(
                object : SessionListener {
                    override fun sessionCreated(session: MinaSession) {
                        sessionCounter.incrementAndGet()
                    }
                },
            )
            commandFactory = CommandFactory { _, cmd ->
                object : Command {
                    private var out: OutputStream? = null
                    private var exitCb: ExitCallback? = null
                    override fun setInputStream(inStream: InputStream) = Unit
                    override fun setOutputStream(outStream: OutputStream) { out = outStream }
                    override fun setErrorStream(errStream: OutputStream) = Unit
                    override fun setExitCallback(callback: ExitCallback) { exitCb = callback }
                    override fun start(channel: ChannelSession, env: Environment) {
                        thread(isDaemon = true) {
                            try {
                                if (responseDelayMs > 0L) Thread.sleep(responseDelayMs)
                                if (cmd.contains("rg --files")) {
                                    remoteListCalls.incrementAndGet()
                                    out?.write(filesPayload.toByteArray(StandardCharsets.UTF_8))
                                    out?.flush()
                                }
                                exitCb?.onExit(0)
                            } catch (_: Throwable) {
                                exitCb?.onExit(1)
                            }
                        }
                    }
                    override fun destroy(channel: ChannelSession) = Unit
                }
            }
        }
        sshd.start()
        val serverKey = keyProvider.loadKeys(null).first().public
        val buf = ByteArrayBuffer()
        buf.putRawPublicKey(serverKey)
        val fp = SshKeyVault.computeSha256Fingerprint(buf.compactData)
        return sshd to fp
    }

    @Test
    fun fetchRemoteFilesExecutesOneRemoteFetchAcrossTenKeystrokesWithoutOutOfOrderOverwrites() = runBlocking {
        val remoteListCalls = AtomicInteger(0)
        val sessionCounter = AtomicInteger(0)
        val authLoads = AtomicInteger(0)
        val (sshd, fp) = startMockFileListSshd(
            remoteListCalls = remoteListCalls,
            sessionCounter = sessionCounter,
            responseDelayMs = 40L,
        )
        val client = SshClientManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val latestFiles = AtomicReference<List<String>>(emptyList())
        val isLoading = AtomicBoolean(false)
        val lastError = AtomicReference<Throwable?>(null)

        val host = RemoteHostRecord(
            hostId = "host_filter_test",
            label = "Filter Host",
            hostname = "127.0.0.1",
            port = sshd.port,
            username = "dev",
            authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
            hostKeySha256 = fp,
            agyBinPath = "/usr/local/bin/agy",
            defaultWorkspace = "/workspace",
            createdAt = "2026-12-29T00:00:00Z",
        )

        val cacheController = RemoteWorkspaceFileCache(
            scope = scope,
            fetchAllFiles = { _, workspace ->
                client.listWorkspaceFiles(
                    host = host,
                    authProvider = {
                        authLoads.incrementAndGet()
                        SshAuthConfig.TailscaleSsh
                    },
                    workspacePath = workspace,
                    query = "",
                    maxResults = 400,
                )
            },
            onState = { files, loading, error ->
                isLoading.set(loading)
                lastError.set(error)
                if (!loading) {
                    latestFiles.set(files)
                }
            },
        )

        try {
            // Sheet opens with empty query, then user types 10 progressive keystrokes while initial fetch is in flight
            cacheController.query(host.hostId, "/workspace", "")
            val keystrokes = listOf(
                "s",
                "sr",
                "src",
                "src/",
                "src/s",
                "src/ss",
                "src/ssh",
                "src/sshc",
                "src/sshcl",
                "src/sshcli",
            )
            for (q in keystrokes) {
                cacheController.query(host.hostId, "/workspace", q)
            }

            // Wait for the single in-flight fetch to complete and apply the latest query
            val deadline = System.currentTimeMillis() + 5_000L
            while ((isLoading.get() || latestFiles.get().isEmpty()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }

            assertNull(lastError.get())
            assertFalse(isLoading.get())
            assertEquals("Expected exactly 1 remote SSH file listing across 10 keystrokes", 1, remoteListCalls.get())
            assertEquals("Expected exactly 1 SSH session handshake", 1, sessionCounter.get())
            assertEquals("Expected exactly 1 lazy authProvider call", 1, authLoads.get())
            assertEquals(
                "Expected latest query filter applied without out-of-order overwrite",
                listOf("src/SshClientManager.kt"),
                latestFiles.get(),
            )

            // Subsequent local filter queries run synchronously with zero additional remote calls
            cacheController.query(host.hostId, "/workspace", "viewmodel")
            assertEquals(listOf("src/ui/AgyntViewModel.kt"), latestFiles.get())
            cacheController.query(host.hostId, "/workspace", "")
            assertEquals(6, latestFiles.get().size)
            assertEquals("Expected still 1 remote fetch after local filtering", 1, remoteListCalls.get())
            assertEquals("Expected still 1 SSH handshake", 1, sessionCounter.get())

            // Host invalidation clears both the file cache and pooled SSH session
            cacheController.invalidateHost(host.hostId)
            client.invalidateHost(host.hostId)
            assertEquals(0, client.activePooledSessionCount())
        } finally {
            cacheController.cancel()
            scope.cancel()
            client.closeAll()
            sshd.stop(true)
        }
    }

    @Test
    fun forceRefreshFetchesAgainAndRetryRecoversFromError() = runBlocking {
        val fetchCount = AtomicInteger(0)
        val shouldFail = AtomicBoolean(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val latestFiles = AtomicReference<List<String>>(emptyList())
        val isLoading = AtomicBoolean(false)
        val lastError = AtomicReference<Throwable?>(null)

        val cacheController = RemoteWorkspaceFileCache(
            scope = scope,
            fetchAllFiles = { _, _ ->
                fetchCount.incrementAndGet()
                if (shouldFail.get()) {
                    throw IllegalStateException("SSH timed out")
                }
                listOf("README.md", "src/App.kt")
            },
            onState = { files, loading, error ->
                isLoading.set(loading)
                lastError.set(error)
                if (!loading) {
                    latestFiles.set(files)
                }
            },
        )

        try {
            // 1. Initial fetch fails and surfaces error
            cacheController.query("host1", "/workspace", "")
            val failDeadline = System.currentTimeMillis() + 3_000L
            while ((isLoading.get() || lastError.get() == null) && System.currentTimeMillis() < failDeadline) {
                Thread.sleep(10)
            }
            assertEquals("SSH timed out", lastError.get()?.message)
            assertEquals(1, fetchCount.get())

            // 2. Retry succeeds and populates cache
            shouldFail.set(false)
            cacheController.query("host1", "/workspace", "app", forceRefresh = true)
            val okDeadline = System.currentTimeMillis() + 3_000L
            while ((isLoading.get() || latestFiles.get().isEmpty()) && System.currentTimeMillis() < okDeadline) {
                Thread.sleep(10)
            }
            assertNull(lastError.get())
            assertEquals(listOf("src/App.kt"), latestFiles.get())
            assertEquals(2, fetchCount.get())

            // 3. Explicit manual refresh forces a fresh remote fetch
            cacheController.query("host1", "/workspace", "", forceRefresh = true)
            val refreshDeadline = System.currentTimeMillis() + 3_000L
            while ((isLoading.get() || fetchCount.get() < 3) && System.currentTimeMillis() < refreshDeadline) {
                Thread.sleep(10)
            }
            assertEquals(3, fetchCount.get())
            assertEquals(listOf("README.md", "src/App.kt"), latestFiles.get())
        } finally {
            cacheController.cancel()
            scope.cancel()
        }
    }
}
