package app.linkpoint.core

import app.linkpoint.core.env.haloCoord
import app.linkpoint.core.env.rainbowCoord
import app.linkpoint.core.env.resolveHaloRainbowBind
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Halo/rainbow texture fetch + bind (design §6, halo/rainbow — W-8; session
 * 221). Pins the pure bind decision the renderer applies from `GpuTextures`
 * results and the texture-coordinate remaps the sky shader implements: the
 * viewer adds `rainbow(optic_d)` and `halo22(optic_d)` to the sky colour
 * (`class1/deferred/skyF.glsl:79-103`, call site `:204-209`, cf58687),
 * where `optic_d` is the view direction dotted with the light direction.
 * Neither texture cross-fades (no `getRainbowTexNext`, no ALTERNATE bind,
 * no BLEND_FACTOR — like the moon, unlike the sun), and the no-light hobble
 * zeroes both levels when neither body is up
 * (`lldrawpoolwlsky.cpp:197-202`) while `droplet_radius` passes through
 * unchanged. A texture that has not landed yet keeps its term off.
 */
class HaloRainbowBindTest {

    private val rainbowId = UUID.fromString("11b4c57c-56b3-04ed-1f82-2004363882e4")
    private val haloId = UUID.fromString("12149143-f599-91a7-77ac-b52a3c0f59cd")

    @Test fun rainbowCoordRemapsTheAngleBand() {
        // skyF.glsl:79-96 — the visible band is d ∈ [-0.825, -0.75]:
        // d = clamp(-0.575 - d, 0, 1), stretched above 0.25 by 4.2857.
        val band = rainbowCoord(-0.8, 800.0)
        assertEquals(0.225, band[1], 1e-9)
        assertEquals(0.175, rainbowCoord(-0.75, 800.0)[1], 1e-9)
        assertEquals(0.25, rainbowCoord(-0.825, 800.0)[1], 1e-9)
        // Past the band the stretch applies: d = -0.9 → 0.325, of which 0.075
        // above 0.25 × 4.2857, so v = 0.25 + 0.3214275.
        assertEquals(0.5714275, rainbowCoord(-0.9, 800.0)[1], 1e-7)
        // Toward the light there is no rainbow at all.
        assertEquals(0.0, rainbowCoord(0.0, 800.0)[1], 1e-9)
        assertEquals(0.0, rainbowCoord(1.0, 800.0)[1], 1e-9)
    }

    @Test fun rainbowCoordSelectsTheDropletColumn() {
        // skyF.glsl:94 — rad = (droplet_radius - 5) / 1024, u = rad + 0.5.
        // Default 800 → u 1.276… (the texture is REPEAT-wrapped, so past 1.0 wraps).
        assertEquals(1.2763671875, rainbowCoord(-0.8, 800.0)[0], 1e-9)
        assertEquals(0.5, rainbowCoord(-0.8, 5.0)[0], 1e-9)
        assertEquals(1.4716796875, rainbowCoord(-0.8, 1000.0)[0], 1e-9)
    }

    @Test fun haloCoordIsTheSineOfTheAngleToTheLight() {
        // skyF.glsl:98-103 — v = sqrt(1 - clamp(d, 0.1, 1)²): 0 toward the
        // light, ~1 at 90° and beyond (the clamp floor is 0.1, not 0).
        assertEquals(0.0, haloCoord(1.0), 1e-9)
        assertEquals(sqrt(0.75), haloCoord(0.5), 1e-9)
        assertEquals(sqrt(0.99), haloCoord(0.1), 1e-9)
        assertEquals(sqrt(0.99), haloCoord(0.0), 1e-9)
        assertEquals(sqrt(0.99), haloCoord(-1.0), 1e-9)
    }

    @Test fun bindPassesLevelsThroughWhileALightIsUp() {
        val bind = resolveHaloRainbowBind(
            rainbowId, true, 0.6, 800.0, haloId, true, 0.4, sunUp = true, moonUp = false,
        )
        assertTrue(bind.bindRainbow)
        assertEquals(rainbowId, bind.rainbowId)
        assertEquals(0.6, bind.moistureLevel, 1e-9)
        assertEquals(800.0, bind.dropletRadius, 1e-9)
        assertTrue(bind.bindHalo)
        assertEquals(haloId, bind.haloId)
        assertEquals(0.4, bind.iceLevel, 1e-9)
    }

    @Test fun hobbleZeroesBothLevelsWhenNeitherBodyIsUp() {
        // lldrawpoolwlsky.cpp:197-202 — no light in the sky, no rainbow and
        // no halo. droplet_radius is deliberately NOT zeroed.
        val bind = resolveHaloRainbowBind(
            rainbowId, true, 0.6, 800.0, haloId, true, 0.4, sunUp = false, moonUp = false,
        )
        assertTrue("textures still bind", bind.bindRainbow)
        assertTrue("textures still bind", bind.bindHalo)
        assertEquals(0.0, bind.moistureLevel, 1e-9)
        assertEquals(0.0, bind.iceLevel, 1e-9)
        assertEquals(800.0, bind.dropletRadius, 1e-9)
    }

    @Test fun moonUpAloneKeepsTheLevels() {
        // The hobble fires only when NEITHER body is up — at night the terms
        // centre on the moon (getClampedLightNorm falls through to it).
        val bind = resolveHaloRainbowBind(
            rainbowId, true, 0.6, 800.0, haloId, true, 0.4, sunUp = false, moonUp = true,
        )
        assertEquals(0.6, bind.moistureLevel, 1e-9)
        assertEquals(0.4, bind.iceLevel, 1e-9)
    }

    @Test fun notReadyKeepsTheTermOff() {
        val bind = resolveHaloRainbowBind(
            rainbowId, false, 0.6, 800.0, haloId, false, 0.4, sunUp = true, moonUp = false,
        )
        assertFalse(bind.bindRainbow)
        assertNull(bind.rainbowId)
        assertFalse(bind.bindHalo)
        assertNull(bind.haloId)
        // The levels still ride through — the shader multiplies by them, and
        // the uUse* flags are what keep the terms off until the fetch lands.
        assertEquals(0.6, bind.moistureLevel, 1e-9)
        assertEquals(0.4, bind.iceLevel, 1e-9)
    }
}
