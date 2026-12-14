package app.linkpoint.core.env

import kotlin.math.abs
import kotlin.math.pow

/**
 * Analytic ambient light — the viewer's `amblit` term (design §6, E-6
 * remainder; pinned official viewer cf58687 — spec-capture
 * browser-task:b4e4cbd9, 00:02–00:18 CST Dec 2, + my own raw read of
 * `llsettingssky.cpp` at the same commit).
 *
 * The viewer does NOT feed objects amblit AND probe irradiance additively —
 * it MIXES them. `softenLightF.glsl:174` seeds `irradiance = amblit_linear`,
 * then `sampleReflectionProbes` (`class3/deferred/reflectionProbeF.glsl:774-779`,
 * via `doProbeSample` :735-747 → `sampleProbeAmbient` :634 →
 * `tapIrradianceMap` :569/:571) replaces it with
 * `mix(amblit, probe * s, min(s, 1.0))` where `s = refParams[i].x`, the
 * probe's irradiance scale — so diffuse IBL = `(1-s)·amblit + s²·probe`
 * (s = 0 → pure amblit, s = 1 → pure probe). `adjustIrradiance`
 * (`softenLightF.glsl:109-117`) is a no-op without HAS_SSAO — the
 * `max(amblit_linear, irradiance)` line is commented out. The legacy branch
 * (`softenLightF.glsl:214/:219/:221/:224`) uses the same mix via
 * `sampleReflectionProbesLegacy` (`reflectionProbeF.glsl:842-864`).
 *
 * `amblit` itself (`calcAtmosphericVars` /
 * `calcAtmosphericVarsLinear`, `class1/windlight/atmosphericsFuncs.glsl:110-125`
 * / `:147-165`): `tmpAmbient = amb_color + (1 - amb_color) * cloud_shadow * 0.5`,
 * `amblit = pow(tmpAmbient, 0.9) * 0.57`; the non-classic branch (`:154-159`)
 * then decodes it sRGB→linear and desaturates it to a greyscale luminance
 * (`dot(amblit, (0.2126, 0.7152, 0.0722))`); `:164 amblit *= sky_ambient_scale`.
 * It is PER-FRAGMENT: `ambientLighting(norm, light_dir)` (`:137-144`) scales
 * it by the surface normal in `calcAtmosphericVarsLinear` `:152`, called with
 * the G-buffer normal in `softenLightF` `:157` (wave normal in `waterF`).
 * The scales are bound in `LLSettingsVOSky::applySpecial`
 * (`llsettingsvo.cpp:804-806, 817-818`): `RenderSkySunlightScale` 1.5,
 * `RenderHDRSkySunlightScale` 1.5, `RenderSkyAmbientScale` 1.5
 * (LLCachedControl fallback defaults; `settings.xml` presence confirmed,
 * line numbers unpinned). `RenderSkyAutoAdjustAmbientScale` 0.75 (`:799`)
 * scales the `ambient_color` uniform itself, not the scale.
 *
 * Probe scale default (raw read, `llsettingssky.cpp`): the
 * `reflection_probe_ambiance` key (`SETTING_REFLECTION_PROBE_AMBIANCE`,
 * `:253`); `DEFAULT_AUTO_ADJUST_PROBE_AMBIANCE = 1.f` (`:259-261`);
 * `loadValuesFromLLSD` (`:2197-2213`): an absent key means auto-adjust
 * (`mReflectionProbeAmbiance = 0`); a present key carries the asset value;
 * `getReflectionProbeAmbiance(auto_adjust)` (`:3394-3409`) returns 1.0 when
 * auto-adjusting, else the asset value — so s = 1.0 for legacy/auto-adjust
 * skies (the default, including the built-in default sky) and the asset
 * value for EEP skies that carry the key. At s = 1 the viewer diffuse IBL
 * is pure probe and amblit contributes nothing.
 *
 * DECISION (Filament expression, session 260): diffuse IBL =
 * `(1-s)·amblit + s²·probe`, expressed as (a) the IndirectLight intensity
 * carries the s² probe weight — the trunk's existing single-intensity
 * structure (the specular follows the diffuse scale, as today; the viewer's
 * separate `refParams.y` radiance scale is a recorded deviation, not
 * implemented) — and (b) the amblit term enters `prim_lit.mat` (+ masked
 * sibling) as a `postLightingColor` additive:
 * `amblitFrag · (1-s) · baseColor/π`, where `amblitFrag = uAmblitGrey ×
 * ambientLightingFactor(material.normal, uAmblitLightDir)`, computed
 * in-shader from per-frame uniforms. Rationale: `postLightingColor` is
 * additive after the BRDF (the s246 projector precedent), so it cannot
 * double-count the IBL diffuse; at s = 1 the additive vanishes and the
 * material is pure probe — exactly the viewer at defaults. NOT emissive:
 * emissive is the face's own emission and feeds the bloom-threshold path
 * (s258 `uGlow`) — amblit is dim irradiance, not emission, and must never
 * trip bloom. NOT `ambientOcclusion`: it already carries the ORM occlusion
 * and would scale the specular IBL too; the s² weight belongs on the global
 * IndirectLight intensity. CONSEQUENCE (wired in session 262):
 * `DynamicSH.iblIntensity(ambient)` — the Lumiya luminance×4 rule — is
 * SUPERSEDED by the probe-scale rule; the noon SH coefficients themselves
 * are untouched, but the `iblIntensity` pins + `IndirectLightManager` +
 * `ReflectionsManager` fingerprint changed, and the noon brightness
 * calibration must be re-checked on device, not assumed. `Sky` gained
 * `reflectionProbeAmbiance` (absent key → 1.0 auto-adjust). Wiring detail:
 * `postLightingColor` is write-once in the projector code (plain `=` inside
 * the `uUseProjector` block) — the amblit term ACCUMULATES into the same
 * slot (`+=`), never overwrites it. The trunk is non-classic only; the
 * classic RGB path is kept here for the record / mirror shells.
 *
 * This file is the pure resolver (per-frame part + the mix weights + the
 * bind resolver [resolveBind]); the per-fragment normal factor lives in the
 * material shader, and the material bind is `Materials.reamblit` (app side),
 * fed from `WorldRenderer.syncEnvironment`.
 */
