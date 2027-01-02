package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import us.snakepit.agynt.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

enum class TableAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

@Immutable
sealed interface AgyntMdBlock {
    data class Heading(val level: Int, val text: String) : AgyntMdBlock
    data class Paragraph(val text: String) : AgyntMdBlock
    data class CodeFence(val language: String, val code: String, val isClosed: Boolean) : AgyntMdBlock
    data class MathBlock(val expression: String, val isClosed: Boolean) : AgyntMdBlock
    data class MermaidBlock(val diagram: String, val isClosed: Boolean) : AgyntMdBlock
    data class HtmlPreviewBlock(val language: String, val source: String, val isClosed: Boolean) : AgyntMdBlock
    data class ListBlock(
        val ordered: Boolean,
        val items: List<String>,
        val startNumber: Int = 1,
        val itemDepths: List<Int> = List(items.size) { 0 },
        val itemOrdered: List<Boolean> = List(items.size) { ordered },
    ) : AgyntMdBlock
    data class Table(
        val headers: List<String>,
        val rows: List<List<String>>,
        val alignments: List<TableAlignment> = List(headers.size) { TableAlignment.LEFT },
    ) : AgyntMdBlock
    data class BlockQuote(val text: String) : AgyntMdBlock
    data object Rule : AgyntMdBlock
}

/**
 * Pure JVM Markdown block parser supporting headings (H1..H6), paragraphs,
 * closed and unclosed streaming code fences, nested ordered/unordered lists,
 * GFM pipe tables, blockquotes, and horizontal rules.
 */
object AgyntMarkdownParser {
    private val headingRegex = Regex("""^(#{1,6})\s+(.+)$""")
    private val unorderedRegex = Regex("""^([ \t]*)[-*+]\s+(.+)$""")
    private val orderedRegex = Regex("""^([ \t]*)(\d+)\.\s+(.+)$""")
    private val hrRegex = Regex("""^\s*(?:---+|\*\*\*+|___+)\s*$""")
    private val previewLinkRegex = Regex("""\[([^\]\n]+)\]\(([^\s)]+)\)""")
    private val previewBoldRegex = Regex("""\*\*([^*\n]+)\*\*|__([^_\n]+)__""")
    private val previewStrikeRegex = Regex("""~~([^~\n]+)~~""")
    private val previewItalicRegex = Regex("""\*([^*\n]+)\*""")

    fun toPlainPreview(markdown: String, maxChars: Int = 160): String {
        if (maxChars <= 0) return ""
        if (markdown.isEmpty()) return ""

        val out = StringBuilder(minOf(maxChars + 16, markdown.length))
        val len = markdown.length
        var pos = 0

        while (pos < len && out.length < maxChars) {
            var lineEnd = pos
            while (lineEnd < len) {
                val c = markdown[lineEnd]
                if (c == '\n' || c == '\r') break
                lineEnd++
            }
            val nextPos = when {
                lineEnd >= len -> len
                markdown[lineEnd] == '\r' && lineEnd + 1 < len && markdown[lineEnd + 1] == '\n' -> lineEnd + 2
                else -> lineEnd + 1
            }

            // Skip leading whitespace within the line
            var firstNonWs = pos
            while (firstNonWs < lineEnd && markdown[firstNonWs].isWhitespace()) {
                firstNonWs++
            }

            if (firstNonWs < lineEnd) {
                val isFence = (lineEnd - firstNonWs >= 3) && (
                    (markdown[firstNonWs] == '`' && markdown[firstNonWs + 1] == '`' && markdown[firstNonWs + 2] == '`') ||
                        (markdown[firstNonWs] == '~' && markdown[firstNonWs + 1] == '~' && markdown[firstNonWs + 2] == '~')
                    )
                if (!isFence && !isTableSeparatorRange(markdown, firstNonWs, lineEnd)) {
                    val remaining = maxChars - out.length
                    // Bound giant single-line inputs to a safe window past the remaining preview budget
                    val windowLimit = maxOf(remaining * 4, 512)
                    val effectiveEnd = if (lineEnd - pos > windowLimit) {
                        findBoundedLineEnd(markdown, pos, lineEnd, pos + windowLimit)
                    } else {
                        lineEnd
                    }
                    val cleanedLine = cleanPreviewLine(markdown.substring(pos, effectiveEnd))
                    appendCollapsedWhitespace(out, cleanedLine, maxChars)
                }
            }
            pos = nextPos
        }

        return if (out.length <= maxChars) out.toString() else out.substring(0, maxChars)
    }

    private fun findBoundedLineEnd(text: String, lineStart: Int, lineEnd: Int, target: Int): Int {
        var idx = minOf(target, lineEnd)
        // Avoid slicing inside an open Markdown link [label](url)
        val openBracket = text.lastIndexOf('[', idx - 1)
        if (openBracket >= lineStart) {
            val closeParen = text.indexOf(')', openBracket)
            if (closeParen in idx until lineEnd) {
                idx = closeParen + 1
            }
        }
        // Advance to next whitespace so we don't split a token mid-delimiter
        while (idx < lineEnd && !text[idx].isWhitespace()) {
            idx++
        }
        return idx
    }

