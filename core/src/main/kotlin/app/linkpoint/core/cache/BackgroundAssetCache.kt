package app.linkpoint.core.cache

import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Live telemetry emitted by [BackgroundAssetCacheEngine] for diagnostics and Settings UI.
 */
data class BackgroundCacheTelemetry(
    val running: Boolean = false,
    val pendingWrites: Int = 0,
    val completedWrites: Long = 0L,
    val bytesWrittenInBackground: Long = 0L,
    val avatarAssetsPrefetched: Long = 0L,
    val gltfAssetsCached: Long = 0L,
    val lastSweepMs: Long = 0L,
    val lastPurge: AutoPurgeSummary = AutoPurgeSummary(),
)

/**
 * Hooks allowing [BackgroundAssetCacheEngine] to proactively warm avatar meshes, glTF PBR
 * materials, textures, sculpts, and animations in the background.
 */
data class AvatarPrefetchHooks(
    val requestMesh: (UUID) -> Unit = {},
    val requestMaterial: (UUID) -> Unit = {},
    val peekMaterial: (UUID) -> GltfMaterial? = { null },
    val requestTexture: (UUID) -> Unit = {},
    val requestSculpt: (UUID) -> Unit = {},
    val requestAnim: (UUID) -> Unit = {},
)

/**
 * Background caching, disk-space auto-purging, and avatar-asset warming engine for glTF PBR
 * assets, rigged meshes, animations, textures, and general assets.
 *
 * Responsibilities:
 *  1. **Async Write-Behind:** Offloads disk writes for all [AssetCacheManager] buckets onto a
 *     dedicated IO coroutine queue while keeping in-flight payloads readable in memory so asset
 *     decoding and avatar rendering never stall on filesystem I/O.
 *  2. **Automatic Disk-Space & High-Water Purging:** Monitors cumulative writes and runs periodic
 *     sweeps invoking [AssetCacheManager.autoPurgeIfNeeded], automatically reclaiming older assets
 *     in avatar-preserving bucket order when free disk space or cache utilization crosses thresholds.
 *  3. **Background Avatar Prefetching:** Watches [SceneStore] updates and proactively warms own
 *     avatar and nearby avatars' baked textures, BoM skin slots, rigged meshes, glTF materials
 *     (plus their PBR channel textures), and `.anim` clips before the render loop blocks on them.
 *  4. **glTF Conversion Disk Cache:** Persists converted `.glb` / `.gltf` assets in
 *     [AssetCacheManager.gltfAssets] keyed by content hash so repeat previews/uploads are instant.
 */
