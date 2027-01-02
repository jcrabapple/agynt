package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Standard expanded/collapsed state description for collapsible headers and accordions.
 */
fun agyntExpandedStateDescription(expanded: Boolean): String =
    if (expanded) "Expanded" else "Collapsed"

/**
 * Accessible toggle row that merges label and [Switch] state into a single TalkBack focus stop
 * using [Modifier.toggleable] with [Role.Switch] and `onCheckedChange = null` on the [Switch].
 */
@Composable
fun AgyntToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceBetween,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    switchColors: SwitchColors? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Row(
        modifier = modifier
            .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
    ) {
        content()
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = switchColors ?: SwitchDefaults.colors(),
        )
    }
}

/**
 * Accessible custom or Material checkbox row that exposes [Role.Checkbox] and merged toggle state.
 */
@Composable
fun AgyntCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(12.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Row(
        modifier = modifier
            .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

/**
 * Accessible dual-action row where tapping the leading row body invokes [onRowClick] with
 * [Role.Button] and [onClickLabel], while the trailing [Switch] toggles [checked] independently
 * with an explicit [switchContentDescription].
 */
@Composable
fun AgyntSplitToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchContentDescription: String,
    onRowClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickLabel: String? = null,
    stateDescription: String? = null,
    rowEnabled: Boolean = true,
    switchEnabled: Boolean = true,
    minHeight: Dp = 48.dp,
    bodyPadding: PaddingValues = PaddingValues(0.dp),
    trailingPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceBetween,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    switchColors: SwitchColors? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Row(
        modifier = modifier.sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
                .semantics(mergeDescendants = true) {
                    if (stateDescription != null) {
                        this.stateDescription = stateDescription
                    }
                }
                .clickable(
                    enabled = rowEnabled,
                    role = Role.Button,
                    onClickLabel = onClickLabel,
                    onClick = onRowClick,
                )
                .padding(bodyPadding),
            verticalAlignment = verticalAlignment,
            content = content,
        )
        Box(
            modifier = Modifier.padding(trailingPadding),
            contentAlignment = Alignment.Center,
        ) {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = switchEnabled,
                colors = switchColors ?: SwitchDefaults.colors(),
                modifier = Modifier.semantics {
                    contentDescription = switchContentDescription
                },
            )
        }
    }
}

/**
 * Accessible tab bar container applying [Modifier.selectableGroup].
 */
@Composable
fun AgyntSelectableTabBar(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(4.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
        content = content,
    )
}

/**
 * Accessible tab item applying [Modifier.selectable] with [Role.Tab] and merged descendants.
 * Enforces a non-reducible 48 dp x 48 dp outer touch target while allowing compact inner visual
 * chrome via [visualModifier].
 */
@Composable
fun AgyntSelectableTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    contentDescription: String? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    visualModifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Box(
        modifier = modifier
            .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            }
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = visualModifier.padding(contentPadding),
            verticalAlignment = verticalAlignment,
            horizontalArrangement = horizontalArrangement,
            content = content,
        )
    }
}

/**
 * Accessible clickable row applying [Role.Button], optional [onClickLabel], merged descendants,
 * and optional [stateDescription] (e.g., `"Expanded"` / `"Collapsed"` for collapsible headers).
 * Enforces a non-reducible 48 dp x 48 dp outer touch target while allowing optional compact inner
 * visual chrome via [visualModifier].
 */
@Composable
fun AgyntActionRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    visualModifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    val interactiveModifier = modifier
        .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
        .semantics(mergeDescendants = true) {
            if (contentDescription != null) {
                this.contentDescription = contentDescription
            }
            if (stateDescription != null) {
                this.stateDescription = stateDescription
            }
        }
        .clickable(
            enabled = enabled,
            role = Role.Button,
            onClickLabel = onClickLabel,
            onClick = onClick,
        )

    if (visualModifier == Modifier) {
        Row(
            modifier = interactiveModifier.padding(contentPadding),
            verticalAlignment = verticalAlignment,
            horizontalArrangement = horizontalArrangement,
            content = content,
        )
    } else {
        Box(
            modifier = interactiveModifier,
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = visualModifier.padding(contentPadding),
                verticalAlignment = verticalAlignment,
                horizontalArrangement = horizontalArrangement,
                content = content,
            )
        }
    }
}

/**
 * Accessible compact action chip/pill applying [Role.Button], merged descendants, optional
 * [onClickLabel], [contentDescription], and [stateDescription].
 * Enforces a non-reducible 48 dp x 48 dp outer touch target while allowing compact inner visual
 * chrome via [visualModifier].
 */
