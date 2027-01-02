package us.snakepit.agynt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.theme.AgyntShapes

/**
 * Shared touch-target constants aligned with WCAG 2.2 SC 2.5.8 (Target Size Minimum),
 * SC 2.5.5 (Target Size Enhanced), Technique C42, and `DESIGN.md` (>= 48.dp invariant).
 */
object AgyntTouchTargets {
    val MinSize: Dp = 48.dp

    /**
     * Clamps [size] to at least [MinSize] (48 dp), treating [Dp.Unspecified] / `NaN` as [MinSize]
     * so callers can never shrink or disable the minimum touch target.
     */
    fun enforceMinSize(size: Dp): Dp =
        if (size == Dp.Unspecified || size.value.isNaN()) MinSize else size.coerceAtLeast(MinSize)
}

/**
 * Accessible pill/chip/tab target that guarantees an outer pointer hit box of at least
 * [AgyntTouchTargets.MinSize] x [AgyntTouchTargets.MinSize] (48 dp x 48 dp) using [Modifier.sizeIn],
 * while allowing compact inner visual chrome that scales cleanly up to 2.0x font scale.
 *
 * Generalizes the outer-hit-box / inner-chrome pattern from `CardActionPill`.
 *
 * When [selected] is non-null, applies [Modifier.selectable] (suitable for [Role.Tab] and
 * [Role.RadioButton]); otherwise applies [Modifier.clickable] with [role].
 */
@Composable
fun AccessiblePillTarget(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean? = null,
    role: Role = if (selected != null) Role.Tab else Role.Button,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    liveRegionMode: LiveRegionMode? = null,
    minWidth: Dp = AgyntTouchTargets.MinSize,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    shape: Shape = AgyntShapes.pill,
    containerColor: Color = Color.Transparent,
    border: BorderStroke? = null,
    fillVisualWidth: Boolean = false,
    visualMinWidth: Dp = Dp.Unspecified,
    visualMinHeight: Dp = Dp.Unspecified,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinWidth = AgyntTouchTargets.enforceMinSize(minWidth)
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)

    val interactionModifier = if (selected != null) {
        Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
    } else {
        Modifier.clickable(
            enabled = enabled,
            role = role,
            onClickLabel = onClickLabel,
            onClick = onClick,
        )
    }

    val innerVisualModifier = Modifier
        .then(if (fillVisualWidth) Modifier.fillMaxWidth() else Modifier)
        .then(
            if (visualMinWidth != Dp.Unspecified || visualMinHeight != Dp.Unspecified) {
                Modifier.sizeIn(minWidth = visualMinWidth, minHeight = visualMinHeight)
            } else {
                Modifier
            },
        )
        .clip(shape)
        .then(if (containerColor != Color.Transparent) Modifier.background(containerColor) else Modifier)
        .then(if (border != null) Modifier.border(border, shape) else Modifier)
        .padding(contentPadding)

    Box(
        modifier = modifier
            .sizeIn(minWidth = enforcedMinWidth, minHeight = enforcedMinHeight)
            .clip(shape)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
                if (stateDescription != null) {
                    this.stateDescription = stateDescription
                }
                if (liveRegionMode != null) {
                    this.liveRegion = liveRegionMode
                }
            }
            .then(interactionModifier),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = innerVisualModifier,
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = verticalAlignment,
            content = content,
        )
    }
}

/**
 * Accessible icon button that enforces at least [AgyntTouchTargets.MinSize] x
 * [AgyntTouchTargets.MinSize] (48 dp x 48 dp) using [Modifier.sizeIn] while keeping
 * compact inner icon visuals (`14.dp` to `18.dp`).
 */
@Composable
fun AccessibleIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = 18.dp,
    shape: Shape = CircleShape,
    containerColor: Color = Color.Transparent,
    minSize: Dp = AgyntTouchTargets.MinSize,
) {
    val enforcedMinSize = AgyntTouchTargets.enforceMinSize(minSize)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .sizeIn(minWidth = enforcedMinSize, minHeight = enforcedMinSize)
            .clip(shape)
            .then(if (containerColor != Color.Transparent) Modifier.background(containerColor) else Modifier),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Accessible clickable row that enforces at least [AgyntTouchTargets.MinSize] (48 dp)
 * minimum width and height using [Modifier.sizeIn], with merged semantics, [Role.Button],
 * optional [onClickLabel], [contentDescription], and [stateDescription].
 */
@Composable
fun AccessibleRowTarget(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    minWidth: Dp = AgyntTouchTargets.MinSize,
    minHeight: Dp = AgyntTouchTargets.MinSize,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val enforcedMinWidth = AgyntTouchTargets.enforceMinSize(minWidth)
    val enforcedMinHeight = AgyntTouchTargets.enforceMinSize(minHeight)

    Row(
        modifier = modifier
            .sizeIn(minWidth = enforcedMinWidth, minHeight = enforcedMinHeight)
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
                role = role,
                onClickLabel = onClickLabel,
                onClick = onClick,
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}
