package app.linkpoint.viewer.world

import android.os.Handler
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemoryTrimTier
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe coalescing signal for `onTrimMemory` requests arriving from Android's UI/system
 * thread so GPU buffer and material destruction always executes on the owning render or GL thread.
 *
 * State transitions: `0 (NONE) -> 1 (MODERATE) -> 2 (NORMAL) -> 3 (AGGRESSIVE)`. A pending
 * higher-severity trim is never downgraded by a subsequent lower-severity trim before the render
 * thread consumes it.
 */
internal class PendingTrimSignal {
    private val state = AtomicInteger(NONE)

    fun request(aggressive: Boolean) {
        request(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    fun request(tier: MemoryTrimTier) {
        val target = when (tier) {
            MemoryTrimTier.MODERATE -> MODERATE
            MemoryTrimTier.NORMAL -> NORMAL
            MemoryTrimTier.AGGRESSIVE -> AGGRESSIVE
        }
        while (true) {
            val current = state.get()
            if (current >= target) return
            if (state.compareAndSet(current, target)) return
        }
    }

    /**
     * Atomically consumes and clears the pending trim request as a [MemoryTrimTier].
     * Returns `null` if no trim is pending.
     */
    fun consumeTier(): MemoryTrimTier? = when (state.getAndSet(NONE)) {
        AGGRESSIVE -> MemoryTrimTier.AGGRESSIVE
        NORMAL -> MemoryTrimTier.NORMAL
        MODERATE -> MemoryTrimTier.MODERATE
        else -> null
    }

    /**
     * Atomically consumes and clears the pending trim request.
     * Returns `null` if no trim is pending, `false` for moderate/normal trim, or `true` for aggressive trim.
     */
    fun consume(): Boolean? = consumeTier()?.isAggressive

    val isPending: Boolean get() = state.get() != NONE

    private companion object {
        const val NONE = 0
        const val MODERATE = 1
        const val NORMAL = 2
        const val AGGRESSIVE = 3
    }
}

/**
 * Coalesces memory trim dispatches onto the owning main thread when the renderer's `Choreographer`
 * frame loop is stopped (`!isStarted()`), while ensuring no callback runs after `destroy()`.
 */
internal class RenderThreadTrimDispatcher(
    private val pendingTrim: PendingTrimSignal,
    private val postToMain: (Runnable) -> Unit,
    private val removeFromMain: (Runnable) -> Unit,
    private val isStarted: () -> Boolean,
    private val isDestroyed: () -> Boolean,
    private val onDrainStopped: () -> Unit,
) {
    constructor(
        pendingTrim: PendingTrimSignal,
        mainHandler: Handler,
        isStarted: () -> Boolean,
        isDestroyed: () -> Boolean,
        onDrainStopped: () -> Unit,
    ) : this(
        pendingTrim = pendingTrim,
        postToMain = { runnable -> val _ = mainHandler.post(runnable) },
        removeFromMain = { runnable -> mainHandler.removeCallbacks(runnable) },
        isStarted = isStarted,
        isDestroyed = isDestroyed,
        onDrainStopped = onDrainStopped,
    )

    private val drainScheduled = AtomicBoolean(false)

    private val drainRunnable = Runnable {
        drainScheduled.set(false)
        if (!isDestroyed() && !isStarted() && pendingTrim.isPending) {
            onDrainStopped()
        }
    }

    fun requestTrim(tier: MemoryTrimTier) {
        if (isDestroyed()) return
        pendingTrim.request(tier)
        if (!isStarted()) {
            scheduleStoppedDrain()
        }
    }

    fun requestTrim(aggressive: Boolean) {
        requestTrim(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)
    }

    /**
     * Called when the renderer stops its `Choreographer` loop so any trim requested just before
     * `stop()` still drains on the main thread without waiting for the next foreground resume.
     */
    fun onStopped() {
        if (!isDestroyed() && !isStarted() && pendingTrim.isPending) {
            scheduleStoppedDrain()
        }
    }

    /** Cancel any pending main-thread trim callback during renderer teardown. */
    fun cancel() {
        removeFromMain(drainRunnable)
        drainScheduled.set(false)
        val _ = pendingTrim.consumeTier()
    }

    private fun scheduleStoppedDrain() {
        if (drainScheduled.compareAndSet(false, true)) {
            postToMain(drainRunnable)
        }
    }
}

/**
 * Lightweight memory-trim contract implemented by both Second Life [WorldRenderEngine]
 * backends and Linkpoint Worlds [PlanetRenderSurface] renderers so [app.linkpoint.viewer.ViewerHost]
 * can forward Android `onTrimMemory` / `onLowMemory` signals without coupling Worlds to SL.
 */
interface RenderMemoryTrimmable {
    fun trimMemory(tier: MemoryTrimTier)

    /**
     * Apply a runtime [DeviceTier] reclassification on the owning render thread without
     * recreating the active surface.
     */
    fun applyDeviceTier(tier: DeviceTier) {}
}

/**
 * Thread-safe coalescing signal for runtime [DeviceTier] reclassifications arriving from
 * background GPU probes so renderers update pacing, resolution, dithering, and reflection
 * targets safely on their owning render or GL thread.
 */
internal class PendingDeviceTierSignal {
    private val pending = AtomicReference<DeviceTier?>(null)

    fun request(tier: DeviceTier) {
        pending.set(tier)
    }

    /** Atomically consumes and clears the pending tier update, or returns `null` if none is pending. */
    fun consume(): DeviceTier? = pending.getAndSet(null)

    val isPending: Boolean get() = pending.get() != null
}

/**
 * Thread-safe coalescing signal for runtime [MemoryBudgetProfile] updates arriving from Android's
 * UI thread so GPU texture eviction, geometry cache resizing, and Filament material reclamation
 * always execute on the owning Filament or OpenGL ES render thread.
 */
internal class PendingBudgetSignal {
    private val pending = AtomicReference<MemoryBudgetProfile?>(null)

    fun request(budget: MemoryBudgetProfile) {
        pending.set(budget)
    }

    /** Atomically consumes and clears the pending budget update, or returns `null` if none is pending. */
    fun consume(): MemoryBudgetProfile? = pending.getAndSet(null)

    val isPending: Boolean get() = pending.get() != null
}

/**
 * Thread-safe coalescing signal for live GPU cache invalidation requests arriving from
 * [app.linkpoint.viewer.ViewerHost] cache clears or grid switches so texture and geometry
 * destruction always executes on the owning render or GL thread.
 *
 * Requests OR-coalesce `FLUSH_TEXTURES`, `FLUSH_GEOMETRY`, and `FLUSH_MEDIA` bits so
 * back-to-back Settings clears while `WorldScreen` is paused never lose any flag before the
 * next frame.
 */
internal class PendingGpuCacheFlushSignal {
    data class Request(
        val flushTextures: Boolean,
        val flushGeometry: Boolean,
        val flushMedia: Boolean = false,
    )

    private val bits = AtomicInteger(NONE)

    fun request(
        flushTextures: Boolean,
        flushGeometry: Boolean,
        flushMedia: Boolean = false,
    ) {
        var mask = NONE
        if (flushTextures) mask = mask or FLUSH_TEXTURES
        if (flushGeometry) mask = mask or FLUSH_GEOMETRY
        if (flushMedia) mask = mask or FLUSH_MEDIA
        if (mask == NONE) return
        while (true) {
            val current = bits.get()
            val next = current or mask
            if (next == current) return
            if (bits.compareAndSet(current, next)) return
        }
    }

    /**
     * Atomically consumes and clears the pending flush request.
     * Returns `null` if no flush is pending.
     */
    fun consume(): Request? {
        val mask = bits.getAndSet(NONE)
        if (mask == NONE) return null
        return Request(
            flushTextures = (mask and FLUSH_TEXTURES) != 0,
            flushGeometry = (mask and FLUSH_GEOMETRY) != 0,
            flushMedia = (mask and FLUSH_MEDIA) != 0,
        )
    }

    /** Clears any pending flush request (e.g. after EGL context loss already discarded GPU caches). */
    fun clear() {
        bits.set(NONE)
    }

    val isPending: Boolean get() = bits.get() != NONE

    private companion object {
        const val NONE = 0
        const val FLUSH_TEXTURES = 1 shl 0
        const val FLUSH_GEOMETRY = 1 shl 1
        const val FLUSH_MEDIA = 1 shl 2
    }
}

/**
 * Weak, thread-safe holder for the currently active [RenderMemoryTrimmable] renderer so
 * [app.linkpoint.viewer.ViewerHost] can forward `trimMemory` (and `invalidateGpuCaches` for
 * [WorldRenderEngine] instances) without retaining destroyed engines or clobbering a newly
 * swapped backend during in-place engine transitions.
 */
internal class ActiveRenderEngineRegistry {
    private val ref = AtomicReference<WeakReference<RenderMemoryTrimmable>?>(null)

    fun register(engine: RenderMemoryTrimmable) {
        ref.set(WeakReference(engine))
    }

    fun unregister(engine: RenderMemoryTrimmable) {
        ref.updateAndGet { current ->
            val held = current?.get()
            if (held == null || held === engine) null else current
        }
    }

    fun current(): RenderMemoryTrimmable? {
        val currentRef = ref.get() ?: return null
        val held = currentRef.get()
        if (held == null) {
            ref.compareAndSet(currentRef, null)
        }
        return held
    }

    fun dispatchTrimMemory(aggressive: Boolean): Boolean = dispatchTrimMemory(if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL)

    fun dispatchTrimMemory(tier: MemoryTrimTier): Boolean {
        val engine = current() ?: return false
        engine.trimMemory(tier)
        return true
    }

    fun dispatchInvalidateGpuCaches(
        flushTextures: Boolean = true,
        flushGeometry: Boolean = true,
        flushMedia: Boolean = false,
    ): Boolean {
        if (!flushTextures && !flushGeometry && !flushMedia) return false
        val engine = current() as? WorldRenderEngine ?: return false
        engine.invalidateGpuCaches(
            flushTextures = flushTextures,
            flushGeometry = flushGeometry,
            flushMedia = flushMedia,
        )
        return true
    }

    fun dispatchDeviceTier(tier: DeviceTier): Boolean {
        val engine = current() ?: return false
        engine.applyDeviceTier(tier)
        return true
    }

    fun dispatchUpdateDeviceTier(tier: DeviceTier): Boolean {
        val engine = current() as? WorldRenderEngine ?: return false
        engine.updateDeviceTier(tier)
        return true
    }

    fun dispatchEvictTextures(ids: Collection<java.util.UUID>): Boolean {
        if (ids.isEmpty()) return false
        val engine = current() as? WorldRenderEngine ?: return false
        engine.evictTextures(ids)
        return true
    }

    fun dispatchEvictLocalTextures(): Boolean {
        val engine = current() as? WorldRenderEngine ?: return false
        engine.evictLocalTextures()
        return true
    }

    fun currentCameraEyePosition(): app.linkpoint.core.scene.Vec3? = (current() as? WorldRenderEngine)?.currentEyePosition()
}

/**
 * Lookup key for Filament GPU-skinned rigged mesh buffers stored in [BoundedGpuGeometryCache].
 */
internal data class RiggedMeshCacheKey(
    val assetId: UUID,
    val lod: String,
    val maxBoneIndex: Int,
    val maxBonesLimit: Int = 255,
)

/**
 * Lookup key for OpenGL ES GPU-skinned rigged mesh buffers stored in [BoundedGpuGeometryCache].
 */
internal data class GlesRiggedMeshCacheKey(
    val assetId: UUID,
    val lod: String,
    val maxBoneIndex: Int,
    val maxBonesLimit: Int,
    val isEs3: Boolean,
)

/**
 * Access-order LRU cache for GPU geometry face lists (Filament `GpuFace` or GLES `GlesMeshBuffer`)
 * with dual entry-count and estimated-byte caps plus deferred active-set retirement.
 *
 * Evicted faces are moved into [pendingRetirement] rather than destroyed immediately; callers
 * invoke [sweepPending] on the owning render/GL thread with the current active face set so no
 * buffer still bound to a world or HUD renderable is ever destroyed prematurely.
 */
internal class BoundedGpuGeometryCache<K, F>(
    maxEntries: Int,
    maxEstimatedBytes: Long,
    private val onEvictKey: ((K) -> Unit)? = null,
    private val estimateFaceBytes: (F) -> Long,
) {
    private data class Entry<F>(
        val faces: List<F>,
        val estimatedBytes: Long,
    )

    var maxEntries: Int = maxEntries.coerceAtLeast(1)
        private set
    var maxEstimatedBytes: Long = maxEstimatedBytes.coerceAtLeast(1L)
        private set

    private val lru = LinkedHashMap<K, Entry<F>>(64, 0.75f, true)
    private val pendingRetirement: MutableSet<F> = Collections.newSetFromMap(IdentityHashMap())

    var totalEstimatedBytes: Long = 0L
        private set

    val size: Int get() = lru.size
    val pendingRetirementCount: Int get() = pendingRetirement.size

    operator fun get(key: K): List<F>? = lru[key]?.faces

    inline fun getOrPut(key: K, upload: () -> List<F>?): List<F>? {
        get(key)?.let { return it }
        val uploaded = upload() ?: return null
        if (uploaded.isNotEmpty()) {
            put(key, uploaded)
        }
        return uploaded
    }

    operator fun set(key: K, faces: List<F>) {
        put(key, faces)
    }

    fun put(key: K, faces: List<F>) {
        val previous = lru.remove(key)
        if (previous != null) {
            totalEstimatedBytes = (totalEstimatedBytes - previous.estimatedBytes).coerceAtLeast(0L)
            if (previous.faces !== faces) {
                pendingRetirement.addAll(previous.faces)
            }
        }
        // If any face in the newly cached list was previously queued for retirement, resurrect it.
        for (f in faces) {
            pendingRetirement.remove(f)
        }
        val bytes = faces.sumOf { estimateFaceBytes(it).coerceAtLeast(0L) }
        lru[key] = Entry(faces, bytes)
        totalEstimatedBytes += bytes
        evictToLimits(protectedKey = key, entryLimit = maxEntries, byteLimit = maxEstimatedBytes)
    }

    /**
     * Update entry-count and estimated-byte ceilings at runtime and immediately retire excess
     * inactive entries into [pendingRetirement] while preserving any entry referencing [activeFaces].
     */
    fun resize(
        newMaxEntries: Int,
        newMaxEstimatedBytes: Long,
        activeFaces: Set<F> = emptySet(),
    ) {
        maxEntries = newMaxEntries.coerceAtLeast(1)
        maxEstimatedBytes = newMaxEstimatedBytes.coerceAtLeast(1L)
        if (lru.isEmpty()) return
        val it = lru.entries.iterator()
        while (it.hasNext() && (lru.size > maxEntries || totalEstimatedBytes > maxEstimatedBytes)) {
            val entry = it.next()
            if (activeFaces.isNotEmpty() && entry.value.faces.any { it in activeFaces }) {
                continue
            }
            totalEstimatedBytes = (totalEstimatedBytes - entry.value.estimatedBytes).coerceAtLeast(0L)
            pendingRetirement.addAll(entry.value.faces)
            val evictedKey = entry.key
            it.remove()
            onEvictKey?.invoke(evictedKey)
        }
    }

    /**
     * Update entry and byte limits (e.g. from [app.linkpoint.viewer.MemoryBudgetProfile] when
     * `setVramBudgetMb` is called) and queue overflow entries for deferred retirement.
     */
    fun updateLimits(newMaxEntries: Int, newMaxEstimatedBytes: Long) {
        maxEntries = newMaxEntries.coerceAtLeast(1)
        maxEstimatedBytes = newMaxEstimatedBytes.coerceAtLeast(1L)
        evictToLimits(protectedKey = null, entryLimit = maxEntries, byteLimit = maxEstimatedBytes)
    }

    /**
     * Retire cached entries under memory pressure or on region transitions.
     *
     * When [aggressive] is true, every cached entry whose faces are not referenced by [activeFaces]
     * is evicted into [pendingRetirement] (preserving active world/HUD geometry so it is not
     * redundantly re-uploaded). When [aggressive] is false, eldest entries are evicted until the
     * cache is at or below half of its configured entry and byte caps.
     */
    fun trim(aggressive: Boolean, activeFaces: Set<F>) {
        if (lru.isEmpty()) return
        if (aggressive) {
            val it = lru.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val hasActiveFace = entry.value.faces.any { it in activeFaces }
                if (!hasActiveFace) {
                    totalEstimatedBytes = (totalEstimatedBytes - entry.value.estimatedBytes).coerceAtLeast(0L)
                    pendingRetirement.addAll(entry.value.faces)
                    val evictedKey = entry.key
                    it.remove()
                    onEvictKey?.invoke(evictedKey)
                }
            }
        } else {
            evictToLimits(
                protectedKey = null,
                entryLimit = (maxEntries / 2).coerceAtLeast(1),
                byteLimit = (maxEstimatedBytes / 2L).coerceAtLeast(1L),
            )
        }
    }

    /**
     * Destroy every face in [pendingRetirement] that is neither in [activeFaces] nor currently
     * resident in [lru]. Must be called on the owning Filament or OpenGL ES thread.
     */
    fun sweepPending(activeFaces: Set<F>, destroyFace: (F) -> Unit): Int {
        if (pendingRetirement.isEmpty()) return 0
        val stillCached: MutableSet<F> = Collections.newSetFromMap(IdentityHashMap())
        for (entry in lru.values) {
            stillCached.addAll(entry.faces)
        }
        var destroyed = 0
        val it = pendingRetirement.iterator()
        while (it.hasNext()) {
            val face = it.next()
            if (face in stillCached) {
                it.remove()
                continue
            }
            if (face !in activeFaces) {
                it.remove()
                destroyFace(face)
                destroyed++
            }
        }
        return destroyed
    }

    /**
     * Evict every cached entry into [pendingRetirement] and reset [totalEstimatedBytes].
     * Callers must invoke [sweepPending] on the owning render/GL thread to destroy detached faces.
     */
    fun evictAll() {
        if (lru.isEmpty()) return
        for (entry in lru.entries) {
            pendingRetirement.addAll(entry.value.faces)
            onEvictKey?.invoke(entry.key)
        }
        lru.clear()
        totalEstimatedBytes = 0L
    }

    /** Destroy all unique cached and pending faces during renderer teardown. */
    fun destroyAll(destroyFace: (F) -> Unit) {
        val allFaces: MutableSet<F> = Collections.newSetFromMap(IdentityHashMap())
        for (entry in lru.entries) {
            allFaces.addAll(entry.value.faces)
            onEvictKey?.invoke(entry.key)
        }
        allFaces.addAll(pendingRetirement)
        lru.clear()
        pendingRetirement.clear()
        totalEstimatedBytes = 0L
        for (face in allFaces) {
            destroyFace(face)
        }
    }

    private fun evictToLimits(protectedKey: K?, entryLimit: Int, byteLimit: Long) {
        val it = lru.entries.iterator()
        while (it.hasNext() && (lru.size > entryLimit || (lru.size > 1 && totalEstimatedBytes > byteLimit))) {
            val entry = it.next()
            if (protectedKey != null && entry.key == protectedKey) continue
            totalEstimatedBytes = (totalEstimatedBytes - entry.value.estimatedBytes).coerceAtLeast(0L)
            pendingRetirement.addAll(entry.value.faces)
            val evictedKey = entry.key
            it.remove()
            onEvictKey?.invoke(evictedKey)
        }
    }

    companion object {
        const val DEFAULT_MAX_PRIM_ENTRIES: Int = 384
        const val DEFAULT_MAX_PRIM_BYTES: Long = 8L * 1024 * 1024
        const val DEFAULT_MAX_FOLIAGE_ENTRIES: Int = 192
        const val DEFAULT_MAX_FOLIAGE_BYTES: Long = 4L * 1024 * 1024
        const val DEFAULT_MAX_MESH_ENTRIES: Int = 512
        const val DEFAULT_MAX_MESH_BYTES: Long = 32L * 1024 * 1024
        const val DEFAULT_MAX_RIGGED_MESH_ENTRIES: Int = 256
        const val DEFAULT_MAX_RIGGED_MESH_BYTES: Long = 24L * 1024 * 1024
        const val DEFAULT_MAX_SCULPT_ENTRIES: Int = 192
        const val DEFAULT_MAX_SCULPT_BYTES: Long = 8L * 1024 * 1024
    }
}

/**
 * Access-order LRU cache for Filament [com.google.android.filament.MaterialInstance] pools.
 *
 * Evicted entries are removed from the lookup map and forwarded to [onEvict] (which routes them
 * into `Materials.retireFromCache` so texture-rebind tracking stays intact until detachment).
 */
internal class BoundedMaterialCache<K, MI>(
    maxEntries: Int,
    private val onEvict: (K, MI) -> Unit,
) {
    var maxEntries: Int = maxEntries.coerceAtLeast(0)
        private set

    private val map = LinkedHashMap<K, MI>(if (this.maxEntries == 0) 0 else 64, 0.75f, true)

    val size: Int get() = map.size
    val values: Collection<MI> get() = map.values
    val entries: Set<Map.Entry<K, MI>> get() = map.entries

    operator fun get(key: K): MI? = map[key]

    fun getOrPut(key: K, create: () -> MI): MI {
        map[key]?.let { return it }
        val created = create()
        if (maxEntries <= 0) {
            onEvict(key, created)
            return created
        }
        map[key] = created
        evictOverflow(protectedKey = key)
        return created
    }

    fun removeIfSame(key: K, expected: MI): Boolean {
        val existing = map[key]
        if (existing === expected) {
            map.remove(key)
            return true
        }
        return false
    }

    /** Update [maxEntries] at runtime and immediately retire oldest excess entries via [onEvict]. */
    fun resize(newMaxEntries: Int) {
        maxEntries = newMaxEntries.coerceAtLeast(0)
        evictOldestTo(maxEntries)
    }

    fun evictOldestTo(targetSize: Int) {
        val limit = targetSize.coerceAtLeast(0)
        val evicted = ArrayList<Pair<K, MI>>()
        val it = map.entries.iterator()
        while (map.size > limit && it.hasNext()) {
            val entry = it.next()
            evicted += entry.key to entry.value
            it.remove()
        }
        for ((k, v) in evicted) {
            onEvict(k, v)
        }
    }

    fun evictWhere(predicate: (K) -> Boolean): Int {
        val evicted = ArrayList<Pair<K, MI>>()
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (predicate(entry.key)) {
                evicted += entry.key to entry.value
                it.remove()
            }
        }
        for ((k, v) in evicted) {
            onEvict(k, v)
        }
        return evicted.size
    }

