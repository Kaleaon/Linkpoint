package app.linkpoint.viewer.world

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentEngineWorkload
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FilamentTaaQualityPlan
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.core.worlds.PlanetMesh
import app.linkpoint.core.worlds.Quatd
import app.linkpoint.core.worlds.Vec3d
import app.linkpoint.core.worlds.WorldSession
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.ToneMapper
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-Kotlin helper that evaluates the pre-flight backend status for Linkpoint Worlds using the
 * same capability probe, driver denylist, and user backend/API preferences as [WorldRenderer].
 */
internal fun resolvePlanetBackendStatus(
    vulkanCapability: VulkanCapabilityInfo,
    glesMajor: Int = 3,
    glesMinor: Int = 0,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): RenderBackendStatus = RenderBackendProbe.evaluatePreFlight(
    requested = requestedBackend,
    glesMajor = glesMajor,
    glesMinor = glesMinor,
    filamentApiPreference = filamentApiPreference,
    vulkanCapability = vulkanCapability,
    filamentInitError = filamentInitError,
)

/**
 * Pure-Kotlin pre-flight decision for [PlanetRenderer] that preserves [RenderBackendStatus.activeBackend],
 * [RenderBackendStatus.activeFilamentApi], and [RenderBackendStatus.fallbackReason] from
 * [RenderBackendProbe.evaluatePreFlight] so OpenGL ES 2.0 devices bypass native Filament init.
 */
internal data class PlanetPreFlightDecision(
    val activeBackend: RenderEngineBackend,
    val activeFilamentApi: FilamentBackendApi,
    val fallbackReason: RenderFallbackReason?,
) {
    val isFilamentSupported: Boolean
        get() = activeBackend == RenderEngineBackend.FILAMENT
}

internal fun evaluatePlanetPreFlight(
    vulkanCapability: VulkanCapabilityInfo,
    glesMajor: Int = 3,
    glesMinor: Int = 0,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): PlanetPreFlightDecision {
    val status = resolvePlanetBackendStatus(
        vulkanCapability = vulkanCapability,
        glesMajor = glesMajor,
        glesMinor = glesMinor,
        requestedBackend = requestedBackend,
        filamentApiPreference = filamentApiPreference,
        filamentInitError = filamentInitError,
    )
    return PlanetPreFlightDecision(
        activeBackend = status.activeBackend,
        activeFilamentApi = status.activeFilamentApi,
        fallbackReason = status.fallbackReason,
    )
}

internal fun evaluatePlanetPreFlight(
    context: Context,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): PlanetPreFlightDecision {
    val (glesMajor, glesMinor) = RenderBackendProbe.detectDeviceGlEsVersion(context)
    val vulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(context, allowEglProbe = false)
    return evaluatePlanetPreFlight(
        vulkanCapability = vulkanCapability,
        glesMajor = glesMajor,
        glesMinor = glesMinor,
        requestedBackend = requestedBackend,
        filamentApiPreference = filamentApiPreference,
        filamentInitError = filamentInitError,
    )
}

/**
 * Pure-Kotlin helper that selects the requested Filament graphics API for [PlanetRenderer]
 * using the same Vulkan capability probe, driver denylist, and user preferences as [WorldRenderer].
 */
internal fun resolvePlanetFilamentApi(
    vulkanCapability: VulkanCapabilityInfo,
    glesMajor: Int = 3,
    glesMinor: Int = 0,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): FilamentBackendApi = resolvePlanetBackendStatus(
    vulkanCapability = vulkanCapability,
    glesMajor = glesMajor,
    glesMinor = glesMinor,
    requestedBackend = requestedBackend,
    filamentApiPreference = filamentApiPreference,
    filamentInitError = filamentInitError,
).activeFilamentApi

internal fun resolvePlanetFilamentApi(
    context: Context,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
): FilamentBackendApi = evaluatePlanetPreFlight(
    context = context,
    requestedBackend = requestedBackend,
    filamentApiPreference = filamentApiPreference,
).activeFilamentApi

/**
 * Pure-Kotlin render budget profile for [PlanetRenderer] resolved from [DeviceTier],
 * Battery Saver state, and live [ThermalHeadroomTier] telemetry.
 */
internal data class PlanetRenderProfile(
    val deviceTier: DeviceTier,
    val terrainResolution: Int,
    val seaResolution: Int,
    val resolutionProfile: WorldRenderOptimization.RenderResolutionProfile,
    val postProcessingEnabled: Boolean,
    val antiAliasingEnabled: Boolean,
    val temporalDitheringEnabled: Boolean,
    val capTo30Fps: Boolean,
)

/**
 * Shared lighting, mesh density, and View quality policy helpers for [PlanetRenderer] and
 * [app.linkpoint.viewer.world.gles.GlesPlanetRenderer], kept consistent with [WorldRenderer]
 * and unit-testable on the JVM without native Filament handles.
 */
internal object PlanetRendererConfig {
    /** Normalized vector pointing toward the directional sun. */
    val SUN_DIRECTION: FloatArray = normalize3(0.4f, 0.8f, 0.45f)

    /** Warm sunlight RGB color matching the planet's sky palette. */
    val SUN_COLOR: FloatArray = floatArrayOf(0.85f, 0.82f, 0.75f)

    /** 1-band ambient spherical harmonic irradiance so the shaded hemisphere stays legible. */
    val AMBIENT_SH: FloatArray = floatArrayOf(0.35f, 0.38f, 0.42f)

    /** Normalized sun intensity consistent with `WorldRenderer.SUN_INTENSITY` (design §6). */
    const val SUN_INTENSITY: Float = 3.0f

    const val LOW_TERRAIN_RESOLUTION: Int = 24
    const val LOW_SEA_RESOLUTION: Int = 16
    const val LOW_MID_TERRAIN_RESOLUTION: Int = 36
    const val LOW_MID_SEA_RESOLUTION: Int = 24
    const val FULL_TERRAIN_RESOLUTION: Int = PlanetMeshLoader.TERRAIN_RESOLUTION
    const val FULL_SEA_RESOLUTION: Int = PlanetMeshLoader.SEA_RESOLUTION

