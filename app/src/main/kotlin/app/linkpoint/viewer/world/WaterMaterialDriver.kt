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
    val snellStrength: Float = 0f,
    val meniscusFactor: Float = 0f,
    val skyZenithR: Float = 0f,
    val skyZenithG: Float = 0f,
    val skyZenithB: Float = 0f,
    val shoreFadeDepth: Float = WaterMaterialDriver.DEFAULT_SHORE_FADE_DEPTH_METERS,
    val shoreFoamDepth: Float = WaterMaterialDriver.DEFAULT_SHORE_FOAM_DEPTH_METERS,
    val shoreFoamStrength: Float = WaterMaterialDriver.DEFAULT_SHORE_FOAM_STRENGTH,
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
    initialRefractionDepthMap: Texture? = null,
) {
    /** Above-water surface material instance (`materials/water.mat`). */
    val waterMi: MaterialInstance = materials.water.createInstance()

    /** Optional directional shadow-receiving surface material instance (`materials/water_lit.mat`, Standard/High tiers). */
    private var waterLitMi: MaterialInstance? = materials.waterLit?.createInstance()

    /** Pure-Kotlin directional shadow switching state (`water.mat` vs `water_lit.mat` and `receiveShadows`). */
    private val shadowState = WaterShadowSwitchState(hasLitMaterial = waterLitMi != null)

    /** Currently active above-water material instance (`water_lit.mat` when receiving shadows, else `water.mat`). */
    val activeAboveWaterMi: MaterialInstance
        get() {
            val litMi = waterLitMi
            return if (shadowState.useLitWater && litMi != null) litMi else waterMi
        }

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

    /** Sampleable refraction depth texture currently bound to `uRefractionDepthMap` (identity-gated). */
    private var appliedRefractionDepthMap: Texture? = null

    /** Local interactive ripple slope texture currently bound to `uRippleMap` (identity-gated). */
    private var appliedRippleMap: Texture? = null
    private var rippleMapActive: Boolean = false
    private var appliedRippleCenterX: Float = 0f
    private var appliedRippleCenterY: Float = 0f
    private var appliedRippleInvWorldSize: Float = 0f
    private var appliedRippleStrength: Float = 0f
    private var appliedMeniscusFactor: Float = -1f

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
        waterMi.setParameter("uRefractionDepthMap", materials.white, materials.shadowMapSampler)
        waterMi.setParameter("uUseRefraction", 0f)
        waterMi.setParameter("uUseRefractionDepth", 0f)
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
        waterMi.setParameter("uRippleMap", materials.white, materials.clampLinearSampler)
        waterMi.setParameter("uRippleBounds", 0f, 0f, 0f, 0f)
        waterMi.setParameter("uUseRippleMap", 0f)
        waterMi.setParameter("uMeniscusFactor", 0f)
        waterMi.setParameter("uShoreFadeDepth", DEFAULT_SHORE_FADE_DEPTH_METERS)
        waterMi.setParameter("uShoreFoamDepth", DEFAULT_SHORE_FOAM_DEPTH_METERS)
        waterMi.setParameter("uShoreFoamStrength", DEFAULT_SHORE_FOAM_STRENGTH)
        waterLitMi?.let { initSurfaceDefaults(it) }
        underwaterMi.setParameter("uLightDir", 0f, 0f, 1f)
        underwaterMi.setParameter("uVolumetric", 0f)
        underwaterMi.setParameter("uSnellStrength", 0f)
        underwaterMi.setParameter("uMeniscusFactor", 0f)
        underwaterMi.setParameter("uSkyZenithColor", 0f, 0f, 0f)
        appliedMeniscusFactor = 0f
        // Seed active cubemap and refraction textures for instances created mid-session.
        bindEnvironmentMap(initialEnvironmentMap)
        bindRefractionMap(initialRefractionMap, initialRefractionDepthMap)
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
            waterLitMi?.setParameter("uEnvironmentMap", bind.texture, materials.sampler)
        } else {
            waterMi.setParameter("uEnvironmentMap", materials.whiteCubemap, materials.sampler)
            waterLitMi?.setParameter("uEnvironmentMap", materials.whiteCubemap, materials.sampler)
        }
        val useFlag = if (bind.useEnvironmentMap) 1f else 0f
        waterMi.setParameter("uUseEnvironmentMap", useFlag)
        waterLitMi?.setParameter("uUseEnvironmentMap", useFlag)
        appliedEnvironmentMap = texture
    }

    /**
     * Identity-gated screen-space refraction color and depth texture bind
     * (`uRefractionMap` + `uUseRefraction`, `uRefractionDepthMap` + `uUseRefractionDepth`).
     * Always binds color with [Materials.clampLinearSampler] and depth with
     * [Materials.shadowMapSampler] (`NEAREST` + `CLAMP_TO_EDGE` for OpenGL ES 3.0 / Vulkan
     * `DEPTH24` compatibility). Passing a `null` color texture unbinds both color and depth.
     */
    fun bindRefractionMap(texture: Texture?, depthTexture: Texture? = null) {
        val bind = resolveRefractionTextureBind(
            requestedColor = texture,
            appliedColor = appliedRefractionMap,
            requestedDepth = depthTexture,
            appliedDepth = appliedRefractionDepthMap,
        )
        if (bind.colorChanged) {
            if (bind.colorTexture != null) {
                waterMi.setParameter("uRefractionMap", bind.colorTexture, materials.clampLinearSampler)
                waterLitMi?.setParameter("uRefractionMap", bind.colorTexture, materials.clampLinearSampler)
            } else {
                waterMi.setParameter("uRefractionMap", materials.white, materials.clampLinearSampler)
                waterLitMi?.setParameter("uRefractionMap", materials.white, materials.clampLinearSampler)
            }
            val useRefractionFlag = if (bind.useRefraction) 1f else 0f
            waterMi.setParameter("uUseRefraction", useRefractionFlag)
            waterLitMi?.setParameter("uUseRefraction", useRefractionFlag)
            appliedRefractionMap = bind.colorTexture
        }
        if (bind.depthChanged) {
            if (bind.depthTexture != null) {
                waterMi.setParameter("uRefractionDepthMap", bind.depthTexture, materials.shadowMapSampler)
                waterLitMi?.setParameter("uRefractionDepthMap", bind.depthTexture, materials.shadowMapSampler)
            } else {
                waterMi.setParameter("uRefractionDepthMap", materials.white, materials.shadowMapSampler)
                waterLitMi?.setParameter("uRefractionDepthMap", materials.white, materials.shadowMapSampler)
            }
            val useDepthFlag = if (bind.useRefractionDepth) 1f else 0f
            waterMi.setParameter("uUseRefractionDepth", useDepthFlag)
            waterLitMi?.setParameter("uUseRefractionDepth", useDepthFlag)
            appliedRefractionDepthMap = bind.depthTexture
        }
    }

    /**
     * Binds or unbinds the local interactive 2D ripple slope texture (`uRippleMap`, `uRippleBounds`,
     * `uUseRippleMap`). Passing `null` or non-positive [strength]/[invWorldSize] restores the white
     * placeholder and disables the shader fetch with zero cost.
     */
    fun bindRippleField(
        texture: Texture?,
        centerX: Float,
        centerY: Float,
        invWorldSize: Float,
        strength: Float,
    ) {
        val enable = texture != null && strength > 0.001f && invWorldSize > 0f
        if (enable) {
            if (appliedRippleMap !== texture) {
                waterMi.setParameter("uRippleMap", texture, materials.clampLinearSampler)
                waterLitMi?.setParameter("uRippleMap", texture, materials.clampLinearSampler)
                appliedRippleMap = texture
            }
            waterMi.setParameter("uRippleBounds", centerX, centerY, invWorldSize, strength)
            waterLitMi?.setParameter("uRippleBounds", centerX, centerY, invWorldSize, strength)
            appliedRippleCenterX = centerX
            appliedRippleCenterY = centerY
            appliedRippleInvWorldSize = invWorldSize
            appliedRippleStrength = strength
            if (!rippleMapActive) {
                waterMi.setParameter("uUseRippleMap", 1f)
                waterLitMi?.setParameter("uUseRippleMap", 1f)
                rippleMapActive = true
            }
        } else {
            if (appliedRippleMap != null) {
                waterMi.setParameter("uRippleMap", materials.white, materials.clampLinearSampler)
                waterLitMi?.setParameter("uRippleMap", materials.white, materials.clampLinearSampler)
                appliedRippleMap = null
            }
            if (rippleMapActive) {
                waterMi.setParameter("uUseRippleMap", 0f)
                waterLitMi?.setParameter("uUseRippleMap", 0f)
                rippleMapActive = false
            }
            appliedRippleCenterX = 0f
            appliedRippleCenterY = 0f
            appliedRippleInvWorldSize = 0f
            appliedRippleStrength = 0f
        }
    }

    /** Updates the smooth waterline meniscus factor on both `water.mat` and `underwater.mat`. */
    fun setMeniscusFactor(meniscusFactor: Float) {
        val clamped = meniscusFactor.coerceIn(0f, 1f)
        if (kotlin.math.abs(clamped - appliedMeniscusFactor) < 1e-4f) return
        appliedMeniscusFactor = clamped
        waterMi.setParameter("uMeniscusFactor", clamped)
        waterLitMi?.setParameter("uMeniscusFactor", clamped)
        underwaterMi.setParameter("uMeniscusFactor", clamped)
    }

    /**
     * Lazily create and hydrate [waterLitMi] when [Materials.waterLit] becomes available mid-session
     * (e.g. after a runtime `CONSTRAINED` -> `STANDARD`/`HIGH_END` tier upgrade). Initializes surface
     * defaults, replays all active sampler bindings, ripple bounds, and meniscus factor, re-evaluates
     * [shadowState], and updates Filament's `RenderableManager` when shadow reception activates.
     *
     * Must run on the Filament main thread. Returns `true` when [waterLitMi] was newly created.
     */
    fun attachLitMaterialIfAvailable(entity: Int): Boolean {
        if (waterLitMi != null) return false
        val litMat = materials.waterLit ?: return false
        val litMi = litMat.createInstance()
        waterLitMi = litMi
        initSurfaceDefaults(litMi)

        val normalTex = appliedNormalMapTex?.takeIf { safeTextureNativeObject(it) != 0L }
        val normalTex2 = appliedNormalMap2Tex?.takeIf { safeTextureNativeObject(it) != 0L }
        if (normalMapEnabled && normalTex != null) {
            litMi.setParameter("uNormalMap", normalTex, materials.sampler)
            litMi.setParameter("uNormalMap2", normalTex2 ?: normalTex, materials.sampler)
            litMi.setParameter("uUseNormalMap", 1f)
        }
        appliedEnvironmentMap?.takeIf { safeTextureNativeObject(it) != 0L }?.let { envTex ->
            litMi.setParameter("uEnvironmentMap", envTex, materials.sampler)
            litMi.setParameter("uUseEnvironmentMap", 1f)
        }
        val refractionColor = appliedRefractionMap?.takeIf { safeTextureNativeObject(it) != 0L }
        if (refractionColor != null) {
            litMi.setParameter("uRefractionMap", refractionColor, materials.clampLinearSampler)
            litMi.setParameter("uUseRefraction", 1f)
            appliedRefractionDepthMap?.takeIf { safeTextureNativeObject(it) != 0L }?.let { depthTex ->
                litMi.setParameter("uRefractionDepthMap", depthTex, materials.shadowMapSampler)
                litMi.setParameter("uUseRefractionDepth", 1f)
            }
        }
        val rippleTex = appliedRippleMap?.takeIf { safeTextureNativeObject(it) != 0L }
        if (rippleMapActive && rippleTex != null) {
            litMi.setParameter("uRippleMap", rippleTex, materials.clampLinearSampler)
            litMi.setParameter(
                "uRippleBounds",
                appliedRippleCenterX,
                appliedRippleCenterY,
                appliedRippleInvWorldSize,
                appliedRippleStrength,
            )
            litMi.setParameter("uUseRippleMap", 1f)
        }
        if (appliedMeniscusFactor >= 0f) {
            litMi.setParameter("uMeniscusFactor", appliedMeniscusFactor)
        }

        val decision = shadowState.updateLitMaterialAvailability(
            hasLitMaterial = true,
            isUnderwater = frameState.underwaterApplied,
        )
        applyShadowDecision(entity, decision)
        return true
    }

    /**
     * Enable or disable Filament directional CSM shadow reception on [entity].
     * When enabled (and `water_lit.mat` is loaded), switches the above-water surface to [waterLitMi]
     * and sets `RenderableManager.setReceiveShadows(inst, true)`. Falls back to unlit [waterMi] with
     * `receiveShadows(false)` otherwise, and keeps underwater rendering on [underwaterMi].
     */
    fun setReceiveShadows(entity: Int, enabled: Boolean) {
        if (enabled && waterLitMi == null && materials.waterLit != null) {
            val _ = attachLitMaterialIfAvailable(entity)
        }
        val decision = shadowState.updateShadowPreference(
            requestedShadows = enabled,
            isUnderwater = frameState.underwaterApplied,
        )
        applyShadowDecision(entity, decision)
    }

    private fun applyShadowDecision(entity: Int, decision: WaterShadowSwitchDecision) {
        if (!decision.changed || entity == 0) return
        val inst = engine.renderableManager.getInstance(entity)
        if (inst != 0) {
            engine.renderableManager.setReceiveShadows(inst, decision.receiveShadows)
            if (!frameState.underwaterApplied) {
                engine.renderableManager.setMaterialInstanceAt(inst, 0, activeAboveWaterMi)
            }
        }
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
        val shoreFadeDepth = params.shoreFadeDepth.coerceAtLeast(0.05f)
        val shoreFoamDepth = params.shoreFoamDepth.coerceAtLeast(0.05f)
        val shoreFoamStrength = params.shoreFoamStrength.coerceIn(0f, 1f)
        waterMi.setParameter("uShoreFadeDepth", shoreFadeDepth)
        waterMi.setParameter("uShoreFoamDepth", shoreFoamDepth)
        waterMi.setParameter("uShoreFoamStrength", shoreFoamStrength)
        waterLitMi?.let { litMi ->
            setAtmosphereUniforms(litMi, sample)
            litMi.setParameter("uFogColor", params.fogColorR, params.fogColorG, params.fogColorB)
            litMi.setParameter("uFogDensity", params.fogDensity)
            litMi.setParameter("uFresnelScale", params.fresnelScale)
            litMi.setParameter("uFresnelOffset", params.fresnelOffset)
            litMi.setParameter("uLightDir", ld0, ld1, ld2)
            litMi.setParameter("uLightColor", lc0, lc1, lc2)
            litMi.setParameter("uSurfaceAmbient", am0, am1, am2)
            litMi.setParameter("uTime", params.timeSeconds)
            litMi.setParameter("uPixelAngle", params.pixelAngle)
            litMi.setParameter("uWaterHeight", params.waterHeight)
            materials.applyDisplacers(
                litMi,
                WaterPrimRender.cutsForLevel(params.displacers, params.waterHeight, params.displacerTarget),
            )
            litMi.setParameter("uWaveDir1", params.waveDir1X, params.waveDir1Y)
            litMi.setParameter("uWaveDir2", params.waveDir2X, params.waveDir2Y)
            litMi.setParameter("uNormalScaleMap", params.normalScaleMapX, params.normalScaleMapY, params.normalScaleMapZ)
            litMi.setParameter("uWaterBlend", params.waterBlend)
            litMi.setParameter("uTurbulence", params.turbulence)
            litMi.setParameter("uDynamicWaves", if (params.dynamicWaves) 1f else 0f)
            litMi.setParameter("uCaustics", params.caustics)
            litMi.setParameter("uRoughness", rough.toFloat())
            litMi.setParameter("uReflectionLod", WaterGlint.probeLod(rough, DynamicCubemap.levelsFor()).toFloat())
            litMi.setParameter("uSpecular", spec[0].toFloat(), spec[1].toFloat(), spec[2].toFloat())
            litMi.setParameter("uRefractionOffset", refraction.offsetScale)
            litMi.setParameter("uRefractionEta", refraction.eta ?: 0f)
            litMi.setParameter("uRefractionDispersion", refraction.dispersion)
            litMi.setParameter("uRefractionDepth", refraction.depthMeters)
            litMi.setParameter("uShoreFadeDepth", shoreFadeDepth)
            litMi.setParameter("uShoreFoamDepth", shoreFoamDepth)
            litMi.setParameter("uShoreFoamStrength", shoreFoamStrength)
        }

        // All 8 underwater.mat uniforms ride every sync so the swap never shows stale values.
        underwaterMi.setParameter("uFogColor", params.fogColorR, params.fogColorG, params.fogColorB)
        underwaterMi.setParameter(
            "uFogDensity",
            WaterFog.modifiedWaterFogDensity(params.fogDensity.toDouble(), params.fogModifier, true).toFloat(),
        )
        underwaterMi.setParameter("uFogKS", WaterFog.waterFogKS(st.lightDirection[2]).toFloat())
        underwaterMi.setParameter("uWaterHeight", params.waterHeight)
        underwaterMi.setParameter("uSurfaceAmbient", am0, am1, am2)
        underwaterMi.setParameter("uLightColor", lc0, lc1, lc2)
        underwaterMi.setParameter("uLightDir", ld0, ld1, ld2)
        underwaterMi.setParameter("uVolumetric", if (params.volumetricLighting) 1f else 0f)
        underwaterMi.setParameter("uSnellStrength", params.snellStrength.coerceIn(0f, 1f))
        underwaterMi.setParameter("uSkyZenithColor", params.skyZenithR, params.skyZenithG, params.skyZenithB)
        setMeniscusFactor(params.meniscusFactor)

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
     * Lightweight per-frame uniform tick: updates `uTime` on [waterMi],
     * refreshes refraction uniforms when the camera crosses the water plane,
     * and swaps [entity] between [waterMi] and [underwaterMi] when
     * [wantUnderwater] changes. Camera position is read per-view in the shaders
     * via Filament's `getWorldCameraPosition()`.
     * Safely no-ops before the first [update] call and allocates nothing on the heap.
     */
    fun updateFrame(
        entity: Int,
        camera: FloatArray,
        timeSeconds: Float,
        waterHeight: Float = frameState.waterHeight,
        wantUnderwater: Boolean,
        meniscusFactor: Float? = null,
    ) {
        if (!frameState.hasParams) return
        if (meniscusFactor != null) {
            setMeniscusFactor(meniscusFactor)
        }
        frameState.applyFrame(
            cameraZ = camera[2],
            timeSeconds = timeSeconds,
            waterHeight = waterHeight,
            wantUnderwater = wantUnderwater,
            onWaterUniforms = { time ->
                waterMi.setParameter("uTime", time)
                waterLitMi?.setParameter("uTime", time)
            },
            onWaterHeightChanged = { resolvedHeight ->
                waterMi.setParameter("uWaterHeight", resolvedHeight)
                waterLitMi?.setParameter("uWaterHeight", resolvedHeight)
                underwaterMi.setParameter("uWaterHeight", resolvedHeight)
            },
            onRefractionChanged = { offsetScale, eta, dispersion, depthMeters ->
                waterMi.setParameter("uRefractionOffset", offsetScale)
                waterMi.setParameter("uRefractionEta", eta)
                waterMi.setParameter("uRefractionDispersion", dispersion)
                waterMi.setParameter("uRefractionDepth", depthMeters)
                waterLitMi?.setParameter("uRefractionOffset", offsetScale)
                waterLitMi?.setParameter("uRefractionEta", eta)
                waterLitMi?.setParameter("uRefractionDispersion", dispersion)
                waterLitMi?.setParameter("uRefractionDepth", depthMeters)
            },
            onSwapMaterial = { underwater ->
                swapMaterialInstance(entity, underwater)
            },
        )
    }

    private fun swapMaterialInstance(entity: Int, underwater: Boolean) {
        val inst = engine.renderableManager.getInstance(entity)
        if (inst != 0) {
            engine.renderableManager.setMaterialInstanceAt(inst, 0, if (underwater) underwaterMi else activeAboveWaterMi)
            engine.renderableManager.setReceiveShadows(inst, shadowState.effectiveReceiveShadows(underwater))
        }
    }

    private fun initSurfaceDefaults(mi: MaterialInstance) {
        mi.setParameter("uFrequency", 17.951958f, 12.566371f, 8.975979f, 15.707963f)
        mi.setParameter("uPhase", 1.73f, 0.64f, 1.27f, 0.9f)
        mi.setParameter("uAmplitude", 0.5f, 0.5f, 0.3f, 0.4f)
        mi.setParameter("uDirection01", 1f, 0.3f, 0.4f, 0.75f)
        mi.setParameter("uDirection23", -0.5f, 0.7f, 0.63f, -0.3f)
        mi.setParameter("uNormalScale", 0.06f)
        mi.setParameter("uSunUp", 1f)
        mi.setParameter("uNormalMap", materials.white, materials.sampler)
        mi.setParameter("uNormalMap2", materials.white, materials.sampler)
        mi.setParameter("uUseNormalMap", 0f)
        mi.setParameter("uWaterBlend", 0f)
        mi.setParameter("uEnvironmentMap", materials.whiteCubemap, materials.sampler)
        mi.setParameter("uUseEnvironmentMap", 0f)
        mi.setParameter("uRefractionMap", materials.white, materials.clampLinearSampler)
        mi.setParameter("uRefractionDepthMap", materials.white, materials.shadowMapSampler)
        mi.setParameter("uUseRefraction", 0f)
        mi.setParameter("uUseRefractionDepth", 0f)
        mi.setParameter("uRefractionOffset", 0f)
        mi.setParameter("uRefractionEta", 0f)
        mi.setParameter("uRefractionDispersion", 0f)
        mi.setParameter("uRefractionDepth", 1f)
        mi.setParameter("uDynamicWaves", 1f)
        mi.setParameter("uTurbulence", 0f)
        mi.setParameter("uCaustics", 0f)
        mi.setParameter("uDisplacerCount", 0f)
        mi.setParameter("uRippleMap", materials.white, materials.clampLinearSampler)
        mi.setParameter("uRippleBounds", 0f, 0f, 0f, 0f)
        mi.setParameter("uUseRippleMap", 0f)
        mi.setParameter("uMeniscusFactor", 0f)
        mi.setParameter("uShoreFadeDepth", DEFAULT_SHORE_FADE_DEPTH_METERS)
        mi.setParameter("uShoreFoamDepth", DEFAULT_SHORE_FOAM_DEPTH_METERS)
        mi.setParameter("uShoreFoamStrength", DEFAULT_SHORE_FOAM_STRENGTH)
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
                waterLitMi?.setParameter("uNormalMap", curTex, materials.sampler)
                appliedNormalMap = bind.currentId
                appliedNormalMapTex = curTex
            }
            if (appliedNormalMap2 != bind.nextId || appliedNormalMap2Tex !== nxtTex) {
                waterMi.setParameter("uNormalMap2", nxtTex, materials.sampler)
                waterLitMi?.setParameter("uNormalMap2", nxtTex, materials.sampler)
                appliedNormalMap2 = bind.nextId
                appliedNormalMap2Tex = nxtTex
            }
            if (!normalMapEnabled) {
                waterMi.setParameter("uUseNormalMap", 1f)
                waterLitMi?.setParameter("uUseNormalMap", 1f)
                normalMapEnabled = true
            }
        } else if (normalMapEnabled) {
            waterMi.setParameter("uNormalMap", materials.white, materials.sampler)
            waterMi.setParameter("uNormalMap2", materials.white, materials.sampler)
            waterMi.setParameter("uUseNormalMap", 0f)
            waterLitMi?.setParameter("uNormalMap", materials.white, materials.sampler)
            waterLitMi?.setParameter("uNormalMap2", materials.white, materials.sampler)
            waterLitMi?.setParameter("uUseNormalMap", 0f)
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
        val litMi = waterLitMi?.takeIf { safeMaterialNativeObject(it) != 0L }
        rebindWaterNormalMapSlots(
            normalMapTex = appliedNormalMapTex,
            normalMap2Tex = appliedNormalMap2Tex,
            fallbackTexture = materials.white,
            isTextureAlive = { safeTextureNativeObject(it) != 0L },
            bindNormalMap = { tex ->
                waterMi.setParameter("uNormalMap", tex, materials.sampler)
                litMi?.setParameter("uNormalMap", tex, materials.sampler)
            },
            bindNormalMap2 = { tex ->
                waterMi.setParameter("uNormalMap2", tex, materials.sampler)
                litMi?.setParameter("uNormalMap2", tex, materials.sampler)
            },
        )
    }

    /** Rebind or safely unbind normal-map samplers referencing [oldTexture] before Filament destroys it. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        if (appliedNormalMapTex === oldTexture || appliedNormalMap2Tex === oldTexture) {
            val target = replacement ?: materials.white
            if (appliedNormalMapTex === oldTexture) {
                waterMi.setParameter("uNormalMap", target, materials.sampler)
                waterLitMi?.setParameter("uNormalMap", target, materials.sampler)
                appliedNormalMapTex = replacement
                if (replacement == null) appliedNormalMap = null
            }
            if (appliedNormalMap2Tex === oldTexture) {
                waterMi.setParameter("uNormalMap2", target, materials.sampler)
                waterLitMi?.setParameter("uNormalMap2", target, materials.sampler)
                appliedNormalMap2Tex = replacement
                if (replacement == null) appliedNormalMap2 = null
            }
            if (replacement == null && normalMapEnabled) {
                waterMi.setParameter("uUseNormalMap", 0f)
                waterLitMi?.setParameter("uUseNormalMap", 0f)
                normalMapEnabled = false
            }
        }
    }

    /** Destroy `water.mat`, optional `water_lit.mat`, and `underwater.mat` material instances cleanly. */
    fun destroy() {
        engine.destroyMaterialInstance(waterMi)
        waterLitMi?.let { engine.destroyMaterialInstance(it) }
        engine.destroyMaterialInstance(underwaterMi)
    }

    companion object {
        /** Default depth (meters) over which shorelines smoothly feather into the behind-water scene. */
        const val DEFAULT_SHORE_FADE_DEPTH_METERS: Float = 0.35f

        /** Default depth (meters) below which procedural shallow-water shoreline foam appears. */
        const val DEFAULT_SHORE_FOAM_DEPTH_METERS: Float = 0.65f

        /** Default intensity scalar `[0..1]` for procedural shallow-water shoreline foam. */
        const val DEFAULT_SHORE_FOAM_STRENGTH: Float = 0.55f
    }
}

