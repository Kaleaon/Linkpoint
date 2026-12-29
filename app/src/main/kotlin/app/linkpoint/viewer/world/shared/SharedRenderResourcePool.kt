package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PlanarUvCacheKey
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.world.NativeBufferPool
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Effective VRAM budget delegated to [RenderMemoryBudget.effectiveVramBudgetMb] so all callers
 * resolve identical physical-RAM and heap-aware ceilings from a single canonical table.
 */
internal fun effectiveVramBudgetMb(
    requestedMb: Int,
    maxHeapBytes: Long,
    totalMemBytes: Long = 0L,
    isLowRamDevice: Boolean = false,
): Int = RenderMemoryBudget.effectiveVramBudgetMb(
    requestedMb = requestedMb,
    memoryProfile = DeviceMemoryProfile(
        totalPhysicalRamBytes = totalMemBytes,
        isLowRamDevice = isLowRamDevice,
        maxJavaHeapBytes = maxHeapBytes,
    ),
)

/**
 * Physical-RAM-aware effective VRAM budget: uses [DeviceMemoryProfile.totalPhysicalRamBytes]
 * and [DeviceMemoryProfile.isLowRamDevice] when available so `android:largeHeap="true"` cannot
 * inflate low-RAM devices past safe LMK ceilings.
 */
internal fun effectiveVramBudgetMb(requestedMb: Int, memoryProfile: DeviceMemoryProfile?): Int = RenderMemoryBudget.effectiveVramBudgetMb(
    requestedMb = requestedMb,
    memoryProfile = memoryProfile,
)

/**
 * Backend-agnostic lookup key for tessellated/decoded geometry shared across Filament and OpenGL ES.
 */
sealed interface SharedGeometryKey {
    data class Prim(
        val params: PrimParams,
        val mirrorMask: Int,
        val detail: Int = 24,
        val planarKey: PlanarUvCacheKey? = null,
    ) : SharedGeometryKey
    data class Foliage(
        val pcode: Int,
        val species: Int,
        val detailTier: Int,
        val mirrorMask: Int = 0,
        val terrainKey: Long = 0L,
    ) : SharedGeometryKey
    data class Mesh(
        val assetId: UUID,
        val lod: String,
        val mirrorMask: Int,
        val planarKey: PlanarUvCacheKey? = null,
    ) : SharedGeometryKey
    data class Sculpt(
        val assetId: UUID,
        val type: Int,
        val mirrorMask: Int,
        val gridSize: Int = 32,
        val planarKey: PlanarUvCacheKey? = null,
    ) : SharedGeometryKey
    data class RiggedMesh(
        val assetId: UUID,
        val lod: String,
        val maxBoneIndex: Int,
        val maxBonesLimit: Int = 255,
    ) : SharedGeometryKey {
        companion object {
            val AVATAR_BODY_MESH_ASSET_ID: UUID = UUID.fromString("00000000-0000-4000-8000-0000a0a7a700")
            const val AVATAR_BODY_LOD: String = "body"
        }
    }
}

/**
 * Pre-packed OpenGL ES vertex + index buffers stored in direct native-order [ByteBuffer]s so
 * swapping back to [app.linkpoint.viewer.world.gles.GlesWorldRenderer] uploads directly via
 * `glBufferData` without re-packing attributes or rebuilding bounds.
 *
 * Always call `.duplicate().order(ByteOrder.nativeOrder())` before uploading from [vertexBuffer]
 * or [indexBuffer] so concurrent/repeated reads never mutate shared buffer cursors.
 */
class PackedGlesMeshFace(
    val faceIndex: Int,
    val vertexCount: Int,
    val indexCount: Int,
    val isRigged: Boolean,
    val useUintIndices: Boolean,
    val vertexBuffer: ByteBuffer,
    val indexBuffer: ByteBuffer,
    val boundsCenter: Vec3,
    val boundsHalfExtents: Vec3,
) {
    val byteSize: Long =
        vertexBuffer.capacity().toLong() + indexBuffer.capacity().toLong() + PACKED_OBJECT_OVERHEAD_BYTES

    private companion object {
        const val PACKED_OBJECT_OVERHEAD_BYTES = 96L
    }
}

/**
 * Pre-packed Filament vertex (+ tangent quaternion), optional skinning stream, and index buffers
 * stored in direct native-order [ByteBuffer]s so swapping back to
 * [app.linkpoint.viewer.world.WorldRenderer] uploads directly without re-running `SurfaceOrientation`
 * or re-packing vertex attributes.
 *
 * Always call `.duplicate().order(ByteOrder.nativeOrder())` before passing buffers to Filament's
 * async `setBufferAt` / `setBuffer` APIs so shared cursors remain untouched while commands drain.
 */
