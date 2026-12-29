package app.linkpoint.core.env

import java.util.UUID

/** Sky, water and derived light at one moment. */
class EnvSample(
    val sky: Sky,
    val water: Water,
    val state: SkyState,
    val estimated: Boolean,
    /**
     * The next water frame and the blend factor between it and [water]: texture fields cannot
     * lerp, so the water shader samples the current normal map ([water].normalMap) and the next
     * ([waterNext].normalMap) and mixes by [waterBlend] — the viewer's BUMP_MAP / BUMP_MAP2 +
     * blend_factor pairing. [waterNext] is [water] and [waterBlend] is 0 when there is no day
     * cycle or no bracket (single frame).
     */
    val waterNext: Water = water,
    val waterBlend: Double = 0.0,
    /**
     * The next sky frame and the blend factor between it and [sky]: texture
     * fields cannot lerp, so the cloud shader samples the current noise
     * texture ([sky].cloudId) and the next ([skyNext].cloudId) and mixes by
     * [skyBlend] — the viewer's two-noise-texture + blend_factor pairing
     * (LLDrawPoolWLSky, cf58687). [skyNext] is [sky] and [skyBlend] is 0 when
     * there is no day cycle or no bracket (single frame).
     */
    val skyNext: Sky = sky,
    val skyBlend: Double = 0.0,
    computeSh: (Sky, SkyState) -> FloatArray = DynamicSH::computeSH,
) {
    /** Direction towards the light that lights surfaces (sun by day, moon at night). */
    val lightDirection get() = state.lightDirection
    val lightColor get() = if (state.sunUp) state.sunDiffuse else state.moonDiffuse

    /**
     * The scene ambient the IBL sees (design §6, E-6, session 259): the RAW sky ambient
     * by day — the viewer's AMBIENT uniform is getTotalAmbient(), the raw ambient
     * (llsettingssky.cpp:1758), and the cloud-shadow raise is re-applied in-shader for
     * the analytic amblit term only, never bound; the probe scale (refParams.x) comes
     * from the separate reflection_probe_ambiance setting, so no cloudShadow input
     * reaches it. By night the fixed moon ambient (the viewer's mMoonAmbient,
     * LLColor3(0.66, 0.66, 1.2) * 0.0125), unchanged. This is deliberately NOT
     * [SkyState.sunAmbient]: that keeps the C++ mSunAmbient raise
     * (ambient + (1-ambient)*cloudShadow*0.5, llsettingssky.cpp:1733-1738), which at
     * cf58687 has NO caller outside LLSettingsSky — the trunk keeps it only as the
     * water-ambient input (the flat analogue of the viewer's raised amblit for water).
     */
    val ambientColor get() = if (state.sunUp) sky.ambient else state.moonAmbient

    /**
     * Pre-scaled irradiance SH (FloatArray(27), Filament IndirectLight order) derived from the
     * resolved sky by [DynamicSH] — the dynamic-sky splice of Lumiya P3 session 31. Follows
     * the day cycle; the app side rebuilds its IndirectLight from this when it changes.
     * Computed lazily on first read (~40k flops) and cached per sample; callers that never read
     * SH irradiance (e.g., OpenGL ES or low-end Filament presets with `dynamicSkyIbl = false`)
     * pay zero SH quadrature cost. The reflections cubemap and skybox are regenerated from the
     * same sky by [DynamicCubemap] (step 3 of the splice).
     */
    val shIrradiance: FloatArray by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        computeSh(sky, state)
    }
}

/**
 * The region's environment: the day cycle the simulator sent (EEP), or, until it has, the
 * viewer's built-in default (LLSettingsSky/Water::defaults(0), a static pair — W-6; the
 * pre-W-6 WindLight estimate is gone) — or a fixed sky/water pair (W-5, [isFixed]), which
 * [sample] returns at any time with no animation.
 */
