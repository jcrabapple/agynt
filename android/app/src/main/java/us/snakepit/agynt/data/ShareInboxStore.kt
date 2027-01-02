package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import us.snakepit.agynt.service.SharedAttachment
import java.util.UUID

data class ShareInboxRecord(
    val shareId: String,
    val subject: String?,
    val textContent: String,
    val mimeType: String?,
    val sourceUri: String?,
    val savedNotePath: String?,
    val consumed: Boolean,
    val createdAt: String,
    val attachments: List<SharedAttachment> = emptyList(),
)

class ShareInboxStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }
    private val json = Json { ignoreUnknownKeys = true }

    fun addShare(
        subject: String?,
        textContent: String,
        mimeType: String? = null,
        sourceUri: String? = null,
        attachments: List<SharedAttachment> = emptyList(),
        shareId: String = newShareId(),
    ): ShareInboxRecord = withDbLock {
        val db = dbHelper.writableDatabase
        val record = ShareInboxRecord(
            shareId = shareId,
            subject = subject?.trim()?.ifEmpty { null },
            textContent = textContent.trim(),
            mimeType = mimeType,
            sourceUri = sourceUri,
            savedNotePath = null,
            consumed = false,
            createdAt = ConversationStore.nowIso(),
            attachments = attachments,
        )
        val values = ContentValues().apply {
            put("share_id", record.shareId)
            put("subject", record.subject)
            put("text_content", record.textContent)
            put("mime_type", record.mimeType)
            put("source_uri", record.sourceUri)
            put("saved_note_path", record.savedNotePath)
            put("consumed", 0)
            put("created_at", record.createdAt)
            put("attachments_json", json.encodeToString(record.attachments))
        }
        db.insertWithOnConflict("share_inbox", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        record
    }

    fun listRecent(limit: Int = 20, unconsumedOnly: Boolean = false): List<ShareInboxRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val safeLimit = limit.coerceIn(1, 100)
        val out = mutableListOf<ShareInboxRecord>()
        val sql = if (unconsumedOnly) {
            "SELECT share_id, subject, text_content, mime_type, source_uri, saved_note_path, consumed, created_at, attachments_json FROM share_inbox WHERE consumed = 0 ORDER BY created_at DESC LIMIT ?"
        } else {
            "SELECT share_id, subject, text_content, mime_type, source_uri, saved_note_path, consumed, created_at, attachments_json FROM share_inbox ORDER BY created_at DESC LIMIT ?"
        }
        db.rawQuery(
            sql,
            arrayOf(safeLimit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val rawAttachments = if (c.isNull(8)) "[]" else c.getString(8)
                val parsedAttachments = runCatching {
                    json.decodeFromString<List<SharedAttachment>>(rawAttachments)
                }.getOrDefault(emptyList())
                out.add(
                    ShareInboxRecord(
                        shareId = c.getString(0),
                        subject = if (c.isNull(1)) null else c.getString(1),
                        textContent = c.getString(2),
                        mimeType = if (c.isNull(3)) null else c.getString(3),
                        sourceUri = if (c.isNull(4)) null else c.getString(4),
                        savedNotePath = if (c.isNull(5)) null else c.getString(5),
                        consumed = c.getInt(6) != 0,
                        createdAt = c.getString(7),
                        attachments = parsedAttachments,
                    ),
                )
            }
        }
        out
    }

    fun markSavedToNote(shareId: String, notePath: String) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("saved_note_path", notePath)
            put("consumed", 1)
        }
        db.update("share_inbox", values, "share_id = ?", arrayOf(shareId))
    }

    fun markConsumed(shareId: String) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("consumed", 1) }
        db.update("share_inbox", values, "share_id = ?", arrayOf(shareId))
    }

    companion object {
        fun newShareId(): String = "shr_${UUID.randomUUID().toString().take(8)}"
    }
}
