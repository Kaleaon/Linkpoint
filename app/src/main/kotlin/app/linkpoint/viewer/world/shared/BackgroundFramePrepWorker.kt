package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.PredictiveTextureRequest
import app.linkpoint.core.scene.PredictiveTextureUsage
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Single-thread background scene preparation worker shared by both OpenGL ES and Filament.
 *
 * Offloads spatial octree frustum culling and candidate sorting from the frame loop so dense
 * regions keep smooth frame pacing while the latest prepared snapshot swaps lock-free via
 * `@Volatile` onto the render thread.
 */
class BackgroundFramePrepWorker(
    threadName: String = "linkpoint-frame-prep",
    private val tidProvider: () -> Int = { 0 },
    private val onWorkerThreadStarted: ((Int) -> Unit)? = null,
) {
    data class PreparedScene(
        val sceneVersion: Long,
        val camPos: Vec3,
        val camForward: Vec3 = DEFAULT_CAM_FORWARD,
        val drawDistanceMeters: Float,
        val isMouselook: Boolean,
        val filter: RenderDebugFilter,
        val selfLocalId: Long?,
        val blacklistVersion: Long = 0L,
        val culling: SceneCullingResult,
        val minScreenSizePx: Float = 0f,
        val viewportHeightPx: Int = 0,
        val fovYDegrees: Float = SharedSceneCuller.DEFAULT_FOV_Y_DEGREES,
        val exemptLocalIds: Set<Long> = emptySet(),
        val meshDecodeVersion: Long = 0L,
    ) {
        fun matches(
            sceneVersion: Long,
            camPos: Vec3,
            drawDistanceMeters: Float,
            isMouselook: Boolean,
            filter: RenderDebugFilter,
            selfLocalId: Long?,
            blacklistVersion: Long = 0L,
            toleranceMetersSq: Float = 2.25f,
            camForward: Vec3 = DEFAULT_CAM_FORWARD,
            minForwardDot: Float = DEFAULT_FORWARD_DOT_THRESHOLD,
            minScreenSizePx: Float = 0f,
            viewportHeightPx: Int = 0,
            fovYDegrees: Float = SharedSceneCuller.DEFAULT_FOV_Y_DEGREES,
            exemptLocalIds: Set<Long> = emptySet(),
            meshDecodeVersion: Long = 0L,
        ): Boolean {
            if (this.sceneVersion != sceneVersion) return false
            if (this.blacklistVersion != blacklistVersion) return false
            if (this.meshDecodeVersion != meshDecodeVersion) return false
            if (this.drawDistanceMeters != drawDistanceMeters) return false
            if (this.isMouselook != isMouselook) return false
            if (this.filter != filter) return false
            if (this.selfLocalId != selfLocalId) return false
            if (!(abs(this.minScreenSizePx - minScreenSizePx) <= MIN_SCREEN_SIZE_PX_TOLERANCE)) return false
            if (abs(this.viewportHeightPx - viewportHeightPx) > VIEWPORT_HEIGHT_TOLERANCE_PX) return false
            if (!(abs(this.fovYDegrees - fovYDegrees) <= FOV_TOLERANCE_DEGREES)) return false
            if (this.exemptLocalIds != exemptLocalIds) return false
            val normalizedForward = normalizeForward(camForward)
            if (this.camForward.dot(normalizedForward) < minForwardDot) return false
            val dx = this.camPos.x - camPos.x
            val dy = this.camPos.y - camPos.y
            val dz = this.camPos.z - camPos.z
            return (dx * dx + dy * dy + dz * dz) <= toleranceMetersSq
        }
    }

    /** One queued predictive preload texture ID paired with its merged [PredictiveTextureUsageHint]. */
    data class QueuedPreloadRequest(
        val textureId: UUID,
        val usageHint: PredictiveTextureUsageHint = PredictiveTextureUsageHint.SRGB_COLOR,
    )

    /** One queued predictive preload entry carrying texture ID, semantic color usage, and merged usage hint. */
    data class QueuedPreload(
        val textureId: UUID,
        val usage: PredictiveTextureUsage = PredictiveTextureUsage.SRGB_COLOR,
        val usageHint: PredictiveTextureUsageHint = PredictiveTextureUsageHint.fromUsage(usage),
    )

    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(
                {
                    onWorkerThreadStarted?.let { callback ->
                        val _ = runCatching {
                            val tid = tidProvider()
                            if (tid > 0) {
                                callback(tid)
                            }
                        }
                    }
                    r.run()
                },
                threadName,
            ).apply { isDaemon = true }
        }
    private val busy = AtomicBoolean(false)
    private val preloadBusy = AtomicBoolean(false)
    private val preloadQueueLock = Any()
    private val queuedPreloads = ArrayDeque<QueuedPreload>()

    @Volatile private var closed = false

    @Volatile private var latest: PreparedScene? = null

    /** Submit an async octree culling job if idle; drops duplicate overlapping work. */
    fun schedule(
        scene: SceneStore,
        camPos: Vec3,
        drawDistanceMeters: Float,
        culler: FrustumCuller?,
        filter: RenderDebugFilter,
        selfLocalId: Long?,
        isMouselook: Boolean,
        waterHiddenLocalIds: Set<Long>,
        isJellyDolledSnapshot: Set<Long>,
        derenderedIds: Set<UUID> = emptySet(),
        selfAvatarId: UUID? = null,
        blacklistVersion: Long = 0L,
        camForward: Vec3 = DEFAULT_CAM_FORWARD,
        minScreenSizePx: Float = 0f,
        viewportHeightPx: Int = 0,
        fovYDegrees: Float = SharedSceneCuller.DEFAULT_FOV_Y_DEGREES,
        exemptLocalIds: Set<Long> = emptySet(),
        priorVisibleLocalIds: Set<Long> = emptySet(),
        meshDecodeVersion: Long = 0L,
        isHeadRiggedMesh: (UUID) -> Boolean = { false },
    ) {
        if (closed || !busy.compareAndSet(false, true)) return
        val versionAtStart = scene.structuralVersion
        val normalizedForward = normalizeForward(camForward)
        val hiddenCopy = if (waterHiddenLocalIds.isEmpty()) emptySet() else HashSet(waterHiddenLocalIds)
        val derenderedCopy = if (derenderedIds.isEmpty()) emptySet() else HashSet(derenderedIds)
        val exemptCopy = if (exemptLocalIds.isEmpty()) emptySet() else HashSet(exemptLocalIds)
        val priorVisibleCopy = if (priorVisibleLocalIds.isEmpty()) emptySet() else HashSet(priorVisibleLocalIds)
        runCatching {
            executor.execute {
                try {
                    if (closed) return@execute
                    val result =
                        SharedSceneCuller.collectCandidates(
                            scene = scene,
                            camX = camPos.x,
                            camY = camPos.y,
                            camZ = camPos.z,
                            drawDistanceMeters = drawDistanceMeters,
                            culler = culler,
                            filter = filter,
                            selfLocalId = selfLocalId,
                            isMouselook = isMouselook,
                            waterHiddenLocalIds = hiddenCopy,
                            isJellyDolled = { id -> id in isJellyDolledSnapshot },
                            derenderedIds = derenderedCopy,
                            selfAvatarId = selfAvatarId,
                            minScreenSizePx = minScreenSizePx,
                            viewportHeightPx = viewportHeightPx,
                            fovYDegrees = fovYDegrees,
                            exemptLocalIds = exemptCopy,
                            priorVisibleLocalIds = priorVisibleCopy,
                            isHeadRiggedMesh = isHeadRiggedMesh,
                        )
                    if (!closed) {
                        latest =
                            PreparedScene(
                                sceneVersion = versionAtStart,
                                camPos = camPos,
                                camForward = normalizedForward,
                                drawDistanceMeters = drawDistanceMeters,
                                isMouselook = isMouselook,
                                filter = filter,
                                selfLocalId = selfLocalId,
                                blacklistVersion = blacklistVersion,
                                culling = result,
                                minScreenSizePx = minScreenSizePx,
                                viewportHeightPx = viewportHeightPx,
                                fovYDegrees = fovYDegrees,
                                exemptLocalIds = exemptCopy,
                                meshDecodeVersion = meshDecodeVersion,
                            )
                    }
                } finally {
                    busy.set(false)
                }
            }
        }.onFailure {
            busy.set(false)
        }
    }

    /** Consume and clear the latest prepared result if it matches current scene & camera cell. */
    fun consumeIfFresh(
        sceneVersion: Long,
        camPos: Vec3,
        drawDistanceMeters: Float,
        isMouselook: Boolean,
        filter: RenderDebugFilter,
        selfLocalId: Long?,
        blacklistVersion: Long = 0L,
        camForward: Vec3 = DEFAULT_CAM_FORWARD,
        minScreenSizePx: Float = 0f,
        viewportHeightPx: Int = 0,
        fovYDegrees: Float = SharedSceneCuller.DEFAULT_FOV_Y_DEGREES,
        exemptLocalIds: Set<Long> = emptySet(),
        meshDecodeVersion: Long = 0L,
    ): SceneCullingResult? {
        val snap = latest ?: return null
        if (!snap.matches(
                sceneVersion = sceneVersion,
                camPos = camPos,
                drawDistanceMeters = drawDistanceMeters,
                isMouselook = isMouselook,
                filter = filter,
                selfLocalId = selfLocalId,
                blacklistVersion = blacklistVersion,
                camForward = camForward,
                minScreenSizePx = minScreenSizePx,
                viewportHeightPx = viewportHeightPx,
                fovYDegrees = fovYDegrees,
                exemptLocalIds = exemptLocalIds,
                meshDecodeVersion = meshDecodeVersion,
            )
        ) {
            return null
        }
        latest = null
        return snap.culling
    }

    /**
     * Submit an async predictive texture preload pass (indexed [PredictiveTexturePreloader.tick] +
     * [SharedRenderResourcePool.pumpAsyncStreams]) if idle; drops overlapping submissions while a
     * prior preload pass is still running so work never backs up.
     *
     * Returns `true` if the task was scheduled, `false` if dropped or already shut down.
     */
    fun schedulePredictivePreload(
        preloader: PredictiveTexturePreloader,
        pose: CameraPose,
        aspect: Float,
        viewportFovDegrees: Float,
        drawDistanceMeters: Float,
        scene: SceneStore,
        selfId: UUID?,
        nowMs: Long,
        sharedPool: SharedRenderResourcePool? = null,
        textureFetcher: TextureFetcher? = null,
        peekMaterial: (UUID) -> GltfMaterial? = { null },
        isTextureAlreadyReadyOrQueued: (UUID) -> Boolean = { false },
        isTextureAlreadyReadyOrQueuedForUsage: ((UUID, PredictiveTextureUsage) -> Boolean)? = null,
        requestMip: ((UUID, Int) -> Boolean)? = null,
        requestMipWithHint: ((PredictiveTextureRequest) -> Boolean)? = null,
        decodedMipsCount: () -> Long = { textureFetcher?.preloadedMipCount ?: 0L },
        upgradedMipsCount: () -> Long = { textureFetcher?.upgradedToFullCount ?: 0L },
        batterySaver: Boolean = false,
    ): Boolean {
        if (closed || !preloadBusy.compareAndSet(false, true)) return false
        val effectiveRequestMipWithHint: (PredictiveTextureRequest) -> Boolean =
            when {
                requestMipWithHint != null -> requestMipWithHint

                requestMip != null -> { req -> requestMip(req.textureId, req.targetMaxDimension) }

                sharedPool != null && textureFetcher != null -> { req ->
                    sharedPool.prefetchTextureMipAsync(
                        fetcher = textureFetcher,
                        id = req.textureId,
                        targetMaxDimension = req.targetMaxDimension,
                        priorityScore = req.priorityScore,
                        usageHint = req.usageHint,
                    )
                }

                else -> { _ -> false }
            }
        var submitted = false
        runCatching {
            executor.execute {
                try {
                    if (closed) return@execute
                    val queued =
                        preloader.tick(
                            pose = pose,
                            aspect = aspect,
                            viewportFovDegrees = viewportFovDegrees,
                            drawDistanceMeters = drawDistanceMeters,
                            scene = scene,
                            selfId = selfId,
                            nowMs = nowMs,
                            peekMaterial = peekMaterial,
                            isTextureAlreadyReadyOrQueued = isTextureAlreadyReadyOrQueued,
                            isTextureAlreadyReadyOrQueuedForUsage = isTextureAlreadyReadyOrQueuedForUsage,
                            requestMipWithHint = effectiveRequestMipWithHint,
                            decodedMipsCount = decodedMipsCount,
                            upgradedMipsCount = upgradedMipsCount,
                            batterySaver = batterySaver,
                        )
                    if (closed) return@execute
                    if (sharedPool != null && textureFetcher != null) {
                        val _ = sharedPool.pumpAsyncStreams(textureFetcher)
                    }
                    if (queued.isNotEmpty() && !closed && preloader.enabled) {
                        synchronized(preloadQueueLock) {
                            if (!closed && preloader.enabled) {
                                for (req in queued) {
                                    if (queuedPreloads.size >= MAX_QUEUED_PRELOAD_IDS) {
                                        val _ = queuedPreloads.removeFirst()
                                    }
                                    queuedPreloads.addLast(QueuedPreload(req.textureId, req.usage, req.usageHint))
                                }
                            }
                        }
                    }
                } finally {
                    preloadBusy.set(false)
                }
            }
            submitted = true
        }.onFailure {
            preloadBusy.set(false)
        }
        return submitted
    }

    /** Drain up to [maxCount] queued predictive preload requests (ID + usage hint) from off-thread passes. */
    fun drainQueuedPreloadRequests(maxCount: Int = MAX_QUEUED_PRELOAD_IDS): List<QueuedPreloadRequest> = drainQueuedPreloads(maxCount).map { QueuedPreloadRequest(it.textureId, it.usageHint) }

    /** Drain up to [maxCount] texture IDs newly queued by off-thread predictive preload passes. */
    fun drainQueuedPreloadIds(maxCount: Int = MAX_QUEUED_PRELOAD_IDS): List<UUID> = drainQueuedPreloads(maxCount).map { it.textureId }

    /** Drain up to [maxCount] queued preload entries with their color-usage hints into [out]. */
    fun drainQueuedPreloadIds(
        out: MutableCollection<QueuedPreload>,
        maxCount: Int = MAX_QUEUED_PRELOAD_IDS,
    ): Int {
        if (maxCount <= 0) return 0
        synchronized(preloadQueueLock) {
            if (queuedPreloads.isEmpty()) return 0
            val count = minOf(maxCount, queuedPreloads.size)
            repeat(count) {
                val _ = out.add(queuedPreloads.removeFirst())
            }
            return count
        }
    }

    /** Drain up to [maxCount] queued preload entries carrying texture IDs and color-usage hints. */
    fun drainQueuedPreloads(maxCount: Int = MAX_QUEUED_PRELOAD_IDS): List<QueuedPreload> {
        if (maxCount <= 0) return emptyList()
        val out = ArrayList<QueuedPreload>(minOf(maxCount, MAX_QUEUED_PRELOAD_IDS))
        val _ = drainQueuedPreloadIds(out, maxCount)
        return out
    }

    /** Discard any buffered preload texture IDs (e.g. when preloading is toggled off). */
    fun clearQueuedPreloadIds() {
        synchronized(preloadQueueLock) {
            queuedPreloads.clear()
        }
    }

    fun invalidate() {
        latest = null
        clearQueuedPreloadIds()
    }

    fun shutdown() {
        closed = true
        latest = null
        clearQueuedPreloadIds()
        executor.shutdownNow()
    }

    internal fun awaitIdleForTest(timeoutMs: Long): Boolean = runCatching {
        executor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
        true
    }.getOrDefault(false)

    internal fun awaitPredictivePreloadIdleForTest(timeoutMs: Long): Boolean = awaitIdleForTest(timeoutMs)

    internal fun awaitTerminationForTest(timeoutMs: Long): Boolean = executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)

    companion object {
        const val MAX_QUEUED_PRELOAD_IDS: Int = 128

        /** Minimum cosine similarity between cached and current camera forward (~4.05°). */
        const val DEFAULT_FORWARD_DOT_THRESHOLD: Float = 0.9975f

        /** Maximum tolerated drift in resolved screen-size pixel threshold before cache invalidation. */
        const val MIN_SCREEN_SIZE_PX_TOLERANCE: Float = 0.05f

        /** Maximum tolerated viewport height change (in pixels) before cache invalidation. */
        const val VIEWPORT_HEIGHT_TOLERANCE_PX: Int = 16

        /** Maximum tolerated vertical FOV change (in degrees) before cache invalidation. */
        const val FOV_TOLERANCE_DEGREES: Float = 1.0f

        val DEFAULT_CAM_FORWARD: Vec3 = Vec3(0f, 1f, 0f)

        /** Safely normalize a forward direction vector, falling back to [DEFAULT_CAM_FORWARD] when degenerate. */
        fun normalizeForward(forward: Vec3): Vec3 {
            val lenSq = forward.x * forward.x + forward.y * forward.y + forward.z * forward.z
            if (!lenSq.isFinite() || lenSq <= 1e-12f) return DEFAULT_CAM_FORWARD
            val invLen = 1f / sqrt(lenSq)
            return Vec3(forward.x * invLen, forward.y * invLen, forward.z * invLen)
        }

        /** Derive normalized camera forward direction from [pose], guarding against `pose.center == pose.eye`. */
        fun cameraForwardFromPose(pose: CameraPose): Vec3 = normalizeForward(
            Vec3(
                pose.center.x - pose.eye.x,
                pose.center.y - pose.eye.y,
                pose.center.z - pose.eye.z,
            ),
        )
    }
}
