package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarReskinDistancePolicyTest {

    @Test
    fun `gpu-skinned avatar bodies reskin up to 96m and stop beyond 96m`() {
        val limitD2 = avatarReskinMaxDistanceSq(isGpuSkinned = true)
        assertEquals(WORLD_AVATAR_GPU_SKIN_DISTANCE * WORLD_AVATAR_GPU_SKIN_DISTANCE, limitD2, 0.001f)

        assertTrue("GPU-skinned body at 48m should reskin", 48f * 48f <= limitD2)
        assertTrue("GPU-skinned body at 72m should reskin", 72f * 72f <= limitD2)
        assertTrue("GPU-skinned body at 96m should reskin", 96f * 96f <= limitD2)
        assertFalse("GPU-skinned body beyond 96m (96.1m) should not reskin", 96.1f * 96.1f <= limitD2)
        assertFalse("GPU-skinned body beyond 96m (100m) should not reskin", 100f * 100f <= limitD2)
    }

    @Test
    fun `cpu-skinned avatar bodies reskin up to 48m and stop at 50m`() {
        val limitD2 = avatarReskinMaxDistanceSq(isGpuSkinned = false)
        assertEquals(WORLD_AVATAR_SKIN_DISTANCE * WORLD_AVATAR_SKIN_DISTANCE, limitD2, 0.001f)

        assertTrue("CPU-skinned body at 48m should reskin", 48f * 48f <= limitD2)
        assertFalse("CPU-skinned body at 50m should not reskin", 50f * 50f <= limitD2)
        assertFalse("CPU-skinned body at 72m should not reskin", 72f * 72f <= limitD2)
        assertFalse("CPU-skinned body at 96m should not reskin", 96f * 96f <= limitD2)
    }

    @Test
    fun `helper selects explicit maxGpuSkinD2 or maxSkinD2 overrides`() {
        assertEquals(1600f, avatarReskinMaxDistanceSq(isGpuSkinned = false, maxSkinD2 = 1600f, maxGpuSkinD2 = 6400f), 0.001f)
        assertEquals(6400f, avatarReskinMaxDistanceSq(isGpuSkinned = true, maxSkinD2 = 1600f, maxGpuSkinD2 = 6400f), 0.001f)
    }

    @Test
    fun `resolveAvatarSkinDistances preserves 48m CPU and 96m GPU for normal STANDARD and HIGH_END sessions`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (budget in listOf(AdaptiveFrameGovernor.BudgetTier.FULL, AdaptiveFrameGovernor.BudgetTier.BALANCED)) {
                val resolved = WorldRenderOptimization.resolveAvatarSkinDistances(
                    deviceTier = tier,
                    budgetTier = budget,
                    batterySaverEnabled = false,
                    drawDistanceMeters = 128f,
                )
                assertEquals(WORLD_AVATAR_SKIN_DISTANCE, resolved.cpuDistanceMeters, 0.001f)
                assertEquals(WORLD_AVATAR_GPU_SKIN_DISTANCE, resolved.gpuDistanceMeters, 0.001f)
                assertEquals(WORLD_AVATAR_SKIN_DISTANCE, resolved.activeDistanceMeters(gpuSkinningEnabled = false), 0.001f)
                assertEquals(WORLD_AVATAR_GPU_SKIN_DISTANCE, resolved.activeDistanceMeters(gpuSkinningEnabled = true), 0.001f)
            }
        }
    }

    @Test
    fun `resolveAvatarSkinDistances scales down for CONSTRAINED tier, CONSERVE budget, and effectiveBatterySaver`() {
        val constrained = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
            batterySaverEnabled = false,
            drawDistanceMeters = 128f,
        )
        assertEquals(36f, constrained.cpuDistanceMeters, 0.001f)
        assertEquals(72f, constrained.gpuDistanceMeters, 0.001f)

        val conserve = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = false,
            drawDistanceMeters = 128f,
        )
        assertEquals(36f, conserve.cpuDistanceMeters, 0.001f)
        assertEquals(72f, conserve.gpuDistanceMeters, 0.001f)

        val pacing = SharedFramePacingCoordinator(deviceTier = DeviceTier.STANDARD)
        val syncResult = pacing.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(powerState = DevicePowerState(osPowerSaveMode = true)),
            vsyncMode = VSyncMode.DEFAULT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(syncResult.telemetryChanged)
        assertTrue(pacing.effectiveBatterySaver)

        val batterySaver = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = pacing.effectiveBatterySaver,
            drawDistanceMeters = 128f,
        )
        assertEquals(31.2f, batterySaver.cpuDistanceMeters, 0.001f)
        assertEquals(62.4f, batterySaver.gpuDistanceMeters, 0.001f)

        val stacked = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = true,
            drawDistanceMeters = 128f,
        )
        assertTrue(stacked.cpuDistanceMeters < batterySaver.cpuDistanceMeters)
        assertTrue(stacked.gpuDistanceMeters < batterySaver.gpuDistanceMeters)
        assertTrue(stacked.cpuDistanceMeters >= WorldRenderOptimization.AVATAR_SKIN_MIN_CPU_DISTANCE_METERS)
        assertTrue(stacked.gpuDistanceMeters >= WorldRenderOptimization.AVATAR_SKIN_MIN_GPU_DISTANCE_METERS)

        // Verify squared limits integrate cleanly with avatarReskinMaxDistanceSq.
        assertEquals(
            stacked.cpuDistanceSq,
            avatarReskinMaxDistanceSq(isGpuSkinned = false, maxSkinD2 = stacked.cpuDistanceSq, maxGpuSkinD2 = stacked.gpuDistanceSq),
            0.001f,
        )
        assertEquals(
            stacked.gpuDistanceSq,
            avatarReskinMaxDistanceSq(isGpuSkinned = true, maxSkinD2 = stacked.cpuDistanceSq, maxGpuSkinD2 = stacked.gpuDistanceSq),
            0.001f,
        )
    }

    @Test
    fun `resolveAvatarSkinDistances clamps to draw distance and preserves minimum floors`() {
        // 64m draw distance clamps GPU (96m -> 64m) while keeping CPU (48m).
        val draw64 = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = false,
            drawDistanceMeters = 64f,
        )
        assertEquals(48f, draw64.cpuDistanceMeters, 0.001f)
        assertEquals(64f, draw64.gpuDistanceMeters, 0.001f)

        // 32m draw distance clamps both CPU and GPU to 32m.
        val draw32 = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = false,
            drawDistanceMeters = 32f,
        )
        assertEquals(32f, draw32.cpuDistanceMeters, 0.001f)
        assertEquals(32f, draw32.gpuDistanceMeters, 0.001f)

        // Minimum floors (16m CPU / 24m GPU) prevent excessive contraction when draw distance allows.
        val floorEnforced = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = true,
            drawDistanceMeters = 64f,
            baseCpuDistanceMeters = 32f,
            baseGpuDistanceMeters = 48f,
        )
        assertEquals(WorldRenderOptimization.AVATAR_SKIN_MIN_CPU_DISTANCE_METERS, floorEnforced.cpuDistanceMeters, 0.001f)
        assertEquals(WorldRenderOptimization.AVATAR_SKIN_MIN_GPU_DISTANCE_METERS, floorEnforced.gpuDistanceMeters, 0.001f)

        // When draw distance is shorter than the floors (12m), both limits remain bounded by draw distance.
        val shortDraw = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = true,
            drawDistanceMeters = 12f,
        )
        assertEquals(12f, shortDraw.cpuDistanceMeters, 0.001f)
        assertEquals(12f, shortDraw.gpuDistanceMeters, 0.001f)
    }
}
