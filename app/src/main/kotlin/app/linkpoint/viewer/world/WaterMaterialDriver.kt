package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicCubemap
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.WaterGlint
import app.linkpoint.core.env.resolveEnvironmentMapBind
import app.linkpoint.core.env.resolveWaterNormalBind
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.RefractionMode
import app.linkpoint.core.scene.WaterPrimRefraction
import app.linkpoint.core.scene.WaterPrimRender
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import java.util.UUID

/**
 * Per-sync surface and underwater parameters consumed by [WaterMaterialDriver].
 * Both region water ([EnvironmentRenderer]) and Killer Frost water prims
 * ([WaterPrimRenderer]) populate this contract so every `water.mat` and
 * `underwater.mat` uniform is written in one place.
 */
data class WaterSurfaceParams(
    val fogColorR: Float,
    val fogColorG: Float,
    val fogColorB: Float,
    val fogDensity: Float,
    val fogModifier: Double,
    val fresnelScale: Float,
    val fresnelOffset: Float,
    val timeSeconds: Float,
    val pixelAngle: Float,
    val waterHeight: Float,
    val waveDir1X: Float,
    val waveDir1Y: Float,
    val waveDir2X: Float,
    val waveDir2Y: Float,
    val normalScaleMapX: Float,
    val normalScaleMapY: Float,
    val normalScaleMapZ: Float,
    val normalMapCurrent: UUID,
    val normalMapNext: UUID = normalMapCurrent,
    val waterBlend: Float = 0f,
    val blurMultiplier: Double,
    val refractionAbove: Float,
    val refractionBelow: Float,
    val refractionMode: RefractionMode? = null,
    val refractionDepth: Float? = null,
    val dispersion: Float? = null,
    val turbulence: Float = 0f,
    val dynamicWaves: Boolean = true,
    val caustics: Float = 0f,
    val volumetricLighting: Boolean = false,
    val displacers: List<WaterPrimRender.DisplacerCutGeometry> = emptyList(),
    val displacerTarget: DisplacerCut,
)

/**
 * Shared Filament material driver for a single water plane (region water or a
 * Killer Frost water prim). Owns one `water.mat` instance and one
 * `underwater.mat` instance, tracks all sampler bindings (`uNormalMap`,
 * `uNormalMap2`, `uEnvironmentMap`, `uRefractionMap`), writes all shared
 * surface and underwater uniforms, and swaps the entity's material instance
 * when the camera crosses the water plane.
 */
