package app.linkpoint.core.scene

import kotlin.math.max
import kotlin.math.min

/*
 * Punctual-light fade hysteresis (design §6, E-3; pinned official viewer
 * `cf58687` — `lllightconstants.h:32` `LIGHT_FADE_TIME = 0.2f`,
 * `pipeline.cpp` blob `686638a0` `calcNearbyLights` `:5565` +
 * `setupHWLights` fade `:5876-5892`, `pipeline.h` blob `c0513063`
 * `Light` struct `:836-859` — and iOS `NearbyLightFader`
 * (`Linkpoint/LightFade.swift`, mirror cycle 6, verified by
 * transliteration, fade vectors V1–V6), ported verbatim.
 *
 * The pure `selectNearbyLights` resolver answers "which lights are in range
 * right now"; this type answers "which lights does the frame actually
 * show, and how bright" — lights fade in and out over [LIGHT_FADE_TIME]
 * instead of popping, and a light that leaves range keeps fading out
 * rather than vanishing, exactly as the viewer does.
 *
 * THE MODEL (verbatim from the viewer source — do NOT "simplify" it):
 * - `fade` is a TIME in seconds, not 0..1: >= 0 means fading IN
 *   (visibility rises 0 -> 1 as fade goes 0 -> [LIGHT_FADE_TIME]);
 *   < 0 means fading OUT (visibility falls 1 -> 0 as fade goes
 *   -0 -> -[LIGHT_FADE_TIME]). New lights enter at fade 0: invisible
 *   on their first frame, fully visible 0.2 s later.
 * - UPDATE (per frame, before FIND/INSERT): drop a light whose fade
 *   is <= -[LIGHT_FADE_TIME] (fully faded out); a light still in range
 *   (dist < maxDistance) with fade < 0 reverses direction —
 *   fade += [LIGHT_FADE_TIME], so a 0.75-visible light stays 0.75
 *   visible but fades back in; a light out of range with
 *   fade >= [LIGHT_FADE_TIME] (was fully visible) flips to -0.0001,
 *   else if fade >= 0 it flips by fade -= [LIGHT_FADE_TIME].
 * - FIND: new in-range lights enter at fade 0; non-deferred keeps
 *   the 6 closest new lights (tightening maxDistance to the 6th).
 * - INSERT: deferred inserts every new light; non-deferred inserts
 *   while the set has < 6, else a new light closer than the farthest
 *   marks the farthest to fade out with the same reverse rule —
 *   and is NOT inserted that frame. It joins once the farthest has
 *   fully faded out and dropped, so a swap takes ~0.4 s end to end
 *   (0.2 out + 0.2 in). This deferred swap is the hysteresis; do not
 *   "fix" it into an instant replacement.
 * - TICK (per frame, `setupHWLights`, after selection): fade <
 *   [LIGHT_FADE_TIME] advances by the frame interval — fade += dt when
 *   fading in, fade -= dt when fading out — and visibility is
 *   fade / [LIGHT_FADE_TIME] (in) or 1 + fade / [LIGHT_FADE_TIME] (out),
 *   clamped 0..1; fade >= [LIGHT_FADE_TIME] is fully visible with no
 *   tick. The rendered colour is multiplied by visibility
 *   (colour alpha = intensity, so intensity fades too).
 *
 * WHAT IS NOT MODELLED HERE (the viewer drops these in UPDATE, the
 * shell cannot — no such data reaches the registry yet):
 * - Avatar too complex / muted / too slow (no avatar data in the
 *   shell registry; the renderer remainder owns the avatar feed).
 * - Attachments when `sRenderAttachedLights` is false, and HUD
 *   attachments (no attachment flag on [LightCandidate] yet).
 * - A drawable losing its LIGHT state: the shell analogue is
 *   [forget] (object killed, or its update carried no PARAMS_LIGHT
 *   block) — that forgets the fade entry outright, which is the same
 *   observable outcome one frame earlier than the viewer's fade-out.
 *   A light that merely leaves range still fades out here, as in the
 *   viewer.
 * - `localLightCount` below 1: the viewer returns early from
 *   `calcNearbyLights` and leaves a STALE set behind (its
 *   `setupHWLights` would still light them). The shell clears
 *   instead — turning lights off must turn them off, not freeze
 *   them. Deliberate deviation, recorded here (as in iOS).
 *
 * The stored fade may overshoot 0.2 by one frame interval in
 * floating point (12 × 1/60 ≈ 0.199999… < 0.2 in Double, so one extra
 * tick lands at ≈ 0.2167) — no visible effect, since visibility is 1
 * once fade >= 0.2; the viewer (F32) has the same artifact.
 */

