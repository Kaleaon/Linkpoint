package app.linkpoint.viewer.world.gles

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.ViewConfiguration
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.RenderPipelineTelemetry
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraAtmosphere
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.PrecipitationKind
import app.linkpoint.core.env.WeatherEngine
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarComplexity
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
import app.linkpoint.core.scene.CategoryBeacon
import app.linkpoint.core.scene.CategoryBeaconCollector
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.FoliageMeshGenerator
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.PlanarUvCacheKey
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.StudioLight
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.scene.effectiveBaseColorTexture
import app.linkpoint.core.scene.effectiveSlotTexture
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.AvatarSilhouetteBindingLogic
import app.linkpoint.viewer.world.BoundedGpuGeometryCache
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.DrawnRetentionPolicy
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.Geometry
import app.linkpoint.viewer.world.GlesRiggedMeshCacheKey
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.Lighting
import app.linkpoint.viewer.world.LitMaterial
import app.linkpoint.viewer.world.MultiHudState
import app.linkpoint.viewer.world.NativeTextureCompressor
import app.linkpoint.viewer.world.PendingBudgetSignal
import app.linkpoint.viewer.world.PendingDeviceTierSignal
import app.linkpoint.viewer.world.PendingGpuCacheFlushSignal
import app.linkpoint.viewer.world.PendingTrimSignal
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderPerformanceHintController
import app.linkpoint.viewer.world.RenderThreadTrimDispatcher
import app.linkpoint.viewer.world.SurfaceCallbackPolicy
import app.linkpoint.viewer.world.TerrainLodPolicy
import app.linkpoint.viewer.world.ThermalHeadroomTier
import app.linkpoint.viewer.world.VSyncDecision
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.ViewportHoverTarget
import app.linkpoint.viewer.world.ViewportTapDetector
import app.linkpoint.viewer.world.ViewportTouchController
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.world.WorldRenderOptimization.RenderResolutionProfile
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.effectiveWorldLodFactor
import app.linkpoint.viewer.world.recomputeMemoryBudgetForDeviceTier
import app.linkpoint.viewer.world.resizeAndSweepGpuGeometryCaches
import app.linkpoint.viewer.world.resolveDiffuseAlphaEmissiveMask
import app.linkpoint.viewer.world.resolveEffectiveLegacyBumpiness
import app.linkpoint.viewer.world.resolveEffectiveMrOrSpecTextureId
import app.linkpoint.viewer.world.resolveEffectiveNormalTextureId
import app.linkpoint.viewer.world.resolveLegacyNormalUv
import app.linkpoint.viewer.world.resolveLegacySpecularMode
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AvatarLoadPhase
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.CubemapCaptureCoordinator
import app.linkpoint.viewer.world.shared.FlexiScratchBuffers
import app.linkpoint.viewer.world.shared.FramePacingTelemetry
import app.linkpoint.viewer.world.shared.FreezeFrameClock
import app.linkpoint.viewer.world.shared.GizmoHandleId
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.ProjectedGizmoState
import app.linkpoint.viewer.world.shared.ProjectedScriptErrorBadge
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ResolvedEffectsBudget
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedAvatarRevealCoordinator
import app.linkpoint.viewer.world.shared.SharedEffectsBudgetResolver
import app.linkpoint.viewer.world.shared.SharedFlexiblePrimPolicy
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedParticleStepCoordinator
import app.linkpoint.viewer.world.shared.SharedPredictivePreloadCoordinator
import app.linkpoint.viewer.world.shared.SharedProjectedWorldLabelCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import app.linkpoint.viewer.world.shared.SharedSecondaryMaterialMapPolicy
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import app.linkpoint.viewer.world.shared.SharedViewportPickCoordinator
import app.linkpoint.viewer.world.shared.SharedWaterPrimSyncCache
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import app.linkpoint.viewer.world.shared.TextureColorSpace
import app.linkpoint.viewer.world.shared.ThrottledPssSampler
import app.linkpoint.viewer.world.shared.ViewportGizmoCallbacks
import app.linkpoint.viewer.world.shared.ViewportGizmoConfig
import app.linkpoint.viewer.world.shared.ViewportGizmoController
import app.linkpoint.viewer.world.shared.WindowFrameMetricsBridge
import app.linkpoint.viewer.world.shared.defaultTextureUsage
import app.linkpoint.viewer.world.shouldClearLegacyBumpLuminanceCacheOnDeviceTierChange
import app.linkpoint.viewer.world.shouldClearLegacyBumpLuminanceCacheOnTrim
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
    private val memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(context),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    private val multiHudState: MultiHudState = MultiHudState(
        minScale = HUD_SCALE_MIN,
        maxScale = HUD_SCALE_MAX,
        maxOffset = HUD_OFFSET_MAX,
    ),
    private val onHudStateMutated: (immediate: Boolean) -> Unit = {},
) : WorldRenderEngine,
    SurfaceHolder.Callback,
    Choreographer.FrameCallback {
    @Volatile
    private var deviceTier: DeviceTier = deviceTier

    override val backend: RenderEngineBackend = RenderEngineBackend.OPENGL_ES

    private val glContext = GlesContextManager()
    private var shaders: GlesShaderLibrary? = null
    private val uniformBuffers = GlesUniformBuffers()
    private val drawShadowState = GlesDrawShadowState()
    private var textures: GlesTextureCache? = null
    private var envPasses: GlesEnvironmentPasses? = null
    private val parcelOverlayRenderer = GlesParcelOverlayRenderer()
    private val resolveTerrainMaterialBaseColor: (UUID) -> UUID? = { matId ->
        val _ = materialFetcher?.request(matId)
        materialFetcher?.peek(matId)?.textures?.get(TextureSlot.BASE_COLOR)
    }
    private var hudPass: GlesHudPass? = null
    private var hudStreamPollAllowed: Boolean = false
    private var hudMediaFrameCreatedThisFrame: Boolean = false
    private var postBloomPass: GlesPostBloomPass? = null
    private val avatarTracker = SharedAvatarPoseCoordinator(animFetcher)
    private val avatarRevealCoordinator = SharedAvatarRevealCoordinator()
    private val pendingRiggedAttachmentOwners = HashSet<Long>()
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
        val detail: Int = 24,
        val planarKey: PlanarUvCacheKey? = null,
    )
    private val legacyBumpCache = GlesLegacyBumpCache()

    private data class MeshCacheKey(
        val assetId: UUID,
        val lod: String,
        val mirrorMask: Int,
        val planarKey: PlanarUvCacheKey? = null,
    )

    private var lastRegionHandle = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTrim = PendingTrimSignal()
    private val pendingBudget = PendingBudgetSignal()
    private val pendingDeviceTier = PendingDeviceTierSignal()
    private val pendingGpuCacheFlush = PendingGpuCacheFlushSignal()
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
    private val flexiScratch = FlexiScratchBuffers()
    private val cpuSkinScratch = MeshSkinner.CpuSkinScratch()
    private val ownerTransformCache = SharedAvatarPoseCoordinator.OwnerTransformCache()
    private val attachmentTransformScratch = SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch()
    private val scratchTx = FloatArray(16)
    private val posedBoundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
    private var initialPaletteScratch: FloatArray? = null
    private var flexiFrameCounter = 0L
    private val glesFlexiVertexUploader = GlesDynamicGeometryStepper.FlexiVertexUploader { buf, vertexCount, positions, normals, uvs, boundsMinMax ->
        val _ = GlesGeometryBuilder.updateStaticVertices(
            buffer = buf,
            vertexCount = vertexCount,
            positions = positions,
            normals = normals,
            uvs = uvs,
            outBoundsMinMax = boundsMinMax,
            scratchPool = sharedPool.geometryScratchPool,
        )
    }
    private var readyAttachmentsVersion: Long = 0L
    private val primCache = BoundedGpuGeometryCache<PrimCacheKey, GlesMeshBuffer>(
        maxEntries = memoryBudgetProfile.gpuPrimCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuPrimCacheBytes,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val foliageCache = BoundedGpuGeometryCache<SharedGeometryKey.Foliage, GlesMeshBuffer>(
        maxEntries = memoryBudgetProfile.gpuFoliageCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuFoliageCacheBytes,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val meshCache = BoundedGpuGeometryCache<MeshCacheKey, GlesMeshBuffer>(
        maxEntries = memoryBudgetProfile.gpuMeshCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuMeshCacheBytes,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val riggedCompactedActiveJoints = HashMap<GlesRiggedMeshCacheKey, List<IntArray?>>()
    private val riggedMeshCache = BoundedGpuGeometryCache<GlesRiggedMeshCacheKey, GlesMeshBuffer>(
        maxEntries = memoryBudgetProfile.gpuRiggedMeshCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuRiggedMeshCacheBytes,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
        onEvictKey = { val _ = riggedCompactedActiveJoints.remove(it) },
    )
    private val sculptCache = BoundedGpuGeometryCache<SharedGeometryKey.Sculpt, GlesMeshBuffer>(
        maxEntries = memoryBudgetProfile.gpuSculptCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuSculptCacheBytes,
        estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
    )
    private val pickingSupport = SharedWorldPickingSupport(
        session.scene,
        meshes,
        sculpts,
        sharedPool,
        lodFactorProvider = { lodFactor },
        animeshPoseProvider = { avatarTracker.animeshPoseFor(it) },
        avatarPoseProvider = { avatarTracker.poseFor(it) },
        heightmapProvider = { session.heightmap },
    )
    private val particleStepCoordinator = SharedParticleStepCoordinator()
    private val waterPrimRenderer = GlesWaterPrimRenderer(scratchPool = sharedPool.geometryScratchPool)
    private val waterPrimSyncCache = SharedWaterPrimSyncCache(
        includeDisplacers = false,
        computeUnderwater = false,
    )
    private val scratchWaterWallItems = ArrayList<GlesDrawItem<GlesMeshBuffer>>()
    private var waterHiddenLocalIds: Set<Long> = emptySet()
    private val activeLights = ArrayList<GlesLightUniform>()
    private val activeProjectors = ArrayList<GlesActiveProjector>()
    private val projectorUniformBuffers = GlesProjectorUniformBuffers()
    private val _studioLightThermalCapActive = MutableStateFlow(false)
    override val studioLightThermalCapActive: StateFlow<Boolean> =
        _studioLightThermalCapActive.asStateFlow()
    private val _liveDofFocusDistanceMeters = MutableStateFlow(CinematicLookSettings.DEFAULT.dofFocusDistanceMeters)
    override val liveDofFocusDistanceMeters: StateFlow<Float> =
        _liveDofFocusDistanceMeters.asStateFlow()
    private var appliedDofFocusDistanceMeters: Float = Float.NaN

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

    @Volatile override var pbrMaterialsEnabled: Boolean = true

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
        set(value) {
            if (field != value) {
                field = value
                renderScaleDirty = true
            }
        }

    @Volatile override var batterySaverEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updateAppBatterySaver(value)
                vsyncDirty = true
                renderScaleDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
            }
        }

    @Volatile override var pictureInPictureMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updatePictureInPictureMode(value)
                vsyncDirty = true
                renderScaleDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
            }
        }

    @Volatile override var vsyncMode: VSyncMode = VSyncMode.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
                vsyncDirty = true
            }
        }

    @Volatile override var frameRateCap: FrameRateCap = FrameRateCap.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                vsyncDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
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
            if (prev.studioLight != value.studioLight) {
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
                avatarTracker.selfPoserPositionOverrides = AvatarPoser.toPositionOffsetMap(value)
            }
        }

    @Volatile
    override var selfLiveFaceOverrides: app.linkpoint.core.scene.LiveFacialOverride =
        app.linkpoint.core.scene.LiveFacialOverride.EMPTY
        set(value) {
            if (freezeFrameEnabled) return
            if (field != value) {
                field = value
                avatarTracker.selfLiveFaceOverrides = value
            }
        }

    @Volatile
    override var voiceLipSyncOverrides: Map<UUID, app.linkpoint.core.scene.LiveFacialOverride> = emptyMap()
        set(value) {
            if (freezeFrameEnabled) return
            if (field != value) {
                field = value
                avatarTracker.voiceLipSyncOverrides = value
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

    private val cubemapCapture = CubemapCaptureCoordinator()
    private var activeFrameCubemapToken: CubemapCaptureCoordinator.FrameToken = CubemapCaptureCoordinator.FrameToken.NONE

    @Volatile override var cubemapPoseOverride: CameraPose? = null
        set(value) {
            if (field != value) {
                field = value
                if (cubemapCapture.onPoseOverrideChanged(value)) {
                    forceSync = true
                    framePacing.resetPresentedTimestamp()
                }
            }
        }

    override suspend fun awaitCubemapFaceReady(timeoutMs: Long): Boolean = cubemapCapture.awaitFaceReady(timeoutMs)
    override var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)? = null
    override var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)? = null
    override var onWorldPick: ((PickHit) -> Unit)? = null

    @Volatile override var onStylusContextMenu: ((PickHit) -> Unit)? = null

    @Volatile override var doubleTapLandEnabled: Boolean = false

    @Volatile override var onWorldDoubleTap: ((Vec3) -> Unit)? = null
    private var activeTouchController: ViewportTouchController? = null

    @Volatile override var onWorldSecondaryPick: ((PickHit) -> Unit)? = null

    private val _hoveredWorldTarget = MutableStateFlow<ViewportHoverTarget?>(null)
    override val hoveredWorldTarget: StateFlow<ViewportHoverTarget?> = _hoveredWorldTarget.asStateFlow()

    @Volatile override var onHudMediaPick: ((PickHit) -> Unit)? = null

    @Volatile override var onHudClickAction: ((PickHit, Int) -> Unit)? = null

    @Volatile override var sharedMediaEnabled: Boolean = true

    @Volatile override var diagnosticPickMode: Boolean = false
    override var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)? = null

    @Volatile override var renderDebugFilter: RenderDebugFilter = RenderDebugFilter()

    @Volatile override var selectedLocalIds: Set<Long> = emptySet()
        set(value) {
            if (field != value) {
                field = if (value.isEmpty()) emptySet() else HashSet(value)
                bgPrepWorker.invalidate()
                forceSync = true
            }
        }

    private val lastVisibleCandidateIds = HashSet<Long>()

    private val projectedLabels = SharedProjectedWorldLabelCoordinator()
    override val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>> get() = projectedLabels.projectedWorldLabels
    override val projectedScriptErrorBadges: StateFlow<List<ProjectedScriptErrorBadge>> get() = projectedLabels.projectedScriptErrorBadges

    @Volatile private var lastSelfAvatarLocalId: Long? = null

    private val gizmoController = ViewportGizmoController(
        scene = session.scene,
        ownLocalIdProvider = { lastSelfAvatarLocalId },
        avatarPoseProvider = { avatarTracker.poseFor(it) },
    )
    override val projectedGizmoState: StateFlow<ProjectedGizmoState> get() = gizmoController.gizmoState

    override fun configureGizmo(config: ViewportGizmoConfig) {
        gizmoController.configure(config)
    }

    override fun setGizmoCallbacks(callbacks: ViewportGizmoCallbacks?) {
        gizmoController.setCallbacks(callbacks)
    }

    override fun onGizmoStylusHover(action: Int, xPx: Float, yPx: Float): GizmoHandleId? = gizmoController.onStylusHover(action, xPx, yPx)

    override var showHoverTextLabels: Boolean
        get() = projectedLabels.showHoverTextLabels
        set(value) {
            projectedLabels.showHoverTextLabels = value
        }

    override var showAvatarNameplateLabels: Boolean
        get() = projectedLabels.showAvatarNameplateLabels
        set(value) {
            projectedLabels.showAvatarNameplateLabels = value
        }

    override var allowAvatarNameplateLabels: Boolean
        get() = projectedLabels.allowAvatarNameplateLabels
        set(value) {
            projectedLabels.allowAvatarNameplateLabels = value
        }

    @Volatile override var showPropertyLines: Boolean = false

    @Volatile override var showLandOwners: Boolean = false

    @Volatile override var banLineMode: BanLineMode = BanLineMode.HIDE

    @Volatile override var stats: WorldStats = WorldStats(engineLabel = "GLES 3.0")
        private set

    private val hudControls = SharedHudControlCoordinator(
        session = session,
        multiHudState = multiHudState,
        isDestroyed = { destroyed },
        isStereoPreviewEnabled = { stereoPreviewEnabled },
        isDiagnosticPickMode = { diagnosticPickMode },
        isHapticsEnabled = { hapticsEnabled },
        surfaceProvider = { attachedSurface },
        pickAt = { x, y, w, h -> hudPass?.pickAt(effectiveVisibleHudIds, ::hudTransformFor, x, y, w, h) },
        pickHud = { hudRootId, x, y, w, h -> hudPass?.pickHud(hudRootId, hudTransformFor(hudRootId), x, y, w, h) },
        onTap = { x, y, w, h ->
            hudPass?.onTap(effectiveVisibleHudIds, ::hudTransformFor, x, y, w, h)
                ?: app.linkpoint.viewer.world.shared.HudTapOutcome.MISS
        },
        activateVirtualPrim = { localId, centerX, centerY, w, h ->
            hudPass?.activateVirtualPrim(effectiveVisibleHudIds, ::hudTransformFor, localId, centerX, centerY, w, h) == true
        },
        onHudMediaPickProvider = { onHudMediaPick },
        onHudClickActionProvider = { onHudClickAction },
        mediaEnabledProvider = { sharedMediaEnabled },
        onHudStateMutated = onHudStateMutated,
    )

    override val wornHuds: List<HudOption> get() = hudControls.wornHuds
    override val visibleHudIds: List<Long> get() = hudControls.visibleHudIds
    private val effectiveVisibleHudIds: List<Long> get() = hudControls.effectiveVisibleHudIds

    override fun onRlvaRestrictionsChanged() {
        val _ = hudControls.syncRlvaHudRestrictions()
    }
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
    private val performanceHintController = RenderPerformanceHintController.create(context)
    private val framePacing = SharedFramePacingCoordinator(deviceTier = deviceTier)
    private val frameTelemetry = FramePacingTelemetry()
    private val frameMetricsBridge = WindowFrameMetricsBridge(frameTelemetry) { currentVSyncDecision.targetFps }
    private val pssSampler = ThrottledPssSampler(frameTelemetry)
    private var frameSyncPhaseNs: Long = 0L
    private var frameAvatarSkinPhaseNs: Long = 0L
    private var frameUiPhaseNs: Long = 0L
    private var lastFrameDrawCalls: Int = 0
    private var lastFrameTriangleCount: Int = 0

    @Volatile private var vsyncDirty: Boolean = true

    private val currentVSyncDecision: VSyncDecision get() = framePacing.currentVSyncDecision
    private val currentBudget: AdaptiveFrameGovernor.BudgetSnapshot get() = framePacing.currentBudget
    private val appliedThermalTier: ThermalHeadroomTier get() = framePacing.appliedThermalTier
    private val effectiveBatterySaver: Boolean get() = framePacing.effectiveBatterySaver
    private val surfaceFrameRateApplier = SharedSurfaceFrameRateApplier()
    private val presentationPacing = GlesPresentationPacingPolicy()

    @Volatile private var attachedSurface: WorldSurfaceView? = null

    @Volatile private var destroyed = false

    @Volatile private var started = false
    private var glInitialized = false
    private var viewportWidth = 1
    private var viewportHeight = 1
    private val surfaceScaleState = GlesSurfaceScaleState()
    private var aspect = 1f

    @Volatile
    private var lastResolvedBudget: MemoryBudgetProfile = memoryBudgetProfile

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
    private val categoryBeaconCollector = CategoryBeaconCollector()
    private var lastStructuralVersion = -1L
    private var lastSyncedMouselook: Boolean = false
    private var lastSyncNanos = 0L
    private var lastEnvSyncNanos = 0L
    private var lastWeatherShelterCheckNs = 0L
    private var cachedWeatherSheltered = false
    private val baseSunLightColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private val modulatedSunLightColor = floatArrayOf(1.0f, 0.95f, 0.85f)
    private var forceSync = true
    private var lastAppliedMaxBonesSupported: Int = -1
    private var lastFrameNanos = 0L
    private var lastBackgroundWarmupNanos = 0L

    @Volatile
    override var freezeFrameEnabled: Boolean = false
    private val freezeFrameClock = FreezeFrameClock()
    private val elapsedSeconds: Float
        get() = freezeFrameClock.elapsedSeconds
    private var frames = 0
    private var fpsClock = 0L

    // Scratch matrices & draw-list buffers (zero allocations per frame)
    private val viewMat = FloatArray(16)
    private val projMat = FloatArray(16)
    private val viewProjMat = FloatArray(16)
    private val skyViewMat = FloatArray(16)
    private val skyViewProjMat = FloatArray(16)
    private val uvAnimScratch = FloatArray(DRAW_UV_SCRATCH_SIZE)
    private val scratchDrawItems = ArrayList<GlesDrawItem<GlesMeshBuffer>>(256)
    private val retainedDrawCache = RetainedGlesDrawCache<GlesMeshBuffer>()
    private var lastHighlightTransparent = false
    private var lastSecondaryMapsAllowed = true
    private var lastPbrMaterialsEnabled = true
    private var sunShadowSceneMotionDirty = false
    private val markSunShadowSceneMotionDirty: () -> Unit = { sunShadowSceneMotionDirty = true }
    private var isBuildingDrawItems: Boolean = false
    private var textureDestroyEpoch: Long = 0L
    private var hasPendingDrawTextures: Boolean = true
    private val pendingLuminanceBumpIds = HashSet<UUID>()
    private var lastMaterialCompletionVersion: Long = -1L
    private var lastLegacyMaterialCompletionVersion: Long = -1L
    private val renderScaleController = GlesRenderScaleController()

    @Volatile private var renderScaleDirty = true

    @Volatile private var appliedRenderScale = 1.0f

    @Volatile private var appliedDynamicResolutionActive = false

    internal fun effectiveDrawDistanceMeters(): Float = WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(
        userDrawDistanceMeters = drawDistanceMeters,
        drawDistanceScale = currentBudget.drawDistanceScale,
    )

    @Volatile private var lastEffectiveMaxAvatarComplexity: Int = Int.MIN_VALUE

    internal fun resolveAvatarSkinDistances(): WorldRenderOptimization.AvatarSkinDistances = GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
        deviceTier = deviceTier,
        budgetTier = currentBudget.tier,
        batterySaverEnabled = effectiveBatterySaver,
        drawDistanceMeters = effectiveDrawDistanceMeters(),
    )

    internal fun effectiveMaxDrawnObjects(): Int = WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(
        userMaxDrawnObjects = maxDrawnObjects,
        drawnObjectsScale = currentBudget.drawnObjectsScale,
    )

    internal fun effectiveMaxAvatarComplexity(): Int = WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(
        userMaxAvatarComplexity = avatarTracker.maxAvatarComplexity,
        avatarComplexityScale = currentBudget.avatarComplexityScale,
        deviceTier = deviceTier,
    )

    internal fun currentBudgetSnapshot(): AdaptiveFrameGovernor.BudgetSnapshot = currentBudget

    internal fun appliedRenderScalePercent(): Int = (appliedRenderScale * 100f).roundToInt().coerceIn(50, 100)

    private fun resolveActiveRenderResolutionProfile(): RenderResolutionProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
        dynamicResolutionEnabled = dynamicResolutionEnabled,
        drawDistanceMeters = drawDistanceMeters,
        maxDrawnObjects = maxDrawnObjects,
        batterySaverEnabled = effectiveBatterySaver,
        pictureInPictureMode = pictureInPictureMode,
        thermalTier = appliedThermalTier,
        governorMaxScale = currentBudget.dynamicResMaxScale,
        governorMinScale = currentBudget.dynamicResMinScale,
        deviceTier = deviceTier,
        gameMode = displayPowerMonitor.telemetry.value.powerState.gameMode,
    )

    private fun syncAppliedRenderScaleStats(
        scale: Float,
        dynamicResActive: Boolean,
    ) {
        appliedRenderScale = scale
        appliedDynamicResolutionActive = dynamicResActive
        val percent = appliedRenderScalePercent()
        if (stats.maxRenderScalePercent != percent) {
            stats = stats.copy(maxRenderScalePercent = percent)
        }
    }
    private val bgPrepWorker = BackgroundFramePrepWorker(
        threadName = "linkpoint-gles-frame-prep",
        tidProvider = { Process.myTid() },
        onWorkerThreadStarted = { tid -> performanceHintController.registerWorkerThread(tid) },
    )
    private val predictivePreloadCoordinator =
        SharedPredictivePreloadCoordinator(
            bgPrepWorker,
            predictivePreloader,
            session.scene,
            { session.selfId },
            sharedPool,
            textureFetcher,
            peekMaterial = { id -> if (pbrMaterialsEnabled) materialFetcher?.peek(id) else null },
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
                textures = textures ?: GlesTextureCache(
                    fetcher = textureFetcher,
                    isEs3 = glContext.isEs3,
                    sharedPool = sharedPool,
                    maxTextureSize = glContext.maxTextureSize,
                    compressionProfile = glContext.compressionProfile,
                    blockCompressor = NativeTextureCompressor.takeIf { it.isAvailable },
                    deviceTier = deviceTier,
                    maxTextureAnisotropy = glContext.maxTextureAnisotropy,
                ),
                textureFetcher = textureFetcher,
                waterHiddenLocalIds = waterHiddenLocalIds,
                meshes = meshes,
                sculpts = sculpts,
            )
        },
        onWorldPickProvider = { onWorldPick },
        onWorldSecondaryPickProvider = { onWorldSecondaryPick },
        onDiagnosticPickProvider = { onDiagnosticPick },
        onWorldDoubleTapProvider = { onWorldDoubleTap },
    )

    override fun setVramBudgetMb(mb: Int) {
        if (destroyed) return
        val profile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = memoryBudgetProfile.maxHeapBytes,
            totalDeviceRamBytes = memoryBudgetProfile.totalDeviceRamBytes,
            vramBudgetMb = mb,
            isLowRamDevice = memoryBudgetProfile.isLowRamDevice,
            deviceTier = deviceTier,
        )
        lastResolvedBudget = profile
        pendingBudget.request(profile)
        sharedPool.applyBudgetProfile(profile)
    }

    override fun setAvatarComplexitySettings(
        maxArc: Int,
        overrides: Map<UUID, AvatarRenderOverride>,
    ) {
        avatarTracker.maxAvatarComplexity = maxArc
        avatarTracker.avatarOverrides = overrides
        lastEffectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity()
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

    @Volatile private var griefGuard: GriefGuardCoordinator? = null

    @Volatile private var griefPanicShieldActive: Boolean = false

    override fun setGriefGuard(coordinator: GriefGuardCoordinator?) {
        griefGuard = coordinator
        avatarTracker.griefGuard = coordinator
    }

    override fun setGriefPanicShieldActive(active: Boolean) {
        if (griefPanicShieldActive == active) return
        griefPanicShieldActive = active
        avatarTracker.forceJellyDollNonSelf = active
        forceSync = true
    }

    override fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport? = avatarTracker.complexityReportFor(avatarId)

    override var onSelfComplexityUpdated: ((AvatarComplexityReport?) -> Unit)?
        get() = avatarTracker.onSelfComplexityUpdated
        set(value) {
            avatarTracker.onSelfComplexityUpdated = value
        }

    override fun selfComplexityReport(): AvatarComplexityReport? = avatarTracker.selfComplexityReport()

    override fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) {
        val prevHighlight = renderDebugFilter.highlightTransparent
        val prevMouselookVis = renderDebugFilter.mouselookSelfVisibility
        val next = transform(renderDebugFilter)
        renderDebugFilter = next
        if (prevHighlight != next.highlightTransparent || prevMouselookVis != next.mouselookSelfVisibility) {
            retainedDrawCache.invalidate()
        }
        forceSync = true
    }

    override fun resetRenderDebugFilter(preserveMouselookPref: Boolean) {
        val prevHighlight = renderDebugFilter.highlightTransparent
        val prevMouselookVis = renderDebugFilter.mouselookSelfVisibility
        val keepMouselook = if (preserveMouselookPref) {
            renderDebugFilter.mouselookSelfVisibility
        } else {
            MouselookSelfVisibility.HIDE_ALL
        }
        renderDebugFilter = RenderDebugFilter(mouselookSelfVisibility = keepMouselook)
        if (prevHighlight || prevMouselookVis != keepMouselook) {
            retainedDrawCache.invalidate()
        }
        forceSync = true
    }

    override fun hudTransformFor(id: Long): HudLayoutTransform = hudControls.hudTransformFor(id)
    override fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform> = hudControls.hudLayoutSnapshots()

    override fun selectHud(id: Long?) = hudControls.selectHud(id)

    override fun setHudVisible(id: Long, visible: Boolean) = hudControls.setHudVisible(id, visible)

    override fun toggleHudVisibility(id: Long) = hudControls.toggleHudVisibility(id)

    override fun bringHudToFront(id: Long): Boolean = hudControls.bringHudToFront(id)

    override fun showAllHuds() = hudControls.showAllHuds()

    override fun hideAllHuds() = hudControls.hideAllHuds()

    override fun suppressAllHudsTemporarily(): MultiHudState.HudVisibilitySnapshot = hudControls.suppressAllHudsTemporarily()

    override fun restoreTemporaryHudSuppression(snapshot: MultiHudState.HudVisibilitySnapshot) = hudControls.restoreTemporaryHudSuppression(snapshot)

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

    override fun pickAtScreen(xPx: Float, yPx: Float): PickHit? = viewportPicker.pickAtScreen(xPx, yPx, viewportWidth, viewportHeight)

    override fun pickTerrainAtScreen(xPx: Float, yPx: Float): Vec3? = viewportPicker.pickTerrainAtScreen(xPx, yPx, viewportWidth, viewportHeight)

    override fun pickHudLabelAtScreen(xPx: Float, yPx: Float): String? {
        val w = viewportWidth
        val h = viewportHeight
        if (w <= 0 || h <= 0) return null
        val hudHit = hudPass?.pickAt(effectiveVisibleHudIds, ::hudTransformFor, xPx, yPx, w, h) ?: return null
        val obj = session.scene.get(hudHit.pick.localId)
        val props = session.objectPropertiesFor(hudHit.pick.localId, obj?.fullId)
        return props?.name?.takeIf { it.isNotBlank() }
            ?: obj?.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: hudHit.point.name
    }

    override fun requestStylusContextPick(xPx: Float, yPx: Float): Boolean {
        val sv = attachedSurface ?: return false
        return viewportPicker.dispatchStylusContextPick(sv, xPx, yPx) { hit ->
            (onStylusContextMenu ?: onWorldPick)?.invoke(hit)
        }
    }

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
            textures = tex ?: GlesTextureCache(
                fetcher = textureFetcher,
                isEs3 = glContext.isEs3,
                sharedPool = sharedPool,
                maxTextureSize = glContext.maxTextureSize,
                compressionProfile = glContext.compressionProfile,
                blockCompressor = NativeTextureCompressor.takeIf { it.isAvailable },
                deviceTier = deviceTier,
                maxTextureAnisotropy = glContext.maxTextureAnisotropy,
            ),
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
            pipelineTelemetry = run {
                val effectivePost =
                    glowOn &&
                        isGlesOptionalPostAllowed(
                            batterySaverEnabled = effectiveBatterySaver,
                            deviceTier = deviceTier,
                            allowOptionalPostFx = currentBudget.allowOptionalPostFx,
                            gpuOverloaded = framePacing.isGpuOverloaded,
                        ) &&
                        !pictureInPictureMode
                app.linkpoint.core.diagnostics.RenderPipelineTelemetry(
                    backendLabel = if (glContext.isEs3) "OpenGL ES 3.0" else "OpenGL ES 2.0",
                    postProcessingEnabled = effectivePost,
                    toneMapping = if (effectivePost) "ACES" else "DIRECT",
                    bloomEnabled = effectivePost && renderDebugFilter.showFilamentBloom,
                    bloomStrength = if (effectivePost) auroraSettings.bloomStrength else 0f,
                    bloomLevels = if (effectivePost) 2 else 0,
                    bloomHighlightClamp = 1f,
                    viewFogEnabled = false,
                    viewFogIblColor = false,
                    dynamicResolutionEnabled = appliedDynamicResolutionActive,
                    maxRenderScalePercent = appliedRenderScalePercent(),
                    auroraSkyActive =
                    renderDebugFilter.showSky && renderDebugFilter.showSkyAurora && auroraSettings.skyAuroraEnabled,
                    godRaysActive =
                    renderDebugFilter.showSky && renderDebugFilter.showGodRays && auroraSettings.godRaysEnabled,
                    godRaysStrength = if (renderDebugFilter.showGodRays) auroraSettings.godRaysIntensity else 0f,
                    refractionPassActive = false,
                )
            },
            frameTelemetry = frameTelemetry.toDiagnosticsTelemetry(
                fps = stats.fps,
                targetFps = stats.targetFps,
                meanFrameMs = stats.frameTimeMs,
            ),
            materialFetcher = materialFetcher,
            sharedPool = sharedPool,
            thermalGovernor = framePacing.buildThermalGovernorTelemetry(
                displayPowerMonitor.telemetry.value.powerState,
            ),
        )
    }

    @androidx.annotation.VisibleForTesting
    internal fun setThermalOverrideForTesting(override: DevicePowerDisplayMonitor.ThermalSensorOverride?) {
        displayPowerMonitor.setThermalOverrideForTesting(override)
        vsyncDirty = true
    }

    override fun attach(sv: WorldSurfaceView) {
        SurfaceCallbackPolicy.attach(
            previousSurface = attachedSurface,
            newSurface = sv,
            holderOf = { it.holder },
            removeCallback = { it.removeCallback(this) },
            addCallback = { it.addCallback(this) },
            onReplaceSurface = {
                frameMetricsBridge.detach()
                surfaceFrameRateApplier.reset()
                surfaceScaleState.reset()
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
                glContext.detachWindowSurface()
            },
            onAttachSurface = { surfaceView ->
                attachedSurface = surfaceView
                displayPowerMonitor.updateDisplay(surfaceView.display)
                if (started) {
                    frameMetricsBridge.attach(surfaceView)
                }
                vsyncDirty = true
            },
        )
        sv.onSurfaceTap = { x, y -> dispatchViewportTap(sv, x, y) }
        sv.onSurfaceDoubleTap = { x, y -> dispatchViewportDoubleTap(sv, x, y) }
        sv.virtualNodesProvider = { w, h -> buildVirtualAccessibilityNodes(w, h) }
        sv.virtualNodeClickHandler = { node, w, h -> handleVirtualNodeClick(node, w, h) }
        activeTouchController?.cancelPendingSingleTap()
        val touchController = createTouchController()
        activeTouchController = touchController
        sv.isPointerGestureActiveProvider = { touchController.isPointerGestureActive }
        sv.onMouseHover = { x, y, width, height -> dispatchViewportHover(sv, x, y, width, height) }
        sv.onMouseHoverExit = { clearViewportHover() }
        sv.setOnTouchListener(touchController)
    }

    private fun dispatchViewportHover(sv: WorldSurfaceView, hoverX: Float, hoverY: Float, viewWidth: Int, viewHeight: Int) {
        viewportPicker.dispatchViewportHover(
            hoverX = hoverX,
            hoverY = hoverY,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            resolveHudLabel = { localId, hudRootId -> resolveHoverHudLabel(localId, hudRootId) },
            resolveWorldLabel = { hit -> resolveHoverWorldLabel(hit) },
            postToMainThread = { action -> sv.post(action) },
            onHoverTarget = { target ->
                _hoveredWorldTarget.value = target
                if (attachedSurface === sv) {
                    sv.applyHoverPointerIcon(target?.isInteractive == true)
                }
            },
        )
    }

    private fun clearViewportHover() {
        viewportPicker.clearHover()
        _hoveredWorldTarget.value = null
    }

    private fun resolveHoverHudLabel(localId: Long, hudRootId: Long): String {
        val prim = session.scene.get(localId)
        val root = session.scene.get(hudRootId)
        val primProps = session.objectPropertiesFor(localId, prim?.fullId)
        val rootProps = session.objectPropertiesFor(hudRootId, root?.fullId)
        return primProps?.name?.takeIf { it.isNotBlank() }
            ?: prim?.fullId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
            ?: rootProps?.name?.takeIf { it.isNotBlank() }
            ?: root?.fullId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
            ?: "HUD #$localId"
    }

    private fun resolveHoverWorldLabel(hit: PickHit): String {
        val targetId = hit.fullId ?: hit.obj.fullId
        return if (hit.isAvatar) {
            targetId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
                ?: "Resident"
        } else {
            val props = session.objectPropertiesFor(hit.obj.localId, targetId)
            props?.name?.takeIf { it.isNotBlank() }
                ?: targetId?.let { session.knownName(it) }?.takeIf { it.isNotBlank() }
                ?: "Object #${hit.obj.localId}"
        }
    }

    private fun dispatchViewportDoubleTap(hostView: android.view.View, tapX: Float, tapY: Float): Boolean = viewportPicker.dispatchViewportDoubleTap(hostView, tapX, tapY)

    override fun start() {
        if (!started && !destroyed) {
            started = true
            val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
            frameTelemetry.resetWindow()
            presentationPacing.reset()
            vsyncDirty = true
            displayPowerMonitor.start(attachedSurface?.display)
            frameMetricsBridge.attach(attachedSurface)
            pssSampler.start()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun stop() {
        cubemapCapture.onLifecycleStoppedOrDestroyed()
        activeTouchController?.cancelPendingSingleTap()
        hudControls.cancelActiveHudGrab()
        started = false
        lastFrameNanos = 0L
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
        presentationPacing.reset()
        projectedLabels.reset()
        gizmoController.reset()
        frameMetricsBridge.detach()
        pssSampler.stop()
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        trimDispatcher.onStopped()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        when (glContext.attachWindowSurfaceStatus(holder.surface)) {
            GlesEglStatus.OK -> {
                ensureGlInitialized()
                surfaceFrameRateApplier.reset()
                presentationPacing.reset()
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
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        surfaceScaleState.onSurfaceChanged(width, height)
        applySurfaceScaleIfNeeded(holder)
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        hudPass?.setViewport(viewportWidth, viewportHeight)
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        vsyncDirty = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        surfaceScaleState.reset()
        surfaceFrameRateApplier.reset()
        presentationPacing.reset()
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = false, resetLoadState = true)
        // Keep EGLContext + shaders + VBOs + GL textures alive on the 1x1 pbuffer so
        // switching tabs (background retention) resumes instantaneously without rebuilding.
        glContext.detachWindowSurface()
    }

    private fun applySurfaceScaleIfNeeded(holder: SurfaceHolder?) {
        if (holder == null) return
        when (
            resolveGlesWorldSurfaceScaleAction(
                surfaceScaleState = surfaceScaleState,
                isHealthyEs3Fbo = glContext.isEs3 && postBloomPass?.isFboBroken != true,
                deviceTier = deviceTier,
                batterySaverEnabled = effectiveBatterySaver,
                pictureInPictureMode = pictureInPictureMode,
                thermalTier = appliedThermalTier,
            )
        ) {
            GlesSurfaceScaleAction.NO_OP -> Unit

            GlesSurfaceScaleAction.SET_FIXED_SIZE -> {
                val targetW = surfaceScaleState.appliedFixedWidth
                val targetH = surfaceScaleState.appliedFixedHeight
                holder.setFixedSize(targetW, targetH)
            }

            GlesSurfaceScaleAction.RESTORE_NATIVE -> holder.setSizeFromLayout()
        }
    }

    private fun ensureGlInitialized() {
        if (glInitialized) return
        val texCache =
            GlesTextureCache(
                fetcher = textureFetcher,
                isEs3 = glContext.isEs3,
                sharedPool = sharedPool,
                maxTextureSize = glContext.maxTextureSize,
                compressionProfile = glContext.compressionProfile,
                blockCompressor = NativeTextureCompressor.takeIf { it.isAvailable },
                deviceTier = deviceTier,
                maxTextureAnisotropy = glContext.maxTextureAnisotropy,
            ).also {
                it.budgetBytes = lastResolvedBudget.gpuTextureBudgetBytes
                it.initFallbacks()
                syncAnisotropy(it)
            }
        val lib = GlesShaderLibrary(
            preferEs3 = glContext.isEs3,
            deviceTier = deviceTier,
            shadowDetail = shadowDetail,
        ).also { it.compileCore() }
        if (glContext.isEs3) {
            uniformBuffers.init()
        }
        val env =
            GlesEnvironmentPasses(texCache, isEs3 = glContext.isEs3, deviceTier = deviceTier).also {
                it.initGpuResources()
            }
        texCache.collectActiveTextureIds = ::collectActiveTextureIds
        texCache.onBeforeDestroyTexture = { _, oldGlId, replacementGlId ->
            textureDestroyEpoch++
            val replacementFlipY = replacementGlId?.takeIf { it != 0 }?.let { texCache.isTopDownGlId(it) } ?: false
            val replacementIsSrgb = replacementGlId?.takeIf { it != 0 }?.let { texCache.isSrgbGlId(it) } ?: false
            env.onBeforeDestroyTexture(oldGlId, replacementGlId)
            hudPass?.markTexturesDirty()
            retainedDrawCache.onBeforeDestroyTexture(
                oldGlId = oldGlId,
                replacementGlId = replacementGlId,
                whiteTextureId = texCache.whiteTextureId,
                replacementFlipY = replacementFlipY,
                replacementIsSrgb = replacementIsSrgb,
            )
            if (isBuildingDrawItems &&
                rebindOrClearDrawItemsTexture(
                    items = scratchDrawItems,
                    oldGlId = oldGlId,
                    replacementGlId = replacementGlId,
                    whiteTextureId = texCache.whiteTextureId,
                    replacementFlipY = replacementFlipY,
                    replacementIsSrgb = replacementIsSrgb,
                ) &&
                replacementGlId?.takeIf { it != 0 } == null
            ) {
                retainedDrawCache.invalidate()
            }
        }
        legacyBumpCache.onBeforeDestroyTexture = { oldGlId ->
            if (isBuildingDrawItems) {
                val _ =
                    rebindOrClearDrawItemsTexture(
                        items = scratchDrawItems,
                        oldGlId = oldGlId,
                        replacementGlId = null,
                        whiteTextureId = texCache.whiteTextureId,
                    )
            } else {
                retainedDrawCache.onBeforeDestroyTexture(
                    oldGlId = oldGlId,
                    replacementGlId = null,
                    whiteTextureId = texCache.whiteTextureId,
                )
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
                onHudMediaPickProvider = { onHudMediaPick },
                onHudClickActionProvider = { onHudClickAction },
                mediaEnabledProvider = { sharedMediaEnabled },
                materialFetcher = materialFetcher,
                legacyMaterialFetcher = legacyMaterialFetcher,
            ).also {
                it.pbrMaterialsEnabled = pbrMaterialsEnabled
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
        pendingGpuCacheFlush.clear()
        drawn.clear()
        dynamicDrawnIndex.clear()
        readyAttachmentsVersion++
        retainedDrawCache.clear()
        sunShadowSceneMotionDirty = false
        particleBatches.clear()
        primCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        foliageCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        meshCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        riggedMeshCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        sculptCache.destroyAll { /* context lost: do not call glDeleteBuffers */ }
        waterPrimRenderer.resetAfterContextLoss()
        waterPrimSyncCache.markDirty()
        parcelOverlayRenderer.resetAfterContextLoss()
        textures?.collectActiveTextureIds = null
        textures?.onBeforeDestroyTexture = null
        legacyBumpCache.onBeforeDestroyTexture = null
        envPasses?.handleContextLost()
        hudPass?.handleContextLost()
        hudPass = null
        hudStreamPollAllowed = false
        hudMediaFrameCreatedThisFrame = false
        postBloomPass = null
        envPasses = null
        textures = null
        legacyBumpCache.resetAfterContextLoss()
        uniformBuffers.resetAfterContextLoss()
        shaders = null
        glInitialized = false
        lastEnvSyncNanos = 0L
        lastStructuralVersion = -1L
        renderScaleController.reset()
        syncAppliedRenderScaleStats(scale = 1.0f, dynamicResActive = false)
        renderScaleDirty = true
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
        presentationPacing.reset()
        lastAppliedMaxBonesSupported = -1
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

    /**
     * Recover from `EGL_BAD_SURFACE` / `EGL_BAD_NATIVE_WINDOW`: reset pacing state, detach the
     * broken window surface while keeping the EGL context and GL resources alive on the 1x1
     * pbuffer, and attempt a single immediate re-attachment when the hosted [Surface] is valid.
     */
    private fun handleSurfaceError() {
        val surface = attachedSurface?.holder?.surface?.takeIf { it.isValid }
        val _ = GlesEglErrorPolicy.recoverWindowSurface(
            destroyed = destroyed,
            hasValidSurface = surface != null,
            resetPacing = {
                framePacing.resetPresentedTimestamp()
                presentationPacing.reset()
            },
            detachWindowSurface = { glContext.detachWindowSurface() },
            attachWindowSurface = { glContext.attachWindowSurfaceStatus(checkNotNull(surface)) },
            onRecovered = {
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
            },
            onContextLost = { handleContextLost(surface) },
        )
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!started || destroyed) return
        Choreographer.getInstance().postFrameCallback(this)
        if (!glInitialized) return
        if (!glContext.hasWindowSurface) {
            framePacing.resetPresentedTimestamp()
            presentationPacing.reset()
            if (backgroundWarmupEnabled && !effectiveBatterySaver) {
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

        drainPendingDeviceTier()
        syncVSyncAndDisplayInfo()
        applySurfaceScaleIfNeeded(attachedSurface?.holder)
        val decision = currentVSyncDecision
        val capturingCubemap = cubemapPoseOverride != null
        if (!framePacing.shouldRenderFrame(
                frameTimeNanos = frameTimeNanos,
                capturingCubemap = capturingCubemap,
            )
        ) {
            return
        }
        framePacing.lastRenderedFrameNanos = frameTimeNanos
        val dt = if (lastFrameNanos == 0L) 0.016f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNanos = frameTimeNanos

        when (val makeCurrentStatus = glContext.makeCurrentWindowStatus()) {
            GlesEglStatus.OK -> Unit

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost()
                return
            }

            GlesEglStatus.SURFACE_ERROR -> {
                val _ = recordGlesSurfaceErrorSkippedFrame(
                    status = makeCurrentStatus,
                    frameTelemetry = frameTelemetry,
                    targetFps = decision.targetFps,
                    workNanos = 0L,
                )
                handleSurfaceError()
                return
            }

            GlesEglStatus.NOT_READY -> {
                val _ = recordGlesSurfaceErrorSkippedFrame(
                    status = makeCurrentStatus,
                    frameTelemetry = frameTelemetry,
                    targetFps = decision.targetFps,
                    workNanos = 0L,
                )
                framePacing.resetPresentedTimestamp()
                presentationPacing.reset()
                return
            }
        }
        val tex = textures ?: return
        val workStartNs = System.nanoTime()
        frameSyncPhaseNs = 0L
        frameAvatarSkinPhaseNs = 0L
        frameUiPhaseNs = 0L
        pssSampler.requestSampleIfDue(frameTimeNanos)
        tex.beginFrame(currentBudget)
        syncAnisotropy(tex)

        val frameCubemapToken = cubemapCapture.beginFrame()
        activeFrameCubemapToken = frameCubemapToken
        updateSceneAndCamera(dt, frameTimeNanos)
        renderFrame(frameTimeNanos)
        val telemetry = displayPowerMonitor.telemetry.value
        val presentationTimeNanos = if (glContext.supportsPresentationTime) {
            presentationPacing.computePresentationTimeNanos(
                frameTimeNanos = frameTimeNanos,
                decision = decision,
                telemetry = telemetry,
                capturingCubemap = capturingCubemap,
            )
        } else {
            presentationPacing.reset()
            null
        }
        val swapStartNs = System.nanoTime()
        val workNanos = swapStartNs - workStartNs
        when (val swapStatus = glContext.swapBuffersStatus(presentationTimeNanos)) {
            GlesEglStatus.OK -> cubemapCapture.markFrameRendered(frameCubemapToken)

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost()
                return
            }

            GlesEglStatus.SURFACE_ERROR -> {
                val _ = recordGlesSurfaceErrorSkippedFrame(
                    status = swapStatus,
                    frameTelemetry = frameTelemetry,
                    targetFps = decision.targetFps,
                    workNanos = workNanos,
                )
                handleSurfaceError()
                return
            }

            GlesEglStatus.NOT_READY -> {
                val _ = recordGlesSurfaceErrorSkippedFrame(
                    status = swapStatus,
                    frameTelemetry = frameTelemetry,
                    targetFps = decision.targetFps,
                    workNanos = workNanos,
                )
                framePacing.resetPresentedTimestamp()
                presentationPacing.reset()
                return
            }
        }
        val swapWaitNanos = (System.nanoTime() - swapStartNs).coerceAtLeast(0L)

        val frameResult = framePacing.recordRenderedFrame(
            frameTimeNanos = frameTimeNanos,
            workNanos = workNanos,
            batterySaverEnabled = batterySaverEnabled,
            thermalPressure = telemetry.powerState.thermalPressure,
            capturingCubemap = capturingCubemap,
            targetFps = decision.targetFps,
            gpuWaitNanos = swapWaitNanos,
            displayRefreshHz = decision.displayRefreshHz,
            swapInterval = glContext.appliedSwapInterval.coerceAtLeast(1),
        )
        val geometryBytes =
            primCache.totalEstimatedBytes +
                foliageCache.totalEstimatedBytes +
                meshCache.totalEstimatedBytes +
                riggedMeshCache.totalEstimatedBytes +
                sculptCache.totalEstimatedBytes
        frameTelemetry.recordRenderLoopFrame(
            frameDurationNanos = frameResult.effectiveFrameDurationNanos,
            deadlineMissed = frameResult.deadlineMissed,
            syncNanos = frameSyncPhaseNs,
            avatarSkinNanos = frameAvatarSkinPhaseNs,
            uiNanos = frameUiPhaseNs,
            swapNanos = swapWaitNanos,
            drawCalls = lastFrameDrawCalls,
            triangleCount = lastFrameTriangleCount,
            textureBytes = tex.textureBytesUsed + tex.mediaTextureBytesUsed,
            geometryBytes = geometryBytes,
            shadowBufferBytes = estimateShadowAndPassBufferBytes(),
            cpuWorkNanos = frameResult.adpfCpuDurationNanos,
            gpuWaitNanos = frameResult.adpfGpuDurationNanos,
        )
        performanceHintController.reportActualWorkDuration(
            totalDurationNanos = frameResult.adpfTotalDurationNanos,
            cpuDurationNanos = frameResult.adpfCpuDurationNanos,
            gpuDurationNanos = frameResult.adpfGpuDurationNanos,
            workPeriodStartTimestampNanos = workStartNs,
            targetFps = decision.targetFps,
        )
        if (frameResult.vsyncDirty) {
            vsyncDirty = true
        }
        if (frameResult.renderScaleDirty) {
            renderScaleDirty = true
        }
        if (frameResult.budgetTierChanged) {
            forceSync = true
        }
        lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = lastEffectiveMaxAvatarComplexity,
            userMaxAvatarComplexity = avatarTracker.maxAvatarComplexity,
            avatarComplexityScale = frameResult.budget.avatarComplexityScale,
            deviceTier = deviceTier,
        ) {
            forceSync = true
        }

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
            val snap = frameTelemetry.snapshot(frameTimeNanos)
            val trackedGpuMb = if (snap.trackedGpuMemoryMb > 0) {
                snap.trackedGpuMemoryMb
            } else {
                ((tex.textureBytesUsed + tex.mediaTextureBytesUsed) / (1024L * 1024L)).toInt()
            }
            stats =
                stats.copy(
                    fps = frames,
                    vramUsedMb = trackedGpuMb,
                    frameTimeMs = avgFrameMs,
                    engineLabel = glContext.engineLabel,
                    predictivePreloadedMips = tex.previewMipCount,
                    predictiveUpgradedMips = tex.upgradedOnGpuCount,
                    batterySaverActive = effectiveBatterySaver,
                    maxRenderScalePercent = appliedRenderScalePercent(),
                    vsyncStatus = decision.statusBadge,
                    targetFps = decision.targetFps.roundToInt(),
                    p50FrameMs = snap.p50FrameMs,
                    p95FrameMs = snap.p95FrameMs,
                    p99FrameMs = snap.p99FrameMs,
                    cpuFrameMs = snap.cpuFrameMs,
                    gpuFrameMs = snap.gpuFrameMs,
                    jankFrames = snap.jankFrames,
                    frameSampleCount = snap.sampleCount,
                    jankPercent = snap.jankPercent,
                    uiToSwapMs = snap.uiToSwapMs,
                    frameMetricsActive = snap.frameMetricsActive,
                    syncPhaseMs = snap.syncPhaseMs,
                    avatarSkinPhaseMs = snap.avatarSkinPhaseMs,
                    uiPhaseMs = snap.uiPhaseMs,
                    swapPhaseMs = snap.swapPhaseMs,
                    drawCalls = snap.drawCalls,
                    triangleCount = snap.triangleCount,
                    textureMemoryMb = snap.textureMemoryMb,
                    geometryMemoryMb = snap.geometryMemoryMb,
                    shadowBufferMemoryMb = snap.shadowBufferMemoryMb,
                    trackedGpuMemoryMb = trackedGpuMb,
                    nativePssMb = snap.nativePssMb,
                    graphicsPssMb = snap.graphicsPssMb,
                    totalPssMb = snap.totalPssMb,
                )
            frames = 0
            fpsClock = frameTimeNanos
        }
    }

    private fun estimateShadowAndPassBufferBytes(): Long {
        var bytes = 0L
        if (envPasses?.shadowActiveThisFrame == true) {
            val baseMapSize = when {
                shadowDetail >= 3 -> 2048L
                shadowDetail == 2 -> 1024L
                else -> 512L
            }
            val scaled = (baseMapSize * shadowResolutionScale.coerceIn(0.5f, 1.5f)).toLong().coerceAtLeast(256L)
            bytes += scaled * scaled * 4L
        }
        val post = postBloomPass
        if (post != null && !post.isFboBroken && post.hasAllocatedTargets && viewportWidth > 0 && viewportHeight > 0 && (glowOn || appliedDynamicResolutionActive)) {
            bytes += viewportWidth.toLong() * viewportHeight.toLong() * 8L
        }
        return bytes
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
                freezeFrameEnabled = false
                evictInactiveCachesOnRegionChange()
            }
        }
        val frozen = freezeFrameEnabled
        if (freezeFrameClock.consumeResumeEdge(frozen)) {
            forceSync = true
            retainedDrawCache.invalidate()
        }
        val simDt = freezeFrameClock.advance(dt, frozen)
        drainPendingDeviceTier()
        drainPendingTrim()
        drainPendingBudget()
        drainPendingGpuCacheFlush()
        textures?.let {
            if (drainAndUploadGlesMediaFrames(session, it, retainedDrawCache)) {
                hudMediaFrameCreatedThisFrame = true
                hudPass?.markTexturesDirty()
            }
        }
        val selfId = session.selfId
        val selfAv = selfId?.let { session.scene.findByFullId(it)?.takeIf { o -> o.isAvatar } }
        ownLocalId = selfAv?.localId
        val selfTransform = selfAv?.let { session.scene.interpolatedWorldTransform(it, nowNanos) }
        if (!frozen) {
            if (selfTransform != null) {
                val pos = selfTransform.first
                targetX = pos.x
                targetY = pos.y
                targetZ = pos.z
            } else if (selfAv == null) {
                session.agentPosition.value?.let { rp ->
                    targetX = rp.x
                    targetY = rp.y
                    targetZ = rp.z
                }
            }
        }
        cameraRig.applyDistanceLimits(
            minMeters = session.rlva.minCameraDistanceMeters(),
            maxMeters = session.rlva.maxCameraDistanceMeters(),
            allowCameraUnlock = session.rlva.canUnlockCamera(),
        )
        val seatTransform = cameraRig.updateSitFrame(
            scene = session.scene,
            fallbackParentLocalId = selfAv?.parentId ?: 0L,
            nowNanos = nowNanos,
        )
        cameraRig.updateFocusTargetPosition(session.scene, nowNanos)
        val avatarPos = Vec3(targetX, targetY, targetZ)
        val eyeHeight = avatarTracker.eyeOffsetZ(selfAv, session.scene, session.isSeated.value)
        lastAvatarEyeHeight = eyeHeight
        val avatarHeadingRad = if (seatTransform != null) {
            CameraRig.yawFromRotation(selfTransform?.second ?: seatTransform.second, session.bodyYawRadians)
        } else {
            session.bodyYawRadians
        }
        cameraRig.stepFollowCam(
            dtSeconds = dt,
            avatarPos = avatarPos,
            avatarEyeHeight = eyeHeight,
            avatarHeadingRad = avatarHeadingRad,
        )
        val _ = cameraRig.stepCameraRail(dt)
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
        val activeCubemapPose = activeFrameCubemapToken.pose
        val activePose = activeCubemapPose ?: pose
        frustumCuller =
            if (activeCubemapPose != null) {
                CubemapCaptureCoordinator.buildCubemapFrustumCuller(
                    cubemapPose = activeCubemapPose,
                    near = CAMERA_NEAR,
                    far = effectiveDrawDistanceMeters(),
                )
            } else if (stereoEyesForFrame != null) {
                val halfW = viewportWidth / 2
                val stereoAspect = halfW.toFloat() / viewportHeight.coerceAtLeast(1)
                val (leftEye, rightEye) = stereoEyesForFrame
                FrustumCuller.fromStereoEyes(
                    leftEye = leftEye.copy(fovYDegrees = fovDegrees),
                    rightEye = rightEye.copy(fovYDegrees = fovDegrees),
                    stereoAspect = stereoAspect,
                    near = CAMERA_NEAR,
                    far = effectiveDrawDistanceMeters(),
                )
            } else {
                FrustumCuller.fromCamera(
                    pose = pose.copy(fovYDegrees = fovDegrees),
                    aspect = aspect.coerceAtLeast(0.1f),
                    near = CAMERA_NEAR,
                    far = effectiveDrawDistanceMeters(),
                )
            }

        val region = session.region.value
        val waterHeight = region?.waterHeight ?: 20f
        if (nowNanos - lastEnvSyncNanos > 500_000_000L) {
            lastEnvSyncNanos = nowNanos
            latestEnvSample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
            envPasses?.updateEnvironment(latestEnvSample, waterHeight, camPos, lighting)
            lighting.lightColor.copyInto(baseSunLightColor, destinationOffset = 0, startIndex = 0, endIndex = 3)
        }
        if (!frozen) {
            evaluateWeatherForFrame(pose.eye, waterHeight, nowNanos, elapsedSeconds)
        }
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
            val minTerrainStep = if (glContext.isEs3) TerrainLodPolicy.STEP_FULL else TerrainLodPolicy.STEP_MEDIUM
            val maxTerrainChunksPerFrame =
                GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                    deviceTier = deviceTier,
                    isEs3 = glContext.isEs3,
                    budgetTier = currentBudget.tier,
                    batterySaverEnabled = effectiveBatterySaver,
                )
            envPasses?.updateTerrain(
                session.heightmap,
                region.terrain,
                region.gridX,
                region.gridY,
                nowNanos,
                step = minTerrainStep,
                resolveMaterialBaseColor = if (pbrMaterialsEnabled) resolveTerrainMaterialBaseColor else null,
                maxChunksPerFrame = maxTerrainChunksPerFrame,
                camX = camPos[0],
                camY = camPos[1],
                camZ = camPos[2],
                effectiveLodFactor = effectiveWorldLodFactor(lodFactor, currentBudget.lodScaleMultiplier),
                budgetTier = currentBudget.tier,
                minStep = minTerrainStep,
            )
        }

        val frameSkinDistances = if (!frozen) resolveAvatarSkinDistances() else null
        if (frameSkinDistances != null) {
            val avatarPoseStartNs = System.nanoTime()
            val effectiveMaxArc = effectiveMaxAvatarComplexity()
            lastEffectiveMaxAvatarComplexity = effectiveMaxArc
            avatarTracker.updatePoses(
                scene = session.scene,
                dt = simDt,
                nowNanos = nowNanos,
                ownAvatarId = selfId,
                cameraPos = activePose.eye,
                readyAttachmentIds = drawn.keys,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = materialFetcher?.completionVersion ?: 0L,
                baseColorResolver = ::resolveBaseColorNoFetch,
                triangleLookup = attachmentTriangleLookup,
                meshDecodeVersion = meshes.decodeCompletionVersion,
                frustumCuller = frustumCuller,
                batterySaverEnabled = effectiveBatterySaver,
                governorTier = currentBudget.tier,
                maxSkinDistanceMeters = frameSkinDistances.activeDistanceMeters(
                    gpuSkinningEnabled && glContext.supportsHardwareSkinning,
                ),
                nameLookup = attachmentNameLookup,
                effectiveMaxAvatarComplexity = effectiveMaxArc,
            )
            frameAvatarSkinPhaseNs += (System.nanoTime() - avatarPoseStartNs).coerceAtLeast(0L)
        }

        val syncStartNs = System.nanoTime()
        val structuralVer = session.scene.structuralVersion
        val motionBatch = session.scene.drainMotionDirty(SceneStore.MotionConsumer.GLES)
        hudPass?.recordMotionDirty(motionBatch)
        waterPrimSyncCache.noteMotionDirty(motionBatch.localIds, motionBatch.overflowed)
        if (motionBatch.overflowed) {
            forceSync = true
            sunShadowSceneMotionDirty = true
        }
        if (lastAppliedMaxBonesSupported >= 0 && shaders?.maxBonesForRiggedMesh() != lastAppliedMaxBonesSupported) {
            forceSync = true
        }
        val isMouselookNow = cameraRig.mode == CameraMode.MOUSELOOK
        if (isMouselookNow != lastSyncedMouselook &&
            renderDebugFilter.mouselookSelfVisibility != MouselookSelfVisibility.SHOW_ALL
        ) {
            forceSync = true
            retainedDrawCache.invalidate()
        }
        val shouldRunSceneSync =
            forceSync ||
                cubemapCapture.needsSceneSync(activeFrameCubemapToken) ||
                structuralVer != lastStructuralVersion ||
                nowNanos - lastSyncNanos > 200_000_000L
        hudStreamPollAllowed = shouldRunSceneSync
        if (shouldRunSceneSync) {
            lastStructuralVersion = structuralVer
            lastSyncNanos = nowNanos
            forceSync = false
            syncSceneObjects(selfAv?.localId, nowNanos)
            if (!frozen && patchActiveMovingTransforms(nowNanos)) {
                sunShadowSceneMotionDirty = true
            }
            val hudSyncStartNs = System.nanoTime()
            updateWornHuds()
            frameUiPhaseNs += (System.nanoTime() - hudSyncStartNs).coerceAtLeast(0L)
            syncLights(activePose.eye)
            syncWaterPrims(nowNanos / 1_000_000L)
        } else {
            if (!frozen) {
                if (motionBatch.localIds.isNotEmpty()) {
                    if (patchMovedDrawnTransforms(motionBatch.localIds, nowNanos)) {
                        sunShadowSceneMotionDirty = true
                    }
                }
                if (patchActiveMovingTransforms(nowNanos, skipIds = motionBatch.localIds)) {
                    sunShadowSceneMotionDirty = true
                }
            }
            if (!currentBudget.predictivePreloadsAllowed) {
                predictivePreloadCoordinator.clearAll()
            } else if (nowNanos - predictivePreloadCoordinator.lastScheduleNanos >= PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS) {
                textures?.let { schedulePredictiveTexturePreloadAsync(it, nowNanos) }
            }
        }
        frameSyncPhaseNs += (System.nanoTime() - syncStartNs).coerceAtLeast(0L)

        if (frameSkinDistances != null) {
            val dynGeoStartNs = System.nanoTime()
            stepDynamicGeometry(simDt, nowNanos, frameSkinDistances)
            frameAvatarSkinPhaseNs += (System.nanoTime() - dynGeoStartNs).coerceAtLeast(0L)
            stepParticles(simDt)
        }
        val labelsStartNs = System.nanoTime()
        lastSelfAvatarLocalId = selfAv?.localId
        projectedLabels.update(
            session = session,
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = effectiveDrawDistanceMeters(),
            selfLocalId = selfAv?.localId,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            nowNanos = nowNanos,
            destroyed = destroyed,
            cubemapPoseOverride = cubemapPoseOverride,
            stereoPreviewEnabled = stereoPreviewEnabled,
            lastStereoEyes = lastStereoEyes,
            derenderedIds = assetBlacklist.objectAndAvatarIds,
            hudHoverLabelsProvider = {
                hudPass?.projectedHoverLabels(effectiveVisibleHudIds, ::hudTransformFor, viewportWidth, viewportHeight).orEmpty()
            },
            avatarPoseProvider = { avatarTracker.poseFor(it) },
            hideSelfAttachments = cameraRig.mode == CameraMode.MOUSELOOK && renderDebugFilter.hideSelfInMouselook,
        )
        gizmoController.updateFrame(
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = effectiveDrawDistanceMeters(),
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            nowNanos = nowNanos,
            destroyed = destroyed,
            cubemapPoseOverride = cubemapPoseOverride,
            stereoPreviewEnabled = stereoPreviewEnabled,
            lastStereoEyes = lastStereoEyes,
        )
        frameUiPhaseNs += (System.nanoTime() - labelsStartNs).coerceAtLeast(0L)
    }

    /**
     * Fast-path O(k) transform patch for objects that received texture-free `ObjectChange.Motion`
     * updates without bumping [SceneStore.structuralVersion]. Updates `d.tx` in place (shared with
     * cached [GlesDrawItem.modelMatrix]), requests an in-place transparent re-sort when a moved
     * object has transparent faces, and triggers a full [retainedDrawCache] invalidation only when
     * mesh LOD changes.
     */
    private fun patchMovedDrawnTransforms(movedIds: LongArray, nowNanos: Long, skipIds: LongArray? = null): Boolean {
        var invalidateDrawCache = false
        var resortTransparentDrawCache = false
        var anyDrawnMoved = false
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
            anyDrawnMoved = true
            if (d.hasTransparentFace) {
                resortTransparentDrawCache = true
            }
            if (!o.isAvatar && (o.pcode == PCode.PRIM || PCode.isFoliage(o.pcode)) && d.meshLod != null) {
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
        if (invalidateDrawCache) {
            retainedDrawCache.invalidate()
        } else if (resortTransparentDrawCache) {
            retainedDrawCache.invalidateTransparentSort()
        }
        return anyDrawnMoved
    }

    private fun patchActiveMovingTransforms(nowNanos: Long, skipIds: LongArray? = null): Boolean {
        val activeIds = session.scene.activeMovingLocalIds(nowNanos)
        if (activeIds.isNotEmpty()) {
            return patchMovedDrawnTransforms(activeIds, nowNanos, skipIds = skipIds)
        }
        return false
    }

    private fun currentGraphicsPreset(): GraphicsPreset = GraphicsPreset.byLevel(
        WorldRenderOptimization.nearestPresetLevel(
            GraphicsQualitySnapshot(
                drawDistanceMeters = drawDistanceMeters,
                maxDrawnObjects = maxDrawnObjects,
                lodFactor = lodFactor,
                dynamicResolutionEnabled = dynamicResolutionEnabled,
                shadowDetail = shadowDetail,
                shadowResolutionScale = shadowResolutionScale,
                glowOn = glowOn,
                bounceLightLevel = bounceLightLevel,
                adaptiveExposure = adaptiveExposureEnabled,
                dynamicSkyIbl = dynamicSkyIbl,
                gpuSkinningEnabled = gpuSkinningEnabled,
                vramBudgetMb = lastResolvedBudget.vramBudgetMb,
                maxAvatarComplexity = avatarTracker.maxAvatarComplexity,
                antiAliasingMode = antiAliasingMode,
                ssaoQuality = ssaoQuality,
                ssrEnabled = ssrEnabled,
                maxTextureDimension = textureFetcher.maxDimension.takeIf { it > 0 }
                    ?: WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION,
            ),
        ),
    )

    private fun syncAnisotropy(tex: GlesTextureCache) {
        val powerState = displayPowerMonitor.telemetry.value.powerState
        val targetAnisotropy = WorldRenderOptimization.resolveAnisotropyLevel(
            preset = currentGraphicsPreset(),
            batterySaverEnabled = effectiveBatterySaver,
            thermalTier = powerState.thermalTier,
            thermalThrottling = powerState.thermalThrottling,
            deviceTier = deviceTier,
            conserveMode = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            gpuOverloaded = framePacing.isGpuOverloaded,
        )
        val _ = tex.setAnisotropy(targetAnisotropy)
    }

    private fun resolveEffectsBudget(): ResolvedEffectsBudget = SharedEffectsBudgetResolver.resolve(
        preset = currentGraphicsPreset(),
        deviceTier = deviceTier,
        drawDistanceMeters = drawDistanceMeters,
        governorBudget = currentBudget,
        batterySaverEnabled = effectiveBatterySaver,
        thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
        baseWeatherShelterCheckIntervalNs = WEATHER_SHELTER_CHECK_INTERVAL_NS,
    )

    internal fun evaluateWeatherForFrame(
        cameraEye: Vec3,
        waterHeight: Float,
        nowNanos: Long,
        timeSeconds: Float,
    ): WeatherFrame {
        val effectsBudget = resolveEffectsBudget()
        val wSettings = weatherSettings
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        val allowWeatherEffects = effectiveFilter.showSky &&
            !cinematicLook.studioBackdrop.overridesWorldSky &&
            effectsBudget.allowWeather
        val weatherActiveSetting = allowWeatherEffects &&
            wSettings.precipitationKind != PrecipitationKind.NONE &&
            wSettings.intensity > 0.01f
        if (weatherActiveSetting &&
            effectsBudget.allowWeatherShelterQuery &&
            wSettings.shelterCullingEnabled &&
            nowNanos - lastWeatherShelterCheckNs > effectsBudget.weatherShelterCheckIntervalNs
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
        } else if (!weatherActiveSetting || !effectsBudget.allowWeatherShelterQuery || !wSettings.shelterCullingEnabled) {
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
        lastSyncedMouselook = isMouselook
        val drawDist = effectiveDrawDistanceMeters()
        val culler = frustumCuller
        val sceneVersion = session.scene.structuralVersion
        val activeCubemapPose = activeFrameCubemapToken.pose
        val cullingPose = activeCubemapPose ?: if (stereoPreviewEnabled && viewportWidth >= 2) {
            lastStereoEyes?.first ?: lastCameraPose
        } else {
            lastCameraPose
        }
        val camForward = BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)
        val cullingParams = CubemapCaptureCoordinator.resolveCullingParams(
            cubemapOverride = activeCubemapPose,
            monoPose = lastCameraPose,
            monoCamPos = Vec3(camPos[0], camPos[1], camPos[2]),
            stereoEyes = lastStereoEyes,
            stereoPreviewEnabled = stereoPreviewEnabled,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            fovDegrees = fovDegrees,
        )
        val camVec = cullingParams.camPos
        val keep = HashSet<Long>()
        val blacklist = assetBlacklist
        val blVer = blacklistVersion.get()
        val derenderedIds = blacklist.objectAndAvatarIds
        val selfUuid = session.selfId
        val minScreenSizePx = WorldRenderOptimization.resolveScreenSizeCullMinPx(
            deviceTier = deviceTier,
            thermalTier = framePacing.appliedThermalTier,
            batterySaverEnabled = effectiveBatterySaver,
        )
        val vpHeight = cullingParams.viewportHeightPx
        val currentFov = cullingParams.fovYDegrees
        val exemptIds = selectedLocalIds
        val meshDecodeVer = meshes.decodeCompletionVersion
        val culling =
            (
                if (cullingParams.bypassBackgroundPrepCache) {
                    null
                } else {
                    bgPrepWorker.consumeIfFresh(
                        sceneVersion = sceneVersion,
                        camPos = camVec,
                        drawDistanceMeters = drawDist,
                        isMouselook = isMouselook,
                        filter = filter,
                        selfLocalId = selfLocalId,
                        blacklistVersion = blVer,
                        camForward = camForward,
                        minScreenSizePx = minScreenSizePx,
                        viewportHeightPx = vpHeight,
                        fovYDegrees = currentFov,
                        exemptLocalIds = exemptIds,
                        meshDecodeVersion = meshDecodeVer,
                    )
                }
                ) ?: SharedSceneCuller.collectCandidates(
                scene = session.scene,
                camX = camVec.x,
                camY = camVec.y,
                camZ = camVec.z,
                drawDistanceMeters = drawDist,
                culler = culler,
                filter = filter,
                selfLocalId = selfLocalId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = waterHiddenLocalIds,
                isJellyDolled = avatarTracker::isJellyDolled,
                derenderedIds = derenderedIds,
                selfAvatarId = selfUuid,
                minScreenSizePx = minScreenSizePx,
                viewportHeightPx = vpHeight,
                fovYDegrees = currentFov,
                exemptLocalIds = exemptIds,
                priorVisibleLocalIds = lastVisibleCandidateIds,
                isHeadRiggedMesh = meshes::peekIsHeadRigged,
            )
        cubemapCapture.markSceneSynced(activeFrameCubemapToken)
        val candidates = culling.candidates
        lastVisibleCandidateIds.clear()
        for (c in candidates) {
            lastVisibleCandidateIds += c.obj.localId
        }
        if (!cullingParams.bypassBackgroundPrepCache) {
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
                minScreenSizePx = minScreenSizePx,
                viewportHeightPx = vpHeight,
                fovYDegrees = currentFov,
                exemptLocalIds = exemptIds,
                priorVisibleLocalIds = lastVisibleCandidateIds,
                meshDecodeVersion = meshDecodeVer,
                isHeadRiggedMesh = meshes::peekIsHeadRigged,
            )
        }
        val avatarsCount = culling.avatarsCount
        val attachmentsCount = culling.attachmentsCount
        val culled = culling.culledCount
        var meshesPending = 0
        var meshesFailed = 0
        var drawSetMutated = false

        var created = 0
        var gpuSkinnedCount = 0
        pendingRiggedAttachmentOwners.clear()
        val maxBonesSupported = shaders?.maxBonesForRiggedMesh() ?: GlesShaderCatalog.MAX_GPU_BONES_ES2
        lastAppliedMaxBonesSupported = maxBonesSupported
        val canGpuSkin = gpuSkinningEnabled && glContext.supportsHardwareSkinning
        val effectiveLodFactor = (lodFactor * budget.lodScaleMultiplier).coerceAtLeast(0.25f)
        val maxObjects = effectiveMaxDrawnObjects()

        for (c in candidates) {
            if (keep.size >= maxObjects) break
            val o = c.obj
            val attachRoot = c.attachRoot
            val ownerAv = c.ownerAvatar
            val dist = sqrt(c.distSq)
            val rawRad = maxOf(abs(o.scale.x), abs(o.scale.y), abs(o.scale.z), 0.5f)
            val rad = if (ownerAv != null) maxOf(rawRad, AVATAR_ATTACHMENT_MIN_RADIUS) else rawRad
            val lod =
                if (!o.isAvatar && (o.pcode == PCode.PRIM || PCode.isFoliage(o.pcode))) {
                    MeshLod.selectLodName(dist, rad, effectiveLodFactor, currentLod = drawn[o.localId]?.meshLod)
                } else {
                    null
                }
            val sig = objectSignature(o, lod, ownerAv?.localId ?: 0L, maxBonesSupported, attachRoot?.attachmentPoint ?: 0)

            val existing = drawn[o.localId]
            val d =
                DrawnRetentionPolicy.resolveDrawn(
                    existing = existing,
                    signatureMatches = existing != null && existing.signature == sig,
                    created = created,
                    maxCreatePerSync = budget.maxCreatePerSync,
                    onCapDeferred = { forceSync = true },
                    buildReplacement = {
                        buildDrawnObject(
                            o,
                            sig,
                            lod,
                            ownerAv,
                            attachRoot,
                            selfLocalId,
                            canGpuSkin,
                            maxBonesSupported,
                        ).also { built ->
                            if (built == null) {
                                val s = o.sculpt
                                if (s?.kind == SculptKind.MESH) {
                                    if (meshes.failure(s.assetId) != null) {
                                        meshesFailed++
                                    } else {
                                        meshesPending++
                                        if (ownerAv != null) {
                                            pendingRiggedAttachmentOwners += ownerAv.localId
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onReplace = { old, replacement ->
                        drawn[o.localId] = replacement
                        if (old != null) {
                            touchDrawnTextures(old)
                            old.destroy()
                            dynamicDrawnIndex.remove(o.localId)
                        }
                        dynamicDrawnIndex.register(o, replacement)
                        readyAttachmentsVersion++
                        created++
                        drawSetMutated = true
                    },
                )
            if (d == null) {
                if (created >= budget.maxCreatePerSync) {
                    keep += o.localId
                }
                continue
            }

            keep += o.localId
            if (d.isGpuSkinned) gpuSkinnedCount++
            updateObjectTransform(d, o, c.pos, c.rot, ownerAv, attachRoot)
        }

        val toRemove = drawn.keys.filter { it !in keep }
        for (id in toRemove) {
            drawn.remove(id)?.let { removed ->
                touchDrawnTextures(removed)
                removed.destroy()
            }
            dynamicDrawnIndex.remove(id)
            readyAttachmentsVersion++
            drawSetMutated = true
        }
        avatarRevealCoordinator.pruneAbsent(drawn.keys)
        if (drawSetMutated) {
            retainedDrawCache.invalidate()
            sunShadowSceneMotionDirty = true
        }

        // Keep alt_inverse_bind_matrix joint overrides, pelvis_offset shifts, and progressive BoM classic-slot hiding in sync.
        val avatarSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        val animeshSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        for ((localId, d) in drawn.entries) {
            val skin = d.riggedSkin ?: continue
            if (!skin.hasSkeletonOverrides) continue
            when {
                d.isAnimesh -> {
                    val animeshRootId = d.animeshRootLocalId ?: localId
                    animeshSkins.getOrPut(animeshRootId) { ArrayList() }.add(skin)
                }

                d.isRiggedAttachment && d.ownerAvatarLocalId != null ->
                    avatarSkins.getOrPut(d.ownerAvatarLocalId) { ArrayList() }.add(skin)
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
        } else {
            predictivePreloadCoordinator.clearAll()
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
                waterPrims = waterPrimRenderer.activeCount,
                engineLabel = glContext.engineLabel,
            )
    }

    private val attachmentTriangleLookup: (SimObject) -> Int = { obj ->
        val sculpt = obj.sculpt
        if (sculpt != null && sculpt.kind == SculptKind.MESH) {
            meshes.peekTriangleCount(sculpt.assetId) ?: AvatarComplexity.defaultTriangleEstimate(obj)
        } else {
            AvatarComplexity.defaultTriangleEstimate(obj)
        }
    }

    private val attachmentNameLookup: (SimObject) -> String? = { obj ->
        session.objectPropertiesFor(obj.localId, obj.fullId)?.name
    }

    private fun resolveBaseColorNoFetch(o: SimObject, faceIndex: Int): UUID? {
        if (!pbrMaterialsEnabled) return null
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
                    val cacheKey = GlesRiggedMeshCacheKey(
                        assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                        lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                        maxBoneIndex = maxCompactedIdx,
                        maxBonesLimit = maxBonesSupported,
                        isEs3 = isEs3,
                    )
                    val cachedBufs = riggedMeshCache[cacheKey]
                    val cachedActiveJoints = riggedCompactedActiveJoints[cacheKey]
                    val bufs: List<GlesMeshBuffer>
                    val activeJoints: List<IntArray?>
                    if (cachedBufs != null && cachedActiveJoints != null && cachedActiveJoints.size == cachedBufs.size) {
                        bufs = cachedBufs
                        activeJoints = cachedActiveJoints
                    } else {
                        bufs =
                            uploadRiggedShared(
                                assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                                lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                                faces = compactedFaces.map { it.face },
                                maxBoneIndex = maxCompactedIdx,
                                maxBonesLimit = maxBonesSupported,
                                isEs3 = isEs3,
                            )
                        activeJoints =
                            bufs.map { b ->
                                compactedFaces
                                    .firstOrNull { it.face.faceIndex == b.faceIndex }
                                    ?.activeJointIndices
                            }
                        if (bufs.isNotEmpty()) {
                            riggedMeshCache[cacheKey] = bufs
                            riggedCompactedActiveJoints[cacheKey] = activeJoints
                        }
                    }
                    if (bufs.isNotEmpty()) {
                        val boneCounts = IntArray(bufs.size) { idx -> activeJoints[idx]?.size ?: 0 }
                        val fallbackAvatarHalf = Vec3(0.35f, 0.35f, (o.scale.z * 0.5f).coerceIn(0.4f, 2.2f))
                        val initialAvatarHalf = computeGlesInitialPosedHalfExtents(
                            jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
                            skin = skin,
                            pose = pose,
                            flattenBonePalette = { s, p ->
                                avatarTracker.flattenBonePalette(s, p, initialPaletteScratch).also { initialPaletteScratch = it }
                            },
                            boundsScratch = posedBoundsScratch,
                            fallback = fallbackAvatarHalf,
                        )
                        return GlesDrawnObject(
                            localId = o.localId,
                            signature = sig,
                            faces = bufs,
                            apps = bufs.map { o.textures?.face(it.faceIndex) },
                            ownsFaces = false,
                            ownerAvatarLocalId = o.localId,
                            jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
                            isGpuSkinned = bufs.any { it.isRigged },
                            boneCount = boneCounts.maxOrNull() ?: 0,
                            faceActiveJoints = activeJoints,
                            faceBoneCounts = boneCounts,
                            isSelfAvatar = o.localId == selfLocalId,
                            geometryKind = "AvatarBody",
                            localHalfExtents = initialAvatarHalf,
                        ).also { drawnObj ->
                            val _ = updateRiggedPose(drawnObj, skin, pose, AvatarBodyMesh.FACES)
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
            val fallbackAvatarHalf = Vec3(0.35f, 0.35f, (o.scale.z * 0.5f).coerceIn(0.4f, 2.2f))
            val initialAvatarHalf = computeGlesInitialPosedHalfExtents(
                jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
                skin = AvatarBodyMesh.SKIN,
                pose = pose,
                flattenBonePalette = { s, p ->
                    avatarTracker.flattenBonePalette(s, p, initialPaletteScratch).also { initialPaletteScratch = it }
                },
                boundsScratch = posedBoundsScratch,
                fallback = fallbackAvatarHalf,
            )
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { o.textures?.face(it.faceIndex) },
                ownsFaces = true,
                ownerAvatarLocalId = o.localId,
                jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
                isSelfAvatar = o.localId == selfLocalId,
                geometryKind = "AvatarBody",
                localHalfExtents = initialAvatarHalf,
            ).also { it.appliedPoseRevision = poseRev }
        }

        val s = o.sculpt
        if (s != null && s.kind == SculptKind.MESH) {
            val chosenLod = lod ?: "high_lod"
            val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
            val animeshRoot = session.scene.animeshRoot(o)
            val isAnimesh = animeshRoot != null
            val animeshRootId = animeshRoot?.localId
            // Pure static world meshes (non-attachment, non-Animesh) can upload straight from
            // local/shared pool without touching MeshFetcher or disk cache.
            if (ownerAv == null && !isAnimesh) {
                val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
                val bufs =
                    uploadCachedMesh(s.assetId, chosenLod, mask, planarKey, isEs3) {
                        meshes.request(s.assetId, preferredLod = chosenLod, highPriority = false)
                        meshes.peekNonBlocking(s.assetId, chosenLod)?.faces?.let { raw ->
                            val mirrored = if (mask != 0) raw.map { Geometry.mirrorFace(it, mask) } else raw
                            PlanarUvProjector.applyIfNeeded(mirrored, o.scale, o.textures)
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
                    if (isAnimesh) {
                        avatarTracker.animeshPoseFor(animeshRootId!!)
                            ?: AvatarRig.computeAnimeshPose()
                    } else {
                        avatarTracker.poseFor(ownerAv!!.localId) ?: AvatarRig.computePose(ownerAv.scale.z)
                    }
                val initialPoseRev =
                    if (isAnimesh) {
                        avatarTracker.animeshPoseRevision(animeshRootId!!)
                    } else {
                        avatarTracker.stateFor(ownerAv!!.localId)?.poseRevision ?: -1L
                    }

                val bufs: List<GlesMeshBuffer>
                var faceActiveJoints: List<IntArray?>? = null
                var faceBoneCounts: IntArray? = null
                var cpuSkinningFaces: List<MeshFace?>? = null
                var effectiveBoneCount = 0
                var ownsFaces = true

                if (useDirectGpu) {
                    val cacheKey = GlesRiggedMeshCacheKey(
                        assetId = s.assetId,
                        lod = chosenLod,
                        maxBoneIndex = boneCount - 1,
                        maxBonesLimit = maxBonesSupported,
                        isEs3 = isEs3,
                    )
                    bufs = riggedMeshCache.getOrPut(cacheKey) {
                        uploadRiggedShared(s.assetId, chosenLod, decoded.faces, boneCount - 1, maxBonesSupported, isEs3)
                    } ?: emptyList()
                    effectiveBoneCount = boneCount
                    ownsFaces = false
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
                        val cacheKey = GlesRiggedMeshCacheKey(
                            assetId = s.assetId,
                            lod = chosenLod,
                            maxBoneIndex = maxCompactedIdx,
                            maxBonesLimit = maxBonesSupported,
                            isEs3 = isEs3,
                        )
                        val cachedBufs = riggedMeshCache[cacheKey]
                        val cachedActiveJoints = riggedCompactedActiveJoints[cacheKey]
                        val activeList: List<IntArray?>
                        if (cachedBufs != null && cachedActiveJoints != null && cachedActiveJoints.size == cachedBufs.size) {
                            bufs = cachedBufs
                            activeList = cachedActiveJoints
                        } else {
                            bufs =
                                uploadRiggedShared(
                                    assetId = s.assetId,
                                    lod = chosenLod,
                                    faces = compactedFaces.map { it.face },
                                    maxBoneIndex = maxCompactedIdx,
                                    maxBonesLimit = maxBonesSupported,
                                    isEs3 = isEs3,
                                )
                            activeList =
                                bufs.map { b ->
                                    compactedFaces
                                        .firstOrNull { it.face.faceIndex == b.faceIndex }
                                        ?.activeJointIndices
                                }
                            if (bufs.isNotEmpty()) {
                                riggedMeshCache[cacheKey] = bufs
                                riggedCompactedActiveJoints[cacheKey] = activeList
                            }
                        }
                        faceActiveJoints = activeList
                        faceBoneCounts = IntArray(bufs.size) { idx -> activeList[idx]?.size ?: 0 }
                        effectiveBoneCount = faceBoneCounts.maxOrNull() ?: 0
                        ownsFaces = false
                    } else if (compacted.any { it != null }) {
                        val pal = MeshSkinner.palette(skin, initialPose)
                        val builtBufs = ArrayList<GlesMeshBuffer>(decoded.faces.size)
                        val activeList = ArrayList<IntArray?>(decoded.faces.size)
                        val cpuFaces = ArrayList<MeshFace?>(decoded.faces.size)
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
                                cpuFaces += if (comp != null) null else decoded.faces[idx]
                            }
                        }
                        bufs = builtBufs
                        faceActiveJoints = activeList
                        faceBoneCounts = IntArray(builtBufs.size) { idx -> activeList[idx]?.size ?: 0 }
                        cpuSkinningFaces = selectGlesCpuSkinningFaces(cpuFaces)
                        effectiveBoneCount = faceBoneCounts.maxOrNull() ?: 0
                    } else {
                        val pal = MeshSkinner.palette(skin, initialPose)
                        val builtBufs = ArrayList<GlesMeshBuffer>(decoded.faces.size)
                        val cpuFaces = ArrayList<MeshFace?>(decoded.faces.size)
                        for (face in decoded.faces) {
                            val uploaded =
                                GlesGeometryBuilder.uploadStatic(
                                    MeshSkinner.skinFace(face, skin, initialPose, pal),
                                    dynamicUsage = true,
                                    isEs3 = isEs3,
                                )
                            if (uploaded != null) {
                                builtBufs += uploaded
                                cpuFaces += face
                            }
                        }
                        bufs = builtBufs
                        cpuSkinningFaces = selectGlesCpuSkinningFaces(cpuFaces)
                    }
                } else {
                    val pal = MeshSkinner.palette(skin, initialPose)
                    val builtBufs = ArrayList<GlesMeshBuffer>(decoded.faces.size)
                    val cpuFaces = ArrayList<MeshFace?>(decoded.faces.size)
                    for (face in decoded.faces) {
                        val uploaded =
                            GlesGeometryBuilder.uploadStatic(
                                MeshSkinner.skinFace(face, skin, initialPose, pal),
                                dynamicUsage = true,
                                isEs3 = isEs3,
                            )
                        if (uploaded != null) {
                            builtBufs += uploaded
                            cpuFaces += face
                        }
                    }
                    bufs = builtBufs
                    cpuSkinningFaces = selectGlesCpuSkinningFaces(cpuFaces)
                }
                if (bufs.isEmpty()) return null
                val hasGpuSkinnedFace = bufs.any { it.isRigged }
                val jointBounds = decoded.jointBounds
                val initialHalfExtents = computeGlesInitialPosedHalfExtents(
                    jointBounds = jointBounds,
                    skin = skin,
                    pose = initialPose,
                    flattenBonePalette = { sk, p ->
                        avatarTracker.flattenBonePalette(sk, p, initialPaletteScratch).also { initialPaletteScratch = it }
                    },
                    boundsScratch = posedBoundsScratch,
                )
                return GlesDrawnObject(
                    localId = o.localId,
                    signature = sig,
                    faces = bufs,
                    apps = bufs.map { o.textures?.face(it.faceIndex) },
                    ownsFaces = ownsFaces,
                    isRiggedAttachment = ownerAv != null && !isAnimesh,
                    isAnimesh = isAnimesh,
                    animeshRootLocalId = animeshRootId,
                    ownerAvatarLocalId = ownerAv?.localId,
                    riggedSkin = skin,
                    jointBounds = jointBounds,
                    cpuSkinningFaces = cpuSkinningFaces,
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
                    localHalfExtents = initialHalfExtents,
                ).also { drawnObj ->
                    if (hasGpuSkinnedFace) {
                        val _ = updateRiggedPose(drawnObj, skin, initialPose, null)
                    }
                    drawnObj.appliedPoseRevision = initialPoseRev
                }
            }
            val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
            val bufs =
                uploadCachedMesh(s.assetId, chosenLod, mask, planarKey, isEs3) {
                    val mirrored = if (mask != 0) decoded.faces.map { Geometry.mirrorFace(it, mask) } else decoded.faces
                    PlanarUvProjector.applyIfNeeded(mirrored, o.scale, o.textures)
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
            val gridSize = MeshLod.sculptGridForLodName(lod)
            val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
            val key = SharedGeometryKey.Sculpt(s.assetId, s.type, mask, gridSize, planarKey)
            val bufs =
                sculptCache[key] ?: uploadFromSharedOrBuild(key, isEs3) {
                    if (!sculpts.request(s.assetId)) return@uploadFromSharedOrBuild null
                    val img = sculpts.peek(s.assetId) ?: return@uploadFromSharedOrBuild null
                    val built = Sculpt.build(img, s.type, maxGrid = gridSize)
                    val mirrored = listOf(if (mask != 0) Geometry.mirrorFace(built, mask) else built)
                    PlanarUvProjector.applyIfNeeded(mirrored, o.scale, o.textures)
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
                meshLod = lod,
                geometryKind = "Sculpt",
            )
        }

        if (PCode.isFoliage(o.pcode)) {
            val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
            val detailTier = MeshLod.detailFromName(lod) ?: 3
            val species = FoliageMeshGenerator.normalizedSpeciesId(o.pcode, o.treeSpecies)
            val terrainKey = FoliageMeshGenerator.terrainConformanceKey(o, session.heightmap)
            val sharedKey = SharedGeometryKey.Foliage(o.pcode, species, detailTier, mask, terrainKey)
            val bufs =
                foliageCache[sharedKey] ?: uploadFromSharedOrBuild(sharedKey, isEs3) {
                    val raw = FoliageMeshGenerator.build(o, detailTier = detailTier, heightmap = session.heightmap)
                    if (raw.isEmpty()) {
                        null
                    } else if (mask != 0) {
                        raw.map { Geometry.mirrorFace(it, mask) }
                    } else {
                        raw
                    }
                }?.also { foliageCache[sharedKey] = it } ?: return null
            if (bufs.isEmpty()) return null
            return GlesDrawnObject(
                localId = o.localId,
                signature = sig,
                faces = bufs,
                apps = bufs.map { FoliageMeshGenerator.defaultFaceAppearance(o, it.faceIndex) },
                ownsFaces = false,
                ownerAvatarLocalId = ownerAv?.localId,
                isBodyAttachment = attachRoot != null,
                isSelfAttachment = isSelfAtt,
                attachmentPointName = attName,
                meshLod = lod,
                geometryKind = if (o.isTree) "Tree" else "Grass",
            )
        }

        if (o.pcode != PCode.PRIM) return null
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        val detail = MeshLod.primDetailForLodName(lod)
        val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
        if (o.flexible != null) {
            val flexKey = SharedGeometryKey.Prim(o.params, mask, detail, planarKey)
            val baseFaces =
                sharedPool.getOrPutFaces(flexKey) {
                    PlanarUvProjector.applyIfNeeded(
                        PrimVolume.build(o.params, detail = detail).faces.map { if (mask != 0) Geometry.mirrorFace(it, mask) else it },
                        o.scale,
                        o.textures,
                    )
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
                meshLod = lod,
                geometryKind = "Prim",
            )
        }

        val cacheKey = PrimCacheKey(o.params, mask, detail, planarKey)
        val bufs =
            primCache[cacheKey] ?: uploadFromSharedOrBuild(SharedGeometryKey.Prim(o.params, mask, detail, planarKey), isEs3) {
                PlanarUvProjector.applyIfNeeded(
                    PrimVolume.build(o.params, detail = detail).faces.map { if (mask != 0) Geometry.mirrorFace(it, mask) else it },
                    o.scale,
                    o.textures,
                )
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
            meshLod = lod,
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
        planarKey: PlanarUvCacheKey?,
        isEs3: Boolean,
        cpuFacesProvider: () -> List<MeshFace>?,
    ): List<GlesMeshBuffer>? {
        val key = MeshCacheKey(assetId, lod, mask, planarKey)
        meshCache[key]?.let { return it }
        val uploaded =
            uploadFromSharedOrBuild(SharedGeometryKey.Mesh(assetId, lod, mask, planarKey), isEs3, cpuFacesProvider)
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
        rawFaces: List<MeshFace?>?,
    ): Boolean = updateGlesRiggedPoseInPlace(
        d = d,
        skin = skin,
        pose = pose,
        rawFaces = rawFaces,
        flattenBonePalette = avatarTracker::flattenBonePalette,
        boundsScratch = posedBoundsScratch,
        updateStaticVertices = { buf, face ->
            val _ = GlesGeometryBuilder.updateStaticVertices(
                buf,
                face,
                scratchPool = sharedPool.geometryScratchPool,
            )
        },
        cpuSkinScratch = cpuSkinScratch,
        updateStaticVerticesRaw = glesFlexiVertexUploader,
    )

    private fun updateObjectTransform(
        d: GlesDrawnObject,
        o: SimObject,
        pos: Vec3,
        rot: Quat,
        ownerAv: SimObject?,
        attachRoot: SimObject?,
    ) {
        updateGlesObjectTransform(
            d = d,
            o = o,
            pos = pos,
            rot = rot,
            ownerAv = ownerAv,
            attachRoot = attachRoot,
            avatarTracker = avatarTracker,
            scene = session.scene,
            attachmentScratch = attachmentTransformScratch,
            txScratch = scratchTx,
        )
    }

    private fun stepDynamicGeometry(
        dt: Float,
        nowNanos: Long,
        skinDistances: WorldRenderOptimization.AvatarSkinDistances = resolveAvatarSkinDistances(),
    ) {
        val effectsBudget = resolveEffectsBudget()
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
                    val _ = GlesGeometryBuilder.updateStaticVertices(
                        buf,
                        face,
                        scratchPool = sharedPool.geometryScratchPool,
                    )
                },
                camPos = camPos,
                maxSkinDistance = skinDistances.cpuDistanceMeters,
                maxGpuSkinDistance = skinDistances.gpuDistanceMeters,
                frustumCuller = frustumCuller,
                frameIndex = flexiFrameCounter++,
                flexiStepDivisor = effectsBudget.flexiStepDivisor,
                maxFlexiDistance = effectsBudget.maxFlexiDistanceMeters,
                flexiScratch = flexiScratch,
                updateStaticVerticesRaw = glesFlexiVertexUploader,
                ownerTransformCache = ownerTransformCache,
                onDynamicShadowMotion = markSunShadowSceneMotionDirty,
                windDir = SharedFlexiblePrimPolicy.resolveWorldWindDir(latestWeatherFrame),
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
        fun interface FlexiVertexUploader {
            fun upload(
                buffer: GlesMeshBuffer,
                vertexCount: Int,
                positions: FloatArray,
                normals: FloatArray,
                uvs: FloatArray,
                boundsMinMax: FloatArray,
            )
        }

        /** Match Filament `WorldRenderer.AVATAR_SKIN_DISTANCE` / `AVATAR_GPU_SKIN_DISTANCE`. */
        const val AVATAR_SKIN_DISTANCE = 48f
        const val AVATAR_GPU_SKIN_DISTANCE = 96f

        fun resolveAvatarSkinDistances(
            deviceTier: DeviceTier = DeviceTier.STANDARD,
            budgetTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled: Boolean = false,
            drawDistanceMeters: Float = WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS,
        ): WorldRenderOptimization.AvatarSkinDistances = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = deviceTier,
            budgetTier = budgetTier,
            batterySaverEnabled = batterySaverEnabled,
            drawDistanceMeters = drawDistanceMeters,
            baseCpuDistanceMeters = AVATAR_SKIN_DISTANCE,
            baseGpuDistanceMeters = AVATAR_GPU_SKIN_DISTANCE,
        )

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
            updateRiggedPose: (GlesDrawnObject, LlMesh.MeshSkin, AvatarPose, List<MeshFace?>?) -> Boolean,
            updateStaticVertices: (GlesMeshBuffer, MeshFace) -> Unit,
            camPos: FloatArray? = null,
            maxSkinDistance: Float = AVATAR_SKIN_DISTANCE,
            maxGpuSkinDistance: Float = AVATAR_GPU_SKIN_DISTANCE,
            frustumCuller: FrustumCuller? = null,
            frameIndex: Long = 0L,
            flexiStepDivisor: Int = SharedFlexiblePrimPolicy.FULL_STEP_DIVISOR,
            maxFlexiDistance: Float = SharedFlexiblePrimPolicy.MAX_FLEXI_DISTANCE_METERS,
            flexiScratch: FlexiScratchBuffers? = null,
            updateStaticVerticesRaw: FlexiVertexUploader? = null,
            ownerTransformCache: SharedAvatarPoseCoordinator.OwnerTransformCache? = null,
            onDynamicShadowMotion: (() -> Unit)? = null,
            windDir: Vec3 = FlexibleParams.DEFAULT_WIND_DIR,
        ): Boolean {
            var drawCacheInvalidated = false
            val maxSkinD2 = maxSkinDistance * maxSkinDistance
            val maxGpuSkinD2 = maxGpuSkinDistance * maxGpuSkinDistance
            val ownerCache = ownerTransformCache ?: SharedAvatarPoseCoordinator.OwnerTransformCache()
            ownerCache.beginFrame()

            fun isWithinReskinDistance(
                worldPos: Vec3,
                isGpuSkinned: Boolean,
            ): Boolean {
                if (camPos == null || camPos.size < 3) return true
                val dx = worldPos.x - camPos[0]
                val dy = worldPos.y - camPos[1]
                val dz = worldPos.z - camPos[2]
                val limitD2 = if (isGpuSkinned) maxGpuSkinD2 else maxSkinD2
                return dx * dx + dy * dy + dz * dz <= limitD2
            }

            fun reskinRiggedIfNeeded(
                d: GlesDrawnObject,
                ownerLocalId: Long,
                isAnimesh: Boolean,
                worldPos: Vec3,
            ) {
                if (!isWithinReskinDistance(worldPos, d.isGpuSkinned)) return
                val skin = d.riggedSkin ?: return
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
                    if (updateRiggedPose(d, skin, pose, d.cpuSkinningFaces)) {
                        drawCacheInvalidated = true
                    }
                    d.appliedPoseRevision = poseRevision
                    onDynamicShadowMotion?.invoke()
                }
            }

            for (localId in animatedDrawnIds) {
                val d = drawn[localId] ?: continue
                val o = scene.get(localId) ?: continue
                if (o.isAvatar) {
                    val ownerEntry = ownerCache.resolve(localId, scene, avatarTracker, nowNanos)
                    if (ownerEntry != null) {
                        updateObjectTransform(d, o, ownerEntry.worldPos, ownerEntry.worldRot, null, null)
                    }
                    val st = avatarTracker.stateFor(localId) ?: continue
                    if (d.appliedJellyDoll != st.jellyDolled) {
                        d.appliedJellyDoll = st.jellyDolled
                        drawCacheInvalidated = true
                        onDynamicShadowMotion?.invoke()
                    }
                    val worldPos = ownerEntry?.worldPos ?: d.worldCenterPos
                    if (d.appliedPoseRevision >= 0L &&
                        (st.jellyDolled || (!d.isSelfAvatar && !isWithinReskinDistance(worldPos, d.isGpuSkinned)))
                    ) {
                        continue
                    }
                    if (d.appliedPoseRevision != st.poseRevision) {
                        if (d.isGpuSkinned) {
                            if (updateRiggedPose(d, AvatarBodyMesh.SKIN, st.pose, null)) {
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
                        onDynamicShadowMotion?.invoke()
                    }
                } else if (d.isAnimesh && d.riggedSkin != null) {
                    val animeshRootId = d.animeshRootLocalId ?: localId
                    if (d.isBodyAttachment && d.ownerAvatarLocalId != null) {
                        val ownerEntry = ownerCache.resolve(d.ownerAvatarLocalId, scene, avatarTracker, nowNanos)
                        val attachRoot = scene.attachmentRoot(o)
                        val ownerAv = ownerEntry?.avatar
                        if (ownerEntry != null && ownerAv != null && attachRoot != null) {
                            val attachSig = SharedAvatarPoseCoordinator.attachmentTransformSignature(
                                avatar = ownerAv,
                                avatarWorldPos = ownerEntry.worldPos,
                                avatarWorldRot = ownerEntry.worldRot,
                                ownerPoseRevision = ownerEntry.poseRevision,
                                attachRoot = attachRoot,
                                member = o,
                                scene = scene,
                                isRigged = false,
                                isAnimesh = true,
                            )
                            if (attachSig == SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE ||
                                d.appliedAttachmentTransformSignature != attachSig
                            ) {
                                updateObjectTransform(d, o, ownerEntry.worldPos, ownerEntry.worldRot, ownerAv, attachRoot)
                                if (attachSig != SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                                    d.appliedAttachmentTransformSignature = attachSig
                                }
                            }
                            reskinRiggedIfNeeded(d, animeshRootId, isAnimesh = true, d.worldCenterPos)
                        }
                    } else {
                        val poseRoot = scene.get(animeshRootId) ?: o
                        val wt = scene.interpolatedWorldTransform(poseRoot, nowNanos)
                        if (wt != null) {
                            if (animeshRootId != localId) {
                                updateObjectTransform(d, o, wt.first, wt.second, null, null)
                            }
                            reskinRiggedIfNeeded(d, animeshRootId, isAnimesh = true, wt.first)
                        }
                    }
                } else if (d.isBodyAttachment && d.ownerAvatarLocalId != null) {
                    val ownerEntry = ownerCache.resolve(d.ownerAvatarLocalId, scene, avatarTracker, nowNanos)
                    val attachRoot = scene.attachmentRoot(o)
                    val ownerAv = ownerEntry?.avatar
                    if (ownerEntry != null && ownerAv != null && attachRoot != null) {
                        val attachSig = SharedAvatarPoseCoordinator.attachmentTransformSignature(
                            avatar = ownerAv,
                            avatarWorldPos = ownerEntry.worldPos,
                            avatarWorldRot = ownerEntry.worldRot,
                            ownerPoseRevision = ownerEntry.poseRevision,
                            attachRoot = attachRoot,
                            member = o,
                            scene = scene,
                            isRigged = d.isRiggedAttachment,
                        )
                        if (attachSig == SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE ||
                            d.appliedAttachmentTransformSignature != attachSig
                        ) {
                            updateObjectTransform(d, o, ownerEntry.worldPos, ownerEntry.worldRot, ownerAv, attachRoot)
                            if (attachSig != SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                                d.appliedAttachmentTransformSignature = attachSig
                            }
                        }
                    }
                    if (d.isRiggedAttachment && d.riggedSkin != null && ownerEntry != null) {
                        reskinRiggedIfNeeded(d, d.ownerAvatarLocalId, isAnimesh = false, ownerEntry.worldPos)
                    }
                }
            }

            if (dt > 0f && flexDrawnIds.isNotEmpty()) {
                val hasCam = camPos != null && camPos.size >= 3
                val camX = if (hasCam) camPos[0] else 0f
                val camY = if (hasCam) camPos[1] else 0f
                val camZ = if (hasCam) camPos[2] else 0f
                for (localId in flexDrawnIds) {
                    val d = drawn[localId] ?: continue
                    val baseFlex = d.baseFlexMesh ?: continue
                    val o = scene.get(localId) ?: continue
                    val flex = o.flexible ?: continue
                    val shouldUpdate = if (hasCam) {
                        SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                            localId = localId,
                            worldCenterPos = d.worldCenterPos,
                            worldHalfExtents = d.worldHalfExtents,
                            scale = d.appliedScale,
                            flex = flex,
                            camX = camX,
                            camY = camY,
                            camZ = camZ,
                            frustumCuller = frustumCuller,
                            frameIndex = frameIndex,
                            stepDivisor = flexiStepDivisor,
                            maxDistanceMeters = maxFlexiDistance,
                        )
                    } else {
                        SharedFlexiblePrimPolicy.shouldStepOnFrame(localId, frameIndex, flexiStepDivisor)
                    }
                    if (!shouldUpdate) continue
                    onDynamicShadowMotion?.invoke()
                    for (i in d.faces.indices) {
                        if (i < baseFlex.size) {
                            val baseFace = baseFlex[i]
                            if (flexiScratch != null && updateStaticVerticesRaw != null) {
                                val n = baseFace.vertexCount
                                if (n > 0) {
                                    flexiScratch.ensureCapacity(n)
                                    val written = flex.deformFaceInto(
                                        baseFace,
                                        elapsedSeconds,
                                        flexiScratch.positions,
                                        flexiScratch.normals,
                                        windDir = windDir,
                                        worldRot = d.worldCenterRot,
                                    )
                                    updateStaticVerticesRaw.upload(
                                        d.faces[i],
                                        written,
                                        flexiScratch.positions,
                                        flexiScratch.normals,
                                        baseFace.uvs,
                                        flexiScratch.boundsMinMax,
                                    )
                                }
                            } else {
                                val deformed = flex.deformFace(
                                    baseFlex[i],
                                    elapsedSeconds,
                                    windDir = windDir,
                                    worldRot = d.worldCenterRot,
                                )
                                updateStaticVertices(d.faces[i], deformed)
                            }
                        }
                    }
                }
            }

            return drawCacheInvalidated
        }
    }

    private fun syncLights(eye: Vec3) {
        val entries = ArrayList<GlesLightSceneEntry>()
        for (o in session.scene.lightObjects()) {
            val l = o.light ?: continue
            val wt = session.scene.worldTransform(o) ?: continue
            entries += GlesLightSceneEntry(
                localId = o.localId,
                position = wt.first,
                rotation = wt.second,
                scale = o.scale,
                light = l,
                lightImage = o.lightImage,
            )
        }
        val effectsBudget = resolveEffectsBudget()
        val maxLights = effectsBudget.maxGlesLocalLights.coerceAtMost(
            GlesShaderCatalog.MAX_POINT_LIGHTS,
        )
        // Client-only studio portrait light, resolved exactly as the
        // Filament renderer resolves it (same placement, color
        // temperature and thermal cap); it reserves one point-light
        // slot ahead of prim lights. A zero light budget emits no
        // studio light and must not claim a thermal cap.
        val pose = lastCameraPose
        val resolvedStudio = if (maxLights > 0) {
            StudioLight.resolve(
                state = cinematicLook.studioLight,
                eye = pose.eye,
                forward = pose.center - pose.eye,
                up = pose.up,
                thermalThrottling = appliedThermalTier != ThermalHeadroomTier.NORMAL,
            )
        } else {
            null
        }
        _studioLightThermalCapActive.value = resolvedStudio?.thermallyCapped == true
        val texCache = textures
        val resolvedProjectors =
            resolveGlesSpotProjectors(
                entries = entries,
                eye = eye,
                effectsBudget = effectsBudget,
                isEs3 = glContext.isEs3,
                resolveTexture = { texId ->
                    val resident = texCache?.peekResident(texId, allowCompactRgb565 = false)
                    if (resident != null && resident.glId != 0 && resident.width > 0) {
                        GlesProjectorTextureHandle(
                            glId = resident.glId,
                            width = resident.width,
                            flipY = resident.isTopDown,
                        )
                    } else {
                        null
                    }
                },
            )
        if (texCache != null && effectsBudget.allowProjectorPrefetch) {
            for (texId in resolvedProjectors.prefetchTextureIds) {
                val _ = texCache.get(texId, highPriority = false, allowCompactRgb565 = false)
            }
        }
        val candidates = ArrayList<Pair<Long, GlesLightUniform>>(entries.size)
        for (entry in entries) {
            val l = entry.light
            if (l.radius <= 0.05f || l.intensity <= 0.01f) continue
            if (entry.localId in resolvedProjectors.activeLocalIds) continue
            candidates += entry.localId to
                GlesLightUniform(
                    x = entry.position.x,
                    y = entry.position.y,
                    z = entry.position.z,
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
                maxLights = if (resolvedStudio != null) (maxLights - 1).coerceAtLeast(0) else maxLights,
                maxRangeMeters = effectsBudget.maxLightRangeMeters,
                idOf = { it.first },
                posOf = { Vec3(it.second.x, it.second.y, it.second.z) },
                radiusOf = { it.second.radius },
                intensityOf = { it.second.intensity },
            )
        activeLights.clear()
        activeLights += mergeGlesStudioLight(
            selected = selected.map { it.second },
            studio = resolvedStudio?.let { glesStudioLightUniform(it) },
            maxLights = maxLights,
        )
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
        activeProjectors.clear()
        activeProjectors += resolvedProjectors.projectors
        projectorUniformBuffers.pack(activeProjectors)
    }

    private fun syncWaterPrims(nowMs: Long) {
        val prevHidden = waterHiddenLocalIds
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        if (!effectiveFilter.showWater || effectiveFilter.isolatedLocalId != null) {
            waterPrimSyncCache.clear()
            waterPrimRenderer.sync(emptyList(), isEs3 = glContext.isEs3)
            waterHiddenLocalIds = emptySet()
            if (prevHidden.isNotEmpty()) retainedDrawCache.invalidate()
            return
        }
        val waterMap = session.waterPrims.value
        val result = waterPrimSyncCache.reconcile(
            nowMs = nowMs,
            waterPrims = waterMap,
            scene = session.scene,
            structuralVersion = session.scene.structuralVersion,
            meshDecodeVersion = meshes.decodeCompletionVersion,
            sculptDecodeVersion = sculpts.completionVersion,
            eepWater = latestEnvSample.water,
            eye = lastCameraPose.eye,
            drawDistanceMeters = effectiveDrawDistanceMeters(),
            lodFactor = lodFactor,
            deviceTier = deviceTier,
            budgetTier = currentBudget.tier,
            batterySaver = effectiveBatterySaver,
            resolveAssetFaces = ::cpuFacesForPick,
        )
        when (result) {
            SharedWaterPrimSyncCache.ReconcileResult.Throttled -> return

            is SharedWaterPrimSyncCache.ReconcileResult.Updated -> {
                val entries = ArrayList<GlesWaterPrimRenderer.Entry>(result.waterEntries.size)
                for (planned in result.waterEntries) {
                    entries += GlesWaterPrimRenderer.Entry(
                        plan = planned.plan,
                        geometry = planned.geometry,
                        rotation = planned.rotation,
                        walls = planned.walls,
                    )
                }
                waterPrimRenderer.sync(entries, isEs3 = glContext.isEs3)
                waterHiddenLocalIds = result.hiddenLocalIds
                if (result.hiddenLocalIds != prevHidden) retainedDrawCache.invalidate()
            }
        }
    }

    private val particleBatches = HashMap<Pair<UUID, Boolean>, ArrayList<ParticleSprite>>()

    private fun stepParticles(dt: Float) {
        val effectsBudget = resolveEffectsBudget()
        val effectiveMaxParticles = if (griefPanicShieldActive) 0 else effectsBudget.maxParticles
        val effectiveFilter =
            resolveEffectiveGlesRenderFilter(renderDebugFilter, cinematicLook.isolateSelfOnly, ownLocalId)
        val particleEye = activeFrameCubemapToken.pose?.eye ?: Vec3(camPos[0], camPos[1], camPos[2])
        val result = particleStepCoordinator.step(
            dt = dt,
            scene = session.scene,
            camX = particleEye.x,
            camY = particleEye.y,
            camZ = particleEye.z,
            drawDistanceMeters = effectiveDrawDistanceMeters(),
            filter = effectiveFilter,
            isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            maxParticles = effectiveMaxParticles,
            particleStepDivisor = effectsBudget.particleStepDivisor,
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
            griefGuard = griefGuard,
        )
        if (particleBatches.isNotEmpty()) {
            sharedPool.pumpAsyncStreams(textureFetcher)
            textures?.drainPriorityQueueAndCollectUploaded(maxItems = 4)
        }
        stats = stats.copy(particles = result.totalSprites)
    }

    private fun renderFrame(frameTimeNanos: Long) {
        val lib = shaders ?: return
        val activeShadowDetail = shadowDetail
        lib.beginFrame(GlesShaderLibrary.DEFAULT_FRAME_COMPILE_BUDGET)
        lib.updateWarmupPolicy(deviceTier = deviceTier, shadowDetail = activeShadowDetail)
        val tex = textures ?: return
        val env = envPasses ?: return
        val post = postBloomPass
        val aurora = latestAuroraFrame

        sharedPool.pumpAsyncStreams(textureFetcher)
        val preUploaded = tex.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
        val textureUpdateRequiresRebuild =
            if (preUploaded.isNotEmpty()) {
                hudPass?.markTexturesDirty()
                val luminanceBumpUploaded = pendingLuminanceBumpIds.any { it in preUploaded }
                val rebindNeedsRebuild = retainedDrawCache.applyUploadedTextures(
                    uploadedIds = preUploaded,
                    resolveBinding = { id, slot -> resolveResidentTextureBinding(tex, id, slot) },
                    onItemBecameTransparent = { id -> drawn[id]?.hasTransparentFace = true },
                )
                luminanceBumpUploaded || rebindNeedsRebuild
            } else {
                false
            }
        val matVersion = materialFetcher?.completionVersion ?: 0L
        val legacyMatVersion = legacyMaterialFetcher?.completionVersion ?: 0L
        if (shouldInvalidateDrawCacheForTextures(
                textureUpdateRequiresRebuild = textureUpdateRequiresRebuild,
                hasPendingDrawTextures = hasPendingDrawTextures,
                materialVersion = matVersion,
                lastMaterialVersion = lastMaterialCompletionVersion,
                legacyMaterialVersion = legacyMatVersion,
                lastLegacyMaterialVersion = lastLegacyMaterialCompletionVersion,
            )
        ) {
            retainedDrawCache.invalidate()
        }
        lastMaterialCompletionVersion = matVersion
        lastLegacyMaterialCompletionVersion = legacyMatVersion
        val currentHighlightTransparent = renderDebugFilter.highlightTransparent
        if (currentHighlightTransparent != lastHighlightTransparent) {
            lastHighlightTransparent = currentHighlightTransparent
            retainedDrawCache.invalidate()
        }
        val currentSecondaryMapsAllowed = currentBudget.allowSecondaryMaterialMaps
        if (currentSecondaryMapsAllowed != lastSecondaryMapsAllowed) {
            lastSecondaryMapsAllowed = currentSecondaryMapsAllowed
            retainedDrawCache.invalidate()
        }
        val currentPbrMaterialsEnabled = pbrMaterialsEnabled
        if (currentPbrMaterialsEnabled != lastPbrMaterialsEnabled) {
            lastPbrMaterialsEnabled = currentPbrMaterialsEnabled
            retainedDrawCache.invalidate()
            hudPass?.pbrMaterialsEnabled = currentPbrMaterialsEnabled
            hudPass?.markTexturesDirty()
        }
        val drawListStartNs = System.nanoTime()

        @Suppress("ktlint:standard:multiline-expression-wrapping")
        val buckets = retainedDrawCache.getOrRebuild(
            sceneVersion = session.scene.structuralVersion,
            glowOn = glowOn,
            camX = camPos[0],
            camY = camPos[1],
            camZ = camPos[2],
            hasPendingTextures = glesDrawCacheHasPendingWork(
                hasPendingDrawTextures = hasPendingDrawTextures,
                hasLoadingOrRevealingAvatars = avatarRevealCoordinator.hasLoadingOrRevealingAvatars(),
            ),
        ) {
            isBuildingDrawItems = true
            try {
                val pending =
                    buildDrawItemsSinglePassWithPostUploadPatch(
                        scratchItems = scratchDrawItems,
                        buildDrawItems = { buildDrawItems(tex) },
                        canAcceptForegroundUpload = tex::canAcceptForegroundUpload,
                        drainPostUploads = {
                            sharedPool.pumpAsyncStreams(textureFetcher)
                            val postUploaded = tex.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
                            if (postUploaded.isNotEmpty() && pendingLuminanceBumpIds.any { it in postUploaded }) {
                                retainedDrawCache.invalidate()
                            }
                            postUploaded
                        },
                        resolveBinding = { id, slot -> resolveResidentTextureBinding(tex, id, slot) },
                        onItemBecameTransparent = { id -> drawn[id]?.hasTransparentFace = true },
                        onRequiresNextFrameRebuild = { retainedDrawCache.invalidate() },
                    )
                hasPendingDrawTextures = pending || tex.uploadsDeferredThisFrame
                scratchDrawItems
            } finally {
                isBuildingDrawItems = false
            }
        }
        frameSyncPhaseNs += (System.nanoTime() - drawListStartNs).coerceAtLeast(0L)
        var drawCallsThisFrame = buckets.opaque.size + buckets.transparent.size
        var trisThisFrame = 0
        for (i in 0 until buckets.opaque.size) {
            trisThisFrame += buckets.opaque[i].mesh.indexCount / 3
        }
        for (i in 0 until buckets.transparent.size) {
            trisThisFrame += buckets.transparent[i].mesh.indexCount / 3
        }
        lastFrameDrawCalls = drawCallsThisFrame
        lastFrameTriangleCount = trisThisFrame

        val lookSnap = cinematicLook
        val grade = CinematicLook.resolve(lookSnap)
        val effectiveFilter = resolveEffectiveGlesRenderFilter(renderDebugFilter, lookSnap.isolateSelfOnly, ownLocalId)
        val studioOverride = lookSnap.studioBackdrop.overridesWorldSky
        val clearRgb = resolveGlesClearColor(lookSnap.studioBackdrop, lighting.sky)

        val shadowPrograms = resolveGlesSunShadowPrograms(
            lib = lib,
            isEs3 = glContext.isEs3,
            shadowDetail = activeShadowDetail,
            batterySaverEnabled = effectiveBatterySaver,
            sunCascadeReduction = currentBudget.sunCascadeReduction,
            gpuOverloaded = framePacing.isGpuOverloaded,
            deviceTier = deviceTier,
        )
        env.renderSunShadowMap(
            depthProgram = shadowPrograms.depth,
            riggedDepthProgram = shadowPrograms.riggedDepth,
            maskedDepthProgram = shadowPrograms.maskedDepth,
            maskedRiggedDepthProgram = shadowPrograms.maskedRiggedDepth,
            whiteTextureId = tex.whiteTextureId,
            elapsedSeconds = elapsedSeconds,
            uniformBuffers = uniformBuffers,
            uboReady = glContext.isEs3 && uniformBuffers.isReady,
            opaqueItems = buckets.opaque,
            lighting = lighting,
            focusPos = lastCameraPose.center,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            shadowDetail = activeShadowDetail,
            shadowResolutionScale = shadowResolutionScale,
            batterySaverEnabled = effectiveBatterySaver,
            renderTerrain = effectiveFilter.showTerrain && effectiveFilter.isolatedLocalId == null,
            sunCascadeReduction = currentBudget.sunCascadeReduction,
            gpuOverloaded = framePacing.isGpuOverloaded,
            deviceTier = deviceTier,
            structuralVersion = session.scene.structuralVersion,
            hasDynamicSceneMotion = sunShadowSceneMotionDirty,
        )
        if (env.shadowRedrawnThisFrame || !env.shadowActiveThisFrame) {
            sunShadowSceneMotionDirty = false
        }

        val cubemap = activeFrameCubemapToken.pose
        val frameEffectsBudget = resolveEffectsBudget()
        val frameBeaconCuller = if (cubemap != null) null else frustumCuller
        val frameBeaconPose = cubemap ?: lastCameraPose
        val frameCategoryBeacons =
            if (effectiveFilter.hasActiveCategoryBeacons) {
                val effectiveBeaconRangeMeters =
                    minOf(effectiveFilter.beaconRangeMeters, effectiveDrawDistanceMeters()).coerceAtLeast(0f)
                categoryBeaconCollector.collect(
                    scene = session.scene,
                    cameraPosX = frameBeaconPose.eye.x,
                    cameraPosY = frameBeaconPose.eye.y,
                    cameraPosZ = frameBeaconPose.eye.z,
                    cameraLookAtX = frameBeaconPose.center.x,
                    cameraLookAtY = frameBeaconPose.center.y,
                    cameraLookAtZ = frameBeaconPose.center.z,
                    enabledCategoryMask = effectiveFilter.enabledBeaconCategoryMask,
                    maxRangeMeters = effectiveBeaconRangeMeters,
                    maxBeacons = frameEffectsBudget.maxCategoryBeacons,
                    refreshIntervalNs = frameEffectsBudget.categoryBeaconRefreshIntervalNs,
                    nowNanos = lastFrameNanos,
                    frustumCuller = frameBeaconCuller,
                    columnHeightMeters = CATEGORY_BEACON_HEIGHT_METERS,
                    columnHalfWidthMeters = effectiveFilter.beaconWidthMeters,
                )
            } else {
                categoryBeaconCollector.clear()
                emptyList()
            }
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
                categoryBeacons = frameCategoryBeacons,
                allowScreenSpaceOverlays = false,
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
                categoryBeacons = frameCategoryBeacons,
                allowScreenSpaceOverlays = false,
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
                categoryBeacons = frameCategoryBeacons,
                allowScreenSpaceOverlays = false,
            )
        } else {
            if (lastStereoEyes != null) {
                lastStereoEyes = null
                attachedSurface?.invalidateVirtualNodes()
            }
            val isEs3 = glContext.isEs3
            val fboBroken = post?.isFboBroken == true
            val profile = resolveActiveRenderResolutionProfile()
            val forceScaleUpdate = renderScaleDirty
            renderScaleDirty = false
            val targetScale =
                renderScaleController.update(
                    profile = profile,
                    isEs3 = isEs3,
                    fboBroken = fboBroken,
                    emaFrameTimeMs = currentBudget.emaFrameTimeMs,
                    targetFrameTimeMs = currentBudget.targetFrameTimeMs,
                    nowNanos = frameTimeNanos,
                    forceImmediate = forceScaleUpdate,
                )
            val allowOptionalPost = isGlesOptionalPostAllowed(
                batterySaverEnabled = effectiveBatterySaver,
                deviceTier = deviceTier,
                allowOptionalPostFx = currentBudget.allowOptionalPostFx,
                gpuOverloaded = framePacing.isGpuOverloaded,
            ) && !pictureInPictureMode
            val isScaled = shouldUseGlesOffscreenScaledScene(
                isEs3 = isEs3,
                fboBroken = fboBroken,
                targetScale = targetScale,
                deviceTier = deviceTier,
                fixedSurfaceScaled = surfaceScaleState.fixedSizeApplied,
                allowOptionalPost = allowOptionalPost,
            )
            val postBloomProgram = resolveGlesOffscreenPostProgram(
                lib = lib,
                isEs3 = isEs3,
                fboBroken = fboBroken,
                bloomEnabled = aurora.bloomEnabled,
                gradeActive = grade.active,
                allowOptionalPost = allowOptionalPost,
            )
            val wantOffscreenPost = postBloomProgram != null
            val wantBloom = wantOffscreenPost && aurora.bloomEnabled
            val wantDofDepth = wantOffscreenPost && grade.dofEnabled
            val wantOffscreenScene = wantOffscreenPost || isScaled
            val (sceneW, sceneH) =
                if (wantOffscreenScene) {
                    GlesRenderScaleController.scaledDimensions(viewportWidth, viewportHeight, targetScale)
                } else {
                    viewportWidth to viewportHeight
                }
            val usingOffscreen =
                post?.beginScenePass(
                    sceneWidth = sceneW,
                    sceneHeight = sceneH,
                    wantOffscreenScene = wantOffscreenScene,
                    wantBloom = wantBloom,
                    wantDofDepth = wantDofDepth,
                    wantHdrColorTarget = wantOffscreenPost,
                ) == true
            val fixedSurfaceScaled = !usingOffscreen && surfaceScaleState.fixedSizeApplied
            val effectiveScale =
                when {
                    usingOffscreen -> targetScale

                    fixedSurfaceScaled -> resolveGlesSurfaceScale(
                        deviceTier = deviceTier,
                        batterySaverEnabled = effectiveBatterySaver,
                        pictureInPictureMode = pictureInPictureMode,
                        thermalTier = appliedThermalTier,
                    )

                    else -> 1.0f
                }
            val dynamicResActive =
                (isEs3 && post?.isFboBroken != true && profile.enabled) ||
                    (fixedSurfaceScaled && effectiveScale < 0.999f)
            syncAppliedRenderScaleStats(scale = effectiveScale, dynamicResActive = dynamicResActive)

            val renderW = if (usingOffscreen) sceneW else viewportWidth
            val renderH = if (usingOffscreen) sceneH else viewportHeight
            val usePostComposite = usingOffscreen && wantOffscreenPost
            val sceneColorSpace = GlesPostBloomPass.resolveSceneColorSpace(usePostComposite)
            val activeClearRgb =
                resolveGlesClearColor(
                    lookSnap.studioBackdrop,
                    lighting.sky,
                    linearOutput = sceneColorSpace.linearOutput,
                )

            GLES20.glClearColor(activeClearRgb[0], activeClearRgb[1], activeClearRgb[2], 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            renderWorldViewport(
                0,
                0,
                renderW,
                renderH,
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
                directToneMap = !usePostComposite,
                categoryBeacons = frameCategoryBeacons,
                allowScreenSpaceOverlays = true,
            )
            if (usePostComposite) {
                val liveDofTargetDistance = if (wantDofDepth) {
                    val cameraTargetDistance = CinematicLook.computeAutoFocusDistanceMeters(
                        pose = lastCameraPose,
                        fallbackMeters = grade.dofFocusDistanceMeters,
                    )
                    val resolvedDistance = CinematicLook.resolveLiveDofFocusDistanceMeters(
                        grade = grade,
                        cameraTargetDistanceMeters = cameraTargetDistance,
                    )
                    if (CinematicLook.shouldUpdateLiveDofFocusDistance(appliedDofFocusDistanceMeters, resolvedDistance)) {
                        appliedDofFocusDistanceMeters = resolvedDistance
                        _liveDofFocusDistanceMeters.value = resolvedDistance
                    }
                    appliedDofFocusDistanceMeters
                } else {
                    null
                }
                post.finishAndComposite(
                    program = postBloomProgram,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    frame = aurora,
                    grade = grade,
                    cameraNear = CAMERA_NEAR,
                    cameraFar = CAMERA_FAR,
                    cameraTargetDistanceMeters = liveDofTargetDistance,
                )
            } else if (usingOffscreen) {
                post.finishAndBlitToDefault(
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                )
            }
            if (!pictureInPictureMode && session.rlva.canShowHud()) {
                val hudDrawStartNs = System.nanoTime()
                val hudChanged = hudPass?.syncAndDraw(
                    program = lib[GlesShaderProgramId.HUD],
                    visibleHudIds = effectiveVisibleHudIds,
                    transformFor = ::hudTransformFor,
                    elapsedSeconds = elapsedSeconds,
                    structuralVersion = session.scene.structuralVersion,
                    hudStateRevision = multiHudState.stateRevision,
                    materialCompletionVersion = matVersion,
                    legacyMaterialCompletionVersion = legacyMatVersion,
                    mediaFrameCreated = hudMediaFrameCreatedThisFrame,
                    allowStreamPoll = hudStreamPollAllowed,
                ) == true
                frameUiPhaseNs += (System.nanoTime() - hudDrawStartNs).coerceAtLeast(0L)
                if (hudChanged) {
                    attachedSurface?.invalidateVirtualNodes()
                }
            }
            hudMediaFrameCreatedThisFrame = false
            hudStreamPollAllowed = false
        }
        if (lib.hasPendingDeferredPrograms) {
            lib.warmUpNext(GlesShaderLibrary.DEFAULT_WARMUP_PER_FRAME)
        }
        val currentMaxBones = lib.maxBonesForRiggedMesh()
        if (lastAppliedMaxBonesSupported >= 0 && currentMaxBones != lastAppliedMaxBonesSupported) {
            forceSync = true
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
        categoryBeacons: List<CategoryBeacon>,
        allowScreenSpaceOverlays: Boolean = true,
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
                fogColor = aurora.skyFogHorizonColor,
                waterHeight = lighting.waterHeight,
                fogDensity = aurora.skyFogDensity,
                fogHeightFalloff = aurora.skyFogHeightFalloff,
                bloomStrength = aurora.bloomStrength,
                toneMapEnabled = if (directToneMap) 1f else 0f,
                fogInscatter = aurora.fogInscatterColor,
                waterFogColor = lighting.fogColor,
                waterFogDensity = lighting.fogDensity,
                waterFogKS = lighting.fogKS,
                camPos = viewCamPos,
                lightCount = activeLights.size,
                lightDir = lighting.lightDir,
                lightColor = lighting.lightColor,
                ambientColor = lighting.ambient,
                lightPosRange = lightPosRangeBuf,
                lightColorInt = lightColorIntBuf,
            )
        }

        val linearSceneOutput = !directToneMap
        val shaderTimeSeconds = wrapGlesShaderTime(elapsedSeconds)

        // 1. Sky dome + night sky aurora (rotation-only view matrix)
        if (effectiveFilter.showSky && !studioOverride) {
            viewMat.copyInto(skyViewMat, destinationOffset = 0, startIndex = 0, endIndex = 16)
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
                allowAurora =
                isGlesOptionalPostAllowed(
                    batterySaverEnabled = effectiveBatterySaver,
                    deviceTier = deviceTier,
                    allowOptionalPostFx = currentBudget.allowOptionalPostFx,
                    gpuOverloaded = framePacing.isGpuOverloaded,
                ) &&
                    !pictureInPictureMode,
            )
        }

        // 2. Terrain heightmap
        if (effectiveFilter.showTerrain && effectiveFilter.isolatedLocalId == null) {
            val activeTerrainCuller = if (cubemapPoseOverride != null) null else frustumCuller
            val activeTerrainDrawDistance =
                if (cubemapPoseOverride != null) Float.POSITIVE_INFINITY else effectiveDrawDistanceMeters()
            env.drawTerrain(
                lib[GlesShaderProgramId.TERRAIN],
                viewProjMat,
                lighting,
                viewCamPos,
                aurora,
                linearOutput = linearSceneOutput,
                frustumCuller = activeTerrainCuller,
                maxDrawDistance = activeTerrainDrawDistance,
                uboReady = glContext.isEs3 && uniformBuffers.isReady,
                lightCount = activeLights.size,
                lightPosRange = lightPosRangeBuf,
                lightColorInt = lightColorIntBuf,
                projectors = activeProjectors,
                projectorBuffers = projectorUniformBuffers,
            )
        }

        // 3. Opaque prims, meshes, sculpts, avatars, attachments
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        drawBucket(buckets.opaque, lib, tex, env, aurora, directToneMap, isTransparentPass = false, cameraPos = viewCamPos)

        // 4. Water surface & marked water prims
        if (effectiveFilter.showWater && effectiveFilter.isolatedLocalId == null) {
            val activeWaterCuller = if (cubemapPoseOverride != null) null else frustumCuller
            env.drawWater(
                lib[GlesShaderProgramId.WATER],
                viewProjMat,
                lighting.waterHeight,
                shaderTimeSeconds,
                lighting,
                viewCamPos,
                waterPrimRenderer.activePrims,
                linearOutput = linearSceneOutput,
                frustumCuller = activeWaterCuller,
            )
            waterPrimRenderer.collectWallDrawItems(
                tex.whiteTextureId,
                viewCamPos,
                scratchWaterWallItems,
                frustumCuller = activeWaterCuller,
            )
            if (scratchWaterWallItems.isNotEmpty()) {
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glDepthMask(false)
                GLES20.glDisable(GLES20.GL_CULL_FACE)
                drawBucket(
                    scratchWaterWallItems,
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

        // 5b. 3D terrain-draped parcel overlays (property lines, land ownership tints, 40m ban lines)
        val effectivePropertyLines = showPropertyLines || effectiveFilter.showPropertyLines
        val effectiveLandOwners = showLandOwners || effectiveFilter.showLandOwners
        val effectiveBanMode = if (banLineMode != BanLineMode.HIDE) banLineMode else effectiveFilter.banLineMode
        parcelOverlayRenderer.syncAndDraw(
            program = lib[GlesShaderProgramId.PARTICLE],
            viewProj = viewProjMat,
            whiteTextureId = tex.whiteTextureId,
            overlay = session.parcelOverlayState,
            heightmap = session.heightmap,
            showPropertyLines = effectivePropertyLines,
            showLandOwners = effectiveLandOwners,
            banLineMode = effectiveBanMode,
            avatarPos = session.agentPosition.value,
            linearOutput = linearSceneOutput,
        )

        // 6. Particles & 3D sky beacons
        val effectsBudget = resolveEffectsBudget()
        val activeBeaconCuller = if (cubemapPoseOverride != null) null else frustumCuller
        if (particleBatches.isNotEmpty() || activeBeacon != null || categoryBeacons.isNotEmpty()) {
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
                maxSpritesTotal = effectsBudget.maxParticles,
                linearOutput = linearSceneOutput,
                categoryBeacons = categoryBeacons,
                beaconHalfWidth = effectiveFilter.beaconWidthMeters,
                frustumCuller = activeBeaconCuller,
                cameraPos = viewCamPos,
                lighting = lighting,
                bloomStrength = aurora.bloomStrength,
            )
        }

        // 7. World-space dynamic weather precipitation (rain, snow, sleet)
        val weatherFrame = latestWeatherFrame
        if (
            effectiveFilter.showSky &&
            !studioOverride &&
            effectsBudget.allowWeather &&
            weatherFrame.isPrecipitationVisible &&
            isGlesOptionalPostAllowed(
                batterySaverEnabled = effectiveBatterySaver,
                deviceTier = deviceTier,
                allowOptionalPostFx = currentBudget.allowOptionalPostFx,
                gpuOverloaded = framePacing.isGpuOverloaded,
            )
        ) {
            env.drawWeatherPrecip(
                program = lib[GlesShaderProgramId.WEATHER_PRECIP],
                viewProj = viewProjMat,
                frame = weatherFrame,
                cameraPos = viewCamPos,
                timeSeconds = shaderTimeSeconds,
                maxDropCount = effectsBudget.maxWeatherDrops,
                linearOutput = linearSceneOutput,
            )
        }

        // 8. Sun & Moon crepuscular god rays (additive screen-space scattering)
        if (shouldDrawGlesGodRays(
                allowScreenSpaceOverlays = allowScreenSpaceOverlays,
                showSky = effectiveFilter.showSky,
                studioOverride = studioOverride,
                showGodRays = effectiveFilter.showGodRays,
                isolatedLocalId = effectiveFilter.isolatedLocalId,
                godRaysStrength = aurora.godRaysStrength,
                batterySaverEnabled = effectiveBatterySaver,
                deviceTier = deviceTier,
                allowOptionalPostFx = currentBudget.allowOptionalPostFx,
                gpuOverloaded = framePacing.isGpuOverloaded,
            )
        ) {
            post?.drawGodRays(
                lib[GlesShaderProgramId.GOD_RAYS],
                aurora,
                shaderTimeSeconds,
                vpAspect,
                linearOutput = linearSceneOutput,
            )
        }
    }

    private fun appendAvatarDrawItems(
        tex: GlesTextureCache,
        localId: Long,
        d: GlesDrawnObject,
        o: SimObject,
        isJelly: Boolean,
        avatarAppState: AvatarAppearanceState?,
        distSq: Float,
        radMeters: Float,
        targetDim: Int,
        prioTier: Int,
        governorTier: app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier,
    ): Boolean {
        var anyPending = false
        val faceCount = d.faces.size
        val faceTextures = arrayOfNulls<GlesTexture>(faceCount)
        val faceTexIds = arrayOfNulls<UUID>(faceCount)
        val faceHidden = BooleanArray(faceCount)
        var anyPendingBodyTex = false

        for (i in d.faces.indices) {
            val buf = d.faces[i]
            val bakedSlot =
                AvatarBodyMesh.FACE_TO_BAKED_SLOT.getOrElse(
                    buf.faceIndex,
                ) { AvatarTextureSlots.UPPER_BAKED }
            val mouselookHeadHidden = renderDebugFilter.shouldHideClassicAvatarSlotInMouselook(
                isSelfAvatar = d.isSelfAvatar,
                bakedSlot = bakedSlot,
                isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            )
            val bomHidden = !isJelly && (avatarTracker.isClassicSlotHidden(localId, bakedSlot) || mouselookHeadHidden)
            val rawBakedId = AvatarAppearanceResolver.bakedTextureFor(bakedSlot, avatarAppState, o.textures)
            val resolved = AvatarAppearanceResolver.resolveTexture(rawBakedId, avatarAppState, o.textures)
            val effectiveTexId = if (isJelly || bomHidden || resolved.isInvisible) null else resolved.textureId
            d.appliedIsBom[i] = resolved.isBom
            touchIfUnbound(tex, d.appliedTextureIds[i], effectiveTexId)
            d.appliedTextureIds[i] = effectiveTexId
            touchIfUnbound(tex, d.appliedNormalIds[i], null)
            touchIfUnbound(tex, d.appliedMrIds[i], null)
            touchIfUnbound(tex, d.appliedEmissiveIds[i], null)
            d.appliedNormalIds[i] = null
            d.appliedMrIds[i] = null
            d.appliedEmissiveIds[i] = null
            val highPrioTex = auroraSettings.progressiveAvatarStreaming
            val glesTex =
                effectiveTexId?.let { texId ->
                    val res = tex.get(
                        id = texId,
                        highPriority = highPrioTex,
                        targetMaxDimension = targetDim,
                        colorSpace = TextureColorSpace.SRGB,
                    )
                    if (res == null || res.isPreviewMip) {
                        tex.enqueuePriority(
                            id = texId,
                            priorityTier = prioTier,
                            distanceSq = distSq,
                            targetMaxDimension = targetDim,
                            highPriority = highPrioTex,
                            colorSpace = TextureColorSpace.SRGB,
                        )
                        anyPending = true
                    }
                    res
                }
            val hidden = !isJelly && (bomHidden || resolved.isInvisible || glesTex?.isFullyTransparent == true)
            d.appliedHidden[i] = hidden
            d.appliedFaceAlpha[i] = if (hidden) 0f else 1f
            faceTextures[i] = glesTex
            faceTexIds[i] = effectiveTexId
            faceHidden[i] = hidden
            if (!hidden && !isJelly && effectiveTexId != null && glesTex == null) {
                anyPendingBodyTex = true
            }
        }

        val revealSnap = avatarRevealCoordinator.updateAvatar(
            avatarLocalId = localId,
            nowMs = System.currentTimeMillis(),
            worldPosZ = d.worldCenterPos.z,
            avatarScaleZ = o.scale.z,
            hasPendingBodyTextures = anyPendingBodyTex,
            hasPendingRiggedAttachments = localId in pendingRiggedAttachmentOwners,
            isJellyDolled = isJelly,
            mode = auroraSettings.avatarLoadingSilhouetteMode,
            batterySaverEnabled = effectiveBatterySaver,
            governorTier = governorTier,
        )

        if (revealSnap.phase == AvatarLoadPhase.LOADING) {
            d.hasTransparentFace = true
            for (i in d.faces.indices) {
                if (faceHidden[i]) continue
                val buf = d.faces[i]
                val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0
                d.appliedShaderPath[i] = GlesShaderProgramId.AVATAR_SILHOUETTE.programName
                scratchDrawItems +=
                    GlesDrawItem(
                        localId = localId,
                        mesh = buf,
                        modelMatrix = d.tx,
                        textureGlId = tex.whiteTextureId,
                        colorR = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_R,
                        colorG = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_G,
                        colorB = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_B,
                        colorA = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_A,
                        isTransparent = true,
                        isRigged = canDrawRigged,
                        boneMatrices = if (canDrawRigged) faceBones else null,
                        boneCount = if (canDrawRigged) faceBoneCount else 0,
                        distSq = distSq,
                        skeletonGroupKey = if (canDrawRigged) localId else 0L,
                        worldBoundingRadius = radMeters,
                        isSilhouette = true,
                        silhouetteRevealHeight = SharedAvatarRevealCoordinator.NO_CLIP_REVEAL_Z,
                        silhouetteLightweight = revealSnap.useLightweightFallback,
                        silhouettePulsePhase = revealSnap.pulsePhase,
                        silhouetteNormalOffset = 0f,
                        diffuseTextureId = faceTexIds[i],
                    )
            }
            return true
        }

        if (revealSnap.phase == AvatarLoadPhase.REVEALING) {
            anyPending = true
            d.hasTransparentFace = true
        }

        for (i in d.faces.indices) {
            if (faceHidden[i]) continue
            val buf = d.faces[i]
            val glesTex = faceTextures[i]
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
            val shadowRadius =
                if (canDrawRigged) radMeters else radMeters + GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS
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
                    textureFlipY = glesTex?.isTopDown == true,
                    textureIsSrgb = glesTex?.isSrgb == true,
                    worldBoundingRadius = shadowRadius,
                    diffuseTextureId = faceTexIds[i],
                    diffuseAlphaPolicy = if (!isJelly) GlesDiffuseAlphaPolicy.AVATAR_MASK_ON_ALPHA else GlesDiffuseAlphaPolicy.FIXED,
                    usesAvatarPlaceholderTint = !isJelly && glesTex == null,
                )
            if (revealSnap.phase == AvatarLoadPhase.REVEALING) {
                scratchDrawItems +=
                    GlesDrawItem(
                        localId = localId,
                        mesh = buf,
                        modelMatrix = d.tx,
                        textureGlId = tex.whiteTextureId,
                        colorR = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_R,
                        colorG = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_G,
                        colorB = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_B,
                        colorA = AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_A,
                        isTransparent = true,
                        isRigged = canDrawRigged,
                        boneMatrices = if (canDrawRigged) faceBones else null,
                        boneCount = if (canDrawRigged) faceBoneCount else 0,
                        distSq = distSq,
                        skeletonGroupKey = if (canDrawRigged) localId else 0L,
                        worldBoundingRadius = radMeters,
                        isSilhouette = true,
                        silhouetteRevealHeight = revealSnap.revealWorldZ,
                        silhouetteLightweight = false,
                        silhouettePulsePhase = revealSnap.pulsePhase,
                        silhouetteNormalOffset = SharedAvatarRevealCoordinator.REVEAL_NORMAL_OFFSET_M,
                    )
            }
        }
        return anyPending
    }

    private fun buildDrawItems(tex: GlesTextureCache): Boolean {
        scratchDrawItems.clear()
        pendingLuminanceBumpIds.clear()
        val fogEye = lastCameraPose.eye
        val budget = currentBudget
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val discardBoost = budget.distantDiscardBoost
        val maxDim = textureFetcher.maxDimension
        val highlightTransparent = renderDebugFilter.highlightTransparent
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
            val targetDim = computeGlesTextureTargetDimension(
                d = d,
                distMeters = distMeters,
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

            if (o.isAvatar) {
                if (appendAvatarDrawItems(
                        tex = tex,
                        localId = localId,
                        d = d,
                        o = o,
                        isJelly = isJelly,
                        avatarAppState = avatarAppState,
                        distSq = distSq,
                        radMeters = radMeters,
                        targetDim = targetDim,
                        prioTier = prioTier,
                        governorTier = budget.tier,
                    )
                ) {
                    anyPendingTextures = true
                }
                continue
            }

            val isRiggedAttachmentGated = d.isRiggedAttachment &&
                ownerAv != null &&
                renderDebugFilter.isolatedLocalId != localId &&
                avatarRevealCoordinator.isAttachmentDisplayGated(ownerAv.localId)

            for (i in d.faces.indices) {
                val buf = d.faces[i]

                val app =
                    if (o.isFoliage) {
                        FoliageMeshGenerator.defaultFaceAppearance(o, buf.faceIndex)
                    } else {
                        o.textures?.face(buf.faceIndex) ?: d.apps.getOrNull(i)
                    }
                val rgba = app?.color ?: floatArrayOf(1f, 1f, 1f, 1f)
                val rawAlpha = rgba.getOrElse(3) { 1f }

                val matId = o.materialIds.getOrNull(buf.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                val matOverride = session.scene.overridesFor(o.localId)?.get(buf.faceIndex)
                val pbr =
                    if (pbrMaterialsEnabled && (matId != null || matOverride != null)) {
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
                val resolvedBase =
                    AvatarAppearanceResolver.resolveFaceTexture(
                        id = rawEffectiveId,
                        hasOwnerAvatar = ownerAv != null,
                        state = ownerAppState,
                        avatarObjectTextures = ownerAv?.textures,
                    )
                val isBom = resolvedBase.isBom
                val isInvisibleTex = resolvedBase.isInvisible
                val effectiveTexId = resolvedBase.textureId
                d.appliedIsBom[i] = isBom
                touchIfUnbound(tex, d.appliedTextureIds[i], effectiveTexId)
                d.appliedTextureIds[i] = effectiveTexId

                val highPrioTex = auroraSettings.progressiveAvatarStreaming && ownerAv != null

                fun loadSlotTexture(
                    slotTexId: UUID?,
                    allowCompactRgb565: Boolean = true,
                    slotTargetDim: Int = targetDim,
                    colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
                    usage: TextureUsage = defaultTextureUsage(colorSpace),
                    slotMediaId: UUID? = null,
                ): GlesTexture? = resolveGlesFaceSlotTexture(
                    textures = tex,
                    slotTexId = slotTexId,
                    mediaId = slotMediaId,
                    isJelly = isJelly,
                    priorityTier = prioTier,
                    distanceSq = distSq,
                    targetMaxDimension = slotTargetDim,
                    highPriority = highPrioTex,
                    colorSpace = colorSpace,
                    allowCompactRgb565 = allowCompactRgb565,
                    usage = usage,
                    onPendingTexture = { anyPendingTextures = true },
                )

                val destroyEpochBeforeFace = textureDestroyEpoch
                var glesTex =
                    resolveGlesFaceBaseTexture(
                        textures = tex,
                        effectiveTexId = effectiveTexId,
                        mediaId = mediaId,
                        isJelly = isJelly,
                        isInvisibleTex = isInvisibleTex,
                        priorityTier = prioTier,
                        distanceSq = distSq,
                        targetMaxDimension = targetDim,
                        highPriority = highPrioTex,
                        colorSpace = TextureColorSpace.SRGB,
                        onPendingTexture = { anyPendingTextures = true },
                    )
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
                if (isRiggedAttachmentGated) {
                    // Priority texture fetches ran above; suppress premature attachment display while owner is LOADING.
                    d.appliedHidden[i] = true
                    d.appliedShaderPath[i] = "gated_avatar_loading"
                    continue
                }
                if (hidden && !highlightTransparent) {
                    d.appliedHidden[i] = true
                    touchIfUnbound(tex, d.appliedNormalIds[i], null)
                    touchIfUnbound(tex, d.appliedMrIds[i], null)
                    touchIfUnbound(tex, d.appliedEmissiveIds[i], null)
                    d.appliedNormalIds[i] = null
                    d.appliedMrIds[i] = null
                    d.appliedEmissiveIds[i] = null
                    continue
                }
                if (hidden && highlightTransparent) {
                    d.appliedHidden[i] = false
                    d.hasTransparentFace = true
                    touchIfUnbound(tex, d.appliedNormalIds[i], null)
                    touchIfUnbound(tex, d.appliedMrIds[i], null)
                    touchIfUnbound(tex, d.appliedEmissiveIds[i], null)
                    d.appliedNormalIds[i] = null
                    d.appliedMrIds[i] = null
                    d.appliedEmissiveIds[i] = null
                    val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                    val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                    val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0
                    val highlightItem =
                        GlesDrawItem(
                            localId = localId,
                            mesh = buf,
                            modelMatrix = d.tx,
                            textureGlId = tex.whiteTextureId,
                            colorR = 1.0f,
                            colorG = 0.12f,
                            colorB = 0.12f,
                            colorA = 0.45f,
                            repeatU = 1f,
                            repeatV = 1f,
                            offsetU = 0f,
                            offsetV = 0f,
                            cosRot = 1f,
                            sinRot = 0f,
                            alphaCutoff = 0f,
                            glow = 0.15f,
                            fullbright = true,
                            isTransparent = true,
                            isRigged = canDrawRigged,
                            boneMatrices = if (canDrawRigged) faceBones else null,
                            boneCount = if (canDrawRigged) faceBoneCount else 0,
                            distSq = distSq,
                            skeletonGroupKey = if (canDrawRigged) (d.ownerAvatarLocalId ?: localId) else 0L,
                            doubleSided = true,
                            faceIndex = buf.faceIndex,
                            worldBoundingRadius =
                            if ((d.isAnimesh || d.isRiggedAttachment) && !canDrawRigged) {
                                radMeters + GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS
                            } else {
                                radMeters
                            },
                        )
                    d.appliedShaderPath[i] = "gles_highlight_transparent"
                    scratchDrawItems += highlightItem
                    continue
                }
                d.appliedHidden[i] = false

                var normalTex: GlesTexture? = null
                var mrTex: GlesTexture? = null
                var emissiveTex: GlesTexture? = null
                var normalId: UUID? = null
                var mrId: UUID? = null
                var emissiveId: UUID? = null
                val hadSecondaryBound =
                    d.appliedNormalIds[i] != null ||
                        d.appliedMrIds[i] != null ||
                        d.appliedEmissiveIds[i] != null
                val secondaryPolicy =
                    SharedSecondaryMaterialMapPolicy.resolve(
                        tierPolicy = tierPolicy,
                        budget = budget,
                        baseTargetDimension = targetDim,
                        distanceMeters = distMeters,
                        currentlyBound = hadSecondaryBound,
                    )
                if (glContext.isEs3 && !isJelly && secondaryPolicy.allowSecondaryMaps) {
                    normalId =
                        resolveGlesNormalTextureId(
                            isEs3 = glContext.isEs3,
                            isJelly = isJelly,
                            pbr = pbr,
                            legacyMaterial = legacyMat,
                            mediaTextureId = mediaId,
                            hasOwnerAvatar = ownerAv != null,
                            ownerAppearance = ownerAppState,
                            ownerAvatarTextures = ownerAv?.textures,
                        )
                    mrId =
                        resolveGlesMrOrSpecTextureId(
                            isEs3 = glContext.isEs3,
                            isJelly = isJelly,
                            pbr = pbr,
                            legacyMaterial = legacyMat,
                            mediaTextureId = mediaId,
                            hasOwnerAvatar = ownerAv != null,
                            ownerAppearance = ownerAppState,
                            ownerAvatarTextures = ownerAv?.textures,
                        )
                    if (pbr != null) {
                        val rawEmissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, mediaId)
                        emissiveId =
                            AvatarAppearanceResolver.resolveSecondaryTexture(
                                id = rawEmissiveId,
                                hasOwnerAvatar = ownerAv != null,
                                state = ownerAppState,
                                avatarObjectTextures = ownerAv?.textures,
                            )
                    }
                    touchIfUnbound(tex, d.appliedNormalIds[i], normalId)
                    touchIfUnbound(tex, d.appliedMrIds[i], mrId)
                    touchIfUnbound(tex, d.appliedEmissiveIds[i], emissiveId)
                    d.appliedNormalIds[i] = normalId
                    d.appliedMrIds[i] = mrId
                    d.appliedEmissiveIds[i] = emissiveId
                    val secTargetDim = secondaryPolicy.targetMaxDimension
                    normalTex =
                        loadSlotTexture(
                            normalId,
                            allowCompactRgb565 = false,
                            slotTargetDim = secTargetDim,
                            usage = TextureUsage.TANGENT_NORMAL,
                        )
                    mrTex = loadSlotTexture(mrId, allowCompactRgb565 = false, slotTargetDim = secTargetDim)
                    emissiveTex = loadSlotTexture(
                        emissiveId,
                        slotTargetDim = secTargetDim,
                        colorSpace = TextureColorSpace.SRGB,
                        slotMediaId = mediaId,
                    )
                } else {
                    touchIfUnbound(tex, d.appliedNormalIds[i], null)
                    touchIfUnbound(tex, d.appliedMrIds[i], null)
                    touchIfUnbound(tex, d.appliedEmissiveIds[i], null)
                    d.appliedNormalIds[i] = null
                    d.appliedMrIds[i] = null
                    d.appliedEmissiveIds[i] = null
                    normalTex = null
                    mrTex = null
                    emissiveTex = null
                }
                if (textureDestroyEpoch != destroyEpochBeforeFace) {
                    val hadDiffuse = glesTex != null
                    val hadNormal = normalTex != null
                    val hadMr = mrTex != null
                    val hadEmissive = emissiveTex != null
                    glesTex = if (isInvisibleTex) null else effectiveTexId?.let { tex.peekResident(it, colorSpace = TextureColorSpace.SRGB) }
                    normalTex = normalId?.let {
                        tex.peekResident(
                            it,
                            colorSpace = TextureColorSpace.LINEAR,
                            usage = TextureUsage.TANGENT_NORMAL,
                            allowCompactRgb565 = false,
                        )
                    }
                    mrTex = mrId?.let { tex.peekResident(it, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = false) }
                    emissiveTex = emissiveId?.let { tex.peekResident(it, colorSpace = TextureColorSpace.SRGB) }
                    if ((hadDiffuse && glesTex == null) ||
                        (hadNormal && normalTex == null) ||
                        (hadMr && mrTex == null) ||
                        (hadEmissive && emissiveTex == null)
                    ) {
                        anyPendingTextures = true
                        retainedDrawCache.invalidate()
                    }
                }

                val isFoliageCard = FoliageMeshGenerator.isFoliageCardFace(o.pcode, buf.faceIndex)
                val effectivePbrAlphaMode =
                    pbr?.alphaMode ?: if (isFoliageCard && legacyMat?.diffuseAlphaMode == null) AlphaMode.MASK else null
                val effectivePbrAlphaCutoff =
                    if (pbr?.alphaMode != null) pbr.alphaCutoff else FoliageMeshGenerator.FOLIAGE_ALPHA_CUTOFF
                val resolvedAlpha =
                    AlphaResolver.resolve(
                        hud = false,
                        isInvisibleTexture = isInvisibleTex,
                        faceAlpha = alpha,
                        isBom = isBom,
                        textureHasAlpha = glesTex?.hasAlpha == true,
                        textureFullyTransparent = glesTex?.isFullyTransparent == true,
                        pbrAlphaMode = effectivePbrAlphaMode,
                        pbrAlphaCutoff = effectivePbrAlphaCutoff,
                        legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                        legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                    )
                val isTransparent = resolvedAlpha.isBlended
                val alphaCutoff = if (resolvedAlpha.isMasked) resolvedAlpha.alphaCutoff else 0f
                if (isTransparent) d.hasTransparentFace = true
                val fullbright = app?.fullbright == true
                val rot = app?.rotation ?: 0f
                val glowVal = if (glowOn) (app?.glow ?: 0f) else 0f

                val faceTexGen = (app?.texGen ?: FaceAppearance.TEX_GEN_DEFAULT) and FaceAppearance.TEM_TEX_GEN_MASK
                val faceShininess = LegacySurfaceMaterial.normalizedShininess(app?.shininess ?: 0)
                val faceBumpiness = LegacySurfaceMaterial.normalizedBumpiness(app?.bumpiness ?: 0)
                val effectiveLegacyBump =
                    if (
                        pbrMaterialsEnabled &&
                        glContext.isEs3 &&
                        !isJelly &&
                        secondaryPolicy.allowSecondaryMaps &&
                        normalTex == null
                    ) {
                        resolveEffectiveLegacyBumpiness(
                            pbr = pbr,
                            legacyMaterial = legacyMat,
                            bumpiness = faceBumpiness,
                            hud = false,
                            allowSecondaryMaps = secondaryPolicy.allowSecondaryMaps,
                        )
                    } else {
                        LegacySurfaceMaterial.BUMP_NONE
                    }
                val isMediaBase = mediaId != null && effectiveTexId == mediaId
                val fallbackBumpEntry = if (effectiveLegacyBump != LegacySurfaceMaterial.BUMP_NONE) {
                    legacyBumpCache.getOrCreate(
                        bumpiness = effectiveLegacyBump,
                        diffuseTextureId = if (isMediaBase) null else effectiveTexId,
                        textures = tex,
                        priorityTier = prioTier,
                        distanceSq = distSq,
                    )
                } else {
                    null
                }
                if (LegacySurfaceMaterial.isLuminanceBump(effectiveLegacyBump) &&
                    !isMediaBase &&
                    effectiveTexId != null &&
                    fallbackBumpEntry == null &&
                    !tex.failed(effectiveTexId)
                ) {
                    anyPendingTextures = true
                    val _ = pendingLuminanceBumpIds.add(effectiveTexId)
                }
                if (textureDestroyEpoch != destroyEpochBeforeFace) {
                    val hadDiffuse = glesTex != null
                    val hadNormal = normalTex != null
                    val hadMr = mrTex != null
                    val hadEmissive = emissiveTex != null
                    glesTex = if (isInvisibleTex) null else effectiveTexId?.let { tex.peekResident(it) }
                    normalTex = normalId?.let { tex.peekResident(it, usage = TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = false) }
                    mrTex = mrId?.let { tex.peekResident(it, allowCompactRgb565 = false) }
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
                val effectiveNormalGlId = normalTex?.glId ?: fallbackBumpEntry?.glId ?: 0
                val effectiveHasNormalMap = normalTex != null || fallbackBumpEntry != null
                val effectiveNormalFlipY = normalTex?.isTopDown ?: fallbackBumpEntry?.isTopDown ?: false

                val resolvedFaceMat =
                    resolveGlesFaceMaterial(
                        pbr = pbr,
                        legacyMaterial = legacyMat,
                        isJelly = isJelly,
                        shininess = faceShininess,
                        bumpiness = if (effectiveHasNormalMap) faceBumpiness else LegacySurfaceMaterial.BUMP_NONE,
                        pbrMaterialsEnabled = pbrMaterialsEnabled,
                    )
                val drawColor = GlesPbrColorSpace.resolveDrawColor(app, resolvedFaceMat.effectivePbr, isJelly)
                val effectiveAlpha = if (resolvedAlpha.isOpaque) 1f else alpha
                val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0

                val highlightFace = highlightTransparent && (isTransparent || alpha < 0.99f)
                if (highlightFace) d.hasTransparentFace = true
                val diffuseAlphaPolicy =
                    when {
                        isJelly || highlightFace || isTransparent -> GlesDiffuseAlphaPolicy.FIXED

                        effectivePbrAlphaMode != null -> GlesDiffuseAlphaPolicy.FIXED

                        legacyMat?.diffuseAlphaMode != null && legacyMat.diffuseAlphaMode != LegacyAlphaMode.BLEND ->
                            GlesDiffuseAlphaPolicy.FIXED

                        highlightTransparent -> GlesDiffuseAlphaPolicy.REBUILD_ON_ALPHA

                        else -> GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA
                    }
                val shadowRadius =
                    if ((d.isAnimesh || d.isRiggedAttachment) && !canDrawRigged) {
                        radMeters + GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS
                    } else {
                        radMeters
                    }
                val drawItem =
                    if (highlightFace) {
                        GlesDrawItem(
                            localId = localId,
                            mesh = buf,
                            modelMatrix = d.tx,
                            textureGlId = tex.whiteTextureId,
                            colorR = 1.0f,
                            colorG = 0.12f,
                            colorB = 0.12f,
                            colorA = 0.45f,
                            repeatU = 1f,
                            repeatV = 1f,
                            offsetU = 0f,
                            offsetV = 0f,
                            cosRot = 1f,
                            sinRot = 0f,
                            alphaCutoff = 0f,
                            glow = 0.15f,
                            fullbright = true,
                            isTransparent = true,
                            isRigged = canDrawRigged,
                            boneMatrices = if (canDrawRigged) faceBones else null,
                            boneCount = if (canDrawRigged) faceBoneCount else 0,
                            distSq = distSq,
                            skeletonGroupKey = if (canDrawRigged) (d.ownerAvatarLocalId ?: localId) else 0L,
                            doubleSided = true,
                            faceIndex = buf.faceIndex,
                            worldBoundingRadius = shadowRadius,
                        )
                    } else {
                        GlesDrawItem(
                            localId = localId,
                            mesh = buf,
                            modelMatrix = d.tx,
                            textureGlId = glesTex?.glId ?: tex.whiteTextureId,
                            colorR = drawColor[0],
                            colorG = drawColor[1],
                            colorB = drawColor[2],
                            colorA = effectiveAlpha,
                            repeatU = app?.repeatU ?: 1f,
                            repeatV = app?.repeatV ?: 1f,
                            offsetU = app?.offsetU ?: 0f,
                            offsetV = app?.offsetV ?: 0f,
                            cosRot = cos(rot),
                            sinRot = sin(rot),
                            texGen = faceTexGen,
                            shininess = faceShininess,
                            bumpiness = faceBumpiness,
                            alphaCutoff = alphaCutoff,
                            glow = glowVal,
                            fullbright = fullbright,
                            isTransparent = isTransparent,
                            isRigged = canDrawRigged,
                            boneMatrices = if (canDrawRigged) faceBones else null,
                            boneCount = if (canDrawRigged) faceBoneCount else 0,
                            distSq = distSq,
                            skeletonGroupKey = if (canDrawRigged) (d.ownerAvatarLocalId ?: localId) else 0L,
                            isPbr = resolvedFaceMat.isPbr,
                            metallic = resolvedFaceMat.metallic,
                            roughness = resolvedFaceMat.roughness,
                            emissiveR = resolvedFaceMat.emissiveR,
                            emissiveG = resolvedFaceMat.emissiveG,
                            emissiveB = resolvedFaceMat.emissiveB,
                            normalScale = resolvedFaceMat.normalScale,
                            occlusionStrength = resolvedFaceMat.occlusionStrength,
                            doubleSided = resolvedFaceMat.doubleSided,
                            normalTexGlId = effectiveNormalGlId,
                            mrTexGlId = mrTex?.glId ?: 0,
                            emissiveTexGlId = emissiveTex?.glId ?: 0,
                            hasNormalMap = effectiveHasNormalMap,
                            hasMrMap = mrTex != null,
                            hasEmissiveMap = emissiveTex != null,
                            textureFlipY = glesTex?.isTopDown == true,
                            normalTexFlipY = effectiveNormalFlipY,
                            mrTexFlipY = mrTex?.isTopDown == true,
                            emissiveTexFlipY = emissiveTex?.isTopDown == true,
                            textureIsSrgb = glesTex?.isSrgb == true,
                            emissiveTexIsSrgb = emissiveTex?.isSrgb == true,
                            baseKhr = resolvedFaceMat.baseKhr,
                            normalKhr = resolvedFaceMat.normalKhr,
                            mrKhr = resolvedFaceMat.mrKhr,
                            emissiveKhr = resolvedFaceMat.emissiveKhr,
                            legacySpecularMode = resolvedFaceMat.legacySpecularMode,
                            legacyNormalUv = resolvedFaceMat.legacyNormalUv,
                            emissiveMask = resolvedFaceMat.emissiveMask,
                            specColorR = resolvedFaceMat.specColorR,
                            specColorG = resolvedFaceMat.specColorG,
                            specColorB = resolvedFaceMat.specColorB,
                            specExp = resolvedFaceMat.specExp,
                            envIntensity = resolvedFaceMat.envIntensity,
                            textureAnim = resolveFaceTextureAnim(o.textureAnim, buf.faceIndex),
                            faceIndex = buf.faceIndex,
                            baseRotation = rot,
                            worldBoundingRadius = shadowRadius,
                            diffuseTextureId = if (!isJelly && !isInvisibleTex) effectiveTexId else null,
                            normalTextureId = normalId,
                            mrTextureId = mrId,
                            emissiveTextureId = emissiveId,
                            diffuseAlphaPolicy = diffuseAlphaPolicy,
                        )
                    }
                d.appliedShaderPath[i] = if (highlightFace) "gles_highlight_transparent" else GlesDrawListPlanner.resolveShaderPathLabel(drawItem)
                scratchDrawItems += drawItem
            }
        }
        return anyPendingTextures
    }

    private fun resolveResidentTextureBinding(
        tex: GlesTextureCache,
        id: UUID,
        slot: GlesTextureSlot,
    ): GlesResolvedTextureBinding? {
        val glesTex =
            when (slot) {
                GlesTextureSlot.DIFFUSE -> tex.peekResident(id, colorSpace = TextureColorSpace.SRGB)

                GlesTextureSlot.NORMAL -> tex.peekResident(
                    id,
                    colorSpace = TextureColorSpace.LINEAR,
                    usage = TextureUsage.TANGENT_NORMAL,
                    allowCompactRgb565 = false,
                )

                GlesTextureSlot.METALLIC_ROUGHNESS -> tex.peekResident(
                    id,
                    colorSpace = TextureColorSpace.LINEAR,
                    allowCompactRgb565 = false,
                )

                GlesTextureSlot.EMISSIVE -> tex.peekResident(id, colorSpace = TextureColorSpace.SRGB)
            } ?: return null
        if (glesTex.glId == 0) return null
        return GlesResolvedTextureBinding(
            glId = glesTex.glId,
            isTopDown = glesTex.isTopDown,
            hasAlpha = glesTex.hasAlpha,
            isFullyTransparent = glesTex.isFullyTransparent,
            isSrgb = glesTex.isSrgb,
        )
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
        effectiveDrawDistanceMeters(),
        effectiveBatterySaver,
        tex::isResidentFull,
    )

    private fun runPredictiveTexturePreload(
        tex: GlesTextureCache,
        nowNanos: Long,
    ) {
        val warmed =
            predictivePreloadCoordinator.run(
                nowNanos = nowNanos,
                allowed = currentBudget.predictivePreloadsAllowed,
                enabled = predictiveTexturePreloadingEnabled,
                pose = lastCameraPose,
                aspect = aspect,
                fovDegrees = fovDegrees,
                drawDistanceMeters = effectiveDrawDistanceMeters(),
                batterySaver = effectiveBatterySaver,
                isResidentFull = tex::isResidentFull,
                warmReadyPrefetches = tex::warmReadyPrefetches,
                warmPreviewMip = tex::warmPreviewMip,
                isResident = { tex.peekResident(it) != null },
                recordPrefetchUsageHint = tex::recordPrefetchHint,
                warmPreviewMipWithUsageHint = tex::warmPreviewMip,
            )
        if (warmed > 0 &&
            hasPendingDrawTextures &&
            retainedDrawCache.rebindPendingResidentTextures(
                whiteTextureId = tex.whiteTextureId,
                resolveBinding = { id, slot -> resolveResidentTextureBinding(tex, id, slot) },
                onItemBecameTransparent = { id -> drawn[id]?.hasTransparentFace = true },
            )
        ) {
            retainedDrawCache.invalidate()
        }
    }

    private fun uploadKhrUniform(
        slot: Int,
        xLoc: Int,
        rLoc: Int,
        khr: TextureTransform?,
    ) {
        val ou = khr?.offsetU ?: 0f
        val ov = khr?.offsetV ?: 0f
        val su = khr?.scaleU ?: 1f
        val sv = khr?.scaleV ?: 1f
        if (drawShadowState.shouldUploadKhrXform(slot, xLoc, ou, ov, su, sv)) {
            GLES20.glUniform4f(xLoc, ou, ov, su, sv)
        }
        val rot = khr?.rotation ?: 0f
        if (drawShadowState.shouldUploadKhrRot(slot, rLoc, rot)) {
            if (rot != 0f) {
                GLES20.glUniform2f(rLoc, cos(rot), sin(rot))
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
        val entryCullEnabled = !isTransparentPass
        drawShadowState.beginPass(initialCullEnabled = entryCullEnabled)
        var activeProg: GlesProgram? = null
        var boundTex = -1
        var boundNormalTex = -1
        var boundMrTex = -1
        var boundEmissiveTex = -1
        val fogCol = aurora.skyFogHorizonColor
        val toneMapFlag = if (directToneMap) 1f else 0f
        val isEs3 = glContext.isEs3
        val uboReady = isEs3 && uniformBuffers.isReady
        val shadowActive = isEs3 && env.shadowActiveThisFrame && env.shadowMapTexId != 0
        val shadowTexel = if (env.shadowMapSize > 0) 1f / env.shadowMapSize.toFloat() else 0.001f
        val colorUniformBuf = FloatArray(4)
        val emissiveUniformBuf = FloatArray(3)

        for (item in items) {
            val progId = GlesDrawListPlanner.resolveProgramId(item)
            val prog = lib[progId] ?: continue
            val isSilhouetteProg = progId == GlesShaderProgramId.AVATAR_SILHOUETTE
            val isLitProg = progId != GlesShaderProgramId.PRIM_UNLIT && !isSilhouetteProg
            if (prog !== activeProg) {
                prog.use()
                activeProg = prog
                drawShadowState.reset()
                if (!isSilhouetteProg) {
                    if (drawShadowState.shouldActivateTextureUnit(0)) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    }
                    GLES20.glUniform1i(prog.uniform("uTex"), 0)
                }
                if (isEs3 && isSilhouetteProg) {
                    val linearOutLoc = prog.uniform("uLinearOutput")
                    if (linearOutLoc >= 0) {
                        GLES20.glUniform1f(linearOutLoc, if (!directToneMap) 1f else 0f)
                    }
                }
                if (isEs3 && isLitProg) {
                    val normLoc = prog.uniform("uNormalMap")
                    if (normLoc >= 0) GLES20.glUniform1i(normLoc, 1)
                    val mrLoc = prog.uniform("uMetallicRoughnessMap")
                    if (mrLoc >= 0) GLES20.glUniform1i(mrLoc, 2)
                    val emLoc = prog.uniform("uEmissiveMap")
                    if (emLoc >= 0) GLES20.glUniform1i(emLoc, 3)
                    val shLoc = prog.uniform("uShadowMap")
                    if (shLoc >= 0) {
                        if (drawShadowState.shouldActivateTextureUnit(4)) {
                            GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
                        }
                        GLES20.glBindTexture(
                            GLES20.GL_TEXTURE_2D,
                            if (shadowActive) env.shadowMapTexId else tex.whiteTextureId,
                        )
                        GLES20.glUniform1i(shLoc, 4)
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
                    uploadGlesProjectorUniforms(
                        program = prog,
                        projectors = activeProjectors,
                        buffers = projectorUniformBuffers,
                        firstTextureUnit = 5,
                        whiteTextureId = tex.whiteTextureId,
                        activateTextureUnit = { unit ->
                            if (drawShadowState.shouldActivateTextureUnit(unit)) {
                                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                            }
                        },
                    )
                }
                if (!prog.usesFrameUbo || !uboReady) {
                    val vpLoc = prog.uniform("uViewProj")
                    if (vpLoc >= 0) GLES20.glUniformMatrix4fv(vpLoc, 1, false, viewProjMat, 0)
                    val camLoc = prog.uniform("uCameraPos")
                    if (camLoc >= 0) GLES20.glUniform3fv(camLoc, 1, cameraPos, 0)
                    if (!isSilhouetteProg) {
                        GLES20.glUniform3fv(prog.uniform("uFogColor"), 1, fogCol, 0)
                        GLES20.glUniform1f(prog.uniform("uFogDensity"), aurora.skyFogDensity)
                        GLES20.glUniform1f(prog.uniform("uFogHeightFalloff"), aurora.skyFogHeightFalloff)
                        GLES20.glUniform1f(prog.uniform("uBloomStrength"), aurora.bloomStrength)
                        GLES20.glUniform1f(prog.uniform("uToneMapEnabled"), toneMapFlag)
                        GLES20.glUniform1f(prog.uniform("uWaterHeight"), lighting.waterHeight)
                        GLES20.glUniform3fv(prog.uniform("uWaterFogColor"), 1, lighting.fogColor, 0)
                        GLES20.glUniform1f(prog.uniform("uWaterFogDensity"), lighting.fogDensity)
                        GLES20.glUniform1f(prog.uniform("uWaterFogKS"), lighting.fogKS)
                    }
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
            if (drawShadowState.shouldChangeCullFace(wantCull)) {
                if (wantCull) GLES20.glEnable(GLES20.GL_CULL_FACE) else GLES20.glDisable(GLES20.GL_CULL_FACE)
            }

            if (item.isRigged && item.boneMatrices != null && item.boneCount > 0) {
                val count = minOf(item.boneCount, prog.maxBones)
                if (prog.usesBoneUbo && uboReady) {
                    if (drawShadowState.shouldUploadBoneUbo(item.boneMatrices, count)) {
                        uniformBuffers.uploadBones(item.boneMatrices, count)
                    }
                } else {
                    val bonesLoc = prog.uBonesLoc
                    if (drawShadowState.shouldUploadBones(bonesLoc, item.boneMatrices, count)) {
                        GLES20.glUniformMatrix4fv(bonesLoc, count, false, item.boneMatrices, 0)
                    }
                }
            }

            if (isSilhouetteProg) {
                val modelLoc = prog.uModelLoc
                if (drawShadowState.shouldUploadModel(modelLoc, item.modelMatrix)) {
                    GLES20.glUniformMatrix4fv(modelLoc, 1, false, item.modelMatrix, 0)
                }
                val silColorLoc = prog.uSilhouetteColorLoc
                if (silColorLoc >= 0) {
                    GLES20.glUniform4f(
                        silColorLoc,
                        AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_R,
                        AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_G,
                        AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_B,
                        AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_A,
                    )
                }
                val fillColorLoc = prog.uFillColorLoc
                if (fillColorLoc >= 0) {
                    GLES20.glUniform4f(
                        fillColorLoc,
                        AvatarSilhouetteBindingLogic.DEFAULT_FILL_R,
                        AvatarSilhouetteBindingLogic.DEFAULT_FILL_G,
                        AvatarSilhouetteBindingLogic.DEFAULT_FILL_B,
                        AvatarSilhouetteBindingLogic.DEFAULT_FILL_A,
                    )
                }
                val silParamsLoc = prog.uSilhouetteParamsLoc
                if (silParamsLoc >= 0) {
                    GLES20.glUniform4f(
                        silParamsLoc,
                        AvatarSilhouetteBindingLogic.DEFAULT_FRESNEL_POWER,
                        AvatarSilhouetteBindingLogic.DEFAULT_RIM_INTENSITY,
                        if (item.silhouetteLightweight) 1f else 0f,
                        item.silhouettePulsePhase,
                    )
                }
                val revealParamsLoc = prog.uRevealParamsLoc
                if (revealParamsLoc >= 0) {
                    val useSkinFlag = if (item.isRigged && item.boneMatrices != null && item.boneCount > 0) 1f else 0f
                    GLES20.glUniform4f(
                        revealParamsLoc,
                        item.silhouetteRevealHeight,
                        SharedAvatarRevealCoordinator.DEFAULT_REVEAL_EDGE_WIDTH_M,
                        item.silhouetteNormalOffset,
                        useSkinFlag,
                    )
                }
                GlesGeometryBuilder.drawMesh(prog, item.mesh)
                continue
            }

            val glTexId = if (item.textureGlId != 0) item.textureGlId else tex.whiteTextureId
            if (glTexId != boundTex) {
                if (drawShadowState.shouldActivateTextureUnit(0)) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                }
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
                    if (drawShadowState.shouldActivateTextureUnit(1)) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                    }
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, normGlId)
                    boundNormalTex = normGlId
                }
                val mrGlId = if (item.hasMrMap && item.mrTexGlId != 0) item.mrTexGlId else tex.whiteTextureId
                if (mrGlId != boundMrTex) {
                    if (drawShadowState.shouldActivateTextureUnit(2)) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
                    }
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
                    if (drawShadowState.shouldActivateTextureUnit(3)) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
                    }
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, emGlId)
                    boundEmissiveTex = emGlId
                }
                val pbrParamsLoc = prog.uPbrParamsLoc
                val isPbrFlag = if (item.isPbr) 1f else 0f
                if (drawShadowState.shouldUploadPbrParams(pbrParamsLoc, item.metallic, item.roughness, isPbrFlag)) {
                    GLES20.glUniform4f(pbrParamsLoc, item.metallic, item.roughness, isPbrFlag, 0f)
                }
                val pbrFlagsLoc = prog.uPbrMapFlagsLoc
                if (drawShadowState.shouldUploadPbrMapFlags(
                        pbrFlagsLoc,
                        item.hasNormalMap,
                        item.hasMrMap,
                        item.hasEmissiveMap,
                    )
                ) {
                    GLES20.glUniform4f(
                        pbrFlagsLoc,
                        if (item.hasNormalMap) 1f else 0f,
                        if (item.hasMrMap) 1f else 0f,
                        if (item.hasEmissiveMap) 1f else 0f,
                        0f,
                    )
                }
                val pbrFlipLoc = prog.uPbrMapFlipYLoc
                val normalFlip = item.hasNormalMap && item.normalTexGlId != 0 && item.normalTexFlipY
                val mrFlip = item.hasMrMap && item.mrTexGlId != 0 && item.mrTexFlipY
                val emissiveFlip = item.hasEmissiveMap && item.emissiveTexGlId != 0 && item.emissiveTexFlipY
                if (drawShadowState.shouldUploadPbrMapFlipY(pbrFlipLoc, normalFlip, mrFlip, emissiveFlip)) {
                    GLES20.glUniform4f(
                        pbrFlipLoc,
                        if (normalFlip) 1f else 0f,
                        if (mrFlip) 1f else 0f,
                        if (emissiveFlip) 1f else 0f,
                        0f,
                    )
                }
                val normalScaleLoc = prog.uNormalScaleLoc
                if (drawShadowState.shouldUploadNormalScale(normalScaleLoc, item.normalScale)) {
                    GLES20.glUniform1f(normalScaleLoc, item.normalScale)
                }
                val occlusionStrengthLoc = prog.uOcclusionStrengthLoc
                if (drawShadowState.shouldUploadOcclusionStrength(occlusionStrengthLoc, item.occlusionStrength)) {
                    GLES20.glUniform1f(occlusionStrengthLoc, item.occlusionStrength)
                }
                uploadKhrUniform(
                    GlesDrawShadowState.KHR_SLOT_BASE,
                    prog.uKhrBaseXformLoc,
                    prog.uKhrBaseRotLoc,
                    item.baseKhr,
                )
                uploadKhrUniform(
                    GlesDrawShadowState.KHR_SLOT_NORMAL,
                    prog.uKhrNormalXformLoc,
                    prog.uKhrNormalRotLoc,
                    item.normalKhr,
                )
                uploadKhrUniform(
                    GlesDrawShadowState.KHR_SLOT_MR,
                    prog.uKhrMrXformLoc,
                    prog.uKhrMrRotLoc,
                    item.mrKhr,
                )
                uploadKhrUniform(
                    GlesDrawShadowState.KHR_SLOT_EMISSIVE,
                    prog.uKhrEmissiveXformLoc,
                    prog.uKhrEmissiveRotLoc,
                    item.emissiveKhr,
                )
                val legacyNormalUvLoc = prog.uLegacyNormalUvLoc
                if (drawShadowState.shouldUploadLegacyNormalUv(legacyNormalUvLoc, item.legacyNormalUv)) {
                    GLES20.glUniform1f(legacyNormalUvLoc, if (item.legacyNormalUv) 1f else 0f)
                }
                val legacySpecularModeLoc = prog.uLegacySpecularModeLoc
                if (drawShadowState.shouldUploadLegacySpecularMode(legacySpecularModeLoc, item.legacySpecularMode)) {
                    GLES20.glUniform1f(legacySpecularModeLoc, if (item.legacySpecularMode) 1f else 0f)
                }
                val specColorLoc = prog.uSpecColorLoc
                if (drawShadowState.shouldUploadSpecColor(
                        specColorLoc,
                        item.specColorR,
                        item.specColorG,
                        item.specColorB,
                    )
                ) {
                    GLES20.glUniform3f(specColorLoc, item.specColorR, item.specColorG, item.specColorB)
                }
                val specExpLoc = prog.uSpecExpLoc
                if (drawShadowState.shouldUploadSpecExp(specExpLoc, item.specExp)) {
                    GLES20.glUniform1f(specExpLoc, item.specExp)
                }
                val envIntensityLoc = prog.uEnvIntensityLoc
                if (drawShadowState.shouldUploadEnvIntensity(envIntensityLoc, item.envIntensity)) {
                    GLES20.glUniform1f(envIntensityLoc, item.envIntensity)
                }
            }
            val itemUsesEs3Shader = isEs3 && prog.glslVersionLabel == "gles30"
            val emissiveLoc = prog.uEmissiveFactorLoc
            if (emissiveLoc >= 0) {
                GlesPbrColorSpace.resolveEmissiveUniform(item, itemUsesEs3Shader, emissiveUniformBuf)
                if (drawShadowState.shouldUploadEmissiveFactor(
                        emissiveLoc,
                        emissiveUniformBuf[0],
                        emissiveUniformBuf[1],
                        emissiveUniformBuf[2],
                    )
                ) {
                    GLES20.glUniform3f(emissiveLoc, emissiveUniformBuf[0], emissiveUniformBuf[1], emissiveUniformBuf[2])
                }
            }
            val emissiveMaskLoc = prog.uEmissiveMaskLoc
            if (drawShadowState.shouldUploadEmissiveMask(emissiveMaskLoc, item.emissiveMask)) {
                GLES20.glUniform1f(emissiveMaskLoc, if (item.emissiveMask) 1f else 0f)
            }
            val modelLoc = prog.uModelLoc
            if (drawShadowState.shouldUploadModel(modelLoc, item.modelMatrix)) {
                GLES20.glUniformMatrix4fv(modelLoc, 1, false, item.modelMatrix, 0)
            }
            val colorLoc = prog.uColorLoc
            if (colorLoc >= 0) {
                GlesPbrColorSpace.resolveColorUniform(item, itemUsesEs3Shader, colorUniformBuf)
                if (drawShadowState.shouldUploadColor(
                        colorLoc,
                        colorUniformBuf[0],
                        colorUniformBuf[1],
                        colorUniformBuf[2],
                        colorUniformBuf[3],
                    )
                ) {
                    GLES20.glUniform4f(
                        colorLoc,
                        colorUniformBuf[0],
                        colorUniformBuf[1],
                        colorUniformBuf[2],
                        colorUniformBuf[3],
                    )
                }
            }
            val uvTransformLoc = prog.uUvTransformLoc
            val uvRotLoc = prog.uUvRotLoc
            if (item.textureAnim != null) {
                evaluateDrawItemUv(item, elapsedSeconds, uvAnimScratch)
                val repU = uvAnimScratch[DRAW_UV_REPEAT_U]
                val repV = uvAnimScratch[DRAW_UV_REPEAT_V]
                val offU = uvAnimScratch[DRAW_UV_OFFSET_U]
                val offV = uvAnimScratch[DRAW_UV_OFFSET_V]
                if (drawShadowState.shouldUploadUvTransform(uvTransformLoc, repU, repV, offU, offV)) {
                    GLES20.glUniform4f(uvTransformLoc, repU, repV, offU, offV)
                }
                val cosR = uvAnimScratch[DRAW_UV_COS_ROT]
                val sinR = uvAnimScratch[DRAW_UV_SIN_ROT]
                if (drawShadowState.shouldUploadUvRot(uvRotLoc, cosR, sinR)) {
                    GLES20.glUniform2f(uvRotLoc, cosR, sinR)
                }
            } else {
                if (drawShadowState.shouldUploadUvTransform(
                        uvTransformLoc,
                        item.repeatU,
                        item.repeatV,
                        item.offsetU,
                        item.offsetV,
                    )
                ) {
                    GLES20.glUniform4f(uvTransformLoc, item.repeatU, item.repeatV, item.offsetU, item.offsetV)
                }
                if (drawShadowState.shouldUploadUvRot(uvRotLoc, item.cosRot, item.sinRot)) {
                    GLES20.glUniform2f(uvRotLoc, item.cosRot, item.sinRot)
                }
            }
            val texFlipLoc = prog.uTexFlipYLoc
            val texFlip = item.textureGlId != 0 && item.textureFlipY
            if (drawShadowState.shouldUploadTexFlipY(texFlipLoc, texFlip)) {
                GLES20.glUniform1f(texFlipLoc, if (texFlip) 1f else 0f)
            }
            val colorTexLinearLoc = prog.uColorTexLinearLoc
            val baseTexLinear = item.textureGlId != 0 && item.textureGlId != tex.whiteTextureId && !item.textureIsSrgb
            val emissiveTexLinear = item.hasEmissiveMap && item.emissiveTexGlId != 0 && !item.emissiveTexIsSrgb
            if (drawShadowState.shouldUploadColorTexLinear(colorTexLinearLoc, baseTexLinear, emissiveTexLinear)) {
                GLES20.glUniform2f(
                    colorTexLinearLoc,
                    if (baseTexLinear) 1f else 0f,
                    if (emissiveTexLinear) 1f else 0f,
                )
            }
            val alphaCutoffLoc = prog.uAlphaCutoffLoc
            if (drawShadowState.shouldUploadAlphaCutoff(alphaCutoffLoc, item.alphaCutoff)) {
                GLES20.glUniform1f(alphaCutoffLoc, item.alphaCutoff)
            }
            val glowLoc = prog.uGlowLoc
            if (drawShadowState.shouldUploadGlow(glowLoc, item.glow)) {
                GLES20.glUniform1f(glowLoc, item.glow)
            }
            val fullbrightLoc = prog.uFullbrightLoc
            if (drawShadowState.shouldUploadFullbright(fullbrightLoc, item.fullbright)) {
                GLES20.glUniform1f(fullbrightLoc, if (item.fullbright) 1f else 0f)
            }

            GlesGeometryBuilder.drawMesh(prog, item.mesh)
        }

        if (drawShadowState.shouldRestoreCullFace()) {
            if (entryCullEnabled) GLES20.glEnable(GLES20.GL_CULL_FACE) else GLES20.glDisable(GLES20.GL_CULL_FACE)
        }
        if (drawShadowState.shouldRestoreTextureUnit0()) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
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
            hudPass?.virtualNodes(effectiveVisibleHudIds, ::hudTransformFor, width, height).orEmpty()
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
                strings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings.fromContext(context),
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
                effectiveVisibleHudIds,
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
        val telemetry = displayPowerMonitor.telemetry.value
        val force = vsyncDirty
        vsyncDirty = false
        val previousEffectiveArc = effectiveMaxAvatarComplexity()
        val syncResult = framePacing.syncDisplayTelemetry(
            telemetry = telemetry,
            vsyncMode = vsyncMode,
            frameRateCap = frameRateCap,
            batterySaverEnabled = batterySaverEnabled,
            forceSync = force,
        )
        if (syncResult.renderScaleDirty) {
            renderScaleDirty = true
        }
        if (syncResult.budgetTierChanged) {
            forceSync = true
        }
        lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = previousEffectiveArc,
            userMaxAvatarComplexity = avatarTracker.maxAvatarComplexity,
            avatarComplexityScale = currentBudget.avatarComplexityScale,
            deviceTier = deviceTier,
        ) {
            forceSync = true
        }
        if (syncResult.vsyncDirty) {
            presentationPacing.onVSyncDecisionChanged(syncResult.decision)
            val _ = glContext.setSwapInterval(
                GlesPresentationPacingPolicy.resolveFallbackSwapInterval(
                    decision = syncResult.decision,
                    supportsPresentationTime = glContext.supportsPresentationTime,
                ),
            )
            applySurfaceFrameRate(attachedSurface?.holder?.surface, syncResult.decision)
            performanceHintController.updateTargetFps(syncResult.decision.targetFps)
            stats = stats.copy(
                batterySaverActive = effectiveBatterySaver,
                vsyncStatus = syncResult.decision.statusBadge,
                targetFps = syncResult.decision.targetFps.roundToInt(),
            )
        }
        if (syncResult.preferPowerEfficiencyChanged || syncResult.vsyncDirty) {
            performanceHintController.setPreferPowerEfficiency(syncResult.preferPowerEfficiency)
        }
    }

    private fun applySurfaceFrameRate(
        surface: Surface?,
        decision: VSyncDecision,
    ) = surfaceFrameRateApplier.apply(surface, decision)

    internal fun objectSignature(
        o: SimObject,
        lod: String?,
        ownerKey: Long,
        maxBonesSupported: Int = GlesShaderCatalog.MAX_GPU_BONES_ES3,
        attachmentPoint: Int = 0,
    ): Int = computeGlesObjectSignature(
        o = o,
        lod = lod,
        ownerKey = ownerKey,
        gpuSkinningEnabled = gpuSkinningEnabled,
        maxBonesSupported = maxBonesSupported,
        attachmentPoint = attachmentPoint,
        animeshRootLocalId = session.scene.animeshRoot(o)?.localId ?: 0L,
        foliageTerrainKey = if (o.isGrass) FoliageMeshGenerator.terrainConformanceKey(o, session.heightmap) else 0L,
    )

    override fun trimMemory(aggressive: Boolean) {
        trimMemory(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    override fun trimMemory(tier: MemoryTrimTier) {
        trimDispatcher.requestTrim(tier)
    }

    internal fun memoryResidencySnapshot(): app.linkpoint.viewer.RendererMemoryResidency {
        if (destroyed) {
            return app.linkpoint.viewer.RendererMemoryResidency(0L, 0L, false, 0)
        }
        val geometryBytes = primCache.totalEstimatedBytes +
            foliageCache.totalEstimatedBytes +
            meshCache.totalEstimatedBytes +
            riggedMeshCache.totalEstimatedBytes +
            sculptCache.totalEstimatedBytes
        return app.linkpoint.viewer.RendererMemoryResidency(
            gpuTextureBytes = textures?.textureBytesUsed ?: 0L,
            gpuGeometryBytes = geometryBytes,
            pendingTrim = pendingTrim.isPending,
            drawnCount = drawn.size,
        )
    }

    override fun updateDeviceTier(tier: DeviceTier) {
        if (destroyed) return
        if (tier == deviceTier && !pendingDeviceTier.isPending) return
        pendingDeviceTier.request(tier)
    }

    override fun invalidateGpuCaches(
        flushTextures: Boolean,
        flushGeometry: Boolean,
        flushMedia: Boolean,
    ) {
        if (destroyed) return
        pendingGpuCacheFlush.request(
            flushTextures = flushTextures,
            flushGeometry = flushGeometry,
            flushMedia = flushMedia,
        )
    }

    private fun drainPendingTrimWhenStopped() {
        runGlesStoppedTrimDrain(
            destroyed = destroyed,
            isPending = pendingTrim.isPending,
            glInitialized = glInitialized,
            consumePendingTier = { val _ = pendingTrim.consumeTier() },
            makeCurrentOffscreenStatus = { glContext.makeCurrentOffscreenStatus() },
            drainTrim = { drainPendingTrim(fromStoppedHandler = true) },
            finishGl = { GLES20.glFinish() },
            onContextLost = ::handleContextLost,
        )
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val trimTier = pendingTrim.consumeTier() ?: return
        runGlesMemoryTrim(
            tier = trimTier,
            protectActiveFrame = !fromStoppedHandler && started,
            trimTextures = { tier, protect -> textures?.trimMemory(tier, protectActiveFrame = protect) },
            clearLegacyBumpLuminanceCache = {
                if (legacyBumpCache.clearLuminanceCache()) {
                    retainedDrawCache.invalidate()
                }
            },
            trimAndSweepGeometry = { aggressive ->
                val activeBuffers = collectActiveMeshBuffers()
                primCache.trim(aggressive, activeBuffers)
                foliageCache.trim(aggressive, activeBuffers)
                meshCache.trim(aggressive, activeBuffers)
                riggedMeshCache.trim(aggressive, activeBuffers)
                sculptCache.trim(aggressive, activeBuffers)
                primCache.sweepPending(activeBuffers) { it.destroy() }
                foliageCache.sweepPending(activeBuffers) { it.destroy() }
                meshCache.sweepPending(activeBuffers) { it.destroy() }
                riggedMeshCache.sweepPending(activeBuffers) { it.destroy() }
                sculptCache.sweepPending(activeBuffers) { it.destroy() }
            },
            releaseParticleBuffers = { envPasses?.releaseParticleBuffers() },
            releaseWeatherBuffers = { envPasses?.releaseWeatherBuffers() },
            releaseTerrainStagingBuffers = { envPasses?.releaseTerrainStagingBuffers() },
            releaseGeometryScratchBuffers = { GlesGeometryBuilder.releaseScratchBuffers() },
            clearSculptFaceCache = { pickingSupport.clearSculptFaceCache() },
            releasePostTargets = { postBloomPass?.releaseTargets() },
            releaseShadowTargets = { envPasses?.releaseShadowTargets() },
            refreshGpuMemoryStats = ::refreshGpuMemoryStatsAfterTrim,
        )
        refreshStatsAfterTrim(trimTier.isAggressive)
    }

    /**
     * [stats] VRAM fields are normally refreshed only by the render loop's
     * one-second FPS window, so after [stop] they keep reporting the
     * pre-trim value even though [drainPendingTrim] released the caches
     * and (on aggressive trim) the post/shadow pass targets. Recompute
     * them from the caches that actually remain so trim consumers (HUD,
     * PSS soak evaluator) see reclaimed residency instead of a stale
     * pre-trim snapshot.
     */
    private fun refreshStatsAfterTrim(aggressive: Boolean) {
        val textureBytes = (textures?.textureBytesUsed ?: 0L) +
            (textures?.mediaTextureBytesUsed ?: 0L)
        val geometryBytes = primCache.totalEstimatedBytes +
            foliageCache.totalEstimatedBytes +
            meshCache.totalEstimatedBytes +
            riggedMeshCache.totalEstimatedBytes +
            sculptCache.totalEstimatedBytes
        // Aggressive trim released the post/shadow targets above; the
        // estimator keys off feature flags, not live allocations, so it
        // would still count them. Non-aggressive trim keeps the targets.
        val passBufferBytes = if (aggressive) 0L else estimateShadowAndPassBufferBytes()
        val mib = 1024L * 1024L
        val trackedGpuMb = ((textureBytes + geometryBytes + passBufferBytes) / mib).toInt()
        stats = stats.copy(
            vramUsedMb = trackedGpuMb,
            trackedGpuMemoryMb = trackedGpuMb,
            textureMemoryMb = (textureBytes / mib).toInt(),
            geometryMemoryMb = (geometryBytes / mib).toInt(),
            shadowBufferMemoryMb = (passBufferBytes / mib).toInt(),
        )
    }

    private fun refreshGpuMemoryStatsAfterTrim() {
        val tex = textures
        val textureBytes = (tex?.textureBytesUsed ?: 0L) + (tex?.mediaTextureBytesUsed ?: 0L)
        val geometryBytes =
            primCache.totalEstimatedBytes +
                foliageCache.totalEstimatedBytes +
                meshCache.totalEstimatedBytes +
                riggedMeshCache.totalEstimatedBytes +
                sculptCache.totalEstimatedBytes
        val shadowBufferBytes = estimateShadowAndPassBufferBytes()
        frameTelemetry.recordGpuMemory(
            textureBytes = textureBytes,
            geometryBytes = geometryBytes,
            shadowBufferBytes = shadowBufferBytes,
        )
        val snap = frameTelemetry.snapshot(System.nanoTime())
        stats =
            stats.copy(
                vramUsedMb = snap.trackedGpuMemoryMb,
                textureMemoryMb = snap.textureMemoryMb,
                geometryMemoryMb = snap.geometryMemoryMb,
                shadowBufferMemoryMb = snap.shadowBufferMemoryMb,
                trackedGpuMemoryMb = snap.trackedGpuMemoryMb,
                predictivePreloadedMips = tex?.previewMipCount ?: 0,
                predictiveUpgradedMips = tex?.upgradedOnGpuCount ?: 0,
            )
    }

    internal fun drainPendingDeviceTier() {
        val nextTier = pendingDeviceTier.consume() ?: return
        if (nextTier == deviceTier) return
        val previousTier = deviceTier
        val previousEffectiveArc = effectiveMaxAvatarComplexity()
        deviceTier = nextTier
        if (shouldClearLegacyBumpLuminanceCacheOnDeviceTierChange(previousTier, nextTier) &&
            legacyBumpCache.clearLuminanceCache()
        ) {
            retainedDrawCache.invalidate()
        }
        envPasses?.releaseParticleBuffers()
        envPasses?.releaseWeatherBuffers()
        envPasses?.updateDeviceTier(nextTier)
        shaders?.updateWarmupPolicy(deviceTier = nextTier, shadowDetail = shadowDetail)
        textures?.updateDeviceTier(nextTier)
        val tierResult = framePacing.updateDeviceTier(nextTier)
        var effectiveArcChanged = false
        lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = previousEffectiveArc,
            userMaxAvatarComplexity = avatarTracker.maxAvatarComplexity,
            avatarComplexityScale = currentBudget.avatarComplexityScale,
            deviceTier = nextTier,
        ) {
            effectiveArcChanged = true
        }
        if (!currentBudget.predictivePreloadsAllowed) {
            predictivePreloadCoordinator.clearAll()
        }
        val tierBudget = recomputeMemoryBudgetForDeviceTier(lastResolvedBudget, nextTier)
        applyResolvedBudgetOnGlThread(tierBudget)
        vsyncDirty = true
        if (tierResult.renderScaleDirty) {
            renderScaleDirty = true
        }
        if ((surfaceScaleState.nativeWidth <= 0 || surfaceScaleState.nativeHeight <= 0) &&
            viewportWidth > 0 &&
            viewportHeight > 0
        ) {
            surfaceScaleState.onSurfaceChanged(viewportWidth, viewportHeight)
        }
        applySurfaceScaleIfNeeded(attachedSurface?.holder)
        if (tierResult.shadowsDirty || tierResult.postProcessingDirty || tierResult.budgetTierChanged || effectiveArcChanged) {
            forceSync = true
        }
        retainedDrawCache.invalidate()
    }

    private fun drainPendingBudget() {
        val budget = pendingBudget.consume() ?: return
        val effectiveBudget = if (budget.deviceTier == deviceTier) {
            budget
        } else {
            recomputeMemoryBudgetForDeviceTier(budget, deviceTier)
        }
        applyResolvedBudgetOnGlThread(effectiveBudget)
    }

    private fun applyResolvedBudgetOnGlThread(budget: MemoryBudgetProfile) {
        lastResolvedBudget = budget
        textures?.applyBudgetBytes(budget.gpuTextureBudgetBytes)
        val activeBuffers = collectActiveMeshBuffers()
        resizeAndSweepGpuGeometryCaches(
            budget = budget,
            primCache = primCache,
            foliageCache = foliageCache,
            meshCache = meshCache,
            riggedMeshCache = riggedMeshCache,
            sculptCache = sculptCache,
            activeEntries = activeBuffers,
        ) { it.destroy() }
    }

    private val pendingTextureEvictions = java.util.concurrent.ConcurrentLinkedQueue<UUID>()
    private val pendingLocalTextureEviction = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun evictTextures(ids: Collection<UUID>) {
        if (destroyed || ids.isEmpty()) return
        for (id in ids) {
            val _ = pendingTextureEvictions.add(id)
        }
    }

    override fun evictLocalTextures() {
        if (destroyed) return
        pendingLocalTextureEviction.set(true)
    }

    private fun drainPendingGpuCacheFlush() {
        if (pendingLocalTextureEviction.getAndSet(false)) {
            val _ = textures?.evictLocalTextures()
        }
        while (true) {
            val id = pendingTextureEvictions.poll() ?: break
            val _ = textures?.evictTexture(id)
        }
        val request = pendingGpuCacheFlush.consume() ?: return
        if (request.flushTextures) {
            predictivePreloadCoordinator.clearWarmQueue()
            textures?.flushCachedTextures()
            if (legacyBumpCache.clearLuminanceCache()) {
                retainedDrawCache.invalidate()
            }
        }
        if (request.flushMedia) {
            textures?.clearMediaTextures()
        }
        if (request.flushGeometry) {
            hudPass?.clearMembers()
            val it = drawn.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val d = entry.value
                if (d.geometryKind == "LLMesh" || d.geometryKind == "Sculpt") {
                    d.destroy()
                    it.remove()
                    dynamicDrawnIndex.remove(entry.key)
                    readyAttachmentsVersion++
                }
            }
            meshCache.evictAll()
            riggedMeshCache.evictAll()
            sculptCache.evictAll()
            val activeBuffers = collectActiveMeshBuffers()
            meshCache.sweepPending(activeBuffers) { it.destroy() }
            riggedMeshCache.sweepPending(activeBuffers) { it.destroy() }
            sculptCache.sweepPending(activeBuffers) { it.destroy() }
            pickingSupport.clearSculptFaceCache()
        }
        retainedDrawCache.invalidate()
        forceSync = true
    }

    private fun evictInactiveCachesOnRegionChange() {
        if (legacyBumpCache.clearLuminanceCache()) {
            retainedDrawCache.invalidate()
        }
        val activeBuffers = collectActiveMeshBuffers()
        primCache.trim(aggressive = true, activeFaces = activeBuffers)
        foliageCache.trim(aggressive = true, activeFaces = activeBuffers)
        meshCache.trim(aggressive = true, activeFaces = activeBuffers)
        riggedMeshCache.trim(aggressive = true, activeFaces = activeBuffers)
        sculptCache.trim(aggressive = true, activeFaces = activeBuffers)
        primCache.sweepPending(activeBuffers) { it.destroy() }
        foliageCache.sweepPending(activeBuffers) { it.destroy() }
        meshCache.sweepPending(activeBuffers) { it.destroy() }
        riggedMeshCache.sweepPending(activeBuffers) { it.destroy() }
        sculptCache.sweepPending(activeBuffers) { it.destroy() }
        pickingSupport.clearSculptFaceCache()
    }

    private fun collectActiveMeshBuffers(): Set<GlesMeshBuffer> {
        val active: MutableSet<GlesMeshBuffer> = Collections.newSetFromMap(IdentityHashMap())
        for (d in drawn.values) {
            active.addAll(d.faces)
        }
        waterPrimRenderer.collectActiveMeshBuffers(active)
        return active
    }

    private fun collectActiveTextureIds(): Set<UUID> {
        val active = HashSet<UUID>(drawn.size * 2)
        for (d in drawn.values) {
            for (id in d.appliedTextureIds) if (id != null) active += id
            for (id in d.appliedNormalIds) if (id != null) active += id
            for (id in d.appliedMrIds) if (id != null) active += id
            for (id in d.appliedEmissiveIds) if (id != null) active += id
        }
        envPasses?.collectActiveTextures(active)
        hudPass?.collectActiveTextures(active)
        for (key in particleBatches.keys) {
            active += key.first
        }
        return active
    }

    private fun touchIfUnbound(
        tex: GlesTextureCache,
        previous: UUID?,
        next: UUID?,
    ) {
        if (previous != null && previous != next) {
            tex.touch(previous)
        }
    }

    private fun touchDrawnTextures(d: GlesDrawnObject) {
        val tex = textures ?: return
        for (id in d.appliedTextureIds) if (id != null) tex.touch(id)
        for (id in d.appliedNormalIds) if (id != null) tex.touch(id)
        for (id in d.appliedMrIds) if (id != null) tex.touch(id)
        for (id in d.appliedEmissiveIds) if (id != null) tex.touch(id)
    }

    private fun reclaimRetiredGeometry() {
        if (primCache.pendingRetirementCount == 0 &&
            foliageCache.pendingRetirementCount == 0 &&
            meshCache.pendingRetirementCount == 0 &&
            riggedMeshCache.pendingRetirementCount == 0 &&
            sculptCache.pendingRetirementCount == 0
        ) {
            return
        }
        val activeBuffers = collectActiveMeshBuffers()
        primCache.sweepPending(activeBuffers) { it.destroy() }
        foliageCache.sweepPending(activeBuffers) { it.destroy() }
        meshCache.sweepPending(activeBuffers) { it.destroy() }
        riggedMeshCache.sweepPending(activeBuffers) { it.destroy() }
        sculptCache.sweepPending(activeBuffers) { it.destroy() }
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        _studioLightThermalCapActive.value = false
        cubemapCapture.onLifecycleStoppedOrDestroyed()
        trimDispatcher.cancel()
        stop()
        frameMetricsBridge.destroy()
        pssSampler.destroy()
        if (sharedPool.textureStreamer.onTexturePooled === sharedTexturePooledListener) {
            sharedPool.textureStreamer.onTexturePooled = null
        }
        predictivePreloadCoordinator.clearWarmQueue()
        categoryBeaconCollector.clear()
        pickingSupport.clearSculptFaceCache()
        viewportPicker.shutdown()
        bgPrepWorker.shutdown()
        performanceHintController.close()
        surfaceScaleState.reset()
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null

        if (glContext.makeCurrentOffscreen() || glContext.makeCurrentWindow()) {
            avatarRevealCoordinator.clear()
            pendingRiggedAttachmentOwners.clear()
            for (d in drawn.values) d.destroy()
            drawn.clear()
            dynamicDrawnIndex.clear()
            readyAttachmentsVersion++
            retainedDrawCache.clear()
            particleBatches.clear()
            primCache.destroyAll { it.destroy() }
            foliageCache.destroyAll { it.destroy() }
            meshCache.destroyAll { it.destroy() }
            riggedMeshCache.destroyAll { it.destroy() }
            sculptCache.destroyAll { it.destroy() }
            waterPrimRenderer.destroy()
            waterPrimSyncCache.clear()
            parcelOverlayRenderer.destroy()
            hudPass?.destroy()
            hudPass = null
            postBloomPass?.destroy()
            postBloomPass = null
            textures?.collectActiveTextureIds = null
            textures?.onBeforeDestroyTexture = null
            legacyBumpCache.onBeforeDestroyTexture = null
            envPasses?.destroy()
            envPasses = null
            textures?.destroy()
            textures = null
            legacyBumpCache.destroy()
            uniformBuffers.destroy()
            shaders?.destroy()
            shaders = null
        }
        particleStepCoordinator.clear()
        avatarTracker.clear()
        ownerTransformCache.clear()
        GlesGeometryBuilder.releaseScratchBuffers()
        glContext.destroy()
    }

    private fun createTouchController(): ViewportTouchController {
        val viewConfig = ViewConfiguration.get(context)
        val touchSlop = viewConfig.scaledTouchSlop.toFloat().coerceAtLeast(16f)
        val doubleTapSlop = viewConfig.scaledDoubleTapSlop.toFloat().coerceAtLeast(touchSlop * 2f)
        return ViewportTouchController(
            cameraRig = cameraRig,
            touchSlopPx = touchSlop,
            tapMaxDurationMs = ViewportTapDetector.DEFAULT_TAP_MAX_DURATION_MS,
            doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong().coerceAtLeast(150L),
            doubleTapSlopPx = doubleTapSlop,
            isHudEditActive = hudControls::isHudEditActive,
            onHudPinch = hudControls::onHudPinch,
            onHudPan = hudControls::onHudPan,
            onHudGrabDown = hudControls::onHudGrabDown,
            onHudGrabMove = hudControls::onHudGrabMove,
            onHudGrabUp = hudControls::onHudGrabUp,
            onHudGrabCancel = hudControls::onHudGrabCancel,
            onGizmoGrabDown = { _, x, y, toolType -> gizmoController.onGizmoGrabDown(x, y, toolType) },
            onGizmoGrabMove = { _, x, y -> gizmoController.onGizmoGrabMove(x, y) },
            onGizmoGrabUp = { _, x, y -> gizmoController.onGizmoGrabUp(x, y) },
            onGizmoGrabCancel = gizmoController::onGizmoGrabCancel,
            isHapticsEnabled = { hapticsEnabled },
            isDoubleTapEnabled = { doubleTapLandEnabled && !diagnosticPickMode },
            onFallbackTap = { view, x, y -> val _ = dispatchViewportTap(view, x, y) },
            onFallbackDoubleTap = { view, x, y -> val _ = dispatchViewportDoubleTap(view, x, y) },
            onStylusPrimaryButton = { view, x, y ->
                viewportPicker.dispatchStylusContextPick(view, x, y) { hit ->
                    (onStylusContextMenu ?: onWorldPick)?.invoke(hit)
                }
            },
            onSecondaryClick = { view, x, y ->
                val _ = viewportPicker.dispatchSecondaryPick(view, x, y)
            },
            onAltPrimaryFocusDown = { view, x, y ->
                viewportPicker.dispatchAltFocusPick(view, x, y)
            },
        )
    }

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

/**
 * Pure-Kotlin helper resolving `glClearColor` RGB for the active [StudioBackdropMode].
 * When [linearOutput] is true (ES 3.0 linear HDR offscreen `sceneFbo`), decodes the sRGB clear
 * color to linear so `POST_BLOOM` encodes it to display sRGB once during final composite.
 */
internal fun resolveGlesClearColor(
    backdrop: StudioBackdropMode,
    skyRgb: FloatArray,
    linearOutput: Boolean = false,
): FloatArray {
    val srgb =
        if (backdrop.overridesWorldSky) {
            floatArrayOf(backdrop.clearR, backdrop.clearG, backdrop.clearB)
        } else {
            skyRgb
        }
    if (!linearOutput) return srgb
    return floatArrayOf(
        DynamicSH.srgbToLinear(srgb[0].toDouble().coerceAtLeast(0.0)).toFloat(),
        DynamicSH.srgbToLinear(srgb[1].toDouble().coerceAtLeast(0.0)).toFloat(),
        DynamicSH.srgbToLinear(srgb[2].toDouble().coerceAtLeast(0.0)).toFloat(),
    )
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
            (d.isAnimesh && d.riggedSkin != null)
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
 * Returns `null` when every uploaded face is GPU-skinned (all entries `null`), or retains the
 * sparse per-face list containing only non-GPU-skinned [MeshFace]s for per-frame CPU skinning.
 */
internal fun selectGlesCpuSkinningFaces(uploadedCpuFaces: List<MeshFace?>): List<MeshFace?>? = if (uploadedCpuFaces.any { it != null }) uploadedCpuFaces else null

/**
 * Updates bone palettes or CPU-skinned vertices in place for a rigged [GlesDrawnObject].
 *
 * Returns `true` only when a backing `FloatArray` (or `faceBoneScratch` array) reference changed
 * (first allocation or size growth), indicating that cached [GlesDrawItem.boneMatrices] pointers
 * must be rebuilt. Steady-state in-place updates return `false`.
 */
internal fun computeGlesInitialPosedHalfExtents(
    jointBounds: MeshSkinner.JointBounds?,
    skin: LlMesh.MeshSkin,
    pose: AvatarPose,
    flattenBonePalette: (LlMesh.MeshSkin, AvatarPose) -> FloatArray,
    boundsScratch: FloatArray = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE),
    fallback: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
    margin: Float = MeshSkinner.DEFAULT_POSED_BOUNDS_MARGIN,
): Vec3 {
    if (jointBounds == null) return fallback
    val flat = flattenBonePalette(skin, pose)
    if (!MeshSkinner.evaluatePosedBounds(jointBounds, flat, boundsScratch, margin = margin)) {
        return fallback
    }
    val hx = abs(boundsScratch[0]) + abs(boundsScratch[3])
    val hy = abs(boundsScratch[1]) + abs(boundsScratch[4])
    val hz = abs(boundsScratch[2]) + abs(boundsScratch[5])
    if (!hx.isFinite() || !hy.isFinite() || !hz.isFinite()) {
        return fallback
    }
    return Vec3(hx, hy, hz)
}

internal fun updateGlesPosedBoundsFromPalette(
    d: GlesDrawnObject,
    flatPalette: FloatArray,
    boundsScratch: FloatArray,
    margin: Float = MeshSkinner.DEFAULT_POSED_BOUNDS_MARGIN,
): Boolean {
    val jb = d.jointBounds ?: return false
    if (!MeshSkinner.evaluatePosedBounds(jb, flatPalette, boundsScratch, margin = margin)) {
        return false
    }
    val hx = abs(boundsScratch[0]) + abs(boundsScratch[3])
    val hy = abs(boundsScratch[1]) + abs(boundsScratch[4])
    val hz = abs(boundsScratch[2]) + abs(boundsScratch[5])
    if (!hx.isFinite() || !hy.isFinite() || !hz.isFinite()) {
        return false
    }
    if (abs(d.localHalfExtents.x - hx) <= 1e-4f &&
        abs(d.localHalfExtents.y - hy) <= 1e-4f &&
        abs(d.localHalfExtents.z - hz) <= 1e-4f
    ) {
        return false
    }
    d.localHalfExtents = Vec3(hx, hy, hz)
    d.worldHalfExtents = Vec3(
        maxOf(0.04f, abs(d.appliedScale.x) * hx),
        maxOf(0.04f, abs(d.appliedScale.y) * hy),
        maxOf(0.04f, abs(d.appliedScale.z) * hz),
    )
    return true
}

internal fun computeGlesTextureTargetDimension(
    d: GlesDrawnObject,
    distMeters: Float,
    maxDimension: Int,
    discardBoost: Int,
    isAvatarOrAttachment: Boolean,
): Int {
    val radMeters = d.worldHalfExtents.length().coerceAtLeast(0.5f)
    return J2kHeader.recommendedTargetDimension(
        distanceMeters = distMeters,
        boundingRadiusMeters = radMeters,
        maxDimension = maxDimension,
        discardBoost = discardBoost,
        isAvatarOrAttachment = isAvatarOrAttachment,
    )
}

internal fun updateGlesRiggedPoseInPlace(
    d: GlesDrawnObject,
    skin: LlMesh.MeshSkin,
    pose: AvatarPose,
    rawFaces: List<MeshFace?>?,
    flattenBonePalette: (LlMesh.MeshSkin, AvatarPose, FloatArray?) -> FloatArray,
    updateStaticVertices: (GlesMeshBuffer, MeshFace) -> Unit,
): Boolean = updateGlesRiggedPoseInPlace(
    d = d,
    skin = skin,
    pose = pose,
    rawFaces = rawFaces,
    flattenBonePalette = flattenBonePalette,
    boundsScratch = null,
    updateStaticVertices = updateStaticVertices,
)

internal fun updateGlesRiggedPoseInPlace(
    d: GlesDrawnObject,
    skin: LlMesh.MeshSkin,
    pose: AvatarPose,
    rawFaces: List<MeshFace?>?,
    flattenBonePalette: (LlMesh.MeshSkin, AvatarPose, FloatArray?) -> FloatArray,
    boundsScratch: FloatArray?,
    updateStaticVertices: (GlesMeshBuffer, MeshFace) -> Unit,
    cpuSkinScratch: MeshSkinner.CpuSkinScratch? = null,
    updateStaticVerticesRaw: GlesWorldRenderer.GlesDynamicGeometryStepper.FlexiVertexUploader? = null,
): Boolean {
    fun skinAndUploadCpuFace(buffer: GlesMeshBuffer, rawFace: MeshFace, flatPal: FloatArray) {
        if (cpuSkinScratch != null && updateStaticVerticesRaw != null) {
            val written = MeshSkinner.skinFaceInto(rawFace, skin, pose, flatPal, cpuSkinScratch)
            if (written > 0) {
                updateStaticVerticesRaw.upload(
                    buffer,
                    written,
                    cpuSkinScratch.positions,
                    cpuSkinScratch.normals,
                    rawFace.uvs,
                    cpuSkinScratch.boundsMinMax,
                )
            }
            return
        }
        val n = rawFace.vertexCount
        val outPos = FloatArray(n * 3)
        val outNrm = FloatArray(n * 3)
        val _ = MeshSkinner.skinFaceInto(rawFace, skin, pose, flatPal, outPos, outNrm, cpuSkinScratch)
        updateStaticVertices(
            buffer,
            MeshFace(
                rawFace.faceIndex,
                outPos,
                outNrm,
                rawFace.uvs,
                rawFace.indices,
                rawFace.skinJoints,
                rawFace.skinWeights,
            ),
        )
    }

    val faceJoints = d.faceActiveJoints
    if (faceJoints != null) {
        val prevBoneScratch = d.boneScratch
        val flatPal = flattenBonePalette(skin, pose, prevBoneScratch)
        d.boneScratch = flatPal
        var refChanged = flatPal !== prevBoneScratch
        if (d.jointBounds != null) {
            val _ = updateGlesPosedBoundsFromPalette(
                d = d,
                flatPalette = flatPal,
                boundsScratch = boundsScratch ?: FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE),
            )
        }
        val prevFaceScratch = d.faceBoneScratch
        val scratch =
            prevFaceScratch?.takeIf { it.size == d.faces.size }
                ?: arrayOfNulls<FloatArray?>(d.faces.size).also {
                    d.faceBoneScratch = it
                    refChanged = true
                }
        for (i in d.faces.indices) {
            val active = faceJoints.getOrNull(i)
            if (active != null && d.faces[i].isRigged) {
                val prevFaceArr = scratch[i]
                val nextFaceArr = MeshSkinner.flattenCompactedPalette(flatPal, active, prevFaceArr)
                scratch[i] = nextFaceArr
                if (nextFaceArr !== prevFaceArr) {
                    refChanged = true
                }
            } else if (rawFaces != null) {
                val rawFace =
                    rawFaces.getOrNull(i)?.takeIf { it.faceIndex == d.faces[i].faceIndex }
                        ?: rawFaces.firstOrNull { it != null && it.faceIndex == d.faces[i].faceIndex }
                        ?: rawFaces.getOrNull(i)
                if (rawFace != null) {
                    skinAndUploadCpuFace(d.faces[i], rawFace, flatPal)
                }
            }
        }
        return refChanged
    }
    if (d.isGpuSkinned) {
        val prevBoneScratch = d.boneScratch
        val flatPal = flattenBonePalette(skin, pose, prevBoneScratch)
        d.boneScratch = flatPal
        if (d.jointBounds != null) {
            val _ = updateGlesPosedBoundsFromPalette(
                d = d,
                flatPalette = flatPal,
                boundsScratch = boundsScratch ?: FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE),
            )
        }
        return flatPal !== prevBoneScratch
    }
    if (d.jointBounds == null && rawFaces == null) return false
    val flatPal = flattenBonePalette(skin, pose, d.boneScratch)
    d.boneScratch = flatPal
    if (d.jointBounds != null) {
        val _ = updateGlesPosedBoundsFromPalette(
            d = d,
            flatPalette = flatPal,
            boundsScratch = boundsScratch ?: FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE),
        )
    }
    if (rawFaces == null) return false
    for (i in d.faces.indices) {
        val rawFace = rawFaces.getOrNull(i) ?: continue
        skinAndUploadCpuFace(d.faces[i], rawFace, flatPal)
    }
    return false
}

