package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import us.snakepit.agynt.R
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

@Composable
internal fun CardActionPill(
    label: String,
    icon: ImageVector,
    a11yDescription: String,
    colors: AgyntColors,
    highlighted: Boolean = false,
    error: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val containerColor = when {
        error -> colors.signalCrimsonDim
        highlighted -> colors.signalEmeraldDim
        else -> colors.stratumBase
    }
    val borderColor = when {
        error -> colors.signalCrimson.copy(alpha = 0.45f)
        highlighted -> colors.signalEmerald.copy(alpha = 0.45f)
        else -> colors.hairline
    }
    val contentColor = when {
        error -> colors.signalCrimson
        highlighted -> colors.signalEmerald
        !enabled -> colors.inkMuted
        else -> colors.inkSecondary
    }
    AccessiblePillTarget(
        onClick = onClick,
        enabled = enabled,
        contentDescription = a11yDescription,
        liveRegionMode = if (highlighted || error) LiveRegionMode.Polite else null,
        shape = AgyntShapes.pill,
        containerColor = containerColor,
        border = BorderStroke(
            width = 1.dp,
            color = borderColor,
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
        )
    }
}

@Composable
internal fun PreviewSourceSegmentedToggle(
    showSource: Boolean,
    colors: AgyntColors,
    onSelectPreview: () -> Unit,
    onSelectSource: () -> Unit,
) {
    val previewLabel = stringResource(R.string.action_preview)
    val sourceLabel = stringResource(R.string.action_source)
    Row(
        modifier = Modifier
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgyntSelectableTabBar(
            modifier = Modifier
                .clip(AgyntShapes.pill)
                .background(colors.stratumWell)
                .border(1.dp, colors.hairline, AgyntShapes.pill)
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SegmentPillButton(
                label = previewLabel,
                isSelected = !showSource,
                colors = colors,
                onClick = onSelectPreview,
            )
            SegmentPillButton(
                label = sourceLabel,
                isSelected = showSource,
                colors = colors,
                onClick = onSelectSource,
            )
        }
    }
}

@Composable
private fun SegmentPillButton(
    label: String,
    isSelected: Boolean,
    colors: AgyntColors,
    onClick: () -> Unit,
) {
    AccessiblePillTarget(
        selected = isSelected,
        role = Role.Tab,
        onClick = onClick,
        contentDescription = label,
        shape = AgyntShapes.pill,
        containerColor = if (isSelected) colors.signalSky else colors.stratumWell,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) colors.inkInverse else colors.inkSecondary,
        )
    }
}

/**
 * Display LaTeX equation card (`$$...$$`).
 * Renders formatted KaTeX offline when closed, falls back cleanly to raw monospace
 * text while streaming, and includes an unobtrusive source/preview toggle.
 */
@Composable
internal fun MathBlockCard(
    expression: String,
    isClosed: Boolean,
) {
    val colors = AgyntTheme.colors
    var showSource by remember(expression, isClosed) { mutableStateOf(false) }
    val previewLabel = stringResource(R.string.action_preview)
    val sourceLabel = stringResource(R.string.action_source)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        if (!isClosed) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(
                    text = "$$ $expression",
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkPrimary,
                )
            }
        } else {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (showSource) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 14.dp, end = 88.dp, top = 14.dp, bottom = 14.dp),
                    ) {
                        Text(
                            text = expression,
                            style = AgyntTextStyles.monoCode,
                            color = colors.inkPrimary,
                        )
                    }
                } else {
                    val html = remember(expression, colors) {
                        SandboxedHtmlTemplates.buildKatexHtml(expression, colors)
                    }
                    SandboxedWebViewHost(
                        html = html,
                        allowJavaScript = true,
                        allowBundledAssets = true,
                        minHeight = 64.dp,
                        maxHeight = 280.dp,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 6.dp),
                ) {
                    CardActionPill(
                        label = if (showSource) previewLabel else sourceLabel,
                        icon = if (showSource) Icons.Rounded.Visibility else Icons.Rounded.Code,
                        a11yDescription = if (showSource) previewLabel else sourceLabel,
                        colors = colors,
                        onClick = { showSource = !showSource },
                    )
                }
            }
        }
    }
}

internal enum class MermaidPngExportState {
    IDLE,
    EXPORTING,
    SAVED,
    FAILED,
}

internal suspend fun decodeAndSaveMermaidPng(
    context: Context,
    dataUrl: String?,
    decoder: (String) -> ByteArray? = DiagramPngExporter::decodePngDataUrl,
    saver: (Context, ByteArray) -> Boolean = { ctx, bytes -> DiagramPngExporter.savePngBytes(ctx, bytes) },
): Boolean = withContext(Dispatchers.IO) {
    val bytes = dataUrl?.let(decoder) ?: return@withContext false
    saver(context, bytes)
}

