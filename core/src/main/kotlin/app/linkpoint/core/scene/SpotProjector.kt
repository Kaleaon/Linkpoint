package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * A resolved spot-light projector (design §6, E-3 projection texture /
 * focus / ambiance; session 244), the viewer's `setupSpotLight` +
 * `gDeferredSpotLightProgram` frustum in trunk form.
 *
 * The viewer builds a 4×4 projector matrix (`proj_mat`) from the prim's
 * rotation, scale and image-block FOV; the trunk keeps the same frustum as
 * an origin + orthonormal basis + tan(fov/2) + aspect, which is what the
 * material-side `postLighting` term needs per fragment. `projectToTc`
 * mirrors `clipProjectedLightVars` (`deferredUtil.glsl:254-285`) in world
 * space; the focus ramp, edge fade and radial falloff mirror
 * `getProjectedLightDiffuseColor` (:454-467), `getTexture2DLodDiffuse`
 * (:384-413) and `getTexture2DLodAmbient` (:355-380).
 *
 * `l_dist` for the focus ramp is `dot(pos − center, axis)` — the signed
 * distance along the beam from the LIGHT CENTER, not the projector origin
 * (`clipProjectedLightVars`: `l_dist = −dot(center − pos, proj_n)`).
 * The half-vector light direction, by contrast, uses the ORIGIN
 * (`spotLightF.glsl:245`: `lv = proj_origin − pos`). Distance attenuation
 * uses the center-based distance, as in `clipProjectedLightVars`.
 *
 * Texture V orientation is unconfirmed on screen (same caveat as the moon
 * texture, s214): `v` increases with +up in the rotated prim frame, which
 * matches the viewer's GL convention, but the fetch path has not been
 * proven against a real projected texture yet.
 */
data class SpotProjector(
    val localId: Long,
    val texture: UUID,
    /** Projector apex — the viewer's `setupSpotLight` origin. */
    val origin: Vec3,
    /** Unit beam direction (the rotated prim −Z, = the spec's direction). */
    val axis: Vec3,
    /** Unit right (the rotated prim +X). */
    val right: Vec3,
    /** Unit up (the rotated prim +Y). */
    val up: Vec3,
    /** tan(fov/2) after the Filament cone-range clamp. */
    val tanHalfFov: Float,
    /** scale.x / scale.y of the prim. */
    val aspect: Float,
    /** Distance origin → projector plane (= `dist` in `setupSpotLight`). */
    val near: Float,
    val far: Float,
    /** far − near, clamped ≥ 1e-3. */
    val range: Float,
    val focus: Float,
    val ambiance: Float,
    /** log2(texture width); 0 when the width is ≤ 1. */
    val projLod: Float,
    /** Linear colour × alpha (the viewer's `getLightLinearColor`). */
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Distance-attenuation falloff for `calcLegacyDistanceAttenuation` (stored × 0.5). */
    val falloff: Float,
    /** Influence size = radius × 1.5. */
    val size: Float,
    /** Light position (the prim position = the viewer's light center). */
    val center: Vec3,
)

/** Projected texture coordinates; `clipped` when the viewer would discard the fragment. */
data class ProjectedTc(val u: Float, val v: Float, val clipped: Boolean)

/** Half-angle cap just below π/2 so the float `tan(π/2)` sign-flip cannot make `dist` negative. */
private const val HALF_FOV_MAX_RAD = SPOT_CONE_MAX_RAD - 1e-3f

/** Scale components coerced to ≥ 1e-6 (aspect guard; a zero scale is degenerate in the viewer). */
private fun coercedScale(scale: Vec3) =
    Vec3(max(scale.x, 1e-6f), max(scale.y, 1e-6f), max(scale.z, 1e-6f))

/** fov/2 coerced into the Filament cone range (same clamp as [spotConeAngles]). */
private fun clampedHalfFov(fov: Float): Float =
    (fov / 2f).coerceIn(SPOT_CONE_MIN_RAD, HALF_FOV_MAX_RAD)

