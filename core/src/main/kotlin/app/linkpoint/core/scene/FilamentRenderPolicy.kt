package app.linkpoint.core.scene

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.AuroraRenderSettings

/**
 * Resolved Filament 1.81 post-processing & bloom configuration.
 *
 * Pure Kotlin model in `:core` so unit tests can pin Filament's bloom/highlight/post-process
 * guards independently of Android JNI bindings.
 */
data class FilamentPostProcessPlan(
    val postProcessingEnabled: Boolean,
    val bloomEnabled: Boolean,
    val bloomStrength: Float,
    val bloomResolution: Int,
    val bloomLevels: Int,
    val bloomThreshold: Boolean,
    val bloomHighlightClamp: Float,
    val bloomAnamorphism: Float,
    val bloomLensFlare: Boolean,
    val bloomAdditive: Boolean,
    val toneMappingLabel: String,
)

/** Filament `View.AntiAliasing` policy mirror in pure Kotlin. */
enum class FilamentAntiAliasing {
    NONE,
    FXAA,
}

/** Filament `View.Dithering` policy mirror in pure Kotlin. */
enum class FilamentDithering {
    NONE,
    TEMPORAL,
}

/** Filament `View.QualityLevel` policy mirror in pure Kotlin. */
enum class FilamentQualityLevel {
    LOW,
    MEDIUM,
    HIGH,
    ULTRA,
}

/** Filament `View.ShadowType` policy mirror in pure Kotlin. */
enum class FilamentShadowType {
    PCF,
    DPCF,
    PCSS,
}

/**
 * Resolved Filament 1.81 view-level quality configuration (AA, dithering, MSAA, SSAO, SSR,
 * and shadow filtering) mapped from the active graphics preset tier and runtime throttle state.
 */
data class FilamentViewQualityPlan(
    val antiAliasing: FilamentAntiAliasing,
    val dithering: FilamentDithering,
    val msaaEnabled: Boolean,
    val msaaSampleCount: Int,
    val ssaoEnabled: Boolean,
    val ssaoQuality: FilamentQualityLevel,
    val ssaoResolution: Float,
    val ssaoRadius: Float,
    val ssaoIntensity: Float,
    val ssaoBilateralThreshold: Float,
    val ssrEnabled: Boolean,
    val ssrThickness: Float,
    val ssrBias: Float,
    val ssrMaxDistance: Float,
    val ssrStride: Float,
    val shadowType: FilamentShadowType,
)

/**
 * Resolved Filament 1.81 `View.FogOptions` configuration.
 *
 * Linkpoint world space is Z-up, whereas Filament's built-in `View.FogOptions` assumes Y-up
 * (`worldPosition.y - fog.height`) and applies across unlit/device-domain layers. Therefore
 * view fog is disabled by default (underwater fog is already handled in Z-up shaders) and,
 * even when explicitly enabled for diagnostics, disables Y-up height falloff, IBL fog color
 * injection, and radial in-scattering so it cannot create a screen-covering white haze oval.
 */
data class FilamentViewFogPlan(
    val enabled: Boolean,
    val distance: Float,
    val cutOffDistance: Float,
    val maximumOpacity: Float,
    val density: Float,
    val height: Float,
    val heightFalloff: Float,
    val inScatteringStart: Float,
    val inScatteringSize: Float,
    val fogColorFromIbl: Boolean,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
)

/**
 * Lightweight world-space axis-aligned bounding box (Z-up meters) used for water visibility
 * frustum culling without allocating Filament Box instances or JNI state.
 */
data class WaterAabb(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
)

/**
 * Pure policy resolvers for Filament-specific post-processing, atmospheric view fog,
 * and reversed-Z sky-dome clipping invariants.
 */
object FilamentRenderPolicy {
    /**
     * Filament 1.81 uses a reversed-Z depth buffer (`1.0` = near plane, `0.0` = far plane).
     * Sky-dome, cloud, star, and aurora shaders must pin clip-space Z to `0.0` (far plane),
     * NEVER `clip.w` (`z/w = 1.0`, near plane).
     */
    const val REVERSED_Z_FAR_PLANE_NDC: Float = 0.0f

    /** Maximum highlight radiance fed into Filament's bloom mip chain to prevent white-oval blowouts. */
    const val MAX_BLOOM_HIGHLIGHT_CLAMP: Float = 4.0f

    /** Upper bound on Filament additive bloom strength so bright skies/faces never veil the viewport. */
    const val MAX_FILAMENT_BLOOM_STRENGTH: Float = 0.28f

