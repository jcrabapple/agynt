package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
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
 * Thread-safe SQLite repository for conversations, timeline messages, full-text search, and composer drafts.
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
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "conversations",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            syncConversationHeaderIndex(db, record.conversationId, record.title, record.preview)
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
        val cleanTitle = title.trim().ifEmpty { "New Chat" }
        val values = ContentValues().apply {
            put("title", cleanTitle)
            put("updated_at", nowIso())
        }
        db.beginTransaction()
        try {
            val updated = db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
            if (updated > 0) {
                val preview = db.rawQuery(
                    "SELECT preview FROM conversations WHERE conversation_id = ? LIMIT 1",
                    arrayOf(conversationId),
                ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
                syncConversationHeaderIndex(db, conversationId, cleanTitle, preview)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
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
            db.delete("search_index", "conversation_id = ?", arrayOf(conversationId))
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
            db.delete("search_index", "conversation_id = ? AND message_seq > 0", arrayOf(conversationId))
            items.forEachIndexed { idx, item ->
                val seq = idx + 1
                val (role, content, meta) = encodeTimelineItem(item)
                val values = ContentValues().apply {
                    put("conversation_id", conversationId)
                    put("seq", seq)
                    put("role", role)
                    put("content_markdown", content)
                    put("metadata_json", meta.toString())
                    put("created_at", ts)
                }
                db.insert("messages", null, values)

                val searchableBody = extractSearchableBody(item)
                if (searchableBody.isNotBlank()) {
                    insertSearchIndexRow(db, conversationId, seq, role, "", searchableBody)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun searchConversations(
        query: String,
        modeFilter: ChatModeFilter = ChatModeFilter.ALL,
    ): List<ConversationSearchHit> = synchronized(lock) {
        val terms = FtsQuerySanitizer.extractTerms(query)
        val ftsQuery = FtsQuerySanitizer.buildFtsMatchQuery(query)
        if (terms.isEmpty() || ftsQuery.isEmpty()) return emptyList()

        val db = dbHelper.readableDatabase
        val allowedModes = modeFilter.allowedModes()

        val rows = runCatching {
            querySearchIndexFts(db, ftsQuery, allowedModes)
        }.getOrElse {
            querySearchFallbackLike(db, terms, allowedModes)
        }

        if (rows.isEmpty()) return emptyList()

        val grouped = linkedMapOf<String, MutableList<RawSearchRow>>()
        for (row in rows) {
            grouped.getOrPut(row.conversation.conversationId) { mutableListOf() }.add(row)
        }

        grouped.values.map { convRows ->
            val convo = convRows.first().conversation
            var totalMatches = 0
            var bestMessageRow: RawSearchRow? = null
            var bestPriority = Int.MIN_VALUE

            for (row in convRows) {
                val combinedText = if (row.messageSeq == 0) {
                    "${row.indexedTitle} ${row.indexedBody}".trim()
                } else {
                    row.indexedBody
                }
                val count = FtsQuerySanitizer.countOccurrences(combinedText, terms).coerceAtLeast(1)
                totalMatches += count

                if (row.messageSeq > 0) {
                    val priority = rolePriority(row.role) * 1000 + count
                    if (priority > bestPriority || (priority == bestPriority && bestMessageRow != null && row.messageSeq > bestMessageRow.messageSeq)) {
                        bestPriority = priority
                        bestMessageRow = row
                    }
                }
            }

            val snippetSource = when {
                bestMessageRow != null -> bestMessageRow.indexedBody
                convo.preview.isNotBlank() -> convo.preview
                else -> convo.title
            }
            val snippet = FtsQuerySanitizer.extractSnippet(
                plainText = stripMarkdownForSnippet(snippetSource),
                terms = terms,
                maxChars = 140,
            )

            ConversationSearchHit(
                conversation = convo,
                matchCount = totalMatches.coerceAtLeast(1),
                matchedMessageSeq = bestMessageRow?.messageSeq,
                snippet = snippet,
                matchedTerms = terms,
            )
        }.sortedWith(
            compareByDescending<ConversationSearchHit> { it.conversation.isPinned }
                .thenByDescending { it.conversation.updatedAt },
        )
    }

    private data class RawSearchRow(
        val conversation: ConversationRecord,
        val messageSeq: Int,
        val role: String,
        val indexedTitle: String,
        val indexedBody: String,
    )

    private fun querySearchIndexFts(
        db: SQLiteDatabase,
        ftsQuery: String,
        allowedModes: Set<String>?,
    ): List<RawSearchRow> {
        val args = mutableListOf(ftsQuery)
        val modeClause = if (allowedModes != null && allowedModes.isNotEmpty()) {
            val placeholders = allowedModes.joinToString(",") { "?" }
            args.addAll(allowedModes)
            "AND c.mode IN ($placeholders)"
        } else {
            ""
        }
        val sql = """
            SELECT
                search_index.message_seq AS fts_seq,
                search_index.role AS fts_role,
                search_index.title AS fts_title,
                search_index.body AS fts_body,
                c.*
            FROM search_index
            INNER JOIN conversations c ON c.conversation_id = search_index.conversation_id
            WHERE search_index MATCH ?
            $modeClause
        """.trimIndent()

        val out = mutableListOf<RawSearchRow>()
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RawSearchRow(
                        conversation = c.toConversationRecord(),
                        messageSeq = c.getInt(c.getColumnIndexOrThrow("fts_seq")),
                        role = c.getString(c.getColumnIndexOrThrow("fts_role")).orEmpty(),
                        indexedTitle = c.getString(c.getColumnIndexOrThrow("fts_title")).orEmpty(),
                        indexedBody = c.getString(c.getColumnIndexOrThrow("fts_body")).orEmpty(),
                    ),
                )
            }
        }
        return out
    }

    private fun querySearchFallbackLike(
        db: SQLiteDatabase,
        terms: List<String>,
        allowedModes: Set<String>?,
    ): List<RawSearchRow> {
        val pattern = "%${terms.first()}%"
        val args = mutableListOf(pattern, pattern)
        val modeClause = if (allowedModes != null && allowedModes.isNotEmpty()) {
            val placeholders = allowedModes.joinToString(",") { "?" }
            args.addAll(allowedModes)
            "AND c.mode IN ($placeholders)"
        } else {
            ""
        }
        val sql = """
            SELECT
                0 AS fts_seq,
                'title' AS fts_role,
                c.title AS fts_title,
                c.preview AS fts_body,
                c.*
            FROM conversations c
            WHERE (LOWER(c.title) LIKE ? OR LOWER(c.preview) LIKE ?)
            $modeClause
        """.trimIndent()
        val out = mutableListOf<RawSearchRow>()
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RawSearchRow(
                        conversation = c.toConversationRecord(),
                        messageSeq = 0,
                        role = "title",
                        indexedTitle = c.getString(c.getColumnIndexOrThrow("fts_title")).orEmpty(),
                        indexedBody = c.getString(c.getColumnIndexOrThrow("fts_body")).orEmpty(),
                    ),
                )
            }
        }
        return out
    }

    private fun syncConversationHeaderIndex(
        db: SQLiteDatabase,
        conversationId: String,
        title: String,
        preview: String,
    ) {
        db.delete("search_index", "conversation_id = ? AND message_seq = 0", arrayOf(conversationId))
        insertSearchIndexRow(db, conversationId, 0, "title", title, preview)
    }

    private fun insertSearchIndexRow(
        db: SQLiteDatabase,
        conversationId: String,
        messageSeq: Int,
        role: String,
        title: String,
        body: String,
    ) {
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("message_seq", messageSeq)
            put("role", role)
            put("title", title)
            put("body", body)
        }
        db.insert("search_index", null, values)
    }

    private fun extractSearchableBody(item: TimelineItem): String = when (item) {
        is TimelineItem.UserMessage -> item.text
        is TimelineItem.AssistantMessage -> item.text
        is TimelineItem.ThoughtBlock -> item.text
        is TimelineItem.ToolCallBlock -> listOf(item.title, item.detail).filter { it.isNotBlank() }.joinToString(" ")
        is TimelineItem.SystemNotice -> item.message
        is TimelineItem.HandoffCard -> listOf(item.hostLabel, item.workspacePath, item.promptPreview)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    private fun rolePriority(role: String): Int = when (role) {
        "assistant" -> 4
        "user" -> 3
        "handoff" -> 2
        "tool", "thought" -> 1
        else -> 0
    }

    private fun stripMarkdownForSnippet(markdown: String): String = markdown
        .replace("\r\n", "\n")
        .replace(Regex("""(?m)^\s*(?:```|~~~).*$"""), " ")
        .replace(Regex("""\[([^\]\n]+)\]\(([^\s)]+)\)"""), "$1")
        .replace(Regex("""(?m)^\s*#{1,6}\s+"""), "")
        .replace(Regex("""(?m)^\s*>\s?"""), "")
        .replace("`", "")
        .replace("**", "")
        .replace("__", "")
        .replace("~~", "")
        .replace(Regex("""\s+"""), " ")
        .trim()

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
        fun nowIso(): String = Instant.now().toString()
    }
}
