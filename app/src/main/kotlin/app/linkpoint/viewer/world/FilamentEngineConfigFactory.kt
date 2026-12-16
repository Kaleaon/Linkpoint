package app.linkpoint.viewer.world

import android.util.Log
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.FilamentEngineArenaBudget
import app.linkpoint.core.scene.FilamentEngineWorkload
import app.linkpoint.viewer.MemoryBudgetProfile
import com.google.android.filament.Engine

/**
 * Shared tier- and memory-aware Filament [Engine] factory used by both [WorldRenderer] and
 * [PlanetRenderer].
 *
 * Maps the pure-JVM [FilamentEngineArenaBudget] and [MemoryBudgetProfile] into a Filament
 * [Engine.Config] and constructs the native engine through `Engine.Builder().backend(...).config(...).build()`.
 * If custom config construction or `Engine.Builder.build()` throws, falls back cleanly to
 * `Engine.create(backend)` while preserving upstream Vulkan -> OpenGL ES fallback and
 * [RenderFallbackReason.VulkanInitFailed] reporting.
 */
object FilamentEngineConfigFactory {
    private const val TAG = "FilamentEngineConfig"

    /**
     * Resolves the pure-JVM [FilamentEngineArenaBudget] from [deviceTier], [memoryBudgetProfile],
     * and renderer [workload].
     */
    fun resolveArenaBudget(
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
    ): FilamentEngineArenaBudget = FilamentEngineArenaBudget.resolve(
        deviceTier = deviceTier,
        workload = workload,
        isLowRamDevice = memoryBudgetProfile.isLowRamDevice,
        totalDeviceRamBytes = memoryBudgetProfile.totalDeviceRamBytes,
        maxHeapBytes = memoryBudgetProfile.maxHeapBytes,
    )

    /**
     * Maps a pure-JVM [FilamentEngineArenaBudget] onto a Filament `1.81.1` [Engine.Config].
     *
     * When [budget] is [FilamentEngineArenaBudget.DEFAULT], every field matches `Engine.Config()`'s
     * built-in defaults (`resourceAllocatorCacheSizeMB = 64`, `driverHandleArenaSizeMB = 0`,
     * `commandBufferSizeMB = 3`, `perRenderPassArenaSizeMB = 3`, `perFrameCommandsSizeMB = 2`).
     */
    fun createEngineConfig(budget: FilamentEngineArenaBudget): Engine.Config = Engine.Config().apply {
        resourceAllocatorCacheSizeMB = budget.resourceAllocatorCacheSizeMB
        driverHandleArenaSizeMB = budget.driverHandleArenaSizeMB
        commandBufferSizeMB = budget.commandBufferSizeMB
        perRenderPassArenaSizeMB = budget.perRenderPassArenaSizeMB
        perFrameCommandsSizeMB = budget.perFrameCommandsSizeMB
    }

    /** Maps Linkpoint's [FilamentBackendApi] to Filament's native [Engine.Backend]. */
    fun toFilamentBackend(api: FilamentBackendApi): Engine.Backend = when (api) {
        FilamentBackendApi.VULKAN -> Engine.Backend.VULKAN
        FilamentBackendApi.OPENGL_ES -> Engine.Backend.OPENGL
    }

    /**
     * Builds a Filament [Engine] for [api] with a tier- and workload-aware [Engine.Config],
     * falling back to `Engine.create(backend)` if configured creation throws.
     */
    fun createEngine(
        api: FilamentBackendApi,
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
        onConfigFallback: (Throwable) -> Unit = { t ->
            Log.w(
                TAG,
                "Configured Filament Engine.Builder failed for $api/$workload; falling back to default Engine.create",
                t,
            )
        },
    ): Engine = createEngineInternal(
        api = api,
        deviceTier = deviceTier,
        memoryBudgetProfile = memoryBudgetProfile,
        workload = workload,
        buildConfiguredEngine = { requestedApi, config ->
            Engine.Builder()
                .backend(toFilamentBackend(requestedApi))
                .config(config)
                .build()
        },
        createDefaultEngine = { requestedApi ->
            Engine.create(toFilamentBackend(requestedApi))
        },
        onConfigFallback = onConfigFallback,
    )

    /**
     * Pure-JVM testable core for [createEngine]: resolves [FilamentEngineArenaBudget], constructs
     * [Engine.Config], invokes [buildConfiguredEngine], and falls back to [createDefaultEngine]
     * if config creation or configured engine building throws.
     */
    internal fun <E> createEngineInternal(
        api: FilamentBackendApi,
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
        buildConfig: (FilamentEngineArenaBudget) -> Engine.Config = ::createEngineConfig,
        buildConfiguredEngine: (FilamentBackendApi, Engine.Config) -> E,
        createDefaultEngine: (FilamentBackendApi) -> E,
        onConfigFallback: (Throwable) -> Unit = {},
    ): E {
        val budget = resolveArenaBudget(
            deviceTier = deviceTier,
            memoryBudgetProfile = memoryBudgetProfile,
            workload = workload,
        )
        return try {
            val config = buildConfig(budget)
            buildConfiguredEngine(api, config)
        } catch (t: Throwable) {
            onConfigFallback(t)
            createDefaultEngine(api)
        }
    }

    /**
     * Pure-JVM testable composition of [createFilamentEngineWithFallback] and
     * [createEngineInternal], verifying that configured engine creation and config-fallback
     * preserve Vulkan -> OpenGL ES fallback and [RenderFallbackReason.VulkanInitFailed].
     */
    internal fun <E> createConfiguredEngineWithFallbackInternal(
        requestedApi: FilamentBackendApi,
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
        buildConfig: (FilamentEngineArenaBudget) -> Engine.Config = ::createEngineConfig,
        buildConfiguredEngine: (FilamentBackendApi, Engine.Config) -> E,
        createDefaultEngine: (FilamentBackendApi) -> E,
        onConfigFallback: (Throwable) -> Unit = {},
        onVulkanInitFailed: (Throwable) -> Unit = {},
    ): FilamentEngineInitResult<E> = createFilamentEngineWithFallback(
        requestedApi = requestedApi,
        createEngine = { api ->
            createEngineInternal(
                api = api,
                deviceTier = deviceTier,
                memoryBudgetProfile = memoryBudgetProfile,
                workload = workload,
                buildConfig = buildConfig,
                buildConfiguredEngine = buildConfiguredEngine,
                createDefaultEngine = createDefaultEngine,
                onConfigFallback = onConfigFallback,
            )
        },
        onVulkanInitFailed = onVulkanInitFailed,
    )
}