    /** Tighter 3-level Gaussian pyramid keeps glow localized on emissive prims instead of filling the screen. */
    const val SAFE_FILAMENT_BLOOM_LEVELS: Int = GLOW_FILAMENT_LEVELS_MIN

    /** Conservative cap on additive crepuscular god-ray intensity in Filament so it cannot wash out the screen. */
    const val MAX_FILAMENT_GOD_RAYS_STRENGTH: Float = 0.45f

    /**
     * Resolve safe Filament post-processing and bloom options from viewer glow settings,
     * Aurora frame parameters, and live 3D diagnostic overrides.
     */
    fun resolvePostProcess(
        glowOn: Boolean,
        auroraSettings: AuroraRenderSettings,
        auroraFrame: AuroraAtmosphereFrame?,
        filter: RenderDebugFilter = RenderDebugFilter(),
    ): FilamentPostProcessPlan {
        val requestedStrength = auroraFrame?.bloomStrength ?: auroraSettings.bloomStrength
        val bloomActive = glowOn &&
            filter.showFilamentBloom &&
            auroraSettings.bloomStrength > 0.01f &&
            requestedStrength > 0.01f
        if (!bloomActive) {
            return FilamentPostProcessPlan(
                postProcessingEnabled = true,
                bloomEnabled = false,
                bloomStrength = 0f,
                bloomResolution = glowBufferResolution(GLOW_RESOLUTION_POW_DEFAULT),
                bloomLevels = SAFE_FILAMENT_BLOOM_LEVELS,
                bloomThreshold = true,
                bloomHighlightClamp = MAX_BLOOM_HIGHLIGHT_CLAMP,
                bloomAnamorphism = 1.0f,
                bloomLensFlare = false,
                bloomAdditive = true,
                toneMappingLabel = "LINEAR",
            )
        }
        val safeStrength = (requestedStrength * 0.35f).coerceIn(0.02f, MAX_FILAMENT_BLOOM_STRENGTH)
        val base = resolveGlowBloom(enabled = true, settings = GlowSettings(strength = safeStrength))
        return FilamentPostProcessPlan(
            postProcessingEnabled = true,
            bloomEnabled = true,
            bloomStrength = base.strength.coerceAtMost(MAX_FILAMENT_BLOOM_STRENGTH),
            bloomResolution = base.resolution.coerceAtMost(384),
            bloomLevels = SAFE_FILAMENT_BLOOM_LEVELS,
            bloomThreshold = true,
            bloomHighlightClamp = MAX_BLOOM_HIGHLIGHT_CLAMP,
            bloomAnamorphism = 1.0f,
            bloomLensFlare = false,
            bloomAdditive = base.blendAdditive,
            toneMappingLabel = "LINEAR",
        )
    }

