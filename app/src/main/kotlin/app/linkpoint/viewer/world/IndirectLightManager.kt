package app.linkpoint.viewer.world

import app.linkpoint.core.env.Amblit
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.LocalReflectionProbeAmbiance
import app.linkpoint.core.scene.REFLECTION_PROBE_MAX_AMBIANCE
import app.linkpoint.core.scene.REFLECTION_PROBE_MIN_AMBIANCE
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import kotlin.math.abs

/**
 * Dynamic-sky IBL, step 2 — the app side of the Lumiya P3 session-31 splice.
 *
 * Builds the scene's [IndirectLight] from the EnvSample.shIrradiance the core computes per
 * environment sample, and rebuilds it only when the sky actually moved: the quantized
 * fingerprint ([DynamicSH.fingerprint]) covers the SH plus the intensity, mirroring Lumiya's
 * rebuild-on-apply (FilamentEnvironment + its controller). The intensity comes from the
 * ambient ([DynamicSH.iblIntensity]) — the same Lighting.ambient the EnvironmentRenderer
 * already updates from the sample, so the IBL dims at night exactly when the flat ambient
 * does — times the sample sky's probe weight (design §6, E-6 remainder, session 262), so
 * an EEP sky that lowers `reflection_probe_ambiance` dims the probe and the lit materials'
 * amblit additive takes over the same sync. When the camera is inside a decoded Second Life
 * reflection probe (`PARAMS_REFLECTION_PROBE`, 0x90), the probe's `ambiance` further
 * attenuates the indirect light intensity via [IndirectLight.setIntensity] without rebuilding
 * the IndirectLight or skybox cubemap.
 *
 * REFLECTIONS — step 3 of the splice hands this manager the cubemap texture
 * ([ReflectionsManager]) through [update]: the Builder takes it at build time (the Java
 * API has no post-hoc attach — Builder.reflections only), so a new reflections texture
 * forces a rebuild even when the SH fingerprint did not move.
 */
class IndirectLightManager {
    private var indirectLight: IndirectLight? = null
    private var lastShFingerprint: Long? = null
    private var lastReflections: Texture? = null
    private val lastSh = FloatArray(27)
    private var hasSh = false
    private val lastAmbient = FloatArray(3)
    private var hasAmbient = false
    private var lastSkyProbeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST
    private var lastLocalProbeAmbiance: Float = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE
    private var lastAppliedIntensity: Float = -1f

    /** True while a scene IndirectLight is attached (false before the first build / after destroy). */
    val installed: Boolean get() = indirectLight != null

    /** Last local reflection probe ambiance multiplier applied (`1.0` outdoors). */
    val localProbeAmbiance: Float get() = lastLocalProbeAmbiance

    /** Currently bound reflections cubemap texture (local probe or outdoor sky), or null. */
    val boundReflections: Texture? get() = lastReflections

    /** Rebuilds since creation (surfaced as WorldStats.iblRebuilds). */
    var rebuilds: Int = 0
        private set

