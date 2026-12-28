package app.linkpoint.viewer

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class McpInventoryResolverTest {

    private val rootId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val myOutfitsId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val trashId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val cofId = UUID.fromString("00000000-0000-0000-0000-000000000004")
    private val clothingId = UUID.fromString("00000000-0000-0000-0000-000000000005")
    private val libraryRootId = UUID.fromString("00000000-0000-0000-0000-000000000006")
    private val libraryOwnerId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private fun folder(
        id: UUID,
        parentId: UUID?,
        name: String,
        typeDefault: Int = -1,
    ) = InventoryFolder(
        id = id,
        parentId = parentId,
        name = name,
        typeDefault = typeDefault,
        version = 1,
    )

    private fun item(
        id: UUID,
        parentId: UUID,
        name: String,
        assetType: Int = 6,
        assetId: UUID? = id,
        ownerId: UUID = UUID(0L, 0L),
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = assetType,
        description = "",
        assetId = assetId,
        ownerId = ownerId,
    )

    private fun baseFolders(): Map<UUID, InventoryFolder> = linkedMapOf(
        rootId to folder(rootId, null, "My Inventory", typeDefault = 8),
        myOutfitsId to folder(myOutfitsId, rootId, "My Outfits", typeDefault = 48),
        trashId to folder(trashId, rootId, "Trash", typeDefault = 14),
        cofId to folder(cofId, rootId, "Current Outfit", typeDefault = 46),
        clothingId to folder(clothingId, rootId, "Clothing", typeDefault = 5),
        libraryRootId to folder(libraryRootId, null, "Library", typeDefault = 8),
    )

    @Test
    fun `resolveOutfitFolderByQuery scopes to My Outfits and excludes Trash, COF, Library, and non-outfit folders`() {
        val trashOutfitId = UUID.fromString("00000000-0000-0000-0000-000000000101")
        val cofSubfolderId = UUID.fromString("00000000-0000-0000-0000-000000000102")
        val libOutfitId = UUID.fromString("00000000-0000-0000-0000-000000000103")
        val clothingSubfolderId = UUID.fromString("00000000-0000-0000-0000-000000000104")
        val realOutfitId = UUID.fromString("00000000-0000-0000-0000-000000000105")

        val folders = baseFolders().toMutableMap().apply {
            put(trashOutfitId, folder(trashOutfitId, trashId, "Club", typeDefault = 47))
            put(cofSubfolderId, folder(cofSubfolderId, cofId, "Club", typeDefault = 47))
            put(libOutfitId, folder(libOutfitId, libraryRootId, "Club", typeDefault = 47))
            put(clothingSubfolderId, folder(clothingSubfolderId, clothingId, "Club", typeDefault = -1))
            put(realOutfitId, folder(realOutfitId, myOutfitsId, "Club Night", typeDefault = 47))
        }
        val inv = InventoryState(
            rootId = rootId,
            folders = folders,
            loaded = setOf(myOutfitsId),
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
        )

        val matched = McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "Club")
        assertNotNull(matched)
        assertEquals(realOutfitId, matched?.id)

        // Never matches My Outfits container itself.
        assertNull(McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "My Outfits"))
        // Never matches Trash, COF, Library, or Clothing folders when no My Outfits folder matches.
        assertNull(McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "Trash"))
        assertNull(McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "Current Outfit"))
        assertNull(McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "Library"))
        assertNull(McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "Clothing"))
    }

    @Test
    fun `resolveOutfitFolderByQuery prefers exact case-insensitive match over substring match`() {
        val partialId = UUID.fromString("00000000-0000-0000-0000-000000000201")
        val exactId = UUID.fromString("00000000-0000-0000-0000-000000000202")
        val folders = baseFolders().toMutableMap().apply {
            put(partialId, folder(partialId, myOutfitsId, "Casual Friday", typeDefault = 47))
            put(exactId, folder(exactId, myOutfitsId, "casual", typeDefault = 47))
        }
        val inv = InventoryState(
            rootId = rootId,
            folders = folders,
            loaded = setOf(myOutfitsId),
        )

        val matched = McpSessionBridgeImpl.resolveOutfitFolderByQuery(inv, myOutfitsId, "CASUAL")
        assertEquals(exactId, matched?.id)
    }

    @Test
    fun `resolvePersonalItemByQuery excludes Trash, Trash link targets, COF links, and Library items`() {
        val trashItemId = UUID.fromString("00000000-0000-0000-0000-000000000301")
        val linkToTrashId = UUID.fromString("00000000-0000-0000-0000-000000000302")
        val cofLinkId = UUID.fromString("00000000-0000-0000-0000-000000000303")
        val libraryItemId = UUID.fromString("00000000-0000-0000-0000-000000000304")
        val orphanLibraryItemId = UUID.fromString("00000000-0000-0000-0000-000000000305")
        val orphanFolderId = UUID.fromString("00000000-0000-0000-0000-000000000399")
        val validItemId = UUID.fromString("00000000-0000-0000-0000-000000000306")

        val inv = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = linkedMapOf(
                trashId to listOf(item(trashItemId, trashId, "Jacket")),
                cofId to listOf(item(cofLinkId, cofId, "Jacket", assetType = 24, assetId = validItemId)),
                libraryRootId to listOf(item(libraryItemId, libraryRootId, "Jacket", ownerId = libraryOwnerId)),
                orphanFolderId to listOf(item(orphanLibraryItemId, orphanFolderId, "Jacket", ownerId = libraryOwnerId)),
                clothingId to listOf(
                    item(linkToTrashId, clothingId, "Jacket", assetType = 24, assetId = trashItemId),
                    item(validItemId, clothingId, "Denim Jacket"),
                ),
            ),
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
        )

        val matched = McpSessionBridgeImpl.resolvePersonalItemByQuery(inv, "Jacket")
        assertNotNull(matched)
        assertEquals(validItemId, matched?.id)
    }

    @Test
    fun `resolvePersonalItemByQuery ranks exact match before substring and prefers worn items for detach`() {
        val substringItemId = UUID.fromString("00000000-0000-0000-0000-000000000401")
        val exactUnwornItemId = UUID.fromString("00000000-0000-0000-0000-000000000402")
        val wornSubstringItemId = UUID.fromString("00000000-0000-0000-0000-000000000403")
        val wornLinkId = UUID.fromString("00000000-0000-0000-0000-000000000404")
        val wornTargetId = UUID.fromString("00000000-0000-0000-0000-000000000405")

        val inv = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = linkedMapOf(
                clothingId to listOf(
                    item(substringItemId, clothingId, "Black Boots"),
                    item(exactUnwornItemId, clothingId, "Boots"),
                    item(wornSubstringItemId, clothingId, "Red Boots"),
                    item(wornLinkId, clothingId, "Boots", assetType = 24, assetId = wornTargetId),
                ),
            ),
        )

        // Without worn preference (wear_item), exact match wins over substring.
        val wearPick = McpSessionBridgeImpl.resolvePersonalItemByQuery(inv, "boots")
        assertEquals(exactUnwornItemId, wearPick?.id)

        // With worn preference (detach_item), worn item wins over unworn exact match.
        val detachWornSubstring = McpSessionBridgeImpl.resolvePersonalItemByQuery(
            inv = inv,
            query = "boots",
            preferredWornItemIds = setOf(wornSubstringItemId),
        )
        assertEquals(wornSubstringItemId, detachWornSubstring?.id)

        // When both an exact worn link and a substring worn item match, exact worn wins.
        val detachWornExact = McpSessionBridgeImpl.resolvePersonalItemByQuery(
            inv = inv,
            query = "boots",
            preferredWornItemIds = setOf(wornSubstringItemId, wornTargetId),
        )
        assertEquals(wornLinkId, detachWornExact?.id)
    }

    @Test
    fun `wear_outfit cold-start with folderUuid fetches My Outfits on demand and delegates to wearOutfitFolderResult`() = runBlocking {
        val outfitId = UUID.fromString("00000000-0000-0000-0000-000000000501")
        var currentInv = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            loaded = emptySet(),
        )
        val fetchedFolders = mutableListOf<UUID>()
        val wornCalls = mutableListOf<Pair<UUID, Boolean>>()

        val result = McpSessionBridgeImpl.executeWearOrDetachInventory(
            arguments = buildJsonObject {
                put("action", "wear_outfit")
                put("folderUuid", outfitId.toString())
                put("query", "Evening")
                put("replaceOutfit", true)
            },
            isConnected = { true },
            inventory = { currentInv },
            myOutfitsFolderId = { myOutfitsId },
            wornItemIds = { emptySet() },
            fetchFolder = { id ->
                fetchedFolders += id
                // Even if outfitId is not yet in inv.folders after My Outfits fetch, fallback still works.
                currentInv = currentInv.copy(loaded = currentInv.loaded + id)
            },
            wearOutfitFolder = { id, replace ->
                wornCalls += id to replace
                OutfitActionResult.Success(itemCount = 4)
            },
            attachItem = { OutfitActionResult.Success() },
            takeOffOrDetachItem = { OutfitActionResult.Success() },
            resolveAttachmentPointName = { null },
            detachItemById = { _, _ -> OutfitActionResult.Success() },
        )

        assertFalse(result.isError)
        assertEquals(listOf(myOutfitsId), fetchedFolders)
        assertEquals(listOf(outfitId to true), wornCalls)
        assertTrue(result.text.contains("Evening"))
    }

    @Test
    fun `wear_outfit with folderUuid rejects Trash and Current Outfit immediately without fetching`() = runBlocking {
        val trashChildId = UUID.fromString("00000000-0000-0000-0000-000000000601")
        val folders = baseFolders().toMutableMap().apply {
            put(trashChildId, folder(trashChildId, trashId, "Old Outfit", typeDefault = 47))
        }
        val inv = InventoryState(rootId = rootId, folders = folders, loaded = emptySet())
        val fetched = mutableListOf<UUID>()
        val worn = mutableListOf<UUID>()

        for (blockedId in listOf(trashId, trashChildId, cofId)) {
            val res = McpSessionBridgeImpl.executeWearOrDetachInventory(
                arguments = buildJsonObject {
                    put("action", "wear_outfit")
                    put("folderUuid", blockedId.toString())
                },
                isConnected = { true },
                inventory = { inv },
                myOutfitsFolderId = { myOutfitsId },
                wornItemIds = { emptySet() },
                fetchFolder = { fetched += it },
                wearOutfitFolder = { id, _ ->
                    worn += id
                    OutfitActionResult.Success()
                },
                attachItem = { OutfitActionResult.Success() },
                takeOffOrDetachItem = { OutfitActionResult.Success() },
                resolveAttachmentPointName = { null },
                detachItemById = { _, _ -> OutfitActionResult.Success() },
            )
            assertTrue("Expected error for blocked folder $blockedId", res.isError)
        }
        assertTrue("Must not fetch My Outfits for rejected folderUuid", fetched.isEmpty())
        assertTrue("Must not call wearOutfitFolderResult for rejected folderUuid", worn.isEmpty())
    }

    @Test
    fun `wear_outfit with query fetches My Outfits on demand and surfaces OutfitActionResult errors`() = runBlocking {
        val outfitId = UUID.fromString("00000000-0000-0000-0000-000000000701")
        val trashOutfitId = UUID.fromString("00000000-0000-0000-0000-000000000702")
        var currentInv = InventoryState(
            rootId = rootId,
            folders = baseFolders().toMutableMap().apply {
                put(trashOutfitId, folder(trashOutfitId, trashId, "Formal", typeDefault = 47))
            },
            loaded = emptySet(),
        )
        val fetched = mutableListOf<UUID>()

        val result = McpSessionBridgeImpl.executeWearOrDetachInventory(
            arguments = buildJsonObject {
                put("action", "wear_outfit")
                put("query", "Formal")
                put("replaceOutfit", false)
            },
            isConnected = { true },
            inventory = { currentInv },
            myOutfitsFolderId = { myOutfitsId },
            wornItemIds = { emptySet() },
            fetchFolder = { id ->
                fetched += id
                val updatedFolders = currentInv.folders.toMutableMap().apply {
                    put(outfitId, folder(outfitId, myOutfitsId, "Formal", typeDefault = 47))
                }
                currentInv = currentInv.copy(folders = updatedFolders, loaded = currentInv.loaded + id)
            },
            wearOutfitFolder = { id, replace ->
                assertEquals(outfitId, id)
                assertFalse(replace)
                OutfitActionResult.BlockedByRlva("Outfit change blocked by RLVa @remoutfit lock.")
            },
            attachItem = { OutfitActionResult.Success() },
            takeOffOrDetachItem = { OutfitActionResult.Success() },
            resolveAttachmentPointName = { null },
            detachItemById = { _, _ -> OutfitActionResult.Success() },
        )

        assertEquals(listOf(myOutfitsId), fetched)
        assertTrue(result.isError)
        assertEquals("Outfit change blocked by RLVa @remoutfit lock.", result.text)
    }

    @Test
    fun `wear_item and detach_item surface exact OutfitActionResult user messages`() = runBlocking {
        val jacketId = UUID.fromString("00000000-0000-0000-0000-000000000801")
        val inv = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = linkedMapOf(
                clothingId to listOf(item(jacketId, clothingId, "Leather Jacket")),
            ),
        )

        val wearRes = McpSessionBridgeImpl.executeWearOrDetachInventory(
            arguments = buildJsonObject {
                put("action", "wear_item")
                put("query", "Leather Jacket")
            },
            isConnected = { true },
            inventory = { inv },
            myOutfitsFolderId = { myOutfitsId },
            wornItemIds = { emptySet() },
            fetchFolder = {},
            wearOutfitFolder = { _, _ -> OutfitActionResult.Success() },
            attachItem = { OutfitActionResult.BlockedByRlva("Attachment locked by RLVa @addattach.") },
            takeOffOrDetachItem = { OutfitActionResult.Success() },
            resolveAttachmentPointName = { null },
            detachItemById = { _, _ -> OutfitActionResult.Success() },
        )
        assertTrue(wearRes.isError)
        assertEquals("Attachment locked by RLVa @addattach.", wearRes.text)

        val detachRes = McpSessionBridgeImpl.executeWearOrDetachInventory(
            arguments = buildJsonObject {
                put("action", "detach_item")
                put("query", "Leather Jacket")
            },
            isConnected = { true },
            inventory = { inv },
            myOutfitsFolderId = { myOutfitsId },
            wornItemIds = { setOf(jacketId) },
            fetchFolder = {},
            wearOutfitFolder = { _, _ -> OutfitActionResult.Success() },
            attachItem = { OutfitActionResult.Success() },
            takeOffOrDetachItem = { OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE) },
            resolveAttachmentPointName = { null },
            detachItemById = { _, _ -> OutfitActionResult.Success() },
        )
        assertTrue(detachRes.isError)
        assertEquals("Cannot remove required Shape without a replacement.", detachRes.text)
    }

    @Test
    fun `wear_outfit propagates CancellationException during on-demand fetch and outfit mutation`() = runBlocking {
        val outfitId = UUID.fromString("00000000-0000-0000-0000-000000000901")
        val invUnloaded = InventoryState(rootId = rootId, folders = baseFolders(), loaded = emptySet())

        var fetchCancelled = false
        try {
            val _ = McpSessionBridgeImpl.executeWearOrDetachInventory(
                arguments = buildJsonObject {
                    put("action", "wear_outfit")
                    put("query", "Evening")
                },
                isConnected = { true },
                inventory = { invUnloaded },
                myOutfitsFolderId = { myOutfitsId },
                wornItemIds = { emptySet() },
                fetchFolder = { throw CancellationException("cancelled fetch") },
                wearOutfitFolder = { _, _ -> OutfitActionResult.Success() },
                attachItem = { OutfitActionResult.Success() },
                takeOffOrDetachItem = { OutfitActionResult.Success() },
                resolveAttachmentPointName = { null },
                detachItemById = { _, _ -> OutfitActionResult.Success() },
            )
        } catch (_: CancellationException) {
            fetchCancelled = true
        }
        assertTrue("CancellationException during My Outfits fetch must propagate", fetchCancelled)

        val invLoaded = InventoryState(
            rootId = rootId,
            folders = baseFolders().toMutableMap().apply {
                put(outfitId, folder(outfitId, myOutfitsId, "Evening", typeDefault = 47))
            },
            loaded = setOf(myOutfitsId),
        )
        var wearCancelled = false
        try {
            val _ = McpSessionBridgeImpl.executeWearOrDetachInventory(
                arguments = buildJsonObject {
                    put("action", "wear_outfit")
                    put("folderUuid", outfitId.toString())
                },
                isConnected = { true },
                inventory = { invLoaded },
                myOutfitsFolderId = { myOutfitsId },
                wornItemIds = { emptySet() },
                fetchFolder = {},
                wearOutfitFolder = { _, _ -> throw CancellationException("cancelled wear") },
                attachItem = { OutfitActionResult.Success() },
                takeOffOrDetachItem = { OutfitActionResult.Success() },
                resolveAttachmentPointName = { null },
                detachItemById = { _, _ -> OutfitActionResult.Success() },
            )
        } catch (_: CancellationException) {
            wearCancelled = true
        }
        assertTrue("CancellationException during wearOutfitFolderResult must propagate", wearCancelled)
    }
}