    /**
     * Resolve Filament 1.81 view-level quality options from the 7-step graphics tier (`0` = Low
     * through `6` = Ultra) and active battery/thermal/GPU load throttles.
     *
     * - Always keeps FXAA anti-aliasing and temporal dithering active so lower tiers and throttled
     *   frames stay smooth without color banding.
     * - Progressively enables MSAA, SSAO, SSR (when [dynamicSkyIbl] is active), and upgraded
     *   shadow filtering (`PCF` -> `DPCF` -> `PCSS`) across higher tiers.
     * - Automatically steps down MSAA, SSAO, SSR, and `DPCF`/`PCSS` shadows to lightweight `PCF`
     *   whenever [batterySaver], [gpuOverloaded], or [thermalThrottling] is active.
     */
    fun resolveViewQuality(
        presetLevel: Int,
        dynamicSkyIbl: Boolean = true,
        batterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        thermalThrottling: Boolean = false,
    ): FilamentViewQualityPlan {
        val throttled = batterySaver || gpuOverloaded || thermalThrottling
        val tier = presetLevel.coerceIn(0, 6)
        if (throttled) {
            return FilamentViewQualityPlan(
                antiAliasing = FilamentAntiAliasing.FXAA,
                dithering = FilamentDithering.TEMPORAL,
                msaaEnabled = false,
                msaaSampleCount = 1,
                ssaoEnabled = false,
                ssaoQuality = FilamentQualityLevel.LOW,
                ssaoResolution = 0.5f,
                ssaoRadius = 0.30f,
                ssaoIntensity = 0f,
                ssaoBilateralThreshold = 0.08f,
                ssrEnabled = false,
                ssrThickness = 0.10f,
                ssrBias = 0.01f,
                ssrMaxDistance = 3.0f,
                ssrStride = 2.0f,
                shadowType = FilamentShadowType.PCF,
            )
        }
        val msaaSamples = when (tier) {
            0, 1, 2 -> 1
            3, 4 -> 2
            else -> 4
        }
        val ssaoEnabled = tier >= 1
        val ssaoQuality = when (tier) {
            0, 1 -> FilamentQualityLevel.LOW
            2, 3 -> FilamentQualityLevel.MEDIUM
            4, 5 -> FilamentQualityLevel.HIGH
            else -> FilamentQualityLevel.ULTRA
        }
        val ssaoResolution = if (tier >= 4) 1.0f else 0.5f
        val ssaoRadius = when (tier) {
            0, 1 -> 0.30f
            2, 3 -> 0.35f
            4, 5 -> 0.40f
            else -> 0.45f
        }
        val ssaoIntensity = when (tier) {
            0 -> 0f
            1 -> 0.85f
            2, 3 -> 1.0f
            4, 5 -> 1.15f
            else -> 1.20f
        }
        val ssaoBilateralThreshold = when (tier) {
            0, 1 -> 0.08f
            2, 3 -> 0.05f
            else -> 0.04f
        }
        val ssrEnabled = tier >= 4 && dynamicSkyIbl
        val shadowType = when (tier) {
            0, 1, 2 -> FilamentShadowType.PCF
            3, 4, 5 -> FilamentShadowType.DPCF
            else -> FilamentShadowType.PCSS
        }
        return FilamentViewQualityPlan(
            antiAliasing = FilamentAntiAliasing.FXAA,
            dithering = FilamentDithering.TEMPORAL,
            msaaEnabled = msaaSamples > 1,
            msaaSampleCount = msaaSamples,
            ssaoEnabled = ssaoEnabled,
            ssaoQuality = ssaoQuality,
            ssaoResolution = ssaoResolution,
            ssaoRadius = ssaoRadius,
            ssaoIntensity = ssaoIntensity,
            ssaoBilateralThreshold = ssaoBilateralThreshold,
            ssrEnabled = ssrEnabled,
            ssrThickness = 0.10f,
            ssrBias = 0.01f,
            ssrMaxDistance = 3.0f,
            ssrStride = 2.0f,
            shadowType = shadowType,
        )
    }

    /**
     * Resolve Filament `View.FogOptions`.
     *
     * Disabled by default for Z-up worlds (`filter.showFilamentViewFog == false`) and always
     * disabled underwater (where dedicated Z-up water-fog shaders handle attenuation). When
     * explicitly enabled via Diagnostics, enforces Z-up-safe parameters: `heightFalloff = 0f`,
     * `fogColorFromIbl = false`, and `inScatteringSize = -1f`.
     */
    fun resolveViewFog(
        auroraFrame: AuroraAtmosphereFrame,
        drawDistanceMeters: Float,
        cameraFar: Float,
        filter: RenderDebugFilter = RenderDebugFilter(),
    ): FilamentViewFogPlan {
        val enabled = filter.showFilamentViewFog && !auroraFrame.underwater && auroraFrame.fogDensity > 0.0005f
        if (!enabled) {
            return FilamentViewFogPlan(
                enabled = false,
                distance = 0f,
                cutOffDistance = Float.POSITIVE_INFINITY,
                maximumOpacity = 0f,
                density = 0f,
                height = 0f,
                heightFalloff = 0f,
                inScatteringStart = 0f,
                inScatteringSize = -1f,
                fogColorFromIbl = false,
                colorR = 0f,
                colorG = 0f,
                colorB = 0f,
            )
        }
        return FilamentViewFogPlan(
            enabled = true,
            distance = 36f,
            cutOffDistance = (drawDistanceMeters * 1.10f).coerceIn(64f, (cameraFar - 40f).coerceAtLeast(64f)),
            maximumOpacity = (auroraFrame.fogDensity * 14f).coerceIn(0.04f, 0.45f),
            density = (auroraFrame.fogDensity * 0.25f).coerceIn(0.0005f, 0.012f),
            // Filament View.FogOptions treats `height` as world Y; disable height falloff so
            // Z-up region movement along Y never saturates fog density.
            height = 0f,
            heightFalloff = 0f,
            inScatteringStart = 0f,
            inScatteringSize = -1f,
            // Never inject bright HDR IBL cubemap radiance into fog color.
            fogColorFromIbl = false,
            colorR = auroraFrame.fogHorizonColor.getOrElse(0) { 0.6f }.coerceIn(0f, 1f),
            colorG = auroraFrame.fogHorizonColor.getOrElse(1) { 0.7f }.coerceIn(0f, 1f),
            colorB = auroraFrame.fogHorizonColor.getOrElse(2) { 0.85f }.coerceIn(0f, 1f),
        )
    }

