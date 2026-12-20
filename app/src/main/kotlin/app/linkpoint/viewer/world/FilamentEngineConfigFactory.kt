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
     * Filament 1.82.0 `Engine.Builder.feature(...)` flags applied exclusively on software OpenGL ES
     * renderers (SwiftShader / llvmpipe / Android emulator).
     *
     * On SwiftShader OpenGL ES 3.0, Filament's default parallel GL shader compiler
     * (`CompilerThreadPool` with shared EGL contexts), amortized GL shader compilation, and
     * 4-slot `FrameInfo::gpuFrameComplete` fence tracking deadlock `FEngine::loop` on Frame 4.
     * Real GPUs and Vulkan never receive these flags.
     */
    internal val SOFTWARE_GLES_ENGINE_FEATURES: List<Pair<String, Boolean>> = listOf(
        "backend.disable_parallel_shader_compile" to true,
        "backend.disable_amortized_shader_compile" to true,
        "engine.frame_info.disable_gpu_complete_metric" to true,
    )

    /**
     * Returns the Filament `Engine.Builder.feature(name, value)` overrides to apply for [api].
     * Empty for all hardware OpenGL ES GPUs and Vulkan.
     */
    fun resolveEngineFeatures(
        api: FilamentBackendApi,
        isSoftwareOpenGlEs: Boolean,
    ): List<Pair<String, Boolean>> = if (api == FilamentBackendApi.OPENGL_ES && isSoftwareOpenGlEs) {
        SOFTWARE_GLES_ENGINE_FEATURES
    } else {
        emptyList()
    }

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
     * Maps a pure-JVM [FilamentEngineArenaBudget] onto a Filament [Engine.Config].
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
     * applying software-GLES hardening flags when [isSoftwareOpenGlEs] is `true` and falling
     * back to `Engine.create(backend)` if configured creation throws.
     */
    fun createEngine(
        api: FilamentBackendApi,
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
        isSoftwareOpenGlEs: Boolean = false,
        onConfigFallback: (Throwable) -> Unit = { t ->
            Log.w(
                TAG,
                "Configured Filament Engine.Builder failed for $api/$workload; falling back to default Engine.create",
                t,
            )
        },
    ): Engine {
        var resolvedFeatures: List<Pair<String, Boolean>> = emptyList()
        return createEngineInternal(
            api = api,
            deviceTier = deviceTier,
            memoryBudgetProfile = memoryBudgetProfile,
            workload = workload,
            isSoftwareOpenGlEs = isSoftwareOpenGlEs,
            onFeaturesResolved = { resolvedFeatures = it },
            buildConfiguredEngine = { requestedApi, config ->
                var builder = Engine.Builder()
                    .backend(toFilamentBackend(requestedApi))
                    .config(config)
                for ((featureName, enabled) in resolvedFeatures) {
                    builder = builder.feature(featureName, enabled)
                }
                if (resolvedFeatures.isNotEmpty()) {
                    Log.i(
                        TAG,
                        "Building software OpenGL ES Filament Engine ($workload): " +
                            "features=${resolvedFeatures.joinToString { "${it.first}=${it.second}" }}",
                    )
                }
                builder.build()
            },
            createDefaultEngine = { requestedApi ->
                Engine.create(toFilamentBackend(requestedApi))
            },
            onConfigFallback = onConfigFallback,
        )
    }

    /**
     * Pure-JVM testable core for [createEngine]: resolves [FilamentEngineArenaBudget], constructs
     * [Engine.Config], resolves any software-GLES feature flags, invokes [buildConfiguredEngine],
     * and falls back to [createDefaultEngine] if config creation or configured engine building throws.
     */
    internal fun <E> createEngineInternal(
        api: FilamentBackendApi,
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        workload: FilamentEngineWorkload,
        isSoftwareOpenGlEs: Boolean = false,
        buildConfig: (FilamentEngineArenaBudget) -> Engine.Config = ::createEngineConfig,
        buildConfiguredEngine: (FilamentBackendApi, Engine.Config) -> E,
        createDefaultEngine: (FilamentBackendApi) -> E,
        onConfigFallback: (Throwable) -> Unit = {},
        onFeaturesResolved: (List<Pair<String, Boolean>>) -> Unit = {},
    ): E {
        val budget = resolveArenaBudget(
            deviceTier = deviceTier,
            memoryBudgetProfile = memoryBudgetProfile,
            workload = workload,
        )
        val features = resolveEngineFeatures(
            api = api,
            isSoftwareOpenGlEs = isSoftwareOpenGlEs,
        )
        onFeaturesResolved(features)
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
        isSoftwareOpenGlEs: Boolean = false,
        buildConfig: (FilamentEngineArenaBudget) -> Engine.Config = ::createEngineConfig,
        buildConfiguredEngine: (FilamentBackendApi, Engine.Config) -> E,
        createDefaultEngine: (FilamentBackendApi) -> E,
        onConfigFallback: (Throwable) -> Unit = {},
        onVulkanInitFailed: (Throwable) -> Unit = {},
        onFeaturesResolved: (FilamentBackendApi, List<Pair<String, Boolean>>) -> Unit = { _, _ -> },
    ): FilamentEngineInitResult<E> = createFilamentEngineWithFallback(
        requestedApi = requestedApi,
        createEngine = { api ->
            createEngineInternal(
                api = api,
                deviceTier = deviceTier,
                memoryBudgetProfile = memoryBudgetProfile,
                workload = workload,
                isSoftwareOpenGlEs = isSoftwareOpenGlEs,
                buildConfig = buildConfig,
                buildConfiguredEngine = buildConfiguredEngine,
                createDefaultEngine = createDefaultEngine,
                onConfigFallback = onConfigFallback,
                onFeaturesResolved = { features -> onFeaturesResolved(api, features) },
            )
        },
        onVulkanInitFailed = onVulkanInitFailed,
    )
}
