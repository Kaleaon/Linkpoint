package app.linkpoint.core

import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.VideoBudgetTier
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.core.scene.VideoPolicyStopTrigger
import app.linkpoint.core.scene.VideoRecordingPolicy
import app.linkpoint.core.scene.VideoRecordingResolutionCap
import app.linkpoint.core.scene.VideoThermalLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRecordingPolicyTest {

    private val plentyStorage = VideoRecordingPolicy.MIN_START_FREE_STORAGE_BYTES * 4L

    @Test
    fun fullBudgetAndNormalThermalAllows1080pAtFullBitrateAndDuration() {
        val decision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 2,
            powerPolicy = FilamentPowerLoadPolicy(),
            thermalLevel = VideoThermalLevel.NONE,
            budgetTier = VideoBudgetTier.FULL,
            availableStorageBytes = plentyStorage,
        )

        assertTrue(decision.allowed)
        assertNull(decision.blockReason)
        assertEquals(VideoRecordingResolutionCap.FHD_1080P, decision.maxResolution)
        assertEquals(VideoRecordingPolicy.FULL_MAX_BITRATE_BPS, decision.maxBitrateBps)
        assertEquals(VideoRecordingPolicy.FULL_MAX_DURATION_MS, decision.maxDurationMs)
        assertEquals(VideoRecordingResolutionCap.FHD_1080P, decision.resolveResolution(VideoRecordingResolutionCap.FHD_1080P))
        assertEquals(12_000_000, decision.resolveBitrateBps(VideoRecordingResolutionCap.FHD_1080P))
        assertEquals(6_000_000, decision.resolveBitrateBps(VideoRecordingResolutionCap.HD_720P))
    }

    @Test
    fun blocksConstrainedDeviceLowPresetBatterySaverThermalThrottlingConserveGpuOverloadAndLowStorage() {
        val constrained = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.CONSTRAINED,
            graphicsPresetLevel = 3,
            availableStorageBytes = plentyStorage,
        )
        assertFalse(constrained.allowed)
        assertEquals(VideoPolicyBlockReason.CONSTRAINED_DEVICE, constrained.blockReason)
        assertEquals(0, constrained.resolveBitrateBps(VideoRecordingResolutionCap.HD_720P))

        val lowPreset = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.HIGH_END,
            graphicsPresetLevel = VideoRecordingPolicy.LOW_GRAPHICS_PRESET_LEVEL,
            availableStorageBytes = plentyStorage,
        )
        assertFalse(lowPreset.allowed)
        assertEquals(VideoPolicyBlockReason.LOW_GRAPHICS_PRESET, lowPreset.blockReason)

        val batterySaver = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            powerPolicy = FilamentPowerLoadPolicy(batterySaverEnabled = true),
            availableStorageBytes = plentyStorage,
        )
        assertFalse(batterySaver.allowed)
        assertEquals(VideoPolicyBlockReason.BATTERY_SAVER, batterySaver.blockReason)

        val thermalThrottling = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            thermalLevel = VideoThermalLevel.THROTTLING,
            availableStorageBytes = plentyStorage,
        )
        assertFalse(thermalThrottling.allowed)
        assertEquals(VideoPolicyBlockReason.THERMAL_THROTTLING, thermalThrottling.blockReason)

        val powerPolicyThermal = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            thermalLevel = VideoThermalLevel.NONE,
            availableStorageBytes = plentyStorage,
        )
        assertFalse(powerPolicyThermal.allowed)
        assertEquals(VideoPolicyBlockReason.THERMAL_THROTTLING, powerPolicyThermal.blockReason)

        val conserveTier = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.CONSERVE,
            availableStorageBytes = plentyStorage,
        )
        assertFalse(conserveTier.allowed)
        assertEquals(VideoPolicyBlockReason.CONSERVE_BUDGET, conserveTier.blockReason)

        val conservePolicy = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            powerPolicy = FilamentPowerLoadPolicy(conserveMode = true),
            availableStorageBytes = plentyStorage,
        )
        assertFalse(conservePolicy.allowed)
        assertEquals(VideoPolicyBlockReason.CONSERVE_BUDGET, conservePolicy.blockReason)

        val gpuOverloaded = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            powerPolicy = FilamentPowerLoadPolicy(gpuOverloaded = true),
            availableStorageBytes = plentyStorage,
        )
        assertFalse(gpuOverloaded.allowed)
        assertEquals(VideoPolicyBlockReason.GPU_OVERLOADED, gpuOverloaded.blockReason)

        val lowStorage = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            availableStorageBytes = VideoRecordingPolicy.MIN_START_FREE_STORAGE_BYTES - 1L,
        )
        assertFalse(lowStorage.allowed)
        assertEquals(VideoPolicyBlockReason.INSUFFICIENT_STORAGE, lowStorage.blockReason)
    }

    @Test
    fun balancedTierAndElevatedThermalClamp1080pTo720pWithCappedBitrateAndDuration() {
        val balanced = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.BALANCED,
            availableStorageBytes = plentyStorage,
        )
        assertTrue(balanced.allowed)
        assertNull(balanced.blockReason)
        assertEquals(VideoRecordingResolutionCap.HD_720P, balanced.maxResolution)
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_BITRATE_BPS, balanced.maxBitrateBps)
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_DURATION_MS, balanced.maxDurationMs)
        assertEquals(VideoRecordingResolutionCap.HD_720P, balanced.resolveResolution(VideoRecordingResolutionCap.FHD_1080P))
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_BITRATE_BPS, balanced.resolveBitrateBps(VideoRecordingResolutionCap.FHD_1080P))

        val elevatedThermal = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.HIGH_END,
            graphicsPresetLevel = 4,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            thermalLevel = VideoThermalLevel.ELEVATED,
            budgetTier = VideoBudgetTier.FULL,
            availableStorageBytes = plentyStorage,
        )
        assertTrue("ELEVATED thermal pressure should cap recording instead of blocking", elevatedThermal.allowed)
        assertEquals(VideoRecordingResolutionCap.HD_720P, elevatedThermal.maxResolution)
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_BITRATE_BPS, elevatedThermal.maxBitrateBps)
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_DURATION_MS, elevatedThermal.maxDurationMs)
        assertEquals(VideoRecordingResolutionCap.HD_720P, elevatedThermal.resolveResolution(VideoRecordingResolutionCap.FHD_1080P))
        assertEquals(VideoRecordingPolicy.CAPPED_MAX_BITRATE_BPS, elevatedThermal.resolveBitrateBps(VideoRecordingResolutionCap.FHD_1080P))
    }

    @Test
    fun evaluateActiveStopReasonCoversSevereThermalPolicyLowStorageAndDurationLimits() {
        val fullDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.FULL,
        )
        val balancedDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.BALANCED,
        )
        val blockedDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            powerPolicy = FilamentPowerLoadPolicy(batterySaverEnabled = true),
        )

        // Healthy active clip continues.
        assertNull(
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = fullDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 30_000L,
                availableStorageBytes = plentyStorage,
                isSevereThermal = false,
            ),
        )

        // Severe thermal stops immediately.
        assertEquals(
            VideoPolicyStopTrigger.SEVERE_THERMAL,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = fullDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 5_000L,
                availableStorageBytes = plentyStorage,
                isSevereThermal = true,
            ),
        )

        // Runtime policy block (Battery Saver / thermal throttling / CONSERVE) stops cleanly.
        assertEquals(
            VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = blockedDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 5_000L,
                availableStorageBytes = plentyStorage,
            ),
        )

        // Free cache storage falling below active safety floor stops cleanly.
        assertEquals(
            VideoPolicyStopTrigger.LOW_STORAGE,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = fullDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 5_000L,
                availableStorageBytes = VideoRecordingPolicy.MIN_ACTIVE_FREE_STORAGE_BYTES - 1L,
            ),
        )

        // Elapsed duration reaching cap stops cleanly (including mid-clip tightening to BALANCED).
        assertEquals(
            VideoPolicyStopTrigger.DURATION_LIMIT,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = fullDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = VideoRecordingPolicy.FULL_MAX_DURATION_MS,
                availableStorageBytes = plentyStorage,
            ),
        )
        assertEquals(
            VideoPolicyStopTrigger.DURATION_LIMIT,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = balancedDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = VideoRecordingPolicy.CAPPED_MAX_DURATION_MS,
                availableStorageBytes = plentyStorage,
            ),
        )
    }

    @Test
    fun evaluateActiveStopReasonEnforcesLiveResolutionAndBitrateCeilings() {
        val fullDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.FULL,
            thermalLevel = VideoThermalLevel.NONE,
        )
        val balancedDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.STANDARD,
            graphicsPresetLevel = 3,
            budgetTier = VideoBudgetTier.BALANCED,
            thermalLevel = VideoThermalLevel.NONE,
        )
        val elevatedThermalDecision = VideoRecordingPolicy.evaluate(
            deviceTier = DeviceTier.HIGH_END,
            graphicsPresetLevel = 4,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            thermalLevel = VideoThermalLevel.ELEVATED,
            budgetTier = VideoBudgetTier.FULL,
        )

        // Healthy 1080p 12 Mbps clip continues under FULL budget.
        assertNull(
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = fullDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.FHD_1080P,
                activeBitrateBps = 12_000_000,
            ),
        )

        // Active 1080p 12 Mbps clip stops cleanly when live limits drop to BALANCED (720p / 4 Mbps).
        assertEquals(
            VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = balancedDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.FHD_1080P,
                activeBitrateBps = 12_000_000,
            ),
        )

        // Active 1080p clip stops even when bitrate is under 4 Mbps because resolution exceeds 720p.
        assertEquals(
            VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = elevatedThermalDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.FHD_1080P,
                activeBitrateBps = 3_000_000,
            ),
        )

        // Active 720p 6 Mbps clip stops when bitrate ceiling drops to 4 Mbps under BALANCED or ELEVATED.
        assertEquals(
            VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = balancedDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.HD_720P,
                activeBitrateBps = 6_000_000,
            ),
        )
        assertEquals(
            VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY,
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = elevatedThermalDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.HD_720P,
                activeBitrateBps = 6_000_000,
            ),
        )

        // A 480p/720p clip at 2.5 Mbps stays within HD_720P and 4 Mbps caps under BALANCED and ELEVATED.
        assertNull(
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = balancedDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.HD_720P,
                activeBitrateBps = 2_500_000,
            ),
        )
        assertNull(
            VideoRecordingPolicy.evaluateActiveStopReason(
                decision = elevatedThermalDecision,
                activeMaxDurationMs = fullDecision.maxDurationMs,
                elapsedMs = 10_000L,
                availableStorageBytes = plentyStorage,
                activeResolution = VideoRecordingResolutionCap.HD_720P,
                activeBitrateBps = 2_500_000,
            ),
        )
    }
}