    /** Effective dynamic resolution enablement combining user graphics setting and diagnostic filter. */
    fun resolveDynamicResolutionEnabled(
        userEnabled: Boolean,
        filter: RenderDebugFilter = RenderDebugFilter(),
    ): Boolean = userEnabled && filter.enableDynamicResolution

    /** Bounded Filament god-ray strength that respects diagnostic isolation and avoids white-oval washout. */
    fun resolveGodRaysStrength(
        rawStrength: Float,
        showSky: Boolean,
        filter: RenderDebugFilter = RenderDebugFilter(),
    ): Float {
        if (!showSky || !filter.showSky || !filter.showGodRays || filter.isolatedLocalId != null) return 0f
        if (!rawStrength.isFinite() || rawStrength <= 0.005f) return 0f
        return (rawStrength * 0.65f).coerceIn(0f, MAX_FILAMENT_GOD_RAYS_STRENGTH)
    }

    /** Bounded Filament sky-aurora strength respecting live diagnostic toggles. */
    fun resolveSkyAuroraStrength(
        rawStrength: Float,
        showSky: Boolean,
        filter: RenderDebugFilter = RenderDebugFilter(),
    ): Float {
        if (!showSky || !filter.showSky || !filter.showSkyAurora || filter.isolatedLocalId != null) return 0f
        if (!rawStrength.isFinite() || rawStrength <= 0.005f) return 0f
        return rawStrength.coerceIn(0f, 1f)
    }

    // --- Render Priority & Dome Depth Shell Hierarchy (Filament priority 0..7) ---

    /** Opaque sky dome draws first in opaque pass (depthWrite off, depthCulling on). */
    const val PRIORITY_SKY: Int = 0

    /** Additive stars & sky aurora curtains draw first in transparent pass, behind clouds. */
    const val PRIORITY_STARS_AND_AURORA: Int = 1

    /** Overhead Z-up cloud layer draws over stars/aurora and behind water/prims. */
    const val PRIORITY_CLOUDS: Int = 2

    /** Default opaque terrain, prims, and avatars. */
    const val PRIORITY_OPAQUE_WORLD: Int = 4

    /** Region water surface, underwater surface, and custom water prims/walls. */
    const val PRIORITY_WATER: Int = 5

    /** Alpha-blended prims and camera-facing particles draw cleanly over water. */
    const val PRIORITY_TRANSPARENT_AND_PARTICLES: Int = 6

    /** Crepuscular god-ray shafts draw last in transparent pass while depth-occluded by world geometry. */
    const val PRIORITY_GOD_RAYS: Int = 7

    /** World-domain sky dome radii (all strictly inside CAMERA_FAR = 1100m and beyond MAX_DRAW_DISTANCE = 512m). */
    const val SKY_DOME_RADIUS_METERS: Float = 1060f
    const val STARS_AURORA_DOME_RADIUS_METERS: Float = 1050f
    const val CLOUDS_DOME_RADIUS_METERS: Float = 1040f
    const val GOD_RAYS_DOME_RADIUS_METERS: Float = 1030f

    // --- Offscreen Refraction Pass Gating ---

    /** Maximum altitude above region water before refraction pass skips when looking level/up with no water prims. */
    const val REFRACTION_LOOK_UP_ALTITUDE_METERS: Float = 64f

    /** Absolute altitude above region water where ocean refraction detail is negligible (skyboxes/platforms). */
    const val REFRACTION_MAX_ALTITUDE_METERS: Float = 180f