object Amblit {

    /** `pow(tmpAmbient, 0.9)` — `atmosphericsFuncs.glsl:125`. */
    const val AMBLIT_EXPONENT = 0.9

    /** `* 0.57` — `atmosphericsFuncs.glsl:125`. */
    const val AMBLIT_SCALE = 0.57

    /** `sky_ambient_scale` — `RenderSkyAmbientScale`, default 1.5 (`llsettingsvo.cpp:806`). */
    const val SKY_AMBIENT_SCALE = 1.5

    /** `sky_sunlight_scale` — `RenderSkySunlightScale`, default 1.5 (`llsettingsvo.cpp:804`).
     * Record only: it scales `sunlit`, not `amblit`. */
    const val SKY_SUNLIGHT_SCALE = 1.5

    /** `DEFAULT_AUTO_ADJUST_PROBE_AMBIANCE` — `llsettingssky.cpp:259-261`. */
    const val PROBE_AMBIANCE_AUTO_ADJUST = 1.0

    /** Greyscale luminance weights — `calcAtmosphericVarsLinear` `:156`. */
    val LUMINANCE_WEIGHTS = doubleArrayOf(0.2126, 0.7152, 0.0722)

    /**
     * `tmpAmbient = amb_color + (1 - amb_color) * cloud_shadow * 0.5`,
     * per channel (`atmosphericsFuncs.glsl:113`). [ambient] is the RAW sky
     * ambient (the bound `ambient_color` uniform); [cloudShadow] is the
     * sky's `cloud_shadow` (0..1).
     */
    fun tmpAmbient(ambient: DoubleArray, cloudShadow: Double): DoubleArray =
        DoubleArray(3) { ambient[it] + (1.0 - ambient[it]) * cloudShadow * 0.5 }

    /**
     * `amblit = pow(tmpAmbient, 0.9) * 0.57`, per channel
     * (`atmosphericsFuncs.glsl:125`) — still in display space; the
     * non-classic branch decodes it afterwards ([amblitGreyPerFrame]).
     */
    fun amblitRaw(tmpAmbient: DoubleArray): DoubleArray =
        DoubleArray(3) { tmpAmbient[it].pow(AMBLIT_EXPONENT) * AMBLIT_SCALE }

    /**
     * `ambientLighting(norm, light_dir)` (`atmosphericsFuncs.glsl:137-144`):
     * `min(|dot|, 1) * 0.5`, squared, `1 - that` — a scalar in [0.75, 1.0]:
     * 1.0 when the normal is perpendicular to the light direction, 0.75
     * when parallel or anti-parallel. Applied per fragment in the material
     * shader; kept here pure so the mirror shells and the tests share it.
     */
    fun ambientLightingFactor(normal: DoubleArray, lightDir: DoubleArray): Double {
        val dot = abs(
            normal[0] * lightDir[0] + normal[1] * lightDir[1] + normal[2] * lightDir[2],
        ).coerceIn(0.0, 1.0)
        val a = dot * 0.5
        return 1.0 - a * a
    }