/**
 * True while the retained GLES draw cache must keep rebuilding instead of
 * reusing the previous frame's buckets: either draw textures are still
 * streaming, or an avatar is still in its loading-silhouette / reveal phase.
 * Retaining buckets built during avatar LOADING froze avatars as silhouette
 * blobs (attachments gated off, load timeout never re-evaluated) whenever no
 * texture upload or scene change happened to invalidate the cache.
 */
internal fun glesDrawCacheHasPendingWork(
    hasPendingDrawTextures: Boolean,
    hasLoadingOrRevealingAvatars: Boolean,
): Boolean = hasPendingDrawTextures || hasLoadingOrRevealingAvatars

/**
 * Pure-Kotlin helper deciding whether [RetainedGlesDrawCache] should be invalidated before drawing
 * a frame based on whether an incremental texture-binding update encountered a structural change
 * (avatar loading silhouette reveal, fully transparent face hide, or debug highlight transition) or
 * whether new PBR / legacy materials arrived, rather than invalidating on every texture upload.
 */
internal fun shouldInvalidateDrawCacheForTextures(
    textureUpdateRequiresRebuild: Boolean,
    hasPendingDrawTextures: Boolean,
    materialVersion: Long,
    lastMaterialVersion: Long,
    legacyMaterialVersion: Long = 0L,
    lastLegacyMaterialVersion: Long = 0L,
): Boolean = textureUpdateRequiresRebuild ||
    (hasPendingDrawTextures && materialVersion != lastMaterialVersion) ||
    legacyMaterialVersion != lastLegacyMaterialVersion

