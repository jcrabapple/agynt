package us.snakepit.agynt.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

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
)

@Immutable
data class DiffFileBlock(
    val filePath: String,
    val added: Int,
    val removed: Int,
    val lines: List<DiffLineEntry>,
)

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
    ) : DiffRow {
        override val contentType: String get() = CONTENT_TYPE

        companion object {
            const val CONTENT_TYPE = "diff_line"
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
    val rawFallbackText: String? = null,
    val isEmpty: Boolean = true,
)

@Immutable
data class DiffUiState(
    val parsed: ParsedDiffState = ParsedDiffState(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

object DiffParser {
    fun parse(rawDiff: String): List<DiffFileBlock> {
        if (rawDiff.isBlank()) return emptyList()

        val files = mutableListOf<DiffFileBlock>()
        var currentPath: String? = null
        var lines = mutableListOf<DiffLineEntry>()
        var added = 0
        var removed = 0
        var pendingEmptyContextLines = 0

        fun emitPendingEmptyLines() {
            while (pendingEmptyContextLines > 0) {
                lines.add(DiffLineEntry(DiffLineType.CONTEXT, ""))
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
                    ),
                )
                lines = mutableListOf()
                added = 0
                removed = 0
            }
        }

        for (rawLine in rawDiff.lineSequence()) {
            val line = if (rawLine.isNotEmpty() && rawLine[rawLine.length - 1] == '\r') {
                rawLine.substring(0, rawLine.length - 1)
            } else {
                rawLine
            }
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
                    currentPath = bPart.ifEmpty { line.removePrefix("diff --git ").trim() }
                }
                line.startsWith("+++ b/") -> {
                    if (currentPath == null) currentPath = line.removePrefix("+++ b/").trim()
                }
                line.startsWith("index ") || line.startsWith("--- ") || line.startsWith("+++ ") -> Unit
                line.startsWith("@@") -> {
                    emitPendingEmptyLines()
                    lines.add(DiffLineEntry(DiffLineType.HUNK, line))
                }
                line.startsWith("+") && currentPath != null -> {
                    emitPendingEmptyLines()
                    added++
                    lines.add(DiffLineEntry(DiffLineType.ADDED, line))
                }
                line.startsWith("-") && currentPath != null -> {
                    emitPendingEmptyLines()
                    removed++
                    lines.add(DiffLineEntry(DiffLineType.REMOVED, line))
                }
                currentPath != null && lines.isNotEmpty() -> {
                    emitPendingEmptyLines()
                    lines.add(DiffLineEntry(DiffLineType.CONTEXT, line))
                }
            }
        }
        flush(includeTrailingEmptyLines = false)
        return files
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
            rows.add(
                DiffRow.FileHeader(
                    id = "file:$fileIndex:header:${block.filePath}",
                    fileIndex = fileIndex,
                    filePath = block.filePath,
                    added = block.added,
                    removed = block.removed,
                    hasLines = lineCount > 0,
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

    fun parseToState(rawDiff: String): ParsedDiffState {
        if (rawDiff.isBlank()) {
            return ParsedDiffState(
                rows = emptyList(),
                rawFallbackText = null,
                isEmpty = true,
            )
        }
        val blocks = parse(rawDiff)
        if (blocks.isEmpty()) {
            return ParsedDiffState(
                rows = emptyList(),
                rawFallbackText = rawDiff.trim(),
                isEmpty = false,
            )
        }
        return ParsedDiffState(
            rows = flatten(blocks),
            rawFallbackText = null,
            isEmpty = false,
        )
    }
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
) {
    val colors = AgyntTheme.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        DiffViewerContent(
            title = title,
            diffState = diffState,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        )
    }
}

@Composable
internal fun DiffViewerContent(
    title: String,
    diffState: DiffUiState,
    modifier: Modifier = Modifier,
    onRowComposedForTest: ((String) -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val horizontalScrollStates = remember(diffState.parsed) {
        mutableMapOf<Int, ScrollState>()
    }
    val fileMaxWidthStates = remember(diffState.parsed) {
        mutableMapOf<Int, MutableIntState>()
    }

    LazyColumn(
        modifier = modifier.onSizeChanged { viewportWidthPx = it.width },
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
    ) {
        item(key = "diff_sheet_title", contentType = "diff_title") {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        when {
            diffState.isLoading -> item(key = "diff_loading", contentType = "diff_status") {
                Text(
                    text = "Fetching git diff over SSH...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
            !diffState.errorMessage.isNullOrBlank() -> item(key = "diff_error", contentType = "diff_error") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.signalCrimsonDim)
                        .padding(12.dp),
                ) {
                    Text(
                        text = diffState.errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalCrimson,
                    )
                }
            }
            diffState.parsed.isEmpty -> item(key = "diff_empty", contentType = "diff_status") {
                Text(
                    text = "Working tree is clean.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
            diffState.parsed.rows.isEmpty() && !diffState.parsed.rawFallbackText.isNullOrBlank() -> {
                item(key = "diff_raw_fallback", contentType = "diff_raw_fallback") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = diffState.parsed.rawFallbackText,
                            style = AgyntTextStyles.monoCode,
                            color = colors.inkPrimary,
                        )
                    }
                }
            }
            else -> {
                items(
                    items = diffState.parsed.rows,
                    key = { it.id },
                    contentType = { it.contentType },
                ) { row ->
                    onRowComposedForTest?.invoke(row.id)
                    DiffRowItem(
                        row = row,
                        viewportWidthPx = viewportWidthPx,
                        horizontalScrollStates = horizontalScrollStates,
                        fileMaxWidthStates = fileMaxWidthStates,
                    )
                }
            }
        }

        item(key = "diff_bottom_spacer", contentType = "diff_spacer") {
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun DiffRowItem(
    row: DiffRow,
    viewportWidthPx: Int,
    horizontalScrollStates: MutableMap<Int, ScrollState>,
    fileMaxWidthStates: MutableMap<Int, MutableIntState>,
) {
    val colors = AgyntTheme.colors
    when (row) {
        is DiffRow.FileHeader -> {
            val headerShape = if (row.hasLines) FileHeaderTopShape else AgyntShapes.compactRow
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(headerShape)
                    .background(colors.stratumRaised)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = row.filePath,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("+${row.added}", style = AgyntTextStyles.monoMicro, color = colors.signalEmerald)
                    Text("-${row.removed}", style = AgyntTextStyles.monoMicro, color = colors.signalCrimson)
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
            val bg = when (row.type) {
                DiffLineType.ADDED -> colors.signalEmeraldDim
                DiffLineType.REMOVED -> colors.signalCrimsonDim
                DiffLineType.HUNK -> colors.stratumBase
                DiffLineType.CONTEXT -> colors.stratumWell
            }
            val fg = when (row.type) {
                DiffLineType.ADDED -> colors.signalEmerald
                DiffLineType.REMOVED -> colors.signalCrimson
                DiffLineType.HUNK -> colors.signalSky
                DiffLineType.CONTEXT -> colors.inkSecondary
            }
            val lineShape = if (row.isLastLineInFile) FileLineBottomShape else RectangleShape
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(lineShape)
                    .background(colors.stratumWell)
                    .padding(
                        top = if (row.isFirstLineInFile) 6.dp else 0.dp,
                        bottom = if (row.isLastLineInFile) 6.dp else 0.dp,
                    )
                    .horizontalScroll(scrollState),
            ) {
                Box(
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
                        }
                        .padding(horizontal = 10.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = row.text,
                        style = AgyntTextStyles.monoCode,
                        color = fg,
                    )
                }
            }
        }
        is DiffRow.FileFooterSpacer -> {
            Spacer(Modifier.height(12.dp))
        }
    }
}
