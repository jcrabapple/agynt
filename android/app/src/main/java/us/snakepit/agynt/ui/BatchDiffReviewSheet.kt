package us.snakepit.agynt.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.OrchestrationBatchRecord
import us.snakepit.agynt.data.OrchestrationBatchTaskRecord
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity

@Immutable
data class BatchHostDiffState(
    val childConversationId: String,
    val hostId: String?,
    val hostLabel: String,
    val workspacePath: String,
    val isCloud: Boolean,
    val stageIndex: Int = 1,
    val status: String = OrchestrationBatchTaskRecord.STATUS_COMPLETED,
    val outcomeSummary: String? = null,
    val changedFiles: List<String> = emptyList(),
    val diffState: DiffUiState = DiffUiState(),
    val rawDiff: String = "",
    val busyFilePath: String? = null,
) {
    val fileCount: Int
        get() = diffState.parsed.workspace.totalFiles
}

@Immutable
data class BatchDiffReviewUiState(
    val batchId: String,
    val isLoading: Boolean = false,
    val hosts: List<BatchHostDiffState> = emptyList(),
    val isSendingReview: Boolean = false,
) {
    val totalFileCount: Int
        get() = hosts.sumOf { it.fileCount }
}

private data class PendingBatchRevert(
    val childConversationId: String,
    val hostId: String,
    val hostLabel: String,
    val workspacePath: String,
    val relativePath: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchDiffReviewSheet(
    state: BatchDiffReviewUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onStageFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onUnstageFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onRevertFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onSendReview: (List<DiffReviewComment>) -> Unit,
    onChainNextStage: () -> Unit,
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
        BatchDiffReviewContent(
            state = state,
            onDismiss = onDismiss,
            onRefresh = onRefresh,
            onStageFile = onStageFile,
            onUnstageFile = onUnstageFile,
            onRevertFile = onRevertFile,
            onSendReview = onSendReview,
            onChainNextStage = onChainNextStage,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
        )
    }
}