    /**
     * Decide whether Filament should execute the expensive offscreen behind-water [RefractionPass]
     * on the current frame. Skipping this pass saves nearly 50% of scene draw cost while water
     * seamlessly falls back to analytic refraction/fog tinting.
     */
    fun shouldRunRefractionPass(
        showWater: Boolean,
        isolatedObject: Boolean,
        isUnderwater: Boolean,
        hasWaterPrims: Boolean,
        cameraZ: Float,
        regionWaterHeight: Float,
        cameraForwardZ: Float,
        shadowDetail: Int,
        batterySaver: Boolean,
        gpuOverloaded: Boolean,
    ): Boolean {
        if (!showWater || isolatedObject || isUnderwater) return false
        if (batterySaver || gpuOverloaded) return false
        // Low preset (shadowDetail == 0) uses fast analytic water unless custom water prims are present.
        if (shadowDetail <= 0 && !hasWaterPrims) return false
        if (!hasWaterPrims) {
            val altitudeAboveWater = cameraZ - regionWaterHeight
            if (altitudeAboveWater > REFRACTION_MAX_ALTITUDE_METERS) return false
            if (altitudeAboveWater > REFRACTION_LOOK_UP_ALTITUDE_METERS && cameraForwardZ > 0.15f) return false
        }
        return true
    }

    // --- Offscreen Refraction Pass Adaptive Cadence & Camera-Delta Throttling ---

    /** Minimum eye translation (meters) before a stationary camera triggers a refraction redraw. */
    const val REFRACTION_CAMERA_POS_EPSILON_METERS: Float = 0.08f

    /** Minimum forward-direction delta (`1 - dot`) before a stationary camera triggers a refraction redraw. */
    const val REFRACTION_CAMERA_DIR_EPSILON: Float = 0.0004f

    /** Large camera jump (meters) that bypasses cadence throttling to avoid visible refraction lag. */
    const val REFRACTION_CAMERA_SNAP_METERS: Float = 2.0f

    /** Large camera rotation (`1 - dot`, ~18 deg) that bypasses cadence throttling. */
    const val REFRACTION_CAMERA_SNAP_DIR_DELTA: Float = 0.05f

    /** Offscreen refraction redraw cadence during steady camera motion (every 2nd frame = 50% draw reduction). */
    const val REFRACTION_STEADY_CADENCE_FRAMES: Int = 2

    /** Reduced offscreen refraction redraw cadence under moderate load (every 3rd frame). */
    const val REFRACTION_MODERATE_LOAD_CADENCE_FRAMES: Int = 3

    /** Maximum frames to hold a cached refraction target before refreshing animated behind-water content. */
    const val REFRACTION_MAX_STALE_FRAMES: Int = 12

    /**
     * Decide whether to re-render the offscreen [RefractionPass] on the current frame when
     * refraction is enabled and water is visible, or reuse the previously rendered offscreen
     * texture to avoid redundant full-scene draws.
     */
    fun shouldRedrawRefractionPass(
        hasValidTarget: Boolean,
        wasActivePreviousFrame: Boolean,
        framesSinceLastRedraw: Int,
        previousPose: CameraPose?,
        currentPose: CameraPose,
        moderateLoad: Boolean,
        waterVisibilityChanged: Boolean = false,
    ): Boolean {
        if (!hasValidTarget || !wasActivePreviousFrame || previousPose == null || waterVisibilityChanged) {
            return true
        }
        val dx = currentPose.eye.x - previousPose.eye.x
        val dy = currentPose.eye.y - previousPose.eye.y
        val dz = currentPose.eye.z - previousPose.eye.z
        val posDeltaSq = dx * dx + dy * dy + dz * dz
        val prevFwd = (previousPose.center - previousPose.eye).normalized()
        val currFwd = (currentPose.center - currentPose.eye).normalized()
        val dirDelta = 1f - prevFwd.dot(currFwd).coerceIn(-1f, 1f)

        if (posDeltaSq >= REFRACTION_CAMERA_SNAP_METERS * REFRACTION_CAMERA_SNAP_METERS ||
            dirDelta >= REFRACTION_CAMERA_SNAP_DIR_DELTA
        ) {
            return true
        }

        val cameraMoved = posDeltaSq >= REFRACTION_CAMERA_POS_EPSILON_METERS * REFRACTION_CAMERA_POS_EPSILON_METERS ||
            dirDelta >= REFRACTION_CAMERA_DIR_EPSILON

        if (!cameraMoved) {
            return framesSinceLastRedraw >= REFRACTION_MAX_STALE_FRAMES
        }

        val cadence = if (moderateLoad) {
            REFRACTION_MODERATE_LOAD_CADENCE_FRAMES
        } else {
            REFRACTION_STEADY_CADENCE_FRAMES
        }
        return framesSinceLastRedraw >= cadence
    }

