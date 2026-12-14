package app.linkpoint.viewer.ui.components

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import android.view.accessibility.AccessibilityManager as AndroidAccessibilityManager
import androidx.compose.ui.platform.AccessibilityManager as ComposeAccessibilityManager

/** Default 5-second Undo window for local state resets and reversible removals. */
const val UNDO_SNACKBAR_TIMEOUT_MS: Long = 5_000L

/** Minimum 15-second Undo window on Android API 26-28 when touch exploration is active. */
const val UNDO_SNACKBAR_TOUCH_EXPLORATION_FALLBACK_MS: Long = 15_000L

/**
 * Shell-level [SnackbarHostState] provided by `Root` so Undo snackbars survive
 * recompositions and empty-state transitions within child screens.
 */
val LocalSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * Computes the effective Undo snackbar timeout honoring Android's accessibility timeout
 * preferences (WCAG 2.2 SC 2.2.1):
 * - On Android API 29+ (`Build.VERSION_CODES.Q`), queries Compose
 *   [ComposeAccessibilityManager.calculateRecommendedTimeoutMillis] (backed by Android
 *   `AccessibilityManager.getRecommendedTimeoutMillis`) with `containsText = true` and
 *   `containsControls = true`.
 * - On Android API 26–28, falls back to at least [UNDO_SNACKBAR_TOUCH_EXPLORATION_FALLBACK_MS]
 *   (15 seconds) whenever touch exploration is enabled.
 */
internal fun resolveUndoSnackbarTimeoutMs(
    baseTimeoutMs: Long = UNDO_SNACKBAR_TIMEOUT_MS,
    sdkInt: Int = Build.VERSION.SDK_INT,
    composeAccessibilityManager: ComposeAccessibilityManager? = null,
    isTouchExplorationEnabled: Boolean = false,
): Long {
    val safeBase = baseTimeoutMs.coerceAtLeast(0L)
    if (sdkInt >= Build.VERSION_CODES.Q) {
        val recommended =
            composeAccessibilityManager?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = safeBase,
                containsIcons = false,
                containsText = true,
                containsControls = true,
            ) ?: safeBase
        return recommended.coerceAtLeast(safeBase)
    }
    return if (isTouchExplorationEnabled) {
        maxOf(safeBase, UNDO_SNACKBAR_TOUCH_EXPLORATION_FALLBACK_MS)
    } else {
        safeBase
    }
}

/**
 * Associates mounted [LinkpointSnackbarHost] instances with their live accessibility timeout
 * resolver so all shared [showUndoSnackbar] call sites inherit OS timeout scaling automatically
 * without per-screen timeout logic.
 */
internal object UndoSnackbarTimeoutRegistry {
    private val lock = Any()
    private val resolvers = WeakHashMap<SnackbarHostState, (Long) -> Long>()

    fun register(
        hostState: SnackbarHostState,
        resolver: (Long) -> Long,
    ) {
        synchronized(lock) {
            resolvers[hostState] = resolver
        }
    }

    fun unregister(
        hostState: SnackbarHostState,
        resolver: (Long) -> Long,
    ) {
        synchronized(lock) {
            if (resolvers[hostState] === resolver) {
                resolvers.remove(hostState)
            }
        }
    }

    fun resolve(
        hostState: SnackbarHostState,
        baseTimeoutMs: Long,
    ): Long {
        val resolver = synchronized(lock) { resolvers[hostState] }
        return resolver?.invoke(baseTimeoutMs) ?: baseTimeoutMs
    }
}

/**
 * Displays a [Snackbar] with an `Undo` action that automatically dismisses after the effective
 * OS-scaled accessibility timeout (default 5 seconds when no accessibility extension is active).
 * When the resolved timeout exceeds [UNDO_SNACKBAR_TIMEOUT_MS], an explicit Dismiss action is
 * enabled so users can close the snackbar early. If the user taps `Undo` before dismissal,
 * [onUndo] is invoked and this function returns `true`.
 */