internal data class GlesSunShadowPrograms(
    val depth: GlesProgram? = null,
    val riggedDepth: GlesProgram? = null,
    val maskedDepth: GlesProgram? = null,
    val maskedRiggedDepth: GlesProgram? = null,
)

/**
 * Pure-Kotlin helper deferring sun shadow shader lookups until [shouldRenderGlesSunShadowMap]
 * returns `true` so disabled shadow passes never consume per-frame compile budget.
 */
internal fun resolveGlesSunShadowPrograms(
    lib: GlesShaderLibrary,
    isEs3: Boolean,
    shadowDetail: Int,
    batterySaverEnabled: Boolean,
    sunCascadeReduction: Int = 0,
    gpuOverloaded: Boolean = false,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): GlesSunShadowPrograms {
    if (!shouldRenderGlesSunShadowMap(
            isEs3 = isEs3,
            shadowDetail = shadowDetail,
            batterySaverEnabled = batterySaverEnabled,
            sunCascadeReduction = sunCascadeReduction,
            gpuOverloaded = gpuOverloaded,
            deviceTier = deviceTier,
        )
    ) {
        return GlesSunShadowPrograms()
    }
    return GlesSunShadowPrograms(
        depth = lib[GlesShaderProgramId.SHADOW_DEPTH],
        riggedDepth = lib[GlesShaderProgramId.SHADOW_RIGGED],
        maskedDepth = lib[GlesShaderProgramId.SHADOW_DEPTH_MASKED],
        maskedRiggedDepth = lib[GlesShaderProgramId.SHADOW_RIGGED_MASKED],
    )
}