    private fun cleanPreviewLine(rawLine: String): String {
        var line = rawLine
        if (line.contains("](")) {
            line = previewLinkRegex.replace(line, "$1")
        }
        var start = 0
        val len = line.length
        while (start < len && line[start].isWhitespace()) start++
        // Heading prefix: ^\s*#{1,6}\s+
        if (start < len && line[start] == '#') {
            var h = start
            while (h < len && h - start < 6 && line[h] == '#') h++
            if (h < len && line[h].isWhitespace()) {
                var ws = h
                while (ws < len && line[ws].isWhitespace()) ws++
                line = line.substring(ws)
                start = 0
                while (start < line.length && line[start].isWhitespace()) start++
            }
        }
        // Quote prefix: ^\s*>\s?
        if (start < line.length && line[start] == '>') {
            var q = start + 1
            if (q < line.length && line[q].isWhitespace()) q++
            line = line.substring(q)
            start = 0
            while (start < line.length && line[start].isWhitespace()) start++
        }
        // Bullet prefix: ^\s*[-*+]\s+
        if (start < line.length && (line[start] == '-' || line[start] == '*' || line[start] == '+')) {
            val afterMarker = start + 1
            if (afterMarker < line.length && line[afterMarker].isWhitespace()) {
                var ws = afterMarker
                while (ws < line.length && line[ws].isWhitespace()) ws++
                line = "• " + line.substring(ws)
            }
        }
        if (line.contains('|')) {
            val trimmedPipe = line.trim()
            if (trimmedPipe.startsWith('|') || trimmedPipe.endsWith('|') || trimmedPipe.contains(" | ")) {
                val cells = splitTableRow(trimmedPipe).filter { it.isNotEmpty() }
                if (cells.isNotEmpty()) {
                    line = cells.joinToString(" · ")
                }
            }
        }
        if (line.contains("**") || line.contains("__")) {
            line = previewBoldRegex.replace(line) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
        }
        if (line.contains("~~")) {
            line = previewStrikeRegex.replace(line, "$1")
        }
        if (line.contains('*')) {
            line = previewItalicRegex.replace(line, "$1")
        }
        if (line.contains('`')) line = line.replace("`", "")
        if (line.contains("**")) line = line.replace("**", "")
        if (line.contains("__")) line = line.replace("__", "")
        if (line.contains("~~")) line = line.replace("~~", "")
        return line
    }

    private fun appendCollapsedWhitespace(out: StringBuilder, text: String, maxChars: Int) {
        var i = 0
        val len = text.length
        while (i < len && out.length < maxChars) {
            while (i < len && text[i].isWhitespace()) i++
            if (i >= len) break
            if (out.isNotEmpty()) {
                out.append(' ')
                if (out.length >= maxChars) break
            }
            while (i < len && !text[i].isWhitespace() && out.length < maxChars) {
                out.append(text[i])
                i++
            }
        }
    }

    fun parseBlocks(markdown: String): List<AgyntMdBlock> {
        if (markdown.isEmpty()) return emptyList()
        return parseBlocksInternal(markdown, startOffset = 0).blocks.map { it.block }
    }

    internal data class ParsedLine(
        val text: String,
        val startOffset: Int,
        val nextOffset: Int,
        val hasCompleteTerminator: Boolean,
    )

    internal data class ParsedBlockSpan(
        val block: AgyntMdBlock,
        val startOffset: Int,
        val endOffset: Int,
        val firstLineTerminated: Boolean,
        val lastLineTerminated: Boolean,
        val followedByCompletedBlankLine: Boolean,
        val afterBlankOffset: Int,
    )

    internal data class ParsedBlocksResult(
        val blocks: List<ParsedBlockSpan>,
        val leadingCompletedBlankEndOffset: Int,
    )

