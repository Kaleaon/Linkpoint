package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.FoliageMeshGenerator
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.HeightmapSnapshot
import app.linkpoint.viewer.world.Geometry
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Immutable build specification captured on the render thread so [BackgroundGeometryWorker] never
 * reads mutable [app.linkpoint.core.scene.SimObject], [app.linkpoint.core.scene.SceneStore], or
 * [app.linkpoint.core.terrain.Heightmap] state off-thread.
 */
sealed interface GeometryBuildSpec {
    data class Prim(
        val params: PrimParams,
        val mirrorMask: Int,
        val detail: Int,
        val scale: Vec3,
        val textures: TextureEntry?,
    ) : GeometryBuildSpec

    data class Sculpt(
        val image: J2kImage,
        val sculptType: Int,
        val mirrorMask: Int,
        val gridSize: Int,
    ) : GeometryBuildSpec

    data class FoliageTree(
        val speciesId: Int?,
        val detailTier: Int,
        val mirrorMask: Int,
    ) : GeometryBuildSpec

    data class FoliageGrass(
        val speciesId: Int?,
        val detailTier: Int,
        val mirrorMask: Int,
        val position: Vec3,
        val rotation: Quat,
        val scale: Vec3,
        val heightmapSnapshot: HeightmapSnapshot?,
    ) : GeometryBuildSpec

    data class Mesh(
        val rawFaces: List<MeshFace>,
        val mirrorMask: Int,
    ) : GeometryBuildSpec

    /** Pack already-built CPU [MeshFace]s into Filament direct buffers off the UI thread. */
    data class PackOnly(
        val faces: List<MeshFace>,
    ) : GeometryBuildSpec
}

/**
 * Completed off-thread geometry build carrying pre-packed Filament direct buffers and optional
 * CPU [MeshFace]s (retained when flexible prims require `baseFlexMesh` or backend-swap pinning is active).
 */
class ReadyPackedGeometry(
    val key: SharedGeometryKey,
    val packedFaces: List<PackedFilamentMeshFace>,
    val cpuFaces: List<MeshFace>? = null,
    val distanceSq: Float = 0f,
    val epoch: Long = 0L,
    val estimatedBytes: Long = estimateBytes(packedFaces, cpuFaces),
) {
    companion object {
        fun estimateBytes(
            packedFaces: List<PackedFilamentMeshFace>,
            cpuFaces: List<MeshFace>?,
        ): Long {
            var total = 64L
            for (face in packedFaces) {
                total += face.byteSize
            }
            if (cpuFaces != null) {
                total += SharedRenderResourcePool.estimateGeometryBytes(cpuFaces)
            }
            return total
        }
    }
}

/**
 * Dedicated background geometry tessellation and pure-Kotlin vertex-packing worker with a bounded
 * priority queue keyed by [SharedGeometryKey] and a bounded [ReadyPackedGeometry] output queue.
 *
 * Runs on its own daemon thread so heavy prim/sculpt/foliage builds never stall
 * [BackgroundFramePrepWorker] octree culling or the Android UI render loop.
 */
