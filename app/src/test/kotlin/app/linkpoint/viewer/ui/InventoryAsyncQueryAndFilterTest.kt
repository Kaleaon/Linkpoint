package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class InventoryAsyncQueryAndFilterTest {

    private val rootId = UUID(0, 1)
    private val clothingId = UUID(0, 2)
    private val objectsId = UUID(0, 3)
    private val outfitsId = UUID(0, 4)
    private val trashId = UUID(0, 14)

    private fun buildRichInventory(): InventoryState {
        val folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            outfitsId to InventoryFolder(outfitsId, rootId, "Outfits", 48, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
        )

        val realJacketId = UUID(1, 10)
        val linkHop2Id = UUID(1, 11)
        val linkHop1Id = UUID(1, 12)
        val cyclicAId = UUID(1, 13)
        val cyclicBId = UUID(1, 14)
        val unresolvedLinkId = UUID(1, 15)
        val missingTargetId = UUID(1, 99)

        val realJacket = InventoryItem(
            id = realJacketId,
            parentId = clothingId,
            name = "Leather Jacket",
            assetType = 5,
            invType = 18,
            description = "Vintage biker outerwear",
            assetId = UUID(2, 10),
            flags = WearableType.JACKET.code,
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
            creationDate = 1_700_000_500,
        )
        val linkHop2 = InventoryItem(
            id = linkHop2Id,
            parentId = outfitsId,
            name = "Link Hop 2",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = realJacketId,
            creationDate = 1_700_000_400,
        )
        val linkHop1 = InventoryItem(
            id = linkHop1Id,
            parentId = outfitsId,
            name = "Evening Outfit Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = linkHop2Id,
            creationDate = 1_700_000_450,
        )
        val cyclicA = InventoryItem(
            id = cyclicAId,
            parentId = outfitsId,
            name = "Cyclic Object A",
            assetType = 24,
            invType = 6,
            description = "loop test",
            assetId = cyclicBId,
            ownerMask = InventoryItem.PERM_COPY,
            creationDate = 1_700_000_300,
        )
        val cyclicB = InventoryItem(
            id = cyclicBId,
            parentId = outfitsId,
            name = "Cyclic Object B",
            assetType = 24,
            invType = 6,
            description = "loop test",
            assetId = cyclicAId,
            ownerMask = InventoryItem.PERM_COPY,
            creationDate = 1_700_000_250,
        )
        val unresolvedSkinLink = InventoryItem(
            id = unresolvedLinkId,
            parentId = outfitsId,
            name = "Unresolved Skin",
            assetType = 24,
            invType = 18,
            description = "missing target",
            assetId = missingTargetId,
            flags = WearableType.SKIN.code,
            ownerMask = InventoryItem.PERM_COPY,
            creationDate = 1_700_000_200,
        )
        val meshCrate = InventoryItem(
            id = UUID(1, 20),
            parentId = objectsId,
            name = "alpha Crate",
            assetType = 6,
            invType = 6,
            description = "Storage box",
            assetId = UUID(2, 20),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            creationDate = 1_700_000_900,
        )
        val trashedCrate = InventoryItem(
            id = UUID(1, 21),
            parentId = trashId,
            name = "Old Crate",
            assetType = 6,
            invType = 6,
            description = "Discarded",
            assetId = UUID(2, 21),
            creationDate = 1_700_000_950,
        )

        return InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                clothingId to listOf(realJacket),
                objectsId to listOf(meshCrate),
                outfitsId to listOf(linkHop1, linkHop2, cyclicA, cyclicB, unresolvedSkinLink),
                trashId to listOf(trashedCrate),
            ),
            loaded = folders.keys,
        )
    }

    @Test
    fun matchesFiltersPreservesExactSemanticsForDirectItemsLinkChainsUnresolvedAndCyclicLinks() {
        val state = buildRichInventory()
        val realJacket = state.findItem(UUID(1, 10))!!
        val linkHop1 = state.findItem(UUID(1, 12))!!
        val cyclicA = state.findItem(UUID(1, 13))!!
        val unresolvedSkin = state.findItem(UUID(1, 15))!!

        val clothingTransferFilter = InventoryFilterState(
            assetFilter = InventoryAssetFilter.CLOTHING,
            permissionFilters = setOf(InventoryPermissionFilter.TRANSFERABLE, InventoryPermissionFilter.MODIFIABLE),
        )

        // Direct item matches both asset filter and permissions.
        assertTrue(InventoryActionLogic.matchesFilters(state, realJacket, "vintage", clothingTransferFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, realJacket, "vintage", clothingTransferFilter, setOf(5)))
        assertFalse(InventoryActionLogic.matchesFilters(state, realJacket, "vintage", clothingTransferFilter, setOf(6)))

        // 2-hop AT_LINK chain resolves to realJacket for description, asset type, and permissions.
        assertTrue(InventoryActionLogic.matchesFilters(state, linkHop1, "biker", clothingTransferFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, linkHop1, "Evening", clothingTransferFilter, setOf(5)))
        assertFalse(InventoryActionLogic.matchesFilters(state, linkHop1, "Evening", clothingTransferFilter, setOf(6)))

        // Cyclic AT_LINK terminates cleanly and falls back to invType == 6 -> ASSET_OBJECT.
        val objectCopyFilter = InventoryFilterState(
            assetFilter = InventoryAssetFilter.OBJECTS,
            permissionFilters = setOf(InventoryPermissionFilter.COPYABLE),
        )
        assertTrue(InventoryActionLogic.matchesFilters(state, cyclicA, "loop", objectCopyFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, cyclicA, "loop", objectCopyFilter, setOf(6)))
        assertFalse(InventoryActionLogic.matchesFilters(state, cyclicA, "loop", clothingTransferFilter))

        // Unresolved AT_LINK falls back to body-part assetType 13 (CLOTHING filter matches 5 or 13).
        val clothingCopyFilter = InventoryFilterState(
            assetFilter = InventoryAssetFilter.CLOTHING,
            permissionFilters = setOf(InventoryPermissionFilter.COPYABLE),
        )
        assertTrue(InventoryActionLogic.matchesFilters(state, unresolvedSkin, "Skin", clothingCopyFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, unresolvedSkin, "Skin", clothingCopyFilter, setOf(13)))
        assertFalse(InventoryActionLogic.matchesFilters(state, unresolvedSkin, "Skin", clothingCopyFilter, setOf(5)))
    }

    @Test
    fun resolveVisibleEntriesOffMainThreadDispatchesOnBackgroundThreadWithIdenticalSortedResults() = runBlocking {
        val state = buildRichInventory()
        val callerThreadName = Thread.currentThread().name
        val workerThreadName = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(
                {
                    workerThreadName.set(Thread.currentThread().name)
                    runnable.run()
                },
                "inventory-query-worker",
            )
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        try {
            // 1. Global search mode
            val searchFilter = InventoryFilterState(tab = InventoryTab.ALL)
            val syncSearch = InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = rootId,
                query = "crate",
                filter = searchFilter,
                sortOrder = InventorySortOrder.NAME_ASC,
            )
            val asyncSearch = InventoryActionLogic.resolveVisibleEntriesOffMainThread(
                state = state,
                currentFolderId = rootId,
                query = "crate",
                filter = searchFilter,
                sortOrder = InventorySortOrder.NAME_ASC,
                dispatcher = bgDispatcher,
            )
            assertEquals("inventory-query-worker", workerThreadName.get())
            assertNotEquals(callerThreadName, workerThreadName.get())
            assertEquals(syncSearch, asyncSearch)

            // 2. Active asset + permission filter mode
            val chipFilter = InventoryFilterState(
                tab = InventoryTab.ALL,
                assetFilter = InventoryAssetFilter.CLOTHING,
                permissionFilters = setOf(InventoryPermissionFilter.COPYABLE),
            )
            val syncFiltered = InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = rootId,
                query = "",
                filter = chipFilter,
                selectedAssetTypes = setOf(5),
                sortOrder = InventorySortOrder.NAME_ASC,
            )
            val asyncFiltered = InventoryActionLogic.resolveVisibleEntriesOffMainThread(
                state = state,
                currentFolderId = rootId,
                query = "",
                filter = chipFilter,
                selectedAssetTypes = setOf(5),
                sortOrder = InventorySortOrder.NAME_ASC,
                dispatcher = bgDispatcher,
            )
            assertEquals(syncFiltered, asyncFiltered)

            // 3. Recent tab mode
            val recentFilter = InventoryFilterState(tab = InventoryTab.RECENT)
            val syncRecent = InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = rootId,
                query = "",
                filter = recentFilter,
                minCreationDateSec = 1_700_000_000,
                sortOrder = InventorySortOrder.NEWEST_FIRST,
            )
            val asyncRecent = InventoryActionLogic.resolveVisibleEntriesOffMainThread(
                state = state,
                currentFolderId = rootId,
                query = "",
                filter = recentFilter,
                minCreationDateSec = 1_700_000_000,
                sortOrder = InventorySortOrder.NEWEST_FIRST,
                dispatcher = bgDispatcher,
            )
            assertEquals(syncRecent, asyncRecent)
            assertEquals(listOf("alpha Crate", "Leather Jacket"), asyncRecent.items.map { it.name })

            // 4. Browse mode helper parity with resolveVisibleEntries
            assertTrue(InventoryActionLogic.isBrowseMode("", InventoryFilterState(tab = InventoryTab.ALL), emptySet()))
            assertFalse(InventoryActionLogic.isBrowseMode("crate", InventoryFilterState(tab = InventoryTab.ALL), emptySet()))
            assertFalse(InventoryActionLogic.isBrowseMode("", InventoryFilterState(tab = InventoryTab.RECENT), emptySet()))
            assertEquals(
                state.children(rootId),
                InventoryActionLogic.directChildren(state, rootId),
            )
        } finally {
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun inventoryScreenWiresBrowseFastPathAsyncDispatchAndCachedIndexedCount() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt from ${File(".").absolutePath}")

        assertTrue("InventoryScreen must detect browse mode via isBrowseMode", infoSrc.contains("InventoryActionLogic.isBrowseMode("))
        assertTrue("InventoryScreen browse mode must use directChildren", infoSrc.contains("InventoryActionLogic.directChildren(inv, current)"))
        assertTrue(
            "InventoryScreen must dispatch non-browse queries via resolveVisibleEntriesOffMainThread",
            infoSrc.contains("InventoryActionLogic.resolveVisibleEntriesOffMainThread("),
        )
        assertTrue("InventoryScreen must dispatch queries on Dispatchers.Default", infoSrc.contains("dispatcher = Dispatchers.Default"))
        assertTrue("InventoryScreen must coalesce rapid query updates", infoSrc.contains("InventoryActionLogic.queryCoalescingDelayMs("))
        assertTrue(
            "InventoryScreen must avoid main-thread totalLoadedItemCount during active crawl",
            infoSrc.contains("if (crawlProgress.isCrawling && crawlProgress.indexedItems > 0)"),
        )
    }
}