    /**
     * Applies one environment sample's IBL. Returns true when the IndirectLight was rebuilt
     * (SH fingerprint moved, or the reflections texture changed); false when the existing
     * IndirectLight stood (updating its intensity in-place if only intensity moved).
     */
    fun update(
        engine: Engine,
        scene: Scene,
        sh: FloatArray,
        ambient: FloatArray,
        reflections: Texture? = null,
        probeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST,
        localProbeAmbiance: Float = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE,
    ): Boolean {
        val intensity = resolveEffectiveIblIntensity(ambient, probeScale, localProbeAmbiance)
        if (sh.size >= lastSh.size) {
            System.arraycopy(sh, 0, lastSh, 0, lastSh.size)
            hasSh = true
        }
        lastAmbient[0] = ambient[0]
        lastAmbient[1] = ambient[1]
        lastAmbient[2] = ambient[2]
        hasAmbient = true
        lastSkyProbeScale = probeScale
        lastLocalProbeAmbiance = localProbeAmbiance

        val shFp = DynamicSH.fingerprint(sh, 0f)
        val existing = indirectLight
        if (existing != null && shFp == lastShFingerprint && reflections === lastReflections) {
            if (abs(intensity - lastAppliedIntensity) >= INTENSITY_UPDATE_EPSILON) {
                existing.intensity = intensity
                lastAppliedIntensity = intensity
            }
            return false
        }
        val oldLight = existing
        val builder = IndirectLight.Builder()
            .irradiance(3, sh)
            .intensity(intensity)
        if (reflections != null) builder.reflections(reflections)
        val newLight = builder.build(engine)
        indirectLight = newLight
        scene.indirectLight = newLight
        oldLight?.let { engine.destroyIndirectLight(it) }
        lastShFingerprint = shFp
        lastReflections = reflections
        lastAppliedIntensity = intensity
        rebuilds++
        return true
    }

    /**
     * Swaps the live [IndirectLight]'s reflections cubemap (e.g. entering a ready local probe
     * cubemap or reverting to the outdoor sky cubemap from [ReflectionsManager]) without waiting
     * for the next 1 Hz environment sync. Returns true when [IndirectLight] was rebuilt.
     */
    fun updateReflections(
        engine: Engine,
        scene: Scene,
        reflections: Texture?,
    ): Boolean {
        if (!hasSh || !hasAmbient) return false
        if (indirectLight != null && reflections === lastReflections) return false
        return update(
            engine = engine,
            scene = scene,
            sh = lastSh,
            ambient = lastAmbient,
            reflections = reflections,
            probeScale = lastSkyProbeScale,
            localProbeAmbiance = lastLocalProbeAmbiance,
        )
    }

    /**
     * Smoothly updates the live [IndirectLight] intensity for a changed camera-enclosing
     * reflection probe ambiance without rebuilding the IndirectLight or cubemap.
     * Returns true when Filament's intensity was updated.
     */
    fun updateLocalProbeAmbiance(localProbeAmbiance: Float): Boolean {
        lastLocalProbeAmbiance = localProbeAmbiance
        val existing = indirectLight ?: return false
        if (!hasAmbient) return false
        val intensity = resolveEffectiveIblIntensity(lastAmbient, lastSkyProbeScale, localProbeAmbiance)
        if (abs(intensity - lastAppliedIntensity) < INTENSITY_UPDATE_EPSILON) return false
        existing.intensity = intensity
        lastAppliedIntensity = intensity
        return true
    }

    fun destroy(engine: Engine, scene: Scene) {
        scene.indirectLight = null
        indirectLight?.let { engine.destroyIndirectLight(it) }
        indirectLight = null
        lastShFingerprint = null
        lastReflections = null
        hasSh = false
        hasAmbient = false
        lastAppliedIntensity = -1f
    }

    companion object {
        private const val INTENSITY_UPDATE_EPSILON = 1e-3f

        /**
         * Resolves effective Filament IBL intensity by scaling the sky-derived intensity
         * ([DynamicSH.iblIntensity]) by the enclosing local reflection probe's [localProbeAmbiance]
         * (`1.0` outdoors, `0.0` inside a dark enclosed probe).
         */
        fun resolveEffectiveIblIntensity(
            ambient: FloatArray,
            probeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST,
            localProbeAmbiance: Float = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE,
        ): Float {
            val base = DynamicSH.iblIntensity(ambient, probeScale)
            val localScale = if (localProbeAmbiance.isFinite()) {
                localProbeAmbiance.coerceIn(REFLECTION_PROBE_MIN_AMBIANCE, REFLECTION_PROBE_MAX_AMBIANCE)
            } else {
                LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE
            }
            return (base * localScale).coerceIn(0f, DynamicSH.IBL_INTENSITY_MAX)
        }
    }
}
