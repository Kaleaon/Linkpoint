package app.linkpoint.core

import app.linkpoint.core.scene.RefractionMode
import app.linkpoint.core.scene.WaterPrimRefraction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Killer Frost water prims, renderer-specific keys R/D/P plus the
 * refraction scales a/b (spec §3; Phase 5 track, step (c)+(d)): the
 * :core refraction resolution — mode, active scale by eye side,
 * depth, dispersion and the per-channel offsets. Missing keys fall
 * back to the no-change defaults; the resolver is the contract the
 * future screen-sample pass implements (no shader consumes it yet).
 */
class WaterPrimRefractionTest {

    // EEP defaults (eep.ts): scaleAbove 0.0299, scaleBelow 0.2.
    private val eepAbove = 0.0299f
    private val eepBelow = 0.2f

    private fun plan(
        above: Float = eepAbove,
        below: Float = eepBelow,
        mode: RefractionMode? = null,
        depth: Float? = null,
        dispersion: Float? = null,
        eyeBelow: Boolean = false,
    ) = WaterPrimRefraction.resolve(above, below, mode, depth, dispersion, eyeBelow)

    // Defaults: no keys, no change.

    @Test fun defaultsAreSimpleWithEepScales() {
        val above = plan(eyeBelow = false)
        assertEquals(RefractionMode.SIMPLE, above.mode)
        assertEquals(eepAbove, above.offsetScale, 1e-6f)
        assertEquals(1.0f, above.depthMeters, 1e-6f)
        assertEquals(0f, above.dispersion, 1e-6f)
        assertNull(above.eta)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), above.channelScales, 1e-6f)
        val below = plan(eyeBelow = true)
        assertEquals(eepBelow, below.offsetScale, 1e-6f)
    }

    // Eye side picks the active scale.

    @Test fun eyeSideSwitchesScale() {
        assertEquals(0.5f, plan(above = 0.5f, below = 1.5f, eyeBelow = false).offsetScale, 1e-6f)
        assertEquals(1.5f, plan(above = 0.5f, below = 1.5f, eyeBelow = true).offsetScale, 1e-6f)
    }

    @Test fun descriptionScalesWinOverEep() {
        // Spec example values: a0.04 b0.2.
        assertEquals(0.04f, plan(above = 0.04f, below = 0.2f, eyeBelow = false).offsetScale, 1e-6f)
        assertEquals(0.2f, plan(above = 0.04f, below = 0.2f, eyeBelow = true).offsetScale, 1e-6f)
    }

    @Test fun scaleClampedToSpecRange() {
        assertEquals(3f, plan(above = 9f, eyeBelow = false).offsetScale, 1e-6f)
        assertEquals(0f, plan(above = -1f, eyeBelow = false).offsetScale, 1e-6f)
        assertEquals(3f, plan(below = 9f, eyeBelow = true).offsetScale, 1e-6f)
    }

    // R: refraction mode.

    @Test fun iorModeCarriesEta() {
        val r = plan(mode = RefractionMode.IOR)
        assertEquals(RefractionMode.IOR, r.mode)
        assertEquals(1f / 1.33f, r.eta!!, 1e-6f)
    }

    @Test fun iorEtaInvertsBelowWater() {
        // Snell's law runs the other way under the surface: water-to-air
        // eta is 1.33, not 1/1.33. The shader's refract() takes the plan's
        // eta straight, so the resolver — not the shader — owns the side.
        val below = plan(mode = RefractionMode.IOR, eyeBelow = true)
        assertEquals(1.33f, below.eta!!, 1e-6f)
        val above = plan(mode = RefractionMode.IOR, eyeBelow = false)
        assertEquals(1f / 1.33f, above.eta!!, 1e-6f)
    }

    @Test fun simpleModeExplicitHasNoEta() {
        val r = plan(mode = RefractionMode.SIMPLE)
        assertEquals(RefractionMode.SIMPLE, r.mode)
        assertNull(r.eta)
    }

    // D: refraction depth.

    @Test fun depthPassthrough() {
        assertEquals(5f, plan(depth = 5f).depthMeters, 1e-6f)
        assertEquals(0.1f, plan(depth = 0.1f).depthMeters, 1e-6f)
        assertEquals(50f, plan(depth = 50f).depthMeters, 1e-6f)
    }

    @Test fun depthClampedToSpecRange() {
        assertEquals(50f, plan(depth = 100f).depthMeters, 1e-6f)
        assertEquals(0.1f, plan(depth = 0.01f).depthMeters, 1e-6f)
    }

    // P: dispersion.

    @Test fun dispersionSpreadsChannels() {
        val r = plan(dispersion = 0.5f)
        assertEquals(0.5f, r.dispersion, 1e-6f)
        assertArrayEquals(floatArrayOf(1.5f, 1f, 0.5f), r.channelScales, 1e-6f)
    }

    @Test fun dispersionClampedToSpecRange() {
        assertEquals(1f, plan(dispersion = 2f).dispersion, 1e-6f)
        assertArrayEquals(floatArrayOf(2f, 1f, 0f), plan(dispersion = 2f).channelScales, 1e-6f)
        assertEquals(0f, plan(dispersion = -0.5f).dispersion, 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), plan(dispersion = -0.5f).channelScales, 1e-6f)
    }
}