    fun evictAll() {
        evictOldestTo(0)
    }

    fun clear() {
        map.clear()
    }

    private fun evictOverflow(protectedKey: K) {
        if (map.size <= maxEntries) return
        val evicted = ArrayList<Pair<K, MI>>()
        val it = map.entries.iterator()
        while (map.size > maxEntries && it.hasNext()) {
            val entry = it.next()
            if (entry.key == protectedKey) continue
            evicted += entry.key to entry.value
            it.remove()
        }
        for ((k, v) in evicted) {
            onEvict(k, v)
        }
    }
}

/**
 * Recompute [MemoryBudgetProfile] for [nextTier] while preserving the active heap, RAM, low-RAM,
 * and VRAM budget inputs from [current].
 */
internal fun recomputeMemoryBudgetForDeviceTier(
    current: MemoryBudgetProfile,
    nextTier: DeviceTier,
): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
    maxHeapBytes = current.maxHeapBytes,
    totalDeviceRamBytes = current.totalDeviceRamBytes,
    vramBudgetMb = current.vramBudgetMb,
    isLowRamDevice = current.isLowRamDevice,
    deviceTier = nextTier,
)

/**
 * Resize and sweep all five GPU geometry caches to [budget] while keeping every resource in
 * [activeEntries] alive.
 */
