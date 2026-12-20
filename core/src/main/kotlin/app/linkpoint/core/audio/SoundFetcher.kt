package app.linkpoint.core.audio

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.DynamicConcurrencyGate
import app.linkpoint.core.net.Http
import app.linkpoint.core.scene.AssetStreamingTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** A downloaded sound: the Ogg Vorbis file itself (for the platform's decoder) and what we learned from its headers. */
class Sound(val id: UUID, val bytes: ByteArray, val info: OggInfo)

/**
 * Downloads sound assets through the region's ViewerAsset capability (`?sound_id=<uuid>`), checks they are Ogg Vorbis and
 * keeps them in a size-limited memory LRU cache backed by an optional persistent [diskCache]. [request] is cheap to call every tick.
 * A failed download is remembered for [retryAfterMs] so a missing asset is not hammered, then tried again.
 */
class SoundFetcher(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
    maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    maxBytesPerSound: Int = DEFAULT_MAX_BYTES_PER_SOUND,
    private val retryAfterMs: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val diskCache: DiskByteCache? = null,
) : SoundAssets {
    private val gate = DynamicConcurrencyGate(maxConcurrent)

    @Volatile
    private var _maxCacheBytes: Long = maxCacheBytes.coerceAtLeast(0L)

    @Volatile
    private var _maxBytesPerSound: Int = maxBytesPerSound.coerceAtLeast(1)

    val maxConcurrent: Int
        get() = gate.maxPermits

    val maxCacheBytes: Long
        get() = _maxCacheBytes

    val maxBytesPerSound: Int
        get() = _maxBytesPerSound
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private class Entry(val result: CompletableDeferred<Result<Sound>>, var at: Long = 0L, var job: Job? = null)
    private val entries = object : LinkedHashMap<UUID, Entry>(64, 0.75f, true) {}
    private var cachedBytes = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    fun peek(id: UUID): Sound? = synchronized(lock) { entries[id] }?.result?.let {
        if (it.isCompleted && !it.isCancelled) it.getCompleted().getOrNull() else null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun failure(id: UUID): Throwable? = synchronized(lock) { entries[id] }?.result?.let {
        if (it.isCompleted && !it.isCancelled) it.getCompleted().exceptionOrNull() else null
    }

    override fun isReady(soundId: UUID) = peek(soundId) != null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun request(soundId: UUID) {
        val _ = requestEntry(soundId, forceRetry = false)
    }

    /**
     * Fetches and returns [Sound] (with parsed [OggInfo] duration metadata), awaiting any in-flight download.
     * When [forceRetry] is true, bypasses the [retryAfterMs] failure cooldown to start a fresh download.
     */
    suspend fun fetch(soundId: UUID, forceRetry: Boolean = false): Result<Sound> {
        val entry = requestEntry(soundId, forceRetry = forceRetry)
            ?: return Result.failure(java.io.IOException("No ViewerAsset capability for sound $soundId"))
        return try {
            entry.result.await()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun requestEntry(soundId: UUID, forceRetry: Boolean): Entry? {
        val cacheKey = "sound_$soundId"
        val cap = capability()
        if (cap == null && diskCache?.contains(cacheKey) != true) return null
        val reqGen: Long
        val mine = CompletableDeferred<Result<Sound>>()
        val entry: Entry
        synchronized(lock) {
            reqGen = generation.get()
            val existing = entries[soundId]
            if (existing != null) {
                val done = existing.result.isCompleted
                val cancelled = existing.result.isCancelled
                val failed = done && !cancelled && existing.result.getCompleted().isFailure
                if (!cancelled && (!failed || (!forceRetry && clock() - existing.at < retryAfterMs))) {
                    return existing
                }
            }
            entry = Entry(mine, clock())
            entries[soundId] = entry
        }
        val job = scope.async {
            try {
                val result = gate.withPermit {
                    if (generation.get() != reqGen) {
                        throw CancellationException("SoundFetcher reset for grid switch")
                    }
                    runCatching {
                        val cached = diskCache?.get(cacheKey)
                        if (cached != null) {
                            Sound(soundId, cached, OggInfo.parse(cached))
                        } else {
                            val expectedDirGen = diskCache?.dirGeneration()
                            val activeCap = cap ?: capability() ?: throw java.io.IOException("No ViewerAsset capability for sound $soundId")
                            val sep = if (activeCap.contains('?')) '&' else '?'
                            val soundByteLimit = maxBytesPerSound
                            val r = http.get(
                                "$activeCap${sep}sound_id=$soundId",
                                mapOf("Accept" to "application/ogg"),
                                30_000,
                                maxResponseBytes = soundByteLimit,
                            )
                            if (generation.get() != reqGen) {
                                throw CancellationException("SoundFetcher reset for grid switch")
                            }
                            if (!r.ok) throw java.io.IOException("Sound $soundId: HTTP ${r.status}")
                            if (r.body.size > soundByteLimit) throw java.io.IOException("Sound $soundId is ${r.body.size} bytes, more than the $soundByteLimit limit")
                            val parsed = OggInfo.parse(r.body)
                            diskCache?.put(cacheKey, r.body, expectedDirGeneration = expectedDirGen)
                            Sound(soundId, r.body, parsed)
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                    }
                }
                var stale = false
                synchronized(lock) {
                    if (generation.get() == reqGen && entries[soundId] === entry) {
                        entry.at = clock()
                        result.getOrNull()?.let {
                            cachedBytes += it.bytes.size
                            evict(keep = soundId)
                        }
                    } else {
                        if (entries[soundId] === entry) {
                            val _ = entries.remove(soundId)
                        }
                        stale = true
                    }
                }
                if (stale) {
                    mine.cancel(CancellationException("SoundFetcher reset for grid switch"))
                } else {
                    val _ = mine.complete(result)
                }
            } catch (ce: CancellationException) {
                synchronized(lock) {
                    if (entries[soundId] === entry) {
                        val _ = entries.remove(soundId)
                    }
                }
                mine.cancel(ce)
                throw ce
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                synchronized(lock) {
                    if (entries[soundId] === entry) {
                        val _ = entries.remove(soundId)
                    }
                }
                if (!mine.isCompleted) {
                    mine.cancel(cause as? CancellationException ?: CancellationException("SoundFetcher job cancelled", cause))
                }
            }
        }
        synchronized(lock) {
            if (generation.get() == reqGen && entries[soundId] === entry) {
                entry.job = job
            } else {
                if (entries[soundId] === entry) {
                    val _ = entries.remove(soundId)
                }
                if (!entry.result.isCompleted) {
                    entry.result.cancel(CancellationException("SoundFetcher reset for grid switch"))
                }
                job.cancel()
            }
        }
        return entry
    }

    /**
     * Update download concurrency and per-sound byte ceiling live after runtime device-tier
     * reclassification without cancelling in-flight sound downloads.
     */
    fun updateTierLimits(tier: AssetStreamingTier) {
        gate.updateLimit(tier.soundMaxConcurrent)
        _maxBytesPerSound = tier.soundMaxBytesPerSound.coerceAtLeast(1)
    }

    /** Update the in-memory sound byte cache ceiling and immediately evict oldest completed entries. */
    fun updateCacheLimits(maxCacheBytes: Long) {
        val clamped = maxCacheBytes.coerceAtLeast(0L)
        synchronized(lock) {
            _maxCacheBytes = clamped
            evict(keep = null)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun evict(keep: UUID?) {
        val limit = _maxCacheBytes
        val it = entries.entries.iterator()
        while (cachedBytes > limit && it.hasNext()) {
            val (id, e) = it.next()
            if ((keep != null && id == keep) || !e.result.isCompleted || e.result.isCancelled) continue
            val s = e.result.getCompleted().getOrNull()
            if (s != null) {
                cachedBytes = (cachedBytes - s.bytes.size).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    /** Drop completed cached sounds from RAM under OS memory pressure (disk cache retains Ogg bytes). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun trimMemory() = synchronized(lock) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val (_, e) = it.next()
            if (!e.result.isCompleted || e.result.isCancelled) continue
            val s = e.result.getCompleted().getOrNull()
            if (s != null) {
                cachedBytes = (cachedBytes - s.bytes.size).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    fun clear() {
        val jobsToCancel = ArrayList<Job>()
        synchronized(lock) {
            val _ = generation.incrementAndGet()
            for (e in entries.values) {
                e.job?.let { jobsToCancel += it }
                if (!e.result.isCompleted) e.result.cancel()
            }
            entries.clear()
            cachedBytes = 0
        }
        for (j in jobsToCancel) j.cancel()
    }

    companion object {
        const val DEFAULT_MAX_CACHE_BYTES: Long = 24L * 1024 * 1024
        const val DEFAULT_MAX_BYTES_PER_SOUND: Int = 4 * 1024 * 1024
        const val DEFAULT_MAX_CONCURRENT: Int = 4

        /** Construct a [SoundFetcher] configured with the limits of [tier]. */
        fun forStreamingTier(
            tier: AssetStreamingTier,
            http: Http,
            scope: CoroutineScope,
            capability: () -> String?,
            maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
            retryAfterMs: Long = 30_000,
            clock: () -> Long = System::currentTimeMillis,
            diskCache: DiskByteCache? = null,
        ): SoundFetcher = SoundFetcher(
            http = http,
            scope = scope,
            capability = capability,
            maxCacheBytes = maxCacheBytes,
            maxBytesPerSound = tier.soundMaxBytesPerSound,
            retryAfterMs = retryAfterMs,
            clock = clock,
            maxConcurrent = tier.soundMaxConcurrent,
            diskCache = diskCache,
        )
    }
}
