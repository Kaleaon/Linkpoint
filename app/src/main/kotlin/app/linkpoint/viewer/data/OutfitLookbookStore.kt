package app.linkpoint.viewer.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.graphics.scale
import app.linkpoint.core.model.InventoryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compact per-account outfit metadata persisted during connected sessions so offline lookbook
 * browsing can display readable outfit titles and item counts without live inventory access.
 */
data class CachedOutfitMetadata(
    val folderId: UUID,
    val name: String,
    val itemCount: Int? = null,
)

/**
 * Read-only offline lookbook entry combining cached outfit metadata, pinned status, and local
 * WebP thumbnail availability for a single account scope.
 */
data class OfflineOutfitEntry(
    val folderId: UUID,
    val name: String?,
    val itemCount: Int?,
    val isPinned: Boolean,
    val hasThumbnail: Boolean,
)

/** Dependency-free wire codec for persisting per-account [CachedOutfitMetadata] lists in [Prefs]. */
object CachedOutfitMetadataCodec {
    const val MAX_CACHED_OUTFITS = 128

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("|", "\\p").replace("\r", "").replace("\n", "")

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

    fun encode(entries: List<CachedOutfitMetadata>): String = entries
        .asSequence()
        .mapNotNull(::sanitize)
        .distinctBy { it.folderId }
        .take(MAX_CACHED_OUTFITS)
        .joinToString("\n") { entry ->
            val countStr = entry.itemCount?.coerceAtLeast(0)?.toString().orEmpty()
            "${entry.folderId}|${esc(entry.name)}|$countStr"
        }

    fun decode(raw: String?): List<CachedOutfitMetadata> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<CachedOutfitMetadata>()
        val seen = HashSet<UUID>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 2) continue
            val folderId = runCatching { UUID.fromString(parts[0].trim()) }.getOrNull() ?: continue
            val name = unesc(parts[1]).trim()
            val itemCount = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()?.coerceAtLeast(0)
            val sanitized = sanitize(CachedOutfitMetadata(folderId = folderId, name = name, itemCount = itemCount))
                ?: continue
            if (seen.add(sanitized.folderId)) {
                out += sanitized
                if (out.size >= MAX_CACHED_OUTFITS) break
            }
        }
        return out
    }

    private fun sanitize(entry: CachedOutfitMetadata): CachedOutfitMetadata? {
        val cleanName = entry.name.trim()
        if (cleanName.isEmpty()) return null
        return CachedOutfitMetadata(
            folderId = entry.folderId,
            name = cleanName,
            itemCount = entry.itemCount?.coerceAtLeast(0),
        )
    }
}

/**
 * Per-account store for outfit lookbook metadata:
 * - Pinned favorite outfit folder UUIDs stored in [Prefs] under `outfit_pinned_v1_<accountScope>`.
 * - Cropped local WebP portrait thumbnails (`<= 256x320` px) stored under app-private storage
 *   at `<rootDir>/<sanitizedAccountScope>/<folderId>.webp`.
 *
 * Every read, write, and cleanup call is scoped by a canonical account key produced via
 * [Prefs.canonicalAccountScope], guaranteeing strict multi-account and multi-grid isolation.
 */
