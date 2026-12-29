package app.linkpoint.core.env

import java.util.UUID

/**
 * Which water normal-map textures the shader samples this sync (design §6,
 * water normal maps — fetch + bind, session 202).
 *
 * The viewer (`lldrawpoolwater.cpp:200-227`, pinned cf58687) binds the current
 * map to BUMP_MAP and the next map to BUMP_MAP2 with the settings' blend
 * factor, forcing blend 0 when only one texture exists or the two are the
 * same object — and it performs NO load-state check: a still-downloading map
 * is bound as-is, its GL placeholder content decided inside LLViewerTexture.
 * Linkpoint's [app.linkpoint.viewer.world.GpuTextures] has no bindable object
 * until the upload lands, so the translation is:
 *
 * - current map not ready → [useNormalMap] is false and both ids are null:
 *   the renderer keeps `uUseNormalMap` 0 and the analytic waves render (the
 *   viewer shows its placeholder instead — a deliberate deviation, strictly
 *   better-looking). The next map alone never enables the map path: the
 *   viewer's bind-only-the-next branch is near-dead code (its `setNormalMaps`
 *   null-UUID fallback means the current texture object is essentially never
 *   null), and our ids are never null either (parse-time fallback to the
 *   viewer defaults, session 201).
 * - current ready, next not ready → the current id is bound to BOTH slots, so
 *   `mix(current, current, blend)` is the current map: pixel-identical to the
 *   viewer's equal-ids branch (bind one, blend 0).
 * - both ready → current to BUMP_MAP, next to BUMP_MAP2, blend unchanged.
 */
data class WaterNormalBind(
    /** Bind the maps and set `uUseNormalMap` 1; false keeps the analytic fallback. */
    val useNormalMap: Boolean,
    /** Id to bind to `uNormalMap` (null when [useNormalMap] is false). */
    val currentId: UUID?,
    /** Id to bind to `uNormalMap2` (null when [useNormalMap] is false). */
    val nextId: UUID?,
)

/** Decide the water normal-map bind from the two maps' readiness. */
fun resolveWaterNormalBind(currentId: UUID, nextId: UUID, currentReady: Boolean, nextReady: Boolean): WaterNormalBind {
    if (!currentReady) return WaterNormalBind(false, null, null)
    return WaterNormalBind(true, currentId, if (nextReady) nextId else currentId)
}
