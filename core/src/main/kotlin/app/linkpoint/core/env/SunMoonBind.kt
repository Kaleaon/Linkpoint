package app.linkpoint.core.env

import java.util.UUID
import kotlin.math.sqrt

/**
 * Which sun/moon disc textures the sky shader samples this sync (design §6,
 * sun/moon discs — W-2, fetch + bind, session 214).
 *
 * The viewer (`LLDrawPoolWLSky::renderHeavenlyBodies()`,
 * `lldrawpoolwlsky.cpp:354-468`, pinned cf58687) draws the sun and moon as
 * textured quads. The trunk samples the same textures on the sky dome
 * instead — the tangent-plane UV math below IS the viewer's quad math
 * (`llvosky.cpp:1100-1142`), so the sampled pixels are the quad's pixels
 * (design §6, trunk note). The C++ branches mirrored here:
 *
 * - Sun (`:365-417`): drawn only when the sun face's draw flag is set, which
 *   `LLVOSky::updateGeometry()` (`llvosky.cpp:1069-1074`) ANDs with
 *   `getIsSunUp()` (`sunDir.z >= 0`). Cross-fade WORKS: one texture only, or
 *   `tex_a == tex_b`, → `blend_factor = 0`; else `tex_a` to `DIFFUSE_MAP`,
 *   `tex_b` to `ALTERNATE_DIFFUSE_MAP`, `blend_factor` from the environment.
 *   The tex_b-only branch (`:391-396`) binds the next texture when the
 *   current id is null — the trunk mirrors it (current id null, next ready
 *   → next to both slots, blend 0). The shader outputs the texture as-is
 *   (`sunDiscF.glsl:40-42`, `c = mix(texA, texB, blend_factor)`), no
 *   brightness multiplier, no horizon fade (`sun_fade` is computed in
 *   `sunDiscV.glsl:45` but its application is commented out).
 * - Moon (`:419-466`): drawn only when `getMoon().getDraw()` (ANDed with
 *   `getIsMoonUp()` in `updateGeometry()`) AND a `DIFFUSE_MAP` texture AND
 *   a non-null moon shader. Cross-fade does NOT happen — the blend lines
 *   (`:436`, `:441`, `:446`, `:456`) are all commented out; only the
 *   current texture is ever bound. The shader does `c.rgb *= moon_brightness`
 *   and `c.a *= fade` with `fade = clamp(moon_dir.z² * 4, 0, 1)` when
 *   `moon_dir.z > 0` (`moonF.glsl:40-54`), and discards when `c.a <= 2/255`
 *   (`:48`) — the trunk omits the discard (a discard in the dome shader
 *   would punch a hole in the sky; the alpha-weighted add makes the
 *   threshold moot — design §6).
 *
 * The trunk can never carry a null moon id — `normalizeSky` maps a
 * nil/garbage id to the viewer default (`DEFAULT_MOON_ID`) — but the sun id
 * CAN be null (the viewer default sun texture IS null), so the sun has an
 * explicit null branch. A current texture that has not landed yet keeps the
 * disc off (absent-until-fetch, the same rule as clouds/stars/water);
 * a failed map retries on the next sync, no back-off built.
 */
data class SunMoonBind(
    /** Bind the sun texture(s) and draw the sun disc; false skips the sun term. */
    val bindSun: Boolean,
    /** Id to bind to `uSunTexture` (null when [bindSun] is false). */
    val sunCurrentId: UUID?,
    /** Id to bind to `uSunTextureNext` (null when [bindSun] is false). */
    val sunNextId: UUID?,
    /** Blend factor for the shader's `mix` — the day-cycle bracket t, 0 when a single texture is bound. */
    val sunBlend: Double,
    /** Bind the moon texture and draw the moon disc; false skips the moon term. */
    val bindMoon: Boolean,
    /** Id to bind to `uMoonTexture` (null when [bindMoon] is false). */
    val moonCurrentId: UUID?,
)

/** Tangent of the sun disc's angular half-size at scale 1, overhead: `HEAVENLY_BODY_FACTOR (0.1) * SUN_DISK_RADIUS (0.5)`. */
const val SUN_DISK_HALF_TAN = 0.05

/** Tangent of the moon disc's angular half-size at scale 1, overhead: `0.1 * MOON_DISK_RADIUS (0.45)`. */
const val MOON_DISK_HALF_TAN = 0.045

/**
 * Horizon enlargement of a heavenly-body disc (`llvosky.cpp:1129-1132`):
 * `[horizontal, vertical]` — up to 1.3× wide / 1.2× tall at the horizon,
 * 1.0 at the zenith — from the body's height [bodyDirZ] (its z component).
 */
