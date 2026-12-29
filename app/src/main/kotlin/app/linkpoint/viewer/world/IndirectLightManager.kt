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
 * Pure-Kotlin state machine backing [IndirectLightManager].
 *
 * Keeps outdoor sky SH (`outdoorSh`) separate from any active indoor local reflection probe SH
 * override (`localProbeSh`) so 1 Hz environment syncs keep outdoor SH fresh without clobbering
 * indoor diffuse irradiance, and exiting a local probe restores outdoor SH immediately without
 * waiting for the next environment sync.
 */
internal class IndirectLightState<T : Any> {
    sealed class UpdateDecision<out T : Any> {
        data object NoOp : UpdateDecision<Nothing>()
        data class UpdateIntensityOnly(val intensity: Float) : UpdateDecision<Nothing>()
        class Rebuild<T : Any>(
            val sh: FloatArray,
            val shFingerprint: Long,
            val intensity: Float,
            val reflections: T?,
        ) : UpdateDecision<T>()
    }

    private val outdoorSh = FloatArray(DynamicSH.SH_COEFFS)
    private var hasOutdoorSh = false
    private var localProbeSh: FloatArray? = null
    private val fromSh = FloatArray(DynamicSH.SH_COEFFS)
    private val blendedSh = FloatArray(DynamicSH.SH_COEFFS)
    private var hasBlendedSh = false
    private var fromReflections: T? = null
    private var targetReflections: T? = null
    private var transitionActive = false
    private var transitionElapsedSeconds = 0f
    private var transitionDurationSeconds = 0f
    private var transitionCrossFadeWeight = 1f
    private val lastAmbient = FloatArray(3)
    private var hasAmbient = false
    private var lastSkyProbeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST
    private var lastLocalProbeAmbiance: Float = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE
    private var lastShFingerprint: Long? = null
    private var lastReflections: T? = null
    private var lastAppliedIntensity: Float = -1f
    private var hasInstalledLight: Boolean = false

    val localProbeAmbiance: Float get() = lastLocalProbeAmbiance
    val boundReflections: T? get() = lastReflections
    val isUsingLocalProbeSh: Boolean get() = localProbeSh != null

    /** True while a temporal SH / specular cross-fade transition is in progress. */
    val isTransitioning: Boolean get() = transitionActive

    /**
     * Specular cross-fade weight (`0f..1f`) across a probe transition window: dips smoothly
     * toward `0f` at the midpoint cubemap handoff and ramps back to `1f` when settled, allowing
     * box-probe specular reflections and global IBL transitions to blend without a single-frame pop.
     */
    val specularCrossFadeWeight: Float get() = transitionCrossFadeWeight

    /** Returns the currently active SH (interpolated during transition, else local probe or outdoor sky SH). */
    fun effectiveSh(): FloatArray? = when {
        transitionActive && hasBlendedSh -> blendedSh
        localProbeSh != null -> localProbeSh
        hasOutdoorSh -> outdoorSh
        else -> null
    }

    /**
     * Plan an environment-sync update from outdoor sky [sh], [ambient], [reflections],
     * [probeScale], and [localProbeAmbiance]. Updates stored outdoor SH without clobbering an
     * active local probe SH override.
     */
    fun planEnvironmentUpdate(
        sh: FloatArray,
        ambient: FloatArray,
        reflections: T?,
        probeScale: Double,
        localProbeAmbiance: Float,
    ): UpdateDecision<T> {
        val intensity = IndirectLightManager.resolveEffectiveIblIntensity(ambient, probeScale, localProbeAmbiance)
        if (sh.size >= outdoorSh.size) {
            sh.copyInto(outdoorSh, destinationOffset = 0, startIndex = 0, endIndex = outdoorSh.size)
            hasOutdoorSh = true
        }
        lastAmbient[0] = ambient[0]
        lastAmbient[1] = ambient[1]
        lastAmbient[2] = ambient[2]
        hasAmbient = true
        lastSkyProbeScale = probeScale
        lastLocalProbeAmbiance = localProbeAmbiance

        val activeSh = if (transitionActive && hasBlendedSh) blendedSh else (localProbeSh ?: sh)
        if (!transitionActive) {
            activeSh.copyInto(blendedSh, destinationOffset = 0, startIndex = 0, endIndex = minOf(activeSh.size, blendedSh.size))
            hasBlendedSh = true
            targetReflections = reflections
        }
        val activeReflections = if (transitionActive) resolveTransitionReflections() else reflections
        return decide(activeSh, intensity, activeReflections)
    }

