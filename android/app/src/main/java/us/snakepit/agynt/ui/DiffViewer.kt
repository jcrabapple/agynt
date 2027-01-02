package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ssh.SshGitCommandBuilder
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity

enum class DiffSection(val label: String) {
    UNSTAGED("Unstaged"),
    STAGED("Staged"),
    UNTRACKED("Untracked"),
}

enum class DiffLineType {
    HUNK,
    CONTEXT,
    ADDED,
    REMOVED,
}

@Immutable
data class DiffLineEntry(
    val type: DiffLineType,
    val text: String,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null,
    val hunkOldStart: Int? = null,
    val hunkOldCount: Int? = null,
    val hunkNewStart: Int? = null,
    val hunkNewCount: Int? = null,
)

@Immutable
data class DiffFileBlock(
    val filePath: String,
    val added: Int,
    val removed: Int,
    val lines: List<DiffLineEntry>,
    val section: DiffSection = DiffSection.UNSTAGED,
    val statusCode: String? = null,
    val isBinary: Boolean = false,
    val isTruncated: Boolean = false,
    val hostId: String? = null,
    val hostLabel: String? = null,
    val workspacePath: String? = null,
    val childConversationId: String? = null,
)

@Immutable
data class ParsedDiffWorkspace(
    val unstaged: List<DiffFileBlock> = emptyList(),
    val staged: List<DiffFileBlock> = emptyList(),
    val untracked: List<DiffFileBlock> = emptyList(),
) {
    val totalFiles: Int
        get() = unstaged.size + staged.size + untracked.size

    val isEmpty: Boolean
        get() = totalFiles == 0

    val allBlocks: List<DiffFileBlock>
        get() = unstaged + staged + untracked

    fun blocksFor(section: DiffSection): List<DiffFileBlock> = when (section) {
        DiffSection.UNSTAGED -> unstaged
        DiffSection.STAGED -> staged
        DiffSection.UNTRACKED -> untracked
    }

    fun withHostMetadata(
        hostId: String?,
        hostLabel: String?,
        workspacePath: String?,
        childConversationId: String?,
    ): ParsedDiffWorkspace = copy(
        unstaged = unstaged.map {
            it.copy(
                hostId = hostId,
                hostLabel = hostLabel,
                workspacePath = workspacePath,
                childConversationId = childConversationId,
            )
        },
        staged = staged.map {
            it.copy(
                hostId = hostId,
                hostLabel = hostLabel,
                workspacePath = workspacePath,
                childConversationId = childConversationId,
            )
        },
        untracked = untracked.map {
            it.copy(
                hostId = hostId,
                hostLabel = hostLabel,
                workspacePath = workspacePath,
                childConversationId = childConversationId,
            )
        },
    )
}

@Immutable
data class DiffCommentTarget(
    val section: DiffSection,
    val filePath: String,
    val startLine: Int?,
    val endLine: Int?,
    val hostId: String? = null,
    val hostLabel: String? = null,
    val workspacePath: String? = null,
    val childConversationId: String? = null,
) {
    val shortFileName: String
        get() = filePath.substringAfterLast('/')

    val displayHeader: String
        get() = when {
            startLine != null && endLine != null -> "Comment on $shortFileName · L$startLine-L$endLine"
            startLine != null -> "Comment on $shortFileName · L$startLine"
            else -> "Comment on $shortFileName"
        }

    val anchorReference: String
        get() = when {
            startLine != null && endLine != null -> "@$filePath:L$startLine-L$endLine"
            startLine != null -> "@$filePath:L$startLine-L$startLine"
            else -> "@$filePath"
        }
}

@Immutable
data class DiffReviewComment(
    val id: String,
    val filePath: String,
    val startLine: Int?,
    val endLine: Int?,
    val note: String,
    val hostId: String? = null,
    val hostLabel: String? = null,
    val workspacePath: String? = null,
    val childConversationId: String? = null,
) {
    val anchorReference: String
        get() = when {
            startLine != null && endLine != null -> "@$filePath:L$startLine-L$endLine"
            startLine != null -> "@$filePath:L$startLine-L$startLine"
            else -> "@$filePath"
        }
}

object DiffReviewFormatter {
    fun formatComments(comments: List<DiffReviewComment>): String {
        if (comments.isEmpty()) return ""
        return buildString {
            appendLine("Review comments on changed files:")
            comments.forEach { comment ->
                append("- ")
                append(comment.anchorReference)
                append(": ")
                appendLine(comment.note.trim())
            }
        }.trimEnd()
    }

    fun groupByConversation(comments: List<DiffReviewComment>): Map<String, String> {
        if (comments.isEmpty()) return emptyMap()
        val grouped = LinkedHashMap<String, MutableList<DiffReviewComment>>()
        comments.forEach { comment ->
            val convId = comment.childConversationId?.trim().orEmpty()
            if (convId.isNotEmpty() && comment.note.isNotBlank()) {
                grouped.getOrPut(convId) { mutableListOf() }.add(comment)
            }
        }
        val formatted = LinkedHashMap<String, String>(grouped.size)
        grouped.forEach { (convId, convComments) ->
            val body = formatComments(convComments)
            if (body.isNotBlank()) {
                formatted[convId] = body
            }
        }
        return formatted
    }

    fun mergeIntoDraft(currentDraft: String, reviewText: String): String {
        val cleanReview = reviewText.trim()
        if (cleanReview.isEmpty()) return currentDraft
        val cleanDraft = currentDraft.trimEnd()
        return if (cleanDraft.isEmpty()) cleanReview else "$cleanDraft\n\n$cleanReview"
    }
}

object CloudDiffExtractor {
    const val REQUEST_LATEST_DIFF_PROMPT =
        "Please output the latest git status --short and unified git diff of all modified files in a ```diff code block."

    private val fencedDiffRegex = Regex(
        pattern = "```(?:diff|patch)\\s*\\n([\\s\\S]*?)\\n```",
        options = setOf(RegexOption.IGNORE_CASE),
    )

    fun extractFromTimeline(items: List<TimelineItem>): String {
        if (items.isEmpty()) return ""
        val extracted = mutableListOf<String>()

        items.forEach { item ->
            when (item) {
                is TimelineItem.ToolCallBlock -> {
                    val detail = item.detail.trim()
                    if (detail.isNotEmpty()) {
                        extractDiffSegments(detail).forEach { extracted.add(it) }
                    }
                }
                is TimelineItem.AssistantMessage -> {
                    val text = item.text.trim()
                    if (text.isNotEmpty()) {
                        extractDiffSegments(text).forEach { extracted.add(it) }
                    }
                }
                else -> Unit
            }
        }

        if (extracted.isEmpty()) return ""
        return extracted.distinct().joinToString("\n\n")
    }

    private fun extractDiffSegments(source: String): List<String> {
        val normalized = source.replace("\r\n", "\n")
        val results = mutableListOf<String>()

        fencedDiffRegex.findAll(normalized).forEach { match ->
            val inner = match.groupValues[1].trim()
            if (looksLikeUnifiedDiffOrStatus(inner)) {
                results.add(inner)
            }
        }

        if (results.isEmpty() && looksLikeUnifiedDiffOrStatus(normalized)) {
            val idxDiff = normalized.indexOf("diff --git ")
            val idxHeader = normalized.indexOf("--- ")
            val startIdx = when {
                idxDiff >= 0 -> idxDiff
                idxHeader >= 0 -> idxHeader
                else -> 0
            }
            val candidate = normalized.substring(startIdx).trim()
            if (candidate.isNotEmpty()) {
                results.add(candidate)
            }
        }

        return results
    }

