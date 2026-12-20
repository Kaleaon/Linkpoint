package app.linkpoint.core.env

import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Which halo/rainbow textures the sky shader samples this sync (design §6,
 * halo/rainbow — W-8, session 221).
 *
 * The viewer (`class1/deferred/skyF.glsl`, pinned cf58687) adds two terms to
 * the sky colour at the call site (`:204-209`): `rainbow(optic_d)` and
 * `halo22(optic_d)`, where `optic_d = dot(view direction, lightnorm)`.
 * The trunk ports both functions into `sky.mat` and binds the two textures
 * here, following the `bindSunMoonTextures` pattern. The C++ branches
 * mirrored here (`LLDrawPoolWLSky::renderSkyHazeDeferred`,
 * `lldrawpoolwlsky.cpp:143-215`):
 *
 * - The textures + uniforms bind unconditionally once the dome is drawn —
 *   no per-term early return. The trunk's only deviation is the
 *   absent-until-fetch rule it applies to every environment texture: a
 *   texture that has not landed yet keeps its term off (the `uUse*`
 *   flags), instead of sampling the white placeholder.
 * - NO cross-fade: only the current texture binds (no `getRainbowTexNext`,
 *   no ALTERNATE bind, no BLEND_FACTOR — `skyF.glsl` never declares it),
 *   like the moon, unlike the sun. The next sky's ids are stored by
 *   `LLSettingsSky::blend()` (`:681-682`) but never rendered — the trunk
 *   never binds them either.
 * - The hobble (`:197-202`): when NEITHER sun nor moon is up,
 *   `moisture_level = 0` and `ice_level = 0` ("to avoid rainbows/halos
 *   appearing when the sun/moon are below the horizon") — `droplet_radius`
 *   is deliberately NOT zeroed, and the resolver passes it through
 *   unchanged. The viewer binds the textures once in `LLVOSky::init()`
 *   (`:492-493`) and no re-fetch path was found for a changed id; the
 *   trunk re-fetches on an id change via applied-id tracking (a deliberate
 *   improvement — same visible result for static ids).
 *
 * The "22°" exists only in the function name `halo22` — there is no 22°
 * constant in the shader; the ring is baked into the halo texture. The
 * rainbow's visible band is d ∈ [-0.825, -0.75] (138.6°–145.6° from the
 * light, ~34°–41° from the antisolar point); the halo is centred on the
 * light direction, brightest toward it.
 *
 * A failed map retries on the next sync, no back-off built.
 */
data class HaloRainbowBind(
    /** Bind the rainbow texture and draw the rainbow term; false skips it. */
    val bindRainbow: Boolean,
    /** Id to bind to `uRainbowTexture` (null when [bindRainbow] is false). */
    val rainbowId: UUID?,
    /** Effective moisture level for `uMoistureLevel` — hobbled to 0 when neither body is up. */
    val moistureLevel: Double,
    /** Droplet radius for `uDropletRadius` — passed through unchanged, never hobbled. */
    val dropletRadius: Double,
    /** Bind the halo texture and draw the halo term; false skips it. */
    val bindHalo: Boolean,
    /** Id to bind to `uHaloTexture` (null when [bindHalo] is false). */
    val haloId: UUID?,
    /** Effective ice level for `uIceLevel` — hobbled to 0 when neither body is up. */
    val iceLevel: Double,
)

/**
 * Rainbow texture coordinate for the view/light dot product [d]
 * (`skyF.glsl:79-96`, `rainbow()`): `[u, v]` — `u` selects the
 * droplet-size column (`(droplet_radius - 5) / 1024 + 0.5`), `v` is the
 * remapped angle (`clamp(-0.575 - d, 0, 1)`, stretched above 0.25 by
 * 4.2857). The shader then returns `pow(texture(rainbow_map, uv).rgb, 1.8)
 * * moisture_level`. The texture is REPEAT-wrapped, so `u` past 1.0 wraps
 * (default droplet 800 → u 1.276).
 */
fun rainbowCoord(d: Double, dropletRadius: Double): DoubleArray {
    val remapped = min(max(-0.575 - d, 0.0), 1.0)
    val interior = max(0.0, remapped - 0.25) * 4.2857
    val v = min(max(remapped, 0.0), 0.25) + interior
    val u = (dropletRadius - 5.0) / 1024.0 + 0.5
    return doubleArrayOf(u, v)
}

/**
 * Halo texture V coordinate for the view/light dot product [d]
 * (`skyF.glsl:98-103`, `halo22()`): `sqrt(1 - clamp(d, 0.1, 1)²)` — the
 * sine of the angle to the light. The shader samples
 * `texture(halo_map, vec2(0, v)).rgb * ice_level`.
 */
fun haloCoord(d: Double): Double {
    val clamped = min(max(d, 0.1), 1.0)
    return sqrt(max(0.0, 1.0 - clamped * clamped))
}

/** Decide the halo/rainbow texture bind from the ids, their readiness, and which body is up. */
fun resolveHaloRainbowBind(
    rainbowId: UUID,
    rainbowReady: Boolean,
    moistureLevel: Double,
    dropletRadius: Double,
    haloId: UUID,
    haloReady: Boolean,
    iceLevel: Double,
    sunUp: Boolean,
    moonUp: Boolean,
): HaloRainbowBind {
    // The hobble (lldrawpoolwlsky.cpp:197-202): no light in the sky, no
    // rainbow and no halo — both levels zero. droplet_radius is deliberately
    // left alone, and the textures still bind (the viewer binds them
    // unconditionally once the dome is drawn); the zero levels make the
    // terms vanish in the shader.
    val anyLightUp = sunUp || moonUp
    val moisture = if (anyLightUp) moistureLevel else 0.0
    val ice = if (anyLightUp) iceLevel else 0.0
    return HaloRainbowBind(
        bindRainbow = rainbowReady,
        rainbowId = if (rainbowReady) rainbowId else null,
        moistureLevel = moisture,
        dropletRadius = dropletRadius,
        bindHalo = haloReady,
        haloId = if (haloReady) haloId else null,
        iceLevel = ice,
    )
}