    /**
     * Plan a reflections/SH swap (entering or updating a local probe, or reverting to outdoor sky
     * cubemap + outdoor sky SH when [shOverride] is `null`).
     *
     * When [transitionSeconds] > 0 and an [IndirectLight] is already installed, smoothly
     * interpolates 3-band SH irradiance from the current active SH to the new target over
     * [transitionSeconds] (driven by [stepTransition]) and cross-fades reflections at the
     * midpoint so neither diffuse nor specular lighting snaps on a single frame.
     * Pass [transitionSeconds] = `0f` for immediate unbind/teardown swaps.
     */
    fun planReflectionsUpdate(
        reflections: T?,
        shOverride: FloatArray? = null,
        transitionSeconds: Float = 0f,
    ): UpdateDecision<T> {
        if (!hasOutdoorSh || !hasAmbient) return UpdateDecision.NoOp
        val sanitizedOverride = sanitizeShOverride(shOverride)
        val targetSh = sanitizedOverride ?: outdoorSh
        val intensity = IndirectLightManager.resolveEffectiveIblIntensity(
            lastAmbient,
            lastSkyProbeScale,
            lastLocalProbeAmbiance,
        )
        val canBlend = transitionSeconds.isFinite() && transitionSeconds > 0f && hasInstalledLight && hasBlendedSh
        if (!canBlend) {
            localProbeSh = sanitizedOverride
            transitionActive = false
            transitionElapsedSeconds = 0f
            transitionDurationSeconds = 0f
            transitionCrossFadeWeight = 1f
            fromReflections = reflections
            targetReflections = reflections
            targetSh.copyInto(blendedSh, destinationOffset = 0, startIndex = 0, endIndex = blendedSh.size)
            hasBlendedSh = true
            return decide(targetSh, intensity, reflections)
        }

        // Snapshot current active SH as the starting point of the new transition.
        blendedSh.copyInto(fromSh, destinationOffset = 0, startIndex = 0, endIndex = fromSh.size)
        fromReflections = lastReflections
        targetReflections = reflections
        localProbeSh = sanitizedOverride
        transitionActive = true
        transitionElapsedSeconds = 0f
        transitionDurationSeconds = transitionSeconds
        transitionCrossFadeWeight = if (fromReflections === targetReflections) 1f else 1f
        return decide(blendedSh, intensity, resolveTransitionReflections())
    }

    /**
     * Advance an active temporal SH + specular cross-fade transition by [dtSeconds].
     * Returns [UpdateDecision.NoOp] when idle or when the quantized SH fingerprint and active
     * reflections cubemap did not move on this step.
     */
    fun stepTransition(dtSeconds: Float): UpdateDecision<T> {
        if (!transitionActive || !hasOutdoorSh || !hasAmbient) return UpdateDecision.NoOp
        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0f, MAX_TRANSITION_DT_SECONDS) else 0f
        if (dt <= 0f) return UpdateDecision.NoOp

        transitionElapsedSeconds += dt
        val rawProgress = if (transitionDurationSeconds > 0f) {
            (transitionElapsedSeconds / transitionDurationSeconds).coerceIn(0f, 1f)
        } else {
            1f
        }
        val smoothT = rawProgress * rawProgress * (3f - 2f * rawProgress)
        val targetSh = localProbeSh ?: outdoorSh
        for (i in 0 until DynamicSH.SH_COEFFS) {
            blendedSh[i] = fromSh[i] + (targetSh[i] - fromSh[i]) * smoothT
        }
        hasBlendedSh = true

        val reflectionsChanged = fromReflections !== targetReflections
        transitionCrossFadeWeight = if (reflectionsChanged) {
            // Smooth V-curve: 1.0 -> 0.0 at midpoint (0.5) -> 1.0 at completion (1.0).
            val distFromMid = abs(2f * smoothT - 1f)
            distFromMid * distFromMid * (3f - 2f * distFromMid)
        } else {
            1f
        }

        val activeReflections = if (rawProgress >= 1f) {
            transitionActive = false
            transitionElapsedSeconds = 0f
            transitionDurationSeconds = 0f
            transitionCrossFadeWeight = 1f
            fromReflections = targetReflections
            targetSh.copyInto(blendedSh, destinationOffset = 0, startIndex = 0, endIndex = blendedSh.size)
            targetReflections
        } else {
            resolveTransitionReflections()
        }