    private fun looksLikeUnifiedDiffOrStatus(text: String): Boolean {
        if (text.contains("diff --git ")) return true
        if (text.contains("\n@@ ") || text.startsWith("@@ ")) {
            return text.contains("--- ") || text.contains("+++ ")
        }
        return false
    }
}

@Immutable
sealed interface DiffRow {
    val id: String
    val contentType: String

    @Immutable
    data class FileHeader(
        override val id: String,
        val fileIndex: Int,
        val filePath: String,
        val added: Int,
        val removed: Int,
        val hasLines: Boolean,
        val section: DiffSection = DiffSection.UNSTAGED,
        val statusCode: String? = null,
        val isBinary: Boolean = false,
        val isTruncated: Boolean = false,
        val firstLineNum: Int? = null,
        val lastLineNum: Int? = null,
        val hostId: String? = null,
        val hostLabel: String? = null,
        val workspacePath: String? = null,
        val childConversationId: String? = null,
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_file_header"
        }
    }

    @Immutable
    data class DiffLine(
        override val id: String,
        val fileIndex: Int,
        val lineIndex: Int,
        val type: DiffLineType,
        val text: String,
        val isFirstLineInFile: Boolean,
        val isLastLineInFile: Boolean,
        val section: DiffSection = DiffSection.UNSTAGED,
        val filePath: String = "",
        val oldLineNumber: Int? = null,
        val newLineNumber: Int? = null,
        val hunkOldStart: Int? = null,
        val hunkOldCount: Int? = null,
        val hunkNewStart: Int? = null,
        val hunkNewCount: Int? = null,
        val hostId: String? = null,
        val hostLabel: String? = null,
        val workspacePath: String? = null,
        val childConversationId: String? = null,
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_line"
        }
    }

    @Immutable
    data class FileNotice(
        override val id: String,
        val fileIndex: Int,
        val message: String,
        val isWarning: Boolean = false,
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_file_notice"
        }
    }

    @Immutable
    data class InlineCommentEditor(
        override val id: String,
        val fileIndex: Int,
        val target: DiffCommentTarget,
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_inline_comment"
        }
    }

    @Immutable
    data class FileFooterSpacer(
        override val id: String,
        val fileIndex: Int,
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_file_footer_spacer"
        }
    }
}

@Immutable
data class ParsedDiffState(
    val rows: List<DiffRow> = emptyList(),
    val workspace: ParsedDiffWorkspace = ParsedDiffWorkspace(),
    val unstagedRows: List<DiffRow> = emptyList(),
    val stagedRows: List<DiffRow> = emptyList(),
    val untrackedRows: List<DiffRow> = emptyList(),
    val rawFallbackText: String? = null,
    val isEmpty: Boolean = true,
) {
    fun rowsFor(section: DiffSection): List<DiffRow> = when (section) {
        DiffSection.UNSTAGED -> if (unstagedRows.isNotEmpty() || !workspace.isEmpty) unstagedRows else rows
        DiffSection.STAGED -> stagedRows
        DiffSection.UNTRACKED -> untrackedRows
    }
}