    internal fun parseBlocksInternal(markdown: String, startOffset: Int): ParsedBlocksResult {
        if (startOffset >= markdown.length) {
            return ParsedBlocksResult(emptyList(), startOffset)
        }
        val lines = scanLines(markdown, startOffset)
        val spans = mutableListOf<ParsedBlockSpan>()
        var i = 0
        var leadingCompletedBlankEnd = startOffset

        while (i < lines.size) {
            val lineObj = lines[i]
            val line = lineObj.text
            val trimmed = line.trimStart()

            // Fenced code block (tolerant of unclosed streaming fences)
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                val blockStart = lineObj.startOffset
                val firstTerminated = lineObj.hasCompleteTerminator
                val marker = trimmed.take(3)
                val lang = trimmed.drop(3).trim()
                val codeLines = mutableListOf<String>()
                var closed = false
                var lastLine = lineObj
                i++
                while (i < lines.size) {
                    lastLine = lines[i]
                    if (lines[i].text.trimStart().startsWith(marker)) {
                        closed = true
                        i++
                        break
                    }
                    codeLines.add(lines[i].text)
                    i++
                }
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                i = afterBlank.nextIndex
                val body = codeLines.joinToString("\n")
                val normalizedLang = lang.trim().lowercase().substringBefore(' ').substringBefore('{')
                val fencedBlock: AgyntMdBlock = when (normalizedLang) {
                    "mermaid" -> AgyntMdBlock.MermaidBlock(
                        diagram = body,
                        isClosed = closed,
                    )
                    "html", "svg" -> AgyntMdBlock.HtmlPreviewBlock(
                        language = normalizedLang,
                        source = body,
                        isClosed = closed,
                    )
                    else -> AgyntMdBlock.CodeFence(
                        language = lang,
                        code = body,
                        isClosed = closed,
                    )
                }
                spans.add(
                    ParsedBlockSpan(
                        block = fencedBlock,
                        startOffset = blockStart,
                        endOffset = lastLine.nextOffset,
                        firstLineTerminated = firstTerminated,
                        lastLineTerminated = lastLine.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
                continue
            }

            // Display math block $$...$$ (single-line or multi-line, tolerant of unclosed streaming blocks)
            if (trimmed.startsWith("$$")) {
                val blockStart = lineObj.startOffset
                val firstTerminated = lineObj.hasCompleteTerminator
                val afterOpen = trimmed.removePrefix("$$")
                val sameLineClose = afterOpen.indexOf("$$")
                val mathLines = mutableListOf<String>()
                var closed = false
                var lastLine = lineObj
                if (sameLineClose >= 0) {
                    val expr = afterOpen.substring(0, sameLineClose).trim()
                    if (expr.isNotEmpty()) mathLines.add(expr)
                    closed = true
                    i++
                } else {
                    if (afterOpen.trim().isNotEmpty()) {
                        mathLines.add(afterOpen.trim())
                    }
                    i++
                    while (i < lines.size) {
                        lastLine = lines[i]
                        val curTrimmed = lines[i].text.trim()
                        if (curTrimmed.startsWith("$$")) {
                            closed = true
                            i++
                            break
                        }
                        if (curTrimmed.endsWith("$$") && curTrimmed.length >= 2) {
                            val beforeClose = curTrimmed.removeSuffix("$$").trim()
                            if (beforeClose.isNotEmpty()) mathLines.add(beforeClose)
                            closed = true
                            i++
                            break
                        }
                        mathLines.add(lines[i].text)
                        i++
                    }
                }
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                i = afterBlank.nextIndex
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.MathBlock(
                            expression = mathLines.joinToString("\n").trim(),
                            isClosed = closed,
                        ),
                        startOffset = blockStart,
                        endOffset = lastLine.nextOffset,
                        firstLineTerminated = firstTerminated,
                        lastLineTerminated = lastLine.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
                continue
            }

            if (trimmed.isBlank()) {
                if (spans.isEmpty() && lineObj.hasCompleteTerminator) {
                    leadingCompletedBlankEnd = lineObj.nextOffset
                }
                i++
                continue
            }

            if (isHrCandidate(trimmed) && hrRegex.matches(line)) {
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i + 1, lineObj.nextOffset)
                i = afterBlank.nextIndex
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.Rule,
                        startOffset = lineObj.startOffset,
                        endOffset = lineObj.nextOffset,
                        firstLineTerminated = lineObj.hasCompleteTerminator,
                        lastLineTerminated = lineObj.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
                continue
            }

            if (isHeadingCandidate(trimmed)) {
                headingRegex.matchEntire(trimmed)?.let { m ->
                    val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i + 1, lineObj.nextOffset)
                    i = afterBlank.nextIndex
                    spans.add(
                        ParsedBlockSpan(
                            block = AgyntMdBlock.Heading(level = m.groupValues[1].length, text = m.groupValues[2].trim()),
                            startOffset = lineObj.startOffset,
                            endOffset = lineObj.nextOffset,
                            firstLineTerminated = lineObj.hasCompleteTerminator,
                            lastLineTerminated = lineObj.hasCompleteTerminator,
                            followedByCompletedBlankLine = hasBlank,
                            afterBlankOffset = afterBlank.completedBlankEndOffset,
                        ),
                    )
                    continue
                }
            }

            if (trimmed.startsWith(">")) {
                val blockStart = lineObj.startOffset
                val firstTerminated = lineObj.hasCompleteTerminator
                val quoteLines = mutableListOf<String>()
                var lastLine = lineObj
                while (i < lines.size && lines[i].text.trimStart().startsWith(">")) {
                    lastLine = lines[i]
                    quoteLines.add(lines[i].text.trimStart().removePrefix(">").trimStart())
                    i++
                }
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                i = afterBlank.nextIndex
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.BlockQuote(quoteLines.joinToString("\n")),
                        startOffset = blockStart,
                        endOffset = lastLine.nextOffset,
                        firstLineTerminated = firstTerminated,
                        lastLineTerminated = lastLine.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
                continue
            }

            if (isUnorderedCandidate(trimmed)) {
                unorderedRegex.matchEntire(line)?.let { first ->
                    val blockStart = lineObj.startOffset
                    val firstTerminated = lineObj.hasCompleteTerminator
                    val baseIndent = computeIndentWidth(first.groupValues[1])
                    val items = mutableListOf<String>()
                    val depths = mutableListOf<Int>()
                    val orderedFlags = mutableListOf<Boolean>()
                    var lastLine = lineObj
                    while (i < lines.size) {
                        val curText = lines[i].text
                        val uMatch = unorderedRegex.matchEntire(curText)
                        if (uMatch != null) {
                            val indent = computeIndentWidth(uMatch.groupValues[1])
                            lastLine = lines[i]
                            items.add(uMatch.groupValues[2].trim())
                            depths.add(((indent - baseIndent).coerceAtLeast(0) / 2).coerceAtMost(4))
                            orderedFlags.add(false)
                            i++
                            continue
                        }
                        val oMatch = orderedRegex.matchEntire(curText)
                        if (oMatch != null) {
                            val indent = computeIndentWidth(oMatch.groupValues[1])
                            if (indent > baseIndent) {
                                lastLine = lines[i]
                                items.add(oMatch.groupValues[3].trim())
                                depths.add(((indent - baseIndent) / 2).coerceIn(1, 4))
                                orderedFlags.add(true)
                                i++
                                continue
                            }
                        }
                        break
                    }
                    val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                    i = afterBlank.nextIndex
                    spans.add(
                        ParsedBlockSpan(
                            block = AgyntMdBlock.ListBlock(
                                ordered = false,
                                items = items,
                                itemDepths = depths,
                                itemOrdered = orderedFlags,
                            ),
                            startOffset = blockStart,
                            endOffset = lastLine.nextOffset,
                            firstLineTerminated = firstTerminated,
                            lastLineTerminated = lastLine.hasCompleteTerminator,
                            followedByCompletedBlankLine = hasBlank,
                            afterBlankOffset = afterBlank.completedBlankEndOffset,
                        ),
                    )
                    continue
                }
            }

            if (isOrderedCandidate(trimmed)) {
                orderedRegex.matchEntire(line)?.let { first ->
                    val blockStart = lineObj.startOffset
                    val firstTerminated = lineObj.hasCompleteTerminator
                    val baseIndent = computeIndentWidth(first.groupValues[1])
                    val startNum = first.groupValues[2].toIntOrNull() ?: 1
                    val items = mutableListOf<String>()
                    val depths = mutableListOf<Int>()
                    val orderedFlags = mutableListOf<Boolean>()
                    var lastLine = lineObj
                    while (i < lines.size) {
                        val curText = lines[i].text
                        val oMatch = orderedRegex.matchEntire(curText)
                        if (oMatch != null) {
                            val indent = computeIndentWidth(oMatch.groupValues[1])
                            lastLine = lines[i]
                            items.add(oMatch.groupValues[3].trim())
                            depths.add(((indent - baseIndent).coerceAtLeast(0) / 2).coerceAtMost(4))
                            orderedFlags.add(true)
                            i++
                            continue
                        }
                        val uMatch = unorderedRegex.matchEntire(curText)
                        if (uMatch != null) {
                            val indent = computeIndentWidth(uMatch.groupValues[1])
                            if (indent > baseIndent) {
                                lastLine = lines[i]
                                items.add(uMatch.groupValues[2].trim())
                                depths.add(((indent - baseIndent) / 2).coerceIn(1, 4))
                                orderedFlags.add(false)
                                i++
                                continue
                            }
                        }
                        break
                    }
                    val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                    i = afterBlank.nextIndex
                    spans.add(
                        ParsedBlockSpan(
                            block = AgyntMdBlock.ListBlock(
                                ordered = true,
                                items = items,
                                startNumber = startNum,
                                itemDepths = depths,
                                itemOrdered = orderedFlags,
                            ),
                            startOffset = blockStart,
                            endOffset = lastLine.nextOffset,
                            firstLineTerminated = firstTerminated,
                            lastLineTerminated = lastLine.hasCompleteTerminator,
                            followedByCompletedBlankLine = hasBlank,
                            afterBlankOffset = afterBlank.completedBlankEndOffset,
                        ),
                    )
                    continue
                }
            }

            // GFM pipe table (header row + delimiter row + 0..N body rows)
            val tableHeaderAndAlign = matchTableStart(lines, i)
            if (tableHeaderAndAlign != null) {
                val (headers, alignments) = tableHeaderAndAlign
                val blockStart = lineObj.startOffset
                val firstTerminated = lineObj.hasCompleteTerminator
                var lastLine = lines[i + 1]
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size) {
                    val rowText = lines[i].text
                    val rowTrim = rowText.trimStart()
                    if (rowTrim.isBlank() ||
                        !rowText.contains('|') ||
                        rowTrim.startsWith("```") ||
                        rowTrim.startsWith("~~~") ||
                        rowTrim.startsWith("$$") ||
                        rowTrim.startsWith(">") ||
                        (isHrCandidate(rowTrim) && hrRegex.matches(rowText)) ||
                        (isHeadingCandidate(rowTrim) && headingRegex.matches(rowTrim)) ||
                        (isUnorderedCandidate(rowTrim) && unorderedRegex.matches(rowText)) ||
                        (isOrderedCandidate(rowTrim) && orderedRegex.matches(rowText))
                    ) {
                        break
                    }
                    val rawCells = splitTableRow(rowText)
                    val normalized = List(headers.size) { col -> rawCells.getOrElse(col) { "" } }
                    rows.add(normalized)
                    lastLine = lines[i]
                    i++
                }
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                i = afterBlank.nextIndex
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.Table(
                            headers = headers,
                            rows = rows,
                            alignments = alignments,
                        ),
                        startOffset = blockStart,
                        endOffset = lastLine.nextOffset,
                        firstLineTerminated = firstTerminated,
                        lastLineTerminated = lastLine.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
                continue
            }

