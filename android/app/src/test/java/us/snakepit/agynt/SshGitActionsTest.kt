package us.snakepit.agynt

import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.UserAuthNoneFactory
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshGitCommandBuilder
import us.snakepit.agynt.ui.DiffParser
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections

class SshGitActionsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingCommand(
        private val cmd: String,
        private val recorded: MutableList<String>,
        private val responseProvider: (String) -> Pair<Int, String>,
    ) : Command {
        private var output: OutputStream? = null
        private var err: OutputStream? = null
        private var exitCallback: ExitCallback? = null

        override fun setInputStream(inStream: InputStream) = Unit
        override fun setOutputStream(out: OutputStream) {
            output = out
        }

        override fun setErrorStream(errStream: OutputStream) {
            err = errStream
        }

        override fun setExitCallback(callback: ExitCallback) {
            exitCallback = callback
        }

        override fun start(channel: ChannelSession, env: Environment) {
            recorded.add(cmd)
            val (code, body) = responseProvider(cmd)
            if (code == 0) {
                output?.write(body.toByteArray(StandardCharsets.UTF_8))
                output?.flush()
            } else {
                err?.write(body.toByteArray(StandardCharsets.UTF_8))
                err?.flush()
            }
            exitCallback?.onExit(code)
        }

        override fun destroy(channel: ChannelSession) = Unit
    }

    @Test
    fun fetchGitDiffAndStageUnstageRevertExecuteEscapedCommandsOverSsh() = runBlocking {
        SshCryptoInit.ensureBouncyCastle()
        val recorded = Collections.synchronizedList(mutableListOf<String>())
        val hostKeyFile = File(tempFolder.root, "hostkey_git.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }

        val structuredSample = buildString {
            appendLine(SshGitCommandBuilder.STATUS_MARKER)
            appendLine(" M ui/DiffViewer.kt")
            appendLine("M  ssh/SshClientManager.kt")
            appendLine("?? scratch.txt")
            appendLine(SshGitCommandBuilder.UNSTAGED_MARKER)
            appendLine("diff --git a/ui/DiffViewer.kt b/ui/DiffViewer.kt")
            appendLine("@@ -1,1 +1,2 @@")
            appendLine(" a")
            appendLine("+b")
            appendLine(SshGitCommandBuilder.STAGED_MARKER)
            appendLine("diff --git a/ssh/SshClientManager.kt b/ssh/SshClientManager.kt")
            appendLine("@@ -10,1 +10,2 @@")
            appendLine(" x")
            appendLine("+y")
            appendLine(SshGitCommandBuilder.UNTRACKED_MARKER)
            appendLine("${SshGitCommandBuilder.UNTRACKED_FILE_PREFIX}scratch.txt${SshGitCommandBuilder.MARKER_SUFFIX}")
            appendLine("hello")
            appendLine("")
            appendLine(SshGitCommandBuilder.UNTRACKED_END_MARKER)
        }

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            setKeyPairProvider(keyProvider)
            userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            commandFactory = CommandFactory { _, cmd ->
                RecordingCommand(cmd, recorded) { c ->
                    if (c.contains("git diff --cached")) {
                        0 to structuredSample
                    } else {
                        0 to ""
                    }
                }
            }
        }
        sshd.start()
        try {
            val serverKey = keyProvider.loadKeys(null).first().public
            val buf = ByteArrayBuffer()
            buf.putRawPublicKey(serverKey)
            val fp = SshKeyVault.computeSha256Fingerprint(buf.compactData)

            val host = RemoteHostRecord(
                hostId = "h1",
                label = "workstation",
                hostname = "127.0.0.1",
                port = sshd.port,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                hostKeySha256 = fp,
                createdAt = "2026-12-29T00:00:00Z",
            )
            val client = SshClientManager()

            val diffOutput = client.fetchGitDiff(host, SshAuthConfig.TailscaleSsh, "~/repo")
            val parsed = DiffParser.parseWorkspace(diffOutput)
            assertEquals(1, parsed.unstaged.size)
            assertEquals(1, parsed.staged.size)
            assertEquals(1, parsed.untracked.size)

            client.stageFile(host, SshAuthConfig.TailscaleSsh, "~/repo", "ui/DiffViewer.kt")
            client.unstageFile(host, SshAuthConfig.TailscaleSsh, "~/repo", "ssh/SshClientManager.kt")
            client.revertFile(host, SshAuthConfig.TailscaleSsh, "~/repo", "ui/DiffViewer.kt")

            assertEquals(4, recorded.size)
            assertTrue(recorded[0].contains("git diff --cached --no-color"))
            assertTrue(recorded[1].contains("git add -- 'ui/DiffViewer.kt'"))
            assertTrue(recorded[2].contains("git restore --staged -- 'ssh/SshClientManager.kt'"))
            assertTrue(recorded[3].contains("git restore --worktree -- 'ui/DiffViewer.kt'"))
            assertTrue(recorded[3].contains("git checkout -- 'ui/DiffViewer.kt'"))
        } finally {
            sshd.stop()
        }
    }
}
