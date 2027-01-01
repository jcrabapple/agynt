package us.snakepit.agynt.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.memory.CompiledMemoryBrief
import us.snakepit.agynt.memory.DraftSkillCandidate
import us.snakepit.agynt.memory.MemoryBriefFileSummary
import us.snakepit.agynt.memory.MemoryConsolidationMerge
import us.snakepit.agynt.memory.MemoryConsolidationProposal
import us.snakepit.agynt.memory.MemoryConsolidationPrune
import us.snakepit.agynt.memory.PendingMemoryFact
import us.snakepit.agynt.memory.SessionDistillationEngine
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.util.Locale

private fun formatBudgetKb(chars: Int): String {
    val kb = chars / 1024.0
    return if (kb < 0.1 && chars > 0) "0.1 KB" else String.format(Locale.US, "%.1f KB", kb)
}

/**
 * Compact toggleable memory context bar docked above the Project Mode composer.
 * Lists attached memory files and opens the Memory Context bottom sheet on tap.
 */
@Composable
fun ProjectMemoryContextChipBar(
    enabled: Boolean,
    selectedFiles: Set<String>,
    brief: CompiledMemoryBrief,
    isDistilling: Boolean,
    onOpenSheet: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val colors = AgyntTheme.colors
    val summaryLabel = remember(enabled, selectedFiles, brief.includedFiles, brief.charCount) {
        if (!enabled) {
            "Memory sharing off"
        } else {
            val names = brief.includedFiles.ifEmpty { selectedFiles.toList() }
            if (names.isEmpty()) {
                "Memory · No files selected"
            } else {
                val previewNames = names.take(2).joinToString(", ")
                val extra = if (names.size > 2) " +${names.size - 2}" else ""
                "$previewNames$extra · ${formatBudgetKb(brief.charCount)}"
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(if (enabled) colors.stratumBase else colors.stratumWell)
            .border(
                width = 1.dp,
                color = if (enabled) colors.signalSky.copy(alpha = 0.35f) else colors.hairline,
                shape = AgyntShapes.pill,
            )
            .clickable(onClick = onOpenSheet)
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = if (enabled) colors.signalSky else colors.inkMuted,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = summaryLabel,
            style = AgyntTextStyles.monoMicro,
            color = if (enabled) colors.inkPrimary else colors.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (isDistilling) {
            val savingAnnouncement = rememberDebouncedStatusAnnouncement(
                rawStatus = "Saving session memory…",
            )
            Text(
                text = "Saving…",
                style = MaterialTheme.typography.labelSmall,
                color = colors.signalSky,
                modifier = Modifier.statusLiveRegion(announcement = savingAnnouncement),
            )
        }
        TextButton(
            onClick = { onToggleEnabled(!enabled) },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 40.dp),
        ) {
            Text(
                text = if (enabled) "On" else "Off",
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) colors.signalSky else colors.inkMuted,
            )
        }
    }
}