private suspend fun evaluateWebViewJavascript(webView: WebView, script: String): String? =
    suspendCancellableCoroutine { cont ->
        webView.evaluateJavascript(script) { value ->
            if (cont.isActive) {
                cont.resume(value)
            }
        }
    }

internal suspend fun exportMermaidPngFromWebView(
    webView: WebView,
    context: Context,
): Boolean {
    val started = evaluateWebViewJavascript(
        webView,
        "window.__agyntExportPng && window.__agyntExportPng();",
    )?.trim()?.removeSurrounding("\"")
    if (started.isNullOrEmpty() || started == "null" || started == "ERROR") {
        return false
    }

    var dataUrl: String? = null
    for (attempt in 0 until 12) {
        delay(120L)
        val candidate = evaluateWebViewJavascript(
            webView,
            "window.__agyntPngResult || ''",
        )?.trim()?.removeSurrounding("\"")
        if (candidate == "ERROR") {
            return false
        }
        if (!candidate.isNullOrEmpty() && candidate != "null") {
            dataUrl = candidate
            break
        }
    }
    return decodeAndSaveMermaidPng(context = context, dataUrl = dataUrl)
}

/**
 * Mermaid diagram card (` ```mermaid ... ``` `).
 * Matches the approved design mockup with `mermaid` label, segmented Preview/Source
 * toggle, and Save PNG action exporting the rendered diagram to device storage.
 */
@Composable
internal fun MermaidCard(
    diagram: String,
    isClosed: Boolean,
    exportPng: suspend (WebView, Context) -> Boolean = ::exportMermaidPngFromWebView,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSource by remember(diagram, isClosed) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var exportState by remember(diagram) { mutableStateOf(MermaidPngExportState.IDLE) }
    var exportJob by remember(diagram) { mutableStateOf<Job?>(null) }
    var saveResetJob by remember(diagram) { mutableStateOf<Job?>(null) }

    DisposableEffect(diagram) {
        onDispose {
            exportJob?.cancel()
            exportJob = null
            saveResetJob?.cancel()
            saveResetJob = null
        }
    }

    val savePngLabel = stringResource(R.string.action_save_png)
    val savingLabel = stringResource(R.string.action_saving)
    val savedLabel = stringResource(R.string.action_saved)
    val saveFailedLabel = stringResource(R.string.action_save_failed)
    val savePngA11y = stringResource(R.string.action_save_mermaid_png)
    val saveFailedA11y = stringResource(R.string.action_save_mermaid_png_failed)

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
                text = "mermaid",
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
            if (isClosed) {
                PreviewSourceSegmentedToggle(
                    showSource = showSource,
                    colors = colors,
                    onSelectPreview = { showSource = false },
                    onSelectSource = {
                        showSource = true
                        exportJob?.cancel()
                        exportJob = null
                        saveResetJob?.cancel()
                        saveResetJob = null
                        exportState = MermaidPngExportState.IDLE
                    },
                )
                if (!showSource) {
                    val pillLabel = when (exportState) {
                        MermaidPngExportState.IDLE -> savePngLabel
                        MermaidPngExportState.EXPORTING -> savingLabel
                        MermaidPngExportState.SAVED -> savedLabel
                        MermaidPngExportState.FAILED -> saveFailedLabel
                    }
                    val pillIcon = when (exportState) {
                        MermaidPngExportState.IDLE, MermaidPngExportState.EXPORTING -> Icons.Rounded.Download
                        MermaidPngExportState.SAVED -> Icons.Rounded.Check
                        MermaidPngExportState.FAILED -> Icons.Rounded.Warning
                    }
                    val pillA11y = when (exportState) {
                        MermaidPngExportState.IDLE -> savePngA11y
                        MermaidPngExportState.EXPORTING -> savingLabel
                        MermaidPngExportState.SAVED -> savedLabel
                        MermaidPngExportState.FAILED -> saveFailedA11y
                    }
                    CardActionPill(
                        label = pillLabel,
                        icon = pillIcon,
                        a11yDescription = pillA11y,
                        colors = colors,
                        highlighted = exportState == MermaidPngExportState.SAVED,
                        error = exportState == MermaidPngExportState.FAILED,
                        enabled = webViewRef != null && exportState != MermaidPngExportState.EXPORTING,
                        onClick = {
                            if (exportState == MermaidPngExportState.EXPORTING) return@CardActionPill
                            val wv = webViewRef ?: return@CardActionPill
                            exportState = MermaidPngExportState.EXPORTING
                            saveResetJob?.cancel()
                            saveResetJob = null
                            exportJob?.cancel()
                            exportJob = scope.launch {
                                val exported = runCatching { exportPng(wv, context) }.getOrDefault(false)
                                if (!isActive || showSource || webViewRef !== wv) return@launch
                                exportState = if (exported) {
                                    MermaidPngExportState.SAVED
                                } else {
                                    MermaidPngExportState.FAILED
                                }
                                exportJob = null
                                saveResetJob = launchCodeFenceCopyReset(scope, saveResetJob) {
                                    exportState = MermaidPngExportState.IDLE
                                }
                            }
                        },
                    )
                }
            }
        }
        HorizontalDivider(color = colors.hairline)

        if (!isClosed || showSource) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = diagram,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkPrimary,
                )
            }
        } else {
            val html = remember(diagram, colors) {
                SandboxedHtmlTemplates.buildMermaidHtml(diagram, colors)
            }
            SandboxedWebViewHost(
                html = html,
                allowJavaScript = true,
                allowBundledAssets = true,
                minHeight = 180.dp,
                maxHeight = 520.dp,
                onWebViewReady = { webViewRef = it },
            )
        }
    }
}