    /** Resolve the complete [PlanetRenderProfile] from hardware tier, power saver, and thermal state. */
    fun resolveRenderProfile(
        deviceTier: DeviceTier,
        batterySaverEnabled: Boolean = false,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        pictureInPictureMode: Boolean = false,
        postProcessingSupported: Boolean = true,
    ): PlanetRenderProfile {
        val tierDefaults = DeviceTierDefaults.forTier(deviceTier)
        val resolutionProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = tierDefaults.drawDistanceMeters,
            maxDrawnObjects = tierDefaults.maxDrawnObjects,
            batterySaverEnabled = batterySaverEnabled,
            pictureInPictureMode = pictureInPictureMode,
            thermalTier = thermalTier,
            deviceTier = deviceTier,
            dynamicResolutionSupported = postProcessingSupported,
        )
        val reducedQuality = deviceTier == DeviceTier.CONSTRAINED || thermalTier == ThermalHeadroomTier.THROTTLED
        val capTo30Fps = deviceTier == DeviceTier.CONSTRAINED ||
            batterySaverEnabled ||
            thermalTier == ThermalHeadroomTier.THROTTLED ||
            pictureInPictureMode
        return PlanetRenderProfile(
            deviceTier = deviceTier,
            terrainResolution = PlanetMeshLoader.terrainResolutionFor(deviceTier),
            seaResolution = PlanetMeshLoader.seaResolutionFor(deviceTier),
            resolutionProfile = resolutionProfile,
            // Publish #646: Filament post-processing programs abort on software
            // OpenGL ES renderers, so the planet view renders without them there.
            postProcessingEnabled = postProcessingSupported,
            antiAliasingEnabled = !reducedQuality && postProcessingSupported,
            temporalDitheringEnabled = !reducedQuality && postProcessingSupported,
            capTo30Fps = capTo30Fps,
        )
    }

    /**
     * Resolve the effective [FrameRateCap] from the user-selected [userFrameRateCap] and
     * whether the active render profile mandates a 30 FPS cap ([capTo30Fps]).
     */
    fun resolveEffectiveFrameRateCap(
        userFrameRateCap: FrameRateCap,
        capTo30Fps: Boolean,
    ): FrameRateCap {
        if (!capTo30Fps) return userFrameRateCap
        val userFps = userFrameRateCap.targetFps
        val cap30Fps = FrameRateCap.FPS_30.targetFps ?: 30
        return if (userFps != null && userFps < cap30Fps) {
            userFrameRateCap
        } else {
            FrameRateCap.FPS_30
        }
    }

    /** Resolve the nearest SL [GraphicsPreset] tier from [PlanetRenderSettings]. */
    fun resolveQualityTier(settings: PlanetRenderSettings): GraphicsPreset {
        var best = GraphicsPreset.MID
        var bestScore = Float.MAX_VALUE
        for (preset in GraphicsPreset.entries) {
            val score =
                abs(preset.drawDistanceMeters - settings.drawDistanceMeters) / 64f +
                    abs(preset.maxDrawnObjects - settings.maxDrawnObjects) / 400f +
                    abs(preset.lodFactor - settings.lodFactor) * 1.2f
            if (score < bestScore) {
                bestScore = score
                best = preset
            }
        }
        return best
    }

    /**
     * Scale `PlanetMesh.generate` terrain and sea resolutions from the active quality tier,
     * device tier, and power state: 24/16 on Constrained, Low, or Battery Saver, 36/24 on Low-Mid,
     * and 48/32 on Mid through Ultra.
     */
    fun resolveMeshResolution(
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        powerConstrained: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): PlanetMeshResolution {
        val tier = resolveQualityTier(settings)
        return when {
            deviceTier == DeviceTier.CONSTRAINED || settings.batterySaverEnabled || powerConstrained || tier == GraphicsPreset.LOW ->
                PlanetMeshResolution(terrain = LOW_TERRAIN_RESOLUTION, sea = LOW_SEA_RESOLUTION)

            tier == GraphicsPreset.LOW_MID ->
                PlanetMeshResolution(terrain = LOW_MID_TERRAIN_RESOLUTION, sea = LOW_MID_SEA_RESOLUTION)

            else ->
                PlanetMeshResolution(terrain = FULL_TERRAIN_RESOLUTION, sea = FULL_SEA_RESOLUTION)
        }
    }

    /** Resolve Dynamic Resolution scaling consistent with [WorldRenderer]. */
    fun resolveDynamicResolutionProfile(
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
        osPowerSaveMode: Boolean = false,
        pictureInPictureMode: Boolean = false,
        dynamicResolutionSupported: Boolean = true,
    ): WorldRenderOptimization.RenderResolutionProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
        dynamicResolutionEnabled = settings.dynamicResolutionEnabled,
        drawDistanceMeters = settings.drawDistanceMeters,
        maxDrawnObjects = settings.maxDrawnObjects,
        batterySaverEnabled = settings.batterySaverEnabled || osPowerSaveMode,
        pictureInPictureMode = pictureInPictureMode,
        thermalTier = thermalTier,
        dynamicResolutionSupported = dynamicResolutionSupported,
    )

    /** Resolve Filament AA / post-FX options consistent with [WorldRenderer]. */
    fun resolveQualityPostOptions(
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        thermalThrottling: Boolean = false,
        osPowerSaveMode: Boolean = false,
        postProcessingActive: Boolean = true,
        motionVectorsSupported: Boolean = true,
        dynamicResolutionActive: Boolean = false,
        fsrUpscalingActive: Boolean = false,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        fxaaSupported: Boolean = true,
        postProcessingSupported: Boolean = true,
    ): WorldRenderOptimization.QualityPostOptionsProfile = WorldRenderOptimization.resolveQualityPostOptions(
        antiAliasingMode = settings.antiAliasingMode,
        ssaoQuality = SsaoQuality.OFF,
        ssrEnabled = false,
        dynamicSkyIbl = false,
        postProcessingActive = postProcessingActive,
        batterySaverEnabled = settings.batterySaverEnabled || osPowerSaveMode,
        thermalThrottling = thermalThrottling,
        dynamicResolutionActive = dynamicResolutionActive,
        fsrUpscalingActive = fsrUpscalingActive,
        deviceTier = deviceTier,
        presetLevel = resolveQualityTier(settings).level,
        motionVectorsSupported = motionVectorsSupported,
        stereoActive = false,
        fxaaSupported = fxaaSupported,
        postProcessingSupported = postProcessingSupported,
    )

    /**
     * Resolve the effective [FilamentTaaQualityPlan] applied by [PlanetRenderer.syncViewQuality],
     * clamping to [FilamentTaaQualityPlan.DISABLED] whenever profile-level AA is disabled.
     */
    fun resolveViewTaaPlan(
        qualityPost: WorldRenderOptimization.QualityPostOptionsProfile,
        antiAliasingEnabled: Boolean,
    ): FilamentTaaQualityPlan = if (antiAliasingEnabled && qualityPost.taaEnabled) {
        qualityPost.taaPlan
    } else {
        FilamentTaaQualityPlan.DISABLED
    }

    /** Resolve color grading output and temporal dithering profile consistent with [WorldRenderer]. */
    fun resolveColorGradingOutputProfile(
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        displayWideColorGamut: Boolean = false,
        osPowerSaveMode: Boolean = false,
        thermalThrottling: Boolean = false,
        thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
    ): WorldRenderOptimization.ColorGradingOutputProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
        phototoolsGradingActive = false,
        displayWideColorGamut = displayWideColorGamut,
        batterySaverEnabled = settings.batterySaverEnabled,
        osPowerSaveMode = osPowerSaveMode,
        thermalThrottling = thermalThrottling,
        thermalTier = thermalTier,
    )

    private fun normalize3(x: Float, y: Float, z: Float): FloatArray {
        val len = sqrt(x * x + y * y + z * z)
        return if (len > 1e-6f) floatArrayOf(x / len, y / len, z / len) else floatArrayOf(0f, 1f, 0f)
    }
}