    /** Minimum projector origin translation (meters) before triggering a projector shadow redraw. */
    const val PROJECTOR_SHADOW_POS_EPSILON_METERS: Float = 0.01f

    /** Minimum projector axis/up direction delta (`1 - dot`) before triggering a projector shadow redraw. */
    const val PROJECTOR_SHADOW_DIR_EPSILON: Float = 0.0001f

    /** Minimum projector frustum scalar delta (`tanHalfFov`, `aspect`, `near`, `far`) before triggering a shadow redraw. */
    const val PROJECTOR_SHADOW_FRUSTUM_EPSILON: Float = 1e-4f

    /** Maximum frames to hold a cached projector shadow map before refreshing for subtle dynamic content. */
    const val PROJECTOR_SHADOW_MAX_STALE_FRAMES: Int = 30

    /**
     * Test whether [current] differs from [previous] in any field that alters the projector's
     * light-space depth frustum (`localId`, `origin`, `axis`, `up`, `tanHalfFov`, `aspect`, `near`,
     * or `far`). Pure photometric changes (color, focus, ambiance, falloff) do not alter depth.
     */
    fun hasProjectorShadowPoseChanged(previous: SpotProjector, current: SpotProjector): Boolean {
        if (previous.localId != current.localId) return true
        val dx = current.origin.x - previous.origin.x
        val dy = current.origin.y - previous.origin.y
        val dz = current.origin.z - previous.origin.z
        val posDeltaSq = dx * dx + dy * dy + dz * dz
        if (posDeltaSq >= PROJECTOR_SHADOW_POS_EPSILON_METERS * PROJECTOR_SHADOW_POS_EPSILON_METERS) {
            return true
        }
        val axisDelta = 1f - previous.axis.normalized().dot(current.axis.normalized()).coerceIn(-1f, 1f)
        if (axisDelta >= PROJECTOR_SHADOW_DIR_EPSILON) return true
        val upDelta = 1f - previous.up.normalized().dot(current.up.normalized()).coerceIn(-1f, 1f)
        if (upDelta >= PROJECTOR_SHADOW_DIR_EPSILON) return true
        return kotlin.math.abs(previous.tanHalfFov - current.tanHalfFov) >= PROJECTOR_SHADOW_FRUSTUM_EPSILON ||
            kotlin.math.abs(previous.aspect - current.aspect) >= PROJECTOR_SHADOW_FRUSTUM_EPSILON ||
            kotlin.math.abs(previous.near - current.near) >= PROJECTOR_SHADOW_FRUSTUM_EPSILON ||
            kotlin.math.abs(previous.far - current.far) >= PROJECTOR_SHADOW_FRUSTUM_EPSILON
    }

    /**
     * Decide whether to re-render the offscreen `ProjectorShadowPass` on the current frame when
     * projector shadows are active, or reuse the previously rendered 512x512 depth map.
     *
     * Camera motion alone does not alter light-space occlusion, so stationary scenes skip
     * offscreen shadow renders until the projector pose/frustum changes, scene geometry or
     * avatars move, or [framesSinceLastRedraw] reaches [maxStaleFrames].
     */
    fun shouldRedrawProjectorShadowPass(
        hasValidTarget: Boolean,
        wasActivePreviousFrame: Boolean,
        framesSinceLastRedraw: Int,
        previousProjector: SpotProjector?,
        currentProjector: SpotProjector,
        structuralVersionChanged: Boolean,
        hasSceneMotion: Boolean,
        avatarMoved: Boolean,
        maxStaleFrames: Int = PROJECTOR_SHADOW_MAX_STALE_FRAMES,
    ): Boolean {
        if (!hasValidTarget || !wasActivePreviousFrame || previousProjector == null) {
            return true
        }
        if (structuralVersionChanged || hasSceneMotion || avatarMoved) {
            return true
        }
        if (hasProjectorShadowPoseChanged(previousProjector, currentProjector)) {
            return true
        }
        return framesSinceLastRedraw >= maxStaleFrames
    }

    /** Half-thickness (meters) of the region-water slab tested against the camera frustum. */
    const val REGION_WATER_SLAB_HALF_Z_METERS: Float = 0.5f

    /** Margin above [waterHeight] within which water is always treated as visible to avoid underwater/surface flicker. */
    const val WATER_SURFACE_GUARD_METERS: Float = 1.0f

