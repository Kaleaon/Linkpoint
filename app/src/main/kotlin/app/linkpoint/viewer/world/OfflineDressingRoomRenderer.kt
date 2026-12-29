package app.linkpoint.viewer.world

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BundledAnims
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentEngineWorkload
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.composeTrsMatrix
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.data.HydratedOfflineAvatar
import app.linkpoint.viewer.data.OutfitAppearanceSnapshot
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.filamat.MaterialBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin pre-flight decision for [OfflineDressingRoomRenderer] reusing
 * [RenderBackendProbe.evaluatePreFlight] so OpenGL ES 2.0 devices or broken Filament runtimes
 * fall back safely to 2D lookbook thumbnails without touching native JNI.
 */
internal data class DressingRoomPreFlightDecision(
    val activeBackend: RenderEngineBackend,
    val activeFilamentApi: FilamentBackendApi,
    val fallbackReason: RenderFallbackReason?,
) {
    val isFilamentSupported: Boolean
        get() = activeBackend == RenderEngineBackend.FILAMENT
}

internal fun evaluateDressingRoomPreFlight(
    vulkanCapability: VulkanCapabilityInfo,
    glesMajor: Int = 3,
    glesMinor: Int = 0,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): DressingRoomPreFlightDecision {
    val status = RenderBackendProbe.evaluatePreFlight(
        requested = requestedBackend,
        glesMajor = glesMajor,
        glesMinor = glesMinor,
        filamentApiPreference = filamentApiPreference,
        vulkanCapability = vulkanCapability,
        filamentInitError = filamentInitError,
    )
    return DressingRoomPreFlightDecision(
        activeBackend = status.activeBackend,
        activeFilamentApi = status.activeFilamentApi,
        fallbackReason = status.fallbackReason,
    )
}

internal fun evaluateDressingRoomPreFlight(
    context: Context,
    requestedBackend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    filamentApiPreference: FilamentGraphicsApi = FilamentGraphicsApi.AUTO,
    filamentInitError: Throwable? = FilamentRuntimeState.initError,
): DressingRoomPreFlightDecision {
    val (glesMajor, glesMinor) = RenderBackendProbe.detectDeviceGlEsVersion(context)
    val vulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(context, allowEglProbe = false)
    return evaluateDressingRoomPreFlight(
        vulkanCapability = vulkanCapability,
        glesMajor = glesMajor,
        glesMinor = glesMinor,
        requestedBackend = requestedBackend,
        filamentApiPreference = filamentApiPreference,
        filamentInitError = filamentInitError,
    )
}

/**
 * Pure-Kotlin touch-orbit and pinch-zoom camera state for the offline 3D dressing room.
 * Uses Second Life's Z-up world convention where the avatar stands at the origin facing `+X`.
 */
internal data class DressingRoomCameraState(
    val yawDeg: Float = DEFAULT_YAW_DEG,
    val pitchDeg: Float = DEFAULT_PITCH_DEG,
    val distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    val targetZ: Float = DEFAULT_TARGET_Z,
) {
    fun orbit(deltaX: Float, deltaY: Float): DressingRoomCameraState {
        val nextYaw = (yawDeg - deltaX * ORBIT_SENSITIVITY_DEG_PER_PX) % 360f
        val nextPitch = (pitchDeg + deltaY * ORBIT_SENSITIVITY_DEG_PER_PX).coerceIn(MIN_PITCH_DEG, MAX_PITCH_DEG)
        return copy(yawDeg = nextYaw, pitchDeg = nextPitch)
    }

    fun zoom(scaleFactor: Float): DressingRoomCameraState {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return this
        val nextDistance = (distanceMeters / scaleFactor).coerceIn(MIN_DISTANCE_METERS, MAX_DISTANCE_METERS)
        return copy(distanceMeters = nextDistance)
    }

    fun eyePosition(): Vec3 {
        val yawRad = Math.toRadians(yawDeg.toDouble())
        val pitchRad = Math.toRadians(pitchDeg.toDouble())
        val horiz = distanceMeters * cos(pitchRad)
        val ex = (horiz * cos(yawRad)).toFloat()
        val ey = (horiz * sin(yawRad)).toFloat()
        val ez = targetZ + (distanceMeters * sin(pitchRad)).toFloat()
        return Vec3(ex, ey, ez)
    }

    fun targetPosition(): Vec3 = Vec3(0f, 0f, targetZ)

    companion object {
        const val DEFAULT_YAW_DEG: Float = 0f
        const val DEFAULT_PITCH_DEG: Float = 8f
        const val DEFAULT_DISTANCE_METERS: Float = 2.6f
        const val DEFAULT_TARGET_Z: Float = 0.08f
        const val MIN_PITCH_DEG: Float = -40f
        const val MAX_PITCH_DEG: Float = 60f
        const val MIN_DISTANCE_METERS: Float = 0.85f
        const val MAX_DISTANCE_METERS: Float = 5.0f
        const val ORBIT_SENSITIVITY_DEG_PER_PX: Float = 0.35f

        fun reset(): DressingRoomCameraState = DressingRoomCameraState()
    }
}

/**
 * Quick pose presets available in the offline 3D dressing room, backed by [AvatarPoser.BUILT_IN_PRESETS].
 */
