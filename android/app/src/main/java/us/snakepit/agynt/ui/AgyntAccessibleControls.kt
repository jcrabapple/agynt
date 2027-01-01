package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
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
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier,
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (minHeight != Dp.Unspecified) {
                        Modifier.heightIn(min = minHeight)
                    } else {
                        Modifier
                    },
                )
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
 */
@Composable
fun AgyntSelectableTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    contentDescription: String? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

/**
 * Accessible clickable row applying [Role.Button], optional [onClickLabel], merged descendants,
 * and optional [stateDescription] (e.g., `"Expanded"` / `"Collapsed"` for collapsible headers).
 */
@Composable
fun AgyntActionRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

/**
 * Accessible compact action chip/pill applying [Role.Button], merged descendants, optional
 * [onClickLabel], [contentDescription], and [stateDescription].
 */
@Composable
fun AgyntActionChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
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
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (minHeight != Dp.Unspecified) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    Row(
        modifier = sizeModifier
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
            val enforcedMinTouch = chipMinTouchHeight.coerceAtLeast(AgyntTouchTargets.MinSize)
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
