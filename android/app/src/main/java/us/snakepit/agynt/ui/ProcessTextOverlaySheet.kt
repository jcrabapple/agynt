package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.service.InlineProcessTextPhase
import us.snakepit.agynt.service.InlineProcessTextUiState
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.ShareContentCategory
import us.snakepit.agynt.service.SharePromptFormatter
import us.snakepit.agynt.service.ShareQuickPrompt
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity

/**
 * Translucent bottom sheet for Android's `ACTION_PROCESS_TEXT` ("Ask Agynt") selection
 * toolbar entry point. Streams a single-turn local reply inline and supports one-tap
 * replacement for editable host fields, plus Copy, Save note, and Open in Agynt.
 */
@Composable
fun ProcessTextOverlaySheetContent(
    payload: PendingSharePayload,
    uiState: InlineProcessTextUiState,
    pinnedProjects: List<PinnedProjectRecord>,
    showDragHandle: Boolean = true,
    enabled: Boolean = true,
    onSelectPreset: (ShareQuickPrompt) -> Unit,
    onCancelTurn: () -> Unit,
    onRetry: () -> Unit,
    onCopy: (String) -> Unit,
    onSaveNote: (String?) -> Unit,
    onOpenInAgynt: (ShareDestination) -> Unit,
    onReplaceSelection: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val quickPrompts = remember(payload) { SharePromptFormatter.quickPromptsFor(payload) }
    val selectedPresetLabel = uiState.activePresetLabel ?: quickPrompts.firstOrNull()?.label
    val formattedOriginal = remember(payload) { payload.formattedText() }
    val modeBadgeLabel = remember(payload) {
        if (!payload.isReadOnly) {
            "Editable"
        } else {
            when (payload.category) {
                ShareContentCategory.STACK_TRACE_OR_CODE,
                ShareContentCategory.URL,
                -> payload.category.badgeLabel
                ShareContentCategory.GENERAL_TEXT -> "Read-only"
            }
        }
    }

    var copiedFeedback by remember { mutableStateOf(false) }
    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1_500L)
            copiedFeedback = false
        }
    }

    var showOpenDestinationMenu by remember { mutableStateOf(false) }
    val destinations = remember(pinnedProjects) {
        buildList<ShareDestination> {
            add(ShareDestination.LocalChat)
            pinnedProjects.forEach { add(ShareDestination.PinnedProject(it)) }
        }
    }

    val isInFlight = uiState.phase == InlineProcessTextPhase.CONNECTING ||
        uiState.phase == InlineProcessTextPhase.STREAMING
    val hasReply = uiState.responseText.isNotBlank()
    val canReplace = !payload.isReadOnly &&
        uiState.phase == InlineProcessTextPhase.COMPLETED &&
        hasReply &&
        enabled
    val copyTargetText = uiState.responseText.ifBlank { formattedOriginal }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (showDragHandle) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(AgyntShapes.pill)
                        .background(colors.inkMuted.copy(alpha = 0.35f)),
                )
            }
        }

        // 1. Header row: Title + Editable/Category badge + Save note pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Ask Agynt",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = AgyntShapes.pill,
                    color = colors.stratumWell,
                    border = BorderStroke(1.dp, colors.hairline),
                ) {
                    Text(
                        text = modeBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                AccessiblePillTarget(
                    onClick = { onSaveNote(uiState.responseText.takeIf { it.isNotBlank() }) },
                    enabled = enabled && formattedOriginal.isNotBlank(),
                    shape = AgyntShapes.pill,
                    containerColor = colors.stratumWell,
                    border = BorderStroke(1.dp, colors.hairline),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkBorder,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Save note",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                    )
                }
            }
        }

        // Optional redaction warning banner when SecretRedactor stripped credentials
        if (payload.redactionApplied) {
            AccessibleStatusBanner(
                severity = NoticeSeverity.WARNING,
                containerColor = colors.signalAmberDim,
                borderColor = colors.signalAmber.copy(alpha = 0.5f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(18.dp),
                    )
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Credentials redacted before sending",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.signalAmber,
                    )
                    Text(
                        text = "Sensitive tokens or API keys were stripped from the selected text.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
        }

        // 2. Compact recessed card: original selected snippet (+ truncation notice if capped)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumWell)
                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val previewStyle = if (payload.category == ShareContentCategory.STACK_TRACE_OR_CODE) {
                AgyntTextStyles.monoCode
            } else {
                MaterialTheme.typography.bodyMedium
            }
            Text(
                text = formattedOriginal,
                style = previewStyle,
                color = colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (payload.wasTruncated) {
                Text(
                    text = "Selection truncated to ${payload.text.length} of ${payload.originalCharCount} characters.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalAmber,
                )
            }
        }

        // 3. Horizontal scrollable row of preset chips
        AgyntSelectableChipRow(
            items = quickPrompts,
            isSelected = { it.label == selectedPresetLabel },
            label = { it.label },
            onSelect = { chip -> onSelectPreset(chip) },
            role = Role.RadioButton,
            chipMinTouchHeight = AgyntTouchTargets.MinSize,
            chipVisualMinHeight = 36.dp,
            chipContentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        )

        // 4. Prominent Inline Result Card
        InlineResultCard(
            isEditable = !payload.isReadOnly,
            uiState = uiState,
            isInFlight = isInFlight,
            defaultPreset = quickPrompts.firstOrNull(),
            onConfirmRedactedRun = { preset -> onSelectPreset(preset) },
            onCancelTurn = onCancelTurn,
            onRetry = onRetry,
        )

        // 5. Footer action area
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (copyTargetText.isNotBlank()) {
                            onCopy(copyTargetText)
                            copiedFeedback = true
                        }
                    },
                    enabled = enabled && copyTargetText.isNotBlank(),
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumRaised,
                        contentColor = colors.inkPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = if (copiedFeedback) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (copiedFeedback) "Copied" else "Copy",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box(modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = {
                            if (pinnedProjects.isEmpty()) {
                                onOpenInAgynt(ShareDestination.LocalChat)
                            } else {
                                showOpenDestinationMenu = true
                            }
                        },
                        enabled = enabled && formattedOriginal.isNotBlank(),
                        shape = AgyntShapes.pill,
                        border = BorderStroke(1.dp, colors.hairlineStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.stratumRaised,
                            contentColor = colors.inkPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = AgyntTouchTargets.MinSize),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Open in Agynt",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    DropdownMenu(
                        expanded = showOpenDestinationMenu,
                        onDismissRequest = { showOpenDestinationMenu = false },
                        containerColor = colors.stratumRaised,
                    ) {
                        destinations.forEach { dest ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = dest.chipLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.inkPrimary,
                                    )
                                },
                                onClick = {
                                    showOpenDestinationMenu = false
                                    onOpenInAgynt(dest)
                                },
                            )
                        }
                    }
                }
            }

            // Primary Replace selection button (editable fields only)
            if (!payload.isReadOnly) {
                Button(
                    onClick = { onReplaceSelection(uiState.responseText) },
                    enabled = canReplace,
                    shape = AgyntShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Replace selection",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun InlineResultCard(
    isEditable: Boolean,
    uiState: InlineProcessTextUiState,
    isInFlight: Boolean,
    defaultPreset: ShareQuickPrompt?,
    onConfirmRedactedRun: (ShareQuickPrompt) -> Unit,
    onCancelTurn: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val headerLabel = when (uiState.phase) {
        InlineProcessTextPhase.AWAITING_CONFIRMATION -> "Ready to run with redacted text"
        InlineProcessTextPhase.CONNECTING -> "Starting Agynt…"
        InlineProcessTextPhase.STREAMING -> if (isEditable) "Rewriting selection…" else "Generating reply…"
        InlineProcessTextPhase.COMPLETED -> if (isEditable) "Rewritten selection" else "Agynt reply"
        InlineProcessTextPhase.CANCELLED -> "Generation cancelled"
        InlineProcessTextPhase.ERROR -> "Couldn't generate reply"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = if (uiState.phase == InlineProcessTextPhase.ERROR) colors.signalCrimson else colors.signalSky,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = headerLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (uiState.phase == InlineProcessTextPhase.ERROR) colors.signalCrimson else colors.signalSky,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isInFlight) {
                AccessiblePillTarget(
                    onClick = onCancelTurn,
                    shape = AgyntShapes.pill,
                    containerColor = colors.stratumRaised,
                    border = BorderStroke(1.dp, colors.hairlineStrong),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkPrimary,
                    )
                }
            }
        }

        when (uiState.phase) {
            InlineProcessTextPhase.AWAITING_CONFIRMATION -> {
                Text(
                    text = "Review the redacted snippet above, then tap a preset chip or continue below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
                if (defaultPreset != null) {
                    OutlinedButton(
                        onClick = { onConfirmRedactedRun(defaultPreset) },
                        shape = AgyntShapes.pill,
                        border = BorderStroke(1.dp, colors.hairlineStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.stratumRaised,
                            contentColor = colors.inkPrimary,
                        ),
                        modifier = Modifier.heightIn(min = AgyntTouchTargets.MinSize),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Run ${defaultPreset.label}")
                    }
                }
            }

            InlineProcessTextPhase.CONNECTING -> {
                LinearProgressIndicator(
                    color = colors.signalSky,
                    trackColor = colors.stratumRaised,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Connecting to local assistant…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                )
            }

            InlineProcessTextPhase.STREAMING -> {
                if (uiState.responseText.isBlank()) {
                    LinearProgressIndicator(
                        color = colors.signalSky,
                        trackColor = colors.stratumRaised,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = uiState.responseText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.inkPrimary,
                        )
                    }
                }
            }

            InlineProcessTextPhase.COMPLETED -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = uiState.responseText.ifBlank { "No text returned." },
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.inkPrimary,
                    )
                }
            }

            InlineProcessTextPhase.CANCELLED -> {
                if (uiState.responseText.isNotBlank()) {
                    Text(
                        text = uiState.responseText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.inkSecondary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "Tap a preset above to run again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                )
            }

            InlineProcessTextPhase.ERROR -> {
                Text(
                    text = uiState.errorMessage ?: "Unable to generate a response.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.signalCrimson,
                )
                OutlinedButton(
                    onClick = onRetry,
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumRaised,
                        contentColor = colors.inkPrimary,
                    ),
                    modifier = Modifier.heightIn(min = AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Retry")
                }
            }
        }
    }
}
