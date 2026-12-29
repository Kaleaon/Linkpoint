package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.RegionEnvironment
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * env_ref.json holds the output of the TypeScript implementation (src/linkpoint/eep.ts and
 * atmosphere.ts, run with tsx; the script is tools/env_ref.ts.txt) for one day cycle at several
 * times of day. The Kotlin port must reproduce those numbers.
 */
class EnvTest {
    private val ref = Json.parseToJsonElement(javaClass.getResourceAsStream("/env_ref.json")!!.readBytes().toString(Charsets.UTF_8)).jsonObject

    private fun toKotlin(e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.content.toDouble()
        is JsonArray -> e.map { toKotlin(it) }
        is JsonObject -> e.mapValues { toKotlin(it.value) }
    }

    private fun arr(e: JsonElement) = e.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
    private fun near(what: String, expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-6) {
        assertEquals("$what length", expected.size, actual.size)
        for (i in expected.indices) assertTrue("$what[$i]: expected ${expected[i]} got ${actual[i]}", abs(expected[i] - actual[i]) <= eps * maxOf(1.0, abs(expected[i])))
    }

    @Test fun skyWaterAndAtmosphereMatchTheTypeScriptPort() {
        @Suppress("UNCHECKED_CAST")
        val cycle = toKotlin(ref["cycle"]!!) as Map<String, Any?>
        val fractions = ref["out"]!!.jsonObject["fractions"]!!.jsonObject
        assertTrue(fractions.size >= 7)
        for ((key, v) in fractions) {
            val f = key.toDouble()
            val e = v.jsonObject
            val sky = Env.skyAt(cycle, f)
            val state = Env.skyState(sky)
            val water = Env.waterAt(cycle, f)
            near("$f sunlight", arr(e["sunlightColor"]!!), sky.sunlightColor)
            near("$f ambient", arr(e["ambient"]!!), sky.ambient)
            near("$f blueHorizon", arr(e["blueHorizon"]!!), sky.blueHorizon)
            assertEquals(e["hazeDensity"]!!.jsonPrimitive.double, sky.hazeDensity, 1e-9)
            assertEquals(e["maxY"]!!.jsonPrimitive.double, sky.maxY, 1e-6)
            near("$f sunRotation", arr(e["sunRotation"]!!), sky.sunRotation)
            assertEquals(e["moonBrightness"]!!.jsonPrimitive.double, sky.moonBrightness, 1e-9)
            near("$f sunDirection", arr(e["sunDirection"]!!), state.sunDirection)
            near("$f light", arr(e["lightDirection"]!!), state.lightDirection)
            assertEquals(e["sunUp"]!!.jsonPrimitive.boolean, state.sunUp)
            assertEquals(e["glowFactor"]!!.jsonPrimitive.double, state.sunMoonGlowFactor, 1e-9)
            near("$f sunDiffuse", arr(e["sunDiffuse"]!!), state.sunDiffuse)
            near("$f sunAmbient", arr(e["sunAmbient"]!!), state.sunAmbient)
            near("$f moonDiffuse", arr(e["moonDiffuse"]!!), state.moonDiffuse)
            near("$f waterFog", arr(e["waterFog"]!!), water.fogColor)
            assertEquals(e["waterDensity"]!!.jsonPrimitive.double, water.fogDensity, 1e-9)
            assertEquals(e["fresnelScale"]!!.jsonPrimitive.double, water.fresnelScale, 1e-9)
            val dirs = listOf(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(1.0, 0.0, 0.1), doubleArrayOf(0.0, 1.0, 0.5), doubleArrayOf(-1.0, -1.0, 0.02), doubleArrayOf(0.3, 0.2, 0.9), doubleArrayOf(0.0, 0.0, -1.0))
            val expected = e["atmosphere"]!!.jsonArray
            for ((i, d) in dirs.withIndex()) near("$f atmosphere $d", arr(expected[i]), Env.atmosphereColor(sky, state, d))
        }
    }