/**
 * Pure-Kotlin helper gating `POST_BLOOM` shader lookup behind ES 3.0 availability, FBO health,
 * and active optional post-processing so ES 2.0 and constrained devices never compile it.
 */
internal fun resolveGlesOffscreenPostProgram(
    lib: GlesShaderLibrary,
    isEs3: Boolean,
    fboBroken: Boolean = false,
    bloomEnabled: Boolean,
    gradeActive: Boolean,
    allowOptionalPost: Boolean,
): GlesProgram? {
    if (!isEs3 || fboBroken || !(bloomEnabled || gradeActive) || !allowOptionalPost) {
        return null
    }
    return lib[GlesShaderProgramId.POST_BLOOM]
}

/**
 * Pure-Kotlin gate deciding whether optional OpenGL ES passes (offscreen bloom, depth of field,
 * sky aurora, god rays, and weather precipitation) may execute on the active power mode,
 * [DeviceTier], governor budget, and GPU load state.
 */
internal fun isGlesOptionalPostAllowed(
    batterySaverEnabled: Boolean,
    deviceTier: DeviceTier,
    allowOptionalPostFx: Boolean = true,
    gpuOverloaded: Boolean = false,
): Boolean = !batterySaverEnabled && deviceTier != DeviceTier.CONSTRAINED && allowOptionalPostFx && !gpuOverloaded