class RegionEnvironment(
    private val cycle: Map<String, Any?>?,
    val dayLength: Double,
    private val dayOffset: Double,
    /**
     * A fixed sky/water pair (W-5): when set, [sample] returns it regardless of time — the
     * trunk form of the viewer's NO_ANIMATE_SKY / NO_ANIMATE_WATER flags, under which a fixed
     * track has no blender at all (DayInstance::animate, llenvironment.cpp:2774-2835).
     */
    private val fixed: EnvSample? = null,
    /** The settings asset this fixed pair came from, if any (the menu check-marks compare it against the known skies). */
    val fixedAssetId: UUID? = null,
) {
    /** True while no day cycle or fixed environment has been installed — the "region hasn't answered" signal (the sample itself is the built-in default, not an estimate). */
    val estimated: Boolean get() = cycle == null && fixed == null

    /** True for a fixed sky/water pair (W-5) — sampling ignores the clock. */
    val isFixed: Boolean get() = fixed != null

    fun sample(nowSeconds: Double): EnvSample {
        // A fixed environment has no blender: the same sky/water at any time (the viewer's
        // single-keyframe cycle shape — one sky keyframe at 0.0 on track 1, one water keyframe
        // at 0.0 on track 0 — renders the same pair for the whole loop).
        fixed?.let { return it }
        if (cycle == null) {
            // No day cycle yet: the viewer's built-in default (W-6) — the ENV_DEFAULT DayInstance
            // (llenvironment.cpp:866-875) is a STATIC defaults(0) sky/water pair with no day
            // cycle and no blenders, so the same sample comes back at any time; only the cloud
            // scroll moves (LLEnvironment::updateCloudScroll), and the trunk already accumulates
            // that per frame from the sampled sky's scroll rate. The pre-W-6 WindLight estimate
            // (wall-clock presets) is gone — the viewer never shows it.
            return DEFAULT_SAMPLE
        }
        val f = Env.dayFraction(nowSeconds, dayLength, dayOffset)
        val sky = Env.skyAt(cycle, f)
        // The pair is the same bracket skyAt blends — but skyAt returns the BLENDED
        // sky, while the pair carries the two raw frames (the next frame's cloud id
        // is what the bind needs; the scalars always come from the blended sky).
        val (_, skyNext, skyBlend) = Env.skyPair(cycle, f)
        val (water, waterNext, blend) = Env.waterPair(cycle, f)
        return EnvSample(sky, Env.waterAt(cycle, f), Env.skyState(sky), false, waterNext, blend, skyNext, skyBlend)
    }

    companion object {
        /** Cached static default sample (W-6) shared across all FALLBACK.sample() calls. */
        private val DEFAULT_SAMPLE: EnvSample by lazy {
            val sky = Env.DEFAULT_SKY
            EnvSample(sky, Env.DEFAULT_WATER, Env.skyState(sky), false)
        }

        /** Used before the region has answered: the built-in default (W-6), not an estimate. */
        val FALLBACK = RegionEnvironment(null, 14400.0, 0.0)

        /**
         * A fixed sky/water pair (W-5): the viewer's `setEnvironment(ENV_LOCAL, fixed)` with no
         * day-cycle animation. [sourceAssetId] is the settings asset the pair came from, if
         * any — the shell compares it against [KnownSkies] for the menu check-marks. The sample
         * carries no cross-fade (skyBlend/waterBlend 0): a fixed pair has no next frame.
         */
        fun fixed(sky: Sky, water: Water, sourceAssetId: UUID? = null): RegionEnvironment {
            val sample = EnvSample(sky, water, Env.skyState(sky), false)
            return RegionEnvironment(null, 14400.0, 57600.0, sample, sourceAssetId)
        }

        /** Parse an ExtEnvironment capability response. Returns null if it carries no day cycle. */
        fun fromLlsd(root: Map<String, Any?>?): RegionEnvironment? {
            @Suppress("UNCHECKED_CAST")
            val env = (root?.get("environment") as? Map<String, Any?>) ?: root ?: return null

            @Suppress("UNCHECKED_CAST")
            val cycle = env["day_cycle"] as? Map<String, Any?> ?: return null
            val length = (env["day_length"] as? Number)?.toDouble() ?: 14400.0
            // The viewer's default day offset (LLSettingsDayCycle DEFAULT_DAYOFFSET,
            // llsettingsdaycycle.cpp:107-113) is 57600 s (+16 h == -8 h SLT); no effect at the
            // 14400 s default day length, since 57600 is an exact multiple of it.
            val offset = (env["day_offset"] as? Number)?.toDouble() ?: 57600.0
            return RegionEnvironment(cycle, length, offset)
        }
    }
}
