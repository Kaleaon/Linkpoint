package app.linkpoint.core.cache

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

/**
 * Named persistent disk cache buckets managed by [AssetCacheManager].
 *
 * Total capacity across all buckets can scale all the way up to 100 GiB ([MAX_TOTAL_CACHE_BYTES])
 * using 64-bit [Long] arithmetic.
 */
enum class CacheBucket(
    val dirName: String,
    val label: String,
    val description: String,
    val weight: Float,
    /** Lower numbers are purged first when disk space is tight so avatar glTF/meshes/textures survive longer. */
    val purgePriority: Int,
) {
    SOUNDS(
        dirName = "sounds",
        label = "Local Sounds",
        description = "Ogg Vorbis 3D object, gesture, trigger & ambient loop sounds",
        weight = 0.08f,
        purgePriority = 1,
    ),
    STREAMING(
        dirName = "streaming",
        label = "Streaming Media",
        description = "Media3 parcel audio/video streams, HLS segments & media buffers",
        weight = 0.20f,
        purgePriority = 2,
    ),
    TEXTURES(
        dirName = "textures",
        label = "Textures",
        description = "Compressed J2C/JP2 scene, avatar, sky & UI textures",
        weight = 0.30f,
        purgePriority = 4,
    ),
    MESHES_ASSETS(
        dirName = "meshes_assets",
        label = "Meshes, Anims & Assets",
        description = "Rigged meshes, sculpt maps, animations, notecards & gestures",
        weight = 0.20f,
        purgePriority = 3,
    ),
    GLTF_ASSETS(
        dirName = "gltf_assets",
        label = "glTF & PBR Assets",
        description = "glTF 2.0 PBR materials, converted .glb/.gltf models & avatar PBR data",
        weight = 0.15f,
        purgePriority = 5,
    ),
    DOWNLOADS(
        dirName = "downloads",
        label = "Additional Downloads",
        description = "Map tiles, playlists, web images & general HTTP asset downloads",
        weight = 0.07f,
        purgePriority = 0,
    ),
}

data class BucketStats(
    val bucket: CacheBucket,
    val bytesUsed: Long,
    val limitBytes: Long,
    val entryCount: Int,
    val hits: Long,
    val misses: Long,
    val enabled: Boolean,
)

data class PurgeResult(
    val filesRemoved: Int = 0,
    val bytesFreed: Long = 0L,
) {
    operator fun plus(other: PurgeResult): PurgeResult = PurgeResult(filesRemoved + other.filesRemoved, bytesFreed + other.bytesFreed)
}

/**
 * Threshold policy controlling automatic background eviction of older cached assets.
 */
data class DiskSpacePolicy(
    /** Minimum free disk headroom to preserve; dropping below triggers automatic oldest-first purging. */
    val minFreeDiskBytes: Long = DEFAULT_MIN_FREE_DISK_MB.toLong() * AssetCacheManager.BYTES_PER_MIB,
    /** Cache utilization ratio (0..1) that triggers proactive trimming down to [lowWaterRatio]. */
    val highWaterRatio: Float = 0.90f,
    /** Target utilization ratio (0..1) after a high-water purge sweep. */
    val lowWaterRatio: Float = 0.75f,
    /** Maximum untouched age before an asset becomes eligible for periodic stale eviction (0 disables). */
    val maxAssetAgeMs: Long = DEFAULT_MAX_ASSET_AGE_MS,
    /** Master switch for automatic threshold-based purging. */
    val autoPurgeEnabled: Boolean = true,
) {
    companion object {
        const val MIN_FREE_DISK_MB: Int = 128
        const val DEFAULT_MIN_FREE_DISK_MB: Int = 512
        const val MAX_FREE_DISK_MB: Int = 4096
        const val DEFAULT_MAX_ASSET_AGE_MS: Long = 14L * 24L * 60L * 60L * 1000L // 14 days
    }
}

enum class PurgeReason {
    NONE,
    LOW_DISK_SPACE,
    CACHE_HIGH_WATER,
    STALE_AGE,
    MANUAL_MAINTENANCE,
}

data class AutoPurgeSummary(
    val filesRemoved: Int = 0,
    val bytesFreed: Long = 0L,
    val reason: PurgeReason = PurgeReason.NONE,
    val timestampMs: Long = 0L,
    val diskPressureActive: Boolean = false,
)

data class GridCacheSummary(
    val gridKey: String,
    val bytesUsed: Long,
    val isActive: Boolean,
    val reclaimableBytes: Long = bytesUsed,
    val preservedBytes: Long = (bytesUsed - reclaimableBytes).coerceAtLeast(0L),
)

/**
 * Classifies whether an [ExternalStorageContributor] is deleted during manual cache clears
 * initiated from Cache Settings, independent of automatic low-disk eviction via
 * [ExternalStorageContributor.reclaimer] and [ExternalStorageContributor.purgePriority].
 */
enum class ExternalStorageClearLifecycle {
    /** Reclaimed when clearing a single grid (and when clearing all grids). */
    CLEARED_ON_GRID_CLEAR,

    /** Reclaimed only when clearing all grids (not during a single-grid clear). */
    CLEARED_ON_ALL_GRIDS_CLEAR,

    /** Preserved across manual single-grid and all-grid cache clears. */
    PRESERVED_ON_MANUAL_CLEAR,
}

/**
 * Immutable point-in-time storage breakdown returned by an [ExternalStorageContributor] so
 * [AssetCacheManager] reads shared and per-grid bytes from a single consistent snapshot.
 */
data class ExternalStorageSnapshot(
    val sharedBytes: Long = 0L,
    val perGridBytes: Map<String, Long> = emptyMap(),
)

/**
 * Pure-JVM hook for app-private storage outside [CacheBucket] directories (such as AndroidX
 * WebKit per-grid profiles and ML Kit offline translation packs) so [AssetCacheManager] can
 * include them in [CacheOverview] and reclaim unused storage during low-disk or high-water sweeps
 * without adding Android dependencies to `:core`.
 */
data class ExternalStorageContributor(
    val id: String,
    /** Lower values are reclaimed first during low-disk and high-water sweeps. */
    val purgePriority: Int = 0,
    /** App-wide / shared storage bytes that cannot be attributed to a single grid. */
    val bytesUsedProvider: () -> Long = { 0L },
    val reclaimer: (bytesToFree: Long) -> PurgeResult = { PurgeResult() },
    /** Optional per-grid storage bytes keyed by [GridCacheKey]; merged into [CacheOverview.gridEntries]. */
    val perGridBytesProvider: () -> Map<String, Long> = { emptyMap() },
    /**
     * Optional atomic snapshot provider returning shared and per-grid bytes from a single
     * immutable snapshot. When provided, [readSnapshot] invokes this once instead of calling
     * [bytesUsedProvider] and [perGridBytesProvider] separately.
     */
    val snapshotProvider: (() -> ExternalStorageSnapshot)? = null,
    /** Classifies whether manual single-grid or all-grid cache clears delete this contributor. */
    val clearLifecycle: ExternalStorageClearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
) {
    /**
     * Reads shared and per-grid bytes from [snapshotProvider] when present, falling back to
     * [bytesUsedProvider] and [perGridBytesProvider] for legacy single- or split-callback
     * contributors. Failures degrade safely to zero bytes.
     */
    fun readSnapshot(): ExternalStorageSnapshot {
        val atomicProvider = snapshotProvider
        if (atomicProvider != null) {
            return runCatching { atomicProvider() }.getOrDefault(ExternalStorageSnapshot())
        }
        val sharedBytes = runCatching { bytesUsedProvider() }.getOrDefault(0L)
        val perGridBytes = runCatching { perGridBytesProvider() }.getOrDefault(emptyMap())
        return ExternalStorageSnapshot(
            sharedBytes = sharedBytes,
            perGridBytes = perGridBytes,
        )
    }
}

data class CacheLocationChangeResult(
    val changed: Boolean,
    val cleanupWarnings: List<String> = emptyList(),
)

data class CacheOverview(
    val totalBytesUsed: Long,
    val totalLimitBytes: Long,
    val freeDiskBytes: Long,
    val externalLocation: Boolean,
    val rootPath: String,
    val buckets: List<BucketStats>,
    val minFreeDiskBytes: Long = DiskSpacePolicy.DEFAULT_MIN_FREE_DISK_MB.toLong() * AssetCacheManager.BYTES_PER_MIB,
    val autoPurgeEnabled: Boolean = true,
    val diskPressureActive: Boolean = false,
    val totalAutoPurgedFiles: Int = 0,
    val totalAutoPurgedBytes: Long = 0L,
    val lastAutoPurgeMs: Long = 0L,
    val lastPurgeReason: PurgeReason = PurgeReason.NONE,
    val activeGridKey: String = GridCacheKey.DEFAULT,
    val allGridsBytesUsed: Long = totalBytesUsed,
    val cachedGridCount: Int = 1,
    val gridEntries: List<GridCacheSummary> = emptyList(),
    val externalContributorBytes: Map<String, Long> = emptyMap(),
    val externalContributorsTotalBytes: Long = externalContributorBytes.values.sum(),
    val activeGridBytesUsed: Long = totalBytesUsed,
    val sharedExternalBytesUsed: Long = 0L,
    val sharedExternalContributorBytes: Map<String, Long> = emptyMap(),
    val activeGridReclaimableBytes: Long = activeGridBytesUsed,
    val activeGridPreservedBytes: Long = (activeGridBytesUsed - activeGridReclaimableBytes).coerceAtLeast(0L),
    val allGridsReclaimableBytes: Long = allGridsBytesUsed,
    val allGridsPreservedBytes: Long = (allGridsBytesUsed - allGridsReclaimableBytes).coerceAtLeast(0L),
    val sharedReclaimableExternalBytes: Long = sharedExternalBytesUsed,
    val sharedPreservedExternalBytes: Long = (sharedExternalBytesUsed - sharedReclaimableExternalBytes).coerceAtLeast(0L),
    val clearAllReclaimableBytes: Long = allGridsReclaimableBytes + sharedReclaimableExternalBytes,
)

/**
 * Thread-safe persistent LRU disk cache backed by atomic `.tmp` -> `.dat` file writes.
 * Safe for pure-JVM unit tests as well as Android app-private internal/external cache dirs.
 */