/**
 * Callbacks provided by the host screen so [HtmlPreviewCard] can launch the opt-in
 * interactive micro-app runner or pin an artifact without altering MarkdownContent signatures.
 */
data class MicroAppCardActions(
    val onRunMicroApp: (language: String, source: String) -> Unit = { _, _ -> },
    val onPinMicroApp: (language: String, source: String) -> Unit = { _, _ -> },
    val isMicroAppPinned: (language: String, source: String) -> Boolean = { _, _ -> false },
)

val LocalMicroAppActions = staticCompositionLocalOf { MicroAppCardActions() }

/**
 * Sandboxed HTML / SVG preview card (` ```html ` or ` ```svg `).
 * Runs untrusted markup with JavaScript disabled, strict CSP, and zero network/file access.
 * Provides opt-in Run and Pin actions to launch or save the artifact as an offline micro-app.
 */
@Composable
internal fun HtmlPreviewCard(
    language: String,
    source: String,
    isClosed: Boolean,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val microAppActions = LocalMicroAppActions.current
    var showSource by remember(source, isClosed) { mutableStateOf(false) }
    var copied by remember(source) { mutableStateOf(false) }
    var pinnedLocal by remember(source) { mutableStateOf(microAppActions.isMicroAppPinned(language, source)) }
    val isPinned = pinnedLocal || microAppActions.isMicroAppPinned(language, source)
    var resetJob by remember(source) { mutableStateOf<Job?>(null) }

    DisposableEffect(source) {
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
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumRaised)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = language.ifBlank { "html" },
                style = AgyntTextStyles.monoMicro,
                color = colors.inkSecondary,
            )
            if (isClosed) {
                PreviewSourceSegmentedToggle(
                    showSource = showSource,
                    colors = colors,
                    onSelectPreview = { showSource = false },
                    onSelectSource = { showSource = true },
                )
                CardActionPill(
                    label = "Run",
                    icon = Icons.Rounded.PlayArrow,
                    a11yDescription = "Run interactive micro-app",
                    colors = colors,
                    highlighted = false,
                    onClick = { microAppActions.onRunMicroApp(language, source) },
                )
                CardActionPill(
                    label = if (isPinned) "Pinned" else "Pin",
                    icon = Icons.Rounded.PushPin,
                    a11yDescription = if (isPinned) "Micro-app pinned" else "Pin micro-app to tools",
                    colors = colors,
                    highlighted = isPinned,
                    onClick = {
                        pinnedLocal = true
                        microAppActions.onPinMicroApp(language, source)
                    },
                )
            }
            CardActionPill(
                label = if (copied) copiedLabel else copyLabel,
                icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                a11yDescription = if (copied) copiedCodeA11y else copyCodeA11y,
                colors = colors,
                highlighted = copied,
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText(language, source))
                    copied = true
                    resetJob = launchCodeFenceCopyReset(scope, resetJob) {
                        copied = false
                    }
                },
            )
        }
        HorizontalDivider(color = colors.hairline)

        if (!isClosed || showSource) {
            val highlighted = remember(source, language, colors) {
                SyntaxHighlighter.highlight(source, language, colors)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = highlighted,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkPrimary,
                )
            }
        } else {
            val html = remember(source, language, colors) {
                SandboxedHtmlTemplates.buildUntrustedHtmlPreview(source, language, colors)
            }
            SandboxedWebViewHost(
                html = html,
                allowJavaScript = false,
                allowBundledAssets = false,
                minHeight = 140.dp,
                maxHeight = 440.dp,
            )
        }
    }
}

