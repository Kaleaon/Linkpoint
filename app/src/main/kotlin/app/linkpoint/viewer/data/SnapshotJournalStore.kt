package app.linkpoint.viewer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.graphics.scale
import androidx.core.net.toUri
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.viewer.BoundedBitmapDecoder
import app.linkpoint.viewer.world.SavedMediaStoreSnapshot
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Persisted local travel-journal record for a snapshot saved to `Pictures/Linkpoint`.
 *
 * When [SnapshotMetadata.includeLocation] was `false` at capture time, all location fields
 * ([regionName], [parcelName], [x], [y], [z], [gridX], [gridY], [slurl]) are strictly `null`.
 */
data class SnapshotJournalEntry(
    val id: UUID,
    val contentUri: String,
    val fileName: String,
    val format: String,
    val is360Panorama: Boolean,
    val capturedAtEpochMs: Long,
    val regionName: String? = null,
    val parcelName: String? = null,
    val x: Int? = null,
    val y: Int? = null,
    val z: Int? = null,
    val gridX: Int? = null,
    val gridY: Int? = null,
    val slurl: String? = null,
    val hasThumbnail: Boolean = false,
) {
    /** True when this entry has both region grid coordinates and a region name for World Map pins. */
    val isGeoTagged: Boolean
        get() = gridX != null && gridY != null && !regionName.isNullOrBlank()

    /** True when this entry has at least a region name and SLURL for offline teleport handoff. */
    val hasTeleportLocation: Boolean
        get() = !regionName.isNullOrBlank() && !slurl.isNullOrBlank()
}

/**
 * Dependency-free pipe-delimited codec for persisting [SnapshotJournalEntry] lists in
 * `<rootDir>/<accountScope>/journal.tsv`.
 */
object SnapshotJournalCodec {
    private const val HEADER_V1 = "v1"

    private fun esc(s: String): String = s.replace("\\", "\\\\")
        .replace("|", "\\p")
        .replace("\r", "")
        .replace("\n", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(entries: List<SnapshotJournalEntry>): String {
        val sb = StringBuilder(entries.size * 128 + 8)
        sb.append(HEADER_V1).append('\n')
        for (e in entries) {
            sb.append(e.id).append('|')
                .append(esc(e.contentUri)).append('|')
                .append(esc(e.fileName)).append('|')
                .append(esc(e.format)).append('|')
                .append(if (e.is360Panorama) "1" else "0").append('|')
                .append(e.capturedAtEpochMs).append('|')
                .append(esc(e.regionName.orEmpty())).append('|')
                .append(esc(e.parcelName.orEmpty())).append('|')
                .append(e.x?.toString().orEmpty()).append('|')
                .append(e.y?.toString().orEmpty()).append('|')
                .append(e.z?.toString().orEmpty()).append('|')
                .append(e.gridX?.toString().orEmpty()).append('|')
                .append(e.gridY?.toString().orEmpty()).append('|')
                .append(esc(e.slurl.orEmpty()))
                .append('\n')
        }
        return sb.toString()
    }

    fun decode(raw: String?): List<SnapshotJournalEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<SnapshotJournalEntry>()
        val seen = HashSet<UUID>()
        for (line in raw.lineSequence()) {
            if (line.isBlank() || line == HEADER_V1) continue
            val parts = line.split('|')
            if (parts.size < 14) continue
            val id = runCatching { UUID.fromString(parts[0].trim()) }.getOrNull() ?: continue
            if (!seen.add(id)) continue
            val contentUri = unesc(parts[1]).trim()
            val fileName = unesc(parts[2]).trim()
            if (fileName.isEmpty()) continue
            val format = unesc(parts[3]).trim().ifEmpty { SnapshotFormat.JPEG.name }
            val is360 = parts[4].trim() == "1"
            val capturedAt = parts[5].trim().toLongOrNull() ?: 0L
            val regionName = unesc(parts[6]).trim().takeIf { it.isNotEmpty() }
            val parcelName = unesc(parts[7]).trim().takeIf { it.isNotEmpty() }
            val x = parts[8].trim().toIntOrNull()
            val y = parts[9].trim().toIntOrNull()
            val z = parts[10].trim().toIntOrNull()
            val gridX = parts[11].trim().toIntOrNull()
            val gridY = parts[12].trim().toIntOrNull()
            val slurl = unesc(parts[13]).trim().takeIf { it.isNotEmpty() }
            out += SnapshotJournalEntry(
                id = id,
                contentUri = contentUri,
                fileName = fileName,
                format = format,
                is360Panorama = is360,
                capturedAtEpochMs = capturedAt,
                regionName = regionName,
                parcelName = parcelName,
                x = x,
                y = y,
                z = z,
                gridX = gridX,
                gridY = gridY,
                slurl = slurl,
            )
        }
        return out
    }
}

