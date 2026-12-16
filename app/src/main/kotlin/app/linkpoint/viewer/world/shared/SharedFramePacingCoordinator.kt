package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.DevicePowerState
import app.linkpoint.viewer.world.DisplayPowerTelemetry
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.ThermalHeadroomTier
import app.linkpoint.viewer.world.ThermalPressure
import app.linkpoint.viewer.world.VSyncDecision
import app.linkpoint.viewer.world.VSyncMode

/**
 * Pure-Kotlin coordinator shared by both Filament (`WorldRenderer`) and OpenGL ES
 * (`GlesWorldRenderer`) backends to own adaptive V-Sync decisions, frame-time budgeting,
 * display/power/thermal telemetry synchronization, and consecutive presented-frame timing.
 *
 * Keeps zero Android or Filament native dependencies so all pacing, thermal, battery-saver,
 * and hysteresis transitions are deterministically verifiable in JVM unit tests.
 */
class SharedFramePacingCoordinator(
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    val vsyncController: AdaptiveVSyncController = AdaptiveVSyncController(),
    val frameGovernor: AdaptiveFrameGovernor = AdaptiveFrameGovernor(deviceTier = deviceTier),
) {
    /**
     * Dirty flags and resolved state returned by [syncDisplayTelemetry].
     */
    data class TelemetrySyncResult(
        val telemetryChanged: Boolean = false,
        val displayInfoDirty: Boolean = false,
        val vsyncDirty: Boolean = false,
        val renderScaleDirty: Boolean = false,
        val shadowsDirty: Boolean = false,
        val postProcessingDirty: Boolean = false,
        val budgetTierChanged: Boolean = false,
        val decision: VSyncDecision,
        val budget: AdaptiveFrameGovernor.BudgetSnapshot,
    )

    /**
     * Dirty flags and resolved budget returned by [updateDeviceTier].
     */
    data class DeviceTierUpdateResult(
        val tierChanged: Boolean = false,
        val renderScaleDirty: Boolean = false,
        val shadowsDirty: Boolean = false,
        val postProcessingDirty: Boolean = false,
        val budgetTierChanged: Boolean = false,
        val budget: AdaptiveFrameGovernor.BudgetSnapshot,
    )

    /**
     * Dirty flags and measured frame timing returned by [recordRenderedFrame] or [recordSkippedFrame].
     */
    data class FrameCompletionResult(
        val presentedIntervalNanos: Long,
        val effectiveFrameDurationNanos: Long,
        val adpfCpuDurationNanos: Long = 0L,
        val adpfGpuDurationNanos: Long = 0L,
        val adpfTotalDurationNanos: Long = 0L,
        val deadlineMissed: Boolean,
        val vsyncDirty: Boolean,
        val renderScaleDirty: Boolean,
        val shadowsDirty: Boolean,
        val postProcessingDirty: Boolean,
        val budgetTierChanged: Boolean,
        val budget: AdaptiveFrameGovernor.BudgetSnapshot,
    )

    @Volatile var currentVSyncDecision: VSyncDecision = vsyncController.resolve(
        mode = VSyncMode.DEFAULT,
        displayRefreshHz = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
        power = DevicePowerState(),
    )
        private set

    @Volatile var currentDeviceTier: DeviceTier = deviceTier
        private set

    @Volatile var currentBudget: AdaptiveFrameGovernor.BudgetSnapshot = frameGovernor.currentSnapshot
        private set

    var appliedDisplayTelemetry: DisplayPowerTelemetry? = null
        private set

    var appliedThermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL
        private set

    /**
     * Unified Battery Saver state combining the in-app toggle, Android OS Battery Saver
     * (`osPowerSaveMode`), and `telemetry.powerState.appBatterySaver`.
     */
    @Volatile var effectiveBatterySaver: Boolean = false
        private set

    private var appliedBatterySaverEnabled: Boolean = false

    @Volatile var lastRenderedFrameNanos: Long = 0L

    @Volatile var lastPresentedFrameNanos: Long = 0L
        private set

    private var lastPresentedUsedTargetTimestamp: Boolean = false

    /** True when [vsyncController] has stepped down due to sustained GPU or deadline-miss load. */
    val isGpuOverloaded: Boolean
        get() = vsyncController.isSteppedDownForLoad

    /**
     * Updates the active [DeviceTier] at runtime, clamping [frameGovernor] down to
     * [AdaptiveFrameGovernor.BudgetTier.BALANCED] on [DeviceTier.CONSTRAINED] and returning dirty
     * flags for render scale, shadows, and post-processing. Unchanged tiers are no-ops.
     */
    fun updateDeviceTier(tier: DeviceTier): DeviceTierUpdateResult {
        if (tier == currentDeviceTier) {
            return DeviceTierUpdateResult(budget = currentBudget)
        }
        currentDeviceTier = tier
        val previousTier = currentBudget.tier
        val nextBudget = frameGovernor.updateDeviceTier(tier)
        currentBudget = nextBudget
        val budgetTierChanged = nextBudget.tier != previousTier
        return DeviceTierUpdateResult(
            tierChanged = true,
            renderScaleDirty = true,
            shadowsDirty = true,
            postProcessingDirty = true,
            budgetTierChanged = budgetTierChanged,
            budget = nextBudget,
        )
    }

    /**
     * Pure Choreographer frame gate delegating to [AdaptiveVSyncController.shouldRenderFrame].
     */
    fun shouldRenderFrame(
        frameTimeNanos: Long,
        capturingCubemap: Boolean = false,
    ): Boolean = AdaptiveVSyncController.shouldRenderFrame(
        frameTimeNanos = frameTimeNanos,
        lastRenderedFrameNanos = lastRenderedFrameNanos,
        decision = currentVSyncDecision,
        capturingCubemap = capturingCubemap,
    )

    /**
     * Synchronizes full [DisplayPowerTelemetry] and [ThermalHeadroomTier] changes, resolves the
     * active [VSyncDecision], immediately refreshes [frameGovernor] on power or thermal transitions,
     * and returns dirty flags for V-Sync, render scale, shadows, and post-processing.
     */
    fun syncDisplayTelemetry(
        telemetry: DisplayPowerTelemetry,
        vsyncMode: VSyncMode,
        frameRateCap: FrameRateCap,
        batterySaverEnabled: Boolean,
        forceSync: Boolean = false,
    ): TelemetrySyncResult {
        val telemetryChanged = telemetry != appliedDisplayTelemetry
        val batteryFlagChanged = batterySaverEnabled != appliedBatterySaverEnabled
        if (!telemetryChanged && !batteryFlagChanged && !forceSync) {
            return TelemetrySyncResult(
                decision = currentVSyncDecision,
                budget = currentBudget,
            )
        }

        val previousTelemetry = appliedDisplayTelemetry
        val nextEffectiveBatterySaver = resolveEffectiveBatterySaver(batterySaverEnabled, telemetry)
        val effectiveBatterySaverChanged = nextEffectiveBatterySaver != effectiveBatterySaver
        if (effectiveBatterySaverChanged) {
            effectiveBatterySaver = nextEffectiveBatterySaver
        }
        val powerConstraintChanged =
            previousTelemetry == null ||
                batteryFlagChanged ||
                effectiveBatterySaverChanged ||
                telemetry.powerState.osPowerSaveMode != previousTelemetry.powerState.osPowerSaveMode ||
                telemetry.powerState.appBatterySaver != previousTelemetry.powerState.appBatterySaver ||
                telemetry.powerState.thermalThrottling != previousTelemetry.powerState.thermalThrottling ||
                telemetry.powerState.gameMode != previousTelemetry.powerState.gameMode
        val colorOrPowerChanged =
            powerConstraintChanged ||
                telemetry.isWideColorGamut != previousTelemetry.isWideColorGamut

        val thermalTier = telemetry.powerState.thermalTier
        val thermalTierChanged = thermalTier != appliedThermalTier
        if (thermalTierChanged) {
            appliedThermalTier = thermalTier
        }
        if (telemetryChanged) {
            appliedDisplayTelemetry = telemetry
        }
        appliedBatterySaverEnabled = batterySaverEnabled

        val decision = vsyncController.resolve(
            mode = vsyncMode,
            displayRefreshHz = telemetry.refreshRateHz,
            power = telemetry.powerState,
            userFrameRateCap = frameRateCap,
        )
        val previousDecision = currentVSyncDecision
        val decisionChanged = decision != previousDecision || forceSync
        if (decisionChanged) {
            currentVSyncDecision = decision
            if (decision.targetFps != previousDecision.targetFps ||
                decision.vsyncInterval != previousDecision.vsyncInterval
            ) {
                lastPresentedFrameNanos = 0L
                lastPresentedUsedTargetTimestamp = false
            }
        }

        var budgetTierChanged = false
        if (thermalTierChanged || powerConstraintChanged) {
            val previousTier = currentBudget.tier
            val nextBudget = frameGovernor.recordFrameTimeNanos(
                frameDurationNanos = 0L,
                targetFps = currentVSyncDecision.targetFps,
                batterySaverEnabled = effectiveBatterySaver,
                thermalPressure = telemetry.powerState.thermalPressure,
                gpuOverloaded = vsyncController.isSteppedDownForLoad,
            )
            currentBudget = nextBudget
            budgetTierChanged = nextBudget.tier != previousTier
        }

        return TelemetrySyncResult(
            telemetryChanged = telemetryChanged,
            displayInfoDirty = telemetryChanged,
            vsyncDirty = decisionChanged,
            renderScaleDirty = thermalTierChanged || powerConstraintChanged || budgetTierChanged,
            shadowsDirty = thermalTierChanged || powerConstraintChanged || budgetTierChanged,
            postProcessingDirty = thermalTierChanged || colorOrPowerChanged || budgetTierChanged,
            budgetTierChanged = budgetTierChanged,
            decision = currentVSyncDecision,
            budget = currentBudget,
        )
    }

    /**
     * Records a completed rendered frame, computes [FrameCompletionResult.presentedIntervalNanos]
     * from consecutive presented timestamps, feeds GPU/deadline health into [vsyncController],
     * computes [AdaptiveFrameGovernor.effectiveFrameDurationNanos], and updates [frameGovernor].
     *
     * Pass [explicitGpuFallenBehind] on Filament (from `renderer.hasGpuFallenBehind()`); leave it
     * `null` on OpenGL ES to detect deadline misses from [workNanos] and `presentedIntervalNanos`.
     */
    fun recordRenderedFrame(
        frameTimeNanos: Long,
        workNanos: Long,
        batterySaverEnabled: Boolean,
        thermalPressure: ThermalPressure,
        capturingCubemap: Boolean = false,
        explicitGpuFallenBehind: Boolean? = null,
        targetFps: Float = currentVSyncDecision.targetFps,
        gpuWaitNanos: Long = 0L,
        presentationTimeNanos: Long? = null,
    ): FrameCompletionResult {
        val presentedIntervalNanos = if (capturingCubemap) {
            lastPresentedFrameNanos = 0L
            lastPresentedUsedTargetTimestamp = false
            0L
        } else {
            val useTargetTimestamp = presentationTimeNanos != null && presentationTimeNanos > 0L
            val presentedTimestampNanos = if (useTargetTimestamp) presentationTimeNanos else frameTimeNanos
            val previousPresented = lastPresentedFrameNanos
            val previousUsedTarget = lastPresentedUsedTargetTimestamp
            lastPresentedFrameNanos = presentedTimestampNanos
            lastPresentedUsedTargetTimestamp = useTargetTimestamp
            if (previousPresented > 0L &&
                previousUsedTarget == useTargetTimestamp &&
                presentedTimestampNanos > previousPresented
            ) {
                presentedTimestampNanos - previousPresented
            } else {
                0L
            }
        }

        val safeWorkNanos = workNanos.coerceAtLeast(0L)
        val safeGpuWaitNanos = gpuWaitNanos.coerceAtLeast(0L)
        val safeTargetFps = targetFps.coerceIn(24f, 144f)
        val targetIntervalNanos = (1_000_000_000.0 / safeTargetFps).toLong()
        val deadlineThresholdNanos = targetIntervalNanos + AdaptiveVSyncController.FRAME_PACING_TOLERANCE_NS
        val deadlineMissed = presentedIntervalNanos > deadlineThresholdNanos || safeWorkNanos > deadlineThresholdNanos
        val gpuFallenBehind = explicitGpuFallenBehind ?: deadlineMissed

        val effectiveBatterySaver = resolveEffectiveBatterySaver(batterySaverEnabled, appliedDisplayTelemetry)
        val vsyncTransitioned = if (!effectiveBatterySaver && !capturingCubemap) {
            vsyncController.recordFrameHealth(gpuFallenBehind)
        } else {
            false
        }

        val effectiveFrameDurationNanos = AdaptiveFrameGovernor.effectiveFrameDurationNanos(
            workNanos = safeWorkNanos,
            presentedIntervalNanos = presentedIntervalNanos,
            targetFps = targetFps,
        )

        val adpfCpuDurationNanos = safeWorkNanos
        val backpressureActive = (explicitGpuFallenBehind == true) || deadlineMissed
        val baseTotalNanos = maxOf(effectiveFrameDurationNanos, safeWorkNanos + safeGpuWaitNanos)
        val adpfTotalDurationNanos = if (backpressureActive) {
            val backpressureFloorNanos = maxOf(deadlineThresholdNanos, (targetIntervalNanos * 5L) / 4L)
            maxOf(baseTotalNanos, backpressureFloorNanos)
        } else {
            baseTotalNanos
        }
        val adpfGpuDurationNanos = maxOf(
            safeGpuWaitNanos,
            (adpfTotalDurationNanos - adpfCpuDurationNanos).coerceAtLeast(0L),
        )

        val previousTier = currentBudget.tier
        val nextBudget = frameGovernor.recordFrameTimeNanos(
            frameDurationNanos = effectiveFrameDurationNanos,
            targetFps = targetFps,
            batterySaverEnabled = effectiveBatterySaver,
            thermalPressure = thermalPressure,
            gpuOverloaded = vsyncController.isSteppedDownForLoad,
            frameSkipped = false,
        )
        currentBudget = nextBudget
        val budgetTierChanged = nextBudget.tier != previousTier

        return FrameCompletionResult(
            presentedIntervalNanos = presentedIntervalNanos,
            effectiveFrameDurationNanos = effectiveFrameDurationNanos,
            adpfCpuDurationNanos = adpfCpuDurationNanos,
            adpfGpuDurationNanos = adpfGpuDurationNanos,
            adpfTotalDurationNanos = adpfTotalDurationNanos,
            deadlineMissed = deadlineMissed,
            vsyncDirty = vsyncTransitioned,
            renderScaleDirty = budgetTierChanged,
            shadowsDirty = vsyncTransitioned || budgetTierChanged,
            postProcessingDirty = vsyncTransitioned || budgetTierChanged,
            budgetTierChanged = budgetTierChanged,
            budget = nextBudget,
        )
    }

    /**
     * Records a skipped frame when the backend declines `beginFrame` due to GPU backpressure.
     */
    fun recordSkippedFrame(
        batterySaverEnabled: Boolean,
        thermalPressure: ThermalPressure,
        capturingCubemap: Boolean = false,
        targetFps: Float = currentVSyncDecision.targetFps,
        workNanos: Long = 0L,
    ): FrameCompletionResult {
        if (capturingCubemap) {
            lastPresentedFrameNanos = 0L
            lastPresentedUsedTargetTimestamp = false
        }
        val safeWorkNanos = workNanos.coerceAtLeast(0L)
        val safeTargetFps = targetFps.coerceIn(24f, 144f)
        val targetIntervalNanos = (1_000_000_000.0 / safeTargetFps).toLong()
        val deadlineThresholdNanos = targetIntervalNanos + AdaptiveVSyncController.FRAME_PACING_TOLERANCE_NS
        val adpfCpuDurationNanos = safeWorkNanos
        val adpfTotalDurationNanos = maxOf(
            safeWorkNanos,
            deadlineThresholdNanos,
            (targetIntervalNanos * 5L) / 4L,
        )
        val adpfGpuDurationNanos = (adpfTotalDurationNanos - adpfCpuDurationNanos).coerceAtLeast(0L)

        val effectiveBatterySaver = resolveEffectiveBatterySaver(batterySaverEnabled, appliedDisplayTelemetry)
        val vsyncTransitioned = if (!effectiveBatterySaver && !capturingCubemap) {
            vsyncController.recordFrameHealth(true)
        } else {
            false
        }
        val previousTier = currentBudget.tier
        val nextBudget = frameGovernor.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = targetFps,
            batterySaverEnabled = effectiveBatterySaver,
            thermalPressure = thermalPressure,
            gpuOverloaded = vsyncController.isSteppedDownForLoad,
            frameSkipped = !capturingCubemap,
        )
        currentBudget = nextBudget
        val budgetTierChanged = nextBudget.tier != previousTier

        return FrameCompletionResult(
            presentedIntervalNanos = 0L,
            effectiveFrameDurationNanos = 0L,
            adpfCpuDurationNanos = adpfCpuDurationNanos,
            adpfGpuDurationNanos = adpfGpuDurationNanos,
            adpfTotalDurationNanos = adpfTotalDurationNanos,
            deadlineMissed = true,
            vsyncDirty = vsyncTransitioned,
            renderScaleDirty = budgetTierChanged,
            shadowsDirty = vsyncTransitioned || budgetTierChanged,
            postProcessingDirty = vsyncTransitioned || budgetTierChanged,
            budgetTierChanged = budgetTierChanged,
            budget = nextBudget,
        )
    }

    /**
     * Resets presentation timestamps and/or load hysteresis on lifecycle boundaries (`start()`,
     * `stop()`, surface loss, EGL context loss, or V-Sync mode changes).
     *
     * Returns `true` if [vsyncController] was previously stepped down for load and was cleared.
     */
    fun resetOnLifecycleTransition(
        resetRenderedTimestamp: Boolean = true,
        resetLoadState: Boolean = true,
    ): Boolean {
        if (resetRenderedTimestamp) {
            lastRenderedFrameNanos = 0L
        }
        lastPresentedFrameNanos = 0L
        lastPresentedUsedTargetTimestamp = false
        return if (resetLoadState) {
            resetLoadState()
        } else {
            false
        }
    }

    /** Clears only [lastPresentedFrameNanos] (e.g., on surface resize, missing swapchain, or cubemap override). */
    fun resetPresentedTimestamp() {
        lastPresentedFrameNanos = 0L
        lastPresentedUsedTargetTimestamp = false
    }

    /** Clears [vsyncController] load hysteresis and returns whether it was stepped down prior to reset. */
    fun resetLoadState(): Boolean {
        val wasSteppedDown = vsyncController.isSteppedDownForLoad
        vsyncController.resetLoadState()
        return wasSteppedDown
    }

    private fun resolveEffectiveBatterySaver(
        batterySaverEnabled: Boolean,
        telemetry: DisplayPowerTelemetry?,
    ): Boolean = batterySaverEnabled ||
        (telemetry?.powerState?.osPowerSaveMode == true) ||
        (telemetry?.powerState?.appBatterySaver == true) ||
        (telemetry?.powerState?.isGameModeBattery == true)
}
