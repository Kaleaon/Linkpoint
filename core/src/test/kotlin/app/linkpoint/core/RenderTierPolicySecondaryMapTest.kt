package app.linkpoint.core

import app.linkpoint.core.scene.RenderTierPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderTierPolicySecondaryMapTest {
    @Test
    fun `STANDARD and HIGH_END allow full-resolution unrestricted secondary material maps`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val policy = RenderTierPolicy.forTier(tier)
            assertTrue(policy.allowSecondaryMaterialMaps)
            assertEquals(1, policy.secondaryMapDimensionDivisor)
            assertEquals(RenderTierPolicy.UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION, policy.secondaryMapMaxDimension)
            assertEquals(
                RenderTierPolicy.UNRESTRICTED_SECONDARY_MAP_DISTANCE_METERS,
                policy.secondaryMapMaxDistanceMeters,
                0f,
            )

            assertEquals(2048, policy.resolveSecondaryMapTargetDimension(2048))
            assertEquals(1024, policy.resolveSecondaryMapTargetDimension(1024))
            assertEquals(512, policy.resolveSecondaryMapTargetDimension(512))
            assertEquals(128, policy.resolveSecondaryMapTargetDimension(128))
            assertTrue(policy.allowsSecondaryMapsAtDistance(0f))
            assertTrue(policy.allowsSecondaryMapsAtDistance(128f))
            assertTrue(policy.allowsSecondaryMapsAtDistance(512f))
        }
    }

    @Test
    fun `CONSTRAINED caps secondary map resolution and applies distance cutoff with hysteresis`() {
        val policy = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED)
        assertTrue(policy.allowSecondaryMaterialMaps)
        assertEquals(RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_DIMENSION_DIVISOR, policy.secondaryMapDimensionDivisor)
        assertEquals(RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_MAX_DIMENSION, policy.secondaryMapMaxDimension)
        assertEquals(
            RenderTierPolicy.CONSTRAINED_SECONDARY_MAP_MAX_DISTANCE_METERS,
            policy.secondaryMapMaxDistanceMeters,
            0f,
        )

        // Dimension divisor + max dimension cap
        assertEquals(256, policy.resolveSecondaryMapTargetDimension(1024))
        assertEquals(256, policy.resolveSecondaryMapTargetDimension(512))
        assertEquals(128, policy.resolveSecondaryMapTargetDimension(256))
        assertEquals(64, policy.resolveSecondaryMapTargetDimension(128))
        assertEquals(64, policy.resolveSecondaryMapTargetDimension(64))

        // Distance cutoff with hysteresis avoids oscillation around 24m
        assertTrue(policy.allowsSecondaryMapsAtDistance(24f, currentlyBound = false))
        assertFalse(policy.allowsSecondaryMapsAtDistance(24.5f, currentlyBound = false))
        assertTrue(policy.allowsSecondaryMapsAtDistance(26f, currentlyBound = true))
        assertTrue(policy.allowsSecondaryMapsAtDistance(28f, currentlyBound = true))
        assertFalse(policy.allowsSecondaryMapsAtDistance(28.5f, currentlyBound = true))
        assertFalse(policy.allowsSecondaryMapsAtDistance(Float.NaN, currentlyBound = true))
    }

    @Test
    fun `disabling secondary maps in policy returns zero target dimension and denies all distances`() {
        val disabled = RenderTierPolicy.CONSTRAINED.copy(allowSecondaryMaterialMaps = false)
        assertEquals(0, disabled.resolveSecondaryMapTargetDimension(512))
        assertFalse(disabled.allowsSecondaryMapsAtDistance(0f, currentlyBound = false))
        assertFalse(disabled.allowsSecondaryMapsAtDistance(0f, currentlyBound = true))
    }
}
