package us.snakepit.agynt

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.ShareAttachmentIngestor
import us.snakepit.agynt.service.SharePromptFormatter
import java.io.File
import java.nio.file.Files

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ShareAttachmentIngestorTest {

    private lateinit var providerRoot: File

    @Before
    fun setUp() {
        providerRoot = Files.createTempDirectory("agynt-fake-provider").toFile()
        FakeShareContentProvider.reset(providerRoot)
        Robolectric.setupContentProvider(FakeShareContentProvider::class.java, FakeShareContentProvider.AUTHORITY)
    }

    @Test
    fun ingestsMultipleUrisWithMetadataAndDeduplicatesNames() {
        val workspace = Files.createTempDirectory("agynt-share-ws").toFile()
        try {
            val photo1Bytes = ByteArray(1024) { (it % 251).toByte() }
            val photo2Bytes = ByteArray(512) { ((it * 3) % 251).toByte() }
            val pdfBytes = "%PDF-1.4\nhello budget".toByteArray()

            val uri1 = FakeShareContentProvider.register(
                id = "1",
                displayName = "whiteboard-notes.jpg",
                mimeType = "image/jpeg",
                bytes = photo1Bytes,
            )
            val uri2 = FakeShareContentProvider.register(
                id = "2",
                displayName = "whiteboard-notes.jpg",
                mimeType = "image/jpeg",
                bytes = photo2Bytes,
            )
            val uri3 = FakeShareContentProvider.register(
                id = "3",
                displayName = "q1-budget.pdf",
                mimeType = "application/pdf",
                bytes = pdfBytes,
            )

            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val ingestor = ShareAttachmentIngestor(workspaceDir = workspace)
            val result = ingestor.ingest(
                contentResolver = context.contentResolver,
                shareId = "shr_abcd1234",
                uris = listOf(uri1, uri2, uri3),
                fallbackMimeType = "*/*",
            )

            assertTrue(result.warnings.isEmpty())
            assertEquals(3, result.attachments.size)

            assertEquals("shared/shr_abcd1234/whiteboard-notes.jpg", result.attachments[0].relativePath)
            assertEquals("/root/agynt/shared/shr_abcd1234/whiteboard-notes.jpg", result.attachments[0].guestPath)
            assertEquals("image/jpeg", result.attachments[0].mimeType)
            assertEquals(1024L, result.attachments[0].sizeBytes)
            assertTrue(File(workspace, result.attachments[0].relativePath).readBytes().contentEquals(photo1Bytes))

            assertEquals("shared/shr_abcd1234/whiteboard-notes-2.jpg", result.attachments[1].relativePath)
            assertEquals(512L, result.attachments[1].sizeBytes)
            assertTrue(File(workspace, result.attachments[1].relativePath).readBytes().contentEquals(photo2Bytes))

            assertEquals("shared/shr_abcd1234/q1-budget.pdf", result.attachments[2].relativePath)
            assertEquals("application/pdf", result.attachments[2].mimeType)
            assertEquals(pdfBytes.size.toLong(), result.attachments[2].sizeBytes)
            assertTrue(File(workspace, result.attachments[2].relativePath).readBytes().contentEquals(pdfBytes))
        } finally {
            workspace.deleteRecursively()
            providerRoot.deleteRecursively()
        }
    }

    @Test
    fun sanitizesPathTraversalAndFallsBackToMimeExtension() {
        assertEquals(
            "passwd.txt",
            ShareAttachmentIngestor.sanitizeFilename("../../etc/passwd", "text/plain", 0),
        )
        assertEquals(
            "secret.pdf",
            ShareAttachmentIngestor.sanitizeFilename("..\\..\\windows\\secret", "application/pdf", 0),
        )
        assertEquals(
            "image-1.png",
            ShareAttachmentIngestor.sanitizeFilename("   ..   ", "image/png", 0),
        )
        assertEquals(
            "attachment-2.jpg",
            ShareAttachmentIngestor.sanitizeFilename(null, "image/jpeg", 1).replace("image-2", "attachment-2"),
        )
        assertEquals(
            "image-2.jpg",
            ShareAttachmentIngestor.sanitizeFilename(null, "image/jpeg", 1),
        )
        assertFalse(ShareAttachmentIngestor.sanitizeFilename("../../evil/../../../a.jpg", "image/jpeg", 0).contains(".."))
        assertFalse(ShareAttachmentIngestor.sanitizeFilename("../../evil/../../../a.jpg", "image/jpeg", 0).contains("/"))
    }

    @Test
    fun enforcesPerFileAndTotalByteLimitsAndKeepsValidSiblings() {
        val workspace = Files.createTempDirectory("agynt-share-limits").toFile()
        try {
            val valid1 = FakeShareContentProvider.register(
                id = "v1",
                displayName = "small1.txt",
                mimeType = "text/plain",
                bytes = ByteArray(600) { 'a'.code.toByte() },
            )
            // Exceeds per-file limit (1000 bytes) with unknown OpenableColumns.SIZE to verify streaming enforcement.
            val tooBigFile = FakeShareContentProvider.register(
                id = "big",
                displayName = "huge.bin",
                mimeType = "application/octet-stream",
                bytes = ByteArray(1500) { 'b'.code.toByte() },
                reportedSize = -1L,
            )
            // Fits per-file limit (700 <= 1000) but pushes total (600 + 700 = 1300 > 1200) over total cap.
            val exceedsTotal = FakeShareContentProvider.register(
                id = "tot",
                displayName = "second.txt",
                mimeType = "text/plain",
                bytes = ByteArray(700) { 'c'.code.toByte() },
                reportedSize = -1L,
            )
            // Still fits in remaining total budget (600 + 400 = 1000 <= 1200).
            val valid2 = FakeShareContentProvider.register(
                id = "v2",
                displayName = "small2.txt",
                mimeType = "text/plain",
                bytes = ByteArray(400) { 'd'.code.toByte() },
            )
            // Denied URI should emit warning without breaking valid siblings.
            val denied = FakeShareContentProvider.register(
                id = "denied",
                displayName = "locked.pdf",
                mimeType = "application/pdf",
                bytes = ByteArray(100),
                throwSecurityOnOpen = true,
            )

            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val ingestor = ShareAttachmentIngestor(
                workspaceDir = workspace,
                maxFileBytes = 1000L,
                maxTotalBytes = 1200L,
            )
            val result = ingestor.ingest(
                contentResolver = context.contentResolver,
                shareId = "shr_lim12345",
                uris = listOf(valid1, tooBigFile, exceedsTotal, valid2, denied),
                fallbackMimeType = "*/*",
            )

            assertEquals(listOf("small1.txt", "small2.txt"), result.attachments.map { it.displayName })
            assertEquals(3, result.warnings.size)
            assertTrue(result.warnings[0].contains("per-file limit"))
            assertTrue(result.warnings[1].contains("total share limit"))
            assertTrue(result.warnings[2].contains("permission denied"))

            // Ensure rejected files were not left behind on disk.
            val shareDir = File(workspace, "shared/shr_lim12345")
            assertEquals(setOf("small1.txt", "small2.txt"), shareDir.list()?.toSet())
        } finally {
            workspace.deleteRecursively()
            providerRoot.deleteRecursively()
        }
    }

    @Test
    fun rejectsDisallowedUrisDuringIngestion() {
        val workspace = Files.createTempDirectory("agynt-share-sec").toFile()
        try {
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val ingestor = ShareAttachmentIngestor(workspaceDir = workspace)
            val result = ingestor.ingest(
                contentResolver = context.contentResolver,
                shareId = "shr_sec12345",
                uris = listOf(
                    Uri.parse("file:///etc/passwd"),
                    Uri.parse("content://us.snakepit.agynt.fileprovider/cache/x"),
                ),
            )
            assertTrue(result.attachments.isEmpty())
            assertEquals(2, result.warnings.size)
        } finally {
            workspace.deleteRecursively()
            providerRoot.deleteRecursively()
        }
    }

    @Test
    fun cleansPartialTargetFileOnRenameCopyFailureAndCleansStaleTempDirs() {
        val workspace = Files.createTempDirectory("agynt-share-cleanup").toFile()
        try {
            val sharedRoot = File(workspace, "shared").apply { mkdirs() }
            // Stale temp file and stale empty share dir (older than 24h) should be cleaned
            val staleTempFile = File(sharedRoot, ".agynt_share_orphan.tmp").apply {
                writeText("stale")
                setLastModified(1_000L)
            }
            val staleEmptyDir = File(sharedRoot, "shr_old_empty").apply {
                mkdirs()
                setLastModified(1_000L)
            }
            // Active/recent non-empty share dir must be preserved
            val recentValidDir = File(sharedRoot, "shr_recent_valid").apply { mkdirs() }
            val recentAttachment = File(recentValidDir, "keep.txt").apply { writeText("keep") }

            val uri = FakeShareContentProvider.register(
                id = "partial",
                displayName = "broken.txt",
                mimeType = "text/plain",
                bytes = "hello world".toByteArray(),
            )
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val ingestor = ShareAttachmentIngestor(
                workspaceDir = workspace,
                clockMs = { 100L * 60L * 60L * 1000L },
            )
            // Simulate partial write to targetFile followed by I/O failure during move/copy fallback
            ingestor.moveTempToTarget = { _, target ->
                target.writeText("partial-corrupt")
                throw java.io.IOException("Simulated disk full")
            }

            val result = ingestor.ingest(
                contentResolver = context.contentResolver,
                shareId = "shr_fail123",
                uris = listOf(uri),
            )

            assertTrue(result.attachments.isEmpty())
            assertEquals(1, result.warnings.size)
            assertTrue(result.warnings.first().contains("Simulated disk full"))
            assertFalse("Partial targetFile must be deleted on failure", File(sharedRoot, "shr_fail123/broken.txt").exists())
            assertFalse("Failed shareDir must be deleted when empty", File(sharedRoot, "shr_fail123").exists())
            assertFalse("Stale temp file must be removed", staleTempFile.exists())
            assertFalse("Stale empty dir must be removed", staleEmptyDir.exists())
            assertTrue("Recent valid attachment must be preserved", recentAttachment.exists())
        } finally {
            workspace.deleteRecursively()
            providerRoot.deleteRecursively()
        }
    }

    @Test
    fun symlinkedSharedRootReturnsWarningInsteadOfThrowingUncaught() {
        val workspace = Files.createTempDirectory("agynt-share-sym").toFile()
        val outside = Files.createTempDirectory("agynt-share-outside").toFile()
        try {
            Files.createSymbolicLink(File(workspace, "shared").toPath(), outside.toPath())
            val uri = FakeShareContentProvider.register(
                id = "sym1",
                displayName = "note.txt",
                mimeType = "text/plain",
                bytes = "hello".toByteArray(),
            )
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val ingestor = ShareAttachmentIngestor(workspaceDir = workspace)
            val result = ingestor.ingest(
                contentResolver = context.contentResolver,
                shareId = "shr_sym123",
                uris = listOf(uri),
            )
            assertTrue(result.attachments.isEmpty())
            assertEquals(1, result.warnings.size)
            assertTrue(result.warnings.first().contains("blocked", ignoreCase = true))
        } finally {
            workspace.deleteRecursively()
            outside.deleteRecursively()
            providerRoot.deleteRecursively()
        }
    }

    @Test
    fun formatsAskPromptAndNoteMarkdownWithWorkspacePathsAndZeroContentUris() {
        val payload = PendingSharePayload(
            shareId = "shr_11223344",
            subject = "Product Sync",
            text = "Notes from product sync and updated numbers.",
            mimeType = "*/*",
            uris = listOf(
                Uri.parse("content://com.example.gallery/media/1"),
                Uri.parse("content://com.example.docs/doc/2"),
            ),
            attachments = listOf(
                us.snakepit.agynt.service.SharedAttachment(
                    relativePath = "shared/shr_11223344/whiteboard-notes.jpg",
                    displayName = "whiteboard-notes.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 1_887_436L,
                ),
                us.snakepit.agynt.service.SharedAttachment(
                    relativePath = "shared/shr_11223344/q1-budget.pdf",
                    displayName = "q1-budget.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 430_080L,
                ),
            ),
        )

        val prompt = SharePromptFormatter.buildAskPrompt(
            payload = payload,
            instruction = "Extract the action items.",
        )
        assertTrue(prompt.contains("Extract the action items."))
        assertTrue(prompt.contains("Product Sync"))
        assertTrue(prompt.contains("Notes from product sync and updated numbers."))
        assertTrue(prompt.contains("/root/agynt/shared/shr_11223344/whiteboard-notes.jpg"))
        assertTrue(prompt.contains("/root/agynt/shared/shr_11223344/q1-budget.pdf"))
        assertFalse(prompt.contains("content://"))

        val note = SharePromptFormatter.buildNoteMarkdown(payload)
        assertTrue(note.contains("# Product Sync"))
        assertTrue(note.contains("[whiteboard-notes.jpg](../shared/shr_11223344/whiteboard-notes.jpg)"))
        assertTrue(note.contains("[q1-budget.pdf](../shared/shr_11223344/q1-budget.pdf)"))
        assertFalse(note.contains("content://"))

        val mixedChips = SharePromptFormatter.quickPromptsFor(payload)
        assertEquals("Extract action items", mixedChips.first().label)
    }

    @Test
    fun providesContextualPromptChipsForStackTracesUrlsAndGeneralText() {
        val stackPayload = PendingSharePayload(
            text = "FATAL EXCEPTION: main\njava.lang.NullPointerException: missing extra\n\tat us.snakepit.agynt.MainActivity.onCreate(MainActivity.kt:55)",
        )
        val stackChips = SharePromptFormatter.quickPromptsFor(stackPayload)
        assertEquals(listOf("Debug trace", "Explain root cause", "Summarize"), stackChips.map { it.label })
        assertTrue(SharePromptFormatter.defaultInstructionFor(stackPayload).contains("root cause", ignoreCase = true))

        val urlPayload = PendingSharePayload(
            text = "https://github.com/jcrabapple/agynt/issues/412",
            subject = "Issue #412",
        )
        val urlChips = SharePromptFormatter.quickPromptsFor(urlPayload)
        assertEquals(listOf("Review link", "Summarize", "Extract action items"), urlChips.map { it.label })

        val textPayload = PendingSharePayload(
            text = "Let's finalize the release checklist before Friday afternoon.",
        )
        val textChips = SharePromptFormatter.quickPromptsFor(textPayload)
        assertEquals(listOf("Summarize", "Extract action items", "Draft reply"), textChips.map { it.label })
    }

    @Test
    fun adaptsQuickPromptsForEditableAndReadOnlyProcessTextPayloads() {
        val editablePayload = PendingSharePayload(
            text = "hey team just wanted to check if deploy went thru ok",
            isProcessText = true,
            isReadOnly = false,
        )
        val editableChips = SharePromptFormatter.quickPromptsFor(editablePayload)
        assertEquals(listOf("Polish", "Shorten", "Fix grammar", "Translate"), editableChips.map { it.label })

        val readOnlyTracePayload = PendingSharePayload(
            text = "FATAL EXCEPTION: main\njava.lang.NullPointerException: missing\n\tat us.snakepit.agynt.App.run(App.kt:10)",
            isProcessText = true,
            isReadOnly = true,
        )
        val readOnlyTraceChips = SharePromptFormatter.quickPromptsFor(readOnlyTracePayload)
        assertEquals(listOf("Debug trace", "Explain root cause", "Summarize"), readOnlyTraceChips.map { it.label })

        val readOnlyTextPayload = PendingSharePayload(
            text = "Quarterly infrastructure migration summary and risk matrix.",
            isProcessText = true,
            isReadOnly = true,
        )
        val readOnlyTextChips = SharePromptFormatter.quickPromptsFor(readOnlyTextPayload)
        assertEquals(listOf("Explain", "Summarize", "Extract action items"), readOnlyTextChips.map { it.label })

        val noteMd = SharePromptFormatter.buildProcessTextNoteMarkdown(
            payload = editablePayload,
            responseText = "Hi team, checking in to confirm whether tonight's deploy succeeded.",
        )
        assertTrue(noteMd.contains("## Original Selection"))
        assertTrue(noteMd.contains("## Agynt Response"))
        assertTrue(noteMd.contains("tonight's deploy succeeded"))

        val escalation = SharePromptFormatter.buildEscalationPrompt(
            payload = editablePayload,
            instruction = editableChips.first().prompt,
            responseText = "Hi team, checking in to confirm whether tonight's deploy succeeded.",
        )
        assertTrue(escalation.contains("Previous inline response:"))
        assertTrue(escalation.contains("tonight's deploy succeeded"))
    }

    class FakeShareContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val entry = entries[uri.lastPathSegment] ?: return null
            val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val cursor = MatrixCursor(cols)
            val row: Array<Any?> = Array(cols.size) { idx ->
                when (cols[idx]) {
                    OpenableColumns.DISPLAY_NAME -> entry.displayName
                    OpenableColumns.SIZE -> entry.reportedSize
                    else -> null
                }
            }
            cursor.addRow(row)
            return cursor
        }

        override fun getType(uri: Uri): String? = entries[uri.lastPathSegment]?.mimeType

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val entry = entries[uri.lastPathSegment] ?: return null
            if (entry.throwSecurityOnOpen) {
                throw SecurityException("Permission revoked")
            }
            return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        data class Entry(
            val file: File,
            val displayName: String?,
            val mimeType: String?,
            val reportedSize: Long?,
            val throwSecurityOnOpen: Boolean,
        )

        companion object {
            const val AUTHORITY = "com.example.testshare.provider"
            private var rootDir: File? = null
            private val entries = mutableMapOf<String, Entry>()

            fun reset(dir: File) {
                rootDir = dir
                entries.clear()
            }

            fun register(
                id: String,
                displayName: String?,
                mimeType: String?,
                bytes: ByteArray,
                reportedSize: Long? = bytes.size.toLong(),
                throwSecurityOnOpen: Boolean = false,
            ): Uri {
                val file = File(rootDir!!, "item_$id.bin").apply { writeBytes(bytes) }
                entries[id] = Entry(file, displayName, mimeType, reportedSize, throwSecurityOnOpen)
                return Uri.parse("content://$AUTHORITY/items/$id")
            }
        }
    }
}
