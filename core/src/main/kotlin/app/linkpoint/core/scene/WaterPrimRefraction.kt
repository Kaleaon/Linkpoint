package app.linkpoint.core.scene

/**
 * Killer Frost water prims, renderer-specific keys R/D/P plus the
 * refraction scales a/b (spec §3; Phase 5 track, step (c)+(d)): the
 * :core refraction resolution for prim water. Pure — no Filament, no
 * Android — so the future screen-sample pass just applies what this
 * returns, and the behaviour is pinned by WaterPrimRefractionTest.
 *
 * Scope: the screen sample now exists — the render-target pass scaffold
 * (RefractionPass: a second View on the same Scene/Camera, water layer
 * deselected, half-res RGBA8 + DEPTH24 target) renders the scene behind
 * the water, and water.mat samples its texture with the plan this returns
 * (see WaterPrimRenderer.bindRefractionMap / EnvironmentRenderer.
 * bindRefractionMap). This resolver is the contract the shader consumes:
 * water.mat has a consumer for R/D/P/a/b, and this chunk does not pretend
 * otherwise — the shader block is labelled with its unverified points.
 *
 * Trunk choices (the spec gives the keys and ranges but no formulas):
 * - **R (refraction mode, `i` / `s`, default SIMPLE)** — IOR mode
 *   bends the ray by Snell's law with water's index of refraction
 *   ([IOR] = 1.33, eta = 1/1.33 air-to-water above the surface, 1.33
 *   water-to-air below it); SIMPLE mode offsets the sample by the wave
 *   normal scaled by the refraction scale, with no Snell computation
 *   (eta is null). Absent R is SIMPLE: the simple offset is what a first
 *   render-target pass can draw.
 * - **a / b (refraction scale above / below water, 0–3)** — the
 *   offset scale for the sample. Which one is active depends on
 *   which side of the surface the eye is on: `a` above, `b` below
 *   ([eyeBelowWater]). The values arrive already resolved
 *   (description over EEP scaleAbove/scaleBelow, see
 *   WaterPrimRender.resolveParams); the EEP defaults are 0.0299
 *   above / 0.2 below.
 * - **D (refraction depth, 0.1–50 m, default 1.0)** — the assumed
 *   depth of the water column the refracted ray travels, for the
 *   fog/attenuation the sample is put through. The spec gives no
 *   default and EEP has none; 1.0 m is the shallow-water default.
 * - **P (dispersion, 0–1, default 0)** — the per-channel spread of
 *   the sample offset: [channelScales] is (1 + P, 1, 1 − P), so P = 0
 *   samples all channels at the same offset (no split) and P = 1
 *   spreads red and blue to twice / zero offset around green.
 *
 * Values are coerced to the spec ranges here as well as in the
 * parser, so the resolver is safe on raw floats.
 */
object WaterPrimRefraction {

    /** Water's index of refraction (Snell's law, air to water). */
    const val IOR: Float = 1.33f

    /** Default refraction depth (m) when D is absent — shallow water. */
    const val DEFAULT_DEPTH_METERS: Float = 1.0f

    /** One prim's refraction parameters, ready for the screen-sample pass. */
    data class RefractionPlan(
        /** Resolved mode (R, default SIMPLE). */
        val mode: RefractionMode,
        /** Active offset scale: `a` above the surface, `b` below it (0–3). */
        val offsetScale: Float,
        /** Assumed water depth for the refracted ray (D, 0.1–50 m). */
        val depthMeters: Float,
        /** Dispersion (P, 0–1). */
        val dispersion: Float,
        /** Eye-side-aware eta for IOR mode: 1/1.33 above the surface
         * (air-to-water), 1.33 below it (water-to-air); null for SIMPLE. */
        val eta: Float?,
        /** Per-channel offset multipliers (r, g, b) from P: (1 + P, 1, 1 − P). */
        val channelScales: FloatArray,
    )

    /**
     * Resolve the refraction plan. [refractionAbove]/[refractionBelow]
     * are the already-resolved a/b scales (description over EEP);
     * [mode] (R), [depth] (D) and [dispersion] (P) are the resolved
     * description values (null = key absent). [eyeBelowWater] picks
     * which scale is active: the eye looks through the surface from
     * above with `a`, from below with `b`.
     */
    fun resolve(
        refractionAbove: Float,
        refractionBelow: Float,
        mode: RefractionMode?,
        depth: Float?,
        dispersion: Float?,
        eyeBelowWater: Boolean,
    ): RefractionPlan {
        val resolvedMode = mode ?: RefractionMode.SIMPLE
        val p = (dispersion ?: 0f).coerceIn(0f, 1f)
        return RefractionPlan(
            mode = resolvedMode,
            offsetScale = (if (eyeBelowWater) refractionBelow else refractionAbove).coerceIn(0f, 3f),
            depthMeters = (depth ?: DEFAULT_DEPTH_METERS).coerceIn(0.1f, 50f),
            dispersion = p,
            eta = if (resolvedMode == RefractionMode.IOR) (if (eyeBelowWater) IOR else 1f / IOR) else null,
            channelScales = floatArrayOf(1f + p, 1f, 1f - p),
        )
    }
}
