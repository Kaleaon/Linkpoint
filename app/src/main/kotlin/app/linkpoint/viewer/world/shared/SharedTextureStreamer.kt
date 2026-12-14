package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.viewer.world.NativeBufferPool
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Lifecycle state of a texture managed by [SharedTextureStreamer]. */
enum class TextureStreamState {
    QUEUED,
    STREAMING,
    POOLED_PREVIEW,
    POOLED_FULL,
    FAILED,
}

/** Snapshot of async streaming & priority pre-fetch activity across the shared texture pool. */
data class SharedTextureStreamerStats(
    val queuedCount: Int,
    val activeCount: Int,
    val readyForGpuCount: Int,
    val readyForGpuBytes: Long,
    val asyncStreamsCompleted: Long,
    val asyncPrefetchesCompleted: Long,
    val failedStreams: Long,
)

/**
 * Coordinates asynchronous background texture decoding, off-thread pixel buffer preparation,
 * and priority-based pre-fetching for [SharedRenderResourcePool].
 *
 * Strictly orders visible viewport textures (`TIER_SELF_AVATAR` -> `TIER_OTHER_AVATAR_OR_HUD` ->
 * `TIER_WORLD_NEAR` -> `TIER_WORLD_DISTANT`) ahead of outer-frustum predictive pre-fetches
 * (`TIER_PREVIEW_MIP`), and stages decoded entries into a priority [readyForGpuQueue] so both
 * Filament and OpenGL ES upload visible textures into GPU memory before drawing.
 */
