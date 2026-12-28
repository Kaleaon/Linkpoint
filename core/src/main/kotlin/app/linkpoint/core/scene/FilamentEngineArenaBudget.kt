package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds

/**
 * Renderer workload profile used to size Filament native arenas.
 */
enum class FilamentEngineWorkload {
    /** Full 3D Second Life region renderer (`WorldRenderer`). */
    WORLD,

    /** Lightweight single-sphere planet view renderer (`PlanetRenderer`). */
    PLANET,

    /** Lightweight embedded offline 3D avatar dressing room (`OfflineDressingRoomRenderer`). */
    DRESSING_ROOM,
}

/**
 * Pure-JVM Filament `Engine.Config` native arena budget in megabytes.
 *
 * Verified against `com.google.android.filament:filament-android:1.81.1`, whose default
 * `Engine.Config` reserves ~80 MiB of native arenas outside JVM heap and GPU texture tracking:
 * - `resourceAllocatorCacheSizeMB = 64`
 * - `driverHandleArenaSizeMB = 0` (Filament native default = 8 MiB)
 * - `commandBufferSizeMB = 3` (`minCommandBufferSizeMB = 1`)
 * - `perRenderPassArenaSizeMB = 3`
 * - `perFrameCommandsSizeMB = 2`
 *
 * `STANDARD` and `HIGH_END` non-constrained profiles preserve Filament's exact defaults.
 * `CONSTRAINED` devices and low-RAM / `<= 4 GiB` / `< 512 MiB` heap profiles reduce native arena
 * headroom by >= 50% for [FilamentEngineWorkload.WORLD] (25 MiB) and >= 75% for
 * [FilamentEngineWorkload.PLANET] (15 MiB) while staying safely above Filament's minimum
 * command-buffer and render-pass requirements.
 */