/** Pre-generated cubesphere terrain and sea meshes built off the UI thread. */
data class PlanetMeshes(
    val terrain: PlanetMesh,
    val sea: PlanetMesh,
)

/**
 * B0 planet renderer: Filament surface + seeded cubesphere terrain + sea
 * sphere + avatar marker, driven by a [WorldSession].
 *
 * Deliberately separate from WorldRenderer (which is Linden-session-shaped).
 * Shared with the Linden path: Vulkan-with-GLES-fallback engine creation,
 * guarded Filament surface lifecycle, View AA/ColorGrading/DynamicResolution,
 * AdaptiveVSyncController / DevicePowerDisplayMonitor pacing,
 * [Materials] (`prim_lit` / `flat`), and tangent-quat vertex packing in [Geometry].
 *
 * Precision: session state is f64 world space; conversion to f32 happens
 * here at upload, relative to the planet centre / camera.
 */
class PlanetRenderer(
    context: Context,
    private val session: WorldSession,
    settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
    meshes: PlanetMeshes? = null,
    requestedFilamentApi: FilamentBackendApi = resolvePlanetFilamentApi(
        context = context,
        requestedBackend = settings.renderEngineBackend,
        filamentApiPreference = settings.filamentGraphicsApi,
    ),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    private val memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(context),
    /** Current control intent, read each frame; pads write, renderer consumes. */
    val input: () -> MoveInput,
) : PlanetRenderSurface,
    Choreographer.FrameCallback {

    @Volatile
    private var deviceTier: DeviceTier = deviceTier

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTrim = PendingTrimSignal()
    private val pendingDeviceTier = PendingDeviceTierSignal()

    @Volatile
    private var started = false

    @Volatile
    private var destroyed = false

    @Volatile
    var pictureInPictureMode: Boolean = false

    private val trimDispatcher = RenderThreadTrimDispatcher(
        pendingTrim = pendingTrim,
        mainHandler = mainHandler,
        isStarted = { started },
        isDestroyed = { destroyed },
        onDrainStopped = { drainPendingTrim(fromStoppedHandler = true) },
    )

    private val engineInitResult: FilamentEngineInitResult<Engine> = createFilamentEngineWithFallback(
        requestedApi = requestedFilamentApi,
        createEngine = { api ->
            FilamentEngineConfigFactory.createEngine(
                api = api,
                deviceTier = deviceTier,
                memoryBudgetProfile = memoryBudgetProfile,
                workload = FilamentEngineWorkload.PLANET,
                isSoftwareOpenGlEs = api == FilamentBackendApi.OPENGL_ES &&
                    !RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context, allowEglProbe = false),
            )
        },
        onVulkanInitFailed = { t ->
            Log.w(TAG, "Filament Vulkan init failed in PlanetRenderer; falling back to OpenGL ES", t)
        },
    )
    private val engine: Engine = engineInitResult.engine
    val activeFilamentApi: FilamentBackendApi = engineInitResult.activeApi
    val vulkanFallbackReason: RenderFallbackReason? = engineInitResult.fallbackReason

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android
     * emulator), where Filament's post-processing programs fail to compile and
     * abort the process (FXAA in Publish #645, `blitLow` in Publish #646).
     * Vulkan and real GPUs keep post-processing.
     */
    private val postProcessingSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context, allowEglProbe = false)
    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var cameraEntity = 0
    private var camera: Camera? = null
    private var sunEntity = 0
    private var materials: PlanetMaterials? = null
    private var colorGrading: ColorGrading? = null
    private val displayPowerMonitor = DevicePowerDisplayMonitor(context)
    private val vsyncController = AdaptiveVSyncController()
    private val surfaceFrameRateApplier = SharedSurfaceFrameRateApplier()
    private val performanceHintController = RenderPerformanceHintController.create(context)
    private var indirectLight: IndirectLight? = null

    @Volatile
    private var attachedSurface: SurfaceView? = null
    private val pendingSwapChainDrainRunnable: Runnable = Runnable {
        if (!destroyed) {
            swapChainCoordinator.drainPending()
        }
    }
    private val swapChainCoordinator: SwapChainLifecycleCoordinator<SwapChain> = SwapChainLifecycleCoordinator(
        flushAndWait = { timeoutNanos -> engine.flushAndWait(timeoutNanos) },
        destroySwapChain = { sc -> engine.destroySwapChain(sc) },
        scheduleDeferredDrain = { delayMs ->
            mainHandler.removeCallbacks(pendingSwapChainDrainRunnable)
            mainHandler.postDelayed(pendingSwapChainDrainRunnable, delayMs)
        },
        cancelDeferredDrain = {
            mainHandler.removeCallbacks(pendingSwapChainDrainRunnable)
        },
    )
    private var attachedHolder: SurfaceHolder? = null
    private var width = 1
    private var height = 1
    private var lastFrameNs = 0L
    private var lastRenderedFrameNanos = 0L

    @Volatile
    private var currentSettings: PlanetRenderSettings = settings

    @Volatile
    private var viewQualityDirty = true

    @Volatile
    private var vsyncDirty = true

    private var appliedDisplayTelemetry: DisplayPowerTelemetry? = null
    private var appliedResolutionProfile: WorldRenderOptimization.RenderResolutionProfile? = null
    private var appliedQualityPostOptions: WorldRenderOptimization.QualityPostOptionsProfile? = null
    private var appliedResolvedTaaOptions: FilamentTaaQualityPlan? = null
    private var appliedColorGradingProfile: WorldRenderOptimization.ColorGradingOutputProfile? = null
    private var activeProfile: PlanetRenderProfile = PlanetRendererConfig.resolveRenderProfile(
        deviceTier = deviceTier,
        batterySaverEnabled = settings.batterySaverEnabled,
    )
    private var currentVSyncDecision: VSyncDecision = vsyncController.resolve(
        mode = settings.vsyncMode,
        displayRefreshHz = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
        power = DevicePowerState(appBatterySaver = settings.batterySaverEnabled),
        userFrameRateCap = PlanetRendererConfig.resolveEffectiveFrameRateCap(
            userFrameRateCap = settings.frameRateCap,
            capTo30Fps = activeProfile.capTo30Fps,
        ),
    )

    private val entities = mutableListOf<Int>()
    private val vertexBuffers = mutableListOf<VertexBuffer>()
    private val indexBuffers = mutableListOf<IndexBuffer>()
    private val instances = mutableListOf<MaterialInstance>()
    private val avatarTransform = FloatArray(16)
    private val dynResOptions = View.DynamicResolutionOptions()
    private val taaOptions = View.TemporalAntiAliasingOptions()
    private val motionVectorsOptions = View.MotionVectorsOptions()
    private val msaaOptions = View.MultiSampleAntiAliasingOptions()
    private val meshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var meshLoadJob: Job? = null
    private var avatarEntity = 0
    private var skybox: Skybox? = null

    init {
        try {
            renderer = engine.createRenderer()
            val sc = engine.createScene().also { scene = it }
            val v = engine.createView().also { view = it }
            val camEnt = EntityManager.get().create().also { cameraEntity = it }
            val cam = engine.createCamera(camEnt).also { camera = it }
            val sunEnt = EntityManager.get().create().also { sunEntity = it }
            materials = PlanetMaterials(
                engine = engine,
                context = context,
                deviceTier = deviceTier,
            )
            val cg = ColorGrading.Builder()
                .toneMapper(ToneMapper.Linear())
                .build(engine)
                .also { colorGrading = it }

            displayPowerMonitor.updateAppBatterySaver(settings.batterySaverEnabled)
            displayPowerMonitor.start()

            v.scene = sc
            v.camera = cam
            v.colorGrading = cg
            v.isPostProcessingEnabled = postProcessingSupported
            v.isScreenSpaceRefractionEnabled = postProcessingSupported
            syncViewQuality()
            syncVSyncAndDisplayInfo()

            skybox = Skybox.Builder().color(0.35f, 0.55f, 0.85f, 1f).build(engine).also { sc.skybox = it }
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(PlanetRendererConfig.SUN_COLOR[0], PlanetRendererConfig.SUN_COLOR[1], PlanetRendererConfig.SUN_COLOR[2])
                .intensity(PlanetRendererConfig.SUN_INTENSITY)
                .direction(
                    -PlanetRendererConfig.SUN_DIRECTION[0],
                    -PlanetRendererConfig.SUN_DIRECTION[1],
                    -PlanetRendererConfig.SUN_DIRECTION[2],
                )
                .castShadows(false)
                .build(engine, sunEnt)
            sc.addEntity(sunEnt)
            indirectLight = IndirectLight.Builder()
                .irradiance(1, PlanetRendererConfig.AMBIENT_SH)
                .intensity(1.0f)
                .build(engine)
                .also { sc.indirectLight = it }

            avatarEntity = buildAvatarMarker()
            if (meshes != null) {
                uploadTerrain(meshes.terrain)
                uploadSea(meshes.sea)
            } else {
                val initialTelemetry = displayPowerMonitor.telemetry.value
                val meshResolution = PlanetRendererConfig.resolveMeshResolution(
                    settings = settings,
                    powerConstrained = initialTelemetry.powerState.isPowerConstrained,
                    deviceTier = deviceTier,
                )
                meshLoadJob = PlanetMeshLoader.launchLoad(
                    scope = meshScope,
                    session = session,
                    terrainResolution = meshResolution.terrain,
                    seaResolution = meshResolution.sea,
                    isDestroyed = { destroyed },
                    onReady = { generated ->
                        uploadTerrain(generated.terrain)
                        uploadSea(generated.sea)
                    },
                )
            }
        } catch (t: Throwable) {
            destroy()
            throw t
        }
    }

    override fun trimMemory(tier: MemoryTrimTier) {
        trimDispatcher.requestTrim(tier)
    }

    override fun applyDeviceTier(tier: DeviceTier) {
        if (destroyed) return
        pendingDeviceTier.request(tier)
    }

    private fun drainPendingDeviceTier() {
        val nextTier = pendingDeviceTier.consume() ?: return
        if (nextTier == deviceTier) return
        deviceTier = nextTier
        materials?.updateDeviceTier(nextTier)
        viewQualityDirty = true
        vsyncController.resetLoadState()
        vsyncDirty = true
    }

    override fun updatePictureInPictureMode(inPip: Boolean) {
        if (destroyed || pictureInPictureMode == inPip) return
        pictureInPictureMode = inPip
        displayPowerMonitor.updatePictureInPictureMode(inPip)
        viewQualityDirty = true
        vsyncDirty = true
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val tier = pendingTrim.consumeTier() ?: return
        materials?.trimCaches(tier.isAggressive)
        if (fromStoppedHandler || !started) {
            val _ = engine.flushAndWait(SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS)
        }
    }

    override fun updateSettings(settings: PlanetRenderSettings) {
        if (destroyed || settings == currentSettings) return
        val vsyncChanged = settings.vsyncMode != currentSettings.vsyncMode ||
            settings.batterySaverEnabled != currentSettings.batterySaverEnabled ||
            settings.frameRateCap != currentSettings.frameRateCap
        currentSettings = settings
        displayPowerMonitor.updateAppBatterySaver(settings.batterySaverEnabled)
        viewQualityDirty = true
        if (vsyncChanged) {
            vsyncController.resetLoadState()
            vsyncDirty = true
        }
    }

    private fun syncViewQuality() {
        val view = this.view ?: return
        val telemetry = displayPowerMonitor.telemetry.value
        val powerState = telemetry.powerState
        val settings = currentSettings
        val inPip = pictureInPictureMode
        val effectiveBatterySaver = settings.batterySaverEnabled || powerState.osPowerSaveMode
        val nextProfile = PlanetRendererConfig.resolveRenderProfile(
            deviceTier = deviceTier,
            batterySaverEnabled = effectiveBatterySaver,
            thermalTier = powerState.thermalTier,
            pictureInPictureMode = inPip,
            postProcessingSupported = postProcessingSupported,
        )
        activeProfile = nextProfile
        val resProfile = if (deviceTier == DeviceTier.CONSTRAINED) {
            nextProfile.resolutionProfile
        } else {
            PlanetRendererConfig.resolveDynamicResolutionProfile(
                settings = settings,
                thermalTier = powerState.thermalTier,
                osPowerSaveMode = powerState.osPowerSaveMode,
                pictureInPictureMode = inPip,
                dynamicResolutionSupported = postProcessingSupported,
            )
        }
        val motionVectorsSupported = engine.activeFeatureLevel >= Engine.FeatureLevel.FEATURE_LEVEL_1
        val qualityPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = settings,
            thermalThrottling = powerState.isThermalProtectionActive,
            osPowerSaveMode = powerState.osPowerSaveMode,
            postProcessingActive = nextProfile.postProcessingEnabled,
            motionVectorsSupported = motionVectorsSupported,
            dynamicResolutionActive = resProfile.enabled,
            fsrUpscalingActive = false,
            deviceTier = deviceTier,
            fxaaSupported = postProcessingSupported,
            postProcessingSupported = postProcessingSupported,
        )
        val colorGradingProfile = PlanetRendererConfig.resolveColorGradingOutputProfile(
            settings = settings,
            displayWideColorGamut = telemetry.isWideColorGamut,
            osPowerSaveMode = powerState.osPowerSaveMode,
            thermalThrottling = powerState.thermalThrottling,
            thermalTier = powerState.thermalTier,
        )
        if (!viewQualityDirty &&
            appliedResolutionProfile == resProfile &&
            appliedQualityPostOptions == qualityPost &&
            appliedColorGradingProfile == colorGradingProfile
        ) {
            return
        }
        viewQualityDirty = false
        appliedResolutionProfile = resProfile
        appliedQualityPostOptions = qualityPost
        appliedColorGradingProfile = colorGradingProfile

        view.isPostProcessingEnabled = nextProfile.postProcessingEnabled
        view.dithering = if (colorGradingProfile.temporalDitheringEnabled && nextProfile.temporalDitheringEnabled) {
            View.Dithering.TEMPORAL
        } else {
            View.Dithering.NONE
        }
        view.antiAliasing = if (qualityPost.fxaaEnabled && nextProfile.antiAliasingEnabled) {
            View.AntiAliasing.FXAA
        } else {
            View.AntiAliasing.NONE
        }
        val resolvedTaa = PlanetRendererConfig.resolveViewTaaPlan(
            qualityPost = qualityPost,
            antiAliasingEnabled = nextProfile.antiAliasingEnabled,
        )
        if (FilamentRenderPolicy.shouldUpdateTaaOptions(appliedResolvedTaaOptions, resolvedTaa)) {
            appliedResolvedTaaOptions = resolvedTaa
            applyTemporalAntiAliasingOptions(view, resolvedTaa)
        }
        motionVectorsOptions.enabled =
            resolvedTaa.enabled &&
            nextProfile.postProcessingEnabled &&
            motionVectorsSupported &&
            qualityPost.taaMotionVectorsEnabled
        view.motionVectorsOptions = motionVectorsOptions
        val effectiveMsaa = if (nextProfile.antiAliasingEnabled) qualityPost.msaaSampleCount else 1
        msaaOptions.enabled = effectiveMsaa > 1
        msaaOptions.sampleCount = effectiveMsaa
        view.multiSampleAntiAliasingOptions = msaaOptions

        dynResOptions.enabled = resProfile.enabled
        dynResOptions.minScale = resProfile.minScale
        dynResOptions.maxScale = resProfile.maxScale
        dynResOptions.quality = if (resProfile.highQualityUpscaling) View.QualityLevel.MEDIUM else View.QualityLevel.LOW
        view.dynamicResolutionOptions = dynResOptions
    }

    private fun applyTemporalAntiAliasingOptions(
        view: View,
        plan: FilamentTaaQualityPlan,
    ) {
        taaOptions.enabled = plan.enabled
        taaOptions.feedback = plan.feedback
        taaOptions.upscaling = plan.upscaling
        taaOptions.preventFlickering = plan.preventFlickering
        taaOptions.boxType = plan.boxType.toFilamentBoxType()
        taaOptions.varianceGamma = plan.varianceGamma
        taaOptions.depthDisocclusion = plan.depthDisocclusion
        taaOptions.sharpness = plan.sharpness
        view.temporalAntiAliasingOptions = taaOptions
    }

    private fun syncVSyncAndDisplayInfo() {
        val renderer = this.renderer ?: return
        val telemetry = displayPowerMonitor.telemetry.value
        val telemetryChanged = telemetry != appliedDisplayTelemetry
        if (telemetryChanged || viewQualityDirty) {
            syncViewQuality()
        }
        if (!telemetryChanged && !vsyncDirty) return

        if (telemetryChanged) {
            renderer.displayInfo = Renderer.DisplayInfo(
                telemetry.refreshRateHz,
                telemetry.presentationDeadlineNanos,
                telemetry.appVsyncOffsetNanos,
            )
            appliedDisplayTelemetry = telemetry
        }

        val effectiveFrameRateCap = PlanetRendererConfig.resolveEffectiveFrameRateCap(
            userFrameRateCap = currentSettings.frameRateCap,
            capTo30Fps = activeProfile.capTo30Fps,
        )
        val decision = vsyncController.resolve(
            mode = currentSettings.vsyncMode,
            displayRefreshHz = telemetry.refreshRateHz,
            power = telemetry.powerState,
            userFrameRateCap = effectiveFrameRateCap,
        )
        val decisionChanged = decision != currentVSyncDecision || vsyncDirty
        vsyncDirty = false
        if (decisionChanged) {
            currentVSyncDecision = decision
            renderer.frameRateOptions = Renderer.FrameRateOptions(
                decision.headRoomRatio,
                decision.scaleRate,
                decision.historySize,
                decision.vsyncInterval,
            )
            surfaceFrameRateApplier.apply(attachedHolder?.surface, decision)
            performanceHintController.updateTargetFps(decision.targetFps)
        }
        val powerState = telemetry.powerState
        val preferPowerEfficiency = SharedFramePacingCoordinator.resolvePreferPowerEfficiency(
            effectiveBatterySaver = currentSettings.batterySaverEnabled || powerState.osPowerSaveMode,
            powerState = powerState,
            pictureInPictureMode = pictureInPictureMode,
        )
        performanceHintController.setPreferPowerEfficiency(preferPowerEfficiency)
    }

    /** Lit opaque PBR instance owned by [materials] (backface culling enabled via `doubleSided = false`). */
    private fun litInstance(r: Float, g: Float, b: Float, a: Float = 1f): MaterialInstance {
        val mats = checkNotNull(materials) { "PlanetRenderer materials not initialized" }
        return mats.faceLit(
            app = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(r, g, b, a), 1f, 1f, 0f),
            pbr = LitMaterial.LEGACY_PRIM_PBR,
        )
    }

    /** Upload interleaved position + tangent-quat + uv (the prim/prim_lit material layout). */
    private fun upload(
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray,
        mi: MaterialInstance,
        bounds: Float,
        culling: Boolean = true,
    ): Int {
        val sc = checkNotNull(scene) { "PlanetRenderer scene not initialized" }
        val vertexCount = positions.size / 3
        val data = ByteBuffer.allocateDirect(vertexCount * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        for (v in 0 until vertexCount) {
            data.putFloat(positions[v * 3])
            data.putFloat(positions[v * 3 + 1])
            data.putFloat(positions[v * 3 + 2])
            Geometry.packNormalToTangentQuatShort4(normals[v * 3], normals[v * 3 + 1], normals[v * 3 + 2], data)
            Geometry.putUvFloat2(data, uvs[v * 2], uvs[v * 2 + 1])
        }
        data.flip()
        val vb = VertexBuffer.Builder().bufferCount(1).vertexCount(vertexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, Geometry.STRIDE)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 0, VertexBuffer.AttributeType.SHORT4, 12, Geometry.STRIDE)
            .normalized(VertexBuffer.VertexAttribute.TANGENTS)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 20, Geometry.STRIDE)
            .build(engine)
        vb.setBufferAt(engine, 0, data)
        val ibData = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder())
        indices.forEach { ibData.putInt(it) }
        ibData.flip()
        val ib = IndexBuffer.Builder().indexCount(indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.UINT).build(engine)
        ib.setBuffer(engine, ibData)
        val entity = EntityManager.get().create()
        RenderableManager.Builder(1)
            .boundingBox(Box(0f, 0f, 0f, bounds, bounds, bounds))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, indices.size)
            .material(0, mi)
            .culling(culling).castShadows(false).receiveShadows(false)
            .build(engine, entity)
        sc.addEntity(entity)
        entities += entity
        vertexBuffers += vb
        indexBuffers += ib
        return entity
    }

    private fun uploadTerrain(mesh: PlanetMesh) {
        val _ = upload(
            mesh.positions,
            mesh.normals,
            mesh.uvs,
            mesh.indices,
            litInstance(0.32f, 0.62f, 0.30f),
            (session.params.radius + 8.0).toFloat(),
        )
    }

    private fun uploadSea(mesh: PlanetMesh) {
        val mats = checkNotNull(materials) { "PlanetRenderer materials not initialized" }
        val mi = mats.flat.createInstance().also {
            it.setParameter("uColor", 0.10f, 0.35f, 0.75f, 0.72f)
            instances += it
        }
        // flat material needs only POSITION; reuse upload layout harmlessly
        // (extra attributes are ignored by Filament if undeclared).
        val _ = upload(
            mesh.positions,
            mesh.normals,
            mesh.uvs,
            mesh.indices,
            mi,
            (session.params.radius + 1.0).toFloat(),
        )
    }

    private fun buildAvatarMarker(): Int {
        // Octahedron marker, 0.5 m wide, 1.7 m tall, origin at feet.
        val pos = floatArrayOf(
            0f, 1.7f, 0f, 0f, 0f, 0f,
            0.25f, 0.85f, 0f, -0.25f, 0.85f, 0f, 0f, 0.85f, 0.25f, 0f, 0.85f, -0.25f,
        )
        val nrm = FloatArray(pos.size) { if (it % 3 == 1) 1f else 0f }
        val uv = FloatArray(12)
        val idx = intArrayOf(
            0, 4, 2, 0, 3, 4, 0, 5, 3, 0, 2, 5,
            1, 2, 4, 1, 4, 3, 1, 3, 5, 1, 5, 2,
        )
        return upload(pos, nrm, uv, idx, litInstance(0.95f, 0.55f, 0.15f), 2f)
    }

    override fun attachSurface(surfaceView: SurfaceView) {
        if (destroyed) return
        val previous = attachedSurface
        if (previous != null && previous !== surfaceView) {
            previous.holder.removeCallback(this)
            if (attachedHolder === previous.holder) {
                attachedHolder = null
            }
        }
        attachedSurface = surfaceView
        displayPowerMonitor.updateDisplay(surfaceView.display)
        vsyncDirty = true
        surfaceView.holder.addCallback(this)
    }

    override fun updateDisplay(display: Display?) {
        if (destroyed) return
        displayPowerMonitor.updateDisplay(display)
        if (display != null) {
            vsyncDirty = true
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed || !holder.surface.isValid) return
        attachedHolder = holder
        started = true
        displayPowerMonitor.start(attachedSurface?.display)
        swapChainCoordinator.onSurfaceCreated {
            engine.createSwapChain(holder.surface)
        }
        surfaceFrameRateApplier.reset()
        vsyncDirty = true
        syncVSyncAndDisplayInfo()
        Choreographer.getInstance().removeFrameCallback(this)
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        val view = this.view ?: return
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        view.viewport = Viewport(0, 0, this.width, this.height)
        camera?.setProjection(60.0, this.width.toDouble() / this.height.toDouble(), 0.1, 2000.0, Camera.Fov.VERTICAL)
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        vsyncDirty = true
        syncVSyncAndDisplayInfo()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (destroyed) return
        started = false
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        surfaceFrameRateApplier.reset()
        swapChainCoordinator.onSurfaceDestroyed()
        trimDispatcher.onStopped()
    }

    override fun doFrame(frameTimeNs: Long) {
        if (destroyed) return
        val renderer = this.renderer ?: return
        val view = this.view ?: return
        val camera = this.camera ?: return
        Choreographer.getInstance().postFrameCallback(this)
        if (swapChainCoordinator.hasPendingDestroy) {
            swapChainCoordinator.drainPending()
        }
        if (pendingTrim.isPending) {
            drainPendingTrim(fromStoppedHandler = false)
        }
        drainPendingDeviceTier()
        syncVSyncAndDisplayInfo()
        if (!AdaptiveVSyncController.shouldRenderFrame(
                frameTimeNanos = frameTimeNs,
                lastRenderedFrameNanos = lastRenderedFrameNanos,
                decision = currentVSyncDecision,
            ) ||
            !WorldRenderOptimization.shouldRenderFrame(
                frameTimeNanos = frameTimeNs,
                lastRenderedFrameNanos = lastRenderedFrameNanos,
                batterySaverEnabled = activeProfile.capTo30Fps,
            )
        ) {
            return
        }
        val workStartNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.0 else (frameTimeNs - lastFrameNs) / 1e9
        lastFrameNs = frameTimeNs
        val _ = session.tick(input(), dt)

        // Avatar marker transform from f64 state, converted at upload.
        val st = session.state
        val tm = engine.transformManager
        val inst = tm.getInstance(avatarEntity)
        if (inst != 0) {
            writeAvatarTransform(st.position, st.orientation, avatarTransform)
            tm.setTransform(inst, avatarTransform)
        }

        val (camPos, _) = session.cameraPose()
        val look = st.position + st.up * 1.6
        camera.lookAt(camPos.x, camPos.y, camPos.z, look.x, look.y, look.z, st.up.x, st.up.y, st.up.z)

        val sc = swapChainCoordinator.windowSwapChain ?: return
        if (attachedHolder?.surface?.isValid != true || width <= 0 || height <= 0) return
        if (renderer.beginFrame(sc, frameTimeNs)) {
            lastRenderedFrameNanos = frameTimeNs
            renderer.render(view)
            renderer.endFrame()
            val workNanos = (System.nanoTime() - workStartNs).coerceAtLeast(1L)
            performanceHintController.reportActualWorkDuration(
                totalDurationNanos = workNanos,
                cpuDurationNanos = workNanos,
                gpuDurationNanos = 0L,
                workPeriodStartTimestampNanos = workStartNs,
                targetFps = currentVSyncDecision.targetFps,
            )
        }
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        started = false
        trimDispatcher.cancel()
        meshLoadJob?.cancel()
        meshLoadJob = null
        meshScope.cancel()
        displayPowerMonitor.stop()
        performanceHintController.close()
        surfaceFrameRateApplier.reset()
        Choreographer.getInstance().removeFrameCallback(this)
        attachedHolder?.removeCallback(this)
        attachedHolder = null
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null
        val _ = engine.flushAndWait(SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS)
        val sc = scene
        entities.forEach { e ->
            sc?.remove(e)
            engine.destroyEntity(e)
            EntityManager.get().destroy(e)
        }
        entities.clear()
        vertexBuffers.forEach { engine.destroyVertexBuffer(it) }
        vertexBuffers.clear()
        indexBuffers.forEach { engine.destroyIndexBuffer(it) }
        indexBuffers.clear()
        instances.forEach { engine.destroyMaterialInstance(it) }
        instances.clear()
        sc?.skybox = null
        skybox?.let { engine.destroySkybox(it) }
        skybox = null
        sc?.indirectLight = null
        indirectLight?.let { engine.destroyIndirectLight(it) }
        indirectLight = null
        if (sunEntity != 0) {
            sc?.remove(sunEntity)
            engine.destroyEntity(sunEntity)
            EntityManager.get().destroy(sunEntity)
            sunEntity = 0
        }
        view?.colorGrading = null
        colorGrading?.let { engine.destroyColorGrading(it) }
        colorGrading = null
        val materials = this.materials
        if (materials != null) {
            materials.destroy()
            this.materials = null
        }
        swapChainCoordinator.destroyAll()
        view?.let { engine.destroyView(it) }
        view = null
        scene?.let { engine.destroyScene(it) }
        scene = null
        renderer?.let { engine.destroyRenderer(it) }
        renderer = null
        if (cameraEntity != 0) {
            if (camera != null) {
                engine.destroyCameraComponent(cameraEntity)
                camera = null
            }
            EntityManager.get().destroy(cameraEntity)
            cameraEntity = 0
        }
        engine.destroy()
    }
    companion object {
        private const val TAG = "PlanetRenderer"
        const val TERRAIN_RESOLUTION = PlanetMeshLoader.TERRAIN_RESOLUTION
        const val SEA_RESOLUTION = PlanetMeshLoader.SEA_RESOLUTION

        /** Build terrain and sea meshes off the UI thread before constructing [PlanetRenderer]. */
        fun generateMeshes(session: WorldSession): PlanetMeshes {
            val terrain = PlanetMesh.generate(session, resolution = TERRAIN_RESOLUTION)
            // Sea-level sphere: terrain below radius reads as ocean floor.
            val sea = object : WorldSession by session {
                override fun heightAt(direction: Vec3d): Double = 0.0
            }
            val seaMesh = PlanetMesh.generate(sea, resolution = SEA_RESOLUTION)
            return PlanetMeshes(terrain = terrain, sea = seaMesh)
        }
    }
}