/**
 * Per-account local travel journal store for snapshots saved to `Pictures/Linkpoint`.
 *
 * Disk layout:
 * - `<rootDir>/<sanitizedAccountScope>/journal.tsv` (compact index)
 * - `<rootDir>/<sanitizedAccountScope>/thumbs/<entryId>.webp` (compact WebP thumbnails)
 *
 * Every read, write, and cleanup operation is scoped by a canonical account key produced via
 * [Prefs.canonicalAccountScope], guaranteeing strict multi-account and multi-grid isolation
 * without requiring `READ_MEDIA_IMAGES` or `READ_EXTERNAL_STORAGE`.
 */
class SnapshotJournalStore(
    private val rootDir: File,
    maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    maxEntriesPerAccount: Int = DEFAULT_MAX_ENTRIES_PER_ACCOUNT,
) {
    private val lock = Any()
    private val _revision = MutableStateFlow(0L)

    /** Monotonically incremented whenever any account journal changes on disk. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    @Volatile
    private var effectiveMaxTotalBytes: Long = maxTotalBytes.coerceAtLeast(0L)

    @Volatile
    private var effectiveMaxEntriesPerAccount: Int = maxEntriesPerAccount.coerceAtLeast(1)

    internal val maxTotalBytes: Long get() = effectiveMaxTotalBytes
    internal val maxEntriesPerAccount: Int get() = effectiveMaxEntriesPerAccount

    fun accountDirectory(accountScope: String): File = File(rootDir, sanitizeScope(accountScope))

    fun indexFile(accountScope: String): File = File(accountDirectory(accountScope), INDEX_FILE_NAME)

    fun thumbnailsDirectory(accountScope: String): File = File(accountDirectory(accountScope), THUMBS_DIR_NAME)

    fun thumbnailFile(accountScope: String, entryId: UUID): File = File(thumbnailsDirectory(accountScope), "$entryId.webp")

    /**
     * Records a saved snapshot for [accountScope], encoding a compact WebP thumbnail from
     * [thumbnailBitmap] when provided and strictly omitting all location metadata when
     * [SnapshotMetadata.includeLocation] is `false`.
     */
    fun recordSnapshot(
        accountScope: String,
        saved: SavedMediaStoreSnapshot,
        format: SnapshotFormat,
        is360Panorama: Boolean,
        metadata: SnapshotMetadata?,
        thumbnailBitmap: Bitmap? = null,
        entryId: UUID = UUID.randomUUID(),
    ): SnapshotJournalEntry {
        val webpBytes = thumbnailBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.let { bmp ->
            val scaled = downscaleThumbnail(bmp)
            try {
                encodeWebp(scaled)
            } finally {
                if (scaled !== bmp && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        }
        return recordSnapshotWithThumbnailBytes(
            accountScope = accountScope,
            saved = saved,
            format = format,
            is360Panorama = is360Panorama,
            metadata = metadata,
            thumbnailWebpBytes = webpBytes,
            entryId = entryId,
        )
    }

    /**
     * Records a saved snapshot by decoding a downsampled thumbnail from [encodedImageBytes]
     * (used by [app.linkpoint.viewer.world.SnapshotCapture.save2dSnapshot]).
     */
    fun recordSnapshotFromEncodedBytes(
        accountScope: String,
        saved: SavedMediaStoreSnapshot,
        format: SnapshotFormat,
        is360Panorama: Boolean,
        metadata: SnapshotMetadata?,
        encodedImageBytes: ByteArray,
        entryId: UUID = UUID.randomUUID(),
    ): SnapshotJournalEntry {
        val decoded = decodeDownsampledBitmap(encodedImageBytes)
        return try {
            recordSnapshot(
                accountScope = accountScope,
                saved = saved,
                format = format,
                is360Panorama = is360Panorama,
                metadata = metadata,
                thumbnailBitmap = decoded,
                entryId = entryId,
            )
        } finally {
            if (decoded != null && !decoded.isRecycled) {
                decoded.recycle()
            }
        }
    }

    internal fun recordSnapshotWithThumbnailBytes(
        accountScope: String,
        saved: SavedMediaStoreSnapshot,
        format: SnapshotFormat,
        is360Panorama: Boolean,
        metadata: SnapshotMetadata?,
        thumbnailWebpBytes: ByteArray?,
        entryId: UUID = UUID.randomUUID(),
    ): SnapshotJournalEntry {
        val scope = sanitizeScope(accountScope)
        val allowLocation = metadata?.includeLocation == true
        val entry = SnapshotJournalEntry(
            id = entryId,
            contentUri = saved.contentUri.toString(),
            fileName = saved.fileName,
            format = format.name,
            is360Panorama = is360Panorama,
            capturedAtEpochMs = metadata?.capturedAt?.toEpochMilli() ?: System.currentTimeMillis(),
            regionName = if (allowLocation) metadata.effectiveRegionName() else null,
            parcelName = if (allowLocation) metadata.effectiveParcelName() else null,
            x = if (allowLocation) metadata.effectiveX() else null,
            y = if (allowLocation) metadata.effectiveY() else null,
            z = if (allowLocation) metadata.effectiveZ() else null,
            gridX = if (allowLocation) metadata.effectiveGridX() else null,
            gridY = if (allowLocation) metadata.effectiveGridY() else null,
            slurl = if (allowLocation) metadata.effectiveSlurl() else null,
            hasThumbnail = thumbnailWebpBytes != null && thumbnailWebpBytes.isNotEmpty(),
        )

        val storedEntry = synchronized(lock) {
            val accDir = File(rootDir, scope)
            val _ = accDir.mkdirs()
            var wroteThumb = false
            var writtenThumbFile: File? = null
            if (thumbnailWebpBytes != null && thumbnailWebpBytes.isNotEmpty()) {
                val thumbsDir = File(accDir, THUMBS_DIR_NAME)
                val _ = thumbsDir.mkdirs()
                val thumbFile = File(thumbsDir, "$entryId.webp")
                wroteThumb = writeAtomically(thumbFile, thumbnailWebpBytes)
                if (wroteThumb) {
                    writtenThumbFile = thumbFile
                }
            }
            val existing = readEntriesLocked(accDir)
            val merged = (listOf(entry.copy(hasThumbnail = wroteThumb)) + existing.filterNot { it.id == entryId })
                .sortedByDescending { it.capturedAtEpochMs }
            val cap = effectiveMaxEntriesPerAccount
            val kept = if (merged.size > cap) {
                val dropped = merged.drop(cap)
                for (old in dropped) {
                    val _ = runCatching { File(File(accDir, THUMBS_DIR_NAME), "${old.id}.webp").delete() }
                }
                merged.take(cap)
            } else {
                merged
            }
            writeEntriesLocked(accDir, kept)
            enforceByteBudgetLocked(protectedFile = writtenThumbFile)
            entry.copy(hasThumbnail = wroteThumb && File(File(accDir, THUMBS_DIR_NAME), "$entryId.webp").isFile)
        }
        _revision.value += 1L
        return storedEntry
    }

    /** Loads all journal entries for [accountScope], sorted newest-first. */
    fun loadEntries(accountScope: String): List<SnapshotJournalEntry> {
        val scope = sanitizeScope(accountScope)
        return synchronized(lock) {
            val accDir = File(rootDir, scope)
            val thumbsDir = File(accDir, THUMBS_DIR_NAME)
            val availableThumbs = thumbsDir.listFiles()
                ?.mapNotNull { file ->
                    if (file.isFile && file.name.endsWith(".webp", ignoreCase = true)) {
                        runCatching { UUID.fromString(file.name.dropLast(5)) }.getOrNull()
                    } else {
                        null
                    }
                }
                ?.toHashSet()
                .orEmpty()
            readEntriesLocked(accDir)
                .sortedByDescending { it.capturedAtEpochMs }
                .map { it.copy(hasThumbnail = it.id in availableThumbs) }
        }
    }

    /** Loads only geo-tagged journal entries (with region name and grid coordinates) for [accountScope]. */
    fun loadGeoTaggedEntries(accountScope: String): List<SnapshotJournalEntry> = loadEntries(accountScope).filter { it.isGeoTagged }

    /** Returns `true` if [accountScope] has at least one indexed snapshot journal entry. */
    fun hasAnyEntries(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        return synchronized(lock) {
            readEntriesLocked(File(rootDir, scope)).isNotEmpty()
        }
    }

    /** Decodes the cached WebP thumbnail bitmap for ([accountScope], [entryId]), or `null` if unavailable. */
    fun loadThumbnailBitmap(accountScope: String, entryId: UUID): Bitmap? {
        val file = thumbnailFile(accountScope, entryId)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    /** Removes a single journal entry and its cached thumbnail for [accountScope]. */
    fun removeEntry(accountScope: String, entryId: UUID): Boolean {
        val scope = sanitizeScope(accountScope)
        val removed = synchronized(lock) {
            val accDir = File(rootDir, scope)
            val existing = readEntriesLocked(accDir)
            val filtered = existing.filterNot { it.id == entryId }
            val thumbDeleted = runCatching { File(File(accDir, THUMBS_DIR_NAME), "$entryId.webp").delete() }.getOrDefault(false)
            val entryRemoved = filtered.size != existing.size
            if (entryRemoved) {
                if (filtered.isEmpty()) {
                    val _ = File(accDir, INDEX_FILE_NAME).delete()
                } else {
                    writeEntriesLocked(accDir, filtered)
                }
                pruneEmptyAccountDirLocked(accDir)
            }
            entryRemoved || thumbDeleted
        }
        if (removed) {
            _revision.value += 1L
        }
        return removed
    }

    /** Deletes all journal entries and cached thumbnails for [accountScope]. */
    fun clearAccount(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        val deleted = synchronized(lock) {
            val dir = File(rootDir, scope)
            if (dir.exists()) dir.deleteRecursively() else false
        }
        if (deleted) {
            _revision.value += 1L
        }
        return deleted
    }

    /**
     * Deletes all journal directories belonging to accounts on [gridScope] (matching either
     * `<safeGridScope>` or `<safeGridScope>_<accountHash>`).
     */
    fun clearGrid(gridScope: String): Int {
        val deleted = synchronized(lock) {
            val safeGrid = sanitizeScope(gridScope)
            val canonicalGrid = GridCacheKey.sanitize(gridScope)
            if (safeGrid.isEmpty() || !rootDir.isDirectory) return@synchronized 0
            val prefix = "${safeGrid}_"
            var count = 0
            rootDir.listFiles()?.forEach { child ->
                if (!child.isDirectory) return@forEach
                val parsedCanonical = ChatLogStore.parseCanonicalAccountScope(child.name)
                val matches = if (parsedCanonical != null) {
                    parsedCanonical.first == canonicalGrid
                } else {
                    child.name == safeGrid || child.name.startsWith(prefix) || GridCacheKey.sanitize(child.name) == canonicalGrid
                }
                if (matches && child.deleteRecursively()) {
                    count++
                }
            }
            count
        }
        if (deleted > 0) {
            _revision.value += 1L
        }
        return deleted
    }

    /** Deletes all journal directories across all grids under [rootDir]. */
    fun clearAllGrids(): Int {
        val deleted = synchronized(lock) {
            if (!rootDir.isDirectory) return@synchronized 0
            var count = 0
            rootDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.deleteRecursively()) {
                    count++
                }
            }
            count
        }
        if (deleted > 0) {
            _revision.value += 1L
        }
        return deleted
    }

    /** Total bytes currently occupied by journal indices and `.webp` thumbnails across all accounts. */
    fun totalBytesOnDisk(): Long = synchronized(lock) {
        collectAllFilesLocked().sumOf { it.sizeBytes }
    }

    /** Per-grid bytes currently occupied by journal files grouped by canonical grid key. */
    fun perGridBytesOnDisk(): Map<String, Long> = synchronized(lock) {
        if (!rootDir.isDirectory) return@synchronized emptyMap()
        val byGrid = LinkedHashMap<String, Long>()
        rootDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val bytes = collectFilesInAccountDirLocked(dir).sumOf { it.sizeBytes }
            if (bytes > 0L) {
                val gridKey = ChatLogStore.parseCanonicalAccountScope(dir.name)?.first
                    ?: GridCacheKey.sanitize(dir.name)
                byGrid[gridKey] = (byGrid[gridKey] ?: 0L) + bytes
            }
        }
        byGrid
    }

    /** Reclaims up to [bytesToFree] bytes of cached `.webp` thumbnails (oldest first), keeping index records intact. */
    fun reclaimBytes(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val result = synchronized(lock) {
            val candidates = collectAllThumbnailFilesLocked().sortedWith(EVICTION_COMPARATOR)
            var filesRemoved = 0
            var bytesFreed = 0L
            for (entry in candidates) {
                if (bytesFreed >= bytesToFree) break
                if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                    filesRemoved++
                    bytesFreed += entry.sizeBytes
                }
            }
            PurgeResult(filesRemoved = filesRemoved, bytesFreed = bytesFreed)
        }
        if (result.filesRemoved > 0) {
            _revision.value += 1L
        }
        return result
    }

    private data class DiskFileEntry(
        val file: File,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
    )

    private fun readEntriesLocked(accountDir: File): List<SnapshotJournalEntry> {
        val file = File(accountDir, INDEX_FILE_NAME)
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        return SnapshotJournalCodec.decode(raw)
    }

    private fun writeEntriesLocked(accountDir: File, entries: List<SnapshotJournalEntry>) {
        val _ = accountDir.mkdirs()
        val target = File(accountDir, INDEX_FILE_NAME)
        val encoded = SnapshotJournalCodec.encode(entries).toByteArray(Charsets.UTF_8)
        val _ = writeAtomically(target, encoded)
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        val _ = parent.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        return runCatching {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                val _ = tmp.delete()
            }
            true
        }.getOrElse {
            val _ = runCatching { tmp.delete() }
            false
        }
    }

    private fun collectFilesInAccountDirLocked(accountDir: File): List<DiskFileEntry> {
        if (!accountDir.isDirectory) return emptyList()
        val out = ArrayList<DiskFileEntry>()
        val idx = File(accountDir, INDEX_FILE_NAME)
        if (idx.isFile) {
            out += DiskFileEntry(idx, idx.length().coerceAtLeast(0L), idx.lastModified())
        }
        val thumbsDir = File(accountDir, THUMBS_DIR_NAME)
        thumbsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".webp", ignoreCase = true)) {
                out += DiskFileEntry(file, file.length().coerceAtLeast(0L), file.lastModified())
            }
        }
        return out
    }

    private fun collectAllFilesLocked(): List<DiskFileEntry> {
        if (!rootDir.isDirectory) return emptyList()
        val out = ArrayList<DiskFileEntry>()
        rootDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            out.addAll(collectFilesInAccountDirLocked(dir))
        }
        return out
    }

    private fun collectAllThumbnailFilesLocked(): List<DiskFileEntry> {
        if (!rootDir.isDirectory) return emptyList()
        val out = ArrayList<DiskFileEntry>()
        rootDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val thumbsDir = File(dir, THUMBS_DIR_NAME)
            thumbsDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".webp", ignoreCase = true)) {
                    out += DiskFileEntry(file, file.length().coerceAtLeast(0L), file.lastModified())
                }
            }
        }
        return out
    }

    private fun enforceByteBudgetLocked(protectedFile: File?) {
        val budget = effectiveMaxTotalBytes
        if (budget <= 0L || !rootDir.isDirectory) return
        val protectedPath = protectedFile?.let { f ->
            runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
        }
        val allThumbs = collectAllThumbnailFilesLocked()
        var totalBytes = allThumbs.sumOf { it.sizeBytes }
        if (totalBytes <= budget) return
        for (entry in allThumbs.sortedWith(EVICTION_COMPARATOR)) {
            if (totalBytes <= budget) break
            val entryPath = runCatching { entry.file.canonicalPath }.getOrElse { entry.file.absolutePath }
            if (protectedPath != null && entryPath == protectedPath) continue
            if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - entry.sizeBytes).coerceAtLeast(0L)
            }
        }
    }

    private fun pruneEmptyAccountDirLocked(accountDir: File) {
        val thumbsDir = File(accountDir, THUMBS_DIR_NAME)
        if (thumbsDir.isDirectory && thumbsDir.listFiles()?.isEmpty() == true) {
            val _ = thumbsDir.delete()
        }
        if (accountDir.isDirectory && accountDir.listFiles()?.isEmpty() == true) {
            val _ = accountDir.delete()
        }
    }

    companion object {
        const val INDEX_FILE_NAME = "journal.tsv"
        const val THUMBS_DIR_NAME = "thumbs"
        const val MAX_THUMB_EDGE_PX = 320
        const val THUMB_QUALITY = 78
        const val DEFAULT_MAX_ENTRIES_PER_ACCOUNT = 200
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 16L * 1024L * 1024L

        private val EVICTION_COMPARATOR = compareBy<DiskFileEntry> { it.lastModifiedMs }
            .thenBy { it.file.absolutePath }

        fun sanitizeScope(accountScope: String): String = ChatLogStore.sanitizeKey(accountScope)

        /**
         * Safely probes whether [contentUri] still resolves in [ContentResolver] without
         * requiring `READ_MEDIA_IMAGES` or crashing when the user deleted the photo from gallery.
         */
        fun isContentUriResolvable(context: Context, contentUri: String): Boolean {
            if (contentUri.isBlank()) return false
            val parsed: Uri = runCatching { contentUri.toUri() }.getOrNull() ?: return false
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }

        fun downscaleThumbnail(
            source: Bitmap,
            maxEdgePx: Int = MAX_THUMB_EDGE_PX,
        ): Bitmap {
            val srcW = source.width
            val srcH = source.height
            if (srcW <= 0 || srcH <= 0) return source
            if (srcW <= maxEdgePx && srcH <= maxEdgePx) return source
            val scale = min(maxEdgePx.toFloat() / srcW.toFloat(), maxEdgePx.toFloat() / srcH.toFloat())
            val dstW = (srcW * scale).roundToInt().coerceIn(1, maxEdgePx)
            val dstH = (srcH * scale).roundToInt().coerceIn(1, maxEdgePx)
            return source.scale(dstW, dstH)
        }

        fun encodeWebp(
            bitmap: Bitmap,
            quality: Int = THUMB_QUALITY,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val ok = bitmap.compress(format, quality.coerceIn(1, 100), out)
            return if (ok) out.toByteArray() else ByteArray(0)
        }

        private fun decodeDownsampledBitmap(imageBytes: ByteArray): Bitmap? {
            if (imageBytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val _ = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            val sampleSize = BoundedBitmapDecoder.computeInSampleSize(
                srcWidth = srcW,
                srcHeight = srcH,
                maxWidthPx = MAX_THUMB_EDGE_PX,
                maxHeightPx = MAX_THUMB_EDGE_PX,
                preserveMinimumResolution = true,
            )
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return runCatching { BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, opts) }.getOrNull()
        }
    }
}