    /**
     * Test whether the camera-centered region-water slab at [waterHeight] or any active custom
     * water prim AABB in [waterPrimBounds] intersects the perspective view frustum clamped to
     * [drawDistanceMeters].
     *
     * Always returns `true` when `pose.eye.z <= waterHeight + 1.0f` or [eyeInsideWaterPrim] is
     * `true` so underwater upward refraction never flickers off.
     */
    fun isWaterVisibleInFrustum(
        pose: CameraPose,
        aspect: Float,
        fovDegrees: Float,
        drawDistanceMeters: Float,
        waterHeight: Float,
        waterPrimBounds: List<WaterAabb> = emptyList(),
        eyeInsideWaterPrim: Boolean = false,
        near: Float = 0.1f,
    ): Boolean {
        if (eyeInsideWaterPrim) return true
        if (pose.eye.z <= waterHeight + WATER_SURFACE_GUARD_METERS) return true
        val safeNear = near.coerceAtLeast(0.05f)
        val far = drawDistanceMeters.coerceAtLeast(safeNear + 1f)
        val culler = FrustumCuller.fromCamera(
            pose = pose.copy(fovYDegrees = fovDegrees),
            aspect = aspect.coerceAtLeast(0.2f),
            near = safeNear,
            far = far,
        )
        // Bound the region-water AABB horizontally to drawDistanceMeters around pose.eye rather
        // than the raw [-1408, 1664] quad extents so elevated skyboxes accurately cull water.
        if (culler.intersectsAabb(
                minX = pose.eye.x - far,
                minY = pose.eye.y - far,
                minZ = waterHeight - REGION_WATER_SLAB_HALF_Z_METERS,
                maxX = pose.eye.x + far,
                maxY = pose.eye.y + far,
                maxZ = waterHeight + REGION_WATER_SLAB_HALF_Z_METERS,
            )
        ) {
            return true
        }
        for (i in waterPrimBounds.indices) {
            val b = waterPrimBounds[i]
            if (culler.intersectsAabb(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ)) {
                return true
            }
        }
        return false
    }

    // --- Tiered CSM Shadow Cascades & Adaptive Load Shedding ---

    /**
     * Resolve Filament directional sun shadow cascade count from graphics preset detail and live load.
     * Fewer cascades directly reduce per-frame shadow depth passes in dense Second Life regions.
     */
    fun resolveSunCascadeCount(
        shadowDetail: Int,
        gpuOverloaded: Boolean = false,
        batterySaver: Boolean = false,
        cascadeReduction: Int = 0,
    ): Int {
        if (shadowDetail <= 0) return 0
        val baseCascades = when (shadowDetail) {
            1 -> 2
            2 -> 3
            else -> 4
        }
        val reduced = when {
            gpuOverloaded -> (baseCascades - 1).coerceAtLeast(1)
            batterySaver -> baseCascades.coerceAtMost(2)
            else -> baseCascades
        }
        val safeReduction = cascadeReduction.coerceAtLeast(0)
        return if (safeReduction > 0) {
            minOf(reduced, (baseCascades - safeReduction).coerceAtLeast(1))
        } else {
            reduced
        }
    }

    /**
     * Maximum square shadow-map resolution under current quality and load conditions.
     */
    fun resolveShadowMapMaxSize(
        shadowDetail: Int,
        gpuOverloaded: Boolean = false,
        batterySaver: Boolean = false,
    ): Int = when {
        gpuOverloaded || batterySaver -> 1024
        shadowDetail <= 1 -> 1024
        shadowDetail == 2 -> 1536
        else -> 2048
    }

    /** Filament's `LightManager.ShadowOptions.setCascadeSplitPositions` always reads 3 floats (`float[3]`). */
    const val FILAMENT_CASCADE_SPLIT_ARRAY_LENGTH: Int = 3

