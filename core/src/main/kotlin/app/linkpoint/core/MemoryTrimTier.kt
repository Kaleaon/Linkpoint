package app.linkpoint.core

/**
 * Three-tier Android memory pressure model mapped from `ComponentCallbacks2.onTrimMemory`
 * and `onLowMemory`.
 */
enum class MemoryTrimTier(
    val gpuTextureBudgetFraction: Double,
    val isAggressive: Boolean,
) {
    /** Early foreground pressure (`TRIM_MEMORY_RUNNING_MODERATE`, level 5): trim GPU textures to 75%. */
    MODERATE(gpuTextureBudgetFraction = 0.75, isAggressive = false),

    /** Moderate pressure (`TRIM_MEMORY_RUNNING_LOW`, level 10, or `TRIM_MEMORY_UI_HIDDEN`): trim to 50%. */
    NORMAL(gpuTextureBudgetFraction = 0.50, isAggressive = false),

    /** Severe or background pressure (`TRIM_MEMORY_RUNNING_CRITICAL`, level 15, `TRIM_MEMORY_BACKGROUND`+, or `onLowMemory`). */
    AGGRESSIVE(gpuTextureBudgetFraction = 0.0, isAggressive = true),
}
