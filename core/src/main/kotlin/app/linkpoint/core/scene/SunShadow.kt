package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * Sun shadow-map splits (design §6, E-7 sun shadows; pinned official viewer
 * cf58687 — spec-capture browser-task:2ddade9a, 11:20–12:36 CST, + the
 * session's own raw read of `settings.xml` at the same commit, 12:37 CST).
 *
 * The viewer renders 4 sun shadow maps from `LLPipeline::generateSunShadow`
 * (`pipeline.cpp:9913–10697`); guard `:9915` returns unless deferred AND
 * `RenderShadowDetail > 0`. The split distances are computed inline
 * (`:10102–10134`, no helper): a per-split power law whose exponent varies
 * with the light direction relative to the camera axes — NOT a uniform/log
 * blend. The trunk ports the formula exactly; Filament takes the same
 * splits as fractions of the camera near→far range
 * (`LightManager.ShadowOptions.cascadeSplitPositions`, 1.81
 * `LightManager.h:276`, defaults `{0.125, 0.25, 0.50}`), so
 * [resolveSunShadowSplits] returns both the viewer's absolute clip planes
 * and the fractions Filament consumes.
 *
 * Filament 1.81 exposes `setShadowOptions` on the Java API (and
 * `LightManager.h:276` keeps the `{0.125, 0.25, 0.50}` cascade defaults),
 * so the app applies the options in place on the light instance — the
 * entity rebuild the 1.53.4 chunk needed (no Java `setShadowOptions`
 * there) is gone; see [SUN_SPLIT_APPLY_EPSILON].
 *
 * The viewer's near/far inputs come from the visible-extents AABB
 * (`-max.mV[2]` / `-min.mV[2]*2`, `:10102–10108`); the trunk has no
 * visible-point-cloud query, so the app passes the camera planes instead
 * (near `0.1`, far `LIGHT_FAR_CLIP 256f`) — a deliberate simplification,
 * recorded in the design. The clamps are the viewer's and are applied here.
 *
 * The moon needs no separate map: the viewer switches by direction only
 * (`caster_dir = sunUp ? mSunDir : mMoonDir`, `:10023`), and the trunk's
 * sun entity already follows `Lighting.lightDir` (sun/moon/black, E-1) —
 * the same Filament CSM serves the moon at night.
 *
 * Bias is deliberately NOT ported: the viewer's `RenderShadowBias −0.002` /
 * `RenderShadowOffset 0.01` are in the viewer's shadow-map units and do not
 * map onto Filament's world-unit `constantBias` / unitless `normalBias`
 * (`ShadowOptions`, `LightManager.h:238–502`); the trunk starts on the
 * Filament defaults and tunes on-device (see the design).
 */

/** The viewer allocates exactly 4 sun shadow maps (`pipeline.cpp:981–990`). */
const val SUN_CASCADES = 4

/** Sun shadows turn on at `RenderShadowDetail` ≥ 1 (viewer `> 0`). */
const val SUN_SHADOW_DETAIL_MIN = 1

/** The viewer's `RenderShadowSplits` default (`settings.xml`, cf58687). */
const val SHADOW_SPLITS_DEFAULT = 3

/** The viewer's `RenderShadowResolutionScale` default (`settings.xml`). */
const val SHADOW_RESOLUTION_SCALE_DEFAULT = 1.0f

/**
 * The viewer's `RenderShadowSplitExponent` default (`settings.xml`):
 * x = perspective, y = ortho, z = transition rate. With x == y the
 * direction term is inert and every split exponent is `sxp = 3.0`.
 */
val SHADOW_SPLIT_EXPONENT_DEFAULT = Vec3(3f, 3f, 2f)

/** First-split transition padding (`pipeline.cpp:10135`, `mV[0] *= 1.25f`). */
const val SUN_FIRST_SPLIT_PADDING = 1.25f

/**
 * The viewer's clip-plane result plus the Filament fractions: [clipPlanes]
 * are the 4 absolute far distances (`mSunClipPlanes`, `pipeline.cpp:10102–
 * 10137`, first plane already padded ×1.25); [fractions] are the first
 * three planes as fractions of (`near`..`far`) for
 * `ShadowOptions.cascadeSplitPositions`; [near]/[far] are the clamped
 * inputs the fractions were computed against.
 */
data class SunSplits(
    val clipPlanes: FloatArray,
    val fractions: FloatArray,
    val near: Float,
    val far: Float,
)

/**
 * The viewer's split formula (`pipeline.cpp:10102–10134`) verbatim, with the
 * trunk's camera planes as the near/far inputs (see the file KDoc):
 * `near = clamp(nearClip, 0.01, 4.0)`, `far = min(clamp(farClip, 16, 512),
 * cameraFar)`, `range = far − near`; `da = 1 − max(|lightDir·up|,
 * |lightDir·leftAxis|)` raised to `splitExponent.z`; `sxp =
 * splitExponent.y + (splitExponent.x − splitExponent.y) * da`; plane i is
 * `near + range * ((i+1)/4)^sxp`, and plane 0 is then padded ×1.25.
 * [lightDir] is the direction the light travels (the negative of the
 * "direction towards the light" the trunk stores in `Lighting.lightDir`).
 * `da` is coerced to [0, 1]: unit inputs already keep it there, the coerce
 * only guards a non-unit direction against a NaN `pow`.
 */
fun resolveSunShadowSplits(
    nearClip: Float,
    farClip: Float,
    cameraFar: Float,
    splitExponent: Vec3,
    lightDir: Vec3,
    up: Vec3,
    leftAxis: Vec3,
): SunSplits {
    val near = nearClip.coerceIn(0.01f, 4.0f)
    val far = min(farClip.coerceIn(16.0f, 512.0f), cameraFar)
    val range = far - near
    val da = (1f - max(abs(lightDir.dot(up)), abs(lightDir.dot(leftAxis)))).coerceIn(0f, 1f)
    val sxp = splitExponent.y + (splitExponent.x - splitExponent.y) * da.pow(splitExponent.z)
    val planes = FloatArray(SUN_CASCADES) { i ->
        val x = ((i + 1) / SUN_CASCADES.toFloat()).pow(sxp)
        near + range * x
    }
    planes[0] *= SUN_FIRST_SPLIT_PADDING
    val fractions = FloatArray(SUN_CASCADES - 1) { i -> (planes[i] - near) / range }
    return SunSplits(planes, fractions, near, far)
}

/**
 * The viewer's shadow-map size (`pipeline.cpp:969–979`):
 * `BlurHappySize(x, scale) = U32(x * scale + 16.0f) & ~0xF` — "must be even
 * to avoid a stripe in the horizontal shadow blur". [x] is the render-target
 * dimension, [scale] is `RenderShadowResolutionScale` (1.0 at default).
 */
fun blurHappySize(x: Int, scale: Float): Int = ((x * scale + 16f).toInt() and -16)

/** Sun shadows run iff `RenderShadowDetail` ≥ 1 (guard, `pipeline.cpp:9915`). */
fun sunShadowsEnabled(shadowDetail: Int): Boolean = shadowDetail >= SUN_SHADOW_DETAIL_MIN

/**
 * How many of the 4 splits the viewer renders for a `RenderShadowSplits`
 * value: split `j` is skipped when `j > shadowSplits`
 * (`pipeline.cpp:10196–10197`), so the count is `shadowSplits + 1` clamped
 * to [1, 4] — at the default 3 all four render. The trunk always renders
 * 4 Filament cascades (the cap is not surfaced in the UI); this is kept
 * for the record and for the mirror shells.
 */
fun sunSplitCount(shadowSplits: Int): Int = (shadowSplits + 1).coerceIn(1, SUN_CASCADES)

/** Lower clamp for directional sun shadow far distance (`pipeline.cpp:10102–10108`). */
const val SUN_SHADOW_FAR_MIN = 16.0f

/** Upper clamp for directional sun shadow far distance (`pipeline.cpp:10102–10108`). */
const val SUN_SHADOW_FAR_MAX = 512.0f

/** Default active shadow-caster horizon (avatars, prims, and terrain chunks stop casting at 96m). */
const val SUN_SHADOW_CASTER_DISTANCE_DEFAULT = 96.0f

/**
 * Hysteresis threshold (meters) for re-applying `LightManager.ShadowOptions` when effective
 * sun `shadowFar` changes so small draw-distance fluctuations do not churn Filament shadow maps.
 */
const val SUN_SHADOW_FAR_APPLY_EPSILON = 1.0f

/**
 * Resolve the effective Filament directional sun `shadowFar` distance from [drawDistanceMeters],
 * the active [casterCeilingMeters] (`96m`), and [cameraFar].
 *
 * Clamping to `min(drawDistanceMeters, casterCeilingMeters)` (bounded to `[16f, 512f]` and
 * `cameraFar`) keeps every active CSM cascade inside the distance range that contains shadow
 * casters instead of wasting the outermost cascade on empty space.
 */
fun resolveSunShadowFar(
    drawDistanceMeters: Float,
    casterCeilingMeters: Float = SUN_SHADOW_CASTER_DISTANCE_DEFAULT,
    cameraFar: Float = SUN_SHADOW_FAR_MAX,
): Float {
    val safeCaster = if (casterCeilingMeters.isFinite()) casterCeilingMeters else SUN_SHADOW_CASTER_DISTANCE_DEFAULT
    val safeDraw = if (drawDistanceMeters.isFinite()) drawDistanceMeters else safeCaster
    val safeCameraFar = if (cameraFar.isFinite()) cameraFar else SUN_SHADOW_FAR_MAX
    val ceiling = min(safeDraw, safeCaster).coerceIn(SUN_SHADOW_FAR_MIN, SUN_SHADOW_FAR_MAX)
    return min(ceiling, safeCameraFar.coerceAtLeast(SUN_SHADOW_FAR_MIN))
}

/**
 * Return `true` when [nextShadowFar] differs from [appliedShadowFar] by more than [epsilon]
 * (or when no `shadowFar` has been applied yet).
 */
fun shouldUpdateSunShadowFar(
    appliedShadowFar: Float,
    nextShadowFar: Float,
    epsilon: Float = SUN_SHADOW_FAR_APPLY_EPSILON,
): Boolean = !appliedShadowFar.isFinite() || abs(appliedShadowFar - nextShadowFar) > epsilon

/**
 * Apply hysteresis for the sun shadow options (a trunk tuning choice, not
 * a viewer value): the viewer recomputes its splits every frame because its
 * 4 maps are separate targets, but the trunk applies its Filament options
 * in place (Java `setShadowOptions`, 1.81), so every option change touches
 * the shadow maps. Fractions move continuously as the camera orbits, so
 * the app re-applies only when a fraction moved by more than this — small
 * enough that the cascade boundaries stay viewer-faithful, large enough
 * that orbiting does not churn the maps.
 */
const val SUN_SPLIT_APPLY_EPSILON = 0.02f

/**
 * The Filament-side sun shadow options for one sync: the square shadow-map
 * size and the 4-cascade split fractions. The viewer's sun maps are
 * rectangular (`BlurHappySize(resX) × BlurHappySize(resY)`); Filament
 * takes one square `mapSize`, so the trunk uses the larger of the two
 * (a deliberate mapping decision — the wider dimension keeps its
 * resolution, the narrower is oversampled).
 */
data class SunShadowOptions(val mapSize: Int, val splitFractions: FloatArray)

/**
 * The app-side resolver: the viewer split fractions for the current camera
 * basis and light direction, plus the map size for the current viewport.
 * [nearClip]/[farClip] are the trunk's camera-plane stand-ins for the
 * viewer's visible-AABB inputs (see the file KDoc); [cameraFar] is the
 * camera far plane. Pure — the app decides whether the result is worth
 * re-applying (see [SUN_SPLIT_APPLY_EPSILON]).
 */
fun resolveSunShadowOptions(
    viewportWidth: Int,
    viewportHeight: Int,
    nearClip: Float,
    farClip: Float,
    cameraFar: Float,
    splitExponent: Vec3,
    lightDir: Vec3,
    up: Vec3,
    leftAxis: Vec3,
    resolutionScale: Float = SHADOW_RESOLUTION_SCALE_DEFAULT,
): SunShadowOptions {
    val splits = resolveSunShadowSplits(nearClip, farClip, cameraFar, splitExponent, lightDir, up, leftAxis)
    val mapSize = max(
        blurHappySize(viewportWidth, resolutionScale),
        blurHappySize(viewportHeight, resolutionScale),
    )
    return SunShadowOptions(mapSize, splits.fractions)
}
