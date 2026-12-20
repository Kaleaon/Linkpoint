package app.linkpoint.core.net

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.diagnostics.AssetFetcherTelemetry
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
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.completedValueOrNull(): T? = if (isCompleted && !isCancelled) getCompleted().getOrNull() else null

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.completedFailureOrNull(): Throwable? = if (isCompleted && !isCancelled) getCompleted().exceptionOrNull() else null

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<Result<T>>.isCompletedSuccess(): Boolean = isCompleted && !isCancelled && getCompleted().isSuccess

internal class NoCapabilityException(message: String) : IOException(message)

internal fun capabilityAssetUrl(capabilityUrl: String, queryParam: String, id: UUID): String {
    val sep = if (capabilityUrl.contains('?')) '&' else '?'
    return "$capabilityUrl$sep$queryParam=$id"
}

/**
 * Zero-allocation primitive atomic counters for asset fetcher cache, HTTP, and decode telemetry.
 * Derived averages and immutable [AssetFetcherTelemetry] snapshots are computed only on demand.
 */
internal class AssetTelemetryCounters {
    private val ramHits = AtomicLong(0L)
    private val diskHits = AtomicLong(0L)
    private val misses = AtomicLong(0L)
    private val httpErrors = AtomicLong(0L)
    private val activeHttpRequests = AtomicInteger(0)
    private val decodeCount = AtomicLong(0L)
    private val decodeTotalMicros = AtomicLong(0L)
    private val decodeMaxMicros = AtomicLong(0L)
    private val decodeLastMicros = AtomicLong(0L)

    fun recordRamHit() {
        val _ = ramHits.incrementAndGet()
    }

    fun recordDiskHit() {
        val _ = diskHits.incrementAndGet()
    }

    fun recordMiss() {
        val _ = misses.incrementAndGet()
    }

    fun recordHttpError() {
        val _ = httpErrors.incrementAndGet()
    }

    fun beginHttpRequest() {
        val _ = activeHttpRequests.incrementAndGet()
    }

    fun endHttpRequest() {
        val _ = activeHttpRequests.decrementAndGet()
    }

    fun recordDecodeNanos(elapsedNanos: Long) {
        val micros = (elapsedNanos.coerceAtLeast(0L) / 1_000L)
        val _ = decodeCount.incrementAndGet()
        val _ = decodeTotalMicros.addAndGet(micros)
        decodeLastMicros.set(micros)
        var prev = decodeMaxMicros.get()
        while (micros > prev && !decodeMaxMicros.compareAndSet(prev, micros)) {
            prev = decodeMaxMicros.get()
        }
    }

    fun snapshot(pending: Int): AssetFetcherTelemetry {
        val count = decodeCount.get()
        val avgMs = if (count > 0L) (decodeTotalMicros.get().toDouble() / count.toDouble() / 1_000.0).toFloat() else 0f
        return AssetFetcherTelemetry(
            ramHits = ramHits.get(),
            diskHits = diskHits.get(),
            misses = misses.get(),
            httpErrors = httpErrors.get(),
            activeHttpRequests = activeHttpRequests.get().coerceAtLeast(0),
            pending = pending,
            decodeCount = count,
            decodeAvgMs = avgMs,
            decodeMaxMs = decodeMaxMicros.get() / 1_000f,
            decodeLastMs = decodeLastMicros.get() / 1_000f,
        )
    }

    fun snapshotMergedWithDecode(pending: Int, decodeSource: AssetTelemetryCounters): AssetFetcherTelemetry {
        val base = snapshot(pending)
        val count = decodeSource.decodeCount.get()
        val avgMs = if (count > 0L) {
            (decodeSource.decodeTotalMicros.get().toDouble() / count.toDouble() / 1_000.0).toFloat()
        } else {
            0f
        }
        return base.copy(
            ramHits = base.ramHits + decodeSource.ramHits.get(),
            decodeCount = count,
            decodeAvgMs = avgMs,
            decodeMaxMs = decodeSource.decodeMaxMicros.get() / 1_000f,
            decodeLastMs = decodeSource.decodeLastMicros.get() / 1_000f,
        )
    }
}