internal const val GLES_GOD_RAYS_MIN_STRENGTH: Float = 0.004f

/**
 * Pure-Kotlin gate deciding whether OpenGL ES screen-space crepuscular god rays may execute
 * for the active viewport pass. Screen-space overlays must be disabled in 360-degree cubemap
 * capture and side-by-side stereo preview passes so mono-projected sun coordinates do not
 * create phantom bursts or binocular mismatch.
 */
internal fun shouldDrawGlesGodRays(
    allowScreenSpaceOverlays: Boolean,
    showSky: Boolean,
    studioOverride: Boolean,
    showGodRays: Boolean,
    isolatedLocalId: Long?,
    godRaysStrength: Float,
    batterySaverEnabled: Boolean,
    deviceTier: DeviceTier,
    allowOptionalPostFx: Boolean = true,
    gpuOverloaded: Boolean = false,
): Boolean = allowScreenSpaceOverlays &&
    showSky &&
    !studioOverride &&
    showGodRays &&
    isolatedLocalId == null &&
    isGlesOptionalPostAllowed(
        batterySaverEnabled = batterySaverEnabled,
        deviceTier = deviceTier,
        allowOptionalPostFx = allowOptionalPostFx,
        gpuOverloaded = gpuOverloaded,
    ) &&
    godRaysStrength > GLES_GOD_RAYS_MIN_STRENGTH

