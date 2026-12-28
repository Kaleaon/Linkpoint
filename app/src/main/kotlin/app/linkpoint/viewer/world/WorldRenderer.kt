package app.linkpoint.viewer.world

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import app.linkpoint.core.env.UnderwaterCaustics
import app.linkpoint.core.env.UnderwaterCausticsConfig
import app.linkpoint.core.env.UnderwaterCausticsPolicy
import app.linkpoint.core.env.WaterRipplePolicy
import app.linkpoint.core.env.WaterRippleTierConfig
import app.linkpoint.core.env.WeatherEngine
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.parcel.ParcelOverlayGeometry
import app.linkpoint.core.scene.*
import app.linkpoint.core.terrain.HeightmapSnapshot
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AvatarLoadPhase
import app.linkpoint.viewer.world.shared.AvatarRevealSnapshot
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.BackgroundGeometryWorker
import app.linkpoint.viewer.world.shared.CubemapCaptureCoordinator
import app.linkpoint.viewer.world.shared.DiagnosticDrawnRecord
import app.linkpoint.viewer.world.shared.DiagnosticFaceSnapshot
import app.linkpoint.viewer.world.shared.DiagnosticTextureInfo
import app.linkpoint.viewer.world.shared.FlexiScratchBuffers
import app.linkpoint.viewer.world.shared.FramePacingTelemetry
import app.linkpoint.viewer.world.shared.FreezeFrameClock
import app.linkpoint.viewer.world.shared.GeometryBuildSpec
import app.linkpoint.viewer.world.shared.GizmoHandleId
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.ProjectedGizmoState
import app.linkpoint.viewer.world.shared.ProjectedScriptErrorBadge
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ReadyPackedGeometry
import app.linkpoint.viewer.world.shared.ResolvedEffectsBudget
import app.linkpoint.viewer.world.shared.SceneDrawCandidate
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedAvatarRevealCoordinator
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
import app.linkpoint.viewer.world.shared.VirtualAccessibilityTarget
import app.linkpoint.viewer.world.shared.WindowFrameMetricsBridge
import app.linkpoint.viewer.world.shared.defaultTextureUsage
import com.google.android.filament.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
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
    /** Rolling median (p50) frame duration in milliseconds (`0f` when unmeasured). */
    val p50FrameMs: Float = 0f,
    /** Rolling 95th-percentile (p95) frame duration in milliseconds (`0f` when unmeasured). */
    val p95FrameMs: Float = 0f,
    /** Rolling 99th-percentile (p99) frame duration in milliseconds (`0f` when unmeasured). */
    val p99FrameMs: Float = 0f,
    /** Rolling mean CPU frame duration in milliseconds (`0f` when unmeasured). */
    val cpuFrameMs: Float = 0f,
    /** Rolling mean GPU frame duration in milliseconds (`0f` when unmeasured). */
    val gpuFrameMs: Float = 0f,
    /** Dropped/jank frame count in the rolling telemetry window. */
    val jankFrames: Int = 0,
    /** Number of frames in the active rolling telemetry window. */
    val frameSampleCount: Int = 0,
    /** Percentage of jank frames in the rolling telemetry window (`0f` when no samples). */
    val jankPercent: Float = 0f,
    /** Rolling mean UI-to-swap latency in milliseconds from Android `FrameMetrics` (`0f` when unavailable). */
    val uiToSwapMs: Float = 0f,
    /** True when percentiles are sourced from Android `Window.OnFrameMetricsAvailableListener`. */
    val frameMetricsActive: Boolean = false,
    /** Rolling mean scene-sync phase time in milliseconds. */
    val syncPhaseMs: Float = 0f,
    /** Rolling mean avatar pose & skinning phase time in milliseconds. */
    val avatarSkinPhaseMs: Float = 0f,
    /** Rolling mean UI/HUD & projected-label phase time in milliseconds. */
    val uiPhaseMs: Float = 0f,
    /** Rolling mean GPU submit/swap phase time in milliseconds. */
    val swapPhaseMs: Float = 0f,
    /** Estimated per-frame draw calls submitted by the active renderer. */
    val drawCalls: Int = 0,
    /** Estimated per-frame triangle count submitted by the active renderer. */
    val triangleCount: Int = 0,
    /** Tracked GPU texture + media texture memory in MB. */
    val textureMemoryMb: Int = 0,
    /** Tracked GPU geometry vertex/index buffer memory in MB. */
    val geometryMemoryMb: Int = 0,
    /** Estimated GPU shadow map and offscreen pass buffer memory in MB. */
    val shadowBufferMemoryMb: Int = 0,
    /** Unified tracked GPU memory in MB (textures + geometry + shadow/offscreen buffers). */
    val trackedGpuMemoryMb: Int = 0,
    /** Throttled off-thread `Debug.MemoryInfo` native PSS in MB (`-1` when unmeasured). */
    val nativePssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
    /** Throttled off-thread `Debug.MemoryInfo` graphics PSS in MB (`-1` when unmeasured). */
    val graphicsPssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
    /** Throttled off-thread `Debug.MemoryInfo` total process PSS in MB (`-1` when unmeasured). */
    val totalPssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
)

/**
 * Issue #51 ("weird shader overlay on screen itself"): an all-alpha-blend
 * object (e.g. a glass sheet) whose bounds contain the camera renders as a
 * uniform tinted layer over the whole viewport. Hide such objects while the
 * camera is inside their oriented bounds; opaque objects (rooms you are
 * legitimately inside) and avatars/attachments are never hidden.
 */
internal object CameraInsideAlphaPolicy {
    private val BLEND_SHADER_PATHS = setOf(
        WorldRenderOptimization.SHADER_PATH_PRIM_BLEND,
        WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND,
        WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_2PASS,
        WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND_2PASS,
    )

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
    val renderPriority: Int = FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD,
    val nonCasterLayer: Boolean = false,
    val hasMixedBlendCompanion: Boolean = false,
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
        staticInstancingSupported: Boolean = true,
    ): Boolean {
        if (!staticInstancingSupported) return false
        if (o.isAvatar || (o.pcode != PCode.PRIM && !PCode.isFoliage(o.pcode))) return false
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

    /**
     * Returns true when every resolved face shader path is eligible for static hardware
     * instancing (opaque, alpha-masked, or hidden). Any alpha-blended face disqualifies the
     * object so it stays on the per-object renderable path for accurate back-to-front sorting.
     */
    fun areShaderPathsEligibleForStaticInstancing(shaderPaths: Array<String>): Boolean {
        if (shaderPaths.isEmpty()) return false
        for (path in shaderPaths) {
            if (WorldRenderOptimization.isBlendShaderPath(path)) return false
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

    const val TRANSFORM_INPUT_STRIDE = 10

    fun writeTransformInputs(
        out: FloatArray,
        index: Int,
        px: Float,
        py: Float,
        pz: Float,
        rx: Float,
        ry: Float,
        rz: Float,
        rw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
    ) {
        val base = index * TRANSFORM_INPUT_STRIDE
        out[base] = px
        out[base + 1] = py
        out[base + 2] = pz
        out[base + 3] = rx
        out[base + 4] = ry
        out[base + 5] = rz
        out[base + 6] = rw
        out[base + 7] = sx
        out[base + 8] = sy
        out[base + 9] = sz
    }

    fun memberTransformInputMatches(
        stored: FloatArray,
        index: Int,
        px: Float,
        py: Float,
        pz: Float,
        rx: Float,
        ry: Float,
        rz: Float,
        rw: Float,
        sx: Float,
        sy: Float,
        sz: Float,
    ): Boolean {
        val base = index * TRANSFORM_INPUT_STRIDE
        if (base + TRANSFORM_INPUT_STRIDE > stored.size) return false
        return stored[base] == px &&
            stored[base + 1] == py &&
            stored[base + 2] == pz &&
            stored[base + 3] == rx &&
            stored[base + 4] == ry &&
            stored[base + 5] == rz &&
            stored[base + 6] == rw &&
            stored[base + 7] == sx &&
            stored[base + 8] == sy &&
            stored[base + 9] == sz
    }

    fun <T> anyMemberTransformInputChanged(
        storedInputs: FloatArray,
        items: List<T>,
        posX: (T) -> Float,
        posY: (T) -> Float,
        posZ: (T) -> Float,
        rotX: (T) -> Float,
        rotY: (T) -> Float,
        rotZ: (T) -> Float,
        rotW: (T) -> Float,
        scaleX: (T) -> Float,
        scaleY: (T) -> Float,
        scaleZ: (T) -> Float,
    ): Boolean {
        if (storedInputs.size < items.size * TRANSFORM_INPUT_STRIDE) return true
        for (idx in items.indices) {
            val item = items[idx]
            if (!memberTransformInputMatches(
                    stored = storedInputs,
                    index = idx,
                    px = posX(item),
                    py = posY(item),
                    pz = posZ(item),
                    rx = rotX(item),
                    ry = rotY(item),
                    rz = rotZ(item),
                    rw = rotW(item),
                    sx = scaleX(item),
                    sy = scaleY(item),
                    sz = scaleZ(item),
                )
            ) {
                return true
            }
        }
        return false
    }

    fun shouldRecomputeReusedBatchTransforms(
        anyMemberTransformChanged: Boolean,
        boundsDirty: Boolean,
    ): Boolean = anyMemberTransformChanged || boundsDirty

    fun shouldRefreshStaticSingletonTextures(
        reusedExistingDrawn: Boolean,
        reusedPreparedCandidate: Boolean,
        singletonSyncedOnce: Boolean,
        hasPendingPreviewMip: Boolean,
        highlightTransparentChanged: Boolean,
    ): Boolean {
        if (!reusedExistingDrawn) return true
        if (!reusedPreparedCandidate) return true
        if (!singletonSyncedOnce) return true
        if (hasPendingPreviewMip) return true
        if (highlightTransparentChanged) return true
        return false
    }

    private const val BATCH_BUDGET_RESERVE_DIVISOR = 4
    private const val MIN_RESERVED_BATCH_CREATIONS = 1

    fun resolveStaticSingletonCreateLimit(
        maxCreatePerSync: Int,
        instancedBatchCount: Int,
    ): Int {
        val budget = maxCreatePerSync.coerceAtLeast(0)
        if (budget == 0 || instancedBatchCount <= 0) return budget
        val reservedForBatches = minOf(
            (budget / BATCH_BUDGET_RESERVE_DIVISOR).coerceAtLeast(MIN_RESERVED_BATCH_CREATIONS),
            instancedBatchCount,
            budget,
        )
        return (budget - reservedForBatches).coerceAtLeast(0)
    }

    fun resolveMaxBatchCreations(
        maxCreatePerSync: Int,
        created: Int,
        instancedBatchCount: Int,
    ): Int {
        val budget = maxCreatePerSync.coerceAtLeast(0)
        if (budget == 0 || instancedBatchCount <= 0) return 0
        val remaining = (budget - created.coerceAtLeast(0)).coerceAtLeast(0)
        return remaining.coerceAtLeast(MIN_RESERVED_BATCH_CREATIONS)
    }

    fun resolveStaticCandidatePrepDecision(
        hasValidCachedCandidate: Boolean,
        created: Int,
        maxCreatePerSync: Int,
    ): StaticCandidatePrepDecision {
        if (hasValidCachedCandidate) return StaticCandidatePrepDecision.REUSE_CACHED
        if (created >= maxCreatePerSync) return StaticCandidatePrepDecision.DEFER_OVER_BUDGET
        return StaticCandidatePrepDecision.PREPARE_UNCACHED
    }

    fun resolveStaticBatchSyncDecision(
        canReuseExisting: Boolean,
        createdOrRebuilt: Int,
        maxBatchCreations: Int,
    ): StaticBatchSyncDecision {
        if (canReuseExisting) return StaticBatchSyncDecision.REUSE_UNCHANGED
        if (createdOrRebuilt >= maxBatchCreations) return StaticBatchSyncDecision.DEFER_OVER_BUDGET
        return StaticBatchSyncDecision.BUILD_OR_REBUILD
    }

    fun shouldRetainInactiveBatchForDeferredMembers(
        batchMemberIds: LongArray,
        deferredMemberIds: Set<Long>?,
        activeMemberIds: Set<Long>,
    ): Boolean {
        if (deferredMemberIds.isNullOrEmpty()) return false
        var hasDeferredMember = false
        for (id in batchMemberIds) {
            if (id in activeMemberIds) return false
            if (id in deferredMemberIds) hasDeferredMember = true
        }
        return hasDeferredMember
    }
}

internal enum class StaticCandidatePrepDecision {
    REUSE_CACHED,
    PREPARE_UNCACHED,
    DEFER_OVER_BUDGET,
}

internal enum class StaticBatchSyncDecision {
    REUSE_UNCHANGED,
    BUILD_OR_REBUILD,
    DEFER_OVER_BUDGET,
}

internal data class StaticInstanceBatchSyncResult(
    val createdOrRebuilt: Int,
    val deferred: Boolean,
)

/**
 * Input fingerprint for a cached static-instance candidate.
 * Covers all per-object and render-policy inputs that determine material, texture, and batch resolution.
 */
internal data class StaticCandidateInputFingerprint(
    val sig: Int,
    val meshLod: String?,
    val castShadows: Boolean,
    val targetDim: Int,
    val allowSecondaryMaps: Boolean,
    val secondaryTargetMaxDimension: Int,
    val allowLitBlend: Boolean,
    val allowTwoPassBlend: Boolean,
    val pbrMaterialVersion: Long,
    val legacyMaterialVersion: Long,
)

internal data class StaticCandidateFingerprintPlan(
    val targetDim: Int,
    val fingerprint: StaticCandidateInputFingerprint,
)

internal data class PreparedStaticCandidateFaceSummary(
    val matSig: Int,
    val shaderPaths: Array<String>,
    val referencedTextures: Set<UUID>,
    val eligibleForStaticInstancing: Boolean,
)

internal fun computeStaticCandidateFingerprintPlan(
    scale: Vec3,
    localHalfExtents: Vec3,
    distMeters: Float,
    maxTextureDimension: Int,
    sig: Int,
    meshLod: String?,
    castShadows: Boolean,
    tierPolicy: RenderTierPolicy,
    budget: AdaptiveFrameGovernor.BudgetSnapshot,
    allowLitBlend: Boolean,
    allowTwoPassBlend: Boolean,
    pbrMaterialVersion: Long,
    legacyMaterialVersion: Long,
): StaticCandidateFingerprintPlan {
    val worldHalfExtents = Vec3(
        maxOf(0.04f, abs(scale.x) * localHalfExtents.x),
        maxOf(0.04f, abs(scale.y) * localHalfExtents.y),
        maxOf(0.04f, abs(scale.z) * localHalfExtents.z),
    )
    val targetDim = J2kHeader.recommendedTargetDimension(
        distanceMeters = distMeters,
        boundingRadiusMeters = worldHalfExtents.length().coerceAtLeast(0.5f),
        maxDimension = maxTextureDimension,
        discardBoost = budget.distantDiscardBoost,
        isAvatarOrAttachment = false,
    )
    val secondaryPolicy = SharedSecondaryMaterialMapPolicy.resolve(
        tierPolicy = tierPolicy,
        budget = budget,
        baseTargetDimension = targetDim,
        distanceMeters = distMeters,
        currentlyBound = false,
    )
    return StaticCandidateFingerprintPlan(
        targetDim = targetDim,
        fingerprint = StaticCandidateInputFingerprint(
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            targetDim = targetDim,
            allowSecondaryMaps = secondaryPolicy.allowSecondaryMaps,
            secondaryTargetMaxDimension = secondaryPolicy.targetMaxDimension,
            allowLitBlend = allowLitBlend,
            allowTwoPassBlend = allowTwoPassBlend,
            pbrMaterialVersion = pbrMaterialVersion,
            legacyMaterialVersion = legacyMaterialVersion,
        ),
    )
}

internal fun prepareStaticCandidateFaceSummary(
    obj: SimObject,
    faceCount: Int,
    allowSecondaryMaps: Boolean,
): PreparedStaticCandidateFaceSummary {
    val shaderPaths = Array(faceCount) { "prim_lit" }
    val referencedTextures = HashSet<UUID>(faceCount)
    var matSig = faceCount
    val te = obj.textures
    for (faceIdx in 0 until faceCount) {
        val app = te?.face(faceIdx)
        val faceTexId = if (app?.hasTexture == true) app.textureId else null
        val resolvedBase = AvatarAppearanceResolver.resolveFaceTexture(faceTexId, hasOwnerAvatar = false)
        val faceAlpha = app?.color?.getOrElse(3) { 1f } ?: 1f
        val staticHidden = WorldRenderOptimization.shouldHideTransparentFace(
            hud = false,
            isInvisibleTexture = resolvedBase.isInvisible,
            alpha = faceAlpha,
            isBom = resolvedBase.isBom,
            pbrAlphaMode = null,
            textureFullyTransparent = false,
            legacyAlphaMode = null,
        )
        val shaderLabel = if (staticHidden) {
            "hidden"
        } else {
            val effectiveId = resolvedBase.textureId
            if (effectiveId != null) {
                val _ = referencedTextures.add(effectiveId)
                matSig = matSig * 31 + effectiveId.hashCode()
            }
            if (allowSecondaryMaps) {
                val legacyId = app?.materialId?.takeUnless { it == FaceAppearance.NULL_ID }
                val secondaryId = AvatarAppearanceResolver.resolveSecondaryTexture(legacyId, hasOwnerAvatar = false)
                if (secondaryId != null) {
                    val _ = referencedTextures.add(secondaryId)
                    matSig = matSig * 31 + secondaryId.hashCode()
                }
            }
            if (app?.fullbright == true) "prim_unlit" else "prim_lit"
        }
        shaderPaths[faceIdx] = shaderLabel
        matSig = matSig * 31 + shaderLabel.hashCode()
    }
    return PreparedStaticCandidateFaceSummary(
        matSig = matSig,
        shaderPaths = shaderPaths,
        referencedTextures = referencedTextures,
        eligibleForStaticInstancing = StaticInstancingPolicy.areShaderPathsEligibleForStaticInstancing(shaderPaths),
    )
}

/**
 * Pure-Kotlin per-object prepared static-candidate cache with a reverse texture UUID index
 * and targeted texture/material invalidation.
 */
internal class PreparedStaticCandidateCache<V> {
    private class Entry<V>(
        val value: V,
        val fingerprint: StaticCandidateInputFingerprint,
        val referencedTextures: Set<UUID>,
        val hasPreviewMip: Boolean,
        val hasUnresolvedPbrMaterial: Boolean,
        val hasUnresolvedLegacyMaterial: Boolean,
        var dirty: Boolean = false,
    )

    private val entries = HashMap<Long, Entry<V>>()
    private val textureToLocalIds = HashMap<UUID, HashSet<Long>>()

    val size: Int
        get() = entries.size

    val indexedTextureCount: Int
        get() = textureToLocalIds.size

    fun peek(localId: Long): V? = entries[localId]?.value

    fun forEachValue(action: (V) -> Unit) {
        for (entry in entries.values) {
            action(entry.value)
        }
    }

    fun isDirty(localId: Long): Boolean = entries[localId]?.dirty == true

    fun getIfValid(
        localId: Long,
        fingerprint: StaticCandidateInputFingerprint,
        validateValue: (V) -> Boolean = { true },
    ): V? {
        val entry = entries[localId] ?: return null
        if (entry.dirty || entry.hasPreviewMip) return null
        val cachedFp = entry.fingerprint
        if (cachedFp.sig != fingerprint.sig) return null
        if (cachedFp.meshLod != fingerprint.meshLod) return null
        if (cachedFp.castShadows != fingerprint.castShadows) return null
        if (cachedFp.targetDim != fingerprint.targetDim) return null
        if (cachedFp.allowSecondaryMaps != fingerprint.allowSecondaryMaps) return null
        if (cachedFp.secondaryTargetMaxDimension != fingerprint.secondaryTargetMaxDimension) return null
        if (cachedFp.allowLitBlend != fingerprint.allowLitBlend) return null
        if (cachedFp.allowTwoPassBlend != fingerprint.allowTwoPassBlend) return null
        if (entry.hasUnresolvedPbrMaterial && cachedFp.pbrMaterialVersion != fingerprint.pbrMaterialVersion) return null
        if (entry.hasUnresolvedLegacyMaterial && cachedFp.legacyMaterialVersion != fingerprint.legacyMaterialVersion) return null
        if (!validateValue(entry.value)) return null
        return entry.value
    }

    fun put(
        localId: Long,
        value: V,
        fingerprint: StaticCandidateInputFingerprint,
        referencedTextures: Set<UUID>,
        hasPreviewMip: Boolean,
        hasUnresolvedPbrMaterial: Boolean,
        hasUnresolvedLegacyMaterial: Boolean,
    ) {
        val prev = entries[localId]
        if (prev != null) {
            unlinkTextures(localId, prev.referencedTextures)
        }
        val entry = Entry(
            value = value,
            fingerprint = fingerprint,
            referencedTextures = referencedTextures,
            hasPreviewMip = hasPreviewMip,
            hasUnresolvedPbrMaterial = hasUnresolvedPbrMaterial,
            hasUnresolvedLegacyMaterial = hasUnresolvedLegacyMaterial,
            dirty = false,
        )
        entries[localId] = entry
        for (texId in referencedTextures) {
            textureToLocalIds.getOrPut(texId) { HashSet() } += localId
        }
    }

    fun markDirtyForTexture(textureId: UUID): Int {
        val ids = textureToLocalIds[textureId] ?: return 0
        var marked = 0
        for (id in ids) {
            val entry = entries[id] ?: continue
            if (!entry.dirty) {
                entry.dirty = true
                marked++
            }
        }
        return marked
    }

    fun markDirtyForTextures(textureIds: Set<UUID>): Int {
        if (textureIds.isEmpty() || textureToLocalIds.isEmpty()) return 0
        var marked = 0
        for (texId in textureIds) {
            marked += markDirtyForTexture(texId)
        }
        return marked
    }

    fun pruneNotIn(visibleLocalIds: Set<Long>): Int {
        if (entries.isEmpty()) return 0
        var removed = 0
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in visibleLocalIds) {
                unlinkTextures(e.key, e.value.referencedTextures)
                it.remove()
                removed++
            }
        }
        return removed
    }

    fun remove(localId: Long): Boolean {
        val prev = entries.remove(localId) ?: return false
        unlinkTextures(localId, prev.referencedTextures)
        return true
    }

    fun clear() {
        entries.clear()
        textureToLocalIds.clear()
    }

    private fun unlinkTextures(localId: Long, textures: Set<UUID>) {
        for (texId in textures) {
            val ids = textureToLocalIds[texId] ?: continue
            ids -= localId
            if (ids.isEmpty()) {
                val _ = textureToLocalIds.remove(texId)
            }
        }
    }
}

/**
 * Pure-Kotlin batch state needed to stage per-member static-instance transforms and flush
 * dirty batches once per frame.
 */
internal interface StaticInstanceDirtyBatch {
    val memberCount: Int
    val transforms: FloatArray
    val memberBoundRadii: FloatArray
    val localHalfExtents: Vec3
    var transformsDirty: Boolean
    var boundsDirty: Boolean
}

/**
 * Stages per-member static-instance transform updates in CPU memory and coalesces GPU
 * transform uploads and union-bounds recomputations to at most one flush per dirty batch
 * per frame (O(K + N) instead of O(K * N)).
 */
internal class StaticInstanceDirtyBatchCoordinator<B : StaticInstanceDirtyBatch> {
    internal val dirtyBatches = ArrayList<B>()
    private val scratchTx = FloatArray(16)
    internal val scratchUnionBounds = FloatArray(6)

    val dirtyBatchCount: Int
        get() = dirtyBatches.size

    fun markDirty(batch: B) {
        if (!batch.transformsDirty && !batch.boundsDirty) {
            val _ = dirtyBatches.add(batch)
        }
        batch.transformsDirty = true
        batch.boundsDirty = true
    }

    fun stageMemberTransform(
        batch: B,
        memberIndex: Int,
        posX: Float,
        posY: Float,
        posZ: Float,
        rotX: Float,
        rotY: Float,
        rotZ: Float,
        rotW: Float,
        scaleX: Float,
        scaleY: Float,
        scaleZ: Float,
    ): Boolean {
        val _ = Geometry.transform(posX, posY, posZ, rotX, rotY, rotZ, rotW, scaleX, scaleY, scaleZ, out = scratchTx)
        val base = memberIndex * 16
        var changed = false
        for (k in 0 until 16) {
            if (batch.transforms[base + k] != scratchTx[k]) {
                changed = true
                break
            }
        }
        if (!changed) return false
        val newR = StaticInstancingPolicy.computeBoundRadius(scaleX, scaleY, scaleZ, batch.localHalfExtents)
        scratchTx.copyInto(batch.transforms, destinationOffset = base, startIndex = 0, endIndex = 16)
        batch.memberBoundRadii[memberIndex] = newR
        markDirty(batch)
        return true
    }

    inline fun flushDirtyBatches(
        onUploadTransforms: (batch: B) -> Unit,
        onUpdateBounds: (batch: B, bounds: FloatArray) -> Unit,
    ): Int {
        val count = dirtyBatches.size
        if (count == 0) return 0
        var flushed = 0
        for (i in 0 until count) {
            val batch = dirtyBatches[i]
            val hadDirty = batch.transformsDirty || batch.boundsDirty
            if (batch.transformsDirty) {
                onUploadTransforms(batch)
                batch.transformsDirty = false
            }
            if (batch.boundsDirty) {
                val bounds = StaticInstancingPolicy.computeUnionBounds(
                    batch.transforms,
                    batch.memberBoundRadii,
                    batch.memberCount,
                    scratchUnionBounds,
                )
                onUpdateBounds(batch, bounds)
                batch.boundsDirty = false
            }
            if (hadDirty) flushed++
        }
        dirtyBatches.clear()
        return flushed
    }

    fun clearDirtyBatches() {
        for (i in dirtyBatches.indices) {
            val batch = dirtyBatches[i]
            batch.transformsDirty = false
            batch.boundsDirty = false
        }
        dirtyBatches.clear()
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
 * Pure-Kotlin post-frame governor and telemetry reconciliation shared between primary [WorldRenderer.doFrame]
 * and Theater Mode [WorldRenderer.renderExternalOnlyFrame].
 */
internal object PostFrameGovernorReconciliation {
    inline fun apply(
        frameResult: SharedFramePacingCoordinator.FrameCompletionResult,
        lastBudgetAllowSecondaryMaps: Boolean,
        onVsyncDirty: () -> Unit,
        onDynamicResDirty: () -> Unit,
        onSunShadowsDirty: () -> Unit,
        onQualityPostDirty: () -> Unit,
        onSecondaryMaterialMapsChanged: (allowSecondaryMaterialMaps: Boolean) -> Unit,
        onBudgetTierChanged: () -> Unit = {},
    ) {
        if (frameResult.vsyncDirty) {
            onVsyncDirty()
        }
        if (frameResult.renderScaleDirty) {
            onDynamicResDirty()
        }
        if (frameResult.shadowsDirty) {
            onSunShadowsDirty()
        }
        if (frameResult.postProcessingDirty) {
            onQualityPostDirty()
        }
        if (frameResult.budgetTierChanged) {
            onBudgetTierChanged()
        }
        val allowSecondaryMaps = frameResult.budget.allowSecondaryMaterialMaps
        if (allowSecondaryMaps != lastBudgetAllowSecondaryMaps) {
            onSecondaryMaterialMapsChanged(allowSecondaryMaps)
        }
    }

    fun targetFrameIntervalNanos(targetFps: Float): Long {
        val safeFps = if (targetFps.isFinite()) targetFps.coerceIn(24f, 144f) else 60f
        return (1_000_000_000.0 / safeFps).toLong()
    }

    fun recordRenderedTelemetry(
        frameTelemetry: FramePacingTelemetry,
        frameResult: SharedFramePacingCoordinator.FrameCompletionResult,
        syncNanos: Long,
        avatarSkinNanos: Long,
        uiNanos: Long,
        swapNanos: Long,
        drawCalls: Int,
        triangleCount: Int,
        textureBytes: Long,
        geometryBytes: Long,
        shadowBufferBytes: Long,
    ) {
        frameTelemetry.recordRenderLoopFrame(
            frameDurationNanos = frameResult.effectiveFrameDurationNanos,
            deadlineMissed = frameResult.deadlineMissed,
            syncNanos = syncNanos,
            avatarSkinNanos = avatarSkinNanos,
            uiNanos = uiNanos,
            swapNanos = swapNanos,
            drawCalls = drawCalls,
            triangleCount = triangleCount,
            textureBytes = textureBytes,
            geometryBytes = geometryBytes,
            shadowBufferBytes = shadowBufferBytes,
            cpuWorkNanos = frameResult.adpfCpuDurationNanos,
            gpuWaitNanos = frameResult.adpfGpuDurationNanos,
        )
    }

    fun recordSkippedTelemetry(
        frameTelemetry: FramePacingTelemetry,
        targetFps: Float,
        workNanos: Long,
    ) {
        frameTelemetry.recordSkippedFrame(
            targetFrameIntervalNanos = targetFrameIntervalNanos(targetFps),
            workNanos = workNanos,
        )
    }
}

/**
 * Bounded, zero-allocation non-blocking GPU fence ring tracker for Filament.
 *
 * Uses `Engine.createFence()` and non-blocking `Fence.wait(Fence.Mode.DONT_FLUSH, 0L)` polling on
 * subsequent frames to measure submission-to-completion GPU duration in nanoseconds without ever
 * stalling the render thread. Pending slots are capped at [maxSlots] (default 4) so fences cannot
 * leak if the GPU falls behind, and [clearAndDestroyAll] cleanly destroys all pending fences on
 * pause and teardown.
 */
internal class FilamentGpuFenceTracker<F : Any>(
    maxSlots: Int = DEFAULT_MAX_SLOTS,
    private val createFence: () -> F?,
    private val pollFenceCompleted: (F) -> Boolean,
    private val destroyFence: (F) -> Unit,
) {
    private val slotCount: Int = maxSlots.coerceIn(1, MAX_SLOTS)
    private val fences = arrayOfNulls<Any>(slotCount)
    private val submittedNanos = LongArray(slotCount)
    private var nextEvictSlot: Int = 0

    var lastCompletedGpuDurationNanos: Long = 0L
        private set

    val activeFenceCount: Int
        get() {
            var count = 0
            for (i in 0 until slotCount) {
                if (fences[i] != null) count++
            }
            return count
        }

    /**
     * Polls all in-flight fences non-blockingly, destroys completed fences, updates
     * [lastCompletedGpuDurationNanos] from the most recently submitted completed fence, and
     * returns the latest measured GPU duration in nanoseconds (`0L` until a fence completes).
     */
    fun pollCompleted(nowNanos: Long): Long {
        var newestSubmittedNs = Long.MIN_VALUE
        var newestDurationNs = -1L
        for (i in 0 until slotCount) {
            @Suppress("UNCHECKED_CAST")
            val fence = fences[i] as? F ?: continue
            val completed = try {
                pollFenceCompleted(fence)
            } catch (_: Throwable) {
                true
            }
            if (completed) {
                val submitted = submittedNanos[i]
                fences[i] = null
                submittedNanos[i] = 0L
                try {
                    destroyFence(fence)
                } catch (_: Throwable) {
                    // Ignore teardown races while destroying a completed fence.
                }
                if (submitted > 0L && nowNanos >= submitted && submitted >= newestSubmittedNs) {
                    newestSubmittedNs = submitted
                    newestDurationNs = nowNanos - submitted
                }
            }
        }
        if (newestDurationNs >= 0L) {
            lastCompletedGpuDurationNanos = newestDurationNs
        }
        return lastCompletedGpuDurationNanos
    }

    /**
     * Inserts a new fence into a free ring slot at [submittedAtNanos]. If all [slotCount] slots
     * are occupied, evicts and destroys the oldest pending fence first so native fences cannot
     * leak.
     */
    fun recordSubmission(submittedAtNanos: Long): Boolean {
        if (submittedAtNanos <= 0L) return false
        var targetSlot = -1
        for (i in 0 until slotCount) {
            if (fences[i] == null) {
                targetSlot = i
                break
            }
        }
        if (targetSlot < 0) {
            var oldestSlot = nextEvictSlot
            var oldestTs = Long.MAX_VALUE
            for (i in 0 until slotCount) {
                val ts = submittedNanos[i]
                if (fences[i] != null && ts < oldestTs) {
                    oldestTs = ts
                    oldestSlot = i
                }
            }
            @Suppress("UNCHECKED_CAST")
            val oldFence = fences[oldestSlot] as? F
            fences[oldestSlot] = null
            submittedNanos[oldestSlot] = 0L
            if (oldFence != null) {
                try {
                    destroyFence(oldFence)
                } catch (_: Throwable) {
                    // Ignore teardown races while evicting a stale fence.
                }
            }
            targetSlot = oldestSlot
            nextEvictSlot = (oldestSlot + 1) % slotCount
        }
        val created = try {
            createFence()
        } catch (_: Throwable) {
            null
        } ?: return false
        fences[targetSlot] = created
        submittedNanos[targetSlot] = submittedAtNanos
        return true
    }

    /** Destroys all pending fences and resets cached GPU duration on pause or teardown. */
    fun clearAndDestroyAll() {
        for (i in 0 until slotCount) {
            @Suppress("UNCHECKED_CAST")
            val fence = fences[i] as? F
            fences[i] = null
            submittedNanos[i] = 0L
            if (fence != null) {
                try {
                    destroyFence(fence)
                } catch (_: Throwable) {
                    // Ignore teardown races while clearing pending fences.
                }
            }
        }
        nextEvictSlot = 0
        lastCompletedGpuDurationNanos = 0L
    }

    companion object {
        const val DEFAULT_MAX_SLOTS: Int = 4
        private const val MAX_SLOTS: Int = 8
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
    private val audioPcmTapProvider: VideoAudioPcmTapProvider? = null,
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
                isSoftwareOpenGlEs = api == FilamentBackendApi.OPENGL_ES &&
                    !RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context),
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
        destroySwapChain = { sc ->
            clearFirstFrameCallbackIfMatches(sc)
            engine.destroySwapChain(sc)
        },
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

    @Volatile
    override var freezeFrameEnabled: Boolean = false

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
        audioMode: VideoAudioMode,
    ): Boolean {
        if (destroyed) return false
        val decision = evaluateVideoRecordingPolicy(
            availableStorageBytes = ViewportVideoRecorder.defaultAvailableDiskBytes(context, context.cacheDir),
        )
        if (!decision.allowed) {
            val blockReason = decision.blockReason
            val stopReason = blockReason?.toVideoStopReason() ?: VideoStopReason.POWER_OR_THERMAL_POLICY
            val message = blockReason?.statusMessage ?: "Video recording is currently unavailable"
            _videoRecordingState.update {
                it.copy(
                    state = VideoRecordingState.ERROR,
                    lastStopReason = stopReason,
                    lastBlockReason = blockReason,
                    errorMessage = message,
                )
            }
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
            audioTapProvider = audioPcmTapProvider,
        ).also { videoRecorder = it }
        val started = recorder.start(
            resolution = effectiveResolution,
            metadata = metadata,
            bitrateBps = effectiveBitrateBps,
            maxDurationMs = decision.maxDurationMs,
            minFreeStorageBytes = decision.minFreeStorageBytes,
            lowStorageStopFloorBytes = decision.lowStorageStopFloorBytes,
            audioMode = audioMode,
        )
        if (started && freezeFrameEnabled) {
            freezeFrameEnabled = false
            forceSync = true
        }
        return started
    }

    private fun evaluateReplayBufferPolicy(availableStorageBytes: Long? = null): app.linkpoint.core.scene.ReplayBufferDecision {
        val powerState = displayPowerMonitor.telemetry.value.powerState
        val videoPowerPolicy = currentBudget.toFilamentPowerLoadPolicy(
            batterySaverEnabled = batterySaverEnabled || powerState.osPowerSaveMode,
            thermalThrottling = powerState.isThermalProtectionActive || powerState.isSevereThermal,
            gpuOverloaded = framePacing.isGpuOverloaded,
        )
        return VideoRecordingPolicy.evaluateReplay(
            deviceTier = deviceTier,
            graphicsPresetLevel = currentGraphicsPreset().level,
            powerPolicy = videoPowerPolicy,
            thermalLevel = powerState.thermalPressure.toVideoThermalLevel(),
            budgetTier = currentBudget.tier.toVideoBudgetTier(),
            availableStorageBytes = availableStorageBytes,
        )
    }

    override fun stopVideoRecording(reason: VideoStopReason) {
        videoRecorder?.stop(reason)
    }

    override fun armReplayBuffer(
        resolution: VideoResolution,
        windowSeconds: Int,
        audioMode: VideoAudioMode,
    ): Boolean {
        if (destroyed) return false
        val decision = evaluateReplayBufferPolicy(
            availableStorageBytes = ViewportVideoRecorder.defaultAvailableDiskBytes(context, context.cacheDir),
        )
        if (!decision.allowed) {
            val blockReason = decision.blockReason
            val stopReason = blockReason?.toVideoStopReason() ?: VideoStopReason.POWER_OR_THERMAL_POLICY
            val message = blockReason?.statusMessage ?: "Instant Replay is currently unavailable"
            _videoRecordingState.update {
                it.copy(
                    state = VideoRecordingState.ERROR,
                    lastStopReason = stopReason,
                    lastBlockReason = blockReason,
                    errorMessage = message,
                )
            }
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
            audioTapProvider = audioPcmTapProvider,
        ).also { videoRecorder = it }
        return recorder.armReplayBuffer(
            resolution = effectiveResolution,
            bitrateBps = effectiveBitrateBps,
            windowSeconds = decision.clampWindowSeconds(windowSeconds),
            maxBufferBytes = decision.maxBufferBytes,
            lowStorageStopFloorBytes = decision.lowStorageStopFloorBytes,
            audioMode = audioMode,
        )
    }

    override fun disarmReplayBuffer(reason: VideoStopReason) {
        videoRecorder?.disarmReplayBuffer(reason)
    }

    override fun saveReplayClip(metadata: SnapshotMetadata?): Boolean {
        if (destroyed) return false
        val recorder = videoRecorder ?: return false
        val decision = evaluateReplayBufferPolicy()
        return recorder.saveReplayClip(
            metadata = metadata,
            minFreeStorageBytes = decision.minFreeStorageBytes,
        )
    }

    override suspend fun extractTrailingReplayMp4(trailingDurationMs: Long): ReplayMicroVideoClip? {
        if (destroyed) return null
        val recorder = videoRecorder ?: return null
        return withContext(Dispatchers.IO) {
            recorder.extractTrailingReplayMp4(trailingDurationMs = trailingDurationMs)
        }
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

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android emulator), where
     * `Texture.generateMipmaps(engine)` (notably `glGenerateMipmap(GL_TEXTURE_2D_ARRAY)` on
     * `SRGB8_A8` terrain detail arrays) stalls/wedges Filament's OpenGL ES backend thread during
     * multi-teleport soaks. Vulkan and real OpenGL ES GPUs keep full GPU mipmap generation.
     */
    private val gpuMipmapGenerationSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isGpuMipmapGenerationSupportedOnOpenGlEs(context)

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android emulator), where
     * Filament's heavy `shadingModel : lit` PBR materials (`prim_lit*`, `terrain`) wedge
     * `FEngine::loop` on the first populated world frame. Routing prims, avatars, hidden faces,
     * and terrain chunks to the existing lightweight unlit diffuse materials (`prim`, `prim_mask`,
     * `prim_blend`) with sRGB output avoids compiling or drawing `prim_lit`/`terrain` on
     * SwiftShader while keeping Vulkan and real OpenGL ES GPUs 100% unchanged.
     */
    private val litMaterialSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isLitMaterialSupportedOnOpenGlEs(context)

    private val gpuTextures = GpuTextures(
        engine = engine,
        fetcher = textureFetcher,
        sharedPool = sharedPool,
        initialBudgetBytes = memoryBudgetProfile.gpuTextureBudgetBytes,
        textureDestroyer = textureDestroyer,
        deviceTier = deviceTier,
        allowGpuMipmapGeneration = gpuMipmapGenerationSupported,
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
        val jointBounds: MeshSkinner.JointBounds? = null,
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
        var localHalfExtents: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
        var cullingLocalHalfExtents: Vec3 = localHalfExtents,
        val isolatedMaterialKey: Long = 0L,
        var mirrorLocalId: Long = 0L,
    ) {
        var tx = FloatArray(16)
        var worldCenterPos: Vec3 = Vec3.ZERO
        var worldCenterRot: Quat = Quat.IDENTITY
        var appliedScale: Vec3 = Vec3(1f, 1f, 1f)
        var worldHalfExtents: Vec3 = localHalfExtents
        var cullingWorldHalfExtents: Vec3 = cullingLocalHalfExtents
        var appliedPoseRevision: Long = -1L
        var appliedAttachmentTransformSignature: Long = SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
        var appliedJellyDoll: Boolean = false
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
        val appliedLuminanceBump = arrayOfNulls<UUID>(faces.size)
        val appliedLuminanceBumpUsage = arrayOfNulls<TextureUsage>(faces.size)
        val appliedMr = arrayOfNulls<UUID>(faces.size)
        val appliedOcclusion = arrayOfNulls<UUID>(faces.size)
        val appliedEmissive = arrayOfNulls<UUID>(faces.size)

        /** Pending replacement texture UUIDs per face requested while the previous texture stays bound. */
        val desiredBase = arrayOfNulls<UUID>(faces.size)
        val desiredNormal = arrayOfNulls<UUID>(faces.size)
        val desiredMr = arrayOfNulls<UUID>(faces.size)
        val desiredOcclusion = arrayOfNulls<UUID>(faces.size)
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

        /** Two-pass double-sided blend policy state active when face material instances were last applied. */
        val appliedTwoPassBlendAllowed = BooleanArray(faces.size) { true }

        /** Secondary material map policy state active when face material instances were last applied. */
        val appliedAllowSecondaryMaps = BooleanArray(faces.size)

        /** True while hidden by CameraInsideAlphaPolicy (issue #51). */
        var hiddenByCameraInsideAlpha = false

        /** Companion blended entity for mixed-face world objects (`0` when unsplit). */
        var blendEntity: Int = 0

        /** Face indices currently attached to [entity]. */
        var primaryFaceIndices: IntArray = IntArray(faces.size) { it }

        /** Face indices currently attached to [blendEntity] (empty when unsplit). */
        var blendFaceIndices: IntArray = IntArray(0)

        /** Most recently resolved Filament [MaterialInstance] per face index. */
        val faceMaterials: Array<MaterialInstance?> = arrayOfNulls(faces.size)

        /** Cached local-space AABB applied to both [entity] and [blendEntity] on rebuilds. */
        var localBoundingBox: Box = Box(0f, 0f, 0f, localHalfExtents.x, localHalfExtents.y, localHalfExtents.z)

        /**
         * Lazily allocated per-face cache of the last UV transform
         * `[repeatU, repeatV, offsetU, offsetV, rotation]` uploaded to Filament
         * (`faces.size * TextureAnimParams.UV_SCRATCH_SIZE`, initialized to `Float.NaN`).
         * Stays `null` for non-animated prims so they incur zero extra memory overhead.
         */
        var appliedTexAnimUv: FloatArray? = null

        fun ensureAppliedTexAnimUv(): FloatArray {
            appliedTexAnimUv?.let { return it }
            return FilamentTextureAnimStepper.createAppliedUvCache(faces.size).also {
                appliedTexAnimUv = it
            }
        }

        fun invalidateTexAnimUv(faceIndex: Int) {
            FilamentTextureAnimStepper.invalidateFace(appliedTexAnimUv, faceIndex)
        }

        /** True after [refreshTextures] has completed for this object as a static singleton fallback. */
        var staticSingletonSynced: Boolean = false

        /** Value of `renderDebugFilter.highlightTransparent` active on the last static singleton refresh. */
        var lastSingletonHighlightTransparent: Boolean = false
    }

    private val drawn = HashMap<Long, Drawn>()
    private val staticInstancePool = StaticInstancePool()
    private val preparedStaticCandidateCache = PreparedStaticCandidateCache<CachedPreparedStaticCandidate>()
    private val visibleStaticCandidateIds = HashSet<Long>()
    private val deferredPooledStaticIds = HashSet<Long>()
    private var readyAttachmentsVersion: Long = 0L
    private val scratchTx = FloatArray(16)
    private val ownerTransformCache = SharedAvatarPoseCoordinator.OwnerTransformCache()
    private val attachmentTransformScratch = SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch()
    private val animatedDrawnIds = HashSet<Long>()
    private val flexDrawnIds = HashSet<Long>()
    private val flexiScratch = FlexiScratchBuffers()
    private var flexiFrameCounter = 0L
    private val texAnimDrawnIds = ArrayList<Long>()
    private val texAnimUvScratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
    private val initialPosedBoundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
    private val cpuSkinRequiredIds = HashSet<Long>()
    private var hasPendingStreams = false
    private val framePacing = SharedFramePacingCoordinator(deviceTier = deviceTier)
    private val frameTelemetry = FramePacingTelemetry()
    private val frameMetricsBridge = WindowFrameMetricsBridge(frameTelemetry) { currentVSyncDecision.targetFps }
    private val pssSampler = ThrottledPssSampler(frameTelemetry)
    private val gpuFenceTracker = FilamentGpuFenceTracker<Fence>(
        createFence = { engine.createFence() },
        pollFenceCompleted = { fence ->
            fence.wait(Fence.Mode.DONT_FLUSH, 0L) == Fence.FenceStatus.CONDITION_SATISFIED
        },
        destroyFence = { fence -> engine.destroyFence(fence) },
    )
    private var frameSyncPhaseNs: Long = 0L
    private var frameAvatarSkinPhaseNs: Long = 0L
    private var frameUiPhaseNs: Long = 0L
    private var frameSwapPhaseNs: Long = 0L
    private var cachedDrawnDrawCalls: Int = 0
    private var cachedDrawnTriangleCount: Int = 0
    private val currentBudget: AdaptiveFrameGovernor.BudgetSnapshot get() = framePacing.currentBudget
    private val performanceHintController = RenderPerformanceHintController.create(context)
    private val bgPrepWorker = BackgroundFramePrepWorker(
        threadName = "linkpoint-filament-frame-prep",
        tidProvider = { Process.myTid() },
        onWorkerThreadStarted = { tid -> performanceHintController.registerWorkerThread(tid) },
    )
    private val geometryWorker = BackgroundGeometryWorker(
        threadName = "linkpoint-filament-geometry",
        maxReadyBytes = BackgroundGeometryWorker.readyBytesCeilingForPool(sharedPool.maxGeometryPoolBytes),
        tidProvider = { Process.myTid() },
        onWorkerThreadStarted = { tid -> performanceHintController.registerWorkerThread(tid) },
    )
    private val readyFlexGeometry = LinkedHashMap<SharedGeometryKey.Prim, ReadyPackedGeometry>(16, 0.75f, true)
    private var readyFlexGeometryBytes: Long = 0L
    private var cachedHeightmapSnapshot: HeightmapSnapshot? = null
    private var cachedHeightmapSnapshotVersion: Int = -1

    /**
     * Punctual light entities (design §6, E-3 renderer remainder): localId →
     * Filament entity, with the last applied spec per localId so a sync only
     * re-issues what moved (same applied-spec pattern as [Drawn.applied]).
     * A point↔spot flip has no `LightManager.setType`, so it destroys and
     * recreates the entity. Shadow-slot transitions toggle in place via
     * `LightManager.setShadowCaster` and `LightManager.setShadowOptions` —
     * tracked in [appliedLightShadow], [appliedLightShadowMapSize], and
     * [appliedLightShadowContactShadows] beside the spec.
     */
    private val lightEntities = HashMap<Long, Int>()
    private val appliedLightSpecs = HashMap<Long, FilamentLightSpec>()
    private val appliedLightShadow = HashMap<Long, Boolean>()
    private val appliedLightShadowMapSize = HashMap<Long, Int>()
    private val appliedLightShadowContactShadows = HashMap<Long, Boolean>()

    /**
     * Light fade state (design §6, E-3 fade): the [NearbyLightFader] holds
     * the viewer's per-light fade times; [appliedLightVisibility] is the
     * last visibility uploaded per entity, so a sync only re-issues the
     * intensity when the fade moved. [lastLightRegionHandle] resets the
     * fader on region change — localIds are per-region, and a reused id
     * must not inherit the old region's fade state.
     */
    private val lightFader = NearbyLightFader()
    private val lightSyncGate = LightSyncGate()
    private val appliedLightVisibility = HashMap<Long, Float>()
    private val lightCandidatesScratch = ArrayList<LightCandidate>()
    private val budgetedLightCandidatesScratch = ArrayList<LightCandidate>()
    private val lightBudgetScratch = LocalLightBudgeter.Scratch()
    private val fadedLightsScratch = ArrayList<FadedNearbyLight>()
    private val nearbyLightsScratch = ArrayList<NearbyLight>()
    private val lightSpecsScratch = ArrayList<FilamentLightSpec>()
    private val projectorInputsScratch = HashMap<Long, Triple<Quat, Vec3, LightImageParams>>()
    private val residentProjectorTexturesScratch = HashMap<UUID, GpuTexture>()
    private val projectorCandidatesScratch = ArrayList<ProjectorCandidate>()
    private val shadowCandidateSpecsScratch = ArrayList<FilamentLightSpec>()
    private val previousShadowWinnersScratch = HashSet<Long>()
    private val lightVisibilityByIdScratch = HashMap<Long, Float>()
    private val keepLightsScratch = HashSet<Long>()
    private val staleLightsScratch = ArrayList<Long>()
    private data class PrimCacheKey(
        val params: PrimParams,
        val mirrorMask: Int,
        val detail: Int = 24,
        val planarKey: PlanarUvCacheKey? = null,
    )
    private data class MeshCacheKey(val assetId: UUID, val lod: String, val mirrorMask: Int)
    private val legacyBumpCacheLazy = lazy(LazyThreadSafetyMode.NONE) {
        FilamentLegacyBumpCache(
            engine = engine,
            gpuTextures = gpuTextures,
            textureDestroyer = textureDestroyer,
        )
    }
    private val legacyBumpCache: FilamentLegacyBumpCache by legacyBumpCacheLazy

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
    private val foliageCache = BoundedGpuGeometryCache<SharedGeometryKey.Foliage, GpuFace>(
        maxEntries = memoryBudgetProfile.gpuFoliageCacheEntries,
        maxEstimatedBytes = memoryBudgetProfile.gpuFoliageCacheBytes,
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
    internal val batchScope = FilamentBatchScope { tm }
    private val sceneAddBatch = EntityBatchBuffer()
    private val sceneRemoveBatch = EntityBatchBuffer()
    private val pendingEvictedDrawn = ArrayList<Drawn>()

    private val environmentRenderer = EnvironmentRenderer(engine, scene, materials, gpuTextures)
    private val causticsTintScratch = FloatArray(3)
    private val weatherRenderer = WeatherRenderer(engine, scene, materials, deviceTier = deviceTier)
    private var studioSkybox: Skybox? = null
    private var appliedStudioBackdrop: StudioBackdropMode = StudioBackdropMode.WORLD
    private var appliedTransparentPassthrough: Boolean = false
    private var appliedWindowSwapChainFlags: Long = SwapChainFlags.CONFIG_DEFAULT
    private var studioLightEntity: Int? = null
    private val _studioLightThermalCapActive = MutableStateFlow(false)
    override val studioLightThermalCapActive: StateFlow<Boolean> =
        _studioLightThermalCapActive.asStateFlow()
    private val _liveDofFocusDistanceMeters = MutableStateFlow(CinematicLookSettings.DEFAULT.dofFocusDistanceMeters)
    override val liveDofFocusDistanceMeters: StateFlow<Float> =
        _liveDofFocusDistanceMeters.asStateFlow()
    private val neutralFallbackColorGrading: ColorGrading = ColorGrading.Builder()
        .toneMapper(ToneMapper.Generic())
        .build(engine)
    private var appliedColorGrading: ColorGrading? = null
    private var appliedColorGradingKey: WorldRenderOptimization.ColorGradingBuildKey? = null
    private var lastColorGradingInputChangeNanos: Long? = null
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
    private var appliedDofFocusDistanceMeters: Float = Float.NaN
    private var appliedDofInitialized: Boolean = false
    private var appliedDofPlan: FilamentDepthOfFieldPlan? = null
    private var appliedVignettePlan: FilamentVignettePlan? = null
    private var appliedPostProcessingEnabled: Boolean? = null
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
    private var activeLocalProbeSh: FloatArray? = null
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
    private val refractionGuardBandSync = RefractionGuardBandSync()

    private fun syncRefractionGuardBand(enabled: Boolean) {
        if (refractionGuardBandSync.update(enabled)) {
            monoRefractionTargetValid = false
            leftRefractionTargetValid = false
            rightRefractionTargetValid = false
        }
        refractionPass.setGuardBandEnabled(enabled)
        refractionPassLeft?.setGuardBandEnabled(enabled)
        refractionPassRight?.setGuardBandEnabled(enabled)
    }

    private fun ensureStereoRefractionPasses(): Pair<RefractionPass, RefractionPass> {
        val left = refractionPassLeft ?: RefractionPass(
            engine,
            scene,
            camera,
            textureDestroyer = textureDestroyer,
            guardBandEnabled = refractionGuardBandSync.enabled,
        ).also { refractionPassLeft = it }
        val right = refractionPassRight ?: RefractionPass(
            engine,
            scene,
            camera,
            textureDestroyer = textureDestroyer,
            guardBandEnabled = refractionGuardBandSync.enabled,
        ).also { refractionPassRight = it }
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
        when {
            name == "beacon" -> {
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

            name == RenderTierPolicy.MATERIAL_WATER_LIT -> {
                environmentRenderer.onWaterLitMaterialAttached()
                waterPrimRenderer.onWaterLitMaterialAttached()
                lastEnv = 0L
                waterPrimSyncCache.clear()
                sunShadowsDirty = true
                forceSync = true
            }

            WorldRenderOptimization.shouldForceSyncOnOptionalMaterialAttach(name) -> {
                forceSync = true
            }
        }
        return true
    }

    /**
     * Returns optional or tier-deferred materials enabled for [tier] that are not yet loaded on
     * this renderer (used by `WorldScreen` on runtime [DeviceTier] upgrades).
     */
    internal fun missingMaterialsForTier(tier: DeviceTier): List<String> = if (destroyed) emptyList() else materials.missingMaterialsForTier(tier)

    /**
     * Trigger background Filament shader variant warmup for an attached optional material.
     * Safe to invoke after [destroy] (no-op returning `false`).
     */
    internal fun warmOptionalMaterialVariant(name: String): Boolean {
        if (destroyed || !shaderVariantWarmupSupported) return false
        val scheduled = materials.warmOptionalVariant(
            name = name,
            handler = mainHandler,
            ssrEnabled = appliedQualityPostOptions?.ssrEnabled ?: ssrEnabled,
            vsmEnabled = shadowsSupported && appliedViewQualityPlan?.shadowType == FilamentShadowType.PCSS,
            allowShadows = shadowsSupported,
            allowSkinning = gpuSkinningSupported,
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
        if (destroyed || !shaderVariantWarmupSupported) return
        val scheduled = materials.warmCoreVariants(
            handler = mainHandler,
            ssrEnabled = appliedQualityPostOptions?.ssrEnabled ?: ssrEnabled,
            vsmEnabled = shadowsSupported && appliedViewQualityPlan?.shadowType == FilamentShadowType.PCSS,
            allowTwoPassBlend = isTwoPassBlendAllowed(),
            allowShadows = shadowsSupported,
            allowSkinning = gpuSkinningSupported,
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
    private val avatarRevealCoordinator = SharedAvatarRevealCoordinator()
    private val pendingRiggedAttachmentOwners = HashSet<Long>()

    private class AvatarSilhouetteOverlay(
        val entity: Int,
        val materialInstance: MaterialInstance,
        val ownsMaterialInstance: Boolean,
        val isGpuSkinned: Boolean,
        val boneCount: Int,
        val appliedHiddenMask: BooleanArray,
        var appliedPoseRevision: Long = Long.MIN_VALUE,
    )

    private val avatarSilhouetteOverlays = HashMap<Long, AvatarSilhouetteOverlay>()
    private val loadingAvatarSilhouetteMaterials = HashMap<Long, Pair<MaterialInstance, Boolean>>()
    private val ibl = IndirectLightManager()
    private val reflections = ReflectionsManager(
        Skybox.Builder().color(lighting.sky[0], lighting.sky[1], lighting.sky[2], 1f).build(engine),
        stagingPool = sharedPool.textureStagingPool,
        textureDestroyer = textureDestroyer,
        gpuPrefilterPass = if (gpuMipmapGenerationSupported) cubemapGgxPrefilterPass else null,
        allowGpuPrefilter = gpuMipmapGenerationSupported,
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
    private var appliedSunShadowFar: Float = Float.NaN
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
    private var appliedResolvedTaaOptions: FilamentTaaQualityPlan? = null
    private var appliedResolvedSsaoOptions: ResolvedWorldViewSsaoOptions? = null
    private var appliedSsctLightDirection: FloatArray? = null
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
        maxTextureDimension = effectiveTerrainMaxTextureDimension(),
        textureDestroyer = textureDestroyer,
        useLitMaterial = litMaterialSupported,
    )

    private fun effectiveTerrainMaxTextureDimension(): Int = if (gpuMipmapGenerationSupported) {
        textureFetcherRef.maxDimension
    } else {
        minOf(textureFetcherRef.maxDimension, TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED)
    }
    private val particleBatches = HashMap<Pair<UUID, Boolean>, Pair<ParticleBatch, MaterialInstance>>()
    private val particleTextureApplied = HashSet<Pair<UUID, Boolean>>()
    private val particleBatchTextures = HashMap<Pair<UUID, Boolean>, Texture>()
    private val particleBatchDepthTextures = HashMap<Pair<UUID, Boolean>, Texture?>()
    private val particleSceneIrradiance = FloatArray(3) { 1f }
    private var activeParticleSceneDepthTexture: Texture? = null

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

    private val cubemapCapture = CubemapCaptureCoordinator()
    private var activeFrameCubemapToken: CubemapCaptureCoordinator.FrameToken = CubemapCaptureCoordinator.FrameToken.NONE

    /** Optional 360-degree cubemap face pose override while capturing a panorama. */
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

    /** Callback invoked on the main thread when the user taps an object or avatar in the 3D world. */
    @Volatile override var onWorldPick: ((PickHit) -> Unit)? = null

    @Volatile override var onStylusContextMenu: ((PickHit) -> Unit)? = null

    /** When true, viewport touch controller defers single-tap confirmation to detect double-taps. */
    @Volatile override var doubleTapLandEnabled: Boolean = false

    /** Live Shared Media enabled flag synced from `AudioSettings.mediaOn`. */
    @Volatile override var sharedMediaEnabled: Boolean = true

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
    override val projectedScriptErrorBadges: StateFlow<List<ProjectedScriptErrorBadge>> get() = projectedLabels.projectedScriptErrorBadges

    private val gizmoController = ViewportGizmoController(
        scene = session.scene,
        ownLocalIdProvider = { ownLocalId },
        avatarPoseProvider = { avatarRenderer.poseFor(it) },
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

    /** Callback invoked on the main thread with front-to-back diagnostic ray hits when [diagnosticPickMode] is true. */
    @Volatile override var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)? = null

    override fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) {
        renderDebugFilter = transform(renderDebugFilter)
        forceSync = true
    }

    override fun resetRenderDebugFilter(preserveMouselookPref: Boolean) {
        val mouselookPref = if (preserveMouselookPref) {
            renderDebugFilter.mouselookSelfVisibility
        } else {
            MouselookSelfVisibility.HIDE_ALL
        }
        renderDebugFilter = RenderDebugFilter(mouselookSelfVisibility = mouselookPref)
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
            deviceTier = deviceTier,
        )
        lastResolvedBudget = profile
        pendingBudget.request(profile)
        sharedPool.applyBudgetProfile(profile)
    }

    /** Configure max avatar complexity (ARC) and per-avatar JellyDoll overrides. */
    override fun setAvatarComplexitySettings(maxArc: Int, overrides: Map<UUID, AvatarRenderOverride>) {
        avatarRenderer.maxAvatarComplexity = maxArc
        avatarRenderer.avatarOverrides = overrides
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
        avatarRenderer.griefGuard = coordinator
    }

    override fun setGriefPanicShieldActive(active: Boolean) {
        if (griefPanicShieldActive == active) return
        griefPanicShieldActive = active
        avatarRenderer.forceJellyDollNonSelf = active
        forceSync = true
    }

    override fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport? = avatarRenderer.complexityReportFor(avatarId)

    override var onSelfComplexityUpdated: ((AvatarComplexityReport?) -> Unit)?
        get() = avatarRenderer.onSelfComplexityUpdated
        set(value) {
            avatarRenderer.onSelfComplexityUpdated = value
        }

    override fun selfComplexityReport(): AvatarComplexityReport? = avatarRenderer.selfComplexityReport()

    private var lastAppliedFov = 60.0
    private var lastStereoApplied = false
    private var screenOverlayLayerEnabled = true

    @Volatile private var lastCameraPose = CameraPose(Vec3(120f, 128f, 32f), Vec3(128f, 128f, 31f), Vec3(0f, 0f, 1f))
    private val pickingSupport = SharedWorldPickingSupport(
        session.scene,
        meshes,
        sculpts,
        sharedPool,
        lodFactorProvider = { lodFactor },
        animeshPoseProvider = { avatarRenderer.animeshPoseFor(it) },
        avatarPoseProvider = { avatarRenderer.poseFor(it) },
        heightmapProvider = { session.heightmap },
    )
    private var frustumCuller: FrustumCuller? = null
    private val freezeFrameClock = FreezeFrameClock()
    private var lastFreezeRegionHandle: Long = 0L
    private val elapsedSeconds: Float
        get() = freezeFrameClock.elapsedSeconds
    private val envTimeSeconds: Float
        get() = freezeFrameClock.envTimeSeconds
    private var beaconEntity: Int = 0
    private var lastParcelOverlayVersion: Int = -1
    private var lastParcelTerrainVersion: Int = -1
    private var lastParcelShowPropertyLines: Boolean = false
    private var lastParcelShowLandOwners: Boolean = false
    private var lastParcelBanLineMode: BanLineMode = BanLineMode.HIDE
    private var lastParcelAvatarCellX: Int = -1
    private var lastParcelAvatarCellY: Int = -1
    private val parcelOverlayEntities = ArrayList<Int>()
    private val parcelOverlayFaces = ArrayList<GpuFace>()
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
    private val firstFrameCompletedRunnable: Runnable = Runnable {
        if (destroyed) return@Runnable
        clearFirstFrameCallback()
        val _ = firstFrameGate.onBackendFrameCompleted()
    }
    private val firstFrameCallbackTracker = FirstFrameSwapChainCallbackTracker<SwapChain>(
        attachCallback = { sc -> sc.setFrameCompletedCallback(mainHandler, firstFrameCompletedRunnable) },
        detachCallback = { sc -> sc.setFrameCompletedCallback(null, null) },
        cancelPendingRunnable = { mainHandler.removeCallbacks(firstFrameCompletedRunnable) },
    )
    private val monoOffscreenTargetSize = MonoOffscreenTargetSizeCoordinator()

    private fun clearFirstFrameCallback() {
        firstFrameCallbackTracker.clear()
    }

    private fun clearFirstFrameCallbackIfMatches(swapChain: SwapChain) {
        val _ = firstFrameCallbackTracker.clearIfMatches(swapChain)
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

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android
     * emulator), where Filament's post-processing programs fail to compile and
     * abort the process (FXAA in Publish #645, `blitLow` in Publish #646). The
     * whole post-processing stage, dynamic-resolution upscaling, screen-space
     * refraction, and the HUD's translucent final blit stay off there; Vulkan
     * and real GPUs keep them. Resolved once at construction: the renderer
     * identity cannot change for this engine's life.
     */
    private val postProcessingSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context)

    /**
     * User dynamic-sky IBL toggle, hard-gated off where post-processing cannot
     * run (Publish #650): the reflections cubemap rebuild, its GPU GGX
     * prefilter passes, the local-probe capture, and the custom water
     * refraction pass are all offscreen multi-pass renders through the same
     * translator that wedged the soak at teleport-cycle-1 with shadows,
     * post-processing, and GPU skinning already gated. The flat-colour
     * skybox, ambient/directional lighting, and analytic water paths -- the
     * existing dynamicSkyIbl-off / shadowDetail-0 fallbacks -- stand alone
     * there; Vulkan and real GPUs keep every pass.
     */
    private val effectiveDynamicSkyIbl: Boolean
        get() = dynamicSkyIbl && postProcessingSupported

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android
     * emulator), where Filament's GPU-skinning variant -- first reached through
     * the built-in depth/shadow material, "Filament Default Material" -- exceeds
     * the 256-vector vertex uniform budget and aborts the process
     * (Publish #648). System avatar bodies and rigged meshes then take the
     * existing CPU skinning path, which renders the same posed geometry with
     * no skinning variant in any pass; Vulkan and real GPUs keep GPU skinning.
     * Resolved once at construction, like [postProcessingSupported].
     */
    private val gpuSkinningSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isGpuSkinningSupportedOnOpenGlEs(context)

    /**
     * False only on software OpenGL ES renderers, where `CONFIG_MAX_INSTANCES` uniform arrays can
     * exceed the 256 vertex uniform vector cap; static prims render individually instead.
     */
    private val staticInstancingSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isStaticInstancingSupportedOnOpenGlEs(context)

    /** User GPU-skinning toggle, hard-gated off where the variant cannot compile. */
    private val effectiveGpuSkinningEnabled: Boolean
        get() = gpuSkinningEnabled && gpuSkinningSupported

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android
     * emulator), where Filament shadow mapping -- CSM cascades and spot maps
     * drawn through the built-in depth material, shadow-sampling variants in
     * every lit material, and screen-space contact shadows -- hangs the
     * process under the translator (Publish #649: teleport-cycle-3, then no
     * logcat for 114 s until the instrumentation run was killed). Sun/spot
     * shadow detail resolves to 0 there, the view never enables shadowing,
     * and no renderable casts or receives shadows, so no depth or
     * shadow-sampling variant is ever compiled; Vulkan and real GPUs keep
     * shadows. Resolved once at construction, like [postProcessingSupported].
     */
    private val shadowsSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isShadowsSupportedOnOpenGlEs(context)

    /**
     * False only on software OpenGL ES renderers (SwiftShader/llvmpipe/Android emulator), where
     * eager background `Material.compile(HIGH, ...)` floods Filament's compiler thread with 180+
     * GLSL variant compilations (including `SKINNING` and `SHADOW_RECEIVER` variants) and wedges
     * or aborts the multi-teleport soak. Resolved once at construction, like [shadowsSupported].
     */
    private val shaderVariantWarmupSupported: Boolean =
        activeFilamentApi != FilamentBackendApi.OPENGL_ES ||
            RenderBackendProbe.isShaderVariantWarmupSupportedOnOpenGlEs(context)

    /** User shadow detail, hard-gated to 0 where shadow mapping cannot run. */
    private val effectiveShadowDetail: Int
        get() = WorldRenderOptimization.resolveEffectiveShadowDetail(shadowDetail, shadowsSupported)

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

    /** Whether glTF 2.0 PBR materials and PBR terrain layers are active (auto-disabled on Vulkan < 1.2). */
    @Volatile override var pbrMaterialsEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                forceSync = true
            }
        }

    private var lastPbrMaterialsEnabled: Boolean = true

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
                val isoChanged = field.isolateSelfOnly != value.isolateSelfOnly ||
                    field.studioBackdrop.isTransparentPassthrough != value.studioBackdrop.isTransparentPassthrough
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
                avatarRenderer.selfPoserPositionOverrides = AvatarPoser.toPositionOffsetMap(value)
            }
        }

    /** Ephemeral live camera facial overrides for the local avatar (never mutates [avatarPoseState]). */
    @Volatile override var selfLiveFaceOverrides: app.linkpoint.core.scene.LiveFacialOverride =
        app.linkpoint.core.scene.LiveFacialOverride.EMPTY
        set(value) {
            if (freezeFrameEnabled) return
            if (field != value) {
                field = value
                avatarRenderer.selfLiveFaceOverrides = value
            }
        }

    /** Ephemeral per-avatar voice lip-sync overrides keyed by resident UUID. */
    @Volatile override var voiceLipSyncOverrides: Map<UUID, app.linkpoint.core.scene.LiveFacialOverride> = emptyMap()
        set(value) {
            if (freezeFrameEnabled) return
            if (field != value) {
                field = value
                avatarRenderer.voiceLipSyncOverrides = value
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
                sunShadowsDirty = true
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
        textureFetcherRef, { id -> if (pbrMaterialsEnabled) materialFetcher.peek(id) else null },
        maxWarmQueueSize = MAX_PREDICTIVE_WARM_QUEUE,
        useSrgbForColorTextures = true,
    )

    // ---- HUD state (multi-HUD anchored compositor; rendered by [hudRenderer]) ---------------
    private val hudRenderer = HudRenderer(
        engine = engine,
        session = session,
        meshes = meshes,
        sculpts = sculpts,
        host = this,
        mediaEnabledProvider = { sharedMediaEnabled },
        translucentBlendSupported = postProcessingSupported,
    )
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
        mediaEnabledProvider = { sharedMediaEnabled },
        onHudStateMutated = onHudStateMutated,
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

    internal val effectiveVisibleHudIds: List<Long> get() = hudControls.effectiveVisibleHudIds

    override fun onRlvaRestrictionsChanged() {
        val _ = hudControls.syncRlvaHudRestrictions()
    }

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

    override fun bringHudToFront(id: Long): Boolean = hudControls.bringHudToFront(id)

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
    private var lastBudgetAllowSecondaryMaps: Boolean = true
    private var sunShadowsDirty: Boolean = false

    private class HdrCaptureGpuResources(
        val colorTexture: Texture,
        val depthTexture: Texture,
        val renderTarget: RenderTarget,
        val hdrView: View,
    ) {
        private val released = AtomicBoolean(false)

        fun release(engine: Engine, textureDestroyer: FilamentTextureDestroyer) {
            if (!released.compareAndSet(false, true)) return
            val _ = runCatching { engine.destroyView(hdrView) }
            val _ = runCatching { engine.destroyRenderTarget(renderTarget) }
            textureDestroyer.enqueue(colorTexture)
            textureDestroyer.enqueue(depthTexture)
        }
    }

    private class PendingHdrCaptureRequest(
        val maxEdgePx: Int,
        private val onComplete: (HdrLinearFrame?) -> Unit,
    ) {
        val cancelled = AtomicBoolean(false)
        private val completed = AtomicBoolean(false)

        fun finish(frame: HdrLinearFrame?) {
            if (completed.compareAndSet(false, true)) {
                onComplete(frame)
            }
        }
    }

    private val pendingHdrCapture = AtomicReference<PendingHdrCaptureRequest?>(null)
    private val inFlightHdrResources: MutableSet<HdrCaptureGpuResources> =
        Collections.synchronizedSet(mutableSetOf())
    private var cachedRgba16fRenderable: Boolean? = null

    /** True when the live viewport color grading is currently outputting Display P3. */
    override val isDisplayP3OutputActive: Boolean
        get() = appliedColorGradingProfile?.outputColorSpace == DisplayOutputColorSpace.DISPLAY_P3

    /**
     * Returns true when this device, OS version (API 34+), power mode, and Filament GPU backend
     * support on-demand offscreen `RGBA16F` linear HDR snapshot capture.
     */
    override fun isHdrSnapshotEligible(batterySaverActive: Boolean): Boolean = isHdrSnapshotRenderStateEligible(
        deviceTier = deviceTier,
        batterySaverActive = batterySaverActive,
        started = started,
        destroyed = destroyed,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        stereoPreviewEnabled = stereoPreviewEnabled,
        cubemapCaptureActive = cubemapPoseOverride != null,
        externalDisplayOnlyMode = externalDisplayOnlyMode,
        externalViewportWidth = externalViewportWidth,
        externalViewportHeight = externalViewportHeight,
    ) && isRgba16fColorAttachmentSupported()

    private fun isRgba16fColorAttachmentSupported(): Boolean {
        cachedRgba16fRenderable?.let { return it }
        val supported = runCatching {
            Texture.isTextureFormatSupported(engine, Texture.InternalFormat.RGBA16F) &&
                Texture.isTextureFormatMipmappable(engine, Texture.InternalFormat.RGBA16F)
        }.getOrDefault(false)
        cachedRgba16fRenderable = supported
        return supported
    }

    /**
     * Queue a one-shot offscreen linear `RGBA16F` Filament render pass on the next frame and
     * asynchronously read back the half-float pixels via `Renderer.readPixels`.
     *
     * Releases all temporary GPU textures, `RenderTarget`, and native readback buffers on both
     * completion and cancellation. Returns `null` when ineligible or timed out so callers fall
     * back cleanly to the standard SDR `PixelCopy` path.
     */
    override suspend fun captureHdrLinearFrame(
        maxEdgePx: Int,
        timeoutMs: Long,
    ): HdrLinearFrame? {
        if (!isHdrSnapshotEligible(effectiveBatterySaver)) return null
        val clampedMaxEdge = maxEdgePx.coerceIn(64, 2048)
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<HdrLinearFrame?> { cont ->
                val request = PendingHdrCaptureRequest(
                    maxEdgePx = clampedMaxEdge,
                    onComplete = { frame ->
                        if (cont.isActive) cont.resume(frame)
                    },
                )
                val previous = pendingHdrCapture.getAndSet(request)
                if (previous != null) {
                    previous.cancelled.set(true)
                    previous.finish(null)
                }
                cont.invokeOnCancellation {
                    request.cancelled.set(true)
                    val _ = pendingHdrCapture.compareAndSet(request, null)
                }
            }
        }
    }

    private fun executeOffscreenHdrCapturePass(
        request: PendingHdrCaptureRequest,
        srcW: Int,
        srcH: Int,
    ) {
        if (request.cancelled.get() || destroyed || !isHdrSnapshotEligible(effectiveBatterySaver)) {
            request.finish(null)
            return
        }
        if (srcW <= 0 || srcH <= 0) {
            request.finish(null)
            return
        }
        val longest = maxOf(srcW, srcH)
        val (capW, capH) = if (longest > request.maxEdgePx) {
            val scale = request.maxEdgePx.toDouble() / longest.toDouble()
            (srcW * scale).roundToInt().coerceAtLeast(1) to (srcH * scale).roundToInt().coerceAtLeast(1)
        } else {
            srcW to srcH
        }

        var colorTex: Texture? = null
        var depthTex: Texture? = null
        var hdrTarget: RenderTarget? = null
        var hdrView: View? = null
        var resources: HdrCaptureGpuResources? = null
        var submitted = false

        try {
            val builtColor = Texture.Builder()
                .width(capW)
                .height(capH)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.RGBA16F)
                .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.BLIT_SRC)
                .build(engine)
            colorTex = builtColor
            val builtDepth = Texture.Builder()
                .width(capW)
                .height(capH)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.DEPTH24)
                .usage(Texture.Usage.DEPTH_ATTACHMENT)
                .build(engine)
            depthTex = builtDepth
            val builtTarget = RenderTarget.Builder()
                .texture(RenderTarget.AttachmentPoint.COLOR0, builtColor)
                .texture(RenderTarget.AttachmentPoint.DEPTH, builtDepth)
                .build(engine)
            hdrTarget = builtTarget

            // Render active camera view through a dedicated linear HDR View (post-processing
            // disabled so Filament writes scene-referred radiance > 1.0 directly into RGBA16F
            // without mutating the main viewport View).
            val builtView = engine.createView().apply {
                scene = this@WorldRenderer.scene
                camera = this@WorldRenderer.camera
                renderTarget = builtTarget
                viewport = Viewport(0, 0, capW, capH)
                isPostProcessingEnabled = false
                isShadowingEnabled = view.isShadowingEnabled
                shadowType = view.shadowType
                fogOptions = view.fogOptions
                antiAliasing = View.AntiAliasing.NONE
                isScreenSpaceRefractionEnabled = false
                dithering = View.Dithering.NONE
                dynamicResolutionOptions = View.DynamicResolutionOptions().apply {
                    enabled = false
                }
                setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
                setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, true)
                setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
            }
            hdrView = builtView

            val gpuResources = HdrCaptureGpuResources(builtColor, builtDepth, builtTarget, builtView)
            resources = gpuResources

            renderer.render(builtView)

            val byteCount = capW * capH * 8
            val allocatedBuffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
            var directBuffer: ByteBuffer? = allocatedBuffer
            val exposureEv = appliedCinematicGrade?.exposureEv ?: 0f
            val _ = inFlightHdrResources.add(gpuResources)

            renderer.readRenderTargetPixels(
                renderTarget = builtTarget,
                xOffset = 0,
                yOffset = 0,
                width = capW,
                height = capH,
                buffer = allocatedBuffer,
                format = Texture.Format.RGBA,
                type = Texture.Type.HALF,
                callbackExecutor = { runnable -> val _ = mainHandler.post(runnable) },
            ) {
                try {
                    val buf = directBuffer
                    if (request.cancelled.get() || destroyed || buf == null) {
                        request.finish(null)
                    } else {
                        val copy = ByteArray(byteCount)
                        buf.rewind()
                        buf.get(copy)
                        request.finish(
                            HdrLinearFrame(
                                halfFloatRgba = copy,
                                width = capW,
                                height = capH,
                                exposureEv = exposureEv,
                                isBottomUp = true,
                            ),
                        )
                    }
                } catch (_: Exception) {
                    request.finish(null)
                } finally {
                    directBuffer = null
                    val _ = inFlightHdrResources.remove(gpuResources)
                    gpuResources.release(engine, textureDestroyer)
                }
            }
            submitted = true
        } catch (_: Exception) {
            request.finish(null)
        } finally {
            if (!submitted) {
                val res = resources
                if (res != null) {
                    val _ = inFlightHdrResources.remove(res)
                    res.release(engine, textureDestroyer)
                } else {
                    hdrView?.let { val _ = runCatching { engine.destroyView(it) } }
                    hdrTarget?.let { val _ = runCatching { engine.destroyRenderTarget(it) } }
                    colorTex?.let { textureDestroyer.enqueue(it) }
                    depthTex?.let { textureDestroyer.enqueue(it) }
                }
                request.finish(null)
            }
        }
    }

    private fun effectiveDrawDistanceMeters(): Float = WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(
        userDrawDistanceMeters = drawDistanceMeters,
        drawDistanceScale = currentBudget.drawDistanceScale,
    )

    @Volatile private var lastEffectiveMaxAvatarComplexity: Int = Int.MIN_VALUE

    private fun effectiveMaxDrawnObjects(): Int = WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(
        userMaxDrawnObjects = maxDrawnObjects,
        drawnObjectsScale = currentBudget.drawnObjectsScale,
    )

    internal fun effectiveMaxAvatarComplexity(): Int = WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(
        userMaxAvatarComplexity = avatarRenderer.maxAvatarComplexity,
        avatarComplexityScale = currentBudget.avatarComplexityScale,
        deviceTier = deviceTier,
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
        // planar mirror prims live on layer 2, non-shadow-casting effects/translucent
        // prims live on layer 3, and mono screen-space overlays (god rays) live on
        // layer 4, so opt the main View into all four (see WaterRenderLayers).
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.SCREEN_OVERLAY_LAYER, true)
        view.shadowType = View.ShadowType.PCF
        view.isShadowingEnabled = sunShadowsEnabled(effectiveShadowDetail)
        view.colorGrading = neutralFallbackColorGrading
        view.isPostProcessingEnabled = postProcessingSupported
        view.isScreenSpaceRefractionEnabled = postProcessingSupported
        view.antiAliasing = if (postProcessingSupported) View.AntiAliasing.FXAA else View.AntiAliasing.NONE
        view.dithering = if (postProcessingSupported && RenderTierPolicy.forTier(deviceTier).dithering == FilamentDithering.TEMPORAL) {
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
            environmentRenderer.onBeforeDestroyTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode)
            waterPrimRenderer.onBeforeDestroyTexture(oldTexture, replacement)
            terrain.onBeforeDestroyTexture(oldTexture, replacement)
            rebindParticleBatchTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode)
            if (replacement == null) {
                invalidateEvictedTexture(textureId)
                if (activeBoundProjector?.texture == textureId) {
                    lightSyncGate.invalidate()
                }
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
            dynamicResolutionSupported = postProcessingSupported,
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
        val previousEffectiveArc = effectiveMaxAvatarComplexity()
        val syncResult = framePacing.syncDisplayTelemetry(
            telemetry = telemetry,
            vsyncMode = vsyncMode,
            // Software OpenGL ES rasterises on the CPU; pacing it at the
            // display refresh saturates the host until unrelated threads
            // stop scheduling (Publish #661/#662 soak wedges, watchdog
            // heartbeat silent). 24 FPS is the existing lowest user cap.
            frameRateCap = if (postProcessingSupported) frameRateCap else FrameRateCap.FPS_24,
            batterySaverEnabled = batterySaverEnabled,
            forceSync = force,
        )
        lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = previousEffectiveArc,
            userMaxAvatarComplexity = avatarRenderer.maxAvatarComplexity,
            avatarComplexityScale = currentBudget.avatarComplexityScale,
            deviceTier = deviceTier,
        ) {
            forceSync = true
        }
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
            val activeFrameRateSurface = if (externalDisplayOnlyMode && externalSurfaceView?.holder?.surface?.isValid == true) {
                externalSurfaceView?.holder?.surface
            } else {
                attachedSurface?.holder?.surface
            }
            if (postProcessingSupported) {
                applySurfaceFrameRate(activeFrameRateSurface, decision)
            }
            performanceHintController.updateTargetFps(decision.targetFps)
            stats = stats.copy(
                vsyncStatus = decision.statusBadge,
                targetFps = decision.targetFps.roundToInt(),
            )
        }
        if (syncResult.preferPowerEfficiencyChanged || syncResult.vsyncDirty) {
            performanceHintController.setPreferPowerEfficiency(syncResult.preferPowerEfficiency)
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
        Geometry.transform(px, py, pz, qx, qy, qz, qw, sx, sy, sz, out = scratchTx)
        if (scratchTx.contentEquals(d.tx)) {
            return false
        }
        scratchTx.copyInto(d.tx, destinationOffset = 0, startIndex = 0, endIndex = 16)
        d.appliedAttachmentTransformSignature = SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
        d.worldCenterPos = Vec3(px, py, pz)
        d.worldCenterRot = Quat(qx, qy, qz, qw)
        d.appliedScale = Vec3(sx, sy, sz)
        d.worldHalfExtents = Vec3(
            maxOf(0.04f, abs(sx) * d.localHalfExtents.x),
            maxOf(0.04f, abs(sy) * d.localHalfExtents.y),
            maxOf(0.04f, abs(sz) * d.localHalfExtents.z),
        )
        d.cullingWorldHalfExtents = Vec3(
            maxOf(0.04f, abs(sx) * d.cullingLocalHalfExtents.x),
            maxOf(0.04f, abs(sy) * d.cullingLocalHalfExtents.y),
            maxOf(0.04f, abs(sz) * d.cullingLocalHalfExtents.z),
        )
        WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(d.entity, d.blendEntity) { ent ->
            tm.setTransform(tm.getInstance(ent), d.tx)
        }
        return true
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
        SurfaceCallbackPolicy.attach(
            previousSurface = attachedSurface,
            newSurface = sv,
            holderOf = { it.holder },
            removeCallback = { it.removeCallback(this) },
            addCallback = { it.addCallback(this) },
            onReplaceSurface = {
                frameMetricsBridge.detach()
                surfaceFrameRateApplier.reset()
                swapChainCoordinator.onSurfaceDestroyed()
                framePacing.resetPresentedTimestamp()
                viewportWidth = 0
                viewportHeight = 0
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

    override val supportsExternalPresentationDisplay: Boolean = true

    override val supportsCameraPassthrough: Boolean
        get() = postProcessingSupported

    @Volatile override var onCameraPassthroughRecenter: (() -> Unit)? = null

    @Volatile override var externalDisplayOnlyMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                val targetDisplay = if (value) {
                    externalDisplay ?: externalSurfaceView?.display ?: attachedSurface?.display
                } else {
                    attachedSurface?.display
                }
                displayPowerMonitor.updateDisplay(targetDisplay)
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
                lastAppliedFov = -1.0
            }
        }

    @Volatile override var showWornHudsOnExternalDisplay: Boolean = false

    @Volatile private var externalSurfaceView: SurfaceView? = null

    @Volatile private var externalDisplay: Display? = null

    @Volatile private var externalViewportWidth: Int = 0

    @Volatile private var externalViewportHeight: Int = 0

    @Volatile private var onExternalSurfaceReadyChanged: ((ready: Boolean, widthPx: Int, heightPx: Int) -> Unit)? = null

    override fun attachExternalDisplay(
        surfaceView: SurfaceView,
        display: Display?,
        onSurfaceReadyChanged: ((ready: Boolean, widthPx: Int, heightPx: Int) -> Unit)?,
    ) {
        if (destroyed) return
        val previous = externalSurfaceView
        if (previous != null && previous !== surfaceView) {
            detachExternalDisplay()
        }
        externalSurfaceView = surfaceView
        externalDisplay = display ?: surfaceView.display
        onExternalSurfaceReadyChanged = onSurfaceReadyChanged
        surfaceView.holder.addCallback(externalSurfaceCallback)
        val holder = surfaceView.holder
        if (holder.surface?.isValid == true) {
            val _ = swapChainCoordinator.onExternalSurfaceCreated {
                engine.createSwapChain(holder.surface, SwapChainFlags.CONFIG_DEFAULT)
            }
            if (surfaceView.width > 0 && surfaceView.height > 0) {
                externalViewportWidth = surfaceView.width
                externalViewportHeight = surfaceView.height
            }
            onExternalSurfaceReadyChanged?.invoke(
                externalViewportWidth > 0 && externalViewportHeight > 0,
                externalViewportWidth,
                externalViewportHeight,
            )
        }
        if (externalDisplayOnlyMode) {
            displayPowerMonitor.updateDisplay(externalDisplay ?: surfaceView.display)
        }
        vsyncDirty = true
    }

    override fun detachExternalDisplay() {
        val previous = externalSurfaceView
        externalSurfaceView = null
        externalDisplay = null
        externalViewportWidth = 0
        externalViewportHeight = 0
        val readyCallback = onExternalSurfaceReadyChanged
        onExternalSurfaceReadyChanged = null
        previous?.holder?.removeCallback(externalSurfaceCallback)
        val _ = swapChainCoordinator.onExternalSurfaceDestroyed()
        surfaceFrameRateApplier.reset()
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        vsyncDirty = true
        lastAppliedFov = -1.0
        readyCallback?.invoke(false, 0, 0)
    }

    private fun isExternalSurfaceReady(): Boolean {
        val sv = externalSurfaceView ?: return false
        return sv.holder.surface?.isValid == true &&
            externalViewportWidth > 0 &&
            externalViewportHeight > 0
    }

    private fun setScreenOverlayLayerEnabled(enabled: Boolean) {
        if (screenOverlayLayerEnabled == enabled) return
        screenOverlayLayerEnabled = enabled
        view.setLayerEnabled(WaterRenderLayers.SCREEN_OVERLAY_LAYER, enabled)
    }

    private fun dispatchPostFrameVideoRecorder(
        displayWidth: Int,
        displayHeight: Int,
        displayAspect: Double,
        frameTimeNanos: Long,
    ) {
        val activeRecorder = videoRecorder
        val currentVideoState = activeRecorder?.state?.value?.state
        if (activeRecorder != null &&
            (
                currentVideoState == VideoRecordingState.RECORDING ||
                    currentVideoState == VideoRecordingState.ARMED_REPLAY ||
                    currentVideoState == VideoRecordingState.STARTING
                )
        ) {
            val powerState = displayPowerMonitor.telemetry.value.powerState
            val sampledFreeBytes = activeRecorder.sampleFreeStorageBytesIfDue(frameTimeNanos)
            val stopTrigger = if (currentVideoState == VideoRecordingState.ARMED_REPLAY) {
                val liveReplayDecision = evaluateReplayBufferPolicy()
                val trigger = VideoRecordingPolicy.evaluateActiveReplayDisarmReason(
                    decision = liveReplayDecision,
                    availableStorageBytes = sampledFreeBytes,
                    isSevereThermal = powerState.isSevereThermal,
                    lowStorageStopFloorBytes = activeRecorder.activeLowStorageStopFloorBytes,
                    activeResolution = activeRecorder.activeResolution.toPolicyCap(),
                    activeBitrateBps = activeRecorder.activeBitrateBps,
                    activeBufferMaxBytes = activeRecorder.activeReplayBufferMaxBytes,
                )
                if (trigger != null && liveReplayDecision.blockReason != null) {
                    _videoRecordingState.update {
                        it.copy(
                            lastBlockReason = liveReplayDecision.blockReason,
                        )
                    }
                }
                trigger
            } else {
                val liveDecision = evaluateVideoRecordingPolicy()
                VideoRecordingPolicy.evaluateActiveStopReason(
                    decision = liveDecision,
                    activeMaxDurationMs = activeRecorder.activeMaxDurationMs,
                    elapsedMs = activeRecorder.currentElapsedMs(frameTimeNanos),
                    availableStorageBytes = sampledFreeBytes,
                    isSevereThermal = powerState.isSevereThermal,
                    lowStorageStopFloorBytes = activeRecorder.activeLowStorageStopFloorBytes,
                    activeResolution = activeRecorder.activeResolution.toPolicyCap(),
                    activeBitrateBps = activeRecorder.activeBitrateBps,
                )
            }
            if (stopTrigger != null) {
                activeRecorder.stop(stopTrigger.toVideoStopReason())
            } else if (cubemapPoseOverride == null && !stereoPreviewEnabled) {
                val _ = activeRecorder.renderFrameIfDue(
                    renderer = renderer,
                    view = view,
                    camera = camera,
                    fovDegrees = fovDegrees,
                    displayWidth = displayWidth,
                    displayHeight = displayHeight,
                    displayAspect = displayAspect,
                    near = CAMERA_NEAR,
                    far = CAMERA_FAR,
                    frameTimeNanos = frameTimeNanos,
                )
            }
        } else if (activeRecorder != null && currentVideoState == VideoRecordingState.ERROR) {
            activeRecorder.cleanupPendingFaultOnFilamentThread()
        }
    }

    /**
     * Renders the 3D scene directly onto the external `Presentation` [SwapChain] while skipping
     * redundant primary-screen 3D rendering in Touch Cockpit mode.
     */
    private fun renderExternalOnlyFrame(
        extSc: SwapChain,
        frameTimeNanos: Long,
    ) {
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
        val extW = externalViewportWidth
        val extH = externalViewportHeight
        val extAspect = extW.toDouble() / extH.coerceAtLeast(1)
        val workStartNs = System.nanoTime()
        val _ = gpuFenceTracker.pollCompleted(workStartNs)
        frameSyncPhaseNs = 0L
        frameAvatarSkinPhaseNs = 0L
        frameUiPhaseNs = 0L
        frameSwapPhaseNs = 0L
        pssSampler.requestSampleIfDue(frameTimeNanos)
        if (!beginFrameBackoff.shouldAttemptBeginFrame(bypassForCapture = capturingCubemap)) {
            return
        }
        if (renderer.beginFrame(extSc, frameTimeNanos)) {
            beginFrameBackoff.onBeginFrameAccepted()
            consecutiveSkippedBeginFrames = 0L
            if (!firstFrameGate.hasCompleted && shouldUseNativeFirstFrameCallback(postProcessingSupported)) {
                firstFrameCallbackTracker.attachIfNeeded(extSc)
            }
            framePacing.lastRenderedFrameNanos = frameTimeNanos
            val dt = if (lastFrame == 0L) 0.016f else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastFrame = frameTimeNanos
            try {
                update(dt, frameTimeNanos)
                runPreViewFramePasses(renderer)
                view.viewport = Viewport(0, 0, extW, extH)
                camera.setProjection(
                    fovDegrees.toDouble(),
                    extAspect,
                    CAMERA_NEAR.toDouble(),
                    CAMERA_FAR.toDouble(),
                    Camera.Fov.VERTICAL,
                )
                lastAppliedFov = -1.0 // force primary viewport/projection restore when returning to single-screen
                setScreenOverlayLayerEnabled(true)
                renderMonoOffscreenPassesAndMainView(
                    renderer = renderer,
                    activeWidth = extW,
                    activeHeight = extH,
                    activeAspect = extAspect,
                )
                if (showWornHudsOnExternalDisplay && !pictureInPictureMode && session.rlva.canShowHud()) {
                    val uiRenderStartNs = System.nanoTime()
                    hudRenderer.setViewport(extW, extH)
                    hudRenderer.render(renderer)
                    if (viewportWidth > 0 && viewportHeight > 0) {
                        hudRenderer.setViewport(viewportWidth, viewportHeight)
                    }
                    frameUiPhaseNs += (System.nanoTime() - uiRenderStartNs).coerceAtLeast(0L)
                }
                val hdrRequest = pendingHdrCapture.getAndSet(null)
                if (hdrRequest != null) {
                    executeOffscreenHdrCapturePass(hdrRequest, extW, extH)
                }
            } finally {
                val swapStartNs = System.nanoTime()
                renderer.endFrame()
                val submitEndNs = System.nanoTime()
                frameSwapPhaseNs = (submitEndNs - swapStartNs).coerceAtLeast(0L)
            }
            val externalSubmitEndNs = System.nanoTime()
            val externalMeasuredGpuNanos = gpuFenceTracker.pollCompleted(externalSubmitEndNs)
            val _ = gpuFenceTracker.recordSubmission(externalSubmitEndNs)
            if (!firstFrameGate.hasCompleted && !shouldUseNativeFirstFrameCallback(postProcessingSupported)) {
                val _ = mainHandler.post(firstFrameCompletedRunnable)
            }
            dispatchPostFrameVideoRecorder(
                displayWidth = extW,
                displayHeight = extH,
                displayAspect = extAspect,
                frameTimeNanos = frameTimeNanos,
            )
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
                gpuWaitNanos = if (externalMeasuredGpuNanos > 0L) externalMeasuredGpuNanos else frameSwapPhaseNs,
            )
            recordRenderedFrameTelemetry(frameResult)
            performanceHintController.reportActualWorkDuration(
                totalDurationNanos = frameResult.adpfTotalDurationNanos,
                cpuDurationNanos = frameResult.adpfCpuDurationNanos,
                gpuDurationNanos = frameResult.adpfGpuDurationNanos,
                workPeriodStartTimestampNanos = workStartNs,
                targetFps = decision.targetFps,
            )
            applyPostFrameGovernorResult(frameResult)
            frames++
        } else {
            skippedBeginFrameCount++
            beginFrameBackoff.onBeginFrameSkipped()
            consecutiveSkippedBeginFrames = beginFrameBackoff.consecutiveSkippedFrames
            val skippedWorkNanos = System.nanoTime() - workStartNs
            val frameResult = framePacing.recordSkippedFrame(
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
                capturingCubemap = capturingCubemap,
                targetFps = decision.targetFps,
                workNanos = skippedWorkNanos,
            )
            recordSkippedFrameTelemetry(
                targetFps = decision.targetFps,
                skippedWorkNanos = skippedWorkNanos,
            )
            performanceHintController.reportActualWorkDuration(
                totalDurationNanos = frameResult.adpfTotalDurationNanos,
                cpuDurationNanos = frameResult.adpfCpuDurationNanos,
                gpuDurationNanos = frameResult.adpfGpuDurationNanos,
                workPeriodStartTimestampNanos = workStartNs,
                targetFps = decision.targetFps,
            )
            applyPostFrameGovernorResult(frameResult)
        }
        updateFpsStatsWindow(frameTimeNanos)
    }

    /**
     * Runs pre-view GPU passes shared between primary [doFrame] and [renderExternalOnlyFrame]
     * strictly inside an active `renderer.beginFrame` / `renderer.endFrame` window.
     */
    private fun runPreViewFramePasses(renderer: Renderer) {
        // Run GPU GGX prefiltering for any ready level-0 sky cubemap strictly inside the
        // active beginFrame / endFrame window before offscreen passes and main rendering.
        // Defer optional sky prefilter work when the GPU has already fallen behind so we do
        // not stack additional offscreen render passes onto a saturated command queue.
        if (!beginFrameBackoff.shouldDeferOptionalWork(gpuFallenBehind = renderer.hasGpuFallenBehind()) ||
            reflections.reflections == null
        ) {
            applyReadyReflections(renderer)
        }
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
    }

    /**
     * Unbinds and resizes mono offscreen targets ([refractionPass] and [planarMirrorPass]) when
     * active presentation dimensions change (entering/resizing external-display-only mode or
     * returning to the primary surface).
     */
    private fun syncMonoOffscreenTargetSize(width: Int, height: Int) {
        val _ = monoOffscreenTargetSize.syncIfNeeded(
            targetWidth = width,
            targetHeight = height,
            targetsHaveViewportSize = refractionPass.hasViewportSize && planarMirrorPass.hasViewportSize,
        ) { targetW, targetH ->
            // Unbind before resizing so no water or mirror MaterialInstance retains a
            // reference to a texture destroyed inside RefractionPass.resize() or
            // PlanarMirrorPass.resize().
            bindWaterRefractionMap(null)
            refractionPassActiveNow = false
            monoRefractionTargetValid = false
            monoRefractionLastPose = null
            monoRefractionFramesSinceRedraw = 0
            monoRefractionLastWaterBoundsCount = -1
            refractionPass.resize(targetW, targetH)
            materials.bindPlanarMirrorMap(null, null)
            planarMirrorTargetValid = false
            planarMirrorWasActive = false
            planarMirrorLastLocalId = null
            planarMirrorLastPose = null
            planarMirrorFramesSinceRedraw = 0
            planarMirrorLastMatrix = null
            planarMirrorPass.resize(targetW, targetH)
        }
    }

    /**
     * Executes the mono offscreen passes ([refractionPass], [localProbeCapturePass], and
     * [planarMirrorPass]) and renders the main [view] for the active presentation viewport.
     */
    private fun renderMonoOffscreenPassesAndMainView(
        renderer: Renderer,
        activeWidth: Int,
        activeHeight: Int,
        activeAspect: Double,
    ) {
        syncMonoOffscreenTargetSize(activeWidth, activeHeight)
        val camForward = (Vec3(targetX, targetY, targetZ + 1f) - Vec3(camPos[0], camPos[1], camPos[2])).normalized()
        val powerPolicy = currentPowerLoadPolicy()
        val lowBudgetOrOverloaded =
            currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE ||
                !currentBudget.allowWaterRefraction ||
                !powerPolicy.allowWaterRefraction
        val moderateLoad = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ||
            effectiveShadowDetail <= 1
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
            shadowDetail = effectiveShadowDetail,
            batterySaver = effectiveBatterySaver,
            gpuOverloaded = lowBudgetOrOverloaded,
            deviceTier = deviceTier,
            powerPolicy = powerPolicy,
        ) && postProcessingSupported &&
            refractionPass.hasViewportSize &&
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = lastCameraPose,
                aspect = activeAspect.toFloat(),
                fovDegrees = fovDegrees,
                drawDistanceMeters = effectiveDrawDistanceMeters(),
                waterHeight = environmentRenderer.currentRegionWaterHeight,
                waterPrimBounds = activeWaterBounds,
                eyeInsideWaterPrim = waterPrimRenderer.isEyeInsideAnyWaterPrim,
                near = CAMERA_NEAR,
            )
        WaterRefractionPassScope.renderMonoPasses(
            runRefraction = runRefraction,
            unbindRefraction = { bindWaterRefractionMap(null) },
            renderRefractionPass = {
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
                    refractionPassActiveNow = true
                } else {
                    refractionPassActiveNow = false
                    monoRefractionFramesSinceRedraw = 0
                    monoRefractionLastWaterBoundsCount = waterBoundsCount
                    if (FilamentRenderPolicy.shouldReleaseRefractionTarget(effectiveShadowDetail, powerPolicy, deviceTier)) {
                        releaseRefractionTargets()
                    }
                }
            },
            renderLocalProbePass = {
                // Amortized local reflection probe cubemap capture (1 face/frame into double-buffered staging).
                val allowLocalProbe = gpuMipmapGenerationSupported &&
                    postProcessingSupported &&
                    FilamentRenderPolicy.shouldRunLocalProbeCapture(
                        dynamicSkyIbl = effectiveDynamicSkyIbl,
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                        allowLocalProbeCapture = currentBudget.allowLocalProbeCapture,
                    )
                if (allowLocalProbe) {
                    val probeResolution = FilamentRenderPolicy.resolveLocalProbeResolution(
                        deviceTier = deviceTier,
                        presetLevel = currentGraphicsPreset().level,
                        powerPolicy = powerPolicy,
                        moderateLoad = moderateLoad,
                    )
                    val _ = localProbeCapturePass.updateResolution(
                        size = probeResolution.size,
                        levels = probeResolution.mipLevels,
                        onBeforeRelease = {
                            materials.unbindLocalBoxProbeToWhiteCubemap()
                            detachLocalProbeFromIbl()
                        },
                    )
                    val probeObj = enclosingLocalProbeObj
                    val probeParams = probeObj?.reflectionProbe
                    val probeTransform = if (probeObj != null && probeParams != null && !probeParams.isMirror) {
                        session.scene.worldTransform(probeObj)
                    } else {
                        null
                    }
                    val probeCenter = probeTransform?.first
                    val nextLocalProbe = localProbeCapturePass.stepAndRender(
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
                    val nextLocalCubemap = nextLocalProbe?.texture
                    val nextLocalSh = nextLocalProbe?.shIrradiance
                    if (nextLocalCubemap !== activeLocalProbeTexture || nextLocalSh !== activeLocalProbeSh) {
                        val transitionSec = if (localProbeCapturePass.hasPendingRetired) {
                            0f
                        } else {
                            IndirectLightState.DEFAULT_TRANSITION_DURATION_SECONDS
                        }
                        activeLocalProbeTexture = nextLocalCubemap
                        activeLocalProbeSh = nextLocalSh
                        if (ibl.updateReflections(
                                engine = engine,
                                scene = scene,
                                reflections = nextLocalCubemap ?: reflections.reflections,
                                shOverride = nextLocalSh,
                                transitionSeconds = transitionSec,
                            )
                        ) {
                            stats = stats.copy(iblRebuilds = ibl.rebuilds)
                        }
                    }
                    val activeBoxTexture = if (probeParams?.isBox == true) nextLocalCubemap else null
                    if (activeBoxTexture != null && probeTransform != null && probeObj != null) {
                        val boxUniforms = LocalBoxProbeBindingLogic.BoxProbeUniforms.fromTransform(
                            center = probeTransform.first,
                            rotation = probeTransform.second,
                            halfExtents = Vec3(
                                probeObj.scale.x * 0.5f,
                                probeObj.scale.y * 0.5f,
                                probeObj.scale.z * 0.5f,
                            ),
                            maxMipLevel = (localProbeCapturePass.cubemapLevels - 1).toFloat(),
                            iblIntensity = ibl.currentIntensity,
                            weight = ibl.specularCrossFadeWeight,
                        )
                        materials.bindLocalBoxProbe(activeBoxTexture, boxUniforms)
                    } else {
                        materials.bindLocalBoxProbe(null, null)
                    }
                    localProbeCapturePass.destroyRetired(
                        onBeforeRetire = { retired ->
                            materials.unbindLocalBoxProbeIfRetiring(retired)
                            if (ibl.snapReflectionsIfRetiring(engine, scene, retired, reflections.reflections)) {
                                stats = stats.copy(iblRebuilds = ibl.rebuilds)
                            }
                        },
                    )
                } else {
                    materials.unbindLocalBoxProbeToWhiteCubemap()
                    detachLocalProbeFromIbl()
                    if (FilamentRenderPolicy.shouldReleaseLocalProbeTargets(
                            dynamicSkyIbl = effectiveDynamicSkyIbl,
                            deviceTier = deviceTier,
                            powerPolicy = powerPolicy,
                            allowLocalProbeCapture = currentBudget.allowLocalProbeCapture,
                        ) &&
                        localProbeCapturePass.hasAllocatedTargets
                    ) {
                        localProbeCapturePass.releaseTargets(
                            onBeforeRetire = { materials.unbindLocalBoxProbeToWhiteCubemap() },
                        )
                    }
                }
            },
            renderPlanarMirrorPass = {
                // Dedicated half-res planar mirror reflection pass (MIRROR_LAYER excluded on pass view).
                val allowPlanarMirror = postProcessingSupported && FilamentRenderPolicy.shouldRunPlanarMirrorPass(
                    isolatedObject = renderDebugFilter.isolatedLocalId != null,
                    shadowDetail = effectiveShadowDetail,
                    deviceTier = deviceTier,
                    powerPolicy = powerPolicy,
                    allowPlanarMirrors = currentBudget.allowPlanarMirrors,
                ) && planarMirrorPass.hasViewportSize && session.scene.hasReflectionProbes
                val visibleMirror = if (allowPlanarMirror) {
                    val mirrorCuller = FrustumCuller.fromCamera(
                        pose = lastCameraPose.copy(fovYDegrees = fovDegrees),
                        aspect = activeAspect.toFloat().coerceAtLeast(0.2f),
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
                            aspect = activeAspect,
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
            },
            bindMonoRefraction = { bindWaterRefractionMap(refractionPass.texture, refractionPass.depthTexture) },
            renderMainView = { renderer.render(view) },
        )
    }

    /**
     * Secondary render pass to [extSc] when mirroring alongside the primary window, following
     * the same viewport and projection save/restore pattern as `ViewportVideoRecorder`.
     */
    private fun renderSecondaryExternalFrame(
        extSc: SwapChain,
        frameTimeNanos: Long,
    ) {
        val extW = externalViewportWidth
        val extH = externalViewportHeight
        if (extW <= 0 || extH <= 0) return
        val extAspect = extW.toDouble() / extH.coerceAtLeast(1)
        try {
            view.viewport = Viewport(0, 0, extW, extH)
            camera.setProjection(
                fovDegrees.toDouble(),
                extAspect,
                CAMERA_NEAR.toDouble(),
                CAMERA_FAR.toDouble(),
                Camera.Fov.VERTICAL,
            )
            if (renderer.beginFrame(extSc, frameTimeNanos)) {
                try {
                    renderer.render(view)
                    if (showWornHudsOnExternalDisplay && !pictureInPictureMode && session.rlva.canShowHud()) {
                        hudRenderer.setViewport(extW, extH)
                        hudRenderer.render(renderer)
                    }
                } finally {
                    renderer.endFrame()
                }
            }
        } finally {
            if (viewportWidth > 0 && viewportHeight > 0) {
                view.viewport = Viewport(0, 0, viewportWidth, viewportHeight)
                camera.setProjection(
                    fovDegrees.toDouble(),
                    aspect,
                    CAMERA_NEAR.toDouble(),
                    CAMERA_FAR.toDouble(),
                    Camera.Fov.VERTICAL,
                )
                hudRenderer.setViewport(viewportWidth, viewportHeight)
            }
        }
    }

    private fun recomputeDrawnLoadMetrics() {
        var calls = staticInstancePool.totalDrawCalls
        var tris = staticInstancePool.totalTriangleCount
        for (d in drawn.values) {
            val faces = d.faces
            val hidden = d.appliedHidden
            for (i in faces.indices) {
                if (i < hidden.size && hidden[i]) continue
                calls++
                tris += faces[i].indexCount / 3
            }
        }
        cachedDrawnDrawCalls = calls
        cachedDrawnTriangleCount = tris
    }

    private fun estimateShadowAndPassBufferBytes(): Long {
        var bytes = 0L
        if (stats.sunShadowsActive) {
            val baseMapSize = when {
                shadowDetail >= 3 -> 2048L
                shadowDetail == 2 -> 1024L
                else -> 512L
            }
            val scaled = (baseMapSize * shadowResolutionScale.coerceIn(0.5f, 1.5f)).toLong().coerceAtLeast(256L)
            val cascades = if (shadowDetail >= 3) {
                4L
            } else if (shadowDetail == 2) {
                2L
            } else {
                1L
            }
            bytes += scaled * scaled * 4L * cascades
        }
        if (projectorShadowPass.isReady) {
            // Ping-pong depth targets (2 x 1024x1024 x 4 bytes).
            bytes += 2L * 1024L * 1024L * 4L
        }
        if (refractionPass.isReady && viewportWidth > 0 && viewportHeight > 0) {
            val rw = (viewportWidth / 2L).coerceAtLeast(1L)
            val rh = (viewportHeight / 2L).coerceAtLeast(1L)
            bytes += rw * rh * 8L
        }
        if (planarMirrorPass.isReady && viewportWidth > 0 && viewportHeight > 0) {
            val mw = (viewportWidth / 2L).coerceAtLeast(1L)
            val mh = (viewportHeight / 2L).coerceAtLeast(1L)
            bytes += mw * mh * 4L
        }
        return bytes
    }

    private fun publishFrameTelemetryStats(
        frameCount: Int,
        avgFrameMs: Float,
        nowNanos: Long,
    ) {
        val snap = frameTelemetry.snapshot(nowNanos)
        val trackedGpuMb = if (snap.trackedGpuMemoryMb > 0) {
            snap.trackedGpuMemoryMb
        } else {
            ((gpuTextures.textureBytesUsed + gpuTextures.mediaTextureBytesUsed) / (1024L * 1024L)).toInt()
        }
        stats = stats.copy(
            fps = frameCount,
            vramUsedMb = trackedGpuMb,
            frameTimeMs = avgFrameMs,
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
    }

    private fun updateFpsStatsWindow(frameTimeNanos: Long) {
        val windowNanos = frameTimeNanos - fpsClock
        if (windowNanos > 1_000_000_000L) {
            val avgFrameMs = if (fpsClock > 0L && frames > 0) {
                (windowNanos / (frames * 1_000_000f)).coerceAtLeast(0f)
            } else {
                0f
            }
            publishFrameTelemetryStats(frames, avgFrameMs, frameTimeNanos)
            frames = 0
            fpsClock = frameTimeNanos
        }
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
            frameTelemetry.resetWindow()
            vsyncDirty = true
            displayPowerMonitor.start(attachedSurface?.display)
            frameMetricsBridge.attach(attachedSurface)
            pssSampler.start()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun stop() {
        cubemapCapture.onLifecycleStoppedOrDestroyed()
        val recorder = videoRecorder
        if (recorder != null) {
            handleVideoRecorderLifecycleStop(
                currentState = recorder.state.value.state,
                stopRecording = { reason -> recorder.stop(reason) },
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
                cleanupPendingFault = { recorder.cleanupPendingFaultOnFilamentThread() },
            )
        }
        activeTouchController?.cancelPendingSingleTap()
        hudControls.cancelActiveHudGrab()
        started = false
        lastFrame = 0L
        gpuFenceTracker.clearAndDestroyAll()
        val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = true, resetLoadState = true)
        beginFrameBackoff.reset()
        consecutiveSkippedBeginFrames = 0L
        projectedLabels.reset()
        gizmoController.reset()
        frameMetricsBridge.detach()
        pssSampler.stop()
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        trimDispatcher.onStopped()
    }

    @Volatile private var destroyed = false

    @Volatile internal var teardownAbandoned: Boolean = false
        private set

    @Volatile internal var renderedFrameCount: Long = 0L
        private set

    @Volatile internal var skippedBeginFrameCount: Long = 0L
        private set

    @Volatile internal var consecutiveSkippedBeginFrames: Long = 0L
        private set

    private val beginFrameBackoff = FilamentBeginFrameBackoff()

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        if (holder.surface.isValid) {
            lastBackgroundWarmupNanos = 0L
            framePacing.resetPresentedTimestamp()
            beginFrameBackoff.reset()
            consecutiveSkippedBeginFrames = 0L
            // On software OpenGL ES (SwiftShader/llvmpipe/emulator), defer SwapChain creation until
            // surfaceChanged confirms dimensions are within SOFTWARE_GL_MAX_SURFACE_DIMENSION so
            // holder.setFixedSize() never mutates an ANativeWindow with a live EGLSurface bound on
            // Filament's backend thread. Real GPUs and Vulkan create the SwapChain immediately.
            if (!shouldDeferSwapChainCreationUntilSurfaceChanged(postProcessingSupported)) {
                // Use CONFIG_DEFAULT normally so Display P3 wide-color-gamut Activity windows are not clamped to
                // sRGB and unlit sRGB materials are never double-encoded; switch to CONFIG_TRANSPARENT only while
                // Camera Passthrough is active on hardware that supports translucent blending.
                val flags = desiredWindowSwapChainFlags()
                val _ = swapChainCoordinator.onSurfaceCreated {
                    engine.createSwapChain(holder.surface, flags)
                }
                appliedWindowSwapChainFlags = flags
            }
            surfaceFrameRateApplier.reset()
            vsyncDirty = true
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        if (width <= 0 || height <= 0) {
            viewportWidth = 0
            viewportHeight = 0
            return
        }
        val cappedSize = resolveSoftwareGlFixedSurfaceSize(
            width = width,
            height = height,
            postProcessingSupported = postProcessingSupported,
            maxDimension = SOFTWARE_GL_MAX_SURFACE_DIMENSION,
        )
        if (cappedSize != null) {
            // Software OpenGL ES (SwiftShader/llvmpipe/emulator) rasterises
            // every pixel on the CPU at full surface resolution; with
            // post-processing and dynamic resolution gated off there, a
            // 1080x2400 surface saturates the emulator host until even the
            // test watchdog thread stops scheduling (Publish #661 soak:
            // teleport-cycle-6, then 55 s of logcat silence). Cap the
            // surface's long edge and let the compositor upscale; the
            // follow-up surfaceChanged carries the capped size and creates
            // the SwapChain safely. Vulkan and real GPUs keep the native surface.
            holder.setFixedSize(cappedSize.first, cappedSize.second)
            return
        }
        if (swapChainCoordinator.windowSwapChain == null && holder.surface.isValid) {
            val flags = desiredWindowSwapChainFlags()
            val _ = swapChainCoordinator.onSurfaceCreated {
                engine.createSwapChain(holder.surface, flags)
            }
            appliedWindowSwapChainFlags = flags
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
        monoOffscreenTargetSize.recordSize(width, height)
        // Defer stereo left/right refraction targets until stereo VR preview is actually active.
        stereoRefractionWidth = 0
        stereoRefractionHeight = 0
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        framePacing.resetPresentedTimestamp()
        vsyncDirty = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
        surfaceFrameRateApplier.reset()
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
        val extSc = swapChainCoordinator.externalSwapChain
        if (externalDisplayOnlyMode && extSc != null && isExternalSurfaceReady()) {
            renderExternalOnlyFrame(extSc, frameTimeNanos)
            return
        }
        val sc = swapChainCoordinator.windowSwapChain
        if (sc == null) {
            framePacing.resetPresentedTimestamp()
            val hasVisibleAttachedSurface = attachedSurface?.isVisible == true
            if (shouldRunHeadlessBackgroundWarmup(
                    backgroundWarmupEnabled = backgroundWarmupEnabled,
                    effectiveBatterySaver = effectiveBatterySaver,
                    hasVisibleAttachedSurface = hasVisibleAttachedSurface,
                )
            ) {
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
        val _ = gpuFenceTracker.pollCompleted(workStartNs)
        frameSyncPhaseNs = 0L
        frameAvatarSkinPhaseNs = 0L
        frameUiPhaseNs = 0L
        frameSwapPhaseNs = 0L
        pssSampler.requestSampleIfDue(frameTimeNanos)
        if (!beginFrameBackoff.shouldAttemptBeginFrame(bypassForCapture = capturingCubemap)) {
            return
        }
        if (renderer.beginFrame(sc, frameTimeNanos)) {
            renderedFrameCount++
            beginFrameBackoff.onBeginFrameAccepted()
            consecutiveSkippedBeginFrames = 0L
            if (!firstFrameGate.hasCompleted && shouldUseNativeFirstFrameCallback(postProcessingSupported)) {
                firstFrameCallbackTracker.attachIfNeeded(sc)
            }
            framePacing.lastRenderedFrameNanos = frameTimeNanos
            val dt = if (lastFrame == 0L) 0.016f else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastFrame = frameTimeNanos
            val frameCubemapToken = cubemapCapture.beginFrame()
            activeFrameCubemapToken = frameCubemapToken
            var cubemapRenderedThisFrame = false
            try {
                update(dt, frameTimeNanos)
                runPreViewFramePasses(renderer)
                val cubemap = cubemapPoseOverride
                if (cubemap != null && activeFrameCubemapToken.pose == cubemap) {
                    // 360-degree panorama cubemap capture pass: 90° square projection.
                    setScreenOverlayLayerEnabled(false)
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
                    PlanarMirrorPassScope.renderPanoramaPass(
                        unbindPlanarMirror = { unbindPlanarMirrorForNonMonoPass() },
                        renderPanoramaView = {
                            WaterRefractionPassScope.renderPanoramaPass(
                                unbindRefraction = { bindWaterRefractionMap(null) },
                                renderPanoramaView = { renderer.render(view) },
                            )
                        },
                    )
                    cubemapRenderedThisFrame = true
                    lastAppliedFov = -1.0 // force restore after cubemap capture finishes
                } else if (stereoPreviewEnabled && viewportWidth >= 2) {
                    // OpenXR-ready stereoscopic side-by-side preview (dual eye pass).
                    setScreenOverlayLayerEnabled(false)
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
                    val lowBudgetOrOverloaded =
                        currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE ||
                            !currentBudget.allowWaterRefraction ||
                            !powerPolicy.allowWaterRefraction
                    val effectiveWaterDrawDist = effectiveDrawDistanceMeters()
                    val moderateLoad = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.BALANCED ||
                        effectiveShadowDetail <= 1
                    val runStereoRefractionBase = postProcessingSupported && FilamentRenderPolicy.shouldRunRefractionPass(
                        showWater = renderDebugFilter.showWater,
                        isolatedObject = renderDebugFilter.isolatedLocalId != null,
                        isUnderwater = environmentRenderer.isEyeUnderwater,
                        hasWaterPrims = waterPrimRenderer.hasActiveWaterPrims,
                        cameraZ = camPos[2],
                        regionWaterHeight = environmentRenderer.currentRegionWaterHeight,
                        cameraForwardZ = stereoForward.z,
                        shadowDetail = effectiveShadowDetail,
                        batterySaver = effectiveBatterySaver,
                        gpuOverloaded = lowBudgetOrOverloaded,
                        deviceTier = deviceTier,
                        powerPolicy = powerPolicy,
                    )
                    if (!runStereoRefractionBase &&
                        FilamentRenderPolicy.shouldReleaseRefractionTarget(effectiveShadowDetail, powerPolicy, deviceTier)
                    ) {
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
                    var runRightRefraction = false
                    PlanarMirrorPassScope.renderStereoPass(
                        unbindPlanarMirror = { unbindPlanarMirrorForNonMonoPass() },
                        renderStereoEyes = {
                            view.viewport = Viewport(0, 0, halfW, viewportHeight)
                            camera.lookAt(
                                leftEye.eye.x.toDouble(), leftEye.eye.y.toDouble(), leftEye.eye.z.toDouble(),
                                leftEye.center.x.toDouble(), leftEye.center.y.toDouble(), leftEye.center.z.toDouble(),
                                leftEye.up.x.toDouble(), leftEye.up.y.toDouble(), leftEye.up.z.toDouble(),
                            )
                            val redrawLeft = runLeftRefraction && FilamentRenderPolicy.shouldRedrawRefractionPass(
                                hasValidTarget = leftRefractionTargetValid && leftPass.isReady,
                                wasActivePreviousFrame = leftRefractionWasActive,
                                framesSinceLastRedraw = leftRefractionFramesSinceRedraw,
                                previousPose = leftRefractionLastPose,
                                currentPose = leftEye,
                                moderateLoad = moderateLoad,
                            )
                            WaterRefractionPassScope.renderStereoEyePass(
                                runRefraction = runLeftRefraction,
                                redrawRefraction = redrawLeft,
                                unbindRefraction = { bindWaterRefractionMap(null) },
                                renderRefractionPass = {
                                    leftPass.render(renderer)
                                    leftRefractionTargetValid = leftPass.isReady
                                    leftRefractionLastPose = leftEye
                                    leftRefractionFramesSinceRedraw = 0
                                },
                                bindEyeRefraction = {
                                    bindWaterRefractionMap(leftPass.texture, leftPass.depthTexture)
                                },
                                renderEyeView = { renderer.render(view) },
                            )
                            if (runLeftRefraction) {
                                if (!redrawLeft) {
                                    leftRefractionFramesSinceRedraw++
                                }
                                leftRefractionWasActive = true
                            } else {
                                leftRefractionWasActive = false
                                leftRefractionFramesSinceRedraw = 0
                            }
                            runRightRefraction = runStereoRefractionBase &&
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
                            val redrawRight = runRightRefraction && FilamentRenderPolicy.shouldRedrawRefractionPass(
                                hasValidTarget = rightRefractionTargetValid && rightPass.isReady,
                                wasActivePreviousFrame = rightRefractionWasActive,
                                framesSinceLastRedraw = rightRefractionFramesSinceRedraw,
                                previousPose = rightRefractionLastPose,
                                currentPose = rightEye,
                                moderateLoad = moderateLoad,
                            )
                            WaterRefractionPassScope.renderStereoEyePass(
                                runRefraction = runRightRefraction,
                                redrawRefraction = redrawRight,
                                unbindRefraction = { bindWaterRefractionMap(null) },
                                renderRefractionPass = {
                                    rightPass.render(renderer)
                                    rightRefractionTargetValid = rightPass.isReady
                                    rightRefractionLastPose = rightEye
                                    rightRefractionFramesSinceRedraw = 0
                                },
                                bindEyeRefraction = {
                                    bindWaterRefractionMap(rightPass.texture, rightPass.depthTexture)
                                },
                                renderEyeView = { renderer.render(view) },
                            )
                            if (runRightRefraction) {
                                if (!redrawRight) {
                                    rightRefractionFramesSinceRedraw++
                                }
                                rightRefractionWasActive = true
                            } else {
                                rightRefractionWasActive = false
                                rightRefractionFramesSinceRedraw = 0
                            }
                        },
                    )
                    refractionPassActiveNow = runLeftRefraction || runRightRefraction
                    lastStereoApplied = true
                } else {
                    setScreenOverlayLayerEnabled(true)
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
                    renderMonoOffscreenPassesAndMainView(
                        renderer = renderer,
                        activeWidth = viewportWidth,
                        activeHeight = viewportHeight,
                        activeAspect = aspect,
                    )
                    if (!pictureInPictureMode && session.rlva.canShowHud()) {
                        val uiRenderStartNs = System.nanoTime()
                        hudRenderer.render(renderer) // the HUD view composites over the world in the same frame
                        frameUiPhaseNs += (System.nanoTime() - uiRenderStartNs).coerceAtLeast(0L)
                    }
                    val hdrRequest = pendingHdrCapture.getAndSet(null)
                    if (hdrRequest != null) {
                        executeOffscreenHdrCapturePass(hdrRequest, viewportWidth, viewportHeight)
                    }
                }
            } finally {
                val swapStartNs = System.nanoTime()
                renderer.endFrame()
                frameSwapPhaseNs = (System.nanoTime() - swapStartNs).coerceAtLeast(0L)
            }
            val submitEndNs = System.nanoTime()
            val measuredGpuDurationNanos = gpuFenceTracker.pollCompleted(submitEndNs)
            val _ = gpuFenceTracker.recordSubmission(submitEndNs)
            if (!firstFrameGate.hasCompleted && !shouldUseNativeFirstFrameCallback(postProcessingSupported)) {
                val _ = mainHandler.post(firstFrameCompletedRunnable)
            }
            if (cubemapRenderedThisFrame) {
                cubemapCapture.markFrameRendered(frameCubemapToken)
            }
            val gpuFallenBehindNow = renderer.hasGpuFallenBehind()
            if (!externalDisplayOnlyMode &&
                extSc != null &&
                isExternalSurfaceReady() &&
                cubemapPoseOverride == null &&
                !stereoPreviewEnabled &&
                !beginFrameBackoff.shouldDeferOptionalWork(gpuFallenBehind = gpuFallenBehindNow)
            ) {
                renderSecondaryExternalFrame(extSc, frameTimeNanos)
            }
            dispatchPostFrameVideoRecorder(
                displayWidth = viewportWidth,
                displayHeight = viewportHeight,
                displayAspect = aspect,
                frameTimeNanos = frameTimeNanos,
            )
            textureDestroyer.onFrameCompleted()
            val workNanos = System.nanoTime() - workStartNs
            val frameResult = framePacing.recordRenderedFrame(
                frameTimeNanos = frameTimeNanos,
                workNanos = workNanos,
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
                capturingCubemap = capturingCubemap,
                explicitGpuFallenBehind = gpuFallenBehindNow,
                targetFps = decision.targetFps,
                gpuWaitNanos = if (measuredGpuDurationNanos > 0L) measuredGpuDurationNanos else frameSwapPhaseNs,
            )
            recordRenderedFrameTelemetry(frameResult)
            performanceHintController.reportActualWorkDuration(
                totalDurationNanos = frameResult.adpfTotalDurationNanos,
                cpuDurationNanos = frameResult.adpfCpuDurationNanos,
                gpuDurationNanos = frameResult.adpfGpuDurationNanos,
                workPeriodStartTimestampNanos = workStartNs,
                targetFps = decision.targetFps,
            )
            applyPostFrameGovernorResult(frameResult)
            frames++
        } else {
            // Filament skipped this frame because the GPU/backend thread is still busy.
            // Do not enqueue more update() uploads onto the backed-up command stream,
            // and notify the frame-health tracker, governor, and ADPF across all VSync modes.
            skippedBeginFrameCount++
            beginFrameBackoff.onBeginFrameSkipped()
            consecutiveSkippedBeginFrames = beginFrameBackoff.consecutiveSkippedFrames
            val skippedWorkNanos = System.nanoTime() - workStartNs
            val frameResult = framePacing.recordSkippedFrame(
                batterySaverEnabled = batterySaverEnabled,
                thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
                capturingCubemap = capturingCubemap,
                targetFps = decision.targetFps,
                workNanos = skippedWorkNanos,
            )
            recordSkippedFrameTelemetry(
                targetFps = decision.targetFps,
                skippedWorkNanos = skippedWorkNanos,
            )
            performanceHintController.reportActualWorkDuration(
                totalDurationNanos = frameResult.adpfTotalDurationNanos,
                cpuDurationNanos = frameResult.adpfCpuDurationNanos,
                gpuDurationNanos = frameResult.adpfGpuDurationNanos,
                workPeriodStartTimestampNanos = workStartNs,
                targetFps = decision.targetFps,
            )
            applyPostFrameGovernorResult(frameResult)
        }
        val windowNanos = frameTimeNanos - fpsClock
        if (windowNanos > 1_000_000_000L) {
            val avgFrameMs = if (fpsClock > 0L && frames > 0) {
                (windowNanos / (frames * 1_000_000f)).coerceAtLeast(0f)
            } else {
                0f
            }
            publishFrameTelemetryStats(frames, avgFrameMs, frameTimeNanos)
            frames = 0
            fpsClock = frameTimeNanos
        }
    }

    private fun applyPostFrameGovernorResult(
        frameResult: SharedFramePacingCoordinator.FrameCompletionResult,
    ) {
        PostFrameGovernorReconciliation.apply(
            frameResult = frameResult,
            lastBudgetAllowSecondaryMaps = lastBudgetAllowSecondaryMaps,
            onVsyncDirty = { vsyncDirty = true },
            onDynamicResDirty = { dynamicResDirty = true },
            onSunShadowsDirty = { sunShadowsDirty = true },
            onQualityPostDirty = { qualityPostDirty = true },
            onSecondaryMaterialMapsChanged = { allowSecondaryMaps ->
                lastBudgetAllowSecondaryMaps = allowSecondaryMaps
                staticInstancePool.destroyAll()
                forceSync = true
            },
            onBudgetTierChanged = {
                lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
                    previousEffectiveCeiling = lastEffectiveMaxAvatarComplexity,
                    userMaxAvatarComplexity = avatarRenderer.maxAvatarComplexity,
                    avatarComplexityScale = frameResult.budget.avatarComplexityScale,
                    deviceTier = deviceTier,
                ) {
                    forceSync = true
                }
            },
        )
    }

    private fun recordRenderedFrameTelemetry(
        frameResult: SharedFramePacingCoordinator.FrameCompletionResult,
    ) {
        val geometryBytes =
            primCache.totalEstimatedBytes +
                foliageCache.totalEstimatedBytes +
                meshCache.totalEstimatedBytes +
                riggedMeshCache.totalEstimatedBytes +
                sculptCache.totalEstimatedBytes
        PostFrameGovernorReconciliation.recordRenderedTelemetry(
            frameTelemetry = frameTelemetry,
            frameResult = frameResult,
            syncNanos = frameSyncPhaseNs,
            avatarSkinNanos = frameAvatarSkinPhaseNs,
            uiNanos = frameUiPhaseNs,
            swapNanos = frameSwapPhaseNs,
            drawCalls = cachedDrawnDrawCalls,
            triangleCount = cachedDrawnTriangleCount,
            textureBytes = gpuTextures.textureBytesUsed + gpuTextures.mediaTextureBytesUsed,
            geometryBytes = geometryBytes,
            shadowBufferBytes = estimateShadowAndPassBufferBytes(),
        )
    }

    private fun recordSkippedFrameTelemetry(
        targetFps: Float,
        skippedWorkNanos: Long,
    ) {
        PostFrameGovernorReconciliation.recordSkippedTelemetry(
            frameTelemetry = frameTelemetry,
            targetFps = targetFps,
            workNanos = skippedWorkNanos,
        )
    }

    // ---- per-frame update ---------------------------------------------------------------------

    private val externalSurfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (!destroyed && holder.surface.isValid) {
                lastBackgroundWarmupNanos = 0L
                framePacing.resetPresentedTimestamp()
                val _ = swapChainCoordinator.onExternalSurfaceCreated {
                    engine.createSwapChain(holder.surface, SwapChainFlags.CONFIG_DEFAULT)
                }
                val sv = externalSurfaceView
                if (sv != null && sv.width > 0 && sv.height > 0) {
                    externalViewportWidth = sv.width
                    externalViewportHeight = sv.height
                }
                if (externalDisplayOnlyMode) {
                    displayPowerMonitor.updateDisplay(externalDisplay ?: sv?.display)
                }
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
                onExternalSurfaceReadyChanged?.invoke(
                    externalViewportWidth > 0 && externalViewportHeight > 0,
                    externalViewportWidth,
                    externalViewportHeight,
                )
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (destroyed) return
            if (width <= 0 || height <= 0) {
                externalViewportWidth = 0
                externalViewportHeight = 0
                onExternalSurfaceReadyChanged?.invoke(false, 0, 0)
                return
            }
            externalViewportWidth = width
            externalViewportHeight = height
            if (externalDisplayOnlyMode) {
                syncMonoOffscreenTargetSize(width, height)
                displayPowerMonitor.updateDisplay(externalDisplay ?: externalSurfaceView?.display)
            }
            framePacing.resetPresentedTimestamp()
            vsyncDirty = true
            onExternalSurfaceReadyChanged?.invoke(true, width, height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (destroyed) return
            externalViewportWidth = 0
            externalViewportHeight = 0
            val _ = swapChainCoordinator.onExternalSurfaceDestroyed()
            surfaceFrameRateApplier.reset()
            displayPowerMonitor.updateDisplay(attachedSurface?.display)
            val _ = framePacing.resetOnLifecycleTransition(resetRenderedTimestamp = false, resetLoadState = true)
            vsyncDirty = true
            lastAppliedFov = -1.0
            onExternalSurfaceReadyChanged?.invoke(false, 0, 0)
        }
    }

    private var targetX = 128f
    private var targetY = 128f
    private var targetZ = 30f
    private var lastAvatarEyeHeight: Float = AvatarRig.eyeOffsetZ(AvatarRig.REST_HEIGHT)
    private val camPos = FloatArray(3)

    /** Cast a picking ray from screen pixel coordinates ([xPx], [yPx]) against the live scene. */
    fun pickAtScreen(xPx: Float, yPx: Float, widthPx: Int = viewportWidth, heightPx: Int = viewportHeight): PickHit? = viewportPicker.pickAtScreen(xPx, yPx, widthPx, heightPx)

    override fun pickAtScreen(xPx: Float, yPx: Float): PickHit? = pickAtScreen(xPx, yPx, viewportWidth, viewportHeight)

    /** Cast a picking ray from screen pixel coordinates ([xPx], [yPx]) against the region heightmap. */
    fun pickTerrainAtScreen(xPx: Float, yPx: Float, widthPx: Int = viewportWidth, heightPx: Int = viewportHeight): Vec3? = viewportPicker.pickTerrainAtScreen(xPx, yPx, widthPx, heightPx)

    override fun pickTerrainAtScreen(xPx: Float, yPx: Float): Vec3? = pickTerrainAtScreen(xPx, yPx, viewportWidth, viewportHeight)

    override fun pickHudLabelAtScreen(xPx: Float, yPx: Float): String? {
        val w = viewportWidth
        val h = viewportHeight
        if (w <= 0 || h <= 0) return null
        val hudHit = hudRenderer.pickAt(xPx, yPx, w, h) ?: return null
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
        val activeRegionHandle = session.region.value?.handle ?: 0L
        if (activeRegionHandle != lastFreezeRegionHandle) {
            val previousFreezeRegion = lastFreezeRegionHandle
            lastFreezeRegionHandle = activeRegionHandle
            if (previousFreezeRegion != 0L && freezeFrameEnabled) {
                freezeFrameEnabled = false
            }
        }
        val frozen = freezeFrameEnabled
        if (freezeFrameClock.consumeResumeEdge(frozen)) {
            forceSync = true
        }
        val simDt = freezeFrameClock.advance(dt, frozen)
        val own = ownLocalId?.let { session.scene.get(it) }
        val ownTransform = own?.let { session.scene.interpolatedWorldTransform(it, now) }
        val ownPos = ownTransform?.first
        val rp = session.agentPosition.value
        if (!frozen) {
            if (ownPos != null) {
                targetX = ownPos.x
                targetY = ownPos.y
                targetZ = ownPos.z
            } else if (rp != null) {
                targetX = rp.x
                targetY = rp.y
                targetZ = rp.z
            }
        }

        cameraRig.applyDistanceLimits(
            minMeters = session.rlva.minCameraDistanceMeters(),
            maxMeters = session.rlva.maxCameraDistanceMeters(),
            allowCameraUnlock = session.rlva.canUnlockCamera(),
        )
        val seatTransform = cameraRig.updateSitFrame(
            scene = session.scene,
            fallbackParentLocalId = own?.parentId ?: 0L,
            nowNanos = now,
        )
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
        val _ = cameraRig.stepCameraRail(dt)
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
        val activeCubemapPose = activeFrameCubemapToken.pose
        frustumCuller = if (activeCubemapPose != null) {
            CubemapCaptureCoordinator.buildCubemapFrustumCuller(
                cubemapPose = activeCubemapPose,
                near = CAMERA_NEAR,
                far = effectiveDrawDist + 32f,
            )
        } else if (stereoPreviewEnabled && viewportWidth >= 2) {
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
        val uploadedInUpdate = gpuTextures.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
        if (uploadedInUpdate.isNotEmpty()) {
            val invalidatedStatic = preparedStaticCandidateCache.markDirtyForTextures(uploadedInUpdate)
            if (invalidatedStatic > 0) {
                forceSync = true
            }
        }
        gpuTextures.pruneMediaTextures(System.currentTimeMillis())
        var mediaFrameCreated = false
        for (event in session.drainMediaFrames()) {
            val impl = session.mediaImplFor(event.objectId, event.faceIndex) ?: continue
            if (gpuTextures.updateMediaFrame(impl.mediaTextureId, event.frame, impl.backgroundColorArgb, impl.needsNewTexture)) {
                session.markMediaTextureCreated(event.objectId, event.faceIndex)
                mediaFrameCreated = true
            }
        }
        if (mediaFrameCreated) {
            forceSync = true
        }
        val isMouselookNow = cameraRig.mode == CameraMode.MOUSELOOK
        if (isMouselookNow != lastSyncedMouselook &&
            renderDebugFilter.mouselookSelfVisibility != MouselookSelfVisibility.SHOW_ALL
        ) {
            forceSync = true
        }
        val currentPbrMaterialsEnabled = pbrMaterialsEnabled
        if (currentPbrMaterialsEnabled != lastPbrMaterialsEnabled) {
            lastPbrMaterialsEnabled = currentPbrMaterialsEnabled
            staticInstancePool.destroyAll()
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
        val anyPendingStreams = hasPendingStreams || hudRenderer.hasPendingHudAssets || geometryWorker.hasPendingWork()
        val syncIntervalNs = WorldRenderOptimization.syncIntervalNanos(anyPendingStreams)
        val shouldSyncNow = FilamentRenderPolicy.shouldRunSceneSync(
            nowMs = now / 1_000_000L,
            lastSyncMs = lastSync / 1_000_000L,
            sceneVersionChanged = structuralChanged,
            forceSync = forceSync ||
                geometryWorker.hasReady() ||
                cubemapCapture.needsSceneSync(activeFrameCubemapToken) ||
                materialChanged ||
                (anyPendingStreams && now - lastSync > syncIntervalNs),
            gpuOverloaded = framePacing.isGpuOverloaded || currentBudget.tier != AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaver = effectiveBatterySaver,
        )
        var posesUpdatedThisFrame = false
        val syncStartNs = System.nanoTime()
        if (shouldSyncNow) {
            lastStructuralVersion = structuralVer
            lastMaterialCompletionVersion = materialVer
            lastLegacyMaterialCompletionVersion = legacyMaterialVer
            lastSync = now
            forceSync = false
            syncObjects(now, simDt)
            posesUpdatedThisFrame = !frozen
            if (!frozen) {
                patchActiveMovingTransforms(now)
            }
            recomputeDrawnLoadMetrics()
        } else {
            if (!frozen) {
                if (motionBatch.localIds.isNotEmpty()) {
                    patchMovedDrawnTransforms(motionBatch.localIds, now)
                }
                patchActiveMovingTransforms(now, skipIds = motionBatch.localIds)
            }
            if (!currentBudget.predictivePreloadsAllowed) {
                predictivePreloadCoordinator.clearAll()
            } else if (now - predictivePreloadCoordinator.lastScheduleNanos >= PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS) {
                schedulePredictiveTexturePreloadAsync(now)
            }
        }
        staticInstancePool.flushDirtyBatches()
        frameSyncPhaseNs += (System.nanoTime() - syncStartNs).coerceAtLeast(0L)
        if (!frozen) {
            val avatarSkinStartNs = System.nanoTime()
            updateAvatarsEveryFrame(simDt, now, posesAlreadyUpdated = posesUpdatedThisFrame)
            frameAvatarSkinPhaseNs += (System.nanoTime() - avatarSkinStartNs).coerceAtLeast(0L)
            stepDynamicEffects()
        }
        syncBeacon(now)
        val hudSyncStartNs = System.nanoTime()
        hudRenderer.sync(
            structuralVersion = structuralVer,
            motionBatch = motionBatch,
            mediaFrameCreated = mediaFrameCreated,
            allowStreamPoll = shouldSyncNow,
        )
        frameUiPhaseNs += (System.nanoTime() - hudSyncStartNs).coerceAtLeast(0L)
        syncLights(dt, shouldSyncNow)
        val region = session.region.value
        if (region != null && region.handle != 0L) {
            val maxTerrainChunksPerFrame = FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = deviceTier,
                budgetTier = currentBudget.tier,
                batterySaverEnabled = effectiveBatterySaver,
            )
            val terrainShadowRadiusMeters = TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = effectiveDrawDistanceMeters(),
                deviceTier = deviceTier,
                budgetTier = currentBudget.tier,
                batterySaverEnabled = effectiveBatterySaver,
                shadowsEnabled = shadowsSupported && sunShadowsEnabled(effectiveShadowDetail),
            )
            val terrainUpdate = terrain.update(
                h = session.heightmap,
                info = region.terrain,
                gridX = region.gridX,
                gridY = region.gridY,
                nowNanos = now,
                camX = camPos[0],
                camY = camPos[1],
                camZ = camPos[2],
                effectiveLodFactor = effectiveWorldLodFactor(lodFactor, currentBudget.lodScaleMultiplier),
                budgetTier = currentBudget.tier,
                maxChunksPerFrame = maxTerrainChunksPerFrame,
                shadowRadiusMeters = terrainShadowRadiusMeters,
            )
            if (terrainUpdate.shadowDirty) {
                projectorShadowSceneMotionDirty = true
            }
            val terrainPbrEnabled = resolveTerrainPbrEnabled(
                pbrMaterialsEnabled = pbrMaterialsEnabled,
                allowSecondaryMaterialMaps = currentBudget.allowSecondaryMaterialMaps,
                batterySaverEnabled = effectiveBatterySaver,
            )
            terrain.updateDetail(
                region.terrain,
                textureCapabilityUrl = session.capabilities.value["GetTexture"],
                pbrEnabled = terrainPbrEnabled,
            )
        }
        val enclosingProbe = ReflectionProbeEvaluator.findEnclosingProbe(
            session.scene,
            camPos[0],
            camPos[1],
            camPos[2],
            includeMirrors = false,
            previousProbeLocalId = enclosingLocalProbeObj?.localId,
            hysteresisMeters = ReflectionProbeEvaluator.DEFAULT_HYSTERESIS_METERS,
        )
        enclosingLocalProbeObj = enclosingProbe
        if (localProbeAmbiance.update(enclosingProbe, dt) && effectiveDynamicSkyIbl) {
            val _ = ibl.updateLocalProbeAmbiance(localProbeAmbiance.currentAmbiance)
        }
        if (effectiveDynamicSkyIbl && ibl.isTransitioning) {
            if (ibl.stepTransition(engine, scene, dt)) {
                stats = stats.copy(iblRebuilds = ibl.rebuilds)
            }
        }
        syncEnvironment(now)
        val waterH = session.region.value?.waterHeight ?: 20f
        if (environmentRenderer.updateFrame(waterH, camPos, envTimeSeconds, lighting)) {
            materials.refog(lighting)
        }
        val waterPowerPolicy = currentPowerLoadPolicy()
        val waterPresetLevel = currentGraphicsPreset().level
        val rippleConfig = if (postProcessingSupported && renderDebugFilter.showWater && renderDebugFilter.isolatedLocalId == null) {
            WaterRipplePolicy.resolve(
                deviceTier = deviceTier,
                presetLevel = waterPresetLevel,
                batterySaverEnabled = effectiveBatterySaver,
                thermalThrottling = waterPowerPolicy.thermalThrottling,
                conserveMode = waterPowerPolicy.conserveMode,
            )
        } else {
            WaterRippleTierConfig.DISABLED
        }
        if (!frozen) {
            environmentRenderer.updateWaterRipples(
                avatarX = avatarPos.x,
                avatarY = avatarPos.y,
                avatarZ = avatarPos.z,
                waterHeight = waterH,
                dtSeconds = simDt,
                config = rippleConfig,
            )
        }
        val causticsConfig = if (renderDebugFilter.showWater && renderDebugFilter.showTerrain && renderDebugFilter.isolatedLocalId == null) {
            UnderwaterCausticsPolicy.resolve(
                deviceTier = deviceTier,
                presetLevel = waterPresetLevel,
                batterySaverEnabled = effectiveBatterySaver,
                thermalThrottling = waterPowerPolicy.thermalThrottling,
                conserveMode = waterPowerPolicy.conserveMode,
            )
        } else {
            UnderwaterCausticsConfig.DISABLED
        }
        if (causticsConfig.enabled) {
            UnderwaterCaustics.resolveTintColor(
                lightDiffuseR = lighting.lightColor[0],
                lightDiffuseG = lighting.lightColor[1],
                lightDiffuseB = lighting.lightColor[2],
                lightDirZ = lighting.lightDir[2],
                outRgb = causticsTintScratch,
            )
            val hasCausticLight =
                causticsTintScratch[0] > 1e-4f ||
                    causticsTintScratch[1] > 1e-4f ||
                    causticsTintScratch[2] > 1e-4f
            terrain.updateUnderwaterCaustics(
                strength = if (hasCausticLight) causticsConfig.strength else 0f,
                timeSeconds = envTimeSeconds,
                colorR = causticsTintScratch[0],
                colorG = causticsTintScratch[1],
                colorB = causticsTintScratch[2],
            )
        } else {
            terrain.updateUnderwaterCaustics(0f, 0f, 0f, 0f, 0f)
        }
        if (!frozen) {
            waterPrimRenderer.updateFrame(camPos, elapsedSeconds)
        }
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
        syncStudioLight(lookSnap.studioLight, pose)

        if (!frozen) {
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
        }
        syncGlow()
        syncQualityPostOptions()
        syncAuroraFog(auroraFrame)
        if (!frozen) {
            stepParticles(simDt)
        }
        val labelsStartNs = System.nanoTime()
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
        gizmoController.updateFrame(
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = CAMERA_NEAR,
            farPlane = drawDistanceMeters,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            nowNanos = now,
            destroyed = destroyed,
            cubemapPoseOverride = cubemapPoseOverride,
            stereoPreviewEnabled = stereoPreviewEnabled,
            lastStereoEyes = lastStereoEyes,
        )
        frameUiPhaseNs += (System.nanoTime() - labelsStartNs).coerceAtLeast(0L)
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
        if (movedIds.isEmpty()) return
        val effectiveLodFactor = (lodFactor * currentBudget.lodScaleMultiplier).coerceAtLeast(0.25f)
        batchScope.withLocalTransformTransaction {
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
                        if (!o.isAvatar && (o.pcode == PCode.PRIM || PCode.isFoliage(o.pcode)) && currentMeshLod != null) {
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
                    if (!o.isAvatar && (o.pcode == PCode.PRIM || PCode.isFoliage(o.pcode)) && d.meshLod != null) {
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
    }

    private fun patchActiveMovingTransforms(nowNanos: Long, skipIds: LongArray? = null) {
        val activeIds = session.scene.activeMovingLocalIds(nowNanos)
        if (activeIds.isNotEmpty()) {
            patchMovedDrawnTransforms(activeIds, nowNanos, skipIds = skipIds)
        }
    }

    private fun syncObjects(now: Long, dt: Float = 0f) {
        try {
            batchScope.withLocalTransformTransaction {
                syncObjectsBody(now, dt)
            }
        } finally {
            sceneAddBatch.flush { entities -> scene.addEntities(entities) }
        }
    }

    private fun syncObjectsBody(now: Long, dt: Float = 0f) {
        val budget = currentBudget
        // Pump any completed/pending async texture streams into RAM & GPU before creating or binding visible objects.
        sharedPool.pumpAsyncStreams(textureFetcherRef)
        gpuTextures.drainPriorityQueueAndCollectUploaded(budget.maxUploadsPerFrame)
        val geometryDrainResult = drainReadyGeometry(budget)
        var remainingGeometryUploadBudgetNs = (budget.uploadTimeBudgetNs - geometryDrainResult.elapsedNanos).coerceAtLeast(0L)
        var flexUploadsThisSync = 0

        val me = session.selfId
        ownLocalId = me?.let { session.scene.findByFullId(it)?.takeIf { obj -> obj.isAvatar }?.localId }
        val baseFilter = renderDebugFilter
        val autoIsolateForPassthrough = cinematicLook.studioBackdrop.isTransparentPassthrough && postProcessingSupported
        val filter = if ((cinematicLook.isolateSelfOnly || autoIsolateForPassthrough) && ownLocalId != null && baseFilter.isolatedLocalId == null) {
            baseFilter.copy(isolatedLocalId = ownLocalId, showSky = false, showWater = false, showTerrain = false)
        } else {
            baseFilter
        }
        val isMouselook = cameraRig.mode == CameraMode.MOUSELOOK
        lastSyncedMouselook = isMouselook
        updateWornHuds()
        syncWaterPrims(now / 1_000_000L)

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
        val readyVersionBeforeSync = readyAttachmentsVersion
        val materialVersionBeforeSync = materialFetcher.completionVersion
        val drawDist = effectiveDrawDistanceMeters()
        // Ensure poses, `.anim` tracks, VisualParams morphs, ARC JellyDolls, and progressive BoM are ready.
        if (!freezeFrameEnabled) {
            val skinDistances = WorldRenderOptimization.resolveAvatarSkinDistances(
                deviceTier = deviceTier,
                budgetTier = budget.tier,
                batterySaverEnabled = effectiveBatterySaver,
                drawDistanceMeters = drawDist,
                baseCpuDistanceMeters = AVATAR_SKIN_DISTANCE,
                baseGpuDistanceMeters = AVATAR_GPU_SKIN_DISTANCE,
            )
            val effectiveMaxArc = effectiveMaxAvatarComplexity()
            lastEffectiveMaxAvatarComplexity = effectiveMaxArc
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
                maxSkinDistanceMeters = skinDistances.activeDistanceMeters(effectiveGpuSkinningEnabled),
                nameLookup = attachmentNameLookup,
                effectiveMaxAvatarComplexity = effectiveMaxArc,
            )
        }
        val keep = HashSet<Long>()
        var pending = 0
        var failed = 0
        var skippedSculpts = 0
        val culler = frustumCuller
        val maxObjects = effectiveMaxDrawnObjects()
        val selfLocalId = ownLocalId
        val sceneVersion = session.scene.structuralVersion
        val blacklist = assetBlacklist
        val blVer = blacklistVersion.get()
        val derenderedIds = blacklist.objectAndAvatarIds
        val minScreenSizePx = WorldRenderOptimization.resolveScreenSizeCullMinPx(
            deviceTier = deviceTier,
            thermalTier = appliedThermalTier,
            batterySaverEnabled = effectiveBatterySaver,
        )
        val vpHeight = cullingParams.viewportHeightPx
        val currentFov = cullingParams.fovYDegrees
        val exemptIds = selectedLocalIds
        val meshDecodeVer = meshes.decodeCompletionVersion
        val culling = (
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
                meshDecodeVersion = meshDecodeVer,
                isHeadRiggedMesh = meshes::peekIsHeadRigged,
            )
        }
        val avatars = culling.avatarsCount
        val attachments = culling.attachmentsCount
        val culled = culling.culledCount
        animatedDrawnIds.clear()
        flexDrawnIds.clear()
        texAnimDrawnIds.clear()
        pendingRiggedAttachmentOwners.clear()
        var created = 0
        var staticCandidatesPrepared = 0
        var drawnCount = 0
        val effectiveLodFactor = effectiveWorldLodFactor(lodFactor, budget.lodScaleMultiplier)
        val eyeForAlpha = cullingParams.camPos
        val pendingStaticInstances = ArrayList<Pair<StaticInstanceBatchKey, PendingStaticInstance>>()
        visibleStaticCandidateIds.clear()
        deferredPooledStaticIds.clear()
        val pbrMaterialVerForSync = materialFetcher.completionVersion
        val legacyMaterialVerForSync = resolveLegacyMaterialCompletionVersion(legacyMaterialFetcher)
        val allowLitBlendForSync = isLitBlendAllowed()
        val allowTwoPassBlendForSync = isTwoPassBlendAllowed(allowLitBlendForSync)
        val tierPolicyForSync = RenderTierPolicy.forTier(deviceTier)
        val highlightTransparentForSync = renderDebugFilter.highlightTransparent
        sceneAddBatch.clear()
        for (c in candidates) {
            if (drawnCount >= maxObjects) break
            val o = c.obj
            val dist = sqrt(c.distSq)
            val effectiveRadius = if (c.ownerAvatar != null) maxOf(meshRadius(o), AVATAR_ATTACHMENT_MIN_RADIUS) else meshRadius(o)
            val currentMeshLod = drawn[o.localId]?.meshLod ?: staticInstancePool.meshLodFor(o.localId)
            val meshLod = if (!o.isAvatar && (o.pcode == PCode.PRIM || PCode.isFoliage(o.pcode))) {
                MeshLod.selectLodName(dist, effectiveRadius, effectiveLodFactor, currentLod = currentMeshLod)
            } else {
                null
            }
            val ownerKey = c.ownerAvatar?.localId ?: 0L
            val animeshRoot = session.scene.animeshRoot(o)
            val animeshRootKey = animeshRoot?.localId ?: 0L
            val castShadows = shadowsSupported &&
                WorldRenderOptimization.shouldCastShadows(
                    o,
                    hud = false,
                    dist,
                    effectiveRadius,
                    drawDist,
                    pbrAlphaModeForFace = { faceIdx -> resolvePbrAlphaModeNoFetch(o, faceIdx) },
                )
            val sig = signature(o, meshLod, ownerKey, c.attachRoot?.attachmentPoint ?: 0, animeshRootKey)
            val attPointName = c.attachRoot?.let { AttachmentPoint.of(it.attachmentPoint)?.name }
            val isSelfAv = o.isAvatar && o.localId == selfLocalId
            val isBodyAtt = c.attachRoot != null
            val isSelfAtt = isBodyAtt && c.ownerAvatar?.localId == selfLocalId
            val geomKind = when {
                o.isAvatar -> "AvatarBody"
                o.isTree -> "Tree"
                o.isGrass -> "Grass"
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
                    staticInstancingSupported = staticInstancingSupported,
                )
            ) {
                visibleStaticCandidateIds += o.localId
                val cachedPrepared = tryReuseCachedStaticInstanceCandidate(
                    candidate = c,
                    distMeters = dist,
                    sig = sig,
                    meshLod = meshLod,
                    castShadows = castShadows,
                    tierPolicy = tierPolicyForSync,
                    allowLitBlend = allowLitBlendForSync,
                    allowTwoPassBlend = allowTwoPassBlendForSync,
                    pbrMaterialVersion = pbrMaterialVerForSync,
                    legacyMaterialVersion = legacyMaterialVerForSync,
                )
                when (
                    StaticInstancingPolicy.resolveStaticCandidatePrepDecision(
                        hasValidCachedCandidate = cachedPrepared != null,
                        created = staticCandidatesPrepared,
                        maxCreatePerSync = budget.maxCreatePerSync,
                    )
                ) {
                    StaticCandidatePrepDecision.REUSE_CACHED -> {
                        val prepared = cachedPrepared!!
                        pendingStaticInstances += prepared.batchKey to prepared
                        drawnCount++
                        continue
                    }

                    StaticCandidatePrepDecision.DEFER_OVER_BUDGET -> {
                        forceSync = true
                        if (drawn[o.localId] != null) {
                            keep += o.localId
                            drawnCount++
                        } else if (staticInstancePool.hasMember(o.localId)) {
                            deferredPooledStaticIds += o.localId
                            drawnCount++
                        }
                        continue
                    }

                    StaticCandidatePrepDecision.PREPARE_UNCACHED -> Unit
                }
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
                    facesForFallbackLod = { fallbackLod -> facesForInternal(o, dist, lodOverride = fallbackLod, enqueueOnMiss = false) },
                    onFallbackResolved = { fallbackLod ->
                        activeMeshLod = fallbackLod
                        activeSig = signature(o, fallbackLod, ownerKey)
                    },
                    onKeepExistingDrawn = {
                        keep += o.localId
                        drawnCount++
                    },
                ) ?: continue
                val prepared = resolveOrPrepareStaticInstanceCandidate(
                    candidate = c,
                    distMeters = dist,
                    sig = activeSig,
                    meshLod = activeMeshLod,
                    castShadows = castShadows,
                    faces = faces,
                    geomKind = geomKind,
                    assetStr = assetStr,
                    tierPolicy = tierPolicyForSync,
                    allowLitBlend = allowLitBlendForSync,
                    allowTwoPassBlend = allowTwoPassBlendForSync,
                    pbrMaterialVersion = pbrMaterialVerForSync,
                    legacyMaterialVersion = legacyMaterialVerForSync,
                )
                if (prepared != null) {
                    if (!prepared.reusedFromCache) {
                        staticCandidatesPrepared++
                    }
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
                val flexReady = if (o.flexible != null && o.sculpt == null && o.pcode == PCode.PRIM) {
                    val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
                    val detail = MeshLod.primDetailForLodName(meshLod)
                    val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
                    val primKey = SharedGeometryKey.Prim(o.params, mask, detail, planarKey)
                    val readyFlex = readyFlexGeometry[primKey]
                    val sharedFlexEntry = if (readyFlex == null) sharedPool.getGeometry(primKey) else null
                    val flexPacked = readyFlex?.packedFaces ?: sharedFlexEntry?.currentFilamentPacked()
                    val baseFaces = readyFlex?.cpuFaces ?: sharedFlexEntry?.faces
                    val canUploadFlex = flexPacked != null && !baseFaces.isNullOrEmpty() &&
                        (remainingGeometryUploadBudgetNs > 0L || (geometryDrainResult.uploadedCount == 0 && flexUploadsThisSync == 0))
                    when {
                        flexPacked == null || baseFaces.isNullOrEmpty() -> {
                            val spec = if (sharedFlexEntry != null) {
                                GeometryBuildSpec.PackOnly(sharedFlexEntry.faces)
                            } else {
                                GeometryBuildSpec.Prim(
                                    params = o.params,
                                    mirrorMask = mask,
                                    detail = detail,
                                    scale = o.scale,
                                    textures = o.textures,
                                )
                            }
                            val _ = geometryWorker.enqueue(
                                key = primKey,
                                spec = spec,
                                distanceSq = c.distSq,
                                localId = o.localId,
                                includeCpuFaces = true,
                            )
                            null
                        }

                        !canUploadFlex -> {
                            forceSync = true
                            null
                        }

                        else -> {
                            val uploadStartNs = System.nanoTime()
                            val gpuFaces = flexPacked.map { Geometry.uploadPacked(engine, it) }
                            val elapsedNs = (System.nanoTime() - uploadStartNs).coerceAtLeast(0L)
                            remainingGeometryUploadBudgetNs = (remainingGeometryUploadBudgetNs - elapsedNs).coerceAtLeast(0L)
                            flexUploadsThisSync++
                            if (sharedFlexEntry != null) {
                                sharedPool.recordPackedHit()
                                val _ = sharedPool.consumeGeometryAfterGpuUpload(primKey, keepCpuFacesForSkinning = false)
                            }
                            gpuFaces to baseFaces
                        }
                    }
                } else {
                    null
                }
                val built: Drawn? = if (o.isAvatar) {
                    val useGpuAvatar = effectiveGpuSkinningEnabled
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
                    val hasInitialBounds = useGpuAvatar &&
                        avatarRenderer.evaluateInitialAvatarBodyBounds(o.localId, o.scale.z, initialPosedBoundsScratch)
                    buildDrawn(
                        o, sig, faces, ownsFaces = !useGpuAvatar, ownerAvatarLocalId = o.localId,
                        jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
                        initialPosedBounds = if (hasInitialBounds) initialPosedBoundsScratch else null,
                        isGpuSkinned = useGpuAvatar, boneCount = boneCount,
                        castShadows = castShadows,
                        isSelfAvatar = isSelfAv, geometryKind = geomKind,
                        pendingSceneAdditions = sceneAddBatch,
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
                        pendingSceneAdditions = sceneAddBatch,
                    )
                } else if (o.flexible != null && o.sculpt == null && o.pcode == PCode.PRIM && flexReady != null) {
                    val (uploaded, baseFaces) = flexReady
                    buildDrawn(
                        o, sig, uploaded, ownsFaces = true, baseFlexMesh = baseFaces,
                        ownerAvatarLocalId = c.ownerAvatar?.localId, castShadows = castShadows,
                        isBodyAttachment = isBodyAtt, isSelfAttachment = isSelfAtt, attachmentPointName = attPointName,
                        meshLod = meshLod, geometryKind = geomKind,
                        pendingSceneAdditions = sceneAddBatch,
                    )
                } else if (o.flexible != null && o.sculpt == null && o.pcode == PCode.PRIM) {
                    null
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
                            pendingSceneAdditions = sceneAddBatch,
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
                setDrawnCastShadows(d, castShadows)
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
                    syncAvatarSilhouetteOverlayTransformAndBones(o.localId, d)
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
        sceneAddBatch.flush { entities -> scene.addEntities(entities) }
        val (instancedBatches, staticSingletons) =
            StaticInstancingPolicy.partitionBatches(
                candidates = pendingStaticInstances,
                localIdOf = { it.candidate.obj.localId },
            )
        val staticSingletonCreateLimit = StaticInstancingPolicy.resolveStaticSingletonCreateLimit(
            maxCreatePerSync = budget.maxCreatePerSync,
            instancedBatchCount = instancedBatches.size,
        )
        sceneAddBatch.clear()
        for (item in staticSingletons) {
            val c = item.candidate
            val o = c.obj
            val existing = drawn[o.localId]
            val d = DrawnRetentionPolicy.resolveDrawn(
                existing = existing,
                signatureMatches = existing != null && existing.signature == item.sig,
                created = created,
                maxCreatePerSync = staticSingletonCreateLimit,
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
                        pendingSceneAdditions = sceneAddBatch,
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
                if (created >= staticSingletonCreateLimit) {
                    keep += o.localId
                }
                continue
            }
            if (d === existing && d.appliedCastShadows != item.castShadows) {
                setDrawnCastShadows(d, item.castShadows)
                d.appliedCastShadows = item.castShadows
            }
            keep += o.localId
            val hasPendingPreview = d.appliedPreview.any { it } || d.appliedPbrPreview.any { it }
            if (StaticInstancingPolicy.shouldRefreshStaticSingletonTextures(
                    reusedExistingDrawn = d === existing,
                    reusedPreparedCandidate = item.reusedFromCache,
                    singletonSyncedOnce = d.staticSingletonSynced,
                    hasPendingPreviewMip = hasPendingPreview,
                    highlightTransparentChanged = d.lastSingletonHighlightTransparent != highlightTransparentForSync,
                )
            ) {
                refreshTextures(d, o, distMeters = item.distMeters)
                d.staticSingletonSynced = true
                d.lastSingletonHighlightTransparent = highlightTransparentForSync
            }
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
        sceneAddBatch.flush { entities -> scene.addEntities(entities) }
        val maxBatchCreations = StaticInstancingPolicy.resolveMaxBatchCreations(
            maxCreatePerSync = budget.maxCreatePerSync,
            created = created,
            instancedBatchCount = instancedBatches.size,
        )
        val batchSyncResult = staticInstancePool.syncBatches(
            groups = instancedBatches,
            maxBatchCreations = maxBatchCreations,
            deferredMemberIds = deferredPooledStaticIds,
            onRetainDeferredMember = { localId ->
                if (drawn[localId] != null) {
                    keep += localId
                }
            },
        )
        created += batchSyncResult.createdOrRebuilt
        if (batchSyncResult.deferred) {
            forceSync = true
        }
        val _ = preparedStaticCandidateCache.pruneNotIn(visibleStaticCandidateIds)
        sharedPool.pumpAsyncStreams(textureFetcherRef)
        val newlyUploaded = gpuTextures.drainPriorityQueueAndCollectUploaded(budget.maxUploadsPerFrame)
        pendingEvictedDrawn.clear()
        sceneRemoveBatch.clear()
        try {
            val it = drawn.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key !in keep) {
                    val evicted = e.value
                    it.remove()
                    readyAttachmentsVersion++
                    if (evicted.owner === scene) {
                        pendingEvictedDrawn += evicted
                        WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(
                            evicted.entity,
                            evicted.blendEntity,
                        ) { ent ->
                            sceneRemoveBatch.add(ent)
                        }
                    } else {
                        destroyDrawn(evicted)
                    }
                }
            }
            if (pendingEvictedDrawn.isNotEmpty()) {
                sceneRemoveBatch.flushRemoveAndDestroy(
                    removeBatch = { entities -> scene.removeEntities(entities) },
                    destroyEntity = { ent ->
                        engine.destroyEntity(ent)
                        EntityManager.get().destroy(ent)
                    },
                )
                for (i in pendingEvictedDrawn.indices) {
                    val evicted = pendingEvictedDrawn[i]
                    touchDrawnTextures(evicted)
                    finishDestroyDrawn(evicted)
                }
            }
        } finally {
            pendingEvictedDrawn.clear()
        }
        avatarRevealCoordinator.pruneAbsent(drawn.keys)
        // Issue #51: hide all-alpha-blend objects whose bounds contain the
        // camera (glass sheet = full-screen tint overlay); restore on exit.
        sceneRemoveBatch.clear()
        sceneAddBatch.clear()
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
                setDrawnSceneHidden(d, hide, hideBatch = sceneRemoveBatch, showBatch = sceneAddBatch)
            }
        }
        sceneRemoveBatch.flush { entities -> scene.removeEntities(entities) }
        sceneAddBatch.flush { entities -> scene.addEntities(entities) }
        if (newlyUploaded.isNotEmpty()) {
            for ((localId, d) in drawn) {
                val o = session.scene.get(localId) ?: continue
                if (drawnNeedsTextureRefresh(d, newlyUploaded)) {
                    refreshTextures(d, o)
                }
            }
            val invalidatedStatic = preparedStaticCandidateCache.markDirtyForTextures(newlyUploaded)
            if (invalidatedStatic > 0 || staticInstancePool.hasAnyTexture(newlyUploaded)) {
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
        } else {
            predictivePreloadCoordinator.clearAll()
        }

        val _ = geometryWorker.cancelStaleForRemovedObjects { localId -> session.scene.get(localId) != null }
        val hasPreviewMips = staticInstancePool.hasPreviewMips || drawn.values.any { d ->
            d.appliedPreview.any { it } || d.appliedPbrPreview.any { it }
        }
        hasPendingStreams = pending > 0 ||
            geometryWorker.hasPendingWork() ||
            textureFetcherRef.pending > 0 ||
            materialFetcher.pending > 0 ||
            hasPendingLegacyMaterials(legacyMaterialFetcher) ||
            hasPreviewMips
        if (
            created >= budget.maxCreatePerSync ||
            staticCandidatesPrepared >= budget.maxCreatePerSync ||
            gpuTextures.uploadsDeferredThisFrame ||
            geometryDrainResult.hasMoreReady ||
            geometryWorker.hasReady()
        ) {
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
        appliedOcclusion = d.appliedOcclusion,
        desiredOcclusion = d.desiredOcclusion,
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
        val sample = latestEnvSample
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

        val a11yStrings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings.fromContext(context)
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
                strings = a11yStrings,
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
            strings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings.fromContext(context),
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
            val resolved = AvatarAppearanceResolver.resolveFaceTexture(
                id = rawTexId,
                hasOwnerAvatar = ownerAvatar != null,
                state = ownerAppearance,
                avatarObjectTextures = ownerAvatar?.textures,
            )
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
            gpuSkinningSupported = gpuSkinningSupported,
            materialReady = true,
            cpuSkinRequired = o.localId in cpuSkinRequiredIds,
            boneCount = boneCount,
            allFacesRigged = allFacesRigged,
            anyFaceRequiresCpu = anyFaceRequiresCpu,
        )
    }

    /** Push `alt_inverse_bind_matrix` joint position overrides and `pelvis_offset` shifts from drawn rigged meshes into [avatarRenderer]. */
    private fun syncAvatarJointOverrides() {
        val avatarSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        val animeshSkins = HashMap<Long, ArrayList<LlMesh.MeshSkin>>()
        for (localId in animatedDrawnIds) {
            val d = drawn[localId] ?: continue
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
        val skinDistances = WorldRenderOptimization.resolveAvatarSkinDistances(
            deviceTier = deviceTier,
            budgetTier = currentBudget.tier,
            batterySaverEnabled = effectiveBatterySaver,
            drawDistanceMeters = effectiveDrawDistanceMeters(),
            baseCpuDistanceMeters = AVATAR_SKIN_DISTANCE,
            baseGpuDistanceMeters = AVATAR_GPU_SKIN_DISTANCE,
        )
        if (!posesAlreadyUpdated) {
            val effectiveMaxArc = effectiveMaxAvatarComplexity()
            lastEffectiveMaxAvatarComplexity = effectiveMaxArc
            avatarRenderer.updatePoses(
                scene = session.scene,
                dt = dt,
                nowNanos = now,
                ownAvatarId = session.selfId,
                cameraPos = activeFrameCubemapToken.pose?.eye ?: Vec3(camPos[0], camPos[1], camPos[2]),
                readyAttachmentIds = drawn.keys,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = materialFetcher.completionVersion,
                baseColorResolver = ::resolveBaseColorNoFetch,
                triangleLookup = attachmentTriangleLookup,
                meshDecodeVersion = meshes.decodeCompletionVersion,
                frustumCuller = frustumCuller,
                batterySaverEnabled = effectiveBatterySaver,
                governorTier = currentBudget.tier,
                maxSkinDistanceMeters = skinDistances.activeDistanceMeters(effectiveGpuSkinningEnabled),
                nameLookup = attachmentNameLookup,
                effectiveMaxAvatarComplexity = effectiveMaxArc,
            )
        }
        ownerTransformCache.beginFrame()
        val maxSkinD2 = skinDistances.cpuDistanceSq
        val maxGpuSkinD2 = skinDistances.gpuDistanceSq
        if (animatedDrawnIds.isEmpty()) return
        batchScope.withLocalTransformTransaction {
            for (localId in animatedDrawnIds) {
                val d = drawn[localId] ?: continue
                if (d.isAnimesh && d.riggedSkin != null) {
                    val o = session.scene.get(localId) ?: continue
                    val animeshRootId = d.animeshRootLocalId ?: localId
                    if (d.ownerAvatarLocalId != null) {
                        val attachRoot = session.scene.attachmentRoot(o) ?: continue
                        val ownerEntry = avatarRenderer.resolveOwnerTransform(
                            ownerTransformCache,
                            d.ownerAvatarLocalId,
                            session.scene,
                            now,
                        ) ?: continue
                        val owner = ownerEntry.avatar ?: continue
                        val attachSig = SharedAvatarPoseCoordinator.attachmentTransformSignature(
                            avatar = owner,
                            avatarWorldPos = ownerEntry.worldPos,
                            avatarWorldRot = ownerEntry.worldRot,
                            ownerPoseRevision = ownerEntry.poseRevision,
                            attachRoot = attachRoot,
                            member = o,
                            scene = session.scene,
                            isRigged = false,
                            isAnimesh = true,
                        )
                        if (attachSig == SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE ||
                            d.appliedAttachmentTransformSignature != attachSig
                        ) {
                            if (!avatarRenderer.attachmentWorldTransformInto(
                                    avatar = owner,
                                    avatarWorldPos = ownerEntry.worldPos,
                                    avatarWorldRot = ownerEntry.worldRot,
                                    attachRoot = attachRoot,
                                    member = o,
                                    scene = session.scene,
                                    isRigged = false,
                                    out = attachmentTransformScratch,
                                    isAnimesh = true,
                                )
                            ) {
                                continue
                            }
                            applyTransformAndMarkProjectorShadow(
                                d,
                                attachmentTransformScratch.px,
                                attachmentTransformScratch.py,
                                attachmentTransformScratch.pz,
                                attachmentTransformScratch.qx,
                                attachmentTransformScratch.qy,
                                attachmentTransformScratch.qz,
                                attachmentTransformScratch.qw,
                                attachmentTransformScratch.sx,
                                attachmentTransformScratch.sy,
                                attachmentTransformScratch.sz,
                                isAvatar = true,
                                isAvatarOrAnimeshBounds = true,
                            )
                            if (attachSig != SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                                d.appliedAttachmentTransformSignature = attachSig
                            }
                        }
                        val prevPoseRev = d.appliedPoseRevision
                        reskinRiggedIfWithinDistance(animeshRootId, isAnimesh = true, d.worldCenterPos, d, maxSkinD2, maxGpuSkinD2)
                        if (d.appliedPoseRevision != prevPoseRev) {
                            markProjectorShadowDirtyIfInFrustum(
                                d.worldCenterPos.x,
                                d.worldCenterPos.y,
                                d.worldCenterPos.z,
                                drawnBoundRadius(d, isAvatarOrAnimesh = true),
                                isAvatar = true,
                            )
                        }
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
                    val ownerEntry = avatarRenderer.resolveOwnerTransform(
                        ownerTransformCache,
                        o.localId,
                        session.scene,
                        now,
                    ) ?: continue
                    val avPos = ownerEntry.worldPos
                    val avRot = ownerEntry.worldRot
                    val dx = avPos.x - camPos[0]
                    val dy = avPos.y - camPos[1]
                    val dz = avPos.z - camPos[2]
                    val prevPoseRev = d.appliedPoseRevision
                    val limitD2 = avatarReskinMaxDistanceSq(d.isGpuSkinned, maxSkinD2, maxGpuSkinD2)
                    if (dx * dx + dy * dy + dz * dz <= limitD2) {
                        avatarRenderer.reskinAvatarBodyIfNeeded(o.localId, d, rm)
                    }
                    if (d.appliedPoseRevision != prevPoseRev) {
                        markProjectorShadowDirtyIfInFrustum(
                            avPos.x,
                            avPos.y,
                            avPos.z,
                            drawnBoundRadius(d, isAvatarOrAnimesh = true),
                            isAvatar = true,
                        )
                    }
                    applyTransformAndMarkProjectorShadow(
                        d,
                        avPos.x,
                        avPos.y,
                        avPos.z,
                        avRot.x,
                        avRot.y,
                        avRot.z,
                        avRot.w,
                        1f,
                        1f,
                        1f,
                        isAvatar = true,
                        isAvatarOrAnimeshBounds = true,
                    )
                    syncAvatarSilhouetteOverlayTransformAndBones(o.localId, d)
                } else {
                    val attachRoot = session.scene.attachmentRoot(o) ?: continue
                    val ownerEntry = avatarRenderer.resolveOwnerTransform(
                        ownerTransformCache,
                        ownerId,
                        session.scene,
                        now,
                    ) ?: continue
                    val owner = ownerEntry.avatar ?: continue
                    val prevPoseRev = d.appliedPoseRevision
                    if (d.isRiggedAttachment && d.riggedSkin != null) {
                        reskinRiggedIfWithinDistance(owner.localId, isAnimesh = false, ownerEntry.worldPos, d, maxSkinD2, maxGpuSkinD2)
                    }
                    if (d.appliedPoseRevision != prevPoseRev) {
                        markProjectorShadowDirtyIfInFrustum(
                            ownerEntry.worldPos.x,
                            ownerEntry.worldPos.y,
                            ownerEntry.worldPos.z,
                            2.5f,
                            isAvatar = true,
                        )
                    }
                    val attachSig = SharedAvatarPoseCoordinator.attachmentTransformSignature(
                        avatar = owner,
                        avatarWorldPos = ownerEntry.worldPos,
                        avatarWorldRot = ownerEntry.worldRot,
                        ownerPoseRevision = ownerEntry.poseRevision,
                        attachRoot = attachRoot,
                        member = o,
                        scene = session.scene,
                        isRigged = d.isRiggedAttachment,
                    )
                    if (attachSig == SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE ||
                        d.appliedAttachmentTransformSignature != attachSig
                    ) {
                        if (!avatarRenderer.attachmentWorldTransformInto(
                                avatar = owner,
                                avatarWorldPos = ownerEntry.worldPos,
                                avatarWorldRot = ownerEntry.worldRot,
                                attachRoot = attachRoot,
                                member = o,
                                scene = session.scene,
                                isRigged = d.isRiggedAttachment,
                                out = attachmentTransformScratch,
                            )
                        ) {
                            continue
                        }
                        applyTransformAndMarkProjectorShadow(
                            d,
                            attachmentTransformScratch.px,
                            attachmentTransformScratch.py,
                            attachmentTransformScratch.pz,
                            attachmentTransformScratch.qx,
                            attachmentTransformScratch.qy,
                            attachmentTransformScratch.qz,
                            attachmentTransformScratch.qw,
                            attachmentTransformScratch.sx,
                            attachmentTransformScratch.sy,
                            attachmentTransformScratch.sz,
                            isAvatar = true,
                            isAvatarOrAnimeshBounds = false,
                        )
                        if (attachSig != SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                            d.appliedAttachmentTransformSignature = attachSig
                        }
                    }
                }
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
        pendingSceneAdditions: EntityBatchBuffer? = null,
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
            if (ownerAvatar != null && !isAnimesh && meshes.failure(assetId) == null) {
                pendingRiggedAttachmentOwners += ownerAvatar.localId
            }
            onMissingAsset(assetId)
            return null
        }
        val isRigged = decoded.skin != null && decoded.faces.any { it.isRigged }
        if (isRigged) {
            if (ownerAvatar != null && !isAnimesh &&
                renderDebugFilter.isolatedLocalId != o.localId &&
                avatarRevealCoordinator.isAttachmentDisplayGated(ownerAvatar.localId)
            ) {
                // Keep streaming active (meshes.request() already ran above) while suppressing
                // premature display of incomplete rigged attachments until REVEALING/READY.
                return null
            }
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
            val jointBounds = decoded.jointBounds
            val hasInitialBounds = useGpu &&
                avatarRenderer.evaluateInitialRiggedBounds(
                    ownerAvatarLocalId = ownerAvatar?.localId,
                    objectLocalId = poseOwnerId,
                    isAnimesh = isAnimesh,
                    fallbackScaleZ = fallbackScaleZ,
                    skin = decoded.skin!!,
                    jointBounds = jointBounds,
                    outBounds = initialPosedBoundsScratch,
                )
            val built = buildDrawn(
                o, sig, faces,
                ownsFaces = !useGpu,
                isRiggedAttachment = ownerAvatar != null && !isAnimesh,
                isAnimesh = isAnimesh,
                animeshRootLocalId = animeshRoot?.localId,
                ownerAvatarLocalId = ownerAvatar?.localId,
                riggedSkin = decoded.skin,
                jointBounds = jointBounds,
                initialPosedBounds = if (hasInitialBounds) initialPosedBoundsScratch else null,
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
                pendingSceneAdditions = pendingSceneAdditions,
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
        val faces = uploadCachedMeshFaces(
            assetId = assetId,
            lod = lod,
            mask = mask,
            rawFaces = decoded.faces,
            distanceSq = dist * dist,
            localId = o.localId,
        ) ?: return null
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
            pendingSceneAdditions = pendingSceneAdditions,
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
        val limitD2 = avatarReskinMaxDistanceSq(d.isGpuSkinned, maxSkinD2, maxGpuSkinD2)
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
                windDir = SharedFlexiblePrimPolicy.resolveWorldWindDir(latestWeatherFrame),
                baseFlexMeshOf = { it.baseFlexMesh },
                facesOf = { it.faces },
                worldCenterPosOf = { it.worldCenterPos },
                worldCenterRotOf = { it.worldCenterRot },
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
                    val box = buildClampedFlexiAabb(minX, minY, minZ, maxX, maxY, maxZ)
                    d.localBoundingBox = box
                    d.cullingLocalHalfExtents = cullingLocalHalfExtentsFromBox(d.localHalfExtents, box)
                    d.cullingWorldHalfExtents = Vec3(
                        maxOf(0.04f, abs(d.appliedScale.x) * d.cullingLocalHalfExtents.x),
                        maxOf(0.04f, abs(d.appliedScale.y) * d.cullingLocalHalfExtents.y),
                        maxOf(0.04f, abs(d.appliedScale.z) * d.cullingLocalHalfExtents.z),
                    )
                    if (d.blendEntity != 0) {
                        val blendRi = rm.getInstance(d.blendEntity)
                        if (blendRi != 0) rm.setAxisAlignedBoundingBox(blendRi, box)
                    }
                },
            )
        }
        if (texAnimDrawnIds.isNotEmpty()) {
            val _ = FilamentTextureAnimStepper.step(
                texAnimDrawnIds = texAnimDrawnIds,
                drawn = drawn,
                scene = session.scene,
                elapsedSeconds = elapsedSeconds,
                frustumCuller = frustumCuller,
                uvScratch = texAnimUvScratch,
                defaultAppearance = WHITE_APPEARANCE,
                faceCountOf = { it.faces.size },
                faceIndexOf = { d, faceSlot -> d.faces[faceSlot].faceIndex },
                appearanceOf = { d, faceSlot -> d.apps.getOrNull(faceSlot) },
                worldCenterPosOf = { it.worldCenterPos },
                worldCenterRotOf = { it.worldCenterRot },
                worldHalfExtentsOf = { it.cullingWorldHalfExtents },
                ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
                applyFaceUv = { d, faceSlot, repeatU, repeatV, offsetU, offsetV, rotation ->
                    val mi = materialInstanceForFace(d, faceSlot)
                    if (mi == null) {
                        false
                    } else {
                        runCatching {
                            mi.setParameter("uUvXform", repeatU, repeatV, offsetU, offsetV)
                            mi.setParameter("uRotation", rotation)
                        }.isSuccess
                    }
                },
            )
        }
    }

    private fun setDrawnCastShadows(d: Drawn, castShadows: Boolean) {
        val primaryInst = rm.getInstance(d.entity)
        if (primaryInst != 0) rm.setCastShadows(primaryInst, castShadows)
        if (d.blendEntity != 0) {
            val blendInst = rm.getInstance(d.blendEntity)
            if (blendInst != 0) rm.setCastShadows(blendInst, false)
        }
    }

    private fun setDrawnSceneHidden(
        d: Drawn,
        hide: Boolean,
        hideBatch: EntityBatchBuffer? = null,
        showBatch: EntityBatchBuffer? = null,
    ) {
        if (hide) {
            if (hideBatch != null && d.owner === scene) {
                hideBatch.add(d.entity)
                hideBatch.add(d.blendEntity)
            } else {
                d.owner.remove(d.entity)
                if (d.blendEntity != 0) d.owner.remove(d.blendEntity)
            }
        } else {
            if (showBatch != null && d.owner === scene) {
                showBatch.add(d.entity)
                showBatch.add(d.blendEntity)
            } else {
                d.owner.addEntity(d.entity)
                if (d.blendEntity != 0) d.owner.addEntity(d.blendEntity)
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
                        .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, face.vb, face.ib, face.indexOffset, face.indexCount)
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
        syncParcelOverlay()
    }

    private fun clearParcelOverlayRenderables() {
        for (ent in parcelOverlayEntities) {
            scene.remove(ent)
            engine.destroyEntity(ent)
            EntityManager.get().destroy(ent)
        }
        parcelOverlayEntities.clear()
        for (face in parcelOverlayFaces) {
            face.destroy(engine)
        }
        parcelOverlayFaces.clear()
    }

    /**
     * Keep 3D terrain-draped parcel property lines, land ownership tints, and 40m ban-line fences
     * synced with [ViewerSession.parcelOverlay] and [ViewerSession.heightmap], rebuilding only
     * when version, toggles, or quantized avatar cell (for ban lines) change.
     */
    private fun syncParcelOverlay() {
        val filter = renderDebugFilter
        val effectivePropertyLines = showPropertyLines || filter.showPropertyLines
        val effectiveLandOwners = showLandOwners || filter.showLandOwners
        val effectiveBanMode = if (banLineMode != BanLineMode.HIDE) banLineMode else filter.banLineMode

        if (!effectivePropertyLines && !effectiveLandOwners && effectiveBanMode == BanLineMode.HIDE) {
            if (parcelOverlayEntities.isNotEmpty() || lastParcelOverlayVersion != -1) {
                clearParcelOverlayRenderables()
                lastParcelOverlayVersion = -1
                lastParcelTerrainVersion = -1
                lastParcelShowPropertyLines = false
                lastParcelShowLandOwners = false
                lastParcelBanLineMode = BanLineMode.HIDE
                lastParcelAvatarCellX = -1
                lastParcelAvatarCellY = -1
            }
            return
        }

        val avatarPos = session.agentPosition.value
        val trackAvatarCell = effectiveBanMode != BanLineMode.HIDE &&
            avatarPos != null &&
            session.parcelOverlayState.hasAnyRestrictedCells
        val cellX = if (trackAvatarCell) {
            ParcelOverlayGeometry.quantizeAvatarCoord(avatarPos.x, effectiveBanMode)
        } else {
            -1
        }
        val cellY = if (trackAvatarCell) {
            ParcelOverlayGeometry.quantizeAvatarCoord(avatarPos.y, effectiveBanMode)
        } else {
            -1
        }

        val overlayVersion = session.parcelOverlayState.version
        val terrainVersion = session.heightmap.version
        if (
            overlayVersion == lastParcelOverlayVersion &&
            terrainVersion == lastParcelTerrainVersion &&
            effectivePropertyLines == lastParcelShowPropertyLines &&
            effectiveLandOwners == lastParcelShowLandOwners &&
            effectiveBanMode == lastParcelBanLineMode &&
            cellX == lastParcelAvatarCellX &&
            cellY == lastParcelAvatarCellY
        ) {
            return
        }

        clearParcelOverlayRenderables()
        lastParcelOverlayVersion = overlayVersion
        lastParcelTerrainVersion = terrainVersion
        lastParcelShowPropertyLines = effectivePropertyLines
        lastParcelShowLandOwners = effectiveLandOwners
        lastParcelBanLineMode = effectiveBanMode
        lastParcelAvatarCellX = cellX
        lastParcelAvatarCellY = cellY

        val meshSet = ParcelOverlayGeometry.build(
            snapshot = session.parcelOverlayState.snapshot(),
            heightmap = session.heightmap,
            showPropertyLines = effectivePropertyLines,
            showLandOwners = effectiveLandOwners,
            banLineMode = effectiveBanMode,
            avatarPos = avatarPos,
        )
        if (meshSet.isEmpty) return

        for (layer in meshSet.allLayers()) {
            val gpuFace = Geometry.upload(engine, layer.face)
            val mi = materials.face(
                FaceAppearance(
                    textureId = UUID(0L, 0L),
                    color = layer.color,
                    repeatU = 1f,
                    repeatV = 1f,
                    glow = 0.25f,
                    fullbright = true,
                ),
                null,
                blend = true,
                light = lighting,
                doubleSided = true,
            )
            val ent = EntityManager.get().create()
            tm.create(ent)
            RenderableManager.Builder(1)
                .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, gpuFace.vb, gpuFace.ib, gpuFace.indexOffset, gpuFace.indexCount)
                .material(0, mi)
                .boundingBox(gpuFace.bounds)
                .priority(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                .culling(false)
                .castShadows(false)
                .receiveShadows(false)
                .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
                .build(engine, ent)
            scene.addEntity(ent)
            parcelOverlayEntities.add(ent)
            parcelOverlayFaces.add(gpuFace)
        }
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
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, face.vb, face.ib, face.indexOffset, face.indexCount)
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
    private fun syncLights(dt: Float, shouldSyncNow: Boolean) {
        val regionHandle = session.region.value?.handle ?: 0L
        if (regionHandle != lastLightRegionHandle) {
            val previousRegion = lastLightRegionHandle
            lastLightRegionHandle = regionHandle
            lightFader.reset()
            lightSyncGate.invalidate()
            if (previousRegion != 0L) {
                freezeFrameEnabled = false
                evictInactiveCachesOnRegionChange()
            }
        }
        if (!session.scene.hasLights &&
            lightEntities.isEmpty() &&
            !lightFader.hasActiveFades &&
            activeBoundProjector == null &&
            !projectorShadowEnabledThisFrame
        ) {
            lightSyncGate.invalidate()
            if (stats.lights != 0) {
                stats = stats.copy(lights = 0)
            }
            return
        }
        val effectsBudget = resolveEffectsBudget()
        val gpuOverloaded = framePacing.isGpuOverloaded
        val effectiveSpotShadowDetail = if (!currentBudget.allowSpotShadows || gpuOverloaded || effectiveBatterySaver) {
            0
        } else {
            effectiveShadowDetail
        }
        val spotShadowMapSize = resolveSpotShadowMapSize(
            deviceTier = deviceTier,
            shadowDetail = effectiveSpotShadowDetail,
            shadowResolutionScale = shadowResolutionScale,
            gpuOverloaded = gpuOverloaded,
            batterySaverEnabled = effectiveBatterySaver,
        )
        val spotContactShadows = resolveSpotShadowContactShadows(
            shadowDetail = effectiveSpotShadowDetail,
            gpuOverloaded = gpuOverloaded,
            batterySaverEnabled = effectiveBatterySaver,
            deviceTier = deviceTier,
        )
        val sceneVersion = session.scene.lightVersion
        val camX = camPos[0]
        val camY = camPos[1]
        val camZ = camPos[2]
        if (!lightSyncGate.shouldSync(
                sceneVersion = sceneVersion,
                camX = camX,
                camY = camY,
                camZ = camZ,
                targetX = targetX,
                targetY = targetY,
                targetZ = targetZ,
                maxLocalLights = effectsBudget.maxFilamentLocalLights,
                maxLightRangeMeters = effectsBudget.maxLightRangeMeters,
                allowProjectorPrefetch = effectsBudget.allowProjectorPrefetch,
                effectiveSpotShadowDetail = effectiveSpotShadowDetail,
                effectiveBatterySaver = effectiveBatterySaver,
                gpuOverloaded = gpuOverloaded,
                hasActiveFades = lightFader.hasActiveFades,
                allowPendingProjectorRetry = shouldSyncNow,
                spotShadowMapSize = spotShadowMapSize,
            )
        ) {
            activeBoundProjector?.texture?.let { gpuTextures.touch(it) }
            return
        }
        val cam = Vec3(camX, camY, camZ)
        val candidates = lightCandidatesScratch
        candidates.clear()
        // Projector inputs (design §6, E-3 material pass): rotation + scale +
        // image block per light, for the bound-projector resolve below.
        // worldTransform composes position/rotation only — the projector uses
        // the object's own scale, the viewer's setupSpotLight reading.
        val projectorInputs = projectorInputsScratch
        projectorInputs.clear()
        session.scene.forEachLightObject { o ->
            val light = o.light ?: return@forEachLightObject
            val wt = session.scene.worldTransform(o) ?: return@forEachLightObject
            candidates += LightCandidate(o.localId, wt.first, light, rotation = wt.second, lightImage = o.lightImage)
            o.lightImage?.let { projectorInputs[o.localId] = Triple(wt.second, o.scale, it) }
        }
        val budgetedCandidates = budgetedLightCandidatesScratch
        LocalLightBudgeter.selectTopLightsInto(
            candidates = candidates,
            cameraPos = cam,
            maxLights = effectsBudget.maxFilamentLocalLights,
            maxRangeMeters = effectsBudget.maxLightRangeMeters,
            out = budgetedCandidates,
            scratch = lightBudgetScratch,
            idOf = { it.localId },
            posOf = { it.position },
            radiusOf = { it.params.radius },
            intensityOf = { it.params.intensity },
        )
        val faded = fadedLightsScratch
        lightFader.updateInto(
            out = faded,
            candidates = budgetedCandidates,
            cameraPos = cam,
            farClip = effectsBudget.maxLightRangeMeters,
            deferred = true,
            frameIntervalSeconds = dt,
        )
        val nearby = nearbyLightsScratch
        nearby.clear()
        for (i in 0 until faded.size) {
            val f = faded[i]
            nearby += NearbyLight(f.localId, f.position, f.params, f.distance, f.rotation, f.lightImage)
        }
        val specs = lightSpecsScratch
        resolveFilamentLightsInto(nearby, specs)
        // Projector pass (design §6, E-3 material pass): prefetch each textured
        // spot's projection texture so the material-side `postLighting` term can
        // bind it when resident. `get` returns null while downloading /
        // decoding / failed and retries on the next sync — the same
        // no-back-off policy as the other binds; a resident texture is a
        // HashMap hit that marks it used-this-frame (eviction protection).
        // Residency is remembered here so the bound-projector resolve below
        // (and the width it needs for PROJECTOR_LOD) costs no second fetch.
        val residentProjectorTextures = residentProjectorTexturesScratch
        residentProjectorTextures.clear()
        var pendingProjectorTextures = false
        if (effectsBudget.allowProjectorPrefetch) {
            for (i in 0 until specs.size) {
                val tex = specs[i].projectionTexture ?: continue
                val resident = gpuTextures.get(tex, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false)
                if (resident != null) {
                    residentProjectorTextures[tex] = resident
                } else if (!gpuTextures.failed(tex)) {
                    pendingProjectorTextures = true
                }
            }
        }
        // The bound projector is the FIRST textured spot in selection order
        // (closest-first) whose texture is resident. Its Filament entity is
        // suppressed below — the light IS the material term — and it is
        // excluded from the spot shadow slots: no shadow map exists for a
        // suppressed entity, and the next spots still win shadows.
        val projectorCandidates = projectorCandidatesScratch
        projectorCandidates.clear()
        for (i in 0 until specs.size) {
            val spec = specs[i]
            if (!spec.isSpot || spec.projectionTexture == null) continue
            val (rotation, scale, image) = projectorInputs[spec.localId] ?: continue
            projectorCandidates += ProjectorCandidate(spec, image, rotation, scale)
        }
        val projector = selectBoundProjector(projectorCandidates) { residentProjectorTextures[it]?.width }
        val projectorGpuTexture = projector?.let { gpuTextures.peekResident(it.texture, TextureColorSpace.SRGB, allowCompactRgb565 = false) }
        val projectorTexture = projectorGpuTexture?.texture
        val projectorRequiresShaderSrgbDecode = projectorGpuTexture?.requiresShaderSrgbDecode == true
        // Spot shadow slots (design §6, E-3 spot shadows): the ≤ 2 winning
        // spots by projected pixel area, gated on shadowDetail ≥ 2. The
        // camera forward axis is the lookAt direction (target − camPos).
        val camAt = (Vec3(targetX, targetY, targetZ + 1f) - cam).normalized()
        val shadowCandidateSpecs = shadowCandidateSpecsScratch
        shadowCandidateSpecs.clear()
        val projectorLocalId = projector?.localId
        for (i in 0 until specs.size) {
            val spec = specs[i]
            if (spec.localId != projectorLocalId) {
                shadowCandidateSpecs += spec
            }
        }
        val previousShadowWinners = previousShadowWinnersScratch
        previousShadowWinners.clear()
        for ((localId, casts) in appliedLightShadow) {
            if (casts) previousShadowWinners += localId
        }
        val shadowWinners = selectSpotShadowLights(shadowCandidateSpecs, cam, camAt, effectiveSpotShadowDetail, previousWinners = previousShadowWinners)
        val visibilityById = lightVisibilityByIdScratch
        visibilityById.clear()
        for (i in 0 until faded.size) {
            val f = faded[i]
            visibilityById[f.localId] = f.visibility
        }
        val keep = keepLightsScratch
        keep.clear()
        for (i in 0 until specs.size) {
            val spec = specs[i]
            // Suppressed: the bound projector's light is the material-side
            // `postLighting` term, not a Filament entity — keeping the entity
            // would double-count it, and dropping the term would leave the
            // spot dark. Skipping it here also leaves it out of `keep`, so
            // the stale sweep below destroys any entity it had.
            if (spec.localId == projectorLocalId) continue
            keep += spec.localId
            val visibility = visibilityById.getValue(spec.localId)
            val castsShadow = spec.localId in shadowWinners
            val existing = lightEntities[spec.localId]
            val targetSpotMapSize = if (spec.isSpot && castsShadow) spotShadowMapSize else 0
            val targetSpotContactShadows = spec.isSpot && castsShadow && spotContactShadows
            if (existing == null) {
                lightEntities[spec.localId] = createLightEntity(
                    spec,
                    visibility,
                    castsShadow,
                    spotShadowMapSize,
                    targetSpotContactShadows,
                )
                appliedLightSpecs[spec.localId] = spec
                appliedLightVisibility[spec.localId] = visibility
                appliedLightShadow[spec.localId] = castsShadow
                appliedLightShadowMapSize[spec.localId] = targetSpotMapSize
                appliedLightShadowContactShadows[spec.localId] = targetSpotContactShadows
            } else {
                val applied = appliedLightSpecs[spec.localId]
                val specChanged = applied != spec
                val shadowCasterChanged = appliedLightShadow[spec.localId] != castsShadow
                val shadowOptionsChanged = spec.isSpot && castsShadow && (
                    shadowCasterChanged ||
                        appliedLightShadowMapSize[spec.localId] != targetSpotMapSize ||
                        appliedLightShadowContactShadows[spec.localId] != targetSpotContactShadows ||
                        applied?.falloff != spec.falloff
                    )
                if (specChanged || shadowCasterChanged) {
                    if (shouldRebuildLightEntity(applied?.isSpot, spec.isSpot)) {
                        // No LightManager.setType: a point↔spot flip rebuilds the entity.
                        destroyLightEntity(spec.localId)
                        lightEntities[spec.localId] = createLightEntity(
                            spec,
                            visibility,
                            castsShadow,
                            spotShadowMapSize,
                            targetSpotContactShadows,
                        )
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
                            if (shadowOptionsChanged) {
                                lm.setShadowOptions(
                                    li,
                                    buildSpotShadowOptions(spotShadowMapSize, spec.falloff, targetSpotContactShadows),
                                )
                            }
                            if (shadowCasterChanged) {
                                lm.setShadowCaster(li, castsShadow)
                            }
                        }
                    }
                    appliedLightSpecs[spec.localId] = spec
                    appliedLightVisibility[spec.localId] = visibility
                    appliedLightShadow[spec.localId] = castsShadow
                    appliedLightShadowMapSize[spec.localId] = targetSpotMapSize
                    appliedLightShadowContactShadows[spec.localId] = targetSpotContactShadows
                } else if (shadowOptionsChanged) {
                    // Shadow budget, scale, or contact-shadow tier changed: update spotlight ShadowOptions in place.
                    val li = lm.getInstance(existing)
                    if (li != 0) {
                        lm.setShadowOptions(
                            li,
                            buildSpotShadowOptions(spotShadowMapSize, spec.falloff, targetSpotContactShadows),
                        )
                        if (appliedLightVisibility[spec.localId] != visibility) {
                            lm.setIntensityCandela(li, spec.intensityCandela * visibility)
                            appliedLightVisibility[spec.localId] = visibility
                        }
                    }
                    appliedLightShadowMapSize[spec.localId] = targetSpotMapSize
                    appliedLightShadowContactShadows[spec.localId] = targetSpotContactShadows
                } else if (appliedLightVisibility[spec.localId] != visibility) {
                    // Fade tick only: the spec is unchanged, only the visibility moved.
                    val li = lm.getInstance(existing)
                    if (li != 0) lm.setIntensityCandela(li, spec.intensityCandela * visibility)
                    appliedLightVisibility[spec.localId] = visibility
                }
            }
        }
        // Collect first: destroyLightEntity removes from lightEntities, which
        // must not happen while iterating its entries.
        val stale = staleLightsScratch
        stale.clear()
        for (localId in lightEntities.keys) {
            if (localId !in keep) stale += localId
        }
        for (i in 0 until stale.size) destroyLightEntity(stale[i])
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
            gpuOverloaded = gpuOverloaded,
        )
        materials.reproject(
            projector = projector,
            texture = projectorTexture,
            requiresShaderSrgbDecode = projectorRequiresShaderSrgbDecode,
        )
        if (stats.lights != lightEntities.size) {
            stats = stats.copy(lights = lightEntities.size)
        }
        lightSyncGate.recordSynced(
            sceneVersion = sceneVersion,
            camX = camX,
            camY = camY,
            camZ = camZ,
            targetX = targetX,
            targetY = targetY,
            targetZ = targetZ,
            maxLocalLights = effectsBudget.maxFilamentLocalLights,
            maxLightRangeMeters = effectsBudget.maxLightRangeMeters,
            allowProjectorPrefetch = effectsBudget.allowProjectorPrefetch,
            effectiveSpotShadowDetail = effectiveSpotShadowDetail,
            effectiveBatterySaver = effectiveBatterySaver,
            gpuOverloaded = gpuOverloaded,
            hasPendingProjectorTextures = pendingProjectorTextures,
            spotShadowMapSize = spotShadowMapSize,
        )
        clearLightSyncScratch()
    }

    private fun clearLightSyncScratch() {
        lightCandidatesScratch.clear()
        budgetedLightCandidatesScratch.clear()
        fadedLightsScratch.clear()
        nearbyLightsScratch.clear()
        lightSpecsScratch.clear()
        projectorInputsScratch.clear()
        residentProjectorTexturesScratch.clear()
        projectorCandidatesScratch.clear()
        shadowCandidateSpecsScratch.clear()
        previousShadowWinnersScratch.clear()
        lightVisibilityByIdScratch.clear()
        keepLightsScratch.clear()
        staleLightsScratch.clear()
    }

    private fun createLightEntity(
        spec: FilamentLightSpec,
        visibility: Float,
        castsShadow: Boolean,
        spotShadowMapSize: Int = SPOT_SHADOW_MAP_SIZE_DEFAULT,
        spotContactShadows: Boolean = false,
    ): Int {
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
            if (castsShadow) {
                b.shadowOptions(buildSpotShadowOptions(spotShadowMapSize, spec.falloff, spotContactShadows))
            }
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
        appliedLightShadowMapSize.remove(localId)
        appliedLightShadowContactShadows.remove(localId)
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
        gpuSkinningEnabled = effectiveGpuSkinningEnabled,
        cpuSkinRequired = o.localId in cpuSkinRequiredIds,
        pbrOverridesHash = session.scene.overridesFor(o.localId)?.hashCode() ?: 0,
        animeshRootLocalId = animeshRootLocalId,
        foliageTerrainKey = if (o.isGrass) FoliageMeshGenerator.terrainConformanceKey(o, session.heightmap) else 0L,
    )

    private fun clearReadyFlexGeometry() {
        readyFlexGeometry.clear()
        readyFlexGeometryBytes = 0L
    }

    private fun retainReadyFlexGeometry(key: SharedGeometryKey.Prim, ready: ReadyPackedGeometry) {
        val maxFlexBytes = minOf(MAX_READY_FLEX_GEOMETRY_BYTES, (sharedPool.maxGeometryPoolBytes / 8L).coerceAtLeast(256L * 1024L))
        if (ready.estimatedBytes > maxFlexBytes) return
        val existing = readyFlexGeometry.remove(key)
        if (existing != null) {
            readyFlexGeometryBytes = (readyFlexGeometryBytes - existing.estimatedBytes).coerceAtLeast(0L)
        }
        val it = readyFlexGeometry.entries.iterator()
        while (it.hasNext() && (readyFlexGeometry.size >= MAX_READY_FLEX_GEOMETRY_ENTRIES || readyFlexGeometryBytes + ready.estimatedBytes > maxFlexBytes)) {
            val victim = it.next().value
            readyFlexGeometryBytes = (readyFlexGeometryBytes - victim.estimatedBytes).coerceAtLeast(0L)
            it.remove()
        }
        if (readyFlexGeometry.size < MAX_READY_FLEX_GEOMETRY_ENTRIES && readyFlexGeometryBytes + ready.estimatedBytes <= maxFlexBytes) {
            readyFlexGeometry[key] = ready
            readyFlexGeometryBytes += ready.estimatedBytes
        }
    }

    private fun snapshotHeightmapForFoliage(): HeightmapSnapshot? {
        val hm = session.heightmap
        val ver = hm.version
        val cached = cachedHeightmapSnapshot
        if (cached != null && cachedHeightmapSnapshotVersion == ver) return cached
        val fresh = hm.snapshotImmutable()
        cachedHeightmapSnapshot = fresh
        cachedHeightmapSnapshotVersion = ver
        return fresh
    }

    private fun drainReadyGeometry(budget: AdaptiveFrameGovernor.BudgetSnapshot): BackgroundGeometryWorker.DrainResult = geometryWorker.drainReadyWithinBudget(
        uploadTimeBudgetNs = budget.uploadTimeBudgetNs,
        maxEntries = budget.maxCreatePerSync.coerceAtLeast(1),
    ) { ready ->
        installReadyGeometry(ready)
    }

    private fun installReadyGeometry(ready: ReadyPackedGeometry) {
        val key = ready.key
        if (sharedPool.isBackendSwapPinned && ready.cpuFaces != null) {
            val _ = sharedPool.putGeometry(key, ready.cpuFaces, filamentPacked = ready.packedFaces)
        }
        val stagingPool = if (sharedPool.isBackendSwapPinned) null else sharedPool.geometryScratchPool
        when (key) {
            is SharedGeometryKey.Prim -> {
                if (ready.cpuFaces != null) {
                    retainReadyFlexGeometry(key, ready)
                }
                val cacheKey = PrimCacheKey(key.params, key.mirrorMask, key.detail, key.planarKey)
                if (primCache[cacheKey] == null) {
                    primCache[cacheKey] = Geometry.uploadPacked(engine, ready.packedFaces, stagingPool)
                }
            }

            is SharedGeometryKey.Foliage -> {
                if (foliageCache[key] == null) {
                    foliageCache[key] = Geometry.uploadPacked(engine, ready.packedFaces, stagingPool)
                }
            }

            is SharedGeometryKey.Sculpt -> {
                val cacheKey = "${key.assetId}:${key.type}:${key.mirrorMask}:${key.gridSize}"
                if (sculptCache[cacheKey] == null) {
                    sculptCache[cacheKey] = Geometry.uploadPacked(engine, ready.packedFaces, stagingPool)
                }
            }

            is SharedGeometryKey.Mesh -> {
                val cacheKey = MeshCacheKey(key.assetId, key.lod, key.mirrorMask)
                if (meshCache[cacheKey] == null) {
                    meshCache[cacheKey] = Geometry.uploadPacked(engine, ready.packedFaces, stagingPool)
                }
            }

            is SharedGeometryKey.RiggedMesh -> Unit
        }
    }

    private fun uploadFromSharedOrEnqueue(
        sharedKey: SharedGeometryKey,
        distanceSq: Float,
        localId: Long,
        enqueueOnMiss: Boolean,
        buildSpecProvider: () -> GeometryBuildSpec?,
    ): List<GpuFace>? {
        val entry = sharedPool.getGeometry(sharedKey)
        if (entry != null) {
            val existingPacked = entry.currentFilamentPacked()
            if (existingPacked != null) {
                sharedPool.recordPackedHit()
                val stagingPool = if (sharedPool.isBackendSwapPinned) null else sharedPool.geometryScratchPool
                val uploaded = Geometry.uploadPacked(engine, existingPacked, stagingPool)
                val _ = sharedPool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                return uploaded
            }
            if (enqueueOnMiss) {
                val _ = geometryWorker.enqueue(
                    key = sharedKey,
                    spec = GeometryBuildSpec.PackOnly(entry.faces),
                    distanceSq = distanceSq,
                    localId = localId,
                    includeCpuFaces = sharedPool.isBackendSwapPinned,
                )
            }
            return null
        }
        if (!enqueueOnMiss) return null
        val spec = buildSpecProvider() ?: return null
        val _ = geometryWorker.enqueue(
            key = sharedKey,
            spec = spec,
            distanceSq = distanceSq,
            localId = localId,
            includeCpuFaces = sharedPool.isBackendSwapPinned,
        )
        return null
    }

    private fun uploadCachedMeshFaces(
        assetId: UUID,
        lod: String,
        mask: Int,
        rawFaces: List<MeshFace>,
        distanceSq: Float = 0f,
        localId: Long = 0L,
    ): List<GpuFace>? {
        val key = MeshCacheKey(assetId, lod, mask)
        meshCache[key]?.let { return it }
        val uploaded = uploadFromSharedOrEnqueue(
            sharedKey = SharedGeometryKey.Mesh(assetId, lod, mask),
            distanceSq = distanceSq,
            localId = localId,
            enqueueOnMiss = true,
        ) {
            GeometryBuildSpec.Mesh(rawFaces = rawFaces, mirrorMask = mask)
        } ?: return null
        meshCache[key] = uploaded
        return uploaded
    }

    /** Geometry for an object, or null if it is queued for background tessellation/packing or cannot be drawn yet. */
    internal fun facesFor(o: SimObject, distance: Float, lodOverride: String? = null): List<GpuFace>? = facesForInternal(o, distance, lodOverride, enqueueOnMiss = true)

    private fun facesForInternal(
        o: SimObject,
        distance: Float,
        lodOverride: String?,
        enqueueOnMiss: Boolean,
    ): List<GpuFace>? {
        if (o.isAvatar) return avatarRenderer.buildAvatarBodyFaces(o.localId, o.scale.z)
        val distSq = distance * distance
        if (PCode.isFoliage(o.pcode)) {
            val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
            val detailTier = MeshLod.detailFromName(lodOverride) ?: MeshLod.selectDetail(distance, meshRadius(o), lodFactor)
            val species = FoliageMeshGenerator.normalizedSpeciesId(o.pcode, o.treeSpecies)
            val terrainKey = FoliageMeshGenerator.terrainConformanceKey(o, session.heightmap)
            val sharedKey = SharedGeometryKey.Foliage(o.pcode, species, detailTier, mask, terrainKey)
            foliageCache[sharedKey]?.let { return it }
            val up = uploadFromSharedOrEnqueue(sharedKey, distSq, o.localId, enqueueOnMiss) {
                when {
                    PCode.isTree(o.pcode) -> GeometryBuildSpec.FoliageTree(
                        speciesId = o.treeSpecies,
                        detailTier = detailTier,
                        mirrorMask = mask,
                    )

                    PCode.isGrass(o.pcode) -> GeometryBuildSpec.FoliageGrass(
                        speciesId = o.treeSpecies,
                        detailTier = detailTier,
                        mirrorMask = mask,
                        position = o.position,
                        rotation = o.rotation,
                        scale = o.scale,
                        heightmapSnapshot = if (terrainKey != 0L) snapshotHeightmapForFoliage() else null,
                    )

                    else -> null
                }
            } ?: return null
            foliageCache[sharedKey] = up
            return up
        }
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
                val up = uploadFromSharedOrEnqueue(sharedKey, distSq, o.localId, enqueueOnMiss) {
                    if (!sculpts.request(s.assetId)) return@uploadFromSharedOrEnqueue null
                    val image = sculpts.peek(s.assetId) ?: return@uploadFromSharedOrEnqueue null
                    GeometryBuildSpec.Sculpt(
                        image = image,
                        sculptType = s.type,
                        mirrorMask = mask,
                        gridSize = gridSize,
                    )
                } ?: return null
                sculptCache[key] = up
                return up
            }
            val lod = resolveWorldMeshLod(distance, meshRadius(o), lodFactor, lodOverride)
            val key = MeshCacheKey(s.assetId, lod, mask)
            meshCache[key]?.let { return it }
            val sharedKey = SharedGeometryKey.Mesh(s.assetId, lod, mask)
            val up = uploadFromSharedOrEnqueue(sharedKey, distSq, o.localId, enqueueOnMiss) {
                meshes.request(s.assetId, preferredLod = lod, highPriority = distance < AVATAR_SKIN_DISTANCE)
                val decoded = if (auroraSettings.progressiveAvatarStreaming) {
                    meshes.peekNonBlocking(s.assetId, lod) ?: return@uploadFromSharedOrEnqueue null
                } else {
                    meshes.peek(s.assetId, lod) ?: return@uploadFromSharedOrEnqueue null
                }
                GeometryBuildSpec.Mesh(rawFaces = decoded.faces, mirrorMask = mask)
            } ?: return null
            meshCache[key] = up
            return up
        }
        val detailTier = MeshLod.detailFromName(lodOverride) ?: MeshLod.selectDetail(distance, meshRadius(o), lodFactor)
        val detail = MeshLod.primDetailForTier(detailTier)
        val planarKey = PlanarUvProjector.cacheKey(o.textures, o.scale)
        val cacheKey = PrimCacheKey(o.params, mask, detail, planarKey)
        primCache[cacheKey]?.let { return it }
        val sharedKey = SharedGeometryKey.Prim(o.params, mask, detail, planarKey)
        val up = uploadFromSharedOrEnqueue(sharedKey, distSq, o.localId, enqueueOnMiss) {
            GeometryBuildSpec.Prim(
                params = o.params,
                mirrorMask = mask,
                detail = detail,
                scale = o.scale,
                textures = o.textures,
            )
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

    private fun faceApp(o: SimObject, f: GpuFace): FaceAppearance? = when {
        o.isAvatar -> null
        o.isFoliage -> FoliageMeshGenerator.defaultFaceAppearance(o, f.faceIndex)
        else -> o.textures?.face(f.faceIndex)
    }

    private fun avatarFallbackAppearance(faceIndex: Int): FaceAppearance = when (faceIndex) {
        AvatarBodyMesh.FACE_HEAD -> AVATAR_HEAD_FALLBACK
        AvatarBodyMesh.FACE_UPPER -> AVATAR_UPPER_FALLBACK
        AvatarBodyMesh.FACE_LOWER -> AVATAR_LOWER_FALLBACK
        AvatarBodyMesh.FACE_EYES -> AVATAR_EYES_FALLBACK
        else -> AVATAR_HEAD_FALLBACK
    }

    /**
     * Battery Saver / Low-tier override: fall back to unlit `prim_blend` when fragment overdraw
     * budget is constrained (Battery Saver enabled, adaptive governor in `CONSERVE` tier, or
     * constrained [RenderTierPolicy]).
     */
    private fun isLitBlendAllowed(): Boolean = WorldRenderOptimization.isLitBlendAllowed(
        batterySaverActive = effectiveBatterySaver,
        budgetTier = currentBudget.tier,
        tierPolicy = RenderTierPolicy.forTier(deviceTier),
        primLitBlendReady = materials.isPrimLitBlendReady,
    )

    private fun isTwoPassBlendAllowed(litBlendAllowed: Boolean = isLitBlendAllowed()): Boolean = WorldRenderOptimization.isTwoPassBlendAllowed(
        batterySaverActive = effectiveBatterySaver,
        budgetTier = currentBudget.tier,
        tierPolicy = RenderTierPolicy.forTier(deviceTier),
        thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure,
        primBlend2PassReady = materials.isPrimBlend2PassReady,
        primLitBlend2PassReady = materials.isPrimLitBlend2PassReady,
        litBlendAllowed = litBlendAllowed,
    )

    private fun isBlendShaderPath(path: String): Boolean = WorldRenderOptimization.isBlendShaderPath(path)

    private fun materialInstanceForFace(d: Drawn, faceIndex: Int): MaterialInstance? {
        for (p in d.primaryFaceIndices.indices) {
            if (d.primaryFaceIndices[p] == faceIndex) {
                val inst = rm.getInstance(d.entity)
                return if (inst != 0) rm.getMaterialInstanceAt(inst, p) else null
            }
        }
        if (d.blendEntity != 0) {
            for (p in d.blendFaceIndices.indices) {
                if (d.blendFaceIndices[p] == faceIndex) {
                    val inst = rm.getInstance(d.blendEntity)
                    return if (inst != 0) rm.getMaterialInstanceAt(inst, p) else null
                }
            }
        }
        return null
    }

    private fun applyFaceMaterialInPlace(d: Drawn, faceIndex: Int, mi: MaterialInstance) {
        for (p in d.primaryFaceIndices.indices) {
            if (d.primaryFaceIndices[p] == faceIndex) {
                val inst = rm.getInstance(d.entity)
                if (inst != 0) {
                    rm.setMaterialInstanceAt(inst, p, mi)
                    d.invalidateTexAnimUv(faceIndex)
                }
                return
            }
        }
        if (d.blendEntity != 0) {
            for (p in d.blendFaceIndices.indices) {
                if (d.blendFaceIndices[p] == faceIndex) {
                    val inst = rm.getInstance(d.blendEntity)
                    if (inst != 0) {
                        rm.setMaterialInstanceAt(inst, p, mi)
                        d.invalidateTexAnimUv(faceIndex)
                    }
                    return
                }
            }
        }
    }

    private fun buildDrawnRenderableComponent(
        entity: Int,
        d: Drawn,
        faceIndices: IntArray,
        priority: Int,
        waterLayerMaskValues: Int?,
        isMirror: Boolean,
        hud: Boolean,
        castShadows: Boolean,
        addToScene: Boolean,
    ) {
        d.owner.remove(entity)
        if (rm.hasComponent(entity)) {
            rm.destroy(entity)
        }
        val b = RenderableManager.Builder(faceIndices.size)
        if (d.isGpuSkinned && d.boneCount > 0) {
            b.skinning(d.boneCount)
        }
        for ((primIdx, faceIdx) in faceIndices.withIndex()) {
            val f = d.faces[faceIdx]
            val mi = d.faceMaterials[faceIdx] ?: hiddenFaceMaterial()
            b.geometry(primIdx, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
            b.material(primIdx, mi)
        }
        b.boundingBox(d.localBoundingBox)
            .priority(priority)
            .culling(true)
            .castShadows(castShadows)
            .receiveShadows(!hud && shadowsSupported)
        if (!hud && isMirror && waterLayerMaskValues == null) {
            b.layerMask(WaterRenderLayers.MIRROR_LAYER_SELECT, WaterRenderLayers.MIRROR_LAYER_VALUES)
        } else if (waterLayerMaskValues != null) {
            b.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, waterLayerMaskValues)
        }
        b.build(engine, entity)
        if (addToScene) {
            if (d.owner === scene) sceneAddBatch.removeIfPresent(entity)
            d.owner.addEntity(entity)
        }
    }

    /**
     * Synchronize Filament renderables, priorities, and water-reflection caster layer masks from
     * the entity's current per-face shader paths, partitioning mixed-face world objects into an
     * opaque/masked primary entity (`PRIORITY_OPAQUE_WORLD`) and a companion blended entity
     * (`PRIORITY_TRANSPARENT_AND_PARTICLES`). No-op for HUD entities.
     */
    private fun syncDrawnSplitRenderables(d: Drawn, o: SimObject, hud: Boolean) {
        if (hud) return
        val isMirror = o.reflectionProbe?.isMirror == true
        val allFacesPbrBlend = d.appliedPbrAlpha.isNotEmpty() && d.appliedPbrAlpha.all { it == AlphaMode.BLEND.name }
        val primaryCastShadows = WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
            isCompanionBlendEntity = false,
            objectCastShadows = d.appliedCastShadows,
            allFacesPbrBlend = allFacesPbrBlend,
        )
        if (d.appliedCastShadows != primaryCastShadows) {
            d.appliedCastShadows = primaryCastShadows
            setDrawnCastShadows(d, primaryCastShadows)
        }
        val plan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = d.appliedShaderPath,
            isMirror = isMirror,
            hud = false,
        )
        val result = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = d.entity,
            currentBlendEntity = d.blendEntity,
            currentPrimaryFaceIndices = d.primaryFaceIndices,
            currentBlendFaceIndices = d.blendFaceIndices,
            plan = plan,
            hiddenInScene = d.hiddenByCameraInsideAlpha,
            createCompanionEntity = {
                EntityManager.get().create().also { ent ->
                    tm.create(ent)
                }
            },
            destroyCompanionEntity = { ent ->
                if (d.owner === scene) sceneAddBatch.removeIfPresent(ent)
                d.owner.remove(ent)
                engine.destroyEntity(ent)
                EntityManager.get().destroy(ent)
            },
            rebuildRenderable = { entity, faceIndices, priority, waterLayerMaskValues, addToScene ->
                val isCompanionBlend = entity != d.entity
                buildDrawnRenderableComponent(
                    entity = entity,
                    d = d,
                    faceIndices = faceIndices,
                    priority = priority,
                    waterLayerMaskValues = waterLayerMaskValues,
                    isMirror = isMirror,
                    hud = false,
                    castShadows = WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                        isCompanionBlendEntity = isCompanionBlend,
                        objectCastShadows = primaryCastShadows,
                    ),
                    addToScene = addToScene,
                )
            },
            updatePriorityAndLayer = { entity, priority, waterLayerMaskValues ->
                val inst = rm.getInstance(entity)
                if (inst != 0) {
                    rm.setPriority(inst, priority)
                    if (waterLayerMaskValues != null) {
                        rm.setLayerMask(inst, WaterRenderLayers.NON_CASTER_LAYER_SELECT, waterLayerMaskValues)
                    }
                }
            },
            applyCompanionTransform = { ent ->
                tm.setTransform(tm.getInstance(ent), d.tx)
            },
            syncSkinningBones = { ent ->
                if (d.isGpuSkinned && d.boneCount > 0) {
                    val fallbackScaleZ = if (o.isAvatar) {
                        o.scale.z
                    } else {
                        d.ownerAvatarLocalId?.let { session.scene.get(it)?.scale?.z } ?: AvatarRig.REST_HEIGHT
                    }
                    avatarRenderer.uploadBonesToEntity(
                        entity = ent,
                        drawn = d,
                        isSystemAvatar = o.isAvatar,
                        objectLocalId = o.localId,
                        fallbackScaleZ = fallbackScaleZ,
                        rm = rm,
                    )
                }
            },
        )
        d.blendEntity = result.blendEntity
        d.primaryFaceIndices = result.primaryFaceIndices
        d.blendFaceIndices = result.blendFaceIndices
    }

    private fun hiddenFaceMaterial(pbr: ResolvedPbr? = null): MaterialInstance = if (litMaterialSupported) {
        materials.faceLitMasked(INVISIBLE_APPEARANCE, null, pbr, cutoff = 1.0f)
    } else {
        materials.face(
            app = INVISIBLE_APPEARANCE,
            texture = null,
            blend = false,
            light = lighting,
            outputLinear = postProcessingSupported,
            masked = true,
            cutoff = 1.0f,
        )
    }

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
        occlusionTex: GpuTexture? = null,
        fallbackLuminanceBumpTex: GpuTexture? = null,
        priorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
        distanceSq: Float = 0f,
        allowSecondaryMaps: Boolean = true,
    ): Pair<MaterialInstance, String> {
        if (o.isAvatar) {
            val baseApp = if (tex != null) WHITE_APPEARANCE else avatarFallbackAppearance(f.faceIndex)
            val baseNeedsSrgbDecode = tex?.requiresShaderSrgbDecode == true
            if (!litMaterialSupported) {
                val masked = tex != null && tex.hasAlpha
                return materials.face(
                    app = baseApp,
                    texture = tex?.texture,
                    blend = false,
                    light = lighting,
                    outputLinear = postProcessingSupported,
                    masked = masked,
                    cutoff = 0.5f,
                    baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                ) to if (masked) "prim_mask" else "prim"
            }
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
        val legacyMat = legacyMaterial ?: resolveLegacyMaterial(app)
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
        if (hud && isInvisibleTex && resolved?.alphaMode != AlphaMode.OPAQUE) {
            return materials.face(INVISIBLE_APPEARANCE, null, blend = true, lighting, outputLinear = false, hud = true) to "prim_blend"
        }
        val isFoliageCard = FoliageMeshGenerator.isFoliageCardFace(o.pcode, f.faceIndex)
        val effectivePbrAlphaMode = resolved?.alphaMode ?: if (isFoliageCard && legacyMat?.diffuseAlphaMode == null) AlphaMode.MASK else null
        val effectivePbrAlphaCutoff = if (resolved?.alphaMode != null) resolved.alphaCutoff else FoliageMeshGenerator.FOLIAGE_ALPHA_CUTOFF
        val resolvedAlpha = AlphaResolver.resolve(
            hud = hud,
            isInvisibleTexture = isInvisibleTex,
            faceAlpha = effectiveAlpha,
            isBom = isBom,
            textureHasAlpha = tex?.hasAlpha == true,
            textureFullyTransparent = tex?.isFullyTransparent == true,
            pbrAlphaMode = effectivePbrAlphaMode,
            pbrAlphaCutoff = effectivePbrAlphaCutoff,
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
            allowLit = litMaterialSupported,
        )
        // Non-PBR faces convert legacy RenderMaterials into dielectric PBR (metallic = 0),
        // or fall back to FaceAppearance legacy shininess / matte AVATAR_SKIN_PBR / LEGACY_PRIM_PBR
        // — never glTF sDefault (metallic = 1.0).
        val effectivePbr = resolveEffectiveFacePbr(
            pbr = resolved,
            legacyMaterial = legacyMat,
            isBom = isBom,
            isGpuSkinned = f.isGpuSkinned,
            hud = hud,
            shininess = app.shininess,
        )
        val emissiveMask = resolveDiffuseAlphaEmissiveMask(
            pbr = resolved,
            legacyMaterial = legacyMat,
            hud = hud,
        )
        val legacyBumpiness = resolveEffectiveLegacyBumpiness(
            pbr = resolved,
            legacyMaterial = legacyMat,
            bumpiness = app.bumpiness,
            hud = hud,
            allowSecondaryMaps = allowSecondaryMaps,
        )
        val fallbackLegacyBump = if (normalTex == null && legacyBumpiness != 0) {
            if (fallbackLuminanceBumpTex != null && LegacySurfaceMaterial.isLuminanceBump(legacyBumpiness)) {
                FilamentLegacyBumpCache.Entry(
                    texture = fallbackLuminanceBumpTex.texture,
                    isRg8 = fallbackLuminanceBumpTex.pixelFormat == TexturePixelFormat.RG8,
                )
            } else {
                val mediaIdForFace = o.mediaTextureIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
                val isMediaBase = isSyntheticMediaTextureId(effectiveRawTexId, mediaIdForFace)
                legacyBumpCache.getOrCreate(
                    bumpiness = legacyBumpiness,
                    diffuseTextureId = if (isMediaBase) null else effectiveRawTexId,
                    priorityTier = priorityTier,
                    distanceSq = distanceSq,
                )
            }
        } else {
            null
        }
        val effectiveNormalTexture = normalTex?.texture ?: fallbackLegacyBump?.texture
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
        val occlusionKhr = occlusionTex?.let { resolved?.transforms?.get(TextureSlot.OCCLUSION) }
        val emissiveKhr = emissiveTex?.let { resolved?.transforms?.get(TextureSlot.EMISSIVE) }
        val normalMapIsRg8 = (normalTex?.pixelFormat == TexturePixelFormat.RG8) ||
            (normalTex == null && fallbackLegacyBump?.isRg8 == true)
        val baseTextureRequiresShaderSrgbDecode = tex?.requiresShaderSrgbDecode == true
        val emissiveTextureRequiresShaderSrgbDecode = emissiveTex?.requiresShaderSrgbDecode == true
        val doubleSided = resolveFaceDoubleSided(hud, effectivePbr.doubleSided)
        return when (shader) {
            WorldRenderOptimization.FilamentFaceShader.HIDDEN ->
                hiddenFaceMaterial() to "hidden"

            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT ->
                materials.faceLitMasked(
                    app, tex?.texture, effectivePbr, khr,
                    effectiveNormalTexture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    cutoff = resolvedAlpha.alphaCutoff,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                    occlusionTexture = occlusionTex?.texture,
                    occlusionKhr = occlusionKhr,
                ) to "prim_lit_mask"

            WorldRenderOptimization.FilamentFaceShader.OPAQUE_LIT ->
                materials.faceLit(
                    app, tex?.texture, effectivePbr, khr,
                    effectiveNormalTexture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                    occlusionTexture = occlusionTex?.texture,
                    occlusionKhr = occlusionKhr,
                ) to "prim_lit"

            WorldRenderOptimization.FilamentFaceShader.BLEND_LIT -> {
                val allowTwoPassBlend = !hud && isTwoPassBlendAllowed(allowLitBlend)
                materials.faceLitBlend(
                    app, tex?.texture, effectivePbr, khr,
                    effectiveNormalTexture, normalKhr,
                    mrTex?.texture, mrKhr,
                    emissiveTex?.texture, emissiveKhr,
                    emissiveMask = emissiveMask,
                    legacyNormalUv = legacyNormalUv,
                    normalMapIsRg8 = normalMapIsRg8,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                    isolationKey = isolationKey,
                    occlusionTexture = occlusionTex?.texture,
                    occlusionKhr = occlusionKhr,
                    allowTwoPassBlend = allowTwoPassBlend,
                ) to Materials.selectLitBlendMaterialName(
                    doubleSided = effectivePbr.doubleSided,
                    allowTwoPassBlend = allowTwoPassBlend,
                )
            }

            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK ->
                materials.face(
                    app,
                    tex?.texture,
                    blend = false,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud && postProcessingSupported,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                    masked = true,
                    cutoff = resolvedAlpha.alphaCutoff,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTexture = emissiveTex?.texture,
                    emissiveKhr = emissiveKhr,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                ) to "prim_mask"

            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND -> {
                val allowTwoPassBlend = !hud && isTwoPassBlendAllowed(allowLitBlend)
                materials.face(
                    app,
                    tex?.texture,
                    blend = true,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud && postProcessingSupported,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    allowTwoPassBlend = allowTwoPassBlend,
                    emissiveTexture = emissiveTex?.texture,
                    emissiveKhr = emissiveKhr,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
                ) to Materials.selectUnlitMaterialName(
                    blend = true,
                    masked = false,
                    doubleSided = doubleSided,
                    allowTwoPassBlend = allowTwoPassBlend,
                    hud = hud,
                )
            }

            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE ->
                materials.face(
                    app,
                    tex?.texture,
                    blend = false,
                    lighting,
                    doubleSided = doubleSided,
                    isolationKey = isolationKey,
                    outputLinear = !hud && postProcessingSupported,
                    hud = hud,
                    pbr = effectivePbr,
                    khr = khr,
                    baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                    emissiveTexture = emissiveTex?.texture,
                    emissiveKhr = emissiveKhr,
                    emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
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

    internal fun isLegacyMaterialPending(id: UUID): Boolean = legacyMaterialFetcher?.isPending(id) == true

    private fun resolvePbr(o: SimObject, f: GpuFace): ResolvedPbr? = resolvePbr(o, f.faceIndex)

    private fun resolvePbr(o: SimObject, faceIndex: Int): ResolvedPbr? {
        if (!pbrMaterialsEnabled) return null
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        if (id == null && override == null) return null
        if (id != null) materialFetcher.request(id)
        return ResolvedPbr.resolve(id?.let { materialFetcher.peek(it) }, override)
    }

    private fun resolvePbrNoFetch(o: SimObject, faceIndex: Int): ResolvedPbr? {
        if (!pbrMaterialsEnabled) return null
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        if (id == null && override == null) return null
        return ResolvedPbr.resolve(id?.let { materialFetcher.peek(it) }, override)
    }

    private fun resolvePbrAlphaModeNoFetch(o: SimObject, faceIndex: Int): AlphaMode? {
        if (!pbrMaterialsEnabled) return null
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        if (id == null && override == null) return null
        if (override?.alphaMode != null) return override.alphaMode
        if (id != null && materialFetcher.peek(id) == null) return null
        return resolvePbrNoFetch(o, faceIndex)?.alphaMode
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
        val override = session.scene.overridesFor(o.localId)?.get(faceIndex)
        override?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)?.let { return it }
        val id = o.materialIds.getOrNull(faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID } ?: return null
        return materialFetcher.peek(id)?.textures?.get(TextureSlot.BASE_COLOR)
    }

    private class CachedPreparedStaticCandidate(
        val faces: List<GpuFace>,
        val materialInstances: List<MaterialInstance>,
        val shaderPaths: Array<String>,
        val referencedTextures: Set<UUID>,
        val localHalfExtents: Vec3,
        val geomKind: String,
        val assetStr: String?,
        val batchKey: StaticInstanceBatchKey,
    )

    private class PendingStaticInstance(
        val candidate: SceneDrawCandidate,
        val distMeters: Float,
        val sig: Int,
        val meshLod: String?,
        val castShadows: Boolean,
        val faces: List<GpuFace>,
        val materialInstances: List<MaterialInstance>,
        val shaderPaths: Array<String>,
        val referencedTextures: Set<UUID>,
        val hasPreviewMip: Boolean,
        val localHalfExtents: Vec3,
        val geomKind: String,
        val assetStr: String?,
        val batchKey: StaticInstanceBatchKey,
        val reusedFromCache: Boolean = false,
    )

    private fun computeLocalHalfExtents(faces: List<GpuFace>): Vec3 {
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
        return Vec3(
            ((maxX - minX) * 0.5f).coerceAtLeast(0.02f),
            ((maxY - minY) * 0.5f).coerceAtLeast(0.02f),
            ((maxZ - minZ) * 0.5f).coerceAtLeast(0.02f),
        )
    }

    private fun buildStaticCandidateFingerprint(
        o: SimObject,
        localHalfExtents: Vec3,
        distMeters: Float,
        sig: Int,
        meshLod: String?,
        castShadows: Boolean,
        tierPolicy: RenderTierPolicy,
        allowLitBlend: Boolean,
        allowTwoPassBlend: Boolean,
        pbrMaterialVersion: Long,
        legacyMaterialVersion: Long,
    ): StaticCandidateFingerprintPlan = computeStaticCandidateFingerprintPlan(
        scale = o.scale,
        localHalfExtents = localHalfExtents,
        distMeters = distMeters,
        maxTextureDimension = textureFetcherRef.maxDimension,
        sig = sig,
        meshLod = meshLod,
        castShadows = castShadows,
        tierPolicy = tierPolicy,
        budget = currentBudget,
        allowLitBlend = allowLitBlend,
        allowTwoPassBlend = allowTwoPassBlend,
        pbrMaterialVersion = pbrMaterialVersion,
        legacyMaterialVersion = legacyMaterialVersion,
    )

    private fun tryReuseCachedStaticInstanceCandidate(
        candidate: SceneDrawCandidate,
        distMeters: Float,
        sig: Int,
        meshLod: String?,
        castShadows: Boolean,
        tierPolicy: RenderTierPolicy,
        allowLitBlend: Boolean,
        allowTwoPassBlend: Boolean,
        pbrMaterialVersion: Long,
        legacyMaterialVersion: Long,
    ): PendingStaticInstance? {
        val o = candidate.obj
        val existingCached = preparedStaticCandidateCache.peek(o.localId) ?: return null
        val plan = buildStaticCandidateFingerprint(
            o = o,
            localHalfExtents = existingCached.localHalfExtents,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            tierPolicy = tierPolicy,
            allowLitBlend = allowLitBlend,
            allowTwoPassBlend = allowTwoPassBlend,
            pbrMaterialVersion = pbrMaterialVersion,
            legacyMaterialVersion = legacyMaterialVersion,
        )
        val cached = preparedStaticCandidateCache.getIfValid(o.localId, plan.fingerprint) {
            it.faces.isNotEmpty() && it.materialInstances.all { mi -> safeMaterialNativeObject(mi) != 0L }
        } ?: return null
        return PendingStaticInstance(
            candidate = candidate,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            faces = cached.faces,
            materialInstances = cached.materialInstances,
            shaderPaths = cached.shaderPaths,
            referencedTextures = cached.referencedTextures,
            hasPreviewMip = false,
            localHalfExtents = cached.localHalfExtents,
            geomKind = cached.geomKind,
            assetStr = cached.assetStr,
            batchKey = cached.batchKey,
            reusedFromCache = true,
        )
    }

    private fun resolveOrPrepareStaticInstanceCandidate(
        candidate: SceneDrawCandidate,
        distMeters: Float,
        sig: Int,
        meshLod: String?,
        castShadows: Boolean,
        faces: List<GpuFace>,
        geomKind: String,
        assetStr: String?,
        tierPolicy: RenderTierPolicy,
        allowLitBlend: Boolean,
        allowTwoPassBlend: Boolean,
        pbrMaterialVersion: Long,
        legacyMaterialVersion: Long,
    ): PendingStaticInstance? {
        if (faces.isEmpty()) return null
        val o = candidate.obj
        val existingCached = preparedStaticCandidateCache.peek(o.localId)
        val localHalfExtents = if (existingCached != null && existingCached.faces == faces) {
            existingCached.localHalfExtents
        } else {
            computeLocalHalfExtents(faces)
        }
        val plan = buildStaticCandidateFingerprint(
            o = o,
            localHalfExtents = localHalfExtents,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            tierPolicy = tierPolicy,
            allowLitBlend = allowLitBlend,
            allowTwoPassBlend = allowTwoPassBlend,
            pbrMaterialVersion = pbrMaterialVersion,
            legacyMaterialVersion = legacyMaterialVersion,
        )
        val cached = preparedStaticCandidateCache.getIfValid(o.localId, plan.fingerprint) {
            it.faces == faces && it.materialInstances.all { mi -> safeMaterialNativeObject(mi) != 0L }
        }
        if (cached != null) {
            return PendingStaticInstance(
                candidate = candidate,
                distMeters = distMeters,
                sig = sig,
                meshLod = meshLod,
                castShadows = castShadows,
                faces = cached.faces,
                materialInstances = cached.materialInstances,
                shaderPaths = cached.shaderPaths,
                referencedTextures = cached.referencedTextures,
                hasPreviewMip = false,
                localHalfExtents = cached.localHalfExtents,
                geomKind = cached.geomKind,
                assetStr = cached.assetStr,
                batchKey = cached.batchKey,
                reusedFromCache = true,
            )
        }
        return prepareStaticInstanceCandidate(
            candidate = candidate,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            faces = faces,
            geomKind = geomKind,
            assetStr = assetStr,
            localHalfExtents = localHalfExtents,
            targetDim = plan.targetDim,
            fingerprint = plan.fingerprint,
        )
    }

    private fun resolveStaticGeometryKey(o: SimObject, meshLod: String?): SharedGeometryKey? {
        val mask = Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
        if (PCode.isFoliage(o.pcode)) {
            val detailTier = MeshLod.detailFromName(meshLod) ?: 3
            val species = FoliageMeshGenerator.normalizedSpeciesId(o.pcode, o.treeSpecies)
            val terrainKey = FoliageMeshGenerator.terrainConformanceKey(o, session.heightmap)
            return SharedGeometryKey.Foliage(o.pcode, species, detailTier, mask, terrainKey)
        }
        val s = o.sculpt
        return if (s != null) {
            if (s.kind == SculptKind.MESH) {
                val lod = meshLod ?: return null
                SharedGeometryKey.Mesh(s.assetId, lod, mask)
            } else {
                SharedGeometryKey.Sculpt(s.assetId, s.type, mask, MeshLod.sculptGridForLodName(meshLod))
            }
        } else {
            SharedGeometryKey.Prim(
                o.params,
                mask,
                MeshLod.primDetailForLodName(meshLod),
                PlanarUvProjector.cacheKey(o.textures, o.scale),
            )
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
        localHalfExtents: Vec3,
        targetDim: Int,
        fingerprint: StaticCandidateInputFingerprint,
    ): PendingStaticInstance? {
        if (faces.isEmpty()) return null
        val o = candidate.obj
        val geometryKey = resolveStaticGeometryKey(o, meshLod) ?: return null
        val allowSecondaryMaps = fingerprint.allowSecondaryMaps
        val secondaryTargetMaxDimension = fingerprint.secondaryTargetMaxDimension
        val allowLitBlend = fingerprint.allowLitBlend
        val prioTier = if (distMeters <= 36f) PriorityTextureLoadQueue.TIER_WORLD_NEAR else PriorityTextureLoadQueue.TIER_WORLD_DISTANT
        val materialInstances = ArrayList<MaterialInstance>(faces.size)
        val shaderPaths = Array(faces.size) { "uninitialized" }
        val referencedTextures = HashSet<UUID>()
        var hasPreviewMip = false
        var hasUnresolvedPbrMaterial = false
        var hasUnresolvedLegacyMaterial = false
        var matSig = faces.size
        for ((i, f) in faces.withIndex()) {
            val app = faceApp(o, f)
            val pbrId = o.materialIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
            val pbr = resolvePbr(o, f)
            if (pbrId != null && !isMaterialResolved(pbrId)) {
                hasUnresolvedPbrMaterial = true
            }
            val legacyId = app?.materialId?.takeUnless { it == FaceAppearance.NULL_ID }
            val legacyMat = resolveLegacyMaterial(app)
            if (legacyId != null && legacyMaterialFetcher != null && legacyMat == null) {
                hasUnresolvedLegacyMaterial = true
            }
            val faceTexId = if (app?.hasTexture == true) app.textureId else null
            val rawEffectiveId = effectiveBaseColorTexture(pbr, faceTexId, null)
            val resolvedBase = AvatarAppearanceResolver.resolveFaceTexture(rawEffectiveId, hasOwnerAvatar = false)
            val rawFaceAlpha = app?.color?.getOrElse(3) { 1f } ?: 1f
            val faceAlpha = if (pbr != null) {
                (rawFaceAlpha * pbr.baseColor.getOrElse(3) { 1f }).coerceIn(0f, 1f)
            } else {
                rawFaceAlpha
            }
            val staticHidden = WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = resolvedBase.isInvisible,
                alpha = faceAlpha,
                isBom = resolvedBase.isBom,
                pbrAlphaMode = pbr?.alphaMode,
                textureFullyTransparent = false,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
            )
            val mi: MaterialInstance
            val shaderLabel: String
            if (staticHidden) {
                mi = hiddenFaceMaterial()
                shaderLabel = "hidden"
            } else {
                val effectiveId = resolvedBase.textureId
                val normalId = if (allowSecondaryMaps) {
                    AvatarAppearanceResolver.resolveSecondaryTexture(
                        resolveEffectiveNormalTextureId(pbr, legacyMat, null),
                        hasOwnerAvatar = false,
                    )
                } else {
                    null
                }
                val mrId = if (allowSecondaryMaps) {
                    AvatarAppearanceResolver.resolveSecondaryTexture(
                        resolveEffectiveMrOrSpecTextureId(pbr, legacyMat, null, hud = false),
                        hasOwnerAvatar = false,
                    )
                } else {
                    null
                }
                val occlusionId = if (allowSecondaryMaps) {
                    AvatarAppearanceResolver.resolveSecondaryTexture(
                        effectiveSlotTexture(pbr, TextureSlot.OCCLUSION, null),
                        hasOwnerAvatar = false,
                    )
                } else {
                    null
                }
                val emissiveId = if (allowSecondaryMaps) {
                    AvatarAppearanceResolver.resolveSecondaryTexture(
                        effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, null),
                        hasOwnerAvatar = false,
                    )
                } else {
                    null
                }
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
                var tex: GpuTexture? = null
                if (effectiveId != null) {
                    referencedTextures += effectiveId
                    tex = fetchResolvedBaseFaceTexture(
                        effectiveId = effectiveId,
                        isBaseMedia = false,
                        colorSpace = initialBaseColorSpace,
                        prioritize = false,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = targetDim,
                    )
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
                        tex = fetchResolvedBaseFaceTexture(
                            effectiveId = effectiveId,
                            isBaseMedia = false,
                            colorSpace = resolvedBaseColorSpace,
                            prioritize = false,
                            prioTier = prioTier,
                            distMeters = distMeters,
                            targetDim = targetDim,
                        )
                    }
                }
                if (normalId != null) {
                    referencedTextures += normalId
                    val _ = fetchLinearSecondaryTexture(
                        id = normalId,
                        prioritize = false,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = secondaryTargetMaxDimension,
                        usage = TextureUsage.TANGENT_NORMAL,
                    )
                }
                if (mrId != null) {
                    referencedTextures += mrId
                    val _ = fetchLinearSecondaryTexture(
                        id = mrId,
                        prioritize = false,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = secondaryTargetMaxDimension,
                    )
                }
                if (occlusionId != null && occlusionId != mrId) {
                    referencedTextures += occlusionId
                    val _ = fetchLinearSecondaryTexture(
                        id = occlusionId,
                        prioritize = false,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = secondaryTargetMaxDimension,
                    )
                }
                if (emissiveId != null) {
                    referencedTextures += emissiveId
                    val _ = fetchEmissiveSecondaryTexture(
                        emissiveId = emissiveId,
                        mediaId = null,
                        prioritize = false,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = secondaryTargetMaxDimension,
                    )
                }
                val liveTex = if (effectiveId != null) gpuTextures.peekResident(effectiveId, baseColorSpace) else null
                val liveNormalTex = if (normalId != null) gpuTextures.peekResident(normalId, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = false) else null
                val liveMrTex = if (mrId != null) gpuTextures.peekResident(mrId, TextureColorSpace.LINEAR, allowCompactRgb565 = false) else null
                val liveOcclusionTex = if (occlusionId != null) gpuTextures.peekResident(occlusionId, TextureColorSpace.LINEAR, allowCompactRgb565 = false) else null
                val liveEmissiveTex = if (emissiveId != null) gpuTextures.peekResident(emissiveId, TextureColorSpace.SRGB) else null
                if (liveTex?.isPreviewMip == true || liveNormalTex?.isPreviewMip == true ||
                    liveMrTex?.isPreviewMip == true || liveOcclusionTex?.isPreviewMip == true ||
                    liveEmissiveTex?.isPreviewMip == true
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
                    occlusionTex = liveOcclusionTex,
                    allowSecondaryMaps = allowSecondaryMaps,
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
        // Route any candidate with an alpha-blended face to the per-object buildDrawn path so
        // Filament sorts individual transparent instances back-to-front and Issue #51 hiding stays exact.
        val hasBlendFace = !StaticInstancingPolicy.areShaderPathsEligibleForStaticInstancing(shaderPaths)
        if (hasBlendFace) {
            preparedStaticCandidateCache.remove(o.localId)
            return null
        }
        val splitPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = shaderPaths,
            isMirror = false,
            hud = false,
        )
        val batchKey = StaticInstanceBatchKey(
            geometryKey = geometryKey,
            materialSignature = matSig,
            castShadows = castShadows,
            renderPriority = splitPlan.primaryPriority,
            nonCasterLayer = splitPlan.primaryWaterLayerMaskValues == WaterRenderLayers.NON_CASTER_LAYER_VALUES,
            hasMixedBlendCompanion = splitPlan.isMixed,
        )
        preparedStaticCandidateCache.put(
            localId = o.localId,
            value = CachedPreparedStaticCandidate(
                faces = faces,
                materialInstances = materialInstances,
                shaderPaths = shaderPaths,
                referencedTextures = referencedTextures,
                localHalfExtents = localHalfExtents,
                geomKind = geomKind,
                assetStr = assetStr,
                batchKey = batchKey,
            ),
            fingerprint = fingerprint,
            referencedTextures = referencedTextures,
            hasPreviewMip = hasPreviewMip,
            hasUnresolvedPbrMaterial = hasUnresolvedPbrMaterial,
            hasUnresolvedLegacyMaterial = hasUnresolvedLegacyMaterial,
        )
        return PendingStaticInstance(
            candidate = candidate,
            distMeters = distMeters,
            sig = sig,
            meshLod = meshLod,
            castShadows = castShadows,
            faces = faces,
            materialInstances = materialInstances,
            shaderPaths = shaderPaths,
            referencedTextures = referencedTextures,
            hasPreviewMip = hasPreviewMip,
            localHalfExtents = localHalfExtents,
            geomKind = geomKind,
            assetStr = assetStr,
            batchKey = batchKey,
            reusedFromCache = false,
        )
    }

    private data class BatchSlotKey(
        val key: StaticInstanceBatchKey,
        val chunkIndex: Int,
    )

    private class StaticInstanceBatch(
        val entity: Int,
        val instanceBuffer: InstanceBuffer,
        val blendEntity: Int = 0,
        val blendInstanceBuffer: InstanceBuffer? = null,
        val faces: List<GpuFace>,
        val materialInstances: List<MaterialInstance>,
        val memberIds: LongArray,
        override val transforms: FloatArray,
        val memberTransformInputs: FloatArray,
        override val memberBoundRadii: FloatArray,
        val meshLod: String?,
        val referencedTextures: Set<UUID>,
        var hasPreviewMip: Boolean,
        override val localHalfExtents: Vec3,
        override var transformsDirty: Boolean = false,
        override var boundsDirty: Boolean = false,
    ) : StaticInstanceDirtyBatch {
        override val memberCount: Int
            get() = memberIds.size
    }

    private inner class StaticInstancePool {
        private val batches = HashMap<BatchSlotKey, StaticInstanceBatch>()
        private val memberToBatch = HashMap<Long, StaticInstanceBatch>()
        private val memberToIndex = HashMap<Long, Int>()
        private val memberMeshLod = HashMap<Long, String>()
        private val activeKeys = HashSet<BatchSlotKey>()
        private val chunkCounters = HashMap<StaticInstanceBatchKey, Int>()
        private var scratchTransforms = FloatArray(StaticInstancingPolicy.MAX_INSTANCES_PER_BATCH * 16)
        private val dirtyBatchCoordinator = StaticInstanceDirtyBatchCoordinator<StaticInstanceBatch>()
        private val scratchUnionBox = Box()

        private fun updateScratchUnionBox(bounds: FloatArray): Box {
            scratchUnionBox.setCenter(bounds[0], bounds[1], bounds[2])
            scratchUnionBox.setHalfExtent(bounds[3], bounds[4], bounds[5])
            return scratchUnionBox
        }

        var totalInstanceCount: Int = 0
            private set

        var totalDrawCalls: Int = 0
            private set

        var totalTriangleCount: Int = 0
            private set

        var hasPreviewMips: Boolean = false
            private set

        fun meshLodFor(localId: Long): String? = memberMeshLod[localId]

        fun hasMember(localId: Long): Boolean = localId in memberToBatch

        fun syncBatches(
            groups: List<Pair<StaticInstanceBatchKey, List<PendingStaticInstance>>>,
            maxBatchCreations: Int = Int.MAX_VALUE,
            deferredMemberIds: MutableSet<Long>? = null,
            onRetainDeferredMember: ((Long) -> Unit)? = null,
        ): StaticInstanceBatchSyncResult {
            activeKeys.clear()
            chunkCounters.clear()
            memberToBatch.clear()
            memberToIndex.clear()
            memberMeshLod.clear()
            var instanceCount = 0
            var anyPreview = false
            var createdOrRebuilt = 0
            var deferred = false
            val budgetLimit = maxBatchCreations.coerceAtLeast(0)

            for ((key, items) in groups) {
                val count = items.size
                if (count < StaticInstancingPolicy.MIN_INSTANCES_PER_BATCH) continue
                val chunkIdx = chunkCounters[key] ?: 0
                chunkCounters[key] = chunkIdx + 1
                val slotKey = BatchSlotKey(key, chunkIdx)

                val first = items[0]
                val localHalf = first.localHalfExtents
                val existing = batches[slotKey]
                val reusableBatch = existing?.takeIf {
                    StaticInstancingPolicy.canReuseBatch(
                        existingMemberIds = it.memberIds,
                        existingFaces = it.faces,
                        existingMaterials = it.materialInstances,
                        candidateItems = items,
                        candidateFaces = first.faces,
                        candidateMaterials = first.materialInstances,
                        localIdOf = { item -> item.candidate.obj.localId },
                    )
                }
                val decision = StaticInstancingPolicy.resolveStaticBatchSyncDecision(
                    canReuseExisting = reusableBatch != null,
                    createdOrRebuilt = createdOrRebuilt,
                    maxBatchCreations = budgetLimit,
                )
                if (decision == StaticBatchSyncDecision.DEFER_OVER_BUDGET) {
                    deferred = true
                    for (idx in 0 until count) {
                        val id = items[idx].candidate.obj.localId
                        deferredMemberIds?.let { it += id }
                        onRetainDeferredMember?.invoke(id)
                    }
                    if (existing != null && existing.memberIds.none { it in memberToBatch }) {
                        activeKeys += slotKey
                        for (idx in existing.memberIds.indices) {
                            val id = existing.memberIds[idx]
                            memberToBatch[id] = existing
                            memberToIndex[id] = idx
                            existing.meshLod?.let { memberMeshLod[id] = it }
                        }
                        instanceCount += existing.memberIds.size
                        if (existing.hasPreviewMip) anyPreview = true
                    }
                    continue
                }
                activeKeys += slotKey
                var reusedHasPreview = false
                var reusedNeedsTransformRecompute = false
                if (reusableBatch != null) {
                    var anyMemberTransformChanged = false
                    for (idx in 0 until count) {
                        val item = items[idx]
                        if (item.hasPreviewMip) reusedHasPreview = true
                        if (!anyMemberTransformChanged) {
                            val c = item.candidate
                            val o = c.obj
                            if (!StaticInstancingPolicy.memberTransformInputMatches(
                                    stored = reusableBatch.memberTransformInputs,
                                    index = idx,
                                    px = c.pos.x,
                                    py = c.pos.y,
                                    pz = c.pos.z,
                                    rx = c.rot.x,
                                    ry = c.rot.y,
                                    rz = c.rot.z,
                                    rw = c.rot.w,
                                    sx = abs(o.scale.x),
                                    sy = abs(o.scale.y),
                                    sz = abs(o.scale.z),
                                )
                            ) {
                                anyMemberTransformChanged = true
                            }
                        }
                    }
                    reusedNeedsTransformRecompute = StaticInstancingPolicy.shouldRecomputeReusedBatchTransforms(
                        anyMemberTransformChanged = anyMemberTransformChanged,
                        boundsDirty = reusableBatch.boundsDirty || reusableBatch.transformsDirty,
                    )
                }
                val batch = if (reusableBatch != null && !reusedNeedsTransformRecompute) {
                    reusableBatch.hasPreviewMip = reusedHasPreview
                    if (reusedHasPreview) anyPreview = true
                    reusableBatch
                } else if (reusableBatch != null) {
                    val existing = reusableBatch
                    val neededFloats = count * 16
                    if (scratchTransforms.size < neededFloats) {
                        scratchTransforms = FloatArray(neededFloats)
                    }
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
                        StaticInstancingPolicy.writeTransformInputs(
                            out = existing.memberTransformInputs,
                            index = idx,
                            px = c.pos.x,
                            py = c.pos.y,
                            pz = c.pos.z,
                            rx = c.rot.x,
                            ry = c.rot.y,
                            rz = c.rot.z,
                            rw = c.rot.w,
                            sx = sx,
                            sy = sy,
                            sz = sz,
                        )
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
                        scratchTx.copyInto(scratchTransforms, destinationOffset = base, startIndex = 0, endIndex = 16)
                        existing.memberBoundRadii[idx] = newR
                    }
                    val transformsChanged = StaticInstancingPolicy.transformsDiffer(existing.transforms, scratchTransforms, neededFloats)
                    if (transformsChanged || existing.transformsDirty) {
                        scratchTransforms.copyInto(existing.transforms, destinationOffset = 0, startIndex = 0, endIndex = neededFloats)
                        existing.instanceBuffer.setLocalTransforms(existing.transforms, 0, count)
                        existing.blendInstanceBuffer?.setLocalTransforms(existing.transforms, 0, count)
                        existing.transformsDirty = false
                        existing.boundsDirty = true
                        if (batchIntersectsProjector) {
                            projectorShadowSceneMotionDirty = true
                        }
                    }
                    if (transformsChanged || existing.boundsDirty) {
                        val bounds = StaticInstancingPolicy.computeUnionBounds(
                            existing.transforms,
                            existing.memberBoundRadii,
                            count,
                            dirtyBatchCoordinator.scratchUnionBounds,
                        )
                        val unionBox = updateScratchUnionBox(bounds)
                        WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(existing.entity, existing.blendEntity) { ent ->
                            val ri = rm.getInstance(ent)
                            if (ri != 0) rm.setAxisAlignedBoundingBox(ri, unionBox)
                        }
                        existing.boundsDirty = false
                    }
                    existing.hasPreviewMip = reusedHasPreview
                    if (reusedHasPreview) anyPreview = true
                    existing
                } else {
                    if (existing != null) destroyBatch(existing)
                    val memberIds = LongArray(count)
                    val transforms = FloatArray(count * 16)
                    val memberTransformInputs = FloatArray(count * StaticInstancingPolicy.TRANSFORM_INPUT_STRIDE)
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
                        scratchTx.copyInto(transforms, destinationOffset = idx * 16, startIndex = 0, endIndex = 16)
                        StaticInstancingPolicy.writeTransformInputs(
                            out = memberTransformInputs,
                            index = idx,
                            px = c.pos.x,
                            py = c.pos.y,
                            pz = c.pos.z,
                            rx = c.rot.x,
                            ry = c.rot.y,
                            rz = c.rot.z,
                            rw = c.rot.w,
                            sx = sx,
                            sy = sy,
                            sz = sz,
                        )
                        memberBoundRadii[idx] = StaticInstancingPolicy.computeBoundRadius(sx, sy, sz, localHalf)
                        if (item.hasPreviewMip) batchHasPreview = true
                        batchTextures.addAll(item.referencedTextures)
                    }
                    val bounds = StaticInstancingPolicy.computeUnionBounds(
                        transforms,
                        memberBoundRadii,
                        count,
                        dirtyBatchCoordinator.scratchUnionBounds,
                    )
                    val unionBox = updateScratchUnionBox(bounds)
                    if (batchHasPreview) anyPreview = true
                    createdOrRebuilt++
                    buildBatch(
                        key = key,
                        faces = first.faces,
                        materialInstances = first.materialInstances,
                        shaderPaths = first.shaderPaths,
                        memberIds = memberIds,
                        transforms = transforms,
                        memberTransformInputs = memberTransformInputs,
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
                    val batch = e.value
                    if (StaticInstancingPolicy.shouldRetainInactiveBatchForDeferredMembers(
                            batchMemberIds = batch.memberIds,
                            deferredMemberIds = deferredMemberIds,
                            activeMemberIds = memberToBatch.keys,
                        )
                    ) {
                        activeKeys += e.key
                        for (idx in batch.memberIds.indices) {
                            val id = batch.memberIds[idx]
                            memberToBatch[id] = batch
                            memberToIndex[id] = idx
                            batch.meshLod?.let { memberMeshLod[id] = it }
                        }
                        instanceCount += batch.memberIds.size
                        if (batch.hasPreviewMip) anyPreview = true
                    } else {
                        destroyBatch(batch)
                        it.remove()
                    }
                }
            }
            dirtyBatchCoordinator.clearDirtyBatches()
            totalInstanceCount = instanceCount
            var batchCalls = 0
            var batchTris = 0
            for (batch in batches.values) {
                val perInstanceTris = batch.faces.sumOf { it.indexCount / 3 }
                batchCalls += batch.faces.size
                batchTris += perInstanceTris * batch.memberIds.size
            }
            totalDrawCalls = batchCalls
            totalTriangleCount = batchTris
            hasPreviewMips = anyPreview
            return StaticInstanceBatchSyncResult(
                createdOrRebuilt = createdOrRebuilt,
                deferred = deferred,
            )
        }

        fun updateMemberTransform(localId: Long, o: SimObject, pos: Vec3, rot: Quat): Boolean {
            val batch = memberToBatch[localId] ?: return false
            val idx = memberToIndex[localId] ?: return false
            val sx = abs(o.scale.x)
            val sy = abs(o.scale.y)
            val sz = abs(o.scale.z)
            if (StaticInstancingPolicy.memberTransformInputMatches(
                    stored = batch.memberTransformInputs,
                    index = idx,
                    px = pos.x,
                    py = pos.y,
                    pz = pos.z,
                    rx = rot.x,
                    ry = rot.y,
                    rz = rot.z,
                    rw = rot.w,
                    sx = sx,
                    sy = sy,
                    sz = sz,
                )
            ) {
                return false
            }
            StaticInstancingPolicy.writeTransformInputs(
                out = batch.memberTransformInputs,
                index = idx,
                px = pos.x,
                py = pos.y,
                pz = pos.z,
                rx = rot.x,
                ry = rot.y,
                rz = rot.z,
                rw = rot.w,
                sx = sx,
                sy = sy,
                sz = sz,
            )
            val base = idx * 16
            val prevX = batch.transforms[base + 12]
            val prevY = batch.transforms[base + 13]
            val prevZ = batch.transforms[base + 14]
            val prevR = batch.memberBoundRadii[idx]
            if (!dirtyBatchCoordinator.stageMemberTransform(
                    batch = batch,
                    memberIndex = idx,
                    posX = pos.x,
                    posY = pos.y,
                    posZ = pos.z,
                    rotX = rot.x,
                    rotY = rot.y,
                    rotZ = rot.z,
                    rotW = rot.w,
                    scaleX = sx,
                    scaleY = sy,
                    scaleZ = sz,
                )
            ) {
                return false
            }
            val newR = batch.memberBoundRadii[idx]
            val projFrustum = activeProjectorFrustum
            if (projFrustum != null &&
                (
                    projFrustum.intersectsSphere(prevX, prevY, prevZ, prevR) ||
                        projFrustum.intersectsSphere(pos.x, pos.y, pos.z, newR)
                    )
            ) {
                projectorShadowSceneMotionDirty = true
            }
            return true
        }

        fun flushDirtyBatches() {
            val _ = dirtyBatchCoordinator.flushDirtyBatches(
                onUploadTransforms = { batch ->
                    batch.instanceBuffer.setLocalTransforms(batch.transforms, 0, batch.memberIds.size)
                    batch.blendInstanceBuffer?.setLocalTransforms(batch.transforms, 0, batch.memberIds.size)
                },
                onUpdateBounds = { batch, bounds ->
                    val unionBox = updateScratchUnionBox(bounds)
                    WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(batch.entity, batch.blendEntity) { ent ->
                        val ri = rm.getInstance(ent)
                        if (ri != 0) rm.setAxisAlignedBoundingBox(ri, unionBox)
                    }
                },
            )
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
                WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(batch.entity, batch.blendEntity) { ent ->
                    val ri = renderableManager.getInstance(ent)
                    if (ri == 0) return@forEachEntity
                    val primCount = renderableManager.getPrimitiveCount(ri)
                    for (i in 0 until primCount) {
                        val handle = safeMaterialNativeObject(renderableManager.getMaterialInstanceAt(ri, i))
                        if (handle != 0L) out.add(handle)
                    }
                }
            }
        }

        fun destroyAll() {
            dirtyBatchCoordinator.clearDirtyBatches()
            for (batch in batches.values) {
                destroyBatch(batch)
            }
            batches.clear()
            memberToBatch.clear()
            memberToIndex.clear()
            memberMeshLod.clear()
            totalInstanceCount = 0
            totalDrawCalls = 0
            totalTriangleCount = 0
            hasPreviewMips = false
            preparedStaticCandidateCache.clear()
        }

        private fun buildBatch(
            key: StaticInstanceBatchKey,
            faces: List<GpuFace>,
            materialInstances: List<MaterialInstance>,
            shaderPaths: Array<String>,
            memberIds: LongArray,
            transforms: FloatArray,
            memberTransformInputs: FloatArray,
            memberBoundRadii: FloatArray,
            unionBox: Box,
            meshLod: String?,
            referencedTextures: Set<UUID>,
            hasPreviewMip: Boolean,
            localHalfExtents: Vec3,
        ): StaticInstanceBatch {
            val count = memberIds.size
            val splitPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
                shaderPaths = shaderPaths,
                isMirror = false,
                hud = false,
            )
            val instanceBuffer = InstanceBuffer.Builder(count)
                .localTransforms(transforms)
                .build(engine)
            val entity = EntityManager.get().create()
            tm.create(entity)
            val b = RenderableManager.Builder(splitPlan.primaryFaceIndices.size)
            for ((primIdx, faceIdx) in splitPlan.primaryFaceIndices.withIndex()) {
                val f = faces[faceIdx]
                b.geometry(primIdx, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
                b.material(primIdx, materialInstances[faceIdx])
            }
            b.instances(count, instanceBuffer)
                .boundingBox(unionBox)
                .priority(splitPlan.primaryPriority)
                .culling(true)
                .castShadows(key.castShadows)
                .receiveShadows(shadowsSupported)
            splitPlan.primaryWaterLayerMaskValues?.let { layerValues ->
                b.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, layerValues)
            }
            b.build(engine, entity)
            scene.addEntity(entity)

            var blendEntity = 0
            var blendInstanceBuffer: InstanceBuffer? = null
            if (splitPlan.isMixed) {
                val bBuf = InstanceBuffer.Builder(count)
                    .localTransforms(transforms)
                    .build(engine)
                val bEnt = EntityManager.get().create()
                tm.create(bEnt)
                val bb = RenderableManager.Builder(splitPlan.blendFaceIndices.size)
                for ((primIdx, faceIdx) in splitPlan.blendFaceIndices.withIndex()) {
                    val f = faces[faceIdx]
                    bb.geometry(primIdx, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
                    bb.material(primIdx, materialInstances[faceIdx])
                }
                bb.instances(count, bBuf)
                    .boundingBox(unionBox)
                    .priority(splitPlan.blendPriority ?: FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                    .culling(true)
                    .castShadows(false)
                    .receiveShadows(shadowsSupported)
                splitPlan.blendWaterLayerMaskValues?.let { layerValues ->
                    bb.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, layerValues)
                }
                bb.build(engine, bEnt)
                scene.addEntity(bEnt)
                blendEntity = bEnt
                blendInstanceBuffer = bBuf
            }
            return StaticInstanceBatch(
                entity = entity,
                instanceBuffer = instanceBuffer,
                blendEntity = blendEntity,
                blendInstanceBuffer = blendInstanceBuffer,
                faces = faces,
                materialInstances = materialInstances,
                memberIds = memberIds,
                transforms = transforms,
                memberTransformInputs = memberTransformInputs,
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
            WorldRenderOptimization.SplitRenderableLifecycle.destroyEntities(batch.entity, batch.blendEntity) { ent ->
                scene.remove(ent)
                engine.destroyEntity(ent)
                EntityManager.get().destroy(ent)
            }
            batch.blendInstanceBuffer?.let { engine.destroyInstanceBuffer(it) }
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
        jointBounds: MeshSkinner.JointBounds? = null,
        initialPosedBounds: FloatArray? = null,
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
        pendingSceneAdditions: EntityBatchBuffer? = null,
    ): Drawn? {
        if (faces.isEmpty()) return null
        val entity = EntityManager.get().create()
        tm.create(entity) // object transforms are set per frame
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        val apps = ArrayList<FaceAppearance?>(faces.size)
        val initialMaterials = arrayOfNulls<MaterialInstance>(faces.size)
        val initialShaderPaths = Array(faces.size) { "uninitialized" }
        val initialPbrAlpha = arrayOfNulls<String>(faces.size)
        val initialInvisibleTex = BooleanArray(faces.size)
        val initialFaceAlpha = FloatArray(faces.size) { 1f }
        for ((i, f) in faces.withIndex()) {
            val app = faceApp(o, f)
            apps += app
            val pbr = if (o.isAvatar) null else resolvePbr(o, f)
            val (mi, shaderLabel) = instanceForWithLabel(o, f, null, pbr, hud = hud, allowSecondaryMaps = false)
            initialMaterials[i] = mi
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
        val (rawLocalHalfExtents, localBoundingBox) = resolveInitialDrawnBounds(
            minX = minX,
            minY = minY,
            minZ = minZ,
            maxX = maxX,
            maxY = maxY,
            maxZ = maxZ,
            isGpuSkinnedRigged = isGpuSkinned && (isRiggedAttachment || isAnimesh || o.isAvatar),
            initialPosedBounds = initialPosedBounds,
        )
        val cullingLocalHalfExtents = cullingLocalHalfExtentsFromBox(rawLocalHalfExtents, localBoundingBox)
        // Spot/sun shadows: HUD prims never cast/receive; distant/tiny/alpha prims skip shadow casting.
        val effectiveCastShadows = !hud && castShadows && shadowsSupported
        val isMirror = !hud && o.reflectionProbe?.isMirror == true
        val splitPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = initialShaderPaths,
            isMirror = isMirror,
            hud = hud,
        )
        val b = RenderableManager.Builder(splitPlan.primaryFaceIndices.size)
        if (isGpuSkinned && boneCount > 0) {
            b.skinning(boneCount)
        }
        for ((primIdx, faceIdx) in splitPlan.primaryFaceIndices.withIndex()) {
            val f = faces[faceIdx]
            b.geometry(primIdx, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
            b.material(primIdx, initialMaterials[faceIdx]!!)
        }
        b.boundingBox(localBoundingBox)
            .priority(splitPlan.primaryPriority)
            .culling(true)
            .castShadows(effectiveCastShadows)
            .receiveShadows(!hud && shadowsSupported)
        if (isMirror) {
            b.layerMask(WaterRenderLayers.MIRROR_LAYER_SELECT, WaterRenderLayers.MIRROR_LAYER_VALUES)
        } else {
            splitPlan.primaryWaterLayerMaskValues?.let { layerValues ->
                b.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, layerValues)
            }
        }
        b.build(engine, entity)
        if (pendingSceneAdditions != null) {
            pendingSceneAdditions.add(entity)
        } else {
            target.addEntity(entity)
        }

        var blendEntity = 0
        if (splitPlan.isMixed) {
            blendEntity = EntityManager.get().create()
            tm.create(blendEntity)
            val bb = RenderableManager.Builder(splitPlan.blendFaceIndices.size)
            if (isGpuSkinned && boneCount > 0) {
                bb.skinning(boneCount)
            }
            for ((primIdx, faceIdx) in splitPlan.blendFaceIndices.withIndex()) {
                val f = faces[faceIdx]
                bb.geometry(primIdx, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
                bb.material(primIdx, initialMaterials[faceIdx]!!)
            }
            bb.boundingBox(localBoundingBox)
                .priority(splitPlan.blendPriority ?: FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
                .culling(true)
                .castShadows(false)
                .receiveShadows(!hud && shadowsSupported)
            splitPlan.blendWaterLayerMaskValues?.let { layerValues ->
                bb.layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, layerValues)
            }
            bb.build(engine, blendEntity)
            if (pendingSceneAdditions != null) {
                pendingSceneAdditions.add(blendEntity)
            } else {
                target.addEntity(blendEntity)
            }
        }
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
            jointBounds = jointBounds,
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
            cullingLocalHalfExtents = cullingLocalHalfExtents,
            isolatedMaterialKey = if (o.textureAnim?.isEnabled == true) o.localId else 0L,
            mirrorLocalId = if (isMirror) o.localId else 0L,
        ).also { d ->
            d.blendEntity = blendEntity
            d.primaryFaceIndices = splitPlan.primaryFaceIndices
            d.blendFaceIndices = splitPlan.blendFaceIndices
            d.localBoundingBox = localBoundingBox
            val initialLitBlendAllowed = isLitBlendAllowed()
            val initialTwoPassBlendAllowed = !hud && isTwoPassBlendAllowed(initialLitBlendAllowed)
            for (i in faces.indices) {
                d.faceMaterials[i] = initialMaterials[i]
                d.appliedShaderPath[i] = initialShaderPaths[i]
                d.appliedPbrAlpha[i] = initialPbrAlpha[i]
                d.appliedInvisibleTex[i] = initialInvisibleTex[i]
                d.appliedFaceAlpha[i] = initialFaceAlpha[i]
                d.appliedLitBlendAllowed[i] = initialLitBlendAllowed
                d.appliedTwoPassBlendAllowed[i] = initialTwoPassBlendAllowed
                d.appliedAllowSecondaryMaps[i] = false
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
            val waterSplitDirty = BooleanArray(1)
            for (i in d.faces.indices) {
                if (!d.appliedHidden[i]) {
                    val hiddenMi = hiddenFaceMaterial()
                    applyRefreshedFaceMaterial(d, i, hiddenMi, "hidden_water_prim", hud, waterSplitDirty)
                    touchIfUnbound(d.applied[i], null)
                    d.applied[i] = null
                    d.appliedHidden[i] = true
                    d.appliedIsBom[i] = false
                    touchIfUnbound(d.appliedNormal[i], null)
                    d.appliedNormal[i] = null
                    d.appliedLuminanceBump[i] = null
                    d.appliedLuminanceBumpUsage[i] = null
                    touchIfUnbound(d.appliedMr[i], null)
                    d.appliedMr[i] = null
                    touchIfUnbound(d.appliedOcclusion[i], null)
                    d.appliedOcclusion[i] = null
                    touchIfUnbound(d.appliedEmissive[i], null)
                    d.appliedEmissive[i] = null
                    d.appliedAllowSecondaryMaps[i] = false
                    d.pbrFp[i] = Int.MIN_VALUE
                    d.appliedShaderPath[i] = "hidden_water_prim"
                    d.appliedPbrAlpha[i] = null
                    d.appliedInvisibleTex[i] = false
                    d.appliedFaceAlpha[i] = 0f
                }
            }
            if (waterSplitDirty[0] || d.blendEntity != 0) {
                syncDrawnSplitRenderables(d, o, hud)
            }
            return
        }
        val ownerAvatar = if (!hud && d.ownerAvatarLocalId != null) session.scene.get(d.ownerAvatarLocalId) else null
        val ownerAppearance = ownerAvatar?.let { session.scene.avatarAppearance(it.fullId) }
        val isRiggedDisplayGated = !hud &&
            d.isRiggedAttachment &&
            ownerAvatar != null &&
            renderDebugFilter.isolatedLocalId != o.localId &&
            avatarRevealCoordinator.isAttachmentDisplayGated(ownerAvatar.localId)
        val allowLitBlend = isLitBlendAllowed()
        val allowTwoPassBlend = !hud && isTwoPassBlendAllowed(allowLitBlend)
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        val budgetSnapshot = currentBudget
        val splitDirty = BooleanArray(1)
        for ((i, app) in d.apps.withIndex()) {
            val f = d.faces[i]
            val pbr = resolvePbr(o, f)
            val legacyMat = resolveLegacyMaterial(app)
            val faceTexId = if (app?.hasTexture == true) app.textureId else null
            val mediaId = o.mediaTextureIds.getOrNull(f.faceIndex)?.takeUnless { it == FaceAppearance.NULL_ID }
            val rawEffectiveId = effectiveBaseColorTexture(pbr, faceTexId, mediaId)
            val rawNormalId = resolveEffectiveNormalTextureId(pbr, legacyMat, mediaId, hud = hud)
            val rawMrId = resolveEffectiveMrOrSpecTextureId(pbr, legacyMat, mediaId, hud = hud)
            val rawOcclusionId = effectiveSlotTexture(pbr, TextureSlot.OCCLUSION, mediaId)
            val rawEmissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, mediaId)

            val resolvedBase = AvatarAppearanceResolver.resolveFaceTexture(
                id = rawEffectiveId,
                hasOwnerAvatar = ownerAvatar != null,
                state = ownerAppearance,
                avatarObjectTextures = ownerAvatar?.textures,
            )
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
            val hudInvisible = hud && resolvedBase.isInvisible && pbr?.alphaMode != AlphaMode.OPAQUE
            val highlightTransparent = renderDebugFilter.highlightTransparent && !hud
            val effectiveId = if (staticHidden || hudInvisible) null else resolvedBase.textureId
            val hadSecondaryBound = d.appliedNormal[i] != null ||
                d.appliedLuminanceBump[i] != null ||
                d.appliedMr[i] != null ||
                d.appliedOcclusion[i] != null ||
                d.appliedEmissive[i] != null
            val allowSecondaryMaps = tierPolicy.allowSecondaryMaterialMaps &&
                budgetSnapshot.allowSecondaryMaterialMaps &&
                tierPolicy.allowsSecondaryMapsAtDistance(distMeters, currentlyBound = hadSecondaryBound)
            val normalId = if (!allowSecondaryMaps) {
                null
            } else {
                AvatarAppearanceResolver.resolveSecondaryTexture(
                    id = rawNormalId,
                    hasOwnerAvatar = ownerAvatar != null,
                    state = ownerAppearance,
                    avatarObjectTextures = ownerAvatar?.textures,
                )
            }
            val mrId = if (!allowSecondaryMaps) {
                null
            } else {
                AvatarAppearanceResolver.resolveSecondaryTexture(
                    id = rawMrId,
                    hasOwnerAvatar = ownerAvatar != null,
                    state = ownerAppearance,
                    avatarObjectTextures = ownerAvatar?.textures,
                )
            }
            val occlusionId = if (!allowSecondaryMaps) {
                null
            } else {
                AvatarAppearanceResolver.resolveSecondaryTexture(
                    id = rawOcclusionId,
                    hasOwnerAvatar = ownerAvatar != null,
                    state = ownerAppearance,
                    avatarObjectTextures = ownerAvatar?.textures,
                )
            }
            val emissiveId = if (!allowSecondaryMaps) {
                null
            } else {
                AvatarAppearanceResolver.resolveSecondaryTexture(
                    id = rawEmissiveId,
                    hasOwnerAvatar = ownerAvatar != null,
                    state = ownerAppearance,
                    avatarObjectTextures = ownerAvatar?.textures,
                )
            }
            val isBaseMedia = isSyntheticMediaTextureId(effectiveId, mediaId)
            val isEmissiveMedia = isSyntheticMediaTextureId(emissiveId, mediaId)
            val legacyBumpiness = resolveEffectiveLegacyBumpiness(
                pbr = pbr,
                legacyMaterial = legacyMat,
                bumpiness = app?.bumpiness ?: 0,
                hud = hud,
                allowSecondaryMaps = allowSecondaryMaps,
            )
            val luminanceBumpUsage = if (normalId == null && !isBaseMedia) {
                LegacySurfaceMaterial.luminanceBumpUsage(legacyBumpiness)
            } else {
                null
            }
            val luminanceBumpId = if (luminanceBumpUsage != null) effectiveId else null
            val fp = (pbr?.fingerprint() ?: 0) * 31 + (legacyMat?.fingerprint() ?: 0)

            val wantStaticHighlight = highlightTransparent && staticHidden
            val earlyGuard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = highlightTransparent,
                staticHidden = staticHidden,
                faceAlpha = faceAlpha,
                appliedShaderPath = d.appliedShaderPath[i],
                appliedHighlightTransparent = d.appliedHighlightTransparent[i],
                appliedLitBlendAllowed = d.appliedLitBlendAllowed[i],
                allowLitBlend = allowLitBlend,
                appliedTwoPassBlendAllowed = d.appliedTwoPassBlendAllowed[i],
                allowTwoPassBlend = allowTwoPassBlend,
            )
            val gateStateChanged = isRiggedDisplayGated != (d.appliedShaderPath[i] == "hidden_avatar_reveal_gate")
            if (!gateStateChanged &&
                d.applied[i] == effectiveId && d.appliedHidden[i] == ((staticHidden || hudInvisible || isRiggedDisplayGated) && !wantStaticHighlight) &&
                d.appliedHighlightTransparent[i] == earlyGuard.wantEarlyHighlight && d.appliedIsBom[i] == isBom &&
                d.appliedNormal[i] == normalId &&
                d.appliedLuminanceBump[i] == luminanceBumpId && d.appliedLuminanceBumpUsage[i] == luminanceBumpUsage &&
                d.appliedMr[i] == mrId &&
                d.appliedOcclusion[i] == occlusionId &&
                d.appliedEmissive[i] == emissiveId &&
                d.appliedAllowSecondaryMaps[i] == allowSecondaryMaps &&
                d.pbrFp[i] == fp &&
                !d.appliedPreview[i] && !d.appliedPbrPreview[i] &&
                !earlyGuard.blendTierChanged
            ) {
                d.appliedLitBlendAllowed[i] = allowLitBlend
                d.appliedTwoPassBlendAllowed[i] = allowTwoPassBlend
                d.desiredBase[i] = null
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredOcclusion[i] = null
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
                        allowTwoPassBlend = false,
                    )

                    hud -> materials.face(INVISIBLE_APPEARANCE, null, blend = true, lighting, outputLinear = false, hud = true)

                    else -> hiddenFaceMaterial()
                }
                val nextShaderPath = when {
                    wantStaticHighlight -> "prim_blend_highlight"
                    hud -> "prim_blend"
                    else -> "hidden"
                }
                applyRefreshedFaceMaterial(d, i, hiddenMi, nextShaderPath, hud, splitDirty)
                touchIfUnbound(d.applied[i], null)
                d.applied[i] = null
                d.desiredBase[i] = null
                d.appliedHidden[i] = !wantStaticHighlight
                d.appliedHighlightTransparent[i] = wantStaticHighlight
                d.appliedIsBom[i] = isBom
                touchIfUnbound(d.appliedNormal[i], normalId)
                d.appliedNormal[i] = normalId
                d.appliedLuminanceBump[i] = null
                d.appliedLuminanceBumpUsage[i] = null
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                touchIfUnbound(d.appliedOcclusion[i], occlusionId)
                d.appliedOcclusion[i] = occlusionId
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredOcclusion[i] = null
                d.desiredEmissive[i] = null
                d.appliedPreview[i] = false
                d.appliedPbrPreview[i] = false
                d.pbrFp[i] = fp
                d.appliedShaderPath[i] = nextShaderPath
                d.appliedPbrAlpha[i] = pbr?.alphaMode?.name
                d.appliedInvisibleTex[i] = resolvedBase.isInvisible
                d.appliedFaceAlpha[i] = faceAlpha
                d.appliedAllowSecondaryMaps[i] = allowSecondaryMaps
                continue
            }

            val isAvatarOrAtt = o.isAvatar || ownerAvatar != null
            val targetDim = J2kHeader.recommendedTargetDimension(
                distanceMeters = distMeters,
                boundingRadiusMeters = d.worldHalfExtents.length().coerceAtLeast(0.5f),
                maxDimension = textureFetcherRef.maxDimension,
                discardBoost = budgetSnapshot.distantDiscardBoost,
                isAvatarOrAttachment = isAvatarOrAtt,
            )
            val secondaryTargetDim = SharedSecondaryMaterialMapPolicy.resolve(
                tierPolicy = tierPolicy,
                budget = budgetSnapshot,
                baseTargetDimension = targetDim,
                distanceMeters = distMeters,
                currentlyBound = hadSecondaryBound,
            ).targetMaxDimension
            val prioTier = when {
                hud -> PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
                d.isSelfAvatar || d.isSelfAttachment -> PriorityTextureLoadQueue.TIER_SELF_AVATAR
                isAvatarOrAtt -> PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD
                distMeters <= 36f -> PriorityTextureLoadQueue.TIER_WORLD_NEAR
                else -> PriorityTextureLoadQueue.TIER_WORLD_DISTANT
            }
            val prioritize = auroraSettings.progressiveAvatarStreaming && isAvatarOrAtt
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
            var tex = fetchBaseFaceTexture(
                effectiveId = effectiveId,
                mediaId = mediaId,
                colorSpace = initialBaseColorSpace,
                prioritize = prioritize,
                prioTier = prioTier,
                distMeters = distMeters,
                targetDim = targetDim,
            )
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
                    tex = fetchResolvedBaseFaceTexture(
                        effectiveId = effectiveId,
                        isBaseMedia = isBaseMedia,
                        colorSpace = resolvedBaseColorSpace,
                        prioritize = prioritize,
                        prioTier = prioTier,
                        distMeters = distMeters,
                        targetDim = targetDim,
                    )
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
                    allowLitBlend = allowLitBlend,
                )
            ) {
                // Only fall back to CPU skinning when the required skinned masked/unlit shader is unavailable.
                if (cpuSkinRequiredIds.add(o.localId)) forceSync = true
                return
            }
            if (effectiveId != null && tex == null) {
                if (isRiggedDisplayGated && d.appliedShaderPath[i] != "hidden_avatar_reveal_gate") {
                    val hiddenMi = hiddenFaceMaterial()
                    val nextShaderPath = "hidden_avatar_reveal_gate"
                    applyRefreshedFaceMaterial(d, i, hiddenMi, nextShaderPath, hud, splitDirty)
                    d.appliedHidden[i] = true
                    d.appliedShaderPath[i] = nextShaderPath
                }
                d.desiredBase[i] = pendingDesiredTextureId(effectiveId, isBaseMedia, isPending = true)
                d.desiredNormal[i] = if (normalId != null && normalId != d.appliedNormal[i]) {
                    normalId
                } else if (luminanceBumpId != null &&
                    (luminanceBumpId != d.appliedLuminanceBump[i] || luminanceBumpUsage != d.appliedLuminanceBumpUsage[i])
                ) {
                    luminanceBumpId
                } else {
                    null
                }
                d.desiredMr[i] = if (mrId != null && mrId != d.appliedMr[i]) mrId else null
                d.desiredOcclusion[i] = if (occlusionId != null && occlusionId != d.appliedOcclusion[i]) occlusionId else null
                d.desiredEmissive[i] = pendingDesiredTextureId(emissiveId, isEmissiveMedia, isPending = emissiveId != d.appliedEmissive[i])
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
            val normalTex = fetchLinearSecondaryTexture(
                id = normalId,
                prioritize = prioritize,
                prioTier = prioTier,
                distMeters = distMeters,
                targetDim = secondaryTargetDim,
                usage = TextureUsage.TANGENT_NORMAL,
            )
            val luminanceBumpTex = if (luminanceBumpId != null && luminanceBumpUsage != null) {
                fetchLinearSecondaryTexture(
                    id = luminanceBumpId,
                    prioritize = prioritize,
                    prioTier = prioTier,
                    distMeters = distMeters,
                    targetDim = minOf(secondaryTargetDim, LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM),
                    usage = luminanceBumpUsage,
                )
            } else {
                null
            }
            val mrTex = fetchLinearSecondaryTexture(
                id = mrId,
                prioritize = prioritize,
                prioTier = prioTier,
                distMeters = distMeters,
                targetDim = secondaryTargetDim,
            )
            val occlusionTex = if (occlusionId != null && occlusionId == mrId) {
                mrTex
            } else {
                fetchLinearSecondaryTexture(
                    id = occlusionId,
                    prioritize = prioritize,
                    prioTier = prioTier,
                    distMeters = distMeters,
                    targetDim = secondaryTargetDim,
                )
            }
            val emissiveTex = fetchEmissiveSecondaryTexture(
                emissiveId = emissiveId,
                mediaId = mediaId,
                prioritize = prioritize,
                prioTier = prioTier,
                distMeters = distMeters,
                targetDim = secondaryTargetDim,
            )
            val baseIsPreview = tex?.isPreviewMip == true
            val pbrIsPreview = (normalTex?.isPreviewMip == true) ||
                (mrTex?.isPreviewMip == true) ||
                (occlusionTex?.isPreviewMip == true) ||
                (emissiveTex?.isPreviewMip == true)
            val blendTierChanged = WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = d.appliedLitBlendAllowed[i],
                allowLitBlend = allowLitBlend,
                appliedShaderPath = d.appliedShaderPath[i],
                appliedTwoPassBlendAllowed = d.appliedTwoPassBlendAllowed[i],
                allowTwoPassBlend = allowTwoPassBlend,
            )
            val isMirror = o.reflectionProbe?.isMirror == true
            val wantHighlightForFace = WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = highlightTransparent,
                hud = hud,
                isMirror = isMirror,
                isInvisibleTexture = resolvedBase.isInvisible,
                faceAlpha = faceAlpha,
                isBom = isBom,
                textureHasAlpha = tex?.hasAlpha == true,
                textureFullyTransparent = tex?.isFullyTransparent == true,
                pbrAlphaMode = pbr?.alphaMode,
                pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                fullbright = app?.fullbright == true,
                glow = app?.glow ?: 0f,
                allowLitBlend = allowLitBlend,
            )
            val readyLuminanceBumpId = if (luminanceBumpTex != null) luminanceBumpId else null
            val readyLuminanceBumpUsage = if (luminanceBumpTex != null) luminanceBumpUsage else null
            if (!gateStateChanged &&
                d.applied[i] == effectiveId && d.appliedHidden[i] == ((texHidden || isRiggedDisplayGated) && !wantHighlightForFace) &&
                d.appliedHighlightTransparent[i] == (wantHighlightForFace && !isRiggedDisplayGated) && d.appliedIsBom[i] == isBom &&
                d.appliedNormal[i] == normalId &&
                d.appliedLuminanceBump[i] == readyLuminanceBumpId && d.appliedLuminanceBumpUsage[i] == readyLuminanceBumpUsage &&
                d.appliedMr[i] == mrId &&
                d.appliedOcclusion[i] == occlusionId &&
                d.appliedEmissive[i] == emissiveId &&
                d.appliedAllowSecondaryMaps[i] == allowSecondaryMaps &&
                d.pbrFp[i] == fp &&
                d.appliedPreview[i] == baseIsPreview && d.appliedPbrPreview[i] == pbrIsPreview &&
                !blendTierChanged
            ) {
                d.appliedLitBlendAllowed[i] = allowLitBlend
                d.appliedTwoPassBlendAllowed[i] = allowTwoPassBlend
                d.desiredBase[i] = null
                d.desiredNormal[i] = if (normalId != null && normalTex == null) {
                    normalId
                } else if (luminanceBumpId != null && luminanceBumpTex == null) {
                    luminanceBumpId
                } else {
                    null
                }
                d.desiredMr[i] = if (mrId != null && mrTex == null) mrId else null
                d.desiredOcclusion[i] = if (occlusionId != null && occlusionTex == null) occlusionId else null
                d.desiredEmissive[i] = pendingDesiredTextureId(emissiveId, isEmissiveMedia, isPending = emissiveTex == null)
                continue
            }
            if (texHidden || isRiggedDisplayGated) {
                val wantTexHighlight = wantHighlightForFace && !isRiggedDisplayGated
                val hiddenMi = if (wantTexHighlight) {
                    materials.face(
                        HIGHLIGHT_TRANSPARENT_APPEARANCE,
                        null,
                        blend = true,
                        lighting,
                        doubleSided = true,
                        outputLinear = true,
                        hud = false,
                        allowTwoPassBlend = false,
                    )
                } else {
                    hiddenFaceMaterial()
                }
                val nextShaderPath = when {
                    isRiggedDisplayGated -> "hidden_avatar_reveal_gate"
                    wantTexHighlight -> "prim_blend_highlight"
                    else -> "hidden"
                }
                applyRefreshedFaceMaterial(d, i, hiddenMi, nextShaderPath, hud, splitDirty)
                touchIfUnbound(d.applied[i], effectiveId)
                d.applied[i] = effectiveId
                d.desiredBase[i] = null
                d.appliedHidden[i] = !wantTexHighlight
                d.appliedHighlightTransparent[i] = wantTexHighlight
                d.appliedIsBom[i] = isBom
                touchIfUnbound(d.appliedNormal[i], normalId)
                d.appliedNormal[i] = normalId
                d.appliedLuminanceBump[i] = null
                d.appliedLuminanceBumpUsage[i] = null
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                touchIfUnbound(d.appliedOcclusion[i], occlusionId)
                d.appliedOcclusion[i] = occlusionId
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredNormal[i] = null
                d.desiredMr[i] = null
                d.desiredOcclusion[i] = null
                d.desiredEmissive[i] = null
                d.appliedPreview[i] = baseIsPreview
                d.appliedPbrPreview[i] = pbrIsPreview
                d.pbrFp[i] = fp
                d.appliedShaderPath[i] = nextShaderPath
                d.appliedPbrAlpha[i] = pbr?.alphaMode?.name
                d.appliedInvisibleTex[i] = resolvedBase.isInvisible
                d.appliedFaceAlpha[i] = faceAlpha
                d.appliedAllowSecondaryMaps[i] = allowSecondaryMaps
                continue
            }
            // Re-resolve resident textures after all 4 PBR slots are fetched so an intra-frame
            // preview-mip promotion or LRU eviction cannot leave a retired/destroyed Texture handle.
            val liveTex = if (effectiveId == null) {
                null
            } else if (isBaseMedia) {
                gpuTextures.getResidentMedia(effectiveId, baseColorSpace)
            } else {
                gpuTextures.peekResident(effectiveId, baseColorSpace)
            }
            val liveNormalTex = if (normalId != null) gpuTextures.peekResident(normalId, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = false) else null
            val liveLuminanceBumpTex = if (luminanceBumpId != null && luminanceBumpUsage != null) {
                gpuTextures.peekResident(luminanceBumpId, TextureColorSpace.LINEAR, luminanceBumpUsage, allowCompactRgb565 = false)
            } else {
                null
            }
            val liveMrTex = if (mrId != null) gpuTextures.peekResident(mrId, TextureColorSpace.LINEAR, allowCompactRgb565 = false) else null
            val liveOcclusionTex = if (occlusionId != null) gpuTextures.peekResident(occlusionId, TextureColorSpace.LINEAR, allowCompactRgb565 = false) else null
            val liveEmissiveTex = if (emissiveId == null) {
                null
            } else if (isEmissiveMedia) {
                gpuTextures.getResidentMedia(emissiveId, TextureColorSpace.SRGB)
            } else {
                gpuTextures.peekResident(emissiveId, TextureColorSpace.SRGB)
            }
            if (effectiveId != null && liveTex == null) {
                d.desiredBase[i] = pendingDesiredTextureId(effectiveId, isBaseMedia, isPending = true)
                d.desiredNormal[i] = if (normalId != null && liveNormalTex == null) {
                    normalId
                } else if (luminanceBumpId != null && liveLuminanceBumpTex == null) {
                    luminanceBumpId
                } else {
                    null
                }
                d.desiredMr[i] = if (mrId != null && liveMrTex == null) mrId else null
                d.desiredOcclusion[i] = if (occlusionId != null && liveOcclusionTex == null) occlusionId else null
                d.desiredEmissive[i] = pendingDesiredTextureId(emissiveId, isEmissiveMedia, isPending = liveEmissiveTex == null)
                continue
            }
            val applyHighlight = WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = highlightTransparent,
                hud = hud,
                isMirror = isMirror,
                isInvisibleTexture = resolvedBase.isInvisible,
                faceAlpha = faceAlpha,
                isBom = isBom,
                textureHasAlpha = liveTex?.hasAlpha == true,
                textureFullyTransparent = liveTex?.isFullyTransparent == true,
                pbrAlphaMode = pbr?.alphaMode,
                pbrAlphaCutoff = pbr?.alphaCutoff ?: 0.5f,
                legacyAlphaMode = legacyMat?.diffuseAlphaMode,
                legacyAlphaCutoff = legacyMat?.normalizedAlphaCutoff ?: 0f,
                fullbright = app?.fullbright == true,
                glow = app?.glow ?: 0f,
                allowLitBlend = allowLitBlend,
            )
            val (mi, shaderLabel) = if (applyHighlight) {
                materials.face(
                    HIGHLIGHT_TRANSPARENT_APPEARANCE,
                    null,
                    blend = true,
                    lighting,
                    doubleSided = true,
                    outputLinear = true,
                    hud = false,
                    allowTwoPassBlend = false,
                ) to WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_HIGHLIGHT
            } else {
                instanceForWithLabel(
                    o,
                    f,
                    liveTex,
                    pbr,
                    liveNormalTex,
                    liveMrTex,
                    liveEmissiveTex,
                    hud,
                    isBom = isBom,
                    legacyMaterial = legacyMat,
                    occlusionTex = liveOcclusionTex,
                    fallbackLuminanceBumpTex = liveLuminanceBumpTex,
                    priorityTier = prioTier,
                    distanceSq = distMeters * distMeters,
                    allowSecondaryMaps = allowSecondaryMaps,
                )
            }
            applyRefreshedFaceMaterial(d, i, mi, shaderLabel, hud, splitDirty)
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
            if (luminanceBumpId == null || liveLuminanceBumpTex != null) {
                d.appliedLuminanceBump[i] = luminanceBumpId
                d.appliedLuminanceBumpUsage[i] = luminanceBumpUsage
            } else {
                d.appliedLuminanceBump[i] = null
                d.appliedLuminanceBumpUsage[i] = null
                if (d.desiredNormal[i] == null) {
                    d.desiredNormal[i] = luminanceBumpId
                }
            }
            if (mrId == null || liveMrTex != null) {
                touchIfUnbound(d.appliedMr[i], mrId)
                d.appliedMr[i] = mrId
                d.desiredMr[i] = null
            } else {
                d.desiredMr[i] = mrId
            }
            if (occlusionId == null || liveOcclusionTex != null) {
                touchIfUnbound(d.appliedOcclusion[i], occlusionId)
                d.appliedOcclusion[i] = occlusionId
                d.desiredOcclusion[i] = null
            } else {
                d.desiredOcclusion[i] = occlusionId
            }
            if (emissiveId == null || liveEmissiveTex != null) {
                touchIfUnbound(d.appliedEmissive[i], emissiveId)
                d.appliedEmissive[i] = emissiveId
                d.desiredEmissive[i] = null
            } else {
                d.desiredEmissive[i] = pendingDesiredTextureId(emissiveId, isEmissiveMedia, isPending = true)
            }
            d.appliedPreview[i] = liveTex?.isPreviewMip == true
            d.appliedPbrPreview[i] = (liveNormalTex?.isPreviewMip == true) ||
                (liveMrTex?.isPreviewMip == true) ||
                (liveOcclusionTex?.isPreviewMip == true) ||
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
            d.appliedTwoPassBlendAllowed[i] = allowTwoPassBlend
            d.appliedAllowSecondaryMaps[i] = allowSecondaryMaps
        }
        if (splitDirty[0]) {
            syncDrawnSplitRenderables(d, o, hud)
        }
    }

    private fun applyRefreshedFaceMaterial(
        d: Drawn,
        faceIndex: Int,
        mi: MaterialInstance,
        nextShaderPath: String,
        hud: Boolean,
        splitDirty: BooleanArray,
    ) {
        val prevBlend = isBlendShaderPath(d.appliedShaderPath[faceIndex])
        val nextBlend = isBlendShaderPath(nextShaderPath)
        d.faceMaterials[faceIndex] = mi
        applyFaceMaterialInPlace(d, faceIndex, mi)
        if (!hud && prevBlend != nextBlend) {
            splitDirty[0] = true
        }
    }

    private fun fetchBaseFaceTexture(
        effectiveId: UUID?,
        mediaId: UUID?,
        colorSpace: TextureColorSpace,
        prioritize: Boolean,
        prioTier: Int,
        distMeters: Float,
        targetDim: Int,
    ): GpuTexture? = resolveFilamentFaceTextureSlot(
        textureId = effectiveId,
        mediaId = mediaId,
        getResidentMedia = { id -> gpuTextures.getResidentMedia(id, colorSpace) },
        getTexture = { id ->
            gpuTextures.get(
                id = id,
                highPriority = prioritize,
                targetMaxDimension = targetDim,
                colorSpace = colorSpace,
                allowCompactRgb565 = true,
            )
        },
        isPreviewMip = { it.isPreviewMip },
        enqueuePriority = { id ->
            gpuTextures.enqueuePriority(
                id = id,
                priorityTier = prioTier,
                distanceSq = distMeters * distMeters,
                targetMaxDimension = targetDim,
                highPriority = prioritize,
                colorSpace = colorSpace,
                allowCompactRgb565 = true,
            )
        },
    )

    private fun fetchResolvedBaseFaceTexture(
        effectiveId: UUID,
        isBaseMedia: Boolean,
        colorSpace: TextureColorSpace,
        prioritize: Boolean,
        prioTier: Int,
        distMeters: Float,
        targetDim: Int,
    ): GpuTexture? {
        if (isBaseMedia) {
            return gpuTextures.getResidentMedia(effectiveId, colorSpace = colorSpace)
        }
        val res = gpuTextures.get(
            id = effectiveId,
            highPriority = prioritize,
            targetMaxDimension = targetDim,
            colorSpace = colorSpace,
            allowCompactRgb565 = true,
        )
        if (res == null || res.isPreviewMip) {
            gpuTextures.enqueuePriority(
                id = effectiveId,
                priorityTier = prioTier,
                distanceSq = distMeters * distMeters,
                targetMaxDimension = targetDim,
                highPriority = prioritize,
                colorSpace = colorSpace,
                allowCompactRgb565 = true,
            )
        }
        return res
    }

    private fun fetchLinearSecondaryTexture(
        id: UUID?,
        prioritize: Boolean,
        prioTier: Int,
        distMeters: Float,
        targetDim: Int,
        usage: TextureUsage = defaultTextureUsage(TextureColorSpace.LINEAR),
    ): GpuTexture? {
        if (id == null) return null
        val res = gpuTextures.get(
            id = id,
            highPriority = prioritize,
            targetMaxDimension = targetDim,
            colorSpace = TextureColorSpace.LINEAR,
            allowCompactRgb565 = false,
            usage = usage,
        )
        if (res == null || res.isPreviewMip) {
            gpuTextures.enqueuePriority(
                id = id,
                priorityTier = prioTier,
                distanceSq = distMeters * distMeters,
                targetMaxDimension = targetDim,
                highPriority = prioritize,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
                usage = usage,
            )
        }
        return res
    }

    private fun fetchEmissiveSecondaryTexture(
        emissiveId: UUID?,
        mediaId: UUID?,
        prioritize: Boolean,
        prioTier: Int,
        distMeters: Float,
        targetDim: Int,
    ): GpuTexture? = resolveFilamentFaceTextureSlot(
        textureId = emissiveId,
        mediaId = mediaId,
        getResidentMedia = { id -> gpuTextures.getResidentMedia(id, TextureColorSpace.SRGB) },
        getTexture = { id ->
            gpuTextures.get(
                id = id,
                highPriority = prioritize,
                targetMaxDimension = targetDim,
                colorSpace = TextureColorSpace.SRGB,
                allowCompactRgb565 = true,
            )
        },
        isPreviewMip = { it.isPreviewMip },
        enqueuePriority = { id ->
            gpuTextures.enqueuePriority(
                id = id,
                priorityTier = prioTier,
                distanceSq = distMeters * distMeters,
                targetMaxDimension = targetDim,
                highPriority = prioritize,
                colorSpace = TextureColorSpace.SRGB,
                allowCompactRgb565 = true,
            )
        },
    )

    /**
     * Resolve and bind the four Second Life baked texture slots (`HEAD`, `UPPER`, `LOWER`, `EYES`)
     * on the classic system avatar body, honouring BoM classic-slot auto-hiding, `IMG_INVISIBLE`,
     * and classic alpha wearables (`tex.isFullyTransparent`).
     */
    private fun refreshAvatarTextures(d: Drawn, o: SimObject, inst: Int, distMeters: Float = 0f) {
        val jelly = avatarRenderer.isJellyDolled(o.localId)
        if (jelly) {
            val _ = avatarRevealCoordinator.updateAvatar(
                avatarLocalId = o.localId,
                nowMs = System.currentTimeMillis(),
                worldPosZ = session.scene.worldTransform(o)?.first?.z ?: o.position.z,
                avatarScaleZ = o.scale.z,
                hasPendingBodyTextures = false,
                hasPendingRiggedAttachments = false,
                isJellyDolled = true,
                mode = auroraSettings.avatarLoadingSilhouetteMode,
                batterySaverEnabled = effectiveBatterySaver,
                governorTier = currentBudget.tier,
            )
            val _ = AvatarSilhouetteLifecycle.transitionToJellyDoll(
                appliedJellyDoll = d.appliedJellyDoll,
                hasLoadingSilhouetteMaterial = o.localId in loadingAvatarSilhouetteMaterials,
                pbrFp = d.pbrFp,
                bindAllJellyDollFaces = {
                    val rgba = AvatarComplexity.jellyDollColor(o.fullId ?: UUID(0, o.localId))
                    val jellyApp = FaceAppearance(FaceAppearance.NULL_ID, rgba, 1f, 1f, 0f)
                    val mi = if (litMaterialSupported) {
                        materials.faceLit(jellyApp, null, AVATAR_SKIN_PBR)
                    } else {
                        materials.face(jellyApp, null, blend = false, lighting, outputLinear = postProcessingSupported)
                    }
                    for (i in d.faces.indices) {
                        rm.setMaterialInstanceAt(inst, i, mi)
                        d.invalidateTexAnimUv(i)
                        touchIfUnbound(d.applied[i], null)
                        d.applied[i] = null
                        d.desiredBase[i] = null
                        d.desiredNormal[i] = null
                        d.desiredMr[i] = null
                        d.desiredOcclusion[i] = null
                        d.desiredEmissive[i] = null
                        d.appliedHidden[i] = false
                        d.appliedPreview[i] = false
                        d.pbrFp[i] = -2
                        d.appliedShaderPath[i] = if (litMaterialSupported) "prim_lit_jelly" else "prim_jelly"
                        d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
                        d.appliedInvisibleTex[i] = false
                        d.appliedFaceAlpha[i] = 1f
                    }
                    d.appliedJellyDoll = true
                },
                destroySilhouetteResources = {
                    destroyAvatarSilhouetteResources(o.localId)
                },
            )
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

        val faceCount = d.faces.size
        val resolvedIds = arrayOfNulls<UUID>(faceCount)
        val resolvedTextures = arrayOfNulls<GpuTexture>(faceCount)
        val resolvedHidden = BooleanArray(faceCount)
        val resolvedInvisible = BooleanArray(faceCount)
        var anyPendingBodyTex = false

        for (i in d.faces.indices) {
            val f = d.faces[i]
            val slot = AvatarBodyMesh.FACE_TO_BAKED_SLOT.getOrElse(f.faceIndex) { AvatarTextureSlots.UPPER_BAKED }
            val mouselookHeadHidden = renderDebugFilter.shouldHideClassicAvatarSlotInMouselook(
                isSelfAvatar = d.isSelfAvatar,
                bakedSlot = slot,
                isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            )
            val bomHidden = avatarRenderer.isClassicSlotHidden(o.localId, slot) || mouselookHeadHidden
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
            resolvedIds[i] = effectiveId
            resolvedTextures[i] = tex
            resolvedHidden[i] = hidden
            resolvedInvisible[i] = resolved.isInvisible
            if (!hidden && effectiveId != null && tex == null) {
                anyPendingBodyTex = true
                d.desiredBase[i] = effectiveId
            }
        }

        val worldPosZ = session.scene.worldTransform(o)?.first?.z ?: o.position.z
        val revealSnap = avatarRevealCoordinator.updateAvatar(
            avatarLocalId = o.localId,
            nowMs = System.currentTimeMillis(),
            worldPosZ = worldPosZ,
            avatarScaleZ = o.scale.z,
            hasPendingBodyTextures = anyPendingBodyTex,
            hasPendingRiggedAttachments = o.localId in pendingRiggedAttachmentOwners,
            isJellyDolled = false,
            mode = auroraSettings.avatarLoadingSilhouetteMode,
            batterySaverEnabled = effectiveBatterySaver,
            governorTier = currentBudget.tier,
        )

        if (revealSnap.phase == AvatarLoadPhase.LOADING) {
            destroyAvatarSilhouetteOverlay(o.localId)
            val (silMi, usesCustomSilhouette) = obtainLoadingAvatarSilhouetteMaterial(o.localId, revealSnap)
            val shaderPathLabel = if (usesCustomSilhouette) {
                if (revealSnap.useLightweightFallback) "avatar_silhouette_lightweight" else "avatar_silhouette"
            } else {
                "prim_blend_silhouette_fallback"
            }
            for (i in d.faces.indices) {
                val hidden = resolvedHidden[i]
                if (hidden) {
                    if (!d.appliedHidden[i] || d.pbrFp[i] != -3) {
                        rm.setMaterialInstanceAt(inst, i, hiddenFaceMaterial(AVATAR_SKIN_PBR))
                        d.appliedHidden[i] = true
                        d.pbrFp[i] = -3
                        d.appliedShaderPath[i] = "hidden"
                        d.appliedFaceAlpha[i] = 0f
                    }
                    continue
                }
                if (d.pbrFp[i] != -3 || d.appliedHidden[i] || d.appliedShaderPath[i] != shaderPathLabel) {
                    rm.setMaterialInstanceAt(inst, i, silMi)
                    touchIfUnbound(d.applied[i], null)
                    d.applied[i] = null
                    d.appliedHidden[i] = false
                    d.appliedPreview[i] = false
                    d.pbrFp[i] = -3
                    d.appliedShaderPath[i] = shaderPathLabel
                    d.appliedPbrAlpha[i] = AlphaMode.BLEND.name
                    d.appliedInvisibleTex[i] = false
                    d.appliedFaceAlpha[i] = 0.85f
                }
            }
            forceSync = true
            return
        }

        // Leaving LOADING: rebind every silhouette-bound face before destroying the loading
        // silhouette MaterialInstance so no live renderable primitive references a freed material.
        AvatarSilhouetteLifecycle.rebindFacesBeforeDestroyingLoadingSilhouette(
            faceCount = d.faces.size,
            pbrFp = d.pbrFp,
            hasLoadingSilhouetteMaterial = o.localId in loadingAvatarSilhouetteMaterials,
            rebindFace = { i ->
                val f = d.faces[i]
                val effectiveId = resolvedIds[i]
                val tex = resolvedTextures[i]
                val hidden = resolvedHidden[i]

                if (!hidden && effectiveId != null && tex == null) {
                    d.desiredBase[i] = effectiveId
                    if (d.appliedHidden[i] || d.pbrFp[i] == Int.MIN_VALUE) {
                        val fallbackApp = avatarFallbackAppearance(f.faceIndex)
                        val fallbackMi = if (litMaterialSupported) {
                            materials.faceLit(fallbackApp, null, AVATAR_SKIN_PBR)
                        } else {
                            materials.face(fallbackApp, null, blend = false, lighting, outputLinear = postProcessingSupported)
                        }
                        rm.setMaterialInstanceAt(inst, i, fallbackMi)
                        d.invalidateTexAnimUv(i)
                        touchIfUnbound(d.applied[i], null)
                        d.applied[i] = null
                        d.appliedHidden[i] = false
                        d.appliedPreview[i] = false
                        d.pbrFp[i] = 0
                        d.appliedShaderPath[i] = if (litMaterialSupported) "prim_lit_fallback" else "prim_fallback"
                        d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
                        d.appliedInvisibleTex[i] = false
                        d.appliedFaceAlpha[i] = 1f
                    }
                    return@rebindFacesBeforeDestroyingLoadingSilhouette
                }

                val appliedId = if (hidden) null else effectiveId
                val baseIsPreview = !hidden && (tex?.isPreviewMip == true)
                if (d.applied[i] == appliedId && d.appliedHidden[i] == hidden &&
                    d.appliedPreview[i] == baseIsPreview && d.pbrFp[i] == 1
                ) {
                    d.desiredBase[i] = null
                    return@rebindFacesBeforeDestroyingLoadingSilhouette
                }

                val (mi, shaderLabel) = if (hidden) {
                    hiddenFaceMaterial(AVATAR_SKIN_PBR) to "hidden"
                } else {
                    instanceForWithLabel(o, f, tex, pbr = AVATAR_SKIN_PBR, hud = false)
                }
                rm.setMaterialInstanceAt(inst, i, mi)
                d.invalidateTexAnimUv(i)
                touchIfUnbound(d.applied[i], appliedId)
                d.applied[i] = appliedId
                d.desiredBase[i] = null
                d.appliedHidden[i] = hidden
                d.appliedPreview[i] = baseIsPreview
                d.pbrFp[i] = 1
                d.appliedShaderPath[i] = shaderLabel
                d.appliedPbrAlpha[i] = AVATAR_SKIN_PBR.alphaMode.name
                d.appliedInvisibleTex[i] = resolvedInvisible[i]
                d.appliedFaceAlpha[i] = if (hidden) 0f else 1f
            },
            destroyLoadingSilhouetteMaterial = {
                destroyLoadingAvatarSilhouetteMaterial(o.localId)
            },
        )

        if (revealSnap.phase == AvatarLoadPhase.REVEALING) {
            syncAvatarSilhouetteOverlay(o.localId, d, revealSnap)
            forceSync = true
        } else {
            destroyAvatarSilhouetteOverlay(o.localId)
        }
    }

    private fun obtainLoadingAvatarSilhouetteMaterial(
        avatarLocalId: Long,
        snap: AvatarRevealSnapshot,
    ): Pair<MaterialInstance, Boolean> {
        val existing = loadingAvatarSilhouetteMaterials[avatarLocalId]
        if (existing != null) {
            if (existing.second) {
                materials.updateAvatarSilhouetteInstance(
                    mi = existing.first,
                    revealHeight = SharedAvatarRevealCoordinator.NO_CLIP_REVEAL_Z,
                    lightweightMode = snap.useLightweightFallback,
                    normalOffset = 0f,
                    pulsePhase = snap.pulsePhase,
                )
                return existing
            }
            // Upgrade from fallback primBlend once optional avatar_silhouette finishes attaching.
            if (materials.avatarSilhouette != null) {
                val _ = loadingAvatarSilhouetteMaterials.remove(avatarLocalId)
            } else {
                return existing
            }
        }
        val custom = materials.createAvatarSilhouetteInstance(
            revealHeight = SharedAvatarRevealCoordinator.NO_CLIP_REVEAL_Z,
            lightweightMode = snap.useLightweightFallback,
            normalOffset = 0f,
            pulsePhase = snap.pulsePhase,
        )
        val created = if (custom != null) {
            custom to true
        } else {
            materials.face(AVATAR_SILHOUETTE_FALLBACK, null, blend = true, light = lighting) to false
        }
        loadingAvatarSilhouetteMaterials[avatarLocalId] = created
        return created
    }

    private fun syncAvatarSilhouetteOverlay(
        avatarLocalId: Long,
        d: Drawn,
        snap: AvatarRevealSnapshot,
    ) {
        val existing = avatarSilhouetteOverlays[avatarLocalId]
        val _ = AvatarSilhouetteLifecycle.syncRevealOverlay(
            faceCount = d.faces.size,
            appliedHidden = d.appliedHidden,
            hasExistingOverlay = existing != null,
            existingHiddenMask = existing?.appliedHiddenMask,
            destroyExistingOverlay = {
                destroyAvatarSilhouetteOverlay(avatarLocalId)
            },
            updateExistingOverlay = {
                val overlay = existing ?: return@syncRevealOverlay
                if (overlay.ownsMaterialInstance) {
                    materials.updateAvatarSilhouetteInstance(
                        mi = overlay.materialInstance,
                        revealHeight = snap.revealWorldZ,
                        lightweightMode = snap.useLightweightFallback,
                        normalOffset = SharedAvatarRevealCoordinator.REVEAL_NORMAL_OFFSET_M,
                        pulsePhase = snap.pulsePhase,
                    )
                }
                syncAvatarSilhouetteOverlayTransformAndBones(avatarLocalId, d)
            },
            buildOverlay = { visibleFaceIndices, hiddenMaskSnapshot ->
                val customMi = materials.createAvatarSilhouetteInstance(
                    revealHeight = snap.revealWorldZ,
                    lightweightMode = snap.useLightweightFallback,
                    normalOffset = SharedAvatarRevealCoordinator.REVEAL_NORMAL_OFFSET_M,
                    pulsePhase = snap.pulsePhase,
                ) ?: return@syncRevealOverlay
                val entity = EntityManager.get().create()
                tm.create(entity)
                val b = RenderableManager.Builder(visibleFaceIndices.size)
                if (d.isGpuSkinned && d.boneCount > 0) {
                    b.skinning(d.boneCount)
                }
                for ((primIndex, faceIndex) in visibleFaceIndices.withIndex()) {
                    val f = d.faces[faceIndex]
                    b.geometry(primIndex, RenderableManager.PrimitiveType.TRIANGLES, f.vb, f.ib, f.indexOffset, f.indexCount)
                    b.material(primIndex, customMi)
                }
                b.boundingBox(Box(0f, 0f, 0f, 1.5f, 1.5f, 2.5f))
                    .priority(5)
                    .culling(true)
                    .castShadows(false)
                    .receiveShadows(false)
                b.build(engine, entity)
                scene.addEntity(entity)
                avatarSilhouetteOverlays[avatarLocalId] = AvatarSilhouetteOverlay(
                    entity = entity,
                    materialInstance = customMi,
                    ownsMaterialInstance = true,
                    isGpuSkinned = d.isGpuSkinned,
                    boneCount = d.boneCount,
                    appliedHiddenMask = hiddenMaskSnapshot,
                )
                syncAvatarSilhouetteOverlayTransformAndBones(avatarLocalId, d)
            },
        )
    }

    private fun syncAvatarSilhouetteOverlayTransformAndBones(avatarLocalId: Long, d: Drawn) {
        val overlay = avatarSilhouetteOverlays[avatarLocalId] ?: return
        overlay.appliedPoseRevision = AvatarSilhouetteLifecycle.syncOverlayTransformAndBones(
            isGpuSkinned = overlay.isGpuSkinned,
            boneCount = overlay.boneCount,
            overlayPoseRevision = overlay.appliedPoseRevision,
            drawnPoseRevision = d.appliedPoseRevision,
            copyTransform = {
                val dstTi = tm.getInstance(overlay.entity)
                if (dstTi != 0) {
                    tm.setTransform(dstTi, d.tx)
                }
            },
            uploadBones = {
                val fallbackScaleZ = session.scene.get(avatarLocalId)?.scale?.z ?: AvatarRig.REST_HEIGHT
                avatarRenderer.uploadBonesToEntity(
                    entity = overlay.entity,
                    drawn = d,
                    isSystemAvatar = true,
                    objectLocalId = avatarLocalId,
                    fallbackScaleZ = fallbackScaleZ,
                    rm = rm,
                )
            },
        )
    }

    private fun destroyAvatarSilhouetteOverlay(avatarLocalId: Long) {
        val overlay = avatarSilhouetteOverlays.remove(avatarLocalId) ?: return
        scene.remove(overlay.entity)
        engine.destroyEntity(overlay.entity)
        EntityManager.get().destroy(overlay.entity)
        if (overlay.ownsMaterialInstance && safeMaterialNativeObject(overlay.materialInstance) != 0L) {
            engine.destroyMaterialInstance(overlay.materialInstance)
        }
    }

    private fun destroyLoadingAvatarSilhouetteMaterial(avatarLocalId: Long) {
        val entry = loadingAvatarSilhouetteMaterials.remove(avatarLocalId) ?: return
        if (entry.second && safeMaterialNativeObject(entry.first) != 0L) {
            engine.destroyMaterialInstance(entry.first)
        }
    }

    private fun destroyAvatarSilhouetteResources(avatarLocalId: Long) {
        destroyAvatarSilhouetteOverlay(avatarLocalId)
        destroyLoadingAvatarSilhouetteMaterial(avatarLocalId)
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
        for (id in d.appliedOcclusion) if (id != null) gpuTextures.touch(id)
        for (id in d.appliedEmissive) if (id != null) gpuTextures.touch(id)
    }

    internal fun destroyDrawn(d: Drawn) {
        touchDrawnTextures(d)
        WorldRenderOptimization.SplitRenderableLifecycle.destroyEntities(d.entity, d.blendEntity) { ent ->
            if (d.owner === scene) sceneAddBatch.removeIfPresent(ent)
            d.owner.remove(ent)
            engine.destroyEntity(ent)
            EntityManager.get().destroy(ent)
        }
        finishDestroyDrawn(d)
    }

    private fun finishDestroyDrawn(d: Drawn) {
        d.blendEntity = 0
        if (d.isolatedMaterialKey != 0L) {
            val _ = materials.retireIsolated(d.isolatedMaterialKey)
        }
        if (d.mirrorLocalId != 0L) {
            val _ = materials.retireMirror(d.mirrorLocalId)
        }
        val avOwnerId = d.ownerAvatarLocalId
        if (avOwnerId != null && !d.isBodyAttachment) {
            destroyAvatarSilhouetteResources(avOwnerId)
        }
        if (d.ownsFaces) {
            for (f in d.faces) f.destroy(engine)
        }
    }

    // ---- environment (sky, water, light) ------------------------------------------------------

    private var lastEnv = 0L
    private var lastSyncedDynamicSkyIbl: Boolean? = null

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
    private fun bindWaterRefractionMap(texture: Texture?, depthTexture: Texture? = null) {
        environmentRenderer.bindRefractionMap(texture, depthTexture)
        waterPrimRenderer.bindRefractionMap(texture, depthTexture)
        bindParticleSceneDepthMap(if (texture != null) depthTexture else null)
    }

    private fun resolveEffectiveParticleDepthTexture(candidate: Texture?): Texture? {
        val powerPolicy = currentPowerLoadPolicy()
        val allowDepthFade = shouldEnableParticleSoftDepthFade(
            deviceTier = deviceTier,
            batterySaverEnabled = effectiveBatterySaver || powerPolicy.batterySaverEnabled,
            conserveBudget = currentBudget.tier == AdaptiveFrameGovernor.BudgetTier.CONSERVE || powerPolicy.conserveMode,
            hasSceneDepthTexture = candidate != null,
        )
        return if (allowDepthFade) candidate else null
    }

    private fun applyParticleDepthBinding(
        key: Pair<UUID, Boolean>,
        mi: MaterialInstance,
        depthTexture: Texture?,
        force: Boolean = false,
    ) {
        if (!force && key in particleBatchDepthTextures && particleBatchDepthTextures[key] === depthTexture) {
            return
        }
        if (depthTexture != null) {
            mi.setParameter("uSceneDepthMap", depthTexture, materials.shadowMapSampler)
            mi.setParameter("uUseSceneDepth", 1f)
        } else {
            mi.setParameter("uSceneDepthMap", materials.white, materials.shadowMapSampler)
            mi.setParameter("uUseSceneDepth", 0f)
        }
        particleBatchDepthTextures[key] = depthTexture
    }

    private fun bindParticleSceneDepthMap(depthTexture: Texture?) {
        activeParticleSceneDepthTexture = depthTexture
        val effective = resolveEffectiveParticleDepthTexture(depthTexture)
        for ((key, pair) in particleBatches) {
            applyParticleDepthBinding(key, pair.second, effective)
        }
    }

    /**
     * Unbind the mono planar mirror reflection map and reset frame-tracking state before
     * non-mono renders (360° panorama cubemap captures and stereoscopic dual-eye previews) so
     * mirror prims fall back to glossy metallic IBL instead of projecting a frozen mono frame.
     * Preserves the allocated [planarMirrorPass] render target so returning to mono mode
     * redraws immediately without reallocating GPU textures.
     */
    private fun unbindPlanarMirrorForNonMonoPass() {
        materials.bindPlanarMirrorMap(null, null)
        planarMirrorWasActive = false
        planarMirrorLastLocalId = null
        planarMirrorFramesSinceRedraw = 0
    }

    private fun applyReadyReflections() {
        applyReadyReflections(renderer = null)
    }

    private fun applyReadyReflections(renderer: Renderer?) {
        if (!effectiveDynamicSkyIbl || !currentPowerLoadPolicy().allowDynamicIblRebuilds) return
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
        val currentDynamicSkyIbl = effectiveDynamicSkyIbl
        if (shouldThrottleEnvironmentSync(
                nowNanos = now,
                lastEnvNanos = lastEnv,
                lastSyncedDynamicSkyIbl = lastSyncedDynamicSkyIbl,
                dynamicSkyIbl = currentDynamicSkyIbl,
            )
        ) {
            return
        }
        lastEnv = now
        lastSyncedDynamicSkyIbl = currentDynamicSkyIbl
        val sample = session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        latestEnvSample = sample
        val water = session.region.value?.waterHeight ?: 20f
        val pixelAngle = (Math.toRadians(60.0) / viewportHeight.coerceAtLeast(1)).toFloat()
        environmentRenderer.update(sample, water, camPos, envTimeSeconds, pixelAngle, lighting)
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
        if (!currentDynamicSkyIbl) {
            // Water reflection env (design §6, W-3): unbind the cubemap from both water
            // renderers BEFORE ReflectionsManager.uninstall destroys the old cubemap texture.
            bindWaterEnvironmentMap(null)
            activeLocalProbeTexture = null
            activeLocalProbeSh = null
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
                materials.unbindLocalBoxProbeToWhiteCubemap()
                localProbeCapturePass.releaseTargets(
                    onBeforeRetire = { materials.unbindLocalBoxProbeToWhiteCubemap() },
                )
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
        val activeMonoRefractionDepth = if (refractionPassActiveNow) refractionPass.depthTexture else null
        bindWaterRefractionMap(activeMonoRefraction, activeMonoRefractionDepth)
        stats = stats.copy(dynamicSkyIbl = effectiveDynamicSkyIbl)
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
            shadowDetail = effectiveShadowDetail,
            gpuOverloaded = framePacing.isGpuOverloaded,
            batterySaver = effectiveBatterySaver,
            cascadeReduction = budget.sunCascadeReduction,
            deviceTier = deviceTier,
        )
        val enabled = sunShadowsEnabled(effectiveShadowDetail) && cascades > 0
        view.isShadowingEnabled = enabled
        val powerPolicy = currentPowerLoadPolicy()
        val effectiveWaterShadowPolicy = powerPolicy.copy(
            gpuOverloaded = powerPolicy.gpuOverloaded || gpuOverloaded,
        )
        val waterShadows = FilamentRenderPolicy.shouldUseLitWaterShadows(
            sunShadowsActive = enabled,
            deviceTier = deviceTier,
            batterySaver = effectiveBatterySaver,
            powerPolicy = effectiveWaterShadowPolicy,
        )
        environmentRenderer.setWaterReceiveShadows(waterShadows)
        waterPrimRenderer.setWaterReceiveShadows(waterShadows)
        val l = FloatArray(3)
        val u = FloatArray(3)
        camera.getLeftVector(l)
        camera.getUpVector(u)
        val shadowFar = resolveSunShadowFar(
            drawDistanceMeters = effectiveDrawDistanceMeters(),
            casterCeilingMeters = WorldRenderOptimization.SHADOW_MAX_CASTER_DISTANCE,
            cameraFar = CAMERA_FAR,
        )
        val options = resolveSunShadowOptions(
            viewportWidth, viewportHeight, CAMERA_NEAR, shadowFar, CAMERA_FAR,
            SHADOW_SPLIT_EXPONENT_DEFAULT,
            Vec3(-lighting.lightDir[0], -lighting.lightDir[1], -lighting.lightDir[2]),
            Vec3(u[0], u[1], u[2]), Vec3(l[0], l[1], l[2]),
            resolutionScale = shadowResolutionScale,
        )
        val sunInst = lm.getInstance(sunEntity)
        if (sunInst == 0) return
        val maxMapSize = FilamentRenderPolicy.resolveShadowMapMaxSize(
            shadowDetail = effectiveShadowDetail,
            gpuOverloaded = gpuOverloaded,
            batterySaver = effectiveBatterySaver,
            deviceTier = deviceTier,
        )
        val contactShadows = FilamentRenderPolicy.resolveSunContactShadowsEnabled(
            shadowDetail = effectiveShadowDetail,
            sunShadowsActive = enabled,
            gpuOverloaded = gpuOverloaded,
            batterySaver = effectiveBatterySaver,
            deviceTier = deviceTier,
        )
        val applied = appliedSunShadowOptions
        val needsOptions = enabled && (
            applied == null ||
                applied.mapSize != options.mapSize ||
                appliedSunCascades != cascades ||
                appliedSunMaxMapSize != maxMapSize ||
                appliedSunContactShadows != contactShadows ||
                shouldUpdateSunShadowFar(appliedSunShadowFar, shadowFar) ||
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
            shadowOptions.shadowFar = shadowFar
            shadowOptions.constantBias = 0.001f
            shadowOptions.normalBias = 1.0f
            shadowOptions.shadowBulbRadius = FilamentRenderPolicy.resolveSunShadowBulbRadius()
            shadowOptions.screenSpaceContactShadows = contactShadows
            lm.setShadowOptions(sunInst, shadowOptions)
            appliedSunShadowOptions = options
            appliedSunCascades = cascades
            appliedSunMaxMapSize = maxMapSize
            appliedSunContactShadows = contactShadows
            appliedSunShadowFar = shadowFar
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
     * World materials bind `uOutputLinear = 1f` and emit linear HDR radiance,
     * so the main 3D view keeps post-processing enabled under all tone mapper
     * and quality combinations — Filament's `ColorGrading` stage always
     * performs linear-to-sRGB encoding (even under `ToneMapperCurve.LINEAR`
     * with optional bloom, DoF, TAA/SSR, FXAA, dynamic resolution, and
     * temporal dithering disabled).
     */
    private fun desiredWindowSwapChainFlags(): Long = CameraPassthroughPolicy.resolveSwapChainFlags(
        transparentPassthrough = cinematicLook.studioBackdrop.isTransparentPassthrough,
        translucentBlendSupported = postProcessingSupported,
    )

    private fun syncStudioBackdrop(mode: StudioBackdropMode) {
        val transparentActive = mode.isTransparentPassthrough && postProcessingSupported
        val desiredFlags = CameraPassthroughPolicy.resolveSwapChainFlags(
            transparentPassthrough = mode.isTransparentPassthrough,
            translucentBlendSupported = postProcessingSupported,
        )
        val swapChainFlagsChanged = appliedWindowSwapChainFlags != desiredFlags
        if (appliedStudioBackdrop == mode && appliedTransparentPassthrough == transparentActive && !swapChainFlagsChanged) {
            return
        }
        appliedStudioBackdrop = mode
        appliedTransparentPassthrough = transparentActive

        if (transparentActive) {
            val prev = studioSkybox
            studioSkybox = null
            scene.skybox = null
            if (prev != null) engine.destroySkybox(prev)
            view.blendMode = View.BlendMode.TRANSLUCENT
            renderer.clearOptions = Renderer.ClearOptions().apply {
                clear = true
                clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
                discard = true
            }
        } else {
            view.blendMode = View.BlendMode.OPAQUE
            renderer.clearOptions = Renderer.ClearOptions().apply {
                clear = false
                clearColor = doubleArrayOf(0.0, 0.0, 0.0, 1.0)
                discard = true
            }
            if (mode.overridesWorldSky && !mode.isTransparentPassthrough) {
                val prev = studioSkybox
                val linearRgb = resolveStudioBackdropLinearColor(mode)
                val next = Skybox.Builder()
                    .color(linearRgb[0], linearRgb[1], linearRgb[2], 1f)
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

        if (swapChainFlagsChanged) {
            val holder = attachedSurface?.holder
            if (holder != null && holder.surface.isValid && swapChainCoordinator.windowSwapChain != null) {
                val _ = swapChainCoordinator.onSurfaceCreated {
                    engine.createSwapChain(holder.surface, desiredFlags)
                }
                appliedWindowSwapChainFlags = desiredFlags
            }
        }
    }

    /**
     * Synchronize the client-only studio portrait light: one Filament point
     * light placed in camera space (key/fill/front/overhead), resolved by
     * [StudioLight] with the thermal intensity cap. The entity is local
     * render state only — never sent to the grid — and is destroyed as soon
     * as the light is disabled or resolves to nothing.
     */
    private fun syncStudioLight(state: StudioLightState, pose: CameraPose) {
        val resolved = StudioLight.resolve(
            state = state,
            eye = pose.eye,
            forward = pose.center - pose.eye,
            up = pose.up,
            thermalThrottling = appliedThermalTier != ThermalHeadroomTier.NORMAL,
        )
        _studioLightThermalCapActive.value = resolved?.thermallyCapped == true
        if (resolved == null) {
            studioLightEntity?.let { entity ->
                scene.remove(entity)
                lm.destroy(entity)
                engine.destroyEntity(entity)
                EntityManager.get().destroy(entity)
            }
            studioLightEntity = null
            return
        }
        var entity = studioLightEntity
        if (entity == null) {
            entity = EntityManager.get().create()
            LightManager.Builder(LightManager.Type.POINT)
                .position(resolved.position.x, resolved.position.y, resolved.position.z)
                .color(resolved.colorR, resolved.colorG, resolved.colorB)
                .intensityCandela(resolved.intensityCandela)
                .falloff(resolved.falloffMeters)
                .castShadows(false)
                .build(engine, entity)
            scene.addEntity(entity)
            studioLightEntity = entity
            return
        }
        val instance = lm.getInstance(entity)
        if (instance != 0) {
            lm.setPosition(instance, resolved.position.x, resolved.position.y, resolved.position.z)
            lm.setColor(instance, resolved.colorR, resolved.colorG, resolved.colorB)
            lm.setIntensityCandela(instance, resolved.intensityCandela)
            lm.setFalloff(instance, resolved.falloffMeters)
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
        appliedCameraExposurePlan = plan
    }

    /**
     * Push live Depth of Field focal distance updates directly to Filament's [Camera] when the
     * distance changes beyond [CinematicLook.DOF_FOCUS_UPDATE_THRESHOLD_METERS], decoupled from
     * [ColorGrading] LUT rebuild checks so continuous zoom/orbit stays interactive.
     */
    private fun syncLiveDofFocusDistance(targetFocusDistanceMeters: Float) {
        if (!appliedDofEnabled) return
        if (!CinematicLook.shouldUpdateLiveDofFocusDistance(appliedDofFocusDistanceMeters, targetFocusDistanceMeters)) {
            return
        }
        appliedDofFocusDistanceMeters = targetFocusDistanceMeters
        _liveDofFocusDistanceMeters.value = targetFocusDistanceMeters
        camera.setFocusDistance(targetFocusDistanceMeters)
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
        val effectiveFocusDistance = if (grade.dofEnabled && !capOptionalPostFx) {
            val cameraTargetDistance = CinematicLook.computeAutoFocusDistanceMeters(
                pose = lastCameraPose,
                fallbackMeters = grade.dofFocusDistanceMeters,
            )
            CinematicLook.resolveLiveDofFocusDistanceMeters(
                grade = grade,
                cameraTargetDistanceMeters = cameraTargetDistance,
            )
        } else {
            grade.dofFocusDistanceMeters
        }
        val plan = FilamentRenderPolicy.resolvePostProcess(
            glowOn = glowOn && !capOptionalPostFx,
            auroraSettings = auroraSettings,
            auroraFrame = latestAuroraFrame,
            filter = renderDebugFilter,
            powerPolicy = powerPolicy,
            toneMapper = grade.toneMapper,
            bloomAnamorphism = grade.bloomAnamorphism,
            bloomLensFlare = grade.bloomLensFlare,
        )
        val telemetry = displayPowerMonitor.telemetry.value
        val powerState = telemetry.powerState
        val colorGradingProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = grade.colorGradingActive,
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
            postProcessingActive = postProcessingSupported,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.conserveMode,
            deviceTier = deviceTier,
            gpuOverloaded = powerPolicy.gpuOverloaded,
            fxaaSupported = postProcessingSupported,
            postProcessingSupported = postProcessingSupported,
        ).requiresPostProcessing
        val postRequiredByPasses = (plan.bloomEnabled && plan.postProcessingEnabled) || grade.active || qualityRequiresPost
        val dofPlan = FilamentRenderPolicy.resolveDepthOfField(
            requestedEnabled = grade.dofEnabled && postRequiredByPasses,
            deviceTier = deviceTier,
            thermalThrottling = appliedThermalTier != ThermalHeadroomTier.NORMAL,
            capOptionalPostFx = capOptionalPostFx,
            powerPolicy = powerPolicy,
            cocScale = grade.dofCocScale,
        )
        val vignettePlan = FilamentRenderPolicy.resolveVignette(
            enabled = grade.vignetteEnabled,
            midPoint = grade.vignetteMidPoint,
            roundness = grade.vignetteRoundness,
            feather = grade.vignetteFeather,
        )
        val pendingUltraPromotion =
            appliedColorGradingKey != null &&
                appliedColorGradingKey?.lutQuality != colorGradingProfile.lutQuality
        if (
            !pendingUltraPromotion &&
            appliedPostProcessPlan == plan &&
            appliedCinematicGrade == grade &&
            appliedColorGradingProfile == colorGradingProfile &&
            appliedQualityPostRequiresPost == qualityRequiresPost &&
            appliedPostFxCapped == capOptionalPostFx &&
            appliedDofPlan == dofPlan &&
            appliedVignettePlan == vignettePlan
        ) {
            if (!capOptionalPostFx) {
                syncLiveDofFocusDistance(effectiveFocusDistance)
            }
            return
        }
        val prevColorGradingProfile = appliedColorGradingProfile
        val prevQualityRequiresPost = appliedQualityPostRequiresPost
        val prevBloomEnabled = appliedBloomEnabled
        val prevViewDithering = appliedViewDithering

        val bloomDirty = appliedPostProcessPlan != plan
        if (bloomDirty) {
            appliedPostProcessPlan = plan
            val bloom = View.BloomOptions()
            if (plan.bloomEnabled && plan.postProcessingEnabled) {
                bloom.enabled = true
                bloom.strength = plan.bloomStrength
                bloom.resolution = plan.bloomResolution
                bloom.levels = plan.bloomLevels
                bloom.threshold = plan.bloomThreshold
                bloom.highlight = plan.bloomHighlightClamp
                // Filament 1.82.0 Android Java View.BloomOptions does not yet bridge C++ BloomOptions::anamorphism;
                // plan.bloomAnamorphism remains resolved and clamped in FilamentPostProcessPlan for future JNI exposure.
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
        }

        val dofEnabled = dofPlan.enabled
        val dofOptionsDirty = !appliedDofInitialized || appliedDofPlan != dofPlan
        if (dofOptionsDirty) {
            val dof = View.DepthOfFieldOptions()
            dof.enabled = dofPlan.enabled
            dof.cocScale = dofPlan.cocScale
            dof.filter = when (dofPlan.filter) {
                FilamentDofFilter.NONE -> View.DepthOfFieldOptions.Filter.NONE
                FilamentDofFilter.MEDIAN -> View.DepthOfFieldOptions.Filter.MEDIAN
            }
            dof.nativeResolution = dofPlan.nativeResolution
            dof.foregroundRingCount = dofPlan.foregroundRingCount
            dof.backgroundRingCount = dofPlan.backgroundRingCount
            dof.fastGatherRingCount = dofPlan.fastGatherRingCount
            dof.maxForegroundCOC = dofPlan.maxForegroundCoc
            dof.maxBackgroundCOC = dofPlan.maxBackgroundCoc
            appliedDofEnabled = dof.enabled
            appliedDofPlan = dofPlan
            appliedDofInitialized = true
            syncCameraExposure()
            if (dof.enabled) {
                appliedDofFocusDistanceMeters = effectiveFocusDistance
                _liveDofFocusDistanceMeters.value = effectiveFocusDistance
                camera.setFocusDistance(effectiveFocusDistance)
            }
            view.setDepthOfFieldOptions(dof)
        } else if (dofEnabled) {
            syncLiveDofFocusDistance(effectiveFocusDistance)
        }

        if (appliedVignettePlan != vignettePlan) {
            val vignette = View.VignetteOptions()
            vignette.enabled = vignettePlan.enabled
            vignette.midPoint = vignettePlan.midPoint
            vignette.roundness = vignettePlan.roundness
            vignette.feather = vignettePlan.feather
            vignette.color = floatArrayOf(
                vignettePlan.colorR,
                vignettePlan.colorG,
                vignettePlan.colorB,
                vignettePlan.colorA,
            )
            view.setVignetteOptions(vignette)
            appliedVignettePlan = vignettePlan
        }

        val nowNanos = System.nanoTime()
        val previousColorGradingKey = appliedColorGradingKey
        val candidateColorGradingKey = WorldRenderOptimization.buildColorGradingKey(
            grade = grade,
            lutQuality = colorGradingProfile.lutQuality,
            wideColorGamutEnabled = colorGradingProfile.wideColorGamutEnabled,
        )
        if (previousColorGradingKey != null && !previousColorGradingKey.hasSameGradingInputs(candidateColorGradingKey)) {
            lastColorGradingInputChangeNanos = nowNanos
        }
        val effectiveLutQuality = WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
            requestedLutQuality = colorGradingProfile.lutQuality,
            hasAppliedColorGrading = previousColorGradingKey != null,
            nowNanos = nowNanos,
            lastGradingInputChangeNanos = lastColorGradingInputChangeNanos,
        )
        val targetColorGradingKey = candidateColorGradingKey.copy(lutQuality = effectiveLutQuality)
        val effectiveColorGradingProfile = if (effectiveLutQuality == colorGradingProfile.lutQuality) {
            colorGradingProfile
        } else {
            colorGradingProfile.copy(lutQuality = effectiveLutQuality)
        }
        if (previousColorGradingKey != targetColorGradingKey) {
            val oldGrading = appliedColorGrading
            val toneMapper: ToneMapper = when (grade.toneMapper) {
                ToneMapperCurve.LINEAR -> ToneMapper.Linear()
                ToneMapperCurve.ACES -> ToneMapper.ACES()
                ToneMapperCurve.FILMIC -> ToneMapper.Filmic()
                ToneMapperCurve.AGX -> ToneMapper.Agx(ToneMapper.Agx.AgxLook.NONE)
                ToneMapperCurve.AGX_PUNCHY -> ToneMapper.Agx(ToneMapper.Agx.AgxLook.PUNCHY)
                ToneMapperCurve.AGX_GOLDEN -> ToneMapper.Agx(ToneMapper.Agx.AgxLook.GOLDEN)
                ToneMapperCurve.PBR_NEUTRAL -> ToneMapper.PBRNeutral()
                ToneMapperCurve.NEUTRAL -> ToneMapper.Generic()
            }
            val threeWay = CinematicLook.threeWayWeights(grade)
            val lutQuality = when (effectiveLutQuality) {
                ColorGradingLutQuality.MEDIUM -> ColorGrading.QualityLevel.MEDIUM
                ColorGradingLutQuality.HIGH -> ColorGrading.QualityLevel.HIGH
                ColorGradingLutQuality.ULTRA -> ColorGrading.QualityLevel.ULTRA
            }
            val newGrading = ColorGrading.Builder()
                .quality(lutQuality)
                .gamutMapping(true)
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
            appliedColorGradingKey = targetColorGradingKey
            if (effectiveLutQuality == colorGradingProfile.lutQuality) {
                lastColorGradingInputChangeNanos = null
            }
            if (oldGrading != null) {
                engine.destroyColorGrading(oldGrading)
            }
        }

        val resolvedDithering = WorldRenderOptimization.resolveViewDithering(
            viewQualityDithering = tierPolicy.dithering,
            colorGradingTemporalDitheringEnabled = effectiveColorGradingProfile.temporalDitheringEnabled,
        )
        if (appliedViewDithering != resolvedDithering) {
            view.dithering = when (resolvedDithering) {
                FilamentDithering.TEMPORAL -> View.Dithering.TEMPORAL
                FilamentDithering.NONE -> View.Dithering.NONE
            }
            appliedViewDithering = resolvedDithering
        }

        appliedCinematicGrade = grade
        appliedColorGradingProfile = effectiveColorGradingProfile
        appliedQualityPostRequiresPost = qualityRequiresPost
        appliedPostFxCapped = capOptionalPostFx

        val filamentViewRequiresPost =
            view.dynamicResolutionOptions.enabled ||
                antiAliasingMode != AntiAliasingMode.NONE ||
                resolvedDithering == FilamentDithering.TEMPORAL
        val targetPostProcessingEnabled = WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
            bloomEnabled = plan.bloomEnabled && plan.postProcessingEnabled,
            colorGradingActive = grade.colorGradingActive || grade.toneMapper != ToneMapperCurve.LINEAR,
            dofEnabled = dofEnabled,
            taaOrSsrRequired = qualityRequiresPost,
            filamentViewRequiresPostProcessing = filamentViewRequiresPost,
            linearOutputRequiresSrgbEncode = true,
            postProcessingSupported = postProcessingSupported,
        )
        if (appliedPostProcessingEnabled != targetPostProcessingEnabled) {
            view.isPostProcessingEnabled = targetPostProcessingEnabled
            appliedPostProcessingEnabled = targetPostProcessingEnabled
        }
        if (
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = prevColorGradingProfile,
                nextColorGradingProfile = effectiveColorGradingProfile,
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
     * active [GraphicsPreset], [deviceTier], Battery Saver toggle, conserve/GPU-overload load
     * policy, and thermal headroom tier, rebinding terrain detail slots and water normal maps
     * whenever the anisotropy level changes.
     */
    private fun syncAnisotropy() {
        val powerPolicy = currentPowerLoadPolicy()
        val preset = currentGraphicsPreset()
        val targetAnisotropy = WorldRenderOptimization.resolveAnisotropyLevel(
            preset = preset,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalTier = appliedThermalTier,
            thermalThrottling = powerPolicy.thermalThrottling,
            deviceTier = deviceTier,
            conserveMode = powerPolicy.conserveMode,
            gpuOverloaded = powerPolicy.gpuOverloaded,
        )
        // Publish #651: anisotropic sampling is per-fragment software work
        // on SwiftShader/llvmpipe; the preset's 4-8x taps over terrain/water
        // at grazing angles are a frame-time multiplier there. Off where
        // post-processing cannot run; real GPUs keep the preset level.
        val effectiveAnisotropy = if (postProcessingSupported) {
            targetAnisotropy
        } else {
            WorldRenderOptimization.MIN_ANISOTROPY_LEVEL
        }
        if (materials.setAnisotropy(effectiveAnisotropy)) {
            terrain.rebindDetailSamplers()
            environmentRenderer.rebindWaterSamplers()
            waterPrimRenderer.rebindWaterSamplers()
        }
    }

    /**
     * Dirty-tracked synchronization of Filament 1.81.1 anti-aliasing (`FXAA`/`TAA`/`MSAA`),
     * temporal dithering, shadow filtering (`PCF`/`PCSS` + `SoftShadowOptions`), Screen-Space
     * Ambient Occlusion (`AmbientOcclusionOptions`), and Screen-Space Reflections
     * (`ScreenSpaceReflectionsOptions`), respecting Battery Saver, GPU load step-down, and
     * thermal throttling.
     */
    private fun syncQualityPostOptions() {
        syncAnisotropy()
        val powerPolicy = currentPowerLoadPolicy()
        val effectiveTier = currentGraphicsPreset().level
        val motionVectorsSupported = engine.activeFeatureLevel >= Engine.FeatureLevel.FEATURE_LEVEL_1
        val sunBudget = currentBudget
        val sunGpuOverloaded = powerPolicy.gpuOverloaded || sunBudget.sunCascadeReduction > 0
        val sunCascades = FilamentRenderPolicy.resolveSunCascadeCount(
            shadowDetail = effectiveShadowDetail,
            gpuOverloaded = framePacing.isGpuOverloaded,
            batterySaver = powerPolicy.batterySaverEnabled,
            cascadeReduction = sunBudget.sunCascadeReduction,
            deviceTier = deviceTier,
        )
        val directionalContactShadowsActive = FilamentRenderPolicy.resolveSunContactShadowsEnabled(
            shadowDetail = effectiveShadowDetail,
            sunShadowsActive = sunShadowsEnabled(effectiveShadowDetail) && sunCascades > 0,
            gpuOverloaded = sunGpuOverloaded,
            batterySaver = powerPolicy.batterySaverEnabled,
            deviceTier = deviceTier,
        )
        val viewQuality = FilamentRenderPolicy.resolveViewQuality(
            presetLevel = effectiveTier,
            dynamicSkyIbl = dynamicSkyIbl,
            deviceTier = deviceTier,
            powerPolicy = powerPolicy,
            dynamicResolutionActive = appliedDynamicResolutionEnabled,
            fsrUpscalingActive = appliedDynamicResolutionFsrActive,
            motionVectorsSupported = motionVectorsSupported,
            directionalContactShadowsActive = directionalContactShadowsActive,
        )
        val profile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = antiAliasingMode,
            ssaoQuality = ssaoQuality,
            ssrEnabled = ssrEnabled,
            dynamicSkyIbl = dynamicSkyIbl,
            postProcessingActive = postProcessingSupported,
            batterySaverEnabled = powerPolicy.batterySaverEnabled,
            thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.conserveMode,
            dynamicResolutionActive = appliedDynamicResolutionEnabled,
            fsrUpscalingActive = appliedDynamicResolutionFsrActive,
            bloomEnabled = appliedBloomEnabled,
            deviceTier = deviceTier,
            gpuOverloaded = powerPolicy.gpuOverloaded,
            presetLevel = effectiveTier,
            motionVectorsSupported = motionVectorsSupported,
            stereoActive = stereoPreviewEnabled,
            fxaaSupported = postProcessingSupported,
            postProcessingSupported = postProcessingSupported,
            directionalContactShadowsActive = directionalContactShadowsActive,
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
            val appliedSsao = appliedResolvedSsaoOptions
            if (appliedSsao != null && appliedSsao.enabled && appliedSsao.ssctEnabled) {
                val candidateDirection = resolveSsctLightDirection(lighting.lightDir)
                if (shouldUpdateSsctLightDirection(appliedSsctLightDirection, candidateDirection)) {
                    applyAmbientOcclusionOptions(appliedSsao, candidateDirection)
                }
            }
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
        // Publish #651: with post-processing off there is no HDR chain to
        // feed, and a float color buffer is per-pixel software conversion
        // work on SwiftShader/llvmpipe. LOW there; real GPUs unchanged.
        if (!postProcessingSupported) {
            renderQuality.hdrColorBuffer = View.QualityLevel.LOW
        }
        view.renderQuality = renderQuality

        view.dithering = if (!postProcessingSupported) {
            View.Dithering.NONE
        } else {
            when (resolvedDithering) {
                FilamentDithering.TEMPORAL -> View.Dithering.TEMPORAL
                FilamentDithering.NONE -> View.Dithering.NONE
            }
        }
        view.shadowType = when {
            !shadowsSupported -> View.ShadowType.PCF
            viewQuality.shadowType == FilamentShadowType.PCSS -> View.ShadowType.PCSS
            else -> View.ShadowType.PCF
        }
        viewQuality.softShadowOptions?.let { soft ->
            val softOptions = View.SoftShadowOptions()
            softOptions.penumbraScale = soft.penumbraScale
            softOptions.penumbraRatioScale = soft.penumbraRatioScale
            softOptions.maxPenumbraRatio = soft.maxPenumbraRatio
            softOptions.maxSearchRadius = soft.maxSearchRadius
            view.softShadowOptions = softOptions
        }

        val resolvedAa = resolveWorldViewAntiAliasing(
            profile = profile,
            powerPolicy = powerPolicy,
            deviceTier = deviceTier,
        )
        view.antiAliasing = if (resolvedAa.fxaaEnabled) View.AntiAliasing.FXAA else View.AntiAliasing.NONE

        if (FilamentRenderPolicy.shouldUpdateTaaOptions(appliedResolvedTaaOptions, resolvedAa.taaPlan)) {
            appliedResolvedTaaOptions = resolvedAa.taaPlan
            applyTemporalAntiAliasingOptions(resolvedAa.taaPlan)
        }

        val motionVectors = View.MotionVectorsOptions()
        motionVectors.enabled = resolvedAa.taaMotionVectorsEnabled
        view.motionVectorsOptions = motionVectors

        val msaa = View.MultiSampleAntiAliasingOptions()
        msaa.enabled = resolvedAa.msaaEnabled
        msaa.sampleCount = resolvedAa.msaaSampleCount
        view.multiSampleAntiAliasingOptions = msaa

        val resolvedSsao = resolveWorldViewSsaoOptions(
            viewQuality = viewQuality,
            profile = profile,
            powerPolicy = powerPolicy,
            deviceTier = deviceTier,
            directionalContactShadowsActive = directionalContactShadowsActive,
        )
        appliedResolvedSsaoOptions = resolvedSsao
        applyAmbientOcclusionOptions(resolvedSsao)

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
        syncRefractionGuardBand(profile.guardBandEnabled)

        terrain.setTriplanarEnabled(profile.terrainTriplanarEnabled)
    }

    private fun applyTemporalAntiAliasingOptions(plan: FilamentTaaQualityPlan) {
        val taa = View.TemporalAntiAliasingOptions()
        taa.enabled = plan.enabled
        taa.feedback = plan.feedback
        // Filament 1.81.1 exposes TemporalAntiAliasingOptions.upscaling as a float factor
        // (1.0f = off, > 1.0f = active TAA upscaling).
        taa.upscaling = plan.upscaling
        taa.preventFlickering = plan.preventFlickering
        taa.boxType = plan.boxType.toFilamentBoxType()
        taa.varianceGamma = plan.varianceGamma
        taa.depthDisocclusion = plan.depthDisocclusion
        taa.sharpness = plan.sharpness
        view.temporalAntiAliasingOptions = taa
    }

    private fun applyAmbientOcclusionOptions(
        resolvedSsao: ResolvedWorldViewSsaoOptions,
        ssctLightDirection: FloatArray? = null,
    ) {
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
                val resolvedDirection = ssctLightDirection ?: resolveSsctLightDirection(lighting.lightDir)
                ao.ssctLightConeRad = resolvedSsao.ssctLightConeRad
                ao.ssctShadowDistance = resolvedSsao.ssctShadowDistance
                ao.ssctContactDistanceMax = resolvedSsao.ssctContactDistanceMax
                ao.ssctIntensity = resolvedSsao.ssctIntensity
                ao.ssctDepthBias = resolvedSsao.ssctDepthBias
                ao.ssctDepthSlopeBias = resolvedSsao.ssctDepthSlopeBias
                ao.ssctSampleCount = resolvedSsao.ssctSampleCount
                ao.ssctRayCount = resolvedSsao.ssctRayCount
                ao.ssctLightDirection = resolvedDirection
                appliedSsctLightDirection = resolvedDirection
            } else {
                appliedSsctLightDirection = null
            }
        } else {
            ao.upsampling = View.QualityLevel.LOW
            ao.bentNormals = false
            ao.ssctEnabled = false
            appliedSsctLightDirection = null
        }
        view.ambientOcclusionOptions = ao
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
        val effectiveMaxParticles = if (griefPanicShieldActive) 0 else effectsBudget.maxParticles
        val activeCubemap = activeFrameCubemapToken.pose
        val particleEye = activeCubemap?.eye ?: Vec3(camPos[0], camPos[1], camPos[2])
        val groups = particleStepCoordinator.step(
            dt = dt,
            scene = session.scene,
            camX = particleEye.x,
            camY = particleEye.y,
            camZ = particleEye.z,
            drawDistanceMeters = drawDistanceMeters,
            filter = renderDebugFilter,
            isMouselook = cameraRig.mode == CameraMode.MOUSELOOK,
            maxParticles = effectiveMaxParticles,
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
            griefGuard = griefGuard,
        ).groups
        val l = FloatArray(3)
        val u = FloatArray(3)
        if (activeCubemap != null) {
            CubemapCaptureCoordinator.computeBillboardBasis(activeCubemap, l, u)
        } else {
            camera.getLeftVector(l)
            camera.getUpVector(u)
        }
        var total = 0
        val particleLimits = resolveFilamentParticleBufferLimits(deviceTier)
        val effectiveParticleDepth = resolveEffectiveParticleDepthTexture(activeParticleSceneDepthTexture)
        computeParticleSceneIrradiance(lighting.ambient, lighting.lightColor, particleSceneIrradiance)
        val irrR = particleSceneIrradiance[0]
        val irrG = particleSceneIrradiance[1]
        val irrB = particleSceneIrradiance[2]
        // One batch per (texture, additive) pair; evict inactive empty batches if capacity is reached.
        for (key in groups.keys) {
            if (key in particleBatches) continue
            if (particleBatches.size >= particleLimits.maxBatches) {
                val inactiveKey = particleBatches.keys.firstOrNull { it !in groups.keys } ?: break
                particleBatches.remove(inactiveKey)?.let { (batch, mi) ->
                    batch.destroy()
                    engine.destroyMaterialInstance(mi)
                }
                particleTextureApplied.remove(inactiveKey)
                particleBatchDepthTextures.remove(inactiveKey)
                if (particleBatchTextures.remove(inactiveKey) != null) {
                    gpuTextures.touch(inactiveKey.first)
                }
            }
            val mi = (if (key.second) materials.particleAdd else materials.particle).createInstance()
            mi.setParameter("uUseTexture", 0f)
            mi.setParameter("uTexture", materials.white, materials.sampler)
            mi.setParameter("uDepthNear", CAMERA_NEAR)
            mi.setParameter("uDepthFar", CAMERA_FAR)
            mi.setParameter("uSoftFadeDistance", ParticleBatch.DEFAULT_SOFT_FADE_DISTANCE_METERS)
            applyParticleDepthBinding(key, mi, effectiveParticleDepth, force = true)
            particleBatches[key] = ParticleBatch(engine, scene, mi, capacity = particleLimits.batchCapacity) to mi
        }
        if (groups.isNotEmpty()) {
            sharedPool.pumpAsyncStreams(textureFetcherRef)
            gpuTextures.drainPriorityQueueAndCollectUploaded(currentBudget.maxUploadsPerFrame)
        }
        for ((key, pair) in particleBatches) {
            applyParticleDepthBinding(key, pair.second, effectiveParticleDepth)
            val sprites = groups[key].orEmpty()
            val isInvisibleTex = AvatarTextureSlots.isInvisibleTexture(key.first)
            if (isInvisibleTex) {
                pair.first.update(emptyList(), -l[0], -l[1], -l[2], u[0], u[1], u[2], particleEye.x, particleEye.y, particleEye.z)
                continue
            }
            val needsTexture = key.first != FaceAppearance.NULL_ID && key.first != FaceAppearance.BLANK_ID
            // Use the particle's texture once it is available; suppress rendering while downloading
            // so pending particle emitters never draw as opaque white placeholder squares.
            if (needsTexture && key !in particleTextureApplied) {
                val tex = gpuTextures.get(
                    key.first,
                    targetMaxDimension = 256,
                    colorSpace = TextureColorSpace.SRGB,
                )
                if (tex != null) {
                    pair.second.setParameter(
                        "uUseTexture",
                        TextureRebindLogic.resolveLitColorUseFlag(
                            hasTexture = true,
                            requiresShaderSrgbDecode = tex.requiresShaderSrgbDecode,
                        ),
                    )
                    pair.second.setParameter("uTexture", tex.texture, materials.sampler)
                    particleTextureApplied += key
                    particleBatchTextures[key] = tex.texture
                } else if (sprites.isNotEmpty()) {
                    gpuTextures.enqueuePriority(
                        key.first,
                        PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                        0f,
                        targetMaxDimension = 256,
                        highPriority = false,
                        colorSpace = TextureColorSpace.SRGB,
                    )
                }
            }
            val readyToDraw = FilamentRenderPolicy.shouldRenderParticleBatch(
                hasRequestedTexture = needsTexture,
                textureResident = key in particleTextureApplied,
            )
            val drawnSprites = if (readyToDraw) sprites else emptyList()
            total += pair.first.update(
                drawnSprites,
                -l[0],
                -l[1],
                -l[2],
                u[0],
                u[1],
                u[2],
                particleEye.x,
                particleEye.y,
                particleEye.z,
                irradianceR = irrR,
                irradianceG = irrG,
                irradianceB = irrB,
            )
        }
        stats = stats.copy(particles = total)
    }

    private fun destroyParticleBatches(touchTextures: Boolean = true) {
        if (touchTextures) {
            for (key in particleBatchTextures.keys) {
                gpuTextures.touch(key.first)
            }
        }
        for ((batch, mi) in particleBatches.values) {
            batch.destroy()
            engine.destroyMaterialInstance(mi)
        }
        particleBatches.clear()
        particleTextureApplied.clear()
        particleBatchTextures.clear()
        particleBatchDepthTextures.clear()
    }

    private fun rebindParticleBatchTexture(
        oldTexture: Texture,
        replacement: Texture?,
        replacementRequiresShaderSrgbDecode: Boolean = false,
    ) {
        val it = particleBatchTextures.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value !== oldTexture) continue
            val pair = particleBatches[entry.key]
            if (pair != null) {
                if (replacement != null) {
                    pair.second.setParameter(
                        "uUseTexture",
                        TextureRebindLogic.resolveLitColorUseFlag(
                            hasTexture = true,
                            requiresShaderSrgbDecode = replacementRequiresShaderSrgbDecode,
                        ),
                    )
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
            var drawnCleared = false
            for (i in d.faces.indices) {
                if (d.applied[i] == textureId) {
                    d.applied[i] = null
                    d.appliedPreview[i] = false
                    d.pbrFp[i] = Int.MIN_VALUE
                    drawnCleared = true
                }
                if (d.appliedNormal[i] == textureId) {
                    d.appliedNormal[i] = null
                    d.appliedPbrPreview[i] = false
                    drawnCleared = true
                }
                if (d.appliedLuminanceBump[i] == textureId) {
                    d.appliedLuminanceBump[i] = null
                    d.appliedLuminanceBumpUsage[i] = null
                    drawnCleared = true
                }
                if (d.appliedMr[i] == textureId) {
                    d.appliedMr[i] = null
                    d.appliedPbrPreview[i] = false
                    drawnCleared = true
                }
                if (d.appliedOcclusion[i] == textureId) {
                    d.appliedOcclusion[i] = null
                    d.appliedPbrPreview[i] = false
                    drawnCleared = true
                }
                if (d.appliedEmissive[i] == textureId) {
                    d.appliedEmissive[i] = null
                    d.appliedPbrPreview[i] = false
                    drawnCleared = true
                }
            }
            if (drawnCleared) {
                d.staticSingletonSynced = false
                anyCleared = true
            }
        }
        hudRenderer.invalidateAppliedTexture(textureId)
        val invalidatedStatic = preparedStaticCandidateCache.markDirtyForTexture(textureId)
        if (invalidatedStatic > 0 || staticInstancePool.hasTexture(textureId)) {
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
            isCameraPassthroughActive = {
                cinematicLook.studioBackdrop.isTransparentPassthrough && postProcessingSupported
            },
            onPassthroughDrag = { panDx, panDy, viewHeight ->
                val yawDeltaRad = -panDx * 0.006f
                val verticalScale = (cameraRig.distance * 0.55f / viewHeight.coerceAtLeast(1)).coerceIn(0.0008f, 0.01f)
                val verticalDeltaMeters = panDy * verticalScale
                cameraRig.adjustPassthroughFraming(
                    deltaYawRad = yawDeltaRad,
                    deltaVerticalMeters = verticalDeltaMeters,
                )
            },
            onPassthroughPinch = { pinchRatio ->
                cameraRig.scalePassthroughSubject(pinchRatio)
            },
            onPassthroughRecenterTap = {
                cameraRig.recenterPassthroughFraming()
                onCameraPassthroughRecenter?.invoke()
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
            gpuTextureBytes = gpuTextures.textureBytesUsed,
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

    private fun detachLocalProbeFromIbl() {
        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = activeLocalProbeTexture != null || activeLocalProbeSh != null,
            dynamicSkyIbl = dynamicSkyIbl,
            iblInstalled = ibl.installed,
            clearActiveLocalProbe = {
                activeLocalProbeTexture = null
                activeLocalProbeSh = null
            },
            restoreOutdoorReflections = {
                if (ibl.updateReflections(engine, scene, reflections.reflections, shOverride = null)) {
                    stats = stats.copy(iblRebuilds = ibl.rebuilds)
                }
            },
            destroyIndirectLight = {
                ibl.destroy(engine, scene)
            },
        )
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val tier = pendingTrim.consumeTier() ?: return
        val aggressive = tier.isAggressive
        destroyCategoryBeaconResources()
        destroyParticleBatches()
        weatherRenderer.destroy()
        gpuTextures.trimMemory(tier, protectActiveFrame = !fromStoppedHandler && started)
        if (shouldClearLegacyBumpLuminanceCacheOnTrim(tier)) {
            legacyBumpCache.clearLuminanceCache()
        }
        terrain.trimMemory(tier)
        materials.trimCaches(aggressive)
        preparedStaticCandidateCache.clear()
        geometryWorker.trimMemory(aggressive)
        Geometry.releaseScratchBuffers()
        clearReadyFlexGeometry()
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        primCache.trim(aggressive, activeFaces)
        foliageCache.trim(aggressive, activeFaces)
        meshCache.trim(aggressive, activeFaces)
        riggedMeshCache.trim(aggressive, activeFaces)
        sculptCache.trim(aggressive, activeFaces)
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        foliageCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
        if (aggressive) {
            val recorder = videoRecorder
            if (recorder != null) {
                disarmArmedReplayOnMemoryTrim(
                    tier = tier,
                    currentState = recorder.state.value.state,
                    disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
                )
            }
            avatarRenderer.trimBoneStagingBuffers()
            pickingSupport.clearSculptFaceCache()
            view.isShadowingEnabled = false
            sunShadowsDirty = true
            stats = stats.copy(sunShadowsActive = false)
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
                hasActiveLocalProbe = activeLocalProbeTexture != null || activeLocalProbeSh != null || (!dynamicSkyIbl && ibl.installed),
                restoreOutdoorReflections = { detachLocalProbeFromIbl() },
                hasAllocatedLocalProbeTargets = localProbeCapturePass.hasAllocatedTargets,
                releaseLocalProbeTargets = {
                    materials.unbindLocalBoxProbeToWhiteCubemap()
                    localProbeCapturePass.releaseTargets(
                        onBeforeRetire = { materials.unbindLocalBoxProbeToWhiteCubemap() },
                    )
                },
            )
        }
        if (fromStoppedHandler) {
            val _ = flushStoppedTrimTexturesBounded(
                timeoutNanos = STOPPED_TRIM_FLUSH_TIMEOUT_NS,
                flushAndWait = { ns -> engine.flushAndWait(ns) },
                flushAllTextures = { textureDestroyer.flushAll() },
                onTimeout = { waitedNanos ->
                    android.util.Log.w(
                        "WorldRenderer",
                        "Filament engine.flushAndWait($waitedNanos ns) timed out during stopped memory trim; deferring textureDestroyer.flushAll()",
                    )
                },
            )
        }
        refreshGpuMemoryStatsAfterTrim()
    }

    private fun refreshGpuMemoryStatsAfterTrim() {
        val textureBytes = gpuTextures.textureBytesUsed + gpuTextures.mediaTextureBytesUsed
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
        stats = stats.copy(
            vramUsedMb = snap.trackedGpuMemoryMb,
            textureMemoryMb = snap.textureMemoryMb,
            geometryMemoryMb = snap.geometryMemoryMb,
            shadowBufferMemoryMb = snap.shadowBufferMemoryMb,
            trackedGpuMemoryMb = snap.trackedGpuMemoryMb,
        )
    }

    internal fun drainPendingDeviceTier() {
        val nextTier = pendingDeviceTier.consume() ?: return
        if (nextTier == deviceTier) return
        val previousTier = deviceTier
        val previousEffectiveArc = effectiveMaxAvatarComplexity()
        deviceTier = nextTier
        if (shouldClearLegacyBumpLuminanceCacheOnDeviceTierChange(previousTier, nextTier)) {
            legacyBumpCache.clearLuminanceCache()
        }
        destroyParticleBatches()
        weatherRenderer.destroy()
        weatherRenderer.updateDeviceTier(nextTier)
        gpuTextures.updateDeviceTier(nextTier)
        val tierResult = framePacing.updateDeviceTier(nextTier)
        lastEffectiveMaxAvatarComplexity = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = previousEffectiveArc,
            userMaxAvatarComplexity = avatarRenderer.maxAvatarComplexity,
            avatarComplexityScale = currentBudget.avatarComplexityScale,
            deviceTier = nextTier,
        ) {
            forceSync = true
        }
        if (!currentBudget.predictivePreloadsAllowed) {
            predictivePreloadCoordinator.clearAll()
        }
        materials.updateDeviceTier(nextTier)
        terrain.updateDeviceTier(nextTier, effectiveTerrainMaxTextureDimension())
        val tierBudget = recomputeMemoryBudgetForDeviceTier(lastResolvedBudget, nextTier)
        applyResolvedBudgetOnRenderThread(tierBudget)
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
        staticInstancePool.destroyAll()
        lightSyncGate.invalidate()
        forceSync = true
        val powerPolicy = currentPowerLoadPolicy()
        if (FilamentRenderPolicy.shouldReleaseRefractionTarget(effectiveShadowDetail, powerPolicy, nextTier)) {
            releaseRefractionTargets()
        }
        if (FilamentRenderPolicy.shouldReleaseLocalProbeTargets(effectiveDynamicSkyIbl, nextTier, powerPolicy)) {
            materials.unbindLocalBoxProbeToWhiteCubemap()
            detachLocalProbeFromIbl()
            if (localProbeCapturePass.hasAllocatedTargets) {
                localProbeCapturePass.releaseTargets(
                    onBeforeRetire = { materials.unbindLocalBoxProbeToWhiteCubemap() },
                )
            }
        }
        if (FilamentRenderPolicy.shouldReleasePlanarMirrorTarget(effectiveShadowDetail, nextTier, powerPolicy)) {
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
        val recorder = videoRecorder
        if (recorder != null) {
            disarmArmedReplayOnDeviceTierChange(
                nextTier = nextTier,
                currentState = recorder.state.value.state,
                recordBlockReason = { blockReason ->
                    _videoRecordingState.update { it.copy(lastBlockReason = blockReason) }
                },
                disarmReplay = { reason -> recorder.disarmReplayBuffer(reason) },
            )
        }
    }

    private fun drainPendingBudget() {
        val budget = pendingBudget.consume() ?: return
        val effectiveBudget = if (budget.deviceTier == deviceTier) {
            budget
        } else {
            recomputeMemoryBudgetForDeviceTier(budget, deviceTier)
        }
        applyResolvedBudgetOnRenderThread(effectiveBudget)
    }

    private fun applyResolvedBudgetOnRenderThread(budget: MemoryBudgetProfile) {
        lastResolvedBudget = budget
        gpuTextures.applyBudgetBytes(budget.gpuTextureBudgetBytes)
        val tierPolicy = RenderTierPolicy.forTier(deviceTier)
        materials.resizeCaches(
            maxUnlit = minOf(budget.maxUnlitMaterials, tierPolicy.maxUnlitMaterialInstances),
            maxLit = minOf(budget.maxLitMaterials, tierPolicy.maxLitMaterialInstances),
            maxLitMasked = minOf(budget.maxLitMaskedMaterials, tierPolicy.maxLitMaskedMaterialInstances),
            maxLitBlend = minOf(budget.maxLitBlendMaterials, tierPolicy.maxLitBlendMaterialInstances),
        )
        preparedStaticCandidateCache.clear()
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        resizeAndSweepGpuGeometryCaches(
            budget = budget,
            primCache = primCache,
            foliageCache = foliageCache,
            meshCache = meshCache,
            riggedMeshCache = riggedMeshCache,
            sculptCache = sculptCache,
            activeEntries = activeFaces,
        ) { it.destroy(engine) }
        geometryWorker.updateMaxReadyBytes(
            BackgroundGeometryWorker.readyBytesCeilingForPool(sharedPool.maxGeometryPoolBytes),
        )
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
            val _ = gpuTextures.evictLocalTextures()
        }
        while (true) {
            val id = pendingTextureEvictions.poll() ?: break
            val _ = gpuTextures.evictTexture(id)
        }
        val request = pendingGpuCacheFlush.consume() ?: return
        if (request.flushTextures) {
            preparedStaticCandidateCache.clear()
            predictivePreloadCoordinator.clearWarmQueue()
            gpuTextures.flushCachedTextures()
            if (legacyBumpCacheLazy.isInitialized()) {
                legacyBumpCache.clearLuminanceCache()
            }
            terrain.resetPbrCaches()
            terrain.updateDeviceTier(deviceTier, effectiveTerrainMaxTextureDimension())
        }
        if (request.flushMedia) {
            gpuTextures.clearMediaTextures()
        }
        if (request.flushGeometry) {
            geometryWorker.invalidate()
            clearReadyFlexGeometry()
            preparedStaticCandidateCache.clear()
            staticInstancePool.destroyAll()
            hudRenderer.clearAllSlots()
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
        geometryWorker.invalidate()
        clearReadyFlexGeometry()
        cachedHeightmapSnapshot = null
        cachedHeightmapSnapshotVersion = -1
        preparedStaticCandidateCache.clear()
        legacyBumpCache.clearLuminanceCache()
        materials.trimCaches(aggressive = true)
        terrain.trimMemory(aggressive = true)
        reclaimUnusedRetiredMaterials()
        val activeFaces = collectActiveGpuFaces()
        primCache.trim(aggressive = true, activeFaces = activeFaces)
        foliageCache.trim(aggressive = true, activeFaces = activeFaces)
        meshCache.trim(aggressive = true, activeFaces = activeFaces)
        riggedMeshCache.trim(aggressive = true, activeFaces = activeFaces)
        sculptCache.trim(aggressive = true, activeFaces = activeFaces)
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        foliageCache.sweepPending(activeFaces) { it.destroy(engine) }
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
        preparedStaticCandidateCache.forEachValue { cached ->
            active.addAll(cached.faces)
        }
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
            for (id in d.appliedOcclusion) if (id != null) active += id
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
            foliageCache.pendingRetirementCount == 0 &&
            meshCache.pendingRetirementCount == 0 &&
            riggedMeshCache.pendingRetirementCount == 0 &&
            sculptCache.pendingRetirementCount == 0
        ) {
            return
        }
        val activeFaces = collectActiveGpuFaces()
        primCache.sweepPending(activeFaces) { it.destroy(engine) }
        foliageCache.sweepPending(activeFaces) { it.destroy(engine) }
        meshCache.sweepPending(activeFaces) { it.destroy(engine) }
        riggedMeshCache.sweepPending(activeFaces) { it.destroy(engine) }
        sculptCache.sweepPending(activeFaces) { it.destroy(engine) }
    }

    private fun reclaimUnusedRetiredMaterials() {
        val activeNativeObjects = HashSet<Long>(drawn.size * 2)
        for (d in drawn.values) {
            WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(d.entity, d.blendEntity) { ent ->
                val ri = rm.getInstance(ent)
                if (ri == 0) return@forEachEntity
                val primCount = rm.getPrimitiveCount(ri)
                for (i in 0 until primCount) {
                    val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(ri, i))
                    if (handle != 0L) activeNativeObjects.add(handle)
                }
            }
        }
        hudRenderer.collectActiveMaterialInstances(activeNativeObjects, rm)
        staticInstancePool.collectActiveMaterialInstances(activeNativeObjects, rm)
        preparedStaticCandidateCache.forEachValue { cached ->
            for (mi in cached.materialInstances) {
                val handle = safeMaterialNativeObject(mi)
                if (handle != 0L) activeNativeObjects.add(handle)
            }
        }
        for (ent in parcelOverlayEntities) {
            val ri = rm.getInstance(ent)
            if (ri != 0) {
                val primCount = rm.getPrimitiveCount(ri)
                for (i in 0 until primCount) {
                    val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(ri, i))
                    if (handle != 0L) activeNativeObjects.add(handle)
                }
            }
        }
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
    ): TextureColorSpace = resolveBaseColorSpaceForFace(
        hud = hud,
        fullbright = fullbright,
        glow = glow,
        allowLitBlend = allowLitBlend,
        faceAlpha = faceAlpha,
        isBom = isBom,
        textureHasAlpha = textureHasAlpha,
        textureFullyTransparent = textureFullyTransparent,
        pbr = pbr,
        legacyMat = legacyMat,
    )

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

    // ---- teardown ------------------------------------------------------------------------------

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        cubemapCapture.onLifecycleStoppedOrDestroyed()
        clearFirstFrameCallback()
        firstFrameGate.markDestroyed()
        trimDispatcher.cancel()
        cancelPendingMaterialWarmups()
        videoRecorder?.destroy()
        videoRecorder = null
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null
        detachExternalDisplay()
        viewportPicker.shutdown()
        bgPrepWorker.shutdown()
        geometryWorker.shutdown()
        clearReadyFlexGeometry()
        cachedHeightmapSnapshot = null
        cachedHeightmapSnapshotVersion = -1
        pickingSupport.clearSculptFaceCache()
        stop()
        frameMetricsBridge.destroy()
        pssSampler.destroy()
        performanceHintController.close()
        val initialBackendFlushed = flushEngineBounded(DESTROY_FLUSH_TIMEOUT_NS, "renderer destroy") // let in-flight frames finish before resources go away
        if (!initialBackendFlushed) {
            abandonStalledEngineOnDestroy()
            return
        }
        for (d in drawn.values) destroyDrawn(d)
        drawn.clear()
        preparedStaticCandidateCache.clear()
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
        clearParcelOverlayRenderables()
        for (avId in avatarSilhouetteOverlays.keys.toList()) destroyAvatarSilhouetteOverlay(avId)
        for (avId in loadingAvatarSilhouetteMaterials.keys.toList()) destroyLoadingAvatarSilhouetteMaterial(avId)
        avatarRevealCoordinator.clear()
        pendingRiggedAttachmentOwners.clear()
        avatarRenderer.clear()
        ownerTransformCache.clear()
        hudRenderer.destroy()
        for (localId in lightEntities.keys.toList()) destroyLightEntity(localId)
        lightFader.reset()
        lightSyncGate.invalidate()
        clearLightSyncScratch()
        primCache.destroyAll { it.destroy(engine) }
        foliageCache.destroyAll { it.destroy(engine) }
        meshCache.destroyAll { it.destroy(engine) }
        riggedMeshCache.destroyAll { it.destroy(engine) }
        sculptCache.destroyAll { it.destroy(engine) }
        destroyParticleBatches(touchTextures = false)
        particleStepCoordinator.clear()
        particleStepGroups.clear()
        predictivePreloadCoordinator.clearWarmQueue()
        if (sharedPool.textureStreamer.onTexturePooled === sharedTexturePooledListener) {
            sharedPool.textureStreamer.onTexturePooled = null
        }
        gpuTextures.onBeforeDestroyTexture = null
        // Destroy all renderers and MaterialInstances BEFORE gpuTextures.destroy() so Filament
        // never observes a live MaterialInstance referencing a destroyed Texture.
        bindWaterRefractionMap(null)
        terrain.destroy()
        environmentRenderer.destroy()
        weatherRenderer.destroy()
        scene.skybox = null
        studioSkybox?.let { engine.destroySkybox(it) }
        studioSkybox = null
        view.colorGrading = null
        appliedColorGrading?.let { engine.destroyColorGrading(it) }
        appliedColorGrading = null
        appliedColorGradingKey = null
        lastColorGradingInputChangeNanos = null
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
        activeLocalProbeSh = null
        materials.unbindLocalBoxProbeToWhiteCubemap()
        localProbeCapturePass.destroy()
        reflections.destroy(engine, scene) // destroys the skybox (flat or cubemap), then its texture
        cubemapGgxPrefilterPass.destroy()
        studioLightEntity?.let { entity ->
            scene.remove(entity)
            lm.destroy(entity)
            engine.destroyEntity(entity)
            EntityManager.get().destroy(entity)
        }
        studioLightEntity = null
        _studioLightThermalCapActive.value = false
        scene.remove(sunEntity)
        engine.destroyEntity(sunEntity)
        EntityManager.get().destroy(sunEntity)
        materials.destroy()
        if (legacyBumpCacheLazy.isInitialized()) {
            legacyBumpCache.destroy()
        }
        planarMirrorPass.destroy()
        projectorShadowPass.destroy()
        gpuTextures.destroy()
        pendingHdrCapture.getAndSet(null)?.let { req ->
            req.cancelled.set(true)
            req.finish(null)
        }
        val remainingHdr = synchronized(inFlightHdrResources) {
            val copy = inFlightHdrResources.toList()
            inFlightHdrResources.clear()
            copy
        }
        for (res in remainingHdr) {
            res.release(engine, textureDestroyer)
        }
        val hadSwapChains = swapChainCoordinator.hasAnySwapChain
        val _ = finishFilamentEngineDestroyBounded(
            initialBackendFlushed = true,
            hasAnySwapChain = hadSwapChains,
            flushAllTextures = { textureDestroyer.flushAll() },
            destroyAllSwapChains = { swapChainCoordinator.destroyAll() },
            abandonAllSwapChains = { swapChainCoordinator.abandonAll() },
            flushAfterSwapChainDestroy = {
                flushEngineBounded(DESTROY_FLUSH_TIMEOUT_NS, "renderer swapchain destroy")
            },
            releaseScratchBuffers = { Geometry.releaseScratchBuffers() },
            destroyEngineAndCoreHandles = {
                view.scene = null
                view.camera = null
                view.renderTarget = null
                engine.destroyView(view)
                engine.destroyScene(scene)
                engine.destroyRenderer(renderer)
                engine.destroyCameraComponent(cameraEntity)
                EntityManager.get().destroy(cameraEntity)
                engine.destroy()
            },
            onAbandonStalledBackend = { stage ->
                teardownAbandoned = true
                android.util.Log.e(
                    "WorldRenderer",
                    "Abandoning synchronous Filament SwapChain/Engine teardown at $stage after flushAndWait timeout to avoid permanent main-thread wedge",
                )
            },
        )
    }

    /**
     * Emergency CPU-only teardown used when `engine.flushAndWait` timed out at the start of
     * [destroy] because Filament's backend thread is wedged: clears Kotlin caches/listeners,
     * stops worker threads, abandons SwapChains, and releases scratch buffers without enqueuing
     * native `Engine.destroy*` calls onto a stalled Filament command buffer.
     */
    private fun abandonStalledEngineOnDestroy() {
        teardownAbandoned = true
        drawn.clear()
        preparedStaticCandidateCache.clear()
        readyAttachmentsVersion++
        animatedDrawnIds.clear()
        flexDrawnIds.clear()
        texAnimDrawnIds.clear()
        cpuSkinRequiredIds.clear()
        hasPendingStreams = false
        lastMaterialCompletionVersion = -1L
        lastLegacyMaterialCompletionVersion = -1L
        beaconEntity = 0
        beaconFace = null
        beaconMaterial = null
        beaconUsesCustomFilamat = false
        avatarSilhouetteOverlays.clear()
        loadingAvatarSilhouetteMaterials.clear()
        avatarRevealCoordinator.clear()
        pendingRiggedAttachmentOwners.clear()
        avatarRenderer.clear()
        ownerTransformCache.clear()
        lightEntities.clear()
        lightFader.reset()
        lightSyncGate.invalidate()
        clearLightSyncScratch()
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
        studioSkybox = null
        appliedColorGrading = null
        appliedColorGradingKey = null
        lastColorGradingInputChangeNanos = null
        waterPrimSyncCache.clear()
        refractionPassLeft = null
        refractionPassRight = null
        activeLocalProbeTexture = null
        activeLocalProbeSh = null
        reflections.shutdownWorkerOnly()
        studioLightEntity = null
        _studioLightThermalCapActive.value = false
        pendingHdrCapture.getAndSet(null)?.let { req ->
            req.cancelled.set(true)
            req.finish(null)
        }
        synchronized(inFlightHdrResources) {
            inFlightHdrResources.clear()
        }
        val _ = finishFilamentEngineDestroyBounded(
            initialBackendFlushed = false,
            hasAnySwapChain = swapChainCoordinator.hasAnySwapChain,
            flushAllTextures = {},
            destroyAllSwapChains = {},
            abandonAllSwapChains = { swapChainCoordinator.abandonAll() },
            flushAfterSwapChainDestroy = { false },
            releaseScratchBuffers = { Geometry.releaseScratchBuffers() },
            destroyEngineAndCoreHandles = {},
            onAbandonStalledBackend = { stage ->
                android.util.Log.e(
                    "WorldRenderer",
                    "Abandoning synchronous Filament SwapChain/Engine teardown at $stage after flushAndWait timeout to avoid permanent main-thread wedge",
                )
            },
        )
    }

    private fun flushEngineBounded(timeoutNanos: Long, reason: String): Boolean = flushFilamentEngineBounded(
        timeoutNanos = timeoutNanos,
        flushAndWait = { ns -> engine.flushAndWait(ns) },
        onTimeout = { waitedNanos ->
            android.util.Log.w(
                "WorldRenderer",
                "Filament engine.flushAndWait($waitedNanos ns) timed out during $reason",
            )
        },
    )

    private companion object {
        const val STOPPED_TRIM_FLUSH_TIMEOUT_NS: Long = WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS
        const val DESTROY_FLUSH_TIMEOUT_NS: Long = WORLD_DESTROY_FLUSH_TIMEOUT_NS
        const val AVATAR_SKIN_DISTANCE = WORLD_AVATAR_SKIN_DISTANCE
        const val AVATAR_GPU_SKIN_DISTANCE = WORLD_AVATAR_GPU_SKIN_DISTANCE
        const val AVATAR_ATTACHMENT_MIN_RADIUS = 0.85f
        const val MAX_CREATE_PER_SYNC = 40

        /** Long-edge surface cap on software OpenGL ES; see surfaceChanged. */
        const val SOFTWARE_GL_MAX_SURFACE_DIMENSION = 480
        const val MAX_PREDICTIVE_WARM_QUEUE = 48
        const val PREDICTIVE_PRELOAD_SCHEDULE_INTERVAL_NS = 100_000_000L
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
        private const val MAX_READY_FLEX_GEOMETRY_ENTRIES = 16
        private const val MAX_READY_FLEX_GEOMETRY_BYTES = 4L * 1024L * 1024L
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
        val AVATAR_SILHOUETTE_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.24f, 0.56f, 0.78f, 0.38f), 1f, 1f, 0f)
        val AVATAR_UPPER_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.30f, 0.44f, 0.58f, 1f), 1f, 1f, 0f)
        val AVATAR_LOWER_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.22f, 0.26f, 0.34f, 1f), 1f, 1f, 0f)
        val AVATAR_EYES_FALLBACK = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.92f, 0.93f, 0.95f, 1f), 1f, 1f, 0f)
        val AVATAR_SKIN_PBR = LitMaterial.AVATAR_SKIN_PBR
        val LEGACY_PRIM_PBR = LitMaterial.LEGACY_PRIM_PBR
    }
}

internal const val WORLD_AVATAR_SKIN_DISTANCE = 48f
internal const val WORLD_AVATAR_GPU_SKIN_DISTANCE = 96f

internal fun shouldRebuildLightEntity(previousIsSpot: Boolean?, currentIsSpot: Boolean): Boolean = previousIsSpot == null || previousIsSpot != currentIsSpot

internal fun buildSpotShadowOptions(
    mapSize: Int,
    falloffMeters: Float,
    contactShadows: Boolean,
): LightManager.ShadowOptions {
    val shadowOptions = LightManager.ShadowOptions()
    shadowOptions.mapSize = mapSize
    shadowOptions.constantBias = 0.001f
    shadowOptions.normalBias = 1.0f
    shadowOptions.shadowBulbRadius = SPOT_SHADOW_BULB_RADIUS_METERS
    shadowOptions.shadowFar = if (falloffMeters.isFinite()) falloffMeters.coerceAtLeast(1f) else 1f
    shadowOptions.screenSpaceContactShadows = contactShadows
    return shadowOptions
}

internal fun effectiveWorldLodFactor(lodFactor: Float, lodScaleMultiplier: Float): Float = (lodFactor * lodScaleMultiplier).coerceAtLeast(0.25f)

internal fun avatarReskinMaxDistanceSq(
    isGpuSkinned: Boolean,
    maxSkinD2: Float = WORLD_AVATAR_SKIN_DISTANCE * WORLD_AVATAR_SKIN_DISTANCE,
    maxGpuSkinD2: Float = WORLD_AVATAR_GPU_SKIN_DISTANCE * WORLD_AVATAR_GPU_SKIN_DISTANCE,
): Float = if (isGpuSkinned) maxGpuSkinD2 else maxSkinD2

/**
 * Resolve the effective [ResolvedPbr] passed to Filament's lit material builders for one face.
 *
 * Strict precedence:
 * 1. Explicit glTF 2.0 PBR material or `0x4175` override ([pbr]).
 * 2. Legacy Blinn-Phong `RenderMaterials` ([legacyMaterial]) converted to dielectric PBR (`metallic = 0.0f`).
 * 3. Legacy `FaceAppearance.shininess` (`1..3`) mapped to bounded dielectric roughness (`metallic = 0.0f`).
 * 4. Matte dielectric fallback: [WorldRenderer.AVATAR_SKIN_PBR] for BoM / GPU-skinned faces,
 *    or [WorldRenderer.LEGACY_PRIM_PBR] for static non-PBR prims/meshes.
 */
internal fun resolveEffectiveFacePbr(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    isBom: Boolean = false,
    isGpuSkinned: Boolean = false,
    hud: Boolean = false,
    shininess: Int = 0,
): ResolvedPbr {
    if (pbr != null) return pbr
    if (!hud && legacyMaterial != null) return legacyMaterial.toDielectricPbr()
    if (!hud) {
        LegacySurfaceMaterial.toDielectricPbr(shininess)?.let { return it }
    }
    return if (isBom || (!hud && isGpuSkinned)) LitMaterial.AVATAR_SKIN_PBR else LitMaterial.LEGACY_PRIM_PBR
}

/**
 * Resolve the effective legacy `FaceAppearance.bumpiness` preset (`1..17`), enforcing strict
 * precedence so HUD faces, disallowed secondary-map policies, glTF 2.0 PBR materials, and legacy
 * `RenderMaterials` always override procedural/luminance bumpiness fallback (`0`).
 */
internal fun resolveEffectiveLegacyBumpiness(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    bumpiness: Int,
    hud: Boolean = false,
    allowSecondaryMaps: Boolean = true,
): Int {
    if (hud || !allowSecondaryMaps || pbr != null || legacyMaterial != null) return LegacySurfaceMaterial.BUMP_NONE
    val masked = LegacySurfaceMaterial.normalizedBumpiness(bumpiness)
    return if (LegacySurfaceMaterial.isSupportedBump(masked)) masked else LegacySurfaceMaterial.BUMP_NONE
}

/**
 * Whether diffuse-derived legacy bump luminance caches should be cleared for a memory trim [tier].
 *
 * Keeps the luminance cache intact on early foreground [MemoryTrimTier.MODERATE] pressure and
 * evicts it on [MemoryTrimTier.NORMAL] and [MemoryTrimTier.AGGRESSIVE] trims while preserving
 * the small shared procedural presets (`3..17`).
 */
internal fun shouldClearLegacyBumpLuminanceCacheOnTrim(tier: MemoryTrimTier): Boolean = tier == MemoryTrimTier.NORMAL || tier == MemoryTrimTier.AGGRESSIVE

/**
 * Whether diffuse-derived legacy bump luminance caches should be cleared on a [DeviceTier]
 * transition from [previousTier] to [nextTier].
 *
 * Clears on downgrades into [DeviceTier.CONSTRAINED] so previously synthesized luminance normal
 * maps do not linger outside constrained VRAM budgets.
 */
internal fun shouldClearLegacyBumpLuminanceCacheOnDeviceTierChange(
    previousTier: DeviceTier,
    nextTier: DeviceTier,
): Boolean = previousTier != DeviceTier.CONSTRAINED && nextTier == DeviceTier.CONSTRAINED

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
 * `RenderMaterials` `NormMap`. HUD faces always skip legacy normal map resolution.
 */
internal fun resolveEffectiveNormalTextureId(
    pbr: ResolvedPbr?,
    legacyMaterial: LegacyMaterial?,
    mediaTextureId: UUID? = null,
    hud: Boolean = false,
): UUID? = if (pbr != null) {
    effectiveSlotTexture(pbr, TextureSlot.NORMAL, mediaTextureId)
} else if (!hud) {
    legacyMaterial?.normMap
} else {
    null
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

internal fun resolveInitialDrawnBounds(
    minX: Float,
    minY: Float,
    minZ: Float,
    maxX: Float,
    maxY: Float,
    maxZ: Float,
    isGpuSkinnedRigged: Boolean,
    initialPosedBounds: FloatArray?,
): Pair<Vec3, Box> {
    if (isGpuSkinnedRigged && initialPosedBounds != null && initialPosedBounds.size >= MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE) {
        val cx = initialPosedBounds[0]
        val cy = initialPosedBounds[1]
        val cz = initialPosedBounds[2]
        val hx = initialPosedBounds[3]
        val hy = initialPosedBounds[4]
        val hz = initialPosedBounds[5]
        if (cx.isFinite() && cy.isFinite() && cz.isFinite() &&
            hx.isFinite() && hy.isFinite() && hz.isFinite()
        ) {
            val safeHx = hx.coerceIn(MeshSkinner.MIN_POSED_HALF_EXTENT, MeshSkinner.MAX_POSED_HALF_EXTENT)
            val safeHy = hy.coerceIn(MeshSkinner.MIN_POSED_HALF_EXTENT, MeshSkinner.MAX_POSED_HALF_EXTENT)
            val safeHz = hz.coerceIn(MeshSkinner.MIN_POSED_HALF_EXTENT, MeshSkinner.MAX_POSED_HALF_EXTENT)
            return Vec3(safeHx, safeHy, safeHz) to Box(cx, cy, cz, safeHx, safeHy, safeHz)
        }
    }
    val rawHalfExtents = Vec3(
        ((maxX - minX) * 0.5f).coerceAtLeast(0.02f),
        ((maxY - minY) * 0.5f).coerceAtLeast(0.02f),
        ((maxZ - minZ) * 0.5f).coerceAtLeast(0.02f),
    )
    val localBox = Box(
        (minX + maxX) / 2f,
        (minY + maxY) / 2f,
        (minZ + maxZ) / 2f,
        ((maxX - minX) / 2f).coerceAtLeast(1e-3f),
        ((maxY - minY) / 2f).coerceAtLeast(1e-3f),
        ((maxZ - minZ) / 2f).coerceAtLeast(1e-3f),
    )
    return rawHalfExtents to localBox
}

internal fun cullingLocalHalfExtentsFromBox(
    rawLocalHalfExtents: Vec3,
    localBoundingBox: Box,
): Vec3 {
    val ctr = localBoundingBox.center
    val he = localBoundingBox.halfExtent
    return Vec3(
        maxOf(abs(rawLocalHalfExtents.x), abs(ctr[0]) + abs(he[0])),
        maxOf(abs(rawLocalHalfExtents.y), abs(ctr[1]) + abs(he[1])),
        maxOf(abs(rawLocalHalfExtents.z), abs(ctr[2]) + abs(he[2])),
    )
}

internal object FilamentTextureAnimStepper {
    fun createAppliedUvCache(faceCount: Int): FloatArray = FloatArray(faceCount.coerceAtLeast(0) * TextureAnimParams.UV_SCRATCH_SIZE) { Float.NaN }

    fun invalidateFace(cache: FloatArray?, faceSlot: Int) {
        if (cache == null || faceSlot < 0) return
        val base = faceSlot * TextureAnimParams.UV_SCRATCH_SIZE
        if (base + TextureAnimParams.UV_SCRATCH_SIZE > cache.size) return
        cache[base + TextureAnimParams.UV_REPEAT_U] = Float.NaN
        cache[base + TextureAnimParams.UV_REPEAT_V] = Float.NaN
        cache[base + TextureAnimParams.UV_OFFSET_U] = Float.NaN
        cache[base + TextureAnimParams.UV_OFFSET_V] = Float.NaN
        cache[base + TextureAnimParams.UV_ROTATION] = Float.NaN
    }

    /**
     * Allocation-free lookup using a pre-boxed [Long] key to avoid `Long.valueOf` boxing
     * on realistic Second Life `localId`s outside the JVM `-128..127` cache.
     */
    @Suppress("UNCHECKED_CAST")
    @PublishedApi
    internal fun <D> getByBoxedKey(map: Map<Long, D>, boxedKey: Any): D? = (map as Map<Any, D>)[boxedKey]

    /**
     * Tests an oriented bounding box `(center, rotation, halfExtents)` against [frustumCuller]
     * by computing its exact world-space AABB half-extents `|R| * h` (falling back to a
     * rotation-invariant sphere half-extent `sqrt(hx^2 + hy^2 + hz^2)` if [rotation] is degenerate).
     */
    fun intersectsOrientedBounds(
        frustumCuller: FrustumCuller,
        center: Vec3,
        rotation: Quat,
        halfExtents: Vec3,
    ): Boolean {
        val hx = kotlin.math.abs(halfExtents.x)
        val hy = kotlin.math.abs(halfExtents.y)
        val hz = kotlin.math.abs(halfExtents.z)
        val qx = rotation.x
        val qy = rotation.y
        val qz = rotation.z
        val qw = rotation.w
        val normSq = qx * qx + qy * qy + qz * qz + qw * qw
        val wx: Float
        val wy: Float
        val wz: Float
        if (normSq > 1e-6f && normSq.isFinite()) {
            val s = 2f / normSq
            val xx = qx * qx * s
            val yy = qy * qy * s
            val zz = qz * qz * s
            val xy = qx * qy * s
            val xz = qx * qz * s
            val yz = qy * qz * s
            val wxq = qw * qx * s
            val wyq = qw * qy * s
            val wzq = qw * qz * s

            val r00 = kotlin.math.abs(1f - (yy + zz))
            val r01 = kotlin.math.abs(xy - wzq)
            val r02 = kotlin.math.abs(xz + wyq)

            val r10 = kotlin.math.abs(xy + wzq)
            val r11 = kotlin.math.abs(1f - (xx + zz))
            val r12 = kotlin.math.abs(yz - wxq)

            val r20 = kotlin.math.abs(xz - wyq)
            val r21 = kotlin.math.abs(yz + wxq)
            val r22 = kotlin.math.abs(1f - (xx + yy))

            wx = r00 * hx + r01 * hy + r02 * hz
            wy = r10 * hx + r11 * hy + r12 * hz
            wz = r20 * hx + r21 * hy + r22 * hz
        } else {
            val r = kotlin.math.sqrt(hx * hx + hy * hy + hz * hz)
            wx = r
            wy = r
            wz = r
        }
        return frustumCuller.intersectsAabb(
            center.x - wx,
            center.y - wy,
            center.z - wz,
            center.x + wx,
            center.y + wy,
            center.z + wz,
        )
    }

    inline fun <D> step(
        texAnimDrawnIds: Collection<Long>,
        drawn: Map<Long, D>,
        scene: SceneStore,
        elapsedSeconds: Float,
        frustumCuller: FrustumCuller?,
        uvScratch: FloatArray,
        defaultAppearance: FaceAppearance,
        faceCountOf: (D) -> Int,
        faceIndexOf: (D, Int) -> Int,
        appearanceOf: (D, Int) -> FaceAppearance?,
        worldCenterPosOf: (D) -> Vec3,
        worldCenterRotOf: (D) -> Quat = { Quat.IDENTITY },
        worldHalfExtentsOf: (D) -> Vec3,
        ensureAppliedUvCacheOf: (D) -> FloatArray,
        applyFaceUv: (D, Int, Float, Float, Float, Float, Float) -> Boolean,
    ): Int {
        require(uvScratch.size >= TextureAnimParams.UV_SCRATCH_SIZE) {
            "uvScratch must have length >= ${TextureAnimParams.UV_SCRATCH_SIZE}, got ${uvScratch.size}"
        }
        if (texAnimDrawnIds.isEmpty()) return 0
        var updatedFaces = 0
        if (texAnimDrawnIds is List<*>) {
            val count = texAnimDrawnIds.size
            for (idx in 0 until count) {
                val boxedId = texAnimDrawnIds[idx] ?: continue
                updatedFaces += stepObject(
                    boxedLocalId = boxedId,
                    drawn = drawn,
                    scene = scene,
                    elapsedSeconds = elapsedSeconds,
                    frustumCuller = frustumCuller,
                    uvScratch = uvScratch,
                    defaultAppearance = defaultAppearance,
                    faceCountOf = faceCountOf,
                    faceIndexOf = faceIndexOf,
                    appearanceOf = appearanceOf,
                    worldCenterPosOf = worldCenterPosOf,
                    worldCenterRotOf = worldCenterRotOf,
                    worldHalfExtentsOf = worldHalfExtentsOf,
                    ensureAppliedUvCacheOf = ensureAppliedUvCacheOf,
                    applyFaceUv = applyFaceUv,
                )
            }
        } else {
            val rawIter = (texAnimDrawnIds as Iterable<*>).iterator()
            while (rawIter.hasNext()) {
                val boxedId = rawIter.next() ?: continue
                updatedFaces += stepObject(
                    boxedLocalId = boxedId,
                    drawn = drawn,
                    scene = scene,
                    elapsedSeconds = elapsedSeconds,
                    frustumCuller = frustumCuller,
                    uvScratch = uvScratch,
                    defaultAppearance = defaultAppearance,
                    faceCountOf = faceCountOf,
                    faceIndexOf = faceIndexOf,
                    appearanceOf = appearanceOf,
                    worldCenterPosOf = worldCenterPosOf,
                    worldCenterRotOf = worldCenterRotOf,
                    worldHalfExtentsOf = worldHalfExtentsOf,
                    ensureAppliedUvCacheOf = ensureAppliedUvCacheOf,
                    applyFaceUv = applyFaceUv,
                )
            }
        }
        return updatedFaces
    }

    inline fun <D> stepObject(
        boxedLocalId: Any,
        drawn: Map<Long, D>,
        scene: SceneStore,
        elapsedSeconds: Float,
        frustumCuller: FrustumCuller?,
        uvScratch: FloatArray,
        defaultAppearance: FaceAppearance,
        faceCountOf: (D) -> Int,
        faceIndexOf: (D, Int) -> Int,
        appearanceOf: (D, Int) -> FaceAppearance?,
        worldCenterPosOf: (D) -> Vec3,
        worldCenterRotOf: (D) -> Quat = { Quat.IDENTITY },
        worldHalfExtentsOf: (D) -> Vec3,
        ensureAppliedUvCacheOf: (D) -> FloatArray,
        applyFaceUv: (D, Int, Float, Float, Float, Float, Float) -> Boolean,
    ): Int {
        val d = getByBoxedKey(drawn, boxedLocalId) ?: return 0
        val o = scene.getByBoxedKey(boxedLocalId) ?: return 0
        val anim = o.textureAnim ?: return 0
        if (!anim.isEnabled) return 0
        if (frustumCuller != null) {
            if (!intersectsOrientedBounds(
                    frustumCuller = frustumCuller,
                    center = worldCenterPosOf(d),
                    rotation = worldCenterRotOf(d),
                    halfExtents = worldHalfExtentsOf(d),
                )
            ) {
                return 0
            }
        }
        val faceCount = faceCountOf(d)
        if (faceCount <= 0) return 0
        val appliedCache = ensureAppliedUvCacheOf(d)
        var updatedFaces = 0
        for (i in 0 until faceCount) {
            val faceIdx = faceIndexOf(d, i)
            if (!anim.appliesToFace(faceIdx)) continue
            val baseApp = appearanceOf(d, i) ?: defaultAppearance
            anim.evaluateUv(
                baseRepeatU = baseApp.repeatU,
                baseRepeatV = baseApp.repeatV,
                baseOffsetU = baseApp.offsetU,
                baseOffsetV = baseApp.offsetV,
                baseRotation = baseApp.rotation,
                faceIndex = faceIdx,
                timeSeconds = elapsedSeconds,
                out = uvScratch,
            )
            val repeatU = uvScratch[TextureAnimParams.UV_REPEAT_U]
            val repeatV = uvScratch[TextureAnimParams.UV_REPEAT_V]
            val offsetU = uvScratch[TextureAnimParams.UV_OFFSET_U]
            val offsetV = uvScratch[TextureAnimParams.UV_OFFSET_V]
            val rotation = uvScratch[TextureAnimParams.UV_ROTATION]
            val cacheBase = i * TextureAnimParams.UV_SCRATCH_SIZE
            if (cacheBase + TextureAnimParams.UV_SCRATCH_SIZE <= appliedCache.size &&
                appliedCache[cacheBase + TextureAnimParams.UV_REPEAT_U] == repeatU &&
                appliedCache[cacheBase + TextureAnimParams.UV_REPEAT_V] == repeatV &&
                appliedCache[cacheBase + TextureAnimParams.UV_OFFSET_U] == offsetU &&
                appliedCache[cacheBase + TextureAnimParams.UV_OFFSET_V] == offsetV &&
                appliedCache[cacheBase + TextureAnimParams.UV_ROTATION] == rotation
            ) {
                continue
            }
            if (applyFaceUv(d, i, repeatU, repeatV, offsetU, offsetV, rotation)) {
                if (cacheBase + TextureAnimParams.UV_SCRATCH_SIZE <= appliedCache.size) {
                    appliedCache[cacheBase + TextureAnimParams.UV_REPEAT_U] = repeatU
                    appliedCache[cacheBase + TextureAnimParams.UV_REPEAT_V] = repeatV
                    appliedCache[cacheBase + TextureAnimParams.UV_OFFSET_U] = offsetU
                    appliedCache[cacheBase + TextureAnimParams.UV_OFFSET_V] = offsetV
                    appliedCache[cacheBase + TextureAnimParams.UV_ROTATION] = rotation
                }
                updatedFaces++
            }
        }
        return updatedFaces
    }
}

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
        windDir: Vec3 = FlexibleParams.DEFAULT_WIND_DIR,
        baseFlexMeshOf: (D) -> List<MeshFace>?,
        facesOf: (D) -> List<F>,
        worldCenterPosOf: (D) -> Vec3,
        worldCenterRotOf: (D) -> Quat = { Quat.IDENTITY },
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
            val worldRot = worldCenterRotOf(d)
            for (i in baseFlex.indices) {
                val baseFace = baseFlex[i]
                val n = baseFace.vertexCount
                if (n <= 0) continue
                scratch.ensureCapacity(n)
                val written = flex.deformFaceInto(
                    face = baseFace,
                    timeSeconds = elapsedSeconds,
                    outPositions = scratch.positions,
                    outNormals = scratch.normals,
                    windDir = windDir,
                    worldRot = worldRot,
                )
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
    appliedOcclusion: Array<UUID?> = emptyArray(),
    desiredOcclusion: Array<UUID?> = emptyArray(),
): Boolean {
    for (i in 0 until faceCount) {
        if (applied[i] in uploaded ||
            appliedNormal[i] in uploaded ||
            appliedMr[i] in uploaded ||
            appliedOcclusion.getOrNull(i) in uploaded ||
            appliedEmissive[i] in uploaded ||
            desiredBase[i] in uploaded ||
            desiredNormal[i] in uploaded ||
            desiredMr[i] in uploaded ||
            desiredOcclusion.getOrNull(i) in uploaded ||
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
    foliageTerrainKey: Long = 0L,
): Int {
    // System avatars keep a stable entity signature across appearance changes; baked textures
    // and BoM hiding update in-place inside refreshTextures without reallocating vertex buffers.
    if (o.isAvatar) {
        val gpuFlag = if (gpuSkinningEnabled) 1 else 0
        return 0x41564154 xor gpuFlag
    }
    var h = o.params.hashCode()
    h = h * 31 + o.pcode
    h = h * 31 + (o.treeSpecies ?: -1)
    h = h * 31 + foliageTerrainKey.hashCode()
    h = h * 31 + ownerKey.hashCode()
    h = h * 31 + attachmentPoint
    h = h * 31 + animeshRootLocalId.hashCode()
    h = h * 31 + (o.sculpt?.assetId?.hashCode() ?: 0)
    h = h * 31 + (o.sculpt?.type ?: 0)
    h = h * 31 + Geometry.mirrorMask(o.scale.x, o.scale.y, o.scale.z)
    h = h * 31 + (PlanarUvProjector.cacheKey(o.textures, o.scale)?.hashCode() ?: 0)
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
    val taaMotionVectorsEnabled: Boolean = false,
    val taaFeedback: Float = WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
    val msaaEnabled: Boolean,
    val msaaSampleCount: Int,
    val taaPlan: FilamentTaaQualityPlan = FilamentTaaQualityPlan.DISABLED,
) {
    val taaPreventFlickering: Boolean
        get() = taaPlan.preventFlickering

    val taaBoxType: FilamentTaaBoxType
        get() = taaPlan.boxType

    val taaVarianceGamma: Float
        get() = taaPlan.varianceGamma

    val taaDepthDisocclusion: Boolean
        get() = taaPlan.depthDisocclusion

    val taaSharpness: Float
        get() = taaPlan.sharpness
}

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
    val taaMotionVectorsEnabled = taaEnabled && profile.taaMotionVectorsEnabled
    val taaPlan = if (taaEnabled) {
        val basePlan = if (profile.taaPlan.enabled) {
            profile.taaPlan
        } else {
            FilamentTaaQualityPlan(
                enabled = true,
                feedback = profile.taaFeedback,
                upscaling = profile.taaUpscalingFactor,
                preventFlickering = true,
                boxType = FilamentTaaBoxType.AABB_VARIANCE,
                varianceGamma = FilamentRenderPolicy.HIGH_TAA_VARIANCE_GAMMA,
                depthDisocclusion = false,
                sharpness = if (profile.taaUpscalingFactor > WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR) {
                    FilamentRenderPolicy.TAA_UPSCALING_SHARPNESS
                } else {
                    FilamentRenderPolicy.TAA_NATIVE_SHARPNESS
                },
            )
        }
        val effectiveFeedback = if (taaMotionVectorsEnabled) {
            basePlan.feedback
        } else {
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS
        }
        basePlan.copy(
            enabled = true,
            feedback = effectiveFeedback,
            upscaling = profile.taaUpscalingFactor,
        )
    } else {
        FilamentTaaQualityPlan.DISABLED
    }
    val msaaSampleCount = if (throttled) 1 else profile.msaaSampleCount.coerceAtLeast(1)
    return ResolvedWorldViewAntiAliasing(
        fxaaEnabled = profile.fxaaEnabled,
        taaEnabled = taaPlan.enabled,
        taaUpscalingFactor = taaPlan.upscaling,
        taaMotionVectorsEnabled = taaMotionVectorsEnabled,
        taaFeedback = taaPlan.feedback,
        msaaEnabled = msaaSampleCount > 1,
        msaaSampleCount = msaaSampleCount,
        taaPlan = taaPlan,
    )
}

internal fun FilamentTaaBoxType.toFilamentBoxType(): View.TemporalAntiAliasingOptions.BoxType = when (this) {
    FilamentTaaBoxType.AABB -> View.TemporalAntiAliasingOptions.BoxType.AABB
    FilamentTaaBoxType.AABB_VARIANCE -> View.TemporalAntiAliasingOptions.BoxType.AABB_VARIANCE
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

internal fun isHdrSnapshotRenderStateEligible(
    deviceTier: DeviceTier,
    batterySaverActive: Boolean,
    started: Boolean,
    destroyed: Boolean,
    viewportWidth: Int,
    viewportHeight: Int,
    stereoPreviewEnabled: Boolean,
    cubemapCaptureActive: Boolean,
    externalDisplayOnlyMode: Boolean,
    externalViewportWidth: Int = viewportWidth,
    externalViewportHeight: Int = viewportHeight,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean {
    if (!SnapshotCapture.isUltraHdrSupported(deviceTier = deviceTier, batterySaverEnabled = batterySaverActive, sdkInt = sdkInt)) {
        return false
    }
    val activeWidth = if (externalDisplayOnlyMode) externalViewportWidth else viewportWidth
    val activeHeight = if (externalDisplayOnlyMode) externalViewportHeight else viewportHeight
    if (!started || destroyed || activeWidth <= 0 || activeHeight <= 0) return false
    if (stereoPreviewEnabled || cubemapCaptureActive) return false
    return true
}

/**
 * Resolve the GPU upload [TextureColorSpace] for any prim/mesh/HUD face's base-color texture.
 *
 * All visible color faces — lit, fullbright, HUD, and unlit opaque/mask/blend — upload in
 * [TextureColorSpace.SRGB] so hardware mipmaps filter in linear light, shaders skip redundant
 * per-fragment `pow(2.4)` decoding, and shared color textures occupy a single GPU cache entry.
 */
internal fun resolveBaseColorSpaceForFace(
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
    if (hud || fullbright) return TextureColorSpace.SRGB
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
        WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
        WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
        WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
        WorldRenderOptimization.FilamentFaceShader.HIDDEN,
        -> TextureColorSpace.SRGB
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
    directionalContactShadowsActive: Boolean = false,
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
        deviceTier != DeviceTier.CONSTRAINED &&
        !directionalContactShadowsActive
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
 * Resolve Filament's world-space `AmbientOcclusionOptions.ssctLightDirection` light-travel vector
 * from `Lighting.lightDir` (which points towards the active sun or moon).
 *
 * Filament 1.81.1 transforms `ssct.lightDirection` into view space and negates it for cone tracing,
 * so it expects the normalized light-travel vector `-lightDir`, matching `LightManager.setDirection`.
 * Falls back to downward Z `(0f, 0f, -1f)` if [lightDir] is short, non-finite, or near zero.
 */
internal fun resolveSsctLightDirection(lightDir: FloatArray): FloatArray {
    if (lightDir.size < 3) {
        return floatArrayOf(0f, 0f, -1f)
    }
    val dx = -lightDir[0].toDouble()
    val dy = -lightDir[1].toDouble()
    val dz = -lightDir[2].toDouble()
    if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) {
        return floatArrayOf(0f, 0f, -1f)
    }
    val len = sqrt(dx * dx + dy * dy + dz * dz)
    if (!len.isFinite() || len <= 1e-6) {
        return floatArrayOf(0f, 0f, -1f)
    }
    val nx = (dx / len).toFloat()
    val ny = (dy / len).toFloat()
    val nz = (dz / len).toFloat()
    return floatArrayOf(
        if (nx == 0f) 0f else nx,
        if (ny == 0f) 0f else ny,
        if (nz == 0f) 0f else nz,
    )
}

/**
 * Hysteresis check for SSCT light direction updates so tiny sun/moon drift does not churn
 * `View.ambientOcclusionOptions` while significant movement updates contact shadows promptly.
 */
internal fun shouldUpdateSsctLightDirection(
    applied: FloatArray?,
    candidate: FloatArray,
    dotThreshold: Float = 0.999f,
): Boolean {
    if (applied == null || applied.size < 3 || candidate.size < 3) {
        return true
    }
    val dot = applied[0] * candidate[0] + applied[1] * candidate[1] + applied[2] * candidate[2]
    if (!dot.isFinite()) {
        return true
    }
    return dot < dotThreshold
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
 * Returns `true` when [textureId] matches a non-null, non-[FaceAppearance.NULL_ID] viewer-local
 * Shared Media UUID ([SimObject.mediaTextureIds]).
 */
internal fun isSyntheticMediaTextureId(
    textureId: UUID?,
    mediaId: UUID?,
): Boolean {
    val sanitizedMediaId = mediaId?.takeUnless { it == FaceAppearance.NULL_ID } ?: return false
    return textureId == sanitizedMediaId
}

/**
 * Resolve a Filament prim face texture slot (base color or PBR emissive).
 *
 * Synthetic Shared Media UUIDs from [SimObject.mediaTextureIds] are looked up via
 * [getResidentMedia] and never call [getTexture] or [enqueuePriority] when no media frame has
 * arrived yet. Ordinary asset UUIDs continue normal [getTexture] and [enqueuePriority] fetching.
 */
internal inline fun <T> resolveFilamentFaceTextureSlot(
    textureId: UUID?,
    mediaId: UUID?,
    getResidentMedia: (UUID) -> T?,
    getTexture: (UUID) -> T?,
    isPreviewMip: (T) -> Boolean,
    enqueuePriority: (UUID) -> Unit,
): T? {
    if (textureId == null) return null
    if (isSyntheticMediaTextureId(textureId, mediaId)) {
        return getResidentMedia(textureId)
    }
    val res = getTexture(textureId)
    if (res == null || isPreviewMip(res)) {
        enqueuePriority(textureId)
    }
    return res
}

/**
 * Compute the desired pending texture UUID to record in a face's `desiredBase`/`desiredEmissive`
 * slot. Synthetic Shared Media UUIDs never stay pending while awaiting their first media frame so
 * [HudSyncGate.hasPendingTextures] does not poll continuously.
 */
internal fun pendingDesiredTextureId(
    textureId: UUID?,
    isMedia: Boolean,
    isPending: Boolean,
): UUID? = if (textureId != null && !isMedia && isPending) textureId else null

/**
 * Pure-Kotlin local probe detachment helper executed before [LocalProbeCapturePass.releaseTargets]
 * across frame fallback, aggressive memory trim, and device-tier downgrade teardown paths.
 *
 * Clears local probe texture/SH state whenever either is active, restores the outdoor sky
 * cubemap and SH when [dynamicSkyIbl] is enabled, and destroys the scene [IndirectLight]
 * immediately when [dynamicSkyIbl] is disabled while an `IndirectLight` is still installed so
 * retiring cached probe cubemaps into `FilamentTextureDestroyer` (or flushing them during a
 * stopped memory trim) can never trigger an `FTexture` use-after-free.
 */
internal inline fun detachLocalProbeBeforeRelease(
    hasActiveLocalProbe: Boolean,
    dynamicSkyIbl: Boolean,
    iblInstalled: Boolean,
    clearActiveLocalProbe: () -> Unit,
    restoreOutdoorReflections: () -> Unit,
    destroyIndirectLight: () -> Unit,
) {
    if (hasActiveLocalProbe) {
        clearActiveLocalProbe()
        if (dynamicSkyIbl) {
            restoreOutdoorReflections()
        }
    }
    if (!dynamicSkyIbl && iblInstalled) {
        destroyIndirectLight()
    }
}

/** 1 Hz cadence for periodic [WorldRenderer.syncEnvironment] updates when `dynamicSkyIbl` is unchanged. */
internal const val ENVIRONMENT_SYNC_INTERVAL_NS: Long = 1_000_000_000L

/**
 * Pure-Kotlin throttle decision for [WorldRenderer.syncEnvironment]. Bypasses the 1 Hz throttle
 * on the first sync (`lastEnvNanos == 0L`) and whenever [dynamicSkyIbl] transitions so IBL
 * teardown or rebuild runs immediately on the next frame.
 */
internal fun shouldThrottleEnvironmentSync(
    nowNanos: Long,
    lastEnvNanos: Long,
    lastSyncedDynamicSkyIbl: Boolean?,
    dynamicSkyIbl: Boolean,
    intervalNanos: Long = ENVIRONMENT_SYNC_INTERVAL_NS,
): Boolean = lastEnvNanos != 0L &&
    lastSyncedDynamicSkyIbl == dynamicSkyIbl &&
    nowNanos - lastEnvNanos < intervalNanos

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

/**
 * Pure-Kotlin lifecycle stop dispatcher executed by [WorldRenderer.stop] when the renderer is
 * backgrounded. Stops active manual recordings, disarms armed Instant Replay buffers without
 * saving a clip, and cleans up any pending encoder fault on the Filament thread.
 */
internal inline fun handleVideoRecorderLifecycleStop(
    currentState: VideoRecordingState?,
    stopRecording: (VideoStopReason) -> Unit,
    disarmReplay: (VideoStopReason) -> Unit,
    cleanupPendingFault: () -> Unit,
) {
    when (currentState) {
        VideoRecordingState.RECORDING, VideoRecordingState.STARTING -> stopRecording(VideoStopReason.BACKGROUNDED)
        VideoRecordingState.ARMED_REPLAY -> disarmReplay(VideoStopReason.BACKGROUNDED)
        VideoRecordingState.ERROR -> cleanupPendingFault()
        VideoRecordingState.IDLE, VideoRecordingState.STOPPING, null -> Unit
    }
}

/**
 * Pure-Kotlin memory-trim guard executed by [WorldRenderer.drainPendingTrim]. Disarms Instant
 * Replay strictly on [MemoryTrimTier.AGGRESSIVE] when the recorder is in
 * [VideoRecordingState.ARMED_REPLAY] so [MemoryTrimTier.MODERATE]/[MemoryTrimTier.NORMAL] trims
 * preserve the user's buffer and active `RECORDING`/`STARTING` sessions are never interrupted.
 */
internal inline fun disarmArmedReplayOnMemoryTrim(
    tier: MemoryTrimTier,
    currentState: VideoRecordingState?,
    disarmReplay: (VideoStopReason) -> Unit,
) {
    if (tier.isAggressive && currentState == VideoRecordingState.ARMED_REPLAY) {
        disarmReplay(VideoStopReason.POWER_OR_THERMAL_POLICY)
    }
}

/**
 * Pure-Kotlin device-tier guard executed by [WorldRenderer.drainPendingDeviceTier]. When
 * downgrading to [DeviceTier.CONSTRAINED] while [VideoRecordingState.ARMED_REPLAY], records
 * [VideoPolicyBlockReason.CONSTRAINED_DEVICE] before disarming so observers see the block reason
 * alongside the [VideoRecordingState.IDLE] transition, without interfering with active
 * `RECORDING` or `STARTING` sessions.
 */
internal inline fun disarmArmedReplayOnDeviceTierChange(
    nextTier: DeviceTier,
    currentState: VideoRecordingState?,
    recordBlockReason: (VideoPolicyBlockReason) -> Unit,
    disarmReplay: (VideoStopReason) -> Unit,
) {
    if (nextTier == DeviceTier.CONSTRAINED && currentState == VideoRecordingState.ARMED_REPLAY) {
        recordBlockReason(VideoPolicyBlockReason.CONSTRAINED_DEVICE)
        disarmReplay(VideoStopReason.POWER_OR_THERMAL_POLICY)
    }
}

/**
 * Returns true when `WorldRenderer.doFrame` should pump a 1x1 headless pbuffer `SwapChain` for
 * background asset warmup. Suppresses headless `SwapChain` creation while a visible
 * `WorldSurfaceView` is already attached and awaiting `SurfaceHolder.Callback.surfaceCreated`,
 * preventing short-lived pbuffer/window `SwapChain` churn on software GLES drivers.
 */
internal fun shouldRunHeadlessBackgroundWarmup(
    backgroundWarmupEnabled: Boolean,
    effectiveBatterySaver: Boolean,
    hasVisibleAttachedSurface: Boolean,
): Boolean = backgroundWarmupEnabled && !effectiveBatterySaver && !hasVisibleAttachedSurface

/** Bounded main-thread Filament flush budget during stopped memory trims (500 ms, well below 5 s ANR). */
internal const val WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS: Long = 500_000_000L

/** Bounded main-thread Filament flush budget during [WorldRenderer.destroy] (1.2 s, matching SwapChain teardown). */
internal const val WORLD_DESTROY_FLUSH_TIMEOUT_NS: Long =
    SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS

/**
 * Execute a bounded Filament `engine.flushAndWait(timeoutNanos)` on the main thread, invoking
 * [onTimeout] if the backend fails to drain within [timeoutNanos].
 */
internal inline fun flushFilamentEngineBounded(
    timeoutNanos: Long,
    flushAndWait: (Long) -> Boolean,
    onTimeout: (Long) -> Unit,
): Boolean {
    val flushed = flushAndWait(timeoutNanos)
    if (!flushed) {
        onTimeout(timeoutNanos)
    }
    return flushed
}

/**
 * Flush Filament during a stopped memory trim with a bounded timeout and only call
 * [flushAllTextures] when the flush completes before [timeoutNanos], preventing `FTexture`
 * use-after-free if the backend thread is stalled.
 */
internal inline fun flushStoppedTrimTexturesBounded(
    timeoutNanos: Long = WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS,
    flushAndWait: (Long) -> Boolean,
    flushAllTextures: () -> Unit,
    onTimeout: (Long) -> Unit,
): Boolean {
    val flushed = flushFilamentEngineBounded(
        timeoutNanos = timeoutNanos,
        flushAndWait = flushAndWait,
        onTimeout = onTimeout,
    )
    if (flushed) {
        flushAllTextures()
    }
    return flushed
}

/**
 * Pure-Kotlin teardown coordinator for the synchronous end of [WorldRenderer.destroy].
 *
 * When [initialBackendFlushed] is true, runs the full synchronous Filament teardown
 * (`textureDestroyer.flushAll()` -> `swapChainCoordinator.destroyAll()` -> bounded post-swapchain
 * flush -> `engine.destroyView/Scene/Renderer/destroy()`). When [initialBackendFlushed] is false
 * (or the post-swapchain flush times out), abandons SwapChains without calling native
 * `Engine.destroySwapChain` (`Engine.nDestroySwapChain`) and skips `engine.destroy()` (which blocks
 * forever in `mDriverThread.join()`), preventing a permanent Android main-thread wedge while still
 * releasing CPU scratch buffers.
 */
internal inline fun finishFilamentEngineDestroyBounded(
    initialBackendFlushed: Boolean,
    hasAnySwapChain: Boolean,
    flushAllTextures: () -> Unit,
    destroyAllSwapChains: () -> Unit,
    abandonAllSwapChains: () -> Unit,
    flushAfterSwapChainDestroy: () -> Boolean,
    releaseScratchBuffers: () -> Unit,
    destroyEngineAndCoreHandles: () -> Unit,
    onAbandonStalledBackend: (stage: String) -> Unit,
): Boolean {
    if (!initialBackendFlushed) {
        abandonAllSwapChains()
        releaseScratchBuffers()
        onAbandonStalledBackend("initial-flush-timeout")
        return false
    }
    flushAllTextures()
    destroyAllSwapChains()
    val postSwapChainFlushed = if (hasAnySwapChain) flushAfterSwapChainDestroy() else true
    releaseScratchBuffers()
    if (!postSwapChainFlushed) {
        onAbandonStalledBackend("swapchain-flush-timeout")
        return false
    }
    destroyEngineAndCoreHandles()
    return true
}

/**
 * Pure-Kotlin policy deciding whether `surfaceCreated` should defer `Engine.createSwapChain`
 * until `surfaceChanged` confirms dimensions are within [SOFTWARE_GL_MAX_SURFACE_DIMENSION].
 *
 * On software OpenGL ES renderers (`postProcessingSupported == false`), deferring creation ensures
 * `SurfaceHolder.setFixedSize` always runs before Filament's backend thread binds an `EGLSurface`
 * to the `ANativeWindow`. Real GPUs and Vulkan (`postProcessingSupported == true`) keep eager
 * `SwapChain` creation in `surfaceCreated`.
 */
internal fun shouldDeferSwapChainCreationUntilSurfaceChanged(
    postProcessingSupported: Boolean,
): Boolean = !postProcessingSupported

/**
 * Computes the capped `(width, height)` for `SurfaceHolder.setFixedSize` on software OpenGL ES
 * renderers when `maxOf(width, height) > maxDimension`, or returns `null` when the surface should
 * keep its native dimensions (hardware GPU/Vulkan or already within [maxDimension]).
 */
internal fun resolveSoftwareGlFixedSurfaceSize(
    width: Int,
    height: Int,
    postProcessingSupported: Boolean,
    maxDimension: Int,
): Pair<Int, Int>? {
    if (postProcessingSupported || width <= 0 || height <= 0 || maxDimension <= 0) return null
    val longEdge = maxOf(width, height)
    if (longEdge <= maxDimension) return null
    val scale = maxDimension.toFloat() / longEdge
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

/**
 * Pure-Kotlin policy deciding whether to attach Filament's native
 * `SwapChain.setFrameCompletedCallback` (`EGLSyncKHR`/`GLSync` fence wait) for the one-shot
 * first-frame signal. Software OpenGL ES renderers (`postProcessingSupported == false`) instead
 * dispatch the one-shot signal on the main Handler after `renderer.endFrame()` returns.
 */
internal fun shouldUseNativeFirstFrameCallback(
    postProcessingSupported: Boolean,
): Boolean = postProcessingSupported

/**
 * Executes a blocking teardown/close [action] on a daemon thread and waits at most [timeoutMs] ms
 * for completion, returning `true` if [action] finished within the budget or `false` if it timed
 * out (invoking [onTimeout]). Used by instrumentation teardown to prevent an abandoned Filament
 * SwapChain from wedging `ActivityScenario.close()` indefinitely after `PAUSED`.
 */
internal fun runBoundedCloseAction(
    timeoutMs: Long,
    threadName: String = "bounded-close",
    action: () -> Unit,
    onError: (Throwable) -> Unit = {},
    onTimeout: () -> Unit = {},
): Boolean {
    val latch = java.util.concurrent.CountDownLatch(1)
    val worker = Thread(
        {
            try {
                action()
            } catch (t: Throwable) {
                onError(t)
            } finally {
                latch.countDown()
            }
        },
        threadName,
    ).apply {
        isDaemon = true
    }
    worker.start()
    val completed = try {
        latch.await(timeoutMs.coerceAtLeast(1L), java.util.concurrent.TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
    if (!completed) {
        onTimeout()
    }
    return completed
}

/**
 * Decodes [StudioBackdropMode]'s display-sRGB backdrop channels to linear RGB for Filament's
 * [Skybox.Builder.color], matching the ES 3.0 linear HDR path in `resolveGlesClearColor`.
 * Filament's `ColorGrading` stage always performs linear-to-sRGB encoding on the main 3D view.
 */
internal fun resolveStudioBackdropLinearColor(mode: StudioBackdropMode): FloatArray = floatArrayOf(
    DynamicSH.srgbToLinear(mode.clearR.coerceIn(0f, 1f).toDouble()).toFloat(),
    DynamicSH.srgbToLinear(mode.clearG.coerceIn(0f, 1f).toDouble()).toFloat(),
    DynamicSH.srgbToLinear(mode.clearB.coerceIn(0f, 1f).toDouble()).toFloat(),
)

/**
 * Pure-JVM coordinator for `SurfaceHolder.Callback` reattach cleanup, duplicate-callback
 * prevention, and holder-identity gating across surface replacement transitions.
 */
internal object SurfaceCallbackPolicy {
    inline fun <V : Any, H : Any> attach(
        previousSurface: V?,
        newSurface: V,
        holderOf: (V) -> H,
        removeCallback: (H) -> Unit,
        addCallback: (H) -> Unit,
        onReplaceSurface: () -> Unit,
        onAttachSurface: (V) -> Unit,
    ) {
        if (previousSurface != null && previousSurface !== newSurface) {
            removeCallback(holderOf(previousSurface))
            onReplaceSurface()
        }
        onAttachSurface(newSurface)
        val newHolder = holderOf(newSurface)
        removeCallback(newHolder)
        addCallback(newHolder)
    }

    fun <H : Any> shouldHandleCallback(
        destroyed: Boolean,
        callbackHolder: H,
        attachedHolder: H?,
    ): Boolean = !destroyed && callbackHolder === attachedHolder
}
