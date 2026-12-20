package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.world.HudOption
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class WornHudPanelLogicTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000004")
    private val trashSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000005")

    private val liveHudItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
        parentId = objectsId,
        name = "Live HUD",
        assetType = 6,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000001"),
    )
    private val trashedHudItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
        parentId = trashId,
        name = "Trashed HUD",
        assetType = 6,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000002"),
    )
    private val nestedTrashedHudItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000003"),
        parentId = trashSubfolderId,
        name = "Nested Trashed HUD",
        assetType = 6,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000003"),
    )
    private val linkToLiveHud = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000004"),
        parentId = outfitId,
        name = "Link to Live HUD",
        assetType = 24,
        invType = 6,
        description = "",
        assetId = liveHudItem.id,
    )
    private val linkToTrashedHud = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000005"),
        parentId = outfitId,
        name = "Link to Trashed HUD",
        assetType = 24,
        invType = 6,
        description = "",
        assetId = trashedHudItem.id,
    )
    private val trashedLinkToLiveHud = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000006"),
        parentId = trashId,
        name = "Trashed Link to Live HUD",
        assetType = 24,
        invType = 6,
        description = "",
        assetId = liveHudItem.id,
    )

    private val inventoryState = InventoryState(
        rootId = rootId,
        folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1),
            objectsId to InventoryFolder(objectsId, rootId, "Objects", typeDefault = 6, version = 1),
            outfitId to InventoryFolder(outfitId, rootId, "Current Outfit", typeDefault = 46, version = 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1),
            trashSubfolderId to InventoryFolder(trashSubfolderId, trashId, "Old HUDs", typeDefault = -1, version = 1),
        ),
        items = mapOf(
            objectsId to listOf(liveHudItem),
            outfitId to listOf(linkToLiveHud, linkToTrashedHud),
            trashId to listOf(trashedHudItem, trashedLinkToLiveHud),
            trashSubfolderId to listOf(nestedTrashedHudItem),
        ),
        loaded = setOf(rootId, objectsId, outfitId, trashId, trashSubfolderId),
    )

    private fun hudOption(attachItemId: UUID?): HudOption = HudOption(
        localId = 101L,
        pointId = 31,
        pointName = "HUD Center",
        label = "Test HUD",
        attachItemId = attachItemId,
    )

    @Test
    fun resolveHudReattachAvailabilityReturnsNotInInventoryWhenItemIdNullOrMissing() {
        assertEquals(
            HudReattachAvailability.NotInInventory,
            resolveHudReattachAvailability(hudOption(null), inventoryState),
        )
        assertEquals(
            HudReattachAvailability.NotInInventory,
            resolveHudReattachAvailability(
                hudOption(UUID.fromString("99999999-9999-4999-8999-999999999999")),
                inventoryState,
            ),
        )
    }

    @Test
    fun resolveHudReattachAvailabilityReturnsInTrashForDirectNestedAndLinkedTrashItems() {
        assertEquals(
            HudReattachAvailability.InTrash,
            resolveHudReattachAvailability(hudOption(trashedHudItem.id), inventoryState),
        )
        assertEquals(
            HudReattachAvailability.InTrash,
            resolveHudReattachAvailability(hudOption(nestedTrashedHudItem.id), inventoryState),
        )
        assertEquals(
            HudReattachAvailability.InTrash,
            resolveHudReattachAvailability(hudOption(linkToTrashedHud.id), inventoryState),
        )
        assertEquals(
            HudReattachAvailability.InTrash,
            resolveHudReattachAvailability(hudOption(trashedLinkToLiveHud.id), inventoryState),
        )
    }

    @Test
    fun resolveHudReattachAvailabilityReturnsAvailableForLiveItemAndLiveLink() {
        assertEquals(
            HudReattachAvailability.Available,
            resolveHudReattachAvailability(hudOption(liveHudItem.id), inventoryState),
        )
        assertEquals(
            HudReattachAvailability.Available,
            resolveHudReattachAvailability(hudOption(linkToLiveHud.id), inventoryState),
        )
    }
}
