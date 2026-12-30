package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

@Immutable
sealed interface AgyntMdBlock {
    data class Heading(val level: Int, val text: String) : AgyntMdBlock
    data class Paragraph(val text: String) : AgyntMdBlock
    data class CodeFence(val language: String, val code: String, val isClosed: Boolean) : AgyntMdBlock
    data class ListBlock(val ordered: Boolean, val items: List<String>, val startNumber: Int = 1) : AgyntMdBlock
    data class BlockQuote(val text: String) : AgyntMdBlock
    data object Rule : AgyntMdBlock
}

/**
 * Pure JVM Markdown block parser supporting headings (H1..H4), paragraphs,
 * closed and unclosed streaming code fences, ordered/unordered lists,
 * blockquotes, and horizontal rules.
 */
object AgyntMarkdownParser {
    private val headingRegex = Regex("""^(#{1,4})\s+(.+)$""")
    private val unorderedRegex = Regex("""^\s*[-*+]\s+(.+)$""")
    private val orderedRegex = Regex("""^\s*(\d+)\.\s+(.+)$""")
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
                if (!isFence) {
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
                spans.add(
                    ParsedBlockSpan(
                        block = AgyntMdBlock.CodeFence(
                            language = lang,
                            code = codeLines.joinToString("\n"),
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
                unorderedRegex.matchEntire(line)?.let {
                    val blockStart = lineObj.startOffset
                    val firstTerminated = lineObj.hasCompleteTerminator
                    val items = mutableListOf<String>()
                    var lastLine = lineObj
                    while (i < lines.size) {
                        val m = unorderedRegex.matchEntire(lines[i].text) ?: break
                        lastLine = lines[i]
                        items.add(m.groupValues[1].trim())
                        i++
                    }
                    val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                    i = afterBlank.nextIndex
                    spans.add(
                        ParsedBlockSpan(
                            block = AgyntMdBlock.ListBlock(ordered = false, items = items),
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
                    val startNum = first.groupValues[1].toIntOrNull() ?: 1
                    val items = mutableListOf<String>()
                    var lastLine = lineObj
                    while (i < lines.size) {
                        val m = orderedRegex.matchEntire(lines[i].text) ?: break
                        lastLine = lines[i]
                        items.add(m.groupValues[2].trim())
                        i++
                    }
                    val (hasBlank, afterBlank) = consumeTrailingBlanks(lines, i, lastLine.nextOffset)
                    i = afterBlank.nextIndex
                    spans.add(
                        ParsedBlockSpan(
                            block = AgyntMdBlock.ListBlock(ordered = true, items = items, startNumber = startNum),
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
                    curTrim.startsWith(">") ||
                    (isHrCandidate(curTrim) && hrRegex.matches(cur)) ||
                    (isHeadingCandidate(curTrim) && headingRegex.matches(curTrim)) ||
                    (isUnorderedCandidate(curTrim) && unorderedRegex.matches(cur)) ||
                    (isOrderedCandidate(curTrim) && orderedRegex.matches(cur))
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
    """(`[^`\n]+`)|(\[([^\]\n]+)\]\(([^\s)]+)\))|(\*\*[^*\n]+\*\*)|(~~[^~\n]+~~)|(\*[^*\n]+\*)""",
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
            '`', '[', '*', '~' -> return true
        }
    }
    return false
}

@Composable
fun MarkdownContent(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val parser = remember { IncrementalMarkdownParser() }
    val blocks = remember(markdown) { parser.update(markdown) }

    SelectionContainer(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (block in blocks) {
                when (block) {
                    is AgyntMdBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.labelLarge
                        }
                        val annotatedText = remember(block.text, colors) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        Text(
                            text = annotatedText,
                            style = style,
                            color = colors.inkPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    is AgyntMdBlock.Paragraph -> {
                        val annotatedText = remember(block.text, colors) {
                            buildInlineAnnotatedString(block.text, colors)
                        }
                        Text(
                            text = annotatedText,
                            style = AgyntTextStyles.bodyProse,
                            color = colors.inkPrimary,
                        )
                    }
                    is AgyntMdBlock.ListBlock -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.items.forEachIndexed { idx, item ->
                                val prefix = if (block.ordered) "${block.startNumber + idx}." else "•"
                                val annotatedItem = remember(item, colors) {
                                    buildInlineAnnotatedString(item, colors)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(start = 4.dp),
                                ) {
                                    Text(
                                        text = prefix,
                                        style = AgyntTextStyles.bodyProse,
                                        color = colors.inkSecondary,
                                    )
                                    Text(
                                        text = annotatedItem,
                                        style = AgyntTextStyles.bodyProse,
                                        color = colors.inkPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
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
                                style = AgyntTextStyles.bodyProse,
                                color = colors.signalSky,
                            )
                            Text(
                                text = annotatedText,
                                style = AgyntTextStyles.bodyProse.copy(fontStyle = FontStyle.Italic),
                                color = colors.inkSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is AgyntMdBlock.CodeFence -> CodeFenceCard(block.language, block.code)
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
internal fun CodeFenceCard(language: String, code: String) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember(code) { mutableStateOf(false) }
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
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "code" },
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(AgyntShapes.pill)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = if (copied) copiedCodeA11y else copyCodeA11y
                        liveRegion = LiveRegionMode.Polite
                    }
                    .clickable {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                        copied = true
                        resetJob = launchCodeFenceCopyReset(scope, resetJob) {
                            copied = false
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) colors.signalEmerald else colors.inkSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (copied) copiedLabel else copyLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (copied) colors.signalEmerald else colors.inkSecondary,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text = code,
                style = AgyntTextStyles.monoCode,
                color = colors.inkPrimary,
            )
        }
    }
}
