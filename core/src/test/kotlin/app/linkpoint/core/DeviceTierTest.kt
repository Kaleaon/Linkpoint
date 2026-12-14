package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTierTest {

    @Test
    fun `isLowRamDevice always classifies as CONSTRAINED even with high RAM or performance class`() {
        val profile = DeviceHardwareProfile(
            isLowRamDevice = true,
            totalRamBytes = 12L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 512,
            largeMemoryClassMb = 1024,
            maxHeapBytes = 1024L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(profile))
    }

    @Test
    fun `totalRamBytes at or below 3 GiB classifies as CONSTRAINED and above 3 GiB as STANDARD`() {
        val exactThreeGib = DeviceHardwareProfile(
            totalRamBytes = 3L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(exactThreeGib))

        val twoGib = DeviceHardwareProfile(
            totalRamBytes = 2L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(twoGib))

        val justAboveThreeGib = DeviceHardwareProfile(
            totalRamBytes = 3L * DeviceTierThresholds.BYTES_PER_GIB + 1L,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(justAboveThreeGib))
    }

    @Test
    fun `maxHeapBytes at or below 256 MiB classifies as CONSTRAINED including 192 MiB bug report`() {
        val bugReport192Mib = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 4L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 192,
            largeMemoryClassMb = 192,
            maxHeapBytes = 192L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(bugReport192Mib))

        val exact256Mib = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 256L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(exact256Mib))

        val justAbove256Mib = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 256L * DeviceTierThresholds.BYTES_PER_MIB + 1L,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(justAbove256Mib))
    }

    @Test
    fun `mid-range and unpopulated profiles classify as STANDARD`() {
        val midRange = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            largeMemoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 31,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(midRange))

        val unknownMetrics = DeviceHardwareProfile()
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(unknownMetrics))
    }

    @Test
    fun `8 GiB RAM or mediaPerformanceClass 33 and above classifies as HIGH_END`() {
        val eightGib = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 0,
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(eightGib))

        val perfClass33 = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 33,
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(perfClass33))

        val perfClass32 = perfClass33.copy(mediaPerformanceClass = 32)
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(perfClass32))
    }

    @Test
    fun `DeviceTierDefaults provides safe budgets for CONSTRAINED and preserves flagship defaults`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        assertEquals(DeviceTier.CONSTRAINED, constrained.tier)
        assertEquals(0, constrained.shadowDetail)
        assertEquals("off", constrained.ssaoQualityKey)
        assertFalse(constrained.glowOn)
        assertFalse(constrained.dynamicSkyIbl)
        assertEquals(64f, constrained.drawDistanceMeters, 0.001f)
        assertEquals(500, constrained.maxDrawnObjects)
        assertEquals(128, constrained.vramBudgetMb)
        assertFalse(constrained.predictiveTexturePreloading)
        assertFalse(constrained.keepWorldSceneInBackground)
        assertFalse(constrained.crtEffectsEnabled)
        assertFalse(constrained.glassEffectsEnabled)
        assertEquals(512, constrained.cacheTotalLimitMb)
        assertEquals("low", constrained.recommendedGraphicsPresetKey)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val defaults = DeviceTierDefaults.forTier(tier)
            assertEquals(tier, defaults.tier)
            assertEquals(SHADOW_DETAIL_DEFAULT, defaults.shadowDetail)
            assertEquals("medium", defaults.ssaoQualityKey)
            assertEquals(GLOW_DEFAULT, defaults.glowOn)
            assertTrue(defaults.dynamicSkyIbl)
            assertEquals(128f, defaults.drawDistanceMeters, 0.001f)
            assertEquals(1000, defaults.maxDrawnObjects)
            assertEquals(256, defaults.vramBudgetMb)
            assertTrue(defaults.predictiveTexturePreloading)
            assertTrue(defaults.keepWorldSceneInBackground)
            assertTrue(defaults.crtEffectsEnabled)
            assertTrue(defaults.glassEffectsEnabled)
            assertEquals(AssetCacheManager.DEFAULT_TOTAL_CACHE_MB, defaults.cacheTotalLimitMb)
        }
        assertEquals("mid", DeviceTierDefaults.STANDARD.recommendedGraphicsPresetKey)
        assertEquals("high", DeviceTierDefaults.HIGH_END.recommendedGraphicsPresetKey)
    }
}