class PackedFilamentMeshFace(
    val faceIndex: Int,
    val vertexCount: Int,
    val indexCount: Int,
    val isGpuSkinned: Boolean,
    val useUintIndices: Boolean,
    val vertexBuffer: ByteBuffer,
    val skinBuffer: ByteBuffer?,
    val indexBuffer: ByteBuffer,
    val boundsCenter: FloatArray,
    val boundsHalfExtents: FloatArray,
) {
    val byteSize: Long =
        vertexBuffer.capacity().toLong() +
            (skinBuffer?.capacity()?.toLong() ?: 0L) +
            indexBuffer.capacity().toLong() +
            PACKED_OBJECT_OVERHEAD_BYTES

    private companion object {
        const val PACKED_OBJECT_OVERHEAD_BYTES = 112L
    }
}

/** Pooled decoded texture entry held transiently until GPU upload (or across an explicit backend swap pin). */
class SharedTextureEntry internal constructor(
    val id: UUID,
    val data: TextureData,
    val dataBytes: Long,
) {
    internal val totalBytes: Long
        get() = dataBytes
}

/** Pooled geometry + optional backend-specific pre-packed direct buffer slabs. */
class SharedGeometryEntry internal constructor(
    val key: SharedGeometryKey,
    val faces: List<MeshFace>,
    val cpuBytes: Long,
    internal var glesPacked: List<PackedGlesMeshFace>? = null,
    internal var filamentPacked: List<PackedFilamentMeshFace>? = null,
) {
    internal var glesPackedBytes: Long = glesPacked?.sumOf { it.byteSize } ?: 0L
    internal var filamentPackedBytes: Long = filamentPacked?.sumOf { it.byteSize } ?: 0L

    internal val totalBytes: Long
        get() = cpuBytes + glesPackedBytes + filamentPackedBytes

    fun currentGlesPacked(): List<PackedGlesMeshFace>? = glesPacked

    fun currentFilamentPacked(): List<PackedFilamentMeshFace>? = filamentPacked
}

/** Snapshot of shared pool residency and hit/miss counters for diagnostics & tests. */
data class SharedRenderPoolStats(
    val textureEntries: Int,
    val texturePoolBytes: Long,
    val textureBudgetBytes: Long,
    val textureHits: Long,
    val textureMisses: Long,
    val geometryEntries: Int,
    val geometryPoolBytes: Long,
    val geometryBudgetBytes: Long,
    val geometryHits: Long,
    val geometryMisses: Long,
    val packedHits: Long,
    val streamingQueued: Int = 0,
    val streamingActive: Int = 0,
    val readyForGpuCount: Int = 0,
    val readyForGpuBytes: Long = 0L,
    val asyncStreamsCompleted: Long = 0L,
    val asyncPrefetchesCompleted: Long = 0L,
    val failedStreams: Long = 0L,
)

/**
 * Session-scoped, thread-safe, byte-bounded LRU pool of decoded textures, tessellated/mirrored
 * CPU geometry, pre-packed per-backend direct vertex/index buffer slabs, and reusable native
 * staging buffers.
 *
 * Persisted across `RenderEngineBackend.FILAMENT <-> RenderEngineBackend.OPENGL_ES` swaps so
 * toggling render engines (or triggering auto-fallback) rebuilds the active 3D scene straight
 * from RAM without hitting disk caches, re-decoding JPEG2000 codestreams, re-parsing `.llm`
 * meshes, re-tessellating prims/sculpts, or re-packing vertex attributes.
 */
