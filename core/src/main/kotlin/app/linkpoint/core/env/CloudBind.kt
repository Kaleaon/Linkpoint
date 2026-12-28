package app.linkpoint.core.env

import java.util.UUID

/**
 * Which cloud noise textures the shader samples this sync (design §6,
 * clouds — fetch + bind, session 207).
 *
 * The viewer (`lldrawpoolwlsky.cpp:290-342`, pinned cf58687) binds the current
 * noise texture and the next one and mixes by `blend_factor`, forcing
 * blend 0 when the scroll rate is exactly zero (`:314-317`) — and it draws
 * nothing at all when the noise texture is null (no placeholder is bound).
 * Linkpoint's [app.linkpoint.viewer.world.GpuTextures] has no bindable object
 * until the upload lands, so the translation is:
 *
 * - current map not ready → [bind] is false and both ids are null: the
 *   renderer keeps the cloud renderable out of the scene entirely (the
 *   viewer draws nothing with a null texture — the trunk's absent-until-fetch
 *   behaviour MATCHES, not a deviation). The next map alone never enables
 *   the layer.
 * - current ready, next not ready → the current id is bound to BOTH slots, so
 *   `mix(current, current, blend)` is the current map: pixel-identical to
 *   the viewer's equal-ids branch.
 * - both ready → current to `uCloudNoise`, next to `uCloudNoiseNext`, blend
 *   as below.
 *
 * [blendFactor] is the day-cycle bracket t between the two sky frames, except
 * that an exactly-zero scroll rate forces it to 0 (the viewer's crossfade
 * suppression, `:314-317`): with no scroll there is no drift to crossfade
 * between, so the current texture renders alone.
 */
data class CloudBind(
    /** Bind the textures and put the cloud renderable in the scene; false keeps it out. */
    val bind: Boolean,
    /** Id to bind to `uCloudNoise` (null when [bind] is false). */
    val currentId: UUID?,
    /** Id to bind to `uCloudNoiseNext` (null when [bind] is false). */
    val nextId: UUID?,
    /** Blend factor for the shader's `cloudNoise()` mix. */
    val blendFactor: Double,
)

/** Decide the cloud noise-texture bind from the two textures' readiness and the scroll rate. */
fun resolveCloudBind(
    currentId: UUID,
    nextId: UUID,
    currentReady: Boolean,
    nextReady: Boolean,
    scrollRate: DoubleArray,
    blend: Double,
): CloudBind {
    if (!currentReady) return CloudBind(false, null, null, 0.0)
    val factor = if (scrollRate.size >= 2 && scrollRate[0] == 0.0 && scrollRate[1] == 0.0) 0.0 else blend
    return CloudBind(true, currentId, if (nextReady) nextId else currentId, factor)
}
