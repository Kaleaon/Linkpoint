package app.linkpoint.viewer.data

import android.content.Context
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A single heard-track record persisted in the local track journal when [app.linkpoint.viewer.audio.StreamPlayer]
 * emits a non-empty ICY or MediaMetadata title.
 */
data class TrackJournalEntry(
    val id: String,
    val title: String,
    val station: String? = null,
    val streamUrl: String,
    val recordedAtMs: Long,
    val parcelName: String? = null,
    val regionName: String? = null,
)

/**
 * A resident-saved DJ, club, or radio stream bookmark that can be replayed from `SoundScreen` or
 * browsed and played from Android Auto's Favorites folder.
 */
data class StreamBookmark(
    val id: String,
    val label: String,
    val url: String,
    val createdAtMs: Long,
    val lastPlayedAtMs: Long? = null,
)

/** Immutable snapshot of persisted track history (newest-first) and stream bookmarks. */
data class StreamLibrarySnapshot(
    val trackJournal: List<TrackJournalEntry> = emptyList(),
    val bookmarks: List<StreamBookmark> = emptyList(),
)

/**
 * Clean-room `org.json` codec and pure journal/bookmark transformation helpers for [StreamLibraryStore].
 *
 * Enforces fail-closed decoding: malformed JSON, unsupported schema versions, or non-object roots
 * return `null` instead of throwing. Bookmark URLs are validated with
 * [StreamUrlResolver.isPlayableHttpUrl] and [ParcelMediaHttpGuard.isAllowedParcelMediaUrl].
 */
object StreamLibraryCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val MAX_JOURNAL_ENTRIES: Int = 200
    const val MAX_BOOKMARKS: Int = 200

    private const val FIELD_SCHEMA_VERSION = "schemaVersion"
    private const val FIELD_TRACK_JOURNAL = "trackJournal"
    private const val FIELD_BOOKMARKS = "bookmarks"

    private const val FIELD_ID = "id"
    private const val FIELD_TITLE = "title"
    private const val FIELD_STATION = "station"
    private const val FIELD_STREAM_URL = "streamUrl"
    private const val FIELD_RECORDED_AT_MS = "recordedAtMs"
    private const val FIELD_PARCEL_NAME = "parcelName"
    private const val FIELD_REGION_NAME = "regionName"

    private const val FIELD_LABEL = "label"
    private const val FIELD_URL = "url"
    private const val FIELD_CREATED_AT_MS = "createdAtMs"
    private const val FIELD_LAST_PLAYED_AT_MS = "lastPlayedAtMs"

    fun encode(snapshot: StreamLibrarySnapshot): String {
        val root = JSONObject()
        val _ = root.put(FIELD_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)

        val journalArray = JSONArray()
        for (entry in snapshot.trackJournal.take(MAX_JOURNAL_ENTRIES)) {
            val obj = JSONObject()
            val _ = obj.put(FIELD_ID, entry.id)
            val _ = obj.put(FIELD_TITLE, entry.title)
            entry.station?.let { val _ = obj.put(FIELD_STATION, it) }
            val _ = obj.put(FIELD_STREAM_URL, entry.streamUrl)
            val _ = obj.put(FIELD_RECORDED_AT_MS, entry.recordedAtMs)
            entry.parcelName?.let { val _ = obj.put(FIELD_PARCEL_NAME, it) }
            entry.regionName?.let { val _ = obj.put(FIELD_REGION_NAME, it) }
            val _ = journalArray.put(obj)
        }
        val _ = root.put(FIELD_TRACK_JOURNAL, journalArray)

        val bookmarksArray = JSONArray()
        for (bookmark in snapshot.bookmarks.take(MAX_BOOKMARKS)) {
            val obj = JSONObject()
            val _ = obj.put(FIELD_ID, bookmark.id)
            val _ = obj.put(FIELD_LABEL, bookmark.label)
            val _ = obj.put(FIELD_URL, bookmark.url)
            val _ = obj.put(FIELD_CREATED_AT_MS, bookmark.createdAtMs)
            bookmark.lastPlayedAtMs?.let { val _ = obj.put(FIELD_LAST_PLAYED_AT_MS, it) }
            val _ = bookmarksArray.put(obj)
        }
        val _ = root.put(FIELD_BOOKMARKS, bookmarksArray)

        return root.toString(2)
    }

    /**
     * Decodes a persisted JSON string into a [StreamLibrarySnapshot], or returns `null` when the
     * payload is malformed, uses an unsupported schema version, or lacks valid top-level arrays.
     */
    fun decode(raw: String): StreamLibrarySnapshot? = runCatching {
        val root = JSONObject(raw)
        if (!root.has(FIELD_SCHEMA_VERSION)) return@runCatching null
        val version = root.optInt(FIELD_SCHEMA_VERSION, -1)
        if (version != CURRENT_SCHEMA_VERSION) return@runCatching null

        val journalArray = root.optJSONArray(FIELD_TRACK_JOURNAL) ?: return@runCatching null
        val bookmarksArray = root.optJSONArray(FIELD_BOOKMARKS) ?: return@runCatching null

        val journal = buildList {
            for (i in 0 until journalArray.length()) {
                if (size >= MAX_JOURNAL_ENTRIES) break
                val obj = journalArray.optJSONObject(i) ?: continue
                val id = obj.optNonBlankString(FIELD_ID) ?: continue
                val title = obj.optNonBlankString(FIELD_TITLE) ?: continue
                val streamUrl = obj.optString(FIELD_STREAM_URL, "").trim()
                if (!obj.has(FIELD_RECORDED_AT_MS)) continue
                val recordedAtMs = obj.optLong(FIELD_RECORDED_AT_MS, Long.MIN_VALUE)
                if (recordedAtMs == Long.MIN_VALUE) continue
                add(
                    TrackJournalEntry(
                        id = id,
                        title = title,
                        station = obj.optNonBlankString(FIELD_STATION),
                        streamUrl = streamUrl,
                        recordedAtMs = recordedAtMs,
                        parcelName = obj.optNonBlankString(FIELD_PARCEL_NAME),
                        regionName = obj.optNonBlankString(FIELD_REGION_NAME),
                    ),
                )
            }
        }

        val bookmarks = buildList {
            for (i in 0 until bookmarksArray.length()) {
                if (size >= MAX_BOOKMARKS) break
                val obj = bookmarksArray.optJSONObject(i) ?: continue
                val id = obj.optNonBlankString(FIELD_ID) ?: continue
                val label = obj.optNonBlankString(FIELD_LABEL) ?: continue
                val url = obj.optNonBlankString(FIELD_URL) ?: continue
                if (!isAllowedBookmarkUrl(url)) continue
                if (!obj.has(FIELD_CREATED_AT_MS)) continue
                val createdAtMs = obj.optLong(FIELD_CREATED_AT_MS, Long.MIN_VALUE)
                if (createdAtMs == Long.MIN_VALUE) continue
                val lastPlayedAtMs = if (obj.has(FIELD_LAST_PLAYED_AT_MS) && !obj.isNull(FIELD_LAST_PLAYED_AT_MS)) {
                    obj.optLong(FIELD_LAST_PLAYED_AT_MS, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
                } else {
                    null
                }
                add(
                    StreamBookmark(
                        id = id,
                        label = label,
                        url = url,
                        createdAtMs = createdAtMs,
                        lastPlayedAtMs = lastPlayedAtMs,
                    ),
                )
            }
        }

        StreamLibrarySnapshot(trackJournal = journal, bookmarks = bookmarks)
    }.getOrNull()

    /** True when [url] passes both [StreamUrlResolver.isPlayableHttpUrl] and [ParcelMediaHttpGuard]. */
    fun isAllowedBookmarkUrl(url: String): Boolean {
        val clean = url.trim()
        return StreamUrlResolver.isPlayableHttpUrl(clean) &&
            ParcelMediaHttpGuard.isAllowedParcelMediaUrl(clean)
    }

    /**
     * Prepends a new [TrackJournalEntry] to [journal] (newest-first), deduplicating consecutive
     * identical titles on the same stream URL and trimming the journal to [maxEntries].
     */
    fun appendTrack(
        journal: List<TrackJournalEntry>,
        title: String,
        station: String?,
        streamUrl: String,
        recordedAtMs: Long,
        parcelName: String?,
        regionName: String?,
        maxEntries: Int = MAX_JOURNAL_ENTRIES,
        idGenerator: () -> String = { UUID.randomUUID().toString() },
    ): List<TrackJournalEntry> {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return journal
        val cleanUrl = streamUrl.trim()
        val cleanStation = station?.trim()?.takeIf { it.isNotEmpty() }
        val cleanParcel = parcelName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotEmpty() }

        val latest = journal.firstOrNull()
        if (latest != null && latest.title == cleanTitle && latest.streamUrl == cleanUrl) {
            if (latest.station == null && cleanStation != null) {
                return listOf(latest.copy(station = cleanStation)) + journal.drop(1)
            }
            return journal
        }

        val entry = TrackJournalEntry(
            id = idGenerator(),
            title = cleanTitle,
            station = cleanStation,
            streamUrl = cleanUrl,
            recordedAtMs = recordedAtMs,
            parcelName = cleanParcel,
            regionName = cleanRegion,
        )
        return (listOf(entry) + journal).take(maxEntries.coerceAtLeast(1))
    }

    private fun JSONObject.optNonBlankString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().takeIf { it.isNotEmpty() }
    }
}