class BackgroundGeometryWorker(
    threadName: String = "linkpoint-geom-worker",
    private val maxQueuedRequests: Int = DEFAULT_MAX_QUEUED_REQUESTS,
    private val maxReadyEntries: Int = DEFAULT_MAX_READY_ENTRIES,
    maxReadyBytes: Long = DEFAULT_MAX_READY_BYTES,
    private val maxScratchFloats: Int = DEFAULT_MAX_SCRATCH_FLOATS,
    private val tidProvider: () -> Int = { 0 },
    private val onWorkerThreadStarted: ((Int) -> Unit)? = null,
    executorOverride: ExecutorService? = null,
    private val facePacker: (MeshFace, FloatArray?, FloatArray?) -> PackedFilamentMeshFace =
        { face, tScratch, bScratch ->
            Geometry.packStaticFace(
                f = face,
                tangentScratch = tScratch,
                bitangentScratch = bScratch,
            )
        },
) {
    data class DrainResult(
        val uploadedCount: Int,
        val uploadedBytes: Long,
        val elapsedNanos: Long,
        val hasMoreReady: Boolean,
    )

    data class WorkerStats(
        val queuedCount: Int,
        val inFlight: Boolean,
        val readyCount: Int,
        val readyBytes: Long,
        val maxReadyBytes: Long,
        val completedCount: Long,
        val evictedQueuedCount: Long,
        val evictedReadyCount: Long,
        val cancelledStaleCount: Long,
    )

    private class QueuedRequest(
        val key: SharedGeometryKey,
        val spec: GeometryBuildSpec,
        var distanceSq: Float,
        val sequence: Long,
        var includeCpuFaces: Boolean,
        val requesterLocalIds: MutableSet<Long>,
    )

    private val ownsExecutor = executorOverride == null
    private val executor: ExecutorService = executorOverride
        ?: Executors.newSingleThreadExecutor { r ->
            Thread(
                {
                    onWorkerThreadStarted?.let { callback ->
                        val _ = runCatching {
                            val tid = tidProvider()
                            if (tid > 0) {
                                callback(tid)
                            }
                        }
                    }
                    r.run()
                },
                threadName,
            ).apply { isDaemon = true }
        }

    private val lock = Any()
    private val queuedByKey = LinkedHashMap<SharedGeometryKey, QueuedRequest>()
    private val readyByKey = LinkedHashMap<SharedGeometryKey, ReadyPackedGeometry>()
    private var inFlightKey: SharedGeometryKey? = null
    private var inFlightIncludeCpuFaces: Boolean = false
    private var workerScheduled: Boolean = false
    private var nextSequence: Long = 0L
    private var epoch: Long = 0L
    private var closed: Boolean = false
    private var readyBytes: Long = 0L
    private var maxReadyBytesLimit: Long = maxReadyBytes.coerceAtLeast(MIN_READY_BYTES)
    private var pendingScratchRelease: Boolean = false

    private var completedCount: Long = 0L
    private var evictedQueuedCount: Long = 0L
    private var evictedReadyCount: Long = 0L
    private var cancelledStaleCount: Long = 0L

    // Worker-thread-only reusable tangent/bitangent scratch buffers bounded by [maxScratchFloats].
    private var workerTangentScratch: FloatArray? = null
    private var workerBitangentScratch: FloatArray? = null

    /**
     * Enqueue a deduplicated async geometry build for [key].
     *
     * Returns `true` if a new request was added to the queue, or `false` if deduplicated,
     * dropped due to lower priority than a full queue, or already shut down.
     */
    fun enqueue(
        key: SharedGeometryKey,
        spec: GeometryBuildSpec,
        distanceSq: Float,
        localId: Long = 0L,
        includeCpuFaces: Boolean = false,
    ): Boolean {
        val safeDistSq = sanitizeDistanceSq(distanceSq)
        synchronized(lock) {
            if (closed || maxQueuedRequests <= 0) return false

            val existingReady = readyByKey[key]
            if (existingReady != null) {
                if (!includeCpuFaces || existingReady.cpuFaces != null) {
                    if (safeDistSq < existingReady.distanceSq) {
                        readyByKey[key] = ReadyPackedGeometry(
                            key = existingReady.key,
                            packedFaces = existingReady.packedFaces,
                            cpuFaces = existingReady.cpuFaces,
                            distanceSq = safeDistSq,
                            epoch = existingReady.epoch,
                            estimatedBytes = existingReady.estimatedBytes,
                        )
                    }
                    return false
                }
                // Upgrade existing static-only ready entry to include CPU faces for flexible prims.
                readyByKey.remove(key)
                readyBytes = (readyBytes - existingReady.estimatedBytes).coerceAtLeast(0L)
            }

            if (inFlightKey == key) {
                if (includeCpuFaces && !inFlightIncludeCpuFaces) {
                    inFlightIncludeCpuFaces = true
                }
                return false
            }

            val existingQueued = queuedByKey[key]
            if (existingQueued != null) {
                if (safeDistSq < existingQueued.distanceSq) {
                    existingQueued.distanceSq = safeDistSq
                }
                if (includeCpuFaces) {
                    existingQueued.includeCpuFaces = true
                }
                if (localId != 0L) {
                    val _ = existingQueued.requesterLocalIds.add(localId)
                }
                return false
            }

            if (queuedByKey.size >= maxQueuedRequests) {
                val farthest = findFarthestQueuedLocked()
                if (farthest == null || safeDistSq >= farthest.distanceSq) {
                    evictedQueuedCount++
                    return false
                }
                queuedByKey.remove(farthest.key)
                evictedQueuedCount++
            }

            val requesters = if (localId != 0L) HashSet<Long>(4).apply { add(localId) } else HashSet(0)
            queuedByKey[key] = QueuedRequest(
                key = key,
                spec = spec,
                distanceSq = safeDistSq,
                sequence = nextSequence++,
                includeCpuFaces = includeCpuFaces,
                requesterLocalIds = requesters,
            )
            scheduleWorkerLocked()
            return true
        }
    }

    /** True when at least one [ReadyPackedGeometry] entry is waiting for render-thread upload. */
    fun hasReady(): Boolean = synchronized(lock) { readyByKey.isNotEmpty() }

    /** True when any request is queued, currently building, or ready to drain. */
    fun hasPendingWork(): Boolean = synchronized(lock) {
        queuedByKey.isNotEmpty() || inFlightKey != null || readyByKey.isNotEmpty()
    }

    /** Pop the closest [ReadyPackedGeometry] entry (lowest `distanceSq`), or `null` if empty. */
    fun pollReady(): ReadyPackedGeometry? = synchronized(lock) {
        if (readyByKey.isEmpty()) return null
        var best: ReadyPackedGeometry? = null
        for (entry in readyByKey.values) {
            if (best == null || entry.distanceSq < best.distanceSq) {
                best = entry
            }
        }
        val chosen = best ?: return null
        readyByKey.remove(chosen.key)
        readyBytes = (readyBytes - chosen.estimatedBytes).coerceAtLeast(0L)
        chosen
    }

    /**
     * Drain [ReadyPackedGeometry] entries in closest-first order on the render thread without
     * exceeding [uploadTimeBudgetNs] or [maxEntries].
     */
    fun drainReadyWithinBudget(
        uploadTimeBudgetNs: Long,
        maxEntries: Int,
        nanoTimeProvider: () -> Long = System::nanoTime,
        onUpload: (ReadyPackedGeometry) -> Unit,
    ): DrainResult {
        val safeBudgetNs = uploadTimeBudgetNs.coerceAtLeast(0L)
        val safeMaxEntries = maxEntries.coerceAtLeast(0)
        val startNs = nanoTimeProvider()
        var uploadedCount = 0
        var uploadedBytes = 0L
        while (uploadedCount < safeMaxEntries) {
            if (uploadedCount > 0 && (nanoTimeProvider() - startNs) >= safeBudgetNs) {
                break
            }
            val ready = pollReady() ?: break
            onUpload(ready)
            uploadedCount++
            uploadedBytes += ready.estimatedBytes
            if ((nanoTimeProvider() - startNs) >= safeBudgetNs) {
                break
            }
        }
        val elapsedNs = (nanoTimeProvider() - startNs).coerceAtLeast(0L)
        return DrainResult(
            uploadedCount = uploadedCount,
            uploadedBytes = uploadedBytes,
            elapsedNanos = elapsedNs,
            hasMoreReady = hasReady(),
        )
    }

    /**
     * Cancel queued requests whose requesting objects have all been removed from the scene.
     * Shared keys requested by at least one live object (or anonymous requests with no `localId`)
     * remain queued.
     */
    fun cancelStaleForRemovedObjects(isObjectAlive: (Long) -> Boolean): Int = synchronized(lock) {
        if (queuedByKey.isEmpty()) return 0
        var cancelled = 0
        val it = queuedByKey.entries.iterator()
        while (it.hasNext()) {
            val req = it.next().value
            if (req.requesterLocalIds.isEmpty()) continue
            val idIt = req.requesterLocalIds.iterator()
            while (idIt.hasNext()) {
                if (!isObjectAlive(idIt.next())) {
                    idIt.remove()
                }
            }
            if (req.requesterLocalIds.isEmpty()) {
                it.remove()
                cancelled++
                cancelledStaleCount++
            }
        }
        cancelled
    }

    /** Update the maximum retained direct-buffer bytes for ready geometry and evict excess entries. */
    fun updateMaxReadyBytes(maxBytes: Long) {
        synchronized(lock) {
            maxReadyBytesLimit = maxBytes.coerceAtLeast(MIN_READY_BYTES)
            evictReadyToBudgetLocked(maxReadyEntries, maxReadyBytesLimit)
        }
    }

    /** Release ready buffers and scratch memory under OS memory pressure. */
    fun trimMemory(aggressive: Boolean) {
        synchronized(lock) {
            pendingScratchRelease = true
            if (aggressive) {
                readyByKey.clear()
                readyBytes = 0L
            } else {
                evictReadyToBudgetLocked(
                    maxEntries = (maxReadyEntries / 2).coerceAtLeast(1),
                    maxBytes = (maxReadyBytesLimit / 2L).coerceAtLeast(MIN_READY_BYTES),
                )
            }
        }
    }

    /**
     * Invalidate queued and ready geometry (e.g., on region change or geometry cache flush).
     * Any in-flight worker job whose generation epoch no longer matches drops its result.
     */
    fun invalidate() {
        synchronized(lock) {
            epoch++
            queuedByKey.clear()
            readyByKey.clear()
            readyBytes = 0L
            pendingScratchRelease = true
        }
    }

    /** Permanently stop the worker, drop all queued/ready buffers, and cancel pending tasks. */
    fun shutdown() {
        synchronized(lock) {
            closed = true
            epoch++
            queuedByKey.clear()
            readyByKey.clear()
            readyBytes = 0L
            inFlightKey = null
            inFlightIncludeCpuFaces = false
            pendingScratchRelease = true
        }
        if (ownsExecutor) {
            val _ = executor.shutdownNow()
        }
    }

    fun stats(): WorkerStats = synchronized(lock) {
        WorkerStats(
            queuedCount = queuedByKey.size,
            inFlight = inFlightKey != null,
            readyCount = readyByKey.size,
            readyBytes = readyBytes,
            maxReadyBytes = maxReadyBytesLimit,
            completedCount = completedCount,
            evictedQueuedCount = evictedQueuedCount,
            evictedReadyCount = evictedReadyCount,
            cancelledStaleCount = cancelledStaleCount,
        )
    }

    internal fun awaitIdleForTest(timeoutMs: Long): Boolean {
        val deadlineNs = System.nanoTime() + timeoutMs.coerceAtLeast(1L) * 1_000_000L
        while (System.nanoTime() < deadlineNs) {
            val idle = synchronized(lock) {
                queuedByKey.isEmpty() && inFlightKey == null && !workerScheduled
            }
            if (idle) return true
            Thread.sleep(2L)
        }
        return synchronized(lock) {
            queuedByKey.isEmpty() && inFlightKey == null && !workerScheduled
        }
    }

    internal fun awaitTerminationForTest(timeoutMs: Long): Boolean = executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)

    private fun scheduleWorkerLocked() {
        if (closed || workerScheduled) return
        workerScheduled = true
        val submitted = runCatching {
            executor.execute(::runWorkerLoop)
            true
        }.getOrDefault(false)
        if (!submitted) {
            workerScheduled = false
        }
    }

    private fun runWorkerLoop() {
        while (true) {
            val job: QueuedRequest
            val jobEpoch: Long
            val releaseScratch: Boolean
            synchronized(lock) {
                releaseScratch = pendingScratchRelease
                if (releaseScratch) {
                    pendingScratchRelease = false
                }
                if (closed || queuedByKey.isEmpty()) {
                    workerScheduled = false
                    if (releaseScratch || closed) {
                        workerTangentScratch = null
                        workerBitangentScratch = null
                    }
                    return
                }
                val next = findClosestQueuedLocked()
                if (next == null) {
                    workerScheduled = false
                    return
                }
                queuedByKey.remove(next.key)
                inFlightKey = next.key
                inFlightIncludeCpuFaces = next.includeCpuFaces
                job = next
                jobEpoch = epoch
            }
            if (releaseScratch) {
                workerTangentScratch = null
                workerBitangentScratch = null
            }

            val cpuFaces = runCatching { buildCpuFaces(job.spec) }.getOrNull()
            val stillValidBeforePack = synchronized(lock) { !closed && epoch == jobEpoch }
            val packedFaces = if (stillValidBeforePack && !cpuFaces.isNullOrEmpty()) {
                runCatching { packFacesOnWorker(cpuFaces) }.getOrNull()
            } else {
                null
            }

            synchronized(lock) {
                val keepCpuFaces = job.includeCpuFaces || inFlightIncludeCpuFaces
                inFlightKey = null
                inFlightIncludeCpuFaces = false
                if (!closed && epoch == jobEpoch && !packedFaces.isNullOrEmpty()) {
                    val ready = ReadyPackedGeometry(
                        key = job.key,
                        packedFaces = packedFaces,
                        cpuFaces = if (keepCpuFaces) cpuFaces else null,
                        distanceSq = job.distanceSq,
                        epoch = jobEpoch,
                    )
                    publishReadyLocked(ready)
                    completedCount++
                }
            }
        }
    }

    private fun packFacesOnWorker(faces: List<MeshFace>): List<PackedFilamentMeshFace> {
        val out = ArrayList<PackedFilamentMeshFace>(faces.size)
        for (face in faces) {
            val floatCount = face.vertexCount * 3
            val tScratch: FloatArray?
            val bScratch: FloatArray?
            if (floatCount in 1..maxScratchFloats) {
                tScratch = acquireWorkerTangentScratch(floatCount)
                bScratch = acquireWorkerBitangentScratch(floatCount)
            } else {
                tScratch = null
                bScratch = null
            }
            out += facePacker(face, tScratch, bScratch)
        }
        return out
    }

    private fun acquireWorkerTangentScratch(floatCount: Int): FloatArray {
        val existing = workerTangentScratch
        if (existing != null && existing.size >= floatCount) return existing
        return FloatArray(floatCount).also { workerTangentScratch = it }
    }

    private fun acquireWorkerBitangentScratch(floatCount: Int): FloatArray {
        val existing = workerBitangentScratch
        if (existing != null && existing.size >= floatCount) return existing
        return FloatArray(floatCount).also { workerBitangentScratch = it }
    }

    private fun publishReadyLocked(ready: ReadyPackedGeometry) {
        if (maxReadyEntries <= 0 || ready.estimatedBytes > maxReadyBytesLimit) {
            evictedReadyCount++
            return
        }
        val existing = readyByKey.remove(ready.key)
        if (existing != null) {
            readyBytes = (readyBytes - existing.estimatedBytes).coerceAtLeast(0L)
        }
        evictReadyToBudgetLocked(
            maxEntries = maxReadyEntries - 1,
            maxBytes = (maxReadyBytesLimit - ready.estimatedBytes).coerceAtLeast(0L),
        )
        if (readyByKey.size < maxReadyEntries && readyBytes + ready.estimatedBytes <= maxReadyBytesLimit) {
            readyByKey[ready.key] = ready
            readyBytes += ready.estimatedBytes
        } else {
            evictedReadyCount++
        }
    }

    private fun evictReadyToBudgetLocked(maxEntries: Int, maxBytes: Long) {
        val targetEntries = maxEntries.coerceAtLeast(0)
        val targetBytes = maxBytes.coerceAtLeast(0L)
        while (readyByKey.size > targetEntries || readyBytes > targetBytes) {
            var farthest: ReadyPackedGeometry? = null
            for (entry in readyByKey.values) {
                if (farthest == null || entry.distanceSq > farthest.distanceSq) {
                    farthest = entry
                }
            }
            val victim = farthest ?: break
            readyByKey.remove(victim.key)
            readyBytes = (readyBytes - victim.estimatedBytes).coerceAtLeast(0L)
            evictedReadyCount++
        }
    }

    private fun findClosestQueuedLocked(): QueuedRequest? {
        var best: QueuedRequest? = null
        for (req in queuedByKey.values) {
            if (best == null ||
                req.distanceSq < best.distanceSq ||
                (req.distanceSq == best.distanceSq && req.sequence < best.sequence)
            ) {
                best = req
            }
        }
        return best
    }

    private fun findFarthestQueuedLocked(): QueuedRequest? {
        var worst: QueuedRequest? = null
        for (req in queuedByKey.values) {
            if (worst == null ||
                req.distanceSq > worst.distanceSq ||
                (req.distanceSq == worst.distanceSq && req.sequence > worst.sequence)
            ) {
                worst = req
            }
        }
        return worst
    }

    companion object {
        const val DEFAULT_MAX_QUEUED_REQUESTS: Int = 128
        const val DEFAULT_MAX_READY_ENTRIES: Int = 64
        const val DEFAULT_MAX_READY_BYTES: Long = 16L * 1024L * 1024L
        const val MIN_READY_BYTES: Long = 256L * 1024L
        const val DEFAULT_MAX_SCRATCH_FLOATS: Int = 262_144

        /** Compute a ready-queue direct-buffer ceiling bounded within [poolGeometryBudgetBytes]. */
        fun readyBytesCeilingForPool(poolGeometryBudgetBytes: Long): Long {
            val quarterPool = (poolGeometryBudgetBytes / 4L).coerceAtLeast(MIN_READY_BYTES)
            return minOf(DEFAULT_MAX_READY_BYTES, quarterPool)
        }

        internal fun buildCpuFaces(spec: GeometryBuildSpec): List<MeshFace>? = when (spec) {
            is GeometryBuildSpec.Prim -> {
                val built = PrimVolume.build(spec.params, detail = spec.detail).faces
                val mirrored = mirrorIfNeeded(built, spec.mirrorMask)
                PlanarUvProjector.applyIfNeeded(mirrored, spec.scale, spec.textures)
            }

            is GeometryBuildSpec.Sculpt -> {
                listOf(Geometry.mirrorFace(Sculpt.build(spec.image, spec.sculptType, maxGrid = spec.gridSize), spec.mirrorMask))
            }

            is GeometryBuildSpec.FoliageTree -> {
                val raw = FoliageMeshGenerator.buildTree(spec.speciesId, detailTier = spec.detailTier)
                if (raw.isEmpty()) null else mirrorIfNeeded(raw, spec.mirrorMask)
            }

            is GeometryBuildSpec.FoliageGrass -> {
                val raw = FoliageMeshGenerator.buildGrassFromSnapshot(
                    speciesId = spec.speciesId,
                    position = spec.position,
                    rotation = spec.rotation,
                    scale = spec.scale,
                    detailTier = spec.detailTier,
                    heightmapSnapshot = spec.heightmapSnapshot,
                )
                if (raw.isEmpty()) null else mirrorIfNeeded(raw, spec.mirrorMask)
            }

            is GeometryBuildSpec.Mesh -> {
                if (spec.rawFaces.isEmpty()) null else mirrorIfNeeded(spec.rawFaces, spec.mirrorMask)
            }

            is GeometryBuildSpec.PackOnly -> {
                if (spec.faces.isEmpty()) null else spec.faces
            }
        }

        private fun mirrorIfNeeded(faces: List<MeshFace>, mask: Int): List<MeshFace> = if (mask == 0) faces else faces.map { Geometry.mirrorFace(it, mask) }

        private fun sanitizeDistanceSq(distanceSq: Float): Float = if (distanceSq.isFinite() && distanceSq >= 0f) distanceSq else Float.MAX_VALUE
    }
}
