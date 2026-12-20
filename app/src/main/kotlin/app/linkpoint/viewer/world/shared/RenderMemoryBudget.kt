package app.linkpoint.viewer.world.shared

import app.linkpoint.viewer.MemoryBudgetProfile

/**
 * Runtime physical memory capability snapshot probed via Android's `ActivityManager`
 * (`MemoryInfo.totalMem` and `isLowRamDevice`).
 *
 * When [totalPhysicalRamBytes] is `0L` (e.g., pure JVM tests without an Android `Context`),
 * [RenderMemoryBudget.effectiveVramBudgetMb] falls back to the Java heap-based cap.
 */
data class DeviceMemoryProfile(
    val totalPhysicalRamBytes: Long,
    val isLowRamDevice: Boolean = false,
    val maxJavaHeapBytes: Long = Runtime.getRuntime().maxMemory(),
) {
    val totalPhysicalRamMb: Int
        get() = (totalPhysicalRamBytes / RenderMemoryBudget.BYTES_PER_MIB).toInt().coerceAtLeast(0)
}

/**
 * Physical-RAM ceiling helpers shared with [app.linkpoint.viewer.MemoryBudgetProfile].
 *
 * All GPU, material, shared CPU, native staging, and asset fetcher budgets are computed centrally
 * by [app.linkpoint.viewer.MemoryBudgetProfile.forDevice].
 */
object RenderMemoryBudget {
    const val MIN_VRAM_BUDGET_MB: Int = 64
    const val MAX_VRAM_BUDGET_MB: Int = 1024
    const val DEFAULT_VRAM_BUDGET_MB: Int = 256
    const val REFERENCE_HIGH_VRAM_BUDGET_MB: Int = 512

    const val BYTES_PER_KIB: Long = 1024L
    const val BYTES_PER_MIB: Long = 1024L * 1024L

    // Physical RAM class thresholds (accounting for ~5-10% kernel/modem carve-out on Android).
    internal const val RAM_CLASS_2GB_MAX_MB: Long = 2304L
    internal const val RAM_CLASS_3GB_MAX_MB: Long = 3328L
    internal const val RAM_CLASS_4GB_MAX_MB: Long = 4608L
    internal const val RAM_CLASS_6GB_MAX_MB: Long = 6656L

    /** Safe Java-heap-derived VRAM ceiling (40% of [maxJavaHeapBytes], floored at [MIN_VRAM_BUDGET_MB]). */
    internal fun heapVramCeilingMb(maxJavaHeapBytes: Long): Int = (maxJavaHeapBytes / BYTES_PER_MIB * 2L / 5L).toInt().coerceAtLeast(MIN_VRAM_BUDGET_MB)

    /**
     * Safe effective VRAM budget ceiling (in MiB) derived from physical device RAM and
     * Android's low-RAM flag, immune to `android:largeHeap="true"` heap inflation.
     */
    fun physicalRamCeilingMb(
        totalPhysicalRamBytes: Long,
        isLowRamDevice: Boolean = false,
    ): Int {
        val ramMb = (totalPhysicalRamBytes / BYTES_PER_MIB).coerceAtLeast(0L)
        if (ramMb <= 0L) return if (isLowRamDevice) 128 else MAX_VRAM_BUDGET_MB
        val tierCap = when {
            ramMb <= RAM_CLASS_2GB_MAX_MB -> if (isLowRamDevice) 96 else 128
            ramMb <= RAM_CLASS_3GB_MAX_MB -> 192
            ramMb <= RAM_CLASS_4GB_MAX_MB -> 256
            ramMb <= RAM_CLASS_6GB_MAX_MB -> 512
            else -> MAX_VRAM_BUDGET_MB
        }
        return if (isLowRamDevice) minOf(tierCap, 128) else tierCap
    }

    /**
     * Resolve the effective VRAM budget in MiB (`64..1024`), clamping constrained heaps
     * (`< 512 MiB`) to the lower of 40% of [DeviceMemoryProfile.maxJavaHeapBytes] and the
     * physical RAM ceiling, while preserving physical-RAM-governed High/Ultra tiers on
     * high-end heaps (`>= 512 MiB`) and falling back to 40% of Java heap when physical RAM
     * is unavailable.
     */
    fun effectiveVramBudgetMb(
        requestedMb: Int,
        memoryProfile: DeviceMemoryProfile? = null,
    ): Int {
        val clamped = requestedMb.coerceIn(MIN_VRAM_BUDGET_MB, MAX_VRAM_BUDGET_MB)
        val rawHeapBytes = memoryProfile?.maxJavaHeapBytes ?: Runtime.getRuntime().maxMemory()
        val safeHeapBytes = if (rawHeapBytes > 0L) rawHeapBytes else MemoryBudgetProfile.HIGH_END_HEAP_THRESHOLD_BYTES
        val heapCapMb = heapVramCeilingMb(safeHeapBytes)
        val ceilingMb = if (memoryProfile != null && memoryProfile.totalPhysicalRamBytes > 0L) {
            val ramCapMb = physicalRamCeilingMb(
                totalPhysicalRamBytes = memoryProfile.totalPhysicalRamBytes,
                isLowRamDevice = memoryProfile.isLowRamDevice,
            )
            if (safeHeapBytes < MemoryBudgetProfile.HIGH_END_HEAP_THRESHOLD_BYTES) {
                minOf(heapCapMb, ramCapMb)
            } else {
                ramCapMb
            }
        } else {
            if (memoryProfile?.isLowRamDevice == true) minOf(heapCapMb, 128) else heapCapMb
        }
        return clamped.coerceAtMost(ceilingMb.coerceAtLeast(MIN_VRAM_BUDGET_MB))
    }
}
