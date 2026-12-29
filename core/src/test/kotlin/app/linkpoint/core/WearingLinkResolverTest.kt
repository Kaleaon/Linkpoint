package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class WearingLinkResolverTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val trashSubId = UUID.fromString("00000000-0000-4000-8000-000000000015")

    private fun baseState(items: Map<UUID, List<InventoryItem>> = emptyMap()): InventoryState {
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(outfitId, rootId, "Outfit", -1, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(trashSubId, trashId, "Old Stuff", -1, 1),
        ).associateBy { it.id }
        return InventoryState(rootId = rootId, folders = folders, items = items)
    }

    private fun objectItem(id: UUID, parentId: UUID = objectsId, name: String = "Hat") = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = 6,
        invType = 6,
        description = "Object",
        assetId = UUID.randomUUID(),
    )

    private fun linkItem(
        id: UUID,
        targetId: UUID?,
        parentId: UUID = outfitId,
        name: String = "Hat Link",
        invType: Int = 6,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = ViewerSession.AT_LINK,
        invType = invType,
        description = "",
        assetId = targetId,
    )

    @Test
    fun classifiesDirectItemsAndTrashCorrectly() {
        val resolver = WearingLinkResolver()
        val normalObj = objectItem(UUID.randomUUID(), objectsId, "Normal Hat")
        val trashedObj = objectItem(UUID.randomUUID(), trashSubId, "Trashed Hat")
        val state = baseState(
            mapOf(
                objectsId to listOf(normalObj),
                trashSubId to listOf(trashedObj),
            ),
        )

        assertEquals(
            WearingLinkResolution.Resolved(normalObj, normalObj, normalObj.id),
            resolver.resolve(normalObj, state),
        )
        assertEquals(
            WearingLinkResolution.InTrash(trashedObj, isLinkTarget = false),
            resolver.resolve(trashedObj, state),
        )
        assertEquals(normalObj.id, state.validatedLinkTargetId(normalObj))
    }

    @Test
    fun resolvesSingleAndChainedLinksWhenTargetsAreLoaded() {
        val resolver = WearingLinkResolver()
        val target = objectItem(UUID.randomUUID(), objectsId, "Mesh Boots").copy(assetType = 49, invType = 22)
        val hop2 = linkItem(UUID.randomUUID(), target.id, outfitId, "Hop 2", invType = 22)
        val hop1 = linkItem(UUID.randomUUID(), hop2.id, outfitId, "Hop 1", invType = 22)
        val state = baseState(
            mapOf(
                objectsId to listOf(target),
                outfitId to listOf(hop1, hop2),
            ),
        )

        assertEquals(
            WearingLinkResolution.Resolved(hop2, target, target.id),
            resolver.resolve(hop2, state),
        )
        assertEquals(
            WearingLinkResolution.Resolved(hop1, target, target.id),
            resolver.resolve(hop1, state),
        )
        assertEquals(target.id, state.validatedLinkTargetId(hop1))
    }

    @Test
    fun classifiesUnloadedLinksAsNeedsFetchIncludingChainedSecondHop() {
        val resolver = WearingLinkResolver()
        val unloadedTargetId = UUID.randomUUID()
        val directLink = linkItem(UUID.randomUUID(), unloadedTargetId, outfitId, "Unloaded Link", invType = 6)
        val chainedHop1 = linkItem(UUID.randomUUID(), directLink.id, outfitId, "Chained Link", invType = 6)
        val state = baseState(mapOf(outfitId to listOf(directLink, chainedHop1)))

        assertEquals(
            WearingLinkResolution.NeedsFetch(directLink, directLink, unloadedTargetId),
            resolver.resolve(directLink, state),
        )
        assertEquals(
            WearingLinkResolution.NeedsFetch(chainedHop1, directLink, unloadedTargetId),
            resolver.resolve(chainedHop1, state),
        )
        assertEquals(unloadedTargetId, state.validatedLinkTargetId(directLink))
        assertEquals(unloadedTargetId, state.validatedLinkTargetId(chainedHop1))
    }

    @Test
    fun classifiesTrashedSourceIntermediateAndTargetLinksAsInTrash() {
        val resolver = WearingLinkResolver()
        val normalTarget = objectItem(UUID.randomUUID(), objectsId, "Normal Target")
        val trashedTarget = objectItem(UUID.randomUUID(), trashSubId, "Trashed Target")
        val linkInTrash = linkItem(UUID.randomUUID(), normalTarget.id, trashId, "Link In Trash")
        val linkToTrashedTarget = linkItem(UUID.randomUUID(), trashedTarget.id, outfitId, "Link To Trashed Target")
        val trashedIntermediate = linkItem(UUID.randomUUID(), normalTarget.id, trashSubId, "Trashed Middle Link")
        val linkViaTrashedIntermediate = linkItem(UUID.randomUUID(), trashedIntermediate.id, outfitId, "Outer Link")

        val state = baseState(
            mapOf(
                objectsId to listOf(normalTarget),
                trashId to listOf(linkInTrash),
                trashSubId to listOf(trashedTarget, trashedIntermediate),
                outfitId to listOf(linkToTrashedTarget, linkViaTrashedIntermediate),
            ),
        )

        assertEquals(
            WearingLinkResolution.InTrash(linkInTrash, isLinkTarget = false),
            resolver.resolve(linkInTrash, state),
        )
        assertEquals(
            WearingLinkResolution.InTrash(trashedTarget, isLinkTarget = true),
            resolver.resolve(linkToTrashedTarget, state),
        )
        assertEquals(
            WearingLinkResolution.InTrash(trashedIntermediate, isLinkTarget = true),
            resolver.resolve(linkViaTrashedIntermediate, state),
        )
    }

    @Test
    fun rejectsNullZeroUuidCyclicAndConfirmedMissingLinks() {
        val missingTargetId = UUID.randomUUID()
        val resolver = WearingLinkResolver(confirmedMissingItemIds = { setOf(missingTargetId) })

        val nullTargetLink = linkItem(UUID.randomUUID(), null, outfitId, "Null Target")
        val zeroTargetLink = linkItem(UUID.randomUUID(), Messages.NULL_UUID, outfitId, "Zero Target")
        val selfLinkId = UUID.randomUUID()
        val selfLink = linkItem(selfLinkId, selfLinkId, outfitId, "Self Cycle")
        val cycleAId = UUID.randomUUID()
        val cycleBId = UUID.randomUUID()
        val cycleA = linkItem(cycleAId, cycleBId, outfitId, "Cycle A")
        val cycleB = linkItem(cycleBId, cycleAId, outfitId, "Cycle B")
        val confirmedMissingLink = linkItem(UUID.randomUUID(), missingTargetId, outfitId, "Deleted Target")

        val state = baseState(
            mapOf(
                outfitId to listOf(
                    nullTargetLink,
                    zeroTargetLink,
                    selfLink,
                    cycleA,
                    cycleB,
                    confirmedMissingLink,
                ),
            ),
        )

        assertEquals(
            WearingLinkResolution.Broken(nullTargetLink, null, BrokenLinkReason.INVALID_TARGET_ID),
            resolver.resolve(nullTargetLink, state),
        )
        assertEquals(
            WearingLinkResolution.Broken(zeroTargetLink, Messages.NULL_UUID, BrokenLinkReason.INVALID_TARGET_ID),
            resolver.resolve(zeroTargetLink, state),
        )
        assertEquals(
            WearingLinkResolution.Broken(selfLink, selfLinkId, BrokenLinkReason.CYCLE),
            resolver.resolve(selfLink, state),
        )
        assertEquals(
            WearingLinkResolution.Broken(cycleA, cycleAId, BrokenLinkReason.CYCLE),
            resolver.resolve(cycleA, state),
        )
        assertEquals(
            WearingLinkResolution.Broken(confirmedMissingLink, missingTargetId, BrokenLinkReason.CONFIRMED_MISSING),
            resolver.resolve(confirmedMissingLink, state),
        )

        // validatedLinkTargetId rejects broken/cyclic links with null while linkTargetId stays backward-compatible.
        assertNull(state.validatedLinkTargetId(nullTargetLink))
        assertNull(state.validatedLinkTargetId(zeroTargetLink))
        assertNull(state.validatedLinkTargetId(selfLink))
        assertNull(state.validatedLinkTargetId(cycleA))
        assertEquals(nullTargetLink.id, state.linkTargetId(nullTargetLink))
        assertEquals(Messages.NULL_UUID, state.linkTargetId(zeroTargetLink))
        assertEquals(cycleAId, state.linkTargetId(cycleA))
    }
}
