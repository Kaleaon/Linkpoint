package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_BALANCED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_CONSTRAINED_BALANCED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_CONSTRAINED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_FULL_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_MAX_STALE_FRAMES
import app.linkpoint.viewer.world.gles.GlesEglStatus
import app.linkpoint.viewer.world.gles.GlesPresentationPacingPolicy
import app.linkpoint.viewer.world.gles.GlesRenderScaleController
import app.linkpoint.viewer.world.gles.isGlesOptionalPostAllowed
import app.linkpoint.viewer.world.gles.recordGlesSurfaceErrorSkippedFrame
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowMapSize
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowMotionCadence
import app.linkpoint.viewer.world.gles.resolveGlesSurfaceScale
import app.linkpoint.viewer.world.gles.shouldRedrawGlesSunShadowMap
import app.linkpoint.viewer.world.gles.shouldRenderGlesSunShadowMap
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import app.linkpoint.viewer.world.shared.FramePacingTelemetry
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [SharedFramePacingCoordinator] and OpenGL ES budget/overload pass gates.
 */
class SharedFramePacingCoordinatorTest {
    private fun createCoordinator(
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        stepDownBehindFrames: Int = 3,
        stepUpHealthyFrames: Int = 5,
        stepDownThresholdFrames: Int = 3,
        stepUpThresholdFrames: Int = 5,
    ): SharedFramePacingCoordinator = SharedFramePacingCoordinator(
        deviceTier = deviceTier,
        vsyncController = AdaptiveVSyncController(
            stepDownBehindFrames = stepDownBehindFrames,
            stepUpHealthyFrames = stepUpHealthyFrames,
            healthWindowFrames = 12,
            minWindowSamples = 8,
            stepDownDropRatio = 0.50f,
            stepUpMaxDropRatio = 0.20f,
        ),
        frameGovernor = AdaptiveFrameGovernor(
            stepDownThresholdFrames = stepDownThresholdFrames,
            stepUpThresholdFrames = stepUpThresholdFrames,
            deviceTier = deviceTier,
        ),
    )

