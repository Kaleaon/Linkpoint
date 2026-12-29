package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.RenderTierPolicy

/**
 * Resolved secondary material map eligibility and target dimension shared across Filament
 * (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 */
data class SecondaryMaterialMapResolution(
    val allowSecondaryMaps: Boolean,
    val targetMaxDimension: Int,
)

/**
 * Combines static [RenderTierPolicy] ceilings, dynamic [AdaptiveFrameGovernor.BudgetSnapshot]
 * shedding, and camera distance (with hysteresis) into a deterministic decision for secondary
 * material maps (normal, metallic-roughness/specular, and emissive).
 */
object SharedSecondaryMaterialMapPolicy {
    fun resolve(
        tierPolicy: RenderTierPolicy,
        budget: AdaptiveFrameGovernor.BudgetSnapshot,
        baseTargetDimension: Int,
        distanceMeters: Float,
        currentlyBound: Boolean = false,
        hysteresisMeters: Float = RenderTierPolicy.DEFAULT_SECONDARY_MAP_DISTANCE_HYSTERESIS_METERS,
        minDimension: Int = RenderTierPolicy.MIN_SECONDARY_MAP_DIMENSION,
    ): SecondaryMaterialMapResolution {
        if (!tierPolicy.allowSecondaryMaterialMaps || !budget.allowSecondaryMaterialMaps) {
            return SecondaryMaterialMapResolution(allowSecondaryMaps = false, targetMaxDimension = 0)
        }
        if (!tierPolicy.allowsSecondaryMapsAtDistance(distanceMeters, currentlyBound, hysteresisMeters)) {
            return SecondaryMaterialMapResolution(allowSecondaryMaps = false, targetMaxDimension = 0)
        }
        val safeBase = baseTargetDimension.coerceAtLeast(1)
        val effectiveDivisor = maxOf(
            tierPolicy.secondaryMapDimensionDivisor.coerceAtLeast(1),
            budget.secondaryMapDimensionDivisor.coerceAtLeast(1),
        )
        val effectiveMax = minOf(
            tierPolicy.secondaryMapMaxDimension.coerceAtLeast(1),
            budget.secondaryMapMaxDimension.coerceAtLeast(1),
        )
        if (effectiveDivisor == 1 && effectiveMax >= safeBase) {
            return SecondaryMaterialMapResolution(allowSecondaryMaps = true, targetMaxDimension = safeBase)
        }
        val scaled = (safeBase / effectiveDivisor).coerceAtLeast(1)
        val floorDim = minOf(safeBase, minDimension.coerceAtLeast(1), effectiveMax)
        val targetDim = scaled.coerceAtLeast(floorDim).coerceAtMost(effectiveMax)
        return SecondaryMaterialMapResolution(allowSecondaryMaps = true, targetMaxDimension = targetDim)
    }
}
