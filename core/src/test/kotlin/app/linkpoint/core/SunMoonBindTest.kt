package app.linkpoint.core

import app.linkpoint.core.env.MOON_DISK_HALF_TAN
import app.linkpoint.core.env.SUN_DISK_HALF_TAN
import app.linkpoint.core.env.SunMoonBind
import app.linkpoint.core.env.discEnlargement
import app.linkpoint.core.env.discUv
import app.linkpoint.core.env.resolveSunMoonBind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.sqrt

/**
 * Sun/moon disc texture fetch + bind (design §6, sun/moon discs; session 214).
 * Pins the pure bind decision the renderer applies from `GpuTextures` results
 * and the tangent-plane UV math the sky shader implements: the viewer draws
 * textured quads (`LLDrawPoolWLSky::renderHeavenlyBodies()`,
 * `lldrawpoolwlsky.cpp:354-468`, cf58687) — sun cross-faded by `blend_factor`,
 * moon never cross-faded (its blend lines are commented out) — and gates both
 * on the body being up (`LLVOSky::updateGeometry()`, `llvosky.cpp:1069-1074`).
 * Linkpoint samples the same textures on the sky dome with the viewer's quad
 * UV math (`llvosky.cpp:1100-1142`), so the sampled pixels are the quad's
 * pixels; a texture that has not landed yet keeps its disc off.
 */
class SunMoonBindTest {

    private val sunCur = UUID.fromString("32bfbcea-24b1-fb9d-1ef9-48a28a63730f")
    private val sunNxt = UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666")
    private val moon = UUID.fromString("d07f6eed-b96a-47cd-b51d-400ad4a1c428")

    private fun bind(
        sunCurrent: UUID? = sunCur,
        sunNext: UUID? = sunNxt,
        sunCurReady: Boolean = true,
        sunNextReady: Boolean = true,
        sunUp: Boolean = true,
        blend: Double = 0.5,
        moonCurrent: UUID = moon,
        moonReady: Boolean = true,
        moonUp: Boolean = true,
    ) = resolveSunMoonBind(sunCurrent, sunNext, sunCurReady, sunNextReady, sunUp, blend, moonCurrent, moonReady, moonUp)

    @Test fun sunDownBindsNothing() {
        val b = bind(sunUp = false, moonUp = false)
        assertFalse(b.bindSun)
        assertNull(b.sunCurrentId)
        assertNull(b.sunNextId)
        assertEquals(0.0, b.sunBlend, 0.0)
        assertFalse(b.bindMoon)
        assertNull(b.moonCurrentId)
    }

    @Test fun bothReadyBindBothWithBracketBlend() {
        assertEquals(SunMoonBind(true, sunCur, sunNxt, 0.5, true, moon), bind())
    }

    @Test fun currentNotReadyBindsNothing() {
        // The next map alone never enables the sun disc (absent-until-fetch).
        assertEquals(SunMoonBind(false, null, null, 0.0, true, moon), bind(sunCurReady = false))
        assertEquals(SunMoonBind(false, null, null, 0.0, true, moon), bind(sunCurReady = false, sunNextReady = false))
    }

    @Test fun nextPendingBindsCurrentToBothSlotsWithBlendZero() {
        // mix(current, current, 0) is the current map — the viewer's equal-ids branch.
        assertEquals(SunMoonBind(true, sunCur, sunCur, 0.0, true, moon), bind(sunNextReady = false))
    }

    @Test fun sameIdForBothBindsItToBothSlotsWithBlendZero() {
        assertEquals(SunMoonBind(true, sunCur, sunCur, 0.0, true, moon), bind(sunNext = sunCur))
    }

    @Test fun nullCurrentSunFallsThroughToNextTexture() {
        // The viewer's tex_b-only branch (lldrawpoolwlsky.cpp:391-396): with no
        // current sun texture the next one binds alone, blend 0.
        assertEquals(SunMoonBind(true, sunNxt, sunNxt, 0.0, true, moon), bind(sunCurrent = null))
        // …but only once it has landed.
        assertEquals(SunMoonBind(false, null, null, 0.0, true, moon), bind(sunCurrent = null, sunNextReady = false))
        // Null current AND null next: no sun disc (the viewer default).
        assertEquals(SunMoonBind(false, null, null, 0.0, true, moon), bind(sunCurrent = null, sunNext = null))
    }