/** Fade time for punctual lights (`lllightconstants.h:32`). */
const val LIGHT_FADE_TIME = 0.2f

/** The flip value a fully-visible light takes when it starts fading out. */
private const val FADE_OUT_START = -0.0001f

/**
 * One light the renderer shows this frame, with the viewer's per-frame
 * visibility applied (design §6, E-3).
 */
data class FadedNearbyLight(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    /** Viewer distance (0 when the camera is inside the volume or the light is selected). */
    val distance: Float,
    /** Render rotation, carried through for the spot direction ([resolveFilamentLights]). */
    val rotation: Quat = Quat.IDENTITY,
    /** The light's projection parameters, when the object carries a PARAMS_LIGHT_IMAGE (0x40) block. */
    val lightImage: LightImageParams? = null,
    /** 0..1: the `setupHWLights` visibility multiplier for this frame. 0 on a new light's first frame. */
    val visibility: Float,
) {
    /** Colour already multiplied by visibility — what the renderer uploads. */
    val fadedColorR: Float get() = params.colorR * visibility
    val fadedColorG: Float get() = params.colorG * visibility
    val fadedColorB: Float get() = params.colorB * visibility

    /** Intensity already multiplied by visibility. */
    val fadedIntensity: Float get() = params.intensity * visibility

    /** True when the light has a projection texture (a spot). */
    val isSpotlight: Boolean get() = lightImage?.isSpotlight == true
}

/**
 * Stateful fade hysteresis for the nearby-light set (design §6, E-3):
 * the viewer's `calcNearbyLights` UPDATE/FIND/INSERT phases plus the
 * `setupHWLights` per-frame fade tick, over the pure [selectNearbyLights]
 * distance rule. One [update] call per rendered frame; the returned
 * lights are closest first, each with the frame's visibility. Lights
 * with visibility 0 (new lights on their first frame) are kept in
 * state but omitted from the return — the viewer uploads nothing for
 * them that frame either.
 */
class NearbyLightFader {
    /** Per-light fade state: `fade` is a TIME in seconds (>= 0 fading in, < 0 fading out). */
    private data class Entry(var fade: Float, var distance: Float)

    private val entries = HashMap<Long, Entry>()

    /** The stored fade time for a light (seconds; >= 0 fading in, < 0 fading out, null when not in the set). */
    fun fade(localId: Long): Float? = entries[localId]?.fade

    /** Forget one light's fade state (its object was killed, or its update carried no PARAMS_LIGHT block). */
    fun forget(localId: Long) {
        entries.remove(localId)
    }

    /** Clear all fade state (logout / region change). */
    fun reset() {
        entries.clear()
    }