/**
 * Full-screen mobile reader dialog for wide code blocks (with line numbers)
 * and wide Markdown tables, featuring word-wrap toggle, one-tap copy, and close controls.
 */
@Composable
internal fun MarkdownCodeFullScreenReader(
    language: String,
    code: String,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wordWrap by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            resetJob?.cancel()
            resetJob = null
        }
    }

    val lines = remember(code) { code.split('\n') }
    val highlighted = remember(code, language, colors) {
        SyntaxHighlighter.highlight(code, language, colors)
    }

    FullScreenReaderScaffold(
        title = language.ifBlank { "code" },
        wordWrap = wordWrap,
        copied = copied,
        colors = colors,
        onToggleWordWrap = { wordWrap = !wordWrap },
        onCopy = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("code", code))
            copied = true
            resetJob = launchCodeFenceCopyReset(scope, resetJob) { copied = false }
        },
        onDismiss = onDismiss,
    ) {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
            val verticalState = rememberScrollState()
            val horizontalState = rememberScrollState()
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalState)
                    .then(if (wordWrap) Modifier else Modifier.horizontalScroll(horizontalState))
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!wordWrap) {
                    DisableSelection {
                        Column(
                            modifier = Modifier.widthIn(min = 28.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            for (idx in lines.indices) {
                                Text(
                                    text = (idx + 1).toString(),
                                    style = AgyntTextStyles.monoCode,
                                    color = colors.inkMuted,
                                    textAlign = TextAlign.End,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = highlighted,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkPrimary,
                    softWrap = wordWrap,
                    modifier = if (wordWrap) Modifier.weight(1f) else Modifier,
                )
            }
        }
    }
}

@Composable
internal fun MarkdownTableFullScreenReader(
    block: AgyntMdBlock.Table,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wordWrap by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            resetJob?.cancel()
            resetJob = null
        }
    }

    val tableTitle = stringResource(R.string.markdown_table_title)
    val markdownCopyText = remember(block) { formatTableAsMarkdown(block) }

    FullScreenReaderScaffold(
        title = tableTitle,
        wordWrap = wordWrap,
        copied = copied,
        colors = colors,
        onToggleWordWrap = { wordWrap = !wordWrap },
        onCopy = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("table", markdownCopyText))
            copied = true
            resetJob = launchCodeFenceCopyReset(scope, resetJob) { copied = false }
        },
        onDismiss = onDismiss,
    ) {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                MarkdownTableBody(
                    block = block,
                    colors = colors,
                    wordWrap = wordWrap,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumBase)
                        .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                )
            }
        }
    }
}

@Composable
private fun FullScreenReaderScaffold(
    title: String,
    wordWrap: Boolean,
    copied: Boolean,
    colors: AgyntColors,
    onToggleWordWrap: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val wrapLabel = stringResource(if (wordWrap) R.string.action_wrap_on else R.string.action_wrap_off)
    val wrapA11y = stringResource(R.string.action_toggle_word_wrap)
    val copyLabel = stringResource(R.string.action_copy)
    val copiedLabel = stringResource(R.string.action_copied)
    val closeA11y = stringResource(R.string.action_close_reader)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.stratumWell,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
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
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CardActionPill(
                            label = wrapLabel,
                            icon = Icons.AutoMirrored.Rounded.WrapText,
                            a11yDescription = wrapA11y,
                            colors = colors,
                            highlighted = wordWrap,
                            onClick = onToggleWordWrap,
                        )
                        CardActionPill(
                            label = if (copied) copiedLabel else copyLabel,
                            icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            a11yDescription = if (copied) copiedLabel else copyLabel,
                            colors = colors,
                            highlighted = copied,
                            onClick = onCopy,
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(AgyntShapes.pill)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = closeA11y
                                }
                                .clickable(role = Role.Button, onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.hairline)
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    content()
                }
            }
        }
    }
}

internal fun formatTableAsMarkdown(block: AgyntMdBlock.Table): String {
    if (block.headers.isEmpty()) return ""
    val sb = StringBuilder()
    sb.append("| ").append(block.headers.joinToString(" | ")).append(" |\n")
    sb.append("| ")
    sb.append(
        block.headers.indices.joinToString(" | ") { col ->
            when (block.alignments.getOrElse(col) { TableAlignment.LEFT }) {
                TableAlignment.CENTER -> ":---:"
                TableAlignment.RIGHT -> "---:"
                TableAlignment.LEFT -> "---"
            }
        },
    )
    sb.append(" |")
    for (row in block.rows) {
        sb.append("\n| ")
        sb.append(block.headers.indices.joinToString(" | ") { col -> row.getOrElse(col) { "" } })
        sb.append(" |")
    }
    return sb.toString()
}
