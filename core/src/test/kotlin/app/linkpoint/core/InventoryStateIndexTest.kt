package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.tools.RlvaEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InventoryStateIndexTest {

    @Test
    fun `copy invalidates lazy itemById, childrenByParent, and trashFolderId caches while preserving data class equality`() {
        val rootId = UUID(0, 1)
        val folderAId = UUID(0, 2)
        val folderBId = UUID(0, 3)
        val trashId = UUID(0, 4)
        val item1Id = UUID(1, 1)
        val item2Id = UUID(1, 2)

        val folderRoot = InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1)
        val folderA = InventoryFolder(folderAId, rootId, "zeta", typeDefault = -1, version = 1)
        val folderB = InventoryFolder(folderBId, rootId, "Alpha", typeDefault = -1, version = 1)
        val trashFolder = InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1)

        val item1 = InventoryItem(item1Id, folderAId, "Shirt", assetType = 5, invType = 18, description = "", assetId = UUID(2, 1), flags = 4)
        val item2 = InventoryItem(item2Id, folderBId, "Jacket", assetType = 5, invType = 18, description = "", assetId = UUID(2, 2), flags = 8)

        val initial = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to folderRoot, folderAId to folderA),
            items = mapOf(folderAId to listOf(item1)),
            loaded = setOf(folderAId),
        )

        // Force initialization of all lazy indexes on `initial`.
        assertEquals(listOf(folderA), initial.children(rootId))
        assertEquals(item1, initial.findItem(item1Id))
        assertNull(initial.findItem(item2Id))
        assertNull(initial.trashFolderId())
        assertEquals(setOf(rootId, folderAId), initial.subtreeFolderIds(rootId))

        // Identical snapshot with untouched lazy indexes must still be equal with identical hashCode.
        val untouchedEqual = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to folderRoot, folderAId to folderA),
            items = mapOf(folderAId to listOf(item1)),
            loaded = setOf(folderAId),
        )
        assertEquals(initial, untouchedEqual)
        assertEquals(initial.hashCode(), untouchedEqual.hashCode())

        // Copy adding a folder, Trash folder, and new item must build fresh indexes.
        val updated = initial.copy(
            folders = initial.folders + (folderBId to folderB) + (trashId to trashFolder),
            items = initial.items + (folderBId to listOf(item2)),
            loaded = initial.loaded + folderBId,
        )

        // Case-insensitive alphabetical ordering: Alpha < Trash < zeta
        assertEquals(listOf(folderB, trashFolder, folderA), updated.children(rootId))
        assertEquals(item2, updated.findItem(item2Id))
        assertEquals(trashId, updated.trashFolderId())
        assertEquals(setOf(rootId, folderAId, folderBId, trashId), updated.subtreeFolderIds(rootId))

        // Original snapshot remains completely unchanged.
        assertEquals(listOf(folderA), initial.children(rootId))
        assertNull(initial.findItem(item2Id))
        assertNull(initial.trashFolderId())

        // Copy removing Trash and item1 must reflect removals.
        val pruned = updated.copy(
            folders = updated.folders - trashId - folderAId,
            items = updated.items - folderAId,
            loaded = updated.loaded - folderAId,
        )
        assertEquals(listOf(folderB), pruned.children(rootId))
        assertNull(pruned.findItem(item1Id))
        assertEquals(item2, pruned.findItem(item2Id))
        assertNull(pruned.trashFolderId())
        assertEquals(setOf(rootId, folderBId), pruned.subtreeFolderIds(rootId))
    }

    @Test
    fun `resolveItem, linkTargetId, effectiveAssetType, and resolveWearableType handle cycles, chains, and fallbacks`() {
        val folderId = UUID(0, 10)
        val selfLinkId = UUID(1, 10)
        val cycleAId = UUID(1, 11)
        val cycleBId = UUID(1, 12)
        val chain1Id = UUID(1, 13)
        val chain2Id = UUID(1, 14)
        val targetJacketId = UUID(1, 15)
        val unresolvedLinkId = UUID(1, 16)
        val missingTargetId = UUID(1, 99)

        val selfLink = InventoryItem(
            id = selfLinkId,
            parentId = folderId,
            name = "Self Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = selfLinkId,
            flags = WearableType.SHIRT.code,
        )
        val cycleA = InventoryItem(
            id = cycleAId,
            parentId = folderId,
            name = "Cycle A",
            assetType = 24,
            invType = 6,
            description = "",
            assetId = cycleBId,
        )
        val cycleB = InventoryItem(
            id = cycleBId,
            parentId = folderId,
            name = "Cycle B",
            assetType = 24,
            invType = 6,
            description = "",
            assetId = cycleAId,
        )
        val targetJacket = InventoryItem(
            id = targetJacketId,
            parentId = folderId,
            name = "Leather Jacket",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID(2, 15),
            flags = WearableType.JACKET.code,
        )
        val chain2 = InventoryItem(
            id = chain2Id,
            parentId = folderId,
            name = "Link 2",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = targetJacketId,
        )
        val chain1 = InventoryItem(
            id = chain1Id,
            parentId = folderId,
            name = "Link 1",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = chain2Id,
        )
        val unresolvedLink = InventoryItem(
            id = unresolvedLinkId,
            parentId = folderId,
            name = "Unresolved Skin Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = missingTargetId,
            flags = WearableType.SKIN.code,
        )

        val inv = InventoryState(
            rootId = folderId,
            folders = mapOf(folderId to InventoryFolder(folderId, UUID(0, 0), "Root", typeDefault = 8, version = 1)),
            items = mapOf(folderId to listOf(selfLink, cycleA, cycleB, targetJacket, chain2, chain1, unresolvedLink)),
            loaded = setOf(folderId),
        )

        // Self-cycle terminates cleanly and falls back to invType/flags.
        assertEquals(selfLink, inv.resolveItem(selfLink))
        assertEquals(selfLinkId, inv.linkTargetId(selfLink))
        assertEquals(5, inv.effectiveAssetType(selfLink))
        assertEquals(WearableType.SHIRT, inv.resolveWearableType(selfLink))

        // 2-node cycle terminates cleanly without infinite loop.
        assertEquals(cycleA, inv.resolveItem(cycleA))
        assertEquals(cycleAId, inv.linkTargetId(cycleA))
        assertEquals(6, inv.effectiveAssetType(cycleA))
        assertNull(inv.resolveWearableType(cycleA))

        // Multi-hop link chain resolves all the way to the real target item.
        assertEquals(targetJacket, inv.resolveItem(chain1))
        assertEquals(targetJacketId, inv.linkTargetId(chain1))
        assertEquals(5, inv.effectiveAssetType(chain1))
        assertEquals(WearableType.JACKET, inv.resolveWearableType(chain1))

        // Unresolved link target returns missingTargetId and falls back to body-part assetType (13) and SKIN wearable.
        assertEquals(unresolvedLink, inv.resolveItem(unresolvedLink))
        assertEquals(missingTargetId, inv.linkTargetId(unresolvedLink))
        assertEquals(13, inv.effectiveAssetType(unresolvedLink))
        assertEquals(WearableType.SKIN, inv.resolveWearableType(unresolvedLink))
    }

    @Test
    fun `landmark link resolves through landmark index without initializing itemById`() {
        val landmarksId = UUID(0, 3)
        val favoritesId = UUID(0, 23)
        val landmarkId = UUID(1, 3)
        val landmarkAssetId = UUID(2, 3)
        val landmark = InventoryItem(
            id = landmarkId,
            parentId = landmarksId,
            name = "Alpha Plaza",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = landmarkAssetId,
        )
        val favoriteLink = InventoryItem(
            id = UUID(1, 23),
            parentId = favoritesId,
            name = "Alpha Plaza",
            assetType = 24,
            invType = 3,
            description = "",
            assetId = landmarkId,
        )
        val inv = InventoryState(
            rootId = UUID(0, 1),
            folders = mapOf(
                landmarksId to InventoryFolder(landmarksId, UUID(0, 1), "Landmarks", typeDefault = 3, version = 1),
                favoritesId to InventoryFolder(favoritesId, UUID(0, 1), "Favorites", typeDefault = 23, version = 1),
            ),
            items = mapOf(landmarksId to listOf(landmark), favoritesId to listOf(favoriteLink)),
            loaded = setOf(landmarksId, favoritesId),
        )

        assertEquals(landmark, inv.resolveItem(favoriteLink))
        assertEquals(landmarkId, inv.linkTargetId(favoriteLink))
        assertFalse(
            "tracked landmark link resolution must not initialize itemById",
            inv.isItemByIdInitialized(),
        )
    }

    @Test
    fun `subtreeFolderIds handles cyclic parent pointers without looping`() {
        val a = UUID(0, 100)
        val b = UUID(0, 101)
        val c = UUID(0, 102)
        val inv = InventoryState(
            rootId = a,
            folders = mapOf(
                a to InventoryFolder(a, c, "A", typeDefault = -1, version = 1),
                b to InventoryFolder(b, a, "B", typeDefault = -1, version = 1),
                c to InventoryFolder(c, b, "C", typeDefault = -1, version = 1),
            ),
        )
        assertEquals(setOf(a, b, c), inv.subtreeFolderIds(a))
    }

    @Test
    fun `concurrent readers safely initialize lazy indexes on the same snapshot`() {
        val rootId = UUID(0, 1)
        val folders = LinkedHashMap<UUID, InventoryFolder>()
        val items = LinkedHashMap<UUID, List<InventoryItem>>()
        folders[rootId] = InventoryFolder(rootId, UUID(0, 0), "Root", typeDefault = 8, version = 1)
        val trashId = UUID(0, 2)
        folders[trashId] = InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1)
        val targetIds = ArrayList<UUID>()
        for (i in 0 until 200) {
            val fid = UUID(1, i.toLong())
            folders[fid] = InventoryFolder(fid, rootId, "Folder_${200 - i}", typeDefault = -1, version = 1)
            val iid = UUID(2, i.toLong())
            targetIds.add(iid)
            items[fid] = listOf(InventoryItem(iid, fid, "Item_$i", assetType = 5, invType = 18, description = "", assetId = UUID(3, i.toLong())))
        }

        val inv = InventoryState(rootId = rootId, folders = folders, items = items, loaded = folders.keys)
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        try {
            val tasks = (0 until threads).map { t ->
                pool.submit(
                    Callable {
                        startGate.await(5, TimeUnit.SECONDS)
                        assertEquals(trashId, inv.trashFolderId())
                        assertEquals(201, inv.children(rootId).size)
                        assertEquals(202, inv.subtreeFolderIds(rootId).size)
                        val found = inv.findItem(targetIds[t * 10])
                        assertNotNull(found)
                        found!!.id
                    },
                )
            }
            startGate.countDown()
            tasks.forEachIndexed { idx, future ->
                assertEquals(targetIds[idx * 10], future.get(10, TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `large inventory queries avoid linear scans across 20000 items and 3000 folders`() {
        val rootId = UUID(0, 1)
        val rlvRootId = UUID(0, 2)
        val subtreeRootId = UUID(0, 3)
        val folders = LinkedHashMap<UUID, InventoryFolder>(3100)
        val items = LinkedHashMap<UUID, List<InventoryItem>>(3100)

        folders[rootId] = InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1)
        folders[rlvRootId] = InventoryFolder(rlvRootId, rootId, "#RLV", typeDefault = -1, version = 1)
        folders[subtreeRootId] = InventoryFolder(subtreeRootId, rootId, "PurgeTarget", typeDefault = -1, version = 1)

        // Build a 100-folder subtree under PurgeTarget.
        val subtreeFolderIds = ArrayList<UUID>(101)
        subtreeFolderIds.add(subtreeRootId)
        for (i in 0 until 100) {
            val parent = subtreeFolderIds[i / 4]
            val fid = UUID(10, i.toLong())
            folders[fid] = InventoryFolder(fid, parent, "Sub_$i", typeDefault = -1, version = 1)
            subtreeFolderIds.add(fid)
        }

        // Build 2,850 background folders with 20,000 real items.
        val realItemIds = ArrayList<UUID>(20_000)
        var itemSeq = 0L
        for (f in 0 until 2850) {
            val fid = UUID(20, f.toLong())
            folders[fid] = InventoryFolder(fid, rootId, "BgFolder_$f", typeDefault = -1, version = 1)
            val perFolder = if (f < 2849) 7 else (20_000 - itemSeq.toInt())
            val list = ArrayList<InventoryItem>(perFolder)
            for (k in 0 until perFolder) {
                val iid = UUID(30, itemSeq)
                realItemIds.add(iid)
                list.add(
                    InventoryItem(
                        id = iid,
                        parentId = fid,
                        name = "Wearable_$itemSeq",
                        assetType = 5,
                        invType = 18,
                        description = "",
                        assetId = UUID(31, itemSeq),
                        flags = WearableType.SHIRT.code,
                    ),
                )
                itemSeq++
            }
            items[fid] = list
        }

        // Build a #RLV tree with 10 child folders x 3 grandchildren, each holding 5 AT_LINK items to the tail of realItemIds.
        val linkItems = ArrayList<InventoryItem>(200)
        var linkSeq = 0L
        for (c in 0 until 10) {
            val childId = UUID(40, c.toLong())
            folders[childId] = InventoryFolder(childId, rlvRootId, "Outfit_$c", typeDefault = -1, version = 1)
            for (g in 0 until 3) {
                val grandId = UUID(41, (c * 10 + g).toLong())
                folders[grandId] = InventoryFolder(grandId, childId, "Layer_$g", typeDefault = -1, version = 1)
                val links = ArrayList<InventoryItem>(5)
                for (k in 0 until 5) {
                    val targetId = realItemIds[realItemIds.size - 1 - (linkSeq.toInt() % 500)]
                    val link = InventoryItem(
                        id = UUID(50, linkSeq),
                        parentId = grandId,
                        name = "Link_$linkSeq",
                        assetType = 24,
                        invType = 18,
                        description = "",
                        assetId = targetId,
                        flags = WearableType.SHIRT.code,
                    )
                    links.add(link)
                    linkItems.add(link)
                    linkSeq++
                }
                items[grandId] = links
            }
        }

        val inv = InventoryState(rootId = rootId, folders = folders, items = items, loaded = folders.keys)
        val rlva = RlvaEngine()
        val wornIds = setOf(realItemIds.last())

        assertFalse("itemById index must stay lazy before link resolution", inv.isItemByIdInitialized())

        // Warm lazy indexes once.
        assertEquals(realItemIds.last(), inv.resolveItem(linkItems.first()).id)
        assertTrue("Resolving AT_LINK items must initialize the lazy itemById index", inv.isItemByIdInitialized())
        val expectedSubtree = inv.subtreeFolderIds(subtreeRootId)
        assertEquals(101, expectedSubtree.size)
        val reply = rlva.querySharedFolderReply(inv, "", includeWornState = true, wornItemIds = wornIds)
        assertTrue(reply.startsWith("|0"))

        // Verify repeated indexed operations remain consistent on the warmed snapshot.
        repeat(10) {
            val r = rlva.querySharedFolderReply(inv, "", includeWornState = true, wornItemIds = wornIds)
            assertEquals(reply, r)
        }
        repeat(100) { idx ->
            val link = linkItems[idx % linkItems.size]
            val resolved = inv.resolveItem(link)
            assertEquals(link.assetId, resolved.id)
            assertEquals(5, resolved.assetType)
        }
        repeat(10) {
            assertEquals(expectedSubtree, inv.subtreeFolderIds(subtreeRootId))
        }
        assertTrue(inv.isItemByIdInitialized())
    }

    @Test
    fun `destinationValidationError and eligibleMoveTargets reject Current Outfit, Trash, missing folders, and self subtrees`() {
        val rootId = UUID(0, 1)
        val userFolderId = UUID(0, 2)
        val userSubfolderId = UUID(0, 3)
        val trashId = UUID(0, 14)
        val trashSubfolderId = UUID(0, 114)
        val cofId = UUID(0, 46)
        val cofSubfolderId = UUID(0, 146)
        val missingFolderId = UUID(0, 999)

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1),
                userFolderId to InventoryFolder(userFolderId, rootId, "Projects", typeDefault = -1, version = 1),
                userSubfolderId to InventoryFolder(userSubfolderId, userFolderId, "Drafts", typeDefault = -1, version = 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1),
                trashSubfolderId to InventoryFolder(trashSubfolderId, trashId, "Old", typeDefault = -1, version = 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", typeDefault = 46, version = 1),
                cofSubfolderId to InventoryFolder(cofSubfolderId, cofId, "Nested COF", typeDefault = -1, version = 1),
            ),
        )

        assertTrue(inv.isInCurrentOutfit(cofId))
        assertTrue(inv.isInCurrentOutfit(cofSubfolderId))
        assertFalse(inv.isInCurrentOutfit(rootId))
        assertFalse(inv.isInCurrentOutfit(userFolderId))
        assertFalse(inv.isInCurrentOutfit(missingFolderId))

        // Valid destinations pass
        assertNull(inv.destinationValidationError(rootId))
        assertTrue(inv.isValidDestinationFolder(userFolderId))
        assertTrue(inv.isValidDestinationFolder(userSubfolderId))

        // Unknown / missing folder ID is rejected
        assertNotNull(inv.destinationValidationError(missingFolderId))
        assertFalse(inv.isValidDestinationFolder(missingFolderId))

        // Current Outfit and its descendants are always rejected, even when allowTrash = true
        assertNotNull(inv.destinationValidationError(cofId))
        assertNotNull(inv.destinationValidationError(cofSubfolderId))
        assertFalse(inv.isValidDestinationFolder(cofId, allowTrash = true))
        assertFalse(inv.isValidDestinationFolder(cofSubfolderId, allowTrash = true))

        // Trash and its descendants are rejected by default, allowed only when allowTrash = true
        assertNotNull(inv.destinationValidationError(trashId))
        assertNotNull(inv.destinationValidationError(trashSubfolderId))
        assertTrue(inv.isValidDestinationFolder(trashId, allowTrash = true))
        assertTrue(inv.isValidDestinationFolder(trashSubfolderId, allowTrash = true))

        // Moving a folder into itself or its descendant is rejected
        assertNotNull(inv.destinationValidationError(userFolderId, movingFolderId = userFolderId))
        assertNotNull(inv.destinationValidationError(userSubfolderId, movingFolderId = userFolderId))
        assertTrue(inv.isValidDestinationFolder(rootId, movingFolderId = userFolderId))

        // eligibleMoveTargets excludes Current Outfit, Current Outfit subtree, Trash, Trash subtree, and movingFolderId subtree
        val targetsForItem = inv.eligibleMoveTargets().map { it.id }.toSet()
        assertEquals(setOf(rootId, userFolderId, userSubfolderId), targetsForItem)

        val targetsForProjects = inv.eligibleMoveTargets(movingFolderId = userFolderId).map { it.id }.toSet()
        assertEquals(setOf(rootId), targetsForProjects)
    }

    @Test
    fun `lostAndFoundFolderId resolves personal Lost And Found and excludes library folders`() {
        val rootId = UUID(0, 1)
        val libRootId = UUID(0, 2)
        val libLostAndFoundId = UUID(0, 3)
        val personalLostAndFoundId = UUID(0, 4)

        val libraryOnly = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1),
                libRootId to InventoryFolder(libRootId, UUID(0, 0), "Library", typeDefault = 8, version = 1),
                libLostAndFoundId to InventoryFolder(libLostAndFoundId, libRootId, "Lost And Found", typeDefault = 16, version = 1),
            ),
        )
        assertNull(libraryOnly.lostAndFoundFolderId())

        val withPersonal = libraryOnly.copy(
            folders = libraryOnly.folders + (
                personalLostAndFoundId to InventoryFolder(
                    personalLostAndFoundId,
                    rootId,
                    "Lost And Found",
                    typeDefault = 16,
                    version = 1,
                )
                ),
        )
        assertEquals(personalLostAndFoundId, withPersonal.lostAndFoundFolderId())
        assertNull(libraryOnly.lostAndFoundFolderId())

        val removed = withPersonal.copy(folders = withPersonal.folders - personalLostAndFoundId)
        assertNull(removed.lostAndFoundFolderId())
    }

    @Test
    fun `isItemOrTargetInTrash checks direct items, trash subfolders, resolved links, and pre-resolved targets`() {
        val rootId = UUID(0, 1)
        val clothingId = UUID(0, 2)
        val outfitId = UUID(0, 3)
        val trashId = UUID(0, 4)
        val trashSubfolderId = UUID(0, 5)

        val liveShirt = InventoryItem(UUID(1, 1), clothingId, "Live Shirt", 5, 18, "", UUID(2, 1), flags = WearableType.SHIRT.code)
        val trashedJacket = InventoryItem(UUID(1, 2), trashId, "Trashed Jacket", 5, 18, "", UUID(2, 2), flags = WearableType.JACKET.code)
        val nestedTrashedBoots = InventoryItem(UUID(1, 3), trashSubfolderId, "Nested Trashed Boots", 5, 18, "", UUID(2, 3), flags = WearableType.SHOES.code)
        val linkToLive = InventoryItem(UUID(1, 4), outfitId, "Link to Live", 24, 18, "", liveShirt.id, flags = WearableType.SHIRT.code)
        val linkToTrashed = InventoryItem(UUID(1, 5), outfitId, "Link to Trashed", 24, 18, "", trashedJacket.id, flags = WearableType.JACKET.code)
        val chainedLinkToNestedTrash = InventoryItem(UUID(1, 6), outfitId, "Chained Link", 24, 18, "", UUID(1, 7), flags = WearableType.SHOES.code)
        val intermediateLink = InventoryItem(UUID(1, 7), clothingId, "Intermediate Link", 24, 18, "", nestedTrashedBoots.id, flags = WearableType.SHOES.code)
        val trashedLinkToLive = InventoryItem(UUID(1, 8), trashId, "Trashed Link to Live", 24, 18, "", liveShirt.id, flags = WearableType.SHIRT.code)
        val brokenLink = InventoryItem(UUID(1, 9), outfitId, "Broken Link", 24, 18, "", UUID(9, 9), flags = WearableType.SHIRT.code)

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", typeDefault = 5, version = 1),
                outfitId to InventoryFolder(outfitId, rootId, "Night Out", typeDefault = 47, version = 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1),
                trashSubfolderId to InventoryFolder(trashSubfolderId, trashId, "Old Box", typeDefault = -1, version = 1),
            ),
            items = mapOf(
                clothingId to listOf(liveShirt, intermediateLink),
                outfitId to listOf(linkToLive, linkToTrashed, chainedLinkToNestedTrash, brokenLink),
                trashId to listOf(trashedJacket, trashedLinkToLive),
                trashSubfolderId to listOf(nestedTrashedBoots),
            ),
            loaded = setOf(rootId, clothingId, outfitId, trashId, trashSubfolderId),
        )

        assertFalse(inv.isItemOrTargetInTrash(liveShirt))
        assertFalse(inv.isItemOrTargetInTrash(linkToLive))
        assertFalse(inv.isItemOrTargetInTrash(linkToLive, liveShirt))
        assertFalse(inv.isItemOrTargetInTrash(brokenLink))

        assertTrue(inv.isItemOrTargetInTrash(trashedJacket))
        assertTrue(inv.isItemOrTargetInTrash(nestedTrashedBoots))
        assertTrue(inv.isItemOrTargetInTrash(linkToTrashed))
        assertTrue(inv.isItemOrTargetInTrash(linkToTrashed, trashedJacket))
        assertTrue(inv.isItemOrTargetInTrash(chainedLinkToNestedTrash))
        assertTrue(inv.isItemOrTargetInTrash(trashedLinkToLive))
        assertTrue(inv.isItemOrTargetInTrash(trashedLinkToLive, liveShirt))

        // Without a Trash folder in InventoryState, fast path returns false for all items and links.
        val withoutTrash = inv.copy(folders = inv.folders - trashId - trashSubfolderId)
        assertFalse(withoutTrash.isItemOrTargetInTrash(trashedJacket))
        assertFalse(withoutTrash.isItemOrTargetInTrash(linkToTrashed))
    }
}
