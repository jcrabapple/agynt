package us.snakepit.agynt.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay

internal const val UNDO_SNACKBAR_BASE_TIMEOUT_MS = 5_000L
internal const val CHAT_INFO_BANNER_BASE_TIMEOUT_MS = 3_500L

/**
 * Delay implementation used by [awaitAccessibleAutoDismiss]. Defaults to [kotlinx.coroutines.delay];
 * Robolectric tests can override it to drive deterministic virtual time.
 */
internal val LocalAccessibleAutoDismissDelay = staticCompositionLocalOf<suspend (Long) -> Unit> {
    { millis -> delay(millis) }
}

/**
 * Resolves an accessibility-adjusted auto-dismiss timeout in milliseconds, or `null` when
 * automatic dismissal must be disabled (for example when paused by the user or when
 * [AccessibilityManager.calculateRecommendedTimeoutMillis] returns [Long.MAX_VALUE], which
 * occurs on API 29+ when the user disables auto-dismiss or on API 26-28 when touch exploration
 * is enabled for surfaces containing interactive controls).
 */
fun resolveAccessibleTimeoutMillis(
    baseDurationMillis: Long,
    accessibilityManager: AccessibilityManager?,
    containsIcons: Boolean = false,
    containsText: Boolean = true,
    containsControls: Boolean = false,
    isPaused: Boolean = false,
): Long? {
    if (isPaused) return null
    require(baseDurationMillis >= 0L) { "baseDurationMillis must be non-negative" }
    val recommended = accessibilityManager?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = baseDurationMillis,
        containsIcons = containsIcons,
        containsText = containsText,
        containsControls = containsControls,
    ) ?: baseDurationMillis
    return if (recommended == Long.MAX_VALUE) null else recommended
}

/**
 * Resolves the accessibility-adjusted auto-dismiss timeout for transient Compose surfaces using
 * [LocalAccessibilityManager]. Returns `null` when automatic dismissal should not occur.
 *
 * Queries [LocalAccessibilityManager.current] directly rather than caching across recompositions
 * so live changes to Android's "Time to take action" setting or touch exploration state take
 * effect immediately.
 */
@Composable
fun rememberAccessibleTimeoutMillis(
    baseDurationMillis: Long,
    containsIcons: Boolean = false,
    containsText: Boolean = true,
    containsControls: Boolean = false,
    isPaused: Boolean = false,
): Long? {
    val accessibilityManager = LocalAccessibilityManager.current
    return resolveAccessibleTimeoutMillis(
        baseDurationMillis = baseDurationMillis,
        accessibilityManager = accessibilityManager,
        containsIcons = containsIcons,
        containsText = containsText,
        containsControls = containsControls,
        isPaused = isPaused,
    )
}

/**
 * Delays for [timeoutMillis] and invokes [onTimeout]. When [timeoutMillis] is `null`
 * (representing [Long.MAX_VALUE] or a user-paused timer), returns immediately without
 * dismissing so the notice waits for explicit user action.
 */
suspend fun awaitAccessibleAutoDismiss(
    timeoutMillis: Long?,
    delayFn: suspend (Long) -> Unit = { delay(it) },
    onTimeout: () -> Unit,
) {
    val effectiveTimeout = timeoutMillis ?: return
    delayFn(effectiveTimeout)
    onTimeout()
}
