package app.linkpoint.core

import app.linkpoint.core.scene.AdaptiveExposure
import app.linkpoint.core.scene.BOUNCE_LIGHT_OFF
import app.linkpoint.core.scene.BOUNCE_LIGHT_STRONG
import app.linkpoint.core.scene.BOUNCE_LIGHT_TINT
import app.linkpoint.core.scene.BounceLight
import app.linkpoint.core.scene.clampBounceLightLevel
import app.linkpoint.core.scene.exposureLuminanceProxy
import app.linkpoint.core.scene.luminance709
import app.linkpoint.core.scene.resolveBounceLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Afterlight-study interior bounce tint + adaptive exposure
 * (core/scene/InteriorLight.kt): ladder gating, tint scaling by
 * available light and ambient headroom, slow-refresh smoothing, and
 * the asymmetric eye-adaptation state machine.
 */
class InteriorLightTest {
    private val daylightAmbient = floatArrayOf(0.35f, 0.38f, 0.45f)
    private val daylightSun = floatArrayOf(0.9f, 0.85f, 0.75f)
    private val blueSky = floatArrayOf(0.36f, 0.56f, 0.86f)

    @Test
    fun ladderClampsAndResolves() {
        assertEquals(BOUNCE_LIGHT_OFF, clampBounceLightLevel(-3))
        assertEquals(BOUNCE_LIGHT_STRONG, clampBounceLightLevel(99))
        assertFalse(resolveBounceLight(BOUNCE_LIGHT_OFF).enabled)
        assertTrue(resolveBounceLight(BOUNCE_LIGHT_TINT).enabled)
        assertTrue(
            resolveBounceLight(BOUNCE_LIGHT_STRONG).strength >
                resolveBounceLight(BOUNCE_LIGHT_TINT).strength,
        )
        assertTrue(
            resolveBounceLight(BOUNCE_LIGHT_STRONG).refreshTauSeconds <
                resolveBounceLight(BOUNCE_LIGHT_TINT).refreshTauSeconds,
        )
    }

    @Test
    fun offReturnsAmbientUnchanged() {
        val bounce = BounceLight()
        val out = bounce.update(BOUNCE_LIGHT_OFF, daylightAmbient, daylightSun, blueSky, 1f)
        assertEquals(daylightAmbient[0], out[0], 1e-6f)
        assertEquals(daylightAmbient[1], out[1], 1e-6f)
        assertEquals(daylightAmbient[2], out[2], 1e-6f)
    }

    @Test
    fun tintLiftsDarkAmbientTowardDominantColour() {
        val bounce = BounceLight()
        val darkAmbient = floatArrayOf(0.05f, 0.05f, 0.06f)
        val out = bounce.update(BOUNCE_LIGHT_TINT, darkAmbient, daylightSun, blueSky, 1f)
        // Lifted on every channel, blue most (sky-dominant tint).
        assertTrue(out[0] > darkAmbient[0])
        assertTrue(out[1] > darkAmbient[1])
        assertTrue(out[2] > darkAmbient[2])
        assertTrue(out[2] - darkAmbient[2] > out[0] - darkAmbient[0])
        // Bounded: never a daylight ambient out of a dark room.
        assertTrue(luminance709(out[0], out[1], out[2]) < 0.35f)
    }

    @Test
    fun nightBouncesAlmostNothing() {
        val bounce = BounceLight()
        val nightAmbient = floatArrayOf(0.01f, 0.01f, 0.015f)
        val moon = floatArrayOf(0.008f, 0.008f, 0.015f)
        val nightSky = floatArrayOf(0.01f, 0.015f, 0.04f)
        val out = bounce.update(BOUNCE_LIGHT_STRONG, nightAmbient, moon, nightSky, 1f)
        assertTrue(luminance709(out[0], out[1], out[2]) < 0.05f)
    }

    @Test
    fun brightAmbientNeedsNoLift() {
        val bounce = BounceLight()
        val bright = floatArrayOf(0.85f, 0.88f, 0.92f)
        val out = bounce.update(BOUNCE_LIGHT_STRONG, bright, daylightSun, blueSky, 1f)
        assertEquals(bright[0], out[0], 0.02f)
        assertEquals(bright[1], out[1], 0.02f)
        assertEquals(bright[2], out[2], 0.02f)
    }