/**
 * Writes the column-major `T * R` avatar transform matrix from f64 world state
 * into a pre-allocated [FloatArray] without per-frame heap allocations.
 */
internal fun writeAvatarTransform(position: Vec3d, orientation: Quatd, out: FloatArray) {
    require(out.size >= 16) { "Avatar transform buffer requires at least 16 floats (got ${out.size})" }
    val x = orientation.x
    val y = orientation.y
    val z = orientation.z
    val w = orientation.w
    // Column-major T * R.
    out[0] = (1.0 - 2.0 * (y * y + z * z)).toFloat()
    out[1] = (2.0 * (x * y + z * w)).toFloat()
    out[2] = (2.0 * (x * z - y * w)).toFloat()
    out[3] = 0f
    out[4] = (2.0 * (x * y - z * w)).toFloat()
    out[5] = (1.0 - 2.0 * (x * x + z * z)).toFloat()
    out[6] = (2.0 * (y * z + x * w)).toFloat()
    out[7] = 0f
    out[8] = (2.0 * (x * z + y * w)).toFloat()
    out[9] = (2.0 * (y * z - x * w)).toFloat()
    out[10] = (1.0 - 2.0 * (x * x + y * y)).toFloat()
    out[11] = 0f
    out[12] = position.x.toFloat()
    out[13] = position.y.toFloat()
    out[14] = position.z.toFloat()
    out[15] = 1f
}

