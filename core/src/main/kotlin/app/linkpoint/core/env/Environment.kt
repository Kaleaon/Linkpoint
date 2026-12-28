package app.linkpoint.core.env

import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import java.util.UUID
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Sky and water settings and the derived light, following the official viewer. World space is Z up. Port of eep.ts / atmosphere.ts. */
class Sky(
    val sunlightColor: DoubleArray,
    val ambient: DoubleArray,
    val blueHorizon: DoubleArray,
    val blueDensity: DoubleArray,
    val hazeHorizon: Double,
    val hazeDensity: Double,
    val densityMultiplier: Double,
    val distanceMultiplier: Double,
    val maxY: Double,
    val glow: DoubleArray,
    val cloudShadow: Double,
    val gamma: Double,
    val sunRotation: DoubleArray,
    val moonRotation: DoubleArray,
    val moonBrightness: Double,
    val starBrightness: Double,
    val sunScale: Double,
    val moonScale: Double,
    val cloudColor: DoubleArray,
    /** Cloud position/density pairs (LLSettingsSky cloud_pos_density1/2, vec4; only .x/.y/.z reach the shader). */
    val cloudPosDensity1: DoubleArray,
    val cloudPosDensity2: DoubleArray,
    /** Cloud noise UV scale (LLSettingsSky cloud_scale). */
    val cloudScale: Double,
    /** Cloud scroll rate in UV units (LLSettingsSky cloud_scroll_rate, vec2). */
    val cloudScrollRate: DoubleArray,
    /** Cloud noise variance (LLSettingsSky cloud_variance). */
    val cloudVariance: Double,
    /** Cloud noise texture asset (LLSettingsSky cloud_id). Texture fields cannot lerp — see [Env.blendSky]. */
    val cloudId: UUID,
    /** Bloom texture asset (LLSettingsSky bloom_id) — the star sprite texture (LLSettingsSky::getBloomTextureId). Texture fields cannot lerp — see [Env.blendSky]. */
    val bloomId: UUID,
    /** Sun disc texture asset (LLSettingsSky sun_id) — NULL means no sun disc (GetDefaultSunTextureId returns LLUUID::null). Texture fields cannot lerp — see [Env.blendSky]. */
    val sunId: UUID?,
    /** Moon disc texture asset (LLSettingsSky moon_id). Texture fields cannot lerp — see [Env.blendSky]. */
    val moonId: UUID,
    /** Rainbow strength (LLSettingsSky moisture_level, 0..1) — linear multiplier on the rainbow term (skyF.glsl:95). */
    val moistureLevel: Double,
    /** Rainbow droplet-size column selector (LLSettingsSky droplet_radius, 5..1000) — see [Env.rainbowCoord]. */
    val dropletRadius: Double,
    /** 22° halo strength (LLSettingsSky ice_level, 0..1) — linear multiplier on the halo term (skyF.glsl:102). */
    val iceLevel: Double,
    /** Rainbow texture asset (LLSettingsSky rainbow_id). Texture fields cannot lerp — see [Env.blendSky]. */
    val rainbowId: UUID,
    /** Halo texture asset (LLSettingsSky halo_id). Texture fields cannot lerp — see [Env.blendSky]. */
    val haloId: UUID,
    /**
     * Probe irradiance scale s (LLSettingsSky `reflection_probe_ambiance`, design §6 E-6
     * remainder, session 262): the `refParams[i].x` the viewer's `tapIrradianceMap`
     * multiplies the probe by before mixing (`llsettingssky.cpp:253, 259-261, 2197-2213,
     * 3394-3409`) — an absent key means auto-adjust, which resolves to 1.0, so the
     * stored value is the RESOLVED scale (absent/garbage → 1.0 at parse time, never
     * null here). Lerps like the other scalars (LLSettingsSky::blend).
     */
    val reflectionProbeAmbiance: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST,
)

class Water(
    val fogColor: DoubleArray,
    val fogDensity: Double,
    val fogMod: Double,
    val fresnelOffset: Double,
    val fresnelScale: Double,
    val blurMultiplier: Double,
    val normalScale: DoubleArray,
    val scaleAbove: Double,
    val scaleBelow: Double,
    val wave1Direction: DoubleArray,
    val wave2Direction: DoubleArray,
    /** Normal-map texture asset (LLSettingsWater normal_map). Texture fields cannot lerp — see [Env.blendWater]. */
    val normalMap: UUID,
    /** Transparent (opaque-water) texture asset (LLSettingsWater transparent_texture). */
    val transparentTexture: UUID,
)

class SkyState(
    val sunDirection: DoubleArray,
    val moonDirection: DoubleArray,
    val sunUp: Boolean,
    val moonUp: Boolean,
    /** Towards whichever of sun / moon is up (the sun when both are); (0, 0, -1) when neither is up (viewer `getLightDirection` else-branch, `llsettingssky.cpp:1352-1367`). */
    val lightDirection: DoubleArray,
    /** The scene light colour: the sun diffuse when the sun is up, the moon diffuse when only the moon is up, black when neither is up (viewer `getLightDiffuse` + `setupHWLights` Light0 black, design §6, all-effects audit E-1). */
    val lightDiffuse: DoubleArray,
    val sunMoonGlowFactor: Double,
    /**
     * [sunAmbient] is the C++ mSunAmbient (ambient + (1-ambient)*cloudShadow*0.5,
     * llsettingssky.cpp:1733-1738) — kept for the record and as the WATER-ambient input
     * only (design §6, E-6, session 259): at cf58687 getSunAmbient has NO caller outside
     * LLSettingsSky, and the scene ambient the IBL sees is the RAW ambient
     * ([EnvSample.ambientColor]), because the viewer binds raw ambient and re-applies
     * the raise in-shader for the analytic amblit term only. [moonAmbient] is the
     * viewer's fixed mMoonAmbient (LLColor3(0.66, 0.66, 1.2) * 0.0125), no raise.
     */
    val sunDiffuse: DoubleArray,
    val sunAmbient: DoubleArray,
    val moonDiffuse: DoubleArray,
    val moonAmbient: DoubleArray,
)