        val intensity = IndirectLightManager.resolveEffectiveIblIntensity(
            lastAmbient,
            lastSkyProbeScale,
            lastLocalProbeAmbiance,
        )
        return decide(blendedSh, intensity, activeReflections)
    }

    /**
     * If any texture in [retiringTextures] is currently held as `fromReflections` or
     * `lastReflections`, immediately snap reflections to `targetReflections` (or [fallbackReflections]
     * if `targetReflections` is also retiring) while keeping SH blending intact.
     */
    fun snapReflectionsIfRetiring(
        retiringTextures: Collection<T>,
        fallbackReflections: T?,
    ): UpdateDecision<T> {
        if (retiringTextures.isEmpty() || !hasOutdoorSh || !hasAmbient) return UpdateDecision.NoOp
        val fromRetiring = fromReflections != null && retiringTextures.any { it === fromReflections }
        val lastRetiring = lastReflections != null && retiringTextures.any { it === lastReflections }
        val targetRetiring = targetReflections != null && retiringTextures.any { it === targetReflections }
        if (!fromRetiring && !lastRetiring && !targetRetiring) return UpdateDecision.NoOp

        val safeTarget = if (targetRetiring) fallbackReflections else targetReflections
        fromReflections = safeTarget
        targetReflections = safeTarget
        if (!transitionActive) {
            transitionCrossFadeWeight = 1f
        }
        val activeSh = if (hasBlendedSh) blendedSh else (localProbeSh ?: outdoorSh)
        val intensity = IndirectLightManager.resolveEffectiveIblIntensity(
            lastAmbient,
            lastSkyProbeScale,
            lastLocalProbeAmbiance,
        )
        return decide(activeSh, intensity, safeTarget)
    }

    private fun resolveTransitionReflections(): T? {
        if (!transitionActive) return targetReflections
        val rawProgress = if (transitionDurationSeconds > 0f) {
            (transitionElapsedSeconds / transitionDurationSeconds).coerceIn(0f, 1f)
        } else {
            1f
        }
        return if (rawProgress < 0.5f) fromReflections else targetReflections
    }

    /**
     * Plan an in-place intensity update when only [localProbeAmbiance] moved.
     * Returns the new intensity to apply, or `null` when no change is needed.
     */
    fun planLocalProbeAmbianceUpdate(localProbeAmbiance: Float): Float? {
        lastLocalProbeAmbiance = localProbeAmbiance
        if (!hasInstalledLight || !hasAmbient) return null
        val intensity = IndirectLightManager.resolveEffectiveIblIntensity(
            lastAmbient,
            lastSkyProbeScale,
            localProbeAmbiance,
        )
        if (abs(intensity - lastAppliedIntensity) < INTENSITY_UPDATE_EPSILON) return null
        return intensity
    }

    fun onLightBuilt(shFingerprint: Long, reflections: T?, intensity: Float) {
        hasInstalledLight = true
        lastShFingerprint = shFingerprint
        lastReflections = reflections
        lastAppliedIntensity = intensity
    }

    fun onIntensityUpdated(intensity: Float) {
        lastAppliedIntensity = intensity
    }

    fun reset() {
        hasInstalledLight = false
        lastShFingerprint = null
        lastReflections = null
        localProbeSh = null
        hasOutdoorSh = false
        hasBlendedSh = false
        fromReflections = null
        targetReflections = null
        transitionActive = false
        transitionElapsedSeconds = 0f
        transitionDurationSeconds = 0f
        transitionCrossFadeWeight = 1f
        hasAmbient = false
        lastAppliedIntensity = -1f
    }

    private fun decide(
        activeSh: FloatArray,
        intensity: Float,
        reflections: T?,
    ): UpdateDecision<T> {
        val shFp = DynamicSH.fingerprint(activeSh, 0f)
        if (hasInstalledLight && shFp == lastShFingerprint && reflections === lastReflections) {
            return if (abs(intensity - lastAppliedIntensity) >= INTENSITY_UPDATE_EPSILON) {
                UpdateDecision.UpdateIntensityOnly(intensity)
            } else {
                UpdateDecision.NoOp
            }
        }
        return UpdateDecision.Rebuild(
            sh = activeSh.copyOf(),
            shFingerprint = shFp,
            intensity = intensity,
            reflections = reflections,
        )
    }

    private fun sanitizeShOverride(shOverride: FloatArray?): FloatArray? {
        if (shOverride == null || shOverride.size < DynamicSH.SH_COEFFS) return null
        for (i in 0 until DynamicSH.SH_COEFFS) {
            if (!shOverride[i].isFinite()) return null
        }
        return shOverride.copyOf(DynamicSH.SH_COEFFS)
    }

    companion object {
        const val DEFAULT_TRANSITION_DURATION_SECONDS = 0.35f
        private const val MAX_TRANSITION_DT_SECONDS = 0.5f
        private const val INTENSITY_UPDATE_EPSILON = 1e-3f
    }
}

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
    private val state = IndirectLightState<Texture>()

    /** True while a scene IndirectLight is attached (false before the first build / after destroy). */
    val installed: Boolean get() = indirectLight != null

    /** Last local reflection probe ambiance multiplier applied (`1.0` outdoors). */
    val localProbeAmbiance: Float get() = state.localProbeAmbiance

    /** Currently bound reflections cubemap texture (local probe or outdoor sky), or null. */
    val boundReflections: Texture? get() = state.boundReflections

    /** True when the live IndirectLight is currently using a local probe SH override. */
    val isUsingLocalProbeSh: Boolean get() = state.isUsingLocalProbeSh

    /** True while a temporal SH / specular cross-fade transition is in progress. */
    val isTransitioning: Boolean get() = state.isTransitioning

    /** Current specular cross-fade weight (`0f..1f`) across a probe transition window. */
    val specularCrossFadeWeight: Float get() = state.specularCrossFadeWeight

    /** Last applied Filament IndirectLight intensity (`0f` before first build). */
    val currentIntensity: Float get() = indirectLight?.intensity ?: 0f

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
    ): Boolean = applyDecision(
        engine = engine,
        scene = scene,
        decision = state.planEnvironmentUpdate(
            sh = sh,
            ambient = ambient,
            reflections = reflections,
            probeScale = probeScale,
            localProbeAmbiance = localProbeAmbiance,
        ),
    )

    /**
     * Swaps the live [IndirectLight]'s reflections cubemap and optional local probe 3-band SH
     * irradiance override (e.g. entering a ready local probe or reverting to the outdoor sky
     * cubemap + outdoor sky SH when [shOverride] is `null`) without waiting for the next 1 Hz
     * environment sync. Returns true when [IndirectLight] was rebuilt.
     */
    fun updateReflections(
        engine: Engine,
        scene: Scene,
        reflections: Texture?,
        shOverride: FloatArray? = null,
        transitionSeconds: Float = 0f,
    ): Boolean = applyDecision(
        engine = engine,
        scene = scene,
        decision = state.planReflectionsUpdate(
            reflections = reflections,
            shOverride = shOverride,
            transitionSeconds = transitionSeconds,
        ),
    )

    /**
     * Advance any in-flight temporal SH + specular cross-fade transition by [dtSeconds].
     * Returns true when [IndirectLight] was rebuilt for the interpolated SH or midpoint cubemap swap.
     */
    fun stepTransition(
        engine: Engine,
        scene: Scene,
        dtSeconds: Float,
    ): Boolean = applyDecision(
        engine = engine,
        scene = scene,
        decision = state.stepTransition(dtSeconds),
    )

    /**
     * Immediately snap reflections away from any texture in [retiringTextures] before deferred
     * destruction so `scene.indirectLight` never references a destroyed cubemap handle.
     */
    fun snapReflectionsIfRetiring(
        engine: Engine,
        scene: Scene,
        retiringTextures: Collection<Texture>,
        fallbackReflections: Texture?,
    ): Boolean = applyDecision(
        engine = engine,
        scene = scene,
        decision = state.snapReflectionsIfRetiring(retiringTextures, fallbackReflections),
    )

    /**
     * Smoothly updates the live [IndirectLight] intensity for a changed camera-enclosing
     * reflection probe ambiance without rebuilding the IndirectLight or cubemap.
     * Returns true when Filament's intensity was updated.
     */
    fun updateLocalProbeAmbiance(localProbeAmbiance: Float): Boolean {
        val nextIntensity = state.planLocalProbeAmbianceUpdate(localProbeAmbiance) ?: return false
        val existing = indirectLight ?: return false
        existing.intensity = nextIntensity
        state.onIntensityUpdated(nextIntensity)
        return true
    }

    fun destroy(engine: Engine, scene: Scene) {
        scene.indirectLight = null
        indirectLight?.let { engine.destroyIndirectLight(it) }
        indirectLight = null
        state.reset()
    }

    private fun applyDecision(
        engine: Engine,
        scene: Scene,
        decision: IndirectLightState.UpdateDecision<Texture>,
    ): Boolean = when (decision) {
        IndirectLightState.UpdateDecision.NoOp -> false

        is IndirectLightState.UpdateDecision.UpdateIntensityOnly -> {
            val existing = indirectLight
            if (existing != null) {
                existing.intensity = decision.intensity
                state.onIntensityUpdated(decision.intensity)
            }
            false
        }

        is IndirectLightState.UpdateDecision.Rebuild -> {
            val oldLight = indirectLight
            val builder = IndirectLight.Builder()
                .irradiance(3, decision.sh)
                .intensity(decision.intensity)
            if (decision.reflections != null) builder.reflections(decision.reflections)
            val newLight = builder.build(engine)
            indirectLight = newLight
            scene.indirectLight = newLight
            oldLight?.let { engine.destroyIndirectLight(it) }
            state.onLightBuilt(
                shFingerprint = decision.shFingerprint,
                reflections = decision.reflections,
                intensity = decision.intensity,
            )
            rebuilds++
            true
        }
    }

    companion object {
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
