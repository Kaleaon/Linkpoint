package app.linkpoint.viewer.world

import android.os.Handler
import app.linkpoint.viewer.MemoryTrimTier
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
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
 * Weak, thread-safe holder for the currently active [WorldRenderEngine] so [app.linkpoint.viewer.ViewerHost]
 * can forward `trimMemory` signals without retaining destroyed engines or clobbering a newly
 * swapped backend during in-place engine transitions.
 */
internal class ActiveRenderEngineRegistry {
    private val ref = AtomicReference<WeakReference<WorldRenderEngine>?>(null)

    fun register(engine: WorldRenderEngine) {
        ref.set(WeakReference(engine))
    }

    fun unregister(engine: WorldRenderEngine) {
        ref.updateAndGet { current ->
            val held = current?.get()
            if (held == null || held === engine) null else current
        }
    }

    fun current(): WorldRenderEngine? {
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
}

/**
 * Access-order LRU cache for GPU geometry face lists (Filament `GpuFace` or GLES `GlesMeshBuffer`)
 * with dual entry-count and estimated-byte caps plus deferred active-set retirement.
 *
 * Evicted faces are moved into [pendingRetirement] rather than destroyed immediately; callers
 * invoke [sweepPending] on the owning render/GL thread with the current active face set so no
 * buffer still bound to a world or HUD renderable is ever destroyed prematurely.
 */
internal class BoundedGpuGeometryCache<K, F>(
    val maxEntries: Int,
    val maxEstimatedBytes: Long,
    private val estimateFaceBytes: (F) -> Long,
) {
    private data class Entry<F>(
        val faces: List<F>,
        val estimatedBytes: Long,
    )

    private val lru = LinkedHashMap<K, Entry<F>>(64, 0.75f, true)
    private val pendingRetirement: MutableSet<F> = Collections.newSetFromMap(IdentityHashMap())

    var totalEstimatedBytes: Long = 0L
        private set

    val size: Int get() = lru.size
    val pendingRetirementCount: Int get() = pendingRetirement.size

    operator fun get(key: K): List<F>? = lru[key]?.faces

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
                    it.remove()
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

    /** Destroy all unique cached and pending faces during renderer teardown. */
    fun destroyAll(destroyFace: (F) -> Unit) {
        val allFaces: MutableSet<F> = Collections.newSetFromMap(IdentityHashMap())
        for (entry in lru.values) {
            allFaces.addAll(entry.faces)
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
            it.remove()
        }
    }

    companion object {
        const val DEFAULT_MAX_PRIM_ENTRIES: Int = 384
        const val DEFAULT_MAX_PRIM_BYTES: Long = 8L * 1024 * 1024
        const val DEFAULT_MAX_MESH_ENTRIES: Int = 512
        const val DEFAULT_MAX_MESH_BYTES: Long = 32L * 1024 * 1024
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
    val maxEntries: Int,
    private val onEvict: (K, MI) -> Unit,
) {
    private val map = LinkedHashMap<K, MI>(64, 0.75f, true)

    val size: Int get() = map.size
    val values: Collection<MI> get() = map.values
    val entries: Set<Map.Entry<K, MI>> get() = map.entries

    operator fun get(key: K): MI? = map[key]

    fun getOrPut(key: K, create: () -> MI): MI {
        map[key]?.let { return it }
        val created = create()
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
