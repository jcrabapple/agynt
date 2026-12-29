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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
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
    private val previewFenceLineRegex = Regex("""(?m)^\s*(?:```|~~~).*$""")
    private val previewLinkRegex = Regex("""\[([^\]\n]+)\]\(([^\s)]+)\)""")
    private val previewHeadingRegex = Regex("""(?m)^\s*#{1,6}\s+""")
    private val previewQuoteRegex = Regex("""(?m)^\s*>\s?""")
    private val previewBulletRegex = Regex("""(?m)^\s*[-*+]\s+""")
    private val previewBoldRegex = Regex("""\*\*([^*\n]+)\*\*|__([^_\n]+)__""")
    private val previewStrikeRegex = Regex("""~~([^~\n]+)~~""")
    private val previewItalicRegex = Regex("""\*([^*\n]+)\*""")
    private val previewWhitespaceRegex = Regex("""\s+""")

    fun toPlainPreview(markdown: String, maxChars: Int = 160): String {
        if (markdown.isBlank()) return ""
        val cleaned = markdown
            .replace("\r\n", "\n")
            .replace(previewFenceLineRegex, " ")
            .replace(previewLinkRegex, "$1")
            .replace(previewHeadingRegex, "")
            .replace(previewQuoteRegex, "")
            .replace(previewBulletRegex, "• ")
            .replace(previewBoldRegex) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
            .replace(previewStrikeRegex, "$1")
            .replace(previewItalicRegex, "$1")
            .replace("`", "")
            .replace("**", "")
            .replace("__", "")
            .replace("~~", "")
            .replace(previewWhitespaceRegex, " ")
            .trim()
        return cleaned.take(maxChars)
    }

    fun parseBlocks(markdown: String): List<AgyntMdBlock> {
        if (markdown.isEmpty()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").lines()
        val blocks = mutableListOf<AgyntMdBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()

            // Fenced code block (tolerant of unclosed streaming fences)
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                val marker = trimmed.take(3)
                val lang = trimmed.drop(3).trim()
                val codeLines = mutableListOf<String>()
                var closed = false
                i++
                while (i < lines.size) {
                    if (lines[i].trimStart().startsWith(marker)) {
                        closed = true
                        i++
                        break
                    }
                    codeLines.add(lines[i])
                    i++
                }
                blocks.add(
                    AgyntMdBlock.CodeFence(
                        language = lang,
                        code = codeLines.joinToString("\n"),
                        isClosed = closed,
                    ),
                )
                continue
            }

            if (trimmed.isBlank()) {
                i++
                continue
            }

            if (hrRegex.matches(line)) {
                blocks.add(AgyntMdBlock.Rule)
                i++
                continue
            }

            headingRegex.matchEntire(trimmed)?.let { m ->
                blocks.add(AgyntMdBlock.Heading(level = m.groupValues[1].length, text = m.groupValues[2].trim()))
                i++
                continue
            }

            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quoteLines.add(lines[i].trimStart().removePrefix(">").trimStart())
                    i++
                }
                blocks.add(AgyntMdBlock.BlockQuote(quoteLines.joinToString("\n")))
                continue
            }

            unorderedRegex.matchEntire(line)?.let {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val m = unorderedRegex.matchEntire(lines[i]) ?: break
                    items.add(m.groupValues[1].trim())
                    i++
                }
                blocks.add(AgyntMdBlock.ListBlock(ordered = false, items = items))
                continue
            }

            orderedRegex.matchEntire(line)?.let { first ->
                val startNum = first.groupValues[1].toIntOrNull() ?: 1
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val m = orderedRegex.matchEntire(lines[i]) ?: break
                    items.add(m.groupValues[2].trim())
                    i++
                }
                blocks.add(AgyntMdBlock.ListBlock(ordered = true, items = items, startNumber = startNum))
                continue
            }

            // Paragraph until blank line or next structural token
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val cur = lines[i]
                val curTrim = cur.trimStart()
                if (curTrim.isBlank() ||
                    curTrim.startsWith("```") ||
                    curTrim.startsWith("~~~") ||
                    curTrim.startsWith(">") ||
                    hrRegex.matches(cur) ||
                    headingRegex.matches(curTrim) ||
                    unorderedRegex.matches(cur) ||
                    orderedRegex.matches(cur)
                ) {
                    break
                }
                paraLines.add(cur)
                i++
            }
            if (paraLines.isNotEmpty()) {
                blocks.add(AgyntMdBlock.Paragraph(paraLines.joinToString("\n")))
            } else {
                i++
            }
        }
        return blocks
    }
}

private val inlineTokenRegex = Regex(
    """(`[^`\n]+`)|(\[([^\]\n]+)\]\(([^\s)]+)\))|(\*\*[^*\n]+\*\*)|(~~[^~\n]+~~)|(\*[^*\n]+\*)""",
)

internal fun buildInlineAnnotatedString(text: String, colors: AgyntColors): AnnotatedString =
    buildAnnotatedString {
        appendInlineMarkdown(text, colors)
    }

private fun AnnotatedString.Builder.appendInlineMarkdown(text: String, colors: AgyntColors) {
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

@Composable
fun MarkdownContent(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val blocks = remember(markdown) { AgyntMarkdownParser.parseBlocks(markdown) }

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
                        Text(
                            text = buildInlineAnnotatedString(block.text, colors),
                            style = style,
                            color = colors.inkPrimary,
                        )
                    }
                    is AgyntMdBlock.Paragraph -> {
                        Text(
                            text = buildInlineAnnotatedString(block.text, colors),
                            style = AgyntTextStyles.bodyProse,
                            color = colors.inkPrimary,
                        )
                    }
                    is AgyntMdBlock.ListBlock -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.items.forEachIndexed { idx, item ->
                                val prefix = if (block.ordered) "${block.startNumber + idx}." else "•"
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
                                        text = buildInlineAnnotatedString(item, colors),
                                        style = AgyntTextStyles.bodyProse,
                                        color = colors.inkPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    is AgyntMdBlock.BlockQuote -> {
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
                                text = buildInlineAnnotatedString(block.text, colors),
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

@Composable
private fun CodeFenceCard(language: String, code: String) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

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
                    .clickable {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                        copied = true
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = "Copy code",
                    tint = if (copied) colors.signalEmerald else colors.inkSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (copied) "Copied" else "Copy",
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
