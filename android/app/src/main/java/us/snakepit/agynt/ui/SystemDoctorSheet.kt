package us.snakepit.agynt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.snakepit.agynt.runtime.DoctorCheckResult
import us.snakepit.agynt.runtime.DoctorCheckStatus
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.SecretRedactor
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

private val REDACTED_TOKEN_REGEX = Regex("""\[REDACTED[A-Z_]*]""")

internal fun copyDiagnosticsText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, SecretRedactor.redact(text)))
}

internal fun shareRedactedDiagnostics(context: Context, subject: String, text: String) {
    val redacted = SecretRedactor.redact(text)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, redacted)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share redacted diagnostics"))
    }
}

@Composable
fun RedactedLogBox(
    title: String,
    logLines: List<String>,
    emptyMessage: String = "No log output yet.",
    showLineNumbers: Boolean = false,
    shareBundleProvider: (() -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val redactedLines = remember(logLines) {
        logLines.map { SecretRedactor.redact(it) }.filter { it.isNotBlank() }
    }
    val plainLogText = remember(redactedLines, emptyMessage) {
        if (redactedLines.isEmpty()) emptyMessage else redactedLines.joinToString("\n")
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(AgyntShapes.iconBox)
                        .clickable(enabled = redactedLines.isNotEmpty()) {
                            copyDiagnosticsText(context, title, plainLogText)
                            copied = true
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy logs",
                        tint = if (copied) colors.signalEmerald else colors.inkSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (copied) "Copied" else "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) colors.signalEmerald else colors.inkSecondary,
                        modifier = Modifier.copyFeedbackLiveRegion(
                            copied = copied,
                            copiedAnnouncement = "Copied logs",
                        ),
                    )
                }

                if (shareBundleProvider != null) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(AgyntShapes.iconBox)
                            .background(colors.signalSkyDim)
                            .clickable {
                                shareRedactedDiagnostics(
                                    context = context,
                                    subject = "Agynt Redacted Diagnostics",
                                    text = shareBundleProvider(),
                                )
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share redacted diagnostics",
                            tint = colors.signalSky,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Share redacted",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalSky,
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            SelectionContainer {
                if (redactedLines.isEmpty()) {
                    Text(
                        text = emptyMessage,
                        style = AgyntTextStyles.monoCode,
                        color = colors.inkMuted,
                    )
                } else if (showLineNumbers) {
                    val annotated = remember(redactedLines, colors.inkMuted, colors.inkSecondary, colors.signalAmber) {
                        buildAnnotatedString {
                            redactedLines.forEachIndexed { index, line ->
                                if (index > 0) append('\n')
                                withStyle(SpanStyle(color = colors.inkMuted)) {
                                    append("${index + 1}. ")
                                }
                                appendRedactedHighlighted(line, colors.inkSecondary, colors.signalAmber)
                            }
                        }
                    }
                    Text(
                        text = annotated,
                        style = AgyntTextStyles.monoCode,
                    )
                } else {
                    val annotated = remember(redactedLines, colors.inkSecondary, colors.signalAmber) {
                        buildAnnotatedString {
                            redactedLines.forEachIndexed { index, line ->
                                if (index > 0) append('\n')
                                appendRedactedHighlighted(line, colors.inkSecondary, colors.signalAmber)
                            }
                        }
                    }
                    Text(
                        text = annotated,
                        style = AgyntTextStyles.monoCode,
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.text.AnnotatedString.Builder.appendRedactedHighlighted(
    line: String,
    normalColor: androidx.compose.ui.graphics.Color,
    redactedColor: androidx.compose.ui.graphics.Color,
) {
    var cursor = 0
    for (match in REDACTED_TOKEN_REGEX.findAll(line)) {
        if (match.range.first > cursor) {
            withStyle(SpanStyle(color = normalColor)) {
                append(line.substring(cursor, match.range.first))
            }
        }
        withStyle(SpanStyle(color = redactedColor)) {
            append(match.value)
        }
        cursor = match.range.last + 1
    }
    if (cursor < line.length) {
        withStyle(SpanStyle(color = normalColor)) {
            append(line.substring(cursor))
        }
    }
}

@Composable
fun SystemDoctorSheet(
    report: DoctorReport?,
    isRunning: Boolean,
    logLines: List<String>,
    onRunDoctor: () -> Unit,
    onBuildRedactedBundle: () -> String,
    onPruneBackups: (() -> Unit)? = null,
    onSignOut: (() -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var reportCopied by remember { mutableStateOf(false) }

    LaunchedEffect(reportCopied) {
        if (reportCopied) {
            delay(1500)
            reportCopied = false
        }
    }

    val subtitle = when {
        isRunning -> "Running diagnostics · Verifying runtime..."
        report != null -> "All checks completed · Tokens and keys redacted"
        else -> "Run checks to verify runtime health · Tokens redacted"
    }
    val debouncedSubtitle = rememberDebouncedStatusAnnouncement(
        rawStatus = if (isRunning || report != null) subtitle else "",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "System Doctor",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                    modifier = if (isRunning || report != null) {
                        Modifier.statusLiveRegion(announcement = debouncedSubtitle)
                    } else {
                        Modifier
                    },
                )
            }
            OutlinedButton(
                onClick = onRunDoctor,
                enabled = !isRunning,
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.signalSkyDim,
                    contentColor = colors.signalSky,
                    disabledContainerColor = colors.signalSkyDim.copy(alpha = 0.5f),
                    disabledContentColor = colors.signalSky.copy(alpha = 0.6f),
                ),
                border = BorderStroke(1.dp, colors.signalSky.copy(alpha = 0.35f)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.signalSky,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (report == null) "Run" else "Re-run",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        // Health Checks Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumRaised)
                .border(1.dp, colors.hairline, AgyntShapes.compactRow),
        ) {
            val checks = report?.checks.orEmpty()
            if (checks.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isRunning) {
                        val checkingAnnouncement = rememberDebouncedStatusAnnouncement(
                            rawStatus = "Checking rootfs, auth, MCP server, storage, and prompt size...",
                        )
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                        Text(
                            text = "Checking rootfs, auth, MCP server, storage, and prompt size...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.statusLiveRegion(announcement = checkingAnnouncement),
                        )
                    } else {
                        Text(
                            text = "Tap Run to inspect rootfs, agy auth, MCP server, storage, and prompt size.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
            } else {
                checks.forEachIndexed { idx, check ->
                    DoctorCheckRow(check = check)
                    if (idx < checks.lastIndex) {
                        HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                    }
                }
            }
        }

        // Primary Export Action Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = {
                    shareRedactedDiagnostics(
                        context = context,
                        subject = "Agynt System Doctor Report",
                        text = onBuildRedactedBundle(),
                    )
                },
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share redacted", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = {
                    copyDiagnosticsText(context, "Agynt System Doctor Report", onBuildRedactedBundle())
                    reportCopied = true
                },
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.stratumRaised,
                    contentColor = colors.inkPrimary,
                ),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (reportCopied) colors.signalEmerald else colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (reportCopied) "Copied" else "Copy report",
                    color = if (reportCopied) colors.signalEmerald else colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.copyFeedbackLiveRegion(
                        copied = reportCopied,
                        copiedAnnouncement = "Copied report",
                    ),
                )
            }
        }

        // Redacted Monospace Log Box
        RedactedLogBox(
            title = "ACP stderr & bootstrap log (redacted)",
            logLines = logLines.takeLast(24),
            emptyMessage = "No diagnostic logs yet.",
            showLineNumbers = true,
        )

        if (extraContent != null) {
            extraContent()
        }

        // Footer Utility Row
        if (onPruneBackups != null || onSignOut != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (onPruneBackups != null) {
                    OutlinedButton(
                        onClick = onPruneBackups,
                        shape = AgyntShapes.pill,
                        border = BorderStroke(1.dp, colors.hairline),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            Icons.Rounded.CleaningServices,
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Prune backups", color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (onSignOut != null) {
                    OutlinedButton(
                        onClick = onSignOut,
                        shape = AgyntShapes.pill,
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.signalCrimsonDim,
                            contentColor = colors.signalCrimson,
                        ),
                        border = BorderStroke(1.dp, colors.signalCrimson.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            tint = colors.signalCrimson,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Sign out", color = colors.signalCrimson, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun DoctorCheckRow(check: DoctorCheckResult) {
    val colors = AgyntTheme.colors
    val (icon, iconTint, summaryColor) = when (check.status) {
        DoctorCheckStatus.PASS -> Triple(
            Icons.Rounded.CheckCircle,
            colors.signalEmerald,
            if (check.id == us.snakepit.agynt.runtime.SystemDoctor.CHECK_ID_AUTH) colors.signalEmerald else colors.inkSecondary,
        )
        DoctorCheckStatus.WARN -> Triple(
            Icons.Rounded.Warning,
            colors.signalAmber,
            colors.signalAmber,
        )
        DoctorCheckStatus.FAIL -> Triple(
            Icons.Rounded.ErrorOutline,
            colors.signalCrimson,
            colors.signalCrimson,
        )
        DoctorCheckStatus.SKIPPED -> Triple(
            Icons.Rounded.RemoveCircleOutline,
            colors.inkMuted,
            colors.inkMuted,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = check.status.name,
                tint = iconTint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = check.title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = check.summary,
                style = AgyntTextStyles.monoMicro,
                color = summaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!check.detail.isNullOrBlank() && check.status != DoctorCheckStatus.PASS) {
            Text(
                text = check.detail,
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
                modifier = Modifier.padding(start = 26.dp),
            )
        }
    }
}
