package app.linkpoint.core

import app.linkpoint.core.scene.LightCandidate
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.selectNearbyLights
import org.junit.Assert.*
import org.junit.Test

/**
 * Nearby-light selection (design §6, E-3): `calc_light_dist` +
 * `calcNearbyLights` (`pipeline.cpp:10280` / `:10327`, 1-indexed raw lines),
 * pure candidate selection without the viewer's frame state (no fade
 * hysteresis, no already-nearby preference — later chunk).
 */
class NearbyLightsTest {
    private val cam = Vec3.ZERO

    private fun light(
        localId: Long,
        x: Float,
        radius: Float = 10f,
        intensity: Float = 1f,
        isMoving: Boolean = false,
        isSelected: Boolean = false,
    ) = LightCandidate(
        localId,
        Vec3(x, 0f, 0f),
        LightParams(1f, 1f, 1f, intensity, radius, 0.75f, 0f),
        isMoving,
        isSelected,
    )

    @Test fun intensityBelowThresholdIsExcluded() {
        // calc_light_dist returns max_dist when intensity < 0.001 (pipeline.cpp:10286).
        val lights = listOf(light(1, 12f, intensity = 0f), light(2, 12f, intensity = 0.0009f), light(3, 12f, intensity = 0.001f))
        val near = selectNearbyLights(lights, cam, farClip = 128f, deferred = true)
        assertEquals(listOf(3L), near.map { it.localId })
    }

    @Test fun selectedLightGetsHighestPriority() {
        // A selected light is distance 0 whatever its range (pipeline.cpp:10296-10303).
        val lights = listOf(light(1, 11f), light(2, 200f, isSelected = true))
        val near = selectNearbyLights(lights, cam, farClip = 128f, deferred = true)
        assertEquals(listOf(2L, 1L), near.map { it.localId })
        assertEquals(0f, near[0].distance, 0.001f)
    }

    @Test fun cameraInsideTheVolumeIsDistanceZero() {
        // dist = max(|pos - cam| - radius, 0) (pipeline.cpp:10306-10310).
        val near = selectNearbyLights(listOf(light(1, 5f)), cam, farClip = 128f, deferred = true)
        assertEquals(0f, near.single().distance, 0.001f)
    }

    @Test fun radiusZeroDoesNotExclude() {
        // No radius check exists in calc_light_dist: a radius-0 light is just far.
        val near = selectNearbyLights(listOf(light(1, 5f, radius = 0f)), cam, farClip = 128f, deferred = true)
        assertEquals(1, near.size)
        assertEquals(5f, near.single().distance, 0.001f)
    }

    @Test fun movingLightGetsASurfaceDistanceBonus() {
        // Moving: max(dist - radius*0.25, 0) on the SURFACE distance (pipeline.cpp:10312-10319).
        // At raw distance 12 with radius 10 the static light is at 2.0, the moving one at 0.0.
        val static = selectNearbyLights(listOf(light(1, 12f)), cam, farClip = 128f, deferred = true).single()
        assertEquals(2f, static.distance, 0.001f)
        val moving = selectNearbyLights(listOf(light(1, 12f, isMoving = true)), cam, farClip = 128f, deferred = true).single()
        assertEquals(0f, moving.distance, 0.001f)
    }

    @Test fun nonDeferredKeepsSixClosest() {
        // MAX_LOCAL_LIGHTS = 6 caps the set only in non-deferred mode (pipeline.cpp:10356).
        val lights = (1L..8L).map { light(it, 10f + it) } // surface distances 1..8
        val near = selectNearbyLights(lights, cam, farClip = 128f, deferred = false)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), near.map { it.localId })
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f, 6f), near.map { it.distance })
    }

    @Test fun deferredIsUncapped() {
        // In deferred mode every in-range light joins mNearbyLights (pipeline.cpp:10599-10603).
        val lights = (1L..8L).map { light(it, 10f + it) }
        val near = selectNearbyLights(lights, cam, farClip = 128f, deferred = true)
        assertEquals((1L..8L).toList(), near.map { it.localId })
    }

    @Test fun maxDistIsFarClipDeferredAndCappedOtherwise() {
        // Deferred max_dist = RenderFarClip; else min(RenderFarClip, LIGHT_MAX_RADIUS*4 = 80).
        val far = light(1, 100f) // surface distance 90
        assertTrue(selectNearbyLights(listOf(far), cam, farClip = 128f, deferred = true).isNotEmpty())
        assertTrue(selectNearbyLights(listOf(far), cam, farClip = 128f, deferred = false).isEmpty())
        val beyond = light(2, 140f) // surface distance 130
        assertTrue(selectNearbyLights(listOf(beyond), cam, farClip = 128f, deferred = true).isEmpty())
    }

    @Test fun localLightCountBelowOneReturnsEmpty() {
        val lights = listOf(light(1, 11f))
        assertTrue(selectNearbyLights(lights, cam, farClip = 128f, deferred = true, localLightCount = 0).isEmpty())
        assertTrue(selectNearbyLights(lights, cam, farClip = 128f, deferred = true, localLightCount = -5).isEmpty())
    }

    @Test fun resultsAreClosestFirst() {
        val lights = listOf(light(1, 15f), light(2, 11f), light(3, 13f))
        val near = selectNearbyLights(lights, cam, farClip = 128f, deferred = true)
        assertEquals(listOf(2L, 3L, 1L), near.map { it.localId })
    }
}
