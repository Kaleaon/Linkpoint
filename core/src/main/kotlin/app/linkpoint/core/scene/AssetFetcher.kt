package app.linkpoint.core.scene

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.diagnostics.AssetFetcherTelemetry
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.net.AssetTelemetryCounters
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.DynamicConcurrencyGate
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.NoCapabilityException
import app.linkpoint.core.net.completedFailureOrNull
import app.linkpoint.core.net.completedValueOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Downloads mesh assets from the region's GetMesh2/GetMesh capability and decodes them. Results
 * (including failures) are remembered so an object is requested once. One asset carries all four
 * LOD blocks, so the download happens once per id while the decode is per LOD: [peek] takes the
 * distance-appropriate LOD (design §6, session 235 — [MeshLod]) and decodes it on first use.
 */
class MeshFetcher(
    http: Http,
    private val scope: CoroutineScope,
    capability: () -> String?,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    diskCache: DiskByteCache? = null,
    maxRawCacheBytes: Long = DEFAULT_MAX_RAW_MESH_CACHE_BYTES,
    maxDecodedEntries: Int = DEFAULT_MAX_DECODED_MESH_ENTRIES,
    maxDecodedCacheBytes: Long = DEFAULT_MAX_DECODED_MESH_CACHE_BYTES,
    maxPriorityConcurrent: Int = (maxConcurrent / 2).coerceAtLeast(2),
    maxDecodeConcurrent: Int = DEFAULT_MAX_DECODE_CONCURRENT,
    maxPriorityDecodeConcurrent: Int = DEFAULT_MAX_PRIORITY_DECODE_CONCURRENT,
    maxResponseBytes: Int = MAX_MESH_RESPONSE_BYTES,
    maxInflatedBytes: Int = LlMesh.DEFAULT_MAX_INFLATED_BYTES,
) {
    private val decodeGate = DynamicConcurrencyGate(maxDecodeConcurrent)
    private val priorityDecodeGate = DynamicConcurrencyGate(maxPriorityDecodeConcurrent)

    @Volatile
    private var _maxInflatedBytes: Int = maxInflatedBytes.coerceAtLeast(1)

    @Volatile
    var maxDecodedEntries: Int = maxDecodedEntries.coerceAtLeast(1)
        private set

    @Volatile
    var maxDecodedCacheBytes: Long = maxDecodedCacheBytes.coerceAtLeast(0L)
        private set

    @Volatile
    internal var meshDecoder: (ByteArray, String?, Int) -> LlMesh.Decoded = LlMesh::decode

    /** Raw asset bytes, downloaded once per id and bounded in RAM (persisted in [diskCache]). */
    private val downloads = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "mesh_id",
        label = "Mesh",
        maxConcurrent = maxConcurrent.coerceAtLeast(1),
        headers = mapOf("Accept" to "application/vnd.ll.mesh"),
        timeoutMs = 60_000,
        maxResponseBytes = maxResponseBytes.coerceAtLeast(1),
        diskCache = diskCache,
        cacheKeyPrefix = "mesh",
        maxCachedBytes = maxRawCacheBytes,
        sizeOf = { it.size.toLong() },
        maxPriorityConcurrent = maxPriorityConcurrent.coerceAtLeast(1),
    ) { it }

    val maxConcurrent: Int
        get() = downloads.maxConcurrent

    val maxPriorityConcurrent: Int
        get() = downloads.maxPriorityConcurrent

    val maxDecodeConcurrent: Int
        get() = decodeGate.maxPermits

    val maxPriorityDecodeConcurrent: Int
        get() = priorityDecodeGate.maxPermits

    val maxResponseBytes: Int
        get() = downloads.maxResponseBytes

    val maxInflatedBytes: Int
        get() = _maxInflatedBytes

    val maxRawCacheBytes: Long
        get() = downloads.maxCachedBytes

    /** Decoded meshes, one job per (id, preferred LOD); a null LOD means highest available. */
    private val decoded = ConcurrentHashMap<Pair<UUID, String?>, Deferred<Result<LlMesh.Decoded>>>()
    private val triangleCounts = ConcurrentHashMap<UUID, Int>()
    private val headRiggedFlags = ConcurrentHashMap<UUID, Boolean>()
    private val decodedLruLock = Any()
    private val decodedLru = LinkedHashMap<Pair<UUID, String?>, Long>(64, 0.75f, true)
    private var decodedLruBytes: Long = 0L
    private val generation = AtomicLong(0L)
    private val decodeCompletionCounter = AtomicLong(0L)
    private val decodeTelemetry = AssetTelemetryCounters()

    /** Snapshot of mesh cache hits, misses, HTTP errors, active HTTP requests, and decode latency. */
    fun telemetrySnapshot(): AssetFetcherTelemetry = downloads.telemetrySnapshotWithDecode(decodeTelemetry)

    /** Monotonic version incremented whenever a mesh asset's cached triangle count or head-rigged metadata is populated, updated, or cleared. */
    val decodeCompletionVersion: Long get() = decodeCompletionCounter.get()

    /**
     * Non-blocking, allocation-free lookup of the cached decoded triangle count for mesh asset [id],
     * or `null` while no LOD of the asset has finished decoding. Never triggers synchronous decoding.
     */
    fun peekTriangleCount(id: UUID): Int? = triangleCounts[id]

    /**
     * Non-blocking, allocation-free lookup of whether decoded mesh asset [id] is a rigged
     * head-region mesh (`LlMesh.Decoded.isRiggedHeadRegion`), or `false` while undecoded.
     * Never triggers synchronous decoding.
     */
    fun peekIsHeadRigged(id: UUID): Boolean = headRiggedFlags[id] == true

    internal val decodedCacheBytes: Long get() = synchronized(decodedLruLock) { decodedLruBytes }
    internal val decodedCacheEntryCount: Int get() = synchronized(decodedLruLock) { decodedLru.size }

    /** The decoded mesh at the requested LOD if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: UUID, preferredLod: String? = null): LlMesh.Decoded? {
        val key = id to preferredLod
        val done = decoded[key]
        if (done != null) {
            if (done.isCancelled) {
                val _ = decoded.remove(key, done)
            } else {
                val value = done.completedValueOrNull()
                if (value != null) {
                    decodeTelemetry.recordRamHit()
                    synchronized(decodedLruLock) { val _ = decodedLru[key] }
                }
                return value
            }
        }
        // No decode job yet: if the bytes already landed, decode them synchronously (one-off per LOD).
        val reqGen = generation.get()
        val bytes = downloads.peek(id) ?: return null
        if (generation.get() != reqGen) return null
        val decodeStartNs = System.nanoTime()
        val result = runCatching { meshDecoder(bytes, preferredLod, maxInflatedBytes) }.onFailure { err ->
            if (err is CancellationException) throw err
        }
        if (result.isSuccess) decodeTelemetry.recordDecodeNanos(System.nanoTime() - decodeStartNs)
        if (generation.get() != reqGen) return null
        val decodedMesh = result.getOrNull()
        val entry = CompletableDeferred(result)
        if (decoded.putIfAbsent(key, entry) == null) {
            if (generation.get() != reqGen) {
                val _ = decoded.remove(key, entry)
                return null
            }
            if (decodedMesh != null && !trackDecodedKey(key, decodedMesh, reqGen)) {
                val _ = decoded.remove(key, entry)
                return null
            }
        }
        if (generation.get() != reqGen) return null
        decodedMesh?.let { recordDecodedMesh(id, it, reqGen) }
        return if (generation.get() == reqGen) decodedMesh else null
    }

    /**
     * Non-blocking render-thread peek (Aurora-Viewer streaming): returns an already-decoded LOD
     * immediately, or kicks off an asynchronous `Dispatchers.Default` decode gated by the tier
     * decode semaphore when raw bytes have already landed without ever stalling the UI/GL frame
     * thread.
     */
    fun peekNonBlocking(
        id: UUID,
        preferredLod: String? = null,
        highPriority: Boolean = false,
    ): LlMesh.Decoded? {
        val key = id to preferredLod
        val done = decoded[key]
        if (done != null) {
            if (done.isCancelled) {
                val _ = decoded.remove(key, done)
            } else {
                val value = done.completedValueOrNull()
                if (value != null) {
                    decodeTelemetry.recordRamHit()
                    synchronized(decodedLruLock) { val _ = decodedLru[key] }
                }
                return value
            }
        }
        val reqGen = generation.get()
        val bytes = downloads.peek(id) ?: return null
        if (generation.get() != reqGen) return null
        val activeDecodeGate = if (highPriority) priorityDecodeGate else decodeGate
        val job = scope.async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
            activeDecodeGate.withPermit {
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                val decodeStartNs = System.nanoTime()
                val result = runCatching {
                    meshDecoder(bytes, preferredLod, maxInflatedBytes)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                }
                if (result.isSuccess) decodeTelemetry.recordDecodeNanos(System.nanoTime() - decodeStartNs)
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                result.getOrNull()?.let { mesh ->
                    if (!trackDecodedKey(key, mesh, reqGen)) {
                        throw CancellationException("MeshFetcher reset for grid switch")
                    }
                    recordDecodedMesh(id, mesh, reqGen)
                }
                result
            }
        }
        val prior = decoded.putIfAbsent(key, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior.completedValueOrNull()
        }
        if (generation.get() != reqGen) {
            val _ = decoded.remove(key, job)
            job.cancel()
            return null
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                val _ = decoded.remove(key, job)
            }
        }
        job.start()
        return null
    }

    /**
     * Start (or join) the download and background LOD decode.
     * Set [highPriority] = true for self/nearby avatars and worn attachments so they stream ahead
     * of distant scenery.
     */
    fun request(
        id: UUID,
        preferredLod: String? = null,
        highPriority: Boolean = false,
    ): Deferred<Result<LlMesh.Decoded>>? {
        val reqGen = generation.get()
        val download = downloads.request(id, highPriority = highPriority) ?: return null
        val key = id to preferredLod
        decoded[key]?.let {
            if (!it.isCancelled) {
                it.start()
                return it
            }
            val _ = decoded.remove(key, it)
        }
        if (generation.get() != reqGen) {
            return CompletableDeferred<Result<LlMesh.Decoded>>().apply {
                cancel(CancellationException("MeshFetcher reset for grid switch"))
            }
        }
        val activeDecodeGate = if (highPriority) priorityDecodeGate else decodeGate
        lateinit var job: Deferred<Result<LlMesh.Decoded>>
        job = scope.async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            val dlResult = download.await()
            val bytes = dlResult.getOrElse { err ->
                if (err is CancellationException) throw err
                if (err is NoCapabilityException) {
                    val _ = decoded.remove(key, job)
                }
                return@async Result.failure(err)
            }
            if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
            activeDecodeGate.withPermit {
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                val decodeStartNs = System.nanoTime()
                val result = runCatching {
                    meshDecoder(bytes, preferredLod, maxInflatedBytes)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                }
                if (result.isSuccess) decodeTelemetry.recordDecodeNanos(System.nanoTime() - decodeStartNs)
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                result.getOrNull()?.let { mesh ->
                    if (!trackDecodedKey(key, mesh, reqGen)) {
                        throw CancellationException("MeshFetcher reset for grid switch")
                    }
                    recordDecodedMesh(id, mesh, reqGen)
                }
                result
            }
        }
        val prior = decoded.putIfAbsent(key, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior
        }
        if (generation.get() != reqGen) {
            val _ = decoded.remove(key, job)
            job.cancel()
            return job
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                val _ = decoded.remove(key, job)
            }
        }
        job.start()
        return job
    }

    fun failure(id: UUID): Throwable? = decoded.entries.firstNotNullOfOrNull { if (it.key.first == id) it.value.completedFailureOrNull() else null }
        ?: downloads.failure(id)

    /** Snapshot of all currently decoded LLMesh assets in memory, keyed by mesh asset UUID. */
    fun loadedMeshes(): Map<UUID, LlMesh.Decoded> {
        val reqGen = generation.get()
        val result = LinkedHashMap<UUID, LlMesh.Decoded>()
        for ((key, deferred) in decoded.entries) {
            val value = deferred.completedValueOrNull()
            if (value != null && !result.containsKey(key.first)) {
                result[key.first] = value
            }
        }
        for ((id, rawBytes) in downloads.completedEntries()) {
            if (generation.get() != reqGen) break
            if (!result.containsKey(id)) {
                val dec = runCatching { meshDecoder(rawBytes, null, maxInflatedBytes) }.onFailure { err ->
                    if (err is CancellationException) throw err
                }.getOrNull() ?: continue
                if (generation.get() != reqGen) break
                val key = id to null
                val entry = CompletableDeferred(Result.success(dec))
                if (decoded.putIfAbsent(key, entry) == null) {
                    if (generation.get() != reqGen) {
                        val _ = decoded.remove(key, entry)
                        break
                    }
                    if (!trackDecodedKey(key, dec, reqGen)) {
                        val _ = decoded.remove(key, entry)
                        break
                    }
                }
                if (generation.get() != reqGen) break
                recordDecodedMesh(id, dec, reqGen)
                result[id] = dec
            }
        }
        return if (generation.get() == reqGen) result else emptyMap()
    }

    /**
     * Update download/decode concurrency, HTTP payload size, and inflated mesh block limits live
     * after runtime device-tier reclassification without cancelling in-flight requests.
     */
    fun updateTierLimits(tier: AssetStreamingTier) {
        downloads.updateLimits(
            maxConcurrent = tier.meshMaxConcurrent,
            maxPriorityConcurrent = tier.meshMaxPriorityConcurrent,
            maxResponseBytes = tier.meshMaxResponseBytes,
        )
        decodeGate.updateLimit(tier.meshMaxDecodeConcurrent)
        priorityDecodeGate.updateLimit(tier.meshMaxPriorityDecodeConcurrent)
        _maxInflatedBytes = tier.meshMaxInflatedBytes.coerceAtLeast(1)
    }

    /** Update raw byte, decoded entry, and decoded byte ceilings and immediately evict excess completed meshes. */
    fun updateCacheLimits(
        maxRawCacheBytes: Long,
        maxDecodedEntries: Int,
        maxDecodedCacheBytes: Long = this.maxDecodedCacheBytes,
    ) {
        downloads.updateMaxCachedBytes(maxRawCacheBytes)
        val clampedDecoded = maxDecodedEntries.coerceAtLeast(1)
        val clampedDecodedBytes = maxDecodedCacheBytes.coerceAtLeast(0L)
        this.maxDecodedEntries = clampedDecoded
        this.maxDecodedCacheBytes = clampedDecodedBytes
        val evicted = ArrayList<Pair<UUID, String?>>()
        synchronized(decodedLruLock) {
            val overEntries = decodedLru.size > clampedDecoded
            val overBytes = clampedDecodedBytes > 0L && decodedLru.size > 1 && decodedLruBytes > clampedDecodedBytes
            if (overEntries || overBytes) {
                val it = decodedLru.entries.iterator()
                while (it.hasNext() && (
                        decodedLru.size > clampedDecoded ||
                            (clampedDecodedBytes > 0L && decodedLru.size > 1 && decodedLruBytes > clampedDecodedBytes)
                        )
                ) {
                    val entry = it.next()
                    decodedLruBytes = (decodedLruBytes - entry.value).coerceAtLeast(0L)
                    evicted += entry.key
                    it.remove()
                }
            }
        }
        for (victim in evicted) {
            val d = decoded[victim]
            if (d != null && d.completedValueOrNull() != null) {
                val _ = decoded.remove(victim, d)
            }
        }
    }

    /** Drop completed raw and decoded meshes from RAM under OS memory pressure. */
    fun trimMemory() {
        downloads.trimMemory()
        val snapshot = ArrayList(decoded.entries)
        for ((key, deferred) in snapshot) {
            if (deferred.completedValueOrNull() != null) decoded.remove(key, deferred)
        }
        synchronized(decodedLruLock) {
            decodedLru.clear()
            decodedLruBytes = 0L
        }
    }

    private fun trackDecodedKey(key: Pair<UUID, String?>, mesh: LlMesh.Decoded, reqGen: Long): Boolean {
        if (maxDecodedEntries <= 0 && maxDecodedCacheBytes <= 0L) return generation.get() == reqGen
        val estimatedBytes = estimateDecodedMeshBytes(mesh)
        val evicted = ArrayList<Pair<UUID, String?>>()
        synchronized(decodedLruLock) {
            if (generation.get() != reqGen) return false
            decodedLru.remove(key)?.let { previousBytes ->
                decodedLruBytes = (decodedLruBytes - previousBytes).coerceAtLeast(0L)
            }
            decodedLru[key] = estimatedBytes
            decodedLruBytes += estimatedBytes
            val overEntries = maxDecodedEntries > 0 && decodedLru.size > maxDecodedEntries
            val overBytes = maxDecodedCacheBytes > 0L && decodedLru.size > 1 && decodedLruBytes > maxDecodedCacheBytes
            if (overEntries || overBytes) {
                val it = decodedLru.entries.iterator()
                while (it.hasNext() && (
                        (maxDecodedEntries > 0 && decodedLru.size > maxDecodedEntries) ||
                            (maxDecodedCacheBytes > 0L && decodedLru.size > 1 && decodedLruBytes > maxDecodedCacheBytes)
                        )
                ) {
                    val entry = it.next()
                    if (entry.key == key) continue
                    decodedLruBytes = (decodedLruBytes - entry.value).coerceAtLeast(0L)
                    evicted += entry.key
                    it.remove()
                }
            }
        }
        if (generation.get() != reqGen) return false
        for (victim in evicted) {
            val d = decoded[victim]
            if (d != null && d.completedValueOrNull() != null) {
                val _ = decoded.remove(victim, d)
            }
        }
        return true
    }

    private fun recordDecodedMesh(id: UUID, mesh: LlMesh.Decoded, reqGen: Long) {
        if (generation.get() != reqGen) return
        var tris = 0
        val faces = mesh.faces
        for (i in faces.indices) {
            tris += faces[i].indices.size / 3
        }
        var updated = false
        while (true) {
            if (generation.get() != reqGen) return
            val prev = triangleCounts[id]
            if (prev == null) {
                if (triangleCounts.putIfAbsent(id, tris) == null) {
                    if (generation.get() != reqGen) {
                        val _ = triangleCounts.remove(id, tris)
                        return
                    }
                    updated = true
                    break
                }
            } else if (tris > prev) {
                if (triangleCounts.replace(id, prev, tris)) {
                    if (generation.get() != reqGen) {
                        val _ = triangleCounts.remove(id, tris)
                        return
                    }
                    updated = true
                    break
                }
            } else {
                break
            }
        }
        val isHeadRigged = mesh.isRiggedHeadRegion
        while (true) {
            if (generation.get() != reqGen) return
            val prevHead = headRiggedFlags[id]
            if (prevHead == null) {
                if (headRiggedFlags.putIfAbsent(id, isHeadRigged) == null) {
                    if (generation.get() != reqGen) {
                        val _ = headRiggedFlags.remove(id, isHeadRigged)
                        return
                    }
                    updated = true
                    break
                }
            } else if (isHeadRigged && !prevHead) {
                if (headRiggedFlags.replace(id, false, true)) {
                    if (generation.get() != reqGen) {
                        val _ = headRiggedFlags.remove(id, true)
                        return
                    }
                    updated = true
                    break
                }
            } else {
                break
            }
        }
        if (updated && generation.get() == reqGen) {
            val _ = decodeCompletionCounter.incrementAndGet()
        }
    }

    fun clear() {
        val _ = generation.incrementAndGet()
        downloads.clear()
        synchronized(decodedLruLock) {
            decodedLru.clear()
            decodedLruBytes = 0L
        }
        val snapshot = ArrayList(decoded.values)
        decoded.clear()
        triangleCounts.clear()
        headRiggedFlags.clear()
        val _ = decodeCompletionCounter.incrementAndGet()
        for (deferred in snapshot) {
            if (!deferred.isCompleted) deferred.cancel()
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT: Int = 6
        const val DEFAULT_MAX_PRIORITY_CONCURRENT: Int = 3
        const val DEFAULT_MAX_DECODE_CONCURRENT: Int = 4
        const val DEFAULT_MAX_PRIORITY_DECODE_CONCURRENT: Int = 2
        const val DEFAULT_MAX_RAW_MESH_CACHE_BYTES: Long = 12L * 1024 * 1024
        const val DEFAULT_MAX_DECODED_MESH_ENTRIES: Int = 192
        const val DEFAULT_MAX_DECODED_MESH_CACHE_BYTES: Long = 32L * 1024 * 1024
        const val MAX_MESH_RESPONSE_BYTES: Int = 32 * 1024 * 1024

        /** Construct a [MeshFetcher] configured with the limits of [tier]. */
        fun forStreamingTier(
            tier: AssetStreamingTier,
            http: Http,
            scope: CoroutineScope,
            capability: () -> String?,
            diskCache: DiskByteCache? = null,
            maxRawCacheBytes: Long = DEFAULT_MAX_RAW_MESH_CACHE_BYTES,
            maxDecodedEntries: Int = DEFAULT_MAX_DECODED_MESH_ENTRIES,
            maxDecodedCacheBytes: Long = DEFAULT_MAX_DECODED_MESH_CACHE_BYTES,
        ): MeshFetcher = MeshFetcher(
            http = http,
            scope = scope,
            capability = capability,
            maxConcurrent = tier.meshMaxConcurrent,
            diskCache = diskCache,
            maxRawCacheBytes = maxRawCacheBytes,
            maxDecodedEntries = maxDecodedEntries,
            maxDecodedCacheBytes = maxDecodedCacheBytes,
            maxPriorityConcurrent = tier.meshMaxPriorityConcurrent,
            maxDecodeConcurrent = tier.meshMaxDecodeConcurrent,
            maxPriorityDecodeConcurrent = tier.meshMaxPriorityDecodeConcurrent,
            maxResponseBytes = tier.meshMaxResponseBytes,
            maxInflatedBytes = tier.meshMaxInflatedBytes,
        )

        /** Estimate JVM heap footprint of a decoded LLMesh (faces + optional rig skin arrays). */
        fun estimateDecodedMeshBytes(decoded: LlMesh.Decoded): Long {
            var sum = 96L
            for (face in decoded.faces) {
                sum += 64L
                sum += face.positions.size.toLong() * 4L
                sum += face.normals.size.toLong() * 4L
                sum += face.uvs.size.toLong() * 4L
                sum += face.indices.size.toLong() * 4L
                sum += (face.skinJoints?.size?.toLong() ?: 0L) * 4L
                sum += (face.skinWeights?.size?.toLong() ?: 0L) * 4L
            }
            val skin = decoded.skin
            if (skin != null) {
                sum += 64L
                sum += skin.bindShape.size.toLong() * 4L
                for (name in skin.jointNames) {
                    sum += 40L + name.length.toLong() * 2L
                }
                for (matrix in skin.inverseBind) {
                    sum += 16L + matrix.size.toLong() * 4L
                }
                skin.altInverseBind?.forEach { matrix ->
                    sum += 16L + matrix.size.toLong() * 4L
                }
            }
            return sum
        }
    }
}

