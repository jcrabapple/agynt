package us.snakepit.agynt.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.service.ReminderScheduler
import us.snakepit.agynt.ssh.RemoteGitChangeType
import us.snakepit.agynt.ssh.RemoteGitFileEntry
import us.snakepit.agynt.ssh.RemoteGitRollbackResult
import java.io.File

enum class RollbackItemStatus {
    REVERTED,
    SKIPPED,
    FAILED,
}

data class RollbackItemOutcome(
    val id: String,
    val title: String,
    val status: RollbackItemStatus,
    val detail: String,
)

data class RollbackExecutionReport(
    val outcomes: List<RollbackItemOutcome>,
) {
    val revertedCount: Int get() = outcomes.count { it.status == RollbackItemStatus.REVERTED }
    val skippedCount: Int get() = outcomes.count { it.status == RollbackItemStatus.SKIPPED }
    val failedCount: Int get() = outcomes.count { it.status == RollbackItemStatus.FAILED }
    val totalCount: Int get() = outcomes.size
    val hasIssues: Boolean get() = skippedCount > 0 || failedCount > 0

    fun formatUserNotice(): String? {
        if (outcomes.isEmpty()) return null
        if (!hasIssues) {
            return if (revertedCount == 1) {
                "Reverted 1 change: ${outcomes.first().title}."
            } else {
                "Reverted $revertedCount changes from discarded turns."
            }
        }
        val issueDetails = outcomes
            .filter { it.status != RollbackItemStatus.REVERTED }
            .joinToString("; ") { it.detail }
        return if (revertedCount > 0) {
            "Reverted $revertedCount of $totalCount changes. Skipped: $issueDetails."
        } else {
            "Could not revert: $issueDetails."
        }
    }
}

interface RollbackReminderAdapter {
    fun exists(reminderId: String): Boolean
    fun cancelAndDelete(reminderId: String): Boolean
}

interface RollbackCalendarAdapter {
    data class EventSnapshot(
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val description: String,
        val deleted: Boolean,
    ) {
        fun fingerprint(): String = TurnActionLedgerStore.sha256Hex("$title|$startMs|$endMs|$description")
    }

    fun getEvent(eventId: Long): EventSnapshot?
    fun deleteEvent(eventId: Long): Boolean
}

interface RollbackClipboardAdapter {
    fun readCurrentText(): String?
    fun writeText(text: String)
    fun clear()
}

interface RollbackWorkspaceAdapter {
    fun resolveFile(relativePath: String): File
    fun restoreBytes(relativePath: String, bytes: ByteArray)
    fun deleteFile(relativePath: String): Boolean
}

interface RollbackRemoteGitAdapter {
    fun restoreCheckpoint(
        checkpoint: RemoteGitCheckpoint,
        changedFiles: List<RemoteGitFileEntry>,
    ): RemoteGitRollbackResult
}

class AndroidRollbackReminderAdapter(
    private val context: Context,
    private val reminderStore: ReminderStore,
) : RollbackReminderAdapter {
    override fun exists(reminderId: String): Boolean = reminderStore.getReminder(reminderId) != null

    override fun cancelAndDelete(reminderId: String): Boolean {
        ReminderScheduler.cancelReminder(context, reminderId)
        return reminderStore.deleteReminder(reminderId)
    }
}

class AndroidRollbackCalendarAdapter(
    private val context: Context,
) : RollbackCalendarAdapter {
    override fun getEvent(eventId: Long): RollbackCalendarAdapter.EventSnapshot? {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val projection = arrayOf(
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.DELETED,
        )
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                RollbackCalendarAdapter.EventSnapshot(
                    title = c.getString(0).orEmpty(),
                    startMs = c.getLong(1),
                    endMs = c.getLong(2),
                    description = c.getString(3).orEmpty(),
                    deleted = c.getInt(4) != 0,
                )
            }
        }.getOrNull()
    }

    override fun deleteEvent(eventId: Long): Boolean {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return context.contentResolver.delete(uri, null, null) > 0
    }
}

