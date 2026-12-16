package app.linkpoint.viewer.data

import app.linkpoint.core.cache.GridCacheKey
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
) {
    @Volatile
    private var effectiveMaxLogBytes: Long = maxLogBytes.coerceAtLeast(0L)
    private val effectiveMaxSegmentBytes: Long = maxSegmentBytes.coerceAtLeast(1L)
    private val lock = Any()
    private val activeSegments = HashMap<String, File>()

    internal val maxLogBytes: Long get() = effectiveMaxLogBytes

    /**
     * Update the per-account rolling transcript byte ceiling in place and prune any tracked
     * account directories whose segments exceed the lowered cap.
     */
    fun updateMaxLogBytes(newMaxLogBytes: Long) {
        val clamped = newMaxLogBytes.coerceAtLeast(0L)
        synchronized(lock) {
            val previous = effectiveMaxLogBytes
            effectiveMaxLogBytes = clamped
            if (clamped < previous) {
                for ((_, activeSegment) in activeSegments) {
                    val accountDir = activeSegment.parentFile ?: continue
                    if (accountDir.isDirectory) {
                        pruneOldSegments(accountDir, activeSegment)
                    }
                }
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
        synchronized(lock) {
            migrateLegacyIfNeeded(accountKey, legacyAccountKey)
            val accountDir = dirForAccount(accountKey)
            val cacheKey = accountDir.path
            val _ = accountDir.mkdirs()
            val lineBytes = "${encodeRecord(record.copy(message = cleanMsg))}\n".toByteArray(Charsets.UTF_8)

            var rotated = false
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
                val nextId = (parseSegmentId(active.name) ?: 0L) + 1L
                active = segmentFile(accountDir, nextId)
                rotated = true
            }
            activeSegments[cacheKey] = active

            FileOutputStream(active, true).use { out ->
                out.write(lineBytes)
            }

            if (rotated) {
                pruneOldSegments(accountDir, active)
            }
        }
    }

    fun loadAll(
        accountKey: String,
        legacyAccountKey: String? = null,
    ): List<ChatLogRecord> = synchronized(lock) {
        migrateLegacyIfNeeded(accountKey, legacyAccountKey)
        val files = orderedLogFiles(dirForAccount(accountKey))
        if (files.isEmpty()) return emptyList()
        val records = ArrayList<ChatLogRecord>()
        for (file in files) {
            val _ = runCatching {
                file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    for (line in seq) {
                        decodeRecord(line)?.let { records.add(it) }
                    }
                }
            }
        }
        records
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
        return synchronized(lock) {
            migrateLegacyIfNeeded(accountKey, legacyAccountKey)
            val files = orderedLogFiles(dirForAccount(accountKey))
            if (files.isEmpty()) return emptyMap()

            val accumulated = LinkedHashMap<String, ArrayDeque<ChatLogRecord>>()
            val lastTimestamp = HashMap<String, Long>()

            for (file in files.asReversed()) {
                val segPerChannel = HashMap<String, ArrayDeque<ChatLogRecord>>()
                val _ = runCatching {
                    file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                        for (line in seq) {
                            val record = decodeRecord(line) ?: continue
                            val key = record.channelKey
                            if (key.isBlank()) continue
                            val prevTs = lastTimestamp[key] ?: Long.MIN_VALUE
                            if (record.timestampMs >= prevTs) {
                                lastTimestamp[key] = record.timestampMs
                            }
                            val alreadyHave = accumulated[key]?.size ?: 0
                            val needed = maxPerChannel - alreadyHave
                            if (needed <= 0) continue
                            val deque = segPerChannel.getOrPut(key) { ArrayDeque(minOf(needed, 16)) }
                            if (deque.size >= needed) {
                                val _ = deque.removeFirst()
                            }
                            deque.addLast(record)
                        }
                    }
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
            result
        }
    }

    /**
     * Streams segments newest-first to produce a bounded newest-first display window, channel
     * index, and total counts without loading all decoded records into memory at once.
     */
    fun loadWindow(
        accountKey: String,
        query: String = "",
        channelKey: String = CHANNEL_ALL,
        limit: Int = DEFAULT_DISPLAY_WINDOW,
        legacyAccountKey: String? = null,
    ): ChatLogWindow = synchronized(lock) {
        migrateLegacyIfNeeded(accountKey, legacyAccountKey)
        val effectiveLimit = limit.coerceAtLeast(0)
        val files = orderedLogFiles(dirForAccount(accountKey))
        if (files.isEmpty()) {
            return ChatLogWindow(
                records = emptyList(),
                totalStoredCount = 0,
                totalMatchingCount = 0,
                channels = listOf(CHANNEL_ALL to "All"),
                hasMore = false,
            )
        }

        val collected = ArrayList<ChatLogRecord>(minOf(effectiveLimit, 64))
        val channelMap = LinkedHashMap<String, String>()
        channelMap[CHANNEL_ALL] = "All"
        var totalStoredCount = 0
        var totalMatchingCount = 0

        for (file in files.asReversed()) {
            val segmentRecords = ArrayList<ChatLogRecord>()
            val _ = runCatching {
                file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    for (line in seq) {
                        val rec = decodeRecord(line) ?: continue
                        totalStoredCount++
                        if (rec.channelKey.isNotBlank() && rec.channelKey !in channelMap) {
                            channelMap[rec.channelKey] = rec.channelLabel.ifBlank { rec.channelKey }
                        }
                        segmentRecords.add(rec)
                    }
                }
            }
            if (segmentRecords.isEmpty()) continue
            val matched = filter(segmentRecords, query, channelKey)
            totalMatchingCount += matched.size
            if (collected.size < effectiveLimit && matched.isNotEmpty()) {
                val remaining = effectiveLimit - collected.size
                val startIdx = (matched.size - remaining).coerceAtLeast(0)
                for (i in matched.lastIndex downTo startIdx) {
                    collected.add(matched[i])
                }
            }
        }

        ChatLogWindow(
            records = collected,
            totalStoredCount = totalStoredCount,
            totalMatchingCount = totalMatchingCount,
            channels = channelMap.entries.map { it.key to it.value },
            hasMore = totalMatchingCount > collected.size,
        )
    }

    /**
     * Streams matching transcript records directly to [output] as UTF-8 plain text via a
     * [BufferedWriter] without materializing the full export in memory. Does not close [output].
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
    ): Int = synchronized(lock) {
        migrateLegacyIfNeeded(accountKey, legacyAccountKey)
        val files = orderedLogFiles(dirForAccount(accountKey))
        val normalizedQuery = query.trim().lowercase(Locale.US)
        var matchCount = 0

        for (file in files) {
            val _ = runCatching {
                file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    for (line in seq) {
                        val rec = decodeRecord(line) ?: continue
                        if (matchesRecord(rec, normalizedQuery, channelKey)) {
                            matchCount++
                        }
                    }
                }
            }
        }

        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        writer.write("# Linkpoint Chat Log — $accountLabel ($channelLabel)")
        writer.newLine()
        writer.write("# Entries: $matchCount")
        writer.newLine()
        writer.newLine()

        for (file in files) {
            val _ = runCatching {
                file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    for (line in seq) {
                        val rec = decodeRecord(line) ?: continue
                        if (matchesRecord(rec, normalizedQuery, channelKey)) {
                            writer.write(formatRecordLine(rec))
                            writer.newLine()
                        }
                    }
                }
            }
        }
        writer.flush()
        matchCount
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
            activeSegments.keys.removeAll { it == canonicalPrefix || it.startsWith("$canonicalPrefix${File.separator}") }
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
                val _ = activeSegments.remove(child.path)
                val _ = child.deleteRecursively()
            }
        }
    }

    /** Total bytes currently stored on disk across all segments and legacy logs for [accountKey]. */
    fun totalBytesOnDisk(accountKey: String): Long = synchronized(lock) {
        orderedLogFiles(dirForAccount(accountKey)).sumOf { it.length() }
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
        val _ = activeSegments.remove(accountDir.path)
        for (file in orderedLogFiles(accountDir)) {
            if (file.exists()) {
                val _ = file.delete()
            }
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
        val _ = activeSegments.remove(legacyDir.path)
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

    private fun pruneOldSegments(accountDir: File, activeSegment: File) {
        val files = orderedLogFiles(accountDir)
        if (files.size <= 1) return
        var totalBytes = files.sumOf { it.length() }
        var remaining = files.size
        for (file in files) {
            if (remaining <= 1 || totalBytes <= effectiveMaxLogBytes) break
            if (file == activeSegment) continue
            val len = file.length()
            if (file.delete()) {
                totalBytes -= len
                remaining--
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
        const val DEFAULT_MAX_LOG_BYTES = 4L * 1024L * 1024L
        const val DEFAULT_SEGMENT_BYTES = 256L * 1024L
        internal const val LEGACY_FILENAME = "transcript.log"
        private val SEGMENT_FILE_REGEX = Regex("^segment-(\\d+)\\.log$")
        private val exportTimeFmt: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        private val CANONICAL_HASH_REGEX = Regex("^[0-9a-f]{64}$")

        private fun parseSegmentId(name: String): Long? = SEGMENT_FILE_REGEX.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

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
