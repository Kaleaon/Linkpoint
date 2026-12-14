package app.linkpoint.core.scene

/**
 * Spot shadow-map assignment (design §6, E-3 spot shadows; pinned official
 * viewer cf58687 — spec-capture browser-task:f45bf288, 02:42–03:16 CST).
 *
 * The viewer allocates exactly 2 spot shadow maps when `RenderShadowDetail`
 * > 1 (`allocateShadowBuffer`, `pipeline.cpp:1004–1010`) and picks the 2
 * winners by projected screen pixel area: `LLVOVolume::updateSpotLightPriority`
 * (`llvovolume.cpp:3334–3352`) scores `mSpotLightPriority =
 * gPipeline.calcPixelArea(pos, LLVector3(r,r,r), *camera)`, evaluated at a
 * doubly-offset point (`llvovolume.cpp:3342–3350`, raw-read follow-up
 * browser-task:f45bf288): `pos = light position + (spot direction × r) −
 * (camera at-axis × r)` — first pushed forward along the beam by the radius
 * (`:3345–3347`), then pulled back along the camera's forward axis by the
 * same radius (`:3349–3350`). `getSpotLightPriority` is :3329–3331; the
 * update early-returns during cube snapshots (:3336–3339).
 *
 * The trunk is FORWARD and the viewer has NO forward-path spot shadows
 * (`generateSunShadow` returns if `!sRenderDeferred`, `pipeline.cpp:9915`),
 * so this is a deliberate forward analogue, not viewer parity: Filament's
 * native shadow-casting spot lights (`LightManager.Builder.castShadows`)
 * stand in for the viewer's 2 deferred spot maps. The selection rule is
 * ported exactly; the sampling (5-tap `pcfSpotShadow`, `shadowUtil.glsl:73–95`)
 * and the `PROJECTOR_SHADOW_FADE` cross-fade have no Filament analogue —
 * Filament does its own PCF, and a slot change snaps (see below).
 */

/** The viewer allocates exactly 2 spot shadow maps (`pipeline.cpp:1004–1010`). */
const val MAX_SPOT_SHADOWS = 2

/** Spot shadows turn on at `RenderShadowDetail` ≥ 2 (viewer `> 1` ≡ `≥ 2`). */
const val SPOT_SHADOW_DETAIL_MIN = 2

/** The viewer's `RenderShadowDetail` default (`settings.xml:9461`). */
const val SHADOW_DETAIL_DEFAULT = 2

/**
 * Projected-area priority of one spot spec as seen from [camera] looking
 * along [cameraAt] (the camera's forward axis, unit length): the
 * `calcPixelArea` score with the constant screen factor divided out, so
 * ranking by this value is ranking by pixel area for a fixed frame.
 *
 * The evaluation point is the viewer's doubly-offset point
 * (`llvovolume.cpp:3342–3350`): `position + direction × radius −
 * cameraAt × radius` — forward along the beam, back along the camera axis.
 * `distance` is clamped to [MIN_SHADOW_DISTANCE] so a camera sitting on the
 * evaluation point scores finite instead of infinite.
 */
const val MIN_SHADOW_DISTANCE = 0.001f

fun spotShadowPriority(spec: FilamentLightSpec, camera: Vec3, cameraAt: Vec3): Float {
    if (!spec.isSpot || spec.radius <= 0f) return 0f
    val eval = spec.position + (spec.direction ?: Vec3(0f, 0f, -1f)) * spec.radius - cameraAt * spec.radius
    val distance = (eval - camera).length().coerceAtLeast(MIN_SHADOW_DISTANCE)
    val r = spec.radius / distance
    return r * r
}

/**
 * The localIds of the spot lights that cast shadows this frame: spots only,
 * the [MAX_SPOT_SHADOWS] highest priorities, gated on [shadowDetail] ≥
 * [SPOT_SHADOW_DETAIL_MIN]. Ties keep input order (Kotlin's sort is stable,
 * matching the viewer's insertion sort in `setupSpotLight`). Empty when the
 * gate is off — level 0/1 in the trunk behaves like the viewer with spot
 * maps unallocated (the sun maps the level-1 half would buy are a later gap:
 * the trunk sun stays `castShadows(false)`).
 *
 * Point lights never win: the viewer's 2 maps are spot maps only
 * (`mShadowSpotLight[2]`), and a point light has no projection frustum to
 * shadow-map.
 */
fun selectSpotShadowLights(
    specs: List<FilamentLightSpec>,
    camera: Vec3,
    cameraAt: Vec3,
    shadowDetail: Int,
): Set<Long> {
    if (shadowDetail < SPOT_SHADOW_DETAIL_MIN) return emptySet()
    return specs.asSequence()
        .filter { it.isSpot }
        .sortedByDescending { spotShadowPriority(it, camera, cameraAt) }
        .take(MAX_SPOT_SHADOWS)
        .map { it.localId }
        .toSet()
}