internal enum class DressingRoomPosePreset(val poserPresetId: String?) {
    NEUTRAL(null),
    RELAXED("relaxed"),
    WAVE("wave"),
    HEROIC("heroic"),
    EDITORIAL("editorial"),
    ;

    fun resolveBoneOverrides(): Map<String, Quat> {
        val presetId = poserPresetId ?: return emptyMap()
        val preset = AvatarPoser.BUILT_IN_PRESETS.firstOrNull { it.id == presetId } ?: return emptyMap()
        val out = LinkedHashMap<String, Quat>(preset.rotations.size)
        for ((boneName, rotDeg) in preset.rotations) {
            out[boneName] = rotDeg.toQuat()
        }
        return out
    }
}

/**
 * Three-point studio lighting presets (key, fill, rim directional lights + ambient SH + backdrop)
 * for inspecting outfits offline without live region EEP data.
 */
internal enum class DressingRoomLightingPreset(
    val keyDirection: FloatArray,
    val keyColor: FloatArray,
    val keyIntensity: Float,
    val fillDirection: FloatArray,
    val fillColor: FloatArray,
    val fillIntensity: Float,
    val rimDirection: FloatArray,
    val rimColor: FloatArray,
    val rimIntensity: Float,
    val ambientSh: FloatArray,
    val backdropRgba: FloatArray,
) {
    SOFT_STUDIO(
        keyDirection = normalizeStudioVec(-0.55f, -0.45f, -0.70f),
        keyColor = floatArrayOf(1.00f, 0.98f, 0.95f),
        keyIntensity = 95_000f,
        fillDirection = normalizeStudioVec(-0.40f, 0.75f, -0.52f),
        fillColor = floatArrayOf(0.82f, 0.89f, 1.00f),
        fillIntensity = 38_000f,
        rimDirection = normalizeStudioVec(0.75f, 0.20f, -0.62f),
        rimColor = floatArrayOf(0.92f, 0.96f, 1.00f),
        rimIntensity = 52_000f,
        ambientSh = floatArrayOf(0.42f, 0.44f, 0.48f),
        backdropRgba = floatArrayOf(0.11f, 0.13f, 0.17f, 1.0f),
    ),
    WARM_PORTRAIT(
        keyDirection = normalizeStudioVec(-0.60f, -0.50f, -0.62f),
        keyColor = floatArrayOf(1.00f, 0.88f, 0.74f),
        keyIntensity = 105_000f,
        fillDirection = normalizeStudioVec(-0.35f, 0.70f, -0.62f),
        fillColor = floatArrayOf(0.95f, 0.86f, 0.80f),
        fillIntensity = 34_000f,
        rimDirection = normalizeStudioVec(0.70f, -0.30f, -0.64f),
        rimColor = floatArrayOf(1.00f, 0.78f, 0.56f),
        rimIntensity = 60_000f,
        ambientSh = floatArrayOf(0.45f, 0.39f, 0.34f),
        backdropRgba = floatArrayOf(0.16f, 0.12f, 0.11f, 1.0f),
    ),
    RIM_DRAMA(
        keyDirection = normalizeStudioVec(-0.45f, -0.70f, -0.55f),
        keyColor = floatArrayOf(0.95f, 0.97f, 1.00f),
        keyIntensity = 85_000f,
        fillDirection = normalizeStudioVec(-0.30f, 0.80f, -0.50f),
        fillColor = floatArrayOf(0.45f, 0.58f, 0.82f),
        fillIntensity = 20_000f,
        rimDirection = normalizeStudioVec(0.82f, 0.25f, -0.51f),
        rimColor = floatArrayOf(0.70f, 0.86f, 1.00f),
        rimIntensity = 92_000f,
        ambientSh = floatArrayOf(0.24f, 0.28f, 0.36f),
        backdropRgba = floatArrayOf(0.06f, 0.08f, 0.12f, 1.0f),
    ),
    NEUTRAL_DAYLIGHT(
        keyDirection = normalizeStudioVec(-0.50f, -0.35f, -0.79f),
        keyColor = floatArrayOf(1.00f, 1.00f, 1.00f),
        keyIntensity = 110_000f,
        fillDirection = normalizeStudioVec(-0.45f, 0.65f, -0.61f),
        fillColor = floatArrayOf(0.94f, 0.96f, 1.00f),
        fillIntensity = 48_000f,
        rimDirection = normalizeStudioVec(0.72f, 0.15f, -0.68f),
        rimColor = floatArrayOf(0.98f, 0.99f, 1.00f),
        rimIntensity = 40_000f,
        ambientSh = floatArrayOf(0.50f, 0.52f, 0.55f),
        backdropRgba = floatArrayOf(0.18f, 0.20f, 0.23f, 1.0f),
    ),
}

private fun normalizeStudioVec(x: Float, y: Float, z: Float): FloatArray {
    val len = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-6f)
    return floatArrayOf(x / len, y / len, z / len)
}

/**
 * Audit summary of cached vs. missing/evicted disk assets for an [OutfitAppearanceSnapshot].
 */
