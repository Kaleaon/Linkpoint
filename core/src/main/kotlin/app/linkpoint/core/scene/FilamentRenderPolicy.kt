package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.AuroraRenderSettings
import kotlin.math.abs
import kotlin.math.pow

/**
 * Unified Filament runtime power-and-load guard state combining Battery Saver, GPU load step-down,
 * non-normal thermal headroom / throttling, and adaptive frame-governor `CONSERVE` mode.
 *
 * Pure Kotlin model in `:core` so post-processing (Bloom, Depth of Field, view quality), offscreen
 * water refraction, and dynamic sky IBL rebuilds share one source of truth independently of
 * Android JNI bindings.
 */
data class FilamentPowerLoadPolicy(
    val batterySaverEnabled: Boolean = false,
    val gpuOverloaded: Boolean = false,
    val thermalThrottling: Boolean = false,
    val conserveMode: Boolean = false,
) {
    /** True whenever any power, thermal, GPU overload, or budget conservation guard is active. */
    val isConstrained: Boolean
        get() = batterySaverEnabled || gpuOverloaded || thermalThrottling || conserveMode

    /** Optional post-processing passes (Bloom, Depth of Field) run only under normal headroom. */
    val allowOptionalPostFx: Boolean
        get() = !isConstrained

    /** Offscreen water refraction requires normal power, thermal, GPU, and budget headroom. */
    val allowWaterRefraction: Boolean
        get() = !isConstrained

    /** Background `DynamicCubemap` rebuilds and 7-mip uploads pause under any constraint. */
    val allowDynamicIblRebuilds: Boolean
        get() = !isConstrained

    /** Amortized local reflection probe cubemap captures pause under any power/thermal constraint. */
    val allowLocalProbeCapture: Boolean
        get() = !isConstrained

    /** Ongoing dynamic reflection probe recaptures pause under any power/thermal constraint. */
    val allowDynamicProbeRecapture: Boolean
        get() = !isConstrained

    /** Dedicated offscreen planar mirror passes pause under any power/thermal constraint. */
    val allowPlanarMirrors: Boolean
        get() = !isConstrained

    /** View-level quality upgrades (MSAA, SSAO, SSR, PCSS shadows) step down when constrained. */
    val allowHighViewQuality: Boolean
        get() = !isConstrained

    /** Directional shadow reception on water (`water_lit.mat`) requires normal power, thermal, GPU, and budget headroom. */
    val allowLitWaterShadows: Boolean
        get() = !isConstrained
}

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
    PCSS,
}

/**
 * Resolved Filament 1.81 `View.SoftShadowOptions` tuning applied whenever `View.ShadowType.PCSS`
 * is active.
 *
 * Caps [maxPenumbraRatio] and [maxSearchRadius] to prevent wide-penumbra ghosting artifacts on
 * alpha-masked foliage and thin prim edges while preserving physically plausible contact hardening.
 */
data class FilamentSoftShadowPlan(
    val penumbraScale: Float,
    val penumbraRatioScale: Float,
    val maxPenumbraRatio: Float,
    val maxSearchRadius: Float,
)

/** Filament `View.TemporalAntiAliasingOptions.BoxType` policy mirror in pure Kotlin. */
enum class FilamentTaaBoxType {
    AABB,
    AABB_VARIANCE,
}

/**
 * Resolved Filament 1.81.1 `View.TemporalAntiAliasingOptions` quality configuration.
 *
 * Pure Kotlin model in `:core` so unit tests can pin TAA flicker suppression, variance clipping,
 * depth disocclusion, and FSR-coordinated sharpening independently of Android JNI bindings.
 */
data class FilamentTaaQualityPlan(
    val enabled: Boolean = false,
    val feedback: Float = FilamentRenderPolicy.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
    val upscaling: Float = FilamentRenderPolicy.DISABLED_TAA_UPSCALING_FACTOR,
    val preventFlickering: Boolean = false,
    val boxType: FilamentTaaBoxType = FilamentTaaBoxType.AABB,
    val varianceGamma: Float = FilamentRenderPolicy.DEFAULT_TAA_VARIANCE_GAMMA,
    val depthDisocclusion: Boolean = false,
    val sharpness: Float = 0.0f,
) {
    companion object {
        /** Disabled Filament TAA defaults (no flicker/variance/disocclusion/sharpening overhead). */
        val DISABLED: FilamentTaaQualityPlan = FilamentTaaQualityPlan()
    }
}

/**
 * Resolved Filament `View.ScreenSpaceReflectionsOptions` ray-march quality configuration.
 *
 * Pure Kotlin model in `:core` so unit tests can pin preset- and device-tier-scaled SSR ray
 * parameters (`thickness`, `bias`, `maxDistance`, `stride`) independently of Android JNI bindings.
 */
data class FilamentSsrQualityPlan(
    val enabled: Boolean = false,
    val thickness: Float = FilamentRenderPolicy.DEFAULT_SSR_THICKNESS,
    val bias: Float = FilamentRenderPolicy.DEFAULT_SSR_BIAS,
    val maxDistance: Float = FilamentRenderPolicy.DEFAULT_SSR_MAX_DISTANCE,
    val stride: Float = FilamentRenderPolicy.DEFAULT_SSR_STRIDE,
) {
    companion object {
        /** Disabled Filament SSR defaults (safe fallback constants when SSR is off or throttled). */
        val DISABLED: FilamentSsrQualityPlan = FilamentSsrQualityPlan()
    }
}

/**
 * Resolved Filament 1.81 view-level quality configuration (AA, dithering, MSAA, SSAO, SSR,
 * shadow filtering, and TAA quality) mapped from the active graphics preset tier and runtime
 * throttle state.
 */