class BackgroundAssetCacheEngine(
    private val cacheManager: AssetCacheManager,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sweepIntervalMs: Long = DEFAULT_SWEEP_INTERVAL_MS,
    private val writePurgeThresholdBytes: Long = DEFAULT_WRITE_PURGE_THRESHOLD_BYTES,
    maxPendingWriteBytes: Long = MAX_PENDING_WRITE_BYTES,
    private val onOverviewChanged: ((CacheOverview) -> Unit)? = null,
    private val sweepMutex: Mutex? = null,
) {
    /** Maximum cumulative in-flight write-behind payload bytes retained in JVM memory. */
    @Volatile
    var maxPendingWriteBytes: Long = maxPendingWriteBytes.coerceAtLeast(0L)
        private set

    /** Update the in-flight write-behind pending payload byte cap in place. */
    fun updateCacheLimits(maxPendingWriteBytes: Long) {
        this.maxPendingWriteBytes = maxPendingWriteBytes.coerceAtLeast(0L)
    }
    private data class PendingKey(val generation: Long, val bucket: CacheBucket, val key: String)

    private data class WriteRequest(
        val generation: Long,
        val dirGeneration: Long,
        val bucket: CacheBucket,
        val cache: DiskByteCache,
        val key: String,
        val data: ByteArray,
        val timestampMs: Long,
    )

    private val cacheGeneration = AtomicLong(0L)
    private val pendingWrites = ConcurrentHashMap<PendingKey, ByteArray>()
    private val pendingWriteBytes = AtomicLong(0L)
    private val writeQueue = Channel<WriteRequest>(
        capacity = MAX_PENDING_WRITE_QUEUE,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    private val sweepSignals = Channel<Boolean>(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val bytesSinceLastSweep = AtomicLong(0L)
    private val completedWrites = AtomicLong(0L)
    private val bytesWrittenTotal = AtomicLong(0L)
    private val avatarPrefetchedTotal = AtomicLong(0L)
    private val gltfCachedTotal = AtomicLong(0L)

    private val _telemetry = MutableStateFlow(BackgroundCacheTelemetry())
    val telemetry: StateFlow<BackgroundCacheTelemetry> = _telemetry.asStateFlow()

    private var writerJob: Job? = null
    private var monitorJob: Job? = null
    private var prefetchJob: Job? = null

    @Volatile private var indexedSignal: CompletableDeferred<Unit> = CompletableDeferred()

    @Volatile internal var beforeDiskWrite: ((CacheBucket, String) -> Unit)? = null

    /**
     * Attach non-blocking write-behind hooks to every managed [DiskByteCache] and start the
     * background writer and periodic disk-space auto-purge monitor.
     */
    fun start() {
        if (writerJob?.isActive == true) return
        attachCacheHooks()

        writerJob = scope.launch(ioDispatcher) {
            for (req in writeQueue) {
                val pk = PendingKey(req.generation, req.bucket, req.key)
                try {
                    // Drop stale writes queued before a grid switch or full cache clear so they never land in the new grid.
                    if (req.generation != cacheGeneration.get()) continue
                    beforeDiskWrite?.invoke(req.bucket, req.key)
                    val committed = req.cache.putImmediate(
                        key = req.key,
                        data = req.data,
                        timestampMs = req.timestampMs,
                        expectedDirGeneration = req.dirGeneration,
                    )
                    if (committed) {
                        completedWrites.incrementAndGet()
                        bytesWrittenTotal.addAndGet(req.data.size.toLong())
                        if (req.bucket == CacheBucket.GLTF_ASSETS) {
                            gltfCachedTotal.incrementAndGet()
                        }
                    }
                } finally {
                    if (pendingWrites.remove(pk, req.data)) {
                        pendingWriteBytes.addAndGet(-req.data.size.toLong())
                    }
                    publishTelemetry()
                }
            }
        }

        val signal = CompletableDeferred<Unit>()
        indexedSignal = signal
        monitorJob = scope.launch(ioDispatcher) {
            try {
                // Index any lazily-initialized buckets on IO before running the first sweep.
                cacheManager.ensureIndexed()
            } finally {
                signal.complete(Unit)
            }
            // Initial startup sweep clears stale assets or low-disk overflow from previous sessions
            // and emits an updated CacheOverview once indexed usage is known.
            runSweepWithOptionalLock(force = false)
            while (isActive) {
                var force = false
                val signaled = kotlinx.coroutines.withTimeoutOrNull(sweepIntervalMs) {
                    sweepSignals.receive()
                }
                if (signaled != null) {
                    force = signaled
                }
                runSweepWithOptionalLock(force = force)
            }
        }

        _telemetry.update { it.copy(running = true) }
    }

    /**
     * Start a low-priority background loop watching [sceneProvider] for avatar/attachment arrivals
     * and warming own avatar + nearby avatars' meshes, glTF materials, textures, and animations.
     *
     * When [enabled] emits `false`, the coroutine suspends on `enabled.first { it }` without
     * waking every [pollIntervalMs]. When [enabled] returns to `true`, it immediately checks
     * `scene.structuralVersion` and runs a single catch-up pass if the scene changed while paused.
     */
    fun startAvatarPrefetcher(
        sceneProvider: () -> SceneStore?,
        selfIdProvider: () -> UUID?,
        hooks: AvatarPrefetchHooks,
        pollIntervalMs: Long = DEFAULT_PREFETCH_POLL_MS,
        enabled: StateFlow<Boolean> = ALWAYS_ENABLED,
        maxAvatars: Int = DEFAULT_PREFETCH_MAX_AVATARS,
    ) {
        val safeMaxAvatars = maxAvatars.coerceAtLeast(0)
        prefetchJob?.cancel()
        prefetchJob = scope.launch(ioDispatcher) {
            var lastVersion = -1L
            while (isActive) {
                if (!enabled.value) {
                    val _ = enabled.first { it }
                }
                if (!isActive) break
                if (!cacheManager.isDiskPressureActive()) {
                    val scene = sceneProvider()
                    if (scene != null) {
                        val v = scene.structuralVersion
                        if (v != lastVersion) {
                            lastVersion = v
                            val _ = prefetchAvatarAssets(
                                scene = scene,
                                selfId = selfIdProvider(),
                                hooks = hooks,
                                maxAvatars = safeMaxAvatars,
                            )
                        }
                    }
                }
                if (enabled.value) {
                    val _ = withTimeoutOrNull(pollIntervalMs) {
                        enabled.first { !it }
                    }
                }
            }
        }
    }

    /**
     * Proactively request assets for own avatar first and nearby avatars next so meshes, glTF
     * materials, PBR channel textures, baked skins, and `.anim` tracks warm in the background.
     *
     * Returns the number of distinct asset requests issued during this pass.
     */
    fun prefetchAvatarAssets(
        scene: SceneStore,
        selfId: UUID?,
        hooks: AvatarPrefetchHooks,
        maxAvatars: Int = DEFAULT_PREFETCH_MAX_AVATARS,
    ): Int {
        if (cacheManager.isDiskPressureActive() || maxAvatars <= 0) return 0
        val avatars = scene.avatars()
        if (avatars.isEmpty()) return 0

        val selfObj = if (selfId != null) avatars.firstOrNull { it.fullId == selfId } else null
        val anchorPos = selfObj?.let { scene.worldTransform(it)?.first } ?: Vec3.ZERO

        // Own avatar always goes first; nearby avatars sorted closest-first.
        val prioritized = avatars.sortedWith(
            compareBy<SimObject> { if (selfId != null && it.fullId == selfId) 0 else 1 }
                .thenBy { av ->
                    val p = scene.worldTransform(av)?.first ?: Vec3.ZERO
                    val dx = p.x - anchorPos.x
                    val dy = p.y - anchorPos.y
                    val dz = p.z - anchorPos.z
                    dx * dx + dy * dy + dz * dz
                },
        ).take(maxAvatars)

        val seenMeshes = HashSet<UUID>()
        val seenMaterials = HashSet<UUID>()
        val seenTextures = HashSet<UUID>()
        val seenSculpts = HashSet<UUID>()
        val seenAnims = HashSet<UUID>()

        fun warmTexture(id: UUID?) {
            if (id == null || id == FaceAppearance.NULL_ID || id == FaceAppearance.BLANK_ID) return
            if (
                AvatarTextureSlots.isInvisibleTexture(id) ||
                id == AvatarTextureSlots.IMG_DEFAULT_AVATAR ||
                AvatarTextureSlots.isBomSentinel(id)
            ) {
                return
            }
            if (seenTextures.add(id)) hooks.requestTexture(id)
        }

        for (avatar in prioritized) {
            val appearance = scene.avatarAppearance(avatar.fullId)

            // 1. Classic & BoM baked texture slots for this avatar.
            for (slot in BAKED_SLOTS_TO_PREFETCH) {
                val baked = AvatarAppearanceResolver.bakedTextureFor(slot, appearance, avatar.textures)
                warmTexture(baked)
            }

            // 2. Active `.anim` tracks driving this avatar's posture.
            if (appearance != null) {
                for (animId in appearance.animations) {
                    if (animId != FaceAppearance.NULL_ID && seenAnims.add(animId)) {
                        hooks.requestAnim(animId)
                    }
                }
            }

            // 3. Body attachments: rigged meshes, sculpts, glTF PBR materials, and face/PBR textures.
            val attachments = scene.bodyAttachmentsOf(avatar.localId)
            for (att in attachments) {
                val sculpt = att.sculpt
                if (sculpt != null && sculpt.assetId != FaceAppearance.NULL_ID) {
                    if (sculpt.kind == SculptKind.MESH) {
                        if (seenMeshes.add(sculpt.assetId)) hooks.requestMesh(sculpt.assetId)
                    } else {
                        if (seenSculpts.add(sculpt.assetId)) hooks.requestSculpt(sculpt.assetId)
                    }
                }

                // Warm glTF 2.0 PBR materials + any already-parsed channel textures.
                for (matId in att.materialIds) {
                    if (matId == FaceAppearance.NULL_ID) continue
                    if (seenMaterials.add(matId)) {
                        hooks.requestMaterial(matId)
                    }
                    hooks.peekMaterial(matId)?.let { mat ->
                        for (texId in mat.textures.values) {
                            val resolved = AvatarAppearanceResolver.resolveTexture(texId, appearance, avatar.textures)
                            if (!resolved.isInvisible) {
                                warmTexture(resolved.textureId)
                            }
                        }
                    }
                }

                // Warm glTF 2.0 0x4175 per-face material override textures.
                val overrides = scene.overridesFor(att.localId)
                if (overrides != null) {
                    for (override in overrides.values) {
                        override.textures.forEachIndexed { idx, rawId ->
                            if (rawId == null || TextureSlot.entries.getOrNull(idx) == null) return@forEachIndexed
                            val resolved = AvatarAppearanceResolver.resolveTexture(rawId, appearance, avatar.textures)
                            if (!resolved.isInvisible) {
                                warmTexture(resolved.textureId)
                            }
                        }
                    }
                }

                // Warm attachment face textures (resolving BoM UUIDs to the avatar's baked textures).
                val te = att.textures
                if (te != null) {
                    val rawIds = HashSet<UUID>()
                    if (te.default.hasTexture) rawIds += te.default.textureId
                    for (faceIdx in te.explicitFaces) {
                        val f = te.face(faceIdx)
                        if (f.hasTexture) rawIds += f.textureId
                    }
                    for (rawId in rawIds) {
                        val resolved = AvatarAppearanceResolver.resolveTexture(rawId, appearance, avatar.textures)
                        if (!resolved.isInvisible) {
                            warmTexture(resolved.textureId)
                        }
                    }
                }
            }
        }

        val totalRequested = seenMeshes.size + seenMaterials.size + seenTextures.size + seenSculpts.size + seenAnims.size
        if (totalRequested > 0) {
            avatarPrefetchedTotal.addAndGet(totalRequested.toLong())
            publishTelemetry()
        }
        return totalRequested
    }

    /**
     * Store a converted or downloaded glTF/GLB binary asset in [AssetCacheManager.gltfAssets]
     * using non-blocking background persistence.
     */
    fun cacheGltfAsset(assetKey: String, payloadBytes: ByteArray) {
        if (payloadBytes.isEmpty()) return
        cacheManager.gltfAssets.put("gltf_asset_$assetKey", payloadBytes)
    }

    /** Retrieve a previously cached glTF/GLB binary asset from memory write-behind or disk. */
    fun getCachedGltfAsset(assetKey: String): ByteArray? = cacheManager.gltfAssets.get("gltf_asset_$assetKey")

    /** Trigger an immediate background disk-space / high-water purge sweep. */
    suspend fun runMaintenanceNow(forceSweep: Boolean = true): AutoPurgeSummary = withContext(ioDispatcher) {
        runSweepWithOptionalLock(force = forceSweep)
    }

    /**
     * Trigger an immediate background disk-space / high-water purge sweep when the caller already
     * holds [sweepMutex]. Because Kotlin [Mutex] is not reentrant, callers holding [sweepMutex]
     * must invoke this helper instead of [runMaintenanceNow].
     */
    suspend fun runMaintenanceNowLocked(forceSweep: Boolean = true): AutoPurgeSummary = withContext(ioDispatcher) {
        runSweepInternal(force = forceSweep)
    }

    /** Schedule a non-blocking background purge sweep on the monitor loop. */
    fun requestSweep(force: Boolean = false) {
        val _ = sweepSignals.trySend(force)
    }

    /** Suspend until initial background directory indexing has finished. */
    suspend fun awaitIndexed() {
        indexedSignal.await()
    }

    /** Wait until all currently queued background writes have finished flushing to disk. */
    suspend fun flushPendingWrites() = withContext(ioDispatcher) {
        while (pendingWrites.isNotEmpty()) {
            delay(5L)
        }
    }

    /**
     * Invalidate and discard any queued background writes before switching grid cache directories
     * or clearing caches, ensuring writes from the previous grid can never flush into the new grid
     * or be returned by [DiskByteCache.pendingReader].
     */
    fun resetPendingWrites() {
        cacheGeneration.incrementAndGet()
        pendingWrites.clear()
        pendingWriteBytes.set(0L)
        publishTelemetry()
    }

    /**
     * Release queued write-behind heap copies under Android memory pressure.
     *
     * On [aggressive] trims, invalidates pending write-behind entries and drains buffered
     * [WriteRequest] payloads from [writeQueue] so their `ByteArray` copies can be garbage-collected
     * immediately without waiting for the writer coroutine to dequeue them.
     */
    fun trimMemory(aggressive: Boolean) {
        if (!aggressive) return
        resetPendingWrites()
        while (true) {
            val req = writeQueue.tryReceive().getOrNull() ?: break
            val pk = PendingKey(req.generation, req.bucket, req.key)
            if (pendingWrites.remove(pk, req.data)) {
                pendingWriteBytes.addAndGet(-req.data.size.toLong())
            }
        }
        publishTelemetry()
    }

    /** Detach hooks and cancel background coroutines cleanly. */
    fun stop() {
        detachCacheHooks()
        prefetchJob?.cancel()
        prefetchJob = null
        monitorJob?.cancel()
        monitorJob = null
        writerJob?.cancel()
        writerJob = null
        cacheGeneration.incrementAndGet()
        pendingWrites.clear()
        pendingWriteBytes.set(0L)
        _telemetry.update { it.copy(running = false, pendingWrites = 0) }
    }

    private fun attachCacheHooks() {
        for ((bucket, cache) in cacheManager.allDiskCaches()) {
            cache.pendingReader = { key -> pendingWrites[PendingKey(cacheGeneration.get(), bucket, key)] }
            cache.backgroundWriter = { key, data, ts, expectedDirGen ->
                enqueueWrite(bucket, cache, key, data, ts, expectedDirGen)
            }
            cache.onBytesWritten = ::recordPersistedBytes
        }
    }

    private fun detachCacheHooks() {
        for ((_, cache) in cacheManager.allDiskCaches()) {
            cache.pendingReader = null
            cache.backgroundWriter = null
            cache.onBytesWritten = null
        }
    }

    /**
     * Record bytes written by external caches (e.g. Media3 SimpleCache or OkHttp HTTP cache) so
     * cumulative external writes trigger background purge sweeps at [writePurgeThresholdBytes].
     */
    fun recordExternalBytesWritten(bytesWritten: Long) {
        recordPersistedBytes(bytesWritten)
    }

    private fun recordPersistedBytes(bytesWritten: Long) {
        if (bytesWritten <= 0L) return
        if (bytesSinceLastSweep.addAndGet(bytesWritten) >= writePurgeThresholdBytes) {
            bytesSinceLastSweep.set(0L)
            val _ = sweepSignals.trySend(false)
        }
    }

    private fun enqueueWrite(
        bucket: CacheBucket,
        cache: DiskByteCache,
        key: String,
        data: ByteArray,
        timestampMs: Long,
        expectedDirGeneration: Long? = null,
    ): Boolean {
        if (cacheManager.isDiskPressureActive()) return true
        val currentDirGen = cache.dirGeneration()
        if (expectedDirGeneration != null && expectedDirGeneration != currentDirGen) return true
        if (writerJob?.isActive != true) return false
        val limit = cache.maxBytes()
        val payloadSize = data.size.toLong()
        if (limit <= 0L || payloadSize > limit) return false
        if (pendingWriteBytes.get() + payloadSize > maxPendingWriteBytes) return false
        val copy = data.copyOf()
        val generation = cacheGeneration.get()
        val dirGeneration = expectedDirGeneration ?: currentDirGen
        val pk = PendingKey(generation, bucket, key)
        val previous = pendingWrites.put(pk, copy)
        if (previous != null) pendingWriteBytes.addAndGet(-previous.size.toLong())
        pendingWriteBytes.addAndGet(payloadSize)
        val sent = writeQueue.trySend(WriteRequest(generation, dirGeneration, bucket, cache, key, copy, timestampMs))
        if (sent.isSuccess) {
            publishTelemetry()
            return true
        }
        // Queue is temporarily saturated: remove pending marker so caller falls back to synchronous write.
        if (pendingWrites.remove(pk, copy)) {
            pendingWriteBytes.addAndGet(-payloadSize)
        }
        return false
    }

    private suspend fun runSweepWithOptionalLock(force: Boolean): AutoPurgeSummary {
        val mutex = sweepMutex
        return if (mutex != null) {
            mutex.withLock { runSweepInternal(force = force) }
        } else {
            runSweepInternal(force = force)
        }
    }

    private fun runSweepInternal(force: Boolean): AutoPurgeSummary {
        val now = System.currentTimeMillis()
        val summary = cacheManager.autoPurgeIfNeeded(nowMs = now, forceSweep = force)
        _telemetry.update {
            it.copy(
                pendingWrites = pendingWrites.size,
                completedWrites = completedWrites.get(),
                bytesWrittenInBackground = bytesWrittenTotal.get(),
                avatarAssetsPrefetched = avatarPrefetchedTotal.get(),
                gltfAssetsCached = gltfCachedTotal.get(),
                lastSweepMs = now,
                lastPurge = if (summary.filesRemoved > 0 || summary.diskPressureActive != it.lastPurge.diskPressureActive) {
                    summary
                } else {
                    it.lastPurge
                },
            )
        }
        onOverviewChanged?.invoke(cacheManager.overview())
        return summary
    }

    private fun publishTelemetry() {
        _telemetry.update {
            it.copy(
                pendingWrites = pendingWrites.size,
                completedWrites = completedWrites.get(),
                bytesWrittenInBackground = bytesWrittenTotal.get(),
                avatarAssetsPrefetched = avatarPrefetchedTotal.get(),
                gltfAssetsCached = gltfCachedTotal.get(),
            )
        }
    }

    companion object {
        const val DEFAULT_SWEEP_INTERVAL_MS: Long = 45_000L
        const val DEFAULT_PREFETCH_POLL_MS: Long = 1_500L
        const val DEFAULT_WRITE_PURGE_THRESHOLD_BYTES: Long = 8L * 1024L * 1024L // check disk after every 8 MiB written
        const val MAX_PENDING_WRITE_QUEUE: Int = 128
        const val MAX_PENDING_WRITE_BYTES: Long = 12L * 1024L * 1024L
        const val DEFAULT_PREFETCH_MAX_AVATARS: Int = 24
        const val CONSTRAINED_PREFETCH_MAX_AVATARS: Int = 8
        private val ALWAYS_ENABLED: StateFlow<Boolean> = MutableStateFlow(true)

        private val BAKED_SLOTS_TO_PREFETCH = intArrayOf(
            AvatarTextureSlots.HEAD_BAKED,
            AvatarTextureSlots.UPPER_BAKED,
            AvatarTextureSlots.LOWER_BAKED,
            AvatarTextureSlots.EYES_BAKED,
            AvatarTextureSlots.HAIR_BAKED,
            AvatarTextureSlots.SKIRT_BAKED,
            AvatarTextureSlots.LEFTARM_BAKED,
            AvatarTextureSlots.LEFTLEG_BAKED,
            AvatarTextureSlots.AUX1_BAKED,
            AvatarTextureSlots.AUX2_BAKED,
            AvatarTextureSlots.AUX3_BAKED,
        )

        /** Compute a deterministic SHA-256 hex cache key for local glTF / Collada inputs and options. */
        fun contentHashKey(payload: ByteArray, salt: String = ""): String {
            val md = MessageDigest.getInstance("SHA-256")
            if (salt.isNotEmpty()) {
                md.update(salt.toByteArray(Charsets.UTF_8))
                md.update(0)
            }
            val digest = md.digest(payload)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val i = b.toInt() and 0xFF
                if (i < 16) sb.append('0')
                sb.append(i.toString(16))
            }
            return sb.toString()
        }
    }
}