/**
 * Resolve the OpenGL ES surface render scale factor from [RenderTierPolicy], Battery Saver,
 * thermal throttling, and Picture-in-Picture state, returning `1.0f` on [DeviceTier.STANDARD]
 * and [DeviceTier.HIGH_END] when no power, thermal, or PiP cap is active.
 */
internal fun resolveGlesSurfaceScale(
    deviceTier: DeviceTier,
    batterySaverEnabled: Boolean = false,
    pictureInPictureMode: Boolean = false,
    thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
): Float {
    val policy = RenderTierPolicy.forTier(deviceTier)
    val modeCap = when {
        pictureInPictureMode -> WorldRenderOptimization.PIP_MAX_RES_SCALE

        batterySaverEnabled || thermalTier == ThermalHeadroomTier.THROTTLED ->
            WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE

        else -> policy.dynamicResMaxScale
    }
    return minOf(policy.dynamicResMaxScale, modeCap)
}

/**
 * Compute scaled pixel dimensions for `SurfaceHolder.setFixedSize` clamped to at least 1x1 px.
 */
internal fun resolveGlesScaledSurfaceSize(
    nativeWidth: Int,
    nativeHeight: Int,
    scale: Float,
): Pair<Int, Int> {
    val clampedScale = scale.coerceIn(0.50f, 1.0f)
    val scaledW = (nativeWidth.coerceAtLeast(1) * clampedScale).roundToInt().coerceAtLeast(1)
    val scaledH = (nativeHeight.coerceAtLeast(1) * clampedScale).roundToInt().coerceAtLeast(1)
    return scaledW to scaledH
}

