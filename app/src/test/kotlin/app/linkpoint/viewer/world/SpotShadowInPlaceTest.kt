package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.SPOT_SHADOW_BULB_RADIUS_METERS
import app.linkpoint.core.scene.SPOT_SHADOW_MAP_SIZE_DEFAULT
import app.linkpoint.core.scene.SPOT_SHADOW_MAP_SIZE_MAX
import app.linkpoint.core.scene.SPOT_SHADOW_MAP_SIZE_MIN
import app.linkpoint.core.scene.resolveSpotShadowContactShadows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin unit tests for in-place spotlight shadow toggling and
 * `buildSpotShadowOptions` configuration (`shadowFar` + tier-gated contact shadows).
 */
class SpotShadowInPlaceTest {
    @Test
    fun `shouldRebuildLightEntity returns false on same-type updates and true only on missing or type flips`() {
        // Shadow-only flips on an existing spotlight or point light stay in place.
        assertFalse(shouldRebuildLightEntity(previousIsSpot = true, currentIsSpot = true))
        assertFalse(shouldRebuildLightEntity(previousIsSpot = false, currentIsSpot = false))

        // Point <-> spot flips and missing previous spec require entity rebuild.
        assertTrue(shouldRebuildLightEntity(previousIsSpot = false, currentIsSpot = true))
        assertTrue(shouldRebuildLightEntity(previousIsSpot = true, currentIsSpot = false))
        assertTrue(shouldRebuildLightEntity(previousIsSpot = null, currentIsSpot = true))
        assertTrue(shouldRebuildLightEntity(previousIsSpot = null, currentIsSpot = false))
    }

    @Test
    fun `buildSpotShadowOptions configures shadowFar, contactShadows, mapSize, and biases`() {
        val enabled = buildSpotShadowOptions(
            mapSize = SPOT_SHADOW_MAP_SIZE_MAX,
            falloffMeters = 18.5f,
            contactShadows = true,
        )
        assertEquals(SPOT_SHADOW_MAP_SIZE_MAX, enabled.mapSize)
        assertEquals(0.001f, enabled.constantBias, 1e-6f)
        assertEquals(1.0f, enabled.normalBias, 1e-6f)
        assertEquals(SPOT_SHADOW_BULB_RADIUS_METERS, enabled.shadowBulbRadius, 1e-6f)
        assertEquals(18.5f, enabled.shadowFar, 1e-6f)
        assertTrue(enabled.screenSpaceContactShadows)

        val disabled = buildSpotShadowOptions(
            mapSize = SPOT_SHADOW_MAP_SIZE_MIN,
            falloffMeters = 6.0f,
            contactShadows = false,
        )
        assertEquals(SPOT_SHADOW_MAP_SIZE_MIN, disabled.mapSize)
        assertEquals(6.0f, disabled.shadowFar, 1e-6f)
        assertFalse(disabled.screenSpaceContactShadows)
    }

    @Test
    fun `buildSpotShadowOptions clamps small and non-finite falloffMeters to at least 1m`() {
        for (falloff in listOf(-5f, 0f, 0.25f, 0.99f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val opts = buildSpotShadowOptions(
                mapSize = SPOT_SHADOW_MAP_SIZE_DEFAULT,
                falloffMeters = falloff,
                contactShadows = false,
            )
            assertEquals("Expected shadowFar clamped to 1f for falloff=$falloff", 1f, opts.shadowFar, 1e-6f)
        }
    }

    @Test
    fun `buildSpotShadowOptions contactShadows respects tier and power gating`() {
        val standardEnabled = resolveSpotShadowContactShadows(
            shadowDetail = 2,
            gpuOverloaded = false,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.STANDARD,
        )
        assertTrue(
            buildSpotShadowOptions(
                mapSize = SPOT_SHADOW_MAP_SIZE_DEFAULT,
                falloffMeters = 12f,
                contactShadows = standardEnabled,
            ).screenSpaceContactShadows,
        )

        val constrainedDisabled = resolveSpotShadowContactShadows(
            shadowDetail = 3,
            gpuOverloaded = false,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertFalse(
            buildSpotShadowOptions(
                mapSize = SPOT_SHADOW_MAP_SIZE_MIN,
                falloffMeters = 12f,
                contactShadows = constrainedDisabled,
            ).screenSpaceContactShadows,
        )

        val overloadedDisabled = resolveSpotShadowContactShadows(
            shadowDetail = 3,
            gpuOverloaded = true,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.HIGH_END,
        )
        assertFalse(
            buildSpotShadowOptions(
                mapSize = SPOT_SHADOW_MAP_SIZE_MIN,
                falloffMeters = 12f,
                contactShadows = overloadedDisabled,
            ).screenSpaceContactShadows,
        )

        val batterySaverDisabled = resolveSpotShadowContactShadows(
            shadowDetail = 3,
            gpuOverloaded = false,
            batterySaverEnabled = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        assertFalse(
            buildSpotShadowOptions(
                mapSize = SPOT_SHADOW_MAP_SIZE_MIN,
                falloffMeters = 12f,
                contactShadows = batterySaverDisabled,
            ).screenSpaceContactShadows,
        )
    }
}