/**
 * Projector apex for a spot: the viewer's `setupSpotLight` origin.
 * `at_axis` = (0,0,−scaleZ/2) rotated by the prim rotation; `np` = position + `at_axis`;
 * `dist` = (scaleY/2)/tan(fov/2); `origin` = `np` − `at_axis`·`dist`.
 */
fun projectorOrigin(position: Vec3, rotation: Quat, scale: Vec3, fov: Float): Vec3 {
    val s = coercedScale(scale)
    val at = rotation.rotate(Vec3(0f, 0f, -s.z * 0.5f))
    val np = position + at
    val axis = at.normalized()
    val dist = (s.y * 0.5f) / tan(clampedHalfFov(fov))
    return np - axis * dist
}

/**
 * Projector range: `far − near` where `near = dist` and
 * `far = radius×1.5 + dist − scaleZ`, so `dist` cancels and the range is
 * `radius×1.5 − scaleZ`, clamped to ≥ 1e-3 (far ≤ near is degenerate in the viewer).
 */
fun projectorRange(radius: Float, scaleZ: Float): Float =
    max(radius * 1.5f - max(scaleZ, 1e-6f), 1e-3f)

/**
 * Project a world position into the projector's texture space, mirroring
 * `clipProjectedLightVars`: clipped when the center-based distance is ≥
 * `size` or the point lies before the near plane (`depth < near` — the
 * viewer's `projected_point.z < 0`). There is deliberately NO far clip:
 * the viewer never tests `z > 1`; the size clip bounds the region instead.
 * The cone test (`u`/`v` ∈ (0,1)) is separate — see [insideCone].
 */
fun projectToTc(projector: SpotProjector, worldPos: Vec3): ProjectedTc {
    val centerDist = (worldPos - projector.center).length()
    if (centerDist >= projector.size) return ProjectedTc(0.5f, 0.5f, true)
    val rel = worldPos - projector.origin
    val z = rel.dot(projector.axis)
    if (z < projector.near) return ProjectedTc(0.5f, 0.5f, true)
    val x = rel.dot(projector.right)
    val y = rel.dot(projector.up)
    val u = 0.5f + 0.5f * (x / (z * projector.tanHalfFov * projector.aspect))
    val v = 0.5f + 0.5f * (y / (z * projector.tanHalfFov))
    return ProjectedTc(u, v, false)
}

/** The shader cone test (`spotLightF.glsl:295-297`): `proj_tc.x/y ∈ (0,1)`, strict, plus not clipped. */
fun insideCone(tc: ProjectedTc): Boolean =
    !tc.clipped && tc.u > 0f && tc.u < 1f && tc.v > 0f && tc.v < 1f

/**
 * Focus ramp (`getProjectedLightDiffuseColor`, `deferredUtil.glsl:454-467`):
 * lod 0 while `lightDistance ≤ focus`, ramping linearly to `projLod` at
 * `focus + range`. `lightDistance` is the `l_dist` from `clipProjectedLightVars`.
 * A non-positive range is degenerate (the viewer divides by it); the limit
 * is 1 when past focus, 0 when not.
 */
fun focusLodFor(lightDistance: Float, focus: Float, range: Float, projLod: Float): Float {
    val diff = if (range <= 0f) {
        if (lightDistance > focus) 1f else 0f
    } else {
        ((lightDistance - focus) / range).coerceIn(0f, 1f)
    }
    return diff * projLod
}

/**
 * Diffuse edge fade (`getTexture2DLodDiffuse`, `deferredUtil.glsl:384-413`):
 * `ret *= clamp(d/edge, 0, 1)` with `dist = 0.5 − |tc−0.5|`,
 * `det = min(lod/(projLod·0.5), 1)`, `d = min(dist.x, dist.y)`,
 * `edge = 0.25·det`. lod 0 is the sharpest — no fade — so an edge of 0
 * returns 1.0 (the viewer's d/0 limit for d > 0); projLod ≤ 0 likewise.
 */