class SharedTextureStreamer internal constructor(
    private val pool: SharedRenderResourcePool,
    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "linkpoint-shared-tex-stream").apply { isDaemon = true }
    },
    private val ownsExecutor: Boolean = true,
) {
    private data class StreamTrack(
        val id: UUID,
        @Volatile var priorityTier: Int,
        @Volatile var distanceSq: Float,
        @Volatile var targetMaxDimension: Int,
        @Volatile var highPriority: Boolean,
        @Volatile var prepareTopDownSlab: Boolean,
        @Volatile var isPrefetchOnly: Boolean,
        @Volatile var status: TextureStreamState,
        @Volatile var activeDispatchedDim: Int = 0,
    )

    private val pendingQueue = PriorityTextureLoadQueue()
    private val readyForGpuQueue = PriorityTextureLoadQueue()
    private val readyBytesLock = Any()
    private val readyEntryBytes = HashMap<UUID, Long>()
    private var _readyForGpuBytes: Long = 0L

    @Volatile var maxReadyForGpuBytes: Long = DEFAULT_MAX_READY_FOR_GPU_BYTES
    private val tracks = ConcurrentHashMap<UUID, StreamTrack>()
    private val activeIds = ConcurrentHashMap.newKeySet<UUID>()

    private val completedStreams = AtomicLong(0L)
    private val completedPrefetches = AtomicLong(0L)
    private val failedCount = AtomicLong(0L)

    /** Current bytes of unread decoded textures waiting in [readyForGpuQueue]. */
    val readyForGpuBytes: Long
        get() = synchronized(readyBytesLock) { _readyForGpuBytes }

    @Volatile
    var onTexturePooled: ((UUID, SharedTextureEntry) -> Unit)? = null

    fun streamState(id: UUID): TextureStreamState? = tracks[id]?.status

    /**
     * Request a texture stream for a visible (or soon-to-be-drawn) object.
     *
     * Returns an already-pooled [SharedTextureEntry] immediately if present (which may be a
     * lower-resolution preview mip while a higher-resolution decode continues asynchronously).
     */
    fun requestStreamAsync(
        fetcher: TextureFetcher,
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int = fetcher.maxDimension,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
        prepareTopDownSlab: Boolean = false,
        enqueueGpuUploadIfPooled: Boolean = false,
    ): SharedTextureEntry? {
        val safeTarget = targetMaxDimension.coerceIn(TextureFetcher.MIN_PRELOAD_MIP_DIM.coerceAtMost(fetcher.maxDimension), fetcher.maxDimension.coerceAtLeast(1))
        val safeDistSq = if (distanceSq.isFinite() && distanceSq >= 0f) distanceSq else 0f
        var currentPooled = pool.peekTexture(id)
        if (currentPooled != null && !currentPooled.data.isPreviewMip && currentPooled.data.targetMaxDimension >= safeTarget) {
            if (enqueueGpuUploadIfPooled) {
                enqueueReadyForGpuBounded(
                    id = id,
                    priorityTier = priorityTier,
                    distanceSq = safeDistSq,
                    targetMaxDimension = currentPooled.data.targetMaxDimension,
                    highPriority = highPriority,
                    entryBytes = currentPooled.totalBytes,
                )
            }
            tracks[id]?.status = TextureStreamState.POOLED_FULL
            return pool.getTexture(id)
        }

        // Non-blocking check if fetcher already finished decoding in memory.
        val alreadyFull = fetcher.peek(id)
        if (alreadyFull != null && !alreadyFull.isPreviewMip && alreadyFull.targetMaxDimension >= safeTarget) {
            val stored = pool.putTexture(id, alreadyFull)
            if (pool.peekTexture(id)?.data === alreadyFull) {
                fetcher.release(id)
            }
            tracks[id]?.status = TextureStreamState.POOLED_FULL
            if (enqueueGpuUploadIfPooled) {
                enqueueReadyForGpuBounded(
                    id = id,
                    priorityTier = priorityTier,
                    distanceSq = safeDistSq,
                    targetMaxDimension = alreadyFull.targetMaxDimension,
                    highPriority = highPriority,
                    entryBytes = stored.totalBytes,
                )
            }
            completedStreams.incrementAndGet()
            return stored
        }

        if (currentPooled != null && enqueueGpuUploadIfPooled) {
            enqueueReadyForGpuBounded(
                id = id,
                priorityTier = priorityTier,
                distanceSq = safeDistSq,
                targetMaxDimension = currentPooled.data.targetMaxDimension,
                highPriority = highPriority,
                entryBytes = currentPooled.totalBytes,
            )
        } else if (currentPooled == null) {
            fetcher.peekMip(id)?.let { mip ->
                val storedMip = pool.putTexture(id, mip)
                if (pool.peekTexture(id)?.data === mip) {
                    fetcher.releaseMip(id)
                }
                if (enqueueGpuUploadIfPooled) {
                    enqueueReadyForGpuBounded(
                        id = id,
                        priorityTier = priorityTier,
                        distanceSq = safeDistSq,
                        targetMaxDimension = mip.targetMaxDimension,
                        highPriority = highPriority,
                        entryBytes = storedMip.totalBytes,
                    )
                }
                currentPooled = storedMip
            }
        }

        val existingTrack = tracks[id]
        if (existingTrack != null) {
            if (existingTrack.status == TextureStreamState.FAILED) return currentPooled
            val upgradedNeed = safeTarget > existingTrack.targetMaxDimension ||
                priorityTier < existingTrack.priorityTier ||
                existingTrack.isPrefetchOnly
            existingTrack.priorityTier = minOf(existingTrack.priorityTier, priorityTier)
            existingTrack.distanceSq = minOf(existingTrack.distanceSq, safeDistSq)
            existingTrack.targetMaxDimension = maxOf(existingTrack.targetMaxDimension, safeTarget)
            existingTrack.highPriority = existingTrack.highPriority || highPriority
            existingTrack.prepareTopDownSlab = existingTrack.prepareTopDownSlab || prepareTopDownSlab
            existingTrack.isPrefetchOnly = false
            if (!upgradedNeed && existingTrack.status == TextureStreamState.STREAMING && existingTrack.activeDispatchedDim >= safeTarget) {
                return currentPooled
            }
            if (existingTrack.status == TextureStreamState.STREAMING && existingTrack.activeDispatchedDim >= existingTrack.targetMaxDimension) {
                return currentPooled
            }
            existingTrack.status = TextureStreamState.QUEUED
        } else {
            tracks[id] = StreamTrack(
                id = id,
                priorityTier = priorityTier,
                distanceSq = safeDistSq,
                targetMaxDimension = safeTarget,
                highPriority = highPriority,
                prepareTopDownSlab = prepareTopDownSlab,
                isPrefetchOnly = false,
                status = if (currentPooled?.data?.isPreviewMip == true) TextureStreamState.POOLED_PREVIEW else TextureStreamState.QUEUED,
            )
        }
        pendingQueue.enqueue(id, priorityTier, safeDistSq, safeTarget, highPriority)
        return currentPooled
    }

    /**
     * Enqueue a lower-priority predictive mip pre-fetch for an object approaching the viewport.
     * Returns `true` if newly queued (never duplicates active/pooled entries or preempts visible textures).
     */
    fun prefetchMipAsync(
        fetcher: TextureFetcher,
        id: UUID,
        targetMaxDimension: Int = TextureFetcher.DEFAULT_PRELOAD_MIP_DIM,
        priorityScore: Float = 0f,
        prepareTopDownSlab: Boolean = false,
    ): Boolean {
        if (pool.peekTexture(id) != null) return false
        val existing = tracks[id]
        if (existing != null) return false
        if (fetcher.hasAny(id)) return false
        val safeTarget = targetMaxDimension.coerceIn(
            TextureFetcher.MIN_PRELOAD_MIP_DIM.coerceAtMost(fetcher.maxDimension),
            fetcher.maxDimension.coerceAtLeast(1),
        )
        val safeScore = if (priorityScore.isFinite() && priorityScore >= 0f) priorityScore else 0f
        tracks[id] = StreamTrack(
            id = id,
            priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
            distanceSq = safeScore,
            targetMaxDimension = safeTarget,
            highPriority = false,
            prepareTopDownSlab = prepareTopDownSlab,
            isPrefetchOnly = true,
            status = TextureStreamState.QUEUED,
        )
        pendingQueue.enqueue(
            id = id,
            priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
            distanceSq = safeScore,
            targetMaxDimension = safeTarget,
            highPriority = false,
        )
        return true
    }

    /**
     * Dispatch queued async texture decodes in strict priority order.
     *
     * Visible requirements (`priorityTier <= TIER_WORLD_DISTANT`) always dispatch ahead of
     * predictive pre-fetches; outer-frustum pre-fetches pause when [maxConcurrentPrefetchActive]
     * streams are already in flight so viewport textures never contend with background preloads.
     */
    fun pumpAsyncStreams(
        fetcher: TextureFetcher,
        maxDispatches: Int = DEFAULT_MAX_DISPATCHES,
        maxConcurrentPrefetchActive: Int = DEFAULT_MAX_CONCURRENT_PREFETCH_ACTIVE,
        prepareTopDownSlab: Boolean = false,
    ): Int {
        if (maxDispatches <= 0) return 0
        if (readyForGpuBytes >= maxReadyForGpuBytes) return 0
        var dispatched = 0
        while (dispatched < maxDispatches) {
            if (readyForGpuBytes >= maxReadyForGpuBytes) break
            val req = pendingQueue.pollNext() ?: break
            val isPrefetchTier = req.priorityTier >= PriorityTextureLoadQueue.TIER_PREVIEW_MIP
            if (isPrefetchTier && activeIds.size >= maxConcurrentPrefetchActive) {
                pendingQueue.enqueue(req.id, req.priorityTier, req.distanceSq, req.targetMaxDimension, req.highPriority)
                break
            }
            val track = tracks[req.id]
            val wantTopDown = prepareTopDownSlab || (track?.prepareTopDownSlab == true)
            val pooled = pool.peekTexture(req.id)
            if (pooled != null && !pooled.data.isPreviewMip && pooled.data.targetMaxDimension >= req.targetMaxDimension) {
                track?.status = TextureStreamState.POOLED_FULL
                enqueueReadyForGpuBounded(
                    id = req.id,
                    priorityTier = req.priorityTier,
                    distanceSq = req.distanceSq,
                    targetMaxDimension = pooled.data.targetMaxDimension,
                    highPriority = req.highPriority,
                    entryBytes = pooled.totalBytes,
                )
                continue
            }
            if (isPrefetchTier && pooled != null) {
                track?.status = if (pooled.data.isPreviewMip) TextureStreamState.POOLED_PREVIEW else TextureStreamState.POOLED_FULL
                continue
            }
            if (track != null && track.status == TextureStreamState.STREAMING && track.activeDispatchedDim >= req.targetMaxDimension) {
                continue
            }

            if (track != null) {
                track.status = TextureStreamState.STREAMING
                track.activeDispatchedDim = req.targetMaxDimension
                track.prepareTopDownSlab = wantTopDown
            }
            activeIds.add(req.id)

            val started = if (isPrefetchTier) {
                fetcher.observeMipAsync(
                    id = req.id,
                    targetMaxDimension = req.targetMaxDimension,
                    onReady = { decoded -> onDecodedReady(fetcher, req, decoded, wantTopDown, isPrefetch = true) },
                    onFailed = { onStreamFailed(req.id) },
                )
            } else {
                if (req.highPriority && pooled == null && !fetcher.hasAny(req.id)) {
                    fetcher.observeMipAsync(
                        id = req.id,
                        targetMaxDimension = TextureFetcher.AVATAR_PRELOAD_MIP_DIM.coerceAtMost(req.targetMaxDimension),
                        onReady = { mipDecoded -> onDecodedReady(fetcher, req, mipDecoded, wantTopDown, isPrefetch = false) },
                        onFailed = {},
                    )
                }
                fetcher.observeFullAsync(
                    id = req.id,
                    targetMaxDimension = req.targetMaxDimension,
                    highPriority = req.highPriority,
                    onReady = { decoded -> onDecodedReady(fetcher, req, decoded, wantTopDown, isPrefetch = false) },
                    onFailed = { onStreamFailed(req.id) },
                )
            }
            if (started) {
                dispatched++
            } else {
                activeIds.remove(req.id)
                if (track != null) track.status = TextureStreamState.QUEUED
            }
        }
        return dispatched
    }

    /** Promote an already-pooled texture into the GPU upload queue if present in RAM. */
    fun enqueueReadyForGpuIfPooled(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
    ): Boolean {
        val entry = pool.peekTexture(id) ?: return false
        enqueueReadyForGpuBounded(
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = entry.data.targetMaxDimension,
            highPriority = highPriority,
            entryBytes = entry.totalBytes,
        )
        return true
    }

    /**
     * Drain decoded pooled textures waiting for GPU upload in strict `(priorityTier, distanceSq)`
     * order within caller's budget. Runs [consumer] outside locks on the active GL/Filament thread.
     */
    inline fun drainReadyForGpu(
        maxItems: Int,
        maxPriorityTier: Int = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
        crossinline shouldContinue: () -> Boolean,
        crossinline consumer: (PriorityTextureLoadQueue.Request, SharedTextureEntry) -> Boolean,
    ): Int {
        if (maxItems <= 0) return 0
        var uploaded = 0
        while (uploaded < maxItems && shouldContinue()) {
            val req = pollNextReadyForGpu(maxPriorityTier) ?: break
            val entry = peekReadyEntry(req.id) ?: continue
            uploaded++
            if (!consumer(req, entry)) break
        }
        return uploaded
    }

    fun pollNextReadyForGpu(maxPriorityTier: Int = PriorityTextureLoadQueue.TIER_PREVIEW_MIP): PriorityTextureLoadQueue.Request? {
        val req = readyForGpuQueue.pollNext(maxPriorityTier) ?: return null
        untrackReadyBytes(req.id)
        return req
    }

    fun requeueReadyForGpu(req: PriorityTextureLoadQueue.Request) {
        val entryBytes = pool.peekTexture(req.id)?.totalBytes ?: 0L
        enqueueReadyForGpuBounded(
            id = req.id,
            priorityTier = req.priorityTier,
            distanceSq = req.distanceSq,
            targetMaxDimension = req.targetMaxDimension,
            highPriority = req.highPriority,
            entryBytes = entryBytes,
        )
    }

    internal fun onTextureConsumed(id: UUID) {
        val _ = readyForGpuQueue.remove(id)
        untrackReadyBytes(id)
        if (!activeIds.contains(id)) {
            val _ = tracks.remove(id)
        }
    }

    internal fun onTexturePurged(id: UUID) {
        val _ = pendingQueue.remove(id)
        val _ = readyForGpuQueue.remove(id)
        untrackReadyBytes(id)
        val _ = tracks.remove(id)
        val _ = activeIds.remove(id)
    }

    fun isVisibleTrack(id: UUID): Boolean = tracks[id]?.let { !it.isPrefetchOnly } ?: false

    fun peekReadyEntry(id: UUID): SharedTextureEntry? = pool.peekTexture(id)

    private fun enqueueReadyForGpuBounded(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int,
        highPriority: Boolean,
        entryBytes: Long,
    ) {
        val safeBytes = entryBytes.coerceAtLeast(0L)
        val evictedIds = ArrayList<UUID>()
        readyForGpuQueue.enqueue(id, priorityTier, distanceSq, targetMaxDimension, highPriority)
        synchronized(readyBytesLock) {
            val prev = readyEntryBytes.put(id, safeBytes) ?: 0L
            _readyForGpuBytes = (_readyForGpuBytes - prev + safeBytes).coerceAtLeast(0L)
            val cap = maxReadyForGpuBytes.coerceAtLeast(SharedRenderResourcePool.MIN_POOL_BYTES)
            while (_readyForGpuBytes > cap) {
                val victim = readyForGpuQueue.pollLowestPriority(excludeId = id) ?: break
                val victimBytes = readyEntryBytes.remove(victim.id) ?: 0L
                _readyForGpuBytes = (_readyForGpuBytes - victimBytes).coerceAtLeast(0L)
                evictedIds += victim.id
            }
        }
        for (victimId in evictedIds) {
            pool.evictUnpinnedTexture(victimId)
            if (!activeIds.contains(victimId)) {
                tracks.remove(victimId)
            }
        }
    }

    private fun untrackReadyBytes(id: UUID) {
        synchronized(readyBytesLock) {
            val removed = readyEntryBytes.remove(id) ?: 0L
            if (removed > 0L) {
                _readyForGpuBytes = (_readyForGpuBytes - removed).coerceAtLeast(0L)
            }
        }
    }

    private fun onDecodedReady(
        fetcher: TextureFetcher,
        req: PriorityTextureLoadQueue.Request,
        decoded: TextureData,
        @Suppress("UNUSED_PARAMETER") wantTopDown: Boolean,
        isPrefetch: Boolean,
    ) {
        submitOffThread {
            val stored = pool.putTexture(req.id, decoded)
            if (stored.data !== decoded) {
                if (decoded.isPreviewMip) fetcher.releaseMip(req.id) else fetcher.release(req.id)
                if (isPrefetch || !decoded.isPreviewMip) {
                    activeIds.remove(req.id)
                }
                return@submitOffThread
            }
            if (pool.peekTexture(req.id)?.data === decoded) {
                if (decoded.isPreviewMip) fetcher.releaseMip(req.id) else fetcher.release(req.id)
            }
            tracks[req.id]?.let { t ->
                val latestFull = !stored.data.isPreviewMip
                t.status = if (latestFull) TextureStreamState.POOLED_FULL else TextureStreamState.POOLED_PREVIEW
                if (!decoded.isPreviewMip) {
                    activeIds.remove(req.id)
                }
            } ?: run {
                if (!decoded.isPreviewMip) activeIds.remove(req.id)
            }
            if (isPrefetch) {
                activeIds.remove(req.id)
                completedPrefetches.incrementAndGet()
            } else {
                completedStreams.incrementAndGet()
            }
            val currentTrack = tracks[req.id]
            val effectiveTier = currentTrack?.priorityTier ?: req.priorityTier
            val effectiveDistSq = currentTrack?.distanceSq ?: req.distanceSq
            val effectiveHighPrio = currentTrack?.highPriority ?: req.highPriority
            enqueueReadyForGpuBounded(
                id = req.id,
                priorityTier = effectiveTier,
                distanceSq = effectiveDistSq,
                targetMaxDimension = decoded.targetMaxDimension,
                highPriority = effectiveHighPrio,
                entryBytes = stored.totalBytes,
            )
            onTexturePooled?.invoke(req.id, stored)
        }
    }

    private fun onStreamFailed(id: UUID) {
        activeIds.remove(id)
        tracks[id]?.status = TextureStreamState.FAILED
        failedCount.incrementAndGet()
    }

    private fun submitOffThread(task: () -> Unit) {
        runCatching {
            if (!workerExecutor.isShutdown) {
                workerExecutor.execute(task)
            } else {
                task()
            }
        }.onFailure {
            task()
        }
    }

    fun clear() {
        pendingQueue.clear()
        readyForGpuQueue.clear()
        synchronized(readyBytesLock) {
            readyEntryBytes.clear()
            _readyForGpuBytes = 0L
        }
        tracks.clear()
        activeIds.clear()
    }

    fun shutdown() {
        clear()
        if (ownsExecutor) {
            workerExecutor.shutdownNow()
        }
    }

    fun stats(): SharedTextureStreamerStats = SharedTextureStreamerStats(
        queuedCount = pendingQueue.pendingCount,
        activeCount = activeIds.size,
        readyForGpuCount = readyForGpuQueue.pendingCount,
        readyForGpuBytes = readyForGpuBytes,
        asyncStreamsCompleted = completedStreams.get(),
        asyncPrefetchesCompleted = completedPrefetches.get(),
        failedStreams = failedCount.get(),
    )

    companion object {
        const val DEFAULT_MAX_DISPATCHES = 16
        const val DEFAULT_MAX_CONCURRENT_PREFETCH_ACTIVE = 6
        const val DEFAULT_MAX_READY_FOR_GPU_BYTES = 32L * 1024L * 1024L

        /**
         * Borrow a direct native-order staging slab from [stagingPool] and populate it with
         * top-row-first RGBA8 level-0 pixels for Filament from a bottom-up decoded [TextureData].
         *
         * Callers MUST return the returned buffer to [stagingPool] inside Filament's
         * `PixelBufferDescriptor` completion callback (never synchronously after `setImage`).
         */
        fun createFilamentTopDownLevel0Buffer(
            d: TextureData,
            stagingPool: NativeBufferPool,
        ): ByteBuffer {
            val base = d.levels[0]
            val buf = stagingPool.acquire(base.size)
            val rowBytes = d.width * 4
            if (d.height > 1 && base.size == rowBytes * d.height) {
                for (y in d.height - 1 downTo 0) {
                    val _ = buf.put(base, y * rowBytes, rowBytes)
                }
            } else {
                val _ = buf.put(base)
            }
            val _ = buf.flip()
            return buf
        }

        /**
         * Borrow a direct native-order staging slab from [stagingPool] and pack bottom-up RGBA8
         * level-0 pixels into top-row-first native-order 16-bit RGB565 (`Texture.Type.USHORT_565`,
         * 2 bytes/pixel) for Filament.
         *
         * Callers MUST return the returned buffer to [stagingPool] inside Filament's
         * `PixelBufferDescriptor` completion callback (never synchronously after `setImage`).
         */
        fun createFilamentTopDownRgb565Level0Buffer(
            d: TextureData,
            stagingPool: NativeBufferPool,
        ): ByteBuffer {
            val base = d.levels[0]
            val w = d.width
            val h = d.height
            val outBytes = w * h * 2
            val buf = stagingPool.acquire(outBytes)
            val rowBytes = w * 4
            for (y in h - 1 downTo 0) {
                var s = y * rowBytes
                for (x in 0 until w) {
                    val r = (base[s].toInt() and 0xFF) ushr 3
                    val g = (base[s + 1].toInt() and 0xFF) ushr 2
                    val b = (base[s + 2].toInt() and 0xFF) ushr 3
                    val packed = (r shl 11) or (g shl 5) or b
                    val _ = buf.putShort(packed.toShort())
                    s += 4
                }
            }
            val _ = buf.flip()
            return buf
        }
    }
}