suspend fun showUndoSnackbar(
    hostState: SnackbarHostState,
    message: String,
    undoLabel: String = "Undo",
    timeoutMs: Long = UNDO_SNACKBAR_TIMEOUT_MS,
    accessibilityManager: ComposeAccessibilityManager? = null,
    isTouchExplorationEnabled: Boolean? = null,
    sdkInt: Int = Build.VERSION.SDK_INT,
    onUndo: () -> Unit,
): Boolean = coroutineScope {
    val effectiveTimeoutMs =
        if (accessibilityManager != null || isTouchExplorationEnabled != null) {
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = timeoutMs,
                sdkInt = sdkInt,
                composeAccessibilityManager = accessibilityManager,
                isTouchExplorationEnabled = isTouchExplorationEnabled == true,
            )
        } else {
            UndoSnackbarTimeoutRegistry.resolve(hostState, timeoutMs)
        }
    val withDismissAction = effectiveTimeoutMs > UNDO_SNACKBAR_TIMEOUT_MS
    hostState.currentSnackbarData?.dismiss()
    val dismissJob =
        if (effectiveTimeoutMs < Long.MAX_VALUE) {
            launch {
                delay(effectiveTimeoutMs)
                hostState.currentSnackbarData?.dismiss()
            }
        } else {
            null
        }
    try {
        val result =
            hostState.showSnackbar(
                message = message,
                actionLabel = undoLabel,
                withDismissAction = withDismissAction,
                duration = SnackbarDuration.Indefinite,
            )
        dismissJob?.cancel()
        if (result == SnackbarResult.ActionPerformed) {
            onUndo()
            true
        } else {
            false
        }
    } catch (e: CancellationException) {
        dismissJob?.cancel()
        throw e
    } finally {
        dismissJob?.cancel()
    }
}

/**
 * Linkpoint [SnackbarHost] whose action and optional dismiss buttons enforce a minimum 48dp
 * touch target size for thumb-zone ergonomics across mobile shells, and which bridges
 * [LocalAccessibilityManager] and Android's API 26–28 touch-exploration fallback into
 * [showUndoSnackbar].
 */
@Composable
fun LinkpointSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    val composeAccessibilityManager = LocalAccessibilityManager.current
    val context = LocalContext.current
    val androidAccessibilityManager =
        remember(context) {
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AndroidAccessibilityManager
        }
    DisposableEffect(hostState, composeAccessibilityManager, androidAccessibilityManager) {
        val resolver: (Long) -> Long = { baseMs ->
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = baseMs,
                composeAccessibilityManager = composeAccessibilityManager,
                isTouchExplorationEnabled = androidAccessibilityManager?.isTouchExplorationEnabled == true,
            )
        }
        UndoSnackbarTimeoutRegistry.register(hostState, resolver)
        onDispose {
            UndoSnackbarTimeoutRegistry.unregister(hostState, resolver)
        }
    }

    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        val actionLabel = data.visuals.actionLabel
        Snackbar(
            modifier = Modifier.padding(12.dp),
            action =
            if (actionLabel != null) {
                {
                    ThemedButton(
                        onClick = { data.performAction() },
                        variant = ThemedButtonVariant.TEXT,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.inversePrimary,
                        ),
                        modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("undo_snackbar_action"),
                    ) {
                        Text(
                            text = actionLabel,
                            color = MaterialTheme.colorScheme.inversePrimary,
                        )
                    }
                }
            } else {
                null
            },
            dismissAction =
            if (data.visuals.withDismissAction) {
                {
                    IconButton(
                        onClick = { data.dismiss() },
                        modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("undo_snackbar_dismiss"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.shell_notification_center_dismiss),
                            tint = MaterialTheme.colorScheme.inverseOnSurface,
                        )
                    }
                }
            } else {
                null
            },
        ) {
            Text(data.visuals.message)
        }
    }
}
