package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun mergeWornAttachmentsIncludesNonCofWornIdsDeduplicatesCofLinksAndExcludesWearables() {
        val objectsFolderId = UUID.randomUUID()
        val cofTargetId = UUID.randomUUID()
        val cofLinkId = UUID.randomUUID()
        val liveOnlyItemId = UUID.randomUUID()
        val liveOnlyLinkId = UUID.randomUUID()
        val wornShirtId = UUID.randomUUID()
        val cofSceneFullId = UUID.randomUUID()
        val liveSceneFullId = UUID.randomUUID()

        val cofTargetItem =
            testItem(
                id = cofTargetId,
                parentId = objectsFolderId,
                name = "Mesh Hair",
                assetType = InventoryActionLogic.ASSET_OBJECT,
                invType = 6,
            )
        val cofLink =
            testItem(
                id = cofLinkId,
                parentId = cofId,
                name = "Mesh Hair",
                assetType = InventoryActionLogic.ASSET_LINK,
                invType = 6,
                assetId = cofTargetId,
            )
        val liveOnlyItem =
            testItem(
                id = liveOnlyItemId,
                parentId = objectsFolderId,
                name = "Temp Sword",
                assetType = InventoryActionLogic.ASSET_OBJECT,
                invType = 6,
            )
        val liveOnlyLink =
            testItem(
                id = liveOnlyLinkId,
                parentId = objectsFolderId,
                name = "Temp Sword Link",
                assetType = InventoryActionLogic.ASSET_LINK,
                invType = 6,
                assetId = liveOnlyItemId,
            )
        val shirtItem =
            testItem(
                id = wornShirtId,
                parentId = objectsFolderId,
                name = "Cotton Shirt",
                assetType = InventoryActionLogic.ASSET_CLOTHING,
                invType = 18,
                flags = WearableType.SHIRT.code,
            )

        val inv =
            InventoryState(
                rootId = rootId,
                folders =
                mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                    objectsFolderId to InventoryFolder(objectsFolderId, rootId, "Objects", 6, 1),
                ),
                items =
                mapOf(
                    cofId to listOf(cofLink),
                    objectsFolderId to listOf(cofTargetItem, liveOnlyItem, liveOnlyLink, shirtItem),
                ),
                loaded = setOf(cofId, objectsFolderId),
            )

        val cofSceneObj =
            SimObject(
                localId = 301L,
                fullId = cofSceneFullId,
                parentId = 10L,
                attachmentPoint = 2, // Skull
                attachItemId = cofTargetId,
            )
        val liveSceneObj =
            SimObject(
                localId = 302L,
                fullId = liveSceneFullId,
                parentId = 10L,
                attachmentPoint = 6, // Right Hand
                attachItemId = liveOnlyItemId,
            )

        val merged =
            mergeWornAttachments(
                cofItems = inv.items[cofId].orEmpty(),
                inv = inv,
                wornWearableItemIds = setOf(wornShirtId),
                wornAttachmentIds = linkedSetOf(cofTargetId, cofLinkId, liveOnlyLinkId, liveOnlyItemId, wornShirtId),
                sceneObjects = listOf(cofSceneObj, liveSceneObj),
                objectProperties = emptyMap(),
                selfLocalId = 10L,
            )

        assertEquals(2, merged.size)
        val hairEntry = merged[0]
        assertEquals("worn_$cofLinkId", hairEntry.key)
        assertEquals(cofLinkId.toString(), hairEntry.testTagId)
        assertEquals("Mesh Hair", hairEntry.name)
        assertEquals(cofTargetId, hairEntry.detachItemId)
        assertEquals(301L, hairEntry.localId)

        val swordEntry = merged[1]
        assertEquals("worn_$liveOnlyItemId", swordEntry.key)
        assertEquals(liveOnlyItemId.toString(), swordEntry.testTagId)
        assertEquals("Temp Sword", swordEntry.name)
        assertEquals(liveOnlyItemId, swordEntry.detachItemId)
        assertEquals(302L, swordEntry.localId)
    }

    @Test
    fun mergeWornAttachmentsFallsBackToSceneMetadataForMissingInventoryAndSceneOnlyObjects() {
        val missingInvAttachId = UUID.randomUUID()
        val missingInvFullId = UUID.randomUUID()
        val sceneOnlyFullId = UUID.randomUUID()
        val unnamedSceneFullId = UUID.randomUUID()
        val otherAvatarObjFullId = UUID.randomUUID()

        val sceneObjects =
            listOf(
                SimObject(
                    localId = 401L,
                    fullId = missingInvFullId,
                    parentId = 10L,
                    attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                    attachItemId = missingInvAttachId,
                ),
                SimObject(
                    localId = 402L,
                    fullId = sceneOnlyFullId,
                    parentId = 10L,
                    attachmentPoint = 1, // Chest
                    attachItemId = null,
                ),
                SimObject(
                    localId = 403L,
                    fullId = unnamedSceneFullId,
                    parentId = 10L,
                    attachmentPoint = 5, // Left Hand
                    attachItemId = null,
                ),
                // Child prim and other avatar's attachment must be ignored.
                SimObject(
                    localId = 404L,
                    fullId = UUID.randomUUID(),
                    parentId = 402L,
                    attachmentPoint = 0,
                    attachItemId = null,
                ),
                SimObject(
                    localId = 405L,
                    fullId = otherAvatarObjFullId,
                    parentId = 99L,
                    attachmentPoint = 1,
                    attachItemId = null,
                ),
            )
        val props =
            mapOf(
                missingInvFullId to ObjectPropertiesInfo(objectId = missingInvFullId, name = "Unloaded AO HUD"),
                sceneOnlyFullId to ObjectPropertiesInfo(objectId = sceneOnlyFullId, name = "Temp Experience Badge"),
            )

        val merged =
            mergeWornAttachments(
                cofItems = emptyList(),
                inv = InventoryState(),
                wornWearableItemIds = emptySet(),
                wornAttachmentIds = setOf(missingInvAttachId),
                sceneObjects = sceneObjects,
                objectProperties = props,
                selfLocalId = 10L,
                attachmentFallbackLabel = "Attachment",
            )

        assertEquals(3, merged.size)

        val missingInvEntry = merged[0]
        assertEquals("Unloaded AO HUD", missingInvEntry.name)
        assertEquals(missingInvAttachId, missingInvEntry.detachItemId)
        assertEquals(401L, missingInvEntry.localId)
        assertEquals(AttachmentPoint.HUD_TOP_RIGHT, missingInvEntry.attachmentPoint)

        val sceneOnlyEntry = merged[1]
        assertEquals("worn_scene_402", sceneOnlyEntry.key)
        assertEquals("scene_402", sceneOnlyEntry.testTagId)
        assertEquals("Temp Experience Badge", sceneOnlyEntry.name)
        assertNull(sceneOnlyEntry.detachItemId)
        assertEquals(402L, sceneOnlyEntry.localId)

        val unnamedEntry = merged[2]
        assertEquals("Left Hand Attachment", unnamedEntry.name)
        assertNull(unnamedEntry.detachItemId)
        assertEquals(403L, unnamedEntry.localId)

        val scene = SceneStore()
        val label = resolveMergedWornAttachmentLabel(sceneOnlyEntry, scene, "Attachment")
        assertEquals("Chest", label)
        val filteredBySlot =
            filterMergedWornAttachments(merged, "chest") { entry ->
                resolveMergedWornAttachmentLabel(entry, scene, "Attachment")
            }
        assertEquals(listOf(sceneOnlyEntry), filteredBySlot)
    }

    @Test
    fun filterCofWornAttachmentsExcludesGesturesAndUnresolvedLinksWhileKeepingAttachables() {
        val loadedGestureId = UUID.randomUUID()
        val unloadedGestureId = UUID.randomUUID()
        val unresolvedLinkId = UUID.randomUUID()
        val loadedObjId = UUID.randomUUID()
        val loadedMeshId = UUID.randomUUID()
        val unloadedObjId = UUID.randomUUID()
        val unloadedAttachId = UUID.randomUUID()
        val unloadedMeshId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()

        val loadedGesture = testItem(id = loadedGestureId, parentId = rootId, name = "Wave", assetType = 21, invType = 20)
        val loadedObj = testItem(id = loadedObjId, parentId = rootId, name = "Watch", assetType = 6, invType = 6)
        val loadedMesh = testItem(id = loadedMeshId, parentId = rootId, name = "Mesh Boots", assetType = 49, invType = 22)

        val cofEntries = listOf(
            testItem(parentId = cofId, name = "Base Outfit", assetType = 25, invType = 8, assetId = formalId),
            testItem(parentId = cofId, name = "Shape", assetType = 24, invType = 18, assetId = shapeId, flags = WearableType.SHAPE.code),
            testItem(parentId = cofId, name = "Wave", assetType = 24, invType = 20, assetId = loadedGestureId),
            testItem(parentId = cofId, name = "Unloaded Dance", assetType = 24, invType = 20, assetId = unloadedGestureId),
            testItem(parentId = cofId, name = "Mystery Link", assetType = 24, invType = -1, assetId = unresolvedLinkId),
            testItem(parentId = cofId, name = "Watch", assetType = 24, invType = 6, assetId = loadedObjId),
            testItem(parentId = cofId, name = "Mesh Boots", assetType = 24, invType = 22, assetId = loadedMeshId),
            testItem(parentId = cofId, name = "Unloaded Ring", assetType = 24, invType = 6, assetId = unloadedObjId),
            testItem(parentId = cofId, name = "Unloaded Collar", assetType = 24, invType = 17, assetId = unloadedAttachId),
            testItem(parentId = cofId, name = "Unloaded Hair", assetType = 24, invType = 22, assetId = unloadedMeshId),
        )
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = mapOf(
                rootId to listOf(loadedGesture, loadedObj, loadedMesh),
                cofId to cofEntries,
            ),
            loaded = setOf(rootId, cofId),
        )

        val filtered = InventoryActionLogic.filterCofWornAttachments(
            state = state,
            cofItems = cofEntries,
            wornWearableItemIds = setOf(shapeId),
        )
        assertEquals(
            setOf(loadedObjId, loadedMeshId, unloadedObjId, unloadedAttachId, unloadedMeshId),
            filtered.map { state.linkTargetId(it) }.toSet(),
        )

        // When COF contains only base wearables and gestures, wornAttachments is empty.
        val gestureOnlyCof = cofEntries.filter { state.linkTargetId(it) in setOf(formalId, shapeId, loadedGestureId, unloadedGestureId, unresolvedLinkId) }
        assertTrue(
            InventoryActionLogic.filterCofWornAttachments(
                state = state,
                cofItems = gestureOnlyCof,
                wornWearableItemIds = setOf(shapeId),
            ).isEmpty(),
        )
    }

    @Test
    fun mergeWornAttachmentsMarksTemporaryOnRezAttachmentsWithNonNullAttachItemId() {
        val tempPropAttachId = UUID.randomUUID()
        val tempPropFullId = UUID.randomUUID()
        val tempHudAttachId = UUID.randomUUID()
        val tempHudFullId = UUID.randomUUID()
        val persistentAttachId = UUID.randomUUID()
        val persistentFullId = UUID.randomUUID()

        val objectsFolderId = UUID.randomUUID()
        val tempPropItem =
            testItem(
                id = tempPropAttachId,
                parentId = objectsFolderId,
                name = "Temp Coffee Cup",
                assetType = InventoryActionLogic.ASSET_OBJECT,
                invType = 6,
            )
        val persistentItem =
            testItem(
                id = persistentAttachId,
                parentId = objectsFolderId,
                name = "Persistent Watch",
                assetType = InventoryActionLogic.ASSET_OBJECT,
                invType = 6,
            )
        val inv =
            InventoryState(
                rootId = rootId,
                folders =
                mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                    objectsFolderId to InventoryFolder(objectsFolderId, rootId, "Objects", 6, 1),
                ),
                items =
                mapOf(
                    cofId to emptyList(),
                    objectsFolderId to listOf(tempPropItem, persistentItem),
                ),
                loaded = setOf(cofId, objectsFolderId),
            )

        val sceneObjects =
            listOf(
                SimObject(
                    localId = 501L,
                    fullId = tempPropFullId,
                    parentId = 10L,
                    attachmentPoint = 6, // Right Hand
                    attachItemId = tempPropAttachId,
                    updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                ),
                SimObject(
                    localId = 502L,
                    fullId = tempHudFullId,
                    parentId = 10L,
                    attachmentPoint = AttachmentPoint.HUD_CENTER,
                    attachItemId = tempHudAttachId,
                    updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                ),
                SimObject(
                    localId = 503L,
                    fullId = persistentFullId,
                    parentId = 10L,
                    attachmentPoint = 5, // Left Hand
                    attachItemId = persistentAttachId,
                    updateFlags = 0L,
                ),
            )
        val props =
            mapOf(
                tempHudFullId to ObjectPropertiesInfo(objectId = tempHudFullId, name = "Experience Temp HUD"),
            )

        val merged =
            mergeWornAttachments(
                cofItems = emptyList(),
                inv = inv,
                wornWearableItemIds = emptySet(),
                wornAttachmentIds = setOf(persistentAttachId),
                sceneObjects = sceneObjects,
                objectProperties = props,
                selfLocalId = 10L,
            )

        assertEquals(3, merged.size)

        val persistentEntry = merged.first { it.detachItemId == persistentAttachId }
        assertFalse(persistentEntry.isTemporary)
        assertEquals(503L, persistentEntry.localId)

        val tempPropEntry = merged.first { it.detachItemId == tempPropAttachId }
        assertTrue(tempPropEntry.isTemporary)
        assertEquals(501L, tempPropEntry.localId)
        assertEquals("Temp Coffee Cup", tempPropEntry.name)

        val tempHudEntry = merged.first { it.detachItemId == tempHudAttachId }
        assertTrue(tempHudEntry.isTemporary)
        assertEquals(502L, tempHudEntry.localId)
        assertEquals("Experience Temp HUD", tempHudEntry.name)
    }
}
