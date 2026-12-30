package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.runtime.BatchedProbeResult
import us.snakepit.agynt.runtime.BatchedStartupProbe
import us.snakepit.agynt.runtime.DirectorySizeCalculator
import us.snakepit.agynt.runtime.EntryStat
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.RootfsPrereqChecker
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicInteger

class ProotStartupHelpersTest {

    // ── RootfsPrereqChecker ──────────────────────────────────────────────────

    @Test
    fun prereqCheckerReturnsFalseWhenFilesAreMissing() {
        val rootfs = Files.createTempDirectory("agynt-prereq-missing").toFile()
        try {
            assertFalse(RootfsPrereqChecker.hasCaCertificates(rootfs))
            assertFalse(RootfsPrereqChecker.hasCurl(rootfs))
            assertFalse(RootfsPrereqChecker.hasCurlAndCaCerts(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun prereqCheckerHandlesRegularFilesAndExecutableBit() {
        val rootfs = Files.createTempDirectory("agynt-prereq-regular").toFile()
        try {
            val certs = File(rootfs, "etc/ssl/certs/ca-certificates.crt").apply {
                parentFile?.mkdirs()
                writeText("-----BEGIN CERTIFICATE-----\n")
            }
            val curl = File(rootfs, "usr/bin/curl").apply {
                parentFile?.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(false)
            }

            assertTrue(certs.isFile)
            assertTrue(RootfsPrereqChecker.hasCaCertificates(rootfs))
            // Non-executable curl must not pass.
            assertFalse(RootfsPrereqChecker.hasCurl(rootfs))
            assertFalse(RootfsPrereqChecker.hasCurlAndCaCerts(rootfs))

            curl.setExecutable(true)
            assertTrue(RootfsPrereqChecker.hasCurl(rootfs))
            assertTrue(RootfsPrereqChecker.hasCurlAndCaCerts(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun prereqCheckerResolvesRelativeAndChrootAbsoluteSymlinks() {
        val rootfs = Files.createTempDirectory("agynt-prereq-symlinks").toFile()
        try {
            // Real cert target inside rootfs, pointed to by a chroot-absolute symlink.
            val realCerts = File(rootfs, "usr/share/ca-certificates/bundle.crt").apply {
                parentFile?.mkdirs()
                writeText("cert")
            }
            assertTrue(realCerts.isFile)
            val certLink = File(rootfs, "etc/ssl/certs/ca-certificates.crt").apply {
                parentFile?.mkdirs()
            }
            Files.createSymbolicLink(certLink.toPath(), Paths.get("/usr/share/ca-certificates/bundle.crt"))

            // Debian usrmerge style: /bin -> usr/bin and /usr/bin/curl -> ../lib/curl/curl-bin
            val realCurl = File(rootfs, "usr/lib/curl/curl-bin").apply {
                parentFile?.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(true)
            }
            assertTrue(realCurl.canExecute())
            File(rootfs, "usr/bin").mkdirs()
            Files.createSymbolicLink(
                File(rootfs, "usr/bin/curl").toPath(),
                Paths.get("../lib/curl/curl-bin"),
            )
            Files.createSymbolicLink(
                File(rootfs, "bin").toPath(),
                Paths.get("usr/bin"),
            )

            assertTrue(RootfsPrereqChecker.hasCaCertificates(rootfs))
            assertTrue(RootfsPrereqChecker.hasCurl(rootfs))
            assertTrue(RootfsPrereqChecker.hasCurlAndCaCerts(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun prereqCheckerRejectsBrokenSymlinksAndSymlinkCycles() {
        val rootfs = Files.createTempDirectory("agynt-prereq-broken").toFile()
        try {
            val certLink = File(rootfs, "etc/ssl/certs/ca-certificates.crt").apply {
                parentFile?.mkdirs()
            }
            Files.createSymbolicLink(certLink.toPath(), Paths.get("/etc/ssl/certs/does-not-exist.crt"))

            val binDir = File(rootfs, "usr/bin").apply { mkdirs() }
            Files.createSymbolicLink(File(binDir, "curl").toPath(), Paths.get("curl-loop"))
            Files.createSymbolicLink(File(binDir, "curl-loop").toPath(), Paths.get("curl"))

            assertFalse(RootfsPrereqChecker.hasCaCertificates(rootfs))
            assertFalse(RootfsPrereqChecker.hasCurl(rootfs))
            assertFalse(RootfsPrereqChecker.hasCurlAndCaCerts(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    // ── BatchedStartupProbe ──────────────────────────────────────────────────

    @Test
    fun batchedProbeParserExtractsValidSignedInOutput() {
        val stdout = """
            ${BatchedStartupProbe.VER_RC_PREFIX}0
            ${BatchedStartupProbe.VER_BEGIN_MARKER}
            
            agy 1.7.2 (linux-arm64)
            extra metadata line
            ${BatchedStartupProbe.VER_END_MARKER}
            ${BatchedStartupProbe.AUTH_RC_PREFIX}0
        """.trimIndent()

        val parsed = BatchedStartupProbe.parse(ProcessResult(exitCode = 0, stdout = stdout, stderr = ""))
        assertEquals(BatchedProbeResult(agyVersion = "agy 1.7.2 (linux-arm64)", signedIn = true), parsed)
    }

    @Test
    fun batchedProbeParserHandlesSignedOutUser() {
        val stdout = """
            ${BatchedStartupProbe.VER_RC_PREFIX}0
            ${BatchedStartupProbe.VER_BEGIN_MARKER}
            1.7.2
            ${BatchedStartupProbe.VER_END_MARKER}
            ${BatchedStartupProbe.AUTH_RC_PREFIX}1
        """.trimIndent()

        val parsed = BatchedStartupProbe.parse(ProcessResult(exitCode = 0, stdout = stdout, stderr = ""))
        assertEquals(BatchedProbeResult(agyVersion = "1.7.2", signedIn = false), parsed)
    }

    @Test
    fun batchedProbeParserHandlesMissingOrBrokenBinary() {
        val stdout = """
            ${BatchedStartupProbe.VER_RC_PREFIX}127
            ${BatchedStartupProbe.VER_BEGIN_MARKER}

            ${BatchedStartupProbe.VER_END_MARKER}
            ${BatchedStartupProbe.AUTH_RC_PREFIX}1
        """.trimIndent()

        val parsed = BatchedStartupProbe.parse(ProcessResult(exitCode = 0, stdout = stdout, stderr = ""))
        assertNull(parsed.agyVersion)
        assertFalse(parsed.signedIn)
    }

    @Test
    fun batchedProbeParserHandlesMalformedTimeoutAndShellFailure() {
        val malformed = BatchedStartupProbe.parse(
            ProcessResult(exitCode = 0, stdout = "unexpected garbage output", stderr = ""),
        )
        assertNull(malformed.agyVersion)
        assertFalse(malformed.signedIn)

        val missingAuth = """
            ${BatchedStartupProbe.VER_RC_PREFIX}0
            ${BatchedStartupProbe.VER_BEGIN_MARKER}
            1.7.2
            ${BatchedStartupProbe.VER_END_MARKER}
        """.trimIndent()
        val parsedMissingAuth = BatchedStartupProbe.parse(ProcessResult(exitCode = 0, stdout = missingAuth, stderr = ""))
        assertEquals("1.7.2", parsedMissingAuth.agyVersion)
        assertFalse(parsedMissingAuth.signedIn)

        val validStdout = """
            ${BatchedStartupProbe.VER_RC_PREFIX}0
            ${BatchedStartupProbe.VER_BEGIN_MARKER}
            1.7.2
            ${BatchedStartupProbe.VER_END_MARKER}
            ${BatchedStartupProbe.AUTH_RC_PREFIX}0
        """.trimIndent()
        val timedOut = BatchedStartupProbe.parse(
            ProcessResult(exitCode = -1, stdout = validStdout, stderr = "", timedOut = true),
        )
        assertNull(timedOut.agyVersion)
        assertFalse(timedOut.signedIn)

        val shellFailed = BatchedStartupProbe.parse(
            ProcessResult(exitCode = 1, stdout = validStdout, stderr = "proot error"),
        )
        assertNull(shellFailed.agyVersion)
        assertFalse(shellFailed.signedIn)
    }

    @Test
    fun batchedProbeShellScriptExecutesCleanlyUnderPosixSh() {
        val dir = Files.createTempDirectory("agynt-sh-probe").toFile()
        try {
            val fakeAgySignedIn = File(dir, "agy-ok").apply {
                writeText(
                    """
                    #!/bin/sh
                    if [ "$1" = "--version" ]; then
                      echo "agy 2.0.1-test"
                      exit 0
                    fi
                    if [ "$1" = "login" ] && [ "$2" = "--status" ]; then
                      echo "Authenticated as user@example.com"
                      exit 0
                    fi
                    exit 2
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            val cmdOk = BatchedStartupProbe.buildCommand(fakeAgySignedIn.absolutePath)
            val procOk = ProcessBuilder(cmdOk).start()
            val stdoutOk = procOk.inputStream.bufferedReader().readText()
            val stderrOk = procOk.errorStream.bufferedReader().readText()
            val rcOk = procOk.waitFor()
            assertEquals(
                BatchedProbeResult(agyVersion = "agy 2.0.1-test", signedIn = true),
                BatchedStartupProbe.parse(ProcessResult(rcOk, stdoutOk, stderrOk)),
            )

            val fakeAgySignedOut = File(dir, "agy-logged-out").apply {
                writeText(
                    """
                    #!/bin/sh
                    if [ "$1" = "--version" ]; then
                      echo "agy 2.0.1-test"
                      exit 0
                    fi
                    exit 1
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            val cmdOut = BatchedStartupProbe.buildCommand(fakeAgySignedOut.absolutePath)
            val procOut = ProcessBuilder(cmdOut).start()
            val stdoutOut = procOut.inputStream.bufferedReader().readText()
            val stderrOut = procOut.errorStream.bufferedReader().readText()
            val rcOut = procOut.waitFor()
            assertEquals(
                BatchedProbeResult(agyVersion = "agy 2.0.1-test", signedIn = false),
                BatchedStartupProbe.parse(ProcessResult(rcOut, stdoutOut, stderrOut)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── DirectorySizeCalculator ──────────────────────────────────────────────

    @Test
    fun singleLstatDirSizeMatchesLegacyByteTotalsWithOneStatPerEntry() {
        val root = Files.createTempDirectory("agynt-dirsize").toFile()
        try {
            val subA = File(root, "a").apply { mkdirs() }
            val subB = File(root, "a/b").apply { mkdirs() }
            val emptyDir = File(root, "empty").apply { mkdirs() }

            val f1 = File(root, "top.bin").apply { writeBytes(ByteArray(123)) }
            val f2 = File(subA, "mid.bin").apply { writeBytes(ByteArray(4567)) }
            val f3 = File(subB, "deep.bin").apply { writeBytes(ByteArray(890)) }

            // Symlinks (to file, to dir, and broken) must be skipped and not traversed.
            Files.createSymbolicLink(File(root, "link-to-file").toPath(), f1.toPath())
            Files.createSymbolicLink(File(root, "link-to-dir").toPath(), subA.toPath())
            Files.createSymbolicLink(File(subB, "broken-link").toPath(), Paths.get("/nonexistent/target"))

            assertTrue(emptyDir.isDirectory)
            assertTrue(f2.isFile && f3.isFile)

            val expectedBytes = legacyDirSize(root)
            assertEquals(123L + 4567L + 890L, expectedBytes)

            val statCalls = AtomicInteger(0)
            val actualBytes = DirectorySizeCalculator.dirSize(root) { file ->
                statCalls.incrementAndGet()
                DirectorySizeCalculator.jvmLstat(file)
            }

            assertEquals(expectedBytes, actualBytes)
            // Exact entries in tree: 4 dirs (root, a, a/b, empty) + 3 regular files + 3 symlinks = 10 entries.
            assertEquals(10, statCalls.get())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun singleLstatDirSizeReturnsZeroForMissingRoot() {
        val missing = File(System.getProperty("java.io.tmpdir"), "agynt-nonexistent-${System.nanoTime()}")
        val statCalls = AtomicInteger(0)
        val total = DirectorySizeCalculator.dirSize(missing) { file ->
            statCalls.incrementAndGet()
            DirectorySizeCalculator.jvmLstat(file)
        }
        assertEquals(0L, total)
        assertEquals(1, statCalls.get())
    }

    private fun legacyDirSize(root: File): Long {
        if (!root.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            if (Files.isSymbolicLink(f.toPath())) continue
            if (f.isDirectory) {
                f.listFiles()?.forEach { stack.add(it) }
            } else {
                total += f.length()
            }
        }
        return total
    }
}
