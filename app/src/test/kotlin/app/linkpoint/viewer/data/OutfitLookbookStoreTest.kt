package app.linkpoint.viewer.data

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.resolveOutfitThumbnailBitmap
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class OutfitLookbookStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var prefs: Prefs
    private lateinit var store: OutfitLookbookStore

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        prefs = Prefs(app)
        store = OutfitLookbookStore(tempFolder.newFolder("outfit_lookbook"), prefs)
    }

    @Test
    fun pinnedFavoritesAndThumbnailsAreStrictlyIsolatedPerAccountScope() {
        val accountA = prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val accountB = prefs.canonicalAccountScope(Grid.AGNI.key, "Bob Resident")
        val outfitId = UUID.randomUUID()

        val pinnedA = store.togglePinned(accountA, outfitId)
        assertTrue(outfitId in pinnedA)
        assertTrue(outfitId in store.loadPinnedIds(accountA))
        assertFalse(outfitId in store.loadPinnedIds(accountB))

        val bmp = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        try {
            assertTrue(store.saveThumbnail(accountA, outfitId, bmp))
        } finally {
            bmp.recycle()
        }

        assertTrue(store.hasThumbnail(accountA, outfitId))
        assertFalse(store.hasThumbnail(accountB, outfitId))
        assertNotNull(store.loadThumbnailBytes(accountA, outfitId))
        assertNull(store.loadThumbnailBytes(accountB, outfitId))
    }

    @Test
    fun downscaleThumbnailCapsDimensionsAt256x320() {
        val landscape = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val portrait = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val scaledLandscape = OutfitLookbookStore.downscaleThumbnail(landscape)
            assertTrue(scaledLandscape.width <= OutfitLookbookStore.MAX_THUMB_WIDTH)
            assertTrue(scaledLandscape.height <= OutfitLookbookStore.MAX_THUMB_HEIGHT)
            assertEquals(256, scaledLandscape.width)
            assertEquals(144, scaledLandscape.height)
            scaledLandscape.recycle()

            val scaledPortrait = OutfitLookbookStore.downscaleThumbnail(portrait)
            assertTrue(scaledPortrait.width <= OutfitLookbookStore.MAX_THUMB_WIDTH)
            assertTrue(scaledPortrait.height <= OutfitLookbookStore.MAX_THUMB_HEIGHT)
            assertEquals(180, scaledPortrait.width)
            assertEquals(320, scaledPortrait.height)
            scaledPortrait.recycle()
        } finally {
            landscape.recycle()
            portrait.recycle()
        }
    }

    @Test
    fun sortOutfitsWithPinnedFirstPreservesRelativeOrder() {
        val parentId = UUID.randomUUID()
        val f1 = InventoryFolder(id = UUID.randomUUID(), parentId = parentId, name = "Alpha", typeDefault = 47, version = 1)
        val f2 = InventoryFolder(id = UUID.randomUUID(), parentId = parentId, name = "Beta", typeDefault = 47, version = 1)
        val f3 = InventoryFolder(id = UUID.randomUUID(), parentId = parentId, name = "Gamma", typeDefault = 47, version = 1)
        val f4 = InventoryFolder(id = UUID.randomUUID(), parentId = parentId, name = "Delta", typeDefault = 47, version = 1)

        val sorted = OutfitLookbookStore.sortOutfitsWithPinnedFirst(
            folders = listOf(f1, f2, f3, f4),
            pinnedIds = setOf(f3.id, f4.id),
        )

        assertEquals(listOf(f3.id, f4.id, f1.id, f2.id), sorted.map { it.id })
    }

    @Test
    fun deleteOutfitRemovesThumbnailAndPinnedEntry() {
        val scope = prefs.canonicalAccountScope(Grid.AGNI.key, "Clara Resident")
        val outfitA = UUID.randomUUID()
        val outfitB = UUID.randomUUID()

        val _ = store.togglePinned(scope, outfitA)
        val _ = store.togglePinned(scope, outfitB)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(store.saveThumbnail(scope, outfitA, bmp))
            assertTrue(store.saveThumbnail(scope, outfitB, bmp))
        } finally {
            bmp.recycle()
        }

        val remaining = store.deleteOutfit(scope, outfitA)
        assertFalse(outfitA in remaining)
        assertTrue(outfitB in remaining)
        assertFalse(store.hasThumbnail(scope, outfitA))
        assertTrue(store.hasThumbnail(scope, outfitB))
    }

    @Test
    fun removeSavedAccountAndRemoveCustomGridCleanUpPinnedKeysAndThumbnails() {
        val customGrid = Grid(
            key = "custom_lookbook_grid",
            label = "Lookbook Grid",
            loginUrl = "https://lookbook.example.test/login",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val customScope = prefs.canonicalAccountScope(customGrid.key, "Grid User")
        val agniScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Agni User")
        val outfit1 = UUID.randomUUID()
        val outfit2 = UUID.randomUUID()

        val _ = prefs.upsertSavedAccount(
            SavedAccountProfile(
                gridKey = Grid.AGNI.key,
                gridLabel = Grid.AGNI.label,
                residentName = "Agni User",
            ),
        )
        val _ = store.togglePinned(agniScope, outfit1)
        val _ = store.togglePinned(customScope, outfit2)

        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(store.saveThumbnail(agniScope, outfit1, bmp))
            assertTrue(store.saveThumbnail(customScope, outfit2, bmp))
        } finally {
            bmp.recycle()
        }

        // Removing saved account clears its prefs key and account thumbnail directory
        val _ = prefs.removeSavedAccount(Grid.AGNI.key, "Agni User")
        assertTrue(store.loadPinnedIds(agniScope).isEmpty())
        assertTrue(store.clearAccount(agniScope))
        assertFalse(store.hasThumbnail(agniScope, outfit1))
        assertTrue(store.hasThumbnail(customScope, outfit2))

        // Removing custom grid clears its prefs key and matching grid thumbnail directories
        val gridCacheKey = GridCacheKey.fromGrid(customGrid)
        val _ = prefs.removeCustomGrid(customGrid.key)
        assertTrue(store.loadPinnedIds(customScope).isEmpty())
        assertEquals(1, store.clearGrid(gridCacheKey))
        assertFalse(store.hasThumbnail(customScope, outfit2))
    }

    @Test
    fun outfitMetadataIndexPersistsIsolatesAndSortsPinnedFirstOffline() {
        val accountA = prefs.canonicalAccountScope(Grid.AGNI.key, "Dana Resident")
        val accountB = prefs.canonicalAccountScope(Grid.AGNI.key, "Evan Resident")
        val pinnedId = UUID.randomUUID()
        val unpinnedId = UUID.randomUUID()
        val thumbOnlyId = UUID.randomUUID()

        store.saveOutfitMetadata(
            accountA,
            listOf(
                CachedOutfitMetadata(folderId = unpinnedId, name = "Alpha | Casual", itemCount = 12),
                CachedOutfitMetadata(folderId = pinnedId, name = "Zeta Evening", itemCount = 7),
            ),
        )
        val _ = store.setPinned(accountA, pinnedId, true)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(store.saveThumbnail(accountA, thumbOnlyId, bmp))
        } finally {
            bmp.recycle()
        }

        assertTrue(store.hasAnyOfflineOutfits(accountA))
        assertFalse(store.hasAnyOfflineOutfits(accountB))
        assertTrue(store.loadOutfitMetadata(accountB).isEmpty())

        val offlineA = store.loadOfflineOutfits(accountA)
        assertEquals(3, offlineA.size)
        assertEquals(pinnedId, offlineA[0].folderId)
        assertTrue(offlineA[0].isPinned)
        assertEquals("Zeta Evening", offlineA[0].name)
        assertEquals(7, offlineA[0].itemCount)

        val thumbOnlyEntry = offlineA.first { it.folderId == thumbOnlyId }
        assertNull(thumbOnlyEntry.name)
        assertTrue(thumbOnlyEntry.hasThumbnail)

        val unpinnedEntry = offlineA.first { it.folderId == unpinnedId }
        assertEquals("Alpha | Casual", unpinnedEntry.name)
        assertEquals(12, unpinnedEntry.itemCount)

        val _ = store.deleteOutfit(accountA, pinnedId)
        assertFalse(store.loadOutfitMetadata(accountA).any { it.folderId == pinnedId })
    }

    @Test
    fun outfitMetadataIndexCleanedUpOnSavedAccountAndCustomGridRemoval() {
        val customGrid = Grid(
            key = "custom_meta_grid",
            label = "Meta Grid",
            loginUrl = "https://meta.example.test/login",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val agniScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Meta Agni")
        val customScope = prefs.canonicalAccountScope(customGrid.key, "Meta Custom")
        val outfitA = UUID.randomUUID()
        val outfitB = UUID.randomUUID()

        val _ = prefs.upsertSavedAccount(
            SavedAccountProfile(
                gridKey = Grid.AGNI.key,
                gridLabel = Grid.AGNI.label,
                residentName = "Meta Agni",
            ),
        )
        store.saveOutfitMetadata(agniScope, listOf(CachedOutfitMetadata(outfitA, "Agni Look", 5)))
        store.saveOutfitMetadata(customScope, listOf(CachedOutfitMetadata(outfitB, "Custom Look", 3)))

        val _ = prefs.removeSavedAccount(Grid.AGNI.key, "Meta Agni")
        assertTrue(store.loadOutfitMetadata(agniScope).isEmpty())
        assertEquals(1, store.loadOutfitMetadata(customScope).size)

        val _ = prefs.removeCustomGrid(customGrid.key)
        assertTrue(store.loadOutfitMetadata(customScope).isEmpty())
    }

    @Test
    fun perAccountFileCapAndGlobalByteCapEvictOldestUnpinnedThumbnailsFirst() {
        val cappedRoot = tempFolder.newFolder("outfit_lookbook_capped")
        val cappedStore = OutfitLookbookStore(
            rootDir = cappedRoot,
            prefs = prefs,
            maxTotalBytes = 512L,
            maxFilesPerAccount = 2,
        )
        val scope = prefs.canonicalAccountScope(Grid.AGNI.key, "Cap Tester")
        val pinnedOld = UUID.randomUUID()
        val unpinnedOld = UUID.randomUUID()
        val unpinnedNew = UUID.randomUUID()
        val payload = ByteArray(128) { 0x2A }

        val _ = cappedStore.setPinned(scope, pinnedOld, pinned = true)
        assertTrue(cappedStore.saveThumbnailBytes(scope, pinnedOld, payload))
        val _ = cappedStore.thumbnailFile(scope, pinnedOld).setLastModified(1_000L)

        assertTrue(cappedStore.saveThumbnailBytes(scope, unpinnedOld, payload))
        val _ = cappedStore.thumbnailFile(scope, unpinnedOld).setLastModified(2_000L)

        // Third thumbnail exceeds per-account cap of 2; unpinnedOld must be evicted while pinnedOld survives.
        assertTrue(cappedStore.saveThumbnailBytes(scope, unpinnedNew, payload))

        assertTrue("Pinned favorite thumbnail must survive per-account cap eviction", cappedStore.hasThumbnail(scope, pinnedOld))
        assertFalse("Oldest unpinned thumbnail must be evicted when over per-account file cap", cappedStore.hasThumbnail(scope, unpinnedOld))
        assertTrue("Newly saved thumbnail must be retained", cappedStore.hasThumbnail(scope, unpinnedNew))
        assertEquals(256L, cappedStore.totalBytesOnDisk())
    }

    @Test
    fun updateLimitsAndReclaimBytesPreservePinnedFavoritesLongest() {
        val reclaimRoot = tempFolder.newFolder("outfit_lookbook_reclaim")
        val reclaimStore = OutfitLookbookStore(
            rootDir = reclaimRoot,
            prefs = prefs,
            maxTotalBytes = 4_096L,
            maxFilesPerAccount = 16,
        )
        val scopeA = prefs.canonicalAccountScope(Grid.AGNI.key, "Reclaim Alice")
        val scopeB = prefs.canonicalAccountScope(Grid.AGNI.key, "Reclaim Bob")
        val pinnedA = UUID.randomUUID()
        val unpinnedA = UUID.randomUUID()
        val unpinnedB = UUID.randomUUID()
        val payload = ByteArray(300) { 0x11 }

        val _ = reclaimStore.setPinned(scopeA, pinnedA, pinned = true)
        assertTrue(reclaimStore.saveThumbnailBytes(scopeA, pinnedA, payload))
        val _ = reclaimStore.thumbnailFile(scopeA, pinnedA).setLastModified(1_000L)

        assertTrue(reclaimStore.saveThumbnailBytes(scopeA, unpinnedA, payload))
        val _ = reclaimStore.thumbnailFile(scopeA, unpinnedA).setLastModified(2_000L)

        assertTrue(reclaimStore.saveThumbnailBytes(scopeB, unpinnedB, payload))
        val _ = reclaimStore.thumbnailFile(scopeB, unpinnedB).setLastModified(3_000L)

        assertEquals(900L, reclaimStore.totalBytesOnDisk())

        // Reclaim 300 bytes -> must delete oldest unpinned (unpinnedA) and preserve pinnedA & unpinnedB.
        val reclaimed = reclaimStore.reclaimBytes(300L)
        assertEquals(1, reclaimed.filesRemoved)
        assertEquals(300L, reclaimed.bytesFreed)
        assertTrue(reclaimStore.hasThumbnail(scopeA, pinnedA))
        assertFalse(reclaimStore.hasThumbnail(scopeA, unpinnedA))
        assertTrue(reclaimStore.hasThumbnail(scopeB, unpinnedB))

        // Downgrading limits to 350 bytes must evict unpinnedB and keep pinnedA.
        reclaimStore.updateLimits(maxTotalBytes = 350L, maxFilesPerAccount = 4)
        assertEquals(300L, reclaimStore.totalBytesOnDisk())
        assertTrue(reclaimStore.hasThumbnail(scopeA, pinnedA))
        assertFalse(reclaimStore.hasThumbnail(scopeB, unpinnedB))
    }

    @Test
    fun saveSyncedThumbnailPersistsAssetIdSidecarAndLocalSaveInvalidatesIt() {
        val accountScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Sync Resident")
        val outfitId = UUID.randomUUID()
        val syncedAssetId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val bmp = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        try {
            assertNull(store.loadSyncedThumbnailAssetId(accountScope, outfitId))
            assertTrue(store.saveSyncedThumbnail(accountScope, outfitId, syncedAssetId, bmp))
            assertTrue(store.hasThumbnail(accountScope, outfitId))
            assertEquals(syncedAssetId, store.loadSyncedThumbnailAssetId(accountScope, outfitId))

            // Saving a local-only preview replaces the synced sidecar with LocalOverride(null)
            assertTrue(store.saveThumbnail(accountScope, outfitId, bmp))
            assertTrue(store.hasThumbnail(accountScope, outfitId))
            assertNull(store.loadSyncedThumbnailAssetId(accountScope, outfitId))
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = null),
                store.loadThumbnailProvenance(accountScope, outfitId),
            )
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun saveThumbnailRecordsLocalOverrideForActiveRemoteAssetId() {
        val accountScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Override Resident")
        val outfitId = UUID.randomUUID()
        val remoteAssetId = UUID.fromString("22222222-3333-4444-8555-666666666666")
        val bmp = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        try {
            assertTrue(
                store.saveThumbnail(
                    accountScope = accountScope,
                    folderId = outfitId,
                    source = bmp,
                    overriddenRemoteAssetId = remoteAssetId,
                ),
            )
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = remoteAssetId),
                store.loadThumbnailProvenance(accountScope, outfitId),
            )
            assertNull(store.loadSyncedThumbnailAssetId(accountScope, outfitId))

            // NULL_UUID is normalized to null
            assertTrue(
                store.saveThumbnail(
                    accountScope = accountScope,
                    folderId = outfitId,
                    source = bmp,
                    overriddenRemoteAssetId = Messages.NULL_UUID,
                ),
            )
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = null),
                store.loadThumbnailProvenance(accountScope, outfitId),
            )
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun resolverPreservesLocalOverrideUntilRemoteAssetChangesAndEvictsClearedSyncedCache() = runTest {
        val accountScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Resolver Resident")
        val outfitId = UUID.randomUUID()
        val remoteAssetA = UUID.fromString("aaaaaaaa-1111-4222-8333-444444444444")
        val remoteAssetB = UUID.fromString("bbbbbbbb-1111-4222-8333-444444444444")
        val localBmp = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        val remoteTextureB = solidRgbaTexture(width = 16, height = 12, r = 0, g = 0, b = 255)
        try {
            // 1. Save local override while remoteAssetA is active -> resolver returns local bitmap and skips remote fetch.
            assertTrue(
                store.saveThumbnail(
                    accountScope = accountScope,
                    folderId = outfitId,
                    source = localBmp,
                    overriddenRemoteAssetId = remoteAssetA,
                ),
            )
            var fetchCount = 0
            val keptLocal = resolveOutfitThumbnailBitmap(
                store = store,
                accountScope = accountScope,
                folderId = outfitId,
                remoteTextureId = remoteAssetA,
                fetchRemoteTexture = {
                    fetchCount++
                    remoteTextureB
                },
            )
            assertNotNull(keptLocal)
            assertEquals(0, fetchCount)
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(remoteAssetA),
                store.loadThumbnailProvenance(accountScope, outfitId),
            )
            keptLocal?.recycle()

            // 2. Remote texture changes to remoteAssetB -> resolver fetches B and saves it as Synced(B).
            val fetchedB = resolveOutfitThumbnailBitmap(
                store = store,
                accountScope = accountScope,
                folderId = outfitId,
                remoteTextureId = remoteAssetB,
                fetchRemoteTexture = { id ->
                    fetchCount++
                    assertEquals(remoteAssetB, id)
                    remoteTextureB
                },
            )
            assertNotNull(fetchedB)
            assertEquals(1, fetchCount)
            assertEquals(
                OutfitThumbnailProvenance.Synced(remoteAssetB),
                store.loadThumbnailProvenance(accountScope, outfitId),
            )
            fetchedB?.recycle()

            // 3. Remote texture cleared to null on a Synced cache -> resolver deletes stale WebP & sidecar and returns null.
            val afterClear = resolveOutfitThumbnailBitmap(
                store = store,
                accountScope = accountScope,
                folderId = outfitId,
                remoteTextureId = null,
                fetchRemoteTexture = {
                    fetchCount++
                    null
                },
            )
            assertNull(afterClear)
            assertFalse(store.hasThumbnail(accountScope, outfitId))
            assertNull(store.loadThumbnailProvenance(accountScope, outfitId))

            // 4. Remote texture null on a LocalOverride -> keeps local bitmap.
            assertTrue(
                store.saveThumbnail(
                    accountScope = accountScope,
                    folderId = outfitId,
                    source = localBmp,
                    overriddenRemoteAssetId = remoteAssetB,
                ),
            )
            val localAfterRemoteClear = resolveOutfitThumbnailBitmap(
                store = store,
                accountScope = accountScope,
                folderId = outfitId,
                remoteTextureId = null,
                fetchRemoteTexture = { null },
            )
            assertNotNull(localAfterRemoteClear)
            assertTrue(store.hasThumbnail(accountScope, outfitId))
            localAfterRemoteClear?.recycle()

            // 5. Legacy sidecar-less .webp file -> treated as local preview when remote is null (never deleted).
            assertTrue(store.thumbnailAssetIdFile(accountScope, outfitId).delete())
            assertNull(store.loadThumbnailProvenance(accountScope, outfitId))
            val legacyLocal = resolveOutfitThumbnailBitmap(
                store = store,
                accountScope = accountScope,
                folderId = outfitId,
                remoteTextureId = null,
                fetchRemoteTexture = { null },
            )
            assertNotNull(legacyLocal)
            assertTrue(store.hasThumbnail(accountScope, outfitId))
            legacyLocal?.recycle()
        } finally {
            localBmp.recycle()
        }
    }

    private fun solidRgbaTexture(
        width: Int,
        height: Int,
        r: Int,
        g: Int,
        b: Int,
    ): TextureData {
        val rgba = ByteArray(width * height * 4)
        var i = 0
        while (i < rgba.size) {
            rgba[i] = r.toByte()
            rgba[i + 1] = g.toByte()
            rgba[i + 2] = b.toByte()
            rgba[i + 3] = 0xFF.toByte()
            i += 4
        }
        return TextureData(
            width = width,
            height = height,
            hasAlpha = false,
            levels = listOf(rgba),
        )
    }

    @Test
    fun deleteThumbnailRemovesWebpAndSyncedAssetIdSidecar() {
        val accountScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Clear Resident")
        val outfitId = UUID.randomUUID()
        val syncedAssetId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val bmp = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(store.saveSyncedThumbnail(accountScope, outfitId, syncedAssetId, bmp))
        } finally {
            bmp.recycle()
        }

        assertTrue(store.hasThumbnail(accountScope, outfitId))
        assertEquals(syncedAssetId, store.loadSyncedThumbnailAssetId(accountScope, outfitId))

        val _ = store.deleteThumbnail(accountScope, outfitId)
        assertFalse(store.hasThumbnail(accountScope, outfitId))
        assertNull(store.loadSyncedThumbnailAssetId(accountScope, outfitId))
    }

    @Test
    fun perGridBytesOnDiskGroupsDirectAndCanonicalAccountScopesAndClearAllGridsRemovesAllThumbnails() {
        val customGrid = Grid(
            key = "custom_lookbook_scope_grid",
            label = "Custom Lookbook Grid",
            loginUrl = "https://custom-lookbook.example.test:8002/login",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val customGridCacheKey = GridCacheKey.fromGrid(customGrid)

        val agniAlice = prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val agniBob = prefs.canonicalAccountScope(Grid.AGNI.key, "Bob Resident")
        val agniDirect = Grid.AGNI.key
        val osgridAlice = prefs.canonicalAccountScope(Grid.OSGRID.key, "Alice Resident")
        val customAlice = prefs.canonicalAccountScope(customGrid.key, "Alice Resident")

        val payload100 = ByteArray(100) { 0x11 }
        val payload250 = ByteArray(250) { 0x22 }
        val payload400 = ByteArray(400) { 0x33 }
        val payload500 = ByteArray(500) { 0x44 }

        assertTrue(store.saveThumbnailBytes(agniAlice, UUID.randomUUID(), payload100))
        assertTrue(store.saveThumbnailBytes(agniBob, UUID.randomUUID(), payload250))
        assertTrue(store.saveThumbnailBytes(agniDirect, UUID.randomUUID(), payload100))
        assertTrue(store.saveThumbnailBytes(osgridAlice, UUID.randomUUID(), payload400))
        assertTrue(store.saveThumbnailBytes(customAlice, UUID.randomUUID(), payload500))

        val perGrid = store.perGridBytesOnDisk()
        assertEquals(450L, perGrid[Grid.AGNI.key])
        assertEquals(400L, perGrid[Grid.OSGRID.key])
        assertEquals(500L, perGrid[customGridCacheKey])
        assertEquals(store.totalBytesOnDisk(), perGrid.values.sum())

        // Clearing a single grid removes both direct <safeGrid> and canonical <safeGrid>_<accountHash> dirs.
        assertEquals(3, store.clearGrid(Grid.AGNI.key))
        val afterAgniClear = store.perGridBytesOnDisk()
        assertNull(afterAgniClear[Grid.AGNI.key])
        assertEquals(400L, afterAgniClear[Grid.OSGRID.key])
        assertEquals(500L, afterAgniClear[customGridCacheKey])

        // Clearing all grids removes all remaining thumbnail directories.
        assertEquals(2, store.clearAllGrids())
        assertTrue(store.perGridBytesOnDisk().isEmpty())
        assertEquals(0L, store.totalBytesOnDisk())
    }
}
