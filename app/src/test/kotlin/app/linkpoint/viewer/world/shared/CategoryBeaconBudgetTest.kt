package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.BeaconClassifier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.ThermalPressure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryBeaconBudgetTest {
    private fun governorSnapshotFor(tier: AdaptiveFrameGovernor.BudgetTier): AdaptiveFrameGovernor.BudgetSnapshot {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 2, stepUpThresholdFrames = 4)
        return when (tier) {
            AdaptiveFrameGovernor.BudgetTier.FULL -> gov.currentSnapshot

            AdaptiveFrameGovernor.BudgetTier.BALANCED -> gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )

            AdaptiveFrameGovernor.BudgetTier.CONSERVE -> gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = true,
            )
        }
    }

    @Test
    fun highEndAndStandardKeepFull64BeaconsUnderNormalLoad() {
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val resolved = SharedEffectsBudgetResolver.resolve(
                preset = GraphicsPreset.ULTRA,
                deviceTier = tier,
                drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
                governorBudget = fullGov,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
            assertEquals(BeaconClassifier.DEFAULT_MAX_BEACONS, resolved.maxCategoryBeacons)
            assertEquals(
                SharedEffectsBudgetResolver.DEFAULT_CATEGORY_BEACON_REFRESH_INTERVAL_NS,
                resolved.categoryBeaconRefreshIntervalNs,
            )
        }
    }

    @Test
    fun constrainedDeviceCapsBeaconsAndLengthensRefreshIntervalFromFrameOne() {
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)
        val balancedGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.BALANCED)
        val conserveGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.CONSERVE)

        val constrainedFull = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.ULTRA,
            deviceTier = DeviceTier.CONSTRAINED,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            governorBudget = fullGov,
        )
        val constrainedBalanced = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.ULTRA,
            deviceTier = DeviceTier.CONSTRAINED,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            governorBudget = balancedGov,
        )
        val constrainedConserve = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.ULTRA,
            deviceTier = DeviceTier.CONSTRAINED,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            governorBudget = conserveGov,
        )

        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_CATEGORY_BEACONS, constrainedFull.maxCategoryBeacons)
        assertTrue(constrainedFull.maxCategoryBeacons > constrainedBalanced.maxCategoryBeacons)
        assertTrue(constrainedBalanced.maxCategoryBeacons > constrainedConserve.maxCategoryBeacons)
        assertTrue(constrainedConserve.maxCategoryBeacons >= SharedEffectsBudgetResolver.MIN_CATEGORY_BEACONS)
        assertTrue(
            constrainedFull.categoryBeaconRefreshIntervalNs >
                SharedEffectsBudgetResolver.DEFAULT_CATEGORY_BEACON_REFRESH_INTERVAL_NS,
        )
        assertTrue(
            constrainedBalanced.categoryBeaconRefreshIntervalNs > constrainedFull.categoryBeaconRefreshIntervalNs,
        )
        assertTrue(
            constrainedConserve.categoryBeaconRefreshIntervalNs > constrainedBalanced.categoryBeaconRefreshIntervalNs,
        )
    }

    @Test
    fun batterySaverThermalThrottlingAndDegradedGovernorScaleBeaconsMonotonically() {
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)
        val balancedGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.BALANCED)
        val conserveGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.CONSERVE)

        val highFull = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = 128f,
            governorBudget = fullGov,
        )
        val highBalanced = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = 128f,
            governorBudget = balancedGov,
        )
        val highConserve = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = 128f,
            governorBudget = conserveGov,
        )
        val highBatterySaver = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = 128f,
            governorBudget = fullGov,
            batterySaverEnabled = true,
        )
        val highThrottling = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = 128f,
            governorBudget = fullGov,
            thermalPressure = ThermalPressure.THROTTLING,
        )

        assertEquals(64, highFull.maxCategoryBeacons)
        assertEquals(32, highBalanced.maxCategoryBeacons)
        assertEquals(16, highConserve.maxCategoryBeacons)
        assertEquals(16, highBatterySaver.maxCategoryBeacons)
        assertEquals(16, highThrottling.maxCategoryBeacons)
        assertTrue(highBalanced.categoryBeaconRefreshIntervalNs > highFull.categoryBeaconRefreshIntervalNs)
        assertTrue(highConserve.categoryBeaconRefreshIntervalNs > highBalanced.categoryBeaconRefreshIntervalNs)
        assertEquals(
            highConserve.categoryBeaconRefreshIntervalNs,
            highBatterySaver.categoryBeaconRefreshIntervalNs,
        )
        assertEquals(
            highConserve.categoryBeaconRefreshIntervalNs,
            highThrottling.categoryBeaconRefreshIntervalNs,
        )
    }
}