class OutfitLookbookStore(
    private val rootDir: File,
    private val prefs: Prefs,
) {
    fun accountDirectory(accountScope: String): File = File(rootDir, sanitizeScope(accountScope))

    fun thumbnailFile(
        accountScope: String,
        folderId: UUID,
    ): File = File(accountDirectory(accountScope), "$folderId.webp")

    fun hasThumbnail(
        accountScope: String,
        folderId: UUID,
    ): Boolean = thumbnailFile(accountScope, folderId).isFile

    /**
     * Downscales [source] to at most [MAX_THUMB_WIDTH] x [MAX_THUMB_HEIGHT] pixels, encodes as
     * WebP, and writes it atomically for ([accountScope], [folderId]).
     */
    fun saveThumbnail(
        accountScope: String,
        folderId: UUID,
        source: Bitmap,
    ): Boolean {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return false
        val scaled = downscaleThumbnail(source)
        val encoded = try {
            encodeWebp(scaled)
        } finally {
            if (scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
        if (encoded.isEmpty()) return false
        return saveThumbnailBytes(accountScope, folderId, encoded)
    }

    internal fun saveThumbnailBytes(
        accountScope: String,
        folderId: UUID,
        bytes: ByteArray,
    ): Boolean {
        if (bytes.isEmpty()) return false
        val dir = accountDirectory(accountScope)
        if (!dir.exists() && !dir.mkdirs()) return false
        val target = File(dir, "$folderId.webp")
        val tmp = File(dir, "$folderId.webp.tmp")
        return runCatching {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                val _ = tmp.delete()
            }
            true
        }.getOrElse {
            val _ = tmp.delete()
            false
        }
    }

    fun loadThumbnailBytes(
        accountScope: String,
        folderId: UUID,
    ): ByteArray? {
        val file = thumbnailFile(accountScope, folderId)
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun loadThumbnailBitmap(
        accountScope: String,
        folderId: UUID,
    ): Bitmap? {
        val file = thumbnailFile(accountScope, folderId)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun deleteThumbnail(
        accountScope: String,
        folderId: UUID,
    ): Boolean {
        val file = thumbnailFile(accountScope, folderId)
        return if (file.exists()) file.delete() else false
    }

    fun loadPinnedIds(accountScope: String): Set<UUID> = prefs.loadPinnedOutfitIds(sanitizeScope(accountScope))

    fun togglePinned(
        accountScope: String,
        folderId: UUID,
    ): Set<UUID> {
        val scope = sanitizeScope(accountScope)
        val current = prefs.loadPinnedOutfitIds(scope)
        val updated = if (folderId in current) current - folderId else current + folderId
        prefs.savePinnedOutfitIds(scope, updated)
        return updated
    }

    fun setPinned(
        accountScope: String,
        folderId: UUID,
        pinned: Boolean,
    ): Set<UUID> {
        val scope = sanitizeScope(accountScope)
        val current = prefs.loadPinnedOutfitIds(scope)
        val updated = if (pinned) current + folderId else current - folderId
        prefs.savePinnedOutfitIds(scope, updated)
        return updated
    }

    fun removePinned(
        accountScope: String,
        folderId: UUID,
    ): Set<UUID> {
        val scope = sanitizeScope(accountScope)
        val current = prefs.loadPinnedOutfitIds(scope)
        if (folderId !in current) return current
        val updated = current - folderId
        prefs.savePinnedOutfitIds(scope, updated)
        return updated
    }

    fun loadOutfitMetadata(accountScope: String): List<CachedOutfitMetadata> = prefs.loadCachedOutfitMetadata(sanitizeScope(accountScope))

    fun saveOutfitMetadata(
        accountScope: String,
        entries: List<CachedOutfitMetadata>,
    ) {
        prefs.saveCachedOutfitMetadata(sanitizeScope(accountScope), entries)
    }

    /** Returns folder UUIDs for all local WebP thumbnail files currently stored under [accountScope]. */
    fun listThumbnailFolderIds(accountScope: String): Set<UUID> {
        val dir = accountDirectory(accountScope)
        if (!dir.isDirectory) return emptySet()
        val files = dir.listFiles() ?: return emptySet()
        val ids = LinkedHashSet<UUID>()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            if (!name.endsWith(".webp", ignoreCase = true)) continue
            val stem = name.dropLast(5)
            runCatching { UUID.fromString(stem) }.getOrNull()?.let { ids.add(it) }
        }
        return ids
    }

    /** Returns `true` if [accountScope] has any local outfit thumbnail, pinned ID, or metadata entry. */
    fun hasAnyOfflineOutfits(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        if (prefs.loadPinnedOutfitIds(scope).isNotEmpty()) return true
        if (prefs.loadCachedOutfitMetadata(scope).isNotEmpty()) return true
        return listThumbnailFolderIds(scope).isNotEmpty()
    }

    /**
     * Loads read-only offline outfit entries for [accountScope] combining cached metadata, pinned
     * status, and local WebP thumbnails, sorted with pinned favorites first.
     */
    fun loadOfflineOutfits(accountScope: String): List<OfflineOutfitEntry> {
        val scope = sanitizeScope(accountScope)
        val pinnedIds = prefs.loadPinnedOutfitIds(scope)
        val metadataList = prefs.loadCachedOutfitMetadata(scope)
        val metadataById = metadataList.associateBy { it.folderId }
        val thumbnailIds = listThumbnailFolderIds(scope)
        val allIds = LinkedHashSet<UUID>()
        allIds.addAll(metadataById.keys)
        allIds.addAll(thumbnailIds)
        allIds.addAll(pinnedIds)
        if (allIds.isEmpty()) return emptyList()
        val entries = allIds.map { id ->
            val meta = metadataById[id]
            OfflineOutfitEntry(
                folderId = id,
                name = meta?.name,
                itemCount = meta?.itemCount,
                isPinned = id in pinnedIds,
                hasThumbnail = id in thumbnailIds,
            )
        }
        return sortOfflineOutfitsWithPinnedFirst(entries)
    }

    /** Deletes the thumbnail file, pinned favorite entry, and cached metadata for [folderId]. */
    fun deleteOutfit(
        accountScope: String,
        folderId: UUID,
    ): Set<UUID> {
        val scope = sanitizeScope(accountScope)
        val _ = deleteThumbnail(scope, folderId)
        val existingMeta = prefs.loadCachedOutfitMetadata(scope)
        if (existingMeta.any { it.folderId == folderId }) {
            prefs.saveCachedOutfitMetadata(scope, existingMeta.filterNot { it.folderId == folderId })
        }
        return removePinned(scope, folderId)
    }

    /** Deletes all thumbnail files, pinned favorite keys, and cached metadata for [accountScope]. */
    fun clearAccount(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        prefs.clearPinnedOutfitIds(scope)
        prefs.clearCachedOutfitMetadata(scope)
        val dir = File(rootDir, scope)
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    /**
     * Deletes all thumbnail directories belonging to accounts on [gridScope] (matching either
     * `<safeGridScope>` or `<safeGridScope>_<accountHash>`).
     */
    fun clearGrid(gridScope: String): Int {
        val safeGrid = sanitizeScope(gridScope)
        if (safeGrid.isEmpty() || !rootDir.isDirectory) return 0
        val prefix = "${safeGrid}_"
        var deleted = 0
        rootDir.listFiles()?.forEach { child ->
            if (child.isDirectory && (child.name == safeGrid || child.name.startsWith(prefix))) {
                if (child.deleteRecursively()) {
                    deleted++
                }
            }
        }
        return deleted
    }

    companion object {
        const val MAX_THUMB_WIDTH = 256
        const val MAX_THUMB_HEIGHT = 320
        const val THUMB_QUALITY = 80

        fun sanitizeScope(accountScope: String): String = ChatLogStore.sanitizeKey(accountScope)

        /**
         * Sorts [folders] so that pinned outfits appear first while preserving relative order
         * within pinned and unpinned groups.
         */
        fun sortOutfitsWithPinnedFirst(
            folders: List<InventoryFolder>,
            pinnedIds: Set<UUID>,
        ): List<InventoryFolder> {
            if (pinnedIds.isEmpty() || folders.size <= 1) return folders
            val (pinned, unpinned) = folders.partition { it.id in pinnedIds }
            return pinned + unpinned
        }

        /**
         * Sorts offline outfit entries with pinned favorites first, then named outfits
         * alphabetically (case-insensitive), then unnamed fallback entries by UUID.
         */
        fun sortOfflineOutfitsWithPinnedFirst(
            entries: List<OfflineOutfitEntry>,
        ): List<OfflineOutfitEntry> = entries.sortedWith(
            compareByDescending<OfflineOutfitEntry> { it.isPinned }
                .thenByDescending { it.hasThumbnail }
                .thenBy { it.name.isNullOrBlank() }
                .thenBy { it.name?.lowercase(Locale.ROOT).orEmpty() }
                .thenBy { it.folderId.toString() },
        )

        /**
         * Scales [source] proportionally to fit within [maxWidth] x [maxHeight] pixels.
         * Returns a new [Bitmap] when scaling is needed, or [source] unchanged if already within bounds.
         */
        fun downscaleThumbnail(
            source: Bitmap,
            maxWidth: Int = MAX_THUMB_WIDTH,
            maxHeight: Int = MAX_THUMB_HEIGHT,
        ): Bitmap {
            val srcW = source.width
            val srcH = source.height
            if (srcW <= 0 || srcH <= 0) return source
            if (srcW <= maxWidth && srcH <= maxHeight) return source
            val scale = min(maxWidth.toFloat() / srcW.toFloat(), maxHeight.toFloat() / srcH.toFloat())
            val dstW = (srcW * scale).roundToInt().coerceIn(1, maxWidth)
            val dstH = (srcH * scale).roundToInt().coerceIn(1, maxHeight)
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
    }
}
