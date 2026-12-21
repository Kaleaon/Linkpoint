package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.ResolvedLook
import app.linkpoint.viewer.theme.ShadowPolicy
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
): Long = resolveAccessibleTimeoutMs(
    baseTimeoutMs = baseTimeoutMs,
    accessibilityManager = composeAccessibilityManager,
    containsIcons = false,
    containsText = true,
    containsControls = true,
)

/**
 * Associates mounted [LinkpointSnackbarHost] instances with their live accessibility timeout
 * resolver so all shared [showUndoSnackbar] call sites inherit OS timeout scaling automatically
 * without per-screen timeout logic.
 */
internal object UndoSnackbarTimeoutRegistry {
    private val lock = Any()
    private val resolvers = WeakHashMap<SnackbarHostState, MutableList<(Long) -> Long>>()

    fun register(
        hostState: SnackbarHostState,
        resolver: (Long) -> Long,
    ) {
        synchronized(lock) {
            val stack = resolvers.getOrPut(hostState) { mutableListOf() }
            stack.add(resolver)
        }
    }

    fun unregister(
        hostState: SnackbarHostState,
        resolver: (Long) -> Long,
    ) {
        synchronized(lock) {
            val stack = resolvers[hostState] ?: return
            stack.removeAll { it === resolver }
            if (stack.isEmpty()) {
                resolvers.remove(hostState)
            }
        }
    }

    fun resolve(
        hostState: SnackbarHostState,
        baseTimeoutMs: Long,
    ): Long {
        val resolver = synchronized(lock) { resolvers[hostState]?.lastOrNull() }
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

@Immutable
internal data class LinkpointSnackbarStyle(
    val shape: Shape,
    val containerColor: Color,
    val contentColor: Color,
    val actionContentColor: Color,
    val border: BorderStroke?,
    val elevation: Dp,
)

internal fun resolveLinkpointSnackbarStyle(
    look: ResolvedLook,
    colorScheme: ColorScheme,
): LinkpointSnackbarStyle {
    val containerColor = colorScheme.inverseSurface
    val contentColor = ColorContrast.ensureMinContrast(
        colorScheme.inverseOnSurface,
        containerColor,
        ColorContrast.WCAG_AA_TEXT,
    )
    val actionContentColor = ColorContrast.ensureMinContrast(
        colorScheme.inversePrimary,
        containerColor,
        ColorContrast.WCAG_AA_TEXT,
    )
    val baseBorder = look.panelBorder ?: look.cardBorder
    val border = baseBorder?.let { stroke ->
        val rawColor = (stroke.brush as? SolidColor)?.value ?: colorScheme.outlineVariant
        val safeColor = ColorContrast.ensureMinContrast(
            rawColor,
            containerColor,
            ColorContrast.WCAG_AA_CHROME,
        )
        BorderStroke(stroke.width, safeColor)
    }
    val elevation = when (look.shadowPolicy) {
        ShadowPolicy.NONE -> 0.dp
        ShadowPolicy.BEVEL -> look.cardElevation
        ShadowPolicy.ELEVATED -> look.cardElevation.coerceAtLeast(6.dp)
    }
    return LinkpointSnackbarStyle(
        shape = look.panelShape,
        containerColor = containerColor,
        contentColor = contentColor,
        actionContentColor = actionContentColor,
        border = border,
        elevation = elevation,
    )
}

/**
 * Linkpoint [SnackbarHost] whose container adopts [LocalLinkpointLook] shape, border, elevation,
 * and [app.linkpoint.viewer.theme.SurfaceTreatment], whose action and optional dismiss buttons
 * enforce a minimum 48dp touch target size for thumb-zone ergonomics across mobile shells, and
 * which bridges [LocalAccessibilityManager] into [showUndoSnackbar].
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

    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val style = resolveLinkpointSnackbarStyle(look, cs)

    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        val actionLabel = data.visuals.actionLabel
        val hasTrailingControls = actionLabel != null || data.visuals.withDismissAction
        ThemedSurface(
            role = ThemedSurfaceRole.PANEL,
            shape = style.shape,
            containerColor = style.containerColor,
            contentColor = style.contentColor,
            border = style.border,
            useDefaultBorder = style.border != null,
            tonalElevation = style.elevation,
            shadowElevation = style.elevation,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .testTag("linkpoint_snackbar_surface"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        end = if (hasTrailingControls) 8.dp else 16.dp,
                        top = 4.dp,
                        bottom = 4.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = data.visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = style.contentColor,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 10.dp),
                )
                if (actionLabel != null) {
                    ThemedButton(
                        onClick = { data.performAction() },
                        variant = ThemedButtonVariant.TEXT,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = style.actionContentColor,
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("undo_snackbar_action"),
                    ) {
                        Text(
                            text = actionLabel,
                            color = style.actionContentColor,
                        )
                    }
                }
                if (data.visuals.withDismissAction) {
                    ThemedIconButton(
                        onClick = { data.dismiss() },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("undo_snackbar_dismiss"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.shell_notification_center_dismiss),
                            tint = style.contentColor,
                        )
                    }
                }
            }
        }
    }
}
