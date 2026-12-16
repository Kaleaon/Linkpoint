package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_BALANCED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_CONSTRAINED_BALANCED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_CONSTRAINED_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_FULL_CADENCE_FRAMES
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_MAX_STALE_FRAMES
import app.linkpoint.viewer.world.gles.isGlesOptionalPostAllowed
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowMapSize
import app.linkpoint.viewer.world.gles.resolveGlesSunShadowMotionCadence
import app.linkpoint.viewer.world.gles.resolveGlesSurfaceScale
import app.linkpoint.viewer.world.gles.shouldRedrawGlesSunShadowMap
import app.linkpoint.viewer.world.gles.shouldRenderGlesSunShadowMap
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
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
        assertEquals(60f, initialSync.decision.targetFps, 0.01f)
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
    fun `ADPF timing fields capture CPU work, GLES swap wait, GPU backpressure inflation, and skipped frames`() {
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

        // 2. Healthy GLES frame with swapBuffers wait reports separate CPU and GPU wait durations.
        nowNs += 16_666_667L
        val glesSwapWait = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 4_500_000L,
            gpuWaitNanos = 3_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        assertFalse(glesSwapWait.deadlineMissed)
        assertEquals(4_500_000L, glesSwapWait.adpfCpuDurationNanos)
        assertEquals(3_000_000L, glesSwapWait.adpfGpuDurationNanos)
        assertEquals(7_500_000L, glesSwapWait.adpfTotalDurationNanos)

        // 3. Filament explicitGpuFallenBehind inflates ADPF total and GPU durations past target interval.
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
        assertEquals(
            gpuBehind.adpfTotalDurationNanos - gpuBehind.adpfCpuDurationNanos,
            gpuBehind.adpfGpuDurationNanos,
        )
        assertTrue(gpuBehind.adpfGpuDurationNanos > 0L)

        // 4. Missed V-Sync deadline inflates ADPF total to at least the presented interval.
        nowNs += 33_333_333L
        val missed = coordinator.recordRenderedFrame(
            frameTimeNanos = nowNs,
            workNanos = 5_000_000L,
            gpuWaitNanos = 8_000_000L,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.NONE,
        )
        assertTrue(missed.deadlineMissed)
        assertEquals(5_000_000L, missed.adpfCpuDurationNanos)
        assertEquals(33_333_333L, missed.adpfTotalDurationNanos)
        assertEquals(28_333_333L, missed.adpfGpuDurationNanos)

        // 5. Skipped beginFrame emits inflated ADPF overrun duration while keeping effectiveFrameDurationNanos == 0.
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
        assertEquals(
            skipped.adpfTotalDurationNanos - skipped.adpfCpuDurationNanos,
            skipped.adpfGpuDurationNanos,
        )
        assertTrue(skipped.adpfGpuDurationNanos > 0L)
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
}