object Env {
    /** Dome clamp for the cloud shader (DOME_OFFSET 0.96 * DOME_RADIUS 15000, llsettingssky.cpp:151-152). */
    const val CLOUD_DOME_MAX_Y = 14400.0

    /** Default cloud noise texture (LLSettingsSky::DEFAULT_CLOUD_ID, llsettingssky.cpp:147). */
    val DEFAULT_CLOUD_NOISE: UUID = UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b")

    /** Default bloom texture (LLSettingsSky::GetDefaultBloomTextureId() == IMG_BLOOM1, indra/llinventory/llsettingssky.cpp:36,1787-1790). */
    val DEFAULT_BLOOM: UUID = UUID.fromString("3c59f7fe-9dc8-47f9-8aaf-a9dd1fbc3bef")

    /** Default moon disc texture (LLSettingsSky::GetDefaultMoonTextureId() == DEFAULT_MOON_ID == IMG_MOON, indra/llinventory/llsettingssky.cpp:145,1777-1780). */
    val DEFAULT_MOON: UUID = UUID.fromString("d07f6eed-b96a-47cd-b51d-400ad4a1c428")

    /** Blank-sky sun texture (LLSettingsSky::GetBlankSunTextureId() == DEFAULT_SUN_ID, :146,1772-1775) — for a new/blank sky, NOT the default (the default sun id is null, so a default sky draws no sun disc). */
    val DEFAULT_SUN_BLANK: UUID = UUID.fromString("32bfbcea-24b1-fb9d-1ef9-48a28a63730f")

    /** Default rainbow texture (LLSettingsSky::GetDefaultRainbowTextureId() == IMG_RAINBOW, indra/llinventory/llsettingssky.cpp:43). */
    val DEFAULT_RAINBOW: UUID = UUID.fromString("11b4c57c-56b3-04ed-1f82-2004363882e4")

    /** Default halo texture (LLSettingsSky::GetDefaultHaloTextureId() == IMG_HALO, indra/llinventory/llsettingssky.cpp:44). */
    val DEFAULT_HALO: UUID = UUID.fromString("12149143-f599-91a7-77ac-b52a3c0f59cd")

    val DEFAULT_SKY = Sky(
        doubleArrayOf(0.7342, 0.7815, 0.8999), doubleArrayOf(0.25, 0.25, 0.25), doubleArrayOf(0.4954, 0.4954, 0.6399), doubleArrayOf(0.2447, 0.4487, 0.7599),
        0.19, 0.7, 0.0001, 0.8, 1605.0, doubleArrayOf(5.0, 0.001, -0.4799), 0.2699, 1.0,
        // Sun/moon rotations are LLSettingsSky::defaults(0) (indra/llinventory/llsettingssky.cpp:882-948):
        // defaults() calls convert_azimuth_and_altitude_to_quat(altitude, azimuth) — note the
        // swapped argument order — with azimuth = pi*position + 80°, altitude = pi*position, so
        // at position 0 the sun is convert(azimuth 0, altitude 80°) and the moon is
        // convert(azimuth 22.5°, altitude 102.5°). The pre-W-6 values (0,∓0.7071,0,0.7071) were
        // 90° rotations and WRONG; the viewer sun sits 10° off the zenith, not straight up.
        convertAzimuthAltitudeToQuat(0.0, Math.toRadians(80.0)),
        convertAzimuthAltitudeToQuat(Math.toRadians(22.5), Math.toRadians(102.5)),
        0.5, 250.0, 1.0, 1.0, doubleArrayOf(0.4099, 0.4099, 0.4099),
        doubleArrayOf(1.0, 0.526, 1.0, 0.0), doubleArrayOf(1.0, 0.526, 1.0, 0.0), 0.4199, doubleArrayOf(0.2, 0.01), 0.0, DEFAULT_CLOUD_NOISE, DEFAULT_BLOOM,
        // The default sun id is null (GetDefaultSunTextureId returns LLUUID::null) — a
        // default sky draws no sun disc; the moon id is DEFAULT_MOON_ID.
        null, DEFAULT_MOON,
        // Halo/rainbow defaults (LLSettingsSky::defaults(), llsettingssky.cpp:936-938):
        // moisture 0.0, droplet radius 800.0, ice 0.0 — a default sky draws neither term.
        0.0, 800.0, 0.0, DEFAULT_RAINBOW, DEFAULT_HALO,
        // No reflection_probe_ambiance key in the built-in default sky — auto-adjust → 1.0.
        1.0,
    )

    /** Default water normal map (LLSettingsWater::DEFAULT_WATER_NORMAL, indra/llcommon/indra_constants.cpp). */
    val DEFAULT_WATER_NORMAL: UUID = UUID.fromString("822ded49-9a6c-f61c-cb89-6df54f42cdf4")

    /** Default transparent texture (LLSettingsWater transparent_texture default). */
    val DEFAULT_WATER_TRANSPARENT: UUID = UUID.fromString("2bfd3884-7e27-69b9-ba3a-3e673f680004")