class SharedRenderResourcePool(
    maxTexturePoolBytes: Long = DEFAULT_MAX_TEXTURE_POOL_BYTES,
    maxGeometryPoolBytes: Long = DEFAULT_MAX_GEOMETRY_POOL_BYTES,
    maxRiggedGeometryPoolBytes: Long = DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES,
    maxTextureStagingPoolBytes: Long = DEFAULT_TEXTURE_STAGING_POOL_BYTES,
    maxGeometryScratchPoolBytes: Long = DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES,
    totalMemBytes: Long = 0L,
    isLowRamDevice: Boolean = false,
    streamerWorkerExecutor: ExecutorService? = null,
) {
    private val textureLock = Any()
    private val geometryLock = Any()
    private val backendSwapPinDepth = AtomicInteger(0)
    private val textureEpoch = AtomicLong(0L)

    internal fun currentTextureEpoch(): Long = textureEpoch.get()

    internal fun advanceTextureEpoch(): Long = synchronized(textureLock) {
        textureEpoch.incrementAndGet()
    }

    @Volatile private var deviceTotalMemBytes: Long = totalMemBytes.coerceAtLeast(0L)

    @Volatile private var deviceIsLowRam: Boolean = isLowRamDevice

    /** Record physical device RAM metadata so [updateVramBudgetMb] enforces physical RAM caps. */
    fun configureDeviceMemory(totalMemBytes: Long, isLowRamDevice: Boolean) {
        deviceTotalMemBytes = totalMemBytes.coerceAtLeast(0L)
        deviceIsLowRam = isLowRamDevice
    }

    @Volatile var maxTexturePoolBytes: Long = maxTexturePoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        private set

    @Volatile var maxGeometryPoolBytes: Long = maxGeometryPoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        private set

    @Volatile var maxRiggedGeometryPoolBytes: Long = maxRiggedGeometryPoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        private set

    /** True while an explicit backend swap pin is active and uploaded CPU/packed entries must stay resident. */
    val isBackendSwapPinned: Boolean
        get() = backendSwapPinDepth.get() > 0

    /** Pin decoded textures and packed geometry in RAM across an explicit backend swap. */
    fun beginBackendSwapPin() {
        backendSwapPinDepth.incrementAndGet()
    }

    /** Release a backend swap pin previously acquired via [beginBackendSwapPin]. */
    fun endBackendSwapPin() {
        backendSwapPinDepth.updateAndGet { depth -> (depth - 1).coerceAtLeast(0) }
    }

    private val textureLru = LinkedHashMap<UUID, SharedTextureEntry>(128, 0.75f, true)
    private var _texturePoolBytes: Long = 0L

    private val geometryLru = LinkedHashMap<SharedGeometryKey, SharedGeometryEntry>(128, 0.75f, true)
    private var _geometryPoolBytes: Long = 0L

    private var _textureHits = 0L
    private var _textureMisses = 0L
    private var _geometryHits = 0L
    private var _geometryMisses = 0L
    private var _packedHits = 0L

    /** Shared direct-buffer staging pool for texture uploads (OpenGL ES & Filament). */
    val textureStagingPool = NativeBufferPool(
        minSlabBytes = 4 * 1024,
        maxRetainedSlabBytes = DEFAULT_TEXTURE_STAGING_SLAB_BYTES,
        maxTotalRetainedBytes = maxTextureStagingPoolBytes,
    )

    /** Shared direct-buffer scratch pool for `SurfaceOrientation` tangent packing & vertex staging. */
    val geometryScratchPool = NativeBufferPool(
        minSlabBytes = 4 * 1024,
        maxRetainedSlabBytes = DEFAULT_GEOMETRY_SCRATCH_SLAB_BYTES,
        maxTotalRetainedBytes = maxGeometryScratchPoolBytes,
    )

    /** Asynchronous texture streaming & priority pre-fetching coordinator shared across backends. */
    val textureStreamer = if (streamerWorkerExecutor != null) {
        SharedTextureStreamer(this, workerExecutor = streamerWorkerExecutor, ownsExecutor = false)
    } else {
        SharedTextureStreamer(this)
    }

    val textureCount: Int get() = synchronized(textureLock) { textureLru.size }
    val texturePoolBytes: Long get() = synchronized(textureLock) { _texturePoolBytes }
    val geometryCount: Int get() = synchronized(geometryLock) { geometryLru.size }
    val geometryPoolBytes: Long get() = synchronized(geometryLock) { _geometryPoolBytes }

    val textureHits: Long get() = synchronized(textureLock) { _textureHits }
    val textureMisses: Long get() = synchronized(textureLock) { _textureMisses }
    val geometryHits: Long get() = synchronized(geometryLock) { _geometryHits }
    val geometryMisses: Long get() = synchronized(geometryLock) { _geometryMisses }
    val packedHits: Long get() = synchronized(geometryLock) { _packedHits }

    /** Apply a precomputed [MemoryBudgetProfile] across texture, geometry, rigged, and native staging pools. */
    fun applyBudgetProfile(profile: MemoryBudgetProfile) {
        if (profile.totalDeviceRamBytes > 0L) {
            deviceTotalMemBytes = profile.totalDeviceRamBytes
        }
        if (profile.isLowRamDevice) {
            deviceIsLowRam = true
        }
        val nextTexCap = profile.sharedTexturePoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        val nextGeomCap = profile.sharedGeometryPoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        val nextRiggedCap = profile.sharedRiggedGeometryPoolBytes.coerceAtLeast(MIN_POOL_BYTES)
        maxTexturePoolBytes = nextTexCap
        maxGeometryPoolBytes = nextGeomCap
        maxRiggedGeometryPoolBytes = nextRiggedCap
        textureStagingPool.resize(
            newMaxTotalRetainedBytes = profile.textureStagingPoolBytes,
            newMaxRetainedSlabBytes = profile.textureStagingSlabBytes,
        )
        geometryScratchPool.resize(
            newMaxTotalRetainedBytes = profile.geometryScratchPoolBytes,
            newMaxRetainedSlabBytes = profile.geometryScratchSlabBytes,
        )
        val evictedTextures = synchronized(textureLock) { evictTexturesToBudgetLocked(nextTexCap) }
        notifyTexturesEvicted(evictedTextures)
        textureStreamer.updateMaxReadyForGpuBytes(SharedTextureStreamer.capForTexturePoolBytes(nextTexCap))
        synchronized(geometryLock) {
            evictGeometryToBudgetLocked(nextGeomCap)
            evictRiggedGeometryToBudgetLocked(minOf(nextGeomCap, nextRiggedCap))
        }
    }

    /** Update shared texture, geometry, rigged, and native staging budgets using [DeviceMemoryProfile]. */
    fun updateVramBudgetMb(
        vramBudgetMb: Int,
        memoryProfile: DeviceMemoryProfile,
    ) {
        applyBudgetProfile(
            MemoryBudgetProfile.forDevice(
                maxHeapBytes = memoryProfile.maxJavaHeapBytes,
                totalDeviceRamBytes = memoryProfile.totalPhysicalRamBytes,
                vramBudgetMb = vramBudgetMb,
                isLowRamDevice = memoryProfile.isLowRamDevice,
            ),
        )
    }

    /** Update shared texture, geometry, rigged geometry, and native staging budgets proportionally to Settings -> VRAM Budget. */
    fun updateVramBudgetMb(
        vramBudgetMb: Int,
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        totalDeviceRamBytes: Long = deviceTotalMemBytes,
        isLowRamDevice: Boolean = deviceIsLowRam,
    ) {
        applyBudgetProfile(
            MemoryBudgetProfile.forDevice(
                maxHeapBytes = maxHeapBytes,
                totalDeviceRamBytes = totalDeviceRamBytes,
                vramBudgetMb = vramBudgetMb,
                isLowRamDevice = isLowRamDevice,
            ),
        )
    }

    /** Retrieve a pooled decoded texture without re-decoding or hitting disk. */
    fun getTexture(id: UUID): SharedTextureEntry? = synchronized(textureLock) {
        val entry = textureLru[id]
        if (entry != null) {
            _textureHits++
        } else {
            _textureMisses++
        }
        entry
    }

    /** Peek without mutating hit/miss stats (useful for preload checks). */
    fun peekTexture(id: UUID): SharedTextureEntry? = synchronized(textureLock) { textureLru[id] }

    /**
     * Store decoded [TextureData] in the cross-backend LRU pool.
     *
     * Full-resolution entries are never downgraded back to preview mipmaps; conversely, uploading a
     * full-resolution texture replaces any prior preview-mip entry in place.
     */
    fun putTexture(id: UUID, data: TextureData): SharedTextureEntry {
        val dataBytes = estimateTextureBytes(data)
        var evictedTextures: List<UUID> = emptyList()
        val stored = synchronized(textureLock) {
            putTextureLocked(id, data, dataBytes) { evictedTextures = it }
        }
        notifyTexturesEvicted(evictedTextures)
        return stored
    }

    /**
     * Store decoded [TextureData] in the cross-backend LRU pool only if [textureEpoch] still
     * matches [expectedEpoch] while holding [textureLock]. Returns `null` if the pool was cleared
     * or aggressively trimmed since the async decode was dispatched.
     */
    internal fun putTextureIfEpochMatches(
        id: UUID,
        data: TextureData,
        expectedEpoch: Long,
    ): SharedTextureEntry? {
        if (textureEpoch.get() != expectedEpoch) return null
        val dataBytes = estimateTextureBytes(data)
        var evictedTextures: List<UUID> = emptyList()
        val stored = synchronized(textureLock) {
            if (textureEpoch.get() != expectedEpoch) return@synchronized null
            putTextureLocked(id, data, dataBytes) { evictedTextures = it }
        } ?: return null
        if (evictedTextures.isNotEmpty() && textureEpoch.get() == expectedEpoch) {
            notifyTexturesEvicted(evictedTextures)
        }
        return stored
    }

    private inline fun putTextureLocked(
        id: UUID,
        data: TextureData,
        dataBytes: Long,
        onEvicted: (List<UUID>) -> Unit,
    ): SharedTextureEntry {
        val existing = textureLru[id]
        if (existing != null && existing.data.usage == data.usage && existing.data.pixelFormat == data.pixelFormat) {
            if (!existing.data.isPreviewMip && data.isPreviewMip) {
                return existing
            }
            if (existing.data.isPreviewMip && data.isPreviewMip && existing.data.targetMaxDimension > data.targetMaxDimension) {
                return existing
            }
        }
        val candidate = SharedTextureEntry(
            id = id,
            data = data,
            dataBytes = dataBytes,
        )
        val entryBytes = candidate.totalBytes
        if (entryBytes > maxTexturePoolBytes) {
            // Too large for the configured pool budget; do not wipe the rest of the cache.
            return candidate
        }
        if (existing != null) {
            _texturePoolBytes = (_texturePoolBytes - existing.totalBytes).coerceAtLeast(0L)
        }
        textureLru[id] = candidate
        _texturePoolBytes += entryBytes
        onEvicted(evictTexturesToBudgetLocked(maxTexturePoolBytes, protectKey = id))
        return candidate
    }

    /**
     * Evict a decoded texture entry from CPU RAM once uploaded to the active GPU backend,
     * unless [beginBackendSwapPin] is currently active.
     */
    fun consumeAfterGpuUpload(id: UUID): Boolean {
        if (isBackendSwapPinned) return false
        val removed = synchronized(textureLock) {
            val entry = textureLru.remove(id)
            if (entry != null) {
                _texturePoolBytes = (_texturePoolBytes - entry.totalBytes).coerceAtLeast(0L)
            }
            entry != null
        }
        textureStreamer.onTextureConsumed(id)
        return removed
    }

    /** Evict an unread texture entry when [SharedTextureStreamer] trims its ready-for-GPU queue. */
    internal fun evictUnpinnedTexture(id: UUID): Boolean {
        if (isBackendSwapPinned) return false
        return synchronized(textureLock) {
            val entry = textureLru.remove(id) ?: return@synchronized false
            _texturePoolBytes = (_texturePoolBytes - entry.totalBytes).coerceAtLeast(0L)
            true
        }
    }

    /**
     * Unconditionally remove [id] from the shared texture pool and streamer queues (even while
     * [isBackendSwapPinned] is active), used when a pooled texture's pixel format is incompatible
     * with the active GPU backend.
     */
    fun removeTexture(id: UUID): Boolean {
        val removed = synchronized(textureLock) {
            val entry = textureLru.remove(id)
            if (entry != null) {
                _texturePoolBytes = (_texturePoolBytes - entry.totalBytes).coerceAtLeast(0L)
            }
            entry != null
        }
        textureStreamer.onTexturePurged(id)
        return removed
    }

    /**
     * Unconditionally purge all pooled textures matching [predicate] from both [textureLru] and
     * [textureStreamer] (even while [isBackendSwapPinned] is active).
     */
    fun purgeTexturesWhere(predicate: (TextureData) -> Boolean): Int {
        val removedIds = ArrayList<UUID>()
        synchronized(textureLock) {
            val it = textureLru.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (predicate(entry.value.data)) {
                    _texturePoolBytes = (_texturePoolBytes - entry.value.totalBytes).coerceAtLeast(0L)
                    removedIds += entry.key
                    it.remove()
                }
            }
        }
        for (id in removedIds) {
            textureStreamer.onTexturePurged(id)
        }
        return removedIds.size
    }

    /**
     * Purge pooled decoded texture entries that no longer match the active resolution cap:
     * - When lowered (`newMaxDimension < previousMaxDimension`), evicts entries larger than [newMaxDimension].
     * - When raised (`newMaxDimension > previousMaxDimension`), evicts entries decoded below [newMaxDimension]
     *   so close surfaces can upgrade cleanly from cached J2K bytes.
     */
    fun onMaxTextureDimensionChanged(previousMaxDimension: Int, newMaxDimension: Int): Int {
        if (previousMaxDimension == newMaxDimension) return 0
        return if (newMaxDimension < previousMaxDimension) {
            purgeTexturesWhere { data ->
                maxOf(data.width, data.height) > newMaxDimension || data.targetMaxDimension > newMaxDimension
            }
        } else {
            purgeTexturesWhere { data ->
                data.targetMaxDimension < newMaxDimension
            }
        }
    }

    /** Request an asynchronous texture stream into the shared pool at [priorityTier]. */
    fun requestTextureAsync(
        fetcher: TextureFetcher,
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int = fetcher.maxDimension,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
        enqueueGpuUploadIfPooled: Boolean = false,
        usage: TextureUsage = TextureUsage.LINEAR_DATA,
    ): SharedTextureEntry? = textureStreamer.requestStreamAsync(
        fetcher = fetcher,
        id = id,
        priorityTier = priorityTier,
        distanceSq = distanceSq,
        targetMaxDimension = targetMaxDimension,
        highPriority = highPriority,
        enqueueGpuUploadIfPooled = enqueueGpuUploadIfPooled,
        usage = usage,
    )

    /** Enqueue a lower-priority predictive mip pre-fetch into the shared pool. */
    fun prefetchTextureMipAsync(
        fetcher: TextureFetcher,
        id: UUID,
        targetMaxDimension: Int = TextureFetcher.DEFAULT_PRELOAD_MIP_DIM,
        priorityScore: Float = 0f,
        usageHint: PredictiveTextureUsageHint? = null,
    ): Boolean = textureStreamer.prefetchMipAsync(
        fetcher = fetcher,
        id = id,
        targetMaxDimension = targetMaxDimension,
        priorityScore = priorityScore,
        usageHint = usageHint,
    )

    /** Dispatch queued async decodes in priority order (visible objects strictly preempt pre-fetches). */
    fun pumpAsyncStreams(
        fetcher: TextureFetcher,
        maxDispatches: Int = SharedTextureStreamer.DEFAULT_MAX_DISPATCHES,
        maxConcurrentPrefetchActive: Int = SharedTextureStreamer.DEFAULT_MAX_CONCURRENT_PREFETCH_ACTIVE,
    ): Int = textureStreamer.pumpAsyncStreams(
        fetcher = fetcher,
        maxDispatches = maxDispatches,
        maxConcurrentPrefetchActive = maxConcurrentPrefetchActive,
    )

    fun enqueueReadyForGpuIfPooled(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
        usageHint: PredictiveTextureUsageHint? = null,
    ): Boolean = textureStreamer.enqueueReadyForGpuIfPooled(id, priorityTier, distanceSq, highPriority, usageHint)

    fun streamState(id: UUID): TextureStreamState? = textureStreamer.streamState(id)

    /** Look up a cached geometry entry and update LRU order. */
    fun getGeometry(key: SharedGeometryKey): SharedGeometryEntry? = synchronized(geometryLock) {
        val entry = geometryLru[key]
        if (entry != null) {
            _geometryHits++
        } else {
            _geometryMisses++
        }
        entry
    }

    /** Fetch or build shared tessellated/mirrored CPU [MeshFace]s for [key]. */
    inline fun getOrPutFaces(key: SharedGeometryKey, builder: () -> List<MeshFace>?): List<MeshFace>? {
        getGeometry(key)?.let { return it.faces }
        val built = builder() ?: return null
        return putGeometry(key, built).faces
    }

    /** Store (or retrieve existing) geometry entry with optional pre-packed backend slabs. */
    fun putGeometry(
        key: SharedGeometryKey,
        faces: List<MeshFace>,
        glesPacked: List<PackedGlesMeshFace>? = null,
        filamentPacked: List<PackedFilamentMeshFace>? = null,
    ): SharedGeometryEntry {
        val cpuBytes = estimateGeometryBytes(faces)
        synchronized(geometryLock) {
            val existing = geometryLru[key]
            if (existing != null) {
                if (glesPacked != null && existing.glesPacked == null) {
                    val addBytes = glesPacked.sumOf { it.byteSize }
                    if (existing.totalBytes + addBytes <= maxGeometryPoolBytes) {
                        existing.glesPacked = glesPacked
                        existing.glesPackedBytes = addBytes
                        _geometryPoolBytes += addBytes
                    }
                }
                if (filamentPacked != null && existing.filamentPacked == null) {
                    val addBytes = filamentPacked.sumOf { it.byteSize }
                    if (existing.totalBytes + addBytes <= maxGeometryPoolBytes) {
                        existing.filamentPacked = filamentPacked
                        existing.filamentPackedBytes = addBytes
                        _geometryPoolBytes += addBytes
                    }
                }
                evictGeometryToBudgetLocked(maxGeometryPoolBytes, protectKey = key)
                return existing
            }
            val candidate = SharedGeometryEntry(
                key = key,
                faces = faces,
                cpuBytes = cpuBytes,
                glesPacked = glesPacked,
                filamentPacked = filamentPacked,
            )
            if (candidate.totalBytes > maxGeometryPoolBytes) {
                val minimal = SharedGeometryEntry(key = key, faces = faces, cpuBytes = cpuBytes)
                if (minimal.totalBytes > maxGeometryPoolBytes) return candidate
                geometryLru[key] = minimal
                _geometryPoolBytes += minimal.totalBytes
                evictGeometryToBudgetLocked(maxGeometryPoolBytes, protectKey = key)
                return minimal
            }
            geometryLru[key] = candidate
            _geometryPoolBytes += candidate.totalBytes
            evictGeometryToBudgetLocked(maxGeometryPoolBytes, protectKey = key)
            return candidate
        }
    }

    fun recordPackedHit() {
        synchronized(geometryLock) { _packedHits++ }
    }

    fun attachGlesPacked(key: SharedGeometryKey, faces: List<MeshFace>, packed: List<PackedGlesMeshFace>) {
        putGeometry(key, faces, glesPacked = packed)
    }

    fun attachFilamentPacked(key: SharedGeometryKey, faces: List<MeshFace>, packed: List<PackedFilamentMeshFace>) {
        putGeometry(key, faces, filamentPacked = packed)
    }

    /**
     * Evict duplicate packed GPU slabs (and static CPU [MeshFace] arrays) after GPU upload,
     * unless [beginBackendSwapPin] is active.
     *
     * When [keepCpuFacesForSkinning] is true (e.g., rigged meshes with `skin != null` requiring
     * CPU fallback skinning), packed direct slabs are still released while retained CPU [MeshFace]
     * entries stay strictly bounded to [maxRiggedGeometryPoolBytes] (`<= 24 MiB` by default).
     */
    fun consumeGeometryAfterGpuUpload(
        key: SharedGeometryKey,
        keepCpuFacesForSkinning: Boolean = false,
    ): Boolean {
        if (isBackendSwapPinned) return false
        synchronized(geometryLock) {
            val existing = geometryLru[key] ?: return false
            if (keepCpuFacesForSkinning) {
                val packedBytes = existing.glesPackedBytes + existing.filamentPackedBytes
                if (packedBytes > 0L) {
                    existing.glesPacked = null
                    existing.glesPackedBytes = 0L
                    existing.filamentPacked = null
                    existing.filamentPackedBytes = 0L
                    _geometryPoolBytes = (_geometryPoolBytes - packedBytes).coerceAtLeast(0L)
                }
                val riggedCap = minOf(maxGeometryPoolBytes, maxRiggedGeometryPoolBytes)
                if (existing.totalBytes > riggedCap) {
                    geometryLru.remove(key)
                    _geometryPoolBytes = (_geometryPoolBytes - existing.totalBytes).coerceAtLeast(0L)
                } else {
                    evictGeometryToBudgetLocked(riggedCap, protectKey = key)
                }
                return true
            }
            geometryLru.remove(key)
            _geometryPoolBytes = (_geometryPoolBytes - existing.totalBytes).coerceAtLeast(0L)
            return true
        }
    }

    /** Release staging/scratch native slabs and trim pooled entries under OS memory pressure. */
    fun trimMemory(aggressive: Boolean) {
        textureStagingPool.clear()
        geometryScratchPool.clear()
        if (aggressive) {
            synchronized(textureLock) {
                val _ = textureEpoch.incrementAndGet()
                textureLru.clear()
                _texturePoolBytes = 0L
            }
            textureStreamer.clear()
            synchronized(geometryLock) {
                geometryLru.clear()
                _geometryPoolBytes = 0L
            }
        } else {
            val evictedTextures = synchronized(textureLock) {
                evictTexturesToBudgetLocked(maxTexturePoolBytes / 2L)
            }
            notifyTexturesEvicted(evictedTextures)
            synchronized(geometryLock) {
                evictGeometryToBudgetLocked(maxGeometryPoolBytes / 2L)
            }
        }
    }

    /** Clear all cached textures, geometry, packed buffers, streaming queues, and scratch pools (e.g., on disconnect). */
    fun clear() {
        synchronized(textureLock) {
            val _ = textureEpoch.incrementAndGet()
            textureLru.clear()
            _texturePoolBytes = 0L
        }
        textureStreamer.clear()
        textureStagingPool.clear()
        geometryScratchPool.clear()
        synchronized(geometryLock) {
            geometryLru.clear()
            _geometryPoolBytes = 0L
        }
    }

    /** Shut down background streaming worker threads cleanly. */
    fun shutdown() {
        textureStreamer.shutdown()
        clear()
    }

    fun stats(): SharedRenderPoolStats {
        val texEntries: Int
        val texBytes: Long
        val texHits: Long
        val texMisses: Long
        synchronized(textureLock) {
            texEntries = textureLru.size
            texBytes = _texturePoolBytes
            texHits = _textureHits
            texMisses = _textureMisses
        }
        val geomEntries: Int
        val geomBytes: Long
        val geomHits: Long
        val geomMisses: Long
        val pHits: Long
        synchronized(geometryLock) {
            geomEntries = geometryLru.size
            geomBytes = _geometryPoolBytes
            geomHits = _geometryHits
            geomMisses = _geometryMisses
            pHits = _packedHits
        }
        val streamStats = textureStreamer.stats()
        return SharedRenderPoolStats(
            textureEntries = texEntries,
            texturePoolBytes = texBytes,
            textureBudgetBytes = maxTexturePoolBytes,
            textureHits = texHits,
            textureMisses = texMisses,
            geometryEntries = geomEntries,
            geometryPoolBytes = geomBytes,
            geometryBudgetBytes = maxGeometryPoolBytes,
            geometryHits = geomHits,
            geometryMisses = geomMisses,
            packedHits = pHits,
            streamingQueued = streamStats.queuedCount,
            streamingActive = streamStats.activeCount,
            readyForGpuCount = streamStats.readyForGpuCount,
            readyForGpuBytes = streamStats.readyForGpuBytes,
            asyncStreamsCompleted = streamStats.asyncStreamsCompleted,
            asyncPrefetchesCompleted = streamStats.asyncPrefetchesCompleted,
            failedStreams = streamStats.failedStreams,
        )
    }

    private fun evictTexturesToBudgetLocked(targetBytes: Long, protectKey: UUID? = null): List<UUID> {
        if (_texturePoolBytes <= targetBytes) return emptyList()
        val evicted = ArrayList<UUID>()
        val it = textureLru.entries.iterator()
        while (it.hasNext() && _texturePoolBytes > targetBytes) {
            val next = it.next()
            if (next.key == protectKey) continue
            _texturePoolBytes = (_texturePoolBytes - next.value.totalBytes).coerceAtLeast(0L)
            evicted += next.key
            it.remove()
        }
        return evicted
    }

    private fun notifyTexturesEvicted(evictedIds: List<UUID>) {
        for (id in evictedIds) {
            textureStreamer.onTextureEvictedFromPool(id)
        }
    }

    private fun evictGeometryToBudgetLocked(targetBytes: Long, protectKey: SharedGeometryKey? = null) {
        if (_geometryPoolBytes <= targetBytes) return
        val it = geometryLru.entries.iterator()
        while (it.hasNext() && _geometryPoolBytes > targetBytes) {
            val next = it.next()
            if (next.key == protectKey) continue
            _geometryPoolBytes = (_geometryPoolBytes - next.value.totalBytes).coerceAtLeast(0L)
            it.remove()
        }
    }

    private fun evictRiggedGeometryToBudgetLocked(targetRiggedBytes: Long, protectKey: SharedGeometryKey? = null) {
        var riggedBytes = 0L
        for ((key, entry) in geometryLru) {
            if (key is SharedGeometryKey.RiggedMesh) {
                riggedBytes += entry.totalBytes
            }
        }
        if (riggedBytes <= targetRiggedBytes) return
        val it = geometryLru.entries.iterator()
        while (it.hasNext() && riggedBytes > targetRiggedBytes) {
            val next = it.next()
            if (next.key !is SharedGeometryKey.RiggedMesh || next.key == protectKey) continue
            riggedBytes = (riggedBytes - next.value.totalBytes).coerceAtLeast(0L)
            _geometryPoolBytes = (_geometryPoolBytes - next.value.totalBytes).coerceAtLeast(0L)
            it.remove()
        }
    }

    companion object {
        const val MIN_POOL_BYTES = 1024L
        const val DEFAULT_MAX_TEXTURE_POOL_BYTES = 128L * 1024L * 1024L
        const val DEFAULT_MAX_GEOMETRY_POOL_BYTES = 96L * 1024L * 1024L
        const val DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES = 24L * 1024L * 1024L
        const val DEFAULT_TEXTURE_STAGING_POOL_BYTES = 12L * 1024L * 1024L
        const val DEFAULT_TEXTURE_STAGING_SLAB_BYTES = 4 * 1024 * 1024
        const val DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_GEOMETRY_SCRATCH_SLAB_BYTES = 2 * 1024 * 1024
        private const val TEXTURE_OBJECT_OVERHEAD_BYTES = 128L

        fun estimateTextureBytes(data: TextureData): Long {
            var sum = TEXTURE_OBJECT_OVERHEAD_BYTES
            for (level in data.levels) sum += level.size.toLong()
            return sum
        }

        fun estimateGeometryBytes(faces: List<MeshFace>): Long {
            var sum = 64L
            for (f in faces) {
                sum += 64L
                sum += f.positions.size.toLong() * 4L
                sum += f.normals.size.toLong() * 4L
                sum += f.uvs.size.toLong() * 4L
                sum += f.indices.size.toLong() * 4L
                sum += (f.skinJoints?.size?.toLong() ?: 0L) * 4L
                sum += (f.skinWeights?.size?.toLong() ?: 0L) * 4L
            }
            return sum
        }
    }
}