@Immutable
data class DiffUiState(
    val parsed: ParsedDiffState = ParsedDiffState(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

object DiffParser {
    private val hunkHeaderRegex = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@.*""")
    private val gitStatusLineRegex = Regex("""^([ MADRCU?!]{2}) (.+)$""")

    private data class ParsedStatusEntry(
        val code: String,
        val filePath: String,
        val sections: List<DiffSection>,
    )

    fun parse(rawDiff: String): List<DiffFileBlock> {
        if (rawDiff.isBlank()) return emptyList()
        val workspace = parseWorkspace(rawDiff)
        return workspace.unstaged + workspace.staged + workspace.untracked
    }

    fun parseWorkspace(rawDiff: String): ParsedDiffWorkspace {
        if (rawDiff.isBlank()) return ParsedDiffWorkspace()

        val hasStructuredMarkers = rawDiff.contains(SshGitCommandBuilder.STATUS_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.UNSTAGED_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.STAGED_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.UNTRACKED_MARKER)

        return if (hasStructuredMarkers) {
            parseStructured(rawDiff)
        } else {
            parsePlainWithLeadingStatus(rawDiff)
        }
    }

    fun flatten(blocks: List<DiffFileBlock>): List<DiffRow> {
        if (blocks.isEmpty()) return emptyList()

        var estimatedSize = 0
        for (block in blocks) {
            estimatedSize += block.lines.size + 2
        }
        val rows = ArrayList<DiffRow>(estimatedSize)

        blocks.forEachIndexed { fileIndex, block ->
            val lineCount = block.lines.size
            val firstLineNum = block.lines.firstNotNullOfOrNull { it.newLineNumber ?: it.oldLineNumber }
            val lastLineNum = block.lines.lastOrNull { (it.newLineNumber ?: it.oldLineNumber) != null }
                ?.let { it.newLineNumber ?: it.oldLineNumber }
            rows.add(
                DiffRow.FileHeader(
                    id = "file:$fileIndex:header:${block.filePath}",
                    fileIndex = fileIndex,
                    filePath = block.filePath,
                    added = block.added,
                    removed = block.removed,
                    hasLines = lineCount > 0,
                    section = block.section,
                    statusCode = block.statusCode,
                    isBinary = block.isBinary,
                    isTruncated = block.isTruncated,
                    firstLineNum = firstLineNum,
                    lastLineNum = lastLineNum ?: firstLineNum,
                    hostId = block.hostId,
                    hostLabel = block.hostLabel,
                    workspacePath = block.workspacePath,
                    childConversationId = block.childConversationId,
                ),
            )
            block.lines.forEachIndexed { lineIndex, entry ->
                rows.add(
                    DiffRow.DiffLine(
                        id = "file:$fileIndex:line:$lineIndex",
                        fileIndex = fileIndex,
                        lineIndex = lineIndex,
                        type = entry.type,
                        text = entry.text,
                        isFirstLineInFile = lineIndex == 0,
                        isLastLineInFile = lineIndex == lineCount - 1,
                        section = block.section,
                        filePath = block.filePath,
                        oldLineNumber = entry.oldLineNumber,
                        newLineNumber = entry.newLineNumber,
                        hunkOldStart = entry.hunkOldStart,
                        hunkOldCount = entry.hunkOldCount,
                        hunkNewStart = entry.hunkNewStart,
                        hunkNewCount = entry.hunkNewCount,
                        hostId = block.hostId,
                        hostLabel = block.hostLabel,
                        workspacePath = block.workspacePath,
                        childConversationId = block.childConversationId,
                    ),
                )
            }
            rows.add(
                DiffRow.FileFooterSpacer(
                    id = "file:$fileIndex:footer",
                    fileIndex = fileIndex,
                ),
            )
        }
        return rows
    }

    fun parseToState(
        rawDiff: String,
        hostId: String? = null,
        hostLabel: String? = null,
        workspacePath: String? = null,
        childConversationId: String? = null,
    ): ParsedDiffState {
        if (rawDiff.isBlank()) {
            return ParsedDiffState(
                rows = emptyList(),
                workspace = ParsedDiffWorkspace(),
                rawFallbackText = null,
                isEmpty = true,
            )
        }
        val hasStructuredMarkers = rawDiff.contains(SshGitCommandBuilder.STATUS_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.UNSTAGED_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.STAGED_MARKER) ||
            rawDiff.contains(SshGitCommandBuilder.UNTRACKED_MARKER)

        val rawWorkspace = parseWorkspace(rawDiff)
        val workspace = if (hostId != null || hostLabel != null || workspacePath != null || childConversationId != null) {
            rawWorkspace.withHostMetadata(
                hostId = hostId,
                hostLabel = hostLabel,
                workspacePath = workspacePath,
                childConversationId = childConversationId,
            )
        } else {
            rawWorkspace
        }
        if (workspace.isEmpty) {
            return ParsedDiffState(
                rows = emptyList(),
                workspace = workspace,
                rawFallbackText = rawDiff.trim(),
                isEmpty = false,
            )
        }

        val unstagedRows = flatten(workspace.unstaged)
        val stagedRows = flatten(workspace.staged)
        val untrackedRows = flatten(workspace.untracked)

        val allBlocksEmptyLines = workspace.unstaged.all { it.lines.isEmpty() } &&
            workspace.staged.all { it.lines.isEmpty() } &&
            workspace.untracked.all { it.lines.isEmpty() }

        if (!hasStructuredMarkers && allBlocksEmptyLines && !rawDiff.contains("diff --git ")) {
            return ParsedDiffState(
                rows = emptyList(),
                workspace = workspace,
                unstagedRows = unstagedRows,
                stagedRows = stagedRows,
                untrackedRows = untrackedRows,
                rawFallbackText = rawDiff.trim(),
                isEmpty = false,
            )
        }

        val combinedRows = if (workspace.staged.isEmpty() && workspace.untracked.isEmpty()) {
            unstagedRows
        } else {
            flatten(workspace.unstaged + workspace.staged + workspace.untracked)
        }

        return ParsedDiffState(
            rows = combinedRows,
            workspace = workspace,
            unstagedRows = unstagedRows,
            stagedRows = stagedRows,
            untrackedRows = untrackedRows,
            rawFallbackText = null,
            isEmpty = false,
        )
    }

    private fun stripCr(rawLine: String): String =
        if (rawLine.isNotEmpty() && rawLine[rawLine.length - 1] == '\r') {
            rawLine.substring(0, rawLine.length - 1)
        } else {
            rawLine
        }

    private fun parseStructured(rawDiff: String): ParsedDiffWorkspace {
        val statusLines = mutableListOf<String>()
        val unstagedLines = mutableListOf<String>()
        val stagedLines = mutableListOf<String>()
        val untrackedLines = mutableListOf<String>()

        var mode = 0 // 0=none, 1=status, 2=unstaged, 3=staged, 4=untracked
        for (rawLine in rawDiff.lineSequence()) {
            val line = stripCr(rawLine)
            when (line) {
                SshGitCommandBuilder.STATUS_MARKER -> mode = 1
                SshGitCommandBuilder.UNSTAGED_MARKER -> mode = 2
                SshGitCommandBuilder.STAGED_MARKER -> mode = 3
                SshGitCommandBuilder.UNTRACKED_MARKER -> mode = 4
                else -> when (mode) {
                    1 -> statusLines.add(line)
                    2 -> unstagedLines.add(line)
                    3 -> stagedLines.add(line)
                    4 -> untrackedLines.add(line)
                }
            }
        }

        val statusEntries = parseStatusLines(statusLines)
        val unstagedBlocks = parseUnifiedDiffLines(unstagedLines.asSequence(), DiffSection.UNSTAGED).toMutableList()
        val stagedBlocks = parseUnifiedDiffLines(stagedLines.asSequence(), DiffSection.STAGED).toMutableList()
        val untrackedBlocks = parseUntrackedSection(untrackedLines).toMutableList()

        mergeStatusEntries(statusEntries, unstagedBlocks, stagedBlocks, untrackedBlocks)

        return ParsedDiffWorkspace(
            unstaged = unstagedBlocks,
            staged = stagedBlocks,
            untracked = untrackedBlocks,
        )
    }

    private fun parsePlainWithLeadingStatus(rawDiff: String): ParsedDiffWorkspace {
        val leadingLines = mutableListOf<String>()
        val diffLines = ArrayList<String>()
        var sawDiffHeader = false

        for (rawLine in rawDiff.lineSequence()) {
            val line = stripCr(rawLine)
            if (!sawDiffHeader) {
                if (line.startsWith("diff --git ") || line.startsWith("--- ")) {
                    sawDiffHeader = true
                    diffLines.add(line)
                } else {
                    leadingLines.add(line)
                }
            } else {
                diffLines.add(line)
            }
        }

        val statusEntries = parseStatusLines(leadingLines)
        val unstagedBlocks = parseUnifiedDiffLines(diffLines.asSequence(), DiffSection.UNSTAGED).toMutableList()
        val stagedBlocks = mutableListOf<DiffFileBlock>()
        val untrackedBlocks = mutableListOf<DiffFileBlock>()

        mergeStatusEntries(statusEntries, unstagedBlocks, stagedBlocks, untrackedBlocks)

        return ParsedDiffWorkspace(
            unstaged = unstagedBlocks,
            staged = stagedBlocks,
            untracked = untrackedBlocks,
        )
    }

    private fun parseStatusLines(lines: List<String>): List<ParsedStatusEntry> {
        if (lines.isEmpty()) return emptyList()
        val entries = mutableListOf<ParsedStatusEntry>()
        for (rawLine in lines) {
            if (rawLine.length < 4) continue
            val match = gitStatusLineRegex.matchEntire(rawLine) ?: continue
            val code = match.groupValues[1]
            if (code == "  ") continue
            val rawPath = match.groupValues[2].trim()
            val resolvedPath = unquoteGitPath(
                if (rawPath.contains(" -> ")) rawPath.substringAfter(" -> ").trim() else rawPath,
            )
            if (resolvedPath.isEmpty()) continue

            val indexChar = code[0]
            val workTreeChar = code[1]
            val sections = buildList {
                if (code == "??") {
                    add(DiffSection.UNTRACKED)
                } else {
                    if (workTreeChar != ' ' && workTreeChar != '?') add(DiffSection.UNSTAGED)
                    if (indexChar != ' ' && indexChar != '?') add(DiffSection.STAGED)
                }
            }
            if (sections.isNotEmpty()) {
                entries.add(ParsedStatusEntry(code = code, filePath = resolvedPath, sections = sections))
            }
        }
        return entries
    }

    private fun mergeStatusEntries(
        statusEntries: List<ParsedStatusEntry>,
        unstagedBlocks: MutableList<DiffFileBlock>,
        stagedBlocks: MutableList<DiffFileBlock>,
        untrackedBlocks: MutableList<DiffFileBlock>,
    ) {
        for (entry in statusEntries) {
            for (section in entry.sections) {
                val targetList = when (section) {
                    DiffSection.UNSTAGED -> unstagedBlocks
                    DiffSection.STAGED -> stagedBlocks
                    DiffSection.UNTRACKED -> untrackedBlocks
                }
                val existingIdx = targetList.indexOfFirst { it.filePath == entry.filePath }
                if (existingIdx >= 0) {
                    val existing = targetList[existingIdx]
                    if (existing.statusCode == null) {
                        targetList[existingIdx] = existing.copy(statusCode = entry.code)
                    }
                } else {
                    targetList.add(
                        DiffFileBlock(
                            filePath = entry.filePath,
                            added = 0,
                            removed = 0,
                            lines = emptyList(),
                            section = section,
                            statusCode = entry.code,
                        ),
                    )
                }
            }
        }
    }

    private fun parseUnifiedDiffLines(
        rawLines: Sequence<String>,
        section: DiffSection,
    ): List<DiffFileBlock> {
        val files = mutableListOf<DiffFileBlock>()
        var currentPath: String? = null
        var lines = mutableListOf<DiffLineEntry>()
        var added = 0
        var removed = 0
        var isBinary = false
        var oldLine: Int? = null
        var newLine: Int? = null
        var pendingEmptyContextLines = 0

        fun emitPendingEmptyLines() {
            while (pendingEmptyContextLines > 0) {
                val o = oldLine
                val n = newLine
                if (o != null) oldLine = o + 1
                if (n != null) newLine = n + 1
                lines.add(
                    DiffLineEntry(
                        type = DiffLineType.CONTEXT,
                        text = "",
                        oldLineNumber = o,
                        newLineNumber = n,
                    ),
                )
                pendingEmptyContextLines--
            }
        }

        fun flush(includeTrailingEmptyLines: Boolean) {
            if (includeTrailingEmptyLines) {
                emitPendingEmptyLines()
            } else {
                pendingEmptyContextLines = 0
            }
            val path = currentPath
            if (path != null || lines.isNotEmpty()) {
                files.add(
                    DiffFileBlock(
                        filePath = path ?: "changes",
                        added = added,
                        removed = removed,
                        lines = lines,
                        section = section,
                        isBinary = isBinary,
                    ),
                )
                lines = mutableListOf()
                added = 0
                removed = 0
                isBinary = false
                oldLine = null
                newLine = null
            }
        }

        for (line in rawLines) {
            if (line.isEmpty()) {
                if (currentPath != null && lines.isNotEmpty()) {
                    pendingEmptyContextLines++
                }
                continue
            }
            when {
                line.startsWith("diff --git ") -> {
                    flush(includeTrailingEmptyLines = true)
                    val bPart = line.substringAfter(" b/", missingDelimiterValue = "").trim()
                    currentPath = unquoteGitPath(bPart.ifEmpty { line.removePrefix("diff --git ").trim() })
                }
                line.startsWith("+++ b/") -> {
                    if (currentPath == null) {
                        currentPath = unquoteGitPath(line.removePrefix("+++ b/").trim())
                    }
                }
                line.startsWith("Binary files ") || line == "GIT binary patch" -> {
                    isBinary = true
                }
                line.startsWith("index ") ||
                    line.startsWith("--- ") ||
                    line.startsWith("+++ ") ||
                    line.startsWith("new file mode ") ||
                    line.startsWith("deleted file mode ") ||
                    line.startsWith("old mode ") ||
                    line.startsWith("new mode ") ||
                    line.startsWith("rename from ") ||
                    line.startsWith("rename to ") ||
                    line.startsWith("similarity index ") -> Unit
                line.startsWith("@@") -> {
                    emitPendingEmptyLines()
                    val match = hunkHeaderRegex.matchEntire(line)
                    val oStart = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                    val oCount = match?.groupValues?.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: if (oStart != null) 1 else null
                    val nStart = match?.groupValues?.getOrNull(3)?.toIntOrNull()
                    val nCount = match?.groupValues?.getOrNull(4)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: if (nStart != null) 1 else null
                    oldLine = oStart
                    newLine = nStart
                    lines.add(
                        DiffLineEntry(
                            type = DiffLineType.HUNK,
                            text = line,
                            oldLineNumber = null,
                            newLineNumber = null,
                            hunkOldStart = oStart,
                            hunkOldCount = oCount,
                            hunkNewStart = nStart,
                            hunkNewCount = nCount,
                        ),
                    )
                }
                line.startsWith("\\ No newline at end of file") && currentPath != null -> {
                    emitPendingEmptyLines()
                    lines.add(
                        DiffLineEntry(
                            type = DiffLineType.CONTEXT,
                            text = line,
                            oldLineNumber = null,
                            newLineNumber = null,
                        ),
                    )
                }
                line.startsWith("+") && currentPath != null -> {
                    emitPendingEmptyLines()
                    added++
                    val n = newLine
                    if (n != null) newLine = n + 1
                    lines.add(
                        DiffLineEntry(
                            type = DiffLineType.ADDED,
                            text = line,
                            oldLineNumber = null,
                            newLineNumber = n,
                        ),
                    )
                }
                line.startsWith("-") && currentPath != null -> {
                    emitPendingEmptyLines()
                    removed++
                    val o = oldLine
                    if (o != null) oldLine = o + 1
                    lines.add(
                        DiffLineEntry(
                            type = DiffLineType.REMOVED,
                            text = line,
                            oldLineNumber = o,
                            newLineNumber = null,
                        ),
                    )
                }
                currentPath != null && lines.isNotEmpty() -> {
                    emitPendingEmptyLines()
                    val o = oldLine
                    val n = newLine
                    if (o != null) oldLine = o + 1
                    if (n != null) newLine = n + 1
                    lines.add(
                        DiffLineEntry(
                            type = DiffLineType.CONTEXT,
                            text = line,
                            oldLineNumber = o,
                            newLineNumber = n,
                        ),
                    )
                }
            }
        }
        flush(includeTrailingEmptyLines = false)
        return files
    }

    private fun parseUntrackedSection(rawLines: List<String>): List<DiffFileBlock> {
        val blocks = mutableListOf<DiffFileBlock>()
        var activeFile: String? = null
        var contentLines = mutableListOf<String>()
        var truncated = false

        fun flushFile() {
            val filePath = activeFile ?: return
            if (contentLines.isNotEmpty() && contentLines.last().isEmpty()) {
                contentLines.removeAt(contentLines.lastIndex)
            }
            val diffLines = contentLines.mapIndexed { idx, content ->
                DiffLineEntry(
                    type = DiffLineType.ADDED,
                    text = "+$content",
                    oldLineNumber = null,
                    newLineNumber = idx + 1,
                )
            }
            blocks.add(
                DiffFileBlock(
                    filePath = filePath,
                    added = diffLines.size,
                    removed = 0,
                    lines = diffLines,
                    section = DiffSection.UNTRACKED,
                    statusCode = "??",
                    isBinary = false,
                    isTruncated = truncated,
                ),
            )
            activeFile = null
            contentLines = mutableListOf()
            truncated = false
        }

        for (line in rawLines) {
            when {
                line.startsWith(SshGitCommandBuilder.UNTRACKED_BINARY_PREFIX) &&
                    line.endsWith(SshGitCommandBuilder.MARKER_SUFFIX) -> {
                    flushFile()
                    val path = line
                        .removePrefix(SshGitCommandBuilder.UNTRACKED_BINARY_PREFIX)
                        .removeSuffix(SshGitCommandBuilder.MARKER_SUFFIX)
                        .trim()
                    if (path.isNotEmpty()) {
                        blocks.add(
                            DiffFileBlock(
                                filePath = unquoteGitPath(path),
                                added = 0,
                                removed = 0,
                                lines = emptyList(),
                                section = DiffSection.UNTRACKED,
                                statusCode = "??",
                                isBinary = true,
                            ),
                        )
                    }
                }
                line.startsWith(SshGitCommandBuilder.UNTRACKED_FILE_PREFIX) &&
                    line.endsWith(SshGitCommandBuilder.MARKER_SUFFIX) -> {
                    flushFile()
                    activeFile = unquoteGitPath(
                        line
                            .removePrefix(SshGitCommandBuilder.UNTRACKED_FILE_PREFIX)
                            .removeSuffix(SshGitCommandBuilder.MARKER_SUFFIX)
                            .trim(),
                    )
                }
                line == SshGitCommandBuilder.UNTRACKED_TRUNCATED_MARKER -> {
                    truncated = true
                }
                line == SshGitCommandBuilder.UNTRACKED_END_MARKER -> {
                    flushFile()
                }
                activeFile != null -> {
                    contentLines.add(line)
                }
            }
        }
        flushFile()
        return blocks
    }

    private fun unquoteGitPath(path: String): String {
        val trimmed = path.trim()
        return if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed.substring(1, trimmed.length - 1).replace("\\\"", "\"")
        } else {
            trimmed
        }
    }
}

private fun resolveTargetForFileHeader(header: DiffRow.FileHeader): DiffCommentTarget =
    DiffCommentTarget(
        section = header.section,
        filePath = header.filePath,
        startLine = header.firstLineNum,
        endLine = header.lastLineNum ?: header.firstLineNum,
        hostId = header.hostId,
        hostLabel = header.hostLabel,
        workspacePath = header.workspacePath,
        childConversationId = header.childConversationId,
    )

private fun resolveTargetForLine(line: DiffRow.DiffLine): DiffCommentTarget {
    if (line.type == DiffLineType.HUNK) {
        val start = line.hunkNewStart ?: line.hunkOldStart
        val count = if (line.hunkNewStart != null) line.hunkNewCount else line.hunkOldCount
        val end = if (start != null && count != null && count > 0) start + count - 1 else start
        return DiffCommentTarget(
            section = line.section,
            filePath = line.filePath,
            startLine = start,
            endLine = end,
            hostId = line.hostId,
            hostLabel = line.hostLabel,
            workspacePath = line.workspacePath,
            childConversationId = line.childConversationId,
        )
    }
    val lineNum = line.newLineNumber ?: line.oldLineNumber
    return DiffCommentTarget(
        section = line.section,
        filePath = line.filePath,
        startLine = lineNum,
        endLine = lineNum,
        hostId = line.hostId,
        hostLabel = line.hostLabel,
        workspacePath = line.workspacePath,
        childConversationId = line.childConversationId,
    )
}

private fun buildVisibleRows(
    rawRows: List<DiffRow>,
    expandedFiles: Map<String, Boolean>,
    activeCommentTarget: DiffCommentTarget?,
): List<DiffRow> {
    if (rawRows.isEmpty()) return emptyList()
    val result = ArrayList<DiffRow>(rawRows.size)
    var currentHeader: DiffRow.FileHeader? = null
    var currentExpanded = false
    var emittedCommentForCurrent = false

    fun maybeEmitInlineComment(header: DiffRow.FileHeader) {
        val target = activeCommentTarget ?: return
        if (!emittedCommentForCurrent &&
            target.section == header.section &&
            target.filePath == header.filePath
        ) {
            emittedCommentForCurrent = true
            result.add(
                DiffRow.InlineCommentEditor(
                    id = "file:${header.fileIndex}:inline_comment",
                    fileIndex = header.fileIndex,
                    target = target,
                ),
            )
        }
    }

    for (row in rawRows) {
        when (row) {
            is DiffRow.FileHeader -> {
                currentHeader = row
                emittedCommentForCurrent = false
                val cardKey = "${row.section.name}:${row.filePath}"
                val defaultExpanded = row.fileIndex == 0
                currentExpanded = expandedFiles[cardKey] ?: defaultExpanded
                result.add(
                    if (currentExpanded && (row.hasLines || row.isBinary || row.statusCode != null)) {
                        row
                    } else {
                        row.copy(hasLines = false)
                    },
                )
                if (currentExpanded) {
                    if (row.isBinary) {
                        result.add(
                            DiffRow.FileNotice(
                                id = "file:${row.fileIndex}:notice:binary",
                                fileIndex = row.fileIndex,
                                message = "Binary file preview omitted.",
                            ),
                        )
                    } else if (!row.hasLines) {
                        result.add(
                            DiffRow.FileNotice(
                                id = "file:${row.fileIndex}:notice:empty",
                                fileIndex = row.fileIndex,
                                message = "No textual diff hunks available for this file.",
                            ),
                        )
                    }
                }
            }
            is DiffRow.DiffLine -> {
                if (currentExpanded) {
                    result.add(row)
                }
            }
            is DiffRow.FileFooterSpacer -> {
                val hdr = currentHeader
                if (hdr != null) {
                    if (currentExpanded && hdr.isTruncated) {
                        result.add(
                            DiffRow.FileNotice(
                                id = "file:${hdr.fileIndex}:notice:truncated",
                                fileIndex = hdr.fileIndex,
                                message = "Preview truncated (max ${SshGitCommandBuilder.MAX_UNTRACKED_LINES} lines / ${SshGitCommandBuilder.MAX_UNTRACKED_BYTES} bytes).",
                                isWarning = true,
                            ),
                        )
                    }
                    maybeEmitInlineComment(hdr)
                }
                result.add(row)
            }
            is DiffRow.FileNotice, is DiffRow.InlineCommentEditor -> result.add(row)
        }
    }
    return result
}

private val FileHeaderTopShape = RoundedCornerShape(
    topStart = AgyntShapes.compactRow.topStart,
    topEnd = AgyntShapes.compactRow.topEnd,
    bottomStart = CornerSize(0.dp),
    bottomEnd = CornerSize(0.dp),
)

private val FileLineBottomShape = RoundedCornerShape(
    topStart = CornerSize(0.dp),
    topEnd = CornerSize(0.dp),
    bottomStart = AgyntShapes.compactRow.bottomStart,
    bottomEnd = AgyntShapes.compactRow.bottomEnd,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffViewerSheet(
    title: String,
    diffState: DiffUiState,
    onDismiss: () -> Unit,
    isCloudMode: Boolean = false,
    enableGitActions: Boolean = false,
    busyFilePath: String? = null,
    onRefresh: (() -> Unit)? = null,
    onRequestCloudDiff: (() -> Unit)? = null,
    onStageFile: ((String) -> Unit)? = null,
    onUnstageFile: ((String) -> Unit)? = null,
    onRevertFile: ((String) -> Unit)? = null,
    onInsertIntoDraft: ((String) -> Unit)? = null,
    onSendReview: ((String) -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        DiffViewerContent(
            title = title,
            diffState = diffState,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
            isCloudMode = isCloudMode,
            enableGitActions = enableGitActions,
            busyFilePath = busyFilePath,
            onRefresh = onRefresh,
            onRequestCloudDiff = onRequestCloudDiff,
            onStageFile = onStageFile,
            onUnstageFile = onUnstageFile,
            onRevertFile = onRevertFile,
            onInsertIntoDraft = onInsertIntoDraft,
            onSendReview = onSendReview,
        )
    }
}

@Composable
internal fun DiffViewerContent(
    title: String,
    diffState: DiffUiState,
    modifier: Modifier = Modifier,
    onRowComposedForTest: ((String) -> Unit)? = null,
    isCloudMode: Boolean = false,
    enableGitActions: Boolean = false,
    busyFilePath: String? = null,
    onRefresh: (() -> Unit)? = null,
    onRequestCloudDiff: (() -> Unit)? = null,
    onStageFile: ((String) -> Unit)? = null,
    onUnstageFile: ((String) -> Unit)? = null,
    onRevertFile: ((String) -> Unit)? = null,
    onInsertIntoDraft: ((String) -> Unit)? = null,
    onSendReview: ((String) -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    val parsed = diffState.parsed
    val workspace = parsed.workspace

    var selectedTab by remember { mutableStateOf(DiffSection.UNSTAGED) }
    val expandedFiles = remember { mutableStateMapOf<String, Boolean>() }
    var activeCommentTarget by remember { mutableStateOf<DiffCommentTarget?>(null) }
    var commentDraftText by remember { mutableStateOf("") }
    val reviewQueue = remember { mutableStateListOf<DiffReviewComment>() }
    var commentCounter by remember { mutableIntStateOf(0) }
    var pendingRevertPath by remember { mutableStateOf<String?>(null) }

    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val horizontalScrollStates = remember(parsed) {
        mutableMapOf<Int, ScrollState>()
    }
    val fileMaxWidthStates = remember(parsed) {
        mutableMapOf<Int, MutableIntState>()
    }

    LaunchedEffect(workspace) {
        if (workspace.blocksFor(selectedTab).isEmpty() && !workspace.isEmpty) {
            selectedTab = when {
                workspace.unstaged.isNotEmpty() -> DiffSection.UNSTAGED
                workspace.staged.isNotEmpty() -> DiffSection.STAGED
                else -> DiffSection.UNTRACKED
            }
        }
    }

    val sectionRows = remember(parsed, selectedTab) {
        parsed.rowsFor(selectedTab)
    }
    val expandedVersion = expandedFiles.entries.map { it.key to it.value }
    val visibleRows = remember(sectionRows, expandedVersion, activeCommentTarget) {
        buildVisibleRows(sectionRows, expandedFiles, activeCommentTarget)
    }

    Column(modifier = modifier) {
        // Fixed Top Header + 3-Segment Pill Tab Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onRefresh != null) {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !diffState.isLoading,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh diff",
                            tint = if (diffState.isLoading) colors.inkMuted else colors.inkSecondary,
                        )
                    }
                }
            }

            if (!workspace.isEmpty || (parsed.isEmpty && parsed.rows.isEmpty())) {
                AgyntSelectableTabBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.pill)
                        .background(colors.stratumWell)
                        .border(1.dp, colors.hairline, AgyntShapes.pill)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DiffSection.entries.forEach { section ->
                        val count = workspace.blocksFor(section).size
                        val isSelected = selectedTab == section
                        AccessiblePillTarget(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { selectedTab = section },
                            shape = AgyntShapes.pill,
                            containerColor = if (isSelected) colors.signalSkyDim else colors.stratumWell,
                            fillVisualWidth = true,
                            contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "${section.label} ($count)",
                                style = AgyntTextStyles.monoMicro,
                                color = if (isSelected) colors.signalSky else colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { viewportWidthPx = it.width },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (diffState.isLoading) {
                item(key = "diff_loading", contentType = "diff_status") {
                    val loadingAnnouncement = rememberDebouncedStatusAnnouncement(
                        rawStatus = "Fetching git diff over SSH...",
                    )
                    Text(
                        text = "Fetching git diff over SSH...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .statusLiveRegion(announcement = loadingAnnouncement),
                    )
                }
            }

            if (!diffState.errorMessage.isNullOrBlank()) {
                item(key = "diff_error", contentType = "diff_error") {
                    AccessibleStatusBanner(
                        severity = NoticeSeverity.ERROR,
                        containerColor = colors.signalCrimsonDim,
                        contentPadding = PaddingValues(12.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        Text(
                            text = diffState.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.signalCrimson,
                        )
                    }
                }
            }

            when {
                diffState.isLoading -> Unit
                parsed.isEmpty -> item(key = "diff_empty", contentType = "diff_status") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = if (isCloudMode) {
                                "No file diffs found in this Cloud Agent session yet."
                            } else {
                                "Working tree is clean."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        if (isCloudMode && onRequestCloudDiff != null) {
                            Button(
                                onClick = onRequestCloudDiff,
                                shape = AgyntShapes.pill,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.signalSky,
                                    contentColor = colors.inkInverse,
                                ),
                            ) {
                                Text("Request latest diff", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                visibleRows.isEmpty() && !parsed.rawFallbackText.isNullOrBlank() && selectedTab == DiffSection.UNSTAGED -> {
                    item(key = "diff_raw_fallback", contentType = "diff_raw_fallback") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(12.dp),
                        ) {
                            Text(
                                text = parsed.rawFallbackText,
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkPrimary,
                            )
                        }
                    }
                }
                visibleRows.isEmpty() -> {
                    item(key = "diff_empty_tab", contentType = "diff_status") {
                        Text(
                            text = when (selectedTab) {
                                DiffSection.UNSTAGED -> "No unstaged changes."
                                DiffSection.STAGED -> "No staged changes."
                                DiffSection.UNTRACKED -> "No untracked files."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                else -> {
                    items(
                        items = visibleRows,
                        key = { it.id },
                        contentType = { it.contentType },
                    ) { row ->
                        onRowComposedForTest?.invoke(row.id)
                        DiffRowItem(
                            row = row,
                            viewportWidthPx = viewportWidthPx,
                            horizontalScrollStates = horizontalScrollStates,
                            fileMaxWidthStates = fileMaxWidthStates,
                            expandedFiles = expandedFiles,
                            enableGitActions = enableGitActions,
                            busyFilePath = busyFilePath,
                            activeCommentTarget = activeCommentTarget,
                            commentDraftText = commentDraftText,
                            onCommentDraftChange = { commentDraftText = it },
                            onSelectCommentTarget = { target -> activeCommentTarget = target },
                            onCancelComment = {
                                activeCommentTarget = null
                                commentDraftText = ""
                            },
                            onAddToReview = { target ->
                                val note = commentDraftText.trim()
                                if (note.isNotEmpty()) {
                                    commentCounter++
                                    reviewQueue.add(
                                        DiffReviewComment(
                                            id = "rc_$commentCounter",
                                            filePath = target.filePath,
                                            startLine = target.startLine,
                                            endLine = target.endLine,
                                            note = note,
                                            hostId = target.hostId,
                                            hostLabel = target.hostLabel,
                                            workspacePath = target.workspacePath,
                                            childConversationId = target.childConversationId,
                                        ),
                                    )
                                    commentDraftText = ""
                                    activeCommentTarget = null
                                }
                            },
                            onStageFile = onStageFile,
                            onUnstageFile = onUnstageFile,
                            onRequestRevert = if (onRevertFile != null) { path -> pendingRevertPath = path } else null,
                        )
                    }
                }
            }

            if (reviewQueue.isNotEmpty()) {
                item(key = "queued_comments_header", contentType = "diff_queued_comments") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Queued review comments (${reviewQueue.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        reviewQueue.forEach { comment ->
                            QueuedReviewCommentRow(
                                comment = comment,
                                onRemove = { reviewQueue.remove(comment) },
                            )
                        }
                    }
                }
            }

            if (isCloudMode && !parsed.isEmpty && onRequestCloudDiff != null) {
                item(key = "cloud_request_more", contentType = "diff_cloud_more") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        TextButton(onClick = onRequestCloudDiff) {
                            Text(
                                text = "Request latest diff from Cloud Agent",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.signalSky,
                            )
                        }
                    }
                }
            }

            item(key = "diff_bottom_spacer", contentType = "diff_spacer") {
                Spacer(Modifier.height(14.dp))
            }
        }

        // Docked Bottom Review Bar
        if (onInsertIntoDraft != null || onSendReview != null) {
            val pendingInlineComment = activeCommentTarget?.let { target ->
                val note = commentDraftText.trim()
                if (note.isNotEmpty()) {
                    DiffReviewComment(
                        id = "pending_inline",
                        filePath = target.filePath,
                        startLine = target.startLine,
                        endLine = target.endLine,
                        note = note,
                    )
                } else {
                    null
                }
            }
            val effectiveComments = if (pendingInlineComment != null) {
                reviewQueue + pendingInlineComment
            } else {
                reviewQueue.toList()
            }
            val count = effectiveComments.size
            val hasComments = count > 0

            HorizontalDivider(color = colors.hairline)
            Surface(
                color = colors.stratumBase,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            val formatted = DiffReviewFormatter.formatComments(effectiveComments)
                            if (formatted.isNotEmpty()) {
                                onInsertIntoDraft?.invoke(formatted)
                                reviewQueue.clear()
                                activeCommentTarget = null
                                commentDraftText = ""
                            }
                        },
                        enabled = hasComments && onInsertIntoDraft != null,
                    ) {
                        Text(
                            text = "Insert into draft",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (hasComments) colors.inkSecondary else colors.inkMuted,
                        )
                    }

                    Button(
                        onClick = {
                            val formatted = DiffReviewFormatter.formatComments(effectiveComments)
                            if (formatted.isNotEmpty()) {
                                onSendReview?.invoke(formatted)
                                reviewQueue.clear()
                                activeCommentTarget = null
                                commentDraftText = ""
                            }
                        },
                        enabled = hasComments && onSendReview != null,
                        shape = AgyntShapes.pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                            disabledContainerColor = colors.stratumElevated,
                            disabledContentColor = colors.inkMuted,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        val label = when (count) {
                            0 -> "Send comments"
                            1 -> "Send 1 comment"
                            else -> "Send $count comments"
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }

    val revertPath = pendingRevertPath
    if (revertPath != null) {
        AlertDialog(
            onDismissRequest = { pendingRevertPath = null },
            containerColor = colors.stratumRaised,
            title = {
                Text(
                    text = "Revert file changes?",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
            },
            text = {
                Text(
                    text = "Discard all unstaged changes in $revertPath? This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRevertPath = null
                        onRevertFile?.invoke(revertPath)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalCrimson,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text("Revert")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevertPath = null }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun DiffRowItem(
    row: DiffRow,
    viewportWidthPx: Int,
    horizontalScrollStates: MutableMap<Int, ScrollState>,
    fileMaxWidthStates: MutableMap<Int, MutableIntState>,
    expandedFiles: MutableMap<String, Boolean>,
    enableGitActions: Boolean,
    busyFilePath: String?,
    activeCommentTarget: DiffCommentTarget?,
    commentDraftText: String,
    onCommentDraftChange: (String) -> Unit,
    onSelectCommentTarget: (DiffCommentTarget) -> Unit,
    onCancelComment: () -> Unit,
    onAddToReview: (DiffCommentTarget) -> Unit,
    onStageFile: ((String) -> Unit)?,
    onUnstageFile: ((String) -> Unit)?,
    onRequestRevert: ((String) -> Unit)?,
) {
    val colors = AgyntTheme.colors
    when (row) {
        is DiffRow.FileHeader -> {
            val cardKey = "${row.section.name}:${row.filePath}"
            val isExpanded = expandedFiles[cardKey] ?: (row.fileIndex == 0)
            val isBusy = busyFilePath == row.filePath
            val headerShape = if (row.hasLines) FileHeaderTopShape else AgyntShapes.compactRow

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(headerShape)
                    .background(colors.stratumRaised)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AccessibleIconButton(
                    onClick = { expandedFiles[cardKey] = !isExpanded },
                    icon = if (isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    contentDescription = if (isExpanded) "Collapse ${row.filePath}" else "Expand ${row.filePath}",
                    tint = if (isExpanded) colors.signalSky else colors.inkSecondary,
                    iconSize = 18.dp,
                )

                AccessibleRowTarget(
                    onClick = {
                        expandedFiles[cardKey] = true
                        onSelectCommentTarget(resolveTargetForFileHeader(row))
                    },
                    onClickLabel = "Comment on ${row.filePath}",
                    contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(AgyntShapes.iconBox),
                ) {
                    Text(
                        text = row.filePath,
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.added > 0 || row.removed > 0) {
                        Text("+${row.added}", style = AgyntTextStyles.monoMicro, color = colors.signalEmerald)
                        Text("-${row.removed}", style = AgyntTextStyles.monoMicro, color = colors.signalCrimson)
                    } else if (!row.statusCode.isNullOrBlank()) {
                        Text(
                            text = row.statusCode.trim(),
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalAmber,
                        )
                    }
                }

                if (enableGitActions) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (row.section) {
                            DiffSection.UNSTAGED -> {
                                if (onStageFile != null) {
                                    CompactGitActionButton(
                                        label = if (isBusy) "..." else "Stage",
                                        enabled = !isBusy,
                                        isPrimaryTint = true,
                                        onClick = { onStageFile(row.filePath) },
                                    )
                                }
                                if (onRequestRevert != null) {
                                    CompactGitActionButton(
                                        label = "Revert",
                                        enabled = !isBusy,
                                        isPrimaryTint = false,
                                        onClick = { onRequestRevert(row.filePath) },
                                    )
                                }
                            }
                            DiffSection.STAGED -> {
                                if (onUnstageFile != null) {
                                    CompactGitActionButton(
                                        label = if (isBusy) "..." else "Unstage",
                                        enabled = !isBusy,
                                        isPrimaryTint = true,
                                        onClick = { onUnstageFile(row.filePath) },
                                    )
                                }
                            }
                            DiffSection.UNTRACKED -> {
                                if (onStageFile != null) {
                                    CompactGitActionButton(
                                        label = if (isBusy) "..." else "Stage",
                                        enabled = !isBusy,
                                        isPrimaryTint = true,
                                        onClick = { onStageFile(row.filePath) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        is DiffRow.DiffLine -> {
            val scrollState = remember(horizontalScrollStates, row.fileIndex) {
                horizontalScrollStates.getOrPut(row.fileIndex) { ScrollState(initial = 0) }
            }
            val maxContentWidthPx = remember(fileMaxWidthStates, row.fileIndex) {
                fileMaxWidthStates.getOrPut(row.fileIndex) { mutableIntStateOf(0) }
            }
            val isSelectedLine = activeCommentTarget != null &&
                activeCommentTarget.section == row.section &&
                activeCommentTarget.filePath == row.filePath &&
                (
                    (row.type == DiffLineType.HUNK && activeCommentTarget.startLine == (row.hunkNewStart ?: row.hunkOldStart)) ||
                        (row.type != DiffLineType.HUNK && activeCommentTarget.startLine == (row.newLineNumber ?: row.oldLineNumber) && activeCommentTarget.startLine == activeCommentTarget.endLine)
                    )
            val bg = when {
                isSelectedLine -> colors.signalSkyDim
                row.type == DiffLineType.ADDED -> colors.signalEmeraldDim
                row.type == DiffLineType.REMOVED -> colors.signalCrimsonDim
                row.type == DiffLineType.HUNK -> colors.stratumBase
                else -> colors.stratumWell
            }
            val fg = when (row.type) {
                DiffLineType.ADDED -> colors.signalEmerald
                DiffLineType.REMOVED -> colors.signalCrimson
                DiffLineType.HUNK -> colors.signalSky
                DiffLineType.CONTEXT -> colors.inkSecondary
            }
            val gutterColor = when (row.type) {
                DiffLineType.ADDED -> colors.signalEmerald.copy(alpha = 0.7f)
                DiffLineType.REMOVED -> colors.signalCrimson.copy(alpha = 0.7f)
                else -> colors.inkMuted
            }
            val lineShape = if (row.isLastLineInFile) FileLineBottomShape else RectangleShape
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(lineShape)
                    .background(colors.stratumWell)
                    .padding(
                        top = if (row.isFirstLineInFile) 4.dp else 0.dp,
                        bottom = if (row.isLastLineInFile) 4.dp else 0.dp,
                    )
                    .horizontalScroll(scrollState),
            ) {
                AccessibleRowTarget(
                    onClick = { onSelectCommentTarget(resolveTargetForLine(row)) },
                    onClickLabel = "Comment on diff line",
                    minHeight = AgyntTouchTargets.MinSize,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (row.type == DiffLineType.HUNK) 6.dp else 1.5.dp),
                    modifier = Modifier
                        .background(bg)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            if (placeable.width > maxContentWidthPx.intValue) {
                                maxContentWidthPx.intValue = placeable.width
                            }
                            val targetWidth = maxOf(
                                placeable.width,
                                viewportWidthPx,
                                maxContentWidthPx.intValue,
                            )
                            layout(targetWidth, placeable.height) {
                                placeable.placeRelative(0, 0)
                            }
                        },
                ) {
                    if (row.type != DiffLineType.HUNK) {
                        Text(
                            text = row.oldLineNumber?.toString().orEmpty(),
                            style = AgyntTextStyles.monoMicro,
                            color = gutterColor,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(34.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = row.newLineNumber?.toString().orEmpty(),
                            style = AgyntTextStyles.monoMicro,
                            color = gutterColor,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(34.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = row.text,
                        style = if (row.type == DiffLineType.HUNK) AgyntTextStyles.monoMicro else AgyntTextStyles.monoCode,
                        color = fg,
                    )
                }
            }
        }
        is DiffRow.FileNotice -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(FileLineBottomShape)
                    .background(colors.stratumWell)
                    .padding(12.dp),
            ) {
                Text(
                    text = row.message,
                    style = AgyntTextStyles.monoMicro,
                    color = if (row.isWarning) colors.signalAmber else colors.inkMuted,
                )
            }
        }
        is DiffRow.InlineCommentEditor -> {
            Spacer(Modifier.height(8.dp))
            InlineReviewCommentCard(
                target = row.target,
                text = commentDraftText,
                onTextChange = onCommentDraftChange,
                onCancel = onCancelComment,
                onAddToReview = { onAddToReview(row.target) },
            )
        }
        is DiffRow.FileFooterSpacer -> {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun CompactGitActionButton(
    label: String,
    enabled: Boolean,
    isPrimaryTint: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    AccessiblePillTarget(
        onClick = onClick,
        enabled = enabled,
        shape = AgyntShapes.iconBox,
        border = BorderStroke(1.dp, colors.hairlineStrong),
        visualMinWidth = 52.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = AgyntTextStyles.monoMicro,
            color = when {
                !enabled -> colors.inkMuted
                isPrimaryTint -> colors.inkPrimary
                else -> colors.inkSecondary
            },
        )
    }
}

@Composable
internal fun QueuedReviewCommentRow(
    comment: DiffReviewComment,
    onRemove: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.iconBox)
            .background(colors.stratumRaised)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = comment.anchorReference,
                style = AgyntTextStyles.monoMicro,
                color = colors.signalSky,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = comment.note,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPrimary,
            )
        }
        AccessibleIconButton(
            onClick = onRemove,
            icon = Icons.Rounded.Close,
            contentDescription = "Remove comment",
            tint = colors.inkMuted,
            iconSize = 16.dp,
        )
    }
}

@Composable
internal fun InlineReviewCommentCard(
    target: DiffCommentTarget,
    text: String,
    onTextChange: (String) -> Unit,
    onCancel: () -> Unit,
    onAddToReview: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(colors.signalSky),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = target.displayHeader,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.signalSky,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AccessibleIconButton(
                    onClick = onCancel,
                    icon = Icons.Rounded.Close,
                    contentDescription = "Close comment editor",
                    tint = colors.inkMuted,
                    iconSize = 16.dp,
                )
            }

            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = {
                    Text(
                        text = "Add feedback for the agent...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                shape = AgyntShapes.compactRow,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.signalSky,
                    unfocusedBorderColor = colors.hairlineStrong,
                    focusedContainerColor = colors.stratumWell,
                    unfocusedContainerColor = colors.stratumWell,
                    cursorColor = colors.signalSky,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(
                    onClick = onAddToReview,
                    enabled = text.isNotBlank(),
                    shape = AgyntShapes.iconBox,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.stratumElevated,
                        contentColor = colors.inkPrimary,
                        disabledContainerColor = colors.stratumWell,
                        disabledContentColor = colors.inkMuted,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Add to review",
                        style = AgyntTextStyles.monoMicro,
                    )
                }
            }
        }
    }
}