class WaterMaterialDriver(
    private val engine: Engine,
    private val materials: Materials,
    private val gpuTextures: GpuTextures,
    initialEnvironmentMap: Texture? = null,
    initialRefractionMap: Texture? = null,
) {
    /** Above-water surface material instance (`materials/water.mat`). */
    val waterMi: MaterialInstance = materials.water.createInstance()

    /** Underwater surface material instance (`materials/underwater.mat`). */
    private val underwaterMi: MaterialInstance = materials.underwater.createInstance()

    /** Pure-Kotlin per-frame animation state (cached refraction parameters, water level, underwater swap). */
    private val frameState = WaterFrameAnimationState()

    val isUnderwater: Boolean get() = frameState.underwaterApplied

    /** Normal-map ids/textures currently bound to `uNormalMap` / `uNormalMap2`. */
    private var appliedNormalMap: UUID? = null
    private var appliedNormalMapTex: Texture? = null
    private var appliedNormalMap2: UUID? = null
    private var appliedNormalMap2Tex: Texture? = null
    private var normalMapEnabled = false

    /** Reflections cubemap currently bound to `uEnvironmentMap` (identity-gated). */
    private var appliedEnvironmentMap: Texture? = null

    /** Refraction texture currently bound to `uRefractionMap` (identity-gated). */
    private var appliedRefractionMap: Texture? = null

    init {
        // Wave tables from the web renderer (WATER_WAVES in sky.ts).
        waterMi.setParameter("uFrequency", 17.951958f, 12.566371f, 8.975979f, 15.707963f)
        waterMi.setParameter("uPhase", 1.73f, 0.64f, 1.27f, 0.9f)
        waterMi.setParameter("uAmplitude", 0.5f, 0.5f, 0.3f, 0.4f)
        waterMi.setParameter("uDirection01", 1f, 0.3f, 0.4f, 0.75f)
        waterMi.setParameter("uDirection23", -0.5f, 0.7f, 0.63f, -0.3f)
        waterMi.setParameter("uNormalScale", 0.06f)
        waterMi.setParameter("uSunUp", 1f)
        // Normal-map path: bound white until the first fetch lands; uUseNormalMap
        // flips to 1 in update() once the resolved map has uploaded.
        waterMi.setParameter("uNormalMap", materials.white, materials.sampler)
        waterMi.setParameter("uNormalMap2", materials.white, materials.sampler)
        waterMi.setParameter("uUseNormalMap", 0f)
        waterMi.setParameter("uWaterBlend", 0f)
        // Reflection env: white cubemap placeholder until the reflections cubemap binds.
        waterMi.setParameter("uEnvironmentMap", materials.whiteCubemap, materials.sampler)
        waterMi.setParameter("uUseEnvironmentMap", 0f)
        // Screen-space refraction: white placeholder + analytic path until the first bind lands.
        waterMi.setParameter("uRefractionMap", materials.white, materials.clampLinearSampler)
        waterMi.setParameter("uUseRefraction", 0f)
        waterMi.setParameter("uRefractionOffset", 0f)
        waterMi.setParameter("uRefractionEta", 0f)
        waterMi.setParameter("uRefractionDispersion", 0f)
        waterMi.setParameter("uRefractionDepth", 1f)
        // Explicit matc defaults so neither region water nor prim water relies on
        // unconfirmed matc reflection defaults.
        waterMi.setParameter("uDynamicWaves", 1f)
        waterMi.setParameter("uTurbulence", 0f)
        waterMi.setParameter("uCaustics", 0f)
        waterMi.setParameter("uDisplacerCount", 0f)
        underwaterMi.setParameter("uLightDir", 0f, 0f, 1f)
        underwaterMi.setParameter("uVolumetric", 0f)
        // Seed active cubemap and refraction textures for instances created mid-session.
        bindEnvironmentMap(initialEnvironmentMap)
        bindRefractionMap(initialRefractionMap)
    }

    /**
     * Identity-gated reflections cubemap bind (`uEnvironmentMap` + `uUseEnvironmentMap`).
     * A null texture restores the white cubemap placeholder and disables the env-map path.
     */
    fun bindEnvironmentMap(texture: Texture?) {
        val bind = resolveEnvironmentMapBind(texture, appliedEnvironmentMap)
        if (!bind.changed) return
        if (bind.texture != null) {
            waterMi.setParameter("uEnvironmentMap", bind.texture, materials.sampler)
        } else {
            waterMi.setParameter("uEnvironmentMap", materials.whiteCubemap, materials.sampler)
        }
        waterMi.setParameter("uUseEnvironmentMap", if (bind.useEnvironmentMap) 1f else 0f)
        appliedEnvironmentMap = texture
    }

    /**
     * Identity-gated screen-space refraction texture bind (`uRefractionMap` + `uUseRefraction`).
     * Always binds with [Materials.clampLinearSampler] so non-mipmapped offscreen targets
     * never sample mipmaps or wrap across screen edges.
     */
    fun bindRefractionMap(texture: Texture?) {
        val bind = resolveEnvironmentMapBind(texture, appliedRefractionMap)
        if (!bind.changed) return
        if (bind.texture != null) {
            waterMi.setParameter("uRefractionMap", bind.texture, materials.clampLinearSampler)
        } else {
            waterMi.setParameter("uRefractionMap", materials.white, materials.clampLinearSampler)
        }
        waterMi.setParameter("uUseRefraction", if (bind.useEnvironmentMap) 1f else 0f)
        appliedRefractionMap = texture
    }

    /**
     * Push all `water.mat` and `underwater.mat` uniforms for this sync, bind
     * normal maps via [resolveWaterNormalBind], and swap [entity]'s material
     * instance between [waterMi] and [underwaterMi] when [wantUnderwater] changes.
     */
    fun update(
        entity: Int,
        sample: EnvSample,
        camera: FloatArray,
        params: WaterSurfaceParams,
        wantUnderwater: Boolean,
    ) {
        val st = sample.state
        setAtmosphereUniforms(waterMi, sample)
        waterMi.setParameter("uFogColor", params.fogColorR, params.fogColorG, params.fogColorB)
        waterMi.setParameter("uFogDensity", params.fogDensity)
        waterMi.setParameter("uFresnelScale", params.fresnelScale)
        waterMi.setParameter("uFresnelOffset", params.fresnelOffset)
        val ld0 = st.lightDirection[0].toFloat()
        val ld1 = st.lightDirection[1].toFloat()
        val ld2 = st.lightDirection[2].toFloat()
        waterMi.setParameter("uLightDir", ld0, ld1, ld2)
        val lc0 = st.lightDiffuse[0].toFloat()
        val lc1 = st.lightDiffuse[1].toFloat()
        val lc2 = st.lightDiffuse[2].toFloat()
        waterMi.setParameter("uLightColor", lc0, lc1, lc2)
        val am = if (st.sunUp) st.sunAmbient else st.moonAmbient
        val am0 = am[0].toFloat()
        val am1 = am[1].toFloat()
        val am2 = am[2].toFloat()
        waterMi.setParameter("uSurfaceAmbient", am0, am1, am2)
        waterMi.setParameter("uCameraPos", camera[0], camera[1], camera[2])
        waterMi.setParameter("uTime", params.timeSeconds)
        waterMi.setParameter("uPixelAngle", params.pixelAngle)
        waterMi.setParameter("uWaterHeight", params.waterHeight)
        materials.applyDisplacers(
            waterMi,
            WaterPrimRender.cutsForLevel(params.displacers, params.waterHeight, params.displacerTarget),
        )
        waterMi.setParameter("uWaveDir1", params.waveDir1X, params.waveDir1Y)
        waterMi.setParameter("uWaveDir2", params.waveDir2X, params.waveDir2Y)
        waterMi.setParameter("uNormalScaleMap", params.normalScaleMapX, params.normalScaleMapY, params.normalScaleMapZ)
        waterMi.setParameter("uWaterBlend", params.waterBlend)
        waterMi.setParameter("uTurbulence", params.turbulence)
        waterMi.setParameter("uDynamicWaves", if (params.dynamicWaves) 1f else 0f)
        waterMi.setParameter("uCaustics", params.caustics)
        bindNormalMaps(params.normalMapCurrent, params.normalMapNext)

        val rough = WaterGlint.glintRoughness(params.blurMultiplier)
        waterMi.setParameter("uRoughness", rough.toFloat())
        waterMi.setParameter("uReflectionLod", WaterGlint.probeLod(rough, DynamicCubemap.levelsFor()).toFloat())
        val spec = WaterGlint.waterSpecular(st.lightDiffuse, st.lightDirection)
        waterMi.setParameter("uSpecular", spec[0].toFloat(), spec[1].toFloat(), spec[2].toFloat())

        val eyeBelowWater = camera[2] < params.waterHeight
        val refraction = WaterPrimRefraction.resolve(
            params.refractionAbove,
            params.refractionBelow,
            params.refractionMode,
            params.refractionDepth,
            params.dispersion,
            eyeBelowWater,
        )
        waterMi.setParameter("uRefractionOffset", refraction.offsetScale)
        waterMi.setParameter("uRefractionEta", refraction.eta ?: 0f)
        waterMi.setParameter("uRefractionDispersion", refraction.dispersion)
        waterMi.setParameter("uRefractionDepth", refraction.depthMeters)

        // All 9 underwater.mat uniforms ride every sync so the swap never shows stale values.
        underwaterMi.setParameter("uFogColor", params.fogColorR, params.fogColorG, params.fogColorB)
        underwaterMi.setParameter(
            "uFogDensity",
            WaterFog.modifiedWaterFogDensity(params.fogDensity.toDouble(), params.fogModifier, true).toFloat(),
        )
        underwaterMi.setParameter("uFogKS", WaterFog.waterFogKS(st.lightDirection[2]).toFloat())
        underwaterMi.setParameter("uWaterHeight", params.waterHeight)
        underwaterMi.setParameter("uCameraPos", camera[0], camera[1], camera[2])
        underwaterMi.setParameter("uSurfaceAmbient", am0, am1, am2)
        underwaterMi.setParameter("uLightColor", lc0, lc1, lc2)
        underwaterMi.setParameter("uLightDir", ld0, ld1, ld2)
        underwaterMi.setParameter("uVolumetric", if (params.volumetricLighting) 1f else 0f)

        if (wantUnderwater != frameState.underwaterApplied) {
            swapMaterialInstance(entity, wantUnderwater)
        }
        frameState.recordSync(
            waterHeight = params.waterHeight,
            refractionAbove = params.refractionAbove,
            refractionBelow = params.refractionBelow,
            refractionMode = params.refractionMode,
            refractionDepth = params.refractionDepth,
            dispersion = params.dispersion,
            eyeBelowWater = eyeBelowWater,
            underwaterApplied = wantUnderwater,
        )
    }

    /**
     * Lightweight per-frame uniform tick: updates `uCameraPos` and `uTime` on
     * [waterMi], updates `uCameraPos` on [underwaterMi], refreshes refraction
     * uniforms when the camera crosses the water plane, and swaps [entity]
     * between [waterMi] and [underwaterMi] when [wantUnderwater] changes.
     * Safely no-ops before the first [update] call and allocates nothing on the heap.
     */
    fun updateFrame(
        entity: Int,
        camera: FloatArray,
        timeSeconds: Float,
        waterHeight: Float = frameState.waterHeight,
        wantUnderwater: Boolean,
    ) {
        if (!frameState.hasParams) return
        frameState.applyFrame(
            cameraX = camera[0],
            cameraY = camera[1],
            cameraZ = camera[2],
            timeSeconds = timeSeconds,
            waterHeight = waterHeight,
            wantUnderwater = wantUnderwater,
            onWaterUniforms = { camX, camY, camZ, time ->
                waterMi.setParameter("uCameraPos", camX, camY, camZ)
                waterMi.setParameter("uTime", time)
            },
            onUnderwaterCameraPos = { camX, camY, camZ ->
                underwaterMi.setParameter("uCameraPos", camX, camY, camZ)
            },
            onWaterHeightChanged = { resolvedHeight ->
                waterMi.setParameter("uWaterHeight", resolvedHeight)
                underwaterMi.setParameter("uWaterHeight", resolvedHeight)
            },
            onRefractionChanged = { offsetScale, eta, dispersion, depthMeters ->
                waterMi.setParameter("uRefractionOffset", offsetScale)
                waterMi.setParameter("uRefractionEta", eta)
                waterMi.setParameter("uRefractionDispersion", dispersion)
                waterMi.setParameter("uRefractionDepth", depthMeters)
            },
            onSwapMaterial = { underwater ->
                swapMaterialInstance(entity, underwater)
            },
        )
    }

    private fun swapMaterialInstance(entity: Int, underwater: Boolean) {
        val inst = engine.renderableManager.getInstance(entity)
        if (inst != 0) {
            engine.renderableManager.setMaterialInstanceAt(inst, 0, if (underwater) underwaterMi else waterMi)
        }
    }

    /** Readiness-gated normal-map bind via [resolveWaterNormalBind] (supports both cross-fades and single-map prims). */
    private fun bindNormalMaps(currentId: UUID, nextId: UUID) {
        val curFetched = gpuTextures.get(currentId)
        val nxt = if (nextId != currentId) gpuTextures.get(nextId) else curFetched
        val cur = if (nextId != currentId) gpuTextures.peekResident(currentId) else nxt
        val bind = resolveWaterNormalBind(currentId, nextId, cur != null, nxt != null)
        if (bind.useNormalMap) {
            val curTex = cur!!.texture
            val nxtTex = (nxt ?: cur).texture
            if (appliedNormalMap != bind.currentId || appliedNormalMapTex !== curTex) {
                waterMi.setParameter("uNormalMap", curTex, materials.sampler)
                appliedNormalMap = bind.currentId
                appliedNormalMapTex = curTex
            }
            if (appliedNormalMap2 != bind.nextId || appliedNormalMap2Tex !== nxtTex) {
                waterMi.setParameter("uNormalMap2", nxtTex, materials.sampler)
                appliedNormalMap2 = bind.nextId
                appliedNormalMap2Tex = nxtTex
            }
            if (!normalMapEnabled) {
                waterMi.setParameter("uUseNormalMap", 1f)
                normalMapEnabled = true
            }
        } else if (normalMapEnabled) {
            waterMi.setParameter("uNormalMap", materials.white, materials.sampler)
            waterMi.setParameter("uNormalMap2", materials.white, materials.sampler)
            waterMi.setParameter("uUseNormalMap", 0f)
            normalMapEnabled = false
            appliedNormalMap = null
            appliedNormalMapTex = null
            appliedNormalMap2 = null
            appliedNormalMap2Tex = null
        }
    }

    /** Record all texture UUIDs currently bound to water normal-map samplers. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        appliedNormalMap?.let { out += it }
        appliedNormalMap2?.let { out += it }
    }

    /** Rebind `uNormalMap` and `uNormalMap2` using the updated [Materials.sampler]. */
    fun rebindNormalMapSamplers() {
        if (safeMaterialNativeObject(waterMi) == 0L) return
        rebindWaterNormalMapSlots(
            normalMapTex = appliedNormalMapTex,
            normalMap2Tex = appliedNormalMap2Tex,
            fallbackTexture = materials.white,
            isTextureAlive = { safeTextureNativeObject(it) != 0L },
            bindNormalMap = { tex -> waterMi.setParameter("uNormalMap", tex, materials.sampler) },
            bindNormalMap2 = { tex -> waterMi.setParameter("uNormalMap2", tex, materials.sampler) },
        )
    }

    /** Rebind or safely unbind normal-map samplers referencing [oldTexture] before Filament destroys it. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        if (appliedNormalMapTex === oldTexture || appliedNormalMap2Tex === oldTexture) {
            val target = replacement ?: materials.white
            if (appliedNormalMapTex === oldTexture) {
                waterMi.setParameter("uNormalMap", target, materials.sampler)
                appliedNormalMapTex = replacement
                if (replacement == null) appliedNormalMap = null
            }
            if (appliedNormalMap2Tex === oldTexture) {
                waterMi.setParameter("uNormalMap2", target, materials.sampler)
                appliedNormalMap2Tex = replacement
                if (replacement == null) appliedNormalMap2 = null
            }
            if (replacement == null && normalMapEnabled) {
                waterMi.setParameter("uUseNormalMap", 0f)
                normalMapEnabled = false
            }
        }
    }

    /** Destroy both `water.mat` and `underwater.mat` material instances cleanly. */
    fun destroy() {
        engine.destroyMaterialInstance(waterMi)
        engine.destroyMaterialInstance(underwaterMi)
    }
}

