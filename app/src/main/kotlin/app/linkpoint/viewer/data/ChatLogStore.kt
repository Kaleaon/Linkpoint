package app.linkpoint.viewer.data

import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A single persisted local chat, direct IM, or group chat transcript line. */
data class ChatLogRecord(
    val timestampMs: Long,
    val channelKey: String,
    val channelLabel: String,
    val senderName: String,
    val message: String,
    val outgoing: Boolean,
)

/**
 * Bounded display window returned by [ChatLogStore.loadWindow] so UI sheets can render
 * recent matching entries, channel filter chips, and total counts without retaining the
 * entire transcript history in Compose state.
 */
data class ChatLogWindow(
    val records: List<ChatLogRecord>,
    val totalStoredCount: Int,
    val totalMatchingCount: Int,
    val channels: List<Pair<String, String>>,
    val hasMore: Boolean,
)

/**
 * Zero-permission, app-private per-account chat & IM transcript store (`filesDir/chat_logs/`).
 * Stores UTF-8 tab-delimited lines across append-only, size-bounded rolling segment files under
 * `chat_logs/<gridCacheKey>/<accountHash>/` (or legacy flat `chat_logs/<account>/`) so appends
 * never rewrite existing transcripts, per-grid purges stay isolated, and hydration, search, and
 * export stream with bounded heap usage. Legacy monolithic `transcript.log` files are read
 * seamlessly as the oldest segment and pruned or cleared alongside numbered segments.
 */