    /**
     * Non-classic per-frame amblit: sRGB→linear decode of [amblitRaw], then
     * greyscale luminance, then `× sky_ambient_scale`
     * (`calcAtmosphericVarsLinear` `:154-159` + `:164`). The normal factor
     * is NOT applied here — the material shader multiplies it per fragment.
     * Returns the single grey scalar the `uAmblitGrey` uniform carries.
     */
    fun amblitGreyPerFrame(
        ambient: DoubleArray,
        cloudShadow: Double,
        skyAmbientScale: Double = SKY_AMBIENT_SCALE,
    ): Double {
        val raw = amblitRaw(tmpAmbient(ambient, cloudShadow))
        val lum = LUMINANCE_WEIGHTS[0] * DynamicSH.srgbToLinear(raw[0]) +
            LUMINANCE_WEIGHTS[1] * DynamicSH.srgbToLinear(raw[1]) +
            LUMINANCE_WEIGHTS[2] * DynamicSH.srgbToLinear(raw[2])
        return lum * skyAmbientScale
    }

    /**
     * Classic per-frame amblit: the raw RGB value `× sky_ambient_scale` —
     * no sRGB decode, no greyscale (`calcAtmosphericVarsLinear` skips
     * `:154-159` in classic mode; `:164` still applies). The trunk is
     * non-classic only; kept for the record / mirror shells.
     */
    fun amblitClassicPerFrame(
        ambient: DoubleArray,
        cloudShadow: Double,
        skyAmbientScale: Double = SKY_AMBIENT_SCALE,
    ): DoubleArray {
        val raw = amblitRaw(tmpAmbient(ambient, cloudShadow))
        return DoubleArray(3) { raw[it] * skyAmbientScale }
    }

    /** The two weights of the viewer mix `diffuse = (1-s)·amblit + s²·probe`. */
    data class ProbeMixWeights(val amblitWeight: Double, val probeWeight: Double)

    /**
     * Mix weights for probe scale [probeScale] (`tapIrradianceMap`
     * `:569/:571`: `col = probe * s; col = mix(amblit, col, min(s, 1.0))`).
     * The mix weight is clamped to [0, 1]; the pre-scale is the raw value,
     * so s > 1 keeps scaling the probe up (`probeWeight = wMix * s`) while
     * the amblit weight is already 0, and s < 0 clamps to pure amblit.
     */
    fun probeMixWeights(probeScale: Double): ProbeMixWeights {
        val wMix = probeScale.coerceIn(0.0, 1.0)
        return ProbeMixWeights(amblitWeight = 1.0 - wMix, probeWeight = wMix * probeScale)
    }

    /**
     * The viewer mix itself, per channel: `(1-s)·amblit + s²·probe`
     * (`tapIrradianceMap` `:569/:571`, with the [probeMixWeights] rule).
     */
    fun mixAmblitProbe(amblit: DoubleArray, probe: DoubleArray, probeScale: Double): DoubleArray {
        val w = probeMixWeights(probeScale)
        return DoubleArray(3) { w.amblitWeight * amblit[it] + w.probeWeight * probe[it] }
    }

    /**
     * Probe scale for a sky asset: absent `reflection_probe_ambiance` key
     * (legacy / auto-adjust sky) → [PROBE_AMBIANCE_AUTO_ADJUST] (1.0);
     * present key → the asset value (`loadValuesFromLLSD` `:2197-2213`).
     */
    fun probeScaleForAsset(assetValue: Double?): Double =
        assetValue ?: PROBE_AMBIANCE_AUTO_ADJUST

    /**
     * The per-frame amblit bind (design §6, E-6 remainder — the wiring chunk,
     * session 262): the three values the lit materials need, resolved from one
     * environment sample. [ambient] is the sample's raw ambient
     * ([EnvSample.ambientColor] — raw sky ambient by day, moon ambient by
     * night); [cloudShadow] the sky's `cloud_shadow`; [probeScale] the sky's
     * resolved `reflectionProbeAmbiance`.
     *
     * [AmblitBind.grey] is [amblitGreyPerFrame] (the non-classic grey scalar
     * for `uAmblitGrey`); [AmblitBind.amblitWeight] is the mix weight for
     * `uAmblitWeight` (1 at s = 0, 0 at s = 1 — at the default scale the
     * additive vanishes and the material is pure probe, exactly the viewer
     * at defaults); [AmblitBind.probeWeight] is the same mix's probe weight,
     * which [DynamicSH.iblIntensity] applies to the IndirectLight intensity
     * — one resolver, so the shader additive and the IBL intensity can never
     * disagree about the mix. The per-fragment normal factor lives in the
     * material shader, and the light direction rides separately
     * (`uAmblitLightDir` = the sample's light direction).
     */
    data class AmblitBind(val grey: Double, val amblitWeight: Double, val probeWeight: Double)

    fun resolveBind(ambient: DoubleArray, cloudShadow: Double, probeScale: Double): AmblitBind {
        val weights = probeMixWeights(probeScale)
        return AmblitBind(
            grey = amblitGreyPerFrame(ambient, cloudShadow),
            amblitWeight = weights.amblitWeight,
            probeWeight = weights.probeWeight,
        )
    }
}
