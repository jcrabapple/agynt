package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.ssh.SshGitCommandBuilder
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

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

data class DiffFileBlock(
    val filePath: String,
    val added: Int,
    val removed: Int,
    val lines: List<DiffLineEntry>,
    val section: DiffSection = DiffSection.UNSTAGED,
    val statusCode: String? = null,
    val isBinary: Boolean = false,
    val isTruncated: Boolean = false,
)

data class ParsedDiffWorkspace(
    val unstaged: List<DiffFileBlock> = emptyList(),
    val staged: List<DiffFileBlock> = emptyList(),
    val untracked: List<DiffFileBlock> = emptyList(),
) {
    val totalFiles: Int
        get() = unstaged.size + staged.size + untracked.size

    val isEmpty: Boolean
        get() = totalFiles == 0

    fun blocksFor(section: DiffSection): List<DiffFileBlock> = when (section) {
        DiffSection.UNSTAGED -> unstaged
        DiffSection.STAGED -> staged
        DiffSection.UNTRACKED -> untracked
    }
}

data class DiffCommentTarget(
    val section: DiffSection,
    val filePath: String,
    val startLine: Int?,
    val endLine: Int?,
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

data class DiffReviewComment(
    val id: String,
    val filePath: String,
    val startLine: Int?,
    val endLine: Int?,
    val note: String,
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

object DiffParser {
    private val hunkHeaderRegex = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@.*""")
    private val gitStatusLineRegex = Regex("""^([ MADRCU?!]{2}) (.+)$""")

    private data class ParsedStatusEntry(
        val code: String,
        val filePath: String,
        val sections: List<DiffSection>,
    )

    fun parse(rawDiff: String): List<DiffFileBlock> {
        val workspace = parseWorkspace(rawDiff)
        return workspace.unstaged + workspace.staged + workspace.untracked
    }

    fun parseWorkspace(rawDiff: String): ParsedDiffWorkspace {
        val text = rawDiff.replace("\r\n", "\n")
        if (text.isBlank()) return ParsedDiffWorkspace()

        val hasStructuredMarkers = text.contains(SshGitCommandBuilder.STATUS_MARKER) ||
            text.contains(SshGitCommandBuilder.UNSTAGED_MARKER) ||
            text.contains(SshGitCommandBuilder.STAGED_MARKER) ||
            text.contains(SshGitCommandBuilder.UNTRACKED_MARKER)

        return if (hasStructuredMarkers) {
            parseStructured(text)
        } else {
            parsePlainWithLeadingStatus(text)
        }
    }

    private fun parseStructured(text: String): ParsedDiffWorkspace {
        val statusLines = mutableListOf<String>()
        val unstagedLines = mutableListOf<String>()
        val stagedLines = mutableListOf<String>()
        val untrackedLines = mutableListOf<String>()

        var mode = 0 // 0=none, 1=status, 2=unstaged, 3=staged, 4=untracked
        for (line in text.lines()) {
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
        val unstagedBlocks = parseUnifiedDiffLines(unstagedLines, DiffSection.UNSTAGED).toMutableList()
        val stagedBlocks = parseUnifiedDiffLines(stagedLines, DiffSection.STAGED).toMutableList()
        val untrackedBlocks = parseUntrackedSection(untrackedLines).toMutableList()

        mergeStatusEntries(statusEntries, unstagedBlocks, stagedBlocks, untrackedBlocks)

        return ParsedDiffWorkspace(
            unstaged = unstagedBlocks,
            staged = stagedBlocks,
            untracked = untrackedBlocks,
        )
    }

    private fun parsePlainWithLeadingStatus(text: String): ParsedDiffWorkspace {
        val allLines = text.trimEnd('\n').lines()
        val firstDiffIdx = allLines.indexOfFirst {
            it.startsWith("diff --git ") || it.startsWith("--- ")
        }

        val leadingLines = if (firstDiffIdx > 0) allLines.take(firstDiffIdx) else if (firstDiffIdx < 0) allLines else emptyList()
        val diffLines = if (firstDiffIdx >= 0) allLines.drop(firstDiffIdx) else emptyList()

        val statusEntries = parseStatusLines(leadingLines)
        val unstagedBlocks = parseUnifiedDiffLines(diffLines, DiffSection.UNSTAGED).toMutableList()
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
        rawLines: List<String>,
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

        fun flush() {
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
            when {
                line.startsWith("diff --git ") -> {
                    flush()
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
        flush()
        return files
    }

    private fun parseUntrackedSection(rawLines: List<String>): List<DiffFileBlock> {
        val blocks = mutableListOf<DiffFileBlock>()
        var activeFile: String? = null
        var contentLines = mutableListOf<String>()
        var truncated = false

        fun flushFile() {
            val filePath = activeFile ?: return
            // Drop the single synthetic trailing empty line emitted after head output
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

private fun resolveTargetForFileHeader(block: DiffFileBlock): DiffCommentTarget {
    val firstLine = block.lines.firstNotNullOfOrNull { it.newLineNumber ?: it.oldLineNumber }
    val lastLine = block.lines.lastOrNull { (it.newLineNumber ?: it.oldLineNumber) != null }
        ?.let { it.newLineNumber ?: it.oldLineNumber }
    return DiffCommentTarget(
        section = block.section,
        filePath = block.filePath,
        startLine = firstLine,
        endLine = lastLine ?: firstLine,
    )
}

private fun resolveTargetForLine(block: DiffFileBlock, entry: DiffLineEntry): DiffCommentTarget {
    if (entry.type == DiffLineType.HUNK) {
        val start = entry.hunkNewStart ?: entry.hunkOldStart
        val count = if (entry.hunkNewStart != null) entry.hunkNewCount else entry.hunkOldCount
        val end = if (start != null && count != null && count > 0) start + count - 1 else start
        return DiffCommentTarget(
            section = block.section,
            filePath = block.filePath,
            startLine = start,
            endLine = end,
        )
    }
    val lineNum = entry.newLineNumber ?: entry.oldLineNumber
    return DiffCommentTarget(
        section = block.section,
        filePath = block.filePath,
        startLine = lineNum,
        endLine = lineNum,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffViewerSheet(
    title: String,
    rawDiff: String,
    isLoading: Boolean,
    errorMessage: String?,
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
    val workspace = remember(rawDiff) { DiffParser.parseWorkspace(rawDiff) }

    var selectedTab by remember { mutableStateOf(DiffSection.UNSTAGED) }
    val expandedFiles = remember { mutableStateMapOf<String, Boolean>() }
    var activeCommentTarget by remember { mutableStateOf<DiffCommentTarget?>(null) }
    var commentDraftText by remember { mutableStateOf("") }
    val reviewQueue = remember { mutableStateListOf<DiffReviewComment>() }
    var commentCounter by remember { mutableIntStateOf(0) }
    var pendingRevertPath by remember { mutableStateOf<String?>(null) }

    // Auto-select first non-empty tab if the currently selected tab has no items
    LaunchedEffect(workspace) {
        if (workspace.blocksFor(selectedTab).isEmpty() && !workspace.isEmpty) {
            selectedTab = when {
                workspace.unstaged.isNotEmpty() -> DiffSection.UNSTAGED
                workspace.staged.isNotEmpty() -> DiffSection.STAGED
                else -> DiffSection.UNTRACKED
            }
        }
    }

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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
        ) {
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
                            enabled = !isLoading,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh diff",
                                tint = if (isLoading) colors.inkMuted else colors.inkSecondary,
                            )
                        }
                    }
                }

                // 3-Segment Pill Tab Bar
                Row(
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
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(AgyntShapes.pill)
                                .background(if (isSelected) colors.signalSkyDim else colors.stratumWell)
                                .clickable { selectedTab = section }
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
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

            Spacer(Modifier.height(8.dp))

            // Scrollable File Cards & Inline Review Card
            val currentBlocks = workspace.blocksFor(selectedTab)
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isLoading) {
                    item(key = "loading") {
                        Text(
                            text = "Fetching git diff over SSH...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    item(key = "error") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.signalCrimsonDim)
                                .padding(12.dp),
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.signalCrimson,
                            )
                        }
                    }
                }

                if (!isLoading && workspace.isEmpty) {
                    item(key = "empty_workspace") {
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
                } else if (!isLoading && currentBlocks.isEmpty()) {
                    item(key = "empty_tab") {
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
                } else {
                    items(
                        items = currentBlocks,
                        key = { "${it.section.name}:${it.filePath}" },
                    ) { block ->
                        val cardKey = "${block.section.name}:${block.filePath}"
                        val defaultExpanded = currentBlocks.firstOrNull()?.filePath == block.filePath
                        val isExpanded = expandedFiles[cardKey] ?: defaultExpanded
                        val isFileBusy = busyFilePath == block.filePath

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            DiffFileCard(
                                block = block,
                                isExpanded = isExpanded,
                                enableGitActions = enableGitActions,
                                isBusy = isFileBusy,
                                activeTarget = activeCommentTarget,
                                onToggleExpand = { expandedFiles[cardKey] = !isExpanded },
                                onFileHeaderCommentClick = {
                                    expandedFiles[cardKey] = true
                                    activeCommentTarget = resolveTargetForFileHeader(block)
                                },
                                onLineClick = { entry ->
                                    activeCommentTarget = resolveTargetForLine(block, entry)
                                },
                                onStageClick = onStageFile?.let { cb -> { cb(block.filePath) } },
                                onUnstageClick = onUnstageFile?.let { cb -> { cb(block.filePath) } },
                                onRevertClick = onRevertFile?.let { { pendingRevertPath = block.filePath } },
                            )

                            val target = activeCommentTarget
                            if (target != null &&
                                target.section == block.section &&
                                target.filePath == block.filePath
                            ) {
                                InlineReviewCommentCard(
                                    target = target,
                                    text = commentDraftText,
                                    onTextChange = { commentDraftText = it },
                                    onCancel = {
                                        activeCommentTarget = null
                                        commentDraftText = ""
                                    },
                                    onAddToReview = {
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
                                                ),
                                            )
                                            commentDraftText = ""
                                            activeCommentTarget = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (reviewQueue.isNotEmpty()) {
                    item(key = "queued_comments_header") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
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
                                    IconButton(
                                        onClick = { reviewQueue.remove(comment) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Remove comment",
                                            tint = colors.inkMuted,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (isCloudMode && !workspace.isEmpty && onRequestCloudDiff != null) {
                    item(key = "cloud_request_more") {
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
    }

    // Explicit Revert Confirmation Dialog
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
private fun DiffFileCard(
    block: DiffFileBlock,
    isExpanded: Boolean,
    enableGitActions: Boolean,
    isBusy: Boolean,
    activeTarget: DiffCommentTarget?,
    onToggleExpand: () -> Unit,
    onFileHeaderCommentClick: () -> Unit,
    onLineClick: (DiffLineEntry) -> Unit,
    onStageClick: (() -> Unit)?,
    onUnstageClick: (() -> Unit)?,
    onRevertClick: (() -> Unit)?,
) {
    val colors = AgyntTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        // Raised Dark Slate File Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumRaised)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    contentDescription = if (isExpanded) "Collapse ${block.filePath}" else "Expand ${block.filePath}",
                    tint = if (isExpanded) colors.signalSky else colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(AgyntShapes.iconBox)
                    .clickable(onClick = onFileHeaderCommentClick)
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = block.filePath,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (block.added > 0 || block.removed > 0) {
                    Text(
                        text = "+${block.added}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalEmerald,
                    )
                    Text(
                        text = "-${block.removed}",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.signalCrimson,
                    )
                } else if (!block.statusCode.isNullOrBlank()) {
                    Text(
                        text = block.statusCode.trim(),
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
                    when (block.section) {
                        DiffSection.UNSTAGED -> {
                            if (onStageClick != null) {
                                CompactGitActionButton(
                                    label = if (isBusy) "..." else "Stage",
                                    enabled = !isBusy,
                                    isPrimaryTint = true,
                                    onClick = onStageClick,
                                )
                            }
                            if (onRevertClick != null) {
                                CompactGitActionButton(
                                    label = "Revert",
                                    enabled = !isBusy,
                                    isPrimaryTint = false,
                                    onClick = onRevertClick,
                                )
                            }
                        }
                        DiffSection.STAGED -> {
                            if (onUnstageClick != null) {
                                CompactGitActionButton(
                                    label = if (isBusy) "..." else "Unstage",
                                    enabled = !isBusy,
                                    isPrimaryTint = true,
                                    onClick = onUnstageClick,
                                )
                            }
                        }
                        DiffSection.UNTRACKED -> {
                            if (onStageClick != null) {
                                CompactGitActionButton(
                                    label = if (isBusy) "..." else "Stage",
                                    enabled = !isBusy,
                                    isPrimaryTint = true,
                                    onClick = onStageClick,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Recessed Code Well
        if (isExpanded) {
            when {
                block.isBinary -> {
                    Text(
                        text = "Binary file preview omitted.",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkMuted,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                block.lines.isEmpty() -> {
                    Text(
                        text = "No textual diff hunks available for this file.",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkMuted,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                    ) {
                        block.lines.forEach { entry ->
                            val isSelectedLine = activeTarget != null &&
                                activeTarget.section == block.section &&
                                activeTarget.filePath == block.filePath &&
                                (
                                    (entry.type == DiffLineType.HUNK && activeTarget.startLine == (entry.hunkNewStart ?: entry.hunkOldStart)) ||
                                        (entry.type != DiffLineType.HUNK && activeTarget.startLine == (entry.newLineNumber ?: entry.oldLineNumber) && activeTarget.startLine == activeTarget.endLine)
                                    )

                            if (entry.type == DiffLineType.HUNK) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (isSelectedLine) colors.signalSkyDim else colors.stratumBase)
                                        .clickable { onLineClick(entry) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = entry.text,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.signalSky,
                                    )
                                }
                            } else {
                                val bg = when {
                                    isSelectedLine -> colors.signalSkyDim
                                    entry.type == DiffLineType.ADDED -> colors.signalEmeraldDim
                                    entry.type == DiffLineType.REMOVED -> colors.signalCrimsonDim
                                    else -> colors.stratumWell
                                }
                                val fg = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmerald
                                    DiffLineType.REMOVED -> colors.signalCrimson
                                    DiffLineType.CONTEXT -> colors.inkSecondary
                                    DiffLineType.HUNK -> colors.signalSky
                                }
                                val gutterColor = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmerald.copy(alpha = 0.7f)
                                    DiffLineType.REMOVED -> colors.signalCrimson.copy(alpha = 0.7f)
                                    else -> colors.inkMuted
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(bg)
                                        .clickable { onLineClick(entry) }
                                        .padding(horizontal = 8.dp, vertical = 1.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = entry.oldLineNumber?.toString().orEmpty(),
                                        style = AgyntTextStyles.monoMicro,
                                        color = gutterColor,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(34.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = entry.newLineNumber?.toString().orEmpty(),
                                        style = AgyntTextStyles.monoMicro,
                                        color = gutterColor,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(34.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = entry.text,
                                        style = AgyntTextStyles.monoCode,
                                        color = fg,
                                    )
                                }
                            }
                        }

                        if (block.isTruncated) {
                            Text(
                                text = "Preview truncated (max ${SshGitCommandBuilder.MAX_UNTRACKED_LINES} lines / ${SshGitCommandBuilder.MAX_UNTRACKED_BYTES} bytes).",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.signalAmber,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactGitActionButton(
    label: String,
    enabled: Boolean,
    isPrimaryTint: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = AgyntShapes.iconBox,
        border = BorderStroke(1.dp, colors.hairlineStrong),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier
            .height(30.dp)
            .widthIn(min = 52.dp),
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
private fun InlineReviewCommentCard(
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
        // 2.dp left accent bar in signalSky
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
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close comment editor",
                        tint = colors.inkMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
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