class DiskByteCache(
    initialDir: File,
    initialMaxBytes: Long,
    initialEnabled: Boolean = true,
    eagerScan: Boolean = true,
) {
    private data class Entry(
        val fileName: String,
        val sizeBytes: Long,
        var lastAccessMs: Long,
        var lastTouchDiskMs: Long = lastAccessMs,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(128, 0.75f, true)
    private var dir: File = initialDir
    private var maxBytes: Long = initialMaxBytes.coerceAtLeast(0L)
    private var bytesUsed: Long = 0L
    private var hits: Long = 0L
    private var misses: Long = 0L
    private var dirGeneration: Long = 0L

    @Volatile private var indexed: Boolean = false
    private val tmpCounter = AtomicLong(0L)
    private val activeTmpFiles = ConcurrentHashMap.newKeySet<String>()

    @Volatile var enabled: Boolean = initialEnabled

    @Volatile
    internal var deleteFileAction: (File) -> Boolean = { it.delete() }

    @Volatile
    internal var deleteTreeAction: (File) -> Boolean = { it.deleteRecursively() }

    /** Optional hook invoked after a new entry is persisted so background monitors can schedule threshold checks. */
    @Volatile var onBytesWritten: ((bytesWritten: Long) -> Unit)? = null

    /** Optional read-through hook for in-flight background writes not yet flushed to disk. */
    @Volatile internal var pendingReader: ((key: String) -> ByteArray?)? = null

    /** Optional async write-behind hook; returns true when the write was accepted for background persistence. */
    @Volatile internal var backgroundWriter: (
        (key: String, data: ByteArray, timestampMs: Long, expectedDirGeneration: Long?) -> Boolean
    )? = null

    /** Optional predicate returning true while disk writes must be paused due to low free disk space. */
    @Volatile var isDiskPressureActive: () -> Boolean = { false }

    init {
        if (eagerScan) {
            ensureIndexed()
        }
    }

    fun isIndexed(): Boolean = indexed

    /**
     * Scans the backing directory (if not already indexed), merges any entries written during startup,
     * and enforces the current [maxBytes] limit. All directory I/O and file deletions run outside [lock].
     */
    fun ensureIndexed() {
        if (indexed) return
        val (targetDir, generation) = synchronized(lock) {
            if (indexed) return
            dir to dirGeneration
        }

        val scanned = scanDirectoryOffLock(targetDir)
        val victims = synchronized(lock) {
            if (dirGeneration != generation || indexed) return
            val startupEntries = ArrayList(entries.values)
            val startupNames = HashSet<String>(startupEntries.size)
            for (e in startupEntries) {
                startupNames.add(e.fileName)
            }
            entries.clear()
            bytesUsed = 0L
            for (entry in scanned) {
                if (entry.fileName !in startupNames) {
                    entries[entry.fileName] = entry
                    bytesUsed += entry.sizeBytes
                }
            }
            for (entry in startupEntries) {
                entries[entry.fileName] = entry
                bytesUsed += entry.sizeBytes
            }
            indexed = true
            collectTrimVictimsLocked(maxBytes).second
        }
        deleteFiles(victims)
    }

    fun directory(): File = synchronized(lock) { dir }

    fun dirGeneration(): Long = synchronized(lock) { dirGeneration }

    fun maxBytes(): Long = synchronized(lock) { maxBytes }

    fun bytesUsed(): Long = synchronized(lock) { bytesUsed }

    fun entryCount(): Int = synchronized(lock) { entries.size }

    fun statsSnapshot(): StatsSnapshot = synchronized(lock) {
        StatsSnapshot(
            bytesUsed = bytesUsed,
            limitBytes = maxBytes,
            entryCount = entries.size,
            hits = hits,
            misses = misses,
            enabled = enabled,
        )
    }

    data class StatsSnapshot(
        val bytesUsed: Long,
        val limitBytes: Long,
        val entryCount: Int,
        val hits: Long,
        val misses: Long,
        val enabled: Boolean,
    )

    fun setMaxBytes(newMaxBytes: Long) {
        val victims = synchronized(lock) {
            maxBytes = newMaxBytes.coerceAtLeast(0L)
            collectTrimVictimsLocked(maxBytes).second
        }
        deleteFiles(victims)
    }

    fun switchDirectory(newDir: File, clearPreviousDir: Boolean = true) {
        val oldDir = synchronized(lock) {
            if (dir.absolutePath == newDir.absolutePath) return
            val previous = dir
            dir = newDir
            entries.clear()
            bytesUsed = 0L
            dirGeneration++
            indexed = false
            previous
        }
        if (clearPreviousDir) {
            val failedCount = deleteDirectoryContentsChecked(oldDir, deleteFileAction, deleteTreeAction)
            ensureIndexed()
            if (failedCount > 0) {
                throw IOException("Failed to delete $failedCount cached file(s) from ${oldDir.name}.")
            }
            return
        }
        ensureIndexed()
    }

    fun get(key: String): ByteArray? {
        if (!enabled) return null
        pendingReader?.invoke(key)?.let { pending ->
            synchronized(lock) { hits++ }
            return pending
        }
        val fileName = hashedFileName(key)
        val now = System.currentTimeMillis()
        val entry: Entry?
        val currentDir: File
        val generation: Long
        var shouldTouchDisk = false
        synchronized(lock) {
            entry = entries[fileName]
            currentDir = dir
            generation = dirGeneration
            if (entry == null && indexed) {
                misses++
                return null
            }
            if (entry != null) {
                entry.lastAccessMs = now
                if (now - entry.lastTouchDiskMs >= TOUCH_THROTTLE_MS) {
                    entry.lastTouchDiskMs = now
                    shouldTouchDisk = true
                }
            }
        }

        val file = File(currentDir, fileName)
        val data = try {
            if (!file.isFile) null else file.readBytes()
        } catch (_: Exception) {
            null
        }

        if (data != null) {
            if (shouldTouchDisk) {
                val _ = runCatching { file.setLastModified(now) }
            }
            synchronized(lock) {
                hits++
                if (entry == null && !indexed && dirGeneration == generation && !entries.containsKey(fileName)) {
                    val size = data.size.toLong()
                    entries[fileName] = Entry(fileName, size, now, now)
                    bytesUsed += size
                }
            }
            return data
        }

        synchronized(lock) {
            misses++
            if (entry != null && dirGeneration == generation && entries[fileName] === entry) {
                entries.remove(fileName)
                bytesUsed = (bytesUsed - entry.sizeBytes).coerceAtLeast(0L)
            }
        }
        return null
    }

    fun contains(key: String): Boolean {
        if (!enabled) return false
        if (pendingReader?.invoke(key) != null) return true
        val fileName = hashedFileName(key)
        val unindexedDir: File? = synchronized(lock) {
            if (entries.containsKey(fileName)) return true
            if (indexed) return false
            dir
        }
        return unindexedDir != null && File(unindexedDir, fileName).isFile
    }

    fun put(
        key: String,
        data: ByteArray,
        timestampMs: Long = System.currentTimeMillis(),
        expectedDirGeneration: Long? = null,
    ) {
        if (!enabled || data.isEmpty() || isDiskPressureActive()) return
        if (expectedDirGeneration != null && dirGeneration() != expectedDirGeneration) return
        val writer = backgroundWriter
        if (writer != null && writer(key, data, timestampMs, expectedDirGeneration)) {
            return
        }
        val _ = putImmediate(key, data, timestampMs, expectedDirGeneration = expectedDirGeneration)
    }

    /** Synchronous disk write used directly or by [BackgroundAssetCacheEngine]'s IO worker. */
    fun putImmediate(
        key: String,
        data: ByteArray,
        timestampMs: Long = System.currentTimeMillis(),
        expectedDirGeneration: Long? = null,
    ): Boolean {
        if (!enabled || data.isEmpty() || isDiskPressureActive()) return false
        val size = data.size.toLong()
        val fileName = hashedFileName(key)
        val (targetDir, generation) = synchronized(lock) {
            if (maxBytes <= 0L || size > maxBytes) return false
            if (expectedDirGeneration != null && dirGeneration != expectedDirGeneration) return false
            dir to dirGeneration
        }

        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory) return false

        val target = File(targetDir, fileName)
        val tmpName = "$fileName.${tmpCounter.incrementAndGet()}.tmp"
        val tmp = File(targetDir, tmpName)
        activeTmpFiles.add(tmpName)
        val moved = try {
            FileOutputStream(tmp).use { out ->
                out.write(data)
                out.flush()
            }
            val _ = runCatching { tmp.setLastModified(timestampMs) }
            if (synchronized(lock) { dirGeneration != generation || !enabled }) {
                val _ = runCatching { tmp.delete() }
                return false
            }
            moveAtomically(tmp, target)
        } catch (_: Exception) {
            val _ = runCatching { tmp.delete() }
            false
        } finally {
            activeTmpFiles.remove(tmpName)
        }
        if (!moved) return false

        var written = false
        var deleteTargetOnAbort = false
        val victims = synchronized(lock) {
            if (dirGeneration != generation || !enabled || maxBytes <= 0L || size > maxBytes) {
                deleteTargetOnAbort = dirGeneration == generation && !entries.containsKey(fileName)
                emptyList()
            } else {
                entries.remove(fileName)?.let { old ->
                    bytesUsed = (bytesUsed - old.sizeBytes).coerceAtLeast(0L)
                }
                entries[fileName] = Entry(fileName, size, timestampMs, timestampMs)
                bytesUsed += size
                written = true
                collectTrimVictimsLocked(maxBytes).second
            }
        }
        if (deleteTargetOnAbort) {
            val _ = runCatching { target.delete() }
        }
        deleteFiles(victims)
        if (written) {
            onBytesWritten?.invoke(size)
        }
        return written
    }

    fun trimToSize(targetBytes: Long): PurgeResult {
        val (result, victims) = synchronized(lock) {
            collectTrimVictimsLocked(targetBytes.coerceAtLeast(0L))
        }
        deleteFiles(victims)
        return result
    }

    /** Evict the least-recently-used entries until at least [bytesToFree] bytes have been reclaimed. */
    fun evictOldest(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val (result, victims) = synchronized(lock) {
            val target = (bytesUsed - bytesToFree).coerceAtLeast(0L)
            collectTrimVictimsLocked(target)
        }
        deleteFiles(victims)
        return result
    }

    /** Purge entries whose last-access timestamp is strictly older than [cutoffEpochMs]. */
    fun purgeOlderThan(cutoffEpochMs: Long): PurgeResult {
        if (cutoffEpochMs <= 0L) return PurgeResult()
        val (result, victims) = synchronized(lock) {
            var removed = 0
            var freed = 0L
            val files = ArrayList<File>()
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                val (_, entry) = it.next()
                if (entry.lastAccessMs < cutoffEpochMs) {
                    files.add(File(dir, entry.fileName))
                    bytesUsed = (bytesUsed - entry.sizeBytes).coerceAtLeast(0L)
                    removed++
                    freed += entry.sizeBytes
                    it.remove()
                }
            }
            PurgeResult(removed, freed) to files
        }
        deleteFiles(victims)
        return result
    }

    fun clear() {
        val targetDir = synchronized(lock) {
            entries.clear()
            bytesUsed = 0L
            hits = 0L
            misses = 0L
            dirGeneration++
            indexed = true
            dir
        }
        val failedCount = deleteDirectoryContentsChecked(targetDir, deleteFileAction, deleteTreeAction)
        if (failedCount > 0) {
            throw IOException("Failed to delete $failedCount cached file(s) from ${targetDir.name}.")
        }
    }

    private fun scanDirectoryOffLock(targetDir: File): List<Entry> {
        if (!targetDir.exists()) return emptyList()
        val files = targetDir.listFiles() ?: return emptyList()
        val scanned = ArrayList<Entry>(files.size)
        for (f in files) {
            if (!f.isFile) continue
            val name = f.name
            if (name.endsWith(".tmp")) {
                if (name !in activeTmpFiles) {
                    val _ = runCatching { f.delete() }
                }
                continue
            }
            if (!name.endsWith(".dat")) continue
            val len = f.length().coerceAtLeast(0L)
            val mtime = f.lastModified()
            scanned += Entry(name, len, mtime, mtime)
        }
        // Insert oldest last-modified first so LinkedHashMap(accessOrder=true) evicts oldest first.
        scanned.sortBy { it.lastAccessMs }
        return scanned
    }

    private fun collectTrimVictimsLocked(limit: Long): Pair<PurgeResult, List<File>> {
        if (bytesUsed <= limit) return PurgeResult() to emptyList()
        var removed = 0
        var freed = 0L
        val victims = ArrayList<File>()
        val it = entries.entries.iterator()
        while (bytesUsed > limit && it.hasNext()) {
            val (_, entry) = it.next()
            victims.add(File(dir, entry.fileName))
            bytesUsed = (bytesUsed - entry.sizeBytes).coerceAtLeast(0L)
            removed++
            freed += entry.sizeBytes
            it.remove()
        }
        return PurgeResult(removed, freed) to victims
    }

    private fun deleteFiles(files: List<File>) {
        for (file in files) {
            val _ = runCatching { file.delete() }
        }
    }

    private fun moveAtomically(tmp: File, target: File): Boolean = try {
        Files.move(
            tmp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        true
    } catch (_: AtomicMoveNotSupportedException) {
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            if (tmp.renameTo(target)) {
                true
            } else {
                val _ = runCatching { tmp.delete() }
                false
            }
        }
    } catch (_: Exception) {
        val _ = runCatching { tmp.delete() }
        false
    }

    companion object {
        internal const val TOUCH_THROTTLE_MS: Long = 60_000L
        internal fun hashedFileName(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            val hex = StringBuilder(digest.size * 2 + 4)
            for (b in digest) {
                val i = b.toInt() and 0xFF
                if (i < 16) hex.append('0')
                hex.append(i.toString(16))
            }
            hex.append(".dat")
            return hex.toString()
        }

        fun deleteDirectoryContents(dir: File) {
            val _ = deleteDirectoryContentsChecked(dir)
        }

        internal fun deleteDirectoryContentsChecked(
            dir: File,
            deleteFile: (File) -> Boolean = { it.delete() },
            deleteTree: (File) -> Boolean = { it.deleteRecursively() },
        ): Int {
            if (!dir.exists()) return 0
            val children = dir.listFiles() ?: return 1
            var failures = 0
            for (child in children) {
                val deleted = try {
                    if (child.isDirectory) {
                        deleteTree(child) || !child.exists()
                    } else {
                        deleteFile(child) || !child.exists()
                    }
                } catch (_: Exception) {
                    false
                }
                if (!deleted) {
                    failures++
                }
            }
            return failures
        }
    }
}