/**
 * Session-scoped capability download gate and cache shared by `:core` asset fetchers.
 *
 * Each unique [UUID] is downloaded at most once per session (or loaded from [diskCache] when
 * present), with losing `putIfAbsent` race jobs cancelled before starting. Local [diskCache]
 * lookups run before acquiring a network permit from the bounded concurrency gate, and the
 * network permit is released before disk persistence and synchronous [decode] so warm disk hits
 * and CPU decodes do not block concurrent network downloads.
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
    private val gate = DynamicConcurrencyGate(maxConcurrent)
    private val priorityGate = DynamicConcurrencyGate(maxPriorityConcurrent)

    @Volatile
    private var _maxResponseBytes: Int = maxResponseBytes.coerceAtLeast(1)

    val maxConcurrent: Int
        get() = gate.maxPermits

    val maxPriorityConcurrent: Int
        get() = priorityGate.maxPermits

    val maxResponseBytes: Int
        get() = _maxResponseBytes

    @Volatile
    var maxCachedBytes: Long = maxCachedBytes.coerceAtLeast(0L)
        private set
    private val cache = ConcurrentHashMap<UUID, Deferred<Result<T>>>()
    private val completionCounter = AtomicLong(0L)
    private val _completionRevision = MutableStateFlow(0L)
    private val lruLock = Any()
    private val lruBytes = LinkedHashMap<UUID, Long>(64, 0.75f, true)
    private var totalCachedBytes = 0L
    private val generation = AtomicLong(0L)
    private val telemetry = AssetTelemetryCounters()

    /** Snapshot of RAM/disk cache hits, misses, HTTP errors, active HTTP requests, and decode latency. */
    fun telemetrySnapshot(): AssetFetcherTelemetry = telemetry.snapshot(pending)

    /** Snapshot combining this cache's download/disk counters with an external decode counter (e.g. [MeshFetcher]). */
    fun telemetrySnapshotWithDecode(decodeCounters: AssetTelemetryCounters, pendingOverride: Int = pending): AssetFetcherTelemetry = telemetry.snapshotMergedWithDecode(pendingOverride, decodeCounters)

    /** Monotonic counter incremented after each asset completes or is evicted/cleared. */
    val completionVersion: Long get() = completionCounter.get()

    /** Reactive stream of [completionVersion] for UI observers. */
    val completionRevision: StateFlow<Long> = _completionRevision.asStateFlow()

    private fun bumpCompletionVersion() {
        _completionRevision.value = completionCounter.incrementAndGet()
    }

    fun peek(id: UUID): T? {
        val value = cache[id]?.completedValueOrNull() ?: return null
        telemetry.recordRamHit()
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
     * Update normal and priority concurrency ceilings and the HTTP response size cap at runtime
     * without cancelling or failing in-flight downloads.
     */
    fun updateLimits(
        maxConcurrent: Int = this.maxConcurrent,
        maxPriorityConcurrent: Int = this.maxPriorityConcurrent,
        maxResponseBytes: Int = this.maxResponseBytes,
    ) {
        gate.updateLimit(maxConcurrent)
        priorityGate.updateLimit(maxPriorityConcurrent)
        _maxResponseBytes = maxResponseBytes.coerceAtLeast(1)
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
        // ArrayList(Collection) iterates via hasNext/next; Kotlin toList() on a
        // size-1 ConcurrentHashMap view calls iterator.next() unchecked and throws
        // NoSuchElementException when a concurrent clear() removes the sole entry.
        val snapshot = ArrayList(cache.entries)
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
            if (!it.isCancelled) {
                it.start()
                if (it.isCompletedSuccess()) {
                    telemetry.recordRamHit()
                    if (maxCachedBytes < Long.MAX_VALUE) {
                        synchronized(lruLock) { val _ = lruBytes[id] }
                    }
                }
                return it
            }
            val _ = cache.remove(id, it)
        }
        val cacheKey = "${cacheKeyPrefix}_$id"
        val cap = capability()
        if (cap == null && diskCache?.enabled != true) return null
        val reqGen = generation.get()
        val activeGate = if (highPriority) priorityGate else gate
        lateinit var job: Deferred<Result<T>>
        job = scope.async(dispatcher, start = CoroutineStart.LAZY) {
            if (generation.get() != reqGen) {
                throw CancellationException("CapabilityAssetCache reset for grid switch")
            }
            runCatching {
                val diskBytes = diskCache?.takeIf { it.enabled }?.let { dc ->
                    withContext(ioDispatcher) { dc.get(cacheKey) }
                }
                val body = if (diskBytes != null) {
                    telemetry.recordDiskHit()
                    diskBytes
                } else {
                    telemetry.recordMiss()
                    if (generation.get() != reqGen) {
                        throw CancellationException("CapabilityAssetCache reset for grid switch")
                    }
                    val activeCap = cap ?: capability()
                    if (activeCap == null) {
                        val _ = cache.remove(id, job)
                        throw NoCapabilityException("No capability for $label $id")
                    }
                    var expectedDirGen: Long? = null
                    val downloaded = activeGate.withPermit {
                        if (generation.get() != reqGen) {
                            throw CancellationException("CapabilityAssetCache reset for grid switch")
                        }
                        expectedDirGen = diskCache?.dirGeneration()
                        val responseLimit = maxResponseBytes
                        telemetry.beginHttpRequest()
                        val r = try {
                            http.get(
                                capabilityAssetUrl(activeCap, queryParam, id),
                                headers,
                                timeoutMs,
                                maxResponseBytes = responseLimit,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            telemetry.recordHttpError()
                            throw e
                        } finally {
                            telemetry.endHttpRequest()
                        }
                        if (generation.get() != reqGen) {
                            throw CancellationException("CapabilityAssetCache reset for grid switch")
                        }
                        if (!r.ok) {
                            telemetry.recordHttpError()
                            throw IOException("$label $id: HTTP ${r.status}")
                        }
                        if (r.body.size > responseLimit) {
                            telemetry.recordHttpError()
                            throw IOException("$label $id exceeds $responseLimit byte limit (${r.body.size} bytes)")
                        }
                        r.body
                    }
                    if (generation.get() != reqGen) {
                        throw CancellationException("CapabilityAssetCache reset for grid switch")
                    }
                    diskCache?.takeIf { it.enabled }?.let { dc ->
                        withContext(ioDispatcher) {
                            dc.put(cacheKey, downloaded, expectedDirGeneration = expectedDirGen)
                        }
                    }
                    downloaded
                }
                if (generation.get() != reqGen) {
                    throw CancellationException("CapabilityAssetCache reset for grid switch")
                }
                val decodeStartNs = System.nanoTime()
                val decoded = decode(body)
                telemetry.recordDecodeNanos(System.nanoTime() - decodeStartNs)
                if (generation.get() != reqGen) {
                    throw CancellationException("CapabilityAssetCache reset for grid switch")
                }
                trackCached(id, decoded, reqGen)
                decoded
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }
        }
        val prior = cache.putIfAbsent(id, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior
        }
        if (generation.get() != reqGen) {
            val _ = cache.remove(id, job)
            job.cancel()
            return job
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                val _ = cache.remove(id, job)
            } else if (generation.get() == reqGen && job.isCompletedSuccess()) {
                bumpCompletionVersion()
            }
        }
        job.start()
        return job
    }

    private fun trackCached(id: UUID, value: T, reqGen: Long) {
        val limit = maxCachedBytes
        if (limit >= Long.MAX_VALUE) return
        val bytes = sizeOf(value).coerceAtLeast(0L)
        val evicted = ArrayList<UUID>()
        synchronized(lruLock) {
            if (generation.get() != reqGen) {
                throw CancellationException("CapabilityAssetCache reset for grid switch")
            }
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
        if (generation.get() != reqGen) {
            throw CancellationException("CapabilityAssetCache reset for grid switch")
        }
        for (victim in evicted) {
            val d = cache[victim]
            if (d != null && d.isCompletedSuccess()) {
                val _ = cache.remove(victim, d)
            }
        }
    }

    fun clear() {
        synchronized(lruLock) {
            val _ = generation.incrementAndGet()
            lruBytes.clear()
            totalCachedBytes = 0L
        }
        val snapshot = ArrayList(cache.values)
        cache.clear()
        if (snapshot.isNotEmpty()) bumpCompletionVersion()
        for (deferred in snapshot) {
            if (!deferred.isCompleted) deferred.cancel()
        }
    }
}
