package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.PI

/*
 * Filament-side mapping of the nearby punctual lights (design §6, E-3
 * renderer remainder; pinned official viewer cf58687 — spec-capture
 * browser-task:1d2f0ed8, 00:17–00:42 CST — and Filament 1.53.4
 * `LightManager` API, `tools/filament/v1.53.4/filament/include/filament/LightManager.h`).
 *
 * The trunk is a FORWARD renderer (Filament forward+ clustered shading),
 * so the viewer mapping is:
 * - Selection: `selectNearbyLights` in deferred mode, `farClip` = [LIGHT_FAR_CLIP]
 *   (`RenderFarClip`; featuretable high 256 / Scenegate 256), capped at
 *   [MAX_SYNCED_LIGHTS] = `RenderLocalLightCount` default 256, closest first.
 *   The viewer's 16-per-pass uniform-array batching (`LL_DEFERRED_MULTI_LIGHT_COUNT`,
 *   `renderDeferredLighting` :8833-8867) is a deferred-G-buffer artefact with
 *   no forward analogue — Filament clusters all scene lights, so the trunk's
 *   batching IS the selection + cap.
 * - Position: the drawable agent position, NO offset (`renderDeferredLighting`
 *   :8718-8719/:8807/:8881; `getPositionAgent` `lldrawable.cpp:1710-1730`).
 * - Spot direction: the prim −Z after the render rotation (`setupHWLights`
 *   `pipeline.cpp:5940-5944`, comment "this matches deferred rendering's
 *   object light direction"; `setupSpotLight` :9136-9144).
 * - Spot cone: outer = `fov/2` (vertical half-angle; the viewer's cone is the
 *   projection frustum — `fov` shapes the projection matrix on the C++ side,
 *   `setupSpotLight` :9130-9194, and the shader only tests `proj_tc.x/y ∈ (0,1)`,
 *   `spotLightF` :162-163). Inner = outer: a hard edge, matching the viewer's
 *   binary cone test; the projection texture's soft edge is lost until the
 *   projector pass lands. Rectangular projector (aspect = prim width/height) →
 *   circular Filament cone is a documented deviation (vertical angle kept).
 *   `mCutoff` stays unused, as in the viewer (no deferred caller).
 * - Intensity: the viewer bakes intensity into RGB (`getLightLinearColor()` =
 *   linear RGB × alpha, `llvovolume.cpp:3286-3297`) and multiplies by ×3.25 in
 *   the deferred PBR shaders (`pointLightF` :109, `spotLightF` :176/:183,
 *   `multiPointLightF` :118). Filament splits colour and intensity, so the
 *   trunk passes linear RGB as colour and the calibrated candela as
 *   `intensityCandela` (see [filamentIntensityCandela]).
 * - Projection texture / focus / ambiance: applied by the MATERIAL-side
 *   `postLighting` term (design §6, E-3 material pass; session 246), not by
 *   the entity — Filament 1.53.4 `LightManager` has no light-cookie /
 *   projection-texture API. The single bound projector (the nearest textured
 *   spot with a resident texture, resolved by `selectBoundProjector`) is
 *   bound into every lit material instance by `Materials.reproject`, and
 *   `WorldRenderer.syncLights` suppresses that light's Filament entity so
 *   the texture-modulated term is the light, not an addition to it. Other
 *   textured spots keep their entities and render as plain cones. The term
 *   is diffuse + ambiance only (no specular lobe yet); the shadow factor is
 *   1.0 (the bound projector is excluded from the spot shadow slots).
 * - Fade: modelled in `LightFade.kt` (`NearbyLightFader`, session 240 —
 *   the iOS port, verbatim). The capture's split matters: the trunk is
 *   forward, so fade scales entity intensity per frame (the forward-path
 *   behaviour, `setupHWLights` :5877-5895) — it does NOT gate membership
 *   the way the deferred path does. `WorldRenderer.syncLights` ticks the
 *   fader every frame and multiplies `intensityCandela` by the frame
 *   visibility.
 */

/** Far clip for the deferred-mode nearby selection (`RenderFarClip`). */
const val LIGHT_FAR_CLIP = 256f

/** Synced-entity cap = `RenderLocalLightCount` default (viewer) — the trunk's batching. */
const val MAX_SYNCED_LIGHTS = LOCAL_LIGHT_COUNT_DEFAULT

/** Filament's silent minimum spot-cone half-angle, 0.5° (`LightManager.h`). */
const val SPOT_CONE_MIN_RAD = 0.00873f

/** Filament's maximum spot-cone half-angle, π/2 (`LightManager.h`). */
const val SPOT_CONE_MAX_RAD = PI.toFloat() / 2f

/**
 * Candela calibration: `filamentIntensityCandela` is chosen so the Filament
 * radiance equals the viewer's PBR radiance at half the influence size
 * (`lightDist = size/2`, `size = radius × 1.5`):
 * viewer = 3.25 × `legacyDistanceAttenuation(0.5, falloff×0.5)` × colour × alpha;
 * Filament = candela / d² × (1 − (d/falloff)⁴)² with d = size/2, falloff = size,
 * so the window is (1 − 0.5⁴)² = 0.87890625 and d² = (0.75×radius)² = 0.5625×radius²;
 * 0.5625 / 0.87890625 = 0.64 exactly. The two reference points (half-size and
 * full radius) agree within ~7%, so the constant is robust; the SHAPES differ
 * (Filament inverse-square + quartic window vs the viewer's legacy ramp), so
 * brightness diverges near the light (Filament hotter as d→0) and at the edge —
 * documented deviation, not a bug.
 */