internal data class DressingRoomAssetAudit(
    val totalMeshes: Int = 0,
    val cachedMeshes: Int = 0,
    val totalTextures: Int = 0,
    val cachedTextures: Int = 0,
    val totalMaterials: Int = 0,
    val cachedMaterials: Int = 0,
) {
    val missingMeshes: Int get() = (totalMeshes - cachedMeshes).coerceAtLeast(0)
    val missingTextures: Int get() = (totalTextures - cachedTextures).coerceAtLeast(0)
    val missingMaterials: Int get() = (totalMaterials - cachedMaterials).coerceAtLeast(0)
    val totalReferenced: Int get() = totalMeshes + totalTextures + totalMaterials
    val totalCached: Int get() = cachedMeshes + cachedTextures + cachedMaterials
    val totalMissing: Int get() = missingMeshes + missingTextures + missingMaterials
    val hasMissingAssets: Boolean get() = totalMissing > 0
}

/**
 * Decoded offline assets resolved purely from [AssetCacheManager] buckets for one outfit snapshot.
 */
internal data class OfflineDecodedOutfitAssets(
    val audit: DressingRoomAssetAudit,
    val meshes: Map<UUID, LlMesh.Decoded>,
    val materials: Map<UUID, GltfMaterial>,
    val textures: Map<UUID, TextureData>,
)

/**
 * Strictly offline, read-only asset resolver that reads meshes, `.anim` keyframes, textures, and
 * glTF PBR materials from [AssetCacheManager] per-grid buckets without touching any network socket.
 */
internal object OfflineDressingRoomAssetLoader {
    const val MAX_OFFLINE_TEXTURE_DIM: Int = 512

    fun auditSnapshot(
        snapshot: OutfitAppearanceSnapshot,
        gridKey: String,
        assetCacheManager: AssetCacheManager,
    ): DressingRoomAssetAudit {
        val effectiveGrid = snapshot.gridKey.ifBlank { gridKey }
        val refs = snapshot.referencedAssets()
        var cachedMeshes = 0
        for (id in refs.meshIds) {
            if (assetCacheManager.hasCachedEntryForGrid(effectiveGrid, CacheBucket.MESHES_ASSETS, "mesh_$id")) {
                cachedMeshes++
            }
        }
        var cachedMaterials = 0
        val extraPbrTextureIds = LinkedHashSet<UUID>()
        for (id in refs.materialIds) {
            val bytes = assetCacheManager.readCachedBytesForGrid(effectiveGrid, CacheBucket.GLTF_ASSETS, "mat_$id")
            if (bytes != null) {
                cachedMaterials++
                runCatching { GltfMaterial.parseAsset(bytes) }.getOrNull()?.let { mat ->
                    extraPbrTextureIds.addAll(mat.textures.values)
                }
            }
        }
        val allTextureIds = LinkedHashSet<UUID>(refs.textureIds.size + extraPbrTextureIds.size).apply {
            addAll(refs.textureIds)
            addAll(extraPbrTextureIds)
        }
        var cachedTextures = 0
        for (id in allTextureIds) {
            if (assetCacheManager.hasCachedEntryForGrid(effectiveGrid, CacheBucket.TEXTURES, "tex_$id")) {
                cachedTextures++
            }
        }
        return DressingRoomAssetAudit(
            totalMeshes = refs.meshIds.size,
            cachedMeshes = cachedMeshes,
            totalTextures = allTextureIds.size,
            cachedTextures = cachedTextures,
            totalMaterials = refs.materialIds.size,
            cachedMaterials = cachedMaterials,
        )
    }

    fun loadDecodedAssets(
        snapshot: OutfitAppearanceSnapshot,
        gridKey: String,
        assetCacheManager: AssetCacheManager,
        maxTextureDim: Int = MAX_OFFLINE_TEXTURE_DIM,
    ): OfflineDecodedOutfitAssets {
        val effectiveGrid = snapshot.gridKey.ifBlank { gridKey }
        val refs = snapshot.referencedAssets()
        val meshes = LinkedHashMap<UUID, LlMesh.Decoded>()
        for (id in refs.meshIds) {
            val bytes = assetCacheManager.readCachedBytesForGrid(effectiveGrid, CacheBucket.MESHES_ASSETS, "mesh_$id")
                ?: continue
            runCatching { LlMesh.decode(bytes) }.getOrNull()?.let { decoded ->
                meshes[id] = decoded
            }
        }

        val materials = LinkedHashMap<UUID, GltfMaterial>()
        val extraPbrTextureIds = LinkedHashSet<UUID>()
        for (id in refs.materialIds) {
            val bytes = assetCacheManager.readCachedBytesForGrid(effectiveGrid, CacheBucket.GLTF_ASSETS, "mat_$id")
                ?: continue
            runCatching { GltfMaterial.parseAsset(bytes) }.getOrNull()?.let { mat ->
                materials[id] = mat
                extraPbrTextureIds.addAll(mat.textures.values)
            }
        }

        val allTextureIds = LinkedHashSet<UUID>(refs.textureIds.size + extraPbrTextureIds.size).apply {
            addAll(refs.textureIds)
            addAll(extraPbrTextureIds)
        }
        val textures = LinkedHashMap<UUID, TextureData>()
        val targetMax = maxTextureDim.coerceAtLeast(64)
        for (id in allTextureIds) {
            val bytes = assetCacheManager.readCachedBytesForGrid(effectiveGrid, CacheBucket.TEXTURES, "tex_$id")
                ?: continue
            val decoded = runCatching {
                val img = J2kDecoder.decode(bytes)
                val sized = TextureOps.downsampleToMaxDimension(img, targetMax)
                val topDown = TextureOps.toTopDownRgba(sized)
                TextureData(
                    width = sized.width,
                    height = sized.height,
                    hasAlpha = topDown.hasAlpha,
                    levels = listOf(topDown.rgba),
                    isTopDown = true,
                )
            }.getOrNull() ?: continue
            textures[id] = decoded
        }

        val audit = DressingRoomAssetAudit(
            totalMeshes = refs.meshIds.size,
            cachedMeshes = meshes.size,
            totalTextures = allTextureIds.size,
            cachedTextures = textures.size,
            totalMaterials = refs.materialIds.size,
            cachedMaterials = materials.size,
        )
        return OfflineDecodedOutfitAssets(
            audit = audit,
            meshes = meshes,
            materials = materials,
            textures = textures,
        )
    }

