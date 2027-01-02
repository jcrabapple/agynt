package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class ActiveTurnContext(
    val conversationId: String,
    val turnMessageId: String,
)

object SideEffectStatus {
    const val PENDING = "pending"
    const val REVERTED = "reverted"
    const val SKIPPED = "skipped"
    const val FAILED = "failed"
    const val IRREVERSIBLE = "irreversible"
}

object SideEffectActionKind {
    const val REMINDER_CREATE = "reminder_create"
    const val CALENDAR_CREATE_EVENT = "calendar_create_event"
    const val CLIPBOARD_WRITE = "clipboard_write"
    const val NOTES_APPEND = "notes_append"
    const val WORKSPACE_FILE = "workspace_file"
    const val IRREVERSIBLE = "irreversible"
}

data class SideEffectReceipt(
    val receiptId: String,
    val conversationId: String,
    val turnMessageId: String,
    val toolCallId: String? = null,
    val toolName: String,
    val actionKind: String,
    val reversible: Boolean,
    val status: String,
    val title: String,
    val summary: String,
    val inversePayloadJson: String,
    val createdAtMs: Long,
    val revertedAtMs: Long? = null,
    val statusDetail: String? = null,
)

data class WorkspaceCheckpoint(
    val checkpointId: String,
    val conversationId: String,
    val turnMessageId: String,
    val relativePath: String,
    val existedBefore: Boolean,
    val snapshotFilePath: String?,
    val snapshotBytes: Long,
    val preSha256: String?,
    val postSha256: String?,
    val postModifiedMs: Long?,
    val status: String,
    val createdAtMs: Long,
    val revertedAtMs: Long? = null,
    val statusDetail: String? = null,
)

data class ReversibleChangeItem(
    val id: String,
    val categoryLabel: String,
    val title: String,
    val actionLabel: String,
    val isMonospaceTitle: Boolean,
    val createdAtMs: Long,
    val reversible: Boolean = true,
    val receiptId: String? = null,
    val checkpointId: String? = null,
)