            // Paragraph until blank line or next structural token
            val blockStart = lineObj.startOffset
            val firstTerminated = lineObj.hasCompleteTerminator
            val paraLines = mutableListOf<String>()
            var lastLine = lineObj
            while (i < lines.size) {
                val cur = lines[i].text
                val curTrim = cur.trimStart()
                if (curTrim.isBlank() ||
                    curTrim.startsWith("```") ||
                    curTrim.startsWith("~~~") ||
                    curTrim.startsWith("$$") ||
                    curTrim.startsWith(">") ||
                    (isHrCandidate(curTrim) && hrRegex.matches(cur)) ||
                    (isHeadingCandidate(curTrim) && headingRegex.matches(curTrim)) ||
                    (isUnorderedCandidate(curTrim) && unorderedRegex.matches(cur)) ||
                    (isOrderedCandidate(curTrim) && orderedRegex.matches(cur)) ||
                    (cur.contains('|') && matchTableStart(lines, i) != null)
                ) {
                    break
                }
                lastLine = lines[i]
                paraLines.add(cur)
                i++
            }
            if (paraLines.isNotEmpty()) {
                val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                i = afterBlank.nextIndex
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.Paragraph(paraLines.joinToString("\n")),
                        startOffset = blockStart,
                        endOffset = lastLine.nextOffset,
                        firstLineTerminated = firstTerminated,
                        lastLineTerminated = lastLine.hasCompleteTerminator,
                        followedByCompletedBlankLine = hasBlank,
                        afterBlankOffset = afterBlank.completedBlankEndOffset,
                    ),
                )
            } else {
                i++
            }
        }
        return ParsedBlocksResult(spans, leadingCompletedBlankEnd)
    }

    private fun isHrCandidate(trimmed: String): Boolean =
        trimmed.length >= 3 && (trimmed[0] == '-' || trimmed[0] == '*' || trimmed[0] == '_')

    private fun isHeadingCandidate(trimmed: String): Boolean =
        trimmed.isNotEmpty() && trimmed[0] == '#'

    private fun isUnorderedCandidate(trimmed: String): Boolean =
        trimmed.length >= 2 && (trimmed[0] == '-' || trimmed[0] == '*' || trimmed[0] == '+')

    private fun isOrderedCandidate(trimmed: String): Boolean =
        trimmed.length >= 3 && trimmed[0] in '0'..'9'

    private fun computeIndentWidth(leadingWhitespace: String): Int {
        var width = 0
        for (ch in leadingWhitespace) {
            width += if (ch == '\t') 2 else 1
        }
        return width
    }

    private fun matchTableStart(
        lines: List<ParsedLine>,
        index: Int,
    ): Pair<List<String>, List<TableAlignment>>? {
        if (index + 1 >= lines.size) return null
        val headerLine = lines[index].text
        val sepLine = lines[index + 1].text
        if (!headerLine.contains('|') || !sepLine.contains('|') || !sepLine.contains('-')) {
            return null
        }
        val headers = splitTableRow(headerLine)
        val trimmedHeader = headerLine.trim()
        val hasOuterPipes = trimmedHeader.startsWith('|') && trimmedHeader.endsWith('|')
        if (headers.isEmpty() || (headers.size < 2 && !hasOuterPipes)) {
            return null
        }
        val alignments = parseTableSeparator(sepLine, headers.size) ?: return null
        return headers to alignments
    }

    private fun parseTableSeparator(line: String, expectedCols: Int): List<TableAlignment>? {
        val cells = splitTableRow(line)
        if (cells.size != expectedCols) return null
        val alignments = ArrayList<TableAlignment>(cells.size)
        for (raw in cells) {
            if (raw.isEmpty()) return null
            val startsColon = raw.startsWith(':')
            val endsColon = raw.endsWith(':')
            val dashStart = if (startsColon) 1 else 0
            val dashEnd = if (endsColon) raw.length - 1 else raw.length
            if (dashEnd <= dashStart) return null
            for (idx in dashStart until dashEnd) {
                if (raw[idx] != '-') return null
            }
            alignments.add(
                when {
                    startsColon && endsColon -> TableAlignment.CENTER
                    endsColon -> TableAlignment.RIGHT
                    else -> TableAlignment.LEFT
                },
            )
        }
        return alignments
    }

    private fun isTableSeparatorRange(text: String, start: Int, end: Int): Boolean {
        var hasPipe = false
        var hasDash = false
        for (idx in start until end) {
            when (text[idx]) {
                '|' -> hasPipe = true
                '-' -> hasDash = true
                ':', ' ', '\t' -> Unit
                else -> return false
            }
        }
        return hasPipe && hasDash
    }

    private fun splitTableRow(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        val startIdx = if (trimmed.startsWith('|')) 1 else 0
        val endIdx = if (trimmed.length > startIdx && trimmed.endsWith('|') && !isEscapedPipe(trimmed, trimmed.lastIndex)) {
            trimmed.length - 1
        } else {
            trimmed.length
        }
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var idx = startIdx
        while (idx < endIdx) {
            val ch = trimmed[idx]
            if (ch == '\\' && idx + 1 < endIdx && trimmed[idx + 1] == '|') {
                current.append('|')
                idx += 2
            } else if (ch == '|') {
                cells.add(current.toString().trim())
                current.setLength(0)
                idx++
            } else {
                current.append(ch)
                idx++
            }
        }
        cells.add(current.toString().trim())
        return cells
    }

    private fun isEscapedPipe(text: String, pipeIndex: Int): Boolean {
        var backslashes = 0
        var i = pipeIndex - 1
        while (i >= 0 && text[i] == '\\') {
            backslashes++
            i--
        }
        return backslashes % 2 == 1
    }

    private data class TrailingBlanks(
        val nextIndex: Int,
        val completedBlankEndOffset: Int,
    )

    private fun consumeTrailingBlanks(
        lines: List<ParsedLine>,
        startIndex: Int,
        fallbackOffset: Int,
    ): Pair<Boolean, TrailingBlanks> {
        var idx = startIndex
        var hasCompletedBlank = false
        var completedEnd = fallbackOffset
        while (idx < lines.size && lines[idx].text.isBlank()) {
            if (lines[idx].hasCompleteTerminator) {
                hasCompletedBlank = true
                completedEnd = lines[idx].nextOffset
            }
            idx++
        }
        return hasCompletedBlank to TrailingBlanks(idx, completedEnd)
    }

    private fun scanLines(markdown: String, startOffset: Int): List<ParsedLine> {
        val len = markdown.length
        val result = ArrayList<ParsedLine>()
        var pos = startOffset
        var endedWithTerminator = false

        while (pos < len) {
            var lineEnd = pos
            while (lineEnd < len) {
                val c = markdown[lineEnd]
                if (c == '\n' || c == '\r') break
                lineEnd++
            }
            if (lineEnd >= len) {
                result.add(
                    ParsedLine(
                        text = markdown.substring(pos, len),
                        startOffset = pos,
                        nextOffset = len,
                        hasCompleteTerminator = false,
                    ),
                )
                endedWithTerminator = false
                break
            }
            val isCrLf = markdown[lineEnd] == '\r' && lineEnd + 1 < len && markdown[lineEnd + 1] == '\n'
            val nextPos = if (isCrLf) lineEnd + 2 else lineEnd + 1
            // A trailing '\r' at the very end of the string may become '\r\n' on the next streaming chunk.
            val completeTerminator = markdown[lineEnd] == '\n' || isCrLf || lineEnd + 1 < len
            result.add(
                ParsedLine(
                    text = markdown.substring(pos, lineEnd),
                    startOffset = pos,
                    nextOffset = nextPos,
                    hasCompleteTerminator = completeTerminator,
                ),
            )
            pos = nextPos
            endedWithTerminator = true
        }

        // Match CharSequence.lines() which emits a trailing empty line after a final line terminator.
        if (endedWithTerminator) {
            result.add(
                ParsedLine(
                    text = "",
                    startOffset = len,
                    nextOffset = len,
                    hasCompleteTerminator = false,
                ),
            )
        }
        return result
    }
}

