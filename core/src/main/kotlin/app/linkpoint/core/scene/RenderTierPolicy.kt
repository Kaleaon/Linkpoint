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
    /** Maximum square local reflection probe cubemap dimension (px) permitted on this tier (`0` = disabled). */
    val maxLocalProbeCubemapSize: Int = if (allowLocalProbeCapture) STANDARD_MAX_LOCAL_PROBE_CUBEMAP_SIZE else CONSTRAINED_MAX_LOCAL_PROBE_CUBEMAP_SIZE,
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
    /** Whether lit translucent blending (`prim_lit_blend` / `prim_lit_blend_2pass`) is permitted on this tier. */
    val allowLitBlend: Boolean = true,
    /** Whether two-pass double-sided blending (`prim_lit_blend_2pass` / `prim_blend_2pass`) is permitted on this tier. */
    val allowTwoPassBlend: Boolean = true,
    /** Square pixel dimension for Filament PBR terrain normal/MR `SAMPLER_2D_ARRAY` textures. */
    val terrainPbrArrayDimension: Int = STANDARD_TERRAIN_PBR_ARRAY_DIMENSION,
    /** Maximum cached CPU-side PBR terrain normal/MR slice `ByteArray` entries in `TerrainPbrSliceCache`. */
    val maxTerrainPbrSliceCacheEntries: Int = STANDARD_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES,
    /** Maximum media texture dimension (px) permitted on this tier. */
    val maxMediaTextureDimension: Int = STANDARD_MAX_MEDIA_TEXTURE_DIMENSION,
    /** Whether secondary PBR/legacy material maps (normal, metallic-roughness/specular, emissive) are allowed. */
    val allowSecondaryMaterialMaps: Boolean = true,
    /** Integer divisor applied to base-color target dimension when fetching secondary material maps (`1` = full). */
    val secondaryMapDimensionDivisor: Int = STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR,
    /** Hard maximum square dimension (px) for secondary material maps on this tier. */
    val secondaryMapMaxDimension: Int = UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION,
    /** Maximum camera distance (meters) at which secondary material maps are fetched and bound. */
    val secondaryMapMaxDistanceMeters: Float = UNRESTRICTED_SECONDARY_MAP_DISTANCE_METERS,
    /** Maximum active diagnostic category beacons permitted on this tier. */
    val maxCategoryBeacons: Int = STANDARD_MAX_CATEGORY_BEACONS,
) {
    /** Total bounded `MaterialInstance` slots across all four `Materials` caches. */
    val totalMaterialCacheSlots: Int
        get() = maxUnlitMaterialInstances +
            maxLitMaterialInstances +
            maxLitMaskedMaterialInstances +
            maxLitBlendMaterialInstances

    /**
     * Returns whether secondary material maps are permitted at [distanceMeters] on this tier,
     * applying [hysteresisMeters] when [currentlyBound] is `true` so objects hovering near the
     * distance cutoff do not oscillate between bound and unbound materials.
     */
    fun allowsSecondaryMapsAtDistance(
        distanceMeters: Float,
        currentlyBound: Boolean = false,
        hysteresisMeters: Float = DEFAULT_SECONDARY_MAP_DISTANCE_HYSTERESIS_METERS,
    ): Boolean {
        if (!allowSecondaryMaterialMaps) return false
        if (!secondaryMapMaxDistanceMeters.isFinite()) return true
        if (!distanceMeters.isFinite()) return false
        val safeHysteresis = if (currentlyBound) hysteresisMeters.coerceAtLeast(0f) else 0f
        return distanceMeters <= secondaryMapMaxDistanceMeters + safeHysteresis
    }

    /**
     * Resolves the secondary-map target max dimension for a face whose base-color texture uses
     * [baseTargetDimension], clamping to [secondaryMapMaxDimension] while preserving [baseTargetDimension]
     * untouched when [secondaryMapDimensionDivisor] is `1` and [secondaryMapMaxDimension] is not lower.
     */
    fun resolveSecondaryMapTargetDimension(
        baseTargetDimension: Int,
        minDimension: Int = MIN_SECONDARY_MAP_DIMENSION,
    ): Int {
        if (!allowSecondaryMaterialMaps) return 0
        val safeBase = baseTargetDimension.coerceAtLeast(1)
        val safeDivisor = secondaryMapDimensionDivisor.coerceAtLeast(1)
        val safeMax = secondaryMapMaxDimension.coerceAtLeast(1)
        if (safeDivisor == 1 && safeMax >= safeBase) return safeBase
        val scaled = (safeBase / safeDivisor).coerceAtLeast(1)
        val floorDim = minOf(safeBase, minDimension.coerceAtLeast(1), safeMax)
        return scaled.coerceAtLeast(floorDim).coerceAtMost(safeMax)
    }

    /**
     * Returns whether the Filament material identified by [name] is enabled on this tier.
     *
     * On [DeviceTier.CONSTRAINED], optional post-FX (`aurora_sky`, `god_rays`), local reflection
     * probe GGX prefiltering (`probe_ggx_prefilter`), dedicated planar mirrors (`prim_mirror`),
     * directional shadow-receiving water (`water_lit`), lit translucent blending
     * (`prim_lit_blend`), and two-pass blend materials (`prim_blend_2pass`, `prim_lit_blend_2pass`)
     * are disabled, while `beacon`, `weather_precip`, and remaining core world materials remain
     * enabled.
     */
    fun isMaterialEnabled(name: String): Boolean = when (name) {
        MATERIAL_AURORA_SKY,
        MATERIAL_GOD_RAYS,
        -> !capOptionalPostFx

        MATERIAL_PROBE_GGX_PREFILTER -> allowLocalProbeCapture

        MATERIAL_PRIM_MIRROR -> allowPlanarMirrors

        MATERIAL_WATER_LIT -> tier != DeviceTier.CONSTRAINED

        MATERIAL_PRIM_BLEND_2PASS -> allowTwoPassBlend

        MATERIAL_PRIM_LIT_BLEND -> allowLitBlend

        MATERIAL_PRIM_LIT_BLEND_2PASS -> allowLitBlend && allowTwoPassBlend

        else -> true
    }

    /**
     * Returns the ordered subset of [optionalNames] enabled on this tier.
     */
    fun filterOptionalMaterialNames(optionalNames: List<String>): List<String> = optionalNames.filter(::isMaterialEnabled)

    /**
     * Returns the ordered subset of [materialNames] eligible for background shader variant warmup
     * on this tier, omitting disabled tier materials and skipping two-pass blend variants when
     * [allowTwoPassBlend] is `false`.
     */
    fun filterWarmupMaterialNames(
        materialNames: List<String>,
        allowTwoPassBlend: Boolean = true,
    ): List<String> = materialNames.filter { name ->
        isMaterialEnabled(name) && (allowTwoPassBlend || !isTwoPassBlendMaterial(name))
    }

    /**
     * Returns the ordered subset of [candidateNames] that are enabled on this tier and not yet
     * present in [loadedNames]. Used when upgrading to a higher [DeviceTier] at runtime.
     */
    fun missingEnabledMaterials(
        candidateNames: List<String>,
        loadedNames: Set<String>,
    ): List<String> = candidateNames.filter { name ->
        isMaterialEnabled(name) && name !in loadedNames
    }

    companion object {
        const val CONSTRAINED_DYNAMIC_RES_MAX_SCALE: Float = 0.80f
        const val CONSTRAINED_DYNAMIC_RES_MIN_SCALE: Float = 0.55f
        const val STANDARD_DYNAMIC_RES_MAX_SCALE: Float = 1.0f
        const val STANDARD_DYNAMIC_RES_MIN_SCALE: Float = 0.70f

        const val CONSTRAINED_MAX_SUN_CASCADES: Int = 1
        const val STANDARD_MAX_SUN_CASCADES: Int = 4

        const val CONSTRAINED_MAX_SHADOW_MAP_SIZE: Int = 1024
        const val STANDARD_MAX_SHADOW_MAP_SIZE: Int = 2048

        const val CONSTRAINED_MAX_LOCAL_PROBE_CUBEMAP_SIZE: Int = 0
        const val STANDARD_MAX_LOCAL_PROBE_CUBEMAP_SIZE: Int = 128
        const val HIGH_END_MAX_LOCAL_PROBE_CUBEMAP_SIZE: Int = 256

        const val CONSTRAINED_MAX_UNLIT_INSTANCES: Int = 256
        const val CONSTRAINED_MAX_LIT_INSTANCES: Int = 256
        const val CONSTRAINED_MAX_LIT_MASKED_INSTANCES: Int = 128
        const val CONSTRAINED_MAX_LIT_BLEND_INSTANCES: Int = 0

        const val STANDARD_MAX_UNLIT_INSTANCES: Int = 512
        const val STANDARD_MAX_LIT_INSTANCES: Int = 512
        const val STANDARD_MAX_LIT_MASKED_INSTANCES: Int = 256
        const val STANDARD_MAX_LIT_BLEND_INSTANCES: Int = 256

        const val CONSTRAINED_TERRAIN_PBR_ARRAY_DIMENSION: Int = 256
        const val STANDARD_TERRAIN_PBR_ARRAY_DIMENSION: Int = 512

        const val CONSTRAINED_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES: Int = 4
        const val STANDARD_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES: Int = 8

        const val CONSTRAINED_MAX_MEDIA_TEXTURE_DIMENSION: Int = 256
        const val STANDARD_MAX_MEDIA_TEXTURE_DIMENSION: Int = 1024
        const val HIGH_END_MAX_MEDIA_TEXTURE_DIMENSION: Int = 2048

        const val CONSTRAINED_SECONDARY_MAP_DIMENSION_DIVISOR: Int = 2
        const val CONSTRAINED_SECONDARY_MAP_MAX_DIMENSION: Int = 256
        const val CONSTRAINED_SECONDARY_MAP_MAX_DISTANCE_METERS: Float = 24f

        const val STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR: Int = 1
        const val UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION: Int = Int.MAX_VALUE
        const val UNRESTRICTED_SECONDARY_MAP_DISTANCE_METERS: Float = Float.POSITIVE_INFINITY
        const val MIN_SECONDARY_MAP_DIMENSION: Int = 64
        const val DEFAULT_SECONDARY_MAP_DISTANCE_HYSTERESIS_METERS: Float = 4f

        const val CONSTRAINED_MAX_CATEGORY_BEACONS: Int = 16
        const val STANDARD_MAX_CATEGORY_BEACONS: Int = BeaconClassifier.DEFAULT_MAX_BEACONS

        const val MATERIAL_AURORA_SKY: String = "aurora_sky"
        const val MATERIAL_GOD_RAYS: String = "god_rays"
        const val MATERIAL_PROBE_GGX_PREFILTER: String = "probe_ggx_prefilter"
        const val MATERIAL_PRIM_MIRROR: String = "prim_mirror"
        const val MATERIAL_WATER_LIT: String = "water_lit"
        const val MATERIAL_PRIM_BLEND_2PASS: String = "prim_blend_2pass"
        const val MATERIAL_PRIM_LIT_BLEND: String = "prim_lit_blend"
        const val MATERIAL_PRIM_LIT_BLEND_2PASS: String = "prim_lit_blend_2pass"

        fun isTwoPassBlendMaterial(name: String): Boolean = name == MATERIAL_PRIM_BLEND_2PASS || name == MATERIAL_PRIM_LIT_BLEND_2PASS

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
            allowLitBlend = false,
            allowTwoPassBlend = false,
            terrainPbrArrayDimension = CONSTRAINED_TERRAIN_PBR_ARRAY_DIMENSION,
            maxTerrainPbrSliceCacheEntries = CONSTRAINED_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES,
            maxMediaTextureDimension = CONSTRAINED_MAX_MEDIA_TEXTURE_DIMENSION,
            allowSecondaryMaterialMaps = true,
            secondaryMapDimensionDivisor = CONSTRAINED_SECONDARY_MAP_DIMENSION_DIVISOR,
            secondaryMapMaxDimension = CONSTRAINED_SECONDARY_MAP_MAX_DIMENSION,
            secondaryMapMaxDistanceMeters = CONSTRAINED_SECONDARY_MAP_MAX_DISTANCE_METERS,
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
            maxShadowType = FilamentShadowType.PCF,
            hdrColorBufferQuality = FilamentQualityLevel.HIGH,
            allowWaterRefraction = true,
            allowHeavyPostAndAa = true,
            capOptionalPostFx = false,
            maxUnlitMaterialInstances = STANDARD_MAX_UNLIT_INSTANCES,
            maxLitMaterialInstances = STANDARD_MAX_LIT_INSTANCES,
            maxLitMaskedMaterialInstances = STANDARD_MAX_LIT_MASKED_INSTANCES,
            maxLitBlendMaterialInstances = STANDARD_MAX_LIT_BLEND_INSTANCES,
            allowLitBlend = true,
            allowTwoPassBlend = true,
            terrainPbrArrayDimension = STANDARD_TERRAIN_PBR_ARRAY_DIMENSION,
            maxTerrainPbrSliceCacheEntries = STANDARD_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES,
            maxMediaTextureDimension = STANDARD_MAX_MEDIA_TEXTURE_DIMENSION,
            allowSecondaryMaterialMaps = true,
            secondaryMapDimensionDivisor = STANDARD_SECONDARY_MAP_DIMENSION_DIVISOR,
            secondaryMapMaxDimension = UNRESTRICTED_SECONDARY_MAP_MAX_DIMENSION,
            secondaryMapMaxDistanceMeters = UNRESTRICTED_SECONDARY_MAP_DISTANCE_METERS,
            maxCategoryBeacons = STANDARD_MAX_CATEGORY_BEACONS,
        )

        val HIGH_END: RenderTierPolicy = STANDARD.copy(
            tier = DeviceTier.HIGH_END,
            maxShadowType = FilamentShadowType.PCSS,
            maxLocalProbeCubemapSize = HIGH_END_MAX_LOCAL_PROBE_CUBEMAP_SIZE,
            maxMediaTextureDimension = HIGH_END_MAX_MEDIA_TEXTURE_DIMENSION,
        )

        fun forTier(tier: DeviceTier): RenderTierPolicy = when (tier) {
            DeviceTier.CONSTRAINED -> CONSTRAINED
            DeviceTier.STANDARD -> STANDARD
            DeviceTier.HIGH_END -> HIGH_END
        }
    }
}