@Composable
fun AgyntActionChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    visualModifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Box(
        modifier = modifier
            .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
                if (stateDescription != null) {
                    this.stateDescription = stateDescription
                }
            }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = onClickLabel,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = visualModifier.padding(contentPadding),
            verticalAlignment = verticalAlignment,
            horizontalArrangement = horizontalArrangement,
            content = content,
        )
    }
}

/**
 * Accessible single-select option row applying [Modifier.selectable] with [Role.RadioButton]
 * and merged descendants. Wrap sibling rows in a container with [Modifier.selectableGroup].
 */
@Composable
fun AgyntRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)
    Row(
        modifier = modifier
            .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinHeight)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            }
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

/**
 * Accessible horizontally scrollable chip selector applying [Modifier.selectableGroup] on the
 * row container and [Modifier.selectable] with [selected] state on each chip.
 */
@Composable
fun <T> AgyntSelectableChipRow(
    items: List<T>,
    isSelected: (T) -> Boolean,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.RadioButton,
    chipMinTouchHeight: Dp = 48.dp,
    chipVisualMinHeight: Dp = 36.dp,
    chipContentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val selected = isSelected(item)
            val enforcedMinTouch = AgyntTouchTargets.enforceMinSize(chipMinTouchHeight)
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = AgyntTouchTargets.MinSize, minHeight = enforcedMinTouch)
                    .semantics(mergeDescendants = true) {}
                    .selectable(
                        selected = selected,
                        role = role,
                        onClick = { onSelect(item) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = AgyntShapes.pill,
                    color = if (selected) colors.signalSkyDim else colors.stratumWell,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) colors.signalSky.copy(alpha = 0.6f) else colors.hairline,
                    ),
                    modifier = Modifier.heightIn(min = chipVisualMinHeight),
                ) {
                    Box(
                        modifier = Modifier.padding(chipContentPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label(item),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.signalSky else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Accessible modal overlay backdrop that exposes [Role.Button] and a localized dismiss label on
 * the scrim while consuming taps on the sheet container via [Modifier.pointerInput] so TalkBack
 * does not announce the sheet surface itself as clickable.
 */
@Composable
fun AgyntOverlayScrim(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = stringResource(R.string.action_dismiss),
    scrimColor: Color = AgyntTheme.colors.chassisVoid.copy(alpha = 0.62f),
    contentAlignment: Alignment = Alignment.BottomCenter,
    sheetContent: @Composable BoxScope.() -> Unit,
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scrimColor),
        contentAlignment = contentAlignment,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    role = Role.Button
                    contentDescription = dismissLabel
                }
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = dismissLabel,
                    onClick = onDismiss,
                ),
        )
        Box(
            modifier = Modifier.pointerInput(Unit) {
                detectTapGestures { /* Consume taps inside sheet without clickable semantics */ }
            },
            content = sheetContent,
        )
    }
}

private val shortClockTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val shortDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

internal fun formatShortRelativeTimestamp(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val zone = ZoneId.systemDefault()
        val zoned = Instant.parse(iso).atZone(zone)
        val today = LocalDate.now(zone)
        when (zoned.toLocalDate()) {
            today -> zoned.format(shortClockTimeFormatter)
            today.minusDays(1) -> "Yesterday"
            else -> zoned.format(shortDateFormatter)
        }
    }.getOrDefault("")
}

@Composable
fun AgyntPillSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    containerColor: Color = AgyntTheme.colors.stratumWell,
    showSearchIcon: Boolean = true,
    clearContentDescription: String = "Clear",
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(containerColor)
            .border(
                width = 1.dp,
                color = if (value.isNotEmpty()) colors.signalSky else colors.hairline,
                shape = AgyntShapes.pill,
            )
            .padding(start = 16.dp, end = if (value.isNotEmpty()) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showSearchIcon) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = if (value.isNotEmpty()) colors.signalSky else colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                cursorBrush = SolidColor(colors.signalSky),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            IconButton(
                onClick = { onValueChange("") },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = clearContentDescription,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun AgyntPillFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    FilterChip(
        selected = selected,
        onClick = onClick,
        shape = AgyntShapes.pill,
        modifier = modifier.heightIn(min = 48.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.stratumRaised,
            labelColor = colors.inkSecondary,
            selectedContainerColor = colors.signalSkyDim,
            selectedLabelColor = colors.signalSky,
            selectedLeadingIconColor = colors.signalSky,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = colors.hairline,
            selectedBorderColor = colors.signalSky,
        ),
        label = { Text(label, maxLines = 1) },
    )
}