data class FilamentViewQualityPlan(
    val antiAliasing: FilamentAntiAliasing,
    val dithering: FilamentDithering,
    val hdrColorBufferQuality: FilamentQualityLevel = FilamentQualityLevel.MEDIUM,
    val msaaEnabled: Boolean,
    val msaaSampleCount: Int,
    val ssaoEnabled: Boolean,
    val ssaoQuality: FilamentQualityLevel,
    val ssaoResolution: Float,
    val ssaoRadius: Float,
    val ssaoIntensity: Float,
    val ssaoBilateralThreshold: Float,
    val ssaoUpsampling: FilamentQualityLevel = FilamentQualityLevel.LOW,
    val ssaoBentNormals: Boolean = false,
    val ssaoSsctEnabled: Boolean = false,
    val ssrEnabled: Boolean,
    val ssrThickness: Float,
    val ssrBias: Float,
    val ssrMaxDistance: Float,
    val ssrStride: Float,
    val shadowType: FilamentShadowType,
    val softShadowOptions: FilamentSoftShadowPlan? = null,
    val taaOptions: FilamentTaaQualityPlan = FilamentTaaQualityPlan.DISABLED,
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
 * Resolved Filament `Camera.setExposure(aperture, shutterSpeed, sensitivity)` parameters for
 * dynamic adaptive exposure.
 *
 * Calibrated around Filament's normalized `exposure = 1.0f` baseline (`f/1.0`, `1.2s`, `100 ISO`)
 * so Linkpoint's non-physical light intensities (`SUN_INTENSITY = 3.0f`, noon IBL `~1.5`) preserve
 * their baseline brightness when `adaptiveExposureEv = 0f`.
 *
 * Keeps [aperture] decoupled from [adaptiveExposureEv] (fixed to the active DoF f-stop or default
 * `1.0f`) and varies only [sensitivity] so Depth of Field Circle of Confusion stays invariant while
 * adaptive exposure ramps.
 */
data class FilamentCameraExposurePlan(
    val aperture: Float,
    val shutterSpeed: Float,
    val sensitivity: Float,
    val exposureMultiplier: Float,
    val adaptiveExposureEv: Float,
)

/**
 * Resolved Filament `Camera.setExposure(aperture, shutterSpeed, sensitivity)` parameters.
 *
 * Pure Kotlin model in `:core` so unit tests can verify EV100-preserving aperture/shutter pairings
 * independently of Android JNI bindings.
 */
data class FilamentCameraExposure(
    val aperture: Float,
    val shutterSpeed: Float,
    val sensitivity: Float,
)

/** Filament `View.DepthOfFieldOptions.Filter` policy mirror in pure Kotlin. */
enum class FilamentDofFilter {
    NONE,
    MEDIAN,
}

/**
 * Resolved Filament 1.81 `View.DepthOfFieldOptions` plan adapted to [DeviceTier], thermal
 * headroom, and optional post-FX capping.
 *
 * Pure Kotlin model in `:core` so unit tests can verify tier-aware bokeh ring counts, CoC caps,
 * and median-filter pass elimination independently of Android JNI bindings.
 */
data class FilamentDepthOfFieldPlan(
    val enabled: Boolean,
    val cocScale: Float,
    val filter: FilamentDofFilter,
    val nativeResolution: Boolean,
    val foregroundRingCount: Int,
    val backgroundRingCount: Int,
    val fastGatherRingCount: Int,
    val maxForegroundCoc: Int,
    val maxBackgroundCoc: Int,
)

/**
 * Resolved Filament 1.81 `View.VignetteOptions` plan applied inside the existing color grading
 * pass with zero extra render passes.
 */
data class FilamentVignettePlan(
    val enabled: Boolean,
    val midPoint: Float,
    val roundness: Float,
    val feather: Float,
    val colorR: Float = 0f,
    val colorG: Float = 0f,
    val colorB: Float = 0f,
    val colorA: Float = 1f,
)

/**
 * Pure policy resolvers for Filament-specific post-processing, atmospheric view fog,
 * and reversed-Z sky-dome clipping invariants.
 */
object FilamentRenderPolicy {
    /** Filament baseline aperture (f-stop) when DoF is inactive, matching `Camera.setExposure(1.0f)`. */
    const val DEFAULT_CAMERA_APERTURE_FSTOP: Float = 1.0f

    /** Filament baseline shutter speed (seconds) matching `Camera.setExposure(1.0f)`. */
    const val BASELINE_CAMERA_SHUTTER_SPEED_SECONDS: Float = 1.2f

    /** Filament baseline sensitivity (ISO) at `f/1.0` and `1.2s` giving `exposure = 1.0f`. */
    const val BASELINE_CAMERA_SENSITIVITY_ISO: Float = 100.0f

    /** Filament `Camera.setExposure` valid aperture range (f-stops). */
    const val MIN_CAMERA_APERTURE_FSTOP: Float = 0.5f
    const val MAX_CAMERA_APERTURE_FSTOP: Float = 64.0f

    /** Filament `Camera.setExposure` valid sensitivity range (ISO). */
    const val MIN_CAMERA_SENSITIVITY_ISO: Float = 10.0f
    const val MAX_CAMERA_SENSITIVITY_ISO: Float = 204_800.0f

    /** Minimum sensitivity delta (ISO) before re-issuing `Camera.setExposure`. */
    const val CAMERA_EXPOSURE_SENSITIVITY_EPSILON: Float = 0.05f

    /** Minimum aperture or shutter speed delta before re-issuing `Camera.setExposure`. */
    const val CAMERA_EXPOSURE_APERTURE_EPSILON: Float = 0.001f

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

    /** Safe clamp bounds for Filament `View.BloomOptions.anamorphism`. */
    const val MIN_BLOOM_ANAMORPHISM: Float = CinematicLook.MIN_BLOOM_ANAMORPHISM
    const val MAX_BLOOM_ANAMORPHISM: Float = CinematicLook.MAX_BLOOM_ANAMORPHISM
    const val DEFAULT_BLOOM_ANAMORPHISM: Float = CinematicLook.DEFAULT_BLOOM_ANAMORPHISM

    /** Conservative cap on additive crepuscular god-ray intensity in Filament so it cannot wash out the screen. */
    const val MAX_FILAMENT_GOD_RAYS_STRENGTH: Float = 0.45f

    /** Standard / thermally-throttled DoF gather ring count (3 rings = 5x5 mobile kernel). */
    const val DOF_STANDARD_RING_COUNT: Int = 3

    /** High-end unthrottled DoF gather ring count (4 rings for smoother bokeh discs). */
    const val DOF_HIGH_END_RING_COUNT: Int = 4

    /** Standard / thermally-throttled DoF maximum Circle of Confusion radius in pixels. */
    const val DOF_STANDARD_MAX_COC_PIXELS: Int = 24

    /** High-end unthrottled DoF maximum Circle of Confusion radius in pixels. */
    const val DOF_HIGH_END_MAX_COC_PIXELS: Int = 32

    /** Safe clamp bounds for Filament `View.VignetteOptions` parameters. */
    const val MIN_VIGNETTE_MID_POINT: Float = 0.0f
    const val MAX_VIGNETTE_MID_POINT: Float = 1.0f
    const val MIN_VIGNETTE_ROUNDNESS: Float = 0.0f
    const val MAX_VIGNETTE_ROUNDNESS: Float = 1.0f
    const val MIN_VIGNETTE_FEATHER: Float = 0.05f
    const val MAX_VIGNETTE_FEATHER: Float = 1.0f
    const val DEFAULT_VIGNETTE_MID_POINT: Float = 0.5f
    const val DEFAULT_VIGNETTE_ROUNDNESS: Float = 0.5f
    const val DEFAULT_VIGNETTE_FEATHER: Float = 0.5f

    /** Filament `Camera` default aperture (f/16). */
    const val DEFAULT_CAMERA_APERTURE: Float = 16f

    /** Filament `Camera` default shutter speed (1/125 s). */
    const val DEFAULT_CAMERA_SHUTTER_SPEED: Float = 1f / 125f

    /** Filament `Camera` default sensor sensitivity (ISO 100). */
    const val DEFAULT_CAMERA_SENSITIVITY: Float = 100f

    /** Filament `Camera` default EV100 exposure settings (`f/16`, `1/125s`, `ISO 100`). */
    val DEFAULT_CAMERA_EXPOSURE: FilamentCameraExposure = FilamentCameraExposure(
        aperture = DEFAULT_CAMERA_APERTURE,
        shutterSpeed = DEFAULT_CAMERA_SHUTTER_SPEED,
        sensitivity = DEFAULT_CAMERA_SENSITIVITY,
    )

    /**
     * Resolve Filament `Camera.setExposure` parameters for a requested Depth of Field [apertureFStop]
     * while preserving Filament's default EV100 (`f/16`, `1/125s`, `ISO 100`).
     *
     * Non-finite inputs fall back to [DEFAULT_CAMERA_APERTURE] (`f/16`), and finite values are
     * clamped to `1.4f..16f` so the compensating shutter speed stays finite and safely inside
     * Filament's supported range.
     */
    fun resolveDofCameraExposure(apertureFStop: Float): FilamentCameraExposure {
        val safeFStop = if (apertureFStop.isFinite()) {
            apertureFStop.coerceIn(1.4f, DEFAULT_CAMERA_APERTURE)
        } else {
            DEFAULT_CAMERA_APERTURE
        }
        val ratio = safeFStop / DEFAULT_CAMERA_APERTURE
        val shutterSpeed = ratio * ratio / 125f
        return FilamentCameraExposure(
            aperture = safeFStop,
            shutterSpeed = shutterSpeed,
            sensitivity = DEFAULT_CAMERA_SENSITIVITY,
        )
    }

    /**
     * Resolve the unified Filament runtime power-and-load guard policy from Battery Saver,
     * GPU load step-down, thermal throttling / non-normal thermal headroom, and `CONSERVE` budget
     * tier.
     */
    fun resolvePowerLoadPolicy(
        batterySaverEnabled: Boolean = false,
        gpuOverloaded: Boolean = false,
        thermalThrottling: Boolean = false,
        conserveMode: Boolean = false,
    ): FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
        batterySaverEnabled = batterySaverEnabled,
        gpuOverloaded = gpuOverloaded,
        thermalThrottling = thermalThrottling,
        conserveMode = conserveMode,
    )

    /**
     * Map a [ToneMapperCurve] to its canonical telemetry label for [RenderPipelineTelemetry].
     *
     * [ToneMapperCurve.NEUTRAL] binds Filament's `ToneMapper.Generic()` HDR curve (`"GENERIC"`),
     * while explicit Phototools selections report `"ACES"`, `"FILMIC"`, `"AGX"`, `"AGX_PUNCHY"`,
     * `"AGX_GOLDEN"`, `"PBR_NEUTRAL"`, or `"LINEAR"`.
     */
    fun toneMappingLabel(toneMapper: ToneMapperCurve): String = when (toneMapper) {
        ToneMapperCurve.NEUTRAL -> "GENERIC"
        ToneMapperCurve.ACES -> "ACES"
        ToneMapperCurve.FILMIC -> "FILMIC"
        ToneMapperCurve.AGX -> "AGX"
        ToneMapperCurve.AGX_PUNCHY -> "AGX_PUNCHY"
        ToneMapperCurve.AGX_GOLDEN -> "AGX_GOLDEN"
        ToneMapperCurve.PBR_NEUTRAL -> "PBR_NEUTRAL"
        ToneMapperCurve.LINEAR -> "LINEAR"
    }

    /**
     * Resolve Filament `Camera.setExposure(aperture, shutterSpeed, sensitivity)` parameters for
     * dynamic adaptive exposure without mutating [ResolvedCinematicGrade].
     *
     * - When [adaptiveExposureEnabled] is `false`, [adaptiveExposureEv] is ignored (`0f`) and
     *   [FilamentCameraExposurePlan.exposureMultiplier] is `1.0f`.
     * - When [adaptiveExposureEnabled] is `true`, [adaptiveExposureEv] is sanitized and clamped to
     *   `[AdaptiveExposure.MIN_EV, AdaptiveExposure.MAX_EV]` (`-1.2f..1.0f`), producing
     *   `exposureMultiplier = 2^ev`.
     * - `aperture` stays fixed to [dofApertureFStop] when [dofEnabled] is `true`, or
     *   [DEFAULT_CAMERA_APERTURE_FSTOP] (`1.0f`) otherwise, so Depth of Field Circle of Confusion
     *   is never altered by adaptive exposure changes.
     * - `sensitivity` scales by `aperture^2 * exposureMultiplier` around
     *   [BASELINE_CAMERA_SENSITIVITY_ISO] (`100 ISO`) at [BASELINE_CAMERA_SHUTTER_SPEED_SECONDS]
     *   (`1.2s`), so Filament's photometric exposure `(shutterSpeed * sensitivity) / (120 * aperture^2)`
     *   equals `exposureMultiplier` (`1.0f` at `EV = 0f`).
     */
    fun resolveCameraExposure(
        adaptiveExposureEnabled: Boolean,
        adaptiveExposureEv: Float,
        dofEnabled: Boolean = false,
        dofApertureFStop: Float = DEFAULT_CAMERA_APERTURE_FSTOP,
    ): FilamentCameraExposurePlan {
        val aperture = if (dofEnabled && dofApertureFStop.isFinite()) {
            dofApertureFStop.coerceIn(1.4f, 16.0f)
        } else {
            DEFAULT_CAMERA_APERTURE_FSTOP
        }.coerceIn(MIN_CAMERA_APERTURE_FSTOP, MAX_CAMERA_APERTURE_FSTOP)
        val clampedEv = if (adaptiveExposureEnabled && adaptiveExposureEv.isFinite()) {
            adaptiveExposureEv.coerceIn(AdaptiveExposure.MIN_EV, AdaptiveExposure.MAX_EV)
        } else {
            0f
        }
        val exposureMultiplier = 2.0.pow(clampedEv.toDouble()).toFloat()
        val baselineSensitivity = BASELINE_CAMERA_SENSITIVITY_ISO * aperture * aperture
        val sensitivity = (baselineSensitivity * exposureMultiplier).coerceIn(
            MIN_CAMERA_SENSITIVITY_ISO,
            MAX_CAMERA_SENSITIVITY_ISO,
        )
        return FilamentCameraExposurePlan(
            aperture = aperture,
            shutterSpeed = BASELINE_CAMERA_SHUTTER_SPEED_SECONDS,
            sensitivity = sensitivity,
            exposureMultiplier = exposureMultiplier,
            adaptiveExposureEv = clampedEv,
        )
    }

    /**
     * Return `true` when [next] differs from [previous] beyond the camera exposure update epsilon,
     * skipping redundant `Camera.setExposure` JNI calls when adaptive exposure is steady.
     */
    fun shouldUpdateCameraExposure(
        previous: FilamentCameraExposurePlan?,
        next: FilamentCameraExposurePlan,
    ): Boolean {
        if (previous == null) return true
        return abs(previous.aperture - next.aperture) >= CAMERA_EXPOSURE_APERTURE_EPSILON ||
            abs(previous.shutterSpeed - next.shutterSpeed) >= CAMERA_EXPOSURE_APERTURE_EPSILON ||
            abs(previous.sensitivity - next.sensitivity) >= CAMERA_EXPOSURE_SENSITIVITY_EPSILON
    }

    /**
     * Preserve [baseGrade] unchanged for static `ColorGrading` LUT construction.
     *
     * Dynamic adaptive exposure is now driven through [resolveCameraExposure] and Filament's
     * `Camera.setExposure(aperture, shutterSpeed, sensitivity)` rather than mutating
     * [ResolvedCinematicGrade.exposureEv], avoiding synchronous 3D LUT rebuilds during lighting
     * transitions.
     */
    fun applyAdaptiveExposure(
        baseGrade: ResolvedCinematicGrade,
        adaptiveExposureEnabled: Boolean,
        adaptiveExposureEv: Float,
    ): ResolvedCinematicGrade {
        val _ = adaptiveExposureEnabled
        val _ = adaptiveExposureEv
        return baseGrade
    }

    /**
     * Resolve safe Filament post-processing and bloom options from viewer glow settings,
     * Aurora frame parameters, live 3D diagnostic overrides, the shared power-and-load policy,
     * and the active tone mapper curve.
     */
    fun resolvePostProcess(
        glowOn: Boolean,
        auroraSettings: AuroraRenderSettings,
        auroraFrame: AuroraAtmosphereFrame?,
        filter: RenderDebugFilter = RenderDebugFilter(),
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        toneMapper: ToneMapperCurve = ToneMapperCurve.NEUTRAL,
        bloomAnamorphism: Float = DEFAULT_BLOOM_ANAMORPHISM,
        bloomLensFlare: Boolean = false,
    ): FilamentPostProcessPlan {
        val toneMappingLabel = toneMappingLabel(toneMapper)
        val requestedStrength = auroraFrame?.bloomStrength ?: auroraSettings.bloomStrength
        val bloomActive = glowOn &&
            powerPolicy.allowOptionalPostFx &&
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
                bloomAnamorphism = DEFAULT_BLOOM_ANAMORPHISM,
                bloomLensFlare = false,
                bloomAdditive = true,
                toneMappingLabel = toneMappingLabel,
            )
        }
        val safeStrength = (requestedStrength * 0.35f).coerceIn(0.02f, MAX_FILAMENT_BLOOM_STRENGTH)
        val safeAnamorphism = if (bloomAnamorphism.isFinite()) {
            bloomAnamorphism.coerceIn(MIN_BLOOM_ANAMORPHISM, MAX_BLOOM_ANAMORPHISM)
        } else {
            DEFAULT_BLOOM_ANAMORPHISM
        }
        val base = resolveGlowBloom(enabled = true, settings = GlowSettings(strength = safeStrength))
        return FilamentPostProcessPlan(
            postProcessingEnabled = true,
            bloomEnabled = true,
            bloomStrength = base.strength.coerceAtMost(MAX_FILAMENT_BLOOM_STRENGTH),
            bloomResolution = base.resolution.coerceAtMost(384),
            bloomLevels = SAFE_FILAMENT_BLOOM_LEVELS,
            bloomThreshold = true,
            bloomHighlightClamp = MAX_BLOOM_HIGHLIGHT_CLAMP,
            bloomAnamorphism = safeAnamorphism,
            bloomLensFlare = bloomLensFlare,
            bloomAdditive = base.blendAdditive,
            toneMappingLabel = toneMappingLabel,
        )
    }

    /**
     * Resolve Filament 1.81 `View.DepthOfFieldOptions` adapted to [deviceTier], [thermalThrottling],
     * [capOptionalPostFx], and [powerPolicy].
     *
     * - Disables DoF on [DeviceTier.CONSTRAINED], when [capOptionalPostFx] is `true`, or when
     *   [powerPolicy] disallows optional post-FX.
     * - Uses [FilamentDofFilter.NONE], 3 gather rings, and 24-pixel CoC caps on
     *   [DeviceTier.STANDARD] or under [thermalThrottling] to avoid Filament's extra median MRT pass.
     * - Uses [FilamentDofFilter.MEDIAN], 4 gather rings, and 32-pixel CoC caps on
     *   [DeviceTier.HIGH_END] under normal headroom, always keeping `nativeResolution = false`.
     */
    fun resolveDepthOfField(
        requestedEnabled: Boolean,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        thermalThrottling: Boolean = false,
        capOptionalPostFx: Boolean = false,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        cocScale: Float = 1.0f,
    ): FilamentDepthOfFieldPlan {
        val safeCocScale = if (cocScale.isFinite() && cocScale > 0f) {
            cocScale.coerceIn(0.1f, 4.0f)
        } else {
            1.0f
        }
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val disabled = !requestedEnabled ||
            deviceTier == DeviceTier.CONSTRAINED ||
            capOptionalPostFx ||
            tierPolicy.capOptionalPostFx ||
            !powerPolicy.allowOptionalPostFx
        if (disabled) {
            return FilamentDepthOfFieldPlan(
                enabled = false,
                cocScale = safeCocScale,
                filter = FilamentDofFilter.NONE,
                nativeResolution = false,
                foregroundRingCount = DOF_STANDARD_RING_COUNT,
                backgroundRingCount = DOF_STANDARD_RING_COUNT,
                fastGatherRingCount = DOF_STANDARD_RING_COUNT,
                maxForegroundCoc = DOF_STANDARD_MAX_COC_PIXELS,
                maxBackgroundCoc = DOF_STANDARD_MAX_COC_PIXELS,
            )
        }
        val useHighQuality = deviceTier == DeviceTier.HIGH_END &&
            !thermalThrottling &&
            !powerPolicy.thermalThrottling
        return if (useHighQuality) {
            FilamentDepthOfFieldPlan(
                enabled = true,
                cocScale = safeCocScale,
                filter = FilamentDofFilter.MEDIAN,
                nativeResolution = false,
                foregroundRingCount = DOF_HIGH_END_RING_COUNT,
                backgroundRingCount = DOF_HIGH_END_RING_COUNT,
                fastGatherRingCount = DOF_HIGH_END_RING_COUNT,
                maxForegroundCoc = DOF_HIGH_END_MAX_COC_PIXELS,
                maxBackgroundCoc = DOF_HIGH_END_MAX_COC_PIXELS,
            )
        } else {
            FilamentDepthOfFieldPlan(
                enabled = true,
                cocScale = safeCocScale,
                filter = FilamentDofFilter.NONE,
                nativeResolution = false,
                foregroundRingCount = DOF_STANDARD_RING_COUNT,
                backgroundRingCount = DOF_STANDARD_RING_COUNT,
                fastGatherRingCount = DOF_STANDARD_RING_COUNT,
                maxForegroundCoc = DOF_STANDARD_MAX_COC_PIXELS,
                maxBackgroundCoc = DOF_STANDARD_MAX_COC_PIXELS,
            )
        }
    }

    /**
     * Resolve Filament 1.81 `View.VignetteOptions` with finite clamped [midPoint], [roundness],
     * and [feather] (`>= 0.05f` to prevent hard-edge artifacts) and opaque black border color.
     */
    fun resolveVignette(
        enabled: Boolean,
        midPoint: Float = DEFAULT_VIGNETTE_MID_POINT,
        roundness: Float = DEFAULT_VIGNETTE_ROUNDNESS,
        feather: Float = DEFAULT_VIGNETTE_FEATHER,
    ): FilamentVignettePlan {
        val safeMidPoint = if (midPoint.isFinite()) {
            midPoint.coerceIn(MIN_VIGNETTE_MID_POINT, MAX_VIGNETTE_MID_POINT)
        } else {
            DEFAULT_VIGNETTE_MID_POINT
        }
        val safeRoundness = if (roundness.isFinite()) {
            roundness.coerceIn(MIN_VIGNETTE_ROUNDNESS, MAX_VIGNETTE_ROUNDNESS)
        } else {
            DEFAULT_VIGNETTE_ROUNDNESS
        }
        val safeFeather = if (feather.isFinite()) {
            feather.coerceIn(MIN_VIGNETTE_FEATHER, MAX_VIGNETTE_FEATHER)
        } else {
            DEFAULT_VIGNETTE_FEATHER
        }
        return FilamentVignettePlan(
            enabled = enabled,
            midPoint = safeMidPoint,
            roundness = safeRoundness,
            feather = safeFeather,
            colorR = 0f,
            colorG = 0f,
            colorB = 0f,
            colorA = 1f,
        )
    }

    /**
     * Explicit directional sun angular bulb radius (radians) for Filament PCSS soft shadows.
     *
     * Filament 1.81.1 defaults `DIRECTIONAL` `shadowBulbRadius` to `1.0f` radian (~57 deg), which
     * over-blurs outdoor shadows. `0.02f` radians (~1.15 deg) yields physically plausible
     * contact-hardening penumbras across terrain, prims, foliage, and avatars.
     */
    const val SUN_SHADOW_BULB_RADIUS_RADIANS: Float = 0.02f
    const val MIN_SAFE_SUN_SHADOW_BULB_RADIUS_RADIANS: Float = 0.004f
    const val MAX_SAFE_SUN_SHADOW_BULB_RADIUS_RADIANS: Float = 0.08f

    /** Safe upper bound on Filament `View.SoftShadowOptions.maxPenumbraRatio` to prevent foliage ghosting. */
    const val MAX_SAFE_PCSS_PENUMBRA_RATIO: Float = 0.5f

    /** Safe upper bound on Filament `View.SoftShadowOptions.maxSearchRadius` for mobile PCSS taps. */
    const val MAX_SAFE_PCSS_SEARCH_RADIUS: Float = 0.05f

    /** Filament `TemporalAntiAliasingOptions.feedback` when rigid-object motion vectors are active. */
    const val DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS: Float = 0.08f

    /** Filament default `TemporalAntiAliasingOptions.feedback` when motion vectors are unavailable. */
    const val DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS: Float = 0.12f

    /** Default Filament `TemporalAntiAliasingOptions.upscaling` factor when TAA upscales dynamic res. */
    const val DEFAULT_TAA_UPSCALING_FACTOR: Float = 1.25f

    /** Neutral `TemporalAntiAliasingOptions.upscaling` factor (TAA upscaling disabled). */
    const val DISABLED_TAA_UPSCALING_FACTOR: Float = 1.0f

    /** Filament 1.81.1 supported `TemporalAntiAliasingOptions.varianceGamma` range (`[0.6, 1.25]`). */
    const val MIN_TAA_VARIANCE_GAMMA: Float = 0.6f
    const val MAX_TAA_VARIANCE_GAMMA: Float = 1.25f

    /** Filament 1.81.1 default `TemporalAntiAliasingOptions.varianceGamma`. */
    const val DEFAULT_TAA_VARIANCE_GAMMA: Float = 0.7f

    /** Calibrated `varianceGamma` when motion vectors are unavailable (tighter to reject ghosting). */
    const val NO_MOTION_VECTORS_TAA_VARIANCE_GAMMA: Float = 0.80f

    /** Calibrated `varianceGamma` for unthrottled `HIGH` (tier 4, no depth disocclusion). */
    const val HIGH_TAA_VARIANCE_GAMMA: Float = 0.90f

    /** Calibrated `varianceGamma` for unthrottled `HIGH_ULTRA` (tier 5, with depth disocclusion). */
    const val HIGH_ULTRA_TAA_VARIANCE_GAMMA: Float = 1.00f

    /** Calibrated `varianceGamma` for unthrottled `ULTRA` (tier 6, with depth disocclusion). */
    const val ULTRA_TAA_VARIANCE_GAMMA: Float = 1.05f

    /** Post-TAA sharpening when TAA runs at native resolution without FSR 1.0 RCAS. */
    const val TAA_NATIVE_SHARPNESS: Float = 0.15f

    /** Post-TAA sharpening when TAA runs with `1.25f` upscaling without FSR 1.0 RCAS. */
    const val TAA_UPSCALING_SHARPNESS: Float = 0.25f

    /** Disabled/fallback Filament `ScreenSpaceReflectionsOptions` ray parameters. */
    const val DEFAULT_SSR_THICKNESS: Float = 0.10f
    const val DEFAULT_SSR_BIAS: Float = 0.01f
    const val DEFAULT_SSR_MAX_DISTANCE: Float = 3.0f
    const val DEFAULT_SSR_STRIDE: Float = 2.0f

    /** Active SSR ray parameters for `HIGH` (and custom presets `<= 4` when SSR is toggled on). */
    const val HIGH_SSR_THICKNESS: Float = 0.15f
    const val HIGH_SSR_BIAS: Float = 0.01f
    const val HIGH_SSR_MAX_DISTANCE: Float = 12.0f
    const val HIGH_SSR_STRIDE: Float = 2.0f

    /** Active SSR ray parameters for `HIGH_ULTRA` (tier `5`). */
    const val HIGH_ULTRA_SSR_THICKNESS: Float = 0.20f
    const val HIGH_ULTRA_SSR_BIAS: Float = 0.015f
    const val HIGH_ULTRA_STANDARD_SSR_MAX_DISTANCE: Float = 16.0f
    const val HIGH_ULTRA_HIGH_END_SSR_MAX_DISTANCE: Float = 24.0f
    const val HIGH_ULTRA_STANDARD_SSR_STRIDE: Float = 2.0f
    const val HIGH_ULTRA_HIGH_END_SSR_STRIDE: Float = 1.5f

    /** Active SSR ray parameters for `ULTRA` (tier `6`). */
    const val ULTRA_SSR_THICKNESS: Float = 0.25f
    const val ULTRA_SSR_BIAS: Float = 0.02f
    const val ULTRA_STANDARD_SSR_MAX_DISTANCE: Float = 24.0f
    const val ULTRA_HIGH_END_SSR_MAX_DISTANCE: Float = 48.0f
    const val ULTRA_STANDARD_SSR_STRIDE: Float = 1.5f
    const val ULTRA_HIGH_END_SSR_STRIDE: Float = 1.0f

    /**
     * Resolve Filament `View.ScreenSpaceReflectionsOptions` ray parameters from the 7-step
     * graphics tier (`0` = Low through `6` = Ultra), [DeviceTier], dynamic sky IBL availability,
     * and active battery/thermal/GPU load throttles.
     *
     * - Returns [FilamentSsrQualityPlan.DISABLED] whenever [ssrRequested] is `false`,
     *   [dynamicSkyIbl] is `false`, [deviceTier] is [DeviceTier.CONSTRAINED], or any power,
     *   thermal, GPU-overload, or `CONSERVE` throttle guard is active.
     * - Scales `maxDistance`, `thickness`, `bias`, and `stride` progressively from `HIGH` (tier 4)
     *   through `HIGH_ULTRA` (tier 5) to `ULTRA` (tier 6), capping ray-march distance and stride
     *   cost on [DeviceTier.STANDARD] versus [DeviceTier.HIGH_END].
     * - Maps custom presets below tier `4` with [ssrRequested] = `true` to the `HIGH` baseline so
     *   manual SSR toggles keep valid ray-march parameters (`stride >= 1.0f`,
     *   `thickness > bias > 0f`).
     */
    fun resolveSsrQuality(
        presetLevel: Int,
        ssrRequested: Boolean = presetLevel >= 4,
        dynamicSkyIbl: Boolean = true,
        batterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        thermalThrottling: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
        ),
    ): FilamentSsrQualityPlan {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val throttled = !powerPolicy.allowHighViewQuality ||
            batterySaver ||
            gpuOverloaded ||
            thermalThrottling ||
            !tierPolicy.allowHeavyPostAndAa
        if (throttled || !ssrRequested || !dynamicSkyIbl) {
            return FilamentSsrQualityPlan.DISABLED
        }
        val tier = presetLevel.coerceIn(0, 6)
        val highEnd = deviceTier == DeviceTier.HIGH_END
        return when {
            tier >= 6 -> FilamentSsrQualityPlan(
                enabled = true,
                thickness = ULTRA_SSR_THICKNESS,
                bias = ULTRA_SSR_BIAS,
                maxDistance = if (highEnd) ULTRA_HIGH_END_SSR_MAX_DISTANCE else ULTRA_STANDARD_SSR_MAX_DISTANCE,
                stride = if (highEnd) ULTRA_HIGH_END_SSR_STRIDE else ULTRA_STANDARD_SSR_STRIDE,
            )

            tier == 5 -> FilamentSsrQualityPlan(
                enabled = true,
                thickness = HIGH_ULTRA_SSR_THICKNESS,
                bias = HIGH_ULTRA_SSR_BIAS,
                maxDistance = if (highEnd) HIGH_ULTRA_HIGH_END_SSR_MAX_DISTANCE else HIGH_ULTRA_STANDARD_SSR_MAX_DISTANCE,
                stride = if (highEnd) HIGH_ULTRA_HIGH_END_SSR_STRIDE else HIGH_ULTRA_STANDARD_SSR_STRIDE,
            )

            else -> FilamentSsrQualityPlan(
                enabled = true,
                thickness = HIGH_SSR_THICKNESS,
                bias = HIGH_SSR_BIAS,
                maxDistance = HIGH_SSR_MAX_DISTANCE,
                stride = HIGH_SSR_STRIDE,
            )
        }
    }

    /**
     * Resolve Filament 1.81.1 `View.TemporalAntiAliasingOptions` quality parameters from the
     * 7-step graphics tier (`0` = Low through `6` = Ultra), dynamic-resolution / FSR state,
     * motion-vector availability, device tier, and power/thermal throttling guards.
     *
     * - Disables TAA cleanly whenever [taaRequested] is false, [postProcessingActive] is false,
     *   [deviceTier] is [DeviceTier.CONSTRAINED], or any power/thermal/GPU/conserve guard is active.
     * - Enables `preventFlickering` and `AABB_VARIANCE` with calibrated `varianceGamma` inside
     *   Filament's `[0.6, 1.25]` range on all unthrottled TAA presets (`HIGH`, `HIGH_ULTRA`, `ULTRA`).
     * - Enables `depthDisocclusion` on unthrottled `HIGH_ULTRA` (5) and `ULTRA` (6) presets on
     *   non-constrained device tiers.
     * - Coordinates `sharpness` with FSR 1.0 RCAS so `sharpness` stays `0.0f` whenever
     *   [fsrUpscalingActive] is true, and applies crispness recovery when TAA runs without FSR 1.0
     *   (stronger during `1.25f` TAA upscaling).
     */
    fun resolveTaaQuality(
        presetLevel: Int,
        taaRequested: Boolean = presetLevel >= 4,
        postProcessingActive: Boolean = true,
        dynamicResolutionActive: Boolean = false,
        fsrUpscalingActive: Boolean = false,
        motionVectorsEnabled: Boolean = true,
        batterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        thermalThrottling: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
        ),
    ): FilamentTaaQualityPlan {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val throttled = !powerPolicy.allowHighViewQuality ||
            batterySaver ||
            gpuOverloaded ||
            thermalThrottling ||
            !tierPolicy.allowHeavyPostAndAa
        val tier = presetLevel.coerceIn(0, 6)
        if (throttled || !taaRequested || !postProcessingActive) {
            return FilamentTaaQualityPlan.DISABLED
        }
        val taaUpscalingEnabled = dynamicResolutionActive && !fsrUpscalingActive
        val upscaling = if (taaUpscalingEnabled) {
            DEFAULT_TAA_UPSCALING_FACTOR
        } else {
            DISABLED_TAA_UPSCALING_FACTOR
        }
        val feedback = if (motionVectorsEnabled) {
            DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS
        } else {
            DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS
        }
        val depthDisocclusion = tier >= 5 && deviceTier != DeviceTier.CONSTRAINED
        val varianceGamma = when {
            !motionVectorsEnabled -> NO_MOTION_VECTORS_TAA_VARIANCE_GAMMA
            tier >= 6 -> ULTRA_TAA_VARIANCE_GAMMA
            tier == 5 -> HIGH_ULTRA_TAA_VARIANCE_GAMMA
            else -> HIGH_TAA_VARIANCE_GAMMA
        }.coerceIn(MIN_TAA_VARIANCE_GAMMA, MAX_TAA_VARIANCE_GAMMA)
        val sharpness = when {
            fsrUpscalingActive -> 0.0f
            taaUpscalingEnabled -> TAA_UPSCALING_SHARPNESS
            else -> TAA_NATIVE_SHARPNESS
        }
        return FilamentTaaQualityPlan(
            enabled = true,
            feedback = feedback,
            upscaling = upscaling,
            preventFlickering = true,
            boxType = FilamentTaaBoxType.AABB_VARIANCE,
            varianceGamma = varianceGamma,
            depthDisocclusion = depthDisocclusion,
            sharpness = sharpness,
        )
    }

    /**
     * Return `true` only when [next] differs from [previous], preventing redundant
     * `view.temporalAntiAliasingOptions` assignments (and Filament TAA shader recompilations)
     * during unrelated SSAO, SSR, bloom, or color-grading updates.
     */
    fun shouldUpdateTaaOptions(
        previous: FilamentTaaQualityPlan?,
        next: FilamentTaaQualityPlan,
    ): Boolean = previous != next

    /** Resolve the directional sun angular `shadowBulbRadius` (radians). */
    fun resolveSunShadowBulbRadius(): Float = SUN_SHADOW_BULB_RADIUS_RADIANS

    /**
     * Whether Filament's directional sun light should enable `LightManager.ShadowOptions.screenSpaceContactShadows`.
     *
     * When directional shadows are active at `shadowDetail >= 2` on unthrottled non-constrained
     * devices, directional light contact shadows own the single sun screen-space contact shadow
     * pass so the redundant full-resolution SSAO SSCT cone-trace stays disabled.
     */
    fun resolveSunContactShadowsEnabled(
        shadowDetail: Int,
        sunShadowsActive: Boolean = sunShadowsEnabled(shadowDetail),
        gpuOverloaded: Boolean = false,
        batterySaver: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Boolean = sunShadowsActive &&
        shadowDetail >= 2 &&
        !gpuOverloaded &&
        !batterySaver &&
        deviceTier != DeviceTier.CONSTRAINED

    /**
     * Resolve Filament `View.SoftShadowOptions` when `PCSS` is active, or `null` when `PCF` is
     * selected. Values stay within non-default mobile-safe bounds and cap `maxPenumbraRatio` to
     * avoid alpha-masked foliage ghosting.
     */
    fun resolveSoftShadowOptions(
        presetLevel: Int,
        shadowType: FilamentShadowType,
    ): FilamentSoftShadowPlan? {
        if (shadowType != FilamentShadowType.PCSS) return null
        val tier = presetLevel.coerceIn(0, 6)
        return if (tier >= 6) {
            FilamentSoftShadowPlan(
                penumbraScale = 0.85f,
                penumbraRatioScale = 0.85f,
                maxPenumbraRatio = 0.45f,
                maxSearchRadius = 0.035f,
            )
        } else {
            FilamentSoftShadowPlan(
                penumbraScale = 0.70f,
                penumbraRatioScale = 0.75f,
                maxPenumbraRatio = 0.35f,
                maxSearchRadius = 0.025f,
            )
        }
    }

    /**
     * Resolve Filament 1.81 view-level quality options from the 7-step graphics tier (`0` = Low
     * through `6` = Ultra) and active battery/thermal/GPU load throttles.
     *
     * - Always keeps FXAA anti-aliasing and temporal dithering active so lower tiers and throttled
     *   frames stay smooth without color banding.
     * - Progressively enables MSAA, SSAO, SSR (when [dynamicSkyIbl] is active), and upgrades
     *   shadow filtering from `PCF` to `PCSS` only on unthrottled [DeviceTier.HIGH_END] high tiers
     *   that can absorb ELVSM shadow-map memory overhead.
     * - Automatically steps down MSAA, SSAO, SSR, and `PCSS` shadows to lightweight `PCF`
     *   whenever [batterySaver], [gpuOverloaded], [thermalThrottling], or `CONSERVE` is active.
     */
    fun resolveViewQuality(
        presetLevel: Int,
        dynamicSkyIbl: Boolean = true,
        batterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        thermalThrottling: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
        ),
        dynamicResolutionActive: Boolean = false,
        fsrUpscalingActive: Boolean = false,
        motionVectorsSupported: Boolean = true,
        directionalContactShadowsActive: Boolean = presetLevel.coerceIn(0, 6) >= 4,
    ): FilamentViewQualityPlan {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val throttled = !powerPolicy.allowHighViewQuality ||
            batterySaver ||
            gpuOverloaded ||
            thermalThrottling ||
            !tierPolicy.allowHeavyPostAndAa
        val tier = presetLevel.coerceIn(0, 6)
        if (throttled) {
            return FilamentViewQualityPlan(
                antiAliasing = FilamentAntiAliasing.FXAA,
                dithering = tierPolicy.dithering,
                hdrColorBufferQuality = FilamentQualityLevel.MEDIUM,
                msaaEnabled = false,
                msaaSampleCount = 1,
                ssaoEnabled = false,
                ssaoQuality = FilamentQualityLevel.LOW,
                ssaoResolution = 0.5f,
                ssaoRadius = 0.30f,
                ssaoIntensity = 0f,
                ssaoBilateralThreshold = 0.08f,
                ssaoUpsampling = FilamentQualityLevel.LOW,
                ssaoBentNormals = false,
                ssaoSsctEnabled = false,
                ssrEnabled = FilamentSsrQualityPlan.DISABLED.enabled,
                ssrThickness = FilamentSsrQualityPlan.DISABLED.thickness,
                ssrBias = FilamentSsrQualityPlan.DISABLED.bias,
                ssrMaxDistance = FilamentSsrQualityPlan.DISABLED.maxDistance,
                ssrStride = FilamentSsrQualityPlan.DISABLED.stride,
                shadowType = FilamentShadowType.PCF,
                softShadowOptions = null,
                taaOptions = FilamentTaaQualityPlan.DISABLED,
            )
        }
        val hdrColorBufferQuality = if (
            tier >= 4 &&
            tierPolicy.hdrColorBufferQuality >= FilamentQualityLevel.HIGH
        ) {
            FilamentQualityLevel.HIGH
        } else {
            FilamentQualityLevel.MEDIUM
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
        val ssaoUpsampling = if (ssaoEnabled && ssaoResolution < 1.0f) {
            FilamentQualityLevel.HIGH
        } else {
            FilamentQualityLevel.LOW
        }
        val ssaoBentNormals = ssaoEnabled && tier >= 4
        val ssaoSsctEnabled = ssaoEnabled &&
            tier >= 5 &&
            deviceTier != DeviceTier.CONSTRAINED &&
            !directionalContactShadowsActive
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
        val ssrOptions = resolveSsrQuality(
            presetLevel = tier,
            ssrRequested = tier >= 4,
            dynamicSkyIbl = dynamicSkyIbl,
            batterySaver = batterySaver,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
            deviceTier = deviceTier,
            powerPolicy = powerPolicy,
        )
        val shadowType = if (tier >= 5 && tierPolicy.maxShadowType == FilamentShadowType.PCSS) {
            FilamentShadowType.PCSS
        } else {
            FilamentShadowType.PCF
        }
        val softShadowOptions = resolveSoftShadowOptions(tier, shadowType)
        val taaOptions = resolveTaaQuality(
            presetLevel = tier,
            taaRequested = tier >= 4,
            postProcessingActive = true,
            dynamicResolutionActive = dynamicResolutionActive,
            fsrUpscalingActive = fsrUpscalingActive,
            motionVectorsEnabled = motionVectorsSupported,
            batterySaver = batterySaver,
            gpuOverloaded = gpuOverloaded,
            thermalThrottling = thermalThrottling,
            deviceTier = deviceTier,
            powerPolicy = powerPolicy,
        )
        return FilamentViewQualityPlan(
            antiAliasing = FilamentAntiAliasing.FXAA,
            dithering = FilamentDithering.TEMPORAL,
            hdrColorBufferQuality = hdrColorBufferQuality,
            msaaEnabled = msaaSamples > 1,
            msaaSampleCount = msaaSamples,
            ssaoEnabled = ssaoEnabled,
            ssaoQuality = ssaoQuality,
            ssaoResolution = ssaoResolution,
            ssaoRadius = ssaoRadius,
            ssaoIntensity = ssaoIntensity,
            ssaoBilateralThreshold = ssaoBilateralThreshold,
            ssaoUpsampling = ssaoUpsampling,
            ssaoBentNormals = ssaoBentNormals,
            ssaoSsctEnabled = ssaoSsctEnabled,
            ssrEnabled = ssrOptions.enabled,
            ssrThickness = ssrOptions.thickness,
            ssrBias = ssrOptions.bias,
            ssrMaxDistance = ssrOptions.maxDistance,
            ssrStride = ssrOptions.stride,
            shadowType = shadowType,
            softShadowOptions = softShadowOptions,
            taaOptions = taaOptions,
        )
    }

    /**
     * Resolve Filament `View.FogOptions`.
     *
     * Enabled by default above water when `auroraFrame.fogDensity > 0.0005f` using Z-up-safe
     * flat distance fog (`height = 0f`, `heightFalloff = 0f`, `fogColorFromIbl = false`, and
     * `inScatteringSize = -1f`). Always disabled underwater (where dedicated Z-up water-fog
     * shaders handle attenuation), when `fogDensity <= 0.0005f`, or when explicitly disabled
     * via Diagnostics (`filter.showFilamentViewFog == false`).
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
        capOptionalPostFx: Boolean = false,
    ): Float {
        if (capOptionalPostFx || !showSky || !filter.showSky || !filter.showGodRays || filter.isolatedLocalId != null) return 0f
        if (!rawStrength.isFinite() || rawStrength <= 0.005f) return 0f
        return (rawStrength * 0.65f).coerceIn(0f, MAX_FILAMENT_GOD_RAYS_STRENGTH)
    }

    /** Bounded Filament sky-aurora strength respecting live diagnostic toggles. */
    fun resolveSkyAuroraStrength(
        rawStrength: Float,
        showSky: Boolean,
        filter: RenderDebugFilter = RenderDebugFilter(),
        capOptionalPostFx: Boolean = false,
    ): Float {
        if (capOptionalPostFx || !showSky || !filter.showSky || !filter.showSkyAurora || filter.isolatedLocalId != null) return 0f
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
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
            gpuOverloaded = gpuOverloaded,
        ),
    ): Boolean {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        if (!tierPolicy.allowWaterRefraction) return false
        if (!showWater || isolatedObject || isUnderwater) return false
        if (batterySaver || gpuOverloaded || !powerPolicy.allowWaterRefraction) return false
        // Low preset (shadowDetail <= 0) always uses fast analytic water, even with custom water prims.
        if (shadowDetail <= 0) return false
        if (!hasWaterPrims) {
            val altitudeAboveWater = cameraZ - regionWaterHeight
            if (altitudeAboveWater > REFRACTION_MAX_ALTITUDE_METERS) return false
            if (altitudeAboveWater > REFRACTION_LOOK_UP_ALTITUDE_METERS && cameraForwardZ > 0.15f) return false
        }
        return true
    }

    /**
     * Decide whether inactive offscreen [RefractionPass] targets should be released to reclaim VRAM.
     * Releases when `LOW` preset (`shadowDetail <= 0`), the active [deviceTier] policy disallows
     * water refraction (such as [DeviceTier.CONSTRAINED]), or the shared power/load policy disables
     * offscreen refraction (Battery Saver, GPU overload, thermal throttling, or `CONSERVE` mode),
     * while keeping targets allocated across transient frustum culls or brief camera tilts.
     */
    fun shouldReleaseRefractionTarget(
        shadowDetail: Int,
        powerPolicy: FilamentPowerLoadPolicy,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Boolean = shadowDetail <= 0 ||
        !RenderTierPolicy.forTier(deviceTier).allowWaterRefraction ||
        !powerPolicy.allowWaterRefraction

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

    /** Offscreen projector shadow redraw cadence during in-cone motion (every 3 frames). */
    const val PROJECTOR_SHADOW_MOTION_CADENCE_FRAMES: Int = 3

    /** Reduced offscreen projector shadow redraw cadence under moderate load (every 6 frames). */
    const val PROJECTOR_SHADOW_MODERATE_LOAD_CADENCE_FRAMES: Int = 6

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
     * offscreen shadow renders until [framesSinceLastRedraw] reaches [maxStaleFrames]. Projector
     * pose/frustum changes, structural scene changes, invalid targets, and first-active frames
     * redraw immediately; in-cone scene or avatar motion is throttled to
     * [PROJECTOR_SHADOW_MOTION_CADENCE_FRAMES] (or [PROJECTOR_SHADOW_MODERATE_LOAD_CADENCE_FRAMES]
     * when [moderateLoad] is true).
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
        moderateLoad: Boolean = false,
        maxStaleFrames: Int = PROJECTOR_SHADOW_MAX_STALE_FRAMES,
    ): Boolean {
        if (!hasValidTarget || !wasActivePreviousFrame || previousProjector == null) {
            return true
        }
        if (structuralVersionChanged || hasProjectorShadowPoseChanged(previousProjector, currentProjector)) {
            return true
        }
        if (hasSceneMotion || avatarMoved) {
            val cadence = if (moderateLoad) {
                PROJECTOR_SHADOW_MODERATE_LOAD_CADENCE_FRAMES
            } else {
                PROJECTOR_SHADOW_MOTION_CADENCE_FRAMES
            }
            return framesSinceLastRedraw >= minOf(cadence, maxStaleFrames)
        }
        return framesSinceLastRedraw >= maxStaleFrames
    }

    // --- Amortized Local Reflection Probe Cubemap Capture & Planar Mirror Pass Gating ---

    /** Dynamic local reflection probe face recapture cadence under normal load (1 face every 2 frames). */
    const val LOCAL_PROBE_DYNAMIC_FACE_CADENCE_NORMAL_FRAMES: Int = 2

    /** Dynamic local reflection probe face recapture cadence under moderate load (1 face every 4 frames). */
    const val LOCAL_PROBE_DYNAMIC_FACE_CADENCE_MODERATE_FRAMES: Int = 4

    /** Minimum eye translation (meters) before a stationary camera triggers a planar mirror redraw. */
    const val PLANAR_MIRROR_CAMERA_POS_EPSILON_METERS: Float = 0.04f

    /** Minimum forward-direction delta (`1 - dot`) before a stationary camera triggers a mirror redraw. */
    const val PLANAR_MIRROR_CAMERA_DIR_EPSILON: Float = 0.0002f

    /** Large camera jump (meters) that bypasses mirror cadence throttling. */
    const val PLANAR_MIRROR_CAMERA_SNAP_METERS: Float = 1.5f

    /** Large camera rotation (`1 - dot`) that bypasses mirror cadence throttling. */
    const val PLANAR_MIRROR_CAMERA_SNAP_DIR_DELTA: Float = 0.04f

    /** Planar mirror redraw cadence during steady camera motion (every frame under FULL budget). */
    const val PLANAR_MIRROR_STEADY_CADENCE_FRAMES: Int = 1

    /** Reduced planar mirror redraw cadence under moderate load (every 2nd frame). */
    const val PLANAR_MIRROR_MODERATE_LOAD_CADENCE_FRAMES: Int = 2

    /** Maximum frames to hold a cached planar mirror target while stationary before refreshing animated content. */
    const val PLANAR_MIRROR_MAX_STALE_FRAMES: Int = 15

    /**
     * Face-capture cadence (frames between consecutive faces) for ongoing refreshes of a
     * dynamic (`probe.isDynamic == true`) local reflection probe.
     */
    fun localProbeDynamicFaceCadenceFrames(moderateLoad: Boolean): Int = if (moderateLoad) {
        LOCAL_PROBE_DYNAMIC_FACE_CADENCE_MODERATE_FRAMES
    } else {
        LOCAL_PROBE_DYNAMIC_FACE_CADENCE_NORMAL_FRAMES
    }

    /** Resolved local reflection probe cubemap resolution, mip count, and 2x2 SH readback mip level. */
    data class LocalProbeResolutionSpec(
        val size: Int,
        val mipLevels: Int,
    ) {
        /** Mip level whose face dimensions are 2x2 texels (`mipLevels - 2`: 64->5, 128->6, 256->7). */
        val shReadbackMipLevel: Int
            get() = (mipLevels - 2).coerceAtLeast(0)
    }

    const val LOCAL_PROBE_SIZE_LOW: Int = 64
    const val LOCAL_PROBE_LEVELS_LOW: Int = 7
    const val LOCAL_PROBE_SIZE_STANDARD: Int = 128
    const val LOCAL_PROBE_LEVELS_STANDARD: Int = 8
    const val LOCAL_PROBE_SIZE_HIGH: Int = 256
    const val LOCAL_PROBE_LEVELS_HIGH: Int = 9

    /**
     * Resolve the target local reflection probe cubemap resolution and mip count from [deviceTier],
     * graphics [presetLevel] (`0` = Low .. `6` = Ultra), [powerPolicy], and [moderateLoad].
     *
     * - `HIGH_END` with High or Ultra presets (`presetLevel >= 4`) under normal load -> 256x256 (9 mips).
     * - `STANDARD` (or `HIGH_END` below High) with Medium or higher presets (`presetLevel >= 2`)
     *   under normal load -> 128x128 (8 mips).
     * - Low presets (`presetLevel <= 1`), [moderateLoad], `CONSTRAINED` tier, or constrained
     *   [powerPolicy] -> 64x64 (7 mips).
     */
    fun resolveLocalProbeResolution(
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        presetLevel: Int = 2,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        moderateLoad: Boolean = false,
    ): LocalProbeResolutionSpec {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        if (!tierPolicy.allowLocalProbeCapture || powerPolicy.isConstrained || moderateLoad || presetLevel <= 1) {
            return LocalProbeResolutionSpec(LOCAL_PROBE_SIZE_LOW, LOCAL_PROBE_LEVELS_LOW)
        }
        val maxSize = tierPolicy.maxLocalProbeCubemapSize
        if (deviceTier == DeviceTier.HIGH_END && presetLevel >= 4 && maxSize >= LOCAL_PROBE_SIZE_HIGH) {
            return LocalProbeResolutionSpec(LOCAL_PROBE_SIZE_HIGH, LOCAL_PROBE_LEVELS_HIGH)
        }
        if (presetLevel >= 2 && maxSize >= LOCAL_PROBE_SIZE_STANDARD) {
            return LocalProbeResolutionSpec(LOCAL_PROBE_SIZE_STANDARD, LOCAL_PROBE_LEVELS_STANDARD)
        }
        return LocalProbeResolutionSpec(LOCAL_PROBE_SIZE_LOW, LOCAL_PROBE_LEVELS_LOW)
    }

    /**
     * Decide whether amortized local reflection probe cubemap capture should run on the current
     * frame. Disabled when dynamic sky IBL is off, an object is isolated in diagnostics, on
     * [DeviceTier.CONSTRAINED], when [powerPolicy] is constrained, or when the active frame
     * governor budget sets [allowLocalProbeCapture] to `false`.
     */
    fun shouldRunLocalProbeCapture(
        dynamicSkyIbl: Boolean,
        isolatedObject: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        allowLocalProbeCapture: Boolean = true,
    ): Boolean {
        if (!dynamicSkyIbl || isolatedObject || !allowLocalProbeCapture) return false
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        if (!tierPolicy.allowLocalProbeCapture) return false
        return powerPolicy.allowLocalProbeCapture
    }

    /**
     * Decide whether inactive local reflection probe offscreen cubemap targets should be released
     * to reclaim VRAM.
     */
    fun shouldReleaseLocalProbeTargets(
        dynamicSkyIbl: Boolean,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        allowLocalProbeCapture: Boolean = true,
    ): Boolean {
        if (!dynamicSkyIbl || !allowLocalProbeCapture) return true
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        return !tierPolicy.allowLocalProbeCapture || !powerPolicy.allowLocalProbeCapture
    }

    /**
     * Decide whether the dedicated offscreen `PlanarMirrorPass` should run on the current frame.
     * Disabled on [DeviceTier.CONSTRAINED], low preset (`shadowDetail <= 0`), object isolation,
     * whenever [powerPolicy] is constrained, or when the active frame governor budget sets
     * [allowPlanarMirrors] to `false`.
     */
    fun shouldRunPlanarMirrorPass(
        isolatedObject: Boolean = false,
        shadowDetail: Int = 2,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        allowPlanarMirrors: Boolean = true,
    ): Boolean {
        if (isolatedObject || shadowDetail <= 0 || !allowPlanarMirrors) return false
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        if (!tierPolicy.allowPlanarMirrors) return false
        return powerPolicy.allowPlanarMirrors
    }

    /**
     * Decide whether inactive offscreen `PlanarMirrorPass` targets should be released to reclaim VRAM.
     */
    fun shouldReleasePlanarMirrorTarget(
        shadowDetail: Int,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        allowPlanarMirrors: Boolean = true,
    ): Boolean {
        if (shadowDetail <= 0 || !allowPlanarMirrors) return true
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        return !tierPolicy.allowPlanarMirrors || !powerPolicy.allowPlanarMirrors
    }

    /**
     * Decide whether to re-render the offscreen `PlanarMirrorPass` on the current frame or reuse
     * the previously rendered reflection texture. Stationary cameras reuse the cached mirror target
     * until [PLANAR_MIRROR_MAX_STALE_FRAMES] or a structural scene change occurs; mirror switches,
     * invalid targets, and large camera snaps redraw immediately.
     */
    fun shouldRedrawPlanarMirrorPass(
        hasValidTarget: Boolean,
        wasActivePreviousFrame: Boolean,
        framesSinceLastRedraw: Int,
        previousMirrorLocalId: Long?,
        currentMirrorLocalId: Long,
        previousPose: CameraPose?,
        currentPose: CameraPose,
        structuralVersionChanged: Boolean = false,
        moderateLoad: Boolean = false,
    ): Boolean {
        if (!hasValidTarget ||
            !wasActivePreviousFrame ||
            previousPose == null ||
            previousMirrorLocalId != currentMirrorLocalId ||
            structuralVersionChanged
        ) {
            return true
        }
        val dx = currentPose.eye.x - previousPose.eye.x
        val dy = currentPose.eye.y - previousPose.eye.y
        val dz = currentPose.eye.z - previousPose.eye.z
        val posDeltaSq = dx * dx + dy * dy + dz * dz
        val prevFwd = (previousPose.center - previousPose.eye).normalized()
        val currFwd = (currentPose.center - currentPose.eye).normalized()
        val dirDelta = 1f - prevFwd.dot(currFwd).coerceIn(-1f, 1f)

        if (posDeltaSq >= PLANAR_MIRROR_CAMERA_SNAP_METERS * PLANAR_MIRROR_CAMERA_SNAP_METERS ||
            dirDelta >= PLANAR_MIRROR_CAMERA_SNAP_DIR_DELTA
        ) {
            return true
        }

        val cameraMoved = posDeltaSq >= PLANAR_MIRROR_CAMERA_POS_EPSILON_METERS * PLANAR_MIRROR_CAMERA_POS_EPSILON_METERS ||
            dirDelta >= PLANAR_MIRROR_CAMERA_DIR_EPSILON

        if (!cameraMoved) {
            return framesSinceLastRedraw >= PLANAR_MIRROR_MAX_STALE_FRAMES
        }

        val cadence = if (moderateLoad) {
            PLANAR_MIRROR_MODERATE_LOAD_CADENCE_FRAMES
        } else {
            PLANAR_MIRROR_STEADY_CADENCE_FRAMES
        }
        return framesSinceLastRedraw >= cadence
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
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Int {
        if (shadowDetail <= 0) return 0
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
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
        val resolved = if (safeReduction > 0) {
            minOf(reduced, (baseCascades - safeReduction).coerceAtLeast(1))
        } else {
            reduced
        }
        return resolved.coerceAtMost(tierPolicy.maxSunShadowCascades)
    }

    /**
     * Maximum square shadow-map resolution under current quality and load conditions.
     */
    fun resolveShadowMapMaxSize(
        shadowDetail: Int,
        gpuOverloaded: Boolean = false,
        batterySaver: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): Int {
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val base = when {
            gpuOverloaded || batterySaver -> 1024
            shadowDetail <= 1 -> 1024
            shadowDetail == 2 -> 1536
            else -> 2048
        }
        return base.coerceAtMost(tierPolicy.maxShadowMapSize)
    }

    /**
     * Returns whether water surfaces (region water and Killer Frost water prims) should switch to
     * the directional shadow-receiving `water_lit.mat` material and enable `receiveShadows(true)`.
     *
     * Constrained devices, shadow-disabled configurations, Battery Saver frames, GPU overload /
     * cascade reduction, thermal throttling, and `CONSERVE` budget mode always keep the fast unlit
     * `water.mat` path.
     */
    fun shouldUseLitWaterShadows(
        sunShadowsActive: Boolean,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        batterySaver: Boolean = false,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
        ),
    ): Boolean = sunShadowsActive &&
        !batterySaver &&
        powerPolicy.allowLitWaterShadows &&
        deviceTier != DeviceTier.CONSTRAINED

    /**
     * Convenience overload resolving directional sun shadow activity from [shadowDetail] and live
     * load guards before applying [shouldUseLitWaterShadows].
     */
    fun shouldUseLitWaterShadows(
        shadowDetail: Int,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        batterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        cascadeReduction: Int = 0,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaver,
            gpuOverloaded = gpuOverloaded || cascadeReduction > 0,
        ),
    ): Boolean {
        val cascades = resolveSunCascadeCount(
            shadowDetail = shadowDetail,
            gpuOverloaded = gpuOverloaded,
            batterySaver = batterySaver,
            cascadeReduction = cascadeReduction,
            deviceTier = deviceTier,
        )
        val sunShadowsActive = sunShadowsEnabled(shadowDetail) && cascades > 0
        val effectivePowerPolicy = powerPolicy.copy(
            batterySaverEnabled = powerPolicy.batterySaverEnabled || batterySaver,
            gpuOverloaded = powerPolicy.gpuOverloaded || gpuOverloaded || cascadeReduction > 0,
        )
        return shouldUseLitWaterShadows(
            sunShadowsActive = sunShadowsActive,
            deviceTier = deviceTier,
            batterySaver = batterySaver,
            powerPolicy = effectivePowerPolicy,
        )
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
