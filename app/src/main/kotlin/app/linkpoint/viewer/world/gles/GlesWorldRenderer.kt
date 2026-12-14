package app.linkpoint.viewer.world.gles

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.ViewConfiguration
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.RenderPipelineTelemetry
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraAtmosphere
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.PrecipitationKind
import app.linkpoint.core.env.WeatherEngine
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarPose
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.scene.effectiveBaseColorTexture
import app.linkpoint.core.scene.effectiveSlotTexture
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.BoundedGpuGeometryCache
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.DevicePowerState
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.Geometry
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.Lighting
import app.linkpoint.viewer.world.MultiHudState
import app.linkpoint.viewer.world.PendingTrimSignal
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderThreadTrimDispatcher
import app.linkpoint.viewer.world.VSyncDecision
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.ViewportTapDetector
import app.linkpoint.viewer.world.ViewportTouchController
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ProjectedWorldLabelKind
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedParticleStepCoordinator
import app.linkpoint.viewer.world.shared.SharedPredictivePreloadCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import app.linkpoint.viewer.world.shared.SharedViewportPickCoordinator
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import app.linkpoint.viewer.world.shared.WorldLabelProjector
import app.linkpoint.viewer.world.shared.effectiveVramBudgetMb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Clean-room Lumiya-inspired OpenGL ES 3.0 (with automatic ES 2.0 fallback) 3D renderer for
 * Linkpoint. Implements [WorldRenderEngine] with full parity for prims, LLMesh, sculpts,
 * rigged avatars (GPU bone palette on ES 3.0 + CPU fallback), Animesh, ARC JellyDolls,
 * WindLight/EEP sky, terrain splatmap, animated water & water prims, particles, 3D beacon,
 * worn orthographic HUDs, 3D picking, TalkBack virtual nodes, and full scene diagnostics.
 */
