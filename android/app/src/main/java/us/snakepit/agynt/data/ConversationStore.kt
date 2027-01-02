package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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

data class AssistantResponseVersion(
    val groupId: String,
    val versionIndex: Int,
    val versionCount: Int,
    val messageId: String,
    val contentMarkdown: String,
    val isActive: Boolean,
    val createdAt: String,
)

data class AssistantVersionReservation(
    val groupId: String,
    val nextVersionIndex: Int,
    val totalVersionCount: Int,
)

data class ConversationWidgetRow(
    val conversationId: String,
    val mode: String,
    val title: String,
    val preview: String,
    val status: String,
    val updatedAt: String,
)

data class ConversationWidgetSummary(
    val awaitingApprovalCount: Int = 0,
    val runningCount: Int = 0,
    val topRows: List<ConversationWidgetRow> = emptyList(),
) {
    val activeCount: Int get() = awaitingApprovalCount + runningCount

    companion object {
        val EMPTY = ConversationWidgetSummary()
    }
}

/**
 * Thread-safe SQLite repository for conversations, timeline messages, full-text search, and composer drafts.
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
        val searchableBodyHash: Long,
        val searchableBodyLength: Int,
        val ftsRowId: Long? = null,
    ) {
        fun contentEquals(other: MessageRowFingerprint): Boolean =
            hash1 == other.hash1 &&
                hash2 == other.hash2 &&
                primaryLength == other.primaryLength &&
                secondaryLength == other.secondaryLength

        fun searchableEquals(other: MessageRowFingerprint): Boolean =
            searchableBodyHash == other.searchableBodyHash &&
                searchableBodyLength == other.searchableBodyLength
    }

    private data class HeaderIndexState(
        val title: String,
        val preview: String,
        val ftsRowId: Long?,
    )

    private val lock = Any()

    init {
        dbHelper.registerDatabaseRestoredListener { clearCaches() }
    }

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }
    private val persistedMessageHashes = mutableMapOf<String, MutableList<MessageRowFingerprint>>()
    private val persistedHeaders = mutableMapOf<String, HeaderIndexState>()

    fun clearCaches() = synchronized(lock) {
        persistedMessageHashes.clear()
        persistedHeaders.clear()
    }

    fun upsertConversation(record: ConversationRecord) = withDbLock {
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
            val cachedHeader = persistedHeaders[record.conversationId]
            if (updated == 0 || cachedHeader == null || cachedHeader.title != record.title || cachedHeader.preview != record.preview) {
                val newRowId = syncConversationHeaderIndex(
                    db = db,
                    conversationId = record.conversationId,
                    title = record.title,
                    preview = record.preview,
                    cachedRowId = cachedHeader?.ftsRowId,
                )
                persistedHeaders[record.conversationId] = HeaderIndexState(
                    title = record.title,
                    preview = record.preview,
                    ftsRowId = newRowId,
                )
            }
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            persistedHeaders.remove(record.conversationId)
            throw t
        } finally {
            db.endTransaction()
        }
    }

    fun getConversation(conversationId: String): ConversationRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM conversations WHERE conversation_id = ? LIMIT 1",
            arrayOf(conversationId),
        ).use { c ->
            if (c.moveToFirst()) c.toConversationRecord() else null
        }
    }

    fun listConversations(mode: String? = null): List<ConversationRecord> = withDbLock {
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

    fun getWidgetSummary(maxRows: Int = 3): ConversationWidgetSummary = withDbLock {
        val db = dbHelper.readableDatabase
        var awaitingApprovalCount = 0
        var runningCount = 0
        db.rawQuery(
            """
            SELECT status, COUNT(*)
            FROM conversations
            WHERE status IN ('awaiting_approval', 'streaming', 'connecting')
            GROUP BY status
            """.trimIndent(),
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val status = c.getString(0)
                val count = c.getInt(1)
                when (status) {
                    "awaiting_approval" -> awaitingApprovalCount += count
                    "streaming", "connecting" -> runningCount += count
                }
            }
        }

        val limit = maxRows.coerceAtLeast(0)
        val topRows = if (limit == 0) {
            emptyList()
        } else {
            val rows = ArrayList<ConversationWidgetRow>(limit)
            db.rawQuery(
                """
                SELECT conversation_id, mode, title, preview, status, updated_at
                FROM conversations
                ORDER BY
                    CASE WHEN status IN ('awaiting_approval', 'streaming', 'connecting') THEN 1 ELSE 0 END DESC,
                    updated_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(limit.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    rows.add(
                        ConversationWidgetRow(
                            conversationId = c.getString(0),
                            mode = c.getString(1),
                            title = c.getString(2),
                            preview = c.getString(3),
                            status = c.getString(4),
                            updatedAt = c.getString(5),
                        ),
                    )
                }
            }
            rows
        }

        ConversationWidgetSummary(
            awaitingApprovalCount = awaitingApprovalCount,
            runningCount = runningCount,
            topRows = topRows,
        )
    }

    fun updateTitle(conversationId: String, title: String) = withDbLock {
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
                val newRowId = syncConversationHeaderIndex(
                    db = db,
                    conversationId = conversationId,
                    title = cleanTitle,
                    preview = preview,
                    cachedRowId = persistedHeaders[conversationId]?.ftsRowId,
                )
                persistedHeaders[conversationId] = HeaderIndexState(
                    title = cleanTitle,
                    preview = preview,
                    ftsRowId = newRowId,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setPinned(conversationId: String, pinned: Boolean) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("is_pinned", if (pinned) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteConversation(conversationId: String): Unit = withDbLock {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            deleteSearchIndexRowsForConversation(db, conversationId, messagesOnly = false)
            db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
            db.delete("conversations", "conversation_id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
            persistedMessageHashes.remove(conversationId)
            persistedHeaders.remove(conversationId)
        } finally {
            db.endTransaction()
        }
    }

    fun replaceMessages(
        conversationId: String,
        items: List<TimelineItem>,
        preserveVersionGroups: Set<String> = emptySet(),
    ): Unit = withDbLock {
        val db = dbHelper.writableDatabase
        val ts = nowIso()
        persistedMessageHashes.remove(conversationId)
        db.beginTransaction()
        try {
            db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
            deleteSearchIndexRowsForConversation(db, conversationId, messagesOnly = true)
            val activeGroupIds = mutableSetOf<String>()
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

                if (item is TimelineItem.AssistantMessage && !item.versionGroupId.isNullOrBlank()) {
                    activeGroupIds.add(item.versionGroupId)
                    if (item.versionCount > 1) {
                        upsertActiveAssistantVersionRow(db, conversationId, item, ts)
                    }
                }

                val searchableBody = extractSearchableBody(item)
                if (searchableBody.isNotBlank()) {
                    insertSearchIndexRow(db, conversationId, seq, role, "", searchableBody)
                }
            }
            pruneOrphanedVersionGroups(db, conversationId, activeGroupIds + preserveVersionGroups)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun archiveAssistantVersion(
        conversationId: String,
        groupId: String,
        assistantMessage: TimelineItem.AssistantMessage,
    ): AssistantVersionReservation = withDbLock {
        val db = dbHelper.writableDatabase
        val ts = nowIso()
        db.beginTransaction()
        try {
            val existingIndices = mutableListOf<Int>()
            db.rawQuery(
                """
                SELECT version_index
                FROM message_response_versions
                WHERE conversation_id = ? AND turn_group_id = ?
                ORDER BY version_index ASC
                """.trimIndent(),
                arrayOf(conversationId, groupId),
            ).use { c ->
                while (c.moveToNext()) {
                    existingIndices.add(c.getInt(0))
                }
            }

            val metaJson = buildJsonObject {
                put("id", assistantMessage.id)
                put("versionGroupId", groupId)
            }.toString()

            val nextVersionIndex: Int
            if (existingIndices.isEmpty()) {
                val values = ContentValues().apply {
                    put("conversation_id", conversationId)
                    put("turn_group_id", groupId)
                    put("version_index", 1)
                    put("message_id", assistantMessage.id)
                    put("content_markdown", assistantMessage.text)
                    put("metadata_json", metaJson)
                    put("is_active", 0)
                    put("created_at", ts)
                }
                db.insert("message_response_versions", null, values)
                nextVersionIndex = 2
            } else {
                val deactivateValues = ContentValues().apply { put("is_active", 0) }
                db.update(
                    "message_response_versions",
                    deactivateValues,
                    "conversation_id = ? AND turn_group_id = ?",
                    arrayOf(conversationId, groupId),
                )
                val currentIdx = assistantMessage.versionIndex
                if (currentIdx in existingIndices) {
                    val updateValues = ContentValues().apply {
                        put("message_id", assistantMessage.id)
                        put("content_markdown", assistantMessage.text)
                        put("metadata_json", metaJson)
                        put("is_active", 0)
                    }
                    db.update(
                        "message_response_versions",
                        updateValues,
                        "conversation_id = ? AND turn_group_id = ? AND version_index = ?",
                        arrayOf(conversationId, groupId, currentIdx.toString()),
                    )
                    nextVersionIndex = existingIndices.max() + 1
                } else {
                    val archivedIdx = existingIndices.max() + 1
                    val values = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("turn_group_id", groupId)
                        put("version_index", archivedIdx)
                        put("message_id", assistantMessage.id)
                        put("content_markdown", assistantMessage.text)
                        put("metadata_json", metaJson)
                        put("is_active", 0)
                        put("created_at", ts)
                    }
                    db.insert("message_response_versions", null, values)
                    nextVersionIndex = archivedIdx + 1
                }
            }

            db.setTransactionSuccessful()
            AssistantVersionReservation(
                groupId = groupId,
                nextVersionIndex = nextVersionIndex,
                totalVersionCount = nextVersionIndex,
            )
        } finally {
            db.endTransaction()
        }
    }

    fun listAssistantVersions(
        conversationId: String,
        groupId: String,
    ): List<AssistantResponseVersion> = withDbLock {
        val db = dbHelper.readableDatabase
        val raw = mutableListOf<AssistantResponseVersion>()
        db.rawQuery(
            """
            SELECT version_index, message_id, content_markdown, is_active, created_at
            FROM message_response_versions
            WHERE conversation_id = ? AND turn_group_id = ?
            ORDER BY version_index ASC
            """.trimIndent(),
            arrayOf(conversationId, groupId),
        ).use { c ->
            while (c.moveToNext()) {
                raw.add(
                    AssistantResponseVersion(
                        groupId = groupId,
                        versionIndex = c.getInt(0),
                        versionCount = 0,
                        messageId = c.getString(1),
                        contentMarkdown = c.getString(2),
                        isActive = c.getInt(3) != 0,
                        createdAt = c.getString(4),
                    ),
                )
            }
        }
        val total = raw.size
        raw.map { it.copy(versionCount = total) }
    }

    fun switchActiveAssistantVersion(
        conversationId: String,
        groupId: String,
        targetVersionIndex: Int,
    ): AssistantResponseVersion? = withDbLock {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val versions = mutableListOf<AssistantResponseVersion>()
            db.rawQuery(
                """
                SELECT version_index, message_id, content_markdown, is_active, created_at
                FROM message_response_versions
                WHERE conversation_id = ? AND turn_group_id = ?
                ORDER BY version_index ASC
                """.trimIndent(),
                arrayOf(conversationId, groupId),
            ).use { c ->
                while (c.moveToNext()) {
                    versions.add(
                        AssistantResponseVersion(
                            groupId = groupId,
                            versionIndex = c.getInt(0),
                            versionCount = 0,
                            messageId = c.getString(1),
                            contentMarkdown = c.getString(2),
                            isActive = c.getInt(3) != 0,
                            createdAt = c.getString(4),
                        ),
                    )
                }
            }
            val target = versions.firstOrNull { it.versionIndex == targetVersionIndex } ?: return@withDbLock null
            val deactivateValues = ContentValues().apply { put("is_active", 0) }
            db.update(
                "message_response_versions",
                deactivateValues,
                "conversation_id = ? AND turn_group_id = ?",
                arrayOf(conversationId, groupId),
            )
            val activateValues = ContentValues().apply { put("is_active", 1) }
            db.update(
                "message_response_versions",
                activateValues,
                "conversation_id = ? AND turn_group_id = ? AND version_index = ?",
                arrayOf(conversationId, groupId, targetVersionIndex.toString()),
            )
            db.setTransactionSuccessful()
            target.copy(versionCount = versions.size, isActive = true)
        } finally {
            db.endTransaction()
        }
    }

    private fun upsertActiveAssistantVersionRow(
        db: SQLiteDatabase,
        conversationId: String,
        item: TimelineItem.AssistantMessage,
        ts: String,
    ) {
        val groupId = item.versionGroupId?.takeIf { it.isNotBlank() } ?: return
        if (item.versionCount <= 1) return
        val deactivateValues = ContentValues().apply { put("is_active", 0) }
        db.update(
            "message_response_versions",
            deactivateValues,
            "conversation_id = ? AND turn_group_id = ? AND version_index != ?",
            arrayOf(conversationId, groupId, item.versionIndex.toString()),
        )
        val metaJson = buildJsonObject {
            put("id", item.id)
            put("versionGroupId", groupId)
        }.toString()
        val updateValues = ContentValues().apply {
            put("message_id", item.id)
            put("content_markdown", item.text)
            put("metadata_json", metaJson)
            put("is_active", 1)
        }
        val updated = db.update(
            "message_response_versions",
            updateValues,
            "conversation_id = ? AND turn_group_id = ? AND version_index = ?",
            arrayOf(conversationId, groupId, item.versionIndex.toString()),
        )
        if (updated == 0) {
            val insertValues = ContentValues(updateValues).apply {
                put("conversation_id", conversationId)
                put("turn_group_id", groupId)
                put("version_index", item.versionIndex)
                put("created_at", ts)
            }
            db.insert("message_response_versions", null, insertValues)
        }
    }

    private fun pruneOrphanedVersionGroups(
        db: SQLiteDatabase,
        conversationId: String,
        retainedGroupIds: Set<String>,
    ) {
        if (retainedGroupIds.isEmpty()) {
            db.delete("message_response_versions", "conversation_id = ?", arrayOf(conversationId))
            return
        }
        val placeholders = retainedGroupIds.joinToString(",") { "?" }
        val args = Array(retainedGroupIds.size + 1) { idx ->
            if (idx == 0) conversationId else retainedGroupIds.elementAt(idx - 1)
        }
        db.delete(
            "message_response_versions",
            "conversation_id = ? AND turn_group_id NOT IN ($placeholders)",
            args,
        )
    }

    fun syncMessages(conversationId: String, items: List<TimelineItem>): SyncMessagesResult = withDbLock {
        val db = dbHelper.writableDatabase
        val searchableBodies = items.map { extractSearchableBody(it) }
        val newHashes = items.mapIndexed { idx, item ->
            fingerprintTimelineItem(item, searchableBodies[idx])
        }

        var cached = persistedMessageHashes[conversationId]
        var forceFullRewrite = false
        if (cached == null) {
            val loaded = mutableListOf<MessageRowFingerprint>()
            var contiguous = true
            var expectedSeq = 1
            val ftsRowIdsBySeq = loadMessageFtsRowIds(db, conversationId)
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
                    val decoded = decodeTimelineItem(seq, role, content, metaRaw)
                    loaded.add(
                        fingerprintTimelineItem(
                            decoded,
                            extractSearchableBody(decoded),
                            ftsRowId = ftsRowIdsBySeq[seq],
                        ),
                    )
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
            val updatedHashes = mutableListOf<MessageRowFingerprint>()
            db.beginTransaction()
            try {
                deleted = db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
                deleteSearchIndexRowsForConversation(db, conversationId, messagesOnly = true)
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
                    if (item is TimelineItem.AssistantMessage && !item.versionGroupId.isNullOrBlank() && item.versionCount > 1) {
                        upsertActiveAssistantVersionRow(db, conversationId, item, ts)
                    }
                    val body = searchableBodies[idx]
                    val ftsRowId = if (body.isNotBlank()) {
                        insertSearchIndexRow(db, conversationId, seq, role, "", body)
                    } else {
                        null
                    }
                    updatedHashes.add(newHashes[idx].copy(ftsRowId = ftsRowId))
                    inserted++
                }
                db.setTransactionSuccessful()
                persistedMessageHashes[conversationId] = updatedHashes
            } catch (t: Throwable) {
                persistedMessageHashes.remove(conversationId)
                throw t
            } finally {
                db.endTransaction()
            }
            return@withDbLock SyncMessagesResult(inserted = inserted, updated = 0, deleted = deleted)
        }

        val existing = cached ?: return@withDbLock SyncMessagesResult(inserted = 0, updated = 0, deleted = 0)
        val existingSize = existing.size
        val newSize = newHashes.size
        val commonSize = minOf(existingSize, newSize)

        val changedIndices = mutableListOf<Int>()
        for (i in 0 until commonSize) {
            if (!existing[i].contentEquals(newHashes[i])) {
                changedIndices.add(i)
            }
        }
        val hasAppends = newSize > existingSize
        val hasTruncate = newSize < existingSize

        if (changedIndices.isEmpty() && !hasAppends && !hasTruncate) {
            return@withDbLock SyncMessagesResult(inserted = 0, updated = 0, deleted = 0)
        }

        val ts = nowIso()
        var inserted = 0
        var updated = 0
        var deleted = 0
        val nextHashes = ArrayList<MessageRowFingerprint>(newSize)
        for (i in 0 until commonSize) {
            nextHashes.add(existing[i])
        }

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
                if (item is TimelineItem.AssistantMessage && !item.versionGroupId.isNullOrBlank() && item.versionCount > 1) {
                    upsertActiveAssistantVersionRow(db, conversationId, item, ts)
                }
                val oldFp = existing[idx]
                val newFp = newHashes[idx]
                val newFtsRowId = if (!oldFp.searchableEquals(newFp) || rowsAffected == 0) {
                    deleteSearchIndexRow(db, conversationId, seq, oldFp.ftsRowId)
                    val body = searchableBodies[idx]
                    if (body.isNotBlank()) {
                        insertSearchIndexRow(db, conversationId, seq, role, "", body)
                    } else {
                        null
                    }
                } else {
                    oldFp.ftsRowId
                }
                nextHashes[idx] = newFp.copy(ftsRowId = newFtsRowId)
            }

            if (hasAppends) {
                for (idx in existingSize until newSize) {
                    val item = items[idx]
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
                    if (item is TimelineItem.AssistantMessage && !item.versionGroupId.isNullOrBlank() && item.versionCount > 1) {
                        upsertActiveAssistantVersionRow(db, conversationId, item, ts)
                    }
                    val body = searchableBodies[idx]
                    val ftsRowId = if (body.isNotBlank()) {
                        insertSearchIndexRow(db, conversationId, seq, role, "", body)
                    } else {
                        null
                    }
                    nextHashes.add(newHashes[idx].copy(ftsRowId = ftsRowId))
                    inserted++
                }
            }

            if (hasTruncate) {
                if (newSize == 0) {
                    deleted = db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
                    deleteSearchIndexRowsForConversation(db, conversationId, messagesOnly = true)
                } else {
                    deleted = db.delete(
                        "messages",
                        "conversation_id = ? AND seq > ?",
                        arrayOf(conversationId, newSize.toString()),
                    )
                    deleteSearchIndexRowsForConversation(db, conversationId, minExclusiveSeq = newSize)
                }
                val retainedGroups = items.mapNotNull { (it as? TimelineItem.AssistantMessage)?.versionGroupId }.toSet()
                pruneOrphanedVersionGroups(db, conversationId, retainedGroups)
            }

            db.setTransactionSuccessful()
            persistedMessageHashes[conversationId] = nextHashes
        } catch (t: Throwable) {
            persistedMessageHashes.remove(conversationId)
            throw t
        } finally {
            db.endTransaction()
        }
        SyncMessagesResult(inserted = inserted, updated = updated, deleted = deleted)
    }

    fun searchConversations(
        query: String,
        modeFilter: ChatModeFilter = ChatModeFilter.ALL,
    ): List<ConversationSearchHit> = withDbLock {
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

    private fun loadMessageFtsRowIds(db: SQLiteDatabase, conversationId: String): Map<Int, Long> {
        val ftsRowIdsBySeq = mutableMapOf<Int, Long>()
        db.rawQuery(SQL_LOAD_MESSAGE_FTS_ROWIDS, arrayOf(conversationId)).use { fc ->
            while (fc.moveToNext()) {
                ftsRowIdsBySeq[fc.getInt(1)] = fc.getLong(0)
            }
        }
        return ftsRowIdsBySeq
    }

    private fun lookupFtsRowId(
        db: SQLiteDatabase,
        conversationId: String,
        messageSeq: Int,
    ): Long? = db.rawQuery(
        SQL_LOOKUP_FTS_ROWID,
        arrayOf(conversationId, messageSeq.toString()),
    ).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    private fun deleteSearchIndexRowsForConversation(
        db: SQLiteDatabase,
        conversationId: String,
        messagesOnly: Boolean = false,
        minExclusiveSeq: Int? = null,
    ) {
        val deleteSql: String
        val mapWhere: String
        val args: Array<String>
        when {
            minExclusiveSeq != null -> {
                deleteSql = SQL_DELETE_TRUNCATED_FTS_ROWS
                mapWhere = "conversation_id = ? AND message_seq > ?"
                args = arrayOf(conversationId, minExclusiveSeq.toString())
            }
            messagesOnly -> {
                deleteSql = SQL_DELETE_CONVERSATION_MESSAGE_FTS_ROWS
                mapWhere = "conversation_id = ? AND message_seq > 0"
                args = arrayOf(conversationId)
            }
            else -> {
                deleteSql = SQL_DELETE_CONVERSATION_FTS_ROWS
                mapWhere = "conversation_id = ?"
                args = arrayOf(conversationId)
            }
        }
        db.execSQL(deleteSql, args)
        db.delete("search_index_map", mapWhere, args)
    }

    private fun syncConversationHeaderIndex(
        db: SQLiteDatabase,
        conversationId: String,
        title: String,
        preview: String,
        cachedRowId: Long? = null,
    ): Long {
        deleteSearchIndexRow(db, conversationId, messageSeq = 0, cachedRowId = cachedRowId)
        return insertSearchIndexRow(db, conversationId, 0, "title", title, preview)
    }

    private fun deleteSearchIndexRow(
        db: SQLiteDatabase,
        conversationId: String,
        messageSeq: Int,
        cachedRowId: Long?,
    ) {
        val rowId = cachedRowId ?: lookupFtsRowId(db, conversationId, messageSeq)
        if (rowId != null) {
            val removed = db.delete("search_index", "rowid = ?", arrayOf(rowId.toString()))
            if (removed == 0 && cachedRowId != null) {
                val mappedRowId = lookupFtsRowId(db, conversationId, messageSeq)
                if (mappedRowId != null && mappedRowId != cachedRowId) {
                    db.delete("search_index", "rowid = ?", arrayOf(mappedRowId.toString()))
                }
            }
        }
        db.delete(
            "search_index_map",
            "conversation_id = ? AND message_seq = ?",
            arrayOf(conversationId, messageSeq.toString()),
        )
    }

    private fun insertSearchIndexRow(
        db: SQLiteDatabase,
        conversationId: String,
        messageSeq: Int,
        role: String,
        title: String,
        body: String,
    ): Long {
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("message_seq", messageSeq)
            put("role", role)
            put("title", title)
            put("body", body)
        }
        val rowId = db.insert("search_index", null, values)
        if (rowId >= 0L) {
            val mapValues = ContentValues().apply {
                put("conversation_id", conversationId)
                put("message_seq", messageSeq)
                put("fts_rowid", rowId)
            }
            db.insertWithOnConflict(
                "search_index_map",
                null,
                mapValues,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        return rowId
    }

    private fun extractSearchableBody(item: TimelineItem): String = when (item) {
        is TimelineItem.UserMessage -> item.text
        is TimelineItem.AssistantMessage -> item.text
        is TimelineItem.ThoughtBlock -> item.text
        is TimelineItem.ToolCallBlock -> listOf(item.title, item.detail).filter { it.isNotBlank() }.joinToString(" ")
        is TimelineItem.SystemNotice -> item.message
        is TimelineItem.HandoffCard -> listOfNotNull(
            item.hostLabel,
            item.workspacePath,
            item.promptPreview,
            item.outcomeSummary,
            item.errorMessage,
        ).filter { it.isNotBlank() }.joinToString(" ")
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

    fun loadMessages(conversationId: String): List<TimelineItem> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<TimelineItem>()
        val fingerprints = mutableListOf<MessageRowFingerprint>()
        var contiguous = true
        var expectedSeq = 1
        val ftsRowIdsBySeq = loadMessageFtsRowIds(db, conversationId)
        val versionsByGroup = mutableMapOf<String, MutableList<AssistantResponseVersion>>()
        db.rawQuery(
            """
            SELECT turn_group_id, version_index, message_id, content_markdown, is_active, created_at
            FROM message_response_versions
            WHERE conversation_id = ?
            ORDER BY turn_group_id ASC, version_index ASC
            """.trimIndent(),
            arrayOf(conversationId),
        ).use { vc ->
            while (vc.moveToNext()) {
                val gid = vc.getString(0)
                versionsByGroup.getOrPut(gid) { mutableListOf() }.add(
                    AssistantResponseVersion(
                        groupId = gid,
                        versionIndex = vc.getInt(1),
                        versionCount = 0,
                        messageId = vc.getString(2),
                        contentMarkdown = vc.getString(3),
                        isActive = vc.getInt(4) != 0,
                        createdAt = vc.getString(5),
                    ),
                )
            }
        }
        db.rawQuery(
            "SELECT seq, role, content_markdown, metadata_json FROM messages WHERE conversation_id = ? ORDER BY seq ASC",
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                val seq = c.getInt(0)
                val role = c.getString(1)
                val content = c.getString(2)
                val metaRaw = c.getString(3)
                val decoded = decodeTimelineItem(seq, role, content, metaRaw)
                val item = if (decoded is TimelineItem.AssistantMessage && !decoded.versionGroupId.isNullOrBlank()) {
                    val groupVersions = versionsByGroup[decoded.versionGroupId]
                    if (groupVersions != null && groupVersions.isNotEmpty()) {
                        val active = groupVersions.firstOrNull { it.isActive } ?: groupVersions.last()
                        decoded.copy(
                            id = active.messageId,
                            text = active.contentMarkdown,
                            versionIndex = active.versionIndex,
                            versionCount = groupVersions.size,
                        )
                    } else {
                        decoded.copy(versionIndex = 1, versionCount = 1)
                    }
                } else {
                    decoded
                }
                out.add(item)
                if (contiguous) {
                    if (seq == expectedSeq) {
                        fingerprints.add(
                            fingerprintTimelineItem(
                                item,
                                extractSearchableBody(item),
                                ftsRowId = ftsRowIdsBySeq[seq],
                            ),
                        )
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

    fun updateHandoffCard(
        parentConversationId: String,
        targetConversationId: String,
        transform: (TimelineItem.HandoffCard) -> TimelineItem.HandoffCard,
    ): Boolean = withDbLock {
        val items = loadMessages(parentConversationId)
        var changed = false
        val updated = items.map { item ->
            if (item is TimelineItem.HandoffCard && item.targetConversationId == targetConversationId) {
                val next = transform(item)
                if (next != item) changed = true
                next
            } else {
                item
            }
        }
        if (changed) {
            syncMessages(parentConversationId, updated)
        }
        changed
    }

    fun appendMessage(conversationId: String, item: TimelineItem) = withDbLock {
        val items = loadMessages(conversationId)
        syncMessages(conversationId, items + item)
    }

    fun saveDraft(
        conversationId: String,
        text: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ) = withDbLock {
        if (text.isEmpty() && attachments.isEmpty()) {
            clearDraft(conversationId)
            return@withDbLock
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

    fun loadComposerDraft(conversationId: String): ComposerDraft = withDbLock {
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

    fun listReferencedAttachmentPaths(): Set<String> = withDbLock {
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

    fun clearDraft(conversationId: String) = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("composer_drafts", "conversation_id = ?", arrayOf(conversationId))
    }

    private fun fingerprintTimelineItem(
        item: TimelineItem,
        searchableBody: String = extractSearchableBody(item),
        ftsRowId: Long? = null,
    ): MessageRowFingerprint {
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
        var bodyHash = FNV1A_OFFSET_BASIS
        for (i in searchableBody.indices) {
            bodyHash = (bodyHash xor searchableBody[i].code.toLong()) * FNV1A_PRIME
        }
        val bodyLen = searchableBody.length
        return when (item) {
            is TimelineItem.UserMessage -> {
                mixString("user")
                mixString(item.id)
                mixString(item.text)
                item.attachments.forEach { att ->
                    mixString(att.id)
                    mixString(att.localPath)
                    mixString(att.displayName)
                }
                MessageRowFingerprint(h1, h2, item.text.length, item.id.length + item.attachments.size, bodyHash, bodyLen, ftsRowId)
            }
            is TimelineItem.AssistantMessage -> {
                mixString("assistant")
                mixString(item.id)
                mixString(item.text)
                mixString(item.synthesizedFromHostsCount?.toString().orEmpty())
                mixString(item.synthesisBatchId.orEmpty())
                mixString(item.versionGroupId.orEmpty())
                mixString(item.versionIndex.toString())
                mixString(item.versionCount.toString())
                MessageRowFingerprint(
                    h1,
                    h2,
                    item.text.length,
                    item.id.length + (item.synthesizedFromHostsCount ?: 0) + item.versionIndex * 31 + item.versionCount,
                    bodyHash,
                    bodyLen,
                    ftsRowId,
                )
            }
            is TimelineItem.ThoughtBlock -> {
                mixString("thought")
                mixString(item.id)
                mixString(item.text)
                MessageRowFingerprint(h1, h2, item.text.length, item.id.length, bodyHash, bodyLen, ftsRowId)
            }
            is TimelineItem.ToolCallBlock -> {
                mixString("tool")
                mixString(item.id)
                mixString(item.toolCallId)
                mixString(item.title)
                mixString(item.kind)
                mixString(item.status)
                mixString(item.detail)
                MessageRowFingerprint(h1, h2, item.detail.length, item.status.length + item.title.length, bodyHash, bodyLen, ftsRowId)
            }
            is TimelineItem.SystemNotice -> {
                mixString("system")
                mixString(item.id)
                mixString(item.message)
                mixString(if (item.isError) "1" else "0")
                mixString(item.recoveryAction.orEmpty())
                mixString(item.failedPrompt.orEmpty())
                mixString(item.technicalDetail.orEmpty())
                MessageRowFingerprint(h1, h2, item.message.length, if (item.isError) 1 else 0, bodyHash, bodyLen, ftsRowId)
            }
            is TimelineItem.HandoffCard -> {
                mixString("handoff")
                mixString(item.id)
                mixString(item.targetConversationId)
                mixString(item.hostLabel)
                mixString(item.workspacePath)
                mixString(item.promptPreview)
                mixString(item.status)
                mixString(item.targetType)
                mixString(item.outcomeSummary.orEmpty())
                mixString(item.errorMessage.orEmpty())
                mixString(item.changedFilesCount.toString())
                mixString(item.pendingApprovalId.orEmpty())
                mixString(item.pendingApprovalTitle.orEmpty())
                mixString(item.batchId.orEmpty())
                MessageRowFingerprint(
                    h1,
                    h2,
                    item.promptPreview.length + item.outcomeSummary.orEmpty().length + item.errorMessage.orEmpty().length,
                    item.status.length + item.changedFilesCount + item.pendingApprovalId.orEmpty().length + item.batchId.orEmpty().length,
                    bodyHash,
                    bodyLen,
                    ftsRowId,
                )
            }
        }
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
            buildJsonObject {
                put("id", item.id)
                item.synthesizedFromHostsCount?.let { put("synthesizedFromHostsCount", it) }
                item.synthesisBatchId?.let { put("synthesisBatchId", it) }
                item.versionGroupId?.let { put("versionGroupId", it) }
                if (item.versionCount > 1) {
                    put("versionIndex", item.versionIndex)
                    put("versionCount", item.versionCount)
                }
            },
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
                item.recoveryAction?.let { put("recoveryAction", it) }
                item.failedPrompt?.let { put("failedPrompt", it) }
                item.technicalDetail?.let { put("technicalDetail", it) }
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
                put("targetType", item.targetType)
                item.outcomeSummary?.let { put("outcomeSummary", it) }
                item.errorMessage?.let { put("errorMessage", it) }
                if (item.changedFilesCount > 0) put("changedFilesCount", item.changedFilesCount)
                item.pendingApprovalId?.let { put("pendingApprovalId", it) }
                item.pendingApprovalTitle?.let { put("pendingApprovalTitle", it) }
                item.batchId?.let { put("batchId", it) }
                if (item.stageIndex > 1) put("stageIndex", item.stageIndex)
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
            "assistant" -> TimelineItem.AssistantMessage(
                id = id,
                text = content,
                synthesizedFromHostsCount = meta["synthesizedFromHostsCount"]?.jsonPrimitive?.intOrNull,
                synthesisBatchId = meta["synthesisBatchId"]?.jsonPrimitive?.contentOrNull,
                versionGroupId = meta["versionGroupId"]?.jsonPrimitive?.contentOrNull,
                versionIndex = meta["versionIndex"]?.jsonPrimitive?.intOrNull ?: 1,
                versionCount = meta["versionCount"]?.jsonPrimitive?.intOrNull ?: 1,
            )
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
                targetType = meta["targetType"]?.jsonPrimitive?.contentOrNull ?: TimelineItem.HandoffCard.TARGET_REMOTE_SSH,
                outcomeSummary = meta["outcomeSummary"]?.jsonPrimitive?.contentOrNull,
                errorMessage = meta["errorMessage"]?.jsonPrimitive?.contentOrNull,
                changedFilesCount = meta["changedFilesCount"]?.jsonPrimitive?.intOrNull ?: 0,
                pendingApprovalId = meta["pendingApprovalId"]?.jsonPrimitive?.contentOrNull,
                pendingApprovalTitle = meta["pendingApprovalTitle"]?.jsonPrimitive?.contentOrNull,
                batchId = meta["batchId"]?.jsonPrimitive?.contentOrNull,
                stageIndex = meta["stageIndex"]?.jsonPrimitive?.intOrNull?.coerceAtLeast(1) ?: 1,
            )
            else -> TimelineItem.SystemNotice(
                id = id,
                message = content,
                isError = meta["isError"]?.jsonPrimitive?.booleanOrNull ?: false,
                recoveryAction = meta["recoveryAction"]?.jsonPrimitive?.contentOrNull,
                failedPrompt = meta["failedPrompt"]?.jsonPrimitive?.contentOrNull,
                technicalDetail = meta["technicalDetail"]?.jsonPrimitive?.contentOrNull,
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
        internal const val SQL_LOAD_MESSAGE_FTS_ROWIDS =
            "SELECT fts_rowid, message_seq FROM search_index_map WHERE conversation_id = ? AND message_seq > 0"
        internal const val SQL_LOOKUP_FTS_ROWID =
            "SELECT fts_rowid FROM search_index_map WHERE conversation_id = ? AND message_seq = ? LIMIT 1"
        internal const val SQL_DELETE_CONVERSATION_FTS_ROWS =
            "DELETE FROM search_index WHERE rowid IN (SELECT fts_rowid FROM search_index_map WHERE conversation_id = ?)"
        internal const val SQL_DELETE_CONVERSATION_MESSAGE_FTS_ROWS =
            "DELETE FROM search_index WHERE rowid IN (SELECT fts_rowid FROM search_index_map WHERE conversation_id = ? AND message_seq > 0)"
        internal const val SQL_DELETE_TRUNCATED_FTS_ROWS =
            "DELETE FROM search_index WHERE rowid IN (SELECT fts_rowid FROM search_index_map WHERE conversation_id = ? AND message_seq > ?)"
        internal const val SQL_DELETE_FTS_BY_ROWID =
            "DELETE FROM search_index WHERE rowid = ?"

        private const val FNV1A_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325
        private const val FNV1A_PRIME = 1099511628211L // 0x100000001b3
        private const val ALT_OFFSET_BASIS = 1125899906842597L

        fun nowIso(): String = Instant.now().toString()
    }
}
