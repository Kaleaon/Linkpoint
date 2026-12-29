package app.linkpoint.core.env

import java.util.UUID

/**
 * Which bloom textures the stars shader samples this sync (design §6, stars —
 * W-1, fetch + bind, session 211).
 *
 * The viewer (`lldrawpoolwlsky.cpp:219-282`, pinned cf58687) binds the current
 * bloom texture and the next one and mixes by `blend_factor` — but the C++
 * only ever assigns `blend_factor = 0.0f` in this function, so the shader's
 * mix always yields the current texture. The null-id branches bind one side
 * to both slots (next null → both = current; current null → both = next).
 * The trunk can never carry a null bloom id — `normalizeSky` maps a
 * nil/garbage id to the viewer default (`IMG_BLOOM1`, pinned in `EnvTest`)
 * — so the null branches are unreachable here and only the readiness
 * branches remain:
 *
 * - `starAlpha < 0.001` → [bind] is false: the renderer's star field stays
 *   out of the scene (the viewer's early return, `:230-237`).
 * - current map not ready → [bind] is false and both ids are null: the
 *   renderer keeps the star field out of the scene entirely (the viewer
 *   draws nothing with a null texture — the trunk's absent-until-fetch
 *   behaviour MATCHES, not a deviation). The next map alone never enables
 *   the layer.
 * - current ready, next not ready → the current id is bound to BOTH slots,
 *   so `mix(current, current, 0)` is the current map: pixel-identical to
 *   the viewer's equal-ids branch.
 * - both ready → current to `uBloom`, next to `uBloomNext`, blend 0.0.
 *
 * [blendFactor] is always 0.0 — the viewer's `renderStarsDeferred` never
 * assigns it anything else. The reflection pass's forced `star_alpha = 1.0`
 * (`:270-273`) does not apply here: the viewer skips stars in cube
 * snapshots, so the trunk's reflections cubemap never carries them.
 */
data class StarBind(
    /** Bind the textures and put the star field in the scene; false keeps it out. */
    val bind: Boolean,
    /** Id to bind to `uBloom` (null when [bind] is false). */
    val currentId: UUID?,
    /** Id to bind to `uBloomNext` (null when [bind] is false). */
    val nextId: UUID?,
    /** Blend factor for the shader's `mix` — always 0.0 (see the header note). */
    val blendFactor: Double,
)

/** `star_alpha` from the blended sky's `star_brightness` (renderStarsDeferred `:230`). */
fun starAlpha(starBrightness: Double): Double = starBrightness / 500.0

/** Minimum `star_alpha` that draws anything (renderStarsDeferred `:233`). */
const val STAR_ALPHA_MIN = 0.001

/** Decide the bloom-texture bind from the two textures' readiness and the star alpha. */
fun resolveStarBind(
    currentId: UUID,
    nextId: UUID,
    currentReady: Boolean,
    nextReady: Boolean,
    alpha: Double,
): StarBind {
    if (alpha < STAR_ALPHA_MIN || !currentReady) return StarBind(false, null, null, 0.0)
    return StarBind(true, currentId, if (nextReady) nextId else currentId, 0.0)
}
