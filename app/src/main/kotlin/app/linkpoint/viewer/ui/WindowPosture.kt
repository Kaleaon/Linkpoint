package app.linkpoint.viewer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Physical foldable posture classification derived from Jetpack WindowManager [FoldingFeature]. */
enum class DevicePostureKind {
    FLAT,
    TABLETOP,
    BOOK,
}

/** Hinge bounds in window coordinates (pixels). */
data class HingeBoundsPx(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** Observed window posture state exposed through [LocalWindowPosture]. */
data class WindowPostureState(
    val kind: DevicePostureKind = DevicePostureKind.FLAT,
    val hingeBoundsPx: HingeBoundsPx? = null,
    val isSeparating: Boolean = false,
) {
    val isTabletop: Boolean
        get() = kind == DevicePostureKind.TABLETOP && isSeparating && hingeBoundsPx != null

    val isBook: Boolean
        get() = kind == DevicePostureKind.BOOK && isSeparating && hingeBoundsPx != null

    companion object {
        val FLAT = WindowPostureState()
    }
}

/** Active split-cockpit layout mode combining posture state and available viewport width. */
enum class SplitCockpitMode {
    NONE,
    WIDE_HORIZONTAL,
    TABLETOP,
    BOOK,
}

/**
 * Pixel geometry for docking the 3D world viewport and supporting cockpit pane on opposite sides
 * of a foldable hinge within a local layout container.
 */
data class HingeSplitGeometry(
    val leadingSizePx: Float,
    val hingeGapPx: Float,
    val trailingSizePx: Float,
)

internal const val WIDE_SPLIT_MIN_WIDTH_DP = 840f
internal const val DEFAULT_MIN_CREASE_GAP_DP = 16f
internal const val DEFAULT_MIN_PANE_SIZE_DP = 120f

val LocalWindowPosture = compositionLocalOf { WindowPostureState.FLAT }

/**
 * Pure classification helper mapping folding-feature flags and window-coordinate hinge bounds
 * into a [WindowPostureState].
 */
internal fun classifyFoldingFeature(
    isHalfOpened: Boolean,
    isSeparating: Boolean,
    isHorizontal: Boolean,
    bounds: HingeBoundsPx,
): WindowPostureState {
    val separatingPosture = isSeparating || isHalfOpened
    if (!separatingPosture) {
        return WindowPostureState.FLAT
    }
    val kind = if (isHorizontal) DevicePostureKind.TABLETOP else DevicePostureKind.BOOK
    return WindowPostureState(
        kind = kind,
        hingeBoundsPx = bounds,
        isSeparating = true,
    )
}

/** Classifies a Jetpack WindowManager [WindowLayoutInfo] into a [WindowPostureState]. */
internal fun classifyWindowLayoutInfo(layoutInfo: WindowLayoutInfo): WindowPostureState {
    val foldingFeatures = layoutInfo.displayFeatures.filterIsInstance<FoldingFeature>()
    val activeFeature =
        foldingFeatures.firstOrNull {
            it.isSeparating || it.state == FoldingFeature.State.HALF_OPENED
        } ?: return WindowPostureState.FLAT
    val rect = activeFeature.bounds
    return classifyFoldingFeature(
        isHalfOpened = activeFeature.state == FoldingFeature.State.HALF_OPENED,
        isSeparating = activeFeature.isSeparating,
        isHorizontal = activeFeature.orientation == FoldingFeature.Orientation.HORIZONTAL,
        bounds = HingeBoundsPx(
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
        ),
    )
}

/**
 * Resolves the active [SplitCockpitMode] from the container width and current [WindowPostureState].
 *
 * Non-foldable devices and flat unfolded devices preserve the existing 840dp wide horizontal split.
 * Separating tabletop and book postures activate split mode regardless of the 840dp threshold.
 */
internal fun resolveSplitCockpitMode(
    availWidthDp: Float,
    posture: WindowPostureState,
): SplitCockpitMode = when {
    posture.isTabletop -> SplitCockpitMode.TABLETOP
    posture.isBook -> SplitCockpitMode.BOOK
    availWidthDp >= WIDE_SPLIT_MIN_WIDTH_DP -> SplitCockpitMode.WIDE_HORIZONTAL
    else -> SplitCockpitMode.NONE
}

/**
 * Converts window-coordinate hinge bounds (`[hingeStartPx, hingeEndPx]`) into local pane sizes
 * for a container starting at [containerOriginPx] with span [containerSizePx].
 *
 * When a flexible foldable reports a zero-thickness crease (`hingeStartPx == hingeEndPx`), the
 * gap is expanded symmetrically around the crease to [minHingeGapPx] so UI chrome stays clear of
 * the fold. Returns `null` if the hinge does not divide the container into two usable panes.
 */
internal fun computeHingeSplitGeometry(
    containerOriginPx: Float,
    containerSizePx: Float,
    hingeStartPx: Float,
    hingeEndPx: Float,
    minHingeGapPx: Float,
    minPaneSizePx: Float = 0f,
): HingeSplitGeometry? {
    if (containerSizePx <= 0f) return null
    val localStart = hingeStartPx - containerOriginPx
    val localEnd = hingeEndPx - containerOriginPx
    val midpoint = (localStart + localEnd) * 0.5f
    if (midpoint <= 0f || midpoint >= containerSizePx) return null

    val rawGap = (localEnd - localStart).coerceAtLeast(0f)
    val effectiveGap = maxOf(rawGap, minHingeGapPx.coerceAtLeast(0f))
    val adjustedStart =
        if (rawGap < effectiveGap) {
            midpoint - effectiveGap * 0.5f
        } else {
            localStart
        }
    val adjustedEnd = adjustedStart + effectiveGap
    val leading = adjustedStart.coerceAtLeast(0f)
    val trailing = (containerSizePx - adjustedEnd).coerceAtLeast(0f)
    val minPane = minPaneSizePx.coerceAtLeast(0f)
    if (leading < minPane || trailing < minPane) return null

    return HingeSplitGeometry(
        leadingSizePx = leading,
        hingeGapPx = (containerSizePx - leading - trailing).coerceAtLeast(0f),
        trailingSizePx = trailing,
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Observes [WindowInfoTracker.windowLayoutInfo] for the hosting [Activity] and emits the
 * classified [WindowPostureState] without triggering activity recreation.
 */
@Composable
internal fun rememberWindowPosture(): WindowPostureState {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val postureFlow =
        remember(activity) {
            if (activity != null) {
                WindowInfoTracker
                    .getOrCreate(activity)
                    .windowLayoutInfo(activity)
                    .map(::classifyWindowLayoutInfo)
                    .catch { emit(WindowPostureState.FLAT) }
            } else {
                flowOf(WindowPostureState.FLAT)
            }
        }
    val posture by postureFlow.collectAsState(initial = WindowPostureState.FLAT)
    return posture
}
