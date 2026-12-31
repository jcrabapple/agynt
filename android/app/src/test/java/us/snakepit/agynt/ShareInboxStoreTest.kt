package us.snakepit.agynt

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.service.SharedAttachment

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ShareInboxStoreTest {

    @Test
    fun migratesV2DatabaseToV3AndPreservesLegacyRows() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create a schema version 2 database with a legacy share_inbox row lacking attachments_json.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2Db ->
            v2Db.execSQL(
                """
                CREATE TABLE share_inbox (
                    share_id             TEXT PRIMARY KEY,
                    subject              TEXT,
                    text_content         TEXT NOT NULL DEFAULT '',
                    mime_type            TEXT,
                    source_uri           TEXT,
                    saved_note_path      TEXT,
                    consumed             INTEGER NOT NULL DEFAULT 0,
                    created_at           TEXT NOT NULL
                )
                """.trimIndent(),
            )
            v2Db.execSQL(
                """
                INSERT INTO share_inbox (share_id, subject, text_content, mime_type, source_uri, saved_note_path, consumed, created_at)
                VALUES ('shr_legacy01', 'Old Share', 'Legacy clipping', 'text/plain', 'content://legacy.provider/item/9', NULL, 0, '2026-12-01T10:00:00Z')
                """.trimIndent(),
            )
            v2Db.version = 2
        }

        val helper = AgyntDbHelper(context)
        try {
            val db = helper.writableDatabase
            assertEquals(AgyntDbHelper.SCHEMA_VERSION, db.version)

            val store = ShareInboxStore(helper)
            val newAttachments = listOf(
                SharedAttachment(
                    relativePath = "shared/shr_new00001/whiteboard-notes.jpg",
                    displayName = "whiteboard-notes.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 1_843_200L,
                ),
                SharedAttachment(
                    relativePath = "shared/shr_new00001/q1-budget.pdf",
                    displayName = "q1-budget.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 430_080L,
                ),
            )
            store.addShare(
                shareId = "shr_new00001",
                subject = "Product Sync",
                textContent = "Notes from product sync",
                mimeType = "*/*",
                sourceUri = null,
                attachments = newAttachments,
            )

            val recent = store.listRecent(10)
            assertEquals(2, recent.size)

            val newest = recent.first { it.shareId == "shr_new00001" }
            assertEquals(2, newest.attachments.size)
            assertEquals("shared/shr_new00001/whiteboard-notes.jpg", newest.attachments[0].relativePath)
            assertEquals("q1-budget.pdf", newest.attachments[1].displayName)

            val legacy = recent.first { it.shareId == "shr_legacy01" }
            assertEquals("Old Share", legacy.subject)
            assertTrue(legacy.attachments.isEmpty())

            // Verify shareInboxList formatting outputs guest workspace paths and never exposes content:// URIs.
            val formatted = AndroidPhoneToolBackend.formatShareInboxRecords(recent)
            assertTrue(formatted.contains("/root/agynt/shared/shr_new00001/whiteboard-notes.jpg"))
            assertTrue(formatted.contains("whiteboard-notes.jpg"))
            assertTrue(formatted.contains("/root/agynt/shared/shr_new00001/q1-budget.pdf"))
            assertTrue(formatted.contains("q1-budget.pdf"))
            assertFalse(formatted.contains("content://"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun filtersUnconsumedSharesWhenUnconsumedOnlyIsTrue() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbFile = context.getDatabasePath(AgyntDbHelper.DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val helper = AgyntDbHelper(context)
        try {
            val store = ShareInboxStore(helper)
            store.addShare(
                shareId = "shr_queued_1",
                subject = "Queued Link",
                textContent = "https://example.com/queued",
            )
            store.addShare(
                shareId = "shr_consumed_2",
                subject = "Consumed Trace",
                textContent = "NullPointerException: boom",
            )
            store.markConsumed("shr_consumed_2")
            store.addShare(
                shareId = "shr_saved_3",
                subject = "Saved Note",
                textContent = "Remember this snippet",
            )
            store.markSavedToNote("shr_saved_3", "notes/saved.md")

            val allItems = store.listRecent(limit = 10, unconsumedOnly = false)
            assertEquals(3, allItems.size)

            val unconsumed = store.listRecent(limit = 10, unconsumedOnly = true)
            assertEquals(1, unconsumed.size)
            assertEquals("shr_queued_1", unconsumed.first().shareId)
            assertFalse(unconsumed.first().consumed)
        } finally {
            helper.close()
        }
    }
}
