package us.snakepit.agynt.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Pure JVM host-side checker for Debian rootfs prerequisites (`curl` and CA certificates).
 * Resolves symlinks chroot-style relative to [rootfsDir] so absolute symlink targets inside
 * the guest rootfs (e.g. `/usr/bin/...` or `/etc/ssl/...`) never escape to the host OS.
 */
object RootfsPrereqChecker {
    const val CA_CERTS_RELATIVE_PATH = "etc/ssl/certs/ca-certificates.crt"

    val STANDARD_BIN_DIRS: List<String> = listOf(
        "usr/local/sbin",
        "usr/local/bin",
        "usr/sbin",
        "usr/bin",
        "sbin",
        "bin",
    )

    private const val MAX_SYMLINK_DEPTH = 16

    fun hasCurlAndCaCerts(rootfsDir: File): Boolean =
        hasCaCertificates(rootfsDir) && hasCurl(rootfsDir)

    fun hasCaCertificates(rootfsDir: File): Boolean {
        val resolved = resolveInRootfs(rootfsDir, CA_CERTS_RELATIVE_PATH) ?: return false
        return resolved.isFile
    }

    fun hasCurl(rootfsDir: File): Boolean {
        for (binDir in STANDARD_BIN_DIRS) {
            val resolved = resolveInRootfs(rootfsDir, "$binDir/curl") ?: continue
            if (resolved.isFile && resolved.canExecute()) {
                return true
            }
        }
        return false
    }

    internal fun resolveInRootfs(
        rootfsDir: File,
        relativePath: String,
        maxSymlinkDepth: Int = MAX_SYMLINK_DEPTH,
    ): File? {
        if (!rootfsDir.isDirectory) return null
        val rootPath = rootfsDir.toPath().toAbsolutePath().normalize()
        val pending = ArrayDeque<String>()
        relativePath.split('/').forEach { seg ->
            if (seg.isNotEmpty() && seg != ".") {
                pending.addLast(seg)
            }
        }

        val currentSegments = mutableListOf<String>()
        var symlinkHops = 0

        while (pending.isNotEmpty()) {
            val seg = pending.removeFirst()
            if (seg == "..") {
                if (currentSegments.isNotEmpty()) {
                    currentSegments.removeAt(currentSegments.lastIndex)
                }
                continue
            }
            currentSegments.add(seg)
            val candidate = currentSegments.fold(rootPath) { acc, part -> acc.resolve(part) }
            if (Files.isSymbolicLink(candidate)) {
                symlinkHops++
                if (symlinkHops > maxSymlinkDepth) return null
                val target = try {
                    Files.readSymbolicLink(candidate).toString()
                } catch (_: Throwable) {
                    return null
                }
                currentSegments.removeAt(currentSegments.lastIndex)
                if (target.startsWith("/")) {
                    currentSegments.clear()
                }
                val targetSegments = target.split('/').filter { it.isNotEmpty() && it != "." }
                for (i in targetSegments.lastIndex downTo 0) {
                    pending.addFirst(targetSegments[i])
                }
            }
        }

        val finalPath = currentSegments.fold(rootPath) { acc, part -> acc.resolve(part) }
        return finalPath.toFile()
    }
}

data class BatchedProbeResult(
    val agyVersion: String?,
    val signedIn: Boolean,
)

/**
 * Pure JVM builder and parser for a single-invocation batched `proot` probe that
 * checks both `agy --version` and `agy login --status` inside one `/bin/sh -c` process.
 */
object BatchedStartupProbe {
    const val VER_RC_PREFIX = "__AGYNT_VER_RC__="
    const val VER_BEGIN_MARKER = "__AGYNT_VER_BEGIN__"
    const val VER_END_MARKER = "__AGYNT_VER_END__"
    const val AUTH_RC_PREFIX = "__AGYNT_AUTH_RC__="

