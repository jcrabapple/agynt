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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.security.SshCryptoInit
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.ssh.RemoteGitChangeType
import us.snakepit.agynt.ssh.RemoteGitFileEntry
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

class SshShadowGitCheckpointTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class LocalShellSshCommand(
        private val cmd: String,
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
            Thread {
                try {
                    val process = ProcessBuilder("sh", "-c", cmd).start()
                    val stdoutBytes = process.inputStream.readBytes()
                    val stderrBytes = process.errorStream.readBytes()
                    val exitCode = process.waitFor()
                    if (stdoutBytes.isNotEmpty()) {
                        output?.write(stdoutBytes)
                        output?.flush()
                    }
                    if (stderrBytes.isNotEmpty()) {
                        err?.write(stderrBytes)
                        err?.flush()
                    }
                    exitCallback?.onExit(exitCode)
                } catch (t: Throwable) {
                    err?.write((t.message ?: t.toString()).toByteArray(StandardCharsets.UTF_8))
                    err?.flush()
                    exitCallback?.onExit(1)
                }
            }.start()
        }

        override fun destroy(channel: ChannelSession) = Unit
    }

    private fun runGit(repoDir: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("git") + args.toList())
            .directory(repoDir)
            .redirectErrorStream(true)
            .start()
        val out = process.inputStream.readBytes().toString(StandardCharsets.UTF_8)
        val code = process.waitFor()
        assertEquals("git ${args.joinToString(" ")} failed: $out", 0, code)
        return out.trim()
    }

    private fun initGitRepo(name: String = "repo"): File {
        val repoDir = tempFolder.newFolder(name)
        runGit(repoDir, "init")
        runGit(repoDir, "config", "user.email", "test@agynt.local")
        runGit(repoDir, "config", "user.name", "Agynt Test")
        File(repoDir, ".gitignore").writeText("ignored.log\n")
        File(repoDir, "src").mkdirs()
        File(repoDir, "src/app.kt").writeText("fun main() = println(\"v1\")\n")
        File(repoDir, "src/config.kt").writeText("const val PORT = 8080\n")
        File(repoDir, "src/legacy.kt").writeText("fun old() = 1\n")
        runGit(repoDir, "add", "-A")
        runGit(repoDir, "commit", "-m", "initial")
        return repoDir
    }

    private fun <T> withEmbeddedSshd(block: suspend (SshClientManager, RemoteHostRecord) -> T): T = runBlocking {
        SshCryptoInit.ensureBouncyCastle()
        val hostKeyFile = File(tempFolder.root, "hostkey_shadow_${System.nanoTime()}.ser").toPath()
        val keyProvider = SimpleGeneratorHostKeyProvider(hostKeyFile).apply {
            algorithm = "RSA"
            keySize = 2048
        }
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            setKeyPairProvider(keyProvider)
            userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            commandFactory = CommandFactory { _, cmd -> LocalShellSshCommand(cmd) }
        }
        sshd.start()
        val client = SshClientManager()
        try {
            val serverKey = keyProvider.loadKeys(null).first().public
            val buf = ByteArrayBuffer()
            buf.putRawPublicKey(serverKey)
            val fp = SshKeyVault.computeSha256Fingerprint(buf.compactData)
            val host = RemoteHostRecord(
                hostId = "host-1",
                label = "prod-api-01",
                hostname = "127.0.0.1",
                port = sshd.port,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                hostKeySha256 = fp,
                createdAt = "2026-12-29T00:00:00Z",
            )
            block(client, host)
        } finally {
            client.closeAll()
            sshd.stop()
        }
    }

    @Test
    fun shadowSnapshotCapturesDirtyAndUntrackedWithoutTouchingHeadIndexOrStashAndRestoresCleanly() {
        val repoDir = initGitRepo("repo_clean_restore")
        val initialHead = runGit(repoDir, "rev-parse", "HEAD")

        // Pre-existing uncommitted user edit (unstaged) and staged edit before the turn starts
        File(repoDir, "src/app.kt").writeText("fun main() = println(\"v1-dirty\")\n")
        File(repoDir, "src/staged.kt").writeText("val staged = true\n")
        runGit(repoDir, "add", "src/staged.kt")
        File(repoDir, "ignored.log").writeText("should not be tracked\n")

        val indexBefore = runGit(repoDir, "diff", "--cached", "--name-only")

        withEmbeddedSshd { client, host ->
            val preSnap = client.captureShadowSnapshot(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                conversationId = "conv_1",
                turnId = "turn_1",
                phase = "pre",
            )
            assertTrue(preSnap.isGitRepo)
            assertNotNull(preSnap.treeOid)
            assertNotNull(preSnap.commitOid)
            assertEquals("refs/agynt/checkpoints/conv_1/turn_1_pre", preSnap.refName)

            // Verify HEAD, index, and stash are completely untouched
            assertEquals(initialHead, runGit(repoDir, "rev-parse", "HEAD"))
            assertEquals(indexBefore, runGit(repoDir, "diff", "--cached", "--name-only"))
            assertEquals("", runGit(repoDir, "stash", "list"))

            // Simulate agent turn edits: modify app.kt, create new file, delete legacy.kt
            File(repoDir, "src/app.kt").writeText("fun main() = println(\"v2-agent\")\n")
            File(repoDir, "src/new_helper.kt").writeText("fun help() = 42\n")
            File(repoDir, "src/legacy.kt").delete()

            val postSnap = client.captureShadowSnapshot(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                conversationId = "conv_1",
                turnId = "turn_1",
                phase = "post",
                preTreeOid = preSnap.treeOid,
            )
            assertTrue(postSnap.isGitRepo)
            assertNotNull(postSnap.treeOid)
            assertEquals(
                mapOf(
                    "src/app.kt" to RemoteGitChangeType.MODIFIED,
                    "src/new_helper.kt" to RemoteGitChangeType.ADDED,
                    "src/legacy.kt" to RemoteGitChangeType.DELETED,
                ),
                postSnap.changedFiles.associate { it.path to it.changeType },
            )

            // Verify no conflicts immediately after turn
            val conflictCheck = client.checkGitCheckpointConflicts(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                postTreeOid = postSnap.treeOid!!,
                relativePaths = postSnap.changedFiles.map { it.path },
            )
            assertTrue(conflictCheck.isGitRepo)
            assertTrue(conflictCheck.conflictedPaths.isEmpty())
            assertEquals(setOf("src/app.kt", "src/new_helper.kt", "src/legacy.kt"), conflictCheck.cleanPaths)

            // Restore from preTreeOid
            val rollback = client.restoreGitCheckpoint(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                preTreeOid = preSnap.treeOid!!,
                postTreeOid = postSnap.treeOid!!,
                pathsToRestore = postSnap.changedFiles
                    .filter { it.changeType != RemoteGitChangeType.ADDED }
                    .map { it.path },
                pathsToDelete = postSnap.changedFiles
                    .filter { it.changeType == RemoteGitChangeType.ADDED }
                    .map { it.path },
            )
            assertTrue(rollback.isGitRepo)
            assertTrue(rollback.skippedConflicts.isEmpty())
            assertTrue(rollback.failedPaths.isEmpty())
            assertEquals(setOf("src/app.kt", "src/legacy.kt"), rollback.restoredPaths.toSet())
            assertEquals(listOf("src/new_helper.kt"), rollback.deletedPaths)

            // Verify working tree files are back to exact pre-turn state (including pre-turn dirty edit!)
            assertEquals("fun main() = println(\"v1-dirty\")\n", File(repoDir, "src/app.kt").readText())
            assertEquals("fun old() = 1\n", File(repoDir, "src/legacy.kt").readText())
            assertFalse(File(repoDir, "src/new_helper.kt").exists())
            assertEquals("should not be tracked\n", File(repoDir, "ignored.log").readText())

            // Verify ref pruning removes refs/agynt/checkpoints/*
            client.pruneGitCheckpointRefs(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                refNames = listOf(
                    "refs/agynt/checkpoints/conv_1/turn_1_pre",
                    "refs/agynt/checkpoints/conv_1/turn_1_post",
                ),
            )
            val remainingRefs = runGit(repoDir, "for-each-ref", "refs/agynt/checkpoints")
            assertEquals("", remainingRefs)
        }
    }

    @Test
    fun externallyModifiedFileIsDetectedAsConflictAndSkippedWhileCleanFilesRevert() {
        val repoDir = initGitRepo("repo_conflict")

        withEmbeddedSshd { client, host ->
            val preSnap = client.captureShadowSnapshot(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                conversationId = "conv_2",
                turnId = "turn_1",
                phase = "pre",
            )
            // Agent modifies both app.kt and config.kt
            File(repoDir, "src/app.kt").writeText("fun main() = println(\"agent\")\n")
            File(repoDir, "src/config.kt").writeText("const val PORT = 9090\n")

            val postSnap = client.captureShadowSnapshot(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                conversationId = "conv_2",
                turnId = "turn_1",
                phase = "post",
                preTreeOid = preSnap.treeOid,
            )

            // Simulate user editing config.kt externally on the remote host after the turn
            File(repoDir, "src/config.kt").writeText("const val PORT = 9999 // user manual edit\n")

            val conflictCheck = client.checkGitCheckpointConflicts(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                postTreeOid = postSnap.treeOid!!,
                relativePaths = postSnap.changedFiles.map { it.path },
            )
            assertEquals(setOf("src/config.kt"), conflictCheck.conflictedPaths)
            assertEquals(setOf("src/app.kt"), conflictCheck.cleanPaths)

            val rollback = client.restoreGitCheckpoint(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = repoDir.absolutePath,
                preTreeOid = preSnap.treeOid!!,
                postTreeOid = postSnap.treeOid!!,
                pathsToRestore = listOf("src/app.kt", "src/config.kt"),
                pathsToDelete = emptyList(),
            )
            assertEquals(listOf("src/app.kt"), rollback.restoredPaths)
            assertEquals(listOf("src/config.kt"), rollback.skippedConflicts)
            assertTrue(rollback.failedPaths.isEmpty())

            // app.kt reverted, config.kt preserved with external user edit!
            assertEquals("fun main() = println(\"v1\")\n", File(repoDir, "src/app.kt").readText())
            assertEquals("const val PORT = 9999 // user manual edit\n", File(repoDir, "src/config.kt").readText())
        }
    }

    @Test
    fun nonGitWorkspaceDegradesGracefullyWithoutThrowing() {
        val plainDir = tempFolder.newFolder("plain_non_git")
        File(plainDir, "readme.txt").writeText("not a git repo\n")

        withEmbeddedSshd { client, host ->
            val snap = client.captureShadowSnapshot(
                host = host,
                auth = SshAuthConfig.TailscaleSsh,
                workspacePath = plainDir.absolutePath,
                conversationId = "conv_3",
                turnId = "turn_1",
                phase = "pre",
            )
            assertFalse(snap.isGitRepo)
            assertNull(snap.treeOid)
            assertTrue(snap.changedFiles.isEmpty())
        }
    }
}
