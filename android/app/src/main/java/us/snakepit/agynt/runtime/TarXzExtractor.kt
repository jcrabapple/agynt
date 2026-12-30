package us.snakepit.agynt.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermission

/**
 * Pure-JVM `.tar.xz` extractor tailored for Debian rootfs archives.
 * Enforces strict path containment (rejects `..` escapes and writing through
 * symlinks in destination parent paths), preserves guest symlinks (including
 * absolute guest symlinks such as `/bin/sh -> /usr/bin/dash` without ever
 * following them on the host), and restores POSIX permission bits.
 */
object TarXzExtractor {

    interface SymlinkOps {
        fun createSymlink(link: File, target: String)

        companion object {
            val JVM_DEFAULT: SymlinkOps = object : SymlinkOps {
                override fun createSymlink(link: File, target: String) {
                    val path = link.toPath()
                    if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                        Files.delete(path)
                    }
                    Files.createSymbolicLink(path, path.fileSystem.getPath(target))
                }
            }
        }
    }

    data class ExtractStats(
        val files: Int,
        val directories: Int,
        val symlinks: Int,
        val hardLinks: Int,
        val bytesWritten: Long,
        val unresolvedHardLinks: Int = 0,
    )

    private data class DeferredHardLink(
        val outFile: File,
        val targetRel: String,
    )

    fun extract(
        archiveFile: File,
        destDir: File,
        stripTopLevelDir: Boolean = true,
        symlinkOps: SymlinkOps = SymlinkOps.JVM_DEFAULT,
        onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
    ): ExtractStats {
        val totalBytes = archiveFile.length().coerceAtLeast(1L)
        destDir.mkdirs()
        val destRoot = destDir.canonicalFile

        val countingStream = CountingInputStream(BufferedInputStream(FileInputStream(archiveFile), 64 * 1024))
        var files = 0
        var dirs = 0
        var symlinks = 0
        var hardLinks = 0
        var bytesWritten = 0L
        var lastReportedPct = -1

        val deferredHardLinks = mutableListOf<DeferredHardLink>()

        XZCompressorInputStream(countingStream).use { xzIn ->
            TarArchiveInputStream(xzIn).use { tarIn ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry: TarArchiveEntry = tarIn.nextEntry ?: break
                    val relPath = normalizeEntryPath(entry.name, stripTopLevelDir) ?: continue
                    val outFile = resolveContainedFile(destRoot, relPath)

                    when {
                        entry.isDirectory -> {
                            ensureSafeParentDirs(destRoot, outFile)
                            if (Files.isSymbolicLink(outFile.toPath())) {
                                // Preserve existing symlink if archive lists directory overlapping symlink.
                            } else if (!outFile.exists() && !outFile.mkdirs()) {
                                throw java.io.IOException("Failed to create directory: $outFile")
                            }
                            applyMode(outFile, entry.mode, isDir = true)
                            dirs++
                        }

                        entry.isSymbolicLink -> {
                            ensureSafeParentDirs(destRoot, outFile)
                            symlinkOps.createSymlink(outFile, entry.linkName)
                            symlinks++
                        }

                        entry.isLink -> {
                            val targetRel = normalizeEntryPath(entry.linkName, stripTopLevelDir)
                                ?: throw SecurityException("Unsafe hard link target: ${entry.linkName}")
                            ensureSafeParentDirs(destRoot, outFile)
                            val targetFile = resolveContainedFile(destRoot, targetRel)
                            val targetPath = targetFile.toPath()
                            if (
                                Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) &&
                                !Files.isSymbolicLink(targetPath) &&
                                !Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS)
                            ) {
                                linkOrCopy(outFile, targetFile, destRoot, symlinkOps)
                                hardLinks++
                            } else {
                                deferredHardLinks.add(DeferredHardLink(outFile, targetRel))
                            }
                        }

                        entry.isFile -> {
                            ensureSafeParentDirs(destRoot, outFile)
                            if (Files.exists(outFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                                Files.delete(outFile.toPath())
                            }
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val read = tarIn.read(buffer)
                                    if (read <= 0) break
                                    fos.write(buffer, 0, read)
                                    bytesWritten += read
                                }
                            }
                            applyMode(outFile, entry.mode, isDir = false)
                            files++
                        }
                    }

                    if (onProgress != null) {
                        val readBytes = countingStream.bytesRead.coerceAtMost(totalBytes)
                        val pct = ((readBytes * 100L) / totalBytes).toInt()
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            onProgress(readBytes, totalBytes)
                        }
                    }
                }
            }
        }

        val pendingHardLinks = deferredHardLinks.toMutableList()
        while (pendingHardLinks.isNotEmpty()) {
            var madeProgress = false
            val iter = pendingHardLinks.iterator()
            while (iter.hasNext()) {
                val deferred = iter.next()
                val targetFile = resolveContainedFile(destRoot, deferred.targetRel)
                val targetPath = targetFile.toPath()
                if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                    continue
                }
                if (Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw java.io.IOException("Hard link target is a directory: ${deferred.targetRel}")
                }
                ensureSafeParentDirs(destRoot, deferred.outFile)
                if (Files.isSymbolicLink(targetPath)) {
                    linkToSymlinkOrCopy(deferred.outFile, targetFile, symlinkOps)
                } else {
                    linkOrCopy(deferred.outFile, targetFile, destRoot, symlinkOps)
                }
                hardLinks++
                iter.remove()
                madeProgress = true
            }
            if (!madeProgress) break
        }
        val unresolvedHardLinks = pendingHardLinks.size

        onProgress?.invoke(totalBytes, totalBytes)
        return ExtractStats(files, dirs, symlinks, hardLinks, bytesWritten, unresolvedHardLinks)
    }

    internal fun normalizeEntryPath(rawName: String, stripTopLevelDir: Boolean): String? {
        var name = rawName.replace('\\', '/').trim()
        while (name.startsWith("./")) {
            name = name.removePrefix("./")
        }
        if (name.startsWith("/")) {
            throw SecurityException("Absolute tar entry path rejected: $rawName")
        }
        if (name.isEmpty() || name == ".") return null

        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) {
            throw SecurityException("Path traversal entry rejected: $rawName")
        }
        val effectiveParts = if (stripTopLevelDir) {
            if (parts.size <= 1) return null
            parts.drop(1)
        } else {
            if (parts.isEmpty()) return null
            parts
        }
        return effectiveParts.joinToString("/")
    }

    private fun resolveContainedFile(destRoot: File, relPath: String): File {
        val candidate = File(destRoot, relPath)
        val rootPath = destRoot.toPath().normalize()
        val normPath = candidate.toPath().normalize()
        if (!normPath.startsWith(rootPath)) {
            throw SecurityException("Archive entry escapes destination root: $relPath")
        }
        return normPath.toFile()
    }

    private fun ensureSafeParentDirs(destRoot: File, outFile: File) {
        val rootPath = destRoot.toPath().normalize()
        val relParent = rootPath.relativize(outFile.toPath().normalize()).parent ?: return
        var current = rootPath
        for (segment in relParent) {
            current = current.resolve(segment)
            if (Files.isSymbolicLink(current)) {
                throw SecurityException("Refusing to traverse symlink parent during extract: $current")
            }
            val currentFile = current.toFile()
            if (!currentFile.exists()) {
                currentFile.mkdir()
            }
        }
    }

    private fun linkToSymlinkOrCopy(outFile: File, targetSymlink: File, symlinkOps: SymlinkOps) {
        val outPath = outFile.toPath()
        if (Files.exists(outPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(outPath)
        }
        try {
            Files.createLink(outPath, targetSymlink.toPath())
        } catch (_: Throwable) {
            val guestTarget = Files.readSymbolicLink(targetSymlink.toPath()).toString()
            symlinkOps.createSymlink(outFile, guestTarget)
        }
    }

    private fun linkOrCopy(outFile: File, targetFile: File, destRoot: File, symlinkOps: SymlinkOps) {
        val outPath = outFile.toPath()
        if (Files.exists(outPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(outPath)
        }
        try {
            Files.createLink(outPath, targetFile.toPath())
        } catch (_: Throwable) {
            // Android filesystems / proot environments may disallow hard links;
            // copy regular file contents cleanly inside the rootfs.
            val targetCanonical = targetFile.canonicalFile.toPath()
            val rootCanonical = destRoot.canonicalFile.toPath()
            if (targetFile.isFile && targetCanonical.startsWith(rootCanonical)) {
                targetFile.copyTo(outFile, overwrite = true)
                outFile.setExecutable(targetFile.canExecute(), false)
            } else {
                val rel = outPath.parent.relativize(targetFile.toPath()).toString()
                symlinkOps.createSymlink(outFile, rel)
            }
        }
    }

    private fun applyMode(file: File, mode: Int, isDir: Boolean) {
        if (mode == 0) return
        val perms = mutableSetOf<PosixFilePermission>()
        if ((mode and 0b100_000_000) != 0) perms.add(PosixFilePermission.OWNER_READ)
        if ((mode and 0b010_000_000) != 0) perms.add(PosixFilePermission.OWNER_WRITE)
        if ((mode and 0b001_000_000) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE)
        if ((mode and 0b000_100_000) != 0) perms.add(PosixFilePermission.GROUP_READ)
        if ((mode and 0b000_010_000) != 0) perms.add(PosixFilePermission.GROUP_WRITE)
        if ((mode and 0b000_001_000) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE)
        if ((mode and 0b000_000_100) != 0) perms.add(PosixFilePermission.OTHERS_READ)
        if ((mode and 0b000_000_010) != 0) perms.add(PosixFilePermission.OTHERS_WRITE)
        if ((mode and 0b000_000_001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE)

        // Ensure owner can always read/write/traverse extracted files for app hygiene.
        perms.add(PosixFilePermission.OWNER_READ)
        perms.add(PosixFilePermission.OWNER_WRITE)
        if (isDir) perms.add(PosixFilePermission.OWNER_EXECUTE)

        try {
            Files.setPosixFilePermissions(file.toPath(), perms)
        } catch (_: Throwable) {
            file.setReadable(true, true)
            file.setWritable(true, true)
            if (isDir || (mode and 0b001_001_001) != 0) {
                file.setExecutable(true, false)
            }
        }
    }

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        @Volatile
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }

        override fun close() = delegate.close()
    }
}
