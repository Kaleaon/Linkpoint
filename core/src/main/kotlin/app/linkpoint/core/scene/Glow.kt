package app.linkpoint.core.scene

import kotlin.math.max
import kotlin.math.min

/*
 * Glow / bloom (design §6, E-5 glow/bloom; pinned official viewer cf58687 —
 * spec-capture browser-task:29bf4cd3, 18:28–19:30 CST, all pins blob-verified
 * at that commit; Filament 1.81 BloomOptions semantics from
 * `filament/include/filament/Options.h` at v1.81.0, raw read 19:36 CST).
 *
 * Viewer chain (`indra/newview/pipeline.cpp`, 11,561 lines — there is no
 * `llpipeline.cpp` at this commit): `renderFinalize` (`:8027`) runs
 * `generateLuminance` (`:8054`), `generateExposure` (`:8055`), `tonemap`
 * (`:8061`), then `generateGlow(&mPostPingMap)` (`:8076`) and
 * `combineGlow(source, target)` (`:8081`) unconditionally every frame; the
 * gate is inside `generateGlow` (`:7370`, `if (sRenderGlow)` — else it
 * just clears `mGlow[1]`, so the combine adds black, a no-op).
 * `sRenderGlow` is set in `LLViewerShaderMgr::setShaders()`
 * (`llviewershadermgr.cpp:579`) from the `RenderGlow` setting, and forced
 * false if the glow shaders fail to load.
 *
 * `generateGlow` (`:7367–7475`): the extract reads the TONEMAPPED final
 * image (`mPostPingMap`, bound as `DIFFUSE_MAP`, `:7405–7408`) — NOT the
 * deferred emissive buffer directly — and writes `mGlow[2]`; the blur
 * ping-pongs `mGlow[0]`/`mGlow[1]` with `gGlowProgram`, first pass reading
 * `mGlow[2]`, horizontal delta on even passes, vertical on odd, ending in
 * `mGlow[1]`; `combineGlow` (`:7812–7831`) binds `DEFERRED_DIFFUSE` = the
 * tonemapped image and `DEFERRED_EMISSIVE` = `mGlow[1]` and draws a screen
 * triangle through `gGlowCombineProgram`. The combine shader is
 * `class1/interface/glowcombineF.glsl` (38 lines, all lowercase — the
 * `class1/effects/glowCombineF.glsl` path 404s at cf58687) and is a pure
 * per-pixel addition: `frag_color = texture(diffuseRect, tc) +
 * texture(emissiveRect, tc)` — no strength, clamping or tonemapping.
 *
 * Extract (`class1/effects/glowExtractF.glsl`, 63 lines): `lum =
 * smoothstep(minLuminance, minLuminance + 1, dot(col.rgb, lumWeights))`,
 * `warmth` the same shape over the max weighted channel;
 * `frag_color.a = max(col.a, mix(lum, warmth, warmthAmount) *
 * maxExtractAlpha)`. The `minLuminance` uniform is HARDCODED to 9999
 * (`pipeline.cpp:7381`) — the `RenderGlowMinLuminance` setting (default
 * 9999, `settings.xml:9018`) is never read and is effectively inert — so
 * at the defaults lum and warmth are 0 and the extract alpha is just the
 * image alpha. The brightness auto-glow path never triggers at the
 * defaults; the glow that reaches the blur is the image alpha, which the
 * separate PASS_GLOW pass sets from the per-face TE glow (see below).
 * The noise/dither path binds `mTrueNoiseMap` — a PROCEDURAL 128×128
 * texture (`ll_frand()*2-1`, `GL_RGB16F`, `TFO_POINT`), created in
 * `createGLBuffers` — not an asset and not IMG_BLOOM1, so there is no
 * default UUID for it; it is on by default (`RenderGlowNoise` = 1).
 *
 * Object side: a face registers into PASS_GLOW (or PASS_GLTF_GLOW) when
 * `!is_alpha && sRenderGlow && te->getGlow() > 0.f`
 * (`llvovolume.cpp:6940–6950`, in `LLVolumeGeometryManager::genDrawInfo`;
 * `PASS_GLTF_GLOW` `:6944` when `gltf_mat`, `PASS_GLOW` `:6948`
 * otherwise) — glow does NOT need fullbright. The normal pass is
 * registered first in the same loop iteration, so a glowing opaque face
 * renders in BOTH passes and lit shading is preserved; `is_alpha` faces
 * get no glow pass. The TE glow becomes the alpha of the per-vertex
 * emissive attribute (`LLColor4U(0, 0, 0, glow)`, `llface.cpp:2133–2171`,
 * glow scaled 0–255), and `rebuildGeom` (`llvovolume.cpp:5917–5920`)
 * only sets an `emissive` flag — the `MAP_EMISSIVE` OR-ing into all
 * eight vertex masks happens at `:6127–6137`, to preserve batching. The
 * PBR opaque path does NOT consume TE glow: `pbropaqueV.glsl` has no
 * emissive vertex input and `pbropaqueF.glsl:103–104/:119–120` emissive
 * is material `emissiveColor * emissiveMap` only (alpha 0) — TE glow's
 * rendering path is the separate glow pass, not the PBR emissive output.
 * The `TYPE_EMISSIVE`-alpha → image-alpha formula is now pinned (session
 * 258 spec-capture, browser-task:a4cc2a35): legacy
 * `gDeferredEmissiveProgram` writes `a = diffuse texture alpha ×
 * vertex alpha` with an additive, alpha-only blend
 * (`lldrawpoolsimple.cpp:45–71`); PBR `gPBRGlowProgram` writes `frag
 * alpha = max-channel of emissiveColor × srgb(emissiveMap) × vertex
 * alpha` (`pbrglowF.glsl:57–61, :65–66`), drawn only for the
 * non-alpha-masked PBR pool (`lldrawpoolpbropaque.cpp:76–92`); alpha
 * faces are second-drawn into the alpha channel by the alpha pool
 * (`lldrawpoolalpha.cpp:832–846`). Tonemap passes alpha through and the
 * extract reads it (`glowExtractF.glsl:60–61`).
 *
 * Trunk mapping (Filament route DECIDED — the open design question is
 * closed): Filament 1.81's built-in bloom (`View.setBloomOptions`,
 * `Options.h:271–383` at v1.81.0), NOT a custom extract/blur/combine
 * chain. Mapping, all from the viewer defaults below:
 * - `RenderGlow` → `BloomOptions.enabled` (+ the post-processing gate —
 *   bloom only runs with post-processing on, so the view is
 *   post-processed iff glow is on, exactly like the viewer's `sRenderGlow`
 *   gate inside `generateGlow`).
 * - `RenderGlowStrength` 0.325 → `strength` (Filament range 0–1).
 * - `RenderGlowResolutionPow` 9 → `resolution` = `glowBufferResolution`
 *   = 512 (Filament: minor-axis resolution, silently clamped to
 *   `[2^levels, min(original, 4096)]`).
 * - `RenderGlowIterations` 2 → `levels` = kernel passes = 4 (Filament:
 *   "number of successive blurs", 3–12; the trunk clamps into that range).
 * - Combine is pure addition → `blendMode` ADD (Filament: "modulated by
 *   the strength parameter and added to the scene").
 * - `threshold` = true: Filament applies "a threshold at 1.0 on the source
 *   image" (`Options.h:251–253`). That is what makes the mapping work:
 *   the trunk's unlit materials add `uGlow` to the fragment colour
 *   (`prim.mat:54`, `c.rgb * light + c.rgb * uGlow`), so a glowing face
 *   exceeds 1.0 and the threshold picks it up — the analogue of the
 *   viewer's alpha-driven extract, which has no Filament counterpart.
 *   The mismatch is recorded honestly: Filament blooms ANY pixel over 1.0,
 *   not only glow faces, while the viewer blooms only the glow alpha
 *   (auto-glow inert at the defaults). Filament's sky (`sky.mat`), clouds
 *   (`clouds.mat`), and water (`water.mat`) emit calibrated linear
 *   scene-referred HDR radiance scaled by `getExposure()` without in-shader
 *   tone mapping (leaving `Env.toneMapSky` strictly for the separate GLES
 *   fallback path), so sunlit sky midtones stay below 1.0 while the sun
 *   disc, sunlit cloud rims, water specular glints, and glowing faces
 *   exceed 1.0 and bloom cleanly at baseline exposure.
 * - `RenderGlowWidth` 1.3 has NO Filament analogue — Filament's blur
 *   spread comes from `resolution` + `levels`, not a sample width; the
 *   viewer `delta = width / glow_res` (halved when `pow < 9`) is kept
 *   here for the record and for the mirror shells.
 * - `RenderGlowHDR` 0 → the viewer glow buffers are `GL_RGBA`; Filament
 *   bloom works on its own HDR buffer — no trunk action.
 * - The noise/dither path has no Filament analogue (no noise input on
 *   `BloomOptions`) and is dropped.
 * - Tone mapping: Filament world materials emit linear scene-referred HDR
 *   radiance and the view's full-screen `ColorGrading` stage applies the
 *   selected Phototools tone mapper (`ToneMapperCurve.NEUTRAL` / `Generic`
 *   by default, or `ACES`, `FILMIC`, `LINEAR`) and linear-to-sRGB/Display-P3
 *   OETF once per frame without double tone-mapping.
 * - `RenderGlowMinLuminance` is inert in the viewer (hardcoded 9999) and
 *   is carried here only as the default, so a future settings UI cannot
 *   "fix" it into doing something the viewer does not do.
 */