/**
 * Downloads PBR material assets (AT_MATERIAL = 57) from the region's ViewerAsset
 * capability (`/?material_id=<uuid>`) and parses the LLSD envelope + glTF JSON
 * (design §6; spec-capture session 42: RenderMaterials is requested but never
 * consumed, so it is not the fetch route). Same shape as [MeshFetcher]; results
 * (including failures) are remembered so an asset is requested once.
 */
class MaterialFetcher(
    http: Http,
    scope: CoroutineScope,
    capability: () -> String?,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    diskCache: DiskByteCache? = null,
    maxCachedBytes: Long = DEFAULT_MAX_MATERIAL_CACHE_BYTES,
    maxPriorityConcurrent: Int = (maxConcurrent / 2).coerceAtLeast(2),
    maxResponseBytes: Int = Http.DEFAULT_MAX_RESPONSE_BYTES,
) {
    private val cache = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "material_id",
        label = "Material",
        maxConcurrent = maxConcurrent.coerceAtLeast(1),
        headers = emptyMap(),
        timeoutMs = 60_000,
        maxResponseBytes = maxResponseBytes.coerceAtLeast(1),
        diskCache = diskCache,
        cacheKeyPrefix = "mat",
        maxCachedBytes = maxCachedBytes,
        sizeOf = ::estimateMaterialBytes,
        maxPriorityConcurrent = maxPriorityConcurrent.coerceAtLeast(1),
        decode = GltfMaterial::parseAsset,
    )

    val maxConcurrent: Int
        get() = cache.maxConcurrent

    val maxPriorityConcurrent: Int
        get() = cache.maxPriorityConcurrent

    val maxResponseBytes: Int
        get() = cache.maxResponseBytes

    /** Monotonic version incremented whenever a material finishes downloading or is cleared. */
    val completionVersion: Long get() = cache.completionVersion

    /** Reactive stream of [completionVersion] for UI observers (e.g. BoM hidden classic slots). */
    val completionRevision: kotlinx.coroutines.flow.StateFlow<Long> get() = cache.completionRevision

    /** Number of material downloads currently in flight. */
    val pending: Int get() = cache.pending

    /** Snapshot of material cache hits, misses, HTTP errors, active HTTP requests, and decode latency. */
    fun telemetrySnapshot(): AssetFetcherTelemetry = cache.telemetrySnapshot()

    /** The parsed material if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: UUID): GltfMaterial? = cache.peek(id)

    /** Start (or join) the download. Call every frame for visible material faces; it is cheap once started. */
    fun request(id: UUID): Deferred<Result<GltfMaterial>>? = cache.request(id)

    fun failure(id: UUID): Throwable? = cache.failure(id)

    /** Current in-memory material cache ceiling in bytes. */
    val maxCachedBytes: Long get() = cache.maxCachedBytes

    /**
     * Update download concurrency and HTTP response byte limits live after runtime device-tier
     * reclassification without cancelling in-flight material downloads.
     */
    fun updateTierLimits(tier: AssetStreamingTier) {
        cache.updateLimits(
            maxConcurrent = tier.materialMaxConcurrent,
            maxPriorityConcurrent = tier.materialMaxPriorityConcurrent,
            maxResponseBytes = tier.materialMaxResponseBytes,
        )
    }

    /** Update the in-memory material cache ceiling and immediately evict oldest completed entries. */
    fun updateCacheLimits(maxCachedBytes: Long) = cache.updateMaxCachedBytes(maxCachedBytes)

    fun trimMemory() = cache.trimMemory()

    fun clear() = cache.clear()

    companion object {
        const val DEFAULT_MAX_CONCURRENT: Int = 4
        const val DEFAULT_MAX_PRIORITY_CONCURRENT: Int = 2
        const val DEFAULT_MAX_MATERIAL_CACHE_BYTES: Long = 4L * 1024 * 1024

        /** Construct a [MaterialFetcher] configured with the limits of [tier]. */
        fun forStreamingTier(
            tier: AssetStreamingTier,
            http: Http,
            scope: CoroutineScope,
            capability: () -> String?,
            diskCache: DiskByteCache? = null,
            maxCachedBytes: Long = DEFAULT_MAX_MATERIAL_CACHE_BYTES,
        ): MaterialFetcher = MaterialFetcher(
            http = http,
            scope = scope,
            capability = capability,
            maxConcurrent = tier.materialMaxConcurrent,
            diskCache = diskCache,
            maxCachedBytes = maxCachedBytes,
            maxPriorityConcurrent = tier.materialMaxPriorityConcurrent,
            maxResponseBytes = tier.materialMaxResponseBytes,
        )

        internal fun estimateMaterialBytes(material: GltfMaterial): Long {
            val baseOverhead = 192L
            val textureEntries = material.textures.size * 64L
            val transformEntries = material.transforms.size * 80L
            return baseOverhead + textureEntries + transformEntries
        }
    }
}

