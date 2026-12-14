package app.linkpoint.core.scene

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Http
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
    maxConcurrent: Int = 6,
    diskCache: DiskByteCache? = null,
    maxRawCacheBytes: Long = DEFAULT_MAX_RAW_MESH_CACHE_BYTES,
    private val maxDecodedEntries: Int = DEFAULT_MAX_DECODED_MESH_ENTRIES,
) {
    /** Raw asset bytes, downloaded once per id and bounded in RAM (persisted in [diskCache]). */
    private val downloads = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "mesh_id",
        label = "Mesh",
        maxConcurrent = maxConcurrent,
        headers = mapOf("Accept" to "application/vnd.ll.mesh"),
        timeoutMs = 60_000,
        maxResponseBytes = MAX_MESH_RESPONSE_BYTES,
        diskCache = diskCache,
        cacheKeyPrefix = "mesh",
        maxCachedBytes = maxRawCacheBytes,
        sizeOf = { it.size.toLong() },
    ) { it }

    /** Decoded meshes, one job per (id, preferred LOD); a null LOD means highest available. */
    private val decoded = ConcurrentHashMap<Pair<UUID, String?>, Deferred<Result<LlMesh.Decoded>>>()
    private val decodedLruLock = Any()
    private val decodedLru = LinkedHashMap<Pair<UUID, String?>, Unit>(64, 0.75f, true)
    private val generation = AtomicLong(0L)

    /** The decoded mesh at the requested LOD if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: UUID, preferredLod: String? = null): LlMesh.Decoded? {
        val key = id to preferredLod
        val done = decoded[key]
        if (done != null) {
            val value = done.completedValueOrNull()
            if (value != null) synchronized(decodedLruLock) { val _ = decodedLru[key] }
            return value
        }
        // No decode job yet: if the bytes already landed, decode them synchronously (one-off per LOD).
        val bytes = downloads.peek(id) ?: return null
        val result = runCatching { LlMesh.decode(bytes, preferredLod) }
        if (decoded.putIfAbsent(key, CompletableDeferred(result)) == null && result.isSuccess) {
            trackDecodedKey(key)
        }
        return result.getOrNull()
    }

    /**
     * Non-blocking render-thread peek (Aurora-Viewer streaming): returns an already-decoded LOD
     * immediately, or kicks off an asynchronous `Dispatchers.Default` decode when raw bytes have
     * already landed without ever stalling the UI/GL frame thread.
     */
    fun peekNonBlocking(id: UUID, preferredLod: String? = null): LlMesh.Decoded? {
        val key = id to preferredLod
        val done = decoded[key]
        if (done != null) {
            val value = done.completedValueOrNull()
            if (value != null) synchronized(decodedLruLock) { val _ = decodedLru[key] }
            return value
        }
        val bytes = downloads.peek(id) ?: return null
        val reqGen = generation.get()
        val job = scope.async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            runCatching {
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                val mesh = LlMesh.decode(bytes, preferredLod)
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                trackDecodedKey(key)
                mesh
            }
        }
        val prior = decoded.putIfAbsent(key, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior.completedValueOrNull()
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
        val download = downloads.request(id, highPriority = highPriority) ?: return null
        val key = id to preferredLod
        decoded[key]?.let {
            it.start()
            return it
        }
        val reqGen = generation.get()
        val job = scope.async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            download.await().mapCatching {
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                val mesh = LlMesh.decode(it, preferredLod)
                if (generation.get() != reqGen) throw CancellationException("MeshFetcher reset for grid switch")
                trackDecodedKey(key)
                mesh
            }
        }
        val prior = decoded.putIfAbsent(key, job)
        if (prior != null) {
            job.cancel()
            prior.start()
            return prior
        }
        job.start()
        return job
    }

    fun failure(id: UUID): Throwable? = decoded.entries.firstNotNullOfOrNull { if (it.key.first == id) it.value.completedFailureOrNull() else null }
        ?: downloads.failure(id)

    /** Snapshot of all currently decoded LLMesh assets in memory, keyed by mesh asset UUID. */
    fun loadedMeshes(): Map<UUID, LlMesh.Decoded> {
        val result = LinkedHashMap<UUID, LlMesh.Decoded>()
        for ((key, deferred) in decoded.entries) {
            val value = deferred.completedValueOrNull()
            if (value != null && !result.containsKey(key.first)) {
                result[key.first] = value
            }
        }
        for ((id, rawBytes) in downloads.completedEntries()) {
            if (!result.containsKey(id)) {
                runCatching { LlMesh.decode(rawBytes) }.getOrNull()?.let { dec ->
                    val key = id to null
                    if (decoded.putIfAbsent(key, CompletableDeferred(Result.success(dec))) == null) {
                        trackDecodedKey(key)
                    }
                    result[id] = dec
                }
            }
        }
        return result
    }

    /** Drop completed raw and decoded meshes from RAM under OS memory pressure. */
    fun trimMemory() {
        downloads.trimMemory()
        val snapshot = decoded.entries.toList()
        for ((key, deferred) in snapshot) {
            if (deferred.completedValueOrNull() != null) decoded.remove(key, deferred)
        }
        synchronized(decodedLruLock) { decodedLru.clear() }
    }

    private fun trackDecodedKey(key: Pair<UUID, String?>) {
        if (maxDecodedEntries <= 0) return
        val evicted = ArrayList<Pair<UUID, String?>>()
        synchronized(decodedLruLock) {
            decodedLru[key] = Unit
            if (decodedLru.size > maxDecodedEntries) {
                val it = decodedLru.entries.iterator()
                while (decodedLru.size > maxDecodedEntries && it.hasNext()) {
                    val entry = it.next()
                    if (entry.key == key) continue
                    evicted += entry.key
                    it.remove()
                }
            }
        }
        for (victim in evicted) {
            val d = decoded[victim]
            if (d != null && d.completedValueOrNull() != null) decoded.remove(victim, d)
        }
    }

    fun clear() {
        generation.incrementAndGet()
        downloads.clear()
        val snapshot = decoded.values.toList()
        decoded.clear()
        for (deferred in snapshot) {
            if (!deferred.isCompleted) deferred.cancel()
        }
        synchronized(decodedLruLock) { decodedLru.clear() }
    }

    companion object {
        const val DEFAULT_MAX_RAW_MESH_CACHE_BYTES: Long = 12L * 1024 * 1024
        const val DEFAULT_MAX_DECODED_MESH_ENTRIES: Int = 192
        const val MAX_MESH_RESPONSE_BYTES: Int = 32 * 1024 * 1024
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
    maxConcurrent: Int = 4,
    diskCache: DiskByteCache? = null,
    maxCachedBytes: Long = DEFAULT_MAX_MATERIAL_CACHE_BYTES,
) {
    private val cache = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "material_id",
        label = "Material",
        maxConcurrent = maxConcurrent,
        headers = emptyMap(),
        timeoutMs = 60_000,
        diskCache = diskCache,
        cacheKeyPrefix = "mat",
        maxCachedBytes = maxCachedBytes,
        sizeOf = ::estimateMaterialBytes,
        decode = GltfMaterial::parseAsset,
    )

    /** Monotonic version incremented whenever a material finishes downloading or is cleared. */
    val completionVersion: Long get() = cache.completionVersion

    /** Reactive stream of [completionVersion] for UI observers (e.g. BoM hidden classic slots). */
    val completionRevision: kotlinx.coroutines.flow.StateFlow<Long> get() = cache.completionRevision

    /** Number of material downloads currently in flight. */
    val pending: Int get() = cache.pending

    /** The parsed material if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: UUID): GltfMaterial? = cache.peek(id)

    /** Start (or join) the download. Call every frame for visible material faces; it is cheap once started. */
    fun request(id: UUID): Deferred<Result<GltfMaterial>>? = cache.request(id)

    fun failure(id: UUID): Throwable? = cache.failure(id)

    fun trimMemory() = cache.trimMemory()

    fun clear() = cache.clear()

    companion object {
        const val DEFAULT_MAX_MATERIAL_CACHE_BYTES: Long = 4L * 1024 * 1024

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
) {
    private val cache = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "texture_id",
        label = "Sculpt map",
        maxConcurrent = 2,
        headers = mapOf("Accept" to "image/x-j2c"),
        timeoutMs = 60_000,
        maxResponseBytes = 32 * 1024 * 1024,
        dispatcher = Dispatchers.Default,
        diskCache = diskCache,
        cacheKeyPrefix = "sculpt",
        maxCachedBytes = maxCachedBytes,
        sizeOf = { it.data.size.toLong() },
    ) { body ->
        J2kDecoder.decode(body, J2kHeader.discardLevelsFor(body, maxDimension))
    }

    fun peek(id: UUID): J2kImage? = cache.peek(id)

    fun failure(id: UUID): Throwable? = cache.failure(id)

    fun request(id: UUID): Boolean = cache.request(id) != null

    /** Snapshot of all currently decoded sculpt map images in memory, keyed by sculpt texture UUID. */
    fun loadedSculpts(): Map<UUID, J2kImage> = cache.completedEntries()

    fun trimMemory() = cache.trimMemory()

    fun clear() = cache.clear()

    companion object {
        const val DEFAULT_MAX_SCULPT_CACHE_BYTES: Long = 4L * 1024 * 1024
    }
}
