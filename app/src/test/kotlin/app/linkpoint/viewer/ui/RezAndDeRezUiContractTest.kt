package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class RezAndDeRezUiContractTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun effectiveAssetTypeUnwrapsObjectLinksForInventoryRezEligibility() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000077")

        val realObject = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000010"),
            parentId = objectsId,
            name = "Group Chair",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000010"),
        )
        val loadedObjectLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000011"),
            parentId = outfitId,
            name = "Group Chair Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = realObject.id,
        )
        val unloadedObjectLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000012"),
            parentId = outfitId,
            name = "Unloaded Object Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = UUID.fromString("30000000-0000-4000-8000-000000000099"),
        )

        val state = InventoryState(
            rootId = rootId,
            folders = listOf(
                InventoryFolder(rootId, null, "My Inventory", 8, 1),
                InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                InventoryFolder(outfitId, rootId, "Outfit", -1, 1),
            ).associateBy { it.id },
            items = mapOf(
                objectsId to listOf(realObject),
                outfitId to listOf(loadedObjectLink, unloadedObjectLink),
            ),
            loaded = setOf(rootId, objectsId, outfitId),
        )

        assertEquals(InventoryActionLogic.ASSET_OBJECT, state.effectiveAssetType(realObject))
        assertEquals(InventoryActionLogic.ASSET_OBJECT, state.effectiveAssetType(loadedObjectLink))
        assertEquals(InventoryActionLogic.ASSET_OBJECT, state.effectiveAssetType(unloadedObjectLink))
    }

    @Test
    fun inventoryActionBottomSheetExposesRezInWorldForObjectsAndLinks() {
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue(
            "InventoryActionBottomSheet must unwrap AT_LINK via inv.effectiveAssetType(item)",
            infoSrc.contains("when (inv.effectiveAssetType(item))"),
        )
        assertTrue(
            "InventoryActionBottomSheet must expose inventory_sheet_rez_item test tag",
            infoSrc.contains("testTag(\"inventory_sheet_rez_item\")"),
        )
        assertTrue(
            "InventoryScreen must wire onRezItem to host.session.rezInventoryItemResult(item)",
            infoSrc.contains("onRezItem = { item ->") &&
                infoSrc.contains("host.session.rezInventoryItemResult(item)"),
        )
        assertEquals(
            "InventoryActionBottomSheet must render exactly one inventory_sheet_rez_item action",
            1,
            Regex("""testTag\("inventory_sheet_rez_item"\)""").findAll(infoSrc).count(),
        )
    }

    @Test
    fun worldActionSheetExposesTakeCopyReturnAndConfirmedDeleteDrawer() {
        val worldSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")

        // World derez, delete, and attach actions must pass the resolved linkset root ID
        assertTrue(
            "WorldActionSheet must expose world_action_attach chip calling attachWorldObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_action_attach\")") && worldSrc.contains("session.attachWorldObject(worldActionRoot.localId"),
        )
        assertTrue(
            "WorldActionSheet must expose world_action_take chip calling takeObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_action_take\")") && worldSrc.contains("session.takeObject(worldActionRoot.localId)"),
        )
        assertTrue(
            "WorldActionSheet must expose world_action_take_copy chip calling takeCopyObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_action_take_copy\")") && worldSrc.contains("session.takeCopyObject(worldActionRoot.localId)"),
        )
        assertTrue(
            "WorldActionSheet must expose world_action_return chip calling returnObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_action_return\")") && worldSrc.contains("session.returnObject(worldActionRoot.localId)"),
        )

        // Delete chip must toggle inline confirmation drawer instead of calling deleteObject immediately
        val deleteChipStart = worldSrc.indexOf("label = stringResource(R.string.world_places_action_delete)")
        assertTrue("Delete chip must exist in WorldActionSheet", deleteChipStart >= 0)
        val deleteChipEnd = worldSrc.indexOf("testTag(\"world_action_delete\")", deleteChipStart)
        assertTrue("world_action_delete tag must exist", deleteChipEnd > deleteChipStart)
        val deleteChipSnippet = worldSrc.substring(deleteChipStart, deleteChipEnd)
        assertTrue(
            "Delete chip must toggle showDeleteConfirm",
            deleteChipSnippet.contains("showDeleteConfirm = !showDeleteConfirm"),
        )
        assertFalse(
            "Delete chip must never call session.deleteObject on first tap",
            deleteChipSnippet.contains("session.deleteObject"),
        )
        assertFalse(
            "Delete chip must never dismiss WorldActionSheet on first tap",
            deleteChipSnippet.contains("onDismiss()"),
        )

        // Confirmation drawer actions
        assertTrue(
            "WorldActionSheet must render inline delete confirmation drawer",
            worldSrc.contains("testTag(\"world_delete_confirm_drawer\")"),
        )
        assertTrue(
            "Delete confirmation drawer must offer Move to Trash calling session.trashObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_delete_move_to_trash\")") && worldSrc.contains("session.trashObject(worldActionRoot.localId)"),
        )
        assertTrue(
            "Delete confirmation drawer must offer Delete Permanently calling session.deleteObject with resolved linkset root",
            worldSrc.contains("testTag(\"world_delete_permanently\")") && worldSrc.contains("session.deleteObject(worldActionRoot.localId)"),
        )
        assertTrue(
            "Delete confirmation drawer must offer Cancel",
            worldSrc.contains("testTag(\"world_delete_cancel\")"),
        )
    }
}
