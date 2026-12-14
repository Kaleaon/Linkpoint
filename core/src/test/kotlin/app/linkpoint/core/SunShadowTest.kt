package app.linkpoint.core

import app.linkpoint.core.scene.SHADOW_RESOLUTION_SCALE_DEFAULT
import app.linkpoint.core.scene.SHADOW_SPLIT_EXPONENT_DEFAULT
import app.linkpoint.core.scene.SUN_CASCADES
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.blurHappySize
import app.linkpoint.core.scene.resolveSunShadowOptions
import app.linkpoint.core.scene.resolveSunShadowSplits
import app.linkpoint.core.scene.sunShadowsEnabled
import app.linkpoint.core.scene.sunSplitCount
import org.junit.Assert.*
import org.junit.Test

/**
 * Sun shadow-map splits (design §6, E-7 sun shadows; pinned official viewer
 * cf58687 — spec-capture browser-task:2ddade9a + the session's own raw read
 * of `settings.xml` at the same commit): the viewer's power-law split
 * formula (`pipeline.cpp:10102–10134`, first plane ×1.25), the
 * `BlurHappySize` map size (`pipeline.cpp:969–979`), the detail ≥ 1 gate
 * (`:9915`), and the `RenderShadowSplits` cap (`:10196–10197`). All
 * expected values below are hand-computed from the formula, not copied
 * from a run.
 */
class SunShadowTest {
    private val up = Vec3(0f, 0f, 1f)
    private val left = Vec3(0f, 1f, 0f)
    /** Sun straight overhead: the light travels down −Z. */
    private val down = Vec3(0f, 0f, -1f)
    /** Sun on the horizon to the east: the light travels +X. */
    private val east = Vec3(1f, 0f, 0f)

    // Float arithmetic: 0.1f and the 255.9f range are not exact, so the
    // hand-computed (double) value differs from the Float result by up
    // to ~5e-4 at plane 2 (108.05828 vs 108.05781); 1e-3 still pins the
    // formula to ~1e-5 relative.
    private fun assertPlaneEquals(expected: Float, actual: Float) =
        assertEquals(expected.toDouble(), actual.toDouble(), 1e-3)

    // ---- split formula ----

    @Test fun noonSplitsUseDefaultExponent() {
        // near 0.1, far 256, range 255.9; da = 1 − max(1, 0) = 0 → sxp = 3.
        // x = (i+1)/4 cubed: 0.015625, 0.125, 0.421875, 1.0.
        val s = resolveSunShadowSplits(
            0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(0.1f, s.near)
        assertEquals(256f, s.far)
        assertPlaneEquals(5.123046875f, s.clipPlanes[0])
        assertPlaneEquals(32.0875f, s.clipPlanes[1])
        assertPlaneEquals(108.05828125f, s.clipPlanes[2])
        assertPlaneEquals(256f, s.clipPlanes[3])
        // Fractions are the unpadded x values, except plane 0 (×1.25 padding).
        assertEquals(0.125, s.fractions[1].toDouble(), 1e-6)
        assertEquals(0.421875, s.fractions[2].toDouble(), 1e-6)
        assertEquals(0.019629, s.fractions[0].toDouble(), 1e-5)
    }

    @Test fun exponentFollowsLightDirection() {
        // Non-default exponent (1, 2, 1): overhead sun → da = 0 → sxp = 2.
        val overhead = resolveSunShadowSplits(
            0.1f, 256f, 1100f, Vec3(1f, 2f, 1f), down, up, left)
        assertPlaneEquals(20.1171875f, overhead.clipPlanes[0])
        assertPlaneEquals(64.075f, overhead.clipPlanes[1])
        assertPlaneEquals(144.04375f, overhead.clipPlanes[2])
        assertPlaneEquals(256f, overhead.clipPlanes[3])
        // Horizon sun → da = 1 → sxp = 1: the splits spread uniformly.
        val horizon = resolveSunShadowSplits(
            0.1f, 256f, 1100f, Vec3(1f, 2f, 1f), east, up, left)
        assertPlaneEquals(80.09375f, horizon.clipPlanes[0])
        assertPlaneEquals(128.05f, horizon.clipPlanes[1])
        assertPlaneEquals(192.025f, horizon.clipPlanes[2])
        assertPlaneEquals(256f, horizon.clipPlanes[3])
    }

    @Test fun defaultExponentIsDirectionInert() {
        // (3, 3, 2): sxp = y + (x − y) * da = 3 for every da — the
        // direction term exists in the formula but cannot move the splits
        // at the shipped default. Pin it so a future default change is
        // a deliberate edit, not a silent behaviour change.
        val overhead = resolveSunShadowSplits(
            0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        val horizon = resolveSunShadowSplits(
            0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, east, up, left)
        assertArrayEquals(overhead.clipPlanes, horizon.clipPlanes, 0f)
    }

    @Test fun nearFarClampsApply() {
        val s = resolveSunShadowSplits(
            0.001f, 5f, 100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(0.01f, s.near)
        assertEquals(16f, s.far)
        assertPlaneEquals(16f, s.clipPlanes[3])
        val far = resolveSunShadowSplits(
            10f, 1000f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(4f, far.near)
        assertEquals(512f, far.far)
    }

    @Test fun planesAreStrictlyIncreasing() {
        val s = resolveSunShadowSplits(
            0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(SUN_CASCADES, s.clipPlanes.size)
        assertEquals(SUN_CASCADES - 1, s.fractions.size)
        for (i in 0 until s.clipPlanes.size - 1) {
            assertTrue(s.clipPlanes[i] < s.clipPlanes[i + 1])
            assertTrue(s.fractions[i] in 0f..1f)
        }
        assertTrue(s.fractions[0] < s.fractions[1])
        assertTrue(s.fractions[1] < s.fractions[2])
    }

    // ---- map size ----

    @Test fun blurHappySizeRoundsDownToSixteen() {
        assertEquals(1936, blurHappySize(1920, 1.0f))
        assertEquals(1088, blurHappySize(1080, 1.0f))
        assertEquals(1376, blurHappySize(1366, 1.0f))
        assertEquals(64, blurHappySize(100, 0.5f))
        assertEquals(976, blurHappySize(1920, 0.5f))
        assertEquals(16, blurHappySize(0, 1.0f))
        assertEquals(1936, blurHappySize(1920, SHADOW_RESOLUTION_SCALE_DEFAULT))
    }

    // ---- composed options ----

    @Test fun resolveOptionsTakesMaxDimensionForSquareMap() {
        val o = resolveSunShadowOptions(
            1920, 1080, 0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(1936, o.mapSize)
        assertEquals(3, o.splitFractions.size)
        assertEquals(0.125, o.splitFractions[1].toDouble(), 1e-6)
        val small = resolveSunShadowOptions(
            800, 600, 0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, down, up, left)
        assertEquals(816, small.mapSize)
    }

    // ---- gate + split cap ----

    @Test fun sunShadowsGate() {
        assertFalse(sunShadowsEnabled(0))
        assertTrue(sunShadowsEnabled(1))
        assertTrue(sunShadowsEnabled(2))
    }

    @Test fun splitCountFollowsCapRule() {
        assertEquals(4, sunSplitCount(3))
        assertEquals(3, sunSplitCount(2))
        assertEquals(2, sunSplitCount(1))
        assertEquals(1, sunSplitCount(0))
        assertEquals(4, sunSplitCount(10))
        assertEquals(1, sunSplitCount(-1))
    }
}
