package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.PredictiveTextureUsage
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.SceneStore
import java.util.UUID

/** Shared predictive texture preload scheduler and spare-budget preview-mip warmer. */
class SharedPredictivePreloadCoordinator(
    private val bgPrepWorker: BackgroundFramePrepWorker,
    private val preloader: PredictiveTexturePreloader,
    private val scene: SceneStore,
    private val selfIdProvider: () -> UUID?,
    private val sharedPool: SharedRenderResourcePool,
    private val textureFetcher: TextureFetcher,
    private val peekMaterial: (UUID) -> GltfMaterial?,
    private val maxWarmQueueSize: Int,
    private val useSrgbForColorTextures: Boolean = false,
) {
    /** Resolved backend color space and RGB565 compaction eligibility for one predictive preload item. */
    data class ResolvedColorHint(
        val colorSpace: TextureColorSpace,
        val allowCompactRgb565: Boolean,
    )

    private val predictiveWarmQueue = ArrayDeque<BackgroundFramePrepWorker.QueuedPreload>()
    var lastScheduleNanos: Long = 0L
        private set

    fun resolveHint(usage: PredictiveTextureUsage): ResolvedColorHint = when (usage) {
        PredictiveTextureUsage.SRGB_COLOR ->
            ResolvedColorHint(
                colorSpace = if (useSrgbForColorTextures) TextureColorSpace.SRGB else TextureColorSpace.LINEAR,
                allowCompactRgb565 = true,
            )

        PredictiveTextureUsage.LINEAR_DATA ->
            ResolvedColorHint(
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
            )
    }

    fun clearWarmQueue() = predictiveWarmQueue.clear()

    fun clearAll() {
        predictiveWarmQueue.clear()
        bgPrepWorker.clearQueuedPreloadIds()
    }

    fun scheduleAsync(
        nowNanos: Long,
        allowed: Boolean,
        enabled: Boolean,
        pose: CameraPose,
        aspect: Float,
        fovDegrees: Float,
        drawDistanceMeters: Float,
        batterySaver: Boolean,
        isResidentFull: (UUID) -> Boolean = { false },
        isResidentFullForColorSpace: ((UUID, TextureColorSpace) -> Boolean)? = null,
    ) {
        if (!allowed || !enabled) return
        lastScheduleNanos = nowNanos
        val _ = bgPrepWorker.schedulePredictivePreload(
            preloader = preloader,
            pose = pose,
            aspect = aspect.coerceAtLeast(0.2f),
            viewportFovDegrees = fovDegrees,
            drawDistanceMeters = drawDistanceMeters,
            scene = scene,
            selfId = selfIdProvider(),
            nowMs = System.currentTimeMillis(),
            sharedPool = sharedPool,
            textureFetcher = textureFetcher,
            peekMaterial = peekMaterial,
            isTextureAlreadyReadyOrQueuedForUsage = { id, usage ->
                val targetColorSpace = resolveHint(usage).colorSpace
                val residentFull = isResidentFullForColorSpace?.invoke(id, targetColorSpace) ?: isResidentFull(id)
                residentFull || sharedPool.peekTexture(id) != null || sharedPool.streamState(id) != null || textureFetcher.hasAny(id)
            },
            requestMipWithHint = { req ->
                sharedPool.prefetchTextureMipAsync(
                    fetcher = textureFetcher,
                    id = req.textureId,
                    targetMaxDimension = req.targetMaxDimension,
                    priorityScore = req.priorityScore,
                    usageHint = req.usageHint,
                )
            },
            batterySaver = batterySaver,
        )
    }

    /** Schedule preload planning, drain queued entries, record color hints, warm up to 2 preview mips, and return warmed count. */
    fun run(
        nowNanos: Long,
        allowed: Boolean,
        enabled: Boolean,
        pose: CameraPose,
        aspect: Float,
        fovDegrees: Float,
        drawDistanceMeters: Float,
        batterySaver: Boolean,
        isResidentFull: (UUID) -> Boolean = { false },
        warmReadyPrefetches: (Int) -> Int,
        warmPreviewMip: (UUID) -> Boolean = { false },
        isResident: (UUID) -> Boolean = { false },
        isResidentFullForColorSpace: ((UUID, TextureColorSpace) -> Boolean)? = null,
        recordPrefetchHint: ((UUID, TextureColorSpace, Boolean) -> Unit)? = null,
        warmPreviewMipWithHint: ((UUID, TextureColorSpace, Boolean) -> Boolean)? = null,
        isResidentForColorSpace: ((UUID, TextureColorSpace) -> Boolean)? = null,
        recordPrefetchUsageHint: ((UUID, PredictiveTextureUsageHint) -> Unit)? = null,
        warmPreviewMipWithUsageHint: ((UUID, PredictiveTextureUsageHint) -> Boolean)? = null,
    ): Int {
        if (!enabled) {
            bgPrepWorker.clearQueuedPreloadIds()
            return 0
        }
        scheduleAsync(
            nowNanos = nowNanos,
            allowed = allowed,
            enabled = enabled,
            pose = pose,
            aspect = aspect,
            fovDegrees = fovDegrees,
            drawDistanceMeters = drawDistanceMeters,
            batterySaver = batterySaver,
            isResidentFull = isResidentFull,
            isResidentFullForColorSpace = isResidentFullForColorSpace,
        )
        val drained = ArrayList<BackgroundFramePrepWorker.QueuedPreload>()
        val _ = bgPrepWorker.drainQueuedPreloadIds(drained)
        for (entry in drained) {
            recordPrefetchUsageHint?.invoke(entry.textureId, entry.usageHint)
            if (recordPrefetchHint != null) {
                val hint = resolveHint(entry.usage)
                recordPrefetchHint.invoke(entry.textureId, hint.colorSpace, hint.allowCompactRgb565)
            }
            if (predictiveWarmQueue.size >= maxWarmQueueSize) {
                val _ = predictiveWarmQueue.removeFirst()
            }
            predictiveWarmQueue.addLast(entry)
        }
        val streamerWarmed = warmReadyPrefetches(2)
        val maxWarm = (2 - streamerWarmed).coerceAtLeast(0)
        var warmQueueWarmed = 0
        if (maxWarm > 0 && predictiveWarmQueue.isNotEmpty()) {
            var inspected = 0
            val maxInspect = predictiveWarmQueue.size
            while (warmQueueWarmed < maxWarm && inspected < maxInspect && predictiveWarmQueue.isNotEmpty()) {
                inspected++
                val entry = predictiveWarmQueue.removeFirst()
                val id = entry.textureId
                val hint = resolveHint(entry.usage)
                val full = isResidentFullForColorSpace?.invoke(id, hint.colorSpace) ?: isResidentFull(id)
                if (full) continue
                val warmed = warmPreviewMipWithUsageHint?.invoke(id, entry.usageHint)
                    ?: warmPreviewMipWithHint?.invoke(id, hint.colorSpace, hint.allowCompactRgb565)
                    ?: warmPreviewMip(id)
                if (warmed) {
                    warmQueueWarmed++
                } else {
                    val resident = isResidentForColorSpace?.invoke(id, hint.colorSpace) ?: isResident(id)
                    if ((sharedPool.streamState(id) != null || textureFetcher.hasAny(id)) && !resident) {
                        predictiveWarmQueue.addLast(entry)
                    }
                }
            }
        }
        return streamerWarmed + warmQueueWarmed
    }
}
