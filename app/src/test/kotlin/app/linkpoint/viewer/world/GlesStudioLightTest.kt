package app.linkpoint.viewer.world

import app.linkpoint.core.scene.ResolvedStudioLight
import app.linkpoint.core.scene.StudioLightState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesLightUniform
import app.linkpoint.viewer.world.gles.glesStudioLightUniform
import app.linkpoint.viewer.world.gles.mergeGlesStudioLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral vectors for the GLES studio-light uniform mapping and slot merge. */
class GlesStudioLightTest {
    private fun resolved(intensityCandela: Float) = ResolvedStudioLight(
        position = Vec3(1f, 2f, 3f),
        colorR = 1f,
        colorG = 0.5f,
        colorB = 0.25f,
        intensityCandela = intensityCandela,
        requestedIntensityCandela = intensityCandela,
        falloffMeters = StudioLightState.FALLOFF_METERS,
        thermallyCapped = false,
    )

    private fun prim(x: Float) = GlesLightUniform(
        x = x,
        y = 0f,
        z = 0f,
        radius = 10f,
        r = 1f,
        g = 1f,
        b = 1f,
        intensity = 1f,
    )

    @Test
    fun defaultIntensityMapsToOneFullPrimLight() {
        val uniform = glesStudioLightUniform(
            resolved(StudioLightState.DEFAULT_INTENSITY_CANDELA),
        )
        assertEquals(1f, uniform.intensity, 0.0001f)
        assertEquals(StudioLightState.FALLOFF_METERS, uniform.radius, 0.0001f)
        assertEquals(1f, uniform.x, 0.0001f)
        assertEquals(2f, uniform.y, 0.0001f)
        assertEquals(3f, uniform.z, 0.0001f)
        assertEquals(0.5f, uniform.g, 0.0001f)
    }

    @Test
    fun thermalCapAndMaximumScaleRelativeToDefault() {
        val capped = glesStudioLightUniform(
            resolved(StudioLightState.THERMAL_CAP_CANDELA),
        )
        assertEquals(
            StudioLightState.THERMAL_CAP_CANDELA /
                StudioLightState.DEFAULT_INTENSITY_CANDELA,
            capped.intensity,
            0.0001f,
        )
        val maximum = glesStudioLightUniform(
            resolved(StudioLightState.MAX_INTENSITY_CANDELA),
        )
        assertEquals(4f, maximum.intensity, 0.0001f)
    }

    @Test
    fun studioLightReservesFirstSlotWithinBudget() {
        val studio = prim(99f)
        val selected = listOf(prim(1f), prim(2f), prim(3f))
        val merged = mergeGlesStudioLight(selected, studio, maxLights = 2)
        assertEquals(listOf(studio, selected[0]), merged)
    }

    @Test
    fun mergeWithoutStudioLightTruncatesToBudget() {
        val selected = listOf(prim(1f), prim(2f), prim(3f))
        assertEquals(selected.take(2), mergeGlesStudioLight(selected, null, 2))
        assertEquals(selected, mergeGlesStudioLight(selected, null, 8))
    }

    @Test
    fun zeroBudgetEmitsNothing() {
        assertTrue(mergeGlesStudioLight(listOf(prim(1f)), prim(99f), 0).isEmpty())
        assertTrue(mergeGlesStudioLight(emptyList(), prim(99f), 0).isEmpty())
    }
}