fun diffuseEdgeFade(u: Float, v: Float, lod: Float, projLod: Float): Float {
    if (projLod <= 0f) return 1f
    val det = min(lod / (projLod * 0.5f), 1f)
    val edge = 0.25f * det
    if (edge <= 0f) return 1f
    val dx = 0.5f - abs(u - 0.5f)
    val dy = 0.5f - abs(v - 0.5f)
    val d = min(dx, dy)
    return (d / edge).coerceIn(0f, 1f)
}

/**
 * Ambient radial falloff (`getTexture2DLodAmbient`, `deferredUtil.glsl:355-380`):
 * `ret *= min(clamp((0.25−d)/0.25, 0, 1), 1)` where `d = dot(tc−0.5, tc−0.5)`.
 */
fun ambientRadialFalloff(u: Float, v: Float): Float {
    val dx = u - 0.5f
    val dy = v - 0.5f
    val d = dx * dx + dy * dy
    return ((0.25f - d) / 0.25f).coerceIn(0f, 1f)
}

/** `PROJECTOR_LOD` = log2(texture width); 0 for widths ≤ 1 (no texture yet). */
fun projectorLod(textureWidth: Int): Float =
    if (textureWidth <= 1) 0f else log2(textureWidth.toFloat())

/**
 * Resolve a [FilamentLightSpec] + its [LightImageParams] into a projector.
 * Null when the light is not a spot, carries no projection texture, or the
 * texture has not been fetched yet (`textureWidth == null` — `projLod`
 * needs the fetched width, and the material pass can only bind a resident
 * texture anyway).
 */
fun resolveSpotProjector(
    spec: FilamentLightSpec,
    image: LightImageParams,
    rotation: Quat,
    scale: Vec3,
    textureWidth: Int?,
): SpotProjector? {
    if (!spec.isSpot) return null
    val texture = spec.projectionTexture ?: return null
    val width = textureWidth ?: return null
    val s = coercedScale(scale)
    val right = rotation.rotate(Vec3(1f, 0f, 0f)).normalized()
    val up = rotation.rotate(Vec3(0f, 1f, 0f)).normalized()
    val axis = rotation.rotate(Vec3(0f, 0f, -1f)).normalized()
    val tanHalf = tan(clampedHalfFov(image.fov))
    val dist = (s.y * 0.5f) / tanHalf
    val origin = projectorOrigin(spec.position, rotation, scale, image.fov)
    val size = spec.radius * 1.5f
    val near = dist
    val far = size + dist - s.z
    return SpotProjector(
        localId = spec.localId,
        texture = texture,
        origin = origin,
        axis = axis,
        right = right,
        up = up,
        tanHalfFov = tanHalf,
        aspect = s.x / s.y,
        near = near,
        far = far,
        range = max(far - near, 1e-3f),
        focus = image.focus,
        ambiance = image.ambiance,
        projLod = projectorLod(width),
        colorR = spec.colorR * spec.colorA,
        colorG = spec.colorG * spec.colorA,
        colorB = spec.colorB * spec.colorA,
        falloff = spec.lightFalloff,
        size = size,
        center = spec.position,
    )
}

/** One textured spot as a projector candidate, in selection (closest-first) order. */
data class ProjectorCandidate(
    val spec: FilamentLightSpec,
    val image: LightImageParams,
    val rotation: Quat,
    val scale: Vec3,
)

/**
 * The bound projector for the material-side `postLighting` term (design §6,
 * E-3 material pass; session 246): the FIRST candidate in selection order
 * whose projection texture is resident — `textureWidth` returns its fetched
 * width, or null while downloading / decoding / failed. A forward material
 * carries one projector, so only the nearest textured spot gets the
 * texture-modulated term; the others keep their Filament spot entities
 * (plain cone — a documented deviation, better than dark). Null when no
 * textured spot is resident yet.
 */
fun selectBoundProjector(
    candidates: List<ProjectorCandidate>,
    textureWidth: (UUID) -> Int?,
): SpotProjector? {
    for (c in candidates) {
        val texture = c.spec.projectionTexture ?: continue
        val width = textureWidth(texture) ?: continue
        return resolveSpotProjector(c.spec, c.image, c.rotation, c.scale, width)
    }
    return null
}
