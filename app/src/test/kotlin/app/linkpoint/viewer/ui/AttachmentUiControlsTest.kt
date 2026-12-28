package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class AttachmentUiControlsTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not find $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun resolveWornAttachmentLabelReturnsRealPointNameOrFallsBackToAttachment() {
        val scene = SceneStore()
        val chestItemId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val missingItemId = UUID.randomUUID()

        scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 1, // Chest
                attachItemId = chestItemId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 102L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT, // 32 -> HUD Top Right
                attachItemId = hudItemId,
            ),
        )

        val cofFolderId = UUID.randomUUID()
        val chestLink = InventoryItem(UUID.randomUUID(), cofFolderId, "Mesh Armor", 24, 6, "", chestItemId)
        val hudLink = InventoryItem(UUID.randomUUID(), cofFolderId, "AO HUD", 24, 6, "", hudItemId)
        val pendingLink = InventoryItem(UUID.randomUUID(), cofFolderId, "Loading Ring", 24, 6, "", missingItemId)

        assertEquals("Chest", resolveWornAttachmentLabel(chestLink, scene, "Attachment"))
        assertEquals("HUD Top Right", resolveWornAttachmentLabel(hudLink, scene, "Attachment"))
        assertEquals("Attachment", resolveWornAttachmentLabel(pendingLink, scene, "Attachment"))
    }

    @Test
    fun resolveWornAttachmentLabelFallsBackToTrackedPointIdWhenSceneObjectMissing() {
        val scene = SceneStore()
        val cofFolderId = UUID.randomUUID()
        val liveTargetId = UUID.randomUUID()
        val trackedTargetId = UUID.randomUUID()
        val trackedLinkId = UUID.randomUUID()
        val unknownTargetId = UUID.randomUUID()

        scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 5, // Left Hand (live scene wins over tracker)
                attachItemId = liveTargetId,
            ),
        )

        val liveItem = InventoryItem(UUID.randomUUID(), cofFolderId, "Live Sword", 24, 6, "", liveTargetId)
        val trackedByTarget = InventoryItem(UUID.randomUUID(), cofFolderId, "Pending Ring", 24, 6, "", trackedTargetId)
        val trackedByLink = InventoryItem(trackedLinkId, cofFolderId, "Pending Hat", 24, 6, "", UUID.randomUUID())
        val unknownItem = InventoryItem(UUID.randomUUID(), cofFolderId, "Unknown", 24, 6, "", unknownTargetId)

        val trackerLookup: (UUID) -> Int? = { id ->
            when (id) {
                liveTargetId -> 6

                // Right Hand (should be overridden by live scene Left Hand)
                trackedTargetId -> 41

                // Left Ring Finger
                trackedLinkId -> 2

                // Skull
                else -> null
            }
        }

        assertEquals("Left Hand", resolveWornAttachmentLabel(liveItem, scene, "Attachment", trackerLookup))
        assertEquals("Left Ring Finger", resolveWornAttachmentLabel(trackedByTarget, scene, "Attachment", trackerLookup))
        assertEquals("Skull", resolveWornAttachmentLabel(trackedByLink, scene, "Attachment", trackerLookup))
        assertEquals("Attachment", resolveWornAttachmentLabel(unknownItem, scene, "Attachment", trackerLookup))
    }

    @Test
    fun worldActionSheetAttachmentEligibilityHelpersDistinguishOwnedWorldObjectsAndWornAttachments() {
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val worldObj = SimObject(localId = 500L, fullId = UUID.randomUUID(), parentId = 0L, ownerId = selfId)
        val avatarObj = SimObject(localId = 10L, fullId = selfId, pcode = PCode.AVATAR)
        val wornRoot = SimObject(localId = 600L, fullId = UUID.randomUUID(), parentId = 10L, attachmentPoint = 1)
        val otherWornRoot = SimObject(localId = 601L, fullId = UUID.randomUUID(), parentId = 20L, attachmentPoint = 1)

        assertTrue(canAttachWorldObject(worldObj, attachRoot = null, ownerId = selfId, selfId = selfId))
        assertTrue(canAttachWorldObject(worldObj, attachRoot = null, ownerId = null, selfId = selfId))
        assertFalse(canAttachWorldObject(worldObj, attachRoot = null, ownerId = otherId, selfId = selfId))
        assertFalse(canAttachWorldObject(avatarObj, attachRoot = null, ownerId = selfId, selfId = selfId))
        assertFalse(canAttachWorldObject(wornRoot, attachRoot = wornRoot, ownerId = selfId, selfId = selfId))

        assertTrue(isLocalWornAttachment(wornRoot, selfAvatarLocalId = 10L))
        assertFalse(isLocalWornAttachment(otherWornRoot, selfAvatarLocalId = 10L))
        assertFalse(isLocalWornAttachment(null, selfAvatarLocalId = 10L))

        val wornChild = SimObject(localId = 602L, fullId = UUID.randomUUID(), parentId = wornRoot.localId)
        assertTrue(canPerformWorldObjectInventoryActions(worldObj, attachRoot = null))
        assertFalse(canPerformWorldObjectInventoryActions(avatarObj, attachRoot = null))
        assertFalse(canPerformWorldObjectInventoryActions(wornRoot, attachRoot = wornRoot))
        assertFalse(canPerformWorldObjectInventoryActions(wornChild, attachRoot = wornRoot))
        assertFalse(canPerformWorldObjectInventoryActions(otherWornRoot, attachRoot = otherWornRoot))
    }

    @Test
    fun uiScreensWireResolvedLabelsAddWearAndWorldAttachDetachActions() {
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val outfitDialogsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitBomDialogs.kt")
        val infoSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt")
        val pickerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitBomDialogs.kt")
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldActionSheet.kt")

        assertTrue(outfitsSrc.contains("resolveWornAttachmentLabel("))
        assertTrue(outfitsSrc.contains("host.session.scene.structuralRevision.collectAsState()"))
        assertTrue(outfitsSrc.contains("remember(wornAttachments, searchQuery, attachmentFallbackLabel, structuralRevision, sortWornByArc, selfComplexity)"))
        assertTrue(outfitsSrc.contains("resolveTrackedPointId = host.session::resolveAttachmentPointId"))

        assertTrue(infoSrc.contains("inventory_sheet_attach_slot"))
        assertTrue(infoSrc.contains("inventory_sheet_add_attachment"))
        assertTrue(infoSrc.contains("inventory_sheet_wear_attachment"))
        assertTrue(infoSrc.contains("AttachmentPointPickerDialog("))
        assertFalse(infoSrc.contains("attach_picker_mode_add"))
        assertFalse(infoSrc.contains("attach_picker_mode_wear"))
        assertTrue(pickerSrc.contains("attach_picker_mode_add"))
        assertTrue(pickerSrc.contains("attach_picker_mode_replace"))
        assertTrue(infoSrc.contains("attachInventoryItemResult(item, attachmentPt = 0, add = true)"))
        assertTrue(infoSrc.contains("attachInventoryItemResult(item, attachmentPt = 0, add = false)"))
        assertTrue(infoSrc.contains("attachInventoryItemResult(pendingAttach, encodedPt)"))

        assertTrue(worldSrc.contains("world_action_attach"))
        assertTrue(worldSrc.contains("world_action_detach"))
        assertTrue(worldSrc.contains("session.attachWorldObject(worldActionRoot.localId"))
        assertTrue(worldSrc.contains("session.detachSceneObject("))
        assertTrue(worldSrc.contains("canPerformWorldObjectInventoryActions(obj, attachRoot)"))
        assertTrue(worldSrc.contains("if (showWorldInventoryActions)"))
    }
}
