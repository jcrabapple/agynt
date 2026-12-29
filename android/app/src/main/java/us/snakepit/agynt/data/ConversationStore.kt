package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.acp.TimelineItem
import java.time.Instant

/**
 * Thread-safe SQLite repository for conversations, timeline messages, and composer drafts.
 */
class ConversationStore(
    private val dbHelper: AgyntDbHelper,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    data class SyncMessagesResult(
        val inserted: Int,
        val updated: Int,
        val deleted: Int,
    ) {
        val totalWrites: Int get() = inserted + updated + deleted
    }

    private data class MessageRowFingerprint(
        val hash1: Long,
        val hash2: Long,
        val primaryLength: Int,
        val secondaryLength: Int,
    )

    private val lock = Any()
    private val persistedMessageHashes = mutableMapOf<String, MutableList<MessageRowFingerprint>>()

    fun clearCaches() = synchronized(lock) {
        persistedMessageHashes.clear()
    }

    fun upsertConversation(record: ConversationRecord) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val updateValues = ContentValues().apply {
            put("mode", record.mode)
            put("host_id", record.hostId)
            put("project_id", record.projectId)
            put("acp_session_id", record.acpSessionId)
            put("workspace_path", record.workspacePath)
            put("title", record.title)
            put("preview", record.preview)
            put("status", record.status)
            put("model_id", record.modelId)
            put("thought_level", record.thoughtLevel)
            put("agent_id", record.agentId)
            put("parent_conversation_id", record.parentConversationId)
            put("is_pinned", if (record.isPinned) 1 else 0)
            put("updated_at", record.updatedAt)
            put("created_at", record.createdAt)
        }
        db.beginTransaction()
        try {
            val updated = db.update(
                "conversations",
                updateValues,
                "conversation_id = ?",
                arrayOf(record.conversationId),
            )
            if (updated == 0) {
                val insertValues = ContentValues(updateValues).apply {
                    put("conversation_id", record.conversationId)
                }
                db.insert("conversations", null, insertValues)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getConversation(conversationId: String): ConversationRecord? = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM conversations WHERE conversation_id = ? LIMIT 1",
            arrayOf(conversationId),
        ).use { c ->
            if (c.moveToFirst()) c.toConversationRecord() else null
        }
    }

    fun listConversations(mode: String? = null): List<ConversationRecord> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val sql = if (mode != null) {
            "SELECT * FROM conversations WHERE mode = ? ORDER BY is_pinned DESC, updated_at DESC"
        } else {
            "SELECT * FROM conversations ORDER BY is_pinned DESC, updated_at DESC"
        }
        val args = if (mode != null) arrayOf(mode) else emptyArray()
        val out = mutableListOf<ConversationRecord>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(c.toConversationRecord())
            }
        }
        out
    }

    fun updateTitle(conversationId: String, title: String) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("title", title.trim().ifEmpty { "New Chat" })
            put("updated_at", nowIso())
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun setPinned(conversationId: String, pinned: Boolean) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("is_pinned", if (pinned) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteConversation(conversationId: String): Unit = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
            db.delete("conversations", "conversation_id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
            persistedMessageHashes.remove(conversationId)
        } finally {
            db.endTransaction()
        }
    }

    fun replaceMessages(conversationId: String, items: List<TimelineItem>): Unit = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val ts = nowIso()
        persistedMessageHashes.remove(conversationId)
        db.beginTransaction()
        try {
            db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
            items.forEachIndexed { idx, item ->
                val (role, content, meta) = encodeTimelineItem(item)
                val values = ContentValues().apply {
                    put("conversation_id", conversationId)
                    put("seq", idx + 1)
                    put("role", role)
                    put("content_markdown", content)
                    put("metadata_json", meta.toString())
                    put("created_at", ts)
                }
                db.insert("messages", null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun syncMessages(conversationId: String, items: List<TimelineItem>): SyncMessagesResult = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val newHashes = items.map { fingerprintTimelineItem(it) }

        var cached = persistedMessageHashes[conversationId]
        var forceFullRewrite = false
        if (cached == null) {
            val loaded = mutableListOf<MessageRowFingerprint>()
            var contiguous = true
            var expectedSeq = 1
            db.rawQuery(
                "SELECT seq, role, content_markdown, metadata_json FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
                arrayOf(conversationId),
            ).use { c ->
                while (c.moveToNext()) {
                    val seq = c.getInt(0)
                    if (seq != expectedSeq) {
                        contiguous = false
                        break
                    }
                    val role = c.getString(1)
                    val content = c.getString(2)
                    val metaRaw = c.getString(3)
                    loaded.add(fingerprintTimelineItem(decodeTimelineItem(seq, role, content, metaRaw)))
                    expectedSeq++
                }
            }
            if (contiguous) {
                cached = loaded
                persistedMessageHashes[conversationId] = loaded
            } else {
                forceFullRewrite = true
            }
        }

        if (forceFullRewrite) {
            val ts = nowIso()
            var inserted = 0
            var deleted = 0
            db.beginTransaction()
            try {
                deleted = db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
                items.forEachIndexed { idx, item ->
                    val (role, content, meta) = encodeTimelineItem(item)
                    val values = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("seq", idx + 1)
                        put("role", role)
                        put("content_markdown", content)
                        put("metadata_json", meta.toString())
                        put("created_at", ts)
                    }
                    db.insert("messages", null, values)
                    inserted++
                }
                db.setTransactionSuccessful()
                persistedMessageHashes[conversationId] = newHashes.toMutableList()
            } finally {
                db.endTransaction()
            }
            return@synchronized SyncMessagesResult(inserted = inserted, updated = 0, deleted = deleted)
        }

        val existing = cached!!
        val existingSize = existing.size
        val newSize = newHashes.size
        val commonSize = minOf(existingSize, newSize)

        val changedIndices = mutableListOf<Int>()
        for (i in 0 until commonSize) {
            if (existing[i] != newHashes[i]) {
                changedIndices.add(i)
            }
        }
        val hasAppends = newSize > existingSize
        val hasTruncate = newSize < existingSize

        if (changedIndices.isEmpty() && !hasAppends && !hasTruncate) {
            return@synchronized SyncMessagesResult(inserted = 0, updated = 0, deleted = 0)
        }

        val ts = nowIso()
        var inserted = 0
        var updated = 0
        var deleted = 0

        db.beginTransaction()
        try {
            for (idx in changedIndices) {
                val item = items[idx]
                val seq = idx + 1
                val (role, content, meta) = encodeTimelineItem(item)
                val values = ContentValues().apply {
                    put("role", role)
                    put("content_markdown", content)
                    put("metadata_json", meta.toString())
                }
                val rowsAffected = db.update(
                    "messages",
                    values,
                    "conversation_id = ? AND seq = ?",
                    arrayOf(conversationId, seq.toString()),
                )
                if (rowsAffected > 0) {
                    updated += rowsAffected
                } else {
                    val insertValues = ContentValues(values).apply {
                        put("conversation_id", conversationId)
                        put("seq", seq)
                        put("created_at", ts)
                    }
                    db.insert("messages", null, insertValues)
                    inserted++
                }
            }

            if (hasAppends) {
                for (idx in existingSize until newSize) {
                    val item = items[idx]
                    val (role, content, meta) = encodeTimelineItem(item)
                    val values = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("seq", idx + 1)
                        put("role", role)
                        put("content_markdown", content)
                        put("metadata_json", meta.toString())
                        put("created_at", ts)
                    }
                    db.insert("messages", null, values)
                    inserted++
                }
            }

            if (hasTruncate) {
                deleted = if (newSize == 0) {
                    db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
                } else {
                    db.delete(
                        "messages",
                        "conversation_id = ? AND seq > ?",
                        arrayOf(conversationId, newSize.toString()),
                    )
                }
            }

            db.setTransactionSuccessful()
            persistedMessageHashes[conversationId] = newHashes.toMutableList()
        } catch (t: Throwable) {
            persistedMessageHashes.remove(conversationId)
            throw t
        } finally {
            db.endTransaction()
        }
        SyncMessagesResult(inserted = inserted, updated = updated, deleted = deleted)
    }

    fun loadMessages(conversationId: String): List<TimelineItem> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<TimelineItem>()
        val fingerprints = mutableListOf<MessageRowFingerprint>()
        var contiguous = true
        var expectedSeq = 1
        db.rawQuery(
            "SELECT seq, role, content_markdown, metadata_json FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                val seq = c.getInt(0)
                val role = c.getString(1)
                val content = c.getString(2)
                val metaRaw = c.getString(3)
                val item = decodeTimelineItem(seq, role, content, metaRaw)
                out.add(item)
                if (contiguous) {
                    if (seq == expectedSeq) {
                        fingerprints.add(fingerprintTimelineItem(item))
                        expectedSeq++
                    } else {
                        contiguous = false
                    }
                }
            }
        }
        if (contiguous) {
            persistedMessageHashes[conversationId] = fingerprints
        }
        out
    }

    fun saveDraft(conversationId: String, text: String) = synchronized(lock) {
        if (text.isEmpty()) {
            clearDraft(conversationId)
            return@synchronized
        }
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("draft_text", text)
            put("attachments_json", "[]")
            put("updated_at", nowIso())
        }
        db.insertWithOnConflict(
            "composer_drafts",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun loadDraft(conversationId: String): String = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT draft_text FROM composer_drafts WHERE conversation_id = ? LIMIT 1",
            arrayOf(conversationId),
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else ""
        }
    }

    fun clearDraft(conversationId: String) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
    }

    private fun fingerprintTimelineItem(item: TimelineItem): MessageRowFingerprint {
        var h1 = FNV1A_OFFSET_BASIS
        var h2 = ALT_OFFSET_BASIS
        fun mixString(s: String) {
            h1 = (h1 xor 0xFFL) * FNV1A_PRIME
            h2 = h2 * 31L + s.length
            for (i in s.indices) {
                val ch = s[i].code.toLong()
                h1 = (h1 xor ch) * FNV1A_PRIME
                h2 = (h2 * 131L) + ch
            }
        }
        return when (item) {
            is TimelineItem.UserMessage -> {
                mixString("user")
                mixString(item.id)
                mixString(item.text)
                MessageRowFingerprint(h1, h2, item.text.length, item.id.length)
            }
            is TimelineItem.AssistantMessage -> {
                mixString("assistant")
                mixString(item.id)
                mixString(item.text)
                MessageRowFingerprint(h1, h2, item.text.length, item.id.length)
            }
            is TimelineItem.ThoughtBlock -> {
                mixString("thought")
                mixString(item.id)
                mixString(item.text)
                MessageRowFingerprint(h1, h2, item.text.length, item.id.length)
            }
            is TimelineItem.ToolCallBlock -> {
                mixString("tool")
                mixString(item.id)
                mixString(item.toolCallId)
                mixString(item.title)
                mixString(item.kind)
                mixString(item.status)
                mixString(item.detail)
                MessageRowFingerprint(h1, h2, item.detail.length, item.status.length + item.title.length)
            }
            is TimelineItem.SystemNotice -> {
                mixString("system")
                mixString(item.id)
                mixString(item.message)
                mixString(if (item.isError) "1" else "0")
                MessageRowFingerprint(h1, h2, item.message.length, if (item.isError) 1 else 0)
            }
            is TimelineItem.HandoffCard -> {
                mixString("handoff")
                mixString(item.id)
                mixString(item.targetConversationId)
                mixString(item.hostLabel)
                mixString(item.workspacePath)
                mixString(item.promptPreview)
                mixString(item.status)
                MessageRowFingerprint(h1, h2, item.promptPreview.length, item.status.length)
            }
        }
    }

    private fun encodeTimelineItem(item: TimelineItem): Triple<String, String, JsonObject> = when (item) {
        is TimelineItem.UserMessage -> Triple(
            "user",
            item.text,
            buildJsonObject { put("id", item.id) },
        )
        is TimelineItem.AssistantMessage -> Triple(
            "assistant",
            item.text,
            buildJsonObject { put("id", item.id) },
        )
        is TimelineItem.ThoughtBlock -> Triple(
            "thought",
            item.text,
            buildJsonObject { put("id", item.id) },
        )
        is TimelineItem.ToolCallBlock -> Triple(
            "tool",
            item.detail,
            buildJsonObject {
                put("id", item.id)
                put("toolCallId", item.toolCallId)
                put("title", item.title)
                put("kind", item.kind)
                put("status", item.status)
            },
        )
        is TimelineItem.SystemNotice -> Triple(
            "system",
            item.message,
            buildJsonObject {
                put("id", item.id)
                put("isError", item.isError)
            },
        )
        is TimelineItem.HandoffCard -> Triple(
            "handoff",
            item.promptPreview,
            buildJsonObject {
                put("id", item.id)
                put("targetConversationId", item.targetConversationId)
                put("hostLabel", item.hostLabel)
                put("workspacePath", item.workspacePath)
                put("status", item.status)
            },
        )
    }

    private fun decodeTimelineItem(
        seq: Int,
        role: String,
        content: String,
        metaRaw: String,
    ): TimelineItem {
        val meta = runCatching { json.parseToJsonElement(metaRaw).jsonObject }
            .getOrDefault(buildJsonObject {})
        val id = meta["id"]?.jsonPrimitive?.contentOrNull ?: "m_$seq"
        return when (role) {
            "user" -> TimelineItem.UserMessage(id = id, text = content)
            "assistant" -> TimelineItem.AssistantMessage(id = id, text = content)
            "thought" -> TimelineItem.ThoughtBlock(id = id, text = content)
            "tool" -> TimelineItem.ToolCallBlock(
                id = id,
                toolCallId = meta["toolCallId"]?.jsonPrimitive?.contentOrNull ?: "tc_$seq",
                title = meta["title"]?.jsonPrimitive?.contentOrNull ?: "Tool call",
                kind = meta["kind"]?.jsonPrimitive?.contentOrNull ?: "other",
                status = meta["status"]?.jsonPrimitive?.contentOrNull ?: "completed",
                detail = content,
            )
            "handoff" -> TimelineItem.HandoffCard(
                id = id,
                targetConversationId = meta["targetConversationId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                hostLabel = meta["hostLabel"]?.jsonPrimitive?.contentOrNull ?: "Remote host",
                workspacePath = meta["workspacePath"]?.jsonPrimitive?.contentOrNull ?: "~",
                promptPreview = content,
                status = meta["status"]?.jsonPrimitive?.contentOrNull ?: "started",
            )
            else -> TimelineItem.SystemNotice(
                id = id,
                message = content,
                isError = meta["isError"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }

    private fun Cursor.toConversationRecord(): ConversationRecord = ConversationRecord(
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        mode = getString(getColumnIndexOrThrow("mode")),
        hostId = getStringOrNull("host_id"),
        projectId = getStringOrNull("project_id"),
        acpSessionId = getStringOrNull("acp_session_id"),
        workspacePath = getString(getColumnIndexOrThrow("workspace_path")),
        title = getString(getColumnIndexOrThrow("title")),
        preview = getString(getColumnIndexOrThrow("preview")),
        status = getString(getColumnIndexOrThrow("status")),
        modelId = getStringOrNull("model_id"),
        thoughtLevel = getStringOrNull("thought_level"),
        agentId = getStringOrNull("agent_id"),
        parentConversationId = getStringOrNull("parent_conversation_id"),
        isPinned = getInt(getColumnIndexOrThrow("is_pinned")) != 0,
        updatedAt = getString(getColumnIndexOrThrow("updated_at")),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    companion object {
        private const val FNV1A_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325
        private const val FNV1A_PRIME = 1099511628211L // 0x100000001b3
        private const val ALT_OFFSET_BASIS = 1125899906842597L

        fun nowIso(): String = Instant.now().toString()
    }
}
