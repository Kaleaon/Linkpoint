package app.linkpoint.viewer.world

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.ViewConfiguration
import androidx.core.view.isVisible
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.*
import app.linkpoint.core.env.Amblit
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
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.*
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.DiagnosticDrawnRecord
import app.linkpoint.viewer.world.shared.DiagnosticFaceSnapshot
import app.linkpoint.viewer.world.shared.DiagnosticTextureInfo
import app.linkpoint.viewer.world.shared.FlexiScratchBuffers
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ResolvedEffectsBudget
import app.linkpoint.viewer.world.shared.SceneDrawCandidate
import app.linkpoint.viewer.world.shared.SharedEffectsBudgetResolver
import app.linkpoint.viewer.world.shared.SharedFlexiblePrimPolicy
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedParticleStepCoordinator
import app.linkpoint.viewer.world.shared.SharedPendingRayTarget
import app.linkpoint.viewer.world.shared.SharedPredictivePreloadCoordinator
import app.linkpoint.viewer.world.shared.SharedProjectedWorldLabelCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import app.linkpoint.viewer.world.shared.SharedSceneDiagnostics
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import app.linkpoint.viewer.world.shared.SharedViewportPickCoordinator
import app.linkpoint.viewer.world.shared.SharedWaterPrimSyncCache
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import app.linkpoint.viewer.world.shared.TextureColorSpace
import app.linkpoint.viewer.world.shared.VirtualAccessibilityTarget
import com.google.android.filament.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** What the 3D view reports about itself, for the overlay and diagnostics. */
data class WorldStats(
    val objectsInRegion: Int = 0,
    val drawn: Int = 0,
    val meshesPending: Int = 0,
    val meshesFailed: Int = 0,
    val sculptsSkipped: Int = 0,
    val texturesPending: Int = 0,
    val avatars: Int = 0,
    val attachments: Int = 0,
    val particles: Int = 0,
    val fps: Int = 0,
    /** IndirectLight rebuilds since the renderer started (IndirectLightManager). */
    val iblRebuilds: Int = 0,
    /** Reflections cubemap rebuilds since the renderer started (ReflectionsManager). */
    val reflectionsRebuilds: Int = 0,
    /** The dynamic-sky IBL flag as the renderer last applied it (design §6). */
    val dynamicSkyIbl: Boolean = true,
    /** Punctual light entities currently synced (design §6, E-3). */
    val lights: Int = 0,
    /** Objects frustum-culled during the latest sync. */
    val culled: Int = 0,
    /** Avatars currently simplified to JellyDoll silhouettes. */
    val jellyDolls: Int = 0,
    /** Current GPU texture memory in MB. */
    val vramUsedMb: Int = 0,
    /** Rigged meshes currently accelerated with GPU hardware bone skinning. */
    val gpuSkinned: Int = 0,
    /** Marked water prims currently drawn (studio-plan water prims, Phase 5 track). */
    val waterPrims: Int = 0,
    /** True when directional Sun/Moon cascaded shadow maps are active. */
    val sunShadowsActive: Boolean = false,
    /** True when Battery Saver mode (reduced resolution + 30 FPS cap) is active. */
    val batterySaverActive: Boolean = false,
    /** Effective upper bound on 3D render scale percentage (e.g., 72% in Battery Saver, 100% normal). */
    val maxRenderScalePercent: Int = 100,
    /** Active V-Sync pacing status (e.g., `Adapt 60Hz`, `Strict 120Hz`, `Eco 30Hz`). */
    val vsyncStatus: String = "",
    /** Effective presentation frame rate target in FPS. */
    val targetFps: Int = 60,
    /** Predictive low-res mipmaps decoded ahead of viewport entry. */
    val predictivePreloadedMips: Int = 0,
    /** Predictive preview mipmaps seamlessly upgraded to full resolution on GPU. */
    val predictiveUpgradedMips: Int = 0,
    /** Average measured frame interval in milliseconds across the latest FPS window. */
    val frameTimeMs: Float = 0f,
    /** Human-readable active 3D backend badge (e.g., `Filament (Vulkan)`, `Filament (OpenGL ES)`, `GLES 3.0`, `GLES 2.0`). */
    val engineLabel: String = FilamentBackendApi.OPENGL_ES.engineLabel,
    /** Background Filament shader variant warmups completed via `Material.compile`. */
    val shaderVariantsWarmed: Int = 0,
    /** Background Filament shader variant warmups scheduled via `Material.compile`. */
    val shaderVariantsScheduled: Int = 0,
)

/**
 * Issue #51 ("weird shader overlay on screen itself"): an all-alpha-blend
 * object (e.g. a glass sheet) whose bounds contain the camera renders as a
 * uniform tinted layer over the whole viewport. Hide such objects while the
 * camera is inside their oriented bounds; opaque objects (rooms you are
 * legitimately inside) and avatars/attachments are never hidden.
 */
internal object CameraInsideAlphaPolicy {
    private val BLEND_SHADER_PATHS = setOf("prim_blend", "prim_lit_blend")

    fun shouldHide(
        shaderPaths: Array<String>,
        isAvatarOrAttachment: Boolean,
        eye: Vec3,
        center: Vec3,
        halfExtents: Vec3,
        worldRot: Quat,
        nearMargin: Float = 0.05f,
    ): Boolean {
        if (isAvatarOrAttachment) return false
        if (shaderPaths.isEmpty()) return false
        if (!shaderPaths.all { it in BLEND_SHADER_PATHS || it == "hidden" }) return false
        if (shaderPaths.none { it in BLEND_SHADER_PATHS }) return false
        val local = Quat(-worldRot.x, -worldRot.y, -worldRot.z, worldRot.w).rotate(eye - center)
        return abs(local.x) <= halfExtents.x + nearMargin &&
            abs(local.y) <= halfExtents.y + nearMargin &&
            abs(local.z) <= halfExtents.z + nearMargin
    }
}

/**
 * Grouping key for Filament hardware-instanced static world objects.
 * Objects sharing geometry, resolved material instances, shadow casting, and render priority
 * can be rendered in a single `RenderableManager.Builder.instances(count, instanceBuffer)` draw call.
 */
internal data class StaticInstanceBatchKey(
    val geometryKey: SharedGeometryKey,
    val materialSignature: Int,
    val castShadows: Boolean,
    val renderPriority: Int,
    val nonCasterLayer: Boolean = false,
)

/**
 * Pure-Kotlin eligibility and batch-partitioning policy for static hardware instancing.
 */
internal object StaticInstancingPolicy {
    const val MIN_INSTANCES_PER_BATCH = 2
    const val MAX_INSTANCES_PER_BATCH = 64

    fun isEligibleForStaticInstancing(
        o: SimObject,
        hasOwnerAvatar: Boolean,
        hasAttachRoot: Boolean,
        isWaterHidden: Boolean,
        isAnimesh: Boolean = o.isAnimesh,
    ): Boolean {
        if (o.isAvatar || o.pcode != PCode.PRIM) return false
        if (hasOwnerAvatar || hasAttachRoot) return false
        if (o.flexible != null || isAnimesh) return false
        if (o.hasNonZeroKinematics()) return false
        if (isWaterHidden) return false
        if (o.reflectionProbe?.isMirror == true) return false
        if (o.textureAnim?.isEnabled == true) return false
        for (i in o.mediaTextureIds.indices) {
            if (o.mediaTextureIds[i] != FaceAppearance.NULL_ID) return false
        }
        return true
    }

    fun <T> partitionBatches(
        candidates: List<Pair<StaticInstanceBatchKey, T>>,
        maxInstancesPerBatch: Int = MAX_INSTANCES_PER_BATCH,
        localIdOf: ((T) -> Long)? = null,
    ): Pair<List<Pair<StaticInstanceBatchKey, List<T>>>, List<T>> {
        if (candidates.size < MIN_INSTANCES_PER_BATCH) {
            return emptyList<Pair<StaticInstanceBatchKey, List<T>>>() to candidates.map { it.second }
        }
        val grouped = LinkedHashMap<StaticInstanceBatchKey, ArrayList<T>>()
        for ((key, item) in candidates) {
            grouped.getOrPut(key) { ArrayList() }.add(item)
        }
        val entries: Iterable<Map.Entry<StaticInstanceBatchKey, ArrayList<T>>> =
            if (localIdOf != null) {
                for (items in grouped.values) {
                    items.sortBy(localIdOf)
                }
                grouped.entries.sortedWith(
                    compareBy<Map.Entry<StaticInstanceBatchKey, ArrayList<T>>> { localIdOf(it.value[0]) }
                        .thenBy { it.key.materialSignature }
                        .thenBy { it.key.renderPriority }
                        .thenBy { it.key.castShadows },
                )
            } else {
                grouped.entries
            }
        val batches = ArrayList<Pair<StaticInstanceBatchKey, List<T>>>()
        val singletons = ArrayList<T>()
        val chunkLimit = maxInstancesPerBatch.coerceAtLeast(MIN_INSTANCES_PER_BATCH)
        for ((key, items) in entries) {
            if (items.size < MIN_INSTANCES_PER_BATCH) {
                singletons.addAll(items)
            } else {
                var offset = 0
                while (offset < items.size) {
                    val remaining = items.size - offset
                    if (remaining == 1) {
                        singletons.add(items[offset])
                        break
                    }
                    val end = minOf(offset + chunkLimit, items.size)
                    val chunkEnd = if (items.size - end == 1 && end - offset > MIN_INSTANCES_PER_BATCH) end - 1 else end
                    batches.add(key to items.subList(offset, chunkEnd))
                    offset = chunkEnd
                }
            }
        }
        if (localIdOf != null && singletons.size > 1) {
            singletons.sortBy(localIdOf)
        }
        return batches to singletons
    }

    fun <T, F, M> canReuseBatch(
        existingMemberIds: LongArray,
        existingFaces: List<F>,
        existingMaterials: List<M>,
        candidateItems: List<T>,
        candidateFaces: List<F>,
        candidateMaterials: List<M>,
        localIdOf: (T) -> Long,
    ): Boolean {
        if (existingMemberIds.size != candidateItems.size) return false
        if (existingFaces != candidateFaces) return false
        if (existingMaterials != candidateMaterials) return false
        for (idx in candidateItems.indices) {
            if (existingMemberIds[idx] != localIdOf(candidateItems[idx])) return false
        }
        return true
    }

    fun transformsDiffer(
        existingTransforms: FloatArray,
        candidateTransforms: FloatArray,
        floatCount: Int,
    ): Boolean {
        if (existingTransforms.size < floatCount || candidateTransforms.size < floatCount) return true
        for (i in 0 until floatCount) {
            if (existingTransforms[i] != candidateTransforms[i]) return true
        }
        return false
    }

    fun hasAnyReferencedTexture(
        referencedTextures: Set<UUID>,
        uploaded: Set<UUID>,
    ): Boolean {
        if (uploaded.isEmpty() || referencedTextures.isEmpty()) return false
        return if (uploaded.size <= referencedTextures.size) {
            uploaded.any { it in referencedTextures }
        } else {
            referencedTextures.any { it in uploaded }
        }
    }

    fun computeBoundRadius(
        sx: Float,
        sy: Float,
        sz: Float,
        localHalfExtents: Vec3,
    ): Float {
        val hx = sx * localHalfExtents.x
        val hy = sy * localHalfExtents.y
        val hz = sz * localHalfExtents.z
        return sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(0.05f)
    }

    fun computeUnionBounds(
        transforms: FloatArray,
        memberBoundRadii: FloatArray,
        count: Int,
        outCenterHalfExtents: FloatArray = FloatArray(6),
    ): FloatArray {
        require(count > 0) { "count must be positive" }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (idx in 0 until count) {
            val base = idx * 16
            val px = transforms[base + 12]
            val py = transforms[base + 13]
            val pz = transforms[base + 14]
            val boundRadius = memberBoundRadii[idx]
            minX = minOf(minX, px - boundRadius)
            minY = minOf(minY, py - boundRadius)
            minZ = minOf(minZ, pz - boundRadius)
            maxX = maxOf(maxX, px + boundRadius)
            maxY = maxOf(maxY, py + boundRadius)
            maxZ = maxOf(maxZ, pz + boundRadius)
        }
        outCenterHalfExtents[0] = (minX + maxX) * 0.5f
        outCenterHalfExtents[1] = (minY + maxY) * 0.5f
        outCenterHalfExtents[2] = (minZ + maxZ) * 0.5f
        outCenterHalfExtents[3] = ((maxX - minX) * 0.5f).coerceAtLeast(0.05f)
        outCenterHalfExtents[4] = ((maxY - minY) * 0.5f).coerceAtLeast(0.05f)
        outCenterHalfExtents[5] = ((maxZ - minZ) * 0.5f).coerceAtLeast(0.05f)
        return outCenterHalfExtents
    }
}

/**
 * Pure-Kotlin non-destructive replacement and static-instancing LOD fallback policy shared by
 * Filament ([WorldRenderer]) and OpenGL ES ([app.linkpoint.viewer.world.gles.GlesWorldRenderer]).
 */
internal object DrawnRetentionPolicy {
    /**
     * Resolves the active drawn object for a sync pass without tearing down [existing] until
     * [created] is below [maxCreatePerSync] and [buildReplacement] returns a non-null replacement.
     */
    inline fun <T : Any> resolveDrawn(
        existing: T?,
        signatureMatches: Boolean,
        created: Int,
        maxCreatePerSync: Int,
        onCapDeferred: () -> Unit,
        buildReplacement: () -> T?,
        onReplace: (old: T?, replacement: T) -> Unit,
    ): T? {
        if (existing != null && signatureMatches) {
            return existing
        }
        if (created >= maxCreatePerSync) {
            onCapDeferred()
            return existing
        }
        val replacement = buildReplacement()
        if (replacement != null) {
            onReplace(existing, replacement)
            return replacement
        }
        return existing
    }

    /**
     * Resolves static-instancing faces for [requestedMeshLod], falling back to [currentMeshLod]
     * while the newly requested LOD decodes asynchronously, or retaining an existing drawn entity
     * when cached faces for [currentMeshLod] are unavailable.
     */
    inline fun <F : Any> resolveStaticInstancingFaces(
        requestedFaces: F?,
        requestedMeshLod: String?,
        currentMeshLod: String?,
        hasExistingDrawn: Boolean,
        onRequestedMissing: () -> Unit,
        facesForFallbackLod: (fallbackLod: String) -> F?,
        onFallbackResolved: (fallbackLod: String) -> Unit,
        onKeepExistingDrawn: () -> Unit,
    ): F? {
        if (requestedFaces != null) return requestedFaces
        onRequestedMissing()
        if (currentMeshLod != null && currentMeshLod != requestedMeshLod) {
            val fallbackFaces = facesForFallbackLod(currentMeshLod)
            if (fallbackFaces != null) {
                onFallbackResolved(currentMeshLod)
                return fallbackFaces
            }
        }
        if (hasExistingDrawn) {
            onKeepExistingDrawn()
        }
        return null
    }
}

/**
 * Result of initializing Filament's native [Engine] with automatic Vulkan -> OpenGL ES fallback.
 */
internal data class FilamentEngineInitResult<E>(
    val engine: E,
    val activeApi: FilamentBackendApi,
    val fallbackReason: RenderFallbackReason? = null,
)

/**
 * Pure-Kotlin guarded factory that attempts [FilamentBackendApi.VULKAN] when requested and falls
 * back cleanly to [FilamentBackendApi.OPENGL_ES] with a structured [RenderFallbackReason.VulkanInitFailed]
 * if native Vulkan initialization throws.
 */
internal fun <E> createFilamentEngineWithFallback(
    requestedApi: FilamentBackendApi,
    createEngine: (FilamentBackendApi) -> E,
    onVulkanInitFailed: (Throwable) -> Unit = {},
): FilamentEngineInitResult<E> {
    if (requestedApi == FilamentBackendApi.VULKAN) {
        return try {
            FilamentEngineInitResult(
                engine = createEngine(FilamentBackendApi.VULKAN),
                activeApi = FilamentBackendApi.VULKAN,
                fallbackReason = null,
            )
        } catch (t: Throwable) {
            onVulkanInitFailed(t)
            val detail = t.message?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
                ?: t::class.java.simpleName
            FilamentEngineInitResult(
                engine = createEngine(FilamentBackendApi.OPENGL_ES),
                activeApi = FilamentBackendApi.OPENGL_ES,
                fallbackReason = RenderFallbackReason.VulkanInitFailed(detail),
            )
        }
    }
    return FilamentEngineInitResult(
        engine = createEngine(FilamentBackendApi.OPENGL_ES),
        activeApi = FilamentBackendApi.OPENGL_ES,
        fallbackReason = null,
    )
}

/**
 * Draws the region with Filament: prims and meshes from the scene store, full avatars
 * (skinned system bodies, Bakes on Mesh, `.anim` keyframe blending, VisualParams morphs,
 * Animesh, and rigged/rigid body attachments), particles, 3D beacons, terrain and water.
 */
class WorldRenderer(
    private val context: Context,
    private val session: ViewerSession,
    private val meshes: MeshFetcher,
    textureFetcher: app.linkpoint.core.image.TextureFetcher,
    private val sculpts: SculptFetcher,
    private val materialFetcher: MaterialFetcher,
    animFetcher: AnimFetcher? = null,
    private val predictivePreloader: PredictiveTexturePreloader = PredictiveTexturePreloader(),
    private val sharedPool: SharedRenderResourcePool = SharedRenderResourcePool(),
    private val legacyMaterialFetcher: LegacyMaterialFetcher? = null,
    preloadedCorePayloads: Map<String, PreparedMaterialPayload>? = null,
    deferOptionalMaterials: Boolean = preloadedCorePayloads != null,
    requestedFilamentApi: FilamentBackendApi = FilamentBackendApi.OPENGL_ES,
    private val memoryBudgetProfile: MemoryBudgetProfile = MemoryBudgetProfile.forAndroidContext(context),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
) : WorldRenderEngine,
    SurfaceHolder.Callback,
    Choreographer.FrameCallback {

    @Volatile
    private var deviceTier: DeviceTier = deviceTier

    @Volatile
    private var lastResolvedBudget: MemoryBudgetProfile = memoryBudgetProfile

    override val backend: RenderEngineBackend = RenderEngineBackend.FILAMENT

    private val engineInitResult: FilamentEngineInitResult<Engine> = createFilamentEngineWithFallback(
        requestedApi = requestedFilamentApi,
        createEngine = { api ->
            FilamentEngineConfigFactory.createEngine(
                api = api,
                deviceTier = deviceTier,
                memoryBudgetProfile = memoryBudgetProfile,
                workload = FilamentEngineWorkload.WORLD,
            )
        },
        onVulkanInitFailed = { t ->
            android.util.Log.w("WorldRenderer", "Filament Vulkan init failed; falling back to OpenGL ES", t)
        },
    )
    private val engine: Engine = engineInitResult.engine
    val activeFilamentApi: FilamentBackendApi = engineInitResult.activeApi
    val vulkanFallbackReason: RenderFallbackReason? = engineInitResult.fallbackReason
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val cameraEntity = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val mainHandler = Handler(Looper.getMainLooper())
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
    private val _videoRecordingState = MutableStateFlow(
        VideoRecordingSnapshot(resolution = VideoResolution.defaultForTier(deviceTier)),
    )

    @Volatile private var videoRecorder: ViewportVideoRecorder? = null

    override val supportsViewportVideoRecording: Boolean = true
    override val videoRecordingState: StateFlow<VideoRecordingSnapshot> = _videoRecordingState.asStateFlow()

    private fun evaluateVideoRecordingPolicy(availableStorageBytes: Long? = null): VideoRecordingDecision {
        val powerState = displayPowerMonitor.telemetry.value.powerState
        val videoPowerPolicy = currentBudget.toFilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaverEnabled || powerState.osPowerSaveMode,
            thermalThrottling = powerState.isThermalProtectionActive || powerState.isSevereThermal,
            gpuOverloaded = framePacing.isGpuOverloaded,
        )
        return VideoRecordingPolicy.evaluate(
            deviceTier = deviceTier,
            graphicsPresetLevel = currentGraphicsPreset().level,
            powerPolicy = videoPowerPolicy,
            thermalLevel = powerState.thermalPressure.toVideoThermalLevel(),
            budgetTier = currentBudget.tier.toVideoBudgetTier(),
            availableStorageBytes = availableStorageBytes,
        )
    }

    override fun startVideoRecording(
        resolution: VideoResolution,
        metadata: SnapshotMetadata?,
    ): Boolean {
        if (destroyed) return false
        val decision = evaluateVideoRecordingPolicy(
            availableStorageBytes = ViewportVideoRecorder.defaultAvailableDiskBytes(context, context.cacheDir),
        )
        if (!decision.allowed) {
            val blockReason = decision.blockReason
            val stopReason = blockReason?.toVideoStopReason() ?: VideoStopReason.POWER_OR_THERMAL_POLICY
            val message = blockReason?.statusMessage ?: "Video recording is currently unavailable"
            _videoRecordingState.value = _videoRecordingState.value.copy(
                state = VideoRecordingState.ERROR,
                lastStopReason = stopReason,
                lastBlockReason = blockReason,
                errorMessage = message,
            )
            return false
        }
        val tierClampedResolution = VideoResolution.clampForTier(resolution, deviceTier)
        val requestedCap = tierClampedResolution.toPolicyCap()
        val policyClampedResolution = decision.resolveResolution(requestedCap).toVideoResolution()
        val effectiveResolution = if (tierClampedResolution.ordinal <= policyClampedResolution.ordinal) {
            tierClampedResolution
        } else {
            policyClampedResolution
        }
        val effectiveBitrateBps = minOf(
            decision.resolveBitrateBps(requestedCap),
            effectiveResolution.bitrateBps,
        )
        val recorder = videoRecorder ?: ViewportVideoRecorder(
            context = context,
            engine = engine,
            deviceTier = deviceTier,
            _state = _videoRecordingState,
        ).also { videoRecorder = it }
        return recorder.start(
            resolution = effectiveResolution,
            metadata = metadata,
            bitrateBps = effectiveBitrateBps,
            maxDurationMs = decision.maxDurationMs,
            minFreeStorageBytes = decision.minFreeStorageBytes,
            lowStorageStopFloorBytes = decision.lowStorageStopFloorBytes,
        )
    }

    override fun stopVideoRecording(reason: VideoStopReason) {
        videoRecorder?.stop(reason)
    }
    private var lastBackgroundWarmupNanos: Long = 0L
    private var lastRetiredReclaimNanos: Long = 0L
    private val textureDestroyer = FilamentTextureDestroyer(engine)
    private val materials = Materials(
        engine = engine,
        context = context,
        preloadedCorePayloads = preloadedCorePayloads,
        deferOptionalMaterials = deferOptionalMaterials,
        targetApi = activeFilamentApi.toMaterialTargetApi(),
        deviceTier = deviceTier,
        isTexturePendingDestroy = textureDestroyer::isPendingDestroy,
    )
    private val gpuTextures = GpuTextures(
        engine = engine,
        fetcher = textureFetcher,
        sharedPool = sharedPool,
        initialBudgetBytes = memoryBudgetProfile.gpuTextureBudgetBytes,
        textureDestroyer = textureDestroyer,
    )
    private val textureFetcherRef = textureFetcher
    val lighting = Lighting()
    // The flat-colour skybox is handed directly to ReflectionsManager below, which
    // owns every world skybox transition (initial flat -> cubemap -> uninstalled flat).

    internal class Drawn(
        val entity: Int,
        val signature: Int,
        val faces: List<GpuFace>,
        val apps: List<FaceAppearance?>,
        val owner: Scene,
        val ownsFaces: Boolean = false,
        val isRiggedAttachment: Boolean = false,
        val isAnimesh: Boolean = false,
        val animeshRootLocalId: Long? = null,
        val ownerAvatarLocalId: Long? = null,
        val riggedSkin: LlMesh.MeshSkin? = null,
        val cpuSkinningFaces: List<MeshFace>? = null,
        val baseFlexMesh: List<MeshFace>? = null,
        val isGpuSkinned: Boolean = false,
        val boneCount: Int = 0,
        var appliedCastShadows: Boolean = true,
        val isSelfAvatar: Boolean = false,
        val isBodyAttachment: Boolean = false,
        val isSelfAttachment: Boolean = false,
        val attachmentPointName: String? = null,
        val meshAssetId: String? = null,
        val meshLod: String? = null,
        val geometryKind: String = "Prim",
        val localHalfExtents: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
        val isolatedMaterialKey: Long = 0L,
        var mirrorLocalId: Long = 0L,
    ) {
        var tx = FloatArray(16)
        var worldCenterPos: Vec3 = Vec3.ZERO
        var worldCenterRot: Quat = Quat.IDENTITY
        var appliedScale: Vec3 = Vec3(1f, 1f, 1f)
        var worldHalfExtents: Vec3 = localHalfExtents
        var appliedPoseRevision: Long = -1L
        var appliedJellyDoll: Boolean = false
        var boneBuffer: ByteBuffer? = null
        var boneScratch: FloatArray? = null
        val applied = arrayOfNulls<UUID>(faces.size)
        val appliedHidden = BooleanArray(faces.size)
        val appliedHighlightTransparent = BooleanArray(faces.size)
        val appliedIsBom = BooleanArray(faces.size)

        /** Resolved-PBR fingerprint per face (design §6, step 4): refreshTextures
         * re-applies the instance when this moves, so a material asset that arrives
         * after the face was built still lands its factors/texture/transform.
         * MIN_VALUE is the never-applied sentinel — a real fingerprint can be any
         * Int, but the first refresh always applies anyway (buildDrawn's instance
         * already carries the same resolve), so a collision costs nothing. */
        val pbrFp = IntArray(faces.size) { Int.MIN_VALUE }

        /** The effective texture id per face for the other three PBR channels
         * (design §6, step 5), tracked separately from [applied] (base colour):
         * a channel whose texture is still downloading must not block the face's
         * other channels, and its id stays unrecorded until its texture binds, so
         * the next sync re-applies the face with it. A null entry means the slot
         * has no texture (or it has not bound yet). */
        val appliedNormal = arrayOfNulls<UUID>(faces.size)
        val appliedMr = arrayOfNulls<UUID>(faces.size)
        val appliedEmissive = arrayOfNulls<UUID>(faces.size)

        /** Pending replacement texture UUIDs per face requested while the previous texture stays bound. */
        val desiredBase = arrayOfNulls<UUID>(faces.size)
        val desiredNormal = arrayOfNulls<UUID>(faces.size)
        val desiredMr = arrayOfNulls<UUID>(faces.size)
        val desiredEmissive = arrayOfNulls<UUID>(faces.size)

        /** True when face `i` currently binds a predictive low-res preview mipmap awaiting full-res promotion. */
        val appliedPreview = BooleanArray(faces.size)

        /** True when any secondary PBR texture on face `i` is currently a predictive preview mipmap. */
        val appliedPbrPreview = BooleanArray(faces.size)
        val appliedShaderPath = Array(faces.size) { "uninitialized" }
        val appliedPbrAlpha = arrayOfNulls<String>(faces.size)
        val appliedInvisibleTex = BooleanArray(faces.size)
        val appliedFaceAlpha = FloatArray(faces.size) { 1f }

        /** Lit-blend policy state active when face material instances were last applied. */
        val appliedLitBlendAllowed = BooleanArray(faces.size) { true }

        /** True while hidden by CameraInsideAlphaPolicy (issue #51). */
        var hiddenByCameraInsideAlpha = false
    }

    private val drawn = HashMap<Long, Drawn>()
    private val staticInstancePool = StaticInstancePool()
    private var readyAttachmentsVersion: Long = 0L
    private val scratchTx = FloatArray(16)
    private val animatedDrawnIds = HashSet<Long>()
    private val flexDrawnIds = HashSet<Long>()
    private val flexiScratch = FlexiScratchBuffers()
    private var flexiFrameCounter = 0L
    private val texAnimDrawnIds = HashSet<Long>()
    private val cpuSkinRequiredIds = HashSet<Long>()
    private var hasPendingStreams = false
    private val framePacing = SharedFramePacingCoordinator(deviceTier = deviceTier)
    private val currentBudget: AdaptiveFrameGovernor.BudgetSnapshot get() = framePacing.currentBudget
    private val performanceHintController = RenderPerformanceHintController.create(context)
    private val bgPrepWorker = BackgroundFramePrepWorker(
        threadName = "linkpoint-filament-frame-prep",
        tidProvider = { Process.myTid() },
        onWorkerThreadStarted = { tid -> performanceHintController.registerWorkerThread(tid) },
    )

    /**
     * Punctual light entities (design §6, E-3 renderer remainder): localId →
     * Filament entity, with the last applied spec per localId so a sync only
     * re-issues what moved (same applied-spec pattern as [Drawn.applied]).
     * A point↔spot flip has no `LightManager.setType`, so it destroys and
     * recreates the entity. The same rebuild applies to a shadow-slot flip:
     * Filament 1.53.4 `LightManager` has no `setCastShadows` (only
     * `Builder.castShadows`, `LightManager.h:465`), so winning or losing one
     * of the 2 spot shadow slots rebuilds the entity — tracked in
     * [appliedLightShadow] beside the spec.
     */
    private val lightEntities = HashMap<Long, Int>()
    private val appliedLightSpecs = HashMap<Long, FilamentLightSpec>()
    private val appliedLightShadow = HashMap<Long, Boolean>()

    /**
     * Light fade state (design §6, E-3 fade): the [NearbyLightFader] holds
     * the viewer's per-light fade times; [appliedLightVisibility] is the
     * last visibility uploaded per entity, so a sync only re-issues the
     * intensity when the fade moved. [lastLightRegionHandle] resets the
     * fader on region change — localIds are per-region, and a reused id
     * must not inherit the old region's fade state.
     */
    private val lightFader = NearbyLightFader()
    private val appliedLightVisibility = HashMap<Long, Float>()
    private data class PrimCacheKey(val params: PrimParams, val mirrorMask: Int, val detail: Int = 24)
    private data class MeshCacheKey(val assetId: UUID, val lod: String, val mirrorMask: Int)

    private var lastLightRegionHandle = 0L
    private val pendingTrim = PendingTrimSignal()
    private val pendingBudget = PendingBudgetSignal()
    private val pendingDeviceTier = PendingDeviceTierSignal()
    private val pendingGpuCacheFlush = PendingGpuCacheFlushSignal()
    private val trimDispatcher = RenderThreadTrimDispatcher(
        pendingTrim = pendingTrim,
        mainHandler = mainHandler,
        isStarted = { started },
        isDestroyed = { destroyed },
        onDrainStopped = { drainPendingTrim(fromStoppedHandler = true) },
    )
    private val primCache = BoundedGpuGeometryCache<PrimCacheKey, GpuFace>(
        maxEntries = memoryBudgetProfile.gpuPrimCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuPrimCacheBytes,
        estimateFaceBytes = GpuFace::estimatedGpuBytes,
    )
    private val meshCache = BoundedGpuGeometryCache<MeshCacheKey, GpuFace>(
        maxEntries = memoryBudgetProfile.gpuMeshCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuMeshCacheBytes,
        estimateFaceBytes = GpuFace::estimatedGpuBytes,
    )
    private val riggedMeshCache = BoundedGpuGeometryCache<RiggedMeshCacheKey, GpuFace>(
        maxEntries = memoryBudgetProfile.gpuRiggedMeshCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuRiggedMeshCacheBytes,
        estimateFaceBytes = GpuFace::estimatedGpuBytes,
    )
    private val sculptCache = BoundedGpuGeometryCache<String, GpuFace>(
        maxEntries = memoryBudgetProfile.gpuSculptCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuSculptCacheBytes,
        estimateFaceBytes = GpuFace::estimatedGpuBytes,
    )
    private val particleStepCoordinator = SharedParticleStepCoordinator()
    private val particleStepGroups = HashMap<Pair<UUID, Boolean>, ArrayList<ParticleSprite>>()
    private val tm get() = engine.transformManager
    private val rm get() = engine.renderableManager

    private val environmentRenderer = EnvironmentRenderer(engine, scene, materials, gpuTextures)
    private val weatherRenderer = WeatherRenderer(engine, scene, materials)
    private var studioSkybox: Skybox? = null
    private var appliedStudioBackdrop: StudioBackdropMode = StudioBackdropMode.WORLD
    private val neutralFallbackColorGrading: ColorGrading = ColorGrading.Builder()
        .toneMapper(ToneMapper.Generic())
        .build(engine)
    private var appliedColorGrading: ColorGrading? = null
    private var appliedCinematicGrade: ResolvedCinematicGrade? = null
    private var appliedColorGradingProfile: WorldRenderOptimization.ColorGradingOutputProfile? = null

    // Afterlight-study interior light state (render thread only):
    // dominant-colour bounce tint smoother + eye-adaptation machine,
    // advanced on the ~1/s environment cadence in syncEnvironment.
    private val bounceLight = BounceLight()
    private val localProbeAmbiance = LocalReflectionProbeAmbiance()
    private val adaptiveExposure = AdaptiveExposure()
    private var adaptiveExposureEv: Float = 0f
    private var appliedDofEnabled: Boolean = false
    private var appliedCameraExposurePlan: FilamentCameraExposurePlan? = null
    private var lastInteriorSyncNanos: Long = 0L
    private var lastWeatherShelterCheckNs: Long = 0L
    private var cachedWeatherSheltered: Boolean = false
    private var appliedLightningBoost: Float = 0f

    /**
     * Killer Frost water prims (studio-plan water prims, Phase 5 track,
     * steps (c)+(d)): draws the surface water for marked prims and owns
     * their entities; the prims' own faces are hidden in [refreshTextures]
     * via [waterHiddenLocalIds]. Synced from [syncObjects].
     */
    private val waterPrimRenderer = WaterPrimRenderer(engine, scene, materials, gpuTextures)

    /**
     * The refraction screen-sample pass (studio-plan water prims, Phase 5
     * track, step (c)+(d)): renders the scene without water into a half-res
     * offscreen target for water.mat to sample later. Resized in
     * [surfaceChanged], rendered in [doFrame] before the main view, destroyed
     * in [destroy]. water.mat samples it with the resolved R/D/P offset
     * (see [app.linkpoint.core.scene.WaterPrimRefraction]); the texture is
     * bound in [syncEnvironment].
     */
    private val refractionPass = RefractionPass(engine, scene, camera, textureDestroyer = textureDestroyer)
    private val projectorShadowPass = ProjectorShadowPass(engine, scene, textureDestroyer = textureDestroyer)
    private val cubemapGgxPrefilterPass = CubemapGgxPrefilterPass(
        engine = engine,
        materialProvider = { materials.probeGgxPrefilter },
        textureDestroyer = textureDestroyer,
    )
    private val localProbeCapturePass = LocalProbeCapturePass(
        engine = engine,
        scene = scene,
        textureDestroyer = textureDestroyer,
        prefilterMaterialProvider = { materials.probeGgxPrefilter },
        sharedPrefilterPass = cubemapGgxPrefilterPass,
    )
    private val planarMirrorPass = PlanarMirrorPass(engine, scene, textureDestroyer = textureDestroyer)
    private var enclosingLocalProbeObj: SimObject? = null
    private var activeLocalProbeTexture: Texture? = null
    private var planarMirrorTargetValid: Boolean = false
    private var planarMirrorWasActive: Boolean = false
    private var planarMirrorLastLocalId: Long? = null
    private var planarMirrorLastPose: CameraPose? = null
    private var planarMirrorFramesSinceRedraw: Int = 0
    private var planarMirrorLastStructuralVersion: Long = -1L
    private var planarMirrorLastMatrix: FloatArray? = null
    private var activeBoundProjector: SpotProjector? = null
    private var activeProjectorFrustum: FrustumCuller? = null
    private var projectorShadowEnabledThisFrame: Boolean = false
    private var projectorShadowTargetValid: Boolean = false
    private var projectorShadowWasActive: Boolean = false
    private var projectorShadowLastProjector: SpotProjector? = null
    private var projectorShadowFramesSinceRedraw: Int = 0
    private var projectorShadowLastStructuralVersion: Long = -1L
    private var projectorShadowSceneMotionDirty: Boolean = false
    private var projectorShadowAvatarMoved: Boolean = false

    /**
     * The per-eye refraction passes for the stereoscopic preview (same
     * track): one [RefractionPass] per eye, each rendering the
     * behind-water scene from its eye's pose into its own target at half
     * the eye viewport — so the water in each half of the split screen
     * samples the scene from its own eye instead of the last mono-pass
     * texture. Same scene and camera as the mono pass (the pass reads
     * whatever pose the camera holds when it renders); resized in
     * [surfaceChanged], rendered + bound per eye in [doFrame], destroyed
     * in [destroy]. The cubemap capture has no per-eye pass and keeps
     * sampling the mono texture. Extra memory is two quarter-res
     * targets; the pass render itself is unavoidable — each eye needs
     * its own behind-water scene.
     */
    private var refractionPassLeft: RefractionPass? = null
    private var refractionPassRight: RefractionPass? = null

    private fun ensureStereoRefractionPasses(): Pair<RefractionPass, RefractionPass> {
        val left = refractionPassLeft ?: RefractionPass(engine, scene, camera, textureDestroyer = textureDestroyer).also { refractionPassLeft = it }
        val right = refractionPassRight ?: RefractionPass(engine, scene, camera, textureDestroyer = textureDestroyer).also { refractionPassRight = it }
        return left to right
    }

    /**
     * Attach a background-prepared optional material on the Filament main thread.
     * Safe to invoke after [destroy] (no-op).
     */
    internal fun attachOptionalMaterial(name: String, payload: PreparedMaterialPayload): Boolean {
        if (destroyed) return false
        val attached = materials.attachOptionalMaterial(name, payload)
        if (!attached) return false
        when (name) {
            "beacon" -> {
                if (beaconEntity != 0 && !beaconUsesCustomFilamat) {
                    val customMi = materials.createBeaconInstance(0.15f, 0.92f, 1.0f, 0.78f)
                    if (customMi != null) {
                        val ri = rm.getInstance(beaconEntity)
                        if (ri != 0) {
                            rm.setMaterialInstanceAt(ri, 0, customMi)
                            beaconMaterial = customMi
                            beaconUsesCustomFilamat = true
                        } else {
                            engine.destroyMaterialInstance(customMi)
                        }
                    }
                }
            }
        }
        return true
    }

    /**
     * Trigger background Filament shader variant warmup for an attached optional material.
     * Safe to invoke after [destroy] (no-op returning `false`).
     */
    internal fun warmOptionalMaterialVariant(name: String): Boolean {
        if (destroyed) return false
        val scheduled = materials.warmOptionalVariant(
            name = name,
            handler = mainHandler,
            ssrEnabled = appliedQualityPostOptions?.ssrEnabled ?: ssrEnabled,
            onVariantWarmed = ::onShaderVariantWarmed,
        )
        if (scheduled) {
            syncShaderWarmupStats()
        }
        return scheduled
    }

    /** Cancel any pending background shader variant warmup callbacks on cancellation or disposal. */
    internal fun cancelPendingMaterialWarmups() {
        materials.cancelPendingWarmups()
    }

    private fun warmCoreMaterialVariants() {
        if (destroyed) return
        val scheduled = materials.warmCoreVariants(
            handler = mainHandler,
            ssrEnabled = appliedQualityPostOptions?.ssrEnabled ?: ssrEnabled,
            onVariantWarmed = ::onShaderVariantWarmed,
        )
        if (scheduled > 0) {
            syncShaderWarmupStats()
        }
    }

    private fun onShaderVariantWarmed(completed: Int, scheduled: Int) {
        if (destroyed) return
        stats = stats.copy(
            shaderVariantsWarmed = completed,
            shaderVariantsScheduled = scheduled,
        )
    }

    private fun syncShaderWarmupStats() {
        if (destroyed) return
        stats = stats.copy(
            shaderVariantsWarmed = materials.warmedVariantCount,
            shaderVariantsScheduled = materials.scheduledWarmupCount,
        )
    }

    /** LocalIds whose faces are hidden because the prim is drawn as water (see [syncWaterPrims]). */
    private var waterHiddenLocalIds: Set<Long> = emptySet()
    private val waterPrimSyncCache = SharedWaterPrimSyncCache(
        includeDisplacers = true,
        computeUnderwater = true,
    )
    private val avatarRenderer = AvatarRenderer(engine, animFetcher, sharedPool)
    private val ibl = IndirectLightManager()
    private val reflections = ReflectionsManager(
        Skybox.Builder().color(lighting.sky[0], lighting.sky[1], lighting.sky[2], 1f).build(engine),
        stagingPool = sharedPool.textureStagingPool,
        textureDestroyer = textureDestroyer,
        gpuPrefilterPass = cubemapGgxPrefilterPass,
    )

    /**
     * The directional sun light for the lit material (design §6, Lumiya P3 s31 splice,
     * step 5). A lit material with no light in the scene is black, and with the
     * dynamic-sky toggle off the IndirectLight is gone — so the sun must be a real
     * scene light, not a shader parameter. Direction and colour follow [lighting],
     * which EnvironmentRenderer updates from the same sample each sync; the intensity
     * is a normalized (non-physical) 3.0, in the same family as the noon IBL
     * intensity (~1.5) — see the design note, not Filament physical lux.
     */
    private val sunEntity = EntityManager.get().create()
    private val lm get() = engine.lightManager

    /**
     * Applied sun shadow state (design §6, E-7): the last shadow options
     * the sun entity was given, and the last `setShadowCaster` value.
     * Both start null so the first [syncEnvironment] applies the options
     * and the toggle once; afterwards the options are re-applied only
     * when they moved past [SUN_SPLIT_APPLY_EPSILON] and the toggle is
     * re-issued only when the enabled state flipped.
     */
    private var appliedSunShadowOptions: SunShadowOptions? = null
    private var appliedSunShadowCaster: Boolean? = null
    private var appliedSunCascades: Int = 0
    private var appliedSunMaxMapSize: Int = 0
    private var appliedSunContactShadows: Boolean? = null
    private var refractionPassActiveNow: Boolean = false
    private var monoRefractionTargetValid: Boolean = false
    private var monoRefractionLastPose: CameraPose? = null
    private var monoRefractionFramesSinceRedraw: Int = 0
    private var monoRefractionLastWaterBoundsCount: Int = -1
    private var leftRefractionTargetValid: Boolean = false
    private var leftRefractionWasActive: Boolean = false
    private var leftRefractionLastPose: CameraPose? = null
    private var leftRefractionFramesSinceRedraw: Int = 0
    private var rightRefractionTargetValid: Boolean = false
    private var rightRefractionWasActive: Boolean = false
    private var rightRefractionLastPose: CameraPose? = null
    private var rightRefractionFramesSinceRedraw: Int = 0
    private var stereoRefractionWidth: Int = 0
    private var stereoRefractionHeight: Int = 0
    private var appliedPostProcessPlan: FilamentPostProcessPlan? = null
    private var appliedViewQualityPlan: FilamentViewQualityPlan? = null
    private var appliedQualityPostOptions: WorldRenderOptimization.QualityPostOptionsProfile? = null
    private var appliedViewDithering: FilamentDithering? = null
    private var appliedQualityPostRequiresPost: Boolean = false
    private var appliedDynamicResolutionEnabled: Boolean = false
    private var appliedDynamicResolutionFsrActive: Boolean = false
    private var appliedBloomEnabled: Boolean = false
    private var appliedViewFogPlan: FilamentViewFogPlan? = null
    private var latestEnvSample: EnvSample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
    private var latestAuroraFrame: AuroraAtmosphereFrame? = null
    private var viewportWidth = 1
    private var viewportHeight = 1
    private val terrain = TerrainRenderer(
        engine = engine,
        scene = scene,
        materials = materials,
        textures = gpuTextures,
        materialFetcher = materialFetcher,
        textureFetcher = textureFetcherRef,
        deviceTier = deviceTier,
        maxTextureDimension = textureFetcherRef.maxDimension,
        textureDestroyer = textureDestroyer,
    )
    private val particleBatches = HashMap<Pair<UUID, Boolean>, Pair<ParticleBatch, MaterialInstance>>()
    private val particleTextureApplied = HashSet<Pair<UUID, Boolean>>()
    private val particleBatchTextures = HashMap<Pair<UUID, Boolean>, Texture>()

    /** Unified CameraRig driving Orbit, Mouselook, Focus, Free Pan, Bookmarks, and OpenXR Stereo. */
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

    /** OpenXR-ready side-by-side stereo rendering preview (split viewport). */
    @Volatile override var stereoPreviewEnabled: Boolean = false

    @Volatile override var stereoHeadTrackingPaused: Boolean = false

    @Volatile private var lastStereoEyes: Pair<CameraPose, CameraPose>? = null

    /** Active 3D Area Search beacon rendered as a translucent glowing sky column. */
    @Volatile override var activeBeacon: WorldBeacon? = null

    /** Optional 360-degree cubemap face pose override while capturing a panorama. */
    @Volatile override var cubemapPoseOverride: CameraPose? = null
        set(value) {
            if (field != value) {
                field = value
                framePacing.resetPresentedTimestamp()
            }
        }

    /** Callback invoked on the main thread when the user taps an object or avatar in the 3D world. */
    @Volatile override var onWorldPick: ((PickHit) -> Unit)? = null

    /** When true, viewport touch controller defers single-tap confirmation to detect double-taps. */
    @Volatile override var doubleTapLandEnabled: Boolean = false

    /** Callback invoked on the main thread when a 3D viewport double-tap resolves to a world position. */
    @Volatile override var onWorldDoubleTap: ((Vec3) -> Unit)? = null

    private var activeTouchController: ViewportTouchController? = null

    @Volatile override var onWorldSecondaryPick: ((PickHit) -> Unit)? = null

    private val _hoveredWorldTarget = MutableStateFlow<ViewportHoverTarget?>(null)
    override val hoveredWorldTarget: StateFlow<ViewportHoverTarget?> = _hoveredWorldTarget.asStateFlow()

    /** Callback invoked on the main thread when the user activates a worn HUD Shared Media face. */
    @Volatile override var onHudMediaPick: ((PickHit) -> Unit)? = null

    /** Callback invoked on the main thread when the user activates a worn HUD prim with a non-touch ClickAction. */
    @Volatile override var onHudClickAction: ((PickHit, Int) -> Unit)? = null

    /** Non-destructive live render visibility filter controlled by the Developer Mode 3D Inspector. */
    @Volatile override var renderDebugFilter: RenderDebugFilter = RenderDebugFilter()
        set(value) {
            if (field != value) {
                field = value
                dynamicResDirty = true
                forceSync = true
                terrain.setVisible(value.showTerrain)
                environmentRenderer.setLayerVisibility(
                    showSky = value.showSky,
                    showWater = value.showWater,
                    showCloudsAndStars = value.showCloudsAndStars,
                )
            }
        }

    /** Currently selected/inspected object local IDs exempt from screen-space size culling. */
    @Volatile override var selectedLocalIds: Set<Long> = emptySet()
        set(value) {
            if (field != value) {
                field = if (value.isEmpty()) emptySet() else HashSet(value)
                bgPrepWorker.invalidate()
                forceSync = true
            }
        }

    private val lastVisibleCandidateIds = HashSet<Long>()

    /** When true, taps on the 3D viewport cast a multi-hit diagnostic ray including self avatar & attachments. */
    @Volatile override var diagnosticPickMode: Boolean = false

    private val projectedLabels = SharedProjectedWorldLabelCoordinator()
    override val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>> get() = projectedLabels.projectedWorldLabels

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

    /** Callback invoked on the main thread with front-to-back diagnostic ray hits when [diagnosticPickMode] is true. */
    @Volatile override var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)? = null

    override fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) {
        renderDebugFilter = transform(renderDebugFilter)
        forceSync = true
    }

    override fun resetRenderDebugFilter(preserveMouselookPref: Boolean) {
        val mouselookPref = if (preserveMouselookPref) renderDebugFilter.hideSelfInMouselook else true
        renderDebugFilter = RenderDebugFilter(hideSelfInMouselook = mouselookPref)
        forceSync = true
    }

    /** Configure GPU texture VRAM cap and unified renderer cache budgets in megabytes. */
    override fun setVramBudgetMb(mb: Int) {
        if (destroyed) return
        val profile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = memoryBudgetProfile.maxHeapBytes,
            totalDeviceRamBytes = memoryBudgetProfile.totalDeviceRamBytes,
            vramBudgetMb = mb,
            isLowRamDevice = memoryBudgetProfile.isLowRamDevice,
        )
        lastResolvedBudget = profile
        pendingBudget.request(profile)
        sharedPool.applyBudgetProfile(profile)
    }

    /** Configure max avatar complexity (ARC) and per-avatar JellyDoll overrides. */
    override fun setAvatarComplexitySettings(maxArc: Int, overrides: Map<UUID, AvatarRenderOverride>) {
        avatarRenderer.maxAvatarComplexity = maxArc
        avatarRenderer.avatarOverrides = overrides
    }

    @Volatile private var assetBlacklist: AssetBlacklistSnapshot = AssetBlacklistSnapshot.EMPTY
    private val blacklistVersion = AtomicLong(0L)

    override fun setAssetBlacklist(snapshot: AssetBlacklistSnapshot) {
        if (assetBlacklist == snapshot) return
        assetBlacklist = snapshot
        blacklistVersion.incrementAndGet()
        forceSync = true
    }

    override fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport? = avatarRenderer.complexityReportFor(avatarId)

    private var lastAppliedFov = 60.0
    private var lastStereoApplied = false

    @Volatile private var lastCameraPose = CameraPose(Vec3(120f, 128f, 32f), Vec3(128f, 128f, 31f), Vec3(0f, 0f, 1f))
    private val pickingSupport = SharedWorldPickingSupport(
        session.scene,
        meshes,
        sculpts,
        sharedPool,
        lodFactorProvider = { lodFactor },
        animeshPoseProvider = { avatarRenderer.animeshPoseFor(it) },
        avatarPoseProvider = { avatarRenderer.poseFor(it) },
    )
    private var frustumCuller: FrustumCuller? = null
    private var elapsedSeconds = 0f
    private var beaconEntity: Int = 0
    private var beaconFace: GpuFace? = null
    private var beaconMaterial: MaterialInstance? = null
    private var beaconUsesCustomFilamat = false
    private var beaconAddedToScene = false
    private val categoryBeaconEntities = ArrayList<Int>()
    private val categoryBeaconInScene = ArrayList<Boolean>()
    private val categoryBeaconAssignedCategory = ArrayList<BeaconCategory?>()
    private val categoryBeaconMaterials = java.util.EnumMap<BeaconCategory, MaterialInstance>(BeaconCategory::class.java)
    private val categoryBeaconCustomFilamat = java.util.EnumMap<BeaconCategory, Boolean>(BeaconCategory::class.java)
    private val categoryBeaconCollector = CategoryBeaconCollector()

    /** Optional listener notified of camera eye/center each frame for Ears-at-Camera 3D audio. */
    @Volatile override var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)? = null

    @Volatile override var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)? = null

    /**
     * One-shot callback invoked once after Filament's backend completes the first window frame
     * (via [SwapChain.setFrameCompletedCallback] dispatched on [mainHandler]).
     */
    private val firstFrameGate = FirstFrameSignalGate()
    internal var onFirstFrameRendered: (() -> Unit)?
        get() = firstFrameGate.onFirstFrameRendered
        set(value) {
            firstFrameGate.onFirstFrameRendered = value
        }
    private var firstFrameCallbackSwapChain: SwapChain? = null
    private val firstFrameCompletedRunnable: Runnable = Runnable {
        if (destroyed) return@Runnable
        clearFirstFrameCallback()
        val _ = firstFrameGate.onBackendFrameCompleted()
    }

    private fun clearFirstFrameCallback() {
        mainHandler.removeCallbacks(firstFrameCompletedRunnable)
        firstFrameCallbackSwapChain?.setFrameCompletedCallback(null, null)
        firstFrameCallbackSwapChain = null
    }

    /**
     * Dynamic-sky IBL flag (design §6; Settings → Graphics, default on). Written from
     * the UI thread (WorldScreen collects ViewerHost.dynamicSkyIbl); read on the render
     * thread in [syncEnvironment], which performs the transition itself — off tears the
     * IndirectLight and the cubemap skybox down, on rebuilds them on the next sync —
     * so no cross-thread teardown ever happens.
     */
    @Volatile override var dynamicSkyIbl: Boolean = true

    /** Keep a 1x1 headless SwapChain ticking at ~2 Hz while backgrounded so uploads stay warm. */
    @Volatile override var backgroundWarmupEnabled: Boolean = true

    /**
     * Shadow detail (design §6, E-7 sun shadows + E-3 spot shadows;
     * Settings → Graphics): the viewer's `RenderShadowDetail` — 0 None,
     * 1 Sun/Moon, 2 Sun/Moon + Projectors. Default 2 (viewer default);
     * sun shadows run iff ≥ 1 (the Filament CSM, [syncSunShadows]),
     * spot shadows run iff ≥ 2. Written from the UI thread (WorldScreen
     * collects ViewerHost.shadowDetail); read on the render thread in
     * [syncLights] (spots) and [syncEnvironment] (sun).
     */
    @Volatile override var shadowDetail: Int = SHADOW_DETAIL_DEFAULT

    /** Directional sun/moon shadow-map resolution multiplier (0.5x..1.5x). */
    @Volatile override var shadowResolutionScale: Float = SHADOW_RESOLUTION_SCALE_DEFAULT

    /** Hardware GPU bone skinning toggle (uses Filament's skinning variant of core prim materials). */
    @Volatile override var gpuSkinningEnabled: Boolean = true

    /**
     * Glow / bloom (design §6, E-5; Settings → Graphics): the viewer's
     * `RenderGlow`. Default on (viewer default); off restores the
     * post-processing-off view. Written from the UI thread (WorldScreen
     * collects ViewerHost.glowOn); read on the render thread in
     * [syncEnvironment] via [syncGlow].
     */
    @Volatile override var glowOn: Boolean = GLOW_DEFAULT

    @Volatile private var qualityPostDirty: Boolean = true

    /** Filament anti-aliasing mode (`Off`, `FXAA`, `TAA`, `MSAA 4x`). */
    @Volatile override var antiAliasingMode: AntiAliasingMode = AntiAliasingMode.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                qualityPostDirty = true
            }
        }

    /** Filament Screen-Space Ambient Occlusion quality (`Off`, `Low`, `Medium`, `High`). */
    @Volatile override var ssaoQuality: SsaoQuality = SsaoQuality.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                qualityPostDirty = true
            }
        }

    /** Filament Screen-Space Reflections toggle (requires Dynamic Sky IBL). */
    @Volatile override var ssrEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                qualityPostDirty = true
            }
        }

    /**
     * Interior bounce-light level (Afterlight study; core/scene/InteriorLight.kt).
     * Preset-driven: 0 through Mid, 1 Mid-High/High, 2 High-Ultra/Ultra.
     * Applied to Lighting.ambient on the ~1/s environment cadence.
     */
    @Volatile override var bounceLightLevel: Int = BOUNCE_LIGHT_DEFAULT

    /**
     * Adaptive exposure + filmic tonemap (Afterlight study). Preset-driven
     * from Mid-High; feeds ColorGrading exposure in [syncGlow].
     */
    @Volatile override var adaptiveExposureEnabled: Boolean = ADAPTIVE_EXPOSURE_DEFAULT

    /** Aurora-Viewer shader, god-ray, aurora sky, fog, bloom, and progressive streaming config. */
    @Volatile override var auroraSettings: AuroraRenderSettings = AuroraRenderSettings.DEFAULT

    /** Aurora dynamic weather precipitation & lightning settings. */
    @Volatile override var weatherSettings: WeatherSettings = WeatherSettings.DEFAULT

    /** Filament cinematic color grading, Depth of Field, look filter, and studio backdrop settings. */
    @Volatile override var cinematicLook: CinematicLookSettings = CinematicLookSettings.DEFAULT
        set(value) {
            if (field != value) {
                val isoChanged = field.isolateSelfOnly != value.isolateSelfOnly
                field = value
                if (isoChanged) forceSync = true
            }
        }

    /** Black Dragon–inspired local Avatar Poser overrides. */
    @Volatile override var avatarPoseState: AvatarPoseState = AvatarPoseState.INACTIVE
        set(value) {
            if (field != value) {
                field = value
                avatarRenderer.selfPoserOverrides = AvatarPoser.toQuaternionMap(value)
            }
        }

    override fun resetAvatarSkeleton(ownAvatarId: UUID?) {
        avatarPoseState = AvatarPoseState.INACTIVE
        avatarRenderer.resetAvatarSkeleton(ownAvatarId)
        forceSync = true
    }

    @Volatile override var latestWeatherFrame: WeatherFrame = WeatherFrame.CLEAR
        private set

    @Volatile private var dynamicResDirty: Boolean = true

    @Volatile private var forceSync: Boolean = false

    /** Live configurable draw distance in meters (Settings → Graphics). */
    @Volatile override var drawDistanceMeters: Float = WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS
        set(value) {
            val clamped = WorldRenderOptimization.clampDrawDistance(value)
            if (field != clamped) {
                field = clamped
                dynamicResDirty = true
                forceSync = true
            }
        }

    /** Live configurable max drawn object budget (Settings → Graphics). */
    @Volatile override var maxDrawnObjects: Int = WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS
        set(value) {
            val clamped = WorldRenderOptimization.clampMaxObjects(value)
            if (field != clamped) {
                field = clamped
                dynamicResDirty = true
                forceSync = true
            }
        }

    /** Hardware-timed Filament dynamic resolution scaling (reduces GPU fill-rate under load). */
    @Volatile override var dynamicResolutionEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                dynamicResDirty = true
            }
        }

    /** Battery Saver mode: caps 3D render resolution (50%–72%) and frame rate to 30 FPS. */
    @Volatile override var batterySaverEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updateAppBatterySaver(value)
                dynamicResDirty = true
                qualityPostDirty = true
                vsyncDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
            }
        }

    /** Picture-in-Picture mode: caps 3D render resolution to 0.65x, caps frame rate to 30 FPS, and pauses HUD overlays. */
    @Volatile override var pictureInPictureMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                displayPowerMonitor.updatePictureInPictureMode(value)
                dynamicResDirty = true
                vsyncDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
                forceSync = true
            }
        }

    /** V-Sync & frame pacing policy (`Adaptive`, `Strict`, `Low Latency`). */
    @Volatile override var vsyncMode: VSyncMode = VSyncMode.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                if (framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)) {
                    sunShadowsDirty = true
                    qualityPostDirty = true
                }
                vsyncDirty = true
            }
        }

    /** User-selected frame-rate ceiling (`Auto`, `24`, `30`, `45`, `60` FPS). */
    @Volatile override var frameRateCap: FrameRateCap = FrameRateCap.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                vsyncDirty = true
                val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = false)
            }
        }

    /** Tactile haptic feedback flag synchronized from Settings → Controls & Input. */
    @Volatile override var hapticsEnabled: Boolean = true

    /** Predictive frustum mipmap preloading toggle synchronized from Settings → Graphics. */
    @Volatile override var predictiveTexturePreloadingEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                predictivePreloader.enabled = value
                if (!value) {
                    predictivePreloadCoordinator.clearAll()
                }
            }
        }

    private val predictivePreloadCoordinator = SharedPredictivePreloadCoordinator(
        bgPrepWorker, predictivePreloader, session.scene, { session.selfId }, sharedPool,
        textureFetcherRef, materialFetcher::peek, maxWarmQueueSize = MAX_PREDICTIVE_WARM_QUEUE,
        useSrgbForColorTextures = true,
    )

    // ---- HUD state (multi-HUD anchored compositor; rendered by [hudRenderer]) ---------------
    private val multiHudState = MultiHudState(
        minScale = HUD_SCALE_MIN,
        maxScale = HUD_SCALE_MAX,
        maxOffset = HUD_OFFSET_MAX,
    )
    private val hudRenderer = HudRenderer(engine, session, meshes, sculpts, this)
    private val hudControls = SharedHudControlCoordinator(
        session = session,
        multiHudState = multiHudState,
        isDestroyed = { destroyed },
        isStereoPreviewEnabled = { stereoPreviewEnabled },
        isDiagnosticPickMode = { diagnosticPickMode },
        isHapticsEnabled = { hapticsEnabled },
        surfaceProvider = { attachedSurface },
        pickAt = hudRenderer::pickAt,
        pickHud = hudRenderer::pickHud,
        onTap = hudRenderer::onTap,
        activateVirtualPrim = hudRenderer::activateVirtualPrim,
        onHudMediaPickProvider = { onHudMediaPick },
        onHudClickActionProvider = { onHudClickAction },
    )
    private val viewportPicker = SharedViewportPickCoordinator(
        threadName = "linkpoint-world-picker",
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
        buildDiagnosticRayTargets = ::buildDiagnosticRayTargetsOnMainThread,
        onWorldPickProvider = { onWorldPick },
        onWorldSecondaryPickProvider = { onWorldSecondaryPick },
        onDiagnosticPickProvider = { onDiagnosticPick },
        onWorldDoubleTapProvider = { onWorldDoubleTap },
    )

    override val visibleHudIds: List<Long> get() = hudControls.visibleHudIds

    internal val hudStateRevision: Long get() = hudControls.hudStateRevision

    /** The HUD currently targeted for Adjust HUD mode, or topmost visible HUD, or null. */
    override val displayedHudId: Long? get() = hudControls.displayedHudId

    /** True while the user explicitly enabled Adjust HUD mode to drag/pinch HUD layout. */
    override var hudEditLayoutMode: Boolean
        get() = hudControls.hudEditLayoutMode
        set(value) {
            hudControls.hudEditLayoutMode = value
        }

    /** The active HUD's scale factor (1 = default fit). */
    override val hudScaleFactor: Float get() = hudControls.hudScaleFactor

    /** The active HUD's horizontal pan in view units (feeds HUD y). */
    override val hudOffsetX: Float get() = hudControls.hudOffsetX

    /** The active HUD's vertical pan in view units (feeds HUD z). */
    override val hudOffsetY: Float get() = hudControls.hudOffsetY

    /** The worn HUDs the menu offers, refreshed on the object sync cadence. */
    override val wornHuds: List<HudOption> get() = hudControls.wornHuds

    override fun hudTransformFor(id: Long): HudLayoutTransform = hudControls.hudTransformFor(id)
    override fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform> = hudControls.hudLayoutSnapshots()

    /**
     * Display [id] (null hides all HUDs). Preserves per-HUD saved offsets and scale.
     */
    override fun selectHud(id: Long?) = hudControls.selectHud(id)

    override fun setHudVisible(id: Long, visible: Boolean) = hudControls.setHudVisible(id, visible)

    override fun toggleHudVisibility(id: Long) = hudControls.toggleHudVisibility(id)

    override fun showAllHuds() = hudControls.showAllHuds()

    override fun hideAllHuds() = hudControls.hideAllHuds()

    override fun suppressAllHudsTemporarily(): MultiHudState.HudVisibilitySnapshot = hudControls.suppressAllHudsTemporarily()

    override fun restoreTemporaryHudSuppression(snapshot: MultiHudState.HudVisibilitySnapshot) = hudControls.restoreTemporaryHudSuppression(snapshot)

    override fun startEditingHud(id: Long) = hudControls.startEditingHud(id)

    /** Single-pointer HUD scale adjustment (`+` / `-` buttons on `WorldScreen`). */
    override fun adjustHudScale(delta: Float) = hudControls.adjustHudScale(delta)

    /** Single-pointer HUD pan adjustment in view units. */
    override fun nudgeHudOffset(deltaX: Float, deltaY: Float) = hudControls.nudgeHudOffset(deltaX, deltaY)

    /** Single-pointer camera pitch adjustment in radians. */
    override fun nudgeCameraPitch(deltaRadians: Float) {
        cameraRig.orbit(deltaYaw = 0f, deltaPitch = deltaRadians)
        attachedSurface?.invalidateVirtualNodes()
    }

    /** Activate the currently accessibility-focused HUD prim or a HUD prim under the viewport center. */
    override fun activateFocusedHudPrim(): Boolean = hudControls.activateFocusedHudPrim()

    internal fun notifyHudVirtualNodesChanged() {
        attachedSurface?.invalidateVirtualNodes()
    }

    /** Reset active HUD scale and pan offsets to default anchored fit. */
    override fun resetHudLayout() = hudControls.resetHudLayout()

    override fun setGlobalHudLayout(
        globalScale: Float,
        paddingH: Float,
        paddingTop: Float,
        paddingBottom: Float,
    ) = hudControls.setGlobalHudLayout(globalScale, paddingH, paddingTop, paddingBottom)

    /** Restore multi-HUD visibility and per-HUD layout offsets/scale across an in-place engine swap. */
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

    /**
     * Worn-HUD discovery: our own avatar's children whose attachment point is a HUD point,
     * minus the ones whose name starts with '#' (the worn-but-hidden convention). All newly
     * worn non-hidden HUDs auto-display at their AttachmentPoint anchors, and detached HUDs
     * are removed from the visible set automatically.
     */
    private fun updateWornHuds() = hudControls.updateWornHuds(ownLocalId)

    private val displayPowerMonitor = DevicePowerDisplayMonitor(context)

    @Volatile private var vsyncDirty: Boolean = true
    private val appliedThermalTier: ThermalHeadroomTier get() = framePacing.appliedThermalTier
    private val effectiveBatterySaver: Boolean get() = framePacing.effectiveBatterySaver
    private var appliedPostFxCapped: Boolean = false
    private var sunShadowsDirty: Boolean = false

    private fun effectiveDrawDistanceMeters(): Float = WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(
        userDrawDistanceMeters = drawDistanceMeters,
        drawDistanceScale = currentBudget.drawDistanceScale,
    )

    private fun currentGraphicsQualitySnapshot(): GraphicsQualitySnapshot = GraphicsQualitySnapshot(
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
        maxAvatarComplexity = avatarRenderer.maxAvatarComplexity,
        antiAliasingMode = antiAliasingMode,
        ssaoQuality = ssaoQuality,
        ssrEnabled = ssrEnabled,
        maxTextureDimension = textureFetcherRef.maxDimension.takeIf { it > 0 }
            ?: WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION,
    )

    private fun currentGraphicsPreset(): GraphicsPreset = GraphicsPreset.byLevel(
        WorldRenderOptimization.nearestPresetLevel(currentGraphicsQualitySnapshot()),
    )

    private fun resolveEffectsBudget(): ResolvedEffectsBudget = SharedEffectsBudgetResolver.resolve(
        preset = currentGraphicsPreset(),
        deviceTier = deviceTier,
        drawDistanceMeters = drawDistanceMeters,
        governorBudget = currentBudget,
        batterySaverEnabled = effectiveBatterySaver,
        thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
        lightFarClipMeters = LIGHT_FAR_CLIP,
    )

    private fun currentPowerLoadPolicy(): FilamentPowerLoadPolicy {
        val powerState = displayPowerMonitor.telemetry.value.powerState
        val thermalThrottling = powerState.thermalThrottling ||
            appliedThermalTier != ThermalHeadroomTier.NORMAL
        return currentBudget.toFilamentPowerLoadPolicy(
            batterySaverEnabled = effectiveBatterySaver,
            thermalThrottling = thermalThrottling,
            gpuOverloaded = framePacing.isGpuOverloaded,
        )
    }

    private fun releaseRefractionTargets() {
        if (!refractionPass.isReady && refractionPassLeft?.isReady != true && refractionPassRight?.isReady != true) {
            return
        }
        bindWaterRefractionMap(null)
        refractionPass.releaseTarget()
        refractionPassLeft?.releaseTarget()
        refractionPassRight?.releaseTarget()
        monoRefractionTargetValid = false
        monoRefractionLastPose = null
        monoRefractionFramesSinceRedraw = 0
        leftRefractionTargetValid = false
        leftRefractionWasActive = false
        leftRefractionLastPose = null
        leftRefractionFramesSinceRedraw = 0
        rightRefractionTargetValid = false
        rightRefractionWasActive = false
        rightRefractionLastPose = null
        rightRefractionFramesSinceRedraw = 0
        refractionPassActiveNow = false
    }

    private val currentVSyncDecision: VSyncDecision get() = framePacing.currentVSyncDecision
    private val surfaceFrameRateApplier = SharedSurfaceFrameRateApplier()

    private var lastStructuralVersion = -1L
    private var lastMaterialCompletionVersion = -1L
    private var lastLegacyMaterialCompletionVersion = -1L
    private var lastSync = 0L
    private var lastFrame = 0L
    private var frames = 0
    private var fpsClock = 0L

    @Volatile override var stats = WorldStats(engineLabel = activeFilamentApi.engineLabel)
        private set

    @Volatile private var started = false
    private var aspect = 1.0

    private val sharedTexturePooledListener: (UUID, app.linkpoint.viewer.world.shared.SharedTextureEntry) -> Unit = { id, _ ->
        if (!destroyed && sharedPool.textureStreamer.isVisibleTrack(id)) {
            forceSync = true
        }
    }

    init {
        view.scene = scene
        view.camera = camera
        // A View shows only layer 0 by default — water entities live on layer 1,
        // planar mirror prims live on layer 2, and non-shadow-casting
        // effects/translucent prims live on layer 3, so opt the main View into
        // all three (see WaterRenderLayers).
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.shadowType = View.ShadowType.PCF
        view.isShadowingEnabled = sunShadowsEnabled(shadowDetail)
        view.colorGrading = neutralFallbackColorGrading
        view.isPostProcessingEnabled = true
        view.antiAliasing = View.AntiAliasing.FXAA
        view.dithering = if (RenderTierPolicy.forTier(deviceTier).dithering == FilamentDithering.TEMPORAL) {
            View.Dithering.TEMPORAL
        } else {
            View.Dithering.NONE
        }
        scene.skybox = reflections.activeSkybox
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(lighting.lightColor[0], lighting.lightColor[1], lighting.lightColor[2])
            .intensity(SUN_INTENSITY)
            .direction(-lighting.lightDir[0], -lighting.lightDir[1], -lighting.lightDir[2])
            // Shadowless at build: the first syncEnvironment applies the
            // Filament CSM options (design §6, E-7, [syncSunShadows]) once
            // the viewport is known, and toggles the caster with
            // setShadowCaster whenever the detail level flips.
            .castShadows(false)
            .build(engine, sunEntity)
        scene.addEntity(sunEntity)
        gpuTextures.collectActiveTextureIds = ::collectActiveTextureIds
        gpuTextures.onBeforeDestroyTexture = { textureId, oldTexture, replacement, replacementRequiresShaderSrgbDecode ->
            materials.onBeforeDestroyTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode)
            environmentRenderer.onBeforeDestroyTexture(oldTexture, replacement)
            waterPrimRenderer.onBeforeDestroyTexture(oldTexture, replacement)
            terrain.onBeforeDestroyTexture(oldTexture, replacement)
            rebindParticleBatchTexture(oldTexture, replacement)
            if (replacement == null) {
                invalidateEvictedTexture(textureId)
            }
        }
        sharedPool.textureStreamer.onTexturePooled = sharedTexturePooledListener
        syncDynamicResolution()
        syncVSyncAndDisplayInfo()
        syncCameraExposure()
        syncGlow()
        syncQualityPostOptions()
        warmCoreMaterialVariants()
    }

    private fun syncDynamicResolution() {
        if (!dynamicResDirty) return
        dynamicResDirty = false
        val profile = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = FilamentRenderPolicy.resolveDynamicResolutionEnabled(
                userEnabled = dynamicResolutionEnabled,
                filter = renderDebugFilter,
            ),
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
        val opts = View.DynamicResolutionOptions()
        opts.enabled = profile.enabled
        opts.minScale = profile.minScale
        opts.maxScale = profile.maxScale
        opts.quality = when (profile.upscalingQuality) {
            FilamentQualityLevel.ULTRA -> View.QualityLevel.ULTRA
            FilamentQualityLevel.HIGH -> View.QualityLevel.HIGH
            FilamentQualityLevel.MEDIUM -> View.QualityLevel.MEDIUM
            FilamentQualityLevel.LOW -> View.QualityLevel.LOW
        }
        opts.sharpness = profile.upscalingSharpness
        view.dynamicResolutionOptions = opts
        val fsrActive = profile.enabled && profile.upscalingQuality == FilamentQualityLevel.ULTRA
        if (appliedDynamicResolutionEnabled != profile.enabled || appliedDynamicResolutionFsrActive != fsrActive) {
            appliedDynamicResolutionEnabled = profile.enabled
            appliedDynamicResolutionFsrActive = fsrActive
            qualityPostDirty = true
        }
        stats = stats.copy(
            batterySaverActive = effectiveBatterySaver,
            maxRenderScalePercent = (profile.maxScale * 100f).roundToInt(),
        )
    }

    private fun syncVSyncAndDisplayInfo() {
        val telemetry = displayPowerMonitor.telemetry.value
        val force = vsyncDirty
        vsyncDirty = false
        val syncResult = framePacing.syncDisplayTelemetry(
            telemetry = telemetry,
            vsyncMode = vsyncMode,
            frameRateCap = frameRateCap,
            batterySaverEnabled = batterySaverEnabled,
            forceSync = force,
        )
        if (syncResult.displayInfoDirty) {
            renderer.displayInfo = Renderer.DisplayInfo(
                telemetry.refreshRateHz,
                telemetry.presentationDeadlineNanos,
                telemetry.appVsyncOffsetNanos,
            )
        }
        if (syncResult.renderScaleDirty) {
            dynamicResDirty = true
            syncDynamicResolution()
        }
        if (syncResult.shadowsDirty) {
            sunShadowsDirty = true
        }
        if (syncResult.postProcessingDirty) {
            syncGlow()
            syncQualityPostOptions()
        }
        if (syncResult.vsyncDirty) {
            val decision = syncResult.decision
            renderer.frameRateOptions = Renderer.FrameRateOptions(
                decision.headRoomRatio,
                decision.scaleRate,
                decision.historySize,
                decision.vsyncInterval,
            )
            applySurfaceFrameRate(attachedSurface?.holder?.surface, decision)
            performanceHintController.updateTargetFps(decision.targetFps)
            stats = stats.copy(
                vsyncStatus = decision.statusBadge,
                targetFps = decision.targetFps.roundToInt(),
            )
        }
    }

    private fun applySurfaceFrameRate(surface: Surface?, decision: VSyncDecision) = surfaceFrameRateApplier.apply(surface, decision)

    private fun applyTransformIfChanged(
        d: Drawn,
        px: Float,
        py: Float,
        pz: Float,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
    ): Boolean {
        d.worldCenterPos = Vec3(px, py, pz)
        d.worldCenterRot = Quat(qx, qy, qz, qw)
        d.appliedScale = Vec3(sx, sy, sz)
        d.worldHalfExtents = Vec3(
            maxOf(0.04f, abs(sx) * d.localHalfExtents.x),
            maxOf(0.04f, abs(sy) * d.localHalfExtents.y),
            maxOf(0.04f, abs(sz) * d.localHalfExtents.z),
        )
        Geometry.transform(px, py, pz, qx, qy, qz, qw, sx, sy, sz, out = scratchTx)
        if (!scratchTx.contentEquals(d.tx)) {
            System.arraycopy(scratchTx, 0, d.tx, 0, 16)
            tm.setTransform(tm.getInstance(d.entity), d.tx)
            return true
        }
        return false
    }

    private fun drawnBoundRadius(d: Drawn, isAvatarOrAnimesh: Boolean = false): Float {
        val he = d.worldHalfExtents
        val r = sqrt(he.x * he.x + he.y * he.y + he.z * he.z)
        return if (isAvatarOrAnimesh) maxOf(r, 2.5f) else maxOf(r, 0.5f)
    }

    private fun markProjectorShadowDirtyIfInFrustum(
        cx: Float,
        cy: Float,
        cz: Float,
        radius: Float,
        isAvatar: Boolean,
    ) {
        val frustum = activeProjectorFrustum ?: return
        if (!frustum.intersectsSphere(cx, cy, cz, radius)) return
        if (isAvatar) {
            projectorShadowAvatarMoved = true
        } else {
            projectorShadowSceneMotionDirty = true
        }
    }

    private fun applyTransformAndMarkProjectorShadow(
        d: Drawn,
        px: Float,
        py: Float,
        pz: Float,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
        isAvatar: Boolean,
        isAvatarOrAnimeshBounds: Boolean = isAvatar,
    ) {
        val prevX = d.worldCenterPos.x
        val prevY = d.worldCenterPos.y
        val prevZ = d.worldCenterPos.z
        val prevR = drawnBoundRadius(d, isAvatarOrAnimeshBounds)
        if (!applyTransformIfChanged(d, px, py, pz, qx, qy, qz, qw, sx, sy, sz)) return
        val frustum = activeProjectorFrustum ?: return
        val newR = drawnBoundRadius(d, isAvatarOrAnimeshBounds)
        if (frustum.intersectsSphere(prevX, prevY, prevZ, prevR) ||
            frustum.intersectsSphere(px, py, pz, newR)
        ) {
            if (isAvatar) {
                projectorShadowAvatarMoved = true
            } else {
                projectorShadowSceneMotionDirty = true
            }
        }
    }

    // ---- surface and frame loop ---------------------------------------------------------------

    @Volatile private var attachedSurface: WorldSurfaceView? = null

    override fun attach(sv: WorldSurfaceView) {
        val previous = attachedSurface
        if (previous != null && previous !== sv) {
            previous.holder.removeCallback(this)
            surfaceFrameRateApplier.reset()
            swapChainCoordinator.onSurfaceDestroyed()
            framePacing.resetPresentedTimestamp()
            viewportWidth = 0
            viewportHeight = 0
        }
        attachedSurface = sv
        displayPowerMonitor.updateDisplay(sv.display)
        vsyncDirty = true
        sv.holder.addCallback(this)
        sv.onSurfaceTap = { x, y -> dispatchViewportTap(sv, x, y) }
        sv.onSurfaceDoubleTap = { x, y -> dispatchViewportDoubleTap(sv, x, y) }
        sv.virtualNodesProvider = { width, height -> buildVirtualAccessibilityNodes(width, height) }
        sv.virtualNodeClickHandler = { node, width, height -> handleVirtualNodeClick(node, width, height) }
        activeTouchController?.cancelPendingSingleTap()
        val touchController = createTouchController()
        activeTouchController = touchController
        sv.isPointerGestureActiveProvider = { touchController.isPointerGestureActive }
        sv.onMouseHover = { x, y, width, height -> dispatchViewportHover(sv, x, y, width, height) }
        sv.onMouseHoverExit = { clearViewportHover() }
        sv.setOnTouchListener(touchController)
    }

    private fun dispatchViewportTap(hostView: android.view.View, tapX: Float, tapY: Float): Boolean = viewportPicker.dispatchViewportTap(hostView, tapX, tapY)

    private fun dispatchViewportDoubleTap(hostView: android.view.View, tapX: Float, tapY: Float): Boolean = viewportPicker.dispatchViewportDoubleTap(hostView, tapX, tapY)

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

    override fun start() {
        if (!started) {
            started = true
            val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
            vsyncDirty = true
            displayPowerMonitor.start(attachedSurface?.display)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun stop() {
        val recorder = videoRecorder
        val currentVideoState = recorder?.state?.value?.state
        if (recorder != null && (currentVideoState == VideoRecordingState.RECORDING || currentVideoState == VideoRecordingState.STARTING)) {
            recorder.stop(VideoStopReason.BACKGROUNDED)
        }
        activeTouchController?.cancelPendingSingleTap()
        hudControls.cancelActiveHudGrab()
        started = false
        lastFrame = 0L
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
        projectedLabels.reset()
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        trimDispatcher.onStopped()
    }

    @Volatile private var destroyed = false

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!destroyed && holder.surface.isValid) {
            lastBackgroundWarmupNanos = 0L
            framePacing.resetPresentedTimestamp()
            clearFirstFrameCallback()
            // Use CONFIG_DEFAULT so Display P3 wide-color-gamut Activity windows are not clamped to
            // sRGB and unlit sRGB materials are never double-encoded when post-processing is off.
            swapChainCoordinator.onSurfaceCreated {
                engine.createSwapChain(holder.surface, SwapChainFlags.CONFIG_DEFAULT)
            }
            surfaceFrameRateApplier.reset()
            vsyncDirty = true
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        if (width <= 0 || height <= 0) {
            viewportWidth = 0
            viewportHeight = 0
            return
        }
        view.viewport = Viewport(0, 0, width, height)
        viewportWidth = width
        viewportHeight = height
        aspect = width.toDouble() / height.coerceAtLeast(1)
        val currentFov = fovDegrees.toDouble()
        camera.setProjection(currentFov, aspect, CAMERA_NEAR.toDouble(), CAMERA_FAR.toDouble(), Camera.Fov.VERTICAL)
        lastAppliedFov = currentFov
        hudRenderer.setViewport(width, height)
        // Unbind before resizing so no water MaterialInstance retains a
        // reference to a texture destroyed inside RefractionPass.resize(),
        // then immediately rebind the new mono target instead of waiting up
        // to ~1 s for the next throttled syncEnvironment().
        bindWaterRefractionMap(null)
        refractionPassActiveNow = false
        monoRefractionTargetValid = false
        monoRefractionLastPose = null
        monoRefractionFramesSinceRedraw = 0
        monoRefractionLastWaterBoundsCount = -1
        leftRefractionTargetValid = false
        leftRefractionWasActive = false
        leftRefractionLastPose = null
        leftRefractionFramesSinceRedraw = 0
        rightRefractionTargetValid = false
        rightRefractionWasActive = false
        rightRefractionLastPose = null
        rightRefractionFramesSinceRedraw = 0
        refractionPass.resize(width, height)
        materials.bindPlanarMirrorMap(null, null)
        planarMirrorTargetValid = false
        planarMirrorWasActive = false
        planarMirrorLastLocalId = null
        planarMirrorLastPose = null
        planarMirrorFramesSinceRedraw = 0
        planarMirrorLastMatrix = null
        planarMirrorPass.resize(width, height)
        // Defer stereo left/right refraction targets until stereo VR preview is actually active.
        stereoRefractionWidth = 0
        stereoRefractionHeight = 0
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        framePacing.resetPresentedTimestamp()
        vsyncDirty = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (destroyed) return
        surfaceFrameRateApplier.reset()
        clearFirstFrameCallback()
        swapChainCoordinator.onSurfaceDestroyed()
        lastBackgroundWarmupNanos = 0L
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = false, resetLoadState = true)
    }

    @SuppressLint("UseKtx")
    override fun doFrame(frameTimeNanos: Long) {
        if (!started || destroyed) return
        Choreographer.getInstance().postFrameCallback(this)
        if (swapChainCoordinator.hasPendingDestroy) {
            swapChainCoordinator.drainPending()
        }
        val sc = swapChainCoordinator.windowSwapChain
        if (sc == null) {
            framePacing.resetPresentedTimestamp()
            if (backgroundWarmupEnabled && !effectiveBatterySaver) {
                val hsc = swapChainCoordinator.ensureHeadlessSwapChain {
                    runCatching { engine.createSwapChain(1, 1, 0L) }.getOrNull()
                } ?: return
                if (lastBackgroundWarmupNanos == 0L || frameTimeNanos - lastBackgroundWarmupNanos >= BACKGROUND_WARMUP_INTERVAL_NS) {
                    if (renderer.beginFrame(hsc, frameTimeNanos)) {
                        val dt = if (lastBackgroundWarmupNanos == 0L) {
                            0.05f
                        } else {
                            ((frameTimeNanos - lastBackgroundWarmupNanos) / 1e9f).coerceIn(0f, 0.25f)
                        }
                        lastBackgroundWarmupNanos = frameTimeNanos
                        lastFrame = frameTimeNanos
                        try {
                            // Pump a 1x1 headless frame window so Filament flushes pending texture and
                            // geometry uploads without executing main viewport or refraction render passes.
                            update(dt, frameTimeNanos)
                        } finally {
                            renderer.endFrame()
                        }
                        textureDestroyer.onFrameCompleted()
                    }
                }
            } else if (swapChainCoordinator.headlessSwapChain != null) {
                swapChainCoordinator.retireHeadlessSwapChain()
            }
            return
        }
        val surfaceReady = attachedSurface?.let {
            it.isVisible && it.holder.surface?.isValid == true
        } == true
        if (!surfaceReady || viewportWidth <= 0 || viewportHeight <= 0) {
            framePacing.resetPresentedTimestamp()
            return
        }
        drainPendingDeviceTier()
        syncVSyncAndDisplayInfo()
        val decision = currentVSyncDecision
        val capturingCubemap = cubemapPoseOverride != null
        if (!framePacing.shouldRenderFrame(
                frameTimeNanos = frameTimeNanos,
                capturingCubemap = capturingCubemap,
            )
        ) {
            return
        }
        val workStartNs = System.nanoTime()
        if (renderer.beginFrame(sc, frameTimeNanos)) {
            if (!firstFrameGate.hasCompleted && firstFrameCallbackSwapChain !== sc) {
                clearFirstFrameCallback()
                sc.setFrameCompletedCallback(mainHandler, firstFrameCompletedRunnable)
                firstFrameCallbackSwapChain = sc
            }
            framePacing.lastRenderedFrameNanos = frameTimeNanos
            val dt = if (lastFrame == 0L) 0.016f else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastFrame = frameTimeNanos
            try {
                update(dt, frameTimeNanos)
                // Run GPU GGX prefiltering for any ready level-0 sky cubemap strictly inside the
                // active beginFrame / endFrame window before offscreen passes and main rendering.
                applyReadyReflections(renderer)
                val boundProjector = activeBoundProjector
                if (projectorShadowEnabledThisFrame && boundProjector != null) {
                    val structuralVer = session.scene.structuralVersion
                    val redrawShadow = FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                        hasValidTarget = projectorShadowTargetValid && projectorShadowPass.isReady && materials.hasBoundProjectorShadow,
                        wasActivePreviousFrame = projectorShadowWasActive,
                        framesSinceLastRedraw = projectorShadowFramesSinceRedraw,
                        previousProjector = projectorShadowLastProjector,
                        currentProjector = boundProjector,
                        structuralVersionChanged = structuralVer != projectorShadowLastStructuralVersion,
                        hasSceneMotion = projectorShadowSceneMotionDirty,
                        avatarMoved = projectorShadowAvatarMoved,
                        moderateLoad = currentBudget.tier != AdaptiveFrameGovernor.BudgetTier.FULL,
                    )
                    if (redrawShadow) {
                        // Ping-pong depth targets render into the inactive back buffer while lit
                        // materials sample the front depth texture, eliminating the pre-render unbind.
                        val lightSpaceMatrix = projectorShadowPass.render(renderer, boundProjector)
                        materials.bindProjectorShadowMap(projectorShadowPass.depthTexture, lightSpaceMatrix)
                        projectorShadowTargetValid = projectorShadowPass.isReady
                        projectorShadowLastProjector = boundProjector
                        projectorShadowFramesSinceRedraw = 0
                        projectorShadowLastStructuralVersion = structuralVer
                        projectorShadowSceneMotionDirty = false
                        projectorShadowAvatarMoved = false
                    } else {
                        projectorShadowFramesSinceRedraw++
                    }
                    projectorShadowWasActive = true
                } else {
                    materials.bindProjectorShadowMap(null, null)
                    projectorShadowPass.releaseTargets()
                    projectorShadowTargetValid = false
                    projectorShadowWasActive = false
                    projectorShadowLastProjector = null
                    projectorShadowFramesSinceRedraw = 0
                    projectorShadowSceneMotionDirty = false
                    projectorShadowAvatarMoved = false
                }
                val cubemap = cubemapPoseOverride
                if (cubemap != null) {
                    // 360-degree panorama cubemap capture pass: 90° square projection.
                    val side = minOf(viewportWidth, viewportHeight).coerceAtLeast(1)
                    val x0 = (viewportWidth - side) / 2
                    val y0 = (viewportHeight - side) / 2
                    view.viewport = Viewport(x0, y0, side, side)
                    camera.setProjection(90.0, 1.0, CAMERA_NEAR.toDouble(), CAMERA_FAR.toDouble(), Camera.Fov.VERTICAL)
                    camera.lookAt(
                        cubemap.eye.x.toDouble(), cubemap.eye.y.toDouble(), cubemap.eye.z.toDouble(),
                        cubemap.center.x.toDouble(), cubemap.center.y.toDouble(), cubemap.center.z.toDouble(),
                        cubemap.up.x.toDouble(), cubemap.up.y.toDouble(), cubemap.up.z.toDouble(),
                    )
                    renderer.render(view)
                    lastAppliedFov = -1.0 // force restore after cubemap capture finishes
                } else if (stereoPreviewEnabled && viewportWidth >= 2) {
                    // OpenXR-ready stereoscopic side-by-side preview (dual eye pass).
                    val (leftPass, rightPass) = ensureStereoRefractionPasses()
                    val halfW = viewportWidth / 2
                    val stereoAspect = halfW.toDouble() / viewportHeight.coerceAtLeast(1)
                    val (leftEye, rightEye) = lastStereoEyes ?: cameraRig.resolveStereoEyes(
                        Vec3(targetX, targetY, targetZ),
                        avatarEyeHeight = lastAvatarEyeHeight,
                        headTrackingPaused = stereoHeadTrackingPaused,
                    ).also { lastStereoEyes = it }
                    camera.setProjection(fovDegrees.toDouble(), stereoAspect, CAMERA_NEAR.toDouble(), CAMERA_FAR.toDouble(), Camera.Fov.VERTICAL)
                    if (stereoRefractionWidth != viewportWidth || stereoRefractionHeight != viewportHeight) {
                        bindWaterRefractionMap(null)
                        leftPass.resize(halfW, viewportHeight)
                        rightPass.resize(viewportWidth - halfW, viewportHeight)
                        leftRefractionTargetValid = false
                        leftRefractionWasActive = false
                        leftRefractionLastPose = null
                        leftRefractionFramesSinceRedraw = 0
                        rightRefractionTargetValid = false
                        rightRefractionWasActive = false
                        rightRefractionLastPose = null
                        rightRefractionFramesSinceRedraw = 0
                        stereoRefractionWidth = viewportWidth
                        stereoRefractionHeight = viewportHeight
                    }
                    val stereoForward = (Vec3(targetX, targetY, targetZ + 1f) - Vec3(camPos[0], camPos[1], camPos[2])).normalized()
                    val powerPolicy = currentPowerLoadPolicy()
                    val lowBudgetOrOverloaded = !currentBudget.allowWaterRefraction ||
                        !powerPolicy.allowWaterRefraction
                    val effectiveWaterDrawDist = effectiveDrawDistanceMeters()
                    val moderateLoad = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ||
                        shadowDetail <= 1
                    val runStereoRefractionBase = FilamentRenderPolicy.shouldRunRefractionPass(
                        showWater = renderDebugFilter.showWater,
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        isUnderwater = environmentRenderer.isEyeUnderwater,
                        hasWaterPrims = waterPrimRenderer.hasActiveWaterPrims,
                        cameraZ = camPos[2],
                        regionWaterHeight = environmentRenderer.currentRegionWaterHeight,
                        cameraForwardZ = stereoForward.z,
                        shadowDetail = shadowDetail,
                        batterySaver = effectiveBatterySaver,
                        gpuOverloaded = lowBudgetOrOverloaded,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                    )
                    if (!runStereoRefractionBase && FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail, powerPolicy)) {
                        releaseRefractionTargets()
                    }
                    val waterHeight = environmentRenderer.currentRegionWaterHeight
                    val waterPrimBounds = waterPrimRenderer.activeWaterPrimBounds
                    val eyeInsideWaterPrim = waterPrimRenderer.isEyeInsideAnyWaterPrim
                    val runLeftRefraction = runStereoRefractionBase &&
                        leftPass.hasViewportSize &&
                        FilamentRenderPolicy.isWaterVisibleInFrustum(
                            pose = leftEye,
                            aspect = stereoAspect.toFloat(),
                            fovDegrees = fovDegrees,
                            drawDistanceMeters = effectiveWaterDrawDist,
                            waterHeight = waterHeight,
                            waterPrimBounds = waterPrimBounds,
                            eyeInsideWaterPrim = eyeInsideWaterPrim,
                            near = CAMERA_NEAR,
                        )
                    view.viewport = Viewport(0, 0, halfW, viewportHeight)
                    camera.lookAt(
                        leftEye.eye.x.toDouble(), leftEye.eye.y.toDouble(), leftEye.eye.z.toDouble(),
                        leftEye.center.x.toDouble(), leftEye.center.y.toDouble(), leftEye.center.z.toDouble(),
                        leftEye.up.x.toDouble(), leftEye.up.y.toDouble(), leftEye.up.z.toDouble(),
                    )
                    if (runLeftRefraction) {
                        val redrawLeft = FilamentRenderPolicy.shouldRedrawRefractionPass(
                            hasValidTarget = leftRefractionTargetValid && leftPass.isReady,
                            wasActivePreviousFrame = leftRefractionWasActive,
                            framesSinceLastRedraw = leftRefractionFramesSinceRedraw,
                            previousPose = leftRefractionLastPose,
                            currentPose = leftEye,
                            moderateLoad = moderateLoad,
                        )
                        if (redrawLeft) {
                            leftPass.render(renderer)
                            leftRefractionTargetValid = leftPass.isReady
                            leftRefractionLastPose = leftEye
                            leftRefractionFramesSinceRedraw = 0
                        } else {
                            leftRefractionFramesSinceRedraw++
                        }
                        bindWaterRefractionMap(leftPass.texture)
                        leftRefractionWasActive = true
                    } else {
                        bindWaterRefractionMap(null)
                        leftRefractionWasActive = false
                        leftRefractionFramesSinceRedraw = 0
                    }
                    renderer.render(view)
                    val runRightRefraction = runStereoRefractionBase &&
                        rightPass.hasViewportSize &&
                        FilamentRenderPolicy.isWaterVisibleInFrustum(
                            pose = rightEye,
                            aspect = stereoAspect.toFloat(),
                            fovDegrees = fovDegrees,
                            drawDistanceMeters = effectiveWaterDrawDist,
                            waterHeight = waterHeight,
                            waterPrimBounds = waterPrimBounds,
                            eyeInsideWaterPrim = eyeInsideWaterPrim,
                            near = CAMERA_NEAR,
                        )
                    view.viewport = Viewport(halfW, 0, viewportWidth - halfW, viewportHeight)
                    camera.lookAt(
                        rightEye.eye.x.toDouble(), rightEye.eye.y.toDouble(), rightEye.eye.z.toDouble(),
                        rightEye.center.x.toDouble(), rightEye.center.y.toDouble(), rightEye.center.z.toDouble(),
                        rightEye.up.x.toDouble(), rightEye.up.y.toDouble(), rightEye.up.z.toDouble(),
                    )
                    if (runRightRefraction) {
                        val redrawRight = FilamentRenderPolicy.shouldRedrawRefractionPass(
                            hasValidTarget = rightRefractionTargetValid && rightPass.isReady,
                            wasActivePreviousFrame = rightRefractionWasActive,
                            framesSinceLastRedraw = rightRefractionFramesSinceRedraw,
                            previousPose = rightRefractionLastPose,
                            currentPose = rightEye,
                            moderateLoad = moderateLoad,
                        )
                        if (redrawRight) {
                            rightPass.render(renderer)
                            rightRefractionTargetValid = rightPass.isReady
                            rightRefractionLastPose = rightEye
                            rightRefractionFramesSinceRedraw = 0
                        } else {
                            rightRefractionFramesSinceRedraw++
                        }
                        bindWaterRefractionMap(rightPass.texture)
                        rightRefractionWasActive = true
                    } else {
                        bindWaterRefractionMap(null)
                        rightRefractionWasActive = false
                        rightRefractionFramesSinceRedraw = 0
                    }
                    renderer.render(view)
                    refractionPassActiveNow = runLeftRefraction || runRightRefraction
                    lastStereoApplied = true
                } else {
                    if (lastStereoApplied || abs(lastAppliedFov - fovDegrees.toDouble()) > 0.05) {
                        view.viewport = Viewport(0, 0, viewportWidth, viewportHeight)
                        camera.setProjection(fovDegrees.toDouble(), aspect, CAMERA_NEAR.toDouble(), CAMERA_FAR.toDouble(), Camera.Fov.VERTICAL)
                        lastAppliedFov = fovDegrees.toDouble()
                        if (lastStereoApplied) {
                            lastStereoApplied = false
                            lastStereoEyes = null
                            monoRefractionTargetValid = false
                            attachedSurface?.invalidateVirtualNodes()
                        }
                    }
                    val camForward = (Vec3(targetX, targetY, targetZ + 1f) - Vec3(camPos[0], camPos[1], camPos[2])).normalized()
                    val powerPolicy = currentPowerLoadPolicy()
                    val lowBudgetOrOverloaded = !currentBudget.allowWaterRefraction ||
                        !powerPolicy.allowWaterRefraction
                    val moderateLoad = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ||
                        shadowDetail <= 1
                    val activeWaterBounds = waterPrimRenderer.activeWaterPrimBounds
                    val waterBoundsCount = activeWaterBounds.size
                    val runRefraction = FilamentRenderPolicy.shouldRunRefractionPass(
                        showWater = renderDebugFilter.showWater,
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        isUnderwater = environmentRenderer.isEyeUnderwater,
                        hasWaterPrims = waterPrimRenderer.hasActiveWaterPrims,
                        cameraZ = camPos[2],
                        regionWaterHeight = environmentRenderer.currentRegionWaterHeight,
                        cameraForwardZ = camForward.z,
                        shadowDetail = shadowDetail,
                        batterySaver = effectiveBatterySaver,
                        gpuOverloaded = lowBudgetOrOverloaded,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                    ) &&
                        refractionPass.hasViewportSize &&
                        FilamentRenderPolicy.isWaterVisibleInFrustum(
                            pose = lastCameraPose,
                            aspect = aspect.toFloat(),
                            fovDegrees = fovDegrees,
                            drawDistanceMeters = effectiveDrawDistanceMeters(),
                            waterHeight = environmentRenderer.currentRegionWaterHeight,
                            waterPrimBounds = activeWaterBounds,
                            eyeInsideWaterPrim = waterPrimRenderer.isEyeInsideAnyWaterPrim,
                            near = CAMERA_NEAR,
                        )
                    if (runRefraction) {
                        val redrawMono = FilamentRenderPolicy.shouldRedrawRefractionPass(
                            hasValidTarget = monoRefractionTargetValid && refractionPass.isReady,
                            wasActivePreviousFrame = refractionPassActiveNow,
                            framesSinceLastRedraw = monoRefractionFramesSinceRedraw,
                            previousPose = monoRefractionLastPose,
                            currentPose = lastCameraPose,
                            moderateLoad = moderateLoad,
                            waterVisibilityChanged = waterBoundsCount != monoRefractionLastWaterBoundsCount,
                        )
                        if (redrawMono) {
                            refractionPass.render(renderer)
                            monoRefractionTargetValid = refractionPass.isReady
                            monoRefractionLastPose = lastCameraPose
                            monoRefractionFramesSinceRedraw = 0
                            monoRefractionLastWaterBoundsCount = waterBoundsCount
                        } else {
                            monoRefractionFramesSinceRedraw++
                        }
                        bindWaterRefractionMap(refractionPass.texture)
                        refractionPassActiveNow = true
                    } else {
                        bindWaterRefractionMap(null)
                        refractionPassActiveNow = false
                        monoRefractionFramesSinceRedraw = 0
                        monoRefractionLastWaterBoundsCount = waterBoundsCount
                        if (FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail, powerPolicy)) {
                            releaseRefractionTargets()
                        }
                    }
                    // Amortized local reflection probe cubemap capture (1 face/frame into double-buffered staging).
                    val allowLocalProbe = FilamentRenderPolicy.shouldRunLocalProbeCapture(
                        dynamicSkyIbl = dynamicSkyIbl,
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                        allowLocalProbeCapture = currentBudget.allowLocalProbeCapture,
                    )
                    if (allowLocalProbe) {
                        val probeObj = enclosingLocalProbeObj
                        val probeParams = probeObj?.reflectionProbe
                        val probeCenter = if (probeObj != null && probeParams != null && !probeParams.isMirror) {
                            session.scene.worldTransform(probeObj)?.first
                        } else {
                            null
                        }
                        val nextLocalCubemap = localProbeCapturePass.stepAndRender(
                            renderer = renderer,
                            probeLocalId = probeObj?.localId,
                            probeCenter = probeCenter,
                            probe = probeParams,
                            structuralVersion = session.scene.structuralVersion,
                            cameraNear = CAMERA_NEAR,
                            cameraFar = CAMERA_FAR,
                            moderateLoad = moderateLoad,
                            allowCapture = true,
                            allowDynamicRecapture = powerPolicy.allowDynamicProbeRecapture,
                        )
                        if (nextLocalCubemap !== activeLocalProbeTexture) {
                            activeLocalProbeTexture = nextLocalCubemap
                            if (ibl.updateReflections(engine, scene, nextLocalCubemap ?: reflections.reflections)) {
                                stats = stats.copy(iblRebuilds = ibl.rebuilds)
                            }
                        }
                        localProbeCapturePass.destroyRetired()
                    } else {
                        if (activeLocalProbeTexture != null) {
                            activeLocalProbeTexture = null
                            if (dynamicSkyIbl && ibl.updateReflections(engine, scene, reflections.reflections)) {
                                stats = stats.copy(iblRebuilds = ibl.rebuilds)
                            }
                        }
                        if (FilamentRenderPolicy.shouldReleaseLocalProbeTargets(
                                dynamicSkyIbl = dynamicSkyIbl,
                                deviceTier = deviceTier,
                                powerPolicy = powerPolicy,
                                allowLocalProbeCapture = currentBudget.allowLocalProbeCapture,
                            ) &&
                            localProbeCapturePass.hasAllocatedTargets
                        ) {
                            localProbeCapturePass.releaseTargets()
                        }
                    }
                    // Dedicated half-res planar mirror reflection pass (MIRROR_LAYER excluded on pass view).
                    val allowPlanarMirror = FilamentRenderPolicy.shouldRunPlanarMirrorPass(
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        shadowDetail = shadowDetail,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                        allowPlanarMirrors = currentBudget.allowPlanarMirrors,
                    ) && planarMirrorPass.hasViewportSize && session.scene.hasReflectionProbes
                    val visibleMirror = if (allowPlanarMirror) {
                        val mirrorCuller = FrustumCuller.fromCamera(
                            pose = lastCameraPose.copy(fovYDegrees = fovDegrees),
                            aspect = aspect.toFloat().coerceAtLeast(0.2f),
                            near = CAMERA_NEAR,
                            far = effectiveDrawDistanceMeters().coerceAtLeast(CAMERA_NEAR + 1f),
                        )
                        PlanarMirrorMath.findNearestVisibleMirror(
                            scene = session.scene,
                            cameraEye = lastCameraPose.eye,
                            drawDistanceMeters = effectiveDrawDistanceMeters(),
                            culler = mirrorCuller,
                        )
                    } else {
                        null
                    }
                    if (visibleMirror != null) {
                        val structuralVer = session.scene.structuralVersion
                        val redrawMirror = FilamentRenderPolicy.shouldRedrawPlanarMirrorPass(
                            hasValidTarget = planarMirrorTargetValid && planarMirrorPass.isReady && materials.hasBoundPlanarMirror,
                            wasActivePreviousFrame = planarMirrorWasActive,
                            framesSinceLastRedraw = planarMirrorFramesSinceRedraw,
                            previousMirrorLocalId = planarMirrorLastLocalId,
                            currentMirrorLocalId = visibleMirror.localId,
                            previousPose = planarMirrorLastPose,
                            currentPose = lastCameraPose,
                            structuralVersionChanged = structuralVer != planarMirrorLastStructuralVersion,
                            moderateLoad = moderateLoad,
                        )
                        if (redrawMirror) {
                            // Unbind before writing to prevent a read/write feedback loop.
                            materials.bindPlanarMirrorMap(null, null)
                            val matrix = planarMirrorPass.render(
                                renderer = renderer,
                                mainCameraPose = lastCameraPose,
                                fovYDegrees = fovDegrees.toDouble(),
                                aspect = aspect,
                                mirror = visibleMirror,
                                cameraNear = CAMERA_NEAR,
                                cameraFar = CAMERA_FAR,
                            )
                            if (matrix != null && planarMirrorPass.isReady) {
                                val copied = matrix.copyOf()
                                materials.bindPlanarMirrorMap(
                                    texture = planarMirrorPass.texture,
                                    mirrorMatrix = copied,
                                    activeMirrorLocalId = visibleMirror.localId,
                                )
                                planarMirrorLastMatrix = copied
                                planarMirrorTargetValid = true
                                planarMirrorLastLocalId = visibleMirror.localId
                                planarMirrorLastPose = lastCameraPose
                                planarMirrorFramesSinceRedraw = 0
                                planarMirrorLastStructuralVersion = structuralVer
                            } else {
                                planarMirrorTargetValid = false
                                planarMirrorLastMatrix = null
                            }
                        } else {
                            planarMirrorFramesSinceRedraw++
                            val cachedMatrix = planarMirrorLastMatrix
                            if (cachedMatrix != null) {
                                materials.bindPlanarMirrorMap(
                                    texture = planarMirrorPass.texture,
                                    mirrorMatrix = cachedMatrix,
                                    activeMirrorLocalId = visibleMirror.localId,
                                )
                            }
                        }
                        planarMirrorWasActive = true
                    } else {
                        materials.bindPlanarMirrorMap(null, null)
                        planarMirrorWasActive = false
                        planarMirrorLastLocalId = null
                        planarMirrorFramesSinceRedraw = 0
                        if (FilamentRenderPolicy.shouldReleasePlanarMirrorTarget(
                                shadowDetail = shadowDetail,
                                deviceTier = deviceTier,
                                powerPolicy = powerPolicy,
                                allowPlanarMirrors = currentBudget.allowPlanarMirrors,
                            ) &&
                            planarMirrorPass.isReady
                        ) {
                            planarMirrorPass.releaseTarget()
                            planarMirrorTargetValid = false
                            planarMirrorLastMatrix = null
                        }
                    }
                    renderer.render(view)
                    if (!pictureInPictureMode) {
                        hudRenderer.render(renderer) // the HUD view composites over the world in the same frame
                    }
                }
            } finally {
                renderer.endFrame()
            }
            val activeRecorder = videoRecorder
            val currentVideoState = activeRecorder?.state?.value?.state
            if (activeRecorder != null &&
                (currentVideoState == VideoRecordingState.RECORDING || currentVideoState == VideoRecordingState.STARTING)
            ) {
                val powerState = displayPowerMonitor.telemetry.value.powerState
                val liveDecision = evaluateVideoRecordingPolicy()
                val sampledFreeBytes = activeRecorder.sampleFreeStorageBytesIfDue(frameTimeNanos)
                val stopTrigger = VideoRecordingPolicy.evaluateActiveStopReason(
                    decision = liveDecision,
                    activeMaxDurationMs = activeRecorder.activeMaxDurationMs,
                    elapsedMs = activeRecorder.currentElapsedMs(frameTimeNanos),
                    availableStorageBytes = sampledFreeBytes,
                    isSevereThermal = powerState.isSevereThermal,
                    lowStorageStopFloorBytes = activeRecorder.activeLowStorageStopFloorBytes,
                    activeResolution = activeRecorder.activeResolution.toPolicyCap(),
                    activeBitrateBps = activeRecorder.activeBitrateBps,
                )
                if (stopTrigger != null) {
                    activeRecorder.stop(stopTrigger.toVideoStopReason())
                } else if (cubemapPoseOverride == null && !stereoPreviewEnabled) {
                    val _ = activeRecorder.renderFrameIfDue(
                        renderer = renderer,
                        view = view,
                        camera = camera,
                        fovDegrees = fovDegrees,
                        displayWidth = viewportWidth,
                        displayHeight = viewportHeight,
                        displayAspect = aspect,
                        near = CAMERA_NEAR,
                        far = CAMERA_FAR,
                        frameTimeNanos = frameTimeNanos,
                    )
                }
            }
            textureDestroyer.onFrameCompleted()
            val workNanos = System.nanoTime() - workStartNs
            val frameResult = framePacing.recordRenderedFrame(
                frameTimeNanos = frameTimeNanos,
                workNanos = workNanos,
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
                capturingCubemap = capturingCubemap,
                explicitGpuFallenBehind = renderer.hasGpuFallenBehind(),
                targetFps = decision.targetFps,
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
                dynamicResDirty = true
            }
            if (frameResult.shadowsDirty) {
                sunShadowsDirty = true
            }
            if (frameResult.postProcessingDirty) {
                qualityPostDirty = true
            }
            frames++
        } else {
            // Filament skipped this frame because the GPU/backend thread is still busy.
            // Do not enqueue more update() uploads onto the backed-up command stream,
            // and notify the frame-health tracker, governor, and ADPF across all VSync modes.
            val skippedWorkNanos = System.nanoTime() - workStartNs
            val frameResult = framePacing.recordSkippedFrame(
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
                capturingCubemap = capturingCubemap,
                targetFps = decision.targetFps,
                workNanos = skippedWorkNanos,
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
                dynamicResDirty = true
            }
            if (frameResult.shadowsDirty) {
                sunShadowsDirty = true
            }
            if (frameResult.postProcessingDirty) {
                qualityPostDirty = true
            }
        }
        val windowNanos = frameTimeNanos - fpsClock
        if (windowNanos > 1_000_000_000L) {
            val avgFrameMs = if (fpsClock > 0L && frames > 0) {
                (windowNanos / (frames * 1_000_000f)).coerceAtLeast(0f)
            } else {
                0f
            }
            stats = stats.copy(
                fps = frames,
                vramUsedMb = ((gpuTextures.textureBytesUsed + gpuTextures.mediaTextureBytesUsed) / (1024L * 1024L)).toInt(),
                frameTimeMs = avgFrameMs,
            )
            frames = 0
            fpsClock = frameTimeNanos
        }
    }

    // ---- per-frame update ---------------------------------------------------------------------

    private var targetX = 128f
    private var targetY = 128f
    private var targetZ = 30f
    private var lastAvatarEyeHeight: Float = AvatarRig.eyeOffsetZ(AvatarRig.REST_HEIGHT)
    private val camPos = FloatArray(3)

    /** Cast a picking ray from screen pixel coordinates ([xPx], [yPx]) against the live scene. */
    fun pickAtScreen(xPx: Float, yPx: Float, widthPx: Int = viewportWidth, heightPx: Int = viewportHeight): PickHit? = viewportPicker.pickAtScreen(xPx, yPx, widthPx, heightPx)

    /** Cast a picking ray straight through the center reticle (Mouselook / Gamepad interact). */
    override fun pickCenter(): PickHit? = viewportPicker.pickCenter(viewportWidth, viewportHeight, aspect.toFloat())

    /** Cast a diagnostic ray through the active reticle center and deliver hits to [onDiagnosticPick]. */
    override fun pickDiagnosticCenter(): Boolean = viewportPicker.pickDiagnosticCenter(attachedSurface)

    /** Thread-safe check whether [o] renders as a rigged mesh (attachment or Animesh). */
    internal fun isRiggedMeshObject(o: SimObject): Boolean = pickingSupport.isRiggedMeshObject(o)

    /** Thread-safe world transform for picking, resolving bone-anchored and rigged body attachments. */
    internal fun pickTransformForObject(o: SimObject): Pair<Vec3, Quat>? = pickingSupport.pickTransformForObject(o)

    /** Thread-safe CPU triangle faces for exact ray-picking of prims, meshes, sculpts, and rigged attachments. */
    internal fun cpuFacesForPick(o: SimObject, distance: Float): List<MeshFace>? = pickingSupport.cpuFacesForPick(o, distance)

    /** Current world eye position (used by 360-degree panorama cubemap capture). */
    override fun currentEyePosition(): Vec3 = lastCameraPose.eye

    private fun update(dt: Float, now: Long) {
        elapsedSeconds += dt
        val own = ownLocalId?.let { session.scene.get(it) }
        val ownTransform = own?.let { session.scene.interpolatedWorldTransform(it, now) }
        val ownPos = ownTransform?.first
        val rp = session.agentPosition.value
        if (ownPos != null) {
            targetX = ownPos.x
            targetY = ownPos.y
            targetZ = ownPos.z
        } else if (rp != null) {
            targetX = rp.x
            targetY = rp.y
            targetZ = rp.z
        }

        cameraRig.applyDistanceLimits(
            minMeters = session.rlva.minCameraDistanceMeters(),
            maxMeters = session.rlva.maxCameraDistanceMeters(),
        )
        val seatTransform = own?.takeIf { it.parentId != 0L }
            ?.let { session.scene.get(it.parentId) }
            ?.let { session.scene.interpolatedWorldTransform(it, now) }
        cameraRig.updateSitFrame(seatTransform?.first, seatTransform?.second)
        cameraRig.updateFocusTargetPosition(session.scene, now)
        val avatarPos = Vec3(targetX, targetY, targetZ)
        val eyeHeight = avatarRenderer.eyeOffsetZ(own, session.scene, session.isSeated.value)
        lastAvatarEyeHeight = eyeHeight
        val avatarHeadingRad = if (seatTransform != null) {
            CameraRig.yawFromRotation(ownTransform?.second ?: seatTransform.second, session.bodyYawRadians)
        } else {
            session.bodyYawRadians
        }
        cameraRig.stepFollowCam(
            dtSeconds = dt,
            avatarPos = avatarPos,
            avatarEyeHeight = eyeHeight,
            avatarHeadingRad = avatarHeadingRad,
        )
        val pose = cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)
        lastCameraPose = pose
        onCameraPoseUpdated?.invoke(pose.eye, pose.center)
        onSpatialPoseUpdated?.invoke(pose.eye, pose.center, avatarPos)
        camPos[0] = pose.eye.x
        camPos[1] = pose.eye.y
        camPos[2] = pose.eye.z
        camera.lookAt(
            pose.eye.x.toDouble(), pose.eye.y.toDouble(), pose.eye.z.toDouble(),
            pose.center.x.toDouble(), pose.center.y.toDouble(), pose.center.z.toDouble(),
            pose.up.x.toDouble(), pose.up.y.toDouble(), pose.up.z.toDouble(),
        )
        val effectiveDrawDist = effectiveDrawDistanceMeters()
        val cullFovDegrees = (fovDegrees + 8f).coerceAtMost(165f)
        frustumCuller = if (stereoPreviewEnabled && viewportWidth >= 2) {
            val halfW = viewportWidth / 2
            val stereoAspect = halfW.toFloat() / viewportHeight.coerceAtLeast(1)
            val (leftEye, rightEye) = cameraRig.resolveStereoEyes(
                avatarPos,
                avatarEyeHeight = lastAvatarEyeHeight,
                headTrackingPaused = stereoHeadTrackingPaused,
            )
            lastStereoEyes = leftEye to rightEye
            FrustumCuller.fromStereoEyes(
                leftEye = leftEye.copy(fovYDegrees = cullFovDegrees),
                rightEye = rightEye.copy(fovYDegrees = cullFovDegrees),
                stereoAspect = stereoAspect,
                near = CAMERA_NEAR,
                far = effectiveDrawDist + 32f,
            )
        } else {
            FrustumCuller.fromCamera(
                pose = pose.copy(fovYDegrees = cullFovDegrees),
                aspect = aspect.toFloat().coerceAtLeast(0.2f),
                near = CAMERA_NEAR,
                far = effectiveDrawDist + 32f,
            )
        }
        drainPendingDeviceTier()
        syncDynamicResolution()

        gpuTextures.beginFrame(currentBudget)
        drainPendingTrim()
        drainPendingBudget()
        drainPendingGpuCacheFlush()
        applyReadyReflections()
        gpuTextures.drainPriorityQueue(currentBudget.maxUploadsPerFrame)
        gpuTextures.pruneMediaTextures(System.currentTimeMillis())
        var mediaFrameCreated = false
        for (event in session.drainMediaFrames()) {
            val impl = session.mediaImplFor(event.objectId, event.faceIndex) ?: continue
            if (gpuTextures.updateMediaFrame(impl.mediaTextureId, event.frame, impl.backgroundColorArgb, impl.needsNewTexture)) {
                session.markMediaTextureCreated(event.objectId, event.faceIndex)
                mediaFrameCreated = true
            }
        }
        val isMouselookNow = cameraRig.mode == CameraMode.MOUSELOOK
        if (isMouselookNow != lastSyncedMouselook && renderDebugFilter.hideSelfInMouselook) {
            forceSync = true
        }
        val structuralVer = session.scene.structuralVersion
        val structuralChanged = structuralVer != lastStructuralVersion
        val materialVer = materialFetcher.completionVersion
        val legacyMaterialVer = resolveLegacyMaterialCompletionVersion(legacyMaterialFetcher)
        val materialChanged = materialVer != lastMaterialCompletionVersion ||
            legacyMaterialVer != lastLegacyMaterialCompletionVersion
        val motionBatch = session.scene.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        waterPrimSyncCache.noteMotionDirty(motionBatch.localIds, motionBatch.overflowed)
        if (motionBatch.overflowed) {
            projectorShadowSceneMotionDirty = true
            forceSync = true
        }
        val anyPendingStreams = hasPendingStreams || hudRenderer.hasPendingHudAssets
        val syncIntervalNs = WorldRenderOptimization.syncIntervalNanos(anyPendingStreams)
        val shouldSyncNow = FilamentRenderPolicy.shouldRunSceneSync(
            nowMs = now / 1_000_000L,
            lastSyncMs = lastSync / 1_000_000L,
            sceneVersionChanged = structuralChanged,
            forceSync = forceSync || materialChanged || (anyPendingStreams && now - lastSync > syncIntervalNs),
            gpuOverloaded = framePacing.isGpuOverloaded || currentBudget.tier != AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaver = effectiveBatterySaver,
        )
        var posesUpdatedThisFrame = false
        if (shouldSyncNow) {
            lastStructuralVersion = structuralVer
            lastMaterialCompletionVersion = materialVer
            lastLegacyMaterialCompletionVersion = legacyMaterialVer
            lastSync = now
            forceSync = false
            syncObjects(now, dt)
            posesUpdatedThisFrame = true
            patchActiveMovingTransforms(now)
        } else {
            if (motionBatch.localIds.isNotEmpty()) {
                patchMovedDrawnTransforms(motionBatch.localIds, now)
            }
            patchActiveMovingTransforms(now, skipIds = motionBatch.localIds)
            if (currentBudget.predictivePreloadsAllowed && now - predictivePreloadCoordinator.lastScheduleNanos >= PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS) {
                schedulePredictiveTexturePreloadAsync(now)
            }
        }
        updateAvatarsEveryFrame(dt, now, posesAlreadyUpdated = posesUpdatedThisFrame)
        stepDynamicEffects()
        syncBeacon(now)
        hudRenderer.sync(
            structuralVersion = structuralVer,
            motionBatch = motionBatch,
            mediaFrameCreated = mediaFrameCreated,
            allowStreamPoll = shouldSyncNow,
        )
        syncLights(dt)
        val region = session.region.value
        if (region != null && region.handle != 0L) {
            val terrainStep = TerrainLodPolicy.selectStep(
                effectiveLodFactor = effectiveWorldLodFactor(lodFactor, currentBudget.lodScaleMultiplier),
                budgetTier = currentBudget.tier,
            )
            if (terrain.update(session.heightmap, region.terrain, region.gridX, region.gridY, now, step = terrainStep)) {
                projectorShadowSceneMotionDirty = true
            }
            terrain.updateDetail(
                region.terrain,
                textureCapabilityUrl = session.capabilities.value["GetTexture"],
            )
        }
        val enclosingProbe = ReflectionProbeEvaluator.findEnclosingProbe(
            session.scene,
            camPos[0],
            camPos[1],
            camPos[2],
            includeMirrors = false,
        )
        enclosingLocalProbeObj = enclosingProbe
        if (localProbeAmbiance.update(enclosingProbe, dt) && dynamicSkyIbl) {
            val _ = ibl.updateLocalProbeAmbiance(localProbeAmbiance.currentAmbiance)
        }
        syncEnvironment(now)
        val waterH = session.region.value?.waterHeight ?: 20f
        val envTimeSeconds = ((now - envStart) / 1e9).toFloat()
        if (environmentRenderer.updateFrame(waterH, camPos, envTimeSeconds, lighting)) {
            materials.refog(lighting)
        }
        waterPrimRenderer.updateFrame(camPos, elapsedSeconds)
        if (sunShadowsDirty) {
            syncSunShadows()
        }
        val safeAspect = aspect.toFloat().coerceAtLeast(0.2f)
        val auroraFrame = AuroraAtmosphere.evaluate(
            sample = latestEnvSample,
            cameraPose = pose,
            aspectRatio = safeAspect,
            waterHeight = waterH,
            timeSeconds = elapsedSeconds,
            settings = auroraSettings,
            glowEnabled = glowOn,
        )
        latestAuroraFrame = auroraFrame
        val lookSnap = cinematicLook
        val studioOverride = lookSnap.studioBackdrop.overridesWorldSky
        val showSkyLayer = renderDebugFilter.showSky && renderDebugFilter.isolatedLocalId == null && !studioOverride
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val powerPolicy = currentPowerLoadPolicy()
        val capOptionalPostFx = !powerPolicy.allowOptionalPostFx || tierPolicy.capOptionalPostFx
        val effectiveAuroraStrength = FilamentRenderPolicy.resolveSkyAuroraStrength(
            rawStrength = auroraFrame.auroraStrength,
            showSky = showSkyLayer,
            filter = renderDebugFilter,
            capOptionalPostFx = capOptionalPostFx,
        )
        val effectiveGodRaysStrength = FilamentRenderPolicy.resolveGodRaysStrength(
            rawStrength = auroraFrame.godRaysStrength,
            showSky = showSkyLayer,
            filter = renderDebugFilter,
            capOptionalPostFx = capOptionalPostFx,
        )
        environmentRenderer.updateAurora(
            aurora = auroraFrame,
            timeSeconds = elapsedSeconds,
            aspect = safeAspect,
            showSky = showSkyLayer,
            effectiveAuroraStrength = effectiveAuroraStrength,
            effectiveGodRaysStrength = effectiveGodRaysStrength,
        )
        syncStudioBackdrop(lookSnap.studioBackdrop)

        val effectsBudget = resolveEffectsBudget()
        val wSettings = weatherSettings
        val showWeather = showSkyLayer && !studioOverride && effectsBudget.allowWeather
        val weatherActiveSetting = showWeather &&
            wSettings.precipitationKind != PrecipitationKind.NONE &&
            wSettings.intensity > 0.01f
        if (weatherActiveSetting &&
            effectsBudget.allowWeatherShelterQuery &&
            wSettings.shelterCullingEnabled &&
            now - lastWeatherShelterCheckNs > effectsBudget.weatherShelterCheckIntervalNs
        ) {
            lastWeatherShelterCheckNs = now
            val nearbyForShelter = ArrayList<SimObject>(64)
            session.scene.queryVisibleWorldObjects(
                camX = pose.eye.x,
                camY = pose.eye.y,
                camZ = pose.eye.z,
                maxDistanceMeters = 36f,
                culler = null,
                outObjects = nearbyForShelter,
            )
            cachedWeatherSheltered = WeatherEngine.isCameraSheltered(pose.eye, nearbyForShelter, waterH)
        } else if (!weatherActiveSetting || !effectsBudget.allowWeatherShelterQuery || !wSettings.shelterCullingEnabled) {
            cachedWeatherSheltered = false
        }
        val weatherFrame = WeatherEngine.evaluate(
            settings = wSettings,
            cameraEye = pose.eye,
            waterHeight = waterH,
            timeSeconds = elapsedSeconds,
            overheadRoofDetected = cachedWeatherSheltered,
        )
        latestWeatherFrame = weatherFrame
        weatherRenderer.update(
            frame = weatherFrame,
            cameraPos = camPos,
            timeSeconds = elapsedSeconds,
            enabledByFilter = showWeather,
            maxDropCount = effectsBudget.maxWeatherDrops,
        )
        val targetLightningBoost = if (showWeather) weatherFrame.lightningFlashIntensity * 2.4f else 0f
        if (abs(targetLightningBoost - appliedLightningBoost) > 0.01f) {
            appliedLightningBoost = targetLightningBoost
            val lm = engine.lightManager
            val li = lm.getInstance(sunEntity)
            if (li != 0) {
                lm.setIntensity(li, (SUN_INTENSITY * (1f + appliedLightningBoost)).coerceAtMost(240_000f))
            }
        }
        syncGlow()
        syncQualityPostOptions()
        syncAuroraFog(auroraFrame)
        stepParticles(dt)
        projectedLabels.update(
            session = session,
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = drawDistanceMeters,
            selfLocalId = ownLocalId,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            nowNanos = now,
            destroyed = destroyed,
            cubemapPoseOverride = cubemapPoseOverride,
            stereoPreviewEnabled = stereoPreviewEnabled,
            lastStereoEyes = lastStereoEyes,
            derenderedIds = assetBlacklist.objectAndAvatarIds,
            hudHoverLabelsProvider = { hudRenderer.projectedHoverLabels(viewportWidth, viewportHeight) },
            avatarPoseProvider = { avatarRenderer.poseFor(it) },
            hideSelfAttachments = isMouselookNow && renderDebugFilter.hideSelfInMouselook,
        )
    }

    @Volatile private var ownLocalId: Long? = null
    private var lastSyncedMouselook: Boolean = false

    @Volatile private var nearbyInteractiveTargets: List<VirtualAccessibilityTarget> = emptyList()
    private var lastA11yTargetsSyncNs: Long = 0L

    /**
     * Fast-path O(k) transform patch for objects that received texture-free `ObjectChange.Motion`
     * updates or have active dead-reckoning kinematics without bumping [SceneStore.structuralVersion].
     * Updates Filament `TransformManager` matrices in place and skips `refreshTextures` / `ResolvedPbr.resolve`.
     */
    private fun patchMovedDrawnTransforms(movedIds: LongArray, nowNanos: Long, skipIds: LongArray? = null) {
        val effectiveLodFactor = (lodFactor * currentBudget.lodScaleMultiplier).coerceAtLeast(0.25f)
        for (i in movedIds.indices) {
            val localId = movedIds[i]
            if (skipIds != null && skipIds.isNotEmpty() && localId in skipIds) continue
            val d = drawn[localId]
            val o = session.scene.get(localId) ?: continue
            if (d == null) {
                val wt = session.scene.interpolatedWorldTransform(o, nowNanos) ?: continue
                if (staticInstancePool.updateMemberTransform(localId, o, wt.first, wt.second)) {
                    projectorShadowSceneMotionDirty = true
                    val currentMeshLod = staticInstancePool.meshLodFor(localId)
                    if (!o.isAvatar && o.pcode == PCode.PRIM && currentMeshLod != null) {
                        val dx = wt.first.x - camPos[0]
                        val dy = wt.first.y - camPos[1]
                        val dz = wt.first.z - camPos[2]
                        val dist = sqrt(dx * dx + dy * dy + dz * dz)
                        val desiredLod = MeshLod.selectLodName(dist, meshRadius(o), effectiveLodFactor, currentLod = currentMeshLod)
                        if (desiredLod != currentMeshLod) {
                            forceSync = true
                        }
                    }
                }
                continue
            }
            if (o.isAvatar || (d.isAnimesh && d.riggedSkin != null && d.ownerAvatarLocalId == null)) {
                val poseTarget = if (d.isAnimesh && d.animeshRootLocalId != null && d.animeshRootLocalId != o.localId) {
                    session.scene.get(d.animeshRootLocalId) ?: o
                } else {
                    o
                }
                val wt = session.scene.interpolatedWorldTransform(poseTarget, nowNanos) ?: continue
                applyTransformAndMarkProjectorShadow(
                    d,
                    wt.first.x,
                    wt.first.y,
                    wt.first.z,
                    wt.second.x,
                    wt.second.y,
                    wt.second.z,
                    wt.second.w,
                    1f,
                    1f,
                    1f,
                    isAvatar = true,
                    isAvatarOrAnimeshBounds = true,
                )
            } else if (d.ownerAvatarLocalId != null) {
                if (localId !in animatedDrawnIds) {
                    val owner = session.scene.get(d.ownerAvatarLocalId)?.takeIf { it.isAvatar } ?: continue
                    val attachRoot = session.scene.attachmentRoot(o) ?: continue
                    val avatarWt = session.scene.interpolatedWorldTransform(owner, nowNanos) ?: continue
                    val tr = avatarRenderer.attachmentWorldTransform(
                        owner,
                        avatarWt.first,
                        avatarWt.second,
                        attachRoot,
                        o,
                        session.scene,
                        d.isRiggedAttachment,
                        isAnimesh = d.isAnimesh && d.riggedSkin != null,
                    ) ?: continue
                    applyTransformAndMarkProjectorShadow(
                        d,
                        tr.first.x,
                        tr.first.y,
                        tr.first.z,
                        tr.second.x,
                        tr.second.y,
                        tr.second.z,
                        tr.second.w,
                        tr.third.x,
                        tr.third.y,
                        tr.third.z,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = false,
                    )
                }
            } else {
                val wt = session.scene.interpolatedWorldTransform(o, nowNanos) ?: continue
                applyTransformAndMarkProjectorShadow(
                    d,
                    wt.first.x,
                    wt.first.y,
                    wt.first.z,
                    wt.second.x,
                    wt.second.y,
                    wt.second.z,
                    wt.second.w,
                    abs(o.scale.x),
                    abs(o.scale.y),
                    abs(o.scale.z),
                    isAvatar = false,
                )
                if (!o.isAvatar && o.pcode == PCode.PRIM && d.meshLod != null) {
                    val dx = wt.first.x - camPos[0]
                    val dy = wt.first.y - camPos[1]
                    val dz = wt.first.z - camPos[2]
                    val dist = sqrt(dx * dx + dy * dy + dz * dz)
                    val desiredLod = MeshLod.selectLodName(dist, meshRadius(o), effectiveLodFactor, currentLod = d.meshLod)
                    if (desiredLod != d.meshLod) {
                        forceSync = true
                    }
                }
            }
        }
    }

    private fun patchActiveMovingTransforms(nowNanos: Long, skipIds: LongArray? = null) {
        val activeIds = session.scene.activeMovingLocalIds(nowNanos)
        if (activeIds.isNotEmpty()) {
            patchMovedDrawnTransforms(activeIds, nowNanos, skipIds = skipIds)
        }
    }

    private fun syncObjects(now: Long, dt: Float = 0f) {
        val budget = currentBudget
        // Pump any completed/pending async texture streams into RAM & GPU before creating or binding visible objects.
        sharedPool.pumpAsyncStreams(textureFetcherRef)
        gpuTextures.drainPriorityQueueAndCollectUploaded(budget.maxUploadsPerFrame)

        val me = session.selfId
        ownLocalId = me?.let { session.scene.findByFullId(it)?.takeIf { obj -> obj.isAvatar }?.localId }
        val baseFilter = renderDebugFilter
        val filter = if (cinematicLook.isolateSelfOnly && ownLocalId != null && baseFilter.isolatedLocalId == null) {
            baseFilter.copy(isolatedLocalId = ownLocalId, showSky = false, showWater = false, showTerrain = false)
        } else {
            baseFilter
        }
        val isMouselook = cameraRig.mode == CameraMode.MOUSELOOK
        lastSyncedMouselook = isMouselook
        updateWornHuds()
        syncWaterPrims(now / 1_000_000L)

        val camVec = Vec3(camPos[0], camPos[1], camPos[2])
        val cullingPose = if (stereoPreviewEnabled && viewportWidth >= 2) {
            lastStereoEyes?.first ?: lastCameraPose
        } else {
            lastCameraPose
        }
        val camForward = BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)
        val readyVersionBeforeSync = readyAttachmentsVersion
        val materialVersionBeforeSync = materialFetcher.completionVersion
        // Ensure poses, `.anim` tracks, VisualParams morphs, ARC JellyDolls, and progressive BoM are ready.
        avatarRenderer.updatePoses(
            scene = session.scene,
            dt = dt,
            nowNanos = now,
            ownAvatarId = me,
            cameraPos = camVec,
            readyAttachmentIds = drawn.keys,
            readyAttachmentsVersion = readyAttachmentsVersion,
            materialVersion = materialVersionBeforeSync,
            baseColorResolver = ::resolveBaseColorNoFetch,
            triangleLookup = attachmentTriangleLookup,
            meshDecodeVersion = meshes.decodeCompletionVersion,
            frustumCuller = frustumCuller,
            batterySaverEnabled = effectiveBatterySaver,
            governorTier = budget.tier,
            maxSkinDistanceMeters = if (gpuSkinningEnabled) AVATAR_GPU_SKIN_DISTANCE else AVATAR_SKIN_DISTANCE,
        )
        val keep = HashSet<Long>()
        var pending = 0
        var failed = 0
        var skippedSculpts = 0
        val culler = frustumCuller
        val drawDist = effectiveDrawDistanceMeters()
        val maxObjects = maxDrawnObjects
        val selfLocalId = ownLocalId
        val sceneVersion = session.scene.structuralVersion
        val blacklist = assetBlacklist
        val blVer = blacklistVersion.get()
        val derenderedIds = blacklist.objectAndAvatarIds
        val minScreenSizePx = WorldRenderOptimization.resolveScreenSizeCullMinPx(
            deviceTier = deviceTier,
            thermalTier = appliedThermalTier,
            batterySaverEnabled = batterySaverEnabled,
        )
        val vpHeight = viewportHeight
        val currentFov = fovDegrees
        val exemptIds = selectedLocalIds
        val culling = bgPrepWorker.consumeIfFresh(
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
            // Water prims stay in `drawn` with hidden faces so touch/edit picking continues working.
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = avatarRenderer::isJellyDolled,
            derenderedIds = derenderedIds,
            selfAvatarId = me,
            minScreenSizePx = minScreenSizePx,
            viewportHeightPx = vpHeight,
            fovYDegrees = currentFov,
            exemptLocalIds = exemptIds,
            priorVisibleLocalIds = lastVisibleCandidateIds,
        )
        val candidates = culling.candidates
        lastVisibleCandidateIds.clear()
        for (c in candidates) {
            lastVisibleCandidateIds += c.obj.localId
        }
        val jellySnapshot = HashSet<Long>()
        for (av in session.scene.avatars()) {
            if (avatarRenderer.isJellyDolled(av.localId)) jellySnapshot += av.localId
        }
        bgPrepWorker.schedule(
            scene = session.scene,
            camPos = camVec,
            drawDistanceMeters = drawDist,
            culler = culler,
            filter = filter,
            selfLocalId = selfLocalId,
            isMouselook = isMouselook,
            waterHiddenLocalIds = emptySet(),
            isJellyDolledSnapshot = jellySnapshot,
            derenderedIds = derenderedIds,
            selfAvatarId = me,
            blacklistVersion = blVer,
            camForward = camForward,
            minScreenSizePx = minScreenSizePx,
            viewportHeightPx = vpHeight,
            fovYDegrees = currentFov,
            exemptLocalIds = exemptIds,
            priorVisibleLocalIds = lastVisibleCandidateIds,
        )
        val avatars = culling.avatarsCount
        val attachments = culling.attachmentsCount
        val culled = culling.culledCount
        animatedDrawnIds.clear()
        flexDrawnIds.clear()
        texAnimDrawnIds.clear()
        var created = 0
        var drawnCount = 0
        val effectiveLodFactor = effectiveWorldLodFactor(lodFactor, budget.lodScaleMultiplier)
        val eyeForAlpha = lastCameraPose.eye
        val pendingStaticInstances = ArrayList<Pair<StaticInstanceBatchKey, PendingStaticInstance>>()
        for (c in candidates) {
            if (drawnCount >= maxObjects) break
            val o = c.obj
            val dist = sqrt(c.distSq)
            val effectiveRadius = if (c.ownerAvatar != null) maxOf(meshRadius(o), AVATAR_ATTACHMENT_MIN_RADIUS) else meshRadius(o)
            val currentMeshLod = drawn[o.localId]?.meshLod ?: staticInstancePool.meshLodFor(o.localId)
            val meshLod = if (!o.isAvatar && o.pcode == PCode.PRIM) {
                MeshLod.selectLodName(dist, effectiveRadius, effectiveLodFactor, currentLod = currentMeshLod)
            } else {
                null
            }
            val ownerKey = c.ownerAvatar?.localId ?: 0L
            val animeshRoot = session.scene.animeshRoot(o)
            val animeshRootKey = animeshRoot?.localId ?: 0L
            val castShadows = WorldRenderOptimization.shouldCastShadows(o, hud = false, dist, effectiveRadius, drawDist)
            val sig = signature(o, meshLod, ownerKey, c.attachRoot?.attachmentPoint ?: 0, animeshRootKey)
            val attPointName = c.attachRoot?.let { AttachmentPoint.of(it.attachmentPoint)?.name }
            val isSelfAv = o.isAvatar && o.localId == selfLocalId
            val isBodyAtt = c.attachRoot != null
            val isSelfAtt = isBodyAtt && c.ownerAvatar?.localId == selfLocalId
            val geomKind = when {
                o.isAvatar -> "AvatarBody"
                o.sculpt?.kind == SculptKind.MESH -> "LLMesh"
                o.sculpt != null -> "Sculpt"
                else -> "Prim"
            }
            val assetStr = o.sculpt?.assetId?.toString()
            if (StaticInstancingPolicy.isEligibleForStaticInstancing(
                    o = o,
                    hasOwnerAvatar = c.ownerAvatar != null,
                    hasAttachRoot = c.attachRoot != null,
                    isWaterHidden = o.localId in waterHiddenLocalIds,
                    isAnimesh = animeshRoot != null,
                )
            ) {
                var activeMeshLod = meshLod
                var activeSig = sig
                val faces = DrawnRetentionPolicy.resolveStaticInstancingFaces(
                    requestedFaces = facesFor(o, dist, lodOverride = meshLod),
                    requestedMeshLod = meshLod,
                    currentMeshLod = currentMeshLod,
                    hasExistingDrawn = drawn[o.localId] != null,
                    onRequestedMissing = {
                        when {
                            o.sculpt?.kind == SculptKind.MESH -> if (meshes.failure(o.sculpt!!.assetId) != null) failed++ else pending++
                            o.sculpt != null -> if (sculpts.failure(o.sculpt!!.assetId) != null) skippedSculpts++ else pending++
                        }
                    },
                    facesForFallbackLod = { fallbackLod -> facesFor(o, dist, lodOverride = fallbackLod) },
                    onFallbackResolved = { fallbackLod ->
                        activeMeshLod = fallbackLod
                        activeSig = signature(o, fallbackLod, ownerKey)
                    },
                    onKeepExistingDrawn = {
                        keep += o.localId
                        drawnCount++
                    },
                ) ?: continue
                val prepared = prepareStaticInstanceCandidate(
                    candidate = c,
                    distMeters = dist,
                    sig = activeSig,
                    meshLod = activeMeshLod,
                    castShadows = castShadows,
                    faces = faces,
                    geomKind = geomKind,
                    assetStr = assetStr,
                    cameraEye = eyeForAlpha,
                )
                if (prepared != null) {
                    pendingStaticInstances += prepared.batchKey to prepared
                    drawnCount++
                    continue
                }
            }
            val existing = drawn[o.localId]
            var d = existing
            if (existing != null && existing.signature == sig) {
                // Keep active drawn object when signature is unchanged.
            } else if (created >= budget.maxCreatePerSync) {
                forceSync = true
            } else {
                val built: Drawn? = if (o.isAvatar) {
                    val useGpuAvatar = gpuSkinningEnabled
                    val faces = if (useGpuAvatar) {
                        val maxIdx = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255)
                        val cacheKey = RiggedMeshCacheKey(
                            assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                            lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                            maxBoneIndex = maxIdx,
                            maxBonesLimit = 255,
                        )
                        riggedMeshCache.getOrPut(cacheKey) {
                            avatarRenderer.buildGpuSkinnedAvatarBodyFaces()
                        } ?: emptyList()
                    } else {
                        avatarRenderer.buildAvatarBodyFaces(o.localId, o.scale.z)
                    }
                    val boneCount = if (useGpuAvatar) AvatarBodyMesh.SKIN.jointNames.size else 0
                    buildDrawn(
                        o, sig, faces, ownsFaces = !useGpuAvatar, ownerAvatarLocalId = o.localId,
                        isGpuSkinned = useGpuAvatar, boneCount = boneCount,
                        castShadows = castShadows,
                        isSelfAvatar = isSelfAv, geometryKind = geomKind,
                    )?.also { avatarDrawn ->
                        if (useGpuAvatar) {
                            avatarRenderer.uploadInitialAvatarBodyBones(o.localId, o.scale.z, avatarDrawn, rm)
                        }
                        avatarDrawn.appliedPoseRevision = avatarRenderer.stateFor(o.localId)?.poseRevision ?: -1L
                    }
                } else if ((c.ownerAvatar != null || animeshRoot != null) && o.sculpt?.kind == SculptKind.MESH) {
                    buildRiggedOrStaticMeshDrawn(
                        o = o,
                        ownerAvatar = c.ownerAvatar,
                        animeshRoot = animeshRoot,
                        sig = sig,
                        lod = meshLod!!,
                        dist = dist,
                        selfLocalId = selfLocalId,
                        castShadows = castShadows,
                        isSelfAttachment = isSelfAtt,
                        attachmentPointName = attPointName,
                        assetStr = assetStr,
                        geomKind = geomKind,
                        onMissingAsset = { assetId -> if (meshes.failure(assetId) != null) failed++ else pending++ },
                    )
                } else if (o.flexible != null && o.sculpt == null && o.pcode == PCode.PRIM) {
                    val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
                    val detail = MeshLod.primDetailForLodName(meshLod)
                    val primKey = SharedGeometryKey.Prim(o.params, mask, detail)
                    val baseFaces = sharedPool.getOrPutFaces(primKey) {
                        mirrorIfNeeded(PrimVolume.build(o.params, detail = detail).faces, mask)
                    } ?: emptyList()
                    val uploaded = baseFaces.map { Geometry.upload(engine, it, sharedPool.geometryScratchPool) }
                    if (baseFaces.isNotEmpty()) {
                        sharedPool.consumeGeometryAfterGpuUpload(primKey, keepCpuFacesForSkinning = false)
                    }
                    buildDrawn(
                        o, sig, uploaded, ownsFaces = true, baseFlexMesh = baseFaces,
                        ownerAvatarLocalId = c.ownerAvatar?.localId, castShadows = castShadows,
                        isBodyAttachment = isBodyAtt, isSelfAttachment = isSelfAtt, attachmentPointName = attPointName,
                        meshLod = meshLod, geometryKind = geomKind,
                    )
                } else {
                    val faces = facesFor(o, dist, lodOverride = meshLod)
                    if (faces == null) {
                        when {
                            o.sculpt?.kind == SculptKind.MESH -> if (meshes.failure(o.sculpt!!.assetId) != null) failed++ else pending++
                            o.sculpt != null -> if (sculpts.failure(o.sculpt!!.assetId) != null) skippedSculpts++ else pending++
                        }
                        null
                    } else {
                        buildDrawn(
                            o, sig, faces, ownerAvatarLocalId = c.ownerAvatar?.localId, castShadows = castShadows,
                            isBodyAttachment = isBodyAtt, isSelfAttachment = isSelfAtt, attachmentPointName = attPointName,
                            meshAssetId = assetStr, meshLod = meshLod, geometryKind = geomKind,
                        )
                    }
                }
                d = DrawnRetentionPolicy.resolveDrawn(
                    existing = existing,
                    signatureMatches = false,
                    created = created,
                    maxCreatePerSync = budget.maxCreatePerSync,
                    onCapDeferred = { forceSync = true },
                    buildReplacement = { built },
                    onReplace = { old, replacement ->
                        if (old != null) destroyDrawn(old)
                        drawn[o.localId] = replacement
                        readyAttachmentsVersion++
                        created++
                    },
                )
            }
            if (d == null) {
                if (created >= budget.maxCreatePerSync) {
                    keep += o.localId
                }
                continue
            }
            if (d === existing && d.appliedCastShadows != castShadows) {
                val inst = rm.getInstance(d.entity)
                if (inst != 0) rm.setCastShadows(inst, castShadows)
                d.appliedCastShadows = castShadows
            }
            keep += o.localId
            drawnCount++
            if (d.ownerAvatarLocalId != null || (d.isAnimesh && d.riggedSkin != null)) {
                animatedDrawnIds += o.localId
            }
            if (o.flexible != null && d.baseFlexMesh != null) {
                flexDrawnIds += o.localId
            }
            if (o.textureAnim?.isEnabled == true) {
                texAnimDrawnIds += o.localId
            }
            refreshTextures(d, o, distMeters = dist)
            when {
                o.isAvatar -> {
                    applyTransformAndMarkProjectorShadow(
                        d,
                        c.pos.x,
                        c.pos.y,
                        c.pos.z,
                        c.rot.x,
                        c.rot.y,
                        c.rot.z,
                        c.rot.w,
                        1f,
                        1f,
                        1f,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = true,
                    )
                }

                c.ownerAvatar != null && c.attachRoot != null -> {
                    val isRiggedAnimesh = d.isAnimesh && d.riggedSkin != null
                    val tr = avatarRenderer.attachmentWorldTransform(
                        c.ownerAvatar,
                        c.pos,
                        c.rot,
                        c.attachRoot,
                        o,
                        session.scene,
                        d.isRiggedAttachment,
                        isAnimesh = isRiggedAnimesh,
                    ) ?: continue
                    applyTransformAndMarkProjectorShadow(
                        d,
                        tr.first.x,
                        tr.first.y,
                        tr.first.z,
                        tr.second.x,
                        tr.second.y,
                        tr.second.z,
                        tr.second.w,
                        tr.third.x,
                        tr.third.y,
                        tr.third.z,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = isRiggedAnimesh,
                    )
                }

                d.isAnimesh && d.riggedSkin != null -> {
                    // Rigged Animesh bakes root scale.z into AvatarRig.computePose; keep entity transform unit-scaled
                    // and anchored at the linkset root transform for multi-prim Animesh linksets.
                    val rootWt = if (animeshRoot != null && animeshRoot.localId != o.localId) {
                        session.scene.interpolatedWorldTransform(animeshRoot, now) ?: (c.pos to c.rot)
                    } else {
                        c.pos to c.rot
                    }
                    applyTransformAndMarkProjectorShadow(
                        d,
                        rootWt.first.x,
                        rootWt.first.y,
                        rootWt.first.z,
                        rootWt.second.x,
                        rootWt.second.y,
                        rootWt.second.z,
                        rootWt.second.w,
                        1f,
                        1f,
                        1f,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = true,
                    )
                }

                else -> {
                    applyTransformAndMarkProjectorShadow(
                        d,
                        c.pos.x,
                        c.pos.y,
                        c.pos.z,
                        c.rot.x,
                        c.rot.y,
                        c.rot.z,
                        c.rot.w,
                        abs(o.scale.x),
                        abs(o.scale.y),
                        abs(o.scale.z),
                        isAvatar = false,
                    )
                }
            }
        }
        val (instancedBatches, staticSingletons) =
            StaticInstancingPolicy.partitionBatches(
                candidates = pendingStaticInstances,
                localIdOf = { it.candidate.obj.localId },
            )
        for (item in staticSingletons) {
            val c = item.candidate
            val o = c.obj
            val existing = drawn[o.localId]
            val d = DrawnRetentionPolicy.resolveDrawn(
                existing = existing,
                signatureMatches = existing != null && existing.signature == item.sig,
                created = created,
                maxCreatePerSync = budget.maxCreatePerSync,
                onCapDeferred = { forceSync = true },
                buildReplacement = {
                    buildDrawn(
                        o,
                        item.sig,
                        item.faces,
                        castShadows = item.castShadows,
                        meshAssetId = item.assetStr,
                        meshLod = item.meshLod,
                        geometryKind = item.geomKind,
                    )
                },
                onReplace = { old, replacement ->
                    if (old != null) destroyDrawn(old)
                    drawn[o.localId] = replacement
                    readyAttachmentsVersion++
                    created++
                },
            )
            if (d == null) {
                if (created >= budget.maxCreatePerSync) {
                    keep += o.localId
                }
                continue
            }
            if (d === existing && d.appliedCastShadows != item.castShadows) {
                val inst = rm.getInstance(d.entity)
                if (inst != 0) rm.setCastShadows(inst, item.castShadows)
                d.appliedCastShadows = item.castShadows
            }
            keep += o.localId
            refreshTextures(d, o, distMeters = item.distMeters)
            applyTransformAndMarkProjectorShadow(
                d,
                c.pos.x,
                c.pos.y,
                c.pos.z,
                c.rot.x,
                c.rot.y,
                c.rot.z,
                c.rot.w,
                abs(o.scale.x),
                abs(o.scale.y),
                abs(o.scale.z),
                isAvatar = false,
            )
        }
        staticInstancePool.syncBatches(instancedBatches)
        sharedPool.pumpAsyncStreams(textureFetcherRef)
        val newlyUploaded = gpuTextures.drainPriorityQueueAndCollectUploaded(budget.maxUploadsPerFrame)
        val it = drawn.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keep) {
                destroyDrawn(e.value)
                it.remove()
                readyAttachmentsVersion++
            }
        }
        // Issue #51: hide all-alpha-blend objects whose bounds contain the
        // camera (glass sheet = full-screen tint overlay); restore on exit.
        for (d in drawn.values) {
            val hide = CameraInsideAlphaPolicy.shouldHide(
                shaderPaths = d.appliedShaderPath,
                isAvatarOrAttachment = d.ownerAvatarLocalId != null || d.isSelfAvatar ||
                    d.isBodyAttachment || d.isSelfAttachment,
                eye = eyeForAlpha,
                center = d.worldCenterPos,
                halfExtents = d.worldHalfExtents,
                worldRot = d.worldCenterRot,
            )
            if (hide != d.hiddenByCameraInsideAlpha) {
                d.hiddenByCameraInsideAlpha = hide
                if (hide) d.owner.remove(d.entity) else d.owner.addEntity(d.entity)
            }
        }
        if (newlyUploaded.isNotEmpty()) {
            for ((localId, d) in drawn) {
                val o = session.scene.get(localId) ?: continue
                if (drawnNeedsTextureRefresh(d, newlyUploaded)) {
                    refreshTextures(d, o)
                }
            }
            if (staticInstancePool.hasAnyTexture(newlyUploaded)) {
                forceSync = true
            }
        }
        cpuSkinRequiredIds.retainAll(keep)
        syncAvatarJointOverrides()
        // Re-evaluate progressive BoM classic-slot hiding when drawn attachments or PBR materials
        // changed during sync, avoiding duplicate BoM scans on steady-state sync frames while still
        // hiding replaced classic slots on the exact frame a BoM mesh or material becomes visible.
        val currentMaterialVersion = materialFetcher.completionVersion
        if (readyAttachmentsVersion != readyVersionBeforeSync || currentMaterialVersion != materialVersionBeforeSync) {
            val hiddenChangedAvatars = avatarRenderer.refreshHiddenClassicSlots(
                session.scene,
                drawn.keys,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = currentMaterialVersion,
                baseColorResolver = ::resolveBaseColorNoFetch,
            )
            for (avId in hiddenChangedAvatars) {
                val avDrawn = drawn[avId] ?: continue
                val avObj = session.scene.get(avId) ?: continue
                if (avObj.isAvatar) refreshTextures(avDrawn, avObj)
            }
        }
        // Schedule off-thread predictive mipmap preloading and warm ready preview mipmaps on the UI thread.
        if (budget.predictivePreloadsAllowed) {
            runPredictiveTexturePreload(now)
        }

        val hasPreviewMips = staticInstancePool.hasPreviewMips || drawn.values.any { d ->
            d.appliedPreview.any { it } || d.appliedPbrPreview.any { it }
        }
        hasPendingStreams = pending > 0 ||
            textureFetcherRef.pending > 0 ||
            materialFetcher.pending > 0 ||
            hasPendingLegacyMaterials(legacyMaterialFetcher) ||
            hasPreviewMips
        if (created >= budget.maxCreatePerSync || gpuTextures.uploadsDeferredThisFrame) {
            forceSync = true
        }
        if (now - lastA11yTargetsSyncNs >= A11Y_SYNC_INTERVAL_NS) {
            lastA11yTargetsSyncNs = now
            val nextTargets = selectInteractiveTargets(candidates)
            val changed = interactiveTargetsChanged(nearbyInteractiveTargets, nextTargets)
            nearbyInteractiveTargets = nextTargets
            if (changed) {
                attachedSurface?.invalidateVirtualNodes()
            }
        }
        if (materials.retiredInstanceCount >= RETIRED_RECLAIM_THRESHOLD && now - lastRetiredReclaimNanos >= RETIRED_RECLAIM_INTERVAL_NS) {
            lastRetiredReclaimNanos = now
            reclaimUnusedRetiredMaterials()
        }
        reclaimRetiredGeometry()
        stats = stats.copy(
            objectsInRegion = session.scene.size,
            drawn = drawn.size + staticInstancePool.totalInstanceCount,
            meshesPending = pending,
            meshesFailed = failed,
            sculptsSkipped = skippedSculpts,
            avatars = avatars,
            attachments = attachments,
            texturesPending = textureFetcherRef.pending,
            culled = culled,
            jellyDolls = avatarRenderer.jellyDollCount(),
            gpuSkinned = drawn.values.count { it.isGpuSkinned },
            waterPrims = waterHiddenLocalIds.size,
            predictivePreloadedMips = textureFetcherRef.preloadedMipCount.toInt(),
            predictiveUpgradedMips = gpuTextures.upgradedOnGpuCount,
        )
    }

    private fun drawnNeedsTextureRefresh(d: Drawn, uploaded: Set<UUID>): Boolean = drawnFacesNeedTextureRefresh(
        faceCount = d.faces.size,
        applied = d.applied,
        appliedNormal = d.appliedNormal,
        appliedMr = d.appliedMr,
        appliedEmissive = d.appliedEmissive,
        desiredBase = d.desiredBase,
        desiredNormal = d.desiredNormal,
        desiredMr = d.desiredMr,
        desiredEmissive = d.desiredEmissive,
        appliedHidden = d.appliedHidden,
        appliedPreview = d.appliedPreview,
        appliedPbrPreview = d.appliedPbrPreview,
        uploaded = uploaded,
    )

    private fun schedulePredictiveTexturePreloadAsync(nowNanos: Long) = predictivePreloadCoordinator.scheduleAsync(
        nowNanos = nowNanos,
        allowed = currentBudget.predictivePreloadsAllowed,
        enabled = predictiveTexturePreloadingEnabled,
        pose = lastCameraPose,
        aspect = aspect.toFloat(),
        fovDegrees = fovDegrees,
        drawDistanceMeters = drawDistanceMeters,
        batterySaver = effectiveBatterySaver,
        isResidentFullForColorSpace = { id, cs -> gpuTextures.isResidentFull(id, cs) },
    )

    private fun runPredictiveTexturePreload(nowNanos: Long) {
        val _ = predictivePreloadCoordinator.run(
            nowNanos = nowNanos,
            allowed = currentBudget.predictivePreloadsAllowed,
            enabled = predictiveTexturePreloadingEnabled,
            pose = lastCameraPose,
            aspect = aspect.toFloat(),
            fovDegrees = fovDegrees,
            drawDistanceMeters = drawDistanceMeters,
            batterySaver = effectiveBatterySaver,
            warmReadyPrefetches = { maxItems -> gpuTextures.warmReadyPrefetches(maxItems) },
            isResidentFullForColorSpace = { id, cs -> gpuTextures.isResidentFull(id, cs) },
            isResidentForColorSpace = { id, cs -> gpuTextures.peekResident(id, cs) != null },
            recordPrefetchUsageHint = gpuTextures::recordPrefetchHint,
            warmPreviewMipWithUsageHint = gpuTextures::warmPreviewMip,
        )
    }

    /**
     * Killer Frost water prims (studio-plan water prims, Phase 5 track,
     * steps (c)+(d)): compute the render plan for every marked in-world
     * prim, hand the [WaterPrimRender.Plan.Water] entries to
     * [WaterPrimRenderer] for drawing, and record the hidden set for
     * [refreshTextures]. Runs before the candidate loop in [syncObjects],
     * so the hide is in place when the prims' faces refresh.
     *
     * Mesh/sculpt prims reach the plan through the LlMesh→PrimMesh supply
     * ([cpuFacesForPick]: the fetched asset's faces, triangulated so the
     * per-face surface test works per triangle — one LlMesh submesh face,
     * and a sculpt map's single grid face even more so, spans the whole
     * shape); while the asset is still downloading the prim is planned on
     * a later sync. Attachments never carry a marker ([ViewerSession]
     * ignores them at detection). Child prims resolve their world
     * transform through the linkset chain. Displacers ([WaterPrimRender.Plan.Displacer])
     * are collected into world-space cut geometries and handed to both
     * water renderers — the region water takes the cuts straddling its
     * level ([EnvironmentRenderer.setRegionWaterDisplacers]), each prim
     * water instance takes the ones straddling its own level — while the
     * displacer prim's own faces stay drawn (it is a normal prim, not
     * water) and it stays pickable. Sculpt/mesh displacers resolve through
     * the same supply (their cut is bounds-based, so the triangulated mesh
     * works for them too).
     */
    private fun syncWaterPrims(nowMs: Long) {
        val sample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        val eye = Vec3(camPos[0], camPos[1], camPos[2])
        if (!renderDebugFilter.showWater || renderDebugFilter.isolatedLocalId != null) {
            waterPrimSyncCache.clear()
            waterHiddenLocalIds = emptySet()
            environmentRenderer.setRegionWaterDisplacers(emptyList())
            val pixelAngle = (Math.toRadians(60.0) / viewportHeight.coerceAtLeast(1)).toFloat()
            waterPrimRenderer.sync(emptyList(), emptyList(), sample, camPos, elapsedSeconds, pixelAngle, lighting)
            return
        }
        val result = waterPrimSyncCache.reconcile(
            nowMs = nowMs,
            waterPrims = session.waterPrims.value,
            scene = session.scene,
            structuralVersion = session.scene.structuralVersion,
            meshDecodeVersion = meshes.decodeCompletionVersion,
            sculptDecodeVersion = sculpts.completionVersion,
            eepWater = sample.water,
            eye = eye,
            drawDistanceMeters = effectiveDrawDistanceMeters(),
            frustumCuller = frustumCuller,
            lodFactor = lodFactor,
            deviceTier = deviceTier,
            budgetTier = currentBudget.tier,
            batterySaver = effectiveBatterySaver,
            resolveAssetFaces = ::cpuFacesForPick,
        )
        when (result) {
            SharedWaterPrimSyncCache.ReconcileResult.Throttled -> return

            is SharedWaterPrimSyncCache.ReconcileResult.Updated -> {
                val entries = ArrayList<WaterPrimRenderer.Entry>(result.waterEntries.size)
                for (planned in result.waterEntries) {
                    entries += WaterPrimRenderer.Entry(
                        plan = planned.plan,
                        geometry = planned.geometry,
                        rotation = planned.rotation,
                        walls = planned.walls,
                        underwater = planned.underwater,
                    )
                }
                waterHiddenLocalIds = result.hiddenLocalIds
                environmentRenderer.setRegionWaterDisplacers(result.displacers)
                val pixelAngle = (Math.toRadians(60.0) / viewportHeight.coerceAtLeast(1)).toFloat()
                waterPrimRenderer.sync(entries, result.displacers, sample, camPos, elapsedSeconds, pixelAngle, lighting)
            }
        }
    }

    /**
     * Select a bounded set (<= [MAX_VIRTUAL_SCENE_NODES]) of nearby frustum-visible avatars and
     * interactive/named/scripted root objects from the already-sorted [candidates] list (<= 1 Hz)
     * so 15,000-object scenes never stall TalkBack exploration on the UI thread.
     */
    private fun selectInteractiveTargets(candidates: List<SceneDrawCandidate>): List<VirtualAccessibilityTarget> {
        val prioritized = ArrayList<VirtualAccessibilityTarget>(MAX_VIRTUAL_SCENE_NODES)
        val fallbackPrims = ArrayList<VirtualAccessibilityTarget>(MAX_VIRTUAL_SCENE_NODES)
        val self = ownLocalId

        for (c in candidates) {
            val o = c.obj
            if (o.localId == self) continue
            if (c.ownerAvatar != null || c.attachRoot != null) continue
            if (!o.isAvatar && o.parentId != 0L) continue
            if (c.distSq > MAX_A11Y_SCENE_DISTANCE * MAX_A11Y_SCENE_DISTANCE) break

            val (target, isPrioritized) = SharedSceneDiagnostics.resolveVirtualAccessibilityTarget(
                session = session,
                obj = o,
                worldPos = c.pos,
                worldRot = c.rot,
                distMeters = sqrt(c.distSq),
            )
            if (isPrioritized) {
                prioritized += target
            } else if (fallbackPrims.size < MAX_VIRTUAL_SCENE_NODES) {
                fallbackPrims += target
            }
            if (prioritized.size >= MAX_VIRTUAL_SCENE_NODES) break
        }

        if (prioritized.size < MAX_VIRTUAL_SCENE_NODES && fallbackPrims.isNotEmpty()) {
            for (fb in fallbackPrims) {
                prioritized += fb
                if (prioritized.size >= MAX_VIRTUAL_SCENE_NODES) break
            }
        }
        return prioritized
    }

    private fun interactiveTargetsChanged(
        previous: List<VirtualAccessibilityTarget>,
        next: List<VirtualAccessibilityTarget>,
    ): Boolean {
        if (previous.size != next.size) return true
        for (i in previous.indices) {
            val a = previous[i]
            val b = next[i]
            if (a.obj.localId != b.obj.localId || a.label != b.label || a.roleDescription != b.roleDescription) return true
            if (abs(a.worldPos.x - b.worldPos.x) > 0.05f ||
                abs(a.worldPos.y - b.worldPos.y) > 0.05f ||
                abs(a.worldPos.z - b.worldPos.z) > 0.05f
            ) {
                return true
            }
        }
        return false
    }

    private fun buildVirtualAccessibilityNodes(viewWidth: Int, viewHeight: Int): List<VirtualWorldNode> {
        if (destroyed || viewWidth <= 0 || viewHeight <= 0) return emptyList()
        val isStereo = stereoPreviewEnabled && viewWidth >= 2
        val hudNodes = if (isStereo) emptyList() else hudRenderer.virtualNodes(viewWidth, viewHeight)
        val targets = nearbyInteractiveTargets
        if (targets.isEmpty()) return hudNodes

        val stereoEyes = if (isStereo) {
            lastStereoEyes ?: cameraRig.resolveStereoEyes(
                Vec3(targetX, targetY, targetZ),
                headTrackingPaused = stereoHeadTrackingPaused,
            )
        } else {
            null
        }
        val vpWidth = if (isStereo) (viewWidth / 2).coerceAtLeast(1) else viewWidth
        val pose = stereoEyes?.first ?: lastCameraPose
        val sceneNodes = SharedSceneDiagnostics.buildVirtualAccessibilityNodes(
            session = session,
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = CAMERA_FAR,
            selfLocalId = ownLocalId,
            width = viewWidth,
            height = viewHeight,
            maxNodes = MAX_VIRTUAL_SCENE_NODES,
            viewportOffsetX = 0,
            viewportWidth = vpWidth,
            maxDistanceMeters = MAX_A11Y_SCENE_DISTANCE,
            preselectedTargets = targets,
        )

        if (hudNodes.isEmpty()) return sceneNodes
        val combined = ArrayList<VirtualWorldNode>(hudNodes.size + sceneNodes.size)
        combined.addAll(hudNodes)
        combined.addAll(sceneNodes)
        return combined
    }

    private fun handleVirtualNodeClick(node: VirtualWorldNode, viewWidth: Int, viewHeight: Int): Boolean {
        if (destroyed) return false
        if (node.isHudPrim) {
            return hudRenderer.activateVirtualPrim(node.localId, node.centerXPx, node.centerYPx, viewWidth, viewHeight)
        }
        if (diagnosticPickMode) {
            val sv = attachedSurface ?: return false
            return dispatchViewportTap(sv, node.centerXPx, node.centerYPx)
        }
        val obj = session.scene.get(node.localId) ?: return false
        val wt = session.scene.worldTransform(obj) ?: return false
        val eye = (if (stereoPreviewEnabled) lastStereoEyes?.first else null)?.eye ?: lastCameraPose.eye
        val dx = wt.first.x - eye.x
        val dy = wt.first.y - eye.y
        val dz = wt.first.z - eye.z
        val dist = sqrt(dx * dx + dy * dy + dz * dz)
        val picked = pickAtScreen(node.centerXPx, node.centerYPx, viewWidth, viewHeight)
            ?.takeIf { it.obj.localId == obj.localId }
            ?: WorldPicker.defaultTouchHit(obj, wt.first, dist)
        onWorldPick?.invoke(picked)
        return true
    }

    /** True when [decoded] can run on Filament's hardware GPU skinning path. */
    private fun canUseGpuSkinning(o: SimObject, decoded: LlMesh.Decoded, ownerAvatar: SimObject?): Boolean {
        val boneCount = decoded.skin?.jointNames?.size ?: 0
        val allFacesRigged = decoded.faces.isNotEmpty() && decoded.faces.all { it.isRigged }
        val ownerAppearance = ownerAvatar?.let { session.scene.avatarAppearance(it.fullId) }
        var anyFaceRequiresCpu = false
        for (face in decoded.faces) {
            val app = o.textures?.face(face.faceIndex) ?: WHITE_APPEARANCE
            val pbr = resolvePbr(o, face.faceIndex)
            val legacyMat = resolveLegacyMaterial(app)
            val faceTexId = if (app.hasTexture) app.textureId else null
            val mediaId = o.mediaTextureIds.getOrNull(face.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
            val rawTexId = effectiveBaseColorTexture(pbr, faceTexId, mediaId)
            val resolved = if (ownerAvatar != null) {
                AvatarAppearanceResolver.resolveTexture(rawTexId, ownerAppearance, ownerAvatar.textures)
            } else {
                val invisible = AvatarTextureSlots.isInvisibleTexture(rawTexId)
                ResolvedAvatarTexture(
                    textureId = rawTexId?.takeUnless { invisible },
                    isBom = false,
                    isInvisible = invisible,
                )
            }
            val resident = resolved.textureId?.let { gpuTextures.peekAnyResident(it) }
            val effectiveAlpha = if (pbr != null) {
                (app.color[3] * pbr.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
            } else {
                app.color[3]
            }
            if (WorldRenderOptimization.faceRequiresCpuSkinning(
                    fullbright = app.fullbright,
                    alpha = effectiveAlpha,
                    isInvisible = resolved.isInvisible,
                    isBom = resolved.isBom,
                    textureHasAlpha = resident?.hasAlpha == true,
                    textureFullyTransparent = resident?.isFullyTransparent == true,
                    alphaMode = pbr?.alphaMode,
                    glow = app.glow,
                    hasMaskedSkinnedShader = true,
                    hasUnlitSkinnedShader = true,
                    legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                    legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                    pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
                    hasBlendSkinnedShader = true,
                    allowLitBlend = isLitBlendAllowed(),
                )
            ) {
                anyFaceRequiresCpu = true
                break
            }
        }
        return WorldRenderOptimization.canUseOpaqueGpuSkinning(
            gpuSkinningEnabled = gpuSkinningEnabled,
            materialReady = true,
            cpuSkinRequired = o.localId in cpuSkinRequiredIds,
            boneCount = boneCount,
            allFacesRigged = allFacesRigged,
            anyFaceRequiresCpu = anyFaceRequiresCpu,
        )
    }

    /** Push `alt_inverse_bind_matrix` joint position overrides from drawn rigged meshes into [avatarRenderer]. */
    private fun syncAvatarJointOverrides() {
        val avatarSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        val animeshSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        for (localId in animatedDrawnIds) {
            val d = drawn[localId] ?: continue
            val skin = d.riggedSkin ?: continue
            if (skin.altInverseBind == null) continue
            when {
                d.isAnimesh -> {
                    val animeshRootId = d.animeshRootLocalId ?: localId
                    animeshSkins.getOrPut(animeshRootId) { ArrayList() }.add(skin)
                }

                d.isRiggedAttachment && d.ownerAvatarLocalId != null ->
                    avatarSkins.getOrPut(d.ownerAvatarLocalId) { ArrayList() }.add(skin)
            }
        }
        avatarRenderer.updateJointOverrides(avatarSkins, animeshSkins)
    }

    /**
     * Advance avatar & Animesh skeletal animations, re-skin nearby avatars & rigged mesh
     * attachments in place, and keep all rigid attachment bones synchronized every frame.
     */
    private fun updateAvatarsEveryFrame(dt: Float, now: Long, posesAlreadyUpdated: Boolean = false) {
        val avatars = session.scene.avatars()
        val animesh = session.scene.animeshObjects()
        if (avatars.isEmpty() && animesh.isEmpty() && animatedDrawnIds.isEmpty()) return
        if (!posesAlreadyUpdated) {
            avatarRenderer.updatePoses(
                scene = session.scene,
                dt = dt,
                nowNanos = now,
                ownAvatarId = session.selfId,
                cameraPos = Vec3(camPos[0], camPos[1], camPos[2]),
                readyAttachmentIds = drawn.keys,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = materialFetcher.completionVersion,
                baseColorResolver = ::resolveBaseColorNoFetch,
                triangleLookup = attachmentTriangleLookup,
                meshDecodeVersion = meshes.decodeCompletionVersion,
                frustumCuller = frustumCuller,
                batterySaverEnabled = effectiveBatterySaver,
                governorTier = currentBudget.tier,
                maxSkinDistanceMeters = if (gpuSkinningEnabled) AVATAR_GPU_SKIN_DISTANCE else AVATAR_SKIN_DISTANCE,
            )
        }
        val maxSkinD2 = AVATAR_SKIN_DISTANCE * AVATAR_SKIN_DISTANCE
        val maxGpuSkinD2 = AVATAR_GPU_SKIN_DISTANCE * AVATAR_GPU_SKIN_DISTANCE
        for (localId in animatedDrawnIds) {
            val d = drawn[localId] ?: continue
            if (d.isAnimesh && d.riggedSkin != null) {
                val o = session.scene.get(localId) ?: continue
                val animeshRootId = d.animeshRootLocalId ?: localId
                if (d.ownerAvatarLocalId != null) {
                    val attachRoot = session.scene.attachmentRoot(o) ?: continue
                    val owner = session.scene.get(d.ownerAvatarLocalId)?.takeIf { it.isAvatar } ?: continue
                    val avatarWt = session.scene.interpolatedWorldTransform(owner, now) ?: continue
                    val tr = avatarRenderer.attachmentWorldTransform(
                        owner,
                        avatarWt.first,
                        avatarWt.second,
                        attachRoot,
                        o,
                        session.scene,
                        isRigged = false,
                        isAnimesh = true,
                    ) ?: continue
                    val prevPoseRev = d.appliedPoseRevision
                    reskinRiggedIfWithinDistance(animeshRootId, isAnimesh = true, tr.first, d, maxSkinD2, maxGpuSkinD2)
                    if (d.appliedPoseRevision != prevPoseRev) {
                        markProjectorShadowDirtyIfInFrustum(
                            tr.first.x,
                            tr.first.y,
                            tr.first.z,
                            drawnBoundRadius(d, isAvatarOrAnimesh = true),
                            isAvatar = true,
                        )
                    }
                    applyTransformAndMarkProjectorShadow(
                        d,
                        tr.first.x,
                        tr.first.y,
                        tr.first.z,
                        tr.second.x,
                        tr.second.y,
                        tr.second.z,
                        tr.second.w,
                        tr.third.x,
                        tr.third.y,
                        tr.third.z,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = true,
                    )
                } else {
                    val poseRoot = session.scene.get(animeshRootId) ?: o
                    val wt = session.scene.interpolatedWorldTransform(poseRoot, now) ?: continue
                    val prevPoseRev = d.appliedPoseRevision
                    reskinRiggedIfWithinDistance(animeshRootId, isAnimesh = true, wt.first, d, maxSkinD2, maxGpuSkinD2)
                    if (d.appliedPoseRevision != prevPoseRev) {
                        markProjectorShadowDirtyIfInFrustum(
                            wt.first.x,
                            wt.first.y,
                            wt.first.z,
                            drawnBoundRadius(d, isAvatarOrAnimesh = true),
                            isAvatar = true,
                        )
                    }
                    if (animeshRootId != localId) {
                        applyTransformAndMarkProjectorShadow(
                            d,
                            wt.first.x,
                            wt.first.y,
                            wt.first.z,
                            wt.second.x,
                            wt.second.y,
                            wt.second.z,
                            wt.second.w,
                            1f,
                            1f,
                            1f,
                            isAvatar = true,
                            isAvatarOrAnimeshBounds = true,
                        )
                    }
                }
                continue
            }
            val ownerId = d.ownerAvatarLocalId ?: continue
            val o = session.scene.get(localId) ?: continue
            if (o.isAvatar) {
                val wt = session.scene.interpolatedWorldTransform(o, now) ?: continue
                val dx = wt.first.x - camPos[0]
                val dy = wt.first.y - camPos[1]
                val dz = wt.first.z - camPos[2]
                val prevPoseRev = d.appliedPoseRevision
                if (dx * dx + dy * dy + dz * dz <= maxSkinD2) {
                    avatarRenderer.reskinAvatarBodyIfNeeded(o.localId, d, rm)
                }
                if (d.appliedPoseRevision != prevPoseRev) {
                    markProjectorShadowDirtyIfInFrustum(
                        wt.first.x,
                        wt.first.y,
                        wt.first.z,
                        drawnBoundRadius(d, isAvatarOrAnimesh = true),
                        isAvatar = true,
                    )
                }
                applyTransformAndMarkProjectorShadow(
                    d,
                    wt.first.x,
                    wt.first.y,
                    wt.first.z,
                    wt.second.x,
                    wt.second.y,
                    wt.second.z,
                    wt.second.w,
                    1f,
                    1f,
                    1f,
                    isAvatar = true,
                    isAvatarOrAnimeshBounds = true,
                )
            } else {
                val attachRoot = session.scene.attachmentRoot(o) ?: continue
                val owner = session.scene.get(ownerId)?.takeIf { it.isAvatar } ?: continue
                val avatarWt = session.scene.interpolatedWorldTransform(owner, now) ?: continue
                val prevPoseRev = d.appliedPoseRevision
                if (d.isRiggedAttachment && d.riggedSkin != null) {
                    reskinRiggedIfWithinDistance(owner.localId, isAnimesh = false, avatarWt.first, d, maxSkinD2, maxGpuSkinD2)
                }
                if (d.appliedPoseRevision != prevPoseRev) {
                    markProjectorShadowDirtyIfInFrustum(
                        avatarWt.first.x,
                        avatarWt.first.y,
                        avatarWt.first.z,
                        2.5f,
                        isAvatar = true,
                    )
                }
                val tr = avatarRenderer.attachmentWorldTransform(
                    owner,
                    avatarWt.first,
                    avatarWt.second,
                    attachRoot,
                    o,
                    session.scene,
                    d.isRiggedAttachment,
                ) ?: continue
                applyTransformAndMarkProjectorShadow(
                    d,
                    tr.first.x,
                    tr.first.y,
                    tr.first.z,
                    tr.second.x,
                    tr.second.y,
                    tr.second.z,
                    tr.second.w,
                    tr.third.x,
                    tr.third.y,
                    tr.third.z,
                    isAvatar = true,
                    isAvatarOrAnimeshBounds = false,
                )
            }
        }
    }

    /** Unified setup for rigged mesh attachments and Animesh objects (with static mesh fallback). */
    private fun buildRiggedOrStaticMeshDrawn(
        o: SimObject,
        ownerAvatar: SimObject?,
        animeshRoot: SimObject?,
        sig: Int,
        lod: String,
        dist: Float,
        selfLocalId: Long?,
        castShadows: Boolean,
        isSelfAttachment: Boolean,
        attachmentPointName: String?,
        assetStr: String?,
        geomKind: String,
        onMissingAsset: (UUID) -> Unit,
    ): Drawn? {
        val isAnimesh = animeshRoot != null
        val isBodyAttachment = ownerAvatar != null
        val assetId = o.sculpt!!.assetId
        val prioritize = auroraSettings.progressiveAvatarStreaming &&
            (ownerAvatar?.localId == selfLocalId || dist < AVATAR_SKIN_DISTANCE)
        meshes.request(assetId, preferredLod = lod, highPriority = prioritize)
        val decoded = if (auroraSettings.progressiveAvatarStreaming) {
            meshes.peekNonBlocking(assetId, lod)
        } else {
            meshes.peek(assetId, lod)
        }
        if (decoded == null) {
            onMissingAsset(assetId)
            return null
        }
        val isRigged = decoded.skin != null && decoded.faces.any { it.isRigged }
        if (isRigged) {
            val useGpu = canUseGpuSkinning(o, decoded, if (isAnimesh) null else ownerAvatar)
            val poseOwnerId = if (isAnimesh) animeshRoot.localId else ownerAvatar!!.localId
            val fallbackScaleZ = if (isAnimesh) animeshRoot.scale.z else ownerAvatar!!.scale.z
            val faces = if (useGpu) {
                val maxIdx = (decoded.skin!!.jointNames.size - 1).coerceIn(0, 255)
                val cacheKey = RiggedMeshCacheKey(
                    assetId = assetId,
                    lod = lod,
                    maxBoneIndex = maxIdx,
                    maxBonesLimit = 255,
                )
                riggedMeshCache.getOrPut(cacheKey) {
                    avatarRenderer.buildGpuSkinnedFaces(decoded, assetId, lod)
                }
            } else {
                avatarRenderer.buildRiggedFaces(poseOwnerId, isAnimesh, decoded, fallbackScaleZ)
            } ?: return null
            val boneCount = if (useGpu) decoded.skin!!.jointNames.size else 0
            val built = buildDrawn(
                o, sig, faces,
                ownsFaces = !useGpu,
                isRiggedAttachment = ownerAvatar != null && !isAnimesh,
                isAnimesh = isAnimesh,
                animeshRootLocalId = animeshRoot?.localId,
                ownerAvatarLocalId = ownerAvatar?.localId,
                riggedSkin = decoded.skin,
                cpuSkinningFaces = if (useGpu) null else decoded.faces,
                isGpuSkinned = useGpu,
                boneCount = boneCount,
                castShadows = castShadows,
                isBodyAttachment = isBodyAttachment,
                isSelfAttachment = if (isBodyAttachment) isSelfAttachment else false,
                attachmentPointName = if (isBodyAttachment) attachmentPointName else null,
                meshAssetId = assetStr,
                meshLod = lod,
                geometryKind = geomKind,
            ) ?: return null
            if (useGpu) {
                avatarRenderer.uploadInitialBones(ownerAvatar?.localId, poseOwnerId, isAnimesh = isAnimesh, fallbackScaleZ, built, rm)
            }
            built.appliedPoseRevision = if (isAnimesh) {
                avatarRenderer.animeshPoseRevision(poseOwnerId)
            } else {
                avatarRenderer.stateFor(ownerAvatar!!.localId)?.poseRevision ?: -1L
            }
            return built
        }
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        val faces = uploadCachedMeshFaces(assetId, lod, mask, decoded.faces)
        return buildDrawn(
            o, sig, faces,
            ownerAvatarLocalId = ownerAvatar?.localId,
            castShadows = castShadows,
            isBodyAttachment = isBodyAttachment,
            isSelfAttachment = if (isBodyAttachment) isSelfAttachment else false,
            attachmentPointName = if (isBodyAttachment) attachmentPointName else null,
            meshAssetId = assetStr,
            meshLod = lod,
            geometryKind = geomKind,
        )
    }

    /** Distance-gated per-frame reskin dispatch shared by rigged attachments and Animesh objects. */
    private fun reskinRiggedIfWithinDistance(
        ownerLocalId: Long,
        isAnimesh: Boolean,
        worldPos: Vec3,
        d: Drawn,
        maxSkinD2: Float,
        maxGpuSkinD2: Float,
    ) {
        val skin = d.riggedSkin ?: return
        val dx = worldPos.x - camPos[0]
        val dy = worldPos.y - camPos[1]
        val dz = worldPos.z - camPos[2]
        val limitD2 = if (d.isGpuSkinned) maxGpuSkinD2 else maxSkinD2
        if (dx * dx + dy * dy + dz * dz <= limitD2) {
            avatarRenderer.reskinRiggedIfNeeded(ownerLocalId, isAnimesh, skin, d.cpuSkinningFaces, d, rm)
        }
    }

    /** Tick live `llSetTextureAnim` UV offsets and `PARAMS_FLEXIBLE` spine bends on drawn prims. */
    private fun stepDynamicEffects() {
        hudRenderer.stepTextureAnims(elapsedSeconds, rm)
        if (flexDrawnIds.isEmpty() && texAnimDrawnIds.isEmpty()) return
        if (flexDrawnIds.isNotEmpty()) {
            val effectsBudget = resolveEffectsBudget()
            val _ = FilamentFlexiStepper.step(
                flexDrawnIds = flexDrawnIds,
                drawn = drawn,
                scene = session.scene,
                elapsedSeconds = elapsedSeconds,
                camPos = camPos,
                frustumCuller = frustumCuller,
                frameIndex = flexiFrameCounter++,
                stepDivisor = effectsBudget.flexiStepDivisor,
                scratch = flexiScratch,
                maxDistanceMeters = effectsBudget.maxFlexiDistanceMeters,
                baseFlexMeshOf = { it.baseFlexMesh },
                facesOf = { it.faces },
                worldCenterPosOf = { it.worldCenterPos },
                worldHalfExtentsOf = { it.worldHalfExtents },
                scaleOf = { it.appliedScale },
                updateFaceVertices = { gpuFace, vertexCount, positions, normals, uvs, indices, boundsMinMax ->
                    Geometry.updateVertices(engine, gpuFace, vertexCount, positions, normals, uvs, indices, boundsMinMax)
                },
                onObjectBoundsUpdated = { d, minX, minY, minZ, maxX, maxY, maxZ ->
                    val ri = rm.getInstance(d.entity)
                    if (ri != 0) {
                        rm.setAxisAlignedBoundingBox(ri, buildClampedFlexiAabb(minX, minY, minZ, maxX, maxY, maxZ))
                    }
                },
            )
        }
        for (localId in texAnimDrawnIds) {
            val d = drawn[localId] ?: continue
            val o = session.scene.get(localId) ?: continue
            val anim = o.textureAnim
            if (anim != null && anim.isEnabled) {
                val inst = rm.getInstance(d.entity)
                if (inst != 0) {
                    for (i in d.faces.indices) {
                        val faceIdx = d.faces[i].faceIndex
                        if (!anim.appliesToFace(faceIdx)) continue
                        val baseApp = d.apps.getOrNull(i) ?: WHITE_APPEARANCE
                        val animated = anim.applyTo(baseApp, faceIdx, elapsedSeconds)
                        val mi = rm.getMaterialInstanceAt(inst, i)
                        val _ = runCatching {
                            mi.setParameter("uUvXform", animated.repeatU, animated.repeatV, animated.offsetU, animated.offsetV)
                            mi.setParameter("uRotation", animated.rotation)
                        }
                    }
                }
            }
        }
    }

    private fun ensureBeaconFace(): GpuFace? {
        beaconFace?.let { return it }
        val cyl = PrimVolume.build(PrimParams(profileCurve = 0x00, pathCurve = 16)).faces.firstOrNull() ?: return null
        return Geometry.upload(engine, cyl).also { beaconFace = it }
    }

    private fun categoryBeaconMaterial(category: BeaconCategory): MaterialInstance {
        categoryBeaconMaterials[category]?.let { return it }
        val customMi = materials.createBeaconInstance(category.r, category.g, category.b, category.a)
        val mi = customMi ?: materials.face(
            FaceAppearance(
                textureId = UUID(0L, 0L),
                color = floatArrayOf(category.r, category.g, category.b, 0.48f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0.85f,
                fullbright = true,
            ),
            null,
            blend = true,
            light = lighting,
        )
        categoryBeaconMaterials[category] = mi
        categoryBeaconCustomFilamat[category] = customMi != null
        return mi
    }

    /** Keep the 3D Area Search sky-column beacon and pooled category beacons synced. */
    private fun syncBeacon(now: Long) {
        val b = activeBeacon
        if (b == null) {
            if (beaconAddedToScene && beaconEntity != 0) {
                scene.remove(beaconEntity)
                beaconAddedToScene = false
            }
        } else {
            if (beaconEntity == 0) {
                val face = ensureBeaconFace()
                if (face != null) {
                    val customMi = materials.createBeaconInstance(0.15f, 0.92f, 1.0f, 0.78f)
                    val mi = customMi ?: materials.face(
                        FaceAppearance(
                            textureId = UUID(0L, 0L),
                            color = floatArrayOf(0.15f, 0.92f, 1.0f, 0.42f),
                            repeatU = 1f,
                            repeatV = 1f,
                            glow = 0.85f,
                            fullbright = true,
                        ),
                        null,
                        blend = true,
                        light = lighting,
                    )
                    beaconUsesCustomFilamat = customMi != null
                    val ent = EntityManager.get().create()
                    tm.create(ent)
                    RenderableManager.Builder(1)
                        .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, face.vb, face.ib, 0, face.indexCount)
                        .material(0, mi)
                        .boundingBox(Box(0f, 0f, 0f, 1f, 1f, 40f))
                        .priority(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                        .culling(false)
                        .castShadows(false)
                        .receiveShadows(false)
                        .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
                        .build(engine, ent)
                    beaconEntity = ent
                    beaconMaterial = mi
                }
            }
            if (beaconEntity != 0) {
                if (!beaconAddedToScene) {
                    scene.addEntity(beaconEntity)
                    beaconAddedToScene = true
                }
                if (beaconUsesCustomFilamat) {
                    beaconMaterial?.setParameter("timeSeconds", elapsedSeconds)
                }
                val pulse = 0.22f + 0.06f * sin(elapsedSeconds * 3.5f)
                Geometry.transform(
                    b.position.x, b.position.y, b.position.z + 24f,
                    0f, 0f, 0f, 1f,
                    pulse, pulse, 48f,
                    out = scratchTx,
                )
                tm.setTransform(tm.getInstance(beaconEntity), scratchTx)
            }
        }

        syncCategoryBeacons(renderDebugFilter, now)
    }

    private fun destroyCategoryBeaconResources() {
        for (i in categoryBeaconEntities.indices) {
            val ent = categoryBeaconEntities[i]
            if (categoryBeaconInScene[i]) scene.remove(ent)
            engine.destroyEntity(ent)
            EntityManager.get().destroy(ent)
        }
        categoryBeaconEntities.clear()
        categoryBeaconInScene.clear()
        categoryBeaconAssignedCategory.clear()
        for ((cat, mi) in categoryBeaconMaterials) {
            if (categoryBeaconCustomFilamat[cat] == true) {
                engine.destroyMaterialInstance(mi)
            }
        }
        categoryBeaconMaterials.clear()
        categoryBeaconCustomFilamat.clear()
        categoryBeaconCollector.clear()
    }

    private fun trimCategoryBeaconEntities(maxEntities: Int) {
        val targetSize = maxEntities.coerceAtLeast(0)
        while (categoryBeaconEntities.size > targetSize) {
            val lastIdx = categoryBeaconEntities.lastIndex
            val ent = categoryBeaconEntities.removeAt(lastIdx)
            val inScene = categoryBeaconInScene.removeAt(lastIdx)
            categoryBeaconAssignedCategory.removeAt(lastIdx)
            if (inScene) scene.remove(ent)
            engine.destroyEntity(ent)
            EntityManager.get().destroy(ent)
        }
    }

    private fun syncCategoryBeacons(filter: RenderDebugFilter, now: Long) {
        if (!filter.hasActiveCategoryBeacons) {
            if (categoryBeaconEntities.isNotEmpty() || categoryBeaconMaterials.isNotEmpty()) {
                destroyCategoryBeaconResources()
            } else {
                categoryBeaconCollector.clear()
            }
            return
        }
        val effectsBudget = resolveEffectsBudget()
        val maxBeacons = effectsBudget.maxCategoryBeacons
        trimCategoryBeaconEntities(maxBeacons)
        val effectiveRangeMeters = minOf(filter.beaconRangeMeters, effectiveDrawDistanceMeters()).coerceAtLeast(0f)
        val baseWidth = filter.beaconWidthMeters.coerceIn(
            RenderDebugFilter.MIN_BEACON_WIDTH_METERS,
            RenderDebugFilter.MAX_BEACON_WIDTH_METERS,
        )
        val lookAt = lastCameraPose.center
        val beacons = categoryBeaconCollector.collect(
            scene = session.scene,
            cameraPosX = camPos[0],
            cameraPosY = camPos[1],
            cameraPosZ = camPos[2],
            cameraLookAtX = lookAt.x,
            cameraLookAtY = lookAt.y,
            cameraLookAtZ = lookAt.z,
            enabledCategoryMask = filter.enabledBeaconCategoryMask,
            maxRangeMeters = effectiveRangeMeters,
            maxBeacons = maxBeacons,
            refreshIntervalNs = effectsBudget.categoryBeaconRefreshIntervalNs,
            nowNanos = now,
            frustumCuller = frustumCuller,
            columnHeightMeters = BeaconClassifier.DEFAULT_COLUMN_HEIGHT_METERS,
            columnHalfWidthMeters = baseWidth,
        )
        if (beacons.isEmpty()) {
            for (i in categoryBeaconEntities.indices) {
                if (categoryBeaconInScene[i]) {
                    scene.remove(categoryBeaconEntities[i])
                    categoryBeaconInScene[i] = false
                }
            }
            return
        }
        val face = ensureBeaconFace() ?: return
        val pulseScale = baseWidth * (1f + 0.12f * sin(elapsedSeconds * 3.5f))
        for ((cat, mi) in categoryBeaconMaterials) {
            if (categoryBeaconCustomFilamat[cat] == true) {
                mi.setParameter("timeSeconds", elapsedSeconds)
            }
        }
        for (i in beacons.indices) {
            val cb = beacons[i]
            val mi = categoryBeaconMaterial(cb.category)
            if (i >= categoryBeaconEntities.size) {
                val ent = EntityManager.get().create()
                tm.create(ent)
                RenderableManager.Builder(1)
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, face.vb, face.ib, 0, face.indexCount)
                    .material(0, mi)
                    .boundingBox(face.bounds)
                    .priority(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                    .culling(true)
                    .castShadows(false)
                    .receiveShadows(false)
                    .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
                    .build(engine, ent)
                categoryBeaconEntities.add(ent)
                categoryBeaconInScene.add(false)
                categoryBeaconAssignedCategory.add(cb.category)
            }
            val ent = categoryBeaconEntities[i]
            if (categoryBeaconAssignedCategory[i] != cb.category) {
                val ri = rm.getInstance(ent)
                if (ri != 0) rm.setMaterialInstanceAt(ri, 0, mi)
                categoryBeaconAssignedCategory[i] = cb.category
            }
            if (!categoryBeaconInScene[i]) {
                scene.addEntity(ent)
                categoryBeaconInScene[i] = true
            }
            Geometry.transform(
                cb.position.x,
                cb.position.y,
                cb.position.z + BeaconClassifier.DEFAULT_COLUMN_HEIGHT_METERS * 0.5f,
                0f,
                0f,
                0f,
                1f,
                pulseScale,
                pulseScale,
                BeaconClassifier.DEFAULT_COLUMN_HEIGHT_METERS,
                out = scratchTx,
            )
            tm.setTransform(tm.getInstance(ent), scratchTx)
        }
        for (i in beacons.size until categoryBeaconEntities.size) {
            if (categoryBeaconInScene[i]) {
                scene.remove(categoryBeaconEntities[i])
                categoryBeaconInScene[i] = false
            }
        }
    }

    /**
     * Punctual lights (design §6, E-3 renderer remainder + fade): the nearby
     * lights become Filament point/spot entities, ticked EVERY frame (the
     * fade advances by the frame interval — see the cadence note in
     * [update]). Selection is the deferred-mode `selectNearbyLights` (farClip
     * 256f, cap 256 — the trunk's batching; Filament forward+ clusters all
     * scene lights, so there is no 16-per-pass batching to do), wrapped in
     * the [NearbyLightFader]'s UPDATE/FIND/INSERT/TICK so a light fades in
     * over LIGHT_FADE_TIME instead of popping, and a light that leaves
     * range keeps fading out rather than vanishing. The trunk is a forward
     * renderer, so the fade scales entity intensity per frame (the
     * `setupHWLights` forward-path behaviour) — it does not gate
     * membership the way the viewer's deferred path does. Attached lights
     * are included via their world transform (the viewer renders attached
     * lights when `sRenderAttachedLights`); HUD attachments are now
     * distinguishable (the attach-point decode landed with the HUD work),
     * but their lights still illuminate from the avatar's position here —
     * excluding them is a follow-up, not part of the HUD presentation.
     * Movement/selection are not tracked by the trunk, so `isMoving`/
     * `isSelected` stay false.
     *
     * Per-frame cost is one scene snapshot (a reference copy) plus a
     * world transform per light-bearing object — light-bearing objects are
     * rare, and the entity reconcile only re-issues what moved (spec
     * change) or what faded (intensity change).
     */
    private fun syncLights(dt: Float) {
        val regionHandle = session.region.value?.handle ?: 0L
        if (regionHandle != lastLightRegionHandle) {
            val previousRegion = lastLightRegionHandle
            lastLightRegionHandle = regionHandle
            lightFader.reset()
            if (previousRegion != 0L) {
                evictInactiveCachesOnRegionChange()
            }
        }
        val cam = Vec3(camPos[0], camPos[1], camPos[2])
        val candidates = ArrayList<LightCandidate>()
        // Projector inputs (design §6, E-3 material pass): rotation + scale +
        // image block per light, for the bound-projector resolve below.
        // worldTransform composes position/rotation only — the projector uses
        // the object's own scale, the viewer's setupSpotLight reading.
        val projectorInputs = HashMap<Long, Triple<Quat, Vec3, LightImageParams>>()
        for (o in session.scene.lightObjects()) {
            val light = o.light ?: continue
            val wt = session.scene.worldTransform(o) ?: continue
            candidates += LightCandidate(o.localId, wt.first, light, rotation = wt.second, lightImage = o.lightImage)
            o.lightImage?.let { projectorInputs[o.localId] = Triple(wt.second, o.scale, it) }
        }
        val effectsBudget = resolveEffectsBudget()
        val budgetedCandidates = LocalLightBudgeter.selectTopLights(
            candidates = candidates,
            cameraPos = cam,
            maxLights = effectsBudget.maxFilamentLocalLights,
            maxRangeMeters = effectsBudget.maxLightRangeMeters,
            idOf = { it.localId },
            posOf = { it.position },
            radiusOf = { it.params.radius },
            intensityOf = { it.params.intensity },
        )
        val faded = lightFader.update(budgetedCandidates, cam, effectsBudget.maxLightRangeMeters, deferred = true, frameIntervalSeconds = dt)
        val specs = resolveFilamentLights(
            faded.map {
                NearbyLight(it.localId, it.position, it.params, it.distance, it.rotation, it.lightImage)
            },
        )
        // Projector pass (design §6, E-3 material pass): prefetch each textured
        // spot's projection texture so the material-side `postLighting` term can
        // bind it when resident. `get` returns null while downloading /
        // decoding / failed and retries on the next sync — the same
        // no-back-off policy as the other binds; a resident texture is a
        // HashMap hit that marks it used-this-frame (eviction protection).
        // Residency is remembered here so the bound-projector resolve below
        // (and the width it needs for PROJECTOR_LOD) costs no second fetch.
        val residentProjectorTextures = HashMap<UUID, GpuTexture>()
        if (effectsBudget.allowProjectorPrefetch) {
            for (spec in specs) {
                val tex = spec.projectionTexture ?: continue
                gpuTextures.get(tex, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false)
                    ?.let { residentProjectorTextures[tex] = it }
            }
        }
        // The bound projector is the FIRST textured spot in selection order
        // (closest-first) whose texture is resident. Its Filament entity is
        // suppressed below — the light IS the material term — and it is
        // excluded from the spot shadow slots: no shadow map exists for a
        // suppressed entity, and the next spots still win shadows.
        val projectorCandidates = specs.mapNotNull { spec ->
            val (rotation, scale, image) = projectorInputs[spec.localId] ?: return@mapNotNull null
            if (!spec.isSpot || spec.projectionTexture == null) {
                null
            } else {
                ProjectorCandidate(spec, image, rotation, scale)
            }
        }
        val projector = selectBoundProjector(projectorCandidates) { residentProjectorTextures[it]?.width }
        val projectorTexture = projector?.let { gpuTextures.peekResident(it.texture, TextureColorSpace.SRGB)?.texture }
        // Spot shadow slots (design §6, E-3 spot shadows): the ≤ 2 winning
        // spots by projected pixel area, gated on shadowDetail ≥ 2. The
        // camera forward axis is the lookAt direction (target − camPos).
        val camAt = (Vec3(targetX, targetY, targetZ + 1f) - cam).normalized()
        val effectiveSpotShadowDetail = if (!currentBudget.allowSpotShadows || framePacing.isGpuOverloaded || effectiveBatterySaver) {
            0
        } else {
            shadowDetail
        }
        val shadowWinners = selectSpotShadowLights(specs.filter { it.localId != projector?.localId }, cam, camAt, effectiveSpotShadowDetail)
        val visibilityById = faded.associate { it.localId to it.visibility }
        val keep = HashSet<Long>()
        for (spec in specs) {
            // Suppressed: the bound projector's light is the material-side
            // `postLighting` term, not a Filament entity — keeping the entity
            // would double-count it, and dropping the term would leave the
            // spot dark. Skipping it here also leaves it out of `keep`, so
            // the stale sweep below destroys any entity it had.
            if (spec.localId == projector?.localId) continue
            keep += spec.localId
            val visibility = visibilityById.getValue(spec.localId)
            val castsShadow = spec.localId in shadowWinners
            val existing = lightEntities[spec.localId]
            if (existing == null) {
                lightEntities[spec.localId] = createLightEntity(spec, visibility, castsShadow)
                appliedLightSpecs[spec.localId] = spec
                appliedLightVisibility[spec.localId] = visibility
                appliedLightShadow[spec.localId] = castsShadow
            } else if (appliedLightSpecs[spec.localId] != spec || appliedLightShadow[spec.localId] != castsShadow) {
                val applied = appliedLightSpecs[spec.localId]
                if (applied == null || applied.isSpot != spec.isSpot || appliedLightShadow[spec.localId] != castsShadow) {
                    // No LightManager.setType / setCastShadows: a point↔spot
                    // flip or a shadow-slot flip rebuilds the entity.
                    destroyLightEntity(spec.localId)
                    lightEntities[spec.localId] = createLightEntity(spec, visibility, castsShadow)
                } else {
                    val li = lm.getInstance(existing)
                    if (li != 0) {
                        lm.setPosition(li, spec.position.x, spec.position.y, spec.position.z)
                        lm.setColor(li, spec.colorR, spec.colorG, spec.colorB)
                        lm.setIntensityCandela(li, spec.intensityCandela * visibility)
                        lm.setFalloff(li, spec.falloff)
                        if (spec.isSpot) {
                            val d = spec.direction!!
                            lm.setDirection(li, d.x, d.y, d.z)
                            lm.setSpotLightCone(li, spec.spotInner, spec.spotOuter)
                        }
                    }
                }
                appliedLightSpecs[spec.localId] = spec
                appliedLightVisibility[spec.localId] = visibility
                appliedLightShadow[spec.localId] = castsShadow
            } else if (appliedLightVisibility[spec.localId] != visibility) {
                // Fade tick only: the spec is unchanged, only the visibility moved.
                val li = lm.getInstance(existing)
                if (li != 0) lm.setIntensityCandela(li, spec.intensityCandela * visibility)
                appliedLightVisibility[spec.localId] = visibility
            }
        }
        // Collect first: destroyLightEntity removes from lightEntities, which
        // must not happen while iterating its entries.
        val stale = lightEntities.keys.filter { it !in keep }
        for (localId in stale) destroyLightEntity(localId)
        // Bind (or unbind) the projector into every lit material instance —
        // null when no textured spot is resident, which clears the term.
        val activeProjector = if (projector != null && projectorTexture != null) projector else null
        if (activeProjector != activeBoundProjector) {
            activeBoundProjector = activeProjector
            activeProjectorFrustum = activeProjector?.let { FrustumCuller.fromSpotProjector(it) }
        }
        projectorShadowEnabledThisFrame = ProjectorShadowPass.shouldRenderShadowMap(
            hasBoundProjector = activeProjector != null,
            effectiveSpotShadowDetail = effectiveSpotShadowDetail,
            batterySaverEnabled = effectiveBatterySaver,
            gpuOverloaded = framePacing.isGpuOverloaded,
        )
        materials.reproject(projector, projectorTexture)
        stats = stats.copy(lights = lightEntities.size)
    }

    private fun createLightEntity(spec: FilamentLightSpec, visibility: Float, castsShadow: Boolean): Int {
        val entity = EntityManager.get().create()
        val b = if (spec.isSpot) {
            LightManager.Builder(LightManager.Type.SPOT)
        } else {
            LightManager.Builder(LightManager.Type.POINT)
        }
        b.position(spec.position.x, spec.position.y, spec.position.z)
            .color(spec.colorR, spec.colorG, spec.colorB)
            .intensityCandela(spec.intensityCandela * visibility)
            .falloff(spec.falloff)
            .castShadows(castsShadow)
        if (spec.isSpot) {
            val d = spec.direction!!
            b.direction(d.x, d.y, d.z).spotLightCone(spec.spotInner, spec.spotOuter)
        }
        b.build(engine, entity)
        scene.addEntity(entity)
        return entity
    }

    private fun destroyLightEntity(localId: Long) {
        val entity = lightEntities.remove(localId) ?: return
        appliedLightSpecs.remove(localId)
        appliedLightVisibility.remove(localId)
        appliedLightShadow.remove(localId)
        scene.remove(entity)
        lm.destroy(entity)
        engine.destroyEntity(entity)
        EntityManager.get().destroy(entity)
    }

    internal fun signature(
        o: SimObject,
        meshLod: String? = null,
        ownerKey: Long = 0L,
        attachmentPoint: Int = 0,
        animeshRootLocalId: Long = if (o.isAnimesh) o.localId else 0L,
    ): Int = computeWorldObjectSignature(
        o = o,
        meshLod = meshLod,
        ownerKey = ownerKey,
        attachmentPoint = attachmentPoint,
        gpuSkinningEnabled = gpuSkinningEnabled,
        cpuSkinRequired = o.localId in cpuSkinRequiredIds,
        pbrOverridesHash = session.scene.overridesFor(o.localId)?.hashCode() ?: 0,
        animeshRootLocalId = animeshRootLocalId,
    )

    private fun mirrorIfNeeded(faces: List<MeshFace>, mask: Int): List<MeshFace> = if (mask == 0) faces else faces.map { Geometry.mirrorFace(it, mask) }

    private fun uploadFromSharedOrBuild(
        sharedKey: SharedGeometryKey,
        cpuFacesProvider: () -> List<MeshFace>?,
    ): List<GpuFace>? {
        val entry = sharedPool.getGeometry(sharedKey)
        if (entry != null) {
            val existingPacked = entry.currentFilamentPacked()
            if (existingPacked != null) {
                sharedPool.recordPackedHit()
                val uploaded = existingPacked.map { Geometry.uploadPacked(engine, it) }
                sharedPool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                return uploaded
            }
            val packed = entry.faces.map { Geometry.packStaticFace(it, sharedPool.geometryScratchPool) }
            if (sharedPool.isBackendSwapPinned) {
                sharedPool.attachFilamentPacked(sharedKey, entry.faces, packed)
            }
            val uploaded = packed.map { Geometry.uploadPacked(engine, it) }
            sharedPool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
            return uploaded
        }
        val faces = cpuFacesProvider() ?: return null
        val packed = faces.map { Geometry.packStaticFace(it, sharedPool.geometryScratchPool) }
        if (sharedPool.isBackendSwapPinned) {
            sharedPool.putGeometry(sharedKey, faces, filamentPacked = packed)
        }
        return packed.map { Geometry.uploadPacked(engine, it) }
    }

    private fun uploadCachedMeshFaces(
        assetId: UUID,
        lod: String,
        mask: Int,
        rawFaces: List<MeshFace>,
    ): List<GpuFace> {
        val key = MeshCacheKey(assetId, lod, mask)
        meshCache[key]?.let { return it }
        val uploaded = uploadFromSharedOrBuild(SharedGeometryKey.Mesh(assetId, lod, mask)) {
            mirrorIfNeeded(rawFaces, mask)
        } ?: emptyList()
        meshCache[key] = uploaded
        return uploaded
    }

    /** Geometry for an object, or null if it cannot be drawn (yet). */
    internal fun facesFor(o: SimObject, distance: Float, lodOverride: String? = null): List<GpuFace>? {
        if (o.isAvatar) return avatarRenderer.buildAvatarBodyFaces(o.localId, o.scale.z)
        if (o.pcode != PCode.PRIM) return null
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        val s = o.sculpt
        if (s != null) {
            if (s.kind != SculptKind.MESH) {
                val detailTier = MeshLod.detailFromName(lodOverride) ?: MeshLod.selectDetail(distance, meshRadius(o), lodFactor)
                val gridSize = MeshLod.sculptGridForTier(detailTier)
                val key = "${s.assetId}:${s.type}:$mask:$gridSize"
                sculptCache[key]?.let { return it }
                val sharedKey = SharedGeometryKey.Sculpt(s.assetId, s.type, mask, gridSize)
                val up = uploadFromSharedOrBuild(sharedKey) {
                    if (!sculpts.request(s.assetId)) return@uploadFromSharedOrBuild null
                    val image = sculpts.peek(s.assetId) ?: return@uploadFromSharedOrBuild null
                    listOf(Geometry.mirrorFace(Sculpt.build(image, s.type, maxGrid = gridSize), mask))
                } ?: return null
                sculptCache[key] = up
                return up
            }
            val lod = resolveWorldMeshLod(distance, meshRadius(o), lodFactor, lodOverride)
            val key = MeshCacheKey(s.assetId, lod, mask)
            meshCache[key]?.let { return it }
            val sharedKey = SharedGeometryKey.Mesh(s.assetId, lod, mask)
            val up = uploadFromSharedOrBuild(sharedKey) {
                meshes.request(s.assetId, preferredLod = lod, highPriority = distance < AVATAR_SKIN_DISTANCE)
                val decoded = if (auroraSettings.progressiveAvatarStreaming) {
                    meshes.peekNonBlocking(s.assetId, lod) ?: return@uploadFromSharedOrBuild null
                } else {
                    meshes.peek(s.assetId, lod) ?: return@uploadFromSharedOrBuild null
                }
                mirrorIfNeeded(decoded.faces, mask)
            } ?: return null
            meshCache[key] = up
            return up
        }
        val detailTier = MeshLod.detailFromName(lodOverride) ?: MeshLod.selectDetail(distance, meshRadius(o), lodFactor)
        val detail = MeshLod.primDetailForTier(detailTier)
        val cacheKey = PrimCacheKey(o.params, mask, detail)
        primCache[cacheKey]?.let { return it }
        val sharedKey = SharedGeometryKey.Prim(o.params, mask, detail)
        val up = uploadFromSharedOrBuild(sharedKey) {
            mirrorIfNeeded(PrimVolume.build(o.params, detail = detail).faces, mask)
        } ?: return null
        primCache[cacheKey] = up
        return up
    }

    /**
     * Bounding-sphere radius of an object for LOD selection: half the length of its scale vector.
     * Trunk choice (design §6, session 235) — the viewer's radius is
     * `getVolume()->mLODScaleBias.scaledVec(getScale()).length()` (`llvovolume.cpp:calcLOD`),
     * whose `mLODScaleBias` the trunk does not model; 0.5·|scale| is the bounding sphere of
     * the scaled unit prim. Avatars never reach here (they draw as prims).
     */
    internal fun meshRadius(o: SimObject): Float = SharedWorldPickingSupport.meshRadius(o)

    /** `RenderVolumeLODFactor` (viewer default 1.0, wired from Settings → Graphics). */
    @Volatile override var lodFactor: Float = WorldRenderOptimization.DEFAULT_LOD_FACTOR
        set(value) {
            val clamped = WorldRenderOptimization.clampLodFactor(value)
            if (field != clamped) {
                field = clamped
                forceSync = true
            }
        }

    private fun faceApp(o: SimObject, f: GpuFace): FaceAppearance? = if (o.isAvatar) null else o.textures?.face(f.faceIndex)

    private fun avatarFallbackAppearance(faceIndex: Int): FaceAppearance = when (faceIndex) {
        AvatarBodyMesh.FACE_HEAD -> AVATAR_HEAD_FALLBACK
        AvatarBodyMesh.FACE_UPPER -> AVATAR_UPPER_FALLBACK
        AvatarBodyMesh.FACE_LOWER -> AVATAR_LOWER_FALLBACK
        AvatarBodyMesh.FACE_EYES -> AVATAR_EYES_FALLBACK
        else -> AVATAR_HEAD_FALLBACK
    }

    /**
     * Battery Saver / Low-tier override: fall back to unlit `prim_blend` when fragment overdraw
     * budget is constrained (Battery Saver enabled or adaptive governor in `CONSERVE` tier).
     */
    private fun isLitBlendAllowed(): Boolean = !effectiveBatterySaver && currentBudget.tier != AdaptiveFrameGovernor.BudgetTier.CONSERVE

    private fun isBlendShaderPath(path: String): Boolean = path == "prim_blend" || path == "prim_lit_blend"

    private fun instanceForWithLabel(
        o: SimObject,
        f: GpuFace,
        tex: GpuTexture?,
        pbr: ResolvedPbr? = null,
        normalTex: GpuTexture? = null,
        mrTex: GpuTexture? = null,
        emissiveTex: GpuTexture? = null,
        hud: Boolean = false,
        isBom: Boolean = false,
        legacyMaterial: LegacyMaterial? = null,
    ): Pair<MaterialInstance, String> {
        if (o.isAvatar) {
            val baseApp = if (tex != null) WHITE_APPEARANCE else avatarFallbackAppearance(f.faceIndex)
            val baseNeedsSrgbDecode = tex?.requiresShaderSrgbDecode == true
            return if (tex != null && tex.hasAlpha) {
                materials.faceLitMasked(
                    baseApp,
                    tex.texture,
                    AVATAR_SKIN_PBR,
                    cutoff = 0.5f,
                    baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                ) to "prim_lit_mask"
            } else {
                materials.faceLit(
                    baseApp,
                    tex?.texture,
                    AVATAR_SKIN_PBR,
                    baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                ) to "prim_lit"
            }
        }
        val app = faceApp(o, f) ?: WHITE_APPEARANCE
        if (!hud && o.reflectionProbe?.isMirror == true) {
            return materials.faceMirror(app, o.localId) to "prim_mirror"
        }
        val resolved = pbr ?: resolvePbr(o, f)
        val legacyMat = if (hud) null else (legacyMaterial ?: resolveLegacyMaterial(app))
        val effectiveRawTexId = effectiveBaseColorTexture(
            resolved,
            if (app.hasTexture) app.textureId else null,
            o.mediaTextureIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID },
        )
        val isInvisibleTex = AvatarTextureSlots.isInvisibleTexture(effectiveRawTexId)
        val effectiveAlpha = if (resolved != null) {
            (app.color[3] * resolved.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
        } else {
            app.color[3]
        }
        if (hud && isInvisibleTex) {
            return materials.face(INVISIBLE_APPEARANCE, null, blend = true, lighting, outputLinear = false, hud = true) to "prim_blend"
        }
        val resolvedAlpha = AlphaResolver.resolve(
            hud = hud,
            isInvisibleTexture = isInvisibleTex,
            faceAlpha = effectiveAlpha,
            isBom = isBom,
            textureHasAlpha = tex?.hasAlpha == true,
            textureFullyTransparent = tex?.isFullyTransparent == true,
            pbrAlphaMode = resolved?.alphaMode,
            pbrAlphaCutoff = resolved?.alphaCutoff ?: 0.5f,
            legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
        )
        val allowLitBlend = isLitBlendAllowed()
        val shader = WorldRenderOptimization.selectFilamentFaceShader(
            resolvedAlpha = resolvedAlpha,
            fullbright = app.fullbright,
            glow = app.glow,
            hud = hud,
            allowLitBlend = allowLitBlend,
        )
        // Non-PBR faces convert legacy RenderMaterials into dielectric PBR (metallic = 0),
        // or fall back to matte AVATAR_SKIN_PBR / LEGACY_PRIM_PBR — never glTF sDefault (metallic = 1.0).
        val effectivePbr = resolveEffectiveFacePbr(
            pbr = resolved,
            legacyMaterial = legacyMat,
            isBom = isBom,
            isGpuSkinned = f.isGpuSkinned,
            hud = hud,
        )
        val emissiveMask = resolveDiffuseAlphaEmissiveMask(
            pbr = resolved,
            legacyMaterial = legacyMat,
            hud = hud,
        )
        val legacyNormalUv = normalTex != null && resolveLegacyNormalUv(
            pbr = resolved,
            legacyMaterial = legacyMat,
            hud = hud,
        )
        val isolationKey = materialIsolationKeyForFace(o, f.faceIndex, hud)
        val khr = resolved?.textures?.get(TextureSlot.BASE_COLOR)
            ?.let { resolved.transforms[TextureSlot.BASE_COLOR] }
        val normalKhr = normalTex?.let { effectivePbr.transforms[TextureSlot.NORMAL] }
        val mrKhr = mrTex?.let {
            if (resolved != null) {
                resolved.transforms[TextureSlot.METALLIC_ROUGHNESS]
            } else {
                effectivePbr.legacySpecular?.specTransform
            }
        }
        val emissiveKhr = emissiveTex?.let { resolved?.transforms?.get(TextureSlot.EMISSIVE) }
        val normalMapIsRg8 = normalTex?.pixelFormat == TexturePixelFormat.RG8
        val baseTextureRequiresShaderSrgbDecode = tex?.requiresShaderSrgbDecode == true
        val emissiveTextureRequiresShaderSrgbDecode = emissiveTex?.requiresShaderSrgbDecode == true
        val doubleSided = resolveFaceDoubleSided(hud, effectivePbr.doubleSided)
        return when (shader) {
            WorldRenderOptimization.FilamentFaceShader.HIDDEN ->
                materials.faceLitMasked(INVISIBLE_APPEARANCE, null, cutoff = 1.0f) to "hidden"

            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT ->
                materials.faceLitMasked(
                    app, tex?.texture, effectivePbr, khr,
                    normalTex?.texture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    cutoff = resolvedAlpha.alphaCutoff,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                ) to "prim_lit_mask"

            WorldRenderOptimization.FilamentFaceShader.OPAQUE_LIT ->
                materials.faceLit(
                    app, tex?.texture, effectivePbr, khr,
                    normalTex?.texture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                ) to "prim_lit"

            WorldRenderOptimization.FilamentFaceShader.BLEND_LIT ->
                materials.faceLitBlend(
                    app, tex?.texture, effectivePbr, khr,
                    normalTex?.texture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                ) to "prim_lit_blend"

            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK ->
                materials.face(
                    app,
                    tex?.texture,
                    blend = false,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                    masked = true,
                    cutoff = resolvedAlpha.alphaCutoff,
                ) to "prim_mask"

            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND ->
                materials.face(
                    app,
                    tex?.texture,
                    blend = true,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                ) to "prim_blend"

            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE ->
                materials.face(
                    app,
                    tex?.texture,
                    blend = false,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                ) to "prim"
        }
    }

    private fun resolveLegacyMaterial(app: FaceAppearance?): LegacyMaterial? {
        val id = app?.materialId?.takeUnless { it == FaceAppearance.NULL_ID } ?: return null
        val fetcher = legacyMaterialFetcher ?: return null
        fetcher.request(id)
        return fetcher.peek(id)
    }

    /**
     * The resolved PBR values for one face (design §6, steps 3a–3b): the base material
     * asset for the face's id from the ObjectUpdate ExtraParams PARAMS_RENDER_MATERIAL
     * (0x80) block, resolved against the 0x4175 override from the scene store —
     * override → fetched base asset → sDefault, per the step-2 rule. A null UUID id
     * (or a face past the ids list) means no material: the resolve falls back to
     * sDefault under the override. Visible faces' assets are requested every frame;
     * MaterialFetcher.request is cheap once started. A face with neither id nor
     * override returns null and faceLit applies sDefault itself.
     */
    internal fun isMaterialResolved(id: UUID): Boolean = materialFetcher.peek(id) != null || materialFetcher.failure(id) != null

    private fun resolvePbr(o: SimObject, f: GpuFace): ResolvedPbr? = resolvePbr(o, f.faceIndex)

    private fun resolvePbr(o: SimObject, faceIndex: Int): ResolvedPbr? {
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        if (id == null && override == null) return null
        if (id != null) materialFetcher.request(id)
        return ResolvedPbr.resolve(id?.let { materialFetcher.peek(it) }, override)
    }

    private fun resolvePbrNoFetch(o: SimObject, faceIndex: Int): ResolvedPbr? {
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        if (id == null && override == null) return null
        return ResolvedPbr.resolve(id?.let { materialFetcher.peek(it) }, override)
    }

    private val attachmentTriangleLookup: (SimObject) -> Int = { obj ->
        val sculpt = obj.sculpt
        if (sculpt != null && sculpt.kind == SculptKind.MESH) {
            meshes.peekTriangleCount(sculpt.assetId) ?: AvatarComplexity.defaultTriangleEstimate(obj)
        } else {
            AvatarComplexity.defaultTriangleEstimate(obj)
        }
    }

    private fun resolveBaseColorNoFetch(o: SimObject, faceIndex: Int): UUID? {
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        override?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)?.let { return it }
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID } ?: return null
        return materialFetcher.peek(id)?.textures?.get(TextureSlot.BASE_COLOR)
    }

    private class PendingStaticInstance(
        val candidate: SceneDrawCandidate,
        val distMeters: Float,
        val sig: Int,
        val meshLod: String?,
        val castShadows: Boolean,
        val faces: List<GpuFace>,
        val materialInstances: List<MaterialInstance>,
        val referencedTextures: Set<UUID>,
        val hasPreviewMip: Boolean,
        val localHalfExtents: Vec3,
        val geomKind: String,
        val assetStr: String?,
        val batchKey: StaticInstanceBatchKey,
    )

    private fun resolveStaticGeometryKey(o: SimObject, meshLod: String?): SharedGeometryKey? {
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        val s = o.sculpt
        return if (s != null) {
            if (s.kind == SculptKind.MESH) {
                val lod = meshLod ?: return null
                SharedGeometryKey.Mesh(s.assetId, lod, mask)
            } else {
                SharedGeometryKey.Sculpt(s.assetId, s.type, mask, MeshLod.sculptGridForLodName(meshLod))
            }
        } else {
            SharedGeometryKey.Prim(o.params, mask, MeshLod.primDetailForLodName(meshLod))
        }
    }

    private fun prepareStaticInstanceCandidate(
        candidate: SceneDrawCandidate,
        distMeters: Float,
        sig: Int,
        meshLod: String?,
        castShadows: Boolean,
        faces: List<GpuFace>,
        geomKind: String,
        assetStr: String?,
        cameraEye: Vec3,
    ): PendingStaticInstance? {
        if (faces.isEmpty()) return null
        val o = candidate.obj
        val geometryKey = resolveStaticGeometryKey(o, meshLod) ?: return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (f in faces) {
            val ctr = f.bounds.center
            val h = f.bounds.halfExtent
            minX = minOf(minX, ctr[0] - h[0])
            minY = minOf(minY, ctr[1] - h[1])
            minZ = minOf(minZ, ctr[2] - h[2])
            maxX = maxOf(maxX, ctr[0] + h[0])
            maxY = maxOf(maxY, ctr[1] + h[1])
            maxZ = maxOf(maxZ, ctr[2] + h[2])
        }
        val localHalfExtents = Vec3(
            ((maxX - minX) * 0.5f).coerceAtLeast(0.02f),
            ((maxY - minY) * 0.5f).coerceAtLeast(0.02f),
            ((maxZ - minZ) * 0.5f).coerceAtLeast(0.02f),
        )
        val worldHalfExtents = Vec3(
            maxOf(0.04f, abs(o.scale.x) * localHalfExtents.x),
            maxOf(0.04f, abs(o.scale.y) * localHalfExtents.y),
            maxOf(0.04f, abs(o.scale.z) * localHalfExtents.z),
        )
        val targetDim = J2kHeader.recommendedTargetDimension(
            distanceMeters = distMeters,
            boundingRadiusMeters = worldHalfExtents.length().coerceAtLeast(0.5f),
            maxDimension = textureFetcherRef.maxDimension,
            discardBoost = currentBudget.distantDiscardBoost,
            isAvatarOrAttachment = false,
        )
        val prioTier = if (distMeters <= 36f) PriorityTextureLoadQueue.TIER_WORLD_NEAR else PriorityTextureLoadQueue.TIER_WORLD_DISTANT
        val materialInstances = ArrayList<MaterialInstance>(faces.size)
        val shaderPaths = Array(faces.size) { "uninitialized" }
        val referencedTextures = HashSet<UUID>()
        var hasPreviewMip = false
        var matSig = faces.size
        for ((i, f) in faces.withIndex()) {
            val app = faceApp(o, f)
            val pbr = resolvePbr(o, f)
            val legacyMat = resolveLegacyMaterial(app)
            val faceTexId = if (app?.hasTexture == true) app.textureId else null
            val rawEffectiveId = effectiveBaseColorTexture(pbr, faceTexId, null)
            val invisible = AvatarTextureSlots.isInvisibleTexture(rawEffectiveId)
            val rawFaceAlpha = app?.color?.getOrElse(3) { 1f } ?: 1f
            val faceAlpha = if (pbr != null) {
                (rawFaceAlpha * pbr.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
            } else {
                rawFaceAlpha
            }
            val staticHidden = WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = invisible,
                alpha = faceAlpha,
                isBom = false,
                pbrAlphaMode = pbr?.alphaMode,
                textureFullyTransparent = false,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            )
            val mi: MaterialInstance
            val shaderLabel: String
            if (staticHidden) {
                mi = materials.faceLitMasked(INVISIBLE_APPEARANCE, null, cutoff = 1.0f)
                shaderLabel = "hidden"
            } else {
                val effectiveId = rawEffectiveId?.takeUnless { invisible }
                val normalId = resolveEffectiveNormalTextureId(pbr, legacyMat, null)
                val mrId = resolveEffectiveMrOrSpecTextureId(pbr, legacyMat, null, hud = false)
                val emissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, null)
                val allowLitBlend = isLitBlendAllowed()
                val initialBaseColorSpace = baseColorSpaceForFace(
                    hud = false,
                    fullbright = app?.fullbright == true,
                    glow = app?.glow ?: 0f,
                    allowLitBlend = allowLitBlend,
                    faceAlpha = faceAlpha,
                    isBom = false,
                    textureHasAlpha = false,
                    textureFullyTransparent = false,
                    pbr = pbr,
                    legacyMat = legacyMat,
                )
                var baseColorSpace = initialBaseColorSpace
                var tex = effectiveId?.let { id ->
                    referencedTextures += id
                    val res = gpuTextures.get(
                        id = id,
                        highPriority = false,
                        targetMaxDimension = targetDim,
                        colorSpace = initialBaseColorSpace,
                        allowCompactRgb565 = true,
                    )
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = false,
                            colorSpace = initialBaseColorSpace,
                            allowCompactRgb565 = true,
                        )
                    }
                    res
                }
                if (effectiveId != null && tex != null) {
                    val resolvedBaseColorSpace = baseColorSpaceForFace(
                        hud = false,
                        fullbright = app?.fullbright == true,
                        glow = app?.glow ?: 0f,
                        allowLitBlend = allowLitBlend,
                        faceAlpha = faceAlpha,
                        isBom = false,
                        textureHasAlpha = tex.hasAlpha,
                        textureFullyTransparent = tex.isFullyTransparent,
                        pbr = pbr,
                        legacyMat = legacyMat,
                    )
                    if (resolvedBaseColorSpace != initialBaseColorSpace) {
                        baseColorSpace = resolvedBaseColorSpace
                        tex = gpuTextures.get(
                            id = effectiveId,
                            highPriority = false,
                            targetMaxDimension = targetDim,
                            colorSpace = resolvedBaseColorSpace,
                            allowCompactRgb565 = true,
                        ).also { res ->
                            if (res == null || res.isPreviewMip) {
                                gpuTextures.enqueuePriority(
                                    id = effectiveId,
                                    priorityTier = prioTier,
                                    distanceSq = distMeters * distMeters,
                                    targetMaxDimension = targetDim,
                                    highPriority = false,
                                    colorSpace = resolvedBaseColorSpace,
                                    allowCompactRgb565 = true,
                                )
                            }
                        }
                    }
                }
                val _ = normalId?.let { id ->
                    referencedTextures += id
                    val res = gpuTextures.get(
                        id = id,
                        highPriority = false,
                        targetMaxDimension = targetDim,
                        colorSpace = TextureColorSpace.LINEAR,
                        allowCompactRgb565 = false,
                        usage = TextureUsage.TANGENT_NORMAL,
                    )
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = false,
                            colorSpace = TextureColorSpace.LINEAR,
                            allowCompactRgb565 = false,
                            usage = TextureUsage.TANGENT_NORMAL,
                        )
                    }
                    res
                }
                val _ = mrId?.let { id ->
                    referencedTextures += id
                    val res = gpuTextures.get(
                        id = id,
                        highPriority = false,
                        targetMaxDimension = targetDim,
                        colorSpace = TextureColorSpace.LINEAR,
                        allowCompactRgb565 = false,
                    )
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = false,
                            colorSpace = TextureColorSpace.LINEAR,
                            allowCompactRgb565 = false,
                        )
                    }
                    res
                }
                val _ = emissiveId?.let { id ->
                    referencedTextures += id
                    val res = gpuTextures.get(
                        id = id,
                        highPriority = false,
                        targetMaxDimension = targetDim,
                        colorSpace = TextureColorSpace.SRGB,
                        allowCompactRgb565 = true,
                    )
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = false,
                            colorSpace = TextureColorSpace.SRGB,
                            allowCompactRgb565 = true,
                        )
                    }
                    res
                }
                val liveTex = effectiveId?.let { gpuTextures.peekResident(it, baseColorSpace) }
                val liveNormalTex = normalId?.let { gpuTextures.peekResident(it, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL) }
                val liveMrTex = mrId?.let { gpuTextures.peekResident(it, TextureColorSpace.LINEAR) }
                val liveEmissiveTex = emissiveId?.let { gpuTextures.peekResident(it, TextureColorSpace.SRGB) }
                if (liveTex?.isPreviewMip == true || liveNormalTex?.isPreviewMip == true ||
                    liveMrTex?.isPreviewMip == true || liveEmissiveTex?.isPreviewMip == true
                ) {
                    hasPreviewMip = true
                }
                val resolvedPair = instanceForWithLabel(
                    o = o,
                    f = f,
                    tex = liveTex,
                    pbr = pbr,
                    hud = false,
                    normalTex = liveNormalTex,
                    mrTex = liveMrTex,
                    emissiveTex = liveEmissiveTex,
                    legacyMaterial = legacyMat,
                )
                mi = resolvedPair.first
                shaderLabel = resolvedPair.second
            }
            materialInstances += mi
            shaderPaths[i] = shaderLabel
            val miHandle = safeMaterialNativeObject(mi)
            matSig = matSig * 31 + miHandle.hashCode()
            matSig = matSig * 31 + shaderLabel.hashCode()
        }
        // Keep all-blend objects containing the camera on the per-object buildDrawn path so Issue #51 hiding stays exact.
        if (CameraInsideAlphaPolicy.shouldHide(
                shaderPaths = shaderPaths,
                isAvatarOrAttachment = false,
                eye = cameraEye,
                center = candidate.pos,
                halfExtents = worldHalfExtents,
                worldRot = candidate.rot,
            )
        ) {
            return null
        }
        val hasBlendFace = shaderPaths.any { isBlendShaderPath(it) }
        val allBlendFaces = shaderPaths.isNotEmpty() && shaderPaths.all { isBlendShaderPath(it) }
        val renderPriority = if (hasBlendFace) {
            FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES
        } else {
            FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD
        }
        val batchKey = StaticInstanceBatchKey(
            geometryKey = geometryKey,
            materialSignature = matSig,
            castShadows = castShadows,
            renderPriority = renderPriority,
            nonCasterLayer = allBlendFaces,
        )
        return PendingStaticInstance(
            candidate = candidate,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            faces = faces,
            materialInstances = materialInstances,
            referencedTextures = referencedTextures,
            hasPreviewMip = hasPreviewMip,
            localHalfExtents = localHalfExtents,
            geomKind = geomKind,
            assetStr = assetStr,
            batchKey = batchKey,
        )
    }

    private data class BatchSlotKey(
        val key: StaticInstanceBatchKey,
        val chunkIndex: Int,
    )

    private class StaticInstanceBatch(
        val entity: Int,
        val instanceBuffer: InstanceBuffer,
        val faces: List<GpuFace>,
        val materialInstances: List<MaterialInstance>,
        val memberIds: LongArray,
        val transforms: FloatArray,
        val memberBoundRadii: FloatArray,
        val meshLod: String?,
        val referencedTextures: Set<UUID>,
        var hasPreviewMip: Boolean,
        val localHalfExtents: Vec3,
        var boundsDirty: Boolean = false,
    )

    private inner class StaticInstancePool {
        private val batches = HashMap<BatchSlotKey, StaticInstanceBatch>()
        private val memberToBatch = HashMap<Long, StaticInstanceBatch>()
        private val memberToIndex = HashMap<Long, Int>()
        private val memberMeshLod = HashMap<Long, String>()
        private val activeKeys = HashSet<BatchSlotKey>()
        private val chunkCounters = HashMap<StaticInstanceBatchKey, Int>()
        private var scratchTransforms = FloatArray(StaticInstancingPolicy.MAX_INSTANCES_PER_BATCH * 16)
        private val scratchUnionBounds = FloatArray(6)

        var totalInstanceCount: Int = 0
            private set

        var hasPreviewMips: Boolean = false
            private set

        fun meshLodFor(localId: Long): String? = memberMeshLod[localId]

        fun syncBatches(groups: List<Pair<StaticInstanceBatchKey, List<PendingStaticInstance>>>) {
            activeKeys.clear()
            chunkCounters.clear()
            memberToBatch.clear()
            memberToIndex.clear()
            memberMeshLod.clear()
            var instanceCount = 0
            var anyPreview = false

            for ((key, items) in groups) {
                val count = items.size
                if (count < StaticInstancingPolicy.MIN_INSTANCES_PER_BATCH) continue
                val chunkIdx = chunkCounters[key] ?: 0
                chunkCounters[key] = chunkIdx + 1
                val slotKey = BatchSlotKey(key, chunkIdx)
                activeKeys += slotKey

                val first = items[0]
                val localHalf = first.localHalfExtents
                val existing = batches[slotKey]
                val batch = if (existing != null &&
                    StaticInstancingPolicy.canReuseBatch(
                        existingMemberIds = existing.memberIds,
                        existingFaces = existing.faces,
                        existingMaterials = existing.materialInstances,
                        candidateItems = items,
                        candidateFaces = first.faces,
                        candidateMaterials = first.materialInstances,
                        localIdOf = { it.candidate.obj.localId },
                    )
                ) {
                    val neededFloats = count * 16
                    if (scratchTransforms.size < neededFloats) {
                        scratchTransforms = FloatArray(neededFloats)
                    }
                    var batchHasPreview = false
                    var batchIntersectsProjector = false
                    val projFrustum = if (!projectorShadowSceneMotionDirty) activeProjectorFrustum else null

                    for (idx in 0 until count) {
                        val item = items[idx]
                        val c = item.candidate
                        val o = c.obj
                        val sx = abs(o.scale.x)
                        val sy = abs(o.scale.y)
                        val sz = abs(o.scale.z)
                        Geometry.transform(c.pos.x, c.pos.y, c.pos.z, c.rot.x, c.rot.y, c.rot.z, c.rot.w, sx, sy, sz, out = scratchTx)
                        val base = idx * 16
                        val newR = StaticInstancingPolicy.computeBoundRadius(sx, sy, sz, localHalf)
                        if (projFrustum != null && !batchIntersectsProjector) {
                            var memberChanged = false
                            for (k in 0 until 16) {
                                if (existing.transforms[base + k] != scratchTx[k]) {
                                    memberChanged = true
                                    break
                                }
                            }
                            if (memberChanged) {
                                val prevR = existing.memberBoundRadii[idx]
                                if (projFrustum.intersectsSphere(
                                        existing.transforms[base + 12],
                                        existing.transforms[base + 13],
                                        existing.transforms[base + 14],
                                        prevR,
                                    ) ||
                                    projFrustum.intersectsSphere(c.pos.x, c.pos.y, c.pos.z, newR)
                                ) {
                                    batchIntersectsProjector = true
                                }
                            }
                        }
                        System.arraycopy(scratchTx, 0, scratchTransforms, base, 16)
                        existing.memberBoundRadii[idx] = newR
                        if (item.hasPreviewMip) batchHasPreview = true
                    }
                    val transformsChanged = StaticInstancingPolicy.transformsDiffer(existing.transforms, scratchTransforms, neededFloats)
                    if (transformsChanged) {
                        System.arraycopy(scratchTransforms, 0, existing.transforms, 0, neededFloats)
                        existing.instanceBuffer.setLocalTransforms(existing.transforms, 0, count)
                        existing.boundsDirty = true
                        if (batchIntersectsProjector) {
                            projectorShadowSceneMotionDirty = true
                        }
                    }
                    if (transformsChanged || existing.boundsDirty) {
                        val ri = rm.getInstance(existing.entity)
                        if (ri != 0) {
                            val bounds = StaticInstancingPolicy.computeUnionBounds(
                                existing.transforms,
                                existing.memberBoundRadii,
                                count,
                                scratchUnionBounds,
                            )
                            val unionBox = Box(
                                bounds[0],
                                bounds[1],
                                bounds[2],
                                bounds[3],
                                bounds[4],
                                bounds[5],
                            )
                            rm.setAxisAlignedBoundingBox(ri, unionBox)
                            existing.boundsDirty = false
                        }
                    }
                    existing.hasPreviewMip = batchHasPreview
                    if (batchHasPreview) anyPreview = true
                    existing
                } else {
                    if (existing != null) destroyBatch(existing)
                    val memberIds = LongArray(count)
                    val transforms = FloatArray(count * 16)
                    val memberBoundRadii = FloatArray(count)
                    var batchHasPreview = false
                    val batchTextures = HashSet<UUID>()

                    for (idx in 0 until count) {
                        val item = items[idx]
                        val c = item.candidate
                        val o = c.obj
                        memberIds[idx] = o.localId
                        val sx = abs(o.scale.x)
                        val sy = abs(o.scale.y)
                        val sz = abs(o.scale.z)
                        Geometry.transform(c.pos.x, c.pos.y, c.pos.z, c.rot.x, c.rot.y, c.rot.z, c.rot.w, sx, sy, sz, out = scratchTx)
                        System.arraycopy(scratchTx, 0, transforms, idx * 16, 16)
                        memberBoundRadii[idx] = StaticInstancingPolicy.computeBoundRadius(sx, sy, sz, localHalf)
                        if (item.hasPreviewMip) batchHasPreview = true
                        batchTextures.addAll(item.referencedTextures)
                    }
                    val bounds = StaticInstancingPolicy.computeUnionBounds(
                        transforms,
                        memberBoundRadii,
                        count,
                        scratchUnionBounds,
                    )
                    val unionBox = Box(
                        bounds[0],
                        bounds[1],
                        bounds[2],
                        bounds[3],
                        bounds[4],
                        bounds[5],
                    )
                    if (batchHasPreview) anyPreview = true
                    buildBatch(
                        key = key,
                        faces = first.faces,
                        materialInstances = first.materialInstances,
                        memberIds = memberIds,
                        transforms = transforms,
                        memberBoundRadii = memberBoundRadii,
                        unionBox = unionBox,
                        meshLod = first.meshLod,
                        referencedTextures = batchTextures,
                        hasPreviewMip = batchHasPreview,
                        localHalfExtents = localHalf,
                    ).also { batches[slotKey] = it }
                }

                for (idx in 0 until count) {
                    val id = batch.memberIds[idx]
                    memberToBatch[id] = batch
                    memberToIndex[id] = idx
                    batch.meshLod?.let { memberMeshLod[id] = it }
                }
                instanceCount += count
            }

            val it = batches.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key !in activeKeys) {
                    destroyBatch(e.value)
                    it.remove()
                }
            }
            totalInstanceCount = instanceCount
            hasPreviewMips = anyPreview
        }

        fun updateMemberTransform(localId: Long, o: SimObject, pos: Vec3, rot: Quat): Boolean {
            val batch = memberToBatch[localId] ?: return false
            val idx = memberToIndex[localId] ?: return false
            val sx = abs(o.scale.x)
            val sy = abs(o.scale.y)
            val sz = abs(o.scale.z)
            Geometry.transform(pos.x, pos.y, pos.z, rot.x, rot.y, rot.z, rot.w, sx, sy, sz, out = scratchTx)
            val base = idx * 16
            var changed = false
            for (k in 0 until 16) {
                if (batch.transforms[base + k] != scratchTx[k]) {
                    changed = true
                    break
                }
            }
            if (!changed) return false
            val prevX = batch.transforms[base + 12]
            val prevY = batch.transforms[base + 13]
            val prevZ = batch.transforms[base + 14]
            val prevR = batch.memberBoundRadii[idx]
            val newR = StaticInstancingPolicy.computeBoundRadius(sx, sy, sz, batch.localHalfExtents)
            val projFrustum = activeProjectorFrustum
            if (projFrustum != null &&
                (
                    projFrustum.intersectsSphere(prevX, prevY, prevZ, prevR) ||
                        projFrustum.intersectsSphere(pos.x, pos.y, pos.z, newR)
                    )
            ) {
                projectorShadowSceneMotionDirty = true
            }
            System.arraycopy(scratchTx, 0, batch.transforms, base, 16)
            batch.memberBoundRadii[idx] = newR
            batch.instanceBuffer.setLocalTransforms(batch.transforms, 0, batch.memberIds.size)
            batch.boundsDirty = true
            val ri = rm.getInstance(batch.entity)
            if (ri != 0) {
                val bounds = StaticInstancingPolicy.computeUnionBounds(
                    batch.transforms,
                    batch.memberBoundRadii,
                    batch.memberIds.size,
                    scratchUnionBounds,
                )
                val unionBox = Box(
                    bounds[0],
                    bounds[1],
                    bounds[2],
                    bounds[3],
                    bounds[4],
                    bounds[5],
                )
                rm.setAxisAlignedBoundingBox(ri, unionBox)
                batch.boundsDirty = false
            }
            return true
        }

        fun hasTexture(textureId: UUID): Boolean = batches.values.any { textureId in it.referencedTextures }

        fun hasAnyTexture(uploaded: Set<UUID>): Boolean {
            if (uploaded.isEmpty()) return false
            for (batch in batches.values) {
                if (StaticInstancingPolicy.hasAnyReferencedTexture(batch.referencedTextures, uploaded)) {
                    return true
                }
            }
            return false
        }

        fun collectActiveFaces(out: MutableSet<GpuFace>) {
            for (batch in batches.values) {
                out.addAll(batch.faces)
            }
        }

        fun collectActiveTextures(out: MutableSet<UUID>) {
            for (batch in batches.values) {
                out.addAll(batch.referencedTextures)
            }
        }

        fun collectActiveMaterialInstances(out: MutableSet<Long>, renderableManager: RenderableManager) {
            for (batch in batches.values) {
                val ri = renderableManager.getInstance(batch.entity)
                if (ri == 0) continue
                val primCount = renderableManager.getPrimitiveCount(ri)
                for (i in 0 until primCount) {
                    val handle = safeMaterialNativeObject(renderableManager.getMaterialInstanceAt(ri, i))
                    if (handle != 0L) out.add(handle)
                }
            }
        }

        fun destroyAll() {
            for (batch in batches.values) {
                destroyBatch(batch)
            }
            batches.clear()
            memberToBatch.clear()
            memberToIndex.clear()
            memberMeshLod.clear()
            totalInstanceCount = 0
            hasPreviewMips = false
        }

        private fun buildBatch(
            key: StaticInstanceBatchKey,
            faces: List<GpuFace>,
            materialInstances: List<MaterialInstance>,
            memberIds: LongArray,
            transforms: FloatArray,
            memberBoundRadii: FloatArray,
            unionBox: Box,
            meshLod: String?,
            referencedTextures: Set<UUID>,
            hasPreviewMip: Boolean,
            localHalfExtents: Vec3,
        ): StaticInstanceBatch {
            val count = memberIds.size
            val instanceBuffer = InstanceBuffer.Builder(count)
                .localTransforms(transforms)
                .build(engine)
            val entity = EntityManager.get().create()
            tm.create(entity)
            val b = RenderableManager.Builder(faces.size)
            for ((i, f) in faces.withIndex()) {
                b.geometry(i, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, 0, f.indexCount)
                b.material(i, materialInstances[i])
            }
            b.instances(count, instanceBuffer)
                .boundingBox(unionBox)
                .priority(key.renderPriority)
                .culling(true)
                .castShadows(key.castShadows)
                .receiveShadows(true)
            if (key.nonCasterLayer) {
                b.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            }
            b.build(engine, entity)
            scene.addEntity(entity)
            return StaticInstanceBatch(
                entity = entity,
                instanceBuffer = instanceBuffer,
                faces = faces,
                materialInstances = materialInstances,
                memberIds = memberIds,
                transforms = transforms,
                memberBoundRadii = memberBoundRadii,
                meshLod = meshLod,
                referencedTextures = referencedTextures,
                hasPreviewMip = hasPreviewMip,
                localHalfExtents = localHalfExtents,
            )
        }

        private fun destroyBatch(batch: StaticInstanceBatch) {
            for (id in batch.referencedTextures) {
                gpuTextures.touch(id)
            }
            scene.remove(batch.entity)
            engine.destroyEntity(batch.entity)
            EntityManager.get().destroy(batch.entity)
            engine.destroyInstanceBuffer(batch.instanceBuffer)
        }
    }

    internal fun buildDrawn(
        o: SimObject,
        sig: Int,
        faces: List<GpuFace>,
        target: Scene = scene,
        hud: Boolean = false,
        ownsFaces: Boolean = false,
        isRiggedAttachment: Boolean = false,
        isAnimesh: Boolean = false,
        animeshRootLocalId: Long? = null,
        ownerAvatarLocalId: Long? = null,
        riggedSkin: LlMesh.MeshSkin? = null,
        cpuSkinningFaces: List<MeshFace>? = null,
        baseFlexMesh: List<MeshFace>? = null,
        isGpuSkinned: Boolean = false,
        boneCount: Int = 0,
        castShadows: Boolean = !hud,
        isSelfAvatar: Boolean = false,
        isBodyAttachment: Boolean = false,
        isSelfAttachment: Boolean = false,
        attachmentPointName: String? = null,
        meshAssetId: String? = null,
        meshLod: String? = null,
        geometryKind: String = "Prim",
    ): Drawn? {
        if (faces.isEmpty()) return null
        val entity = EntityManager.get().create()
        tm.create(entity) // object transforms are set per frame
        val b = RenderableManager.Builder(faces.size)
        if (isGpuSkinned && boneCount > 0) {
            b.skinning(boneCount)
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        val apps = ArrayList<FaceAppearance?>(faces.size)
        val initialShaderPaths = Array(faces.size) { "uninitialized" }
        val initialPbrAlpha = arrayOfNulls<String>(faces.size)
        val initialInvisibleTex = BooleanArray(faces.size)
        val initialFaceAlpha = FloatArray(faces.size) { 1f }
        for ((i, f) in faces.withIndex()) {
            val app = faceApp(o, f)
            apps += app
            val pbr = if (o.isAvatar) null else resolvePbr(o, f)
            val (mi, shaderLabel) = instanceForWithLabel(o, f, null, pbr, hud = hud)
            b.geometry(i, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, 0, f.indexCount)
            b.material(i, mi)
            initialShaderPaths[i] = shaderLabel
            initialPbrAlpha[i] = pbr?.alphaMode?.name
            initialFaceAlpha[i] = app?.color?.getOrElse(3) { 1f } ?: 1f
            val mediaId = o.mediaTextureIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
            val rawTexId = effectiveBaseColorTexture(pbr, if (app?.hasTexture == true) app.textureId else null, mediaId)
            initialInvisibleTex[i] = AvatarTextureSlots.isInvisibleTexture(rawTexId)
            val bx = f.bounds
            val ctr = bx.center
            val h = bx.halfExtent
            minX = minOf(minX, ctr[0] - h[0])
            minY = minOf(minY, ctr[1] - h[1])
            minZ = minOf(minZ, ctr[2] - h[2])
            maxX = maxOf(maxX, ctr[0] + h[0])
            maxY = maxOf(maxY, ctr[1] + h[1])
            maxZ = maxOf(maxZ, ctr[2] + h[2])
        }
        // Capture true unexpanded local half-extents before expanding Filament's GPU-skinned culling box.
        val rawLocalHalfExtents = Vec3(
            ((maxX - minX) * 0.5f).coerceAtLeast(0.02f),
            ((maxY - minY) * 0.5f).coerceAtLeast(0.02f),
            ((maxZ - minZ) * 0.5f).coerceAtLeast(0.02f),
        )
        if (isGpuSkinned && (isRiggedAttachment || isAnimesh || o.isAvatar)) {
            // GPU-skinned vertices are stored in bind-pose space before bindShape + skeletal pose
            // transforms (pelvis height, seated offsets, gestures). Expand local bounds to cover
            // the posed avatar envelope so Filament never frustum-culls rigged parts mid-motion.
            minX = minOf(minX, -2.2f)
            minY = minOf(minY, -2.2f)
            minZ = minOf(minZ, -2.5f)
            maxX = maxOf(maxX, 2.2f)
            maxY = maxOf(maxY, 2.2f)
            maxZ = maxOf(maxZ, 2.5f)
        }
        b.boundingBox(Box((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2, (maxX - minX) / 2, (maxY - minY) / 2, (maxZ - minZ) / 2))
        // Spot/sun shadows: HUD prims never cast/receive; distant/tiny/alpha prims skip shadow casting.
        val effectiveCastShadows = !hud && castShadows
        val hasBlendFace = !hud && initialShaderPaths.any { isBlendShaderPath(it) }
        val allBlendFaces = !hud && initialShaderPaths.isNotEmpty() && initialShaderPaths.all { isBlendShaderPath(it) }
        val renderPriority = if (hasBlendFace) {
            FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES
        } else {
            FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD
        }
        b.priority(renderPriority).culling(true).castShadows(effectiveCastShadows).receiveShadows(!hud)
        if (!hud && o.reflectionProbe?.isMirror == true) {
            b.layerMask(WaterRenderLayers.MIRROR_LAYER_SELECT, WaterRenderLayers.MIRROR_LAYER_VALUES)
        } else if (allBlendFaces) {
            b.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
        }
        b.build(engine, entity)
        target.addEntity(entity)
        return Drawn(
            entity = entity,
            signature = sig,
            faces = faces,
            apps = apps,
            owner = target,
            ownsFaces = ownsFaces,
            isRiggedAttachment = isRiggedAttachment,
            isAnimesh = isAnimesh,
            animeshRootLocalId = animeshRootLocalId,
            ownerAvatarLocalId = ownerAvatarLocalId,
            riggedSkin = riggedSkin,
            cpuSkinningFaces = cpuSkinningFaces,
            baseFlexMesh = baseFlexMesh,
            isGpuSkinned = isGpuSkinned,
            boneCount = boneCount,
            appliedCastShadows = effectiveCastShadows,
            isSelfAvatar = isSelfAvatar,
            isBodyAttachment = isBodyAttachment,
            isSelfAttachment = isSelfAttachment,
            attachmentPointName = attachmentPointName,
            meshAssetId = meshAssetId,
            meshLod = meshLod,
            geometryKind = geometryKind,
            localHalfExtents = rawLocalHalfExtents,
            isolatedMaterialKey = if (o.textureAnim?.isEnabled == true) o.localId else 0L,
            mirrorLocalId = if (!hud && o.reflectionProbe?.isMirror == true) o.localId else 0L,
        ).also { d ->
            val initialLitBlendAllowed = isLitBlendAllowed()
            for (i in faces.indices) {
                d.appliedShaderPath[i] = initialShaderPaths[i]
                d.appliedPbrAlpha[i] = initialPbrAlpha[i]
                d.appliedInvisibleTex[i] = initialInvisibleTex[i]
                d.appliedFaceAlpha[i] = initialFaceAlpha[i]
                d.appliedLitBlendAllowed[i] = initialLitBlendAllowed
            }
        }
    }

    internal fun refreshTextures(d: Drawn, o: SimObject, hud: Boolean = false, distMeters: Float = 0f) {
        val inst = rm.getInstance(d.entity)
        if (o.isAvatar) {
            refreshAvatarTextures(d, o, inst, distMeters)
            return
        }
        if (o.localId in waterHiddenLocalIds) {
            // Killer Frost water prim (studio-plan water prims, Phase 5
            // track): the prim's own faces are hidden — the water surface
            // is drawn by WaterPrimRenderer — while the entity stays in the
            // scene graph, so picking still hits the prim (touch/edit/
            // right-click keep working). Un-hiding re-applies through the
            // normal path below: appliedHidden flips back and pbrFp was
            // reset to the never-applied sentinel.
            for (i in d.faces.indices) {
                if (!d.appliedHidden[i]) {
                    rm.setMaterialInstanceAt(inst, i, materials.faceLitMasked(INVISIBLE_APPEARANCE, null, cutoff = 1.0f))
                    touchIfUnbound(d.applied[i], null)
                    d.applied[i] = null
                    d.appliedHidden[i] = true
                    d.appliedIsBom[i] = false
                    touchIfUnbound(d.appliedNormal[i], null)
                    d.appliedNormal[i] = null
                    touchIfUnbound(d.appliedMr[i], null)
                    d.appliedMr[i] = null
                    touchIfUnbound(d.appliedEmissive[i], null)
                    d.appliedEmissive[i] = null
                    d.pbrFp[i] = Int.MIN_VALUE
                    d.appliedShaderPath[i] = "hidden_water_prim"
                    d.appliedPbrAlpha[i] = null
                    d.appliedInvisibleTex[i] = false
                    d.appliedFaceAlpha[i] = 0f
                }
            }
            return
        }
        val ownerAvatar = if (!hud && d.ownerAvatarLocalId != null) session.scene.get(d.ownerAvatarLocalId) else null
        val ownerAppearance = ownerAvatar?.let { session.scene.avatarAppearance(it.fullId) }
        for ((i, app) in d.apps.withIndex()) {
            val f = d.faces[i]
            val pbr = resolvePbr(o, f)
            val legacyMat = if (hud) null else resolveLegacyMaterial(app)
            val faceTexId = if (app?.hasTexture == true) app.textureId else null
            val mediaId = o.mediaTextureIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
            val rawEffectiveId = effectiveBaseColorTexture(pbr, faceTexId, mediaId)
            val rawNormalId = resolveEffectiveNormalTextureId(pbr, legacyMat, mediaId)
            val rawMrId = resolveEffectiveMrOrSpecTextureId(pbr, legacyMat, mediaId, hud = hud)
            val rawEmissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, mediaId)

            val resolvedBase = if (ownerAvatar != null) {
                AvatarAppearanceResolver.resolveTexture(rawEffectiveId, ownerAppearance, ownerAvatar.textures)
            } else {
                val invisible = AvatarTextureSlots.isInvisibleTexture(rawEffectiveId)
                ResolvedAvatarTexture(
                    textureId = rawEffectiveId?.takeUnless { invisible },
                    isBom = false,
                    isInvisible = invisible,
                )
            }
            val isBom = resolvedBase.isBom
            val rawFaceAlpha = app?.color?.getOrElse(3) { 1f } ?: 1f
            val faceAlpha = if (pbr != null) {
                (rawFaceAlpha * pbr.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
            } else {
                rawFaceAlpha
            }
            val staticHidden = WorldRenderOptimization.shouldHideTransparentFace(
                hud = hud,
                isInvisibleTexture = resolvedBase.isInvisible,
                alpha = faceAlpha,
                isBom = isBom,
                pbrAlphaMode = pbr?.alphaMode,
                textureFullyTransparent = false,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            )
            val hudInvisible = hud && resolvedBase.isInvisible
            val highlightTransparent = renderDebugFilter.highlightTransparent && !hud
            val effectiveId = if (staticHidden || hudInvisible) null else resolvedBase.textureId
            val normalId = if (ownerAvatar != null) AvatarAppearanceResolver.resolveTexture(rawNormalId, ownerAppearance, ownerAvatar.textures).textureId else rawNormalId
            val mrId = if (ownerAvatar != null) AvatarAppearanceResolver.resolveTexture(rawMrId, ownerAppearance, ownerAvatar.textures).textureId else rawMrId
            val emissiveId = if (ownerAvatar != null) AvatarAppearanceResolver.resolveTexture(rawEmissiveId, ownerAppearance, ownerAvatar.textures).textureId else rawEmissiveId
            val fp = (pbr?.fingerprint() ?: 0) * 31 + (legacyMat?.fingerprint() ?: 0)

            val wantStaticHighlight = highlightTransparent && staticHidden
            if (d.applied[i] == effectiveId && d.appliedHidden[i] == ((staticHidden || hudInvisible) && !wantStaticHighlight) &&
                d.appliedHighlightTransparent[i] == wantStaticHighlight && d.appliedIsBom[i] == isBom &&
                d.appliedNormal[i] == normalId && d.appliedMr[i] == mrId &&
                d.appliedEmissive[i] == emissiveId && d.pbrFp[i] == fp &&
                !d.appliedPreview[i] && !d.appliedPbrPreview[i]
            ) {
                d.desiredBase[i] = null
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredEmissive[i] = null
                continue
            }

            if (staticHidden || hudInvisible) {
                val hiddenMi = when {
                    wantStaticHighlight -> materials.face(
                        HIGHLIGHT_TRANSPARENT_APPEARANCE,
                        null,
                        blend = true,
                        lighting,
                        doubleSided = true,
                        outputLinear = true,
                        hud = false,
                    )

                    hud -> materials.face(INVISIBLE_APPEARANCE, null, blend = true, lighting, outputLinear = false, hud = true)

                    else -> materials.faceLitMasked(INVISIBLE_APPEARANCE, null, cutoff = 1.0f)
                }
                rm.setMaterialInstanceAt(inst, i, hiddenMi)
                touchIfUnbound(d.applied[i], null)
                d.applied[i] = null
                d.desiredBase[i] = null
                d.appliedHidden[i] = !wantStaticHighlight
                d.appliedHighlightTransparent[i] = wantStaticHighlight
                d.appliedIsBom[i] = isBom
                touchIfUnbound(d.appliedNormal[i], normalId)
                d.appliedNormal[i] = normalId
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredEmissive[i] = null
                d.appliedPreview[i] = false
                d.appliedPbrPreview[i] = false
                d.pbrFp[i] = fp
                d.appliedShaderPath[i] = when {
                    wantStaticHighlight -> "prim_blend_highlight"
                    hud -> "prim_blend"
                    else -> "hidden"
                }
                d.appliedPbrAlpha[i] = pbr?.alphaMode?.name
                d.appliedInvisibleTex[i] = resolvedBase.isInvisible
                d.appliedFaceAlpha[i] = faceAlpha
                if (wantStaticHighlight) {
                    rm.setPriority(inst, FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                }
                continue
            }

            val isAvatarOrAtt = o.isAvatar || ownerAvatar != null
            val targetDim = J2kHeader.recommendedTargetDimension(
                distanceMeters = distMeters,
                boundingRadiusMeters = d.worldHalfExtents.length().coerceAtLeast(0.5f),
                maxDimension = textureFetcherRef.maxDimension,
                discardBoost = currentBudget.distantDiscardBoost,
                isAvatarOrAttachment = isAvatarOrAtt,
            )
            val prioTier = when {
                hud -> PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
                d.isSelfAvatar || d.isSelfAttachment -> PriorityTextureLoadQueue.TIER_SELF_AVATAR
                isAvatarOrAtt -> PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
                distMeters <= 36f -> PriorityTextureLoadQueue.TIER_WORLD_NEAR
                else -> PriorityTextureLoadQueue.TIER_WORLD_DISTANT
            }
            val prioritize = auroraSettings.progressiveAvatarStreaming && isAvatarOrAtt
            val allowLitBlend = isLitBlendAllowed()
            val initialBaseColorSpace = baseColorSpaceForFace(
                hud = hud,
                fullbright = app?.fullbright == true,
                glow = app?.glow ?: 0f,
                allowLitBlend = allowLitBlend,
                faceAlpha = faceAlpha,
                isBom = isBom,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                pbr = pbr,
                legacyMat = legacyMat,
            )
            var baseColorSpace = initialBaseColorSpace
            var tex = effectiveId?.let { id ->
                val res = gpuTextures.get(
                    id = id,
                    highPriority = prioritize,
                    targetMaxDimension = targetDim,
                    colorSpace = initialBaseColorSpace,
                    allowCompactRgb565 = true,
                )
                if (res == null || res.isPreviewMip) {
                    gpuTextures.enqueuePriority(
                        id = id,
                        priorityTier = prioTier,
                        distanceSq = distMeters * distMeters,
                        targetMaxDimension = targetDim,
                        highPriority = prioritize,
                        colorSpace = initialBaseColorSpace,
                        allowCompactRgb565 = true,
                    )
                }
                res
            }
            if (effectiveId != null && tex != null) {
                val resolvedBaseColorSpace = baseColorSpaceForFace(
                    hud = hud,
                    fullbright = app?.fullbright == true,
                    glow = app?.glow ?: 0f,
                    allowLitBlend = allowLitBlend,
                    faceAlpha = faceAlpha,
                    isBom = isBom,
                    textureHasAlpha = tex.hasAlpha,
                    textureFullyTransparent = tex.isFullyTransparent,
                    pbr = pbr,
                    legacyMat = legacyMat,
                )
                if (resolvedBaseColorSpace != initialBaseColorSpace) {
                    baseColorSpace = resolvedBaseColorSpace
                    tex = gpuTextures.get(
                        id = effectiveId,
                        highPriority = prioritize,
                        targetMaxDimension = targetDim,
                        colorSpace = resolvedBaseColorSpace,
                        allowCompactRgb565 = true,
                    ).also { res ->
                        if (res == null || res.isPreviewMip) {
                            gpuTextures.enqueuePriority(
                                id = effectiveId,
                                priorityTier = prioTier,
                                distanceSq = distMeters * distMeters,
                                targetMaxDimension = targetDim,
                                highPriority = prioritize,
                                colorSpace = resolvedBaseColorSpace,
                                allowCompactRgb565 = true,
                            )
                        }
                    }
                }
            }
            if (d.isGpuSkinned &&
                WorldRenderOptimization.faceRequiresCpuSkinning(
                    fullbright = app?.fullbright == true,
                    alpha = faceAlpha,
                    isInvisible = false,
                    isBom = isBom,
                    textureHasAlpha = tex?.hasAlpha == true,
                    textureFullyTransparent = tex?.isFullyTransparent == true,
                    alphaMode = pbr?.alphaMode,
                    glow = app?.glow ?: 0f,
                    hasMaskedSkinnedShader = true,
                    hasUnlitSkinnedShader = true,
                    legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                    legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                    pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
                    hasBlendSkinnedShader = true,
                    allowLitBlend = isLitBlendAllowed(),
                )
            ) {
                // Only fall back to CPU skinning when the required skinned masked/unlit shader is unavailable.
                if (cpuSkinRequiredIds.add(o.localId)) forceSync = true
                return
            }
            if (effectiveId != null && tex == null) {
                d.desiredBase[i] = effectiveId
                d.desiredNormal[i] = if (normalId != null && normalId != d.appliedNormal[i]) normalId else null
                d.desiredMr[i] = if (mrId != null && mrId != d.appliedMr[i]) mrId else null
                d.desiredEmissive[i] = if (emissiveId != null && emissiveId != d.appliedEmissive[i]) emissiveId else null
                continue // still downloading; retry next sync
            }
            val texHidden = WorldRenderOptimization.shouldHideTransparentFace(
                hud = hud,
                isInvisibleTexture = false,
                alpha = faceAlpha,
                isBom = isBom,
                pbrAlphaMode = pbr?.alphaMode,
                textureFullyTransparent = tex?.isFullyTransparent == true,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            )
            val normalTex = normalId?.let { id ->
                gpuTextures.get(
                    id = id,
                    highPriority = prioritize,
                    targetMaxDimension = targetDim,
                    colorSpace = TextureColorSpace.LINEAR,
                    allowCompactRgb565 = false,
                    usage = TextureUsage.TANGENT_NORMAL,
                ).also { res ->
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = prioritize,
                            colorSpace = TextureColorSpace.LINEAR,
                            allowCompactRgb565 = false,
                            usage = TextureUsage.TANGENT_NORMAL,
                        )
                    }
                }
            }
            val mrTex = mrId?.let { id ->
                gpuTextures.get(
                    id = id,
                    highPriority = prioritize,
                    targetMaxDimension = targetDim,
                    colorSpace = TextureColorSpace.LINEAR,
                    allowCompactRgb565 = false,
                ).also { res ->
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = prioritize,
                            colorSpace = TextureColorSpace.LINEAR,
                            allowCompactRgb565 = false,
                        )
                    }
                }
            }
            val emissiveTex = emissiveId?.let { id ->
                gpuTextures.get(
                    id = id,
                    highPriority = prioritize,
                    targetMaxDimension = targetDim,
                    colorSpace = TextureColorSpace.SRGB,
                    allowCompactRgb565 = true,
                ).also { res ->
                    if (res == null || res.isPreviewMip) {
                        gpuTextures.enqueuePriority(
                            id = id,
                            priorityTier = prioTier,
                            distanceSq = distMeters * distMeters,
                            targetMaxDimension = targetDim,
                            highPriority = prioritize,
                            colorSpace = TextureColorSpace.SRGB,
                            allowCompactRgb565 = true,
                        )
                    }
                }
            }
            val baseIsPreview = tex?.isPreviewMip == true
            val pbrIsPreview = (normalTex?.isPreviewMip == true) ||
                (mrTex?.isPreviewMip == true) ||
                (emissiveTex?.isPreviewMip == true)
            val blendTierChanged = d.appliedLitBlendAllowed[i] != allowLitBlend &&
                isBlendShaderPath(d.appliedShaderPath[i])
            val wantHighlightForFace = highlightTransparent && (texHidden || faceAlpha < 0.99f || isBlendShaderPath(d.appliedShaderPath[i]) || tex?.hasAlpha == true)
            if (d.applied[i] == effectiveId && d.appliedHidden[i] == (texHidden && !wantHighlightForFace) &&
                d.appliedHighlightTransparent[i] == wantHighlightForFace && d.appliedIsBom[i] == isBom &&
                d.appliedNormal[i] == normalId && d.appliedMr[i] == mrId &&
                d.appliedEmissive[i] == emissiveId && d.pbrFp[i] == fp &&
                d.appliedPreview[i] == baseIsPreview && d.appliedPbrPreview[i] == pbrIsPreview &&
                !blendTierChanged
            ) {
                d.appliedLitBlendAllowed[i] = allowLitBlend
                d.desiredBase[i] = null
                d.desiredNormal[i] = if (normalId != null && normalTex == null) normalId else null
                d.desiredMr[i] = if (mrId != null && mrTex == null) mrId else null
                d.desiredEmissive[i] = if (emissiveId != null && emissiveTex == null) emissiveId else null
                continue
            }
            if (texHidden) {
                val wantTexHighlight = highlightTransparent
                val hiddenMi = if (wantTexHighlight) {
                    materials.face(
                        HIGHLIGHT_TRANSPARENT_APPEARANCE,
                        null,
                        blend = true,
                        lighting,
                        doubleSided = true,
                        outputLinear = true,
                        hud = false,
                    )
                } else {
                    materials.faceLitMasked(INVISIBLE_APPEARANCE, null, cutoff = 1.0f)
                }
                rm.setMaterialInstanceAt(inst, i, hiddenMi)
                touchIfUnbound(d.applied[i], effectiveId)
                d.applied[i] = effectiveId
                d.desiredBase[i] = null
                d.appliedHidden[i] = !wantTexHighlight
                d.appliedHighlightTransparent[i] = wantTexHighlight
                d.appliedIsBom[i] = isBom
                touchIfUnbound(d.appliedNormal[i], normalId)
                d.appliedNormal[i] = normalId
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredEmissive[i] = null
                d.appliedPreview[i] = baseIsPreview
                d.appliedPbrPreview[i] = pbrIsPreview
                d.pbrFp[i] = fp
                d.appliedShaderPath[i] = if (wantTexHighlight) "prim_blend_highlight" else "hidden"
                d.appliedPbrAlpha[i] = pbr?.alphaMode?.name
                d.appliedInvisibleTex[i] = resolvedBase.isInvisible
                d.appliedFaceAlpha[i] = faceAlpha
                if (wantTexHighlight) {
                    rm.setPriority(inst, FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                }
                continue
            }
            // Re-resolve resident textures after all 4 PBR slots are fetched so an intra-frame
            // preview-mip promotion or LRU eviction cannot leave a retired/destroyed Texture handle.
            val liveTex = effectiveId?.let { gpuTextures.peekResident(it, baseColorSpace) }
            val liveNormalTex = normalId?.let { gpuTextures.peekResident(it, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL) }
            val liveMrTex = mrId?.let { gpuTextures.peekResident(it, TextureColorSpace.LINEAR) }
            val liveEmissiveTex = emissiveId?.let { gpuTextures.peekResident(it, TextureColorSpace.SRGB) }
            if (effectiveId != null && liveTex == null) {
                d.desiredBase[i] = effectiveId
                d.desiredNormal[i] = if (normalId != null && liveNormalTex == null) normalId else null
                d.desiredMr[i] = if (mrId != null && liveMrTex == null) mrId else null
                d.desiredEmissive[i] = if (emissiveId != null && liveEmissiveTex == null) emissiveId else null
                continue
            }
            val (resolvedMi, resolvedShaderLabel) = instanceForWithLabel(o, f, liveTex, pbr, liveNormalTex, liveMrTex, liveEmissiveTex, hud, isBom = isBom, legacyMaterial = legacyMat)
            val applyHighlight = highlightTransparent && (isBlendShaderPath(resolvedShaderLabel) || faceAlpha < 0.99f)
            val mi = if (applyHighlight) {
                materials.face(
                    HIGHLIGHT_TRANSPARENT_APPEARANCE,
                    null,
                    blend = true,
                    lighting,
                    doubleSided = true,
                    outputLinear = true,
                    hud = false,
                )
            } else {
                resolvedMi
            }
            val shaderLabel = if (applyHighlight) "prim_blend_highlight" else resolvedShaderLabel
            rm.setMaterialInstanceAt(inst, i, mi)
            touchIfUnbound(d.applied[i], effectiveId)
            d.applied[i] = effectiveId
            d.desiredBase[i] = null
            d.appliedHidden[i] = false
            d.appliedHighlightTransparent[i] = applyHighlight
            d.appliedIsBom[i] = isBom
            if (normalId == null || liveNormalTex != null) {
                touchIfUnbound(d.appliedNormal[i], normalId)
                d.appliedNormal[i] = normalId
                d.desiredNormal[i] = null
            } else {
                d.desiredNormal[i] = normalId
            }
            if (mrId == null || liveMrTex != null) {
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                d.desiredMr[i] = null
            } else {
                d.desiredMr[i] = mrId
            }
            if (emissiveId == null || liveEmissiveTex != null) {
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredEmissive[i] = null
            } else {
                d.desiredEmissive[i] = emissiveId
            }
            d.appliedPreview[i] = liveTex?.isPreviewMip == true
            d.appliedPbrPreview[i] = (liveNormalTex?.isPreviewMip == true) ||
                (liveMrTex?.isPreviewMip == true) ||
                (liveEmissiveTex?.isPreviewMip == true)
            d.pbrFp[i] = fp
            d.appliedShaderPath[i] = shaderLabel
            if (!hud && shaderLabel == "prim_mirror") {
                d.mirrorLocalId = o.localId
            }
            d.appliedPbrAlpha[i] = pbr?.alphaMode?.name
            d.appliedInvisibleTex[i] = resolvedBase.isInvisible
            d.appliedFaceAlpha[i] = faceAlpha
            d.appliedLitBlendAllowed[i] = allowLitBlend
            if (!hud) {
                val hasBlend = d.appliedShaderPath.any { isBlendShaderPath(it) }
                val allBlend = d.appliedShaderPath.isNotEmpty() && d.appliedShaderPath.all { isBlendShaderPath(it) }
                rm.setPriority(
                    inst,
                    if (hasBlend) FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES else FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD,
                )
                if (o.reflectionProbe?.isMirror != true) {
                    rm.setLayerMask(
                        inst,
                        WaterRenderLayers.NON_CASTER_LAYER_SELECT,
                        if (allBlend) WaterRenderLayers.NON_CASTER_LAYER_VALUES else WaterRenderLayers.CASTER_LAYER_VALUES,
                    )
                }
            }
        }
    }

    /**
     * Resolve and bind the four Second Life baked texture slots (`HEAD`, `UPPER`, `LOWER`, `EYES`)
     * on the classic system avatar body, honouring BoM classic-slot auto-hiding, `IMG_INVISIBLE`,
     * and classic alpha wearables (`tex.isFullyTransparent`).
     */
    private fun refreshAvatarTextures(d: Drawn, o: SimObject, inst: Int, distMeters: Float = 0f) {
        val jelly = avatarRenderer.isJellyDolled(o.localId)
        if (jelly) {
            if (!d.appliedJellyDoll) {
                val rgba = AvatarComplexity.jellyDollColor(o.fullId ?: UUID(0, o.localId))
                val jellyApp = FaceAppearance(FaceAppearance.NULL_ID, rgba, 1f, 1f, 0f)
                val mi = materials.faceLit(jellyApp, null, AVATAR_SKIN_PBR)
                for (i in d.faces.indices) {
                    rm.setMaterialInstanceAt(inst, i, mi)
                    touchIfUnbound(d.applied[i], null)
                    d.applied[i] = null
                    d.desiredBase[i] = null
                    d.desiredNormal[i] = null
                    d.desiredMr[i] = null
                    d.desiredEmissive[i] = null
                    d.appliedHidden[i] = false
                    d.appliedPreview[i] = false
                    d.pbrFp[i] = -2
                    d.appliedShaderPath[i] = "prim_lit_jelly"
                    d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
                    d.appliedInvisibleTex[i] = false
                    d.appliedFaceAlpha[i] = 1f
                }
                d.appliedJellyDoll = true
            }
            return
        }
        if (d.appliedJellyDoll) {
            d.appliedJellyDoll = false
            for (i in d.faces.indices) d.pbrFp[i] = Int.MIN_VALUE
        }
        val appState = session.scene.avatarAppearance(o.fullId)
        val prioritize = auroraSettings.progressiveAvatarStreaming
        val targetDim = J2kHeader.recommendedTargetDimension(
            distanceMeters = distMeters,
            boundingRadiusMeters = 1.0f,
            maxDimension = textureFetcherRef.maxDimension,
            discardBoost = currentBudget.distantDiscardBoost,
            isAvatarOrAttachment = true,
        )
        val prioTier = if (d.isSelfAvatar) {
            PriorityTextureLoadQueue.TIER_SELF_AVATAR
        } else {
            PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
        }
        for (i in d.faces.indices) {
            val f = d.faces[i]
            val slot = AvatarBodyMesh.FACE_TO_BAKED_SLOT.getOrElse(f.faceIndex) { AvatarTextureSlots.UPPER_BAKED }
            val bomHidden = avatarRenderer.isClassicSlotHidden(o.localId, slot)
            val rawId = AvatarAppearanceResolver.bakedTextureFor(slot, appState, o.textures)
            val resolved = AvatarAppearanceResolver.resolveTexture(rawId, appState, o.textures)
            val effectiveId = if (bomHidden || resolved.isInvisible) null else resolved.textureId
            val tex = effectiveId?.let { id ->
                val res = gpuTextures.get(
                    id = id,
                    highPriority = prioritize,
                    targetMaxDimension = targetDim,
                    colorSpace = TextureColorSpace.SRGB,
                    allowCompactRgb565 = true,
                )
                if (res == null || res.isPreviewMip) {
                    gpuTextures.enqueuePriority(
                        id = id,
                        priorityTier = prioTier,
                        distanceSq = distMeters * distMeters,
                        targetMaxDimension = targetDim,
                        highPriority = prioritize,
                        colorSpace = TextureColorSpace.SRGB,
                        allowCompactRgb565 = true,
                    )
                }
                res
            }
            val hidden = bomHidden || resolved.isInvisible || (tex?.isFullyTransparent == true)

            if (!hidden && effectiveId != null && tex == null) {
                d.desiredBase[i] = effectiveId
                // Baked texture is downloading; if this face was previously hidden (e.g. mesh body detached),
                // immediately unhide with neutral fallback tone until the texture arrives.
                if (d.appliedHidden[i]) {
                    val fallbackMi = materials.faceLit(avatarFallbackAppearance(f.faceIndex), null, AVATAR_SKIN_PBR)
                    rm.setMaterialInstanceAt(inst, i, fallbackMi)
                    touchIfUnbound(d.applied[i], null)
                    d.applied[i] = null
                    d.appliedHidden[i] = false
                    d.appliedPreview[i] = false
                    d.pbrFp[i] = 0
                    d.appliedShaderPath[i] = "prim_lit_fallback"
                    d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
                    d.appliedInvisibleTex[i] = false
                    d.appliedFaceAlpha[i] = 1f
                }
                continue
            }

            val appliedId = if (hidden) null else effectiveId
            val baseIsPreview = !hidden && (tex?.isPreviewMip == true)
            if (d.applied[i] == appliedId && d.appliedHidden[i] == hidden &&
                d.appliedPreview[i] == baseIsPreview && d.pbrFp[i] == 1
            ) {
                d.desiredBase[i] = null
                continue
            }

            val (mi, shaderLabel) = if (hidden) {
                materials.faceLitMasked(INVISIBLE_APPEARANCE, null, AVATAR_SKIN_PBR, cutoff = 1.0f) to "hidden"
            } else {
                instanceForWithLabel(o, f, tex, pbr = AVATAR_SKIN_PBR, hud = false)
            }
            rm.setMaterialInstanceAt(inst, i, mi)
            touchIfUnbound(d.applied[i], appliedId)
            d.applied[i] = appliedId
            d.desiredBase[i] = null
            d.appliedHidden[i] = hidden
            d.appliedPreview[i] = baseIsPreview
            d.pbrFp[i] = 1
            d.appliedShaderPath[i] = shaderLabel
            d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
            d.appliedInvisibleTex[i] = resolved.isInvisible
            d.appliedFaceAlpha[i] = if (hidden) 0f else 1f
        }
    }

    private fun touchIfUnbound(previous: UUID?, next: UUID?) {
        if (previous != null && previous != next) {
            gpuTextures.touch(previous)
        }
    }

    private fun touchDrawnTextures(d: Drawn) {
        for (id in d.applied) if (id != null) gpuTextures.touch(id)
        for (id in d.appliedNormal) if (id != null) gpuTextures.touch(id)
        for (id in d.appliedMr) if (id != null) gpuTextures.touch(id)
        for (id in d.appliedEmissive) if (id != null) gpuTextures.touch(id)
    }

    internal fun destroyDrawn(d: Drawn) {
        touchDrawnTextures(d)
        d.owner.remove(d.entity)
        engine.destroyEntity(d.entity)
        EntityManager.get().destroy(d.entity)
        if (d.isolatedMaterialKey != 0L) {
            val _ = materials.retireIsolated(d.isolatedMaterialKey)
        }
        if (d.mirrorLocalId != 0L) {
            val _ = materials.retireMirror(d.mirrorLocalId)
        }
        if (d.ownsFaces) {
            for (f in d.faces) f.destroy(engine)
        }
    }

    // ---- environment (sky, water, light) ------------------------------------------------------

    private var lastEnv = 0L
    private val envStart = System.nanoTime()

    /**
     * Bind one reflections cubemap to both the region water and every
     * prim-water instance. Both renderers identity-gate through
     * [WaterMaterialDriver.bindEnvironmentMap], so passing the same texture
     * is a no-op and null restores the white cubemap placeholder.
     */
    private fun bindWaterEnvironmentMap(texture: Texture?) {
        environmentRenderer.bindEnvironmentMap(texture)
        waterPrimRenderer.bindEnvironmentMap(texture)
    }

    /**
     * Bind one refraction texture to the region water and every
     * prim-water instance (the same two binds [syncEnvironment] applies
     * for the mono pass). The per-eye binds in [doFrame] use this so a
     * single call site owns the pair; both renderers identity-gate, so
     * re-binding the texture already applied is a no-op, and binding
     * the left eye then the right eye in one frame applies each in turn.
     * A null texture binds the white placeholder with uUseRefraction 0
     * (the renderers' policy) — the stereo branch never passes null,
     * but the mono-restore bind may, before the first resize.
     */
    private fun bindWaterRefractionMap(texture: Texture?) {
        environmentRenderer.bindRefractionMap(texture)
        waterPrimRenderer.bindRefractionMap(texture)
    }

    private fun applyReadyReflections() {
        applyReadyReflections(renderer = null)
    }

    private fun applyReadyReflections(renderer: Renderer?) {
        if (!dynamicSkyIbl || !currentPowerLoadPolicy().allowDynamicIblRebuilds) return
        val installed = reflections.pollAndInstall(
            engine,
            scene,
            attachToScene = !appliedStudioBackdrop.overridesWorldSky,
            renderer = renderer,
        ) ?: return
        bindWaterEnvironmentMap(reflections.reflections)
        val bounceSh = DynamicSH.injectBounceTint(
            installed.sample.shIrradiance,
            bounceLight.currentTint(),
        )
        val iblRebuilt = ibl.update(
            engine,
            scene,
            bounceSh,
            installed.ambient,
            activeLocalProbeTexture ?: reflections.reflections,
            installed.sample.sky.reflectionProbeAmbiance,
            localProbeAmbiance = localProbeAmbiance.currentAmbiance,
        )
        reflections.destroyRetired(engine)
        stats = stats.copy(
            reflectionsRebuilds = reflections.rebuilds,
            iblRebuilds = if (iblRebuilt) ibl.rebuilds else stats.iblRebuilds,
        )
    }

    private fun syncEnvironment(now: Long) {
        if (now - lastEnv < 1_000_000_000L && lastEnv != 0L) return
        lastEnv = now
        val sample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        latestEnvSample = sample
        val water = session.region.value?.waterHeight ?: 20f
        val pixelAngle = (Math.toRadians(60.0) / viewportHeight.coerceAtLeast(1)).toFloat()
        environmentRenderer.update(sample, water, camPos, ((now - envStart) / 1e9).toFloat(), pixelAngle, lighting)
        // Interior bounce tint (Afterlight study, core/scene/InteriorLight.kt): advance
        // the bounce smoother BEFORE the IBL update below so its isolated RGB delta can
        // be injected into the L0 SH band for all lit PBR surfaces, terrain, and avatars.
        // Keep lighting.ambient at the raw EnvSample.ambientColor until after reflections
        // and IBL update so ReflectionsManager stays keyed on raw sky ambient (no cubemap
        // churn from smoothing) and IndirectLight intensity stays unchanged.
        val interiorDt = if (lastInteriorSyncNanos == 0L) {
            1f
        } else {
            ((now - lastInteriorSyncNanos) / 1e9).toFloat()
        }
        lastInteriorSyncNanos = now
        val tintedAmbient = bounceLight.update(
            level = bounceLightLevel,
            ambient = lighting.ambient,
            lightColor = lighting.lightColor,
            skyColor = lighting.sky,
            dtSeconds = interiorDt,
        )
        // Dynamic-sky IBL flag (design §6; Lumiya P3 s31 splice, step 4): the whole IBL
        // path — reflections cubemap + skybox, IndirectLight — follows one switch.
        // Off tears the IBL down (IndirectLight removed, cubemap skybox replaced by a
        // fresh flat-colour one) and the legacy ambient/directional lighting stands
        // alone; on rebuilds on the next sync, because both managers reset their
        // fingerprints on teardown. The transition runs here, on the render thread.
        if (!dynamicSkyIbl) {
            // Water reflection env (design §6, W-3): unbind the cubemap from both water
            // renderers BEFORE ReflectionsManager.uninstall destroys the old cubemap texture.
            bindWaterEnvironmentMap(null)
            activeLocalProbeTexture = null
            if (ibl.installed || reflections.installed) {
                ibl.destroy(engine, scene)
                reflections.uninstall(
                    engine,
                    scene,
                    lighting.sky,
                    attachToScene = !appliedStudioBackdrop.overridesWorldSky,
                )
            }
            if (localProbeCapturePass.hasAllocatedTargets) {
                localProbeCapturePass.releaseTargets()
            }
        } else {
            // Dynamic-sky IBL (Lumiya P3 s31 splice, step 3): regenerate the reflections
            // cubemap + skybox from the same sample first — the IndirectLight takes the new
            // texture in the same sync, so SH, reflections and background all change together.
            // Both rebuilds are fingerprint-gated on the same sample, so a still sky costs
            // nothing here; the flat-colour skybox keeps its setColor only until the first
            // cubemap skybox installs. Pause new background cubemap rebuilds and 7-mip uploads
            // under Battery Saver, GPU overload, thermal throttling, or CONSERVE mode while
            // keeping the last installed cubemap and skybox bound.
            val envPowerPolicy = currentPowerLoadPolicy()
            if (envPowerPolicy.allowDynamicIblRebuilds &&
                reflections.update(
                    engine,
                    scene,
                    sample,
                    lighting.ambient,
                    attachToScene = !appliedStudioBackdrop.overridesWorldSky,
                )
            ) {
                stats = stats.copy(reflectionsRebuilds = reflections.rebuilds)
            }
            // Water reflection env (design §6, W-3): the same cubemap feeds
            // water.mat's uEnvironmentMap — the region water and every
            // prim-water instance, in the same sync — bound after the
            // rebuild; null while the format is unsupported or the first
            // build failed, so the water keeps the analytic path. Runs after
            // environmentRenderer.update() in this sync, so the water uses
            // the previous sync's cubemap for one sync; the same sky either
            // way, no pop (see bindEnvironmentMap).
            bindWaterEnvironmentMap(reflections.reflections)
            // Dynamic-sky IBL (Lumiya P3 s31 splice, step 2): rebuild the scene's IndirectLight
            // from the bounce-adjusted SH only when the fingerprint moved; the intensity comes
            // from the raw Lighting.ambient the EnvironmentRenderer just updated from the same
            // sample, times the sample sky's probe weight (design §6, E-6 remainder, session
            // 262 — s² in the normal range, 0 at s = 0, so the diffuse is pure amblit there).
            val bounceSh = DynamicSH.injectBounceTint(sample.shIrradiance, bounceLight.currentTint())
            if (ibl.update(engine, scene, bounceSh, lighting.ambient, activeLocalProbeTexture ?: reflections.reflections, sample.sky.reflectionProbeAmbiance, localProbeAmbiance.currentAmbiance)) {
                stats = stats.copy(iblRebuilds = ibl.rebuilds)
            }
            reflections.destroyRetired(engine)
        }
        // Screen-space refraction (Killer Frost water prims, spec §3 R/D/P;
        // Phase 5 track, step (c)+(d)): the behind-water texture the
        // RefractionPass renders — bound to the region water and every
        // prim-water instance in the same sync, beside the cubemap bind
        // above. Independent of the IBL flag (the pass renders regardless),
        // so it rides outside the if/else; null until the first resize, so
        // the water keeps the analytic refracted colour until then. This
        // is the MONO bind: the stereoscopic preview re-binds per eye in
        // doFrame (the left/right pass textures, before each eye's main
        // render), and the mono branch restores this bind when leaving
        // stereo — so this sync only ever (re)asserts the mono texture.
        val activeMonoRefraction = if (refractionPassActiveNow) refractionPass.texture else null
        bindWaterRefractionMap(activeMonoRefraction)
        stats = stats.copy(dynamicSkyIbl = dynamicSkyIbl)
        // Apply tinted ambient for unlit materials (uAmbientColor) and update
        // dynamic adaptive exposure directly on the Filament Camera so lighting
        // transitions never rebuild the 3D ColorGrading LUT.
        lighting.ambient = tintedAmbient
        adaptiveExposureEv = if (adaptiveExposureEnabled) {
            adaptiveExposure.update(
                exposureLuminanceProxy(lighting.ambient, lighting.lightColor),
                interiorDt,
            )
        } else {
            adaptiveExposure.reset()
            0f
        }
        syncCameraExposure()
        materials.relight(lighting)
        materials.refog(lighting)
        // Analytic amblit term (design §6, E-6 remainder, session 262): the
        // per-frame bind for the lit materials, resolved from the same sample
        // the EnvironmentRenderer just consumed — so the additive and the
        // IndirectLight intensity (the s² probe weight, above) share one mix
        // and can never disagree. Unconditional on the dynamic-sky IBL flag:
        // amblit is the analytic ambient the viewer always applies
        // (softenLightF); at the default probe scale the weight is 0 and the
        // additive vanishes. Runs on the ~1/s environment cadence, so a lit
        // instance created between syncs starts with the material defaults
        // (weight 0 — no additive) until the next sync.
        val amblitBind = Amblit.resolveBind(sample.ambientColor, sample.sky.cloudShadow, sample.sky.reflectionProbeAmbiance)
        val amblitLightDir = sample.state.lightDirection
        materials.reamblit(
            amblitBind.grey.toFloat(),
            floatArrayOf(amblitLightDir[0].toFloat(), amblitLightDir[1].toFloat(), amblitLightDir[2].toFloat()),
            amblitBind.amblitWeight.toFloat(),
        )
        // Sun shadows (design §6, E-7): the CSM options for this sync, then
        // the direction/colour the entity needs in the same sync.
        syncSunShadows()
        // Glow / bloom (design §6, E-5): the Filament bloom options for
        // this sync — post-processing on iff glow, grading, TAA, or SSR is active.
        syncGlow()
        syncQualityPostOptions()
        // The sun follows the same Lighting the environment just updated: Filament
        // takes the direction the light travels, which is the negative of
        // Lighting.lightDir ("direction towards the light").
        val sunInst = lm.getInstance(sunEntity)
        if (sunInst != 0) {
            lm.setDirection(sunInst, -lighting.lightDir[0], -lighting.lightDir[1], -lighting.lightDir[2])
            lm.setColor(sunInst, lighting.lightColor[0], lighting.lightColor[1], lighting.lightColor[2])
        }
        if (!reflections.installed) {
            reflections.activeSkybox?.setColor(lighting.sky[0], lighting.sky[1], lighting.sky[2], 1f)
        }
    }

    /**
     * Sun shadow-map sync (design §6, E-7): one Filament directional light
     * carries the viewer's 4-split CSM. The split fractions come from the
     * viewer formula ([resolveSunShadowOptions], camera planes as the
     * near/far inputs) and the map size from `BlurHappySize(viewport)`; the
     * moon needs nothing extra — the entity direction already follows
     * `Lighting.lightDir` (sun/moon/black, E-1), so the same CSM serves
     * the moon at night. Runs on the ~1/s environment cadence, not per
     * frame: Filament 1.81 exposes `setShadowOptions` on the Java API, so
     * the options are applied in place on the light instance (the 1.53.4
     * chunk rebuilt the sun entity because that API was C++-only there);
     * the apply is hysteresis-gated ([SUN_SPLIT_APPLY_EPSILON]) so
     * orbiting the camera does not churn the shadow maps, and the on/off
     * gate is the runtime `setShadowCaster` toggle. Both calls take the
     * light INSTANCE from `getInstance` — passing the entity int is the
     * entity-vs-instance bug Joe's crash fix removed (design §6).
     */
    private fun syncSunShadows() {
        sunShadowsDirty = false
        val budget = currentBudget
        val gpuOverloaded = framePacing.isGpuOverloaded || budget.sunCascadeReduction > 0
        val cascades = FilamentRenderPolicy.resolveSunCascadeCount(
            shadowDetail = shadowDetail,
            gpuOverloaded = framePacing.isGpuOverloaded,
            batterySaver = effectiveBatterySaver,
            cascadeReduction = budget.sunCascadeReduction,
            deviceTier = deviceTier,
        )
        val enabled = sunShadowsEnabled(shadowDetail) && cascades > 0
        view.isShadowingEnabled = enabled
        val l = FloatArray(3)
        val u = FloatArray(3)
        camera.getLeftVector(l)
        camera.getUpVector(u)
        val options = resolveSunShadowOptions(
            viewportWidth, viewportHeight, CAMERA_NEAR, LIGHT_FAR_CLIP, CAMERA_FAR,
            SHADOW_SPLIT_EXPONENT_DEFAULT,
            Vec3(-lighting.lightDir[0], -lighting.lightDir[1], -lighting.lightDir[2]),
            Vec3(u[0], u[1], u[2]), Vec3(l[0], l[1], l[2]),
            resolutionScale = shadowResolutionScale,
        )
        val sunInst = lm.getInstance(sunEntity)
        if (sunInst == 0) return
        val maxMapSize = FilamentRenderPolicy.resolveShadowMapMaxSize(
            shadowDetail = shadowDetail,
            gpuOverloaded = gpuOverloaded,
            batterySaver = effectiveBatterySaver,
            deviceTier = deviceTier,
        )
        val contactShadows = shadowDetail >= 2 &&
            !gpuOverloaded &&
            !effectiveBatterySaver &&
            deviceTier != DeviceTier.CONSTRAINED
        val applied = appliedSunShadowOptions
        val needsOptions = enabled && (
            applied == null ||
                applied.mapSize != options.mapSize ||
                appliedSunCascades != cascades ||
                appliedSunMaxMapSize != maxMapSize ||
                appliedSunContactShadows != contactShadows ||
                applied.splitFractions.indices.any {
                    abs(applied.splitFractions[it] - options.splitFractions[it]) > SUN_SPLIT_APPLY_EPSILON
                }
            )
        if (needsOptions) {
            val clampedCascades = cascades.coerceIn(1, 4)
            val shadowOptions = LightManager.ShadowOptions()
            shadowOptions.mapSize = options.mapSize.coerceIn(512, maxMapSize)
            shadowOptions.shadowCascades = clampedCascades
            if (clampedCascades > 1) {
                shadowOptions.setCascadeSplitPositions(
                    FilamentRenderPolicy.selectCascadeSplitPositions(options.splitFractions, clampedCascades),
                )
            }
            shadowOptions.stable = true
            shadowOptions.shadowFar = LIGHT_FAR_CLIP
            shadowOptions.constantBias = 0.001f
            shadowOptions.normalBias = 1.0f
            shadowOptions.screenSpaceContactShadows = contactShadows
            lm.setShadowOptions(sunInst, shadowOptions)
            appliedSunShadowOptions = options
            appliedSunCascades = cascades
            appliedSunMaxMapSize = maxMapSize
            appliedSunContactShadows = contactShadows
        }
        if (appliedSunShadowCaster != enabled) {
            lm.setShadowCaster(sunInst, enabled)
            appliedSunShadowCaster = enabled
        }
        stats = stats.copy(sunShadowsActive = enabled)
    }

    /**
     * Glow / bloom sync (design §6, E-5): Filament 1.81's built-in bloom
     * (`View.setBloomOptions`, `Options.h:271–383` at v1.81.0), NOT a custom
     * extract/blur/combine chain. The options come from the viewer
     * `RenderGlow*` defaults ([resolveGlowBloom]): strength 0.325,
     * resolution 512, 4 blur levels, ADD blend, threshold on — the 1.0
     * threshold is the mechanism that selects glowing faces, because the
     * trunk's unlit materials already add `uGlow` to the fragment colour
     * (`prim.mat:54`), pushing glowing faces over 1.0. Runs on the ~1/s
     * environment cadence, not per frame: the options only move when the
     * glow flag flips, so the apply is gated on the last applied options.
     * Post-processing is on iff glow is on (bloom only runs inside the
     * post chain — the viewer's `sRenderGlow` gate, `pipeline.cpp:7370`),
     * and the tone mapping is LINEAR when it is on, because the trunk's
     * materials already output display-ready colour and the post chain
     * must not tone-map twice. Off restores the post-processing-off view.
     */
    private fun syncStudioBackdrop(mode: StudioBackdropMode) {
        if (appliedStudioBackdrop == mode) return
        appliedStudioBackdrop = mode
        if (mode.overridesWorldSky) {
            val prev = studioSkybox
            val next = Skybox.Builder()
                .color(mode.clearR, mode.clearG, mode.clearB, 1f)
                .build(engine)
            scene.skybox = next
            studioSkybox = next
            if (prev != null) engine.destroySkybox(prev)
        } else {
            val prev = studioSkybox
            studioSkybox = null
            scene.skybox = reflections.activeSkybox
            if (prev != null) engine.destroySkybox(prev)
        }
    }

    /**
     * Synchronize Filament `Camera.setExposure(aperture, shutterSpeed, sensitivity)` for dynamic
     * adaptive exposure, keeping `aperture` fixed to the active DoF f-stop (or `1.0f` default) and
     * skipping redundant JNI calls when within epsilon.
     */
    private fun syncCameraExposure() {
        val look = cinematicLook.sanitized()
        val plan = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = adaptiveExposureEnabled,
            adaptiveExposureEv = adaptiveExposureEv,
            dofEnabled = appliedDofEnabled,
            dofApertureFStop = look.dofApertureFStop,
        )
        if (!FilamentRenderPolicy.shouldUpdateCameraExposure(appliedCameraExposurePlan, plan)) {
            return
        }
        camera.setExposure(plan.aperture, plan.shutterSpeed, plan.sensitivity)
        planarMirrorPass.setExposure(plan.aperture, plan.shutterSpeed, plan.sensitivity)
        planarMirrorTargetValid = false
        appliedCameraExposurePlan = plan
    }

    /**
     * Synchronize Filament bloom, Depth of Field, and unified HDR [ColorGrading] on the main
     * [View]. All presets run through the same [ColorGrading.Builder] path with LUT quality,
     * gamut mapping, and temporal dithering resolved from [WorldRenderOptimization.resolveColorGradingOutputProfile],
     * while dynamic adaptive exposure is applied on the Filament [Camera] via [syncCameraExposure].
     */
    private fun syncGlow() {
        syncCameraExposure()
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val powerPolicy = currentPowerLoadPolicy()
        val capOptionalPostFx = !powerPolicy.allowOptionalPostFx || tierPolicy.capOptionalPostFx
        val grade = CinematicLook.resolve(cinematicLook)
        val plan = FilamentRenderPolicy.resolvePostProcess(
            glowOn = glowOn && !capOptionalPostFx,
            auroraSettings = auroraSettings,
            auroraFrame = latestAuroraFrame,
            filter = renderDebugFilter,
            powerPolicy = powerPolicy,
            toneMapper = grade.toneMapper,
        )
        val telemetry = displayPowerMonitor.telemetry.value
        val powerState = telemetry.powerState
        val colorGradingProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = grade.active,
            displayWideColorGamut = telemetry.isWideColorGamut,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            osPowerSaveMode = powerState.osPowerSaveMode,
            thermalThrottling = powerPolicy.thermalThrottling,
            thermalTier = appliedThermalTier,
            deviceTier = deviceTier,
        )
        val qualityRequiresPost = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = antiAliasingMode,
            ssaoQuality = ssaoQuality,
            ssrEnabled = ssrEnabled,
            dynamicSkyIbl = dynamicSkyIbl,
            postProcessingActive = true,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.conserveMode,
            deviceTier = deviceTier,
            gpuOverloaded = powerPolicy.gpuOverloaded,
        ).requiresPostProcessing
        if (
            appliedPostProcessPlan == plan &&
            appliedCinematicGrade == grade &&
            appliedColorGradingProfile == colorGradingProfile &&
            appliedQualityPostRequiresPost == qualityRequiresPost &&
            appliedPostFxCapped == capOptionalPostFx
        ) {
            return
        }
        val prevColorGradingProfile = appliedColorGradingProfile
        val prevQualityRequiresPost = appliedQualityPostRequiresPost
        val prevBloomEnabled = appliedBloomEnabled
        val prevViewDithering = appliedViewDithering

        appliedPostProcessPlan = plan
        appliedCinematicGrade = grade
        appliedColorGradingProfile = colorGradingProfile
        appliedQualityPostRequiresPost = qualityRequiresPost
        appliedPostFxCapped = capOptionalPostFx

        val postRequiredByPasses = (plan.bloomEnabled && plan.postProcessingEnabled) || grade.active || qualityRequiresPost
        val bloom = View.BloomOptions()
        if (plan.bloomEnabled && plan.postProcessingEnabled) {
            bloom.enabled = true
            bloom.strength = plan.bloomStrength
            bloom.resolution = plan.bloomResolution
            bloom.levels = plan.bloomLevels
            bloom.threshold = plan.bloomThreshold
            bloom.highlight = plan.bloomHighlightClamp
            bloom.lensFlare = plan.bloomLensFlare
            bloom.blendMode = if (plan.bloomAdditive) {
                View.BloomOptions.BlendMode.ADD
            } else {
                View.BloomOptions.BlendMode.INTERPOLATE
            }
        } else {
            bloom.enabled = false
        }
        view.setBloomOptions(bloom)
        appliedBloomEnabled = bloom.enabled

        val dof = View.DepthOfFieldOptions()
        dof.enabled = grade.dofEnabled && postRequiredByPasses && !capOptionalPostFx
        appliedDofEnabled = dof.enabled
        syncCameraExposure()
        if (dof.enabled) {
            dof.cocScale = 1.0f
            camera.setFocusDistance(grade.dofFocusDistanceMeters)
        }
        view.setDepthOfFieldOptions(dof)

        val resolvedDithering = WorldRenderOptimization.resolveViewDithering(
            viewQualityDithering = tierPolicy.dithering,
            colorGradingTemporalDitheringEnabled = colorGradingProfile.temporalDitheringEnabled,
        )
        val oldGrading = appliedColorGrading
        val toneMapper: ToneMapper = when (grade.toneMapper) {
            ToneMapperCurve.LINEAR -> ToneMapper.Linear()
            ToneMapperCurve.ACES -> ToneMapper.ACES()
            ToneMapperCurve.FILMIC -> ToneMapper.Filmic()
            ToneMapperCurve.NEUTRAL -> ToneMapper.Generic()
        }
        val threeWay = CinematicLook.threeWayWeights(grade)
        val lutQuality = when (colorGradingProfile.lutQuality) {
            ColorGradingLutQuality.MEDIUM -> ColorGrading.QualityLevel.MEDIUM
            ColorGradingLutQuality.HIGH -> ColorGrading.QualityLevel.HIGH
            ColorGradingLutQuality.ULTRA -> ColorGrading.QualityLevel.ULTRA
        }
        val newGrading = ColorGrading.Builder()
            .quality(lutQuality)
            .gamutMapping(!colorGradingProfile.wideColorGamutEnabled)
            .toneMapper(toneMapper)
            .exposure(grade.exposureEv)
            .contrast(grade.contrast)
            .saturation(grade.saturation)
            .whiteBalance(grade.temperature, grade.tint)
            .shadowsMidtonesHighlights(
                threeWay.shadows,
                threeWay.midtones,
                threeWay.highlights,
                threeWay.ranges,
            )
            .build(engine)
        view.colorGrading = newGrading
        appliedColorGrading = newGrading
        if (oldGrading != null) {
            engine.destroyColorGrading(oldGrading)
        }
        view.dithering = when (resolvedDithering) {
            FilamentDithering.TEMPORAL -> View.Dithering.TEMPORAL
            FilamentDithering.NONE -> View.Dithering.NONE
        }
        appliedViewDithering = resolvedDithering
        val filamentViewRequiresPost =
            view.dynamicResolutionOptions.enabled ||
                antiAliasingMode != AntiAliasingMode.NONE ||
                resolvedDithering == FilamentDithering.TEMPORAL
        view.isPostProcessingEnabled = WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
            bloomEnabled = plan.bloomEnabled && plan.postProcessingEnabled,
            colorGradingActive = grade.active || grade.toneMapper != ToneMapperCurve.LINEAR,
            dofEnabled = dof.enabled,
            taaOrSsrRequired = qualityRequiresPost,
            filamentViewRequiresPostProcessing = filamentViewRequiresPost,
        )
        if (
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = prevColorGradingProfile,
                nextColorGradingProfile = colorGradingProfile,
                previousBloomEnabled = prevBloomEnabled,
                nextBloomEnabled = appliedBloomEnabled,
                previousViewDithering = prevViewDithering,
                nextViewDithering = resolvedDithering,
                previousQualityRequiresPost = prevQualityRequiresPost,
                nextQualityRequiresPost = qualityRequiresPost,
            )
        ) {
            qualityPostDirty = true
        }
    }

    /**
     * Synchronize Filament texture-sampler hardware anisotropic filtering (`0f..8f`) from the
     * active [GraphicsPreset], Battery Saver toggle, and thermal headroom tier, rebinding terrain
     * detail slots and water normal maps whenever the anisotropy level changes.
     */
    private fun syncAnisotropy() {
        val powerPolicy = currentPowerLoadPolicy()
        val preset = currentGraphicsPreset()
        val targetAnisotropy = WorldRenderOptimization.resolveAnisotropyLevel(
            preset = preset,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalTier = appliedThermalTier,
            thermalThrottling = powerPolicy.thermalThrottling,
        )
        if (materials.setAnisotropy(targetAnisotropy)) {
            terrain.rebindDetailSamplers()
            environmentRenderer.rebindWaterSamplers()
            waterPrimRenderer.rebindWaterSamplers()
        }
    }

    /**
     * Dirty-tracked synchronization of Filament 1.81.1 anti-aliasing (`FXAA`/`TAA`/`MSAA`),
     * temporal dithering, shadow filtering (`PCF`/`DPCF`/`PCSS`), Screen-Space Ambient Occlusion
     * (`AmbientOcclusionOptions`), and Screen-Space Reflections (`ScreenSpaceReflectionsOptions`),
     * respecting Battery Saver, GPU load step-down, and thermal throttling.
     */
    private fun syncQualityPostOptions() {
        syncAnisotropy()
        val powerPolicy = currentPowerLoadPolicy()
        val effectiveTier = currentGraphicsPreset().level
        val viewQuality = FilamentRenderPolicy.resolveViewQuality(
            presetLevel = effectiveTier,
            dynamicSkyIbl = dynamicSkyIbl,
            deviceTier = deviceTier,
            powerPolicy = powerPolicy,
        )
        val profile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = antiAliasingMode,
            ssaoQuality = ssaoQuality,
            ssrEnabled = ssrEnabled,
            dynamicSkyIbl = dynamicSkyIbl,
            postProcessingActive = true,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.conserveMode,
            dynamicResolutionActive = appliedDynamicResolutionEnabled,
            fsrUpscalingActive = appliedDynamicResolutionFsrActive,
            bloomEnabled = appliedBloomEnabled,
            deviceTier = deviceTier,
            gpuOverloaded = powerPolicy.gpuOverloaded,
            presetLevel = effectiveTier,
        )
        val resolvedDithering = WorldRenderOptimization.resolveViewDithering(
            viewQualityDithering = viewQuality.dithering,
            colorGradingTemporalDitheringEnabled = appliedColorGradingProfile?.temporalDitheringEnabled
                ?: (RenderTierPolicy.forTier(deviceTier).dithering == FilamentDithering.TEMPORAL),
        )
        if (
            !qualityPostDirty &&
            appliedViewQualityPlan == viewQuality &&
            appliedQualityPostOptions == profile &&
            appliedViewDithering == resolvedDithering
        ) {
            return
        }
        qualityPostDirty = false
        appliedViewQualityPlan = viewQuality
        appliedQualityPostOptions = profile
        appliedViewDithering = resolvedDithering

        val renderQuality = View.RenderQuality()
        renderQuality.hdrColorBuffer = resolveWorldViewHdrColorBufferQuality(
            viewQuality = viewQuality,
            profile = profile,
            powerPolicy = powerPolicy,
            deviceTier = deviceTier,
        ).toFilamentViewQualityLevel()
        view.renderQuality = renderQuality

        view.dithering = when (resolvedDithering) {
            FilamentDithering.TEMPORAL -> View.Dithering.TEMPORAL
            FilamentDithering.NONE -> View.Dithering.NONE
        }
        view.shadowType = when (viewQuality.shadowType) {
            FilamentShadowType.PCF -> View.ShadowType.PCF

            // View.ShadowType.DPCF is deprecated in Filament 1.81.1; use non-deprecated PCFd.
            FilamentShadowType.DPCF -> View.ShadowType.PCFd

            FilamentShadowType.PCSS -> View.ShadowType.PCSS
        }

        val resolvedAa = resolveWorldViewAntiAliasing(
            profile = profile,
            powerPolicy = powerPolicy,
            deviceTier = deviceTier,
        )
        view.antiAliasing = if (resolvedAa.fxaaEnabled) View.AntiAliasing.FXAA else View.AntiAliasing.NONE

        val taa = View.TemporalAntiAliasingOptions()
        taa.enabled = resolvedAa.taaEnabled
        if (resolvedAa.taaEnabled) {
            taa.feedback = 0.04f
            // Filament 1.81.1 exposes TemporalAntiAliasingOptions.upscaling as a float factor
            // (1.0f = off, > 1.0f = active TAA upscaling).
            taa.upscaling = resolvedAa.taaUpscalingFactor
        } else {
            taa.upscaling = WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR
        }
        view.temporalAntiAliasingOptions = taa

        val msaa = View.MultiSampleAntiAliasingOptions()
        msaa.enabled = resolvedAa.msaaEnabled
        msaa.sampleCount = resolvedAa.msaaSampleCount
        view.multiSampleAntiAliasingOptions = msaa

        val resolvedSsao = resolveWorldViewSsaoOptions(
            viewQuality = viewQuality,
            profile = profile,
            powerPolicy = powerPolicy,
            deviceTier = deviceTier,
        )
        val ao = View.AmbientOcclusionOptions()
        ao.enabled = resolvedSsao.enabled
        if (resolvedSsao.enabled) {
            ao.resolution = resolvedSsao.resolution
            ao.radius = resolvedSsao.radius
            ao.intensity = resolvedSsao.intensity
            ao.bilateralThreshold = resolvedSsao.bilateralThreshold
            ao.quality = resolvedSsao.quality.toFilamentViewQualityLevel()
            ao.upsampling = resolvedSsao.upsampling.toFilamentViewQualityLevel()
            ao.bentNormals = resolvedSsao.bentNormals
            ao.ssctEnabled = resolvedSsao.ssctEnabled
            if (resolvedSsao.ssctEnabled) {
                ao.ssctLightConeRad = resolvedSsao.ssctLightConeRad
                ao.ssctShadowDistance = resolvedSsao.ssctShadowDistance
                ao.ssctContactDistanceMax = resolvedSsao.ssctContactDistanceMax
                ao.ssctIntensity = resolvedSsao.ssctIntensity
                ao.ssctDepthBias = resolvedSsao.ssctDepthBias
                ao.ssctDepthSlopeBias = resolvedSsao.ssctDepthSlopeBias
                ao.ssctSampleCount = resolvedSsao.ssctSampleCount
                ao.ssctRayCount = resolvedSsao.ssctRayCount
                ao.ssctLightDirection = floatArrayOf(0f, 0f, -1f)
            }
        } else {
            ao.upsampling = View.QualityLevel.LOW
            ao.bentNormals = false
            ao.ssctEnabled = false
        }
        view.ambientOcclusionOptions = ao

        val ssr = View.ScreenSpaceReflectionsOptions()
        ssr.enabled = profile.ssrEnabled
        if (profile.ssrEnabled) {
            ssr.thickness = profile.ssrThickness
            ssr.bias = profile.ssrBias
            ssr.maxDistance = profile.ssrMaxDistance
            ssr.stride = profile.ssrStride
        }
        view.screenSpaceReflectionsOptions = ssr

        val guardBand = View.GuardBandOptions()
        guardBand.enabled = profile.guardBandEnabled
        view.guardBandOptions = guardBand
    }

    private fun syncAuroraFog(aurora: AuroraAtmosphereFrame) {
        val plan = FilamentRenderPolicy.resolveViewFog(
            auroraFrame = aurora,
            drawDistanceMeters = drawDistanceMeters,
            cameraFar = CAMERA_FAR,
            filter = renderDebugFilter,
        )
        if (appliedViewFogPlan == plan) return
        appliedViewFogPlan = plan
        val fog = View.FogOptions()
        fog.enabled = plan.enabled
        if (plan.enabled) {
            fog.distance = plan.distance
            fog.cutOffDistance = plan.cutOffDistance
            fog.maximumOpacity = plan.maximumOpacity
            fog.density = plan.density
            fog.height = plan.height
            fog.heightFalloff = plan.heightFalloff
            fog.inScatteringStart = plan.inScatteringStart
            fog.inScatteringSize = plan.inScatteringSize
            fog.fogColorFromIbl = plan.fogColorFromIbl
            fog.color = floatArrayOf(plan.colorR, plan.colorG, plan.colorB)
        }
        view.setFogOptions(fog)
    }

    // ---- particles -----------------------------------------------------------------------------

    private fun stepParticles(dt: Float) {
        val effectsBudget = resolveEffectsBudget()
        val groups = particleStepCoordinator.step(
            dt = dt,
            scene = session.scene,
            camX = camPos[0],
            camY = camPos[1],
            camZ = camPos[2],
            drawDistanceMeters = drawDistanceMeters,
            filter = renderDebugFilter,
            isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            maxParticles = effectsBudget.maxParticles,
            particleStepDivisor = effectsBudget.particleStepDivisor,
            frustumCuller = frustumCuller,
            assetBlacklist = assetBlacklist,
            ownLocalId = ownLocalId,
            selfUuid = session.selfId,
            isJellyDolled = avatarRenderer::isJellyDolled,
            attachmentWorldTransform = { ownerAvatar, avPos, avRot, attachRoot, o ->
                avatarRenderer.attachmentWorldTransform(
                    ownerAvatar,
                    avPos,
                    avRot,
                    attachRoot,
                    o,
                    session.scene,
                    isRigged = drawn[o.localId]?.isRiggedAttachment == true,
                )?.let { it.first to it.second }
            },
            outGroups = particleStepGroups,
        ).groups
        val l = FloatArray(3)
        val u = FloatArray(3)
        camera.getLeftVector(l)
        camera.getUpVector(u)
        var total = 0
        // One batch per (texture, additive) pair; evict inactive empty batches if capacity is reached.
        for (key in groups.keys) {
            if (key in particleBatches) continue
            if (particleBatches.size >= MAX_PARTICLE_BATCHES) {
                val inactiveKey = particleBatches.keys.firstOrNull { it !in groups.keys } ?: break
                particleBatches.remove(inactiveKey)?.let { (batch, mi) ->
                    batch.destroy()
                    engine.destroyMaterialInstance(mi)
                }
                particleTextureApplied.remove(inactiveKey)
                if (particleBatchTextures.remove(inactiveKey) != null) {
                    gpuTextures.touch(inactiveKey.first)
                }
            }
            val mi = (if (key.second) materials.particleAdd else materials.particle).createInstance()
            mi.setParameter("uUseTexture", 0f)
            mi.setParameter("uTexture", materials.white, materials.sampler)
            particleBatches[key] = ParticleBatch(engine, scene, mi) to mi
        }
        if (groups.isNotEmpty()) {
            sharedPool.pumpAsyncStreams(textureFetcherRef)
            gpuTextures.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
        }
        for ((key, pair) in particleBatches) {
            val sprites = groups[key].orEmpty()
            val isInvisibleTex = AvatarTextureSlots.isInvisibleTexture(key.first)
            if (isInvisibleTex) {
                pair.first.update(emptyList(), -l[0], -l[1], -l[2], u[0], u[1], u[2], camPos[0], camPos[1], camPos[2])
                continue
            }
            val needsTexture = key.first != FaceAppearance.NULL_ID && key.first != FaceAppearance.BLANK_ID
            // Use the particle's texture once it is available; suppress rendering while downloading
            // so pending particle emitters never draw as opaque white placeholder squares.
            if (needsTexture && key !in particleTextureApplied) {
                val tex = gpuTextures.get(key.first, targetMaxDimension = 256)
                if (tex != null) {
                    pair.second.setParameter("uUseTexture", 1f)
                    pair.second.setParameter("uTexture", tex.texture, materials.sampler)
                    particleTextureApplied += key
                    particleBatchTextures[key] = tex.texture
                } else if (sprites.isNotEmpty()) {
                    gpuTextures.enqueuePriority(key.first, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 0f, targetMaxDimension = 256, highPriority = false)
                }
            }
            val readyToDraw = FilamentRenderPolicy.shouldRenderParticleBatch(
                hasRequestedTexture = needsTexture,
                textureResident = key in particleTextureApplied,
            )
            val drawnSprites = if (readyToDraw) sprites else emptyList()
            total += pair.first.update(drawnSprites, -l[0], -l[1], -l[2], u[0], u[1], u[2], camPos[0], camPos[1], camPos[2])
        }
        stats = stats.copy(particles = total)
    }

    private fun rebindParticleBatchTexture(oldTexture: Texture, replacement: Texture?) {
        val it = particleBatchTextures.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value !== oldTexture) continue
            val pair = particleBatches[entry.key]
            if (pair != null) {
                if (replacement != null) {
                    pair.second.setParameter("uTexture", replacement, materials.sampler)
                    entry.setValue(replacement)
                } else {
                    pair.second.setParameter("uUseTexture", 0f)
                    pair.second.setParameter("uTexture", materials.white, materials.sampler)
                    particleTextureApplied.remove(entry.key)
                    it.remove()
                }
            } else {
                it.remove()
            }
        }
    }

    private fun invalidateEvictedTexture(textureId: UUID) {
        var anyCleared = false
        for (d in drawn.values) {
            for (i in d.faces.indices) {
                if (d.applied[i] == textureId) {
                    d.applied[i] = null
                    d.appliedPreview[i] = false
                    d.pbrFp[i] = Int.MIN_VALUE
                    anyCleared = true
                }
                if (d.appliedNormal[i] == textureId) {
                    d.appliedNormal[i] = null
                    d.appliedPbrPreview[i] = false
                    anyCleared = true
                }
                if (d.appliedMr[i] == textureId) {
                    d.appliedMr[i] = null
                    d.appliedPbrPreview[i] = false
                    anyCleared = true
                }
                if (d.appliedEmissive[i] == textureId) {
                    d.appliedEmissive[i] = null
                    d.appliedPbrPreview[i] = false
                    anyCleared = true
                }
            }
        }
        hudRenderer.invalidateAppliedTexture(textureId)
        if (staticInstancePool.hasTexture(textureId)) {
            anyCleared = true
        }
        if (anyCleared) {
            forceSync = true
        }
    }

    // ---- input ---------------------------------------------------------------------------------

    private fun createTouchController(): ViewportTouchController {
        val viewConfig = ViewConfiguration.get(context)
        val touchSlop = viewConfig.scaledTouchSlop.toFloat().coerceAtLeast(16f)
        val doubleTapSlop = viewConfig.scaledDoubleTapSlop.toFloat().coerceAtLeast(touchSlop * 2f)
        return ViewportTouchController(
            cameraRig = cameraRig,
            touchSlopPx = touchSlop,
            tapMaxDurationMs = TAP_MAX_MS,
            doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong().coerceAtLeast(150L),
            doubleTapSlopPx = doubleTapSlop,
            isHudEditActive = hudControls::isHudEditActive,
            onHudPinch = hudControls::onHudPinch,
            onHudPan = hudControls::onHudPan,
            onHudGrabDown = hudControls::onHudGrabDown,
            onHudGrabMove = hudControls::onHudGrabMove,
            onHudGrabUp = hudControls::onHudGrabUp,
            onHudGrabCancel = hudControls::onHudGrabCancel,
            isHapticsEnabled = { hapticsEnabled },
            isDoubleTapEnabled = { doubleTapLandEnabled && !diagnosticPickMode },
            onFallbackTap = { view, x, y -> val _ = dispatchViewportTap(view, x, y) },
            onFallbackDoubleTap = { view, x, y -> val _ = dispatchViewportDoubleTap(view, x, y) },
            onSecondaryClick = { view, x, y ->
                val _ = viewportPicker.dispatchSecondaryPick(view, x, y)
            },
            onAltPrimaryFocusDown = { view, x, y ->
                viewportPicker.dispatchAltFocusPick(view, x, y)
            },
        )
    }

    // ---- 3D render diagnostics & tap-to-inspect ------------------------------------------------

    override fun trimMemory(aggressive: Boolean) {
        trimMemory(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    override fun trimMemory(tier: MemoryTrimTier) {
        trimDispatcher.requestTrim(tier)
    }

    override fun updateDeviceTier(tier: DeviceTier) {
        if (destroyed) return
        if (tier == deviceTier && !pendingDeviceTier.isPending) return
        pendingDeviceTier.request(tier)
    }

    override fun invalidateGpuCaches(flushTextures: Boolean, flushGeometry: Boolean) {
        if (destroyed) return
        pendingGpuCacheFlush.request(flushTextures = flushTextures, flushGeometry = flushGeometry)
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val tier = pendingTrim.consumeTier() ?: return
        val aggressive = tier.isAggressive
        destroyCategoryBeaconResources()
        gpuTextures.trimMemory(tier, protectActiveFrame = !fromStoppedHandler && started)
        terrain.trimMemory(tier)
        materials.trimCaches(aggressive)
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        primCache.trim(aggressive, activeFaces)
        meshCache.trim(aggressive, activeFaces)
        riggedMeshCache.trim(aggressive, activeFaces)
        sculptCache.trim(aggressive, activeFaces)
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
        if (aggressive) {
            pickingSupport.clearSculptFaceCache()
            runAggressiveOffscreenPassTeardown(
                unbindAndReleaseProjectorShadow = {
                    materials.bindProjectorShadowMap(null, null)
                    projectorShadowTargetValid = false
                    projectorShadowWasActive = false
                    projectorShadowLastProjector = null
                    projectorShadowFramesSinceRedraw = 0
                    projectorShadowSceneMotionDirty = false
                    projectorShadowAvatarMoved = false
                    projectorShadowPass.releaseTargets()
                },
                unbindAndReleaseRefraction = ::releaseRefractionTargets,
                unbindPlanarMirror = {
                    materials.bindPlanarMirrorMap(null, null)
                    planarMirrorTargetValid = false
                    planarMirrorWasActive = false
                    planarMirrorLastLocalId = null
                    planarMirrorLastMatrix = null
                    planarMirrorFramesSinceRedraw = 0
                },
                releasePlanarMirrorTarget = { planarMirrorPass.releaseTarget() },
                hasActiveLocalProbe = activeLocalProbeTexture != null,
                restoreOutdoorReflections = {
                    activeLocalProbeTexture = null
                    if (dynamicSkyIbl && ibl.updateReflections(engine, scene, reflections.reflections)) {
                        stats = stats.copy(iblRebuilds = ibl.rebuilds)
                    }
                },
                hasAllocatedLocalProbeTargets = localProbeCapturePass.hasAllocatedTargets,
                releaseLocalProbeTargets = { localProbeCapturePass.releaseTargets() },
            )
        }
        if (fromStoppedHandler) {
            engine.flushAndWait()
            textureDestroyer.flushAll()
        }
    }

    private fun drainPendingDeviceTier() {
        val nextTier = pendingDeviceTier.consume() ?: return
        if (nextTier == deviceTier) return
        deviceTier = nextTier
        val tierResult = framePacing.updateDeviceTier(nextTier)
        materials.updateDeviceTier(nextTier)
        terrain.updateDeviceTier(nextTier, textureFetcherRef.maxDimension)
        reclaimUnusedRetiredMaterials()
        vsyncDirty = true
        if (tierResult.renderScaleDirty) {
            dynamicResDirty = true
            syncDynamicResolution()
        }
        if (tierResult.shadowsDirty) {
            sunShadowsDirty = true
        }
        if (tierResult.postProcessingDirty) {
            qualityPostDirty = true
            syncGlow()
            syncQualityPostOptions()
        }
        forceSync = true
        val powerPolicy = currentPowerLoadPolicy()
        if (FilamentRenderPolicy.shouldReleaseLocalProbeTargets(dynamicSkyIbl, nextTier, powerPolicy)) {
            if (activeLocalProbeTexture != null) {
                activeLocalProbeTexture = null
                if (dynamicSkyIbl && ibl.updateReflections(engine, scene, reflections.reflections)) {
                    stats = stats.copy(iblRebuilds = ibl.rebuilds)
                }
            }
            if (localProbeCapturePass.hasAllocatedTargets) {
                localProbeCapturePass.releaseTargets()
            }
        }
        if (FilamentRenderPolicy.shouldReleasePlanarMirrorTarget(shadowDetail, nextTier, powerPolicy)) {
            materials.bindPlanarMirrorMap(null, null)
            planarMirrorWasActive = false
            planarMirrorLastLocalId = null
            planarMirrorFramesSinceRedraw = 0
            if (planarMirrorPass.isReady) {
                planarMirrorPass.releaseTarget()
                planarMirrorTargetValid = false
                planarMirrorLastMatrix = null
            }
        }
    }

    private fun drainPendingBudget() {
        val budget = pendingBudget.consume() ?: return
        gpuTextures.applyBudgetBytes(budget.gpuTextureBudgetBytes)
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        materials.resizeCaches(
            maxUnlit = minOf(budget.maxUnlitMaterials, tierPolicy.maxUnlitMaterialInstances),
            maxLit = minOf(budget.maxLitMaterials, tierPolicy.maxLitMaterialInstances),
            maxLitMasked = minOf(budget.maxLitMaskedMaterials, tierPolicy.maxLitMaskedMaterialInstances),
            maxLitBlend = minOf(budget.maxLitBlendMaterials, tierPolicy.maxLitBlendMaterialInstances),
        )
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        primCache.resize(budget.gpuPrimCacheEntries, budget.gpuPrimCacheBytes, activeFaces)
        meshCache.resize(budget.gpuMeshCacheEntries, budget.gpuMeshCacheBytes, activeFaces)
        riggedMeshCache.resize(budget.gpuRiggedMeshCacheEntries, budget.gpuRiggedMeshCacheBytes, activeFaces)
        sculptCache.resize(budget.gpuSculptCacheEntries, budget.gpuSculptCacheBytes, activeFaces)
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
    }

    private fun drainPendingGpuCacheFlush() {
        val request = pendingGpuCacheFlush.consume() ?: return
        if (request.flushTextures) {
            predictivePreloadCoordinator.clearWarmQueue()
            gpuTextures.flushCachedTextures()
            terrain.updateDeviceTier(deviceTier, textureFetcherRef.maxDimension)
        }
        if (request.flushGeometry) {
            staticInstancePool.destroyAll()
            val it = drawn.entries.iterator()
            while (it.hasNext()) {
                val d = it.next().value
                if (d.geometryKind == "LLMesh" || d.geometryKind == "Sculpt") {
                    destroyDrawn(d)
                    it.remove()
                    readyAttachmentsVersion++
                }
            }
            meshCache.evictAll()
            riggedMeshCache.evictAll()
            sculptCache.evictAll()
            val activeFaces = collectActiveGpuFaces()
            meshCache.sweepPending(activeFaces) { it.destroy(engine) }
            riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
            sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
            pickingSupport.clearSculptFaceCache()
        }
        reclaimUnusedRetiredMaterials()
        forceSync = true
    }

    private fun evictInactiveCachesOnRegionChange() {
        materials.trimCaches(aggressive = true)
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        primCache.trim(aggressive = true, activeFaces = activeFaces)
        meshCache.trim(aggressive = true, activeFaces = activeFaces)
        riggedMeshCache.trim(aggressive = true, activeFaces = activeFaces)
        sculptCache.trim(aggressive = true, activeFaces = activeFaces)
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
        pickingSupport.clearSculptFaceCache()
    }

    private fun collectActiveGpuFaces(): Set<GpuFace> {
        val active: MutableSet<GpuFace> = Collections.newSetFromMap(IdentityHashMap())
        for (d in drawn.values) {
            active.addAll(d.faces)
        }
        staticInstancePool.collectActiveFaces(active)
        hudRenderer.collectActiveFaces(active)
        beaconFace?.let { active.add(it) }
        return active
    }

    private fun collectActiveTextureIds(): Set<UUID> {
        val active = HashSet<UUID>(drawn.size * 2)
        for (d in drawn.values) {
            for (id in d.applied) if (id != null) active += id
            for (id in d.appliedNormal) if (id != null) active += id
            for (id in d.appliedMr) if (id != null) active += id
            for (id in d.appliedEmissive) if (id != null) active += id
        }
        staticInstancePool.collectActiveTextures(active)
        hudRenderer.collectActiveTextures(active)
        terrain.collectActiveTextures(active)
        environmentRenderer.collectActiveTextures(active)
        waterPrimRenderer.collectActiveTextures(active)
        for (key in particleBatchTextures.keys) {
            active += key.first
        }
        activeBoundProjector?.texture?.let { active += it }
        return active
    }

    private fun reclaimRetiredGeometry() {
        if (primCache.pendingRetirementCount == 0 &&
            meshCache.pendingRetirementCount == 0 &&
            riggedMeshCache.pendingRetirementCount == 0 &&
            sculptCache.pendingRetirementCount == 0
        ) {
            return
        }
        val activeFaces = collectActiveGpuFaces()
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
    }

    private fun reclaimUnusedRetiredMaterials() {
        val activeNativeObjects = HashSet<Long>(drawn.size * 2)
        for (d in drawn.values) {
            val ri = rm.getInstance(d.entity)
            if (ri == 0) continue
            val primCount = rm.getPrimitiveCount(ri)
            for (i in 0 until primCount) {
                val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(ri, i))
                if (handle != 0L) activeNativeObjects.add(handle)
            }
        }
        hudRenderer.collectActiveMaterialInstances(activeNativeObjects, rm)
        staticInstancePool.collectActiveMaterialInstances(activeNativeObjects, rm)
        if (beaconEntity != 0) {
            val beaconRi = rm.getInstance(beaconEntity)
            if (beaconRi != 0) {
                val beaconPrimCount = rm.getPrimitiveCount(beaconRi)
                for (i in 0 until beaconPrimCount) {
                    val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(beaconRi, i))
                    if (handle != 0L) activeNativeObjects.add(handle)
                }
            }
        }
        if (!beaconUsesCustomFilamat) {
            val handle = safeMaterialNativeObject(beaconMaterial)
            if (handle != 0L) activeNativeObjects.add(handle)
        }
        for (ent in categoryBeaconEntities) {
            val beaconRi = rm.getInstance(ent)
            if (beaconRi != 0) {
                val beaconPrimCount = rm.getPrimitiveCount(beaconRi)
                for (i in 0 until beaconPrimCount) {
                    val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(beaconRi, i))
                    if (handle != 0L) activeNativeObjects.add(handle)
                }
            }
        }
        for ((cat, mi) in categoryBeaconMaterials) {
            if (categoryBeaconCustomFilamat[cat] != true) {
                val handle = safeMaterialNativeObject(mi)
                if (handle != 0L) activeNativeObjects.add(handle)
            }
        }
        materials.reclaimUnusedRetired(activeNativeObjects)
    }

    private fun toDiagnosticDrawnMap(): Map<Long, DiagnosticDrawnRecord> {
        val map = HashMap<Long, DiagnosticDrawnRecord>(drawn.size)
        for ((localId, d) in drawn.entries) {
            val skinningMode = when {
                d.appliedJellyDoll -> "JellyDoll"
                d.isGpuSkinned -> "GPU"
                d.isRiggedAttachment || (d.isAnimesh && d.riggedSkin != null) -> "CPU"
                d.geometryKind == "AvatarBody" -> "AvatarCPU"
                else -> "Static"
            }
            val faceSnaps = ArrayList<DiagnosticFaceSnapshot>(d.faces.size)
            for (i in d.faces.indices) {
                val f = d.faces[i]
                faceSnaps += DiagnosticFaceSnapshot(
                    faceIndex = f.faceIndex,
                    appearance = d.apps.getOrNull(i),
                    shaderPath = d.appliedShaderPath.getOrElse(i) { "unknown" },
                    hidden = d.appliedHidden.getOrElse(i) { false },
                    alpha = d.appliedFaceAlpha.getOrElse(i) { 1f },
                    textureId = d.applied.getOrNull(i),
                    isBom = d.appliedIsBom.getOrElse(i) { false },
                    pbrAlphaMode = d.appliedPbrAlpha.getOrNull(i),
                )
            }
            map[localId] = DiagnosticDrawnRecord(
                localId = localId,
                worldCenterPos = d.worldCenterPos,
                worldCenterRot = d.worldCenterRot,
                appliedScale = d.appliedScale,
                worldHalfExtents = d.worldHalfExtents,
                attachmentPointName = d.attachmentPointName,
                geometryKind = d.geometryKind,
                meshAssetId = d.meshAssetId,
                meshLod = d.meshLod,
                skinningMode = skinningMode,
                faces = faceSnaps,
            )
        }
        return map
    }

    private fun buildFilamentFacesDiag(
        o: SimObject,
        d: DiagnosticDrawnRecord?,
        includeAllFaces: Boolean,
    ): List<DrawnFaceDiagnostics> {
        val facesDiag = ArrayList<DrawnFaceDiagnostics>()
        val live = if (d != null) drawn[o.localId] else null
        if (live != null) {
            for (i in live.faces.indices) {
                val f = live.faces[i]
                val app = live.apps.getOrNull(i) ?: faceApp(o, f)
                val pbr = if (o.isAvatar) null else resolvePbrNoFetch(o, f.faceIndex)
                val texId = live.applied[i] ?: (if (app?.hasTexture == true) app.textureId else null)
                val resident = texId?.let { gpuTextures.peekAnyResident(it) }
                val isInv = live.appliedInvisibleTex[i] || AvatarTextureSlots.isInvisibleTexture(texId)
                val texState = when {
                    texId == null -> "none"
                    isInv -> "invisible_uuid"
                    resident == null -> if (textureFetcherRef.failure(texId) != null) "failed" else "pending"
                    resident.isPreviewMip -> "preview_mip"
                    resident.isFullyTransparent -> "loaded_fully_transparent"
                    else -> "resident"
                }
                val rgba = app?.color ?: floatArrayOf(1f, 1f, 1f, 1f)
                val alphaVal = if (i < live.appliedFaceAlpha.size) live.appliedFaceAlpha[i] else rgba.getOrElse(3) { 1f }
                facesDiag += DrawnFaceDiagnostics(
                    faceIndex = f.faceIndex,
                    shaderPath = live.appliedShaderPath.getOrElse(i) { "unknown" },
                    hidden = live.appliedHidden.getOrElse(i) { false },
                    colorR = rgba.getOrElse(0) { 1f },
                    colorG = rgba.getOrElse(1) { 1f },
                    colorB = rgba.getOrElse(2) { 1f },
                    alpha = alphaVal,
                    fullbright = app?.fullbright == true,
                    glow = app?.glow ?: 0f,
                    repeatU = app?.repeatU ?: 1f,
                    repeatV = app?.repeatV ?: 1f,
                    textureId = texId?.toString(),
                    textureState = texState,
                    isBom = live.appliedIsBom.getOrElse(i) { false },
                    pbrAlphaMode = live.appliedPbrAlpha[i] ?: pbr?.alphaMode?.name,
                    isInvisibleTexUuid = isInv,
                )
            }
        } else {
            val te = o.textures
            if (te != null) {
                val distinctIndices = (listOf(0) + te.explicitFaces.sorted()).distinct()
                val faceIndices = if (includeAllFaces) distinctIndices else distinctIndices.take(8)
                for (fi in faceIndices) {
                    val app = te.face(fi)
                    val pbr = if (o.isAvatar) null else resolvePbrNoFetch(o, fi)
                    val texId = effectiveBaseColorTexture(
                        pbr,
                        if (app.hasTexture) app.textureId else null,
                        o.mediaTextureIds.getOrNull(fi)?.takeUnless { it == FaceAppearance.NULL_ID },
                    )
                    val isInv = AvatarTextureSlots.isInvisibleTexture(texId)
                    val resident = texId?.let { gpuTextures.peekAnyResident(it) }
                    val texState = when {
                        texId == null -> "none"
                        isInv -> "invisible_uuid"
                        resident == null -> if (textureFetcherRef.failure(texId) != null) "failed" else "pending"
                        resident.isPreviewMip -> "preview_mip"
                        resident.isFullyTransparent -> "loaded_fully_transparent"
                        else -> "resident"
                    }
                    facesDiag += DrawnFaceDiagnostics(
                        faceIndex = fi,
                        shaderPath = "not_drawn",
                        hidden = false,
                        colorR = app.color.getOrElse(0) { 1f },
                        colorG = app.color.getOrElse(1) { 1f },
                        colorB = app.color.getOrElse(2) { 1f },
                        alpha = app.color.getOrElse(3) { 1f },
                        fullbright = app.fullbright,
                        glow = app.glow,
                        repeatU = app.repeatU,
                        repeatV = app.repeatV,
                        textureId = texId?.toString(),
                        textureState = texState,
                        isBom = false,
                        pbrAlphaMode = pbr?.alphaMode?.name,
                        isInvisibleTexUuid = isInv,
                    )
                }
            }
        }
        return facesDiag
    }

    private fun peekDiagnosticTextureInfo(id: UUID): DiagnosticTextureInfo? = gpuTextures.peekAnyResident(id)?.let { DiagnosticTextureInfo(it.isPreviewMip, it.isFullyTransparent) }

    private fun baseColorSpaceForFace(
        hud: Boolean,
        fullbright: Boolean,
        glow: Float,
        allowLitBlend: Boolean,
        faceAlpha: Float,
        isBom: Boolean,
        textureHasAlpha: Boolean,
        textureFullyTransparent: Boolean,
        pbr: ResolvedPbr?,
        legacyMat: LegacyMaterial?,
    ): TextureColorSpace {
        if (hud || fullbright) return TextureColorSpace.LINEAR
        val resolvedAlpha = AlphaResolver.resolve(
            hud = false,
            isInvisibleTexture = false,
            faceAlpha = faceAlpha,
            isBom = isBom,
            textureHasAlpha = textureHasAlpha,
            textureFullyTransparent = textureFullyTransparent,
            pbrAlphaMode = pbr?.alphaMode,
            pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
            legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
        )
        return when (
            WorldRenderOptimization.selectFilamentFaceShader(
                resolvedAlpha = resolvedAlpha,
                fullbright = false,
                glow = glow,
                hud = false,
                allowLitBlend = allowLitBlend,
            )
        ) {
            WorldRenderOptimization.FilamentFaceShader.OPAQUE_LIT,
            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT,
            WorldRenderOptimization.FilamentFaceShader.BLEND_LIT,
            -> TextureColorSpace.SRGB

            WorldRenderOptimization.FilamentFaceShader.HIDDEN,
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
            -> TextureColorSpace.LINEAR
        }
    }

    private fun buildDiagnosticRayTargetsOnMainThread(pose: CameraPose, fov: Float): List<SharedPendingRayTarget> {
        val me = session.selfId
        val selfLocalId = ownLocalId ?: me?.let { session.scene.findByFullId(it)?.takeIf { o -> o.isAvatar }?.localId }
        return SharedSceneDiagnostics.buildDiagnosticRayTargets(
            session = session,
            drawn = toDiagnosticDrawnMap(),
            pose = pose,
            fov = fov,
            culler = frustumCuller,
            selfLocalId = selfLocalId,
            lodFactor = lodFactor,
            waterHiddenLocalIds = waterHiddenLocalIds,
            peekResidentTexture = ::peekDiagnosticTextureInfo,
            textureFetcher = textureFetcherRef,
            meshes = meshes,
            sculpts = sculpts,
            extraFaceBuilder = ::buildFilamentFacesDiag,
        )
    }

    /**
     * Captures all currently drawn entities and all in-sight / proximate / culled scene objects,
     * auto-labeling likely viewport blockers, white/untextured shaders, zero-alpha faces,
     * attachments, and geometry anomalies for live UI inspection and Markdown export.
     */
    override fun captureSceneDiagnostics(
        includeMeshIntegrityCheck: Boolean,
        includeAllRegionObjects: Boolean,
    ): SceneDiagnosticsSnapshot {
        val me = session.selfId
        val selfLocalId = ownLocalId ?: me?.let { session.scene.findByFullId(it)?.takeIf { o -> o.isAvatar }?.localId }
        val activeToneMapper = appliedCinematicGrade?.toneMapper ?: CinematicLook.resolve(cinematicLook).toneMapper
        val postPlan = appliedPostProcessPlan ?: FilamentRenderPolicy.resolvePostProcess(
            glowOn = glowOn,
            auroraSettings = auroraSettings,
            auroraFrame = latestAuroraFrame,
            filter = renderDebugFilter,
            powerPolicy = currentPowerLoadPolicy(),
            toneMapper = activeToneMapper,
        )
        val fogPlan = appliedViewFogPlan
        val pipelineTelemetry = RenderPipelineTelemetry(
            backendLabel = stats.engineLabel,
            postProcessingEnabled = postPlan.postProcessingEnabled,
            toneMapping = appliedCinematicGrade?.let { FilamentRenderPolicy.toneMappingLabel(it.toneMapper) }
                ?: postPlan.toneMappingLabel,
            bloomEnabled = postPlan.bloomEnabled,
            bloomStrength = postPlan.bloomStrength,
            bloomLevels = postPlan.bloomLevels,
            bloomHighlightClamp = postPlan.bloomHighlightClamp,
            viewFogEnabled = fogPlan?.enabled == true,
            viewFogIblColor = fogPlan?.fogColorFromIbl == true,
            dynamicResolutionEnabled = FilamentRenderPolicy.resolveDynamicResolutionEnabled(
                userEnabled = dynamicResolutionEnabled,
                filter = renderDebugFilter,
            ),
            maxRenderScalePercent = stats.maxRenderScalePercent,
            auroraSkyActive = environmentRenderer.isAuroraSkyActive,
            godRaysActive = environmentRenderer.isGodRaysActive,
            godRaysStrength = environmentRenderer.activeGodRaysStrength,
            refractionPassActive = refractionPassActiveNow,
            shaderVariantsWarmed = materials.warmedVariantCount,
            shaderVariantsScheduled = materials.scheduledWarmupCount,
        )
        return SharedSceneDiagnostics.buildSnapshot(
            session = session,
            drawn = toDiagnosticDrawnMap(),
            pose = lastCameraPose,
            fov = fovDegrees,
            cameraModeLabel = cameraRig.mode.label,
            drawDist = drawDistanceMeters,
            culler = frustumCuller,
            filter = renderDebugFilter,
            selfLocalId = selfLocalId,
            lodFactor = lodFactor,
            particlesCount = stats.particles,
            lightsCount = lightEntities.size,
            skyEnabled = environmentRenderer.isSkyVisible,
            cloudsActive = environmentRenderer.isCloudsActive,
            starsActive = environmentRenderer.isStarsActive,
            terrainActive = terrain.isVisibleInScene,
            waterActive = environmentRenderer.isWaterVisible,
            materialStatuses = runCatching { MobileMaterialCompiler.records.value }.getOrDefault(emptyList()),
            waterHiddenLocalIds = waterHiddenLocalIds,
            isJellyDolled = avatarRenderer::isJellyDolled,
            peekResidentTexture = ::peekDiagnosticTextureInfo,
            textureFetcher = textureFetcherRef,
            meshes = meshes,
            sculpts = sculpts,
            includeMeshIntegrityCheck = includeMeshIntegrityCheck,
            includeAllRegionObjects = includeAllRegionObjects,
            extraFaceBuilder = ::buildFilamentFacesDiag,
            pipelineTelemetry = pipelineTelemetry,
        )
    }

    // ---- teardown ------------------------------------------------------------------------------

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        clearFirstFrameCallback()
        firstFrameGate.markDestroyed()
        trimDispatcher.cancel()
        cancelPendingMaterialWarmups()
        videoRecorder?.destroy()
        videoRecorder = null
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null
        viewportPicker.shutdown()
        bgPrepWorker.shutdown()
        pickingSupport.clearSculptFaceCache()
        stop()
        performanceHintController.close()
        engine.flushAndWait() // let in-flight frames finish before resources go away
        for (d in drawn.values) destroyDrawn(d)
        drawn.clear()
        staticInstancePool.destroyAll()
        readyAttachmentsVersion++
        animatedDrawnIds.clear()
        flexDrawnIds.clear()
        texAnimDrawnIds.clear()
        cpuSkinRequiredIds.clear()
        hasPendingStreams = false
        lastMaterialCompletionVersion = -1L
        lastLegacyMaterialCompletionVersion = -1L
        if (beaconEntity != 0) {
            if (beaconAddedToScene) scene.remove(beaconEntity)
            engine.destroyEntity(beaconEntity)
            EntityManager.get().destroy(beaconEntity)
            beaconEntity = 0
        }
        destroyCategoryBeaconResources()
        beaconFace?.destroy(engine)
        beaconFace = null
        if (beaconUsesCustomFilamat) {
            beaconMaterial?.let { engine.destroyMaterialInstance(it) }
        }
        beaconMaterial = null
        beaconUsesCustomFilamat = false
        avatarRenderer.clear()
        hudRenderer.destroy()
        for (localId in lightEntities.keys.toList()) destroyLightEntity(localId)
        lightFader.reset()
        primCache.destroyAll { it.destroy(engine) }
        meshCache.destroyAll { it.destroy(engine) }
        riggedMeshCache.destroyAll { it.destroy(engine) }
        sculptCache.destroyAll { it.destroy(engine) }
        for ((batch, mi) in particleBatches.values) {
            batch.destroy()
            engine.destroyMaterialInstance(mi)
        }
        particleBatches.clear()
        particleTextureApplied.clear()
        particleBatchTextures.clear()
        particleStepCoordinator.clear()
        particleStepGroups.clear()
        predictivePreloadCoordinator.clearWarmQueue()
        if (sharedPool.textureStreamer.onTexturePooled === sharedTexturePooledListener) {
            sharedPool.textureStreamer.onTexturePooled = null
        }
        gpuTextures.onBeforeDestroyTexture = null
        // Destroy all renderers and MaterialInstances BEFORE gpuTextures.destroy() so Filament
        // never observes a live MaterialInstance referencing a destroyed Texture.
        terrain.destroy()
        environmentRenderer.destroy()
        weatherRenderer.destroy()
        scene.skybox = null
        studioSkybox?.let { engine.destroySkybox(it) }
        studioSkybox = null
        view.colorGrading = null
        appliedColorGrading?.let { engine.destroyColorGrading(it) }
        appliedColorGrading = null
        engine.destroyColorGrading(neutralFallbackColorGrading)
        waterPrimRenderer.destroy()
        waterPrimSyncCache.clear()
        refractionPass.destroy()
        refractionPassLeft?.destroy()
        refractionPassLeft = null
        refractionPassRight?.destroy()
        refractionPassRight = null
        ibl.destroy(engine, scene)
        activeLocalProbeTexture = null
        localProbeCapturePass.destroy()
        reflections.destroy(engine, scene) // destroys the skybox (flat or cubemap), then its texture
        cubemapGgxPrefilterPass.destroy()
        scene.remove(sunEntity)
        engine.destroyEntity(sunEntity)
        EntityManager.get().destroy(sunEntity)
        materials.destroy()
        planarMirrorPass.destroy()
        projectorShadowPass.destroy()
        gpuTextures.destroy()
        textureDestroyer.flushAll()
        swapChainCoordinator.destroyAll()
        Geometry.releaseScratchBuffers()
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyRenderer(renderer)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }

    private companion object {
        const val AVATAR_SKIN_DISTANCE = 48f
        const val AVATAR_GPU_SKIN_DISTANCE = 96f
        const val AVATAR_ATTACHMENT_MIN_RADIUS = 0.85f
        const val MAX_CREATE_PER_SYNC = 40
        const val MAX_PREDICTIVE_WARM_QUEUE = 48
        const val PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS = 100_000_000L
        const val MAX_PARTICLE_BATCHES = 12
        const val MAX_VIRTUAL_SCENE_NODES = 20
        const val MAX_A11Y_SCENE_DISTANCE = 64f
        const val A11Y_SYNC_INTERVAL_NS = 1_000_000_000L

        /** Background headless SwapChain warmup interval (~2 Hz) when the 3D surface is off-screen. */
        const val BACKGROUND_WARMUP_INTERVAL_NS = 500_000_000L

        /** Periodic reclamation sweep interval for retired MaterialInstances no longer bound to any entity. */
        const val RETIRED_RECLAIM_INTERVAL_NS = 5_000_000_000L
        const val RETIRED_RECLAIM_THRESHOLD = 16
        const val MAX_PRIM_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES
        const val MAX_PRIM_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES
        const val MAX_MESH_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES
        const val MAX_MESH_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES
        const val MAX_SCULPT_CACHE_ENTRIES = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES
        const val MAX_SCULPT_CACHE_BYTES = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES
        const val FLAG_OBJECT_SCRIPTED = 0x00000004L

        /** Short single-tap max duration (ms) for 3D viewport & HUD tap detection. */
        const val TAP_MAX_MS = ViewportTapDetector.DEFAULT_TAP_MAX_DURATION_MS

        /** HUD scale bounds (aligned with GLES and [MultiHudState.DEFAULT_HUD_SCALE_MAX]). */
        const val HUD_SCALE_MIN = 0.4f
        const val HUD_SCALE_MAX = MultiHudState.DEFAULT_HUD_SCALE_MAX

        /** HUD pan clamp, in view units — generous, but keeps the HUD recoverable. */
        const val HUD_OFFSET_MAX = 1.5f

        /** Normalized (non-physical) sun intensity for the directional light (design §6). */
        const val SUN_INTENSITY = 3.0f

        /** Camera near/far planes (design §6, E-7: the near plane is also the sun-split near input). */
        const val CAMERA_NEAR = 0.1f
        const val CAMERA_FAR = 1100f
        val WHITE_APPEARANCE = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val INVISIBLE_APPEARANCE = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 0f), 1f, 1f, 0f)
        val HIGHLIGHT_TRANSPARENT_APPEARANCE = FaceAppearance(
            textureId = FaceAppearance.NULL_ID,
            color = floatArrayOf(1.0f, 0.12f, 0.12f, 0.45f),
            repeatU = 1f,
            repeatV = 1f,
            rotation = 0f,
            glow = 0.15f,
            fullbright = true,
        )
        val AVATAR_HEAD_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.84f, 0.67f, 0.56f, 1f), 1f, 1f, 0f)
        val AVATAR_UPPER_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.30f, 0.44f, 0.58f, 1f), 1f, 1f, 0f)
        val AVATAR_LOWER_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.22f, 0.26f, 0.34f, 1f), 1f, 1f, 0f)
        val AVATAR_EYES_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.92f, 0.93f, 0.95f, 1f), 1f, 1f, 0f)
        val AVATAR_SKIN_PBR = LitMaterial.AVATAR_SKIN_PBR
        val LEGACY_PRIM_PBR = LitMaterial.LEGACY_PRIM_PBR
    }
}

internal fun effectiveWorldLodFactor(lodFactor: Float, lodScaleMultiplier: Float): Float = (lodFactor * lodScaleMultiplier).coerceAtLeast(0.25f)

/**
 * Resolve the effective [ResolvedPbr] passed to Filament's lit material builders for one face.
 *
 * Strict precedence:
 * 1. Explicit glTF 2.0 PBR material or `0x4175` override ([pbr]).
 * 2. Legacy Blinn-Phong `RenderMaterials` ([legacyMaterial]) converted to dielectric PBR (`metallic = 0.0f`).
 * 3. Matte dielectric fallback: [WorldRenderer.AVATAR_SKIN_PBR] for BoM / GPU-skinned faces,
 *    or [WorldRenderer.LEGACY_PRIM_PBR] for static non-PBR prims/meshes.
 */
internal fun resolveEffectiveFacePbr(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    isBom: Boolean = false,
    isGpuSkinned: Boolean = false,
    hud: Boolean = false,
): ResolvedPbr {
    if (pbr != null) return pbr
    if (!hud && legacyMaterial != null) return legacyMaterial.toDielectricPbr()
    return if (isBom || (!hud && isGpuSkinned)) LitMaterial.AVATAR_SKIN_PBR else LitMaterial.LEGACY_PRIM_PBR
}

/**
 * Resolve whether a Filament face material should disable backface culling.
 *
 * HUD faces always render double-sided to match OpenGL ES HUD drawing (`glDisable(GL_CULL_FACE)`)
 * and two-sided HUD ray picking. Non-HUD faces respect [effectivePbrDoubleSided].
 */
internal fun resolveFaceDoubleSided(
    hud: Boolean,
    effectivePbrDoubleSided: Boolean,
): Boolean = hud || effectivePbrDoubleSided

/**
 * Resolve the normal map texture UUID for one face with strict glTF PBR precedence over legacy
 * `RenderMaterials` `NormMap`.
 */
internal fun resolveEffectiveNormalTextureId(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    mediaTextureId: UUID? = null,
): UUID? = if (pbr != null) {
    effectiveSlotTexture(pbr, TextureSlot.NORMAL, mediaTextureId)
} else {
    legacyMaterial?.normMap
}

/**
 * Resolve the texture UUID bound to `uMetallicRoughnessMap` for one face with strict glTF PBR
 * precedence over legacy `RenderMaterials` `SpecMap`. HUD faces always skip legacy specular
 * resolution.
 */
internal fun resolveEffectiveMrOrSpecTextureId(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    mediaTextureId: UUID? = null,
    hud: Boolean = false,
): UUID? = if (pbr != null) {
    effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS, mediaTextureId)
} else if (!hud) {
    legacyMaterial?.specMap
} else {
    null
}

/**
 * True when a non-HUD, non-glTF-PBR face evaluates legacy Blinn-Phong `RenderMaterials` specular
 * channels (reusing `uMetallicRoughnessMap` + `uKhrMrXform`/`uKhrMrRotation` for `SpecMap` and
 * `NormMap.a` for per-texel glossiness).
 */
internal fun resolveLegacySpecularMode(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    hud: Boolean = false,
): Boolean = !hud && pbr == null && legacyMaterial != null

/**
 * True when a non-HUD, non-glTF-PBR face uses `PRIM_ALPHA_MODE_EMISSIVE`, routing diffuse texture
 * alpha into `material.emissive` via `uEmissiveMask`.
 */
internal fun resolveDiffuseAlphaEmissiveMask(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    hud: Boolean = false,
): Boolean = !hud && pbr == null && legacyMaterial?.isEmissiveMask == true

/**
 * True when a non-HUD, non-glTF-PBR face samples a legacy Blinn-Phong `RenderMaterials` normal map
 * (`NormMap`), so the lit shader transforms raw `getUV0()` with Second Life TextureEntry math
 * instead of composing `khrUv` on top of the diffuse TextureEntry transform.
 */
internal fun resolveLegacyNormalUv(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    hud: Boolean = false,
): Boolean = !hud && pbr == null && legacyMaterial?.normMap != null

internal fun resolveWorldMeshLod(
    distance: Float,
    radius: Float,
    lodFactor: Float,
    preferredLod: String? = null,
): String = preferredLod ?: MeshLod.selectLodName(distance, radius, lodFactor)

@Suppress("UNUSED_PARAMETER")
internal fun materialIsolationKeyForFace(o: SimObject, faceIndex: Int, hud: Boolean): Long = if (o.textureAnim?.appliesToFace(faceIndex) == true) o.localId else 0L

internal fun textureAnimSignaturePart(anim: TextureAnimParams?): Int = if (anim?.isEnabled == true) anim.face + 2 else 0

internal object FilamentFlexiStepper {
    inline fun <D, F> step(
        flexDrawnIds: Set<Long>,
        drawn: Map<Long, D>,
        scene: SceneStore,
        elapsedSeconds: Float,
        camPos: FloatArray,
        frustumCuller: FrustumCuller?,
        frameIndex: Long,
        stepDivisor: Int,
        scratch: FlexiScratchBuffers,
        maxDistanceMeters: Float = SharedFlexiblePrimPolicy.MAX_FLEXI_DISTANCE_METERS,
        baseFlexMeshOf: (D) -> List<MeshFace>?,
        facesOf: (D) -> List<F>,
        worldCenterPosOf: (D) -> Vec3,
        worldHalfExtentsOf: (D) -> Vec3,
        scaleOf: (D) -> Vec3,
        updateFaceVertices: (F, Int, FloatArray, FloatArray, FloatArray, IntArray, FloatArray) -> Boolean,
        onObjectBoundsUpdated: (D, Float, Float, Float, Float, Float, Float) -> Unit,
    ): Int {
        if (flexDrawnIds.isEmpty()) return 0
        val hasCam = camPos.size >= 3
        val camX = if (hasCam) camPos[0] else 0f
        val camY = if (hasCam) camPos[1] else 0f
        val camZ = if (hasCam) camPos[2] else 0f
        val bounds = scratch.boundsMinMax
        var updatedObjects = 0
        for (localId in flexDrawnIds) {
            val d = drawn[localId] ?: continue
            val o = scene.get(localId) ?: continue
            val flex = o.flexible ?: continue
            val baseFlex = baseFlexMeshOf(d) ?: continue
            val faces = facesOf(d)
            if (baseFlex.size != faces.size) continue
            val shouldUpdate = if (hasCam) {
                SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                    localId = localId,
                    worldCenterPos = worldCenterPosOf(d),
                    worldHalfExtents = worldHalfExtentsOf(d),
                    scale = scaleOf(d),
                    flex = flex,
                    camX = camX,
                    camY = camY,
                    camZ = camZ,
                    frustumCuller = frustumCuller,
                    frameIndex = frameIndex,
                    stepDivisor = stepDivisor,
                    maxDistanceMeters = maxDistanceMeters,
                )
            } else {
                SharedFlexiblePrimPolicy.shouldStepOnFrame(localId, frameIndex, stepDivisor)
            }
            if (!shouldUpdate) continue
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            var any = false
            for (i in baseFlex.indices) {
                val baseFace = baseFlex[i]
                val n = baseFace.vertexCount
                if (n <= 0) continue
                scratch.ensureCapacity(n)
                val written = flex.deformFaceInto(baseFace, elapsedSeconds, scratch.positions, scratch.normals)
                if (!updateFaceVertices(faces[i], written, scratch.positions, scratch.normals, baseFace.uvs, baseFace.indices, bounds)) {
                    continue
                }
                minX = minOf(minX, bounds[0])
                minY = minOf(minY, bounds[1])
                minZ = minOf(minZ, bounds[2])
                maxX = maxOf(maxX, bounds[3])
                maxY = maxOf(maxY, bounds[4])
                maxZ = maxOf(maxZ, bounds[5])
                any = true
            }
            if (any) {
                onObjectBoundsUpdated(d, minX, minY, minZ, maxX, maxY, maxZ)
                updatedObjects++
            }
        }
        return updatedObjects
    }
}

internal fun buildClampedFlexiAabb(
    minX: Float,
    minY: Float,
    minZ: Float,
    maxX: Float,
    maxY: Float,
    maxZ: Float,
): Box = Box(
    (minX + maxX) / 2f,
    (minY + maxY) / 2f,
    (minZ + maxZ) / 2f,
    ((maxX - minX) / 2f).coerceAtLeast(1e-3f),
    ((maxY - minY) / 2f).coerceAtLeast(1e-3f),
    ((maxZ - minZ) / 2f).coerceAtLeast(1e-3f),
)

internal fun mergeFlexiFaceBounds(boxes: List<Box?>): Box? {
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var minZ = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    var maxZ = -Float.MAX_VALUE
    var any = false
    for (box in boxes) {
        if (box == null) continue
        val ctr = box.center
        val h = box.halfExtent
        minX = minOf(minX, ctr[0] - h[0])
        minY = minOf(minY, ctr[1] - h[1])
        minZ = minOf(minZ, ctr[2] - h[2])
        maxX = maxOf(maxX, ctr[0] + h[0])
        maxY = maxOf(maxY, ctr[1] + h[1])
        maxZ = maxOf(maxZ, ctr[2] + h[2])
        any = true
    }
    return if (any) buildClampedFlexiAabb(minX, minY, minZ, maxX, maxY, maxZ) else null
}

/**
 * Pure per-face upload-matching check used by [WorldRenderer.drawnNeedsTextureRefresh].
 * Returns true when any face has an applied or pending desired texture UUID in [uploaded],
 * has an unbound visible base slot, or is awaiting full-res promotion from a preview mip.
 */
internal fun drawnFacesNeedTextureRefresh(
    faceCount: Int,
    applied: Array<UUID?>,
    appliedNormal: Array<UUID?>,
    appliedMr: Array<UUID?>,
    appliedEmissive: Array<UUID?>,
    desiredBase: Array<UUID?>,
    desiredNormal: Array<UUID?>,
    desiredMr: Array<UUID?>,
    desiredEmissive: Array<UUID?>,
    appliedHidden: BooleanArray,
    appliedPreview: BooleanArray,
    appliedPbrPreview: BooleanArray,
    uploaded: Set<UUID>,
): Boolean {
    for (i in 0 until faceCount) {
        if (applied[i] in uploaded ||
            appliedNormal[i] in uploaded ||
            appliedMr[i] in uploaded ||
            appliedEmissive[i] in uploaded ||
            desiredBase[i] in uploaded ||
            desiredNormal[i] in uploaded ||
            desiredMr[i] in uploaded ||
            desiredEmissive[i] in uploaded
        ) {
            return true
        }
        if ((applied[i] == null && !appliedHidden[i]) || appliedPreview[i] || appliedPbrPreview[i]) {
            return true
        }
    }
    return false
}

/**
 * Pure-Kotlin geometry/material cache signature backing [WorldRenderer.signature].
 * Includes [attachmentPoint] so moving an attachment between slots invalidates cached render state.
 */
internal fun computeWorldObjectSignature(
    o: SimObject,
    meshLod: String? = null,
    ownerKey: Long = 0L,
    attachmentPoint: Int = 0,
    gpuSkinningEnabled: Boolean = false,
    cpuSkinRequired: Boolean = false,
    pbrOverridesHash: Int = 0,
    animeshRootLocalId: Long = if (o.isAnimesh) o.localId else 0L,
): Int {
    // System avatars keep a stable entity signature across appearance changes; baked textures
    // and BoM hiding update in-place inside refreshTextures without reallocating vertex buffers.
    if (o.isAvatar) {
        val gpuFlag = if (gpuSkinningEnabled) 1 else 0
        return 0x41564154 xor gpuFlag
    }
    var h = o.params.hashCode()
    h = h * 31 + ownerKey.hashCode()
    h = h * 31 + attachmentPoint
    h = h * 31 + animeshRootLocalId.hashCode()
    h = h * 31 + (o.sculpt?.assetId?.hashCode() ?: 0)
    h = h * 31 + (o.sculpt?.type ?: 0)
    h = h * 31 + Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
    h = h * 31 + (meshLod?.hashCode() ?: 0)
    val te = o.textures
    if (te != null) {
        h = h * 31 + te.default.hashCode()
        for (f in te.explicitFaces.sorted()) h = h * 31 + f * 7 + te.face(f).hashCode()
    }
    // Per-face PBR overrides (design §6, step 3a): a 0x4175 message bumps the scene
    // version, and the changed override map must rebuild the cached Drawn.
    h = h * 31 + pbrOverridesHash
    // Per-face base material ids (design §6, step 3b): a Full update replaces the
    // object with new ids, so the cached Drawn must rebuild to re-resolve them.
    h = h * 31 + o.materialIds.hashCode()
    // Re-evaluate rigged meshes if GPU skinning is toggled or a face fell back to CPU skinning.
    if (o.sculpt?.kind == SculptKind.MESH) {
        h = h * 31 + if (gpuSkinningEnabled) 1 else 0
        h = h * 31 + if (cpuSkinRequired) 1 else 0
    }
    // Texture animation transitions a prim between shared (0L) and per-object isolated materials.
    h = h * 31 + textureAnimSignaturePart(o.textureAnim)
    return h
}

/**
 * Resolved Filament `View` anti-aliasing configuration derived solely from
 * [WorldRenderOptimization.QualityPostOptionsProfile] (keeping FXAA, TAA, and MSAA mutually
 * exclusive) with power/thermal/tier throttling guards.
 */
internal data class ResolvedWorldViewAntiAliasing(
    val fxaaEnabled: Boolean,
    val taaEnabled: Boolean,
    val taaUpscalingFactor: Float,
    val msaaEnabled: Boolean,
    val msaaSampleCount: Int,
)

/**
 * Resolve Filament `View` anti-aliasing options (`FXAA`, `TAA`, `MSAA`) for [WorldRenderer]
 * using [WorldRenderOptimization.resolveQualityPostOptions] as the single anti-aliasing owner.
 */
internal fun resolveWorldViewAntiAliasing(
    profile: WorldRenderOptimization.QualityPostOptionsProfile,
    powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): ResolvedWorldViewAntiAliasing {
    val throttled = !powerPolicy.allowHighViewQuality ||
        !RenderTierPolicy.forTier(deviceTier).allowHeavyPostAndAa
    val taaEnabled = !throttled && profile.taaEnabled
    val msaaSampleCount = if (throttled) 1 else profile.msaaSampleCount.coerceAtLeast(1)
    return ResolvedWorldViewAntiAliasing(
        fxaaEnabled = profile.fxaaEnabled,
        taaEnabled = taaEnabled,
        taaUpscalingFactor = if (taaEnabled) {
            profile.taaUpscalingFactor
        } else {
            WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR
        },
        msaaEnabled = msaaSampleCount > 1,
        msaaSampleCount = msaaSampleCount,
    )
}

private fun FilamentQualityLevel.toFilamentViewQualityLevel(): View.QualityLevel = when (this) {
    FilamentQualityLevel.LOW -> View.QualityLevel.LOW
    FilamentQualityLevel.MEDIUM -> View.QualityLevel.MEDIUM
    FilamentQualityLevel.HIGH -> View.QualityLevel.HIGH
    FilamentQualityLevel.ULTRA -> View.QualityLevel.ULTRA
}

/**
 * Resolve Filament `View.RenderQuality.hdrColorBuffer` precision for [WorldRenderer] with
 * tier and power/thermal throttling guards (`MEDIUM` = 32-bit `R11F_G11F_B10F`, `HIGH` = 64-bit
 * `RGBA16F`).
 */
internal fun resolveWorldViewHdrColorBufferQuality(
    viewQuality: FilamentViewQualityPlan,
    profile: WorldRenderOptimization.QualityPostOptionsProfile,
    powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): FilamentQualityLevel {
    val tierPolicy = RenderTierPolicy.forTier(deviceTier)
    val throttled = !powerPolicy.allowHighViewQuality || !tierPolicy.allowHeavyPostAndAa
    return if (
        !throttled &&
        tierPolicy.hdrColorBufferQuality >= FilamentQualityLevel.HIGH &&
        viewQuality.hdrColorBufferQuality >= FilamentQualityLevel.HIGH &&
        profile.hdrColorBufferQuality >= FilamentQualityLevel.HIGH
    ) {
        FilamentQualityLevel.HIGH
    } else {
        FilamentQualityLevel.MEDIUM
    }
}

/**
 * Resolved Filament 1.81.1 `View.AmbientOcclusionOptions` configuration for [WorldRenderer],
 * including bilateral upsampling, bent normals, and conservative mobile SSCT contact-shadow defaults.
 */
internal data class ResolvedWorldViewSsaoOptions(
    val enabled: Boolean,
    val resolution: Float,
    val radius: Float,
    val intensity: Float,
    val bilateralThreshold: Float,
    val quality: FilamentQualityLevel,
    val upsampling: FilamentQualityLevel,
    val bentNormals: Boolean,
    val ssctEnabled: Boolean,
    val ssctLightConeRad: Float = DEFAULT_SSCT_LIGHT_CONE_RAD,
    val ssctShadowDistance: Float = DEFAULT_SSCT_SHADOW_DISTANCE,
    val ssctContactDistanceMax: Float = DEFAULT_SSCT_CONTACT_DISTANCE_MAX,
    val ssctIntensity: Float = DEFAULT_SSCT_INTENSITY,
    val ssctDepthBias: Float = DEFAULT_SSCT_DEPTH_BIAS,
    val ssctDepthSlopeBias: Float = DEFAULT_SSCT_DEPTH_SLOPE_BIAS,
    val ssctSampleCount: Int = DEFAULT_SSCT_SAMPLE_COUNT,
    val ssctRayCount: Int = DEFAULT_SSCT_RAY_COUNT,
) {
    companion object {
        const val DEFAULT_SSCT_LIGHT_CONE_RAD: Float = 0.5f
        const val DEFAULT_SSCT_SHADOW_DISTANCE: Float = 0.25f
        const val DEFAULT_SSCT_CONTACT_DISTANCE_MAX: Float = 0.75f
        const val DEFAULT_SSCT_INTENSITY: Float = 0.65f
        const val DEFAULT_SSCT_DEPTH_BIAS: Float = 0.015f
        const val DEFAULT_SSCT_DEPTH_SLOPE_BIAS: Float = 0.015f
        const val DEFAULT_SSCT_SAMPLE_COUNT: Int = 4
        const val DEFAULT_SSCT_RAY_COUNT: Int = 1
    }
}

/**
 * Resolve Filament `View.AmbientOcclusionOptions` for [WorldRenderer] with bilateral upsampling
 * on half-resolution presets, bent normals on unthrottled High+ presets, and conservative SSCT
 * contact shadows on unthrottled High-Ultra/Ultra presets on non-constrained tiers.
 */
internal fun resolveWorldViewSsaoOptions(
    viewQuality: FilamentViewQualityPlan,
    profile: WorldRenderOptimization.QualityPostOptionsProfile,
    powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): ResolvedWorldViewSsaoOptions {
    val tierPolicy = RenderTierPolicy.forTier(deviceTier)
    val throttled = !powerPolicy.allowHighViewQuality || !tierPolicy.allowHeavyPostAndAa
    val enabled = !throttled && profile.ssaoEnabled
    if (!enabled) {
        return ResolvedWorldViewSsaoOptions(
            enabled = false,
            resolution = 0.5f,
            radius = profile.ssaoRadius,
            intensity = 0f,
            bilateralThreshold = profile.ssaoBilateralThreshold,
            quality = FilamentQualityLevel.LOW,
            upsampling = FilamentQualityLevel.LOW,
            bentNormals = false,
            ssctEnabled = false,
        )
    }
    val quality = when {
        profile.ssaoQuality == SsaoQuality.HIGH && viewQuality.ssaoQuality == FilamentQualityLevel.ULTRA -> FilamentQualityLevel.ULTRA
        profile.ssaoQuality == SsaoQuality.HIGH -> FilamentQualityLevel.HIGH
        profile.ssaoQuality == SsaoQuality.MEDIUM -> FilamentQualityLevel.MEDIUM
        else -> FilamentQualityLevel.LOW
    }
    val upsampling = if (profile.ssaoResolution < 1.0f) {
        FilamentQualityLevel.HIGH
    } else {
        FilamentQualityLevel.LOW
    }
    val bentNormals = profile.ssaoBentNormals && viewQuality.ssaoBentNormals
    val ssctEnabled = profile.ssaoSsctEnabled &&
        viewQuality.ssaoSsctEnabled &&
        deviceTier != DeviceTier.CONSTRAINED
    return ResolvedWorldViewSsaoOptions(
        enabled = true,
        resolution = profile.ssaoResolution,
        radius = profile.ssaoRadius,
        intensity = profile.ssaoIntensity,
        bilateralThreshold = profile.ssaoBilateralThreshold,
        quality = quality,
        upsampling = upsampling,
        bentNormals = bentNormals,
        ssctEnabled = ssctEnabled,
    )
}

/**
 * Pure-Kotlin helper returning the current [LegacyMaterialFetcher.completionVersion], or `0L` when
 * legacy material fetching is disabled (null fetcher).
 */
internal fun resolveLegacyMaterialCompletionVersion(
    legacyMaterialFetcher: LegacyMaterialFetcher?,
): Long = legacyMaterialFetcher?.completionVersion ?: 0L

/**
 * Pure-Kotlin helper reporting whether [legacyMaterialFetcher] has queued or in-flight requests.
 */
internal fun hasPendingLegacyMaterials(
    legacyMaterialFetcher: LegacyMaterialFetcher?,
): Boolean = (legacyMaterialFetcher?.pending ?: 0) > 0

/**
 * Pure-Kotlin teardown coordinator executed by [WorldRenderer.drainPendingTrim] under
 * [MemoryTrimTier.AGGRESSIVE]. Enforces unbind-before-release ordering across projector shadows,
 * mono/stereo water refraction, planar mirror reflections, and local reflection probes so
 * `FMaterialInstance::commit()` and `IndirectLight` never sample a retired Filament texture.
 */
internal inline fun runAggressiveOffscreenPassTeardown(
    unbindAndReleaseProjectorShadow: () -> Unit,
    unbindAndReleaseRefraction: () -> Unit,
    unbindPlanarMirror: () -> Unit,
    releasePlanarMirrorTarget: () -> Unit,
    hasActiveLocalProbe: Boolean,
    restoreOutdoorReflections: () -> Unit,
    hasAllocatedLocalProbeTargets: Boolean,
    releaseLocalProbeTargets: () -> Unit,
) {
    unbindAndReleaseProjectorShadow()
    unbindAndReleaseRefraction()
    unbindPlanarMirror()
    releasePlanarMirrorTarget()
    if (hasActiveLocalProbe) {
        restoreOutdoorReflections()
    }
    if (hasAllocatedLocalProbeTargets) {
        releaseLocalProbeTargets()
    }
}