/**
 * Stateful append-aware incremental Markdown block parser.
 * Retains closed prefix blocks when [markdown] extends the previous input and
 * re-parses only from the last open block boundary, falling back to a full parse
 * on non-append edits.
 */
class IncrementalMarkdownParser {
    private var lastMarkdown: String = ""
    private var stableBlocks: MutableList<AgyntMdBlock> = mutableListOf()
    private var stableEndOffset: Int = 0
    private var lastBlocks: List<AgyntMdBlock> = emptyList()

    fun update(markdown: String): List<AgyntMdBlock> {
        if (markdown == lastMarkdown) return lastBlocks
        if (markdown.isEmpty()) {
            reset()
            return emptyList()
        }

        val isAppend = lastMarkdown.isNotEmpty() &&
            markdown.length >= lastMarkdown.length &&
            markdown.startsWith(lastMarkdown)
        if (!isAppend) {
            reset()
        }

        val parsed = AgyntMarkdownParser.parseBlocksInternal(markdown, stableEndOffset)
        val spans = parsed.blocks

        if (spans.isEmpty()) {
            if (parsed.leadingCompletedBlankEndOffset > stableEndOffset) {
                stableEndOffset = parsed.leadingCompletedBlankEndOffset
            }
            lastMarkdown = markdown
            lastBlocks = if (stableBlocks.isEmpty()) emptyList() else stableBlocks.toList()
            return lastBlocks
        }

        var frozenCount = 0
        for (j in spans.indices) {
            val span = spans[j]
            val isSelfClosed = when (val b = span.block) {
                is AgyntMdBlock.Heading, AgyntMdBlock.Rule -> span.lastLineTerminated
                is AgyntMdBlock.CodeFence -> b.isClosed && span.lastLineTerminated
                is AgyntMdBlock.MathBlock -> b.isClosed && span.lastLineTerminated
                is AgyntMdBlock.MermaidBlock -> b.isClosed && span.lastLineTerminated
                is AgyntMdBlock.HtmlPreviewBlock -> b.isClosed && span.lastLineTerminated
                else -> false
            }
            val isFollowedByStableBoundary = span.followedByCompletedBlankLine ||
                (j < spans.lastIndex && spans[j + 1].firstLineTerminated)

            if (isSelfClosed || isFollowedByStableBoundary) {
                stableBlocks.add(span.block)
                stableEndOffset = if (span.followedByCompletedBlankLine) {
                    span.afterBlankOffset
                } else {
                    span.endOffset
                }
                frozenCount++
            } else {
                break
            }
        }

        val combined = ArrayList<AgyntMdBlock>(stableBlocks.size + (spans.size - frozenCount))
        combined.addAll(stableBlocks)
        for (j in frozenCount until spans.size) {
            combined.add(spans[j].block)
        }

        lastMarkdown = markdown
        lastBlocks = combined
        return combined
    }