/**
 * Atomic disk store for the local track journal and saved stream bookmarks.
 *
 * Writes go to a sibling temporary file (`<name>.tmp`) and are renamed into place so a crash
 * mid-write never leaves a torn JSON file. Loads fail closed and return an empty
 * [StreamLibrarySnapshot] when the file is absent, unreadable, or corrupt.
 */
class StreamLibraryStore(
    private val storageFile: File,
) {
    private val lock = Any()

    /**
     * Loads the persisted [StreamLibrarySnapshot] from disk.
     * Never throws; returns an empty snapshot when the file is missing or corrupt.
     */
    fun load(): StreamLibrarySnapshot = synchronized(lock) {
        if (!storageFile.isFile) return StreamLibrarySnapshot()
        val raw = runCatching { storageFile.readText(Charsets.UTF_8) }.getOrNull()
            ?: return StreamLibrarySnapshot()
        StreamLibraryCodec.decode(raw) ?: StreamLibrarySnapshot()
    }

    /**
     * Atomically writes [snapshot] to disk via a sibling temp file.
     * Returns `false` on any I/O failure without destroying a previously saved file.
     */
    fun save(snapshot: StreamLibrarySnapshot): Boolean = synchronized(lock) {
        runCatching {
            val dir = storageFile.parentFile ?: return@runCatching false
            if (!dir.isDirectory && !dir.mkdirs()) return@runCatching false
            val tmp = File(dir, storageFile.name + TMP_SUFFIX)
            val encoded = StreamLibraryCodec.encode(snapshot)
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(storageFile)) {
                val _ = storageFile.delete()
                if (!tmp.renameTo(storageFile)) {
                    val _ = tmp.delete()
                    return@runCatching false
                }
            }
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val FILE_NAME = "stream_library.json"
        private const val TMP_SUFFIX = ".tmp"

        fun defaultFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)
    }
}