    @Test fun moonNeverCrossFades() {
        // Only the current moon texture is ever bound (the blend lines are
        // commented out at lldrawpoolwlsky.cpp:436-456) — even mid-transition.
        val b = bind(blend = 0.5)
        assertTrue(b.bindMoon)
        assertEquals(moon, b.moonCurrentId)
    }

    @Test fun moonDownOrNotReadyBindsNothing() {
        assertEquals(SunMoonBind(true, sunCur, sunNxt, 0.5, false, null), bind(moonUp = false))
        assertEquals(SunMoonBind(true, sunCur, sunNxt, 0.5, false, null), bind(moonReady = false))
    }

    @Test fun sunBindsWithoutMoonAndViceVersa() {
        assertEquals(SunMoonBind(true, sunCur, sunNxt, 0.5, false, null), bind(moonUp = false))
        assertEquals(SunMoonBind(false, null, null, 0.0, true, moon), bind(sunUp = false))
    }

    @Test fun discEnlargementIsOneAtZenithAndStretchesAtHorizon() {
        assertEquals(1.0, discEnlargement(1.0)[0], 1e-12)
        assertEquals(1.0, discEnlargement(1.0)[1], 1e-12)
        // At the horizon: 1.3× wide, 1.2× tall (llvosky.cpp:1129-1132).
        assertEquals(1.3, discEnlargement(0.0)[0], 1e-12)
        assertEquals(1.2, discEnlargement(0.0)[1], 1e-12)
        assertEquals(1.15, discEnlargement(0.5)[0], 1e-12)
        assertEquals(1.1, discEnlargement(0.5)[1], 1e-12)
    }

    @Test fun discUvCentreIsHalfHalf() {
        val uv = discUv(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(1.0, 0.0, 0.0), SUN_DISK_HALF_TAN, SUN_DISK_HALF_TAN)
        assertEquals(0.5, uv[0], 1e-12)
        assertEquals(0.5, uv[1], 1e-12)
    }

    @Test fun discUvHalfAngleReachesTheEdge() {
        // A fragment one sun half-angle above the body direction lands on the
        // quad's top edge (v = 1): tan(half-angle) = 0.05 at scale 1.
        val body = doubleArrayOf(1.0, 0.0, 0.0)
        val e = discEnlargement(0.0) // horizon body: 1.3 × 1.2
        val halfTanY = SUN_DISK_HALF_TAN * e[1]
        val dir = doubleArrayOf(1.0, 0.0, halfTanY)
        val n = sqrt(dir.sumOf { it * it })
        val uv = discUv(DoubleArray(3) { dir[it] / n }, body, SUN_DISK_HALF_TAN * e[0], halfTanY)
        assertEquals(0.5, uv[0], 1e-9)
        assertEquals(1.0, uv[1], 1e-9)
    }

    @Test fun discUvZenithFallbackKeepsTheDiscMappable() {
        // Body straight up: the viewer's right = z × body collapses, so it
        // switches basis (llvosky.cpp:1119-1123). A fragment slightly off the
        // zenith toward +x/+y still maps inside the quad.
        val body = doubleArrayOf(0.0, 0.0, 1.0)
        val dir = doubleArrayOf(0.02, 0.03, 1.0)
        val n = sqrt(dir.sumOf { it * it })
        val uv = discUv(DoubleArray(3) { dir[it] / n }, body, MOON_DISK_HALF_TAN, MOON_DISK_HALF_TAN)
        // right = body × y = (−1, 0, 0), up = right × body = (0, 1, 0):
        // +x lands left of centre, +y lands above centre.
        assertEquals(0.5 - 0.02 / (2 * MOON_DISK_HALF_TAN), uv[0], 1e-6)
        assertEquals(0.5 + 0.03 / (2 * MOON_DISK_HALF_TAN), uv[1], 1e-6)
    }
}
