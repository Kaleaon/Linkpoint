package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier

/**
 * Deterministic per-[DeviceTier] rendering and native material-cache ceilings shared across
 * Filament (`WorldRenderer`), OpenGL ES (`GlesWorldRenderer`), `AdaptiveFrameGovernor`,
 * `FilamentRenderPolicy`, `WorldRenderOptimization`, and `Materials`.
 *
 * Pure-JVM model in `:core` with zero Android framework imports so all tier decisions run
 * in fast host unit tests without mutating user preferences.
 */
data class RenderTierPolicy(
    val tier: DeviceTier,
    /** Maximum dynamic-resolution scale factor permitted on this tier (`1.0f` = native). */
    val dynamicResMaxScale: Float,
    /** Minimum dynamic-resolution scale floor permitted on this tier. */
    val dynamicResMinScale: Float,
    /** Whether high-quality upscaling is allowed when dynamic resolution is active. */
    val allowHighQualityUpscaling: Boolean,
    /** Whether dynamic resolution scaling is forced active even when the user toggle is off. */
    val forceDynamicResolution: Boolean,
    /** Maximum dithering mode permitted on this tier. */
    val dithering: FilamentDithering,
    /** Maximum directional sun shadow cascade count permitted on this tier. */
    val maxSunShadowCascades: Int,
    /** Maximum square shadow-map resolution (px) permitted on this tier. */
    val maxShadowMapSize: Int,
    /** Maximum Filament shadow filtering type permitted on this tier. */
    val maxShadowType: FilamentShadowType,
    /** Maximum Filament `View.RenderQuality.hdrColorBuffer` precision permitted on this tier. */
    val hdrColorBufferQuality: FilamentQualityLevel = FilamentQualityLevel.MEDIUM,
    /** Whether offscreen behind-water refraction passes are permitted on this tier. */
    val allowWaterRefraction: Boolean,
    /** Whether amortized local reflection probe cubemap capture is permitted on this tier. */
    val allowLocalProbeCapture: Boolean = allowWaterRefraction,
    /** Whether dedicated offscreen planar mirror passes are permitted on this tier. */
    val allowPlanarMirrors: Boolean = allowWaterRefraction,
    /** Whether MSAA (> 1x), TAA, SSAO, and SSR are permitted on this tier. */
    val allowHeavyPostAndAa: Boolean,
    /** Whether optional post-FX (bloom, depth of field, weather precipitation) are capped off. */
    val capOptionalPostFx: Boolean,
    /** Maximum cached unlit `MaterialInstance` slots in `Materials`. */
    val maxUnlitMaterialInstances: Int,
    /** Maximum cached opaque lit `MaterialInstance` slots in `Materials`. */
    val maxLitMaterialInstances: Int,
    /** Maximum cached masked lit `MaterialInstance` slots in `Materials`. */
    val maxLitMaskedMaterialInstances: Int,
    /** Maximum cached transparent lit `MaterialInstance` slots in `Materials`. */
    val maxLitBlendMaterialInstances: Int,
    /** Maximum active diagnostic category beacons permitted on this tier. */
    val maxCategoryBeacons: Int = STANDARD_MAX_CATEGORY_BEACONS,
) {
    /** Total bounded `MaterialInstance` slots across all four `Materials` caches. */
    val totalMaterialCacheSlots: Int
        get() = maxUnlitMaterialInstances +
            maxLitMaterialInstances +
            maxLitMaskedMaterialInstances +
            maxLitBlendMaterialInstances

    companion object {
        const val CONSTRAINED_DYNAMIC_RES_MAX_SCALE: Float = 0.80f
        const val CONSTRAINED_DYNAMIC_RES_MIN_SCALE: Float = 0.55f
        const val STANDARD_DYNAMIC_RES_MAX_SCALE: Float = 1.0f
        const val STANDARD_DYNAMIC_RES_MIN_SCALE: Float = 0.70f

        const val CONSTRAINED_MAX_SUN_CASCADES: Int = 1
        const val STANDARD_MAX_SUN_CASCADES: Int = 4

        const val CONSTRAINED_MAX_SHADOW_MAP_SIZE: Int = 1024
        const val STANDARD_MAX_SHADOW_MAP_SIZE: Int = 2048

        const val CONSTRAINED_MAX_UNLIT_INSTANCES: Int = 256
        const val CONSTRAINED_MAX_LIT_INSTANCES: Int = 256
        const val CONSTRAINED_MAX_LIT_MASKED_INSTANCES: Int = 128
        const val CONSTRAINED_MAX_LIT_BLEND_INSTANCES: Int = 128

        const val STANDARD_MAX_UNLIT_INSTANCES: Int = 512
        const val STANDARD_MAX_LIT_INSTANCES: Int = 512
        const val STANDARD_MAX_LIT_MASKED_INSTANCES: Int = 256
        const val STANDARD_MAX_LIT_BLEND_INSTANCES: Int = 256

        const val CONSTRAINED_MAX_CATEGORY_BEACONS: Int = 16
        const val STANDARD_MAX_CATEGORY_BEACONS: Int = BeaconClassifier.DEFAULT_MAX_BEACONS

        val CONSTRAINED: RenderTierPolicy = RenderTierPolicy(
            tier = DeviceTier.CONSTRAINED,
            dynamicResMaxScale = CONSTRAINED_DYNAMIC_RES_MAX_SCALE,
            dynamicResMinScale = CONSTRAINED_DYNAMIC_RES_MIN_SCALE,
            allowHighQualityUpscaling = false,
            forceDynamicResolution = true,
            dithering = FilamentDithering.NONE,
            maxSunShadowCascades = CONSTRAINED_MAX_SUN_CASCADES,
            maxShadowMapSize = CONSTRAINED_MAX_SHADOW_MAP_SIZE,
            maxShadowType = FilamentShadowType.PCF,
            hdrColorBufferQuality = FilamentQualityLevel.MEDIUM,
            allowWaterRefraction = false,
            allowHeavyPostAndAa = false,
            capOptionalPostFx = true,
            maxUnlitMaterialInstances = CONSTRAINED_MAX_UNLIT_INSTANCES,
            maxLitMaterialInstances = CONSTRAINED_MAX_LIT_INSTANCES,
            maxLitMaskedMaterialInstances = CONSTRAINED_MAX_LIT_MASKED_INSTANCES,
            maxLitBlendMaterialInstances = CONSTRAINED_MAX_LIT_BLEND_INSTANCES,
            maxCategoryBeacons = CONSTRAINED_MAX_CATEGORY_BEACONS,
        )

        val STANDARD: RenderTierPolicy = RenderTierPolicy(
            tier = DeviceTier.STANDARD,
            dynamicResMaxScale = STANDARD_DYNAMIC_RES_MAX_SCALE,
            dynamicResMinScale = STANDARD_DYNAMIC_RES_MIN_SCALE,
            allowHighQualityUpscaling = true,
            forceDynamicResolution = false,
            dithering = FilamentDithering.TEMPORAL,
            maxSunShadowCascades = STANDARD_MAX_SUN_CASCADES,
            maxShadowMapSize = STANDARD_MAX_SHADOW_MAP_SIZE,
            maxShadowType = FilamentShadowType.PCSS,
            hdrColorBufferQuality = FilamentQualityLevel.HIGH,
            allowWaterRefraction = true,
            allowHeavyPostAndAa = true,
            capOptionalPostFx = false,
            maxUnlitMaterialInstances = STANDARD_MAX_UNLIT_INSTANCES,
            maxLitMaterialInstances = STANDARD_MAX_LIT_INSTANCES,
            maxLitMaskedMaterialInstances = STANDARD_MAX_LIT_MASKED_INSTANCES,
            maxLitBlendMaterialInstances = STANDARD_MAX_LIT_BLEND_INSTANCES,
            maxCategoryBeacons = STANDARD_MAX_CATEGORY_BEACONS,
        )

        val HIGH_END: RenderTierPolicy = STANDARD.copy(tier = DeviceTier.HIGH_END)

        fun forTier(tier: DeviceTier): RenderTierPolicy = when (tier) {
            DeviceTier.CONSTRAINED -> CONSTRAINED
            DeviceTier.STANDARD -> STANDARD
            DeviceTier.HIGH_END -> HIGH_END
        }
    }
}
