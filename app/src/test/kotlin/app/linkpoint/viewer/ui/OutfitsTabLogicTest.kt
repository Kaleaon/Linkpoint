package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class OutfitsTabLogicTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000101")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000102")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000103")
    private val formalId = UUID.fromString("00000000-0000-4000-8000-000000000104")
    private val casualId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val unloadedId = UUID.fromString("00000000-0000-4000-8000-000000000106")

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID,
        name: String,
        assetType: Int,
        invType: Int,
        assetId: UUID? = null,
        flags: Int = 0,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = "",
        assetId = assetId,
        flags = flags,
    )

    private fun makeState(): InventoryState {
        val formalFolder = InventoryFolder(formalId, myOutfitsId, "Formal Gala", 47, 1)
        val casualFolder = InventoryFolder(casualId, myOutfitsId, "Beach Casual", 47, 1)
        val unloadedFolder = InventoryFolder(unloadedId, myOutfitsId, "Cyberpunk Armor", 47, 1)

        val tuxItem = testItem(
            parentId = formalId,
            name = "Velvet Tuxedo Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            flags = WearableType.JACKET.code,
        )
        val sandalItem = testItem(
            parentId = casualId,
            name = "Leather Sandals",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
        )
        val cofFolderLink = testItem(
            parentId = cofId,
            name = "Formal Gala",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            assetId = formalId,
        )

        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                formalId to formalFolder,
                casualId to casualFolder,
                unloadedId to unloadedFolder,
            ),
            items = mapOf(
                cofId to listOf(cofFolderLink),
                formalId to listOf(tuxItem),
                casualId to listOf(sandalItem),
            ),
            loaded = setOf(cofId, formalId, casualId),
        )
    }

    @Test
    fun filterSavedOutfitsMatchesFolderNameAndLoadedChildrenAndRestoresOnClear() {
        val state = makeState()
        val folders = state.children(myOutfitsId)
        assertEquals(3, folders.size)

        // Match by folder name (case-insensitive).
        assertEquals(
            listOf(unloadedId),
            InventoryActionLogic.filterSavedOutfits(folders, state, "cyber").map { it.id },
        )

        // Match by loaded child item name.
        assertEquals(
            listOf(formalId),
            InventoryActionLogic.filterSavedOutfits(folders, state, "tuxedo").map { it.id },
        )
        assertEquals(
            listOf(casualId),
            InventoryActionLogic.filterSavedOutfits(folders, state, "sandals").map { it.id },
        )

        // Clearing query restores full list.
        assertEquals(
            folders.map { it.id },
            InventoryActionLogic.filterSavedOutfits(folders, state, "   ").map { it.id },
        )
    }

    @Test
    fun filterWornWearablesMatchesItemNameAndSlotLabel() {
        val wearables = listOf(
            WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Athletic Shape"),
            WornWearable(WearableType.SHIRT, UUID.randomUUID(), UUID.randomUUID(), "Denim Top"),
            WornWearable(WearableType.TATTOO, UUID.randomUUID(), UUID.randomUUID(), "Dragon Sleeve"),
        )

        assertEquals(
            listOf("Denim Top"),
            InventoryActionLogic.filterWornWearables(wearables, "denim").map { it.name },
        )
        assertEquals(
            listOf("Dragon Sleeve"),
            InventoryActionLogic.filterWornWearables(wearables, "tattoo").map { it.name },
        )
        assertEquals(3, InventoryActionLogic.filterWornWearables(wearables, "").size)
    }

    @Test
    fun filterWornAttachmentsMatchesItemNameAndResolvedSlotLabel() {
        val watch = testItem(parentId = cofId, name = "Chronograph Watch", assetType = InventoryActionLogic.ASSET_OBJECT, invType = 6)
        val halo = testItem(parentId = cofId, name = "Golden Halo", assetType = InventoryActionLogic.ASSET_OBJECT, invType = 6)
        val slotLabels = mapOf(watch.id to "Left Forearm", halo.id to "Skull")

        assertEquals(
            listOf(watch),
            InventoryActionLogic.filterWornAttachments(listOf(watch, halo), "forearm") { slotLabels.getValue(it.id) },
        )
        assertEquals(
            listOf(halo),
            InventoryActionLogic.filterWornAttachments(listOf(watch, halo), "golden") { slotLabels.getValue(it.id) },
        )
        assertEquals(
            listOf(watch, halo),
            InventoryActionLogic.filterWornAttachments(listOf(watch, halo), "") { slotLabels.getValue(it.id) },
        )
    }

    @Test
    fun resolveActiveBaseOutfitFolderIdResolvesValidLinkAndReturnsNullWhenMissing() {
        val state = makeState()
        assertEquals(formalId, InventoryActionLogic.resolveActiveBaseOutfitFolderId(state, cofId))
        assertNull(InventoryActionLogic.resolveActiveBaseOutfitFolderId(state, null))

        val missingLinkState = state.copy(
            items = state.items + (
                cofId to listOf(
                    testItem(
                        parentId = cofId,
                        name = "Deleted Outfit",
                        assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
                        invType = 8,
                        assetId = UUID.randomUUID(),
                    ),
                )
                ),
        )
        assertNull(InventoryActionLogic.resolveActiveBaseOutfitFolderId(missingLinkState, cofId))
    }

    @Test
    fun resolveOutfitContentLabelPrefersWearableSlotLabel() {
        val state = makeState()
        val jacket = state.items[formalId]!!.single()
        val sandals = state.items[casualId]!!.single()

        assertEquals("Jacket", InventoryActionLogic.resolveOutfitContentLabel(state, jacket))
        assertEquals("Object", InventoryActionLogic.resolveOutfitContentLabel(state, sandals))
    }

    @Test
    fun computeOutfitLinkDiffDelegationWorks() {
        val keep = UUID.randomUUID()
        val stale = UUID.randomUUID()
        val add = UUID.randomUUID()
        val existing = listOf(
            testItem(parentId = formalId, name = "Keep", assetType = InventoryActionLogic.ASSET_LINK, invType = 18, assetId = keep),
            testItem(parentId = formalId, name = "Stale", assetType = InventoryActionLogic.ASSET_LINK, invType = 18, assetId = stale),
        )
        val diff = InventoryActionLogic.computeOutfitLinkDiff(existing, listOf(keep, add))
        assertEquals(listOf(existing[1].id), diff.staleLinkIds)
        assertEquals(listOf(add), diff.missingTargetIds)
    }

    @Test
    fun outfitsScreenWiresSearchActiveSaveExpandableContentsAndConfirmedQuickStrip() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt"),
        )
        val src = candidates.first { it.exists() }.readText()
        assertTrue(src.contains("outfits_search_field"))
        assertTrue(src.contains("outfits_save_in_place_button"))
        assertTrue(src.contains("outfits_save_as_button"))
        assertTrue(src.contains("outfit_active_badge_"))
        assertTrue(src.contains("outfit_expand_"))
        assertTrue(src.contains("outfits_remove_all_clothes_button"))
        assertTrue(src.contains("outfits_detach_all_button"))
        assertTrue(src.contains("quick_strip_confirm_button"))
        assertTrue(src.contains("updateCurrentOutfitInPlace"))
        assertTrue(src.contains("removeAllClothesResult"))
        assertTrue(src.contains("detachAllAttachmentsResult"))
    }
}
