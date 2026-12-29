package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.RegionEnvironment
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Water normal maps (design §6, water normal maps bullet; session 201). The
 * viewer's water surface is the EEP normal map, not analytic waves: the
 * default map is 822ded49-9a6c-f61c-cb89-6df54f42cdf4 (LLSettingsWater
 * DEFAULT_WATER_NORMAL), texture fields cannot lerp so the draw pool binds
 * the current map and the next one and mixes by the day-cycle blend factor
 * (waterF.glsl BlendNormal:112-116, LLSettingsWater::blend).
 */
class WaterNormalMapTest {
    private val defaultNormal = UUID.fromString("822ded49-9a6c-f61c-cb89-6df54f42cdf4")
    private val defaultTransparent = UUID.fromString("2bfd3884-7e27-69b9-ba3a-3e673f680004")
    private val otherNormal = UUID.fromString("11111111-2222-3333-4444-555555555555")

    @Test fun defaultsAreTheViewerOnes() {
        assertEquals(defaultNormal, Env.DEFAULT_WATER.normalMap)
        assertEquals(defaultTransparent, Env.DEFAULT_WATER.transparentTexture)
        assertEquals(defaultNormal, Env.DEFAULT_WATER_NORMAL)
        assertEquals(defaultTransparent, Env.DEFAULT_WATER_TRANSPARENT)
        assertEquals(UUID.fromString("59d1a851-47e7-0e5f-1ed7-6b715154f41a"), Env.DEFAULT_WATER_SETTINGS)
        // The scalar defaults are the viewer ones too (already covered by EnvTest's port check).
        // Normal scale is LLSettingsWater::defaults(0) (W-6): (2 + offset) with
        // offset = -0.25 at position 0, i.e. (1.75, 1.75, 1.75) — a plain vector, not cubed.
        assertArrayEquals(doubleArrayOf(1.75, 1.75, 1.75), Env.DEFAULT_WATER.normalScale, 0.0)
        assertArrayEquals(doubleArrayOf(1.04999, -0.42), Env.DEFAULT_WATER.wave1Direction, 0.0)
        assertArrayEquals(doubleArrayOf(1.10999, -1.16), Env.DEFAULT_WATER.wave2Direction, 0.0)
    }

    @Test fun normalizeWaterReadsNormalMapBothKeySpellings() {
        val uuidForm = Env.normalizeWater(mapOf("normalMap" to otherNormal, "transparentTexture" to otherNormal))
        assertEquals(otherNormal, uuidForm.normalMap)
        assertEquals(otherNormal, uuidForm.transparentTexture)
        val snakeStringForm = Env.normalizeWater(mapOf("normal_map" to otherNormal.toString(), "transparent_texture" to otherNormal.toString()))
        assertEquals(otherNormal, snakeStringForm.normalMap)
        assertEquals(otherNormal, snakeStringForm.transparentTexture)
    }

    @Test fun normalizeWaterFallsBackOnMissingNilOrGarbageIds() {
        assertEquals(defaultNormal, Env.normalizeWater(emptyMap()).normalMap)
        assertEquals(defaultTransparent, Env.normalizeWater(emptyMap()).transparentTexture)
        val nil = Env.normalizeWater(mapOf("normalMap" to UUID(0, 0), "transparentTexture" to "not-a-uuid"))
        assertEquals(defaultNormal, nil.normalMap)
        assertEquals(defaultTransparent, nil.transparentTexture)
    }

    @Test fun blendWaterKeepsTheCurrentMaps() {
        // Texture fields cannot lerp: the blend keeps the current map at any t.
        val a = Env.normalizeWater(mapOf("normalMap" to otherNormal, "transparentTexture" to otherNormal))
        val b = Env.DEFAULT_WATER
        for (t in listOf(0.0, 0.5, 1.0)) {
            val blended = Env.blendWater(a, b, t)
            assertEquals(otherNormal, blended.normalMap)
            assertEquals(otherNormal, blended.transparentTexture)
        }
        // ... while the scalars do lerp.
        assertEquals(0.5 * (a.fogDensity + b.fogDensity), Env.blendWater(a, b, 0.5).fogDensity, 1e-12)
    }

    private fun twoFrameCycle(): Map<String, Any?> = mapOf(
        "tracks" to listOf(
            listOf(
                mapOf("keyKeyframe" to 0.0, "keyName" to "w0"),
                mapOf("keyKeyframe" to 0.5, "keyName" to "w1"),
            ),
        ),
        "frames" to mapOf(
            "w0" to mapOf("type" to "water", "normalMap" to otherNormal),
            "w1" to mapOf("type" to "water", "normalMap" to defaultNormal),
        ),
    )

    @Test fun waterPairReturnsCurrentNextAndBlend() {
        val (current, next, t) = Env.waterPair(twoFrameCycle(), 0.25)
        assertEquals(otherNormal, current.normalMap)
        assertEquals(defaultNormal, next.normalMap)
        assertEquals(0.5, t, 1e-12)
        // At the first key the blend is 0: the pair is still (first, second),
        // and a 0 blend means the shader samples only the current map.
        val (c0, n0, t0) = Env.waterPair(twoFrameCycle(), 0.0)
        assertEquals(otherNormal, c0.normalMap)
        assertEquals(defaultNormal, n0.normalMap)
        assertEquals(0.0, t0, 1e-12)
    }

    @Test fun waterPairWithoutABracketIsTheSameFrameTwice() {
        val single = mapOf<String, Any?>(
            "frames" to mapOf("w0" to mapOf("type" to "water", "normalMap" to otherNormal)),
        )
        val (current, next, t) = Env.waterPair(single, 0.3)
        assertEquals(otherNormal, current.normalMap)
        assertEquals(otherNormal, next.normalMap)
        assertEquals(0.0, t, 1e-12)
        val (dc, dn, dt) = Env.waterPair(null, 0.3)
        assertEquals(defaultNormal, dc.normalMap)
        assertEquals(defaultNormal, dn.normalMap)
        assertEquals(0.0, dt, 1e-12)
    }

    @Test fun sampleCarriesNextWaterAndBlend() {
        val env = RegionEnvironment(twoFrameCycle(), 14400.0, 0.0)
        // Day fraction 0.25 (3600 s into a 14400 s day), halfway between the two keys.
        val sample = env.sample(3600.0)
        assertFalse(sample.estimated)
        assertEquals(otherNormal, sample.water.normalMap)
        assertEquals(defaultNormal, sample.waterNext.normalMap)
        assertEquals(0.5, sample.waterBlend, 1e-12)
        // The fallback is the built-in default now (W-6), not an estimate: blend 0, next == current.
        val fallback = RegionEnvironment.FALLBACK.sample(3600.0)
        assertFalse(fallback.estimated)
        assertEquals(0.0, fallback.waterBlend, 1e-12)
        assertEquals(fallback.water.normalMap, fallback.waterNext.normalMap)
    }
}