internal data class WaterShadowSwitchDecision(
    val changed: Boolean,
    val useLitWater: Boolean,
    val receiveShadows: Boolean,
)

/**
 * Pure-Kotlin state machine governing `water.mat` vs `water_lit.mat` selection and
 * `RenderableManager.setReceiveShadows` toggling for a water entity.
 */
internal class WaterShadowSwitchState(
    hasLitMaterial: Boolean,
) {
    var hasLitMaterial: Boolean = hasLitMaterial
        private set
    var requestedShadows: Boolean = false
        private set
    var useLitWater: Boolean = false
        private set

    fun effectiveReceiveShadows(isUnderwater: Boolean): Boolean = !isUnderwater && useLitWater

    fun updateLitMaterialAvailability(
        hasLitMaterial: Boolean,
        isUnderwater: Boolean,
    ): WaterShadowSwitchDecision {
        this.hasLitMaterial = hasLitMaterial
        return evaluate(isUnderwater)
    }

    fun updateShadowPreference(
        requestedShadows: Boolean,
        isUnderwater: Boolean,
    ): WaterShadowSwitchDecision {
        this.requestedShadows = requestedShadows
        return evaluate(isUnderwater)
    }

    private fun evaluate(isUnderwater: Boolean): WaterShadowSwitchDecision {
        val wantLit = requestedShadows && hasLitMaterial
        if (wantLit == useLitWater) {
            return WaterShadowSwitchDecision(
                changed = false,
                useLitWater = useLitWater,
                receiveShadows = effectiveReceiveShadows(isUnderwater),
            )
        }
        useLitWater = wantLit
        return WaterShadowSwitchDecision(
            changed = true,
            useLitWater = useLitWater,
            receiveShadows = effectiveReceiveShadows(isUnderwater),
        )
    }
}

