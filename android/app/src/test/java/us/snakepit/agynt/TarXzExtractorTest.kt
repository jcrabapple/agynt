package us.snakepit.agynt

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.runtime.TarXzExtractor
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

class TarXzExtractorTest {

    @Test
    fun extractsFilesStripsTopDirPreservesSymlinkAndExecutableMode() {
        val workDir = Files.createTempDirectory("agynt-tarxz-ok").toFile()
        try {
            val archive = File(workDir, "rootfs.tar.xz")
            createTarXz(archive) { tar ->
                putDir(tar, "debian-bookworm-aarch64/")
                putDir(tar, "debian-bookworm-aarch64/bin/")
                putFile(tar, "debian-bookworm-aarch64/bin/hello", "#!/bin/sh\necho hi\n", 0b111_101_101)
                putSymlink(tar, "debian-bookworm-aarch64/bin/sh", "/usr/bin/dash")
            }

            val dest = File(workDir, "out")
            val stats = TarXzExtractor.extract(archive, dest, stripTopLevelDir = true)

            val hello = File(dest, "bin/hello")
            assertTrue(hello.isFile)
            assertEquals("#!/bin/sh\necho hi\n", hello.readText())
            assertTrue(hello.canExecute())

            val shLink = File(dest, "bin/sh").toPath()
            assertTrue(Files.isSymbolicLink(shLink))
            assertEquals("/usr/bin/dash", Files.readSymbolicLink(shLink).toString())
            assertEquals(1, stats.files)
            assertEquals(1, stats.symlinks)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsDotDotTraversalEntry() {
        val workDir = Files.createTempDirectory("agynt-tarxz-bad").toFile()
        try {
            val archive = File(workDir, "evil.tar.xz")
            createTarXz(archive) { tar ->
                putFile(tar, "root/../../escape.txt", "nope", 0b110_100_100)
            }
            TarXzExtractor.extract(archive, File(workDir, "out"), stripTopLevelDir = true)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsWritingThroughSymlinkParent() {
        val workDir = Files.createTempDirectory("agynt-tarxz-sym").toFile()
        try {
            val outside = File(workDir, "outside").apply { mkdirs() }
            val archive = File(workDir, "sym-escape.tar.xz")
            createTarXz(archive) { tar ->
                putDir(tar, "root/")
                putSymlink(tar, "root/etc", outside.absolutePath)
                putFile(tar, "root/etc/pwned", "nope", 0b110_100_100)
            }
            TarXzExtractor.extract(archive, File(workDir, "out"), stripTopLevelDir = true)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun extractsDeferredAndChainedHardlinksWithoutHostSymlinkEscape() {
        val workDir = Files.createTempDirectory("agynt-tarxz-hardlink").toFile()
        try {
            val archive = File(workDir, "hardlinks.tar.xz")
            createTarXz(archive) { tar ->
                putDir(tar, "root/")
                putDir(tar, "root/bin/")
                // Chained deferred hardlinks appearing BEFORE target file
                putHardLink(tar, "root/bin/tool-alias2", "root/bin/tool-alias1")
                putHardLink(tar, "root/bin/tool-alias1", "root/bin/tool-real")
                // Deferred hardlink to a symlink defined later
                putHardLink(tar, "root/bin/sh-hard", "root/bin/sh")
                // Actual targets appear afterwards
                putFile(tar, "root/bin/tool-real", "real-binary-bytes", 0b111_101_101)
                putSymlink(tar, "root/bin/sh", "/usr/bin/dash")
                // Immediate hardlink where target already exists
                putHardLink(tar, "root/bin/tool-alias3", "root/bin/tool-real")
            }

            val dest = File(workDir, "out")
            val stats = TarXzExtractor.extract(archive, dest, stripTopLevelDir = true)

            assertEquals("real-binary-bytes", File(dest, "bin/tool-real").readText())
            assertEquals("real-binary-bytes", File(dest, "bin/tool-alias1").readText())
            assertEquals("real-binary-bytes", File(dest, "bin/tool-alias2").readText())
            assertEquals("real-binary-bytes", File(dest, "bin/tool-alias3").readText())
            assertTrue(Files.exists(File(dest, "bin/sh-hard").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            assertEquals(4, stats.hardLinks)
            assertEquals(0, stats.unresolvedHardLinks)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun missingHardlinkTargetIsCountedAsUnresolvedAndNotHardLinked() {
        val workDir = Files.createTempDirectory("agynt-tarxz-missing-hl").toFile()
        try {
            val archive = File(workDir, "missing-hl.tar.xz")
            createTarXz(archive) { tar ->
                putDir(tar, "root/")
                putHardLink(tar, "root/orphan", "root/does-not-exist")
            }
            val dest = File(workDir, "out")
            val stats = TarXzExtractor.extract(archive, dest, stripTopLevelDir = true)
            assertEquals(0, stats.hardLinks)
            assertEquals(1, stats.unresolvedHardLinks)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun rejectsHardlinkTraversalTarget() {
        val workDir = Files.createTempDirectory("agynt-tarxz-bad-hl").toFile()
        try {
            val archive = File(workDir, "evil-hl.tar.xz")
            createTarXz(archive) { tar ->
                putHardLink(tar, "root/link", "root/../../etc/passwd")
            }
            TarXzExtractor.extract(archive, File(workDir, "out"), stripTopLevelDir = true)
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun createTarXz(dest: File, block: (TarArchiveOutputStream) -> Unit) {
        FileOutputStream(dest).use { fos ->
            XZCompressorOutputStream(fos).use { xz ->
                TarArchiveOutputStream(xz).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    block(tar)
                }
            }
        }
    }

    private fun putDir(tar: TarArchiveOutputStream, name: String) {
        val entry = TarArchiveEntry(name)
        entry.mode = 0b111_101_101
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
    }

    private fun putFile(tar: TarArchiveOutputStream, name: String, content: String, mode: Int) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val entry = TarArchiveEntry(name)
        entry.size = bytes.size.toLong()
        entry.mode = mode
        tar.putArchiveEntry(entry)
        tar.write(bytes)
        tar.closeArchiveEntry()
    }

    private fun putSymlink(tar: TarArchiveOutputStream, name: String, target: String) {
        val entry = TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK)
        entry.linkName = target
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
    }

    private fun putHardLink(tar: TarArchiveOutputStream, name: String, target: String) {
        val entry = TarArchiveEntry(name, TarArchiveEntry.LF_LINK)
        entry.linkName = target
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
    }
}
