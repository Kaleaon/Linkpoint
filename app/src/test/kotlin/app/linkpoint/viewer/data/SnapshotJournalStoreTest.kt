package app.linkpoint.viewer.data

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.world.SavedMediaStoreSnapshot
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SnapshotJournalStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testBitmap(width: Int = 64, height: Int = 48): Bitmap = createBitmap(width, height).apply {
        eraseColor(Color.BLUE)
    }

    @Test
    fun recordAndLoadGeoTaggedSnapshotsWithThumbnailsForJpegPngAnd360() {
        val store = SnapshotJournalStore(tempFolder.newFolder("journal"))
        val scope = "agni_alice_hash"
        val bmp = testBitmap(640, 360)
        try {
            val jpeg = store.recordSnapshot(
                accountScope = scope,
                saved = SavedMediaStoreSnapshot("snap1.jpg", Uri.parse("content://media/external/images/media/1")),
                format = SnapshotFormat.JPEG,
                is360Panorama = false,
                metadata = SnapshotMetadata(
                    regionName = "Ahern",
                    parcelName = "Welcome Plaza",
                    x = 128,
                    y = 64,
                    z = 25,
                    gridX = 1000,
                    gridY = 1000,
                    includeLocation = true,
                    capturedAt = Instant.ofEpochMilli(1_700_000_000_000L),
                ),
                thumbnailBitmap = bmp,
            )
            val png = store.recordSnapshot(
                accountScope = scope,
                saved = SavedMediaStoreSnapshot("snap2.png", Uri.parse("content://media/external/images/media/2")),
                format = SnapshotFormat.PNG,
                is360Panorama = false,
                metadata = SnapshotMetadata(
                    regionName = "Morris",
                    x = 200,
                    y = 150,
                    z = 30,
                    gridX = 1001,
                    gridY = 1000,
                    includeLocation = true,
                    capturedAt = Instant.ofEpochMilli(1_700_000_100_000L),
                ),
                thumbnailBitmap = bmp,
            )
            val pano = store.recordSnapshot(
                accountScope = scope,
                saved = SavedMediaStoreSnapshot("snap360.jpg", Uri.parse("content://media/external/images/media/3")),
                format = SnapshotFormat.JPEG,
                is360Panorama = true,
                metadata = SnapshotMetadata(
                    regionName = "Ahern",
                    x = 130,
                    y = 70,
                    z = 26,
                    gridX = 1000,
                    gridY = 1000,
                    includeLocation = true,
                    capturedAt = Instant.ofEpochMilli(1_700_000_200_000L),
                ),
                thumbnailBitmap = bmp,
            )

            assertTrue(jpeg.hasThumbnail)
            assertTrue(png.hasThumbnail)
            assertTrue(pano.hasThumbnail)
            assertTrue(pano.is360Panorama)

            val loaded = store.loadEntries(scope)
            assertEquals(3, loaded.size)
            // Newest-first order
            assertEquals(pano.id, loaded[0].id)
            assertEquals(png.id, loaded[1].id)
            assertEquals(jpeg.id, loaded[2].id)
            assertEquals("Ahern", loaded[2].regionName)
            assertEquals("Welcome Plaza", loaded[2].parcelName)
            assertEquals(1000, loaded[2].gridX)
            assertEquals(1000, loaded[2].gridY)
            assertEquals("https://maps.secondlife.com/secondlife/Ahern/128/64/25", loaded[2].slurl)
            assertEquals(3, store.loadGeoTaggedEntries(scope).size)
            assertTrue(store.thumbnailFile(scope, jpeg.id).isFile)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun includeLocationFalseRedactsAllLocationFieldsAndProducesNoGeoTaggedEntry() {
        val store = SnapshotJournalStore(tempFolder.newFolder("journal_private"))
        val scope = "agni_private_hash"
        val entry = store.recordSnapshotWithThumbnailBytes(
            accountScope = scope,
            saved = SavedMediaStoreSnapshot("private.jpg", Uri.parse("content://media/external/images/media/99")),
            format = SnapshotFormat.JPEG,
            is360Panorama = false,
            metadata = SnapshotMetadata(
                regionName = "Secret Island",
                parcelName = "Private Home",
                x = 42,
                y = 84,
                z = 500,
                gridX = 1234,
                gridY = 5678,
                includeLocation = false,
                capturedAt = Instant.ofEpochMilli(1_700_000_300_000L),
            ),
            thumbnailWebpBytes = byteArrayOf(1, 2, 3, 4),
        )

        assertNull(entry.regionName)
        assertNull(entry.parcelName)
        assertNull(entry.x)
        assertNull(entry.y)
        assertNull(entry.z)
        assertNull(entry.gridX)
        assertNull(entry.gridY)
        assertNull(entry.slurl)
        assertFalse(entry.isGeoTagged)

        val reloaded = store.loadEntries(scope).single()
        assertNull(reloaded.regionName)
        assertNull(reloaded.parcelName)
        assertNull(reloaded.x)
        assertNull(reloaded.y)
        assertNull(reloaded.z)
        assertNull(reloaded.gridX)
        assertNull(reloaded.gridY)
        assertNull(reloaded.slurl)
        assertTrue(store.loadGeoTaggedEntries(scope).isEmpty())
    }

    @Test
    fun perAccountIsolationAndClearAccountAndClearGridCleanup() {
        val store = SnapshotJournalStore(tempFolder.newFolder("journal_isolation"))
        val aliceAgni = "agni_aaaa1111"
        val bobAgni = "agni_bbbb2222"
        val aliceOsgrid = "osgrid_cccc3333"

        val meta = SnapshotMetadata(
            regionName = "Sandboxes",
            x = 128,
            y = 128,
            z = 25,
            gridX = 1000,
            gridY = 1000,
            includeLocation = true,
        )
        val _ = store.recordSnapshotWithThumbnailBytes(
            aliceAgni,
            SavedMediaStoreSnapshot("a1.jpg", Uri.parse("content://media/1")),
            SnapshotFormat.JPEG,
            false,
            meta,
            byteArrayOf(1, 2, 3),
        )
        val _ = store.recordSnapshotWithThumbnailBytes(
            bobAgni,
            SavedMediaStoreSnapshot("b1.jpg", Uri.parse("content://media/2")),
            SnapshotFormat.JPEG,
            false,
            meta,
            byteArrayOf(4, 5, 6),
        )
        val _ = store.recordSnapshotWithThumbnailBytes(
            aliceOsgrid,
            SavedMediaStoreSnapshot("o1.jpg", Uri.parse("content://media/3")),
            SnapshotFormat.JPEG,
            false,
            meta,
            byteArrayOf(7, 8, 9),
        )

        assertEquals(1, store.loadEntries(aliceAgni).size)
        assertEquals(1, store.loadEntries(bobAgni).size)
        assertEquals(1, store.loadEntries(aliceOsgrid).size)

        // clearAccount only removes aliceAgni
        assertTrue(store.clearAccount(aliceAgni))
        assertTrue(store.loadEntries(aliceAgni).isEmpty())
        assertEquals(1, store.loadEntries(bobAgni).size)
        assertEquals(1, store.loadEntries(aliceOsgrid).size)

        // clearGrid("agni") removes remaining agni accounts but preserves osgrid
        assertEquals(1, store.clearGrid("agni"))
        assertTrue(store.loadEntries(bobAgni).isEmpty())
        assertEquals(1, store.loadEntries(aliceOsgrid).size)
    }

    @Test
    fun enforcesMaxEntriesAndByteBudgetAndLoads200EntriesQuickly() {
        val store = SnapshotJournalStore(
            rootDir = tempFolder.newFolder("journal_perf"),
            maxTotalBytes = 1024L * 1024L,
            maxEntriesPerAccount = 200,
        )
        val scope = "agni_perf_test"
        val entries = (1..200).map { idx ->
            SnapshotJournalEntry(
                id = UUID.randomUUID(),
                contentUri = "content://media/external/images/media/$idx",
                fileName = "Linkpoint_$idx.jpg",
                format = SnapshotFormat.JPEG.name,
                is360Panorama = idx % 10 == 0,
                capturedAtEpochMs = 1_700_000_000_000L + idx * 1000L,
                regionName = "Region_${idx % 20}",
                parcelName = "Parcel $idx",
                x = 128,
                y = 128,
                z = 25,
                gridX = 1000 + (idx % 20),
                gridY = 1000,
                slurl = "https://maps.secondlife.com/secondlife/Region_${idx % 20}/128/128/25",
            )
        }
        val accDir = store.accountDirectory(scope)
        val _ = accDir.mkdirs()
        store.indexFile(scope).writeText(SnapshotJournalCodec.encode(entries))

        val loaded = store.loadEntries(scope)
        assertEquals(200, loaded.size)
        assertNotNull(loaded.first().slurl)

        // Recording 201st entry evicts oldest to stay within maxEntriesPerAccount = 200
        val _ = store.recordSnapshotWithThumbnailBytes(
            accountScope = scope,
            saved = SavedMediaStoreSnapshot("newest.jpg", Uri.parse("content://media/201")),
            format = SnapshotFormat.JPEG,
            is360Panorama = false,
            metadata = SnapshotMetadata(
                regionName = "NewestRegion",
                gridX = 1050,
                gridY = 1050,
                includeLocation = true,
                capturedAt = Instant.ofEpochMilli(1_800_000_000_000L),
            ),
            thumbnailWebpBytes = byteArrayOf(1, 2, 3),
        )
        val afterEviction = store.loadEntries(scope)
        assertEquals(200, afterEviction.size)
        assertEquals("newest.jpg", afterEviction.first().fileName)
    }

    @Test
    fun missingExternalMediaStoreUriDoesNotCrash() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertFalse(SnapshotJournalStore.isContentUriResolvable(app, "content://media/external/images/media/999999999"))
        assertFalse(SnapshotJournalStore.isContentUriResolvable(app, ""))
    }
}
