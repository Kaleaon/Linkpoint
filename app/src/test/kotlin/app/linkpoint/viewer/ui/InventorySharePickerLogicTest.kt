package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class InventorySharePickerLogicTest {

    private fun testItem(
        name: String,
        parentId: UUID,
        assetType: Int = InventoryActionLogic.ASSET_LANDMARK,
        ownerMask: Long = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        description: String = "",
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetId = UUID.randomUUID(),
        assetType = assetType,
        invType = 0,
        description = description,
        ownerMask = ownerMask,
    )

    private fun testFolder(
        id: UUID = UUID.randomUUID(),
        parentId: UUID?,
        name: String,
        typeDefault: Int = -1,
    ): InventoryFolder = InventoryFolder(
        id = id,
        parentId = parentId,
        name = name,
        typeDefault = typeDefault,
        version = 1,
    )

    @Test
    fun canOpenForRecipientBlocksDisconnectedNullAndSelf() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()

        assertTrue(InventorySharePickerLogic.canOpenForRecipient(isConnected = true, selfId = selfId, recipientId = peerId))
        assertFalse(InventorySharePickerLogic.canOpenForRecipient(isConnected = false, selfId = selfId, recipientId = peerId))
        assertFalse(InventorySharePickerLogic.canOpenForRecipient(isConnected = true, selfId = selfId, recipientId = selfId))
        assertFalse(InventorySharePickerLogic.canOpenForRecipient(isConnected = true, selfId = selfId, recipientId = Messages.NULL_UUID))
    }

    @Test
    fun evaluateItemEnforcesTransferLinkTrashCurrentOutfitLibraryAndNoCopyRules() {
        val rootId = UUID.randomUUID()
        val userFolderId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()

        val root = testFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8)
        val userFolder = testFolder(id = userFolderId, parentId = rootId, name = "Gifts", typeDefault = -1)
        val trash = testFolder(id = trashId, parentId = rootId, name = "Trash", typeDefault = 14)
        val cof = testFolder(id = cofId, parentId = rootId, name = "Current Outfit", typeDefault = 46)
        val libRoot = testFolder(id = libRootId, parentId = null, name = "Library", typeDefault = 8)

        val copyTransferItem = testItem("Welcome Landmark", userFolderId)
        val noCopyTransferItem = testItem(
            "Rare Sculpture",
            userFolderId,
            ownerMask = InventoryItem.PERM_TRANSFER,
        )
        val noTransferItem = testItem(
            "Personal HUD",
            userFolderId,
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY,
        )
        val linkItem = testItem(
            "Outfit Link",
            userFolderId,
            assetType = InventoryActionLogic.ASSET_LINK,
        )
        val trashItem = testItem("Old Notecard", trashId)
        val cofItem = testItem("Worn Jacket", cofId)
        val libraryItem = testItem("Library Texture", libRootId)

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = mapOf(
                rootId to root,
                userFolderId to userFolder,
                trashId to trash,
                cofId to cof,
                libRootId to libRoot,
            ),
            items = mapOf(
                userFolderId to listOf(copyTransferItem, noCopyTransferItem, noTransferItem, linkItem),
                trashId to listOf(trashItem),
                cofId to listOf(cofItem),
                libRootId to listOf(libraryItem),
            ),
            loaded = setOf(rootId, userFolderId, trashId, cofId, libRootId),
        )

        val okEval = InventorySharePickerLogic.evaluateItem(state, copyTransferItem)
        assertTrue(okEval.canShare)
        assertFalse(okEval.requiresNoCopyConfirm)
        assertNull(okEval.blockedReason)

        val noCopyEval = InventorySharePickerLogic.evaluateItem(state, noCopyTransferItem)
        assertTrue(noCopyEval.canShare)
        assertTrue(noCopyEval.requiresNoCopyConfirm)
        assertNull(noCopyEval.blockedReason)

        val noTransEval = InventorySharePickerLogic.evaluateItem(state, noTransferItem)
        assertFalse(noTransEval.canShare)
        assertNotNull(noTransEval.blockedReason)

        val linkEval = InventorySharePickerLogic.evaluateItem(state, linkItem)
        assertFalse(linkEval.canShare)
        assertTrue(linkEval.blockedReason.orEmpty().contains("link", ignoreCase = true))

        val trashEval = InventorySharePickerLogic.evaluateItem(state, trashItem)
        assertFalse(trashEval.canShare)
        assertTrue(trashEval.blockedReason.orEmpty().contains("Trash", ignoreCase = true))

        val cofEval = InventorySharePickerLogic.evaluateItem(state, cofItem)
        assertFalse(cofEval.canShare)
        assertTrue(cofEval.blockedReason.orEmpty().contains("Current Outfit", ignoreCase = true))

        val libEval = InventorySharePickerLogic.evaluateItem(state, libraryItem)
        assertFalse(libEval.canShare)
        assertTrue(libEval.blockedReason.orEmpty().contains("Library", ignoreCase = true))
    }

    @Test
    fun evaluateFolderDetectsUnloadedSubtreeNoCopyAndRestrictedFolders() {
        val rootId = UUID.randomUUID()
        val cleanFolderId = UUID.randomUUID()
        val unloadedParentId = UUID.randomUUID()
        val unloadedChildId = UUID.randomUUID()
        val restrictedFolderId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val cofId = UUID.randomUUID()

        val root = testFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8)
        val cleanFolder = testFolder(id = cleanFolderId, parentId = rootId, name = "Gift Box", typeDefault = -1)
        val unloadedParent = testFolder(id = unloadedParentId, parentId = rootId, name = "Pending Pack", typeDefault = -1)
        val unloadedChild = testFolder(id = unloadedChildId, parentId = unloadedParentId, name = "Nested", typeDefault = -1)
        val restrictedFolder = testFolder(id = restrictedFolderId, parentId = rootId, name = "Mixed Pack", typeDefault = -1)
        val libRoot = testFolder(id = libRootId, parentId = null, name = "Library", typeDefault = 8)
        val trash = testFolder(id = trashId, parentId = rootId, name = "Trash", typeDefault = 14)
        val cof = testFolder(id = cofId, parentId = rootId, name = "Current Outfit", typeDefault = 46)

        val noCopyItem = testItem("Unique Token", cleanFolderId, ownerMask = InventoryItem.PERM_TRANSFER)
        val noTransItem = testItem("Bound Item", restrictedFolderId, ownerMask = InventoryItem.PERM_COPY)

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = mapOf(
                rootId to root,
                cleanFolderId to cleanFolder,
                unloadedParentId to unloadedParent,
                unloadedChildId to unloadedChild,
                restrictedFolderId to restrictedFolder,
                libRootId to libRoot,
                trashId to trash,
                cofId to cof,
            ),
            items = mapOf(
                cleanFolderId to listOf(noCopyItem),
                restrictedFolderId to listOf(noTransItem),
            ),
            loaded = setOf(rootId, cleanFolderId, unloadedParentId, restrictedFolderId, libRootId, trashId, cofId),
        )

        val cleanEval = InventorySharePickerLogic.evaluateFolder(state, cleanFolder)
        assertTrue(cleanEval.canShare)
        assertTrue(cleanEval.requiresNoCopyConfirm)
        assertFalse(cleanEval.hasUnloadedSubtree)

        val unloadedEval = InventorySharePickerLogic.evaluateFolder(state, unloadedParent)
        assertTrue(unloadedEval.canShare)
        assertTrue(unloadedEval.hasUnloadedSubtree)

        val restrictedEval = InventorySharePickerLogic.evaluateFolder(state, restrictedFolder)
        assertFalse(restrictedEval.canShare)
        assertTrue(restrictedEval.blockedReason.orEmpty().contains("non-transferable", ignoreCase = true))

        assertFalse(InventorySharePickerLogic.evaluateFolder(state, libRoot).canShare)
        assertFalse(InventorySharePickerLogic.evaluateFolder(state, trash).canShare)
        assertFalse(InventorySharePickerLogic.evaluateFolder(state, cof).canShare)
    }

    @Test
    fun filterEntriesBrowsesCurrentFolderAndSupportsGlobalSearch() {
        val rootId = UUID.randomUUID()
        val landmarksId = UUID.randomUUID()
        val notesId = UUID.randomUUID()

        val root = testFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8)
        val landmarks = testFolder(id = landmarksId, parentId = rootId, name = "Landmarks", typeDefault = 3)
        val notes = testFolder(id = notesId, parentId = rootId, name = "Notecards", typeDefault = 7)

        val beachLm = testItem("Sunset Beach", landmarksId, description = "Tropical cove")
        val clubNote = testItem("Club Rules", notesId, description = "Welcome info")

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, landmarksId to landmarks, notesId to notes),
            items = mapOf(landmarksId to listOf(beachLm), notesId to listOf(clubNote)),
            loaded = setOf(rootId, landmarksId, notesId),
        )

        val browseRoot = InventorySharePickerLogic.filterEntries(state, rootId, "")
        assertFalse(browseRoot.isGlobalSearch)
        assertEquals(2, browseRoot.folders.size)
        assertTrue(browseRoot.items.isEmpty())

        val searchBeach = InventorySharePickerLogic.filterEntries(state, rootId, "sunset")
        assertTrue(searchBeach.isGlobalSearch)
        assertEquals(listOf(beachLm), searchBeach.items)

        val searchFolder = InventorySharePickerLogic.filterEntries(state, rootId, "notecard")
        assertTrue(searchFolder.isGlobalSearch)
        assertEquals(listOf(notes), searchFolder.folders)
    }
}
