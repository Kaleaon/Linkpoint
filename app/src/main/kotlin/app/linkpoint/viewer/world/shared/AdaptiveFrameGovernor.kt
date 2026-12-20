package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.ThermalPressure
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Closed-loop adaptive frame-time governor targeting 60 FPS (or 30 FPS when Battery Saver is active)
 * across both OpenGL ES and Filament rendering backends.
 *
 * Uses rolling frame duration EMA with asymmetric hysteresis, proactive thermal pressure, and
 * GPU backpressure so dense clubs/regions gracefully tighten per-frame upload milliseconds,
 * object build bursts, dynamic resolution scale, draw distance, shadows, water refraction,
 * distant particle budgets, LOD factor, and distant J2K wavelet discard bias before dropping
 * frames—and cleanly restore full quality when GPU/CPU and thermal headroom return.
 */
class AdaptiveFrameGovernor(
    private val stepDownThresholdFrames: Int = DEFAULT_STEP_DOWN_FRAMES,
    private val stepUpThresholdFrames: Int = DEFAULT_STEP_UP_FRAMES,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
) {
    enum class BudgetTier(val level: Int, val label: String) {
        FULL(0, "Full"),
        BALANCED(1, "Balanced"),
        CONSERVE(2, "Conserve"),
    }

    data class BudgetSnapshot(
        val tier: BudgetTier,
        val emaFrameTimeMs: Float,
        val targetFrameTimeMs: Float,
        val uploadTimeBudgetNs: Long,
        val maxUploadsPerFrame: Int,
        val maxPreloadUploadsPerFrame: Int,
        val maxUploadBytesPerFrame: Long,
        val maxCreatePerSync: Int,
        val lodScaleMultiplier: Float,
        val maxParticles: Int,
        val particleStepDivisor: Int,
        val distantDiscardBoost: Int,
        val preferCompactOpaqueRgb565: Boolean,
        val predictivePreloadsAllowed: Boolean,
        val dynamicResMaxScale: Float,
        val dynamicResMinScale: Float,
        val drawDistanceScale: Float,
        val sunCascadeReduction: Int,
        val allowSpotShadows: Boolean,
        val allowWaterRefraction: Boolean,
        val allowLocalProbeCapture: Boolean = tier == BudgetTier.FULL,
        val allowPlanarMirrors: Boolean = tier == BudgetTier.FULL,
        val localLightScale: Float = 1.0f,
        val allowProjectorPrefetch: Boolean = true,
        val weatherDropScale: Float = 1.0f,
        val weatherShelterCheckIntervalScale: Float = 1.0f,
        val allowOptionalPostFx: Boolean = tier != BudgetTier.CONSERVE,
        val allowDynamicIblRebuilds: Boolean = tier != BudgetTier.CONSERVE,
        val flexiStepDivisor: Int = when (tier) {
            BudgetTier.FULL -> SharedFlexiblePrimPolicy.FULL_STEP_DIVISOR
            BudgetTier.BALANCED -> SharedFlexiblePrimPolicy.BALANCED_STEP_DIVISOR
            BudgetTier.CONSERVE -> SharedFlexiblePrimPolicy.CONSERVE_STEP_DIVISOR
        },
        val allowSecondaryMaterialMaps: Boolean = tier != BudgetTier.CONSERVE,
        val secondaryMapDimensionDivisor: Int = if (tier == BudgetTier.CONSERVE) {
            RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_DIMENSION_DIVISOR
        } else {
            RenderTierPolicy.STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR
        },
        val secondaryMapMaxDimension: Int = if (tier == BudgetTier.CONSERVE) {
            RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_MAX_DIMENSION
        } else {
            RenderTierPolicy.UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION
        },
        val drawnObjectsScale: Float = 1.0f,
        val avatarComplexityScale: Float = 1.0f,
    ) {
        /**
         * Combine this governor snapshot's budget tier with live Battery Saver, thermal throttling,
         * and GPU load step-down signals into the shared [FilamentPowerLoadPolicy].
         */
        fun toFilamentPowerLoadPolicy(
            batterySaverEnabled: Boolean = false,
            thermalThrottling: Boolean = false,
            gpuOverloaded: Boolean = false,
        ): FilamentPowerLoadPolicy = FilamentRenderPolicy.resolvePowerLoadPolicy(
            batterySaverEnabled = batterySaverEnabled,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
            conserveMode = tier == BudgetTier.CONSERVE,
        )
    }

    @Volatile
    private var activeDeviceTier: DeviceTier = deviceTier

    @Volatile
    private var latestThermalPressure: ThermalPressure = ThermalPressure.NONE

    private val initialTier: BudgetTier
        get() = if (activeDeviceTier == DeviceTier.CONSTRAINED) {
            BudgetTier.BALANCED
        } else {
            BudgetTier.FULL
        }

    private var currentTier: BudgetTier = initialTier
    private var emaFrameMs: Float = 16.0f
    private var overloadedFrames: Int = 0
    private var healthyFrames: Int = 0

    @Volatile var currentSnapshot: BudgetSnapshot = snapshotFor(initialTier, 16.0f, 16.67f)
        private set

    fun reset() {
        val startTier = initialTier
        latestThermalPressure = ThermalPressure.NONE
        currentTier = startTier
        emaFrameMs = 16.0f
        overloadedFrames = 0
        healthyFrames = 0
        currentSnapshot = snapshotFor(startTier, 16.0f, 16.67f)
    }

    /**
     * Updates the active [DeviceTier] at runtime (e.g., after async weak/software GPU detection).
     * Clamps [currentTier] down to [BudgetTier.BALANCED] when transitioning to
     * [DeviceTier.CONSTRAINED] without relaxing [BudgetTier.CONSERVE]. Unchanged tiers are no-ops.
     */
    fun updateDeviceTier(tier: DeviceTier): BudgetSnapshot {
        if (tier == activeDeviceTier) return currentSnapshot
        activeDeviceTier = tier
        if (tier == DeviceTier.CONSTRAINED && currentTier.level < BudgetTier.BALANCED.level) {
            currentTier = BudgetTier.BALANCED
            healthyFrames = 0
        }
        val snap = snapshotFor(currentTier, emaFrameMs, currentSnapshot.targetFrameTimeMs)
        currentSnapshot = snap
        return snap
    }

    /**
     * Record the latest measured frame interval (nanoseconds) against [targetFps] and return the
     * resolved [BudgetSnapshot] for the upcoming frame.
     */
    fun recordFrameTimeNanos(
        frameDurationNanos: Long,
        targetFps: Float,
        batterySaverEnabled: Boolean,
        thermalPressure: ThermalPressure = ThermalPressure.NONE,
        gpuOverloaded: Boolean = false,
        frameSkipped: Boolean = false,
    ): BudgetSnapshot {
        latestThermalPressure = thermalPressure
        val safeTargetFps = targetFps.coerceIn(24f, 144f)
        val targetMs = 1000f / safeTargetFps
        val severeStall = !frameSkipped && frameDurationNanos > MAX_FRAME_SAMPLE_NANOS
        if (!frameSkipped && frameDurationNanos > 0L) {
            val clampedDurationNanos = frameDurationNanos.coerceAtMost(MAX_FRAME_SAMPLE_NANOS)
            val sampleMs = clampedDurationNanos / 1_000_000f
            emaFrameMs = (emaFrameMs * (1f - EMA_ALPHA) + sampleMs * EMA_ALPHA)
                .coerceAtMost(MAX_FRAME_SAMPLE_MS)
        }

        if (batterySaverEnabled || thermalPressure == ThermalPressure.THROTTLING) {
            // In Battery Saver or active thermal throttling, force CONSERVE immediately.
            currentTier = BudgetTier.CONSERVE
            overloadedFrames = 0
            healthyFrames = 0
            val snap = snapshotFor(currentTier, emaFrameMs, targetMs)
            currentSnapshot = snap
            return snap
        }

        val maxAllowedTier = if (
            activeDeviceTier == DeviceTier.CONSTRAINED || thermalPressure == ThermalPressure.ELEVATED
        ) {
            BudgetTier.BALANCED
        } else {
            BudgetTier.FULL
        }

        if (currentTier.level < maxAllowedTier.level) {
            currentTier = maxAllowedTier
            healthyFrames = 0
        }

        // Non-skipped calls with non-positive duration (e.g., thermal-tier syncs) refresh tier
        // ceilings without counting as either a healthy or overloaded frame sample.
        if (!frameSkipped && frameDurationNanos <= 0L) {
            val snap = snapshotFor(currentTier, emaFrameMs, targetMs)
            currentSnapshot = snap
            return snap
        }

        val pressureThresholdMs = targetMs * PRESSURE_RATIO
        val relaxThresholdMs = targetMs * RELAX_RATIO
        val isOverloaded = frameSkipped || severeStall || emaFrameMs > pressureThresholdMs || gpuOverloaded
        val isHealthy = !frameSkipped && !severeStall && emaFrameMs < relaxThresholdMs && !gpuOverloaded

        if (isOverloaded) {
            overloadedFrames++
            healthyFrames = 0
            if (overloadedFrames >= stepDownThresholdFrames && currentTier != BudgetTier.CONSERVE) {
                currentTier = if (currentTier == BudgetTier.FULL) BudgetTier.BALANCED else BudgetTier.CONSERVE
                overloadedFrames = 0
            }
        } else if (isHealthy) {
            healthyFrames++
            overloadedFrames = 0
            if (healthyFrames >= stepUpThresholdFrames && currentTier.level > maxAllowedTier.level) {
                currentTier = if (currentTier == BudgetTier.CONSERVE) BudgetTier.BALANCED else BudgetTier.FULL
                healthyFrames = 0
            }
        } else {
            overloadedFrames = (overloadedFrames - 1).coerceAtLeast(0)
            healthyFrames = (healthyFrames - 1).coerceAtLeast(0)
        }

        val snap = snapshotFor(currentTier, emaFrameMs, targetMs)
        currentSnapshot = snap
        return snap
    }

    private fun snapshotFor(tier: BudgetTier, emaMs: Float, targetMs: Float): BudgetSnapshot = when (tier) {
        BudgetTier.FULL -> BudgetSnapshot(
            tier = tier,
            emaFrameTimeMs = emaMs,
            targetFrameTimeMs = targetMs,
            uploadTimeBudgetNs = 4_000_000L,
            maxUploadsPerFrame = 8,
            maxPreloadUploadsPerFrame = 4,
            maxUploadBytesPerFrame = 4L * 1024L * 1024L,
            maxCreatePerSync = 28,
            lodScaleMultiplier = 1.0f,
            maxParticles = 1536,
            particleStepDivisor = 1,
            distantDiscardBoost = 0,
            preferCompactOpaqueRgb565 = false,
            predictivePreloadsAllowed = true,
            dynamicResMaxScale = 1.0f,
            dynamicResMinScale = 0.70f,
            drawDistanceScale = 1.0f,
            sunCascadeReduction = 0,
            allowSpotShadows = true,
            allowWaterRefraction = true,
            allowLocalProbeCapture = true,
            allowPlanarMirrors = true,
            localLightScale = 1.0f,
            allowProjectorPrefetch = true,
            weatherDropScale = 1.0f,
            weatherShelterCheckIntervalScale = 1.0f,
            allowOptionalPostFx = true,
            allowDynamicIblRebuilds = true,
            flexiStepDivisor = SharedFlexiblePrimPolicy.FULL_STEP_DIVISOR,
            allowSecondaryMaterialMaps = true,
            secondaryMapDimensionDivisor = RenderTierPolicy.STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR,
            secondaryMapMaxDimension = RenderTierPolicy.UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION,
            drawnObjectsScale = 1.0f,
            avatarComplexityScale = 1.0f,
        )

        BudgetTier.BALANCED -> {
            val allowPredictivePreloads =
                activeDeviceTier != DeviceTier.CONSTRAINED && latestThermalPressure == ThermalPressure.NONE
            BudgetSnapshot(
                tier = tier,
                emaFrameTimeMs = emaMs,
                targetFrameTimeMs = targetMs,
                uploadTimeBudgetNs = 1_800_000L,
                maxUploadsPerFrame = 4,
                maxPreloadUploadsPerFrame = if (allowPredictivePreloads) 2 else 0,
                maxUploadBytesPerFrame = 2L * 1024L * 1024L,
                maxCreatePerSync = 14,
                lodScaleMultiplier = 0.84f,
                maxParticles = 768,
                particleStepDivisor = 2,
                distantDiscardBoost = 1,
                preferCompactOpaqueRgb565 = activeDeviceTier == DeviceTier.CONSTRAINED,
                predictivePreloadsAllowed = allowPredictivePreloads,
                dynamicResMaxScale = 0.90f,
                dynamicResMinScale = 0.60f,
                drawDistanceScale = 0.80f,
                sunCascadeReduction = 1,
                allowSpotShadows = false,
                allowWaterRefraction = false,
                allowLocalProbeCapture = false,
                allowPlanarMirrors = false,
                localLightScale = 0.5f,
                allowProjectorPrefetch = true,
                weatherDropScale = 0.5f,
                weatherShelterCheckIntervalScale = 2.0f,
                allowOptionalPostFx = true,
                allowDynamicIblRebuilds = true,
                flexiStepDivisor = SharedFlexiblePrimPolicy.BALANCED_STEP_DIVISOR,
                allowSecondaryMaterialMaps = true,
                secondaryMapDimensionDivisor = RenderTierPolicy.STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR,
                secondaryMapMaxDimension = RenderTierPolicy.UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION,
                drawnObjectsScale = 0.75f,
                avatarComplexityScale = 0.75f,
            )
        }

        BudgetTier.CONSERVE -> BudgetSnapshot(
            tier = tier,
            emaFrameTimeMs = emaMs,
            targetFrameTimeMs = targetMs,
            uploadTimeBudgetNs = 900_000L,
            maxUploadsPerFrame = 2,
            maxPreloadUploadsPerFrame = 0,
            maxUploadBytesPerFrame = 1L * 1024L * 1024L,
            maxCreatePerSync = 8,
            lodScaleMultiplier = 0.68f,
            maxParticles = 384,
            particleStepDivisor = 3,
            distantDiscardBoost = 2,
            preferCompactOpaqueRgb565 = true,
            predictivePreloadsAllowed = false,
            dynamicResMaxScale = 0.72f,
            dynamicResMinScale = 0.50f,
            drawDistanceScale = 0.60f,
            sunCascadeReduction = 2,
            allowSpotShadows = false,
            allowWaterRefraction = false,
            allowLocalProbeCapture = false,
            allowPlanarMirrors = false,
            localLightScale = 0.25f,
            allowProjectorPrefetch = false,
            weatherDropScale = 0.0f,
            weatherShelterCheckIntervalScale = 4.0f,
            allowOptionalPostFx = false,
            allowDynamicIblRebuilds = false,
            flexiStepDivisor = SharedFlexiblePrimPolicy.CONSERVE_STEP_DIVISOR,
            allowSecondaryMaterialMaps = false,
            secondaryMapDimensionDivisor = RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_DIMENSION_DIVISOR,
            secondaryMapMaxDimension = RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_MAX_DIMENSION,
            drawnObjectsScale = 0.50f,
            avatarComplexityScale = 0.50f,
        )
    }

    companion object {
        const val EMA_ALPHA = 0.14f
        const val PRESSURE_RATIO = 1.08f
        const val RELAX_RATIO = 0.78f
        const val DEFAULT_STEP_DOWN_FRAMES = 10
        const val DEFAULT_STEP_UP_FRAMES = 45
        const val MAX_FRAME_SAMPLE_NANOS = 250_000_000L
        const val MAX_FRAME_SAMPLE_MS = 250f
        private const val INTEGER_DIVISOR_EPSILON = 0.05f

        /**
         * Returns the maximum healthy presented-frame interval (nanoseconds) before flagging a
         * missed V-Sync deadline.
         *
         * When [targetFps] is an integer divisor of [displayRefreshHz] (or [displayRefreshHz] is
         * unspecified / at or below [targetFps]), returns `targetIntervalNanos +
         * FRAME_PACING_TOLERANCE_NS`. For non-divisor caps (such as 24 FPS or 45 FPS on a 60 Hz
         * panel), expands the threshold to `ceil(displayRefreshHz / targetFps)` display refresh
         * periods plus [AdaptiveVSyncController.FRAME_PACING_TOLERANCE_NS] so healthy Choreographer
         * pulldown beats (e.g., 33.3 ms / 50.0 ms at 24 FPS on 60 Hz) do not trigger false misses.
         */
        fun presentedDeadlineThresholdNanos(
            targetFps: Float,
            displayRefreshHz: Float = 0f,
        ): Long {
            val safeTargetFps = targetFps.coerceIn(24f, 144f)
            val targetIntervalNanos = (1_000_000_000.0 / safeTargetFps).toLong()
            val toleranceNanos = AdaptiveVSyncController.FRAME_PACING_TOLERANCE_NS
            if (!displayRefreshHz.isFinite() || displayRefreshHz <= 0f) {
                return targetIntervalNanos + toleranceNanos
            }
            val safeRefreshHz = AdaptiveVSyncController.sanitizeRefreshHz(displayRefreshHz)
            if (safeRefreshHz <= safeTargetFps + 0.5f) {
                return targetIntervalNanos + toleranceNanos
            }
            val ratio = safeRefreshHz / safeTargetFps
            val nearestDivisor = ratio.roundToInt()
            if (abs(ratio - nearestDivisor) <= INTEGER_DIVISOR_EPSILON) {
                return targetIntervalNanos + toleranceNanos
            }
            val maxPulldownVsyncs = ceil(ratio.toDouble()).toLong().coerceAtLeast(1L)
            val maxPulldownIntervalNanos = (maxPulldownVsyncs * 1_000_000_000.0 / safeRefreshHz).toLong()
            return maxOf(targetIntervalNanos, maxPulldownIntervalNanos) + toleranceNanos
        }

        /**
         * Combines main-thread CPU [workNanos], swap-buffer GPU backpressure [gpuWaitNanos] (when
         * [swapInterval] `<= 1`), and the wall-clock [presentedIntervalNanos] between consecutive
         * accepted frames. On-target V-Sync intervals within [presentedDeadlineThresholdNanos]
         * return `workNanos + countedGpuWaitNanos` so V-Sync idle wait does not block recovery;
         * missed V-Sync deadlines return `maxOf(measuredWorkNanos, presentedIntervalNanos)` so GPU
         * stalls drive governor step-down.
         */
        fun effectiveFrameDurationNanos(
            workNanos: Long,
            presentedIntervalNanos: Long,
            targetFps: Float,
            gpuWaitNanos: Long = 0L,
            displayRefreshHz: Float = 0f,
            swapInterval: Int = 1,
        ): Long {
            val safeWork = workNanos.coerceAtLeast(0L)
            val countedGpuWait = if (swapInterval <= 1) gpuWaitNanos.coerceAtLeast(0L) else 0L
            val measuredWorkNanos = safeWork + countedGpuWait
            if (presentedIntervalNanos <= 0L) return measuredWorkNanos
            val deadlineThresholdNanos = presentedDeadlineThresholdNanos(
                targetFps = targetFps,
                displayRefreshHz = displayRefreshHz,
            )
            return if (presentedIntervalNanos > deadlineThresholdNanos) {
                maxOf(measuredWorkNanos, presentedIntervalNanos)
            } else {
                measuredWorkNanos
            }
        }
    }
}