/**
 * Memory Context half-sheet adapting the approved Obsidian dark mockup:
 * - Master toggle switch + character budget subtitle ("Attached on first turn · X.X KB of 4 KB budget")
 * - Selectable file rows for USER.md, MEMORY.md, and notes/ with inline redacted preview
 * - Full-width tonal distillation action row ("Distill session to daily/YYYY-MM-DD.md" + "Save Now")
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProjectMemoryContextSheet(
    memoryEnabled: Boolean,
    availableFiles: List<MemoryBriefFileSummary>,
    selectedFiles: Set<String>,
    brief: CompiledMemoryBrief,
    autoDistillEnabled: Boolean,
    isDistilling: Boolean,
    hasMessagesToDistill: Boolean,
    onSetMemoryEnabled: (Boolean) -> Unit,
    onToggleFile: (String) -> Unit,
    onReadPreview: suspend (String) -> String,
    onDistillNow: () -> Unit,
    onSetAutoDistill: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val todayDate = remember { SessionDistillationEngine.todayDateStr() }
    val budgetKb = remember(brief.maxChars) {
        val kb = brief.maxChars / 1024
        if (kb >= 1) "$kb KB" else "${brief.maxChars} B"
    }
    var previewPath by remember { mutableStateOf<String?>(null) }
    var previewContent by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(previewPath) {
        val target = previewPath
        previewContent = if (target != null) {
            onReadPreview(target)
        } else {
            null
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Sheet Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Memory Context",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = if (memoryEnabled) {
                            val truncatedNote = if (brief.wasTruncated) " · trimmed" else ""
                            "Attached on first turn · ${formatBudgetKb(brief.charCount)} of $budgetKb budget$truncatedNote"
                        } else {
                            "Disabled for this session · raw prompt only"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = memoryEnabled,
                    onCheckedChange = onSetMemoryEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalSky,
                        uncheckedThumbColor = colors.inkMuted,
                        uncheckedTrackColor = colors.stratumElevated,
                    ),
                )
            }

            // Selectable File Rows (core + notes, then Recent Daily Logs group)
            val coreAndNoteFiles = remember(availableFiles) {
                availableFiles.filterNot { it.relativePath.startsWith("daily/") }
            }
            val recentDailyFiles = remember(availableFiles) {
                availableFiles.filter { it.relativePath.startsWith("daily/") }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                coreAndNoteFiles.forEach { file ->
                    MemoryBriefSelectableRow(
                        file = file,
                        memoryEnabled = memoryEnabled,
                        checked = file.relativePath in selectedFiles,
                        isPreviewOpen = previewPath == file.relativePath,
                        previewContent = previewContent,
                        onToggleFile = onToggleFile,
                        onTogglePreview = {
                            previewPath = if (previewPath == file.relativePath) null else file.relativePath
                        },
                    )
                }

                if (recentDailyFiles.isNotEmpty()) {
                    Text(
                        text = "Recent Daily Logs",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkMuted,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
                    )
                    recentDailyFiles.forEach { file ->
                        MemoryBriefSelectableRow(
                            file = file,
                            memoryEnabled = memoryEnabled,
                            checked = file.relativePath in selectedFiles,
                            isPreviewOpen = previewPath == file.relativePath,
                            previewContent = previewContent,
                            onToggleFile = onToggleFile,
                            onTogglePreview = {
                                previewPath = if (previewPath == file.relativePath) null else file.relativePath
                            },
                        )
                    }
                }
            }

            // Full-width Tonal Action Row: Distill session to daily/YYYY-MM-DD.md + Save Now
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = buildAnnotatedString {
                        append("Distill session to ")
                        withStyle(
                            SpanStyle(
                                color = colors.signalSky,
                                fontFamily = AgyntTextStyles.monoMicro.fontFamily,
                            ),
                        ) {
                            append("daily/$todayDate.md")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onDistillNow,
                    enabled = hasMessagesToDistill && !isDistilling,
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    if (isDistilling) {
                        LoadingIndicator(
                            modifier = Modifier.size(18.dp),
                            color = colors.inkInverse,
                        )
                    } else {
                        Text("Save Now", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Optional Auto-Distill toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-distill completed sessions",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Automatically append daily log entries after Assistant, Project, and Routine turns.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = autoDistillEnabled,
                    onCheckedChange = onSetAutoDistill,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalSky,
                    ),
                )
            }
        }
    }
}

/**
 * Docked inline review card for durable facts suggested for `MEMORY.md` after session distillation.
 * Users can edit, approve (appends to `MEMORY.md`), or decline (leaves `MEMORY.md` unchanged).
 */
@Composable
fun SuggestedMemoryReviewCard(
    facts: List<PendingMemoryFact>,
    onApprove: (factId: String, editedText: String) -> Unit,
    onDismiss: (factId: String) -> Unit,
    onDismissAll: () -> Unit,
) {
    val first = facts.firstOrNull() ?: return
    val colors = AgyntTheme.colors
    var draftText by remember(first.id) { mutableStateOf(first.text) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.signalAmber.copy(alpha = 0.55f), AgyntShapes.cardExpressive)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = colors.signalAmber,
                modifier = Modifier.size(18.dp),
            )
            val headerTitle = if (facts.size > 1) {
                "Suggested for MEMORY.md (1 of ${facts.size})"
            } else {
                "Suggested for MEMORY.md"
            }
            AccessibleGateAnnouncement(
                announcement = "$headerTitle. Review or edit before saving to personal memory",
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "Review or edit before saving to personal memory",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
            if (facts.size > 1) {
                IconButton(
                    onClick = onDismissAll,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss all suggestions",
                        tint = colors.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        OutlinedTextField(
            value = draftText,
            onValueChange = { draftText = it },
            label = { Text("Fact to append") },
            singleLine = false,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onDismiss(first.id) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text("Decline", color = colors.inkSecondary)
            }
            Button(
                onClick = { onApprove(first.id, draftText) },
                enabled = draftText.isNotBlank(),
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Approve & Save")
            }
        }
    }
}