class TurnActionLedgerStore(
    private val dbHelper: AgyntDbHelper,
    private val checkpointsDir: File,
    private val maxTurnsPerConversation: Int = MAX_TURNS_PER_CONVERSATION,
    private val maxTotalSnapshotBytes: Long = MAX_TOTAL_SNAPSHOT_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    // ── Side-effect receipts ─────────────────────────────────────────────────

    fun recordSideEffect(
        conversationId: String,
        turnMessageId: String,
        toolName: String,
        actionKind: String,
        reversible: Boolean,
        title: String,
        summary: String,
        inversePayloadJson: String = "{}",
        toolCallId: String? = null,
        createdAtMs: Long = clockMs(),
    ): SideEffectReceipt = withDbLock {
        val db = dbHelper.writableDatabase
        val receipt = SideEffectReceipt(
            receiptId = "rcpt_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            conversationId = conversationId,
            turnMessageId = turnMessageId,
            toolCallId = toolCallId,
            toolName = toolName,
            actionKind = actionKind,
            reversible = reversible,
            status = if (reversible) SideEffectStatus.PENDING else SideEffectStatus.IRREVERSIBLE,
            title = title,
            summary = summary,
            inversePayloadJson = inversePayloadJson,
            createdAtMs = createdAtMs,
        )
        val values = ContentValues().apply {
            put("receipt_id", receipt.receiptId)
            put("conversation_id", receipt.conversationId)
            put("turn_message_id", receipt.turnMessageId)
            put("tool_call_id", receipt.toolCallId)
            put("tool_name", receipt.toolName)
            put("action_kind", receipt.actionKind)
            put("reversible", if (receipt.reversible) 1 else 0)
            put("status", receipt.status)
            put("title", receipt.title)
            put("summary", receipt.summary)
            put("inverse_payload_json", receipt.inversePayloadJson)
            put("created_at_ms", receipt.createdAtMs)
        }
        db.insertWithOnConflict("side_effect_ledger", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        receipt
    }

    fun getReceipt(receiptId: String): SideEffectReceipt? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT receipt_id, conversation_id, turn_message_id, tool_call_id, tool_name,
                   action_kind, reversible, status, title, summary, inverse_payload_json,
                   created_at_ms, reverted_at_ms, status_detail
            FROM side_effect_ledger
            WHERE receipt_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(receiptId),
        ).use { c ->
            if (!c.moveToFirst()) null else readReceipt(c)
        }
    }

    fun listReceiptsForConversation(conversationId: String): List<SideEffectReceipt> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<SideEffectReceipt>()
        db.rawQuery(
            """
            SELECT receipt_id, conversation_id, turn_message_id, tool_call_id, tool_name,
                   action_kind, reversible, status, title, summary, inverse_payload_json,
                   created_at_ms, reverted_at_ms, status_detail
            FROM side_effect_ledger
            WHERE conversation_id = ?
            ORDER BY created_at_ms ASC
            """.trimIndent(),
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readReceipt(c))
            }
        }
        out
    }

    fun listReceiptsForTurns(
        conversationId: String,
        turnMessageIds: Collection<String>,
        pendingOnly: Boolean = false,
    ): List<SideEffectReceipt> = withDbLock {
        if (turnMessageIds.isEmpty()) return@withDbLock emptyList()
        val db = dbHelper.readableDatabase
        val placeholders = turnMessageIds.joinToString(",") { "?" }
        val statusClause = if (pendingOnly) " AND status = '${SideEffectStatus.PENDING}'" else ""
        val args = arrayOf(conversationId) + turnMessageIds.toTypedArray()
        val out = mutableListOf<SideEffectReceipt>()
        db.rawQuery(
            """
            SELECT receipt_id, conversation_id, turn_message_id, tool_call_id, tool_name,
                   action_kind, reversible, status, title, summary, inverse_payload_json,
                   created_at_ms, reverted_at_ms, status_detail
            FROM side_effect_ledger
            WHERE conversation_id = ? AND turn_message_id IN ($placeholders)$statusClause
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            args,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readReceipt(c))
            }
        }
        out
    }

    fun updateReceiptStatus(
        receiptId: String,
        status: String,
        statusDetail: String? = null,
        revertedAtMs: Long? = if (status == SideEffectStatus.REVERTED) clockMs() else null,
    ) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", status)
            if (revertedAtMs != null) {
                put("reverted_at_ms", revertedAtMs)
            }
            put("status_detail", statusDetail)
        }
        db.update("side_effect_ledger", values, "receipt_id = ?", arrayOf(receiptId))
    }

    // ── Workspace checkpoints ────────────────────────────────────────────────

    /**
     * Captures the first pre-mutation snapshot for ([conversationId], [turnMessageId], [relativePath]).
     * If a checkpoint already exists for this file in this turn, returns the existing checkpoint
     * without overwriting the original pre-turn state.
     */
    fun capturePreMutation(
        conversationId: String,
        turnMessageId: String,
        relativePath: String,
        targetFile: File,
        createdAtMs: Long = clockMs(),
    ): WorkspaceCheckpoint = withDbLock {
        val existing = getCheckpointByTurnAndPathLocked(conversationId, turnMessageId, relativePath)
        if (existing != null) {
            return@withDbLock existing
        }

        val checkpointId = "chk_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val existedBefore = targetFile.isFile
        var snapshotPath: String? = null
        var snapshotBytes = 0L
        var preSha256: String? = null

        if (existedBefore) {
            val rawBytes = targetFile.readBytes()
            preSha256 = sha256Hex(rawBytes)
            checkpointsDir.mkdirs()
            val gzFile = File(checkpointsDir, "$checkpointId.gz")
            GZIPOutputStream(FileOutputStream(gzFile)).use { gz ->
                gz.write(rawBytes)
            }
            snapshotPath = gzFile.absolutePath
            snapshotBytes = gzFile.length()
        }

        val checkpoint = WorkspaceCheckpoint(
            checkpointId = checkpointId,
            conversationId = conversationId,
            turnMessageId = turnMessageId,
            relativePath = relativePath,
            existedBefore = existedBefore,
            snapshotFilePath = snapshotPath,
            snapshotBytes = snapshotBytes,
            preSha256 = preSha256,
            postSha256 = null,
            postModifiedMs = null,
            status = SideEffectStatus.PENDING,
            createdAtMs = createdAtMs,
        )

        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("checkpoint_id", checkpoint.checkpointId)
            put("conversation_id", checkpoint.conversationId)
            put("turn_message_id", checkpoint.turnMessageId)
            put("relative_path", checkpoint.relativePath)
            put("existed_before", if (checkpoint.existedBefore) 1 else 0)
            put("snapshot_file_path", checkpoint.snapshotFilePath)
            put("snapshot_bytes", checkpoint.snapshotBytes)
            put("pre_sha256", checkpoint.preSha256)
            put("status", checkpoint.status)
            put("created_at_ms", checkpoint.createdAtMs)
        }
        db.insertWithOnConflict("workspace_checkpoints", null, values, SQLiteDatabase.CONFLICT_IGNORE)

        enforceStorageBudgetsLocked(db, conversationId)
        checkpoint
    }

    fun recordPostMutation(
        conversationId: String,
        turnMessageId: String,
        relativePath: String,
        targetFile: File,
    ) = withDbLock {
        val db = dbHelper.writableDatabase
        val postSha = if (targetFile.isFile) sha256Hex(targetFile.readBytes()) else null
        val postModifiedMs = if (targetFile.isFile) targetFile.lastModified() else null
        val values = ContentValues().apply {
            if (postSha != null) put("post_sha256", postSha) else putNull("post_sha256")
            if (postModifiedMs != null) put("post_modified_ms", postModifiedMs) else putNull("post_modified_ms")
        }
        db.update(
            "workspace_checkpoints",
            values,
            "conversation_id = ? AND turn_message_id = ? AND relative_path = ?",
            arrayOf(conversationId, turnMessageId, relativePath),
        )
    }

    fun getCheckpoint(checkpointId: String): WorkspaceCheckpoint? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT checkpoint_id, conversation_id, turn_message_id, relative_path,
                   existed_before, snapshot_file_path, snapshot_bytes, pre_sha256,
                   post_sha256, post_modified_ms, status, created_at_ms, reverted_at_ms,
                   status_detail
            FROM workspace_checkpoints
            WHERE checkpoint_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(checkpointId),
        ).use { c ->
            if (!c.moveToFirst()) null else readCheckpoint(c)
        }
    }

    fun getCheckpointByTurnAndPath(
        conversationId: String,
        turnMessageId: String,
        relativePath: String,
    ): WorkspaceCheckpoint? = withDbLock {
        getCheckpointByTurnAndPathLocked(conversationId, turnMessageId, relativePath)
    }

    private fun getCheckpointByTurnAndPathLocked(
        conversationId: String,
        turnMessageId: String,
        relativePath: String,
    ): WorkspaceCheckpoint? {
        val db = dbHelper.readableDatabase
        return db.rawQuery(
            """
            SELECT checkpoint_id, conversation_id, turn_message_id, relative_path,
                   existed_before, snapshot_file_path, snapshot_bytes, pre_sha256,
                   post_sha256, post_modified_ms, status, created_at_ms, reverted_at_ms,
                   status_detail
            FROM workspace_checkpoints
            WHERE conversation_id = ? AND turn_message_id = ? AND relative_path = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(conversationId, turnMessageId, relativePath),
        ).use { c ->
            if (!c.moveToFirst()) null else readCheckpoint(c)
        }
    }

    fun listCheckpointsForConversation(conversationId: String): List<WorkspaceCheckpoint> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<WorkspaceCheckpoint>()
        db.rawQuery(
            """
            SELECT checkpoint_id, conversation_id, turn_message_id, relative_path,
                   existed_before, snapshot_file_path, snapshot_bytes, pre_sha256,
                   post_sha256, post_modified_ms, status, created_at_ms, reverted_at_ms,
                   status_detail
            FROM workspace_checkpoints
            WHERE conversation_id = ?
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            arrayOf(conversationId),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readCheckpoint(c))
            }
        }
        out
    }

    fun listCheckpointsForTurns(
        conversationId: String,
        turnMessageIds: Collection<String>,
        pendingOnly: Boolean = false,
    ): List<WorkspaceCheckpoint> = withDbLock {
        if (turnMessageIds.isEmpty()) return@withDbLock emptyList()
        val db = dbHelper.readableDatabase
        val placeholders = turnMessageIds.joinToString(",") { "?" }
        val statusClause = if (pendingOnly) " AND status = '${SideEffectStatus.PENDING}'" else ""
        val args = arrayOf(conversationId) + turnMessageIds.toTypedArray()
        val out = mutableListOf<WorkspaceCheckpoint>()
        db.rawQuery(
            """
            SELECT checkpoint_id, conversation_id, turn_message_id, relative_path,
                   existed_before, snapshot_file_path, snapshot_bytes, pre_sha256,
                   post_sha256, post_modified_ms, status, created_at_ms, reverted_at_ms,
                   status_detail
            FROM workspace_checkpoints
            WHERE conversation_id = ? AND turn_message_id IN ($placeholders)$statusClause
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            args,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readCheckpoint(c))
            }
        }
        out
    }

    fun updateCheckpointStatus(
        checkpointId: String,
        status: String,
        statusDetail: String? = null,
        revertedAtMs: Long? = if (status == SideEffectStatus.REVERTED) clockMs() else null,
    ) = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("status", status)
            if (revertedAtMs != null) {
                put("reverted_at_ms", revertedAtMs)
            }
            put("status_detail", statusDetail)
        }
        db.update("workspace_checkpoints", values, "checkpoint_id = ?", arrayOf(checkpointId))
    }

    fun readSnapshotBytes(checkpoint: WorkspaceCheckpoint): ByteArray? {
        val path = checkpoint.snapshotFilePath ?: return null
        val file = File(path)
        if (!file.isFile) return null
        return GZIPInputStream(FileInputStream(file)).use { gz ->
            val buffer = ByteArrayOutputStream()
            gz.copyTo(buffer)
            buffer.toByteArray()
        }
    }

    fun totalSnapshotBytes(): Long = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COALESCE(SUM(snapshot_bytes), 0) FROM workspace_checkpoints", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    private fun enforceStorageBudgetsLocked(db: SQLiteDatabase, conversationId: String) {
        // 1. Cap to the N most recent turns per conversation
        val turnIdsToPrune = mutableListOf<String>()
        db.rawQuery(
            """
            SELECT turn_message_id, MAX(created_at_ms) AS latest_ms
            FROM workspace_checkpoints
            WHERE conversation_id = ?
            GROUP BY turn_message_id
            ORDER BY latest_ms DESC
            """.trimIndent(),
            arrayOf(conversationId),
        ).use { c ->
            var idx = 0
            while (c.moveToNext()) {
                if (idx >= maxTurnsPerConversation) {
                    turnIdsToPrune.add(c.getString(0))
                }
                idx++
            }
        }
        if (turnIdsToPrune.isNotEmpty()) {
            val placeholders = turnIdsToPrune.joinToString(",") { "?" }
            val args = arrayOf(conversationId) + turnIdsToPrune.toTypedArray()
            val filesToDelete = mutableListOf<String>()
            db.rawQuery(
                "SELECT snapshot_file_path FROM workspace_checkpoints WHERE conversation_id = ? AND turn_message_id IN ($placeholders)",
                args,
            ).use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.let { filesToDelete.add(it) }
                }
            }
            db.delete(
                "workspace_checkpoints",
                "conversation_id = ? AND turn_message_id IN ($placeholders)",
                args,
            )
            filesToDelete.forEach { path -> runCatching { File(path).delete() } }
        }

        // 2. Cap total compressed snapshot storage across all conversations to maxTotalSnapshotBytes
        var totalBytes = db.rawQuery(
            "SELECT COALESCE(SUM(snapshot_bytes), 0) FROM workspace_checkpoints",
            emptyArray(),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

        if (totalBytes > maxTotalSnapshotBytes) {
            val toDelete = mutableListOf<Triple<String, String?, Long>>()
            db.rawQuery(
                """
                SELECT checkpoint_id, snapshot_file_path, snapshot_bytes
                FROM workspace_checkpoints
                ORDER BY created_at_ms ASC
                """.trimIndent(),
                emptyArray(),
            ).use { c ->
                while (c.moveToNext() && totalBytes > maxTotalSnapshotBytes) {
                    val id = c.getString(0)
                    val path = c.getString(1)
                    val bytes = c.getLong(2)
                    toDelete.add(Triple(id, path, bytes))
                    totalBytes -= bytes
                }
            }
            for ((id, path, _) in toDelete) {
                db.delete("workspace_checkpoints", "checkpoint_id = ?", arrayOf(id))
                if (path != null) {
                    runCatching { File(path).delete() }
                }
            }
        }
    }

    private fun readReceipt(c: Cursor): SideEffectReceipt = SideEffectReceipt(
        receiptId = c.getString(0),
        conversationId = c.getString(1),
        turnMessageId = c.getString(2),
        toolCallId = if (c.isNull(3)) null else c.getString(3),
        toolName = c.getString(4),
        actionKind = c.getString(5),
        reversible = c.getInt(6) != 0,
        status = c.getString(7),
        title = c.getString(8),
        summary = c.getString(9),
        inversePayloadJson = c.getString(10),
        createdAtMs = c.getLong(11),
        revertedAtMs = if (c.isNull(12)) null else c.getLong(12),
        statusDetail = if (c.isNull(13)) null else c.getString(13),
    )

    private fun readCheckpoint(c: Cursor): WorkspaceCheckpoint = WorkspaceCheckpoint(
        checkpointId = c.getString(0),
        conversationId = c.getString(1),
        turnMessageId = c.getString(2),
        relativePath = c.getString(3),
        existedBefore = c.getInt(4) != 0,
        snapshotFilePath = if (c.isNull(5)) null else c.getString(5),
        snapshotBytes = c.getLong(6),
        preSha256 = if (c.isNull(7)) null else c.getString(7),
        postSha256 = if (c.isNull(8)) null else c.getString(8),
        postModifiedMs = if (c.isNull(9)) null else c.getLong(9),
        status = c.getString(10),
        createdAtMs = c.getLong(11),
        revertedAtMs = if (c.isNull(12)) null else c.getLong(12),
        statusDetail = if (c.isNull(13)) null else c.getString(13),
    )

    companion object {
        const val MAX_TURNS_PER_CONVERSATION = 20
        const val MAX_TOTAL_SNAPSHOT_BYTES = 10L * 1024L * 1024L // 10 MiB

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
    }
}