/**
 * Pure-Kotlin gate deciding whether [GlesWorldRenderer] should allocate an offscreen scaled
 * `sceneFbo` and blit to default framebuffer `0`.
 *
 * [DeviceTier.CONSTRAINED] devices already disallow optional post-processing and scale directly
 * through `SurfaceHolder.setFixedSize`, so bypassing offscreen `sceneFbo` avoids VRAM allocation
 * and per-frame full-screen blits while preserving offscreen scaling on [DeviceTier.STANDARD] and
 * [DeviceTier.HIGH_END].
 */
internal fun shouldUseGlesOffscreenScaledScene(
    isEs3: Boolean,
    fboBroken: Boolean,
    targetScale: Float,
    deviceTier: DeviceTier,
    fixedSurfaceScaled: Boolean,
    allowOptionalPost: Boolean,
): Boolean {
    if (!isEs3 || fboBroken || targetScale >= 0.999f) return false
    if (deviceTier == DeviceTier.CONSTRAINED && fixedSurfaceScaled && !allowOptionalPost) return false
    return true
}

/**
 * Resolve the next [GlesSurfaceScaleAction] for [GlesWorldRenderer] across all device tiers.
 *
 * Healthy OpenGL ES 3.0 devices on [DeviceTier.STANDARD] and [DeviceTier.HIGH_END] scale offscreen
 * in [GlesPostBloomPass] instead of mutating the `SurfaceHolder` buffer size; if fixed-size scaling
 * was previously active (e.g. before upgrading from [DeviceTier.CONSTRAINED] or entering healthy
 * ES 3.0 mode), this resets [surfaceScaleState] and returns [GlesSurfaceScaleAction.RESTORE_NATIVE]
 * once so the caller restores layout sizing via `SurfaceHolder.setSizeFromLayout()`.
 *
 * [DeviceTier.CONSTRAINED] devices always use fixed-size surface scaling even on healthy ES 3.0
 * contexts so the display compositor handles scaling without offscreen `sceneFbo` VRAM or blit
 * overhead.
 */
internal fun resolveGlesWorldSurfaceScaleAction(
    surfaceScaleState: GlesSurfaceScaleState,
    isHealthyEs3Fbo: Boolean,
    deviceTier: DeviceTier,
    batterySaverEnabled: Boolean = false,
    pictureInPictureMode: Boolean = false,
    thermalTier: ThermalHeadroomTier = ThermalHeadroomTier.NORMAL,
): GlesSurfaceScaleAction {
    if (isHealthyEs3Fbo && deviceTier != DeviceTier.CONSTRAINED) {
        if (!surfaceScaleState.fixedSizeApplied) return GlesSurfaceScaleAction.NO_OP
        surfaceScaleState.reset()
        return GlesSurfaceScaleAction.RESTORE_NATIVE
    }
    return surfaceScaleState.resolveAction(
        deviceTier = deviceTier,
        batterySaverEnabled = batterySaverEnabled,
        pictureInPictureMode = pictureInPictureMode,
        thermalTier = thermalTier,
    )
}

/**
 * Pure-Kotlin transform updater backing `GlesWorldRenderer.updateObjectTransform`.
 * Returns early without mutating [d] when `attachmentWorldTransform` returns `null`
 * (e.g. a linkset child arriving before its attachment root), matching Filament's `WorldRenderer`.
 */
internal fun updateGlesObjectTransform(
    d: GlesDrawnObject,
    o: SimObject,
    pos: Vec3,
    rot: Quat,
    ownerAv: SimObject?,
    attachRoot: SimObject?,
    avatarTracker: SharedAvatarPoseCoordinator,
    scene: SceneStore,
    attachmentScratch: SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch? = null,
    txScratch: FloatArray? = null,
) {
    val px: Float
    val py: Float
    val pz: Float
    val qx: Float
    val qy: Float
    val qz: Float
    val qw: Float
    val sx: Float
    val sy: Float
    val sz: Float
    when {
        o.isAvatar -> {
            px = pos.x
            py = pos.y
            pz = pos.z
            qx = rot.x
            qy = rot.y
            qz = rot.z
            qw = rot.w
            sx = 1f
            sy = 1f
            sz = 1f
        }

        ownerAv != null && attachRoot != null -> {
            val scratch = attachmentScratch ?: SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch()
            val ok =
                avatarTracker.attachmentWorldTransformInto(
                    avatar = ownerAv,
                    avatarWorldPos = pos,
                    avatarWorldRot = rot,
                    attachRoot = attachRoot,
                    member = o,
                    scene = scene,
                    isRigged = d.isRiggedAttachment,
                    out = scratch,
                    isAnimesh = d.isAnimesh && d.riggedSkin != null,
                )
            if (!ok) return
            px = scratch.px
            py = scratch.py
            pz = scratch.pz
            qx = scratch.qx
            qy = scratch.qy
            qz = scratch.qz
            qw = scratch.qw
            sx = scratch.sx
            sy = scratch.sy
            sz = scratch.sz
        }

        d.isAnimesh -> {
            val rootWt = if (d.animeshRootLocalId != null && d.animeshRootLocalId != o.localId) {
                scene.get(d.animeshRootLocalId)?.let { scene.worldTransform(it) }
            } else {
                null
            }
            val effectivePos = rootWt?.first ?: pos
            val effectiveRot = rootWt?.second ?: rot
            px = effectivePos.x
            py = effectivePos.y
            pz = effectivePos.z
            qx = effectiveRot.x
            qy = effectiveRot.y
            qz = effectiveRot.z
            qw = effectiveRot.w
            sx = 1f
            sy = 1f
            sz = 1f
        }

        else -> {
            px = pos.x
            py = pos.y
            pz = pos.z
            qx = rot.x
            qy = rot.y
            qz = rot.z
            qw = rot.w
            sx = abs(o.scale.x)
            sy = abs(o.scale.y)
            sz = abs(o.scale.z)
        }
    }
    val matrixOut = txScratch ?: FloatArray(16)
    Geometry.transform(px, py, pz, qx, qy, qz, qw, sx, sy, sz, out = matrixOut)
    if (matrixOut.contentEquals(d.tx)) {
        return
    }
    matrixOut.copyInto(d.tx, destinationOffset = 0, startIndex = 0, endIndex = 16)
    d.appliedAttachmentTransformSignature = SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
    d.worldCenterPos = Vec3(px, py, pz)
    d.worldCenterRot = Quat(qx, qy, qz, qw)
    d.appliedScale = Vec3(sx, sy, sz)
    d.worldHalfExtents =
        Vec3(
            maxOf(0.04f, abs(sx) * d.localHalfExtents.x),
            maxOf(0.04f, abs(sy) * d.localHalfExtents.y),
            maxOf(0.04f, abs(sz) * d.localHalfExtents.z),
        )
}

/**
 * Pure-Kotlin geometry signature helper for [GlesWorldRenderer] and [GlesHudPass].
 * Keyed by [maxBonesSupported] so rigged VBOs rebuild immediately if deferred `RIGGED_MESH`
 * compilation falls back from ES 3.0 (56 bones) to ES 2.0 (24 bones), while callers that omit
 * [maxBonesSupported] (such as HUD prims) keep a stable default signature.
 * Includes [attachmentPoint] so moving an attachment between slots invalidates cached render state.
 */
