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
        assertTrue(
            "InventoryScreen category chips must transition via selectAssetFilter",
            infoSrc.contains(".selectAssetFilter(assetFilter)"),
        )
        assertTrue(
            "InventoryScreen extra type chips must transition via toggleExtraAssetType",
            infoSrc.contains(".toggleExtraAssetType(chip.assetType)"),
        )
    }

    @Test
    fun switchingBetweenCategoryAndExtraTypeChipsResetsCompetingGroupAcrossAllFiveTabs() {
        val cofId = UUID(0, 46)
        val inboxId = UUID(0, 50)
        val extraFolderId = UUID(0, 51)
        val folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            extraFolderId to InventoryFolder(extraFolderId, rootId, "Library", 0, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            inboxId to InventoryFolder(inboxId, rootId, "Received Items", 50, 1),
        )

        fun makeItem(
            id: UUID,
            parentId: UUID,
            name: String,
            assetType: Int,
            creationDate: Int,
        ) = InventoryItem(
            id = id,
            parentId = parentId,
            name = name,
            assetType = assetType,
            invType = assetType,
            description = "filter test",
            assetId = UUID(9, id.leastSignificantBits),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            creationDate = creationDate,
        )

        // Populate items of every relevant type in Library (LIBRARY; also excluded from ALL/RECENT),
        // COF (WORN), and Inbox (INBOX)
        val allItems = listOf(
            makeItem(UUID(10, 1), extraFolderId, "Demo Shirt", InventoryActionLogic.ASSET_CLOTHING, 1_700_000_100),
            makeItem(UUID(10, 2), extraFolderId, "Demo Box", InventoryActionLogic.ASSET_OBJECT, 1_700_000_200),
            makeItem(UUID(10, 3), extraFolderId, "Demo Wave", InventoryActionLogic.ASSET_GESTURE, 1_700_000_300),
            makeItem(UUID(10, 4), extraFolderId, "Demo Controller", InventoryActionLogic.ASSET_SCRIPT, 1_700_000_400),
            makeItem(UUID(10, 5), extraFolderId, "Demo Chime", InventoryActionLogic.ASSET_SOUND, 1_700_000_500),
        )
        val wornItems = listOf(
            makeItem(UUID(20, 1), cofId, "Worn Shirt", InventoryActionLogic.ASSET_CLOTHING, 1_700_000_110),
            makeItem(UUID(20, 2), cofId, "Worn Box", InventoryActionLogic.ASSET_OBJECT, 1_700_000_210),
            makeItem(UUID(20, 3), cofId, "Worn Wave", InventoryActionLogic.ASSET_GESTURE, 1_700_000_310),
            makeItem(UUID(20, 4), cofId, "Worn Controller", InventoryActionLogic.ASSET_SCRIPT, 1_700_000_410),
            makeItem(UUID(20, 5), cofId, "Worn Chime", InventoryActionLogic.ASSET_SOUND, 1_700_000_510),
        )
        val inboxItems = listOf(
            makeItem(UUID(30, 1), inboxId, "Inbox Shirt", InventoryActionLogic.ASSET_CLOTHING, 1_700_000_120),
            makeItem(UUID(30, 2), inboxId, "Inbox Box", InventoryActionLogic.ASSET_OBJECT, 1_700_000_220),
            makeItem(UUID(30, 3), inboxId, "Inbox Wave", InventoryActionLogic.ASSET_GESTURE, 1_700_000_320),
            makeItem(UUID(30, 4), inboxId, "Inbox Controller", InventoryActionLogic.ASSET_SCRIPT, 1_700_000_420),
            makeItem(UUID(30, 5), inboxId, "Inbox Chime", InventoryActionLogic.ASSET_SOUND, 1_700_000_520),
        )

        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                extraFolderId to allItems,
                cofId to wornItems,
                inboxId to inboxItems,
            ),
            loaded = folders.keys,
            libraryRootId = extraFolderId,
        )

        val extraTypes = listOf(
            InventoryActionLogic.ASSET_GESTURE to "Wave",
            InventoryActionLogic.ASSET_SCRIPT to "Controller",
            InventoryActionLogic.ASSET_SOUND to "Chime",
        )

        for (tab in InventoryTab.entries) {
            val basePerms = setOf(InventoryPermissionFilter.COPYABLE)
            var selection = InventoryChipFilterSelection(
                filterState = InventoryFilterState(
                    tab = tab,
                    permissionFilters = basePerms,
                    includeTrash = true,
                ),
            )

            for ((extraType, expectedToken) in extraTypes) {
                // Start with a competing category chip (CLOTHING)
                selection = selection.selectAssetFilter(InventoryAssetFilter.CLOTHING)
                assertEquals(InventoryAssetFilter.CLOTHING, selection.filterState.assetFilter)
                assertTrue(selection.selectedAssetTypes.isEmpty())
                assertEquals(basePerms, selection.filterState.permissionFilters)
                assertTrue(selection.filterState.includeTrash)

                val clothingVisible = InventoryActionLogic.resolveVisibleEntries(
                    state = state,
                    currentFolderId = rootId,
                    query = "",
                    filter = selection.filterState,
                    selectedAssetTypes = selection.selectedAssetTypes,
                )
                assertTrue(
                    "Tab $tab with CLOTHING should return clothing items",
                    clothingVisible.items.isNotEmpty() && clothingVisible.items.all { it.name.contains("Shirt") },
                )

                // Switch to Gesture / Script / Sound: must reset assetFilter to ALL
                selection = selection.toggleExtraAssetType(extraType)
                assertEquals(InventoryAssetFilter.ALL, selection.filterState.assetFilter)
                assertEquals(setOf(extraType), selection.selectedAssetTypes)
                assertEquals(basePerms, selection.filterState.permissionFilters)
                assertTrue(selection.filterState.includeTrash)

                val extraVisible = InventoryActionLogic.resolveVisibleEntries(
                    state = state,
                    currentFolderId = rootId,
                    query = "",
                    filter = selection.filterState,
                    selectedAssetTypes = selection.selectedAssetTypes,
                )
                assertTrue(
                    "Tab $tab switching CLOTHING -> extraType $extraType must return matching items",
                    extraVisible.items.isNotEmpty() && extraVisible.items.all { it.name.contains(expectedToken) },
                )

                // Switch from Gesture / Script / Sound to OBJECTS: must clear selectedAssetTypes
                selection = selection.selectAssetFilter(InventoryAssetFilter.OBJECTS)
                assertEquals(InventoryAssetFilter.OBJECTS, selection.filterState.assetFilter)
                assertTrue(selection.selectedAssetTypes.isEmpty())
                assertEquals(basePerms, selection.filterState.permissionFilters)

                val objectsVisible = InventoryActionLogic.resolveVisibleEntries(
                    state = state,
                    currentFolderId = rootId,
                    query = "",
                    filter = selection.filterState,
                    selectedAssetTypes = selection.selectedAssetTypes,
                )
                assertTrue(
                    "Tab $tab switching extraType $extraType -> OBJECTS must return object items",
                    objectsVisible.items.isNotEmpty() && objectsVisible.items.all { it.name.contains("Box") },
                )
            }
        }
    }

    @Test
    fun deselectingLastExtraTypeChipReturnsAllTabToBrowseModeAndSearchQueryKeepsMatches() {
        val scriptsFolderId = UUID(0, 60)
        val folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            scriptsFolderId to InventoryFolder(scriptsFolderId, rootId, "Scripts", 10, 1),
        )
        val scriptItem = InventoryItem(
            id = UUID(40, 1),
            parentId = scriptsFolderId,
            name = "Dance Hud Script",
            assetType = InventoryActionLogic.ASSET_SCRIPT,
            invType = 10,
            description = "auto dance",
            assetId = UUID(41, 1),
            creationDate = 1_700_000_600,
        )
        val soundItem = InventoryItem(
            id = UUID(40, 2),
            parentId = scriptsFolderId,
            name = "Dance Beat Sound",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "loop",
            assetId = UUID(41, 2),
            creationDate = 1_700_000_650,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(scriptsFolderId to listOf(scriptItem, soundItem)),
            loaded = folders.keys,
        )

        // Start with CLOTHING active, then activate SCRIPT + SOUND with a non-blank filterQuery
        var selection = InventoryChipFilterSelection()
            .selectAssetFilter(InventoryAssetFilter.CLOTHING)
            .toggleExtraAssetType(InventoryActionLogic.ASSET_SCRIPT)
        assertEquals(InventoryAssetFilter.ALL, selection.filterState.assetFilter)
        assertEquals(setOf(InventoryActionLogic.ASSET_SCRIPT), selection.selectedAssetTypes)

        val scriptSearch = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Dance",
            filter = selection.filterState,
            selectedAssetTypes = selection.selectedAssetTypes,
        )
        assertEquals(listOf("Dance Hud Script"), scriptSearch.items.map { it.name })

        // Activate a second extra type (SOUND) while SCRIPT is active
        selection = selection.toggleExtraAssetType(InventoryActionLogic.ASSET_SOUND)
        assertEquals(InventoryAssetFilter.ALL, selection.filterState.assetFilter)
        assertEquals(
            setOf(InventoryActionLogic.ASSET_SCRIPT, InventoryActionLogic.ASSET_SOUND),
            selection.selectedAssetTypes,
        )
        val multiSearch = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Dance",
            filter = selection.filterState,
            selectedAssetTypes = selection.selectedAssetTypes,
        )
        assertEquals(listOf("Dance Beat Sound", "Dance Hud Script"), multiSearch.items.map { it.name })

        // Deselect SCRIPT then SOUND: assetFilter stays ALL and ALL tab returns to browse mode
        selection = selection
            .toggleExtraAssetType(InventoryActionLogic.ASSET_SCRIPT)
            .toggleExtraAssetType(InventoryActionLogic.ASSET_SOUND)
        assertEquals(InventoryAssetFilter.ALL, selection.filterState.assetFilter)
        assertTrue(selection.selectedAssetTypes.isEmpty())
        assertTrue(InventoryActionLogic.isBrowseMode("", selection.filterState, selection.selectedAssetTypes))

        val browseVisible = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = selection.filterState,
            selectedAssetTypes = selection.selectedAssetTypes,
        )
        assertFalse(browseVisible.isGlobalSearch)
        assertEquals(listOf("Scripts"), browseVisible.folders.map { it.name })
    }

    @Test
    fun allTabSearchWithCombinedAssetTypesPermissionsAndCustomSortMatchesReferenceFilter() {
        val state = buildRichInventory()
        val clothingCopyFilter = InventoryFilterState(
            tab = InventoryTab.ALL,
            assetFilter = InventoryAssetFilter.CLOTHING,
            permissionFilters = setOf(
                InventoryPermissionFilter.COPYABLE,
                InventoryPermissionFilter.TRANSFERABLE,
            ),
        )

        // Overlapping assetFilter (CLOTHING = {5, 13}) + selectedAssetTypes ({5}) + permissions + NEWEST_FIRST
        val newest = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "jacket",
            filter = clothingCopyFilter,
            selectedAssetTypes = setOf(5),
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        val expectedNewest = state
            .allLoadedItems(excludeTrash = true)
            .filter { InventoryActionLogic.matchesFilters(state, it, "jacket", clothingCopyFilter, setOf(5)) }
            .let { InventoryActionLogic.sortItemsByOrder(it, InventorySortOrder.NEWEST_FIRST) }
        assertEquals(expectedNewest, newest.items)
        assertEquals(listOf("Leather Jacket", "Evening Outfit Link", "Link Hop 2"), newest.items.map { it.name })

        // NAME_ASC sort order parity
        val nameAsc = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "jacket",
            filter = clothingCopyFilter,
            selectedAssetTypes = setOf(5),
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        val expectedNameAsc = state
            .allLoadedItems(excludeTrash = true)
            .filter { InventoryActionLogic.matchesFilters(state, it, "jacket", clothingCopyFilter, setOf(5)) }
            .let { InventoryActionLogic.sortItemsByOrder(it, InventorySortOrder.NAME_ASC) }
        assertEquals(expectedNameAsc, nameAsc.items)
        assertEquals(listOf("Evening Outfit Link", "Leather Jacket", "Link Hop 2"), nameAsc.items.map { it.name })

        // Disjoint assetFilter (CLOTHING = {5, 13}) + selectedAssetTypes ({6}) must return empty
        val disjoint = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "jacket",
            filter = clothingCopyFilter,
            selectedAssetTypes = setOf(6),
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        assertTrue(disjoint.items.isEmpty())
    }

    @Test
    fun allTabSearchEvaluatesQueryAndSortingOnlyOncePerMatchedItem() {
        val creatorId = UUID(77, 1)
        val objectsFolder = UUID(0, 3)
        val matchedItem = InventoryItem(
            id = UUID(77, 10),
            parentId = objectsFolder,
            name = "Plain Widget",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "no match in name or desc",
            assetId = UUID(77, 20),
            creatorId = creatorId,
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            creationDate = 1_700_001_000,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsFolder to InventoryFolder(objectsFolder, rootId, "Objects", 6, 1),
            ),
            items = mapOf(objectsFolder to listOf(matchedItem)),
            loaded = setOf(rootId, objectsFolder),
        )

        var creatorLookupCount = 0
        val backing = mapOf(creatorId to "Sora Creator")
        val countingKnownNames = object : Map<UUID, String> by backing {
            override fun get(key: UUID): String? {
                if (key == creatorId) creatorLookupCount++
                return backing[key]
            }
        }

        val filter = InventoryFilterState(
            tab = InventoryTab.ALL,
            assetFilter = InventoryAssetFilter.OBJECTS,
            permissionFilters = setOf(InventoryPermissionFilter.COPYABLE),
        )
        var extraSortCount = 0
        val result = InventoryActionLogic.resolveVisibleEntriesInternal(
            state = state,
            currentFolderId = rootId,
            query = "Sora",
            filter = filter,
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_OBJECT),
            sortOrder = InventorySortOrder.NEWEST_FIRST,
            knownNames = countingKnownNames,
            onSort = { extraSortCount++ },
        )

        assertEquals(listOf(matchedItem), result.items)
        assertEquals(
            "matchesSearchQuery must run once per matched item in InventoryTab.ALL, not twice",
            1,
            creatorLookupCount,
        )
        assertEquals(
            "InventoryTab.ALL non-empty query must not re-sort the already-sorted searchItems result",
            0,
            extraSortCount,
        )

        // Sanity check: empty-query filter mode still uses sortedByOrder once
        var emptyQuerySortCount = 0
        val filteredWithoutQuery = InventoryActionLogic.resolveVisibleEntriesInternal(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = filter,
            sortOrder = InventorySortOrder.NAME_ASC,
            knownNames = countingKnownNames,
            onSort = { emptyQuerySortCount++ },
        )
        assertEquals(listOf(matchedItem), filteredWithoutQuery.items)
        assertEquals(1, emptyQuerySortCount)
    }
}
