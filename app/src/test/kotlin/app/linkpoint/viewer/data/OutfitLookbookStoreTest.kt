package app.linkpoint.viewer.data

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.viewer.TestLinkpointApp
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
}