internal data class RefractionBindDecision<T : Any>(
    val colorChanged: Boolean,
    val colorTexture: T?,
    val useRefraction: Boolean,
    val depthChanged: Boolean,
    val depthTexture: T?,
    val useRefractionDepth: Boolean,
)

internal fun <T : Any> resolveEffectiveRefractionDepthTexture(
    colorTexture: T?,
    depthTexture: T?,
): T? = if (colorTexture != null) depthTexture else null

/**
 * Pure-Kotlin identity-gated resolver for coupled refraction color and depth texture binds.
 * Whenever [requestedColor] is `null`, the effective depth texture is forced to `null` so
 * unbinding refraction color always unbinds `uRefractionDepthMap` cleanly as well.
 */
internal fun <T : Any> resolveRefractionTextureBind(
    requestedColor: T?,
    appliedColor: T?,
    requestedDepth: T?,
    appliedDepth: T?,
): RefractionBindDecision<T> {
    val colorBind = resolveEnvironmentMapBind(requestedColor, appliedColor)
    val effectiveDepth = resolveEffectiveRefractionDepthTexture(requestedColor, requestedDepth)
    val depthBind = resolveEnvironmentMapBind(effectiveDepth, appliedDepth)
    return RefractionBindDecision(
        colorChanged = colorBind.changed,
        colorTexture = requestedColor,
        useRefraction = requestedColor != null,
        depthChanged = depthBind.changed,
        depthTexture = effectiveDepth,
        useRefractionDepth = effectiveDepth != null,
    )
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
 * per-frame `uTime` updates, refreshes refraction uniforms only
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
        cameraZ: Float,
        timeSeconds: Float,
        waterHeight: Float = this.waterHeight,
        wantUnderwater: Boolean,
        onWaterUniforms: (timeSeconds: Float) -> Unit,
        onWaterHeightChanged: (waterHeight: Float) -> Unit = {},
        onRefractionChanged: (offsetScale: Float, eta: Float, dispersion: Float, depthMeters: Float) -> Unit,
        onSwapMaterial: (underwater: Boolean) -> Unit,
    ) {
        if (!hasParams) return
        onWaterUniforms(timeSeconds)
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
