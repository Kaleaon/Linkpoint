package app.linkpoint.core

import app.linkpoint.core.scene.CinematicLookCodec
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.StudioLight
import app.linkpoint.core.scene.StudioLightPlacement
import app.linkpoint.core.scene.StudioLightState
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioLightTest {

    private val eye = Vec3(128f, 128f, 30f)
    private val forward = Vec3(1f, 0f, 0f)
    private val up = Vec3(0f, 0f, 1f)

    @Test
    fun disabledOrZeroIntensityResolvesToNoLight() {
        assertNull(StudioLight.resolve(StudioLightState.DEFAULT, eye, forward, up, false))
        assertNull(
            StudioLight.resolve(
                StudioLightState(enabled = true, intensityCandela = 0f),
                eye,
                forward,
                up,
                false,
            ),
        )
    }

    @Test
    fun keyPlacementOffsetsRightUpAndForwardFromEye() {
        val resolved = StudioLight.resolve(
            StudioLightState(enabled = true, placement = StudioLightPlacement.KEY),
            eye,
            forward,
            up,
            thermalThrottling = false,
        )
        assertNotNull(resolved)
        resolved!!
        // Forward +X, up +Z -> camera right is -Y, so Key sits at -Y from eye.
        assertEquals(eye.x + 0.5f, resolved.position.x, 1e-4f)
        assertEquals(eye.y - 1.2f, resolved.position.y, 1e-4f)
        assertEquals(eye.z + 0.6f, resolved.position.z, 1e-4f)
        assertEquals(StudioLightState.DEFAULT_INTENSITY_CANDELA, resolved.intensityCandela, 1e-4f)
        assertFalse(resolved.thermallyCapped)
    }

    @Test
    fun fillAndKeySitOnOppositeSides() {
        val key = StudioLight.resolve(
            StudioLightState(enabled = true, placement = StudioLightPlacement.KEY),
            eye,
            forward,
            up,
            false,
        )!!
        val fill = StudioLight.resolve(
            StudioLightState(enabled = true, placement = StudioLightPlacement.FILL),
            eye,
            forward,
            up,
            false,
        )!!
        assertTrue(key.position.y < eye.y)
        assertTrue(fill.position.y > eye.y)
    }

    @Test
    fun thermalThrottlingCapsEffectiveIntensityButKeepsRequested() {
        val resolved = StudioLight.resolve(
            StudioLightState(enabled = true, intensityCandela = 200f),
            eye,
            forward,
            up,
            thermalThrottling = true,
        )!!
        assertEquals(StudioLightState.THERMAL_CAP_CANDELA, resolved.intensityCandela, 1e-4f)
        assertEquals(200f, resolved.requestedIntensityCandela, 1e-4f)
        assertTrue(resolved.thermallyCapped)

        val underCap = StudioLight.resolve(
            StudioLightState(enabled = true, intensityCandela = 30f),
            eye,
            forward,
            up,
            thermalThrottling = true,
        )!!
        assertEquals(30f, underCap.intensityCandela, 1e-4f)
        assertFalse(underCap.thermallyCapped)
    }

    @Test
    fun degenerateCameraBasisResolvesToNoLight() {
        val state = StudioLightState(enabled = true)
        assertNull(StudioLight.resolve(state, eye, Vec3(0f, 0f, 0f), up, false))
        assertNull(StudioLight.resolve(state, eye, forward, forward, false))
    }

    @Test
    fun colorTemperatureRunsWarmToCool() {
        val warm = StudioLight.colorTemperatureToRgb(2200f)
        assertEquals(1f, warm.first, 1e-4f)
        assertTrue(warm.third < warm.second)
        assertTrue(warm.second < warm.first)

        val neutral = StudioLight.colorTemperatureToRgb(6600f)
        assertTrue(neutral.first > 0.9f)
        assertTrue(neutral.second > 0.9f)
        assertTrue(neutral.third > 0.9f)

        val cool = StudioLight.colorTemperatureToRgb(7500f)
        assertEquals(1f, cool.third, 1e-4f)
        assertTrue(cool.first < cool.third)
    }

    @Test
    fun sanitizedClampsAndRejectsNonFinite() {
        val safe = StudioLightState(
            enabled = true,
            intensityCandela = Float.NaN,
            colorTemperatureKelvin = 99999f,
        ).sanitized()
        assertEquals(StudioLightState.DEFAULT_INTENSITY_CANDELA, safe.intensityCandela, 1e-4f)
        assertEquals(StudioLightState.MAX_COLOR_TEMPERATURE_KELVIN, safe.colorTemperatureKelvin, 1e-4f)
        assertTrue(safe.isClientOnly)
    }

    @Test
    fun studioLightRoundTripsThroughCinematicLookCodec() {
        val settings = CinematicLookSettings(
            studioLight = StudioLightState(
                enabled = true,
                placement = StudioLightPlacement.OVERHEAD,
                intensityCandela = 120f,
                colorTemperatureKelvin = 3200f,
            ),
        )
        val decoded = CinematicLookCodec.decodeSettings(CinematicLookCodec.encodeSettings(settings))
        assertEquals(settings.studioLight, decoded.studioLight)
        // Legacy payloads without the studio light object decode to the default.
        assertEquals(
            StudioLightState.DEFAULT,
            CinematicLookCodec.decodeSettings("{}").studioLight,
        )
    }
}