internal data class GeneratedPlanetMeshes(
    val terrain: PlanetMesh,
    val sea: PlanetMesh,
)

internal object PlanetMeshLoader {
    const val TERRAIN_RESOLUTION = 48
    const val SEA_RESOLUTION = 32
    const val CONSTRAINED_TERRAIN_RESOLUTION = 24
    const val CONSTRAINED_SEA_RESOLUTION = 16

    fun terrainResolutionFor(deviceTier: DeviceTier): Int = when (deviceTier) {
        DeviceTier.CONSTRAINED -> CONSTRAINED_TERRAIN_RESOLUTION
        DeviceTier.STANDARD, DeviceTier.HIGH_END -> TERRAIN_RESOLUTION
    }

    fun seaResolutionFor(deviceTier: DeviceTier): Int = when (deviceTier) {
        DeviceTier.CONSTRAINED -> CONSTRAINED_SEA_RESOLUTION
        DeviceTier.STANDARD, DeviceTier.HIGH_END -> SEA_RESOLUTION
    }

    suspend fun generateMeshes(
        session: WorldSession,
        deviceTier: DeviceTier,
    ): GeneratedPlanetMeshes = generateMeshes(
        session = session,
        terrainResolution = terrainResolutionFor(deviceTier),
        seaResolution = seaResolutionFor(deviceTier),
    )