fun discEnlargement(bodyDirZ: Double): DoubleArray {
    val f = 1.0 - bodyDirZ
    return doubleArrayOf(1.0 + f * 0.3, 1.0 + f * 0.2)
}

/**
 * UV of the disc texture for a sky-dome direction [dir], given the body's
 * direction [bodyDir] and the tangent half-sizes [halfTanX]/[halfTanY]
 * (`0.05 * sunScale * enlargement` for the sun, `0.045 * moonScale * …`
 * for the moon). The tangent-plane projection of the viewer's quad
 * (`llvosky.cpp:1100-1142`): the ray along [dir] meets the quad plane at
 * `dir / cos(angle)`, so the tangent offset is `(dir − bodyDir·cos) / cos`
 * — `right = bodyDir × z`, `up = right × bodyDir`,
 * `uv = 0.5 + tangentOffset / (2 * halfTan)` — u = 0 at −right, v = 1 at
 * +up, matching the viewer's corner/UV table. Zenith fallback mirrors the
 * viewer's `to_dir · z > 0.99` switch, with `cross(dir, y)` standing in for
 * the viewer's `y_axis_neg * rot` (the trunk has the direction, not the
 * body's rotation quaternion — any orthonormal basis works; the disc
 * textures are radially symmetric at this scale). UVs outside [0, 1]²
 * are outside the quad — the shader masks them out — and a direction
 * behind the quad plane (`cos <= 0`) returns (2, 2) so it masks out too.
 */
fun discUv(dir: DoubleArray, bodyDir: DoubleArray, halfTanX: Double, halfTanY: Double): DoubleArray {
    fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )
    fun norm(v: DoubleArray): DoubleArray {
        val n = sqrt(v.sumOf { it * it })
        return if (n > 1e-9) DoubleArray(3) { v[it] / n } else doubleArrayOf(0.0, 0.0, 1.0)
    }
    var right = cross(bodyDir, doubleArrayOf(0.0, 0.0, 1.0))
    if (bodyDir[2] > 0.99) right = cross(bodyDir, doubleArrayOf(0.0, 1.0, 0.0))
    right = norm(right)
    val up = cross(right, bodyDir)
    val d = dir[0] * bodyDir[0] + dir[1] * bodyDir[1] + dir[2] * bodyDir[2]
    if (d < 1e-6) return doubleArrayOf(2.0, 2.0)
    val px = (dir[0] - bodyDir[0] * d) / d
    val py = (dir[1] - bodyDir[1] * d) / d
    val pz = (dir[2] - bodyDir[2] * d) / d
    val r = px * right[0] + py * right[1] + pz * right[2]
    val u = px * up[0] + py * up[1] + pz * up[2]
    return doubleArrayOf(0.5 + r / (2 * halfTanX), 0.5 + u / (2 * halfTanY))
}

/** Decide the sun/moon disc-texture bind from the ids, their readiness, and which body is up. */
fun resolveSunMoonBind(
    sunCurrentId: UUID?,
    sunNextId: UUID?,
    sunCurrentReady: Boolean,
    sunNextReady: Boolean,
    sunUp: Boolean,
    skyBlend: Double,
    moonCurrentId: UUID,
    moonCurrentReady: Boolean,
    moonUp: Boolean,
): SunMoonBind {
    // Sun: the current id binds with the next alongside it and the bracket blend;
    // a null current id falls through to the next texture (the viewer's tex_b-only
    // branch); a current id whose texture has not landed yet keeps the disc off.
    var bindSun = false
    var sunCur: UUID? = null
    var sunNxt: UUID? = null
    var blend = 0.0
    if (sunUp) {
        if (sunCurrentId != null && sunCurrentReady) {
            bindSun = true
            sunCur = sunCurrentId
            if (sunNextReady && sunNextId != null && sunNextId != sunCurrentId) {
                sunNxt = sunNextId
                blend = skyBlend
            } else {
                sunNxt = sunCurrentId
            }
        } else if (sunCurrentId == null && sunNextId != null && sunNextReady) {
            bindSun = true
            sunCur = sunNextId
            sunNxt = sunNextId
        }
    }
    // Moon: the current texture only, never the next — the viewer never cross-fades it.
    val bindMoon = moonUp && moonCurrentReady
    return SunMoonBind(bindSun, sunCur, sunNxt, blend, bindMoon, if (bindMoon) moonCurrentId else null)
}