    private fun reset() {
        lastMarkdown = ""
        stableBlocks = mutableListOf()
        stableEndOffset = 0
        lastBlocks = emptyList()
    }
}

private val inlineTokenRegex = Regex(
    """(`[^`\n]+`)|(\[([^\]\n]+)\]\(([^\s)]+)\))|(\*\*[^*\n]+\*\*)|(~~[^~\n]+~~)|(\*[^*\n]+\*)|((?<!\\)\$\$[^$\n]+?\$\$)|((?<!\\)\$(?!\s)[^$\n]*?[^\s$]\$(?!\d))""",
)

internal var onInlineSpanBuiltForTest: ((String) -> Unit)? = null

internal fun buildInlineAnnotatedString(text: String, colors: AgyntColors): AnnotatedString {
    onInlineSpanBuiltForTest?.invoke(text)
    return buildAnnotatedString {
        appendInlineMarkdown(text, colors)
    }
}

private fun AnnotatedString.Builder.appendInlineMarkdown(text: String, colors: AgyntColors) {
    if (!hasInlineMarkdownTrigger(text)) {
        append(text)
        return
    }
    var cursor = 0
    for (match in inlineTokenRegex.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val token = match.value
        when {
            token.startsWith("`") && token.endsWith("`") -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.5.sp,
                        color = colors.inlineCodeInk,
                        background = colors.inlineCodeBg,
                    ),
                ) {
                    append(token.substring(1, token.length - 1))
                }
            }
            match.groups[2] != null -> {
                val label = match.groupValues[3]
                val url = match.groupValues[4]
                val isWebUrl = url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true)
                if (isWebUrl) {
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = colors.signalSky,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                    ) {
                        appendInlineMarkdown(label, colors)
                    }
                } else {
                    // Render non-HTTP links (e.g. file:///root/agynt/SOUL.md) cleanly without emitting a file:// LinkAnnotation.
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.5.sp,
                            color = colors.inlineCodeInk,
                            background = colors.inlineCodeBg,
                        ),
                    ) {
                        append(label)
                    }
                }
            }
            token.startsWith("**") && token.endsWith("**") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    appendInlineMarkdown(token.substring(2, token.length - 2), colors)
                }
            }
            token.startsWith("~~") && token.endsWith("~~") -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = colors.inkSecondary)) {
                    appendInlineMarkdown(token.substring(2, token.length - 2), colors)
                }
            }
            token.startsWith("*") && token.endsWith("*") -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(token.substring(1, token.length - 1), colors)
                }
            }
            token.startsWith("$$") && token.endsWith("$$") && token.length > 4 -> {
                val expr = token.substring(2, token.length - 2)
                InlineMathFormatter.run {
                    appendFormattedInlineMath(expr, colors)
                }
            }
            token.startsWith("$") && token.endsWith("$") && token.length > 2 -> {
                val expr = token.substring(1, token.length - 1)
                InlineMathFormatter.run {
                    appendFormattedInlineMath(expr, colors)
                }
            }
            else -> append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}

private fun hasInlineMarkdownTrigger(text: String): Boolean {
    for (i in text.indices) {
        when (text[i]) {
            '`', '[', '*', '~', '$' -> return true
        }
    }
    return false
}

internal fun headingTextStyleForLevel(level: Int): TextStyle = when (level) {
    1 -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp,
    )
    2 -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.25).sp,
    )
    3 -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.15).sp,
    )
    4 -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
    )
    5 -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
    else -> TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
}

