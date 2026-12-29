package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.acp.TimelineItem
import java.time.Instant

data class ComposerDraft(
    val text: String = "",
    val attachments: List<ComposerAttachment> = emptyList(),
)

/**
 * Thread-safe SQLite repository for conversations, timeline messages, and composer drafts.
 */
class ConversationStore(
    private val dbHelper: AgyntDbHelper,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val lock = Any()

    fun upsertConversation(record: ConversationRecord) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("conversation_id", record.conversationId)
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
        db.insertWithOnConflict(
            "conversations",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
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

    fun deleteConversation(conversationId: String) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
            db.delete("conversations", "conversation_id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun replaceMessages(conversationId: String, items: List<TimelineItem>) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        val ts = nowIso()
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

    fun loadMessages(conversationId: String): List<TimelineItem> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<TimelineItem>()
        db.rawQuery(
            "SELECT seq, role, content_markdown, metadata_json FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                val seq = c.getInt(0)
                val role = c.getString(1)
                val content = c.getString(2)
                val metaRaw = c.getString(3)
                out.add(decodeTimelineItem(seq, role, content, metaRaw))
            }
        }
        out
    }

    fun saveDraft(
        conversationId: String,
        text: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ) = synchronized(lock) {
        if (text.isEmpty() && attachments.isEmpty()) {
            clearDraft(conversationId)
            return@synchronized
        }
        val attachmentsJson = if (attachments.isEmpty()) {
            "[]"
        } else {
            json.encodeToString(ListSerializer(ComposerAttachment.serializer()), attachments)
        }
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("draft_text", text)
            put("attachments_json", attachmentsJson)
            put("updated_at", nowIso())
        }
        db.insertWithOnConflict(
            "composer_drafts",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun loadDraft(conversationId: String): String = loadComposerDraft(conversationId).text

    fun loadComposerDraft(conversationId: String): ComposerDraft = synchronized(lock) {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT draft_text, attachments_json FROM composer_drafts WHERE conversation_id = ? LIMIT 1",
            arrayOf(conversationId),
        ).use { c ->
            if (c.moveToFirst()) {
                val text = c.getString(0).orEmpty()
                val rawAttachments = c.getString(1).orEmpty()
                val attachments = decodeAttachments(rawAttachments)
                ComposerDraft(text = text, attachments = attachments)
            } else {
                ComposerDraft()
            }
        }
    }

    fun listReferencedAttachmentPaths(): Set<String> = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val paths = mutableSetOf<String>()
        db.rawQuery("SELECT attachments_json FROM composer_drafts", emptyArray()).use { c ->
            while (c.moveToNext()) {
                decodeAttachments(c.getString(0).orEmpty()).forEach { att ->
                    if (att.localPath.isNotBlank()) paths.add(att.localPath)
                }
            }
        }
        db.rawQuery("SELECT metadata_json FROM messages WHERE role = 'user'", emptyArray()).use { c ->
            while (c.moveToNext()) {
                val meta = runCatching { json.parseToJsonElement(c.getString(0).orEmpty()).jsonObject }.getOrNull()
                val attEl = meta?.get("attachments") ?: continue
                runCatching {
                    json.decodeFromJsonElement(ListSerializer(ComposerAttachment.serializer()), attEl)
                }.getOrDefault(emptyList()).forEach { att ->
                    if (att.localPath.isNotBlank()) paths.add(att.localPath)
                }
            }
        }
        paths
    }

    fun clearDraft(conversationId: String) = synchronized(lock) {
        val db = dbHelper.writableDatabase
        db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
    }

    private fun decodeAttachments(raw: String): List<ComposerAttachment> {
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(ComposerAttachment.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun encodeTimelineItem(item: TimelineItem): Triple<String, String, JsonObject> = when (item) {
        is TimelineItem.UserMessage -> Triple(
            "user",
            item.text,
            buildJsonObject {
                put("id", item.id)
                if (item.attachments.isNotEmpty()) {
                    put(
                        "attachments",
                        json.encodeToJsonElement(ListSerializer(ComposerAttachment.serializer()), item.attachments),
                    )
                }
            },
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
            "user" -> {
                val attachments = meta["attachments"]?.let { el ->
                    runCatching {
                        json.decodeFromJsonElement(ListSerializer(ComposerAttachment.serializer()), el)
                    }.getOrDefault(emptyList())
                }.orEmpty()
                TimelineItem.UserMessage(id = id, text = content, attachments = attachments)
            }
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
        fun nowIso(): String = Instant.now().toString()
    }
}
