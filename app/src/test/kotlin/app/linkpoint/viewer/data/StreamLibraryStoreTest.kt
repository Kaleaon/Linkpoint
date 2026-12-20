package app.linkpoint.viewer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StreamLibraryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun codecRoundTripPreservesJournalAndBookmarks() {
        val original = StreamLibrarySnapshot(
            trackJournal = listOf(
                TrackJournalEntry(
                    id = "track-2",
                    title = "Midnight Drive",
                    station = "Neon FM",
                    streamUrl = "https://radio.example/club.mp3",
                    recordedAtMs = 1_700_000_200_000L,
                    parcelName = "Club Neon",
                    regionName = "CyberCity",
                ),
                TrackJournalEntry(
                    id = "track-1",
                    title = "Private Track",
                    station = null,
                    streamUrl = "https://radio.example/chill.ogg",
                    recordedAtMs = 1_700_000_100_000L,
                    parcelName = null,
                    regionName = null,
                ),
            ),
            bookmarks = listOf(
                StreamBookmark(
                    id = "bm-1",
                    label = "Club Neon DJ",
                    url = "https://radio.example/club.mp3",
                    createdAtMs = 1_700_000_000_000L,
                    lastPlayedAtMs = 1_700_000_300_000L,
                ),
                StreamBookmark(
                    id = "bm-2",
                    label = "Ambient Lounge",
                    url = "https://somafm.example/groovesalad.pls",
                    createdAtMs = 1_700_000_050_000L,
                    lastPlayedAtMs = null,
                ),
            ),
        )

        val encoded = StreamLibraryCodec.encode(original)
        val decoded = StreamLibraryCodec.decode(encoded)

        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun corruptAndUnsupportedPayloadsFailClosed() {
        assertNull(StreamLibraryCodec.decode("not json at all"))
        assertNull(StreamLibraryCodec.decode("[]"))
        assertNull(StreamLibraryCodec.decode("""{"schemaVersion":99,"trackJournal":[],"bookmarks":[]}"""))
        assertNull(StreamLibraryCodec.decode("""{"schemaVersion":1,"trackJournal":[]}"""))

        val storageFile = File(tempFolder.root, "stream_library.json")
        storageFile.writeText("{corrupt json", Charsets.UTF_8)

        val store = StreamLibraryStore(storageFile)
        val loaded = store.load()
        assertTrue(loaded.trackJournal.isEmpty())
        assertTrue(loaded.bookmarks.isEmpty())
    }

    @Test
    fun atomicSaveAndReloadPersistsWithoutLeavingTempFile() {
        val storageFile = File(tempFolder.root, "nested/stream_library.json")
        val store = StreamLibraryStore(storageFile)
        val snapshot = StreamLibrarySnapshot(
            trackJournal = listOf(
                TrackJournalEntry(
                    id = "t-1",
                    title = "Synthwave Sunset",
                    station = "Retro Radio",
                    streamUrl = "https://retro.example/stream.mp3",
                    recordedAtMs = 1_700_000_500_000L,
                ),
            ),
            bookmarks = listOf(
                StreamBookmark(
                    id = "b-1",
                    label = "Retro Radio",
                    url = "https://retro.example/stream.mp3",
                    createdAtMs = 1_700_000_400_000L,
                ),
            ),
        )

        assertTrue(store.save(snapshot))
        assertTrue(storageFile.isFile)
        assertFalse(File(storageFile.parentFile, storageFile.name + ".tmp").exists())
        assertEquals(snapshot, store.load())
    }

    @Test
    fun appendTrackDeduplicatesConsecutiveSameTitleOnSameStreamAndAllowsDifferentStreamOrNonConsecutive() {
        var journal = emptyList<TrackJournalEntry>()
        journal = StreamLibraryCodec.appendTrack(
            journal = journal,
            title = "Track A",
            station = null,
            streamUrl = "https://radio.example/a.mp3",
            recordedAtMs = 1_000L,
            parcelName = "Club A",
            regionName = "Region A",
            idGenerator = { "id-1" },
        )
        // Consecutive duplicate on same URL with new station enriches station without adding duplicate.
        journal = StreamLibraryCodec.appendTrack(
            journal = journal,
            title = "Track A",
            station = "Station A",
            streamUrl = "https://radio.example/a.mp3",
            recordedAtMs = 2_000L,
            parcelName = "Club A",
            regionName = "Region A",
            idGenerator = { "id-2" },
        )
        assertEquals(1, journal.size)
        assertEquals("id-1", journal[0].id)
        assertEquals("Station A", journal[0].station)

        // Same title on a DIFFERENT stream URL is recorded.
        journal = StreamLibraryCodec.appendTrack(
            journal = journal,
            title = "Track A",
            station = "Station B",
            streamUrl = "https://radio.example/b.mp3",
            recordedAtMs = 3_000L,
            parcelName = "Club B",
            regionName = "Region B",
            idGenerator = { "id-3" },
        )
        assertEquals(2, journal.size)
        assertEquals("id-3", journal[0].id)

        // Blank title is ignored.
        journal = StreamLibraryCodec.appendTrack(
            journal = journal,
            title = "   ",
            station = "Station B",
            streamUrl = "https://radio.example/b.mp3",
            recordedAtMs = 4_000L,
            parcelName = null,
            regionName = null,
            idGenerator = { "id-4" },
        )
        assertEquals(2, journal.size)
    }

    @Test
    fun appendTrackEvictsOldestEntriesBeyond200Cap() {
        var journal = emptyList<TrackJournalEntry>()
        for (i in 1..205) {
            journal = StreamLibraryCodec.appendTrack(
                journal = journal,
                title = "Track $i",
                station = "DJ Station",
                streamUrl = "https://radio.example/live.mp3",
                recordedAtMs = i * 1_000L,
                parcelName = null,
                regionName = null,
                idGenerator = { "id-$i" },
            )
        }
        assertEquals(StreamLibraryCodec.MAX_JOURNAL_ENTRIES, journal.size)
        assertEquals("Track 205", journal.first().title)
        assertEquals("Track 6", journal.last().title)
    }

    @Test
    fun decodeFiltersOutInvalidAndNonPublicBookmarkUrls() {
        val raw = """
            {
              "schemaVersion": 1,
              "trackJournal": [],
              "bookmarks": [
                {"id": "ok", "label": "Valid", "url": "https://radio.example/live.mp3", "createdAtMs": 1000},
                {"id": "loopback", "label": "Local", "url": "http://127.0.0.1:8000/stream", "createdAtMs": 1001},
                {"id": "localhost", "label": "Localhost", "url": "http://localhost/live", "createdAtMs": 1002},
                {"id": "private", "label": "LAN", "url": "http://192.168.1.5/live", "createdAtMs": 1003},
                {"id": "ftp", "label": "FTP", "url": "ftp://radio.example/file.mp3", "createdAtMs": 1004}
              ]
            }
        """.trimIndent()

        val decoded = StreamLibraryCodec.decode(raw)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.bookmarks.size)
        assertEquals("ok", decoded.bookmarks[0].id)
    }
}
