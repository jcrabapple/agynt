package us.snakepit.agynt.ui

import android.net.Uri
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.ZipImportPreview
import java.util.UUID

sealed interface MemoryEditorState {
    data object Closed : MemoryEditorState
    data class Loading(val entry: MemoryFileEntry) : MemoryEditorState
    data class Ready(val entry: MemoryFileEntry, val originalContent: String) : MemoryEditorState
    data class Error(val entry: MemoryFileEntry, val message: String) : MemoryEditorState
}

sealed interface ZipImportPreviewState {
    data object Closed : ZipImportPreviewState
    data class Inspecting(val uri: Uri) : ZipImportPreviewState
    data class Ready(val uri: Uri, val preview: ZipImportPreview) : ZipImportPreviewState
    data class Error(val uri: Uri, val message: String) : ZipImportPreviewState
}

sealed class PendingUndoAction(
    val id: String = UUID.randomUUID().toString(),
    val message: String,
) {
    class MemoryFile(
        val relativePath: String,
        val content: String,
    ) : PendingUndoAction(message = "Deleted $relativePath")

    class Routine(
        val record: RoutineRecord,
    ) : PendingUndoAction(message = "Deleted ${record.title}")

    class InboxItem(
        val record: InboxItemRecord,
    ) : PendingUndoAction(message = "Deleted ${record.title}")

    class SandboxFile(
        val relativePath: String,
        val bytes: ByteArray,
    ) : PendingUndoAction(message = "Deleted $relativePath")
}