    @Test fun nightAtmosphereUsesMoonlightTimesPointSeven() {
        // skyF.glsl:262 (cf58687): sunlight = sun_up ? sunlight_color : moonlight_color * 0.7,
        // and getMoonlightColor() == getSunlightColor(), so the night term is sunlight * 0.7.
        // With haze at zero the glow factor cannot affect the result, and with the same light
        // direction in both states the only difference between day and night is the 0.7 —
        // so the night sky must match a day sky whose sunlight was pre-scaled by 0.7.
        // If the 0.7 were struck, the night value would use the full sunlight and this fails.
        fun sky(sunlight: List<Double>) = Env.normalizeSky(
            mapOf(
                "sunlight_color" to sunlight, "ambient" to listOf(0.25, 0.25, 0.25),
                "blue_horizon" to listOf(0.5, 0.5, 0.5), "blue_density" to listOf(0.1, 0.1, 0.1),
                "haze_horizon" to 0.0, "haze_density" to 0.0, "density_multiplier" to 1.0,
                "distance_multiplier" to 1.0, "max_y" to 10.0, "glow" to listOf(5.0, 0.001, -0.4799),
                "cloud_shadow" to 0.0, "moon_brightness" to 0.5,
            ),
        )
        val night = sky(listOf(1.0, 1.0, 1.0))
        val dayScaled = sky(listOf(0.7, 0.7, 0.7))
        val up = doubleArrayOf(0.0, 0.0, 1.0)
        val down = doubleArrayOf(0.0, 0.0, -1.0)
        val nightState = Env.skyState(night, down, up)
        val dayState = Env.skyState(dayScaled, up, down)
        assertFalse(nightState.sunUp)
        assertTrue(dayState.sunUp)
        near(
            "night atmosphere == day atmosphere at 0.7 sunlight",
            Env.atmosphereColor(dayScaled, dayState, up),
            Env.atmosphereColor(night, nightState, up),
            1e-9,
        )
    }

    @Test fun sceneAmbientIsRawAmbientUnderCloudShadow() {
        // E-6 (session 259): the viewer binds the RAW ambient as the AMBIENT uniform
        // (getTotalAmbient(), llsettingssky.cpp:1758) and re-applies the cloud-shadow
        // raise in-shader for the analytic amblit term only; the raise never reaches
        // the probe scale. So the scene ambient the IBL sees is raw, while
        // SkyState.sunAmbient keeps the C++ mSunAmbient raise (fixture-pinned).
        val sky = Env.normalizeSky(
            mapOf(
                "sunlight_color" to listOf(1.0, 1.0, 1.0), "ambient" to listOf(0.25, 0.25, 0.25),
                "blue_horizon" to listOf(0.5, 0.5, 0.5), "blue_density" to listOf(0.1, 0.1, 0.1),
                "haze_horizon" to 0.0, "haze_density" to 0.0, "density_multiplier" to 1.0,
                "distance_multiplier" to 1.0, "max_y" to 10.0, "glow" to listOf(5.0, 0.001, -0.4799),
                "cloud_shadow" to 0.5, "moon_brightness" to 0.5,
            ),
        )
        val up = doubleArrayOf(0.0, 0.0, 1.0)
        val down = doubleArrayOf(0.0, 0.0, -1.0)
        val state = Env.skyState(sky, up, down)
        assertTrue(state.sunUp)
        // The C++ raise survives in sunAmbient (0.25 + 0.75 * 0.5 * 0.5 = 0.4375):
        near("sunAmbient keeps the mSunAmbient raise", doubleArrayOf(0.4375, 0.4375, 0.4375), state.sunAmbient)
        // ...but the scene ambient is the raw sky ambient:
        val sample = EnvSample(sky, Env.DEFAULT_WATER, state, false)
        near("ambientColor is raw ambient under cloud shadow", doubleArrayOf(0.25, 0.25, 0.25), sample.ambientColor)
    }

    @Test fun reflectionProbeAmbianceDefaultsToAutoAdjustOne() {
        // E-6 remainder (session 262): LLSettingsSky reflection_probe_ambiance
        // (llsettingssky.cpp:253, 259-261, 2197-2213, 3394-3409) — an absent key
        // means auto-adjust, which resolves to 1.0; a present key carries the
        // asset value; the built-in default sky has no key, so it is 1.0.
        assertEquals(1.0, Env.DEFAULT_SKY.reflectionProbeAmbiance, 0.0)
        assertEquals(1.0, Env.normalizeSky(emptyMap()).reflectionProbeAmbiance, 0.0)
        val parsed = Env.normalizeSky(mapOf("reflection_probe_ambiance" to 0.5))
        assertEquals(0.5, parsed.reflectionProbeAmbiance, 0.0)
        val camel = Env.normalizeSky(mapOf("reflectionProbeAmbiance" to 0.75))
        assertEquals(0.75, camel.reflectionProbeAmbiance, 0.0)
        // A present 0.0 passes through (pure amblit) — it is a value, not an absence.
        val zero = Env.normalizeSky(mapOf("reflection_probe_ambiance" to 0.0))
        assertEquals(0.0, zero.reflectionProbeAmbiance, 0.0)
        // Garbage falls back to the auto-adjust default, like the other scalars.
        val garbage = Env.normalizeSky(mapOf("reflection_probe_ambiance" to "not-a-number"))
        assertEquals(1.0, garbage.reflectionProbeAmbiance, 0.0)
        // The scale lerps like the other scalars (LLSettingsSky::blend).
        assertEquals(0.75, Env.blendSky(Env.DEFAULT_SKY, parsed, 0.5).reflectionProbeAmbiance, 0.0)
        assertEquals(1.0, Env.blendSky(Env.DEFAULT_SKY, parsed, 0.0).reflectionProbeAmbiance, 0.0)
        assertEquals(0.5, Env.blendSky(Env.DEFAULT_SKY, parsed, 1.0).reflectionProbeAmbiance, 0.0)
    }