    suspend fun generateMeshes(
        session: WorldSession,
        terrainResolution: Int = TERRAIN_RESOLUTION,
        seaResolution: Int = SEA_RESOLUTION,
    ): GeneratedPlanetMeshes {
        currentCoroutineContext().ensureActive()
        val terrain = PlanetMesh.generate(session, resolution = terrainResolution)
        currentCoroutineContext().ensureActive()
        // Sea-level sphere: terrain below radius reads as ocean floor.
        val seaSession = object : WorldSession by session {
            override fun heightAt(direction: Vec3d): Double = 0.0
        }
        val sea = PlanetMesh.generate(seaSession, resolution = seaResolution)
        return GeneratedPlanetMeshes(terrain = terrain, sea = sea)
    }

    fun launchLoad(
        scope: CoroutineScope,
        session: WorldSession,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        uploadDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        terrainResolution: Int = TERRAIN_RESOLUTION,
        seaResolution: Int = SEA_RESOLUTION,
        isDestroyed: () -> Boolean,
        onReady: (GeneratedPlanetMeshes) -> Unit,
    ): Job = scope.launch(computeDispatcher) {
        if (isDestroyed()) return@launch
        val meshes = generateMeshes(
            session = session,
            terrainResolution = terrainResolution,
            seaResolution = seaResolution,
        )
        withContext(uploadDispatcher) {
            if (!isDestroyed()) {
                onReady(meshes)
            }
        }
    }
}

