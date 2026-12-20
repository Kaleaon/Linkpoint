package app.linkpoint.viewer.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.AccessibilityManager as ComposeAccessibilityManager

/**
 * Computes an accessible auto-dismiss timeout honoring Android's accessibility timeout preferences
 * (WCAG 2.2 SC 2.2.1, Techniques G180 & G198) by querying Compose
 * [ComposeAccessibilityManager.calculateRecommendedTimeoutMillis] (backed by Android API 29+
 * `AccessibilityManager.getRecommendedTimeoutMillis`).
 *
 * Clamps the returned duration to at least `baseTimeoutMs.coerceAtLeast(0L)` and preserves
 * [Long.MAX_VALUE] when the OS indicates that transient UI should not auto-dismiss.
 */
fun resolveAccessibleTimeoutMs(
    baseTimeoutMs: Long,
    accessibilityManager: ComposeAccessibilityManager? = null,
    containsIcons: Boolean = false,
    containsText: Boolean = true,
    containsControls: Boolean = false,
): Long {
    val safeBase = baseTimeoutMs.coerceAtLeast(0L)
    val recommended =
        accessibilityManager?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = safeBase,
            containsIcons = containsIcons,
            containsText = containsText,
            containsControls = containsControls,
        ) ?: safeBase
    return recommended.coerceAtLeast(safeBase)
}

/**
 * Runs an OS-accessibility-aware auto-dismiss timer while [active] is `true` for the given [key].
 *
 * Queries [LocalAccessibilityManager.current] via [resolveAccessibleTimeoutMs] with explicit
 * [containsIcons], [containsText], and [containsControls] flags:
 * - Preserves [baseTimeoutMs] when no accessibility timeout extension is active.
 * - Scales the duration when the user configures an Android accessibility timeout extension.
 * - Skips auto-dismiss when the OS returns [Long.MAX_VALUE] (WCAG 2.2 Technique G198); notices
 *   without an explicit close button then remain visible until the next user action or screen exit.
 */
@Composable
fun AccessibleAutoDismissEffect(
    key: Any?,
    active: Boolean = key != null,
    baseTimeoutMs: Long,
    containsIcons: Boolean = false,
    containsText: Boolean = true,
    containsControls: Boolean = false,
    onDismiss: () -> Unit,
) {
    val accessibilityManager = LocalAccessibilityManager.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val effectiveTimeoutMs =
        resolveAccessibleTimeoutMs(
            baseTimeoutMs = baseTimeoutMs,
            accessibilityManager = accessibilityManager,
            containsIcons = containsIcons,
            containsText = containsText,
            containsControls = containsControls,
        )
    LaunchedEffect(key, active, effectiveTimeoutMs) {
        if (!active) return@LaunchedEffect
        if (effectiveTimeoutMs == Long.MAX_VALUE) return@LaunchedEffect
        delay(effectiveTimeoutMs)
        currentOnDismiss()
    }
}
