package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedUiNotice

internal const val DEFAULT_STATUS_DEBOUNCE_MS: Long = 450L
internal const val TRANSCRIPT_STATUS_DEBOUNCE_MS: Long = 650L

/**
 * Maps [NoticeSeverity] to WCAG 2.2 SC 4.1.3 live-region politeness:
 * - [NoticeSeverity.INFO] and [NoticeSeverity.SUCCESS] -> [LiveRegionMode.Polite] (ARIA22)
 * - [NoticeSeverity.WARNING] and [NoticeSeverity.ERROR] -> [LiveRegionMode.Assertive] (ARIA19)
 */
fun NoticeSeverity.toLiveRegionMode(): LiveRegionMode = when (this) {
    NoticeSeverity.INFO,
    NoticeSeverity.SUCCESS,
    -> LiveRegionMode.Polite

    NoticeSeverity.WARNING,
    NoticeSeverity.ERROR,
    -> LiveRegionMode.Assertive
}

/**
 * Maps a [ScopedUiNotice] to its corresponding [LiveRegionMode].
 */
fun ScopedUiNotice.toLiveRegionMode(): LiveRegionMode = severity.toLiveRegionMode()

/**
 * Marks a concise status node as a polite live region (WCAG 2.2 Technique ARIA22).
 * Does not move accessibility focus.
 */