/**
 * Minimal 2-shader material loader for [PlanetRenderer] that loads only `prim_lit` and `flat`
 * and bounds its lit [MaterialInstance] cache using [Materials.cacheCapsFor] for [deviceTier].
 */
internal class PlanetMaterials(
    private val engine: Engine,
    private val context: Context,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
) {
    private var activeDeviceTier: DeviceTier = deviceTier
    private var destroyed: Boolean = false

    private fun load(name: String): Material {
        val startNs = System.nanoTime()
        val bytes = context.assets.open("materials/$name.filamat").use { it.readBytes() }
        return MobileMaterialCompiler.buildMaterialFromBytes(engine, bytes).also {
            MobileMaterialCompiler.recordAssetLoad(name, bytes.size, (System.nanoTime() - startNs) / 1_000_000L)
        }
    }

    val primLit: Material = load(MATERIAL_PRIM_LIT)
    val flat: Material = load(MATERIAL_FLAT)

    private val white: Texture = Texture.Builder().width(1).height(1).levels(1).sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.RGBA8).build(engine).also {
            val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).put(byteArrayOf(-1, -1, -1, -1)).also { b -> b.flip() }
            it.uploadImage(engine, 0, px, Texture.Format.RGBA, Texture.Type.UBYTE)
        }

    private val sampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
        TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.REPEAT,
    )

    private val shadowMapSampler = TextureSampler(
        TextureSampler.MinFilter.NEAREST,
        TextureSampler.MagFilter.NEAREST,
        TextureSampler.WrapMode.CLAMP_TO_EDGE,
    )

    private val shadowParamCaps: ProjectorShadowBindingLogic.ShadowParamCaps by lazy {
        ProjectorShadowBindingLogic.ShadowParamCaps.resolve { name -> primLit.hasParameter(name) }
    }

    private val retiredInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())

    private val litInstances = BoundedMaterialCache<LitMaterialKey, MaterialInstance>(
        maxEntries = litCacheCapFor(activeDeviceTier),
    ) { _, mi ->
        val _ = retiredInstances.add(mi)
    }

    fun faceLit(
        app: FaceAppearance,
        pbr: ResolvedPbr = LitMaterial.LEGACY_PRIM_PBR,
    ): MaterialInstance {
        val identityKhr = TextureTransform()
        val key = LitMaterialKey.ofOpaque(
            app = app,
            textureNative = 0L,
            resolved = pbr,
            khrBase = identityKhr,
            normalNative = 0L,
            khrNormal = identityKhr,
            mrNative = 0L,
            khrMr = identityKhr,
            emissiveNative = 0L,
            khrEmissive = identityKhr,
            emissiveMask = false,
            legacyNormalUv = false,
            normalMapIsRg8 = false,
            baseTextureRequiresShaderSrgbDecode = false,
            emissiveTextureRequiresShaderSrgbDecode = false,
            isolationKey = 0L,
            occlusionNative = 0L,
            khrOcclusion = identityKhr,
        )
        return litInstances.getOrPut(key) {
            primLit.createInstance().also { mi ->
                val uColor = LitMaterial.resolveLitColor(app, pbr)
                val uEmissive = LitMaterial.resolveLitEmissive(pbr)
                mi.setParameter("uColor", uColor[0], uColor[1], uColor[2], uColor[3])
                mi.setParameter("uRoughness", pbr.roughness)
                mi.setParameter("uMetallic", pbr.metallic)
                mi.setParameter("uEmissive", uEmissive[0], uEmissive[1], uEmissive[2])
                mi.setParameter("uEmissiveMask", 0f)
                mi.setParameter("uUseTexture", 0f)
                mi.setParameter("uUvXform", app.repeatU, app.repeatV, app.offsetU, app.offsetV)
                mi.setParameter("uRotation", app.rotation)
                mi.setParameter("uKhrXform", identityKhr.offsetU, identityKhr.offsetV, identityKhr.scaleU, identityKhr.scaleV)
                mi.setParameter("uKhrRotation", identityKhr.rotation)
                mi.setParameter("uTexture", white, sampler)
                mi.setParameter("uUseNormalMap", 0f)
                mi.setParameter("uNormalScale", pbr.normalScale)
                mi.setParameter("uLegacyNormalUv", 0f)
                mi.setParameter("uKhrNormalXform", identityKhr.offsetU, identityKhr.offsetV, identityKhr.scaleU, identityKhr.scaleV)
                mi.setParameter("uKhrNormalRotation", identityKhr.rotation)
                mi.setParameter("uNormalMap", white, sampler)
                mi.setParameter("uUseMetallicRoughnessMap", 0f)
                mi.setParameter("uUseOcclusionMap", 0f)
                mi.setParameter("uOcclusionStrength", pbr.occlusionStrength)
                mi.setParameter("uLegacySpecularMode", 0f)
                mi.setParameter("uSpecColor", 1f, 1f, 1f)
                mi.setParameter("uSpecExp", 0f)
                mi.setParameter("uEnvIntensity", 0f)
                mi.setParameter("uKhrMrXform", identityKhr.offsetU, identityKhr.offsetV, identityKhr.scaleU, identityKhr.scaleV)
                mi.setParameter("uKhrMrRotation", identityKhr.rotation)
                mi.setParameter("uMetallicRoughnessMap", white, sampler)
                mi.setParameter("uKhrOcclusionXform", identityKhr.offsetU, identityKhr.offsetV, identityKhr.scaleU, identityKhr.scaleV)
                mi.setParameter("uKhrOcclusionRotation", identityKhr.rotation)
                mi.setParameter("uOcclusionMap", white, sampler)
                mi.setParameter("uUseEmissiveMap", 0f)
                mi.setParameter("uKhrEmissiveXform", identityKhr.offsetU, identityKhr.offsetV, identityKhr.scaleU, identityKhr.scaleV)
                mi.setParameter("uKhrEmissiveRotation", identityKhr.rotation)
                mi.setParameter("uEmissiveMap", white, sampler)
                mi.setParameter("uUseProjector", 0f)
                ProjectorShadowBindingLogic.applyShadowParams(
                    shadowTexture = null,
                    fallbackTexture = white,
                    lightSpaceMatrix = null,
                    caps = shadowParamCaps,
                    delta = ProjectorShadowBindingLogic.ShadowUpdateDelta.INITIALIZE,
                    setFloat = { name, value -> mi.setParameter(name, value) },
                    setMat4 = { name, matrix -> mi.setParameter(name, MaterialInstance.FloatElement.MAT4, matrix, 0, 1) },
                    setTexture = { name, tex -> mi.setParameter(name, tex, shadowMapSampler) },
                )
                mi.setParameter("uProjMap", white, sampler)
                mi.setDoubleSided(pbr.doubleSided)
                mi.setParameter("uGlow", app.glow)
            }
        }
    }

    fun updateDeviceTier(tier: DeviceTier) {
        if (destroyed || tier == activeDeviceTier) return
        activeDeviceTier = tier
        litInstances.resize(litCacheCapFor(tier))
    }

    fun trimCaches(aggressive: Boolean) {
        if (destroyed) return
        if (aggressive) {
            litInstances.evictAll()
        } else {
            litInstances.evictOldestTo(litInstances.maxEntries / 2)
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        val allInstances = Collections.newSetFromMap(IdentityHashMap<MaterialInstance, Boolean>())
        allInstances.addAll(litInstances.values)
        allInstances.addAll(retiredInstances)
        for (mi in allInstances) {
            if (mi.nativeObject != 0L) {
                engine.destroyMaterialInstance(mi)
            }
        }
        litInstances.clear()
        retiredInstances.clear()
        engine.destroyTexture(white)
        engine.destroyMaterial(primLit)
        engine.destroyMaterial(flat)
    }

    companion object {
        const val MATERIAL_PRIM_LIT: String = "prim_lit"
        const val MATERIAL_FLAT: String = "flat"

        /** Exact 2 shaders loaded by [PlanetMaterials] (instead of all 18 world materials). */
        val REQUIRED_MATERIAL_NAMES: List<String> = listOf(
            MATERIAL_PRIM_LIT,
            MATERIAL_FLAT,
        )

        /** Tier-bounded lit [MaterialInstance] cache ceiling for [PlanetMaterials]. */
        fun litCacheCapFor(deviceTier: DeviceTier): Int = Materials.cacheCapsFor(deviceTier).maxLit
    }
}