    /**
     * One frame of fade hysteresis. [frameIntervalSeconds] is seconds
     * since the last frame (`gFrameIntervalSeconds` analogue).
     * [cameraPos] / [farClip] / [deferred] / [localLightCount] are the
     * [selectNearbyLights] inputs.
     */
    fun update(
        candidates: List<LightCandidate>,
        cameraPos: Vec3,
        farClip: Float,
        deferred: Boolean,
        frameIntervalSeconds: Float,
        localLightCount: Int = LOCAL_LIGHT_COUNT_DEFAULT,
    ): List<FadedNearbyLight> {
        if (localLightCount < 1) {
            entries.clear()
            return emptyList()
        }
        val maxDistance = if (deferred) farClip else min(farClip, LIGHT_MAX_RADIUS * 4f)
        val byId = candidates.associateBy { it.localId }

        // UPDATE the existing nearby set (`calcNearbyLights`).
        val kept = HashMap<Long, Entry>()
        for ((localId, entry) in entries.entries.sortedBy { it.value.distance }) {
            val candidate = byId[localId] ?: continue // object gone / light block gone: dropped.
            var fade = entry.fade
            if (fade <= -LIGHT_FADE_TIME) continue // fully faded out: dropped.
            val dist = lightDistance(
                candidate.params,
                candidate.position,
                cameraPos,
                candidate.isMoving,
                candidate.isSelected,
                maxDistance,
            )
            if (dist < maxDistance) {
                if (fade < 0f) fade += LIGHT_FADE_TIME // reverse: keep visibility, fade back in.
            } else {
                if (fade >= LIGHT_FADE_TIME) {
                    fade = FADE_OUT_START // was fully visible: start fading out.
                } else if (fade >= 0f) {
                    fade -= LIGHT_FADE_TIME // reverse: keep visibility, fade out.
                }
            }
            kept[localId] = Entry(fade, dist)
        }
        entries.clear()
        entries.putAll(kept)

        // FIND new in-range lights (`calcNearbyLights`).
        var fresh = candidates.filter { entries[it.localId] == null }.mapNotNull { candidate ->
            val dist = lightDistance(
                candidate.params,
                candidate.position,
                cameraPos,
                candidate.isMoving,
                candidate.isSelected,
                maxDistance,
            )
            if (dist < maxDistance) NearbyLight(candidate.localId, candidate.position, candidate.params, dist, candidate.rotation, candidate.lightImage) else null
        }.sortedBy { it.distance }
        if (!deferred && fresh.size > MAX_LOCAL_LIGHTS) fresh = fresh.take(MAX_LOCAL_LIGHTS)

        // INSERT (`calcNearbyLights`): deferred takes every new light;
        // non-deferred takes them while the set has room, else a closer
        // newcomer marks the farthest to fade out — and waits for it to
        // drop before joining (see the file header).
        for (light in fresh) {
            if (deferred || entries.size < MAX_LOCAL_LIGHTS) {
                entries[light.localId] = Entry(0f, light.distance)
                continue
            }
            val farthest = entries.maxByOrNull { it.value.distance } ?: continue
            if (light.distance < farthest.value.distance) {
                var fade = farthest.value.fade
                if (fade >= LIGHT_FADE_TIME) {
                    fade = FADE_OUT_START
                } else if (fade >= 0f) {
                    fade -= LIGHT_FADE_TIME
                }
                entries[farthest.key] = Entry(fade, farthest.value.distance)
            } else {
                break // sorted closest first: none of the rest can displace.
            }
        }

        // TICK + visibility (`setupHWLights` `:5876-5892`).
        val shown = ArrayList<FadedNearbyLight>()
        for ((localId, entry) in entries.entries.sortedBy { it.value.distance }) {
            val candidate = byId[localId] ?: continue
            var fade = entry.fade
            val visibility: Float
            if (fade < LIGHT_FADE_TIME) {
                if (fade >= 0f) {
                    visibility = fade / LIGHT_FADE_TIME
                    fade += frameIntervalSeconds
                } else {
                    visibility = 1f + fade / LIGHT_FADE_TIME
                    fade -= frameIntervalSeconds
                }
            } else {
                visibility = 1f
            }
            entries[localId] = Entry(fade, entry.distance)
            val clamped = visibility.coerceIn(0f, 1f)
            if (clamped <= 0f) continue // new light, first frame: nothing uploaded.
            shown += FadedNearbyLight(
                localId = localId,
                position = candidate.position,
                params = candidate.params,
                distance = entry.distance,
                rotation = candidate.rotation,
                lightImage = candidate.lightImage,
                visibility = clamped,
            )
        }
        return shown
    }
}