class AndroidRollbackClipboardAdapter(
    private val context: Context,
) : RollbackClipboardAdapter {
    override fun readCurrentText(): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()
    }

    override fun writeText(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Agynt", text))
    }

    override fun clear() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Agynt", ""))
    }
}

class WorkspaceManagerRollbackAdapter(
    private val workspaceManager: AssistantWorkspaceManager,
) : RollbackWorkspaceAdapter {
    override fun resolveFile(relativePath: String): File = workspaceManager.resolveSafeWorkspaceFile(relativePath)

    override fun restoreBytes(relativePath: String, bytes: ByteArray) {
        workspaceManager.restoreFileFromCheckpoint(relativePath, bytes)
    }

    override fun deleteFile(relativePath: String): Boolean =
        workspaceManager.deleteFileFromCheckpoint(relativePath)
}

class TurnRollbackExecutor(
    private val ledgerStore: TurnActionLedgerStore,
    private val reminderAdapter: RollbackReminderAdapter,
    private val calendarAdapter: RollbackCalendarAdapter,
    private val clipboardAdapter: RollbackClipboardAdapter,
    private val workspaceAdapter: RollbackWorkspaceAdapter,
    private val remoteGitAdapter: RollbackRemoteGitAdapter? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private sealed interface PendingRollbackAction {
        val createdAtMs: Long
        data class ReceiptAction(val receipt: SideEffectReceipt) : PendingRollbackAction {
            override val createdAtMs: Long get() = receipt.createdAtMs
        }
        data class CheckpointAction(
            val checkpoint: WorkspaceCheckpoint,
            val linkedReceiptIds: List<String> = emptyList(),
        ) : PendingRollbackAction {
            override val createdAtMs: Long get() = checkpoint.createdAtMs
        }
        data class RemoteGitCheckpointAction(
            val checkpoint: RemoteGitCheckpoint,
        ) : PendingRollbackAction {
            override val createdAtMs: Long get() = checkpoint.createdAtMs
        }
    }

    fun rollbackTurns(
        conversationId: String,
        discardedTurnMessageIds: List<String>,
    ): RollbackExecutionReport {
        if (discardedTurnMessageIds.isEmpty()) return RollbackExecutionReport(emptyList())

        val pendingReceipts = ledgerStore.listReceiptsForTurns(
            conversationId = conversationId,
            turnMessageIds = discardedTurnMessageIds,
            pendingOnly = true,
        ).filter { it.reversible }

        val pendingCheckpoints = ledgerStore.listCheckpointsForTurns(
            conversationId = conversationId,
            turnMessageIds = discardedTurnMessageIds,
            pendingOnly = true,
        )

        val pendingRemoteGitCheckpoints = ledgerStore.listRemoteGitCheckpointsForTurns(
            conversationId = conversationId,
            turnMessageIds = discardedTurnMessageIds,
            pendingOnly = true,
        )

        val checkpointByTurnPath = pendingCheckpoints.associateBy { it.turnMessageId to it.relativePath }
        val linkedReceiptsByCheckpointId = mutableMapOf<String, MutableList<String>>()
        val actions = mutableListOf<PendingRollbackAction>()

        for (receipt in pendingReceipts) {
            if (receipt.actionKind == SideEffectActionKind.NOTES_APPEND) {
                val payload = parsePayload(receipt.inversePayloadJson)
                val relPath = payload["relativePath"]?.jsonPrimitive?.contentOrNull
                val matchingCheckpoint = if (relPath != null) {
                    checkpointByTurnPath[receipt.turnMessageId to relPath]
                } else {
                    null
                }
                if (matchingCheckpoint != null) {
                    linkedReceiptsByCheckpointId
                        .getOrPut(matchingCheckpoint.checkpointId) { mutableListOf() }
                        .add(receipt.receiptId)
                    continue
                }
            }
            actions.add(PendingRollbackAction.ReceiptAction(receipt))
        }

        for (checkpoint in pendingCheckpoints) {
            actions.add(
                PendingRollbackAction.CheckpointAction(
                    checkpoint = checkpoint,
                    linkedReceiptIds = linkedReceiptsByCheckpointId[checkpoint.checkpointId].orEmpty(),
                ),
            )
        }

        for (remoteCp in pendingRemoteGitCheckpoints) {
            actions.add(PendingRollbackAction.RemoteGitCheckpointAction(remoteCp))
        }

        // Execute strictly in reverse chronological order.
        actions.sortByDescending { it.createdAtMs }

        val outcomes = mutableListOf<RollbackItemOutcome>()
        for (action in actions) {
            when (action) {
                is PendingRollbackAction.ReceiptAction -> outcomes.add(revertReceiptInternal(action.receipt))
                is PendingRollbackAction.CheckpointAction -> outcomes.add(
                    revertCheckpointInternal(
                        checkpoint = action.checkpoint,
                        linkedReceiptIds = action.linkedReceiptIds,
                    ),
                )
                is PendingRollbackAction.RemoteGitCheckpointAction -> {
                    outcomes.addAll(rollbackRemoteGitCheckpoint(action.checkpoint))
                }
            }
        }
        return RollbackExecutionReport(outcomes)
    }

    fun rollbackRemoteGitCheckpoint(checkpoint: RemoteGitCheckpoint): List<RollbackItemOutcome> {
        if (!checkpoint.isGitRepo || checkpoint.preTreeOid.isNullOrBlank()) {
            val detail = "${checkpoint.hostLabel.ifBlank { checkpoint.workspacePath }} is not a Git repository"
            ledgerStore.updateRemoteGitCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.SKIPPED, detail)
            return listOf(
                RollbackItemOutcome(
                    id = checkpoint.checkpointId,
                    title = checkpoint.workspacePath,
                    status = RollbackItemStatus.SKIPPED,
                    detail = detail,
                ),
            )
        }
        if (checkpoint.changedFiles.isEmpty()) {
            ledgerStore.updateRemoteGitCheckpointStatus(
                checkpoint.checkpointId,
                SideEffectStatus.REVERTED,
                "No remote file changes in turn",
            )
            return emptyList()
        }
        val adapter = remoteGitAdapter
        if (adapter == null) {
            val detail = "Remote Git rollback adapter is unavailable"
            ledgerStore.updateRemoteGitCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.FAILED, detail)
            return listOf(
                RollbackItemOutcome(
                    id = checkpoint.checkpointId,
                    title = checkpoint.workspacePath,
                    status = RollbackItemStatus.FAILED,
                    detail = detail,
                ),
            )
        }
        return try {
            val result = adapter.restoreCheckpoint(checkpoint, checkpoint.changedFiles)
            if (!result.isGitRepo) {
                val detail = "${checkpoint.hostLabel.ifBlank { checkpoint.workspacePath }} is not a Git repository"
                ledgerStore.updateRemoteGitCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.SKIPPED, detail)
                return listOf(
                    RollbackItemOutcome(
                        id = checkpoint.checkpointId,
                        title = checkpoint.workspacePath,
                        status = RollbackItemStatus.SKIPPED,
                        detail = detail,
                    ),
                )
            }
            val outcomes = mutableListOf<RollbackItemOutcome>()
            for (path in result.restoredPaths) {
                outcomes.add(
                    RollbackItemOutcome(
                        id = "${checkpoint.checkpointId}:$path",
                        title = path,
                        status = RollbackItemStatus.REVERTED,
                        detail = "Restored $path",
                    ),
                )
            }
            for (path in result.deletedPaths) {
                outcomes.add(
                    RollbackItemOutcome(
                        id = "${checkpoint.checkpointId}:$path",
                        title = path,
                        status = RollbackItemStatus.REVERTED,
                        detail = "Deleted created file $path",
                    ),
                )
            }
            for (path in result.skippedConflicts) {
                outcomes.add(
                    RollbackItemOutcome(
                        id = "${checkpoint.checkpointId}:$path",
                        title = path,
                        status = RollbackItemStatus.SKIPPED,
                        detail = "$path was modified externally",
                    ),
                )
            }
            for ((path, err) in result.failedPaths) {
                outcomes.add(
                    RollbackItemOutcome(
                        id = "${checkpoint.checkpointId}:$path",
                        title = path,
                        status = RollbackItemStatus.FAILED,
                        detail = err,
                    ),
                )
            }
            val totalReverted = result.restoredPaths.size + result.deletedPaths.size
            val status = when {
                result.failedPaths.isNotEmpty() && totalReverted == 0 -> SideEffectStatus.FAILED
                result.skippedConflicts.isNotEmpty() && totalReverted == 0 -> SideEffectStatus.SKIPPED
                else -> SideEffectStatus.REVERTED
            }
            val summaryDetail = buildString {
                if (totalReverted > 0) append("Reverted $totalReverted file${if (totalReverted == 1) "" else "s"}")
                if (result.skippedConflicts.isNotEmpty()) {
                    if (isNotEmpty()) append("; ")
                    append("skipped externally modified: ${result.skippedConflicts.joinToString(", ")}")
                }
                if (result.failedPaths.isNotEmpty()) {
                    if (isNotEmpty()) append("; ")
                    append("failed: ${result.failedPaths.keys.joinToString(", ")}")
                }
            }.ifBlank { "No remote files reverted" }
            ledgerStore.updateRemoteGitCheckpointStatus(checkpoint.checkpointId, status, summaryDetail)
            outcomes
        } catch (t: Throwable) {
            val detail = "${checkpoint.workspacePath}: ${t.message ?: t::class.java.simpleName}"
            ledgerStore.updateRemoteGitCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.FAILED, detail)
            listOf(
                RollbackItemOutcome(
                    id = checkpoint.checkpointId,
                    title = checkpoint.workspacePath,
                    status = RollbackItemStatus.FAILED,
                    detail = detail,
                ),
            )
        }
    }

    fun undoReceipt(receiptId: String): RollbackItemOutcome {
        val receipt = ledgerStore.getReceipt(receiptId)
            ?: return RollbackItemOutcome(
                id = receiptId,
                title = "Action",
                status = RollbackItemStatus.SKIPPED,
                detail = "Receipt not found",
            )
        if (!receipt.reversible) {
            return RollbackItemOutcome(
                id = receipt.receiptId,
                title = receipt.title,
                status = RollbackItemStatus.SKIPPED,
                detail = "${receipt.title} cannot be undone",
            )
        }
        if (receipt.status == SideEffectStatus.REVERTED) {
            return RollbackItemOutcome(
                id = receipt.receiptId,
                title = receipt.title,
                status = RollbackItemStatus.SKIPPED,
                detail = "${receipt.title} was already reverted",
            )
        }
        return revertReceiptInternal(receipt)
    }

    private fun revertReceiptInternal(receipt: SideEffectReceipt): RollbackItemOutcome {
        val payload = parsePayload(receipt.inversePayloadJson)
        return try {
            when (receipt.actionKind) {
                SideEffectActionKind.REMINDER_CREATE -> revertReminder(receipt, payload)
                SideEffectActionKind.CALENDAR_CREATE_EVENT -> revertCalendarEvent(receipt, payload)
                SideEffectActionKind.CLIPBOARD_WRITE -> revertClipboard(receipt, payload)
                SideEffectActionKind.NOTES_APPEND -> revertNotesAppend(receipt, payload)
                else -> {
                    val detail = "${receipt.title} is not reversible"
                    ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
                    RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
                }
            }
        } catch (t: Throwable) {
            val detail = "${receipt.title}: ${t.message ?: t::class.java.simpleName}"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.FAILED, detail)
            RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.FAILED, detail)
        }
    }

    private fun revertReminder(receipt: SideEffectReceipt, payload: JsonObject): RollbackItemOutcome {
        val reminderId = payload["reminderId"]?.jsonPrimitive?.contentOrNull
            ?: run {
                val detail = "Missing reminder ID for ${receipt.title}"
                ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
                return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
            }
        if (!reminderAdapter.exists(reminderId)) {
            val detail = "Reminder '${receipt.title}' was already deleted"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
        }
        reminderAdapter.cancelAndDelete(reminderId)
        val detail = "Cancelled reminder '${receipt.title}'"
        ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.REVERTED, detail)
        return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.REVERTED, detail)
    }

    private fun revertCalendarEvent(receipt: SideEffectReceipt, payload: JsonObject): RollbackItemOutcome {
        val eventId = payload["eventId"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: payload["eventId"]?.jsonPrimitive?.longOrNull
            ?: run {
                val detail = "Missing calendar event ID for ${receipt.title}"
                ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
                return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
            }
        val current = calendarAdapter.getEvent(eventId)
        if (current == null || current.deleted) {
            val detail = "Calendar event '${receipt.title}' was already deleted"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
        }
        val expectedFingerprint = payload["fingerprint"]?.jsonPrimitive?.contentOrNull
        if (!expectedFingerprint.isNullOrBlank() && current.fingerprint() != expectedFingerprint) {
            val detail = "Calendar event '${receipt.title}' was modified externally"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
        }
        val deleted = calendarAdapter.deleteEvent(eventId)
        if (!deleted) {
            val detail = "Calendar event '${receipt.title}' could not be deleted"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
        }
        val detail = "Deleted calendar event '${receipt.title}'"
        ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.REVERTED, detail)
        return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.REVERTED, detail)
    }

    private fun revertClipboard(receipt: SideEffectReceipt, payload: JsonObject): RollbackItemOutcome {
        val writtenText = payload["writtenText"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val hadPriorClip = payload["hadPriorClip"]?.jsonPrimitive?.booleanOrNull ?: false
        val priorText = payload["priorText"]?.jsonPrimitive?.contentOrNull

        val currentClipboard = clipboardAdapter.readCurrentText()
        if (currentClipboard != writtenText) {
            val detail = "Clipboard changed since agent wrote it"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
        }
        if (hadPriorClip && priorText != null) {
            clipboardAdapter.writeText(priorText)
        } else {
            clipboardAdapter.clear()
        }
        val detail = if (hadPriorClip) "Restored prior clipboard" else "Cleared agent clipboard entry"
        ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.REVERTED, detail)
        return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.REVERTED, detail)
    }

    private fun revertNotesAppend(receipt: SideEffectReceipt, payload: JsonObject): RollbackItemOutcome {
        val relativePath = payload["relativePath"]?.jsonPrimitive?.contentOrNull
            ?: run {
                val detail = "Missing file path for ${receipt.title}"
                ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
                return RollbackItemOutcome(receipt.receiptId, receipt.title, RollbackItemStatus.SKIPPED, detail)
            }
        val checkpoint = ledgerStore.getCheckpointByTurnAndPath(
            conversationId = receipt.conversationId,
            turnMessageId = receipt.turnMessageId,
            relativePath = relativePath,
        )
        if (checkpoint != null && checkpoint.status == SideEffectStatus.PENDING) {
            return revertCheckpointInternal(checkpoint, linkedReceiptIds = listOf(receipt.receiptId))
        }

        // Fallback if workspace checkpoint was not recorded or already pruned
        val existedBefore = payload["existedBefore"]?.jsonPrimitive?.booleanOrNull ?: false
        val postSha256 = payload["postSha256"]?.jsonPrimitive?.contentOrNull
        val priorContent = payload["priorContent"]?.jsonPrimitive?.contentOrNull
        val targetFile = workspaceAdapter.resolveFile(relativePath)
        val currentSha = if (targetFile.isFile) {
            TurnActionLedgerStore.sha256Hex(targetFile.readBytes())
        } else {
            null
        }
        if (postSha256 != null && currentSha != postSha256) {
            val detail = "$relativePath was modified externally"
            ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
            return RollbackItemOutcome(receipt.receiptId, relativePath, RollbackItemStatus.SKIPPED, detail)
        }
        if (existedBefore) {
            if (priorContent == null) {
                val detail = "Snapshot for $relativePath is no longer available"
                ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.SKIPPED, detail)
                return RollbackItemOutcome(receipt.receiptId, relativePath, RollbackItemStatus.SKIPPED, detail)
            }
            workspaceAdapter.restoreBytes(relativePath, priorContent.toByteArray(Charsets.UTF_8))
        } else {
            workspaceAdapter.deleteFile(relativePath)
        }
        val detail = if (existedBefore) "Restored $relativePath" else "Deleted created file $relativePath"
        ledgerStore.updateReceiptStatus(receipt.receiptId, SideEffectStatus.REVERTED, detail)
        return RollbackItemOutcome(receipt.receiptId, relativePath, RollbackItemStatus.REVERTED, detail)
    }

    private fun revertCheckpointInternal(
        checkpoint: WorkspaceCheckpoint,
        linkedReceiptIds: List<String>,
    ): RollbackItemOutcome {
        return try {
            val targetFile = workspaceAdapter.resolveFile(checkpoint.relativePath)
            val currentSha = if (targetFile.isFile) {
                TurnActionLedgerStore.sha256Hex(targetFile.readBytes())
            } else {
                null
            }
            // Conflict detection: compare current file hash with recorded post-mutation hash
            if (checkpoint.postSha256 != null && currentSha != checkpoint.postSha256) {
                val detail = "${checkpoint.relativePath} was modified externally"
                ledgerStore.updateCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.SKIPPED, detail)
                linkedReceiptIds.forEach {
                    ledgerStore.updateReceiptStatus(it, SideEffectStatus.SKIPPED, detail)
                }
                return RollbackItemOutcome(checkpoint.checkpointId, checkpoint.relativePath, RollbackItemStatus.SKIPPED, detail)
            }
            if (checkpoint.postSha256 == null && currentSha != null) {
                // File was deleted during turn, but now exists again (re-created externally)
                val detail = "${checkpoint.relativePath} was recreated externally"
                ledgerStore.updateCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.SKIPPED, detail)
                linkedReceiptIds.forEach {
                    ledgerStore.updateReceiptStatus(it, SideEffectStatus.SKIPPED, detail)
                }
                return RollbackItemOutcome(checkpoint.checkpointId, checkpoint.relativePath, RollbackItemStatus.SKIPPED, detail)
            }

            if (checkpoint.existedBefore) {
                val priorBytes = ledgerStore.readSnapshotBytes(checkpoint)
                if (priorBytes == null) {
                    val detail = "Snapshot for ${checkpoint.relativePath} is missing"
                    ledgerStore.updateCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.SKIPPED, detail)
                    linkedReceiptIds.forEach {
                        ledgerStore.updateReceiptStatus(it, SideEffectStatus.SKIPPED, detail)
                    }
                    return RollbackItemOutcome(checkpoint.checkpointId, checkpoint.relativePath, RollbackItemStatus.SKIPPED, detail)
                }
                workspaceAdapter.restoreBytes(checkpoint.relativePath, priorBytes)
            } else {
                workspaceAdapter.deleteFile(checkpoint.relativePath)
            }

            val detail = if (checkpoint.existedBefore) {
                "Restored ${checkpoint.relativePath}"
            } else {
                "Deleted created file ${checkpoint.relativePath}"
            }
            ledgerStore.updateCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.REVERTED, detail)
            linkedReceiptIds.forEach {
                ledgerStore.updateReceiptStatus(it, SideEffectStatus.REVERTED, detail)
            }
            RollbackItemOutcome(checkpoint.checkpointId, checkpoint.relativePath, RollbackItemStatus.REVERTED, detail)
        } catch (t: Throwable) {
            val detail = "${checkpoint.relativePath}: ${t.message ?: t::class.java.simpleName}"
            ledgerStore.updateCheckpointStatus(checkpoint.checkpointId, SideEffectStatus.FAILED, detail)
            linkedReceiptIds.forEach {
                ledgerStore.updateReceiptStatus(it, SideEffectStatus.FAILED, detail)
            }
            RollbackItemOutcome(checkpoint.checkpointId, checkpoint.relativePath, RollbackItemStatus.FAILED, detail)
        }
    }

    private fun parsePayload(raw: String): JsonObject =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse { JsonObject(emptyMap()) }
}