/**
 * Downloads sculpt maps (JPEG 2000 textures) and decodes them at the small size sculpt geometry
 * needs. The decoded image is kept so the same map can be turned into geometry for any sculpt type.
 */
class SculptFetcher(
    http: Http,
    scope: CoroutineScope,
    capability: () -> String?,
    private val maxDimension: Int = 64,
    diskCache: DiskByteCache? = null,
    maxCachedBytes: Long = DEFAULT_MAX_SCULPT_CACHE_BYTES,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    maxSourcePixels: Long = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
    maxPriorityConcurrent: Int = (maxConcurrent / 2).coerceAtLeast(2),
) {
    @Volatile
    private var _maxSourcePixels: Long = maxSourcePixels.coerceAtLeast(1L)

    private val cache = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "texture_id",
        label = "Sculpt map",
        maxConcurrent = maxConcurrent.coerceAtLeast(1),
        headers = mapOf("Accept" to "image/x-j2c"),
        timeoutMs = 60_000,
        maxResponseBytes = maxResponseBytes.coerceAtLeast(1),
        dispatcher = Dispatchers.Default,
        diskCache = diskCache,
        cacheKeyPrefix = "sculpt",
        maxCachedBytes = maxCachedBytes,
        sizeOf = { it.data.size.toLong() },
        maxPriorityConcurrent = maxPriorityConcurrent.coerceAtLeast(1),
    ) { body ->
        val decoded = J2kDecoder.decode(
            bytes = body,
            discardLevels = J2kHeader.discardLevelsFor(body, maxDimension),
            maxSourcePixels = this.maxSourcePixels,
        )
        TextureOps.downsampleToMaxDimension(decoded, maxDimension, TextureUsage.LINEAR_DATA)
    }

    val maxConcurrent: Int
        get() = cache.maxConcurrent

    val maxPriorityConcurrent: Int
        get() = cache.maxPriorityConcurrent

    val maxResponseBytes: Int
        get() = cache.maxResponseBytes

    val maxSourcePixels: Long
        get() = _maxSourcePixels

    /** Monotonic counter incremented each time a sculpt map finishes decoding. */
    val completionVersion: Long get() = cache.completionVersion

    fun peek(id: UUID): J2kImage? = cache.peek(id)

    fun failure(id: UUID): Throwable? = cache.failure(id)

    fun request(id: UUID): Boolean = cache.request(id) != null

    /** Snapshot of all currently decoded sculpt map images in memory, keyed by sculpt texture UUID. */
    fun loadedSculpts(): Map<UUID, J2kImage> = cache.completedEntries()

    /** Current in-memory sculpt map cache ceiling in bytes. */
    val maxCachedBytes: Long get() = cache.maxCachedBytes

    /**
     * Update download concurrency, HTTP response byte cap, and J2K source pixel ceiling live
     * after runtime device-tier reclassification without cancelling in-flight sculpt downloads.
     */
    fun updateTierLimits(tier: AssetStreamingTier) {
        cache.updateLimits(
            maxConcurrent = tier.sculptMaxConcurrent,
            maxPriorityConcurrent = tier.sculptMaxPriorityConcurrent,
            maxResponseBytes = tier.sculptMaxResponseBytes,
        )
        _maxSourcePixels = tier.sculptMaxSourcePixels.coerceAtLeast(1L)
    }

    /** Update the in-memory sculpt cache ceiling and immediately evict oldest completed entries. */
    fun updateCacheLimits(maxCachedBytes: Long) = cache.updateMaxCachedBytes(maxCachedBytes)

    fun trimMemory() = cache.trimMemory()

    fun clear() = cache.clear()

    companion object {
        const val DEFAULT_MAX_CONCURRENT: Int = 2
        const val DEFAULT_MAX_PRIORITY_CONCURRENT: Int = 2
        const val DEFAULT_MAX_RESPONSE_BYTES: Int = 32 * 1024 * 1024
        const val DEFAULT_MAX_SCULPT_CACHE_BYTES: Long = 4L * 1024 * 1024

        /** Construct a [SculptFetcher] configured with the limits of [tier]. */
        fun forStreamingTier(
            tier: AssetStreamingTier,
            http: Http,
            scope: CoroutineScope,
            capability: () -> String?,
            maxDimension: Int = 64,
            diskCache: DiskByteCache? = null,
            maxCachedBytes: Long = DEFAULT_MAX_SCULPT_CACHE_BYTES,
        ): SculptFetcher = SculptFetcher(
            http = http,
            scope = scope,
            capability = capability,
            maxDimension = maxDimension,
            diskCache = diskCache,
            maxCachedBytes = maxCachedBytes,
            maxConcurrent = tier.sculptMaxConcurrent,
            maxResponseBytes = tier.sculptMaxResponseBytes,
            maxSourcePixels = tier.sculptMaxSourcePixels,
            maxPriorityConcurrent = tier.sculptMaxPriorityConcurrent,
        )
    }
}