internal fun <KP, KF, KM, KR, KS, F> resizeAndSweepGpuGeometryCaches(
    budget: MemoryBudgetProfile,
    primCache: BoundedGpuGeometryCache<KP, F>,
    foliageCache: BoundedGpuGeometryCache<KF, F>,
    meshCache: BoundedGpuGeometryCache<KM, F>,
    riggedMeshCache: BoundedGpuGeometryCache<KR, F>,
    sculptCache: BoundedGpuGeometryCache<KS, F>,
    activeEntries: Set<F>,
    destroyEntry: (F) -> Unit,
) {
    primCache.resize(budget.gpuPrimCacheEntries, budget.gpuPrimCacheBytes, activeEntries)
    foliageCache.resize(budget.gpuFoliageCacheEntries, budget.gpuFoliageCacheBytes, activeEntries)
    meshCache.resize(budget.gpuMeshCacheEntries, budget.gpuMeshCacheBytes, activeEntries)
    riggedMeshCache.resize(budget.gpuRiggedMeshCacheEntries, budget.gpuRiggedMeshCacheBytes, activeEntries)
    sculptCache.resize(budget.gpuSculptCacheEntries, budget.gpuSculptCacheBytes, activeEntries)
    val _ = primCache.sweepPending(activeEntries, destroyEntry)
    val _ = foliageCache.sweepPending(activeEntries, destroyEntry)
    val _ = meshCache.sweepPending(activeEntries, destroyEntry)
    val _ = riggedMeshCache.sweepPending(activeEntries, destroyEntry)
    val _ = sculptCache.sweepPending(activeEntries, destroyEntry)
}