    @Test fun dayFractionWraps() {
        val e = ref["out"]!!.jsonObject["dayFraction"]!!.jsonArray.map { it.jsonPrimitive.double }
        assertEquals(e[0], Env.dayFraction(1000.0, 14400.0, 0.0), 1e-12)
        assertEquals(e[1], Env.dayFraction(-5.0, 14400.0, 100.0), 1e-12)
        assertEquals(e[2], Env.dayFraction(30000.0, 7200.0, 99.0), 1e-12)
    }

    @Test fun missingSettingsFallBackToViewerDefaults() {
        val s = Env.normalizeSky(emptyMap())
        assertArrayEquals(Env.DEFAULT_SKY.sunlightColor, s.sunlightColor, 0.0)
        assertSame(Env.DEFAULT_SKY, Env.skyAt(null, 0.3))
        assertArrayEquals(Env.DEFAULT_WATER.fogColor, Env.waterAt(null, 0.3).fogColor, 0.0)
        // Sun up by default: a day sky (10° off the zenith at defaults(0), W-6).
        assertTrue(Env.skyState(Env.DEFAULT_SKY).sunUp)
    }

    @Test fun bloomIdDefaultsToImgBloom1AndFallsBackOnNilOrGarbage() {
        // LLSettingsSky::GetDefaultBloomTextureId() == IMG_BLOOM1
        // (indra/llinventory/llsettingssky.cpp:36,1787-1790); the LLSD key is
        // "bloom_id" (SETTING_BLOOM_TEXTUREID, :91), not "bloom_texture_id".
        assertEquals(UUID.fromString("3c59f7fe-9dc8-47f9-8aaf-a9dd1fbc3bef"), Env.DEFAULT_SKY.bloomId)
        assertEquals(Env.DEFAULT_BLOOM, Env.DEFAULT_SKY.bloomId)
        val parsed = Env.normalizeSky(mapOf("bloom_id" to "9b8c7d6e-1111-2222-3333-444455556666"))
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), parsed.bloomId)
        val camel = Env.normalizeSky(mapOf("bloomId" to "9b8c7d6e-1111-2222-3333-444455556666"))
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), camel.bloomId)
        val nil = Env.normalizeSky(mapOf("bloom_id" to "00000000-0000-0000-0000-000000000000"))
        assertEquals(Env.DEFAULT_BLOOM, nil.bloomId)
        val garbage = Env.normalizeSky(mapOf("bloom_id" to "not-a-uuid"))
        assertEquals(Env.DEFAULT_BLOOM, garbage.bloomId)
        // The blend keeps the current bloom id (texture fields cannot lerp).
        val blended = Env.blendSky(Env.DEFAULT_SKY, parsed, 0.5)
        assertEquals(Env.DEFAULT_BLOOM, blended.bloomId)
    }

    @Test fun sunAndMoonIdsFollowViewerDefaults() {
        // LLSettingsSky::GetDefaultSunTextureId() returns LLUUID::null — a default
        // sky draws NO sun disc; GetDefaultMoonTextureId() == DEFAULT_MOON_ID ==
        // IMG_MOON (indra/llinventory/llsettingssky.cpp:145-146,1766-1780);
        // the LLSD keys are "sun_id"/"moon_id" (SETTING_SUN_TEXTUREID :110,
        // SETTING_MOON_TEXTUREID :103).
        assertNull(Env.DEFAULT_SKY.sunId)
        assertEquals(UUID.fromString("d07f6eed-b96a-47cd-b51d-400ad4a1c428"), Env.DEFAULT_SKY.moonId)
        assertEquals(Env.DEFAULT_MOON, Env.DEFAULT_SKY.moonId)
        val parsed = Env.normalizeSky(mapOf("sun_id" to "9b8c7d6e-1111-2222-3333-444455556666", "moon_id" to "8a7b6c5d-1111-2222-3333-444455556666"))
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), parsed.sunId)
        assertEquals(UUID.fromString("8a7b6c5d-1111-2222-3333-444455556666"), parsed.moonId)
        val camel = Env.normalizeSky(mapOf("sunId" to "9b8c7d6e-1111-2222-3333-444455556666", "moonId" to "8a7b6c5d-1111-2222-3333-444455556666"))
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), camel.sunId)
        assertEquals(UUID.fromString("8a7b6c5d-1111-2222-3333-444455556666"), camel.moonId)
        // A nil/garbage sun id means no sun disc — NOT a fallback texture.
        val nilSun = Env.normalizeSky(mapOf("sun_id" to "00000000-0000-0000-0000-000000000000"))
        assertNull(nilSun.sunId)
        val garbageSun = Env.normalizeSky(mapOf("sun_id" to "not-a-uuid"))
        assertNull(garbageSun.sunId)
        // A nil/garbage moon id falls back to the viewer default.
        val nilMoon = Env.normalizeSky(mapOf("moon_id" to "00000000-0000-0000-0000-000000000000"))
        assertEquals(Env.DEFAULT_MOON, nilMoon.moonId)
        val garbageMoon = Env.normalizeSky(mapOf("moon_id" to "not-a-uuid"))
        assertEquals(Env.DEFAULT_MOON, garbageMoon.moonId)
        // The blend keeps the current ids (texture fields cannot lerp).
        val blended = Env.blendSky(Env.DEFAULT_SKY, parsed, 0.5)
        assertNull(blended.sunId)
        assertEquals(Env.DEFAULT_MOON, blended.moonId)
    }

    @Test fun haloAndRainbowFollowViewerDefaults() {
        // LLSettingsSky::defaults() (indra/llinventory/llsettingssky.cpp:925-926,
        // 936-938, cf58687): moisture 0.0, droplet radius 800.0, ice 0.0,
        // rainbow IMG_RAINBOW, halo IMG_HALO. A default sky draws neither term.
        assertEquals(0.0, Env.DEFAULT_SKY.moistureLevel, 0.0)
        assertEquals(800.0, Env.DEFAULT_SKY.dropletRadius, 0.0)
        assertEquals(0.0, Env.DEFAULT_SKY.iceLevel, 0.0)
        assertEquals(UUID.fromString("11b4c57c-56b3-04ed-1f82-2004363882e4"), Env.DEFAULT_SKY.rainbowId)
        assertEquals(Env.DEFAULT_RAINBOW, Env.DEFAULT_SKY.rainbowId)
        assertEquals(UUID.fromString("12149143-f599-91a7-77ac-b52a3c0f59cd"), Env.DEFAULT_SKY.haloId)
        assertEquals(Env.DEFAULT_HALO, Env.DEFAULT_SKY.haloId)
        val parsed = Env.normalizeSky(
            mapOf(
                "moisture_level" to 0.6,
                "droplet_radius" to 500.0,
                "ice_level" to 0.4,
                "rainbow_id" to "9b8c7d6e-1111-2222-3333-444455556666",
                "halo_id" to "8a7b6c5d-1111-2222-3333-444455556666",
            ),
        )
        assertEquals(0.6, parsed.moistureLevel, 1e-9)
        assertEquals(500.0, parsed.dropletRadius, 1e-9)
        assertEquals(0.4, parsed.iceLevel, 1e-9)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), parsed.rainbowId)
        assertEquals(UUID.fromString("8a7b6c5d-1111-2222-3333-444455556666"), parsed.haloId)
        val camel = Env.normalizeSky(
            mapOf(
                "moistureLevel" to 0.6,
                "dropletRadius" to 500.0,
                "iceLevel" to 0.4,
                "rainbowId" to "9b8c7d6e-1111-2222-3333-444455556666",
                "haloId" to "8a7b6c5d-1111-2222-3333-444455556666",
            ),
        )
        assertEquals(0.6, camel.moistureLevel, 1e-9)
        assertEquals(500.0, camel.dropletRadius, 1e-9)
        assertEquals(0.4, camel.iceLevel, 1e-9)
        assertEquals(UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666"), camel.rainbowId)
        assertEquals(UUID.fromString("8a7b6c5d-1111-2222-3333-444455556666"), camel.haloId)
        // A nil/garbage texture id falls back to the viewer default.
        val nil = Env.normalizeSky(mapOf("rainbow_id" to "00000000-0000-0000-0000-000000000000", "halo_id" to "not-a-uuid"))
        assertEquals(Env.DEFAULT_RAINBOW, nil.rainbowId)
        assertEquals(Env.DEFAULT_HALO, nil.haloId)
        // The blend lerps the three numerics (LLSettingsSky::blend :631-633)
        // and keeps the current ids (no cross-fade — the next ids are stored
        // but never rendered).
        val blended = Env.blendSky(Env.DEFAULT_SKY, parsed, 0.5)
        assertEquals(0.3, blended.moistureLevel, 1e-9)
        assertEquals(650.0, blended.dropletRadius, 1e-9)
        assertEquals(0.2, blended.iceLevel, 1e-9)
        assertEquals(Env.DEFAULT_RAINBOW, blended.rainbowId)
        assertEquals(Env.DEFAULT_HALO, blended.haloId)
    }

    @Test fun defaultSkyMatchesViewerDefaultsAtPositionZero() {
        // LLSettingsSky::defaults(0) (indra/llinventory/llsettingssky.cpp:882-948, cf58687):
        // sun = convert(azimuth 0, altitude 80°), moon = convert(azimuth 22.5°, altitude 102.5°)
        // via convert_azimuth_and_altitude_to_quat (:47-72) — an axis-angle construction.
        // The sun quat is (0, -sin 40°, 0, cos 40°): the sun sits 10° off the zenith, not
        // straight up (the pre-W-6 (0, ∓0.7071, 0, 0.7071) 90° rotations were wrong).
        val sun = Env.convertAzimuthAltitudeToQuat(0.0, Math.toRadians(80.0))
        near("sun quat", doubleArrayOf(0.0, -sin(Math.toRadians(40.0)), 0.0, cos(Math.toRadians(40.0))), sun, 1e-9)
        near("DEFAULT_SKY sun", sun, Env.DEFAULT_SKY.sunRotation, 1e-12)
        val moon = Env.convertAzimuthAltitudeToQuat(Math.toRadians(22.5), Math.toRadians(102.5))
        near("DEFAULT_SKY moon", moon, Env.DEFAULT_SKY.moonRotation, 1e-12)
        // The sun direction the quat encodes: 80° altitude, due +X.
        near(
            "sun direction",
            doubleArrayOf(cos(Math.toRadians(80.0)), 0.0, sin(Math.toRadians(80.0))),
            Env.directionFrom(Env.DEFAULT_SKY.sunRotation),
            1e-9,
        )
        // Degenerate cases of the converter: due +X is the identity; due +Y is 90° about +Z.
        near(
            "convert identity",
            doubleArrayOf(0.0, 0.0, 0.0, 1.0),
            Env.convertAzimuthAltitudeToQuat(0.0, 0.0),
            1e-12,
        )
        near(
            "convert +Y",
            doubleArrayOf(0.0, 0.0, sin(Math.toRadians(45.0)), cos(Math.toRadians(45.0))),
            Env.convertAzimuthAltitudeToQuat(Math.toRadians(90.0), 0.0),
            1e-9,
        )
        // LLSettingsWater::defaults(0): normal scale (2 + offset), offset = -0.25 at position 0.
        assertArrayEquals(doubleArrayOf(1.75, 1.75, 1.75), Env.DEFAULT_WATER.normalScale, 0.0)
    }

    @Test fun preFirstEnvironmentIsTheBuiltInDefault() {
        // W-6: before the first ExtEnvironment arrives the viewer shows the static
        // ENV_DEFAULT pair (defaults(0)), not an estimate — the same sample at any time.
        val early = RegionEnvironment.FALLBACK.sample(0.0)
        val late = RegionEnvironment.FALLBACK.sample(7200.0)
        assertFalse(early.estimated)
        assertSame(Env.DEFAULT_SKY, early.sky)
        assertSame(Env.DEFAULT_WATER, early.water)
        assertSame(Env.DEFAULT_SKY, late.sky)
        assertSame(Env.DEFAULT_WATER, late.water)
        assertEquals(0.0, early.skyBlend, 0.0)
        assertEquals(0.0, early.waterBlend, 0.0)
        assertTrue(RegionEnvironment.FALLBACK.estimated)
        assertSame(early, late)
        assertSame(early.shIrradiance, late.shIrradiance)
    }
}
