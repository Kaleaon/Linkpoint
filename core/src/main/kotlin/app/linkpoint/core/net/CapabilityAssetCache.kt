package app.linkpoint.core.net

import app.linkpoint.core.cache.DiskByteCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.completedValueOrNull(): T? = if (isCompleted && !isCancelled) getCompleted().getOrNull() else null

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.completedFailureOrNull(): Throwable? = if (isCompleted && !isCancelled) getCompleted().exceptionOrNull() else null

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.isCompletedSuccess(): Boolean = isCompleted && !isCancelled && getCompleted().isSuccess

internal fun capabilityAssetUrl(capabilityUrl: String, queryParam: String, id: UUID): String {
    val sep = if (capabilityUrl.contains('?')) '&' else '?'
    return "$capabilityUrl$sep$queryParam=$id"
}

/**
 * Session-scoped capability download gate and cache shared by `:core` asset fetchers.
 *
 * Each unique [UUID] is downloaded at most once per session (or loaded from [diskCache] when
 * present), gated by a [Semaphore] of [maxConcurrent] permits, with losing `putIfAbsent` race
 * jobs cancelled before starting.
 */
internal class CapabilityAssetCache<T>(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
    private val queryParam: String,
    private val label: String,
    maxConcurrent: Int = 4,
    private val headers: Map<String, String> = emptyMap(),
    private val timeoutMs: Int = 60_000,
    maxResponseBytes: Int = Http.DEFAULT_MAX_RESPONSE_BYTES,
    private val dispatcher: CoroutineContext = EmptyCoroutineContext,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diskCache: DiskByteCache? = null,
    private val cacheKeyPrefix: String = queryParam,
    maxCachedBytes: Long = Long.MAX_VALUE,
    private val sizeOf: (T) -> Long = { 0L },
    maxPriorityConcurrent: Int = (maxConcurrent / 2).coerceAtLeast(2),
    private val decode: (ByteArray) -> T,
) {
    val maxConcurrent: Int = maxConcurrent.coerceAtLeast(1)
    val maxPriorityConcurrent: Int = maxPriorityConcurrent.coerceAtLeast(1)
    val maxResponseBytes: Int = maxResponseBytes.coerceAtLeast(1)

    @Volatile
    var maxCachedBytes: Long = maxCachedBytes.coerceAtLeast(0L)
        private set
    private val gate = Semaphore(this.maxConcurrent)
    private val priorityGate = Semaphore(this.maxPriorityConcurrent)
    private val cache = ConcurrentHashMap<UUID, Deferred<Result<T>>>()
    private val completionCounter = AtomicLong(0L)
    private val _completionRevision = MutableStateFlow(0L)
    private val lruLock = Any()
    private val lruBytes = LinkedHashMap<UUID, Long>(64, 0.75f, true)
    private var totalCachedBytes = 0L
    private val generation = AtomicLong(0L)

    /** Monotonic counter incremented after each asset completes or is evicted/cleared. */
    val completionVersion: Long get() = completionCounter.get()

    /** Reactive stream of [completionVersion] for UI observers. */
    val completionRevision: StateFlow<Long> = _completionRevision.asStateFlow()

    private fun bumpCompletionVersion() {
        _completionRevision.value = completionCounter.incrementAndGet()
    }

    fun peek(id: UUID): T? {
        val value = cache[id]?.completedValueOrNull() ?: return null
        if (maxCachedBytes < Long.MAX_VALUE) {
            synchronized(lruLock) { val _ = lruBytes[id] }
        }
        return value
    }

    fun failure(id: UUID): Throwable? = cache[id]?.completedFailureOrNull()

    fun completedEntries(): Map<UUID, T> {
        val result = LinkedHashMap<UUID, T>()
        for ((id, deferred) in cache.entries) {
            val value = deferred.completedValueOrNull()
            if (value != null) result[id] = value
        }
        return result
    }

    fun release(id: UUID) {
        val d = cache[id] ?: return
        if (d.isCompletedSuccess()) {
            if (cache.remove(id, d)) {
                bumpCompletionVersion()
            }
            synchronized(lruLock) {
                lruBytes.remove(id)?.let { totalCachedBytes = (totalCachedBytes - it).coerceAtLeast(0L) }
            }
        }
    }

    /**
     * Update the in-memory byte ceiling and immediately evict oldest completed entries down to
     * [newMaxCachedBytes]. In-flight requests are preserved; disk cache retains raw payloads.
     */
    fun updateMaxCachedBytes(newMaxCachedBytes: Long) {
        val clamped = newMaxCachedBytes.coerceAtLeast(0L)
        val previous = maxCachedBytes
        maxCachedBytes = clamped
        if (clamped >= Long.MAX_VALUE) return
        val evicted = ArrayList<UUID>()
        synchronized(lruLock) {
            if (previous >= Long.MAX_VALUE && lruBytes.isEmpty()) {
                for ((id, deferred) in cache.entries) {
                    val value = deferred.completedValueOrNull() ?: continue
                    val bytes = sizeOf(value).coerceAtLeast(0L)
                    lruBytes[id] = bytes
                    totalCachedBytes += bytes
                }
            }
            if (totalCachedBytes > clamped) {
                val it = lruBytes.entries.iterator()
                while (totalCachedBytes > clamped && it.hasNext()) {
                    val entry = it.next()
                    totalCachedBytes = (totalCachedBytes - entry.value).coerceAtLeast(0L)
                    evicted += entry.key
                    it.remove()
                }
            }
        }
        var removedAny = false
        for (victim in evicted) {
            val d = cache[victim]
            if (d != null && d.isCompletedSuccess() && cache.remove(victim, d)) {
                removedAny = true
            }
        }
        if (removedAny) bumpCompletionVersion()
    }

    /** Drop completed in-memory entries under OS memory pressure (disk cache retains raw payloads). */
    fun trimMemory() {
        val snapshot = cache.entries.toList()
        var removedAny = false
        for ((id, d) in snapshot) {
            if (d.isCompletedSuccess() && cache.remove(id, d)) {
                removedAny = true
            }
        }
        if (removedAny) bumpCompletionVersion()
        synchronized(lruLock) {
            lruBytes.clear()
            totalCachedBytes = 0L
        }
    }

    val pending: Int get() = cache.values.count { !it.isCompleted }

    fun request(id: UUID, highPriority: Boolean = false): Deferred<Result<T>>? {
        cache[id]?.let {
            it.start()
            if (maxCachedBytes < Long.MAX_VALUE && it.isCompletedSuccess()) {
                synchronized(lruLock) { val _ = lruBytes[id] }
            }
            return it
        }
        val cacheKey = "${cacheKeyPrefix}_$id"
        val cap = capability()
        if (cap == null && diskCache?.enabled != true) return null
        val reqGen = generation.get()
        val activeGate = if (highPriority) priorityGate else gate
        lateinit var job: Deferred<Result<T>>
        job = scope.async(dispatcher, start = CoroutineStart.LAZY) {
            activeGate.withPermit {
                if (generation.get() != reqGen) {
                    throw CancellationException("CapabilityAssetCache reset for grid switch")
                }
                runCatching {
                    val body = diskCache?.takeIf { it.enabled }?.let { dc ->
                        withContext(ioDispatcher) { dc.get(cacheKey) }
                    } ?: run {
                        val activeCap = cap ?: capability()
                        if (activeCap == null) {
                            val _ = cache.remove(id, job)
                            throw IOException("No capability for $label $id")
                        }
                        val expectedDirGen = diskCache?.dirGeneration()
                        val r = http.get(
                            capabilityAssetUrl(activeCap, queryParam, id),
                            headers,
                            timeoutMs,
                            maxResponseBytes = maxResponseBytes,
                        )
                        if (generation.get() != reqGen) {
                            throw CancellationException("CapabilityAssetCache reset for grid switch")
                        }
                        if (!r.ok) throw IOException("$label $id: HTTP ${r.status}")
                        if (r.body.size > maxResponseBytes) {
                            throw IOException("$label $id exceeds $maxResponseBytes byte limit (${r.body.size} bytes)")
                        }
                        diskCache?.takeIf { it.enabled }?.let { dc ->
                            withContext(ioDispatcher) {
                                dc.put(cacheKey, r.body, expectedDirGeneration = expectedDirGen)
                            }
                        }
                        r.body
                    }
                    if (generation.get() != reqGen) {
                        throw CancellationException("CapabilityAssetCache reset for grid switch")
                    }
                    val decoded = decode(body)
                    if (generation.get() != reqGen) {
                        throw CancellationException("CapabilityAssetCache reset for grid switch")
                    }
                    trackCached(id, decoded)
                    decoded
                }
            }
        }
        val prior = cache.putIfAbsent(id, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior
        }
        job.invokeOnCompletion { cause ->
            if (cause == null && job.isCompletedSuccess()) {
                bumpCompletionVersion()
            }
        }
        job.start()
        return job
    }

    private fun trackCached(id: UUID, value: T) {
        val limit = maxCachedBytes
        if (limit >= Long.MAX_VALUE) return
        val bytes = sizeOf(value).coerceAtLeast(0L)
        val evicted = ArrayList<UUID>()
        synchronized(lruLock) {
            lruBytes.remove(id)?.let { totalCachedBytes = (totalCachedBytes - it).coerceAtLeast(0L) }
            lruBytes[id] = bytes
            totalCachedBytes += bytes
            if (totalCachedBytes > limit) {
                val it = lruBytes.entries.iterator()
                while (totalCachedBytes > limit && it.hasNext()) {
                    val entry = it.next()
                    if (entry.key == id) continue
                    totalCachedBytes = (totalCachedBytes - entry.value).coerceAtLeast(0L)
                    evicted += entry.key
                    it.remove()
                }
            }
        }
        for (victim in evicted) {
            val d = cache[victim]
            if (d != null && d.isCompletedSuccess()) cache.remove(victim, d)
        }
    }

    fun clear() {
        generation.incrementAndGet()
        val snapshot = cache.values.toList()
        cache.clear()
        if (snapshot.isNotEmpty()) bumpCompletionVersion()
        for (deferred in snapshot) {
            if (!deferred.isCompleted) deferred.cancel()
        }
        synchronized(lruLock) {
            lruBytes.clear()
            totalCachedBytes = 0L
        }
    }
}