data class FilamentEngineArenaBudget(
    val resourceAllocatorCacheSizeMB: Long,
    val driverHandleArenaSizeMB: Long,
    val commandBufferSizeMB: Long,
    val perRenderPassArenaSizeMB: Long,
    val perFrameCommandsSizeMB: Long,
    val useFilamentDefaults: Boolean = false,
) {
    init {
        require(resourceAllocatorCacheSizeMB >= MIN_RESOURCE_ALLOCATOR_CACHE_MB) {
            "resourceAllocatorCacheSizeMB ($resourceAllocatorCacheSizeMB) must be >= $MIN_RESOURCE_ALLOCATOR_CACHE_MB"
        }
        require(driverHandleArenaSizeMB >= 0L) {
            "driverHandleArenaSizeMB ($driverHandleArenaSizeMB) must be >= 0"
        }
        require(commandBufferSizeMB >= MIN_COMMAND_BUFFER_MB) {
            "commandBufferSizeMB ($commandBufferSizeMB) must be >= $MIN_COMMAND_BUFFER_MB"
        }
        require(perFrameCommandsSizeMB >= MIN_PER_FRAME_COMMANDS_MB) {
            "perFrameCommandsSizeMB ($perFrameCommandsSizeMB) must be >= $MIN_PER_FRAME_COMMANDS_MB"
        }
        require(perRenderPassArenaSizeMB >= perFrameCommandsSizeMB) {
            "perRenderPassArenaSizeMB ($perRenderPassArenaSizeMB) must be >= perFrameCommandsSizeMB ($perFrameCommandsSizeMB)"
        }
    }

    /**
     * Effective driver handle arena size in MiB (`0L` in `Engine.Config` delegates to Filament's
     * built-in 8 MiB native default).
     */
    val effectiveDriverHandleArenaSizeMB: Long
        get() = if (driverHandleArenaSizeMB == 0L) {
            DEFAULT_EFFECTIVE_DRIVER_HANDLE_ARENA_MB
        } else {
            driverHandleArenaSizeMB
        }

    /** Estimated total Filament native arena reservation in MiB across all five arenas. */
    val estimatedTotalArenaMB: Long
        get() = resourceAllocatorCacheSizeMB +
            effectiveDriverHandleArenaSizeMB +
            commandBufferSizeMB +
            perRenderPassArenaSizeMB +
            perFrameCommandsSizeMB

    companion object {
        const val DEFAULT_RESOURCE_ALLOCATOR_CACHE_MB: Long = 64L
        const val DEFAULT_DRIVER_HANDLE_ARENA_CONFIG_MB: Long = 0L
        const val DEFAULT_EFFECTIVE_DRIVER_HANDLE_ARENA_MB: Long = 8L
        const val DEFAULT_COMMAND_BUFFER_MB: Long = 3L
        const val DEFAULT_PER_RENDER_PASS_ARENA_MB: Long = 3L
        const val DEFAULT_PER_FRAME_COMMANDS_MB: Long = 2L

        const val MIN_RESOURCE_ALLOCATOR_CACHE_MB: Long = 4L
        const val MIN_COMMAND_BUFFER_MB: Long = 1L
        const val MIN_PER_FRAME_COMMANDS_MB: Long = 1L

        const val CONSTRAINED_HEAP_THRESHOLD_BYTES: Long = 512L * 1024L * 1024L

        /** Exact Filament 1.81.1 default arena sizes (~80 MiB total effective headroom). */
        val DEFAULT: FilamentEngineArenaBudget = FilamentEngineArenaBudget(
            resourceAllocatorCacheSizeMB = DEFAULT_RESOURCE_ALLOCATOR_CACHE_MB,
            driverHandleArenaSizeMB = DEFAULT_DRIVER_HANDLE_ARENA_CONFIG_MB,
            commandBufferSizeMB = DEFAULT_COMMAND_BUFFER_MB,
            perRenderPassArenaSizeMB = DEFAULT_PER_RENDER_PASS_ARENA_MB,
            perFrameCommandsSizeMB = DEFAULT_PER_FRAME_COMMANDS_MB,
            useFilamentDefaults = true,
        )

        /** Compact world-renderer arena ceilings for constrained devices (25 MiB; 68.75% reduction). */
        val CONSTRAINED_WORLD: FilamentEngineArenaBudget = FilamentEngineArenaBudget(
            resourceAllocatorCacheSizeMB = 16L,
            driverHandleArenaSizeMB = 4L,
            commandBufferSizeMB = 2L,
            perRenderPassArenaSizeMB = 2L,
            perFrameCommandsSizeMB = 1L,
            useFilamentDefaults = false,
        )

        /** Compact planet-renderer arena ceilings for constrained devices (15 MiB; 81.25% reduction). */
        val CONSTRAINED_PLANET: FilamentEngineArenaBudget = FilamentEngineArenaBudget(
            resourceAllocatorCacheSizeMB = 8L,
            driverHandleArenaSizeMB = 2L,
            commandBufferSizeMB = 2L,
            perRenderPassArenaSizeMB = 2L,
            perFrameCommandsSizeMB = 1L,
            useFilamentDefaults = false,
        )

        /** Compact dressing-room arena ceilings for constrained devices (20 MiB; 75% reduction). */
        val CONSTRAINED_DRESSING_ROOM: FilamentEngineArenaBudget = FilamentEngineArenaBudget(
            resourceAllocatorCacheSizeMB = 12L,
            driverHandleArenaSizeMB = 3L,
            commandBufferSizeMB = 2L,
            perRenderPassArenaSizeMB = 2L,
            perFrameCommandsSizeMB = 1L,
            useFilamentDefaults = false,
        )

        /**
         * Returns true when physical RAM, low-RAM flag, or JVM heap cap indicates a constrained
         * memory environment matching `MemoryBudgetProfile`'s constrained branch.
         */
        fun isConstrainedMemory(
            isLowRamDevice: Boolean = false,
            totalDeviceRamBytes: Long = 0L,
            maxHeapBytes: Long = 0L,
        ): Boolean = isLowRamDevice ||
            (totalDeviceRamBytes in 1L..DeviceTierThresholds.CONSTRAINED_MAX_RAM_BYTES) ||
            (maxHeapBytes in 1L until CONSTRAINED_HEAP_THRESHOLD_BYTES)

        /**
         * Resolves the Filament native arena budget for [deviceTier], [workload], and optional
         * runtime memory signals.
         */
        fun resolve(
            deviceTier: DeviceTier,
            workload: FilamentEngineWorkload,
            isLowRamDevice: Boolean = false,
            totalDeviceRamBytes: Long = 0L,
            maxHeapBytes: Long = 0L,
        ): FilamentEngineArenaBudget {
            val constrained = deviceTier == DeviceTier.CONSTRAINED ||
                isConstrainedMemory(
                    isLowRamDevice = isLowRamDevice,
                    totalDeviceRamBytes = totalDeviceRamBytes,
                    maxHeapBytes = maxHeapBytes,
                )
            if (!constrained) {
                return DEFAULT
            }
            return when (workload) {
                FilamentEngineWorkload.WORLD -> CONSTRAINED_WORLD
                FilamentEngineWorkload.PLANET -> CONSTRAINED_PLANET
                FilamentEngineWorkload.DRESSING_ROOM -> CONSTRAINED_DRESSING_ROOM
            }
        }
    }
}