/** The viewer's `RenderGlow` default (`settings.xml:8970`, cf58687). */
const val GLOW_DEFAULT = true

/** The viewer's `RenderGlowIterations` default (`settings.xml:8981`). */
const val GLOW_ITERATIONS_DEFAULT = 2

/** The viewer's `RenderGlowLumWeights` default (`settings.xml:8992`). */
val GLOW_LUM_WEIGHTS_DEFAULT = Vec3(1f, 0f, 0f)

/** The viewer's `RenderGlowMaxExtractAlpha` default (`settings.xml:9007`). */
const val GLOW_MAX_EXTRACT_ALPHA_DEFAULT = 0.25f

/**
 * The viewer's `RenderGlowMinLuminance` default (`settings.xml:9018`).
 * INERT: `generateGlow` hardcodes 9999 (`pipeline.cpp:7381`) and never
 * reads the setting — carried as the default only (see the file KDoc).
 */
const val GLOW_MIN_LUMINANCE_DEFAULT = 9999f

/** The viewer's `RenderGlowResolutionPow` default (`settings.xml:9029`). */
const val GLOW_RESOLUTION_POW_DEFAULT = 9

/** The viewer's `RenderGlowHDR` default (`settings.xml:9040`). */
const val GLOW_HDR_DEFAULT = false