internal fun <T : Any> rebindWaterNormalMapSlots(
    normalMapTex: T?,
    normalMap2Tex: T?,
    fallbackTexture: T,
    isTextureAlive: (T) -> Boolean = { true },
    bindNormalMap: (T) -> Unit,
    bindNormalMap2: (T) -> Unit,
) {
    bindNormalMap(normalMapTex?.takeIf(isTextureAlive) ?: fallbackTexture)
    bindNormalMap2(normalMap2Tex?.takeIf(isTextureAlive) ?: fallbackTexture)
}

/**
 * Pure-Kotlin per-frame animation state for [WaterMaterialDriver]: caches the
 * latest 1 Hz refraction parameters and water level, drives allocation-free
 * per-frame `uCameraPos`/`uTime` updates, refreshes refraction uniforms only
 * when the camera crosses the water plane, and tracks the active material
 * variant (`water.mat` vs `underwater.mat`).
 */
internal class WaterFrameAnimationState {
    var hasParams: Boolean = false
        private set
    var waterHeight: Float = 0f
        private set
    var underwaterApplied: Boolean = false
        private set
    var lastRefractionEyeBelow: Boolean = false
        private set

    private var refractionAbove: Float = 0f
    private var refractionBelow: Float = 0f
    private var refractionMode: RefractionMode? = null
    private var refractionDepth: Float? = null
    private var dispersion: Float? = null
    private var refractionInitialized: Boolean = false

