package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import androidx.compose.ui.platform.AccessibilityManager as ComposeAccessibilityManager

/** Default 5-second Undo window for local state resets and reversible removals. */
const val UNDO_SNACKBAR_TIMEOUT_MS: Long = 5_000L

/**
 * Shell-level [SnackbarHostState] provided by `Root` so Undo snackbars survive
 * recompositions and empty-state transitions within child screens.
 */
val LocalSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * Computes the effective Undo snackbar timeout honoring Android's accessibility timeout
 * preferences (WCAG 2.2 SC 2.2.1) by querying Compose
 * [ComposeAccessibilityManager.calculateRecommendedTimeoutMillis] (backed by Android API 29+
 * `AccessibilityManager.getRecommendedTimeoutMillis`) with `containsText = true` and
 * `containsControls = true`, clamping to at least [baseTimeoutMs].
 */
internal fun resolveUndoSnackbarTimeoutMs(
    baseTimeoutMs: Long = UNDO_SNACKBAR_TIMEOUT_MS,
    composeAccessibilityManager: ComposeAccessibilityManager? = null,
): Long {
    val safeBase = baseTimeoutMs.coerceAtLeast(0L)
    val recommended =
        composeAccessibilityManager?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = safeBase,
            containsIcons = false,
            containsText = true,
            containsControls = true,
        ) ?: safeBase
    return recommended.coerceAtLeast(safeBase)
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
    onUndo: () -> Unit,
): Boolean = coroutineScope {
    val effectiveTimeoutMs =
        if (accessibilityManager != null) {
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = timeoutMs,
                composeAccessibilityManager = accessibilityManager,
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
 * [LocalAccessibilityManager] into [showUndoSnackbar].
 */
@Composable
fun LinkpointSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    val composeAccessibilityManager = LocalAccessibilityManager.current
    DisposableEffect(hostState, composeAccessibilityManager) {
        val resolver: (Long) -> Long = { baseMs ->
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = baseMs,
                composeAccessibilityManager = composeAccessibilityManager,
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
                    ThemedIconButton(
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