@Composable
fun MarkdownContent(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val textStyles = AgyntTheme.textStyles
    val parser = remember { IncrementalMarkdownParser() }
    val blocks = remember(markdown) { parser.update(markdown) }

    SelectionContainer(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (block in blocks) {
                when (block) {
                    is AgyntMdBlock.Heading -> {
                        val style = remember(block.level, textStyles) {
                            textStyles.headingForLevel(block.level)
                        }
                        val annotatedText = remember(block.text, colors) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        Text(
                            text = annotatedText,
                            style = style,
                            color = if (block.level >= 6) colors.inkSecondary else colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    is AgyntMdBlock.Paragraph -> {
                        val annotatedText = remember(block.text, colors) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        Text(
                            text = annotatedText,
                            style = textStyles.bodyProse,
                            color = colors.inkPrimary,
                        )
                    }
                    is AgyntMdBlock.ListBlock -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val depthCounters = IntArray(5)
                            block.items.forEachIndexed { idx, item ->
                                val depth = block.itemDepths.getOrElse(idx) { 0 }.coerceIn(0, 4)
                                val isOrderedItem = block.itemOrdered.getOrElse(idx) { block.ordered }
                                for (d in (depth + 1) until depthCounters.size) {
                                    depthCounters[d] = 0
                                }
                                val prefix = if (isOrderedItem) {
                                    val nextNum = if (depth == 0 && depthCounters[0] == 0) {
                                        block.startNumber
                                    } else {
                                        depthCounters[depth] + 1
                                    }
                                    depthCounters[depth] = nextNum
                                    "$nextNum."
                                } else {
                                    when (depth) {
                                        0 -> "•"
                                        1 -> "◦"
                                        else -> "▪"
                                    }
                                }
                                val annotatedItem = remember(item, colors) {
                                    buildInlineAnnotatedString(item, colors)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(start = (4 + depth * 16).dp),
                                ) {
                                    Text(
                                        text = prefix,
                                        style = textStyles.bodyProse,
                                        color = if (depth > 0) colors.inkMuted else colors.inkSecondary,
                                    )
                                    Text(
                                        text = annotatedItem,
                                        style = textStyles.bodyProse,
                                        color = colors.inkPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    is AgyntMdBlock.Table -> MarkdownTableCard(block = block, colors = colors)
                    is AgyntMdBlock.BlockQuote -> {
                        val annotatedText = remember(block.text, colors) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.stratumBase)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "│",
                                style = textStyles.bodyProse,
                                color = colors.signalSky,
                            )
                            Text(
                                text = annotatedText,
                                style = textStyles.bodyProse.copy(fontStyle = FontStyle.Italic),
                                color = colors.inkSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is AgyntMdBlock.CodeFence -> CodeFenceCard(block.language, block.code, block.isClosed)
                    is AgyntMdBlock.MathBlock -> MathBlockCard(block.expression, block.isClosed)
                    is AgyntMdBlock.MermaidBlock -> MermaidCard(block.diagram, block.isClosed)
                    is AgyntMdBlock.HtmlPreviewBlock -> HtmlPreviewCard(block.language, block.source, block.isClosed)
                    AgyntMdBlock.Rule -> HorizontalDivider(color = colors.hairline)
                }
            }
        }
    }
}

internal const val CODE_FENCE_COPY_RESET_DELAY_MS = 2_000L

internal fun launchCodeFenceCopyReset(
    scope: CoroutineScope,
    previousJob: Job?,
    delayMs: Long = CODE_FENCE_COPY_RESET_DELAY_MS,
    onReset: () -> Unit,
): Job {
    previousJob?.cancel()
    return scope.launch {
        delay(delayMs)
        if (isActive) {
            onReset()
        }
    }
}

@Composable
private fun MarkdownTableCard(
    block: AgyntMdBlock.Table,
    colors: AgyntColors,
) {
    val columnCount = block.headers.size
    if (columnCount == 0) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember(block) { mutableStateOf(false) }
    var copied by remember(block) { mutableStateOf(false) }
    var resetJob by remember(block) { mutableStateOf<Job?>(null) }

    DisposableEffect(block) {
        onDispose {
            resetJob?.cancel()
            resetJob = null
        }
    }

    val expandLabel = stringResource(R.string.action_expand)
    val expandTableA11y = stringResource(R.string.action_expand_table)
    val copyLabel = stringResource(R.string.action_copy)
    val copiedLabel = stringResource(R.string.action_copied)
    val tableTitle = stringResource(R.string.markdown_table_title)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumRaised)
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${tableTitle.lowercase()} · ${block.rows.size}×$columnCount",
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CardActionPill(
                    label = expandLabel,
                    icon = Icons.Rounded.OpenInFull,
                    a11yDescription = expandTableA11y,
                    colors = colors,
                    onClick = { expanded = true },
                )
                CardActionPill(
                    label = if (copied) copiedLabel else copyLabel,
                    icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    a11yDescription = if (copied) copiedLabel else copyLabel,
                    colors = colors,
                    highlighted = copied,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("table", formatTableAsMarkdown(block)))
                        copied = true
                        resetJob = launchCodeFenceCopyReset(scope, resetJob) {
                            copied = false
                        }
                    },
                )
            }
        }
        HorizontalDivider(color = colors.hairline)
        MarkdownTableBody(
            block = block,
            colors = colors,
            wordWrap = false,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (expanded) {
        MarkdownTableFullScreenReader(
            block = block,
            onDismiss = { expanded = false },
        )
    }
}