/** The viewer's `RenderGlowStrength` default (`settings.xml:9051`). */
const val GLOW_STRENGTH_DEFAULT = 0.325f

/** The viewer's `RenderGlowWarmthAmount` default (`settings.xml:9062`). */
const val GLOW_WARMTH_AMOUNT_DEFAULT = 0f

/** The viewer's `RenderGlowWarmthWeights` default (`settings.xml:9073`). */
val GLOW_WARMTH_WEIGHTS_DEFAULT = Vec3(1f, 0.5f, 0.7f)

/** The viewer's `RenderGlowWidth` default (`settings.xml:9088`). */
const val GLOW_WIDTH_DEFAULT = 1.3f

/** The viewer's `RenderGlowNoise` default (`settings.xml:9099`). */
const val GLOW_NOISE_DEFAULT = true

/** The twelve `RenderGlow*` settings, all at their viewer defaults. */
data class GlowSettings(
    val enabled: Boolean = GLOW_DEFAULT,
    val iterations: Int = GLOW_ITERATIONS_DEFAULT,
    val lumWeights: Vec3 = GLOW_LUM_WEIGHTS_DEFAULT,
    val maxExtractAlpha: Float = GLOW_MAX_EXTRACT_ALPHA_DEFAULT,
    val minLuminance: Float = GLOW_MIN_LUMINANCE_DEFAULT,
    val resolutionPow: Int = GLOW_RESOLUTION_POW_DEFAULT,
    val hdr: Boolean = GLOW_HDR_DEFAULT,
    val strength: Float = GLOW_STRENGTH_DEFAULT,
    val warmthAmount: Float = GLOW_WARMTH_AMOUNT_DEFAULT,
    val warmthWeights: Vec3 = GLOW_WARMTH_WEIGHTS_DEFAULT,
    val width: Float = GLOW_WIDTH_DEFAULT,
    val noise: Boolean = GLOW_NOISE_DEFAULT,
)