@Composable
internal fun BatchDiffReviewContent(
    state: BatchDiffReviewUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onStageFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onUnstageFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onRevertFile: (childConversationId: String, hostId: String, workspacePath: String, relativePath: String) -> Unit,
    onSendReview: (List<DiffReviewComment>) -> Unit,
    onChainNextStage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    var selectedHostConvId by remember(state.batchId) { mutableStateOf<String?>(null) }
    var activeCommentTarget by remember(state.batchId) { mutableStateOf<DiffCommentTarget?>(null) }
    var commentDraftText by remember(state.batchId) { mutableStateOf("") }
    val reviewQueue = remember(state.batchId) { mutableStateListOf<DiffReviewComment>() }
    var commentCounter by remember(state.batchId) { mutableIntStateOf(0) }
    var pendingRevert by remember(state.batchId) { mutableStateOf<PendingBatchRevert?>(null) }

    val visibleHosts = remember(state.hosts, selectedHostConvId) {
        if (selectedHostConvId == null) {
            state.hosts
        } else {
            state.hosts.filter { it.childConversationId == selectedHostConvId }
        }
    }
    val targetedHostCount = remember(reviewQueue.size, reviewQueue.toList()) {
        reviewQueue.mapNotNull { it.childConversationId?.takeIf(String::isNotBlank) }.distinct().size
    }
    val hostWord = if (state.hosts.size == 1) "host" else "hosts"

    Column(modifier = modifier) {
        // Header: "Batch Diff Review · N hosts" + Refresh (48dp) + Close (48dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Batch Diff Review · ${state.hosts.size} $hostWord",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefresh,
                    enabled = !state.isLoading,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh batch diffs",
                        tint = if (state.isLoading) colors.inkMuted else colors.inkSecondary,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close batch diff review",
                        tint = colors.inkSecondary,
                    )
                }
            }
        }

        // Horizontal scrollable host filter chips (>= 48dp touch targets)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BatchHostFilterChip(
                label = "All hosts (${state.totalFileCount})",
                selected = selectedHostConvId == null,
                isCloud = null,
                onClick = { selectedHostConvId = null },
            )
            state.hosts.forEach { host ->
                BatchHostFilterChip(
                    label = "${host.hostLabel} (${host.fileCount})",
                    selected = selectedHostConvId == host.childConversationId,
                    isCloud = host.isCloud,
                    onClick = { selectedHostConvId = host.childConversationId },
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (state.isLoading && state.hosts.isEmpty()) {
                item(key = "batch_diff_loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                        Text(
                            text = "Fetching diffs across batch hosts…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }

            items(
                items = visibleHosts,
                key = { it.childConversationId },
            ) { host ->
                val hostComments = reviewQueue.filter { it.childConversationId == host.childConversationId }
                BatchHostDiffCard(
                    host = host,
                    comments = hostComments,
                    activeCommentTarget = activeCommentTarget?.takeIf {
                        it.childConversationId == host.childConversationId
                    },
                    commentDraftText = commentDraftText,
                    onCommentDraftChange = { commentDraftText = it },
                    onSelectCommentTarget = { target ->
                        activeCommentTarget = target
                    },
                    onCancelComment = {
                        activeCommentTarget = null
                        commentDraftText = ""
                    },
                    onAddComment = { target ->
                        val note = commentDraftText.trim()
                        if (note.isNotEmpty()) {
                            commentCounter++
                            reviewQueue.add(
                                DiffReviewComment(
                                    id = "brc_$commentCounter",
                                    filePath = target.filePath,
                                    startLine = target.startLine,
                                    endLine = target.endLine,
                                    note = note,
                                    hostId = host.hostId,
                                    hostLabel = host.hostLabel,
                                    workspacePath = host.workspacePath,
                                    childConversationId = host.childConversationId,
                                ),
                            )
                            commentDraftText = ""
                            activeCommentTarget = null
                        }
                    },
                    onRemoveComment = { comment -> reviewQueue.remove(comment) },
                    onStageFile = { path ->
                        val hid = host.hostId ?: return@BatchHostDiffCard
                        onStageFile(host.childConversationId, hid, host.workspacePath, path)
                    },
                    onUnstageFile = { path ->
                        val hid = host.hostId ?: return@BatchHostDiffCard
                        onUnstageFile(host.childConversationId, hid, host.workspacePath, path)
                    },
                    onRequestRevert = { path ->
                        val hid = host.hostId ?: return@BatchHostDiffCard
                        pendingRevert = PendingBatchRevert(
                            childConversationId = host.childConversationId,
                            hostId = hid,
                            hostLabel = host.hostLabel,
                            workspacePath = host.workspacePath,
                            relativePath = path,
                        )
                    },
                )
            }
        }

        // Sticky Bottom Action Bar
        HorizontalDivider(color = colors.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumBase)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onChainNextStage,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                border = BorderStroke(1.dp, colors.hairline),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.stratumElevated,
                    contentColor = colors.inkPrimary,
                ),
            ) {
                Text(
                    text = "Chain next stage",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val sendLabel = when {
                state.isSendingReview -> "Sending…"
                targetedHostCount > 0 -> {
                    val w = if (targetedHostCount == 1) "host" else "hosts"
                    "Send review · $targetedHostCount $w"
                }
                else -> "Send review"
            }
            Button(
                onClick = {
                    val snapshot = reviewQueue.toList()
                    if (snapshot.isNotEmpty()) {
                        onSendReview(snapshot)
                        reviewQueue.clear()
                    }
                },
                enabled = reviewQueue.isNotEmpty() && !state.isSendingReview,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                    disabledContainerColor = colors.stratumElevated,
                    disabledContentColor = colors.inkMuted,
                ),
            ) {
                Text(
                    text = sendLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    pendingRevert?.let { req ->
        AlertDialog(
            onDismissRequest = { pendingRevert = null },
            containerColor = colors.stratumRaised,
            titleContentColor = colors.inkPrimary,
            textContentColor = colors.inkSecondary,
            title = { Text("Revert file on ${req.hostLabel}?") },
            text = {
                Text("Discard local changes to ${req.relativePath} in ${req.workspacePath}? This cannot be undone.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRevert = null
                        onRevertFile(req.childConversationId, req.hostId, req.workspacePath, req.relativePath)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalCrimson,
                        contentColor = colors.inkInverse,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Revert")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRevert = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun BatchHostFilterChip(
    label: String,
    selected: Boolean,
    isCloud: Boolean?,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val containerColor = if (selected) colors.signalSkyDim else colors.stratumElevated
    val borderColor = if (selected) colors.signalSky.copy(alpha = 0.5f) else colors.hairline
    val contentColor = if (selected) colors.signalSky else colors.inkSecondary

    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(containerColor)
            .border(1.dp, borderColor, AgyntShapes.pill)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isCloud != null) {
            Icon(
                imageVector = if (isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.Terminal,
                contentDescription = null,
                tint = if (isCloud) colors.signalViolet else colors.signalEmerald,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BatchHostDiffCard(
    host: BatchHostDiffState,
    comments: List<DiffReviewComment>,
    activeCommentTarget: DiffCommentTarget?,
    commentDraftText: String,
    onCommentDraftChange: (String) -> Unit,
    onSelectCommentTarget: (DiffCommentTarget) -> Unit,
    onCancelComment: () -> Unit,
    onAddComment: (DiffCommentTarget) -> Unit,
    onRemoveComment: (DiffReviewComment) -> Unit,
    onStageFile: (String) -> Unit,
    onUnstageFile: (String) -> Unit,
    onRequestRevert: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val accentColor = if (host.isCloud) colors.signalViolet else colors.signalEmerald
    val allBlocks = host.diffState.parsed.workspace.allBlocks

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Host Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (host.isCloud) Icons.Rounded.CloudQueue else Icons.Rounded.Terminal,
                    contentDescription = if (host.isCloud) "Cloud Agent" else "SSH Host",
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = host.hostLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (host.stageIndex > 1) {
                    Box(
                        modifier = Modifier
                            .clip(AgyntShapes.pill)
                            .background(colors.signalVioletDim)
                            .border(1.dp, colors.signalViolet.copy(alpha = 0.45f), AgyntShapes.pill)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "Stage ${host.stageIndex}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalViolet,
                            maxLines = 1,
                        )
                    }
                }
            }
            Text(
                text = if (host.isCloud) "Cloud Agent" else "SSH",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
            )
        }

        if (host.diffState.isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = accentColor,
                )
                Text(
                    text = "Fetching diff…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }

        if (!host.diffState.errorMessage.isNullOrBlank()) {
            AccessibleStatusBanner(
                severity = NoticeSeverity.ERROR,
                containerColor = colors.signalCrimsonDim,
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = "${host.hostLabel}: ${host.diffState.errorMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.signalCrimson,
                )
            }
        }

        if (!host.diffState.isLoading && allBlocks.isEmpty() && host.diffState.errorMessage.isNullOrBlank()) {
            Text(
                text = if (host.isCloud) {
                    "No unified diff blocks found in this Cloud Agent timeline yet."
                } else {
                    "Working tree is clean."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        allBlocks.forEach { block ->
            val fileComments = comments.filter { it.filePath == block.filePath }
            val isActiveTarget = activeCommentTarget != null &&
                activeCommentTarget.filePath == block.filePath &&
                activeCommentTarget.section == block.section
            val isBusy = host.busyFilePath == block.filePath
            val canRunGit = !host.isCloud && !host.hostId.isNullOrBlank()

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // File Path + Diff Stats
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = block.filePath,
                        style = AgyntTextStyles.monoCode,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (block.added > 0) {
                        Text(
                            text = "+${block.added}",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalEmerald,
                        )
                    }
                    if (block.removed > 0) {
                        Text(
                            text = "-${block.removed}",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalCrimson,
                        )
                    }
                }

                // Per-file Git action pills (SSH only, >= 48dp touch targets)
                if (canRunGit) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val isStaged = block.section == DiffSection.STAGED
                        OutlinedButton(
                            onClick = {
                                if (isStaged) onUnstageFile(block.filePath) else onStageFile(block.filePath)
                            },
                            enabled = !isBusy,
                            shape = AgyntShapes.pill,
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isStaged) colors.signalEmerald.copy(alpha = 0.5f) else colors.hairline,
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isStaged) colors.signalEmeraldDim else colors.stratumElevated,
                                contentColor = if (isStaged) colors.signalEmerald else colors.inkPrimary,
                            ),
                        ) {
                            Text(
                                text = when {
                                    isBusy -> "Working…"
                                    isStaged -> "Unstage"
                                    else -> "Stage"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        if (block.section != DiffSection.UNTRACKED) {
                            OutlinedButton(
                                onClick = { onRequestRevert(block.filePath) },
                                enabled = !isBusy,
                                shape = AgyntShapes.pill,
                                modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                border = BorderStroke(1.dp, colors.hairline),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = colors.stratumElevated,
                                    contentColor = colors.inkSecondary,
                                ),
                            ) {
                                Text(
                                    text = "Revert",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }

                // Recessed Dark Monospace Unified Diff Hunk
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumWell)
                        .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                ) {
                    if (block.isBinary) {
                        Text(
                            text = "Binary file preview omitted.",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else if (block.lines.isEmpty()) {
                        Text(
                            text = "No textual diff hunks available.",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(vertical = 6.dp),
                        ) {
                            block.lines.take(80).forEach { entry ->
                                val lineNum = entry.newLineNumber ?: entry.oldLineNumber
                                val bg = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmeraldDim.copy(alpha = 0.55f)
                                    DiffLineType.REMOVED -> colors.signalCrimsonDim.copy(alpha = 0.55f)
                                    DiffLineType.HUNK -> colors.signalSkyDim.copy(alpha = 0.35f)
                                    DiffLineType.CONTEXT -> colors.stratumWell
                                }
                                val fg = when (entry.type) {
                                    DiffLineType.ADDED -> colors.signalEmerald
                                    DiffLineType.REMOVED -> colors.signalCrimson
                                    DiffLineType.HUNK -> colors.signalSky
                                    DiffLineType.CONTEXT -> colors.inkSecondary
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(bg)
                                        .clickable(role = Role.Button) {
                                            onSelectCommentTarget(
                                                DiffCommentTarget(
                                                    section = block.section,
                                                    filePath = block.filePath,
                                                    startLine = lineNum,
                                                    endLine = lineNum,
                                                    hostId = host.hostId,
                                                    hostLabel = host.hostLabel,
                                                    workspacePath = host.workspacePath,
                                                    childConversationId = host.childConversationId,
                                                ),
                                            )
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = lineNum?.toString().orEmpty(),
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.inkMuted,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(28.dp),
                                    )
                                    Text(
                                        text = entry.text,
                                        style = AgyntTextStyles.monoMicro,
                                        color = fg,
                                    )
                                }
                            }
                        }
                    }

                    // Anchored inline review comments for this file (matching approved mockup)
                    fileComments.forEach { comment ->
                        HorizontalDivider(color = colors.hairline)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.stratumElevated.copy(alpha = 0.75f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val linePrefix = comment.startLine?.let { "Line $it · " }.orEmpty()
                                Text(
                                    text = "${linePrefix}Review note",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkSecondary,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(AgyntShapes.pill)
                                            .background(
                                                if (host.isCloud) colors.signalVioletDim else colors.signalEmeraldDim,
                                            )
                                            .border(
                                                1.dp,
                                                accentColor.copy(alpha = 0.4f),
                                                AgyntShapes.pill,
                                            )
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            text = "Routes to ${host.hostLabel}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accentColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveComment(comment) },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Remove review note",
                                            tint = colors.inkMuted,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = comment.note,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                            )
                        }
                    }

                    if (isActiveTarget) {
                        HorizontalDivider(color = colors.hairline)
                        InlineReviewCommentCard(
                            target = activeCommentTarget,
                            text = commentDraftText,
                            onTextChange = onCommentDraftChange,
                            onCancel = onCancelComment,
                            onAddToReview = { onAddComment(activeCommentTarget) },
                        )
                    }
                }
            }
        }
    }
}

data class Stage2TargetChoice(
    val key: String,
    val label: String,
    val subtitle: String,
    val isCloud: Boolean,
    val hostId: String?,
    val projectId: String?,
    val workspacePath: String?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChainNextStageSheet(
    batchId: String,
    batchRecord: OrchestrationBatchRecord?,
    remoteHosts: List<RemoteHostRecord>,
    pinnedProjects: List<PinnedProjectRecord>,
    onDismiss: () -> Unit,
    onLaunchStage2: (
        batchId: String,
        selectedSourceConversationIds: Set<String>,
        targetHostId: String?,
        targetProjectId: String?,
        targetWorkspacePath: String?,
        instruction: String,
    ) -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    val stage1Tasks = remember(batchRecord) {
        batchRecord?.tasks?.filter { it.stageIndex == 1 }.orEmpty()
    }
    val selectedSources = remember(batchId, stage1Tasks) {
        mutableStateListOf<String>().apply {
            addAll(
                stage1Tasks
                    .filter { it.status == OrchestrationBatchTaskRecord.STATUS_COMPLETED }
                    .ifEmpty { stage1Tasks }
                    .map { it.childConversationId },
            )
        }
    }
    val targetChoices = remember(remoteHosts, pinnedProjects) {
        buildList {
            pinnedProjects.forEach { project ->
                val isCloud = project.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
                add(
                    Stage2TargetChoice(
                        key = "proj:${project.projectId}",
                        label = project.label,
                        subtitle = if (isCloud) "cloud://${project.workspacePath}" else project.workspacePath,
                        isCloud = isCloud,
                        hostId = project.hostId,
                        projectId = project.projectId,
                        workspacePath = project.workspacePath,
                    ),
                )
            }
            remoteHosts.forEach { host ->
                add(
                    Stage2TargetChoice(
                        key = "host:${host.hostId}",
                        label = host.label,
                        subtitle = host.defaultWorkspace,
                        isCloud = false,
                        hostId = host.hostId,
                        projectId = null,
                        workspacePath = host.defaultWorkspace,
                    ),
                )
            }
        }
    }
    var selectedTargetKey by remember(batchId, targetChoices) {
        mutableStateOf(targetChoices.firstOrNull()?.key)
    }
    var instruction by remember(batchId) { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Chain next stage",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Select Stage 1 outputs to carry into a Stage 2 host (Action Guard approval required).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close chain next stage",
                        tint = colors.inkSecondary,
                    )
                }
            }

            // Stage 1 source selection
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Stage 1 context to include",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
                if (stage1Tasks.isEmpty()) {
                    Text(
                        text = "No Stage 1 tasks available in this batch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                } else {
                    stage1Tasks.forEach { task ->
                        val checked = selectedSources.contains(task.childConversationId)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(
                                    1.dp,
                                    if (checked) colors.signalSky.copy(alpha = 0.45f) else colors.hairline,
                                    AgyntShapes.compactRow,
                                )
                                .clickable(role = Role.Checkbox) {
                                    if (checked) {
                                        selectedSources.remove(task.childConversationId)
                                    } else {
                                        selectedSources.add(task.childConversationId)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = colors.signalSky,
                                    uncheckedColor = colors.inkSecondary,
                                    checkmarkColor = colors.inkInverse,
                                ),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = task.hostLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = buildString {
                                    append(task.status)
                                    if (task.changedFiles.isNotEmpty()) {
                                        append(" · ${task.changedFiles.size} file")
                                        if (task.changedFiles.size != 1) append("s")
                                    }
                                    append(" · summary + bounded diff")
                                }
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Target host / project selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Target host for Stage 2",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
                if (targetChoices.isEmpty()) {
                    Text(
                        text = "Configure an SSH host or pin a Cloud project first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.signalAmber,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        targetChoices.forEach { choice ->
                            BatchHostFilterChip(
                                label = choice.label,
                                selected = selectedTargetKey == choice.key,
                                isCloud = choice.isCloud,
                                onClick = { selectedTargetKey = choice.key },
                            )
                        }
                    }
                }
            }

            // Instruction input
            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                label = { Text("Stage 2 instruction") },
                placeholder = {
                    Text(
                        text = "e.g. Update mobile ApiClient to match the new /v2/auth/refresh schema",
                        color = colors.inkMuted,
                    )
                },
                minLines = 2,
                maxLines = 4,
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

            val selectedTarget = targetChoices.firstOrNull { it.key == selectedTargetKey }
            val canLaunch = selectedTarget != null && instruction.isNotBlank() && selectedSources.isNotEmpty()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    border = BorderStroke(1.dp, colors.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumElevated,
                        contentColor = colors.inkPrimary,
                    ),
                ) {
                    Text("Cancel", style = MaterialTheme.typography.labelLarge)
                }
                Button(
                    onClick = {
                        val target = selectedTarget ?: return@Button
                        onDismiss()
                        onLaunchStage2(
                            batchId,
                            selectedSources.toSet(),
                            target.hostId,
                            target.projectId,
                            target.workspacePath,
                            instruction.trim(),
                        )
                    },
                    enabled = canLaunch,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                        disabledContainerColor = colors.stratumElevated,
                        disabledContentColor = colors.inkMuted,
                    ),
                ) {
                    Text("Launch Stage 2", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