const val FILAMENT_INTENSITY_CALIBRATION = 0.64f

/** One light as a Filament light entity (world space, linear colour). */
data class FilamentLightSpec(
    val localId: Long,
    val isSpot: Boolean,
    val position: Vec3,
    /** Spot direction (unit, world space); null for point lights. */
    val direction: Vec3?,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Colour alpha = intensity (viewer: no separate intensity field); the projector's linear colour is colorRGB × colorA. */
    val colorA: Float = 1f,
    /** Luminous intensity in candela (Filament `intensityCandela`). */
    val intensityCandela: Float,
    /** Falloff distance = the viewer's discard radius (`radius × 1.5`). */
    val falloff: Float,
    /** Viewer distance-attenuation falloff = stored `LightParams.falloff` × 0.5 (the deferred shader uniform); distinct from [falloff], which is Filament's falloff distance. */
    val lightFalloff: Float = 0f,
    /** Light radius (the `LightParams` radius; the spot-shadow priority uses it). */
    val radius: Float,
    /** Spot cone half-angles in radians; equal (hard edge) for spots, 0 for points. */
    val spotInner: Float,
    val spotOuter: Float,
    /** Projection texture id for the future projector pass; null when none. */
    val projectionTexture: UUID?,
)

/**
 * Luminous intensity in candela for a [LightParams], calibrated to the viewer
 * at half the influence size (see [FILAMENT_INTENSITY_CALIBRATION]).
 * Colour is NOT included — Filament takes it separately via `.color()`.
 */
fun filamentIntensityCandela(params: LightParams): Float {
    val viewerAtHalf = 3.25f *
        legacyDistanceAttenuation(0.5f, params.falloff * DEFERRED_LIGHT_FALLOFF)
    return viewerAtHalf * FILAMENT_INTENSITY_CALIBRATION *
        params.radius * params.radius * params.intensity
}

/**
 * Spot cone half-angles from a [LightImageParams]: outer = `fov/2` (vertical
 * half-angle; default `fov` π/2 → 45°), inner = outer (hard edge — the
 * viewer's cone test is binary). Both clamped to Filament's documented range
 * [SPOT_CONE_MIN_RAD]..[SPOT_CONE_MAX_RAD]. Null image → the ctor default
 * `fov` π/2 (defensive; a real spot always carries an image block).
 */
fun spotConeAngles(image: LightImageParams?): Pair<Float, Float> {
    val fov = image?.fov ?: (PI.toFloat() / 2f)
    val outer = (fov / 2f).coerceIn(SPOT_CONE_MIN_RAD, SPOT_CONE_MAX_RAD)
    return outer to outer
}

/**
 * Map the (already closest-first) nearby lights to Filament entity specs.
 * Applies the [MAX_SYNCED_LIGHTS] cap first — the viewer caps `mNearbyLights` at
 * `RenderLocalLightCount` before the per-light render skips — then drops the
 * lights the viewer skips at render time: radius ≤ 0 (`renderDeferredLighting`
 * :8731 skips `s ≤ 0.001`) and effective linear colour × intensity < 0.001
 * (the intensity gate, `calc_light_dist`, plus the colour~0 skip, :8726).
 */
fun resolveFilamentLights(nearby: List<NearbyLight>): List<FilamentLightSpec> {
    val out = ArrayList<FilamentLightSpec>(minOf(nearby.size, MAX_SYNCED_LIGHTS))
    resolveFilamentLightsInto(nearby, out)
    return out
}

/**
 * Scratch-buffer variant of [resolveFilamentLights] that clears and populates [out] in place
 * without allocating intermediate lists.
 */
fun resolveFilamentLightsInto(nearby: List<NearbyLight>, out: MutableList<FilamentLightSpec>) {
    out.clear()
    val limit = minOf(nearby.size, MAX_SYNCED_LIGHTS)
    for (i in 0 until limit) {
        val n = nearby[i]
        val p = n.params
        if (p.radius <= 0f) continue
        val eff = maxOf(p.colorR, p.colorG, p.colorB) * p.intensity
        if (eff < LIGHT_MIN_INTENSITY) continue
        val spot = n.lightImage?.isSpotlight == true
        val (inner, outer) = if (spot) spotConeAngles(n.lightImage) else 0f to 0f
        out += FilamentLightSpec(
            localId = n.localId,
            isSpot = spot,
            position = n.position,
            direction = if (spot) n.rotation.rotate(Vec3(0f, 0f, -1f)).normalized() else null,
            colorR = p.colorR,
            colorG = p.colorG,
            colorB = p.colorB,
            colorA = p.intensity,
            intensityCandela = filamentIntensityCandela(p),
            falloff = lightSize(p.radius, deferred = true),
            lightFalloff = p.falloff * DEFERRED_LIGHT_FALLOFF,
            radius = p.radius,
            spotInner = inner,
            spotOuter = outer,
            projectionTexture = if (spot) n.lightImage.texture else null,
        )
    }
}