/**
 * Coordinates all persistent disk cache buckets (up to 100 GiB total) across:
 *  - [sounds]: local Ogg Vorbis 3D/gesture/ambient sound files
 *  - [textures]: compressed J2C/JP2 texture downloads
 *  - [meshesAssets]: rigged meshes, sculpt maps, `.anim` keyframes, notecards, & gestures
 *  - [gltfAssets]: glTF 2.0 PBR materials, converted `.glb`/`.gltf` models & avatar PBR data
 *  - [downloads]: general cacheable HTTP downloads (`CachingHttp`) + external download/image caches
 *  - streaming media: tracked & cleared via [externalBytesProvider]/[externalClearer] (Media3 cache)
 */
class AssetCacheManager(
    initialRootDir: File,
    initialTotalLimitBytes: Long = DEFAULT_TOTAL_CACHE_MB.toLong() * BYTES_PER_MIB,
    initialPolicy: DiskSpacePolicy = DiskSpacePolicy(),
    private val externalBytesProvider: (CacheBucket) -> Long = { 0L },
    private val externalEntryCountProvider: (CacheBucket) -> Int = { 0 },
    private val externalClearer: (CacheBucket) -> Unit = {},
    private val externalReclaimer: (CacheBucket, Long) -> PurgeResult = { _, _ -> PurgeResult() },
    private val freeSpaceProvider: (File) -> Long = { dir ->
        var probe: File? = dir
        while (probe != null && !probe.exists()) probe = probe.parentFile
        probe?.usableSpace ?: 0L
    },
    initialGridKey: String = GridCacheKey.DEFAULT,
    initialBucketEnabled: Map<CacheBucket, Boolean> = emptyMap(),
    eagerScan: Boolean = true,
    private val externalStorageContributors: List<ExternalStorageContributor> = emptyList(),
    private val onStreamingDirDeleted: (File) -> Unit = {},
    initialExternalLocation: Boolean = false,
) {
    private data class InactiveGridSummary(
        val bytesUsed: Long,
        val populatedCount: Int,
        val entries: List<GridCacheSummary> = emptyList(),
    )

    private data class InactiveEvictionUnit(
        val gridKey: String,
        val gridDir: File,
        val target: File,
        val isAtomicDir: Boolean,
        val purgePriority: Int,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val fileCount: Int,
    )

    private data class BucketOverviewSnapshot(
        val bucket: CacheBucket,
        val disk: DiskByteCache.StatsSnapshot?,
        val limitBytes: Long,
        val enabled: Boolean,
    )

    private data class OverviewSnapshot(
        val buckets: List<BucketOverviewSnapshot>,
        val totalLimitBytes: Long,
        val externalLocation: Boolean,
        val rootDir: File,
        val gridsRoot: File,
        val policy: DiskSpacePolicy,
        val totalAutoPurgedFiles: Int,
        val totalAutoPurgedBytes: Long,
        val lastAutoPurgeMs: Long,
        val lastPurgeReason: PurgeReason,
        val activeGridKey: String,
        val topologyGeneration: Long,
        val cachedInactiveSummary: InactiveGridSummary?,
    )

    private data class BucketLimits(
        val sounds: Long,
        val textures: Long,
        val meshesAssets: Long,
        val gltfAssets: Long,
        val downloads: Long,
    )

    // Lock ordering: `purgeLock` -> `mutationLock` -> `lock`.
    // `mutationLock` must never acquire `purgeLock`, and `lock` is strictly scoped to O(1)
    // in-memory state reads/updates so metadata readers never block on disk I/O.
    private val lock = Any()
    private val purgeLock = Any()
    private val mutationLock = Any()
    private var baseRootDir: File = if (eagerScan) initialRootDir.apply { mkdirs() } else initialRootDir
    private var activeGridKey: String = GridCacheKey.sanitize(initialGridKey)
    private var rootDir: File = if (eagerScan) {
        gridDirectoryLocked(activeGridKey).apply { mkdirs() }
    } else {
        gridDirectoryLocked(activeGridKey)
    }
    private var externalLocation: Boolean = initialExternalLocation
    private var totalLimitBytes: Long = initialTotalLimitBytes.coerceIn(0L, MAX_TOTAL_CACHE_BYTES)
    private var policy: DiskSpacePolicy = initialPolicy
    private val bucketEnabled = CacheBucket.entries.associateWith { bucket ->
        initialBucketEnabled[bucket] ?: true
    }.toMutableMap()
    private var totalAutoPurgedFiles: Int = 0
    private var totalAutoPurgedBytes: Long = 0L
    private var lastAutoPurgeMs: Long = 0L
    private var lastPurgeReason: PurgeReason = PurgeReason.NONE
    private var gridTopologyGeneration: Long = 0L
    private var cachedInactiveGridSummary: InactiveGridSummary? = null

    @Volatile
    private var diskPressureState: Boolean = false

    @Volatile
    internal var inactiveGridDirectorySizeProvider: (File) -> Long = ::directorySizeBytes

    @Volatile
    internal var beforeInactiveGridDeleteHook: ((gridKey: String, target: File) -> Unit)? = null

    @Volatile
    internal var deleteTreeAction: (File) -> Boolean = { it.deleteRecursively() }

    fun setDeleteTreeActionForTesting(action: (File) -> Boolean): (File) -> Boolean {
        val previous = deleteTreeAction
        deleteTreeAction = action
        return previous
    }

    // Initialize each bucket with its real computed budget so cold launch never trims existing files to 1 byte.
    val sounds = DiskByteCache(
        initialDir = File(rootDir, CacheBucket.SOUNDS.dirName),
        initialMaxBytes = bucketLimitBytesLocked(CacheBucket.SOUNDS),
        initialEnabled = bucketEnabled[CacheBucket.SOUNDS] != false,
        eagerScan = eagerScan,
    )
    val textures = DiskByteCache(
        initialDir = File(rootDir, CacheBucket.TEXTURES.dirName),
        initialMaxBytes = bucketLimitBytesLocked(CacheBucket.TEXTURES),
        initialEnabled = bucketEnabled[CacheBucket.TEXTURES] != false,
        eagerScan = eagerScan,
    )
    val meshesAssets = DiskByteCache(
        initialDir = File(rootDir, CacheBucket.MESHES_ASSETS.dirName),
        initialMaxBytes = bucketLimitBytesLocked(CacheBucket.MESHES_ASSETS),
        initialEnabled = bucketEnabled[CacheBucket.MESHES_ASSETS] != false,
        eagerScan = eagerScan,
    )
    val gltfAssets = DiskByteCache(
        initialDir = File(rootDir, CacheBucket.GLTF_ASSETS.dirName),
        initialMaxBytes = bucketLimitBytesLocked(CacheBucket.GLTF_ASSETS),
        initialEnabled = bucketEnabled[CacheBucket.GLTF_ASSETS] != false,
        eagerScan = eagerScan,
    )
    val downloads = DiskByteCache(
        initialDir = File(rootDir, CacheBucket.DOWNLOADS.dirName),
        initialMaxBytes = downloadsDiskLimitBytesLocked(),
        initialEnabled = bucketEnabled[CacheBucket.DOWNLOADS] != false,
        eagerScan = eagerScan,
    )

    init {
        val pressureCheck: () -> Boolean = { diskPressureState }
        sounds.isDiskPressureActive = pressureCheck
        textures.isDiskPressureActive = pressureCheck
        meshesAssets.isDiskPressureActive = pressureCheck
        gltfAssets.isDiskPressureActive = pressureCheck
        downloads.isDiskPressureActive = pressureCheck
    }

    /** True while free disk headroom is in the low-space hysteresis band and new cache writes are paused. */
    fun isDiskPressureActive(): Boolean = diskPressureState

    /** Ensures every managed disk cache bucket has completed directory indexing and limit enforcement. */
    fun ensureIndexed() {
        for ((_, cache) in allDiskCaches()) {
            cache.ensureIndexed()
        }
    }

    fun allDiskCaches(): List<Pair<CacheBucket, DiskByteCache>> = listOf(
        CacheBucket.DOWNLOADS to downloads,
        CacheBucket.SOUNDS to sounds,
        CacheBucket.MESHES_ASSETS to meshesAssets,
        CacheBucket.TEXTURES to textures,
        CacheBucket.GLTF_ASSETS to gltfAssets,
    )

    /** Active per-grid cache namespace key (`<baseRoot>/grids/<activeGridKey>`). */
    fun activeGridKey(): String = synchronized(lock) { activeGridKey }

    /** Base cache root directory containing the `grids/` namespace tree. */
    fun baseRootDirectory(): File = synchronized(lock) { baseRootDir }

    /** Active grid's cache root directory (`<baseRoot>/grids/<activeGridKey>`). */
    fun rootDirectory(): File = synchronized(lock) { rootDir }

    /** Directory for a specific grid cache key under `<baseRoot>/grids/`. */
    fun gridDirectory(gridKey: String): File = synchronized(lock) {
        gridDirectoryLocked(GridCacheKey.sanitize(gridKey))
    }

    /**
     * Read-only lookup for a cached asset entry under [gridKey] and [bucket] without switching the
     * active grid, modifying timestamps, or performing any network I/O.
     */
    fun readCachedBytesForGrid(
        gridKey: String,
        bucket: CacheBucket,
        key: String,
    ): ByteArray? {
        if (bucket == CacheBucket.STREAMING || key.isBlank()) return null
        val sanitizedGrid = GridCacheKey.sanitize(gridKey)
        val activeGrid = synchronized(lock) { activeGridKey }
        if (sanitizedGrid == activeGrid) {
            diskCacheFor(bucket)?.let { cache ->
                return cache.get(key)
            }
        }
        val bucketDir = File(gridDirectory(sanitizedGrid), bucket.dirName)
        if (!bucketDir.isDirectory) return null
        val file = File(bucketDir, DiskByteCache.hashedFileName(key))
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Read-only presence check for a cached asset entry under [gridKey] and [bucket] without
     * switching the active grid or opening any network sockets.
     */
    fun hasCachedEntryForGrid(
        gridKey: String,
        bucket: CacheBucket,
        key: String,
    ): Boolean {
        if (bucket == CacheBucket.STREAMING || key.isBlank()) return false
        val bucketDir = File(gridDirectory(gridKey), bucket.dirName)
        if (!bucketDir.isDirectory) return false
        val file = File(bucketDir, DiskByteCache.hashedFileName(key))
        return file.isFile && file.length() > 0L
    }

    /**
     * Switch all managed disk cache buckets to [gridKey]'s isolated subdirectory without deleting
     * the previous grid's cached files. Returns `true` if the active grid actually changed.
     */
    fun switchGrid(gridKey: String): Boolean {
        val nextKey = GridCacheKey.sanitize(gridKey)
        synchronized(mutationLock) {
            val nextDir = synchronized(lock) {
                if (activeGridKey == nextKey) return false
                activeGridKey = nextKey
                val dir = gridDirectoryLocked(nextKey)
                rootDir = dir
                invalidateInactiveGridSummaryLocked()
                dir
            }
            nextDir.mkdirs()
            sounds.switchDirectory(File(nextDir, CacheBucket.SOUNDS.dirName), clearPreviousDir = false)
            textures.switchDirectory(File(nextDir, CacheBucket.TEXTURES.dirName), clearPreviousDir = false)
            meshesAssets.switchDirectory(File(nextDir, CacheBucket.MESHES_ASSETS.dirName), clearPreviousDir = false)
            gltfAssets.switchDirectory(File(nextDir, CacheBucket.GLTF_ASSETS.dirName), clearPreviousDir = false)
            downloads.switchDirectory(File(nextDir, CacheBucket.DOWNLOADS.dirName), clearPreviousDir = false)
            val limits = synchronized(lock) {
                invalidateInactiveGridSummaryLocked()
                computeBucketLimitsLocked()
            }
            applyBucketLimits(limits)
            return true
        }
    }

    /** List all grid cache keys that currently have a directory on disk under `<baseRoot>/grids/`. */
    fun cachedGridKeys(): List<String> {
        val (gridsRoot, currentActiveKey) = synchronized(lock) {
            File(baseRootDir, GRIDS_DIR_NAME) to activeGridKey
        }
        val dirs = gridsRoot.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty()
        return if (currentActiveKey in dirs) dirs else (dirs + currentActiveKey).sorted()
    }

    /** Total cached bytes across all grids on disk (active grid + inactive grid directories). */
    fun allGridsTotalBytesUsed(): Long {
        val (gridsRoot, currentActiveKey, generation, cachedSummary) = synchronized(lock) {
            InactiveScanRequest(
                gridsRoot = File(baseRootDir, GRIDS_DIR_NAME),
                activeGridKey = activeGridKey,
                topologyGeneration = gridTopologyGeneration,
                cachedSummary = cachedInactiveGridSummary,
            )
        }
        val activeGridBytes = totalBytesUsedOffLock().coerceAtLeast(0L)
        val contributorsBytes = externalContributorsBytesUsedOffLock()
        val inactiveSummary = resolveInactiveGridSummary(gridsRoot, currentActiveKey, generation, cachedSummary)
        return activeGridBytes + contributorsBytes + inactiveSummary.bytesUsed
    }

    fun totalLimitBytes(): Long = synchronized(lock) { totalLimitBytes }

    fun diskSpacePolicy(): DiskSpacePolicy = synchronized(lock) { policy }

    fun setDiskSpacePolicy(newPolicy: DiskSpacePolicy) {
        synchronized(lock) {
            policy = newPolicy.copy(
                minFreeDiskBytes = newPolicy.minFreeDiskBytes.coerceAtLeast(0L),
                highWaterRatio = newPolicy.highWaterRatio.coerceIn(0.50f, 0.99f),
                lowWaterRatio = newPolicy.lowWaterRatio.coerceIn(0.25f, newPolicy.highWaterRatio.coerceIn(0.50f, 0.99f)),
                maxAssetAgeMs = newPolicy.maxAssetAgeMs.coerceAtLeast(0L),
            )
            if (policy.minFreeDiskBytes <= 0L) {
                diskPressureState = false
            }
        }
    }

    fun setTotalLimitMb(limitMb: Int) {
        setTotalLimitBytes(limitMb.coerceIn(0, MAX_TOTAL_CACHE_MB).toLong() * BYTES_PER_MIB)
    }

    fun setTotalLimitBytes(bytes: Long) {
        val limits = synchronized(lock) {
            totalLimitBytes = bytes.coerceIn(0L, MAX_TOTAL_CACHE_BYTES)
            computeBucketLimitsLocked()
        }
        applyBucketLimits(limits)
    }

    fun isBucketEnabled(bucket: CacheBucket): Boolean = synchronized(lock) { bucketEnabled[bucket] ?: true }

    fun setBucketEnabled(bucket: CacheBucket, enabled: Boolean) {
        val limits = synchronized(lock) {
            bucketEnabled[bucket] = enabled
            diskCacheFor(bucket)?.enabled = enabled
            computeBucketLimitsLocked()
        }
        applyBucketLimits(limits)
    }

    fun configureLocation(
        newRootDir: File,
        isExternal: Boolean,
        clearOldLocation: Boolean = true,
        onTargetPrepared: () -> Unit = {},
        onBeforeDeleteOldRoot: (nextGridRoot: File) -> Unit = {},
    ): CacheLocationChangeResult {
        synchronized(mutationLock) {
            val (samePath, activeKeySnapshot) = synchronized(lock) {
                if (baseRootDir.absolutePath == newRootDir.absolutePath) {
                    externalLocation = isExternal
                    true to activeGridKey
                } else {
                    false to activeGridKey
                }
            }
            if (samePath) {
                return CacheLocationChangeResult(changed = false)
            }

            // Phase 1: Validate and prepare target directories before mutating any root state.
            ensureWritableDirectory(newRootDir, "cache directory")
            val nextGridRoot = File(File(newRootDir, GRIDS_DIR_NAME), activeKeySnapshot)
            ensureWritableDirectory(nextGridRoot, "grid cache directory")
            for ((bucket, _) in allDiskCaches()) {
                ensureWritableDirectory(File(nextGridRoot, bucket.dirName), "${bucket.label} cache directory")
            }

            onTargetPrepared()

            // Phase 2: Commit new root state and switch all five buckets atomically without old-dir deletion.
            val oldBaseRoot = synchronized(lock) {
                val previousBase = baseRootDir
                baseRootDir = newRootDir
                rootDir = nextGridRoot
                externalLocation = isExternal
                invalidateInactiveGridSummaryLocked()
                previousBase
            }
            for ((bucket, cache) in allDiskCaches()) {
                cache.switchDirectory(File(nextGridRoot, bucket.dirName), clearPreviousDir = false)
            }

            onBeforeDeleteOldRoot(nextGridRoot)

            // Phase 3: Best-effort cleanup of old root after cutover.
            val cleanupWarnings = mutableListOf<String>()
            if (clearOldLocation && oldBaseRoot.exists()) {
                notifyStreamingDirsUnderBaseRoot(oldBaseRoot)
                if (!deleteTreeChecked(oldBaseRoot)) {
                    cleanupWarnings += "Failed to remove previous cache directory (${oldBaseRoot.name})"
                }
            }
            val limits = synchronized(lock) {
                invalidateInactiveGridSummaryLocked()
                computeBucketLimitsLocked()
            }
            applyBucketLimits(limits)
            return CacheLocationChangeResult(
                changed = true,
                cleanupWarnings = cleanupWarnings,
            )
        }
    }

    private fun ensureWritableDirectory(dir: File, description: String) {
        if (dir.exists()) {
            if (!dir.isDirectory) {
                throw IOException("Could not create $description: ${dir.absolutePath}")
            }
        } else if (!dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Could not create $description: ${dir.absolutePath}")
        }
        if (!dir.canWrite()) {
            throw IOException("Cache directory is not writable: ${dir.absolutePath}")
        }
    }

    fun bucketLimitBytes(bucket: CacheBucket): Long = synchronized(lock) { bucketLimitBytesLocked(bucket) }

    fun clearBucket(bucket: CacheBucket) {
        synchronized(mutationLock) {
            val errors = mutableListOf<String>()
            try {
                diskCacheFor(bucket)?.clear()
            } catch (e: IOException) {
                errors += e.message ?: "Failed to clear ${bucket.label} cache"
            }
            try {
                externalClearer(bucket)
            } catch (e: Exception) {
                errors += e.message?.takeIf { it.isNotBlank() } ?: "Failed to clear external ${bucket.label} cache"
            }
            val limits = synchronized(lock) { computeBucketLimitsLocked() }
            applyBucketLimits(limits)
            if (errors.isNotEmpty()) {
                throw IOException(errors.first())
            }
        }
    }

    /** Clear all cache buckets for the currently active grid only, leaving other grids intact. */
    fun clearAll() {
        synchronized(mutationLock) {
            clearActiveGridBucketsOffLock()
        }
    }

    /** Clear cached files for a specific [gridKey] without affecting other grids. */
    fun clearGrid(gridKey: String) {
        val targetKey = GridCacheKey.sanitize(gridKey)
        synchronized(mutationLock) {
            val inactiveTargetDir = synchronized(lock) {
                if (targetKey == activeGridKey) null else gridDirectoryLocked(targetKey)
            }
            var failureMessage: String? = null
            try {
                if (inactiveTargetDir == null) {
                    clearActiveGridBucketsOffLock()
                } else if (inactiveTargetDir.exists()) {
                    notifyStreamingDirDeleted(File(inactiveTargetDir, CacheBucket.STREAMING.dirName))
                    if (!deleteTreeChecked(inactiveTargetDir)) {
                        failureMessage = "Failed to delete cached files for grid \"$targetKey\"."
                    }
                }
            } finally {
                synchronized(lock) {
                    invalidateInactiveGridSummaryLocked()
                }
            }
            if (failureMessage != null) {
                throw IOException(failureMessage)
            }
        }
    }

    /**
     * Clear caches for the active grid, delete all other per-grid cache directories under
     * `<baseRoot>/grids/`, and remove any legacy un-namespaced bucket directories under `<baseRoot>`.
     */
    fun clearAllGrids() {
        synchronized(mutationLock) {
            val errors = mutableListOf<String>()
            try {
                clearActiveGridBucketsOffLock()
            } catch (e: IOException) {
                errors += e.message ?: "Failed to clear active grid cache"
            }
            val (baseRoot, currentActiveKey) = synchronized(lock) {
                baseRootDir to activeGridKey
            }
            val gridsRoot = File(baseRoot, GRIDS_DIR_NAME)
            gridsRoot.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name != currentActiveKey) {
                    notifyStreamingDirDeleted(File(child, CacheBucket.STREAMING.dirName))
                    if (!deleteTreeChecked(child)) {
                        errors += "Failed to delete cached grid \"${child.name}\""
                    }
                }
            }
            val legacyFailures = cleanupLegacyUnnamespacedOffLock(baseRoot)
            if (legacyFailures > 0) {
                errors += "Failed to delete $legacyFailures legacy cache directorie(s)"
            }
            synchronized(lock) {
                invalidateInactiveGridSummaryLocked()
            }
            if (errors.isNotEmpty()) {
                throw IOException("Failed to clear all grid caches (${errors.size} error(s)): ${errors.first()}")
            }
        }
    }

    /** Remove any legacy un-namespaced bucket directories directly under `<baseRoot>`. */
    fun cleanupLegacyUnnamespacedCaches() {
        synchronized(mutationLock) {
            val baseRoot = synchronized(lock) { baseRootDir }
            val _ = cleanupLegacyUnnamespacedOffLock(baseRoot)
        }
    }

    /**
     * Zero-I/O startup snapshot reading only in-memory configuration, limits, and current bucket
     * stats without invoking [externalBytesProvider], [freeSpaceProvider], or scanning `gridsRoot`.
     */
    fun initialOverview(): CacheOverview = synchronized(lock) {
        val buckets = CacheBucket.entries.map { bucket ->
            val disk = diskCacheFor(bucket)?.statsSnapshot()
            BucketStats(
                bucket = bucket,
                bytesUsed = disk?.bytesUsed ?: 0L,
                limitBytes = bucketLimitBytesLocked(bucket),
                entryCount = disk?.entryCount ?: 0,
                hits = disk?.hits ?: 0L,
                misses = disk?.misses ?: 0L,
                enabled = bucketEnabled[bucket] ?: true,
            )
        }
        val totalUsed = buckets.sumOf { it.bytesUsed }
        val inactiveSummary = cachedInactiveGridSummary
        val allGridsBytes = totalUsed.coerceAtLeast(0L) + (inactiveSummary?.bytesUsed ?: 0L)
        val gridCount = ((if (totalUsed > 0L) 1 else 0) + (inactiveSummary?.populatedCount ?: 0)).coerceAtLeast(1)
        val gridEntries = buildList(1 + (inactiveSummary?.entries?.size ?: 0)) {
            add(
                GridCacheSummary(
                    gridKey = activeGridKey,
                    bytesUsed = totalUsed.coerceAtLeast(0L),
                    isActive = true,
                ),
            )
            if (inactiveSummary != null) {
                addAll(inactiveSummary.entries)
            }
        }
        CacheOverview(
            totalBytesUsed = totalUsed.coerceAtLeast(0L),
            totalLimitBytes = totalLimitBytes,
            freeDiskBytes = 0L,
            externalLocation = externalLocation,
            rootPath = rootDir.absolutePath,
            buckets = buckets,
            minFreeDiskBytes = policy.minFreeDiskBytes,
            autoPurgeEnabled = policy.autoPurgeEnabled,
            diskPressureActive = diskPressureState,
            totalAutoPurgedFiles = totalAutoPurgedFiles,
            totalAutoPurgedBytes = totalAutoPurgedBytes,
            lastAutoPurgeMs = lastAutoPurgeMs,
            lastPurgeReason = lastPurgeReason,
            activeGridKey = activeGridKey,
            allGridsBytesUsed = allGridsBytes,
            cachedGridCount = gridCount,
            gridEntries = gridEntries,
            activeGridBytesUsed = totalUsed.coerceAtLeast(0L),
            sharedExternalBytesUsed = 0L,
            sharedExternalContributorBytes = emptyMap(),
        )
    }

    fun overview(): CacheOverview {
        val snapshot = synchronized(lock) {
            val bucketSnapshots = CacheBucket.entries.map { bucket ->
                BucketOverviewSnapshot(
                    bucket = bucket,
                    disk = diskCacheFor(bucket)?.statsSnapshot(),
                    limitBytes = bucketLimitBytesLocked(bucket),
                    enabled = bucketEnabled[bucket] ?: true,
                )
            }
            OverviewSnapshot(
                buckets = bucketSnapshots,
                totalLimitBytes = totalLimitBytes,
                externalLocation = externalLocation,
                rootDir = rootDir,
                gridsRoot = File(baseRootDir, GRIDS_DIR_NAME),
                policy = policy,
                totalAutoPurgedFiles = totalAutoPurgedFiles,
                totalAutoPurgedBytes = totalAutoPurgedBytes,
                lastAutoPurgeMs = lastAutoPurgeMs,
                lastPurgeReason = lastPurgeReason,
                activeGridKey = activeGridKey,
                topologyGeneration = gridTopologyGeneration,
                cachedInactiveSummary = cachedInactiveGridSummary,
            )
        }

        val buckets = snapshot.buckets.map { item ->
            val extBytes = externalBytesProvider(item.bucket).coerceAtLeast(0L)
            val extCount = externalEntryCountProvider(item.bucket).coerceAtLeast(0)
            BucketStats(
                bucket = item.bucket,
                bytesUsed = (item.disk?.bytesUsed ?: 0L) + extBytes,
                limitBytes = item.limitBytes,
                entryCount = (item.disk?.entryCount ?: 0) + extCount,
                hits = item.disk?.hits ?: 0L,
                misses = item.disk?.misses ?: 0L,
                enabled = item.enabled,
            )
        }
        val bucketTotalUsed = buckets.sumOf { it.bytesUsed }.coerceAtLeast(0L)
        val sharedContributorBytes = LinkedHashMap<String, Long>(externalStorageContributors.size)
        val totalContributorBytes = LinkedHashMap<String, Long>(externalStorageContributors.size)
        val perGridExternalBytes = LinkedHashMap<String, Long>()
        val perGridSingleClearReclaimableBytes = LinkedHashMap<String, Long>()
        val perGridAllClearReclaimableBytes = LinkedHashMap<String, Long>()
        val perGridPreservedBytes = LinkedHashMap<String, Long>()
        var sharedReclaimableTotal = 0L
        var sharedPreservedTotal = 0L
        for (contributor in externalStorageContributors) {
            val contributorSnapshot = runCatching { contributor.readSnapshot() }
                .getOrDefault(ExternalStorageSnapshot())
            val sharedBytes = contributorSnapshot.sharedBytes.coerceAtLeast(0L)
            sharedContributorBytes[contributor.id] = sharedBytes
            when (contributor.clearLifecycle) {
                ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
                ExternalStorageClearLifecycle.CLEARED_ON_ALL_GRIDS_CLEAR,
                -> sharedReclaimableTotal += sharedBytes

                ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR -> sharedPreservedTotal += sharedBytes
            }
            var perGridSum = 0L
            for ((rawKey, rawBytes) in contributorSnapshot.perGridBytes) {
                val sanitizedKey = GridCacheKey.sanitize(rawKey)
                val coercedBytes = rawBytes.coerceAtLeast(0L)
                perGridSum += coercedBytes
                perGridExternalBytes[sanitizedKey] = (perGridExternalBytes[sanitizedKey] ?: 0L) + coercedBytes
                when (contributor.clearLifecycle) {
                    ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR -> {
                        perGridSingleClearReclaimableBytes[sanitizedKey] =
                            (perGridSingleClearReclaimableBytes[sanitizedKey] ?: 0L) + coercedBytes
                        perGridAllClearReclaimableBytes[sanitizedKey] =
                            (perGridAllClearReclaimableBytes[sanitizedKey] ?: 0L) + coercedBytes
                    }

                    ExternalStorageClearLifecycle.CLEARED_ON_ALL_GRIDS_CLEAR -> {
                        perGridAllClearReclaimableBytes[sanitizedKey] =
                            (perGridAllClearReclaimableBytes[sanitizedKey] ?: 0L) + coercedBytes
                    }

                    ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR -> {
                        perGridPreservedBytes[sanitizedKey] =
                            (perGridPreservedBytes[sanitizedKey] ?: 0L) + coercedBytes
                    }
                }
            }
            totalContributorBytes[contributor.id] = sharedBytes + perGridSum
        }
        val sharedExternalTotal = sharedContributorBytes.values.sum()
        val contributorsTotal = totalContributorBytes.values.sum()
        val activeGridBytes = bucketTotalUsed + (perGridExternalBytes[snapshot.activeGridKey] ?: 0L)
        val activeGridReclaimable = bucketTotalUsed + (perGridSingleClearReclaimableBytes[snapshot.activeGridKey] ?: 0L)
        val activeGridPreserved = perGridPreservedBytes[snapshot.activeGridKey] ?: 0L
        val inactiveSummary = resolveInactiveGridSummary(
            gridsRoot = snapshot.gridsRoot,
            currentActiveGridKey = snapshot.activeGridKey,
            topologyGeneration = snapshot.topologyGeneration,
            cachedSummary = snapshot.cachedInactiveSummary,
        )
        val inactiveDiskBytesByKey = LinkedHashMap<String, Long>()
        for (entry in inactiveSummary.entries) {
            inactiveDiskBytesByKey[entry.gridKey] = entry.bytesUsed.coerceAtLeast(0L)
        }
        val inactiveGridKeys = LinkedHashSet<String>(inactiveDiskBytesByKey.keys)
        for (gridKey in perGridExternalBytes.keys) {
            if (gridKey != snapshot.activeGridKey) {
                inactiveGridKeys.add(gridKey)
            }
        }
        val inactiveEntries = inactiveGridKeys
            .map { gridKey ->
                val diskBytes = inactiveDiskBytesByKey[gridKey] ?: 0L
                val totalBytes = (diskBytes + (perGridExternalBytes[gridKey] ?: 0L)).coerceAtLeast(0L)
                val reclaimable = (diskBytes + (perGridSingleClearReclaimableBytes[gridKey] ?: 0L)).coerceAtLeast(0L)
                val preserved = (perGridPreservedBytes[gridKey] ?: 0L).coerceAtLeast(0L)
                GridCacheSummary(
                    gridKey = gridKey,
                    bytesUsed = totalBytes,
                    isActive = false,
                    reclaimableBytes = reclaimable,
                    preservedBytes = preserved,
                )
            }
            .sortedWith(compareByDescending<GridCacheSummary> { it.bytesUsed }.thenBy { it.gridKey })
        val gridEntries = buildList(1 + inactiveEntries.size) {
            add(
                GridCacheSummary(
                    gridKey = snapshot.activeGridKey,
                    bytesUsed = activeGridBytes,
                    isActive = true,
                    reclaimableBytes = activeGridReclaimable,
                    preservedBytes = activeGridPreserved,
                ),
            )
            addAll(inactiveEntries)
        }
        val allGridsBytes = gridEntries.sumOf { it.bytesUsed }
        val allGridsReclaimable = (
            bucketTotalUsed +
                inactiveDiskBytesByKey.values.sum() +
                perGridAllClearReclaimableBytes.values.sum()
            ).coerceAtLeast(0L)
        val allGridsPreserved = gridEntries.sumOf { it.preservedBytes }
        val clearAllReclaimable = (allGridsReclaimable + sharedReclaimableTotal).coerceAtLeast(0L)
        val gridCount = ((if (activeGridBytes > 0L) 1 else 0) + inactiveEntries.size).coerceAtLeast(1)
        val freeDisk = queryFreeDiskBytes(snapshot.rootDir)
        val diskPressure = updateDiskPressureState(freeDisk, snapshot.policy.minFreeDiskBytes)
        return CacheOverview(
            totalBytesUsed = activeGridBytes,
            totalLimitBytes = snapshot.totalLimitBytes,
            freeDiskBytes = freeDisk,
            externalLocation = snapshot.externalLocation,
            rootPath = snapshot.rootDir.absolutePath,
            buckets = buckets,
            minFreeDiskBytes = snapshot.policy.minFreeDiskBytes,
            autoPurgeEnabled = snapshot.policy.autoPurgeEnabled,
            diskPressureActive = diskPressure,
            totalAutoPurgedFiles = snapshot.totalAutoPurgedFiles,
            totalAutoPurgedBytes = snapshot.totalAutoPurgedBytes,
            lastAutoPurgeMs = snapshot.lastAutoPurgeMs,
            lastPurgeReason = snapshot.lastPurgeReason,
            activeGridKey = snapshot.activeGridKey,
            allGridsBytesUsed = allGridsBytes,
            cachedGridCount = gridCount,
            gridEntries = gridEntries,
            externalContributorBytes = totalContributorBytes,
            externalContributorsTotalBytes = contributorsTotal,
            activeGridBytesUsed = activeGridBytes,
            sharedExternalBytesUsed = sharedExternalTotal,
            sharedExternalContributorBytes = sharedContributorBytes,
            activeGridReclaimableBytes = activeGridReclaimable,
            activeGridPreservedBytes = activeGridPreserved,
            allGridsReclaimableBytes = allGridsReclaimable,
            allGridsPreservedBytes = allGridsPreserved,
            sharedReclaimableExternalBytes = sharedReclaimableTotal,
            sharedPreservedExternalBytes = sharedPreservedTotal,
            clearAllReclaimableBytes = clearAllReclaimable,
        )
    }

    /**
     * Evaluate disk space headroom, global cache high-water threshold, and max asset age,
     * automatically purging the oldest assets in avatar-preserving priority order when any
     * threshold is crossed.
     *
     * Eviction order preserves avatar-critical caches (`GLTF_ASSETS` and `TEXTURES`) longest,
     * reclaiming `DOWNLOADS`, `SOUNDS`, and older `MESHES_ASSETS` first.
     */
    fun autoPurgeIfNeeded(
        nowMs: Long = System.currentTimeMillis(),
        forceSweep: Boolean = false,
    ): AutoPurgeSummary = synchronized(purgeLock) {
        val (currentPolicy, initialRootDir) = synchronized(lock) { policy to rootDir }
        val freeDisk = queryFreeDiskBytes(initialRootDir)
        val diskPressure = updateDiskPressureState(freeDisk, currentPolicy.minFreeDiskBytes)
        if (!currentPolicy.autoPurgeEnabled && !forceSweep) {
            return AutoPurgeSummary(diskPressureActive = diskPressure)
        }

        var reclaimed = PurgeResult()
        var reason = PurgeReason.NONE

        // 1. Stale age sweep: evict untouched assets older than maxAssetAgeMs (inactive grids first, then active buckets).
        if (currentPolicy.maxAssetAgeMs > 0L) {
            val cutoff = nowMs - currentPolicy.maxAssetAgeMs
            if (cutoff > 0L) {
                reclaimed += purgeStaleInactiveGrids(cutoff)
                for ((_, cache) in allDiskCaches()) {
                    reclaimed += synchronized(mutationLock) { cache.purgeOlderThan(cutoff) }
                }
                if (reclaimed.filesRemoved > 0) {
                    reason = PurgeReason.STALE_AGE
                }
            }
        }

        // 2. Low free disk space threshold: reclaim enough bytes to restore minFreeDiskBytes + 15% buffer.
        val afterAgeRootDir = synchronized(lock) { rootDir }
        val afterAgeFreeDisk = queryFreeDiskBytes(afterAgeRootDir)
        val liveFreeDisk = maxOf(afterAgeFreeDisk, freeDisk + reclaimed.bytesFreed)
        if (currentPolicy.minFreeDiskBytes > 0L && liveFreeDisk < currentPolicy.minFreeDiskBytes) {
            val safetyHeadroom = safetyHeadroomBytes(currentPolicy.minFreeDiskBytes)
            val bytesNeeded = (currentPolicy.minFreeDiskBytes + safetyHeadroom - liveFreeDisk).coerceAtLeast(0L)
            val freedForDisk = reclaimBytesTiered(bytesNeeded)
            reclaimed += freedForDisk
            if (freedForDisk.filesRemoved > 0) {
                reason = PurgeReason.LOW_DISK_SPACE
            }
        }

        // 3. Global multi-grid cache budget high-water mark: when total usage across all grids reaches
        //    highWaterRatio (or forceSweep), trim oldest assets down to lowWaterRatio using the 3-tier pipeline.
        val currentTotalLimit = synchronized(lock) { totalLimitBytes }
        val totalUsedNow = allGridsTotalBytesUsed()
        val highWaterBytes = (currentTotalLimit.toDouble() * currentPolicy.highWaterRatio.toDouble()).roundToLong()
        val lowWaterBytes = (currentTotalLimit.toDouble() * currentPolicy.lowWaterRatio.toDouble()).roundToLong()
        if (currentTotalLimit > 0L && (totalUsedNow > highWaterBytes || (forceSweep && totalUsedNow > lowWaterBytes))) {
            val overflow = (totalUsedNow - lowWaterBytes).coerceAtLeast(0L)
            val freedForBudget = reclaimBytesTiered(overflow)
            reclaimed += freedForBudget
            if (freedForBudget.filesRemoved > 0 && reason != PurgeReason.LOW_DISK_SPACE) {
                reason = if (forceSweep && totalUsedNow <= highWaterBytes) {
                    PurgeReason.MANUAL_MAINTENANCE
                } else {
                    PurgeReason.CACHE_HIGH_WATER
                }
            }
        }

        val finalRootDir = synchronized(lock) {
            if (reclaimed.filesRemoved > 0) {
                totalAutoPurgedFiles += reclaimed.filesRemoved
                totalAutoPurgedBytes += reclaimed.bytesFreed
                lastAutoPurgeMs = nowMs
                lastPurgeReason = reason
            }
            rootDir
        }

        val finalFree = maxOf(queryFreeDiskBytes(finalRootDir), freeDisk + reclaimed.bytesFreed)
        val finalPressure = updateDiskPressureState(finalFree, currentPolicy.minFreeDiskBytes)
        AutoPurgeSummary(
            filesRemoved = reclaimed.filesRemoved,
            bytesFreed = reclaimed.bytesFreed,
            reason = reason,
            timestampMs = if (reclaimed.filesRemoved > 0) nowMs else 0L,
            diskPressureActive = finalPressure,
        )
    }

    private fun safetyHeadroomBytes(minFreeDiskBytes: Long): Long = (minFreeDiskBytes / 6L).coerceAtMost(128L * BYTES_PER_MIB)

    private fun updateDiskPressureState(freeDiskBytes: Long, minFreeDiskBytes: Long): Boolean = synchronized(lock) {
        val next = if (minFreeDiskBytes <= 0L) {
            false
        } else if (diskPressureState) {
            freeDiskBytes < minFreeDiskBytes + safetyHeadroomBytes(minFreeDiskBytes)
        } else {
            freeDiskBytes < minFreeDiskBytes
        }
        diskPressureState = next
        next
    }

    /** Enforces each bucket's allocated share of [totalLimitBytes] and trims global multi-grid overflow. */
    fun enforceGlobalBudget() {
        synchronized(purgeLock) {
            val (limits, currentTotalLimit) = synchronized(lock) {
                computeBucketLimitsLocked() to totalLimitBytes
            }
            applyBucketLimits(limits)
            val overflow = (allGridsTotalBytesUsed() - currentTotalLimit).coerceAtLeast(0L)
            if (overflow <= 0L) return
            val _ = reclaimBytesTiered(overflow)
        }
    }

    private fun reclaimBytesTiered(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        var remaining = bytesToFree
        var total = PurgeResult()

        // Tier 1: Reclaim oldest assets from inactive grids in (CacheBucket.purgePriority, lastModified) order
        // (treating auxiliary journaled dirs as atomic units) before touching the active grid.
        val tier1 = purgeInactiveGrids(remaining)
        total += tier1
        remaining = (remaining - tier1.bytesFreed).coerceAtLeast(0L)

        // Tier 2a: Reclaim from non-bucket external storage contributors (inactive WebView profiles,
        // unused ML Kit translation packs) in contributor purgePriority order, off lock.
        if (remaining > 0L) {
            val tier2a = reclaimExternalStorageContributors(remaining)
            total += tier2a
            remaining = (remaining - tier2a.bytesFreed).coerceAtLeast(0L)
        }

        // Tier 2b: Reclaim from active-grid external caches (downloads_http, downloads_coil, streaming)
        // in CacheBucket.purgePriority order.
        if (remaining > 0L) {
            val tier2 = reclaimExternalBuckets(remaining)
            total += tier2
            remaining = (remaining - tier2.bytesFreed).coerceAtLeast(0L)
        }

        // Tier 3: Reclaim from active-grid managed DiskByteCache buckets only when Tier 1 and Tier 2
        // cannot satisfy the target byte reduction.
        if (remaining > 0L) {
            total += purgeOldestAcrossBuckets(remaining)
        }
        return total
    }

    private fun reclaimExternalStorageContributors(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L || externalStorageContributors.isEmpty()) return PurgeResult()
        var remaining = bytesToFree
        var total = PurgeResult()
        for (contributor in externalStorageContributors.sortedBy { it.purgePriority }) {
            if (remaining <= 0L) break
            val res = runCatching { contributor.reclaimer(remaining) }.getOrDefault(PurgeResult())
            if (res.filesRemoved > 0 || res.bytesFreed > 0L) {
                total += res
                remaining = (remaining - res.bytesFreed).coerceAtLeast(0L)
            }
        }
        return total
    }

    private fun externalContributorsBytesUsedOffLock(): Long {
        if (externalStorageContributors.isEmpty()) return 0L
        var sum = 0L
        for (contributor in externalStorageContributors) {
            val contributorSnapshot = runCatching { contributor.readSnapshot() }
                .getOrDefault(ExternalStorageSnapshot())
            sum += contributorSnapshot.sharedBytes.coerceAtLeast(0L)
            for (bytes in contributorSnapshot.perGridBytes.values) {
                sum += bytes.coerceAtLeast(0L)
            }
        }
        return sum
    }

    private fun reclaimExternalBuckets(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        var remaining = bytesToFree
        var total = PurgeResult()
        for (bucket in CacheBucket.entries.sortedBy { it.purgePriority }) {
            if (remaining <= 0L) break
            val res = synchronized(mutationLock) {
                runCatching { externalReclaimer(bucket, remaining) }.getOrDefault(PurgeResult())
            }
            if (res.filesRemoved > 0 || res.bytesFreed > 0L) {
                total += res
                remaining = (remaining - res.bytesFreed).coerceAtLeast(0L)
            }
        }
        return total
    }

    private fun purgeStaleInactiveGrids(cutoffEpochMs: Long): PurgeResult {
        if (cutoffEpochMs <= 0L) return PurgeResult()
        val (gridsRoot, currentActiveKey) = synchronized(lock) {
            File(baseRootDir, GRIDS_DIR_NAME) to activeGridKey
        }
        val units = collectInactiveEvictionUnits(gridsRoot, currentActiveKey)
        if (units.isEmpty()) return PurgeResult()

        var total = PurgeResult()
        val skippedGrids = HashSet<String>()
        val touchedGrids = LinkedHashMap<String, File>()
        for (unit in units) {
            if (unit.lastModifiedMs >= cutoffEpochMs) continue
            val deleted = deleteInactiveUnit(unit, gridsRoot, skippedGrids)
            if (deleted.filesRemoved > 0) {
                total += deleted
                touchedGrids[unit.gridKey] = unit.gridDir
            }
        }
        if (touchedGrids.isNotEmpty()) {
            cleanupEmptyInactiveGridDirs(touchedGrids, gridsRoot, skippedGrids)
            synchronized(lock) {
                invalidateInactiveGridSummaryLocked()
            }
        }
        return total
    }

    private fun purgeInactiveGrids(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val (gridsRoot, currentActiveKey) = synchronized(lock) {
            File(baseRootDir, GRIDS_DIR_NAME) to activeGridKey
        }
        val units = collectInactiveEvictionUnits(gridsRoot, currentActiveKey)
        if (units.isEmpty()) return PurgeResult()

        val ordered = units.sortedWith(
            compareBy<InactiveEvictionUnit>({ it.purgePriority }, { it.lastModifiedMs }, { it.target.path }),
        )
        var remaining = bytesToFree
        var total = PurgeResult()
        val skippedGrids = HashSet<String>()
        val touchedGrids = LinkedHashMap<String, File>()
        for (unit in ordered) {
            if (remaining <= 0L) break
            val deleted = deleteInactiveUnit(unit, gridsRoot, skippedGrids)
            if (deleted.filesRemoved > 0) {
                total += deleted
                touchedGrids[unit.gridKey] = unit.gridDir
                remaining = (remaining - deleted.bytesFreed).coerceAtLeast(0L)
            }
        }
        if (touchedGrids.isNotEmpty()) {
            cleanupEmptyInactiveGridDirs(touchedGrids, gridsRoot, skippedGrids)
            synchronized(lock) {
                invalidateInactiveGridSummaryLocked()
            }
        }
        return total
    }

    private fun isGridStillInactive(gridKey: String, expectedGridsRoot: File): Boolean = synchronized(lock) {
        activeGridKey != gridKey && File(baseRootDir, GRIDS_DIR_NAME).absolutePath == expectedGridsRoot.absolutePath
    }

    private fun collectInactiveEvictionUnits(gridsRoot: File, currentActiveKey: String): List<InactiveEvictionUnit> {
        val gridDirs = gridsRoot.listFiles() ?: return emptyList()
        val units = ArrayList<InactiveEvictionUnit>()
        for (gridDir in gridDirs) {
            if (!gridDir.isDirectory || gridDir.name == currentActiveKey) continue
            val gridKey = gridDir.name
            val children = gridDir.listFiles() ?: continue
            for (child in children) {
                val atomicPriority = ATOMIC_AUXILIARY_DIRS[child.name]
                if (child.isDirectory && atomicPriority != null) {
                    var fileCount = 0
                    var totalBytes = 0L
                    var newestMtime = Long.MIN_VALUE
                    child.walkTopDown().forEach { f ->
                        if (f.isFile) {
                            fileCount++
                            totalBytes += f.length().coerceAtLeast(0L)
                            val mtime = f.lastModified()
                            if (mtime > newestMtime) newestMtime = mtime
                        }
                    }
                    if (fileCount > 0) {
                        units += InactiveEvictionUnit(
                            gridKey = gridKey,
                            gridDir = gridDir,
                            target = child,
                            isAtomicDir = true,
                            purgePriority = atomicPriority,
                            lastModifiedMs = newestMtime,
                            sizeBytes = totalBytes,
                            fileCount = fileCount,
                        )
                    }
                } else if (child.isDirectory) {
                    val priority = MANAGED_INACTIVE_DIRS[child.name] ?: UNKNOWN_INACTIVE_PURGE_PRIORITY
                    child.walkTopDown().forEach { f ->
                        if (f.isFile) {
                            units += InactiveEvictionUnit(
                                gridKey = gridKey,
                                gridDir = gridDir,
                                target = f,
                                isAtomicDir = false,
                                purgePriority = priority,
                                lastModifiedMs = f.lastModified(),
                                sizeBytes = f.length().coerceAtLeast(0L),
                                fileCount = 1,
                            )
                        }
                    }
                } else if (child.isFile) {
                    units += InactiveEvictionUnit(
                        gridKey = gridKey,
                        gridDir = gridDir,
                        target = child,
                        isAtomicDir = false,
                        purgePriority = UNKNOWN_INACTIVE_PURGE_PRIORITY,
                        lastModifiedMs = child.lastModified(),
                        sizeBytes = child.length().coerceAtLeast(0L),
                        fileCount = 1,
                    )
                }
            }
        }
        return units
    }

    private fun deleteInactiveUnit(
        unit: InactiveEvictionUnit,
        gridsRoot: File,
        skippedGrids: MutableSet<String>,
    ): PurgeResult {
        if (unit.gridKey in skippedGrids) return PurgeResult()
        beforeInactiveGridDeleteHook?.invoke(unit.gridKey, unit.target)
        return synchronized(mutationLock) {
            if (!isGridStillInactive(unit.gridKey, gridsRoot)) {
                skippedGrids.add(unit.gridKey)
                return@synchronized PurgeResult()
            }
            if (unit.isAtomicDir && unit.target.name == CacheBucket.STREAMING.dirName) {
                notifyStreamingDirDeleted(unit.target)
            }
            val deleted = if (unit.isAtomicDir) {
                runCatching { unit.target.deleteRecursively() }.getOrDefault(false) || !unit.target.exists()
            } else {
                runCatching { unit.target.delete() }.getOrDefault(false)
            }
            if (deleted) {
                PurgeResult(filesRemoved = unit.fileCount, bytesFreed = unit.sizeBytes)
            } else {
                PurgeResult()
            }
        }
    }

    private fun cleanupEmptyInactiveGridDirs(
        touchedGrids: Map<String, File>,
        gridsRoot: File,
        skippedGrids: Set<String>,
    ) {
        for ((gridKey, gridDir) in touchedGrids) {
            if (gridKey in skippedGrids) continue
            synchronized(mutationLock) {
                if (!gridDir.exists() || !isGridStillInactive(gridKey, gridsRoot)) return@synchronized
                gridDir.walkBottomUp().forEach { dir ->
                    if (!dir.isDirectory) return@forEach
                    val entries = dir.listFiles()
                    if (entries != null && entries.isEmpty() && isGridStillInactive(gridKey, gridsRoot)) {
                        val _ = runCatching { dir.delete() }
                    }
                }
            }
        }
    }

    private fun purgeOldestAcrossBuckets(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        var remaining = bytesToFree
        var total = PurgeResult()
        // Reclaim lower-priority buckets (downloads, sounds) first, protecting hot avatar glTF & textures longest.
        val ordered = allDiskCaches().sortedBy { it.first.purgePriority }
        for ((_, cache) in ordered) {
            if (remaining <= 0L) break
            val res = synchronized(mutationLock) {
                val used = cache.bytesUsed()
                if (used <= 0L) return@synchronized PurgeResult()
                val take = minOf(used, remaining)
                cache.evictOldest(take)
            }
            total += res
            remaining = (remaining - res.bytesFreed).coerceAtLeast(0L)
        }
        return total
    }

    private fun totalBytesUsedOffLock(): Long = CacheBucket.entries.sumOf { b ->
        val diskUsed = diskCacheFor(b)?.bytesUsed() ?: 0L
        val ext = externalBytesProvider(b).coerceAtLeast(0L)
        diskUsed + ext
    }

    private fun gridDirectoryLocked(sanitizedKey: String): File = File(File(baseRootDir, GRIDS_DIR_NAME), sanitizedKey)

    private data class InactiveScanRequest(
        val gridsRoot: File,
        val activeGridKey: String,
        val topologyGeneration: Long,
        val cachedSummary: InactiveGridSummary?,
    )

    private fun invalidateInactiveGridSummaryLocked() {
        gridTopologyGeneration++
        cachedInactiveGridSummary = null
    }

    private fun resolveInactiveGridSummary(
        gridsRoot: File,
        currentActiveGridKey: String,
        topologyGeneration: Long,
        cachedSummary: InactiveGridSummary?,
    ): InactiveGridSummary {
        if (cachedSummary != null) return cachedSummary
        val scanned = scanInactiveGrids(gridsRoot, currentActiveGridKey)
        synchronized(lock) {
            if (gridTopologyGeneration == topologyGeneration) {
                cachedInactiveGridSummary = scanned
            }
        }
        return scanned
    }

    private fun scanInactiveGrids(gridsRoot: File, currentActiveGridKey: String): InactiveGridSummary {
        val children = gridsRoot.listFiles() ?: return InactiveGridSummary(bytesUsed = 0L, populatedCount = 0)
        var totalBytes = 0L
        val entries = mutableListOf<GridCacheSummary>()
        val sizeProvider = inactiveGridDirectorySizeProvider
        for (child in children) {
            if (!child.isDirectory || child.name == currentActiveGridKey) continue
            val size = sizeProvider(child).coerceAtLeast(0L)
            if (size > 0L) {
                totalBytes += size
                entries += GridCacheSummary(
                    gridKey = child.name,
                    bytesUsed = size,
                    isActive = false,
                )
            }
        }
        entries.sortWith(compareByDescending<GridCacheSummary> { it.bytesUsed }.thenBy { it.gridKey })
        return InactiveGridSummary(
            bytesUsed = totalBytes,
            populatedCount = entries.size,
            entries = entries,
        )
    }

    private fun deleteTreeChecked(target: File): Boolean = try {
        deleteTreeAction(target) || !target.exists()
    } catch (_: Exception) {
        false
    }

    private fun clearActiveGridBucketsOffLock() {
        val errors = mutableListOf<String>()
        for ((bucket, cache) in allDiskCaches()) {
            try {
                cache.clear()
            } catch (e: IOException) {
                errors += e.message ?: "Failed to clear ${bucket.label} cache"
            }
        }
        for (b in CacheBucket.entries) {
            try {
                externalClearer(b)
            } catch (e: Exception) {
                errors += e.message?.takeIf { it.isNotBlank() } ?: "Failed to clear external ${b.label} cache"
            }
        }
        val limits = synchronized(lock) { computeBucketLimitsLocked() }
        applyBucketLimits(limits)
        if (errors.isNotEmpty()) {
            throw IOException("Failed to clear ${errors.size} cache bucket(s): ${errors.first()}")
        }
    }

    private fun cleanupLegacyUnnamespacedOffLock(baseRoot: File): Int {
        var failures = 0
        for (name in LEGACY_UNNAMESPACED_DIRS) {
            val legacy = File(baseRoot, name)
            if (legacy.exists()) {
                if (name == CacheBucket.STREAMING.dirName) {
                    notifyStreamingDirDeleted(legacy)
                }
                if (!deleteTreeChecked(legacy)) {
                    failures++
                }
            }
        }
        return failures
    }

    private fun notifyStreamingDirsUnderBaseRoot(baseRoot: File) {
        val gridsRoot = File(baseRoot, GRIDS_DIR_NAME)
        gridsRoot.listFiles()?.forEach { gridDir ->
            if (gridDir.isDirectory) {
                notifyStreamingDirDeleted(File(gridDir, CacheBucket.STREAMING.dirName))
            }
        }
        notifyStreamingDirDeleted(File(baseRoot, CacheBucket.STREAMING.dirName))
    }

    private fun notifyStreamingDirDeleted(dir: File) {
        if (dir.isDirectory) {
            val _ = runCatching { onStreamingDirDeleted(dir) }
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length().coerceAtLeast(0L)
        }
        return total
    }

    private fun queryFreeDiskBytes(targetDir: File): Long = runCatching { freeSpaceProvider(targetDir).coerceAtLeast(0L) }.getOrDefault(0L)

    private fun computeBucketLimitsLocked(): BucketLimits = BucketLimits(
        sounds = bucketLimitBytesLocked(CacheBucket.SOUNDS),
        textures = bucketLimitBytesLocked(CacheBucket.TEXTURES),
        meshesAssets = bucketLimitBytesLocked(CacheBucket.MESHES_ASSETS),
        gltfAssets = bucketLimitBytesLocked(CacheBucket.GLTF_ASSETS),
        downloads = downloadsDiskLimitBytesLocked(),
    )

    private fun applyBucketLimits(limits: BucketLimits) {
        sounds.setMaxBytes(limits.sounds)
        textures.setMaxBytes(limits.textures)
        meshesAssets.setMaxBytes(limits.meshesAssets)
        gltfAssets.setMaxBytes(limits.gltfAssets)
        downloads.setMaxBytes(limits.downloads)
    }

    /**
     * Reserve non-overlapping thirds of [CacheBucket.DOWNLOADS] for [downloads], `downloads_http`,
     * and `downloads_coil` so their combined cap equals 100% of the DOWNLOADS bucket budget.
     */
    private fun downloadsDiskLimitBytesLocked(): Long {
        val totalDownloads = bucketLimitBytesLocked(CacheBucket.DOWNLOADS)
        if (totalDownloads <= 0L) return 0L
        val externalShare = totalDownloads / 3L
        return (totalDownloads - (externalShare * 2L)).coerceAtLeast(0L)
    }

    private fun bucketLimitBytesLocked(bucket: CacheBucket): Long {
        if (bucketEnabled[bucket] == false || totalLimitBytes <= 0L) return 0L
        val activeWeight = CacheBucket.entries
            .filter { bucketEnabled[it] != false }
            .sumOf { it.weight.toDouble() }
        if (activeWeight <= 0.0) return 0L
        return ((totalLimitBytes.toDouble() * bucket.weight.toDouble()) / activeWeight)
            .roundToLong()
            .coerceIn(0L, totalLimitBytes)
    }

    private fun diskCacheFor(bucket: CacheBucket): DiskByteCache? = when (bucket) {
        CacheBucket.SOUNDS -> sounds
        CacheBucket.TEXTURES -> textures
        CacheBucket.MESHES_ASSETS -> meshesAssets
        CacheBucket.GLTF_ASSETS -> gltfAssets
        CacheBucket.DOWNLOADS -> downloads
        CacheBucket.STREAMING -> null
    }

    companion object {
        const val GRIDS_DIR_NAME: String = "grids"
        const val CONTRIBUTOR_WEBVIEW_PROFILES: String = "webview_profiles"
        const val CONTRIBUTOR_TRANSLATION_MODELS: String = "translation_models"
        const val CONTRIBUTOR_FILAMAT_CACHE: String = "filamat_cache"
        const val CONTRIBUTOR_OUTFIT_LOOKBOOK: String = "outfit_lookbook"
        const val CONTRIBUTOR_BUG_REPORTS: String = "bug_reports"
        const val CONTRIBUTOR_CHAT_LOGS: String = "chat_logs"
        const val CONTRIBUTOR_APPSEARCH_INDEX: String = "appsearch_index"
        const val CONTRIBUTOR_NOTECARD_DRAFTS: String = "notecard_drafts"
        private const val UNKNOWN_INACTIVE_PURGE_PRIORITY: Int = 6
        private val MANAGED_INACTIVE_DIRS: Map<String, Int> = mapOf(
            CacheBucket.DOWNLOADS.dirName to CacheBucket.DOWNLOADS.purgePriority,
            CacheBucket.SOUNDS.dirName to CacheBucket.SOUNDS.purgePriority,
            "sound_stage" to CacheBucket.SOUNDS.purgePriority,
            CacheBucket.MESHES_ASSETS.dirName to CacheBucket.MESHES_ASSETS.purgePriority,
            CacheBucket.TEXTURES.dirName to CacheBucket.TEXTURES.purgePriority,
            CacheBucket.GLTF_ASSETS.dirName to CacheBucket.GLTF_ASSETS.purgePriority,
        )
        private val ATOMIC_AUXILIARY_DIRS: Map<String, Int> = mapOf(
            CacheBucket.STREAMING.dirName to CacheBucket.STREAMING.purgePriority,
            "downloads_http" to CacheBucket.DOWNLOADS.purgePriority,
            "downloads_coil" to CacheBucket.DOWNLOADS.purgePriority,
        )
        private val LEGACY_UNNAMESPACED_DIRS: List<String> = listOf(
            CacheBucket.SOUNDS.dirName,
            CacheBucket.STREAMING.dirName,
            CacheBucket.TEXTURES.dirName,
            CacheBucket.MESHES_ASSETS.dirName,
            CacheBucket.GLTF_ASSETS.dirName,
            CacheBucket.DOWNLOADS.dirName,
            "downloads_http",
            "downloads_coil",
            "sound_stage",
        )
        const val BYTES_PER_MIB: Long = 1024L * 1024L
        const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L
        const val MIN_TOTAL_CACHE_MB: Int = 256
        const val DEFAULT_TOTAL_CACHE_MB: Int = 2048 // 2 GiB
        const val MAX_TOTAL_CACHE_MB: Int = 100 * 1024 // 100 GiB = 102,400 MiB
        const val MAX_TOTAL_CACHE_BYTES: Long = 100L * BYTES_PER_GIB // 107,374,182,400 bytes

        fun formatBytes(
            bytes: Long,
            locale: Locale = Locale.getDefault(),
        ): String {
            val v = bytes.coerceAtLeast(0L)
            return when {
                v >= BYTES_PER_GIB -> String.format(locale, "%.2f GB", v.toDouble() / BYTES_PER_GIB.toDouble())
                v >= BYTES_PER_MIB -> String.format(locale, "%.1f MB", v.toDouble() / BYTES_PER_MIB.toDouble())
                v >= 1024L -> String.format(locale, "%.0f KB", v.toDouble() / 1024.0)
                else -> String.format(locale, "%d B", v)
            }
        }

        fun formatMbBudget(
            mb: Int,
            locale: Locale = Locale.getDefault(),
        ): String = when {
            mb >= 1024 && mb % 1024 == 0 -> String.format(locale, "%d GB", mb / 1024)
            mb >= 1024 -> String.format(locale, "%.1f GB", mb / 1024.0)
            else -> String.format(locale, "%d MB", mb)
        }
    }
}