    /**
     * Build the fixed 3-element `cascadeSplitPositions` array required by Filament 1.81's
     * `LightManager.ShadowOptions.setCascadeSplitPositions(float[3])`.
     *
     * Filament only consumes the first `cascades - 1` entries during rendering, while its Java
     * setter unconditionally indexes slots `0..2`. Unused trailing slots are filled with strictly
     * increasing valid fractions in `(0, 1)`.
     */
    fun selectCascadeSplitPositions(fullFourCascadeSplits: FloatArray, cascades: Int): FloatArray {
        val c = cascades.coerceIn(1, 4)
        val raw0 = fullFourCascadeSplits.getOrNull(0)?.takeIf { it.isFinite() } ?: 0.08f
        val raw1 = fullFourCascadeSplits.getOrNull(1)?.takeIf { it.isFinite() } ?: 0.25f
        val raw2 = fullFourCascadeSplits.getOrNull(2)?.takeIf { it.isFinite() } ?: 0.55f
        val s0 = raw0.coerceIn(0.01f, 0.90f)
        val s1 = raw1.coerceIn(s0 + 0.01f, 0.94f)
        val s2 = raw2.coerceIn(s1 + 0.01f, 0.97f)
        return when (c) {
            2 -> {
                val pad1 = s2.coerceIn(s1 + 0.01f, 0.98f)
                val pad2 = ((pad1 + 1f) * 0.5f).coerceIn(pad1 + 0.005f, 0.995f)
                floatArrayOf(s1, pad1, pad2)
            }

            3 -> {
                val pad2 = ((s2 + 1f) * 0.5f).coerceIn(s2 + 0.005f, 0.995f)
                floatArrayOf(s0, s2, pad2)
            }

            else -> floatArrayOf(s0, s1, s2)
        }
    }

    // --- Scene Sync Burst Throttling ---

    const val MIN_SCENE_SYNC_INTERVAL_MS: Long = 80L
    const val OVERLOADED_SCENE_SYNC_INTERVAL_MS: Long = 180L
    const val PERIODIC_SCENE_SYNC_INTERVAL_MS: Long = 250L

    /**
     * Gate heavy full-scene synchronization (`syncObjects`) during continuous server object bursts
     * so camera orbit, avatar movement, and animations stay responsive instead of stalling every frame.
     */
    fun shouldRunSceneSync(
        nowMs: Long,
        lastSyncMs: Long,
        sceneVersionChanged: Boolean,
        forceSync: Boolean,
        gpuOverloaded: Boolean,
        batterySaver: Boolean,
    ): Boolean {
        if (forceSync || lastSyncMs <= 0L) return true
        val elapsedMs = (nowMs - lastSyncMs).coerceAtLeast(0L)
        if (sceneVersionChanged) {
            val minInterval = if (gpuOverloaded || batterySaver) {
                OVERLOADED_SCENE_SYNC_INTERVAL_MS
            } else {
                MIN_SCENE_SYNC_INTERVAL_MS
            }
            return elapsedMs >= minInterval
        }
        val periodicInterval = if (gpuOverloaded || batterySaver) {
            PERIODIC_SCENE_SYNC_INTERVAL_MS * 2L
        } else {
            PERIODIC_SCENE_SYNC_INTERVAL_MS
        }
        return elapsedMs >= periodicInterval
    }

    // --- Particle Texture Readiness, Scale Clamping & Near-Camera Soft Fade ---

    const val MIN_PARTICLE_SIZE_METERS: Float = 0.01f
    const val MAX_PARTICLE_SIZE_METERS: Float = 4.0f
    const val PARTICLE_NEAR_FADE_START_METERS: Float = 0.35f
    const val PARTICLE_NEAR_FADE_END_METERS: Float = 1.15f

    /**
     * Suppress rendering of textured particle batches while their texture is still downloading so
     * pending particle systems never show up as solid opaque white squares.
     */
    fun shouldRenderParticleBatch(hasRequestedTexture: Boolean, textureResident: Boolean): Boolean = !hasRequestedTexture || textureResident

    /** Clamp particle sprite dimensions to Second Life's valid `[0.01m, 4.0m]` range. */
    fun sanitizeParticleScale(rawSize: Float): Float {
        if (!rawSize.isFinite() || rawSize <= 0f) return MIN_PARTICLE_SIZE_METERS
        return rawSize.coerceIn(MIN_PARTICLE_SIZE_METERS, MAX_PARTICLE_SIZE_METERS)
    }

    /**
     * Smoothly attenuate particles that clip right into the camera lens (`0.35m`..`1.15m`) so
     * avatar attachment emitters cannot blind or white-out the viewport.
     */
    fun particleNearCameraAlphaFactor(distanceMeters: Float): Float {
        if (!distanceMeters.isFinite() || distanceMeters <= PARTICLE_NEAR_FADE_START_METERS) return 0f
        if (distanceMeters >= PARTICLE_NEAR_FADE_END_METERS) return 1f
        val t = (distanceMeters - PARTICLE_NEAR_FADE_START_METERS) /
            (PARTICLE_NEAR_FADE_END_METERS - PARTICLE_NEAR_FADE_START_METERS)
        return t * t * (3f - 2f * t)
    }
}