internal fun computeGlesObjectSignature(
    o: SimObject,
    lod: String?,
    ownerKey: Long,
    gpuSkinningEnabled: Boolean = false,
    maxBonesSupported: Int = GlesShaderCatalog.MAX_GPU_BONES_ES3,
    attachmentPoint: Int = 0,
    animeshRootLocalId: Long = if (o.isAnimesh) o.localId else 0L,
    foliageTerrainKey: Long = 0L,
): Int {
    var h = o.pcode.hashCode()
    h = h * 31 + (o.treeSpecies ?: -1)
    h = h * 31 + foliageTerrainKey.hashCode()
    h = h * 31 + (o.sculpt?.hashCode() ?: o.params.hashCode())
    h = h * 31 + (lod?.hashCode() ?: 0)
    h = h * 31 + Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
    h = h * 31 + (PlanarUvProjector.cacheKey(o.textures, o.scale)?.hashCode() ?: 0)
    h = h * 31 + ownerKey.hashCode()
    h = h * 31 + attachmentPoint
    h = h * 31 + (if (o.flexible != null) 1 else 0)
    h = h * 31 + (if (o.isAnimesh) 1 else 0)
    h = h * 31 + animeshRootLocalId.hashCode()
    h = h * 31 + (if (gpuSkinningEnabled) 1 else 0)
    h = h * 31 + maxBonesSupported
    return h
}

/**
 * Pure-Kotlin draw-loop shadow-state tracker allocated once on [GlesWorldRenderer] to skip
 * redundant `GLES20.glUniform*` and `GLES20.glActiveTexture` JNI calls when consecutive draw
 * items share unchanged state.
 *
 * All fields are primitives or fixed-size primitive arrays (zero per-draw allocations).
 * Negative uniform locations (`loc < 0`, e.g. absent PBR uniforms on ES 2.0 fallback) skip both
 * state mutation and uploads. IEEE-754 `Float.NaN != Float.NaN` naturally forces re-upload.
 */
internal class GlesDrawShadowState {
    var activeTextureUnit: Int = -1
        private set

    private var lastUboBoneMatrices: FloatArray? = null
    private var lastUboBoneCount: Int = -1
    private var entryCullEnabled: Boolean = true
    private var currentCullEnabled: Boolean = true

    val isCullFaceEnabled: Boolean get() = currentCullEnabled

    private var lastBoneMatrices: FloatArray? = null
    private var lastBoneCount: Int = -1

    private var pbrParamsValid = false
    private var lastMetallic = 0f
    private var lastRoughness = 0f
    private var lastIsPbrFlag = 0f

    private var lastPbrMapFlagsMask = -1
    private var lastPbrMapFlipYMask = -1

    private var normalScaleValid = false
    private var lastNormalScale = 1f

    private var occlusionStrengthValid = false
    private var lastOcclusionStrength = 0f

    private val khrXformValid = BooleanArray(KHR_SLOT_COUNT)
    private val khrOffsetU = FloatArray(KHR_SLOT_COUNT)
    private val khrOffsetV = FloatArray(KHR_SLOT_COUNT)
    private val khrScaleU = FloatArray(KHR_SLOT_COUNT)
    private val khrScaleV = FloatArray(KHR_SLOT_COUNT)

    private val khrRotValid = BooleanArray(KHR_SLOT_COUNT)
    private val khrRotation = FloatArray(KHR_SLOT_COUNT)

    private var emissiveValid = false
    private var lastEmissiveR = 0f
    private var lastEmissiveG = 0f
    private var lastEmissiveB = 0f

    private var lastEmissiveMask = -1
    private var lastLegacyNormalUv = -1
    private var lastLegacySpecularMode = -1

    private var specColorValid = false
    private var lastSpecColorR = 0f
    private var lastSpecColorG = 0f
    private var lastSpecColorB = 0f

    private var specExpValid = false
    private var lastSpecExp = 0f

    private var envIntensityValid = false
    private var lastEnvIntensity = 0f

    private var lastModelMatrix: FloatArray? = null

    private var colorValid = false
    private var lastColorR = 0f
    private var lastColorG = 0f
    private var lastColorB = 0f
    private var lastColorA = 0f

    private var uvTransformValid = false
    private var lastRepeatU = 0f
    private var lastRepeatV = 0f
    private var lastOffsetU = 0f
    private var lastOffsetV = 0f

    private var uvRotValid = false
    private var lastCosRot = 0f
    private var lastSinRot = 0f

    private var lastTexFlipY = -1
    private var lastColorTexLinearMask = -1

    private var alphaCutoffValid = false
    private var lastAlphaCutoff = 0f

    private var glowValid = false
    private var lastGlow = 0f

    private var lastFullbright = -1

    /**
     * Reset all per-program uniform shadow state, pass-level UBO bone tracking, cull-face state,
     * and mark the active texture unit unknown for a new bucket pass.
     */
    fun beginPass(initialCullEnabled: Boolean = true) {
        reset()
        activeTextureUnit = -1
        lastUboBoneMatrices = null
        lastUboBoneCount = -1
        entryCullEnabled = initialCullEnabled
        currentCullEnabled = initialCullEnabled
    }

    /** Reset all per-program uniform shadow state (called on every `prog !== activeProg` switch or new pass). */
    fun reset() {
        lastBoneMatrices = null
        lastBoneCount = -1
        pbrParamsValid = false
        lastPbrMapFlagsMask = -1
        lastPbrMapFlipYMask = -1
        normalScaleValid = false
        occlusionStrengthValid = false
        khrXformValid.fill(false)
        khrRotValid.fill(false)
        emissiveValid = false
        lastEmissiveMask = -1
        lastLegacyNormalUv = -1
        lastLegacySpecularMode = -1
        specColorValid = false
        specExpValid = false
        envIntensityValid = false
        lastModelMatrix = null
        colorValid = false
        uvTransformValid = false
        uvRotValid = false
        lastTexFlipY = -1
        lastColorTexLinearMask = -1
        alphaCutoffValid = false
        glowValid = false
        lastFullbright = -1
    }

    fun shouldActivateTextureUnit(unit: Int): Boolean {
        if (activeTextureUnit == unit) return false
        activeTextureUnit = unit
        return true
    }

    /**
     * Returns true if a non-zero texture unit (1..4) is currently active so `drawBucket()` can
     * restore `GL_TEXTURE0` before returning to downstream passes (water, particles, HUD).
     */
    fun shouldRestoreTextureUnit0(): Boolean {
        if (activeTextureUnit <= 0) return false
        activeTextureUnit = 0
        return true
    }

    fun shouldChangeCullFace(wantCull: Boolean): Boolean {
        if (wantCull == currentCullEnabled) return false
        currentCullEnabled = wantCull
        return true
    }

    /**
     * Returns true if `GL_CULL_FACE` currently differs from the pass-entry state so `drawBucket()`
     * can restore it before returning to downstream passes.
     */
    fun shouldRestoreCullFace(): Boolean {
        if (currentCullEnabled == entryCullEnabled) return false
        currentCullEnabled = entryCullEnabled
        return true
    }

    /**
     * Pass-level UBO bone upload tracker: returns true when either the bone array reference or
     * uploaded bone [count] differs from the last UBO upload in this pass. Persists across
     * per-program [reset] calls because the bone UBO binding is shared across programs.
     */
    fun shouldUploadBoneUbo(boneMatrices: FloatArray, count: Int): Boolean {
        if (count <= 0) return false
        if (lastUboBoneMatrices === boneMatrices && lastUboBoneCount == count) return false
        lastUboBoneMatrices = boneMatrices
        lastUboBoneCount = count
        return true
    }

    fun shouldUploadBones(loc: Int, boneMatrices: FloatArray, count: Int): Boolean {
        if (loc < 0) return false
        if (lastBoneMatrices === boneMatrices && lastBoneCount == count) return false
        lastBoneMatrices = boneMatrices
        lastBoneCount = count
        return true
    }

    fun shouldUploadPbrParams(loc: Int, metallic: Float, roughness: Float, isPbrFlag: Float): Boolean {
        if (loc < 0) return false
        if (pbrParamsValid &&
            lastMetallic == metallic &&
            lastRoughness == roughness &&
            lastIsPbrFlag == isPbrFlag
        ) {
            return false
        }
        pbrParamsValid = true
        lastMetallic = metallic
        lastRoughness = roughness
        lastIsPbrFlag = isPbrFlag
        return true
    }

    fun shouldUploadPbrMapFlags(
        loc: Int,
        hasNormalMap: Boolean,
        hasMrMap: Boolean,
        hasEmissiveMap: Boolean,
    ): Boolean {
        if (loc < 0) return false
        val mask =
            (if (hasNormalMap) 1 else 0) or
                (if (hasMrMap) 2 else 0) or
                (if (hasEmissiveMap) 4 else 0)
        if (mask == lastPbrMapFlagsMask) return false
        lastPbrMapFlagsMask = mask
        return true
    }

    fun shouldUploadPbrMapFlipY(
        loc: Int,
        normalFlip: Boolean,
        mrFlip: Boolean,
        emissiveFlip: Boolean,
    ): Boolean {
        if (loc < 0) return false
        val mask =
            (if (normalFlip) 1 else 0) or
                (if (mrFlip) 2 else 0) or
                (if (emissiveFlip) 4 else 0)
        if (mask == lastPbrMapFlipYMask) return false
        lastPbrMapFlipYMask = mask
        return true
    }

    fun shouldUploadNormalScale(loc: Int, normalScale: Float): Boolean {
        if (loc < 0) return false
        if (normalScaleValid && lastNormalScale == normalScale) return false
        normalScaleValid = true
        lastNormalScale = normalScale
        return true
    }

    fun shouldUploadOcclusionStrength(loc: Int, occlusionStrength: Float): Boolean {
        if (loc < 0) return false
        if (occlusionStrengthValid && lastOcclusionStrength == occlusionStrength) return false
        occlusionStrengthValid = true
        lastOcclusionStrength = occlusionStrength
        return true
    }

    fun shouldUploadKhrXform(
        slot: Int,
        loc: Int,
        offsetU: Float,
        offsetV: Float,
        scaleU: Float,
        scaleV: Float,
    ): Boolean {
        if (loc < 0) return false
        if (khrXformValid[slot] &&
            khrOffsetU[slot] == offsetU &&
            khrOffsetV[slot] == offsetV &&
            khrScaleU[slot] == scaleU &&
            khrScaleV[slot] == scaleV
        ) {
            return false
        }
        khrXformValid[slot] = true
        khrOffsetU[slot] = offsetU
        khrOffsetV[slot] = offsetV
        khrScaleU[slot] = scaleU
        khrScaleV[slot] = scaleV
        return true
    }

    fun shouldUploadKhrRot(slot: Int, loc: Int, rotation: Float): Boolean {
        if (loc < 0) return false
        if (khrRotValid[slot] && khrRotation[slot] == rotation) return false
        khrRotValid[slot] = true
        khrRotation[slot] = rotation
        return true
    }

    fun shouldUploadEmissiveFactor(loc: Int, r: Float, g: Float, b: Float): Boolean {
        if (loc < 0) return false
        if (emissiveValid && lastEmissiveR == r && lastEmissiveG == g && lastEmissiveB == b) {
            return false
        }
        emissiveValid = true
        lastEmissiveR = r
        lastEmissiveG = g
        lastEmissiveB = b
        return true
    }

    fun shouldUploadEmissiveMask(loc: Int, emissiveMask: Boolean): Boolean {
        if (loc < 0) return false
        val v = if (emissiveMask) 1 else 0
        if (v == lastEmissiveMask) return false
        lastEmissiveMask = v
        return true
    }

    fun shouldUploadLegacyNormalUv(loc: Int, legacyNormalUv: Boolean): Boolean {
        if (loc < 0) return false
        val v = if (legacyNormalUv) 1 else 0
        if (v == lastLegacyNormalUv) return false
        lastLegacyNormalUv = v
        return true
    }

    fun shouldUploadLegacySpecularMode(loc: Int, legacySpecularMode: Boolean): Boolean {
        if (loc < 0) return false
        val v = if (legacySpecularMode) 1 else 0
        if (v == lastLegacySpecularMode) return false
        lastLegacySpecularMode = v
        return true
    }

    fun shouldUploadSpecColor(loc: Int, r: Float, g: Float, b: Float): Boolean {
        if (loc < 0) return false
        if (specColorValid && lastSpecColorR == r && lastSpecColorG == g && lastSpecColorB == b) {
            return false
        }
        specColorValid = true
        lastSpecColorR = r
        lastSpecColorG = g
        lastSpecColorB = b
        return true
    }

    fun shouldUploadSpecExp(loc: Int, specExp: Float): Boolean {
        if (loc < 0) return false
        if (specExpValid && lastSpecExp == specExp) return false
        specExpValid = true
        lastSpecExp = specExp
        return true
    }

    fun shouldUploadEnvIntensity(loc: Int, envIntensity: Float): Boolean {
        if (loc < 0) return false
        if (envIntensityValid && lastEnvIntensity == envIntensity) return false
        envIntensityValid = true
        lastEnvIntensity = envIntensity
        return true
    }

    fun shouldUploadModel(loc: Int, modelMatrix: FloatArray): Boolean {
        if (loc < 0) return false
        if (lastModelMatrix === modelMatrix) return false
        lastModelMatrix = modelMatrix
        return true
    }

    fun shouldUploadColor(loc: Int, r: Float, g: Float, b: Float, a: Float): Boolean {
        if (loc < 0) return false
        if (colorValid && lastColorR == r && lastColorG == g && lastColorB == b && lastColorA == a) {
            return false
        }
        colorValid = true
        lastColorR = r
        lastColorG = g
        lastColorB = b
        lastColorA = a
        return true
    }

    fun shouldUploadUvTransform(
        loc: Int,
        repeatU: Float,
        repeatV: Float,
        offsetU: Float,
        offsetV: Float,
    ): Boolean {
        if (loc < 0) return false
        if (uvTransformValid &&
            lastRepeatU == repeatU &&
            lastRepeatV == repeatV &&
            lastOffsetU == offsetU &&
            lastOffsetV == offsetV
        ) {
            return false
        }
        uvTransformValid = true
        lastRepeatU = repeatU
        lastRepeatV = repeatV
        lastOffsetU = offsetU
        lastOffsetV = offsetV
        return true
    }

    fun shouldUploadUvRot(loc: Int, cosRot: Float, sinRot: Float): Boolean {
        if (loc < 0) return false
        if (uvRotValid && lastCosRot == cosRot && lastSinRot == sinRot) return false
        uvRotValid = true
        lastCosRot = cosRot
        lastSinRot = sinRot
        return true
    }

    fun shouldUploadTexFlipY(loc: Int, flipY: Boolean): Boolean {
        if (loc < 0) return false
        val v = if (flipY) 1 else 0
        if (v == lastTexFlipY) return false
        lastTexFlipY = v
        return true
    }

    fun shouldUploadColorTexLinear(
        loc: Int,
        baseLinear: Boolean,
        emissiveLinear: Boolean,
    ): Boolean {
        if (loc < 0) return false
        val mask = (if (baseLinear) 1 else 0) or (if (emissiveLinear) 2 else 0)
        if (mask == lastColorTexLinearMask) return false
        lastColorTexLinearMask = mask
        return true
    }

    fun shouldUploadAlphaCutoff(loc: Int, alphaCutoff: Float): Boolean {
        if (loc < 0) return false
        if (alphaCutoffValid && lastAlphaCutoff == alphaCutoff) return false
        alphaCutoffValid = true
        lastAlphaCutoff = alphaCutoff
        return true
    }

    fun shouldUploadGlow(loc: Int, glow: Float): Boolean {
        if (loc < 0) return false
        if (glowValid && lastGlow == glow) return false
        glowValid = true
        lastGlow = glow
        return true
    }

    fun shouldUploadFullbright(loc: Int, fullbright: Boolean): Boolean {
        if (loc < 0) return false
        val v = if (fullbright) 1 else 0
        if (v == lastFullbright) return false
        lastFullbright = v
        return true
    }

    companion object {
        const val KHR_SLOT_BASE = 0
        const val KHR_SLOT_NORMAL = 1
        const val KHR_SLOT_MR = 2
        const val KHR_SLOT_EMISSIVE = 3
        const val KHR_SLOT_COUNT = 4
    }
}

/**
 * Resolve the effective normal-map texture UUID for a GLES draw item on ES 3.0.
 *
 * Returns `null` on ES 2.0 or for ARC JellyDolls. Otherwise delegates glTF PBR precedence and
 * legacy `RenderMaterials` `NormMap` fallback to [resolveEffectiveNormalTextureId] and resolves
 * Bakes on Mesh (`IMG_USE_BAKED_*`) sentinels through [AvatarAppearanceResolver.resolveTexture]
 * when the face belongs to an avatar attachment.
 */
internal fun resolveGlesNormalTextureId(
    isEs3: Boolean,
    isJelly: Boolean,
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    mediaTextureId: UUID? = null,
    hasOwnerAvatar: Boolean = false,
    ownerAppearance: AvatarAppearanceState? = null,
    ownerAvatarTextures: TextureEntry? = null,
): UUID? {
    if (!isEs3 || isJelly) return null
    val rawNormalId = resolveEffectiveNormalTextureId(pbr, legacyMaterial, mediaTextureId)
    return AvatarAppearanceResolver.resolveSecondaryTexture(
        id = rawNormalId,
        hasOwnerAvatar = hasOwnerAvatar,
        state = ownerAppearance,
        avatarObjectTextures = ownerAvatarTextures,
    )
}

/**
 * Resolve the effective metallic-roughness or legacy specular-map texture UUID bound to unit 2
 * (`uMetallicRoughnessMap`) for a GLES draw item on ES 3.0.
 *
 * Returns `null` on ES 2.0 or for ARC JellyDolls. Otherwise enforces strict glTF PBR precedence
 * over legacy `RenderMaterials` `SpecMap` via [resolveEffectiveMrOrSpecTextureId] and resolves
 * Bakes on Mesh (`IMG_USE_BAKED_*`) sentinels through [AvatarAppearanceResolver.resolveTexture]
 * when the face belongs to an avatar attachment.
 */
internal fun resolveGlesMrOrSpecTextureId(
    isEs3: Boolean,
    isJelly: Boolean,
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    mediaTextureId: UUID? = null,
    hasOwnerAvatar: Boolean = false,
    ownerAppearance: AvatarAppearanceState? = null,
    ownerAvatarTextures: TextureEntry? = null,
): UUID? {
    if (!isEs3 || isJelly) return null
    val rawMrOrSpecId = resolveEffectiveMrOrSpecTextureId(pbr, legacyMaterial, mediaTextureId, hud = false)
    return AvatarAppearanceResolver.resolveSecondaryTexture(
        id = rawMrOrSpecId,
        hasOwnerAvatar = hasOwnerAvatar,
        state = ownerAppearance,
        avatarObjectTextures = ownerAvatarTextures,
    )
}

/**
 * Pure-Kotlin resolved PBR / legacy `RenderMaterials` parameters for one GLES world face.
 */
internal data class GlesResolvedFaceMaterial(
    val effectivePbr: ResolvedPbr? = null,
    val isPbr: Boolean = false,
    val metallic: Float = 0f,
    val roughness: Float = 0.85f,
    val emissiveR: Float = 0f,
    val emissiveG: Float = 0f,
    val emissiveB: Float = 0f,
    val normalScale: Float = 1f,
    val occlusionStrength: Float = 0f,
    val doubleSided: Boolean = false,
    val baseKhr: TextureTransform? = null,
    val normalKhr: TextureTransform? = null,
    val mrKhr: TextureTransform? = null,
    val emissiveKhr: TextureTransform? = null,
    val legacySpecularMode: Boolean = false,
    val legacyNormalUv: Boolean = false,
    val emissiveMask: Boolean = false,
    val specColorR: Float = 1f,
    val specColorG: Float = 1f,
    val specColorB: Float = 1f,
    val specExp: Float = 0f,
    val envIntensity: Float = 0f,
)

/**
 * Resolve effective PBR and legacy Blinn-Phong `RenderMaterials` parameters for one GLES face.
 *
 * Strict precedence:
 * 1. ARC JellyDolls (`isJelly == true`) suppress all PBR, legacy specular, and emissive-mask routing.
 * 2. Explicit glTF 2.0 PBR material or `0x4175` override ([pbr]) ignores all legacy fields.
 * 3. Non-jelly legacy `RenderMaterials` ([legacyMaterial]) converts via [LegacyMaterial.toDielectricPbr]
 *    and routes `normTransform` into `normalKhr`, `specTransform` into `mrKhr`, and specular/emissive
 *    mode flags via Filament's shared resolution helpers.
 * 4. When [pbrMaterialsEnabled] is `true`, non-jelly legacy `FaceAppearance` [shininess] (`1..3`) or
 *    [bumpiness] (`1..17`) routes through the existing dielectric PBR path (`metallic = 0.0f`,
 *    bounded roughness from [LegacySurfaceMaterial]).
 * 5. Plain non-material faces (and legacy shininess/bumpiness faces when [pbrMaterialsEnabled] is
 *    `false`) remain on the non-PBR path.
 */
internal fun resolveGlesFaceMaterial(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    isJelly: Boolean,
    shininess: Int = 0,
    bumpiness: Int = 0,
    pbrMaterialsEnabled: Boolean = true,
): GlesResolvedFaceMaterial {
    if (isJelly) return GlesResolvedFaceMaterial()
    val maskedShininess = LegacySurfaceMaterial.normalizedShininess(shininess)
    val hasLegacyBump = LegacySurfaceMaterial.isSupportedBump(bumpiness)
    val legacySurfaceFallbackPbr =
        if (pbrMaterialsEnabled && pbr == null && legacyMaterial == null && (maskedShininess != 0 || hasLegacyBump)) {
            LegacySurfaceMaterial.toDielectricPbr(maskedShininess, includeNone = true)
        } else {
            null
        }
    val effectivePbr = pbr ?: legacyMaterial?.toDielectricPbr() ?: legacySurfaceFallbackPbr
    val legacySpecularMode = resolveLegacySpecularMode(pbr, legacyMaterial, hud = false)
    val legacyNormalUv = resolveLegacyNormalUv(pbr, legacyMaterial, hud = false)
    val emissiveMask = resolveDiffuseAlphaEmissiveMask(pbr, legacyMaterial, hud = false)
    val legacySpec = if (legacySpecularMode) effectivePbr?.legacySpecular else null
    val resolvedEmissive = effectivePbr?.let { LitMaterial.resolveLitEmissive(it) }
    return GlesResolvedFaceMaterial(
        effectivePbr = effectivePbr,
        isPbr = effectivePbr != null,
        metallic = effectivePbr?.metallic ?: 0f,
        roughness = effectivePbr?.roughness ?: 0.85f,
        emissiveR = resolvedEmissive?.get(0) ?: 0f,
        emissiveG = resolvedEmissive?.get(1) ?: 0f,
        emissiveB = resolvedEmissive?.get(2) ?: 0f,
        normalScale = effectivePbr?.normalScale ?: 1f,
        occlusionStrength = effectivePbr?.occlusionStrength ?: 0f,
        doubleSided = effectivePbr?.doubleSided == true,
        baseKhr = effectivePbr?.transforms?.get(TextureSlot.BASE_COLOR),
        normalKhr = effectivePbr?.transforms?.get(TextureSlot.NORMAL),
        mrKhr = effectivePbr?.transforms?.get(TextureSlot.METALLIC_ROUGHNESS) ?: legacySpec?.specTransform,
        emissiveKhr = effectivePbr?.transforms?.get(TextureSlot.EMISSIVE),
        legacySpecularMode = legacySpecularMode,
        legacyNormalUv = legacyNormalUv,
        emissiveMask = emissiveMask,
        specColorR = legacySpec?.specColorR ?: 1f,
        specColorG = legacySpec?.specColorG ?: 1f,
        specColorB = legacySpec?.specColorB ?: 1f,
        specExp = legacySpec?.normalizedSpecExp ?: 0f,
        envIntensity = legacySpec?.normalizedEnvIntensity ?: 0f,
    )
}

/**
 * Prune expired media textures, drain queued [ObjectMediaPlayback.MediaFrameEvent]s, upload each
 * dirty rect into [textures], mark successful creations on [session], and invalidate
 * [retainedDrawCache] whenever a media texture is newly created or replaced.
 *
 * Must be called on the active EGL render thread after `makeCurrent` succeeds.
 *
 * @return `true` if at least one media texture was newly created or replaced.
 */
internal fun <T> drainAndUploadGlesMediaFrames(
    session: ViewerSession,
    textures: GlesTextureCache,
    retainedDrawCache: RetainedGlesDrawCache<T>,
    nowMs: Long = System.currentTimeMillis(),
): Boolean = drainAndUploadGlesMediaFrames(
    drainFrames = session::drainMediaFrames,
    mediaImplFor = session::mediaImplFor,
    markMediaTextureCreated = session::markMediaTextureCreated,
    textures = textures,
    retainedDrawCache = retainedDrawCache,
    nowMs = nowMs,
)

/**
 * Core per-frame GLES media drain-and-upload pump decoupled from [ViewerSession] for direct JVM
 * behavioral testing.
 *
 * Must be called on the active EGL render thread after `makeCurrent` succeeds.
 *
 * @return `true` if at least one media texture was newly created or replaced.
 */
internal fun <T> drainAndUploadGlesMediaFrames(
    drainFrames: () -> List<ObjectMediaPlayback.MediaFrameEvent>,
    mediaImplFor: (UUID, Int) -> ObjectMediaPlayback.MediaImplState?,
    markMediaTextureCreated: (UUID, Int) -> Unit,
    textures: GlesTextureCache,
    retainedDrawCache: RetainedGlesDrawCache<T>,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    textures.pruneMediaTextures(nowMs)
    var mediaTextureCreatedOrReplaced = false
    for (event in drainFrames()) {
        val impl = mediaImplFor(event.objectId, event.faceIndex) ?: continue
        val previousGlId = textures.peekResident(impl.mediaTextureId)?.glId
        if (textures.updateMediaFrame(
                id = impl.mediaTextureId,
                frameData = event.frame,
                backgroundColorArgb = impl.backgroundColorArgb,
                clearFirst = impl.needsNewTexture,
            )
        ) {
            markMediaTextureCreated(event.objectId, event.faceIndex)
            val currentGlId = textures.peekResident(impl.mediaTextureId)?.glId
            if (previousGlId != currentGlId) {
                mediaTextureCreatedOrReplaced = true
            }
        }
    }
    if (mediaTextureCreatedOrReplaced) {
        retainedDrawCache.invalidate()
    }
    return mediaTextureCreatedOrReplaced
}

/**
 * Resolve the base-color [GlesTexture] for a world prim face.
 *
 * Synthetic media UUIDs from [SimObject.mediaTextureIds] are looked up via
 * [GlesTextureCache.getResidentMedia] and never call [GlesTextureCache.enqueuePriority] or trigger
 * network texture fetches when a media frame has not arrived yet.
 */
internal fun resolveGlesFaceBaseTexture(
    textures: GlesTextureCache,
    effectiveTexId: UUID?,
    mediaId: UUID?,
    isJelly: Boolean,
    isInvisibleTex: Boolean,
    priorityTier: Int,
    distanceSq: Float,
    targetMaxDimension: Int,
    highPriority: Boolean,
    colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    allowCompactRgb565: Boolean = true,
    usage: TextureUsage = defaultTextureUsage(colorSpace),
    onPendingTexture: () -> Unit,
): GlesTexture? {
    if (isJelly || isInvisibleTex || effectiveTexId == null) return null
    val sanitizedMediaId = mediaId?.takeUnless { it == FaceAppearance.NULL_ID }
    if (sanitizedMediaId != null && effectiveTexId == sanitizedMediaId) {
        return textures.getResidentMedia(effectiveTexId, colorSpace)
    }
    val res =
        textures.get(
            id = effectiveTexId,
            highPriority = highPriority,
            targetMaxDimension = targetMaxDimension,
            colorSpace = colorSpace,
            allowCompactRgb565 = allowCompactRgb565,
            usage = usage,
        )
    if (res == null || res.isPreviewMip) {
        textures.enqueuePriority(
            id = effectiveTexId,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            colorSpace = colorSpace,
            allowCompactRgb565 = allowCompactRgb565,
            usage = usage,
        )
        onPendingTexture()
    }
    return res
}

/**
 * Resolve a non-base-color material slot [GlesTexture] (normal, metallic-roughness, or PBR
 * emissive) for a world prim face.
 *
 * When [slotTexId] matches the face's non-null, non-[FaceAppearance.NULL_ID] [mediaId] (for
 * example a PBR emissive slot overridden by `effectiveSlotTexture(..., TextureSlot.EMISSIVE,
 * mediaId)`), this resolves via [GlesTextureCache.getResidentMedia] and never enqueues a priority
 * asset fetch or marks pending textures.
 */
internal fun resolveGlesFaceSlotTexture(
    textures: GlesTextureCache,
    slotTexId: UUID?,
    mediaId: UUID?,
    isJelly: Boolean,
    priorityTier: Int,
    distanceSq: Float,
    targetMaxDimension: Int,
    highPriority: Boolean,
    colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    allowCompactRgb565: Boolean = true,
    usage: TextureUsage = defaultTextureUsage(colorSpace),
    onPendingTexture: () -> Unit,
): GlesTexture? = resolveGlesFaceBaseTexture(
    textures = textures,
    effectiveTexId = slotTexId,
    mediaId = mediaId,
    isJelly = isJelly,
    isInvisibleTex = false,
    priorityTier = priorityTier,
    distanceSq = distanceSq,
    targetMaxDimension = targetMaxDimension,
    highPriority = highPriority,
    colorSpace = colorSpace,
    allowCompactRgb565 = allowCompactRgb565,
    usage = usage,
    onPendingTexture = onPendingTexture,
)

/**
 * Pure-Kotlin coordinator for [GlesWorldRenderer.drainPendingTrimWhenStopped].
 *
 * Ensures that when a stopped GLES renderer drains an `onTrimMemory` / `onLowMemory` request on
 * the offscreen EGL context, all queued `glDelete*` commands complete synchronously via
 * [finishGl] (`GLES20.glFinish()`) before returning so software and hardware GL drivers release
 * backing native/GPU allocations promptly.
 */
internal fun runGlesStoppedTrimDrain(
    destroyed: Boolean,
    isPending: Boolean,
    glInitialized: Boolean,
    consumePendingTier: () -> Unit,
    makeCurrentOffscreenStatus: () -> GlesEglStatus,
    drainTrim: () -> Unit,
    finishGl: () -> Unit,
    onContextLost: () -> Unit,
) {
    if (destroyed || !isPending) return
    if (!glInitialized) {
        consumePendingTier()
        return
    }
    when (makeCurrentOffscreenStatus()) {
        GlesEglStatus.OK -> {
            drainTrim()
            finishGl()
        }

        GlesEglStatus.CONTEXT_LOST -> {
            consumePendingTier()
            onContextLost()
        }

        GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
    }
}

/**
 * Pure-Kotlin coordinator for [GlesWorldRenderer.drainPendingTrim].
 *
 * Evicts GPU textures, sweeps inactive GPU geometry caches, releases direct native staging
 * buffers (particle, weather, terrain, and geometry scratch pools), and under
 * [MemoryTrimTier.AGGRESSIVE] releases offscreen bloom and shadow targets.
 */
internal fun runGlesMemoryTrim(
    tier: MemoryTrimTier,
    protectActiveFrame: Boolean,
    trimTextures: (MemoryTrimTier, Boolean) -> Unit,
    clearLegacyBumpLuminanceCache: () -> Unit,
    trimAndSweepGeometry: (Boolean) -> Unit,
    releaseParticleBuffers: () -> Unit,
    releaseWeatherBuffers: () -> Unit,
    releaseTerrainStagingBuffers: () -> Unit,
    releaseGeometryScratchBuffers: () -> Unit,
    clearSculptFaceCache: () -> Unit,
    releasePostTargets: () -> Unit,
    releaseShadowTargets: () -> Unit,
    refreshGpuMemoryStats: () -> Unit = {},
) {
    val aggressive = tier.isAggressive
    trimTextures(tier, protectActiveFrame)
    if (shouldClearLegacyBumpLuminanceCacheOnTrim(tier)) {
        clearLegacyBumpLuminanceCache()
    }
    trimAndSweepGeometry(aggressive)
    releaseParticleBuffers()
    releaseWeatherBuffers()
    releaseTerrainStagingBuffers()
    releaseGeometryScratchBuffers()
    if (aggressive) {
        clearSculptFaceCache()
        releasePostTargets()
        releaseShadowTargets()
    }
    refreshGpuMemoryStats()
}

/**
 * Records a skipped frame in [FramePacingTelemetry] when an OpenGL ES window surface operation
 * (`makeCurrentWindowStatus` or `swapBuffersStatus`) returns [GlesEglStatus.SURFACE_ERROR] or
 * [GlesEglStatus.NOT_READY], keeping OpenGL ES jank accounting in parity with Filament's skipped
 * `beginFrame` path.
 *
 * Returns `true` when a skipped frame was recorded.
 */
internal fun recordGlesSurfaceErrorSkippedFrame(
    status: GlesEglStatus,
    frameTelemetry: FramePacingTelemetry,
    targetFps: Float,
    workNanos: Long = 0L,
): Boolean {
    if (status != GlesEglStatus.SURFACE_ERROR && status != GlesEglStatus.NOT_READY) {
        return false
    }
    val safeFps = if (targetFps.isFinite()) targetFps.coerceIn(24f, 144f) else 60f
    val targetFrameIntervalNanos = (1_000_000_000.0 / safeFps).toLong()
    frameTelemetry.recordSkippedFrame(
        targetFrameIntervalNanos = targetFrameIntervalNanos,
        workNanos = workNanos,
    )
    return true
}
