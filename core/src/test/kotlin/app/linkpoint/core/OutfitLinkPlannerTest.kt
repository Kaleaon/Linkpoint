package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.ActiveGesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class OutfitLinkPlannerTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000004")

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = clothingId,
        name: String = "Item",
        assetType: Int = 5,
        invType: Int = 18,
        description: String = "",
        assetId: UUID? = null,
        flags: Int = 0,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = description,
        assetId = assetId,
        flags = flags,
    )

    private fun baseFolders() = mapOf(
        rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
        outfitFolderId to InventoryFolder(outfitFolderId, rootId, "My Look", 47, 1),
    )

    @Test
    fun planSkipsNullZeroCyclicAndConfirmedMissingCofLinksWhileKeepingValidLoadedAndUnloadedTargets() {
        val validShirtId = UUID.randomUUID()
        val unloadedAttachmentTargetId = UUID.randomUUID()
        val missingTargetId = UUID.randomUUID()
        val selfCycleId = UUID.randomUUID()
        val cycleAId = UUID.randomUUID()
        val cycleBId = UUID.randomUUID()
        val multiHopValidIntermediateId = UUID.randomUUID()
        val multiHopValidTargetId = UUID.randomUUID()

        val validShirt = testItem(
            id = validShirtId,
            parentId = clothingId,
            name = "Linen Shirt",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
        )
        val multiHopTarget = testItem(
            id = multiHopValidTargetId,
            parentId = clothingId,
            name = "Silk Pants",
            assetType = 5,
            invType = 18,
            flags = WearableType.PANTS.code,
        )
        val multiHopIntermediate = testItem(
            id = multiHopValidIntermediateId,
            parentId = clothingId,
            name = "Pants Link",
            assetType = 24,
            invType = 18,
            assetId = multiHopValidTargetId,
        )
        val cycleB = testItem(
            id = cycleBId,
            parentId = clothingId,
            name = "Cycle B",
            assetType = 24,
            invType = 18,
            assetId = cycleAId,
        )

        val cofItems = listOf(
            // AT_LINK_FOLDER base outfit marker is ignored and NOT counted as broken.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "My Look", assetType = 25, invType = 8, assetId = outfitFolderId),
            // Valid loaded link.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Linen Shirt", assetType = 24, invType = 18, assetId = validShirtId),
            // Valid unloaded target (not in inventory, not confirmed missing) stays linkable without network fetch.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "HUD Attachment", assetType = 24, invType = 6, assetId = unloadedAttachmentTargetId),
            // Valid multi-hop link chain -> resolves to final target UUID.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Pants Cof Link", assetType = 24, invType = 18, assetId = multiHopValidIntermediateId),
            // Broken: null assetId.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Null Link", assetType = 24, invType = 18, assetId = null),
            // Broken: NULL_UUID assetId.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Zero Link", assetType = 24, invType = 18, assetId = Messages.NULL_UUID),
            // Broken: self-cycle.
            testItem(id = selfCycleId, parentId = cofId, name = "Self Cycle", assetType = 24, invType = 18, assetId = selfCycleId),
            // Broken: multi-hop cycle A -> B -> A.
            testItem(id = cycleAId, parentId = cofId, name = "Cycle A", assetType = 24, invType = 18, assetId = cycleBId),
            // Broken: confirmed missing target.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Missing Target", assetType = 24, invType = 18, assetId = missingTargetId),
        )

        val inventory = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(validShirt, multiHopTarget, multiHopIntermediate, cycleB),
                cofId to cofItems,
            ),
        )

        val plan = OutfitLinkPlanner.plan(
            inventory = inventory,
            cofId = cofId,
            wornWearables = emptyMap(),
            confirmedMissingItemIds = setOf(missingTargetId),
            resolveWearableSlot = { item, state ->
                val resolved = state.resolveItem(item)
                WearableType.fromCode(resolved.flags and 0xFF)
            },
        )

        assertEquals(
            listOf(validShirtId, unloadedAttachmentTargetId, multiHopValidTargetId),
            plan.desiredLinksByTarget.keys.toList(),
        )
        assertEquals(3, plan.linkRequests.size)
        assertEquals(5, plan.skippedBrokenLinkCount)
    }

    @Test
    fun planFiltersWornWearablesFallbackDeduplicatesAndPreservesLayerOrderDescriptions() {
        val shirtBottomId = UUID.randomUUID()
        val shirtTopId = UUID.randomUUID()
        val confirmedMissingWornId = UUID.randomUUID()

        val shirtBottom = testItem(
            id = shirtBottomId,
            parentId = clothingId,
            name = "Base Tee",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
        )
        val shirtTop = testItem(
            id = shirtTopId,
            parentId = clothingId,
            name = "Overshirt",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
        )
        val cofItems = listOf(
            // Bottom shirt is in COF; top shirt is only in _wornWearables fallback.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Base Tee", assetType = 24, invType = 18, assetId = shirtBottomId),
            // Duplicate COF link to bottom shirt should be deduplicated, not counted as broken.
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Base Tee Dup", assetType = 24, invType = 18, assetId = shirtBottomId),
        )
        val inventory = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(shirtBottom, shirtTop),
                cofId to cofItems,
            ),
        )
        val wornWearables = mapOf(
            WearableType.SHIRT to listOf(
                WornWearable(wearableType = WearableType.SHIRT, itemId = shirtBottomId, assetId = UUID.randomUUID(), name = "Base Tee"),
                WornWearable(wearableType = WearableType.SHIRT, itemId = shirtTopId, assetId = UUID.randomUUID(), name = "Overshirt"),
            ),
            WearableType.PANTS to listOf(
                WornWearable(wearableType = WearableType.PANTS, itemId = Messages.NULL_UUID, assetId = UUID.randomUUID(), name = "Zero Pants"),
                WornWearable(wearableType = WearableType.PANTS, itemId = confirmedMissingWornId, assetId = UUID.randomUUID(), name = "Missing Pants"),
            ),
        )

        val plan = OutfitLinkPlanner.plan(
            inventory = inventory,
            cofId = cofId,
            wornWearables = wornWearables,
            confirmedMissingItemIds = setOf(confirmedMissingWornId),
            resolveWearableSlot = { item, state ->
                val resolved = state.resolveItem(item)
                WearableType.fromCode(resolved.flags and 0xFF)
            },
        )

        assertEquals(listOf(shirtBottomId, shirtTopId), plan.desiredLinksByTarget.keys.toList())
        assertEquals(0, plan.skippedBrokenLinkCount)
        assertEquals("@400", plan.desiredLinksByTarget[shirtBottomId]?.description)
        assertEquals("@401", plan.desiredLinksByTarget[shirtTopId]?.description)
        assertEquals("@400", plan.desiredWearableDescriptions[shirtBottomId])
        assertEquals("@401", plan.desiredWearableDescriptions[shirtTopId])
    }

    @Test
    fun planReturnsEmptyLinksAndSkippedCountWhenEveryCofLinkIsBroken() {
        val missingId = UUID.randomUUID()
        val selfCycleId = UUID.randomUUID()
        val cofItems = listOf(
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Null Link", assetType = 24, invType = 18, assetId = null),
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Zero Link", assetType = 24, invType = 18, assetId = Messages.NULL_UUID),
            testItem(id = selfCycleId, parentId = cofId, name = "Self Cycle", assetType = 24, invType = 18, assetId = selfCycleId),
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Missing Link", assetType = 24, invType = 18, assetId = missingId),
        )
        val inventory = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(cofId to cofItems),
        )

        val plan = OutfitLinkPlanner.plan(
            inventory = inventory,
            cofId = cofId,
            wornWearables = emptyMap(),
            confirmedMissingItemIds = setOf(missingId),
            resolveWearableSlot = { _, _ -> null },
        )

        assertTrue(plan.desiredLinksByTarget.isEmpty())
        assertTrue(plan.linkRequests.isEmpty())
        assertTrue(plan.desiredWearableDescriptions.isEmpty())
        assertEquals(4, plan.skippedBrokenLinkCount)
    }

    @Test
    fun planReconcilesActiveGesturesAndExcludesInactiveLibraryAndConfirmedMissingGestures() {
        val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")
        val libraryGesturesId = UUID.fromString("00000000-0000-4000-8000-000000000098")
        val gesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000005")

        val activeCofGestureId = UUID.randomUUID()
        val inactiveCofGestureId = UUID.randomUUID()
        val unlinkedActiveGestureId = UUID.randomUUID()
        val libraryGestureId = UUID.randomUUID()
        val confirmedMissingGestureId = UUID.randomUUID()

        val activeCofGesture = testItem(
            id = activeCofGestureId,
            parentId = gesturesFolderId,
            name = "Wave",
            assetType = 21,
            invType = 0,
            description = "Friendly wave",
            assetId = UUID.randomUUID(),
        )
        val inactiveCofGesture = testItem(
            id = inactiveCofGestureId,
            parentId = gesturesFolderId,
            name = "Stale Dance",
            assetType = 21,
            invType = 20,
            assetId = UUID.randomUUID(),
        )
        val unlinkedActiveGesture = testItem(
            id = unlinkedActiveGestureId,
            parentId = gesturesFolderId,
            name = "Cheer",
            assetType = 21,
            invType = 20,
            description = "Victory cheer",
            assetId = UUID.randomUUID(),
        )
        val libraryGesture = testItem(
            id = libraryGestureId,
            parentId = libraryGesturesId,
            name = "Library Bow",
            assetType = 21,
            invType = 20,
            assetId = UUID.randomUUID(),
        )

        val cofItems = listOf(
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Wave", assetType = 24, invType = 0, assetId = activeCofGestureId),
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Stale Dance", assetType = 24, invType = 20, assetId = inactiveCofGestureId),
            testItem(id = UUID.randomUUID(), parentId = cofId, name = "Library Bow", assetType = 24, invType = 20, assetId = libraryGestureId),
        )

        val inventory = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = baseFolders() + mapOf(
                gesturesFolderId to InventoryFolder(gesturesFolderId, rootId, "Gestures", 21, 1),
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
                libraryGesturesId to InventoryFolder(libraryGesturesId, libraryRootId, "Library Gestures", 21, 1),
            ),
            items = mapOf(
                gesturesFolderId to listOf(activeCofGesture, inactiveCofGesture, unlinkedActiveGesture),
                libraryGesturesId to listOf(libraryGesture),
                cofId to cofItems,
            ),
        )

        val activeGestures = listOf(
            ActiveGesture(itemId = activeCofGestureId, assetId = activeCofGesture.assetId!!, name = "Wave"),
            ActiveGesture(itemId = unlinkedActiveGestureId, assetId = unlinkedActiveGesture.assetId!!, name = "Cheer"),
            ActiveGesture(itemId = libraryGestureId, assetId = libraryGesture.assetId!!, name = "Library Bow"),
            ActiveGesture(itemId = confirmedMissingGestureId, assetId = UUID.randomUUID(), name = "Missing Gesture"),
        )

        val plan = OutfitLinkPlanner.plan(
            inventory = inventory,
            cofId = cofId,
            wornWearables = emptyMap(),
            confirmedMissingItemIds = setOf(confirmedMissingGestureId),
            activeGestures = activeGestures,
            resolveWearableSlot = { _, _ -> null },
        )

        assertEquals(listOf(activeCofGestureId, unlinkedActiveGestureId), plan.desiredLinksByTarget.keys.toList())
        assertEquals(20, plan.desiredLinksByTarget[activeCofGestureId]?.invType)
        assertEquals(20, plan.desiredLinksByTarget[unlinkedActiveGestureId]?.invType)
        assertEquals("Victory cheer", plan.desiredLinksByTarget[unlinkedActiveGestureId]?.description)
        assertEquals(0, plan.skippedBrokenLinkCount)
    }
}