    fun buildCommand(agyBin: String = AgyCliContract.GUEST_AGY_BIN): List<String> {
        val script = buildString {
            append("__AGY_VER=$(").append(agyBin).append(" --version 2>/dev/null); __AGY_VER_RC=$?\n")
            append("printf '").append(VER_RC_PREFIX).append("%d\\n' \"\$__AGY_VER_RC\"\n")
            append("printf '").append(VER_BEGIN_MARKER).append("\\n%s\\n").append(VER_END_MARKER).append("\\n' \"\$__AGY_VER\"\n")
            append("if [ \"\$__AGY_VER_RC\" -eq 0 ]; then\n")
            append("  ").append(agyBin).append(" login --status >/dev/null 2>&1\n")
            append("  __AGY_AUTH_RC=$?\n")
            append("else\n")
            append("  __AGY_AUTH_RC=1\n")
            append("fi\n")
            append("printf '").append(AUTH_RC_PREFIX).append("%d\\n' \"\$__AGY_AUTH_RC\"\n")
        }
        return listOf("/bin/sh", "-c", script)
    }

    fun parse(result: ProcessResult): BatchedProbeResult {
        if (result.timedOut || result.exitCode != 0) {
            return BatchedProbeResult(agyVersion = null, signedIn = false)
        }
        return parseStdout(result.stdout)
    }

    fun parseStdout(stdout: String): BatchedProbeResult {
        val lines = stdout.lineSequence().toList()
        var verRc: Int? = null
        var authRc: Int? = null
        var inVerBlock = false
        var sawVerBegin = false
        var sawVerEnd = false
        val verLines = mutableListOf<String>()

        for (line in lines) {
            val trimmed = line.trim()
            when {
                inVerBlock && trimmed == VER_END_MARKER -> {
                    inVerBlock = false
                    sawVerEnd = true
                }
                inVerBlock -> {
                    verLines.add(line)
                }
                trimmed == VER_BEGIN_MARKER -> {
                    inVerBlock = true
                    sawVerBegin = true
                }
                trimmed.startsWith(VER_RC_PREFIX) -> {
                    verRc = trimmed.removePrefix(VER_RC_PREFIX).trim().toIntOrNull()
                }
                trimmed.startsWith(AUTH_RC_PREFIX) -> {
                    authRc = trimmed.removePrefix(AUTH_RC_PREFIX).trim().toIntOrNull()
                }
            }
        }

        if (verRc != 0 || !sawVerBegin || !sawVerEnd) {
            return BatchedProbeResult(agyVersion = null, signedIn = false)
        }

        val version = verLines.firstOrNull { it.isNotBlank() }?.trim()
            ?: return BatchedProbeResult(agyVersion = null, signedIn = false)

        val signedIn = authRc == 0
        return BatchedProbeResult(agyVersion = version, signedIn = signedIn)
    }
}

data class EntryStat(
    val isSymlink: Boolean,
    val isDirectory: Boolean,
    val isRegularFile: Boolean,
    val sizeBytes: Long,
)

/**
 * Pure JVM single-lstat directory size calculator.
 * Calls [lstat] once per visited entry instead of issuing separate symlink,
 * directory, and length stat syscalls.
 */
object DirectorySizeCalculator {

    fun dirSize(root: File, lstat: (File) -> EntryStat? = ::jvmLstat): Long {
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val file = stack.removeLast()
            val stat = lstat(file) ?: continue
            if (stat.isSymlink) continue
            if (stat.isDirectory) {
                file.listFiles()?.forEach { child -> stack.addLast(child) }
            } else if (stat.isRegularFile) {
                total += stat.sizeBytes
            }
        }
        return total
    }

    fun jvmLstat(file: File): EntryStat? = try {
        val attrs = Files.readAttributes(
            file.toPath(),
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS,
        )
        EntryStat(
            isSymlink = attrs.isSymbolicLink,
            isDirectory = attrs.isDirectory,
            isRegularFile = attrs.isRegularFile,
            sizeBytes = if (attrs.isRegularFile) attrs.size() else 0L,
        )
    } catch (_: Throwable) {
        null
    }
}