fun Modifier.statusLiveRegion(
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = semantics(mergeDescendants = mergeDescendants) {
    liveRegion = LiveRegionMode.Polite
    if (!announcement.isNullOrBlank()) {
        contentDescription = announcement
    }
}

/**
 * Marks a concise error, warning, or urgent gate node as an assertive live region (WCAG 2.2 Technique ARIA19).
 * Does not move accessibility focus.
 */
fun Modifier.alertLiveRegion(
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = semantics(mergeDescendants = mergeDescendants) {
    liveRegion = LiveRegionMode.Assertive
    if (!announcement.isNullOrBlank()) {
        contentDescription = announcement
    }
}

/**
 * Applies [statusLiveRegion] or [alertLiveRegion] according to [severity].
 */
fun Modifier.noticeLiveRegion(
    severity: NoticeSeverity,
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = when (severity.toLiveRegionMode()) {
    LiveRegionMode.Assertive -> alertLiveRegion(
        announcement = announcement,
        mergeDescendants = mergeDescendants,
    )

    else -> statusLiveRegion(
        announcement = announcement,
        mergeDescendants = mergeDescendants,
    )
}

/**
 * Unified polite live-region helper for clipboard copy confirmations.
 * Attaches [LiveRegionMode.Polite] only while [copied] is true so idle copy controls
 * do not spuriously announce on initial render or scroll.
 */
fun Modifier.copyFeedbackLiveRegion(
    copied: Boolean,
    copiedAnnouncement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = if (copied) {
    statusLiveRegion(
        announcement = copiedAnnouncement,
        mergeDescendants = mergeDescendants,
    )
} else {
    this
}

/**
 * Shared accessible status banner container mapped to [NoticeSeverity].
 *
 * Preserves caller visual styling (colors, borders, shapes, padding) while attaching
 * [noticeLiveRegion] strictly to the concise message content slot so trailing action
 * buttons (Dismiss, OK, Cancel, Retry) do not re-announce the banner when interacted with.
 */
@Composable
fun AccessibleStatusBanner(
    severity: NoticeSeverity,
    containerColor: Color,
    modifier: Modifier = Modifier,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
    shape: Shape = AgyntShapes.compactRow,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    bottomSpacing: Dp = 4.dp,
    announcement: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    bottomContent: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val containerModifier = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(containerColor)
        .then(
            if (borderColor != null) {
                Modifier.border(borderWidth, borderColor, shape)
            } else {
                Modifier
            },
        )
        .padding(contentPadding)

    if (bottomContent == null) {
        Row(
            modifier = containerModifier,
            verticalAlignment = verticalAlignment,
            horizontalArrangement = horizontalArrangement,
        ) {
            if (leading != null) {
                leading()
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .noticeLiveRegion(
                        severity = severity,
                        announcement = announcement,
                        mergeDescendants = true,
                    ),
                content = content,
            )
            if (trailing != null) {
                trailing()
            }
        }
    } else {
        Column(
            modifier = containerModifier,
            verticalArrangement = Arrangement.spacedBy(bottomSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = verticalAlignment,
                horizontalArrangement = horizontalArrangement,
            ) {
                if (leading != null) {
                    leading()
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .noticeLiveRegion(
                            severity = severity,
                            announcement = announcement,
                            mergeDescendants = true,
                        ),
                    content = content,
                )
                if (trailing != null) {
                    trailing()
                }
            }
            bottomContent()
        }
    }
}

/**
 * Shared assertive wrapper for docked approval, permission, question, quota, and memory-review gates.
 *
 * Attach this around the concise gate header/summary only (leaving interactive buttons,
 * detail toggles, and text inputs outside) so TalkBack announces the incoming gate immediately
 * via [LiveRegionMode.Assertive] without moving focus or re-announcing on button taps.
 */
@Composable
fun AccessibleGateAnnouncement(
    modifier: Modifier = Modifier,
    announcement: String? = null,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.alertLiveRegion(
            announcement = announcement,
            mergeDescendants = true,
        ),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/**
 * Pure state machine for debouncing and deduplicating sequential polite status updates (WCAG ARIA23).
 *
 * - First non-blank value after blank/idle emits immediately.
 * - Urgent or milestone values matching [immediatePredicate] emit immediately.
 * - High-frequency intermediate values wait until [debounceMs] elapses without a newer value.
 * - Duplicate consecutive announcements are suppressed.
 */
class DebouncedStatusTracker(
    private val debounceMs: Long = DEFAULT_STATUS_DEBOUNCE_MS,
    private val immediatePredicate: (String) -> Boolean = { false },
) {
    var lastEmitted: String = ""
        private set

    private var pendingCandidate: String? = null
    private var pendingSinceMs: Long = 0L

    fun submit(rawStatus: String?, nowMs: Long): String? {
        val clean = rawStatus?.trim().orEmpty()
        if (clean.isEmpty()) {
            pendingCandidate = null
            lastEmitted = ""
            return null
        }
        if (clean == lastEmitted) {
            pendingCandidate = null
            return null
        }
        if (lastEmitted.isEmpty() || debounceMs <= 0L || immediatePredicate(clean)) {
            lastEmitted = clean
            pendingCandidate = null
            return clean
        }
        pendingCandidate = clean
        pendingSinceMs = nowMs
        return null
    }

    fun flushIfDue(nowMs: Long): String? {
        val candidate = pendingCandidate ?: return null
        if (nowMs - pendingSinceMs < debounceMs) return null
        pendingCandidate = null
        if (candidate == lastEmitted) return null
        lastEmitted = candidate
        return candidate
    }
}

/**
 * Remembers a debounced, milestone-gated status string suitable for polite live regions (ARIA23).
 *
 * The initial non-blank [rawStatus] is exposed immediately; subsequent rapid changes are debounced
 * by [debounceMs] unless [immediatePredicate] returns true.
 */
@Composable
fun rememberDebouncedStatusAnnouncement(
    rawStatus: String?,
    debounceMs: Long = DEFAULT_STATUS_DEBOUNCE_MS,
    immediatePredicate: (String) -> Boolean = { false },
): String {
    val clean = rawStatus?.trim().orEmpty()
    var announced by remember { mutableStateOf(clean) }

    LaunchedEffect(clean, debounceMs) {
        if (clean.isEmpty()) {
            announced = ""
            return@LaunchedEffect
        }
        if (clean == announced) return@LaunchedEffect
        if (announced.isEmpty() || debounceMs <= 0L || immediatePredicate(clean)) {
            announced = clean
            return@LaunchedEffect
        }
        delay(debounceMs)
        announced = clean
    }

    return announced
}
