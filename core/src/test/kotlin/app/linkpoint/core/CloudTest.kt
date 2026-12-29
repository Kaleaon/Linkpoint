package app.linkpoint.core

import app.linkpoint.core.env.Env
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Clouds (design §6, Phase 4 EEP polish): the viewer renders clouds as a procedural
 * shader layer on the sky dome (class1/deferred/cloudsF.glsl at cf58687) — no puffs,
 * no wind drift. These tests pin the pure parts: the EEP sky settings, the day-cycle
 * blend, the scroll accumulation, and the alpha formulas.
 */
class CloudTest {
    private fun near(what: String, expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9) {
        assertEquals("$what length", expected.size, actual.size)
        for (i in expected.indices) assertEquals("$what[$i]", expected[i], actual[i], eps)
    }

    @Test fun defaultsMatchTheViewer() {
        val s = Env.DEFAULT_SKY
        assertEquals(0.4199, s.cloudScale, 1e-9)
        near("cloudScrollRate", doubleArrayOf(0.2, 0.01), s.cloudScrollRate)
        assertEquals(0.0, s.cloudVariance, 1e-9)
        assertEquals(0.2699, s.cloudShadow, 1e-9)
        near("cloudPosDensity1", doubleArrayOf(1.0, 0.526, 1.0, 0.0), s.cloudPosDensity1)
        near("cloudPosDensity2", doubleArrayOf(1.0, 0.526, 1.0, 0.0), s.cloudPosDensity2)
        assertEquals(UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b"), s.cloudId)
        assertEquals(Env.DEFAULT_CLOUD_NOISE, s.cloudId)
        assertEquals(14400.0, Env.CLOUD_DOME_MAX_Y, 1e-9)
    }

    @Test fun parseOverridesBothCasings() {
        val s = Env.normalizeSky(
            mapOf(
                "cloud_scale" to 0.8,
                "cloudScrollRate" to listOf(0.5, -0.25),
                "cloud_variance" to 0.3,
                "cloud_pos_density1" to listOf(2.0, 0.5, 0.7, 0.0),
                "cloudPosDensity2" to listOf(1.5, 0.4, 0.9, 0.0),
                "cloud_id" to "9b8c7d6e-1111-2222-3333-444455556666",
            ),
        )
        assertEquals(0.8, s.cloudScale, 1e-9)
        near("cloudScrollRate", doubleArrayOf(0.5, -0.25), s.cloudScrollRate)
        assertEquals(0.3, s.cloudVariance, 1e-9)
        near("cloudPosDensity1", doubleArrayOf(2.0, 0.5, 0.7, 0.0), s.cloudPosDensity1)
        near("cloudPosDensity2", doubleArrayOf(1.5, 0.4, 0.9, 0.0), s.cloudPosDensity2)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), s.cloudId)
        // Missing keys fall back to the viewer defaults.
        val d = Env.normalizeSky(emptyMap())
        assertEquals(Env.DEFAULT_SKY.cloudScale, d.cloudScale, 0.0)
        assertEquals(Env.DEFAULT_SKY.cloudId, d.cloudId)
    }

    @Test fun nilOrGarbageCloudIdFallsBackToViewerDefault() {
        val nil = Env.normalizeSky(mapOf("cloud_id" to "00000000-0000-0000-0000-000000000000"))
        assertEquals(Env.DEFAULT_CLOUD_NOISE, nil.cloudId)
        val garbage = Env.normalizeSky(mapOf("cloud_id" to "not-a-uuid"))
        assertEquals(Env.DEFAULT_CLOUD_NOISE, garbage.cloudId)
    }

    @Test fun blendLerpsNumericsAndKeepsCurrentCloudId() {
        val a = Env.DEFAULT_SKY
        val b = Env.normalizeSky(
            mapOf(
                "cloud_scale" to 1.0,
                "cloud_scroll_rate" to listOf(1.0, 1.0),
                "cloud_variance" to 0.5,
                "cloud_id" to "9b8c7d6e-1111-2222-3333-444455556666",
                "cloud_pos_density1" to listOf(2.0, 2.0, 2.0, 0.0),
            ),
        )
        val m = Env.blendSky(a, b, 0.5)
        assertEquals((0.4199 + 1.0) / 2, m.cloudScale, 1e-9)
        near("cloudScrollRate", doubleArrayOf(0.6, 0.505), m.cloudScrollRate)
        assertEquals(0.25, m.cloudVariance, 1e-9)
        near("cloudPosDensity1", doubleArrayOf(1.5, 1.263, 1.5, 0.0), m.cloudPosDensity1)
        // Texture fields cannot lerp: the blend keeps the current id.
        assertEquals(a.cloudId, m.cloudId)
    }

    @Test fun cloudDensityIsCoverageMinusQuarterDoubled() {
        assertEquals(0.0398, Env.cloudDensity(0.2699), 1e-9)
        assertEquals(0.0, Env.cloudDensity(0.25), 1e-9)
        assertEquals(1.0, Env.cloudDensity(0.75), 1e-9)
        assertEquals(-0.5, Env.cloudDensity(0.0), 1e-9)
    }

    @Test fun altitudeBlendFadesBelowTheHorizon() {
        assertEquals(1.0, Env.cloudAltitudeBlend(14400.0 - 512.0), 1e-9)
        assertEquals(1.0, Env.cloudAltitudeBlend(20000.0), 1e-9)
        assertEquals(512.0 / 14400.0, Env.cloudAltitudeBlend(0.0), 1e-9)
        assertEquals(0.0, Env.cloudAltitudeBlend(-512.0), 1e-9)
        assertEquals(0.0, Env.cloudAltitudeBlend(-20000.0), 1e-9)
    }

    @Test fun alphasMatchTheShaderFormula() {
        // Default coverage, mid-grey noise on both layers, full altitude blend.
        val out = Env.cloudAlphas(0.5, 0.5, 0.5, Env.cloudDensity(0.2699), 1.0, 1.0, 1.0)
        assertEquals(0.29172, out[0], 1e-4)
        assertEquals(0.18910, out[1], 1e-4)
        // At exactly 0.25 coverage with mid-grey noise there is no cloud at all.
        val none = Env.cloudAlphas(0.5, 0.5, 0.5, Env.cloudDensity(0.25), 1.0, 1.0, 1.0)
        assertEquals(0.0, none[0], 1e-9)
        assertEquals(0.0, none[1], 1e-9)
        // Saturated noise is fully opaque in the main layer.
        val full = Env.cloudAlphas(1.0, 1.0, 1.0, Env.cloudDensity(0.2699), 1.0, 1.0, 1.0)
        assertEquals(1.0, full[0], 1e-9)
        // Below the horizon the altitude blend kills both layers.
        val below = Env.cloudAlphas(1.0, 1.0, 1.0, Env.cloudDensity(0.2699), 1.0, 1.0, 0.0)
        assertEquals(0.0, below[0], 1e-9)
    }

    @Test fun scrollAccumulatesPerFrameAndResetsOnZeroRate() {
        val rate = doubleArrayOf(0.2, 0.01)
        val d0 = doubleArrayOf(0.0, 0.0)
        // dt * rate / 100 per frame; 100 s at the default rate moves (0.2, 0.01).
        val d1 = Env.accumulateCloudScroll(d0, rate, 100.0)
        near("scroll after 100s", doubleArrayOf(0.2, 0.01), d1)
        // The delta persists across calls (it does not jump when the sky changes).
        val d2 = Env.accumulateCloudScroll(d1, rate, 50.0)
        near("scroll after 150s", doubleArrayOf(0.3, 0.015), d2)
        // An exactly-zero rate resets the delta.
        val d3 = Env.accumulateCloudScroll(d2, doubleArrayOf(0.0, 0.0), 10.0)
        near("scroll reset", doubleArrayOf(0.0, 0.0), d3)
        // Non-positive dt advances nothing.
        val d4 = Env.accumulateCloudScroll(d2, rate, -1.0)
        near("scroll negative dt", doubleArrayOf(0.3, 0.015), d4)
    }

    private fun twoSkyFrameCycle(): Map<String, Any?> = mapOf(
        "tracks" to listOf(
            emptyList<Any?>(),
            listOf(
                mapOf("keyKeyframe" to 0.0, "keyName" to "s0"),
                mapOf("keyKeyframe" to 0.5, "keyName" to "s1"),
            ),
        ),
        "frames" to mapOf(
            "s0" to mapOf("type" to "sky", "cloud_id" to "9b8c7d6e-1111-2222-3333-444455556666", "cloud_scale" to 0.6),
            "s1" to mapOf("type" to "sky", "cloud_id" to "1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b", "cloud_scale" to 1.0),
        ),
    )

    @Test fun skyPairReturnsCurrentNextAndBlend() {
        val (current, next, t) = Env.skyPair(twoSkyFrameCycle(), 0.25)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), current.cloudId)
        assertEquals(UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b"), next.cloudId)
        assertEquals(0.5, t, 1e-12)
        // The scalars come from the same bracket as skyAt's blend.
        assertEquals(0.8, Env.blendSky(current, next, t).cloudScale, 1e-12)
        // At the first key the blend is 0: the pair is still (first, second),
        // and a 0 blend means the shader samples only the current texture.
        val (c0, n0, t0) = Env.skyPair(twoSkyFrameCycle(), 0.0)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), c0.cloudId)
        assertEquals(UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b"), n0.cloudId)
        assertEquals(0.0, t0, 1e-12)
    }

    @Test fun skyPairWithoutABracketIsTheSameFrameTwice() {
        val single = mapOf<String, Any?>(
            "frames" to mapOf("s0" to mapOf("type" to "sky", "cloud_id" to "9b8c7d6e-1111-2222-3333-444455556666")),
        )
        val (current, next, t) = Env.skyPair(single, 0.3)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), current.cloudId)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), next.cloudId)
        assertEquals(0.0, t, 1e-12)
        val (dc, dn, dt) = Env.skyPair(null, 0.3)
        assertEquals(Env.DEFAULT_CLOUD_NOISE, dc.cloudId)
        assertEquals(Env.DEFAULT_CLOUD_NOISE, dn.cloudId)
        assertEquals(0.0, dt, 1e-12)
    }

    @Test fun skyPairFollowsTheFirstSkyTrackWithKeys() {
        // skyAt searches tracks 1..4 in order; skyPair must use the same bracket.
        val cycle = mapOf<String, Any?>(
            "tracks" to listOf(
                emptyList<Any?>(),
                emptyList<Any?>(),
                listOf(
                    mapOf("keyKeyframe" to 0.0, "keyName" to "s0"),
                    mapOf("keyKeyframe" to 1.0, "keyName" to "s1"),
                ),
            ),
            "frames" to mapOf(
                "s0" to mapOf("type" to "sky", "cloud_id" to "9b8c7d6e-1111-2222-3333-444455556666"),
                "s1" to mapOf("type" to "sky", "cloud_id" to "1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b"),
            ),
        )
        val (current, next, t) = Env.skyPair(cycle, 0.5)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), current.cloudId)
        assertEquals(UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b"), next.cloudId)
        assertEquals(0.5, t, 1e-12)
        // And skyAt agrees on the scalars from that same track.
        assertEquals(Env.skyAt(cycle, 0.5).cloudScale, Env.blendSky(current, next, t).cloudScale, 1e-12)
    }
}
