package app.linkpoint.viewer.world.gles

import app.linkpoint.viewer.world.WorldRenderOptimization.RenderResolutionProfile
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin render-scale quantization and cooldown controller for OpenGL ES 3.0 offscreen
 * scaled-scene rendering.
 *
 * Keeps FBO dimensions snapped to a small discrete ladder with hysteresis and a minimum cooldown
 * window so GPU drivers are not stalled by per-frame FBO reallocations during transient load
 * fluctuations, while still responding immediately to ES 2.0 / broken-FBO fallbacks and explicit
 * mode switches (Battery Saver, Picture-in-Picture, or dynamic resolution toggle).
 */
internal class GlesRenderScaleController(
    private val minTransitionCooldownNanos: Long = DEFAULT_TRANSITION_COOLDOWN_NANOS,
) {
    private var currentScale: Float = 1.0f
    private var lastTransitionNanos: Long = 0L
    private var hasTransitioned: Boolean = false

    val activeScale: Float get() = currentScale

    fun reset() {
        currentScale = 1.0f
        lastTransitionNanos = 0L
        hasTransitioned = false
    }

    /**
     * Resolve and optionally transition the active render scale for the upcoming frame.
     */
    fun update(
        profile: RenderResolutionProfile,
        isEs3: Boolean,
        fboBroken: Boolean,
        emaFrameTimeMs: Float,
        targetFrameTimeMs: Float,
        nowNanos: Long,
        forceImmediate: Boolean = false,
    ): Float {
        if (!isEs3 || fboBroken) {
            if (currentScale != 1.0f) {
                currentScale = 1.0f
                lastTransitionNanos = nowNanos
                hasTransitioned = true
            }
            return 1.0f
        }

        val rawTarget = resolveTargetScale(
            profile = profile,
            isEs3 = true,
            fboBroken = false,
            emaFrameTimeMs = emaFrameTimeMs,
            targetFrameTimeMs = targetFrameTimeMs,
        )
        val quantizedTarget = quantizeScale(rawTarget)

        if (abs(quantizedTarget - currentScale) < 0.001f) {
            return currentScale
        }

        val exceedsProfileCeiling = currentScale > profile.maxScale + 0.001f
        if (!forceImmediate && !exceedsProfileCeiling && abs(rawTarget - currentScale) < HYSTERESIS_BAND) {
            return currentScale
        }

        if (!forceImmediate && hasTransitioned) {
            val elapsedNanos = nowNanos - lastTransitionNanos
            if (elapsedNanos in 0L until minTransitionCooldownNanos) {
                return currentScale
            }
        }

        currentScale = quantizedTarget
        lastTransitionNanos = nowNanos
        hasTransitioned = true
        return currentScale
    }

    companion object {
        const val MIN_SCALE: Float = 0.50f
        const val MAX_SCALE: Float = 1.00f
        const val HYSTERESIS_BAND: Float = 0.03f
        const val LOAD_PRESSURE_RATIO: Float = 1.08f
        const val DEFAULT_TRANSITION_COOLDOWN_NANOS: Long = 500_000_000L

        /**
         * Discrete linear render-scale ladder aligned with [app.linkpoint.viewer.world.WorldRenderOptimization]
         * and [app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor] profile caps.
         */
        val DISCRETE_SCALE_STEPS: FloatArray = floatArrayOf(0.50f, 0.65f, 0.72f, 0.80f, 0.90f, 1.00f)

        fun quantizeScale(rawScale: Float): Float {
            val clamped = rawScale.coerceIn(MIN_SCALE, MAX_SCALE)
            var best = DISCRETE_SCALE_STEPS[0]
            var bestDist = abs(clamped - best)
            for (i in 1 until DISCRETE_SCALE_STEPS.size) {
                val candidate = DISCRETE_SCALE_STEPS[i]
                val dist = abs(clamped - candidate)
                if (dist < bestDist) {
                    best = candidate
                    bestDist = dist
                }
            }
            return best
        }

        fun resolveTargetScale(
            profile: RenderResolutionProfile,
            isEs3: Boolean,
            fboBroken: Boolean,
            emaFrameTimeMs: Float,
            targetFrameTimeMs: Float,
        ): Float {
            if (!isEs3 || fboBroken || !profile.enabled) return MAX_SCALE
            val maxScale = profile.maxScale.coerceIn(MIN_SCALE, MAX_SCALE)
            val minScale = profile.minScale.coerceIn(MIN_SCALE, maxScale)
            if (emaFrameTimeMs > 0f && targetFrameTimeMs > 0f && emaFrameTimeMs > targetFrameTimeMs * LOAD_PRESSURE_RATIO) {
                // Fragment fill-rate scales quadratically with linear render scale.
                val loadScale = sqrt(targetFrameTimeMs / emaFrameTimeMs).coerceIn(minScale, maxScale)
                return minOf(maxScale, loadScale)
            }
            return maxScale
        }

        fun scaledDimensions(
            nativeWidth: Int,
            nativeHeight: Int,
            scale: Float,
        ): Pair<Int, Int> {
            val safeW = nativeWidth.coerceAtLeast(1)
            val safeH = nativeHeight.coerceAtLeast(1)
            if (scale >= 0.999f) return safeW to safeH
            val clampedScale = scale.coerceIn(MIN_SCALE, MAX_SCALE)
            val minW = minOf(16, safeW)
            val minH = minOf(16, safeH)
            val rawW = (safeW * clampedScale).roundToInt()
            val rawH = (safeH * clampedScale).roundToInt()
            val evenW = if (rawW >= 2) rawW and 1.inv() else rawW
            val evenH = if (rawH >= 2) rawH and 1.inv() else rawH
            return evenW.coerceIn(minW, safeW) to evenH.coerceIn(minH, safeH)
        }
    }
}
