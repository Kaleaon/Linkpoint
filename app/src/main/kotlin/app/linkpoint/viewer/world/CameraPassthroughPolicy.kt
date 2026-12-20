package app.linkpoint.viewer.world

import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.StudioBackdropMode
import com.google.android.filament.SwapChainFlags

/** Camera lens facing for CameraX transparent passthrough preview. */
enum class CameraPassthroughLens {
    REAR,
    FRONT,
    ;

    fun toggled(): CameraPassthroughLens = when (this) {
        REAR -> FRONT
        FRONT -> REAR
    }
}

/** Actionable reason why Camera Passthrough is currently unavailable or paused. */
enum class CameraPassthroughUnavailableReason {
    NONE,
    UNSUPPORTED_BACKEND,
    NO_CAMERA_HARDWARE,
    PERMISSION_DENIED,
    THERMAL_THROTTLED,
}

/** Resolved runtime state for CameraX + transparent Filament passthrough preview. */
data class CameraPassthroughState(
    val requested: Boolean = false,
    val active: Boolean = false,
    val lens: CameraPassthroughLens = CameraPassthroughLens.REAR,
    val unavailableReason: CameraPassthroughUnavailableReason = CameraPassthroughUnavailableReason.NONE,
    val shouldRevertBackdrop: Boolean = false,
)

/**
 * Pure-Kotlin policy and state machine for CameraX + transparent Filament passthrough preview.
 *
 * Guarantees:
 * - Transparent Filament `SwapChainFlags.CONFIG_TRANSPARENT` is only selected when both
 *   [transparentPassthrough] and hardware [translucentBlendSupported] are true; otherwise
 *   `SwapChainFlags.CONFIG_DEFAULT` is preserved (protecting Display P3 and software OpenGL ES).
 * - CameraX is unbound whenever the app pauses (`!isWorldResumed`), enters PiP/external-only mode,
 *   or escalates into severe thermal throttling.
 * - Selecting [StudioBackdropMode.CAMERA_PASSTHROUGH] automatically enables `isolateSelfOnly` when
 *   no specific scene object is already isolated.
 */
object CameraPassthroughPolicy {

    /** Resolve Filament `Engine.createSwapChain` flags for the main window surface. */
    fun resolveSwapChainFlags(
        transparentPassthrough: Boolean,
        translucentBlendSupported: Boolean,
    ): Long = if (transparentPassthrough && translucentBlendSupported) {
        SwapChainFlags.CONFIG_TRANSPARENT
    } else {
        SwapChainFlags.CONFIG_DEFAULT
    }

    /**
     * Resolve updated [CinematicLookSettings] when the user selects [backdrop] in Phototools.
     * Automatically enables [CinematicLookSettings.isolateSelfOnly] when entering
     * [StudioBackdropMode.CAMERA_PASSTHROUGH] and no specific object is currently isolated.
     */
    fun resolveBackdropSelection(
        current: CinematicLookSettings,
        backdrop: StudioBackdropMode,
        hasExplicitObjectIsolation: Boolean,
    ): CinematicLookSettings {
        val nextIsolateSelf = if (backdrop.isTransparentPassthrough && !hasExplicitObjectIsolation) {
            true
        } else {
            current.isolateSelfOnly
        }
        return current.copy(
            studioBackdrop = backdrop,
            isolateSelfOnly = nextIsolateSelf,
        )
    }

    /**
     * Evaluate whether CameraX passthrough should be active, paused, or reverted to the standard
     * opaque backdrop given current hardware, permission, lifecycle, and thermal signals.
     */
    fun resolveState(
        backdrop: StudioBackdropMode,
        rendererSupportsPassthrough: Boolean,
        hasCameraHardware: Boolean,
        hasCameraPermission: Boolean,
        permissionDenied: Boolean,
        isWorldResumed: Boolean,
        isSevereThermal: Boolean,
        isInPip: Boolean,
        externalDisplayOnlyMode: Boolean,
        lens: CameraPassthroughLens,
    ): CameraPassthroughState {
        if (!backdrop.isTransparentPassthrough) {
            return CameraPassthroughState(
                requested = false,
                active = false,
                lens = lens,
                unavailableReason = CameraPassthroughUnavailableReason.NONE,
                shouldRevertBackdrop = false,
            )
        }
        if (!rendererSupportsPassthrough) {
            return CameraPassthroughState(
                requested = true,
                active = false,
                lens = lens,
                unavailableReason = CameraPassthroughUnavailableReason.UNSUPPORTED_BACKEND,
                shouldRevertBackdrop = true,
            )
        }
        if (!hasCameraHardware) {
            return CameraPassthroughState(
                requested = true,
                active = false,
                lens = lens,
                unavailableReason = CameraPassthroughUnavailableReason.NO_CAMERA_HARDWARE,
                shouldRevertBackdrop = true,
            )
        }
        if (!hasCameraPermission) {
            return CameraPassthroughState(
                requested = true,
                active = false,
                lens = lens,
                unavailableReason = if (permissionDenied) {
                    CameraPassthroughUnavailableReason.PERMISSION_DENIED
                } else {
                    CameraPassthroughUnavailableReason.NONE
                },
                shouldRevertBackdrop = permissionDenied,
            )
        }
        if (isSevereThermal) {
            return CameraPassthroughState(
                requested = true,
                active = false,
                lens = lens,
                unavailableReason = CameraPassthroughUnavailableReason.THERMAL_THROTTLED,
                shouldRevertBackdrop = false,
            )
        }
        val lifecycleAllowsCamera = isWorldResumed && !isInPip && !externalDisplayOnlyMode
        return CameraPassthroughState(
            requested = true,
            active = lifecycleAllowsCamera,
            lens = lens,
            unavailableReason = CameraPassthroughUnavailableReason.NONE,
            shouldRevertBackdrop = false,
        )
    }
}