/**
 * The Filament-side bloom options for one sync. `levels` is the viewer
 * kernel pass count clamped into Filament's 3–12 range; `threshold` is
 * always true (see the file KDoc — the 1.0 threshold is the mechanism
 * that selects glowing faces); `blendAdditive` is always true (the
 * viewer's combine is a pure addition).
 */
data class GlowBloomOptions(
    val enabled: Boolean,
    val strength: Float,
    val resolution: Int,
    val levels: Int,
    val threshold: Boolean,
    val blendAdditive: Boolean,
)

/** Filament's `BloomOptions.levels` range (`Options.h:219–225`, v1.81.0). */
const val GLOW_FILAMENT_LEVELS_MIN = 3
const val GLOW_FILAMENT_LEVELS_MAX = 12

/**
 * The viewer's glow-buffer resolution (`createGLBuffers`, `pipeline.cpp`):
 * `glow_res = llmax(1, llmin(512, 1 << RenderGlowResolutionPow))`. NOTE:
 * `generateGlow` itself clamps to 1024 (`:7421–7422`) — the buffers are
 * allocated at the 512-clamped size, so the buffer clamp is the one the
 * trunk uses; the 1024 clamp only feeds the blur `delta` (see
 * [glowBlurDelta]).
 */
fun glowBufferResolution(resolutionPow: Int): Int = max(1, min(512, 1 shl resolutionPow.coerceIn(0, 30)))

/**
 * The viewer's blur kernel pass count (`generateGlow`, `pipeline.cpp:7424`):
 * `kernel = RenderGlowIterations * 2` — 4 passes at the default.
 */
fun glowBlurPassCount(iterations: Int): Int = iterations * 2

/**
 * The viewer's blur sample delta (`generateGlow`, `pipeline.cpp:7425–7431`):
 * `delta = RenderGlowWidth / glow_res`, halved when `glowResPow < 9`.
 * `glow_res` here uses the `generateGlow` clamp (1024), not the buffer
 * clamp (512) — at the default pow 9 both are 512, so the delta is
 * `1.3 / 512`.
 */
fun glowBlurDelta(width: Float, resolutionPow: Int): Float {
    val glowRes = max(1, min(1024, 1 shl resolutionPow.coerceIn(0, 30)))
    val delta = width / glowRes
    return if (resolutionPow < 9) delta * 0.5f else delta
}

/**
 * The extract's luminance term (`glowExtractF.glsl:48`): `lum =
 * smoothstep(minLuminance, minLuminance + 1, dot(col.rgb, lumWeights))`.
 * At the default `minLuminance` 9999 this is 0 for any real colour — the
 * auto-glow path never triggers (see the file KDoc).
 */
fun glowExtractLuminance(colour: Vec3, lumWeights: Vec3, minLuminance: Float): Float = smoothstep(minLuminance, minLuminance + 1f, colour.dot(lumWeights))

/**
 * The extract's warmth term (`glowExtractF.glsl:49`): `warmth =
 * smoothstep(minLuminance, minLuminance + 1, max(col.r * warmthWeights.r,
 * max(col.g * warmthWeights.g, col.b * warmthWeights.b)))`. Also 0 at
 * the default `minLuminance`.
 */