    @Test
    fun tintSmoothsAcrossSkyChanges() {
        val bounce = BounceLight()
        val darkAmbient = floatArrayOf(0.05f, 0.05f, 0.06f)
        val first = bounce.update(BOUNCE_LIGHT_TINT, darkAmbient, daylightSun, blueSky, 1f)
        // Sky swings warm; one 1s step at tau=4s moves only partway.
        val warmSky = floatArrayOf(0.9f, 0.5f, 0.25f)
        val second = bounce.update(BOUNCE_LIGHT_TINT, darkAmbient, daylightSun, warmSky, 1f)
        assertTrue(second[0] > first[0])
        assertTrue(second[2] < first[2])
        // Repeated steps converge near the warm target.
        var out = second
        repeat(30) { out = bounce.update(BOUNCE_LIGHT_TINT, darkAmbient, daylightSun, warmSky, 1f) }
        assertTrue(out[0] - darkAmbient[0] > out[2] - darkAmbient[2])
    }

    @Test
    fun currentTintExposesIsolatedDeltaAndResetsWhenOff() {
        val bounce = BounceLight()
        val initial = bounce.currentTint()
        assertEquals(0f, initial[0], 1e-6f)
        assertEquals(0f, initial[1], 1e-6f)
        assertEquals(0f, initial[2], 1e-6f)

        val darkAmbient = floatArrayOf(0.05f, 0.05f, 0.06f)
        val tinted = bounce.update(BOUNCE_LIGHT_TINT, darkAmbient, daylightSun, blueSky, 1f)
        val tint1 = bounce.currentTint()
        for (i in 0..2) {
            assertEquals(tinted[i] - darkAmbient[i], tint1[i], 1e-6f)
            assertTrue("tint1[$i] should be positive", tint1[i] > 0f)
        }
        // Defensive copy: mutating returned array must not corrupt internal state.
        tint1[0] = 99f
        assertTrue(bounce.currentTint()[0] < 1f)

        // Stronger preset produces a larger isolated tint delta.
        val strongBounce = BounceLight()
        val _ = strongBounce.update(BOUNCE_LIGHT_STRONG, darkAmbient, daylightSun, blueSky, 1f)
        val tint2 = strongBounce.currentTint()
        for (i in 0..2) {
            assertTrue("strong tint[$i] > mild tint[$i]", tint2[i] > bounce.currentTint()[i])
        }

        // Switching to BOUNCE_LIGHT_OFF resets both ambient output and isolated tint delta.
        val offOut = bounce.update(BOUNCE_LIGHT_OFF, darkAmbient, daylightSun, blueSky, 1f)
        val offTint = bounce.currentTint()
        for (i in 0..2) {
            assertEquals(darkAmbient[i], offOut[i], 1e-6f)
            assertEquals(0f, offTint[i], 1e-6f)
        }
    }

    @Test
    fun exposureProxyTracksAmbientAndSun() {
        val day = exposureLuminanceProxy(daylightAmbient, daylightSun)
        val night = exposureLuminanceProxy(
            floatArrayOf(0.01f, 0.01f, 0.015f),
            floatArrayOf(0.008f, 0.008f, 0.015f),
        )
        assertTrue(day > AdaptiveExposure.REFERENCE_LUMINANCE)
        assertTrue(night < 0.05f)
    }

    @Test
    fun daylightSitsInDeadband() {
        val exposure = AdaptiveExposure()
        val ev = exposure.update(AdaptiveExposure.REFERENCE_LUMINANCE, 5f)
        assertEquals(0f, ev, 1e-6f)
    }

    @Test
    fun brightScenePullsExposureDownFast() {
        val exposure = AdaptiveExposure()
        // 4x reference luminance -> target -2 EV, clamped to MIN_EV.
        var ev = 0f
        repeat(3) { ev = exposure.update(AdaptiveExposure.REFERENCE_LUMINANCE * 4f, 1f) }
        assertTrue(ev <= -1.0f)
        assertTrue(ev >= AdaptiveExposure.MIN_EV)
    }

    @Test
    fun darkSceneRecoversSlowly() {
        val exposure = AdaptiveExposure()
        // Same 3 seconds into darkness moves far less than into brightness.
        var ev = 0f
        repeat(3) { ev = exposure.update(AdaptiveExposure.REFERENCE_LUMINANCE / 4f, 1f) }
        assertTrue(ev > 0.3f)
        assertTrue(ev < 0.85f)
        // Long enough in the dark reaches the clamp.
        repeat(60) { ev = exposure.update(0.01f, 1f) }
        assertEquals(AdaptiveExposure.MAX_EV, ev, AdaptiveExposure.QUANTUM_EV)
    }

    @Test
    fun quantizedEvStepsAreStable() {
        val exposure = AdaptiveExposure()
        val ev = exposure.update(AdaptiveExposure.REFERENCE_LUMINANCE * 1.5f, 0.1f)
        val steps = ev / AdaptiveExposure.QUANTUM_EV
        assertEquals(kotlin.math.round(steps), steps, 1e-4f)
    }
}