@Composable
internal fun MarkdownTableBody(
    block: AgyntMdBlock.Table,
    colors: AgyntColors,
    wordWrap: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val columnCount = block.headers.size
    if (columnCount == 0) return
    val rowCount = 1 + block.rows.size

    Box(
        modifier = modifier
            .then(if (wordWrap) Modifier else Modifier.horizontalScroll(rememberScrollState())),
    ) {
        Layout(
            content = {
                // Header background strip
                Box(modifier = Modifier.background(colors.stratumWell))
                // Row dividers (between header and each body row)
                for (r in 1 until rowCount) {
                    HorizontalDivider(color = colors.hairline)
                }
                // Header cells
                for (c in 0 until columnCount) {
                    val headerText = block.headers[c]
                    val alignment = block.alignments.getOrElse(c) { TableAlignment.LEFT }
                    val annotated = remember(headerText, colors) {
                        buildInlineAnnotatedString(headerText, colors)
                    }
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = when (alignment) {
                            TableAlignment.CENTER -> Alignment.Center
                            TableAlignment.RIGHT -> Alignment.CenterEnd
                            TableAlignment.LEFT -> Alignment.CenterStart
                        },
                    ) {
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.inkSecondary,
                            textAlign = when (alignment) {
                                TableAlignment.CENTER -> TextAlign.Center
                                TableAlignment.RIGHT -> TextAlign.End
                                TableAlignment.LEFT -> TextAlign.Start
                            },
                        )
                    }
                }
                // Body cells
                for (row in block.rows) {
                    for (c in 0 until columnCount) {
                        val cellText = row.getOrElse(c) { "" }
                        val alignment = block.alignments.getOrElse(c) { TableAlignment.LEFT }
                        val annotated = remember(cellText, colors) {
                            buildInlineAnnotatedString(cellText, colors)
                        }
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = when (alignment) {
                                TableAlignment.CENTER -> Alignment.Center
                                TableAlignment.RIGHT -> Alignment.CenterEnd
                                TableAlignment.LEFT -> Alignment.CenterStart
                            },
                        ) {
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                                textAlign = when (alignment) {
                                    TableAlignment.CENTER -> TextAlign.Center
                                    TableAlignment.RIGHT -> TextAlign.End
                                    TableAlignment.LEFT -> TextAlign.Start
                                },
                            )
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val headerBgMeasurable = measurables[0]
            val dividerCount = (rowCount - 1).coerceAtLeast(0)
            val dividerMeasurables = measurables.subList(1, 1 + dividerCount)
            val cellMeasurables = measurables.subList(1 + dividerCount, measurables.size)

            val minColWidthPx = 84.dp.roundToPx()
            val maxColWidthPx = 220.dp.roundToPx()
            val dividerHeightPx = 1.dp.roundToPx().coerceAtLeast(1)

            val colWidths = IntArray(columnCount)
            val totalWidth: Int
            if (wordWrap && constraints.hasBoundedWidth && constraints.maxWidth > 0) {
                totalWidth = constraints.maxWidth
                val baseCol = (totalWidth / columnCount).coerceAtLeast(1)
                for (c in 0 until columnCount) colWidths[c] = baseCol
                colWidths[columnCount - 1] += (totalWidth - colWidths.sum())
            } else {
                // First pass: measure cells up to maxColWidthPx to determine natural column widths
                for (c in 0 until columnCount) colWidths[c] = minColWidthPx
                for (r in 0 until rowCount) {
                    for (c in 0 until columnCount) {
                        val m = cellMeasurables[r * columnCount + c]
                        val naturalWidth = m.maxIntrinsicWidth(Constraints.Infinity)
                        val clamped = naturalWidth.coerceIn(minColWidthPx, maxColWidthPx)
                        if (clamped > colWidths[c]) {
                            colWidths[c] = clamped
                        }
                    }
                }

                totalWidth = colWidths.sum().coerceAtLeast(constraints.minWidth)
                // Distribute any extra width proportionally if the table is narrower than minWidth
                val naturalSum = colWidths.sum()
                if (totalWidth > naturalSum && columnCount > 0) {
                    val extraPerCol = (totalWidth - naturalSum) / columnCount
                    for (c in 0 until columnCount) {
                        colWidths[c] += extraPerCol
                    }
                    colWidths[columnCount - 1] += (totalWidth - colWidths.sum())
                }
            }

            // Second pass: measure each cell with its exact column width
            val cellPlaceables = Array(rowCount) { r ->
                Array(columnCount) { c ->
                    val cellConstraints = Constraints(
                        minWidth = colWidths[c],
                        maxWidth = colWidths[c],
                    )
                    cellMeasurables[r * columnCount + c].measure(cellConstraints)
                }
            }

            val rowHeights = IntArray(rowCount) { r ->
                cellPlaceables[r].maxOfOrNull { it.height } ?: 0
            }

            val headerBgPlaceable = headerBgMeasurable.measure(
                Constraints.fixed(totalWidth, rowHeights[0].coerceAtLeast(0)),
            )
            val dividerPlaceables = dividerMeasurables.map {
                it.measure(Constraints.fixed(totalWidth, dividerHeightPx))
            }

            val totalHeight = rowHeights.sum() + dividerCount * dividerHeightPx
            layout(totalWidth, totalHeight) {
                headerBgPlaceable.placeRelative(0, 0)
                var y = 0
                for (r in 0 until rowCount) {
                    if (r > 0) {
                        dividerPlaceables[r - 1].placeRelative(0, y)
                        y += dividerHeightPx
                    }
                    var x = 0
                    val rowH = rowHeights[r]
                    for (c in 0 until columnCount) {
                        val p = cellPlaceables[r][c]
                        val yOffset = (rowH - p.height) / 2
                        p.placeRelative(x, y + yOffset)
                        x += colWidths[c]
                    }
                    y += rowH
                }
            }
        }
    }
}

@Composable
internal fun CodeFenceCard(
    language: String,
    code: String,
    isClosed: Boolean = true,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember(code) { mutableStateOf(false) }
    var expanded by remember(code) { mutableStateOf(false) }
    var resetJob by remember(code) { mutableStateOf<Job?>(null) }

    DisposableEffect(code) {
        onDispose {
            resetJob?.cancel()
            resetJob = null
        }
    }

    val copyLabel = stringResource(R.string.action_copy)
    val copiedLabel = stringResource(R.string.action_copied)
    val copyCodeA11y = stringResource(R.string.action_copy_code)
    val copiedCodeA11y = stringResource(R.string.action_copied_code)
    val expandLabel = stringResource(R.string.action_expand)
    val expandCodeA11y = stringResource(R.string.action_expand_code)

    val highlightedCode = remember(language, code, colors) {
        SyntaxHighlighter.highlight(code, language, colors)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumRaised)
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "code" },
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CardActionPill(
                    label = expandLabel,
                    icon = Icons.Rounded.OpenInFull,
                    a11yDescription = expandCodeA11y,
                    colors = colors,
                    onClick = { expanded = true },
                )
                CardActionPill(
                    label = if (copied) copiedLabel else copyLabel,
                    icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    a11yDescription = if (copied) copiedCodeA11y else copyCodeA11y,
                    colors = colors,
                    highlighted = copied,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                        copied = true
                        resetJob = launchCodeFenceCopyReset(scope, resetJob) {
                            copied = false
                        }
                    },
                )
            }
        }
        HorizontalDivider(color = colors.hairline)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text = highlightedCode,
                style = AgyntTheme.textStyles.monoCode,
                color = colors.inkPrimary,
            )
        }
    }

    if (expanded) {
        MarkdownCodeFullScreenReader(
            language = language,
            code = code,
            onDismiss = { expanded = false },
        )
    }
}
