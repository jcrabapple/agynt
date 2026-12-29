package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

data class DiffLineEntry(
    val type: DiffLineType,
    val text: String,
)

data class DiffFileBlock(
    val filePath: String,
    val added: Int,
    val removed: Int,
    val lines: List<DiffLineEntry>,
)

object DiffParser {
    fun parse(rawDiff: String): List<DiffFileBlock> {
        val text = rawDiff.replace("\r\n", "\n")
        if (text.isBlank()) return emptyList()

        val files = mutableListOf<DiffFileBlock>()
        var currentPath: String? = null
        var lines = mutableListOf<DiffLineEntry>()
        var added = 0
        var removed = 0

        fun flush() {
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

        for (line in text.trimEnd('\n').lines()) {
            when {
                line.startsWith("diff --git ") -> {
                    flush()
                    val bPart = line.substringAfter(" b/", missingDelimiterValue = "").trim()
                    currentPath = bPart.ifEmpty { line.removePrefix("diff --git ").trim() }
                }
                line.startsWith("+++ b/") -> {
                    if (currentPath == null) currentPath = line.removePrefix("+++ b/").trim()
                }
                line.startsWith("index ") || line.startsWith("--- ") || line.startsWith("+++ ") -> Unit
                line.startsWith("@@") -> {
                    lines.add(DiffLineEntry(DiffLineType.HUNK, line))
                }
                line.startsWith("+") && currentPath != null -> {
                    added++
                    lines.add(DiffLineEntry(DiffLineType.ADDED, line))
                }
                line.startsWith("-") && currentPath != null -> {
                    removed++
                    lines.add(DiffLineEntry(DiffLineType.REMOVED, line))
                }
                currentPath != null && lines.isNotEmpty() -> {
                    lines.add(DiffLineEntry(DiffLineType.CONTEXT, line))
                }
            }
        }
        flush()
        return files
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffViewerSheet(
    title: String,
    rawDiff: String,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val blocks = remember(rawDiff) { DiffParser.parse(rawDiff) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )

            when {
                isLoading -> Text("Fetching git diff over SSH...", style = MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                !errorMessage.isNullOrBlank() -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.signalCrimsonDim)
                        .padding(12.dp),
                ) {
                    Text(errorMessage, style = MaterialTheme.typography.bodyMedium, color = colors.signalCrimson)
                }
                rawDiff.isBlank() -> Text(
                    text = "Working tree is clean.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                blocks.isEmpty() -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumWell)
                        .padding(12.dp),
                ) {
                    Text(rawDiff.trim(), style = AgyntTextStyles.monoCode, color = colors.inkPrimary)
                }
                else -> blocks.forEach { block ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.stratumRaised)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = block.filePath,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("+${block.added}", style = AgyntTextStyles.monoMicro, color = colors.signalEmerald)
                                Text("-${block.removed}", style = AgyntTextStyles.monoMicro, color = colors.signalCrimson)
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(vertical = 6.dp),
                        ) {
                            block.lines.forEach { entry ->
                                val bg = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmeraldDim
                                    DiffLineType.REMOVED -> colors.signalCrimsonDim
                                    DiffLineType.HUNK -> colors.stratumBase
                                    DiffLineType.CONTEXT -> colors.stratumWell
                                }
                                val fg = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmerald
                                    DiffLineType.REMOVED -> colors.signalCrimson
                                    DiffLineType.HUNK -> colors.signalSky
                                    DiffLineType.CONTEXT -> colors.inkSecondary
                                }
                                Text(
                                    text = entry.text,
                                    style = AgyntTextStyles.monoCode,
                                    color = fg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(bg)
                                        .padding(horizontal = 10.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}