    @Test
    fun `OpenGL ES deadline misses step down governor and V-Sync, and on-target V-Sync waits recover to FULL`() {
        val coordinator = createCoordinator()
        val fixed60Hz = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val initialSync = coordinator.syncDisplayTelemetry(
            telemetry = fixed60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(60f, initialSync.decision.targetFps, 0.01f)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        // Baseline frame establishes lastPresentedFrameNanos.
        var nowNs = 1_000_000_000L
        val fastCpuWorkNs = 5_000_000L // 5 ms CPU work (< RELAX_RATIO * 16.67 ms = 13 ms)
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = fastCpuWorkNs,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )

        // Sustained GPU stalls: fast CPU work before swapBuffersStatus(), but presented intervals
        // miss the 60 Hz deadline (33.3 ms > 16.67 ms + 2 ms tolerance).
        var sawVsyncStepDown = false
        var sawConserve = false
        repeat(12) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = fastCpuWorkNs,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
            assertTrue("Missed V-Sync deadline should be flagged", result.deadlineMissed)
            assertEquals(33_333_333L, result.effectiveFrameDurationNanos)
            if (result.vsyncDirty && coordinator.isGpuOverloaded) {
                sawVsyncStepDown = true
            }
            if (result.budget.tier == BudgetTier.CONSERVE) {
                sawConserve = true
            }
        }
        assertTrue("Expected AdaptiveVSyncController to step down for load", sawVsyncStepDown)
        assertTrue("Expected AdaptiveVSyncController.isSteppedDownForLoad to be true", coordinator.isGpuOverloaded)
        assertTrue("Expected AdaptiveFrameGovernor to step down to CONSERVE", sawConserve)
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)
        assertFalse(coordinator.currentBudget.allowOptionalPostFx)
        assertTrue(coordinator.currentBudget.sunCascadeReduction >= 2)

        // Sync after V-Sync load step-down caps target FPS to 30 FPS on 60 Hz.
        val steppedDownSync = coordinator.syncDisplayTelemetry(
            telemetry = fixed60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(30f, steppedDownSync.decision.targetFps, 0.01f)
        assertEquals(2, steppedDownSync.decision.vsyncInterval)
        assertEquals("Target FPS change must reset presented timestamp", 0L, coordinator.lastPresentedFrameNanos)

        // Healthy frames at on-target 30 FPS intervals (33.33 ms) with fast 5 ms CPU work:
        // effectiveFrameDurationNanos excludes V-Sync idle wait so V-Sync recovers first, then
        // governor steps CONSERVE -> BALANCED -> FULL.
        var sawVsyncRecovery = false
        var sawBalancedRecovery = false
        repeat(30) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = fastCpuWorkNs,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
            assertFalse("On-target V-Sync interval should not be marked as deadline miss", result.deadlineMissed)
            assertEquals(fastCpuWorkNs, result.effectiveFrameDurationNanos)
            if (result.vsyncDirty && !coordinator.isGpuOverloaded) {
                sawVsyncRecovery = true
            }
            if (result.budget.tier == BudgetTier.BALANCED) {
                sawBalancedRecovery = true
            }
        }
        assertTrue("Expected V-Sync load step-down to recover after healthy frames", sawVsyncRecovery)
        assertFalse("Expected isGpuOverloaded to clear after healthy frames", coordinator.isGpuOverloaded)
        assertTrue("Expected governor recovery to step through BALANCED", sawBalancedRecovery)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
        assertTrue(coordinator.currentBudget.allowOptionalPostFx)
        assertEquals(0, coordinator.currentBudget.sunCascadeReduction)
    }

    @Test
    fun `fixed-refresh OS Battery Saver and thermal throttling immediately force CONSERVE and 30 FPS`() {
        val coordinator = createCoordinator()
        val normal60Hz = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = false, batteryPercent = 80),
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = normal60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(60f, coordinator.currentVSyncDecision.targetFps, 0.01f)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        // 1. OS Battery Saver toggled on the same fixed 60 Hz display (refreshRateHz unchanged).
        val osPowerSave60Hz = normal60Hz.copy(
            powerState = normal60Hz.powerState.copy(osPowerSaveMode = true),
        )
        val saverSync = coordinator.syncDisplayTelemetry(
            telemetry = osPowerSave60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(saverSync.telemetryChanged)
        assertTrue(saverSync.vsyncDirty)
        assertTrue(saverSync.renderScaleDirty)
        assertTrue(saverSync.shadowsDirty)
        assertTrue(saverSync.postProcessingDirty)
        assertTrue(saverSync.budgetTierChanged)
        assertEquals(30f, saverSync.decision.targetFps, 0.01f)
        assertEquals(BudgetTier.CONSERVE, saverSync.budget.tier)
        assertFalse(saverSync.budget.allowOptionalPostFx)
        assertEquals(2, saverSync.budget.sunCascadeReduction)

        // 2. Disable OS Battery Saver and recover to FULL, then trigger thermal throttling on fixed 60 Hz.
        val recoveredCoordinator = createCoordinator()
        val _ = recoveredCoordinator.syncDisplayTelemetry(
            telemetry = normal60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        val throttled60Hz = normal60Hz.copy(
            powerState = normal60Hz.powerState.copy(thermalThrottling = true),
        )
        val thermalSync = recoveredCoordinator.syncDisplayTelemetry(
            telemetry = throttled60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(thermalSync.telemetryChanged)
        assertTrue(thermalSync.vsyncDirty)
        assertTrue(thermalSync.renderScaleDirty)
        assertTrue(thermalSync.shadowsDirty)
        assertTrue(thermalSync.postProcessingDirty)
        assertTrue(thermalSync.budgetTierChanged)
        assertEquals(ThermalHeadroomTier.THROTTLED, recoveredCoordinator.appliedThermalTier)
        assertEquals(30f, thermalSync.decision.targetFps, 0.01f)
        assertEquals(BudgetTier.CONSERVE, thermalSync.budget.tier)
    }

    @Test
    fun `Filament explicit gpuFallenBehind and skipped-frame paths drive V-Sync and governor`() {
        val coordinator = createCoordinator()
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )

        var nowNs = 1_000_000_000L
        var sawStepDown = false
        repeat(3) {
            nowNs += 16_666_667L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 4_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                explicitGpuFallenBehind = true,
            )
            if (result.vsyncDirty) sawStepDown = true
        }
        assertTrue("Explicit Filament gpuFallenBehind should step down V-Sync", sawStepDown)
        assertTrue(coordinator.isGpuOverloaded)

        // Skipped frames continue driving governor down to CONSERVE.
        repeat(6) {
            val _ = coordinator.recordSkippedFrame(
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
        }
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)
    }

    @Test
    fun `lifecycle resets and cubemap capture overrides clear presentation timing and load hysteresis`() {
        val coordinator = createCoordinator()
        var nowNs = 2_000_000_000L
        repeat(4) {
            nowNs += 40_000_000L
            val _ = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 25_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
        }
        assertTrue(coordinator.isGpuOverloaded)
        assertTrue(coordinator.lastPresentedFrameNanos > 0L)

        // Lifecycle transition (start / stop / surface loss / EGL context loss) clears both.
        val wasSteppedDown = coordinator.resetOnLifecycleTransition(
            resetRenderedTimestamp = true,
            resetLoadState = true,
        )
        assertTrue(wasSteppedDown)
        assertFalse(coordinator.isGpuOverloaded)
        assertEquals(0L, coordinator.lastPresentedFrameNanos)
        assertEquals(0L, coordinator.lastRenderedFrameNanos)

        // Establish a presented timestamp, then verify cubemap capture resets it and suppresses health recording.
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = 3_000_000_000L,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        assertEquals(3_000_000_000L, coordinator.lastPresentedFrameNanos)

        repeat(4) { idx ->
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = 3_000_000_000L + (idx + 1) * 50_000_000L,
                workNanos = 40_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                capturingCubemap = true,
            )
            assertEquals(0L, result.presentedIntervalNanos)
            assertEquals(0L, coordinator.lastPresentedFrameNanos)
            assertFalse(result.vsyncDirty)
        }
        assertFalse("Cubemap capture must not trigger V-Sync load step-down", coordinator.isGpuOverloaded)
    }

    @Test
    fun `GLES optional post-FX and sun shadow gates shed under CONSERVE or GPU overload and re-enable on FULL`() {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 2, stepUpThresholdFrames = 2)
        val fullBudget = gov.currentSnapshot
        assertEquals(BudgetTier.FULL, fullBudget.tier)

        // FULL tier with no overload: both optional post-FX and sun shadows enabled on ES 3.0.
        assertTrue(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                allowOptionalPostFx = fullBudget.allowOptionalPostFx,
                gpuOverloaded = false,
            ),
        )
        assertTrue(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 2,
                batterySaverEnabled = false,
                sunCascadeReduction = fullBudget.sunCascadeReduction,
                gpuOverloaded = false,
            ),
        )

        // GPU overload while still in FULL tier: immediately sheds both.
        assertFalse(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                allowOptionalPostFx = fullBudget.allowOptionalPostFx,
                gpuOverloaded = true,
            ),
        )
        assertFalse(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 2,
                batterySaverEnabled = false,
                sunCascadeReduction = fullBudget.sunCascadeReduction,
                gpuOverloaded = true,
            ),
        )

        // CONSERVE tier: sheds both even if gpuOverloaded is false.
        val conserveBudget = gov.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = 30f,
            batterySaverEnabled = true,
        )
        assertEquals(BudgetTier.CONSERVE, conserveBudget.tier)
        assertFalse(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                allowOptionalPostFx = conserveBudget.allowOptionalPostFx,
                gpuOverloaded = false,
            ),
        )
        assertFalse(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 2,
                batterySaverEnabled = false,
                sunCascadeReduction = conserveBudget.sunCascadeReduction,
                gpuOverloaded = false,
            ),
        )

        // Recovering back to FULL re-enables both automatically.
        repeat(6) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 5_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
            )
        }
        val recoveredBudget = gov.currentSnapshot
        assertEquals(BudgetTier.FULL, recoveredBudget.tier)
        assertTrue(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                allowOptionalPostFx = recoveredBudget.allowOptionalPostFx,
                gpuOverloaded = false,
            ),
        )
        assertTrue(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 2,
                batterySaverEnabled = false,
                sunCascadeReduction = recoveredBudget.sunCascadeReduction,
                gpuOverloaded = false,
            ),
        )
    }

    @Test
    fun `effectiveBatterySaver tracks batterySaverEnabled, osPowerSaveMode, and appBatterySaver transitions and marks render gates dirty`() {
        val coordinator = createCoordinator(deviceTier = DeviceTier.CONSTRAINED)
        val normalTelemetry = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = false, batteryPercent = 80),
        )

        assertFalse(coordinator.effectiveBatterySaver)
        val initialSync = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.STRICT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertFalse(coordinator.effectiveBatterySaver)
        assertEquals(30f, initialSync.decision.targetFps, 0.01f)
        assertEquals(2, initialSync.decision.vsyncInterval)
        assertEquals(
            RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).dynamicResMaxScale,
            resolveGlesSurfaceScale(
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaverEnabled = coordinator.effectiveBatterySaver,
                thermalTier = coordinator.appliedThermalTier,
            ),
            0.001f,
        )

        // 1. OS Battery Saver activates without in-app toggle -> effectiveBatterySaver turns true and marks all gates dirty.
        val osSaverTelemetry = normalTelemetry.copy(
            powerState = normalTelemetry.powerState.copy(osPowerSaveMode = true),
        )
        val osSaverSync = coordinator.syncDisplayTelemetry(
            telemetry = osSaverTelemetry,
            vsyncMode = VSyncMode.STRICT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(coordinator.effectiveBatterySaver)
        assertTrue(osSaverSync.renderScaleDirty)
        assertTrue(osSaverSync.shadowsDirty)
        assertTrue(osSaverSync.postProcessingDirty)
        assertTrue(osSaverSync.vsyncDirty)
        assertEquals(30f, osSaverSync.decision.targetFps, 0.01f)
        assertEquals("Saver 30Hz", osSaverSync.decision.statusBadge)
        assertEquals(
            WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE,
            resolveGlesSurfaceScale(
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaverEnabled = coordinator.effectiveBatterySaver,
                thermalTier = coordinator.appliedThermalTier,
            ),
            0.001f,
        )

        // 2. Enabling in-app batterySaverEnabled while OS saver is on keeps effectiveBatterySaver true.
        val bothOnSync = coordinator.syncDisplayTelemetry(
            telemetry = osSaverTelemetry,
            vsyncMode = VSyncMode.STRICT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = true,
            forceSync = false,
        )
        assertTrue(coordinator.effectiveBatterySaver)
        assertTrue(bothOnSync.renderScaleDirty)
        assertTrue(bothOnSync.shadowsDirty)
        assertTrue(bothOnSync.postProcessingDirty)

        // 3. Clearing OS saver while in-app batterySaverEnabled remains true keeps effectiveBatterySaver true.
        val osOffAppOnSync = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.STRICT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = true,
            forceSync = false,
        )
        assertTrue(coordinator.effectiveBatterySaver)
        assertTrue(osOffAppOnSync.renderScaleDirty)
        assertTrue(osOffAppOnSync.shadowsDirty)
        assertTrue(osOffAppOnSync.postProcessingDirty)

        // 4. Clearing in-app batterySaverEnabled restores effectiveBatterySaver to false and marks gates dirty.
        val allOffSync = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.STRICT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertFalse(coordinator.effectiveBatterySaver)
        assertTrue(allOffSync.renderScaleDirty)
        assertTrue(allOffSync.shadowsDirty)
        assertTrue(allOffSync.postProcessingDirty)

        // 5. Thermal throttling without Battery Saver downscales constrained GLES surface via appliedThermalTier.
        val throttledTelemetry = normalTelemetry.copy(
            powerState = normalTelemetry.powerState.copy(thermalHeadroom = 0.95f),
        )
        val thermalSync = coordinator.syncDisplayTelemetry(
            telemetry = throttledTelemetry,
            vsyncMode = VSyncMode.LOW_LATENCY,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertFalse(coordinator.effectiveBatterySaver)
        assertEquals(ThermalHeadroomTier.THROTTLED, coordinator.appliedThermalTier)
        assertTrue(thermalSync.renderScaleDirty)
        assertTrue(thermalSync.shadowsDirty)
        assertTrue(thermalSync.postProcessingDirty)
        assertEquals(30f, thermalSync.decision.targetFps, 0.01f)
        assertEquals("Thermal 30Hz", thermalSync.decision.statusBadge)
        assertEquals(
            WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE,
            resolveGlesSurfaceScale(
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaverEnabled = coordinator.effectiveBatterySaver,
                thermalTier = coordinator.appliedThermalTier,
            ),
            0.001f,
        )
    }

    @Test
    fun `updateDeviceTier clamps AdaptiveFrameGovernor to BALANCED on CONSTRAINED and treats unchanged tiers as no-ops`() {
        val coordinator = createCoordinator(deviceTier = DeviceTier.STANDARD)
        assertEquals(DeviceTier.STANDARD, coordinator.currentDeviceTier)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        // Unchanged tier is a zero-dirty-flag no-op.
        val noop = coordinator.updateDeviceTier(DeviceTier.STANDARD)
        assertFalse(noop.tierChanged)
        assertFalse(noop.renderScaleDirty)
        assertFalse(noop.shadowsDirty)
        assertFalse(noop.postProcessingDirty)
        assertFalse(noop.budgetTierChanged)
        assertEquals(BudgetTier.FULL, noop.budget.tier)

        // Runtime downgrade to CONSTRAINED clamps governor to BALANCED and marks render scale,
        // shadows, and post-processing dirty.
        val downgraded = coordinator.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertTrue(downgraded.tierChanged)
        assertTrue(downgraded.renderScaleDirty)
        assertTrue(downgraded.shadowsDirty)
        assertTrue(downgraded.postProcessingDirty)
        assertTrue(downgraded.budgetTierChanged)
        assertEquals(DeviceTier.CONSTRAINED, coordinator.currentDeviceTier)
        assertEquals(BudgetTier.BALANCED, downgraded.budget.tier)
        assertEquals(BudgetTier.BALANCED, coordinator.currentBudget.tier)
        assertTrue(downgraded.budget.preferCompactOpaqueRgb565)
        assertTrue(coordinator.currentBudget.preferCompactOpaqueRgb565)

        // Healthy frames on CONSTRAINED must never step back up to FULL.
        var nowNs = 1_000_000_000L
        repeat(20) {
            nowNs += 16_666_666L
            val _ = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 4_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
        }
        assertEquals(BudgetTier.BALANCED, coordinator.currentBudget.tier)
        assertTrue(coordinator.currentBudget.preferCompactOpaqueRgb565)

        // Repeating CONSTRAINED is a no-op.
        val repeatConstrained = coordinator.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertFalse(repeatConstrained.tierChanged)
        assertFalse(repeatConstrained.renderScaleDirty)
        assertFalse(repeatConstrained.shadowsDirty)
        assertFalse(repeatConstrained.postProcessingDirty)
        assertFalse(repeatConstrained.budgetTierChanged)
    }

    @Test
    fun `updateDeviceTier immediately refreshes preferCompactOpaqueRgb565 when already in BALANCED`() {
        val coordinator = createCoordinator(deviceTier = DeviceTier.STANDARD)
        val elevatedSync = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(
                refreshRateHz = 60f,
                powerState = DevicePowerState(thermalHeadroom = 0.85f),
            ),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(BudgetTier.BALANCED, elevatedSync.budget.tier)
        assertEquals(BudgetTier.BALANCED, coordinator.currentBudget.tier)
        assertFalse(elevatedSync.budget.preferCompactOpaqueRgb565)

        // Reclassifying STANDARD -> CONSTRAINED while already in BALANCED immediately enables RGB565 compaction.
        val toConstrained = coordinator.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertTrue(toConstrained.tierChanged)
        assertFalse(toConstrained.budgetTierChanged)
        assertEquals(BudgetTier.BALANCED, toConstrained.budget.tier)
        assertTrue(toConstrained.budget.preferCompactOpaqueRgb565)
        assertTrue(coordinator.currentBudget.preferCompactOpaqueRgb565)

        // Reclassifying CONSTRAINED -> STANDARD while still in BALANCED immediately disables RGB565 compaction.
        val backToStandard = coordinator.updateDeviceTier(DeviceTier.STANDARD)
        assertTrue(backToStandard.tierChanged)
        assertFalse(backToStandard.budgetTierChanged)
        assertEquals(BudgetTier.BALANCED, backToStandard.budget.tier)
        assertFalse(backToStandard.budget.preferCompactOpaqueRgb565)
        assertFalse(coordinator.currentBudget.preferCompactOpaqueRgb565)
    }

    @Test
    fun `updateDeviceTier to CONSTRAINED does not relax CONSERVE budget during Battery Saver`() {
        val coordinator = createCoordinator(deviceTier = DeviceTier.STANDARD)
        val _ = coordinator.frameGovernor.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = 30f,
            batterySaverEnabled = true,
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(
                refreshRateHz = 60f,
                powerState = DevicePowerState(osPowerSaveMode = true),
            ),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = true,
            forceSync = true,
        )
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)

        val result = coordinator.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertTrue(result.tierChanged)
        assertTrue(result.renderScaleDirty)
        assertTrue(result.shadowsDirty)
        assertTrue(result.postProcessingDirty)
        assertFalse("CONSERVE must not be relaxed to BALANCED", result.budgetTierChanged)
        assertEquals(BudgetTier.CONSERVE, result.budget.tier)
    }

    @Test
    fun `BALANCED budget tier disables local probes and planar mirrors without enabling conserveMode`() {
        val gov = AdaptiveFrameGovernor(
            stepDownThresholdFrames = 2,
            stepUpThresholdFrames = 2,
            deviceTier = DeviceTier.STANDARD,
        )

        val fullSnap = gov.currentSnapshot
        assertEquals(BudgetTier.FULL, fullSnap.tier)
        assertTrue(fullSnap.allowLocalProbeCapture)
        assertTrue(fullSnap.allowPlanarMirrors)
        assertTrue(fullSnap.allowWaterRefraction)
        assertFalse(fullSnap.toFilamentPowerLoadPolicy().conserveMode)

        // Elevated thermal pressure caps the governor to BALANCED immediately.
        val balancedSnap = gov.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.ELEVATED,
        )
        assertEquals(BudgetTier.BALANCED, balancedSnap.tier)
        assertFalse(balancedSnap.allowLocalProbeCapture)
        assertFalse(balancedSnap.allowPlanarMirrors)
        assertFalse(balancedSnap.allowWaterRefraction)
        assertTrue(balancedSnap.allowOptionalPostFx)
        assertTrue(balancedSnap.allowDynamicIblRebuilds)
        assertFalse(
            "BALANCED must not set FilamentPowerLoadPolicy.conserveMode",
            balancedSnap.toFilamentPowerLoadPolicy().conserveMode,
        )

        // Thermal throttling steps down to CONSERVE, which disables both reflection passes and sets conserveMode.
        val conserveSnap = gov.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.THROTTLING,
        )
        assertEquals(BudgetTier.CONSERVE, conserveSnap.tier)
        assertFalse(conserveSnap.allowLocalProbeCapture)
        assertFalse(conserveSnap.allowPlanarMirrors)
        assertTrue(conserveSnap.toFilamentPowerLoadPolicy().conserveMode)
    }

    @Test
    fun `ADPF timing fields exclude healthy GLES swap waits while preserving GPU backpressure inflation and skipped frames`() {
        val coordinator = createCoordinator()
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        val target60Ns = 16_666_666L

        // 1. Healthy Filament frame: no GPU backpressure inflation.
        var nowNs = 1_000_000_000L
        val baseline = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
        )
        assertEquals(5_000_000L, baseline.adpfCpuDurationNanos)
        assertEquals(0L, baseline.adpfGpuDurationNanos)
        assertEquals(5_000_000L, baseline.adpfTotalDurationNanos)

        // 2. Healthy frame with measured GPU timing (swapInterval == 1) forwards gpuWaitNanos to ADPF
        // without inflating adpfTotalDurationNanos when backpressureActive is false.
        nowNs += 16_666_667L
        val glesSwapWait = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 4_500_000L,
            gpuWaitNanos = 3_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            swapInterval = 1,
        )
        assertFalse(glesSwapWait.deadlineMissed)
        assertEquals(7_500_000L, glesSwapWait.effectiveFrameDurationNanos)
        assertEquals(4_500_000L, glesSwapWait.adpfCpuDurationNanos)
        assertEquals(3_000_000L, glesSwapWait.adpfGpuDurationNanos)
        assertEquals(4_500_000L, glesSwapWait.adpfTotalDurationNanos)

        // 2b. Healthy GLES frame with swapInterval > 1 (e.g. 30 FPS on 60 Hz panel) also excludes display wait from ADPF GPU time.
        val glesSwapInterval2 = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs + 33_333_333L,
            workNanos = 4_500_000L,
            gpuWaitNanos = 16_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            targetFps = 30f,
            displayRefreshHz = 60f,
            swapInterval = 2,
        )
        nowNs += 33_333_333L
        assertFalse(glesSwapInterval2.deadlineMissed)
        assertEquals(4_500_000L, glesSwapInterval2.adpfCpuDurationNanos)
        assertEquals(0L, glesSwapInterval2.adpfGpuDurationNanos)
        assertEquals(4_500_000L, glesSwapInterval2.adpfTotalDurationNanos)

        // 3. Filament explicitGpuFallenBehind inflates ADPF total duration past target interval
        // without fabricating a synthetic GPU duration when gpuWaitNanos is omitted.
        nowNs += 16_666_667L
        val gpuBehind = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 4_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = true,
        )
        assertEquals(4_000_000L, gpuBehind.adpfCpuDurationNanos)
        assertTrue(
            "GPU-behind frame must inflate ADPF total duration above 60 Hz target",
            gpuBehind.adpfTotalDurationNanos > target60Ns,
        )
        assertEquals(0L, gpuBehind.adpfGpuDurationNanos)

        // 4. Missed V-Sync deadline inflates ADPF total to at least the presented interval while
        // reporting only the measured GLES gpuWaitNanos when swapInterval <= 1.
        nowNs += 33_333_333L
        val missed = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            gpuWaitNanos = 8_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            swapInterval = 1,
        )
        assertTrue(missed.deadlineMissed)
        assertEquals(5_000_000L, missed.adpfCpuDurationNanos)
        assertEquals(33_333_333L, missed.adpfTotalDurationNanos)
        assertEquals(8_000_000L, missed.adpfGpuDurationNanos)

        // 5. GLES swapInterval > 1 excludes V-Sync idle wait from adpfGpuDurationNanos.
        nowNs += 33_333_333L
        val swapInterval2 = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 4_500_000L,
            gpuWaitNanos = 12_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            targetFps = 30f,
            swapInterval = 2,
        )
        assertEquals(4_500_000L, swapInterval2.adpfCpuDurationNanos)
        assertEquals(0L, swapInterval2.adpfGpuDurationNanos)

        // 6. Skipped beginFrame emits inflated ADPF overrun total duration with 0L GPU duration
        // while keeping effectiveFrameDurationNanos == 0.
        val skipped = coordinator.recordSkippedFrame(
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            workNanos = 500_000L,
        )
        assertEquals(0L, skipped.effectiveFrameDurationNanos)
        assertEquals(500_000L, skipped.adpfCpuDurationNanos)
        assertTrue(
            "Skipped frame must report overrun ADPF total duration above 60 Hz target",
            skipped.adpfTotalDurationNanos > target60Ns,
        )
        assertEquals(0L, skipped.adpfGpuDurationNanos)
    }

    @Test
    fun `non-zero gpuWaitNanos forwards adpfGpuDurationNanos into RenderPerformanceHintController on API 35`() {
        val coordinator = createCoordinator()
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )

        var reportedTotal = 0L
        var reportedCpu = 0L
        var reportedGpu = 0L
        var reportedStart = 0L
        val controller = RenderPerformanceHintController(
            sdkInt = 35,
            sessionFactory = { _, _ ->
                object : PerformanceHintSessionAdapter {
                    override fun reportActualWorkDuration(actualDurationNanos: Long) {
                        reportedTotal = actualDurationNanos
                    }

                    override fun reportActualWorkDuration(
                        totalDurationNanos: Long,
                        cpuDurationNanos: Long,
                        gpuDurationNanos: Long,
                        workPeriodStartTimestampNanos: Long,
                    ) {
                        reportedTotal = totalDurationNanos
                        reportedCpu = cpuDurationNanos
                        reportedGpu = gpuDurationNanos
                        reportedStart = workPeriodStartTimestampNanos
                    }

                    override fun updateTargetWorkDuration(targetDurationNanos: Long) = Unit

                    override fun close() = Unit
                }
            },
            tidProvider = { 1234 },
        )

        val workStartNs = 2_000_000_000L
        val result = coordinator.recordRenderedFrame(
            frameTimeNanos = workStartNs,
            workNanos = 5_200_000L,
            gpuWaitNanos = 7_400_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
            targetFps = 60f,
        )
        assertEquals(5_200_000L, result.adpfCpuDurationNanos)
        assertEquals(7_400_000L, result.adpfGpuDurationNanos)
        assertEquals(5_200_000L, result.adpfTotalDurationNanos)

        controller.reportActualWorkDuration(
            totalDurationNanos = result.adpfTotalDurationNanos,
            cpuDurationNanos = result.adpfCpuDurationNanos,
            gpuDurationNanos = result.adpfGpuDurationNanos,
            workPeriodStartTimestampNanos = workStartNs,
            targetFps = 60f,
        )
        assertEquals(5_200_000L, reportedTotal)
        assertEquals(5_200_000L, reportedCpu)
        assertEquals(7_400_000L, reportedGpu)
        assertEquals(workStartNs, reportedStart)
        controller.close()
    }

    @Test
    fun `FilamentGpuFenceTracker measures non-blocking GPU completion bounds slots and destroys fences on stop`() {
        var nextId = 1
        val completedIds = HashSet<Int>()
        val destroyedIds = ArrayList<Int>()
        val tracker = FilamentGpuFenceTracker(
            maxSlots = 4,
            createFence = { nextId++ },
            pollFenceCompleted = { id -> id in completedIds },
            destroyFence = { id -> destroyedIds.add(id) },
        )

        // Frame 1 submitted at t = 10ms; polling while incomplete returns 0L and keeps fence alive.
        assertTrue(tracker.recordSubmission(10_000_000L))
        assertEquals(1, tracker.activeFenceCount)
        assertEquals(0L, tracker.pollCompleted(14_000_000L))
        assertTrue(destroyedIds.isEmpty())

        // Mark fence 1 completed and poll at t = 18ms -> measures 8ms GPU duration and destroys fence 1.
        val _ = completedIds.add(1)
        assertEquals(8_000_000L, tracker.pollCompleted(18_000_000L))
        assertEquals(0, tracker.activeFenceCount)
        assertEquals(listOf(1), destroyedIds)

        // Fill all 4 slots without completing any fence, then submit a 5th -> evicts and destroys oldest (id 2).
        assertTrue(tracker.recordSubmission(20_000_000L)) // id 2
        assertTrue(tracker.recordSubmission(30_000_000L)) // id 3
        assertTrue(tracker.recordSubmission(40_000_000L)) // id 4
        assertTrue(tracker.recordSubmission(50_000_000L)) // id 5
        assertEquals(4, tracker.activeFenceCount)

        assertTrue(tracker.recordSubmission(60_000_000L)) // id 6 -> evicts id 2
        assertEquals(4, tracker.activeFenceCount)
        assertEquals(listOf(1, 2), destroyedIds)

        // Lifecycle stop/destroy cleans up all remaining pending fences and resets measured duration.
        tracker.clearAndDestroyAll()
        assertEquals(0, tracker.activeFenceCount)
        assertEquals(0L, tracker.lastCompletedGpuDurationNanos)
        assertEquals(setOf(1, 2, 3, 4, 5, 6), destroyedIds.toSet())
    }

    @Test
    fun `GlesWorldRenderer surface error and not-ready statuses record skipped frames in telemetry`() {
        val telemetry = FramePacingTelemetry(windowSize = 16)

        assertFalse(
            recordGlesSurfaceErrorSkippedFrame(
                status = GlesEglStatus.OK,
                frameTelemetry = telemetry,
                targetFps = 60f,
                workNanos = 4_000_000L,
            ),
        )
        assertFalse(
            recordGlesSurfaceErrorSkippedFrame(
                status = GlesEglStatus.CONTEXT_LOST,
                frameTelemetry = telemetry,
                targetFps = 60f,
                workNanos = 4_000_000L,
            ),
        )
        assertEquals(0, telemetry.snapshot().sampleCount)

        assertTrue(
            recordGlesSurfaceErrorSkippedFrame(
                status = GlesEglStatus.SURFACE_ERROR,
                frameTelemetry = telemetry,
                targetFps = 60f,
                workNanos = 5_000_000L,
            ),
        )
        assertTrue(
            recordGlesSurfaceErrorSkippedFrame(
                status = GlesEglStatus.NOT_READY,
                frameTelemetry = telemetry,
                targetFps = 60f,
                workNanos = 3_000_000L,
            ),
        )

        val snap = telemetry.snapshot()
        assertEquals(2, snap.sampleCount)
        assertEquals(2, snap.jankFrames)
        assertEquals(100f, snap.jankPercent, 0.01f)
        assertEquals(4.0f, snap.cpuFrameMs, 0.01f)
    }

    @Test
    fun `GLES sun shadow map size enforces device tier, detail, overload, and battery caps`() {
        val constrainedCap = RenderTierPolicy.CONSTRAINED_MAX_SHADOW_MAP_SIZE
        assertEquals(1024, constrainedCap)

        // DeviceTier.CONSTRAINED never exceeds 1024px on 1080p viewports regardless of detail or scale.
        for ((w, h) in listOf(1920 to 1080, 1080 to 1920)) {
            for (detail in 1..3) {
                for (scale in listOf(0.5f, 1.0f, 1.5f)) {
                    val size = resolveGlesSunShadowMapSize(
                        viewportWidth = w,
                        viewportHeight = h,
                        shadowDetail = detail,
                        shadowResolutionScale = scale,
                        deviceTier = DeviceTier.CONSTRAINED,
                    )
                    assertTrue(
                        "CONSTRAINED shadow map ($w x $h, detail=$detail, scale=$scale) was $size",
                        size in 256..constrainedCap,
                    )
                }
                assertEquals(
                    528,
                    resolveGlesSunShadowMapSize(w, h, detail, 0.5f, deviceTier = DeviceTier.CONSTRAINED),
                )
                assertEquals(
                    1024,
                    resolveGlesSunShadowMapSize(w, h, detail, 1.0f, deviceTier = DeviceTier.CONSTRAINED),
                )
                assertEquals(
                    1024,
                    resolveGlesSunShadowMapSize(w, h, detail, 1.5f, deviceTier = DeviceTier.CONSTRAINED),
                )
            }
        }

        // STANDARD and HIGH_END match Filament's detail-scaled ceilings (1024 / 1536 / 2048).
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertEquals(528, resolveGlesSunShadowMapSize(1920, 1080, 1, 0.5f, deviceTier = tier))
            assertEquals(1024, resolveGlesSunShadowMapSize(1920, 1080, 1, 1.0f, deviceTier = tier))
            assertEquals(1024, resolveGlesSunShadowMapSize(1920, 1080, 1, 1.5f, deviceTier = tier))

            assertEquals(784, resolveGlesSunShadowMapSize(1920, 1080, 2, 0.5f, deviceTier = tier))
            assertEquals(1536, resolveGlesSunShadowMapSize(1920, 1080, 2, 1.0f, deviceTier = tier))
            assertEquals(1536, resolveGlesSunShadowMapSize(1920, 1080, 2, 1.5f, deviceTier = tier))

            assertEquals(976, resolveGlesSunShadowMapSize(1920, 1080, 3, 0.5f, deviceTier = tier))
            assertEquals(1936, resolveGlesSunShadowMapSize(1920, 1080, 3, 1.0f, deviceTier = tier))
            assertEquals(2048, resolveGlesSunShadowMapSize(1920, 1080, 3, 1.5f, deviceTier = tier))
        }

        // GPU overload and battery saver cap shadow map resolution to 1024px even on HIGH_END detail 3.
        assertEquals(
            1024,
            resolveGlesSunShadowMapSize(1920, 1080, 3, 1.5f, gpuOverloaded = true, deviceTier = DeviceTier.HIGH_END),
        )
        assertEquals(
            1024,
            resolveGlesSunShadowMapSize(1920, 1080, 3, 1.5f, batterySaverEnabled = true, deviceTier = DeviceTier.HIGH_END),
        )

        // Zero or negative viewports do not throw and remain within valid shadow target bounds.
        assertEquals(528, resolveGlesSunShadowMapSize(0, 0, 3, 1.0f, deviceTier = DeviceTier.CONSTRAINED))
        assertEquals(528, resolveGlesSunShadowMapSize(-1920, -1080, 3, 1.0f, deviceTier = DeviceTier.STANDARD))
        assertEquals(256, resolveGlesSunShadowMapSize(0, 0, 1, 0.25f, deviceTier = DeviceTier.CONSTRAINED))
    }

    @Test
    fun `shouldRenderGlesSunShadowMap respects DeviceTier CONSTRAINED low-detail load shedding`() {
        // STANDARD and HIGH_END render shadows at detail 1 even under BALANCED (sunCascadeReduction = 1).
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(
                shouldRenderGlesSunShadowMap(
                    isEs3 = true,
                    shadowDetail = 1,
                    batterySaverEnabled = false,
                    sunCascadeReduction = 1,
                    gpuOverloaded = false,
                    deviceTier = tier,
                ),
            )
        }

        // CONSTRAINED allows detail 1 under FULL, sheds detail 1 under BALANCED, and preserves detail >= 2 under BALANCED.
        assertTrue(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 1,
                batterySaverEnabled = false,
                sunCascadeReduction = 0,
                gpuOverloaded = false,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        assertFalse(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 1,
                batterySaverEnabled = false,
                sunCascadeReduction = 1,
                gpuOverloaded = false,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        assertTrue(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 2,
                batterySaverEnabled = false,
                sunCascadeReduction = 1,
                gpuOverloaded = false,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        // CONSERVE (sunCascadeReduction = 2) sheds on CONSTRAINED regardless of shadowDetail.
        assertFalse(
            shouldRenderGlesSunShadowMap(
                isEs3 = true,
                shadowDetail = 3,
                batterySaverEnabled = false,
                sunCascadeReduction = 2,
                gpuOverloaded = false,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
    }

    @Test
    fun `shouldRedrawGlesSunShadowMap throttles motion by DeviceTier and BudgetTier while preserving stationary reuse`() {
        assertEquals(GLES_SUN_SHADOW_FULL_CADENCE_FRAMES, resolveGlesSunShadowMotionCadence(DeviceTier.STANDARD, 0))
        assertEquals(GLES_SUN_SHADOW_FULL_CADENCE_FRAMES, resolveGlesSunShadowMotionCadence(DeviceTier.HIGH_END, 0))
        assertEquals(GLES_SUN_SHADOW_BALANCED_CADENCE_FRAMES, resolveGlesSunShadowMotionCadence(DeviceTier.STANDARD, 1))
        assertEquals(GLES_SUN_SHADOW_CONSTRAINED_CADENCE_FRAMES, resolveGlesSunShadowMotionCadence(DeviceTier.CONSTRAINED, 0))
        assertEquals(GLES_SUN_SHADOW_CONSTRAINED_BALANCED_CADENCE_FRAMES, resolveGlesSunShadowMotionCadence(DeviceTier.CONSTRAINED, 1))

        // Stationary scene skips until stale-frame ceiling.
        assertFalse(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = GLES_SUN_SHADOW_MAX_STALE_FRAMES - 1,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = false,
            ),
        )
        assertTrue(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = GLES_SUN_SHADOW_MAX_STALE_FRAMES,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = false,
            ),
        )

        // STANDARD / HIGH_END under FULL budget redraw every frame during dynamic motion.
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(
                shouldRedrawGlesSunShadowMap(
                    hasValidCachedShadow = true,
                    targetReallocated = false,
                    framesSinceLastRedraw = 1,
                    structuralVersionChanged = false,
                    terrainVisibilityChanged = false,
                    shadowSizeChanged = false,
                    lightDirChanged = false,
                    snappedOriginChanged = false,
                    hasDynamicSceneMotion = true,
                    deviceTier = tier,
                    sunCascadeReduction = 0,
                ),
            )
        }

        // BALANCED on STANDARD throttles dynamic motion to every 2nd frame.
        assertFalse(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = 1,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = true,
                deviceTier = DeviceTier.STANDARD,
                sunCascadeReduction = 1,
            ),
        )
        assertTrue(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = 2,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = true,
                deviceTier = DeviceTier.STANDARD,
                sunCascadeReduction = 1,
            ),
        )

        // CONSTRAINED under BALANCED throttles dynamic motion to every 3rd frame.
        assertFalse(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = 2,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = true,
                deviceTier = DeviceTier.CONSTRAINED,
                sunCascadeReduction = 1,
            ),
        )
        assertTrue(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = false,
                framesSinceLastRedraw = 3,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = true,
                deviceTier = DeviceTier.CONSTRAINED,
                sunCascadeReduction = 1,
            ),
        )

        // Target reallocation or invalid cache forces immediate redraw even on CONSTRAINED.
        assertTrue(
            shouldRedrawGlesSunShadowMap(
                hasValidCachedShadow = true,
                targetReallocated = true,
                framesSinceLastRedraw = 1,
                structuralVersionChanged = false,
                terrainVisibilityChanged = false,
                shadowSizeChanged = false,
                lightDirChanged = false,
                snappedOriginChanged = false,
                hasDynamicSceneMotion = false,
                deviceTier = DeviceTier.CONSTRAINED,
                sunCascadeReduction = 1,
            ),
        )
    }

    @Test
    fun `GLES GPU swap stalls trigger deadline misses, overload step-down, and CONSERVE across 24, 30, 45, and 60 FPS caps`() {
        val telemetry60 = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val capsAndStallDeltas = listOf(
            // 24 FPS on 60 Hz: 35 ms swap stall pushes real interval to 4 V-Syncs (66.67 ms > 52 ms pulldown threshold).
            FrameRateCap.FPS_24 to 66_666_667L,
            // 30 FPS on 60 Hz: 5 ms CPU + 35 ms swap wait = 40 ms > 35.33 ms threshold even at nominal 33.33 ms cadence.
            FrameRateCap.FPS_30 to 33_333_333L,
            // 45 FPS on 60 Hz: 5 ms CPU + 35 ms swap wait = 40 ms > 24.22 ms threshold.
            FrameRateCap.FPS_45 to 33_333_333L,
            // 60 FPS on 60 Hz: 5 ms CPU + 35 ms swap wait = 40 ms > 18.67 ms threshold.
            FrameRateCap.FPS_60 to 16_666_667L,
        )

        for ((cap, stallDeltaNs) in capsAndStallDeltas) {
            val coordinator = createCoordinator()
            val sync = coordinator.syncDisplayTelemetry(
                telemetry = telemetry60,
                vsyncMode = VSyncMode.ADAPTIVE,
                frameRateCap = cap,
                batterySaverEnabled = false,
                forceSync = true,
            )
            assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

            var nowNs = 1_000_000_000L
            val _ = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 1_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = 1,
            )

            var sawBalanced = false
            var sawConserve = false
            repeat(18) {
                nowNs += stallDeltaNs
                val result = coordinator.recordRenderedFrame(
                    frameTimeNanos = nowNs,
                    workNanos = 5_000_000L,
                    gpuWaitNanos = 35_000_000L,
                    batterySaverEnabled = false,
                    thermalPressure = ThermalPressure.NONE,
                    targetFps = sync.decision.targetFps,
                    displayRefreshHz = sync.decision.displayRefreshHz,
                    swapInterval = 1,
                )
                assertTrue("Expected deadlineMissed under ${cap.shortLabel} GPU stall", result.deadlineMissed)
                if (result.budget.tier == BudgetTier.BALANCED) sawBalanced = true
                if (result.budget.tier == BudgetTier.CONSERVE) sawConserve = true
            }

            assertTrue("Expected isGpuOverloaded under ${cap.shortLabel} GPU stall", coordinator.isGpuOverloaded)
            assertTrue("Expected governor to step through BALANCED under ${cap.shortLabel}", sawBalanced)
            assertTrue("Expected governor to reach CONSERVE under ${cap.shortLabel}", sawConserve)
            assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)
            assertFalse(coordinator.currentBudget.allowOptionalPostFx)

            val scaleProfile = WorldRenderOptimization.RenderResolutionProfile(
                enabled = true,
                maxScale = coordinator.currentBudget.dynamicResMaxScale,
                minScale = coordinator.currentBudget.dynamicResMinScale,
                highQualityUpscaling = false,
            )
            val targetScale = GlesRenderScaleController.resolveTargetScale(
                profile = scaleProfile,
                isEs3 = true,
                fboBroken = false,
                emaFrameTimeMs = coordinator.currentBudget.emaFrameTimeMs,
                targetFrameTimeMs = coordinator.currentBudget.targetFrameTimeMs,
            )
            assertTrue(
                "Expected dynamic render scale to drop below 1.0 under ${cap.shortLabel} stall (was $targetScale)",
                targetScale < 1.0f,
            )
        }
    }

    @Test
    fun `healthy 24 FPS and 45 FPS non-divisor pulldown beats on 60 Hz report zero deadline misses and stay in FULL`() {
        val telemetry60 = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val cases = listOf(
            FrameRateCap.FPS_24 to longArrayOf(33_333_333L, 50_000_000L),
            FrameRateCap.FPS_45 to longArrayOf(16_666_667L, 33_333_333L, 16_666_667L, 33_333_333L),
        )

        for ((cap, pattern) in cases) {
            val coordinator = createCoordinator()
            val sync = coordinator.syncDisplayTelemetry(
                telemetry = telemetry60,
                vsyncMode = VSyncMode.ADAPTIVE,
                frameRateCap = cap,
                batterySaverEnabled = false,
                forceSync = true,
            )
            var nowNs = 1_000_000_000L
            val _ = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 2_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = 1,
            )

            repeat(40) { idx ->
                nowNs += pattern[idx % pattern.size]
                val result = coordinator.recordRenderedFrame(
                    frameTimeNanos = nowNs,
                    workNanos = 5_000_000L,
                    gpuWaitNanos = 2_000_000L,
                    batterySaverEnabled = false,
                    thermalPressure = ThermalPressure.NONE,
                    targetFps = sync.decision.targetFps,
                    displayRefreshHz = sync.decision.displayRefreshHz,
                    swapInterval = 1,
                )
                assertFalse(
                    "Healthy ${cap.shortLabel} pulldown beat must not flag deadlineMissed",
                    result.deadlineMissed,
                )
                assertEquals(7_000_000L, result.effectiveFrameDurationNanos)
            }
            assertFalse("Healthy ${cap.shortLabel} pulldown must not overload V-Sync", coordinator.isGpuOverloaded)
            assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
            assertTrue(coordinator.currentBudget.allowOptionalPostFx)
        }
    }

    @Test
    fun `capped GLES session recovers from GPU overload CONSERVE back to FULL when healthy frames resume`() {
        val coordinator = createCoordinator()
        val telemetry60 = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val sync = coordinator.syncDisplayTelemetry(
            telemetry = telemetry60,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.FPS_30,
            batterySaverEnabled = false,
            forceSync = true,
        )
        var nowNs = 1_000_000_000L
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            gpuWaitNanos = 1_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            targetFps = sync.decision.targetFps,
            displayRefreshHz = sync.decision.displayRefreshHz,
            swapInterval = 1,
        )

        // Drive into GPU overload and CONSERVE via swap stalls.
        repeat(15) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 35_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = 1,
            )
            assertTrue(result.deadlineMissed)
        }
        assertTrue(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)
        assertFalse(coordinator.currentBudget.allowOptionalPostFx)

        // Resume healthy capped 30 FPS frames with low CPU work and low swap wait.
        repeat(35) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 2_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = 1,
            )
            assertFalse(result.deadlineMissed)
            assertEquals(7_000_000L, result.effectiveFrameDurationNanos)
        }
        assertFalse("Expected isGpuOverloaded to clear after healthy capped frames", coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
        assertTrue(coordinator.currentBudget.allowOptionalPostFx)
    }

    @Test
    fun `fallback eglSwapInterval greater than 1 excludes intentional V-Sync wait from overload while still catching real stalls`() {
        val coordinator = createCoordinator()
        val telemetry60 = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val sync = coordinator.syncDisplayTelemetry(
            telemetry = telemetry60,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.FPS_30,
            batterySaverEnabled = false,
            forceSync = true,
        )
        val fallbackInterval = GlesPresentationPacingPolicy.resolveFallbackSwapInterval(
            decision = sync.decision,
            supportsPresentationTime = false,
        )
        assertEquals(2, fallbackInterval)

        var nowNs = 1_000_000_000L
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            gpuWaitNanos = 28_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            targetFps = sync.decision.targetFps,
            displayRefreshHz = sync.decision.displayRefreshHz,
            swapInterval = fallbackInterval,
        )

        // 1. Healthy fallback-paced 30 FPS frames where eglSwapBuffers blocks ~28 ms waiting for 2nd V-Sync
        //    must NOT be mistaken for GPU overload.
        repeat(20) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 28_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = fallbackInterval,
            )
            assertFalse("Intentional fallback swapInterval V-Sync wait must not flag deadlineMissed", result.deadlineMissed)
            assertEquals(5_000_000L, result.effectiveFrameDurationNanos)
        }
        assertFalse(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        // 2. Real missed-VSync stalls (50 ms = 3 V-Syncs on 60 Hz) still trigger overload and CONSERVE.
        repeat(15) {
            nowNs += 50_000_000L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 45_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = fallbackInterval,
            )
            assertTrue("Real missed V-Sync under fallback swapInterval must flag deadlineMissed", result.deadlineMissed)
            assertEquals(50_000_000L, result.effectiveFrameDurationNanos)
        }
        assertTrue(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)

        // 3. Resuming healthy fallback-paced frames recovers back to FULL despite 28 ms V-Sync wait.
        repeat(35) {
            nowNs += 33_333_333L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                gpuWaitNanos = 28_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                targetFps = sync.decision.targetFps,
                displayRefreshHz = sync.decision.displayRefreshHz,
                swapInterval = fallbackInterval,
            )
            assertFalse(result.deadlineMissed)
            assertEquals(5_000_000L, result.effectiveFrameDurationNanos)
        }
        assertFalse("Fallback swapInterval healthy frames must clear isGpuOverloaded", coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
    }

    @Test
    fun `CONSTRAINED coordinator caps Auto pacing to 30 FPS across 60Hz 90Hz and 120Hz and honors runtime tier reclassification`() {
        // Initial V-Sync decision reflects constructor deviceTier immediately.
        val constrainedCoordinator = createCoordinator(deviceTier = DeviceTier.CONSTRAINED)
        assertEquals(30f, constrainedCoordinator.currentVSyncDecision.targetFps, 0.01f)
        assertEquals(2, constrainedCoordinator.currentVSyncDecision.vsyncInterval)

        val standardCoordinator = createCoordinator(deviceTier = DeviceTier.STANDARD)
        assertEquals(60f, standardCoordinator.currentVSyncDecision.targetFps, 0.01f)
        assertEquals(1, standardCoordinator.currentVSyncDecision.vsyncInterval)

        val chargingPower = DevicePowerState(isCharging = true, batteryPercent = 90)
        for ((hz, expectedDivisor) in listOf(60f to 2, 90f to 3, 120f to 4)) {
            val autoSync = constrainedCoordinator.syncDisplayTelemetry(
                telemetry = DisplayPowerTelemetry(refreshRateHz = hz, powerState = chargingPower),
                vsyncMode = VSyncMode.ADAPTIVE,
                frameRateCap = FrameRateCap.AUTO,
                batterySaverEnabled = false,
                forceSync = true,
            )
            assertEquals("Expected 30 FPS Auto cap on CONSTRAINED @ ${hz}Hz", 30f, autoSync.decision.targetFps, 0.01f)
            assertEquals(expectedDivisor, autoSync.decision.vsyncInterval)
            assertEquals(30f, autoSync.decision.surfaceFrameRateHint, 0.01f)
        }

        // Explicit user overrides (e.g. 60 FPS, 24 FPS) are preserved on CONSTRAINED.
        val telemetry120 = DisplayPowerTelemetry(refreshRateHz = 120f, powerState = chargingPower)
        val explicit60 = constrainedCoordinator.syncDisplayTelemetry(
            telemetry = telemetry120,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.FPS_60,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(60f, explicit60.decision.targetFps, 0.01f)
        assertEquals(2, explicit60.decision.vsyncInterval)

        val explicit24 = constrainedCoordinator.syncDisplayTelemetry(
            telemetry = telemetry120,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.FPS_24,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(24f, explicit24.decision.targetFps, 0.01f)
        assertEquals(5, explicit24.decision.vsyncInterval)

        // Runtime tier reclassification on STANDARD -> CONSTRAINED -> STANDARD updates Auto pacing cleanly.
        val initialStandard120 = standardCoordinator.syncDisplayTelemetry(
            telemetry = telemetry120,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(120f, initialStandard120.decision.targetFps, 0.01f)
        assertEquals(1, initialStandard120.decision.vsyncInterval)

        val downgraded = standardCoordinator.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertTrue(downgraded.tierChanged)
        val afterDowngrade = standardCoordinator.syncDisplayTelemetry(
            telemetry = telemetry120,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertTrue(afterDowngrade.vsyncDirty)
        assertEquals(30f, afterDowngrade.decision.targetFps, 0.01f)
        assertEquals(4, afterDowngrade.decision.vsyncInterval)

        val upgraded = standardCoordinator.updateDeviceTier(DeviceTier.STANDARD)
        assertTrue(upgraded.tierChanged)
        val afterUpgrade = standardCoordinator.syncDisplayTelemetry(
            telemetry = telemetry120,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertTrue(afterUpgrade.vsyncDirty)
        assertEquals(120f, afterUpgrade.decision.targetFps, 0.01f)
        assertEquals(1, afterUpgrade.decision.vsyncInterval)
    }

    @Test
    fun `preferPowerEfficiency activates for Battery Saver, Game Mode Battery, Picture-in-Picture, and thermal pressure and resets on recovery`() {
        val coordinator = createCoordinator()
        val normal = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = false, batteryPercent = 80),
        )

        val baseline = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertFalse(baseline.preferPowerEfficiency)
        assertFalse(coordinator.preferPowerEfficiency)

        // 1. In-app Battery Saver toggle.
        val appSaver = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = true,
        )
        assertTrue(appSaver.preferPowerEfficiency)
        assertTrue(appSaver.preferPowerEfficiencyChanged)
        assertTrue(coordinator.preferPowerEfficiency)

        val appSaverOff = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(appSaverOff.preferPowerEfficiency)
        assertTrue(appSaverOff.preferPowerEfficiencyChanged)

        // 2. OS Battery Saver.
        val osSaver = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(osPowerSaveMode = true)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(osSaver.preferPowerEfficiency)
        assertTrue(osSaver.preferPowerEfficiencyChanged)

        val osSaverOff = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(osSaverOff.preferPowerEfficiency)
        assertTrue(osSaverOff.preferPowerEfficiencyChanged)

        // 3. Android Game Mode BATTERY.
        val gameBattery = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(gameMode = AndroidGameMode.BATTERY)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(gameBattery.preferPowerEfficiency)
        assertTrue(gameBattery.preferPowerEfficiencyChanged)

        val gameStandard = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(gameMode = AndroidGameMode.STANDARD)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(gameStandard.preferPowerEfficiency)
        assertTrue(gameStandard.preferPowerEfficiencyChanged)

        // 4. Picture-in-Picture mode.
        val pipOn = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(inPictureInPicture = true)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(pipOn.preferPowerEfficiency)
        assertTrue(pipOn.preferPowerEfficiencyChanged)

        val pipOff = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(pipOff.preferPowerEfficiency)
        assertTrue(pipOff.preferPowerEfficiencyChanged)

        // 5. Thermal pressure: ELEVATED (PRE_THROTTLE) and THROTTLING (THROTTLED), then recovery to NONE.
        val elevated = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(thermalHeadroom = 0.80f)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertEquals(ThermalPressure.ELEVATED, normal.powerState.copy(thermalHeadroom = 0.80f).thermalPressure)
        assertTrue(elevated.preferPowerEfficiency)
        assertTrue(elevated.preferPowerEfficiencyChanged)

        val throttled = coordinator.syncDisplayTelemetry(
            telemetry = normal.copy(powerState = normal.powerState.copy(thermalThrottling = true)),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(throttled.preferPowerEfficiency)
        assertFalse("Already active preferPowerEfficiency should not report changed", throttled.preferPowerEfficiencyChanged)

        val recovered = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(recovered.preferPowerEfficiency)
        assertTrue(recovered.preferPowerEfficiencyChanged)
        assertFalse(coordinator.preferPowerEfficiency)

        // Steady-state no-op preserves current preferPowerEfficiency with preferPowerEfficiencyChanged == false.
        val steady = coordinator.syncDisplayTelemetry(
            telemetry = normal,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertFalse(steady.preferPowerEfficiency)
        assertFalse(steady.preferPowerEfficiencyChanged)
    }

    @Test
    fun `rendered frames above 250 ms clamp into EMA, count as overloaded, never increment healthyFrames, and step down to CONSERVE`() {
        val gov = AdaptiveFrameGovernor(
            stepDownThresholdFrames = 3,
            stepUpThresholdFrames = 3,
            deviceTier = DeviceTier.STANDARD,
        )
        // Drive EMA low first so a single >250 ms frame at 24 FPS would still leave EMA below pressureThresholdMs
        // if severe stalls were not explicitly classified as overloaded.
        repeat(15) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 4_000_000L,
                targetFps = 24f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)

        // Repeated 300 ms frames must clamp into EMA, never count as healthy, and step FULL -> BALANCED -> CONSERVE.
        var previousEma = gov.currentSnapshot.emaFrameTimeMs
        repeat(3) {
            val snap = gov.recordFrameTimeNanos(
                frameDurationNanos = 300_000_000L,
                targetFps = 24f,
                batterySaverEnabled = false,
            )
            assertTrue("EMA must increase on clamped >250 ms stall", snap.emaFrameTimeMs > previousEma)
            assertTrue("EMA must remain bounded at 250 ms", snap.emaFrameTimeMs <= AdaptiveFrameGovernor.MAX_FRAME_SAMPLE_MS)
            previousEma = snap.emaFrameTimeMs
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        // Sustained >250 ms stalls transition BALANCED -> CONSERVE.
        repeat(3) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 350_000_000L,
                targetFps = 24f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)

        // Intermittent >250 ms stall while in low-EMA BALANCED must reset healthyFrames and prevent premature step-up.
        val intermittentGov = AdaptiveFrameGovernor(
            stepDownThresholdFrames = 3,
            stepUpThresholdFrames = 3,
            deviceTier = DeviceTier.STANDARD,
        )
        val _ = intermittentGov.recordFrameTimeNanos(
            frameDurationNanos = 0L,
            targetFps = 24f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.ELEVATED,
        )
        assertEquals(BudgetTier.BALANCED, intermittentGov.currentSnapshot.tier)

        // Two healthy frames at 24 FPS (ema < relaxThresholdMs = 32.5 ms) leave healthyFrames one short of step-up.
        repeat(2) {
            val _ = intermittentGov.recordFrameTimeNanos(
                frameDurationNanos = 4_000_000L,
                targetFps = 24f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(BudgetTier.BALANCED, intermittentGov.currentSnapshot.tier)

        // A single 320 ms stall must be classified as overloaded (never healthy) and reset healthyFrames to 0.
        val stallSnap = intermittentGov.recordFrameTimeNanos(
            frameDurationNanos = 320_000_000L,
            targetFps = 24f,
            batterySaverEnabled = false,
        )
        assertEquals(BudgetTier.BALANCED, stallSnap.tier)

        // Two more fast frames after the stall cannot reach stepUpThresholdFrames = 3 because healthyFrames was reset.
        repeat(2) {
            val _ = intermittentGov.recordFrameTimeNanos(
                frameDurationNanos = 4_000_000L,
                targetFps = 24f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(
            "Intermittent >250 ms stall must reset healthyFrames and prevent premature step-up",
            BudgetTier.BALANCED,
            intermittentGov.currentSnapshot.tier,
        )
    }

    @Test
    fun `Filament CPU deadline misses trigger V-Sync and budget step-down even when explicitGpuFallenBehind is false`() {
        val coordinator = createCoordinator(
            stepDownBehindFrames = 3,
            stepUpHealthyFrames = 5,
            stepDownThresholdFrames = 3,
            stepUpThresholdFrames = 5,
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
        assertFalse(coordinator.isGpuOverloaded)

        // Baseline frame establishes presentation timestamp.
        var nowNs = 1_000_000_000L
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
        )

        // Sustained Filament CPU-bound frames (25 ms work > 16.67 ms + 2 ms tolerance) with explicitGpuFallenBehind = false.
        var sawVsyncStepDown = false
        var sawBalanced = false
        repeat(8) {
            nowNs += 25_000_000L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 25_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                explicitGpuFallenBehind = false,
            )
            assertTrue("CPU work above 60 Hz deadline must flag deadlineMissed", result.deadlineMissed)
            if (result.vsyncDirty && coordinator.isGpuOverloaded) {
                sawVsyncStepDown = true
            }
            if (result.budget.tier == BudgetTier.BALANCED) {
                sawBalanced = true
            }
        }
        assertTrue("CPU deadline misses must step down AdaptiveVSyncController even when explicitGpuFallenBehind is false", sawVsyncStepDown)
        assertTrue("Expected isGpuOverloaded to be true after sustained Filament CPU misses", coordinator.isGpuOverloaded)
        assertTrue("Expected governor to step through BALANCED", sawBalanced)
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)
    }

    @Test
    fun `multi-second stalls keep EMA bounded at 250 ms and recover cleanly to FULL after healthy frames`() {
        val coordinator = createCoordinator(
            stepDownBehindFrames = 3,
            stepUpHealthyFrames = 5,
            stepDownThresholdFrames = 3,
            stepUpThresholdFrames = 5,
        )
        val fixed60Hz = DisplayPowerTelemetry(refreshRateHz = 60f)
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = fixed60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )

        var nowNs = 1_000_000_000L
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
        )

        // Repeated 5-second stalls drive governor to CONSERVE while keeping emaFrameTimeMs <= 250 ms.
        repeat(40) {
            nowNs += 5_000_000_000L
            val result = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                explicitGpuFallenBehind = false,
            )
            assertTrue(
                "EMA must stay clamped at or below 250 ms during multi-second stalls (was ${result.budget.emaFrameTimeMs})",
                result.budget.emaFrameTimeMs <= AdaptiveFrameGovernor.MAX_FRAME_SAMPLE_MS,
            )
        }
        assertTrue(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.CONSERVE, coordinator.currentBudget.tier)

        // Healthy 60 Hz frames decay the bounded 250 ms EMA and recover both V-Sync and BudgetTier.FULL.
        repeat(45) {
            nowNs += 16_666_667L
            val _ = coordinator.recordRenderedFrame(
                frameTimeNanos = nowNs,
                workNanos = 5_000_000L,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                explicitGpuFallenBehind = false,
            )
        }
        assertFalse("V-Sync load step-down should recover after sustained healthy frames", coordinator.isGpuOverloaded)
        assertEquals("Governor should recover to FULL without unbounded EMA decay delay", BudgetTier.FULL, coordinator.currentBudget.tier)
    }

    @Test
    fun `lifecycle reset and cubemap capture prevent multi-second pause gaps from triggering false stall overloads`() {
        val coordinator = createCoordinator(
            stepDownBehindFrames = 1,
            stepUpHealthyFrames = 5,
            stepDownThresholdFrames = 1,
            stepUpThresholdFrames = 5,
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )

        // 1. Lifecycle reset before a 2-second pause suppresses false stall on the first resumed frame.
        val _ = coordinator.recordRenderedFrame(
            frameTimeNanos = 1_000_000_000L,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        val _ = coordinator.resetOnLifecycleTransition(
            resetRenderedTimestamp = true,
            resetLoadState = true,
        )
        assertEquals(0L, coordinator.lastPresentedFrameNanos)

        val resumedAfterPause = coordinator.recordRenderedFrame(
            frameTimeNanos = 3_000_000_000L,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        assertEquals(0L, resumedAfterPause.presentedIntervalNanos)
        assertFalse(resumedAfterPause.deadlineMissed)
        assertFalse(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        // 2. Cubemap capture clears lastPresentedFrameNanos so the next normal frame after a 1-second gap is not a stall.
        val cubemapFrame = coordinator.recordRenderedFrame(
            frameTimeNanos = 4_000_000_000L,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            capturingCubemap = true,
        )
        assertEquals(0L, cubemapFrame.presentedIntervalNanos)
        assertEquals(0L, coordinator.lastPresentedFrameNanos)
        assertFalse(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)

        val resumedAfterCubemap = coordinator.recordRenderedFrame(
            frameTimeNanos = 5_000_000_000L,
            workNanos = 5_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        assertEquals(0L, resumedAfterCubemap.presentedIntervalNanos)
        assertFalse(resumedAfterCubemap.deadlineMissed)
        assertFalse(coordinator.isGpuOverloaded)
        assertEquals(BudgetTier.FULL, coordinator.currentBudget.tier)
    }

    @Test
    fun `Filament gpuWaitNanos produces non-zero ADPF GPU duration under backpressure`() {
        val coordinator = createCoordinator()
        val fixed60Hz = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(isCharging = true, batteryPercent = 100),
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = fixed60Hz,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )

        val baseline = coordinator.recordRenderedFrame(
            frameTimeNanos = 1_000_000_000L,
            workNanos = 6_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
            targetFps = 60f,
            gpuWaitNanos = 2_000_000L,
        )
        assertEquals(2_000_000L, baseline.adpfGpuDurationNanos)
        assertEquals(6_000_000L, baseline.adpfTotalDurationNanos)

        // Explicit Filament GPU backpressure with non-zero frameSwapPhaseNs -> non-zero adpfGpuDurationNanos.
        val swapWaitNanos = 8_500_000L
        val underBackpressure = coordinator.recordRenderedFrame(
            frameTimeNanos = 1_016_666_667L,
            workNanos = 6_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = true,
            targetFps = 60f,
            gpuWaitNanos = swapWaitNanos,
        )
        assertEquals(swapWaitNanos, underBackpressure.adpfGpuDurationNanos)
        assertTrue(underBackpressure.adpfTotalDurationNanos >= 6_000_000L + swapWaitNanos)

        // Deadline overrun driven by swap wait alone also reports non-zero adpfGpuDurationNanos.
        val heavySwapWaitNanos = 15_000_000L
        val deadlineFromSwap = coordinator.recordRenderedFrame(
            frameTimeNanos = 1_033_333_334L,
            workNanos = 6_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
            explicitGpuFallenBehind = false,
            targetFps = 60f,
            gpuWaitNanos = heavySwapWaitNanos,
        )
        assertTrue(deadlineFromSwap.deadlineMissed)
        assertEquals(heavySwapWaitNanos, deadlineFromSwap.adpfGpuDurationNanos)
    }

    @Test
    fun `buildThermalGovernorTelemetry reflects governor tier, thermal headroom, Battery Saver, Game Mode, and ADPF efficiency`() {
        val coordinator = createCoordinator()
        val nominalPower = DevicePowerState(
            isCharging = true,
            batteryPercent = 90,
            thermalHeadroom = 0.25f,
            gameMode = AndroidGameMode.STANDARD,
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f, powerState = nominalPower),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        val nominalTelemetry = coordinator.buildThermalGovernorTelemetry(nominalPower)
        assertEquals("FULL", nominalTelemetry.budgetTier)
        assertEquals("NONE", nominalTelemetry.thermalPressure)
        assertEquals(0.25f, nominalTelemetry.thermalHeadroom!!, 0.001f)
        assertEquals("NORMAL", nominalTelemetry.thermalHeadroomTier)
        assertFalse(nominalTelemetry.effectiveBatterySaver)
        assertEquals("STANDARD", nominalTelemetry.androidGameMode)
        assertFalse(nominalTelemetry.preferPowerEfficiency)
        assertFalse(nominalTelemetry.gpuOverloaded)

        val throttledPower = DevicePowerState(
            isCharging = false,
            batteryPercent = 45,
            osPowerSaveMode = true,
            thermalThrottling = true,
            isSevereThermal = true,
            thermalHeadroom = 0.96f,
            gameMode = AndroidGameMode.BATTERY,
        )
        val _ = coordinator.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(refreshRateHz = 60f, powerState = throttledPower),
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        val throttledTelemetry = coordinator.buildThermalGovernorTelemetry(throttledPower)
        assertEquals("CONSERVE", throttledTelemetry.budgetTier)
        assertEquals("THROTTLING", throttledTelemetry.thermalPressure)
        assertEquals(0.96f, throttledTelemetry.thermalHeadroom!!, 0.001f)
        assertEquals("THROTTLED", throttledTelemetry.thermalHeadroomTier)
        assertTrue(throttledTelemetry.effectiveBatterySaver)
        assertEquals("BATTERY", throttledTelemetry.androidGameMode)
        assertTrue(throttledTelemetry.preferPowerEfficiency)
    }
}