@Composable
private fun MemoryBriefSelectableRow(
    file: MemoryBriefFileSummary,
    memoryEnabled: Boolean,
    checked: Boolean,
    isPreviewOpen: Boolean,
    previewContent: String?,
    onToggleFile: (String) -> Unit,
    onTogglePreview: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isPreviewOpen) colors.stratumRaised else colors.stratumBase,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(enabled = memoryEnabled) { onToggleFile(file.relativePath) }
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val boxBorder = when {
                !memoryEnabled -> colors.hairline
                checked -> colors.signalSky
                else -> colors.inkMuted
            }
            val boxBg = when {
                !memoryEnabled -> colors.stratumWell
                checked -> colors.signalSky
                else -> colors.stratumBase
            }
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(boxBg)
                    .border(1.5.dp, boxBorder, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (memoryEnabled) colors.inkInverse else colors.inkMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.displayName,
                    style = AgyntTextStyles.monoCode,
                    color = if (memoryEnabled) colors.inkPrimary else colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = file.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onTogglePreview,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isPreviewOpen) Icons.Rounded.ExpandLess else Icons.Rounded.Visibility,
                    contentDescription = "Preview ${file.displayName}",
                    tint = if (isPreviewOpen) colors.signalSky else colors.inkMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        AnimatedVisibility(visible = isPreviewOpen) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                val previewStatus = if (previewContent == null) {
                    "Loading preview…"
                } else {
                    "Preview loaded for ${file.displayName}"
                }
                val debouncedPreviewStatus = rememberDebouncedStatusAnnouncement(
                    rawStatus = previewStatus,
                )
                Text(
                    text = previewContent?.ifBlank { "(Empty file)" } ?: "Loading preview…",
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.statusLiveRegion(announcement = debouncedPreviewStatus),
                )
            }
        }
    }
}

