package app.linkpoint.viewer.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.graphics.scale
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.Messages
import app.linkpoint.core.util.LocaleCollation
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
    val hasAppearanceSnapshot: Boolean = false,
)

/**
 * Explicit provenance persisted in `<folderId>.asset_id` describing how the on-disk
 * `<folderId>.webp` thumbnail was created.
 */
sealed interface OutfitThumbnailProvenance {
    /** Cached WebP decoded from a remote Second Life texture asset [assetId]. */
    data class Synced(val assetId: UUID) : OutfitThumbnailProvenance

    /**
     * Device-local preview saved by the resident. [overriddenRemoteAssetId] records the remote
     * texture asset UUID that was active when the local preview was saved (if any) so resolution
     * preserves the local preview while the remote texture stays unchanged and refreshes once the
     * remote texture changes to a different asset.
     */
    data class LocalOverride(val overriddenRemoteAssetId: UUID? = null) : OutfitThumbnailProvenance
}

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
    maxTotalBytes: Long = DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES,
    maxFilesPerAccount: Int = DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
) {
    private val lock = Any()

    @Volatile
    private var effectiveMaxTotalBytes: Long = maxTotalBytes.coerceAtLeast(0L)

    @Volatile
    private var effectiveMaxFilesPerAccount: Int = maxFilesPerAccount.coerceAtLeast(0)

    internal val maxTotalBytes: Long get() = effectiveMaxTotalBytes
    internal val maxFilesPerAccount: Int get() = effectiveMaxFilesPerAccount

    /**
     * Updates the global byte ceiling and per-account thumbnail file cap in place and immediately
     * enforces both limits across all stored account directories.
     */
    fun updateLimits(
        maxTotalBytes: Long,
        maxFilesPerAccount: Int,
    ) {
        val clampedBytes = maxTotalBytes.coerceAtLeast(0L)
        val clampedFiles = maxFilesPerAccount.coerceAtLeast(0)
        synchronized(lock) {
            effectiveMaxTotalBytes = clampedBytes
            effectiveMaxFilesPerAccount = clampedFiles
            enforceLimitsLocked(targetAccountDir = null, protectedFile = null)
        }
    }

    /** Total bytes currently occupied by persisted `.webp` thumbnails and `.appearance.json` snapshots across all accounts. */
    fun totalBytesOnDisk(): Long = synchronized(lock) {
        collectAllManagedFilesLocked().sumOf { it.sizeBytes }
    }

    /**
     * Per-grid bytes currently occupied by persisted lookbook files, grouping
     * `<safeGrid>` and `<safeGrid>_<accountHash>` directories by canonical grid scope.
     */
    fun perGridBytesOnDisk(): Map<String, Long> = synchronized(lock) {
        if (!rootDir.isDirectory) return@synchronized emptyMap()
        val accountDirs = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        val byGrid = LinkedHashMap<String, Long>()
        for (dir in accountDirs) {
            val bytes = collectManagedFilesInAccountDirLocked(dir).sumOf { it.sizeBytes }
            if (bytes > 0L) {
                val gridKey = gridKeyForAccountDirName(dir.name)
                byGrid[gridKey] = (byGrid[gridKey] ?: 0L) + bytes
            }
        }
        byGrid
    }

    /**
     * Reclaims up to [bytesToFree] bytes of cached lookbook thumbnails and appearance snapshots,
     * evicting oldest unpinned files first and preserving pinned favorites longest.
     */
    fun reclaimBytes(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        return synchronized(lock) {
            val candidates = collectAllManagedFilesLocked().sortedWith(EVICTION_COMPARATOR)
            if (candidates.isEmpty()) return@synchronized PurgeResult()
            var filesRemoved = 0
            var bytesFreed = 0L
            for (entry in candidates) {
                if (bytesFreed >= bytesToFree) break
                if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                    if (entry.kind == ManagedFileKind.THUMBNAIL) {
                        deleteSidecarForWebp(entry.file)
                    }
                    filesRemoved++
                    bytesFreed += entry.sizeBytes
                    pruneEmptyAccountDirLocked(entry.file.parentFile, protectedDir = null)
                }
            }
            PurgeResult(filesRemoved = filesRemoved, bytesFreed = bytesFreed)
        }
    }
    fun accountDirectory(accountScope: String): File = File(rootDir, sanitizeScope(accountScope))

    fun thumbnailFile(
        accountScope: String,
        folderId: UUID,
    ): File = File(accountDirectory(accountScope), "$folderId.webp")

    fun thumbnailAssetIdFile(
        accountScope: String,
        folderId: UUID,
    ): File = File(accountDirectory(accountScope), "$folderId.asset_id")

    fun appearanceSnapshotFile(
        accountScope: String,
        folderId: UUID,
    ): File = File(accountDirectory(accountScope), "$folderId$APPEARANCE_SNAPSHOT_SUFFIX")

    fun hasAppearanceSnapshot(
        accountScope: String,
        folderId: UUID,
    ): Boolean = appearanceSnapshotFile(accountScope, folderId).isFile

    /**
     * Atomically persists [snapshot] under [accountScope] and enforces per-account and global
     * lookbook storage caps.
     */
    fun saveAppearanceSnapshot(
        accountScope: String,
        snapshot: OutfitAppearanceSnapshot,
    ): Boolean {
        val encoded = OutfitAppearanceSnapshotCodec.encode(snapshot).toByteArray(Charsets.UTF_8)
        if (encoded.isEmpty()) return false
        return synchronized(lock) {
            val dir = accountDirectory(accountScope)
            if (!dir.exists() && !dir.mkdirs()) return@synchronized false
            val target = File(dir, "${snapshot.folderId}$APPEARANCE_SNAPSHOT_SUFFIX")
            val tmp = File(dir, "${snapshot.folderId}$APPEARANCE_SNAPSHOT_SUFFIX.tmp")
            val written = runCatching {
                tmp.writeBytes(encoded)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(encoded)
                    val _ = tmp.delete()
                }
                true
            }.getOrElse {
                val _ = tmp.delete()
                false
            }
            if (written) {
                enforceLimitsLocked(targetAccountDir = dir, protectedFile = target)
            }
            written
        }
    }

    /** Loads the persisted [OutfitAppearanceSnapshot] for ([accountScope], [folderId]), or `null`. */
    fun loadAppearanceSnapshot(
        accountScope: String,
        folderId: UUID,
    ): OutfitAppearanceSnapshot? {
        val file = appearanceSnapshotFile(accountScope, folderId)
        if (!file.isFile) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return OutfitAppearanceSnapshotCodec.decode(raw)
    }

    /** Deletes the persisted [OutfitAppearanceSnapshot] for ([accountScope], [folderId]), if present. */
    fun deleteAppearanceSnapshot(
        accountScope: String,
        folderId: UUID,
    ): Boolean = synchronized(lock) {
        val file = appearanceSnapshotFile(accountScope, folderId)
        val deleted = if (file.exists()) file.delete() else false
        if (deleted) {
            pruneEmptyAccountDirLocked(file.parentFile, protectedDir = null)
        }
        deleted
    }

    /** Returns folder UUIDs for all persisted appearance snapshots currently stored under [accountScope]. */
    fun listAppearanceSnapshotFolderIds(accountScope: String): Set<UUID> {
        val dir = accountDirectory(accountScope)
        if (!dir.isDirectory) return emptySet()
        val files = dir.listFiles() ?: return emptySet()
        val ids = LinkedHashSet<UUID>()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            if (!name.endsWith(APPEARANCE_SNAPSHOT_SUFFIX, ignoreCase = true)) continue
            val stem = name.dropLast(APPEARANCE_SNAPSHOT_SUFFIX.length)
            runCatching { UUID.fromString(stem) }.getOrNull()?.let { ids.add(it) }
        }
        return ids
    }

    fun hasThumbnail(
        accountScope: String,
        folderId: UUID,
    ): Boolean = thumbnailFile(accountScope, folderId).isFile

    /** Returns the recorded provenance for ([accountScope], [folderId]), or `null` when no sidecar exists (legacy local preview). */
    fun loadThumbnailProvenance(
        accountScope: String,
        folderId: UUID,
    ): OutfitThumbnailProvenance? {
        val file = thumbnailAssetIdFile(accountScope, folderId)
        if (!file.isFile) return null
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        return parseThumbnailProvenance(raw)
    }

    /** Returns the remote Second Life texture asset UUID currently cached as synced for ([accountScope], [folderId]), if any. */
    fun loadSyncedThumbnailAssetId(
        accountScope: String,
        folderId: UUID,
    ): UUID? = (loadThumbnailProvenance(accountScope, folderId) as? OutfitThumbnailProvenance.Synced)?.assetId

    /**
     * Downscales [source] to at most [MAX_THUMB_WIDTH] x [MAX_THUMB_HEIGHT] pixels, encodes as
     * WebP, and writes it atomically for ([accountScope], [folderId]) as a local-only preview,
     * recording [overriddenRemoteAssetId] in the provenance sidecar so recomposition preserves
     * the local preview while that remote texture remains unchanged.
     */
    fun saveThumbnail(
        accountScope: String,
        folderId: UUID,
        source: Bitmap,
        overriddenRemoteAssetId: UUID? = null,
    ): Boolean {
        val ok = saveEncodedThumbnail(accountScope, folderId, source)
        if (ok) {
            val normalizedRemoteId = overriddenRemoteAssetId?.takeUnless { it == Messages.NULL_UUID }
            writeProvenanceSidecar(
                accountScope = accountScope,
                folderId = folderId,
                provenance = OutfitThumbnailProvenance.LocalOverride(normalizedRemoteId),
            )
        }
        return ok
    }

    /**
     * Downscales [source] to at most [MAX_THUMB_WIDTH] x [MAX_THUMB_HEIGHT] pixels, encodes as
     * WebP, and records [assetId] so future loads can reuse the local WebP cache offline and
     * automatically refresh when the server's `thumbnail.asset_id` changes.
     */
    fun saveSyncedThumbnail(
        accountScope: String,
        folderId: UUID,
        assetId: UUID,
        source: Bitmap,
    ): Boolean {
        val ok = saveEncodedThumbnail(accountScope, folderId, source)
        if (ok) {
            writeProvenanceSidecar(
                accountScope = accountScope,
                folderId = folderId,
                provenance = OutfitThumbnailProvenance.Synced(assetId),
            )
        }
        return ok
    }

    private fun writeProvenanceSidecar(
        accountScope: String,
        folderId: UUID,
        provenance: OutfitThumbnailProvenance,
    ) {
        synchronized(lock) {
            val _ = runCatching {
                val sidecar = thumbnailAssetIdFile(accountScope, folderId)
                sidecar.writeText(formatThumbnailProvenance(provenance))
            }
        }
    }

    private fun deleteSidecarForWebp(webpFile: File) {
        val name = webpFile.name
        if (!name.endsWith(".webp", ignoreCase = true)) return
        val sidecar = File(webpFile.parentFile, "${name.dropLast(5)}.asset_id")
        if (sidecar.exists()) {
            val _ = runCatching { sidecar.delete() }
        }
    }

    private fun saveEncodedThumbnail(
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
        return synchronized(lock) {
            val dir = accountDirectory(accountScope)
            if (!dir.exists() && !dir.mkdirs()) return@synchronized false
            val target = File(dir, "$folderId.webp")
            val tmp = File(dir, "$folderId.webp.tmp")
            val written = runCatching {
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
            if (written) {
                enforceLimitsLocked(targetAccountDir = dir, protectedFile = target)
            }
            written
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
        val sidecar = thumbnailAssetIdFile(accountScope, folderId)
        if (sidecar.exists()) {
            val _ = sidecar.delete()
        }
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

    /** Returns `true` if [accountScope] has any local outfit thumbnail, snapshot, pinned ID, or metadata entry. */
    fun hasAnyOfflineOutfits(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        if (prefs.loadPinnedOutfitIds(scope).isNotEmpty()) return true
        if (prefs.loadCachedOutfitMetadata(scope).isNotEmpty()) return true
        if (listThumbnailFolderIds(scope).isNotEmpty()) return true
        return listAppearanceSnapshotFolderIds(scope).isNotEmpty()
    }

    /**
     * Loads read-only offline outfit entries for [accountScope] combining cached metadata, pinned
     * status, local WebP thumbnails, and persisted appearance snapshots, sorted with pinned
     * favorites first.
     */
    fun loadOfflineOutfits(
        accountScope: String,
        locale: Locale = Locale.getDefault(),
    ): List<OfflineOutfitEntry> {
        val scope = sanitizeScope(accountScope)
        val pinnedIds = prefs.loadPinnedOutfitIds(scope)
        val metadataList = prefs.loadCachedOutfitMetadata(scope)
        val metadataById = metadataList.associateBy { it.folderId }
        val thumbnailIds = listThumbnailFolderIds(scope)
        val snapshotIds = listAppearanceSnapshotFolderIds(scope)
        val allIds = LinkedHashSet<UUID>()
        allIds.addAll(metadataById.keys)
        allIds.addAll(thumbnailIds)
        allIds.addAll(snapshotIds)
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
                hasAppearanceSnapshot = id in snapshotIds,
            )
        }
        return sortOfflineOutfitsWithPinnedFirst(entries, locale = locale)
    }

    /** Deletes the thumbnail file, appearance snapshot, pinned favorite entry, and cached metadata for [folderId]. */
    fun deleteOutfit(
        accountScope: String,
        folderId: UUID,
    ): Set<UUID> {
        val scope = sanitizeScope(accountScope)
        val _ = deleteThumbnail(scope, folderId)
        val _ = deleteAppearanceSnapshot(scope, folderId)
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
    fun clearGrid(gridScope: String): Int = synchronized(lock) {
        val safeGrid = sanitizeScope(gridScope)
        val canonicalGrid = GridCacheKey.sanitize(gridScope)
        if (safeGrid.isEmpty() || !rootDir.isDirectory) return@synchronized 0
        val prefix = "${safeGrid}_"
        var deleted = 0
        rootDir.listFiles()?.forEach { child ->
            if (!child.isDirectory) return@forEach
            val parsedCanonical = ChatLogStore.parseCanonicalAccountScope(child.name)
            val matches = if (parsedCanonical != null) {
                parsedCanonical.first == canonicalGrid
            } else {
                child.name == safeGrid || child.name.startsWith(prefix) || GridCacheKey.sanitize(child.name) == canonicalGrid
            }
            if (matches && child.deleteRecursively()) {
                deleted++
            }
        }
        deleted
    }

    /**
     * Deletes all thumbnail directories across all grids under [rootDir].
     * Returns the number of account directories removed.
     */
    fun clearAllGrids(): Int = synchronized(lock) {
        if (!rootDir.isDirectory) return@synchronized 0
        var deleted = 0
        rootDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.deleteRecursively()) {
                deleted++
            }
        }
        deleted
    }

    private fun gridKeyForAccountDirName(dirName: String): String = ChatLogStore.parseCanonicalAccountScope(dirName)?.first
        ?: GridCacheKey.sanitize(dirName)

    private enum class ManagedFileKind {
        THUMBNAIL,
        APPEARANCE_SNAPSHOT,
    }

    private data class ManagedLookbookFile(
        val file: File,
        val kind: ManagedFileKind,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val isPinned: Boolean,
    )

    private fun collectManagedFilesInAccountDirLocked(accountDir: File): List<ManagedLookbookFile> {
        if (!accountDir.isDirectory) return emptyList()
        val files = accountDir.listFiles() ?: return emptyList()
        val pinnedIds = prefs.loadPinnedOutfitIds(accountDir.name)
        val entries = ArrayList<ManagedLookbookFile>()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val (kind, stem) = when {
                name.endsWith(".webp", ignoreCase = true) -> ManagedFileKind.THUMBNAIL to name.dropLast(5)

                name.endsWith(APPEARANCE_SNAPSHOT_SUFFIX, ignoreCase = true) ->
                    ManagedFileKind.APPEARANCE_SNAPSHOT to name.dropLast(APPEARANCE_SNAPSHOT_SUFFIX.length)

                else -> continue
            }
            val folderId = runCatching { UUID.fromString(stem) }.getOrNull()
            entries.add(
                ManagedLookbookFile(
                    file = file,
                    kind = kind,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    lastModifiedMs = file.lastModified(),
                    isPinned = folderId != null && folderId in pinnedIds,
                ),
            )
        }
        return entries
    }

    private fun collectAllManagedFilesLocked(): List<ManagedLookbookFile> {
        if (!rootDir.isDirectory) return emptyList()
        val accountDirs = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        val all = ArrayList<ManagedLookbookFile>()
        for (dir in accountDirs) {
            all.addAll(collectManagedFilesInAccountDirLocked(dir))
        }
        return all
    }

    private fun enforceLimitsLocked(
        targetAccountDir: File?,
        protectedFile: File?,
    ) {
        if (!rootDir.isDirectory) return
        val protectedPath = protectedFile?.let { f ->
            runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
        }
        val protectedDir = protectedFile?.parentFile

        // 1. Per-account file caps for thumbnails and appearance snapshots (oldest unpinned first).
        if (effectiveMaxFilesPerAccount > 0) {
            val dirsToCheck = if (targetAccountDir != null) {
                listOf(targetAccountDir)
            } else {
                rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
            }
            for (dir in dirsToCheck) {
                val allDirEntries = collectManagedFilesInAccountDirLocked(dir)
                for (kind in ManagedFileKind.entries) {
                    val entries = allDirEntries.filter { it.kind == kind }
                    var remainingCount = entries.size
                    if (remainingCount <= effectiveMaxFilesPerAccount) continue
                    for (entry in entries.sortedWith(EVICTION_COMPARATOR)) {
                        if (remainingCount <= effectiveMaxFilesPerAccount) break
                        val entryPath = runCatching { entry.file.canonicalPath }.getOrElse { entry.file.absolutePath }
                        if (protectedPath != null && entryPath == protectedPath) continue
                        if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                            if (entry.kind == ManagedFileKind.THUMBNAIL) {
                                deleteSidecarForWebp(entry.file)
                            }
                            remainingCount--
                        }
                    }
                }
                pruneEmptyAccountDirLocked(dir, protectedDir = protectedDir)
            }
        }

        // 2. Global byte cap across all accounts (oldest unpinned first, pinned preserved longest).
        if (effectiveMaxTotalBytes > 0L) {
            val allEntries = collectAllManagedFilesLocked()
            var totalBytes = allEntries.sumOf { it.sizeBytes }
            if (totalBytes > effectiveMaxTotalBytes) {
                for (entry in allEntries.sortedWith(EVICTION_COMPARATOR)) {
                    if (totalBytes <= effectiveMaxTotalBytes) break
                    val entryPath = runCatching { entry.file.canonicalPath }.getOrElse { entry.file.absolutePath }
                    if (protectedPath != null && entryPath == protectedPath) continue
                    if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                        if (entry.kind == ManagedFileKind.THUMBNAIL) {
                            deleteSidecarForWebp(entry.file)
                        }
                        totalBytes = (totalBytes - entry.sizeBytes).coerceAtLeast(0L)
                        pruneEmptyAccountDirLocked(entry.file.parentFile, protectedDir = protectedDir)
                    }
                }
            }
        }
    }

    private fun pruneEmptyAccountDirLocked(
        dir: File?,
        protectedDir: File?,
    ) {
        if (dir == null || dir == rootDir || dir == protectedDir || !dir.isDirectory) return
        val children = dir.listFiles()
        if (children != null && children.isEmpty()) {
            val _ = dir.delete()
        }
    }

    companion object {
        const val MAX_THUMB_WIDTH = 256
        const val MAX_THUMB_HEIGHT = 320
        const val THUMB_QUALITY = 80
        const val APPEARANCE_SNAPSHOT_SUFFIX = ".appearance.json"
        private const val LOCAL_PROVENANCE_MARKER = "local"
        private const val LOCAL_PROVENANCE_PREFIX = "local:"

        internal fun formatThumbnailProvenance(provenance: OutfitThumbnailProvenance): String = when (provenance) {
            is OutfitThumbnailProvenance.Synced -> provenance.assetId.toString()

            is OutfitThumbnailProvenance.LocalOverride -> {
                val remoteId = provenance.overriddenRemoteAssetId?.takeUnless { it == Messages.NULL_UUID }
                if (remoteId != null) "$LOCAL_PROVENANCE_PREFIX$remoteId" else LOCAL_PROVENANCE_MARKER
            }
        }

        internal fun parseThumbnailProvenance(raw: String?): OutfitThumbnailProvenance? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            if (trimmed == LOCAL_PROVENANCE_MARKER) {
                return OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = null)
            }
            if (trimmed.startsWith(LOCAL_PROVENANCE_PREFIX)) {
                val uuidStr = trimmed.removePrefix(LOCAL_PROVENANCE_PREFIX).trim()
                if (uuidStr.isEmpty()) {
                    return OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = null)
                }
                val parsed = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: return null
                return OutfitThumbnailProvenance.LocalOverride(
                    overriddenRemoteAssetId = parsed.takeUnless { it == Messages.NULL_UUID },
                )
            }
            val syncedId = runCatching { UUID.fromString(trimmed) }.getOrNull()
                ?.takeUnless { it == Messages.NULL_UUID }
                ?: return null
            return OutfitThumbnailProvenance.Synced(syncedId)
        }

        private val EVICTION_COMPARATOR = compareBy<ManagedLookbookFile> { it.isPinned }
            .thenBy { it.lastModifiedMs }
            .thenBy { it.file.absolutePath }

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
         * alphabetically (locale-collated, blank/null last), then unnamed fallback entries by UUID.
         */
        fun sortOfflineOutfitsWithPinnedFirst(
            entries: List<OfflineOutfitEntry>,
            locale: Locale = Locale.getDefault(),
        ): List<OfflineOutfitEntry> = entries.sortedWith(
            compareByDescending<OfflineOutfitEntry> { it.isPinned }
                .thenByDescending { it.hasThumbnail }
                .thenBy(LocaleCollation.nullableBlankLastComparator(locale = locale)) { it.name }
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