fun glowExtractWarmth(colour: Vec3, warmthWeights: Vec3, minLuminance: Float): Float = smoothstep(
    minLuminance,
    minLuminance + 1f,
    max(colour.x * warmthWeights.x, max(colour.y * warmthWeights.y, colour.z * warmthWeights.z)),
)

/**
 * The extract's output alpha (`glowExtractF.glsl:61`): `frag_color.a =
 * max(col.a, mix(lum, warmth, warmthAmount) * maxExtractAlpha)`. At the
 * defaults (`minLuminance` 9999 → lum = warmth = 0) this is just the
 * image alpha — the glow that reaches the blur is the PASS_GLOW alpha.
 */
fun glowExtractAlpha(
    imageAlpha: Float,
    luminance: Float,
    warmth: Float,
    maxExtractAlpha: Float,
    warmthAmount: Float,
): Float {
    val mixed = luminance + (warmth - luminance) * warmthAmount
    return max(imageAlpha, mixed * maxExtractAlpha)
}

/**
 * The app-side resolver: viewer `RenderGlow*` settings → the Filament
 * bloom options the view applies (see the file KDoc for the mapping and
 * its honest mismatch). Pure — the app decides whether the result is
 * worth re-applying.
 */
fun resolveGlowBloom(
    enabled: Boolean,
    settings: GlowSettings = GlowSettings(),
): GlowBloomOptions = GlowBloomOptions(
    enabled = enabled,
    strength = settings.strength.coerceIn(0f, 1f),
    resolution = glowBufferResolution(settings.resolutionPow),
    levels = glowBlurPassCount(settings.iterations)
        .coerceIn(GLOW_FILAMENT_LEVELS_MIN, GLOW_FILAMENT_LEVELS_MAX),
    threshold = true,
    blendAdditive = true,
)

/**
 * The PASS_GLOW / PASS_GLTF_GLOW registration rule (design §6, E-5
 * emissive-alpha + PASS_GLOW; session 258 spec-capture,
 * browser-task:a4cc2a35; pinned official viewer cf58687,
 * `llvovolume.cpp:6940–6950` in `genDrawInfo`): a face registers into
 * the glow pass when it is not an alpha face, glow rendering is on, and
 * its TE glow is positive. `isAlpha` is the viewer's `is_alpha` — the
 * face's pool type is `POOL_ALPHA` (`:6626`), extended for Blinn-Phong
 * transparency (`:6650–6652`) and set for glTF `ALPHA_MODE_BLEND`
 * (`:6663–6664`). A glTF MASK face is NOT `is_alpha`, so it registers
 * too — but whether that registration is ever drawn is UNVERIFIED (the
 * PBR pool draws glow only for the non-alpha-masked implementation,
 * `lldrawpoolpbropaque.cpp:83`; no other consumer was found), so the
 * trunk does not route a glowing mask through the lit path on this
 * rule alone (see [LitMaterial]).
 */
fun isGlowFace(isAlpha: Boolean, glowOn: Boolean, glow: Float): Boolean = !isAlpha && glowOn && glow > 0f

/**
 * The TE glow as the `TYPE_EMISSIVE` vertex-attribute alpha (design §6,
 * E-5; pinned `llface.cpp:2133–2171`, `rebuild_emissive`):
 * `glow = (U8)llclamp((S32)(tep->getGlow() * 255), 0, 255)` — the
 * `(S32)` cast truncates toward zero, so 0.5 encodes as 127, not 128.
 * The attribute's RGB is `(0, 0, 0)`; only the alpha carries glow.
 */
fun glowAlphaByte(glow: Float): Int = (glow * 255f).toInt().coerceIn(0, 255)

/**
 * The glow leg of `LLFace::canRenderAsMask` (design §6, E-5; pinned
 * `llface.cpp:1162`, glow test `:1192–1194`): "glowing masks are hard to
 * implement - don't mask". The full rule has two more conjuncts — face
 * alpha `== 1.0` and the texture being an alpha mask — which are
 * caller-side; this pins the glow leg only. A face that fails it is
 * routed to the alpha list instead (`llvovolume.cpp:5972–5994`).
 */
fun canRenderAsMask(glow: Float): Boolean = glow == 0f
