package app.linkpoint.viewer.world.shared

import android.os.Build
import android.view.Surface
import app.linkpoint.viewer.world.VSyncDecision

/** Shared Android `Surface.setFrameRate` applier with cached hint guards and API 30/31+ dispatch. */
class SharedSurfaceFrameRateApplier {
    private var appliedRate: Float = -1f
    private var appliedFixedCompat: Boolean = false

    fun reset() {
        appliedRate = -1f
        appliedFixedCompat = false
    }

    fun apply(surface: Surface?, decision: VSyncDecision) {
        if (surface == null || !surface.isValid || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val compat = if (decision.fixedSourceCompatibility) {
            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
        } else {
            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
        }
        applyInternal(
            surfaceValid = true,
            sdkInt = Build.VERSION.SDK_INT,
            decision = decision,
            onApi30 = { rate, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) surface.setFrameRate(rate, compat) },
            onApi31 = { rate, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(rate, compat, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                }
            },
        )
    }

    internal fun applyInternal(
        surfaceValid: Boolean,
        sdkInt: Int,
        decision: VSyncDecision,
        onApi30: (Float, Boolean) -> Unit,
        onApi31: (Float, Boolean) -> Unit,
    ) {
        if (!surfaceValid || sdkInt < Build.VERSION_CODES.R) return
        if (appliedRate == decision.surfaceFrameRateHint && appliedFixedCompat == decision.fixedSourceCompatibility) return
        val _ = runCatching {
            if (sdkInt >= Build.VERSION_CODES.S) {
                onApi31(decision.surfaceFrameRateHint, decision.fixedSourceCompatibility)
            } else {
                onApi30(decision.surfaceFrameRateHint, decision.fixedSourceCompatibility)
            }
            appliedRate = decision.surfaceFrameRateHint
            appliedFixedCompat = decision.fixedSourceCompatibility
        }
    }
}
