package app.linkpoint.core.env

/**
 * Which reflections-cubemap texture a water material instance samples
 * (design §6, W-3, session 209 — the class2 single-`environmentMap`
 * form; Killer Frost water prims, Phase 5 track, step (c)+(d)).
 *
 * The viewer binds one environment map per water surface; Linkpoint's
 * reflections cubemap is rebuilt as a fresh texture object when the SH
 * fingerprint moves, so texture IDENTITY is the rebind trigger — the
 * same object passed every sync in between costs nothing, and the water
 * uses the previous sync's cubemap for one sync after a rebuild (the
 * same sky either way, no pop). A null bind restores the white
 * placeholder and flips `uUseEnvironmentMap` back to 0, so the analytic
 * atmosphereColor path resumes.
 *
 * The resolver is generic over the texture type so :core stays
 * Filament-free: the app passes [com.google.android.filament.Texture]
 * objects, tests pass stand-in objects. The caller owns the applied
 * state — it stores the texture it last passed in, and applies the
 * result only when [changed] is true.
 */
data class EnvironmentMapBind<T>(
    /** The instance's parameters must move this sync; false writes nothing. */
    val changed: Boolean,
    /**
     * Texture to bind to `uEnvironmentMap` when [changed] is true; null
     * restores the white placeholder (the unbind). Meaningless when
     * [changed] is false.
     */
    val texture: T?,
    /**
     * Set `uUseEnvironmentMap` 1 when [changed] is true; false keeps the
     * analytic path. Meaningless when [changed] is false.
     */
    val useEnvironmentMap: Boolean,
)

/**
 * Decide the reflections-cubemap bind for one water material instance
 * from the incoming texture and the one currently applied to it.
 *
 * - same identity (including null-to-null) → no change: the instance
 *   already shows the right thing, and the flag is never re-set;
 * - a real texture → bind it and set `uUseEnvironmentMap` 1;
 * - null after a real texture → restore the placeholder and set the
 *   flag 0 (the analytic path resumes).
 *
 * A fresh instance resolves against "nothing applied" (`applied = null`):
 * with a cubemap already bound it takes the cubemap at once, with none
 * it stays on its white-placeholder defaults — so a prim that appears
 * after the cubemap lands never shows the analytic path until a
 * (possibly never-coming) rebind.
 */
fun <T> resolveEnvironmentMapBind(texture: T?, applied: T?): EnvironmentMapBind<T> {
    if (texture === applied) return EnvironmentMapBind(false, null, false)
    return if (texture != null) {
        EnvironmentMapBind(true, texture, true)
    } else {
        EnvironmentMapBind(true, null, false)
    }
}