    fun recordSync(
        waterHeight: Float,
        refractionAbove: Float,
        refractionBelow: Float,
        refractionMode: RefractionMode?,
        refractionDepth: Float?,
        dispersion: Float?,
        eyeBelowWater: Boolean,
        underwaterApplied: Boolean,
    ) {
        this.hasParams = true
        this.waterHeight = waterHeight
        this.refractionAbove = refractionAbove
        this.refractionBelow = refractionBelow
        this.refractionMode = refractionMode
        this.refractionDepth = refractionDepth
        this.dispersion = dispersion
        this.lastRefractionEyeBelow = eyeBelowWater
        this.refractionInitialized = true
        this.underwaterApplied = underwaterApplied
    }

    inline fun applyFrame(
        cameraX: Float,
        cameraY: Float,
        cameraZ: Float,
        timeSeconds: Float,
        waterHeight: Float = this.waterHeight,
        wantUnderwater: Boolean,
        onWaterUniforms: (camX: Float, camY: Float, camZ: Float, timeSeconds: Float) -> Unit,
        onUnderwaterCameraPos: (camX: Float, camY: Float, camZ: Float) -> Unit,
        onWaterHeightChanged: (waterHeight: Float) -> Unit = {},
        onRefractionChanged: (offsetScale: Float, eta: Float, dispersion: Float, depthMeters: Float) -> Unit,
        onSwapMaterial: (underwater: Boolean) -> Unit,
    ) {
        if (!hasParams) return
        onWaterUniforms(cameraX, cameraY, cameraZ, timeSeconds)
        onUnderwaterCameraPos(cameraX, cameraY, cameraZ)
        if (waterHeight != this.waterHeight) {
            this.waterHeight = waterHeight
            onWaterHeightChanged(waterHeight)
        }
        val eyeBelowWater = cameraZ < waterHeight
        if (!refractionInitialized || eyeBelowWater != lastRefractionEyeBelow) {
            lastRefractionEyeBelow = eyeBelowWater
            refractionInitialized = true
            val resolvedMode = refractionMode ?: RefractionMode.SIMPLE
            val offsetScale = (if (eyeBelowWater) refractionBelow else refractionAbove).coerceIn(0f, 3f)
            val depthMeters = (refractionDepth ?: WaterPrimRefraction.DEFAULT_DEPTH_METERS).coerceIn(0.1f, 50f)
            val resolvedDispersion = (dispersion ?: 0f).coerceIn(0f, 1f)
            val eta = if (resolvedMode == RefractionMode.IOR) {
                if (eyeBelowWater) WaterPrimRefraction.IOR else 1f / WaterPrimRefraction.IOR
            } else {
                0f
            }
            onRefractionChanged(offsetScale, eta, resolvedDispersion, depthMeters)
        }
        if (wantUnderwater != underwaterApplied) {
            underwaterApplied = wantUnderwater
            onSwapMaterial(wantUnderwater)
        }
    }
}