    /** Resolves an `.anim` asset from [BundledAnims] or local `MESHES_ASSETS` disk cache only. */
    fun hasCachedAnimation(
        animId: UUID,
        gridKey: String,
        assetCacheManager: AssetCacheManager,
    ): Boolean = BundledAnims.contains(animId) ||
        assetCacheManager.hasCachedEntryForGrid(gridKey, CacheBucket.MESHES_ASSETS, "anim_$animId")
}

/**
 * Lightweight standalone Filament 3D renderer for the Offline Companion Hub dressing room.
 *
 * Modeled on [PlanetRenderer]:
 * - Creates its own memory-budgeted Filament [Engine] via [FilamentEngineConfigFactory] with
 *   [FilamentEngineWorkload.DRESSING_ROOM] and software OpenGL ES hardening flags.
 * - Populates an isolated offline [SceneStore] from [OutfitAppearanceSnapshot], resolves cached
 *   meshes, textures, and glTF PBR materials solely from [AssetCacheManager], and drives skeletal
 *   skinning, `VisualParams` morphs, `selfPoserOverrides`, and BoM slot hiding via [AvatarRenderer].
 * - Releases every native Filament resource deterministically in [destroy].
 */
internal class OfflineDressingRoomRenderer(
    private val context: Context,
    private val snapshot: OutfitAppearanceSnapshot,
    private val gridKey: String,
    private val assetCacheManager: AssetCacheManager,
    private val deviceTier: DeviceTier,
    private val memoryBudgetProfile: MemoryBudgetProfile,
    requestedFilamentApi: FilamentBackendApi = FilamentBackendApi.OPENGL_ES,
    private val onAssetsLoaded: (DressingRoomAssetAudit) -> Unit = {},
) : SurfaceHolder.Callback,
    Choreographer.FrameCallback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var started = false

    @Volatile
    private var destroyed = false

    @Volatile
    private var cameraState: DressingRoomCameraState = DressingRoomCameraState.reset()

    @Volatile
    private var posePreset: DressingRoomPosePreset = DressingRoomPosePreset.NEUTRAL

    @Volatile
    private var lightingPreset: DressingRoomLightingPreset = DressingRoomLightingPreset.SOFT_STUDIO

    @Volatile
    private var poseDirty: Boolean = true

    @Volatile
    private var lightingDirty: Boolean = true

    @Volatile
    private var sceneDirty: Boolean = false

    private val engineInitResult: FilamentEngineInitResult<Engine> = createFilamentEngineWithFallback(
        requestedApi = requestedFilamentApi,
        createEngine = { api ->
            FilamentEngineConfigFactory.createEngine(
                api = api,
                deviceTier = deviceTier,
                memoryBudgetProfile = memoryBudgetProfile,
                workload = FilamentEngineWorkload.DRESSING_ROOM,
                isSoftwareOpenGlEs = api == FilamentBackendApi.OPENGL_ES &&
                    !RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context, allowEglProbe = false),
            )
        },
        onVulkanInitFailed = { t ->
            Log.w(TAG, "Filament Vulkan init failed in OfflineDressingRoomRenderer; falling back to OpenGL ES", t)
        },
    )
    private val engine: Engine = engineInitResult.engine
    val activeFilamentApi: FilamentBackendApi = engineInitResult.activeApi

    private val postProcessingSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context, allowEglProbe = false)

    private val offlineScene = SceneStore()
    private val hydrated: HydratedOfflineAvatar = snapshot.hydrateIntoScene(offlineScene)
    private val avatarRenderer = AvatarRenderer(engine = engine, animFetcher = null, sharedPool = null)

    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var cameraEntity: Int = 0
    private var camera: Camera? = null
    private var materials: Materials? = null
    private var colorGrading: ColorGrading? = null
    private var indirectLight: IndirectLight? = null
    private var skybox: Skybox? = null
    private var keyLightEntity: Int = 0
    private var fillLightEntity: Int = 0
    private var rimLightEntity: Int = 0

    private val uploadedTextures = LinkedHashMap<UUID, Texture>()
    private val drawnEntities = ArrayList<Int>()
    private val drawnFaces = ArrayList<GpuFace>()

    @Volatile
    private var decodedAssets: OfflineDecodedOutfitAssets? = null
    private var loadJob: Job? = null

    @Volatile
    private var attachedSurface: SurfaceView? = null
    private var attachedHolder: SurfaceHolder? = null
    private var width: Int = 1
    private var height: Int = 1
    private var lastFrameNs: Long = 0L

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
            val _ = mainHandler.postDelayed(pendingSwapChainDrainRunnable, delayMs)
        },
        cancelDeferredDrain = {
            mainHandler.removeCallbacks(pendingSwapChainDrainRunnable)
        },
    )

    init {
        val targetApi = if (activeFilamentApi == FilamentBackendApi.VULKAN) {
            MaterialBuilder.TargetApi.VULKAN
        } else {
            MaterialBuilder.TargetApi.OPENGL
        }
        renderer = engine.createRenderer()
        scene = engine.createScene()
        view = engine.createView()
        cameraEntity = EntityManager.get().create()
        camera = engine.createCamera(cameraEntity)
        materials = Materials(
            engine = engine,
            context = context,
            deferOptionalMaterials = true,
            targetApi = targetApi,
            deviceTier = deviceTier,
        )
        view?.apply {
            this.scene = this@OfflineDressingRoomRenderer.scene
            this.camera = this@OfflineDressingRoomRenderer.camera
            isPostProcessingEnabled = postProcessingSupported
            if (postProcessingSupported) {
                colorGrading = ColorGrading.Builder()
                    .toneMapper(ToneMapper.ACES())
                    .build(engine)
                this.colorGrading = this@OfflineDressingRoomRenderer.colorGrading
            }
            antiAliasing = if (postProcessingSupported && deviceTier != DeviceTier.CONSTRAINED) {
                View.AntiAliasing.FXAA
            } else {
                View.AntiAliasing.NONE
            }
        }
        applyStudioLighting(lightingPreset)
        avatarRenderer.selfPoserOverrides = posePreset.resolveBoneOverrides()
        startOfflineAssetLoad()
    }

    private fun startOfflineAssetLoad() {
        loadJob?.cancel()
        loadJob = loadScope.launch {
            val loaded = OfflineDressingRoomAssetLoader.loadDecodedAssets(
                snapshot = snapshot,
                gridKey = gridKey,
                assetCacheManager = assetCacheManager,
            )
            withContext(Dispatchers.Main) {
                if (destroyed) return@withContext
                decodedAssets = loaded
                uploadCachedTextures(loaded.textures)
                registerRiggedJointOverrides(loaded.meshes)
                sceneDirty = true
                onAssetsLoaded(loaded.audit)
            }
        }
    }

    fun attach(surfaceView: SurfaceView) {
        if (destroyed) return
        if (attachedSurface === surfaceView) return
        attachedHolder?.removeCallback(this)
        attachedSurface = surfaceView
        val holder = surfaceView.holder
        attachedHolder = holder
        holder.addCallback(this)
        val surface = holder.surface
        if (surface != null && surface.isValid) {
            width = surfaceView.width.coerceAtLeast(1)
            height = surfaceView.height.coerceAtLeast(1)
            recreateSwapChain(holder)
        }
        if (!started) {
            started = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun updateCamera(next: DressingRoomCameraState) {
        cameraState = next
    }

    fun setPosePreset(preset: DressingRoomPosePreset) {
        if (posePreset == preset) return
        posePreset = preset
        avatarRenderer.selfPoserOverrides = preset.resolveBoneOverrides()
        poseDirty = true
    }

    fun setLightingPreset(preset: DressingRoomLightingPreset) {
        if (lightingPreset == preset) return
        lightingPreset = preset
        lightingDirty = true
    }

    /**
     * Captures a portrait [Bitmap] from the active 3D [SurfaceView] via [PixelCopy] without
     * blocking the main thread. Invokes [onResult] with `null` if the surface is not ready.
     */
    fun capturePortraitBitmap(onResult: (Bitmap?) -> Unit) {
        val surfaceView = attachedSurface
        val surface = surfaceView?.holder?.surface
        if (destroyed || surfaceView == null || surface == null || !surface.isValid || width <= 1 || height <= 1) {
            onResult(null)
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            onResult(null)
            return
        }
        runCatching {
            PixelCopy.request(
                surfaceView,
                bitmap,
                { code ->
                    if (code == PixelCopy.SUCCESS) {
                        onResult(bitmap)
                    } else {
                        bitmap.recycle()
                        onResult(null)
                    }
                },
                mainHandler,
            )
        }.onFailure {
            bitmap.recycle()
            onResult(null)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed) return
        recreateSwapChain(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        view?.viewport = Viewport(0, 0, this.width, this.height)
        updateProjection()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        swapChainCoordinator.onSurfaceDestroyed()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (destroyed || !started) return
        Choreographer.getInstance().postFrameCallback(this)
        val sc = swapChainCoordinator.windowSwapChain ?: return
        val r = renderer ?: return
        val v = view ?: return

        val dt = if (lastFrameNs == 0L) {
            1f / 60f
        } else {
            ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        }
        lastFrameNs = frameTimeNanos

        if (lightingDirty) {
            lightingDirty = false
            applyStudioLighting(lightingPreset)
        }
        if (poseDirty || sceneDirty) {
            val loaded = decodedAssets
            avatarRenderer.updatePoses(
                scene = offlineScene,
                dt = dt,
                nowNanos = frameTimeNanos,
                ownAvatarId = hydrated.avatarFullId,
                cameraPos = cameraState.eyePosition(),
                readyAttachmentIds = hydrated.attachmentLocalIds.toSet(),
                pbrResolver = { obj, faceIdx -> resolveAttachmentPbr(obj, faceIdx, loaded) },
            )
            rebuildAvatarAndAttachments(loaded)
            poseDirty = false
            sceneDirty = false
        }

        updateCameraTransform()
        if (r.beginFrame(sc, frameTimeNanos)) {
            r.render(v)
            r.endFrame()
        }
    }

    private fun recreateSwapChain(holder: SurfaceHolder) {
        val surface = holder.surface ?: return
        if (!surface.isValid) return
        val _ = swapChainCoordinator.onSurfaceCreated { engine.createSwapChain(surface) }
        view?.viewport = Viewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        updateProjection()
    }

    private fun updateProjection() {
        val aspect = width.toDouble() / height.coerceAtLeast(1).toDouble()
        camera?.setProjection(38.0, aspect, 0.1, 25.0, Camera.Fov.VERTICAL)
    }

    private fun updateCameraTransform() {
        val eye = cameraState.eyePosition()
        val target = cameraState.targetPosition()
        camera?.lookAt(
            eye.x.toDouble(),
            eye.y.toDouble(),
            eye.z.toDouble(),
            target.x.toDouble(),
            target.y.toDouble(),
            target.z.toDouble(),
            0.0,
            0.0,
            1.0,
        )
    }

    private fun applyStudioLighting(preset: DressingRoomLightingPreset) {
        val sc = scene ?: return
        destroyLights(sc)

        val em = EntityManager.get()
        keyLightEntity = em.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(preset.keyColor[0], preset.keyColor[1], preset.keyColor[2])
            .intensity(preset.keyIntensity)
            .direction(preset.keyDirection[0], preset.keyDirection[1], preset.keyDirection[2])
            .castShadows(false)
            .build(engine, keyLightEntity)
        sc.addEntity(keyLightEntity)

        fillLightEntity = em.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(preset.fillColor[0], preset.fillColor[1], preset.fillColor[2])
            .intensity(preset.fillIntensity)
            .direction(preset.fillDirection[0], preset.fillDirection[1], preset.fillDirection[2])
            .castShadows(false)
            .build(engine, fillLightEntity)
        sc.addEntity(fillLightEntity)

        rimLightEntity = em.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(preset.rimColor[0], preset.rimColor[1], preset.rimColor[2])
            .intensity(preset.rimIntensity)
            .direction(preset.rimDirection[0], preset.rimDirection[1], preset.rimDirection[2])
            .castShadows(false)
            .build(engine, rimLightEntity)
        sc.addEntity(rimLightEntity)

        indirectLight = IndirectLight.Builder()
            .irradiance(1, preset.ambientSh)
            .intensity(28_000f)
            .build(engine)
        sc.indirectLight = indirectLight

        skybox = Skybox.Builder()
            .color(
                preset.backdropRgba[0],
                preset.backdropRgba[1],
                preset.backdropRgba[2],
                preset.backdropRgba[3],
            )
            .build(engine)
        sc.skybox = skybox

        materials?.relight(
            Lighting(
                lightDir = floatArrayOf(-preset.keyDirection[0], -preset.keyDirection[1], -preset.keyDirection[2]),
                lightColor = preset.keyColor,
                ambient = preset.ambientSh,
            ),
        )
    }

    private fun destroyLights(sc: Scene) {
        val em = EntityManager.get()
        for (entity in intArrayOf(keyLightEntity, fillLightEntity, rimLightEntity)) {
            if (entity != 0) {
                sc.remove(entity)
                engine.destroyEntity(entity)
                em.destroy(entity)
            }
        }
        keyLightEntity = 0
        fillLightEntity = 0
        rimLightEntity = 0
        sc.indirectLight = null
        indirectLight?.let { engine.destroyIndirectLight(it) }
        indirectLight = null
        sc.skybox = null
        skybox?.let { engine.destroySkybox(it) }
        skybox = null
    }

    private fun uploadCachedTextures(decoded: Map<UUID, TextureData>) {
        if (decoded.isEmpty()) return
        val useSrgb = runCatching {
            Texture.isTextureFormatSupported(engine, Texture.InternalFormat.SRGB8_A8)
        }.getOrDefault(false)
        val internalFormat = if (useSrgb) Texture.InternalFormat.SRGB8_A8 else Texture.InternalFormat.RGBA8

        for ((id, texData) in decoded) {
            if (id in uploadedTextures) continue
            val rgba = texData.levels.firstOrNull() ?: continue
            if (texData.width <= 0 || texData.height <= 0 || rgba.isEmpty()) continue
            val _ = runCatching {
                val tex = Texture.Builder()
                    .width(texData.width)
                    .height(texData.height)
                    .levels(1)
                    .sampler(Texture.Sampler.SAMPLER_2D)
                    .format(internalFormat)
                    .build(engine)
                val buf = ByteBuffer.allocateDirect(rgba.size).apply {
                    put(rgba)
                    flip()
                }
                tex.uploadImage(engine, 0, buf, Texture.Format.RGBA, Texture.Type.UBYTE)
                uploadedTextures[id] = tex
            }
        }
    }

    private fun registerRiggedJointOverrides(meshes: Map<UUID, LlMesh.Decoded>) {
        if (meshes.isEmpty()) return
        val skins = ArrayList<LlMesh.MeshSkin>()
        for (localId in hydrated.attachmentLocalIds) {
            val obj = offlineScene.get(localId) ?: continue
            val sculpt = obj.sculpt ?: continue
            if (sculpt.kind != SculptKind.MESH) continue
            val skin = meshes[sculpt.assetId]?.skin ?: continue
            val _ = skins.add(skin)
        }
        if (skins.isNotEmpty()) {
            avatarRenderer.updateJointOverrides(
                avatarSkins = mapOf(hydrated.avatarLocalId to skins),
                animeshSkins = emptyMap(),
            )
        }
    }

    private fun resolveAttachmentPbr(
        obj: SimObject,
        faceIdx: Int,
        loaded: OfflineDecodedOutfitAssets?,
    ): ResolvedPbr? {
        val matId = obj.materialIds.getOrNull(faceIdx) ?: return null
        if (matId == FaceAppearance.NULL_ID) return null
        val gltf = loaded?.materials?.get(matId) ?: return null
        return ResolvedPbr.resolve(gltf, null)
    }

    private fun clearDrawnScene() {
        val sc = scene
        val em = EntityManager.get()
        for (e in drawnEntities) {
            sc?.remove(e)
            engine.destroyEntity(e)
            em.destroy(e)
        }
        drawnEntities.clear()
        for (f in drawnFaces) {
            f.destroy(engine)
        }
        drawnFaces.clear()
    }

    private fun rebuildAvatarAndAttachments(loaded: OfflineDecodedOutfitAssets?) {
        val sc = scene ?: return
        val mats = materials ?: return
        clearDrawnScene()

        val avatarObj = offlineScene.get(hydrated.avatarLocalId) ?: return
        val appearance = offlineScene.avatarAppearance(hydrated.avatarFullId)
        val fallbackScaleZ = avatarObj.scale.z.takeIf { it > 0.2f } ?: DEFAULT_AVATAR_HEIGHT
        val lighting = Lighting(
            lightDir = floatArrayOf(
                -lightingPreset.keyDirection[0],
                -lightingPreset.keyDirection[1],
                -lightingPreset.keyDirection[2],
            ),
            lightColor = lightingPreset.keyColor,
            ambient = lightingPreset.ambientSh,
        )

        val _ = avatarRenderer.refreshHiddenClassicSlots(
            scene = offlineScene,
            readyAttachmentIds = hydrated.attachmentLocalIds.toSet(),
            pbrResolver = { obj, faceIdx -> resolveAttachmentPbr(obj, faceIdx, loaded) },
        )

        // 1. Classic system avatar body faces (respecting BoM classic-slot hiding).
        val bodyFaces = avatarRenderer.buildAvatarBodyFaces(hydrated.avatarLocalId, fallbackScaleZ)
        val bodyTransform = composeTrsMatrix(Vec3.ZERO, Quat.IDENTITY, 1f)
        bodyFaces.forEachIndexed { faceIdx, gpuFace ->
            val bakedSlot = AvatarBodyMesh.FACE_TO_BAKED_SLOT.getOrNull(faceIdx)
            if (bakedSlot != null && avatarRenderer.isClassicSlotHidden(hydrated.avatarLocalId, bakedSlot)) {
                gpuFace.destroy(engine)
                return@forEachIndexed
            }
            val texId = bakedSlot?.let { slot ->
                snapshot.bakedSlotTextures[slot]
                    ?: AvatarAppearanceResolver.bakedTextureFor(slot, appearance, avatarObj.textures)
            }
            val gpuTex = texId?.let { uploadedTextures[it] }
            val mi = mats.face(
                app = DEFAULT_FACE_APPEARANCE,
                texture = gpuTex,
                blend = false,
                light = lighting,
                doubleSided = false,
            )
            addRenderableFace(sc, gpuFace, mi, bodyTransform)
        }

        // 2. Worn rigged and static mesh / prim attachments.
        for (attLocalId in hydrated.attachmentLocalIds) {
            val obj = offlineScene.get(attLocalId) ?: continue
            val sculpt = obj.sculpt
            val decodedMesh = if (sculpt != null && sculpt.kind == SculptKind.MESH) {
                loaded?.meshes?.get(sculpt.assetId)
            } else {
                null
            }
            if (sculpt != null && sculpt.kind == SculptKind.MESH && decodedMesh == null) {
                // Missing/evicted mesh asset: skip gracefully without crashing.
                continue
            }

            val isRigged = decodedMesh?.skin != null && decodedMesh.faces.any { it.isRigged }
            val gpuFaces: List<GpuFace> = when {
                isRigged -> {
                    avatarRenderer.buildRiggedFaces(
                        ownerLocalId = hydrated.avatarLocalId,
                        isAnimesh = false,
                        decoded = decodedMesh,
                        fallbackScaleZ = fallbackScaleZ,
                    ).orEmpty()
                }

                decodedMesh != null -> {
                    decodedMesh.faces.map { Geometry.upload(engine, it) }
                }

                else -> {
                    PrimVolume.build(obj.params).faces.map { Geometry.upload(engine, it) }
                }
            }
            if (gpuFaces.isEmpty()) continue

            val transform = if (isRigged) {
                composeTrsMatrix(Vec3.ZERO, Quat.IDENTITY, 1f)
            } else {
                val attachRoot = if (obj.parentId == hydrated.avatarLocalId) {
                    obj
                } else {
                    offlineScene.get(obj.parentId) ?: obj
                }
                val resolved = avatarRenderer.attachmentWorldTransform(
                    avatar = avatarObj,
                    avatarWorldPos = Vec3.ZERO,
                    avatarWorldRot = Quat.IDENTITY,
                    attachRoot = attachRoot,
                    member = obj,
                    scene = offlineScene,
                    isRigged = false,
                )
                val pos = resolved?.first ?: obj.position
                val rot = resolved?.second ?: obj.rotation
                val scl = resolved?.third ?: obj.scale
                composeTrsMatrix(pos, rot, scl.x, scl.y, scl.z)
            }

            gpuFaces.forEachIndexed { faceIdx, gpuFace ->
                val faceApp = obj.textures?.face(faceIdx) ?: DEFAULT_FACE_APPEARANCE
                val pbr = resolveAttachmentPbr(obj, faceIdx, loaded)
                val resolvedTex = AvatarAppearanceResolver.resolveTexture(
                    id = pbr?.textures?.get(TextureSlot.BASE_COLOR) ?: faceApp.textureId,
                    state = appearance,
                    avatarObjectTextures = avatarObj.textures,
                )
                if (resolvedTex.isInvisible) {
                    gpuFace.destroy(engine)
                    return@forEachIndexed
                }
                val baseTex = resolvedTex.textureId?.let { uploadedTextures[it] }
                val normalTex = pbr?.textures?.get(TextureSlot.NORMAL)?.let { uploadedTextures[it] }
                val mrTex = pbr?.textures?.get(TextureSlot.METALLIC_ROUGHNESS)?.let { uploadedTextures[it] }
                val emissiveTex = pbr?.textures?.get(TextureSlot.EMISSIVE)?.let { uploadedTextures[it] }
                val alpha = faceApp.color.getOrElse(3) { 1f }
                val blend = alpha < 0.99f
                val mi = if (pbr != null && (normalTex != null || mrTex != null || emissiveTex != null)) {
                    mats.faceLit(
                        app = faceApp,
                        texture = baseTex,
                        pbr = pbr,
                        khr = pbr.transforms[TextureSlot.BASE_COLOR],
                        normalTexture = normalTex,
                        normalKhr = pbr.transforms[TextureSlot.NORMAL],
                        mrTexture = mrTex,
                        mrKhr = pbr.transforms[TextureSlot.METALLIC_ROUGHNESS],
                        emissiveTexture = emissiveTex,
                        emissiveKhr = pbr.transforms[TextureSlot.EMISSIVE],
                    )
                } else {
                    mats.face(
                        app = faceApp,
                        texture = baseTex,
                        blend = blend,
                        light = lighting,
                        doubleSided = pbr?.doubleSided ?: false,
                        pbr = pbr,
                        khr = pbr?.transforms?.get(TextureSlot.BASE_COLOR),
                    )
                }
                addRenderableFace(sc, gpuFace, mi, transform)
            }
        }
    }

    private fun addRenderableFace(
        sc: Scene,
        gpuFace: GpuFace,
        mi: com.google.android.filament.MaterialInstance,
        transform: FloatArray,
    ) {
        val entity = EntityManager.get().create()
        val bounds = Box(0f, 0f, 0f, 2f, 2f, 2f)
        RenderableManager.Builder(1)
            .boundingBox(bounds)
            .geometry(
                0,
                RenderableManager.PrimitiveType.TRIANGLES,
                gpuFace.vb,
                gpuFace.ib,
                gpuFace.indexOffset,
                gpuFace.indexCount,
            )
            .material(0, mi)
            .culling(false)
            .castShadows(false)
            .receiveShadows(false)
            .build(engine, entity)
        val tm = engine.transformManager
        val ti = tm.getInstance(entity)
        if (ti != 0) {
            tm.setTransform(ti, transform)
        }
        sc.addEntity(entity)
        val _ = drawnEntities.add(entity)
        val _ = drawnFaces.add(gpuFace)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        started = false
        loadJob?.cancel()
        loadJob = null
        loadScope.cancel()
        Choreographer.getInstance().removeFrameCallback(this)
        mainHandler.removeCallbacks(pendingSwapChainDrainRunnable)
        attachedHolder?.removeCallback(this)
        attachedHolder = null
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null
        val _ = engine.flushAndWait(SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS)
        clearDrawnScene()
        scene?.let { destroyLights(it) }
        view?.colorGrading = null
        colorGrading?.let { engine.destroyColorGrading(it) }
        colorGrading = null
        materials?.destroy()
        materials = null
        for (tex in uploadedTextures.values) {
            engine.destroyTexture(tex)
        }
        uploadedTextures.clear()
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
        private const val TAG = "OfflineDressingRoom"
        private const val DEFAULT_AVATAR_HEIGHT = 1.8f
        private val DEFAULT_FACE_APPEARANCE = FaceAppearance(
            textureId = FaceAppearance.NULL_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
    }
}