class GlesWorldRenderer(
    private val context: Context,
    private val session: ViewerSession,
    private val meshes: MeshFetcher,
    private val textureFetcher: TextureFetcher,
    private val sculpts: SculptFetcher,
    private val materialFetcher: MaterialFetcher? = null,
    animFetcher: AnimFetcher? = null,
    private val predictivePreloader: PredictiveTexturePreloader = PredictiveTexturePreloader(),
    private val sharedPool: SharedRenderResourcePool = SharedRenderResourcePool(),
    private val legacyMaterialFetcher: LegacyMaterialFetcher? = null,
) : WorldRenderEngine,
    SurfaceHolder.Callback,
    Choreographer.FrameCallback {
    override val backend: RenderEngineBackend = RenderEngineBackend.OPENGL_ES

    private val glContext = GlesContextManager()
    private var shaders: GlesShaderLibrary? = null
    private val uniformBuffers = GlesUniformBuffers()
    private var textures: GlesTextureCache? = null
    private var envPasses: GlesEnvironmentPasses? = null
    private var hudPass: GlesHudPass? = null
    private var postBloomPass: GlesPostBloomPass? = null
    private val avatarTracker = SharedAvatarPoseCoordinator(animFetcher)
    private val lighting = Lighting()
    private var latestEnvSample: EnvSample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
    private var latestAuroraFrame: AuroraAtmosphereFrame =
        AuroraAtmosphere.evaluate(
            sample = latestEnvSample,
            cameraPose = CameraPose(Vec3(128f, 120f, 24f), Vec3(128f, 128f, 22f)),
            aspectRatio = 1f,
            waterHeight = 20f,
            timeSeconds = 0f,
        )

    private data class PrimCacheKey(
        val params: PrimParams,
        val mirrorMask: Int,
    )

    private data class MeshCacheKey(
        val assetId: UUID,
        val lod: String,
        val mirrorMask: Int,
    )

    private var lastRegionHandle = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTrim = PendingTrimSignal()
    private val trimDispatcher = RenderThreadTrimDispatcher(
        pendingTrim = pendingTrim,
        mainHandler = mainHandler,
        isStarted = { started },
        isDestroyed = { destroyed },
        onDrainStopped = { drainPendingTrimWhenStopped() },
    )
    private val drawn = HashMap<Long, GlesDrawnObject>()
    private val dynamicDrawnIndex = GlesDynamicDrawnIndex()
    private val animatedDrawnIds: MutableSet<Long> get() = dynamicDrawnIndex.animatedDrawnIds
    private val flexDrawnIds: MutableSet<Long> get() = dynamicDrawnIndex.flexDrawnIds
    private var readyAttachmentsVersion: Long = 0L
    private val primCache = BoundedGpuGeometryCache<PrimCacheKey, GlesMeshBuffer>(
        maxEntries = MAX_PRIM_CACHE_ENTRIES,
        maxEstimatedBytes = MAX_PRIM_CACHE_BYTES,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val meshCache = BoundedGpuGeometryCache<MeshCacheKey, GlesMeshBuffer>(
        maxEntries = MAX_MESH_CACHE_ENTRIES,
        maxEstimatedBytes = MAX_MESH_CACHE_BYTES,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val sculptCache = BoundedGpuGeometryCache<String, GlesMeshBuffer>(
        maxEntries = MAX_SCULPT_CACHE_ENTRIES,
        maxEstimatedBytes = MAX_SCULPT_CACHE_BYTES,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val pickingSupport = SharedWorldPickingSupport(session.scene, meshes, sculpts, sharedPool) { lodFactor }
    private val particleStepCoordinator = SharedParticleStepCoordinator()
    private val waterPrimMeshes = ArrayList<Pair<GlesMeshBuffer, FloatArray>>()
    private var waterHiddenLocalIds: Set<Long> = emptySet()
    private val activeLights = ArrayList<GlesLightUniform>()

    // ---- Camera & settings contract ----
    override val cameraRig = CameraRig()
    override var yaw: Float
        get() = cameraRig.yaw
        set(v) {
            cameraRig.yaw = v
        }
    override var pitch: Float
        get() = cameraRig.pitch
        set(v) {
            cameraRig.pitch = v
        }
    override var distance: Float
        get() = cameraRig.distance
        set(v) {
            cameraRig.distance = v
        }
    override var fovDegrees: Float
        get() = cameraRig.fovDegrees
        set(v) {
            cameraRig.fovDegrees = CameraRig.clampFovDegrees(v)
        }

    @Volatile override var dynamicSkyIbl: Boolean = true

    @Volatile override var backgroundWarmupEnabled: Boolean = true

    @Volatile override var shadowDetail: Int = 1

    @Volatile override var shadowResolutionScale: Float = 1f

    @Volatile override var glowOn: Boolean = true

    // Bounce tint / adaptive exposure are Filament-path features for now;
    // the GLES post chain keeps its fixed ACES curve (see glowOn above).
    @Volatile override var bounceLightLevel: Int = 0

    @Volatile override var adaptiveExposureEnabled: Boolean = false

    @Volatile override var antiAliasingMode: app.linkpoint.viewer.world.AntiAliasingMode =
        app.linkpoint.viewer.world.AntiAliasingMode.DEFAULT

    @Volatile override var ssaoQuality: app.linkpoint.viewer.world.SsaoQuality =
        app.linkpoint.viewer.world.SsaoQuality.DEFAULT

    @Volatile override var ssrEnabled: Boolean = false

    @Volatile override var gpuSkinningEnabled: Boolean = true

    @Volatile override var stereoPreviewEnabled: Boolean = false

    @Volatile override var stereoHeadTrackingPaused: Boolean = false

    @Volatile private var lastStereoEyes: Pair<CameraPose, CameraPose>? = null
    private var lastA11ySyncFingerprint: Int = 0
    private var lastA11ySyncNanos: Long = 0L

    @Volatile override var drawDistanceMeters: Float = WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS
        set(value) {
            val clamped = WorldRenderOptimization.clampDrawDistance(value)
            if (field != clamped) {
                field = clamped
                forceSync = true
            }
        }

    @Volatile override var maxDrawnObjects: Int = WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS
        set(value) {
            val clamped = WorldRenderOptimization.clampMaxObjects(value)
            if (field != clamped) {
                field = clamped
                forceSync = true
            }
        }

    @Volatile override var lodFactor: Float = WorldRenderOptimization.DEFAULT_LOD_FACTOR
        set(value) {
            val clamped = WorldRenderOptimization.clampLodFactor(value)
            if (field != clamped) {
                field = clamped
                forceSync = true
            }
        }

    @Volatile override var dynamicResolutionEnabled: Boolean = true

    @Volatile override var batterySaverEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updateAppBatterySaver(value)
                vsyncDirty = true
                lastRenderedFrameNanos = 0L
            }
        }

    @Volatile override var pictureInPictureMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updatePictureInPictureMode(value)
                vsyncDirty = true
                lastRenderedFrameNanos = 0L
            }
        }

    @Volatile override var vsyncMode: VSyncMode = VSyncMode.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                vsyncController.resetLoadState()
                vsyncDirty = true
                lastRenderedFrameNanos = 0L
            }
        }

    @Volatile override var frameRateCap: FrameRateCap = FrameRateCap.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                vsyncDirty = true
                lastRenderedFrameNanos = 0L
            }
        }

    @Volatile override var hapticsEnabled: Boolean = true

    @Volatile override var predictiveTexturePreloadingEnabled: Boolean = true
        set(value) {
            field = value
            predictivePreloader.enabled = value
            if (!value) {
                predictivePreloadCoordinator.clearAll()
            }
        }

    @Volatile override var auroraSettings: AuroraRenderSettings = AuroraRenderSettings.DEFAULT

    @Volatile override var weatherSettings: WeatherSettings = WeatherSettings.DEFAULT

    @Volatile override var cinematicLook: CinematicLookSettings = CinematicLookSettings.DEFAULT
        set(value) {
            val prev = field
            field = value
            if (prev.isolateSelfOnly != value.isolateSelfOnly) {
                forceSync = true
            }
        }

    @Volatile
    override var avatarPoseState: app.linkpoint.core.scene.AvatarPoseState =
        app.linkpoint.core.scene.AvatarPoseState.INACTIVE
        set(value) {
            if (field != value) {
                field = value
                avatarTracker.selfPoserOverrides = AvatarPoser.toQuaternionMap(value)
            }
        }

    override fun resetAvatarSkeleton(ownAvatarId: UUID?) {
        avatarPoseState = app.linkpoint.core.scene.AvatarPoseState.INACTIVE
        avatarTracker.requestSelfSkeletonReset(ownAvatarId)
        forceSync = true
    }

    @Volatile override var latestWeatherFrame: WeatherFrame = WeatherFrame.CLEAR
        private set

    @Volatile override var activeBeacon: WorldBeacon? = null

    @Volatile override var cubemapPoseOverride: CameraPose? = null
    override var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)? = null
    override var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)? = null
    override var onWorldPick: ((PickHit) -> Unit)? = null

    @Volatile override var diagnosticPickMode: Boolean = false
    override var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)? = null

    @Volatile override var renderDebugFilter: RenderDebugFilter = RenderDebugFilter()

    private val _projectedWorldLabels = MutableStateFlow<List<ProjectedWorldLabel>>(emptyList())
    override val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>> = _projectedWorldLabels.asStateFlow()
    private var lastProjectedLabelsNanos = 0L

    @Volatile override var showHoverTextLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    @Volatile override var showAvatarNameplateLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    @Volatile override var allowAvatarNameplateLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    @Volatile override var stats: WorldStats = WorldStats(engineLabel = "GLES 3.0")
        private set

    private val multiHudState = MultiHudState(
        minScale = HUD_SCALE_MIN,
        maxScale = HUD_SCALE_MAX,
        maxOffset = HUD_OFFSET_MAX,
    )
    private val hudControls = SharedHudControlCoordinator(
        session = session,
        multiHudState = multiHudState,
        isDestroyed = { destroyed },
        isStereoPreviewEnabled = { stereoPreviewEnabled },
        isDiagnosticPickMode = { diagnosticPickMode },
        isHapticsEnabled = { hapticsEnabled },
        surfaceProvider = { attachedSurface },
        pickAt = { x, y, w, h -> hudPass?.pickAt(visibleHudIds, ::hudTransformFor, x, y, w, h) },
        pickHud = { hudRootId, x, y, w, h -> hudPass?.pickHud(hudRootId, hudTransformFor(hudRootId), x, y, w, h) },
        onTap = { x, y, w, h -> hudPass?.onTap(visibleHudIds, ::hudTransformFor, x, y, w, h) == true },
        activateVirtualPrim = { localId, centerX, centerY, w, h ->
            hudPass?.activateVirtualPrim(visibleHudIds, ::hudTransformFor, localId, centerX, centerY, w, h) == true
        },
    )

    override val wornHuds: List<HudOption> get() = hudControls.wornHuds
    override val visibleHudIds: List<Long> get() = hudControls.visibleHudIds
    override val displayedHudId: Long? get() = hudControls.displayedHudId
    override var hudEditLayoutMode: Boolean
        get() = hudControls.hudEditLayoutMode
        set(value) {
            hudControls.hudEditLayoutMode = value
        }
    override val hudScaleFactor: Float get() = hudControls.hudScaleFactor
    override val hudOffsetX: Float get() = hudControls.hudOffsetX
    override val hudOffsetY: Float get() = hudControls.hudOffsetY

    // ---- Lifecycle & timing ----
    private val displayPowerMonitor = DevicePowerDisplayMonitor(context)
    private val vsyncController = AdaptiveVSyncController()

    @Volatile private var vsyncDirty: Boolean = true

    @Volatile private var currentVSyncDecision: VSyncDecision =
        vsyncController.resolve(
            mode = VSyncMode.DEFAULT,
            displayRefreshHz = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
            power = DevicePowerState(),
        )
    private val surfaceFrameRateApplier = SharedSurfaceFrameRateApplier()

    @Volatile private var attachedSurface: WorldSurfaceView? = null

    @Volatile private var destroyed = false

    @Volatile private var started = false
    private var glInitialized = false
    private var viewportWidth = 1
    private var viewportHeight = 1
    private var aspect = 1f
    private var pendingVramBudgetBytes: Long = app.linkpoint.core.image.TextureEviction.DEFAULT_BUDGET_BYTES

    private var ownLocalId: Long? = null
    private var targetX = 128f
    private var targetY = 128f
    private var targetZ = 30f
    private var lastAvatarEyeHeight: Float = AvatarRig.eyeOffsetZ(AvatarRig.REST_HEIGHT)
    private val camPos = FloatArray(3)
    private val viewCamPos = FloatArray(3)

    @Volatile private var lastCameraPose: CameraPose =
        CameraPose(Vec3(122f, 128f, 32f), Vec3(128f, 128f, 30f), Vec3(0f, 0f, 1f))

    @Volatile private var frustumCuller: FrustumCuller? = null
    private var lastStructuralVersion = -1L
    private var lastSyncNanos = 0L
    private var lastEnvSyncNanos = 0L
    private var lastWeatherShelterCheckNs = 0L
    private var cachedWeatherSheltered = false
    private val baseSunLightColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private val modulatedSunLightColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private var forceSync = true
    private var lastFrameNanos = 0L
    private var lastBackgroundWarmupNanos = 0L

    @Volatile private var lastRenderedFrameNanos = 0L
    private var elapsedSeconds = 0f
    private var frames = 0
    private var fpsClock = 0L

    // Scratch matrices & draw-list buffers (zero allocations per frame)
    private val viewMat = FloatArray(16)
    private val projMat = FloatArray(16)
    private val viewProjMat = FloatArray(16)
    private val skyViewMat = FloatArray(16)
    private val skyViewProjMat = FloatArray(16)
    private val scratchDrawItems = ArrayList<GlesDrawItem<GlesMeshBuffer>>(256)
    private val retainedDrawCache = RetainedGlesDrawCache<GlesMeshBuffer>()
    private var isBuildingDrawItems: Boolean = false
    private var textureDestroyEpoch: Long = 0L
    private var hasPendingDrawTextures: Boolean = true
    private var lastMaterialCompletionVersion: Long = -1L
    private val frameGovernor = AdaptiveFrameGovernor()

    @Volatile private var currentBudget = frameGovernor.currentSnapshot
    private val bgPrepWorker = BackgroundFramePrepWorker("linkpoint-gles-frame-prep")
    private val predictivePreloadCoordinator =
        SharedPredictivePreloadCoordinator(
            bgPrepWorker,
            predictivePreloader,
            session.scene,
            { session.selfId },
            sharedPool,
            textureFetcher,
            peekMaterial = { id -> materialFetcher?.peek(id) },
            prepareTopDownSlab = false,
            maxWarmQueueSize = MAX_PREDICTIVE_WARM_QUEUE,
        )
    private val lightPosRangeBuf = FloatArray(GlesShaderCatalog.MAX_POINT_LIGHTS * 4)
    private val lightColorIntBuf = FloatArray(GlesShaderCatalog.MAX_POINT_LIGHTS * 4)

    private val sharedTexturePooledListener: (UUID, app.linkpoint.viewer.world.shared.SharedTextureEntry) -> Unit = {
            id,
            _,
        ->
        if (!destroyed && sharedPool.textureStreamer.isVisibleTrack(id)) {
            hasPendingDrawTextures = true
            retainedDrawCache.invalidate()
        }
    }

    private val viewportPicker = SharedViewportPickCoordinator(
        threadName = "linkpoint-gles-picker",
        session = session,
        cameraRig = cameraRig,
        hudControls = hudControls,
        pickingSupport = pickingSupport,
        isDestroyed = { destroyed },
        isStereoPreviewEnabled = { stereoPreviewEnabled },
        isStereoHeadTrackingPaused = { stereoHeadTrackingPaused },
        lastStereoEyesProvider = { lastStereoEyes },
        lastCameraPoseProvider = { lastCameraPose },
        targetProvider = { Vec3(targetX, targetY, targetZ) },
        fovDegreesProvider = { fovDegrees },
        isDiagnosticPickMode = { diagnosticPickMode },
        setDiagnosticPickMode = { diagnosticPickMode = it },
        ownLocalIdProvider = { ownLocalId },
        assetBlacklistProvider = { assetBlacklist },
        buildDiagnosticRayTargets = { activePose, fov ->
            GlesSceneDiagnostics.buildDiagnosticRayTargets(
                session = session,
                drawn = drawn,
                pose = activePose,
                fov = fov,
                culler = frustumCuller,
                selfLocalId = ownLocalId,
                lodFactor = lodFactor,
                textures = textures ?: GlesTextureCache(textureFetcher, glContext.isEs3, sharedPool = sharedPool),
                textureFetcher = textureFetcher,
                waterHiddenLocalIds = waterHiddenLocalIds,
                meshes = meshes,
                sculpts = sculpts,
            )
        },
        onWorldPickProvider = { onWorldPick },
        onDiagnosticPickProvider = { onDiagnosticPick },
    )

    override fun setVramBudgetMb(mb: Int) {
        val bytes = effectiveVramBudgetMb(mb, Runtime.getRuntime().maxMemory()).toLong() * 1024L * 1024L
        pendingVramBudgetBytes = bytes
        textures?.budgetBytes = bytes
        sharedPool.updateVramBudgetMb(mb)
    }

    override fun setAvatarComplexitySettings(
        maxArc: Int,
        overrides: Map<UUID, AvatarRenderOverride>,
    ) {
        avatarTracker.maxAvatarComplexity = maxArc
        avatarTracker.avatarOverrides = overrides
        forceSync = true
    }

    @Volatile private var assetBlacklist: AssetBlacklistSnapshot = AssetBlacklistSnapshot.EMPTY
    private val blacklistVersion = AtomicLong(0L)

    override fun setAssetBlacklist(snapshot: AssetBlacklistSnapshot) {
        if (assetBlacklist == snapshot) return
        assetBlacklist = snapshot
        blacklistVersion.incrementAndGet()
        forceSync = true
    }

    override fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport? = avatarTracker.complexityReportFor(avatarId)

    override fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) {
        renderDebugFilter = transform(renderDebugFilter)
        forceSync = true
    }

    override fun resetRenderDebugFilter(preserveMouselookPref: Boolean) {
        val keepMouselook = if (preserveMouselookPref) renderDebugFilter.hideSelfInMouselook else true
        renderDebugFilter = RenderDebugFilter(hideSelfInMouselook = keepMouselook)
        forceSync = true
    }

    override fun hudTransformFor(id: Long): HudLayoutTransform = hudControls.hudTransformFor(id)
    override fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform> = hudControls.hudLayoutSnapshots()

    override fun selectHud(id: Long?) = hudControls.selectHud(id)

    override fun setHudVisible(id: Long, visible: Boolean) = hudControls.setHudVisible(id, visible)

    override fun toggleHudVisibility(id: Long) = hudControls.toggleHudVisibility(id)

    override fun showAllHuds() = hudControls.showAllHuds()

    override fun hideAllHuds() = hudControls.hideAllHuds()

    override fun startEditingHud(id: Long) = hudControls.startEditingHud(id)

    override fun adjustHudScale(delta: Float) = hudControls.adjustHudScale(delta)

    override fun nudgeHudOffset(deltaX: Float, deltaY: Float) = hudControls.nudgeHudOffset(deltaX, deltaY)

    override fun nudgeCameraPitch(deltaRadians: Float) {
        cameraRig.orbit(deltaYaw = 0f, deltaPitch = deltaRadians)
        attachedSurface?.invalidateVirtualNodes()
    }

    override fun activateFocusedHudPrim(): Boolean = hudControls.activateFocusedHudPrim()

    override fun resetHudLayout() = hudControls.resetHudLayout()

    override fun setGlobalHudLayout(
        globalScale: Float,
        paddingH: Float,
        paddingTop: Float,
        paddingBottom: Float,
    ) = hudControls.setGlobalHudLayout(globalScale, paddingH, paddingTop, paddingBottom)

    override fun restoreHudLayout(
        displayedHudId: Long?,
        scaleFactor: Float,
        offsetX: Float,
        offsetY: Float,
        visibleHudIds: List<Long>,
        layouts: Map<Long, HudLayoutTransform>,
        knownWornHudIds: List<Long>,
    ) = hudControls.restoreHudLayout(
        displayedHudId = displayedHudId,
        scaleFactor = scaleFactor,
        offsetX = offsetX,
        offsetY = offsetY,
        visibleHudIds = visibleHudIds,
        layouts = layouts,
        knownWornHudIds = knownWornHudIds,
    )

    override fun currentEyePosition(): Vec3 = lastCameraPose.eye

    override fun pickCenter(): PickHit? = viewportPicker.pickCenter(viewportWidth, viewportHeight, aspect)

    override fun pickDiagnosticCenter(): Boolean = viewportPicker.pickDiagnosticCenter(attachedSurface)

    override fun captureSceneDiagnostics(
        includeMeshIntegrityCheck: Boolean,
        includeAllRegionObjects: Boolean,
    ): SceneDiagnosticsSnapshot {
        val tex = textures
        val env = envPasses
        return GlesSceneDiagnostics.captureSnapshot(
            session = session,
            drawn = drawn,
            avatarTracker = avatarTracker,
            pose = lastCameraPose,
            cameraModeLabel = cameraRig.mode.label,
            fov = fovDegrees,
            drawDist = drawDistanceMeters,
            filter = renderDebugFilter,
            culler = frustumCuller,
            selfLocalId = ownLocalId,
            lodFactor = lodFactor,
            textures = tex ?: GlesTextureCache(textureFetcher, isEs3 = glContext.isEs3, sharedPool = sharedPool),
            textureFetcher = textureFetcher,
            waterHiddenLocalIds = waterHiddenLocalIds,
            meshes = meshes,
            sculpts = sculpts,
            particlesCount = stats.particles,
            lightsCount = activeLights.size,
            skyEnabled = renderDebugFilter.showSky,
            cloudsActive = env?.isCloudsActive == true,
            starsActive = env?.isStarsActive == true,
            terrainActive = renderDebugFilter.showTerrain && env?.isTerrainReady == true,
            waterActive = renderDebugFilter.showWater,
            materialStatuses = shaders?.compileRecords().orEmpty(),
            includeMeshIntegrityCheck = includeMeshIntegrityCheck,
            includeAllRegionObjects = includeAllRegionObjects,
            pipelineTelemetry =
            app.linkpoint.core.diagnostics.RenderPipelineTelemetry(
                backendLabel = if (glContext.isEs3) "OpenGL ES 3.0" else "OpenGL ES 2.0",
                postProcessingEnabled = glowOn,
                toneMapping = if (glowOn) "ACES" else "DIRECT",
                bloomEnabled = glowOn && renderDebugFilter.showFilamentBloom,
                bloomStrength = if (glowOn) auroraSettings.bloomStrength else 0f,
                bloomLevels = if (glowOn) 2 else 0,
                bloomHighlightClamp = 1f,
                viewFogEnabled = false,
                viewFogIblColor = false,
                dynamicResolutionEnabled = false,
                maxRenderScalePercent = 100,
                auroraSkyActive =
                renderDebugFilter.showSky && renderDebugFilter.showSkyAurora && auroraSettings.skyAuroraEnabled,
                godRaysActive =
                renderDebugFilter.showSky && renderDebugFilter.showGodRays && auroraSettings.godRaysEnabled,
                godRaysStrength = if (renderDebugFilter.showGodRays) auroraSettings.godRaysIntensity else 0f,
                refractionPassActive = false,
            ),
        )
    }

    override fun attach(sv: WorldSurfaceView) {
        attachedSurface = sv
        displayPowerMonitor.updateDisplay(sv.display)
        vsyncDirty = true
        sv.holder.addCallback(this)
        sv.onSurfaceTap = { x, y -> dispatchViewportTap(sv, x, y) }
        sv.virtualNodesProvider = { w, h -> buildVirtualAccessibilityNodes(w, h) }
        sv.virtualNodeClickHandler = { node, w, h -> handleVirtualNodeClick(node, w, h) }
        sv.setOnTouchListener(createTouchController())
    }

    override fun start() {
        if (!started && !destroyed) {
            started = true
            lastRenderedFrameNanos = 0L
            vsyncController.resetLoadState()
            vsyncDirty = true
            displayPowerMonitor.start(attachedSurface?.display)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun stop() {
        hudControls.cancelActiveHudGrab()
        started = false
        lastFrameNanos = 0L
        lastRenderedFrameNanos = 0L
        lastProjectedLabelsNanos = 0L
        if (_projectedWorldLabels.value.isNotEmpty()) {
            _projectedWorldLabels.value = emptyList()
        }
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        trimDispatcher.onStopped()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed) return
        when (glContext.attachWindowSurfaceStatus(holder.surface)) {
            GlesEglStatus.OK -> {
                ensureGlInitialized()
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
            }

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost(holder.surface)
            }

            GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> return
        }
    }

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        if (destroyed) return
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        hudPass?.setViewport(viewportWidth, viewportHeight)
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        vsyncDirty = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (destroyed) return
        surfaceFrameRateApplier.reset()
        // Keep EGLContext + shaders + VBOs + GL textures alive on the 1x1 pbuffer so
        // switching tabs (background retention) resumes instantaneously without rebuilding.
        glContext.detachWindowSurface()
    }

    private fun ensureGlInitialized() {
        if (glInitialized) return
        val texCache =
            GlesTextureCache(textureFetcher, isEs3 = glContext.isEs3, sharedPool = sharedPool).also {
                it.budgetBytes = pendingVramBudgetBytes
                it.initFallbacks()
            }
        val lib = GlesShaderLibrary(preferEs3 = glContext.isEs3).also { it.compileCore() }
        if (glContext.isEs3) {
            uniformBuffers.init()
        }
        val env = GlesEnvironmentPasses(texCache, isEs3 = glContext.isEs3).also { it.initGpuResources() }
        texCache.onBeforeDestroyTexture = { _, oldGlId, replacementGlId ->
            textureDestroyEpoch++
            env.onBeforeDestroyTexture(oldGlId, replacementGlId)
            retainedDrawCache.onBeforeDestroyTexture(oldGlId, replacementGlId, texCache.whiteTextureId)
            if (isBuildingDrawItems &&
                rebindOrClearDrawItemsTexture(
                    items = scratchDrawItems,
                    oldGlId = oldGlId,
                    replacementGlId = replacementGlId,
                    whiteTextureId = texCache.whiteTextureId,
                ) &&
                replacementGlId?.takeIf { it != 0 } == null
            ) {
                retainedDrawCache.invalidate()
            }
        }
        val hud =
            GlesHudPass(
                session = session,
                meshes = meshes,
                sculpts = sculpts,
                textures = texCache,
                isEs3 = glContext.isEs3,
                sharedPool = sharedPool,
                lodFactorProvider = { lodFactor },
                geometrySignature = { objectSignature(it, null, 0L) },
            ).also {
                it.setViewport(viewportWidth, viewportHeight)
            }
        val post = GlesPostBloomPass(isEs3 = glContext.isEs3).also { it.initGpuResources() }
        textures = texCache
        shaders = lib
        envPasses = env
        hudPass = hud
        postBloomPass = post
        sharedPool.textureStreamer.onTexturePooled = sharedTexturePooledListener
        glInitialized = true
        stats = stats.copy(engineLabel = glContext.engineLabel)
    }

    /**
     * Recover from `EGL_CONTEXT_LOST`: drop all stale GL object handles without issuing `glDelete*`
     * calls against the invalidated context, tear down and recreate the EGL context, re-attach the
     * live [Surface] if valid, and re-initialize GL resources.
     */
    private fun handleContextLost() {
        handleContextLost(attachedSurface?.holder?.surface)
    }

    private fun handleContextLost(recoverySurface: Surface?) {
        drawn.clear()
        dynamicDrawnIndex.clear()
        readyAttachmentsVersion++
        retainedDrawCache.clear()
        particleBatches.clear()
        primCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        meshCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        sculptCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        waterPrimMeshes.clear()
        hudPass = null
        postBloomPass = null
        envPasses = null
        textures = null
        uniformBuffers.resetAfterContextLoss()
        shaders = null
        glInitialized = false
        lastEnvSyncNanos = 0L
        lastStructuralVersion = -1L
        forceSync = true

        glContext.destroy()
        val surface =
            recoverySurface?.takeIf { it.isValid }
                ?: attachedSurface?.holder?.surface?.takeIf { it.isValid }
        if (surface != null) {
            if (glContext.attachWindowSurface(surface)) {
                ensureGlInitialized()
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
            }
        } else if (glContext.initialize()) {
            ensureGlInitialized()
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!started || destroyed) return
        Choreographer.getInstance().postFrameCallback(this)
        if (!glInitialized) return
        if (!glContext.hasWindowSurface) {
            if (backgroundWarmupEnabled && !batterySaverEnabled) {
                if (lastBackgroundWarmupNanos == 0L ||
                    frameTimeNanos - lastBackgroundWarmupNanos >= BACKGROUND_WARMUP_INTERVAL_NS
                ) {
                    val dt =
                        if (lastBackgroundWarmupNanos == 0L) {
                            0.05f
                        } else {
                            ((frameTimeNanos - lastBackgroundWarmupNanos) / 1e9f).coerceIn(0f, 0.25f)
                        }
                    lastBackgroundWarmupNanos = frameTimeNanos
                    lastFrameNanos = frameTimeNanos
                    when (glContext.makeCurrentOffscreenStatus()) {
                        GlesEglStatus.OK -> {
                            textures?.beginFrame(currentBudget)
                            updateSceneAndCamera(dt, frameTimeNanos)
                        }

                        GlesEglStatus.CONTEXT_LOST -> {
                            handleContextLost()
                        }

                        GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
                    }
                }
            }
            return
        }
        lastBackgroundWarmupNanos = 0L

        syncVSyncAndDisplayInfo()
        val decision = currentVSyncDecision
        if (!AdaptiveVSyncController.shouldRenderFrame(
                frameTimeNanos = frameTimeNanos,
                lastRenderedFrameNanos = lastRenderedFrameNanos,
                decision = decision,
                capturingCubemap = cubemapPoseOverride != null,
            )
        ) {
            return
        }
        lastRenderedFrameNanos = frameTimeNanos
        val dt = if (lastFrameNanos == 0L) 0.016f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNanos = frameTimeNanos
        elapsedSeconds += dt

        when (glContext.makeCurrentWindowStatus()) {
            GlesEglStatus.OK -> Unit

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost()
                return
            }

            GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> return
        }
        val tex = textures ?: return
        val workStartNs = System.nanoTime()
        tex.beginFrame(currentBudget)

        updateSceneAndCamera(dt, frameTimeNanos)
        renderFrame()
        if (glContext.swapBuffersStatus() == GlesEglStatus.CONTEXT_LOST) {
            handleContextLost()
            return
        }

        currentBudget =
            frameGovernor.recordFrameTimeNanos(
                frameDurationNanos = System.nanoTime() - workStartNs,
                targetFps = decision.targetFps,
                batterySaverEnabled = batterySaverEnabled,
            )

        frames++
        val windowNanos = frameTimeNanos - fpsClock
        if (windowNanos > 1_000_000_000L) {
            val avgFrameMs =
                if (fpsClock > 0L &&
                    frames > 0
                ) {
                    (windowNanos / (frames * 1_000_000f)).coerceAtLeast(0f)
                } else {
                    0f
                }
            stats =
                stats.copy(
                    fps = frames,
                    vramUsedMb = ((tex.textureBytesUsed + tex.mediaTextureBytesUsed) / (1024L * 1024L)).toInt(),
                    frameTimeMs = avgFrameMs,
                    engineLabel = glContext.engineLabel,
                    predictivePreloadedMips = tex.previewMipCount,
                    predictiveUpgradedMips = tex.upgradedOnGpuCount,
                    batterySaverActive =
                    batterySaverEnabled || displayPowerMonitor.telemetry.value.powerState.osPowerSaveMode,
                    maxRenderScalePercent = when {
                        pictureInPictureMode -> 65
                        batterySaverEnabled -> 72
                        else -> 100
                    },
                    vsyncStatus = decision.statusBadge,
                    targetFps = decision.targetFps.roundToInt(),
                )
            frames = 0
            fpsClock = frameTimeNanos
        }
    }

    private fun updateSceneAndCamera(
        dt: Float,
        nowNanos: Long,
    ) {
        val regionHandle = session.region.value?.handle ?: 0L
        if (regionHandle != lastRegionHandle) {
            val previousRegion = lastRegionHandle
            lastRegionHandle = regionHandle
            if (previousRegion != 0L) {
                evictInactiveCachesOnRegionChange()
            }
        }
        drainPendingTrim()
        val selfId = session.selfId
        val selfAv = selfId?.let { session.scene.findByFullId(it)?.takeIf { o -> o.isAvatar } }
        ownLocalId = selfAv?.localId
        if (selfAv != null) {
            session.scene.interpolatedWorldTransform(selfAv, nowNanos)?.first?.let { pos ->
                targetX = pos.x
                targetY = pos.y
                targetZ = pos.z
            }
        } else {
            session.agentPosition.value?.let { rp ->
                targetX = rp.x
                targetY = rp.y
                targetZ = rp.z
            }
        }
        cameraRig.applyDistanceLimits(
            minMeters = session.rlva.minCameraDistanceMeters(),
            maxMeters = session.rlva.maxCameraDistanceMeters(),
        )
        val seatTransform = selfAv?.takeIf { it.parentId != 0L }
            ?.let { session.scene.get(it.parentId) }
            ?.let { session.scene.interpolatedWorldTransform(it, nowNanos) }
        cameraRig.updateSitFrame(seatTransform?.first, seatTransform?.second)
        val avatarPos = Vec3(targetX, targetY, targetZ)
        val eyeHeight = avatarTracker.eyeOffsetZ(selfAv, session.scene, session.isSeated.value)
        lastAvatarEyeHeight = eyeHeight
        val pose = cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)
        lastCameraPose = pose
        camPos[0] = pose.eye.x
        camPos[1] = pose.eye.y
        camPos[2] = pose.eye.z
        onCameraPoseUpdated?.invoke(pose.eye, pose.center)
        onSpatialPoseUpdated?.invoke(pose.eye, pose.center, avatarPos)

        val stereoEyesForFrame = if (stereoPreviewEnabled && viewportWidth >= 2) {
            cameraRig.resolveStereoEyes(
                avatarPos,
                avatarEyeHeight = lastAvatarEyeHeight,
                headTrackingPaused = stereoHeadTrackingPaused,
            )
        } else {
            null
        }
        if (stereoEyesForFrame != null) {
            lastStereoEyes = stereoEyesForFrame
        }
        frustumCuller =
            if (stereoEyesForFrame != null) {
                val halfW = viewportWidth / 2
                val stereoAspect = halfW.toFloat() / viewportHeight.coerceAtLeast(1)
                val (leftEye, rightEye) = stereoEyesForFrame
                FrustumCuller.fromStereoEyes(
                    leftEye = leftEye.copy(fovYDegrees = fovDegrees),
                    rightEye = rightEye.copy(fovYDegrees = fovDegrees),
                    stereoAspect = stereoAspect,
                    near = CAMERA_NEAR,
                    far = drawDistanceMeters,
                )
            } else {
                FrustumCuller.fromCamera(
                    pose = pose.copy(fovYDegrees = fovDegrees),
                    aspect = aspect.coerceAtLeast(0.1f),
                    near = CAMERA_NEAR,
                    far = drawDistanceMeters,
                )
            }

        val region = session.region.value
        val waterHeight = region?.waterHeight ?: 20f
        if (nowNanos - lastEnvSyncNanos > 500_000_000L) {
            lastEnvSyncNanos = nowNanos
            latestEnvSample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
            envPasses?.updateEnvironment(latestEnvSample, waterHeight, camPos, lighting)
            System.arraycopy(lighting.lightColor, 0, baseSunLightColor, 0, 3)
        }
        evaluateWeatherForFrame(pose.eye, waterHeight, nowNanos, elapsedSeconds)
        latestAuroraFrame =
            AuroraAtmosphere.evaluate(
                sample = latestEnvSample,
                cameraPose = pose.copy(fovYDegrees = fovDegrees),
                aspectRatio = aspect,
                waterHeight = waterHeight,
                timeSeconds = elapsedSeconds,
                settings = auroraSettings,
                glowEnabled = glowOn,
            )
        if (region != null) {
            envPasses?.updateTerrain(session.heightmap, region.terrain, region.gridX, region.gridY, nowNanos)
        }

        avatarTracker.updatePoses(
            scene = session.scene,
            dt = dt,
            nowNanos = nowNanos,
            ownAvatarId = selfId,
            cameraPos = pose.eye,
            readyAttachmentIds = drawn.keys,
            readyAttachmentsVersion = readyAttachmentsVersion,
            materialVersion = materialFetcher?.completionVersion ?: 0L,
            baseColorResolver = ::resolveBaseColorNoFetch,
        )

        val structuralVer = session.scene.structuralVersion
        val motionBatch = session.scene.drainMotionDirty(SceneStore.MotionConsumer.GLES)
        if (motionBatch.overflowed) {
            forceSync = true
        }
        if (forceSync || structuralVer != lastStructuralVersion || nowNanos - lastSyncNanos > 200_000_000L) {
            lastStructuralVersion = structuralVer
            lastSyncNanos = nowNanos
            forceSync = false
            syncSceneObjects(selfAv?.localId, nowNanos)
            patchActiveMovingTransforms(nowNanos)
            updateWornHuds()
            syncLights(pose.eye)
            syncWaterPrims(waterHeight)
            textures?.pruneMediaTextures(System.currentTimeMillis())
        } else {
            if (motionBatch.localIds.isNotEmpty()) {
                patchMovedDrawnTransforms(motionBatch.localIds, nowNanos)
            }
            patchActiveMovingTransforms(nowNanos, skipIds = motionBatch.localIds)
            if (currentBudget.predictivePreloadsAllowed &&
                nowNanos - predictivePreloadCoordinator.lastScheduleNanos >= PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS
            ) {
                textures?.let { schedulePredictiveTexturePreloadAsync(it, nowNanos) }
            }
        }

        stepDynamicGeometry(dt, nowNanos)
        stepParticles(dt)
        updateProjectedWorldLabels(pose, selfAv?.localId, nowNanos)
    }

    private fun pruneProjectedLabelsImmediate() {
        val current = _projectedWorldLabels.value
        if (current.isEmpty()) return
        val allowHover = showHoverTextLabels
        val allowAvatars = showAvatarNameplateLabels && allowAvatarNameplateLabels
        val filtered = when {
            !allowHover && !allowAvatars -> emptyList()
            !allowHover -> current.filter { it.kind != ProjectedWorldLabelKind.HOVER_TEXT }
            !allowAvatars -> current.filter { it.kind != ProjectedWorldLabelKind.AVATAR_NAMEPLATE }
            else -> current
        }
        if (filtered.size != current.size) {
            _projectedWorldLabels.value = filtered
        }
    }

    private fun updateProjectedWorldLabels(pose: CameraPose, selfLocalId: Long?, nowNanos: Long) {
        val allowHover = showHoverTextLabels
        val allowAvatars = showAvatarNameplateLabels && allowAvatarNameplateLabels
        if (destroyed || cubemapPoseOverride != null || (!allowHover && !allowAvatars) || viewportWidth <= 0 || viewportHeight <= 0) {
            if (_projectedWorldLabels.value.isNotEmpty()) {
                _projectedWorldLabels.value = emptyList()
            }
            return
        }
        if (lastProjectedLabelsNanos != 0L &&
            nowNanos - lastProjectedLabelsNanos < WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        ) {
            return
        }
        lastProjectedLabelsNanos = nowNanos
        val isStereo = stereoPreviewEnabled && viewportWidth >= 2
        val activePose = if (isStereo) lastStereoEyes?.first ?: pose else pose
        val vpWidth = if (isStereo) (viewportWidth / 2).coerceAtLeast(1) else viewportWidth
        val next = WorldLabelProjector.projectLabels(
            session = session,
            pose = activePose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = drawDistanceMeters,
            selfLocalId = selfLocalId,
            width = viewportWidth,
            height = viewportHeight,
            showHoverText = allowHover,
            showAvatarNameplates = showAvatarNameplateLabels,
            allowAvatarNames = allowAvatarNameplateLabels,
            nowNanos = nowNanos,
            derenderedIds = assetBlacklist.objectAndAvatarIds,
            viewportOffsetX = 0,
            viewportWidth = vpWidth,
        )
        if (WorldLabelProjector.labelsChanged(_projectedWorldLabels.value, next)) {
            _projectedWorldLabels.value = next
        }
    }

    /**
     * Fast-path O(k) transform patch for objects that received texture-free `ObjectChange.Motion`
     * updates without bumping [SceneStore.structuralVersion]. Updates `d.tx` in place (shared with
     * cached [GlesDrawItem.modelMatrix]) and invalidates [retainedDrawCache] only when a moved
     * object has transparent faces (depth-sort order) or changes mesh LOD.
     */
    private fun patchMovedDrawnTransforms(movedIds: LongArray, nowNanos: Long, skipIds: LongArray? = null) {
        var invalidateDrawCache = false
        val effectiveLodFactor = (lodFactor * currentBudget.lodScaleMultiplier).coerceAtLeast(0.25f)
        for (i in movedIds.indices) {
            val localId = movedIds[i]
            if (skipIds != null && skipIds.isNotEmpty() && localId in skipIds) continue
            val d = drawn[localId] ?: continue
            val o = session.scene.get(localId) ?: continue
            val ownerAv = d.ownerAvatarLocalId?.let { session.scene.get(it) }
            val attachRoot = if (ownerAv != null) session.scene.attachmentRoot(o) else null
            val wt = if (ownerAv != null && attachRoot != null) {
                session.scene.interpolatedWorldTransform(ownerAv, nowNanos)
            } else {
                session.scene.interpolatedWorldTransform(o, nowNanos)
            } ?: continue
            updateObjectTransform(d, o, wt.first, wt.second, ownerAv, attachRoot)
            if (d.hasTransparentFace) {
                invalidateDrawCache = true
            }
            if (o.sculpt?.kind == SculptKind.MESH && d.meshLod != null) {
                val dx = wt.first.x - camPos[0]
                val dy = wt.first.y - camPos[1]
                val dz = wt.first.z - camPos[2]
                val dist = sqrt(dx * dx + dy * dy + dz * dz)
                val rawRad = maxOf(abs(o.scale.x), abs(o.scale.y), abs(o.scale.z), 0.5f)
                val rad = if (ownerAv != null) maxOf(rawRad, AVATAR_ATTACHMENT_MIN_RADIUS) else rawRad
                val desiredLod = MeshLod.selectLodName(dist, rad, effectiveLodFactor, currentLod = d.meshLod)
                if (desiredLod != d.meshLod) {
                    forceSync = true
                    invalidateDrawCache = true
                }
            }
        }
        if (invalidateDrawCache) retainedDrawCache.invalidate()
    }

    private fun patchActiveMovingTransforms(nowNanos: Long, skipIds: LongArray? = null) {
        val activeIds = session.scene.activeMovingLocalIds(nowNanos)
        if (activeIds.isNotEmpty()) {
            patchMovedDrawnTransforms(activeIds, nowNanos, skipIds = skipIds)
        }
    }

    internal fun evaluateWeatherForFrame(
        cameraEye: Vec3,
        waterHeight: Float,
        nowNanos: Long,
        timeSeconds: Float,
    ): WeatherFrame {
        val wSettings = weatherSettings
        val weatherActiveSetting = wSettings.precipitationKind != PrecipitationKind.NONE && wSettings.intensity > 0.01f
        if (weatherActiveSetting && wSettings.shelterCullingEnabled &&
            nowNanos - lastWeatherShelterCheckNs > WEATHER_SHELTER_CHECK_INTERVAL_NS
        ) {
            lastWeatherShelterCheckNs = nowNanos
            val nearbyForShelter = ArrayList<SimObject>(64)
            session.scene.queryVisibleWorldObjects(
                camX = cameraEye.x,
                camY = cameraEye.y,
                camZ = cameraEye.z,
                maxDistanceMeters = 36f,
                culler = null,
                outObjects = nearbyForShelter,
            )
            cachedWeatherSheltered = WeatherEngine.isCameraSheltered(cameraEye, nearbyForShelter, waterHeight)
        } else if (!weatherActiveSetting || !wSettings.shelterCullingEnabled) {
            cachedWeatherSheltered = false
        }
        val weatherFrame =
            WeatherEngine.evaluate(
                settings = wSettings,
                cameraEye = cameraEye,
                waterHeight = waterHeight,
                timeSeconds = timeSeconds,
                overheadRoofDetected = cachedWeatherSheltered,
            )
        latestWeatherFrame = weatherFrame
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        val allowWeatherEffects = effectiveFilter.showSky && !cinematicLook.studioBackdrop.overridesWorldSky
        val lightningFlash = if (allowWeatherEffects) weatherFrame.lightningFlashIntensity else 0f
        modulateSunLightForLightning(baseSunLightColor, lightningFlash, modulatedSunLightColor)
        lighting.lightColor = modulatedSunLightColor
        return weatherFrame
    }

    private fun syncSceneObjects(
        selfLocalId: Long?,
        nowNanos: Long,
    ) {
        val budget = currentBudget
        val filter = resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, selfLocalId)
        val isMouselook = cameraRig.mode == CameraMode.MOUSELOOK
        val drawDist = drawDistanceMeters
        val culler = frustumCuller
        val sceneVersion = session.scene.structuralVersion
        val camVec = Vec3(camPos[0], camPos[1], camPos[2])
        val cullingPose = if (stereoPreviewEnabled && viewportWidth >= 2) {
            lastStereoEyes?.first ?: lastCameraPose
        } else {
            lastCameraPose
        }
        val camForward = BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)
        val keep = HashSet<Long>()
        val blacklist = assetBlacklist
        val blVer = blacklistVersion.get()
        val derenderedIds = blacklist.objectAndAvatarIds
        val selfUuid = session.selfId
        val culling =
            bgPrepWorker.consumeIfFresh(
                sceneVersion = sceneVersion,
                camPos = camVec,
                drawDistanceMeters = drawDist,
                isMouselook = isMouselook,
                filter = filter,
                selfLocalId = selfLocalId,
                blacklistVersion = blVer,
                camForward = camForward,
            ) ?: SharedSceneCuller.collectCandidates(
                scene = session.scene,
                camX = camPos[0],
                camY = camPos[1],
                camZ = camPos[2],
                drawDistanceMeters = drawDist,
                culler = culler,
                filter = filter,
                selfLocalId = selfLocalId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = waterHiddenLocalIds,
                isJellyDolled = avatarTracker::isJellyDolled,
                derenderedIds = derenderedIds,
                selfAvatarId = selfUuid,
            )
        val jellySnapshot = HashSet<Long>()
        for (av in session.scene.avatars()) {
            if (avatarTracker.isJellyDolled(av.localId)) jellySnapshot += av.localId
        }
        bgPrepWorker.schedule(
            scene = session.scene,
            camPos = camVec,
            drawDistanceMeters = drawDist,
            culler = culler,
            filter = filter,
            selfLocalId = selfLocalId,
            isMouselook = isMouselook,
            waterHiddenLocalIds = waterHiddenLocalIds,
            isJellyDolledSnapshot = jellySnapshot,
            derenderedIds = derenderedIds,
            selfAvatarId = selfUuid,
            blacklistVersion = blVer,
            camForward = camForward,
        )
        val candidates = culling.candidates
        val avatarsCount = culling.avatarsCount
        val attachmentsCount = culling.attachmentsCount
        val culled = culling.culledCount
        var meshesPending = 0
        var meshesFailed = 0
        var drawSetMutated = false

        var created = 0
        var gpuSkinnedCount = 0
        val maxBonesSupported = shaders?.maxBonesForRiggedMesh() ?: GlesShaderCatalog.MAX_GPU_BONES_ES2
        val canGpuSkin = gpuSkinningEnabled && glContext.supportsHardwareSkinning
        val effectiveLodFactor = (lodFactor * budget.lodScaleMultiplier).coerceAtLeast(0.25f)

        for (c in candidates) {
            if (keep.size >= maxDrawnObjects) break
            val o = c.obj
            val attachRoot = c.attachRoot
            val ownerAv = c.ownerAvatar
            val dist = sqrt(c.distSq)
            val rawRad = maxOf(abs(o.scale.x), abs(o.scale.y), abs(o.scale.z), 0.5f)
            val rad = if (ownerAv != null) maxOf(rawRad, AVATAR_ATTACHMENT_MIN_RADIUS) else rawRad
            val lod =
                if (o.sculpt?.kind ==
                    SculptKind.MESH
                ) {
                    MeshLod.selectLodName(dist, rad, effectiveLodFactor, currentLod = drawn[o.localId]?.meshLod)
                } else {
                    null
                }
            val sig = objectSignature(o, lod, ownerAv?.localId ?: 0L)

            var d = drawn[o.localId]
            if (d != null && d.signature != sig) {
                d.destroy()
                drawn.remove(o.localId)
                dynamicDrawnIndex.remove(o.localId)
                readyAttachmentsVersion++
                d = null
                drawSetMutated = true
            }

            if (d == null) {
                if (created >= budget.maxCreatePerSync) {
                    keep += o.localId
                    forceSync = true
                    continue
                }
                d = buildDrawnObject(o, sig, lod, ownerAv, attachRoot, selfLocalId, canGpuSkin, maxBonesSupported)
                if (d == null) {
                    val s = o.sculpt
                    if (s?.kind == SculptKind.MESH) {
                        if (meshes.failure(s.assetId) != null) meshesFailed++ else meshesPending++
                    }
                    continue
                }
                drawn[o.localId] = d
                dynamicDrawnIndex.register(o, d)
                readyAttachmentsVersion++
                created++
                drawSetMutated = true
            }

            keep += o.localId
            if (d.isGpuSkinned) gpuSkinnedCount++
            updateObjectTransform(d, o, c.pos, c.rot, ownerAv, attachRoot)
        }

        val toRemove = drawn.keys.filter { it !in keep }
        for (id in toRemove) {
            drawn.remove(id)?.destroy()
            dynamicDrawnIndex.remove(id)
            readyAttachmentsVersion++
            drawSetMutated = true
        }
        if (drawSetMutated) retainedDrawCache.invalidate()

        // Keep alt_inverse_bind_matrix joint overrides and progressive BoM classic-slot hiding in sync.
        val avatarSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        val animeshSkins = HashMap<Long, LlMesh.MeshSkin>()
        for ((localId, d) in drawn.entries) {
            val skin = d.riggedDecoded?.skin ?: continue
            if (d.isRiggedAttachment && d.ownerAvatarLocalId != null) {
                avatarSkins.getOrPut(d.ownerAvatarLocalId) { ArrayList() }.add(skin)
            } else if (d.isAnimesh) {
                animeshSkins[localId] = skin
            }
        }
        avatarTracker.updateJointOverrides(avatarSkins, animeshSkins)
        if (drawSetMutated) {
            if (
                avatarTracker.refreshHiddenClassicSlots(
                    session.scene,
                    drawn.keys,
                    readyAttachmentsVersion = readyAttachmentsVersion,
                    materialVersion = materialFetcher?.completionVersion ?: 0L,
                    baseColorResolver = ::resolveBaseColorNoFetch,
                ).isNotEmpty()
            ) {
                retainedDrawCache.invalidate()
            }
        }

        if (budget.predictivePreloadsAllowed) {
            textures?.let { runPredictiveTexturePreload(it, nowNanos) }
        }
        reclaimRetiredGeometry()

        if (drawSetMutated || nowNanos - lastA11ySyncNanos >= 1_000_000_000L) {
            lastA11ySyncNanos = nowNanos
            var a11yFp = (displayedHudId?.hashCode() ?: 0) * 31 + wornHuds.size
            for ((localId, d) in drawn.entries) {
                if (localId == selfLocalId || d.isBodyAttachment) continue
                val o = session.scene.get(localId) ?: continue
                val interactive =
                    o.isAvatar ||
                        (o.updateFlags and 0x00000084L) != 0L ||
                        !o.text.isNullOrBlank() ||
                        session.objectPropertiesFor(o.localId, o.fullId)?.name?.isNotBlank() == true
                if (!interactive) continue
                a11yFp = a11yFp * 31 + localId.hashCode()
                a11yFp = a11yFp * 31 + (d.worldCenterPos.x * 10f).toInt()
                a11yFp = a11yFp * 31 + (d.worldCenterPos.y * 10f).toInt()
                a11yFp = a11yFp * 31 + (d.worldCenterPos.z * 10f).toInt()
            }
            if (drawSetMutated || a11yFp != lastA11ySyncFingerprint) {
                lastA11ySyncFingerprint = a11yFp
                attachedSurface?.invalidateVirtualNodes()
            }
        }

        stats =
            stats.copy(
                objectsInRegion = session.scene.size,
                drawn = drawn.size,
                meshesPending = meshesPending,
                meshesFailed = meshesFailed,
                avatars = avatarsCount,
                attachments = attachmentsCount,
                culled = culled,
                jellyDolls = avatarTracker.jellyDollCount(),
                gpuSkinned = gpuSkinnedCount,
                lights = activeLights.size,
                waterPrims = waterPrimMeshes.size,
                engineLabel = glContext.engineLabel,
            )
    }

    private fun resolveBaseColorNoFetch(o: SimObject, faceIndex: Int): UUID? {
        val matOverride = session.scene.overridesFor(o.localId)?.get(faceIndex)
        matOverride?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)?.let { return it }
        val matId = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID } ?: return null
        return materialFetcher?.peek(matId)?.textures?.get(TextureSlot.BASE_COLOR)
    }

    private fun buildDrawnObject(
        o: SimObject,
        sig: Int,
        lod: String?,
        ownerAv: SimObject?,
        attachRoot: SimObject?,
        selfLocalId: Long?,
        canGpuSkin: Boolean,
        maxBonesSupported: Int,
    ): GlesDrawnObject? {
        val isEs3 = glContext.isEs3
        val attName = attachRoot?.let { AttachmentPoint.of(it.attachmentPoint)?.name }
        val isSelfAtt = attachRoot != null && ownerAv?.localId == selfLocalId

        if (o.isAvatar) {
            val pose = avatarTracker.poseFor(o.localId) ?: AvatarRig.computePose(o.scale.z)
            val skin = AvatarBodyMesh.SKIN
            val poseRev = avatarTracker.stateFor(o.localId)?.poseRevision ?: -1L
            if (canGpuSkin) {
                val compacted =
                    AvatarBodyMesh.FACES.map {
                        MeshSkinner.compactFaceJoints(it, skin.jointNames.size, maxBonesSupported)
                    }
                if (compacted.all { it != null }) {
                    val compactedFaces = compacted.map { it!! }
                    val maxCompactedIdx =
                        ((compactedFaces.maxOfOrNull { it.activeJointIndices.size } ?: 1) - 1)
                            .coerceAtLeast(
                                0,
                            )
                    val bufs =
                        uploadRiggedShared(
                            assetId = AVATAR_BODY_MESH_ASSET_ID,
                            lod = "avatar_body",
                            faces = compactedFaces.map { it.face },
                            maxBoneIndex = maxCompactedIdx,
                            maxBonesLimit = maxBonesSupported,
                            isEs3 = isEs3,
                        )
                    if (bufs.isNotEmpty()) {
                        val activeJoints =
                            bufs.map { b ->
                                compactedFaces
                                    .firstOrNull { it.face.faceIndex == b.faceIndex }
                                    ?.activeJointIndices
                            }
                        val boneCounts = IntArray(bufs.size) { idx -> activeJoints[idx]?.size ?: 0 }
                        return GlesDrawnObject(
                            localId = o.localId,
                            signature = sig,
                            faces = bufs,
                            apps = bufs.map { o.textures?.face(it.faceIndex) },
                            ownsFaces = true,
                            ownerAvatarLocalId = o.localId,
                            isGpuSkinned = bufs.any { it.isRigged },
                            boneCount = boneCounts.maxOrNull() ?: 0,
                            faceActiveJoints = activeJoints,
                            faceBoneCounts = boneCounts,
                            isSelfAvatar = o.localId == selfLocalId,
                            geometryKind = "AvatarBody",
                            localHalfExtents = Vec3(0.35f, 0.35f, (o.scale.z * 0.5f).coerceIn(0.4f, 2.2f)),
                        ).also { drawnObj ->
                            updateRiggedPose(drawnObj, skin, pose, AvatarBodyMesh.FACES)
                            drawnObj.appliedPoseRevision = poseRev
                        }
                    }
                }
            }
            val bufs =
                AvatarBodyMesh.skinFor(pose).mapNotNull {
                    GlesGeometryBuilder.uploadStatic(it, dynamicUsage = true, isEs3 = isEs3)
                }
            if (bufs.isEmpty()) return null
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { o.textures?.face(it.faceIndex) },
                ownsFaces = true,
                ownerAvatarLocalId = o.localId,
                isSelfAvatar = o.localId == selfLocalId,
                geometryKind = "AvatarBody",
                localHalfExtents = Vec3(0.35f, 0.35f, (o.scale.z * 0.5f).coerceIn(0.4f, 2.2f)),
            ).also { it.appliedPoseRevision = poseRev }
        }

        val s = o.sculpt
        if (s != null && s.kind == SculptKind.MESH) {
            val chosenLod = lod ?: "high_lod"
            val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
            // Pure static world meshes (non-attachment, non-Animesh) can upload straight from
            // local/shared pool without touching MeshFetcher or disk cache.
            if (ownerAv == null && !o.isAnimesh) {
                val bufs =
                    uploadCachedMesh(s.assetId, chosenLod, mask, isEs3) {
                        meshes.request(s.assetId, preferredLod = chosenLod, highPriority = false)
                        meshes.peekNonBlocking(s.assetId, chosenLod)?.faces?.let { raw ->
                            if (mask != 0) raw.map { Geometry.mirrorFace(it, mask) } else raw
                        }
                    } ?: return null
                if (bufs.isEmpty()) return null
                return GlesDrawnObject(
                    localId = o.localId,
                    signature = sig,
                    faces = bufs,
                    apps = bufs.map { o.textures?.face(it.faceIndex) },
                    ownsFaces = false,
                    ownerAvatarLocalId = null,
                    isBodyAttachment = attachRoot != null,
                    isSelfAttachment = isSelfAtt,
                    attachmentPointName = attName,
                    meshAssetId = s.assetId.toString(),
                    meshLod = chosenLod,
                    geometryKind = "LLMesh",
                )
            }
            val highPrio = auroraSettings.progressiveAvatarStreaming && ownerAv != null
            meshes.request(s.assetId, preferredLod = chosenLod, highPriority = highPrio)
            val decoded = meshes.peekNonBlocking(s.assetId, chosenLod) ?: return null
            val skin = decoded.skin
            if (skin != null && decoded.faces.any { it.isRigged }) {
                val boneCount = skin.jointNames.size
                val allFacesRigged = decoded.faces.isNotEmpty() && decoded.faces.all { it.isRigged }
                val useDirectGpu = canGpuSkin && allFacesRigged && boneCount in 1..maxBonesSupported
                val initialPose =
                    if (ownerAv != null) {
                        avatarTracker.poseFor(ownerAv.localId) ?: AvatarRig.computePose(ownerAv.scale.z)
                    } else {
                        avatarTracker.animeshPoseFor(o.localId) ?: AvatarRig.computePose(o.scale.z.coerceIn(0.5f, 3f))
                    }
                val initialPoseRev =
                    if (ownerAv != null) {
                        avatarTracker.stateFor(ownerAv.localId)?.poseRevision ?: -1L
                    } else {
                        avatarTracker.animeshPoseRevision(o.localId)
                    }

                val bufs: List<GlesMeshBuffer>
                var faceActiveJoints: List<IntArray?>? = null
                var faceBoneCounts: IntArray? = null
                var effectiveBoneCount = 0

                if (useDirectGpu) {
                    bufs =
                        uploadRiggedShared(s.assetId, chosenLod, decoded.faces, boneCount - 1, maxBonesSupported, isEs3)
                    effectiveBoneCount = boneCount
                } else if (canGpuSkin && boneCount > 0) {
                    val compacted =
                        decoded.faces.map { face ->
                            if (face.isRigged) {
                                MeshSkinner.compactFaceJoints(
                                    face,
                                    boneCount,
                                    maxBonesSupported,
                                )
                            } else {
                                null
                            }
                        }
                    if (allFacesRigged && compacted.all { it != null }) {
                        val compactedFaces = compacted.map { it!! }
                        val maxCompactedIdx =
                            ((compactedFaces.maxOfOrNull { it.activeJointIndices.size } ?: 1) - 1)
                                .coerceAtLeast(
                                    0,
                                )
                        bufs =
                            uploadRiggedShared(
                                assetId = s.assetId,
                                lod = chosenLod,
                                faces = compactedFaces.map { it.face },
                                maxBoneIndex = maxCompactedIdx,
                                maxBonesLimit = maxBonesSupported,
                                isEs3 = isEs3,
                            )
                        val activeList =
                            bufs.map { b ->
                                compactedFaces
                                    .firstOrNull { it.face.faceIndex == b.faceIndex }
                                    ?.activeJointIndices
                            }
                        faceActiveJoints = activeList
                        faceBoneCounts = IntArray(bufs.size) { idx -> activeList[idx]?.size ?: 0 }
                        effectiveBoneCount = faceBoneCounts.maxOrNull() ?: 0
                    } else if (compacted.any { it != null }) {
                        val pal = MeshSkinner.palette(skin, initialPose)
                        val builtBufs = ArrayList<GlesMeshBuffer>(decoded.faces.size)
                        val activeList = ArrayList<IntArray?>(decoded.faces.size)
                        for (idx in decoded.faces.indices) {
                            val comp = compacted[idx]
                            val uploaded =
                                if (comp != null) {
                                    GlesGeometryBuilder.uploadRigged(
                                        comp.face,
                                        (comp.activeJointIndices.size - 1).coerceAtLeast(0),
                                        isEs3 = isEs3,
                                    )
                                } else {
                                    GlesGeometryBuilder.uploadStatic(
                                        MeshSkinner.skinFace(decoded.faces[idx], skin, initialPose, pal),
                                        dynamicUsage = true,
                                        isEs3 = isEs3,
                                    )
                                }
                            if (uploaded != null) {
                                builtBufs += uploaded
                                activeList += comp?.activeJointIndices
                            }
                        }
                        bufs = builtBufs
                        faceActiveJoints = activeList
                        faceBoneCounts = IntArray(builtBufs.size) { idx -> activeList[idx]?.size ?: 0 }
                        effectiveBoneCount = faceBoneCounts.maxOrNull() ?: 0
                    } else {
                        val pal = MeshSkinner.palette(skin, initialPose)
                        bufs =
                            decoded.faces.mapNotNull { face ->
                                GlesGeometryBuilder.uploadStatic(
                                    MeshSkinner.skinFace(face, skin, initialPose, pal),
                                    dynamicUsage = true,
                                    isEs3 = isEs3,
                                )
                            }
                    }
                } else {
                    val pal = MeshSkinner.palette(skin, initialPose)
                    bufs =
                        decoded.faces.mapNotNull { face ->
                            GlesGeometryBuilder.uploadStatic(
                                MeshSkinner.skinFace(face, skin, initialPose, pal),
                                dynamicUsage = true,
                                isEs3 = isEs3,
                            )
                        }
                }
                if (bufs.isEmpty()) return null
                val hasGpuSkinnedFace = bufs.any { it.isRigged }
                return GlesDrawnObject(
                    localId = o.localId,
                    signature = sig,
                    faces = bufs,
                    apps = bufs.map { o.textures?.face(it.faceIndex) },
                    ownsFaces = true,
                    isRiggedAttachment = ownerAv != null,
                    isAnimesh = o.isAnimesh && ownerAv == null,
                    ownerAvatarLocalId = ownerAv?.localId,
                    riggedDecoded = decoded,
                    isGpuSkinned = hasGpuSkinnedFace,
                    boneCount = if (hasGpuSkinnedFace) effectiveBoneCount else 0,
                    faceActiveJoints = faceActiveJoints,
                    faceBoneCounts = faceBoneCounts,
                    isBodyAttachment = attachRoot != null,
                    isSelfAttachment = isSelfAtt,
                    attachmentPointName = attName,
                    meshAssetId = s.assetId.toString(),
                    meshLod = chosenLod,
                    geometryKind = "LLMesh",
                ).also { drawnObj ->
                    if (hasGpuSkinnedFace) {
                        updateRiggedPose(drawnObj, skin, initialPose, decoded.faces)
                    }
                    drawnObj.appliedPoseRevision = initialPoseRev
                }
            }
            val bufs =
                uploadCachedMesh(s.assetId, chosenLod, mask, isEs3) {
                    if (mask != 0) decoded.faces.map { Geometry.mirrorFace(it, mask) } else decoded.faces
                } ?: return null
            if (bufs.isEmpty()) return null
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { o.textures?.face(it.faceIndex) },
                ownsFaces = false,
                ownerAvatarLocalId = ownerAv?.localId,
                isBodyAttachment = attachRoot != null,
                isSelfAttachment = isSelfAtt,
                attachmentPointName = attName,
                meshAssetId = s.assetId.toString(),
                meshLod = chosenLod,
                geometryKind = "LLMesh",
            )
        }

        if (s != null && s.kind == SculptKind.SCULPT) {
            val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
            val key = "${s.assetId}:${s.type}:$mask"
            val bufs =
                sculptCache[key] ?: uploadFromSharedOrBuild(SharedGeometryKey.Sculpt(s.assetId, s.type, mask), isEs3) {
                    if (!sculpts.request(s.assetId)) return@uploadFromSharedOrBuild null
                    val img = sculpts.peek(s.assetId) ?: return@uploadFromSharedOrBuild null
                    val built = Sculpt.build(img, s.type)
                    listOf(if (mask != 0) Geometry.mirrorFace(built, mask) else built)
                }?.also { sculptCache[key] = it } ?: return null
            if (bufs.isEmpty()) return null
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { o.textures?.face(it.faceIndex) },
                ownsFaces = false,
                ownerAvatarLocalId = ownerAv?.localId,
                isBodyAttachment = attachRoot != null,
                isSelfAttachment = isSelfAtt,
                attachmentPointName = attName,
                meshAssetId = s.assetId.toString(),
                geometryKind = "Sculpt",
            )
        }

        if (o.pcode != PCode.PRIM) return null
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        if (o.flexible != null) {
            val flexKey = SharedGeometryKey.Prim(o.params, mask)
            val baseFaces =
                sharedPool.getOrPutFaces(flexKey) {
                    PrimVolume.build(o.params).faces.map { if (mask != 0) Geometry.mirrorFace(it, mask) else it }
                } ?: return null
            val bufs =
                baseFaces.mapNotNull {
                    GlesGeometryBuilder.uploadStatic(
                        it,
                        dynamicUsage = true,
                        isEs3 = isEs3,
                        scratchPool = sharedPool.geometryScratchPool,
                    )
                }
            sharedPool.consumeGeometryAfterGpuUpload(flexKey, keepCpuFacesForSkinning = false)
            if (bufs.isEmpty()) return null
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { o.textures?.face(it.faceIndex) },
                ownsFaces = true,
                baseFlexMesh = baseFaces,
                ownerAvatarLocalId = ownerAv?.localId,
                isBodyAttachment = attachRoot != null,
                isSelfAttachment = isSelfAtt,
                attachmentPointName = attName,
                geometryKind = "Prim",
            )
        }

        val cacheKey = PrimCacheKey(o.params, mask)
        val bufs =
            primCache[cacheKey] ?: uploadFromSharedOrBuild(SharedGeometryKey.Prim(o.params, mask), isEs3) {
                PrimVolume.build(o.params).faces.map { if (mask != 0) Geometry.mirrorFace(it, mask) else it }
            }?.also { primCache[cacheKey] = it } ?: return null
        if (bufs.isEmpty()) return null
        return GlesDrawnObject(
            localId = o.localId,
            signature = sig,
            faces = bufs,
            apps = bufs.map { o.textures?.face(it.faceIndex) },
            ownsFaces = false,
            ownerAvatarLocalId = ownerAv?.localId,
            isBodyAttachment = attachRoot != null,
            isSelfAttachment = isSelfAtt,
            attachmentPointName = attName,
            geometryKind = "Prim",
        )
    }

    private fun uploadFromSharedOrBuild(
        sharedKey: SharedGeometryKey,
        isEs3: Boolean,
        cpuFacesProvider: () -> List<MeshFace>?,
    ): List<GlesMeshBuffer>? {
        val entry = sharedPool.getGeometry(sharedKey)
        if (entry != null) {
            val existingPacked = entry.currentGlesPacked()
            if (existingPacked != null &&
                existingPacked.all { it.vertexCount <= 65535 || it.useUintIndices == isEs3 }
            ) {
                sharedPool.recordPackedHit()
                val uploaded =
                    existingPacked.mapNotNull {
                        GlesGeometryBuilder.uploadPacked(
                            it,
                            dynamicUsage = false,
                            isEs3 = isEs3,
                        )
                    }
                sharedPool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                return uploaded
            }
            if (sharedPool.isBackendSwapPinned) {
                val packed = entry.faces.mapNotNull { GlesGeometryBuilder.packStatic(it, isEs3 = isEs3) }
                sharedPool.attachGlesPacked(sharedKey, entry.faces, packed)
                return packed.mapNotNull { GlesGeometryBuilder.uploadPacked(it, dynamicUsage = false, isEs3 = isEs3) }
            }
            val uploaded =
                entry.faces.mapNotNull {
                    GlesGeometryBuilder.uploadStatic(
                        it,
                        dynamicUsage = false,
                        isEs3 = isEs3,
                        scratchPool = sharedPool.geometryScratchPool,
                    )
                }
            sharedPool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
            return uploaded
        }
        val faces = cpuFacesProvider() ?: return null
        if (sharedPool.isBackendSwapPinned) {
            val packed = faces.mapNotNull { GlesGeometryBuilder.packStatic(it, isEs3 = isEs3) }
            sharedPool.putGeometry(sharedKey, faces, glesPacked = packed)
            return packed.mapNotNull { GlesGeometryBuilder.uploadPacked(it, dynamicUsage = false, isEs3 = isEs3) }
        }
        return faces.mapNotNull {
            GlesGeometryBuilder.uploadStatic(
                it,
                dynamicUsage = false,
                isEs3 = isEs3,
                scratchPool = sharedPool.geometryScratchPool,
            )
        }
    }

    private fun uploadCachedMesh(
        assetId: UUID,
        lod: String,
        mask: Int,
        isEs3: Boolean,
        cpuFacesProvider: () -> List<MeshFace>?,
    ): List<GlesMeshBuffer>? {
        val key = MeshCacheKey(assetId, lod, mask)
        meshCache[key]?.let { return it }
        val uploaded =
            uploadFromSharedOrBuild(SharedGeometryKey.Mesh(assetId, lod, mask), isEs3, cpuFacesProvider)
                ?: return null
        meshCache[key] = uploaded
        return uploaded
    }

    private fun uploadRiggedShared(
        assetId: UUID,
        lod: String,
        faces: List<MeshFace>,
        maxBoneIndex: Int,
        maxBonesLimit: Int,
        isEs3: Boolean,
    ): List<GlesMeshBuffer> {
        val key = SharedGeometryKey.RiggedMesh(assetId, lod, maxBoneIndex, maxBonesLimit)
        val entry = sharedPool.getGeometry(key)
        val existingPacked = entry?.currentGlesPacked()
        if (existingPacked != null && existingPacked.all { it.vertexCount <= 65535 || it.useUintIndices == isEs3 }) {
            sharedPool.recordPackedHit()
            val uploaded =
                existingPacked.mapNotNull {
                    GlesGeometryBuilder.uploadPacked(
                        it,
                        dynamicUsage = false,
                        isEs3 = isEs3,
                    )
                }
            sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
            return uploaded
        }
        if (sharedPool.isBackendSwapPinned) {
            val packed = faces.mapNotNull { GlesGeometryBuilder.packRigged(it, maxBoneIndex, isEs3 = isEs3) }
            sharedPool.attachGlesPacked(key, faces, packed)
            return packed.mapNotNull { GlesGeometryBuilder.uploadPacked(it, dynamicUsage = false, isEs3 = isEs3) }
        }
        val uploaded =
            faces.mapNotNull {
                GlesGeometryBuilder.uploadRigged(
                    it,
                    maxBoneIndex,
                    isEs3 = isEs3,
                    scratchPool = sharedPool.geometryScratchPool,
                )
            }
        sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
        return uploaded
    }

    private fun updateRiggedPose(
        d: GlesDrawnObject,
        skin: LlMesh.MeshSkin,
        pose: AvatarPose,
        rawFaces: List<MeshFace>,
    ): Boolean = updateGlesRiggedPoseInPlace(
        d = d,
        skin = skin,
        pose = pose,
        rawFaces = rawFaces,
        flattenBonePalette = avatarTracker::flattenBonePalette,
        updateStaticVertices = { buf, face ->
            GlesGeometryBuilder.updateStaticVertices(
                buf,
                face,
                scratchPool = sharedPool.geometryScratchPool,
            )
        },
    )

    private fun updateObjectTransform(
        d: GlesDrawnObject,
        o: SimObject,
        pos: Vec3,
        rot: Quat,
        ownerAv: SimObject?,
        attachRoot: SimObject?,
    ) {
        val (px, py, pz, q, sx, sy, sz) =
            when {
                o.isAvatar -> {
                    TransformTuple(pos.x, pos.y, pos.z, rot, 1f, 1f, 1f)
                }

                ownerAv != null && attachRoot != null -> {
                    val res =
                        avatarTracker.attachmentWorldTransform(
                            ownerAv,
                            pos,
                            rot,
                            attachRoot,
                            o,
                            session.scene,
                            d.isRiggedAttachment,
                        )
                    if (res != null) {
                        TransformTuple(
                            res.first.x,
                            res.first.y,
                            res.first.z,
                            res.second,
                            res.third.x,
                            res.third.y,
                            res.third.z,
                        )
                    } else {
                        TransformTuple(pos.x, pos.y, pos.z, rot, abs(o.scale.x), abs(o.scale.y), abs(o.scale.z))
                    }
                }

                d.isAnimesh -> {
                    TransformTuple(pos.x, pos.y, pos.z, rot, 1f, 1f, 1f)
                }

                else -> {
                    TransformTuple(pos.x, pos.y, pos.z, rot, abs(o.scale.x), abs(o.scale.y), abs(o.scale.z))
                }
            }
        d.worldCenterPos = Vec3(px, py, pz)
        d.worldCenterRot = q
        d.appliedScale = Vec3(sx, sy, sz)
        d.worldHalfExtents =
            Vec3(
                maxOf(0.04f, abs(sx) * d.localHalfExtents.x),
                maxOf(0.04f, abs(sy) * d.localHalfExtents.y),
                maxOf(0.04f, abs(sz) * d.localHalfExtents.z),
            )
        Geometry.transform(px, py, pz, q.x, q.y, q.z, q.w, sx, sy, sz, out = d.tx)
    }

    private data class TransformTuple(
        val px: Float,
        val py: Float,
        val pz: Float,
        val rot: Quat,
        val sx: Float,
        val sy: Float,
        val sz: Float,
    )

    private fun stepDynamicGeometry(dt: Float, nowNanos: Long) {
        val drawCacheInvalidated =
            GlesDynamicGeometryStepper.step(
                drawn = drawn,
                animatedDrawnIds = animatedDrawnIds,
                flexDrawnIds = flexDrawnIds,
                scene = session.scene,
                avatarTracker = avatarTracker,
                dt = dt,
                nowNanos = nowNanos,
                elapsedSeconds = elapsedSeconds,
                updateObjectTransform = ::updateObjectTransform,
                updateRiggedPose = ::updateRiggedPose,
                updateStaticVertices = { buf, face ->
                    GlesGeometryBuilder.updateStaticVertices(
                        buf,
                        face,
                        scratchPool = sharedPool.geometryScratchPool,
                    )
                },
            )
        if (drawCacheInvalidated) retainedDrawCache.invalidate()
    }

    /**
     * Pure-Kotlin dynamic-geometry stepper backing [stepDynamicGeometry]: iterates only tracked
     * [animatedDrawnIds] and [flexDrawnIds] instead of scanning every entry in [drawn], and
     * returns `true` only when [RetainedGlesDrawCache] must be invalidated (JellyDoll state
     * transition or newly allocated/resized bone scratch arrays).
     */
    internal object GlesDynamicGeometryStepper {
        fun step(
            drawn: Map<Long, GlesDrawnObject>,
            animatedDrawnIds: Set<Long>,
            flexDrawnIds: Set<Long>,
            scene: SceneStore,
            avatarTracker: SharedAvatarPoseCoordinator,
            dt: Float,
            nowNanos: Long,
            elapsedSeconds: Float,
            updateObjectTransform: (GlesDrawnObject, SimObject, Vec3, Quat, SimObject?, SimObject?) -> Unit,
            updateRiggedPose: (GlesDrawnObject, LlMesh.MeshSkin, AvatarPose, List<MeshFace>) -> Boolean,
            updateStaticVertices: (GlesMeshBuffer, MeshFace) -> Unit,
        ): Boolean {
            var drawCacheInvalidated = false

            fun reskinRiggedIfNeeded(
                d: GlesDrawnObject,
                ownerLocalId: Long,
                isAnimesh: Boolean,
            ) {
                val decoded = d.riggedDecoded ?: return
                val skin = decoded.skin ?: return
                val pose: AvatarPose
                val poseRevision: Long
                if (isAnimesh) {
                    val st = avatarTracker.animeshStateFor(ownerLocalId) ?: return
                    pose = st.pose
                    poseRevision = st.poseRevision
                } else {
                    val st = avatarTracker.stateFor(ownerLocalId) ?: return
                    if (st.jellyDolled) return
                    pose = st.pose
                    poseRevision = st.poseRevision
                }
                if (d.appliedPoseRevision != poseRevision) {
                    if (updateRiggedPose(d, skin, pose, decoded.faces)) {
                        drawCacheInvalidated = true
                    }
                    d.appliedPoseRevision = poseRevision
                }
            }

            for (localId in animatedDrawnIds) {
                val d = drawn[localId] ?: continue
                val o = scene.get(localId) ?: continue
                if (o.isAvatar) {
                    scene.interpolatedWorldTransform(o, nowNanos)?.let { wt ->
                        updateObjectTransform(d, o, wt.first, wt.second, null, null)
                    }
                    val st = avatarTracker.stateFor(localId) ?: continue
                    if (d.appliedJellyDoll != st.jellyDolled) {
                        d.appliedJellyDoll = st.jellyDolled
                        drawCacheInvalidated = true
                    }
                    if (d.appliedPoseRevision != st.poseRevision) {
                        if (d.isGpuSkinned) {
                            if (updateRiggedPose(d, AvatarBodyMesh.SKIN, st.pose, AvatarBodyMesh.FACES)) {
                                drawCacheInvalidated = true
                            }
                        } else {
                            val skinned = AvatarBodyMesh.skinFor(st.pose)
                            for (i in d.faces.indices) {
                                if (i < skinned.size) {
                                    updateStaticVertices(d.faces[i], skinned[i])
                                }
                            }
                        }
                        d.appliedPoseRevision = st.poseRevision
                    }
                } else if (d.isBodyAttachment && d.ownerAvatarLocalId != null) {
                    val ownerAv = scene.get(d.ownerAvatarLocalId)
                    val attachRoot = scene.attachmentRoot(o)
                    if (ownerAv != null && attachRoot != null) {
                        scene.interpolatedWorldTransform(ownerAv, nowNanos)?.let { avWt ->
                            updateObjectTransform(d, o, avWt.first, avWt.second, ownerAv, attachRoot)
                        }
                    }
                    if (d.isRiggedAttachment && d.riggedDecoded?.skin != null) {
                        reskinRiggedIfNeeded(d, d.ownerAvatarLocalId, isAnimesh = false)
                    }
                } else if (d.isAnimesh && d.riggedDecoded?.skin != null) {
                    reskinRiggedIfNeeded(d, localId, isAnimesh = true)
                }
            }

            if (dt > 0f && flexDrawnIds.isNotEmpty()) {
                for (localId in flexDrawnIds) {
                    val d = drawn[localId] ?: continue
                    val baseFlex = d.baseFlexMesh ?: continue
                    val o = scene.get(localId) ?: continue
                    val flex = o.flexible ?: continue
                    for (i in d.faces.indices) {
                        if (i < baseFlex.size) {
                            val deformed = flex.deformFace(baseFlex[i], elapsedSeconds)
                            updateStaticVertices(d.faces[i], deformed)
                        }
                    }
                }
            }

            return drawCacheInvalidated
        }
    }

    private fun syncLights(eye: Vec3) {
        val candidates = ArrayList<Pair<Long, GlesLightUniform>>()
        for (o in session.scene.lightObjects()) {
            val l = o.light ?: continue
            if (l.radius <= 0.05f || l.intensity <= 0.01f) continue
            val wt = session.scene.worldTransform(o) ?: continue
            candidates += o.localId to
                GlesLightUniform(
                    x = wt.first.x,
                    y = wt.first.y,
                    z = wt.first.z,
                    radius = l.radius,
                    r = l.colorR,
                    g = l.colorG,
                    b = l.colorB,
                    intensity = l.intensity,
                )
        }
        val selected =
            LocalLightBudgeter.selectTopLights(
                candidates = candidates,
                cameraPos = eye,
                maxLights =
                LocalLightBudgeter.DEFAULT_GLES_MAX_LOCAL_LIGHTS.coerceAtMost(
                    GlesShaderCatalog.MAX_POINT_LIGHTS,
                ),
                maxRangeMeters = drawDistanceMeters,
                idOf = { it.first },
                posOf = { Vec3(it.second.x, it.second.y, it.second.z) },
                radiusOf = { it.second.radius },
                intensityOf = { it.second.intensity },
            )
        activeLights.clear()
        for ((_, u) in selected) activeLights += u
        for (i in activeLights.indices) {
            val l = activeLights[i]
            lightPosRangeBuf[i * 4] = l.x
            lightPosRangeBuf[i * 4 + 1] = l.y
            lightPosRangeBuf[i * 4 + 2] = l.z
            lightPosRangeBuf[i * 4 + 3] = l.radius
            lightColorIntBuf[i * 4] = l.r
            lightColorIntBuf[i * 4 + 1] = l.g
            lightColorIntBuf[i * 4 + 2] = l.b
            lightColorIntBuf[i * 4 + 3] = l.intensity
        }
    }

    private fun syncWaterPrims(waterHeight: Float) {
        for ((buf, _) in waterPrimMeshes) buf.destroy()
        waterPrimMeshes.clear()
        val prevHidden = waterHiddenLocalIds
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        if (!effectiveFilter.showWater || effectiveFilter.isolatedLocalId != null) {
            waterHiddenLocalIds = emptySet()
            if (prevHidden.isNotEmpty()) retainedDrawCache.invalidate()
            return
        }
        val waterMap = session.waterPrims.value
        if (waterMap.isEmpty()) {
            waterHiddenLocalIds = emptySet()
            if (prevHidden.isNotEmpty()) retainedDrawCache.invalidate()
            return
        }
        val hidden = HashSet<Long>()
        val sample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        for ((id, settings) in waterMap) {
            val o = session.scene.findByFullId(id) ?: continue
            if (o.isAvatar || session.scene.attachmentRoot(o) != null) continue
            val wt = session.scene.worldTransform(o) ?: continue
            val mesh =
                if (o.sculpt != null) {
                    val faces = cpuFacesForPick(o, (wt.first - lastCameraPose.eye).length()) ?: continue
                    PrimMesh(faces).triangulated()
                } else {
                    PrimVolume.build(o.params)
                }
            val plan = WaterPrimRender.planFor(o, settings, mesh, sample.water, wt.first, wt.second)
            if (plan is WaterPrimRender.Plan.Water) {
                hidden += o.localId
                val face = mesh.faces.firstOrNull() ?: continue
                val buf = GlesGeometryBuilder.uploadStatic(face, isEs3 = glContext.isEs3) ?: continue
                val m =
                    Geometry.transform(
                        wt.first.x,
                        wt.first.y,
                        wt.first.z.coerceAtLeast(waterHeight - 500f),
                        wt.second.x,
                        wt.second.y,
                        wt.second.z,
                        wt.second.w,
                        abs(o.scale.x),
                        abs(o.scale.y),
                        abs(o.scale.z),
                    )
                waterPrimMeshes += buf to m
            }
        }
        waterHiddenLocalIds = hidden
        if (hidden != prevHidden) retainedDrawCache.invalidate()
    }

    private val particleBatches = HashMap<Pair<UUID, Boolean>, ArrayList<ParticleSprite>>()

    private fun stepParticles(dt: Float) {
        val budget = currentBudget
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        val result = particleStepCoordinator.step(
            dt = dt,
            scene = session.scene,
            camX = camPos[0],
            camY = camPos[1],
            camZ = camPos[2],
            drawDistanceMeters = drawDistanceMeters,
            filter = effectiveFilter,
            isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            maxParticles = budget.maxParticles,
            particleStepDivisor = budget.particleStepDivisor,
            frustumCuller = frustumCuller,
            assetBlacklist = assetBlacklist,
            ownLocalId = ownLocalId,
            selfUuid = session.selfId,
            isJellyDolled = avatarTracker::isJellyDolled,
            attachmentWorldTransform = { ownerAvatar, avPos, avRot, attachRoot, o ->
                avatarTracker.attachmentWorldTransform(
                    ownerAvatar,
                    avPos,
                    avRot,
                    attachRoot,
                    o,
                    session.scene,
                    isRigged = drawn[o.localId]?.isRiggedAttachment == true,
                )?.let { it.first to it.second }
            },
            outGroups = particleBatches,
            onSpritesEmitted = { textureId, d2 ->
                if (textureId != FaceAppearance.NULL_ID &&
                    textureId != FaceAppearance.BLANK_ID &&
                    textures?.peekResident(textureId) == null
                ) {
                    textures?.enqueuePriority(
                        textureId,
                        PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                        d2,
                        targetMaxDimension = 256,
                        highPriority = false,
                    )
                }
            },
        )
        if (particleBatches.isNotEmpty()) {
            sharedPool.pumpAsyncStreams(textureFetcher, prepareTopDownSlab = false)
            textures?.drainPriorityQueueAndCollectUploaded(maxItems = 4)
        }
        stats = stats.copy(particles = result.totalSprites)
    }

    private fun renderFrame() {
        val lib = shaders ?: return
        lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
        val tex = textures ?: return
        val env = envPasses ?: return
        val post = postBloomPass
        val aurora = latestAuroraFrame

        sharedPool.pumpAsyncStreams(textureFetcher, prepareTopDownSlab = false)
        val preUploaded = tex.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
        val matVersion = materialFetcher?.completionVersion ?: 0L
        if (shouldInvalidateDrawCacheForTextures(
                preUploadedCount = preUploaded.size,
                hasPendingDrawTextures = hasPendingDrawTextures,
                materialVersion = matVersion,
                lastMaterialVersion = lastMaterialCompletionVersion,
            )
        ) {
            retainedDrawCache.invalidate()
        }
        lastMaterialCompletionVersion = matVersion
        @Suppress("ktlint:standard:multiline-expression-wrapping")
        val buckets = retainedDrawCache.getOrRebuild(
            sceneVersion = session.scene.structuralVersion,
            glowOn = glowOn,
            camX = camPos[0],
            camY = camPos[1],
            camZ = camPos[2],
            hasPendingTextures = false,
        ) {
            isBuildingDrawItems = true
            try {
                var pending = buildDrawItems(tex)
                if (pending && tex.canAcceptForegroundUpload()) {
                    sharedPool.pumpAsyncStreams(textureFetcher, prepareTopDownSlab = false)
                    val postUploaded = tex.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
                    if (postUploaded.isNotEmpty()) {
                        pending = buildDrawItems(tex)
                    }
                }
                hasPendingDrawTextures = pending || tex.uploadsDeferredThisFrame
                scratchDrawItems
            } finally {
                isBuildingDrawItems = false
            }
        }

        val lookSnap = cinematicLook
        val grade = CinematicLook.resolve(lookSnap)
        val effectiveFilter = resolveEffectiveGlesRenderFilter(renderDebugFilter, lookSnap.isolateSelfOnly, ownLocalId)
        val studioOverride = lookSnap.studioBackdrop.overridesWorldSky
        val clearRgb = resolveGlesClearColor(lookSnap.studioBackdrop, lighting.sky)

        env.renderSunShadowMap(
            depthProgram = lib[GlesShaderProgramId.SHADOW_DEPTH],
            riggedDepthProgram = lib[GlesShaderProgramId.SHADOW_RIGGED],
            uniformBuffers = uniformBuffers,
            uboReady = glContext.isEs3 && uniformBuffers.isReady,
            opaqueItems = buckets.opaque,
            lighting = lighting,
            focusPos = lastCameraPose.center,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            shadowDetail = shadowDetail,
            shadowResolutionScale = shadowResolutionScale,
            batterySaverEnabled = batterySaverEnabled,
            renderTerrain = effectiveFilter.showTerrain && effectiveFilter.isolatedLocalId == null,
        )

        val cubemap = cubemapPoseOverride
        if (cubemap != null) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClearColor(clearRgb[0], clearRgb[1], clearRgb[2], 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            val side = minOf(viewportWidth, viewportHeight).coerceAtLeast(1)
            val x0 = (viewportWidth - side) / 2
            val y0 = (viewportHeight - side) / 2
            renderWorldViewport(
                x0,
                y0,
                side,
                side,
                cubemap,
                90f,
                1f,
                lib,
                tex,
                env,
                buckets,
                aurora,
                post,
                effectiveFilter = effectiveFilter,
                studioOverride = studioOverride,
                directToneMap = true,
            )
        } else if (stereoPreviewEnabled && viewportWidth >= 2) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClearColor(clearRgb[0], clearRgb[1], clearRgb[2], 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            val halfW = viewportWidth / 2
            val stereoAspect = halfW.toFloat() / viewportHeight.coerceAtLeast(1)
            val (leftEye, rightEye) =
                lastStereoEyes ?: cameraRig.resolveStereoEyes(
                    Vec3(targetX, targetY, targetZ),
                    avatarEyeHeight = lastAvatarEyeHeight,
                    headTrackingPaused = stereoHeadTrackingPaused,
                ).also { lastStereoEyes = it }
            renderWorldViewport(
                0,
                0,
                halfW,
                viewportHeight,
                leftEye,
                fovDegrees,
                stereoAspect,
                lib,
                tex,
                env,
                buckets,
                aurora,
                post,
                effectiveFilter = effectiveFilter,
                studioOverride = studioOverride,
                directToneMap = true,
            )
            renderWorldViewport(
                halfW,
                0,
                viewportWidth - halfW,
                viewportHeight,
                rightEye,
                fovDegrees,
                stereoAspect,
                lib,
                tex,
                env,
                buckets,
                aurora,
                post,
                effectiveFilter = effectiveFilter,
                studioOverride = studioOverride,
                directToneMap = true,
            )
        } else {
            if (lastStereoEyes != null) {
                lastStereoEyes = null
                attachedSurface?.invalidateVirtualNodes()
            }
            val wantOffscreenPost =
                (aurora.bloomEnabled || grade.active) && !batterySaverEnabled &&
                    lib[GlesShaderProgramId.POST_BLOOM] != null
            val wantDofDepth = grade.dofEnabled && !batterySaverEnabled
            val usingOffscreen =
                post?.beginScenePass(viewportWidth, viewportHeight, wantOffscreenPost, wantDofDepth) == true
            GLES20.glClearColor(clearRgb[0], clearRgb[1], clearRgb[2], 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            renderWorldViewport(
                0,
                0,
                viewportWidth,
                viewportHeight,
                lastCameraPose,
                fovDegrees,
                aspect,
                lib,
                tex,
                env,
                buckets,
                aurora,
                post,
                effectiveFilter = effectiveFilter,
                studioOverride = studioOverride,
                directToneMap = !usingOffscreen,
            )
            if (usingOffscreen) {
                post.finishAndComposite(
                    program = lib[GlesShaderProgramId.POST_BLOOM],
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    frame = aurora,
                    grade = grade,
                    cameraNear = CAMERA_NEAR,
                    cameraFar = CAMERA_FAR,
                )
            }
            if (!pictureInPictureMode &&
                hudPass?.syncAndDraw(lib[GlesShaderProgramId.HUD], visibleHudIds, ::hudTransformFor) == true
            ) {
                attachedSurface?.invalidateVirtualNodes()
            }
        }
        if (lib.hasPendingDeferredPrograms) {
            lib.warmUpNext(GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME)
        }
    }

    private fun renderWorldViewport(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        pose: CameraPose,
        fov: Float,
        vpAspect: Float,
        lib: GlesShaderLibrary,
        tex: GlesTextureCache,
        env: GlesEnvironmentPasses,
        buckets: GlesDrawListBuckets<GlesMeshBuffer>,
        aurora: AuroraAtmosphereFrame,
        post: GlesPostBloomPass?,
        effectiveFilter: RenderDebugFilter,
        studioOverride: Boolean,
        directToneMap: Boolean,
    ) {
        GLES20.glViewport(vx, vy, vw, vh)
        viewCamPos[0] = pose.eye.x
        viewCamPos[1] = pose.eye.y
        viewCamPos[2] = pose.eye.z
        Matrix.setLookAtM(
            viewMat,
            0,
            pose.eye.x,
            pose.eye.y,
            pose.eye.z,
            pose.center.x,
            pose.center.y,
            pose.center.z,
            pose.up.x,
            pose.up.y,
            pose.up.z,
        )
        Matrix.perspectiveM(projMat, 0, fov, vpAspect.coerceAtLeast(0.1f), CAMERA_NEAR, CAMERA_FAR)
        Matrix.multiplyMM(viewProjMat, 0, projMat, 0, viewMat, 0)

        if (glContext.isEs3 && uniformBuffers.isReady) {
            uniformBuffers.uploadFrame(
                viewProj = viewProjMat,
                fogColor = aurora.fogHorizonColor,
                waterHeight = lighting.waterHeight,
                fogDensity = aurora.fogDensity,
                fogHeightFalloff = aurora.fogHeightFalloff,
                bloomStrength = aurora.bloomStrength,
                toneMapEnabled = if (directToneMap) 1f else 0f,
                fogInscatter = aurora.fogInscatterColor,
                camPos = viewCamPos,
                lightCount = activeLights.size,
                lightDir = lighting.lightDir,
                lightColor = lighting.lightColor,
                ambientColor = lighting.ambient,
                lightPosRange = lightPosRangeBuf,
                lightColorInt = lightColorIntBuf,
            )
        }

        val shaderTimeSeconds = wrapGlesShaderTime(elapsedSeconds)

        // 1. Sky dome + night sky aurora (rotation-only view matrix)
        if (effectiveFilter.showSky && !studioOverride) {
            System.arraycopy(viewMat, 0, skyViewMat, 0, 16)
            skyViewMat[12] = 0f
            skyViewMat[13] = 0f
            skyViewMat[14] = 0f
            Matrix.multiplyMM(skyViewProjMat, 0, projMat, 0, skyViewMat, 0)
            env.drawSky(
                lib[GlesShaderProgramId.SKY],
                skyViewProjMat,
                shaderTimeSeconds,
                aurora,
                directToneMap = directToneMap,
            )
        }

        // 2. Terrain heightmap
        if (effectiveFilter.showTerrain && effectiveFilter.isolatedLocalId == null) {
            env.drawTerrain(lib[GlesShaderProgramId.TERRAIN], viewProjMat, lighting, viewCamPos, aurora)
        }

        // 3. Opaque prims, meshes, sculpts, avatars, attachments
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        drawBucket(buckets.opaque, lib, tex, env, aurora, directToneMap, isTransparentPass = false, cameraPos = viewCamPos)

        // 4. Water surface & marked water prims
        if (effectiveFilter.showWater && effectiveFilter.isolatedLocalId == null) {
            env.drawWater(
                lib[GlesShaderProgramId.WATER],
                viewProjMat,
                lighting.waterHeight,
                shaderTimeSeconds,
                lighting,
                viewCamPos,
                waterPrimMeshes,
            )
        }

        // 5. Transparent faces (back-to-front)
        if (buckets.transparent.isNotEmpty()) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            drawBucket(
                buckets.transparent,
                lib,
                tex,
                env,
                aurora,
                directToneMap,
                isTransparentPass = true,
                cameraPos = viewCamPos,
            )
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        // 6. Particles & 3D sky beacon
        if (particleBatches.isNotEmpty() || activeBeacon != null) {
            val rx = viewMat[0]
            val ry = viewMat[4]
            val rz = viewMat[8]
            val ux = viewMat[1]
            val uy = viewMat[5]
            val uz = viewMat[9]
            env.drawParticlesAndBeacon(
                program = lib[GlesShaderProgramId.PARTICLE],
                viewProj = viewProjMat,
                particleBatches = particleBatches,
                beacon = activeBeacon,
                rx = rx,
                ry = ry,
                rz = rz,
                ux = ux,
                uy = uy,
                uz = uz,
                maxSpritesTotal = currentBudget.maxParticles,
            )
        }

        // 7. World-space dynamic weather precipitation (rain, snow, sleet)
        val weatherFrame = latestWeatherFrame
        if (effectiveFilter.showSky && !studioOverride && weatherFrame.isPrecipitationVisible) {
            env.drawWeatherPrecip(
                program = lib[GlesShaderProgramId.WEATHER_PRECIP],
                viewProj = viewProjMat,
                frame = weatherFrame,
                cameraPos = viewCamPos,
                timeSeconds = shaderTimeSeconds,
            )
        }

        // 8. Sun & Moon crepuscular god rays (additive screen-space scattering)
        if (effectiveFilter.showSky && !studioOverride && effectiveFilter.showGodRays &&
            effectiveFilter.isolatedLocalId == null &&
            aurora.godRaysStrength > 0.004f
        ) {
            post?.drawGodRays(lib[GlesShaderProgramId.GOD_RAYS], aurora, shaderTimeSeconds, vpAspect)
        }
    }

    private fun buildDrawItems(tex: GlesTextureCache): Boolean {
        scratchDrawItems.clear()
        val fogEye = lastCameraPose.eye
        val discardBoost = currentBudget.distantDiscardBoost
        val maxDim = textureFetcher.maxDimension
        var anyPendingTextures = false
        for ((localId, d) in drawn.entries) {
            val o = session.scene.get(localId) ?: continue
            d.hasTransparentFace = false
            val dx = d.worldCenterPos.x - fogEye.x
            val dy = d.worldCenterPos.y - fogEye.y
            val dz = d.worldCenterPos.z - fogEye.z
            val distSq = dx * dx + dy * dy + dz * dz
            val distMeters = sqrt(distSq)
            val radMeters = d.worldHalfExtents.length().coerceAtLeast(0.5f)
            val isJelly = d.appliedJellyDoll
            val avatarAppState = if (o.isAvatar) session.scene.avatarAppearance(o.fullId) else null
            val ownerAv = if (!o.isAvatar) d.ownerAvatarLocalId?.let { session.scene.get(it) } else null
            val ownerAppState = ownerAv?.fullId?.let { session.scene.avatarAppearance(it) }
            val isAvatarOrAtt = o.isAvatar || ownerAv != null
            val targetDim =
                J2kHeader.recommendedTargetDimension(
                    distanceMeters = distMeters,
                    boundingRadiusMeters = radMeters,
                    maxDimension = maxDim,
                    discardBoost = discardBoost,
                    isAvatarOrAttachment = isAvatarOrAtt,
                )
            val prioTier =
                when {
                    d.isSelfAvatar || d.isSelfAttachment -> PriorityTextureLoadQueue.TIER_SELF_AVATAR
                    isAvatarOrAtt -> PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
                    distMeters <= 36f -> PriorityTextureLoadQueue.TIER_WORLD_NEAR
                    else -> PriorityTextureLoadQueue.TIER_WORLD_DISTANT
                }

            for (i in d.faces.indices) {
                val buf = d.faces[i]
                if (o.isAvatar) {
                    val bakedSlot =
                        AvatarBodyMesh.FACE_TO_BAKED_SLOT.getOrElse(
                            buf.faceIndex,
                        ) { AvatarTextureSlots.UPPER_BAKED }
                    val bomHidden = !isJelly && avatarTracker.isClassicSlotHidden(localId, bakedSlot)
                    val rawBakedId = AvatarAppearanceResolver.bakedTextureFor(bakedSlot, avatarAppState, o.textures)
                    val resolved = AvatarAppearanceResolver.resolveTexture(rawBakedId, avatarAppState, o.textures)
                    val effectiveTexId = if (isJelly || bomHidden || resolved.isInvisible) null else resolved.textureId
                    d.appliedIsBom[i] = resolved.isBom
                    d.appliedTextureIds[i] = effectiveTexId
                    val highPrioTex = auroraSettings.progressiveAvatarStreaming
                    val glesTex =
                        effectiveTexId?.let { texId ->
                            val res = tex.get(texId, highPriority = highPrioTex, targetMaxDimension = targetDim)
                            if (res == null || res.isPreviewMip) {
                                tex.enqueuePriority(texId, prioTier, distSq, targetDim, highPriority = highPrioTex)
                                anyPendingTextures = true
                            }
                            res
                        }
                    val hidden = !isJelly && (bomHidden || resolved.isInvisible || glesTex?.isFullyTransparent == true)
                    d.appliedHidden[i] = hidden
                    d.appliedFaceAlpha[i] = if (hidden) 0f else 1f
                    if (hidden) continue

                    val useAlphaMask = !isJelly && glesTex != null && glesTex.hasAlpha && !glesTex.isFullyTransparent
                    val alphaCutoff = if (useAlphaMask) 0.5f else 0f
                    val (r, g, b) =
                        when {
                            isJelly -> Triple(0.55f, 0.62f, 0.72f)
                            glesTex != null -> Triple(1f, 1f, 1f)
                            else -> Triple(0.84f, 0.70f, 0.60f)
                        }
                    val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                    val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                    val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0
                    d.appliedShaderPath[i] = if (canDrawRigged) "gles_rigged_mesh" else "gles_prim_lit"
                    scratchDrawItems +=
                        GlesDrawItem(
                            localId = localId,
                            mesh = buf,
                            modelMatrix = d.tx,
                            textureGlId = glesTex?.glId ?: tex.whiteTextureId,
                            colorR = r,
                            colorG = g,
                            colorB = b,
                            colorA = 1f,
                            repeatU = 1f,
                            repeatV = 1f,
                            offsetU = 0f,
                            offsetV = 0f,
                            cosRot = 1f,
                            sinRot = 0f,
                            alphaCutoff = alphaCutoff,
                            glow = 0f,
                            fullbright = false,
                            isTransparent = false,
                            isRigged = canDrawRigged,
                            boneMatrices = if (canDrawRigged) faceBones else null,
                            boneCount = if (canDrawRigged) faceBoneCount else 0,
                            distSq = distSq,
                            skeletonGroupKey = if (canDrawRigged) localId else 0L,
                        )
                    continue
                }

                val app = o.textures?.face(buf.faceIndex) ?: d.apps.getOrNull(i)
                val rgba = app?.color ?: floatArrayOf(1f, 1f, 1f, 1f)
                val rawAlpha = rgba.getOrElse(3) { 1f }

                val matId = o.materialIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                val matOverride = session.scene.overridesFor(o.localId)?.get(buf.faceIndex)
                val pbr =
                    if (matId != null || matOverride != null) {
                        val fetched =
                            if (matId != null) {
                                materialFetcher?.request(matId)
                                val peeked = materialFetcher?.peek(matId)
                                if (peeked == null && materialFetcher != null &&
                                    materialFetcher.failure(matId) == null
                                ) {
                                    anyPendingTextures = true
                                }
                                peeked
                            } else {
                                null
                            }
                        ResolvedPbr.resolve(fetched, matOverride)
                    } else {
                        null
                    }
                d.appliedPbrAlphaMode[i] = pbr?.alphaMode?.name

                val legacyMatId = app?.materialId?.takeUnless { it == FaceAppearance.NULL_ID }
                val legacyMat =
                    if (legacyMatId != null) {
                        legacyMaterialFetcher?.request(legacyMatId)
                        val peeked = legacyMaterialFetcher?.peek(legacyMatId)
                        if (peeked == null && legacyMaterialFetcher != null &&
                            legacyMaterialFetcher.isPending(legacyMatId)
                        ) {
                            anyPendingTextures = true
                        }
                        peeked
                    } else {
                        null
                    }

                val alpha =
                    if (pbr != null) {
                        (rawAlpha * pbr.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
                    } else {
                        rawAlpha
                    }
                d.appliedFaceAlpha[i] = alpha

                val rawTexId = if (app?.hasTexture == true) app.textureId else null
                val mediaId = o.mediaTextureIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                val rawEffectiveId = effectiveBaseColorTexture(pbr, rawTexId, mediaId)
                val isBom: Boolean
                val isInvisibleTex: Boolean
                val effectiveTexId: UUID?
                if (ownerAv != null) {
                    val resolved =
                        AvatarAppearanceResolver.resolveTexture(
                            rawEffectiveId,
                            ownerAppState,
                            ownerAv.textures,
                        )
                    isBom = resolved.isBom
                    isInvisibleTex = resolved.isInvisible
                    effectiveTexId = resolved.textureId
                } else {
                    isBom = false
                    isInvisibleTex = AvatarTextureSlots.isInvisibleTexture(rawEffectiveId)
                    effectiveTexId = if (isInvisibleTex) null else rawEffectiveId
                }
                d.appliedIsBom[i] = isBom
                d.appliedTextureIds[i] = effectiveTexId

                val highPrioTex = auroraSettings.progressiveAvatarStreaming && ownerAv != null

                fun loadSlotTexture(slotTexId: UUID?): GlesTexture? {
                    if (isJelly || slotTexId == null) return null
                    val res = tex.get(slotTexId, highPriority = highPrioTex, targetMaxDimension = targetDim)
                    if (res == null || res.isPreviewMip) {
                        tex.enqueuePriority(slotTexId, prioTier, distSq, targetDim, highPriority = highPrioTex)
                        anyPendingTextures = true
                    }
                    return res
                }

                val destroyEpochBeforeFace = textureDestroyEpoch
                var glesTex = if (isInvisibleTex) null else loadSlotTexture(effectiveTexId)
                val hidden =
                    WorldRenderOptimization.shouldHideTransparentFace(
                        hud = false,
                        isInvisibleTexture = isInvisibleTex,
                        alpha = alpha,
                        isBom = isBom,
                        pbrAlphaMode = pbr?.alphaMode,
                        textureFullyTransparent = glesTex?.isFullyTransparent == true,
                        legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                    )
                d.appliedHidden[i] = hidden
                if (hidden) continue

                var normalTex: GlesTexture?
                var mrTex: GlesTexture?
                var emissiveTex: GlesTexture?
                var normalId: UUID? = null
                var mrId: UUID? = null
                var emissiveId: UUID? = null
                if (pbr != null && glContext.isEs3 && !isJelly) {
                    val rawNormalId = effectiveSlotTexture(pbr, TextureSlot.NORMAL, mediaId)
                    val rawMrId = effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS, mediaId)
                    val rawEmissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, mediaId)
                    normalId =
                        if (ownerAv != null) {
                            AvatarAppearanceResolver
                                .resolveTexture(rawNormalId, ownerAppState, ownerAv.textures)
                                .textureId
                        } else {
                            rawNormalId
                        }
                    mrId =
                        if (ownerAv != null) {
                            AvatarAppearanceResolver
                                .resolveTexture(rawMrId, ownerAppState, ownerAv.textures)
                                .textureId
                        } else {
                            rawMrId
                        }
                    emissiveId =
                        if (ownerAv != null) {
                            AvatarAppearanceResolver
                                .resolveTexture(rawEmissiveId, ownerAppState, ownerAv.textures)
                                .textureId
                        } else {
                            rawEmissiveId
                        }
                    normalTex = loadSlotTexture(normalId)
                    mrTex = loadSlotTexture(mrId)
                    emissiveTex = loadSlotTexture(emissiveId)
                } else {
                    normalTex = null
                    mrTex = null
                    emissiveTex = null
                }
                if (textureDestroyEpoch != destroyEpochBeforeFace) {
                    val hadDiffuse = glesTex != null
                    val hadNormal = normalTex != null
                    val hadMr = mrTex != null
                    val hadEmissive = emissiveTex != null
                    glesTex = if (isInvisibleTex) null else effectiveTexId?.let { tex.peekResident(it) }
                    normalTex = normalId?.let { tex.peekResident(it) }
                    mrTex = mrId?.let { tex.peekResident(it) }
                    emissiveTex = emissiveId?.let { tex.peekResident(it) }
                    if ((hadDiffuse && glesTex == null) ||
                        (hadNormal && normalTex == null) ||
                        (hadMr && mrTex == null) ||
                        (hadEmissive && emissiveTex == null)
                    ) {
                        anyPendingTextures = true
                        retainedDrawCache.invalidate()
                    }
                }

                val resolvedAlpha =
                    AlphaResolver.resolve(
                        hud = false,
                        isInvisibleTexture = isInvisibleTex,
                        faceAlpha = alpha,
                        isBom = isBom,
                        textureHasAlpha = glesTex?.hasAlpha == true,
                        textureFullyTransparent = glesTex?.isFullyTransparent == true,
                        pbrAlphaMode = pbr?.alphaMode,
                        pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
                        legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                        legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                    )
                val isTransparent = resolvedAlpha.isBlended
                val alphaCutoff = if (resolvedAlpha.isMasked) resolvedAlpha.alphaCutoff else 0f
                if (isTransparent) d.hasTransparentFace = true
                val fullbright = app?.fullbright == true
                val rot = app?.rotation ?: 0f
                val glowVal = if (glowOn) (app?.glow ?: 0f) else 0f

                val (r, g, b) =
                    when {
                        isJelly -> {
                            Triple(0.55f, 0.62f, 0.72f)
                        }

                        pbr != null -> {
                            Triple(
                                rgba[0] * pbr.baseColor.getOrElse(0) { 1f },
                                rgba[1] * pbr.baseColor.getOrElse(1) { 1f },
                                rgba[2] * pbr.baseColor.getOrElse(2) { 1f },
                            )
                        }

                        else -> {
                            Triple(rgba[0], rgba[1], rgba[2])
                        }
                    }
                val effectiveAlpha = if (resolvedAlpha.isOpaque) 1f else alpha
                val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0
                val shaderLabel =
                    when {
                        canDrawRigged -> "gles_rigged_mesh"
                        fullbright -> "gles_prim_unlit"
                        pbr != null -> "gles_prim_pbr"
                        else -> "gles_prim_lit"
                    }
                d.appliedShaderPath[i] = shaderLabel

                scratchDrawItems +=
                    GlesDrawItem(
                        localId = localId,
                        mesh = buf,
                        modelMatrix = d.tx,
                        textureGlId = glesTex?.glId ?: tex.whiteTextureId,
                        colorR = r,
                        colorG = g,
                        colorB = b,
                        colorA = effectiveAlpha,
                        repeatU = app?.repeatU ?: 1f,
                        repeatV = app?.repeatV ?: 1f,
                        offsetU = app?.offsetU ?: 0f,
                        offsetV = app?.offsetV ?: 0f,
                        cosRot = cos(rot),
                        sinRot = sin(rot),
                        alphaCutoff = alphaCutoff,
                        glow = glowVal,
                        fullbright = fullbright,
                        isTransparent = isTransparent,
                        isRigged = canDrawRigged,
                        boneMatrices = if (canDrawRigged) faceBones else null,
                        boneCount = if (canDrawRigged) faceBoneCount else 0,
                        distSq = distSq,
                        skeletonGroupKey = if (canDrawRigged) (d.ownerAvatarLocalId ?: localId) else 0L,
                        isPbr = pbr != null && !isJelly,
                        metallic = pbr?.metallic ?: 0f,
                        roughness = pbr?.roughness ?: 0.85f,
                        emissiveR = if (isJelly) 0f else (pbr?.emissive?.getOrElse(0) { 0f } ?: 0f),
                        emissiveG = if (isJelly) 0f else (pbr?.emissive?.getOrElse(1) { 0f } ?: 0f),
                        emissiveB = if (isJelly) 0f else (pbr?.emissive?.getOrElse(2) { 0f } ?: 0f),
                        doubleSided = pbr?.doubleSided == true,
                        normalTexGlId = normalTex?.glId ?: 0,
                        mrTexGlId = mrTex?.glId ?: 0,
                        emissiveTexGlId = emissiveTex?.glId ?: 0,
                        hasNormalMap = normalTex != null,
                        hasMrMap = mrTex != null,
                        hasEmissiveMap = emissiveTex != null,
                        baseKhr = pbr?.transforms?.get(TextureSlot.BASE_COLOR),
                        normalKhr = pbr?.transforms?.get(TextureSlot.NORMAL),
                        mrKhr = pbr?.transforms?.get(TextureSlot.METALLIC_ROUGHNESS),
                        emissiveKhr = pbr?.transforms?.get(TextureSlot.EMISSIVE),
                    )
            }
        }
        return anyPendingTextures
    }

    private fun schedulePredictiveTexturePreloadAsync(
        tex: GlesTextureCache,
        nowNanos: Long,
    ) = predictivePreloadCoordinator.scheduleAsync(
        nowNanos,
        currentBudget.predictivePreloadsAllowed,
        predictiveTexturePreloadingEnabled,
        lastCameraPose,
        aspect,
        fovDegrees,
        drawDistanceMeters,
        batterySaverEnabled,
        tex::isResidentFull,
    )

    private fun runPredictiveTexturePreload(
        tex: GlesTextureCache,
        nowNanos: Long,
    ) {
        val warmed =
            predictivePreloadCoordinator.run(
                nowNanos,
                currentBudget.predictivePreloadsAllowed,
                predictiveTexturePreloadingEnabled,
                lastCameraPose,
                aspect,
                fovDegrees,
                drawDistanceMeters,
                batterySaverEnabled,
                tex::isResidentFull,
                tex::warmReadyPrefetches,
                tex::warmPreviewMip,
            ) { tex.peekResident(it) != null }
        if (warmed > 0 && hasPendingDrawTextures) retainedDrawCache.invalidate()
    }

    private fun uploadKhrUniform(
        prog: GlesProgram,
        xformName: String,
        rotName: String,
        khr: TextureTransform?,
    ) {
        val xLoc = prog.uniform(xformName)
        val rLoc = prog.uniform(rotName)
        if (xLoc >= 0) {
            if (khr != null) {
                GLES20.glUniform4f(xLoc, khr.offsetU, khr.offsetV, khr.scaleU, khr.scaleV)
            } else {
                GLES20.glUniform4f(xLoc, 0f, 0f, 1f, 1f)
            }
        }
        if (rLoc >= 0) {
            if (khr != null && khr.rotation != 0f) {
                GLES20.glUniform2f(rLoc, cos(khr.rotation), sin(khr.rotation))
            } else {
                GLES20.glUniform2f(rLoc, 1f, 0f)
            }
        }
    }

    private fun drawBucket(
        items: List<GlesDrawItem<GlesMeshBuffer>>,
        lib: GlesShaderLibrary,
        tex: GlesTextureCache,
        env: GlesEnvironmentPasses,
        aurora: AuroraAtmosphereFrame,
        directToneMap: Boolean,
        isTransparentPass: Boolean,
        cameraPos: FloatArray,
    ) {
        var activeProg: GlesProgram? = null
        var boundTex = -1
        var boundNormalTex = -1
        var boundMrTex = -1
        var boundEmissiveTex = -1
        var lastBoneMatrices: FloatArray? = null
        var cullEnabled = !isTransparentPass
        val fogCol = aurora.fogHorizonColor
        val toneMapFlag = if (directToneMap) 1f else 0f
        val isEs3 = glContext.isEs3
        val uboReady = isEs3 && uniformBuffers.isReady
        val shadowActive = isEs3 && env.shadowActiveThisFrame && env.shadowMapTexId != 0
        val shadowTexel = if (env.shadowMapSize > 0) 1f / env.shadowMapSize.toFloat() else 0.001f

        for (item in items) {
            val progId = GlesDrawListPlanner.resolveProgramId(item)
            val prog = lib[progId] ?: continue
            val isLitProg = progId != GlesShaderProgramId.PRIM_UNLIT
            if (prog !== activeProg) {
                prog.use()
                activeProg = prog
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glUniform1i(prog.uniform("uTex"), 0)
                if (isEs3 && isLitProg) {
                    val normLoc = prog.uniform("uNormalMap")
                    if (normLoc >= 0) GLES20.glUniform1i(normLoc, 1)
                    val mrLoc = prog.uniform("uMetallicRoughnessMap")
                    if (mrLoc >= 0) GLES20.glUniform1i(mrLoc, 2)
                    val emLoc = prog.uniform("uEmissiveMap")
                    if (emLoc >= 0) GLES20.glUniform1i(emLoc, 3)
                    val shLoc = prog.uniform("uShadowMap")
                    if (shLoc >= 0) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
                        GLES20.glBindTexture(
                            GLES20.GL_TEXTURE_2D,
                            if (shadowActive) env.shadowMapTexId else tex.whiteTextureId,
                        )
                        GLES20.glUniform1i(shLoc, 4)
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    }
                    val lvpLoc = prog.uniform("uLightViewProj")
                    if (lvpLoc >= 0) {
                        GLES20.glUniformMatrix4fv(lvpLoc, 1, false, env.lightViewProjMatrix, 0)
                    }
                    val spLoc = prog.uniform("uShadowParams")
                    if (spLoc >= 0) {
                        GLES20.glUniform4f(
                            spLoc,
                            if (shadowActive) 1f else 0f,
                            shadowTexel,
                            0.0025f,
                            0.68f,
                        )
                    }
                }
                if (!prog.usesFrameUbo || !uboReady) {
                    GLES20.glUniformMatrix4fv(prog.uniform("uViewProj"), 1, false, viewProjMat, 0)
                    GLES20.glUniform3fv(prog.uniform("uFogColor"), 1, fogCol, 0)
                    GLES20.glUniform1f(prog.uniform("uFogDensity"), aurora.fogDensity)
                    GLES20.glUniform1f(prog.uniform("uFogHeightFalloff"), aurora.fogHeightFalloff)
                    GLES20.glUniform1f(prog.uniform("uBloomStrength"), aurora.bloomStrength)
                    GLES20.glUniform1f(prog.uniform("uToneMapEnabled"), toneMapFlag)
                    GLES20.glUniform1f(prog.uniform("uWaterHeight"), lighting.waterHeight)
                    GLES20.glUniform3fv(prog.uniform("uCameraPos"), 1, cameraPos, 0)
                    if (isLitProg) {
                        GLES20.glUniform3fv(prog.uniform("uLightDir"), 1, lighting.lightDir, 0)
                        GLES20.glUniform3fv(prog.uniform("uLightColor"), 1, lighting.lightColor, 0)
                        GLES20.glUniform3fv(prog.uniform("uAmbientColor"), 1, lighting.ambient, 0)
                        GLES20.glUniform3fv(prog.uniform("uFogInscatterColor"), 1, aurora.fogInscatterColor, 0)
                        GLES20.glUniform1i(prog.uniform("uLightCount"), activeLights.size)
                        if (activeLights.isNotEmpty()) {
                            val posRangeLoc = prog.uniform("uLightPosRange")
                            if (posRangeLoc >= 0) {
                                GLES20.glUniform4fv(posRangeLoc, activeLights.size, lightPosRangeBuf, 0)
                            }
                            val colorIntLoc = prog.uniform("uLightColorInt")
                            if (colorIntLoc >= 0) {
                                GLES20.glUniform4fv(colorIntLoc, activeLights.size, lightColorIntBuf, 0)
                            }
                        }
                    }
                }
            }

            val wantCull = !isTransparentPass && !item.doubleSided
            if (wantCull != cullEnabled) {
                if (wantCull) GLES20.glEnable(GLES20.GL_CULL_FACE) else GLES20.glDisable(GLES20.GL_CULL_FACE)
                cullEnabled = wantCull
            }

            if (item.isRigged && item.boneMatrices != null && item.boneCount > 0) {
                val count = minOf(item.boneCount, prog.maxBones)
                if (prog.usesBoneUbo && uboReady) {
                    if (item.boneMatrices !== lastBoneMatrices) {
                        uniformBuffers.uploadBones(item.boneMatrices, count)
                        lastBoneMatrices = item.boneMatrices
                    }
                } else {
                    val bonesLoc = prog.uniform("uBones")
                    if (bonesLoc >= 0) {
                        GLES20.glUniformMatrix4fv(bonesLoc, count, false, item.boneMatrices, 0)
                    }
                }
            }

            val glTexId = if (item.textureGlId != 0) item.textureGlId else tex.whiteTextureId
            if (glTexId != boundTex) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glTexId)
                boundTex = glTexId
            }
            if (isEs3 && isLitProg) {
                val normGlId =
                    if (item.hasNormalMap &&
                        item.normalTexGlId != 0
                    ) {
                        item.normalTexGlId
                    } else {
                        tex.whiteTextureId
                    }
                if (normGlId != boundNormalTex) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, normGlId)
                    boundNormalTex = normGlId
                }
                val mrGlId = if (item.hasMrMap && item.mrTexGlId != 0) item.mrTexGlId else tex.whiteTextureId
                if (mrGlId != boundMrTex) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mrGlId)
                    boundMrTex = mrGlId
                }
                val emGlId =
                    if (item.hasEmissiveMap &&
                        item.emissiveTexGlId != 0
                    ) {
                        item.emissiveTexGlId
                    } else {
                        tex.whiteTextureId
                    }
                if (emGlId != boundEmissiveTex) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, emGlId)
                    boundEmissiveTex = emGlId
                }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                val pbrParamsLoc = prog.uniform("uPbrParams")
                if (pbrParamsLoc >= 0) {
                    GLES20.glUniform4f(pbrParamsLoc, item.metallic, item.roughness, if (item.isPbr) 1f else 0f, 0f)
                }
                val pbrFlagsLoc = prog.uniform("uPbrMapFlags")
                if (pbrFlagsLoc >= 0) {
                    GLES20.glUniform4f(
                        pbrFlagsLoc,
                        if (item.hasNormalMap) 1f else 0f,
                        if (item.hasMrMap) 1f else 0f,
                        if (item.hasEmissiveMap) 1f else 0f,
                        0f,
                    )
                }
                uploadKhrUniform(prog, "uKhrBaseXform", "uKhrBaseRot", item.baseKhr)
                uploadKhrUniform(prog, "uKhrNormalXform", "uKhrNormalRot", item.normalKhr)
                uploadKhrUniform(prog, "uKhrMrXform", "uKhrMrRot", item.mrKhr)
                uploadKhrUniform(prog, "uKhrEmissiveXform", "uKhrEmissiveRot", item.emissiveKhr)
            }
            val emissiveLoc = prog.uniform("uEmissiveFactor")
            if (emissiveLoc >= 0) {
                GLES20.glUniform3f(emissiveLoc, item.emissiveR, item.emissiveG, item.emissiveB)
            }
            GLES20.glUniformMatrix4fv(prog.uniform("uModel"), 1, false, item.modelMatrix, 0)
            GLES20.glUniform4f(prog.uniform("uColor"), item.colorR, item.colorG, item.colorB, item.colorA)
            GLES20.glUniform4f(prog.uniform("uUvTransform"), item.repeatU, item.repeatV, item.offsetU, item.offsetV)
            GLES20.glUniform2f(prog.uniform("uUvRot"), item.cosRot, item.sinRot)
            GLES20.glUniform1f(prog.uniform("uAlphaCutoff"), item.alphaCutoff)
            GLES20.glUniform1f(prog.uniform("uGlow"), item.glow)
            val fullbrightLoc = prog.uniform("uFullbright")
            if (fullbrightLoc >= 0) {
                GLES20.glUniform1f(fullbrightLoc, if (item.fullbright) 1f else 0f)
            }

            GlesGeometryBuilder.drawMesh(prog, item.mesh)
        }
    }

    private fun updateWornHuds() = hudControls.updateWornHuds(ownLocalId)

    private fun dispatchViewportTap(
        hostView: android.view.View,
        tapX: Float,
        tapY: Float,
    ): Boolean = viewportPicker.dispatchViewportTap(hostView, tapX, tapY)

    private fun buildVirtualAccessibilityNodes(
        width: Int,
        height: Int,
    ): List<VirtualWorldNode> {
        if (destroyed || width <= 0 || height <= 0) return emptyList()
        val isStereo = stereoPreviewEnabled && width >= 2
        val hudNodes = if (isStereo) {
            emptyList()
        } else {
            hudPass?.virtualNodes(visibleHudIds, ::hudTransformFor, width, height).orEmpty()
        }
        val stereoEyes = if (isStereo) {
            lastStereoEyes ?: cameraRig.resolveStereoEyes(
                Vec3(targetX, targetY, targetZ),
                headTrackingPaused = stereoHeadTrackingPaused,
            )
        } else {
            null
        }
        val activePose = stereoEyes?.first ?: lastCameraPose
        val vpWidth = if (isStereo) (width / 2).coerceAtLeast(1) else width
        val sceneNodes =
            GlesSceneDiagnostics.projectVirtualWorldNodes(
                session = session,
                pose = activePose,
                fovDegrees = fovDegrees,
                selfLocalId = ownLocalId,
                width = width,
                height = height,
                viewportOffsetX = 0,
                viewportWidth = vpWidth,
                nearPlane = CAMERA_NEAR,
                farPlane = CAMERA_FAR,
            )
        if (hudNodes.isEmpty()) return sceneNodes
        val combined = ArrayList<VirtualWorldNode>(hudNodes.size + sceneNodes.size)
        combined.addAll(hudNodes)
        combined.addAll(sceneNodes)
        return combined
    }

    private fun handleVirtualNodeClick(
        node: VirtualWorldNode,
        width: Int,
        height: Int,
    ): Boolean {
        val sv = attachedSurface ?: return false
        return if (node.isHudPrim) {
            hudPass?.activateVirtualPrim(
                visibleHudIds,
                ::hudTransformFor,
                node.localId,
                node.centerXPx,
                node.centerYPx,
                width,
                height,
            ) == true
        } else {
            dispatchViewportTap(sv, node.centerXPx, node.centerYPx)
        }
    }

    private fun isRiggedMeshObject(o: SimObject): Boolean = pickingSupport.isRiggedMeshObject(o)

    private fun pickTransformForObject(o: SimObject): Pair<Vec3, Quat>? = pickingSupport.pickTransformForObject(o)

    private fun cpuFacesForPick(
        o: SimObject,
        distance: Float,
    ): List<MeshFace>? = pickingSupport.cpuFacesForPick(o, distance)

    private fun syncVSyncAndDisplayInfo() {
        val telem = displayPowerMonitor.telemetry.value
        val pState = telem.powerState
        val hz = telem.refreshRateHz
        if (!vsyncDirty && currentVSyncDecision.displayRefreshHz == hz) return
        vsyncDirty = false
        val decision = vsyncController.resolve(vsyncMode, hz, pState, userFrameRateCap = frameRateCap)
        currentVSyncDecision = decision
        applySurfaceFrameRate(attachedSurface?.holder?.surface, decision)
    }

    private fun applySurfaceFrameRate(
        surface: Surface?,
        decision: VSyncDecision,
    ) = surfaceFrameRateApplier.apply(surface, decision)

    private fun objectSignature(
        o: SimObject,
        lod: String?,
        ownerKey: Long,
    ): Int {
        var h = o.pcode.hashCode()
        h = h * 31 + (o.sculpt?.hashCode() ?: o.params.hashCode())
        h = h * 31 + (lod?.hashCode() ?: 0)
        h = h * 31 + Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        h = h * 31 + ownerKey.hashCode()
        h = h * 31 + (if (o.flexible != null) 1 else 0)
        h = h * 31 + (if (o.isAnimesh) 1 else 0)
        h = h * 31 + (if (gpuSkinningEnabled) 1 else 0)
        return h
    }

    override fun trimMemory(aggressive: Boolean) {
        trimMemory(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    override fun trimMemory(tier: MemoryTrimTier) {
        trimDispatcher.requestTrim(tier)
    }

    private fun drainPendingTrimWhenStopped() {
        if (destroyed || !pendingTrim.isPending) return
        if (!glInitialized) {
            val _ = pendingTrim.consumeTier()
            return
        }
        when (glContext.makeCurrentOffscreenStatus()) {
            GlesEglStatus.OK -> {
                drainPendingTrim(fromStoppedHandler = true)
                GLES20.glFlush()
            }

            GlesEglStatus.CONTEXT_LOST -> {
                val _ = pendingTrim.consumeTier()
                handleContextLost()
            }

            GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
        }
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val tier = pendingTrim.consumeTier() ?: return
        val aggressive = tier.isAggressive
        textures?.trimMemory(tier, protectActiveFrame = !fromStoppedHandler && started)
        val activeBuffers = collectActiveMeshBuffers()
        primCache.trim(aggressive, activeBuffers)
        meshCache.trim(aggressive, activeBuffers)
        sculptCache.trim(aggressive, activeBuffers)
        primCache.sweepPending(activeBuffers) { it.destroy() }
        meshCache.sweepPending(activeBuffers) { it.destroy() }
        sculptCache.sweepPending(activeBuffers) { it.destroy() }
        if (aggressive) {
            pickingSupport.clearSculptFaceCache()
        }
    }

    private fun evictInactiveCachesOnRegionChange() {
        val activeBuffers = collectActiveMeshBuffers()
        primCache.trim(aggressive = true, activeFaces = activeBuffers)
        meshCache.trim(aggressive = true, activeFaces = activeBuffers)
        sculptCache.trim(aggressive = true, activeFaces = activeBuffers)
        primCache.sweepPending(activeBuffers) { it.destroy() }
        meshCache.sweepPending(activeBuffers) { it.destroy() }
        sculptCache.sweepPending(activeBuffers) { it.destroy() }
        pickingSupport.clearSculptFaceCache()
    }

    private fun collectActiveMeshBuffers(): Set<GlesMeshBuffer> {
        val active: MutableSet<GlesMeshBuffer> = Collections.newSetFromMap(IdentityHashMap())
        for (d in drawn.values) {
            active.addAll(d.faces)
        }
        for ((buf, _) in waterPrimMeshes) {
            active.add(buf)
        }
        return active
    }

    private fun reclaimRetiredGeometry() {
        if (primCache.pendingRetirementCount == 0 &&
            meshCache.pendingRetirementCount == 0 &&
            sculptCache.pendingRetirementCount == 0
        ) {
            return
        }
        val activeBuffers = collectActiveMeshBuffers()
        primCache.sweepPending(activeBuffers) { it.destroy() }
        meshCache.sweepPending(activeBuffers) { it.destroy() }
        sculptCache.sweepPending(activeBuffers) { it.destroy() }
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        trimDispatcher.cancel()
        stop()
        if (sharedPool.textureStreamer.onTexturePooled === sharedTexturePooledListener) {
            sharedPool.textureStreamer.onTexturePooled = null
        }
        predictivePreloadCoordinator.clearWarmQueue()
        pickingSupport.clearSculptFaceCache()
        viewportPicker.shutdown()
        bgPrepWorker.shutdown()
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null

        if (glContext.makeCurrentOffscreen() || glContext.makeCurrentWindow()) {
            for (d in drawn.values) d.destroy()
            drawn.clear()
            dynamicDrawnIndex.clear()
            readyAttachmentsVersion++
            retainedDrawCache.clear()
            particleBatches.clear()
            primCache.destroyAll { it.destroy() }
            meshCache.destroyAll { it.destroy() }
            sculptCache.destroyAll { it.destroy() }
            for ((b, _) in waterPrimMeshes) b.destroy()
            waterPrimMeshes.clear()
            hudPass?.destroy()
            hudPass = null
            postBloomPass?.destroy()
            postBloomPass = null
            textures?.onBeforeDestroyTexture = null
            envPasses?.destroy()
            envPasses = null
            textures?.destroy()
            textures = null
            uniformBuffers.destroy()
            shaders?.destroy()
            shaders = null
        }
        particleStepCoordinator.clear()
        avatarTracker.clear()
        GlesGeometryBuilder.releaseScratchBuffers()
        glContext.destroy()
    }

    private fun createTouchController(): ViewportTouchController = ViewportTouchController(
        cameraRig = cameraRig,
        touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(16f),
        tapMaxDurationMs = ViewportTapDetector.DEFAULT_TAP_MAX_DURATION_MS,
        isHudEditActive = hudControls::isHudEditActive,
        onHudPinch = hudControls::onHudPinch,
        onHudPan = hudControls::onHudPan,
        onHudGrabDown = hudControls::onHudGrabDown,
        onHudGrabMove = hudControls::onHudGrabMove,
        onHudGrabUp = hudControls::onHudGrabUp,
        onHudGrabCancel = hudControls::onHudGrabCancel,
        isHapticsEnabled = { hapticsEnabled },
        onFallbackTap = { view, x, y -> dispatchViewportTap(view, x, y) },
    )

    private companion object {
        const val CAMERA_NEAR = 0.1f
        const val CAMERA_FAR = 1000f
        const val MAX_CREATE_PER_SYNC = 24
        const val AVATAR_ATTACHMENT_MIN_RADIUS = 0.85f
        const val BACKGROUND_WARMUP_INTERVAL_NS = 500_000_000L
        const val HUD_SCALE_MIN = 0.4f
        const val HUD_SCALE_MAX = 2.5f
        const val HUD_OFFSET_MAX = 1.5f
        const val MAX_PREDICTIVE_WARM_QUEUE = 128
        const val PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS = 100_000_000L
        const val MAX_PRIM_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES
        const val MAX_PRIM_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES
        const val MAX_MESH_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES
        const val MAX_MESH_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES
        const val MAX_SCULPT_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES
        const val MAX_SCULPT_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES
        const val WEATHER_SHELTER_CHECK_INTERVAL_NS = 350_000_000L
        val AVATAR_BODY_MESH_ASSET_ID: UUID = UUID(0x415641544152424FL, 0x44594D4553483031L)
    }
}

internal const val SHADER_TIME_WRAP_SECONDS: Float = 3600f

/**
 * Wraps monotonic [elapsedSeconds] into `[0f, periodSeconds)` for GPU shader `uTime` uniforms so
 * trigonometric and texture-scroll phases stay within high-precision float range across multi-hour
 * sessions (and avoid FP16 overflow on `mediump`-only ES 2.0 GPUs).
 */
internal fun wrapGlesShaderTime(
    elapsedSeconds: Float,
    periodSeconds: Float = SHADER_TIME_WRAP_SECONDS,
): Float {
    if (!elapsedSeconds.isFinite() || !periodSeconds.isFinite() || periodSeconds <= 0f) return 0f
    val wrapped = elapsedSeconds % periodSeconds
    return if (wrapped < 0f) wrapped + periodSeconds else wrapped
}

/**
 * Pure-Kotlin helper deriving the effective [RenderDebugFilter] when [isolateSelfOnly] is enabled
 * and no explicit debug isolation (`isolatedLocalId`) is active.
 */
internal fun resolveEffectiveGlesRenderFilter(
    baseFilter: RenderDebugFilter,
    isolateSelfOnly: Boolean,
    ownLocalId: Long?,
): RenderDebugFilter = if (isolateSelfOnly && ownLocalId != null && baseFilter.isolatedLocalId == null) {
    baseFilter.copy(
        isolatedLocalId = ownLocalId,
        showSky = false,
        showWater = false,
        showTerrain = false,
    )
} else {
    baseFilter
}

/** Pure-Kotlin helper resolving `glClearColor` RGB for the active [StudioBackdropMode]. */
internal fun resolveGlesClearColor(
    backdrop: StudioBackdropMode,
    skyRgb: FloatArray,
): FloatArray = if (backdrop.overridesWorldSky) {
    floatArrayOf(backdrop.clearR, backdrop.clearG, backdrop.clearB)
} else {
    skyRgb
}

/** Pure-Kotlin helper brightening sun directional light during storm lightning flashes. */
internal fun modulateSunLightForLightning(
    baseLightRgb: FloatArray,
    lightningFlashIntensity: Float,
    outRgb: FloatArray = FloatArray(3),
): FloatArray {
    val scale = (1f + lightningFlashIntensity.coerceAtLeast(0f) * 2.4f).coerceAtMost(3.4f)
    outRgb[0] = (baseLightRgb[0] * scale).coerceAtMost(3.5f)
    outRgb[1] = (baseLightRgb[1] * scale).coerceAtMost(3.5f)
    outRgb[2] = (baseLightRgb[2] * scale).coerceAtMost(3.5f)
    return outRgb
}

/**
 * Tracks the subset of drawn OpenGL ES objects that require per-frame dynamic updates
 * (avatars, body attachments, rigged Animesh, and flexible prims) so
 * [GlesWorldRenderer.GlesDynamicGeometryStepper] avoids scanning static world prims on every 60 Hz frame.
 */
internal class GlesDynamicDrawnIndex {
    val animatedDrawnIds = HashSet<Long>()
    val flexDrawnIds = HashSet<Long>()

    fun register(
        o: SimObject,
        d: GlesDrawnObject,
    ) {
        val id = o.localId
        if (o.isAvatar ||
            (d.isBodyAttachment && d.ownerAvatarLocalId != null) ||
            (d.isAnimesh && d.riggedDecoded?.skin != null)
        ) {
            animatedDrawnIds += id
        } else {
            animatedDrawnIds.remove(id)
        }
        if (d.baseFlexMesh != null && o.flexible != null) {
            flexDrawnIds += id
        } else {
            flexDrawnIds.remove(id)
        }
    }

    fun remove(localId: Long) {
        animatedDrawnIds.remove(localId)
        flexDrawnIds.remove(localId)
    }

    fun clear() {
        animatedDrawnIds.clear()
        flexDrawnIds.clear()
    }
}

/**
 * Updates bone palettes or CPU-skinned vertices in place for a rigged [GlesDrawnObject].
 *
 * Returns `true` only when a backing `FloatArray` (or `faceBoneScratch` array) reference changed
 * (first allocation or size growth), indicating that cached [GlesDrawItem.boneMatrices] pointers
 * must be rebuilt. Steady-state in-place updates return `false`.
 */
internal fun updateGlesRiggedPoseInPlace(
    d: GlesDrawnObject,
    skin: LlMesh.MeshSkin,
    pose: AvatarPose,
    rawFaces: List<MeshFace>,
    flattenBonePalette: (LlMesh.MeshSkin, AvatarPose, FloatArray?) -> FloatArray,
    updateStaticVertices: (GlesMeshBuffer, MeshFace) -> Unit,
): Boolean {
    val faceJoints = d.faceActiveJoints
    if (faceJoints != null) {
        val prevBoneScratch = d.boneScratch
        val flatPal = flattenBonePalette(skin, pose, prevBoneScratch)
        d.boneScratch = flatPal
        var refChanged = flatPal !== prevBoneScratch
        val prevFaceScratch = d.faceBoneScratch
        val scratch =
            prevFaceScratch?.takeIf { it.size == d.faces.size }
                ?: arrayOfNulls<FloatArray?>(d.faces.size).also {
                    d.faceBoneScratch = it
                    refChanged = true
                }
        var cpuPal: Array<FloatArray>? = null
        for (i in d.faces.indices) {
            val active = faceJoints.getOrNull(i)
            if (active != null && d.faces[i].isRigged) {
                val prevFaceArr = scratch[i]
                val nextFaceArr = MeshSkinner.flattenCompactedPalette(flatPal, active, prevFaceArr)
                scratch[i] = nextFaceArr
                if (nextFaceArr !== prevFaceArr) {
                    refChanged = true
                }
            } else {
                val rawFace = rawFaces.firstOrNull { it.faceIndex == d.faces[i].faceIndex } ?: rawFaces.getOrNull(i)
                if (rawFace != null) {
                    val pal =
                        cpuPal ?: Array(skin.jointNames.size) { j ->
                            flatPal.copyOfRange(j * 16, j * 16 + 16)
                        }.also { cpuPal = it }
                    updateStaticVertices(d.faces[i], MeshSkinner.skinFace(rawFace, skin, pose, pal))
                }
            }
        }
        return refChanged
    }
    if (d.isGpuSkinned) {
        val prevBoneScratch = d.boneScratch
        val flatPal = flattenBonePalette(skin, pose, prevBoneScratch)
        d.boneScratch = flatPal
        return flatPal !== prevBoneScratch
    }
    val pal = MeshSkinner.palette(skin, pose)
    for (i in d.faces.indices) {
        if (i < rawFaces.size) {
            updateStaticVertices(d.faces[i], MeshSkinner.skinFace(rawFaces[i], skin, pose, pal))
        }
    }
    return false
}

/**
 * Pure-Kotlin helper deciding whether [RetainedGlesDrawCache] should be invalidated before drawing
 * a frame based on actual texture uploads or newly completed materials rather than unconditionally
 * invalidating whenever pending textures remain in flight.
 */
internal fun shouldInvalidateDrawCacheForTextures(
    preUploadedCount: Int,
    hasPendingDrawTextures: Boolean,
    materialVersion: Long,
    lastMaterialVersion: Long,
): Boolean = preUploadedCount > 0 || (hasPendingDrawTextures && materialVersion != lastMaterialVersion)