class ChatLogStore(
    private val rootDir: File,
    maxLogBytes: Long = DEFAULT_MAX_LOG_BYTES,
    maxSegmentBytes: Long = DEFAULT_SEGMENT_BYTES,
    maxGlobalLogBytes: Long = DEFAULT_GLOBAL_MAX_LOG_BYTES,
) {
    @Volatile
    private var effectiveMaxLogBytes: Long = maxLogBytes.coerceAtLeast(0L)

    @Volatile
    private var effectiveMaxGlobalLogBytes: Long = maxGlobalLogBytes.coerceAtLeast(0L)
    private val effectiveMaxSegmentBytes: Long = maxSegmentBytes.coerceAtLeast(1L)
    private val lock = Any()
    private val activeSegments = HashMap<String, File>()
    private val activeSummaries = HashMap<String, MutableSegmentSummary>()
    private val sealedSummaries = ConcurrentHashMap<String, SegmentSummary>()
    private val loadedIndexDirs = HashSet<String>()

    internal val diskSegmentReadCount = AtomicLong(0L)

    internal val maxLogBytes: Long get() = effectiveMaxLogBytes
    internal val maxGlobalLogBytes: Long get() = effectiveMaxGlobalLogBytes

    private val _appendCount = MutableStateFlow(0L)
    internal val appendCount: StateFlow<Long> = _appendCount.asStateFlow()

    /**
     * Update the per-account and global rolling transcript byte ceilings in place and prune all
     * canonical `<grid>/<accountHash>` and legacy account directories under [rootDir] whose
     * older segments exceed the lowered caps.
     */
    fun updateMaxLogBytes(
        newMaxLogBytes: Long,
        newMaxGlobalLogBytes: Long = effectiveMaxGlobalLogBytes,
    ) {
        val clamped = newMaxLogBytes.coerceAtLeast(0L)
        val clampedGlobal = newMaxGlobalLogBytes.coerceAtLeast(0L)
        synchronized(lock) {
            val previous = effectiveMaxLogBytes
            val previousGlobal = effectiveMaxGlobalLogBytes
            effectiveMaxLogBytes = clamped
            effectiveMaxGlobalLogBytes = clampedGlobal
            if (clamped < previous) {
                for (entry in discoverAllAccountDirsLocked()) {
                    val activeSegment = resolveActiveSegmentLocked(entry.accountDir) ?: continue
                    if (pruneOldSegments(entry.accountDir, activeSegment)) {
                        rewriteSegmentIndexLocked(entry.accountDir, activeSegment)
                    }
                }
            }
            if (clamped < previous || clampedGlobal < previousGlobal) {
                enforceGlobalCapLocked(protectedAccountDir = null)
            }
        }
    }

    fun append(
        accountKey: String,
        record: ChatLogRecord,
        legacyAccountKey: String? = null,
    ) {
        val cleanMsg = record.message.trim()
        if (cleanMsg.isEmpty()) return
        val cleanRecord = record.copy(message = cleanMsg)
        val lineBytes = "${encodeRecord(cleanRecord)}\n".toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            migrateLegacyIfNeeded(accountKey, legacyAccountKey)
            val accountDir = dirForAccount(accountKey)
            val cacheKey = accountDir.path
            val _ = accountDir.mkdirs()

            var rotated = false
            var sealedPrevious: Pair<File, SegmentSummary>? = null
            var active = activeSegments[cacheKey]?.takeIf { it.exists() && it.parentFile == accountDir }
            if (active == null) {
                val existingSegments = numberedSegments(accountDir)
                active = existingSegments.lastOrNull()
                if (active == null) {
                    active = segmentFile(accountDir, 1L)
                    rotated = true
                }
            }
            if (active.exists() && active.length() > 0L && active.length() + lineBytes.size > effectiveMaxSegmentBytes) {
                val prevSummary = activeSummaries.remove(active.path)?.toImmutable(
                    fileSizeBytes = active.length(),
                    lastModifiedMs = active.lastModified(),
                )
                if (prevSummary != null) {
                    sealedSummaries[active.path] = prevSummary
                    sealedPrevious = active to prevSummary
                }
                val nextId = (parseSegmentId(active.name) ?: 0L) + 1L
                active = segmentFile(accountDir, nextId)
                rotated = true
            }
            activeSegments[cacheKey] = active

            val preWriteLength = if (active.exists()) active.length() else 0L
            val activeSummary =
                if (preWriteLength == 0L) {
                    MutableSegmentSummary().also { activeSummaries[active.path] = it }
                } else {
                    activeSummaries[active.path]?.takeIf { it.fileSizeBytes == preWriteLength }
                }

            FileOutputStream(active, true).use { out ->
                out.write(lineBytes)
            }

            if (activeSummary != null) {
                activeSummary.record(cleanRecord, active.length(), active.lastModified())
            }

            if (sealedPrevious != null) {
                appendSegmentIndexEntryLocked(accountDir, sealedPrevious.first.name, sealedPrevious.second)
            }

            if (rotated) {
                val pruned = pruneOldSegments(accountDir, active)
                if (pruned) {
                    rewriteSegmentIndexLocked(accountDir, active)
                }
                enforceGlobalCapLocked(protectedAccountDir = accountDir)
            }
        }
        _appendCount.update { it + 1L }
    }

    fun loadAll(
        accountKey: String,
        legacyAccountKey: String? = null,
    ): List<ChatLogRecord> {
        val snapshots = snapshotAccountFiles(accountKey, legacyAccountKey)
        if (snapshots.isEmpty()) return emptyList()
        val records = ArrayList<ChatLogRecord>()
        for (snapshot in snapshots) {
            val summaryBuilder = if (!snapshot.isActive && snapshot.cachedSummary == null) MutableSegmentSummary() else null
            val readOk =
                readSnapshotLines(snapshot) { line ->
                    val rec = decodeRecord(line) ?: return@readSnapshotLines
                    records.add(rec)
                    summaryBuilder?.record(rec, snapshot.length, snapshot.lastModifiedMs)
                }
            if (readOk && summaryBuilder != null) {
                sealedSummaries[snapshot.file.path] = summaryBuilder.toImmutable(snapshot.length, snapshot.lastModifiedMs)
            }
        }
        return records
    }

    /**
     * Streams the active account's transcript segments (newest segment first) into bounded
     * per-channel [ArrayDeque] buffers without calling [loadAll], returning recent records
     * grouped by `channelKey` in chronological order within each channel.
     *
     * Retains at most [maxPerChannel] recent lines per channel and at most [maxThreads] most
     * recently active non-local conversation threads (plus [CHANNEL_LOCAL] when present).
     */
    fun loadRecentByChannel(
        accountKey: String,
        maxPerChannel: Int = DEFAULT_HYDRATION_MAX_PER_CHANNEL,
        maxThreads: Int = DEFAULT_HYDRATION_MAX_THREADS,
        legacyAccountKey: String? = null,
    ): Map<String, List<ChatLogRecord>> {
        if (maxPerChannel <= 0 || maxThreads <= 0) return emptyMap()
        val snapshots = snapshotAccountFiles(accountKey, legacyAccountKey)
        if (snapshots.isEmpty()) return emptyMap()

        val accumulated = LinkedHashMap<String, ArrayDeque<ChatLogRecord>>()
        val lastTimestamp = HashMap<String, Long>()

        for (snapshot in snapshots.asReversed()) {
            val segPerChannel = HashMap<String, ArrayDeque<ChatLogRecord>>()
            val summaryBuilder = if (!snapshot.isActive && snapshot.cachedSummary == null) MutableSegmentSummary() else null
            val readOk =
                readSnapshotLines(snapshot) { line ->
                    val record = decodeRecord(line) ?: return@readSnapshotLines
                    summaryBuilder?.record(record, snapshot.length, snapshot.lastModifiedMs)
                    val key = record.channelKey
                    if (key.isBlank()) return@readSnapshotLines
                    val prevTs = lastTimestamp[key] ?: Long.MIN_VALUE
                    if (record.timestampMs >= prevTs) {
                        lastTimestamp[key] = record.timestampMs
                    }
                    val alreadyHave = accumulated[key]?.size ?: 0
                    val needed = maxPerChannel - alreadyHave
                    if (needed <= 0) return@readSnapshotLines
                    val deque = segPerChannel.getOrPut(key) { ArrayDeque(minOf(needed, 16)) }
                    if (deque.size >= needed) {
                        val _ = deque.removeFirst()
                    }
                    deque.addLast(record)
                }
            if (readOk && summaryBuilder != null) {
                sealedSummaries[snapshot.file.path] = summaryBuilder.toImmutable(snapshot.length, snapshot.lastModifiedMs)
            }

            for ((key, segDeque) in segPerChannel) {
                val existing = accumulated[key]
                if (existing == null) {
                    accumulated[key] = segDeque
                } else {
                    val merged = ArrayDeque<ChatLogRecord>(segDeque.size + existing.size)
                    merged.addAll(segDeque)
                    merged.addAll(existing)
                    accumulated[key] = merged
                }
            }

            if (hasFullHydrationWindow(accumulated, lastTimestamp, maxPerChannel, maxThreads)) {
                break
            }
        }

        if (accumulated.isEmpty()) return emptyMap()

        val result = LinkedHashMap<String, List<ChatLogRecord>>()
        accumulated[CHANNEL_LOCAL]?.let { localRecords ->
            if (localRecords.isNotEmpty()) {
                result[CHANNEL_LOCAL] = localRecords.toList()
            }
        }

        val recentThreadKeys = accumulated.keys
            .asSequence()
            .filter { it != CHANNEL_LOCAL }
            .sortedByDescending { lastTimestamp[it] ?: Long.MIN_VALUE }
            .take(maxThreads)

        for (key in recentThreadKeys) {
            val records = accumulated[key] ?: continue
            if (records.isNotEmpty()) {
                result[key] = records.toList()
            }
        }
        return result
    }

    /**
     * Streams segments newest-first to produce a bounded newest-first display window, channel
     * index, and total counts without loading all decoded records into memory at once and without
     * scanning older segments once the requested display window is satisfied.
     */
    fun loadWindow(
        accountKey: String,
        query: String = "",
        channelKey: String = CHANNEL_ALL,
        limit: Int = DEFAULT_DISPLAY_WINDOW,
        legacyAccountKey: String? = null,
    ): ChatLogWindow {
        val effectiveLimit = limit.coerceAtLeast(0)
        val snapshots = snapshotAccountFiles(accountKey, legacyAccountKey)
        if (snapshots.isEmpty()) {
            return ChatLogWindow(
                records = emptyList(),
                totalStoredCount = 0,
                totalMatchingCount = 0,
                channels = listOf(CHANNEL_ALL to "All"),
                hasMore = false,
            )
        }

        val normalizedQuery = query.trim().lowercase(Locale.US)
        val isUnfilteredQuery = normalizedQuery.isEmpty()
        val collected = ArrayList<ChatLogRecord>(minOf(effectiveLimit, 64))
        val channelMap = LinkedHashMap<String, String>()
        channelMap[CHANNEL_ALL] = "All"
        var totalStoredCount = 0
        var totalMatchingCount = 0
        var hasMoreMatches = false
        val newlyComputedSealed = ArrayList<Pair<File, SegmentSummary>>()

        for (snapshot in snapshots.asReversed()) {
            val summary = snapshot.cachedSummary

            if (summary != null) {
                val channelMatches =
                    if (channelKey == CHANNEL_ALL) {
                        summary.recordCount
                    } else {
                        summary.channelCounts[channelKey] ?: 0
                    }

                // When the display window is already satisfied (or the segment has no records for
                // the selected channel), aggregate counts & channels from cached metadata without
                // opening or reading the segment file on disk.
                val skipDiskRead =
                    when {
                        channelMatches == 0 -> true
                        isUnfilteredQuery && collected.size >= effectiveLimit -> true
                        !isUnfilteredQuery && collected.size >= effectiveLimit && hasMoreMatches -> true
                        else -> false
                    }

                if (skipDiskRead) {
                    totalStoredCount += summary.recordCount
                    if (isUnfilteredQuery) {
                        totalMatchingCount += channelMatches
                        if (totalMatchingCount > collected.size) {
                            hasMoreMatches = true
                        }
                    }
                    for ((key, label) in summary.channelLabels) {
                        if (key.isNotBlank() && key !in channelMap) {
                            channelMap[key] = label.ifBlank { key }
                        }
                    }
                    continue
                }
            } else if (!isUnfilteredQuery && collected.size >= effectiveLimit && hasMoreMatches) {
                // Bounded filtered search already has `effectiveLimit` records and confirmed more
                // exist; avoid scanning uncached older segments.
                continue
            }

            val remaining = (effectiveLimit - collected.size).coerceAtLeast(0)
            val segMatched = if (remaining > 0) ArrayDeque<ChatLogRecord>(minOf(remaining, 64)) else null
            val summaryBuilder = if (summary == null) MutableSegmentSummary() else null
            var segStoredCount = 0
            var segMatchCount = 0

            val readOk =
                readSnapshotLines(snapshot) { line ->
                    val rec = decodeRecord(line) ?: return@readSnapshotLines
                    segStoredCount++
                    summaryBuilder?.record(rec, snapshot.length, snapshot.lastModifiedMs)
                    if (rec.channelKey.isNotBlank() && rec.channelKey !in channelMap) {
                        channelMap[rec.channelKey] = rec.channelLabel.ifBlank { rec.channelKey }
                    }
                    if (matchesRecord(rec, normalizedQuery, channelKey)) {
                        segMatchCount++
                        if (segMatched != null) {
                            if (segMatched.size >= remaining) {
                                val _ = segMatched.removeFirst()
                            }
                            segMatched.addLast(rec)
                        }
                    }
                }

            if (!readOk) continue

            totalStoredCount += segStoredCount
            totalMatchingCount += segMatchCount
            if (segMatched != null && segMatched.isNotEmpty()) {
                for (i in segMatched.size - 1 downTo 0) {
                    collected.add(segMatched[i])
                }
            }
            if (totalMatchingCount > collected.size) {
                hasMoreMatches = true
            }

            if (summaryBuilder != null) {
                val computed = summaryBuilder.toImmutable(snapshot.length, snapshot.lastModifiedMs)
                if (!snapshot.isActive) {
                    sealedSummaries[snapshot.file.path] = computed
                    newlyComputedSealed.add(snapshot.file to computed)
                }
            }
        }

        if (newlyComputedSealed.isNotEmpty()) {
            val accountDir = snapshots.first().file.parentFile
            if (accountDir != null) {
                persistSealedSummaries(accountDir, newlyComputedSealed)
            }
        }

        return ChatLogWindow(
            records = collected,
            totalStoredCount = totalStoredCount,
            totalMatchingCount = totalMatchingCount,
            channels = channelMap.entries.map { it.key to it.value },
            hasMore = hasMoreMatches || totalMatchingCount > collected.size,
        )
    }

    /**
     * Streams matching transcript records directly to [output] as UTF-8 plain text in a single pass
     * over the snapshotted log segments without holding the store lock during disk reads or output
     * writes and without materializing large exports in memory. Does not close [output].
     *
     * @return number of exported transcript entries.
     */
    fun exportPlainText(
        accountKey: String,
        output: OutputStream,
        accountLabel: String,
        query: String = "",
        channelKey: String = CHANNEL_ALL,
        channelLabel: String = "All Channels",
        legacyAccountKey: String? = null,
    ): Int {
        val snapshots = snapshotAccountFiles(accountKey, legacyAccountKey)
        val normalizedQuery = query.trim().lowercase(Locale.US)
        var matchCount = 0

        if (snapshots.isEmpty()) {
            val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
            writer.write("# Linkpoint Chat Log — $accountLabel ($channelLabel)")
            writer.newLine()
            writer.write("# Entries: 0")
            writer.newLine()
            writer.newLine()
            writer.flush()
            return 0
        }

        val lineSepBytes = System.lineSeparator().toByteArray(Charsets.UTF_8)
        ExportBodySpool(EXPORT_SPOOL_MEMORY_LIMIT_BYTES).use { spool ->
            for (snapshot in snapshots) {
                val summary = snapshot.cachedSummary
                if (channelKey != CHANNEL_ALL && summary != null && (summary.channelCounts[channelKey] ?: 0) == 0) {
                    continue
                }
                val summaryBuilder = if (!snapshot.isActive && summary == null) MutableSegmentSummary() else null
                val readOk =
                    readSnapshotLines(snapshot) { line ->
                        val rec = decodeRecord(line) ?: return@readSnapshotLines
                        summaryBuilder?.record(rec, snapshot.length, snapshot.lastModifiedMs)
                        if (matchesRecord(rec, normalizedQuery, channelKey)) {
                            matchCount++
                            spool.writeLine(formatRecordLine(rec).toByteArray(Charsets.UTF_8), lineSepBytes)
                        }
                    }
                if (readOk && summaryBuilder != null) {
                    sealedSummaries[snapshot.file.path] = summaryBuilder.toImmutable(snapshot.length, snapshot.lastModifiedMs)
                }
            }

            val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
            writer.write("# Linkpoint Chat Log — $accountLabel ($channelLabel)")
            writer.newLine()
            writer.write("# Entries: $matchCount")
            writer.newLine()
            writer.newLine()
            writer.flush()
            spool.copyTo(output)
            output.flush()
        }
        return matchCount
    }

    fun clear(
        accountKey: String,
        legacyAccountKey: String? = null,
    ) = synchronized(lock) {
        val accountDir = dirForAccount(accountKey)
        clearAccountDir(accountDir)
        if (!legacyAccountKey.isNullOrBlank()) {
            val legacyDir = legacyDirForAccount(legacyAccountKey)
            if (legacyDir != accountDir) {
                clearAccountDir(legacyDir)
            }
        }
    }

    /**
     * Deletes all persisted chat transcripts belonging to a deleted grid, covering both the
     * canonical `chat_logs/<gridCacheKey>/` hierarchy and any legacy flat `chat_logs/<grid>_*`
     * directories.
     */
    fun clearGrid(gridCacheKey: String, legacyGridKey: String? = null) = synchronized(lock) {
        if (gridCacheKey.isBlank()) return@synchronized
        val safeCanonical = GridCacheKey.sanitize(gridCacheKey)
        val canonicalDir = File(rootDir, safeCanonical)
        if (canonicalDir.exists() && canonicalDir.parentFile == rootDir) {
            val canonicalPrefix = canonicalDir.path
            evictCachesForPrefixLocked(canonicalPrefix)
            val _ = canonicalDir.deleteRecursively()
        }
        val prefixes = buildSet {
            add("${safeCanonical}_")
            val cleanLegacy = legacyGridKey?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanLegacy != null) {
                add("${sanitizeKey(cleanLegacy)}_")
            }
        }
        rootDir.listFiles()?.forEach { child ->
            if (child.isDirectory &&
                orderedLogFiles(child).isNotEmpty() &&
                prefixes.any { child.name.startsWith(it) }
            ) {
                evictCachesForPrefixLocked(child.path)
                val _ = child.deleteRecursively()
            }
        }
    }

    /** Total bytes currently stored on disk across all segments and legacy logs for [accountKey]. */
    fun totalBytesOnDisk(accountKey: String): Long = synchronized(lock) {
        orderedLogFiles(dirForAccount(accountKey)).sumOf { it.length() }
    }

    /** Total bytes currently stored on disk across all canonical and legacy account directories. */
    fun totalBytesOnDisk(): Long = synchronized(lock) {
        discoverAllAccountDirsLocked().sumOf { entry ->
            orderedLogFiles(entry.accountDir).sumOf { it.length().coerceAtLeast(0L) }
        }
    }

    /**
     * Total bytes stored under legacy flat `chat_logs/<account>/` directories that cannot be
     * attributed to a canonical `<gridCacheKey>` parent directory.
     */
    fun sharedLegacyBytesOnDisk(): Long = synchronized(lock) {
        discoverAllAccountDirsLocked()
            .asSequence()
            .filter { it.gridKey == null }
            .sumOf { entry -> orderedLogFiles(entry.accountDir).sumOf { it.length().coerceAtLeast(0L) } }
    }

    /** Per-grid chat transcript bytes across canonical `chat_logs/<gridCacheKey>/<accountHash>/` dirs. */
    fun perGridBytesOnDisk(): Map<String, Long> = synchronized(lock) {
        val byGrid = LinkedHashMap<String, Long>()
        for (entry in discoverAllAccountDirsLocked()) {
            val gridKey = entry.gridKey ?: continue
            val bytes = orderedLogFiles(entry.accountDir).sumOf { it.length().coerceAtLeast(0L) }
            if (bytes > 0L) {
                byGrid[gridKey] = (byGrid[gridKey] ?: 0L) + bytes
            }
        }
        byGrid
    }

    /**
     * Reclaims up to [bytesToFree] bytes by deleting older non-active segment files, prioritizing
     * inactive accounts first and never deleting any account's latest active segment.
     */
    fun reclaimBytes(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        return synchronized(lock) {
            reclaimOlderSegmentsLocked(bytesToFree = bytesToFree, protectedAccountDir = null)
        }
    }

    internal fun logFilesForAccount(accountKey: String): List<File> = synchronized(lock) {
        orderedLogFiles(dirForAccount(accountKey))
    }

    internal fun fileForAccount(accountKey: String): File = legacyFile(dirForAccount(accountKey))

    fun migrateLegacyAccountIfNeeded(accountKey: String, legacyAccountKey: String?) = synchronized(lock) {
        migrateLegacyIfNeeded(accountKey, legacyAccountKey)
    }

    private fun dirForAccount(accountKey: String): File {
        val parsed = parseCanonicalAccountScope(accountKey)
        if (parsed != null) {
            val (gridScope, accountHash) = parsed
            return File(File(rootDir, gridScope), accountHash)
        }
        return File(rootDir, sanitizeKey(accountKey))
    }

    private fun legacyDirForAccount(legacyAccountKey: String): File = File(rootDir, sanitizeKey(legacyAccountKey))

    private fun clearAccountDir(accountDir: File) {
        evictCachesForPrefixLocked(accountDir.path)
        for (file in orderedLogFiles(accountDir)) {
            if (file.exists()) {
                val _ = file.delete()
            }
        }
        val idxFile = indexFile(accountDir)
        if (idxFile.exists()) {
            val _ = idxFile.delete()
        }
        pruneEmptyParents(accountDir)
    }

    private fun migrateLegacyIfNeeded(accountKey: String, legacyAccountKey: String?) {
        if (legacyAccountKey.isNullOrBlank()) return
        val canonicalDir = dirForAccount(accountKey)
        val legacyDir = legacyDirForAccount(legacyAccountKey)
        if (legacyDir == canonicalDir || !legacyDir.isDirectory) return
        val legacyFiles = orderedLogFiles(legacyDir)
        if (legacyFiles.isEmpty()) return
        if (orderedLogFiles(canonicalDir).isNotEmpty()) return
        val _ = canonicalDir.mkdirs()
        for (src in legacyFiles) {
            val dest = File(canonicalDir, src.name)
            val moved = src.renameTo(dest)
            if (!moved) {
                try {
                    val _ = src.copyTo(dest, overwrite = false)
                    val _ = src.delete()
                } catch (_: Exception) {
                    // Best-effort migration; leave legacy file intact if copy fails.
                }
            }
        }
        val legacyIdx = indexFile(legacyDir)
        if (legacyIdx.exists()) {
            val _ = legacyIdx.delete()
        }
        evictCachesForPrefixLocked(legacyDir.path)
        evictCachesForPrefixLocked(canonicalDir.path)
        pruneEmptyParents(legacyDir)
    }

    private fun pruneEmptyParents(dir: File?) {
        var current = dir
        while (current != null && current != rootDir) {
            val children = current.listFiles()
            if (children == null || children.isNotEmpty()) break
            if (!current.delete()) break
            current = current.parentFile
        }
    }

    private fun legacyFile(accountDir: File): File = File(accountDir, LEGACY_FILENAME)

    private fun segmentFile(accountDir: File, id: Long): File = File(accountDir, String.format(Locale.US, "segment-%012d.log", id))

    private fun numberedSegments(accountDir: File): List<File> {
        val listed = accountDir.listFiles() ?: return emptyList()
        return listed
            .mapNotNull { file ->
                if (!file.isFile) return@mapNotNull null
                val id = parseSegmentId(file.name) ?: return@mapNotNull null
                id to file
            }.sortedBy { it.first }
            .map { it.second }
    }

    private fun orderedLogFiles(accountDir: File): List<File> {
        if (!accountDir.isDirectory) return emptyList()
        val files = ArrayList<File>()
        val legacy = legacyFile(accountDir)
        if (legacy.isFile) {
            files.add(legacy)
        }
        files.addAll(numberedSegments(accountDir))
        return files
    }

    private data class AccountDirEntry(
        val accountDir: File,
        val gridKey: String?,
    )

    private data class TrimmableSegment(
        val file: File,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val isActiveAccount: Boolean,
    )

    private fun discoverAllAccountDirsLocked(): List<AccountDirEntry> {
        if (!rootDir.isDirectory) return emptyList()
        val children = rootDir.listFiles() ?: return emptyList()
        val out = ArrayList<AccountDirEntry>()
        for (child in children) {
            if (!child.isDirectory) continue
            if (orderedLogFiles(child).isNotEmpty()) {
                out.add(AccountDirEntry(accountDir = child, gridKey = null))
            }
            val grandChildren = child.listFiles() ?: continue
            val gridKey = GridCacheKey.sanitize(child.name)
            for (grandChild in grandChildren) {
                if (grandChild.isDirectory && orderedLogFiles(grandChild).isNotEmpty()) {
                    out.add(AccountDirEntry(accountDir = grandChild, gridKey = gridKey))
                }
            }
        }
        return out
    }

    private fun resolveActiveSegmentLocked(accountDir: File): File? {
        val files = orderedLogFiles(accountDir)
        if (files.isEmpty()) return null
        val tracked = activeSegments[accountDir.path]
        if (tracked != null && tracked.isFile && tracked.parentFile == accountDir) {
            return tracked
        }
        return files.last()
    }

    private fun enforceGlobalCapLocked(protectedAccountDir: File?) {
        if (effectiveMaxGlobalLogBytes <= 0L) return
        val totalBytes = discoverAllAccountDirsLocked().sumOf { entry ->
            orderedLogFiles(entry.accountDir).sumOf { it.length().coerceAtLeast(0L) }
        }
        val overflow = (totalBytes - effectiveMaxGlobalLogBytes).coerceAtLeast(0L)
        if (overflow <= 0L) return
        val _ = reclaimOlderSegmentsLocked(bytesToFree = overflow, protectedAccountDir = protectedAccountDir)
    }

    private fun reclaimOlderSegmentsLocked(
        bytesToFree: Long,
        protectedAccountDir: File?,
    ): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val candidates = ArrayList<TrimmableSegment>()
        for (entry in discoverAllAccountDirsLocked()) {
            val files = orderedLogFiles(entry.accountDir)
            if (files.size <= 1) continue
            val activeSegment = resolveActiveSegmentLocked(entry.accountDir) ?: files.last()
            val isActiveAccount = entry.accountDir.path in activeSegments ||
                (protectedAccountDir != null && entry.accountDir.path == protectedAccountDir.path)
            for (file in files) {
                if (file == activeSegment) continue
                candidates.add(
                    TrimmableSegment(
                        file = file,
                        sizeBytes = file.length().coerceAtLeast(0L),
                        lastModifiedMs = file.lastModified(),
                        isActiveAccount = isActiveAccount,
                    ),
                )
            }
        }
        if (candidates.isEmpty()) return PurgeResult()
        candidates.sortWith(
            compareBy<TrimmableSegment> { it.isActiveAccount }
                .thenBy { it.lastModifiedMs }
                .thenBy { it.file.absolutePath },
        )
        var filesRemoved = 0
        var bytesFreed = 0L
        val touchedDirs = LinkedHashSet<File>()
        for (candidate in candidates) {
            if (bytesFreed >= bytesToFree) break
            if (runCatching { candidate.file.delete() }.getOrDefault(false)) {
                val _ = sealedSummaries.remove(candidate.file.path)
                val _ = activeSummaries.remove(candidate.file.path)
                candidate.file.parentFile?.let { val _ = touchedDirs.add(it) }
                filesRemoved++
                bytesFreed += candidate.sizeBytes
            }
        }
        for (dir in touchedDirs) {
            val active = resolveActiveSegmentLocked(dir)
            rewriteSegmentIndexLocked(dir, active)
        }
        return PurgeResult(filesRemoved = filesRemoved, bytesFreed = bytesFreed)
    }

    private fun pruneOldSegments(accountDir: File, activeSegment: File): Boolean {
        val files = orderedLogFiles(accountDir)
        if (files.size <= 1) return false
        var totalBytes = files.sumOf { it.length() }
        var remaining = files.size
        var prunedAny = false
        for (file in files) {
            if (remaining <= 1 || totalBytes <= effectiveMaxLogBytes) break
            if (file == activeSegment) continue
            val len = file.length()
            if (file.delete()) {
                val _ = sealedSummaries.remove(file.path)
                val _ = activeSummaries.remove(file.path)
                totalBytes -= len
                remaining--
                prunedAny = true
            }
        }
        return prunedAny
    }

    private data class SegmentSummary(
        val fileSizeBytes: Long,
        val lastModifiedMs: Long,
        val recordCount: Int,
        val channelCounts: Map<String, Int>,
        val channelLabels: Map<String, String>,
    )

    private class MutableSegmentSummary {
        var fileSizeBytes: Long = 0L
        var lastModifiedMs: Long = 0L
        var recordCount: Int = 0
        val channelCounts = HashMap<String, Int>()
        val channelLabels = LinkedHashMap<String, String>()

        fun record(record: ChatLogRecord, newSizeBytes: Long, newLastModifiedMs: Long) {
            recordCount++
            val key = record.channelKey
            if (key.isNotBlank()) {
                channelCounts[key] = (channelCounts[key] ?: 0) + 1
                if (key !in channelLabels) {
                    channelLabels[key] = record.channelLabel.ifBlank { key }
                }
            }
            fileSizeBytes = newSizeBytes
            lastModifiedMs = newLastModifiedMs
        }

        fun toImmutable(fileSizeBytes: Long, lastModifiedMs: Long): SegmentSummary = SegmentSummary(
            fileSizeBytes = fileSizeBytes,
            lastModifiedMs = lastModifiedMs,
            recordCount = recordCount,
            channelCounts = HashMap(channelCounts),
            channelLabels = LinkedHashMap(channelLabels),
        )
    }

    private data class SegmentSnapshot(
        val file: File,
        val length: Long,
        val lastModifiedMs: Long,
        val isActive: Boolean,
        val cachedSummary: SegmentSummary?,
    )

    private fun indexFile(accountDir: File): File = File(accountDir, SEGMENT_INDEX_FILENAME)

    private fun evictCachesForPrefixLocked(prefixPath: String) {
        val childPrefix = "$prefixPath${File.separator}"
        val _ = activeSegments.keys.removeAll { it == prefixPath || it.startsWith(childPrefix) }
        val _ = activeSummaries.keys.removeAll { it == prefixPath || it.startsWith(childPrefix) }
        val _ = loadedIndexDirs.removeAll { it == prefixPath || it.startsWith(childPrefix) }
        for (key in sealedSummaries.keys) {
            if (key == prefixPath || key.startsWith(childPrefix)) {
                val _ = sealedSummaries.remove(key)
            }
        }
    }

    private fun ensureSegmentIndexLoadedLocked(accountDir: File) {
        if (!loadedIndexDirs.add(accountDir.path)) return
        val idxFile = indexFile(accountDir)
        if (!idxFile.isFile) return
        val _ = runCatching {
            idxFile.bufferedReader(Charsets.UTF_8).useLines { seq ->
                for (line in seq) {
                    val parsed = decodeSegmentIndexLine(line) ?: continue
                    val targetFile = File(accountDir, parsed.first)
                    sealedSummaries[targetFile.path] = parsed.second
                }
            }
        }
    }

    private fun appendSegmentIndexEntryLocked(
        accountDir: File,
        fileName: String,
        summary: SegmentSummary,
    ) {
        val idxFile = indexFile(accountDir)
        val lineBytes = "${encodeSegmentIndexLine(fileName, summary)}\n".toByteArray(Charsets.UTF_8)
        val _ = runCatching {
            FileOutputStream(idxFile, true).use { out ->
                out.write(lineBytes)
            }
        }
    }

    private fun rewriteSegmentIndexLocked(accountDir: File, activeSegment: File?) {
        val idxFile = indexFile(accountDir)
        val files = orderedLogFiles(accountDir)
        val entries = ArrayList<Pair<String, SegmentSummary>>()
        for (file in files) {
            if (file == activeSegment) continue
            val summary = sealedSummaries[file.path] ?: continue
            if (summary.fileSizeBytes == file.length() && summary.lastModifiedMs == file.lastModified()) {
                entries.add(file.name to summary)
            }
        }
        if (entries.isEmpty()) {
            if (idxFile.exists()) {
                val _ = idxFile.delete()
            }
            return
        }
        val _ = runCatching {
            val tmpFile = File(accountDir, "$SEGMENT_INDEX_FILENAME.tmp")
            BufferedWriter(OutputStreamWriter(FileOutputStream(tmpFile, false), Charsets.UTF_8)).use { writer ->
                for ((name, summary) in entries) {
                    writer.write(encodeSegmentIndexLine(name, summary))
                    writer.newLine()
                }
            }
            if (!tmpFile.renameTo(idxFile)) {
                val _ = tmpFile.copyTo(idxFile, overwrite = true)
                val _ = tmpFile.delete()
            }
        }
    }

    private fun persistSealedSummaries(
        accountDir: File,
        entries: List<Pair<File, SegmentSummary>>,
    ) {
        synchronized(lock) {
            if (!accountDir.isDirectory) return
            val active = activeSegments[accountDir.path]
            for ((file, summary) in entries) {
                if (file == active || !file.isFile) continue
                if (file.length() == summary.fileSizeBytes && file.lastModified() == summary.lastModifiedMs) {
                    appendSegmentIndexEntryLocked(accountDir, file.name, summary)
                }
            }
        }
    }

    private fun snapshotAccountFiles(
        accountKey: String,
        legacyAccountKey: String?,
    ): List<SegmentSnapshot> = synchronized(lock) {
        migrateLegacyIfNeeded(accountKey, legacyAccountKey)
        val accountDir = dirForAccount(accountKey)
        val files = orderedLogFiles(accountDir)
        if (files.isEmpty()) return emptyList()
        ensureSegmentIndexLoadedLocked(accountDir)
        val trackedActive = activeSegments[accountDir.path]
        val activeFile = trackedActive?.takeIf { it.isFile && it.parentFile == accountDir } ?: files.last()
        files.map { file ->
            val len = file.length().coerceAtLeast(0L)
            val mtime = file.lastModified()
            val isActive = file == activeFile
            val summary =
                if (isActive) {
                    activeSummaries[file.path]
                        ?.takeIf { it.fileSizeBytes == len && it.lastModifiedMs == mtime }
                        ?.toImmutable(len, mtime)
                } else {
                    sealedSummaries[file.path]
                        ?.takeIf { it.fileSizeBytes == len && it.lastModifiedMs == mtime }
                }
            SegmentSnapshot(
                file = file,
                length = len,
                lastModifiedMs = mtime,
                isActive = isActive,
                cachedSummary = summary,
            )
        }
    }

    private inline fun readSnapshotLines(
        snapshot: SegmentSnapshot,
        onLine: (String) -> Unit,
    ): Boolean {
        if (snapshot.length <= 0L) return true
        val _ = diskSegmentReadCount.incrementAndGet()
        return runCatching {
            BufferedReader(
                InputStreamReader(
                    BufferedInputStream(BoundedInputStream(FileInputStream(snapshot.file), snapshot.length)),
                    Charsets.UTF_8,
                ),
            ).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                }
            }
        }.isSuccess
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val byteRead = delegate.read()
            if (byteRead != -1) {
                remaining--
            }
            return byteRead
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val count = delegate.read(b, off, toRead)
            if (count > 0) {
                remaining -= count.toLong()
            }
            return count
        }

        override fun close() {
            delegate.close()
        }
    }

    private class ExportBodySpool(
        private val memoryLimitBytes: Int,
    ) : Closeable {
        private var memBuffer: ByteArrayOutputStream? = ByteArrayOutputStream(minOf(memoryLimitBytes, 4096))
        private var spillFile: File? = null
        private var spillOut: OutputStream? = null

        fun writeLine(lineBytes: ByteArray, lineSepBytes: ByteArray) {
            val mem = memBuffer
            if (mem != null) {
                if (mem.size() + lineBytes.size + lineSepBytes.size <= memoryLimitBytes) {
                    mem.write(lineBytes)
                    mem.write(lineSepBytes)
                    return
                }
                val tmp = Files.createTempFile("linkpoint_chat_export_", ".tmp").toFile()
                val fileOut = FileOutputStream(tmp).buffered()
                mem.writeTo(fileOut)
                memBuffer = null
                spillFile = tmp
                spillOut = fileOut
            }
            val out = spillOut ?: return
            out.write(lineBytes)
            out.write(lineSepBytes)
        }

        fun copyTo(target: OutputStream) {
            val mem = memBuffer
            if (mem != null) {
                mem.writeTo(target)
                return
            }
            spillOut?.flush()
            spillOut?.close()
            spillOut = null
            val tmp = spillFile ?: return
            FileInputStream(tmp).use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    target.write(buf, 0, n)
                }
            }
        }

        override fun close() {
            val _ = runCatching { spillOut?.close() }
            spillOut = null
            memBuffer = null
            val tmp = spillFile
            spillFile = null
            if (tmp != null && tmp.exists()) {
                val _ = tmp.delete()
            }
        }
    }

    private fun hasFullHydrationWindow(
        accumulated: Map<String, ArrayDeque<ChatLogRecord>>,
        lastTimestamp: Map<String, Long>,
        maxPerChannel: Int,
        maxThreads: Int,
    ): Boolean {
        if ((accumulated[CHANNEL_LOCAL]?.size ?: 0) < maxPerChannel) return false
        val topThreads = accumulated.keys
            .asSequence()
            .filter { it != CHANNEL_LOCAL }
            .sortedByDescending { lastTimestamp[it] ?: Long.MIN_VALUE }
            .take(maxThreads)
            .toList()
        if (topThreads.size < maxThreads) return false
        return topThreads.all { (accumulated[it]?.size ?: 0) >= maxPerChannel }
    }

    companion object {
        const val CHANNEL_ALL = "all"
        const val CHANNEL_LOCAL = "local"
        const val DEFAULT_HYDRATION_MAX_PER_CHANNEL = 50
        const val DEFAULT_HYDRATION_MAX_THREADS = 20
        const val DEFAULT_DISPLAY_WINDOW = 500
        const val CONSTRAINED_DISPLAY_WINDOW = 200
        const val DEFAULT_MAX_LOG_BYTES = DeviceTierDefaults.DEFAULT_CHAT_LOG_MAX_BYTES
        const val DEFAULT_GLOBAL_MAX_LOG_BYTES = DeviceTierDefaults.DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES
        const val DEFAULT_SEGMENT_BYTES = 256L * 1024L
        internal const val LEGACY_FILENAME = "transcript.log"
        private const val SEGMENT_INDEX_FILENAME = "segments.idx"
        private const val EXPORT_SPOOL_MEMORY_LIMIT_BYTES = 64 * 1024
        private val SEGMENT_FILE_REGEX = Regex("^segment-(\\d+)\\.log$")
        private val exportTimeFmt: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        private val CANONICAL_HASH_REGEX = Regex("^[0-9a-f]{64}$")

        private fun parseSegmentId(name: String): Long? = SEGMENT_FILE_REGEX.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

        private fun encodeSegmentIndexLine(fileName: String, summary: SegmentSummary): String = buildString {
            append(esc(fileName))
            append('\t')
            append(summary.fileSizeBytes)
            append('\t')
            append(summary.lastModifiedMs)
            append('\t')
            append(summary.recordCount)
            for ((key, label) in summary.channelLabels) {
                val count = summary.channelCounts[key] ?: 0
                append('\t')
                append(esc(key))
                append('\t')
                append(count)
                append('\t')
                append(esc(label))
            }
        }

        private fun decodeSegmentIndexLine(line: String): Pair<String, SegmentSummary>? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 4 || (parts.size - 4) % 3 != 0) return null
            val fileName = unesc(parts[0])
            if (fileName.isBlank()) return null
            val sizeBytes = parts[1].toLongOrNull() ?: return null
            val lastModMs = parts[2].toLongOrNull() ?: return null
            val recordCount = parts[3].toIntOrNull() ?: return null
            val channelCounts = HashMap<String, Int>()
            val channelLabels = LinkedHashMap<String, String>()
            var idx = 4
            while (idx + 2 < parts.size) {
                val key = unesc(parts[idx])
                val count = parts[idx + 1].toIntOrNull() ?: return null
                val label = unesc(parts[idx + 2])
                if (key.isNotBlank()) {
                    channelCounts[key] = count
                    channelLabels[key] = label.ifBlank { key }
                }
                idx += 3
            }
            return fileName to SegmentSummary(
                fileSizeBytes = sizeBytes,
                lastModifiedMs = lastModMs,
                recordCount = recordCount,
                channelCounts = channelCounts,
                channelLabels = channelLabels,
            )
        }

        fun sanitizeKey(raw: String): String = raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "default" }

        /**
         * Splits a canonical `<gridCacheKey>_<64-hex-sha256>` account scope into
         * `(gridCacheKey, accountHash)`, or returns `null` if [accountKey] is not in canonical form.
         */
        internal fun parseCanonicalAccountScope(accountKey: String): Pair<String, String>? {
            val trimmed = accountKey.trim().lowercase(Locale.US)
            val sepIdx = trimmed.lastIndexOf('_')
            if (sepIdx <= 0 || sepIdx >= trimmed.length - 1) return null
            val hashPart = trimmed.substring(sepIdx + 1)
            if (!CANONICAL_HASH_REGEX.matches(hashPart)) return null
            val gridPart = trimmed.substring(0, sepIdx)
            val safeGrid = GridCacheKey.sanitize(gridPart)
            return safeGrid to hashPart
        }

        private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

        private fun unesc(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        '\\' -> sb.append('\\')
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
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

        fun encodeRecord(r: ChatLogRecord): String = "${r.timestampMs}\t${esc(r.channelKey)}\t${esc(r.channelLabel)}\t${esc(r.senderName)}\t${if (r.outgoing) "1" else "0"}\t${esc(r.message)}"

        fun decodeRecord(line: String): ChatLogRecord? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 6) return null
            val ts = parts[0].toLongOrNull() ?: return null
            return ChatLogRecord(
                timestampMs = ts,
                channelKey = unesc(parts[1]),
                channelLabel = unesc(parts[2]),
                senderName = unesc(parts[3]),
                outgoing = parts[4] == "1",
                message = unesc(parts[5]),
            )
        }

        private fun matchesRecord(
            rec: ChatLogRecord,
            normalizedQuery: String,
            channelKey: String,
        ): Boolean {
            val channelOk = channelKey == CHANNEL_ALL || rec.channelKey == channelKey
            if (!channelOk) return false
            if (normalizedQuery.isEmpty()) return true
            return rec.message.lowercase(Locale.US).contains(normalizedQuery) ||
                rec.senderName.lowercase(Locale.US).contains(normalizedQuery) ||
                rec.channelLabel.lowercase(Locale.US).contains(normalizedQuery)
        }

        /** Ordered list of distinct channels (`channelKey to displayLabel`) present in [records]. */
        fun channels(records: List<ChatLogRecord>): List<Pair<String, String>> {
            val map = LinkedHashMap<String, String>()
            map[CHANNEL_ALL] = "All"
            for (r in records) {
                if (r.channelKey.isNotBlank()) {
                    map[r.channelKey] = r.channelLabel.ifBlank { r.channelKey }
                }
            }
            return map.entries.map { it.key to it.value }
        }

        /** Pure case-insensitive search and channel filter over loaded [records]. */
        fun filter(
            records: List<ChatLogRecord>,
            query: String,
            channelKey: String = CHANNEL_ALL,
        ): List<ChatLogRecord> {
            val q = query.trim().lowercase(Locale.US)
            return records.filter { rec -> matchesRecord(rec, q, channelKey) }
        }

        private fun formatRecordLine(r: ChatLogRecord): String {
            val ts =
                Instant.ofEpochMilli(r.timestampMs)
                    .atZone(ZoneId.systemDefault())
                    .format(exportTimeFmt)
            val dir = if (r.outgoing) "You" else r.senderName.ifBlank { "Unknown" }
            return "[$ts] [${r.channelLabel}] $dir: ${r.message}"
        }

        /** Format filtered chat log records as a clean UTF-8 plain-text transcript for export/sharing. */
        fun formatPlainTextExport(
            records: List<ChatLogRecord>,
            accountLabel: String,
            channelLabel: String = "All Channels",
        ): String = buildString {
            appendLine("# Linkpoint Chat Log — $accountLabel ($channelLabel)")
            appendLine("# Entries: ${records.size}")
            appendLine()
            for (r in records) {
                appendLine(formatRecordLine(r))
            }
        }
    }
}
