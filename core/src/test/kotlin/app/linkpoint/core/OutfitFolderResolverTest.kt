package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class OutfitFolderResolverTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val outfitRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")

    private fun baseFolders() = mapOf(
        rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
        cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
        outfitRootId to InventoryFolder(outfitRootId, rootId, "Marketplace Outfit", -1, 1),
    )

    private fun wearableItem(id: UUID, parentId: UUID, name: String, type: WearableType) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = if (type.isBodyPart) 13 else 5,
        invType = 18,
        description = "",
        assetId = UUID.randomUUID(),
        flags = type.code,
    )

    private fun attachmentItem(id: UUID, parentId: UUID, name: String, assetType: Int = 6) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = if (assetType == 49) 22 else 6,
        description = "",
        assetId = UUID.randomUUID(),
    )

    private fun gestureItem(id: UUID, parentId: UUID, name: String) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = ViewerSession.AT_GESTURE,
        invType = 20,
        description = "",
        assetId = UUID.randomUUID(),
    )

    private fun linkItem(id: UUID, parentId: UUID, name: String, targetId: UUID, invType: Int, flags: Int = 0) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = ViewerSession.AT_LINK,
        invType = invType,
        description = "",
        assetId = targetId,
        flags = flags,
    )

    private fun folderLinkItem(id: UUID, parentId: UUID, name: String, targetFolderId: UUID) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = ViewerSession.AT_LINK_FOLDER,
        invType = 8,
        description = "",
        assetId = targetFolderId,
    )

    @Test
    fun batchFetchesNestedUnloadedSubfoldersAndPrefetchesLinkTargetsBeforeClassification() = runBlocking {
        val clothesSubId = UUID.randomUUID()
        val meshSubId = UUID.randomUUID()
        val deepGestureSubId = UUID.randomUUID()
        val libraryFolderId = UUID.randomUUID()

        val shirt = wearableItem(UUID.randomUUID(), clothesSubId, "Jacket", WearableType.JACKET)
        val meshBoots = attachmentItem(UUID.randomUUID(), meshSubId, "Mesh Boots", assetType = 49)
        val primHat = attachmentItem(UUID.randomUUID(), meshSubId, "Prim Hat", assetType = 6)
        val gestureTarget = gestureItem(UUID.randomUUID(), libraryFolderId, "Wave Gesture")
        val gestureLink = linkItem(UUID.randomUUID(), deepGestureSubId, "Wave Link", gestureTarget.id, invType = 20)

        var state = InventoryState(
            rootId = rootId,
            folders = baseFolders() + mapOf(
                clothesSubId to InventoryFolder(clothesSubId, outfitRootId, "Clothes", -1, 1),
                meshSubId to InventoryFolder(meshSubId, outfitRootId, "Mesh", -1, 1),
                libraryFolderId to InventoryFolder(libraryFolderId, rootId, "Gestures", 21, 1),
            ),
            items = mapOf(outfitRootId to emptyList()),
            loaded = setOf(outfitRootId),
        )

        val fetchedBatches = mutableListOf<List<UUID>>()
        val prefetchedLinks = mutableListOf<UUID>()

        val resolver = OutfitFolderResolver(
            inventoryProvider = { state },
            fetchFoldersBatch = { ids ->
                fetchedBatches += ids
                var nextFolders = state.folders
                val nextItems = state.items.toMutableMap()
                val nextLoaded = state.loaded.toMutableSet()
                for (id in ids) {
                    when (id) {
                        clothesSubId -> nextItems[id] = listOf(shirt)

                        meshSubId -> {
                            nextFolders = nextFolders + (
                                deepGestureSubId to InventoryFolder(deepGestureSubId, meshSubId, "Gestures", -1, 1)
                                )
                            nextItems[id] = listOf(meshBoots, primHat)
                        }

                        deepGestureSubId -> nextItems[id] = listOf(gestureLink)
                    }
                    nextLoaded += id
                }
                state = state.copy(folders = nextFolders, items = nextItems, loaded = nextLoaded)
            },
            ensureLinkTargetsLoaded = { links ->
                prefetchedLinks += links.mapNotNull { it.assetId }
                state = state.copy(
                    items = state.items + (libraryFolderId to listOf(gestureTarget)),
                )
            },
        )

        val result = resolver.resolve(outfitRootId)

        assertFalse(result.truncated)
        assertEquals(listOf(listOf(clothesSubId, meshSubId), listOf(deepGestureSubId)), fetchedBatches)
        assertEquals(listOf(gestureTarget.id), prefetchedLinks)
        assertEquals(setOf(outfitRootId, clothesSubId, meshSubId, deepGestureSubId), result.visitedFolderIds)
        assertEquals(listOf(WearableType.JACKET to shirt), result.wearableItems)
        assertEquals(listOf(meshBoots, primHat), result.attachmentItems)
        assertEquals(listOf(gestureLink), result.gestureItems)
    }

    @Test
    fun handlesCyclicFolderLinksAndDeduplicatesDiamondGraphs() = runBlocking {
        val sharedSubId = UUID.randomUUID()
        val branchAId = UUID.randomUUID()
        val branchBId = UUID.randomUUID()

        val sharedHat = attachmentItem(UUID.randomUUID(), sharedSubId, "Shared Hat")
        val duplicateHatLink = linkItem(UUID.randomUUID(), branchBId, "Hat Link", sharedHat.id, invType = 6)

        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders() + mapOf(
                branchAId to InventoryFolder(branchAId, outfitRootId, "Branch A", -1, 1),
                branchBId to InventoryFolder(branchBId, outfitRootId, "Branch B", -1, 1),
                sharedSubId to InventoryFolder(sharedSubId, rootId, "Shared Accessories", -1, 1),
            ),
            items = mapOf(
                outfitRootId to listOf(
                    folderLinkItem(UUID.randomUUID(), outfitRootId, "Self Link", outfitRootId),
                ),
                branchAId to listOf(
                    folderLinkItem(UUID.randomUUID(), branchAId, "Shared Link A", sharedSubId),
                    folderLinkItem(UUID.randomUUID(), branchAId, "Cycle To B", branchBId),
                ),
                branchBId to listOf(
                    folderLinkItem(UUID.randomUUID(), branchBId, "Shared Link B", sharedSubId),
                    folderLinkItem(UUID.randomUUID(), branchBId, "Cycle To A", branchAId),
                    duplicateHatLink,
                ),
                sharedSubId to listOf(
                    sharedHat,
                    folderLinkItem(UUID.randomUUID(), sharedSubId, "Cycle To Root", outfitRootId),
                ),
            ),
            loaded = setOf(outfitRootId, branchAId, branchBId, sharedSubId),
        )

        val resolver = OutfitFolderResolver(
            inventoryProvider = { state },
            fetchFoldersBatch = {},
            ensureLinkTargetsLoaded = {},
        )

        val result = resolver.resolve(outfitRootId)

        assertFalse(result.truncated)
        assertEquals(setOf(outfitRootId, branchAId, branchBId, sharedSubId), result.visitedFolderIds)
        assertEquals(1, result.attachmentItems.size)
        assertEquals(sharedHat.id, state.linkTargetId(result.attachmentItems.single()))
    }

    @Test
    fun excludesTrashSubtreeAndCurrentOutfitFolder() = runBlocking {
        val trashedSubId = UUID.randomUUID()
        val cofSubId = UUID.randomUUID()
        val validSubId = UUID.randomUUID()

        val trashedShirt = wearableItem(UUID.randomUUID(), trashedSubId, "Trashed Shirt", WearableType.SHIRT)
        val cofPants = wearableItem(UUID.randomUUID(), cofSubId, "COF Pants", WearableType.PANTS)
        val validGloves = wearableItem(UUID.randomUUID(), validSubId, "Valid Gloves", WearableType.GLOVES)

        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders() + mapOf(
                trashedSubId to InventoryFolder(trashedSubId, trashId, "Old Outfit", -1, 1),
                cofSubId to InventoryFolder(cofSubId, cofId, "COF Child", -1, 1),
                validSubId to InventoryFolder(validSubId, outfitRootId, "Gloves", -1, 1),
            ),
            items = mapOf(
                outfitRootId to listOf(
                    folderLinkItem(UUID.randomUUID(), outfitRootId, "Link To Trash", trashId),
                    folderLinkItem(UUID.randomUUID(), outfitRootId, "Link To Trashed Sub", trashedSubId),
                    folderLinkItem(UUID.randomUUID(), outfitRootId, "Link To COF", cofId),
                    folderLinkItem(UUID.randomUUID(), outfitRootId, "Link To COF Sub", cofSubId),
                ),
                trashedSubId to listOf(trashedShirt),
                cofSubId to listOf(cofPants),
                validSubId to listOf(validGloves),
            ),
            loaded = setOf(outfitRootId, trashId, trashedSubId, cofId, cofSubId, validSubId),
        )

        val resolver = OutfitFolderResolver(
            inventoryProvider = { state },
            fetchFoldersBatch = {},
            ensureLinkTargetsLoaded = {},
        )

        val result = resolver.resolve(outfitRootId)

        assertEquals(setOf(outfitRootId, validSubId), result.visitedFolderIds)
        assertEquals(listOf(WearableType.GLOVES to validGloves), result.wearableItems)
        assertTrue(trashedSubId !in result.visitedFolderIds)
        assertTrue(trashId !in result.visitedFolderIds)
        assertTrue(cofId !in result.visitedFolderIds)
        assertTrue(cofSubId !in result.visitedFolderIds)
    }

    @Test
    fun enforcesMaxDepthCapOfEight() = runBlocking {
        val folders = baseFolders().toMutableMap()
        val items = mutableMapOf<UUID, List<InventoryItem>>()
        val loaded = mutableSetOf(outfitRootId)
        val chainIds = mutableListOf(outfitRootId)

        var parentId = outfitRootId
        for (depth in 1..10) {
            val id = UUID.randomUUID()
            folders[id] = InventoryFolder(id, parentId, "Level $depth", -1, 1)
            items[id] = listOf(attachmentItem(UUID.randomUUID(), id, "Item $depth"))
            loaded += id
            chainIds += id
            parentId = id
        }

        val state = InventoryState(rootId = rootId, folders = folders, items = items, loaded = loaded)
        val resolver = OutfitFolderResolver(
            inventoryProvider = { state },
            fetchFoldersBatch = {},
            ensureLinkTargetsLoaded = {},
        )

        val result = resolver.resolve(outfitRootId)

        assertTrue("Depth > 8 must mark result truncated", result.truncated)
        assertEquals(
            "Root (depth 0) plus levels 1..8 = 9 folders",
            OutfitFolderResolver.DEFAULT_MAX_DEPTH + 1,
            result.visitedFolderIds.size,
        )
        assertTrue(chainIds[8] in result.visitedFolderIds)
        assertFalse(chainIds[9] in result.visitedFolderIds)
        assertFalse(chainIds[10] in result.visitedFolderIds)
        assertEquals(8, result.attachmentItems.size)
    }

    @Test
    fun enforcesMaxFoldersCapOfSixtyFour() = runBlocking {
        val folders = baseFolders().toMutableMap()
        val items = mutableMapOf<UUID, List<InventoryItem>>()
        val loaded = mutableSetOf(outfitRootId)

        for (i in 1..70) {
            val id = UUID.randomUUID()
            folders[id] = InventoryFolder(id, outfitRootId, "Child $i", -1, 1)
            items[id] = listOf(attachmentItem(UUID.randomUUID(), id, "Attachment $i"))
            loaded += id
        }

        val state = InventoryState(rootId = rootId, folders = folders, items = items, loaded = loaded)
        val resolver = OutfitFolderResolver(
            inventoryProvider = { state },
            fetchFoldersBatch = {},
            ensureLinkTargetsLoaded = {},
        )

        val result = resolver.resolve(outfitRootId)

        assertTrue("Folder count > 64 must mark result truncated", result.truncated)
        assertEquals(OutfitFolderResolver.DEFAULT_MAX_FOLDERS, result.visitedFolderIds.size)
        assertEquals(OutfitFolderResolver.DEFAULT_MAX_FOLDERS - 1, result.attachmentItems.size)
    }
}
