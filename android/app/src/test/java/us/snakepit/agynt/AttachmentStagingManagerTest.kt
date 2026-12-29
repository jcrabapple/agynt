package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.data.AttachmentStagingManager
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class AttachmentStagingManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizesPathTraversalAndUnsafeFilenames() {
        assertEquals("passwd", AttachmentStagingManager.sanitizeFileName("../../etc/passwd"))
        assertEquals("secret.txt", AttachmentStagingManager.sanitizeFileName("""C:\Users\me\..\secret.txt"""))
        assertEquals("hidden_env", AttachmentStagingManager.sanitizeFileName("...hidden..env"))
        assertEquals("attachment.bin", AttachmentStagingManager.sanitizeFileName("///..///"))
        assertEquals("my_report_final.pdf", AttachmentStagingManager.sanitizeFileName("my report (final)!.pdf"))
    }

    @Test
    fun stagesFileIntoIncomingDirectoryWithGuestPathMapping() {
        val workspaceDir = tempFolder.newFolder("workspace")
        val manager = AttachmentStagingManager(workspaceDir)
        val payload = "hello multimodal world".toByteArray()

        val result = manager.stageStream(
            inputStream = ByteArrayInputStream(payload),
            rawDisplayName = "../notes/summary.pdf",
            mimeType = "application/pdf",
            reportedSizeBytes = payload.size.toLong(),
        )

        assertTrue(result.isSuccess)
        val att = result.getOrThrow()
        assertEquals("summary.pdf", att.displayName)
        assertEquals("application/pdf", att.mimeType)
        assertEquals(payload.size.toLong(), att.sizeBytes)
        assertFalse(att.isImage)
        assertTrue(att.guestPath.startsWith("/root/agynt/incoming/"))
        assertTrue(att.guestPath.endsWith("_summary.pdf"))

        val stagedFile = File(att.localPath)
        assertTrue(stagedFile.exists())
        assertEquals(manager.incomingDir.canonicalFile, stagedFile.parentFile?.canonicalFile)
        assertEquals("hello multimodal world", stagedFile.readText())
    }

    @Test
    fun rejectsFilesOver25MbByReportedSizeAndByStreamOverflow() {
        val workspaceDir = tempFolder.newFolder("workspace_cap")
        val manager = AttachmentStagingManager(workspaceDir)

        // 1. Rejected immediately via reportedSizeBytes
        val reportedTooBig = manager.stageStream(
            inputStream = ByteArrayInputStream(ByteArray(16)),
            rawDisplayName = "huge.zip",
            mimeType = "application/zip",
            reportedSizeBytes = AttachmentStagingManager.MAX_ATTACHMENT_BYTES + 1L,
        )
        assertTrue(reportedTooBig.isFailure)
        assertTrue(reportedTooBig.exceptionOrNull()?.message.orEmpty().contains("25 MB"))

        // 2. Rejected while streaming when reportedSizeBytes is null
        val streamingTooBig = object : InputStream() {
            private var remaining = AttachmentStagingManager.MAX_ATTACHMENT_BYTES + 64L
            override fun read(): Int {
                if (remaining <= 0L) return -1
                remaining--
                return 0x41
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L) return -1
                val n = minOf(remaining, len.toLong()).toInt()
                remaining -= n
                return n
            }
        }
        val streamResult = manager.stageStream(
            inputStream = streamingTooBig,
            rawDisplayName = "stream_overflow.bin",
            mimeType = "application/octet-stream",
            reportedSizeBytes = null,
        )
        assertTrue(streamResult.isFailure)
        assertTrue(streamResult.exceptionOrNull()?.message.orEmpty().contains("25 MB"))
        // Temp and target files must be cleaned up on failure
        assertTrue(manager.incomingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cleansUpOnlyUnreferencedFilesInIncomingDir() {
        val workspaceDir = tempFolder.newFolder("workspace_cleanup")
        val manager = AttachmentStagingManager(workspaceDir)

        val kept = manager.stageStream(
            inputStream = ByteArrayInputStream("keep".toByteArray()),
            rawDisplayName = "keep.png",
            mimeType = "image/png",
        ).getOrThrow()
        val orphan = manager.stageStream(
            inputStream = ByteArrayInputStream("drop".toByteArray()),
            rawDisplayName = "orphan.txt",
            mimeType = "text/plain",
        ).getOrThrow()

        assertTrue(kept.isImage)
        assertFalse(orphan.isImage)

        val deletedCount = manager.cleanupUnreferencedFiles(setOf(kept.localPath))
        assertEquals(1, deletedCount)
        assertTrue(File(kept.localPath).exists())
        assertFalse(File(orphan.localPath).exists())
    }

    @Test
    fun formatsFileSizesReadably() {
        assertEquals("512 B", AttachmentStagingManager.formatFileSize(512))
        assertEquals("2.0 KB", AttachmentStagingManager.formatFileSize(2048))
        assertEquals("1.5 MB", AttachmentStagingManager.formatFileSize(1536L * 1024L))
    }
}