    /** Default water settings asset (LLSettingsWater::DEFAULT_ASSET_ID). */
    val DEFAULT_WATER_SETTINGS: UUID = UUID.fromString("59d1a851-47e7-0e5f-1ed7-6b715154f41a")

    val DEFAULT_WATER = Water(
        doubleArrayOf(0.0156, 0.149, 0.2509), 2.0, 0.25, 0.5, 0.3999, 0.04,
        // Normal scale is LLSettingsWater::defaults(0) (indra/llinventory/llsettingswater.cpp:87-115):
        // (2.0 + offset) with offset = position*0.5 - 0.25, i.e. (1.75, 1.75, 1.75) at position 0 —
        // a PLAIN vector, not cubed (the s201 "(2+offset)³" reading was wrong; the pre-W-6 (2,2,2)
        // is the position-0.5 value, not the position-0 one).
        doubleArrayOf(1.75, 1.75, 1.75), 0.0299, 0.2,
        doubleArrayOf(1.04999, -0.42), doubleArrayOf(1.10999, -1.16),
        DEFAULT_WATER_NORMAL, DEFAULT_WATER_TRANSPARENT,
    )

    // ---- reading settings (LLSD maps, snake_case or camelCase) ------------------------------------

    private fun pick(m: Map<String, Any?>?, vararg keys: String): Any? {
        for (k in keys) {
            val v = m?.get(k)
            if (v != null) return v
        }
        return null
    }
    private fun d(v: Any?): Double? = (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull()
    private fun vec3(v: Any?, fallback: DoubleArray): DoubleArray {
        val l = v.asLlsdList()
        if (l != null && l.size >= 3) {
            val a = l.take(3).map { d(it) }
            if (a.all { it != null && it.isFinite() }) return DoubleArray(3) { a[it]!! }
        }
        return fallback.copyOf()
    }
    private fun vec2(v: Any?, fallback: DoubleArray): DoubleArray {
        val l = v.asLlsdList()
        if (l != null && l.size >= 2) {
            val a = l.take(2).map { d(it) }
            if (a.all { it != null && it.isFinite() }) return DoubleArray(2) { a[it]!! }
        }
        return fallback.copyOf()
    }
    private fun vec4(v: Any?, fallback: DoubleArray): DoubleArray {
        val l = v.asLlsdList()
        if (l != null && l.size >= 4) {
            val a = l.take(4).map { d(it) }
            if (a.all { it != null && it.isFinite() }) return DoubleArray(4) { a[it]!! }
        }
        return fallback.copyOf()
    }
    private fun uuidVal(v: Any?, fallback: UUID): UUID {
        val u = when (v) {
            is UUID -> v
            is String -> runCatching { UUID.fromString(v) }.getOrNull()
            else -> null
        }
        // A nil UUID means "no map" in the wire format; fall back to the viewer default.
        return if (u == null || (u.mostSignificantBits == 0L && u.leastSignificantBits == 0L)) fallback else u
    }

    /** A texture id that may be absent: nil/garbage/unparseable → null (the viewer's null sun texture — no disc is drawn). */
    private fun uuidOrNull(v: Any?): UUID? {
        val u = when (v) {
            is UUID -> v
            is String -> runCatching { UUID.fromString(v) }.getOrNull()
            else -> null
        }
        return if (u == null || (u.mostSignificantBits == 0L && u.leastSignificantBits == 0L)) null else u
    }
    private fun num(v: Any?, fallback: Double): Double {
        val x = if (v is List<*>) d(v.firstOrNull()) else d(v)
        return if (x != null && x.isFinite()) x else fallback
    }
    private fun quat(v: Any?, fallback: DoubleArray): DoubleArray {
        val l = v.asLlsdList()
        if (l != null && l.size >= 4) {
            val a = l.take(4).map { d(it) }
            if (a.all { it != null && it.isFinite() }) {
                val n = sqrt(a.sumOf { it!! * it })
                if (n > 1e-9) return DoubleArray(4) { a[it]!! / n }
            }
        }
        return fallback.copyOf()
    }

    fun normalizeSky(frame: Map<String, Any?>?): Sky {
        val dflt = DEFAULT_SKY
        val haze = pick(frame, "legacyHaze", "legacy_haze").asLlsdMap() ?: emptyMap()
        fun hz(vararg k: String) = pick(haze, *k) ?: pick(frame, *k)
        return Sky(
            vec3(pick(frame, "sunlightColor", "sunlight_color"), dflt.sunlightColor), vec3(hz("ambient", "ambientColor", "ambient_color"), dflt.ambient),
            vec3(hz("blueHorizon", "blue_horizon"), dflt.blueHorizon), vec3(hz("blueDensity", "blue_density"), dflt.blueDensity),
            num(hz("hazeHorizon", "haze_horizon"), dflt.hazeHorizon), num(hz("hazeDensity", "haze_density"), dflt.hazeDensity),
            num(hz("densityMultiplier", "density_multiplier"), dflt.densityMultiplier), num(hz("distanceMultiplier", "distance_multiplier"), dflt.distanceMultiplier),
            num(pick(frame, "maxY", "max_y"), dflt.maxY), vec3(pick(frame, "glow"), dflt.glow), num(pick(frame, "cloudShadow", "cloud_shadow"), dflt.cloudShadow),
            num(pick(frame, "gamma"), dflt.gamma),
            quat(pick(frame, "sunRotation", "sun_rotation"), dflt.sunRotation), quat(pick(frame, "moonRotation", "moon_rotation"), dflt.moonRotation),
            num(pick(frame, "moonBrightness", "moon_brightness"), dflt.moonBrightness), num(pick(frame, "starBrightness", "star_brightness"), dflt.starBrightness),
            num(pick(frame, "sunScale", "sun_scale"), dflt.sunScale), num(pick(frame, "moonScale", "moon_scale"), dflt.moonScale),
            vec3(pick(frame, "cloudColor", "cloud_color"), dflt.cloudColor),
            vec4(pick(frame, "cloudPosDensity1", "cloud_pos_density1"), dflt.cloudPosDensity1),
            vec4(pick(frame, "cloudPosDensity2", "cloud_pos_density2"), dflt.cloudPosDensity2),
            num(pick(frame, "cloudScale", "cloud_scale"), dflt.cloudScale),
            vec2(pick(frame, "cloudScrollRate", "cloud_scroll_rate"), dflt.cloudScrollRate),
            num(pick(frame, "cloudVariance", "cloud_variance"), dflt.cloudVariance),
            uuidVal(pick(frame, "cloudId", "cloud_id"), dflt.cloudId),
            uuidVal(pick(frame, "bloomId", "bloom_id"), dflt.bloomId),
            // sun_id: nil/garbage/absent → null (the viewer default is no sun disc).
            uuidOrNull(pick(frame, "sunId", "sun_id")),
            uuidVal(pick(frame, "moonId", "moon_id"), dflt.moonId),
            // Halo/rainbow (LLSettingsSky moisture_level/droplet_radius/ice_level,
            // rainbow_id/halo_id; validation ranges 0..1 / 5..1000 / 0..1 — recorded in
            // design §6, W-8; absent/non-numeric falls back to the default like the
            // other scalar fields, no clamping invented here).
            num(pick(frame, "moistureLevel", "moisture_level"), dflt.moistureLevel),
            num(pick(frame, "dropletRadius", "droplet_radius"), dflt.dropletRadius),
            num(pick(frame, "iceLevel", "ice_level"), dflt.iceLevel),
            uuidVal(pick(frame, "rainbowId", "rainbow_id"), dflt.rainbowId),
            uuidVal(pick(frame, "haloId", "halo_id"), dflt.haloId),
            // Probe irradiance scale (LLSettingsSky reflection_probe_ambiance):
            // absent/non-numeric → the default 1.0 (auto-adjust); a present
            // value passes through, including 0.0 (pure amblit).
            num(pick(frame, "reflectionProbeAmbiance", "reflection_probe_ambiance"), dflt.reflectionProbeAmbiance),
        )
    }

    fun normalizeWater(frame: Map<String, Any?>?): Water {
        val dflt = DEFAULT_WATER
        fun dir(v: Any?, f: DoubleArray): DoubleArray {
            val l = v.asLlsdList()
            if (l != null && l.size >= 2) {
                val a = l.take(2).map { d(it) }
                if (a.all { it != null && it.isFinite() }) return doubleArrayOf(a[0]!!, a[1]!!)
            }
            return f.copyOf()
        }
        fun uuid(v: Any?, fallback: UUID): UUID = uuidVal(v, fallback)
        return Water(
            vec3(pick(frame, "waterFogColor", "water_fog_color"), dflt.fogColor), num(pick(frame, "waterFogDensity", "water_fog_density"), dflt.fogDensity),
            num(pick(frame, "underwaterFogMod", "underwater_fog_mod"), dflt.fogMod), num(pick(frame, "fresnelOffset", "fresnel_offset"), dflt.fresnelOffset),
            num(pick(frame, "fresnelScale", "fresnel_scale"), dflt.fresnelScale), num(pick(frame, "blurMultiplier", "blur_multiplier"), dflt.blurMultiplier),
            vec3(pick(frame, "normalScale", "normal_scale"), dflt.normalScale), num(pick(frame, "scaleAbove", "scale_above"), dflt.scaleAbove),
            num(pick(frame, "scaleBelow", "scale_below"), dflt.scaleBelow),
            dir(pick(frame, "wave1Direction", "wave1_direction"), dflt.wave1Direction), dir(pick(frame, "wave2Direction", "wave2_direction"), dflt.wave2Direction),
            uuid(pick(frame, "normalMap", "normal_map"), dflt.normalMap), uuid(pick(frame, "transparentTexture", "transparent_texture"), dflt.transparentTexture),
        )
    }

    // ---- blending ---------------------------------------------------------------------------------

    private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
    private fun lerp2(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(2) { lerp(a[it], b[it], t) }
    private fun lerp3(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(3) { lerp(a[it], b[it], t) }
    private fun lerp4(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(4) { lerp(a[it], b[it], t) }

    fun slerp(a: DoubleArray, b: DoubleArray, t: Double): DoubleArray {
        var dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
        val bb = if (dot < 0) DoubleArray(4) { -b[it] } else b
        dot = abs(dot)
        if (dot > 0.9995) {
            val q = DoubleArray(4) { lerp(a[it], bb[it], t) }
            val n = sqrt(q.sumOf { it * it })
            return DoubleArray(4) { q[it] / n }
        }
        val theta = acos(min(1.0, dot))
        val s = sin(theta)
        val wa = sin((1 - t) * theta) / s
        val wb = sin(t * theta) / s
        return DoubleArray(4) { a[it] * wa + bb[it] * wb }
    }

    fun blendSky(a: Sky, b: Sky, t: Double) = Sky(
        lerp3(a.sunlightColor, b.sunlightColor, t), lerp3(a.ambient, b.ambient, t), lerp3(a.blueHorizon, b.blueHorizon, t), lerp3(a.blueDensity, b.blueDensity, t),
        lerp(a.hazeHorizon, b.hazeHorizon, t), lerp(a.hazeDensity, b.hazeDensity, t), lerp(a.densityMultiplier, b.densityMultiplier, t),
        lerp(a.distanceMultiplier, b.distanceMultiplier, t), lerp(a.maxY, b.maxY, t), lerp3(a.glow, b.glow, t), lerp(a.cloudShadow, b.cloudShadow, t), lerp(a.gamma, b.gamma, t),
        slerp(a.sunRotation, b.sunRotation, t), slerp(a.moonRotation, b.moonRotation, t), lerp(a.moonBrightness, b.moonBrightness, t),
        lerp(a.starBrightness, b.starBrightness, t), lerp(a.sunScale, b.sunScale, t), lerp(a.moonScale, b.moonScale, t), lerp3(a.cloudColor, b.cloudColor, t),
        lerp4(a.cloudPosDensity1, b.cloudPosDensity1, t), lerp4(a.cloudPosDensity2, b.cloudPosDensity2, t), lerp(a.cloudScale, b.cloudScale, t),
        lerp2(a.cloudScrollRate, b.cloudScrollRate, t), lerp(a.cloudVariance, b.cloudVariance, t),
        // Texture fields cannot lerp (LLSettingsSky::blend): the blend keeps the current
        // noise texture; the draw pool binds the next one alongside it and mixes by the
        // blend factor instead of interpolating an asset id. The bloom id is the same:
        // the stars shader binds current + next with blend_factor 0 (renderStarsDeferred
        // never assigns it — design §6, stars), so the current id is what renders.
        // The sun id is the same shape (the sun shader cross-fades by blend_factor,
        // design §6, sun/moon discs); the moon id is too, except the moon never
        // cross-fades at all (its blend lines are commented out) — only the current
        // moon texture is ever bound. The rainbow/halo ids are the same shape again
        // (no cross-fade, no ALTERNATE bind — design §6, halo/rainbow, W-8):
        // only the current textures are ever bound, and the next ids are stored
        // but never rendered.
        a.cloudId, a.bloomId, a.sunId, a.moonId,
        // Halo/rainbow numerics DO lerp (LLSettingsSky::blend :631-633).
        lerp(a.moistureLevel, b.moistureLevel, t), lerp(a.dropletRadius, b.dropletRadius, t), lerp(a.iceLevel, b.iceLevel, t),
        a.rainbowId, a.haloId,
        // The probe scale lerps like the other scalars (LLSettingsSky::blend).
        lerp(a.reflectionProbeAmbiance, b.reflectionProbeAmbiance, t),
    )

    fun blendWater(a: Water, b: Water, t: Double): Water {
        fun l2(x: DoubleArray, y: DoubleArray) = doubleArrayOf(lerp(x[0], y[0], t), lerp(x[1], y[1], t))
        return Water(
            lerp3(a.fogColor, b.fogColor, t), lerp(a.fogDensity, b.fogDensity, t), lerp(a.fogMod, b.fogMod, t), lerp(a.fresnelOffset, b.fresnelOffset, t),
            lerp(a.fresnelScale, b.fresnelScale, t), lerp(a.blurMultiplier, b.blurMultiplier, t), lerp3(a.normalScale, b.normalScale, t),
            lerp(a.scaleAbove, b.scaleAbove, t), lerp(a.scaleBelow, b.scaleBelow, t), l2(a.wave1Direction, b.wave1Direction), l2(a.wave2Direction, b.wave2Direction),
            // Texture fields cannot lerp (LLSettingsWater::blend): the blend keeps the current
            // map; the draw pool binds the next map alongside it and mixes by the blend factor
            // (see waterPair) instead of interpolating an asset id.
            a.normalMap, a.transparentTexture,
        )
    }

    // ---- clouds (class1/deferred/cloudsF.glsl, cf58687) -----------------------------------------

    /** Cloud coverage density from cloud_shadow (cloudsF.glsl:323). */
    fun cloudDensity(cloudShadow: Double) = 2.0 * (cloudShadow - 0.25)

    /** Altitude fade (cloudsF.glsl:171): 0 below the horizon, 1 at/above the dome clamp. */
    fun cloudAltitudeBlend(relUp: Double, maxY: Double = CLOUD_DOME_MAX_Y): Double = min(1.0, max(0.0, (relUp + 512.0) / maxY))

    /**
     * Cloud scroll delta (LLEnvironment::updateCloudScroll, llenvironment.cpp:1668-1686):
     * the delta accumulates `dt * rate / 100` and persists across sky transitions so clouds
     * do not jump when the sky changes; an exactly-zero rate resets it. Returns the new delta.
     */
    fun accumulateCloudScroll(delta: DoubleArray, rate: DoubleArray, dtSeconds: Double): DoubleArray {
        if (rate.size < 2) return delta.copyOf()
        if (rate[0] == 0.0 && rate[1] == 0.0) return doubleArrayOf(0.0, 0.0)
        val dt = if (dtSeconds.isFinite() && dtSeconds > 0) dtSeconds else 0.0
        return doubleArrayOf(delta[0] + dt * rate[0] / 100.0, delta[1] + dt * rate[1] / 100.0)
    }

    /**
     * Main + self-shadow cloud opacity (cloudsF.glsl:358-388), given the three noise samples
     * ([n1] large layer, [n2] large self-shadow layer, [n3] small layer), the coverage density
     * from [cloudDensity], the .z of the two position/density pairs, and the altitude blend.
     * Returns `[alpha1, alpha2]`; the caller multiplies the colour by `(1 - alpha2)`.
     * The disturbance / density-variance modulation (cloudsF.glsl:333-352) needs the noise
     * texture, so it lives in the shader — this function takes the final density.
     */
    fun cloudAlphas(
        n1: Double,
        n2: Double,
        n3: Double,
        density: Double,
        posDensity1Z: Double,
        posDensity2Z: Double,
        altitudeBlend: Double,
    ): DoubleArray {
        var a1 = (n1 - 0.5) + (n3 - 0.5) * posDensity2Z
        a1 = min(max(a1 + density, 0.0) * 10.0 * posDensity1Z, 1.0)
        a1 = 1.0 - a1 * a1
        a1 = 1.0 - a1 * a1
        a1 *= altitudeBlend
        var a2 = n2 - 0.5
        a2 = min(max(a2 + density, 0.0) * 2.5 * posDensity1Z, 1.0)
        a2 = 1.0 - a2
        a2 = 1.0 - a2 * a2
        return doubleArrayOf(min(1.0, max(0.0, a1)), min(1.0, max(0.0, a2)))
    }

    // ---- day cycle ----------------------------------------------------------------------------------

    /** Where in the cycle we are (0..1) at [nowSeconds] (Unix time) for the region's day length and offset in seconds. */
    fun dayFraction(nowSeconds: Double, dayLength: Double, dayOffset: Double = 0.0): Double {
        val length = if (dayLength.isFinite() && dayLength > 0) dayLength else 14400.0
        val t = (((nowSeconds + (if (dayOffset.isFinite()) dayOffset else 0.0)) % length) + length) % length
        return t / length
    }

    private class Key(val time: Double, val frame: Map<String, Any?>)

    private fun trackKeys(cycle: Map<String, Any?>, track: Int): List<Key> {
        val entries = cycle["tracks"].asLlsdList()?.getOrNull(track).asLlsdList() ?: return emptyList()
        val frames = cycle["frames"].asLlsdMap() ?: return emptyList()
        return entries.mapNotNull { e ->
            val m = e.asLlsdMap() ?: return@mapNotNull null
            val time = d(pick(m, "keyKeyframe", "key_keyframe")) ?: return@mapNotNull null
            val frame = frames[pick(m, "keyName", "key_name")?.toString()].asLlsdMap() ?: return@mapNotNull null
            Key(time, frame)
        }.sortedBy { it.time }
    }

    class Bracket(val a: Map<String, Any?>, val b: Map<String, Any?>, val t: Double)

    /** Frames either side of [fraction] on a track and how far between them, wrapping around the day. Null if the track is empty. */
    fun bracket(cycle: Map<String, Any?>, track: Int, fraction: Double): Bracket? {
        val keys = trackKeys(cycle, track)
        if (keys.isEmpty()) return null
        if (keys.size == 1) return Bracket(keys[0].frame, keys[0].frame, 0.0)
        val next = keys.indexOfFirst { it.time > fraction }
        val prev: Key
        val after: Key
        val span: Double
        val into: Double
        when {
            next == -1 -> {
                prev = keys.last()
                after = keys[0]
                span = 1 - prev.time + after.time
                into = fraction - prev.time
            }

            next == 0 -> {
                prev = keys.last()
                after = keys[0]
                span = 1 - prev.time + after.time
                into = fraction + 1 - prev.time
            }

            else -> {
                prev = keys[next - 1]
                after = keys[next]
                span = after.time - prev.time
                into = fraction - prev.time
            }
        }
        return Bracket(prev.frame, after.frame, if (span > 1e-9) (into / span).coerceIn(0.0, 1.0) else 0.0)
    }

    /** Ground-level sky for a point in the day: the first sky track that has keys, else the first sky frame, else defaults. */
    fun skyAt(cycle: Map<String, Any?>?, fraction: Double): Sky {
        if (cycle == null) return DEFAULT_SKY
        for (track in 1..4) bracket(cycle, track, fraction)?.let { return blendSky(normalizeSky(it.a), normalizeSky(it.b), it.t) }
        val frames = cycle["frames"].asLlsdMap()?.values.orEmpty()
        val sky = frames.firstNotNullOfOrNull { f -> f.asLlsdMap()?.takeIf { pick(it, "type") == "sky" || pick(it, "sunlightColor", "sunlight_color") != null } }
        return if (sky != null) normalizeSky(sky) else DEFAULT_SKY
    }

    fun waterAt(cycle: Map<String, Any?>?, fraction: Double): Water {
        if (cycle != null) {
            bracket(cycle, 0, fraction)?.let { return blendWater(normalizeWater(it.a), normalizeWater(it.b), it.t) }
            findWaterFrame(cycle)?.let { return normalizeWater(it) }
        }
        return DEFAULT_WATER
    }

    /** The single water frame on a cycle with no track-0 keys, if any. */
    private fun findWaterFrame(cycle: Map<String, Any?>): Map<String, Any?>? {
        val frames = cycle["frames"].asLlsdMap()?.values.orEmpty()
        return frames.firstNotNullOfOrNull { f -> f.asLlsdMap()?.takeIf { pick(it, "type") == "water" || pick(it, "waterFogColor", "water_fog_color") != null } }
    }

    /**
     * The two water frames either side of [fraction] on track 0 and the blend between them:
     * (current, next, t). The draw pool binds the current normal map and the next one and mixes
     * the two sampled wave fields by t (LLDrawPoolWater binds BUMP_MAP / BUMP_MAP2 with
     * blend_factor); the scalars come from [waterAt]. With no bracket the same frame is both
     * sides and t is 0.
     */
    fun waterPair(cycle: Map<String, Any?>?, fraction: Double): Triple<Water, Water, Double> {
        if (cycle != null) {
            bracket(cycle, 0, fraction)?.let { return Triple(normalizeWater(it.a), normalizeWater(it.b), it.t) }
            findWaterFrame(cycle)?.let {
                val w = normalizeWater(it)
                return Triple(w, w, 0.0)
            }
        }
        return Triple(DEFAULT_WATER, DEFAULT_WATER, 0.0)
    }

    /**
     * The two sky frames either side of [fraction] on the first sky track that
     * has keys (tracks 1..4, same search as [skyAt]) and the blend between
     * them: (current, next, t). Texture fields cannot lerp, so the draw pool
     * binds the current noise texture ([Sky.cloudId]) and the next
     * ([skyNext].cloudId) and mixes by t (LLDrawPoolWLSky binds the two noise
     * textures with blend_factor); the scalars come from [skyAt]. With no
     * bracket the same frame is both sides and t is 0.
     */
    fun skyPair(cycle: Map<String, Any?>?, fraction: Double): Triple<Sky, Sky, Double> {
        if (cycle != null) {
            for (track in 1..4) bracket(cycle, track, fraction)?.let { return Triple(normalizeSky(it.a), normalizeSky(it.b), it.t) }
            val frames = cycle["frames"].asLlsdMap()?.values.orEmpty()
            val sky = frames.firstNotNullOfOrNull { f -> f.asLlsdMap()?.takeIf { pick(it, "type") == "sky" || pick(it, "sunlightColor", "sunlight_color") != null } }
            if (sky != null) {
                val s = normalizeSky(sky)
                return Triple(s, s, 0.0)
            }
        }
        return Triple(DEFAULT_SKY, DEFAULT_SKY, 0.0)
    }

    // ---- derived values -------------------------------------------------------------------------------

    /**
     * Sun/moon rotation quaternion from azimuth/altitude (radians): the viewer's
     * `convert_azimuth_and_altitude_to_quat` (indra/llinventory/llsettingssky.cpp:47-72, cf58687) —
     * an axis-angle construction, NOT Euler angles: dir from the two angles, axis = +X × dir,
     * angle = acos(+X · dir). Returns (x, y, z, w). The degenerate case (dir parallel to +X,
     * angle 0) is the identity. defaults() calls it with its two arguments SWAPPED
     * (convert(altitude, azimuth)), so callers must pass the viewer's argument values, not the
     * parameter names — see DEFAULT_SKY.
     */
    fun convertAzimuthAltitudeToQuat(azimuth: Double, altitude: Double): DoubleArray {
        val dir = doubleArrayOf(cos(azimuth) * cos(altitude), sin(azimuth) * cos(altitude), sin(altitude))
        val axis = doubleArrayOf(0.0, -dir[2], dir[1])
        val axisLen = sqrt(axis.sumOf { it * it })
        val angle = acos(dir[0].coerceIn(-1.0, 1.0))
        if (axisLen < 1e-9) return doubleArrayOf(0.0, 0.0, 0.0, 1.0)
        val s = sin(angle / 2) / axisLen
        return doubleArrayOf(axis[0] * s, axis[1] * s, axis[2] * s, cos(angle / 2))
    }

    /** World direction of the sun/moon: the +X axis rotated by the quaternion (x, y, z, w). */
    fun directionFrom(q: DoubleArray): DoubleArray {
        val x = q[0]
        val y = q[1]
        val z = q[2]
        val w = q[3]
        val v = doubleArrayOf(1 - 2 * (y * y + z * z), 2 * (x * y + w * z), 2 * (x * z - w * y))
        val n = sqrt(v.sumOf { it * it })
        return if (n > 1e-9) DoubleArray(3) { v[it] / n } else doubleArrayOf(0.0, 0.0, 1.0)
    }

    private const val LIGHT_LIMIT = 1.1920929e-7 * 8

    fun skyState(sky: Sky, sun: DoubleArray? = null, moon: DoubleArray? = null): SkyState {
        fun unit(v: DoubleArray?): DoubleArray? {
            if (v == null || !v.all { it.isFinite() }) return null
            val n = sqrt(v.sumOf { it * it })
            return if (n > 1e-9) DoubleArray(3) { v[it] / n } else null
        }
        val sunDir = unit(sun) ?: directionFrom(sky.sunRotation)
        val moonDir = unit(moon) ?: directionFrom(sky.moonRotation)
        val sunUp = sunDir[2] >= 0
        val moonUp = moonDir[2] >= 0
        // One scene light (design §6, all-effects audit E-1): the sun when it is up, the
        // moon when only it is up, straight down when neither is up — the viewer's
        // getLightDirection() else-branch (z_axis_neg). The pre-E-1 trunk used the
        // below-horizon moon direction here when neither body was up.
        val light = if (sunUp) {
            sunDir
        } else if (moonUp) {
            moonDir
        } else {
            doubleArrayOf(0.0, 0.0, -1.0)
        }
        val glow = if (sunUp) {
            1.0
        } else if (moonUp) {
            sky.moonBrightness * 0.25
        } else {
            0.0
        }
        val lightAtten = DoubleArray(3) { (sky.blueDensity[it] + sky.hazeDensity * 0.25) * sky.densityMultiplier * sky.maxY }
        val transmittance = DoubleArray(3) { exp(-(sky.blueDensity[it] + sky.hazeDensity) * sky.densityMultiplier * sky.maxY) }
        var lighty = abs(light[2])
        if (lighty >= LIGHT_LIMIT) lighty = 1 / lighty
        lighty = max(LIGHT_LIMIT, lighty)
        fun attenuate(c: DoubleArray) = DoubleArray(3) { c[it] * exp(-lightAtten[it] * lighty) * transmittance[it] }
        val sunDiffuse = attenuate(sky.sunlightColor)
        val sunAmbient = DoubleArray(3) { sky.ambient[it] + (1 - sky.ambient[it]) * sky.cloudShadow * 0.5 }
        val moonBrightness = if (moonUp) sky.moonBrightness else 0.001
        val moonDiffuse = attenuate(sky.sunlightColor).map { it * moonBrightness }.toDoubleArray()
        val moonAmbient = doubleArrayOf(0.66 * 0.0125, 0.66 * 0.0125, 1.2 * 0.0125)
        // Black when neither body is up (viewer setupHWLights: Light0 black) — the
        // pre-E-1 trunk fed the 0.001× moon diffuse here, nearly black but not black.
        val lightDiffuse = if (sunUp) {
            sunDiffuse
        } else if (moonUp) {
            moonDiffuse
        } else {
            doubleArrayOf(0.0, 0.0, 0.0)
        }
        return SkyState(sunDir, moonDir, sunUp, moonUp, light, lightDiffuse, glow, sunDiffuse, sunAmbient, moonDiffuse, moonAmbient)
    }

    /** The sky colour looking along [dir] (before tone mapping), the CPU twin of the sky shader. */
    fun atmosphereColor(sky: Sky, state: SkyState, dirIn: DoubleArray): DoubleArray {
        val n = sqrt(dirIn.sumOf { it * it }).let { if (it == 0.0) 1.0 else it }
        val dv = DoubleArray(3) { dirIn[it] / n }
        var rel = doubleArrayOf(dv[0] * 15000, dv[1] * 15000, dv[2] * 15000 + 50)
        if (rel[2] > 0) {
            val k = sky.maxY / rel[2]
            rel = DoubleArray(3) { rel[it] * k }
        } else if (rel[2] < 0) {
            val k = -32000 / rel[2]
            rel = DoubleArray(3) { rel[it] * k }
        }
        val relLen = sqrt(rel.sumOf { it * it })
        val relNorm = DoubleArray(3) { rel[it] / relLen }
        val light = state.lightDirection
        val lightDot = relNorm[0] * light[0] + relNorm[1] * light[1] + relNorm[2] * light[2]
        // The viewer's sky shader (class1/deferred/skyF.glsl:262, cf58687):
        // sunlight = sun_up ? sunlight_color : moonlight_color * 0.7 ("magic 0.7 to match legacy color").
        // getMoonlightColor() returns getSunlightColor() (llsettingssky.cpp), so the night term is
        // sunlight_color * 0.7 — the same value this computes. The 0.7 scales the MOONLIGHT
        // colour, not the sunlight; there is no 0.7 on sunlight anywhere in the viewer.
        // (The clouds shader correctly has no 0.7 at all — cloudsF has no moonlight term.)
        val lightColor = if (state.sunUp) sky.sunlightColor else sky.sunlightColor.map { it * 0.7 }.toDoubleArray()
        val blue = sky.blueDensity
        val haze = sky.hazeDensity
        val combined = DoubleArray(3) { max(abs(blue[it]) + abs(haze), 1e-6) }
        val blueWeight = DoubleArray(3) { blue[it] / combined[it] }
        val hazeWeight = DoubleArray(3) { haze / combined[it] }
        val offAxis = 1 / max(1e-6, max(0.0, relNorm[2]) + light[2])
        val sunlight = DoubleArray(3) { lightColor[it] * exp(-((blue[it] + haze * 0.25) * sky.densityMultiplier * sky.maxY) * offAxis) }
        val transmittance = DoubleArray(3) { exp(-combined[it] * relLen * sky.densityMultiplier) }
        var glow = max(1 - lightDot, 0.001) * sky.glow[0]
        glow = glow.pow(sky.glow[2])
        glow = if (state.sunMoonGlowFactor < 1) 0.0 else state.sunMoonGlowFactor * (glow + 0.25)
        val above = DoubleArray(3) { (sky.blueHorizon[it] * blueWeight[it] * (sunlight[it] + sky.ambient[it]) + sky.hazeHorizon * hazeWeight[it] * (sunlight[it] * glow + sky.ambient[it])) * (1 - transmittance[it]) }
        val ambient = DoubleArray(3) { sky.ambient[it] + max(0.0, 1 - sky.ambient[it]) * sky.cloudShadow * 0.5 }
        val dimmed = DoubleArray(3) { sunlight[it] * max(0.0, 1 - sky.cloudShadow) }
        val below = DoubleArray(3) { sky.blueHorizon[it] * blueWeight[it] * (dimmed[it] + ambient[it]) + sky.hazeHorizon * hazeWeight[it] * (dimmed[it] * glow + ambient[it]) }
        return DoubleArray(3) {
            val blend = 1 - transmittance[it].pow(0.25)
            min(5.0, max(0.0, (above[it] + (below[it] - above[it]) * blend) * 2))
        }
    }

    /** Display colour for a sky radiance, as the sky shader's soft clip and gamma. */
    fun toneMapSky(c: DoubleArray) = DoubleArray(3) { (1 - exp(-c[it] * 1.2)).pow(1 / 2.2) }
}