/**
 * Review-first Memory Consolidation modal bottom sheet adapting the approved Stitch Obsidian design:
 * - Selectable `MEMORY.md` merge-duplicate and prune-stale cards
 * - Amber-bordered `skills/<slug>/SKILL.md` draft candidate cards
 * - Sticky Dismiss and Approve Selected (N) pill buttons
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryConsolidationReviewSheet(
    proposal: MemoryConsolidationProposal,
    onDismiss: () -> Unit,
    onApproveSelected: (
        approvedMergeIds: Set<String>,
        approvedPruneIds: Set<String>,
        approvedSkillIds: Set<String>,
    ) -> Unit,
) {
    val colors = AgyntTheme.colors
    var selectedMergeIds by remember(proposal) {
        mutableStateOf(proposal.merges.map { it.id }.toSet())
    }
    var selectedPruneIds by remember(proposal) {
        mutableStateOf(proposal.prunes.map { it.id }.toSet())
    }
    var selectedSkillIds by remember(proposal) {
        mutableStateOf(proposal.skillDrafts.map { it.id }.toSet())
    }
    val selectedTotal = selectedMergeIds.size + selectedPruneIds.size + selectedSkillIds.size

    val subtitle = remember(proposal) {
        val dailyCount = proposal.sourceDailyFiles.size
        val dailyPart = "From $dailyCount daily ${if (dailyCount == 1) "log" else "logs"}"
        val parts = buildList {
            if (proposal.merges.isNotEmpty()) {
                add("${proposal.merges.size} ${if (proposal.merges.size == 1) "merge" else "merges"}")
            }
            if (proposal.prunes.isNotEmpty()) {
                add("${proposal.prunes.size} ${if (proposal.prunes.size == 1) "prune" else "prunes"}")
            }
            if (proposal.skillDrafts.isNotEmpty()) {
                add("${proposal.skillDrafts.size} ${if (proposal.skillDrafts.size == 1) "skill draft" else "skill drafts"}")
            }
        }
        if (parts.isEmpty()) "$dailyPart · No updates needed" else "$dailyPart · ${parts.joinToString(", ")}"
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
                .navigationBarsPadding(),
        ) {
            // Sheet Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Memory Review",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Memory Review",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Scrollable Proposal List
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (proposal.isEmpty) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.stratumRaised)
                            .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
                            .padding(16.dp),
                    ) {
                        Text(
                            text = "Your memory looks clean — no duplicate facts, stale entries, or repeated workflows were found.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                } else {
                    if (proposal.merges.isNotEmpty() || proposal.prunes.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "MEMORY.md updates",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                            proposal.merges.forEach { merge ->
                                val checked = merge.id in selectedMergeIds
                                ConsolidationMergeCard(
                                    merge = merge,
                                    checked = checked,
                                    onToggle = {
                                        selectedMergeIds = if (checked) {
                                            selectedMergeIds - merge.id
                                        } else {
                                            selectedMergeIds + merge.id
                                        }
                                    },
                                )
                            }
                            proposal.prunes.forEach { prune ->
                                val checked = prune.id in selectedPruneIds
                                ConsolidationPruneCard(
                                    prune = prune,
                                    checked = checked,
                                    onToggle = {
                                        selectedPruneIds = if (checked) {
                                            selectedPruneIds - prune.id
                                        } else {
                                            selectedPruneIds + prune.id
                                        }
                                    },
                                )
                            }
                        }
                    }

                    if (proposal.skillDrafts.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = if (proposal.skillDrafts.size == 1) "Draft skill candidate" else "Draft skill candidates",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                            proposal.skillDrafts.forEach { draft ->
                                val checked = draft.id in selectedSkillIds
                                ConsolidationSkillDraftCard(
                                    draft = draft,
                                    checked = checked,
                                    onToggle = {
                                        selectedSkillIds = if (checked) {
                                            selectedSkillIds - draft.id
                                        } else {
                                            selectedSkillIds + draft.id
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Sticky Bottom Action Row
            HorizontalDivider(color = colors.hairline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumBase)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp),
                ) {
                    Text("Dismiss", color = colors.inkPrimary)
                }
                Button(
                    onClick = {
                        onApproveSelected(selectedMergeIds, selectedPruneIds, selectedSkillIds)
                    },
                    enabled = selectedTotal > 0,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1.4f)
                        .heightIn(min = 46.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text(
                        text = "Approve Selected ($selectedTotal)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsolidationCheckbox(checked: Boolean) {
    val colors = AgyntTheme.colors
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (checked) colors.signalSky else colors.stratumBase)
            .border(
                width = 1.5.dp,
                color = if (checked) colors.signalSky else colors.inkMuted,
                shape = RoundedCornerShape(6.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = colors.inkInverse,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun ConsolidationMergeCard(
    merge: MemoryConsolidationMerge,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Merge duplicate",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.signalSky,
                )
                Text(
                    text = "MEMORY.md · ${merge.section}",
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.signalEmerald),
                )
                Text(
                    text = merge.mergedBullet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = merge.rationale,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }
        ConsolidationCheckbox(checked = checked)
    }
}

@Composable
private fun ConsolidationPruneCard(
    prune: MemoryConsolidationPrune,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Prune stale",
                style = MaterialTheme.typography.labelMedium,
                color = colors.signalCrimson,
            )
            Text(
                text = prune.targetBullet,
                style = AgyntTextStyles.monoCode.copy(textDecoration = TextDecoration.LineThrough),
                color = colors.inkSecondary,
            )
            if (prune.rationale.isNotBlank()) {
                Text(
                    text = prune.rationale,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }
        }
        ConsolidationCheckbox(checked = checked)
    }
}

@Composable
private fun ConsolidationSkillDraftCard(
    draft: DraftSkillCandidate,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.stratumRaised)
            .border(1.dp, colors.signalAmber.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = colors.signalAmber,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "skills/${draft.slug}/SKILL.md",
                style = AgyntTextStyles.monoCode,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = draft.rationale,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text(
                    text = draft.instructionsPreview,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ConsolidationCheckbox(checked = checked)
    }
}
